"""
Mobile DevTools: a CDP-style Network view for mobile apps, built on mitmproxy, with a live dashboard.

Appium has no CDP, so this watches the app's traffic from a proxy instead and exposes what CDP's
Network domain would tell you, plus the framework's own loader state:

    * API call in progress: TRUE / FALSE (and which calls)
    * Loader visible:       TRUE / FALSE (reported by the Appium framework on every check)
    * every API call in detail: method, URL, status, timing, headers, bodies (secrets masked)

Run:
    mitmdump -s mobile_devtools.py --listen-port 8080 \
        --set devtools_include='api\\.ncbagroup\\.com' --set devtools_port=8099

Live dashboard:  http://localhost:8099/

API (JSON):
    GET  /status          inflight count, apiInProgress, pending calls, framework state
    GET  /events?since=N  CDP-style events (requestWillBeSent / loadingFinished / loadingFailed)
    GET  /calls?limit=N   latest calls, summary only
    GET  /call/<id>       one call in full (headers, bodies)
    GET  /state           latest framework state (loader visible, current step, waiting for)
    POST /state           framework reports its state (done by the Java LiveReport)
    GET  /synclog         history of loader / step / stable changes
    GET  /export          everything above as one JSON file
    (status.blocked lists servers whose connections the app would not let the proxy read)
    POST /reset           clear (call between test cases)
    GET  /health

The API binds to 127.0.0.1 by default (it shows masked, but still sensitive, banking traffic).
Set devtools_host=0.0.0.0 only if the dashboard must be opened from another machine.
"""
import json
import re
import threading
import time
from collections import OrderedDict, deque
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import parse_qs, parse_qsl, urlencode, urlparse, urlunparse

from mitmproxy import ctx, http

DEFAULT_EXCLUDE = (
    r"(google-analytics|googletagmanager|app-measurement|firebaselogging|crashlytics|"
    r"appsflyer|branch\.io|sentry\.io|newrelic|nr-data|datadoghq|mixpanel|amplitude|"
    r"clevertap|moengage|doubleclick|facebook\.com|graph\.facebook)"
)
# Matched against normalised keys (camelCase -> snake_case, lower case).
DEFAULT_MASK = (
    r"(^|_)(pin|mpin|otp|cvv|cvc|pwd)(_|$)|password|passcode|passphrase|secret|token|"
    r"authorization|cookie|session|api_?key|card_?number|pan$|signature"
)
MASK = "••••"
MAX_BODY = 32 * 1024
MAX_CALLS = 500
DASHBOARD = Path(__file__).with_name("dashboard.html")


def _now_ms():
    return int(time.time() * 1000)


def _norm_key(k):
    return re.sub(r"(?<=[a-z0-9])([A-Z])", r"_\1", str(k)).lower().replace("-", "_")


class Masker:
    def __init__(self, pattern):
        self.rx = re.compile(pattern) if pattern else None

    def secret(self, key):
        return bool(self.rx and self.rx.search(_norm_key(key)))

    def headers(self, headers):
        return [[k, MASK if self.secret(k) else v] for k, v in headers.items(multi=True)]

    def url(self, url):
        u = urlparse(url)
        if not u.query:
            return url
        q = [(k, MASK if self.secret(k) else v) for k, v in parse_qsl(u.query, keep_blank_values=True)]
        return urlunparse(u._replace(query=urlencode(q, safe=MASK)))

    def json_value(self, v):
        if isinstance(v, dict):
            # yes/no flags such as otpRequired=false stay readable; values are what get masked
            return {k: (MASK if self.secret(k) and not isinstance(x, (bool, type(None))) else self.json_value(x))
                    for k, x in v.items()}
        if isinstance(v, list):
            return [self.json_value(x) for x in v]
        return v

    def body(self, message):
        """Readable, masked, truncated body text of a request or response."""
        raw = message.raw_content or b""
        if not raw:
            return {"size": 0, "text": ""}
        size = len(message.content or b"")
        ctype = (message.headers.get("content-type") or "").lower()
        textual = any(t in ctype for t in ("json", "text", "xml", "form", "javascript", "graphql")) or not ctype
        if not textual:
            return {"size": size, "text": f"<{ctype or 'binary'}: {size} bytes>"}
        try:
            text = message.get_text(strict=False) or ""
        except Exception:
            return {"size": size, "text": f"<undecodable: {size} bytes>"}
        if "json" in ctype or text.lstrip().startswith(("{", "[")):
            try:
                text = json.dumps(self.json_value(json.loads(text)), indent=2, ensure_ascii=False)
            except ValueError:
                pass
        elif "form" in ctype:
            text = urlencode([(k, MASK if self.secret(k) else v) for k, v in parse_qsl(text, keep_blank_values=True)],
                             safe=MASK)
        if len(text) > MAX_BODY:
            text = text[:MAX_BODY] + f"\n… truncated ({len(text)} chars)"
        return {"size": size, "text": text}


class MobileDevTools:
    def __init__(self):
        self.lock = threading.Lock()
        self.open = {}                      # flow.id -> call (pending)
        self.calls = OrderedDict()          # flow.id -> call (all, newest last)
        self.events = deque(maxlen=5000)
        self.synclog = deque(maxlen=500)
        self.seq = 0
        self.last_change = _now_ms()
        self.total = 0
        self.state = {"loaderVisible": None, "loaderReason": None, "step": None, "waitingFor": None,
                      "stable": None, "ts": None}
        self.blocked = OrderedDict()        # host -> {"host","count","first","last"}: TLS the app refused
        self.server = None
        self.include = self.exclude = None
        self.masker = Masker(DEFAULT_MASK)
        self.bodies = True

    # ---- mitmproxy hooks -------------------------------------------------------------
    def load(self, loader):
        loader.add_option("devtools_port", int, 8099, "Port of the Mobile DevTools API and dashboard")
        loader.add_option("devtools_host", str, "127.0.0.1", "Interface for the API/dashboard (0.0.0.0 = all)")
        loader.add_option("devtools_include", str, "", "Regex searched in the URL: calls to track (empty = all)")
        loader.add_option("devtools_exclude", str, DEFAULT_EXCLUDE,
                          "Regex searched in the URL: calls to ignore (analytics, polling)")
        loader.add_option("devtools_long_ms", int, 30000,
                          "Requests open longer than this stop counting as in-flight")
        loader.add_option("devtools_mask", str, DEFAULT_MASK, "Regex of header/field/param names to mask")
        loader.add_option("devtools_bodies", bool, True, "Keep request/response bodies for the dashboard")

    def configure(self, updated):
        o = ctx.options
        self.include = re.compile(o.devtools_include) if o.devtools_include else None
        self.exclude = re.compile(o.devtools_exclude) if o.devtools_exclude else None
        self.masker = Masker(o.devtools_mask)
        self.bodies = o.devtools_bodies

    def running(self):
        if self.server is None:
            self.server = ThreadingHTTPServer((ctx.options.devtools_host, ctx.options.devtools_port), self._handler())
            threading.Thread(target=self.server.serve_forever, daemon=True).start()
            ctx.log.info(f"Mobile DevTools dashboard: http://localhost:{ctx.options.devtools_port}/")

    def done(self):
        if self.server:
            self.server.shutdown()

    def requestheaders(self, flow: http.HTTPFlow):
        url = flow.request.pretty_url
        if not self._tracked(url):
            return
        with self.lock:
            now = _now_ms()
            call = {
                "id": flow.id, "method": flow.request.method, "url": self.masker.url(url),
                "host": flow.request.pretty_host, "path": urlparse(url).path or "/",
                "start": now, "end": None, "durationMs": None, "state": "pending",
                "status": None, "error": None,
                "step": self.state.get("step"), "loaderAtStart": self.state.get("loaderVisible"),
                "request": {"headers": self.masker.headers(flow.request.headers), "body": None},
                "response": None,
            }
            self.open[flow.id] = call
            self.calls[flow.id] = call
            while len(self.calls) > MAX_CALLS:
                self.calls.popitem(last=False)
            self.total += 1
            self._event("requestWillBeSent", call)

    def request(self, flow: http.HTTPFlow):
        if self.bodies:
            with self.lock:
                call = self.calls.get(flow.id)
                if call is not None:
                    call["request"]["body"] = self.masker.body(flow.request)

    def response(self, flow: http.HTTPFlow):
        resp = None
        if flow.response is not None:
            resp = {"headers": self.masker.headers(flow.response.headers),
                    "body": self.masker.body(flow.response) if self.bodies else None,
                    "reason": flow.response.reason}
        self._finish(flow, "loadingFinished", status=flow.response.status_code if flow.response else None, resp=resp)

    def error(self, flow: http.HTTPFlow):
        self._finish(flow, "loadingFailed", error=str(flow.error) if flow.error else "error")

    def tls_failed_client(self, data):
        # The app refused the proxy's certificate (pinning, or it does not trust user CAs).
        # The call's content cannot be read; record the server name so it is still visible.
        host = None
        try:
            host = data.context.client.sni or (data.context.server.address or [None])[0]
        except Exception:
            pass
        host = host or "unknown host"
        with self.lock:
            now = _now_ms()
            b = self.blocked.get(host)
            if b is None:
                b = self.blocked[host] = {"host": host, "count": 0, "first": now, "last": now}
                while len(self.blocked) > 200:
                    self.blocked.popitem(last=False)
            b["count"] += 1
            b["last"] = now

    # ---- internals -------------------------------------------------------------------
    def _tracked(self, url):
        # Regexes are searched in the full URL, so they can name hosts and/or paths:
        #   include: 'api\\.ncbagroup\\.com'   exclude: '/notifications/poll|/heartbeat'
        if self.exclude and self.exclude.search(url):
            return False
        return self.include.search(url) is not None if self.include else True

    def _finish(self, flow, kind, status=None, error=None, resp=None):
        with self.lock:
            call = self.open.pop(flow.id, None)
            if call is None:
                return  # not tracked, or already finished (response then error)
            call["end"] = _now_ms()
            call["durationMs"] = call["end"] - call["start"]
            call["state"] = "failed" if kind == "loadingFailed" else "done"
            call["status"] = status
            call["error"] = error
            if resp is not None:
                call["response"] = resp
            self._event(kind, call)

    def _event(self, kind, call):
        # caller holds the lock
        self.seq += 1
        self.last_change = _now_ms()
        e = {k: call[k] for k in ("id", "method", "url", "host", "start")}
        e.update(seq=self.seq, type=kind, ts=self.last_change)
        if kind != "requestWillBeSent":
            e["durationMs"] = call["durationMs"]
            if call["status"] is not None:
                e["status"] = call["status"]
            if call["error"] is not None:
                e["error"] = call["error"]
        self.events.append(e)

    @staticmethod
    def _summary(c, now):
        s = {k: c[k] for k in ("id", "method", "url", "path", "host", "start", "durationMs", "state", "status",
                               "error", "step", "loaderAtStart")}
        if c["state"] == "pending":
            s["ageMs"] = now - c["start"]
        resp = c.get("response") or {}
        body = resp.get("body") or {}
        s["size"] = body.get("size")
        return s

    def status(self):
        with self.lock:
            now = _now_ms()
            long_ms = ctx.options.devtools_long_ms
            pending, long_running = [], []
            for c in self.open.values():
                item = {"id": c["id"], "method": c["method"], "url": c["url"], "ageMs": now - c["start"]}
                (long_running if item["ageMs"] > long_ms else pending).append(item)
            return {
                "apiInProgress": bool(pending),
                "inflight": len(pending),
                "idleMs": 0 if pending else now - self.last_change,
                "pending": pending,
                "longRunning": long_running,
                "total": self.total,
                "seq": self.seq,
                "blocked": sorted(self.blocked.values(), key=lambda b: -b["last"]),
                "framework": dict(self.state, ageMs=(now - self.state["ts"]) if self.state["ts"] else None),
                "now": now,
            }

    def set_state(self, body):
        with self.lock:
            now = _now_ms()
            prev = dict(self.state)
            for k in ("loaderVisible", "loaderReason", "step", "waitingFor", "stable"):
                if k in body:
                    self.state[k] = body[k]
            self.state["ts"] = now
            s = self.state
            if s["step"] != prev["step"] and s["step"]:
                self.synclog.append({"ts": now, "kind": "step", "text": s["step"]})
            if s["loaderVisible"] != prev["loaderVisible"] and s["loaderVisible"] is not None:
                self.synclog.append({"ts": now, "kind": "loader-on" if s["loaderVisible"] else "loader-off",
                                     "text": (s["loaderReason"] or "loader visible") if s["loaderVisible"]
                                     else "no loader visible"})
            if body.get("event"):
                self.synclog.append({"ts": now, "kind": body.get("eventKind", "info"), "text": body["event"]})
            return {"ok": True}

    def list_calls(self, limit):
        with self.lock:
            now = _now_ms()
            items = list(self.calls.values())[-limit:]
            return {"calls": [self._summary(c, now) for c in reversed(items)], "seq": self.seq}

    def call(self, cid):
        with self.lock:
            c = self.calls.get(cid)
            return json.loads(json.dumps(c)) if c else None

    def events_since(self, since):
        with self.lock:
            return {"events": [e for e in self.events if e["seq"] > since], "next": self.seq}

    def export(self):
        with self.lock:
            calls = json.loads(json.dumps(list(self.calls.values())))
            log = list(self.synclog)
        return {"exportedAt": _now_ms(), "status": self.status(), "calls": calls, "synclog": log}

    def reset(self):
        with self.lock:
            self.open.clear()
            self.calls.clear()
            self.events.clear()
            self.synclog.clear()
            self.blocked.clear()
            self.total = 0
            self.last_change = _now_ms()
            return {"ok": True, "seq": self.seq}

    def _handler(self):
        tools = self

        class Handler(BaseHTTPRequestHandler):
            def _send(self, body, code=200, ctype="application/json", extra=None):
                raw = body if isinstance(body, bytes) else json.dumps(body).encode()
                self.send_response(code)
                self.send_header("Content-Type", ctype)
                self.send_header("Content-Length", str(len(raw)))
                self.send_header("Cache-Control", "no-store")
                for k, v in (extra or {}).items():
                    self.send_header(k, v)
                self.end_headers()
                self.wfile.write(raw)

            def do_GET(self):
                u = urlparse(self.path)
                q = parse_qs(u.query)
                if u.path in ("/", "/dashboard"):
                    try:
                        self._send(DASHBOARD.read_bytes(), ctype="text/html; charset=utf-8")
                    except OSError:
                        self._send({"error": "dashboard.html not found next to mobile_devtools.py"}, 500)
                elif u.path == "/status":
                    self._send(tools.status())
                elif u.path == "/events":
                    self._send(tools.events_since(int(q.get("since", ["0"])[0])))
                elif u.path == "/calls":
                    self._send(tools.list_calls(max(1, min(MAX_CALLS, int(q.get("limit", ["200"])[0])))))
                elif u.path.startswith("/call/"):
                    c = tools.call(u.path[len("/call/"):])
                    self._send(c if c else {"error": "unknown call"}, 200 if c else 404)
                elif u.path == "/state":
                    self._send(tools.status()["framework"])
                elif u.path == "/synclog":
                    with tools.lock:
                        self._send({"log": list(tools.synclog)})
                elif u.path == "/export":
                    name = time.strftime("mobile-devtools-%Y%m%d-%H%M%S.json")
                    self._send(tools.export(), extra={"Content-Disposition": f'attachment; filename="{name}"'})
                elif u.path == "/health":
                    self._send({"ok": True})
                else:
                    self._send({"error": "not found"}, 404)

            def do_POST(self):
                path = urlparse(self.path).path
                if path == "/reset":
                    self._send(tools.reset())
                elif path == "/state":
                    n = int(self.headers.get("Content-Length") or 0)
                    try:
                        body = json.loads(self.rfile.read(n) or b"{}")
                    except ValueError:
                        self._send({"error": "bad json"}, 400)
                        return
                    self._send(tools.set_state(body))
                else:
                    self._send({"error": "not found"}, 404)

            def log_message(self, *args):
                pass

        return Handler


addons = [MobileDevTools()]

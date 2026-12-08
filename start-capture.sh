#!/bin/bash
# Starts a manual API-capture session on the Mac: proxy + live dashboard.
#
#   ./start-capture.sh ios        real iPhone over Wi-Fi (you set the proxy on the phone)
#   ./start-capture.sh android    Android phone over USB (the script sets and clears the proxy)
#
# Press Ctrl+C to stop. Optional 2nd argument: a pattern of API URLs to track,
# e.g.  ./start-capture.sh ios 'api\.myapp\.com'

MODE="${1:-ios}"
INCLUDE="${2:-}"
PROXY_PORT=8080
DASH_PORT=8099
DIR="$(cd "$(dirname "$0")" && pwd)"
ADDON="$DIR/proxy/mobile_devtools.py"

if [ "$MODE" != "ios" ] && [ "$MODE" != "android" ]; then
  echo "Usage: $0 ios|android [url-pattern]"; exit 2
fi
if ! command -v mitmdump >/dev/null 2>&1; then
  echo "mitmdump not found. Install it with:  brew install mitmproxy"; exit 1
fi
if [ ! -f "$ADDON" ] || [ ! -f "$DIR/proxy/dashboard.html" ]; then
  echo "Cannot find proxy/mobile_devtools.py and proxy/dashboard.html next to this script."; exit 1
fi
if lsof -nP -iTCP:$PROXY_PORT -sTCP:LISTEN >/dev/null 2>&1; then
  echo "Port $PROXY_PORT is already in use. Another mitmdump may be running: stop it first."; exit 1
fi

cleanup() {
  echo
  if [ "$MODE" = "android" ]; then
    adb shell settings put global http_proxy :0 >/dev/null 2>&1 \
      && echo "Android proxy turned off." \
      || echo "Could not reach the phone. Run later:  adb shell settings put global http_proxy :0"
  else
    echo "REMEMBER: on the iPhone set Settings > Wi-Fi > (i) > Configure Proxy back to Off."
  fi
}
trap cleanup EXIT

echo "=============================================================="
if [ "$MODE" = "android" ]; then
  if ! command -v adb >/dev/null 2>&1; then echo "adb not found on PATH."; exit 1; fi
  if ! adb get-state >/dev/null 2>&1; then echo "No Android device connected (check: adb devices)."; exit 1; fi
  adb reverse tcp:$PROXY_PORT tcp:$PROXY_PORT >/dev/null || { echo "adb reverse failed."; exit 1; }
  adb shell settings put global http_proxy 127.0.0.1:$PROXY_PORT || { echo "Could not set the phone's proxy."; exit 1; }
  echo "Android phone is now using the proxy over USB."
  echo "First time only: open http://mitm.it in Chrome on the phone and"
  echo "install the Android certificate as a CA certificate."
else
  IP="$(ipconfig getifaddr en0 2>/dev/null)"
  [ -z "$IP" ] && IP="$(ipconfig getifaddr en1 2>/dev/null)"
  [ -z "$IP" ] && IP="<Mac IP not found: check System Settings > Wi-Fi>"
  echo "On the iPhone (same Wi-Fi as this Mac):"
  echo "  Settings > Wi-Fi > (i) > Configure Proxy > Manual"
  echo "      Server: $IP"
  echo "      Port:   $PROXY_PORT"
  echo "First time only: open http://mitm.it in Safari, install the profile, then"
  echo "  Settings > General > About > Certificate Trust Settings > turn on mitmproxy."
fi
echo
echo "Dashboard: http://localhost:$DASH_PORT/"
echo "Test call: open https://httpbin.org/delay/8 in the phone's browser."
echo "Stop with Ctrl+C."
echo "=============================================================="

# Open the dashboard once the proxy is up.
( sleep 3; open "http://localhost:$DASH_PORT/" >/dev/null 2>&1 ) &

ARGS=(-q -s "$ADDON" --listen-port "$PROXY_PORT" --set "devtools_port=$DASH_PORT")
if [ -n "$INCLUDE" ]; then
  ARGS+=(--set "devtools_include=$INCLUDE")
else
  ARGS+=(--set "devtools_exclude=")
fi
mitmdump "${ARGS[@]}"

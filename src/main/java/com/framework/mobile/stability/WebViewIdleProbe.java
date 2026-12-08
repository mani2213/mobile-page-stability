package com.framework.mobile.stability;

import org.openqa.selenium.JavascriptExecutor;
import org.openqa.selenium.WebDriver;

import java.util.List;
import java.util.Map;

/**
 * Hybrid apps: when the driver is in a WEBVIEW context there is no CDP through Appium, so we
 * get the same signals from inside the page with JavaScript.
 *
 * <ul>
 *   <li>document.readyState</li>
 *   <li>pending XHR + fetch calls (counted by a small interceptor installed on first use)</li>
 *   <li>jQuery.active and Angular testabilities (Ionic/Cordova apps), when present</li>
 *   <li>visible web loaders by CSS selector (default: ion-loading, [aria-busy=true])</li>
 * </ul>
 *
 * <p>The interceptor only sees calls that start after it is installed, and is lost on full page
 * navigations; that is why it is one signal among several and the quiet period still applies.
 */
final class WebViewIdleProbe {

    static final String SCRIPT = String.join("\n",
            "var css = arguments[0] || [];",
            "var w = window;",
            "if (!w.__qaSync) {",
            "  w.__qaSync = {pending: 0, last: Date.now()};",
            "  var s0 = w.__qaSync;",
            "  var done = function () { s0.pending = Math.max(0, s0.pending - 1); s0.last = Date.now(); };",
            "  if (w.XMLHttpRequest) {",
            "    var origSend = w.XMLHttpRequest.prototype.send;",
            "    w.XMLHttpRequest.prototype.send = function () {",
            "      var fired = false, x = this;",
            "      var fin = function () { if (!fired) { fired = true; done(); } };",
            "      s0.pending++; s0.last = Date.now();",
            "      x.addEventListener('loadend', fin);",
            "      try { return origSend.apply(x, arguments); } catch (e) { fin(); throw e; }",
            "    };",
            "  }",
            "  if (w.fetch) {",
            "    var origFetch = w.fetch;",
            "    w.fetch = function () {",
            "      s0.pending++; s0.last = Date.now();",
            "      try {",
            "        return origFetch.apply(this, arguments).then(",
            "          function (r) { done(); return r; }, function (e) { done(); throw e; });",
            "      } catch (e) { done(); throw e; }",
            "    };",
            "  }",
            "}",
            "var s = w.__qaSync, busy = [];",
            "if (document.readyState !== 'complete') busy.push('document ' + document.readyState);",
            "if (s.pending > 0) busy.push(s.pending + ' XHR/fetch pending');",
            "try { if (w.jQuery && w.jQuery.active > 0) busy.push('jQuery.active=' + w.jQuery.active); } catch (e) {}",
            "try {",
            "  if (w.getAllAngularTestabilities) {",
            "    var t = w.getAllAngularTestabilities();",
            "    for (var i = 0; i < t.length; i++) { if (!t[i].isStable()) { busy.push('Angular not stable'); break; } }",
            "  }",
            "} catch (e) {}",
            "for (var j = 0; j < css.length; j++) {",
            "  try {",
            "    var els = document.querySelectorAll(css[j]);",
            "    for (var k = 0; k < els.length; k++) {",
            "      var r = els[k].getBoundingClientRect(), st = w.getComputedStyle(els[k]);",
            "      if (r.width > 0 && r.height > 0 && st.visibility !== 'hidden' && st.display !== 'none' && st.opacity !== '0') {",
            "        busy.push('web loader ' + css[j]); break;",
            "      }",
            "    }",
            "  } catch (e) {}",
            "}",
            "var b = document.body;",
            "var fp = b ? (b.getElementsByTagName('*').length + ':' + (b.innerText || '').length) : 'no-body';",
            "return {busy: busy.join('; '), fp: fp};");

    static final class Result {
        final String busyReason;   // null when idle
        final String fingerprint;

        Result(String busyReason, String fingerprint) {
            this.busyReason = busyReason;
            this.fingerprint = fingerprint;
        }
    }

    private WebViewIdleProbe() {
    }

    static Result check(WebDriver driver, List<String> webLoaderCss) {
        Object raw = ((JavascriptExecutor) driver).executeScript(SCRIPT, webLoaderCss);
        if (!(raw instanceof Map)) return new Result("webview probe returned no data", null);
        Map<?, ?> m = (Map<?, ?>) raw;
        String busy = String.valueOf(m.get("busy"));
        return new Result(busy.isEmpty() || "null".equals(busy) ? null : busy, String.valueOf(m.get("fp")));
    }
}

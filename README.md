# Mobile page-stability sync for Appium

This module is the mobile counterpart of the web CDP "wait until page is stable" sync. It works on Android and iOS, in native and hybrid apps. Test cases contain no waits: every action waits for the screen to settle first.

## The problem it solves

- Loaders appear on almost every screen, and there are 20–25 of them, each with its own XPath.
- The target element is found while a loader is still showing, so taps are lost (for example, a dropdown that never opens). This is why the overnight regression run passed only 15%.
- Appium exposes no network or CDP access, so "network idle" can't be measured the way it is on web.

## How it decides "stable"

Instead of network idle, it waits for what a user would see as "done loading". It samples the screen repeatedly, and the next step runs only when every signal below has held for a quiet period (700 ms by default).

| Signal | How | What it catches |
|---|---|---|
| No loader visible | One `getPageSource()` call; **all** loader XPaths are evaluated locally on that snapshot, along with generic detection (ProgressBar / ActivityIndicator classes, loader-like ids, "Loading…" / "Please wait" text) | The 20–25 known loaders, plus new ones nobody has added yet |
| Element tree not changing | Structural fingerprint of the page source (ignores focus and caret) | Content still rendering after the API returns, and layout still moving |
| Pixels not changing | Two consecutive screenshots, downscaled and compared, with the status bar masked and a 0.2% tolerance | Lottie, canvas, Flutter and custom spinners that leave no trace in the element tree |
| Hybrid / WEBVIEW context | Injected JS checks `readyState`, pending XHR and fetch calls, `jQuery.active`, Angular stability, and visible web loaders (`ion-loading`, `[aria-busy]`) | Web loaders and API calls inside the webview |
| **API calls in flight** (optional, Mobile DevTools) | A proxy between the device and the backend counts open API requests, like CDP's Network domain on web. See [Mobile DevTools](#mobile-devtools-cdp-style-network-for-mobile) | Real network idle for native and hybrid screens |

The quiet period also covers the gap between a tap and the loader appearing. If the loader shows up 300 ms after the tap, the change resets the window, so the next step can't slip through early.

Why one page-source call matters: 25 separate "wait till not present" checks cost 25 Appium round trips per step. Here, the whole list costs one call, and you can add loaders without slowing anything down. Appium evaluates XPath against this same XML, so the existing XPaths work unchanged.

## Files

```
src/main/java/com/framework/mobile/stability/
  MobilePageStability.java   waitUntilStable(): the sync itself
  StableMobileActions.java   click/type/getText/tap that sync first and retry on stale/intercepted
  StabilitySyncListener.java optional zero-touch hook into the driver (java-client 8.2+ proxies)
  PageSourceAnalyzer.java    loader detection + fingerprint on a page-source snapshot (pure Java)
  ScreenDiff.java            screenshot comparison (pure Java)
  StabilityTracker.java      the decision rule / quiet window (pure Java)
  WebViewIdleProbe.java      JS idle probe for hybrid webviews
  StabilityConfig.java       every tunable; loads mobile-stability.properties
  BusySignal.java            hook for extra "still loading" signals (network, app flags)
  StabilityObserver.java     hook to watch every check live (used by LiveReport)
src/main/java/com/framework/mobile/network/       Mobile DevTools (CDP-style network)
  MobileDevTools.java        client: status(), events, addListener(), waitForNetworkIdle(), reset()
  NetworkBusySignal.java     feeds API calls in flight into the sync
  LiveReport.java            sends loader TRUE/FALSE, current step and waits to the dashboard
  NetworkEvent.java / NetworkStatus.java
  AndroidDeviceProxy.java    points an Android device/emulator at the proxy and back (adb)
proxy/
  mobile_devtools.py         mitmproxy add-on: counts API calls, serves the CDP-style API + dashboard
  dashboard.html             the live dashboard (served at http://localhost:8099/)
  requirements.txt
src/main/resources/
  mobile-stability.properties  all keys with defaults and comments
  mobile-loaders.txt           paste the existing 20-25 loader XPaths here
```

Dependency: `io.appium:java-client` 8.2 or later (developed against the 9.x API). No other libraries are needed.

## Integration (choose one)

### A. Through your keyword / action layer (recommended)

Route the recorded steps' click, type, select and getText through `StableMobileActions`:

```java
StabilityConfig cfg = StabilityConfig.fromProperties(Path.of("config/mobile-stability.properties"));
StableMobileActions actions = new StableMobileActions(driver, cfg);
actions.sync().applyRecommendedDriverSettings();   // optional, see Tuning

actions.click(AppiumBy.id("com.ncba.app:id/account_dropdown"));
actions.type(AppiumBy.id("com.ncba.app:id/amount"), "1500");
String balance = actions.getText(AppiumBy.id("com.ncba.app:id/balance"));
```

Each action syncs, finds the element (polling, and re-syncing in between), acts, and on a stale, intercepted or not-interactable element syncs again and retries. After this, remove the per-test loader waits and hard sleeps.

### B. Zero-touch driver hook

Use this when the steps call the driver directly (page objects, helpers):

```java
StabilitySyncListener listener = new StabilitySyncListener(cfg);
AndroidDriver driver = io.appium.java_client.proxy.Helpers.createProxy(
        AndroidDriver.class, new Object[]{serverUrl, options},
        new Class[]{URL.class, Capabilities.class}, listener);
listener.attach(driver);
```

Every `findElement` and `findElements` call then waits for a stable screen. Elements cached earlier (such as PageFactory fields) aren't re-synced, so route those through option A. Don't combine A and B on the same driver, or every step waits twice.

### Steps that must not wait

To assert that a loader is shown, call `listener.setEnabled(false)` around that step. With option A, use the driver directly for that step.

## Rollout plan for the R&D

1. Paste the 20–25 loader XPaths into `mobile-loaders.txt`. Any XPath that isn't valid XPath 1.0 is logged at startup and skipped.
2. Run the overnight suite with `failOnTimeout=false`. Every sync that takes over 2 s is logged with what it waited for, for example `waited for: [xpath //…progress_overlay -> …]`.
3. Look for timeouts in the log. Each one names its cause:
   - `loader visible … id=X` on a screen that's actually done means X is a permanent widget. Add it to `ignoreLoaderIdRegex`.
   - `element tree still changing` on a screen with a countdown means you should add its id to `ignoreChangeIdRegex`.
   - `screen still changing` on a screen with an auto-scrolling banner, video or animated illustration means you should add its area to `ignoreRegionsPercent`.
4. Compare the pass rate and total time against the current 15%. Then set `failOnTimeout=true` so real hangs fail fast with a clear reason.

## Tuning

| Situation | Change |
|---|---|
| Steps still occasionally run before the loader appears | Raise `quietPeriodMs` to 1000 |
| Sync feels slow on simple screens | Lower `quietPeriodMs` to 500; check `applyRecommendedDriverSettings()` |
| iOS screens slow to sample | Keep `useFullPageSource=auto` (iOS uses one combined loader query plus screenshots) |
| Spinner with no id or class is missed | It's still caught by the screenshot check; keep `screenshotCheck=true` |
| You disable device animations | Spinners stop moving, so the screenshot check can't see them. The loader XPaths and generic detection become the main signal, so make sure every loader is listed. |

`applyRecommendedDriverSettings()`: Appium's own idle wait (`waitForIdleTimeout`, default 10 s) blocks every command while a spinner animates, which makes each sample slow. This sync replaces it, so the method shortens it (to 100 ms on UiAutomator2 and 1 s on XCUITest). Measure on your devices before making it the default.

## Cost

A screen that's already stable costs about one quiet period plus two samples, roughly 1 s, before each step. That's still well under typical hard waits, and it removes the manual clicking. A screen with a loader costs exactly as long as the loader is shown, plus the quiet period.

## Mobile DevTools: CDP-style network for mobile

On web, Selenium's CDP sees every request from inside the browser. Appium has nothing like that, so Mobile DevTools watches from the network instead. The device's traffic goes through a proxy on the test machine, which records each API call starting and finishing and serves the result to the framework.

```
Device / emulator ──► mitmproxy + mobile_devtools.py ──► NCBA backend
                              │  :8099  /status  /events  /reset
                              ▼
            MobileDevTools (Java) ──► NetworkBusySignal ──► MobilePageStability
```

| Web (Selenium CDP) | Mobile DevTools |
|---|---|
| `devTools.addListener(Network.requestWillBeSent(), …)` | `devTools.addListener(e -> …)` with `REQUEST_WILL_BE_SENT`, `LOADING_FINISHED`, `LOADING_FAILED` |
| in-flight counter built from those events | `devTools.status().inflight` (pending calls listed with URL and age) |
| wait until 0 in flight for N ms | `devTools.waitForNetworkIdle(quiet, timeout)`, or automatically in every step via `NetworkBusySignal` |

### 1. Start the proxy (test machine)

```
pip install -r proxy/requirements.txt
mitmdump -s proxy/mobile_devtools.py --listen-port 8080 \
  --set devtools_include='ncbagroup\.com|api\.ncba' \
  --set devtools_port=8099
```

- `devtools_include` is a regex searched in each call's full URL. Only matching calls are counted. Set it to the real API domains so CDN, analytics and third-party SDKs can't keep the count above zero.
- `devtools_exclude` is also searched in the full URL, so it can drop calls by path. By default it drops common analytics and crash SDKs (Firebase, Crashlytics, AppsFlyer, Sentry and others). Add background calls that never stop, such as a notifications poll or heartbeat, to it. Setting it replaces the default list, so keep the defaults in your value: `--set devtools_exclude='crashlytics|firebaselogging|appsflyer|sentry\.io|/notifications/poll|/heartbeat'`.
- `devtools_long_ms` (default 30000): requests open longer than this (websockets, long-polling) are moved to `longRunning` and stop counting as in flight, so they can't block a run.

### 2. Point the device at the proxy

- **Android emulator:** `AndroidDeviceProxy.enable(udid, "10.0.2.2", 8080)` before launching the app, and `AndroidDeviceProxy.disable(udid)` in teardown, including on failure. For a real Android device, use the test machine's LAN IP instead of `10.0.2.2`.
- **iOS simulator:** uses the Mac's proxy settings.
- **Real iPhone:** set the proxy under Settings > Wi-Fi.

### 3. Make the app trust the proxy (the one thing NCBA has to provide)

The proxy decrypts HTTPS, so the app must accept its certificate (`~/.mitmproxy/mitmproxy-ca-cert.pem`). Banking apps don't by default, so a **QA build** must do two things:

- **Turn off certificate pinning** in the QA flavour (OkHttp `CertificatePinner`, any `<pin-set>`, iOS pinning code).
- **Trust user-installed certificates.** On Android, the QA flavour's network security config:

  ```xml
  <!-- res/xml/network_security_config.xml (QA flavour only) -->
  <network-security-config>
    <base-config>
      <trust-anchors>
        <certificates src="system" />
        <certificates src="user" />
      </trust-anchors>
    </base-config>
  </network-security-config>
  ```

  Then install the mitmproxy CA on the device. On iOS, install the CA profile and enable it under Settings > General > About > Certificate Trust Settings.

Production builds are unchanged. Without this, the app's calls fail through the proxy, so don't enable the proxy against a store build.

### 4. Wire it into the sync

```java
MobileDevTools devTools = MobileDevTools.connect("http://localhost:8099");
StableMobileActions actions = new StableMobileActions(driver, cfg);
actions.sync().addBusySignal(new NetworkBusySignal(devTools));

// per test case
devTools.reset();                       // forget calls left over from the previous test
devTools.addListener(e -> log.debug("net " + e));   // optional: CDP-style event log for reports
```

Every step now waits until no loader is visible, the screen has stopped changing **and** no API call is open, all for the quiet period. If the proxy is down, the sync logs it once and carries on with the screen checks, so a proxy problem never hangs the suite.

### Verified here

The proxy add-on and Java client were run together against a slow local API, over both HTTP and HTTPS:

- 2 parallel calls showed as 2 in flight, with the analytics call ignored.
- `waitForNetworkIdle` returned 2.5 s after start: the 2 s slowest call plus the 0.5 s quiet period.
- Listeners received 2 request-started and 2 finished events, with status and duration.
- A failed call was reported and didn't stay counted.
- A 7 s long-poll was moved to `longRunning`.
- Waiting returns false on timeout and logs the call still pending.

The device side (proxy settings, CA trust, pinning) can only be checked on NCBA's QA build.

### 5. Live dashboard and true/false checks

Open **http://localhost:8099/** while the automation runs. It updates every 0.6 s.

| Part | What it shows |
|---|---|
| **API call in progress** | `TRUE` (amber) while any tracked API call is open, with how many and which ones; `FALSE` (green) with how long the app has been idle |
| **Loader visible** | `TRUE` with the exact loader (which XPath or heuristic matched), or `FALSE`, plus when the framework last checked |
| **Current step** | The test step running now, and what it is waiting for (a loader, N API calls, screen still changing) |
| **API calls** | Every call: time, method, URL, status (in progress / 2xx / 4xx / 5xx / failed), duration, and the test step running when it started. Filter by text, or show only in-progress / failed calls |
| **Call detail** | Click a call: full URL, start, finish and duration, request and response headers, request and response bodies (JSON pretty-printed) |
| **Sync log** | Timeline of steps, loader shown / loader gone, "stable after 4.8 s, waited for: …", and timeouts |

Buttons: **Pause** (freeze the view), **Clear** (start fresh, same as `devTools.reset()`), **Export JSON** (download everything for a bug report).

Connect the framework to it:

```java
LiveReport live = new LiveReport(devTools);
actions.sync().addObserver(live);     // loader TRUE/FALSE + what each step waits for
actions.onStep(live::step);           // current step name (typed text is never sent)
live.note("Test case: Login and view accounts");   // optional line in the sync log
```

True/false in code, at any moment:

```java
boolean apiRunning    = devTools.isApiCallInProgress();      // any API call open right now?
boolean loaderShowing = actions.sync().isLoaderVisible();     // one immediate check, no waiting
String  whichLoader   = actions.sync().currentLoader();       // null when no loader
NetworkStatus net     = devTools.status();                    // count, pending calls, idle time
```

**Masking.** The proxy masks secrets before anything reaches the dashboard or the export: passwords, PIN/MPIN, OTP, CVV, tokens, Authorization and Cookie/Set-Cookie headers, API keys, card numbers and session ids, in headers, JSON fields, form fields and URL query parameters. Yes/no flags (such as `otpRequired: false`) stay readable. Extend it with `--set devtools_mask='…'`, or turn off body capture with `--set devtools_bodies=false`. The dashboard listens on 127.0.0.1 only. Use `--set devtools_host=0.0.0.0` only if it must be opened from another machine.

**When the loader tile updates.** API calls are seen by the proxy the moment they happen. The loader can only be seen when the framework looks at the screen: before every step, and several times a second while a step is waiting. Between steps, or after the run ends, the tile shows the last check and how long ago it was.

Verified here with real framework code, a real proxy and simulated device screens. A login call (3 s) followed by accounts and offers calls showed `TRUE` / `TRUE` mid-run, with the exact loader and calls. The dropdown step was held until every call and the loader had finished, then both tiles showed `FALSE`. The password, PIN, token, cookie and Authorization header were masked in the call detail.

## Limits and next options (if R&D needs more than this)

- **App test hook.** The NCBA dev team could expose an invisible accessibility element such as `qa_busy` while any API call is in flight. Add its XPath to `mobile-loaders.txt`. This is the most reliable option of all.
- **Espresso driver (Android).** It synchronises with the app's main thread and idling resources natively. It's worth a spike if the apps can be rebuilt for it.
- The webview XHR/fetch counter sees only calls that start after it's injected, and a full page navigation resets it. That's why it's one signal among several, and the quiet period still applies.

## Verification done

The detection and decision logic (loader XPaths evaluated locally, generic loaders, hidden and zero-size loaders ignored, fingerprint ignoring focus, countdown exclusion, iOS source, status-bar and caret tolerance versus spinner detection, quiet-window reset on a late loader, timeout reasons, config loading, plus the Mobile DevTools JSON parsing) is covered by 19 unit tests that pass. The Mobile DevTools proxy and client were also tested end to end (see above). The Appium-facing classes (`MobilePageStability`, `StableMobileActions`, `StabilitySyncListener`, `WebViewIdleProbe`) were compiled against stand-ins of the Selenium and java-client signatures, not the real jars, and haven't been run against a device. Run `mvn test` in your environment, then do a first device run (step 2 of the rollout plan).

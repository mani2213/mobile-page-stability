# Mobile page-stability sync: R&D report

Dec 8, 2026

## Summary

Mobile tests fail because they act on elements while the screen is still loading, and Appium has no CDP to tell when loading has finished. Two layers were built to replace it.

- **Layer 1, screen-based sync.** Before every action the framework waits until no loader is visible and the screen has stopped changing. It needs nothing from the app team and can be trialled now.
- **Layer 2, Mobile DevTools.** A proxy between the device and the backend counts API calls in flight, shows them on a live dashboard, and holds the Appium script until the loader API has finished.

The main finding from the device trial: Layer 2 cannot read the calls of store builds. On a Samsung phone, YouTube, Zoom and Google Play services all refused the proxy's certificate. Layer 2 therefore needs a QA build of the NCBA app that trusts user certificates and has certificate pinning off.

Recommendation: the development team tests Layer 1 on the regression suite first. If failures remain, the client provides a QA build so that Layer 2 can be used.

Status: Layer 2 has been run end to end on a real iPhone. An Appium script in Safari held its next step until a slow API call had finished, and the calls showed on the live dashboard. Layer 1 has been tested in a lab setup only, and nothing has been run against the NCBA app yet.

## Problem

In an internal overnight mobile regression run on the NCBA applications, about 85% of test cases failed and 15% passed. The common cause is timing: a step finds its element while a loader is still showing, and the interaction fails.

- Loaders appear on almost every screen. There are 20 to 25 different loaders, each with its own XPath.
- A dropdown click, for example, fails while the API calls behind the loader are still running.
- Testers currently click manually whenever a loader appears, to get projects signed off.

The existing waits do not solve it.

| Workaround | Why it fails |
| --- | --- |
| "Wait till element not present" for each loader in every test | Up to 25 Appium calls per step, and constant upkeep as loaders change |
| Hard, smart or explicit waits | Loader time varies by API and network, so a fixed wait is either too long or too short |
| Waiting for the target element to be displayed | The element is often displayed under the loader, so the tap is intercepted or lost |

One more cause sits behind the intermittent failures. The app starts its API call and shows the loader a moment after the tap. A check made in that gap sees no loader and lets the next step run early.

The requirement is a framework-level "wait until page is stable" for native and hybrid apps, so that a recorded test case runs through with no waits added by the user.

## Why the web approach does not carry over

The web sync works because Selenium's CDP sees every network request from inside the browser. It counts requests in flight and waits until the count stays at zero. Mobile has no equivalent.

- **CDP belongs to Chromium browsers.** It is a channel into the browser engine. Native mobile screens have no browser engine.
- **Appium sees screens, not network calls.** UiAutomator2 on Android and XCUITest on iOS expose elements and text. They do not expose the app's HTTP traffic.
- **Hybrid apps help only in part.** Android webviews are Chromium, but Appium's Java client does not offer Selenium's DevTools API on mobile drivers, and it would cover only the web part of the app. iOS webviews use WebKit, which has no CDP.

Network visibility on mobile therefore has to come from outside Appium: from the network (a proxy) or from inside the app (a test hook added by its developers).

## Approaches evaluated

Seven approaches were assessed. Two were built, one is recommended as a request to NCBA, and four were rejected or parked.

| Approach | Sees API calls | Needs from the app team | Works on store builds | Verdict |
| --- | --- | --- | --- | --- |
| Screen-based sync: loader detection plus screen-change checks | No | Nothing | Yes | Built (Layer 1) |
| Proxy that counts API calls (mitmproxy plus add-on) | Yes | QA build that trusts user certificates, pinning off | No | Built (Layer 2) |
| App test hook: hidden `qa_busy` element while any call is open | Yes, all of them | About a day of developer work in QA builds | No, QA builds only | Recommended to request; most reliable |
| Rooted emulator with the proxy certificate as a system certificate | Yes, for apps without pinning | Nothing | Only apps without pinning | Parked; a banking app is likely to pin |
| CDP inside Android webviews | Web part only | Webview debugging on | No | Rejected; no iOS support, no Java client support |
| Counting open TCP connections on the device | No | Nothing | Yes | Rejected; apps keep connections open while idle |
| Reading the app's HTTP log lines from the device log | Yes | HTTP logging already on in the build | No | Fallback only if such a build exists |

The Espresso driver on Android was also noted. It synchronises with the app's own idle state, but it needs the app rebuilt for it and has no iOS counterpart, so it was not pursued.

## Layer 1: screen-based sync

Layer 1 waits for what a user would see as "done loading". Before every action it samples the screen repeatedly, and the step runs only when every check below has held for a quiet period of 700 ms.

| Check | How it works | What it catches |
| --- | --- | --- |
| No loader visible | One page-source call per sample; all loader XPaths are evaluated on that snapshot locally, plus generic detection of spinner classes, loader-like ids and "Loading" or "Please wait" text | The 20 to 25 known loaders, and new ones nobody has listed |
| Element structure unchanged | A fingerprint of the visible elements, ignoring focus and the text cursor | Content still rendering after the API returns |
| Screen pixels unchanged | Two consecutive screenshots compared, with the status bar masked and 0.2% of pixels tolerated | Animated loaders with no XPath (Lottie, canvas, custom drawn) |
| Webview idle (hybrid screens) | Injected JavaScript checks page load state, open XHR and fetch calls, Angular or jQuery activity, and web loaders | Loading inside webviews |

Design points:

- **One call for all loaders.** Checking 25 loaders costs one Appium call per sample, not 25. The existing XPaths work unchanged, because Appium evaluates XPath on the same page source.
- **The quiet period closes the tap-to-loader gap.** A loader that appears 300 ms after the tap restarts the quiet period, so the next step cannot run early.
- **Retry on interference.** If an element goes stale or a click is intercepted, the action layer syncs again and retries, twice by default.
- **Exclusions by configuration.** Permanent progress bars, countdown timers and auto-scrolling banners can be excluded by id or screen region, so they do not block steps.
- **On iOS** the default mode uses one combined loader query plus screenshots, because the full page source can be slow there.

Integration takes one of two forms. Recorded steps can be routed through `StableMobileActions` (click, type, read text). Or `StabilitySyncListener` can be attached to the driver so every element lookup waits first, with no test changes.

Cost: about 1 s per step on a screen that is already stable (one quiet period plus two samples). On a loading screen the wait is the loader's own duration plus the quiet period.

## Layer 2: Mobile DevTools

Layer 2 gives Appium tests the network view that CDP gives web tests. The device's traffic goes through mitmproxy on the test machine, and an add-on records each API call starting and finishing.

| Web (Selenium CDP) | Mobile DevTools |
| --- | --- |
| Listen for request started, finished, failed | `devTools.addListener(...)` with the same three events, plus URL, status and duration |
| In-flight request counter | `devTools.status().inflight`, with the list of open calls |
| Wait for network idle | `devTools.waitForNetworkIdle(quiet, timeout)` |
| Wait for one specific API | `devTools.waitUntilApiDone("/auth/login", quiet, timeout)` |
| True or false at any moment | `devTools.isApiCallInProgress()` and `isApiCallInProgress("/auth/login")` |

**Holding the script on the loader API.** After the action that triggers the loader, `waitUntilApiDone` blocks until no call matching the given path has been open for the quiet period. The next element is touched only then, whether or not it is already displayed. The quiet period counts from the moment the wait starts, so a call that begins shortly after the tap is still caught.

**Automatic use in every step.** `NetworkBusySignal` feeds the in-flight count into Layer 1. Every step then waits for no loader, no screen change and no open API call. If the proxy is down, the sync logs it once and continues on the screen checks.

**Live dashboard** at `http://localhost:8099/`, refreshed every 0.6 s:

- API call in progress: TRUE or FALSE, with the open calls.
- Loader visible: TRUE or FALSE, with the loader that matched, as reported by the framework on each check.
- The current test step and what it is waiting for.
- Every API call with time, method, URL, status and duration; a detail view with headers and bodies.
- A list of servers whose connections the proxy could not read.
- A sync log of steps, loaders shown and gone, wait durations and timeouts; export of everything as JSON.

**Filtering.** `devtools_include` and `devtools_exclude` are patterns matched against the full URL. Analytics and crash-reporting hosts are excluded by default, and background calls such as a notifications poll can be excluded by path. Calls open longer than 30 s (websockets, long polling) stop counting.

**Masking.** Passwords, PINs, OTPs, CVV, tokens, cookies, Authorization headers and card numbers are masked by the proxy before they reach the dashboard or the export. The dashboard listens on the local machine only by default.

## Testing and results

The logic and the proxy passed in a lab setup, and the API wait then ran on a real iPhone through Appium. The lab setup was a real mitmproxy instance, the real Java client, a simulated backend API and simulated device screens.

| What was tested | Result |
| --- | --- |
| Unit tests of loader detection, fingerprinting, screenshot comparison, the quiet-period rule and config loading | 19 of 19 pass |
| Two parallel API calls plus one analytics call | 2 counted in flight; analytics ignored |
| Wait for network idle, slowest call 2 s, quiet period 0.5 s | Returned after 2.5 s |
| API call starting 250 ms after the tap, running 2 s, quiet period 0.7 s | Wait held for 2.96 s |
| Wait for the login API only, with a 6 s background poll open | Returned after 2.08 s; poll ignored |
| Failed call, and a 7 s long poll | Failed call cleared from the count; long poll not counted |
| HTTPS call through the proxy with a trusted certificate | Counted and readable |
| App that does not trust the proxy certificate | Listed by server name under unreadable connections |
| Full flow: login (3 s), then accounts and offers calls, with a loader | Dashboard showed TRUE and TRUE mid-run; the dropdown step ran only after all calls and the loader had finished |
| Masking | Password, PIN, access token, cookie and Authorization header masked in the call detail |

One measurement note: the quiet period can come out up to 0.1 s shorter than configured, because the client polls the proxy every 0.1 s.

**Device trial, Android (Samsung SM-M176B over USB).** The proxy was connected through the USB cable with `adb reverse`, which avoids Wi-Fi and VPN dependencies. The phone's traffic reached the proxy. YouTube, Zoom, Glance and Google Play services all refused the proxy's certificate, so none of their calls were readable, and Zoom had no connectivity while the proxy was on.

**Device trial, iOS.** Completed on a real iPhone over Wi-Fi, as reported by the tester. The demo script opened a form page in Safari, started an 8-second API call, and typed into the already-visible field only after the call had finished. The API calls appeared on the live dashboard. Setup needed four one-time steps: a development team selected for WebDriverAgent in Xcode, the developer profile trusted on the iPhone, Web Inspector turned on for Safari, and the proxy certificate installed with full trust switched on.

**Not yet done.** The Layer 1 classes (loader detection and screen-change checks through Appium) have not been run in an Appium session on a device. The Android Appium run was not confirmed; it stopped at installing the UiAutomator2 driver. Nothing has been run against the NCBA app. The project needs Java 11 or later; the test project was moved from Java 8 to Java 17 for this.

## Key finding: store builds cannot be read

A proxy cannot read the backend calls of a store build. It sees which servers the app connects to and when, but not the URL, status or content.

Android apps trust only system certificates unless the developer opts in to user-installed ones. Store builds do not opt in. Many apps, banking apps among them, also pin their own server's certificate, which rejects any proxy.

| Traffic source | What the proxy shows |
| --- | --- |
| Chrome on the phone | Everything: URL, status, timing, headers, bodies |
| QA or debug build that trusts user certificates, pinning off | Everything |
| Store build | Server name and connection attempts only |
| App that ignores the device proxy setting (Flutter apps are the usual case) | Nothing, unless the proxy runs in WireGuard mode |

**What the NCBA QA build must contain.** Two changes, in the QA flavour only. Production builds stay unchanged.

1. Certificate pinning turned off.
2. User-installed certificates trusted. On Android this is the network security config:

```xml
<network-security-config>
  <base-config>
    <trust-anchors>
      <certificates src="system" />
      <certificates src="user" />
    </trust-anchors>
  </base-config>
</network-security-config>
```

On iOS the proxy certificate is installed as a profile and given full trust in Settings, and the app's pinning code must be off in the QA build.

**The alternative with no proxy.** The NCBA developers add a counter of open API calls to QA builds and show a hidden `qa_busy` element while the count is above zero. One line in the loader file makes Layer 1 wait on it. This needs no certificates or device setup, and it sees every call.

## Risks and limits

| Risk | Effect | Mitigation |
| --- | --- | --- |
| NCBA does not provide a QA build | Layer 2 cannot see the app's API calls | Run on Layer 1 alone; request the `qa_busy` hook as the alternative |
| Layer 1 not yet run on a device | Compile or behaviour differences may appear on first use | Run `mvn test`, then one failing test on a device, before any wider rollout |
| Background calls that never stop (polling, heartbeat) | Every step waits until timeout | Exclude them by URL path after one logged run |
| Screens that never stop changing (OTP countdown, banners, video) | Layer 1 waits until timeout | Exclude by element id or screen region; each timeout logs its cause |
| Permanent progress bars mistaken for loaders | Steps wait until timeout | Add their ids to the loader ignore list |
| Device animations turned off | Frozen spinners are invisible to the screenshot check | Keep the loader XPath list complete |
| Loader appears with no API call, or API finishes before the screen renders | Either layer alone can release a step early | Use both layers together |
| Proxy left on after a session | The device has no internet; store apps fail while it is on | Turn the proxy off in teardown, including on failure; use a dedicated test device |
| Sensitive banking data in captured calls | Exposure through the dashboard or exports | Masking is on by default; dashboard is local only; treat exports as confidential |
| Per-step overhead of about 1 s on stable screens | Longer runs than a zero-wait ideal | Tune the quiet period; compare against current hard waits |
| iOS page source and screenshots slower on real devices | Longer syncs than on Android | Default iOS mode avoids the full page source; measure on target devices |

Appium's own idle wait (10 s by default) may also slow each sample while a spinner animates. Shortening it is supported through `applyRecommendedDriverSettings()`, but its effect has not been measured.

## Recommendation and next steps

The development team tests Layer 1 on the regression suite first. The client is asked for a QA build only if Layer 1 alone does not fix the failures. Layer 1 needs nothing from NCBA and addresses the failure cause directly. Layer 2 adds certainty about API calls once a QA build exists.

| # | Step | Depends on |
| --- | --- | --- |
| 1 | Add the module to the framework and run `mvn test` against the real Appium libraries | Nothing |
| 2 | Collect the loader XPaths per platform (Android and iOS differ) into the loader file | Step 1 |
| 3 | Probe run on one screen: confirm loader TRUE and FALSE and measure time per check | Step 2 |
| 4 | Convert one frequently failing test (the dropdown case), remove its waits, run it 5 times, compare with before | Step 3 |
| 5 | Overnight run of a subset with timeouts logged, not failed; add exclusions from the sync log | Step 4 |
| 6 | Compare pass rate and run time against the 15% baseline; turn on fail-on-timeout | Step 5 |
| 7 | Share the results and the ETA | Step 6 |
| 8 | Only if failures remain: the client provides a QA build (pinning off, user certificates trusted) or the `qa_busy` hook | Step 6 results |
| 9 | With the QA build: one logged run through the proxy to list background calls, then turn on Layer 2 | Step 8 |

Steps 1 to 7 are testing by the development team. Steps 3 and 4 decide whether the approach holds on real devices, so the ETA should be set after them.

## Open questions for NCBA

- Can NCBA provide Android and iOS QA builds with certificate pinning off and user certificates trusted?
- If not, can their developers add the `qa_busy` hook to QA builds?
- Which calls does the app make continuously in the background (polling, heartbeat, analytics)?
- Are the apps native, hybrid or Flutter? Flutter apps ignore the device proxy setting and need a different capture mode.
- On iOS 16.4 and later, are the app's webviews marked inspectable in QA builds? Appium needs this to switch into them.

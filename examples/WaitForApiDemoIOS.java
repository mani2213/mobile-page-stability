package com.POM;

import com.framework.mobile.network.MobileDevTools;
import io.appium.java_client.ios.IOSDriver;
import io.appium.java_client.ios.options.XCUITestOptions;
import org.openqa.selenium.By;
import org.openqa.selenium.JavascriptExecutor;
import org.openqa.selenium.WebElement;

import java.net.URL;
import java.time.Duration;

/**
 * iOS real-device version of WaitForApiDemo: do not touch an element while the "loader API"
 * is still running, even though the element is already visible.
 *
 * Runs Safari on a real iPhone:
 *   1. opens a simple form page (https://httpbin.org/forms/post)
 *   2. starts a slow API call from the page (GET /delay/8, takes 8 seconds)
 *   3. shows that the input field is ALREADY displayed while the call is running
 *   4. waits until the call has finished
 *   5. only then types into the field
 *
 * Before running (the script cannot do these for you on iOS):
 *   - mitmdump is running on the Mac:
 *       mitmdump -s proxy/mobile_devtools.py --listen-port 8080 --set devtools_exclude=''
 *   - iPhone and Mac are on the same Wi-Fi, and the iPhone's Wi-Fi proxy is set to
 *       Manual, <Mac IP address>, port 8080
 *   - the mitmproxy profile is installed on the iPhone (http://mitm.it in Safari) AND
 *       full trust is switched on in Settings > General > About > Certificate Trust Settings
 *   - Appium server is running:  appium
 *   - Web Inspector is ON on the iPhone: Settings > Apps > Safari > Advanced > Web Inspector
 *
 * When finished: set the iPhone's Wi-Fi proxy back to Off, or it has no internet.
 */
public class WaitForApiDemoIOS {

    static final String APPIUM_URL = "http://127.0.0.1:4723";
    static final String DEVTOOLS_URL = "http://localhost:8099";
    static final String LOADER_API = "/delay";          // URL pattern of the API to wait for
    static final int API_SECONDS = 8;

    /** The iPhone's UDID (Finder > the iPhone > click the line under its name, or `xcrun xctrace list devices`). */
    static final String UDID = "PUT-YOUR-IPHONE-UDID-HERE";

    // WebDriverAgent signing. Fill these with the values your working iOS tests use.
    // Leave a value empty ("") to skip it.
    static final String XCODE_ORG_ID = "";                 // Apple Developer Team ID, 10 characters
    static final String XCODE_SIGNING_ID = "Apple Development";
    static final String WDA_BUNDLE_ID = "";                // e.g. com.yourcompany.WebDriverAgentRunner

    public static void main(String[] args) throws Exception {
        IOSDriver driver = null;
        try (MobileDevTools devTools = MobileDevTools.connect(DEVTOOLS_URL)) {
            devTools.reset();

            XCUITestOptions options = new XCUITestOptions().withBrowserName("Safari");
            options.setUdid(UDID);
            if (!XCODE_ORG_ID.isEmpty()) {
                options.setCapability("appium:xcodeOrgId", XCODE_ORG_ID);
                options.setCapability("appium:xcodeSigningId", XCODE_SIGNING_ID);
            }
            if (!WDA_BUNDLE_ID.isEmpty()) options.setCapability("appium:updatedWDABundleId", WDA_BUNDLE_ID);
            options.setCapability("appium:allowProvisioningDeviceRegistration", true); // register this iPhone automatically
            options.setCapability("appium:showXcodeLog", true);                        // print the real build error
            options.setCapability("appium:wdaLaunchTimeout", 120000);
            options.setCapability("appium:webviewConnectTimeout", 30000);              // time for Safari's Web Inspector to connect
            driver = new IOSDriver(new URL(APPIUM_URL), options);

            // 1. open the page and let its own loading finish
            driver.get("https://httpbin.org/forms/post");
            devTools.waitForNetworkIdle(Duration.ofMillis(700), Duration.ofSeconds(60));

            // 2. the "action that triggers the loader": a slow API call starts in the background
            long started = System.currentTimeMillis();
            ((JavascriptExecutor) driver).executeScript("fetch('/delay/" + API_SECONDS + "');");

            // 3. the element is already there and visible while the API is still running
            Thread.sleep(1000);
            WebElement name = driver.findElement(By.name("custname"));
            System.out.println("element displayed      = " + name.isDisplayed());
            System.out.println("API call in progress   = " + devTools.isApiCallInProgress(LOADER_API));

            // 4. hold here until the API call has been processed
            boolean done = devTools.waitUntilApiDone(LOADER_API, Duration.ofMillis(700), Duration.ofSeconds(60));
            long waited = System.currentTimeMillis() - started;
            System.out.println("API finished           = " + done + " (held the script for " + waited + " ms)");
            if (!done) throw new IllegalStateException("Loader API did not finish in 60 s");

            // 5. only now interact with the element
            name.sendKeys("typed after the API finished");
            System.out.println("API call in progress   = " + devTools.isApiCallInProgress(LOADER_API));
            System.out.println("Interacted " + (System.currentTimeMillis() - started) + " ms after the API started");
            Thread.sleep(3000);   // time to look at the phone
        } finally {
            if (driver != null) driver.quit();
            System.out.println("Remember: set the iPhone's Wi-Fi proxy back to Off.");
        }
    }
}

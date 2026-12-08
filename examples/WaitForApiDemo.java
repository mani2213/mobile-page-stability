import com.framework.mobile.network.MobileDevTools;
import io.appium.java_client.android.AndroidDriver;
import io.appium.java_client.android.options.UiAutomator2Options;
import org.openqa.selenium.By;
import org.openqa.selenium.JavascriptExecutor;
import org.openqa.selenium.WebElement;

import java.net.URL;
import java.time.Duration;
import java.util.concurrent.TimeUnit;

/**
 * Demo: do not touch an element while the "loader API" is still running, even though the
 * element is already visible.
 *
 * Runs Chrome on a USB-connected Android phone:
 *   1. opens a simple form page (https://httpbin.org/forms/post)
 *   2. starts a slow API call from the page (GET /delay/8, takes 8 seconds)
 *   3. shows that the input field is ALREADY displayed while the call is running
 *   4. waits until the call has finished
 *   5. only then types into the field
 *
 * Before running:
 *   - mitmdump is running:  mitmdump -s proxy/mobile_devtools.py --listen-port 8080 --set devtools_exclude=''
 *   - the mitmproxy CA certificate is installed on the phone (http://mitm.it)
 *   - Appium server is running and allowed to download a matching chromedriver:
 *       Appium 3:  appium --allow-insecure=uiautomator2:chromedriver_autodownload
 *       Appium 2:  appium --allow-insecure chromedriver_autodownload
 */
public class WaitForApiDemo {

    static final String APPIUM_URL = "http://127.0.0.1:4723";
    static final String DEVTOOLS_URL = "http://localhost:8099";
    static final String LOADER_API = "/delay";          // URL pattern of the API to wait for
    static final int API_SECONDS = 8;

    public static void main(String[] args) throws Exception {
        // Send the phone's traffic through the proxy over the USB cable.
        adb("reverse", "tcp:8080", "tcp:8080");
        adb("shell", "settings", "put", "global", "http_proxy", "127.0.0.1:8080");

        AndroidDriver driver = null;
        try (MobileDevTools devTools = MobileDevTools.connect(DEVTOOLS_URL)) {
            devTools.reset();

            UiAutomator2Options options = new UiAutomator2Options().withBrowserName("Chrome");
            options.setCapability("appium:chromedriverAutodownload", true);
            driver = new AndroidDriver(new URL(APPIUM_URL), options);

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
            // Always turn the proxy off, or the phone has no internet.
            adb("shell", "settings", "put", "global", "http_proxy", ":0");
        }
    }

    static void adb(String... args) throws Exception {
        String[] cmd = new String[args.length + 1];
        cmd[0] = "adb";
        System.arraycopy(args, 0, cmd, 1, args.length);
        Process p = new ProcessBuilder(cmd).inheritIO().start();
        if (!p.waitFor(20, TimeUnit.SECONDS) || p.exitValue() != 0) {
            throw new IllegalStateException("adb command failed: " + String.join(" ", cmd));
        }
    }
}

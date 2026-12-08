package com.framework.mobile.stability;

import io.appium.java_client.proxy.MethodCallListener;
import org.openqa.selenium.WebDriver;

import java.lang.reflect.Method;
import java.util.Set;

/**
 * Zero-touch option: plug the sync into the driver itself, so ANY code that finds elements
 * (page objects, recorded steps, helper libraries) waits for a stable screen first.
 *
 * <pre>{@code
 * StabilitySyncListener listener = new StabilitySyncListener(config);
 * AndroidDriver driver = io.appium.java_client.proxy.Helpers.createProxy(
 *         AndroidDriver.class,
 *         new Object[]{serverUrl, options},
 *         new Class[]{URL.class, Capabilities.class},
 *         listener);
 * listener.attach(driver);   // the sync must use the proxied driver
 * }</pre>
 *
 * Requires java-client 8.2+ (driver proxies). It intercepts driver-level calls only: elements
 * held from earlier finds (e.g. PageFactory fields) are not re-synced; route those through
 * {@link StableMobileActions}.
 */
public final class StabilitySyncListener implements MethodCallListener {

    private static final Set<String> SYNC_BEFORE = Set.of("findElement", "findElements");

    private final StabilityConfig config;
    private volatile MobilePageStability sync;
    private volatile boolean enabled = true;

    public StabilitySyncListener(StabilityConfig config) {
        this.config = config;
    }

    public void attach(WebDriver proxiedDriver) {
        this.sync = new MobilePageStability(proxiedDriver, config);
    }

    /** Turn off around steps that must not wait (e.g. asserting that a loader is shown). */
    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public MobilePageStability sync() {
        return sync;
    }

    @Override
    public void beforeCall(Object target, Method method, Object[] args) {
        MobilePageStability s = sync;
        if (s == null || !enabled || MobilePageStability.isSyncing()) return;
        if (SYNC_BEFORE.contains(method.getName())) s.waitUntilStable();
    }
}

package com.framework.mobile.stability;

import org.openqa.selenium.By;
import org.openqa.selenium.InvalidElementStateException;
import org.openqa.selenium.NoSuchElementException;
import org.openqa.selenium.StaleElementReferenceException;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.WebDriverException;
import org.openqa.selenium.WebElement;
import org.openqa.selenium.interactions.Interactive;
import org.openqa.selenium.interactions.Pause;
import org.openqa.selenium.interactions.PointerInput;
import org.openqa.selenium.interactions.Sequence;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * The action layer recorded test steps should go through. Every action:
 * <ol>
 *   <li>waits until the screen is stable (no loader, nothing changing),</li>
 *   <li>finds the element (polling, re-syncing in between),</li>
 *   <li>acts, and if the element went stale / was covered / was not interactable,
 *       re-syncs and retries ({@link StabilityConfig#actionRetries} times).</li>
 * </ol>
 * Wire your keyword executor's click/type/select/getText to these methods and remove the
 * per-test loader waits and hard sleeps.
 */
public class StableMobileActions {

    private final WebDriver driver;
    private final StabilityConfig config;
    private final MobilePageStability sync;
    private final List<Consumer<String>> stepListeners = new CopyOnWriteArrayList<>();

    public StableMobileActions(WebDriver driver, StabilityConfig config) {
        this.driver = driver;
        this.config = config;
        this.sync = new MobilePageStability(driver, config);
    }

    public MobilePageStability sync() {
        return sync;
    }

    /**
     * Called with a short name of every action before it runs ("click By.id: ...").
     * Typed text is never included. Use it to show the current step on the live dashboard:
     * {@code actions.onStep(live::step)}.
     */
    public StableMobileActions onStep(Consumer<String> listener) {
        stepListeners.add(listener);
        return this;
    }

    private void step(String name) {
        for (Consumer<String> l : stepListeners) {
            try {
                l.accept(name);
            } catch (RuntimeException ignored) {
                // reporting must never break a test
            }
        }
    }

    /** Waits for a stable screen, then for the element to be present and displayed. */
    public WebElement find(By by) {
        long deadline = System.currentTimeMillis() + config.elementTimeoutMs;
        WebDriverException last = null;
        while (true) {
            sync.waitUntilStable();
            try {
                List<WebElement> found = driver.findElements(by);
                for (WebElement e : found) {
                    if (e.isDisplayed()) return e;
                }
            } catch (StaleElementReferenceException e) {
                last = e;
            }
            if (System.currentTimeMillis() > deadline) {
                NoSuchElementException ex = new NoSuchElementException(
                        "Element not found/displayed after the screen was stable: " + by
                                + " (last sync: " + sync.lastResult() + ")");
                if (last != null) ex.addSuppressed(last);
                throw ex;
            }
        }
    }

    public void click(By by) {
        step("click " + by);
        withRetry("click " + by, () -> {
            find(by).click();
            return null;
        });
    }

    public void type(By by, String text) {
        step("type into " + by);
        withRetry("type into " + by, () -> {
            WebElement e = find(by);
            e.clear();
            e.sendKeys(text);
            return null;
        });
    }

    public String getText(By by) {
        step("read text of " + by);
        return withRetry("getText " + by, () -> find(by).getText());
    }

    public String getAttribute(By by, String name) {
        step("read " + name + " of " + by);
        return withRetry("getAttribute " + by, () -> find(by).getAttribute(name));
    }

    /** Presence check that does not throw; still waits for the screen to settle first. */
    public boolean isDisplayed(By by) {
        step("check displayed " + by);
        sync.waitUntilStable();
        try {
            for (WebElement e : driver.findElements(by)) if (e.isDisplayed()) return true;
        } catch (StaleElementReferenceException ignored) {
            // treat as not displayed
        }
        return false;
    }

    /** Tap at screen coordinates (used by click-by-image), after the screen is stable. */
    public void tapAt(int x, int y) {
        step("tap at " + x + "," + y);
        sync.waitUntilStable();
        PointerInput finger = new PointerInput(PointerInput.Kind.TOUCH, "finger");
        Sequence tap = new Sequence(finger, 1);
        tap.addAction(finger.createPointerMove(Duration.ZERO, PointerInput.Origin.viewport(), x, y));
        tap.addAction(finger.createPointerDown(PointerInput.MouseButton.LEFT.asArg()));
        tap.addAction(new Pause(finger, Duration.ofMillis(80)));
        tap.addAction(finger.createPointerUp(PointerInput.MouseButton.LEFT.asArg()));
        ((Interactive) driver).perform(List.of(tap));
    }

    private <T> T withRetry(String what, Supplier<T> action) {
        int attempts = 1 + Math.max(0, config.actionRetries);
        RuntimeException last = null;
        for (int i = 1; i <= attempts; i++) {
            try {
                return action.get();
            } catch (StaleElementReferenceException | InvalidElementStateException e) {
                // Covers ElementNotInteractableException and ElementClickInterceptedException
                // (both subclasses): a loader/overlay came back between find and act. Re-sync, retry.
                last = e;
            }
        }
        throw new WebDriverException("Failed to " + what + " after " + attempts + " attempts", last);
    }
}

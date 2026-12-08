package com.framework.mobile.network;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Points an Android device or emulator at the Mobile DevTools proxy, and back.
 * Call {@link #enable} before the app starts and {@link #disable} after the run (also on failure),
 * otherwise the device keeps sending traffic to a proxy that is gone.
 *
 * <p>Proxy host from the device's point of view: an emulator reaches the test machine at
 * {@code 10.0.2.2}; a real device needs the machine's LAN IP.
 *
 * <p>iOS: simulators use the Mac's own proxy settings; real iPhones need the proxy set in
 * Settings &gt; Wi-Fi (or an MDM profile). Neither is scripted here.
 */
public final class AndroidDeviceProxy {

    private AndroidDeviceProxy() {
    }

    public static void enable(String udid, String proxyHost, int proxyPort) {
        adb(udid, "shell", "settings", "put", "global", "http_proxy", proxyHost + ":" + proxyPort);
    }

    public static void disable(String udid) {
        adb(udid, "shell", "settings", "put", "global", "http_proxy", ":0");
    }

    private static void adb(String udid, String... args) {
        List<String> cmd = new ArrayList<>();
        cmd.add("adb");
        if (udid != null && !udid.isBlank()) {
            cmd.add("-s");
            cmd.add(udid);
        }
        cmd.addAll(List.of(args));
        try {
            Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
            if (!p.waitFor(20, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                throw new IllegalStateException("adb timed out: " + String.join(" ", cmd));
            }
            String out = new String(p.getInputStream().readAllBytes()).trim();
            if (p.exitValue() != 0) throw new IllegalStateException("adb failed: " + String.join(" ", cmd) + "\n" + out);
        } catch (IOException e) {
            throw new IllegalStateException("adb not found on PATH", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted running adb", e);
        }
    }
}

package org.telegram.messenger;

/**
 * OwpenGram: JNI bridge to the optional Rust redFlag wake engine.
 *
 * The native code is linked into libtmessages.49.so only when
 * prebuild/lib/<abi>/libowpengram_redflag.a exists. Without it these methods
 * throw UnsatisfiedLinkError, isAvailable() caches that, and RedFlagController
 * uses its Java socket supervisor instead.
 */
public final class RedFlagNative {

    private RedFlagNative() {
    }

    private static volatile Boolean available;

    public static boolean isAvailable() {
        Boolean cached = available;
        if (cached != null) {
            return cached;
        }
        boolean value;
        try {
            nativeWakeCount();
            value = true;
        } catch (UnsatisfiedLinkError error) {
            value = false;
        }
        available = value;
        return value;
    }

    public static boolean start(String host, int port, Runnable onWake) {
        if (host == null || host.isEmpty() || port <= 0 || onWake == null || !isAvailable()) {
            return false;
        }
        try {
            return nativeStart(host, port, onWake);
        } catch (Throwable t) {
            FileLog.e(t);
            return false;
        }
    }

    public static void stop() {
        if (!isAvailable()) {
            return;
        }
        try {
            nativeStop();
        } catch (Throwable t) {
            FileLog.e(t);
        }
    }

    public static boolean isRunning() {
        if (!isAvailable()) {
            return false;
        }
        try {
            return nativeIsRunning();
        } catch (Throwable t) {
            return false;
        }
    }

    public static long lastWakeMillis() {
        if (!isAvailable()) {
            return 0;
        }
        try {
            return nativeLastWakeMillis();
        } catch (Throwable t) {
            return 0;
        }
    }

    private static native boolean nativeStart(String host, int port, Runnable onWake);

    private static native void nativeStop();

    private static native boolean nativeIsRunning();

    private static native long nativeLastWakeMillis();

    private static native long nativeWakeCount();
}

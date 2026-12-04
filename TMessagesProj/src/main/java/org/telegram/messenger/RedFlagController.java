package org.telegram.messenger;

import android.content.SharedPreferences;

import org.telegram.owpengram.OwpengramServer;
import org.telegram.owpengram.OwpengramServers;
import org.telegram.tgnet.ConnectionsManager;

/**
 * OwpenGram's experimental "redFlag" receive path.
 *
 * Telegram's own push connection already receives updates without Firebase
 * Cloud Messaging while the process is alive. redFlag turns that connection on
 * and adds a socket supervisor: the Rust engine (when built) or a Java fallback
 * notices network changes early and asks the connection to refresh at once,
 * so a new message shows up without waiting for the next timer tick.
 */
public final class RedFlagController {

    public static final String KEY_ENABLED = "redFlagEnabled";
    public static final String KEY_RUST = "redFlagRust";

    private static boolean started;
    private static Thread javaProbeThread;
    private static volatile boolean javaProbeRunning;

    private RedFlagController() {
    }

    public static SharedPreferences preferences() {
        return MessagesController.getGlobalNotificationsSettings();
    }

    public static boolean isEnabled() {
        return preferences().getBoolean(KEY_ENABLED, false);
    }

    public static boolean isRustEnabled() {
        return preferences().getBoolean(KEY_RUST, true);
    }

    public static void setRustEnabled(boolean enabled) {
        preferences().edit().putBoolean(KEY_RUST, enabled).apply();
        if (isEnabled()) {
            stop();
            start();
        }
    }

    public static void setEnabled(boolean enabled) {
        preferences().edit().putBoolean(KEY_ENABLED, enabled).apply();
        if (enabled) {
            start();
        } else {
            stop();
        }
    }

    public static void startIfEnabled() {
        if (isEnabled()) {
            start();
        }
    }

    public static void start() {
        if (started) {
            return;
        }
        started = true;
        final int account = UserConfig.selectedAccount;
        // Receive without Firebase: enable the app's own MTProto push
        // connection instead of waiting for an FCM wake-up.
        MessagesController.getGlobalNotificationsSettings().edit().putBoolean("pushConnection", true).apply();
        MessagesController.getNotificationsSettings(account).edit().putBoolean("pushConnection", true).apply();
        ConnectionsManager.getInstance(account).setPushConnectionEnabled(true);
        MessagesController.getInstance(account).backgroundConnection = true;

        if (!isRustEnabled()) {
            return;
        }
        OwpengramServer server = OwpengramServers.getServerForAccount(account);
        if (server == null || server.host == null || server.host.isEmpty() || server.port <= 0) {
            return;
        }
        if (RedFlagNative.isAvailable()) {
            RedFlagNative.start(server.host, server.port, RedFlagController::onWake);
        } else {
            startJavaProbe(server.host, server.port);
        }
    }

    public static void stop() {
        started = false;
        RedFlagNative.stop();
        stopJavaProbe();
    }

    private static void startJavaProbe(final String host, final int port) {
        stopJavaProbe();
        javaProbeRunning = true;
        Thread thread = new Thread(() -> {
            long lastWake = 0;
            while (javaProbeRunning) {
                try (java.net.Socket socket = new java.net.Socket()) {
                    socket.connect(new java.net.InetSocketAddress(host, port), 10000);
                    socket.setSoTimeout(5000);
                    lastWake = wakeIfDue(lastWake);
                    while (javaProbeRunning) {
                        int read = socket.getInputStream().read();
                        if (read < 0) {
                            break;
                        }
                        lastWake = wakeIfDue(lastWake);
                    }
                } catch (Throwable ignore) {

                }
                lastWake = wakeIfDue(lastWake);
                for (int i = 0; i < 100 && javaProbeRunning; i++) {
                    try {
                        Thread.sleep(100);
                    } catch (InterruptedException e) {
                        return;
                    }
                }
            }
        }, "redflag-java-probe");
        thread.setDaemon(true);
        javaProbeThread = thread;
        thread.start();
    }

    private static long wakeIfDue(long lastWake) {
        long now = System.currentTimeMillis();
        if (now - lastWake < 5000) {
            return lastWake;
        }
        onWake();
        return now;
    }

    private static void stopJavaProbe() {
        javaProbeRunning = false;
        Thread thread = javaProbeThread;
        javaProbeThread = null;
        if (thread != null) {
            thread.interrupt();
        }
    }

    private static void onWake() {
        AndroidUtilities.runOnUIThread(() -> {
            if (!isEnabled()) {
                return;
            }
            ConnectionsManager.getInstance(UserConfig.selectedAccount).checkConnection();
        });
    }
}

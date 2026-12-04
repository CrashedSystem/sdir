package io.github.crashedsystem.sickdir;

import android.content.Context;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.concurrent.TimeUnit;

/**
 * Starts the daemon from the app when it is not already running.
 *
 * <p>The obstacle is the sandbox: this process cannot exec anything in Termux's home, and the
 * daemon is a Termux binary. fterm solved the same problem with a "keeper" - a file the app
 * writes and Termux polls - and that is the only channel available here too.
 *
 * <p>So this is a request, not a launch: {@code /sdcard/Download/sickdir-up} appears, the
 * keeper in Termux sees it and starts the daemon. The app then polls the port. When there is
 * no keeper, the user is told once, with the one command that fixes it - a silent 30-second
 * spinner would be worse than an honest message.
 */
final class Boot {

    private static final String REQUEST = "/sdcard/Download/sickdir-up";
    private static final String SHARED_TOKEN = "/sdcard/Download/sickdir-token";

    /** How long to wait for the daemon to answer after asking for it. */
    private static final long WAIT_MS = 4000;

    private Boot() {
    }

    /**
     * True when something is listening and answering with this token.
     *
     * <p>Runs off the UI thread; the health call has a 5 s connect timeout.
     */
    static boolean reachable(int port, String token) {
        try {
            Api api = new Api(port, token);
            api.health();
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Ask Termux to start the daemon, then wait briefly for it.
     *
     * @return true if the daemon answered within {@link #WAIT_MS}
     */
    static boolean requestStart(int port, String token) {
        if (reachable(port, token)) {
            return true;
        }
        writeRequest();
        long deadline = System.currentTimeMillis() + WAIT_MS;
        while (System.currentTimeMillis() < deadline) {
            try {
                TimeUnit.MILLISECONDS.sleep(400);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
            if (reachable(port, token)) {
                return true;
            }
        }
        return false;
    }

    private static void writeRequest() {
        File file = new File(REQUEST);
        try (OutputStream out = new FileOutputStream(file)) {
            out.write(("start " + System.currentTimeMillis() + "\n").getBytes("UTF-8"));
        } catch (Exception ignored) {
            // No all-files access, or no shared storage mounted. The caller reports the
            // consequence (the daemon did not come up), which is the part the user can act on.
        }
    }

    /** Whether a token file is readable, which is also how the keeper is discovered. */
    static boolean tokenPublished() {
        File file = new File(SHARED_TOKEN);
        return file.isFile() && file.canRead();
    }

    /** The command to show when the daemon cannot be started from here. */
    static String manualCommand() {
        return "sickdird start --detach";
    }
}

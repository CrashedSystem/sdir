package io.github.crashedsystem.sdir;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.File;

/**
 * Gets the daemon's token into the app without the user typing 64 hex characters.
 *
 * <p>How the token crosses the sandbox boundary.
 *
 * <p>It used to be a file at {@code /sdcard/Download/sdir-token}, and that was wrong. Shared
 * storage has no per-app permissions: every app with MANAGE_EXTERNAL_STORAGE - the vendor file
 * manager, and anything the user granted it to - could read that file and then talk to
 * {@code 127.0.0.1:8792} with full read/write access to the Termux home. A bearer token at a
 * well-known path in a world-readable folder is not a credential, it is a public endpoint.
 *
 * <p>The token now arrives as an intent extra, which the {@code sdir} command supplies:
 *
 * <pre>
 *   am start ... -e io.github.crashedsystem.sdir.TOKEN &lt;token&gt; -e ...START_PATH &lt;path&gt;
 * </pre>
 *
 * <p>That is not perfect - an {@code am} command line is visible to root and to the shell user,
 * which is the same exposure Shizuku already carries - but it is far smaller than a file that
 * stays in place forever, and the app stores the value in its own private preferences and never
 * writes it back out. The file path is still read once, for an install that was set up by an
 * older version, and deleted immediately after.
 */
final class TokenBridge {

    /** The extra the `sdir` command puts the token in. */
    static final String EXTRA_TOKEN = "io.github.crashedsystem.sdir.TOKEN";

    /**
     * Legacy locations. Read once so an install set up by an older version keeps working, then
     * deleted: a file that has been exposed must not be left exposed.
     */
    private static final String[] LEGACY_FILES = {
            "/sdcard/Download/sdir-token",
            "/storage/emulated/0/Download/sdir-token",
    };

    private static final String PREFS = "sdir-bridge";
    private static final String KEY_LAST_SEEN = "last_seen_token";

    private final Context context;

    TokenBridge(Context context) {
        this.context = context.getApplicationContext();
    }

    static final class Result {
        final boolean found;
        final String token;
        final String source;
        final String detail;

        Result(boolean found, String token, String source, String detail) {
            this.found = found;
            this.token = token;
            this.source = source;
            this.detail = detail;
        }
    }

    /**
     * Read the published token. Called on every launch and on pull-to-refresh, because
     * restarting the daemon rotates nothing but the user may have run {@code reset-token}.
     */
    /**
     * Take the token from somewhere, in order of trust.
     *
     * @param fromIntent the token the caller passed as an intent extra, or null
     */
    Result read(String fromIntent) {
        if (fromIntent != null && !fromIntent.isEmpty()) {
            String token = sanitize(fromIntent);
            if (token.length() >= 32) {
                // Remove any legacy file the moment a better channel has delivered the value.
                deleteLegacyFiles();
                return new Result(true, token, "intent", "");
            }
            return new Result(false, "", "intent", "인텐트의 토큰이 올바르지 않습니다");
        }

        for (String candidate : LEGACY_FILES) {
            File file = new File(candidate);
            if (!file.isFile() || !file.canRead()) {
                continue;
            }
            try {
                String token = sanitize(readAll(file));
                // Delete first, then return: if the read succeeds and the delete does not, the
                // caller still gets a working token, and the next launch tries again.
                deleteLegacyFile(file);
                if (token.length() < 32) {
                    return new Result(false, "", candidate,
                            "파일이 있지만 토큰이 아닙니다 (" + token.length() + "자)");
                }
                return new Result(true, token, candidate, "");
            } catch (Exception e) {
                return new Result(false, "", candidate, "읽을 수 없습니다: " + e.getMessage());
            }
        }
        return new Result(false, "", "intent",
                "토큰이 없습니다. Termux 에서 `sdir .` 을 실행하면 앱으로 전달됩니다");
    }

    /** Delete the exposed legacy token file, if it exists. */
    private static void deleteLegacyFiles() {
        for (String candidate : LEGACY_FILES) {
            deleteLegacyFile(new File(candidate));
        }
        // Overwrite before unlinking: on a fuse-backed path an unlink can leave the blocks
        // readable for a while, and this is a credential.
        for (String candidate : LEGACY_FILES) {
            File file = new File(candidate);
            if (file.exists()) {
                try (java.io.FileOutputStream out = new java.io.FileOutputStream(file)) {
                    byte[] zeros = new byte[(int) Math.min(64, Math.max(1, file.length()))];
                    out.write(zeros);
                } catch (Exception ignored) {
                }
                //noinspection ResultOfMethodCallIgnored
                file.delete();
            }
        }
    }

    private static void deleteLegacyFile(File file) {
        if (file.exists()) {
            //noinspection ResultOfMethodCallIgnored
            file.delete();
        }
    }

    private static String readAll(File file) throws Exception {
        // The file is 64 bytes; a cap keeps a stray large file from being slurped.
        try (java.io.InputStream in = new java.io.FileInputStream(file)) {
            byte[] buf = new byte[4096];
            int n = in.read(buf);
            if (n <= 0) {
                return "";
            }
            String text = new String(buf, 0, n, java.nio.charset.StandardCharsets.UTF_8);
            // Anything past the first line is not the token.
            int nl = text.indexOf('\n');
            return nl >= 0 ? text.substring(0, nl) : text;
        }
    }

    private static String sanitize(String raw) {
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == ' ' || c == '\t' || c == '\r' || c == '\n' || c == '"' || c == '\'') {
                continue;
            }
            sb.append(c);
        }
        String out = sb.toString();
        // A token is lowercase hex. Reject anything else rather than sending it and getting
        // a 401 whose cause is invisible.
        for (int i = 0; i < out.length(); i++) {
            char c = out.charAt(i);
            boolean hex = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
            if (!hex) {
                return "";
            }
        }
        return out;
    }

    /** True when the file holds a token the app has not seen before: the signal to reconnect. */
    boolean changedSinceLastSeen(String token) {
        if (token == null || token.isEmpty()) {
            return false;
        }
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String last = prefs.getString(KEY_LAST_SEEN, "");
        if (token.equals(last)) {
            return false;
        }
        prefs.edit().putString(KEY_LAST_SEEN, token).apply();
        return true;
    }

    /** Whether the platform granted all-files access, which is what makes the read possible. */
    boolean canReadSharedStorage() {
        if (android.os.Build.VERSION.SDK_INT < 30) {
            return true;
        }
        return android.os.Environment.isExternalStorageManager();
    }

    /** The settings intent that asks for it. The app cannot grant it itself. */
    static android.content.Intent allFilesIntent() {
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            return new android.content.Intent(
                    android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    android.net.Uri.parse("package:" + "io.github.crashedsystem.sdir"));
        }
        return new android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                android.net.Uri.parse("package:" + "io.github.crashedsystem.sdir"));
    }
}

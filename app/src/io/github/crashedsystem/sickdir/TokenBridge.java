package io.github.crashedsystem.sickdir;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.File;

/**
 * Gets the daemon's token into the app without the user typing 64 hex characters.
 *
 * <p>The app cannot read Termux's home, so the token has to cross the sandbox boundary. The
 * only place both uids may write is shared storage, so Termux publishes it as a plain file:
 *
 * <pre>
 *   $ sickdird token &gt; /sdcard/Download/sickdir-token
 * </pre>
 *
 * <p>{@code /sdcard/Download} is on the app's MANAGE_EXTERNAL_STORAGE grant, which is why the
 * manifest asks for it. Nothing else outside the app's own directory is touched.
 */
final class TokenBridge {

    /** Where Termux publishes the token. Both spellings are checked: the path the user sees
     *  in a file manager and the canonical one the kernel reports. */
    private static final String[] CANDIDATES = {
            "/sdcard/Download/sickdir-token",
            "/storage/emulated/0/Download/sickdir-token",
    };

    private static final String PREFS = "sickdir-bridge";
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
    Result read() {
        for (String candidate : CANDIDATES) {
            File file = new File(candidate);
            if (!file.isFile() || !file.canRead()) {
                continue;
            }
            try {
                String text = readAll(file);
                String token = sanitize(text);
                if (token.length() < 32) {
                    return new Result(false, "", candidate,
                            "파일이 있지만 토큰이 아닙니다 (" + token.length() + "자)");
                }
                return new Result(true, token, candidate, "");
            } catch (Exception e) {
                return new Result(false, "", candidate, "읽을 수 없습니다: " + e.getMessage());
            }
        }
        return new Result(false, "", CANDIDATES[0],
                "파일이 없습니다. Termux 에서 `sickdird token > /sdcard/Download/sickdir-token` 을 실행하세요");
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
                    android.net.Uri.parse("package:" + "io.github.crashedsystem.sickdir"));
        }
        return new android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                android.net.Uri.parse("package:" + "io.github.crashedsystem.sickdir"));
    }
}

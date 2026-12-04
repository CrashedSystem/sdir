package io.github.crashedsystem.sickdir;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.LruCache;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Loads thumbnails off the UI thread and keeps a small in-memory cache.
 *
 * <p>Two levels, for two different costs: the daemon caches the EXIF thumbnail on disk (one
 * file per image, keyed by mtime), and this keeps the decoded bitmap in memory so scrolling
 * back up does not even re-download. The bitmaps are the memory that matters on a phone, so
 * the LruCache is sized in kilobytes, not entries.
 */
final class Thumbs {

    private static final int CACHE_KB = 8 * 1024;
    private static final int MAX_BYTES = 12 * 1024 * 1024;

    private final LruCache<String, Bitmap> cache;
    private final ExecutorService pool = Executors.newFixedThreadPool(3);
    private final int port;
    private final String token;

    Thumbs(int port, String token) {
        this.port = port;
        this.token = token;
        this.cache = new LruCache<>(CACHE_KB) {
            @Override
            protected int sizeOf(String key, Bitmap value) {
                return value.getByteCount() / 1024;
            }
        };
    }

    interface Loaded {
        void bitmap(String path, Bitmap bitmap);
    }

    Bitmap cached(String path) {
        return cache.get(path);
    }

    /** Load `path` and post the result to the UI thread. A miss is not an error. */
    void load(String path, int targetPx, Loaded callback) {
        Bitmap hit = cache.get(path);
        if (hit != null) {
            callback.bitmap(path, hit);
            return;
        }
        pool.execute(() -> {
            Bitmap bitmap = fetch(path, targetPx);
            if (bitmap != null) {
                cache.put(path, bitmap);
                Io.ui(() -> callback.bitmap(path, bitmap));
            }
        });
    }

    private Bitmap fetch(String path, int targetPx) {
        HttpURLConnection conn = null;
        try {
            String url = "http://127.0.0.1:" + port + "/api/thumb"
                    + "?token=" + URLEncoder.encode(token, "UTF-8")
                    + "&path=" + URLEncoder.encode(path, "UTF-8");
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(4000);
            conn.setReadTimeout(15000);
            int code = conn.getResponseCode();
            if (code != 200) {
                return null;
            }
            long declared = conn.getContentLengthLong();
            if (declared > MAX_BYTES) {
                return null;
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream(
                    declared > 0 ? (int) declared : 8192);
            try (InputStream in = conn.getInputStream()) {
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                }
            }
            byte[] bytes = out.toByteArray();

            // Decode bounds first: the daemon may hand back the original when there is no
            // EXIF thumbnail, and a 40 MP photo would exhaust the heap if decoded whole.
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(bytes, 0, bytes.length, bounds);
            int sample = 1;
            int longEdge = Math.max(bounds.outWidth, bounds.outHeight);
            while (longEdge > 0 && longEdge / sample > targetPx * 2) {
                sample *= 2;
            }
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inSampleSize = sample;
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
        } catch (Exception e) {
            return null;
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }
}

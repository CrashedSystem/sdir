package io.github.crashedsystem.sdir;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * The daemon's HTTP API.
 *
 * <p>Every call is blocking and must run off the UI thread; callers hand it to
 * {@link Io#run}. There is no connection pooling because the daemon closes each connection
 * after one response - the setup costs a few hundred microseconds on loopback and buying
 * pooling would mean owning a client library the app does not otherwise need.
 */
final class Api {

    static final int DEFAULT_PORT = 8792;

    private final int port;
    private final String token;
    /** Where staged files go. Set by the activity that created this client. */
    java.io.File cacheDir;

    Api(int port, String token) {
        this.port = port;
        this.token = token;
    }

    Api(int port, String token, java.io.File cacheDir) {
        this.port = port;
        this.token = token;
        this.cacheDir = cacheDir;
    }

    int port() {
        return port;
    }

    // ------------------------------------------------------------------ models

    static final class Entry {
        String name;
        String path;
        String kind;
        long size;
        long mtime;
        String mtimeText;
        String ext;
        String mime;
        boolean hidden;
        boolean symlink;
        String target;
        String preview;
        int mode;

        boolean isDir() {
            return "dir".equals(kind);
        }

        static Entry from(JSONObject o) {
            Entry e = new Entry();
            e.name = o.optString("name");
            e.path = o.optString("path");
            e.kind = o.optString("kind", "file");
            e.size = o.optLong("size");
            e.mtime = o.optLong("mtime");
            e.mtimeText = o.optString("mtime_text");
            e.ext = o.optString("ext");
            e.mime = o.optString("mime");
            e.hidden = o.optBoolean("hidden");
            e.symlink = o.optBoolean("symlink");
            e.target = o.isNull("target") ? null : o.optString("target", null);
            e.preview = o.optString("preview", "none");
            // The daemon sends mode as a number; JSON has no octal, so it arrives in decimal.
            e.mode = o.optInt("mode");
            return e;
        }
    }

    static final class Listing {
        String path;
        String parent;
        String name;
        int dirs;
        int files;
        /** Non-null when this listing is on another machine; null for the phone. */
        String host;
        final List<Entry> entries = new ArrayList<>();

        boolean isRemote() {
            return host != null && !host.isEmpty();
        }
    }

    /** A machine reachable over SFTP: the Pi, a PC, anything with ssh. */
    static final class Host {
        String name;
        String label;
        String target;
        int port;
    }

    static final class Pin {
        long id;
        String path;
        String label;
        String icon;

        String display() {
            return label == null || label.isEmpty()
                    ? Fmt.baseName(path) : label;
        }
    }

    static final class Place {
        String name;
        String label;
        String path;
        String icon;
        boolean exists;
    }

    static final class Root {
        String name;
        String label;
        String path;
        boolean writable;
    }

    /** Thrown for anything the user should see as a message rather than a stack trace. */
    static final class ApiException extends IOException {
        final int status;

        ApiException(int status, String message) {
            super(message);
            this.status = status;
        }
    }

    // ------------------------------------------------------------------ calls

    /**
     * A folder listing, local or remote.
     *
     * <p>`host` null means the phone. A remote listing goes through the same shape on purpose:
     * the list, the crumb and the adapters have no idea which machine they are showing, so
     * there is one browser, not two.
     */
    Listing list(String host, String path, String sort, boolean hidden) throws IOException {
        JSONObject o = host == null || host.isEmpty()
                ? get("/api/list", "path", path, "sort", sort, "hidden", hidden ? "1" : "0")
                : get("/api/hosts/list", "host", host, "path", path);
        Listing out = new Listing();
        out.path = o.optString("path");
        out.parent = o.isNull("parent") ? null : o.optString("parent", null);
        out.name = o.optString("name");
        out.host = o.isNull("host") ? null : o.optString("host", null);
        out.dirs = o.optInt("dirs");
        out.files = o.optInt("files");
        JSONArray arr = o.optJSONArray("entries");
        for (int i = 0; arr != null && i < arr.length(); i++) {
            out.entries.add(Entry.from(arr.optJSONObject(i)));
        }
        return out;
    }

    /** Whether system access is on, and whether Shizuku is answering. */
    JSONObject systemStatus() throws IOException {
        return get("/api/system/status");
    }

    /** Turn system access on or off. The daemon refuses to turn on without Shizuku running. */
    JSONObject systemAccess(boolean on) throws IOException {
        return post("/api/system/enable", obj("on", on));
    }

    /** A system-path listing. Same shape as a normal one, so the list needs no new adapter. */
    Listing systemList(String path) throws IOException {
        JSONObject o = get("/api/system/list", "path", path);
        Listing out = new Listing();
        out.path = o.optString("path");
        out.parent = o.isNull("parent") ? null : o.optString("parent", null);
        out.name = o.optString("name");
        out.dirs = o.optInt("dirs");
        out.files = o.optInt("files");
        JSONArray arr = o.optJSONArray("entries");
        for (int i = 0; arr != null && i < arr.length(); i++) {
            out.entries.add(Entry.from(arr.optJSONObject(i)));
        }
        return out;
    }

    List<Place> places() throws IOException {
        JSONObject o = get("/api/places");
        List<Place> out = new ArrayList<>();
        JSONArray arr = o.optJSONArray("places");
        for (int i = 0; arr != null && i < arr.length(); i++) {
            JSONObject r = arr.optJSONObject(i);
            Place place = new Place();
            place.name = r.optString("name");
            place.label = r.optString("label");
            place.path = r.optString("path");
            place.icon = r.optString("icon");
            place.exists = r.optBoolean("exists");
            out.add(place);
        }
        return out;
    }

    List<Host> hosts() throws IOException {
        JSONObject o = get("/api/hosts");
        List<Host> out = new ArrayList<>();
        JSONArray arr = o.optJSONArray("hosts");
        for (int i = 0; arr != null && i < arr.length(); i++) {
            JSONObject r = arr.optJSONObject(i);
            Host h = new Host();
            h.name = r.optString("name");
            h.label = r.optString("label");
            h.target = r.optString("target");
            h.port = r.optInt("port", 22);
            out.add(h);
        }
        return out;
    }

    List<Pin> pins() throws IOException {
        JSONObject o = get("/api/pins");
        List<Pin> out = new ArrayList<>();
        JSONArray arr = o.optJSONArray("pins");
        for (int i = 0; arr != null && i < arr.length(); i++) {
            JSONObject r = arr.optJSONObject(i);
            Pin pin = new Pin();
            pin.id = r.optLong("id");
            pin.path = r.optString("path");
            pin.label = r.optString("label");
            pin.icon = r.optString("icon", "folder");
            out.add(pin);
        }
        return out;
    }

    long addPin(String path) throws IOException {
        JSONObject o = post("/api/pins", obj("path", path));
        return o.optLong("id");
    }

    void updatePin(long id, String label, String icon) throws IOException {
        JSONObject body = obj("id", id);
        if (label != null) {
            body = obj("id", id, "label", label, "icon", icon);
        }
        post("/api/pins", body);
    }

    void removePin(long id) throws IOException {
        // The id goes in the query string: a DELETE with a body is legal HTTP but
        // HttpURLConnection refuses to send one, and the daemon reads `?id=` just as well.
        HttpURLConnection conn = open("DELETE", "/api/pins", "id", String.valueOf(id));
        try {
            int code = conn.getResponseCode();
            if (code >= 400) {
                throw errorFor(conn, code);
            }
            body(conn);
        } finally {
            conn.disconnect();
        }
    }

    List<Root> roots() throws IOException {
        JSONObject o = get("/api/roots");
        List<Root> out = new ArrayList<>();
        JSONArray arr = o.optJSONArray("roots");
        for (int i = 0; arr != null && i < arr.length(); i++) {
            JSONObject r = arr.optJSONObject(i);
            Root root = new Root();
            root.name = r.optString("name");
            root.label = r.optString("label");
            root.path = r.optString("path");
            root.writable = r.optBoolean("writable");
            out.add(root);
        }
        return out;
    }

    /** One entry, or null when the path does not exist. */
    Entry stat(String path) throws IOException {
        try {
            JSONObject o = get("/api/stat", "path", path);
            JSONObject entry = o.optJSONObject("entry");
            return entry == null ? null : Entry.from(entry);
        } catch (ApiException e) {
            if (e.status == 404) {
                return null;
            }
            throw e;
        }
    }

    /** Recursive size of a folder. Slow enough that the caller must not block a screen on it. */
    JSONObject usage(String path) throws IOException {
        return get("/api/usage", "path", path);
    }

    JSONObject health() throws IOException {
        return get("/api/health");
    }

    List<Entry> search(String root, String query, int limit) throws IOException {
        JSONObject o = get("/api/search", "path", root, "q", query, "limit", String.valueOf(limit));
        List<Entry> out = new ArrayList<>();
        JSONArray arr = o.optJSONArray("entries");
        for (int i = 0; arr != null && i < arr.length(); i++) {
            out.add(Entry.from(arr.optJSONObject(i)));
        }
        return out;
    }

    /**
     * Copy a file from the daemon into `target`, streaming.
     *
     * <p>The streaming is the point. `read()` holds the whole file in a byte array, which is
     * fine for a 2 MB photo and fatal for a 194 MB APK: the app heap is a fraction of the file
     * size, so the allocation fails and the user sees "파일을 읽을 수 없습니다" with no clue
     * that the problem is size. This path uses a fixed buffer and hands the bytes to a file.
     *
     * @return the number of bytes written
     */
    long download(String path, java.io.File target) throws IOException {
        HttpURLConnection conn = open("GET", "/api/read", "path", path);
        try {
            int code = conn.getResponseCode();
            if (code >= 400) {
                throw errorFor(conn, code);
            }
            if (target.getParentFile() != null) {
                target.getParentFile().mkdirs();
            }
            long total = 0;
            try (InputStream in = conn.getInputStream();
                 java.io.OutputStream out = new java.io.FileOutputStream(target)) {
                byte[] buf = new byte[64 * 1024];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                    total += n;
                }
            }
            return total;
        } finally {
            conn.disconnect();
        }
    }

    /**
     * Copy a daemon file into the share cache and return the staged file.
     *
     * <p>Other apps can only be handed a {@code content://} URI from a directory this app
     * owns, so the file is materialised in the cache first. Streaming, for the same reason as
     * {@link #download}: a 194 MB APK must not pass through the heap.
     */
    java.io.File stageForShare(String path) throws IOException {
        java.io.File dir = new java.io.File(cacheDir, "share");
        if (!dir.exists() && !dir.mkdirs()) {
            throw new IOException("임시 폴더를 만들 수 없습니다");
        }
        String name = path.substring(path.lastIndexOf('/') + 1);
        java.io.File out = new java.io.File(dir, name);
        download(path, out);
        return out;
    }

    /** The MIME type of a path, for choosing which app to open it with. */
    String mimeFor(String path) {
        int dot = path.lastIndexOf('.');
        String ext = dot >= 0 ? path.substring(dot + 1).toLowerCase() : "";
        return mimeForExtension(ext);
    }

    /** Raw bytes of a whole file, for the one case that needs them: decoding an image. */
    byte[] read(String path, long maxBytes) throws IOException {
        HttpURLConnection conn = open("GET", "/api/read", "path", path);
        try {
            long declared = conn.getContentLengthLong();
            if (declared > maxBytes) {
                throw new ApiException(413, "파일이 너무 큽니다 (" + Fmt.size(declared) + ")");
            }
            int code = conn.getResponseCode();
            if (code >= 400) {
                throw errorFor(conn, code);
            }
            try (InputStream in = conn.getInputStream()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream(
                        declared > 0 ? (int) declared : 8192);
                byte[] buf = new byte[32768];
                long total = 0;
                int n;
                while ((n = in.read(buf)) > 0) {
                    total += n;
                    if (total > maxBytes) {
                        throw new ApiException(413, "파일이 너무 큽니다");
                    }
                    out.write(buf, 0, n);
                }
                return out.toByteArray();
            }
        } finally {
            conn.disconnect();
        }
    }

    // Every mutating call takes `host`: null for the phone, a host name for a remote machine.
    // One signature, so the activity never branches on where the folder is.

    void mkdir(String host, String parent, String name) throws IOException {
        if (host == null) {
            post("/api/mkdir", obj("path", parent, "name", name));
        } else {
            post("/api/hosts/mkdir", obj("host", host, "path", parent, "name", name));
        }
    }

    String rename(String host, String path, String name) throws IOException {
        JSONObject o = host == null
                ? post("/api/rename", obj("path", path, "name", name))
                : post("/api/hosts/rename", obj("host", host, "path", path, "name", name));
        return o.optString("path", path);
    }

    void delete(String host, List<String> paths) throws IOException {
        if (host == null) {
            JSONArray arr = new JSONArray();
            for (String p : paths) {
                arr.put(p);
            }
            post("/api/delete", obj("paths", arr));
            return;
        }
        // sftp has no multi-file delete, so one call per path. A failure on one is reported and
        // the rest still run, which is what a user selecting five files and losing one expects.
        IOException first = null;
        for (String p : paths) {
            try {
                post("/api/hosts/delete", obj("host", host, "path", p));
            } catch (IOException e) {
                if (first == null) {
                    first = e;
                }
            }
        }
        if (first != null) {
            throw first;
        }
    }

    /**
     * Copy or move, within one machine or across two.
     *
     * <p>`fromHost` and `toHost` are null for the phone. When exactly one is set the transfer
     * is an upload or a download; when both are set the daemon stages it through its own temp
     * directory, because sftp cannot copy between two servers in one connection.
     */
    String copyOrMove(String fromHost, String path, String toHost, String dest, boolean move)
            throws IOException {
        if (fromHost == null && toHost == null) {
            JSONObject o = post(move ? "/api/move" : "/api/copy",
                    obj("path", path, "dest", dest));
            return o.optString("path", dest);
        }
        JSONObject body = obj("from", path, "to", dest);
        if (fromHost != null) {
            body = obj("from_host", fromHost, "from", path, "to", dest);
        }
        if (toHost != null) {
            body = obj("from_host", fromHost == null ? "" : fromHost,
                    "to_host", toHost, "from", path, "to", dest);
        }
        JSONObject o = post(move ? "/api/hosts/move" : "/api/hosts/copy", body);
        return o.optString("to", dest);
    }

    /** Asks the daemon to unpack an archive beside itself. Returns the job record. */
    JSONObject extract(String path) throws IOException {
        return post("/api/extract", obj("path", path));
    }

    JSONObject extractStatus(long job) throws IOException {
        return get("/api/extract/status", "job", String.valueOf(job));
    }

    /** Exposed for the share provider, which has an extension and no Api instance. */
    static String mimeForExtension(String ext) {
        switch (ext == null ? "" : ext) {
            case "png": return "image/png";
            case "jpg": case "jpeg": return "image/jpeg";
            case "webp": return "image/webp";
            case "gif": return "image/gif";
            case "mp4": return "video/mp4";
            case "mkv": return "video/x-matroska";
            case "mp3": return "audio/mpeg";
            case "m4a": return "audio/mp4";
            case "pdf": return "application/pdf";
            case "zip": return "application/zip";
            case "apk": return "application/vnd.android.package-archive";
            case "json": return "application/json";
            case "txt": case "md": case "log": return "text/plain";
            default: return "application/octet-stream";
        }
    }

    void writeText(String path, String content, boolean overwrite) throws IOException {
        post("/api/write", obj("path", path, "content", content, "overwrite", overwrite));
    }

    /**
     * Builds one request object. Android's org.json throws a checked JSONException on every
     * put, which would otherwise put a try block around each literal; the values here are
     * strings and booleans that cannot fail, so collecting them in one place is honest.
     */
    private static JSONObject obj(Object... kv) throws IOException {
        JSONObject o = new JSONObject();
        try {
            for (int i = 0; i + 1 < kv.length; i += 2) {
                o.put(String.valueOf(kv[i]), kv[i + 1]);
            }
        } catch (org.json.JSONException e) {
            throw new IOException("요청을 만들 수 없습니다: " + e.getMessage(), e);
        }
        return o;
    }

    /** URL the preview screen hands to BitmapFactory-free consumers such as a WebView. */
    String fileUrl(String path) {
        return "http://127.0.0.1:" + port + "/api/read?token=" + enc(token) + "&path=" + enc(path);
    }

    // ------------------------------------------------------------------ transport

    private JSONObject get(String endpoint, String... kv) throws IOException {
        HttpURLConnection conn = open("GET", endpoint, kv);
        try {
            int code = conn.getResponseCode();
            if (code >= 400) {
                throw errorFor(conn, code);
            }
            return parse(body(conn));
        } finally {
            conn.disconnect();
        }
    }

    private static JSONObject parse(String text) throws IOException {
        try {
            return new JSONObject(text);
        } catch (org.json.JSONException e) {
            throw new IOException("데몬 응답을 해석할 수 없습니다: " + e.getMessage(), e);
        }
    }

    private JSONObject post(String endpoint, JSONObject payload) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) urlFor(endpoint).openConnection();
        byte[] bytes = payload.toString().getBytes(StandardCharsets.UTF_8);
        try {
            conn.setRequestMethod("POST");
            conn.setRequestProperty("Authorization", "Bearer " + token);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            conn.setRequestProperty("Content-Length", String.valueOf(bytes.length));
            conn.setDoOutput(true);
            conn.setConnectTimeout(5000);
            conn.setReadTimeout(60000);
            try (OutputStream out = conn.getOutputStream()) {
                out.write(bytes);
            }
            int code = conn.getResponseCode();
            if (code >= 400) {
                throw errorFor(conn, code);
            }
            String text = body(conn);
            return text.isEmpty() ? new JSONObject() : parse(text);
        } finally {
            conn.disconnect();
        }
    }

    private HttpURLConnection open(String method, String endpoint, String... kv) throws IOException {
        URL url = urlFor(endpoint, kv);
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        conn.setRequestMethod(method);
        conn.setRequestProperty("Authorization", "Bearer " + token);
        // A listing is small and the daemon answers in milliseconds; anything slower than this
        // means the daemon is gone and waiting longer only freezes the screen.
        conn.setConnectTimeout(5000);
        conn.setReadTimeout(30000);
        return conn;
    }

    private URL urlFor(String endpoint, String... kv) throws IOException {
        StringBuilder sb = new StringBuilder("http://127.0.0.1:")
                .append(port)
                .append(endpoint);
        char sep = '?';
        for (int i = 0; i + 1 < kv.length; i += 2) {
            sb.append(sep).append(enc(kv[i])).append('=').append(enc(kv[i + 1] == null ? "" : kv[i + 1]));
            sep = '&';
        }
        return new URL(sb.toString());
    }

    private static String enc(String s) {
        try {
            return URLEncoder.encode(s, "UTF-8");
        } catch (Exception e) {
            return s;
        }
    }

    private static String body(HttpURLConnection conn) throws IOException {
        InputStream in = conn.getInputStream();
        try (InputStream stream = in) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = stream.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            return out.toString("UTF-8");
        }
    }

    private static ApiException errorFor(HttpURLConnection conn, int code) {
        String message = "HTTP " + code;
        try (InputStream in = conn.getErrorStream()) {
            if (in != null) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                }
                JSONObject err = new JSONObject(out.toString("UTF-8"));
                String detail = err.optString("message");
                if (!detail.isEmpty()) {
                    message = detail;
                }
            }
        } catch (Exception ignored) {
            // A body that is not the JSON error shape is not worth replacing the status with.
        }
        return new ApiException(code, message);
    }
}

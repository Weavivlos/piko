package app.morphe.extension.newx.postfilter;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.os.Bundle;
import android.os.SystemClock;

import androidx.annotation.Nullable;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

import app.morphe.extension.newx.settings.NewXLogger;
import app.morphe.extension.shared.Utils;

/**
 * File back door for account keyword rules, in X's app-specific external folder
 * {@code /sdcard/Android/data/com.twitter.android/files/}:
 * <ul>
 *   <li>{@value #IMPORT_FILE}: a PC pushes it with adb ({@link AccountKeywordRuleStore#importJson}
 *   shape). It is read at the next rules read (timeline load, settings screen, post ⋮ menu) and
 *   when an X screen comes back to the front, at most once per {@value #POLL_INTERVAL_MS} ms
 *   (one stat). Applied → deleted. Broken →
 *   left in place and not read again until it changes.</li>
 *   <li>{@value #RESULT_FILE}: the outcome of the last import (ok, counts, error, at).</li>
 *   <li>{@value #EXPORT_FILE}: the current rules, rewritten after loading and every change.</li>
 *   <li>{@value #UNSENT_FILE}: exists while a change made here has not reached the sync hub.</li>
 * </ul>
 * Only X itself and adb (shell) can write there on Android 11+, so no other app can inject rules;
 * pushing a file needs no screen operation (no phone lock). Why: owner's request 2026/12/10.
 */
final class AccountKeywordRuleExchange implements AccountKeywordRuleStore.Exchange {
    static final String IMPORT_FILE = "piko-account-rules.import.json";
    static final String EXPORT_FILE = "piko-account-rules.json";
    static final String RESULT_FILE = "piko-account-rules.import-result.json";
    static final String SYNC_CONFIG_FILE = "piko-sync.json";
    static final String UNSENT_FILE = "piko-sync-unsent";
    private static final long POLL_INTERVAL_MS = 2000;
    private static final long PULL_INTERVAL_MS = 30_000;
    private static final int CONNECT_TIMEOUT_MS = 3000;
    private static final int READ_TIMEOUT_MS = 6000;
    private static final int MAX_IMPORT_BYTES = 4 * 1024 * 1024;
    // The hub PC restarts now and then (1-2 min). After the last step the next resume, change or
    // app start tries again, so nothing keeps polling while the hub stays off.
    static final long[] RETRY_DELAYS_MS = {5_000, 30_000, 120_000, 600_000};

    private final ExecutorService writer = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "PikoAccountRuleExport");
        thread.setDaemon(true);
        return thread;
    });
    /** The HTTP call, replaceable in tests. */
    interface Transport {
        HttpResponse request(String method, String url, String token, String device, String rev,
                             @Nullable String body) throws IOException;
    }

    private final ScheduledExecutorService network;
    private final Transport transport;
    private final Supplier<AccountKeywordRuleStore> store;
    private final LongSupplier clock;
    @Nullable private File dir;
    private long lastPoll = -POLL_INTERVAL_MS;
    private long lastRemotePull = -PULL_INTERVAL_MS;
    private long rejectedModified = -1;
    private long rejectedLength = -1;
    private long readModified = -1;
    private long readLength = -1;
    @Nullable private volatile String pendingExport;
    private volatile boolean hasExportedOnce;
    @Nullable private volatile String lastExported;
    @Nullable private volatile String lastRev;
    // A change made here that the hub has not confirmed. The file survives an app restart.
    private final Object unsentLock = new Object(); // guards the three below and UNSENT_FILE
    private boolean unsent;
    private long changeCount;
    private int retryStep;
    // True on the thread that is applying rules from outside: those changes are not ours to send.
    // Per thread, so the owner's own change during an import is still sent.
    private final ThreadLocal<Boolean> applying = new ThreadLocal<>();

    AccountKeywordRuleExchange() {
        this(null, AccountKeywordRuleExchange::httpRequest, AccountKeywordRuleStore::shared,
                SystemClock::elapsedRealtime, Executors.newSingleThreadScheduledExecutor(runnable -> {
                    Thread thread = new Thread(runnable, "PikoAccountRuleSync");
                    thread.setDaemon(true);
                    return thread;
                }));
    }

    AccountKeywordRuleExchange(@Nullable File dir, Transport transport,
                               Supplier<AccountKeywordRuleStore> store, LongSupplier clock,
                               ScheduledExecutorService network) {
        this.dir = dir;
        this.transport = transport;
        this.store = store;
        this.clock = clock;
        this.network = network;
    }

    @Override
    public synchronized String poll() {
        long now = clock.getAsLong();
        if (now - lastPoll < POLL_INTERVAL_MS) return null;
        lastPoll = now;
        File folder = folder();
        if (folder == null) return null;
        String pending = pendingExport;
        if (pending != null) export(pending);
        File file = new File(folder, IMPORT_FILE);
        if (!file.isFile()) return null;
        long modified = file.lastModified();
        long length = file.length();
        if (modified == rejectedModified && length == rejectedLength) return null;
        if (length > MAX_IMPORT_BYTES) {
            rejectedModified = modified;
            rejectedLength = length;
            writeResult(AccountKeywordRuleStore.ImportResult.failed("", "file too large: " + length));
            return null;
        }
        try {
            String json = read(file);
            readModified = modified;
            readLength = length;
            applying.set(true);
            return json;
        } catch (IOException exception) {
            NewXLogger.printException(() -> "Could not read " + IMPORT_FILE, exception);
            return null;
        }
    }

    @Override
    public synchronized void finished(AccountKeywordRuleStore.ImportResult result) {
        applying.remove();
        File folder = folder();
        if (folder == null) return;
        if (result.ok) {
            File file = new File(folder, IMPORT_FILE);
            // Delete only the file that was read: a newer push stays for the next poll.
            if (file.lastModified() == readModified && file.length() == readLength && !file.delete()) {
                NewXLogger.printInfo(() -> "Could not delete " + IMPORT_FILE);
            }
            // The pushed file may be older than the hub: read the hub again at the next resume.
            lastRev = null;
            lastRemotePull = clock.getAsLong() - PULL_INTERVAL_MS;
        } else {
            rejectedModified = readModified;
            rejectedLength = readLength;
        }
        writeResult(result);
    }

    @Override
    public void export(String serialized) {
        File folder = folder();
        if (folder == null) {
            pendingExport = serialized; // context not ready yet: written at the next poll
            return;
        }
        pendingExport = null;
        writer.execute(() -> writeAtomically(new File(folder, EXPORT_FILE), serialized));
        boolean first = !hasExportedOnce;
        hasExportedOnce = true;
        String prev = lastExported;
        lastExported = serialized;
        if (first) {
            synchronized (unsentLock) {
                unsent = new File(folder, UNSENT_FILE).isFile(); // left from before a restart
            }
            syncAsync(folder, true);
        } else if (applying.get() == null && !serialized.equals(prev)) {
            synchronized (unsentLock) {
                changeCount++;
                unsent = true;
                retryStep = 0;
                markUnsent(folder);
            }
            syncAsync(folder, true);
        }
    }

    private void writeResult(AccountKeywordRuleStore.ImportResult result) {
        File folder = folder();
        if (folder == null) return;
        String json;
        try {
            JSONObject value = new JSONObject();
            value.put("ok", result.ok);
            value.put("mode", result.mode);
            value.put("added", result.added);
            value.put("duplicate", result.duplicate);
            value.put("removed", result.removed);
            value.put("invalid", result.invalid);
            value.put("total", result.total);
            if (result.error != null) value.put("error", result.error);
            value.put("filterEnabled", AccountKeywordRuleStore.shared().isEnabled());
            value.put("at", System.currentTimeMillis());
            json = value.toString();
        } catch (JSONException exception) {
            return;
        }
        writer.execute(() -> writeAtomically(new File(folder, RESULT_FILE), json));
    }

    // Lock order is always store -> exchange (export runs under the store's lock); never the reverse.
    @Nullable
    private synchronized File folder() {
        if (dir != null) return dir;
        Context context = Utils.getContext();
        if (context == null) return null;
        File folder = context.getExternalFilesDir(null);
        if (folder != null) {
            dir = folder;
            hookResume(context);
        }
        return folder;
    }

    /**
     * Also check when an X screen comes back to the front: returning to the app does not always
     * reload a timeline, and a file pushed while X sat in the background should apply right away.
     * Registered once, when the rules are first read; costs one throttled stat per resume.
     */
    private void hookResume(Context context) {
        if (!(context.getApplicationContext() instanceof Application application)) return;
        application.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
            @Override public void onActivityResumed(Activity activity) {
                try {
                    AccountKeywordRuleStore.shared().getRules(); // polls the inbox
                    File folder = folder();
                    if (folder != null) onResumed(folder);
                } catch (RuntimeException exception) {
                    NewXLogger.printException(() -> "Account keyword resume check failed", exception);
                }
            }
            @Override public void onActivityCreated(Activity activity, @Nullable Bundle state) { }
            @Override public void onActivityStarted(Activity activity) { }
            @Override public void onActivityPaused(Activity activity) { }
            @Override public void onActivityStopped(Activity activity) { }
            @Override public void onActivitySaveInstanceState(Activity activity, Bundle state) { }
            @Override public void onActivityDestroyed(Activity activity) { }
        });
    }

    // ---- Optional HTTP sync configured via local piko-sync.json (never committed to repo) ----
    // File shape: {"url":"http://<host>:<port>/api/xpm-sync","token":"...","device":"s26"}
    // No background polling: sends local rule changes (retried until the hub has them) and reads the
    // hub at most once per 30s on resume. A change is never forgotten: UNSENT_FILE stays until the
    // hub answered, and the hub's list replaces ours only when nothing here is unsent.
    // Why: on 2026/12/26 a rule added while the hub PC was restarting stayed on one phone forever.
    static final class SyncConfig {
        final String url;
        final String token;
        final String device;

        SyncConfig(String url, String token, String device) {
            this.url = url;
            this.token = token;
            this.device = device;
        }
    }

    static final class HttpResponse {
        final int status;
        final String body;

        HttpResponse(int status, String body) {
            this.status = status;
            this.body = body;
        }
    }

    @Nullable
    private static SyncConfig readSyncConfig(File folder) {
        File cfgFile = new File(folder, SYNC_CONFIG_FILE);
        if (!cfgFile.isFile()) return null;
        try {
            JSONObject obj = new JSONObject(read(cfgFile));
            String url = obj.optString("url", "").trim();
            if (url.isEmpty()) return null;
            return new SyncConfig(url, obj.optString("token", "").trim(), obj.optString("device", "phone").trim());
        } catch (IOException | JSONException exception) {
            return null;
        }
    }

    private static void markUnsent(File folder) {
        try {
            File marker = new File(folder, UNSENT_FILE);
            if (!marker.isFile() && !marker.createNewFile()) {
                NewXLogger.printInfo(() -> "Could not create " + UNSENT_FILE);
            }
        } catch (IOException exception) {
            NewXLogger.printInfo(() -> "Could not create " + UNSENT_FILE + ": " + exception.getMessage());
        }
    }

    /** An unsent change goes out at once; reading the hub is limited to once per 30 s. */
    void onResumed(File folder) {
        boolean sending;
        synchronized (unsentLock) {
            retryStep = 0;
            sending = unsent;
        }
        syncAsync(folder, sending);
    }

    private void syncAsync(File folder, boolean force) {
        long now = clock.getAsLong();
        if (!force && now - lastRemotePull < PULL_INTERVAL_MS) return;
        lastRemotePull = now;
        network.execute(() -> syncOnce(folder));
    }

    /** Network thread only. Sends our unsent change, or reads the hub when there is none. */
    private void syncOnce(File folder) {
        SyncConfig cfg = readSyncConfig(folder);
        if (cfg == null) return;
        boolean sending;
        long seen;
        synchronized (unsentLock) {
            sending = unsent;
            seen = changeCount;
        }
        try {
            String known = lastRev;
            String rev = known == null ? "" : known;
            String body = sending ? lastExported : null;
            String url = cfg.url;
            if (body == null && !rev.isEmpty()) {
                url += (url.contains("?") ? "&" : "?") + "rev=" + URLEncoder.encode(rev, "UTF-8");
            }
            HttpResponse res = transport.request(body == null ? "GET" : "POST", url, cfg.token,
                    cfg.device, rev, body);
            if (res.status == 304 && body == null) {
                sendNames(cfg);
                return;
            }
            if (res.status != 200 || res.body.isEmpty()) throw new IOException("HTTP " + res.status);
            JSONObject obj = new JSONObject(res.body);
            if (obj.optBoolean("unchanged", false)) return;
            JSONObject data = obj.optJSONObject("data");
            if (data == null) throw new IOException("no data in the answer");
            applying.set(true);
            AccountKeywordRuleStore.ImportResult result;
            try {
                // The answer holds the other devices' changes too. The check runs under the store's lock.
                result = store.get().applyRemote(data.toString(), () -> noChangeSince(seen));
            } finally {
                applying.remove();
            }
            if (result == null) return; // changed meanwhile: that change queued its own sync
            if (!result.ok) throw new IOException("answer not applied: " + result.error);
            String nextRev = obj.optString("rev", "");
            lastRev = nextRev.isEmpty() ? null : nextRev;
            if (sending) clearUnsent(folder, seen);
            store.get().names().applyRemote(data.optJSONObject("names"));
            sendNames(cfg);
        } catch (Exception exception) {
            NewXLogger.printInfo(() -> "Account keyword sync skipped: " + exception.getMessage());
            if (sending) retryLater(folder);
        }
    }

    /**
     * Display names read from X since the last sync. Rides on a sync that just worked and never
     * causes one: a name that did not get through goes with the next sync.
     */
    private void sendNames(SyncConfig cfg) {
        AccountNames names = store.get().names();
        String unsentNames = names.unsent();
        if (unsentNames == null) return;
        try {
            HttpResponse res = transport.request("POST", cfg.url + "/names", cfg.token, cfg.device, "",
                    "{\"names\":" + unsentNames + "}");
            if (res.status != 200) throw new IOException("HTTP " + res.status);
            names.applyRemote(new JSONObject(res.body).optJSONObject("names"));
        } catch (IOException | JSONException exception) {
            NewXLogger.printInfo(() -> "Account names not sent: " + exception.getMessage());
        }
    }

    private boolean noChangeSince(long seen) {
        synchronized (unsentLock) {
            return changeCount == seen;
        }
    }

    private void clearUnsent(File folder, long seen) {
        synchronized (unsentLock) {
            if (changeCount != seen) return; // a newer change is still on its way
            unsent = false;
            retryStep = 0;
            File marker = new File(folder, UNSENT_FILE);
            if (marker.isFile() && !marker.delete()) {
                NewXLogger.printInfo(() -> "Could not delete " + UNSENT_FILE);
            }
        }
    }

    private void retryLater(File folder) {
        int step;
        synchronized (unsentLock) {
            if (retryStep >= RETRY_DELAYS_MS.length) return;
            step = retryStep++;
        }
        network.schedule(() -> {
            boolean waiting;
            synchronized (unsentLock) {
                waiting = unsent;
            }
            if (waiting) syncOnce(folder);
        }, RETRY_DELAYS_MS[step], TimeUnit.MILLISECONDS);
    }

    /**
     * Minimal HTTP/1.1 client: uses raw Socket for http:// (avoids Android 9+ cleartext policy
     * block when talking to a local/Tailscale hub) and HttpsURLConnection for https://.
     */
    static HttpResponse httpRequest(String method, String urlStr, String token, String device, String rev,
                                    @Nullable String body) throws IOException {
        URI uri = URI.create(urlStr);
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if ("https".equals(scheme)) {
            HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setRequestMethod(method);
            if (!token.isEmpty()) conn.setRequestProperty("Authorization", "Bearer " + token);
            if (!device.isEmpty()) conn.setRequestProperty("X-Device", device);
            conn.setRequestProperty("X-XPM-Proto", "2");
            conn.setRequestProperty("X-XPM-Viewer", "1"); // keeps rules per signed-in account
            if (!rev.isEmpty()) conn.setRequestProperty("X-XPM-Rev", rev);
            if (body != null) {
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                conn.setDoOutput(true);
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                conn.setFixedLengthStreamingMode(bytes.length);
                try (OutputStream os = conn.getOutputStream()) { os.write(bytes); }
            }
            int code = conn.getResponseCode();
            InputStream is = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
            String resp = is == null ? "" : readAll(is);
            conn.disconnect();
            return new HttpResponse(code, resp);
        }
        if (!"http".equals(scheme)) throw new IOException("Unsupported scheme: " + scheme);
        String host = uri.getHost();
        if (host == null || host.isEmpty()) throw new IOException("Missing host");
        int port = uri.getPort() > 0 ? uri.getPort() : 80;
        String path = uri.getRawPath();
        if (path == null || path.isEmpty()) path = "/";
        if (uri.getRawQuery() != null) path += "?" + uri.getRawQuery();
        byte[] payload = body == null ? null : body.getBytes(StandardCharsets.UTF_8);

        StringBuilder req = new StringBuilder();
        req.append(method).append(' ').append(path).append(" HTTP/1.1\r\n");
        req.append("Host: ").append(host).append(':').append(port).append("\r\n");
        req.append("Connection: close\r\n");
        if (!token.isEmpty()) req.append("Authorization: Bearer ").append(token).append("\r\n");
        if (!device.isEmpty()) req.append("X-Device: ").append(device).append("\r\n");
        // Proto 2 applies every answer and keeps unsent changes, so the hub may read the rev as
        // "this phone started from exactly that list" when it tells additions from deletions.
        req.append("X-XPM-Proto: 2\r\n");
        req.append("X-XPM-Viewer: 1\r\n"); // keeps rules per signed-in account
        if (!rev.isEmpty()) req.append("X-XPM-Rev: ").append(rev).append("\r\n");
        if (payload != null) {
            req.append("Content-Type: application/json; charset=utf-8\r\n");
            req.append("Content-Length: ").append(payload.length).append("\r\n");
        }
        req.append("\r\n");

        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(host, port), CONNECT_TIMEOUT_MS);
            socket.setSoTimeout(READ_TIMEOUT_MS);
            OutputStream out = socket.getOutputStream();
            out.write(req.toString().getBytes(StandardCharsets.US_ASCII));
            if (payload != null) out.write(payload);
            out.flush();
            byte[] raw = readBytes(socket.getInputStream());
            return parseHttpResponse(raw);
        }
    }

    static HttpResponse parseHttpResponse(byte[] raw) throws IOException {
        int sep = -1;
        for (int i = 0; i + 3 < raw.length; i++) {
            if (raw[i] == '\r' && raw[i + 1] == '\n' && raw[i + 2] == '\r' && raw[i + 3] == '\n') {
                sep = i;
                break;
            }
        }
        if (sep < 0) throw new IOException("Malformed HTTP response");
        String head = new String(raw, 0, sep, StandardCharsets.US_ASCII);
        String[] lines = head.split("\r\n");
        if (lines.length == 0) throw new IOException("Empty HTTP status line");
        String[] parts = lines[0].split(" ", 3);
        if (parts.length < 2) throw new IOException("Bad status line: " + lines[0]);
        int status;
        try {
            status = Integer.parseInt(parts[1].trim());
        } catch (NumberFormatException e) {
            throw new IOException("Bad status code: " + parts[1]);
        }
        boolean chunked = false;
        for (int i = 1; i < lines.length; i++) {
            if (lines[i].toLowerCase(Locale.ROOT).startsWith("transfer-encoding:")
                    && lines[i].toLowerCase(Locale.ROOT).contains("chunked")) {
                chunked = true;
            }
        }
        int bodyStart = sep + 4;
        int bodyLen = raw.length - bodyStart;
        if (bodyLen <= 0) return new HttpResponse(status, "");
        byte[] bodyBytes = new byte[bodyLen];
        System.arraycopy(raw, bodyStart, bodyBytes, 0, bodyLen);
        if (chunked) bodyBytes = decodeChunked(bodyBytes);
        return new HttpResponse(status, new String(bodyBytes, StandardCharsets.UTF_8));
    }

    private static byte[] decodeChunked(byte[] in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int pos = 0;
        while (pos < in.length) {
            int crlf = -1;
            for (int i = pos; i + 1 < in.length; i++) {
                if (in[i] == '\r' && in[i + 1] == '\n') { crlf = i; break; }
            }
            if (crlf < 0) break;
            String sizeStr = new String(in, pos, crlf - pos, StandardCharsets.US_ASCII).split(";", 2)[0].trim();
            int size;
            try {
                size = Integer.parseInt(sizeStr, 16);
            } catch (NumberFormatException e) {
                throw new IOException("Bad chunk size: " + sizeStr);
            }
            pos = crlf + 2;
            if (size == 0) break;
            if (pos + size > in.length) size = in.length - pos;
            out.write(in, pos, size);
            pos += size + 2;
        }
        return out.toByteArray();
    }

    private static byte[] readBytes(InputStream input) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int count;
        while ((count = input.read(buffer)) > 0) {
            output.write(buffer, 0, count);
            if (output.size() > MAX_IMPORT_BYTES) throw new IOException("Response too large");
        }
        return output.toByteArray();
    }

    private static String readAll(InputStream input) throws IOException {
        try (InputStream in = input) {
            return new String(readBytes(in), StandardCharsets.UTF_8);
        }
    }

    private static String read(File file) throws IOException {
        try (InputStream input = new FileInputStream(file)) {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int count;
            while ((count = input.read(buffer)) > 0) output.write(buffer, 0, count);
            String text = output.toString(StandardCharsets.UTF_8.name());
            // A BOM from a Windows editor must not break the JSON.
            return text.startsWith("\uFEFF") ? text.substring(1) : text;
        }
    }

    /** Temp file + rename, so an adb pull never sees half a file. */
    private static void writeAtomically(File target, String text) {
        File temp = new File(target.getParentFile(), target.getName() + ".tmp");
        try (OutputStream output = new FileOutputStream(temp)) {
            output.write(text.getBytes(StandardCharsets.UTF_8));
        } catch (IOException exception) {
            NewXLogger.printException(() -> "Could not write " + target.getName(), exception);
            return;
        }
        if (!temp.renameTo(target)) {
            NewXLogger.printInfo(() -> "Could not rename " + temp.getName());
        }
    }
}

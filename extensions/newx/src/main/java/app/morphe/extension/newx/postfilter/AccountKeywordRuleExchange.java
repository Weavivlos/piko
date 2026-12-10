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
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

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
 * </ul>
 * Only X itself and adb (shell) can write there on Android 11+, so no other app can inject rules;
 * pushing a file needs no screen operation (no phone lock). Why: owner's request 2026/12/10.
 */
final class AccountKeywordRuleExchange implements AccountKeywordRuleStore.Exchange {
    static final String IMPORT_FILE = "piko-account-rules.import.json";
    static final String EXPORT_FILE = "piko-account-rules.json";
    static final String RESULT_FILE = "piko-account-rules.import-result.json";
    private static final long POLL_INTERVAL_MS = 2000;
    private static final int MAX_IMPORT_BYTES = 4 * 1024 * 1024;

    private final ExecutorService writer = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "PikoAccountRuleExport");
        thread.setDaemon(true);
        return thread;
    });
    @Nullable private File dir;
    private long lastPoll = -POLL_INTERVAL_MS;
    private long rejectedModified = -1;
    private long rejectedLength = -1;
    private long readModified = -1;
    private long readLength = -1;
    @Nullable private volatile String pendingExport;

    @Override
    public synchronized String poll() {
        long now = SystemClock.elapsedRealtime();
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
            return json;
        } catch (IOException exception) {
            NewXLogger.printException(() -> "Could not read " + IMPORT_FILE, exception);
            return null;
        }
    }

    @Override
    public synchronized void finished(AccountKeywordRuleStore.ImportResult result) {
        File folder = folder();
        if (folder == null) return;
        if (result.ok) {
            File file = new File(folder, IMPORT_FILE);
            // Delete only the file that was read: a newer push stays for the next poll.
            if (file.lastModified() == readModified && file.length() == readLength && !file.delete()) {
                NewXLogger.printInfo(() -> "Could not delete " + IMPORT_FILE);
            }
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
    private static void hookResume(Context context) {
        if (!(context.getApplicationContext() instanceof Application application)) return;
        application.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
            @Override public void onActivityResumed(Activity activity) {
                try {
                    AccountKeywordRuleStore.shared().getRules(); // polls the inbox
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

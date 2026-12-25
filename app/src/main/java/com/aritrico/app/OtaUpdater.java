package com.aritrico.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Build;
import android.util.Base64;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;

public final class OtaUpdater {
    public static final String SITE_HOST = "arifelettrico.netlify.app";
    public static final String SITE_BASE = "https://" + SITE_HOST;
    public static final String BUNDLED_CACHE_NAME = "aritrico-v12.0.1";

    private static final String TAG = "AriTricoOTA";
    private static final String PREFS = "aritrico_ota_prefs";
    private static final String DIR_LIVE = "ota_www";
    private static final String DIR_TMP = "ota_tmp";
    private static final String DIR_OLD = "ota_old";
    private static final String KEY_APK_VC = "apk_version_code";
    private static final String KEY_SW_CACHE = "sw_cache_name";
    private static final String KEY_INDEX_ETAG = "index_etag";
    private static final String KEY_INDEX_SHA = "index_sha256";
    private static final String KEY_LAST_CHECK = "last_check_ms";
    private static final long MIN_INTERVAL_MS = 5L * 60L * 1000L; // 5 minutes
    private static final int MAX_FILE_BYTES = 12 * 1024 * 1024;   // 12 MB safety cap

    private static final String[] CORE_STATIC_FILES = {
        "manifest.webmanifest",
        "icon-192.png",
        "icon-512.png",
        "icon-maskable-512.png",
        "apple-touch-icon.png",
        "favicon-32.png",
        "icon.svg",
        "arif.png"
    };

    private static final Pattern CACHE_PATTERN =
        Pattern.compile("const\\s+CACHE_NAME\\s*=\\s*[\"']([^\"']+)[\"']");
    private static final Pattern VER_PATTERN =
        Pattern.compile("v(\\d+)(?:\\.(\\d+))?(?:\\.(\\d+))?", Pattern.CASE_INSENSITIVE);
    private static final Pattern PROT_KEY_PATTERN =
        Pattern.compile("K=\"([A-Za-z0-9]+)\"");
    private static final Pattern PROT_PAYLOAD_PATTERN =
        Pattern.compile("P=\"([A-Za-z0-9+/=]+)\"");

    private static final AtomicBoolean CHECKING = new AtomicBoolean(false);
    public static final Object FILE_LOCK = new Object();

    public interface Callback {
        void onUpdateReady(String versionLabel);
    }

    private OtaUpdater() {}

    public static boolean ensureApkBaseline(Context ctx, int versionCode) {
        try {
            SharedPreferences prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            int savedVc = prefs.getInt(KEY_APK_VC, -1);
            if (savedVc != versionCode) {
                clearOta(ctx);
                prefs.edit().putInt(KEY_APK_VC, versionCode).apply();
                return true;
            }
        } catch (Throwable t) {
            Log.w(TAG, "Baseline check failed: " + t.getMessage());
        }
        return false;
    }

    public static void clearOta(Context ctx) {
        try {
            synchronized (FILE_LOCK) {
                deleteRecursive(new File(ctx.getFilesDir(), DIR_LIVE));
                deleteRecursive(new File(ctx.getFilesDir(), DIR_TMP));
                deleteRecursive(new File(ctx.getFilesDir(), DIR_OLD));
            }
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .remove(KEY_SW_CACHE)
                .remove(KEY_INDEX_ETAG)
                .remove(KEY_INDEX_SHA)
                .remove(KEY_LAST_CHECK)
                .apply();
        } catch (Throwable t) {
            Log.w(TAG, "clearOta failed: " + t.getMessage());
        }
    }

    public static File getLiveOtaDir(Context ctx) {
        return new File(ctx.getFilesDir(), DIR_LIVE);
    }

    public static byte[] readValidatedOtaIndexBytes(Context ctx) {
        synchronized (FILE_LOCK) {
            try {
                File f = new File(getLiveOtaDir(ctx), "index.html");
                if (!f.isFile() || f.length() < 50000L || f.length() > MAX_FILE_BYTES) return null;
                byte[] buf = new byte[(int) f.length()];
                try (java.io.FileInputStream fis = new java.io.FileInputStream(f)) {
                    int off = 0, n;
                    while (off < buf.length && (n = fis.read(buf, off, buf.length - off)) != -1) {
                        off += n;
                    }
                    if (off != buf.length) return null;
                }
                if (!isValidAppHtml(buf)) {
                    Log.w(TAG, "Stored ota_www/index.html invalid; clearing OTA.");
                    clearOta(ctx);
                    return null;
                }
                return buf;
            } catch (Throwable t) {
                Log.w(TAG, "readValidatedOtaIndexBytes failed: " + t.getMessage());
                return null;
            }
        }
    }

    public static boolean hasValidOta(Context ctx) {
        synchronized (FILE_LOCK) {
            File f = new File(getLiveOtaDir(ctx), "index.html");
            return f.isFile() && f.length() >= 50000L;
        }
    }

    public static File resolveOtaFile(Context ctx, String relPath) {
        if (!isSafeRelPath(relPath)) return null;
        synchronized (FILE_LOCK) {
            if (!hasValidOta(ctx)) return null;
            File f = new File(getLiveOtaDir(ctx), relPath);
            return f.isFile() ? f : null;
        }
    }

    public static boolean isSafeRelPath(String relPath) {
        if (relPath == null || relPath.isEmpty()) return false;
        if (relPath.startsWith("/") || relPath.contains("..") || relPath.contains("\\")) return false;
        if (relPath.contains("\0") || relPath.contains("?")) return false;
        return true;
    }

    public static void checkInBackground(final Context ctx, final String userAgent, final boolean force, final Callback callback) {
        if (!isOnline(ctx)) return;
        SharedPreferences prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        long now = System.currentTimeMillis();
        long last = prefs.getLong(KEY_LAST_CHECK, 0L);
        if (!force && (now - last) < MIN_INTERVAL_MS) return;
        if (!CHECKING.compareAndSet(false, true)) return;

        final Context appCtx = ctx.getApplicationContext();
        final String safeUa = (userAgent == null || userAgent.trim().isEmpty())
            ? "Mozilla/5.0 (Linux; Android 13; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Mobile Safari/537.36"
            : userAgent;

        new Thread(() -> {
            try {
                runCheck(appCtx, safeUa, callback);
            } catch (Throwable e) {
                Log.w(TAG, "OTA check skipped: " + e.getMessage());
            } finally {
                try {
                    appCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                        .edit().putLong(KEY_LAST_CHECK, System.currentTimeMillis()).apply();
                } catch (Throwable ignored) {}
                CHECKING.set(false);
            }
        }, "AriTricoOtaThread").start();
    }

    private static int[] parseVersion(String name) {
        if (name == null) return null;
        Matcher m = VER_PATTERN.matcher(name);
        if (!m.find()) return null;
        int major = Integer.parseInt(m.group(1));
        int minor = m.group(2) != null ? Integer.parseInt(m.group(2)) : 0;
        int patch = m.group(3) != null ? Integer.parseInt(m.group(3)) : 0;
        return new int[]{major, minor, patch};
    }

    private static int compareVersion(String a, String b) {
        int[] va = parseVersion(a);
        int[] vb = parseVersion(b);
        if (va == null || vb == null) return 0;
        for (int i = 0; i < 3; i++) {
            if (va[i] != vb[i]) return Integer.compare(va[i], vb[i]);
        }
        return 0;
    }

    private static void runCheck(Context ctx, String ua, Callback callback) {
        SharedPreferences prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String currentCache = prefs.getString(KEY_SW_CACHE, BUNDLED_CACHE_NAME);
        if (currentCache == null || currentCache.isEmpty()) currentCache = BUNDLED_CACHE_NAME;
        String savedEtag = prefs.getString(KEY_INDEX_ETAG, "");
        String savedSha = prefs.getString(KEY_INDEX_SHA, "");

        // 1. Check remote sw.js for CACHE_NAME version marker (tiny ~1.8 KB file)
        String remoteCache = "";
        FetchResult swRes = httpGet(SITE_BASE + "/sw.js?t=" + System.currentTimeMillis(), ua, null);
        if (swRes != null && swRes.code == HttpURLConnection.HTTP_OK && swRes.body != null) {
            String swText = new String(swRes.body, StandardCharsets.UTF_8);
            Matcher m = CACHE_PATTERN.matcher(swText);
            if (m.find()) {
                remoteCache = m.group(1).trim();
            }
        }

        // CRITICAL: Never downgrade to an older Netlify version than the APK baseline or current OTA!
        if (remoteCache.isEmpty()) {
            Log.w(TAG, "Remote sw.js CACHE_NAME missing; skipping OTA.");
            return;
        }
        int cmpBundled = compareVersion(remoteCache, BUNDLED_CACHE_NAME);
        int cmpCurrent = compareVersion(remoteCache, currentCache);
        if (parseVersion(remoteCache) == null) {
            Log.w(TAG, "Unparseable remote cache name: " + remoteCache);
            return;
        }
        if (cmpBundled < 0 || cmpCurrent < 0) {
            Log.i(TAG, "Remote " + remoteCache + " is older than local " + currentCache + " — ignoring.");
            return;
        }

        // 2. Conditional GET on index.html (Netlify auto-updates ETag on every deploy!)
        FetchResult idxRes = httpGet(SITE_BASE + "/index.html?t=" + System.currentTimeMillis(), ua, savedEtag.isEmpty() ? null : savedEtag);
        if (idxRes == null) return;

        if (idxRes.code == HttpURLConnection.HTTP_NOT_MODIFIED) {
            if (cmpCurrent == 0) {
                return; // Up to date!
            }
            idxRes = httpGet(SITE_BASE + "/index.html?t=" + System.currentTimeMillis(), ua, null);
            if (idxRes == null || idxRes.code != HttpURLConnection.HTTP_OK || idxRes.body == null) return;
        }

        if (idxRes.code != HttpURLConnection.HTTP_OK || idxRes.body == null) return;

        // If remote matches bundled version on first check, only record baseline — never overwrite clean APK assets!
        if (!hasValidOta(ctx) && cmpBundled == 0) {
            String remoteEtag0 = idxRes.etag != null ? idxRes.etag : "";
            String rawSha0 = sha256Hex(idxRes.body);
            prefs.edit()
                .putString(KEY_SW_CACHE, remoteCache)
                .putString(KEY_INDEX_ETAG, remoteEtag0)
                .putString(KEY_INDEX_SHA, rawSha0)
                .apply();
            return;
        }

        String remoteSha = sha256Hex(idxRes.body);
        if (cmpCurrent == 0 && !savedSha.isEmpty() && savedSha.equals(remoteSha)) {
            return; // Identical file already applied!
        }

        // Unpack protect.py loader right here in Java so WebView never relies on DecompressionStream/document.write!
        byte[] cleanHtml = unpackIfProtected(idxRes.body);
        if (!isValidAppHtml(cleanHtml)) {
            Log.w(TAG, "Remote index.html (after unpack) failed validation; aborting OTA.");
            return;
        }

        // 3. Stage verified update into ota_tmp/
        File tmpDir = new File(ctx.getFilesDir(), DIR_TMP);
        deleteRecursive(tmpDir);
        if (!tmpDir.mkdirs()) return;

        try {
            writeBytes(new File(tmpDir, "index.html"), cleanHtml);
            if (swRes != null && swRes.code == HttpURLConnection.HTTP_OK && swRes.body != null) {
                writeBytes(new File(tmpDir, "sw.js"), swRes.body);
            }

            Set<String> assetSet = new LinkedHashSet<>();
            for (String f : CORE_STATIC_FILES) assetSet.add(f);

            FetchResult mfRes = httpGet(SITE_BASE + "/manifest.webmanifest?t=" + System.currentTimeMillis(), ua, null);
            if (mfRes != null && mfRes.code == HttpURLConnection.HTTP_OK && mfRes.body != null) {
                writeBytes(new File(tmpDir, "manifest.webmanifest"), mfRes.body);
                assetSet.remove("manifest.webmanifest");
                parseManifestIcons(mfRes.body, assetSet);
            }

            for (String rel : assetSet) {
                if (!isSafeRelPath(rel)) continue;
                FetchResult res = httpGet(SITE_BASE + "/" + rel, ua, null);
                if (res != null && res.code == HttpURLConnection.HTTP_OK && res.body != null && res.body.length > 0) {
                    File dest = new File(tmpDir, rel);
                    File parent = dest.getParentFile();
                    if (parent != null && !parent.exists()) parent.mkdirs();
                    writeBytes(dest, res.body);
                }
            }

            // 4. Atomic swap: ota_www -> ota_old, ota_tmp -> ota_www
            File liveDir = getLiveOtaDir(ctx);
            File oldDir = new File(ctx.getFilesDir(), DIR_OLD);
            synchronized (FILE_LOCK) {
                deleteRecursive(oldDir);
                if (liveDir.exists()) {
                    if (!liveDir.renameTo(oldDir)) {
                        deleteRecursive(tmpDir);
                        return;
                    }
                }
                if (!tmpDir.renameTo(liveDir)) {
                    if (oldDir.exists()) oldDir.renameTo(liveDir);
                    deleteRecursive(tmpDir);
                    return;
                }
                deleteRecursive(oldDir);
            }

            String remoteEtag = idxRes.etag != null ? idxRes.etag : "";
            prefs.edit()
                .putString(KEY_SW_CACHE, remoteCache)
                .putString(KEY_INDEX_ETAG, remoteEtag)
                .putString(KEY_INDEX_SHA, remoteSha)
                .apply();

            if (callback != null) callback.onUpdateReady(remoteCache);
        } catch (Throwable e) {
            Log.w(TAG, "OTA staging failed: " + e.getMessage());
            deleteRecursive(tmpDir);
        }
    }

    /**
     * Reads the bundled index asset, unpacks the build-time protected wrapper when present,
     * and validates the resulting AriTrico HTML before WebView receives it.
     */
    public static byte[] readBundledIndex(InputStream input) {
        if (input == null) return null;
        try (InputStream in = input; ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int total = 0;
            int n;
            while ((n = in.read(buf)) != -1) {
                total += n;
                if (total > MAX_FILE_BYTES) return null;
                bos.write(buf, 0, n);
            }
            byte[] html = unpackIfProtected(bos.toByteArray());
            return isValidAppHtml(html) ? html : null;
        } catch (Throwable t) {
            Log.w(TAG, "Bundled index unpack failed: " + t.getMessage());
            return null;
        }
    }

    private static byte[] unpackIfProtected(byte[] raw) {
        if (raw == null || raw.length == 0) return raw;
        String text = new String(raw, StandardCharsets.UTF_8);
        if (!text.contains("DecompressionStream") || !text.contains("P=\"")) {
            return raw; // Already plain HTML
        }
        try {
            Matcher mk = PROT_KEY_PATTERN.matcher(text);
            Matcher mp = PROT_PAYLOAD_PATTERN.matcher(text);
            if (!mk.find() || !mp.find()) return null;
            byte[] keyBytes = mk.group(1).getBytes(StandardCharsets.US_ASCII);
            byte[] xored = Base64.decode(mp.group(1), Base64.DEFAULT);
            byte[] gz = new byte[xored.length];
            for (int i = 0; i < xored.length; i++) {
                gz[i] = (byte) (xored[i] ^ keyBytes[i % keyBytes.length]);
            }
            try (GZIPInputStream gis = new GZIPInputStream(new ByteArrayInputStream(gz));
                 ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
                byte[] buf = new byte[8192];
                int total = 0;
                int n;
                while ((n = gis.read(buf)) != -1) {
                    total += n;
                    if (total > MAX_FILE_BYTES) return null;
                    bos.write(buf, 0, n);
                }
                return bos.toByteArray();
            }
        } catch (Throwable t) {
            Log.w(TAG, "Failed to unpack protected loader: " + t.getMessage());
            return null;
        }
    }

    private static boolean isValidAppHtml(byte[] data) {
        if (data == null || data.length < 50000) return false;
        String full = new String(data, StandardCharsets.UTF_8);
        String lowHead = full.substring(0, Math.min(full.length(), 4096)).trim().toLowerCase();
        boolean isHtml = lowHead.startsWith("<!doctype html") || lowHead.startsWith("<html");
        boolean hasAppShell = full.contains("id=\"studioSvg\"") && full.contains("class=\"app\"");
        boolean isStillPacked = full.contains("DecompressionStream") && full.contains("document.write(t)");
        return isHtml && hasAppShell && !isStillPacked;
    }

    private static void parseManifestIcons(byte[] mfBytes, Set<String> out) {
        try {
            JSONObject obj = new JSONObject(new String(mfBytes, StandardCharsets.UTF_8));
            JSONArray icons = obj.optJSONArray("icons");
            if (icons == null) return;
            for (int i = 0; i < icons.length(); i++) {
                JSONObject item = icons.optJSONObject(i);
                if (item == null) continue;
                String src = item.optString("src", "").trim();
                if (src.startsWith("./")) src = src.substring(2);
                if (isSafeRelPath(src)) out.add(src);
            }
        } catch (Throwable ignored) {}
    }

    private static boolean isOnline(Context ctx) {
        try {
            ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return false;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                Network nw = cm.getActiveNetwork();
                if (nw == null) return false;
                NetworkCapabilities cap = cm.getNetworkCapabilities(nw);
                return cap != null && cap.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
            } else {
                android.net.NetworkInfo ni = cm.getActiveNetworkInfo();
                return ni != null && ni.isConnected();
            }
        } catch (Throwable e) {
            return false;
        }
    }

    private static final class FetchResult {
        final int code;
        final String etag;
        final byte[] body;
        FetchResult(int code, String etag, byte[] body) {
            this.code = code;
            this.etag = etag;
            this.body = body;
        }
    }

    private static FetchResult httpGet(String urlStr, String userAgent, String ifNoneMatch) {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(urlStr);
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(12000);
            conn.setUseCaches(false);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", userAgent);
            conn.setRequestProperty("Cache-Control", "no-cache");
            conn.setRequestProperty("Pragma", "no-cache");
            if (ifNoneMatch != null && !ifNoneMatch.isEmpty()) {
                conn.setRequestProperty("If-None-Match", ifNoneMatch);
            }
            int code = conn.getResponseCode();
            String etag = conn.getHeaderField("ETag");
            if (code != HttpURLConnection.HTTP_OK) {
                return new FetchResult(code, etag, null);
            }
            InputStream in = conn.getInputStream();
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int total = 0;
            int n;
            while ((n = in.read(buf)) != -1) {
                total += n;
                if (total > MAX_FILE_BYTES) {
                    in.close();
                    return null;
                }
                bos.write(buf, 0, n);
            }
            in.close();
            return new FetchResult(code, etag, bos.toByteArray());
        } catch (Throwable e) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static String sha256Hex(byte[] bytes) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest(bytes);
            StringBuilder sb = new StringBuilder(d.length * 2);
            for (byte b : d) sb.append(String.format("%02x", b & 0xff));
            return sb.toString();
        } catch (Throwable e) {
            return "";
        }
    }

    private static void writeBytes(File dest, byte[] data) throws Exception {
        try (FileOutputStream fos = new FileOutputStream(dest)) {
            fos.write(data);
        }
    }

    private static void deleteRecursive(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            File[] kids = f.listFiles();
            if (kids != null) {
                for (File k : kids) deleteRecursive(k);
            }
        }
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }
}

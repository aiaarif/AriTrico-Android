package com.aritrico.app;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;
import android.print.PrintAttributes;
import android.print.PrintDocumentAdapter;
import android.print.PrintManager;
import android.provider.MediaStore;
import android.util.Base64;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.webkit.ConsoleMessage;
import android.webkit.DownloadListener;
import android.content.pm.PackageInfo;
import android.graphics.Bitmap;
import android.net.http.SslError;
import android.webkit.SslErrorHandler;
import android.webkit.WebResourceError;
import android.webkit.JavascriptInterface;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

public class MainActivity extends Activity {
    private static final String TAG = "AriTricoApp";
    private static final String CRASH_PREFS = "aritrico_crash_prefs";
    private static final String KEY_CRASH_LOG = "last_crash_log";

    private static final int FILE_CHOOSER_REQ = 4201;
    private static final String APP_URL = OtaUpdater.SITE_BASE + "/index.html";
    private static final int BG_COLOR = Color.parseColor("#001124");

    // Return a self-unregistering Service Worker so the browser SW never conflicts with native OTA caching.
    private static final byte[] NOOP_SW_BYTES = (
        "self.addEventListener('install',()=>self.skipWaiting());" +
        "self.addEventListener('activate',e=>e.waitUntil(" +
        "caches.keys().then(ks=>Promise.all(ks.map(k=>caches.delete(k))))" +
        ".then(()=>self.registration.unregister()).then(()=>self.clients.claim())));"
    ).getBytes(StandardCharsets.UTF_8);

    private static final String BRIDGE_JS =
        "(function(){" +
        "if(window.__ariNativeBridge){return;}" +
        "window.__ariNativeBridge=true;" +
        "if(!window.AndroidBridge){return;}" +
        "var origPrint=window.print;" +
        "window.print=function(){" +
        "try{window.AndroidBridge.printPage();}catch(e){if(origPrint)origPrint.call(window);}" +
        "};" +
        "var origClick=HTMLAnchorElement.prototype.click;" +
        "HTMLAnchorElement.prototype.click=function(){" +
        "try{" +
        "var h=this.getAttribute('href')||this.href||'';" +
        "var d=this.getAttribute('download')||this.download||'';" +
        "if(d&&h.indexOf('data:')===0){window.AndroidBridge.saveDataUrl(h,d);return;}" +
        "if(d&&h.indexOf('blob:')===0){" +
        "fetch(h).then(function(r){return r.blob();}).then(function(b){" +
        "var fr=new FileReader();fr.onloadend=function(){window.AndroidBridge.saveDataUrl(fr.result,d);};fr.readAsDataURL(b);" +
        "}).catch(function(){});return;}" +
        "}catch(e){}" +
        "return origClick.apply(this,arguments);" +
        "};" +
        "})();";

    private static boolean crashHandlerInstalled = false;

    private WebView webView;
    private LinearLayout updateBanner;
    private ValueCallback<Uri[]> filePathCallback;
    private final Handler uiHandler = new Handler(Looper.getMainLooper());
    private long lastBackPressMs = 0L;
    private String webUserAgent = "";
    private final StringBuilder webErrors = new StringBuilder();
    private boolean fallbackTried = false;
    private volatile String lastMainSource = "none";
    private volatile boolean pageStarted = false;
    private volatile boolean pageFinished = false;
    private final Runnable onCreateWatchdog = this::verifyAppRendered;

    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        installCrashHandler();

        // If the previous launch crashed unexpectedly, show the exact stack trace instead of crash-looping.
        String prevCrash = readSavedCrash();
        if (prevCrash != null && !prevCrash.isEmpty()) {
            showErrorScreen(prevCrash, true);
            return;
        }

        try {
            boolean upgraded = OtaUpdater.ensureApkBaseline(this, BuildConfig.VERSION_CODE);

            FrameLayout root = new FrameLayout(this);
            root.setBackgroundColor(BG_COLOR);

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                root.setOnApplyWindowInsetsListener((v, windowInsets) -> {
                    try {
                        Insets insets = windowInsets.getInsets(
                            WindowInsets.Type.systemBars() | WindowInsets.Type.ime()
                        );
                        v.setPadding(insets.left, insets.top, insets.right, insets.bottom);
                    } catch (Throwable ignored) {}
                    return WindowInsets.CONSUMED;
                });
            } else {
                root.setFitsSystemWindows(true);
            }

            webView = new WebView(this);
            webView.setBackgroundColor(BG_COLOR);
            webView.setOverScrollMode(View.OVER_SCROLL_NEVER);
            webView.setVerticalScrollBarEnabled(false);
            webView.setHorizontalScrollBarEnabled(false);

            WebSettings s = webView.getSettings();
            s.setJavaScriptEnabled(true);
            s.setDomStorageEnabled(true);
            s.setDatabaseEnabled(true);
            s.setAllowFileAccess(false);
            s.setAllowContentAccess(true);
            s.setMediaPlaybackRequiresUserGesture(false);
            s.setSupportMultipleWindows(true);
            s.setJavaScriptCanOpenWindowsAutomatically(false);
            s.setCacheMode(WebSettings.LOAD_NO_CACHE);
            s.setTextZoom(100);
            try {
                webUserAgent = s.getUserAgentString();
            } catch (Throwable ignored) {
                webUserAgent = "";
            }

            webView.addJavascriptInterface(new AndroidBridge(), "AndroidBridge");
            webView.setWebViewClient(new AriWebViewClient());
            webView.setWebChromeClient(new AriWebChromeClient());
            webView.setDownloadListener(new DownloadListener() {
                @Override
                public void onDownloadStart(String url, String userAgent, String contentDisposition, String mimetype, long contentLength) {
                    if (url != null && url.startsWith("data:")) {
                        String fn = (mimetype != null && mimetype.contains("json")) ? "electrical-diagram.json" : "electrical-diagram.png";
                        saveDataUrlToDownloads(url, fn);
                    } else if (url != null) {
                        openExternalUrl(url);
                    }
                }
            });

            root.addView(webView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            ));

            updateBanner = buildUpdateBanner();
            FrameLayout.LayoutParams bp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL
            );
            int m = dp(12);
            bp.setMargins(m, 0, m, dp(14));
            root.addView(updateBanner, bp);

            // Attach content view FIRST before touching WindowInsetsController!
            setContentView(root);
            root.post(this::configureSystemBars);

            if (upgraded) {
                try { webView.clearCache(true); } catch (Throwable ignored) {}
            }

            // Instant offline-first launch straight into validated OTA or APK-bundled workspace
            pageStarted = false;
            pageFinished = false;
            lastMainSource = "loading";
            webView.loadUrl(APP_URL);

            // Watchdog runs even if onPageFinished() never fires (no silent blank #001124 screen!)
            uiHandler.postDelayed(onCreateWatchdog, 5000L);

            // Non-blocking background update check against Netlify shortly after launch
            uiHandler.postDelayed(() -> triggerOtaCheck(true), 3000L);
        } catch (Throwable t) {
            String trace = formatThrowable(t);
            saveCrash(trace);
            showErrorScreen(trace, false);
        }
    }

    private void installCrashHandler() {
        if (crashHandlerInstalled) return;
        crashHandlerInstalled = true;
        final Context appCtx = getApplicationContext();
        final Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, throwable) -> {
            try {
                String info = "Thread: " + thread.getName() + "\n"
                    + "Android API: " + Build.VERSION.SDK_INT + " (" + Build.MODEL + ")\n"
                    + "App: v" + BuildConfig.VERSION_NAME + " (" + BuildConfig.VERSION_CODE + ")\n\n"
                    + formatThrowable(throwable);
                appCtx.getSharedPreferences(CRASH_PREFS, Context.MODE_PRIVATE)
                    .edit()
                    .putString(KEY_CRASH_LOG, info)
                    .commit();
            } catch (Throwable ignored) {}
            if (prev != null) {
                prev.uncaughtException(thread, throwable);
            }
        });
    }

    private String readSavedCrash() {
        try {
            return getSharedPreferences(CRASH_PREFS, Context.MODE_PRIVATE).getString(KEY_CRASH_LOG, "");
        } catch (Throwable ignored) {
            return "";
        }
    }

    private void saveCrash(String text) {
        try {
            getSharedPreferences(CRASH_PREFS, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_CRASH_LOG, text)
                .commit();
        } catch (Throwable ignored) {}
    }

    private void clearSavedCrash() {
        try {
            getSharedPreferences(CRASH_PREFS, Context.MODE_PRIVATE)
                .edit()
                .remove(KEY_CRASH_LOG)
                .commit();
        } catch (Throwable ignored) {}
    }

    private static String formatThrowable(Throwable t) {
        StringWriter sw = new StringWriter();
        t.printStackTrace(new PrintWriter(sw));
        String out = sw.toString();
        return out.length() > 6000 ? out.substring(0, 6000) : out;
    }

    private void showErrorScreen(final String errorText, final boolean fromPreviousLaunch) {
        try {
            if (webView != null) {
                try { webView.destroy(); } catch (Throwable ignored) {}
                webView = null;
            }
            LinearLayout container = new LinearLayout(this);
            container.setOrientation(LinearLayout.VERTICAL);
            container.setBackgroundColor(BG_COLOR);
            container.setPadding(dp(16), dp(36), dp(16), dp(24));

            TextView heading = new TextView(this);
            heading.setText((fromPreviousLaunch ? "Previous Launch Error" : "AriTrico Diagnostic") + " (v" + BuildConfig.VERSION_NAME + " #" + BuildConfig.VERSION_CODE + ")");
            heading.setTextColor(Color.parseColor("#FCA5A5"));
            heading.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f);
            heading.setTypeface(null, Typeface.BOLD);
            container.addView(heading);

            TextView hint = new TextView(this);
            hint.setText("Tap Copy Error and share the message so it can be fixed:");
            hint.setTextColor(Color.parseColor("#CBD5E1"));
            hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
            hint.setPadding(0, dp(6), 0, dp(10));
            container.addView(hint);

            ScrollView scroll = new ScrollView(this);
            LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
            );
            GradientDrawable logBg = new GradientDrawable();
            logBg.setColor(Color.parseColor("#0B192C"));
            logBg.setCornerRadius(dp(10));
            logBg.setStroke(dp(1), Color.parseColor("#334155"));
            scroll.setBackground(logBg);
            scroll.setPadding(dp(10), dp(10), dp(10), dp(10));

            TextView logTv = new TextView(this);
            logTv.setText(errorText);
            logTv.setTextColor(Color.parseColor("#E2E8F0"));
            logTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
            logTv.setTypeface(Typeface.MONOSPACE);
            logTv.setTextIsSelectable(true);
            scroll.addView(logTv);
            container.addView(scroll, sp);

            LinearLayout btnRow = new LinearLayout(this);
            btnRow.setOrientation(LinearLayout.HORIZONTAL);
            btnRow.setPadding(0, dp(12), 0, 0);

            Button copyBtn = new Button(this);
            copyBtn.setAllCaps(false);
            copyBtn.setText("Copy Error");
            copyBtn.setTextColor(Color.parseColor("#082032"));
            copyBtn.setTypeface(null, Typeface.BOLD);
            GradientDrawable cBg = new GradientDrawable();
            cBg.setColor(Color.parseColor("#38BDF8"));
            cBg.setCornerRadius(dp(9));
            copyBtn.setBackground(cBg);
            copyBtn.setOnClickListener(v -> {
                try {
                    ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                    if (cm != null) {
                        cm.setPrimaryClip(ClipData.newPlainText("AriTrico Error", errorText));
                        Toast.makeText(this, "Error copied!", Toast.LENGTH_SHORT).show();
                    }
                } catch (Throwable ignored) {}
            });
            LinearLayout.LayoutParams bp1 = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            bp1.setMarginEnd(dp(8));
            btnRow.addView(copyBtn, bp1);

            Button retryBtn = new Button(this);
            retryBtn.setAllCaps(false);
            retryBtn.setText("Try Open App");
            retryBtn.setTextColor(Color.parseColor("#F8FAFC"));
            retryBtn.setTypeface(null, Typeface.BOLD);
            GradientDrawable rBg = new GradientDrawable();
            rBg.setColor(Color.parseColor("#1E3A5F"));
            rBg.setCornerRadius(dp(9));
            retryBtn.setBackground(rBg);
            retryBtn.setOnClickListener(v -> {
                clearSavedCrash();
                recreate();
            });
            LinearLayout.LayoutParams bp2 = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            btnRow.addView(retryBtn, bp2);

            container.addView(btnRow);
            setContentView(container);
        } catch (Throwable ignored) {}
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (webView != null) {
            try { webView.onResume(); } catch (Throwable ignored) {}
            triggerOtaCheck(false);
        }
    }

    @Override
    protected void onPause() {
        if (webView != null) {
            try { webView.onPause(); } catch (Throwable ignored) {}
        }
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        uiHandler.removeCallbacksAndMessages(null);
        if (webView != null) {
            try { webView.destroy(); } catch (Throwable ignored) {}
            webView = null;
        }
        super.onDestroy();
    }

    @SuppressWarnings("deprecation")
    private void configureSystemBars() {
        try {
            Window w = getWindow();
            if (w == null) return;
            View decor = w.getDecorView();
            if (decor == null) return;
            if (Build.VERSION.SDK_INT < 35) {
                w.setStatusBarColor(BG_COLOR);
                w.setNavigationBarColor(BG_COLOR);
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                WindowInsetsController ctrl = w.getInsetsController();
                if (ctrl != null) {
                    ctrl.setSystemBarsAppearance(
                        0,
                        WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS |
                        WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
                    );
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "configureSystemBars skipped: " + t.getMessage());
        }
    }

    private void triggerOtaCheck(boolean force) {
        try {
            OtaUpdater.checkInBackground(this, webUserAgent, force, versionLabel ->
                uiHandler.post(() -> {
                    if (!isFinishing() && updateBanner != null) {
                        updateBanner.setVisibility(View.VISIBLE);
                    }
                })
            );
        } catch (Throwable t) {
            Log.w(TAG, "triggerOtaCheck skipped: " + t.getMessage());
        }
    }

    private LinearLayout buildUpdateBanner() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setVisibility(View.GONE);
        bar.setPadding(dp(14), dp(11), dp(10), dp(11));

        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor("#101E2B"));
        bg.setCornerRadius(dp(14));
        bg.setStroke(dp(1), Color.parseColor("#38BDF8"));
        bar.setBackground(bg);
        bar.setElevation(dp(8));

        LinearLayout copy = new LinearLayout(this);
        copy.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        cp.setMarginEnd(dp(10));

        TextView title = new TextView(this);
        title.setText("New Update Available");
        title.setTextColor(Color.parseColor("#F8FAFC"));
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        title.setTypeface(null, Typeface.BOLD);

        TextView msg = new TextView(this);
        msg.setText("A newer version from Netlify is saved offline. Tap to reload.");
        msg.setTextColor(Color.parseColor("#CBD5E1"));
        msg.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        copy.addView(title);
        copy.addView(msg);
        bar.addView(copy, cp);

        Button updateBtn = new Button(this);
        updateBtn.setAllCaps(false);
        updateBtn.setText("Update Now");
        updateBtn.setTextColor(Color.parseColor("#082032"));
        updateBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        updateBtn.setTypeface(null, Typeface.BOLD);
        updateBtn.setPadding(dp(12), dp(6), dp(12), dp(6));
        GradientDrawable btnBg = new GradientDrawable();
        btnBg.setColor(Color.parseColor("#38BDF8"));
        btnBg.setCornerRadius(dp(9));
        updateBtn.setBackground(btnBg);
        updateBtn.setOnClickListener(v -> {
            bar.setVisibility(View.GONE);
            fallbackTried = false;
            pageStarted = false;
            pageFinished = false;
            lastMainSource = "update-reload";
            synchronized (webErrors) { webErrors.setLength(0); }
            if (webView != null) {
                webView.clearCache(true);
                webView.loadUrl(APP_URL);
                uiHandler.postDelayed(onCreateWatchdog, 5000L);
            }
        });
        bar.addView(updateBtn);

        TextView closeBtn = new TextView(this);
        closeBtn.setText("×");
        closeBtn.setTextColor(Color.parseColor("#94A3B8"));
        closeBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f);
        closeBtn.setPadding(dp(10), dp(2), dp(6), dp(2));
        closeBtn.setOnClickListener(v -> bar.setVisibility(View.GONE));
        bar.addView(closeBtn);

        return bar;
    }

    private void recordWebError(String msg) {
        if (msg == null) return;
        Log.e(TAG, msg);
        synchronized (webErrors) {
            if (webErrors.length() < 3500) {
                webErrors.append(msg).append("\n");
            }
        }
    }

    private String buildDiagReport(String probeVal, String errs) {
        String wvVer = "unknown";
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                PackageInfo pi = WebView.getCurrentWebViewPackage();
                if (pi != null) wvVer = pi.packageName + " " + pi.versionName;
            }
        } catch (Throwable ignored) {}
        return "App: v" + BuildConfig.VERSION_NAME + " (code " + BuildConfig.VERSION_CODE + ")\n"
            + "Device: " + Build.MANUFACTURER + " " + Build.MODEL + " (API " + Build.VERSION.SDK_INT + ")\n"
            + "WebView: " + wvVer + "\n"
            + "Source: " + lastMainSource + " | started=" + pageStarted + " | finished=" + pageFinished + "\n"
            + "Probe: " + probeVal + "\n\n"
            + (errs == null || errs.isEmpty() ? "No JS/WebView error captured." : errs);
    }

    private void verifyAppRendered() {
        if (webView == null || isFinishing()) return;
        try {
            String probe =
                "(function(){" +
                "var a=document.querySelector('.app');" +
                "var s=document.getElementById('studioSvg');" +
                "if(a&&s&&getComputedStyle(a).visibility!=='hidden'&&a.getBoundingClientRect().height>40){return 'OK';}" +
                "var sp=document.getElementById('s');" +
                "var bl=document.body?document.body.innerHTML.length:0;" +
                "return 'STUCK|rs='+document.readyState+'|vp='+window.innerWidth+'x'+window.innerHeight+'|bl='+bl+'|vis='+(a?getComputedStyle(a).visibility:'none')+'|h='+(a?Math.round(a.getBoundingClientRect().height):0)+'|loader='+(sp?'yes':'no')+'|url='+location.href;" +
                "})();";
            webView.evaluateJavascript(probe, value -> {
                if (value != null && value.contains("OK")) return;
                if (value == null) value = "null";
                Log.w(TAG, "Blank/stuck screen detected: " + value);
                // If an OTA copy was active, wipe it automatically and reload the clean APK-bundled copy!
                if (OtaUpdater.hasValidOta(MainActivity.this) && !fallbackTried) {
                    fallbackTried = true;
                    OtaUpdater.clearOta(MainActivity.this);
                    pageStarted = false;
                    pageFinished = false;
                    lastMainSource = "fallback-loading";
                    Toast.makeText(MainActivity.this, "Restoring built-in AriTrico copy…", Toast.LENGTH_SHORT).show();
                    if (webView != null) {
                        webView.clearCache(true);
                        webView.loadUrl(APP_URL);
                        uiHandler.postDelayed(onCreateWatchdog, 5000L);
                    }
                    return;
                }
                // Otherwise show diagnostic screen with exact probe + captured JS errors
                String errs;
                synchronized (webErrors) { errs = webErrors.toString(); }
                String diag = buildDiagReport(value, errs);
                showErrorScreen(diag, false);
            });
        } catch (Throwable ignored) {}
    }

    private void injectBridgeHelpers() {
        if (webView == null) return;
        try {
            webView.evaluateJavascript(BRIDGE_JS, null);
        } catch (Throwable ignored) {}
    }

    @Override
    public void onBackPressed() {
        if (webView == null) {
            super.onBackPressed();
            return;
        }
        try {
            String checkOverlaysJs =
                "(function(){" +
                "var ap=document.getElementById('aboutPage');" +
                "if(ap&&!ap.hidden){ap.hidden=true;return 'closed';}" +
                "var ms=document.getElementById('menuSheet');" +
                "if(ms&&ms.classList.contains('open')){ms.classList.remove('open');return 'closed';}" +
                "var sh=document.querySelector('.backdrop.open');" +
                "if(sh){sh.classList.remove('open');return 'closed';}" +
                "var lh=document.getElementById('learningHome');" +
                "if(lh&&!lh.hidden){lh.hidden=true;return 'closed';}" +
                "return 'none';" +
                "})();";
            webView.evaluateJavascript(checkOverlaysJs, value -> {
                if (value != null && value.contains("closed")) {
                    return;
                }
                long now = System.currentTimeMillis();
                if (now - lastBackPressMs < 2000L) {
                    finish();
                } else {
                    lastBackPressMs = now;
                    Toast.makeText(MainActivity.this, "Press Back again to exit", Toast.LENGTH_SHORT).show();
                }
            });
        } catch (Throwable t) {
            super.onBackPressed();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode == FILE_CHOOSER_REQ) {
            if (filePathCallback != null) {
                Uri[] results = null;
                if (resultCode == Activity.RESULT_OK && data != null) {
                    if (data.getData() != null) {
                        results = new Uri[]{data.getData()};
                    } else if (data.getClipData() != null && data.getClipData().getItemCount() > 0) {
                        results = new Uri[]{data.getClipData().getItemAt(0).getUri()};
                    }
                }
                filePathCallback.onReceiveValue(results);
                filePathCallback = null;
            }
            return;
        }
        super.onActivityResult(requestCode, resultCode, data);
    }

    private void openExternalUrl(String url) {
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(intent);
        } catch (Throwable e) {
            Toast.makeText(this, "No app found to open link", Toast.LENGTH_SHORT).show();
        }
    }

    private void saveDataUrlToDownloads(String dataUrl, String rawName) {
        try {
            if (dataUrl == null || !dataUrl.startsWith("data:")) return;
            int comma = dataUrl.indexOf(',');
            if (comma < 0) return;
            String header = dataUrl.substring(5, comma);
            String payload = dataUrl.substring(comma + 1);
            String mime = "application/octet-stream";
            int semi = header.indexOf(';');
            if (semi > 0) mime = header.substring(0, semi);
            else if (!header.isEmpty()) mime = header;

            boolean isB64 = header.contains(";base64");
            byte[] bytes = isB64
                ? Base64.decode(payload, Base64.DEFAULT)
                : Uri.decode(payload).getBytes(StandardCharsets.UTF_8);

            String safeName = (rawName == null || rawName.trim().isEmpty())
                ? "electrical-diagram.bin"
                : rawName.replaceAll("[^a-zA-Z0-9._-]", "_");

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ContentResolver cr = getContentResolver();
                ContentValues cv = new ContentValues();
                cv.put(MediaStore.Downloads.DISPLAY_NAME, safeName);
                cv.put(MediaStore.Downloads.MIME_TYPE, mime);
                cv.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
                Uri uri = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
                if (uri != null) {
                    try (OutputStream os = cr.openOutputStream(uri)) {
                        if (os != null) os.write(bytes);
                    }
                    runOnUiThread(() -> Toast.makeText(this, "Saved to Downloads: " + safeName, Toast.LENGTH_LONG).show());
                    return;
                }
            } else {
                File dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
                if (!dir.exists()) dir.mkdirs();
                File out = new File(dir, safeName);
                try (FileOutputStream fos = new FileOutputStream(out)) {
                    fos.write(bytes);
                }
                runOnUiThread(() -> Toast.makeText(this, "Saved to Downloads: " + safeName, Toast.LENGTH_LONG).show());
                return;
            }
        } catch (Throwable e) {
            runOnUiThread(() -> Toast.makeText(this, "Save failed: " + e.getMessage(), Toast.LENGTH_SHORT).show());
        }
    }

    private WebResourceResponse buildResponse(String path, InputStream in, String cacheHeader) {
        String mime = guessMime(path);
        String encoding = isTextMime(mime) ? "UTF-8" : null;
        Map<String, String> headers = new HashMap<>();
        headers.put("Cache-Control", cacheHeader);
        return new WebResourceResponse(mime, encoding, 200, "OK", headers, in);
    }

    private static String guessMime(String path) {
        String p = path.toLowerCase(Locale.ROOT);
        if (p.endsWith(".html") || p.endsWith(".htm")) return "text/html";
        if (p.endsWith(".js") || p.endsWith(".mjs")) return "application/javascript";
        if (p.endsWith(".webmanifest")) return "application/manifest+json";
        if (p.endsWith(".json")) return "application/json";
        if (p.endsWith(".css")) return "text/css";
        if (p.endsWith(".png")) return "image/png";
        if (p.endsWith(".jpg") || p.endsWith(".jpeg")) return "image/jpeg";
        if (p.endsWith(".webp")) return "image/webp";
        if (p.endsWith(".svg")) return "image/svg+xml";
        if (p.endsWith(".ico")) return "image/x-icon";
        if (p.endsWith(".mp3")) return "audio/mpeg";
        return "application/octet-stream";
    }

    private static boolean isTextMime(String mime) {
        return mime.startsWith("text/") || mime.contains("javascript") || mime.contains("json") || mime.contains("svg");
    }

    private int dp(int v) {
        return Math.round(TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()
        ));
    }

    private final class AndroidBridge {
        @JavascriptInterface
        public void saveDataUrl(String dataUrl, String filename) {
            saveDataUrlToDownloads(dataUrl, filename);
        }

        @JavascriptInterface
        public void printPage() {
            runOnUiThread(() -> {
                if (webView == null) return;
                try {
                    PrintManager pm = (PrintManager) getSystemService(Context.PRINT_SERVICE);
                    if (pm == null) return;
                    PrintDocumentAdapter adapter = webView.createPrintDocumentAdapter("AriTrico-Diagram");
                    PrintAttributes attrs = new PrintAttributes.Builder()
                        .setMediaSize(PrintAttributes.MediaSize.ISO_A4.asLandscape())
                        .build();
                    pm.print("AriTrico-Diagram", adapter, attrs);
                } catch (Throwable ignored) {}
            });
        }
    }

    private final class AriWebViewClient extends WebViewClient {
        @Override
        public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
            try {
                if (!"GET".equalsIgnoreCase(request.getMethod())) return null;
                Uri uri = request.getUrl();
                if (uri == null) return null;
                String host = uri.getHost();
                if (host == null || !host.equalsIgnoreCase(OtaUpdater.SITE_HOST)) {
                    return null;
                }
                String path = uri.getPath();
                if (path == null || path.isEmpty() || path.equals("/")) {
                    path = "/index.html";
                }
                if (path.equals("/sw.js")) {
                    return buildResponse("sw.js", new ByteArrayInputStream(NOOP_SW_BYTES), "no-store");
                }
                String rel = path.startsWith("/") ? path.substring(1) : path;
                if (!OtaUpdater.isSafeRelPath(rel)) return null;

                if ("index.html".equals(rel)) {
                    byte[] otaIdx = OtaUpdater.readValidatedOtaIndexBytes(MainActivity.this);
                    if (otaIdx != null) {
                        lastMainSource = "OTA (" + otaIdx.length + "B)";
                        return buildResponse(rel, new ByteArrayInputStream(otaIdx), "no-store");
                    }
                    try {
                        InputStream assetIn = getAssets().open("www/index.html");
                        byte[] bundledHtml = OtaUpdater.readBundledIndex(assetIn);
                        if (bundledHtml == null) {
                            throw new IllegalStateException("Bundled index failed unpack/validation");
                        }
                        lastMainSource = "APK-assets-protected";
                        return buildResponse(rel, new ByteArrayInputStream(bundledHtml), "no-store");
                    } catch (Throwable e) {
                        lastMainSource = "APK-open-FAILED";
                        recordWebError("Failed to open assets/www/index.html: " + e.getMessage());
                        return null;
                    }
                }

                File otaFile = OtaUpdater.resolveOtaFile(MainActivity.this, rel);
                if (otaFile != null) {
                    try {
                        return buildResponse(rel, new FileInputStream(otaFile), "no-store");
                    } catch (Throwable ignored) {}
                }

                try {
                    InputStream assetIn = getAssets().open("www/" + rel);
                    return buildResponse(rel, assetIn, "no-store");
                } catch (Throwable ignored) {
                    return null;
                }
            } catch (Throwable ignored) {
                return null;
            }
        }

        @Override
        public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            try {
                Uri uri = request.getUrl();
                if (uri == null) return false;
                String scheme = uri.getScheme();
                String host = uri.getHost();
                if ("mailto".equalsIgnoreCase(scheme) || "tel".equalsIgnoreCase(scheme) || "sms".equalsIgnoreCase(scheme)) {
                    openExternalUrl(uri.toString());
                    return true;
                }
                if (host != null && !host.equalsIgnoreCase(OtaUpdater.SITE_HOST)) {
                    openExternalUrl(uri.toString());
                    return true;
                }
            } catch (Throwable ignored) {}
            return false;
        }

        @Override
        public void onPageStarted(WebView view, String url, Bitmap favicon) {
            super.onPageStarted(view, url, favicon);
            pageStarted = true;
        }

        @Override
        public void onPageFinished(WebView view, String url) {
            super.onPageFinished(view, url);
            pageFinished = true;
            injectBridgeHelpers();
            uiHandler.postDelayed(() -> injectBridgeHelpers(), 1200L);
            uiHandler.removeCallbacks(onCreateWatchdog);
            uiHandler.postDelayed(onCreateWatchdog, 3000L);
        }

        @Override
        public void onReceivedHttpError(WebView view, WebResourceRequest request, WebResourceResponse errorResponse) {
            super.onReceivedHttpError(view, request, errorResponse);
            try {
                if (request != null && request.isForMainFrame() && errorResponse != null) {
                    recordWebError("HTTP error " + errorResponse.getStatusCode() + " for " + request.getUrl());
                }
            } catch (Throwable ignored) {}
        }

        @Override
        public void onReceivedSslError(WebView view, SslErrorHandler handler, SslError error) {
            recordWebError("SSL error: " + (error != null ? error.toString() : "unknown"));
            if (handler != null) handler.cancel();
        }

        @Override
        public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
            super.onReceivedError(view, request, error);
            try {
                if (request != null && request.isForMainFrame() && error != null) {
                    recordWebError("MainFrame error " + error.getErrorCode() + ": " + error.getDescription());
                }
            } catch (Throwable ignored) {}
        }

        @Override
        public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
            String msg = "WebView renderer exited (didCrash="
                + (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && detail != null && detail.didCrash())
                + ")";
            Log.e(TAG, msg);
            showErrorScreen(msg, false);
            return true;
        }
    }

    private final class AriWebChromeClient extends WebChromeClient {
        @Override
        public boolean onConsoleMessage(ConsoleMessage cm) {
            try {
                if (cm != null && cm.messageLevel() == ConsoleMessage.MessageLevel.ERROR) {
                    recordWebError("JS ERROR (L" + cm.lineNumber() + "): " + cm.message());
                }
            } catch (Throwable ignored) {}
            return super.onConsoleMessage(cm);
        }
        @Override
        public boolean onShowFileChooser(WebView webView, ValueCallback<Uri[]> callback, FileChooserParams params) {
            if (filePathCallback != null) {
                filePathCallback.onReceiveValue(null);
            }
            filePathCallback = callback;
            Intent intent = new Intent(Intent.ACTION_GET_CONTENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType("*/*");
            intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"application/json", "text/plain"});
            try {
                startActivityForResult(Intent.createChooser(intent, "Select AriTrico JSON"), FILE_CHOOSER_REQ);
                return true;
            } catch (Throwable e) {
                filePathCallback = null;
                Toast.makeText(MainActivity.this, "File picker unavailable", Toast.LENGTH_SHORT).show();
                return false;
            }
        }

        @Override
        public boolean onCreateWindow(WebView view, boolean isDialog, boolean isUserGesture, Message resultMsg) {
            try {
                WebView.HitTestResult hit = view.getHitTestResult();
                if (hit != null && hit.getExtra() != null) {
                    openExternalUrl(hit.getExtra());
                    return false;
                }
                WebView tmp = new WebView(MainActivity.this);
                tmp.setWebViewClient(new WebViewClient() {
                    @Override
                    public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest req) {
                        if (req.getUrl() != null) openExternalUrl(req.getUrl().toString());
                        try { v.destroy(); } catch (Throwable ignored) {}
                        return true;
                    }
                });
                WebView.WebViewTransport transport = (WebView.WebViewTransport) resultMsg.obj;
                transport.setWebView(tmp);
                resultMsg.sendToTarget();
                return true;
            } catch (Throwable ignored) {
                return false;
            }
        }
    }
}

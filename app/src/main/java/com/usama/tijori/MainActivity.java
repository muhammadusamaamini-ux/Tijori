package com.usama.tijori;

import android.Manifest;
import android.app.Activity;
import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PersistableBundle;
import android.view.View;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import androidx.webkit.WebViewAssetLoader;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

/**
 * Tijori: the passwords page runs from files inside the APK and cannot use the internet.
 * This class keeps the locked vault file, opens the fingerprint prompt, and handles backups.
 * Internet is used only by Updater to check GitHub for new versions of the app.
 */
public class MainActivity extends Activity {
    private static final String HOME = "https://appassets.androidplatform.net/assets/index.html";
    private static final int REQ_NOTIFY = 5;
    private static final int REQ_SAVE = 7;
    private static final int REQ_OPEN = 8;
    private static final long CLIP_CLEAR_MS = 30_000;

    private WebView web;
    private Fingerprint fingerprint;
    private final Handler main = new Handler(Looper.getMainLooper());

    private String pendingId;
    private String pendingText;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        // No screenshots, no screen recording, and a blank card in the recent-apps screen.
        getWindow().setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE);

        fingerprint = new Fingerprint(this);

        final WebViewAssetLoader loader = new WebViewAssetLoader.Builder()
                .addPathHandler("/assets/", new WebViewAssetLoader.AssetsPathHandler(this))
                .build();

        WebView.setWebContentsDebuggingEnabled(false);
        web = new WebView(this);
        if (Build.VERSION.SDK_INT >= 26) {
            // Keep keyboards' and autofill services' hands off the password fields.
            web.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        }
        setContentView(web);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setGeolocationEnabled(false);
        s.setTextZoom(100);

        web.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                if (!"appassets.androidplatform.net".equals(request.getUrl().getHost())) {
                    // Nothing outside the app may be loaded.
                    return new WebResourceResponse("text/plain", "utf-8", 403, "Blocked",
                            new java.util.HashMap<>(), new java.io.ByteArrayInputStream(new byte[0]));
                }
                return loader.shouldInterceptRequest(request.getUrl());
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return !"appassets.androidplatform.net".equals(request.getUrl().getHost());
            }
        });
        web.addJavascriptInterface(new Bridge(), "TijoriAndroid");
        web.loadUrl(HOME);

        // Ask once for permission to show the "update available" notification (Android 13+).
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            SharedPreferences sp = getSharedPreferences("app", MODE_PRIVATE);
            if (!sp.getBoolean("askedNotify", false)) {
                sp.edit().putBoolean("askedNotify", true).apply();
                requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIFY);
            }
        }

        Updater.schedule(this);
        if (getIntent() != null && getIntent().getBooleanExtra("update", false)) {
            Updater.check(this);
        } else {
            final Context app = getApplicationContext();
            new Thread(() -> {
                try { Updater.checkAndNotify(app); } catch (Exception ignored) { }
            }).start();
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (intent != null && intent.getBooleanExtra("update", false)) Updater.check(this);
    }

    /** Leaving the app (home button, another app, screen off) locks Tijori straight away. */
    @Override
    protected void onStop() {
        super.onStop();
        if (web != null) web.evaluateJavascript("window.tijoriStop&&tijoriStop()", null);
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        if (web == null) { super.onBackPressed(); return; }
        web.evaluateJavascript("(window.tijoriBack&&tijoriBack())?'1':'0'", v -> {
            if (!"\"1\"".equals(v)) finish();
        });
    }

    /** Sends the answer of a slow job (file picker, fingerprint) back to the page. */
    void answer(String id, String result) {
        main.post(() -> {
            if (web != null && id != null) {
                web.evaluateJavascript("window.__tj&&__tj(" + JSONObject.quote(id) + "," + JSONObject.quote(result) + ")", null);
            }
        });
    }

    // ---------------- backups (Android's own file picker, so Google Drive can be chosen) ----------------

    @Override
    @SuppressWarnings("deprecation")
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_SAVE && requestCode != REQ_OPEN) return;
        final String id = pendingId;
        final String text = pendingText;
        pendingId = null;
        pendingText = null;
        if (resultCode != RESULT_OK || data == null || data.getData() == null) {
            answer(id, requestCode == REQ_SAVE ? "cancel" : "");
            return;
        }
        final Uri uri = data.getData();
        new Thread(() -> {
            if (requestCode == REQ_SAVE) {
                try (OutputStream out = getContentResolver().openOutputStream(uri, "wt")) {
                    if (out == null) throw new Exception("no stream");
                    out.write(text.getBytes(StandardCharsets.UTF_8));
                    answer(id, "saved");
                } catch (Exception e) {
                    answer(id, "error");
                }
            } else {
                try (InputStream in = getContentResolver().openInputStream(uri)) {
                    if (in == null) throw new Exception("no stream");
                    answer(id, readLimited(in, 20 * 1024 * 1024));
                } catch (Exception e) {
                    answer(id, "");
                }
            }
        }).start();
    }

    private static String readLimited(InputStream in, int max) throws Exception {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n, total = 0;
        while ((n = in.read(buf)) > 0) {
            total += n;
            if (total > max) throw new Exception("too big");
            bo.write(buf, 0, n);
        }
        return bo.toString("UTF-8");
    }

    // ---------------- the locked vault file (app-private storage) ----------------

    private File vaultFile() { return new File(getFilesDir(), "vault.tijori"); }
    private File prevFile() { return new File(getFilesDir(), "vault.prev"); }

    private static String readFile(File f) {
        if (!f.exists()) return null;
        try (FileInputStream in = new FileInputStream(f)) {
            return readLimited(in, 50 * 1024 * 1024);
        } catch (Exception e) {
            return null;
        }
    }

    private static boolean looksValid(String s) {
        if (s == null) return false;
        try { return "tijori".equals(new JSONObject(s).optString("app")); } catch (Exception e) { return false; }
    }

    synchronized String loadVault() {
        String s = readFile(vaultFile());
        if (looksValid(s)) return s;
        String p = readFile(prevFile());
        if (looksValid(p)) return p;   // the newest save was cut off: use the one before it
        return s == null ? "" : s;
    }

    /** Writes safely: new file first, then swap, keeping the previous version as vault.prev. */
    synchronized boolean saveVault(String s) {
        File tmp = new File(getFilesDir(), "vault.tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(s.getBytes(StandardCharsets.UTF_8));
            out.getFD().sync();
        } catch (Exception e) {
            return false;
        }
        File cur = vaultFile(), prev = prevFile();
        if (cur.exists()) {
            if (prev.exists()) prev.delete();
            if (!cur.renameTo(prev)) cur.delete();
        }
        return tmp.renameTo(cur);
    }

    // ---------------- clipboard ----------------

    private final Runnable clearClip = () -> {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm == null) return;
        try {
            ClipDescription d = cm.getPrimaryClipDescription();
            // Only clear our own copy. (In the background Android may hide this, then we clear anyway.)
            if (d != null && d.getLabel() != null && !"Tijori".contentEquals(d.getLabel())) return;
            if (Build.VERSION.SDK_INT >= 28) cm.clearPrimaryClip();
            else cm.setPrimaryClip(ClipData.newPlainText("", ""));
        } catch (Exception ignored) { }
    };

    // ---------------- what the page can call (window.TijoriAndroid.*) ----------------

    private class Bridge {
        @JavascriptInterface
        public String version() { return "build " + Updater.installedBuild(MainActivity.this); }

        @JavascriptInterface
        public void checkUpdates() { runOnUiThread(() -> Updater.check(MainActivity.this)); }

        @JavascriptInterface
        public String load() { return loadVault(); }

        @JavascriptInterface
        public String save(String s) { return saveVault(s) ? "ok" : "error"; }

        @JavascriptInterface
        public void copy(String text) { copyFor(text, (int) CLIP_CLEAR_MS); }

        /** Copies, then wipes the clipboard after ms milliseconds (10 seconds to 2 minutes). */
        @JavascriptInterface
        public void copyFor(String text, int ms) {
            final long delay = Math.max(5_000, Math.min(120_000, ms));
            runOnUiThread(() -> {
                ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm == null) return;
                ClipData clip = ClipData.newPlainText("Tijori", text);
                // Tells Android 13+ not to show the copied password in its pop-up preview.
                PersistableBundle extras = new PersistableBundle();
                extras.putBoolean("android.content.extra.IS_SENSITIVE", true);
                clip.getDescription().setExtras(extras);
                cm.setPrimaryClip(clip);
                main.removeCallbacks(clearClip);
                main.postDelayed(clearClip, delay);
            });
        }

        @JavascriptInterface
        public void saveBackup(String name, String text, String id) {
            runOnUiThread(() -> {
                pendingId = id;
                pendingText = text;
                Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("application/octet-stream");
                i.putExtra(Intent.EXTRA_TITLE, name);
                try {
                    startActivityForResult(i, REQ_SAVE);
                } catch (Exception e) {
                    pendingId = null;
                    pendingText = null;
                    answer(id, "error");
                }
            });
        }

        @JavascriptInterface
        public void openBackup(String id) {
            runOnUiThread(() -> {
                pendingId = id;
                Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("*/*");
                try {
                    startActivityForResult(i, REQ_OPEN);
                } catch (Exception e) {
                    pendingId = null;
                    answer(id, "");
                }
            });
        }

        /** Sync: talks to the user's private GitHub data repository (see GitHub.java). */
        @JavascriptInterface
        public void gh(String method, String repo, String token, String path, String body, String id) {
            new Thread(() -> answer(id, GitHub.request(method, repo, token, path, body))).start();
        }

        /** Opens a GitHub page (making the data repository or the sync key) in the browser. */
        @JavascriptInterface
        public void openLink(String url) {
            if (url == null || !url.startsWith("https://github.com/")) return;
            runOnUiThread(() -> {
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
                } catch (Exception ignored) { }
            });
        }

        @JavascriptInterface
        public String bioStatus() { return fingerprint.status(); }

        @JavascriptInterface
        public boolean bioEnabled() { return fingerprint.enabled(); }

        @JavascriptInterface
        public void bioEnable(String keyB64, String id) {
            runOnUiThread(() -> fingerprint.enable(keyB64, r -> answer(id, r)));
        }

        @JavascriptInterface
        public void bioUnlock(String id) {
            runOnUiThread(() -> fingerprint.unlock(r -> answer(id, r)));
        }

        @JavascriptInterface
        public void bioDisable() { fingerprint.disable(); }
    }
}

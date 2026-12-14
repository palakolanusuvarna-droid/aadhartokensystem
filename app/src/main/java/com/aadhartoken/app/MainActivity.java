package com.aadhartoken.app;

import android.Manifest;
import android.app.Dialog;
import android.app.DownloadManager;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ContentValues;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Message;
import android.print.PrintAttributes;
import android.print.PrintDocumentAdapter;
import android.print.PrintManager;
import android.provider.MediaStore;
import android.util.Base64;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.GeolocationPermissions;
import android.webkit.MimeTypeMap;
import android.webkit.URLUtil;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.Toast;

import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.FileProvider;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;
import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Date;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends AppCompatActivity {

    private static final String PREFS = "app_prefs";
    private static final String KEY_MODE = "mode";
    private static final Set<String> TRUSTED_ORIGINS = new HashSet<>(Arrays.asList(
            "https://script.google.com",
            "https://*.googleusercontent.com"));

    private WebView webView;
    private ProgressBar progress;
    private View offlineView;
    private boolean mainFrameError = false;
    private String mode = "customer";
    private String bridgeJs = "";

    private ValueCallback<Uri[]> filePathCallback;
    private ActivityResultLauncher<Intent> fileChooserLauncher;
    private ActivityResultLauncher<String[]> locLauncher;
    private GeolocationPermissions.Callback geoCallback;
    private String geoOrigin;
    private final ExecutorService io = Executors.newSingleThreadExecutor();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        setContentView(R.layout.activity_main);
        WindowInsetsControllerCompat wic = WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView());
        wic.setAppearanceLightStatusBars(false);
        wic.setAppearanceLightNavigationBars(false);

        View root = findViewById(R.id.root);
        ViewCompat.setOnApplyWindowInsetsListener(root, (v, insets) -> {
            Insets b = insets.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.ime());
            v.setPadding(b.left, b.top, b.right, b.bottom);
            return WindowInsetsCompat.CONSUMED;
        });

        webView = findViewById(R.id.webview);
        progress = findViewById(R.id.progress);
        offlineView = findViewById(R.id.offline);
        Button retry = findViewById(R.id.retry);
        retry.setOnClickListener(v -> loadMode(mode));

        bridgeJs = readAsset("bridge.js");

        fileChooserLauncher = registerForActivityResult(
                new ActivityResultContracts.StartActivityForResult(), result -> {
                    if (filePathCallback == null) return;
                    Uri[] uris = null;
                    Intent data = result.getData();
                    if (result.getResultCode() == RESULT_OK && data != null) {
                        ClipData clip = data.getClipData();
                        if (clip != null && clip.getItemCount() > 0) {
                            uris = new Uri[clip.getItemCount()];
                            for (int i = 0; i < clip.getItemCount(); i++) uris[i] = clip.getItemAt(i).getUri();
                        } else if (data.getData() != null) {
                            uris = new Uri[]{data.getData()};
                        }
                    }
                    filePathCallback.onReceiveValue(uris);
                    filePathCallback = null;
                });

        locLauncher = registerForActivityResult(
                new ActivityResultContracts.RequestMultiplePermissions(), res -> {
                    boolean ok = Boolean.TRUE.equals(res.get(Manifest.permission.ACCESS_FINE_LOCATION))
                            || Boolean.TRUE.equals(res.get(Manifest.permission.ACCESS_COARSE_LOCATION));
                    if (geoCallback != null) geoCallback.invoke(geoOrigin, ok, false);
                    geoCallback = null;
                });

        setupWebView(webView, null);

        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (webView.canGoBack() && offlineView.getVisibility() != View.VISIBLE) {
                    webView.goBack();
                } else {
                    showMenu();
                }
            }
        });

        mode = "customer"; // కొత్త యాప్‌లో రోల్ పేజీలోనే ఎంచుకుంటారు
        if (savedInstanceState != null) {
            webView.restoreState(savedInstanceState);
        } else {
            loadMode(mode);
        }
    }

    // ---------------- పేజీ లోడ్ ----------------

    private void loadMode(String m) {
        mode = m;
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(KEY_MODE, m).apply();
        String url = BuildConfig.WEB_APP_URL;
        if ("operator".equals(m)) url += (url.contains("?") ? "&" : "?") + "mode=operator";
        mainFrameError = false;
        offlineView.setVisibility(View.GONE);
        webView.loadUrl(url);
    }

    private void showMenu() {
        String other = "operator".equals(mode) ? "👤 కస్టమర్ పేజీ" : "🧑‍💼 ఆపరేటర్ పేజీ";
        String[] items = {"🔄 రీలోడ్ (Reload)", "🚪 యాప్ నుంచి బయటకు (Exit)"};
        new AlertDialog.Builder(this)
                .setTitle(getString(R.string.app_name))
                .setItems(items, (d, which) -> {
                    if (which == 0) loadMode("customer");
                    else finish();
                })
                .setNegativeButton("రద్దు", null)
                .show();
    }

    // ---------------- WebView సెటప్ ----------------

    private void setupWebView(WebView w, Dialog popupDialog) {
        WebSettings s = w.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setGeolocationEnabled(true);
        s.setSupportMultipleWindows(true);
        s.setJavaScriptCanOpenWindowsAutomatically(true);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setBuiltInZoomControls(true);
        s.setDisplayZoomControls(false);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        s.setUserAgentString(s.getUserAgentString() + " AadharTokenApp/" + BuildConfig.VERSION_NAME);
        CookieManager.getInstance().setAcceptCookie(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(w, true);

        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            WebViewCompat.addWebMessageListener(w, "AndroidApp", TRUSTED_ORIGINS,
                    (view, message, sourceOrigin, isMainFrame, replyProxy) -> handleBridgeMessage(view, message.getData()));
        }
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT) && !bridgeJs.isEmpty()) {
            WebViewCompat.addDocumentStartJavaScript(w, bridgeJs, TRUSTED_ORIGINS);
        }

        w.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri uri = request.getUrl();
                if (!request.isForMainFrame() && popupDialog == null) return false;
                if (isAllowedInApp(uri)) return false;
                openExternal(uri);
                if (popupDialog != null) {
                    String cur = view.getUrl();
                    if (cur == null || cur.isEmpty() || "about:blank".equals(cur)) popupDialog.dismiss();
                }
                return true;
            }

            @Override
            public void onPageStarted(WebView view, String url, Bitmap favicon) {
                if (view == webView) {
                    mainFrameError = false;
                    progress.setVisibility(View.VISIBLE);
                }
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                if (view == webView) {
                    progress.setVisibility(View.GONE);
                    if (!mainFrameError) offlineView.setVisibility(View.GONE);
                }
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                if (view == webView && request.isForMainFrame()) {
                    mainFrameError = true;
                    offlineView.setVisibility(View.VISIBLE);
                }
            }
        });

        w.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onProgressChanged(WebView view, int newProgress) {
                if (view == webView) progress.setProgress(newProgress);
            }

            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback, FileChooserParams params) {
                if (filePathCallback != null) filePathCallback.onReceiveValue(null);
                filePathCallback = callback;
                try {
                    Intent i = params.createIntent();
                    if (params.getMode() == FileChooserParams.MODE_OPEN_MULTIPLE) {
                        i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                    }
                    fileChooserLauncher.launch(i);
                    return true;
                } catch (ActivityNotFoundException e) {
                    filePathCallback = null;
                    toast("ఫైల్ ఎంచుకునే యాప్ దొరకలేదు");
                    return false;
                }
            }

            @Override
            public void onGeolocationPermissionsShowPrompt(String origin, GeolocationPermissions.Callback callback) {
                if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                        || checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
                    callback.invoke(origin, true, false);
                    return;
                }
                geoOrigin = origin;
                geoCallback = callback;
                locLauncher.launch(new String[]{Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION});
            }

            @Override
            public boolean onCreateWindow(WebView view, boolean isDialog, boolean isUserGesture, Message resultMsg) {
                openPopup(resultMsg);
                return true;
            }

            @Override
            public void onCloseWindow(WebView window) {
                if (popupDialog != null) popupDialog.dismiss();
            }
        });

        w.setDownloadListener((url, userAgent, contentDisposition, mimeType, contentLength) -> {
            if (url.startsWith("blob:") || url.startsWith("data:")) return; // bridge.js చూసుకుంటుంది
            if (Build.VERSION.SDK_INT >= 29) {
                try {
                    String name = URLUtil.guessFileName(url, contentDisposition, mimeType);
                    DownloadManager.Request r = new DownloadManager.Request(Uri.parse(url));
                    String cookies = CookieManager.getInstance().getCookie(url);
                    if (cookies != null) r.addRequestHeader("Cookie", cookies);
                    r.addRequestHeader("User-Agent", userAgent);
                    r.setMimeType(mimeType);
                    r.setTitle(name);
                    r.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
                    r.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name);
                    DownloadManager dm = (DownloadManager) getSystemService(DOWNLOAD_SERVICE);
                    dm.enqueue(r);
                    toast("డౌన్‌లోడ్ అవుతోంది: " + name);
                    return;
                } catch (Exception ignored) {
                }
            }
            openExternal(Uri.parse(url));
        });
    }

    private boolean isAllowedInApp(Uri uri) {
        String scheme = uri.getScheme();
        if (!"https".equals(scheme)) return false;
        String host = uri.getHost();
        if (host == null) return false;
        return host.equals("google.com") || host.endsWith(".google.com")
                || host.endsWith(".googleusercontent.com") || host.endsWith(".gstatic.com");
    }

    // ---------------- Popup (ప్రింట్ విండోలు) ----------------

    private void openPopup(Message resultMsg) {
        Dialog dialog = new Dialog(this, android.R.style.Theme_DeviceDefault_Light_NoActionBar);
        WebView popup = new WebView(this);

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackgroundColor(Color.WHITE);

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(getColor(R.color.primary));
        int pad = (int) (8 * getResources().getDisplayMetrics().density);
        bar.setPadding(pad, pad, pad, pad);

        Button close = new Button(this);
        close.setText("✕ మూసివేయి");
        close.setOnClickListener(v -> dialog.dismiss());
        Button print = new Button(this);
        print.setText("🖨 ప్రింట్ / PDF");
        print.setOnClickListener(v -> printWebView(popup));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        bar.addView(close, lp);
        bar.addView(print, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        box.addView(bar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        box.addView(popup, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        ViewCompat.setOnApplyWindowInsetsListener(box, (v, insets) -> {
            Insets b = insets.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.ime());
            v.setPadding(b.left, b.top, b.right, b.bottom);
            return WindowInsetsCompat.CONSUMED;
        });

        dialog.setContentView(box);
        setupWebView(popup, dialog);
        dialog.setOnDismissListener(d -> {
            box.removeView(popup);
            popup.destroy();
        });
        dialog.show();

        WebView.WebViewTransport transport = (WebView.WebViewTransport) resultMsg.obj;
        transport.setWebView(popup);
        resultMsg.sendToTarget();
    }

    private void printWebView(WebView w) {
        try {
            PrintManager pm = (PrintManager) getSystemService(PRINT_SERVICE);
            String job = getString(R.string.app_name);
            PrintDocumentAdapter adapter = w.createPrintDocumentAdapter(job);
            pm.print(job, adapter, new PrintAttributes.Builder()
                    .setMediaSize(PrintAttributes.MediaSize.ISO_A4).build());
        } catch (Exception e) {
            toast("ప్రింట్ చేయలేకపోయాం");
        }
    }

    // ---------------- bridge.js నుంచి వచ్చే సందేశాలు ----------------

    private void handleBridgeMessage(WebView view, String data) {
        if (data == null) return;
        try {
            JSONObject o = new JSONObject(data);
            String type = o.optString("type");
            if ("print".equals(type)) {
                runOnUiThread(() -> printWebView(view));
            } else if ("save".equals(type)) {
                String name = o.optString("name");
                String mime = o.optString("mime", "application/octet-stream");
                String b64 = o.optString("b64");
                io.execute(() -> saveFile(name, mime, b64));
            }
        } catch (Exception ignored) {
        }
    }

    private void saveFile(String name, String mime, String b64) {
        try {
            byte[] bytes = Base64.decode(b64, Base64.DEFAULT);
            String fileName = cleanName(name, mime);
            Uri uri;
            if (Build.VERSION.SDK_INT >= 29) {
                ContentValues cv = new ContentValues();
                cv.put(MediaStore.MediaColumns.DISPLAY_NAME, fileName);
                cv.put(MediaStore.MediaColumns.MIME_TYPE, mime);
                cv.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/AadharToken");
                uri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
                if (uri == null) throw new Exception("no uri");
                try (OutputStream os = getContentResolver().openOutputStream(uri)) {
                    if (os == null) throw new Exception("no stream");
                    os.write(bytes);
                }
            } else {
                File dir = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
                if (dir != null && !dir.exists()) dir.mkdirs();
                File f = new File(dir, fileName);
                try (FileOutputStream fos = new FileOutputStream(f)) {
                    fos.write(bytes);
                }
                uri = FileProvider.getUriForFile(this, getPackageName() + ".files", f);
            }
            final Uri saved = uri;
            runOnUiThread(() -> new AlertDialog.Builder(this)
                    .setTitle("✅ ఫైల్ సేవ్ అయింది")
                    .setMessage(fileName + "\n\n(Downloads / AadharToken ఫోల్డర్)")
                    .setPositiveButton("తెరువు", (d, w) -> openFile(saved, mime))
                    .setNegativeButton("సరే", null)
                    .show());
        } catch (Exception e) {
            runOnUiThread(() -> toast("ఫైల్ సేవ్ కాలేదు"));
        }
    }

    private String cleanName(String name, String mime) {
        String n = name == null ? "" : name.replaceAll("[\\\\/:*?\"<>|]", "_").trim();
        if (n.isEmpty()) {
            String ext = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime);
            String ts = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
            n = "AadharToken_" + ts + (ext != null ? "." + ext : "");
        }
        return n;
    }

    private void openFile(Uri uri, String mime) {
        Intent v = new Intent(Intent.ACTION_VIEW);
        v.setDataAndType(uri, mime);
        v.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivity(Intent.createChooser(v, "ఫైల్ తెరవండి"));
        } catch (Exception e) {
            toast("ఈ ఫైల్ తెరిచే యాప్ లేదు");
        }
    }

    // ---------------- ఇతర సహాయ ఫంక్షన్లు ----------------

    private void openExternal(Uri uri) {
        try {
            Intent i;
            if ("intent".equals(uri.getScheme())) {
                i = Intent.parseUri(uri.toString(), Intent.URI_INTENT_SCHEME);
                i.addCategory(Intent.CATEGORY_BROWSABLE);
                i.setComponent(null);
                i.setSelector(null);
            } else {
                i = new Intent(Intent.ACTION_VIEW, uri);
            }
            startActivity(i);
        } catch (Exception e) {
            toast("ఈ లింక్ తెరిచే యాప్ లేదు");
        }
    }

    private String readAsset(String name) {
        try (BufferedReader r = new BufferedReader(new InputStreamReader(getAssets().open(name), StandardCharsets.UTF_8))) {
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = r.readLine()) != null) sb.append(line).append('\n');
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        webView.saveState(outState);
    }

    @Override
    protected void onResume() {
        super.onResume();
        webView.onResume();
    }

    @Override
    protected void onPause() {
        webView.onPause();
        CookieManager.getInstance().flush();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        io.shutdown();
        webView.destroy();
        super.onDestroy();
    }
}

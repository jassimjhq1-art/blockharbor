package com.blockharbor.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.text.InputType;
import android.view.View;
import android.view.WindowInsets;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.Toast;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends Activity {
    private static final String APP_URL = "https://appassets.androidplatform.net/assets/BlockHarbor.html";
    private static final int PICK_FILE = 1, EXPORT_JSON = 2, PICK_UPDATE = 3, INSTALL_PERMISSION = 4;
    private WebView web;
    private ValueCallback<Uri[]> fileCallback;
    private String exportJson;
    private SharedPreferences preferences;
    private UpdateService updater;
    private LocalServer localServer;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private boolean busy;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        preferences = getSharedPreferences("updates", MODE_PRIVATE);
        updater = new UpdateService(getApplicationContext());
        localServer = new LocalServer(this);
        if (state != null) exportJson = state.getString("exportJson");
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.rgb(17, 24, 21));
        web = new WebView(this);
        web.setBackgroundColor(Color.rgb(17, 24, 21));
        web.getSettings().setJavaScriptEnabled(true);
        web.getSettings().setDomStorageEnabled(true);
        web.getSettings().setAllowFileAccess(false);
        web.getSettings().setAllowContentAccess(false);
        web.getSettings().setJavaScriptCanOpenWindowsAutomatically(false);
        web.getSettings().setMixedContentMode(android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        web.getSettings().setUseWideViewPort(true);
        web.addJavascriptInterface(new AppBridge(), "AndroidApp");
        web.setWebViewClient(new WebViewClient() {
            @Override public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                String url = request.getUrl().toString();
                if (APP_URL.equals(url)) {
                    try {
                        return new WebResourceResponse("text/html", "UTF-8", getAssets().open("BlockHarbor.html"));
                    } catch (IOException ignored) {
                        return new WebResourceResponse("text/plain", "UTF-8", 500, "Missing asset",
                            Collections.emptyMap(), null);
                    }
                }
                String host = request.getUrl().getHost();
                if (!request.isForMainFrame() && "https".equals(request.getUrl().getScheme())
                        && ("piston-meta.mojang.com".equals(host) || "api.modrinth.com".equals(host)))
                    return null;
                return new WebResourceResponse("text/plain", "UTF-8", 403, "Blocked",
                    Collections.emptyMap(), null);
            }

            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri uri = request.getUrl();
                if (APP_URL.equals(uri.toString())) return false;
                if (request.isForMainFrame() && request.hasGesture() && "https".equals(uri.getScheme())) {
                    try { startActivity(new Intent(Intent.ACTION_VIEW, uri)); }
                    catch (ActivityNotFoundException ex) { toast("ما حصلت متصفح يفتح الرابط."); }
                }
                return true;
            }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback,
                                                       FileChooserParams params) {
                if (fileCallback != null) fileCallback.onReceiveValue(null);
                fileCallback = callback;
                Intent pick = openDocument("*/*");
                try { startActivityForResult(pick, PICK_FILE); }
                catch (ActivityNotFoundException ex) {
                    fileCallback = null;
                    callback.onReceiveValue(null);
                }
                return true;
            }
        });
        root.addView(web, new FrameLayout.LayoutParams(-1, -1));
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets bars = insets.getInsets(
                    WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            } else {
                view.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                    insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            }
            return insets;
        });
        setContentView(root);
        web.loadUrl(APP_URL);
        if (state == null && !feed().isEmpty()) check(true);
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putString("exportJson", exportJson);
    }

    @Override public void onBackPressed() {
        web.evaluateJavascript("screen==='home'", value -> {
            if ("true".equals(value)) super.onBackPressed();
            else web.evaluateJavascript("show('home')", null);
        });
    }

    @Override protected void onDestroy() {
        worker.shutdownNow();
        if (fileCallback != null) fileCallback.onReceiveValue(null);
        web.destroy();
        super.onDestroy();
    }

    private final class AppBridge {
        @JavascriptInterface public String hostStatus(String id) { return localServer.status(id); }
        @JavascriptInterface public void localServer(String action, String id, String config) {
            if (action != null && id != null && config != null)
                runOnUiThread(() -> localServer.action(action, id, config));
        }
        @JavascriptInterface public void openUpdates() { runOnUiThread(MainActivity.this::updates); }
        @JavascriptInterface public void exportSettings(String json) {
            if (json != null && json.length() <= 1024 * 1024)
                runOnUiThread(() -> export(json));
        }
    }

    private void export(String json) {
        Intent create = new Intent(Intent.ACTION_CREATE_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE).setType("application/json")
            .putExtra(Intent.EXTRA_TITLE, "block-harbor-server.json");
        try {
            exportJson = json;
            startActivityForResult(create, EXPORT_JSON);
        } catch (ActivityNotFoundException ex) {
            exportJson = null;
            toast("تعذّر فتح مدير الملفات.");
        }
    }

    private Intent openDocument(String type) {
        return new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(type);
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        Uri uri = result == RESULT_OK && data != null ? data.getData() : null;
        if (request == PICK_FILE && fileCallback != null) {
            localServer.rememberFile(uri);
            fileCallback.onReceiveValue(uri == null ? null : new Uri[]{uri});
            fileCallback = null;
        } else if (request == EXPORT_JSON) {
            String json = exportJson;
            exportJson = null;
            if (uri != null && json != null) execute("جاري الحفظ…", () -> {
                try (OutputStream output = getContentResolver().openOutputStream(uri)) {
                    if (output == null) throw new IOException("Cannot write file");
                    output.write(json.getBytes(StandardCharsets.UTF_8));
                }
                return true;
            }, ignored -> toast("تم تصدير الإعداد."), "تعذّر حفظ ملف الإعداد.");
        } else if (request == PICK_UPDATE && uri != null) {
            execute("جاري فحص ملف التحديث…", () -> {
                try (InputStream input = getContentResolver().openInputStream(uri)) {
                    if (input == null) throw new IOException("Cannot read file");
                    return updater.stage(input, null);
                }
            }, ignored -> installUpdate(), "تأكد أن ملف APK إصدار أحدث من Block Harbor وبنفس التوقيع.");
        } else if (request == INSTALL_PERMISSION) {
            if (getPackageManager().canRequestPackageInstalls()) installUpdate();
            else toast("تقدر ترجع للتحديثات وتختار تثبيت التحديث بعد السماح.");
        }
    }

    private String feed() { return preferences.getString("feed", ""); }

    private PackageInfo installed() {
        try { return getPackageManager().getPackageInfo(getPackageName(), 0); }
        catch (android.content.pm.PackageManager.NameNotFoundException ex) { throw new IllegalStateException(ex); }
    }

    private void updates() {
        boolean staged = new File(getCacheDir(), UpdateFileProvider.NAME).isFile();
        String[] options = staged
            ? new String[]{"البحث عن تحديث", "رابط التحديثات", "اختيار ملف APK", "تثبيت التحديث المحمّل"}
            : new String[]{"البحث عن تحديث", "رابط التحديثات", "اختيار ملف APK"};
        new AlertDialog.Builder(this).setTitle("التحديثات · " + installed().versionName)
            .setItems(options, (dialog, index) -> {
                switch (index) {
                    case 0: check(false); break;
                    case 1: configureFeed(); break;
                    case 2:
                        try { startActivityForResult(openDocument("*/*"), PICK_UPDATE); }
                        catch (ActivityNotFoundException ex) { toast("تعذّر فتح مدير الملفات."); }
                        break;
                    case 3: installUpdate(); break;
                }
            }).setNegativeButton("إغلاق", null).show();
    }

    private void configureFeed() {
        EditText entry = new EditText(this);
        entry.setSingleLine(true);
        entry.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        entry.setTextDirection(View.TEXT_DIRECTION_LTR);
        entry.setHint("https://…/update.json");
        entry.setText(feed());
        FrameLayout content = new FrameLayout(this);
        int margin = (int)(20 * getResources().getDisplayMetrics().density);
        content.setPadding(margin, 0, margin, 0);
        content.addView(entry);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("رابط التحديثات")
            .setMessage("أضف رابط ملف التحديث من الاستضافة. مسح الرابط يوقف البحث التلقائي.")
            .setView(content).setPositiveButton("حفظ", null).setNegativeButton("إلغاء", null).create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String url = entry.getText().toString().trim();
            try {
                if (!url.isEmpty()) UpdateService.https(url);
                preferences.edit().putString("feed", url).apply();
                dialog.dismiss();
                if (!url.isEmpty()) check(false);
            } catch (IOException ex) { entry.setError("اكتب رابط HTTPS صالح."); }
        }));
        dialog.show();
    }

    private void check(boolean automatic) {
        String source = feed();
        if (source.isEmpty()) {
            if (!automatic) configureFeed();
            return;
        }
        execute(automatic ? null : "جاري البحث عن تحديث…", () -> updater.check(source), release -> {
            if (release.code <= installed().getLongVersionCode()) {
                if (!automatic) toast("أنت على أحدث إصدار متاح.");
                return;
            }
            new AlertDialog.Builder(this).setTitle("تحديث متاح · " + release.name)
                .setMessage(release.notes.isEmpty() ? "تقدر تنزّل التحديث من داخل التطبيق." : release.notes)
                .setPositiveButton("تنزيل", (dialog, which) ->
                    execute("جاري تنزيل وفحص التحديث…", () -> updater.download(release),
                        ignored -> installUpdate(), "تعذّر التنزيل أو التحقق من ملف التحديث."))
                .setNegativeButton("لاحقًا", null).show();
        }, automatic ? null : "تعذّر قراءة ملف التحديث. تأكد من الرابط والاتصال.");
    }

    private void installUpdate() {
        File apk = new File(getCacheDir(), UpdateFileProvider.NAME);
        try {
            updater.verify(apk);
            if (!getPackageManager().canRequestPackageInstalls()) {
                new AlertDialog.Builder(this).setTitle("السماح بالتثبيت")
                    .setMessage("أندرويد يطلب منك السماح لـ Block Harbor بتثبيت التحديث. بعدها أكّد التثبيت.")
                    .setPositiveButton("فتح الإعدادات", (dialog, which) -> {
                        try {
                            startActivityForResult(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                Uri.parse("package:" + getPackageName())), INSTALL_PERMISSION);
                        } catch (ActivityNotFoundException ex) { toast("تعذّر فتح إعدادات التثبيت."); }
                    }).setNegativeButton("إلغاء", null).show();
                return;
            }
            Intent intent = new Intent(Intent.ACTION_VIEW)
                .setDataAndType(UpdateFileProvider.URI, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            intent.setClipData(ClipData.newRawUri(UpdateFileProvider.NAME, UpdateFileProvider.URI));
            startActivity(intent);
        } catch (Exception ex) {
            toast("ما حصلت تحديث صالح للتثبيت.");
        }
    }

    private interface Result<T> { void accept(T value); }

    private <T> void execute(String message, Callable<T> task, Result<T> success, String failure) {
        if (busy) { if (message != null) toast("في عملية جارية. جرّب بعد ما تخلص."); return; }
        busy = true;
        AlertDialog progress = message == null ? null : new AlertDialog.Builder(this)
            .setMessage(message).setCancelable(false).show();
        worker.submit(() -> {
            try {
                T result = task.call();
                runOnUiThread(() -> finishTask(progress, () -> success.accept(result)));
            } catch (Exception ex) {
                runOnUiThread(() -> finishTask(progress, () -> { if (failure != null) toast(failure); }));
            }
        });
    }

    private void finishTask(AlertDialog progress, Runnable next) {
        busy = false;
        if (isDestroyed() || isFinishing()) return;
        if (progress != null) progress.dismiss();
        next.run();
    }

    private void toast(String text) { Toast.makeText(this, text, Toast.LENGTH_LONG).show(); }
}

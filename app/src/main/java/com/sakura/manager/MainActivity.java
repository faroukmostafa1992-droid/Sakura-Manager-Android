package com.sakura.manager;

import android.app.Activity;
import android.print.PrintManager;
import android.print.PrintDocumentAdapter;
import android.print.PrintAttributes;
import android.os.Build;
import android.content.pm.PackageManager;
import android.content.ContentValues;
import android.content.Intent;
import android.content.ClipData;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;
import java.io.OutputStream;
import android.util.Base64;
import java.nio.charset.StandardCharsets;

public class MainActivity extends Activity {
    private WebView webView;
    private ValueCallback<Uri[]> fileCallback;
    private static final int FILE_PICKER = 4102;
    private static final int NOTIFICATION_PERMISSION_REQUEST = 4103;
    private static final int BLUETOOTH_PERMISSION_REQUEST = 4104;
    private NativeBlePrinter nativePrinter;
    private WebView receiptPrintWebView;

    @Override public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, NOTIFICATION_PERMISSION_REQUEST);
        webView = new WebView(this);
        setContentView(webView);
        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setAllowFileAccess(true);
        settings.setAllowContentAccess(true);
        settings.setDatabaseEnabled(true);
        settings.setLoadWithOverviewMode(true);
        settings.setUseWideViewPort(true);
        settings.setSupportZoom(false);
        nativePrinter = new NativeBlePrinter(this, new NativeBlePrinter.Listener() {
            private void js(String script) { runOnUiThread(() -> webView.evaluateJavascript(script, null)); }
            @Override public void onStatus(String message) { js("window.onSakuraNativePrinterStatus && window.onSakuraNativePrinterStatus(" + org.json.JSONObject.quote(message) + ")"); }
            @Override public void onConnected(String name) { js("window.onSakuraNativePrinterConnected && window.onSakuraNativePrinterConnected(" + org.json.JSONObject.quote(name) + ")"); }
            @Override public void onError(String message) { js("window.onSakuraNativePrinterError && window.onSakuraNativePrinterError(" + org.json.JSONObject.quote(message) + ")"); }
            @Override public void onPrinted() { js("window.onSakuraNativePrinterPrinted && window.onSakuraNativePrinterPrinted()"); }
        });
        webView.addJavascriptInterface(new SakuraBridge(), "SakuraAndroid");
        webView.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView view, String url) {
                return handleExternalUrl(url);
            }

            @Override public boolean shouldOverrideUrlLoading(WebView view, android.webkit.WebResourceRequest request) {
                return handleExternalUrl(request.getUrl().toString());
            }
        });
        webView.setWebChromeClient(new WebChromeClient() {
            @Override public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback, FileChooserParams params) {
                if (fileCallback != null) fileCallback.onReceiveValue(null);
                fileCallback = callback;
                Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                intent.addCategory(Intent.CATEGORY_OPENABLE);
                intent.setType("*/*");
                intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"application/json", "text/json", "application/octet-stream"});
                startActivityForResult(intent, FILE_PICKER);
                return true;
            }
        });
        webView.loadUrl("file:///android_asset/index.html");
    }

    private boolean handleExternalUrl(String url) {
        if (url == null) return false;
        Uri uri = Uri.parse(url);
        String scheme = uri.getScheme();
        if (scheme == null) return false;

        if ("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme)
                || "file".equalsIgnoreCase(scheme) || "about".equalsIgnoreCase(scheme)) {
            return false;
        }

        try {
            Intent intent = new Intent(Intent.ACTION_VIEW, uri);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(intent);
            return true;
        } catch (Exception ignored) {
            if ("whatsapp".equalsIgnoreCase(scheme) && "send".equalsIgnoreCase(uri.getHost())) {
                String phone = uri.getQueryParameter("phone");
                String message = uri.getQueryParameter("text");
                if (phone != null && !phone.trim().isEmpty()) {
                    Uri fallback = Uri.parse("https://wa.me/" + phone.replaceAll("[^0-9]", "")
                            + "?text=" + Uri.encode(message == null ? "" : message));
                    try {
                        startActivity(new Intent(Intent.ACTION_VIEW, fallback));
                        return true;
                    } catch (Exception ignoredAgain) {
                        Toast.makeText(this, "تعذر فتح واتساب. تأكد من تثبيت WhatsApp أو WhatsApp Business.", Toast.LENGTH_LONG).show();
                        return true;
                    }
                }
            }
            Toast.makeText(this, "لا يوجد تطبيق لفتح هذا الرابط.", Toast.LENGTH_LONG).show();
            return true;
        }
    }

    private class SakuraBridge {
        @JavascriptInterface public void connectNativePrinter() {
            runOnUiThread(() -> {
                String[] permissions = Build.VERSION.SDK_INT >= 31
                        ? new String[]{android.Manifest.permission.BLUETOOTH_SCAN, android.Manifest.permission.BLUETOOTH_CONNECT}
                        : new String[]{android.Manifest.permission.ACCESS_FINE_LOCATION};
                boolean granted = true;
                for (String permission : permissions) {
                    if (checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) granted = false;
                }
                if (!granted) requestPermissions(permissions, BLUETOOTH_PERMISSION_REQUEST);
                else nativePrinter.connect();
            });
        }

        // Backward-compatible bridge names verified in Sakura Manager 1.0.24.
        @JavascriptInterface public void connectPrinter() {
            connectNativePrinter();
        }

        @JavascriptInterface public void printPrinterData(String base64) {
            printNativePrinter(base64);
        }

        @JavascriptInterface public void printNativePrinter(String base64) {
            runOnUiThread(() -> nativePrinter.printBase64(base64));
        }

        @JavascriptInterface public void printReceiptHtml(String html) {
            runOnUiThread(() -> {
                try {
                    if (html == null || html.trim().isEmpty()) throw new Exception("الفاتورة فارغة");
                    if (receiptPrintWebView != null) {
                        try { receiptPrintWebView.destroy(); } catch (Exception ignored) {}
                        receiptPrintWebView = null;
                    }
                    receiptPrintWebView = new WebView(MainActivity.this);
                    WebSettings printSettings = receiptPrintWebView.getSettings();
                    printSettings.setJavaScriptEnabled(true);
                    receiptPrintWebView.setWebViewClient(new WebViewClient() {
                        @Override public void onPageFinished(WebView view, String url) {
                            super.onPageFinished(view, url);
                            view.postDelayed(() -> {
                                try {
                                    PrintManager printManager = (PrintManager) getSystemService(PRINT_SERVICE);
                                    if (printManager == null) throw new Exception("خدمة الطباعة غير متاحة على الهاتف");
                                    PrintDocumentAdapter adapter = view.createPrintDocumentAdapter("Sakura Receipt");
                                    printManager.print("Sakura Receipt", adapter, new PrintAttributes.Builder().build());
                                } catch (Exception e) {
                                    Toast.makeText(MainActivity.this, "تعذر فتح نافذة الطباعة: " + e.getMessage(), Toast.LENGTH_LONG).show();
                                }
                            }, 350);
                        }
                    });
                    receiptPrintWebView.loadDataWithBaseURL("file:///android_asset/", html, "text/html", "UTF-8", null);
                } catch (Exception e) {
                    Toast.makeText(MainActivity.this, "تعذر تجهيز الفاتورة للطباعة: " + e.getMessage(), Toast.LENGTH_LONG).show();
                }
            });
        }

        @JavascriptInterface public void syncOrderReminders(String ordersJson) {
            OrderReminderScheduler.sync(MainActivity.this, ordersJson == null ? "[]" : ordersJson);
        }

        @JavascriptInterface public void shareInvoiceJpg(String base64, String caption, String fileName) {
            runOnUiThread(() -> {
                try {
                    String data = base64 == null ? "" : base64;
                    int comma = data.indexOf(',');
                    if (comma >= 0) data = data.substring(comma + 1);
                    byte[] bytes = Base64.decode(data, Base64.DEFAULT);
                    ContentValues values = new ContentValues();
                    String safeName = (fileName == null ? "Sakura-Invoice.jpg" : fileName).replaceAll("[^a-zA-Z0-9._-]", "_");
                    if (!safeName.toLowerCase().endsWith(".jpg")) safeName += ".jpg";
                    values.put(MediaStore.Images.Media.DISPLAY_NAME, safeName);
                    values.put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg");
                    values.put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Sakura Manager");
                    Uri imageUri = getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
                    if (imageUri == null) throw new Exception("تعذر حفظ صورة الفاتورة");
                    try (OutputStream out = getContentResolver().openOutputStream(imageUri)) {
                        if (out == null) throw new Exception("تعذر كتابة صورة الفاتورة");
                        out.write(bytes);
                    }
                    Intent send = new Intent(Intent.ACTION_SEND);
                    send.setType("image/jpeg");
                    send.putExtra(Intent.EXTRA_STREAM, imageUri);
                    send.putExtra(Intent.EXTRA_TEXT, caption == null ? "Sakura Cosmetics invoice" : caption);
                    // Open the fixed Sakura WhatsApp destination; the user confirms Send manually.
                    send.putExtra("jid", "201113051389@s.whatsapp.net");
                    send.putExtra(Intent.EXTRA_PHONE_NUMBER, "201113051389");
                    send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
                    send.setClipData(ClipData.newUri(getContentResolver(), "Sakura invoice", imageUri));
                    boolean whatsappAvailable = false;
                    if (getPackageManager().getLaunchIntentForPackage("com.whatsapp") != null) {
                        send.setPackage("com.whatsapp");
                        whatsappAvailable = true;
                    } else if (getPackageManager().getLaunchIntentForPackage("com.whatsapp.w4b") != null) {
                        send.setPackage("com.whatsapp.w4b");
                        whatsappAvailable = true;
                    }
                    if (whatsappAvailable) {
                        try {
                            startActivity(send);
                        } catch (Exception directError) {
                            send.setPackage(null);
                            startActivity(Intent.createChooser(send, "اختار WhatsApp لإرسال صورة الفاتورة"));
                        }
                    } else {
                        startActivity(Intent.createChooser(send, "اختار WhatsApp لإرسال صورة الفاتورة"));
                    }
                } catch (Exception e) {
                    Toast.makeText(MainActivity.this, "تعذر تجهيز صورة الفاتورة: " + e.getMessage(), Toast.LENGTH_LONG).show();
                }
            });
        }

        @JavascriptInterface public void openWhatsAppText(String url) {
            runOnUiThread(() -> {
                try {
                    if (url == null || !url.startsWith("https://wa.me/")) throw new Exception("رابط واتساب غير صالح");
                    startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
                } catch (Exception e) {
                    Toast.makeText(MainActivity.this, "تعذر فتح WhatsApp: " + e.getMessage(), Toast.LENGTH_LONG).show();
                }
            });
        }

        @JavascriptInterface public void openWhatsApp(String phone, String message) {
            runOnUiThread(() -> {
                try {
                    String digits = phone == null ? "" : phone.replaceAll("[^0-9]", "");
                    if (digits.startsWith("0")) digits = "20" + digits.substring(1);
                    if (digits.isEmpty()) throw new Exception("رقم واتساب غير صحيح");
                    Uri uri = Uri.parse("https://api.whatsapp.com/send?phone=" + digits + "&text=" + Uri.encode(message == null ? "" : message));
                    Intent intent = new Intent(Intent.ACTION_VIEW, uri);
                    startActivity(intent);
                } catch (Exception e) {
                    Toast.makeText(MainActivity.this, "تعذر فتح واتساب: " + e.getMessage(), Toast.LENGTH_LONG).show();
                }
            });
        }

        @JavascriptInterface public void saveBase64File(String fileName, String base64, String mimeType) {
            runOnUiThread(() -> {
                try {
                    String safeName = (fileName == null ? "sakura-report.xlsx" : fileName).replaceAll("[^a-zA-Z0-9._-]", "_");
                    if (!safeName.toLowerCase().endsWith(".xlsx")) safeName += ".xlsx";
                    ContentValues values = new ContentValues();
                    values.put(MediaStore.Downloads.DISPLAY_NAME, safeName);
                    values.put(MediaStore.Downloads.MIME_TYPE, mimeType == null ? "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet" : mimeType);
                    values.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Sakura Manager");
                    Uri uri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
                    if (uri == null) throw new Exception("تعذر إنشاء الملف");
                    byte[] bytes = Base64.decode(base64, Base64.DEFAULT);
                    try (OutputStream out = getContentResolver().openOutputStream(uri)) {
                        if (out == null) throw new Exception("تعذر فتح الملف");
                        out.write(bytes);
                    }
                    Toast.makeText(MainActivity.this, "تم حفظ ملف Excel في Downloads/Sakura Manager", Toast.LENGTH_LONG).show();
                } catch (Exception e) {
                    Toast.makeText(MainActivity.this, "فشل حفظ Excel: " + e.getMessage(), Toast.LENGTH_LONG).show();
                }
            });
        }

        @JavascriptInterface public void saveJson(String fileName, String json) {
            runOnUiThread(() -> {
                try {
                    String safeName = (fileName == null ? "sakura-data.json" : fileName).replaceAll("[^a-zA-Z0-9._-]", "_");
                    if (!safeName.toLowerCase().endsWith(".json")) safeName += ".json";
                    ContentValues values = new ContentValues();
                    values.put(MediaStore.Downloads.DISPLAY_NAME, safeName);
                    values.put(MediaStore.Downloads.MIME_TYPE, "application/json");
                    values.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Sakura Manager");
                    Uri uri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
                    if (uri == null) throw new Exception("تعذر إنشاء الملف");
                    try (OutputStream out = getContentResolver().openOutputStream(uri)) {
                        if (out == null) throw new Exception("تعذر فتح الملف");
                        out.write(json.getBytes(StandardCharsets.UTF_8));
                    }
                    Toast.makeText(MainActivity.this, "تم حفظ ملف JSON في Downloads/Sakura Manager", Toast.LENGTH_LONG).show();
                } catch (Exception e) {
                    Toast.makeText(MainActivity.this, "فشل حفظ JSON: " + e.getMessage(), Toast.LENGTH_LONG).show();
                }
            });
        }
    }

    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == BLUETOOTH_PERMISSION_REQUEST) {
            boolean granted = grantResults.length > 0;
            for (int result : grantResults) granted &= result == PackageManager.PERMISSION_GRANTED;
            if (granted) nativePrinter.connect();
            else Toast.makeText(this, "يلزم السماح بصلاحيات Bluetooth لاستخدام الطابعة", Toast.LENGTH_LONG).show();
        }
    }

    @Override protected void onDestroy() {
        if (nativePrinter != null) nativePrinter.close();
        if (receiptPrintWebView != null) { receiptPrintWebView.stopLoading(); receiptPrintWebView.destroy(); receiptPrintWebView = null; }
        super.onDestroy();
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == FILE_PICKER && fileCallback != null) {
            Uri[] results = null;
            if (resultCode == RESULT_OK && data != null && data.getData() != null) results = new Uri[]{data.getData()};
            fileCallback.onReceiveValue(results);
            fileCallback = null;
        }
    }

    @Override public void onBackPressed() {
        if (webView != null && webView.canGoBack()) webView.goBack();
        else super.onBackPressed();
    }
}

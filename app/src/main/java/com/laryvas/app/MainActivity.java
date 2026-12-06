package com.laryvas.app;

import android.app.Activity;
import android.os.Bundle;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebChromeClient;
import android.webkit.ValueCallback;
import android.webkit.JavascriptInterface;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.provider.MediaStore;
import android.content.ContentValues;
import android.os.Build;
import android.os.Environment;
import android.widget.Toast;
import android.util.Base64;
import android.Manifest;
import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;

public class MainActivity extends Activity {
    private WebView webView;
    private ValueCallback<Uri[]> fileCallback;
    private static final int FILE_CHOOSER_REQUEST = 1001;
    private static final int STORAGE_PERMISSION_REQUEST = 1002;

    private String pendingFileName = null;
    private String pendingMimeType = null;
    private byte[] pendingBytes = null;
    private boolean awaitingPermissionResult = false;

    private ByteArrayOutputStream streamingBuffer = null;
    private String streamingFileName = null;
    private String streamingMimeType = null;

    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        webView = new WebView(this);
        setContentView(webView);
        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setAllowFileAccess(true);
        settings.setAllowContentAccess(true);
        webView.addJavascriptInterface(new AppBridge(), "Android");

        webView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri uri = request.getUrl();
                return handleExternalUri(uri);
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                if (url == null) return false;
                return handleExternalUri(Uri.parse(url));
            }
        });

        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback, FileChooserParams params) {
                if (fileCallback != null) fileCallback.onReceiveValue(null);
                fileCallback = callback;
                Intent intent = params.createIntent();
                try {
                    startActivityForResult(intent, FILE_CHOOSER_REQUEST);
                } catch (Throwable t) {
                    fileCallback = null;
                    return false;
                }
                return true;
            }
        });
        webView.loadUrl("file:///android_asset/index.html");
    }

    private boolean handleExternalUri(Uri uri) {
        if (uri == null) return false;
        String url = uri.toString();
        if (url.startsWith("file://")) {
            return false;
        }
        try {
            if (url.startsWith("intent://")) {
                Intent intent = Intent.parseUri(url, Intent.URI_INTENT_SCHEME);
                if (intent != null) {
                    PackageManager pm = getPackageManager();
                    ResolveInfo info = pm.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY);
                    if (info != null) {
                        startActivity(intent);
                        return true;
                    }
                    String fallbackUrl = intent.getStringExtra("browser_fallback_url");
                    if (fallbackUrl != null && !fallbackUrl.isEmpty()) {
                        Intent fallbackIntent = new Intent(Intent.ACTION_VIEW, Uri.parse(fallbackUrl));
                        startActivity(fallbackIntent);
                        return true;
                    }
                }
                Toast.makeText(this, "Navegador selecionado não está instalado.", Toast.LENGTH_SHORT).show();
                return true;
            }
            if (url.startsWith("http://") || url.startsWith("https://")) {
                Intent viewIntent = new Intent(Intent.ACTION_VIEW, uri);
                startActivity(viewIntent);
                return true;
            }
        } catch (Throwable t) {
            Toast.makeText(this, "Não foi possível abrir o link externo.", Toast.LENGTH_SHORT).show();
            return true;
        }
        return false;
    }

    private void notifyJs(final String jsExpression) {
        runOnUiThread(() -> {
            if (webView != null) {
                webView.evaluateJavascript(jsExpression, null);
            }
        });
    }

    private String escapeJsString(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("'", "\\'")
                .replace("\n", "\\n")
                .replace("\r", "");
    }

    private boolean hasLegacyStoragePermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            return true;
        }
        return checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
    }

    private void writeBytesNow(String safeName, String safeMime, byte[] data) throws Exception {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ContentValues values = new ContentValues();
            values.put(MediaStore.Downloads.DISPLAY_NAME, safeName);
            values.put(MediaStore.Downloads.MIME_TYPE, safeMime);
            values.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
            Uri uri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
            if (uri == null) throw new Exception("Não foi possível criar o arquivo em Downloads.");
            try (OutputStream out = getContentResolver().openOutputStream(uri)) {
                if (out == null) throw new Exception("Não foi possível abrir o fluxo de escrita.");
                out.write(data);
                out.flush();
            }
        } else {
            File downloadsDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
            if (!downloadsDir.exists() && !downloadsDir.mkdirs()) {
                throw new Exception("Não foi possível acessar a pasta Downloads.");
            }
            File outFile = new File(downloadsDir, safeName);
            try (FileOutputStream fos = new FileOutputStream(outFile)) {
                fos.write(data);
                fos.flush();
            }
        }
    }

    private void finalizeSavedBackup(String fileName, int byteLen) {
        runOnUiThread(() -> Toast.makeText(
            MainActivity.this,
            "Backup salvo em Downloads: " + fileName,
            Toast.LENGTH_LONG
        ).show());
        notifyJs("window.__onNativeBackupSaved && window.__onNativeBackupSaved({ ok: true, fileName: '" + escapeJsString(fileName) + "', bytes: " + byteLen + " });");
    }

    private void notifyBackupError(String errMsg) {
        final String safeMsg = (errMsg == null || errMsg.trim().isEmpty()) ? "Falha ao salvar backup" : errMsg;
        runOnUiThread(() -> Toast.makeText(
            MainActivity.this,
            "Falha ao salvar backup: " + safeMsg,
            Toast.LENGTH_LONG
        ).show());
        notifyJs("window.__onNativeBackupSaved && window.__onNativeBackupSaved({ ok: false, error: '" + escapeJsString(safeMsg) + "' });");
    }

    private boolean tryQueueOrSaveBytesToDownloads(String fileName, String mimeType, byte[] data) throws Exception {
        String safeName = (fileName == null || fileName.trim().isEmpty()) ? "LARYVAS-backup.zip" : fileName.trim();
        String safeMime = (mimeType == null || mimeType.trim().isEmpty()) ? "application/zip" : mimeType.trim();

        if (!hasLegacyStoragePermission()) {
            boolean shouldRequest = false;
            synchronized (this) {
                pendingFileName = safeName;
                pendingMimeType = safeMime;
                pendingBytes = data;
                if (!awaitingPermissionResult) {
                    awaitingPermissionResult = true;
                    shouldRequest = true;
                }
            }
            if (shouldRequest) {
                runOnUiThread(() -> requestPermissions(
                    new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE},
                    STORAGE_PERMISSION_REQUEST
                ));
            }
            return false;
        }

        writeBytesNow(safeName, safeMime, data);
        return true;
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == STORAGE_PERMISSION_REQUEST) {
            String fName;
            String mType;
            byte[] bData;
            synchronized (this) {
                fName = pendingFileName;
                mType = pendingMimeType;
                bData = pendingBytes;
                pendingFileName = null;
                pendingMimeType = null;
                pendingBytes = null;
                awaitingPermissionResult = false;
            }
            if (grantResults != null && grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                if (fName != null && bData != null) {
                    new Thread(() -> {
                        try {
                            writeBytesNow(fName, mType != null ? mType : "application/zip", bData);
                            finalizeSavedBackup(fName, bData.length);
                        } catch (Throwable t) {
                            notifyBackupError(t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName());
                        }
                    }).start();
                }
            } else {
                notifyBackupError("Permissão de armazenamento negada.");
            }
        }
    }

    private class AppBridge {
        @JavascriptInterface
        public void saveBackup(String json) {
            saveBackupFile("LARYVAS-backup.json", "application/json",
                Base64.encodeToString(json.getBytes(java.nio.charset.StandardCharsets.UTF_8), Base64.NO_WRAP));
        }

        @JavascriptInterface
        public void beginBackupFile(String fileName, String mimeType) {
            synchronized (MainActivity.this) {
                streamingFileName = (fileName == null || fileName.trim().isEmpty()) ? "LARYVAS-backup.zip" : fileName.trim();
                streamingMimeType = (mimeType == null || mimeType.trim().isEmpty()) ? "application/zip" : mimeType.trim();
                streamingBuffer = new ByteArrayOutputStream(65536);
            }
        }

        @JavascriptInterface
        public void appendBackupChunk(String base64Chunk) {
            try {
                if (base64Chunk == null || base64Chunk.isEmpty()) return;
                byte[] decoded = Base64.decode(base64Chunk, Base64.DEFAULT);
                synchronized (MainActivity.this) {
                    if (streamingBuffer == null) {
                        streamingBuffer = new ByteArrayOutputStream(65536);
                    }
                    streamingBuffer.write(decoded);
                }
            } catch (Throwable t) {
                synchronized (MainActivity.this) {
                    streamingBuffer = null;
                }
                notifyBackupError("Erro ao receber parte do backup: " + (t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName()));
            }
        }

        @JavascriptInterface
        public void finishBackupFile() {
            new Thread(() -> {
                byte[] fullBytes;
                String fName;
                String mType;
                synchronized (MainActivity.this) {
                    fullBytes = (streamingBuffer != null) ? streamingBuffer.toByteArray() : new byte[0];
                    fName = (streamingFileName != null) ? streamingFileName : "LARYVAS-backup.zip";
                    mType = (streamingMimeType != null) ? streamingMimeType : "application/zip";
                    streamingBuffer = null;
                    streamingFileName = null;
                    streamingMimeType = null;
                }
                try {
                    boolean savedImmediately = tryQueueOrSaveBytesToDownloads(fName, mType, fullBytes);
                    if (savedImmediately) {
                        finalizeSavedBackup(fName, fullBytes.length);
                    }
                } catch (Throwable t) {
                    notifyBackupError(t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName());
                }
            }).start();
        }

        @JavascriptInterface
        public void saveBackupFile(String fileName, String mimeType, String base64Data) {
            new Thread(() -> {
                try {
                    byte[] bytes = Base64.decode(base64Data, Base64.DEFAULT);
                    boolean savedImmediately = tryQueueOrSaveBytesToDownloads(fileName, mimeType, bytes);
                    if (savedImmediately) {
                        finalizeSavedBackup(fileName, bytes.length);
                    }
                } catch (Throwable t) {
                    notifyBackupError(t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName());
                }
            }).start();
        }

        @JavascriptInterface
        public void extractZipEntriesToJs(String zipBase64) {
            new Thread(() -> {
                try {
                    byte[] zipBytes = Base64.decode(zipBase64, Base64.DEFAULT);
                    org.json.JSONArray entriesArr = new org.json.JSONArray();
                    try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(zipBytes))) {
                        ZipEntry entry;
                        byte[] buf = new byte[8192];
                        while ((entry = zis.getNextEntry()) != null) {
                            if (entry.isDirectory()) continue;
                            ByteArrayOutputStream baos = new ByteArrayOutputStream();
                            int len;
                            while ((len = zis.read(buf)) > 0) {
                                baos.write(buf, 0, len);
                            }
                            org.json.JSONObject obj = new org.json.JSONObject();
                            obj.put("name", entry.getName());
                            obj.put("base64", Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP));
                            entriesArr.put(obj);
                            zis.closeEntry();
                        }
                    }
                    String payload = entriesArr.toString();
                    notifyJs("window.__onNativeZipExtracted && window.__onNativeZipExtracted({ ok: true, entries: " + payload + " });");
                } catch (Throwable t) {
                    final String errMsg = t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName();
                    notifyJs("window.__onNativeZipExtracted && window.__onNativeZipExtracted({ ok: false, error: '" + escapeJsString(errMsg) + "' });");
                }
            }).start();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == FILE_CHOOSER_REQUEST && fileCallback != null) {
            Uri[] results = WebChromeClient.FileChooserParams.parseResult(resultCode, data);
            fileCallback.onReceiveValue(results);
            fileCallback = null;
        }
    }

    @Override
    public void onBackPressed() {
        if (webView != null && webView.canGoBack()) webView.goBack();
        else super.onBackPressed();
    }
}

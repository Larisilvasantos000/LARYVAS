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
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;

public class MainActivity extends Activity {
    private WebView webView;
    private ValueCallback<Uri[]> fileCallback;
    private static final int FILE_CHOOSER_REQUEST = 1001;
    private static final int STORAGE_PERMISSION_REQUEST = 1002;

    private String pendingFileName = null;
    private String pendingMimeType = null;
    private File pendingTempFile = null;
    private boolean awaitingPermissionResult = false;

    private FileOutputStream stagingOut = null;
    private ZipOutputStream streamingZipOut = null;
    private File stagingFile = null;
    private String stagingFileName = null;
    private String stagingMimeType = null;
    private long stagingByteCount = 0L;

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

    private void copyFileToDownloads(File srcFile, String safeName, String safeMime) throws Exception {
        if (srcFile == null || !srcFile.exists()) {
            throw new Exception("Arquivo temporário de backup não encontrado.");
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ContentValues values = new ContentValues();
            values.put(MediaStore.Downloads.DISPLAY_NAME, safeName);
            values.put(MediaStore.Downloads.MIME_TYPE, safeMime);
            values.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
            Uri uri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
            if (uri == null) throw new Exception("Não foi possível criar o arquivo em Downloads.");
            try (InputStream in = new FileInputStream(srcFile);
                 OutputStream out = getContentResolver().openOutputStream(uri)) {
                if (out == null) throw new Exception("Não foi possível abrir o fluxo de escrita.");
                byte[] buf = new byte[16384];
                int len;
                while ((len = in.read(buf)) > 0) {
                    out.write(buf, 0, len);
                }
                out.flush();
            }
        } else {
            File downloadsDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
            if (!downloadsDir.exists() && !downloadsDir.mkdirs()) {
                throw new Exception("Não foi possível acessar a pasta Downloads.");
            }
            File outFile = new File(downloadsDir, safeName);
            try (InputStream in = new FileInputStream(srcFile);
                 FileOutputStream fos = new FileOutputStream(outFile)) {
                byte[] buf = new byte[16384];
                int len;
                while ((len = in.read(buf)) > 0) {
                    fos.write(buf, 0, len);
                }
                fos.flush();
            }
        }
    }

    private void deleteQuietly(File f) {
        if (f != null && f.exists()) {
            try { f.delete(); } catch (Throwable ignored) {}
        }
    }

    private void finalizeSavedBackup(String fileName, long byteLen) {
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

    private boolean tryQueueOrSaveStagedFile(File staged, String fileName, String mimeType) throws Exception {
        String safeName = (fileName == null || fileName.trim().isEmpty()) ? "LARYVAS-backup.zip" : fileName.trim();
        String safeMime = (mimeType == null || mimeType.trim().isEmpty()) ? "application/zip" : mimeType.trim();

        if (!hasLegacyStoragePermission()) {
            boolean shouldRequest = false;
            synchronized (this) {
                deleteQuietly(pendingTempFile);
                pendingTempFile = staged;
                pendingFileName = safeName;
                pendingMimeType = safeMime;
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

        try {
            copyFileToDownloads(staged, safeName, safeMime);
            return true;
        } finally {
            deleteQuietly(staged);
        }
    }

    private synchronized void closeAndResetStaging() {
        if (streamingZipOut != null) {
            try { streamingZipOut.close(); } catch (Throwable ignored) {}
            streamingZipOut = null;
        }
        if (stagingOut != null) {
            try { stagingOut.close(); } catch (Throwable ignored) {}
            stagingOut = null;
        }
        deleteQuietly(stagingFile);
        stagingFile = null;
        stagingFileName = null;
        stagingMimeType = null;
        stagingByteCount = 0L;
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == STORAGE_PERMISSION_REQUEST) {
            File tempFile;
            String fName;
            String mType;
            synchronized (this) {
                tempFile = pendingTempFile;
                fName = pendingFileName;
                mType = pendingMimeType;
                pendingTempFile = null;
                pendingFileName = null;
                pendingMimeType = null;
                awaitingPermissionResult = false;
            }
            if (grantResults != null && grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                if (tempFile != null && fName != null) {
                    new Thread(() -> {
                        try {
                            long len = tempFile.length();
                            copyFileToDownloads(tempFile, fName, mType != null ? mType : "application/zip");
                            finalizeSavedBackup(fName, len);
                        } catch (Throwable t) {
                            notifyBackupError(t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName());
                        } finally {
                            deleteQuietly(tempFile);
                        }
                    }).start();
                }
            } else {
                deleteQuietly(tempFile);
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

        // Geração progressiva: o JSON é escrito diretamente dentro do ZIP temporário.
        @JavascriptInterface
        public boolean beginStreamingZip(String fileName) {
            synchronized (MainActivity.this) {
                closeAndResetStaging();
                try {
                    File cacheDir = getCacheDir();
                    if (!cacheDir.exists()) cacheDir.mkdirs();
                    stagingFile = File.createTempFile("laryvas_zip_", ".tmp", cacheDir);
                    stagingFileName = (fileName == null || fileName.trim().isEmpty()) ? "LARYVAS-backup.zip" : fileName.trim();
                    stagingMimeType = "application/zip";
                    stagingByteCount = 0L;
                    streamingZipOut = new ZipOutputStream(new FileOutputStream(stagingFile));
                    // Capas Base64 já são comprimidas; STORE reduz CPU e evita buffer de compressão.
                    streamingZipOut.setLevel(java.util.zip.Deflater.NO_COMPRESSION);
                    streamingZipOut.putNextEntry(new ZipEntry("backup.json"));
                    return true;
                } catch (Throwable t) {
                    closeAndResetStaging();
                    notifyBackupError("Falha ao iniciar ZIP progressivo: " + (t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName()));
                    return false;
                }
            }
        }

        @JavascriptInterface
        public boolean appendStreamingJson(String jsonChunk) {
            try {
                if (jsonChunk == null || jsonChunk.isEmpty()) {
                    synchronized (MainActivity.this) {
                        return streamingZipOut != null;
                    }
                }
                byte[] bytes = jsonChunk.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                synchronized (MainActivity.this) {
                    if (streamingZipOut == null) throw new Exception("Gravação progressiva não foi iniciada.");
                    streamingZipOut.write(bytes);
                    stagingByteCount += bytes.length;
                    return true;
                }
            } catch (Throwable t) {
                synchronized (MainActivity.this) { closeAndResetStaging(); }
                notifyBackupError("Erro ao montar ZIP progressivo: " + (t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName()));
                return false;
            }
        }

        @JavascriptInterface
        public void finishStreamingZip() {
            new Thread(() -> {
                File finishedFile;
                String fName;
                long totalBytes;
                synchronized (MainActivity.this) {
                    try {
                        if (streamingZipOut != null) {
                            streamingZipOut.closeEntry();
                            streamingZipOut.finish();
                            streamingZipOut.close();
                            streamingZipOut = null;
                        }
                    } catch (Throwable t) {
                        closeAndResetStaging();
                        notifyBackupError("Falha ao finalizar ZIP: " + (t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName()));
                        return;
                    }
                    finishedFile = stagingFile;
                    fName = stagingFileName != null ? stagingFileName : "LARYVAS-backup.zip";
                    totalBytes = (finishedFile != null && finishedFile.exists()) ? finishedFile.length() : stagingByteCount;
                    stagingFile = null;
                    stagingFileName = null;
                    stagingMimeType = null;
                    stagingByteCount = 0L;
                }
                if (finishedFile == null) { notifyBackupError("ZIP temporário não encontrado."); return; }
                try {
                    boolean saved = tryQueueOrSaveStagedFile(finishedFile, fName, "application/zip");
                    if (saved) finalizeSavedBackup(fName, totalBytes);
                } catch (Throwable t) {
                    deleteQuietly(finishedFile);
                    notifyBackupError(t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName());
                }
            }).start();
        }

        @JavascriptInterface
        public void beginBackupFile(String fileName, String mimeType) {
            synchronized (MainActivity.this) {
                closeAndResetStaging();
                try {
                    File cacheDir = getCacheDir();
                    if (!cacheDir.exists()) cacheDir.mkdirs();
                    stagingFile = File.createTempFile("laryvas_bkp_", ".tmp", cacheDir);
                    stagingOut = new FileOutputStream(stagingFile);
                    stagingFileName = (fileName == null || fileName.trim().isEmpty()) ? "LARYVAS-backup.zip" : fileName.trim();
                    stagingMimeType = (mimeType == null || mimeType.trim().isEmpty()) ? "application/zip" : mimeType.trim();
                    stagingByteCount = 0L;
                } catch (Throwable t) {
                    closeAndResetStaging();
                    notifyBackupError("Falha ao iniciar gravação temporária: " + (t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName()));
                }
            }
        }

        @JavascriptInterface
        public void appendBackupChunk(String base64Chunk) {
            try {
                if (base64Chunk == null || base64Chunk.isEmpty()) return;
                byte[] decoded = Base64.decode(base64Chunk, Base64.DEFAULT);
                synchronized (MainActivity.this) {
                    if (stagingOut == null) {
                        File cacheDir = getCacheDir();
                        if (!cacheDir.exists()) cacheDir.mkdirs();
                        stagingFile = File.createTempFile("laryvas_bkp_", ".tmp", cacheDir);
                        stagingOut = new FileOutputStream(stagingFile);
                        if (stagingFileName == null) stagingFileName = "LARYVAS-backup.zip";
                        if (stagingMimeType == null) stagingMimeType = "application/zip";
                    }
                    stagingOut.write(decoded);
                    stagingByteCount += decoded.length;
                }
            } catch (Throwable t) {
                closeAndResetStaging();
                notifyBackupError("Erro ao gravar parte do backup: " + (t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName()));
            }
        }

        @JavascriptInterface
        public void finishBackupFile() {
            new Thread(() -> {
                File finishedFile;
                String fName;
                String mType;
                long totalBytes;
                synchronized (MainActivity.this) {
                    if (stagingOut != null) {
                        try {
                            stagingOut.flush();
                            stagingOut.close();
                        } catch (Throwable ignored) {}
                        stagingOut = null;
                    }
                    finishedFile = stagingFile;
                    fName = (stagingFileName != null) ? stagingFileName : "LARYVAS-backup.zip";
                    mType = (stagingMimeType != null) ? stagingMimeType : "application/zip";
                    totalBytes = stagingByteCount;
                    stagingFile = null;
                    stagingFileName = null;
                    stagingMimeType = null;
                    stagingByteCount = 0L;
                }
                if (finishedFile == null) {
                    notifyBackupError("Nenhum dado recebido para salvar o backup.");
                    return;
                }
                try {
                    boolean savedImmediately = tryQueueOrSaveStagedFile(finishedFile, fName, mType);
                    if (savedImmediately) {
                        finalizeSavedBackup(fName, totalBytes);
                    }
                } catch (Throwable t) {
                    notifyBackupError(t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName());
                }
            }).start();
        }

        @JavascriptInterface
        public void saveBackupFile(String fileName, String mimeType, String base64Data) {
            new Thread(() -> {
                File temp = null;
                try {
                    byte[] bytes = Base64.decode(base64Data, Base64.DEFAULT);
                    File cacheDir = getCacheDir();
                    if (!cacheDir.exists()) cacheDir.mkdirs();
                    temp = File.createTempFile("laryvas_bkp_", ".tmp", cacheDir);
                    try (FileOutputStream fos = new FileOutputStream(temp)) {
                        fos.write(bytes);
                        fos.flush();
                    }
                    boolean savedImmediately = tryQueueOrSaveStagedFile(temp, fileName, mimeType);
                    if (savedImmediately) {
                        finalizeSavedBackup(fileName, bytes.length);
                    }
                } catch (Throwable t) {
                    deleteQuietly(temp);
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

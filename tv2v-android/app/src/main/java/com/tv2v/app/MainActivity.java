package com.tv2v.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.DownloadManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.Settings;
import android.view.WindowManager;
import android.webkit.*;
import android.widget.Toast;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.*;
import java.net.*;

public class MainActivity extends Activity {
    private static final String HOST = "tv2v.local";
    private static final String UA =
            "Mozilla/5.0 (Linux; Android 10; TV) AppleWebKit/537.36 (KHTML, like Gecko) "
                    + "Chrome/90.0 Mobile Safari/537.36 TV2V";
    private static final String LATEST_RELEASE_URL =
            "https://api.github.com/repos/DevPedroBala/TV2V/releases/latest";
    private WebView web;
    private ValueCallback<Uri[]> picker;
    private long updateDownloadId = -1;
    private String pendingUpdateUrl;
    private Uri pendingInstallUri;
    private volatile boolean updateCheckRunning;
    private long lastUpdateCheckAt;
    private AlertDialog updateDialog;

    private final BroadcastReceiver downloadReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            long id = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1);
            if (id != updateDownloadId) return;
            updateDownloadId = -1;
            DownloadManager manager = (DownloadManager) getSystemService(DOWNLOAD_SERVICE);
            if (manager == null) return;
            try (Cursor cursor = manager.query(new DownloadManager.Query().setFilterById(id))) {
                if (cursor != null && cursor.moveToFirst()) {
                    int status = cursor.getInt(
                            cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS));
                    if (status == DownloadManager.STATUS_SUCCESSFUL) {
                        Uri apk = manager.getUriForDownloadedFile(id);
                        if (apk != null) {
                            installApk(apk);
                            return;
                        }
                    }
                }
            } catch (Exception ignored) {
            }
            Toast.makeText(MainActivity.this,
                    "Não foi possível baixar a atualização.", Toast.LENGTH_LONG).show();
        }
    };

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        web = new WebView(this);
        web.setBackgroundColor(0xFF0C0F0E);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        web.addJavascriptInterface(new Bridge(), "Android");
        web.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                return !HOST.equals(r.getUrl().getHost());
            }
            @Override public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) {
                Uri u = r.getUrl();
                if (!HOST.equals(u.getHost())) return null;
                try {
                    if ("/get".equals(u.getPath())) return download(u.getQueryParameter("u"));
                    return new WebResourceResponse("text/html", "utf-8", getAssets().open("index.html"));
                } catch (Exception e) {
                    return new WebResourceResponse("text/plain", "utf-8", 502, "Falha",
                            null, new ByteArrayInputStream(new byte[0]));
                }
            }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb, FileChooserParams p) {
                picker = cb;
                try {
                    Intent i = new Intent(Intent.ACTION_GET_CONTENT);
                    i.setType("*/*");
                    i.addCategory(Intent.CATEGORY_OPENABLE);
                    startActivityForResult(i, 1);
                } catch (Exception e) { picker = null; return false; }
                return true;
            }
        });
        setContentView(web);
        web.requestFocus();
        web.loadUrl("https://" + HOST + "/index.html");

        IntentFilter filter = new IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(downloadReceiver, filter, Context.RECEIVER_EXPORTED);
        } else {
            registerReceiver(downloadReceiver, filter);
        }
        checkForUpdate();
    }

    /*
     * Consulta a última release publicada no GitHub, sem travar a abertura do app.
     * Roda na abertura e ao voltar do segundo plano, no máximo 1 vez a cada 5 minutos.
     */
    private void checkForUpdate() {
        long now = System.currentTimeMillis();
        if (updateCheckRunning || now - lastUpdateCheckAt < 5 * 60 * 1000L) return;
        if (updateDialog != null && updateDialog.isShowing()) return;
        lastUpdateCheckAt = now;
        updateCheckRunning = true;
        new Thread(() -> {
            HttpURLConnection connection = null;
            try {
                connection = (HttpURLConnection) new URL(LATEST_RELEASE_URL).openConnection();
                connection.setConnectTimeout(10000);
                connection.setReadTimeout(15000);
                connection.setRequestProperty("Accept", "application/vnd.github+json");
                connection.setRequestProperty("User-Agent", "TV2V-Android");
                if (connection.getResponseCode() != 200) return;

                StringBuilder body = new StringBuilder();
                try (BufferedReader reader = new BufferedReader(
                        new InputStreamReader(connection.getInputStream(), "UTF-8"))) {
                    String line;
                    while ((line = reader.readLine()) != null) body.append(line);
                }
                JSONObject release = new JSONObject(body.toString());
                String tag = release.optString("tag_name", "");
                String latestVersion = tag.startsWith("v") || tag.startsWith("V")
                        ? tag.substring(1) : tag;
                String installedVersion = getPackageManager()
                        .getPackageInfo(getPackageName(), 0).versionName;
                if (latestVersion.isEmpty() || installedVersion == null
                        || compareVersions(latestVersion, installedVersion) <= 0) {
                    return;
                }

                String apkUrl = null;
                JSONArray assets = release.optJSONArray("assets");
                if (assets != null) {
                    for (int i = 0; i < assets.length(); i++) {
                        JSONObject asset = assets.optJSONObject(i);
                        if (asset == null) continue;
                        String name = asset.optString("name", "");
                        String url = asset.optString("browser_download_url", "");
                        if (name.toLowerCase().endsWith(".apk") && !url.isEmpty()) {
                            apkUrl = url;
                            if ("TV2V.apk".equals(name)) break;
                        }
                    }
                }
                if (apkUrl == null) return;
                final String updateUrl = apkUrl;
                runOnUiThread(() -> showUpdateDialog(latestVersion, updateUrl));
            } catch (Exception ignored) {
                // Sem internet ou sem release: o app abre normalmente.
            } finally {
                if (connection != null) connection.disconnect();
                updateCheckRunning = false;
            }
        }).start();
    }

    private int compareVersions(String first, String second) {
        String[] a = first.split("[^0-9]+");
        String[] b = second.split("[^0-9]+");
        int length = Math.max(a.length, b.length);
        for (int i = 0; i < length; i++) {
            int av = i < a.length && !a[i].isEmpty() ? Integer.parseInt(a[i]) : 0;
            int bv = i < b.length && !b[i].isEmpty() ? Integer.parseInt(b[i]) : 0;
            if (av != bv) return Integer.compare(av, bv);
        }
        return 0;
    }

    private void showUpdateDialog(String version, String apkUrl) {
        if (isFinishing() || isDestroyed()) return;
        if (updateDialog != null && updateDialog.isShowing()) return;
        updateDialog = new AlertDialog.Builder(this)
                .setTitle("Atualização disponível")
                .setMessage("Uma nova versão do TV2V está disponível: " + version
                        + ".\n\nQuer atualizar agora?")
                .setPositiveButton("Atualizar", (dialog, which) -> startUpdate(apkUrl))
                .setNegativeButton("Depois", null)
                .setOnDismissListener(dialog -> updateDialog = null)
                .show();
    }

    private void startUpdate(String apkUrl) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                && !getPackageManager().canRequestPackageInstalls()) {
            pendingUpdateUrl = apkUrl;
            Toast.makeText(this,
                    "Permita instalar aplicativos pelo TV2V e volte para continuar.",
                    Toast.LENGTH_LONG).show();
            try {
                startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + getPackageName())));
            } catch (Exception e) {
                pendingUpdateUrl = null;
                Toast.makeText(this,
                        "Abra as configurações do Android e permita instalar pelo TV2V.",
                        Toast.LENGTH_LONG).show();
            }
            return;
        }
        downloadUpdate(apkUrl);
    }

    private void downloadUpdate(String apkUrl) {
        try {
            File directory = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
            if (directory != null) {
                File old = new File(directory, "TV2V.apk");
                if (old.exists()) old.delete();
            }
            DownloadManager.Request request = new DownloadManager.Request(Uri.parse(apkUrl))
                    .setTitle("TV2V")
                    .setDescription("Baixando atualização")
                    .setMimeType("application/vnd.android.package-archive")
                    .setNotificationVisibility(
                            DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                    .setAllowedOverMetered(true)
                    .setAllowedOverRoaming(true)
                    .setDestinationInExternalFilesDir(
                            this, Environment.DIRECTORY_DOWNLOADS, "TV2V.apk");
            DownloadManager manager = (DownloadManager) getSystemService(DOWNLOAD_SERVICE);
            if (manager == null) throw new IOException("DownloadManager indisponível");
            updateDownloadId = manager.enqueue(request);
            Toast.makeText(this, "Baixando atualização...", Toast.LENGTH_SHORT).show();
        } catch (Exception e) {
            Toast.makeText(this,
                    "Não foi possível iniciar o download da atualização.",
                    Toast.LENGTH_LONG).show();
        }
    }

    private void installApk(Uri apkUri) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                && !getPackageManager().canRequestPackageInstalls()) {
            pendingInstallUri = apkUri;
            startUpdatePermissionScreen();
            return;
        }
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW);
            intent.setDataAndType(apkUri, "application/vnd.android.package-archive");
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(intent);
        } catch (Exception e) {
            Toast.makeText(this,
                    "Não foi possível abrir o instalador do Android.",
                    Toast.LENGTH_LONG).show();
        }
    }

    private void startUpdatePermissionScreen() {
        Toast.makeText(this,
                "Permita instalar aplicativos pelo TV2V e volte para continuar.",
                Toast.LENGTH_LONG).show();
        try {
            startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:" + getPackageName())));
        } catch (Exception ignored) {
        }
    }

    /* Baixa a lista fora do navegador, sem bloqueio de origem. */
    private WebResourceResponse download(String address) throws IOException {
        URL url = new URL(address);
        for (int i = 0; i < 5; i++) {
            if (!url.getProtocol().startsWith("http")) break;
            HttpURLConnection c = (HttpURLConnection) url.openConnection();
            c.setConnectTimeout(20000);
            c.setReadTimeout(120000);
            c.setInstanceFollowRedirects(false);
            c.setRequestProperty("User-Agent", UA);
            c.setRequestProperty("Accept", "application/json, text/plain, */*");
            int code = c.getResponseCode();
            if (code >= 300 && code < 400) { url = new URL(url, c.getHeaderField("Location")); continue; }
            InputStream in = code >= 200 && code < 300 ? c.getInputStream() : c.getErrorStream();
            if (in == null) in = new ByteArrayInputStream(new byte[0]);
            return new WebResourceResponse("text/plain", "utf-8", code, "OK", null, in);
        }
        throw new IOException("sem resposta");
    }

    private class Bridge {
        /*
         * Busca uma URL fora do navegador (sem CORS nem bloqueio de conteúdo misto,
         * que travavam o login na TV Box) e devolve o resultado pro JavaScript:
         * {"status":200,"body":"..."} ou {"error":"offline|timeout|...","message":"..."}.
         */
        @JavascriptInterface public void httpGet(final String address, final String callbackId) {
            new Thread(() -> {
                JSONObject out = new JSONObject();
                try {
                    URL url = new URL(address);
                    if (!"http".equals(url.getProtocol()) && !"https".equals(url.getProtocol())) {
                        throw new IOException("endereço inválido");
                    }
                    for (int i = 0; i < 5; i++) {
                        HttpURLConnection c = (HttpURLConnection) url.openConnection();
                        c.setConnectTimeout(15000);
                        c.setReadTimeout(60000);
                        c.setInstanceFollowRedirects(false);
                        c.setRequestProperty("User-Agent", UA);
                        c.setRequestProperty("Accept", "application/json, text/plain, */*");
                        int code = c.getResponseCode();
                        if (code >= 300 && code < 400 && c.getHeaderField("Location") != null) {
                            url = new URL(url, c.getHeaderField("Location"));
                            c.disconnect();
                            continue;
                        }
                        InputStream in = code >= 200 && code < 300
                                ? c.getInputStream() : c.getErrorStream();
                        String body = "";
                        if (in != null) {
                            ByteArrayOutputStream buf = new ByteArrayOutputStream();
                            byte[] chunk = new byte[65536];
                            int n;
                            while ((n = in.read(chunk)) != -1) {
                                buf.write(chunk, 0, n);
                                if (buf.size() > 96 * 1024 * 1024) {
                                    throw new IOException("resposta grande demais");
                                }
                            }
                            in.close();
                            body = buf.toString("UTF-8");
                        }
                        out.put("status", code);
                        out.put("body", body);
                        c.disconnect();
                        break;
                    }
                    if (!out.has("status")) throw new IOException("sem resposta");
                } catch (UnknownHostException e) {
                    putError(out, "offline", "Sem conexão com o servidor");
                } catch (SocketTimeoutException e) {
                    putError(out, "timeout", "O servidor demorou demais para responder");
                } catch (Exception e) {
                    putError(out, "offline", "Não consegui falar com o servidor");
                }
                final String payload = out.toString();
                runOnUiThread(() -> web.evaluateJavascript(
                        "window.__tv2vHttp&&__tv2vHttp(" + JSONObject.quote(callbackId)
                                + "," + JSONObject.quote(payload) + ")", null));
            }).start();
        }
        private void putError(JSONObject out, String code, String message) {
            try {
                out.put("error", code);
                out.put("message", message);
            } catch (Exception ignored) {
            }
        }
        @JavascriptInterface public void play(final String url, final String title, final String id,
                                              final double start, final boolean live) {
            runOnUiThread(() -> startActivity(new Intent(MainActivity.this, PlayerActivity.class)
                    .putExtra("url", url).putExtra("title", title).putExtra("id", id)
                    .putExtra("start", (long) (start * 1000)).putExtra("live", live)));
        }
        @JavascriptInterface public String progress() {
            return getSharedPreferences("p", MODE_PRIVATE).getString("last", "");
        }
    }

    @Override protected void onResume() {
        super.onResume();
        checkForUpdate();
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        web.evaluateJavascript("window.onResumeApp&&onResumeApp()", null);
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O
                || getPackageManager().canRequestPackageInstalls()) {
            if (pendingInstallUri != null) {
                Uri apk = pendingInstallUri;
                pendingInstallUri = null;
                installApk(apk);
            } else if (pendingUpdateUrl != null) {
                String url = pendingUpdateUrl;
                pendingUpdateUrl = null;
                downloadUpdate(url);
            }
        }
    }

    @Override protected void onDestroy() {
        try {
            unregisterReceiver(downloadReceiver);
        } catch (Exception ignored) {
        }
        super.onDestroy();
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        if (request == 1 && picker != null) {
            picker.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(result, data));
            picker = null;
        }
    }

    @Override public void onBackPressed() {
        web.evaluateJavascript("window.back2v?back2v():false", r -> { if (!"true".equals(r)) finish(); });
    }
}

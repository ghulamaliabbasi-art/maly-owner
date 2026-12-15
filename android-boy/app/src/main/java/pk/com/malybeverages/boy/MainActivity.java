package pk.com.malybeverages.boy;

import android.Manifest;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.provider.MediaStore;
import android.os.Build;
import android.webkit.GeolocationPermissions;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import androidx.core.content.FileProvider;

import java.io.File;

/** MALY delivery boy app: the same boy page as the link, inside a phone app. */
public class MainActivity extends Activity {
    static final String HOST = "maly-cloud.ghulamaliabbasi.workers.dev";
    static final String START = "https://" + HOST + "/boy.html";
    static final int REQ_FILE = 1, REQ_CAM_PERM = 2, REQ_LOC_PERM = 3;

    WebView web;
    ValueCallback<Uri[]> fileCb;
    Uri photoUri;
    WebChromeClient.FileChooserParams fileParams;
    String geoOrigin;
    GeolocationPermissions.Callback geoCb;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        web = new WebView(this);
        web.setBackgroundColor(Color.WHITE);
        setContentView(web);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setGeolocationEnabled(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        s.setMediaPlaybackRequiresUserGesture(true);
        s.setCacheMode(WebSettings.LOAD_DEFAULT);
        s.setUserAgentString(s.getUserAgentString() + " MALY-BoyApp/1");

        web.addJavascriptInterface(new Bridge(), "MALYApp");   // lets the boy page keep tracking on after the app is closed

        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                Uri u = r.getUrl();
                if ("https".equals(u.getScheme()) && HOST.equalsIgnoreCase(u.getHost())) return false;
                try { startActivity(new Intent(Intent.ACTION_VIEW, u)); } catch (ActivityNotFoundException e) { /* nothing can open it */ }
                return true;   // phone calls, WhatsApp and other sites open outside the app
            }

            @Override
            public void onReceivedError(WebView v, WebResourceRequest r, WebResourceError e) {
                if (r.isForMainFrame()) {
                    v.loadDataWithBaseURL(null, "<html><body style='font-family:sans-serif;text-align:center;padding:60px 24px;color:#1B2450'>"
                            + "<h2>Internet nahi mila</h2><p>Pehli dafa app kholne ke liye internet chahiye. Baad mein ye bagair internet bhi chalegi.</p>"
                            + "<p><a href='" + START + "' style='display:inline-block;background:#D81B60;color:#fff;padding:12px 26px;border-radius:10px;text-decoration:none'>Dobara koshish</a></p></body></html>",
                            "text/html", "utf-8", null);
                }
            }
        });

        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb, FileChooserParams p) {
                if (fileCb != null) fileCb.onReceiveValue(null);
                fileCb = cb; fileParams = p;
                if (p.isCaptureEnabled() && checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
                    requestPermissions(new String[]{Manifest.permission.CAMERA}, REQ_CAM_PERM);
                } else openPicker();
                return true;
            }

            @Override
            public void onGeolocationPermissionsShowPrompt(String origin, GeolocationPermissions.Callback cb) {
                if (!origin.contains(HOST)) { cb.invoke(origin, false, false); return; }
                if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
                    cb.invoke(origin, true, false);
                } else {
                    geoOrigin = origin; geoCb = cb;
                    requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION}, REQ_LOC_PERM);
                }
            }
        });

        Uri link = getIntent() != null ? getIntent().getData() : null;
        if (state != null) web.restoreState(state);
        else web.loadUrl(link != null ? link.toString() : START);
    }

    /** Called by the boy page: "Duty shuru" / "Duty khatam". Only our own page is ever loaded in this WebView. */
    class Bridge {
        @JavascriptInterface
        public void startDuty(String cfg) {
            runOnUiThread(() -> {
                if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
                    requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 4);
                if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED)
                    DutyService.start(MainActivity.this, cfg);
            });
        }

        @JavascriptInterface
        public void stopDuty() { runOnUiThread(() -> DutyService.stop(MainActivity.this)); }

        @JavascriptInterface
        public boolean onDuty() { return DutyService.prefs(MainActivity.this).getString("cfg", null) != null; }
    }

    /** Camera when the page asks for a photo from the camera, otherwise the phone's normal file picker. */
    void openPicker() {
        try {
            if (fileParams != null && fileParams.isCaptureEnabled()) {
                File dir = new File(getCacheDir(), "photos");
                dir.mkdirs();
                File f = new File(dir, "sheet_" + System.currentTimeMillis() + ".jpg");
                photoUri = FileProvider.getUriForFile(this, "pk.com.malybeverages.boy.files", f);
                Intent cam = new Intent(MediaStore.ACTION_IMAGE_CAPTURE);
                cam.putExtra(MediaStore.EXTRA_OUTPUT, photoUri);
                cam.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_READ_URI_PERMISSION);
                startActivityForResult(cam, REQ_FILE);
            } else {
                photoUri = null;
                startActivityForResult(fileParams.createIntent(), REQ_FILE);
            }
        } catch (Exception e) {
            if (fileCb != null) fileCb.onReceiveValue(null);
            fileCb = null;
        }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req != REQ_FILE || fileCb == null) return;
        Uri[] out = null;
        if (res == RESULT_OK) {
            if (photoUri != null) out = new Uri[]{photoUri};
            else out = WebChromeClient.FileChooserParams.parseResult(res, data);
        }
        fileCb.onReceiveValue(out);
        fileCb = null; photoUri = null;
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] perms, int[] res) {
        boolean ok = res.length > 0 && res[0] == PackageManager.PERMISSION_GRANTED;
        if (req == REQ_CAM_PERM) {
            if (ok) openPicker();
            else { if (fileCb != null) fileCb.onReceiveValue(null); fileCb = null; }
        } else if (req == REQ_LOC_PERM && geoCb != null) {
            geoCb.invoke(geoOrigin, ok, false);
            geoCb = null;
        }
    }

    @Override
    protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        if (i != null && i.getData() != null) web.loadUrl(i.getData().toString());   // the shop's link opened again
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        web.saveState(out);
    }

    @Override
    public void onBackPressed() {
        if (web.canGoBack()) web.goBack();
        else super.onBackPressed();
    }
}

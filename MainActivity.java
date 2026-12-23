package id.qrma.analyzer;

import android.app.*;
import android.content.*;
import android.hardware.usb.*;
import android.net.Uri;
import android.os.*;
import android.view.WindowManager;
import android.webkit.*;
import java.util.concurrent.*;

public class MainActivity extends Activity {
    private static final String PERMISSION = "id.qrma.analyzer.USB";
    private static final String HOST = "app.local";
    private WebView web;
    private Printer printer;
    private UsbManager usb;
    private volatile UsbDeviceConnection conn;
    private UsbDevice device;
    private UsbInterface iface;
    private UsbEndpoint in, out;
    private final ExecutorService writer = Executors.newSingleThreadExecutor();

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            String a = i.getAction();
            if (UsbManager.ACTION_USB_DEVICE_DETACHED.equals(a)) {
                UsbDevice d = i.getParcelableExtra(UsbManager.EXTRA_DEVICE);
                if (d != null && d.equals(device)) close();
            } else if (PERMISSION.equals(a)) {
                UsbDevice d = find();
                if (d != null && usb.hasPermission(d)) open(d);
            } else connect();
        }
    };

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        usb = (UsbManager) getSystemService(USB_SERVICE);
        web = new WebView(this);
        printer = new Printer(this);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        web.addJavascriptInterface(new Bridge(), "Android");
        web.setWebChromeClient(new WebChromeClient());
        web.setWebViewClient(new WebViewClient() {
            @Override public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) {
                if (!HOST.equals(r.getUrl().getHost())) return null;
                try {
                    return new WebResourceResponse("text/html", "UTF-8", getAssets().open("index.html"));
                } catch (java.io.IOException e) { return null; }
            }
            @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                Uri u = r.getUrl();
                if ("rawbt".equals(u.getScheme())) {
                    try { startActivity(new Intent(Intent.ACTION_VIEW, u)); }
                    catch (ActivityNotFoundException ignored) { }
                }
                return true;
            }
        });
        setContentView(web);
        IntentFilter f = new IntentFilter(PERMISSION);
        f.addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED);
        f.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(receiver, f, Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(receiver, f);
        web.loadUrl("https://" + HOST + "/index.html");
        connect();
    }

    private UsbDevice find() {
        for (UsbDevice d : usb.getDeviceList().values())
            if (d.getVendorId() == 0x5608 && d.getProductId() == 0x0808) return d;
        return null;
    }

    private void connect() {
        UsbDevice d = find();
        if (d == null || conn != null) return;
        if (usb.hasPermission(d)) { open(d); return; }
        int flags = Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0;
        usb.requestPermission(d, PendingIntent.getBroadcast(this, 0,
                new Intent(PERMISSION).setPackage(getPackageName()), flags));
    }

    private void open(UsbDevice d) {
        if (conn != null) return;
        iface = d.getInterface(0);
        in = out = null;
        for (int i = 0; i < iface.getEndpointCount(); i++) {
            UsbEndpoint e = iface.getEndpoint(i);
            if (e.getDirection() == UsbConstants.USB_DIR_IN) in = e; else out = e;
        }
        UsbDeviceConnection c = usb.openDevice(d);
        if (c == null || in == null || out == null || !c.claimInterface(iface, true)) {
            if (c != null) c.close();
            return;
        }
        device = d;
        conn = c;
        js("window.qrmaState&&qrmaState(true)");
        final UsbEndpoint source = in;
        new Thread(() -> {
            byte[] buf = new byte[8];
            while (conn == c) {
                if (c.bulkTransfer(source, buf, 8, 200) != 8) { SystemClock.sleep(5); continue; }
                StringBuilder h = new StringBuilder();
                for (byte x : buf) h.append(String.format("%02x", x & 255));
                js("window.qrmaIn&&qrmaIn('" + h + "')");
            }
        }).start();
    }

    private void js(String code) {
        runOnUiThread(() -> web.evaluateJavascript(code, null));
    }

    private void close() {
        UsbDeviceConnection c = conn;
        if (c == null) return;
        conn = null;
        c.releaseInterface(iface);
        c.close();
        js("window.qrmaState&&qrmaState(false)");
    }

    @Override public void onRequestPermissionsResult(int code, String[] p, int[] r) {
        if (code != Printer.REQUEST || r.length == 0) return;
        for (int x : r) if (x != 0) return;
        printer.start();
    }

    private class Bridge {
        @JavascriptInterface public void savePdf(String html) { runOnUiThread(() -> printer.savePdf(html)); }
        @JavascriptInterface public void print58(String data) { runOnUiThread(() -> printer.print(data)); }
        @JavascriptInterface public boolean connected() { return conn != null; }
        @JavascriptInterface public void connect() { runOnUiThread(MainActivity.this::connect); }
        @JavascriptInterface public void send(String hex) {
            writer.execute(() -> {
                UsbDeviceConnection c = conn;
                if (c == null || hex.length() != 16) return;
                byte[] b = new byte[8];
                for (int i = 0; i < 8; i++) b[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
                c.bulkTransfer(out, b, 8, 100);
            });
        }
    }

    @Override protected void onDestroy() {
        unregisterReceiver(receiver);
        close();
        writer.shutdown();
        web.destroy();
        super.onDestroy();
    }
}

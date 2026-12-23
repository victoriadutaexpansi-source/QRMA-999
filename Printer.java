package id.qrma.analyzer;

import android.Manifest;
import android.app.*;
import android.bluetooth.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.os.Build;
import android.print.*;
import android.util.Base64;
import android.webkit.*;
import android.widget.*;
import java.io.OutputStream;
import java.util.*;

class Printer {
    static final int REQUEST = 58;
    private final Activity act;
    private final BluetoothAdapter bt = BluetoothAdapter.getDefaultAdapter();
    private byte[] pending;
    private WebView page;

    Printer(Activity a) { act = a; }

    void savePdf(String html) {
        page = new WebView(act);
        page.setWebViewClient(new WebViewClient() {
            @Override public void onPageFinished(WebView v, String url) {
                PrintManager pm = (PrintManager) act.getSystemService(Context.PRINT_SERVICE);
                PrintAttributes attrs = new PrintAttributes.Builder()
                        .setMediaSize(PrintAttributes.MediaSize.ISO_A4)
                        .setResolution(new PrintAttributes.Resolution("qa_pdf", "PDF", 300, 300))
                        .setMinMargins(PrintAttributes.Margins.NO_MARGINS)
                        .build();
                pm.print("Laporan Quantum Analyzer", v.createPrintDocumentAdapter("Laporan Quantum Analyzer"), attrs);
            }
        });
        page.loadDataWithBaseURL(null, html, "text/html", "UTF-8", null);
    }

    void print(String base64) {
        pending = Base64.decode(base64, Base64.DEFAULT);
        start();
    }

    void start() {
        if (pending == null) return;
        String[] need = Build.VERSION.SDK_INT >= 31
                ? new String[]{Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN}
                : new String[]{Manifest.permission.ACCESS_FINE_LOCATION};
        for (String p : need)
            if (act.checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) {
                act.requestPermissions(need, REQUEST);
                return;
            }
        if (bt == null) { toast("HP ini tidak punya Bluetooth"); return; }
        if (!bt.isEnabled()) {
            toast("Nyalakan Bluetooth, lalu tekan Print lagi");
            act.startActivity(new Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE));
            return;
        }
        String last = act.getPreferences(0).getString("printer", null);
        if (last != null) { send(bt.getRemoteDevice(last)); return; }
        List<BluetoothDevice> printers = new ArrayList<>();
        for (BluetoothDevice d : bt.getBondedDevices())
            if (d.getBluetoothClass() != null
                    && d.getBluetoothClass().getMajorDeviceClass() == BluetoothClass.Device.Major.IMAGING)
                printers.add(d);
        if (printers.size() == 1) send(printers.get(0));
        else search();
    }

    private void search() {
        List<BluetoothDevice> found = new ArrayList<>();
        ArrayAdapter<String> names = new ArrayAdapter<>(act, android.R.layout.simple_list_item_1);
        BroadcastReceiver r = new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent i) {
                BluetoothDevice d = i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
                if (d != null) add(d, found, names);
            }
        };
        IntentFilter f = new IntentFilter(BluetoothDevice.ACTION_FOUND);
        if (Build.VERSION.SDK_INT >= 33) act.registerReceiver(r, f, Context.RECEIVER_EXPORTED);
        else act.registerReceiver(r, f);
        for (BluetoothDevice d : bt.getBondedDevices()) add(d, found, names);
        bt.startDiscovery();
        new AlertDialog.Builder(act).setTitle("Mencari printer Bluetooth…")
                .setAdapter(names, (dialog, i) -> send(found.get(i)))
                .setNegativeButton("Batal", null)
                .setOnDismissListener(x -> { bt.cancelDiscovery(); act.unregisterReceiver(r); })
                .show();
    }

    private void add(BluetoothDevice d, List<BluetoothDevice> found, ArrayAdapter<String> names) {
        if (found.contains(d) || d.getName() == null) return;
        found.add(d);
        names.add(d.getName());
    }

    private void send(BluetoothDevice d) {
        byte[] data = pending;
        pending = null;
        if (data == null) return;
        toast("Mencetak…");
        new Thread(() -> {
            bt.cancelDiscovery();
            try (BluetoothSocket s = d.createRfcommSocketToServiceRecord(
                    UUID.fromString("00001101-0000-1000-8000-00805F9B34FB"))) {
                s.connect();
                OutputStream o = s.getOutputStream();
                o.write(data);
                o.flush();
                Thread.sleep(1500);
                act.getPreferences(0).edit().putString("printer", d.getAddress()).apply();
            } catch (Exception e) {
                act.getPreferences(0).edit().remove("printer").apply();
                toast("Gagal mencetak. Cek printer, lalu tekan Print lagi");
            }
        }).start();
    }

    private void toast(String t) {
        act.runOnUiThread(() -> Toast.makeText(act, t, Toast.LENGTH_LONG).show());
    }
}

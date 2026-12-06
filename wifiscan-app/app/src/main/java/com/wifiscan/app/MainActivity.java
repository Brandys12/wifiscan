package com.wifiscan.app;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.net.DhcpInfo;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.io.BufferedReader;
import java.io.FileReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

public class MainActivity extends Activity {

    private final Handler ui = new Handler(Looper.getMainLooper());
    private TextView info;
    private Button btn;
    private ArrayAdapter<String> adapter;

    // each device: {ip, mac, host, vendor, tag}
    private final List<String[]> devices = new ArrayList<>();

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        int pad = (int) (12 * getResources().getDisplayMetrics().density);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad, pad, pad);

        btn = new Button(this);
        btn.setText("SCAN WI-FI");
        btn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startScan();
            }
        });
        root.addView(btn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        info = new TextView(this);
        info.setTextSize(14);
        info.setPadding(0, pad, 0, pad);
        info.setText("Connect to Wi-Fi, then press SCAN.");
        root.addView(info);

        ListView list = new ListView(this);
        adapter = new ArrayAdapter<String>(this, android.R.layout.simple_list_item_1,
                new ArrayList<String>()) {
            @Override
            public View getView(int pos, View convert, ViewGroup parent) {
                TextView t = (TextView) super.getView(pos, convert, parent);
                t.setTextSize(13);
                t.setTypeface(Typeface.MONOSPACE);
                return t;
            }
        };
        list.setAdapter(adapter);
        root.addView(list, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        setContentView(root);
    }

    private void startScan() {
        if (Build.VERSION.SDK_INT >= 23
                && checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION}, 1);
            return;
        }
        runScan();
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] res) {
        // Scan anyway: the permission is only needed to show the network name.
        runScan();
    }

    private void runScan() {
        btn.setEnabled(false);
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    doScan();
                } catch (final Exception e) {
                    setInfo("Error: " + e);
                } finally {
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            btn.setEnabled(true);
                        }
                    });
                }
            }
        }).start();
    }

    private void setInfo(final String s) {
        ui.post(new Runnable() {
            @Override
            public void run() {
                info.setText(s);
            }
        });
    }

    private void showList() {
        final List<String> out = new ArrayList<>();
        for (String[] d : devices) {
            String tag = d[4].isEmpty() ? "" : "  [" + d[4] + "]";
            out.add(d[0] + tag + "\n" + d[1] + "\n" + d[2] + "\n" + d[3]);
        }
        ui.post(new Runnable() {
            @Override
            public void run() {
                adapter.clear();
                adapter.addAll(out);
                adapter.notifyDataSetChanged();
            }
        });
    }

    private void doScan() throws Exception {
        devices.clear();
        showList();

        WifiManager wm = (WifiManager) getApplicationContext()
                .getSystemService(Context.WIFI_SERVICE);
        WifiInfo wi = wm.getConnectionInfo();
        DhcpInfo dhcp = wm.getDhcpInfo();
        if (wi == null || wi.getIpAddress() == 0) {
            setInfo("Not connected to Wi-Fi. Connect first and try again.");
            return;
        }
        final String myIp = intToIp(wi.getIpAddress());
        final String gateway = dhcp != null ? intToIp(dhcp.gateway) : "";
        final String base = myIp.substring(0, myIp.lastIndexOf('.') + 1);

        int rssi = wi.getRssi();
        int freq = Build.VERSION.SDK_INT >= 21 ? wi.getFrequency() : 2437;
        if (freq <= 0) freq = 2437;
        double dist = Math.pow(10, (27.55 - 20 * Math.log10(freq) + Math.abs(rssi)) / 20.0);
        String ssid = wi.getSSID() == null ? "?" : wi.getSSID().replace("\"", "");
        final String header = String.format(Locale.US,
                "Network: %s\nSignal: %d dBm  (%d MHz)\nDistance to router: ~%.1f m (rough estimate)\n",
                ssid, rssi, freq, dist);
        setInfo(header + "Scanning... please wait (about 20 seconds)");

        // 1) Poke every address so devices appear in the ARP table
        ExecutorService ex = Executors.newFixedThreadPool(48);
        for (int i = 1; i <= 254; i++) {
            final String ip = base + i;
            ex.submit(new Runnable() {
                @Override
                public void run() {
                    try {
                        InetAddress.getByName(ip).isReachable(250);
                    } catch (Exception ignored) {
                    }
                    try {
                        Socket s = new Socket();
                        s.connect(new InetSocketAddress(ip, 80), 200);
                        s.close();
                    } catch (Exception ignored) {
                    }
                }
            });
        }
        ex.shutdown();
        ex.awaitTermination(90, TimeUnit.SECONDS);

        // 2) Read the ARP table
        TreeMap<Integer, String[]> found = new TreeMap<>();
        BufferedReader r = new BufferedReader(new FileReader("/proc/net/arp"));
        r.readLine();
        String line;
        while ((line = r.readLine()) != null) {
            String[] p = line.trim().split("\\s+");
            if (p.length < 4) continue;
            String ip = p[0], flags = p[2], mac = p[3].toUpperCase(Locale.US);
            if (!ip.startsWith(base) || "0x0".equals(flags)
                    || mac.equals("00:00:00:00:00:00")) continue;
            String tag = ip.equals(gateway) ? "Router" : "";
            int last = Integer.parseInt(ip.substring(ip.lastIndexOf('.') + 1));
            found.put(last, new String[]{ip, mac, "...", "...", tag});
        }
        r.close();
        int myLast = Integer.parseInt(myIp.substring(myIp.lastIndexOf('.') + 1));
        found.put(myLast, new String[]{myIp, "(this phone)", "-", "-", "This phone"});
        devices.addAll(found.values());

        setInfo(header + "Devices found: " + devices.size() + "  (looking up names...)");
        showList();

        // 3) Hostnames
        ExecutorService he = Executors.newFixedThreadPool(16);
        List<Future<String>> futures = new ArrayList<>();
        for (final String[] d : devices) {
            futures.add(he.submit(new Callable<String>() {
                @Override
                public String call() {
                    try {
                        String h = InetAddress.getByName(d[0]).getCanonicalHostName();
                        return h.equals(d[0]) ? "-" : h;
                    } catch (Exception e) {
                        return "-";
                    }
                }
            }));
        }
        for (int i = 0; i < devices.size(); i++) {
            String h;
            try {
                h = futures.get(i).get(3, TimeUnit.SECONDS);
            } catch (Exception e) {
                h = "-";
            }
            devices.get(i)[2] = h;
        }
        he.shutdownNow();
        showList();

        // 4) Manufacturer lookup (online, 1 per second)
        for (String[] d : devices) {
            if (d[1].startsWith("(")) continue;
            d[3] = vendor(d[1]);
            showList();
            Thread.sleep(1100);
        }
        setInfo(header + "Devices found: " + devices.size() + "  (done)");
    }

    private static String vendor(String mac) {
        try {
            if ((Integer.parseInt(mac.substring(1, 2), 16) & 2) != 0) {
                return "Private/random MAC (modern phone)";
            }
            HttpURLConnection c = (HttpURLConnection)
                    new URL("https://api.macvendors.com/" + mac.substring(0, 8)).openConnection();
            c.setConnectTimeout(4000);
            c.setReadTimeout(4000);
            if (c.getResponseCode() != 200) return "unknown";
            BufferedReader br = new BufferedReader(new InputStreamReader(c.getInputStream()));
            String v = br.readLine();
            br.close();
            return v == null ? "unknown" : v;
        } catch (Exception e) {
            return "unknown";
        }
    }

    private static String intToIp(int ip) {
        return (ip & 0xFF) + "." + ((ip >> 8) & 0xFF) + "." + ((ip >> 16) & 0xFF) + "."
                + ((ip >> 24) & 0xFF);
    }
}

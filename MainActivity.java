package com.wifiscan.app;

import android.Manifest;
import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.app.AlertDialog;
import android.location.LocationManager;
import android.net.DhcpInfo;
import android.net.wifi.ScanResult;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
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
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.JSONObject;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

public class MainActivity extends Activity {

    private static final int[] PORTS = {21, 22, 23, 53, 80, 139, 443, 445, 554, 631,
            5555, 7000, 8008, 8009, 8080, 9100, 62078};

    // device row indexes
    private static final int IP = 0, MAC = 1, HOST = 2, VEN = 3, TYPE = 4, PING = 5, OPEN = 6, TAG = 7;

    private static final int GREEN = 0xFF00FF41, PANEL = 0xFF06200A;
    private static final String[][] SERVICES = {
            {"21", "FTP"}, {"22", "SSH"}, {"23", "Telnet"}, {"25", "SMTP"}, {"53", "DNS"},
            {"80", "HTTP"}, {"110", "POP3"}, {"111", "RPC"}, {"135", "MS-RPC"},
            {"139", "NetBIOS"}, {"143", "IMAP"}, {"443", "HTTPS"}, {"445", "SMB file sharing"},
            {"515", "Printer LPD"}, {"548", "Apple file sharing"}, {"554", "Camera stream RTSP"},
            {"631", "Printer IPP"}, {"993", "IMAPS"}, {"1723", "VPN PPTP"}, {"1883", "MQTT smart home"},
            {"3306", "MySQL"}, {"3389", "Remote Desktop"}, {"5000", "UPnP / NAS web"},
            {"5432", "PostgreSQL"}, {"5555", "Android ADB"}, {"5900", "VNC screen share"},
            {"6379", "Redis"}, {"7000", "AirPlay"}, {"8000", "Web (alt)"}, {"8008", "Chromecast"},
            {"8009", "Chromecast"}, {"8080", "Web (alt)"}, {"8443", "HTTPS (alt)"},
            {"8888", "Web (alt)"}, {"9000", "Web / media"}, {"9100", "Printer RAW"},
            {"32400", "Plex media"}, {"62078", "iPhone sync"}};

    private final Handler ui = new Handler(Looper.getMainLooper());
    private volatile int mode = 0;
    private volatile boolean hunting = false;
    private volatile boolean typing = true;
    private Button btnHunt, btnNet;
    private TextView info;
    private Button btnNearby, btnDevices, btnShare;
    private ArrayAdapter<String> adapter;

    private final List<String[]> devices = new ArrayList<>();
    private final Map<String, String> vendorCache = new HashMap<>();
    private volatile String curHeader = "";
    private volatile String lastReport = "";
    private volatile boolean busy = false;
    private int pending = 0;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        float dp = getResources().getDisplayMetrics().density;
        int pad = (int) (8 * dp);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.BLACK);
        root.setPadding(pad, pad, pad, pad);

        root.addView(new MatrixView(this), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, (int) (70 * dp)));

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        btnNearby = makeButton("NEARBY", 1);
        btnDevices = makeButton("DEVICES", 2);
        btnShare = makeButton("SHARE", 3);
        row.addView(btnNearby, btnParams());
        row.addView(btnDevices, btnParams());
        row.addView(btnShare, btnParams());
        root.addView(row);

        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        btnHunt = makeButton("HUNT ROUTER", 4);
        btnNet = makeButton("NET INFO", 5);
        row2.addView(btnHunt, btnParams());
        row2.addView(btnNet, btnParams());
        root.addView(row2);

        info = new TextView(this);
        info.setTextSize(12);
        info.setTextColor(GREEN);
        info.setTypeface(Typeface.MONOSPACE);
        info.setPadding(0, pad, 0, pad);
        root.addView(info);

        ListView list = new ListView(this);
        list.setDivider(new ColorDrawable(0xFF004D00));
        list.setDividerHeight(1);
        adapter = new ArrayAdapter<String>(this, android.R.layout.simple_list_item_1,
                new ArrayList<String>()) {
            @Override
            public View getView(int pos, View convert, ViewGroup parent) {
                TextView t = (TextView) super.getView(pos, convert, parent);
                t.setTextSize(12);
                t.setTextColor(GREEN);
                t.setTypeface(Typeface.MONOSPACE);
                return t;
            }
        };
        list.setAdapter(adapter);
        list.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override
            public void onItemClick(AdapterView<?> p, View v, int pos, long id) {
                if (mode == 2 && !busy && pos < devices.size()) {
                    deepScan(devices.get(pos)[IP]);
                }
            }
        });
        root.addView(list, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);

        typeBanner("root@wifi-scanner:~# ./start\n"
                + "[+] modules loaded: nearby, devices, hunter, netinfo\n"
                + "[+] tip: tap a device after DEVICES for a deep port scan\n"
                + "[!] use only on networks you own or may test\n");
    }

    private LinearLayout.LayoutParams btnParams() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        int m = (int) (2 * getResources().getDisplayMetrics().density);
        lp.setMargins(m, m, m, m);
        return lp;
    }

    private void typeBanner(final String text) {
        typing = true;
        final int[] i = {0};
        ui.post(new Runnable() {
            @Override
            public void run() {
                if (!typing) return;
                if (i[0] <= text.length()) {
                    info.setText(text.substring(0, i[0]) + "_");
                    i[0]++;
                    ui.postDelayed(this, 14);
                } else {
                    info.setText(text);
                }
            }
        });
    }

    private Button makeButton(String text, final int action) {
        Button bt = new Button(this);
        bt.setText(text);
        bt.setTextSize(11);
        bt.setTextColor(GREEN);
        bt.setBackgroundColor(PANEL);
        bt.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                onAction(action);
            }
        });
        return bt;
    }

    static class MatrixView extends View {
        private final Paint p = new Paint();
        private final java.util.Random rnd = new java.util.Random();
        private int[] drops;
        private final float size;
        private final Runnable tick = new Runnable() {
            @Override
            public void run() {
                invalidate();
                postDelayed(this, 70);
            }
        };

        MatrixView(Context c) {
            super(c);
            size = 12 * c.getResources().getDisplayMetrics().density;
            p.setTypeface(Typeface.MONOSPACE);
            p.setTextSize(size);
            p.setAntiAlias(true);
        }

        @Override
        protected void onSizeChanged(int w, int h, int ow, int oh) {
            drops = new int[(int) (w / size) + 1];
            for (int i = 0; i < drops.length; i++) drops[i] = -rnd.nextInt(20);
        }

        @Override
        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            post(tick);
        }

        @Override
        protected void onDetachedFromWindow() {
            removeCallbacks(tick);
            super.onDetachedFromWindow();
        }

        @Override
        protected void onDraw(Canvas cv) {
            cv.drawColor(Color.BLACK);
            if (drops == null) return;
            int rows = (int) (getHeight() / size) + 1;
            String chars = "01ABCDEF$#%&@*<>";
            for (int c = 0; c < drops.length; c++) {
                for (int t = 0; t < 10; t++) {
                    int row = drops[c] - t;
                    if (row < 0 || row >= rows) continue;
                    p.setColor(t == 0 ? Color.WHITE : Color.argb(Math.max(30, 255 - t * 26), 0, 255, 65));
                    cv.drawText(String.valueOf(chars.charAt(rnd.nextInt(chars.length()))),
                            c * size, (row + 1) * size, p);
                }
                drops[c]++;
                if (drops[c] - 10 > rows) drops[c] = -rnd.nextInt(15);
            }
        }
    }

    private void onAction(int action) {
        if (action == 3) {
            share();
            return;
        }
        if (hunting) {
            hunting = false;
            setInfo("> hunter stopped. Press a button to continue.");
            return;
        }
        if (Build.VERSION.SDK_INT >= 23
                && checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                != PackageManager.PERMISSION_GRANTED) {
            pending = action;
            requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION}, 1);
            return;
        }
        run(action);
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] res) {
        if (pending != 0) {
            int a = pending;
            pending = 0;
            run(a);
        }
    }

    private void share() {
        if (lastReport.isEmpty()) {
            setInfo("Nothing to share yet. Run a scan first.");
            return;
        }
        Intent i = new Intent(Intent.ACTION_SEND);
        i.setType("text/plain");
        i.putExtra(Intent.EXTRA_TEXT, lastReport);
        startActivity(Intent.createChooser(i, "Share scan result"));
    }

    private void run(final int action) {
        if (busy) return;
        busy = true;
        setButtons(false);
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    mode = action;
                    if (action == 1) nearby();
                    else if (action == 2) devicesScan();
                    else if (action == 4) hunt();
                    else netInfo();
                } catch (Exception e) {
                    setInfo("Error: " + e);
                } finally {
                    busy = false;
                    setButtons(true);
                }
            }
        }).start();
    }

    private void setButtons(final boolean on) {
        ui.post(new Runnable() {
            @Override
            public void run() {
                btnNearby.setEnabled(on);
                btnDevices.setEnabled(on);
                btnNet.setEnabled(on);
                btnHunt.setEnabled(on || hunting);
                btnNearby.setAlpha(on ? 1f : 0.4f);
                btnDevices.setAlpha(on ? 1f : 0.4f);
                btnNet.setAlpha(on ? 1f : 0.4f);
                btnHunt.setText(hunting ? "STOP HUNT" : "HUNT ROUTER");
            }
        });
    }

    private void setInfo(final String s) {
        typing = false;
        ui.post(new Runnable() {
            @Override
            public void run() {
                info.setText(s);
            }
        });
    }

    private void setItems(final List<String> items) {
        ui.post(new Runnable() {
            @Override
            public void run() {
                adapter.clear();
                adapter.addAll(items);
                adapter.notifyDataSetChanged();
            }
        });
    }

    // ------------------------------------------------------------------
    // NEARBY NETWORKS
    // ------------------------------------------------------------------
    private void nearby() throws Exception {
        setItems(new ArrayList<String>());
        WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        if (!wm.isWifiEnabled()) {
            setInfo("Wi-Fi is switched off. Turn it on and try again.");
            return;
        }
        LocationManager lm = (LocationManager) getSystemService(Context.LOCATION_SERVICE);
        boolean locOn = lm.isProviderEnabled(LocationManager.GPS_PROVIDER)
                || lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER);
        setInfo("Scanning nearby networks..." + (locOn ? ""
                : "\nTIP: switch ON Location in phone settings, Android needs it for this."));

        final CountDownLatch latch = new CountDownLatch(1);
        BroadcastReceiver rc = new BroadcastReceiver() {
            @Override
            public void onReceive(Context c, Intent i) {
                latch.countDown();
            }
        };
        registerReceiver(rc, new IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION));
        try {
            wm.startScan();
            latch.await(10, TimeUnit.SECONDS);
        } finally {
            try {
                unregisterReceiver(rc);
            } catch (Exception ignored) {
            }
        }

        List<ScanResult> raw = wm.getScanResults();
        if (raw == null || raw.isEmpty()) {
            setInfo("No networks found. Make sure Location is ON and permission is allowed.");
            return;
        }
        List<ScanResult> res = new ArrayList<>(raw);
        Collections.sort(res, new java.util.Comparator<ScanResult>() {
            @Override
            public int compare(ScanResult a, ScanResult b) {
                return b.level - a.level;
            }
        });

        WifiInfo cur = wm.getConnectionInfo();
        String curBssid = cur != null ? cur.getBSSID() : null;

        // rows: {title, bssid, details, security, vendor}
        final List<String[]> nets = new ArrayList<>();
        int open = 0;
        Map<Integer, Integer> chanCount = new TreeMap<>();
        for (ScanResult s : res) {
            String name = (s.SSID == null || s.SSID.isEmpty()) ? "(hidden network)" : s.SSID;
            boolean me = curBssid != null && curBssid.equalsIgnoreCase(s.BSSID);
            int ch = channel(s.frequency);
            String band = s.frequency >= 4900 ? "5GHz" : "2.4GHz";
            String details = String.format(Locale.US, "%d dBm (%s)  ~%.0f m  ch %d  %s  %s MHz wide",
                    s.level, quality(s.level), dist(s.level, s.frequency), ch, band,
                    width(s.channelWidth));
            String sec = security(s.capabilities);
            if (sec.startsWith("OPEN")) open++;
            if (s.frequency < 4900) {
                Integer c = chanCount.get(ch);
                chanCount.put(ch, c == null ? 1 : c + 1);
            }
            nets.add(new String[]{name + (me ? "   <== CONNECTED" : ""),
                    s.BSSID == null ? "" : s.BSSID.toUpperCase(Locale.US), details, sec, ""});
        }
        int bestCh = 0, bestN = 0;
        for (Map.Entry<Integer, Integer> e : chanCount.entrySet()) {
            if (e.getValue() > bestN) {
                bestN = e.getValue();
                bestCh = e.getKey();
            }
        }
        String header = "[+] Networks found: " + nets.size() + "   Open (no password): " + open
                + (bestN > 0 ? "\nBusiest 2.4GHz channel: " + bestCh + " (" + bestN + " networks)" : "")
                + "\nDistance is a rough guess from signal strength.";
        curHeader = header;
        showNets(nets);
        setInfo(header);

        // vendor lookup for the strongest 12 networks
        int done = 0;
        for (String[] n : nets) {
            if (done >= 12) break;
            if (n[1].isEmpty() || isRandom(n[1])) continue;
            n[4] = vendor(n[1]);
            done++;
            showNets(nets);
            Thread.sleep(1100);
        }
    }

    private void showNets(List<String[]> nets) {
        List<String> out = new ArrayList<>();
        StringBuilder rep = new StringBuilder(curHeader).append("\n\n");
        for (String[] n : nets) {
            String row = n[0] + "\n" + n[1] + (n[4].isEmpty() ? "" : "  " + n[4])
                    + "\n" + n[2] + "\n" + n[3];
            out.add(row);
            rep.append(row).append("\n\n");
        }
        lastReport = rep.toString();
        setItems(out);
    }

    // ------------------------------------------------------------------
    // DEVICES ON MY NETWORK
    // ------------------------------------------------------------------
    private void devicesScan() throws Exception {
        devices.clear();
        showDevices();
        WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        WifiInfo wi = wm.getConnectionInfo();
        DhcpInfo dh = wm.getDhcpInfo();
        if (wi == null || wi.getIpAddress() == 0) {
            setInfo("Not connected to Wi-Fi. Connect to a network first, then press DEVICES.");
            return;
        }
        final String myIp = intToIp(wi.getIpAddress());
        final String gateway = dh != null ? intToIp(dh.gateway) : "";
        final String base = myIp.substring(0, myIp.lastIndexOf('.') + 1);

        int rssi = wi.getRssi();
        int freq = wi.getFrequency() > 0 ? wi.getFrequency() : 2437;
        String ssid = wi.getSSID() == null ? "?" : wi.getSSID().replace("\"", "");
        StringBuilder h = new StringBuilder();
        h.append(String.format(Locale.US, "Network: %s\nRouter MAC: %s\n", ssid, wi.getBSSID()));
        h.append(String.format(Locale.US, "Signal: %d dBm (%s)  ch %d  %d MHz  speed %d Mbps\n",
                rssi, quality(rssi), channel(freq), freq, wi.getLinkSpeed()));
        h.append(String.format(Locale.US, "Distance to router: ~%.1f m (rough)\n", dist(rssi, freq)));
        h.append("My IP: ").append(myIp);
        if (dh != null) {
            h.append("  Router IP: ").append(gateway)
                    .append("\nMask: ").append(intToIp(dh.netmask))
                    .append("  DNS: ").append(intToIp(dh.dns1))
                    .append("\nIP lease: ").append(dh.leaseDuration / 60).append(" min");
        }
        h.append("\n");
        final String head = h.toString();
        curHeader = head;
        setInfo(head + "> starting sweep of " + base + "0/24 ...");

        // 1) wake every address so it appears in the ARP table
        ExecutorService ex = Executors.newFixedThreadPool(64);
        final AtomicInteger doneCount = new AtomicInteger();
        for (int i = 1; i <= 254; i++) {
            final String ip = base + i;
            ex.submit(new Runnable() {
                @Override
                public void run() {
                    int n = doneCount.incrementAndGet();
                    if (n % 8 == 0) {
                        setInfo(head + "> probing " + ip + "  [" + n + "/254]");
                    }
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

        // 2) ARP table
        TreeMap<Integer, String[]> found = new TreeMap<>();
        try {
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
                found.put(last, new String[]{ip, mac, "...", "...", "...", "...", "...", tag});
            }
            r.close();
        } catch (Exception e) {
            // blocked on Android 10+
        }
        int myLast = Integer.parseInt(myIp.substring(myIp.lastIndexOf('.') + 1));
        found.put(myLast, new String[]{myIp, "(this phone)", "-", "-", "This phone", "-", "-", "This phone"});
        devices.addAll(found.values());
        if (devices.size() <= 1) {
            setInfo(head + "No other devices visible. Newer Android versions (10+) block this scan.");
        } else {
            setInfo(head + "Devices found: " + devices.size() + "  (checking details...)");
        }
        showDevices();

        // 3) details for every device: name, ping, open ports (in parallel)
        ExecutorService pool = Executors.newFixedThreadPool(32);
        List<Future<String[]>> futures = new ArrayList<>();
        for (final String[] d : devices) {
            futures.add(pool.submit(new java.util.concurrent.Callable<String[]>() {
                @Override
                public String[] call() {
                    return inspect(d[IP]);
                }
            }));
        }
        pool.shutdown();
        pool.awaitTermination(45, TimeUnit.SECONDS);
        for (int i = 0; i < devices.size(); i++) {
            String[] d = devices.get(i);
            if (d[TAG].equals("This phone")) continue;
            String[] r = {"-", "-", ""};
            Future<String[]> f = futures.get(i);
            if (f.isDone()) {
                try {
                    r = f.get();
                } catch (Exception ignored) {
                }
            }
            d[HOST] = r[0];
            d[PING] = r[1];
            d[OPEN] = r[2];
            d[TYPE] = guessType(d);
        }
        pool.shutdownNow();
        setInfo(head + "Devices found: " + devices.size() + "  (looking up makers...)");
        showDevices();

        // 4) manufacturer lookup (online, one per second)
        for (String[] d : devices) {
            if (d[MAC].startsWith("(")) continue;
            d[VEN] = vendor(d[MAC]);
            d[TYPE] = guessType(d);
            showDevices();
            Thread.sleep(1100);
        }
        setInfo(head + "Devices found: " + devices.size() + "  (done)");
    }

    private String[] inspect(String ip) {
        String host = "-", ping = "-";
        StringBuilder ports = new StringBuilder();
        try {
            InetAddress a = InetAddress.getByName(ip);
            long t = System.nanoTime();
            boolean ok = a.isReachable(500);
            long ms = (System.nanoTime() - t) / 1000000L;
            if (ok) ping = ms + " ms";
            for (int p : PORTS) {
                try {
                    Socket s = new Socket();
                    s.connect(new InetSocketAddress(ip, p), 250);
                    s.close();
                    if (ports.length() > 0) ports.append(",");
                    ports.append(p);
                } catch (Exception ignored) {
                }
            }
            String hn = a.getCanonicalHostName();
            if (hn != null && !hn.equals(ip)) host = hn;
        } catch (Exception ignored) {
        }
        return new String[]{host, ping, ports.toString()};
    }

    private void showDevices() {
        List<String> out = new ArrayList<>();
        StringBuilder rep = new StringBuilder(curHeader).append("\n");
        for (String[] d : devices) {
            String tag = d[TAG].isEmpty() ? "" : "  [" + d[TAG] + "]";
            StringBuilder s = new StringBuilder();
            s.append(d[IP]).append(tag).append("\n").append(d[MAC]);
            if (!d[HOST].equals("-") && !d[HOST].equals("...")) s.append("\nName: ").append(d[HOST]);
            if (!d[VEN].equals("-")) s.append("\nMaker: ").append(d[VEN]);
            s.append("\nType: ").append(d[TYPE]);
            if (!d[PING].equals("-")) s.append("\nPing: ").append(d[PING]);
            if (!d[OPEN].isEmpty() && !d[OPEN].equals("-") && !d[OPEN].equals("..."))
                s.append("   Open ports: ").append(d[OPEN]);
            out.add(s.toString());
            rep.append("\n").append(s).append("\n");
        }
        lastReport = rep.toString();
        setItems(out);
    }

    private String guessType(String[] d) {
        String tag = d[TAG];
        if (tag.equals("Router")) return "Router / gateway";
        if (tag.equals("This phone")) return "This phone";
        String h = d[HOST].toLowerCase(Locale.US);
        String v = d[VEN].toLowerCase(Locale.US);
        String p = "," + d[OPEN] + ",";
        if (p.contains(",62078,")) return "Apple iPhone / iPad";
        if (p.contains(",554,")) return "IP camera / DVR";
        if (p.contains(",9100,") || p.contains(",631,")) return "Printer";
        if (p.contains(",8008,") || p.contains(",8009,")) return "Chromecast / Google TV";
        if (p.contains(",7000,")) return "Apple TV / AirPlay";
        if (p.contains(",5555,")) return "Android (debug port open)";
        if (h.contains("iphone") || h.contains("ipad")) return "Apple iPhone / iPad";
        if (v.contains("apple")) return "Apple device";
        if (v.contains("raspberry")) return "Raspberry Pi";
        if (v.contains("espressif")) return "Smart-home / IoT device";
        if (v.contains("samsung") || v.contains("huawei") || v.contains("xiaomi")
                || v.contains("oppo") || v.contains("oneplus") || v.contains("motorola")
                || h.contains("android") || h.contains("galaxy"))
            return "Android phone / tablet / TV";
        if (v.contains("amazon")) return "Amazon Echo / Fire device";
        if (v.contains("sony") || v.contains("lg elec")) return "TV / game console?";
        if (v.contains("tp-link") || v.contains("netgear") || v.contains("d-link")
                || v.contains("zyxel") || v.contains("asustek"))
            return "Network device / extender";
        if (p.contains(",445,") || p.contains(",139,")) return "Windows PC / NAS";
        if (p.contains(",22,")) return "Linux / server / NAS";
        if (isRandom(d[MAC])) return "Phone / tablet (private MAC)";
        if (p.contains(",80,") || p.contains(",443,") || p.contains(",8080,"))
            return "Device with web page (IoT / TV)";
        return "Unknown";
    }

    // ------------------------------------------------------------------
    // DEEP PORT SCAN (tap a device)
    // ------------------------------------------------------------------
    private void deepScan(final String ip) {
        if (busy) return;
        busy = true;
        setButtons(false);
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    setInfo("> deep scanning " + ip + " ...");
                    final Map<Integer, String> open =
                            Collections.synchronizedMap(new TreeMap<Integer, String>());
                    ExecutorService pool = Executors.newFixedThreadPool(40);
                    for (final String[] sv : SERVICES) {
                        pool.submit(new Runnable() {
                            @Override
                            public void run() {
                                try {
                                    Socket s = new Socket();
                                    s.connect(new InetSocketAddress(ip, Integer.parseInt(sv[0])), 400);
                                    s.close();
                                    open.put(Integer.parseInt(sv[0]), sv[1]);
                                } catch (Exception ignored) {
                                }
                            }
                        });
                    }
                    pool.shutdown();
                    pool.awaitTermination(30, TimeUnit.SECONDS);
                    StringBuilder m = new StringBuilder();
                    synchronized (open) {
                        for (Map.Entry<Integer, String> e : open.entrySet()) {
                            m.append(e.getKey()).append("/tcp  OPEN  ").append(e.getValue()).append("\n");
                        }
                    }
                    if (m.length() == 0) m.append("No common ports open.\n");
                    m.append("\nChecked ").append(SERVICES.length).append(" common ports.");
                    final String msg = m.toString();
                    setInfo("> deep scan of " + ip + " finished: " + open.size() + " open port(s)");
                    ui.post(new Runnable() {
                        @Override
                        public void run() {
                            new AlertDialog.Builder(MainActivity.this)
                                    .setTitle("Deep scan " + ip)
                                    .setMessage(msg)
                                    .setPositiveButton("OK", null)
                                    .show();
                        }
                    });
                } catch (Exception e) {
                    setInfo("Error: " + e);
                } finally {
                    busy = false;
                    setButtons(true);
                }
            }
        }).start();
    }

    // ------------------------------------------------------------------
    // ROUTER HUNTER (live signal meter)
    // ------------------------------------------------------------------
    private void hunt() throws Exception {
        WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        hunting = true;
        setButtons(false);
        final List<String> hist = new ArrayList<>();
        double prev = Double.NaN;
        double smooth = Double.NaN;
        java.text.SimpleDateFormat fmt = new java.text.SimpleDateFormat("HH:mm:ss", Locale.US);
        while (hunting) {
            WifiInfo wi = wm.getConnectionInfo();
            if (wi == null || wi.getNetworkId() == -1) {
                setInfo("> not connected to Wi-Fi. Connect first.");
                break;
            }
            int rssi = wi.getRssi();
            int freq = wi.getFrequency() > 0 ? wi.getFrequency() : 2437;
            smooth = Double.isNaN(smooth) ? rssi : smooth * 0.5 + rssi * 0.5;
            int n = (int) Math.max(0, Math.min(30, (smooth + 100) / 2));
            StringBuilder bar = new StringBuilder("[");
            for (int i = 0; i < 30; i++) bar.append(i < n ? '#' : '-');
            bar.append("]");
            String trend = "...";
            if (!Double.isNaN(prev)) {
                if (smooth - prev > 1.0) trend = "WARMER  (getting closer)";
                else if (prev - smooth > 1.0) trend = "COLDER  (moving away)";
                else trend = "steady";
            }
            prev = smooth;
            String ssid = wi.getSSID() == null ? "?" : wi.getSSID().replace("\"", "");
            setInfo(String.format(Locale.US,
                    "> ROUTER HUNTER (press STOP HUNT to end)\nTarget: %s\nSignal: %d dBm  ~%.1f m\n%s\nTrend : %s",
                    ssid, rssi, dist(rssi, freq), bar, trend));
            hist.add(0, String.format(Locale.US, "%s   %d dBm   ~%.1f m   %s",
                    fmt.format(new java.util.Date()), rssi, dist(rssi, freq), trend));
            if (hist.size() > 40) hist.remove(hist.size() - 1);
            setItems(new ArrayList<>(hist));
            lastReport = "ROUTER HUNTER log\n" + android.text.TextUtils.join("\n", hist);
            Thread.sleep(800);
        }
        hunting = false;
    }

    // ------------------------------------------------------------------
    // INTERNET INFO
    // ------------------------------------------------------------------
    private void netInfo() throws Exception {
        setItems(new ArrayList<String>());
        setInfo("> contacting the internet ...");
        List<String> out = new ArrayList<>();

        StringBuilder id = new StringBuilder("[ PUBLIC IDENTITY ]\n");
        try {
            JSONObject o = new JSONObject(httpGet("https://ipinfo.io/json"));
            id.append("Public IP : ").append(o.optString("ip", "?")).append("\n");
            id.append("Provider  : ").append(o.optString("org", "?")).append("\n");
            id.append("Location  : ").append(o.optString("city", "?")).append(", ")
                    .append(o.optString("region", "?")).append(", ")
                    .append(o.optString("country", "?")).append("\n");
            id.append("Timezone  : ").append(o.optString("timezone", "?")).append("\n");
            id.append("(location is approximate, from your internet provider)");
        } catch (Exception e) {
            id.append("Could not reach the internet.");
        }
        out.add(id.toString());
        setItems(new ArrayList<>(out));

        StringBuilder lat = new StringBuilder("[ LATENCY ]\n");
        lat.append("Google DNS 8.8.8.8     : ").append(tcpPing("8.8.8.8", 53)).append("\n");
        lat.append("Cloudflare 1.1.1.1     : ").append(tcpPing("1.1.1.1", 53)).append("\n");
        long t = System.nanoTime();
        String dns;
        try {
            InetAddress.getByName("www.google.com");
            dns = ((System.nanoTime() - t) / 1000000L) + " ms";
        } catch (Exception e) {
            dns = "failed";
        }
        lat.append("DNS lookup google.com  : ").append(dns);
        out.add(lat.toString());

        WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        WifiInfo wi = wm.getConnectionInfo();
        if (wi != null && wi.getNetworkId() != -1) {
            out.add(String.format(Locale.US,
                    "[ WI-FI LINK ]\nSpeed: %d Mbps   Signal: %d dBm (%s)\nBand: %d MHz  channel %d",
                    wi.getLinkSpeed(), wi.getRssi(), quality(wi.getRssi()),
                    wi.getFrequency(), channel(wi.getFrequency())));
        }
        StringBuilder rep = new StringBuilder();
        for (String o : out) rep.append(o).append("\n\n");
        lastReport = rep.toString();
        setItems(out);
        setInfo("[+] net info done");
    }

    private static String tcpPing(String host, int port) {
        try {
            long t = System.nanoTime();
            Socket s = new Socket();
            s.connect(new InetSocketAddress(host, port), 2000);
            s.close();
            return ((System.nanoTime() - t) / 1000000L) + " ms";
        } catch (Exception e) {
            return "no reply";
        }
    }

    private static String httpGet(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(5000);
        c.setReadTimeout(5000);
        c.setRequestProperty("User-Agent", "wifiscan");
        BufferedReader br = new BufferedReader(new InputStreamReader(c.getInputStream()));
        StringBuilder sb = new StringBuilder();
        String l;
        while ((l = br.readLine()) != null) sb.append(l);
        br.close();
        return sb.toString();
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------
    private static boolean isRandom(String mac) {
        try {
            return (Integer.parseInt(mac.substring(1, 2), 16) & 2) != 0;
        } catch (Exception e) {
            return false;
        }
    }

    private String vendor(String mac) {
        if (isRandom(mac)) return "Private/random MAC (modern phone)";
        String key = mac.substring(0, 8);
        synchronized (vendorCache) {
            String c = vendorCache.get(key);
            if (c != null) return c;
        }
        String result = "unknown";
        try {
            HttpURLConnection c = (HttpURLConnection)
                    new URL("https://api.macvendors.com/" + key).openConnection();
            c.setConnectTimeout(4000);
            c.setReadTimeout(4000);
            if (c.getResponseCode() == 200) {
                BufferedReader br = new BufferedReader(new InputStreamReader(c.getInputStream()));
                String v = br.readLine();
                br.close();
                if (v != null) result = v;
            }
        } catch (Exception ignored) {
        }
        synchronized (vendorCache) {
            vendorCache.put(key, result);
        }
        return result;
    }

    private static int channel(int f) {
        if (f == 2484) return 14;
        if (f >= 2412 && f < 2484) return (f - 2412) / 5 + 1;
        if (f >= 5000 && f < 5900) return (f - 5000) / 5;
        return 0;
    }

    private static String width(int w) {
        switch (w) {
            case 0: return "20";
            case 1: return "40";
            case 2: return "80";
            case 3: return "160";
            case 4: return "80+80";
            default: return "?";
        }
    }

    private static double dist(int rssi, int freq) {
        return Math.pow(10, (27.55 - 20 * Math.log10(freq) + Math.abs(rssi)) / 20.0);
    }

    private static String quality(int rssi) {
        if (rssi >= -55) return "excellent";
        if (rssi >= -67) return "good";
        if (rssi >= -77) return "fair";
        return "weak";
    }

    private static String security(String c) {
        if (c == null) c = "";
        StringBuilder s = new StringBuilder();
        if (c.contains("SAE") || c.contains("WPA3")) s.append("WPA3 ");
        if (c.contains("WPA2") || c.contains("RSN")) s.append("WPA2 ");
        else if (c.contains("WPA")) s.append("WPA (old) ");
        if (c.contains("WEP")) s.append("WEP (very weak!) ");
        if (c.contains("EAP")) s.append("Enterprise ");
        if (c.contains("WPS")) s.append("+WPS ");
        if (s.length() == 0) return "OPEN (no password!)";
        return s.toString().trim();
    }

    private static String intToIp(int ip) {
        return (ip & 0xFF) + "." + ((ip >> 8) & 0xFF) + "." + ((ip >> 16) & 0xFF) + "."
                + ((ip >> 24) & 0xFF);
    }
}

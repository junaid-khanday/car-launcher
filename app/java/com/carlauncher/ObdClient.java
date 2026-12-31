package com.carlauncher;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothSocket;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import java.io.Closeable;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Read-only ELM327 OBD-II client over Wi-Fi or classic Bluetooth SPP (v1.5 / v2.1 compatible).
 * Never sends control commands that modify the vehicle.
 */
final class ObdClient {
    static final class Snapshot {
        float rpm = Float.NaN, coolant = Float.NaN, volts = Float.NaN,
                load = Float.NaN, speed = Float.NaN, fuelLph = Float.NaN,
                fuelPct = Float.NaN;
        double odoKm = Double.NaN;
        long timestampMs = 0L;
        int kmplEstimate = -1;
        final List<String> codes = new ArrayList<>();
        String error = "";
    }

    private static final UUID SPP = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB");
    private static final long FAST_POLL_MS = 350;
    private static volatile ObdClient instance;

    private final Context c;
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile Snapshot latest = new Snapshot();
    private volatile boolean running, connected;
    private volatile String status = "Not connected";
    private Thread worker;
    private Closeable transport;
    private InputStream in;
    private OutputStream out;
    private final Map<String, Integer> noDataCounts = new HashMap<>();
    private final Set<String> unsupported = new HashSet<>();

    private ObdClient(Context c) { this.c = c.getApplicationContext(); }

    static boolean live() { return connected(); }
    static boolean connected() { ObdClient o = instance; return o != null && o.connected; }
    static String status() { ObdClient o = instance; return o == null ? "Not connected" : o.status; }
    static Snapshot snapshot() {
        ObdClient o = instance;
        return o == null ? new Snapshot() : o.latest;
    }

    static void start(Context c) {
        String plug = Prefs.str(c, Prefs.OBD_PLUG, "");
        if (plug.isEmpty()) plug = autoDetectPlug(c);
        if (plug.isEmpty()) { stop(); return; }
        ObdClient o = instance;
        if (o != null && o.running && o.plug().equals(plug)) return;
        stop();
        o = new ObdClient(c);
        instance = o;
        o.launch();
    }

    private static String autoDetectPlug(Context c) {
        try {
            BluetoothAdapter ba = BluetoothAdapter.getDefaultAdapter();
            if (ba == null) return "";
            for (BluetoothDevice d : ba.getBondedDevices()) {
                String n = d.getName();
                if (n == null) continue;
                String lo = n.toLowerCase(Locale.US);
                if (lo.contains("obd") || lo.contains("elm") || lo.contains("v-link")
                        || lo.contains("vlink") || lo.contains("konnwei") || lo.contains("veepeak")
                        || lo.contains("carista") || lo.contains("bafx") || lo.contains("ios-vlink")) {
                    String plug = "bt:" + d.getAddress();
                    Prefs.setStr(c, Prefs.OBD_PLUG, plug);
                    return plug;
                }
            }
        } catch (Exception ignored) {}
        return "";
    }

    static void stop() {
        ObdClient o = instance;
        instance = null;
        if (o != null) o.close();
    }

    static List<String> pairedBluetoothPlugs() {
        List<String> out = new ArrayList<>();
        try {
            BluetoothAdapter ba = BluetoothAdapter.getDefaultAdapter();
            if (ba == null) return out;
            for (BluetoothDevice d : ba.getBondedDevices()) out.add(d.getName() + "|" + d.getAddress());
        } catch (Exception ignored) {
        }
        return out;
    }

    private String plug() { return Prefs.str(c, Prefs.OBD_PLUG, ""); }

    private void launch() {
        running = true;
        worker = new Thread(new Runnable() {
            @Override public void run() {
                long retry = 6000;
                while (running) {
                    try {
                        noDataCounts.clear();
                        unsupported.clear();
                        connect(plug());
                        status = "Connected";
                        connected = true;
                        retry = 6000;
                        int cycle = 0;
                        Snapshot acc = new Snapshot();
                        while (running) {
                            acc = readCycle(acc, cycle == 0 || (cycle % 9 == 0));
                            latest = acc;
                            TripTracker.shared(c).onObdSnapshot(acc);
                            if (cycle % 2 == 0) notifyUi();
                            cycle++;
                            Thread.sleep(FAST_POLL_MS);
                        }
                    } catch (Exception e) {
                        connected = false;
                        status = e.getMessage() == null ? "Connection failed" : e.getMessage();
                        closeStream();
                        try { Thread.sleep(retry); } catch (InterruptedException ignored) { break; }
                        retry = Math.min(30000, retry * 2);
                    }
                }
                connected = false;
                status = "Stopped";
            }
        }, "obd");
        worker.setDaemon(true);
        worker.start();
    }

    private void notifyUi() {
        main.post(new Runnable() { @Override public void run() {
            c.sendBroadcast(new android.content.Intent("com.carlauncher.OBD_UPDATE"));
        }});
    }

    private void connect(String plug) throws Exception {
        if (plug.startsWith("wifi:")) {
            String host = plug.substring(5);
            String ip = host, port = "35000";
            int colon = host.lastIndexOf(':');
            if (colon > 0) { ip = host.substring(0, colon); port = host.substring(colon + 1); }
            Socket s = new Socket();
            s.connect(new InetSocketAddress(ip, Integer.parseInt(port)), 4000);
            s.setSoTimeout(3000);
            transport = s;
            in = s.getInputStream();
            out = s.getOutputStream();
        } else if (plug.startsWith("bt:")) {
            String mac = plug.substring(3);
            BluetoothAdapter ba = BluetoothAdapter.getDefaultAdapter();
            if (ba == null) throw new IllegalStateException("No Bluetooth adapter");
            BluetoothDevice dev = ba.getRemoteDevice(mac);
            ba.cancelDiscovery();
            BluetoothSocket bs;
            try {
                bs = dev.createRfcommSocketToServiceRecord(SPP);
                bs.connect();
            } catch (Exception primary) {
                // Fallback for ELM327 v1.5 clones / Android car head units that fail UUID SDP lookup
                bs = (BluetoothSocket) dev.getClass()
                        .getMethod("createRfcommSocket", int.class)
                        .invoke(dev, 1);
                bs.connect();
            }
            transport = bs;
            in = bs.getInputStream();
            out = bs.getOutputStream();
        } else {
            throw new IllegalStateException("Unsupported OBD plug");
        }
        ask("ATZ", 1800);
        ask("ATE0", 800);
        ask("ATL0", 800);
        ask("ATS0", 800);
        ask("ATH0", 800);
        ask("ATSP0", 1000); // automatic protocol detection
        ask("0100", 3500);  // wake/init ECU bus once
    }

    private Snapshot readCycle(Snapshot prev, boolean slow) {
        Snapshot s = new Snapshot();
        s.rpm = prev.rpm;
        s.coolant = prev.coolant;
        s.volts = prev.volts;
        s.load = prev.load;
        s.speed = prev.speed;
        s.fuelLph = prev.fuelLph;
        s.fuelPct = prev.fuelPct;
        s.odoKm = prev.odoKm;
        s.kmplEstimate = prev.kmplEstimate;
        s.codes.addAll(prev.codes);
        try {
            // Fast PIDs: Speed + RPM for live cluster needle & gear indicator
            String c = cleanAsk("010D");
            if (c.startsWith("410D") && c.length() >= 6) s.speed = b(c, 4);
            c = cleanAsk("010C");
            if (c.startsWith("410C") && c.length() >= 8) s.rpm = w(c, 4) / 4f;

            if (slow) {
                c = cleanAsk("0105");
                if (c.startsWith("4105") && c.length() >= 6) s.coolant = b(c, 4) - 40;

                c = cleanAsk("0104");
                if (c.startsWith("4104") && c.length() >= 6) s.load = b(c, 4) * 100f / 255f;

                c = cleanAsk("012F");
                if (c.startsWith("412F") && c.length() >= 6) s.fuelPct = b(c, 4) * 100f / 255f;

                c = cleanAsk("01A6");
                if (c.startsWith("41A6") && c.length() >= 12) s.odoKm = dw(c, 4) * 0.1d;

                c = cleanAsk("0142");
                if (c.startsWith("4142") && c.length() >= 8) {
                    s.volts = w(c, 4) / 1000f;
                } else {
                    float rv = parseAtRv(ask("ATRV", 900));
                    if (!Float.isNaN(rv)) s.volts = rv;
                }

                c = cleanAsk("015E");
                if (c.startsWith("415E") && c.length() >= 8) {
                    s.fuelLph = w(c, 4) / 20f;
                } else {
                    c = cleanAsk("0110"); // MAF (g/s) -> petrol L/h estimate
                    if (c.startsWith("4110") && c.length() >= 8) {
                        float mafGps = w(c, 4) / 100f;
                        s.fuelLph = (mafGps / 14.7f) / 0.74f * 3.6f;
                    }
                }

                c = cleanAsk("03");
                if (c.startsWith("43")) {
                    s.codes.clear();
                    s.codes.addAll(parseCodes(c));
                }
            }

            float cc = Prefs.flt(this.c, Prefs.OBD_CC, 0);
            if (!Float.isNaN(s.fuelLph) && s.fuelLph > 0.2f) {
                float kmh = !Float.isNaN(s.speed) ? s.speed : (cc > 0 && !Float.isNaN(s.rpm) ? s.rpm * cc / 2000f : 0);
                if (kmh > 1f) s.kmplEstimate = Math.round(kmh / s.fuelLph);
            }
            if (!Float.isNaN(s.coolant) && s.coolant > 105) s.error = "Engine hot — check coolant";
            else if (!Float.isNaN(s.volts) && s.volts < 11.8) s.error = "Battery low / not charging";
            else if (!Float.isNaN(s.volts) && s.volts > 15.2) s.error = "Charging voltage high";
            s.timestampMs = System.currentTimeMillis();
        } catch (Exception e) {
            s.error = "OBD read error";
            closeStream();
            throw new RuntimeException(e);
        }
        return s;
    }

    private String cleanAsk(String pid) throws Exception {
        if (unsupported.contains(pid)) return "";
        String r = ask(pid, 1500);
        if (r.contains("NO DATA") || r.contains("ERROR") || r.startsWith("?")) {
            int n = (noDataCounts.containsKey(pid) ? noDataCounts.get(pid) : 0) + 1;
            noDataCounts.put(pid, n);
            if (n >= 2 && !"010D".equals(pid) && !"010C".equals(pid)) unsupported.add(pid);
            return "";
        }
        return r.replaceAll("[^0-9A-F]", "");
    }

    private String ask(String cmd, int timeoutMs) throws Exception {
        if (out == null || in == null) throw new IllegalStateException("Not connected");
        while (in.available() > 0) in.read(); // flush stale prompt/bytes
        out.write((cmd + "\r").getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        out.flush();
        StringBuilder sb = new StringBuilder();
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            int avail = in.available();
            if (avail > 0) {
                int ch = in.read();
                if (ch < 0) throw new IllegalStateException("ELM327 closed connection");
                if (ch == '>') break;
                if (ch != '\0') sb.append((char) ch);
            } else {
                Thread.sleep(10);
            }
        }
        String raw = sb.toString().replace("SEARCHING...", "").trim();
        return raw;
    }

    private static float parseAtRv(String s) {
        if (s == null) return Float.NaN;
        try {
            String num = s.replaceAll("[^0-9.]", "");
            return num.isEmpty() ? Float.NaN : Float.parseFloat(num);
        } catch (Exception e) {
            return Float.NaN;
        }
    }

    private static int b(String s, int at) {
        try { return Integer.parseInt(s.substring(at, at + 2), 16); }
        catch (Exception e) { return 0; }
    }

    private static int w(String s, int at) {
        return (b(s, at) << 8) | b(s, at + 2);
    }

    private static long dw(String s, int at) {
        return ((long) w(s, at) << 16) | (long) w(s, at + 4);
    }

    static List<String> parseCodes(String answer) {
        List<String> codes = new ArrayList<>();
        String clean = answer.replaceAll("[^0-9A-F]", "");
        if (clean.startsWith("43")) clean = clean.substring(2);
        for (int i = 0; i + 4 <= clean.length(); i += 4) {
            int b1 = Integer.parseInt(clean.substring(i, i + 2), 16);
            String b2 = clean.substring(i + 2, i + 4);
            if (b1 == 0 && "00".equals(b2)) continue;
            char system = "PPCB".charAt((b1 >> 6) & 3);
            codes.add("" + system + ((b1 >> 4) & 3) + (b1 & 15) + b2);
        }
        return codes;
    }

    private void closeStream() {
        try { if (transport != null) transport.close(); } catch (Exception ignored) {}
        transport = null; in = null; out = null;
    }

    private void close() {
        running = false;
        closeStream();
        if (worker != null) worker.interrupt();
    }
}

package com.carlauncher;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothSocket;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import java.io.BufferedReader;
import java.io.Closeable;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * Read-only ELM327 OBD-II client over Wi-Fi or classic Bluetooth SPP.
 * Never sends control commands that modify the vehicle.
 */
final class ObdClient {
    static final class Snapshot {
        float rpm = Float.NaN, coolant = Float.NaN, volts = Float.NaN,
                load = Float.NaN, speed = Float.NaN, fuelLph = Float.NaN;
        int kmplEstimate = -1;
        final List<String> codes = new ArrayList<>();
        String error = "";
    }

    private static final UUID SPP = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB");
    private static final long POLL_MS = 2500;
    private static volatile ObdClient instance;

    private final Context c;
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile Snapshot latest = new Snapshot();
    private volatile boolean running, connected;
    private volatile String status = "Not connected";
    private Thread worker;
    private Closeable transport;
    private BufferedReader in;
    private OutputStream out;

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
        if (plug.isEmpty()) { stop(); return; }
        ObdClient o = instance;
        if (o != null && o.running && o.plug().equals(plug)) return;
        stop();
        o = new ObdClient(c);
        instance = o;
        o.launch();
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
                long retry = 10000;
                while (running) {
                    try {
                        connect(plug());
                        status = "Connected";
                        connected = true;
                        retry = 10000;
                        while (running) {
                            Snapshot s = read();
                            latest = s;
                            Thread.sleep(POLL_MS);
                        }
                    } catch (Exception e) {
                        connected = false;
                        status = e.getMessage() == null ? "Connection failed" : e.getMessage();
                        closeStream();
                        try { Thread.sleep(retry); } catch (InterruptedException ignored) { break; }
                        retry = Math.min(60000, retry * 2);
                    }
                }
                connected = false;
                status = "Stopped";
            }
        }, "obd");
        worker.setDaemon(true);
        worker.start();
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
            in = new BufferedReader(new InputStreamReader(s.getInputStream(), java.nio.charset.StandardCharsets.US_ASCII));
            out = s.getOutputStream();
        } else if (plug.startsWith("bt:")) {
            String mac = plug.substring(3);
            BluetoothAdapter ba = BluetoothAdapter.getDefaultAdapter();
            if (ba == null) throw new IllegalStateException("No Bluetooth adapter");
            BluetoothDevice dev = ba.getRemoteDevice(mac);
            BluetoothSocket bs = dev.createRfcommSocketToServiceRecord(SPP);
            ba.cancelDiscovery();
            bs.connect();
            transport = bs;
            in = new BufferedReader(new InputStreamReader(bs.getInputStream(), java.nio.charset.StandardCharsets.US_ASCII));
            out = bs.getOutputStream();
        } else {
            throw new IllegalStateException("Unsupported OBD plug");
        }
        ask("ATZ");
        ask("ATE0");
        ask("ATL0");
        ask("ATS0");
        ask("ATH0");
        ask("ATSP0"); // automatic protocol detection
    }

    private Snapshot read() {
        Snapshot s = new Snapshot();
        try {
            String r = ask("010C"); // RPM
            if (r.startsWith("41 0C")) s.rpm = hex(r, 4) / 4f;
            r = ask("0105"); // coolant
            if (r.startsWith("41 05")) s.coolant = hex(r, 4) - 40;
            r = ask("0142"); // module voltage
            if (r.startsWith("41 42")) s.volts = hex(r, 4) / 1000f;
            r = ask("0104"); // load
            if (r.startsWith("41 04")) s.load = hex(r, 4) * 100f / 255f;
            r = ask("010D"); // speed
            if (r.startsWith("41 0D")) s.speed = hex(r, 4);
            r = ask("015E"); // fuel rate
            if (r.startsWith("41 5E")) s.fuelLph = hex(r, 4) / 20f;
            r = ask("03");   // stored trouble codes
            if (r.startsWith("43")) s.codes.addAll(parseCodes(r));
            float cc = Prefs.flt(c, Prefs.OBD_CC, 0);
            if (cc > 0 && !Float.isNaN(s.fuelLph) && s.fuelLph > 0.2f) {
                // approximate km/l from fuel rate and speed or RPM (rough estimate only)
                float kmh = !Float.isNaN(s.speed) ? s.speed : (!Float.isNaN(s.rpm) ? s.rpm * cc / 2000f : 0);
                s.kmplEstimate = Math.round(kmh / s.fuelLph);
            }
            if (!Float.isNaN(s.coolant) && s.coolant > 105) s.error = "Engine hot — check coolant";
            else if (!Float.isNaN(s.volts) && s.volts < 11.8) s.error = "Battery low / not charging";
            else if (!Float.isNaN(s.volts) && s.volts > 15.2) s.error = "Charging voltage high";
        } catch (Exception e) {
            s.error = "OBD read error";
            closeStream();
            throw new RuntimeException(e);
        }
        main.post(new Runnable() { @Override public void run() {
            android.content.Intent i = new android.content.Intent("com.carlauncher.OBD_UPDATE");
            c.sendBroadcast(i);
        }});
        return s;
    }

    private String ask(String cmd) throws Exception {
        if (out == null || in == null) throw new IllegalStateException("Not connected");
        out.write((cmd + "\r").getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        out.flush();
        StringBuilder sb = new StringBuilder();
        String line;
        long deadline = System.currentTimeMillis() + 2500;
        while (System.currentTimeMillis() < deadline) {
            line = in.readLine();
            if (line == null) throw new IllegalStateException("ELM327 closed connection");
            line = line.replace("\0", "").trim();
            if (line.isEmpty() || "SEARCHING...".equals(line)) continue;
            if (line.contains("NO DATA") || line.contains("ERROR") || line.startsWith("?")) return line;
            sb.append(line).append(' ');
            if (line.endsWith(">")) break;
        }
        return sb.toString().trim();
    }

    private static int hex(String s, int at) {
        try { return Integer.parseInt(s.substring(at, at + 2), 16); }
        catch (Exception e) { return 0; }
    }

    static List<String> parseCodes(String answer) {
        List<String> codes = new ArrayList<>();
        String clean = answer.replaceAll("[^0-9A-F]", "");
        if (clean.startsWith("43")) clean = clean.substring(2);
        for (int i = 0; i + 4 <= clean.length(); i += 4) {
            int b1 = Integer.parseInt(clean.substring(i, i + 2), 16);
            String b2 = clean.substring(i + 2, i + 4);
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

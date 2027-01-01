package com.carlauncher;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothProfile;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.media.AudioManager;
import android.os.Build;
import android.os.Bundle;
import android.telecom.TelecomManager;
import android.telephony.TelephonyManager;
import android.view.KeyEvent;

import java.lang.reflect.Method;
import java.util.List;

/**
 * Monitors Bluetooth HFP-Client / Telephony call state and connected phone state so
 * incoming/active Bluetooth calls and quick dialing work directly from the home screen
 * without opening a separate Bluetooth app.
 */
final class BtCallMonitor {
    static final int CALL_IDLE = 0, CALL_RINGING = 1, CALL_ACTIVE = 2;

    interface Listener {
        void onCallStateChanged(int state, String numberOrName);
        void onBtConnectionChanged(String deviceName);
    }

    private final Context c;
    private final Listener listener;
    private final AudioManager audio;
    private BluetoothProfile hfpClientProxy;
    private BluetoothDevice connectedDevice;
    private int callState = CALL_IDLE;
    private String callerText = "";
    private boolean registered;

    private final BroadcastReceiver rx = new BroadcastReceiver() {
        @Override public void onReceive(Context ctx, Intent intent) {
            if (intent == null || intent.getAction() == null) return;
            String act = intent.getAction();
            if ("android.bluetooth.headsetclient.profile.action.CALL_CHANGED".equals(act)) {
                handleHfpCallChanged(intent);
            } else if ("android.bluetooth.headsetclient.profile.action.CONNECTION_STATE_CHANGED".equals(act)
                    || "android.bluetooth.a2dp-sink.profile.action.CONNECTION_STATE_CHANGED".equals(act)
                    || BluetoothAdapter.ACTION_CONNECTION_STATE_CHANGED.equals(act)
                    || BluetoothDevice.ACTION_ACL_CONNECTED.equals(act)
                    || BluetoothDevice.ACTION_ACL_DISCONNECTED.equals(act)) {
                handleBtConnIntent(intent, act);
            } else if (TelephonyManager.ACTION_PHONE_STATE_CHANGED.equals(act)) {
                handlePhoneState(intent);
            }
        }
    };

    BtCallMonitor(Context c, Listener listener) {
        this.c = c.getApplicationContext();
        this.listener = listener;
        this.audio = (AudioManager) this.c.getSystemService(Context.AUDIO_SERVICE);
    }

    void start() {
        if (!registered) {
            IntentFilter f = new IntentFilter();
            f.addAction("android.bluetooth.headsetclient.profile.action.CALL_CHANGED");
            f.addAction("android.bluetooth.headsetclient.profile.action.CONNECTION_STATE_CHANGED");
            f.addAction("android.bluetooth.a2dp-sink.profile.action.CONNECTION_STATE_CHANGED");
            f.addAction(BluetoothAdapter.ACTION_CONNECTION_STATE_CHANGED);
            f.addAction(BluetoothDevice.ACTION_ACL_CONNECTED);
            f.addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED);
            f.addAction(TelephonyManager.ACTION_PHONE_STATE_CHANGED);
            try {
                if (Build.VERSION.SDK_INT >= 33) c.registerReceiver(rx, f, Context.RECEIVER_EXPORTED);
                else c.registerReceiver(rx, f);
                registered = true;
            } catch (Throwable ignored) {}
        }
        bindHfpClientProxy();
    }

    void stop() {
        if (registered) {
            try { c.unregisterReceiver(rx); } catch (Throwable ignored) {}
            registered = false;
        }
        if (hfpClientProxy != null) {
            try {
                BluetoothAdapter ba = BluetoothAdapter.getDefaultAdapter();
                if (ba != null) ba.closeProfileProxy(16 /* HEADSET_CLIENT */, hfpClientProxy);
            } catch (Throwable ignored) {}
            hfpClientProxy = null;
        }
    }

    private void bindHfpClientProxy() {
        try {
            BluetoothAdapter ba = BluetoothAdapter.getDefaultAdapter();
            if (ba == null || !ba.isEnabled()) return;
            ba.getProfileProxy(c, new BluetoothProfile.ServiceListener() {
                @Override public void onServiceConnected(int profile, BluetoothProfile proxy) {
                    hfpClientProxy = proxy;
                    try {
                        List<BluetoothDevice> devs = proxy.getConnectedDevices();
                        if (devs != null && !devs.isEmpty()) {
                            connectedDevice = devs.get(0);
                            if (listener != null) listener.onBtConnectionChanged(safeDeviceName(connectedDevice));
                        }
                    } catch (Throwable ignored) {}
                }
                @Override public void onServiceDisconnected(int profile) { hfpClientProxy = null; }
            }, 16 /* BluetoothProfile.HEADSET_CLIENT */);
        } catch (Throwable ignored) {}
    }

    String connectedDeviceName() {
        if (connectedDevice != null) {
            String n = safeDeviceName(connectedDevice);
            if (!n.isEmpty()) return n;
        }
        try {
            BluetoothAdapter ba = BluetoothAdapter.getDefaultAdapter();
            if (ba == null || !ba.isEnabled()) return "";
            for (BluetoothDevice d : ba.getBondedDevices()) {
                try {
                    Method m = d.getClass().getMethod("isConnected");
                    Object ok = m.invoke(d);
                    if (Boolean.TRUE.equals(ok)) {
                        connectedDevice = d;
                        return safeDeviceName(d);
                    }
                } catch (Throwable ignored) {}
            }
        } catch (Throwable ignored) {}
        return "";
    }

    private void handleBtConnIntent(Intent intent, String act) {
        BluetoothDevice dev = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
        if (BluetoothDevice.ACTION_ACL_DISCONNECTED.equals(act)) {
            if (dev != null && connectedDevice != null && dev.getAddress().equals(connectedDevice.getAddress())) {
                connectedDevice = null;
                if (listener != null) listener.onBtConnectionChanged("");
            }
            return;
        }
        int st = intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1);
        if (BluetoothDevice.ACTION_ACL_CONNECTED.equals(act) || st == BluetoothProfile.STATE_CONNECTED) {
            if (dev != null) connectedDevice = dev;
            if (listener != null) listener.onBtConnectionChanged(safeDeviceName(dev));
        } else if (st == BluetoothProfile.STATE_DISCONNECTED) {
            connectedDevice = null;
            if (listener != null) listener.onBtConnectionChanged("");
        }
    }

    private void handleHfpCallChanged(Intent intent) {
        try {
            Object call = intent.getParcelableExtra("android.bluetooth.headsetclient.extra.CALL");
            if (call == null) return;
            int st = (int) call.getClass().getMethod("getState").invoke(call);
            String num = (String) call.getClass().getMethod("getNumber").invoke(call);
            // BluetoothHeadsetClientCall: 0=ACTIVE, 1=HELD, 2=DIALING, 3=ALERTING, 4=INCOMING, 5=WAITING, 7=TERMINATED
            int mapped = CALL_IDLE;
            if (st == 4 || st == 5) mapped = CALL_RINGING;
            else if (st == 0 || st == 1 || st == 2 || st == 3) mapped = CALL_ACTIVE;
            updateCall(mapped, num);
        } catch (Throwable ignored) {}
    }

    private void handlePhoneState(Intent intent) {
        String state = intent.getStringExtra(TelephonyManager.EXTRA_STATE);
        String num = intent.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER);
        if (TelephonyManager.EXTRA_STATE_RINGING.equals(state)) {
            updateCall(CALL_RINGING, num);
        } else if (TelephonyManager.EXTRA_STATE_OFFHOOK.equals(state)) {
            updateCall(CALL_ACTIVE, num);
        } else if (TelephonyManager.EXTRA_STATE_IDLE.equals(state)) {
            updateCall(CALL_IDLE, "");
        }
    }

    private void updateCall(int newState, String num) {
        callState = newState;
        callerText = (num == null || num.trim().isEmpty()) ? "Bluetooth Call" : num.trim();
        if (listener != null) listener.onCallStateChanged(callState, callerText);
    }

    void answerCall() {
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                TelecomManager tm = (TelecomManager) c.getSystemService(Context.TELECOM_SERVICE);
                if (tm != null) tm.acceptRingingCall();
            }
        } catch (Throwable ignored) {}
        if (hfpClientProxy != null && connectedDevice != null) {
            try {
                Method m = hfpClientProxy.getClass().getMethod("acceptCall", BluetoothDevice.class, int.class);
                m.invoke(hfpClientProxy, connectedDevice, 0);
            } catch (Throwable ignored) {}
        }
        dispatchKey(KeyEvent.KEYCODE_CALL);
        dispatchKey(KeyEvent.KEYCODE_HEADSETHOOK);
    }

    void endCall() {
        try {
            if (Build.VERSION.SDK_INT >= 28) {
                TelecomManager tm = (TelecomManager) c.getSystemService(Context.TELECOM_SERVICE);
                if (tm != null) tm.endCall();
            }
        } catch (Throwable ignored) {}
        if (hfpClientProxy != null && connectedDevice != null) {
            try {
                String method = callState == CALL_RINGING ? "rejectCall" : "terminateCall";
                if (callState == CALL_RINGING) {
                    hfpClientProxy.getClass().getMethod(method, BluetoothDevice.class)
                            .invoke(hfpClientProxy, connectedDevice);
                } else {
                    hfpClientProxy.getClass().getMethod(method, BluetoothDevice.class, Object.class);
                }
            } catch (Throwable ignored) {}
            try {
                List<?> calls = (List<?>) hfpClientProxy.getClass().getMethod("getCurrentCalls", BluetoothDevice.class)
                        .invoke(hfpClientProxy, connectedDevice);
                if (calls != null && !calls.isEmpty()) {
                    Object call = calls.get(0);
                    hfpClientProxy.getClass().getMethod("terminateCall", BluetoothDevice.class, call.getClass())
                            .invoke(hfpClientProxy, connectedDevice, call);
                }
            } catch (Throwable ignored) {}
        }
        dispatchKey(KeyEvent.KEYCODE_ENDCALL);
        updateCall(CALL_IDLE, "");
    }

    boolean dial(String number) {
        String clean = number == null ? "" : number.trim();
        if (clean.isEmpty()) return false;
        if (hfpClientProxy != null && connectedDevice != null) {
            try {
                hfpClientProxy.getClass().getMethod("dial", BluetoothDevice.class, String.class)
                        .invoke(hfpClientProxy, connectedDevice, clean);
                updateCall(CALL_ACTIVE, clean);
                return true;
            } catch (Throwable ignored) {}
        }
        try {
            Intent i = new Intent(Intent.ACTION_CALL, android.net.Uri.parse("tel:" + android.net.Uri.encode(clean)));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            c.startActivity(i);
            return true;
        } catch (Throwable ignored) {}
        try {
            Intent i = new Intent(Intent.ACTION_DIAL, android.net.Uri.parse("tel:" + android.net.Uri.encode(clean)));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            c.startActivity(i);
            return true;
        } catch (Throwable ignored) {}
        return false;
    }

    private void dispatchKey(int keyCode) {
        if (audio == null) return;
        try {
            audio.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, keyCode));
            audio.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, keyCode));
        } catch (Throwable ignored) {}
    }

    private static String safeDeviceName(BluetoothDevice d) {
        if (d == null) return "";
        try {
            String n = d.getName();
            return n == null ? "" : n;
        } catch (Throwable ignored) {
            return "";
        }
    }
}

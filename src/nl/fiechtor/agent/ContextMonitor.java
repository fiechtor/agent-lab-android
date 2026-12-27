package nl.fiechtor.agent;

import android.Manifest;
import android.bluetooth.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.net.*;
import android.net.wifi.*;
import android.os.*;
import java.util.*;

// Event-driven monitor; never scans for networks/devices or retains connection history.
final class ContextMonitor implements AutoCloseable {
    private final Context app;
    private final WakeStore.Settings cfg;
    private final Runnable changed;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Map<Integer,BluetoothProfile> profiles = new HashMap<>();
    private final Set<String> acl = new HashSet<>();
    private final Map<Network,String> networks = new HashMap<>();
    private BluetoothAdapter adapter;
    private ConnectivityManager connectivity;
    private ConnectivityManager.NetworkCallback callback;
    private boolean registered, closed, charging, btMatch, wifiMatch;

    ContextMonitor(Context app, WakeStore.Settings cfg, Runnable changed) {
        this.app = app; this.cfg = cfg; this.changed = changed;
    }

    static boolean bluetoothAllowed(Context c) {
        return Build.VERSION.SDK_INT < 31
            || c.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED;
    }
    static boolean wifiAllowed(Context c) {
        return c.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }
    static boolean locationOn(Context c) {
        android.location.LocationManager l = c.getSystemService(android.location.LocationManager.class);
        return Build.VERSION.SDK_INT >= 28 ? l != null && l.isLocationEnabled()
            : android.provider.Settings.Secure.getInt(c.getContentResolver(), android.provider.Settings.Secure.LOCATION_MODE, 0) != 0;
    }
    static String currentSsid(Context c) {
        if (!wifiAllowed(c) || !locationOn(c)) return "";
        try {
            WifiManager m = c.getApplicationContext().getSystemService(WifiManager.class);
            WifiInfo i = m == null ? null : m.getConnectionInfo();
            return i == null || i.getNetworkId() < 0 ? "" : normalizeSsid(i.getSSID());
        } catch (SecurityException e) { return ""; }
    }
    static String normalizeSsid(String s) {
        if (s == null || WifiManager.UNKNOWN_SSID.equals(s)) return "";
        return s.startsWith("\"") && s.endsWith("\"") && s.length() >= 2 ? s.substring(1, s.length() - 1) : s;
    }

    private void registerWifiCallback() {
        if (closed || callback != null || Build.VERSION.SDK_INT < 31 || !cfg.wifi || !wifiAllowed(app) || connectivity == null) return;
        callback = new ConnectivityManager.NetworkCallback(ConnectivityManager.NetworkCallback.FLAG_INCLUDE_LOCATION_INFO) {
            @Override public void onCapabilitiesChanged(Network n, NetworkCapabilities caps) {
                if (closed) return;
                Object t = caps.getTransportInfo();
                networks.put(n, t instanceof WifiInfo ? normalizeSsid(((WifiInfo) t).getSSID()) : "");
                wifiMatch = networks.containsValue(cfg.ssid);
                changed.run();
            }
            @Override public void onLost(Network n) {
                if (closed) return;
                networks.remove(n);
                wifiMatch = networks.containsValue(cfg.ssid);
                changed.run();
            }
        };
        try {
            connectivity.registerNetworkCallback(new NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(), callback, main);
        } catch (RuntimeException e) { callback = null; }
    }
    private void unregisterWifiCallback() {
        if (callback != null && connectivity != null) try { connectivity.unregisterNetworkCallback(callback); } catch (RuntimeException ignored) {}
        callback = null;
    }

    private final BluetoothProfile.ServiceListener profileListener = new BluetoothProfile.ServiceListener() {
        public void onServiceConnected(int id, BluetoothProfile proxy) {
            main.post(() -> {
                if (closed) {
                    if (adapter != null) adapter.closeProfileProxy(id, proxy);
                    return;
                }
                profiles.put(id, proxy);
                updateBluetooth();
            });
        }
        public void onServiceDisconnected(int id) {
            main.post(() -> { profiles.remove(id); updateBluetooth(); });
        }
    };

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        public void onReceive(Context c, Intent i) {
            if (closed) return;
            String a = i.getAction();
            if (Intent.ACTION_BATTERY_CHANGED.equals(a)) {
                charging = i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0;
                changed.run();
            } else if (BluetoothAdapter.ACTION_STATE_CHANGED.equals(a)) {
                if (i.getIntExtra(BluetoothAdapter.EXTRA_STATE, 0) != BluetoothAdapter.STATE_ON) {
                    acl.clear(); btMatch = false; changed.run();
                } else updateBluetooth();
            } else if (BluetoothDevice.ACTION_ACL_CONNECTED.equals(a) || BluetoothDevice.ACTION_ACL_DISCONNECTED.equals(a)) {
                BluetoothDevice d = i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
                if (d != null) {
                    if (BluetoothDevice.ACTION_ACL_CONNECTED.equals(a)) acl.add(d.getAddress());
                    else acl.remove(d.getAddress());
                }
                updateBluetooth();
            } else if (BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED.equals(a) || BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED.equals(a)) {
                updateBluetooth();
            } else if (android.location.LocationManager.MODE_CHANGED_ACTION.equals(a)) {
                if (!locationOn(app)) {
                    unregisterWifiCallback(); networks.clear(); wifiMatch = false;
                } else if (Build.VERSION.SDK_INT < 31) {
                    wifiMatch = cfg.ssid.equals(currentSsid(app));
                } else {
                    unregisterWifiCallback(); registerWifiCallback();
                }
                changed.run();
            } else if (WifiManager.NETWORK_STATE_CHANGED_ACTION.equals(a) && Build.VERSION.SDK_INT < 31) {
                wifiMatch = cfg.ssid.equals(currentSsid(app));
                changed.run();
            }
        }
    };

    void start() {
        IntentFilter f = new IntentFilter();
        if (cfg.charging) f.addAction(Intent.ACTION_BATTERY_CHANGED);
        if (cfg.bluetooth) {
            f.addAction(BluetoothDevice.ACTION_ACL_CONNECTED);
            f.addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED);
            f.addAction(BluetoothAdapter.ACTION_STATE_CHANGED);
            f.addAction(BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED);
            f.addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED);
        }
        if (cfg.wifi) {
            f.addAction(android.location.LocationManager.MODE_CHANGED_ACTION);
            if (Build.VERSION.SDK_INT < 31) f.addAction(WifiManager.NETWORK_STATE_CHANGED_ACTION);
        }
        if (f.countActions() > 0) {
            Intent sticky = Build.VERSION.SDK_INT >= 33
                ? app.registerReceiver(receiver, f, Context.RECEIVER_EXPORTED)
                : app.registerReceiver(receiver, f);
            registered = true;
            if (sticky != null && Intent.ACTION_BATTERY_CHANGED.equals(sticky.getAction()))
                charging = sticky.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0;
        }
        if (cfg.bluetooth && bluetoothAllowed(app)) {
            BluetoothManager manager = app.getSystemService(BluetoothManager.class);
            adapter = manager == null ? null : manager.getAdapter();
            if (adapter != null) {
                try {
                    adapter.getProfileProxy(app, profileListener, BluetoothProfile.HEADSET);
                    adapter.getProfileProxy(app, profileListener, BluetoothProfile.A2DP);
                } catch (SecurityException ignored) {}
                updateBluetooth();
            }
        }
        if (cfg.wifi && wifiAllowed(app)) {
            if (Build.VERSION.SDK_INT >= 31) {
                connectivity = app.getSystemService(ConnectivityManager.class);
                registerWifiCallback();
            } else wifiMatch = cfg.ssid.equals(currentSsid(app));
        }
        changed.run();
    }

    private void updateBluetooth() {
        if (closed) return;
        boolean match = false;
        try {
            if (bluetoothAllowed(app) && adapter != null && adapter.isEnabled()) {
                match = acl.contains(cfg.address);
                for (BluetoothProfile profile : profiles.values())
                    for (BluetoothDevice device : profile.getConnectedDevices())
                        if (cfg.address.equalsIgnoreCase(device.getAddress())) match = true;
            }
        } catch (RuntimeException ignored) { match = false; }
        btMatch = match;
        changed.run();
    }

    boolean matches() {
        return ContextRules.matches(cfg.any, cfg.bluetooth, btMatch && bluetoothAllowed(app),
            cfg.wifi, wifiMatch && wifiAllowed(app) && locationOn(app), cfg.charging, charging);
    }

    private boolean bluetoothOn() {
        if (adapter == null) return false;
        try { return adapter.isEnabled(); } catch (RuntimeException ignored) { return false; }
    }

    String state() {
        List<String> s = new ArrayList<>();
        if (cfg.bluetooth) s.add("Bluetooth: " + ContextReason.bluetooth(bluetoothAllowed(app), bluetoothOn(), btMatch));
        if (cfg.wifi) s.add("Wi-Fi: " + ContextReason.wifi(wifiAllowed(app), locationOn(app), wifiMatch));
        if (cfg.charging) s.add("Charging: " + ContextReason.charging(charging));
        return s.isEmpty() ? "Always allowed" : String.join(" · ", s);
    }

    @Override public void close() {
        closed = true;
        if (registered) try { app.unregisterReceiver(receiver); } catch (RuntimeException ignored) {}
        unregisterWifiCallback();
        if (adapter != null) for (Map.Entry<Integer,BluetoothProfile> e : profiles.entrySet())
            try { adapter.closeProfileProxy(e.getKey(), e.getValue()); } catch (RuntimeException ignored) {}
        profiles.clear();
    }
}

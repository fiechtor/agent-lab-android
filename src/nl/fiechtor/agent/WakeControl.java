package nl.fiechtor.agent;

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import java.util.*;

// Small API the settings UI uses to arm/disarm and inspect the wake word service.
final class WakeControl {
    private WakeControl() {}

    static WakeStore loadStore(Context context) { return WakeService.loadStore(context); }

    static boolean isRunning() { return WakeService.running; }
    static String status() { return WakeService.status; }
    static String contextState() { return WakeService.contextState; }
    static boolean needsOverlay(Context context) { return !Settings.canDrawOverlays(context); }
    static Intent overlayIntent(Context context) {
        return new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:" + context.getPackageName()));
    }
    static Intent locationSettingsIntent() { return new Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS); }

    static String[] missingPermissions(Context context) {
        ArrayList<String> out = new ArrayList<>();
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
            out.add(Manifest.permission.RECORD_AUDIO);
        if (Build.VERSION.SDK_INT >= 33
                && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            out.add(Manifest.permission.POST_NOTIFICATIONS);
        WakeStore.Settings settings = WakeService.loadStore(context).settings();
        if (settings.bluetooth && Build.VERSION.SDK_INT >= 31
                && context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED)
            out.add(Manifest.permission.BLUETOOTH_CONNECT);
        if (settings.wifi
                && context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED)
            out.add(Manifest.permission.ACCESS_FINE_LOCATION);
        return out.toArray(new String[0]);
    }

    static String startProblem(Context context) {
        WakeStore store = WakeService.loadStore(context);
        if (store.wakeWords().isEmpty()) return "Add a wake word first.";
        WakeStore.Settings settings = store.settings();
        String settingsProblem = WakeStore.settingsProblem(settings);
        if (settingsProblem != null) return settingsProblem;
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
            return "Microphone permission is needed.";
        if (Build.VERSION.SDK_INT >= 33
                && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            return "Notification permission is needed.";
        if (settings.bluetooth && Build.VERSION.SDK_INT >= 31
                && context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED)
            return "Nearby devices permission is needed for Bluetooth listening.";
        if (settings.wifi
                && context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED)
            return "Location permission is needed for Wi-Fi listening.";
        if (settings.wifi && !ContextMonitor.locationOn(context))
            return "Enable Android location services to recognize Wi-Fi networks.";
        return null;
    }

    static boolean start(Context context) {
        WakeStore store = WakeService.loadStore(context);
        String problem = startProblem(context);
        if (problem != null) return false;
        WakeStore.Settings settings = store.settings();
        if (!settings.enabled) {
            settings.enabled = true;
            try { store.saveSettings(settings); } catch (IllegalArgumentException e) { return false; }
        }
        if (WakeService.running) return true;
        return launchService(context, store);
    }

    static boolean setEnabled(Context context, boolean enabled) {
        if (enabled) return start(context);
        stop(context);
        return true;
    }

    static void stop(Context context) {
        WakeStore store = WakeService.loadStore(context);
        WakeStore.Settings settings = store.settings();
        if (settings.enabled) {
            settings.enabled = false;
            try { store.saveSettings(settings); } catch (RuntimeException ignored) {}
        }
        try { context.getApplicationContext().stopService(new Intent(context.getApplicationContext(), WakeService.class)); }
        catch (RuntimeException ignored) {}
    }

    // Called from MainActivity.onResume: resume listening only when enabled and permitted.
    static void resumeIfEnabled(Context context) {
        if (WakeService.running) return;
        WakeStore store = WakeService.loadStore(context);
        if (!store.settings().enabled) return;
        if (startProblem(context) != null) return;
        launchService(context, store);
    }

    private static boolean launchService(Context context, WakeStore store) {
        Context app = context.getApplicationContext();
        try {
            app.startForegroundService(new Intent(app, WakeService.class));
            return true;
        } catch (RuntimeException e) {
            String message = e.getMessage() == null ? "android rejected the foreground service" : e.getMessage();
            store.addDiagnostic("error", "Cannot start wake service: " + message, null, null, null);
            return false;
        }
    }
}

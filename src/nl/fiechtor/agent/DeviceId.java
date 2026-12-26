package nl.fiechtor.agent;

import android.content.Context;
import android.content.SharedPreferences;
import java.util.UUID;

// Stable per-installation UUID sent to provider login flows that ask for a device id
// (OpenAI's agent host id). Not secret; kept beside the launch token in app preferences.
final class DeviceId {
    private static final String KEY = "device_id";

    private DeviceId() {}

    static synchronized String get(Context context) {
        SharedPreferences prefs = context.getSharedPreferences("agentlab", Context.MODE_PRIVATE);
        String existing = prefs.getString(KEY, null);
        if (existing != null && !existing.isEmpty()) return existing;
        String id = UUID.randomUUID().toString();
        prefs.edit().putString(KEY, id).apply();
        return id;
    }
}

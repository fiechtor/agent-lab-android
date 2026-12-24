package nl.fiechtor.agent;

import android.content.Context;
import android.content.SharedPreferences;
import java.security.SecureRandom;

// Random per-install token carried by the app's own shortcut and notification intents.
// An outside app cannot guess it, so it cannot use those extras to open a specific session
// or mark its launch as trusted.
final class LaunchAuth {
    private static final String KEY = "launch_token";

    private LaunchAuth() {}

    static synchronized String token(Context context) {
        SharedPreferences prefs = context.getSharedPreferences("agentlab", Context.MODE_PRIVATE);
        String existing = prefs.getString(KEY, null);
        if (existing != null && existing.length() >= 32) return existing;
        byte[] bytes = new byte[32];
        new SecureRandom().nextBytes(bytes);
        StringBuilder out = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) out.append(Character.forDigit((b >>> 4) & 0xf, 16)).append(Character.forDigit(b & 0xf, 16));
        String token = out.toString();
        prefs.edit().putString(KEY, token).apply();
        return token;
    }
}

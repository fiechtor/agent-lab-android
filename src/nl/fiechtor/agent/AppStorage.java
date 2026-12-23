package nl.fiechtor.agent;

import android.content.SharedPreferences;
import java.util.Map;
import java.util.Set;

// Android backing for the pure-Java record store.
final class AppStorage {
    static final class Prefs implements Store.Bytes {
        private final SharedPreferences prefs;
        Prefs(SharedPreferences prefs) { this.prefs = prefs; }
        public String get(String key, String def) { return prefs.getString(key, def); }
        public void commit(Map<String,String> puts, Set<String> removals) {
            SharedPreferences.Editor editor = prefs.edit();
            for (Map.Entry<String,String> entry : puts.entrySet()) editor.putString(entry.getKey(), entry.getValue());
            for (String key : removals) editor.remove(key);
            if (!editor.commit()) throw new IllegalStateException("Could not save settings");
        }
    }
    static final class Keys implements Store.Secrets {
        private final SecretStore store = new SecretStore();
        public String[] encrypt(String value) throws Exception { return store.encrypt(value); }
        public String decrypt(String iv, String data) throws Exception { return store.decrypt(iv, data); }
    }
}

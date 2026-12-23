package nl.fiechtor.agent;

import android.content.SharedPreferences;

// Android backing for the pure-Java record store.
final class AppStorage {
    static final class Prefs implements Store.Bytes {
        private final SharedPreferences prefs;
        Prefs(SharedPreferences prefs) { this.prefs = prefs; }
        public String get(String key, String def) { return prefs.getString(key, def); }
        public void put(String key, String value) { if(!prefs.edit().putString(key, value).commit()) throw new IllegalStateException("Could not save settings"); }
        public void remove(String key) { if(!prefs.edit().remove(key).commit()) throw new IllegalStateException("Could not save settings"); }
    }
    static final class Keys implements Store.Secrets {
        private final SecretStore store = new SecretStore();
        public void save(Store.Bytes bytes, String slot, String value) throws Exception {
            if (value == null || value.isEmpty()) {
                bytes.remove(slot + "_iv");
                bytes.remove(slot + "_data");
                return;
            }
            String[] pair = store.encrypt(value);
            bytes.put(slot + "_iv", pair[0]);
            bytes.put(slot + "_data", pair[1]);
        }
        public String load(Store.Bytes bytes, String slot) throws Exception {
            String data = bytes.get(slot + "_data", "");
            if (data.isEmpty()) return "";
            return store.decrypt(bytes.get(slot + "_iv", ""), data);
        }
    }
}

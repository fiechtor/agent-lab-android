package nl.fiechtor.agent;

import android.content.*;
import android.database.Cursor;
import android.net.Uri;
import android.content.SharedPreferences;
import java.util.*;

// Public read-only profile list for internal wake and other apps. Only names are exposed.
public class ProfilesProvider extends ContentProvider {
    @Override public boolean onCreate() { return true; }

    @Override public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        SharedPreferences prefs = getContext().getSharedPreferences("agentlab", Context.MODE_PRIVATE);
        List<String> names = Launch.profileNames(new AppStorage.Prefs(prefs));
        android.database.MatrixCursor cursor = new android.database.MatrixCursor(new String[]{Launch.COLUMN_NAME});
        for (String name : names) cursor.newRow().add(name);
        return cursor;
    }

    @Override public String getType(Uri uri) { return "vnd.android.cursor.dir/vnd.nl.fiechtor.agent.profile"; }
    @Override public Uri insert(Uri uri, ContentValues values) { return null; }
    @Override public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) { return 0; }
    @Override public int delete(Uri uri, String selection, String[] selectionArgs) { return 0; }
}

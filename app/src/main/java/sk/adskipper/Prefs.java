package sk.adskipper;

import android.content.Context;
import android.content.SharedPreferences;

/** Jednoduché nastavenia a počítadlo uložené v SharedPreferences. */
final class Prefs {
    static final String FILE = "settings";
    static final String KEY_ENABLED = "enabled";
    static final String KEY_TOAST = "show_toast";
    static final String KEY_COUNT = "skip_count";

    private Prefs() {}

    static SharedPreferences get(Context context) {
        return context.getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    static boolean isEnabled(Context context) {
        return get(context).getBoolean(KEY_ENABLED, true);
    }

    static void setEnabled(Context context, boolean value) {
        get(context).edit().putBoolean(KEY_ENABLED, value).apply();
    }

    static boolean showToast(Context context) {
        return get(context).getBoolean(KEY_TOAST, true);
    }

    static void setShowToast(Context context, boolean value) {
        get(context).edit().putBoolean(KEY_TOAST, value).apply();
    }

    static int skipCount(Context context) {
        return get(context).getInt(KEY_COUNT, 0);
    }

    static void incrementSkipCount(Context context) {
        SharedPreferences p = get(context);
        p.edit().putInt(KEY_COUNT, p.getInt(KEY_COUNT, 0) + 1).apply();
    }

    static void resetSkipCount(Context context) {
        get(context).edit().putInt(KEY_COUNT, 0).apply();
    }
}

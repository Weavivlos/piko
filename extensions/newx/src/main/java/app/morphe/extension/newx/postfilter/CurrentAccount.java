package app.morphe.extension.newx.postfilter;

import android.content.Context;

import app.morphe.extension.newx.settings.NewXLogger;
import app.morphe.extension.shared.Utils;

/**
 * Weavivlos fork: the X account in use now, as its numeric user id ("" when unknown).
 *
 * <p>Read from the value X itself keeps: {@code current_user_id} in the app's default
 * SharedPreferences, rewritten on every account switch (seen in 12.43's account storage). No hook
 * into obfuscated code; {@code build.py probe} checks that the key still exists.</p>
 */
final class CurrentAccount {
    static final String KEY = "current_user_id";
    private static volatile String lastLogged;

    private CurrentAccount() {
    }

    static String id() {
        Context context = Utils.getContext();
        if (context == null) return "";
        String id = "";
        try {
            long value = context.getSharedPreferences(context.getPackageName() + "_preferences",
                    Context.MODE_PRIVATE).getLong(KEY, -1L);
            if (value > 0) id = Long.toString(value);
        } catch (RuntimeException exception) {
            NewXLogger.printException(() -> "Could not read the current account", exception);
        }
        if (!id.equals(lastLogged)) {
            lastLogged = id;
            // Whether X still keeps the id here can only be seen on a phone: one line per switch.
            android.util.Log.i("PikoFork", id.isEmpty() ? "current account: unknown" : "current account: known");
        }
        return id;
    }
}

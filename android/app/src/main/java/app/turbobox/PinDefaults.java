package app.turbobox;

import android.content.Context;

import org.json.JSONException;
import org.json.JSONObject;

/**
 * The settings a new page starts with (Settings > Page settings). It is kept as one template {@link Pin}; a page that is pinned or
 * opened from "Open a page" copies it, so changing the defaults never touches a page that already exists.
 */
final class PinDefaults {
    private static final String KEY = "pinDefaults";

    private PinDefaults() {
    }

    /** The saved template (a fresh Pin with the built-in defaults when nothing was saved). */
    static Pin template(Context c) {
        Pin t = null;
        try {
            String raw = Prefs.sp(c).getString(KEY, "");
            if (!raw.isEmpty()) t = Pin.fromJson(new JSONObject(raw));
        } catch (JSONException ignored) {
            // A damaged value reads as the built-in defaults.
        }
        if (t == null) t = new Pin(Pin.TEMPLATE_ID, "Default settings", "https://example.com");
        return t;
    }

    static void save(Context c, Pin template) {
        Prefs.sp(c).edit().putString(KEY, template.toJson().toString()).apply();
    }

    static void reset(Context c) {
        Prefs.sp(c).edit().remove(KEY).apply();
    }

    /** A new page with the defaults applied. */
    static Pin create(Context c, String name, String url) {
        return Pin.createFrom(template(c), name, url);
    }
}

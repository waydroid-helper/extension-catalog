package org.waydroid.helper;

import org.json.JSONObject;

import java.util.Map;

/** Only these global XtMapper settings are editable from the emulator. */
final class ProfileOptions {
    static JSONObject read(Map<String, Object> settings) throws Exception {
        return new JSONObject()
                .put("show_controls", settings.getOrDefault("show_controls", false))
                .put("show_controls_opacity", settings.getOrDefault("show_controls_opacity", 0.2f))
                .put("mouse_aim_shortcut_toggle", settings.getOrDefault("mouse_aim_shortcut_toggle", true))
                .put("ctrl_mouse_wheel_zoom", settings.getOrDefault("ctrl_mouse_wheel_zoom", false))
                .put("ctrl_drag_mouse_gesture", settings.getOrDefault("ctrl_drag_mouse_gesture", true))
                .put("swipe_delay_ms", settings.getOrDefault("swipe_delay_ms", 10))
                .put("shift_transition_ms", settings.getOrDefault("shift_transition_ms", 100))
                .put("right_click_mouse_aim", settings.getOrDefault("right_click_mouse_aim", true));
    }

    static void apply(Map<String, Object> settings, JSONObject options) throws Exception {
        double opacity = options.getDouble("show_controls_opacity");
        int swipe = options.getInt("swipe_delay_ms");
        int shift = options.getInt("shift_transition_ms");
        if (!(opacity >= 0 && opacity <= 1) || swipe < 0 || swipe > 500 || shift < 0 || shift > 500 || shift % 10 != 0)
            throw new IllegalArgumentException("Invalid XtMapper settings");
        settings.put("input_mode", 2);
        settings.put("disable_auto_profile", false);
        settings.put("show_controls_opacity", (float) opacity);
        settings.put("swipe_delay_ms", swipe);
        settings.put("shift_transition_ms", shift);
        for (String key : new String[] {"show_controls", "mouse_aim_shortcut_toggle",
                "ctrl_mouse_wheel_zoom", "ctrl_drag_mouse_gesture", "right_click_mouse_aim"})
            settings.put(key, options.getBoolean(key));
    }
}

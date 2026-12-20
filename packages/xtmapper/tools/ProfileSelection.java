package org.waydroid.helper;

import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

/** Select the bound profile first. Native profiles are always edited as copies. */
final class ProfileSelection {
    final String binding;
    final String target;
    final JSONObject snapshot;

    @SuppressWarnings("unchecked")
    static Set<String> lines(Map<String, Object> profiles, String name) {
        Object value = profiles.get(name);
        return value instanceof Set ? (Set<String>) value : Collections.emptySet();
    }

    ProfileSelection(String pkg, int user, XtMapperApi api, Map<String, Object> profiles,
                     Map<String, Object> macros, Map<String, Object> settings) throws Exception {
        String base = "WDH " + pkg;
        binding = "designated_profile_" + pkg;
        String bound = (String) profiles.getOrDefault(binding, "");
        String selected = bound.isEmpty() ? base : bound;
        Set<String> original = lines(profiles, selected);
        boolean editable = original.contains("APPLICATION " + pkg) && api.compatible(original);
        String source = editable ? selected : "";
        if (editable && source.matches(Pattern.quote(base) + "( \\([0-9]+\\))?")) {
            target = source;
        } else {
            String candidate = base;
            for (int n = 2; profiles.containsKey(candidate); ++n) candidate = base + " (" + n + ")";
            target = candidate;
        }
        TreeSet<String> ordered = new TreeSet<>();
        if (editable) ordered.addAll(original);
        JSONObject paths = new JSONObject();
        for (String line : ordered) {
            if (line.startsWith("MACRO ")) {
                String id = line.split("\\s+")[1];
                paths.put(id, macros.getOrDefault(id, ""));
            }
        }

        snapshot = new JSONObject().put("protocol", 2).put("user", user).put("package", pkg)
                .put("source", source).put("target", target).put("bound", bound)
                .put("lines", new JSONArray(ordered)).put("macros", paths)
                .put("options", ProfileOptions.read(settings));

        // Include the active user, destination, disabled/legacy source and every
        // global option the import will replace. JSON insertion order is fixed.
        JSONArray state = new JSONArray().put(snapshot).put(new JSONArray(new TreeSet<>(original)))
                .put(settings.get("input_mode")).put(settings.get("disable_auto_profile"));
        byte[] revision = MessageDigest.getInstance("SHA-256")
                .digest(state.toString().getBytes(StandardCharsets.UTF_8));
        snapshot.put("revision", Base64.encodeToString(revision, Base64.NO_WRAP));
    }
}

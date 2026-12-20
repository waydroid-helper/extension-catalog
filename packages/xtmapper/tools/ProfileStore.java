package org.waydroid.helper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/** One read or revision-checked import into the active user's app storage. */
final class ProfileStore {
    private final int user;
    private final XtMapperApi api;
    private final AndroidPreferences profiles;
    private final AndroidPreferences macros;
    private final AndroidPreferences settings;

    ProfileStore(int user, File directory, XtMapperApi api) throws Exception {
        this.user = user;
        this.api = api;
        profiles = new AndroidPreferences(directory, "profiles");
        macros = new AndroidPreferences(directory, "macros");
        settings = new AndroidPreferences(directory, "settings");
    }

    // The shell launcher activates Default. An empty physical profile starts
    // the application observer without giving the launcher any game keys.
    private static Set<String> bootstrap() {
        return new HashSet<>(Arrays.asList("APPLICATION " + AppIdentity.PACKAGE, "ENABLED",
                XtMapperApi.PHYSICAL, "WAYDROID_SHORTCUT PAUSE KEY_P", "WAYDROID_SHORTCUT EDITOR KEY_E",
                "WAYDROID_SHORTCUT SWITCH KEY_S", "WAYDROID_SHORTCUT BLOCK KEY_B",
                "WAYDROID_SHORTCUT AIM -", "WAYDROID_SHORTCUT GRAVE_AIM -"));
    }

    JSONObject request(JSONObject request) throws Exception {
        String pkg = request.getString("package");
        if (pkg.length() > 255 || !pkg.matches("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")
                || pkg.equals(AppIdentity.PACKAGE)) throw new IllegalArgumentException("Invalid application");

        ProfileSelection current = new ProfileSelection(pkg, user, api,
                profiles.values, macros.values, settings.values);
        String action = request.getString("action");
        if (action.equals("get")) return current.snapshot.put("labels", api.labels());
        if (!action.equals("put")) throw new IllegalArgumentException("Unknown action");
        if (request.optInt("user", 0) != user ||
                !current.snapshot.getString("revision").equals(request.getString("revision")))
            return new JSONObject().put("error", "changed");

        Set<String> lines = new HashSet<>();
        JSONArray input = request.getJSONArray("lines");
        JSONObject paths = request.getJSONObject("macros");
        Set<String> recordings = new HashSet<>();
        for (int i = 0; i < input.length(); i++) {
            String line = input.getString(i);
            if (!line.equals(line.trim()) || line.matches("APPLICATION(\\s.*)?") ||
                    line.indexOf('\n') >= 0 || line.indexOf('\r') >= 0 || !lines.add(line))
                throw new IllegalArgumentException("Invalid or duplicate line");
            if (line.startsWith("MACRO ")) {
                String id = line.split(" ")[1];
                String data = paths.getString(id);
                if (!id.matches("wdh_[a-f0-9]{32}") || data.isEmpty() || !recordings.add(id) ||
                        !macros.values.getOrDefault(id, data).equals(data))
                    throw new IllegalArgumentException("Invalid recording");
                api.validateMacro(data);
                macros.values.put(id, data);
            }
        }
        lines.add("APPLICATION " + pkg);
        lines.add("ENABLED");
        if (paths.length() != recordings.size() || !api.compatible(lines))
            return new JSONObject().put("error", "invalid");

        ProfileOptions.apply(settings.values, request.getJSONObject("options"));
        Set<String> initial = ProfileSelection.lines(profiles.values, "Default");
        boolean auto = initial.isEmpty() || (initial.contains("ENABLED") && api.compatible(initial));
        if (initial.isEmpty()) profiles.values.put("Default", bootstrap());
        profiles.values.put(current.target, lines);
        profiles.values.put(current.binding, current.target);

        if (recordings.isEmpty()) AndroidPreferences.commit(settings, profiles);
        else AndroidPreferences.commit(macros, settings, profiles);
        return new JSONObject().put("name", current.target).put("auto", auto);
    }
}

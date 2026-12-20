package org.waydroid.helper;

import android.content.SharedPreferences;
import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.system.Os;
import android.util.Base64;
import android.util.Log;

import dalvik.system.PathClassLoader;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStreamReader;
import java.lang.reflect.Constructor;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * One-shot profile import for the pinned XtMapper build. Android init supplies the
 * socket. The client stops XtMapper before committing to avoid stale preferences
 * in the app process. No path, UID, command or class name comes from the client.
 */
public final class XtProfiles {
    private static final String APP = "xtr.keymapper.debug";
    private static final String APK = "/system/app/XtMapper/XtMapper.apk";
    private static final String SEMANTICS = "KEY_SEMANTICS 1 PHYSICAL_EVDEV";
    private static final int MAX_BYTES = 1024 * 1024;

    private static void enterApp() throws Exception {
        Process query = new ProcessBuilder("/system/bin/cmd", "package", "list", "packages",
                "--user", "0", "-f", "-U", APP).start();
        String prefix = "package:" + APK + "=" + APP + " uid:";
        int uid = -1;
        try (BufferedReader lines = new BufferedReader(new InputStreamReader(query.getInputStream()))) {
            String line;
            while ((line = lines.readLine()) != null) {
                if (line.startsWith(prefix)) uid = Integer.parseInt(line.substring(prefix.length()).trim());
            }
        }
        if (query.waitFor() != 0 || uid < 10000 || uid > 19999) {
            throw new IllegalStateException("Expected the system XtMapper package for user 0");
        }
        Os.setgid(uid);
        Os.setuid(uid);
        if (Os.getuid() != uid || Os.getgid() != uid || Os.geteuid() != uid || Os.getegid() != uid)
            throw new IllegalStateException("App identity unavailable");
    }

    // Use Android's own atomic XML, backup and type handling. app_process does
    // not have an Application context or the app's SharedPreferences cache.
    private static SharedPreferences prefs(String name) throws Exception {
        Constructor<?> open = Class.forName("android.app.SharedPreferencesImpl")
                .getDeclaredConstructor(File.class, int.class);
        open.setAccessible(true);
        return (SharedPreferences) open.newInstance(
                new File("/data/user/0/" + APP + "/shared_prefs/" + name + ".xml"), 0);
    }

    private final ClassLoader apk = new PathClassLoader(APK, getClass().getClassLoader());
    private final SharedPreferences profiles = prefs("profiles");
    private final SharedPreferences macros = prefs("macros");
    private final SharedPreferences settings = prefs("settings");

    private XtProfiles() throws Exception {}

    private boolean compatible(Set<String> lines) throws Exception {
        if (!lines.contains(SEMANTICS)) return false;
        // Keep validation identical to XtMapper, including its NDK key table.
        Class<?> type = apk.loadClass("xtr.keymapper.keymap.KeymapProfiles");
        Object parser = type.getField("Companion").get(null);
        Object profile = parser.getClass().getMethod("parse", Set.class).invoke(parser, lines);
        return (boolean) profile.getClass().getMethod("isNativeWaylandReady$app").invoke(profile);
    }

    private JSONObject labels() throws Exception {
        Class<?> type = apk.loadClass("xtr.keymapper.InputEventLabels");
        Object table = type.getMethod("getKeyLabels").invoke(type.getField("INSTANCE").get(null));
        JSONObject result = new JSONObject();
        for (Map.Entry<?, ?> entry : ((Map<?, ?>) table).entrySet()) {
            String name = (String) entry.getValue();
            if (name.startsWith("KEY_") && !name.equals("KEY_RESERVED"))
                result.put(entry.getKey().toString(), name);
        }
        return result;
    }

    private JSONObject options() throws Exception {
        return new JSONObject()
                .put("show_controls", settings.getBoolean("show_controls", false))
                .put("show_controls_opacity", (double) settings.getFloat("show_controls_opacity", 0.2f))
                .put("mouse_aim_shortcut_toggle", settings.getBoolean("mouse_aim_shortcut_toggle", true))
                .put("ctrl_mouse_wheel_zoom", settings.getBoolean("ctrl_mouse_wheel_zoom", false))
                .put("ctrl_drag_mouse_gesture", settings.getBoolean("ctrl_drag_mouse_gesture", true))
                .put("swipe_delay_ms", settings.getInt("swipe_delay_ms", 10))
                .put("shift_transition_ms", settings.getInt("shift_transition_ms", 100))
                .put("right_click_mouse_aim", settings.getBoolean("right_click_mouse_aim", true));
    }

    private Set<String> read(String name) {
        return profiles.getStringSet(name, Collections.emptySet());
    }

    private JSONObject snapshot(String pkg, String name) throws Exception {
        String bound = profiles.getString("designated_profile_" + pkg, "");
        String source = profiles.contains(name) ? name : bound;
        Set<String> lines = read(source);
        if (!lines.contains("APPLICATION " + pkg) || !compatible(lines)) {
            if (source.equals(name)) throw new IllegalStateException("Incompatible profile name");
            lines = Collections.emptySet();
            source = "";
        }
        JSONObject paths = new JSONObject();
        TreeSet<String> ordered = new TreeSet<>(lines);
        for (String line : ordered) {
            if (line.startsWith("MACRO ")) {
                String id = line.split(" ")[1];
                paths.put(id, macros.getString(id, ""));
            }
        }
        JSONObject result = new JSONObject().put("source", source).put("bound", bound)
                .put("lines", new JSONArray(ordered)).put("macros", paths).put("options", options());
        byte[] revision = MessageDigest.getInstance("SHA-256")
                .digest(result.toString().getBytes(StandardCharsets.UTF_8));
        return result.put("revision", Base64.encodeToString(revision, Base64.NO_WRAP));
    }

    private static void commit(SharedPreferences.Editor editor) {
        if (!editor.commit()) throw new IllegalStateException("Could not commit preferences");
    }

    // Shell launches activate only Default. A blank physical profile boots
    // the application observer without assigning game keys to the launcher.
    private static Set<String> bootstrap() {
        return new HashSet<>(Arrays.asList("APPLICATION " + APP, "ENABLED", SEMANTICS,
                "WAYDROID_SHORTCUT PAUSE KEY_P", "WAYDROID_SHORTCUT EDITOR KEY_E",
                "WAYDROID_SHORTCUT SWITCH KEY_S", "WAYDROID_SHORTCUT BLOCK KEY_B",
                "WAYDROID_SHORTCUT AIM -", "WAYDROID_SHORTCUT GRAVE_AIM -"));
    }

    private JSONObject request(JSONObject request) throws Exception {
        String pkg = request.getString("package");
        if (!pkg.matches("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+") ||
                pkg.length() > 255 || pkg.equals(APP)) throw new IllegalArgumentException("Invalid application");
        String name = "WDH " + pkg;
        JSONObject current = snapshot(pkg, name);
        if (request.getString("action").equals("get")) return current.put("labels", labels());
        if (!request.getString("action").equals("put")) throw new IllegalArgumentException("Unknown action");
        if (!current.getString("revision").equals(request.getString("revision")))
            return new JSONObject().put("error", "changed");

        JSONArray input = request.getJSONArray("lines");
        Set<String> lines = new HashSet<>();
        JSONObject paths = request.getJSONObject("macros");
        SharedPreferences.Editor tracks = macros.edit();
        for (int i = 0; i < input.length(); i++) {
            String line = input.getString(i);
            if (line.startsWith("APPLICATION ") || line.indexOf('\n') >= 0 || !lines.add(line))
                throw new IllegalArgumentException("Invalid or duplicate line");
            if (line.startsWith("MACRO ")) {
                String id = line.split(" ")[1];
                String data = paths.getString(id);
                if (!id.matches("wdh_[a-f0-9]{32}") || data.isEmpty() ||
                        !macros.getString(id, data).equals(data))
                    throw new IllegalArgumentException("Invalid recording");
                apk.loadClass("xtr.keymapper.macro.Macro").getConstructor(String.class).newInstance(data);
                tracks.putString(id, data);
            }
        }
        lines.add("APPLICATION " + pkg);
        lines.add("ENABLED");
        if (!compatible(lines)) return new JSONObject().put("error", "invalid");

        JSONObject opt = request.getJSONObject("options");
        SharedPreferences.Editor config = settings.edit().putInt("input_mode", 2)
                .putBoolean("disable_auto_profile", false)
                .putFloat("show_controls_opacity", (float) opt.getDouble("show_controls_opacity"))
                .putInt("swipe_delay_ms", opt.getInt("swipe_delay_ms"))
                .putInt("shift_transition_ms", opt.getInt("shift_transition_ms"));
        for (String key : new String[] {"show_controls", "mouse_aim_shortcut_toggle",
                "ctrl_mouse_wheel_zoom", "ctrl_drag_mouse_gesture", "right_click_mouse_aim"})
            config.putBoolean(key, opt.getBoolean(key));

        SharedPreferences.Editor update = profiles.edit();
        Set<String> initial = read("Default");
        boolean auto = initial.isEmpty() || (initial.contains("ENABLED") && compatible(initial));
        if (initial.isEmpty()) update.putStringSet("Default", bootstrap());
        update.putStringSet(name, lines).putString("designated_profile_" + pkg, name);
        // References are published last, so a failed import cannot break an
        // existing profile or replace the contents of one of its recordings.
        commit(tracks);
        commit(config);
        commit(update);
        return new JSONObject().put("name", name).put("auto", auto);
    }

    private static JSONObject receive(LocalSocket client) throws Exception {
        client.setSoTimeout(8000);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        while (bytes.size() < MAX_BYTES) {
            int n = client.getInputStream().read(buf);
            if (n < 0) break;
            bytes.write(buf, 0, n);
            if (buf[n - 1] == '\n') return new JSONObject(bytes.toString("UTF-8"));
        }
        throw new IllegalArgumentException("Invalid request length");
    }

    public static void main(String[] args) throws Exception {
        enterApp();
        Looper.prepareMainLooper();
        int fd = Integer.parseInt(System.getenv("ANDROID_SOCKET_wdh_xtprofiles"));
        try (ParcelFileDescriptor descriptor = ParcelFileDescriptor.adoptFd(fd);
             LocalServerSocket server = new LocalServerSocket(descriptor.getFileDescriptor());
             LocalSocket client = server.accept()) {
            if (client.getPeerCredentials().getUid() != 2000) return;
            JSONObject result;
            try {
                result = new XtProfiles().request(receive(client));
            } catch (Exception e) {
                Log.e("wdh-xtprofiles", "Profile request failed", e);
                result = new JSONObject().put("error", "failed");
            }
            client.getOutputStream().write((result.toString() + "\n").getBytes(StandardCharsets.UTF_8));
        }
    }
}

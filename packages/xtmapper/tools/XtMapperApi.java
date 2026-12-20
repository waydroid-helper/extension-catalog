package org.waydroid.helper;

import dalvik.system.PathClassLoader;

import org.json.JSONObject;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.Set;

/** The only dependency on the pinned c0e409be APK's Kotlin/NDK implementation. */
final class XtMapperApi {
    static final String PHYSICAL = "KEY_SEMANTICS 1 PHYSICAL_EVDEV";

    private final ClassLoader apk = new PathClassLoader(AppIdentity.APK, getClass().getClassLoader());
    private final Object parser;
    private final Method parse;
    private final Method nativeReady;
    private final Constructor<?> macro;

    XtMapperApi() throws Exception {
        Class<?> type = apk.loadClass("xtr.keymapper.keymap.KeymapProfiles");
        parser = type.getField("Companion").get(null);
        parse = parser.getClass().getMethod("parse", Set.class);
        nativeReady = parse.getReturnType().getMethod("isNativeWaylandReady$app");
        macro = apk.loadClass("xtr.keymapper.macro.Macro").getConstructor(String.class);
    }

    boolean compatible(Set<String> lines) throws Exception {
        return lines.contains(PHYSICAL) && (boolean) nativeReady.invoke(parse.invoke(parser, lines));
    }

    void validateMacro(String data) throws Exception {
        macro.newInstance(data);
    }

    JSONObject labels() throws Exception {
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
}

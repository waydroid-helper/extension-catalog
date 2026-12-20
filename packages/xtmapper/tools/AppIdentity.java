package org.waydroid.helper;

import android.system.Os;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;

/** The user, UID and all paths are derived on the device, never from a request. */
final class AppIdentity {
    static final String PACKAGE = "xtr.keymapper.debug";
    static final String APK = "/system/app/XtMapper/XtMapper.apk";
    private static final int PER_USER_RANGE = 100000;

    final int user;
    final File preferences;

    private AppIdentity(int user) {
        this.user = user;
        preferences = new File("/data/user/" + user + "/" + PACKAGE + "/shared_prefs");
    }

    private static int query(String prefix, String... args) throws Exception {
        Process process = new ProcessBuilder(args).start();
        int found = -1;
        try (BufferedReader lines = new BufferedReader(new InputStreamReader(process.getInputStream()))) {
            String line;
            while ((line = lines.readLine()) != null) {
                if (line.startsWith(prefix)) {
                    found = Integer.parseInt(line.substring(prefix.length()).trim());
                }
            }
        }
        if (process.waitFor() != 0 || found < 0) throw new IOException("Cannot identify XtMapper");
        return found;
    }

    @SuppressWarnings("deprecation") // Permanent credential drop on API 30+, not an effective UID switch.
    static AppIdentity enter() throws Exception {
        int user = query("", "/system/bin/cmd", "activity", "get-current-user");
        int uid = query("package:" + APK + "=" + PACKAGE + " uid:",
                "/system/bin/cmd", "package", "list", "packages", "--user", Integer.toString(user),
                "-f", "-U", PACKAGE);
        int appId = uid % PER_USER_RANGE;
        if (uid / PER_USER_RANGE != user || appId < 10000 || appId > 19999) {
            throw new IOException("Expected the system XtMapper package for the active user");
        }
        Os.setgid(uid);
        Os.setuid(uid);
        if (Os.getuid() != uid || Os.getgid() != uid || Os.geteuid() != uid || Os.getegid() != uid)
            throw new IOException("App identity unavailable");
        return new AppIdentity(user);
    }
}

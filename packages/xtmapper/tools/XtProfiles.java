package org.waydroid.helper;

import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.os.ParcelFileDescriptor;
import android.util.Log;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** One request per init process. Only adb shell can reach the init-owned socket. */
public final class XtProfiles {
    private static final int MAX_BYTES = 1024 * 1024;

    private static JSONObject receive(LocalSocket client) throws Exception {
        client.setSoTimeout(8000);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        while (bytes.size() < MAX_BYTES) {
            int n = client.getInputStream().read(buf, 0, Math.min(buf.length, MAX_BYTES - bytes.size()));
            if (n < 0) break;
            bytes.write(buf, 0, n);
            if (buf[n - 1] == '\n') return new JSONObject(bytes.toString("UTF-8"));
        }
        throw new IOException("Invalid request length");
    }

    public static void main(String[] args) throws Exception {
        // Resolve the system package and drop privileges before accepting input.
        AppIdentity app = AppIdentity.enter();
        int fd = Integer.parseInt(System.getenv("ANDROID_SOCKET_wdh_xtprofiles"));
        try (ParcelFileDescriptor descriptor = ParcelFileDescriptor.adoptFd(fd);
             LocalServerSocket server = new LocalServerSocket(descriptor.getFileDescriptor());
             LocalSocket client = server.accept()) {
            if (client.getPeerCredentials().getUid() != 2000) return;
            JSONObject result;
            try {
                JSONObject request = receive(client);
                ProfileStore store = new ProfileStore(app.user, app.preferences, new XtMapperApi());
                result = store.request(request);
            } catch (Exception e) {
                Log.e("wdh-xtprofiles", "Profile request failed", e);
                result = new JSONObject().put("error", "failed");
            }
            client.getOutputStream().write((result.toString() + "\n").getBytes(StandardCharsets.UTF_8));
        }
    }
}

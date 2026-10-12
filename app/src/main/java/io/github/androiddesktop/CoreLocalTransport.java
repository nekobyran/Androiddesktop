package io.github.androiddesktop;

import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.os.Process;
import java.io.DataOutputStream;
import java.io.IOException;

/** Kernel peer credentials establish core identity before any secret is sent. */
public final class CoreLocalTransport {
    public static final String CONTROL_SOCKET = "adesktop_core_control";
    private CoreLocalTransport() {}

    public static LocalSocket connectTrusted(String name, int readTimeoutMs) throws IOException {
        LocalSocket socket = new LocalSocket();
        try {
            socket.connect(new LocalSocketAddress(name, LocalSocketAddress.Namespace.ABSTRACT));
            int uid = socket.getPeerCredentials().getUid();
            if (uid != 0 && uid != Process.SYSTEM_UID && uid != Process.SHELL_UID) {
                throw new IOException("core socket has an unprivileged peer uid=" + uid);
            }
            socket.setSoTimeout(readTimeoutMs);
            return socket;
        } catch (IOException | RuntimeException error) {
            socket.close();
            throw error;
        }
    }

    public static LocalSocket connectStream(String name, String token, int readTimeoutMs) throws IOException {
        LocalSocket socket = connectTrusted(name, readTimeoutMs);
        try {
            DataOutputStream writer = new DataOutputStream(socket.getOutputStream());
            writer.writeUTF(token);
            writer.flush();
            return socket;
        } catch (IOException error) {
            socket.close();
            throw error;
        }
    }
}

package io.github.androiddesktop;

import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.os.Process;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructPollfd;
import java.io.Closeable;
import java.io.DataOutputStream;
import java.io.FileDescriptor;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.SocketTimeoutException;
import java.util.concurrent.atomic.AtomicLong;

/** Kernel peer credentials establish core identity before any secret is sent. */
public final class CoreLocalTransport {
    public static final String CONTROL_SOCKET = "adesktop_core_control";
    public interface SocketBroker {
        ParcelFileDescriptor connect(String name, int readTimeoutMs) throws IOException;
    }
    private static volatile SocketBroker socketBroker;
    private static final AtomicLong clientSequence = new AtomicLong(System.nanoTime());
    private CoreLocalTransport() {}

    public static void setSocketBroker(SocketBroker broker) { socketBroker = broker; }

    public static Connection connectTrusted(String name, int readTimeoutMs) throws IOException {
        SocketBroker broker = socketBroker;
        if (broker != null) return new Connection(broker.connect(name, readTimeoutMs), readTimeoutMs);
        LocalSocket socket = new LocalSocket();
        try {
            // SO_RCVTIMEO only bounds reads. A blocking UNIX connect can hang when
            // an old core owns a full listen backlog, before any read timeout applies.
            socket.bind(new LocalSocketAddress("adesktop_client_" + Process.myPid() + "_" +
                clientSequence.getAndIncrement(), LocalSocketAddress.Namespace.ABSTRACT));
            int originalFlags = Connection.setNonBlocking(socket.getFileDescriptor());
            socket.connect(new LocalSocketAddress(name, LocalSocketAddress.Namespace.ABSTRACT));
            Connection.fcntl(socket.getFileDescriptor(), OsConstants.F_SETFL, originalFlags);
            int uid = socket.getPeerCredentials().getUid();
            if (uid != 0 && uid != Process.SYSTEM_UID && uid != Process.SHELL_UID) {
                throw new IOException("core socket has an unprivileged peer uid=" + uid);
            }
            socket.setSoTimeout(readTimeoutMs);
            return new Connection(socket);
        } catch (ErrnoException error) {
            socket.close();
            throw Connection.ioError(error);
        } catch (IOException | RuntimeException error) {
            socket.close();
            throw error;
        }
    }

    public static Connection connectStream(String name, String token, int readTimeoutMs) throws IOException {
        Connection socket = connectTrusted(name, readTimeoutMs);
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

    /** One owner for the duplex FD; the stream path stays in the kernel after Binder transfer. */
    public static final class Connection implements Closeable {
        private final LocalSocket local;
        private final ParcelFileDescriptor transferred;
        private final InputStream input;
        private final OutputStream output;
        private volatile boolean closed;
        private volatile int timeoutMs;

        private Connection(LocalSocket socket) throws IOException {
            local = socket;
            transferred = null;
            input = socket.getInputStream();
            output = socket.getOutputStream();
        }

        public Connection(ParcelFileDescriptor descriptor, int timeoutMs) throws IOException {
            local = null;
            transferred = descriptor;
            try {
                setNonBlocking(getFileDescriptor());
                setSoTimeout(timeoutMs);
            }
            catch (ErrnoException error) { descriptor.close(); throw ioError(error); }
            catch (IOException error) { descriptor.close(); throw error; }
            input = new InputStream() {
                private final StructPollfd[] poll = pollFor(OsConstants.POLLIN);
                @Override public int read() throws IOException {
                    byte[] one = new byte[1];
                    return read(one, 0, 1) < 0 ? -1 : one[0] & 0xff;
                }
                @Override public int read(byte[] data, int offset, int count) throws IOException {
                    if (count == 0) return 0;
                    try {
                        await(poll);
                        int size = Os.read(getFileDescriptor(), data, offset, count);
                        return size == 0 ? -1 : size;
                    } catch (ErrnoException error) { throw ioError(error); }
                }
                @Override public void close() throws IOException { Connection.this.close(); }
            };
            output = new OutputStream() {
                private final StructPollfd[] poll = pollFor(OsConstants.POLLOUT);
                @Override public void write(int value) throws IOException { write(new byte[] {(byte) value}); }
                @Override public void write(byte[] data, int offset, int count) throws IOException {
                    try {
                        while (count > 0) {
                            await(poll);
                            int size = Os.write(getFileDescriptor(), data, offset, count);
                            offset += size;
                            count -= size;
                        }
                    } catch (ErrnoException error) { throw ioError(error); }
                }
                @Override public void close() throws IOException { Connection.this.close(); }
            };
        }

        public InputStream getInputStream() { return input; }
        public OutputStream getOutputStream() { return output; }
        public FileDescriptor getFileDescriptor() {
            return local != null ? local.getFileDescriptor() : transferred.getFileDescriptor();
        }
        public void setSoTimeout(int timeoutMs) throws IOException {
            if (local != null) { local.setSoTimeout(timeoutMs); return; }
            this.timeoutMs = timeoutMs;
        }
        public int getSoTimeout() throws IOException {
            if (local != null) return local.getSoTimeout();
            return timeoutMs;
        }
        private StructPollfd[] pollFor(int events) {
            StructPollfd poll = new StructPollfd();
            poll.fd = getFileDescriptor();
            poll.events = (short) events;
            return new StructPollfd[] {poll};
        }
        private static int setNonBlocking(FileDescriptor descriptor) throws IOException, ErrnoException {
            int flags = fcntl(descriptor, OsConstants.F_GETFL, 0);
            fcntl(descriptor, OsConstants.F_SETFL, flags | OsConstants.O_NONBLOCK);
            return flags;
        }
        private static int fcntl(FileDescriptor descriptor, int command, int argument) throws IOException, ErrnoException {
            if (Build.VERSION.SDK_INT >= 30) return Os.fcntlInt(descriptor, command, argument);
            // libcore exposes this method since API 21; it entered the public SDK at API 30.
            try {
                java.lang.reflect.Method method = Os.class.getMethod("fcntlInt", FileDescriptor.class, int.class, int.class);
                return (Integer) method.invoke(null, descriptor, command, argument);
            } catch (ReflectiveOperationException error) { throw new IOException("Cannot configure core socket", error); }
        }
        private void await(StructPollfd[] poll) throws ErrnoException, IOException {
            if (closed) throw new IOException("core socket closed");
            int timeout = timeoutMs;
            if (Os.poll(poll, timeout == 0 ? -1 : timeout) == 0) {
                throw new SocketTimeoutException("core socket timed out");
            }
        }
        @Override public synchronized void close() throws IOException {
            if (closed) return;
            closed = true;
            if (local != null) { local.close(); return; }
            // Wake a decoder blocked in read before releasing its descriptor.
            try { Os.shutdown(getFileDescriptor(), OsConstants.SHUT_RDWR); }
            catch (ErrnoException error) {
                if (error.errno != OsConstants.ENOTCONN) throw ioError(error);
            } finally { transferred.close(); }
        }
        private static IOException ioError(ErrnoException error) {
            if (error.errno == OsConstants.EAGAIN) {
                SocketTimeoutException timeout = new SocketTimeoutException("core socket timed out");
                timeout.initCause(error);
                return timeout;
            }
            return new IOException(error);
        }
    }
}

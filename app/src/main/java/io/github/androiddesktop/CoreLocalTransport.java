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
import java.io.InterruptedIOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.SocketTimeoutException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/** Direct sockets verify kernel peer credentials; ADB relays verify the core peer before ready. */
public final class CoreLocalTransport {
    public static final String CONTROL_SOCKET = BuildConfig.DEBUG
            ? "adesktop_core_control_" + BuildConfig.APPLICATION_ID : "adesktop_core_control";
    public interface SocketBroker {
        ParcelFileDescriptor connect(String name, int readTimeoutMs) throws IOException;
    }
    /** Duplex supplied by an authenticated ADB relay. */
    public interface Duplex extends Closeable {
        InputStream getInputStream();
        OutputStream getOutputStream();
        int available() throws IOException;
        boolean isClosed();
    }
    /** Routes core sockets through the paired local adbd without a new listener. */
    public interface StreamBroker {
        boolean isActive();
        Connection connect(String name, int readTimeoutMs) throws IOException;
    }
    private static volatile SocketBroker socketBroker;
    private static volatile StreamBroker streamBroker;
    private static final AtomicLong clientSequence = new AtomicLong(System.nanoTime());
    private CoreLocalTransport() {}

    public static void setSocketBroker(SocketBroker broker) { socketBroker = broker; }
    public static void setStreamBroker(StreamBroker broker) { streamBroker = broker; }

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
            try {
                socket.connect(new LocalSocketAddress(name, LocalSocketAddress.Namespace.ABSTRACT));
            } catch (IOException error) {
                socket.close();
                StreamBroker stream = streamBroker;
                if (stream != null && stream.isActive()) return stream.connect(name, readTimeoutMs);
                throw error;
            }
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

    public static Connection connectDuplex(Duplex duplex, int readTimeoutMs) throws IOException {
        if (duplex == null) throw new IOException("core duplex stream is null");
        return new Connection(duplex, readTimeoutMs);
    }

    /** One owner for the duplex; local/PFD paths stay in the kernel after Binder transfer. */
    public static final class Connection implements Closeable {
        private final LocalSocket local;
        private final ParcelFileDescriptor transferred;
        private final Duplex duplex;
        private final InputStream input;
        private final OutputStream output;
        private volatile boolean closed;
        private volatile int timeoutMs;

        private Connection(LocalSocket socket) throws IOException {
            local = socket;
            transferred = null;
            duplex = null;
            input = socket.getInputStream();
            output = socket.getOutputStream();
        }

        public Connection(ParcelFileDescriptor descriptor, int timeoutMs) throws IOException {
            local = null;
            transferred = descriptor;
            duplex = null;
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

        private Connection(Duplex duplex, int timeoutMs) throws IOException {
            local = null;
            transferred = null;
            this.duplex = duplex;
            this.timeoutMs = timeoutMs;
            input = new DuplexInput(duplex);
            output = new DuplexOutput(duplex);
        }

        public InputStream getInputStream() { return input; }
        public OutputStream getOutputStream() { return output; }
        boolean reusableControlRelay() {
            StreamBroker broker = streamBroker;
            return duplex != null && !closed && !duplex.isClosed() && socketBroker == null
                    && broker != null && broker.isActive();
        }
        public FileDescriptor getFileDescriptor() {
            if (local != null) return local.getFileDescriptor();
            if (transferred != null) return transferred.getFileDescriptor();
            return null;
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
            if (duplex != null) { duplex.close(); return; }
            if (local != null) { local.close(); return; }
            // Wake a decoder blocked in read before releasing its descriptor.
            try { Os.shutdown(getFileDescriptor(), OsConstants.SHUT_RDWR); }
            catch (ErrnoException error) {
                if (error.errno != OsConstants.ENOTCONN) throw ioError(error);
            } finally { transferred.close(); }
        }

        /**
         * ADB streams have no SO_RCVTIMEO. Bytes already queued by libadb are drained before EOF
         * is reported, so a peer close cannot drop the final response or frame tail.
         */
        private final class DuplexInput extends InputStream {
            private final Duplex stream;
            DuplexInput(Duplex stream) { this.stream = stream; }
            @Override public int read() throws IOException {
                byte[] one = new byte[1];
                int read = read(one, 0, 1);
                return read < 0 ? -1 : one[0] & 0xff;
            }
            @Override public int read(byte[] data, int offset, int count) throws IOException {
                if (count == 0) return 0;
                final long deadline = timeoutMs <= 0
                    ? Long.MAX_VALUE
                    : System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
                while (true) {
                    if (closed) return -1;
                    if (stream.isClosed()) return stream.getInputStream().read(data, offset, count);
                    final int available;
                    try {
                        available = stream.available();
                    } catch (IOException error) {
                        if (stream.isClosed()) return stream.getInputStream().read(data, offset, count);
                        throw error;
                    }
                    if (available > 0) {
                        return stream.getInputStream().read(data, offset, Math.min(count, available));
                    }
                    if (System.nanoTime() >= deadline) {
                        try { stream.close(); } catch (IOException ignored) { }
                        throw new SocketTimeoutException("core ADB relay timed out");
                    }
                    try {
                        Thread.sleep(5L);
                    } catch (InterruptedException error) {
                        Thread.currentThread().interrupt();
                        InterruptedIOException interrupted = new InterruptedIOException("core ADB relay interrupted");
                        interrupted.initCause(error);
                        throw interrupted;
                    }
                }
            }
            @Override public void close() throws IOException { Connection.this.close(); }
        }

        private final class DuplexOutput extends OutputStream {
            private final Duplex stream;
            DuplexOutput(Duplex stream) { this.stream = stream; }
            @Override public void write(int value) throws IOException { write(new byte[] {(byte) value}); }
            @Override public void write(byte[] data, int offset, int count) throws IOException {
                if (closed) throw new IOException("core ADB relay closed");
                stream.getOutputStream().write(data, offset, count);
            }
            @Override public void flush() throws IOException { stream.getOutputStream().flush(); }
            @Override public void close() throws IOException { Connection.this.close(); }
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

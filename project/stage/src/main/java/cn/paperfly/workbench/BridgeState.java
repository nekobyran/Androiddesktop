package cn.paperfly.workbench;

import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.RemoteException;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArraySet;

final class BridgeState {
    enum AttachResult { ATTACHED, PENDING, IN_USE, REJECTED }

    private static final class Connection {
        final IBinder binder;
        final BridgeSource source;

        final IExternalCanvas canvas;

        Connection(IBinder binder, BridgeSource source, IBinder canvas) {
            this.canvas = source == BridgeSource.SHELL ? IExternalCanvas.Stub.asInterface(canvas) : null;
            this.binder = binder;
            this.source = source;
        }
    }

    private static volatile Connection connection;
    // Guarded by the class monitor. A detached helper from a canceled launch cannot publish itself.
    private static UUID rootRequest;
    private static IBinder candidate;
    private static UUID shizukuRequest;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final CopyOnWriteArraySet<Runnable> LISTENERS = new CopyOnWriteArraySet<>();

    static synchronized AttachResult attach(IBinder incoming, int uid, String request, IBinder canvas) throws RemoteException {
        BridgeSource source = BridgeSource.standalone(uid);
        if (source == BridgeSource.NONE) return AttachResult.REJECTED;
        Connection current = liveConnection();
        if (current != null && current.binder == incoming && current.source == source) return AttachResult.ATTACHED;
        if (!sourceOf(current).allowsStandaloneAttach(source, shizukuRequest != null)) {
            // A standalone helper can retry if the pending UserService does not connect.
            return current == null ? AttachResult.PENDING : AttachResult.IN_USE;
        }
        if (source == BridgeSource.ROOT && request != null) {
            if (rootRequest == null || !rootRequest.toString().equals(request)) return AttachResult.REJECTED;
            if (candidate != null && candidate != incoming) return AttachResult.IN_USE;
            candidate = incoming;
            return AttachResult.PENDING;
        }
        publish(incoming, source, canvas);
        return AttachResult.ATTACHED;
    }

    static synchronized boolean beginRoot(UUID request) {
        if (rootRequest != null || shizukuRequest != null || liveConnection() != null) return false;
        rootRequest = request;
        return true;
    }

    static synchronized IBinder rootCandidate(UUID request) {
        return request.equals(rootRequest) ? candidate : null;
    }

    static synchronized boolean confirmRoot(UUID request, IBinder verified) throws RemoteException {
        if (verified == null || verified != rootCandidate(request) || liveConnection() != null) return false;
        publish(verified, BridgeSource.ROOT, null);
        cancelRoot(request);
        return true;
    }

    static synchronized void cancelRoot(UUID request) {
        if (!request.equals(rootRequest)) return;
        rootRequest = null;
        candidate = null;
    }

    static synchronized boolean beginShizuku(UUID request) {
        if (shizukuRequest != null || rootRequest != null || liveConnection() != null) return false;
        shizukuRequest = request;
        return true;
    }

    static synchronized boolean attachShizuku(UUID request, IBinder incoming) throws RemoteException {
        if (!sourceOf(liveConnection()).allowsShizukuAttach(request.equals(shizukuRequest))) return false;
        if (incoming == null || !IWorkbenchService.DESCRIPTOR.equals(incoming.getInterfaceDescriptor())) return false;
        publish(incoming, BridgeSource.SHIZUKU, null);
        cancelShizuku(request);
        return true;
    }

    static synchronized void cancelShizuku(UUID request) {
        if (request.equals(shizukuRequest)) shizukuRequest = null;
    }

    private static void publish(IBinder incoming, BridgeSource source, IBinder canvas) throws RemoteException {
        if (!incoming.pingBinder()) throw new RemoteException("辅助进程未响应");
        Connection next = new Connection(incoming, source, canvas);
        incoming.linkToDeath(() -> {
            synchronized (BridgeState.class) {
                if (connection == next) {
                    connection = null;
                    if (next.source == BridgeSource.SHELL) DesktopGestureSettings.disconnected();
                    announce();
                }
            }
        }, 0);
        connection = next;
        announce();
    }

    private static Connection liveConnection() {
        Connection current = connection;
        if (current == null) return null;
        if (!current.binder.isBinderAlive()) {
            synchronized (BridgeState.class) {
                if (connection == current) {
                    connection = null;
                    if (current.source == BridgeSource.SHELL) DesktopGestureSettings.disconnected();
                    announce();
                }
            }
            return null;
        }
        return current;
    }

    private static BridgeSource sourceOf(Connection current) {
        return current == null ? BridgeSource.NONE : current.source;
    }

    static boolean readyFrom(BridgeSource source) {
        return sourceOf(liveConnection()) == source;
    }

    static IExternalCanvas canvas() {
        Connection current = liveConnection();
        return current == null ? null : current.canvas;
    }

    static IWorkbenchService service() {
        Connection current = liveConnection();
        return current == null ? null : IWorkbenchService.Stub.asInterface(current.binder);
    }
    static void add(Runnable listener) { LISTENERS.add(listener); MAIN.post(listener); }
    static void remove(Runnable listener) { LISTENERS.remove(listener); }
    private static void announce() { for (Runnable listener : LISTENERS) MAIN.post(listener); }
}

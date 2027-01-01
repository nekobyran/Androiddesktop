package cn.paperfly.workbench;

import android.annotation.SuppressLint;
import android.os.Build;
import android.os.IBinder;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructPollfd;
import java.util.TimeZone;

/**
 * Service-side bounded streaming reader of IMMS critical state, invoked only on the background
 * layout worker after a tap on a focused external-display window configured for phone IME.
 */
final class LivePhoneImeRecovery {
    private static final long TOTAL_TIMEOUT_MS = 160L;
    private static final String[] CRITICAL_DUMP_ARGS = {"--dump-priority", "CRITICAL"};

    private LivePhoneImeRecovery() {}

    @SuppressLint("PrivateApi")
    static PhoneImeRecovery.Snapshot read(int display, int user, String pkg) {
        if (!PhoneImeRecovery.supported(Build.VERSION.SDK_INT)) return null;
        if (display <= 0 || user < 0 || pkg == null || pkg.isEmpty()) return null;
        try {
            IBinder imms = (IBinder) Class.forName("android.os.ServiceManager")
                    .getMethod("getService", String.class).invoke(null, "input_method");
            if (imms == null) return null;
            ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createPipe();
            try (ParcelFileDescriptor reader = pipe[0]) {
                try (ParcelFileDescriptor writer = pipe[1]) {
                    imms.dumpAsync(writer.getFileDescriptor(), CRITICAL_DUMP_ARGS);
                }
                return streamParse(reader, display, user, pkg);
            }
        } catch (Exception | LinkageError unsupported) {
            return null;
        }
    }

    private static PhoneImeRecovery.Snapshot streamParse(ParcelFileDescriptor reader,
                                                         int display, int user, String pkg) throws Exception {
        StructPollfd poll = new StructPollfd();
        poll.fd = reader.getFileDescriptor();
        poll.events = (short) OsConstants.POLLIN;
        StructPollfd[] polls = new StructPollfd[]{poll};

        PhoneImeRecovery.StreamDecoder decoder =
                new PhoneImeRecovery.StreamDecoder(display, user, pkg, TimeZone.getDefault());
        byte[] chunk = new byte[8192];
        long deadline = SystemClock.uptimeMillis() + TOTAL_TIMEOUT_MS;

        while (true) {
            long remaining = deadline - SystemClock.uptimeMillis();
            if (remaining <= 0) return null;
            int ready = Os.poll(polls, (int) remaining);
            if (ready <= 0) return null;
            int n = Os.read(poll.fd, chunk, 0, chunk.length);
            if (n <= 0) break;
            if (!decoder.feed(chunk, n)) return null;
        }
        return decoder.finish();
    }
}

package io.github.androiddesktop;

import android.annotation.SuppressLint;
import android.os.Process;
import android.system.Os;

import java.io.BufferedReader;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;

/** Main-process CPU time for one verified display owner. Times are in milliseconds. */
final class TaskCpuSample {
    private static final long IDLE_CORE_PERCENT = 3;
    final long started;
    final long cpuMs;
    final long elapsedMs;

    TaskCpuSample(long started, long cpuMs, long elapsedMs) {
        this.started = started;
        this.cpuMs = cpuMs;
        this.elapsedMs = elapsedMs;
    }

    boolean busySince(TaskCpuSample previous) {
        return busySince(previous, IDLE_CORE_PERCENT);
    }

    // Brief work such as a file index update should not demote an otherwise
    // responsive task to Android's cached-process class under memory pressure.
    boolean warrantsSleepSince(TaskCpuSample previous) {
        return busySince(previous, elapsedMs - previous.elapsedMs >= 60_000L ? IDLE_CORE_PERCENT : 10L);
    }

    private boolean busySince(TaskCpuSample previous, long threshold) {
        return started != previous.started
                || (cpuMs - previous.cpuMs) * 100 >= (elapsedMs - previous.elapsedMs) * threshold;
    }

    // Read only the named display owner's process, using the kernel's clock
    // rate as in AOSP ProcessCpuTracker. No per-frame work or persistent poller.
    @SuppressLint("PrivateApi")
    static TaskCpuSample read(String pkg, int userId) throws Exception {
        final Method pidsForCommands = Process.class.getMethod("getPidsForCommands", String[].class);
        final int[] pids = (int[]) pidsForCommands.invoke(null, (Object) new String[] {pkg});
        if (pids == null) return null;
        for (int pid : pids) {
            final String path = "/proc/" + pid;
            if (Os.stat(path).st_uid / 100000 != userId) continue;
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                    new FileInputStream(path + "/stat"), StandardCharsets.US_ASCII))) {
                final String stat = reader.readLine();
                if (stat == null) continue;
                // Field 3 starts after the parenthesized command. Fields 14/15
                // are user/system time and 22 is the process start tick.
                final String[] fields = stat.substring(stat.lastIndexOf(')') + 2).split(" ");
                final long ticks = Long.parseLong(fields[11]) + Long.parseLong(fields[12]);
                final long hz = Os.sysconf(android.system.OsConstants._SC_CLK_TCK);
                return new TaskCpuSample(Long.parseLong(fields[19]), ticks * 1000L / hz, android.os.SystemClock.uptimeMillis());
            }
        }
        return null;
    }
}

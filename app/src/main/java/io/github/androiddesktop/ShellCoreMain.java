package io.github.androiddesktop;

import android.os.Process;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Minimal shell-UID entry point for app_process/dalvikvm.
 *
 * This class intentionally avoids Kotlin and Androiddesktop application classes so an OEM runtime
 * only needs this class plus bootclasspath classes to start the persistent core from base.apk.
 */
public final class ShellCoreMain {
    private static final String HOST = "127.0.0.1";
    private static final int PORT = 38388;
    private static final Pattern TOKEN_PATTERN = Pattern.compile("[A-Za-z0-9_-]{40,64}");
        private static final Pattern PACKAGE_PATTERN = Pattern.compile("[A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)+");
    private static final Pattern COMPONENT_PATTERN = Pattern.compile("[A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)+/[A-Za-z0-9_.$]+");


    private ShellCoreMain() {}

    public static void main(String[] args) throws Exception {
        final String expectedToken = args != null && args.length > 0 ? args[0].trim() : "";
        if (!TOKEN_PATTERN.matcher(expectedToken).matches()) {
            throw new IllegalArgumentException("missing or invalid core auth token");
        }

        try (ServerSocket server = new ServerSocket()) {
            server.setReuseAddress(true);
            server.bind(new InetSocketAddress(InetAddress.getByName(HOST), PORT));
            System.out.println("ANDROIDDESKTOP_CORE_READY host=" + HOST + " port=" + PORT + " uid=" + Process.myUid());
            while (true) {
                final Socket accepted = server.accept();
                try (Socket client = accepted;
                     BufferedReader reader = new BufferedReader(new InputStreamReader(client.getInputStream(), StandardCharsets.UTF_8));
                     OutputStreamWriter writer = new OutputStreamWriter(client.getOutputStream(), StandardCharsets.UTF_8)) {
                    final String request = safe(reader.readLine());
                    final int delimiter = request.indexOf('|');
                    final String suppliedToken = delimiter > 0 ? request.substring(0, delimiter) : "";
                    final String command = delimiter > 0 ? request.substring(delimiter + 1) : "";
                    final String response = constantTimeEquals(expectedToken, suppliedToken)
                            ? handle(command)
                            : "ERR auth";
                    writer.write(response.replace('\n', ' '));
                    writer.write("\n");
                    writer.flush();
                } catch (Throwable error) {
                    System.err.println("core-client-error " + error.getClass().getSimpleName() + ": " + safe(error.getMessage()));
                }
            }
        }
    }

    private static String handle(String command) {
        final String[] parts = command.split("\\|", -1);
        final String operation = parts.length == 0 ? "" : parts[0];
        switch (operation) {
            case "ping":
                return "OK shellUid=" + Process.myUid() + " pid=" + Process.myPid();
            case "launch": {
                if (parts.length != 3) return "ERR usage launch|displayId|package";
                final Integer displayId = parseInt(parts[1]);
                final String pkg = validPackage(parts[2]);
                if (displayId == null) return "ERR invalid displayId";
                if (pkg == null) return "ERR invalid package";
                                final String component = resolveLauncherComponent(pkg);
                if (component == null) return "ERR launcher activity not found for " + pkg;
                return exec(
                        "/system/bin/am", "start", "-W",
                        "--user", "current",
                        "--display", String.valueOf(displayId),
                        "--activity-new-task",
                        "--activity-reset-task-if-needed",
                        "-n", component
                );

            }
            case "tap": {
                if (parts.length != 4) return "ERR usage tap|displayId|x|y";
                final Integer displayId = parseInt(parts[1]);
                final Integer x = parseInt(parts[2]);
                final Integer y = parseInt(parts[3]);
                if (displayId == null) return "ERR invalid displayId";
                if (x == null) return "ERR invalid x";
                if (y == null) return "ERR invalid y";
                return exec("/system/bin/input", "-d", String.valueOf(displayId), "tap", String.valueOf(x), String.valueOf(y));
            }
            case "key": {
                if (parts.length != 3) return "ERR usage key|displayId|keyCode";
                final Integer displayId = parseInt(parts[1]);
                final Integer keyCode = parseInt(parts[2]);
                if (displayId == null) return "ERR invalid displayId";
                if (keyCode == null) return "ERR invalid keyCode";
                return exec("/system/bin/input", "-d", String.valueOf(displayId), "keyevent", String.valueOf(keyCode));
            }
            default:
                return "ERR unknown command";
        }
    }

        private static String resolveLauncherComponent(String pkg) {
        final String[][] candidates = new String[][]{
                {"/system/bin/cmd", "package", "resolve-activity", "--brief", "--user", "current", "-a", "android.intent.action.MAIN", "-c", "android.intent.category.LAUNCHER", "-p", pkg},
                {"/system/bin/pm", "resolve-activity", "--brief", "-a", "android.intent.action.MAIN", "-c", "android.intent.category.LAUNCHER", pkg},
        };
        for (String[] candidate : candidates) {
            final String output = execCapture(candidate);
            if (output == null) continue;
            for (String line : output.split("\\R")) {
                final String trimmed = line.trim();
                if (COMPONENT_PATTERN.matcher(trimmed).matches()) return trimmed;
            }
        }
        return null;
    }

    private static String execCapture(String... argv) {
        try {
            final List<String> command = new ArrayList<>(argv.length);
            for (String value : argv) command.add(value);
            final java.lang.Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
            if (!waitForExit(process, 4_000L)) {
                process.destroy();
                return null;
            }
            if (process.exitValue() != 0) return null;
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                final StringBuilder text = new StringBuilder();
                String line;
                while ((line = reader.readLine()) != null && text.length() < 512) {
                    if (text.length() > 0) text.append('\n');
                    text.append(line);
                }
                return text.toString().trim();
            }
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String exec(String... argv) {

        try {
            final List<String> command = new ArrayList<>(argv.length);
            for (String value : argv) command.add(value);
            final java.lang.Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
            if (!waitForExit(process, 8_000L)) {
                process.destroy();
                return "ERR timeout " + (argv.length > 0 ? argv[0] : "");
            }
            final String output;
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                final StringBuilder text = new StringBuilder();
                String line;
                while ((line = reader.readLine()) != null && text.length() < 400) {
                    if (text.length() > 0) text.append(' ');
                    text.append(line);
                }
                output = text.toString().trim();
            }
            if (process.exitValue() == 0) {
                return "OK " + limit(output, 320);
            }
            return "ERR exit=" + process.exitValue() + " " + limit(output, 320);
        } catch (Throwable error) {
            return "ERR " + error.getClass().getSimpleName() + ": " + safe(error.getMessage());
        }
    }

    private static boolean waitForExit(java.lang.Process process, long timeoutMs) {
        final long deadline = System.nanoTime() + timeoutMs * 1_000_000L;
        while (System.nanoTime() < deadline) {
            try {
                process.exitValue();
                return true;
            } catch (IllegalThreadStateException ignored) {
                try {
                    Thread.sleep(25L);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return false;
                }
            }
        }
        try {
            process.exitValue();
            return true;
        } catch (IllegalThreadStateException ignored) {
            return false;
        }
    }

    private static boolean constantTimeEquals(String expected, String actual) {
        return MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8), actual.getBytes(StandardCharsets.UTF_8));
    }

    private static String validPackage(String value) {
        final String trimmed = safe(value).trim();
        return PACKAGE_PATTERN.matcher(trimmed).matches() ? trimmed : null;
    }

    private static Integer parseInt(String value) {
        try {
            return Integer.valueOf(value);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String safe(String value) {
        return value == null ? "" : value;
    }

    private static String limit(String value, int max) {
        return value.length() <= max ? value : value.substring(0, max);
    }
}

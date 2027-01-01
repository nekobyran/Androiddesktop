package cn.paperfly.workbench;

import android.content.Context;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.UUID;

final class Activation {
    // Wrap the bootstrap body in a function invoked on the final line so truncated base64
    // decoder output triggers an EOF syntax error in sh instead of executing partial commands.
    static final String USB_BOOTSTRAP_SCRIPT = "run() {\n"
            + "CR=$(printf '\\r')\n"
            + "find_apk() {\n"
            + "  while IFS= read -r L || [ -n \"$L\" ]; do\n"
            + "    L=${L%\"$CR\"}\n"
            + "    case \"$L\" in\n"
            + "      package:*) printf '%s\\n' \"${L#package:}\"; return 0 ;;\n"
            + "    esac\n"
            + "  done\n"
            + "  return 1\n"
            + "}\n"
            + "APK=$(pm path " + BuildConfig.APPLICATION_ID + " | find_apk)\n"
            + "if [ -n \"$APK\" ] && SCRIPT=$(unzip -p \"$APK\" assets/activate.sh) && [ -n \"$SCRIPT\" ]; then\n"
            + "  printf '%s\\n' \"$SCRIPT\" | sh\n"
            + "else\n"
            + "  exit 1\n"
            + "fi\n"
            + "}\n"
            + "run\n";
    // Outer double quotes + Base64 payload keep the copied command free of cross-shell metacharacters
    // (', ", $, \, `, %, !, ^, ;) across Windows cmd.exe, PowerShell 5.1/7, Git Bash, and macOS/Linux.
    static final String COMMAND = "adb shell \"echo "
            + Base64.getEncoder().encodeToString(USB_BOOTSTRAP_SCRIPT.getBytes(StandardCharsets.UTF_8))
            + " | base64 -d | sh\"";
    // PowerShell only runs adb from the current platform-tools folder with an explicit path.
    static final String WINDOWS_COMMAND = ".\\adb.exe" + COMMAND.substring("adb".length());
    private Activation() {}

    // Keep the file available to USB launchers shipped before APK assets were supported.
    static void writeScript(Context context) throws IOException {
        File dir = context.getExternalFilesDir(null);
        if (dir == null) throw new IOException("应用文件目录不可用，请解锁设备后重试");
        byte[] expected = scriptBody(context).getBytes(StandardCharsets.UTF_8);
        File target = new File(dir, "activate.sh");
        if (target.isFile() && target.length() == expected.length) {
            try (java.io.FileInputStream in = new java.io.FileInputStream(target)) {
                byte[] existing = new byte[expected.length];
                int offset = 0;
                while (offset < existing.length) {
                    int count = in.read(existing, offset, existing.length - offset);
                    if (count < 0) break;
                    offset += count;
                }
                if (offset == existing.length && java.util.Arrays.equals(existing, expected)) return;
            } catch (IOException ignored) {}
        }
        File temporary = new File(dir, "activate.sh.tmp");
        try (FileOutputStream out = new FileOutputStream(temporary)) {
            out.write(expected);
            out.getFD().sync();
        }
        if (!temporary.renameTo(target)) throw new IOException("无法生成 USB 激活脚本");
    }

    static String scriptBody(Context context) throws IOException {
        try (InputStream script = context.getAssets().open("activate.sh")) {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            for (int count; (count = script.read(buffer)) != -1; ) bytes.write(buffer, 0, count);
            return new String(bytes.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    static String rootScriptBody(UUID request) {
        // Never execute the USB script or follow files in the shell-owned temporary directory as root.
        return "PATH=/system/bin; export PATH\n"
                + "[ \"$(id -u)\" = 0 ] || exit 41\n"
                + "APK=$(pm path --user 0 " + BuildConfig.APPLICATION_ID + " | sed -n 's/^package://p' | head -n 1)\n"
                + "[ -r \"$APK\" ] && [ -x /system/bin/app_process ] && [ -x /system/bin/nohup ] || exit 42\n"
                + "CLASSPATH=\"$APK\" /system/bin/nohup /system/bin/app_process /system/bin"
                + " cn.paperfly.workbench.StandaloneServer " + request + " >/dev/null 2>&1 </dev/null &\n";
    }
}

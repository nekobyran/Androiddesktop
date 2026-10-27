package io.github.androiddesktop;

import android.app.Instrumentation;
import android.app.UiAutomation;
import android.content.ComponentName;
import android.content.Intent;
import android.graphics.Rect;
import android.graphics.Bitmap;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.os.IBinder;
import android.os.IInterface;
import android.os.Parcel;
import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.system.Os;
import android.system.OsConstants;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.InputDevice;
import android.view.MotionEvent;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.ByteArrayOutputStream;
import java.io.FileOutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;
import java.util.ArrayList;
import java.io.IOException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import static org.junit.Assert.*;

/** Uses only public UI/system interfaces, so it also tests an installed signed release. */
public class ReleaseCoreUiRecoveryTest {
    private final String host = InstrumentationRegistry.getInstrumentation().getTargetContext().getPackageName();
    private static final Pattern DISPLAY = Pattern.compile("Display #(\\d+)");

    @Test public void fullUnixBacklogDoesNotBlockControlConnect() throws Exception {
        org.junit.Assume.assumeTrue(android.os.Build.VERSION.SDK_INT >= 30);
        Bundle args = InstrumentationRegistry.getArguments();
        org.junit.Assume.assumeTrue(args.containsKey("transportClass"));
        Class<?> transport = Class.forName(args.getString("transportClass"));
        Field broker = transport.getDeclaredField(args.getString("transportBroker"));
        broker.setAccessible(true);
        Object originalBroker = broker.get(null);
        // R8 can reorder parameters; the caller supplies its current mapping's shape.
        boolean intFirst = Boolean.parseBoolean(args.getString("transportIntFirst", "false"));
        Method connect = transport.getDeclaredMethod(args.getString("transportConnect"),
                intFirst ? int.class : String.class, intFirst ? String.class : int.class);
        connect.setAccessible(true);
        String name = "adesktop_backlog_test_" + android.os.Process.myPid() + "_" + System.nanoTime();
        ArrayList<LocalSocket> clients = new ArrayList<>();
        LocalServerSocket server = new LocalServerSocket(name);
        Thread worker = null;
        try {
            boolean full = false;
            for (int index = 0; index < 128; index++) {
                LocalSocket socket = new LocalSocket();
                socket.bind(new LocalSocketAddress(name + "_" + index, LocalSocketAddress.Namespace.ABSTRACT));
                int flags = Os.fcntlInt(socket.getFileDescriptor(), OsConstants.F_GETFL, 0);
                Os.fcntlInt(socket.getFileDescriptor(), OsConstants.F_SETFL, flags | OsConstants.O_NONBLOCK);
                try {
                    socket.connect(new LocalSocketAddress(name, LocalSocketAddress.Namespace.ABSTRACT));
                    clients.add(socket);
                } catch (IOException saturated) {
                    socket.close();
                    full = true;
                    break;
                }
            }
            assertTrue("The fixture must fill the real UNIX listen backlog", full && clients.size() >= 8);
            broker.set(null, null);
            CountDownLatch finished = new CountDownLatch(1);
            AtomicReference<Throwable> outcome = new AtomicReference<>();
            worker = new Thread(() -> {
                try {
                    Object connection = intFirst ? connect.invoke(null, 80, name) : connect.invoke(null, name, 80);
                    ((java.io.Closeable) connection).close();
                } catch (java.lang.reflect.InvocationTargetException error) {
                    outcome.set(error.getCause());
                } catch (Exception error) {
                    outcome.set(error);
                } finally { finished.countDown(); }
            }, "Androiddesktop-test-full-backlog");
            worker.setDaemon(true);
            worker.start();
            assertTrue("A full UNIX backlog must not block core startup beyond the caller's budget", finished.await(800, TimeUnit.MILLISECONDS));
            assertTrue("Backlog saturation must report an I/O result", outcome.get() instanceof IOException);
        } finally {
            server.close();
            for (LocalSocket socket : clients) socket.close();
            if (worker != null) worker.join(1000);
            broker.set(null, originalBroker);
        }
    }

    @Test public void authorizedSetupControlStartsARealShizukuWindow() throws Exception {
        Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
        instrumentation.getTargetContext().startActivity(new Intent()
                .setComponent(new ComponentName(host, "io.github.androiddesktop.MainActivity"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP));
        UiAutomation automation = instrumentation.getUiAutomation();
        automation.setServiceInfo(withWindows(automation));
        touch(automation, await(automation, "androiddesktop-dock-launcher", false, true), false);
        touch(automation, await(automation, "启动 设置 · androiddesktop-launch-app-io.github.androiddesktop.internal.settings", false, true), false);
        touch(automation, await(automation, "桌面", true, true), false);
        selectChoice(automation, "桌面显示模式", "Desktop 桌面模式");
        touch(automation, await(automation, "窗口", true, true), false);
        selectChoice(automation, "特权通道", "Shizuku / Sui");
        AccessibilityNodeInfo title = await(automation, "androiddesktop-window-title", false, true);
        if (title != null && !"设置".contentEquals(title.getText() == null ? "" : title.getText())) title = null;
        assertNotNull("Settings title must be visible", title);
        touch(automation, find(title.getParent().getParent(), "关闭", false), false);
        Thread.sleep(400);
        touch(automation, await(automation, "androiddesktop-dock-launcher", false, true), false);
        touch(automation, await(automation, "启动 Shizuku · androiddesktop-launch-app-moe.shizuku.privileged.api", false, true), false);
        long deadline = SystemClock.uptimeMillis() + 45000;
        boolean startClicked = false;
        while (SystemClock.uptimeMillis() < deadline) {
            int display = shizukuDisplay(automation);
            if (display > 0) {
                Bundle result = new Bundle();
                result.putString("stream", "CORE_UI_READY displayId=" + display + " startControlClicked=" + startClicked + "\n");
                instrumentation.sendStatus(0, result);
                return;
            }
            AccessibilityNodeInfo root = automation.getRootInActiveWindow();
            AccessibilityNodeInfo start = find(root, "androiddesktop-guide-shizuku", false);
            if (!startClicked && start != null) {
                start.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SHOW_ON_SCREEN.getId());
                Thread.sleep(200);
                start = await(automation, "androiddesktop-guide-shizuku", false, true);
                touch(automation, start, false);
                startClicked = true;
            }
            Thread.sleep(250);
        }
        if (InstrumentationRegistry.getArguments().containsKey("bridgeClass")) recordCoreDiagnostics(instrumentation);
        fail("Authorized core setup did not place Shizuku in a non-default display; startControlClicked=" + startClicked);
    }

    @Test public void childActivityStaysInItsDesktopWindow() throws Exception {
        org.junit.Assume.assumeTrue(android.os.Build.VERSION.SDK_INT >= 30);
        Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
        UiAutomation automation = instrumentation.getUiAutomation();
        runShell(automation, "am force-stop moe.shizuku.privileged.api");
        authorizedSetupControlStartsARealShizukuWindow();
        int display = shizukuDisplay(automation);
        assertTrue(display > 0);
        // Cross-display activation must not depend on screen coordinates: the
        // embedded window is still settling right after launch. ACTION_CLICK
        // addresses the node inside its own window, which is what this test covers.
        assertTrue("The embedded Shizuku settings action must accept cross-display ACTION_CLICK",
                clickShizukuSettings(automation, display));
        boolean childReady = false;
        long deadline = SystemClock.uptimeMillis() + 6000;
        int actualChildDisplay = -1;
        while (!childReady && SystemClock.uptimeMillis() < deadline) {
            actualChildDisplay = shizukuChildDisplay(automation);
            childReady = actualChildDisplay == display;
            if (!childReady) Thread.sleep(80);
        }
        assertTrue("Embedded SettingsActivity did not open in the desktop window; expectedDisplay="
                        + display + " actualChildDisplay=" + actualChildDisplay,
                childReady);
        Thread.sleep(1000);
        actualChildDisplay = shizukuChildDisplay(automation);
        assertEquals("The child left its desktop window after the display transition settled",
                display, actualChildDisplay);
        assertNotNull("The desktop must remain visible on the default display",
                await(automation, "androiddesktop-dock-launcher", false, true));
        Bundle result = new Bundle();
        result.putString("stream", "CHILD_TASK_RETAINED displayId=" + display + "\n");
        instrumentation.sendStatus(0, result);
        Bitmap screenshot = automation.takeScreenshot();
        assertNotNull(screenshot);
        File folder = new File(instrumentation.getTargetContext().getExternalFilesDir(null), "verification");
        assertTrue(folder.isDirectory() || folder.mkdirs());
        try (FileOutputStream output = new FileOutputStream(new File(folder, "child-task-retained.png"))) {
            assertTrue(screenshot.compress(Bitmap.CompressFormat.PNG, 100, output));
        } finally { screenshot.recycle(); }
        touch(automation, await(automation, "关闭", false, true), false);
        deadline = SystemClock.uptimeMillis() + 6000;
        int remaining = shizukuChildDisplay(automation);
        while (remaining != -1 && SystemClock.uptimeMillis() < deadline) {
            Thread.sleep(80);
            remaining = shizukuChildDisplay(automation);
        }
        assertEquals("Closing the window must remove its child task, including from the phone display", -1, remaining);
    }

    private void runShell(UiAutomation automation, String commandText) throws Exception {
        try (ParcelFileDescriptor command = automation.executeShellCommand(commandText);
             java.io.InputStream output = new ParcelFileDescriptor.AutoCloseInputStream(command)) {
            byte[] buffer = new byte[128];
            while (output.read(buffer) != -1) { /* Wait until the fixture/input command completes. */ }
        }
    }

    private AccessibilityNodeInfo findShizukuSettings(AccessibilityNodeInfo node) {
        if (node == null) return null;
        String description = String.valueOf(node.getContentDescription());
        if ("moe.shizuku.privileged.api".contentEquals(String.valueOf(node.getPackageName())) &&
                ("设置".equals(description) || "Settings".equals(description))) return node;
        for (int index = 0; index < node.getChildCount(); index++) {
            AccessibilityNodeInfo found = findShizukuSettings(node.getChild(index));
            if (found != null) return found;
        }
        return null;
    }

    /**
     * Activates the settings action from inside its own display. The target node
     * or its nearest clickable ancestor receives ACTION_CLICK, so no screen
     * coordinate lands on the phone display while the embedded window animates.
     */
    private boolean clickShizukuSettings(UiAutomation automation, int display) throws Exception {
        AccessibilityNodeInfo settings = awaitSettingsNode(automation, display);
        for (AccessibilityNodeInfo node = settings; node != null; node = node.getParent()) {
            if (node.isClickable() && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true;
        }
        return false;
    }

    private AccessibilityNodeInfo awaitSettingsNode(UiAutomation automation, int display) throws Exception {
        long deadline = SystemClock.uptimeMillis() + 6000;
        while (SystemClock.uptimeMillis() < deadline) {
            android.util.SparseArray<java.util.List<android.view.accessibility.AccessibilityWindowInfo>> all =
                    automation.getWindowsOnAllDisplays();
            java.util.List<android.view.accessibility.AccessibilityWindowInfo> windows = all == null ? null : all.get(display);
            if (windows != null) for (android.view.accessibility.AccessibilityWindowInfo window : windows) {
                AccessibilityNodeInfo found = findShizukuSettings(window.getRoot());
                if (found != null && found.isVisibleToUser()) return found;
            }
            Thread.sleep(100);
        }
        return null;
    }

    private int shizukuChildDisplay(UiAutomation automation) throws Exception {
        int display = 0;
        try (ParcelFileDescriptor command = automation.executeShellCommand("dumpsys activity activities");
             BufferedReader reader = new BufferedReader(new InputStreamReader(new ParcelFileDescriptor.AutoCloseInputStream(command)))) {
            String line;
            while ((line = reader.readLine()) != null) {
                Matcher header = DISPLAY.matcher(line);
                if (header.find()) display = Integer.parseInt(header.group(1));
                if (line.contains("ActivityRecord{") && line.contains("moe.shizuku.manager.settings.SettingsActivity")) return display;
            }
        }
        return -1;
    }

    @Test public void diagnoseCoreStartup() throws Exception {
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().containsKey("bridgeClass"));
        Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
        instrumentation.getTargetContext().startActivity(new Intent()
                .setComponent(new ComponentName(host, "io.github.androiddesktop.MainActivity"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP));
        Thread.sleep(3000);
        recordCoreDiagnostics(instrumentation);
    }

    @Test public void authorizedCoreCreatesAndReleasesVirtualDisplay() throws Exception {
        Bundle args = InstrumentationRegistry.getArguments();
        org.junit.Assume.assumeTrue(args.containsKey("bridgeClass"));
        Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
        instrumentation.getTargetContext().startActivity(new Intent()
                .setComponent(new ComponentName(host, "io.github.androiddesktop.MainActivity"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP));
        Thread.sleep(3000);
        Class<?> type = Class.forName(args.getString("bridgeClass"));
        Field singleton = type.getDeclaredField(args.getString("bridgeInstance"));
        singleton.setAccessible(true);
        Field serviceField = type.getDeclaredField(args.getString("bridgeService"));
        serviceField.setAccessible(true);
        Object service = serviceField.get(singleton.get(null));
        assertNotNull("The authorized Shizuku UserService must be connected", service);
        IBinder binder = ((IInterface) service).asBinder();
        String token = readCoreToken(instrumentation);
        String created = coreCommand(binder, token, "display-create|800|600|160|60");
        assertTrue(created, created.startsWith("OK trustedDisplay "));
        Matcher id = Pattern.compile("\\bdisplayId=(\\d+)").matcher(created);
        assertTrue(created, id.find());
        int displayId = Integer.parseInt(id.group(1));
        assertTrue("A new display must have a non-default id", displayId > 0);
        android.hardware.display.DisplayManager manager = instrumentation.getTargetContext()
                .getSystemService(android.hardware.display.DisplayManager.class);
        try {
            android.view.Display display = manager.getDisplay(displayId);
            assertNotNull("The framework must expose the actual created display", display);
            android.util.DisplayMetrics metrics = new android.util.DisplayMetrics();
            display.getRealMetrics(metrics);
            assertEquals(800, metrics.widthPixels);
            assertEquals(600, metrics.heightPixels);
            assertEquals(160, metrics.densityDpi);
            Bundle result = new Bundle();
            result.putString("stream", "VIRTUAL_DISPLAY_CREATED displayId=" + displayId
                    + " size=800x600 density=160\n");
            instrumentation.sendStatus(0, result);
        } finally {
            String released = coreCommand(binder, token, "display-release|" + displayId);
            assertTrue(released, released.startsWith("OK display released "));
        }
        long deadline = SystemClock.uptimeMillis() + 3000;
        while (manager.getDisplay(displayId) != null && SystemClock.uptimeMillis() < deadline) {
            Thread.sleep(50);
        }
        assertNull("Released display must disappear from DisplayManager", manager.getDisplay(displayId));
        Bundle result = new Bundle();
        result.putString("stream", "VIRTUAL_DISPLAY_RELEASED displayId=" + displayId + "\n");
        instrumentation.sendStatus(0, result);
    }

    private String coreCommand(IBinder service, String token, String command) throws Exception {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        ParcelFileDescriptor socket;
        try {
            data.writeInterfaceToken("io.github.androiddesktop.IShizukuCoreService");
            data.writeString("adesktop_core_control");
            data.writeInt(8000);
            assertTrue("Shizuku socket transfer must be supported",
                    service.transact(IBinder.FIRST_CALL_TRANSACTION + 7, data, reply, 0));
            reply.readException();
            assertEquals("A connected core socket must be returned", 1, reply.readInt());
            socket = ParcelFileDescriptor.CREATOR.createFromParcel(reply);
        } finally { reply.recycle(); data.recycle(); }
        try (ParcelFileDescriptor connection = socket;
             java.io.InputStream input = new ParcelFileDescriptor.AutoCloseInputStream(
                     ParcelFileDescriptor.dup(connection.getFileDescriptor()));
             java.io.OutputStream output = new ParcelFileDescriptor.AutoCloseOutputStream(
                     ParcelFileDescriptor.dup(connection.getFileDescriptor()))) {
            output.write((token + "|" + command + "\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));
            output.flush();
            String response = new BufferedReader(new InputStreamReader(input,
                    java.nio.charset.StandardCharsets.UTF_8)).readLine();
            assertNotNull("Core command must return a response", response);
            return response.replace(token, "[redacted]");
        }
    }

    private String readCoreToken(Instrumentation instrumentation) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (FileInputStream input = new FileInputStream(new File(
                instrumentation.getTargetContext().getFilesDir(), "androiddesktop-core.token"))) {
            byte[] buffer = new byte[256];
            int count;
            while ((count = input.read(buffer)) != -1) bytes.write(buffer, 0, count);
        }
        return bytes.toString("UTF-8").trim();
    }

    private void recordCoreDiagnostics(Instrumentation instrumentation) throws Exception {
        Bundle args = InstrumentationRegistry.getArguments();
        Class<?> type = Class.forName(args.getString("bridgeClass"));
        Field singleton = type.getDeclaredField(args.getString("bridgeInstance"));
        singleton.setAccessible(true);
        Object bridge = singleton.get(null);
        Method summary = type.getDeclaredMethod(args.getString("bridgeDiagnostic"));
        summary.setAccessible(true);
        String token = readCoreToken(instrumentation);
        Bundle result = new Bundle();
        result.putString("stream", "CORE_BRIDGE " + summary.invoke(bridge).toString().replace(token, "[redacted]") + "\n");
        instrumentation.sendStatus(0, result);
        Field serviceField = type.getDeclaredField(args.getString("bridgeService"));
        serviceField.setAccessible(true);
        Object service = serviceField.get(bridge);
        if (service != null) {
            IBinder binder = ((IInterface) service).asBinder();
            FutureTask<String> call = new FutureTask<>(() -> {
                Parcel data = Parcel.obtain();
                Parcel reply = Parcel.obtain();
                try {
                    data.writeInterfaceToken("io.github.androiddesktop.IShizukuCoreService");
                    binder.transact(IBinder.FIRST_CALL_TRANSACTION + 3, data, reply, 0);
                    reply.readException();
                    return reply.readString();
                } finally { reply.recycle(); data.recycle(); }
            });
            Thread worker = new Thread(call, "Androiddesktop-test-core-state");
            worker.setDaemon(true);
            worker.start();
            try {
                result.putString("stream", "CORE_SERVICE " + call.get(2000, TimeUnit.MILLISECONDS).replace(token, "[redacted]") + "\n");
            } catch (TimeoutException timeout) {
                call.cancel(true);
                result.putString("stream", "CORE_SERVICE read timed out\n");
            }
            instrumentation.sendStatus(0, result);
        }
        Bitmap screenshot = instrumentation.getUiAutomation().takeScreenshot();
        if (screenshot != null) {
            File folder = new File(instrumentation.getTargetContext().getExternalFilesDir(null), "verification");
            folder.mkdirs();
            try (FileOutputStream output = new FileOutputStream(new File(folder, "release-core-ui-diagnostic.png"))) {
                screenshot.compress(Bitmap.CompressFormat.PNG, 100, output);
            }
            screenshot.recycle();
        }
    }

    private android.accessibilityservice.AccessibilityServiceInfo withWindows(UiAutomation automation) {
        android.accessibilityservice.AccessibilityServiceInfo info = automation.getServiceInfo();
        info.flags |= android.accessibilityservice.AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS;
        return info;
    }

    private void selectChoice(UiAutomation automation, String description, String value) throws Exception {
        AccessibilityNodeInfo input = await(automation, description, false, false);
        input.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SHOW_ON_SCREEN.getId());
        Thread.sleep(250);
        input = await(automation, description, false, true);
        Bundle stage = new Bundle();
        stage.putString("stream", "UI_CHOICE " + description + " current=" + input.getText() + " desired=" + value + "\n");
        InstrumentationRegistry.getInstrumentation().sendStatus(0, stage);
        if (!value.contentEquals(input.getText() == null ? "" : input.getText())) {
            touch(automation, input, true);
            touch(automation, await(automation, value, true, true), false);
            Thread.sleep(400);
        }
    }

    private AccessibilityNodeInfo await(UiAutomation automation, String value, boolean text, boolean visible) throws Exception {
        long deadline = SystemClock.uptimeMillis() + 6000;
        while (SystemClock.uptimeMillis() < deadline) {
            AccessibilityNodeInfo result = find(automation.getRootInActiveWindow(), value, text);
            if (result != null && (!visible || result.isVisibleToUser())) return result;
            for (android.view.accessibility.AccessibilityWindowInfo window : automation.getWindows()) {
                result = find(window.getRoot(), value, text);
                if (result != null && (!visible || result.isVisibleToUser())) return result;
            }
            Thread.sleep(100);
        }
        throw new AssertionError("Missing UI control: " + value);
    }

    private void touch(UiAutomation automation, AccessibilityNodeInfo node, boolean arrow) throws Exception {
        assertNotNull(node);
        Rect bounds = new Rect();
        node.getBoundsInScreen(bounds);
        long down = SystemClock.uptimeMillis();
        for (int action : new int[] {MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP}) {
            MotionEvent event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action,
                    arrow ? bounds.right - 24f : bounds.exactCenterX(), bounds.exactCenterY(), 0);
            event.setSource(InputDevice.SOURCE_TOUCHSCREEN);
            assertTrue(automation.injectInputEvent(event, true));
            event.recycle();
            if (action == MotionEvent.ACTION_DOWN) Thread.sleep(120);
        }
        Thread.sleep(250);
    }

    private int shizukuDisplay(UiAutomation automation) throws Exception {
        int display = 0;
        try (ParcelFileDescriptor descriptor = automation.executeShellCommand("dumpsys activity activities");
             BufferedReader reader = new BufferedReader(new InputStreamReader(new ParcelFileDescriptor.AutoCloseInputStream(descriptor)))) {
            String line;
            while ((line = reader.readLine()) != null) {
                Matcher header = DISPLAY.matcher(line);
                if (header.find()) display = Integer.parseInt(header.group(1));
                if (display > 0 && line.contains("moe.shizuku.privileged.api/") && line.contains("ActivityRecord{")) return display;
            }
        }
        return -1;
    }

    private AccessibilityNodeInfo find(AccessibilityNodeInfo node, String value, boolean text) {
        if (node == null) return null;
        CharSequence content = text ? node.getText() : node.getContentDescription();
        if (host.contentEquals(node.getPackageName() == null ? "" : node.getPackageName()) &&
                content != null && content.toString().equals(value)) return node;
        for (int index = 0; index < node.getChildCount(); index++) {
            AccessibilityNodeInfo result = find(node.getChild(index), value, text);
            if (result != null) return result;
        }
        return null;
    }
}

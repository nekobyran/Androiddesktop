package cn.paperfly.workbench;

import cn.paperfly.workbench.model.WorkspaceMode;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Pure Java parser, validator and preset catalog for external URL scheme invocations.
 * Only whitelisted actions and safe identifiers are accepted; arbitrary intents, components,
 * task IDs or cross-user targets are never accepted from external callers.
 */
final class WorkbenchUriPolicy {
    static final String SCHEME = "paperfly";
    static final int MAX_URI_LENGTH = 512;
    static final int MAX_PARAM_LENGTH = 160;
    static final long PENDING_COMMAND_TTL_MS = 15_000L;

    private static final Pattern PACKAGE_NAME = Pattern.compile(
            "[A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z][A-Za-z0-9_]*)+");
    private static final Pattern WORKSPACE_ID = Pattern.compile("[A-Za-z0-9._-]{1,128}");

    enum Action {
        OPEN,
        OPEN_CURRENT,
        FULLSCREEN,
        ADD_APP,
        OPEN_APP,
        SHELF,
        MENU,
        MODE,
        WORKSPACE,
        HOME
    }

    enum FullscreenState {
        TOGGLE,
        ON,
        OFF
    }

    static final class Command {
        final Action action;
        final FullscreenState fullscreenState;
        final String packageName;
        final WorkspaceMode mode;
        final String workspaceId;

        private Command(Action action, FullscreenState fullscreenState, String packageName,
                        WorkspaceMode mode, String workspaceId) {
            this.action = Objects.requireNonNull(action, "action");
            this.fullscreenState = fullscreenState == null ? FullscreenState.TOGGLE : fullscreenState;
            this.packageName = packageName;
            this.mode = mode;
            this.workspaceId = workspaceId;
        }

        static Command simple(Action action) {
            return new Command(action, FullscreenState.TOGGLE, null, null, null);
        }

        static Command fullscreen(FullscreenState state) {
            return new Command(Action.FULLSCREEN, state, null, null, null);
        }

        static Command openApp(String packageName) {
            return new Command(Action.OPEN_APP, FullscreenState.TOGGLE,
                    Objects.requireNonNull(packageName, "packageName"), null, null);
        }

        static Command mode(WorkspaceMode mode) {
            return new Command(Action.MODE, FullscreenState.TOGGLE, null, mode, null);
        }

        static Command workspace(String workspaceId) {
            return new Command(Action.WORKSPACE, FullscreenState.TOGGLE, null, null,
                    Objects.requireNonNull(workspaceId, "workspaceId"));
        }

        /** True when this command should suppress auto-opening the app picker on an empty cold start. */
        boolean suppressesEmptyColdPicker() {
            return action == Action.OPEN_CURRENT
                    || action == Action.ADD_APP
                    || action == Action.OPEN_APP
                    || action == Action.SHELF
                    || action == Action.MENU
                    || action == Action.MODE
                    || action == Action.HOME;
        }

        String toCanonicalUri() {
            switch (action) {
                case OPEN: return SCHEME + "://open";
                case OPEN_CURRENT: return SCHEME + "://open-current";
                case FULLSCREEN:
                    if (fullscreenState == FullscreenState.ON) return SCHEME + "://fullscreen?state=on";
                    if (fullscreenState == FullscreenState.OFF) return SCHEME + "://fullscreen?state=off";
                    return SCHEME + "://fullscreen";
                case ADD_APP: return SCHEME + "://add-app";
                case OPEN_APP: return SCHEME + "://open-app?pkg=" + encodeQueryValue(packageName);
                case SHELF: return SCHEME + "://shelf";
                case MENU: return SCHEME + "://menu";
                case MODE:
                    return mode == null ? SCHEME + "://mode"
                            : SCHEME + "://mode?name=" + modeQueryName(mode);
                case WORKSPACE: return SCHEME + "://workspace?id=" + encodeQueryValue(workspaceId);
                case HOME: return SCHEME + "://home";
                default: throw new AssertionError(action);
            }
        }

        @Override public boolean equals(Object other) {
            if (this == other) return true;
            if (!(other instanceof Command)) return false;
            Command o = (Command) other;
            return action == o.action
                    && fullscreenState == o.fullscreenState
                    && Objects.equals(packageName, o.packageName)
                    && mode == o.mode
                    && Objects.equals(workspaceId, o.workspaceId);
        }

        @Override public int hashCode() {
            return Objects.hash(action, fullscreenState, packageName, mode, workspaceId);
        }
    }

    static final class ParseResult {
        final Command command;
        final String error;

        private ParseResult(Command command, String error) {
            this.command = command;
            this.error = error;
        }

        static ParseResult ok(Command command) {
            return new ParseResult(Objects.requireNonNull(command, "command"), null);
        }

        static ParseResult fail(String error) {
            return new ParseResult(null, Objects.requireNonNull(error, "error"));
        }

        boolean ok() {
            return command != null;
        }
    }

    static final class Preset {
        final String title;
        final String description;
        final String uri;

        Preset(String title, String description, String uri) {
            this.title = title;
            this.description = description;
            this.uri = uri;
        }
    }

    private static final List<Preset> PRESETS;
    static {
        List<Preset> list = new ArrayList<>();
        list.add(new Preset(
                "带当前应用打开工作台",
                "在任意普通应用中触发，将当前前台应用带入工作台并置为主窗",
                SCHEME + "://open-current"));
        list.add(new Preset(
                "切换整个工作台全屏",
                "在工作台内无闪屏切换全屏（可选 ?state=on 或 ?state=off）",
                SCHEME + "://fullscreen"));
        list.add(new Preset(
                "新增应用（弹出选择器）",
                "打开应用选择器添加新应用（指定应用可用 ?pkg=包名）",
                SCHEME + "://add-app"));
        list.add(new Preset(
                "打开或恢复纸飞工作台",
                "直接回到工作台并保留现有窗口与画面",
                SCHEME + "://open"));
        list.add(new Preset(
                "打开跨窗暂存架",
                "快速呼出暂存架，查看或拖出已暂存的图文文件",
                SCHEME + "://shelf"));
        list.add(new Preset(
                "切换多任务模式",
                "打开模式切换面板（指定模式可用 ?name=stage|parallel|ribbon|opencanvas|onestep|spatial|desktop）",
                SCHEME + "://mode"));
        list.add(new Preset(
                "打开工作台主菜单",
                "弹出当前工作台控制中心菜单",
                SCHEME + "://menu"));
        list.add(new Preset(
                "返回管理首页",
                "退出当前工作台并返回管理首页",
                SCHEME + "://home"));
        PRESETS = Collections.unmodifiableList(list);
    }

    private WorkbenchUriPolicy() {}

    static List<Preset> presets() {
        return PRESETS;
    }

    static String workspaceUri(String workspaceId) {
        if (!isValidWorkspaceId(workspaceId)) return null;
        return Command.workspace(workspaceId).toCanonicalUri();
    }

    static boolean isExpired(long createdAtUptimeMs, long nowUptimeMs) {
        return nowUptimeMs - createdAtUptimeMs > PENDING_COMMAND_TTL_MS || nowUptimeMs < createdAtUptimeMs;
    }

    static ParseResult parse(String rawUri) {
        if (rawUri == null) return ParseResult.fail("无效的调用链接");
        String trimmed = rawUri.trim();
        if (trimmed.isEmpty() || trimmed.length() > MAX_URI_LENGTH) {
            return ParseResult.fail("调用链接无效或过长");
        }
        int schemeSep = trimmed.indexOf("://");
        if (schemeSep <= 0) return ParseResult.fail("不支持的链接格式");
        String scheme = trimmed.substring(0, schemeSep).toLowerCase(Locale.ROOT);
        if (!SCHEME.equals(scheme)) return ParseResult.fail("不支持的链接协议");

        String rest = trimmed.substring(schemeSep + 3);
        int fragmentIdx = rest.indexOf('#');
        if (fragmentIdx >= 0) rest = rest.substring(0, fragmentIdx);

        String authorityAndPath = rest;
        String rawQuery = null;
        int queryIdx = rest.indexOf('?');
        if (queryIdx >= 0) {
            authorityAndPath = rest.substring(0, queryIdx);
            rawQuery = rest.substring(queryIdx + 1);
        }

        String host;
        String path = "";
        int slashIdx = authorityAndPath.indexOf('/');
        if (slashIdx >= 0) {
            host = authorityAndPath.substring(0, slashIdx);
            path = authorityAndPath.substring(slashIdx + 1);
        } else {
            host = authorityAndPath;
        }
        String token = resolveActionToken(host, path);
        Map<String, String> params = parseQuery(rawQuery);
        if (params == null) return ParseResult.fail("链接参数格式无效");

        switch (token) {
            case "":
            case "open":
            case "resume":
                if (!params.isEmpty()) return ParseResult.fail("该指令不支持额外参数");
                return ParseResult.ok(Command.simple(Action.OPEN));
            case "open-current":
            case "open_current":
            case "current":
                if (!params.isEmpty()) return ParseResult.fail("该指令不支持额外参数");
                return ParseResult.ok(Command.simple(Action.OPEN_CURRENT));
            case "fullscreen":
            case "toggle-fullscreen":
            case "toggle_fullscreen": {
                if (!onlyAllowedKeys(params, "state")) return ParseResult.fail("全屏指令仅支持 state 参数");
                String stateRaw = params.get("state");
                FullscreenState state = parseFullscreenState(stateRaw);
                if (state == null) return ParseResult.fail("全屏参数仅支持 toggle / on / off");
                return ParseResult.ok(Command.fullscreen(state));
            }
            case "add-app":
            case "add_app":
            case "add":
            case "pick-app":
            case "pick_app": {
                if (!onlyAllowedKeys(params, "pkg", "package")) return ParseResult.fail("添加应用指令仅支持 pkg 参数");
                if (params.containsKey("pkg") && params.containsKey("package")) {
                    return ParseResult.fail("请勿同时传递 pkg 与 package 参数");
                }
                String pkg = firstNonEmpty(params.get("pkg"), params.get("package"));
                if (params.containsKey("pkg") || params.containsKey("package")) {
                    if (!isValidPackageName(pkg)) return ParseResult.fail("应用包名格式无效");
                    return ParseResult.ok(Command.openApp(pkg));
                }
                return ParseResult.ok(Command.simple(Action.ADD_APP));
            }
            case "open-app":
            case "open_app":
            case "app": {
                if (!onlyAllowedKeys(params, "pkg", "package")) return ParseResult.fail("打开应用指令仅支持 pkg 参数");
                if (params.containsKey("pkg") && params.containsKey("package")) {
                    return ParseResult.fail("请勿同时传递 pkg 与 package 参数");
                }
                String pkg = firstNonEmpty(params.get("pkg"), params.get("package"));
                if (!isValidPackageName(pkg)) return ParseResult.fail("请提供有效的应用包名（pkg）");
                return ParseResult.ok(Command.openApp(pkg));
            }
            case "shelf":
            case "transfer-shelf":
            case "transfer_shelf":
                if (!params.isEmpty()) return ParseResult.fail("该指令不支持额外参数");
                return ParseResult.ok(Command.simple(Action.SHELF));
            case "menu":
                if (!params.isEmpty()) return ParseResult.fail("该指令不支持额外参数");
                return ParseResult.ok(Command.simple(Action.MENU));
            case "mode":
            case "switch-mode":
            case "switch_mode": {
                if (!onlyAllowedKeys(params, "name", "mode")) return ParseResult.fail("切换模式指令仅支持 name 参数");
                if (params.containsKey("name") && params.containsKey("mode")) {
                    return ParseResult.fail("请勿同时传递 name 与 mode 参数");
                }
                String modeRaw = firstNonEmpty(params.get("name"), params.get("mode"));
                if (!params.containsKey("name") && !params.containsKey("mode")) {
                    return ParseResult.ok(Command.mode(null));
                }
                WorkspaceMode parsedMode = parseMode(modeRaw);
                if (parsedMode == null) return ParseResult.fail("不支持的工作台模式：" + modeRaw);
                return ParseResult.ok(Command.mode(parsedMode));
            }
            case "workspace":
            case "combination":
            case "set": {
                if (!onlyAllowedKeys(params, "id")) return ParseResult.fail("应用组合指令仅支持 id 参数");
                String id = params.get("id");
                if (!isValidWorkspaceId(id)) return ParseResult.fail("请提供有效的应用组合 ID");
                return ParseResult.ok(Command.workspace(id));
            }
            case "home":
                if (!params.isEmpty()) return ParseResult.fail("该指令不支持额外参数");
                return ParseResult.ok(Command.simple(Action.HOME));
            default:
                return ParseResult.fail("不支持的工作台指令：" + token);
        }
    }

    /**
     * Picks the top eligible physical-display application component from MRU recent components,
     * excluding protected workbench packages, SystemUI and the invoking gesture app itself.
     */
    static String pickCurrentComponent(List<String> recentComponents, String referrerPackage) {
        if (recentComponents == null || recentComponents.isEmpty()) return null;
        String cleanReferrer = isValidPackageName(referrerPackage) ? referrerPackage : null;
        for (String component : recentComponents) {
            if (component == null || component.isEmpty()) continue;
            int slash = component.indexOf('/');
            String pkg = slash > 0 ? component.substring(0, slash) : component;
            if (!isValidPackageName(pkg)) continue;
            if (TaskTerminationPolicy.isProtectedWorkbenchPackage(pkg)) continue;
            if ("com.android.systemui".equals(pkg)) continue;
            if (cleanReferrer != null && cleanReferrer.equals(pkg)) continue;
            return component;
        }
        return null;
    }

    static boolean isValidPackageName(String pkg) {
        return pkg != null && pkg.length() <= MAX_PARAM_LENGTH && PACKAGE_NAME.matcher(pkg).matches();
    }

    static boolean isValidWorkspaceId(String id) {
        return id != null && WORKSPACE_ID.matcher(id).matches();
    }

    static FullscreenState parseFullscreenState(String raw) {
        if (raw == null || raw.isEmpty()) return FullscreenState.TOGGLE;
        switch (raw.toLowerCase(Locale.ROOT)) {
            case "toggle": return FullscreenState.TOGGLE;
            case "on":
            case "true":
            case "1":
            case "enter": return FullscreenState.ON;
            case "off":
            case "false":
            case "0":
            case "exit": return FullscreenState.OFF;
            default: return null;
        }
    }

    static WorkspaceMode parseMode(String raw) {
        if (raw == null || raw.isEmpty()) return null;
        switch (raw.toLowerCase(Locale.ROOT)) {
            case "stage":
            case "classic": return WorkspaceMode.STAGE;
            case "parallel":
            case "tiled":
            case "grid": return WorkspaceMode.PARALLEL;
            case "ribbon":
            case "workbench_windows":
            case "workbench-windows":
            case "hyper": return WorkspaceMode.WORKBENCH_WINDOWS;
            case "opencanvas":
            case "open_canvas":
            case "open-canvas": return WorkspaceMode.OPEN_CANVAS;
            case "onestep":
            case "one_step":
            case "one-step": return WorkspaceMode.ONE_STEP;
            case "spatial":
            case "spatial_canvas":
            case "spatial-canvas":
            case "board": return WorkspaceMode.SPATIAL_CANVAS;
            case "desktop":
            case "pc":
            case "pc_desktop":
            case "pc-desktop": return WorkspaceMode.PC_DESKTOP;
            default: return null;
        }
    }

    static String modeQueryName(WorkspaceMode mode) {
        if (mode == null) return "";
        switch (mode) {
            case STAGE: return "stage";
            case PARALLEL: return "parallel";
            case WORKBENCH_WINDOWS: return "ribbon";
            case OPEN_CANVAS: return "opencanvas";
            case ONE_STEP: return "onestep";
            case SPATIAL_CANVAS: return "spatial";
            case PC_DESKTOP: return "desktop";
            default: throw new AssertionError(mode);
        }
    }

    private static String resolveActionToken(String host, String path) {
        String cleanHost = host == null ? "" : host.trim().toLowerCase(Locale.ROOT);
        String cleanPath = trimSlashes(path).toLowerCase(Locale.ROOT);
        if (cleanHost.isEmpty()) return cleanPath;
        if ("workbench".equals(cleanHost) || "stage".equals(cleanHost) || "action".equals(cleanHost)) {
            return cleanPath;
        }
        return cleanPath.isEmpty() ? cleanHost : cleanHost + "/" + cleanPath;
    }

    private static String trimSlashes(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        int start = 0;
        int end = raw.length();
        while (start < end && raw.charAt(start) == '/') start++;
        while (end > start && raw.charAt(end - 1) == '/') end--;
        return raw.substring(start, end);
    }

    private static String firstNonEmpty(String first, String second) {
        if (first != null && !first.isEmpty()) return first;
        return second != null && !second.isEmpty() ? second : null;
    }

    private static Map<String, String> parseQuery(String rawQuery) {
        if (rawQuery == null || rawQuery.isEmpty()) return Collections.emptyMap();
        Map<String, String> map = new LinkedHashMap<>();
        int start = 0;
        int len = rawQuery.length();
        while (start <= len) {
            int amp = rawQuery.indexOf('&', start);
            int end = amp < 0 ? len : amp;
            if (end > start) {
                String pair = rawQuery.substring(start, end);
                int eq = pair.indexOf('=');
                String rawKey = eq >= 0 ? pair.substring(0, eq) : pair;
                String rawVal = eq >= 0 ? pair.substring(eq + 1) : "";
                String key = decodePercent(rawKey);
                String val = decodePercent(rawVal);
                if (key == null || val == null || key.length() > MAX_PARAM_LENGTH || val.length() > MAX_PARAM_LENGTH) {
                    return null;
                }
                String normalizedKey = key.trim().toLowerCase(Locale.ROOT);
                if (normalizedKey.isEmpty() || map.containsKey(normalizedKey)) {
                    return null;
                }
                map.put(normalizedKey, val.trim());
            }
            if (amp < 0) break;
            start = amp + 1;
        }
        return map;
    }

    private static boolean onlyAllowedKeys(Map<String, String> params, String... allowed) {
        for (String key : params.keySet()) {
            boolean ok = false;
            for (String candidate : allowed) {
                if (candidate.equals(key)) {
                    ok = true;
                    break;
                }
            }
            if (!ok) return false;
        }
        return true;
    }

    private static String decodePercent(String raw) {
        if (raw == null) return null;
        int len = raw.length();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(len);
        for (int i = 0; i < len; i++) {
            char c = raw.charAt(i);
            if (c == '+') {
                bytes.write(' ');
            } else if (c == '%') {
                if (i + 2 >= len) return null;
                int hi = Character.digit(raw.charAt(i + 1), 16);
                int lo = Character.digit(raw.charAt(i + 2), 16);
                if (hi < 0 || lo < 0) return null;
                bytes.write((hi << 4) | lo);
                i += 2;
            } else {
                byte[] utf8 = String.valueOf(c).getBytes(StandardCharsets.UTF_8);
                bytes.write(utf8, 0, utf8.length);
            }
        }
        return new String(bytes.toByteArray(), StandardCharsets.UTF_8);
    }

    private static String encodeQueryValue(String value) {
        if (value == null) return "";
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        StringBuilder out = new StringBuilder(bytes.length);
        for (byte b : bytes) {
            int ch = b & 0xff;
            if ((ch >= 'A' && ch <= 'Z') || (ch >= 'a' && ch <= 'z')
                    || (ch >= '0' && ch <= '9') || ch == '-' || ch == '_' || ch == '.' || ch == '~') {
                out.append((char) ch);
            } else {
                out.append('%');
                out.append(Character.toUpperCase(Character.forDigit((ch >> 4) & 0xf, 16)));
                out.append(Character.toUpperCase(Character.forDigit(ch & 0xf, 16)));
            }
        }
        return out.toString();
    }
}

package cn.paperfly.workbench.external;

/**
 * Pure Java classification and key definitions for companion keyboard & IME relay input.
 */
public final class ExternalInputCodec {
    /** Key code constants mirroring android.view.KeyEvent to keep this class pure Java. */
    public static final int KEYCODE_TAB = 61;
    public static final int KEYCODE_SPACE = 62;
    public static final int KEYCODE_ENTER = 66;
    public static final int KEYCODE_DEL = 67;
    public static final int KEYCODE_ESCAPE = 111;
    public static final int KEYCODE_FORWARD_DEL = 112;
    public static final int KEYCODE_CTRL_LEFT = 113;
    public static final int KEYCODE_ALT_LEFT = 57;
    public static final int KEYCODE_SHIFT_LEFT = 59;
    public static final int KEYCODE_DPAD_UP = 19;
    public static final int KEYCODE_DPAD_DOWN = 20;
    public static final int KEYCODE_DPAD_LEFT = 21;
    public static final int KEYCODE_DPAD_RIGHT = 22;
    public static final int KEYCODE_PAGE_UP = 92;
    public static final int KEYCODE_PAGE_DOWN = 93;
    public static final int KEYCODE_MOVE_HOME = 122;
    public static final int KEYCODE_MOVE_END = 123;
    public static final int KEYCODE_A = 29;
    public static final int KEYCODE_C = 31;
    public static final int KEYCODE_F = 34;
    public static final int KEYCODE_S = 47;
    public static final int KEYCODE_V = 50;
    public static final int KEYCODE_W = 51;
    public static final int KEYCODE_X = 52;
    public static final int KEYCODE_Z = 54;

    public static final int META_SHIFT_ON = 1;
    public static final int META_ALT_ON = 2;
    public static final int META_CTRL_ON = 4096;

    public enum RelayStrategy {
        EMPTY,
        DIRECT_ASCII_KEYS,
        CLIPBOARD_PASTE_RELAY
    }

    public static final class ShortcutSpec {
        public final String label;
        public final int keyCode;
        public final int metaState;

        public ShortcutSpec(String label, int keyCode, int metaState) {
            this.label = label;
            this.keyCode = keyCode;
            this.metaState = metaState;
        }
    }

    private ExternalInputCodec() {}

    /**
     * Pure single-line ASCII can be typed directly via virtual KeyEvents without touching the
     * system clipboard; CJK, emoji, or multiline text uses clipboard-assisted Ctrl+V relay.
     */
    public static RelayStrategy classifyRelayText(String text) {
        if (text == null || text.isEmpty()) return RelayStrategy.EMPTY;
        if (text.length() > 32) return RelayStrategy.CLIPBOARD_PASTE_RELAY;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c < 0x20 || c > 0x7E) return RelayStrategy.CLIPBOARD_PASTE_RELAY;
        }
        return RelayStrategy.DIRECT_ASCII_KEYS;
    }

    public static ShortcutSpec[] quickEditShortcuts() {
        return new ShortcutSpec[] {
                new ShortcutSpec("全选", KEYCODE_A, META_CTRL_ON),
                new ShortcutSpec("复制", KEYCODE_C, META_CTRL_ON),
                new ShortcutSpec("粘贴", KEYCODE_V, META_CTRL_ON),
                new ShortcutSpec("剪切", KEYCODE_X, META_CTRL_ON),
                new ShortcutSpec("撤销", KEYCODE_Z, META_CTRL_ON),
                new ShortcutSpec("查找", KEYCODE_F, META_CTRL_ON),
                new ShortcutSpec("保存", KEYCODE_S, META_CTRL_ON),
                new ShortcutSpec("关闭标签", KEYCODE_W, META_CTRL_ON)
        };
    }

    /** Maps a lowercase ASCII letter ('a'..'z') or digit ('0'..'9') to Android KeyEvent keyCode. */
    public static int keyCodeForAscii(char ch) {
        char lower = Character.toLowerCase(ch);
        if (lower >= 'a' && lower <= 'z') return KEYCODE_A + (lower - 'a');
        if (lower >= '0' && lower <= '9') return 7 + (lower - '0');
        switch (ch) {
            case ' ': return KEYCODE_SPACE;
            case '\t': return KEYCODE_TAB;
            case '\n': return KEYCODE_ENTER;
            case ',': return 55;
            case '.': return 56;
            case '-': return 69;
            case '=': return 70;
            case '[': return 71;
            case ']': return 72;
            case '\\': return 73;
            case ';': return 74;
            case '\'': return 75;
            case '/': return 76;
            case '`': return 68;
            default: return -1;
        }
    }
}

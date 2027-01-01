package cn.paperfly.workbench;

import android.content.Context;
import android.content.res.Configuration;

/** Shared palette for the remaining information pages. */
final class HomeScreen {
    static final int PAPER = 0xfff4f5f7, INK = 0xff14171c, MUTED = 0xff5d6573;

    private static boolean isDark(Context c) {
        return (c.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
    }

    static int paperColor(Context c) { return isDark(c) ? 0xff0e1116 : PAPER; }
    static int inkColor(Context c) { return isDark(c) ? 0xfff3f5f8 : INK; }
}

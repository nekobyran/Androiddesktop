package cn.paperfly.workbench;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.widget.ImageView;

/**
 * Pure-code nostalgic Smartisan craft primitives for OneStep mode, calibrated directly against
 * official Smartisan Launcher / T1 / OneStep 3.0 palettes:
 * - WALNUT (default): Official Smartisan Launcher caramel-amber walnut (#CC9059 -> #BD814D -> #AD7344 -> #966037),
 *   single lazily generated 512x64 seamless plank tile (128 KiB RAM, 0 external PNGs), 1px warm bevel &
 *   engraved groove, translucent wood-inlay app track, crisp white shadowed glyphs.
 * - SAGE_GREEN: Official Smartisan OS 7.0 OneStep 3.0 matte sage green (#72926A -> #607E58) with clean
 *   floating app icons and pure black 2dp seams.
 * - CLASSIC_BLACK: Official Smartisan T1 matte graphite (#36393E -> #22252A).
 * Zero cross-window blur, zero per-frame allocations.
 */
final class OneStepCraftUi {
    enum Theme {
        WALNUT("经典胡桃木"),
        SAGE_GREEN("一步经典绿"),
        CLASSIC_BLACK("T1 经典黑");

        static final Theme DEFAULT = WALNUT;
        final String label;

        Theme(String label) {
            this.label = label;
        }
    }

    static final int VERMILION = 0xFFE04F44;
    static final int LIVE_GREEN = 0xFF5CE0A0;
    static final int ONESTEP_GREEN = 0xFF2DBE60;
    static final int ONESTEP_GREEN_FILL = 0x2A2DBE60;

    // Pure black precision seam matching official OneStep 3.0 / 3.5.
    private static final int SEAM_BLACK = 0xFF000000;

    // Lazily generated immutable seamless caramel-walnut tile (512x64 ARGB_8888 = 128 KiB total RAM).
    private static volatile Bitmap walnutTile;

    private OneStepCraftUi() {}

    static Bitmap walnutTileBitmap() {
        Bitmap cached = walnutTile;
        if (cached != null) return cached;
        synchronized (OneStepCraftUi.class) {
            if (walnutTile == null) {
                walnutTile = buildWalnutTile();
            }
            return walnutTile;
        }
    }

    static BitmapShader newWalnutShader(boolean vertical) {
        BitmapShader shader = new BitmapShader(walnutTileBitmap(), Shader.TileMode.REPEAT, Shader.TileMode.REPEAT);
        if (vertical) {
            Matrix m = new Matrix();
            m.setRotate(90f);
            shader.setLocalMatrix(m);
        }
        return shader;
    }

    static int ink(Theme theme) {
        return theme == Theme.CLASSIC_BLACK ? 0xFFF4F6F8 : 0xFFFFFFFF;
    }

    static int muted(Theme theme) {
        if (theme == Theme.WALNUT) return 0xDEFFF3E0;
        if (theme == Theme.SAGE_GREEN) return 0xDCEAF4E8;
        return 0xFF9EA5B0;
    }

    static int onActiveCap(Theme theme) {
        if (theme == Theme.WALNUT) return 0xFF4A2B13;
        if (theme == Theme.SAGE_GREEN) return 0xFF263B23;
        return 0xFF181B20;
    }

    static int textShadowColor(Theme theme) {
        if (theme == Theme.WALNUT) return 0x663B1E08;
        if (theme == Theme.SAGE_GREEN) return 0x4D172614;
        return 0;
    }

    static int seamColor(Theme theme) {
        return SEAM_BLACK;
    }

    static int emptyTop(Theme theme) {
        if (theme == Theme.SAGE_GREEN) return 0xFF232C22;
        if (theme == Theme.CLASSIC_BLACK) return 0xFF23262B;
        return 0xFFA56E40;
    }

    static int emptyBot(Theme theme) {
        if (theme == Theme.SAGE_GREEN) return 0xFF1B231A;
        if (theme == Theme.CLASSIC_BLACK) return 0xFF1B1E23;
        return 0xFF8E5A31;
    }

    static int dividerColor(Theme theme) {
        if (theme == Theme.WALNUT) return 0x48FFF2DC;
        if (theme == Theme.SAGE_GREEN) return 0x3DFFFFFF;
        return 0x26FFFFFF;
    }

    static Drawable chromeBar(Context c, Theme theme) {
        int px = Math.max(1, dp(c, 0.85f));
        if (theme == Theme.WALNUT) {
            return new WoodSurfaceDrawable(
                    0f, false,
                    0x1EFFF3DC, 0x00000000, 0x3646230B,
                    0x46FFF4DE, 0x82442108,
                    0, 0, px);
        }
        int[] colors = theme == Theme.SAGE_GREEN
                ? new int[] {0xFF72926A, 0xFF6B8B63, 0xFF607E58}
                : new int[] {0xFF36393E, 0xFF2C2F34, 0xFF22252A};
        GradientDrawable base = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, colors);
        GradientDrawable topBevel = new GradientDrawable();
        topBevel.setColor(theme == Theme.SAGE_GREEN ? 0x2EFFFFFF : 0x24FFFFFF);
        GradientDrawable bottomGroove = new GradientDrawable();
        bottomGroove.setColor(theme == Theme.SAGE_GREEN ? 0x55182815 : 0xB8000000);
        LayerDrawable layer = new LayerDrawable(new Drawable[] {base, topBevel, bottomGroove});
        layer.setLayerGravity(1, android.view.Gravity.TOP | android.view.Gravity.FILL_HORIZONTAL);
        layer.setLayerHeight(1, px);
        layer.setLayerGravity(2, android.view.Gravity.BOTTOM | android.view.Gravity.FILL_HORIZONTAL);
        layer.setLayerHeight(2, px);
        return layer;
    }

    static Drawable panelSurface(Context c, Theme theme) {
        float r = dp(c, 2);
        int stroke = Math.max(1, dp(c, 0.9f));
        if (theme == Theme.WALNUT) {
            // Warm toasted caramel-walnut wood surface: wood grain stays unmistakable while white copy pops cleanly.
            return new WoodSurfaceDrawable(
                    r, true,
                    0x5C3E200B, 0x6E321908, 0x80261205,
                    0, 0,
                    0x62FFE7C2, stroke, 0);
        }
        if (theme == Theme.SAGE_GREEN) {
            GradientDrawable body = new GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM,
                    new int[] {0xF5496245, 0xFA384E35});
            body.setCornerRadius(r);
            body.setStroke(stroke, 0x44FFFFFF);
            return body;
        }
        GradientDrawable body = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[] {0xF52C2F35, 0xFA202328});
        body.setCornerRadius(r);
        body.setStroke(stroke, 0x38FFFFFF);
        return body;
    }

    /**
     * Lightweight translucent inlay track for the top rail so wood grain / sage green breathes through
     * behind app icons (inspired by official OneStep 3.0 clean icon strip).
     */
    static Drawable appTrack(Context c, float radiusDp, Theme theme) {
        float r = radiusDp > 0 ? Float.MAX_VALUE : 0;
        int topFill, botFill, stroke, catchColor;
        if (theme == Theme.WALNUT) {
            topFill = 0x263E1E07;
            botFill = 0x1A2E1504;
            stroke = 0x40422008;
            catchColor = 0x2AFFF2DA;
        } else if (theme == Theme.SAGE_GREEN) {
            topFill = 0x22162614;
            botFill = 0x16122010;
            stroke = 0x30172915;
            catchColor = 0x22FFFFFF;
        } else {
            topFill = 0x52101216;
            botFill = 0x3A14171D;
            stroke = 0x70000000;
            catchColor = 0x18FFFFFF;
        }
        GradientDrawable outerCatch = new GradientDrawable();
        outerCatch.setCornerRadius(r);
        outerCatch.setColor(catchColor);

        GradientDrawable groove = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[] {topFill, botFill});
        groove.setCornerRadius(r);
        groove.setStroke(Math.max(1, dp(c, 0.75f)), stroke);

        LayerDrawable layer = new LayerDrawable(new Drawable[] {outerCatch, groove});
        int px = Math.max(1, dp(c, 0.75f));
        layer.setLayerInset(1, 0, 0, 0, px);
        return layer;
    }

    /** Recessed groove used inside Settings segmented controls. */
    static Drawable recessedGroove(Context c, float radiusDp, Theme theme) {
        float r = radiusDp > 0 ? Float.MAX_VALUE : 0;
        int topFill, botFill, stroke, catchColor;
        if (theme == Theme.WALNUT) {
            topFill = 0x622B1506;
            botFill = 0x4A381B08;
            stroke = 0x72281305;
            catchColor = 0x2CFFE8C4;
        } else if (theme == Theme.SAGE_GREEN) {
            topFill = 0x521A2A18;
            botFill = 0x3C223520;
            stroke = 0x62152313;
            catchColor = 0x22FFFFFF;
        } else {
            topFill = 0xFF17191E;
            botFill = 0xFF1E2128;
            stroke = 0x99000000;
            catchColor = 0x16FFFFFF;
        }
        GradientDrawable outerCatch = new GradientDrawable();
        outerCatch.setCornerRadius(r);
        outerCatch.setColor(catchColor);

        GradientDrawable groove = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[] {topFill, botFill});
        groove.setCornerRadius(r);
        groove.setStroke(Math.max(1, dp(c, 0.75f)), stroke);

        LayerDrawable layer = new LayerDrawable(new Drawable[] {outerCatch, groove});
        int px = Math.max(1, dp(c, 0.75f));
        layer.setLayerInset(1, 0, 0, 0, px);
        return layer;
    }

    static Drawable settingsCard(Context c, float radiusDp, Theme theme) {
        int[] fills;
        int stroke;
        if (theme == Theme.WALNUT) {
            fills = new int[] {0x4C2D1606, 0x5E241104};
            stroke = 0x42FFE6BF;
        } else if (theme == Theme.SAGE_GREEN) {
            fills = new int[] {0x38192917, 0x4A152314};
            stroke = 0x32FFFFFF;
        } else {
            fills = new int[] {0x1AFFFFFF, 0x10FFFFFF};
            stroke = 0x24FFFFFF;
        }
        GradientDrawable fill = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, fills);
        fill.setCornerRadius(dp(c, radiusDp > 0 ? 2 : 0));
        fill.setStroke(Math.max(1, dp(c, 0.75f)), stroke);
        return fill;
    }

    static Drawable keycap(Context c, float radiusDp, Theme theme) {
        if (theme == Theme.WALNUT) {
            return beveledButton(c, 0x3E5A3114, 0x5C3E1F0A, 0x38FFF4DE, 0x6E3E1F09, radiusDp);
        }
        if (theme == Theme.SAGE_GREEN) {
            return beveledButton(c, 0x24FFFFFF, 0x1C152413, 0x2AFFFFFF, 0x3C1B2D18, radiusDp);
        }
        return beveledButton(c, 0xFF3E424A, 0xFF2D3037, 0x26FFFFFF, 0x99000000, radiusDp);
    }

    static Drawable cornerKeycap(Context c, float radiusDp, Theme theme) {
        if (theme == Theme.WALNUT) {
            return beveledButton(c, 0x48643716, 0x6842210B, 0x44FFF6E4, 0x7A3C1E09, radiusDp);
        }
        if (theme == Theme.SAGE_GREEN) {
            return beveledButton(c, 0x30FFFFFF, 0x22162614, 0x34FFFFFF, 0x441B2D18, radiusDp);
        }
        return beveledButton(c, 0xFF474B54, 0xFF32363E, 0x32FFFFFF, 0xAA000000, radiusDp);
    }

    static Drawable activeKeycap(Context c, float radiusDp, Theme theme) {
        if (theme == Theme.WALNUT) {
            return beveledButton(c, 0xFFFFFDF8, 0xFFF2E6D4, 0xFFFFFFFF, 0x4442220B, radiusDp);
        }
        if (theme == Theme.SAGE_GREEN) {
            return beveledButton(c, 0xFFFFFFFF, 0xFFEAF2E8, 0xFFFFFFFF, 0x3A1A2B18, radiusDp);
        }
        return beveledButton(c, 0xFFF5F6F8, 0xFFDFE2E8, 0xFFFFFFFF, 0x44000000, radiusDp);
    }

    static Drawable subtleKeycap(Context c, float radiusDp, Theme theme) {
        if (theme == Theme.WALNUT) {
            return beveledButton(c, 0x44522D12, 0x5E381C09, 0x2EFFF2DA, 0x66381C08, radiusDp);
        }
        if (theme == Theme.SAGE_GREEN) {
            return beveledButton(c, 0x22FFFFFF, 0x1E162614, 0x24FFFFFF, 0x381A2A18, radiusDp);
        }
        return beveledButton(c, 0xFF32363E, 0xFF262930, 0x1EFFFFFF, 0x80000000, radiusDp);
    }

    static Drawable primaryAppPad(Context c, float radiusDp, Theme theme) {
        int[] fills;
        int stroke;
        if (theme == Theme.WALNUT) {
            fills = new int[] {0x42FFF4DE, 0x1AFFF4DE};
            stroke = 0x52FFF4DE;
        } else if (theme == Theme.SAGE_GREEN) {
            fills = new int[] {0x38FFFFFF, 0x16FFFFFF};
            stroke = 0x44FFFFFF;
        } else {
            fills = new int[] {0x2AFFFFFF, 0x12FFFFFF};
            stroke = 0x28FFFFFF;
        }
        GradientDrawable fill = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, fills);
        fill.setCornerRadius(dp(c, radiusDp > 0 ? 2 : 0));
        fill.setStroke(Math.max(1, dp(c, 0.65f)), stroke);
        return fill;
    }

    static Drawable microBadge(Context c, Theme theme) {
        int[] fills;
        int stroke;
        if (theme == Theme.WALNUT) {
            fills = new int[] {0xDE6B4121, 0xEC4E2D14};
            stroke = 0x58FFE8C6;
        } else if (theme == Theme.SAGE_GREEN) {
            fills = new int[] {0xE23B5038, 0xEE2B3C29};
            stroke = 0x48FFFFFF;
        } else {
            fills = new int[] {0xE8282B32, 0xF2191C21};
            stroke = 0x32FFFFFF;
        }
        GradientDrawable fill = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, fills);
        fill.setCornerRadius(Float.MAX_VALUE);
        fill.setStroke(Math.max(1, dp(c, 0.75f)), stroke);
        return fill;
    }

    static Drawable addSlotButton(Context c, float radiusDp, Theme theme) {
        if (theme == Theme.WALNUT) {
            return beveledButton(c, 0x3A583013, 0x563B1E0A, 0x34FFF3DC, 0x623B1D08, radiusDp);
        }
        if (theme == Theme.SAGE_GREEN) {
            return beveledButton(c, 0x26FFFFFF, 0x1A152413, 0x26FFFFFF, 0x3A1A2B18, radiusDp);
        }
        return beveledButton(c, 0xFF363A42, 0xFF282B32, 0x24FFFFFF, 0x88000000, radiusDp);
    }

    static Drawable indicatorPill(Context c, int color, float radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(radiusDp > 0 ? Float.MAX_VALUE : 0);
        return d;
    }

    static Drawable circleDot(int color) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(color);
        return d;
    }

    /** Authentic Smartisan green-track / bright-white-knob tactile toggle switch. */
    static void styleCraftSwitch(android.widget.Switch toggle, Theme theme) {
        Context c = toggle.getContext();
        int trackW = dp(c, 46), trackH = dp(c, 26), thumbSize = dp(c, 20), inset = dp(c, 3);
        GradientDrawable trackOn = new GradientDrawable();
        trackOn.setShape(GradientDrawable.RECTANGLE);
        trackOn.setSize(trackW, trackH);
        trackOn.setCornerRadius(trackH / 2f);
        trackOn.setColor(ONESTEP_GREEN);
        trackOn.setStroke(Math.max(1, dp(c, 0.75f)), 0x4CFFFFFF);

        int offFill = theme == Theme.WALNUT ? 0x6E2E1606 : (theme == Theme.SAGE_GREEN ? 0x5C1B2C19 : 0xFF171A20);
        int offStroke = theme == Theme.WALNUT ? 0x52FFE7C2 : 0x3EFFFFFF;
        GradientDrawable trackOff = new GradientDrawable();
        trackOff.setShape(GradientDrawable.RECTANGLE);
        trackOff.setSize(trackW, trackH);
        trackOff.setCornerRadius(trackH / 2f);
        trackOff.setColor(offFill);
        trackOff.setStroke(Math.max(1, dp(c, 0.75f)), offStroke);

        android.graphics.drawable.StateListDrawable track = new android.graphics.drawable.StateListDrawable();
        track.addState(new int[]{android.R.attr.state_checked}, trackOn);
        track.addState(new int[]{}, trackOff);

        GradientDrawable thumbOn = new GradientDrawable();
        thumbOn.setShape(GradientDrawable.OVAL);
        thumbOn.setSize(thumbSize, thumbSize);
        thumbOn.setColor(0xFFFFFFFF);
        thumbOn.setStroke(Math.max(1, dp(c, 0.5f)), 0x30000000);

        GradientDrawable thumbOff = new GradientDrawable();
        thumbOff.setShape(GradientDrawable.OVAL);
        thumbOff.setSize(thumbSize, thumbSize);
        thumbOff.setColor(theme == Theme.WALNUT ? 0xFFE6D4BC : (theme == Theme.SAGE_GREEN ? 0xFFD2E2CF : 0xFFA4ACB8));

        android.graphics.drawable.StateListDrawable thumb = new android.graphics.drawable.StateListDrawable();
        thumb.addState(new int[]{android.R.attr.state_checked}, new android.graphics.drawable.InsetDrawable(thumbOn, inset));
        thumb.addState(new int[]{}, new android.graphics.drawable.InsetDrawable(thumbOff, inset));

        toggle.setTrackTintList(null);
        toggle.setThumbTintList(null);
        toggle.setTrackDrawable(track);
        toggle.setThumbDrawable(thumb);
        toggle.setSwitchMinWidth(trackW);
        int[] state = toggle.getDrawableState();
        track.setState(state);
        thumb.setState(state);
        toggle.jumpDrawablesToCurrentState();
    }

    static void applyIconClip(ImageView view) {
        view.setScaleType(ImageView.ScaleType.FIT_CENTER);
        view.setOutlineProvider(ICON_OUTLINE);
        view.setClipToOutline(true);
    }

    private static Drawable beveledButton(Context c, int topColor, int bottomColor,
            int sheenColor, int borderColor, float radiusDp) {
        float r = radiusDp > 0 ? Float.MAX_VALUE : 0;
        GradientDrawable body = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[] {topColor, bottomColor});
        body.setCornerRadius(r);
        body.setStroke(Math.max(1, dp(c, 0.75f)), borderColor);

        GradientDrawable sheen = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                new int[] {sheenColor, 0x06FFFFFF, 0x00FFFFFF});
        sheen.setCornerRadius(r);

        LayerDrawable layers = new LayerDrawable(new Drawable[] {body, sheen});
        int inset = Math.max(1, dp(c, 0.75f));
        layers.setLayerInset(1, inset, inset, inset, inset);

        GradientDrawable mask = new GradientDrawable();
        mask.setColor(0xFFFFFFFF);
        mask.setCornerRadius(r);
        return new RippleDrawable(ColorStateList.valueOf(0x30FFFFFF), layers, mask);
    }

    /**
     * Generates a seamless 512x64 tile calibrated directly from official Smartisan Launcher "胡桃木"
     * & Smartisan T1 wood theme RGB samples (#966037 -> #AD7344 -> #BD814D -> #CC9059).
     * Fine, silky, restrained straight-sawn wood grain with gentle tone breathing and subtle pores.
     * Built lazily only on first OneStep Walnut draw (0 impact on non-OneStep cold start).
     */
    private static Bitmap buildWalnutTile() {
        final int w = 512;
        final int h = 64;
        int[] pixels = new int[w * h];
        final double twoPi = Math.PI * 2.0;
        double[] sinU = new double[w];
        double[] cosU = new double[w];
        double[] sin2U = new double[w];
        double[] cos2U = new double[w];
        double[] sin3U = new double[w];
        double[] plankDrift = new double[w];
        for (int x = 0; x < w; x++) {
            double u = twoPi * x / w;
            sinU[x] = Math.sin(u);
            cosU[x] = Math.cos(u);
            sin2U[x] = Math.sin(2.0 * u + 0.8);
            cos2U[x] = Math.cos(2.0 * u);
            sin3U[x] = Math.sin(3.0 * u - 0.5);
            plankDrift[x] = 0.055 * Math.cos(u + 0.45) + 0.025 * Math.sin(2.0 * u - 0.3);
        }
        double[] poreEnv = new double[16];
        for (int i = 0; i < 16; i++) {
            poreEnv[i] = Math.sin(Math.PI * (i + 0.5) / 16.0);
        }
        double[] rowStreak = new double[h];
        for (int y = 0; y < h; y++) {
            int rh = (y * 0x9E3779B1) ^ (y >>> 2);
            rh = (rh ^ (rh >>> 15)) * 0x85EBCA77;
            double r01 = ((rh >>> 24) & 0xFF) / 255.0;
            rowStreak[y] = (r01 - 0.5) * 0.16;
        }
        for (int y = 0; y < h; y++) {
            double v = twoPi * y / h;
            double sinV = Math.sin(v);
            double twoV = 2.0 * v;
            double fiveV = 5.0 * v;
            double twelveV = 12.0 * v + 0.6;
            double twentyFiveV = 25.0 * v;
            double smoothStreak = 0.25 * rowStreak[(y + h - 1) % h]
                    + 0.50 * rowStreak[y]
                    + 0.25 * rowStreak[(y + 1) % h];
            int rowBase = y * w;
            for (int x = 0; x < w; x++) {
                // Very gentle straight-sawn wood flow matching real Smartisan walnut veneer
                double warp = 0.24 * sinU[x]
                        + 0.12 * sin2U[x] * (0.7 + 0.3 * sinV)
                        + 0.06 * sin3U[x];

                double bandAngle = twoV + warp;
                double band = 0.5 + 0.30 * Math.sin(bandAngle) + 0.10 * Math.sin(2.0 * bandAngle + 0.35);

                double fineFiber = 0.5
                        + 0.22 * Math.sin(fiveV + warp * 1.3 + 0.22 * cosU[x])
                        + 0.14 * Math.sin(twelveV + warp * 1.6 - 0.25 * cos2U[x])
                        + 0.09 * Math.cos(twentyFiveV + 0.3 * sin3U[x]);

                // Subtle fine elongated caramel-walnut wood pores
                int pxBlock = (x >> 4) & 31;
                int hash = (pxBlock * 73856093) ^ (y * 19349663) ^ ((pxBlock + y) * 83492791);
                hash = (hash ^ (hash >>> 13)) * 1274126177;
                float poreRand = ((hash >>> 24) & 0xFF) / 255f;
                double pore = poreRand > 0.86f ? (poreRand - 0.86f) * 1.35 * poreEnv[x & 15] : 0.0;

                double t = 0.44 * band + 0.56 * fineFiber + smoothStreak + plankDrift[x] - pore;
                if (t < 0.0) t = 0.0;
                else if (t > 1.0) t = 1.0;

                pixels[rowBase + x] = sampleSmartisanWalnutRamp((float) t);
            }
        }
        Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        bmp.setPixels(pixels, 0, w, 0, 0, w, h);
        return bmp;
    }

    /** Official Smartisan Launcher "胡桃木" & T1 wood sampled palette (#966037 -> #CC9059). */
    private static int sampleSmartisanWalnutRamp(float t) {
        if (t < 0.30f) {
            return lerpRgb(0xFF966037, 0xFFAD7344, t / 0.30f);
        }
        if (t < 0.72f) {
            return lerpRgb(0xFFAD7344, 0xFFBD814D, (t - 0.30f) / 0.42f);
        }
        return lerpRgb(0xFFBD814D, 0xFFCC9059, (t - 0.72f) / 0.28f);
    }

    private static int lerpRgb(int a, int b, float f) {
        int ar = (a >> 16) & 0xFF, ag = (a >> 8) & 0xFF, ab = a & 0xFF;
        int br = (b >> 16) & 0xFF, bg = (b >> 8) & 0xFF, bb = b & 0xFF;
        int r = Math.round(ar + (br - ar) * f);
        int g = Math.round(ag + (bg - ag) * f);
        int bl = Math.round(ab + (bb - ab) * f);
        return 0xFF000000 | (r << 16) | (g << 8) | bl;
    }

    /** Zero-allocation walnut surface drawable backed lazily by the single cached walnut tile. */
    private static final class WoodSurfaceDrawable extends Drawable {
        private final Paint woodPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final Paint glazePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint bevelPaint = new Paint();
        private final RectF rect = new RectF();
        private final float radiusPx;
        private final boolean verticalGrain;
        private final int glazeTop, glazeMid, glazeBot;
        private final int topBevelColor, bottomGrooveColor;
        private final int strokeColor, strokeWidthPx, bevelPx;
        private int drawableAlpha = 255;

        WoodSurfaceDrawable(float radiusPx, boolean verticalGrain,
                int glazeTop, int glazeMid, int glazeBot,
                int topBevelColor, int bottomGrooveColor,
                int strokeColor, int strokeWidthPx, int bevelPx) {
            this.radiusPx = radiusPx;
            this.verticalGrain = verticalGrain;
            this.glazeTop = glazeTop;
            this.glazeMid = glazeMid;
            this.glazeBot = glazeBot;
            this.topBevelColor = topBevelColor;
            this.bottomGrooveColor = bottomGrooveColor;
            this.strokeColor = strokeColor;
            this.strokeWidthPx = strokeWidthPx;
            this.bevelPx = bevelPx;
            strokePaint.setStyle(Paint.Style.STROKE);
            strokePaint.setColor(strokeColor);
            strokePaint.setStrokeWidth(strokeWidthPx);
        }

        @Override protected void onBoundsChange(Rect bounds) {
            super.onBoundsChange(bounds);
            rect.set(bounds);
            if (bounds.height() > 0) {
                glazePaint.setShader(new LinearGradient(
                        0f, bounds.top, 0f, bounds.bottom,
                        new int[] {glazeTop, glazeMid, glazeBot},
                        new float[] {0f, 0.45f, 1f},
                        Shader.TileMode.CLAMP));
            }
        }

        @Override public void getOutline(Outline outline) {
            Rect b = getBounds();
            if (b.isEmpty()) return;
            outline.setRoundRect(b, radiusPx);
            outline.setAlpha(drawableAlpha / 255f);
        }

        @Override public void draw(Canvas canvas) {
            if (rect.width() <= 0f || rect.height() <= 0f) return;
            if (woodPaint.getShader() == null) {
                woodPaint.setShader(newWalnutShader(verticalGrain));
            }
            if (radiusPx > 0f) {
                canvas.drawRoundRect(rect, radiusPx, radiusPx, woodPaint);
                canvas.drawRoundRect(rect, radiusPx, radiusPx, glazePaint);
                if (strokeColor != 0 && strokeWidthPx > 0) {
                    float half = strokeWidthPx * 0.5f;
                    canvas.drawRoundRect(
                            rect.left + half, rect.top + half,
                            rect.right - half, rect.bottom - half,
                            Math.max(0f, radiusPx - half), Math.max(0f, radiusPx - half),
                            strokePaint);
                }
            } else {
                canvas.drawRect(rect, woodPaint);
                canvas.drawRect(rect, glazePaint);
                if (bevelPx > 0) {
                    if (topBevelColor != 0) {
                        bevelPaint.setColor(scaleAlpha(topBevelColor, drawableAlpha));
                        canvas.drawRect(rect.left, rect.top, rect.right, rect.top + bevelPx, bevelPaint);
                    }
                    if (bottomGrooveColor != 0) {
                        bevelPaint.setColor(scaleAlpha(bottomGrooveColor, drawableAlpha));
                        canvas.drawRect(rect.left, rect.bottom - bevelPx, rect.right, rect.bottom, bevelPaint);
                    }
                }
            }
        }

        @Override public void setAlpha(int alpha) {
            int clamped = Math.max(0, Math.min(255, alpha));
            if (drawableAlpha == clamped) return;
            drawableAlpha = clamped;
            woodPaint.setAlpha(clamped);
            glazePaint.setAlpha(clamped);
            strokePaint.setColor(scaleAlpha(strokeColor, clamped));
            invalidateSelf();
        }

        @Override public void setColorFilter(ColorFilter colorFilter) {
            woodPaint.setColorFilter(colorFilter);
            glazePaint.setColorFilter(colorFilter);
            strokePaint.setColorFilter(colorFilter);
            bevelPaint.setColorFilter(colorFilter);
            invalidateSelf();
        }

        @Override public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }

        private static int scaleAlpha(int color, int factor) {
            int a = (((color >>> 24) & 0xFF) * factor + 127) / 255;
            return (a << 24) | (color & 0x00FFFFFF);
        }
    }

    private static final ViewOutlineProvider ICON_OUTLINE = new ViewOutlineProvider() {
        @Override public void getOutline(View target, Outline outline) {
            int w = target.getWidth();
            int h = target.getHeight();
            if (w <= 0 || h <= 0) return;
            outline.setRoundRect(0, 0, w, h, AppPanelGeometry.iconCornerRadiusPx(w, h));
        }
    };

    private static int dp(Context c, float v) {
        return WorkbenchUi.dp(c, v);
    }
}

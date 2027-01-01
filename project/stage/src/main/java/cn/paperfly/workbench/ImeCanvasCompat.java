package cn.paperfly.workbench;

import cn.paperfly.workbench.model.ImeWidthCompatChoice;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Pure-Java canvas compatibility policy for IMEs that measure or self-draw against the physical
 * display width instead of the virtual display's window bounds.
 *
 * <p>Decouples three independent layers while keeping 1:1 native pixels as the default for all users:
 * <ol>
 *   <li>Extensible built-in rule catalog (exact package and OEM package-prefix rules) for known
 *       self-drawing IMEs (e.g. WeType, Doubao and Baidu/OEM-Baidu editions), used to advise users
 *       when the keyboard is opened in a narrowed window and to preserve phone portrait height clamping
 *       once the user opts into width alignment.</li>
 *   <li>Opportunistic runtime overflow detection ({@link #isImeFrameOverflowingWidth}) for IMEs
 *       whose visible {@code InsetsSource} frame exceeds the virtual display width, triggering a
 *       proactive in-stage reminder instead of silently reshaping the canvas.</li>
 *   <li>Explicit per-IME user overrides ({@link ImeWidthCompatChoice}) so users can opt into width
 *       alignment or lock 1:1 (suppressing future reminders) per IME.</li>
 * </ol>
 *
 * <p>When active on a local-IME native-pixel virtual display narrower than the physical screen,
 * the display width is statically supersampled up to the physical width at the same aspect ratio
 * and proportionally scaled density. On phones, height can be capped for keyboards that
 * anchor to the physical bottom. Tablets keep the pane aspect up to the service edge limit.
 * Neither policy resizes on keyboard open/close.
 */
final class ImeCanvasCompat {
    static final int MAX_EDGE = 3200;
    static final int MIN_EDGE = 320;
    static final int MIN_DENSITY = 100;
    static final int MAX_DENSITY = 640;
    static final int TABLET_BREAKPOINT_DP = 600;
    /** Covers phone portrait, near-square foldables, and single-card side-rail widths up to max 35% rail without overscaling split panes. */
    static final float MAX_SUPERSAMPLE_SCALE = 1.65f;
    /** Cap portrait height clamping to <= 20% vertical reduction on compact displays with wide side rails. */
    static final float MIN_HEIGHT_CLAMP_RETENTION = 0.80f;
    static final int MIN_CLAMPED_PORTRAIT_HEIGHT_DP = 520;
    static final int OVERFLOW_TOLERANCE_PX = 2;

    enum Scope {
        NONE,
        /** Portrait (phone/foldable/tablet) and large-screen landscape (sw >= 600dp); keeps phone landscape games 1:1. */
        PORTRAIT_AND_TABLET_LANDSCAPE,
        /** All orientations (used for explicit user opt-in and runtime-detected overflow). */
        ALL_ORIENTATIONS
    }

    enum Source {
        NONE,
        BUILT_IN,
        RUNTIME_DETECTED,
        USER_ENABLED,
        USER_DISABLED
    }

    enum PromptReason {
        NONE,
        RUNTIME_OVERFLOW,
        KNOWN_CLIPPING_IME
    }

    static final class Rule {
        enum MatchKind { EXACT, PREFIX }

        final MatchKind kind;
        final String pattern;
        final Scope scope;
        final boolean clampHeightToDisplay;

        private Rule(MatchKind kind, String pattern, Scope scope, boolean clampHeightToDisplay) {
            this.kind = kind;
            this.pattern = pattern;
            this.scope = scope;
            this.clampHeightToDisplay = clampHeightToDisplay;
        }

        static Rule exact(String packageName, Scope scope) {
            return new Rule(MatchKind.EXACT, packageName, scope, false);
        }

        static Rule exact(String packageName, Scope scope, boolean clampHeightToDisplay) {
            return new Rule(MatchKind.EXACT, packageName, scope, clampHeightToDisplay);
        }

        static Rule prefix(String packagePrefix, Scope scope) {
            return new Rule(MatchKind.PREFIX, packagePrefix, scope, false);
        }

        boolean matches(String pkg) {
            if (pkg == null || pkg.isEmpty()) return false;
            return kind == MatchKind.EXACT ? pattern.equals(pkg) : pkg.startsWith(pattern);
        }
    }

    static final class Resolution {
        static final Resolution INACTIVE = new Resolution("", Scope.NONE, Source.NONE, false);

        final String imePackage;
        final Scope scope;
        final Source source;
        final boolean clampHeightToDisplay;

        Resolution(String imePackage, Scope scope, Source source) {
            this(imePackage, scope, source, false);
        }

        Resolution(String imePackage, Scope scope, Source source, boolean clampHeightToDisplay) {
            this.imePackage = imePackage == null ? "" : imePackage;
            this.scope = scope == null ? Scope.NONE : scope;
            this.source = source == null ? Source.NONE : source;
            this.clampHeightToDisplay = this.scope != Scope.NONE && clampHeightToDisplay;
        }

        boolean isActive() {
            return scope != Scope.NONE;
        }

        boolean sameGeometryPolicy(Resolution other) {
            return other != null && scope == other.scope && clampHeightToDisplay == other.clampHeightToDisplay
                    && (source == Source.USER_DISABLED) == (other.source == Source.USER_DISABLED);
        }

        @Override public boolean equals(Object other) {
            if (this == other) return true;
            if (!(other instanceof Resolution that)) return false;
            return imePackage.equals(that.imePackage)
                    && scope == that.scope
                    && source == that.source
                    && clampHeightToDisplay == that.clampHeightToDisplay;
        }

        @Override public int hashCode() {
            return Objects.hash(imePackage, scope, source, clampHeightToDisplay);
        }

        @Override public String toString() {
            return "Resolution{pkg=" + imePackage + ", scope=" + scope + ", source=" + source
                    + ", clampHeight=" + clampHeightToDisplay + "}";
        }
    }

    static final List<Rule> BUILT_IN_RULES = Collections.unmodifiableList(Arrays.asList(
            Rule.exact("com.tencent.wetype", Scope.PORTRAIT_AND_TABLET_LANDSCAPE),
            Rule.exact("com.baidu.input", Scope.PORTRAIT_AND_TABLET_LANDSCAPE),
            Rule.prefix("com.baidu.input_", Scope.PORTRAIT_AND_TABLET_LANDSCAPE),
            Rule.exact("com.bytedance.android.doubaoime", Scope.PORTRAIT_AND_TABLET_LANDSCAPE, true)
    ));

    /** One explanation per Stage session, only for visible gaps inside the chosen pane. */
    static final class HeightNotice {
        private boolean shown;

        boolean take(Resolution policy, StageLayout.Bounds pane, StageLayout.Bounds content) {
            if (shown || policy.source != Source.USER_ENABLED || !policy.clampHeightToDisplay
                    || content.top - pane.top <= OVERFLOW_TOLERANCE_PX
                    || pane.bottom - content.bottom <= OVERFLOW_TOLERANCE_PX) return false;
            shown = true;
            return true;
        }

        boolean shown() { return shown; }
    }

    private ImeCanvasCompat() {}

    static String packageOf(String defaultInputMethod) {
        if (defaultInputMethod == null || defaultInputMethod.isEmpty()) return "";
        int slash = defaultInputMethod.indexOf('/');
        String pkg = slash >= 0 ? defaultInputMethod.substring(0, slash) : defaultInputMethod;
        return pkg.trim();
    }

    private static Rule builtInRule(String defaultInputMethod) {
        String pkg = packageOf(defaultInputMethod);
        if (pkg.isEmpty()) return null;
        for (Rule rule : BUILT_IN_RULES) {
            if (rule.matches(pkg)) return rule;
        }
        return null;
    }

    static Scope builtInScope(String defaultInputMethod) {
        Rule rule = builtInRule(defaultInputMethod);
        return rule == null ? Scope.NONE : rule.scope;
    }

    static boolean clampsHeightOnEnable(String defaultInputMethod) {
        Rule builtIn = builtInRule(defaultInputMethod);
        return builtIn != null && builtIn.clampHeightToDisplay;
    }

    /**
     * Resolves the active canvas alignment policy for the current IME.
     *
     * <p>All IMEs default to 1:1 native pixels ({@link Scope#NONE}) so users never experience
     * unexpected supersampling or portrait letterboxing before opting in. Width alignment only
     * activates when the user explicitly selects {@link ImeWidthCompatChoice#ALIGN_WIDTH}.
     */
    static Resolution resolve(
            String defaultInputMethod,
            Map<String, ImeWidthCompatChoice> userOverrides,
            Set<String> runtimeOverflowPackages) {
        String pkg = packageOf(defaultInputMethod);
        if (pkg.isEmpty()) return Resolution.INACTIVE;

        Rule builtIn = builtInRule(pkg);
        boolean clampHeight = builtIn != null && builtIn.clampHeightToDisplay;

        ImeWidthCompatChoice override = userOverrides == null ? null : userOverrides.get(pkg);
        if (override == ImeWidthCompatChoice.NATIVE_1_1) {
            return new Resolution(pkg, Scope.NONE, Source.USER_DISABLED, false);
        }
        if (override == ImeWidthCompatChoice.ALIGN_WIDTH) {
            return new Resolution(pkg, Scope.ALL_ORIENTATIONS, Source.USER_ENABLED, clampHeight);
        }
        return new Resolution(pkg, Scope.NONE, Source.NONE, false);
    }

    /**
     * Returns the width-alignment policy recommended for {@code defaultInputMethod} based on
     * runtime overflow detection or the built-in catalog, without activating it automatically.
     */
    static Resolution recommendation(
            String defaultInputMethod,
            Set<String> runtimeOverflowPackages) {
        String pkg = packageOf(defaultInputMethod);
        if (pkg.isEmpty()) return Resolution.INACTIVE;

        Rule builtIn = builtInRule(pkg);
        boolean clampHeight = builtIn != null && builtIn.clampHeightToDisplay;

        if (runtimeOverflowPackages != null && runtimeOverflowPackages.contains(pkg)) {
            return new Resolution(pkg, Scope.ALL_ORIENTATIONS, Source.RUNTIME_DETECTED, clampHeight);
        }
        if (builtIn != null && builtIn.scope != Scope.NONE) {
            return new Resolution(pkg, builtIn.scope, Source.BUILT_IN, clampHeight);
        }
        return new Resolution(pkg, Scope.NONE, Source.NONE, false);
    }

    /**
     * Decides whether to show a proactive non-blocking reminder while the soft keyboard is visible.
     * Only prompts when the user has not chosen an explicit preference for this IME and enabling
     * width alignment would actually reshape the current narrowed local-IME virtual display.
     */
    static PromptReason promptReason(
            String defaultInputMethod,
            Map<String, ImeWidthCompatChoice> userOverrides,
            Set<String> runtimeOverflowPackages,
            CanvasSize currentCanvas,
            int deviceWidth,
            int deviceHeight,
            int displayDensity,
            boolean nativePixels,
            boolean localIme,
            boolean freeformCard,
            boolean standaloneCard,
            boolean imeVisible) {
        if (!imeVisible || currentCanvas == null) return PromptReason.NONE;
        String pkg = packageOf(defaultInputMethod);
        if (pkg.isEmpty()) return PromptReason.NONE;

        ImeWidthCompatChoice override = userOverrides == null ? null : userOverrides.get(pkg);
        if (override == ImeWidthCompatChoice.ALIGN_WIDTH || override == ImeWidthCompatChoice.NATIVE_1_1) {
            return PromptReason.NONE;
        }
        Resolution candidate = recommendation(pkg, runtimeOverflowPackages);
        if (!candidate.isActive()) return PromptReason.NONE;

        CanvasSize aligned = alignWidthIfNeeded(
                currentCanvas, deviceWidth, deviceHeight, displayDensity,
                nativePixels, localIme, freeformCard, standaloneCard, candidate);
        if (aligned == currentCanvas) return PromptReason.NONE;
        return candidate.source == Source.RUNTIME_DETECTED
                ? PromptReason.RUNTIME_OVERFLOW
                : PromptReason.KNOWN_CLIPPING_IME;
    }

    /**
     * Checks whether a visible IME window's reported inset frame overflows the virtual display's
     * horizontal bounds beyond {@link #OVERFLOW_TOLERANCE_PX}.
     */
    static boolean isImeFrameOverflowingWidth(
            int displayLeft, int displayRight, int imeLeft, int imeRight) {
        if (displayRight <= displayLeft || imeRight <= imeLeft) return false;
        int displayWidth = displayRight - displayLeft;
        int imeWidth = imeRight - imeLeft;
        return imeLeft < displayLeft - OVERFLOW_TOLERANCE_PX
                || imeRight > displayRight + OVERFLOW_TOLERANCE_PX
                || imeWidth > displayWidth + OVERFLOW_TOLERANCE_PX;
    }

    /**
     * Guard async IME visibility and overflow callbacks against attributing an in-flight probe from IME A
     * to IME B (or an A -> B -> A bounce) after the system default IME has changed.
     */
    static boolean isCurrentImeProbe(
            String polledImePackage,
            int polledImeGeneration,
            String currentDefaultInputMethod,
            int currentImeGeneration) {
        if (polledImeGeneration != currentImeGeneration) return false;
        String polled = packageOf(polledImePackage);
        if (polled.isEmpty()) return false;
        return polled.equals(packageOf(currentDefaultInputMethod));
    }

    static String hintFor(ImeWidthCompatChoice choice, Resolution recommended) {
        ImeWidthCompatChoice effective = choice == null ? ImeWidthCompatChoice.AUTO : choice;
        if (effective == ImeWidthCompatChoice.ALIGN_WIDTH) {
            if (recommended != null && recommended.clampHeightToDisplay) {
                return "手机竖屏时，即使收起键盘，主窗也可能上下留边。选「默认」可取消对齐。平板键盘下方可能留空。";
            }
            return "已开启：将主窗口逻辑宽度对齐物理屏宽，解决键盘超宽裁切";
        }
        if (effective == ImeWidthCompatChoice.NATIVE_1_1) {
            return "始终 1:1：保持原生像素渲染，不再主动提示键盘宽度适配";
        }
        if (recommended != null && recommended.source == Source.RUNTIME_DETECTED) {
            if (recommended.clampHeightToDisplay) {
                return "检测到键盘超宽。可开启「宽度对齐」，竖屏时键盘下方或窗口上下可能留空。";
            }
            return "默认 1:1；检测到此输入法超宽，如遇按键裁切可切至「宽度对齐」";
        }
        if (recommended != null && recommended.source == Source.BUILT_IN) {
            if (recommended.clampHeightToDisplay) {
                return "默认 1:1。若按键被裁切，可开启「宽度对齐」，竖屏时键盘下方或窗口上下可能留空。";
            }
            return "默认 1:1；此输入法在窄窗口可能裁切，如遇异常可切至「宽度对齐」";
        }
        return "默认 1:1 原生像素；若键盘边缘裁切，可切至「宽度对齐」";
    }

    /**
     * Returns true when IME compatibility meaningfully capped the canvas height below the
     * width-scaled aspect ratio, so fullscreen presentation should keep proportional fit instead
     * of stretching non-uniformly.
     */
    static boolean isHeightClamped(CanvasSize planned, CanvasSize aligned) {
        if (planned == null || aligned == null || planned == aligned) return false;
        if (planned.width <= 0 || planned.height <= 0 || aligned.width <= 0 || aligned.height <= 0) return false;
        int proportionalHeight = Math.round(planned.height * (aligned.width / (float) planned.width));
        return aligned.height < proportionalHeight - OVERFLOW_TOLERANCE_PX;
    }

    static CanvasSize alignWidthIfNeeded(
            CanvasSize planned,
            int deviceWidth,
            int deviceHeight,
            int displayDensity,
            boolean nativePixels,
            boolean localIme,
            boolean freeformCard,
            String defaultInputMethod) {
        return alignWidthIfNeeded(planned, deviceWidth, deviceHeight, displayDensity,
                nativePixels, localIme, freeformCard, true,
                resolve(defaultInputMethod, null, null));
    }

    static CanvasSize alignWidthIfNeeded(
            CanvasSize planned,
            int deviceWidth,
            int deviceHeight,
            int displayDensity,
            boolean nativePixels,
            boolean localIme,
            boolean freeformCard,
            Resolution resolution) {
        return alignWidthIfNeeded(planned, deviceWidth, deviceHeight, displayDensity,
                nativePixels, localIme, freeformCard, true, resolution);
    }

    static CanvasSize alignWidthIfNeeded(
            CanvasSize planned,
            int deviceWidth,
            int deviceHeight,
            int displayDensity,
            boolean nativePixels,
            boolean localIme,
            boolean freeformCard,
            boolean standaloneCard,
            Resolution resolution) {
        // Skip legacy 1920 budget-fallback windows so IME supersampling never expands a budget-throttled canvas.
        if (planned == null || !nativePixels || !localIme || freeformCard) return planned;
        if (resolution == null || !resolution.isActive()) return planned;
        if (deviceWidth <= 0 || deviceHeight <= 0 || displayDensity <= 0) return planned;

        boolean devicePortrait = deviceHeight > deviceWidth;
        int deviceSmallestDp = Math.min(deviceWidth, deviceHeight) * 160 / Math.max(MIN_DENSITY, displayDensity);
        // Phone landscape built-in rules keep landscape games 1:1 (floating keyboard rarely clips).
        // Portrait (phone/foldable/tablet) and large-screen landscape (sw >= 600dp) use docked / split keyboards.
        boolean tabletLandscape = !devicePortrait && deviceSmallestDp >= TABLET_BREAKPOINT_DP;
        if (resolution.scope == Scope.PORTRAIT_AND_TABLET_LANDSCAPE && !devicePortrait && !tabletLandscape) {
            return planned;
        }
        if (planned.width <= 0 || planned.height <= 0) return planned;
        // Deliberate portrait-compatibility windows inside landscape large screens stay untouched.
        if (!devicePortrait && planned.portraitCompatibility) return planned;
        // Allow near-square foldables (e.g. 1968x2184) even when Dock/rail slightly flips the card aspect ratio.
        boolean nearSquareDevice = Math.max(deviceWidth, deviceHeight) * 10L
                <= Math.min(deviceWidth, deviceHeight) * 12L;
        if (!nearSquareDevice && (devicePortrait ? planned.height < planned.width : planned.width < planned.height)) {
            return planned;
        }

        int targetWidth = (Math.min(deviceWidth, MAX_EDGE) / 2) * 2;
        if (targetWidth <= planned.width || targetWidth < MIN_EDGE) return planned;

        float scale = targetWidth / (float) planned.width;
        if (scale > MAX_SUPERSAMPLE_SCALE) return planned;

        float proportionalHeight = planned.height * scale;
        // Split panes must never drop height abruptly when dragging a divider across MAX_EDGE or height clamp.
        if (!standaloneCard && proportionalHeight > MAX_EDGE) return planned;
        int scaledHeight = Math.min(MAX_EDGE, Math.max(MIN_EDGE, Math.round(proportionalHeight / 2f) * 2));
        int targetDensity = Math.max(MIN_DENSITY, Math.min(MAX_DENSITY, Math.round(planned.density * scale)));
        int targetHeight = scaledHeight;
        // On tablets a physical-height cap shortens the app even with the keyboard closed,
        // including workspace fullscreen. Keep the cap only on compact portrait displays:
        // - Skipping multi-member split panes prevents abrupt height cliffs while dragging dividers.
        // - Requiring >= 80% true visual height retention (maxDisplayHeight / (planned.height * scale))
        //   and >= 520dp logical height prevents excessive letterboxing on compact displays with wide side rails without
        //   expanding shorter panes (e.g. phone top-rail).
        if (resolution.clampHeightToDisplay && devicePortrait && standaloneCard
                && deviceSmallestDp < TABLET_BREAKPOINT_DP) {
            int maxDisplayHeight = Math.max(MIN_EDGE, (Math.min(deviceHeight, MAX_EDGE) / 2) * 2);
            if (maxDisplayHeight < scaledHeight
                    && maxDisplayHeight >= proportionalHeight * MIN_HEIGHT_CLAMP_RETENTION
                    && maxDisplayHeight * 160 / targetDensity >= MIN_CLAMPED_PORTRAIT_HEIGHT_DP) {
                targetHeight = maxDisplayHeight;
            }
        }
        if (planned.matches(targetWidth, targetHeight, targetDensity, planned.portraitCompatibility)) {
            return planned;
        }
        CanvasSize aligned = CanvasSize.nativeDisplay(targetWidth, targetHeight, targetDensity);
        return planned.portraitCompatibility ? aligned.asPortraitCompatibility() : aligned;
    }
}

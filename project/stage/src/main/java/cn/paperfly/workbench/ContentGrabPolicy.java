package cn.paperfly.workbench;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure Java heuristics for deep long-press universal content grabbing:
 * 1. Smart avoidance of voice-record buttons, video-player surfaces, and game canvases.
 * 2. Selection of the best text and/or visual image region under the finger.
 * 3. Extraction of actionable sub-segments (full text, URLs, addresses, phone numbers, sentences).
 */
final class ContentGrabPolicy {
    static final int MIN_IMAGE_EDGE_PX = 36;
    static final float DRAG_RELEASE_SLOP_DP = 16f;
    static final float HOLD_MOVE_SLOP_DP = 16f;
    static final int MAX_SEGMENTS = 8;

    enum PrimaryKind {
        NONE,
        TEXT,
        IMAGE
    }

    enum SegmentKind {
        FULL_TEXT,
        SELECTED_TEXT,
        URL,
        ADDRESS,
        PHONE,
        SNIPPET
    }

    static final class RectInt {
        final int left;
        final int top;
        final int right;
        final int bottom;

        RectInt(int left, int top, int right, int bottom) {
            this.left = left;
            this.top = top;
            this.right = right;
            this.bottom = bottom;
        }

        int width() { return Math.max(0, right - left); }
        int height() { return Math.max(0, bottom - top); }
        long area() { return (long) width() * (long) height(); }
        boolean isEmpty() { return right <= left || bottom <= top; }

        RectInt clampTo(int maxW, int maxH) {
            if (maxW <= 0 || maxH <= 0) return new RectInt(0, 0, 0, 0);
            int l = Math.max(0, Math.min(maxW, left));
            int t = Math.max(0, Math.min(maxH, top));
            int r = Math.max(l, Math.min(maxW, right));
            int b = Math.max(t, Math.min(maxH, bottom));
            return new RectInt(l, t, r, b);
        }

        @Override public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof RectInt that)) return false;
            return left == that.left && top == that.top && right == that.right && bottom == that.bottom;
        }

        @Override public int hashCode() {
            int r = left;
            r = 31 * r + top;
            r = 31 * r + right;
            return 31 * r + bottom;
        }
    }

    /** Lightweight snapshot of a single AccessibilityNodeInfo captured in the privileged service. */
    static final class NodeSnapshot {
        final String text;
        final String selectedText;
        final String contentDesc;
        final String className;
        final String viewId;
        final RectInt bounds;
        final boolean clickable;
        final boolean longClickable;
        final boolean editable;
        final boolean scrollable;
        final boolean fromPopupWindow;
        final int childCount;

        NodeSnapshot(String text, String selectedText, String contentDesc, String className,
                     String viewId, RectInt bounds, boolean clickable, boolean longClickable,
                     boolean editable, boolean scrollable, boolean fromPopupWindow) {
            this(text, selectedText, contentDesc, className, viewId, bounds,
                    clickable, longClickable, editable, scrollable, fromPopupWindow, -1);
        }

        NodeSnapshot(String text, String selectedText, String contentDesc, String className,
                     String viewId, RectInt bounds, boolean clickable, boolean longClickable,
                     boolean editable, boolean scrollable, boolean fromPopupWindow, int childCount) {
            this.text = clean(text);
            this.selectedText = clean(selectedText);
            this.contentDesc = clean(contentDesc);
            this.className = className == null ? "" : className;
            this.viewId = viewId == null ? "" : viewId;
            this.bounds = bounds == null ? new RectInt(0, 0, 0, 0) : bounds;
            this.clickable = clickable;
            this.longClickable = longClickable;
            this.editable = editable;
            this.scrollable = scrollable;
            this.fromPopupWindow = fromPopupWindow;
            this.childCount = childCount;
        }

        boolean hasText() { return !text.isEmpty(); }
        boolean hasSelectedText() { return !selectedText.isEmpty(); }
        boolean hasContentDesc() { return !contentDesc.isEmpty(); }
    }

    static final class TextSegment {
        final SegmentKind kind;
        final String label;
        final String value;

        TextSegment(SegmentKind kind, String label, String value) {
            this.kind = Objects.requireNonNull(kind, "kind");
            this.label = label == null ? "" : label;
            this.value = value == null ? "" : value;
        }
    }

    static final class GrabResult {
        final boolean avoided;
        final PrimaryKind primaryKind;
        final String primaryText;
        final RectInt primaryBounds;
        final RectInt imageBounds;
        final List<TextSegment> segments;
        final String detectedUrl;
        final String detectedAddress;
        final String detectedPhone;

        GrabResult(boolean avoided, PrimaryKind primaryKind, String primaryText,
                   RectInt primaryBounds, RectInt imageBounds, List<TextSegment> segments,
                   String detectedUrl, String detectedAddress, String detectedPhone) {
            this.avoided = avoided;
            this.primaryKind = Objects.requireNonNull(primaryKind, "primaryKind");
            this.primaryText = primaryText == null ? "" : primaryText;
            this.primaryBounds = primaryBounds;
            this.imageBounds = imageBounds;
            this.segments = segments == null ? Collections.emptyList() : Collections.unmodifiableList(segments);
            this.detectedUrl = detectedUrl;
            this.detectedAddress = detectedAddress;
            this.detectedPhone = detectedPhone;
        }

        boolean hasContent() {
            return !avoided && primaryKind != PrimaryKind.NONE;
        }

        boolean hasText() {
            return !primaryText.isEmpty();
        }

        boolean hasImage() {
            return imageBounds != null && imageBounds.width() >= MIN_IMAGE_EDGE_PX
                    && imageBounds.height() >= MIN_IMAGE_EDGE_PX;
        }
    }

    private static final GrabResult AVOIDED = new GrabResult(
            true, PrimaryKind.NONE, "", null, null, Collections.emptyList(), null, null, null);
    private static final GrabResult EMPTY = new GrabResult(
            false, PrimaryKind.NONE, "", null, null, Collections.emptyList(), null, null, null);

    private static final Pattern URL_PATTERN = Pattern.compile(
            "https?://[A-Za-z0-9\\-._~:/?#\\[\\]@!$&'()*+,;=%]+",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern PHONE_PATTERN = Pattern.compile(
            "(?<!\\d)(?:\\+?86[-\\s]?)?(?:1[3-9]\\d{9}|0\\d{2,3}-?\\d{7,8}|400-?\\d{3}-?\\d{4})(?!\\d)");
    private static final Pattern ADDRESS_KEYWORD = Pattern.compile(
            "(?:省|市|区|县|镇|街道|路|大道|巷|弄|号|广场|大厦|中心|大楼|园区|小区|花园|机场|火车站|高铁站|地铁站|医院|大学|酒店|宾馆)");
    private static final Pattern SENTENCE_SPLIT = Pattern.compile("[\\r\\n]+|(?<=[。！？!?；;])\\s*");

    private static final String[] HOLD_KEYWORDS = {
            "按住说话", "松开结束", "松开发送", "按住拍", "按住录制", "按住录音",
            "按住讲话", "按住发语音", "松手发送", "上滑取消发送", "长按倍速", "倍速播放中", "长按加速",
            "松开发送语音", "松开手指发送语音", "松开手指结束录音", "松手发送语音",
            "上滑取消，松开发送", "长按空格说话", "长按空格语音输入", "长按点赞", "一键三连",
            "hold to talk", "push to talk", "hold to record", "record voice", "voice message button"
    };
    private static final Pattern PLAYBACK_HOLD = Pattern.compile(
            "(?:正在)?[1-9](?:\\.\\d{1,2})?倍速播放中?");
    private static final Pattern LIKE_BUTTON = Pattern.compile(
            "(?:已)?点赞(?:[ ，,·]*\\d+(?:\\.\\d+)?[万亿]?)?(?:[ ，,·]*(?:按钮|长按一键三连))?");
    private static final String[] VOICE_ID_HINTS = {
            "voice_btn", "voice_record", "record_btn", "chatting_voice", "ptt_", "audio_record", "hold_talk",
            "btn_voice_record", "hold_to_talk", "push_to_talk", "press_to_talk"
    };
    private static final String[] VIDEO_OR_GAME_CLASSES = {
            "SurfaceView", "GLSurfaceView", "VideoView", "PlayerView", "StyledPlayerView",
            "IjkVideoView", "DanmakuView", "UnityPlayer", "GameActivity", "Cocos2dx"
    };
    private static final String[] IMAGE_CLASSES = {
            "ImageView", "PhotoView", "SubsamplingScaleImageView", "SimpleDraweeView",
            "DraweeView", "WxImageView", "MultiTouchImageView", "BigImageView", "Fresco",
            "PicView", "PictureView", "CoverView", "PosterView", "StickerView",
            "GifView", "EmojiView", "NineGrid", "FeedPic", "MediaImage", "AsyncImage"
    };
    private static final String[] IMAGE_ID_HINTS = {
            "pic", "photo", "image", "img", "cover", "poster", "thumb", "banner",
            "media", "sticker", "gif", "nine_grid", "mblog_pic", "chatting_content_iv", "feed_pic"
    };
    private static final String[] NON_IMAGE_ID_HINTS = {
            "video", "player", "voice", "audio", "close", "back", "arrow", "btn", "button",
            "touch_outside", "scrim", "backdrop", "mask", "bg", "background", "empty",
            "blank", "space", "divider", "placeholder", "decor", "root", "statusbar", "navigationbar"
    };
    private static final String[] NON_VISUAL_LEAF_CLASSES = {
            "TextView", "EditText", "Button", "CheckBox", "Switch", "RadioButton",
            "WebView", "RecyclerView", "ListView", "ScrollView", "NestedScrollView",
            "ViewPager", "SeekBar", "ProgressBar", "Layout", "ViewGroup", "Space"
    };
    private static final String[] SCRIM_ID_HINTS = {
            "touch_outside", "scrim", "backdrop", "dim_view", "dim_bg",
            "sheet_mask", "mask_view", "overlay_bg", "design_bottom_sheet_scrim"
    };
    private static final String[] SCRIM_DESC_NOISE = {
            "关闭工作表", "close sheet", "dismiss", "关闭弹窗", "收起",
            "点击关闭", "点击空白处关闭", "navigate up", "转到上一层级", "折叠工作表"
    };
    private static final String[] GENERIC_CHINESE_ACTION_NOISE = {
            "返回", "更多", "关闭", "确定", "取消", "发送", "复制", "转发", "收藏", "删除",
            "多选", "引用", "搜一搜", "翻译", "提醒", "撤回", "听筒播放", "扬声器播放",
            "语音", "表情", "更多功能", "切换到键盘", "切换到按住说话",
            "分享", "保存", "保存图片", "保存原图", "识别图中二维码", "举报", "屏蔽",
            "不感兴趣", "关闭工作表", "收起", "点赞", "评论", "投币", "赞", "复制链接", "查看原图",
            "share", "save", "copy", "more", "close", "cancel"
    };

    private ContentGrabPolicy() {}

    /** Strict package ownership verification for inspected accessibility roots. */
    static boolean matchesExpectedPackage(String nodePackage, String expectedPackage) {
        if (expectedPackage == null || expectedPackage.isEmpty()) return false;
        if (nodePackage == null || nodePackage.isEmpty()) return false;
        return expectedPackage.equals(nodePackage);
    }

    /**
     * Evaluates hit nodes at finger coordinates and optional nearby sibling/container nodes.
     * {@code hitNodes} should be ordered deepest/smallest first.
     */
    static GrabResult extract(List<NodeSnapshot> hitNodes, List<NodeSnapshot> containerNodes,
                              int canvasW, int canvasH, float displayDensity) {
        if (canvasW <= 0 || canvasH <= 0) return EMPTY;
        List<NodeSnapshot> mainHits = filterPreferredWindow(hitNodes);
        if (mainHits.isEmpty()) return EMPTY;

        long canvasArea = (long) canvasW * (long) canvasH;
        if (shouldAvoidAutoGrab(hitNodes, mainHits, canvasArea, displayDensity)) {
            return AVOIDED;
        }

        // 1. Find best text node directly under finger.
        NodeSnapshot bestTextNode = findBestTextNode(mainHits, canvasArea);
        String primaryText = "";
        RectInt textBounds = null;
        if (bestTextNode != null) {
            primaryText = bestTextNode.hasSelectedText() ? bestTextNode.selectedText
                    : bestTextNode.hasText() ? bestTextNode.text : bestTextNode.contentDesc;
            textBounds = bestTextNode.bounds.clampTo(canvasW, canvasH);
        }

        // 2. Find best image node under finger (or inside immediate card container if finger hit a visual card).
        NodeSnapshot bestImageNode = findBestImageNode(mainHits, canvasW, canvasH, displayDensity, true);
        if (bestImageNode == null && containerNodes != null && !containerNodes.isEmpty()) {
            bestImageNode = findBestImageNode(filterPreferredWindow(containerNodes), canvasW, canvasH, displayDensity, false);
        }
        RectInt imageBounds = bestImageNode == null ? null : bestImageNode.bounds.clampTo(canvasW, canvasH);
        if (imageBounds != null && (imageBounds.width() < MIN_IMAGE_EDGE_PX || imageBounds.height() < MIN_IMAGE_EDGE_PX)) {
            imageBounds = null;
        }

        // 3. If no direct text under finger, see if the enclosing card container has meaningful title/body text.
        List<String> extraTexts = new ArrayList<>();
        if (containerNodes != null && !containerNodes.isEmpty()) {
            for (NodeSnapshot sibling : filterPreferredWindow(containerNodes)) {
                if (sibling == bestTextNode || sibling == null || isScrimOrBackdrop(sibling, canvasArea)) continue;
                String candidate = sibling.hasText() ? sibling.text : sibling.contentDesc;
                if (isMeaningfulText(candidate, sibling) && !candidate.equals(primaryText)) {
                    extraTexts.add(candidate);
                }
            }
        }
        if (primaryText.isEmpty() && imageBounds == null && !extraTexts.isEmpty()) {
            primaryText = extraTexts.get(0);
            for (NodeSnapshot sibling : filterPreferredWindow(containerNodes)) {
                String candidate = sibling.hasText() ? sibling.text : sibling.contentDesc;
                if (primaryText.equals(candidate)) {
                    textBounds = sibling.bounds.clampTo(canvasW, canvasH);
                    break;
                }
            }
        }

        if (primaryText.isEmpty() && imageBounds == null) {
            return EMPTY;
        }

        PrimaryKind kind;
        RectInt primaryBounds;
        if (!primaryText.isEmpty()) {
            // If the user explicitly pressed directly on a large ImageView whose only text is a short generic desc,
            // treat the image as primary while still offering the text in the selection box.
            if (imageBounds != null && bestImageNode != null && mainHits.contains(bestImageNode)
                    && (bestTextNode == null || !bestTextNode.hasText()) && primaryText.length() <= 12) {
                kind = PrimaryKind.IMAGE;
                primaryBounds = imageBounds;
            } else {
                kind = PrimaryKind.TEXT;
                primaryBounds = textBounds != null && !textBounds.isEmpty() ? textBounds : imageBounds;
            }
        } else {
            kind = PrimaryKind.IMAGE;
            primaryBounds = imageBounds;
        }

        String combinedForEntities = primaryText;
        String url = extractFirstUrl(combinedForEntities);
        if (url == null) {
            for (String extra : extraTexts) {
                url = extractFirstUrl(extra);
                if (url != null) break;
            }
        }
        String phone = extractFirstPhone(combinedForEntities);
        String address = detectAddress(combinedForEntities);

        List<TextSegment> segments = buildSegments(bestTextNode, primaryText, extraTexts, url, address, phone);
        return new GrabResult(false, kind, primaryText, primaryBounds, imageBounds, segments, url, address, phone);
    }

    /**
     * When an app popped up a floating menu bar (e.g. WeChat's 复制/转发 popup) over the main chat window,
     * prefer the underlying main application window nodes so we grab the actual message bubble instead of "复制".
     */
    private static List<NodeSnapshot> filterPreferredWindow(List<NodeSnapshot> nodes) {
        if (nodes == null || nodes.isEmpty()) return Collections.emptyList();
        List<NodeSnapshot> mainWindowNodes = new ArrayList<>(nodes.size());
        for (NodeSnapshot n : nodes) {
            if (n != null && !n.fromPopupWindow) mainWindowNodes.add(n);
        }
        return mainWindowNodes.isEmpty() ? nodes : mainWindowNodes;
    }

    /** Returns true when auto-grab should stand down so push-to-talk, video 2x speed, and games stay intact. */
    static boolean shouldAvoidAutoGrab(List<NodeSnapshot> hits, long canvasArea, float density) {
        return shouldAvoidAutoGrab(hits, hits, canvasArea, density);
    }

    private static boolean shouldAvoidAutoGrab(List<NodeSnapshot> allHits, List<NodeSnapshot> hits,
                                               long canvasArea, float density) {
        if (hits == null || hits.isEmpty()) return true;
        float d = density > 0f ? density : 3f;
        // The app can replace its button with a recording overlay before the probe.
        // Inspect only direct hits (bounded by LiveContentInspector), never siblings.
        for (NodeSnapshot node : allHits) {
            if (node != null && isHoldControl(node)) return true;
        }

        NodeSnapshot deepest = hits.get(0);
        // If ANY hit layer is a large video/game surface (>= 35% of display area), avoid auto-grabbing
        // even when subtitles, transparent player controls, or a surface contentDesc sit above it,
        // unless the user specifically pressed an editable text box.
        if (deepest != null && !deepest.editable) {
            for (NodeSnapshot n : hits) {
                if (n != null && isVideoOrGameSurface(n)
                        && (canvasArea <= 0 || n.bounds.area() >= canvasArea * 0.35)) {
                    return true;
                }
            }
        }

        // If the deepest hit node itself is a tiny clickable icon/chrome button (<= 58dp square)
        // with no meaningful text or media image of its own, stand down even if an enclosing
        // toolbar/header container carries a title text.
        if (deepest != null && deepest.clickable && !deepest.longClickable) {
            float maxEdgeDp = Math.max(deepest.bounds.width(), deepest.bounds.height()) / d;
            boolean deepestHasText = isMeaningfulText(deepest.hasText() ? deepest.text : deepest.contentDesc, deepest);
            boolean deepestIsImage = isCandidateImage(deepest, canvasArea, d);
            if (maxEdgeDp <= 58f && !deepestHasText && !deepestIsImage) {
                return true;
            }
        }
        return false;
    }

    private static boolean isHoldControl(NodeSnapshot node) {
        String lowerId = node.viewId.toLowerCase(Locale.ROOT);
        for (String hint : VOICE_ID_HINTS) {
            if (lowerId.contains(hint)) return true;
        }
        boolean button = node.className.endsWith("Button");
        boolean interactive = button || node.clickable || node.longClickable;
        return holdLabel(node.text, button, interactive) || holdLabel(node.contentDesc, button, interactive);
    }

    private static boolean holdLabel(String label, boolean button, boolean interactive) {
        // Providers often separate characters on recording buttons. Articles mentioning
        // a gesture are still selectable text, even if the article is long-clickable.
        if (label.isEmpty() || (!button && label.length() > 60)) return false;
        String lower = label.toLowerCase(Locale.ROOT).replace('　', ' ').replace('\u00a0', ' ')
                .replace('\u200b', ' ').replace('\u202f', ' ').replace('\n', ' ').replace('\t', ' ').trim();
        if (button && !lower.isEmpty() && lower.charAt(0) > 127) lower = lower.replace(" ", "");
        for (String kw : HOLD_KEYWORDS) {
            if (button ? lower.contains(kw) : holdPrefix(lower, kw)) return true;
        }
        return (lower.contains("倍速") && PLAYBACK_HOLD.matcher(lower.replace(" ", "")).matches())
                || (interactive && lower.contains("点赞") && LIKE_BUTTON.matcher(lower).matches());
    }

    // Skip spacing between Chinese characters, but keep the boundary before the next hint.
    private static boolean holdPrefix(String label, String keyword) {
        boolean spaced = keyword.charAt(0) > 127;
        int end = 0;
        for (int i = 0; i < keyword.length(); i++) {
            while (spaced && end < label.length() && label.charAt(end) == ' ') end++;
            if (end == label.length() || label.charAt(end) != keyword.charAt(i)) return false;
            end++;
        }
        return end == label.length() || "，,。· ".indexOf(label.charAt(end)) >= 0;
    }

    static boolean isVideoOrGameClassName(String className) {
        if (className == null || className.isEmpty()) return false;
        for (String pattern : VIDEO_OR_GAME_CLASSES) {
            if (className.contains(pattern)) return true;
        }
        return false;
    }

    private static boolean isVideoOrGameSurface(NodeSnapshot node) {
        if (node == null) return false;
        if (isVideoOrGameClassName(node.className)) return true;
        if (!node.className.endsWith("TextureView")) return false;
        String id = node.viewId.toLowerCase(Locale.ROOT);
        return id.contains("video") || id.contains("player") || id.contains("danmaku");
    }

    static boolean isImageHint(String className, String viewId) {
        if (isImageClass(className)) return true;
        if (viewId == null || viewId.isEmpty() || hasNonImageIdHint(viewId)) return false;
        String lower = viewId.toLowerCase(Locale.ROOT);
        for (String hint : IMAGE_ID_HINTS) {
            if (lower.contains(hint)) return true;
        }
        return false;
    }

    private static boolean hasNonImageIdHint(String viewId) {
        if (viewId == null || viewId.isEmpty()) return false;
        String lower = viewId.toLowerCase(Locale.ROOT);
        for (String bad : NON_IMAGE_ID_HINTS) {
            if (lower.contains(bad)) return true;
        }
        return false;
    }

    private static boolean isImageClass(String className) {
        if (className == null || className.isEmpty()) return false;
        if (className.contains("ImageButton")) return false;
        for (String pattern : IMAGE_CLASSES) {
            if (className.contains(pattern)) return true;
        }
        return false;
    }

    /** Matches explicit bottom-sheet / modal scrims and dismiss overlays regardless of size. */
    private static boolean isExplicitScrim(NodeSnapshot node) {
        if (node == null) return true;
        String lowerId = node.viewId.toLowerCase(Locale.ROOT);
        for (String hint : SCRIM_ID_HINTS) {
            if (lowerId.contains(hint)) return true;
        }
        String lowerDesc = node.contentDesc.toLowerCase(Locale.ROOT);
        if (!lowerDesc.isEmpty()) {
            for (String noise : SCRIM_DESC_NOISE) {
                if (noise.equals(lowerDesc)) return true;
            }
        }
        return false;
    }

    private static boolean isScrimOrBackdrop(NodeSnapshot node, long canvasArea) {
        if (isExplicitScrim(node)) return true;
        // Huge non-image container carrying only a short accessibility label (e.g. bottom-sheet dismiss backdrop).
        if (!node.hasText() && node.hasContentDesc() && node.contentDesc.length() <= 16
                && !isImageHint(node.className, node.viewId)
                && canvasArea > 0 && node.bounds.area() >= canvasArea * 0.65) {
            return true;
        }
        return false;
    }

    private static boolean isNonVisualLeafClass(String className) {
        if (className == null || className.isEmpty()) return false;
        for (String pattern : NON_VISUAL_LEAF_CLASSES) {
            if (className.contains(pattern)) return true;
        }
        return false;
    }

    private static NodeSnapshot findBestTextNode(List<NodeSnapshot> hits, long canvasArea) {
        // First pass: prefer explicit active text selection or real text() on deepest nodes.
        for (NodeSnapshot node : hits) {
            if (node == null || isHoldControl(node) || isScrimOrBackdrop(node, canvasArea)) continue;
            if (node.hasSelectedText()) return node;
            if (node.hasText() && isMeaningfulText(node.text, node)) return node;
        }
        // Second pass: fall back to rich contentDescription (skipping scrims & huge container labels).
        for (NodeSnapshot node : hits) {
            if (node == null || isHoldControl(node) || isScrimOrBackdrop(node, canvasArea)) continue;
            if (canvasArea > 0 && node.bounds.area() >= canvasArea * 0.55 && node.contentDesc.length() <= 24) {
                continue;
            }
            if (node.hasContentDesc() && isMeaningfulText(node.contentDesc, node)) return node;
        }
        return null;
    }

    private static NodeSnapshot findBestImageNode(List<NodeSnapshot> nodes, int canvasW, int canvasH,
                                                  float density, boolean allowVisualLeafFallback) {
        long canvasArea = (long) canvasW * (long) canvasH;
        float d = density > 0f ? density : 3f;
        for (NodeSnapshot node : nodes) {
            // Only skip explicit scrims here so legitimate full-screen PhotoView/ImageView with
            // short contentDescription like "图片"/"第1张" is never falsely excluded.
            if (node == null || isHoldControl(node) || isVideoOrGameSurface(node)
                    || isExplicitScrim(node)) continue;
            if (isCandidateImage(node, canvasArea, d)) {
                return node;
            }
        }
        if (!allowVisualLeafFallback) return null;
        // Fallback for apps (e.g. Weibo / WeChat / Xiaohongshu) using obfuscated or custom Canvas photo views
        // whose accessibility className is plain android.view.View instead of ImageView.
        int limit = Math.min(3, nodes.size());
        for (int i = 0; i < limit; i++) {
            NodeSnapshot node = nodes.get(i);
            if (node == null || isHoldControl(node) || isVideoOrGameSurface(node)
                    || isScrimOrBackdrop(node, canvasArea)) continue;
            if (isVisualMediaLeaf(node, canvasArea, d)) {
                return node;
            }
        }
        return null;
    }

    private static boolean isCandidateImage(NodeSnapshot node, long canvasArea, float density) {
        if (!isImageHint(node.className, node.viewId)) return false;
        int w = node.bounds.width();
        int h = node.bounds.height();
        if (w < MIN_IMAGE_EDGE_PX || h < MIN_IMAGE_EDGE_PX) return false;
        float minEdgeDp = Math.min(w, h) / density;
        float maxEdgeDp = Math.max(w, h) / density;
        // Skip small UI icons / avatars <= 48dp square unless it's clearly a media thumbnail/photo.
        if (maxEdgeDp <= 48f) return false;
        if (minEdgeDp < 36f) return false;
        // Full-screen photo viewers are valid images; ignore degenerate 0-area or full chrome backdrops.
        return canvasArea <= 0 || node.bounds.area() <= canvasArea;
    }

    private static boolean isVisualMediaLeaf(NodeSnapshot node, long canvasArea, float density) {
        if (node.childCount != 0) return false;
        if (node.editable || node.scrollable) return false;
        if (!(node.clickable || node.longClickable)) return false;
        if (hasNonImageIdHint(node.viewId)) return false;
        if (isNonVisualLeafClass(node.className)) return false;
        if (node.hasText() || isMeaningfulText(node.contentDesc, node)) return false;
        int w = node.bounds.width();
        int h = node.bounds.height();
        if (w < MIN_IMAGE_EDGE_PX || h < MIN_IMAGE_EDGE_PX) return false;
        float minEdgeDp = Math.min(w, h) / density;
        float maxEdgeDp = Math.max(w, h) / density;
        if (minEdgeDp < 72f || maxEdgeDp < 96f) return false;
        if (canvasArea > 0) {
            long area = node.bounds.area();
            // Reject tiny decorations and full-screen clickable backgrounds (>85% requires explicit image hint).
            if (area < canvasArea * 0.025 || area > canvasArea * 0.85) return false;
        }
        return true;
    }

    private static boolean isMeaningfulText(String text, NodeSnapshot node) {
        if (text == null) return false;
        String trimmed = text.trim();
        if (trimmed.isEmpty()) return false;
        // Single punctuation or control character is not worth grabbing.
        if (trimmed.length() == 1 && !Character.isLetterOrDigit(trimmed.charAt(0))) return false;
        String lower = trimmed.toLowerCase(Locale.ROOT);
        for (String scrim : SCRIM_DESC_NOISE) {
            if (scrim.equals(lower)) return false;
        }
        // Filter out chrome/popup button labels like "返回", "发送", "分享", "关闭工作表".
        boolean isButtonLike = node != null && (node.className.contains("Button")
                || node.className.contains("ImageView") || node.fromPopupWindow);
        if (trimmed.length() <= 10) {
            for (String noise : GENERIC_CHINESE_ACTION_NOISE) {
                if (noise.equals(lower) && (isButtonLike || (node != null && node.clickable && !node.longClickable))) {
                    return false;
                }
            }
        }
        return true;
    }

    private static List<TextSegment> buildSegments(NodeSnapshot primaryNode, String primaryText,
                                                   List<String> extraTexts, String url,
                                                   String address, String phone) {
        List<TextSegment> out = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();

        if (primaryNode != null && primaryNode.hasSelectedText()) {
            addSegment(out, seen, SegmentKind.SELECTED_TEXT, "选中文字", primaryNode.selectedText);
        }
        if (primaryText != null && !primaryText.isEmpty()) {
            addSegment(out, seen, SegmentKind.FULL_TEXT, "整段文字", primaryText);
        }
        if (url != null && !url.isEmpty()) {
            addSegment(out, seen, SegmentKind.URL, "链接", url);
        }
        if (address != null && !address.isEmpty() && !address.equals(primaryText)) {
            addSegment(out, seen, SegmentKind.ADDRESS, "地址", address);
        }
        if (phone != null && !phone.isEmpty() && !phone.equals(primaryText)) {
            addSegment(out, seen, SegmentKind.PHONE, "号码", phone);
        }
        // Split multi-line / multi-sentence text into quick selectable snippets.
        if (primaryText != null && primaryText.length() > 18) {
            String[] parts = SENTENCE_SPLIT.split(primaryText);
            if (parts.length > 1) {
                int idx = 1;
                for (String raw : parts) {
                    if (out.size() >= MAX_SEGMENTS) break;
                    String part = raw.trim();
                    if (part.length() < 3 || part.equals(primaryText)) continue;
                    if (addSegment(out, seen, SegmentKind.SNIPPET, "片段 " + idx, part)) {
                        idx++;
                    }
                }
            }
        }
        // Include nearby sibling text (e.g. card title + subtitle).
        if (extraTexts != null) {
            int idx = 1;
            for (String extra : extraTexts) {
                if (out.size() >= MAX_SEGMENTS) break;
                if (addSegment(out, seen, SegmentKind.SNIPPET, "卡片文字 " + idx, extra)) {
                    idx++;
                }
            }
        }
        return out;
    }

    private static boolean addSegment(List<TextSegment> out, Set<String> seen,
                                      SegmentKind kind, String label, String value) {
        if (out.size() >= MAX_SEGMENTS || value == null) return false;
        String clean = value.trim();
        if (clean.isEmpty() || !seen.add(clean)) return false;
        out.add(new TextSegment(kind, label, clean));
        return true;
    }

    static String extractFirstUrl(String text) {
        if (text == null || text.isEmpty()) return null;
        Matcher m = URL_PATTERN.matcher(text);
        if (!m.find()) return null;
        String raw = m.group();
        // Strip common trailing Chinese/ASCII punctuation that sticks to URLs in chat messages.
        while (!raw.isEmpty()) {
            char last = raw.charAt(raw.length() - 1);
            if (last == '.' || last == ',' || last == ';' || last == ':' || last == ')' || last == ']'
                    || last == '>' || last == '"' || last == '\'' || last == '!' || last == '?'
                    || last == '，' || last == '。' || last == '；' || last == '！' || last == '？'
                    || last == '）' || last == '】' || last == '》') {
                raw = raw.substring(0, raw.length() - 1);
            } else {
                break;
            }
        }
        return raw.length() >= 10 ? raw : null;
    }

    static String extractFirstPhone(String text) {
        if (text == null || text.isEmpty()) return null;
        Matcher m = PHONE_PATTERN.matcher(text);
        return m.find() ? m.group().trim() : null;
    }

    static String detectAddress(String text) {
        if (text == null) return null;
        String trimmed = text.trim();
        if (trimmed.length() < 4 || trimmed.length() > 240) return null;
        // Split by lines and sentences so an address followed by a URL in another sentence is still detected.
        String[] parts = SENTENCE_SPLIT.split(trimmed);
        for (String part : parts) {
            String candidate = part.trim();
            if (candidate.length() < 4 || candidate.length() > 64) continue;
            if (candidate.contains("http://") || candidate.contains("https://")) continue;
            if (ADDRESS_KEYWORD.matcher(candidate).find()) {
                return candidate;
            }
        }
        return null;
    }

    private static String clean(String value) {
        return value == null ? "" : value.trim();
    }
}

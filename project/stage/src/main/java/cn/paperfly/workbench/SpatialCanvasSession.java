package cn.paperfly.workbench;

import cn.paperfly.workbench.model.CropRegion;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Session-only, unbounded board. A thousand world units span the shorter viewport axis at 1x.
 * The logical app canvas never changes with the camera. All screen projections are reusable.
 */
final class SpatialCanvasSession {
    static final float MIN_ZOOM = .06f, MAX_ZOOM = 5f;
    private static final float MIN_EDGE = 240f, MAX_EDGE = 1450f;
    private static final float GRID_STEP = 940f;

    static final class Tile {
        final String id;
        String title;
        float x, y, width, height;
        float left, top, right, bottom;
        boolean visible, active;
        int z;

        Tile(String id) { this.id = id; }

        void position(int place, float step) {
            x = (place % 3) * step;
            y = (place / 3) * step;
        }

        float edge() { return Math.max(width, height); }

        void resize(float edge, float aspect) {
            edge = Math.max(MIN_EDGE, Math.min(MAX_EDGE, edge));
            width = aspect > 1f ? edge : edge * aspect;
            height = aspect > 1f ? edge / aspect : edge;
        }

        boolean hit(float sx, float sy) {
            return sx >= left && sx < right && sy >= top && sy < bottom;
        }
    }

    private final Map<String, Tile> byId = new LinkedHashMap<>();
    private final List<Tile> order = new ArrayList<>();
    private final StageMotion cameraX = new StageMotion(0), cameraY = new StageMotion(0);
    // Keep the spring's settling threshold in world units for consistent precision.
    private final StageMotion magnification = new StageMotion(1000);
    private int nextPlace;
    private float gridStep = GRID_STEP;
    private float base = 1f;
    private boolean preview, fitAll, entered;
    private String aligned;
    private float minimumZoom = MIN_ZOOM;
    private String focused;
    // Temporary reading changes only the camera. Never copy or reinstate a removed tile.
    private record ReturnView(String focus, String aligned, boolean fitAll, float x, float y,
                              float zoom, boolean navigating) {}
    private ReturnView previous;
    // Freeze the minimap projection for the active drag so moving past the border stays linear.
    private float mapDragScale, mapDragOriginX, mapDragOriginY, mapDragOffsetX, mapDragOffsetY;
    int width, height;
    float mapLeft, mapTop, mapRight, mapBottom;

    int size() { return order.size(); }
    Tile at(int i) { return order.get(i); }
    Tile get(String id) { return byId.get(id); }
    String focusedId() { return focused; }
    boolean isVisible(String id) { Tile tile = get(id); return tile != null && tile.visible; }
    boolean active(String id) { Tile tile = get(id); return tile != null && tile.active; }
    boolean preview() { return preview; }
    float zoom() { return (float) magnification.value * .001f; }
    float scale() { return base * zoom(); }
    float centerX() { return (float) cameraX.value; }
    float centerY() { return (float) cameraY.value; }
    float mapScale(float innerWidth, float innerHeight) {
        float spanX = mapRight - mapLeft, spanY = mapBottom - mapTop;
        if (!(innerWidth > 0 && innerHeight > 0 && spanX > 0 && spanY > 0)) return 0f;
        float result = Math.min(innerWidth / spanX, innerHeight / spanY);
        return Float.isFinite(result) ? result : 0f;
    }
    float worldX(float screenX) { return centerX() + (screenX - width * .5f) / scale(); }
    float worldY(float screenY) { return centerY() + (screenY - height * .5f) / scale(); }

    void viewport(int width, int height) {
        if (this.width == width && this.height == height) return;
        this.width = Math.max(1, width);
        this.height = Math.max(1, height);
        endMapDrag();
        base = Math.min(this.width, this.height) * .001f;
        // Recompute automatic fits after rotation. A manually panned view keeps its camera.
        if (fitAll) fitBoard(false);
        else if (aligned != null) align(aligned, false);
    }

    Tile put(String id, String title, int canvasWidth, int canvasHeight) {
        return put(id, title, canvasWidth, canvasHeight, null);
    }

    Tile put(String id, String title, int canvasWidth, int canvasHeight, CropRegion region) {
        Tile tile = get(id);
        if (tile == null) {
            tile = new Tile(id);
            tile.position(nextPlace++, gridStep);
            tile.z = order.size();
            byId.put(id, tile);
            order.add(tile);
            if (focused == null) focused = id;
        }
        tile.title = title;
        // Project the selected area as the tile so the handle, outline and hit box agree.
        float width = canvasWidth, height = canvasHeight;
        if (region != null) {
            width *= region.right - region.left;
            height *= region.bottom - region.top;
        }
        float oldWidth = tile.width, oldHeight = tile.height;
        tile.resize(tile.edge() == 0 ? 785f : tile.edge(), Math.max(1f, width) / Math.max(1f, height));
        // A new aspect can move the handle off screen. Only refit an automatic reading view.
        if ((tile.width != oldWidth || tile.height != oldHeight) && id.equals(aligned)) align(id, false);
        return tile;
    }

    void remove(String id) {
        Tile tile = byId.remove(id);
        if (tile == null) return;
        order.remove(tile);
        if (id.equals(aligned)) aligned = null;
        if (id.equals(focused)) focused = order.isEmpty() ? null : at(size() - 1).id;
        for (int i = 0; i < size(); i++) at(i).z = i;
        if (order.isEmpty()) reset();
    }

    /** Explicit only. Moving, focusing and closing tiles must never reflow their neighbours. */
    void arrangeGrid() {
        gridStep = GRID_STEP;
        for (Tile tile : byId.values()) gridStep = Math.max(gridStep, tile.edge() + 120f);
        nextPlace = 0;
        for (Tile tile : byId.values()) tile.position(nextPlace++, gridStep);
    }

    void reset() {
        gridStep = GRID_STEP;
        byId.clear();
        order.clear();
        nextPlace = 0;
        focused = null;
        previous = null;
        cameraX.snap(0);
        cameraY.snap(0);
        magnification.snap(1000);
        minimumZoom = MIN_ZOOM;
        aligned = null;
        preview = fitAll = false;
        entered = false;
        endMapDrag();
    }

    void enter(String id) {
        Tile tile = get(id);
        if (tile == null) return;
        // At first entry an app can be visible only as a sliver in the next column.
        // On later visits respect the user's camera as long as the app is in view.
        if (!tile.visible || !entered && (tile.left < 0 || tile.right > width || tile.top < 0 || tile.bottom > height)) {
            align(id, false);
            project(false);
        } else focus(id);
        entered = true;
    }

    void focus(String id) {
        Tile tile = get(id);
        if (tile == null) return;
        if (!id.equals(focused)) aligned = null;
        focused = id;
        if (tile.z == size() - 1) return;
        order.remove(tile.z);
        order.add(tile);
        for (int i = tile.z; i < size(); i++) at(i).z = i;
    }

    void align(String id, boolean animate) {
        Tile tile = get(id);
        if (tile == null) return;
        focus(id);
        float fit = Math.min(width * .91f / tile.width, height * .83f / tile.height) / base;
        fly(tile.x, tile.y, fit, animate);
        aligned = id;
    }

    void rememberView(boolean navigating) {
        if (previous == null)
            previous = new ReturnView(focused, aligned, fitAll, centerX(), centerY(), zoom(), navigating);
    }

    boolean canRestore() { return previous != null; }

    /** Return the old input owner (host when navigating, otherwise the visible app). */
    boolean restoreView(boolean animate) {
        ReturnView view = previous;
        if (view == null) return false;
        previous = null;
        boolean missing = get(view.focus) == null;
        if (!missing) focus(view.focus);
        if (view.fitAll) fitBoard(animate);
        else if (get(view.aligned) != null) align(view.aligned, animate);
        else fly(view.x, view.y, view.zoom, animate);
        return view.navigating || missing;
    }

    void fitBoard() { fitBoard(true); }

    private void fitBoard(boolean animate) {
        if (order.isEmpty()) return;
        float l = Float.MAX_VALUE, t = Float.MAX_VALUE, r = -Float.MAX_VALUE, b = -Float.MAX_VALUE;
        for (int i = 0; i < size(); i++) {
            Tile tile = at(i);
            l = Math.min(l, tile.x - tile.width * .5f);
            t = Math.min(t, tile.y - tile.height * .5f);
            r = Math.max(r, tile.x + tile.width * .5f);
            b = Math.max(b, tile.y + tile.height * .5f);
        }
        float fit = Math.min(width * .91f / (r - l), height * .83f / (b - t)) / base;
        minimumZoom = Math.min(MIN_ZOOM, fit);
        fly((l + r) * .5f, (t + b) * .5f, Math.min(.44f, fit), animate);
        fitAll = true;
    }

    void fly(float x, float y, float zoom, boolean animate) {
        aligned = null;
        fitAll = false;
        float target = Math.min(MAX_ZOOM, Math.max(minimumZoom, zoom)) * 1000f;
        if (animate) {
            cameraX.target(x);
            cameraY.target(y);
            magnification.target(target);
        } else {
            cameraX.snap(x);
            cameraY.snap(y);
            magnification.snap(target);
        }
    }

    boolean step(double seconds) {
        return cameraX.step(seconds) | cameraY.step(seconds) | magnification.step(seconds);
    }

    void gesture(float fromX, float fromY, float toX, float toY, float zoomFactor) {
        if (!Float.isFinite(zoomFactor) || zoomFactor <= 0) return;
        float zoom = Math.max(minimumZoom, Math.min(MAX_ZOOM, zoom() * zoomFactor));
        float x = worldX(fromX) - (toX - width * .5f) / (base * zoom);
        float y = worldY(fromY) - (toY - height * .5f) / (base * zoom);
        fly(x, y, zoom, false);
    }

    /** A held tilt should never send the camera indefinitely into empty space. Touch stays unbounded. */
    boolean panByTilt(float dx, float dy) {
        if (order.isEmpty() || !Float.isFinite(dx) || !Float.isFinite(dy)) return false;
        float x = centerX(), y = centerY();
        // Include the current centre so resuming from a manual pan never snaps back to a window.
        float left = x, top = y, right = x, bottom = y;
        for (int i = 0; i < size(); i++) {
            Tile tile = at(i);
            left = Math.min(left, tile.x - tile.width * .5f);
            right = Math.max(right, tile.x + tile.width * .5f);
            top = Math.min(top, tile.y - tile.height * .5f);
            bottom = Math.max(bottom, tile.y + tile.height * .5f);
        }
        float nextX = Math.max(left, Math.min(right, x + dx / scale()));
        float nextY = Math.max(top, Math.min(bottom, y + dy / scale()));
        if (nextX == x && nextY == y) return false;
        aligned = null;
        fitAll = false;
        cameraX.snap(nextX);
        cameraY.snap(nextY);
        return true;
    }

    boolean beginMapDrag(float screenX, float screenY, float mapOriginX, float mapOriginY, float mapScale) {
        endMapDrag();
        if (!(mapScale > 0f && Float.isFinite(mapScale)
                && Float.isFinite(mapOriginX) && Float.isFinite(mapOriginY)
                && Float.isFinite(screenX) && Float.isFinite(screenY))) return false;
        float wx = (screenX - mapOriginX) / mapScale;
        float wy = (screenY - mapOriginY) / mapScale;
        if (!Float.isFinite(wx) || !Float.isFinite(wy)) return false;
        mapDragScale = mapScale;
        mapDragOriginX = mapOriginX;
        mapDragOriginY = mapOriginY;
        // Preserve the initial grab offset so dragging anywhere on the minimap pans smoothly
        // in the pointer's direction without an initial lurch, while tapping still jumps directly.
        mapDragOffsetX = centerX() - wx;
        mapDragOffsetY = centerY() - wy;
        return true;
    }

    boolean dragMap(float screenX, float screenY) {
        if (mapDragScale <= 0f || !Float.isFinite(screenX) || !Float.isFinite(screenY)) return false;
        float x = (screenX - mapDragOriginX) / mapDragScale + mapDragOffsetX;
        float y = (screenY - mapDragOriginY) / mapDragScale + mapDragOffsetY;
        if (!Float.isFinite(x) || !Float.isFinite(y)) return false;
        fly(x, y, zoom(), false);
        return true;
    }

    boolean tapMap(float screenX, float screenY) {
        if (mapDragScale <= 0f || !Float.isFinite(screenX) || !Float.isFinite(screenY)) return false;
        float x = (screenX - mapDragOriginX) / mapDragScale;
        float y = (screenY - mapDragOriginY) / mapDragScale;
        if (!Float.isFinite(x) || !Float.isFinite(y)) return false;
        fly(x, y, zoom(), true);
        return true;
    }

    void endMapDrag() {
        mapDragScale = 0f;
        mapDragOriginX = 0f;
        mapDragOriginY = 0f;
        mapDragOffsetX = 0f;
        mapDragOffsetY = 0f;
    }

    void place(String id, float sx, float sy) {
        Tile tile = get(id);
        if (tile == null) return;
        aligned = null;
        fitAll = false;
        tile.x = worldX(sx);
        tile.y = worldY(sy);
        project(false);
    }

    void drag(Tile tile, float dx, float dy, boolean resize) {
        if (tile == null || get(tile.id) != tile) return;
        aligned = null;
        fitAll = false;
        if (resize) {
            float w = tile.width, h = tile.height;
            // Project the pointer onto the diagonal. The opposite corner remains fixed.
            float factor = 1f + (w * dx + h * dy) / ((w * w + h * h) * scale());
            tile.resize(tile.edge() * factor, w / h);
            tile.x += (tile.width - w) * .5f;
            tile.y += (tile.height - h) * .5f;
        } else {
            tile.x += dx / scale();
            tile.y += dy / scale();
        }
    }

    /** Return true only at a visibility / prefetch boundary. No allocations in a camera frame. */
    boolean project(boolean moving) {
        float s = scale();
        preview = zoom() <= (preview ? .54f : .46f);
        float margin = moving ? Math.min(width, height) * .13f : 0f;
        float cx = centerX(), cy = centerY();
        mapLeft = worldX(0);
        mapTop = worldY(0);
        mapRight = worldX(width);
        mapBottom = worldY(height);
        boolean changed = false;
        for (int i = 0; i < size(); i++) {
            Tile tile = at(i);
            float l = tile.x - tile.width * .5f, t = tile.y - tile.height * .5f;
            tile.left = (l - cx) * s + width * .5f;
            tile.top = (t - cy) * s + height * .5f;
            tile.right = tile.left + tile.width * s;
            tile.bottom = tile.top + tile.height * s;
            boolean visible = tile.left < width && tile.right > 0 && tile.top < height && tile.bottom > 0;
            boolean active = !preview && tile.left < width + margin && tile.right > -margin
                    && tile.top < height + margin && tile.bottom > -margin;
            changed |= active != tile.active || visible != tile.visible;
            tile.active = active;
            tile.visible = visible;
            mapLeft = Math.min(mapLeft, l);
            mapTop = Math.min(mapTop, t);
            mapRight = Math.max(mapRight, l + tile.width);
            mapBottom = Math.max(mapBottom, t + tile.height);
        }
        return changed;
    }
}

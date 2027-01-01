package cn.paperfly.workbench;

/** Scene pixels only. The pointer owns the drop, even when the preview must avoid an edge. */
final class TransferDragPose {
    float cardX, cardY, labelX, labelY;
    float topInset, dockCenterX = -1;
    int imageWidth, imageHeight;
    boolean labelFits;
    private boolean preferLeft;

    void enterTarget(float sceneWidth, float pointerX) {
        preferLeft = pointerX > sceneWidth / 2;
    }

    void fitImage(int width, int height, int maxWidth, int maxHeight) {
        float scale = Math.min((float) maxWidth / Math.max(1, width),
                (float) maxHeight / Math.max(1, height));
        imageWidth = Math.max(1, Math.round(width * scale));
        imageHeight = Math.max(1, Math.round(height * scale));
    }

    void placeCard(float width, float height, float density, float x, float y,
                   float cardWidth, float cardHeight, boolean shelf, float docking) {
        float gutter = 16 * density;
        float top = topInset > 0 ? topInset : (shelf ? 60 : 16) * density;
        float halfW = cardWidth / 2, halfH = cardHeight / 2;
        cardX = clamp(x, halfW + gutter, width - halfW - gutter);
        cardY = clamp(y - halfH - 24 * density, top + halfH, height - halfH - gutter);
        float dockX = dockCenterX < 0 ? width / 2 : clamp(dockCenterX, halfW + gutter, width - halfW - gutter);
        cardX += (dockX - cardX) * docking;
        cardY += (top + halfH * .62f - cardY) * docking;
    }

    void place(float width, float height, float density, float x, float y,
               float cardWidth, float cardHeight, float labelWidth, float labelHeight,
               boolean shelf, float docking) {
        placeCard(width, height, density, x, y, cardWidth, cardHeight, shelf, docking);
        float gutter = 16 * density;
        float top = topInset > 0 ? topInset : (shelf ? 60 : 16) * density;
        float halfW = cardWidth / 2, halfH = cardHeight / 2;
        float dx = halfW + labelWidth / 2 + gutter;
        float dy = halfH + labelHeight / 2 + gutter;
        float minX = labelWidth / 2 + 8 * density;
        float minY = labelHeight / 2 + top;
        float maxY = height - labelHeight / 2 - 8 * density;
        labelY = clamp(cardY, minY, maxY);
        labelFits = width >= 2 * minX && maxY >= minY;
        boolean rightFits = cardX + dx <= width - minX;
        boolean leftFits = cardX - dx >= minX;
        if (rightFits || leftFits) {
            // Keep the chosen side until it actually runs out of room.
            if (!leftFits || !rightFits) preferLeft = leftFits;
            labelX = preferLeft ? cardX - dx : cardX + dx;
        } else {
            labelX = clamp(cardX, minX, width - minX);
            float below = Math.max(cardY + dy, y + 36 * density + labelHeight / 2);
            labelY = below <= maxY ? below : cardY - dy;
            // Short screens still get the plus badge and the window outline.
            labelFits &= labelY >= minY && labelY <= maxY;
        }
    }

    static float clamp(float n, float min, float max) {
        return max < min ? (min + max) * .5f : Math.max(min, Math.min(max, n));
    }
}

package cn.paperfly.workbench;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Pure-Java arc geometry for the side-rail long-press radial glass menu.
 * Computes button centers, animation launch origin, and a single tight backdrop
 * bounding box for hardware local blur across all four application rail positions.
 */
final class RailRadialMenuLayout {
    enum Placement { LEFT_RAIL, RIGHT_RAIL, TOP_RAIL, BOTTOM_RAIL }

    static final class ButtonFrame {
        final float centerX;
        final float centerY;
        final float circleLeft;
        final float circleTop;
        final float circleRight;
        final float circleBottom;

        ButtonFrame(float centerX, float centerY, float radius) {
            this.centerX = centerX;
            this.centerY = centerY;
            this.circleLeft = centerX - radius;
            this.circleTop = centerY - radius;
            this.circleRight = centerX + radius;
            this.circleBottom = centerY + radius;
        }
    }

    static final class Result {
        final float originX;
        final float originY;
        final int backdropLeft;
        final int backdropTop;
        final int backdropRight;
        final int backdropBottom;
        final List<ButtonFrame> buttons;

        Result(float originX, float originY,
               int backdropLeft, int backdropTop, int backdropRight, int backdropBottom,
               List<ButtonFrame> buttons) {
            this.originX = originX;
            this.originY = originY;
            this.backdropLeft = backdropLeft;
            this.backdropTop = backdropTop;
            this.backdropRight = backdropRight;
            this.backdropBottom = backdropBottom;
            this.buttons = Collections.unmodifiableList(buttons);
        }

        int backdropWidth() { return Math.max(0, backdropRight - backdropLeft); }
        int backdropHeight() { return Math.max(0, backdropBottom - backdropTop); }
    }

    private RailRadialMenuLayout() {}

    static Result compute(
            int sceneWidth,
            int sceneHeight,
            float safeLeft,
            float safeTop,
            float safeRight,
            float safeBottom,
            float cardLeft,
            float cardTop,
            float cardRight,
            float cardBottom,
            Placement placement,
            int count,
            float buttonSize,
            float labelHeight,
            float edgeMargin,
            float cardGap) {
        if (count <= 0 || sceneWidth <= 0 || sceneHeight <= 0 || buttonSize <= 0f) {
            return new Result(0f, 0f, 0, 0, 0, 0, Collections.emptyList());
        }
        float radius = buttonSize * 0.5f;
        float minX = Math.max(0f, safeLeft + edgeMargin + radius);
        float maxX = Math.min(sceneWidth, safeRight - edgeMargin - radius);
        if (maxX < minX) {
            float mid = sceneWidth * 0.5f;
            minX = maxX = mid;
        }
        float minY = Math.max(0f, safeTop + edgeMargin + radius);
        float maxY = Math.min(sceneHeight, safeBottom - edgeMargin - radius - Math.max(0f, labelHeight));
        if (maxY < minY) {
            float mid = sceneHeight * 0.5f;
            minY = maxY = mid;
        }

        float[] rawX = new float[count];
        float[] rawY = new float[count];
        float originX;
        float originY;

        if (placement == Placement.TOP_RAIL || placement == Placement.BOTTOM_RAIL) {
            // Model the arc in the direction away from the card. Labels always sit below the buttons.
            boolean above = placement == Placement.BOTTOM_RAIL;
            float edge = above ? -cardTop + labelHeight : cardBottom;
            float cardCenterX = (cardLeft + cardRight) * 0.5f;
            float orbitR = clamp(Math.max(buttonSize * 2.85f, (cardRight - cardLeft) * 0.85f),
                    buttonSize * 2.85f, buttonSize * 3.6f);
            float midY = edge + cardGap + radius;
            float pivotY = midY - orbitR;
            float desiredSpacing = Math.max(buttonSize * 1.44f, buttonSize + labelHeight * 0.72f);
            float stepRad = count == 1 ? 0f : clamp(desiredSpacing / orbitR, 0.34f, 0.56f);
            float halfSpan = (count - 1) * 0.5f * stepRad;
            float halfWidth = (float) Math.sin(halfSpan) * orbitR;
            float pivotX = clamp(cardCenterX, minX + halfWidth, maxX - halfWidth);
            if (minX + halfWidth > maxX - halfWidth) {
                pivotX = (minX + maxX) * 0.5f;
            }
            for (int i = 0; i < count; i++) {
                float angle = (i - (count - 1) * 0.5f) * stepRad;
                rawX[i] = pivotX + (float) Math.sin(angle) * orbitR;
                rawY[i] = pivotY + (float) Math.cos(angle) * orbitR;
            }
            // Keep the top-most orbs clear of the top-rail card bottom edge.
            float minCardSafeY = edge + cardGap * 0.55f + radius;
            float highestY = Float.POSITIVE_INFINITY;
            for (int i = 0; i < count; i++) highestY = Math.min(highestY, rawY[i]);
            if (highestY < minCardSafeY) {
                float shift = minCardSafeY - highestY;
                for (int i = 0; i < count; i++) rawY[i] += shift;
            }
            // Shift whole arc vertically if it pushes past bottom edge.
            float lowestY = Float.NEGATIVE_INFINITY;
            for (int i = 0; i < count; i++) lowestY = Math.max(lowestY, rawY[i]);
            float limit = above ? -minY : maxY;
            if (lowestY > limit) {
                float shift = limit - lowestY;
                for (int i = 0; i < count; i++) rawY[i] += shift;
            }
            originX = clamp(cardCenterX, minX, maxX);
            if (above) for (int i = 0; i < count; i++) rawY[i] = -rawY[i];
            originY = clamp(above ? cardTop : cardBottom, safeTop, safeBottom);
        } else {
            boolean rightRail = placement == Placement.RIGHT_RAIL;
            float cardCenterY = (cardTop + cardBottom) * 0.5f;
            float orbitR = clamp(Math.max(buttonSize * 2.85f, (cardBottom - cardTop) * 0.85f),
                    buttonSize * 2.85f, buttonSize * 3.6f);
            float midX = rightRail ? (cardLeft - cardGap - radius) : (cardRight + cardGap + radius);
            float pivotX = rightRail ? (midX + orbitR) : (midX - orbitR);
            float desiredSpacing = Math.max(buttonSize * 1.32f,
                    buttonSize + Math.max(0f, labelHeight) + buttonSize * 0.14f);
            float stepRad = count == 1 ? 0f : clamp(desiredSpacing / orbitR, 0.36f, 0.60f);
            float halfSpan = (count - 1) * 0.5f * stepRad;
            float halfHeight = (float) Math.sin(halfSpan) * orbitR;
            float pivotY = clamp(cardCenterY, minY + halfHeight, maxY - halfHeight);
            if (minY + halfHeight > maxY - halfHeight) {
                pivotY = (minY + maxY) * 0.5f;
            }
            for (int i = 0; i < count; i++) {
                float angle = (i - (count - 1) * 0.5f) * stepRad;
                float cos = (float) Math.cos(angle);
                float sin = (float) Math.sin(angle);
                rawX[i] = rightRail ? (pivotX - orbitR * cos) : (pivotX + orbitR * cos);
                rawY[i] = pivotY + orbitR * sin;
            }
            // Keep the arc clear of the side card edge while respecting opposite screen edge.
            if (rightRail) {
                float maxCardSafeX = cardLeft - cardGap * 0.45f - radius;
                float rightmost = Float.NEGATIVE_INFINITY;
                for (int i = 0; i < count; i++) rightmost = Math.max(rightmost, rawX[i]);
                if (rightmost > maxCardSafeX) {
                    float shift = maxCardSafeX - rightmost;
                    for (int i = 0; i < count; i++) rawX[i] += shift;
                }
            } else {
                float minCardSafeX = cardRight + cardGap * 0.45f + radius;
                float leftmost = Float.POSITIVE_INFINITY;
                for (int i = 0; i < count; i++) leftmost = Math.min(leftmost, rawX[i]);
                if (leftmost < minCardSafeX) {
                    float shift = minCardSafeX - leftmost;
                    for (int i = 0; i < count; i++) rawX[i] += shift;
                }
            }
            originX = clamp(rightRail ? cardLeft : cardRight, safeLeft, safeRight);
            originY = clamp(cardCenterY, minY, maxY);
        }

        List<ButtonFrame> frames = new ArrayList<>(count);
        float minLeft = Float.POSITIVE_INFINITY;
        float minTop = Float.POSITIVE_INFINITY;
        float maxRight = Float.NEGATIVE_INFINITY;
        float maxBottom = Float.NEGATIVE_INFINITY;
        for (int i = 0; i < count; i++) {
            float cx = clamp(rawX[i], minX, maxX);
            float cy = clamp(rawY[i], minY, maxY);
            ButtonFrame frame = new ButtonFrame(cx, cy, radius);
            frames.add(frame);
            minLeft = Math.min(minLeft, frame.circleLeft);
            minTop = Math.min(minTop, frame.circleTop);
            maxRight = Math.max(maxRight, frame.circleRight);
            maxBottom = Math.max(maxBottom, frame.circleBottom);
        }

        int bLeft = Math.max(0, (int) Math.floor(minLeft));
        int bTop = Math.max(0, (int) Math.floor(minTop));
        int bRight = Math.min(sceneWidth, (int) Math.ceil(maxRight));
        int bBottom = Math.min(sceneHeight, (int) Math.ceil(maxBottom));
        if (bRight < bLeft) bRight = bLeft;
        if (bBottom < bTop) bBottom = bTop;

        return new Result(originX, originY, bLeft, bTop, bRight, bBottom, frames);
    }

    private static float clamp(float value, float low, float high) {
        if (high < low) return (low + high) * 0.5f;
        return Math.max(low, Math.min(high, value));
    }
}

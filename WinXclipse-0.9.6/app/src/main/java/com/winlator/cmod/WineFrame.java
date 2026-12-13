package com.winlator.cmod;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Insets in X11 drawable pixels, before desktop scaling. Top includes the
 * upper edge and caption, never the menu. No Android or GPU dependencies. */
final class WineFrame {
    static final WineFrame NONE = new WineFrame(0, 0, false);
    final int side, top;
    final boolean measured;

    private WineFrame(int side, int top, boolean measured) {
        this.measured = measured;
        this.side = side;
        this.top = top;
    }

    static WineFrame fallback(int edge) {
        return edge == 0 ? NONE : new WineFrame(edge, edge + 18, false);
    }

    private static final int SAMPLES = 40;
    // Active, inactive and dark captions configured by WineThemeManager.
    private static final int BLUE = 0x607d8b, GREY = 0x757575, DARK = 0x212121;

    private static int rgb(ByteBuffer data, int pitch, int x, int y) {
        return data.getInt((y * pitch + x) * 4) & 0xffffff;
    }

    private static int coverage(ByteBuffer data, int pitch, int width, int y, int color) {
        int hits = 0;
        for (int i = 0; i < SAMPLES; i++) {
            int x = 7 + (width - 14) * (2 * i + 1) / (2 * SAMPLES);
            if (rgb(data, pitch, x, y) == color) hits++;
        }
        return hits;
    }

    static WineFrame measure(ByteBuffer source, int pitch, int width, int height, int edge) {
        return measure(source, pitch, width, height, edge, false);
    }

    static WineFrame measure(ByteBuffer source, int pitch, int width, int height, int edge, boolean retained) {
        if (width < 120 || height < 75) return NONE;
        int rows = Math.min(65, height - 20);
        if (source == null || pitch < width || (long)pitch * rows * 4 > source.limit())
            return fallback(edge);
        ByteBuffer data = source.duplicate().order(ByteOrder.LITTLE_ENDIAN);
        // Find a nearly solid stripe above the icon and buttons. Text and glyphs
        // in the middle rows are allowed; the last stripe must end across the
        // window. Never search inside the application for another matching band.
        for (int y = 2; y <= 9; y++) {
            int fill = rgb(data, pitch, width / 2, y);
            if (fill != BLUE && fill != GREY && fill != DARK) continue;
            if (coverage(data, pitch, width, y, fill) < 28) continue;
            if (coverage(data, pitch, width, 0, fill) > 8) break;
            int last = y, strong = 1;
            for (int row = y + 1; row < rows; row++) {
                int hits = coverage(data, pitch, width, row, fill);
                if (hits >= 24) strong++;
                if (hits >= 6) last = row;
                if (row - last < 2) continue;
                if (last >= 14 && strong >= 3 && coverage(data, pitch, width, last, fill) >= 24) {
                    // In Wine's stock light frame the caption starts at (border,border).
                    // The last caption row is a separate 3D-face rule above the menu.
                    if (retained && fill != DARK && y >= 3
                            && rgb(data, pitch, y, y) == fill && rgb(data, pitch, y - 1, y) != fill
                            && rgb(data, pitch, width - 1 - y, y) == fill && rgb(data, pitch, width - y, y) != fill
                            && coverage(data, pitch, width, last + 1, 0xf5f5f5) >= 36)
                        return new WineFrame(y, last + 2, true);
                    int side = edge == 0 ? classicEdge(data, pitch, width, y, last, fill) : edge;
                    return side == 0 ? NONE : new WineFrame(side, last + 1, true);
                }
                break;
            }
            break;
        }
        // Preserve the legacy path for non-stock themes.
        if (edge == 0 && hasClassicFrame(data, pitch, width)) edge = 4;
        return fallback(edge);
    }

    // Require a symmetric frame and title-button strokes for unlisted apps.
    // A solid toolbar in a borderless game is not sufficient evidence.
    private static int classicEdge(ByteBuffer data, int pitch, int width, int first, int last, int fill) {
        int left = 0, right = 0;
        while (left <= 8 && rgb(data, pitch, left, first) != fill) left++;
        while (right <= 8 && rgb(data, pitch, width - 1 - right, first) != fill) right++;
        if (left < 1 || left > 8 || left != right) return 0;
        int middle = (first + last) / 2;
        for (int y = middle - 2; y <= middle + 2; y++) {
            int changes = 0, previous = fill;
            for (int x = width - left - 1; x > width - 56; x--) {
                int value = rgb(data, pitch, x, y);
                if (value != previous) changes++;
                previous = value;
            }
            if (changes >= 5) return left;
        }
        return 0;
    }

    private static boolean hasClassicFrame(ByteBuffer data, int pitch, int width) {
        int x = width - 54;
        int fill = rgb(data, pitch, x, 10);
        if (fill == 0 || fill == 0xffffff || fill == 0xf0f0f0
                || rgb(data, pitch, x, 17) != fill || rgb(data, pitch, x, 2) == fill
                || rgb(data, pitch, x, 24) == fill) return false;
        int edges = 0, last = fill;
        for (int i = 6; i <= 48; i++) {
            int pixel = rgb(data, pitch, width - i, 10);
            if (pixel != last) { last = pixel; edges++; }
        }
        return edges >= 5;
    }
}

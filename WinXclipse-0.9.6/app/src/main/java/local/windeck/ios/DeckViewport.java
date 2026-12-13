// SPDX-License-Identifier: MIT-0
// Java adaptation of Box and fit in EdgeMap.kt, Scion Project contributors.
// Original commit bb6711f8ff10dd1cc84d5e23ca1ce509fe320413 by dylanneve1 and claudiusthebot.
// Copyright (c) 2025-2026 Scion Project contributors
// https://github.com/Scion-Project/scion/blob/90ba49f5c3746a81b2f846019e4dadad7d850b34/app/src/main/java/io/github/dylanneve1/iosonpixel/EdgeMap.kt
// Per-bundle dimensions, integer fitting, optional top anchoring, and rejection of letterbox contacts.
package local.windeck.ios;

/** Shared, half-open rectangle for drawing and hit testing, in local View pixels. */
final class DeckViewport {
    static final int WIDTH = 320, HEIGHT = 180;
    static final DeckViewport EMPTY = new DeckViewport(0, 0, 0, 0, WIDTH, HEIGHT);
    final int left, top, right, bottom;

    private final int guestWidth,guestHeight;
    private DeckViewport(int left, int top, int right, int bottom,int gw,int gh) {
        this.guestWidth=gw;this.guestHeight=gh;
        this.left = left;
        this.top = top;
        this.right = right;
        this.bottom = bottom;
    }

    static DeckViewport fit(int viewWidth, int viewHeight) {
        return fit(viewWidth,viewHeight,WIDTH,HEIGHT);
    }
    static DeckViewport fit(int viewWidth,int viewHeight,int gw,int gh) {
        return fit(viewWidth,viewHeight,gw,gh,false);
    }
    static DeckViewport fit(int viewWidth,int viewHeight,int gw,int gh,boolean alignTop) {
        if(viewWidth<=0 || viewHeight<=0 || gw<=0 || gh<=0)return EMPTY;
        int width=(int)Math.min(viewWidth,(long)viewHeight*gw/gh);
        int height=(int)Math.min(viewHeight,(long)viewWidth*gh/gw);
        if (width == 0 || height == 0) return EMPTY;
        int left = (viewWidth - width) / 2;
        int top = alignTop ? 0 : (viewHeight - height) / 2;
        return new DeckViewport(left, top, left + width, top + height,gw,gh);
    }

    boolean contains(double x, double y) {
        return x >= left && x < right && y >= top && y < bottom;
    }

    double guestX(double x) {
        return Math.min(Math.nextDown((double) guestWidth), (x - left) * guestWidth / (right - left));
    }

    double guestY(double y) {
        return Math.min(Math.nextDown((double) guestHeight), (y - top) * guestHeight / (bottom - top));
    }
}

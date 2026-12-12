// SPDX-License-Identifier: MIT
// Java adaptation of CGRectContainsPoint and CGRectStandardize.
// https://github.com/darlinghq/darling-cocotron/blob/b2bb61be972a507e0f5f53867dcf6caa8d0fd561/CoreGraphics/CGGeometry.m#L259-L266
// https://github.com/darlinghq/darling-cocotron/blob/b2bb61be972a507e0f5f53867dcf6caa8d0fd561/CoreGraphics/CGGeometry.m#L393-L401
/* Copyright (c) 2006-2007 Christopher J. W. Lloyd

Permission is hereby granted, free of charge, to any person obtaining a copy of
this software and associated documentation files (the "Software"), to deal in
the Software without restriction, including without limitation the rights to
use, copy, modify, merge, publish, distribute, sublicense, and/or sell copies of
the Software, and to permit persons to whom the Software is furnished to do so,
subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY, FITNESS
FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR
COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY, WHETHER
IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM, OUT OF OR IN
CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE. */
package local.windeck.ios;

final class CGRect {
    private CGRect() {}

    static boolean containsPoint(double x, double y, double w, double h,
                                 double px, double py) {
        if (w == 0.0 || h == 0.0) return false; // Includes CGRectNull.
        if (w < 0.0) x += w;
        if (h < 0.0) y += h;
        return px >= x && px < x + Math.abs(w)
            && py >= y && py < y + Math.abs(h);
    }
}

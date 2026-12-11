package org.telegram.ui;

/**
 * Photo filters for "Rasm -> PDF". Pure Java: works on ARGB int arrays, so it can be tested without Android.
 * Modes: 0 original, 1 document (clean black text on white), 2 image (a little sharper and richer colour),
 * 3 super (document clean-up but colours are kept).
 */
public final class ImgFilters {

    public static final int ORIGINAL = 0, DOCUMENT = 1, IMAGE = 2, SUPER = 3;

    private ImgFilters() {
    }

    /** Returns a new array; the input is not changed. */
    public static int[] apply(int[] src, int w, int h, int mode) {
        if (mode == ORIGINAL || src == null || w <= 0 || h <= 0) {
            return src;
        }
        int[] out = new int[src.length];
        if (mode == IMAGE) {
            for (int i = 0; i < src.length; i++) {
                int p = src[i];
                int r = (p >> 16) & 255, g = (p >> 8) & 255, b = p & 255;
                float l = 0.299f * r + 0.587f * g + 0.114f * b;
                // saturation +18 %, contrast +12 %
                r = clamp(l + (r - l) * 1.18f);
                g = clamp(l + (g - l) * 1.18f);
                b = clamp(l + (b - l) * 1.18f);
                r = clamp((r - 128) * 1.12f + 128 + 4);
                g = clamp((g - 128) * 1.12f + 128 + 4);
                b = clamp((b - 128) * 1.12f + 128 + 4);
                out[i] = (p & 0xFF000000) | (r << 16) | (g << 8) | b;
            }
            return out;
        }
        // local brightness of the paper: mean of a big window (integral image)
        int n = w * h;
        float[] lum = new float[n];
        for (int i = 0; i < n; i++) {
            int p = src[i];
            lum[i] = 0.299f * ((p >> 16) & 255) + 0.587f * ((p >> 8) & 255) + 0.114f * (p & 255);
        }
        float[] bg = localMax(lum, w, h);
        for (int i = 0; i < n; i++) {
            int p = src[i];
            float b = Math.max(bg[i], 40f);
            float v = lum[i] / b; // ~1 on paper, lower on ink
            if (mode == DOCUMENT) {
                float t = smooth((v - 0.62f) / (0.92f - 0.62f));
                int g = clamp(t * 255f);
                out[i] = (p & 0xFF000000) | (g << 16) | (g << 8) | g;
            } else {
                float k = 247f / b; // lift the paper to white, keep colours
                int r = (p >> 16) & 255, g = (p >> 8) & 255, bl = p & 255;
                float t = smooth((v - 0.55f) / (0.95f - 0.55f)); // 0 ink .. 1 paper
                // blend: darken ink a bit, paper stays white
                float rr = r * k, gg = g * k, bb = bl * k;
                float ink = 1f - t;
                // paper becomes white, ink keeps its own colour but darker
                rr = 255f * t + ink * rr * 0.72f;
                gg = 255f * t + ink * gg * 0.72f;
                bb = 255f * t + ink * bb * 0.72f;
                out[i] = (p & 0xFF000000) | (clamp(rr) << 16) | (clamp(gg) << 8) | clamp(bb);
            }
        }
        return out;
    }

    private static int clamp(float v) {
        return v < 0 ? 0 : v > 255 ? 255 : (int) (v + 0.5f);
    }

    private static float smooth(float t) {
        if (t <= 0) return 0;
        if (t >= 1) return 1;
        return t * t * (3 - 2 * t);
    }

    /**
     * Estimates the paper brightness around each pixel: a smoothed maximum-like value. A mean over a large window
     * is lifted a little, because ink pulls the plain mean down.
     */
    private static float[] localMax(float[] lum, int w, int h) {
        // work on a small copy for speed: block size so that the small picture is about 200 px wide
        int f = Math.max(1, Math.max(w, h) / 200);
        int sw = (w + f - 1) / f, sh = (h + f - 1) / f;
        float[] small = new float[sw * sh];
        for (int y = 0; y < sh; y++) {
            for (int x = 0; x < sw; x++) {
                // brightest 25 % of the block ~ the paper (ink is darker): use the max of the block
                float mx = 0;
                for (int yy = y * f; yy < Math.min(h, (y + 1) * f); yy++) {
                    for (int xx = x * f; xx < Math.min(w, (x + 1) * f); xx++) {
                        float v = lum[yy * w + xx];
                        if (v > mx) mx = v;
                    }
                }
                small[y * sw + x] = mx;
            }
        }
        // max filter (dilate) then blur, so that text blocks take the brightness of the paper around them
        int rad = Math.max(2, Math.max(sw, sh) / 25);
        float[] dil = boxMax(small, sw, sh, rad);
        float[] blur = boxBlur(boxBlur(dil, sw, sh, rad), sw, sh, rad);
        // enlarge back with bilinear interpolation
        float[] big = new float[w * h];
        for (int y = 0; y < h; y++) {
            float fy = (y + 0.5f) / f - 0.5f;
            int y0 = (int) Math.floor(fy);
            float ty = fy - y0;
            int ya = Math.max(0, Math.min(sh - 1, y0)), yb = Math.max(0, Math.min(sh - 1, y0 + 1));
            for (int x = 0; x < w; x++) {
                float fx = (x + 0.5f) / f - 0.5f;
                int x0 = (int) Math.floor(fx);
                float tx = fx - x0;
                int xa = Math.max(0, Math.min(sw - 1, x0)), xb = Math.max(0, Math.min(sw - 1, x0 + 1));
                float top = blur[ya * sw + xa] * (1 - tx) + blur[ya * sw + xb] * tx;
                float bot = blur[yb * sw + xa] * (1 - tx) + blur[yb * sw + xb] * tx;
                big[y * w + x] = top * (1 - ty) + bot * ty;
            }
        }
        return big;
    }

    private static float[] boxMax(float[] a, int w, int h, int r) {
        float[] tmp = new float[a.length];
        float[] out = new float[a.length];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                float m = 0;
                for (int k = Math.max(0, x - r); k <= Math.min(w - 1, x + r); k++) {
                    m = Math.max(m, a[y * w + k]);
                }
                tmp[y * w + x] = m;
            }
        }
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                float m = 0;
                for (int k = Math.max(0, y - r); k <= Math.min(h - 1, y + r); k++) {
                    m = Math.max(m, tmp[k * w + x]);
                }
                out[y * w + x] = m;
            }
        }
        return out;
    }

    private static float[] boxBlur(float[] a, int w, int h, int r) {
        float[] tmp = new float[a.length];
        float[] out = new float[a.length];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                float s = 0;
                int c = 0;
                for (int k = Math.max(0, x - r); k <= Math.min(w - 1, x + r); k++) {
                    s += a[y * w + k];
                    c++;
                }
                tmp[y * w + x] = s / c;
            }
        }
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                float s = 0;
                int c = 0;
                for (int k = Math.max(0, y - r); k <= Math.min(h - 1, y + r); k++) {
                    s += tmp[k * w + x];
                    c++;
                }
                out[y * w + x] = s / c;
            }
        }
        return out;
    }
}

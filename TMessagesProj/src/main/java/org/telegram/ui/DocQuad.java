package org.telegram.ui;

/**
 * Finds the four corners of a document (a sheet on a table) in a picture. Pure Java.
 * Returns {x0,y0,...,x3,y3} as fractions 0..1 in the order top-left, top-right, bottom-right, bottom-left,
 * or null when nothing sensible was found.
 */
public final class DocQuad {

    private DocQuad() {
    }

    /** the picture should already be small (about 300 px on the long side) */
    public static synchronized float[] find(int[] argb, int w, int h) {
        if (argb == null || w < 20 || h < 20) {
            return null;
        }
        float[] g = new float[w * h];
        for (int i = 0; i < g.length; i++) {
            int p = argb[i];
            g[i] = 0.299f * ((p >> 16) & 255) + 0.587f * ((p >> 8) & 255) + 0.114f * (p & 255);
        }
        g = blur(g, w, h, 2);
        // Otsu threshold
        int[] hist = new int[256];
        for (float v : g) {
            hist[Math.max(0, Math.min(255, (int) v))]++;
        }
        int total = g.length;
        double sum = 0;
        for (int i = 0; i < 256; i++) {
            sum += i * (double) hist[i];
        }
        double sumB = 0, best = -1;
        int wB = 0, thr = 128;
        for (int t = 0; t < 256; t++) {
            wB += hist[t];
            if (wB == 0) {
                continue;
            }
            int wF = total - wB;
            if (wF == 0) {
                break;
            }
            sumB += t * (double) hist[t];
            double mB = sumB / wB, mF = (sum - sumB) / wF;
            double v = (double) wB * wF * (mB - mF) * (mB - mF);
            if (v > best) {
                best = v;
                thr = t;
            }
        }
        // the paper is usually the brighter part; try that first, then the darker one
        for (int pass = 0; pass < 2; pass++) {
            boolean[] m = new boolean[w * h];
            for (int i = 0; i < m.length; i++) {
                m[i] = pass == 0 ? g[i] > thr : g[i] <= thr;
            }
            m = open(m, w, h, 2);
            int[] comp = largest(m, w, h);
            if (comp == null) {
                continue;
            }
            float area = comp[0] / (float) (w * h);
            if (area < 0.12f || area > 0.96f) {
                continue;
            }
            float[] q = corners(m, comp, w, h);
            if (q != null && sane(q)) {
                return q;
            }
        }
        return null;
    }

    /** the 4 points of the biggest blob that are farthest along the diagonals */
    private static float[] corners(boolean[] m, int[] comp, int w, int h) {
        int label = comp[1];
        // mark the component again (largest() stored it in lab)
        int[] lab = LAST;
        double[] bestV = {1e18, -1e18, -1e18, 1e18}; // tl min(x+y), tr max(x-y), br max(x+y), bl min(x-y)
        int[][] pt = new int[4][2];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                if (lab[y * w + x] != label) {
                    continue;
                }
                int a = x + y, b = x - y;
                if (a < bestV[0]) {
                    bestV[0] = a;
                    pt[0][0] = x;
                    pt[0][1] = y;
                }
                if (b > bestV[1]) {
                    bestV[1] = b;
                    pt[1][0] = x;
                    pt[1][1] = y;
                }
                if (a > bestV[2]) {
                    bestV[2] = a;
                    pt[2][0] = x;
                    pt[2][1] = y;
                }
                if (b < bestV[3]) {
                    bestV[3] = b;
                    pt[3][0] = x;
                    pt[3][1] = y;
                }
            }
        }
        float[] q = new float[8];
        for (int i = 0; i < 4; i++) {
            q[i * 2] = (pt[i][0] + 0.5f) / w;
            q[i * 2 + 1] = (pt[i][1] + 0.5f) / h;
        }
        return q;
    }

    private static int[] LAST;

    /** {size, label} of the biggest connected blob; the labels are kept in LAST */
    private static int[] largest(boolean[] m, int w, int h) {
        int[] lab = new int[w * h];
        int[] queue = new int[w * h];
        int next = 0, bestLabel = 0, bestSize = 0;
        for (int s = 0; s < m.length; s++) {
            if (!m[s] || lab[s] != 0) {
                continue;
            }
            next++;
            int head = 0, tail = 0, size = 0;
            queue[tail++] = s;
            lab[s] = next;
            while (head < tail) {
                int c = queue[head++];
                size++;
                int x = c % w, y = c / w;
                if (x > 0 && m[c - 1] && lab[c - 1] == 0) { lab[c - 1] = next; queue[tail++] = c - 1; }
                if (x < w - 1 && m[c + 1] && lab[c + 1] == 0) { lab[c + 1] = next; queue[tail++] = c + 1; }
                if (y > 0 && m[c - w] && lab[c - w] == 0) { lab[c - w] = next; queue[tail++] = c - w; }
                if (y < h - 1 && m[c + w] && lab[c + w] == 0) { lab[c + w] = next; queue[tail++] = c + w; }
            }
            if (size > bestSize) {
                bestSize = size;
                bestLabel = next;
            }
        }
        LAST = lab;
        return bestSize == 0 ? null : new int[]{bestSize, bestLabel};
    }

    /** convex, and each side at least 8% of the picture */
    public static boolean sane(float[] q) {
        float sign = 0;
        for (int i = 0; i < 4; i++) {
            int j = (i + 1) % 4, k = (i + 2) % 4;
            float cx = (q[j * 2] - q[i * 2]) * (q[k * 2 + 1] - q[j * 2 + 1]) - (q[j * 2 + 1] - q[i * 2 + 1]) * (q[k * 2] - q[j * 2]);
            if (Math.abs(cx) < 1e-5f) {
                return false;
            }
            if (sign == 0) {
                sign = Math.signum(cx);
            } else if (Math.signum(cx) != sign) {
                return false;
            }
            float len = (float) Math.hypot(q[j * 2] - q[i * 2], q[j * 2 + 1] - q[i * 2 + 1]);
            if (len < 0.08f) {
                return false;
            }
        }
        return true;
    }

    private static boolean[] open(boolean[] m, int w, int h, int r) {
        boolean[] e = new boolean[m.length];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                boolean all = true;
                for (int dy = -r; dy <= r && all; dy++) {
                    for (int dx = -r; dx <= r; dx++) {
                        int xx = x + dx, yy = y + dy;
                        if (xx < 0 || yy < 0 || xx >= w || yy >= h || !m[yy * w + xx]) {
                            all = false;
                            break;
                        }
                    }
                }
                e[y * w + x] = all;
            }
        }
        boolean[] d = new boolean[m.length];
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                if (!e[y * w + x]) {
                    continue;
                }
                for (int dy = -r; dy <= r; dy++) {
                    for (int dx = -r; dx <= r; dx++) {
                        int xx = x + dx, yy = y + dy;
                        if (xx >= 0 && yy >= 0 && xx < w && yy < h) {
                            d[yy * w + xx] = true;
                        }
                    }
                }
            }
        }
        return d;
    }

    private static float[] blur(float[] a, int w, int h, int r) {
        float[] tmp = new float[a.length], out = new float[a.length];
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

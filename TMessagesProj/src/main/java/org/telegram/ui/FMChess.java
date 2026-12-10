package org.telegram.ui;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Chess, offline. Board: square = row * 8 + col, row 0 is the 8th rank (top of the screen), col 0 is the a-file.
 * Pieces: 1 pawn, 2 knight, 3 bishop, 4 rook, 5 queen, 6 king; white is positive, black is negative.
 * A move is an int: from | to << 6 | promotion << 12 (promotion = piece type, 0 if none).
 */
public class FMChess {

    public static final int WHITE = 1, BLACK = -1;

    public int[] b = new int[64];
    public int turn = WHITE;
    public int castle = 15;   // 1 white short, 2 white long, 4 black short, 8 black long
    public int ep = -1;       // square that can be taken en passant
    public int half = 0;      // plies since a capture or a pawn move
    public int repKey = 0;

    private static final int[] KN_R = {-2, -2, -1, -1, 1, 1, 2, 2}, KN_C = {-1, 1, -2, 2, -2, 2, -1, 1};
    private static final int[] DIR_R = {-1, -1, -1, 0, 0, 1, 1, 1}, DIR_C = {-1, 0, 1, -1, 1, -1, 0, 1};

    public FMChess() {
        int[] back = {4, 2, 3, 5, 6, 3, 2, 4};
        for (int c = 0; c < 8; c++) {
            b[c] = -back[c];
            b[8 + c] = -1;
            b[48 + c] = 1;
            b[56 + c] = back[c];
        }
    }

    public FMChess copy() {
        FMChess g = new FMChess();
        g.b = b.clone();
        g.turn = turn;
        g.castle = castle;
        g.ep = ep;
        g.half = half;
        return g;
    }

    public static int from(int m) {
        return m & 63;
    }

    public static int to(int m) {
        return (m >> 6) & 63;
    }

    public static int promo(int m) {
        return (m >> 12) & 7;
    }

    // ------------------------------------------------------------- attacks

    public boolean attacked(int sq, int by) {
        int r = sq / 8, c = sq % 8;
        // pawns
        int pr = r - by; // a pawn of colour `by` that attacks sq stands one row "behind" it
        pr = r + (by == WHITE ? 1 : -1);
        for (int dc = -1; dc <= 1; dc += 2) {
            int cc = c + dc;
            if (pr >= 0 && pr < 8 && cc >= 0 && cc < 8 && b[pr * 8 + cc] == by) {
                return true;
            }
        }
        for (int i = 0; i < 8; i++) {
            int rr = r + KN_R[i], cc = c + KN_C[i];
            if (rr >= 0 && rr < 8 && cc >= 0 && cc < 8 && b[rr * 8 + cc] == 2 * by) {
                return true;
            }
        }
        for (int i = 0; i < 8; i++) {
            int rr = r + DIR_R[i], cc = c + DIR_C[i];
            if (rr >= 0 && rr < 8 && cc >= 0 && cc < 8 && b[rr * 8 + cc] == 6 * by) {
                return true;
            }
            boolean diag = DIR_R[i] != 0 && DIR_C[i] != 0;
            while (rr >= 0 && rr < 8 && cc >= 0 && cc < 8) {
                int p = b[rr * 8 + cc];
                if (p != 0) {
                    if (p * by > 0) {
                        int t = Math.abs(p);
                        if (t == 5 || (diag ? t == 3 : t == 4)) {
                            return true;
                        }
                    }
                    break;
                }
                rr += DIR_R[i];
                cc += DIR_C[i];
            }
        }
        return false;
    }

    public int kingSquare(int side) {
        for (int s = 0; s < 64; s++) {
            if (b[s] == 6 * side) {
                return s;
            }
        }
        return -1;
    }

    public boolean inCheck(int side) {
        int k = kingSquare(side);
        return k >= 0 && attacked(k, -side);
    }

    // ------------------------------------------------------------- generation

    private void add(List<Integer> out, int from, int to, int promo) {
        out.add(from | (to << 6) | (promo << 12));
    }

    private void pseudo(List<Integer> out, boolean capturesOnly) {
        int side = turn;
        for (int s = 0; s < 64; s++) {
            int p = b[s];
            if (p * side <= 0) {
                continue;
            }
            int t = Math.abs(p), r = s / 8, c = s % 8;
            if (t == 1) {
                int dr = -side, nr = r + dr;
                int last = side == WHITE ? 0 : 7;
                if (nr < 0 || nr > 7) {
                    continue;
                }
                if (b[nr * 8 + c] == 0 && (!capturesOnly || nr == last)) {
                    if (nr == last) {
                        for (int pr = 5; pr >= 2; pr--) {
                            add(out, s, nr * 8 + c, pr);
                        }
                    } else {
                        add(out, s, nr * 8 + c, 0);
                        int start = side == WHITE ? 6 : 1;
                        if (r == start && b[(nr + dr) * 8 + c] == 0) {
                            add(out, s, (nr + dr) * 8 + c, 0);
                        }
                    }
                }
                for (int dc = -1; dc <= 1; dc += 2) {
                    int cc = c + dc;
                    if (cc < 0 || cc > 7) {
                        continue;
                    }
                    int ts = nr * 8 + cc;
                    if (b[ts] * side < 0 || ts == ep) {
                        if (nr == last) {
                            for (int pr = 5; pr >= 2; pr--) {
                                add(out, s, ts, pr);
                            }
                        } else {
                            add(out, s, ts, 0);
                        }
                    }
                }
            } else if (t == 2) {
                for (int i = 0; i < 8; i++) {
                    int rr = r + KN_R[i], cc = c + KN_C[i];
                    if (rr >= 0 && rr < 8 && cc >= 0 && cc < 8) {
                        int q = b[rr * 8 + cc];
                        if (q * side <= 0 && (!capturesOnly || q != 0)) {
                            add(out, s, rr * 8 + cc, 0);
                        }
                    }
                }
            } else if (t == 6) {
                for (int i = 0; i < 8; i++) {
                    int rr = r + DIR_R[i], cc = c + DIR_C[i];
                    if (rr >= 0 && rr < 8 && cc >= 0 && cc < 8) {
                        int q = b[rr * 8 + cc];
                        if (q * side <= 0 && (!capturesOnly || q != 0)) {
                            add(out, s, rr * 8 + cc, 0);
                        }
                    }
                }
                if (!capturesOnly) {
                    int row = side == WHITE ? 7 : 0;
                    if (s == row * 8 + 4 && !attacked(s, -side)) {
                        int ks = side == WHITE ? 1 : 4, qs = side == WHITE ? 2 : 8;
                        if ((castle & ks) != 0 && b[row * 8 + 5] == 0 && b[row * 8 + 6] == 0 && b[row * 8 + 7] == 4 * side
                                && !attacked(row * 8 + 5, -side) && !attacked(row * 8 + 6, -side)) {
                            add(out, s, row * 8 + 6, 0);
                        }
                        if ((castle & qs) != 0 && b[row * 8 + 3] == 0 && b[row * 8 + 2] == 0 && b[row * 8 + 1] == 0 && b[row * 8] == 4 * side
                                && !attacked(row * 8 + 3, -side) && !attacked(row * 8 + 2, -side)) {
                            add(out, s, row * 8 + 2, 0);
                        }
                    }
                }
            } else {
                for (int i = 0; i < 8; i++) {
                    boolean diag = DIR_R[i] != 0 && DIR_C[i] != 0;
                    if (t == 3 && !diag || t == 4 && diag) {
                        continue;
                    }
                    int rr = r + DIR_R[i], cc = c + DIR_C[i];
                    while (rr >= 0 && rr < 8 && cc >= 0 && cc < 8) {
                        int q = b[rr * 8 + cc];
                        if (q * side > 0) {
                            break;
                        }
                        if (q != 0 || !capturesOnly) {
                            add(out, s, rr * 8 + cc, 0);
                        }
                        if (q != 0) {
                            break;
                        }
                        rr += DIR_R[i];
                        cc += DIR_C[i];
                    }
                }
            }
        }
    }

    /** a new position after the move (the move must be pseudo-legal) */
    public FMChess make(int m) {
        FMChess g = copy();
        int f = from(m), t = to(m), pr = promo(m);
        int p = g.b[f], ap = Math.abs(p);
        boolean capture = g.b[t] != 0;
        g.b[f] = 0;
        if (ap == 1 && t == ep) {
            g.b[(f / 8) * 8 + t % 8] = 0;
            capture = true;
        }
        g.b[t] = pr != 0 ? pr * turn : p;
        g.ep = -1;
        if (ap == 1 && Math.abs(t - f) == 16) {
            g.ep = (f + t) / 2;
        }
        if (ap == 6 && Math.abs(t % 8 - f % 8) == 2) {
            int row = f / 8;
            if (t % 8 == 6) {
                g.b[row * 8 + 7] = 0;
                g.b[row * 8 + 5] = 4 * turn;
            } else {
                g.b[row * 8] = 0;
                g.b[row * 8 + 3] = 4 * turn;
            }
        }
        if (ap == 6) {
            g.castle &= turn == WHITE ? ~3 : ~12;
        }
        if (f == 63 || t == 63) g.castle &= ~1;
        if (f == 56 || t == 56) g.castle &= ~2;
        if (f == 7 || t == 7) g.castle &= ~4;
        if (f == 0 || t == 0) g.castle &= ~8;
        g.half = (capture || ap == 1) ? 0 : half + 1;
        g.turn = -turn;
        return g;
    }

    public List<Integer> legalMoves() {
        List<Integer> ps = new ArrayList<>(48);
        pseudo(ps, false);
        List<Integer> res = new ArrayList<>(ps.size());
        for (int m : ps) {
            FMChess g = make(m);
            if (!g.inCheck(turn)) {
                res.add(m);
            }
        }
        return res;
    }

    // ------------------------------------------------------------- result

    /** 0 going on, 1 white won, -1 black won, 2 draw */
    public int result() {
        if (legalMoves().isEmpty()) {
            return inCheck(turn) ? -turn : 2;
        }
        if (half >= 100) {
            return 2;
        }
        int minor = 0;
        for (int p : b) {
            int t = Math.abs(p);
            if (t == 1 || t == 4 || t == 5) {
                return 0;
            }
            if (t == 2 || t == 3) {
                minor++;
            }
        }
        return minor <= 1 ? 2 : 0;
    }

    // ------------------------------------------------------------- AI

    private static final int[] VAL = {0, 100, 320, 330, 500, 900, 0};

    private int eval() {
        int v = 0;
        int whiteMat = 0, blackMat = 0;
        for (int s = 0; s < 64; s++) {
            int p = b[s];
            if (p == 0) {
                continue;
            }
            int side = p > 0 ? 1 : -1, t = Math.abs(p), r = s / 8, c = s % 8;
            int val = VAL[t];
            if (t != 6 && t != 1) {
                if (side == WHITE) whiteMat += val; else blackMat += val;
            }
            int cen = 7 - (int) (Math.abs(r - 3.5) + Math.abs(c - 3.5)) * 2 / 2; // 1..6 approx
            int adv = side == WHITE ? 7 - r : r;
            if (t == 1) {
                val += adv * 6 + (c >= 2 && c <= 5 ? adv * 2 : 0);
                if (adv == 6) val += 40;
            } else if (t == 2 || t == 3) {
                val += cen * 4;
                if (adv == 0) val -= 8; // develop
            } else if (t == 5) {
                val += cen;
            } else if (t == 4) {
                if (adv == 6) val += 15;
            }
            v += side * val;
        }
        // king: hide in the middlegame, go to the centre in the endgame
        int endgame = (whiteMat + blackMat) < 2400 ? 1 : 0;
        for (int side = -1; side <= 1; side += 2) {
            int k = kingSquare(side);
            if (k < 0) continue;
            int r = k / 8, c = k % 8;
            int adv = side == WHITE ? 7 - r : r;
            int cen = 7 - (int) (Math.abs(r - 3.5) + Math.abs(c - 3.5)) * 2 / 2;
            if (endgame == 1) {
                v += side * cen * 6;
            } else {
                v += side * (-adv * 12 + ((c <= 1 || c >= 6) && adv == 0 ? 25 : 0));
            }
        }
        return v * turn;
    }

    private static long deadline;
    private static boolean timeUp;
    private static int nodes;

    private int order(int m) {
        int cap = Math.abs(b[to(m)]);
        int sc = 0;
        if (cap != 0) {
            sc = 10 * VAL[cap] - VAL[Math.abs(b[from(m)]) == 6 ? 1 : Math.abs(b[from(m)])] / 10 + 1000;
        }
        if (promo(m) != 0) sc += 800;
        return sc;
    }

    private void sort(List<Integer> ms) {
        final int[] key = new int[ms.size()];
        Integer[] arr = ms.toArray(new Integer[0]);
        java.util.Arrays.sort(arr, (x, y) -> order(y) - order(x));
        ms.clear();
        for (Integer i : arr) ms.add(i);
    }

    private int quiesce(int alpha, int beta, int depth) {
        if ((++nodes & 255) == 0 && System.currentTimeMillis() > deadline) {
            timeUp = true;
        }
        if (timeUp) return 0;
        int stand = eval();
        if (stand >= beta) return stand;
        if (stand > alpha) alpha = stand;
        if (depth <= -4) return stand;
        List<Integer> ps = new ArrayList<>();
        pseudo(ps, true);
        sort(ps);
        for (int m : ps) {
            if (Math.abs(b[to(m)]) == 6) return 50000;
            FMChess g = make(m);
            if (g.inCheck(turn)) continue;
            int sc = -g.quiesce(-beta, -alpha, depth - 1);
            if (sc >= beta) return sc;
            if (sc > alpha) alpha = sc;
        }
        return alpha;
    }

    private int search(int depth, int alpha, int beta, int ply) {
        if ((++nodes & 255) == 0 && System.currentTimeMillis() > deadline) {
            timeUp = true;
        }
        if (timeUp) return 0;
        if (half >= 100) return 0;
        boolean check = inCheck(turn);
        if (check) depth++;
        if (depth <= 0) {
            return quiesce(alpha, beta, 0);
        }
        List<Integer> ms = legalMoves();
        if (ms.isEmpty()) {
            return check ? -100000 + ply : 0;
        }
        sort(ms);
        int best = -1000000;
        for (int m : ms) {
            int sc = -make(m).search(depth - 1, -beta, -alpha, ply + 1);
            if (timeUp) return 0;
            if (sc > best) best = sc;
            if (best > alpha) alpha = best;
            if (alpha >= beta) break;
        }
        return best;
    }

    private static final int[] MAX_DEPTH = {0, 1, 2, 3, 4, 6};
    private static final long[] BUDGET = {0, 0, 400, 900, 1800, 3500};

    /** level 1..5. Returns the move, or -1 if there is no legal move. */
    public int best(int level, Random rnd) {
        List<Integer> ms = legalMoves();
        if (ms.isEmpty()) return -1;
        if (ms.size() == 1) return ms.get(0);
        level = Math.max(1, Math.min(5, level));
        if (level == 1) {
            // one in two moves is simply random, otherwise grab the best capture or play at random
            if (rnd.nextInt(100) < 55) return ms.get(rnd.nextInt(ms.size()));
        }
        sort(ms);
        int bestMove = ms.get(0);
        deadline = System.currentTimeMillis() + (BUDGET[level] == 0 ? 100000 : BUDGET[level]);
        int maxD = MAX_DEPTH[level];
        for (int d = 1; d <= maxD; d++) {
            timeUp = false;
            nodes = 0;
            int alpha = -1000000, beta = 1000000;
            int curBest = -1, curScore = -1000000;
            List<Integer> scoredMoves = new ArrayList<>();
            int[] scores = new int[ms.size()];
            for (int i = 0; i < ms.size(); i++) {
                int m = ms.get(i);
                int sc = -make(m).search(d - 1, -beta, -alpha, 1);
                if (timeUp) break;
                if (level <= 2) sc += rnd.nextInt(level == 1 ? 120 : 45);
                if (sc > curScore) {
                    curScore = sc;
                    curBest = m;
                }
                if (curScore > alpha) alpha = curScore;
            }
            if (timeUp) break;
            if (curBest >= 0) {
                bestMove = curBest;
                // search the best move first next time
                ms.remove((Integer) curBest);
                ms.add(0, curBest);
            }
            if (curScore > 90000) break;
        }
        return bestMove;
    }

    // ------------------------------------------------------------- helpers for tests / UI

    public static String name(int m) {
        return "" + (char) ('a' + from(m) % 8) + (8 - from(m) / 8) + (char) ('a' + to(m) % 8) + (8 - to(m) / 8) + (promo(m) != 0 ? "nbrq".charAt(promo(m) - 2) : "");
    }

    public static FMChess fromFen(String fen) {
        FMChess g = new FMChess();
        g.b = new int[64];
        String[] p = fen.split(" ");
        int r = 0, c = 0;
        for (char ch : p[0].toCharArray()) {
            if (ch == '/') { r++; c = 0; }
            else if (Character.isDigit(ch)) c += ch - '0';
            else {
                int t = "pnbrqk".indexOf(Character.toLowerCase(ch)) + 1;
                g.b[r * 8 + c++] = Character.isUpperCase(ch) ? t : -t;
            }
        }
        g.turn = p[1].equals("w") ? WHITE : BLACK;
        g.castle = 0;
        if (p[2].contains("K")) g.castle |= 1;
        if (p[2].contains("Q")) g.castle |= 2;
        if (p[2].contains("k")) g.castle |= 4;
        if (p[2].contains("q")) g.castle |= 8;
        g.ep = p[3].equals("-") ? -1 : (8 - (p[3].charAt(1) - '0')) * 8 + (p[3].charAt(0) - 'a');
        return g;
    }
}

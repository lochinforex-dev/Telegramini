package org.telegram.ui;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Shashka (Russian draughts), offline. Board is 8x8, square = row * 8 + col, dark squares have (row + col) odd.
 * Pieces: 1 white man, 2 white king, -1 black man, -2 black king. White moves up (towards row 0).
 * Rules: capture is compulsory, men capture backwards, kings fly, a man that reaches the last row during a
 * capture goes on as a king, captured pieces are removed after the move and cannot be jumped twice.
 */
public class FMCheckers {

    public static final int WHITE = 1, BLACK = -1;
    private static final int[] DR = {-1, -1, 1, 1};
    private static final int[] DC = {-1, 1, -1, 1};

    public static final class Move {
        public final int[] path;   // squares: start, (landing squares ...), end
        public final int[] caps;   // captured squares (empty for a quiet move)
        public final boolean king; // the piece is a king after the move

        Move(int[] path, int[] caps, boolean king) {
            this.path = path;
            this.caps = caps;
            this.king = king;
        }

        public int from() {
            return path[0];
        }

        public int to() {
            return path[path.length - 1];
        }
    }

    public int[] b = new int[64];
    public int turn = WHITE;
    public int quiet = 0; // plies without a capture or a man move

    public FMCheckers() {
        for (int r = 0; r < 8; r++) {
            for (int c = 0; c < 8; c++) {
                if (((r + c) & 1) == 1) {
                    if (r < 3) {
                        b[r * 8 + c] = BLACK;
                    } else if (r > 4) {
                        b[r * 8 + c] = WHITE;
                    }
                }
            }
        }
    }

    public FMCheckers copy() {
        FMCheckers g = new FMCheckers();
        g.b = b.clone();
        g.turn = turn;
        g.quiet = quiet;
        return g;
    }

    // ------------------------------------------------------------- moves

    public List<Move> moves() {
        return moves(b, turn);
    }

    public static List<Move> moves(int[] b, int side) {
        List<Move> caps = new ArrayList<>();
        for (int s = 0; s < 64; s++) {
            if (b[s] * side > 0) {
                int[] w = b.clone();
                int p = w[s];
                w[s] = 0;
                boolean[] taken = new boolean[64];
                int[] path = new int[40];
                int[] cl = new int[20];
                path[0] = s;
                capture(w, s, Math.abs(p) == 2, side, taken, path, 1, cl, 0, caps);
            }
        }
        if (!caps.isEmpty()) {
            return caps;
        }
        List<Move> res = new ArrayList<>();
        for (int s = 0; s < 64; s++) {
            if (b[s] * side <= 0) {
                continue;
            }
            boolean king = Math.abs(b[s]) == 2;
            int r = s / 8, c = s % 8;
            for (int d = 0; d < 4; d++) {
                if (!king && DR[d] != -side) {
                    continue;
                }
                int rr = r + DR[d], cc = c + DC[d];
                while (rr >= 0 && rr < 8 && cc >= 0 && cc < 8 && b[rr * 8 + cc] == 0) {
                    int to = rr * 8 + cc;
                    boolean k = king || (side == WHITE ? rr == 0 : rr == 7);
                    res.add(new Move(new int[]{s, to}, new int[0], k));
                    if (!king) {
                        break;
                    }
                    rr += DR[d];
                    cc += DC[d];
                }
            }
        }
        return res;
    }

    // returns true if at least one capture was found from this position
    private static boolean capture(int[] w, int pos, boolean king, int side, boolean[] taken, int[] path, int pl, int[] cl, int cn, List<Move> out) {
        boolean any = false;
        int r = pos / 8, c = pos % 8;
        for (int d = 0; d < 4; d++) {
            int rr = r + DR[d], cc = c + DC[d];
            if (king) {
                while (rr >= 0 && rr < 8 && cc >= 0 && cc < 8 && w[rr * 8 + cc] == 0) {
                    rr += DR[d];
                    cc += DC[d];
                }
            }
            if (rr < 0 || rr > 7 || cc < 0 || cc > 7) {
                continue;
            }
            int vs = rr * 8 + cc;
            if (w[vs] * side >= 0 || taken[vs]) {
                continue;
            }
            // landing squares behind the victim
            int lr = rr + DR[d], lc = cc + DC[d];
            List<int[]> lands = new ArrayList<>();
            while (lr >= 0 && lr < 8 && lc >= 0 && lc < 8 && w[lr * 8 + lc] == 0) {
                lands.add(new int[]{lr * 8 + lc, lr});
                if (!king) {
                    break;
                }
                lr += DR[d];
                lc += DC[d];
            }
            if (lands.isEmpty()) {
                continue;
            }
            any = true;
            taken[vs] = true;
            cl[cn] = vs;
            // find the landings that allow the capture to go on
            boolean[] cont = new boolean[lands.size()];
            boolean anyCont = false;
            for (int i = 0; i < lands.size(); i++) {
                int ls = lands.get(i)[0];
                boolean k2 = king || (side == WHITE ? lands.get(i)[1] == 0 : lands.get(i)[1] == 7);
                path[pl] = ls;
                cont[i] = hasCapture(w, ls, k2, side, taken);
                anyCont |= cont[i];
            }
            for (int i = 0; i < lands.size(); i++) {
                if (anyCont && !cont[i]) {
                    continue;
                }
                int ls = lands.get(i)[0];
                boolean k2 = king || (side == WHITE ? lands.get(i)[1] == 0 : lands.get(i)[1] == 7);
                path[pl] = ls;
                if (cont[i]) {
                    capture(w, ls, k2, side, taken, path, pl + 1, cl, cn + 1, out);
                } else {
                    int[] p = new int[pl + 1];
                    System.arraycopy(path, 0, p, 0, pl + 1);
                    int[] cs = new int[cn + 1];
                    System.arraycopy(cl, 0, cs, 0, cn + 1);
                    out.add(new Move(p, cs, k2));
                }
            }
            taken[vs] = false;
        }
        return any;
    }

    private static boolean hasCapture(int[] w, int pos, boolean king, int side, boolean[] taken) {
        int r = pos / 8, c = pos % 8;
        for (int d = 0; d < 4; d++) {
            int rr = r + DR[d], cc = c + DC[d];
            if (king) {
                while (rr >= 0 && rr < 8 && cc >= 0 && cc < 8 && w[rr * 8 + cc] == 0) {
                    rr += DR[d];
                    cc += DC[d];
                }
            }
            if (rr < 0 || rr > 7 || cc < 0 || cc > 7) {
                continue;
            }
            int vs = rr * 8 + cc;
            if (w[vs] * side >= 0 || taken[vs]) {
                continue;
            }
            int lr = rr + DR[d], lc = cc + DC[d];
            if (lr >= 0 && lr < 8 && lc >= 0 && lc < 8 && w[lr * 8 + lc] == 0) {
                return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------- play

    public void apply(Move m) {
        int p = b[m.from()];
        boolean manMove = Math.abs(p) == 1;
        b[m.from()] = 0;
        for (int s : m.caps) {
            b[s] = 0;
        }
        b[m.to()] = m.king ? 2 * turn : turn;
        quiet = (m.caps.length > 0 || manMove) ? 0 : quiet + 1;
        turn = -turn;
    }

    /** 0 = going on, 1 = white won, -1 = black won, 2 = draw */
    public int result() {
        if (quiet >= 30) {
            return 2;
        }
        if (moves().isEmpty()) {
            return -turn;
        }
        return 0;
    }

    // ------------------------------------------------------------- AI

    private static int eval(int[] b) {
        int v = 0;
        for (int s = 0; s < 64; s++) {
            int p = b[s];
            if (p == 0) {
                continue;
            }
            int r = s / 8, c = s % 8;
            int side = p > 0 ? 1 : -1;
            int val;
            if (Math.abs(p) == 2) {
                val = 330;
            } else {
                int adv = side == WHITE ? 7 - r : r;
                val = 100 + adv * 4;
                if (adv == 0) {
                    val += 8; // back row guard
                }
            }
            if (c == 0 || c == 7) {
                val += 2;
            }
            v += side * val;
        }
        return v;
    }

    private static int search(int[] b, int side, int depth, int alpha, int beta, int ply) {
        List<Move> ms = moves(b, side);
        if (ms.isEmpty()) {
            return -100000 + ply; // side to move has lost
        }
        if (depth <= 0 && ms.get(0).caps.length == 0) {
            return side * eval(b);
        }
        if (depth <= -6) {
            return side * eval(b);
        }
        int best = -1000000;
        for (Move m : ms) {
            int[] nb = b.clone();
            int p = nb[m.from()];
            nb[m.from()] = 0;
            for (int s : m.caps) {
                nb[s] = 0;
            }
            nb[m.to()] = m.king ? 2 * side : side;
            int sc = -search(nb, -side, depth - 1, -beta, -alpha, ply + 1);
            if (sc > best) {
                best = sc;
            }
            if (best > alpha) {
                alpha = best;
            }
            if (alpha >= beta) {
                break;
            }
        }
        return best;
    }

    private static final int[] DEPTH = {0, 1, 3, 4, 6, 7};

    /** level 1..5. Level 1 plays mostly random, level 5 looks about 9 plies ahead. */
    public Move best(int level, Random rnd) {
        List<Move> ms = moves();
        if (ms.isEmpty()) {
            return null;
        }
        if (ms.size() == 1) {
            return ms.get(0);
        }
        if (level <= 1 && rnd.nextInt(100) < 70) {
            return ms.get(rnd.nextInt(ms.size()));
        }
        int depth = DEPTH[Math.max(1, Math.min(5, level))];
        List<Move> top = new ArrayList<>();
        int bestScore = -10000000;
        for (Move m : ms) {
            int[] nb = b.clone();
            nb[m.from()] = 0;
            for (int s : m.caps) {
                nb[s] = 0;
            }
            nb[m.to()] = m.king ? 2 * turn : turn;
            int sc = -search(nb, -turn, depth - 1, -10000000, 10000000, 1);
            if (level <= 2) {
                sc += rnd.nextInt(40);
            }
            if (sc > bestScore) {
                bestScore = sc;
                top.clear();
                top.add(m);
            } else if (sc == bestScore) {
                top.add(m);
            }
        }
        return top.get(rnd.nextInt(top.size()));
    }
}

package org.telegram.ui;

import static org.telegram.messenger.AndroidUtilities.dp;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.R;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/** One game against the phone: shashka or chess, level 1..5. The player has the white pieces (bottom). */
public class FMGameActivity extends BaseFragment {

    public static final int CHECKERS = 0, CHESS = 1;

    private final int game;
    private final int level;
    private final Random rnd = new Random();

    private BoardView board;
    private TextView status;

    private FMCheckers ck = new FMCheckers();
    private FMChess ch = new FMChess();
    private final ArrayList<FMCheckers> ckHistory = new ArrayList<>();
    private final ArrayList<FMChess> chHistory = new ArrayList<>();

    private int selected = -1;
    private List<Integer> targets = new ArrayList<>();
    private int lastFrom = -1, lastTo = -1;
    private boolean thinking;
    private boolean over;
    private int token; // makes an old computer answer harmless after "new game" or undo

    public FMGameActivity(int game, int level) {
        super();
        this.game = game;
        this.level = level;
    }

    private static String tr(String uz, String ru, String en) {
        return TaqvimYordamchi.tr(uz, ru, en);
    }

    @Override
    public View createView(Context context) {
        actionBar.setBackButtonImage(R.drawable.ic_ab_back);
        actionBar.setAllowOverlayTitle(false);
        actionBar.setTitle((game == CHECKERS ? tr("Shashka", "Шашки", "Checkers") : tr("Shaxmat", "Шахматы", "Chess"))
                + " · " + level);
        actionBar.setActionBarMenuOnItemClick(new ActionBar.ActionBarMenuOnItemClick() {
            @Override
            public void onItemClick(int id) {
                if (id == -1) {
                    finishFragment();
                }
            }
        });

        LinearLayout root = new LinearLayout(context);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Theme.getColor(Theme.key_windowBackgroundWhite));

        status = new TextView(context);
        status.setGravity(Gravity.CENTER);
        status.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 16);
        status.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText));
        status.setPadding(dp(12), dp(14), dp(12), dp(10));
        root.addView(status, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        board = new BoardView(context);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        root.addView(board, blp);

        LinearLayout buttons = new LinearLayout(context);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        buttons.setGravity(Gravity.CENTER);
        buttons.setPadding(dp(12), dp(16), dp(12), dp(12));
        buttons.addView(button(context, tr("Qaytarish", "Отменить ход", "Undo"), v -> undo()),
                new LinearLayout.LayoutParams(0, dp(46), 1f));
        View gap = new View(context);
        buttons.addView(gap, new LinearLayout.LayoutParams(dp(12), 1));
        buttons.addView(button(context, tr("Yangi o'yin", "Новая игра", "New game"), v -> newGame()),
                new LinearLayout.LayoutParams(0, dp(46), 1f));
        root.addView(buttons, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        fragmentView = root;
        updateStatus();
        return fragmentView;
    }

    private TextView button(Context context, String text, View.OnClickListener l) {
        TextView t = new TextView(context);
        t.setText(text);
        t.setGravity(Gravity.CENTER);
        t.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15);
        t.setTypeface(AndroidUtilities.bold());
        t.setTextColor(0xFFFFFFFF);
        t.setBackground(Theme.createSimpleSelectorRoundRectDrawable(dp(10), 0xFF2F80ED, 0xFF2368C4));
        t.setOnClickListener(l);
        return t;
    }

    @Override
    public void onFragmentDestroy() {
        token++;
        super.onFragmentDestroy();
    }

    // ------------------------------------------------------------------ game flow

    private void newGame() {
        token++;
        thinking = false;
        over = false;
        ck = new FMCheckers();
        ch = new FMChess();
        ckHistory.clear();
        chHistory.clear();
        selected = -1;
        targets.clear();
        lastFrom = lastTo = -1;
        updateStatus();
        board.invalidate();
    }

    private void undo() {
        if (thinking) {
            return;
        }
        token++;
        boolean ok = false;
        if (game == CHECKERS) {
            // go back to the player's turn
            while (!ckHistory.isEmpty()) {
                ck = ckHistory.remove(ckHistory.size() - 1);
                ok = true;
                if (ck.turn == FMCheckers.WHITE) {
                    break;
                }
            }
        } else {
            while (!chHistory.isEmpty()) {
                ch = chHistory.remove(chHistory.size() - 1);
                ok = true;
                if (ch.turn == FMChess.WHITE) {
                    break;
                }
            }
        }
        if (ok) {
            over = false;
            selected = -1;
            targets.clear();
            lastFrom = lastTo = -1;
            updateStatus();
            board.invalidate();
        }
    }

    private int result() {
        return game == CHECKERS ? ck.result() : ch.result();
    }

    private int turn() {
        return game == CHECKERS ? ck.turn : ch.turn;
    }

    private void updateStatus() {
        if (status == null) {
            return;
        }
        int r = result();
        if (r != 0) {
            if (r == 2) {
                status.setText(tr("Durang", "Ничья", "Draw"));
            } else if (r == 1) {
                status.setText(tr("Siz yutdingiz!", "Вы победили!", "You won!"));
            } else {
                status.setText(tr("Kompyuter yutdi", "Компьютер победил", "The computer won"));
            }
        } else if (thinking) {
            status.setText(tr("Kompyuter o'ylayapti…", "Компьютер думает…", "The computer is thinking…"));
        } else if (game == CHESS && ch.inCheck(ch.turn)) {
            status.setText(tr("Shoh ostida! Sizning yurishingiz", "Шах! Ваш ход", "Check! Your move"));
        } else {
            status.setText(tr("Sizning yurishingiz (oq)", "Ваш ход (белые)", "Your move (white)"));
        }
    }

    private void afterMove() {
        selected = -1;
        targets.clear();
        board.invalidate();
        int r = result();
        updateStatus();
        if (r != 0) {
            over = true;
            showEnd(r);
            return;
        }
        if (turn() == -1) {
            computerMove();
        }
    }

    private void showEnd(int r) {
        if (getParentActivity() == null) {
            return;
        }
        AlertDialog.Builder b = new AlertDialog.Builder(getParentActivity());
        b.setTitle(r == 1 ? tr("Tabriklaymiz!", "Поздравляем!", "Congratulations!")
                : r == 2 ? tr("Durang", "Ничья", "Draw") : tr("O'yin tugadi", "Игра окончена", "Game over"));
        b.setMessage(r == 1 ? tr("Siz yutdingiz.", "Вы победили.", "You won.")
                : r == 2 ? tr("Hech kim yutmadi.", "Никто не выиграл.", "Nobody won.")
                : tr("Bu safar kompyuter yutdi. Yana urinib ko'ring!", "В этот раз победил компьютер. Попробуйте ещё!", "The computer won this time. Try again!"));
        b.setPositiveButton(tr("Yangi o'yin", "Новая игра", "New game"), (d, w) -> newGame());
        b.setNegativeButton(tr("Yopish", "Закрыть", "Close"), null);
        showDialog(b.create());
    }

    private void computerMove() {
        thinking = true;
        updateStatus();
        final int my = ++token;
        final FMCheckers ckCopy = ck.copy();
        final FMChess chCopy = ch.copy();
        new Thread(() -> {
            long t0 = System.currentTimeMillis();
            FMCheckers.Move ckMove = null;
            int chMove = -1;
            try {
                if (game == CHECKERS) {
                    ckMove = ckCopy.best(level, rnd);
                } else {
                    chMove = chCopy.best(level, rnd);
                }
            } catch (Throwable e) {
                org.telegram.messenger.FileLog.e(e);
            }
            long wait = 450 - (System.currentTimeMillis() - t0); // a very quick answer would look like a glitch
            if (wait > 0) {
                try {
                    Thread.sleep(wait);
                } catch (InterruptedException ignore) {
                }
            }
            final FMCheckers.Move fm = ckMove;
            final int cm = chMove;
            AndroidUtilities.runOnUIThread(() -> {
                if (my != token) {
                    return;
                }
                thinking = false;
                if (game == CHECKERS && fm != null) {
                    ckHistory.add(ck.copy());
                    lastFrom = fm.from();
                    lastTo = fm.to();
                    ck.apply(fm);
                } else if (game == CHESS && cm >= 0) {
                    chHistory.add(ch.copy());
                    lastFrom = FMChess.from(cm);
                    lastTo = FMChess.to(cm);
                    ch = ch.make(cm);
                }
                afterMove();
            });
        }).start();
    }

    private void onSquareTapped(int sq) {
        if (thinking || over || turn() != 1) {
            return;
        }
        if (selected >= 0 && targets.contains(sq)) {
            playerMove(selected, sq);
            return;
        }
        // select one of the player's pieces that can move
        List<Integer> t = new ArrayList<>();
        if (game == CHECKERS) {
            for (FMCheckers.Move m : ck.moves()) {
                if (m.from() == sq) {
                    t.add(m.to());
                }
            }
        } else {
            for (int m : ch.legalMoves()) {
                if (FMChess.from(m) == sq) {
                    t.add(FMChess.to(m));
                }
            }
        }
        if (t.isEmpty()) {
            selected = -1;
            targets.clear();
        } else {
            selected = sq;
            targets = t;
        }
        board.invalidate();
    }

    private void playerMove(int from, int to) {
        if (game == CHECKERS) {
            FMCheckers.Move chosen = null;
            for (FMCheckers.Move m : ck.moves()) {
                if (m.from() == from && m.to() == to) {
                    chosen = m;
                    break;
                }
            }
            if (chosen == null) {
                return;
            }
            ckHistory.add(ck.copy());
            ck.apply(chosen);
        } else {
            int chosen = -1;
            for (int m : ch.legalMoves()) {
                if (FMChess.from(m) == from && FMChess.to(m) == to) {
                    chosen = m; // a pawn that reaches the last row becomes a queen (the queen move is listed first)
                    break;
                }
            }
            if (chosen < 0) {
                return;
            }
            chHistory.add(ch.copy());
            ch = ch.make(chosen);
        }
        lastFrom = from;
        lastTo = to;
        afterMove();
    }

    // ------------------------------------------------------------------ the board

    private class BoardView extends View {

        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private final int light = 0xFFF0D9B5, dark = 0xFFB58863;

        BoardView(Context context) {
            super(context);
            text.setTextAlign(Paint.Align.CENTER);
        }

        @Override
        protected void onMeasure(int w, int h) {
            int size = MeasureSpec.getSize(w);
            setMeasuredDimension(size, size);
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            if (e.getAction() == MotionEvent.ACTION_UP) {
                float cell = getWidth() / 8f;
                int c = (int) (e.getX() / cell), r = (int) (e.getY() / cell);
                if (c >= 0 && c < 8 && r >= 0 && r < 8) {
                    onSquareTapped(r * 8 + c);
                }
            }
            return true;
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float cell = getWidth() / 8f;
            for (int r = 0; r < 8; r++) {
                for (int c = 0; c < 8; c++) {
                    int sq = r * 8 + c;
                    boolean darkSq = ((r + c) & 1) == 1;
                    p.setStyle(Paint.Style.FILL);
                    p.setColor(darkSq ? dark : light);
                    canvas.drawRect(c * cell, r * cell, (c + 1) * cell, (r + 1) * cell, p);
                    if (sq == lastFrom || sq == lastTo) {
                        p.setColor(0x66F6E36B);
                        canvas.drawRect(c * cell, r * cell, (c + 1) * cell, (r + 1) * cell, p);
                    }
                    if (sq == selected) {
                        p.setColor(0x882F80ED);
                        canvas.drawRect(c * cell, r * cell, (c + 1) * cell, (r + 1) * cell, p);
                    }
                }
            }
            for (int s = 0; s < 64; s++) {
                int piece = game == CHECKERS ? ck.b[s] : ch.b[s];
                if (piece != 0) {
                    drawPiece(canvas, s, piece, cell);
                }
            }
            for (int s : targets) {
                float cx = (s % 8 + .5f) * cell, cy = (s / 8 + .5f) * cell;
                p.setStyle(Paint.Style.FILL);
                int occupied = game == CHECKERS ? ck.b[s] : ch.b[s];
                if (occupied != 0) {
                    p.setStyle(Paint.Style.STROKE);
                    p.setStrokeWidth(cell * .08f);
                    p.setColor(0xCC2F80ED);
                    canvas.drawCircle(cx, cy, cell * .46f, p);
                } else {
                    p.setColor(0xAA2F80ED);
                    canvas.drawCircle(cx, cy, cell * .15f, p);
                }
            }
        }

        private void drawPiece(Canvas canvas, int s, int piece, float cell) {
            float cx = (s % 8 + .5f) * cell, cy = (s / 8 + .5f) * cell;
            boolean white = piece > 0;
            if (game == CHECKERS) {
                float rad = cell * .38f;
                p.setStyle(Paint.Style.FILL);
                p.setColor(0x44000000);
                canvas.drawCircle(cx, cy + cell * .04f, rad, p);
                p.setColor(white ? 0xFFFAF6EE : 0xFF3B2A22);
                canvas.drawCircle(cx, cy, rad, p);
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(cell * .05f);
                p.setColor(white ? 0xFFC9B79C : 0xFF1B120E);
                canvas.drawCircle(cx, cy, rad, p);
                canvas.drawCircle(cx, cy, rad * .62f, p);
                if (Math.abs(piece) == 2) {
                    p.setStyle(Paint.Style.FILL);
                    p.setColor(0xFFF2B01E);
                    canvas.drawCircle(cx, cy, rad * .36f, p);
                    p.setStyle(Paint.Style.STROKE);
                    p.setColor(0xFFB67D00);
                    canvas.drawCircle(cx, cy, rad * .36f, p);
                }
            } else {
                String glyph = "♟♞♝♜♛♚".substring(Math.abs(piece) - 1, Math.abs(piece)) + "︎";
                text.setTextSize(cell * .86f);
                text.setTypeface(Typeface.DEFAULT);
                float y = cy - (text.descent() + text.ascent()) / 2;
                text.setStyle(Paint.Style.STROKE);
                text.setStrokeWidth(cell * .05f);
                text.setColor(white ? 0xFF2B2B2B : 0xFFF5F5F5);
                canvas.drawText(glyph, cx, y, text);
                text.setStyle(Paint.Style.FILL);
                text.setColor(white ? 0xFFFFFFFF : 0xFF111111);
                canvas.drawText(glyph, cx, y, text);
            }
        }
    }
}

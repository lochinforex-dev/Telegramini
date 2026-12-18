package org.telegram.ui;

import static org.telegram.messenger.AndroidUtilities.dp;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.graphics.drawable.GradientDrawable;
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

    public static final int VS_COMPUTER = 0, TWO_PLAYERS = 1, ONLINE = 2;

    private FMGameNet.Game net;
    private TextView actionBtn;
    private boolean flip;

    private final int game;
    private final int level;
    private final int mode;
    private final Random rnd = new Random();

    private BoardView board;
    private TextView status;
    private TextView topName, topSub, bottomName, bottomSub;
    private View topBar, bottomBar;

    private FMCheckers ck = new FMCheckers();
    private FMChess ch = new FMChess();
    private final ArrayList<FMCheckers> ckHistory = new ArrayList<>();
    private final ArrayList<FMChess> chHistory = new ArrayList<>();

    private int myColor = 1;
    private int selected = -1;
    private List<Integer> targets = new ArrayList<>();
    private int lastFrom = -1, lastTo = -1;
    private boolean thinking;
    private boolean over;
    private static final int HINTS_PER_GAME = 6;
    private int hintsLeft = HINTS_PER_GAME;
    private android.widget.FrameLayout bannerBox;
    private com.google.android.gms.ads.AdView bannerView;
    private int hintFrom = -1, hintTo = -1;
    private boolean hintBusy;
    private TextView hintBtn;
    private TextView hintBadge;
    private View hintFrameView;
    private int token; // makes an old computer answer harmless after "new game" or undo

    public FMGameActivity(int game, int level) {
        this(game, level, VS_COMPUTER);
    }

    /** A game with a friend through Telegram. */
    public FMGameActivity(int gameId) {
        super();
        this.net = FMGameNet.find(gameId);
        this.game = net == null ? CHECKERS : net.type;
        this.level = 0;
        this.mode = ONLINE;
        this.flip = net != null && net.color == -1;
    }

    public FMGameActivity(int game, int level, int mode) {
        super();
        this.game = game;
        this.level = level;
        this.mode = mode;
    }

    private static String tr(String uz, String ru, String en) {
        return TaqvimYordamchi.tr(uz, ru, en);
    }

    @Override
    public View createView(Context context) {
        actionBar.setBackButtonImage(R.drawable.ic_ab_back);
        actionBar.setAllowOverlayTitle(false);
        actionBar.setTitle((game == CHECKERS ? tr("Shashka", "Шашки", "Checkers") : tr("Shaxmat", "Шахматы", "Chess"))
                + (mode == VS_COMPUTER ? " · " + level : ""));
        actionBar.setBackgroundColor(0xFF12201A);
        actionBar.setTitleColor(0xFFFFFFFF);
        actionBar.setItemsColor(0xFFFFFFFF, false);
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
        root.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0xFF1A2A22, 0xFF0D1712}));

        topBar = playerBar(context, true);
        root.addView(topBar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        board = new BoardView(context);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.leftMargin = dp(10);
        blp.rightMargin = dp(10);
        root.addView(board, blp);

        bottomBar = playerBar(context, false);
        root.addView(bottomBar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        status = new TextView(context);
        status.setGravity(Gravity.CENTER);
        status.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 16);
        status.setTextColor(0xFF9FD8B0);
        status.setPadding(dp(12), dp(6), dp(12), dp(4));
        root.addView(status, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        if (mode == ONLINE) {
            LinearLayout buttons = new LinearLayout(context);
            buttons.setOrientation(LinearLayout.HORIZONTAL);
            buttons.setGravity(Gravity.CENTER);
            buttons.setPadding(dp(12), dp(16), dp(12), dp(12));
            actionBtn = button(context, tr("Taslim bo'lish", "Сдаться", "Resign"), v -> confirmResign());
            buttons.addView(actionBtn, new LinearLayout.LayoutParams(0, dp(46), 1f));
            root.addView(buttons, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }

        if (mode != ONLINE) {
            // a small banner under the game; it is only shown, nothing depends on it
            bannerBox = new android.widget.FrameLayout(context);
            // the free space under the game: the banner sits at its bottom
            root.addView(bannerBox, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
            final android.app.Activity act = getParentActivity();
            if (act != null) {
                int widthDp = (int) (AndroidUtilities.displaySize.x / AndroidUtilities.density);
                org.telegram.messenger.AdMobHelper.loadBanner(act, widthDp, 8000, new org.telegram.messenger.AdMobHelper.GateCallback() {
                    @Override
                    public void onLoaded(com.google.android.gms.ads.AdView view) {
                        if (bannerBox == null) {
                            try {
                                view.destroy();
                            } catch (Throwable ignored) {
                            }
                            return;
                        }
                        bannerView = view;
                        if (view.getParent() instanceof ViewGroup) {
                            ((ViewGroup) view.getParent()).removeView(view);
                        }
                        bannerBox.addView(view, new android.widget.FrameLayout.LayoutParams(
                                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL));
                    }

                    @Override
                    public void onFailed() {
                    }
                });
            }
        }

        fragmentView = root;
        if (mode == ONLINE) {
            loadOnline();
            FMGameNet.viewing = net == null ? 0 : net.id;
            FMGameNet.setListener(g -> {
                if (g == null) {
                    return;
                }
                if (net != null && g.id == net.id) {
                    net = FMGameNet.find(g.id);
                    loadOnline();
                    if (!ckHistory.isEmpty() || !chHistory.isEmpty()) {
                        if (lastFrom >= 0) {
                            board.slide(lastFrom, lastTo);
                        }
                    }
                    afterMove();
                }
            });
        }
        updateStatus();
        return fragmentView;
    }

    private View playerBar(Context context, boolean top) {
        LinearLayout bar = new LinearLayout(context);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(18), dp(8), dp(18), dp(8));
        TextView avatar = new TextView(context);
        avatar.setGravity(Gravity.CENTER);
        avatar.setTextColor(0xFFFFFFFF);
        avatar.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 17);
        avatar.setTypeface(AndroidUtilities.bold());
        GradientDrawable ag = new GradientDrawable();
        ag.setShape(GradientDrawable.OVAL);
        ag.setColor(top ? 0xFFE6A23C : 0xFF2F80ED);
        avatar.setBackground(ag);
        String letter;
        String name;
        String sub;
        if (mode == ONLINE) {
            String fr = net == null || net.oppName.isEmpty() ? tr("Do'st", "Друг", "Friend") : net.oppName;
            String col = (top ? -myColor : myColor) == 1 ? tr("Oq donalar", "Белые", "White") : tr("Qora donalar", "Чёрные", "Black");
            letter = top ? fr.substring(0, 1).toUpperCase() : tr("S", "В", "Y");
            name = top ? fr : tr("Siz", "Вы", "You");
            sub = col;
        } else if (top) {
            letter = mode == VS_COMPUTER ? "\uD83E\uDD16" : "Q";
            name = mode == VS_COMPUTER ? tr("Kompyuter", "Компьютер", "Computer") : tr("Qora donalar", "Чёрные", "Black");
            sub = mode == VS_COMPUTER ? tr("Daraja ", "Уровень ", "Level ") + level : tr("2-o'yinchi", "Игрок 2", "Player 2");
        } else {
            letter = mode == VS_COMPUTER ? tr("S", "В", "Y") : "O";
            name = mode == VS_COMPUTER ? tr("Siz", "Вы", "You") : tr("Oq donalar", "Белые", "White");
            sub = mode == VS_COMPUTER ? tr("Oq donalar", "Белые", "White") : tr("1-o'yinchi", "Игрок 1", "Player 1");
        }
        avatar.setText(letter);
        bar.addView(avatar, new LinearLayout.LayoutParams(dp(42), dp(42)));
        LinearLayout texts = new LinearLayout(context);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setPadding(dp(12), 0, 0, 0);
        TextView n = new TextView(context);
        n.setText(name);
        n.setTextColor(0xFFFFFFFF);
        n.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 16);
        n.setTypeface(AndroidUtilities.bold());
        TextView sb = new TextView(context);
        sb.setText(sub);
        sb.setTextColor(0xB3FFFFFF);
        sb.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        texts.addView(n);
        texts.addView(sb);
        bar.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (top && mode != ONLINE) {
            LinearLayout tools = new LinearLayout(context);
            tools.setOrientation(LinearLayout.HORIZONTAL);
            tools.setClipChildren(false);
            bar.setClipChildren(false);
            FrameLayout hintFrame = toolButton(context, "\uD83D\uDCA1", 0xFF2A7DE1, 0xFF1F63B8, v -> onHintClicked());
            hintBadge = new TextView(context);
            hintBadge.setTextColor(0xFF2A7DE1);
            hintBadge.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11);
            hintBadge.setTypeface(AndroidUtilities.bold());
            hintBadge.setGravity(Gravity.CENTER);
            hintBadge.setMinWidth(dp(18));
            GradientDrawable bg = new GradientDrawable();
            bg.setCornerRadius(dp(9));
            bg.setColor(0xFFFFFFFF);
            hintBadge.setBackground(bg);
            FrameLayout.LayoutParams blp2 = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(18), Gravity.TOP | Gravity.END);
            blp2.topMargin = -dp(5);
            blp2.rightMargin = -dp(5);
            hintFrame.addView(hintBadge, blp2);
            hintBtn = hintBadge;
            hintFrameView = hintFrame;
            hintFrame.setClipChildren(false);
            tools.addView(hintFrame, new LinearLayout.LayoutParams(dp(42), dp(42)));
            LinearLayout.LayoutParams t2 = new LinearLayout.LayoutParams(dp(42), dp(42));
            t2.leftMargin = dp(8);
            tools.addView(toolButton(context, "\u21B6", 0xFF1F8A70, 0xFF176B56, v -> undo()), t2);
            LinearLayout.LayoutParams t3 = new LinearLayout.LayoutParams(dp(42), dp(42));
            t3.leftMargin = dp(8);
            tools.addView(toolButton(context, "\u21BB", 0xFF1F8A70, 0xFF176B56, v -> newGame()), t3);
            bar.addView(tools, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            updateHintButton();
        }
        if (top) {
            topName = n;
            topSub = sb;
        } else {
            bottomName = n;
            bottomSub = sb;
        }
        return bar;
    }

    private FrameLayout toolButton(Context context, String glyph, int color, int pressed, View.OnClickListener l) {
        FrameLayout f = new FrameLayout(context);
        f.setBackground(Theme.createSimpleSelectorRoundRectDrawable(dp(12), color, pressed));
        f.setOnClickListener(l);
        TextView t = new TextView(context);
        t.setText(glyph);
        t.setTextColor(0xFFFFFFFF);
        t.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 20);
        t.setGravity(Gravity.CENTER);
        f.addView(t, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        return f;
    }

    /** the bar of the player whose turn it is gets a soft light */
    private void markTurn() {
        if (topBar == null) {
            return;
        }
        boolean live = result() == 0;
        boolean bottomTurn = live && turn() == myColor;
        boolean topTurn = live && turn() == -myColor;
        topBar.setBackgroundColor(topTurn ? 0x2AFFFFFF : 0x00000000);
        bottomBar.setBackgroundColor(bottomTurn ? 0x2AFFFFFF : 0x00000000);
    }

    private TextView button(Context context, String text, View.OnClickListener l) {
        TextView t = new TextView(context);
        t.setText(text);
        t.setGravity(Gravity.CENTER);
        t.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15);
        t.setTypeface(AndroidUtilities.bold());
        t.setTextColor(0xFFFFFFFF);
        t.setBackground(Theme.createSimpleSelectorRoundRectDrawable(dp(12), 0xFF1F8A70, 0xFF176B56));
        t.setOnClickListener(l);
        return t;
    }

    @Override
    public void onFragmentDestroy() {
        token++;
        try {
            if (bannerView != null) {
                bannerView.destroy();
            }
        } catch (Throwable ignored) {
        }
        bannerView = null;
        bannerBox = null;
        if (mode == ONLINE) {
            FMGameNet.setListener(null);
            FMGameNet.viewing = 0;
        }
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
        hintsLeft = HINTS_PER_GAME; // the professional moves are for one game only
        hintFrom = hintTo = -1;
        hintBusy = false;
        updateHintButton();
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
                if (mode == TWO_PLAYERS || ck.turn == FMCheckers.WHITE) {
                    break;
                }
            }
        } else {
            while (!chHistory.isEmpty()) {
                ch = chHistory.remove(chHistory.size() - 1);
                ok = true;
                if (mode == TWO_PLAYERS || ch.turn == FMChess.WHITE) {
                    break;
                }
            }
        }
        if (ok) {
            over = false;
            selected = -1;
            targets.clear();
            lastFrom = lastTo = -1;
            hintFrom = hintTo = -1;
            updateStatus();
            board.invalidate();
        }
    }

    // ------------------------------------------------------------------ professional moves (a rewarded ad gives 5)

    private void updateHintButton() {
        if (hintBadge == null) {
            return;
        }
        hintBadge.setText(String.valueOf(hintsLeft));
        if (hintFrameView != null) {
            hintFrameView.setAlpha(hintsLeft > 0 ? 1f : 0.5f);
        }
    }

    private boolean hintAllowed() {
        return !thinking && !over && !hintBusy && result() == 0 && (mode == TWO_PLAYERS || turn() == 1);
    }

    private void onHintClicked() {
        if (!hintAllowed() || getParentActivity() == null) {
            return;
        }
        if (hintsLeft <= 0) {
            android.widget.Toast.makeText(getParentActivity(), tr("Bu o'yinda maslahatlar tugadi. Yangi o'yinda yana 6 ta bo'ladi.",
                    "В этой игре подсказки закончились. В новой игре будет ещё 6.",
                    "No hints left in this game. A new game gives 6 more."), android.widget.Toast.LENGTH_SHORT).show();
            return;
        }
        showHint();
    }

    /** the computer's strongest move for the side to move is shown with two green squares */
    private void showHint() {
        if (!hintAllowed() || hintsLeft <= 0) {
            return;
        }
        hintBusy = true;
        hintsLeft--;
        updateHintButton();
        final int my = token;
        final FMCheckers ckCopy = ck.copy();
        final FMChess chCopy = ch.copy();
        new Thread(() -> {
            int from = -1, to = -1;
            try {
                if (game == CHECKERS) {
                    FMCheckers.Move m = ckCopy.best(5, rnd);
                    if (m != null) {
                        from = m.from();
                        to = m.to();
                    }
                } else {
                    int m = chCopy.best(5, rnd);
                    if (m >= 0) {
                        from = FMChess.from(m);
                        to = FMChess.to(m);
                    }
                }
            } catch (Throwable e) {
                org.telegram.messenger.FileLog.e(e);
            }
            final int hf = from, ht = to;
            AndroidUtilities.runOnUIThread(() -> {
                hintBusy = false;
                if (my != token) {
                    return;
                }
                if (hf < 0) {
                    hintsLeft++; // nothing to show: the hint is not used
                    updateHintButton();
                    return;
                }
                hintFrom = hf;
                hintTo = ht;
                selected = -1;
                targets.clear();
                board.invalidate();
            });
        }).start();
    }

    private int result() {
        if (mode == ONLINE && net != null && net.resigned != 0) {
            return -net.resigned;
        }
        return game == CHECKERS ? ck.result() : ch.result();
    }

    private int turn() {
        return game == CHECKERS ? ck.turn : ch.turn;
    }

    /** Rebuilds the board from the saved moves. */
    private void loadOnline() {
        if (net == null) {
            return;
        }
        myColor = net.color;
        ckHistory.clear();
        chHistory.clear();
        lastFrom = lastTo = -1;
        if (game == CHECKERS) {
            FMCheckers pos = new FMCheckers();
            for (int[] m : net.moves) {
                FMCheckers.Move mv = FMGameNet.pickChecker(pos, m[0], m[1]);
                if (mv == null) {
                    break;
                }
                ckHistory.add(pos.copy());
                pos.apply(mv);
                lastFrom = m[0];
                lastTo = m[1];
            }
            ck = pos;
        } else {
            FMChess pos = new FMChess();
            for (int[] m : net.moves) {
                int mv = FMGameNet.pickChess(pos, m[0], m[1], m[2]);
                if (mv < 0) {
                    break;
                }
                chHistory.add(pos);
                pos = pos.make(mv);
                lastFrom = m[0];
                lastTo = m[1];
            }
            ch = pos;
        }
        selected = -1;
        targets.clear();
        if (board != null) {
            board.invalidate();
        }
    }

    private void confirmResign() {
        if (net == null || getParentActivity() == null || over) {
            finishFragment();
            return;
        }
        AlertDialog.Builder b = new AlertDialog.Builder(getParentActivity());
        final boolean waiting = net.status == FMGameNet.ST_WAITING;
        b.setTitle(waiting ? tr("Taklifni bekor qilasizmi?", "Отменить приглашение?", "Cancel the invitation?")
                : tr("Taslim bo'lasizmi?", "Сдаться?", "Resign?"));
        b.setPositiveButton(tr("Ha", "Да", "Yes"), (d, w) -> {
            if (waiting) {
                FMGameNet.cancel(currentAccount, net);
            } else {
                FMGameNet.resign(currentAccount, net);
            }
            finishFragment(); // the game leaves the list; a new one can be started
        });
        b.setNegativeButton(tr("Yo'q", "Нет", "No"), null);
        showDialog(b.create());
    }

    private void updateStatus() {
        if (status == null) {
            return;
        }
        if (actionBtn != null && net != null) {
            boolean w = net.status == FMGameNet.ST_WAITING;
            actionBtn.setText(w ? tr("Taklifni bekor qilish", "Отменить приглашение", "Cancel invitation")
                    : tr("Taslim bo'lish", "Сдаться", "Resign"));
        }
        int r = result();
        if (r != 0) {
            if (r == 2) {
                status.setText(tr("Durang", "Ничья", "Draw"));
            } else if (mode == ONLINE) {
                status.setText(r == myColor ? tr("Siz yutdingiz!", "Вы победили!", "You won!") : tr("Do'stingiz yutdi", "Друг победил", "Your friend won"));
            } else if (mode == TWO_PLAYERS) {
                status.setText(r == 1 ? tr("Oq yutdi!", "Белые победили!", "White won!") : tr("Qora yutdi!", "Чёрные победили!", "Black won!"));
            } else if (r == 1) {
                status.setText(tr("Siz yutdingiz!", "Вы победили!", "You won!"));
            } else {
                status.setText(tr("Kompyuter yutdi", "Компьютер победил", "The computer won"));
            }
        } else if (mode == ONLINE) {
            if (net != null && net.status == FMGameNet.ST_WAITING) {
                status.setText(tr("Do'stingiz taklifni qabul qilishini kutyapmiz…", "Ждём, пока друг примет приглашение…", "Waiting for your friend to accept…"));
            } else if (turn() == myColor) {
                boolean chk = game == CHESS && ch.inCheck(ch.turn);
                status.setText((chk ? tr("Shoh ostida! ", "Шах! ", "Check! ") : "") + tr("Sizning yurishingiz", "Ваш ход", "Your move"));
            } else {
                status.setText(tr("Do'stingiz yuradi…", "Ходит друг…", "Your friend is moving…"));
            }
        } else if (thinking) {
            status.setText(tr("Kompyuter o'ylayapti…", "Компьютер думает…", "The computer is thinking…"));
        } else if (mode == TWO_PLAYERS) {
            boolean white = turn() == 1;
            String who = white ? tr("Oq", "Белые", "White") : tr("Qora", "Чёрные", "Black");
            boolean check = game == CHESS && ch.inCheck(ch.turn);
            status.setText((check ? tr("Shoh ostida! ", "Шах! ", "Check! ") : "") + who + tr(" yuradi", " ходят", " to move"));
        } else if (game == CHESS && ch.inCheck(ch.turn)) {
            status.setText(tr("Shoh ostida! Sizning yurishingiz", "Шах! Ваш ход", "Check! Your move"));
        } else {
            status.setText(tr("Sizning yurishingiz (oq)", "Ваш ход (белые)", "Your move (white)"));
        }
        markTurn();
    }

    private void afterMove() {
        hintFrom = hintTo = -1;
        selected = -1;
        targets.clear();
        board.invalidate();
        int r = result();
        updateStatus();
        if (r != 0) {
            if (over) {
                return;
            }
            over = true;
            if (net != null && net.status != FMGameNet.ST_ENDED) {
                net.status = FMGameNet.ST_ENDED;
                FMGameNet.save();
            }
            showEnd(r);
            return;
        }
        if (mode == VS_COMPUTER && turn() == -1) {
            computerMove();
        }
    }

    private void showEnd(int r) {
        if (getParentActivity() == null) {
            return;
        }
        if (mode == ONLINE) {
            AlertDialog.Builder ob = new AlertDialog.Builder(getParentActivity());
            ob.setTitle(r == 2 ? tr("Durang", "Ничья", "Draw") : r == myColor ? tr("Tabriklaymiz!", "Поздравляем!", "Congratulations!") : tr("O'yin tugadi", "Игра окончена", "Game over"));
            ob.setMessage(r == 2 ? tr("Hech kim yutmadi.", "Никто не выиграл.", "Nobody won.")
                    : r == myColor ? tr("Siz yutdingiz.", "Вы победили.", "You won.") : tr("Bu safar do'stingiz yutdi.", "В этот раз победил друг.", "Your friend won this time."));
            ob.setPositiveButton(tr("Yopish", "Закрыть", "Close"), null);
            showDialog(ob.create());
            return;
        }
        AlertDialog.Builder b = new AlertDialog.Builder(getParentActivity());
        b.setTitle(r == 2 ? tr("Durang", "Ничья", "Draw")
                : mode == TWO_PLAYERS || r == 1 ? tr("Tabriklaymiz!", "Поздравляем!", "Congratulations!") : tr("O'yin tugadi", "Игра окончена", "Game over"));
        b.setMessage(r == 2 ? tr("Hech kim yutmadi.", "Никто не выиграл.", "Nobody won.")
                : mode == TWO_PLAYERS ? (r == 1 ? tr("Oq donalar yutdi.", "Победили белые.", "White won.") : tr("Qora donalar yutdi.", "Победили чёрные.", "Black won."))
                : r == 1 ? tr("Siz yutdingiz.", "Вы победили.", "You won.")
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
                    board.slide(lastFrom, lastTo);
                } else if (game == CHESS && cm >= 0) {
                    chHistory.add(ch.copy());
                    lastFrom = FMChess.from(cm);
                    lastTo = FMChess.to(cm);
                    ch = ch.make(cm);
                    board.slide(lastFrom, lastTo);
                }
                afterMove();
            });
        }).start();
    }

    private void onSquareTapped(int sq) {
        if (thinking || over || (mode == VS_COMPUTER && turn() != 1)
                || (mode == ONLINE && (net == null || net.status != FMGameNet.ST_ACTIVE || turn() != myColor))) {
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
            if (mode == ONLINE) {
                FMGameNet.sendMove(currentAccount, net, from, to, 0);
            }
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
            if (mode == ONLINE) {
                FMGameNet.sendMove(currentAccount, net, from, to, FMChess.promo(chosen));
            }
        }
        lastFrom = from;
        lastTo = to;
        board.slide(from, to);
        afterMove();
    }

    // ------------------------------------------------------------------ the board

    private class BoardView extends View {

        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint label = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private ValueAnimator anim;
        private int animFrom = -1, animTo = -1;
        private float animT = 1f;

        BoardView(Context context) {
            super(context);
            text.setTextAlign(Paint.Align.CENTER);
            label.setTextAlign(Paint.Align.CENTER);
            label.setColor(0xCCF3E1C0);
            label.setTypeface(AndroidUtilities.bold());
        }

        /** The piece slides from one square to the other. */
        void slide(int from, int to) {
            if (anim != null) {
                anim.cancel();
            }
            animFrom = from;
            animTo = to;
            animT = 0f;
            anim = ValueAnimator.ofFloat(0f, 1f);
            anim.setDuration(220);
            anim.addUpdateListener(a -> {
                animT = (float) a.getAnimatedValue();
                invalidate();
            });
            anim.start();
        }

        @Override
        protected void onMeasure(int w, int h) {
            int size = MeasureSpec.getSize(w);
            setMeasuredDimension(size, size);
        }

        private float frame() {
            return getWidth() * 0.035f;
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            if (e.getAction() == MotionEvent.ACTION_UP) {
                float f = frame();
                float cell = (getWidth() - 2 * f) / 8f;
                int c = (int) ((e.getX() - f) / cell), r = (int) ((e.getY() - f) / cell);
                if (e.getX() >= f && e.getY() >= f && c >= 0 && c < 8 && r >= 0 && r < 8) {
                    int d = r * 8 + c;
                    onSquareTapped(flip ? 63 - d : d);
                }
            }
            return true;
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float W = getWidth();
            float f = frame();
            float cell = (W - 2 * f) / 8f;
            // wooden frame
            p.setStyle(Paint.Style.FILL);
            p.setColor(0xFF000000); // a see-through color left from before would also fade the gradients
            p.setShader(new LinearGradient(0, 0, W, W, 0xFF8A5A36, 0xFF4E2F1A, Shader.TileMode.CLAMP));
            rect.set(0, 0, W, W);
            canvas.drawRoundRect(rect, f * 1.2f, f * 1.2f, p);
            p.setShader(null);
            label.setTextSize(f * 0.62f);
            for (int i = 0; i < 8; i++) {
                String col = String.valueOf((char) (flip ? 'h' - i : 'a' + i));
                String row = String.valueOf(flip ? i + 1 : 8 - i);
                canvas.drawText(col, f + (i + .5f) * cell, W - f * 0.28f, label);
                canvas.drawText(row, f * 0.5f, f + (i + .5f) * cell + f * 0.2f, label);
            }
            // squares
            for (int r = 0; r < 8; r++) {
                for (int c = 0; c < 8; c++) {
                    int sq = flip ? 63 - (r * 8 + c) : r * 8 + c;
                    boolean darkSq = ((r + c) & 1) == 1;
                    float x = f + c * cell, y = f + r * cell;
                    p.setColor(0xFF000000);
                    p.setShader(new LinearGradient(x, y, x + cell, y + cell,
                            darkSq ? 0xFF8B5530 : 0xFFF3DDB5, darkSq ? 0xFF6A3E20 : 0xFFE5C894, Shader.TileMode.CLAMP));
                    canvas.drawRect(x, y, x + cell, y + cell, p);
                    p.setShader(null);
                    if (sq == lastFrom || sq == lastTo) {
                        p.setColor(0x55F6E36B);
                        canvas.drawRect(x, y, x + cell, y + cell, p);
                    }
                    if (sq == hintFrom || sq == hintTo) {
                        p.setColor(0xB02FBF71);
                        canvas.drawRect(x, y, x + cell, y + cell, p);
                    }
                    if (sq == selected) {
                        p.setColor(0x992F80ED);
                        canvas.drawRect(x, y, x + cell, y + cell, p);
                    }
                }
            }
            // pieces (the sliding one is drawn last, on top)
            for (int s = 0; s < 64; s++) {
                int piece = game == CHECKERS ? ck.b[s] : ch.b[s];
                if (piece == 0 || (animT < 1f && s == animTo)) {
                    continue;
                }
                int d = flip ? 63 - s : s;
                drawPiece(canvas, f + (d % 8 + .5f) * cell, f + (d / 8 + .5f) * cell, piece, cell);
            }
            if (animT < 1f && animTo >= 0) {
                int piece = game == CHECKERS ? ck.b[animTo] : ch.b[animTo];
                if (piece != 0) {
                    int da = flip ? 63 - animFrom : animFrom, db = flip ? 63 - animTo : animTo;
                    float fx = f + (da % 8 + .5f) * cell, fy = f + (da / 8 + .5f) * cell;
                    float tx = f + (db % 8 + .5f) * cell, ty = f + (db / 8 + .5f) * cell;
                    float t = 1f - (1f - animT) * (1f - animT);
                    drawPiece(canvas, fx + (tx - fx) * t, fy + (ty - fy) * t, piece, cell);
                }
            }
            // possible moves
            for (int s : targets) {
                int ds = flip ? 63 - s : s;
                float cx = f + (ds % 8 + .5f) * cell, cy = f + (ds / 8 + .5f) * cell;
                int occupied = game == CHECKERS ? ck.b[s] : ch.b[s];
                if (occupied != 0) {
                    p.setStyle(Paint.Style.STROKE);
                    p.setStrokeWidth(cell * .07f);
                    p.setColor(0xDD2F80ED);
                    canvas.drawCircle(cx, cy, cell * .46f, p);
                    p.setStyle(Paint.Style.FILL);
                } else {
                    p.setStyle(Paint.Style.FILL);
                    p.setColor(0xBB2FC47A);
                    canvas.drawCircle(cx, cy, cell * .15f, p);
                }
            }
        }

        private void drawPiece(Canvas canvas, float cx, float cy, int piece, float cell) {
            boolean white = piece > 0;
            if (game == CHECKERS) {
                float rad = cell * .39f;
                p.setStyle(Paint.Style.FILL);
                p.setShader(null);
                p.setColor(0x55000000);
                canvas.drawCircle(cx + cell * .02f, cy + cell * .06f, rad, p);
                p.setColor(0xFF000000);
                p.setShader(new RadialGradient(cx - rad * .35f, cy - rad * .4f, rad * 1.5f,
                        white ? new int[]{0xFFFFFFFF, 0xFFF1E6CF, 0xFFC9B48E} : new int[]{0xFF7A5646, 0xFF3A261C, 0xFF140B07},
                        new float[]{0f, .55f, 1f}, Shader.TileMode.CLAMP));
                canvas.drawCircle(cx, cy, rad, p);
                p.setShader(null);
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(cell * .035f);
                p.setColor(white ? 0xFFB9A27C : 0xFF000000);
                canvas.drawCircle(cx, cy, rad, p);
                p.setColor(white ? 0x66B9A27C : 0x66000000);
                canvas.drawCircle(cx, cy, rad * .66f, p);
                if (Math.abs(piece) == 2) {
                    p.setStyle(Paint.Style.FILL);
                    p.setColor(0xFF000000);
                    p.setShader(new RadialGradient(cx - rad * .1f, cy - rad * .12f, rad * .5f,
                            new int[]{0xFFFFE9A0, 0xFFE0A21A}, null, Shader.TileMode.CLAMP));
                    canvas.drawCircle(cx, cy, rad * .38f, p);
                    p.setShader(null);
                    text.setStyle(Paint.Style.FILL);
                    text.setColor(0xFF7A5200);
                    text.setTextSize(rad * .62f);
                    text.setTypeface(AndroidUtilities.bold());
                    canvas.drawText("\u265B", cx, cy - (text.descent() + text.ascent()) / 2, text);
                }
            } else {
                String glyph = "\u265F\u265E\u265D\u265C\u265B\u265A".substring(Math.abs(piece) - 1, Math.abs(piece)) + "\uFE0E";
                text.setTextSize(cell * .86f);
                text.setTypeface(Typeface.DEFAULT);
                float y = cy - (text.descent() + text.ascent()) / 2;
                text.setStyle(Paint.Style.FILL);
                text.setColor(0x44000000);
                canvas.drawText(glyph, cx + cell * .02f, y + cell * .035f, text);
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

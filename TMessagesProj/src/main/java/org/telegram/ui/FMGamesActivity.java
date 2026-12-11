package org.telegram.ui;

import static org.telegram.messenger.AndroidUtilities.dp;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.R;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;

/** "O'yinlar": pick shashka or chess and a level from 1 to 5. Everything works offline. */
public class FMGamesActivity extends BaseFragment {

    private int level = 2;
    private LinearLayout onlineBox;

    @Override
    public void onResume() {
        super.onResume();
        fillOnline();
    }

    private void pickFriend(final int game) {
        Bundle args = new Bundle();
        args.putBoolean("onlyUsers", true);
        args.putBoolean("destroyAfterSelect", true);
        args.putBoolean("returnAsResult", true);
        args.putBoolean("allowSelf", false);
        ContactsActivity c = new ContactsActivity(args);
        c.setDelegate((user, param, activity) -> {
            FMGameNet.Game g = FMGameNet.invite(currentAccount, user, game);
            if (g == null) {
                android.widget.Toast.makeText(getParentActivity(), FMGameNet.hasOpen()
                        ? tr("Avval joriy o'yinni tugating yoki taklifni bekor qiling", "Сначала закончите текущую игру или отмените приглашение", "Finish the current game or cancel the invitation first")
                        : tr("Bu odamga taklif yuborib bo'lmaydi", "Нельзя пригласить этого человека", "Can't invite this person"), android.widget.Toast.LENGTH_LONG).show();
                return;
            }
            presentFragment(new FMGameActivity(g.id), true);
        });
        presentFragment(c);
    }

    /** the list of games with friends: invitations, waiting and running games */
    private void fillOnline() {
        if (onlineBox == null || getParentActivity() == null) {
            return;
        }
        onlineBox.removeAllViews();
        boolean any = false;
        for (final FMGameNet.Game g : FMGameNet.list()) {
            if (g.status == FMGameNet.ST_ENDED) {
                continue;
            }
            if (!any) {
                any = true;
                TextView h = new TextView(getParentActivity());
                h.setText(tr("Do'stlar bilan o'yinlar", "Игры с друзьями", "Games with friends"));
                h.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15);
                h.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText));
                h.setPadding(0, 0, 0, dp(6));
                onlineBox.addView(h);
            }
            String what = g.type == FMGameActivity.CHECKERS ? tr("Shashka", "Шашки", "Checkers") : tr("Shaxmat", "Шахматы", "Chess");
            String st = g.status == FMGameNet.ST_WAITING ? tr("javob kutilyapti", "ждём ответ", "waiting for answer")
                    : g.status == FMGameNet.ST_INVITED ? tr("taklif qildi — qabul qiling", "приглашает — примите", "invited you — accept")
                    : g.turnColor() == g.color ? tr("sizning yurishingiz", "ваш ход", "your move") : tr("do'st yuradi", "ходит друг", "friend's move");
            TextView row = new TextView(getParentActivity());
            row.setText(what + " · " + g.oppName + "\n" + st);
            row.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 16);
            row.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText));
            row.setPadding(dp(14), dp(10), dp(14), dp(10));
            GradientDrawable gd = new GradientDrawable();
            gd.setCornerRadius(dp(12));
            gd.setColor(0x142F80ED);
            row.setBackground(gd);
            row.setOnClickListener(v -> {
                if (g.status == FMGameNet.ST_INVITED) {
                    FMGameNet.showInvite(currentAccount, g);
                } else {
                    presentFragment(new FMGameActivity(g.id));
                }
            });
            row.setOnLongClickListener(v -> {
                org.telegram.ui.ActionBar.AlertDialog.Builder b = new org.telegram.ui.ActionBar.AlertDialog.Builder(getParentActivity());
                b.setTitle(tr("O'yinni o'chirish?", "Удалить игру?", "Delete this game?"));
                b.setPositiveButton(tr("O'chirish", "Удалить", "Delete"), (d, w) -> {
                    FMGameNet.remove(g.id);
                    fillOnline();
                });
                b.setNegativeButton(tr("Bekor", "Отмена", "Cancel"), null);
                showDialog(b.create());
                return true;
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = dp(8);
            onlineBox.addView(row, lp);
        }
        if (any) {
            View sp = new View(getParentActivity());
            onlineBox.addView(sp, new LinearLayout.LayoutParams(1, dp(10)));
        }
    }
    private final TextView[] chips = new TextView[5];

    private static String tr(String uz, String ru, String en) {
        return TaqvimYordamchi.tr(uz, ru, en);
    }

    @Override
    public View createView(Context context) {
        actionBar.setBackButtonImage(R.drawable.ic_ab_back);
        actionBar.setAllowOverlayTitle(false);
        actionBar.setTitle(tr("O'yinlar", "Игры", "Games"));
        actionBar.setActionBarMenuOnItemClick(new ActionBar.ActionBarMenuOnItemClick() {
            @Override
            public void onItemClick(int id) {
                if (id == -1) {
                    finishFragment();
                }
            }
        });

        FrameLayout root = new FrameLayout(context);
        root.setBackgroundColor(Theme.getColor(Theme.key_windowBackgroundWhite));
        ScrollView scroll = new ScrollView(context);
        LinearLayout list = new LinearLayout(context);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(dp(16), dp(16), dp(16), dp(24));
        scroll.addView(list, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scroll, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        onlineBox = new LinearLayout(context);
        onlineBox.setOrientation(LinearLayout.VERTICAL);
        list.addView(onlineBox, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        fillOnline();

        TextView lv = new TextView(context);
        lv.setText(tr("Qiyinlik darajasi", "Уровень сложности", "Difficulty level"));
        lv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15);
        lv.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText));
        list.addView(lv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < 5; i++) {
            final int l = i + 1;
            TextView c = new TextView(context);
            c.setText(String.valueOf(l));
            c.setGravity(Gravity.CENTER);
            c.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 18);
            c.setTypeface(AndroidUtilities.bold());
            c.setOnClickListener(v -> {
                level = l;
                paintChips();
            });
            chips[i] = c;
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(48), 1f);
            lp.topMargin = dp(8);
            lp.leftMargin = i == 0 ? 0 : dp(6);
            row.addView(c, lp);
        }
        list.addView(row, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView hint = new TextView(context);
        hint.setText(tr("1 – juda oson, 5 – juda qiyin", "1 – очень легко, 5 – очень сложно", "1 is very easy, 5 is very hard"));
        hint.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        hint.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText));
        hint.setPadding(0, dp(6), 0, dp(18));
        list.addView(hint);
        paintChips();

        list.addView(card(context, tr("Shashka", "Шашки", "Checkers"),
                tr("8×8 taxta, majburiy urish, damka", "Доска 8×8, обязательный бой, дамка", "8×8 board, compulsory capture, kings"),
                0xFF8E5BC4, FMGameActivity.CHECKERS));
        list.addView(card(context, tr("Shaxmat", "Шахматы", "Chess"),
                tr("To'liq qoidalar: rokirovka, mat, pat", "Все правила: рокировка, мат, пат", "Full rules: castling, mate, stalemate"),
                0xFF1F8A70, FMGameActivity.CHESS));

        TextView note = new TextView(context);
        note.setText(tr("Kompyuter bilan o'ynash uchun internet kerak emas. Do'st bilan o'ynash uchun ikkalangizda ham FastMessenger bo'lishi kerak; do'stingiz kontaktlaringizda bo'lsin.",
                "С компьютером интернет не нужен. Для игры с другом FastMessenger должен быть у обоих; друг должен быть в ваших контактах.",
                "No internet needed against the computer. To play with a friend you both need FastMessenger, and your friend must be in your contacts."));
        note.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13);
        note.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText));
        note.setPadding(0, dp(14), 0, 0);
        list.addView(note);

        fragmentView = root;
        return fragmentView;
    }

    private void paintChips() {
        for (int i = 0; i < 5; i++) {
            boolean on = level == i + 1;
            GradientDrawable g = new GradientDrawable();
            g.setCornerRadius(dp(12));
            g.setColor(on ? 0xFF2F80ED : 0x142F80ED);
            chips[i].setBackground(g);
            chips[i].setTextColor(on ? 0xFFFFFFFF : 0xFF2F80ED);
        }
    }

    private View card(Context context, String title, String sub, int color, final int game) {
        LinearLayout c = new LinearLayout(context);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(dp(18), dp(16), dp(18), dp(16));
        GradientDrawable g = new GradientDrawable();
        g.setCornerRadius(dp(16));
        g.setColor(color);
        c.setBackground(g);
        TextView t = new TextView(context);
        t.setText(title);
        t.setTextColor(0xFFFFFFFF);
        t.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 22);
        t.setTypeface(AndroidUtilities.bold());
        c.addView(t);
        TextView s = new TextView(context);
        s.setText(sub);
        s.setTextColor(0xE6FFFFFF);
        s.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
        s.setPadding(0, dp(4), 0, 0);
        c.addView(s);
        c.setOnClickListener(v -> {
            if (getParentActivity() == null) {
                return;
            }
            org.telegram.ui.ActionBar.AlertDialog.Builder b = new org.telegram.ui.ActionBar.AlertDialog.Builder(getParentActivity());
            b.setTitle(tr("Kim bilan o'ynaymiz?", "С кем играем?", "Who do you play with?"));
            b.setItems(new CharSequence[]{
                    tr("Kompyuter bilan (daraja " + level + ")", "С компьютером (уровень " + level + ")", "Computer (level " + level + ")"),
                    tr("Do'st bilan, bir telefonda", "С другом, на одном телефоне", "With a friend, one phone"),
                    tr("Telegramdagi do'stga taklif", "Пригласить друга в Telegram", "Invite a Telegram friend")
            }, (d, which) -> {
                if (which == 2) {
                    if (FMGameNet.hasOpen()) {
                        android.widget.Toast.makeText(getParentActivity(),
                                tr("Avval joriy o'yinni tugating yoki taklifni bekor qiling", "Сначала закончите текущую игру или отмените приглашение", "Finish the current game or cancel the invitation first"),
                                android.widget.Toast.LENGTH_LONG).show();
                        return;
                    }
                    pickFriend(game);
                } else {
                    presentFragment(new FMGameActivity(game, level, which == 0 ? FMGameActivity.VS_COMPUTER : FMGameActivity.TWO_PLAYERS));
                }
            });
            showDialog(b.create());
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(12);
        c.setLayoutParams(lp);
        return c;
    }
}

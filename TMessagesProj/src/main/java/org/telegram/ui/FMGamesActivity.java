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
                    tr("Do'st bilan, bir telefonda", "С другом, на одном телефоне", "With a friend, one phone")
            }, (d, which) -> {
                presentFragment(new FMGameActivity(game, level, which == 0 ? FMGameActivity.VS_COMPUTER : FMGameActivity.TWO_PLAYERS));
            });
            showDialog(b.create());
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(12);
        c.setLayoutParams(lp);
        return c;
    }
}

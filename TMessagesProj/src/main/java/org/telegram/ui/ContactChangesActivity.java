package org.telegram.ui;

import static org.telegram.messenger.AndroidUtilities.dp;

import android.content.Context;
import android.os.Bundle;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.R;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.ActionBarMenu;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.AvatarDrawable;
import org.telegram.ui.Components.BackupImageView;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** "Kontakt o'zgarishlari": list of profile picture, username and phone changes of the contacts. */
public class ContactChangesActivity extends BaseFragment {

    private static final int CLEAR_ID = 1;

    private LinearLayout list;
    private TextView empty;

    private static String tr(String uz, String ru, String en) {
        return TaqvimYordamchi.tr(uz, ru, en);
    }

    @Override
    public View createView(Context context) {
        actionBar.setBackButtonImage(R.drawable.ic_ab_back);
        actionBar.setAllowOverlayTitle(false);
        actionBar.setTitle(tr("Kontakt o'zgarishlari", "Изменения контактов", "Contact changes"));
        actionBar.setActionBarMenuOnItemClick(new ActionBar.ActionBarMenuOnItemClick() {
            @Override
            public void onItemClick(int id) {
                if (id == -1) {
                    finishFragment();
                } else if (id == CLEAR_ID) {
                    confirmClear();
                }
            }
        });
        ActionBarMenu menu = actionBar.createMenu();
        menu.addItem(CLEAR_ID, R.drawable.msg_delete);

        FrameLayout root = new FrameLayout(context);
        root.setBackgroundColor(Theme.getColor(Theme.key_windowBackgroundWhite));

        ScrollView scroll = new ScrollView(context);
        list = new LinearLayout(context);
        list.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(list, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scroll, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        empty = new TextView(context);
        empty.setText(tr("Hali o'zgarish yo'q.\nKontaktlaringiz profil rasmi, username yoki raqamini o'zgartirsa, shu yerda ko'rinadi.",
                "Пока изменений нет.\nКогда контакты сменят фото профиля, username или номер, это появится здесь.",
                "No changes yet.\nWhen your contacts change their profile picture, username or number, it will show up here."));
        empty.setGravity(Gravity.CENTER);
        empty.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15);
        empty.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText));
        empty.setPadding(dp(32), 0, dp(32), 0);
        root.addView(empty, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        fragmentView = root;
        fill(context);
        ContactChanges.markSeen();
        return root;
    }

    private void fill(Context context) {
        list.removeAllViews();
        List<ContactChanges.Entry> items = ContactChanges.load();
        empty.setVisibility(items.isEmpty() ? View.VISIBLE : View.GONE);
        Locale locale = LocaleController.getInstance().getCurrentLocale();
        SimpleDateFormat format = new SimpleDateFormat("d MMM, HH:mm", locale);
        for (ContactChanges.Entry e : items) {
            list.addView(row(context, e, format), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(66)));
        }
    }

    private String describe(ContactChanges.Entry e) {
        switch (e.type) {
            case ContactChanges.PHOTO:
                return e.newValue.isEmpty()
                        ? tr("profil rasmini olib tashladi", "удалил(а) фото профиля", "removed the profile picture")
                        : tr("yangi profil rasmi qo'ydi", "поставил(а) новое фото профиля", "set a new profile picture");
            case ContactChanges.USERNAME: {
                String o = e.oldValue.isEmpty() ? tr("yo'q", "нет", "none") : "@" + e.oldValue;
                String n = e.newValue.isEmpty() ? tr("yo'q", "нет", "none") : "@" + e.newValue;
                return tr("username: ", "username: ", "username: ") + o + " → " + n;
            }
            default:
                return tr("raqamini o'zgartirdi: ", "сменил(а) номер: ", "changed the number: ") + "+" + e.oldValue + " → +" + e.newValue;
        }
    }

    private View row(Context context, final ContactChanges.Entry e, SimpleDateFormat format) {
        FrameLayout row = new FrameLayout(context);
        row.setBackground(Theme.getSelectorDrawable(false));

        BackupImageView avatar = new BackupImageView(context);
        avatar.setRoundRadius(dp(22));
        TLRPC.User user = getMessagesController().getUser(e.userId);
        AvatarDrawable drawable = new AvatarDrawable();
        if (user != null) {
            drawable.setInfo(currentAccount, user);
            avatar.setForUserOrChat(user, drawable);
        }
        FrameLayout.LayoutParams alp = new FrameLayout.LayoutParams(dp(44), dp(44), Gravity.LEFT | Gravity.CENTER_VERTICAL);
        alp.leftMargin = dp(14);
        row.addView(avatar, alp);

        LinearLayout texts = new LinearLayout(context);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setGravity(Gravity.CENTER_VERTICAL);
        TextView name = new TextView(context);
        name.setText(e.name.isEmpty() && user != null ? org.telegram.messenger.UserObject.getUserName(user) : e.name);
        name.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 16);
        name.setTypeface(AndroidUtilities.bold());
        name.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText));
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.END);
        texts.addView(name);
        TextView what = new TextView(context);
        what.setText(describe(e));
        what.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
        what.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText));
        what.setMaxLines(2);
        what.setEllipsize(TextUtils.TruncateAt.END);
        texts.addView(what);
        TextView time = new TextView(context);
        time.setText(format.format(new Date(e.time)));
        time.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12);
        time.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText));
        texts.addView(time);
        FrameLayout.LayoutParams tlp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER_VERTICAL);
        tlp.leftMargin = dp(70);
        tlp.rightMargin = dp(14);
        row.addView(texts, tlp);

        row.setOnClickListener(v -> {
            Bundle args = new Bundle();
            args.putLong("user_id", e.userId);
            presentFragment(new ProfileActivity(args));
        });
        return row;
    }

    private void confirmClear() {
        if (getParentActivity() == null) {
            return;
        }
        AlertDialog.Builder builder = new AlertDialog.Builder(getParentActivity());
        builder.setTitle(tr("Ro'yxatni tozalash", "Очистить список", "Clear the list"));
        builder.setMessage(tr("Barcha yozilgan o'zgarishlar o'chiriladi.", "Все записанные изменения будут удалены.", "All recorded changes will be deleted."));
        builder.setPositiveButton(tr("O'chirish", "Удалить", "Delete"), (dialog, which) -> {
            ContactChanges.clear();
            if (fragmentView != null && list != null) {
                fill(fragmentView.getContext());
            }
        });
        builder.setNegativeButton(tr("Bekor qilish", "Отмена", "Cancel"), null);
        showDialog(builder.create());
    }
}

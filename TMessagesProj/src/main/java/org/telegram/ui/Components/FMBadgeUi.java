package org.telegram.ui.Components;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.google.android.gms.ads.rewarded.RewardedAd;

import org.telegram.messenger.AdMobHelper;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.NotificationCenter;
import org.telegram.messenger.UserConfig;
import org.telegram.tgnet.ConnectionsManager;
import org.telegram.tgnet.TLRPC;
import org.telegram.tgnet.tl.TL_account;
import org.telegram.ui.ActionBar.AlertDialog;

import java.util.Locale;

/** The screens of the FastMessenger badge: picker, warning before the ad, one-time news. */
public class FMBadgeUi {

    private static final long DAY_MS = 12L * 60L * 60L * 1000L;

    private static SharedPreferences prefs() {
        return ApplicationLoader.applicationContext.getSharedPreferences("fm_badge", Context.MODE_PRIVATE);
    }

    private static String t(String uz, String ru, String en) {
        String lang = Locale.getDefault().getLanguage();
        try {
            lang = org.telegram.messenger.LocaleController.getInstance().getCurrentLocale().getLanguage();
        } catch (Throwable ignore) {
        }
        if ("ru".equals(lang)) {
            return ru;
        }
        if ("uz".equals(lang)) {
            return uz;
        }
        return en;
    }

    private static void toast(String s) {
        Toast.makeText(ApplicationLoader.applicationContext, s, Toast.LENGTH_LONG).show();
    }

    private static String hoursText(long ms) {
        long h = Math.max(1, (ms + 3599999L) / 3600000L);
        return String.valueOf(h);
    }

    // ------------------------------------------------------------------ news (shown once after the update)

    public static void maybeAnnounce(final Activity activity) {
        try {
            if (activity == null || activity.isFinishing()) {
                return;
            }
            SharedPreferences p = prefs();
            if (p.getBoolean("announced_v1", false) || UserConfig.getInstance(UserConfig.selectedAccount).getCurrentUser() == null) {
                return;
            }
            p.edit().putBoolean("announced_v1", true).apply();
            AndroidUtilities.runOnUIThread(() -> {
                if (activity.isFinishing()) {
                    return;
                }
                AlertDialog.Builder b = new AlertDialog.Builder(activity);
                b.setTitle(t("Yangi: profil belgilari", "Новое: значки профиля", "New: profile badges"));
                b.setMessage(t(
                        "Ismingiz yonida harakatlanuvchi belgi qo'ying. Uni FastMessenger ishlatadigan hamma ko'radi.\n\nSozlamalar → FastMessenger → Profil belgisi.",
                        "Поставьте анимированный значок рядом с именем. Его видят все, кто пользуется FastMessenger.\n\nНастройки → FastMessenger → Значок профиля.",
                        "Put an animated badge next to your name. Everyone who uses FastMessenger can see it.\n\nSettings → FastMessenger → Profile badge."));
                b.setPositiveButton(t("Ko'rish", "Открыть", "Open"), (d, w) -> showPicker(activity));
                b.setNegativeButton(t("Keyinroq", "Позже", "Later"), null);
                b.create().show();
            }, 2500);
        } catch (Throwable ignore) {
        }
    }

    // ------------------------------------------------------------------ picker

    private static int selected;

    public static void showPicker(final Activity activity) {
        if (activity == null) {
            return;
        }
        final int account = UserConfig.selectedAccount;
        final TLRPC.User me = UserConfig.getInstance(account).getCurrentUser();
        if (me == null) {
            return;
        }
        final long[] act = FMBadge.active(me);
        selected = act != null ? (int) act[0] : 0;

        final int cell = AndroidUtilities.dp(56);
        final int perRow = 5;
        final View[] boxes = new View[FMBadge.MAX_ID + 1];

        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(AndroidUtilities.dp(14), AndroidUtilities.dp(4), AndroidUtilities.dp(14), 0);

        TextView info = new TextView(activity);
        info.setTextSize(14);
        info.setTextColor(Color.parseColor("#7f8791"));
        String status;
        if (act != null) {
            status = t("Hozirgi belgi yana " + hoursText(act[1] - System.currentTimeMillis()) + " soat turadi.",
                    "Текущий значок продержится ещё " + hoursText(act[1] - System.currentTimeMillis()) + " ч.",
                    "Your badge stays for " + hoursText(act[1] - System.currentTimeMillis()) + " more hours.");
        } else {
            status = t("Belgi qo'yish uchun bir marta reklama ko'rasiz, belgi 12 soat turadi.",
                    "Чтобы поставить значок, посмотрите одну рекламу. Значок продержится 12 часов.",
                    "Watch one ad to set a badge. It stays for 12 hours.");
        }
        info.setText(status);
        info.setPadding(0, 0, 0, AndroidUtilities.dp(8));
        root.addView(info, new LinearLayout.LayoutParams(-1, -2));

        ScrollView scroll = new ScrollView(activity);
        LinearLayout grid = new LinearLayout(activity);
        grid.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(grid, new FrameLayout.LayoutParams(-1, -2));
        int rows = (FMBadge.MAX_ID + perRow - 1) / perRow;
        for (int r = 0; r < rows; r++) {
            LinearLayout row = new LinearLayout(activity);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_HORIZONTAL);
            for (int c = 0; c < perRow; c++) {
                final int id = r * perRow + c + 1;
                if (id > FMBadge.MAX_ID) {
                    break;
                }
                FrameLayout box = new FrameLayout(activity);
                ImageView iv = new ImageView(activity);
                FMBadge.BadgeDrawable d = new FMBadge.BadgeDrawable(id, null, false);
                d.setSize(cell);
                iv.setImageDrawable(d);
                iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
                int pad = AndroidUtilities.dp(5);
                iv.setPadding(pad, pad, pad, pad);
                box.addView(iv, new FrameLayout.LayoutParams(-1, -1));
                box.setOnClickListener(v -> {
                    selected = id;
                    for (int k = 1; k < boxes.length; k++) {
                        if (boxes[k] != null) {
                            boxes[k].setBackground(k == selected ? frame() : null);
                        }
                    }
                });
                if (id == selected) {
                    box.setBackground(frame());
                }
                boxes[id] = box;
                row.addView(box, new LinearLayout.LayoutParams(AndroidUtilities.dp(62), AndroidUtilities.dp(62)));
            }
            grid.addView(row, new LinearLayout.LayoutParams(-1, -2));
        }
        int maxH = (int) (AndroidUtilities.displaySize.y * 0.45f);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, maxH));

        AlertDialog.Builder b = new AlertDialog.Builder(activity);
        b.setTitle(t("Profil belgisi", "Значок профиля", "Profile badge"));
        b.setView(root);
        b.setPositiveButton(t("Qo'yish", "Поставить", "Set"), (d, w) -> onSet(activity, account));
        b.setNegativeButton(t("Yopish", "Закрыть", "Close"), null);
        if (act != null) {
            b.setNeutralButton(t("Olib tashlash", "Убрать", "Remove"), (d, w) -> apply(account, 0, 0, () -> toast(t("Belgi olib tashlandi", "Значок убран", "Badge removed"))));
        }
        b.create().show();
    }

    private static GradientDrawable frame() {
        GradientDrawable g = new GradientDrawable();
        g.setCornerRadius(AndroidUtilities.dp(14));
        g.setColor(0x222F80ED);
        g.setStroke(AndroidUtilities.dp(2), 0xFF2F80ED);
        return g;
    }

    // ------------------------------------------------------------------ set

    private static void onSet(final Activity activity, final int account) {
        if (selected < 1) {
            toast(t("Avval belgini tanlang", "Сначала выберите значок", "Choose a badge first"));
            return;
        }
        final int id = selected;
        TLRPC.User me = UserConfig.getInstance(account).getCurrentUser();
        long[] act = FMBadge.active(me);
        if (act == null) {
            // the name was edited in Telegram and the code was lost, but the paid 12 hours may still be running
            long until = prefs().getLong("pass_until", 0);
            if (until > System.currentTimeMillis()) {
                act = new long[]{0, until};
            }
        }
        if (act != null) {
            // the 12 hours are already paid: changing the picture does not need a new ad
            apply(account, id, act[1], () -> toast(t("Belgi almashtirildi", "Значок заменён", "Badge changed")));
            return;
        }
        long last = prefs().getLong("last_ad", 0);
        long wait = last + DAY_MS - System.currentTimeMillis();
        if (wait > 0) {
            toast(t("Yaqinda reklama ko'rgansiz. Keyingi belgi " + hoursText(wait) + " soatdan keyin.",
                    "Вы недавно смотрели рекламу. Следующий значок через " + hoursText(wait) + " ч.",
                    "You watched an ad recently. Next badge in " + hoursText(wait) + " h."));
            return;
        }
        AlertDialog.Builder b = new AlertDialog.Builder(activity);
        b.setTitle(t("Belgi qo'yish", "Поставить значок", "Set the badge"));
        b.setMessage(t(
                "Belgini qo'yish uchun bir marta reklama ko'rasiz. Belgi 12 soat turadi, keyin o'zi o'chadi. Uni faqat FastMessenger ishlatadiganlar ko'radi. Davom etamizmi?",
                "Чтобы поставить значок, вы посмотрите одну рекламу. Значок будет виден 12 часов, затем исчезнет сам. Его видят только пользователи FastMessenger. Продолжить?",
                "You will watch one ad to set the badge. It stays for 12 hours and then disappears by itself. Only FastMessenger users can see it. Continue?"));
        b.setPositiveButton(t("Reklamani ko'rish", "Смотреть рекламу", "Watch the ad"), (d, w) -> watchAd(activity, account, id));
        b.setNegativeButton(t("Bekor qilish", "Отмена", "Cancel"), null);
        b.create().show();
    }

    private static void watchAd(final Activity activity, final int account, final int id) {
        AdMobHelper.loadRewarded(activity, new AdMobHelper.RewardedCallback() {
            @Override
            public void onLoaded(RewardedAd ad) {
                AdMobHelper.showRewarded(activity, ad, () -> {
                    prefs().edit().putLong("last_ad", System.currentTimeMillis()).putLong("pass_until", System.currentTimeMillis() + FMBadge.PASS_MS).apply();
                    // the ad screen is still closing: wait a moment
                    AndroidUtilities.runOnUIThread(() -> apply(account, id, System.currentTimeMillis() + FMBadge.PASS_MS,
                            () -> toast(t("Belgi qo'yildi, 12 soat turadi", "Значок поставлен на 12 часов", "Badge set for 12 hours"))), 250);
                });
            }

            @Override
            public void onFailed() {
                toast(t("Reklama yuklanmadi. Birozdan keyin qayta urinib ko'ring.",
                        "Реклама не загрузилась. Попробуйте чуть позже.",
                        "The ad could not load. Please try again in a moment."));
            }
        });
    }

    // ------------------------------------------------------------------ write the code into the name

    /** id = 0 removes the badge. Only the owner's own tap leads here; the app never edits a name by itself. */
    public static void apply(final int account, final int id, final long expiryMs, final Runnable done) {
        final TLRPC.User cur = UserConfig.getInstance(account).getCurrentUser();
        if (cur == null) {
            return;
        }
        TLRPC.UserFull uf = MessagesController.getInstance(account).getUserFull(cur.id);
        if (uf == null) {
            // the bio is needed so that saved contacts can see the badge too
            MessagesController.getInstance(account).loadFullUser(cur, 0, true, full -> applyInner(account, id, expiryMs, done, full));
            return;
        }
        applyInner(account, id, expiryMs, done, uf);
    }

    private static void applyInner(final int account, int id, long expiryMs, final Runnable done, TLRPC.UserFull uf) {
        final TLRPC.User cur = UserConfig.getInstance(account).getCurrentUser();
        if (cur == null) {
            return;
        }
        String first = FMBadge.strip(cur.first_name);
        String last = FMBadge.strip(cur.last_name);
        if (id > 0) {
            // the code goes to the last name (most people write their whole name in the first name);
            // if the last name has no room for it, it goes to the first name
            String mk = FMBadge.marker(id, expiryMs);
            if (last.length() + mk.length() <= 64) {
                last = last + mk;
            } else {
                first = first + mk;
            }
        }
        if (first.length() > 64) {
            toast(t("Ismingiz juda uzun, belgi sig'madi. Ismni qisqartiring.",
                    "Имя слишком длинное, значок не поместился. Сократите имя.",
                    "Your first name is too long for the badge. Please shorten it."));
            return;
        }
        final TL_account.updateProfile req = new TL_account.updateProfile();
        req.flags = 3;
        req.first_name = first;
        req.last_name = last;
        if (uf != null) {
            // an empty bio comes from Telegram as null; it is still a bio that can carry the code
            String about = FMBadge.strip(uf.about == null ? "" : uf.about);
            if (id > 0) {
                // Telegram's server trims invisible characters at the start and the end of a bio, so the code
                // goes after the first visible character (a short dot is used when the bio is empty)
                if (about.trim().length() == 0) {
                    about = "\u00B7";
                }
                about = about.substring(0, 1) + FMBadge.marker(id, expiryMs) + about.substring(1);
            }
            if (about.length() <= MessagesController.getInstance(account).getAboutLimit()) {
                req.flags |= 4;
                req.about = about;
                uf.about = about;
            } else if (id > 0) {
                toast(t("Belgi qo'yildi, lekin bio'ingiz uzun. Kontaktga saqlaganlar ko'rishi uchun bio'ni 36 belgigacha qisqartiring.",
                        "Значок установлен, но ваше «О себе» слишком длинное. Чтобы значок видели те, у кого вы в контактах, сократите его до 36 символов.",
                        "Badge set, but your bio is too long. Shorten it to 36 characters so people who saved you as a contact can see the badge."));
            }
        }
        cur.first_name = first;
        cur.last_name = last;
        TLRPC.User user = MessagesController.getInstance(account).getUser(UserConfig.getInstance(account).getClientUserId());
        if (user != null) {
            user.first_name = first;
            user.last_name = last;
        }
        UserConfig.getInstance(account).saveConfig(true);
        NotificationCenter.getInstance(account).postNotificationName(NotificationCenter.mainUserInfoChanged);
        NotificationCenter.getInstance(account).postNotificationName(NotificationCenter.updateInterfaces, MessagesController.UPDATE_MASK_NAME);
        ConnectionsManager.getInstance(account).sendRequest(req, (response, error) -> AndroidUtilities.runOnUIThread(() -> {
            if (error != null) {
                toast(t("Belgi saqlanmadi. Internetni tekshirib, qayta urinib ko'ring.",
                        "Не удалось сохранить значок. Проверьте интернет и попробуйте снова.",
                        "The badge could not be saved. Check the internet and try again."));
            } else if (done != null) {
                done.run();
            }
        }));
    }
}

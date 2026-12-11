package org.telegram.ui;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.net.Uri;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.FileLog;
import org.telegram.ui.ActionBar.AlertDialog;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * "A new version is out" notice. It reads one number from the file LATEST_VERSION.txt in the public repository
 * and compares it with the installed version. The button only opens the app page in Play Market.
 * Nothing is downloaded or installed by the app itself.
 */
public final class FMUpdate {

    private static final String URL_TEXT = "https://raw.githubusercontent.com/lochinforex-dev/Telegramini/master/LATEST_VERSION.txt";
    private static final long EVERY = 6L * 60 * 60 * 1000;
    private static boolean running;

    private FMUpdate() {
    }

    private static String tr(String uz, String ru, String en) {
        return TaqvimYordamchi.tr(uz, ru, en);
    }

    private static SharedPreferences prefs() {
        return ApplicationLoader.applicationContext.getSharedPreferences("fm_update", Context.MODE_PRIVATE);
    }

    /** Call when the chat list opens. It asks the network at most once in 6 hours. */
    public static void check(final Activity activity) {
        if (activity == null || running) {
            return;
        }
        long now = System.currentTimeMillis();
        if (now - prefs().getLong("last", 0) < EVERY) {
            return;
        }
        running = true;
        new Thread(() -> {
            int latest = 0;
            try {
                HttpURLConnection c = (HttpURLConnection) new URL(URL_TEXT).openConnection();
                c.setConnectTimeout(8000);
                c.setReadTimeout(8000);
                if (c.getResponseCode() == 200) {
                    try (BufferedReader r = new BufferedReader(new InputStreamReader(c.getInputStream()))) {
                        String line = r.readLine();
                        if (line != null && line.trim().length() <= 9) {
                            latest = Integer.parseInt(line.trim());
                        }
                    }
                }
                c.disconnect();
            } catch (Throwable e) {
                // no internet or no file: nothing to show
            }
            final int found = latest;
            AndroidUtilities.runOnUIThread(() -> {
                running = false;
                if (found <= 0) {
                    return;
                }
                prefs().edit().putLong("last", System.currentTimeMillis()).apply();
                int mine = installedCode();
                if (mine > 0 && found > mine && prefs().getInt("later", 0) != found) {
                    show(activity, found);
                }
            });
        }).start();
    }

    private static int installedCode() {
        try {
            Context c = ApplicationLoader.applicationContext;
            PackageInfo pi = c.getPackageManager().getPackageInfo(c.getPackageName(), 0);
            int code = (int) (android.os.Build.VERSION.SDK_INT >= 28 ? pi.getLongVersionCode() : pi.versionCode);
            return code >= 20000 ? code / 10 : code; // the last digit is added by the build for the phone type
        } catch (Throwable e) {
            FileLog.e(e);
            return 0;
        }
    }

    private static void show(final Activity activity, final int found) {
        if (activity.isFinishing()) {
            return;
        }
        AlertDialog.Builder b = new AlertDialog.Builder(activity);
        b.setTitle(tr("Yangi versiya chiqdi", "Вышла новая версия", "A new version is out"));
        b.setMessage(tr("FastMessenger'ning yangilangan versiyasi Play Market'da. Yangilash tavsiya etiladi.",
                "Обновлённая версия FastMessenger уже в Play Market. Рекомендуем обновить.",
                "A new FastMessenger version is in Play Market. Updating is recommended."));
        b.setPositiveButton(tr("Yangilash", "Обновить", "Update"), (d, w) -> {
            String pkg = activity.getPackageName();
            try {
                activity.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=" + pkg)));
            } catch (Throwable e) {
                try {
                    activity.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=" + pkg)));
                } catch (Throwable ignore) {
                }
            }
        });
        b.setNegativeButton(tr("Keyinroq", "Позже", "Later"), (d, w) -> prefs().edit().putInt("later", found).apply());
        b.create().show();
    }
}

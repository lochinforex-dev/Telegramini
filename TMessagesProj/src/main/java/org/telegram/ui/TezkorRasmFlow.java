package org.telegram.ui;

import android.Manifest;
import android.app.Activity;
import android.content.ClipData;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Build;
import android.provider.MediaStore;
import android.text.TextUtils;
import android.widget.Toast;

import androidx.core.content.FileProvider;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.NotificationCenter;
import org.telegram.ui.ActionBar.BaseFragment;

import java.io.File;

/**
 * "Tezkor rasm" (quick photo): lightning button in the chat list header.
 * Camera -> choose contacts -> the photo is sent as a Telegram "view once" photo.
 * Everything else (one-time viewing, disappearing after it is opened) is done by Telegram itself.
 */
public class TezkorRasmFlow {

    /** Telegram's value of "view once" for self-destructing media. */
    public static final int ONCE_TTL = 0x7FFFFFFF;

    private static final int REQ_CAMERA = 7741;
    private static final int REQ_PERMISSION = 7742;
    private static final String FILE_PREFIX = "Fast_tezkor_";

    private static Session active;

    /** Short helper for the three app languages. */
    public static String tr(String uz, String ru, String en) {
        String code = "en";
        try {
            LocaleController.LocaleInfo info = LocaleController.getInstance().getCurrentLocaleInfo();
            if (info != null) {
                String c = TextUtils.isEmpty(info.pluralLangCode) ? info.shortName : info.pluralLangCode;
                if (c != null) {
                    code = c.toLowerCase();
                }
            }
        } catch (Throwable ignored) {
        }
        if (code.startsWith("uz")) {
            return uz;
        }
        if (code.startsWith("ru")) {
            return ru;
        }
        return en;
    }

    public static void start(BaseFragment from) {
        start(from, false);
    }

    /** permanent = false: view-once photo for contacts; true: ordinary photo for any chat or group */
    public static void start(BaseFragment from, boolean permanent) {
        if (from == null) {
            return;
        }
        Activity activity = from.getParentActivity();
        if (activity == null) {
            return;
        }
        if (active != null) {
            active.close();
        }
        active = new Session(activity, permanent);
        active.begin();
    }

    private static class Session implements NotificationCenter.NotificationCenterDelegate {

        private final Activity activity;
        private File file;
        private boolean registered;
        private final boolean permanent;

        Session(Activity activity, boolean permanent) {
            this.activity = activity;
            this.permanent = permanent;
        }

        void begin() {
            NotificationCenter.getGlobalInstance().addObserver(this, NotificationCenter.onActivityResultReceived);
            NotificationCenter.getGlobalInstance().addObserver(this, NotificationCenter.onRequestPermissionResultReceived);
            registered = true;
            if (Build.VERSION.SDK_INT >= 23 && activity.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
                activity.requestPermissions(new String[]{Manifest.permission.CAMERA}, REQ_PERMISSION);
            } else {
                launchCamera();
            }
        }

        void close() {
            if (registered) {
                NotificationCenter.getGlobalInstance().removeObserver(this, NotificationCenter.onActivityResultReceived);
                NotificationCenter.getGlobalInstance().removeObserver(this, NotificationCenter.onRequestPermissionResultReceived);
                registered = false;
            }
            if (active == this) {
                active = null;
            }
        }

        private void launchCamera() {
            try {
                File dir = new File(activity.getFilesDir(), "cache");
                dir.mkdirs();
                cleanOld(dir);
                file = new File(dir, FILE_PREFIX + System.currentTimeMillis() + ".jpg");
                Uri uri = FileProvider.getUriForFile(activity, ApplicationLoader.getApplicationId() + ".provider", file);
                Intent intent = new Intent(MediaStore.ACTION_IMAGE_CAPTURE);
                intent.putExtra(MediaStore.EXTRA_OUTPUT, uri);
                intent.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_READ_URI_PERMISSION);
                intent.setClipData(ClipData.newRawUri("", uri));
                activity.startActivityForResult(intent, REQ_CAMERA);
            } catch (Throwable e) {
                Toast.makeText(activity, tr("Kamerani ochib bo'lmadi", "Не удалось открыть камеру", "Could not open the camera"), Toast.LENGTH_LONG).show();
                close();
            }
        }

        private void cleanOld(File dir) {
            File[] old = dir.listFiles();
            if (old == null) {
                return;
            }
            long limit = System.currentTimeMillis() - 24L * 60 * 60 * 1000;
            for (File f : old) {
                if (f.getName().startsWith(FILE_PREFIX) && f.lastModified() < limit) {
                    f.delete();
                }
            }
        }

        @Override
        public void didReceivedNotification(int id, int account, Object... args) {
            if (args == null) {
                return;
            }
            if (id == NotificationCenter.onRequestPermissionResultReceived) {
                if (args.length < 3 || !(args[0] instanceof Integer) || (Integer) args[0] != REQ_PERMISSION) {
                    return;
                }
                int[] results = (int[]) args[2];
                if (results != null && results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) {
                    launchCamera();
                } else {
                    Toast.makeText(activity, tr("Kameraga ruxsat bering", "Разрешите доступ к камере", "Allow camera access"), Toast.LENGTH_LONG).show();
                    close();
                }
            } else if (id == NotificationCenter.onActivityResultReceived) {
                if (args.length < 2 || !(args[0] instanceof Integer) || (Integer) args[0] != REQ_CAMERA) {
                    return;
                }
                int resultCode = (Integer) args[1];
                File photo = file;
                close();
                if (resultCode != Activity.RESULT_OK || photo == null || !photo.exists() || photo.length() == 0) {
                    if (photo != null) {
                        photo.delete();
                    }
                    return;
                }
                final String path = photo.getAbsolutePath();
                AndroidUtilities.runOnUIThread(() -> {
                    BaseFragment last = LaunchActivity.getLastFragment();
                    if (last != null) {
                        last.presentFragment(new TezkorRasmActivity(path, permanent));
                    }
                });
            }
        }
    }

    /** Lightning icon for the header. It follows the colour the header gives to its icons. */
    public static class FlashDrawable extends Drawable {

        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();

        public FlashDrawable(int color) {
            paint.setColor(color);
            paint.setStyle(Paint.Style.FILL);
            paint.setStrokeJoin(Paint.Join.ROUND);
        }

        @Override
        public void draw(Canvas canvas) {
            float w = getBounds().width();
            float h = getBounds().height();
            if (w <= 0 || h <= 0) {
                return;
            }
            float u = Math.min(w, h) / 24f;
            canvas.save();
            canvas.translate(getBounds().left + (w - 24f * u) / 2f, getBounds().top + (h - 24f * u) / 2f);
            path.reset();
            path.moveTo(13.5f * u, 2f * u);
            path.lineTo(5f * u, 13.5f * u);
            path.lineTo(11f * u, 13.5f * u);
            path.lineTo(10f * u, 22f * u);
            path.lineTo(19f * u, 10f * u);
            path.lineTo(13f * u, 10f * u);
            path.close();
            paint.setStrokeWidth(1.2f * u);
            canvas.drawPath(path, paint);
            canvas.restore();
        }

        @Override
        public void setAlpha(int alpha) {
            paint.setAlpha(alpha);
        }

        @Override
        public void setColorFilter(ColorFilter colorFilter) {
            paint.setColorFilter(colorFilter);
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }

        @Override
        public int getIntrinsicWidth() {
            return AndroidUtilities.dp(24);
        }

        @Override
        public int getIntrinsicHeight() {
            return AndroidUtilities.dp(24);
        }
    }
}

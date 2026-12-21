package org.telegram.ui.Components;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.Rect;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.os.SystemClock;
import android.util.LruCache;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.R;
import org.telegram.tgnet.TLRPC;

import java.lang.ref.SoftReference;

/**
 * FastMessenger profile badges.
 *
 * A badge is an invisible code that the owner puts at the end of his first name. Telegram stores it like any
 * other text, ordinary Telegram clients show nothing, and FastMessenger draws the picture instead.
 * The code holds the badge number and the time when the badge ends (12 hours after the ad was watched).
 * Users that have Telegram Premium keep Telegram's own badge: ours is not drawn for them.
 */
public class FMBadge {

    public static final int EMOJI_COUNT = 100;      // 1..100   : fm_badges.png (10 x 10 cells)
    public static final int ID_SPECIAL_FIRST = 101; // 101..106 : fm_special.png (6 cells)
    public static final int ID_DIAMOND = 107;       // 107..109 : fm_anim.png (3 rows x 12 frames)
    public static final int ID_RED_DIAMOND = 108;
    public static final int ID_FLAG = 109;
    public static final int MAX_ID = 109;

    public static final long PASS_MS = 12L * 60L * 60L * 1000L;

    private static final long BASE = 1767225600000L; // 2026-01-01 00:00 UTC
    private static final long UNIT = 15L * 60L * 1000L;
    private static final char ZERO = '​', ONE = '‌', S1 = '⁠', S2 = '⁣', END = '⁠';
    private static final int BITS = 31;
    private static final int MARK_LEN = 2 + BITS + 1;

    // ---------------------------------------------------------------- the invisible code

    private static int check(int id, long e) {
        long c = id ^ (id >> 4) ^ e ^ (e >> 4) ^ (e >> 8) ^ (e >> 12) ^ (e >> 16);
        return (int) (c & 15);
    }

    public static String marker(int id, long expiryMs) {
        long e = Math.max(0, (expiryMs - BASE) / UNIT) & 0xFFFFF;
        long v = ((long) (id & 0x7F) << 24) | (e << 4) | check(id & 0x7F, e);
        StringBuilder sb = new StringBuilder();
        sb.append(S1).append(S2);
        for (int i = BITS - 1; i >= 0; i--) {
            sb.append(((v >> i) & 1) == 1 ? ONE : ZERO);
        }
        sb.append(END);
        return sb.toString();
    }

    /** returns {id, expiryMs} or null */
    public static long[] read(String s) {
        if (s == null || s.length() < MARK_LEN) {
            return null;
        }
        int from = 0;
        while (true) {
            int i = s.indexOf(S1, from);
            if (i < 0 || i + MARK_LEN > s.length()) {
                return null;
            }
            if (s.charAt(i + 1) == S2 && s.charAt(i + MARK_LEN - 1) == END) {
                long v = 0;
                boolean ok = true;
                for (int k = 0; k < BITS; k++) {
                    char c = s.charAt(i + 2 + k);
                    if (c != ZERO && c != ONE) {
                        ok = false;
                        break;
                    }
                    v = (v << 1) | (c == ONE ? 1 : 0);
                }
                if (ok) {
                    int id = (int) ((v >> 24) & 0x7F);
                    long e = (v >> 4) & 0xFFFFF;
                    int cs = (int) (v & 15);
                    if (cs == check(id, e) && id >= 1 && id <= MAX_ID) {
                        return new long[]{id, BASE + e * UNIT};
                    }
                }
            }
            from = i + 1;
        }
    }

    public static String strip(String s) {
        if (s == null) {
            return "";
        }
        int guard = 0;
        while (guard++ < 5) {
            int i = s.indexOf(S1);
            boolean removed = false;
            while (i >= 0 && i + MARK_LEN <= s.length()) {
                if (s.charAt(i + 1) == S2 && s.charAt(i + MARK_LEN - 1) == END) {
                    s = s.substring(0, i) + s.substring(i + MARK_LEN);
                    removed = true;
                    break;
                }
                i = s.indexOf(S1, i + 1);
            }
            if (!removed) {
                break;
            }
        }
        return s;
    }

    public static long[] readUser(TLRPC.User user) {
        if (user == null) {
            return null;
        }
        long[] r = read(user.first_name);
        if (r == null) {
            r = read(user.last_name);
        }
        return r;
    }

    /** {id, expiryMs} if the user has a badge that is still valid, otherwise null */
    public static long[] active(TLRPC.User user) {
        long[] r = readUser(user);
        if (r == null) {
            return null;
        }
        long now = System.currentTimeMillis();
        // an end time that is already over, or far in the future (written by hand), is not valid
        if (r[1] < now || r[1] > now + PASS_MS + 60L * 60L * 1000L) {
            return null;
        }
        return r;
    }

    private static boolean valid(long[] r) {
        long now = System.currentTimeMillis();
        return r != null && r[1] >= now && r[1] <= now + PASS_MS + 60L * 60L * 1000L;
    }

    // Telegram shows a saved contact under the name from the viewer's phonebook, so the code in the first name is
    // lost. For contacts the code is read from the bio (about) instead.
    private static final java.util.HashMap<Long, long[]> bioBadge = new java.util.HashMap<>();
    private static final java.util.HashMap<Long, Long> bioAt = new java.util.HashMap<>();
    private static final java.util.ArrayDeque<TLRPC.User> queue = new java.util.ArrayDeque<>();
    private static boolean busy, reloadPending;
    private static final java.util.HashSet<Long> bioLoaded = new java.util.HashSet<>();

    /** {id, expiryMs} from the name, or (for saved contacts) from the bio; null when there is no valid badge */
    public static synchronized long[] activeWithBio(TLRPC.User user) {
        long[] r = active(user);
        if (user == null || !(user.contact || user.mutual_contact) || user.bot) {
            return r;
        }
        // A saved contact's name is a copy that the phone keeps (it may even hold an old code that was copied when the
        // contact was added), so it never changes when the owner picks another badge. Once the bio of this contact has been
        // loaded, only the bio decides; the name is used only until then.
        int account = org.telegram.messenger.UserConfig.selectedAccount;
        TLRPC.UserFull full = org.telegram.messenger.MessagesController.getInstance(account).getUserFull(user.id);
        if (!bioLoaded.contains(user.id) && full != null && full.about != null) {
            long[] b = read(full.about);
            // what the phone remembers may be old (the badge was set after it was saved): it only gives a first answer,
            // the time of the last real reload is not touched here
            if (b != null || !bioBadge.containsKey(user.id)) {
                bioBadge.put(user.id, valid(b) ? b : null);
            }
        }
        Long at = bioAt.get(user.id);
        long now = System.currentTimeMillis();
        if (at == null || now - at > 5L * 60L * 1000L) {
            bioAt.put(user.id, now);
            queue.add(user);
            pump(account);
        }
        if (!bioLoaded.contains(user.id)) {
            return r;
        }
        long[] c = bioBadge.get(user.id);
        return valid(c) ? c : null;
    }

    private static void pump(final int account) {
        if (busy || queue.isEmpty()) {
            return;
        }
        busy = true;
        final TLRPC.User u = queue.poll();
        AndroidUtilities.runOnUIThread(() -> {
            try {
                org.telegram.messenger.MessagesController.getInstance(account).loadFullUser(u, 0, true, full -> {
                    synchronized (FMBadge.class) {
                        long[] b = full != null && full.about != null ? read(full.about) : null;
                        long[] after = valid(b) ? b : null;
                        // what the list showed until now: the name's copy before the first load, the bio afterwards
                        long[] was = bioLoaded.contains(u.id) ? bioBadge.get(u.id) : active(u);
                        boolean changed = after == null ? was != null : (was == null || was[0] != after[0] || was[1] != after[1]);
                        bioBadge.put(u.id, after);
                        bioAt.put(u.id, System.currentTimeMillis());
                        bioLoaded.add(u.id);
                        if (changed && !reloadPending) {
                            reloadPending = true;
                            AndroidUtilities.runOnUIThread(() -> {
                                reloadPending = false;
                                org.telegram.messenger.NotificationCenter.getInstance(account).postNotificationName(org.telegram.messenger.NotificationCenter.dialogsNeedReload);
                                org.telegram.messenger.NotificationCenter.getInstance(account).postNotificationName(org.telegram.messenger.NotificationCenter.updateInterfaces, org.telegram.messenger.MessagesController.UPDATE_MASK_NAME);
                            }, 700);
                        }
                    }
                });
            } catch (Throwable e) {
                FileLog.e(e);
            }
            AndroidUtilities.runOnUIThread(() -> {
                synchronized (FMBadge.class) {
                    busy = false;
                    pump(account);
                }
            }, 800);
        });
    }

    /** the drawable for the chat list: null when the user has no valid badge */
    @Nullable
    public static Drawable forUser(TLRPC.User user, View host) {
        long[] r = activeWithBio(user);
        if (r == null) {
            return null;
        }
        return new BadgeDrawable((int) r[0], host, true);
    }

    /** same, with the size in pixels (profile page, chat header) */
    @Nullable
    public static Drawable forUser(TLRPC.User user, View host, int sizePx) {
        long[] r = activeWithBio(user);
        if (r == null) {
            return null;
        }
        BadgeDrawable d = new BadgeDrawable((int) r[0], host, true);
        d.setSize(sizePx);
        return d;
    }

    // ---------------------------------------------------------------- pictures

    private static final LruCache<Integer, Bitmap> cache = new LruCache<>(140);
    private static SoftReference<Bitmap> sheetEmoji, sheetSpecial, sheetAnim;

    private static Bitmap decode(int res) {
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inScaled = false;
            o.inPreferredConfig = Bitmap.Config.ARGB_8888;
            return BitmapFactory.decodeResource(ApplicationLoader.applicationContext.getResources(), res, o);
        } catch (Throwable e) {
            FileLog.e(e);
            return null;
        }
    }

    private static Bitmap sheet(int which) {
        SoftReference<Bitmap> ref = which == 0 ? sheetEmoji : (which == 1 ? sheetSpecial : sheetAnim);
        Bitmap b = ref != null ? ref.get() : null;
        if (b == null || b.isRecycled()) {
            b = decode(which == 0 ? R.drawable.fm_badges : (which == 1 ? R.drawable.fm_special : R.drawable.fm_anim));
            if (which == 0) {
                sheetEmoji = new SoftReference<>(b);
            } else if (which == 1) {
                sheetSpecial = new SoftReference<>(b);
            } else {
                sheetAnim = new SoftReference<>(b);
            }
        }
        return b;
    }

    /** a picture of the badge; frame is used only by the moving ones (107..109) */
    @Nullable
    public static synchronized Bitmap bitmap(int id, int frame) {
        int key = id * 100 + (id >= ID_DIAMOND ? frame : 0);
        Bitmap c = cache.get(key);
        if (c != null && !c.isRecycled()) {
            return c;
        }
        try {
            Bitmap s, cell;
            if (id >= 1 && id <= EMOJI_COUNT) {
                s = sheet(0);
                int i = id - 1, w = 192;
                cell = s == null ? null : Bitmap.createBitmap(s, (i % 10) * w, (i / 10) * w, w, w);
            } else if (id >= ID_SPECIAL_FIRST && id < ID_DIAMOND) {
                s = sheet(1);
                int i = id - ID_SPECIAL_FIRST, w = 192;
                cell = s == null ? null : Bitmap.createBitmap(s, i * w, 0, w, w);
            } else if (id >= ID_DIAMOND && id <= MAX_ID) {
                s = sheet(2);
                int w = 128;
                cell = s == null ? null : Bitmap.createBitmap(s, (frame % 12) * w, (id - ID_DIAMOND) * w, w, w);
            } else {
                return null;
            }
            if (cell != null) {
                cache.put(key, cell);
            }
            return cell;
        } catch (Throwable e) {
            FileLog.e(e);
            return null;
        }
    }

    // ---------------------------------------------------------------- the effects

    private static final int SHINE = 1, SPARK = 2, PULSE = 4, FLAP = 8, SPIN = 16, WOBBLE = 32, FRAMES = 64;

    private static int effects(int id) {
        if (id >= 1 && id <= EMOJI_COUNT) {
            switch ((id - 1) / 10) {
                case 0: return SHINE | SPARK;   // crown
                case 1: return PULSE | SHINE;   // lightning
                case 2: return SPARK | PULSE;   // star
                case 3: return PULSE;           // flame
                case 4: return PULSE;           // heart
                case 5: return SPARK;           // moon
                case 6: return SHINE | SPARK;   // diamond
                case 7: return FLAP | SHINE;    // wings
                case 8: return SPIN;            // sun
                default: return WOBBLE | SHINE; // rocket
            }
        }
        switch (id) {
            case 101: return PULSE | SHINE;
            case 102: return PULSE | SPARK;
            case 103: return SHINE | SPARK;
            case 104: return SHINE | SPARK;
            case 105: return FLAP | SHINE;
            case 106: return SHINE | SPARK | PULSE;
            default: return FRAMES;
        }
    }

    public static class BadgeDrawable extends Drawable {

        private final int id;
        private final int fx;
        private final View host;
        private final boolean animate;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final Paint shinePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint sparkPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path sparkPath = new Path();
        private final Matrix matrix = new Matrix();
        private final Rect src = new Rect();
        private final Shader shineShader = new LinearGradient(0, 0, 1, 0, new int[]{0x00FFFFFF, 0xB8FFFFFF, 0x00FFFFFF}, new float[]{0f, .5f, 1f}, Shader.TileMode.CLAMP);
        private int size = AndroidUtilities.dp(22);

        public BadgeDrawable(int id, @Nullable View host, boolean animate) {
            this.id = id;
            this.fx = effects(id);
            this.host = host;
            this.animate = animate;
            shinePaint.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.SRC_ATOP));
            shinePaint.setShader(shineShader);
            sparkPaint.setColor(0xFFFFFFFF);
        }

        public int getId() {
            return id;
        }

        public void setSize(int px) {
            size = px;
        }

        @Override
        public void draw(@NonNull Canvas canvas) {
            Rect b = getBounds();
            if (b.isEmpty()) {
                return;
            }
            long now = SystemClock.uptimeMillis();
            int frame = 0;
            if (animate && (fx & FRAMES) != 0) {
                frame = (int) ((now / 90L) % 12L);
            }
            Bitmap bmp = bitmap(id, frame);
            if (bmp == null) {
                return;
            }
            float ph = animate ? (now % 2400L) / 2400f : 0f;
            double two = Math.PI * 2;
            float sx = 1f, sy = 1f, rot = 0f, ty = 0f;
            if (animate) {
                if ((fx & PULSE) != 0) {
                    sx = sy = 1f + 0.07f * (float) Math.sin(ph * two * 2);
                }
                if ((fx & FLAP) != 0) {
                    float f = (float) Math.sin(ph * two * 3);
                    sx = 1f + 0.07f * f;
                    sy = 1f - 0.05f * f;
                }
                if ((fx & SPIN) != 0) {
                    rot = 16f * (float) Math.sin(ph * two);
                }
                if ((fx & WOBBLE) != 0) {
                    rot = 6f * (float) Math.sin(ph * two * 2);
                    ty = -b.height() * 0.03f * (float) Math.sin(ph * two * 2 + 1.3);
                }
            }
            float cx = b.exactCenterX(), cy = b.exactCenterY();
            canvas.save();
            canvas.translate(cx, cy + ty);
            canvas.rotate(rot);
            canvas.scale(sx, sy);
            canvas.translate(-cx, -cy);
            boolean shine = animate && (fx & SHINE) != 0;
            int layer = -1;
            if (shine) {
                layer = canvas.saveLayer(b.left, b.top, b.right, b.bottom, null);
            }
            src.set(0, 0, bmp.getWidth(), bmp.getHeight());
            canvas.drawBitmap(bmp, src, b, paint);
            if (shine) {
                float q = ((now % 3200L) / 3200f) / 0.45f;
                if (q < 1f) {
                    float w = b.width();
                    float band = w * 0.55f;
                    float x = b.left - band + q * (w + band);
                    matrix.reset();
                    matrix.setScale(band, 1f);
                    matrix.postTranslate(x, 0);
                    shineShader.setLocalMatrix(matrix);
                    canvas.drawRect(b, shinePaint);
                }
                canvas.restoreToCount(layer);
            }
            canvas.restore();
            if (animate && (fx & SPARK) != 0) {
                for (int k = 0; k < 2; k++) {
                    float t = ((now + k * 1100L) % 2200L) / 2200f;
                    float a = (float) Math.sin(Math.PI * t);
                    float px = b.left + b.width() * (k == 0 ? 0.80f : 0.22f);
                    float py = b.top + b.height() * (k == 0 ? 0.20f : 0.34f);
                    float r = b.width() * 0.20f * a;
                    if (r < 0.5f) {
                        continue;
                    }
                    sparkPath.reset();
                    sparkPath.moveTo(px, py - r);
                    sparkPath.quadTo(px, py, px + r, py);
                    sparkPath.quadTo(px, py, px, py + r);
                    sparkPath.quadTo(px, py, px - r, py);
                    sparkPath.quadTo(px, py, px, py - r);
                    sparkPaint.setAlpha((int) (235 * a));
                    canvas.drawPath(sparkPath, sparkPaint);
                }
            }
            if (animate && host != null && host.isAttachedToWindow()) {
                host.postInvalidateDelayed(40);
            }
        }

        @Override
        public int getIntrinsicWidth() {
            return size;
        }

        @Override
        public int getIntrinsicHeight() {
            return size;
        }

        @Override
        public void setAlpha(int alpha) {
            paint.setAlpha(alpha);
        }

        @Override
        public void setColorFilter(@Nullable ColorFilter colorFilter) {
            // our pictures keep their own colours
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }
}

package org.telegram.ui;

import static org.telegram.messenger.AndroidUtilities.dp;

import android.content.ContentResolver;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.drawable.GradientDrawable;
import android.media.ExifInterface;
import android.net.Uri;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.R;
import org.telegram.ui.ActionBar.ActionBar;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;

import java.io.InputStream;
import java.util.ArrayList;

/**
 * Step between "choose pictures" and the PDF in the Helper: crop, turn and filter every picture.
 * The result is a list of {@link Spec}; the PDF is made from it with {@link #render}.
 */
public class ImagePdfEditor extends BaseFragment {

    /** What to do with one picture. The corners are in the turned picture. */
    public static class Spec {
        public Uri uri;
        public int rotation; // 0, 90, 180, 270 (clockwise, on top of the photo's own orientation)
        /** four corners of the cut, each alone: top-left, top-right, bottom-right, bottom-left (x, y as fractions 0..1) */
        public float[] q = {0f, 0f, 1f, 0f, 1f, 1f, 0f, 1f};
        public boolean auto;
        public int filter = ImgFilters.DOCUMENT;
    }

    public interface Done {
        void onDone(ArrayList<Spec> specs);
    }

    private static final int DELETE_ID = 1;
    private static final int PREVIEW_SIDE = 1100;

    private final ArrayList<Spec> specs = new ArrayList<>();
    private final Done done;

    private int index;
    private int token;
    private Bitmap[] base;       // decoded photos (small), by index
    private Bitmap shown;        // filtered preview of the current page
    private final Bitmap[] cache = new Bitmap[4];
    private int cacheIndex = -1;

    private EditorView editor;
    private TextView[] chips = new TextView[4];
    private TextView doneButton;
    private TextView loading;

    public ImagePdfEditor(ArrayList<Uri> uris, Done done) {
        super();
        this.done = done;
        for (Uri u : uris) {
            Spec s = new Spec();
            s.uri = u;
            specs.add(s);
        }
        base = new Bitmap[specs.size()];
    }

    private static String tr(String uz, String ru, String en) {
        return TaqvimYordamchi.tr(uz, ru, en);
    }

    @Override
    public View createView(Context context) {
        actionBar.setBackButtonImage(R.drawable.ic_ab_back);
        actionBar.setAllowOverlayTitle(false);
        actionBar.setActionBarMenuOnItemClick(new ActionBar.ActionBarMenuOnItemClick() {
            @Override
            public void onItemClick(int id) {
                if (id == -1) {
                    finishFragment();
                } else if (id == DELETE_ID) {
                    deleteCurrent();
                }
            }
        });
        actionBar.createMenu().addItem(DELETE_ID, R.drawable.msg_delete);

        LinearLayout root = new LinearLayout(context);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFF111418);

        FrameLayout stage = new FrameLayout(context);
        editor = new EditorView(context);
        stage.addView(editor, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        loading = new TextView(context);
        loading.setText(tr("Yuklanmoqda…", "Загрузка…", "Loading…"));
        loading.setTextColor(0xFFFFFFFF);
        loading.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15);
        stage.addView(loading, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        root.addView(stage, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // filters
        HorizontalScrollView hs = new HorizontalScrollView(context);
        hs.setHorizontalScrollBarEnabled(false);
        LinearLayout filters = new LinearLayout(context);
        filters.setOrientation(LinearLayout.HORIZONTAL);
        filters.setGravity(Gravity.CENTER);
        filters.setPadding(dp(10), dp(8), dp(10), dp(4));
        String[] names = {
                tr("Asl", "Оригинал", "Original"),
                tr("Hujjat", "Документ", "Docs"),
                tr("Rasm", "Фото", "Image"),
                tr("Kuchli", "Супер", "Super")};
        for (int i = 0; i < 4; i++) {
            final int mode = i;
            TextView c = new TextView(context);
            c.setText(names[i]);
            c.setGravity(Gravity.CENTER);
            c.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15);
            c.setTypeface(AndroidUtilities.bold());
            c.setPadding(dp(18), 0, dp(18), 0);
            c.setOnClickListener(v -> {
                syncCrop();
                specs.get(index).filter = mode;
                paintChips();
                refreshFilter();
            });
            chips[i] = c;
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40));
            lp.leftMargin = dp(4);
            lp.rightMargin = dp(4);
            filters.addView(c, lp);
        }
        hs.addView(filters);
        root.addView(hs, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // buttons: previous, turn left, turn right, next
        LinearLayout tools = new LinearLayout(context);
        tools.setOrientation(LinearLayout.HORIZONTAL);
        tools.setGravity(Gravity.CENTER);
        tools.setPadding(dp(10), dp(4), dp(10), dp(4));
        tools.addView(tool(context, "‹", v -> go(-1)), toolLp());
        tools.addView(tool(context, "▣ " + tr("Avto", "Авто", "Auto"), v -> autoCrop()), toolLp());
        tools.addView(tool(context, "↺", v -> turn(-90)), toolLp());
        tools.addView(tool(context, "↻", v -> turn(90)), toolLp());
        tools.addView(tool(context, "›", v -> go(1)), toolLp());
        root.addView(tools, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        doneButton = new TextView(context);
        doneButton.setGravity(Gravity.CENTER);
        doneButton.setTextColor(0xFFFFFFFF);
        doneButton.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 17);
        doneButton.setTypeface(AndroidUtilities.bold());
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(14));
        bg.setColor(0xFF2F80ED);
        doneButton.setBackground(bg);
        doneButton.setOnClickListener(v -> finish());
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(50));
        dlp.setMargins(dp(16), dp(6), dp(16), dp(14));
        root.addView(doneButton, dlp);

        fragmentView = root;
        paintChips();
        showPage(0);
        return fragmentView;
    }

    private LinearLayout.LayoutParams toolLp() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(44), 1f);
        lp.leftMargin = dp(4);
        lp.rightMargin = dp(4);
        return lp;
    }

    private TextView tool(Context context, String text, View.OnClickListener l) {
        TextView t = new TextView(context);
        t.setText(text);
        t.setGravity(Gravity.CENTER);
        t.setTextColor(0xFFFFFFFF);
        t.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15);
        GradientDrawable g = new GradientDrawable();
        g.setCornerRadius(dp(12));
        g.setColor(0x33FFFFFF);
        t.setBackground(g);
        t.setOnClickListener(l);
        return t;
    }

    private void paintChips() {
        if (specs.isEmpty()) {
            return;
        }
        int sel = specs.get(index).filter;
        for (int i = 0; i < 4; i++) {
            GradientDrawable g = new GradientDrawable();
            g.setCornerRadius(dp(20));
            g.setColor(i == sel ? 0xFF2F80ED : 0x33FFFFFF);
            chips[i].setBackground(g);
            chips[i].setTextColor(0xFFFFFFFF);
        }
    }

    @Override
    public void onFragmentDestroy() {
        token++;
        super.onFragmentDestroy();
    }

    // ------------------------------------------------------------ pages

    private void showPage(int i) {
        if (specs.isEmpty()) {
            finishFragment();
            return;
        }
        index = Math.max(0, Math.min(specs.size() - 1, i));
        actionBar.setTitle((index + 1) + " / " + specs.size());
        doneButton.setText(tr("Tayyor (" + specs.size() + ")", "Готово (" + specs.size() + ")", "Done (" + specs.size() + ")"));
        paintChips();
        Spec s = specs.get(index);
        cacheIndex = -1;
        editor.setPage(null, s);
        loading.setVisibility(View.VISIBLE);
        final int my = ++token;
        final int idx = index;
        final Spec spec = s;
        if (base[idx] != null) {
            refreshFilter();
            return;
        }
        new Thread(() -> {
            Bitmap b = decode(parentContext(), spec.uri, PREVIEW_SIDE);
            AndroidUtilities.runOnUIThread(() -> {
                if (my != token) {
                    return;
                }
                if (b == null) {
                    loading.setText(tr("Rasmni ochib bo'lmadi", "Не удалось открыть фото", "Could not open the picture"));
                    return;
                }
                base[idx] = b;
                refreshFilter();
            });
        }).start();
    }

    private Context parentContext() {
        return fragmentView != null ? fragmentView.getContext() : getParentActivity();
    }

    private void go(int d) {
        syncCrop();
        showPage(index + d);
    }

    private void turn(int deg) {
        Spec s = specs.get(index);
        s.rotation = ((s.rotation + deg) % 360 + 360) % 360;
        s.q = new float[]{0f, 0f, 1f, 0f, 1f, 1f, 0f, 1f}; // the old corners do not fit the turned picture
        s.auto = false;
        editor.setPage(shown, s);
    }

    /** Finds the sheet in the picture and puts the four corners on it. A second tap puts them back to the edges. */
    private void autoCrop() {
        final Bitmap src = base[index];
        if (src == null || specs.isEmpty()) {
            return;
        }
        final Spec spec = specs.get(index);
        if (spec.auto) {
            spec.auto = false;
            spec.q = new float[]{0f, 0f, 1f, 0f, 1f, 1f, 0f, 1f};
            editor.setPage(shown, spec);
            return;
        }
        final int rot = spec.rotation;
        final int my = token;
        new Thread(() -> {
            float[] q = null;
            try {
                float sc = Math.min(1f, 300f / Math.max(src.getWidth(), src.getHeight()));
                Matrix m = new Matrix();
                m.postRotate(rot);
                m.postScale(sc, sc);
                Bitmap small = Bitmap.createBitmap(src, 0, 0, src.getWidth(), src.getHeight(), m, true);
                int w = small.getWidth(), h = small.getHeight();
                int[] px = new int[w * h];
                small.getPixels(px, 0, w, 0, 0, w, h);
                q = DocQuad.find(px, w, h);
            } catch (Throwable ignored) {
            }
            final float[] found = q;
            AndroidUtilities.runOnUIThread(() -> {
                if (my != token || specs.isEmpty() || specs.get(Math.min(index, specs.size() - 1)) != spec) {
                    return;
                }
                if (found == null) {
                    android.widget.Toast.makeText(parentContext(), tr("Hujjat chegarasi topilmadi. Burchaklarni o'zingiz suring.",
                            "Границы документа не найдены. Сдвиньте углы вручную.", "Could not find the document edges. Drag the corners yourself."),
                            android.widget.Toast.LENGTH_LONG).show();
                    return;
                }
                spec.q = found;
                spec.auto = true;
                editor.setPage(shown, spec);
            });
        }).start();
    }

    private void deleteCurrent() {
        if (specs.isEmpty()) {
            return;
        }
        specs.remove(index);
        // the arrays follow the list
        Bitmap[] nb = new Bitmap[specs.size()];
        for (int i = 0, j = 0; i < base.length; i++) {
            if (i == index) {
                continue;
            }
            if (j < nb.length) {
                nb[j++] = base[i];
            }
        }
        base = nb;
        if (specs.isEmpty()) {
            finishFragment();
            return;
        }
        showPage(Math.min(index, specs.size() - 1));
    }

    private void syncCrop() {
        if (editor != null && !specs.isEmpty()) {
            editor.writeCrop(specs.get(index));
        }
    }

    private void finish() {
        syncCrop();
        if (specs.isEmpty()) {
            finishFragment();
            return;
        }
        final ArrayList<Spec> result = new ArrayList<>(specs);
        finishFragment();
        if (done != null) {
            done.onDone(result);
        }
    }

    /** Builds the filtered preview of the current page (on a thread, the filter can take a moment). */
    private void refreshFilter() {
        final Bitmap src = base[index];
        if (src == null) {
            return;
        }
        final Spec spec = specs.get(index);
        final int mode = spec.filter;
        final int my = ++token;
        if (mode == ImgFilters.ORIGINAL) {
            shown = src;
            loading.setVisibility(View.GONE);
            editor.setPage(shown, spec);
            return;
        }
        new Thread(() -> {
            Bitmap out = null;
            try {
                int w = src.getWidth(), h = src.getHeight();
                int[] px = new int[w * h];
                src.getPixels(px, 0, w, 0, 0, w, h);
                int[] o = ImgFilters.apply(px, w, h, mode);
                out = Bitmap.createBitmap(o, w, h, Bitmap.Config.ARGB_8888);
            } catch (Throwable ignored) {
            }
            final Bitmap result = out == null ? src : out;
            AndroidUtilities.runOnUIThread(() -> {
                if (my != token) {
                    return;
                }
                shown = result;
                loading.setVisibility(View.GONE);
                editor.setPage(shown, spec);
            });
        }).start();
    }

    // ------------------------------------------------------------ decoding / final render

    /** Decodes a picture, turned the way the photo says (EXIF), at most maxSide pixels on the long side. */
    static Bitmap decode(Context context, Uri uri, int maxSide) {
        try {
            ContentResolver cr = context.getContentResolver();
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            try (InputStream in = cr.openInputStream(uri)) {
                BitmapFactory.decodeStream(in, null, bounds);
            }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                return null;
            }
            int sample = 1;
            while (Math.max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSide) {
                sample *= 2;
            }
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            Bitmap bmp;
            try (InputStream in = cr.openInputStream(uri)) {
                bmp = BitmapFactory.decodeStream(in, null, opts);
            }
            if (bmp == null) {
                return null;
            }
            int rotation = 0;
            try (InputStream in = cr.openInputStream(uri)) {
                ExifInterface exif = new ExifInterface(in);
                int o = exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
                if (o == ExifInterface.ORIENTATION_ROTATE_90) {
                    rotation = 90;
                } else if (o == ExifInterface.ORIENTATION_ROTATE_180) {
                    rotation = 180;
                } else if (o == ExifInterface.ORIENTATION_ROTATE_270) {
                    rotation = 270;
                }
            } catch (Throwable ignored) {
            }
            float scale = Math.min(1f, maxSide / (float) Math.max(bmp.getWidth(), bmp.getHeight()));
            if (rotation != 0 || scale < 1f) {
                Matrix m = new Matrix();
                if (rotation != 0) {
                    m.postRotate(rotation);
                }
                if (scale < 1f) {
                    m.postScale(scale, scale);
                }
                Bitmap fixed = Bitmap.createBitmap(bmp, 0, 0, bmp.getWidth(), bmp.getHeight(), m, true);
                if (fixed != bmp) {
                    bmp.recycle();
                }
                bmp = fixed;
            }
            return bmp;
        } catch (Throwable e) {
            return null;
        }
    }

    /** Applies turn, crop and filter to the full picture. Call on a background thread. */
    public static Bitmap render(Context context, Spec spec, int maxSide) {
        Bitmap bmp = decode(context, spec.uri, maxSide);
        if (bmp == null) {
            return null;
        }
        try {
            if (spec.rotation != 0) {
                Matrix m = new Matrix();
                m.postRotate(spec.rotation);
                Bitmap r = Bitmap.createBitmap(bmp, 0, 0, bmp.getWidth(), bmp.getHeight(), m, true);
                if (r != bmp) {
                    bmp.recycle();
                }
                bmp = r;
            }
            int w = bmp.getWidth(), h = bmp.getHeight();
            float[] q = spec.q;
            boolean full = q[0] == 0f && q[1] == 0f && q[2] == 1f && q[3] == 0f && q[4] == 1f && q[5] == 1f && q[6] == 0f && q[7] == 1f;
            if (!full) {
                float[] src = new float[8];
                for (int i = 0; i < 4; i++) {
                    src[i * 2] = q[i * 2] * w;
                    src[i * 2 + 1] = q[i * 2 + 1] * h;
                }
                float top = (float) Math.hypot(src[2] - src[0], src[3] - src[1]);
                float bottom = (float) Math.hypot(src[4] - src[6], src[5] - src[7]);
                float left = (float) Math.hypot(src[6] - src[0], src[7] - src[1]);
                float right = (float) Math.hypot(src[4] - src[2], src[5] - src[3]);
                int ow = Math.max(8, Math.round(Math.max(top, bottom)));
                int oh = Math.max(8, Math.round(Math.max(left, right)));
                float k = Math.min(1f, maxSide / (float) Math.max(ow, oh));
                ow = Math.max(8, Math.round(ow * k));
                oh = Math.max(8, Math.round(oh * k));
                // the straight sheet: the four marked corners are stretched onto a plain rectangle
                float[] dst = {0, 0, ow, 0, ow, oh, 0, oh};
                Matrix m = new Matrix();
                if (!m.setPolyToPoly(src, 0, dst, 0, 4)) {
                    return bmp;
                }
                Bitmap c = Bitmap.createBitmap(ow, oh, Bitmap.Config.ARGB_8888);
                Canvas cv = new Canvas(c);
                cv.drawColor(0xFFFFFFFF);
                Paint pt = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
                cv.drawBitmap(bmp, m, pt);
                bmp.recycle();
                bmp = c;
            }
            if (spec.filter != ImgFilters.ORIGINAL) {
                int bw = bmp.getWidth(), bh = bmp.getHeight();
                int[] px = new int[bw * bh];
                bmp.getPixels(px, 0, bw, 0, 0, bw, bh);
                int[] o = ImgFilters.apply(px, bw, bh, spec.filter);
                bmp.recycle();
                bmp = Bitmap.createBitmap(o, bw, bh, Bitmap.Config.ARGB_8888);
            }
            return bmp;
        } catch (Throwable e) {
            return null;
        }
    }

    // ------------------------------------------------------------ the picture with its crop frame

    private static class EditorView extends View {

        private Bitmap bmp;
        private int rotation;
        private final float[] q = {0f, 0f, 1f, 0f, 1f, 1f, 0f, 1f};

        private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
        private final Paint dim = new Paint();
        private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint handle = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF img = new RectF();
        private final Path outside = new Path();

        private int drag = -1; // 0..3 corners, 4 move, -1 nothing
        private float lastX, lastY;

        EditorView(Context context) {
            super(context);
            dim.setColor(0xAA000000);
            line.setColor(0xFFFFFFFF);
            line.setStyle(Paint.Style.STROKE);
            line.setStrokeWidth(dp(2));
            handle.setColor(0xFF2F80ED);
            handle.setStyle(Paint.Style.FILL);
        }

        void setPage(Bitmap b, Spec s) {
            bmp = b;
            rotation = s.rotation;
            System.arraycopy(s.q, 0, q, 0, 8);
            invalidate();
        }

        void writeCrop(Spec s) {
            s.q = q.clone();
        }

        private void layoutImage() {
            if (bmp == null) {
                return;
            }
            boolean swap = rotation == 90 || rotation == 270;
            float bw = swap ? bmp.getHeight() : bmp.getWidth();
            float bh = swap ? bmp.getWidth() : bmp.getHeight();
            float pad = dp(18);
            float s = Math.min((getWidth() - 2 * pad) / bw, (getHeight() - 2 * pad) / bh);
            float w = bw * s, h = bh * s;
            img.set((getWidth() - w) / 2f, (getHeight() - h) / 2f, (getWidth() + w) / 2f, (getHeight() + h) / 2f);
        }

        private float px(int i) {
            return img.left + q[i * 2] * img.width();
        }

        private float py(int i) {
            return img.top + q[i * 2 + 1] * img.height();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            if (bmp == null) {
                return;
            }
            layoutImage();
            boolean swap = rotation == 90 || rotation == 270;
            float bw = bmp.getWidth(), bh = bmp.getHeight();
            float s = img.width() / (swap ? bh : bw);
            canvas.save();
            canvas.translate(img.centerX(), img.centerY());
            canvas.rotate(rotation);
            canvas.scale(s, s);
            canvas.translate(-bw / 2f, -bh / 2f);
            canvas.drawBitmap(bmp, 0, 0, paint);
            canvas.restore();

            Path quad = new Path();
            quad.moveTo(px(0), py(0));
            quad.lineTo(px(1), py(1));
            quad.lineTo(px(2), py(2));
            quad.lineTo(px(3), py(3));
            quad.close();
            outside.reset();
            outside.setFillType(Path.FillType.EVEN_ODD);
            outside.addRect(img, Path.Direction.CW);
            outside.addPath(quad);
            canvas.drawPath(outside, dim);
            canvas.drawPath(quad, line);
            float r = dp(10);
            for (int i = 0; i < 4; i++) {
                canvas.drawCircle(px(i), py(i), r, handle);
                canvas.drawCircle(px(i), py(i), r, line);
            }
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            if (bmp == null || img.width() <= 0) {
                return true;
            }
            float x = e.getX(), y = e.getY();
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN: {
                    float slop = dp(34);
                    drag = -1;
                    float best = slop;
                    for (int i = 0; i < 4; i++) {
                        float d = (float) Math.hypot(x - px(i), y - py(i));
                        if (d < best) {
                            best = d;
                            drag = i;
                        }
                    }
                    if (drag == -1) {
                        Path p = new Path();
                        p.moveTo(px(0), py(0));
                        p.lineTo(px(1), py(1));
                        p.lineTo(px(2), py(2));
                        p.lineTo(px(3), py(3));
                        p.close();
                        RectF bounds = new RectF();
                        p.computeBounds(bounds, true);
                        if (bounds.contains(x, y)) {
                            drag = 4;
                        }
                    }
                    lastX = x;
                    lastY = y;
                    getParent().requestDisallowInterceptTouchEvent(true);
                    return true;
                }
                case MotionEvent.ACTION_MOVE: {
                    if (drag == -1) {
                        return true;
                    }
                    float dx = (x - lastX) / img.width(), dy = (y - lastY) / img.height();
                    lastX = x;
                    lastY = y;
                    float[] n = q.clone();
                    if (drag == 4) {
                        // the whole frame moves, but stays inside the picture
                        float minX = 1, maxX = 0, minY = 1, maxY = 0;
                        for (int i = 0; i < 4; i++) {
                            minX = Math.min(minX, q[i * 2]);
                            maxX = Math.max(maxX, q[i * 2]);
                            minY = Math.min(minY, q[i * 2 + 1]);
                            maxY = Math.max(maxY, q[i * 2 + 1]);
                        }
                        dx = Math.max(-minX, Math.min(1 - maxX, dx));
                        dy = Math.max(-minY, Math.min(1 - maxY, dy));
                        for (int i = 0; i < 4; i++) {
                            n[i * 2] += dx;
                            n[i * 2 + 1] += dy;
                        }
                    } else {
                        // only this one corner moves
                        n[drag * 2] = Math.max(0, Math.min(1, q[drag * 2] + dx));
                        n[drag * 2 + 1] = Math.max(0, Math.min(1, q[drag * 2 + 1] + dy));
                    }
                    if (DocQuad.sane(n)) { // no crossed or squashed frames
                        System.arraycopy(n, 0, q, 0, 8);
                        invalidate();
                    }
                    return true;
                }
                default:
                    drag = -1;
                    return true;
            }
        }
    }
}

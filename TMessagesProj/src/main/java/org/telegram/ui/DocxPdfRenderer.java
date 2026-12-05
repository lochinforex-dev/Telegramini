package org.telegram.ui;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.pdf.PdfDocument;
import android.text.Layout;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.text.style.StyleSpan;
import android.text.style.UnderlineSpan;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.List;

/**
 * Draws a {@link DocxModel.Doc} into a PDF: text with bold, italic, underline, size, colour and alignment,
 * pictures and tables with borders. Works offline with Android's own PdfDocument.
 */
public final class DocxPdfRenderer {

    private static final int PW = 595;
    private static final int PH = 842;
    private static final int M = 56;
    private static final int CW = PW - 2 * M;
    private static final int BOTTOM = PH - M;
    private static final int MAX_PAGES = 500;
    private static final int MAX_PICTURES = 200;

    private final PdfDocument pdf = new PdfDocument();
    private final File src;
    private final float base;
    private final Paint bitmapPaint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
    private final Paint linePaint = new Paint();
    private final Paint fillPaint = new Paint();
    private PdfDocument.Page page;
    private Canvas canvas;
    private float y;
    private int pages;
    private int pictures;
    private boolean full;

    private DocxPdfRenderer(File src, float base) {
        this.src = src;
        this.base = base;
        linePaint.setStyle(Paint.Style.STROKE);
        linePaint.setStrokeWidth(0.6f);
        linePaint.setColor(0xFF7A7A7A);
        fillPaint.setStyle(Paint.Style.FILL);
    }

    /** Writes the PDF and returns the number of pages. */
    public static int render(File docxFile, DocxModel.Doc doc, File out) throws IOException {
        DocxPdfRenderer r = new DocxPdfRenderer(docxFile, doc.defaultSizePt);
        try {
            r.newPage();
            for (DocxModel.Block b : doc.blocks) {
                if (r.full) {
                    break;
                }
                if (b instanceof DocxModel.Para) {
                    r.paragraph((DocxModel.Para) b);
                } else if (b instanceof DocxModel.Table) {
                    r.table((DocxModel.Table) b);
                }
            }
            r.finish();
            try (FileOutputStream fo = new FileOutputStream(out)) {
                r.pdf.writeTo(fo);
            }
            return r.pages;
        } finally {
            r.pdf.close();
        }
    }

    public static int pictureCount(DocxModel.Doc doc) {
        return doc.pictures;
    }

    /* ---------------- pages ---------------- */

    private void finish() {
        if (page != null) {
            pdf.finishPage(page);
            page = null;
        }
    }

    private void newPage() {
        finish();
        if (pages >= MAX_PAGES) {
            full = true;
            // keep a valid page so that drawing calls do not crash
        }
        page = pdf.startPage(new PdfDocument.PageInfo.Builder(PW, PH, pages + 1).create());
        pages++;
        canvas = page.getCanvas();
        canvas.drawColor(Color.WHITE);
        y = M;
    }

    private void ensure(float height) {
        if (y + height > BOTTOM && y > M + 1) {
            newPage();
        }
    }

    /* ---------------- text ---------------- */

    private SpannableStringBuilder build(List<DocxModel.Seg> segs, boolean heading, SpannableStringBuilder into) {
        SpannableStringBuilder sb = into != null ? into : new SpannableStringBuilder();
        for (DocxModel.Seg s : segs) {
            if (s.image != null || s.pageBreak || s.text.isEmpty()) {
                continue;
            }
            int a = sb.length();
            sb.append(s.text);
            int b = sb.length();
            int style = (s.bold || heading ? Typeface.BOLD : 0) | (s.italic ? Typeface.ITALIC : 0);
            if (style != 0) {
                sb.setSpan(new StyleSpan(style), a, b, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            if (s.underline) {
                sb.setSpan(new UnderlineSpan(), a, b, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            if (s.color != 0) {
                sb.setSpan(new ForegroundColorSpan(s.color), a, b, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            if (!heading && s.sizePt > 0 && Math.abs(s.sizePt - base) > 0.1f) {
                sb.setSpan(new RelativeSizeSpan(s.sizePt / base), a, b, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
        }
        return sb;
    }

    private static Layout.Alignment alignment(int align) {
        return align == 1 ? Layout.Alignment.ALIGN_CENTER : align == 2 ? Layout.Alignment.ALIGN_OPPOSITE : Layout.Alignment.ALIGN_NORMAL;
    }

    private StaticLayout layout(CharSequence text, float size, int width, int align) {
        TextPaint tp = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        tp.setColor(Color.BLACK);
        tp.setTextSize(size);
        return StaticLayout.Builder.obtain(text, 0, text.length(), tp, Math.max(20, width))
                .setAlignment(alignment(align))
                .setLineSpacing(2f, 1f)
                .setIncludePad(false)
                .build();
    }

    /** Draws a text block at the current position, continuing on the next page when it does not fit. */
    private void drawText(CharSequence text, float size, float x, int width, int align) {
        if (text.length() == 0) {
            return;
        }
        StaticLayout l = layout(text, size, width, align);
        int lines = l.getLineCount();
        int line = 0;
        while (line < lines && !full) {
            float avail = BOTTOM - y;
            int top = l.getLineTop(line);
            int end = line - 1;
            while (end + 1 < lines && l.getLineBottom(end + 1) - top <= avail) {
                end++;
            }
            if (end < line) {
                if (y > M + 1) {
                    newPage();
                    continue;
                }
                end = line;
            }
            int bottom = l.getLineBottom(end);
            canvas.save();
            canvas.translate(x, y - top);
            canvas.clipRect(0, top, width, bottom + 2);
            l.draw(canvas);
            canvas.restore();
            y += bottom - top;
            line = end + 1;
            if (line < lines) {
                newPage();
            }
        }
    }

    private void paragraph(DocxModel.Para p) {
        if (p.pageBreakBefore && y > M + 1) {
            newPage();
        }
        final boolean heading = p.headingSize > 0;
        final float size = heading ? p.headingSize : base;
        if (p.spaceBefore > 0 && y > M + 1) {
            y += p.spaceBefore;
        } else if (heading && y > M + 1) {
            y += 6;
        }
        float indent = p.indentPt + (p.bullet ? 14f : 0f);
        if (indent > CW - 120) {
            indent = 0;
        }
        final int width = (int) (CW - indent);

        SpannableStringBuilder sb = new SpannableStringBuilder();
        if (p.bullet) {
            sb.append("•  ");
        }
        final int bulletLen = sb.length();
        for (DocxModel.Seg s : p.segs) {
            if (s.pageBreak) {
                flushText(sb, bulletLen, size, M + indent, width, p.align);
                sb = new SpannableStringBuilder();
                newPage();
            } else if (s.image != null) {
                flushText(sb, bulletLen, size, M + indent, width, p.align);
                sb = new SpannableStringBuilder();
                picture(s, p.align);
            } else {
                build(java.util.Collections.singletonList(s), heading, sb);
            }
        }
        flushText(sb, bulletLen, size, M + indent, width, p.align);
        if (!p.hasContent()) {
            y += size * 1.2f;
        }
        y += p.spaceAfter >= 0 ? p.spaceAfter : 4f;
    }

    private void flushText(SpannableStringBuilder sb, int bulletLen, float size, float x, int width, int align) {
        if (sb.length() > bulletLen) {
            drawText(sb, size, x, width, align);
        }
    }

    /* ---------------- pictures ---------------- */

    private void picture(DocxModel.Seg s, int align) {
        if (pictures >= MAX_PICTURES || full) {
            return;
        }
        byte[] data = DocxModel.readEntry(src, s.image, 25 * 1024 * 1024);
        if (data == null) {
            return;
        }
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(data, 0, data.length, o);
            if (o.outWidth <= 0 || o.outHeight <= 0) {
                return;
            }
            float w = s.imgWpt > 1 ? s.imgWpt : o.outWidth * 0.75f;
            float h = s.imgHpt > 1 ? s.imgHpt : w * o.outHeight / o.outWidth;
            if (w > CW) {
                h *= CW / w;
                w = CW;
            }
            float maxH = BOTTOM - M;
            if (h > maxH) {
                w *= maxH / h;
                h = maxH;
            }
            int sample = 1;
            while (o.outWidth / (sample * 2) >= w * 3 && sample < 16) {
                sample *= 2;
            }
            o.inJustDecodeBounds = false;
            o.inSampleSize = sample;
            Bitmap bmp = BitmapFactory.decodeByteArray(data, 0, data.length, o);
            if (bmp == null) {
                return;
            }
            ensure(h);
            float x = align == 1 ? M + (CW - w) / 2f : align == 2 ? M + CW - w : M;
            canvas.drawBitmap(bmp, null, new RectF(x, y, x + w, y + h), bitmapPaint);
            y += h + 4;
            pictures++;
            bmp.recycle();
        } catch (Throwable ignored) {
        }
    }

    /* ---------------- tables ---------------- */

    private void table(DocxModel.Table t) {
        if (t.rows.isEmpty()) {
            return;
        }
        int cols = t.grid.size();
        for (DocxModel.Row r : t.rows) {
            int c = 0;
            for (DocxModel.Cell cell : r.cells) {
                c += cell.span;
            }
            cols = Math.max(cols, c);
        }
        if (cols <= 0) {
            return;
        }
        float[] widths = new float[cols];
        float total = 0;
        for (int i = 0; i < cols; i++) {
            widths[i] = i < t.grid.size() ? Math.max(0f, t.grid.get(i)) : 0f;
            total += widths[i];
        }
        if (total <= 1f) {
            for (int i = 0; i < cols; i++) {
                widths[i] = (float) CW / cols;
            }
            total = CW;
        }
        if (total > CW) {
            float k = CW / total;
            for (int i = 0; i < cols; i++) {
                widths[i] *= k;
            }
        }
        final float pad = 4f;
        if (y > M + 1) {
            y += 4;
        }
        for (DocxModel.Row r : t.rows) {
            if (full) {
                return;
            }
            int n = r.cells.size();
            float[] cx = new float[n];
            float[] cwid = new float[n];
            StaticLayout[] layouts = new StaticLayout[n];
            float rowH = base * 1.2f + 2 * pad;
            int col = 0;
            float x = M;
            for (int i = 0; i < n; i++) {
                DocxModel.Cell cell = r.cells.get(i);
                float w = 0;
                for (int k = 0; k < cell.span && col + k < cols; k++) {
                    w += widths[col + k];
                }
                if (w < 12f) {
                    w = 12f;
                }
                cx[i] = x;
                cwid[i] = w;
                x += w;
                col += cell.span;
                SpannableStringBuilder sb = new SpannableStringBuilder();
                int align = 0;
                boolean first = true;
                for (DocxModel.Para p : cell.paras) {
                    if (!first) {
                        sb.append('\n');
                    }
                    if (first) {
                        align = p.align;
                    }
                    first = false;
                    if (p.bullet) {
                        sb.append("• ");
                    }
                    build(p.segs, p.headingSize > 0, sb);
                }
                if (sb.length() > 0) {
                    layouts[i] = layout(sb, base, (int) (w - 2 * pad), align);
                    rowH = Math.max(rowH, layouts[i].getHeight() + 2 * pad);
                }
            }
            rowH = Math.min(rowH, BOTTOM - M);
            ensure(rowH);
            for (int i = 0; i < n; i++) {
                DocxModel.Cell cell = r.cells.get(i);
                if (cell.fill != 0) {
                    fillPaint.setColor(cell.fill);
                    canvas.drawRect(cx[i], y, cx[i] + cwid[i], y + rowH, fillPaint);
                }
                canvas.drawRect(cx[i], y, cx[i] + cwid[i], y + rowH, linePaint);
                if (layouts[i] != null) {
                    canvas.save();
                    canvas.translate(cx[i] + pad, y + pad);
                    canvas.clipRect(0, 0, cwid[i] - 2 * pad, rowH - 2 * pad + 1);
                    layouts[i].draw(canvas);
                    canvas.restore();
                }
            }
            y += rowH;
        }
        y += 8;
    }
}

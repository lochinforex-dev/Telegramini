package org.telegram.ui;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * PDF -> Word: puts the text lines, pictures and (guessed) tables of a PDF into a .docx.
 * Pure Java, no Android classes. Tables are found from the way the text is lined up in columns.
 */
public final class AssistantPdfWord {

    private AssistantPdfWord() {
    }

    public static class Result {
        public byte[] docx;
        public int pictures;
        public int tables;
        public int textLines;
    }

    private abstract static class Item {
        double top;
    }

    private static class Cell {
        double x, xEnd;
        String text;
    }

    private static class Row extends Item {
        double y, fs;
        List<Cell> cells = new ArrayList<>();

        String joined() {
            StringBuilder sb = new StringBuilder();
            for (Cell c : cells) {
                if (sb.length() > 0) {
                    sb.append("  ");
                }
                sb.append(c.text);
            }
            return sb.toString();
        }
    }

    private static class Pic extends Item {
        AssistantDocs.RichImage img;
    }

    // output blocks
    private abstract static class Block {
    }

    private static class ParaBlock extends Block {
        String text;
        double fs;
        boolean bold;
    }

    private static class TableBlock extends Block {
        List<List<String>> rows = new ArrayList<>();
        double[] widths; // pt
    }

    private static class PicBlock extends Block {
        AssistantDocs.RichImage img;
    }

    private static class BreakBlock extends Block {
    }

    /* ---------------- layout ---------------- */

    public static Result convert(AssistantDocs.RichResult rich) throws IOException {
        Result res = new Result();
        // typical font size of the document
        List<Double> sizes = new ArrayList<>();
        for (AssistantDocs.RichPage p : rich.pages) {
            for (AssistantDocs.RichLine l : p.lines) {
                if (!l.frags.isEmpty()) {
                    sizes.add(l.fs);
                }
            }
        }
        Collections.sort(sizes);
        final double median = sizes.isEmpty() ? 11 : Math.max(6, Math.min(30, sizes.get(sizes.size() / 2)));

        List<Block> blocks = new ArrayList<>();
        boolean first = true;
        for (AssistantDocs.RichPage page : rich.pages) {
            if (!first) {
                blocks.add(new BreakBlock());
            }
            first = false;
            List<Item> items = new ArrayList<>();
            for (AssistantDocs.RichLine l : page.lines) {
                Row r = rowOf(l);
                if (r != null) {
                    items.add(r);
                    res.textLines++;
                }
            }
            for (AssistantDocs.RichImage im : page.images) {
                Pic p = new Pic();
                p.img = im;
                p.top = im.y + im.h;
                items.add(p);
            }
            Collections.sort(items, new Comparator<Item>() {
                @Override
                public int compare(Item a, Item b) {
                    return Double.compare(b.top, a.top);
                }
            });
            layoutPage(items, blocks, median);
        }
        for (Block b : blocks) {
            if (b instanceof PicBlock) {
                res.pictures++;
            } else if (b instanceof TableBlock) {
                res.tables++;
            }
        }
        res.docx = writeDocx(blocks, median);
        return res;
    }

    private static Row rowOf(AssistantDocs.RichLine l) {
        List<AssistantDocs.RichFrag> frags = new ArrayList<>(l.frags);
        Collections.sort(frags, new Comparator<AssistantDocs.RichFrag>() {
            @Override
            public int compare(AssistantDocs.RichFrag a, AssistantDocs.RichFrag b) {
                return Double.compare(a.x, b.x);
            }
        });
        Row row = new Row();
        row.y = l.y;
        double fsMax = 0;
        Cell cur = null;
        AssistantDocs.RichFrag prev = null;
        for (AssistantDocs.RichFrag f : frags) {
            if (f.text == null || f.text.isEmpty()) {
                continue;
            }
            fsMax = Math.max(fsMax, f.fs);
            double fs = Math.max(f.fs, 1);
            if (prev != null) {
                double gap = f.x - (prev.x + prev.w);
                if (gap > Math.max(0.45 * fs, 3.5)) {
                    cur = null;
                } else if (cur != null && gap > 0.18 * fs && !cur.text.endsWith(" ") && !f.text.startsWith(" ")) {
                    cur.text += " ";
                }
            }
            if (cur == null) {
                cur = new Cell();
                cur.x = f.x;
                cur.text = "";
                row.cells.add(cur);
            }
            cur.text += f.text;
            cur.xEnd = f.x + f.w;
            prev = f;
        }
        for (int i = row.cells.size() - 1; i >= 0; i--) {
            row.cells.get(i).text = row.cells.get(i).text.trim();
            if (row.cells.get(i).text.isEmpty()) {
                row.cells.remove(i);
            }
        }
        if (row.cells.isEmpty()) {
            return null;
        }
        row.fs = fsMax <= 0 ? 10 : fsMax;
        row.top = row.y + row.fs * 0.8;
        return row;
    }

    private static void layoutPage(List<Item> items, List<Block> out, double median) {
        List<Row> textRun = new ArrayList<>();
        int i = 0;
        while (i < items.size()) {
            Item it = items.get(i);
            if (it instanceof Pic) {
                flushText(textRun, out, median);
                PicBlock pb = new PicBlock();
                pb.img = ((Pic) it).img;
                out.add(pb);
                i++;
                continue;
            }
            Row r = (Row) it;
            if (r.cells.size() >= 2) {
                int j = i;
                List<Row> run = new ArrayList<>();
                while (j < items.size() && items.get(j) instanceof Row) {
                    Row q = (Row) items.get(j);
                    if (q.cells.size() < 2) {
                        break;
                    }
                    if (!run.isEmpty()) {
                        Row last = run.get(run.size() - 1);
                        if (last.y - q.y > 3.2 * Math.max(last.fs, q.fs)) {
                            break;
                        }
                    }
                    run.add(q);
                    j++;
                }
                TableBlock tb = tableOf(run);
                if (tb != null) {
                    flushText(textRun, out, median);
                    out.add(tb);
                    i = j;
                    continue;
                }
            }
            textRun.add(r);
            i++;
        }
        flushText(textRun, out, median);
    }

    /** Tries to see the rows as a table. Returns null when they do not line up in columns. */
    private static TableBlock tableOf(List<Row> run) {
        if (run.size() < 2) {
            return null;
        }
        List<Double> xs = new ArrayList<>();
        for (Row r : run) {
            for (Cell c : r.cells) {
                xs.add(c.x);
            }
        }
        Collections.sort(xs);
        List<double[]> clusters = new ArrayList<>(); // {start, sum, count}
        for (double x : xs) {
            double[] last = clusters.isEmpty() ? null : clusters.get(clusters.size() - 1);
            if (last != null && x - last[0] <= 12) {
                last[1] += x;
                last[2] += 1;
            } else {
                clusters.add(new double[]{x, x, 1});
            }
        }
        int cols = clusters.size();
        if (cols < 2 || cols > 12) {
            return null;
        }
        double[] colX = new double[cols];
        for (int c = 0; c < cols; c++) {
            colX[c] = clusters.get(c)[1] / clusters.get(c)[2];
        }
        // at least three rows, or two rows with three columns
        if (run.size() < 3 && cols < 3) {
            return null;
        }
        // every column must hold text in at least half of the rows, or the "table" is just scattered words
        int[] filled = new int[cols];
        TableBlock tb = new TableBlock();
        double right = 0;
        for (Row r : run) {
            String[] cells = new String[cols];
            for (Cell c : r.cells) {
                int best = 0;
                double bd = Double.MAX_VALUE;
                for (int k = 0; k < cols; k++) {
                    double dd = Math.abs(c.x - colX[k]);
                    if (dd < bd) {
                        bd = dd;
                        best = k;
                    }
                }
                cells[best] = cells[best] == null ? c.text : cells[best] + " " + c.text;
                right = Math.max(right, c.xEnd);
            }
            List<String> row = new ArrayList<>();
            for (int k = 0; k < cols; k++) {
                row.add(cells[k] == null ? "" : cells[k]);
                if (cells[k] != null) {
                    filled[k]++;
                }
            }
            tb.rows.add(row);
        }
        for (int k = 0; k < cols; k++) {
            if (filled[k] * 2 < run.size()) {
                return null;
            }
        }
        tb.widths = new double[cols];
        for (int k = 0; k < cols; k++) {
            double end = k + 1 < cols ? colX[k + 1] : Math.max(right, colX[k] + 40);
            // wide enough for the longest text of the column in Word's font
            int longest = 0;
            for (List<String> row : tb.rows) {
                longest = Math.max(longest, row.get(k).length());
            }
            tb.widths[k] = Math.max(Math.max(30, end - colX[k]), longest * run.get(0).fs * 0.6 + 14);
        }
        return tb;
    }

    private static void flushText(List<Row> rows, List<Block> out, double median) {
        if (rows.isEmpty()) {
            return;
        }
        StringBuilder cur = new StringBuilder();
        double curFs = 0;
        Row prev = null;
        String prevText = null;
        for (Row r : rows) {
            String t = r.joined().trim();
            if (t.isEmpty()) {
                continue;
            }
            if (prev != null) {
                boolean endsSentence = prevText.matches(".*[.!?:;»”\"]$");
                boolean shortPrev = prevText.length() < 45;
                boolean bigGap = prev.y - r.y > 1.7 * Math.max(prev.fs, r.fs);
                boolean sizeChange = Math.abs(prev.fs - r.fs) > 0.15 * Math.max(prev.fs, r.fs);
                if (endsSentence || shortPrev || bigGap || sizeChange) {
                    addPara(out, cur.toString(), curFs, median);
                    cur.setLength(0);
                } else {
                    cur.append(' ');
                }
            }
            if (cur.length() == 0) {
                curFs = r.fs;
            }
            cur.append(t);
            prev = r;
            prevText = t;
        }
        if (cur.length() > 0) {
            addPara(out, cur.toString(), curFs, median);
        }
        rows.clear();
    }

    private static void addPara(List<Block> out, String text, double fs, double median) {
        ParaBlock p = new ParaBlock();
        p.text = text;
        p.fs = fs;
        p.bold = fs >= median * 1.2;
        out.add(p);
    }

    /* ---------------- writing .docx ---------------- */

    private static final long EMU_PER_PT = 12700L;
    private static final double MAX_PIC_WIDTH_PT = 480;

    private static String esc(String s) {
        StringBuilder sb = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '&') {
                sb.append("&amp;");
            } else if (c == '<') {
                sb.append("&lt;");
            } else if (c == '>') {
                sb.append("&gt;");
            } else if (c == '"') {
                sb.append("&quot;");
            } else if (c < 0x20 && c != '\t' && c != '\n') {
                // not allowed in XML
            } else if (c == '￾' || c == '￿') {
                // not allowed in XML
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private static int halfPoints(double fs, double median) {
        double v = fs <= 0 ? median : fs;
        return (int) Math.max(14, Math.min(72, Math.round(v * 2)));
    }

    private static String run(String text, double fs, boolean bold, double median) {
        return "<w:r><w:rPr>" + (bold ? "<w:b/>" : "") + "<w:sz w:val=\"" + halfPoints(fs, median) + "\"/><w:szCs w:val=\""
                + halfPoints(fs, median) + "\"/></w:rPr><w:t xml:space=\"preserve\">" + esc(text) + "</w:t></w:r>";
    }

    private static byte[] writeDocx(List<Block> blocks, double median) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        ZipOutputStream z = new ZipOutputStream(bos);
        StringBuilder body = new StringBuilder();
        StringBuilder rels = new StringBuilder();
        boolean png = false;
        boolean jpeg = false;
        int pic = 0;
        List<byte[]> media = new ArrayList<>();
        List<String> mediaNames = new ArrayList<>();

        for (Block b : blocks) {
            if (b instanceof BreakBlock) {
                body.append("<w:p><w:r><w:br w:type=\"page\"/></w:r></w:p>");
            } else if (b instanceof ParaBlock) {
                ParaBlock p = (ParaBlock) b;
                body.append("<w:p><w:pPr><w:spacing w:after=\"120\"/></w:pPr>").append(run(p.text, p.fs, p.bold, median)).append("</w:p>");
            } else if (b instanceof PicBlock) {
                AssistantDocs.RichImage im = ((PicBlock) b).img;
                pic++;
                String name = "image" + pic + "." + (im.ext.equals("jpeg") ? "jpeg" : "png");
                if (im.ext.equals("jpeg")) {
                    jpeg = true;
                } else {
                    png = true;
                }
                media.add(im.data);
                mediaNames.add(name);
                rels.append("<Relationship Id=\"rIdImg").append(pic)
                        .append("\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/image\" Target=\"media/")
                        .append(name).append("\"/>");
                double w = im.w;
                double h = im.h;
                if (w > MAX_PIC_WIDTH_PT) {
                    h *= MAX_PIC_WIDTH_PT / w;
                    w = MAX_PIC_WIDTH_PT;
                }
                long cx = Math.max(1, Math.round(w * EMU_PER_PT));
                long cy = Math.max(1, Math.round(h * EMU_PER_PT));
                body.append("<w:p><w:r><w:drawing><wp:inline distT=\"0\" distB=\"0\" distL=\"0\" distR=\"0\">")
                        .append("<wp:extent cx=\"").append(cx).append("\" cy=\"").append(cy).append("\"/>")
                        .append("<wp:docPr id=\"").append(pic).append("\" name=\"Picture ").append(pic).append("\"/>")
                        .append("<a:graphic xmlns:a=\"http://schemas.openxmlformats.org/drawingml/2006/main\">")
                        .append("<a:graphicData uri=\"http://schemas.openxmlformats.org/drawingml/2006/picture\">")
                        .append("<pic:pic xmlns:pic=\"http://schemas.openxmlformats.org/drawingml/2006/picture\">")
                        .append("<pic:nvPicPr><pic:cNvPr id=\"").append(pic).append("\" name=\"").append(name).append("\"/><pic:cNvPicPr/></pic:nvPicPr>")
                        .append("<pic:blipFill><a:blip r:embed=\"rIdImg").append(pic).append("\"/><a:stretch><a:fillRect/></a:stretch></pic:blipFill>")
                        .append("<pic:spPr><a:xfrm><a:off x=\"0\" y=\"0\"/><a:ext cx=\"").append(cx).append("\" cy=\"").append(cy).append("\"/></a:xfrm>")
                        .append("<a:prstGeom prst=\"rect\"><a:avLst/></a:prstGeom></pic:spPr></pic:pic></a:graphicData></a:graphic>")
                        .append("</wp:inline></w:drawing></w:r></w:p>");
            } else if (b instanceof TableBlock) {
                TableBlock t = (TableBlock) b;
                double total = 0;
                for (double w : t.widths) {
                    total += w;
                }
                double k = total > 480 ? 480 / total : 1;
                body.append("<w:tbl><w:tblPr><w:tblW w:w=\"0\" w:type=\"auto\"/><w:tblBorders>");
                for (String side : new String[]{"top", "left", "bottom", "right", "insideH", "insideV"}) {
                    body.append("<w:").append(side).append(" w:val=\"single\" w:sz=\"4\" w:space=\"0\" w:color=\"808080\"/>");
                }
                body.append("</w:tblBorders><w:tblLayout w:type=\"fixed\"/></w:tblPr><w:tblGrid>");
                for (double w : t.widths) {
                    body.append("<w:gridCol w:w=\"").append(Math.round(w * k * 20)).append("\"/>");
                }
                body.append("</w:tblGrid>");
                for (List<String> row : t.rows) {
                    body.append("<w:tr>");
                    for (int c = 0; c < row.size(); c++) {
                        body.append("<w:tc><w:tcPr><w:tcW w:w=\"").append(Math.round(t.widths[c] * k * 20))
                                .append("\" w:type=\"dxa\"/></w:tcPr><w:p>");
                        if (!row.get(c).isEmpty()) {
                            body.append(run(row.get(c), median, false, median));
                        }
                        body.append("</w:p></w:tc>");
                    }
                    body.append("</w:tr>");
                }
                body.append("</w:tbl><w:p/>");
            }
        }
        if (body.length() == 0) {
            body.append("<w:p/>");
        }

        put(z, "[Content_Types].xml", "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
                + "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">"
                + "<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>"
                + "<Default Extension=\"xml\" ContentType=\"application/xml\"/>"
                + (png ? "<Default Extension=\"png\" ContentType=\"image/png\"/>" : "")
                + (jpeg ? "<Default Extension=\"jpeg\" ContentType=\"image/jpeg\"/>" : "")
                + "<Override PartName=\"/word/document.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml\"/>"
                + "</Types>");
        put(z, "_rels/.rels", "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
                + "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">"
                + "<Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument\" Target=\"word/document.xml\"/>"
                + "</Relationships>");
        put(z, "word/_rels/document.xml.rels", "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
                + "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">" + rels + "</Relationships>");
        put(z, "word/document.xml", "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
                + "<w:document xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\""
                + " xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\""
                + " xmlns:wp=\"http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing\"><w:body>"
                + body
                + "<w:sectPr><w:pgSz w:w=\"11906\" w:h=\"16838\"/>"
                + "<w:pgMar w:top=\"1134\" w:right=\"1134\" w:bottom=\"1134\" w:left=\"1134\" w:header=\"708\" w:footer=\"708\" w:gutter=\"0\"/>"
                + "</w:sectPr></w:body></w:document>");
        for (int i = 0; i < media.size(); i++) {
            z.putNextEntry(new ZipEntry("word/media/" + mediaNames.get(i)));
            z.write(media.get(i));
            z.closeEntry();
        }
        z.close();
        return bos.toByteArray();
    }

    private static void put(ZipOutputStream z, String name, String content) throws IOException {
        z.putNextEntry(new ZipEntry(name));
        z.write(content.getBytes(StandardCharsets.UTF_8));
        z.closeEntry();
    }
}

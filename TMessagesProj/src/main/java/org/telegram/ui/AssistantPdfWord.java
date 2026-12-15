package org.telegram.ui;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * PDF -> Word: puts the text, pictures and (guessed) tables of a PDF into a .docx and keeps the look of the page:
 * margins, alignment (left, centre, right, justified), indents, lists, bold / italic, font size and family, space
 * between paragraphs, two-column pages, headers, footers and page numbers.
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

    /* ---------------- model ---------------- */

    private static final int LEFT = 0, CENTER = 1, RIGHT = 2;

    private static class Seg {
        String t;
        boolean b, i;
        double fs;
        int fam;

        Seg(String t, boolean b, boolean i, double fs, int fam) {
            this.t = t;
            this.b = b;
            this.i = i;
            this.fs = fs;
            this.fam = fam;
        }

        boolean sameStyle(Seg o) {
            return b == o.b && i == o.i && fam == o.fam && Math.abs(fs - o.fs) < 0.6;
        }
    }

    private abstract static class Item {
        double top;
    }

    private static class Cell {
        double x, xEnd;
        List<Seg> segs = new ArrayList<>();

        String text() {
            StringBuilder sb = new StringBuilder();
            for (Seg s : segs) {
                sb.append(s.t);
            }
            return sb.toString();
        }

        void add(String t, boolean b, boolean i, double fs, int fam) {
            if (t.isEmpty()) {
                return;
            }
            Seg n = new Seg(t, b, i, fs, fam);
            if (!segs.isEmpty() && segs.get(segs.size() - 1).sameStyle(n)) {
                segs.get(segs.size() - 1).t += t;
            } else {
                segs.add(n);
            }
        }

        void trim() {
            while (!segs.isEmpty()) {
                Seg f = segs.get(0);
                String t = ltrim(f.t);
                if (t.isEmpty()) {
                    segs.remove(0);
                } else {
                    f.t = t;
                    break;
                }
            }
            while (!segs.isEmpty()) {
                Seg l = segs.get(segs.size() - 1);
                String t = rtrim(l.t);
                if (t.isEmpty()) {
                    segs.remove(segs.size() - 1);
                } else {
                    l.t = t;
                    break;
                }
            }
        }

        boolean allBold() {
            if (segs.isEmpty()) {
                return false;
            }
            for (Seg s : segs) {
                if (!s.b && s.t.trim().length() > 0) {
                    return false;
                }
            }
            return true;
        }
    }

    private static String ltrim(String s) {
        int i = 0;
        while (i < s.length() && (s.charAt(i) == ' ' || s.charAt(i) == ' ' || s.charAt(i) == '\t')) {
            i++;
        }
        return s.substring(i);
    }

    private static String rtrim(String s) {
        int e = s.length();
        while (e > 0 && (s.charAt(e - 1) == ' ' || s.charAt(e - 1) == ' ' || s.charAt(e - 1) == '\t')) {
            e--;
        }
        return s.substring(0, e);
    }

    private static class Row extends Item {
        double y, fs;
        List<Cell> cells = new ArrayList<>();
        // list item: marker ("•", "1.") and the x where the text after it starts (0 when unknown)
        String marker;
        double textX;
        int align = LEFT;
        double colL = -1, colR = -1; // the column the line belongs to (-1: the whole text area)

        double x() {
            return cells.get(0).x;
        }

        double xEnd() {
            return cells.get(cells.size() - 1).xEnd;
        }

        String joined() {
            StringBuilder sb = new StringBuilder();
            for (Cell c : cells) {
                if (sb.length() > 0) {
                    sb.append("  ");
                }
                sb.append(c.text());
            }
            return sb.toString();
        }

        Row copyWith(List<Cell> cs) {
            Row r = new Row();
            r.y = y;
            r.fs = fs;
            r.top = top;
            r.cells = cs;
            r.colL = colL;
            r.colR = colR;
            return r;
        }
    }

    private static class Pic extends Item {
        AssistantDocs.RichImage img;
    }

    // output blocks
    private abstract static class Block {
    }

    private static class Para extends Block {
        List<Seg> segs = new ArrayList<>();
        List<Cell> tabCells; // when the line has several parts placed with tabs
        int align = LEFT;
        boolean justify;
        double left, first, hanging; // indents in pt (relative to the page margin)
        double before, leading;
        String marker;
        double fs;
        boolean heading;
    }

    private static class TableBlock extends Block {
        List<List<String>> rows = new ArrayList<>();
        List<boolean[]> bold = new ArrayList<>();
        double[] widths; // pt
        double indent;
        boolean[] numeric;
    }

    private static class PicBlock extends Block {
        AssistantDocs.RichImage img;
        int align = LEFT;
        double indent;
    }

    private static class BreakBlock extends Block {
    }

    private static class Ctx {
        double pageW = 595, pageH = 842;
        double left, right; // text area on the page
        double top = -1, bottom = -1; // body text area, from the page edges
        double slack = 8; // a little extra room on the right, so that Word's own letter widths do not wrap the lines
        double median = 11;
        int family = 0;

        double width() {
            return Math.max(100, right - left);
        }
    }

    private static class HF {
        List<Row> rows = new ArrayList<>();
    }

    /* ---------------- layout ---------------- */

    public static Result convert(AssistantDocs.RichResult rich) throws IOException {
        Result res = new Result();
        Ctx cx = new Ctx();

        // rows of every page
        List<List<Row>> pageRows = new ArrayList<>();
        List<List<AssistantDocs.RichImage>> pageImgs = new ArrayList<>();
        List<Double> sizes = new ArrayList<>();
        int[] famVotes = new int[3];
        for (AssistantDocs.RichPage page : rich.pages) {
            List<Row> rows = new ArrayList<>();
            for (AssistantDocs.RichLine l : page.lines) {
                Row r = rowOf(l);
                if (r != null) {
                    rows.add(r);
                    res.textLines++;
                    sizes.add(r.fs);
                    for (Cell c : r.cells) {
                        for (Seg s : c.segs) {
                            famVotes[s.fam] += s.t.length();
                        }
                    }
                }
            }
            pageRows.add(mergeSameLine(rows));
            pageImgs.add(page.images);
        }
        Collections.sort(sizes);
        cx.median = sizes.isEmpty() ? 11 : Math.max(6, Math.min(30, sizes.get(sizes.size() / 2)));
        cx.family = famVotes[1] > famVotes[0] && famVotes[1] >= famVotes[2] ? 1 : famVotes[2] > famVotes[0] ? 2 : 0;
        if (!rich.pages.isEmpty()) {
            cx.pageW = rich.pages.get(0).width;
            cx.pageH = rich.pages.get(0).height;
        }
        measureArea(pageRows, cx);

        // headers, footers and page numbers
        HF header = new HF();
        HF footer = new HF();
        List<List<Row>> snapshot = new ArrayList<>();
        for (List<Row> rows : pageRows) {
            snapshot.add(new ArrayList<>(rows));
        }
        for (int p = 0; p < pageRows.size(); p++) {
            findHeaderFooter(pageRows, snapshot, p, cx, header, footer);
        }

        double bodyTop = 0, bodyBottom = 1e9;
        for (int p = 0; p < pageRows.size(); p++) {
            for (Row r : pageRows.get(p)) {
                classify(r, cx);
                bodyTop = Math.max(bodyTop, r.top);
                bodyBottom = Math.min(bodyBottom, r.y - 0.25 * r.fs);
            }
            for (AssistantDocs.RichImage im : pageImgs.get(p)) {
                bodyTop = Math.max(bodyTop, im.y + im.h);
                bodyBottom = Math.min(bodyBottom, im.y);
            }
        }
        if (bodyTop > 0 && bodyBottom < 1e8 && bodyTop > bodyBottom) {
            cx.top = Math.max(14, Math.min(cx.pageH * 0.4, cx.pageH - bodyTop - 2));
            cx.bottom = Math.max(14, Math.min(cx.pageH * 0.4, bodyBottom - 12));
        }

        List<Block> blocks = new ArrayList<>();
        for (int p = 0; p < pageRows.size(); p++) {
            if (p > 0) {
                blocks.add(new BreakBlock());
            }
            List<Item> items = new ArrayList<>();
            items.addAll(pageRows.get(p));
            for (AssistantDocs.RichImage im : pageImgs.get(p)) {
                Pic pc = new Pic();
                pc.img = im;
                pc.top = im.y + im.h;
                items.add(pc);
            }
            Collections.sort(items, new Comparator<Item>() {
                @Override
                public int compare(Item a, Item b) {
                    return Double.compare(b.top, a.top);
                }
            });
            items = columnsOrder(items, cx);
            layoutPage(items, blocks, cx);
        }
        for (Block b : blocks) {
            if (b instanceof PicBlock) {
                res.pictures++;
            } else if (b instanceof TableBlock) {
                res.tables++;
            }
        }
        res.docx = writeDocx(blocks, cx, header, footer);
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
            String text = f.text;
            if (prev != null) {
                double gap = f.x - (prev.x + prev.w);
                if (gap > Math.max(0.9 * fs, 7)) {
                    cur = null;
                } else if (cur != null && gap > 0.18 * fs && !cur.text().endsWith(" ") && !text.startsWith(" ")) {
                    Seg last = cur.segs.get(cur.segs.size() - 1);
                    cur.add(" ", last.b, last.i, last.fs, last.fam);
                }
            }
            if (cur == null) {
                cur = new Cell();
                cur.x = f.x;
                row.cells.add(cur);
                text = ltrim(text);
            }
            cur.add(text, f.bold, f.italic, f.fs, f.family);
            cur.xEnd = f.x + f.w;
            prev = f;
        }
        for (int i = row.cells.size() - 1; i >= 0; i--) {
            row.cells.get(i).trim();
            if (row.cells.get(i).segs.isEmpty()) {
                row.cells.remove(i);
            }
        }
        if (row.cells.isEmpty()) {
            return null;
        }
        // bullets drawn with a symbol font come out as control or private-use characters
        for (Cell c : row.cells) {
            String t = c.text();
            if (t.length() <= 2 && t.matches("[\\u007f\\u0080-\\u009f\\uE000-\\uF8FF\\u2022]+")) {
                Seg f0 = c.segs.get(0);
                c.segs.clear();
                c.segs.add(new Seg("\u2022", false, false, f0.fs, f0.fam));
            }
        }
        row.fs = fsMax <= 0 ? 10 : fsMax;
        row.top = row.y + row.fs * 0.8;
        return row;
    }

    /**
     * PDF writers often draw the left and the right column (or the cells of a table) one after another, so that the parts
     * of one line come as separate lines with the same height. They are put back into one line here.
     */
    private static List<Row> mergeSameLine(List<Row> rows) {
        List<Row> sorted = new ArrayList<>(rows);
        Collections.sort(sorted, new Comparator<Row>() {
            @Override
            public int compare(Row a, Row b) {
                return Double.compare(b.y, a.y);
            }
        });
        List<Row> out = new ArrayList<>();
        for (Row r : sorted) {
            Row target = null;
            for (int i = out.size() - 1; i >= 0 && i >= out.size() - 6; i--) {
                Row o = out.get(i);
                if (Math.abs(o.y - r.y) <= 0.3 * Math.max(o.fs, r.fs) && Math.abs(o.fs - r.fs) <= 0.3 * Math.max(o.fs, r.fs)
                        && !overlaps(o, r)) {
                    target = o;
                    break;
                }
            }
            if (target == null) {
                out.add(r);
            } else {
                List<Cell> all = new ArrayList<>(target.cells);
                all.addAll(r.cells);
                Collections.sort(all, new Comparator<Cell>() {
                    @Override
                    public int compare(Cell a, Cell b) {
                        return Double.compare(a.x, b.x);
                    }
                });
                target.cells = all;
                target.fs = Math.max(target.fs, r.fs);
                target.top = Math.max(target.top, r.top);
            }
        }
        return out;
    }

    private static boolean overlaps(Row a, Row b) {
        for (Cell x : a.cells) {
            for (Cell y : b.cells) {
                if (x.x < y.xEnd - 1 && y.x < x.xEnd - 1) {
                    return true;
                }
            }
        }
        return false;
    }

    /** The text area of the pages (where the body text starts and ends on the left and on the right). */
    private static void measureArea(List<List<Row>> pages, Ctx cx) {
        List<Double> lefts = new ArrayList<>();
        List<Double> rights = new ArrayList<>();
        double minX = 1e9, maxE = 0;
        for (List<Row> rows : pages) {
            for (Row r : rows) {
                minX = Math.min(minX, r.x());
                maxE = Math.max(maxE, r.xEnd());
                if (r.xEnd() - r.x() >= 0.3 * cx.pageW) {
                    lefts.add(r.x());
                    rights.add(r.xEnd());
                }
            }
        }
        if (lefts.size() < 3) {
            lefts.clear();
            rights.clear();
            for (List<Row> rows : pages) {
                for (Row r : rows) {
                    lefts.add(r.x());
                    rights.add(r.xEnd());
                }
            }
        }
        if (lefts.isEmpty()) {
            cx.left = 56;
            cx.right = cx.pageW - 56;
            cx.slack = 8;
            return;
        }
        Collections.sort(lefts);
        Collections.sort(rights);
        double l = lefts.get((int) Math.floor((lefts.size() - 1) * 0.10));
        double r = rights.get((int) Math.ceil((rights.size() - 1) * 0.97));
        l = Math.max(0, Math.min(l, minX == 1e9 ? l : Math.max(minX, l - 400)));
        cx.left = Math.max(18, Math.min(l, cx.pageW * 0.3));
        cx.right = Math.min(cx.pageW - 18, Math.max(r, cx.left + 100));
        cx.slack = Math.max(6, Math.min(14, 0.02 * cx.width()));
    }

    private static final Pattern PAGE_NUMBER = Pattern.compile(
            "^[\\-\\u2013\\u2014\\s]*(?:(?:page|bet|\\u0441\\u0442\\u0440\\.?|\\u0441\\u0442\\u0440\\u0430\\u043d\\u0438\\u0446\\u0430)\\s*)?\\d{1,4}"
                    + "(?:\\s*(?:of|/|\\u0438\\u0437|dan)\\s*\\d{1,4})?[\\-\\u2013\\u2014\\s]*$", Pattern.CASE_INSENSITIVE);

    private static String norm(String t) {
        return t.replaceAll("\\d+", "#").replaceAll("\\s+", " ").trim().toLowerCase(java.util.Locale.ROOT);
    }

    /** Moves repeated top / bottom lines and page numbers out of the body (they become the Word header and footer). */
    private static void findHeaderFooter(List<List<Row>> pages, List<List<Row>> all, int p, Ctx cx, HF header, HF footer) {
        List<Row> rows = pages.get(p);
        double zone = Math.max(36, cx.pageH * 0.085);
        for (int i = rows.size() - 1; i >= 0; i--) {
            Row r = rows.get(i);
            boolean top = r.y > cx.pageH - zone;
            boolean bottom = r.y < zone;
            if (!top && !bottom) {
                continue;
            }
            String text = r.joined();
            boolean number = PAGE_NUMBER.matcher(text).matches();
            boolean repeated = false;
            if (!number && pages.size() >= 2) {
                String n = norm(text);
                int hits = 0;
                for (int q = 0; q < all.size(); q++) {
                    for (Row o : all.get(q)) {
                        boolean oTop = o.y > cx.pageH - zone;
                        boolean oBottom = o.y < zone;
                        if (((top && oTop) || (bottom && oBottom)) && norm(o.joined()).equals(n)) {
                            hits++;
                            break;
                        }
                    }
                }
                repeated = hits >= Math.max(2, (int) Math.ceil(pages.size() * 0.5));
            }
            if (number || repeated) {
                HF hf = top ? header : footer;
                boolean have = false;
                for (Row o : hf.rows) {
                    if (Math.abs(o.y - r.y) < 3) {
                        have = true;
                    }
                }
                if (!have) {
                    hf.rows.add(r);
                }
                rows.remove(i);
            }
        }
    }

    private static final Pattern MARKER_ONLY = Pattern.compile(
            "^(?:[\\u2022\\u25AA\\u25CF\\u25E6\\u2023\\u2043\\u2219\\u00B7\\u25A0\\u25AB\\u25CB\\u2013\\u2014*\\-]|\\(?\\d{1,3}[.)]|\\(?[a-z][.)])$");
    private static final Pattern MARKER_INLINE = Pattern.compile(
            "^((?:[\\u2022\\u25AA\\u25CF\\u25E6\\u2023\\u2043\\u2219\\u00B7\\u25A0\\u25AB\\u25CB\\u2013\\u2014*\\-]|\\(?\\d{1,3}[.)]|\\d{1,2}(?:\\.\\d{1,2})+\\.?|\\(?[a-z][.)]))\\s+(\\S.*)$");

    /** Alignment of the line and list markers. */
    private static void classify(Row r, Ctx cx) {
        double W = cx.width();
        boolean heading = r.fs >= cx.median * 1.15;
        // list marker standing alone in the first cell
        if (!heading && r.cells.size() >= 2) {
            Cell c0 = r.cells.get(0);
            String t0 = c0.text().trim();
            Cell c1 = r.cells.get(1);
            boolean bareDigit = t0.matches("\\d{1,2}") && c1.x - c0.xEnd < 3 * r.fs && c1.text().length() > 3 && r.cells.size() == 2;
            if ((MARKER_ONLY.matcher(t0).matches() || bareDigit) && c1.x - c0.xEnd < Math.max(3 * r.fs, 40) && c0.x - cx.left < 0.45 * W) {
                r.marker = t0;
                r.textX = c1.x;
                r.cells.remove(0);
            }
        }
        if (r.marker == null && !heading) {
            Cell c0 = r.cells.get(0);
            Matcher m = MARKER_INLINE.matcher(c0.text());
            if (m.matches() && c0.x - cx.left < 0.45 * W) {
                String mk = m.group(1);
                // "- text" and "1. text" are list items, a lone capital initial is not
                r.marker = mk;
                r.textX = 0;
                // cut the marker out of the first segments
                int cut = mk.length();
                String all = c0.text();
                int idx = all.indexOf(mk) + mk.length();
                while (idx < all.length() && all.charAt(idx) == ' ') {
                    idx++;
                }
                cutLeading(c0, idx);
            }
        }
        double l = r.x(), e = r.xEnd();
        double center = (l + e) / 2;
        double bodyCenter = (cx.left + cx.right) / 2;
        if (r.cells.size() == 1 && r.marker == null) {
            boolean centred = Math.abs(center - bodyCenter) < 0.035 * W || Math.abs(center - cx.pageW / 2) < 0.035 * W;
            if (centred && l - cx.left > 0.06 * W && cx.right - e > 0.06 * W - 8) {
                r.align = CENTER;
            } else if (cx.right - e < 0.025 * W && l - cx.left > 0.2 * W) {
                r.align = RIGHT;
            }
        }
    }

    private static void cutLeading(Cell c, int n) {
        int left = n;
        while (left > 0 && !c.segs.isEmpty()) {
            Seg s = c.segs.get(0);
            if (s.t.length() <= left) {
                left -= s.t.length();
                c.segs.remove(0);
            } else {
                s.t = s.t.substring(left);
                left = 0;
            }
        }
    }

    /**
     * Two-column pages: the lines of the left column come first, then the right one. The full-width lines (titles)
     * stay where they are.
     */
    private static List<Item> columnsOrder(List<Item> items, Ctx cx) {
        // find the gutter from lines that have a long text on both sides
        List<Double> gutters = new ArrayList<>();
        List<Double> lx = new ArrayList<>();
        List<Double> rx = new ArrayList<>();
        for (Item it : items) {
            if (it instanceof Row) {
                Row r = (Row) it;
                if (r.cells.size() == 2 && r.marker == null) {
                    Cell a = r.cells.get(0);
                    Cell b = r.cells.get(1);
                    if (a.text().length() >= 18 && b.text().length() >= 18 && b.x - a.xEnd >= 10) {
                        gutters.add((a.xEnd + b.x) / 2);
                        lx.add(a.x);
                        rx.add(b.x);
                    }
                }
            }
        }
        if (gutters.size() < 4) {
            return items;
        }
        Collections.sort(gutters);
        Collections.sort(lx);
        Collections.sort(rx);
        double g = gutters.get(gutters.size() / 2);
        double medL = lx.get(lx.size() / 2);
        double medR = rx.get(rx.size() / 2);
        int ok = 0;
        for (int i = 0; i < gutters.size(); i++) {
            if (Math.abs(gutters.get(i) - g) < 40) {
                ok++;
            }
        }
        double W = cx.width();
        if (ok < 4 || medL > cx.left + 0.15 * W || medR < cx.left + 0.35 * W || medR > cx.left + 0.7 * W) {
            return items;
        }
        List<Item> out = new ArrayList<>();
        List<Row> bandL = new ArrayList<>();
        List<Row> bandR = new ArrayList<>();
        for (Item it : items) {
            boolean spanning = true;
            if (it instanceof Row) {
                Row r = (Row) it;
                spanning = false;
                for (Cell c : r.cells) {
                    if (c.x < g - 3 && c.xEnd > g + 3) {
                        spanning = true;
                    }
                }
                if (!spanning) {
                    List<Cell> ls = new ArrayList<>();
                    List<Cell> rs = new ArrayList<>();
                    for (Cell c : r.cells) {
                        if (c.x + (c.xEnd - c.x) / 2 < g) {
                            ls.add(c);
                        } else {
                            rs.add(c);
                        }
                    }
                    if (!ls.isEmpty()) {
                        Row nr = r.copyWith(ls);
                        nr.colL = medL;
                        nr.colR = g;
                        bandL.add(nr);
                    }
                    if (!rs.isEmpty()) {
                        Row nr = r.copyWith(rs);
                        nr.colL = medR;
                        nr.colR = cx.right;
                        bandR.add(nr);
                    }
                    continue;
                }
            }
            out.addAll(bandL);
            out.addAll(bandR);
            bandL.clear();
            bandR.clear();
            out.add(it);
        }
        out.addAll(bandL);
        out.addAll(bandR);
        return out;
    }

    private static void layoutPage(List<Item> items, List<Block> out, Ctx cx) {
        List<Row> textRun = new ArrayList<>();
        int i = 0;
        while (i < items.size()) {
            Item it = items.get(i);
            if (it instanceof Pic) {
                flushText(textRun, out, cx);
                PicBlock pb = new PicBlock();
                pb.img = ((Pic) it).img;
                double w = pb.img.w;
                double mid = pb.img.x + w / 2;
                if (Math.abs(mid - (cx.left + cx.right) / 2) < 0.04 * cx.width()) {
                    pb.align = CENTER;
                } else if (pb.img.x - cx.left > 6) {
                    pb.indent = Math.min(pb.img.x - cx.left, cx.width() * 0.8);
                }
                out.add(pb);
                i++;
                continue;
            }
            Row r = (Row) it;
            if (r.cells.size() >= 2 && r.marker == null) {
                int j = i;
                List<Row> run = new ArrayList<>();
                while (j < items.size() && items.get(j) instanceof Row) {
                    Row q = (Row) items.get(j);
                    if (q.cells.size() < 2 || q.marker != null) {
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
                TableBlock tb = tableOf(run, cx);
                if (tb != null) {
                    flushText(textRun, out, cx);
                    out.add(tb);
                    i = j;
                    continue;
                }
            }
            textRun.add(r);
            i++;
        }
        flushText(textRun, out, cx);
    }

    /** Tries to see the rows as a table. Returns null when they do not line up in columns. */
    private static TableBlock tableOf(List<Row> run, Ctx cx) {
        if (run.size() < 2) {
            return null;
        }
        // columns: project the cells on the x axis; the empty strips between the groups are the gutters
        List<double[]> spans = new ArrayList<>();
        for (Row r : run) {
            for (Cell c : r.cells) {
                spans.add(new double[]{c.x, c.xEnd});
            }
        }
        Collections.sort(spans, new Comparator<double[]>() {
            @Override
            public int compare(double[] a, double[] b) {
                return Double.compare(a[0], b[0]);
            }
        });
        List<double[]> cols0 = new ArrayList<>();
        for (double[] sp : spans) {
            double[] last = cols0.isEmpty() ? null : cols0.get(cols0.size() - 1);
            if (last != null && sp[0] <= last[1] + 3) {
                last[1] = Math.max(last[1], sp[1]);
            } else {
                cols0.add(new double[]{sp[0], sp[1]});
            }
        }
        int cols = cols0.size();
        if (cols < 2 || cols > 12) {
            return null;
        }
        double[] colX = new double[cols];
        double[] colEnd = new double[cols];
        for (int c = 0; c < cols; c++) {
            colX[c] = cols0.get(c)[0];
            colEnd[c] = cols0.get(c)[1];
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
            boolean[] bd = new boolean[cols];
            boolean[] set = new boolean[cols];
            for (Cell c : r.cells) {
                int best = 0;
                double bdist = Double.MAX_VALUE;
                double mid = (c.x + c.xEnd) / 2;
                for (int k = 0; k < cols; k++) {
                    double dd = mid >= colX[k] && mid <= colEnd[k] ? 0 : Math.min(Math.abs(mid - colX[k]), Math.abs(mid - colEnd[k]));
                    if (dd < bdist) {
                        bdist = dd;
                        best = k;
                    }
                }
                String ct = c.text();
                cells[best] = cells[best] == null ? ct : cells[best] + " " + ct;
                bd[best] = (!set[best] || bd[best]) && c.allBold();
                set[best] = true;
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
            tb.bold.add(bd);
        }
        for (int k = 0; k < cols; k++) {
            if (filled[k] * 2 < run.size()) {
                return null;
            }
        }
        tb.widths = new double[cols];
        tb.numeric = new boolean[cols];
        for (int k = 0; k < cols; k++) {
            double end = k + 1 < cols ? colX[k + 1] : Math.max(right, colEnd[k]) + 6;
            // wide enough for the longest text of the column in Word's font
            int longest = 0;
            int numbers = 0;
            int nonEmpty = 0;
            for (int ri = 0; ri < tb.rows.size(); ri++) {
                String v = tb.rows.get(ri).get(k);
                longest = Math.max(longest, v.length());
                if (!v.isEmpty() && ri > 0) {
                    nonEmpty++;
                    if (v.matches("^[+\\-\\u2212]?[\\d\\s.,%]+$")) {
                        numbers++;
                    }
                }
            }
            tb.numeric[k] = nonEmpty > 0 && numbers * 10 >= nonEmpty * 8;
            tb.widths[k] = Math.max(Math.max(30, end - colX[k]), longest * run.get(0).fs * 0.6 + 14);
        }
        tb.indent = Math.max(0, colX[0] - cx.left);
        if (tb.indent < 6) {
            tb.indent = 0;
        }
        return tb;
    }

    private static boolean endsSentence(String t) {
        return t.matches("(?s).*[.!?:;\\u00BB\\u201D\"]\\s*$");
    }

    private static void flushText(List<Row> rows, List<Block> out, Ctx cx) {
        if (rows.isEmpty()) {
            return;
        }
        double W = cx.width();
        Para cur = null;
        List<Row> curRows = new ArrayList<>();
        Row prevRow = null; // the last row of the previous paragraph, for the space between paragraphs
        // a page of lines that nearly all end with a full stop (poems, lists, code comments): one line, one paragraph
        int enders = 0;
        for (Row r : rows) {
            if (endsSentence(r.joined())) {
                enders++;
            }
        }
        final boolean lineParagraphs = rows.size() >= 6 && enders * 4 >= rows.size() * 3;
        for (Row r : rows) {
            if (r.cells.size() >= 2) {
                // several parts on one line (date on the left, name on the right...): one line with tab stops
                finishPara(cur, curRows, out, cx, prevRow);
                if (!curRows.isEmpty()) {
                    prevRow = curRows.get(curRows.size() - 1);
                }
                cur = null;
                curRows = new ArrayList<>();
                Para p = new Para();
                p.tabCells = r.cells;
                p.fs = r.fs;
                p.left = Math.max(0, r.x() - cx.left);
                p.before = spaceBefore(prevRow, r, r.fs * 1.2, cx);
                out.add(p);
                prevRow = r;
                continue;
            }
            boolean cont = false;
            if (cur != null) {
                Row last = curRows.get(curRows.size() - 1);
                Row first = curRows.get(0);
                double gap = last.y - r.y;
                double fsMax = Math.max(last.fs, r.fs);
                boolean sameSize = Math.abs(last.fs - r.fs) <= 0.15 * fsMax;
                boolean boldLast = last.cells.get(0).allBold() && last.fs >= cx.median * 1.15;
                boolean boldThis = r.cells.get(0).allBold() && r.fs >= cx.median * 1.15;
                boolean vertical = gap > 0.5 * fsMax && gap <= 1.75 * fsMax;
                boolean fill = true;
                double cl = last.colL >= 0 ? last.colL : cx.left;
                double cr = last.colR >= 0 ? last.colR : cx.right;
                if (r.align != LEFT && last.align == r.align) {
                    // centred / right-aligned blocks (addresses, titles): a short line is a line of its own
                    fill = (last.xEnd() - last.x()) > 0.7 * W;
                }
                if (r.align == LEFT && last.align == LEFT) {
                    double lastFill = (last.xEnd() - cl) / Math.max(60, cr - cl);
                    String lt = last.joined();
                    fill = !(lastFill < 0.45 || (endsSentence(lt) && lastFill < 0.88) || (lineParagraphs && endsSentence(lt)));
                }
                boolean horiz;
                if (first.marker != null) {
                    double tx = first.textX > 0 ? first.textX : first.x() + 14;
                    horiz = r.marker == null && Math.abs(r.x() - tx) <= 8 + 0.3 * r.fs;
                } else if (r.align != LEFT) {
                    horiz = true;
                } else {
                    double cl2 = first.colL >= 0 ? first.colL : cx.left;
                    horiz = Math.abs(r.x() - last.x()) <= 8 || (curRows.size() == 1 && r.x() < first.x() + 2 && r.x() >= cl2 - 6);
                }
                cont = r.align == last.align && r.marker == null && sameSize && boldLast == boldThis && vertical && fill && horiz;
            }
            if (cont) {
                curRows.add(r);
            } else {
                finishPara(cur, curRows, out, cx, prevRow);
                if (!curRows.isEmpty()) {
                    prevRow = curRows.get(curRows.size() - 1);
                }
                cur = new Para();
                curRows = new ArrayList<>();
                curRows.add(r);
            }
        }
        finishPara(cur, curRows, out, cx, prevRow);
        rows.clear();
    }

    private static double spaceBefore(Row prev, Row r, double leading, Ctx cx) {
        if (prev == null) {
            return 0;
        }
        double gap = prev.y - r.y;
        if (gap <= 0) {
            return 0;
        }
        return Math.max(0, Math.min(72, gap - leading));
    }

    private static void finishPara(Para p, List<Row> rows, List<Block> out, Ctx cx, Row prevRow) {
        if (p == null || rows.isEmpty()) {
            return;
        }
        double W = cx.width();
        Row first = rows.get(0);
        final double cl = first.colL >= 0 ? first.colL : cx.left;
        final double cr = first.colR >= 0 ? first.colR : cx.right;
        p.align = first.align;
        p.marker = first.marker;
        double fsSum = 0;
        int n = 0;
        for (int i = 0; i < rows.size(); i++) {
            Row r = rows.get(i);
            if (i > 0 && !p.segs.isEmpty()) {
                Seg last = p.segs.get(p.segs.size() - 1);
                if (!last.t.endsWith(" ")) {
                    last.t += " ";
                }
            }
            for (Cell c : r.cells) {
                for (Seg s : c.segs) {
                    if (!p.segs.isEmpty() && p.segs.get(p.segs.size() - 1).sameStyle(s)) {
                        p.segs.get(p.segs.size() - 1).t += s.t;
                    } else {
                        p.segs.add(new Seg(s.t, s.b, s.i, s.fs, s.fam));
                    }
                }
            }
            fsSum += r.fs;
            n++;
        }
        p.fs = fsSum / Math.max(1, n);
        p.heading = p.fs >= cx.median * 1.15;
        // leading from the distance between lines, else a normal one
        if (rows.size() >= 2) {
            double d = (first.y - rows.get(rows.size() - 1).y) / (rows.size() - 1);
            p.leading = d >= 0.9 * p.fs && d <= 3 * p.fs ? d : 0;
        }
        double lead = p.leading > 0 ? p.leading : p.fs * 1.2;
        p.before = spaceBefore(prevRow, first, lead, cx);
        // indents
        if (p.align == LEFT) {
            double firstX = first.x();
            if (first.marker != null) {
                double tx = first.textX > 0 ? first.textX : firstX + Math.max(14, p.fs * 1.3);
                p.left = Math.max(0, tx - cl);
                p.hanging = Math.max(6, tx - firstX);
                if (first.textX <= 0 && rows.size() > 1) {
                    p.left = Math.max(0, rows.get(1).x() - cl);
                    p.hanging = Math.max(6, rows.get(1).x() - firstX);
                }
            } else if (rows.size() > 1) {
                double secondX = rows.get(1).x();
                p.left = Math.max(0, secondX - cl);
                double delta = firstX - secondX;
                if (delta > 3) {
                    p.first = delta;
                } else if (delta < -3) {
                    p.hanging = -delta;
                }
            } else {
                p.left = Math.max(0, firstX - cl);
            }
            if (p.left < 3) {
                p.left = 0;
            }
            // justified: most of the lines end on the same right edge
            if (rows.size() >= 3) {
                int hit = 0;
                for (int i = 0; i < rows.size() - 1; i++) {
                    if (Math.abs(rows.get(i).xEnd() - cr) < 3.5 + 0.01 * W) {
                        hit++;
                    }
                }
                p.justify = hit * 10 >= (rows.size() - 1) * 7;
            }
        }
        out.add(p);
    }

    /* ---------------- writing .docx ---------------- */

    private static final long EMU_PER_PT = 12700L;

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
        return (int) Math.max(14, Math.min(144, Math.round(v * 2)));
    }

    private static String fontName(int fam) {
        return fam == 1 ? "Times New Roman" : fam == 2 ? "Courier New" : "Arial";
    }

    private static String rPr(Seg s, Ctx cx, boolean forceBold) {
        String f = fontName(s.fam);
        boolean bold = s.b || forceBold;
        return "<w:rPr><w:rFonts w:ascii=\"" + f + "\" w:hAnsi=\"" + f + "\" w:cs=\"" + f + "\" w:eastAsia=\"" + f + "\"/>"
                + (bold ? "<w:b/><w:bCs/>" : "") + (s.i ? "<w:i/><w:iCs/>" : "")
                + "<w:sz w:val=\"" + halfPoints(s.fs, cx.median) + "\"/><w:szCs w:val=\"" + halfPoints(s.fs, cx.median) + "\"/></w:rPr>";
    }

    private static String runOf(Seg s, Ctx cx, boolean forceBold) {
        return "<w:r>" + rPr(s, cx, forceBold) + "<w:t xml:space=\"preserve\">" + esc(s.t) + "</w:t></w:r>";
    }

    private static long tw(double pt) {
        return Math.round(pt * 20);
    }

    private static String paraXml(Para p, Ctx cx, boolean pageNumbers, int pageNumberValue) {
        StringBuilder sb = new StringBuilder("<w:p><w:pPr>");
        boolean mixedFonts = false;
        if (p.tabCells != null) {
            // tab stops for the parts after the first one
            sb.append("<w:tabs>");
            double W = cx.width();
            for (int k = 1; k < p.tabCells.size(); k++) {
                Cell c = p.tabCells.get(k);
                boolean last = k == p.tabCells.size() - 1;
                if (last && cx.right - c.xEnd < 0.03 * W && c.x - cx.left > 0.25 * W) {
                    sb.append("<w:tab w:val=\"right\" w:pos=\"").append(tw(W + cx.slack)).append("\"/>");
                } else {
                    sb.append("<w:tab w:val=\"left\" w:pos=\"").append(tw(Math.max(1, c.x - cx.left))).append("\"/>");
                }
            }
            sb.append("</w:tabs>");
        } else if (p.marker != null) {
            sb.append("<w:tabs><w:tab w:val=\"left\" w:pos=\"").append(tw(p.left)).append("\"/></w:tabs>");
        }
        sb.append("<w:spacing w:before=\"").append(tw(p.before)).append("\" w:after=\"0\"");
        if (p.leading > 0) {
            sb.append(" w:line=\"").append(tw(p.leading)).append("\" w:lineRule=\"atLeast\"");
        }
        sb.append("/>");
        if (p.left > 0 || p.first > 0 || p.hanging > 0) {
            sb.append("<w:ind w:left=\"").append(tw(p.left)).append("\"");
            if (p.hanging > 0) {
                sb.append(" w:hanging=\"").append(tw(p.hanging)).append("\"");
            } else if (p.first > 0) {
                sb.append(" w:firstLine=\"").append(tw(p.first)).append("\"");
            }
            sb.append("/>");
        }
        if (p.align == CENTER) {
            sb.append("<w:jc w:val=\"center\"/>");
        } else if (p.align == RIGHT) {
            sb.append("<w:jc w:val=\"right\"/>");
        } else if (p.justify) {
            sb.append("<w:jc w:val=\"both\"/>");
        }
        sb.append("</w:pPr>");
        if (p.tabCells != null) {
            for (int k = 0; k < p.tabCells.size(); k++) {
                if (k > 0) {
                    sb.append("<w:r><w:tab/></w:r>");
                }
                appendSegs(sb, p.tabCells.get(k).segs, cx, false, pageNumbers, pageNumberValue);
            }
        } else {
            if (p.marker != null) {
                Seg first = p.segs.isEmpty() ? new Seg("", false, false, p.fs, 0) : p.segs.get(0);
                sb.append(runOf(new Seg(p.marker, false, false, first.fs, first.fam), cx, false));
                sb.append("<w:r><w:tab/></w:r>");
            }
            appendSegs(sb, p.segs, cx, p.heading, pageNumbers, pageNumberValue);
        }
        sb.append("</w:p>");
        return sb.toString();
    }

    private static void appendSegs(StringBuilder sb, List<Seg> segs, Ctx cx, boolean heading, boolean pageNumbers, int pageNumberValue) {
        for (Seg s : segs) {
            if (pageNumbers) {
                // the page number in a header or footer is a live Word field
                Matcher m = Pattern.compile("\\d+").matcher(s.t);
                int at = 0;
                boolean any = false;
                while (m.find()) {
                    if (Integer.parseInt(m.group().length() > 6 ? "0" : m.group()) == pageNumberValue && !any) {
                        any = true;
                        if (m.start() > at) {
                            sb.append(runOf(new Seg(s.t.substring(at, m.start()), s.b, s.i, s.fs, s.fam), cx, false));
                        }
                        sb.append("<w:r>").append(rPr(s, cx, false)).append("<w:fldChar w:fldCharType=\"begin\"/></w:r>")
                                .append("<w:r>").append(rPr(s, cx, false)).append("<w:instrText xml:space=\"preserve\"> PAGE </w:instrText></w:r>")
                                .append("<w:r>").append(rPr(s, cx, false)).append("<w:fldChar w:fldCharType=\"separate\"/></w:r>")
                                .append("<w:r>").append(rPr(s, cx, false)).append("<w:t>").append(m.group()).append("</w:t></w:r>")
                                .append("<w:r>").append(rPr(s, cx, false)).append("<w:fldChar w:fldCharType=\"end\"/></w:r>");
                        at = m.end();
                    }
                }
                if (any) {
                    if (at < s.t.length()) {
                        sb.append(runOf(new Seg(s.t.substring(at), s.b, s.i, s.fs, s.fam), cx, false));
                    }
                    continue;
                }
            }
            sb.append(runOf(s, cx, heading && s.fs >= cx.median * 1.15));
        }
    }

    private static String hfXml(HF hf, Ctx cx, boolean header, int pageNumberValue) {
        StringBuilder sb = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?><w:")
                .append(header ? "hdr" : "ftr")
                .append(" xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\" xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\">");
        List<Row> rows = new ArrayList<>(hf.rows);
        Collections.sort(rows, new Comparator<Row>() {
            @Override
            public int compare(Row a, Row b) {
                return Double.compare(b.y, a.y);
            }
        });
        for (Row r : rows) {
            Para p = new Para();
            p.fs = r.fs;
            if (r.cells.size() >= 2) {
                p.tabCells = r.cells;
            } else {
                for (Seg s : r.cells.get(0).segs) {
                    p.segs.add(s);
                }
                p.align = r.align;
                if (r.align == LEFT) {
                    p.left = Math.max(0, r.x() - cx.left);
                    if (p.left < 3) {
                        p.left = 0;
                    }
                }
            }
            sb.append(paraXml(p, cx, true, pageNumberValue));
        }
        if (rows.isEmpty()) {
            sb.append("<w:p/>");
        }
        sb.append("</w:").append(header ? "hdr" : "ftr").append(">");
        return sb.toString();
    }

    private static byte[] writeDocx(List<Block> blocks, Ctx cx, HF header, HF footer) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        ZipOutputStream z = new ZipOutputStream(bos);
        StringBuilder body = new StringBuilder();
        StringBuilder rels = new StringBuilder();
        boolean png = false;
        boolean jpeg = false;
        int pic = 0;
        List<byte[]> media = new ArrayList<>();
        List<String> mediaNames = new ArrayList<>();
        double W = cx.width();

        for (Block b : blocks) {
            if (b instanceof BreakBlock) {
                body.append("<w:p><w:pPr><w:pageBreakBefore/><w:spacing w:before=\"0\" w:after=\"0\" w:line=\"20\" w:lineRule=\"exact\"/></w:pPr></w:p>");
            } else if (b instanceof Para) {
                body.append(paraXml((Para) b, cx, false, 0));
            } else if (b instanceof PicBlock) {
                PicBlock pbk = (PicBlock) b;
                AssistantDocs.RichImage im = pbk.img;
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
                double maxW = Math.max(60, W - pbk.indent);
                if (w > maxW) {
                    h *= maxW / w;
                    w = maxW;
                }
                long cxe = Math.max(1, Math.round(w * EMU_PER_PT));
                long cye = Math.max(1, Math.round(h * EMU_PER_PT));
                body.append("<w:p><w:pPr><w:spacing w:before=\"60\" w:after=\"60\"/>");
                if (pbk.indent > 0) {
                    body.append("<w:ind w:left=\"").append(tw(pbk.indent)).append("\"/>");
                }
                if (pbk.align == CENTER) {
                    body.append("<w:jc w:val=\"center\"/>");
                }
                body.append("</w:pPr><w:r><w:drawing><wp:inline distT=\"0\" distB=\"0\" distL=\"0\" distR=\"0\">")
                        .append("<wp:extent cx=\"").append(cxe).append("\" cy=\"").append(cye).append("\"/>")
                        .append("<wp:docPr id=\"").append(pic).append("\" name=\"Picture ").append(pic).append("\"/>")
                        .append("<a:graphic xmlns:a=\"http://schemas.openxmlformats.org/drawingml/2006/main\">")
                        .append("<a:graphicData uri=\"http://schemas.openxmlformats.org/drawingml/2006/picture\">")
                        .append("<pic:pic xmlns:pic=\"http://schemas.openxmlformats.org/drawingml/2006/picture\">")
                        .append("<pic:nvPicPr><pic:cNvPr id=\"").append(pic).append("\" name=\"").append(name).append("\"/><pic:cNvPicPr/></pic:nvPicPr>")
                        .append("<pic:blipFill><a:blip r:embed=\"rIdImg").append(pic).append("\"/><a:stretch><a:fillRect/></a:stretch></pic:blipFill>")
                        .append("<pic:spPr><a:xfrm><a:off x=\"0\" y=\"0\"/><a:ext cx=\"").append(cxe).append("\" cy=\"").append(cye).append("\"/></a:xfrm>")
                        .append("<a:prstGeom prst=\"rect\"><a:avLst/></a:prstGeom></pic:spPr></pic:pic></a:graphicData></a:graphic>")
                        .append("</wp:inline></w:drawing></w:r></w:p>");
            } else if (b instanceof TableBlock) {
                TableBlock t = (TableBlock) b;
                double total = 0;
                for (double w : t.widths) {
                    total += w;
                }
                double avail = Math.max(60, W - t.indent);
                double k = total > avail ? avail / total : 1;
                body.append("<w:tbl><w:tblPr><w:tblW w:w=\"0\" w:type=\"auto\"/>");
                if (t.indent > 0) {
                    body.append("<w:tblInd w:w=\"").append(tw(t.indent)).append("\" w:type=\"dxa\"/>");
                }
                body.append("<w:tblBorders>");
                for (String side : new String[]{"top", "left", "bottom", "right", "insideH", "insideV"}) {
                    body.append("<w:").append(side).append(" w:val=\"single\" w:sz=\"4\" w:space=\"0\" w:color=\"808080\"/>");
                }
                body.append("</w:tblBorders><w:tblLayout w:type=\"fixed\"/><w:tblCellMar><w:left w:w=\"80\" w:type=\"dxa\"/><w:right w:w=\"80\" w:type=\"dxa\"/></w:tblCellMar></w:tblPr><w:tblGrid>");
                for (double w : t.widths) {
                    body.append("<w:gridCol w:w=\"").append(Math.round(w * k * 20)).append("\"/>");
                }
                body.append("</w:tblGrid>");
                for (int ri = 0; ri < t.rows.size(); ri++) {
                    List<String> row = t.rows.get(ri);
                    body.append("<w:tr>");
                    for (int c = 0; c < row.size(); c++) {
                        body.append("<w:tc><w:tcPr><w:tcW w:w=\"").append(Math.round(t.widths[c] * k * 20))
                                .append("\" w:type=\"dxa\"/></w:tcPr><w:p><w:pPr><w:spacing w:before=\"20\" w:after=\"20\"/>");
                        if (t.numeric[c] && ri > 0) {
                            body.append("<w:jc w:val=\"right\"/>");
                        }
                        body.append("</w:pPr>");
                        if (!row.get(c).isEmpty()) {
                            body.append(runOf(new Seg(row.get(c), t.bold.get(ri)[c], false, cx.median, cx.family), cx, false));
                        }
                        body.append("</w:p></w:tc>");
                    }
                    body.append("</w:tr>");
                }
                body.append("</w:tbl><w:p><w:pPr><w:spacing w:before=\"0\" w:after=\"0\" w:line=\"120\" w:lineRule=\"exact\"/></w:pPr></w:p>");
            }
        }
        if (body.length() == 0) {
            body.append("<w:p/>");
        }

        boolean hasHeader = !header.rows.isEmpty();
        boolean hasFooter = !footer.rows.isEmpty();
        put(z, "[Content_Types].xml", "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
                + "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">"
                + "<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>"
                + "<Default Extension=\"xml\" ContentType=\"application/xml\"/>"
                + (png ? "<Default Extension=\"png\" ContentType=\"image/png\"/>" : "")
                + (jpeg ? "<Default Extension=\"jpeg\" ContentType=\"image/jpeg\"/>" : "")
                + "<Override PartName=\"/word/document.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml\"/>"
                + (hasHeader ? "<Override PartName=\"/word/header1.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.header+xml\"/>" : "")
                + (hasFooter ? "<Override PartName=\"/word/footer1.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.footer+xml\"/>" : "")
                + "</Types>");
        put(z, "_rels/.rels", "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
                + "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">"
                + "<Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument\" Target=\"word/document.xml\"/>"
                + "</Relationships>");
        if (hasHeader) {
            rels.append("<Relationship Id=\"rIdHdr1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/header\" Target=\"header1.xml\"/>");
        }
        if (hasFooter) {
            rels.append("<Relationship Id=\"rIdFtr1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/footer\" Target=\"footer1.xml\"/>");
        }
        put(z, "word/_rels/document.xml.rels", "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
                + "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">" + rels + "</Relationships>");
        if (hasHeader) {
            put(z, "word/header1.xml", hfXml(header, cx, true, 1));
        }
        if (hasFooter) {
            put(z, "word/footer1.xml", hfXml(footer, cx, false, 1));
        }
        // page: the size of the source page, the margins of its text area
        double pageW = cx.pageW;
        double pageH = cx.pageH;
        double mLeft = Math.max(18, Math.min(cx.left, pageW * 0.35));
        double mRight = Math.max(14, Math.min(pageW - cx.right - cx.slack, pageW * 0.35));
        double mTop = cx.top >= 0 ? cx.top : Math.max(28, Math.min(cx.pageH * 0.12, 90));
        double mBottom = cx.bottom >= 0 ? cx.bottom : Math.max(28, Math.min(cx.pageH * 0.10, 80));
        put(z, "word/document.xml", "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
                + "<w:document xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\""
                + " xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\""
                + " xmlns:wp=\"http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing\"><w:body>"
                + body
                + "<w:sectPr>"
                + (hasHeader ? "<w:headerReference w:type=\"default\" r:id=\"rIdHdr1\"/>" : "")
                + (hasFooter ? "<w:footerReference w:type=\"default\" r:id=\"rIdFtr1\"/>" : "")
                + "<w:pgSz w:w=\"" + tw(pageW) + "\" w:h=\"" + tw(pageH) + "\"/>"
                + "<w:pgMar w:top=\"" + tw(mTop) + "\" w:right=\"" + tw(mRight) + "\" w:bottom=\"" + tw(mBottom) + "\" w:left=\"" + tw(mLeft)
                + "\" w:header=\"" + tw(Math.min(mTop * 0.5, 36)) + "\" w:footer=\"" + tw(Math.min(mBottom * 0.5, 36)) + "\" w:gutter=\"0\"/>"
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

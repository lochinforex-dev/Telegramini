package org.telegram.ui;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Reads a .docx file into a small model: paragraphs (bold, italic, underline, size, colour, alignment),
 * pictures and tables. Pure Java, no Android classes, so it can be tested on a computer.
 */
public final class DocxModel {

    private DocxModel() {
    }

    public static final int MAX_BLOCKS = 20000;

    public static class Seg {
        public String text = "";
        public boolean bold;
        public boolean italic;
        public boolean underline;
        public float sizePt;       // 0 = document default
        public int color;          // ARGB, 0 = default (black)
        public String image;       // path inside the zip, e.g. word/media/image1.png
        public float imgWpt;
        public float imgHpt;
        public boolean pageBreak;
    }

    public abstract static class Block {
    }

    public static class Para extends Block {
        public final List<Seg> segs = new ArrayList<>();
        public int align;              // 0 left, 1 center, 2 right
        public float spaceBefore = -1; // pt, -1 = not set
        public float spaceAfter = -1;
        public float indentPt;
        public boolean bullet;
        public float headingSize;      // 0 = normal text
        public boolean pageBreakBefore;

        public boolean hasContent() {
            for (Seg s : segs) {
                if (s.image != null || s.pageBreak || !s.text.isEmpty()) {
                    return true;
                }
            }
            return false;
        }
    }

    public static class Cell {
        public final List<Para> paras = new ArrayList<>();
        public int span = 1;
        public int fill;  // ARGB, 0 = none
    }

    public static class Row {
        public final List<Cell> cells = new ArrayList<>();
    }

    public static class Table extends Block {
        public final List<Row> rows = new ArrayList<>();
        public final List<Float> grid = new ArrayList<>(); // column widths in pt
    }

    public static class Doc {
        public final List<Block> blocks = new ArrayList<>();
        public float defaultSizePt = 11f;
        public int pictures;
        public int tables;
    }

    /* ---------------- reading ---------------- */

    public static Doc read(File file) throws IOException {
        try (ZipFile zip = new ZipFile(file)) {
            byte[] document = entry(zip, "word/document.xml", 60 * 1024 * 1024);
            if (document == null) {
                throw new IOException("not docx");
            }
            byte[] rels = entry(zip, "word/_rels/document.xml.rels", 4 * 1024 * 1024);
            byte[] styles = entry(zip, "word/styles.xml", 8 * 1024 * 1024);
            return parse(new String(document, StandardCharsets.UTF_8),
                    rels == null ? "" : new String(rels, StandardCharsets.UTF_8),
                    styles == null ? "" : new String(styles, StandardCharsets.UTF_8));
        }
    }

    /** Bytes of a file inside the zip (for example a picture), or null. */
    public static byte[] readEntry(File file, String name, int limit) {
        try (ZipFile zip = new ZipFile(file)) {
            return entry(zip, name, limit);
        } catch (Throwable e) {
            return null;
        }
    }

    private static byte[] entry(ZipFile zip, String name, int limit) throws IOException {
        ZipEntry e = zip.getEntry(name);
        if (e == null) {
            return null;
        }
        if (e.getSize() > limit) {
            return null;
        }
        try (InputStream in = zip.getInputStream(e)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                if (out.size() > limit) {
                    return null;
                }
            }
            return out.toByteArray();
        }
    }

    /* ---------------- XML helpers ---------------- */

    static String attr(String attrs, String key) {
        // matches key="..." or key='...' with a leading space so that "w:val" does not match "xw:val"
        int from = 0;
        while (true) {
            int i = attrs.indexOf(key, from);
            if (i < 0) {
                return null;
            }
            from = i + key.length();
            if (i > 0 && !Character.isWhitespace(attrs.charAt(i - 1))) {
                continue;
            }
            int j = from;
            while (j < attrs.length() && Character.isWhitespace(attrs.charAt(j))) {
                j++;
            }
            if (j >= attrs.length() || attrs.charAt(j) != '=') {
                continue;
            }
            j++;
            while (j < attrs.length() && Character.isWhitespace(attrs.charAt(j))) {
                j++;
            }
            if (j >= attrs.length()) {
                return null;
            }
            char q = attrs.charAt(j);
            if (q != '"' && q != '\'') {
                continue;
            }
            int end = attrs.indexOf(q, j + 1);
            if (end < 0) {
                return null;
            }
            return decode(attrs.substring(j + 1, end));
        }
    }

    static String decode(String s) {
        if (s.indexOf('&') < 0) {
            return s;
        }
        StringBuilder sb = new StringBuilder(s.length());
        int i = 0;
        while (i < s.length()) {
            char c = s.charAt(i);
            if (c == '&') {
                int semi = s.indexOf(';', i);
                if (semi > i && semi - i <= 10) {
                    String ent = s.substring(i + 1, semi);
                    String rep = null;
                    switch (ent) {
                        case "amp": rep = "&"; break;
                        case "lt": rep = "<"; break;
                        case "gt": rep = ">"; break;
                        case "quot": rep = "\""; break;
                        case "apos": rep = "'"; break;
                        default:
                            try {
                                if (ent.startsWith("#x") || ent.startsWith("#X")) {
                                    rep = new String(Character.toChars(Integer.parseInt(ent.substring(2), 16)));
                                } else if (ent.startsWith("#")) {
                                    rep = new String(Character.toChars(Integer.parseInt(ent.substring(1))));
                                }
                            } catch (Throwable ignored) {
                            }
                    }
                    if (rep != null) {
                        sb.append(rep);
                        i = semi + 1;
                        continue;
                    }
                }
            }
            sb.append(c);
            i++;
        }
        return sb.toString();
    }

    private static float num(String s, float def) {
        if (s == null) {
            return def;
        }
        try {
            return Float.parseFloat(s.trim());
        } catch (Throwable e) {
            return def;
        }
    }

    private static int colour(String hex) {
        if (hex == null || hex.length() != 6) {
            return 0;
        }
        try {
            return 0xFF000000 | Integer.parseInt(hex, 16);
        } catch (Throwable e) {
            return 0;
        }
    }

    /** true for <w:b/>, <w:b w:val="1"/>; false for w:val="0|false|off|none". */
    private static boolean on(String attrs) {
        String v = attr(attrs, "w:val");
        if (v == null) {
            return true;
        }
        v = v.trim().toLowerCase();
        return !(v.equals("0") || v.equals("false") || v.equals("off") || v.equals("none"));
    }

    private static Map<String, String> relationships(String rels) {
        Map<String, String> map = new HashMap<>();
        int i = 0;
        while (true) {
            int s = rels.indexOf("<Relationship ", i);
            if (s < 0) {
                break;
            }
            int e = rels.indexOf('>', s);
            if (e < 0) {
                break;
            }
            String tag = rels.substring(s, e);
            String id = attr(tag, "Id");
            String target = attr(tag, "Target");
            String mode = attr(tag, "TargetMode");
            if (id != null && target != null && !"External".equals(mode)) {
                String path;
                if (target.startsWith("/")) {
                    path = target.substring(1);
                } else {
                    path = "word/" + target;
                }
                while (path.contains("/../")) {
                    int k = path.indexOf("/../");
                    int p = path.lastIndexOf('/', k - 1);
                    path = path.substring(0, Math.max(p, 0)) + path.substring(k + 3);
                }
                map.put(id, path);
            }
            i = e;
        }
        return map;
    }

    private static float defaultSize(String styles) {
        int d = styles.indexOf("<w:docDefaults>");
        if (d < 0) {
            return 11f;
        }
        int end = styles.indexOf("</w:docDefaults>", d);
        String part = end > d ? styles.substring(d, end) : styles.substring(d);
        int k = part.indexOf("<w:sz ");
        if (k < 0) {
            return 11f;
        }
        String v = attr(part.substring(k, part.indexOf('>', k)), "w:val");
        float half = num(v, 22f);
        return half >= 12f && half <= 96f ? half / 2f : 11f;
    }

    /* ---------------- parser ---------------- */

    public static Doc parse(String x, String rels, String styles) {
        final Doc doc = new Doc();
        doc.defaultSizePt = defaultSize(styles);
        final Map<String, String> relMap = relationships(rels);

        Para para = null;
        Table table = null;
        Row row = null;
        Cell cell = null;
        int tableDepth = 0;

        // run properties
        boolean inPPr = false;
        boolean inRPr = false;
        boolean runBold = false, runItalic = false, runUnderline = false;
        float runSize = 0;
        int runColor = 0;
        boolean inText = false;
        boolean inDrawing = false;
        float drawW = 0, drawH = 0;
        String drawEmbed = null;
        int skipFallback = 0;
        int skipBox = 0;
        boolean inTcPr = false;

        final int n = x.length();
        int i = 0;
        while (i < n) {
            int lt = x.indexOf('<', i);
            if (lt < 0) {
                break;
            }
            if (lt > i && inText && skipFallback == 0 && skipBox == 0 && para != null) {
                Seg last = new Seg();
                last.text = decode(x.substring(i, lt));
                last.bold = runBold;
                last.italic = runItalic;
                last.underline = runUnderline;
                last.sizePt = runSize;
                last.color = runColor;
                para.segs.add(last);
            }
            int gt = x.indexOf('>', lt);
            if (gt < 0) {
                break;
            }
            i = gt + 1;
            if (x.startsWith("<?", lt) || x.startsWith("<!", lt)) {
                continue;
            }
            boolean closing = x.charAt(lt + 1) == '/';
            boolean selfClosing = x.charAt(gt - 1) == '/';
            int ns = lt + (closing ? 2 : 1);
            int ne = ns;
            while (ne < gt && !Character.isWhitespace(x.charAt(ne)) && x.charAt(ne) != '/') {
                ne++;
            }
            String name = x.substring(ns, ne);
            String attrs = closing || ne >= gt ? "" : x.substring(ne, gt);

            if (!closing && name.equals("mc:Fallback") && !selfClosing) {
                skipFallback++;
                continue;
            }
            if (closing && name.equals("mc:Fallback")) {
                if (skipFallback > 0) {
                    skipFallback--;
                }
                continue;
            }
            if (!closing && name.equals("w:txbxContent") && !selfClosing) {
                skipBox++;
                continue;
            }
            if (closing && name.equals("w:txbxContent")) {
                if (skipBox > 0) {
                    skipBox--;
                }
                continue;
            }
            if (skipFallback > 0 || skipBox > 0) {
                continue;
            }
            if (doc.blocks.size() > MAX_BLOCKS) {
                break;
            }

            if (!closing) {
                switch (name) {
                    case "w:tbl":
                        tableDepth++;
                        if (tableDepth == 1) {
                            table = new Table();
                            doc.tables++;
                        }
                        break;
                    case "w:gridCol":
                        if (tableDepth == 1 && table != null) {
                            table.grid.add(num(attr(attrs, "w:w"), 0) / 20f);
                        }
                        break;
                    case "w:tr":
                        if (tableDepth == 1 && table != null) {
                            row = new Row();
                            table.rows.add(row);
                        }
                        break;
                    case "w:tc":
                        if (tableDepth == 1 && row != null) {
                            cell = new Cell();
                            row.cells.add(cell);
                        }
                        break;
                    case "w:tcPr":
                        inTcPr = !selfClosing;
                        break;
                    case "w:gridSpan":
                        if (inTcPr && cell != null) {
                            cell.span = Math.max(1, (int) num(attr(attrs, "w:val"), 1));
                        }
                        break;
                    case "w:shd":
                        if (inTcPr && cell != null) {
                            String fill = attr(attrs, "w:fill");
                            if (fill != null && !fill.equalsIgnoreCase("auto")) {
                                cell.fill = colour(fill);
                            }
                        }
                        break;
                    case "w:p":
                        para = new Para();
                        if (selfClosing) {
                            // empty paragraph
                            if (cell != null && tableDepth >= 1) {
                                cell.paras.add(para);
                            } else if (tableDepth == 0) {
                                doc.blocks.add(para);
                            }
                            para = null;
                        }
                        break;
                    case "w:pPr":
                        inPPr = !selfClosing;
                        break;
                    case "w:pStyle":
                        if (para != null && inPPr) {
                            String st = attr(attrs, "w:val");
                            if (st != null) {
                                String l = st.toLowerCase();
                                if (l.startsWith("listbullet") || l.startsWith("listparagraph") || l.startsWith("listnumber")) {
                                    para.bullet = true;
                                } else if (l.equals("title")) {
                                    para.headingSize = 22f;
                                } else if (l.startsWith("heading") || l.startsWith("заголовок")) {
                                    char d = l.charAt(l.length() - 1);
                                    para.headingSize = d == '1' ? 18f : d == '2' ? 15f : 13f;
                                }
                            }
                        }
                        break;
                    case "w:jc":
                        if (para != null && inPPr) {
                            String v = attr(attrs, "w:val");
                            if ("center".equals(v)) {
                                para.align = 1;
                            } else if ("right".equals(v) || "end".equals(v)) {
                                para.align = 2;
                            }
                        }
                        break;
                    case "w:spacing":
                        if (para != null && inPPr) {
                            String b = attr(attrs, "w:before");
                            String a = attr(attrs, "w:after");
                            if (b != null) {
                                para.spaceBefore = Math.min(40f, num(b, 0) / 20f);
                            }
                            if (a != null) {
                                para.spaceAfter = Math.min(40f, num(a, 0) / 20f);
                            }
                        }
                        break;
                    case "w:ind": {
                        if (para != null && inPPr) {
                            String l = attr(attrs, "w:left");
                            if (l == null) {
                                l = attr(attrs, "w:start");
                            }
                            para.indentPt = Math.max(0f, Math.min(200f, num(l, 0) / 20f));
                        }
                        break;
                    }
                    case "w:numPr":
                        if (para != null && inPPr) {
                            para.bullet = true;
                        }
                        break;
                    case "w:pageBreakBefore":
                        if (para != null && inPPr) {
                            para.pageBreakBefore = true;
                        }
                        break;
                    case "w:r":
                        runBold = false;
                        runItalic = false;
                        runUnderline = false;
                        runSize = 0;
                        runColor = 0;
                        break;
                    case "w:rPr":
                        inRPr = !selfClosing && !inPPr;
                        break;
                    case "w:b":
                        if (inRPr) {
                            runBold = on(attrs);
                        }
                        break;
                    case "w:i":
                        if (inRPr) {
                            runItalic = on(attrs);
                        }
                        break;
                    case "w:u":
                        if (inRPr) {
                            runUnderline = on(attrs);
                        }
                        break;
                    case "w:sz":
                        if (inRPr) {
                            float half = num(attr(attrs, "w:val"), 0);
                            runSize = half >= 2f && half <= 400f ? half / 2f : 0;
                        }
                        break;
                    case "w:color":
                        if (inRPr) {
                            runColor = colour(attr(attrs, "w:val"));
                        }
                        break;
                    case "w:t":
                        inText = !selfClosing;
                        break;
                    case "w:tab":
                        if (para != null && !inPPr) {
                            Seg s = new Seg();
                            s.text = "    ";
                            s.bold = runBold;
                            s.sizePt = runSize;
                            para.segs.add(s);
                        }
                        break;
                    case "w:br":
                    case "w:cr":
                        if (para != null) {
                            Seg s = new Seg();
                            if ("page".equals(attr(attrs, "w:type"))) {
                                s.pageBreak = true;
                            } else {
                                s.text = "\n";
                            }
                            s.sizePt = runSize;
                            para.segs.add(s);
                        }
                        break;
                    case "w:drawing":
                    case "w:pict":
                        inDrawing = !selfClosing;
                        drawW = 0;
                        drawH = 0;
                        drawEmbed = null;
                        break;
                    case "wp:extent":
                        if (inDrawing) {
                            drawW = num(attr(attrs, "cx"), 0) / 12700f;
                            drawH = num(attr(attrs, "cy"), 0) / 12700f;
                        }
                        break;
                    case "a:blip":
                        if (inDrawing) {
                            drawEmbed = attr(attrs, "r:embed");
                        }
                        break;
                    case "v:imagedata":
                        if (inDrawing) {
                            drawEmbed = attr(attrs, "r:id");
                        }
                        break;
                    default:
                        break;
                }
            } else {
                switch (name) {
                    case "w:t":
                        inText = false;
                        break;
                    case "w:rPr":
                        inRPr = false;
                        break;
                    case "w:pPr":
                        inPPr = false;
                        break;
                    case "w:tcPr":
                        inTcPr = false;
                        break;
                    case "w:drawing":
                    case "w:pict":
                        if (inDrawing && drawEmbed != null && para != null) {
                            String path = relMap.get(drawEmbed);
                            if (path != null) {
                                Seg s = new Seg();
                                s.image = path;
                                s.imgWpt = drawW;
                                s.imgHpt = drawH;
                                para.segs.add(s);
                                doc.pictures++;
                            }
                        }
                        inDrawing = false;
                        break;
                    case "w:p":
                        if (para != null) {
                            if (tableDepth >= 1 && cell != null) {
                                cell.paras.add(para);
                            } else if (tableDepth == 0) {
                                doc.blocks.add(para);
                            }
                            para = null;
                        }
                        break;
                    case "w:tc":
                        if (tableDepth == 1) {
                            cell = null;
                        }
                        break;
                    case "w:tr":
                        if (tableDepth == 1) {
                            row = null;
                        }
                        break;
                    case "w:tbl":
                        if (tableDepth == 1 && table != null) {
                            doc.blocks.add(table);
                            table = null;
                        }
                        tableDepth = Math.max(0, tableDepth - 1);
                        break;
                    default:
                        break;
                }
            }
        }
        return doc;
    }
}

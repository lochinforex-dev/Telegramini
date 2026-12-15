package org.telegram.ui;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * Pure Java helpers for the offline "FastMessengerHelper" (no Android classes here):
 * reads a .docx into simple paragraphs, writes a simple .docx, and pulls plain text out of a .pdf.
 * Only simple documents are supported, which is what the chat tells the user.
 */
public final class AssistantDocs {

    private AssistantDocs() {
    }

    /* ======================================================================
     *  DOCX reading
     * ====================================================================== */

    public static class Run {
        public String text = "";
        public boolean bold;
        public boolean italic;
        public float sizePt; // 0 = default
    }

    public static class Para {
        public final List<Run> runs = new ArrayList<>();
        public int align;       // 0 left, 1 center, 2 right
        public boolean bullet;
        public boolean heading;
        public float headingSize; // 0 = not a heading
        public boolean pageBreak;

        public String plainText() {
            StringBuilder sb = new StringBuilder();
            for (Run r : runs) {
                sb.append(r.text);
            }
            return sb.toString();
        }
    }

    private static final int MAX_ENTRY = 40 * 1024 * 1024;

    /** Reads word/document.xml from a .docx stream. Returns an empty list when nothing readable was found. */
    public static List<Para> readDocx(InputStream in) throws IOException {
        byte[] xml = null;
        ZipInputStream zin = new ZipInputStream(in);
        try {
            ZipEntry e;
            while ((e = zin.getNextEntry()) != null) {
                if ("word/document.xml".equals(e.getName())) {
                    xml = readAll(zin, MAX_ENTRY);
                    break;
                }
            }
        } finally {
            try {
                zin.close();
            } catch (IOException ignored) {
            }
        }
        if (xml == null) {
            return new ArrayList<>();
        }
        return parseDocumentXml(new String(xml, StandardCharsets.UTF_8));
    }

    static List<Para> parseDocumentXml(String x) {
        List<Para> result = new ArrayList<>();
        int n = x.length();
        int i = 0;

        Para para = null;
        Run run = null;
        boolean inPPr = false;
        boolean inRPr = false;
        boolean inText = false;
        int tableDepth = 0;
        StringBuilder rowText = null;

        // table row accumulation: paragraphs inside a table cell are merged into one line per row
        while (i < n) {
            int lt = x.indexOf('<', i);
            if (lt < 0) {
                break;
            }
            if (inText && run != null && lt > i) {
                run.text += decode(x.substring(i, lt));
            }
            int gt = x.indexOf('>', lt);
            if (gt < 0) {
                break;
            }
            String tag = x.substring(lt + 1, gt);
            i = gt + 1;
            boolean selfClose = tag.endsWith("/");
            if (selfClose) {
                tag = tag.substring(0, tag.length() - 1);
            }
            boolean closing = tag.startsWith("/");
            String name = closing ? tag.substring(1) : tag;
            int sp = indexOfSpace(name);
            String attrs = "";
            if (sp >= 0) {
                attrs = name.substring(sp);
                name = name.substring(0, sp);
            }

            if (closing) {
                switch (name) {
                    case "w:t":
                        inText = false;
                        break;
                    case "w:r":
                        if (para != null && run != null) {
                            if (!run.text.isEmpty()) {
                                para.runs.add(run);
                            }
                        }
                        run = null;
                        break;
                    case "w:pPr":
                        inPPr = false;
                        break;
                    case "w:rPr":
                        inRPr = false;
                        break;
                    case "w:p":
                        if (para != null) {
                            if (tableDepth > 0) {
                                String t = para.plainText();
                                if (rowText != null && !t.isEmpty()) {
                                    if (rowText.length() > 0 && !endsWithSeparator(rowText)) {
                                        rowText.append(' ');
                                    }
                                    rowText.append(t);
                                }
                            } else {
                                result.add(para);
                            }
                        }
                        para = null;
                        run = null;
                        break;
                    case "w:tc":
                        if (rowText != null) {
                            rowText.append("  |  ");
                        }
                        break;
                    case "w:tr":
                        if (rowText != null) {
                            String line = rowText.toString();
                            if (line.endsWith("  |  ")) {
                                line = line.substring(0, line.length() - 5);
                            }
                            Para row = new Para();
                            Run r = new Run();
                            r.text = line;
                            row.runs.add(r);
                            result.add(row);
                            rowText = new StringBuilder();
                        }
                        break;
                    case "w:tbl":
                        tableDepth = Math.max(0, tableDepth - 1);
                        if (tableDepth == 0) {
                            rowText = null;
                            Para gap = new Para();
                            result.add(gap);
                        }
                        break;
                    default:
                        break;
                }
                continue;
            }

            switch (name) {
                case "w:tbl":
                    tableDepth++;
                    if (tableDepth == 1) {
                        rowText = new StringBuilder();
                    }
                    break;
                case "w:p":
                    if (!selfClose) {
                        para = new Para();
                    } else if (tableDepth == 0) {
                        result.add(new Para());
                    }
                    break;
                case "w:pPr":
                    if (!selfClose) {
                        inPPr = true;
                    }
                    break;
                case "w:pStyle": {
                    String v = attr(attrs, "w:val");
                    if (para != null && v != null) {
                        applyStyle(para, v);
                    }
                    break;
                }
                case "w:jc": {
                    String v = attr(attrs, "w:val");
                    if (para != null && v != null) {
                        if (v.equals("center")) {
                            para.align = 1;
                        } else if (v.equals("right") || v.equals("end")) {
                            para.align = 2;
                        }
                    }
                    break;
                }
                case "w:numPr":
                    if (para != null) {
                        para.bullet = true;
                    }
                    break;
                case "w:r":
                    if (!selfClose) {
                        run = new Run();
                        if (para != null && para.heading) {
                            run.bold = true;
                            run.sizePt = para.headingSize;
                        }
                    }
                    break;
                case "w:rPr":
                    if (!selfClose) {
                        inRPr = true;
                    }
                    break;
                case "w:b":
                    if (inRPr && !inPPr && run != null) {
                        run.bold = isOn(attrs);
                    }
                    break;
                case "w:i":
                    if (inRPr && !inPPr && run != null) {
                        run.italic = isOn(attrs);
                    }
                    break;
                case "w:sz": {
                    String v = attr(attrs, "w:val");
                    if (inRPr && !inPPr && run != null && v != null) {
                        try {
                            run.sizePt = Integer.parseInt(v.trim()) / 2f;
                        } catch (NumberFormatException ignored) {
                        }
                    }
                    break;
                }
                case "w:t":
                    if (!selfClose && run != null) {
                        inText = true;
                    }
                    break;
                case "w:tab":
                    if (run != null && !inPPr && !inRPr) {
                        run.text += "\t";
                    }
                    break;
                case "w:br": {
                    String type = attr(attrs, "w:type");
                    if (run != null) {
                        if ("page".equals(type)) {
                            if (para != null) {
                                para.pageBreak = true;
                            }
                        } else {
                            run.text += "\n";
                        }
                    }
                    break;
                }
                default:
                    break;
            }
        }
        // drop trailing empty paragraphs
        while (!result.isEmpty() && result.get(result.size() - 1).runs.isEmpty() && !result.get(result.size() - 1).pageBreak) {
            result.remove(result.size() - 1);
        }
        return result;
    }

    private static boolean endsWithSeparator(StringBuilder sb) {
        int len = sb.length();
        return len >= 5 && sb.substring(len - 5).equals("  |  ");
    }

    private static void applyStyle(Para p, String style) {
        String s = style.toLowerCase();
        if (s.equals("title")) {
            p.heading = true;
            p.headingSize = 24;
        } else if (s.startsWith("heading") || s.startsWith("sarlavha") || s.startsWith("заголовок")) {
            p.heading = true;
            int level = 1;
            for (int i = s.length() - 1; i >= 0; i--) {
                char c = s.charAt(i);
                if (c >= '1' && c <= '9') {
                    level = c - '0';
                    break;
                }
            }
            p.headingSize = level == 1 ? 20 : level == 2 ? 16 : 14;
        } else if (s.contains("listparagraph") || s.contains("list")) {
            p.bullet = true;
        }
    }

    private static boolean isOn(String attrs) {
        String v = attr(attrs, "w:val");
        return v == null || !(v.equals("0") || v.equalsIgnoreCase("false") || v.equalsIgnoreCase("off") || v.equalsIgnoreCase("none"));
    }

    private static int indexOfSpace(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == ' ' || c == '\t' || c == '\n' || c == '\r') {
                return i;
            }
        }
        return -1;
    }

    private static String attr(String attrs, String key) {
        int k = attrs.indexOf(key + "=");
        if (k < 0) {
            return null;
        }
        int q = k + key.length() + 1;
        if (q >= attrs.length()) {
            return null;
        }
        char quote = attrs.charAt(q);
        if (quote != '"' && quote != '\'') {
            return null;
        }
        int end = attrs.indexOf(quote, q + 1);
        if (end < 0) {
            return null;
        }
        return attrs.substring(q + 1, end);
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
                        case "amp":
                            rep = "&";
                            break;
                        case "lt":
                            rep = "<";
                            break;
                        case "gt":
                            rep = ">";
                            break;
                        case "quot":
                            rep = "\"";
                            break;
                        case "apos":
                            rep = "'";
                            break;
                        default:
                            if (ent.startsWith("#x") || ent.startsWith("#X")) {
                                try {
                                    rep = new String(Character.toChars(Integer.parseInt(ent.substring(2), 16)));
                                } catch (Exception ignored) {
                                }
                            } else if (ent.startsWith("#")) {
                                try {
                                    rep = new String(Character.toChars(Integer.parseInt(ent.substring(1))));
                                } catch (Exception ignored) {
                                }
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

    /* ======================================================================
     *  DOCX writing
     * ====================================================================== */

    /**
     * Builds a very simple .docx. A paragraph equal to "\f" becomes a page break.
     */
    public static byte[] writeDocx(List<String> paragraphs) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        ZipOutputStream z = new ZipOutputStream(bos);

        putEntry(z, "[Content_Types].xml",
                "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
                        + "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">"
                        + "<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>"
                        + "<Default Extension=\"xml\" ContentType=\"application/xml\"/>"
                        + "<Override PartName=\"/word/document.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml\"/>"
                        + "</Types>");
        putEntry(z, "_rels/.rels",
                "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
                        + "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">"
                        + "<Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument\" Target=\"word/document.xml\"/>"
                        + "</Relationships>");

        StringBuilder body = new StringBuilder();
        body.append("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>");
        body.append("<w:document xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\"><w:body>");
        for (String p : paragraphs) {
            if ("\f".equals(p)) {
                body.append("<w:p><w:r><w:br w:type=\"page\"/></w:r></w:p>");
                continue;
            }
            body.append("<w:p><w:r><w:t xml:space=\"preserve\">").append(escape(p)).append("</w:t></w:r></w:p>");
        }
        body.append("<w:sectPr><w:pgSz w:w=\"11906\" w:h=\"16838\"/>"
                + "<w:pgMar w:top=\"1134\" w:right=\"1134\" w:bottom=\"1134\" w:left=\"1134\" w:header=\"708\" w:footer=\"708\" w:gutter=\"0\"/>"
                + "</w:sectPr></w:body></w:document>");
        putEntry(z, "word/document.xml", body.toString());
        z.close();
        return bos.toByteArray();
    }

    private static void putEntry(ZipOutputStream z, String name, String content) throws IOException {
        z.putNextEntry(new ZipEntry(name));
        z.write(content.getBytes(StandardCharsets.UTF_8));
        z.closeEntry();
    }

    private static String escape(String s) {
        StringBuilder sb = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '&':
                    sb.append("&amp;");
                    break;
                case '<':
                    sb.append("&lt;");
                    break;
                case '>':
                    sb.append("&gt;");
                    break;
                default:
                    // control characters are not allowed in XML 1.0
                    if (c >= 0x20 || c == '\t' || c == '\n') {
                        sb.append(c);
                    }
            }
        }
        return sb.toString();
    }

    /* ======================================================================
     *  PDF text extraction
     * ====================================================================== */

    private static final Charset LATIN1 = StandardCharsets.ISO_8859_1;
    private static final int MAX_PDF = 40 * 1024 * 1024;

    private static class PdfObj {
        int id;
        String dict = "";
        byte[] stream; // raw (still compressed)
    }

    private static class PdfFont {
        Map<Integer, String> toUni = new HashMap<>();
        Map<Integer, Double> widths = new HashMap<>();
        double defaultWidth = 500;
        boolean twoByte;
        boolean hasMap;
        boolean bold, italic;
        int family; // 0 sans, 1 serif, 2 monospace

        double widthOf(int code) {
            Double w = widths.get(code);
            if (w == null && widths.isEmpty() && !twoByte && code >= 32 && code <= 126) {
                // a standard font without a /Widths list: use the widths of Helvetica, a little narrower for serif
                return HELV[code - 32] * (family == 1 ? 0.93 : family == 2 ? 1.08 : 1.0) / 1000.0;
            }
            return (w == null ? defaultWidth : w) / 1000.0;
        }

        private static final int[] HELV = {278, 278, 355, 556, 556, 889, 667, 191, 333, 333, 389, 584, 278, 333, 278, 278,
                556, 556, 556, 556, 556, 556, 556, 556, 556, 556, 278, 278, 584, 584, 584, 556,
                1015, 667, 667, 722, 722, 667, 611, 778, 722, 278, 500, 667, 556, 833, 722, 778,
                667, 778, 722, 667, 611, 722, 667, 944, 667, 667, 611, 278, 278, 278, 469, 556,
                333, 556, 556, 500, 556, 556, 278, 556, 556, 222, 222, 500, 222, 833, 556, 556,
                556, 556, 333, 500, 278, 556, 500, 722, 500, 500, 500, 334, 260, 334, 584};
    }

    private static class PdfDoc {
        final Map<Integer, PdfObj> objs = new HashMap<>();
        final Map<Integer, PdfFont> fontCache = new HashMap<>();
        boolean encrypted;
    }

    public static class PdfResult {
        public final List<String> pages = new ArrayList<>();
        public boolean encrypted;
    }

    /** Extracts text page by page. Pages may be empty when the PDF is a scan or uses unsupported fonts. */
    public static PdfResult extractPdfText(byte[] pdf) {
        PdfResult result = new PdfResult();
        if (pdf == null || pdf.length < 20 || pdf.length > MAX_PDF) {
            return result;
        }
        PdfDoc doc = new PdfDoc();
        try {
            String s = new String(pdf, LATIN1);
            loadObjects(s, pdf, doc);
            result.encrypted = doc.encrypted;
            if (doc.encrypted) {
                return result;
            }
            List<Integer> pageIds = orderedPages(doc);
            for (int pid : pageIds) {
                String text;
                try {
                    text = extractPage(doc, pid);
                } catch (Exception e) {
                    text = "";
                }
                result.pages.add(text);
            }
        } catch (Throwable ignored) {
        }
        return result;
    }

    private static final Pattern OBJ_RE = Pattern.compile("(?<![0-9])(\\d{1,8})\\s+(\\d{1,5})\\s+obj\\b");

    private static void loadObjects(String s, byte[] raw, PdfDoc doc) {
        Matcher m = OBJ_RE.matcher(s);
        int pos = 0;
        List<PdfObj> objStms = new ArrayList<>();
        while (pos < s.length() && m.find(pos)) {
            PdfObj o = new PdfObj();
            o.id = Integer.parseInt(m.group(1));
            int bodyStart = m.end();
            int dictEnd = dictEndIndex(s, bodyStart);
            int next;
            if (dictEnd < 0) {
                int endObj = s.indexOf("endobj", bodyStart);
                if (endObj < 0) {
                    endObj = s.length();
                }
                o.dict = s.substring(bodyStart, endObj);
                next = endObj + 6;
            } else {
                o.dict = s.substring(bodyStart, dictEnd);
                int k = dictEnd;
                while (k < s.length() && isWs(s.charAt(k))) {
                    k++;
                }
                if (s.startsWith("stream", k)) {
                    int ds = k + 6;
                    if (ds < s.length() && s.charAt(ds) == '\r') {
                        ds++;
                    }
                    if (ds < s.length() && s.charAt(ds) == '\n') {
                        ds++;
                    }
                    int len = -1;
                    Matcher lm = Pattern.compile("/Length\\s+(\\d+)(\\s+\\d+\\s+R)?").matcher(o.dict);
                    if (lm.find() && lm.group(2) == null) {
                        len = Integer.parseInt(lm.group(1));
                    } else if (lm.find(0) && lm.group(2) != null) {
                        PdfObj lo = doc.objs.get(Integer.parseInt(lm.group(1)));
                        if (lo != null) {
                            try {
                                len = Integer.parseInt(lo.dict.trim().split("\\s+")[0]);
                            } catch (Exception ignored) {
                            }
                        }
                    }
                    int end = -1;
                    if (len >= 0 && ds + len <= raw.length) {
                        int t = ds + len;
                        while (t < s.length() && isWs(s.charAt(t))) {
                            t++;
                        }
                        if (s.startsWith("endstream", t)) {
                            end = ds + len;
                        }
                    }
                    if (end < 0) {
                        int es = s.indexOf("endstream", ds);
                        if (es < 0) {
                            es = raw.length;
                        }
                        end = es;
                        // strip a single EOL before endstream
                        if (end > ds && raw[end - 1] == '\n') {
                            end--;
                        }
                        if (end > ds && raw[end - 1] == '\r') {
                            end--;
                        }
                    }
                    o.stream = new byte[Math.max(0, end - ds)];
                    System.arraycopy(raw, ds, o.stream, 0, o.stream.length);
                    int eo = s.indexOf("endobj", end);
                    next = eo < 0 ? end : eo + 6;
                } else {
                    int eo = s.indexOf("endobj", dictEnd);
                    next = eo < 0 ? dictEnd : eo + 6;
                    // plain value object such as an array: keep text after the dict too
                    if (eo > dictEnd) {
                        o.dict = s.substring(bodyStart, eo);
                    }
                }
            }
            doc.objs.put(o.id, o);
            if (o.dict.contains("/ObjStm")) {
                objStms.add(o);
            }
            if (o.dict.contains("/Encrypt")) {
                doc.encrypted = true;
            }
            pos = Math.max(next, m.end());
        }
        if (s.contains("/Encrypt") && s.contains("trailer")) {
            // trailer-level /Encrypt (classic xref table)
            int tr = s.lastIndexOf("trailer");
            if (tr >= 0 && s.indexOf("/Encrypt", tr) > 0) {
                doc.encrypted = true;
            }
        }
        for (PdfObj os : objStms) {
            try {
                readObjStm(doc, os);
            } catch (Exception ignored) {
            }
        }
        // an XRef stream can carry /Encrypt in its dictionary, handled above through o.dict check
    }

    private static boolean isWs(char c) {
        return c == ' ' || c == '\n' || c == '\r' || c == '\t' || c == '\f' || c == 0;
    }

    /** Index right after the matching ">>" of a dictionary starting at (or after whitespace from) start; -1 if body is not a dict. */
    private static int dictEndIndex(String s, int start) {
        int i = start;
        while (i < s.length() && isWs(s.charAt(i))) {
            i++;
        }
        if (!s.startsWith("<<", i)) {
            return -1;
        }
        int depth = 0;
        while (i < s.length() - 1) {
            char c = s.charAt(i);
            if (c == '<' && s.charAt(i + 1) == '<') {
                depth++;
                i += 2;
            } else if (c == '>' && s.charAt(i + 1) == '>') {
                depth--;
                i += 2;
                if (depth == 0) {
                    return i;
                }
            } else if (c == '(') {
                i = skipLiteral(s, i);
            } else {
                i++;
            }
        }
        return -1;
    }

    private static int skipLiteral(String s, int i) {
        int depth = 0;
        while (i < s.length()) {
            char c = s.charAt(i);
            if (c == '\\') {
                i += 2;
                continue;
            }
            if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth--;
                if (depth == 0) {
                    return i + 1;
                }
            }
            i++;
        }
        return i;
    }

    private static void readObjStm(PdfDoc doc, PdfObj os) {
        byte[] data = decodeStream(os);
        if (data == null) {
            return;
        }
        int n = intAfter(os.dict, "/N", 0);
        int first = intAfter(os.dict, "/First", 0);
        String s = new String(data, LATIN1);
        String header = s.substring(0, Math.min(first, s.length()));
        String[] parts = header.trim().split("\\s+");
        int[] ids = new int[n];
        int[] offs = new int[n];
        int cnt = 0;
        for (int i = 0; i + 1 < parts.length && cnt < n; i += 2) {
            try {
                ids[cnt] = Integer.parseInt(parts[i]);
                offs[cnt] = Integer.parseInt(parts[i + 1]);
                cnt++;
            } catch (NumberFormatException e) {
                break;
            }
        }
        for (int k = 0; k < cnt; k++) {
            int start = first + offs[k];
            int end = k + 1 < cnt ? first + offs[k + 1] : s.length();
            if (start < 0 || start > s.length() || end > s.length() || end < start) {
                continue;
            }
            PdfObj o = new PdfObj();
            o.id = ids[k];
            o.dict = s.substring(start, end);
            if (!doc.objs.containsKey(o.id)) {
                doc.objs.put(o.id, o);
            }
        }
    }

    private static int intAfter(String dict, String key, int def) {
        Matcher m = Pattern.compile(Pattern.quote(key) + "\\s+(-?\\d+)").matcher(dict);
        if (m.find()) {
            try {
                return Integer.parseInt(m.group(1));
            } catch (NumberFormatException ignored) {
            }
        }
        return def;
    }

    private static byte[] decodeStream(PdfObj o) {
        if (o == null || o.stream == null) {
            return null;
        }
        String d = o.dict;
        int fi = d.indexOf("/Filter");
        if (fi < 0) {
            return o.stream;
        }
        // names after /Filter: either one name or an array of names
        int i = fi + 7;
        while (i < d.length() && isWs(d.charAt(i))) {
            i++;
        }
        String names;
        if (i < d.length() && d.charAt(i) == '[') {
            int e = d.indexOf(']', i);
            names = d.substring(i + 1, e < 0 ? d.length() : e);
        } else {
            Matcher m = Pattern.compile("^/[A-Za-z0-9]+").matcher(d.substring(Math.min(i, d.length())));
            names = m.find() ? m.group() : "";
        }
        byte[] data = o.stream;
        Matcher fm = Pattern.compile("/([A-Za-z0-9]+)").matcher(names);
        while (fm.find()) {
            String f = fm.group(1);
            if (f.equals("FlateDecode") || f.equals("Fl")) {
                data = inflate(data);
            } else if (f.equals("ASCII85Decode") || f.equals("A85")) {
                data = ascii85(data);
            } else if (f.equals("ASCIIHexDecode") || f.equals("AHx")) {
                data = asciiHex(data);
            } else {
                return null;
            }
            if (data == null) {
                return null;
            }
        }
        return data;
    }

    private static byte[] ascii85(byte[] in) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(in.length);
        long acc = 0;
        int cnt = 0;
        int i = 0;
        // optional <~ prefix
        while (i < in.length && isWs((char) (in[i] & 0xFF))) {
            i++;
        }
        if (i + 1 < in.length && in[i] == '<' && in[i + 1] == '~') {
            i += 2;
        }
        for (; i < in.length; i++) {
            int ch = in[i] & 0xFF;
            if (isWs((char) ch)) {
                continue;
            }
            if (ch == '~') {
                break;
            }
            if (ch == 'z' && cnt == 0) {
                out.write(0);
                out.write(0);
                out.write(0);
                out.write(0);
                continue;
            }
            if (ch < '!' || ch > 'u') {
                continue;
            }
            acc = acc * 85 + (ch - '!');
            cnt++;
            if (cnt == 5) {
                out.write((int) (acc >> 24) & 0xFF);
                out.write((int) (acc >> 16) & 0xFF);
                out.write((int) (acc >> 8) & 0xFF);
                out.write((int) acc & 0xFF);
                acc = 0;
                cnt = 0;
            }
        }
        if (cnt > 1) {
            for (int k = cnt; k < 5; k++) {
                acc = acc * 85 + 84;
            }
            for (int k = 0; k < cnt - 1; k++) {
                out.write((int) (acc >> (24 - 8 * k)) & 0xFF);
            }
        }
        return out.toByteArray();
    }

    private static byte[] asciiHex(byte[] in) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(in.length / 2);
        int hi = -1;
        for (byte b : in) {
            int ch = b & 0xFF;
            if (ch == '>') {
                break;
            }
            int v = Character.digit(ch, 16);
            if (v < 0) {
                continue;
            }
            if (hi < 0) {
                hi = v;
            } else {
                out.write(hi * 16 + v);
                hi = -1;
            }
        }
        if (hi >= 0) {
            out.write(hi * 16);
        }
        return out.toByteArray();
    }

    private static byte[] inflate(byte[] in) {
        Inflater inf = new Inflater();
        inf.setInput(in);
        ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(1024, in.length * 3));
        byte[] buf = new byte[16384];
        try {
            while (!inf.finished()) {
                int r = inf.inflate(buf);
                if (r == 0) {
                    if (inf.needsInput() || inf.needsDictionary()) {
                        break;
                    }
                }
                out.write(buf, 0, r);
                if (out.size() > 80 * 1024 * 1024) {
                    break;
                }
            }
        } catch (DataFormatException e) {
            // keep what was decoded so far
        } finally {
            inf.end();
        }
        return out.size() == 0 ? null : out.toByteArray();
    }

    /* ----- page tree ----- */

    private static List<Integer> orderedPages(PdfDoc doc) {
        List<Integer> ordered = new ArrayList<>();
        HashSet<Integer> seen = new HashSet<>();
        int root = -1;
        for (PdfObj o : doc.objs.values()) {
            if (o.dict.contains("/Type") && Pattern.compile("/Type\\s*/Catalog").matcher(o.dict).find()) {
                Matcher m = Pattern.compile("/Pages\\s+(\\d+)\\s+\\d+\\s+R").matcher(o.dict);
                if (m.find()) {
                    root = Integer.parseInt(m.group(1));
                    break;
                }
            }
        }
        if (root >= 0) {
            walkPages(doc, root, ordered, seen, 0);
        }
        if (ordered.isEmpty()) {
            // fall back: every /Type /Page object, in object-number order
            List<Integer> ids = new ArrayList<>(doc.objs.keySet());
            java.util.Collections.sort(ids);
            for (int id : ids) {
                if (isPage(doc.objs.get(id))) {
                    ordered.add(id);
                }
            }
        }
        return ordered;
    }

    private static boolean isPage(PdfObj o) {
        return o != null && Pattern.compile("/Type\\s*/Page(?![a-zA-Z])").matcher(o.dict).find();
    }

    private static void walkPages(PdfDoc doc, int id, List<Integer> out, HashSet<Integer> seen, int depth) {
        if (depth > 40 || !seen.add(id)) {
            return;
        }
        PdfObj o = doc.objs.get(id);
        if (o == null) {
            return;
        }
        if (isPage(o)) {
            out.add(id);
            return;
        }
        int k = o.dict.indexOf("/Kids");
        if (k < 0) {
            return;
        }
        int lb = o.dict.indexOf('[', k);
        int rb = lb < 0 ? -1 : o.dict.indexOf(']', lb);
        if (lb < 0 || rb < 0) {
            return;
        }
        Matcher m = Pattern.compile("(\\d+)\\s+\\d+\\s+R").matcher(o.dict.substring(lb, rb));
        while (m.find()) {
            walkPages(doc, Integer.parseInt(m.group(1)), out, seen, depth + 1);
        }
    }

    /* ----- page content ----- */

    private static String extractPage(PdfDoc doc, int pageId) {
        PdfObj page = doc.objs.get(pageId);
        if (page == null) {
            return "";
        }
        Map<String, Integer> fontRefs = fontsOfPage(doc, page);
        return interpret(doc, pageContent(doc, page), fontRefs);
    }

    private static String pageContent(PdfDoc doc, PdfObj page) {
        StringBuilder content = new StringBuilder();
        String cd = page.dict;
        int ci = cd.indexOf("/Contents");
        if (ci >= 0) {
            String rest = cd.substring(ci + 9).trim();
            List<Integer> refs = new ArrayList<>();
            if (rest.startsWith("[")) {
                int rb = rest.indexOf(']');
                Matcher m = Pattern.compile("(\\d+)\\s+\\d+\\s+R").matcher(rest.substring(0, Math.max(0, rb)));
                while (m.find()) {
                    refs.add(Integer.parseInt(m.group(1)));
                }
            } else {
                Matcher m = Pattern.compile("^(\\d+)\\s+\\d+\\s+R").matcher(rest);
                if (m.find()) {
                    PdfObj ref = doc.objs.get(Integer.parseInt(m.group(1)));
                    if (ref != null && ref.stream == null && ref.dict.trim().startsWith("[")) {
                        Matcher m2 = Pattern.compile("(\\d+)\\s+\\d+\\s+R").matcher(ref.dict);
                        while (m2.find()) {
                            refs.add(Integer.parseInt(m2.group(1)));
                        }
                    } else {
                        refs.add(Integer.parseInt(m.group(1)));
                    }
                }
            }
            for (int r : refs) {
                byte[] data = decodeStream(doc.objs.get(r));
                if (data != null) {
                    content.append(new String(data, LATIN1)).append('\n');
                }
            }
        }
        return content.toString();
    }

    private static Map<String, Integer> fontsOfPage(PdfDoc doc, PdfObj page) {
        Map<String, Integer> map = new HashMap<>();
        PdfObj cur = page;
        int guard = 0;
        while (cur != null && guard++ < 20) {
            String res = valueOf(doc, cur.dict, "/Resources");
            if (res != null) {
                String fonts = valueOf(doc, res, "/Font");
                if (fonts != null) {
                    Matcher m = Pattern.compile("/([^\\s/<>\\[\\]()]+)\\s+(\\d+)\\s+\\d+\\s+R").matcher(fonts);
                    while (m.find()) {
                        map.put(m.group(1), Integer.parseInt(m.group(2)));
                    }
                    return map;
                }
            }
            Matcher pm = Pattern.compile("/Parent\\s+(\\d+)\\s+\\d+\\s+R").matcher(cur.dict);
            if (!pm.find()) {
                break;
            }
            cur = doc.objs.get(Integer.parseInt(pm.group(1)));
        }
        return map;
    }

    /** Returns the dictionary text for a key: inline "<<...>>", or the dict of a referenced object. */
    private static String valueOf(PdfDoc doc, String dict, String key) {
        Matcher km = Pattern.compile(Pattern.quote(key) + "(?![A-Za-z])").matcher(dict);
        if (!km.find()) {
            return null;
        }
        int i = km.end();
        while (i < dict.length() && isWs(dict.charAt(i))) {
            i++;
        }
        if (dict.startsWith("<<", i)) {
            int end = dictEndIndex(dict, i);
            return end < 0 ? dict.substring(i) : dict.substring(i, end);
        }
        Matcher rm = Pattern.compile("^(\\d+)\\s+\\d+\\s+R").matcher(dict.substring(i));
        if (rm.find()) {
            PdfObj o = doc.objs.get(Integer.parseInt(rm.group(1)));
            return o == null ? null : o.dict;
        }
        return null;
    }

    private static PdfFont fontFor(PdfDoc doc, int objId) {
        PdfFont f = doc.fontCache.get(objId);
        if (f != null) {
            return f;
        }
        f = new PdfFont();
        PdfObj fo = doc.objs.get(objId);
        if (fo != null) {
            f.twoByte = fo.dict.contains("/Type0");
            Matcher bn = Pattern.compile("/BaseFont\\s*/([^\\s/<>\\[\\]()]+)").matcher(fo.dict);
            if (bn.find()) {
                String nm = bn.group(1).toLowerCase(java.util.Locale.ROOT);
                f.bold = nm.contains("bold") || nm.contains("black") || nm.contains("heavy") || nm.contains("semibold") || nm.contains("demi");
                f.italic = nm.contains("italic") || nm.contains("oblique") || nm.endsWith("-it") || nm.contains(",it");
                if (nm.contains("courier") || nm.contains("mono") || nm.contains("consolas")) {
                    f.family = 2;
                } else if (nm.contains("times") || nm.contains("serif") && !nm.contains("sans") || nm.contains("georgia")
                        || nm.contains("garamond") || nm.contains("palatino") || nm.contains("cambria") || nm.contains("minion")
                        || nm.contains("bookman") || nm.contains("century") || nm.contains("liberationserif")) {
                    f.family = 1;
                }
            }
            Matcher m = Pattern.compile("/ToUnicode\\s+(\\d+)\\s+\\d+\\s+R").matcher(fo.dict);
            if (m.find()) {
                byte[] data = decodeStream(doc.objs.get(Integer.parseInt(m.group(1))));
                if (data != null) {
                    parseCMap(new String(data, LATIN1), f);
                }
            }
            try {
                parseWidths(doc, fo, f);
            } catch (Exception ignored) {
            }
        }
        doc.fontCache.put(objId, f);
        return f;
    }

    /** Inner text of an array value (inline "[...]" or a referenced array object). */
    private static String arrayValue(PdfDoc doc, String dict, String key) {
        Matcher km = Pattern.compile(Pattern.quote(key) + "(?![A-Za-z])").matcher(dict);
        if (!km.find()) {
            return null;
        }
        int i = km.end();
        while (i < dict.length() && isWs(dict.charAt(i))) {
            i++;
        }
        if (i < dict.length() && dict.charAt(i) == '[') {
            return balancedArray(dict, i);
        }
        Matcher rm = Pattern.compile("^(\\d+)\\s+\\d+\\s+R").matcher(dict.substring(i));
        if (rm.find()) {
            PdfObj o = doc.objs.get(Integer.parseInt(rm.group(1)));
            if (o != null) {
                int lb = o.dict.indexOf('[');
                if (lb >= 0) {
                    return balancedArray(o.dict, lb);
                }
            }
        }
        return null;
    }

    private static String balancedArray(String s, int lb) {
        int depth = 0;
        for (int i = lb; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '[') {
                depth++;
            } else if (c == ']') {
                depth--;
                if (depth == 0) {
                    return s.substring(lb + 1, i);
                }
            }
        }
        return s.substring(lb + 1);
    }

    private static void parseWidths(PdfDoc doc, PdfObj fo, PdfFont f) {
        if (fo.dict.contains("/Type0")) {
            String desc = arrayValue(doc, fo.dict, "/DescendantFonts");
            PdfObj d = null;
            if (desc != null) {
                Matcher m = Pattern.compile("(\\d+)\\s+\\d+\\s+R").matcher(desc);
                if (m.find()) {
                    d = doc.objs.get(Integer.parseInt(m.group(1)));
                }
            } else {
                Matcher m = Pattern.compile("/DescendantFonts\\s+(\\d+)\\s+\\d+\\s+R").matcher(fo.dict);
                if (m.find()) {
                    d = doc.objs.get(Integer.parseInt(m.group(1)));
                }
            }
            if (d == null) {
                return;
            }
            f.defaultWidth = intAfter(d.dict, "/DW", 1000);
            String w = arrayValue(doc, d.dict, "/W");
            if (w == null) {
                return;
            }
            // tokens: number, '[' , ']'
            Matcher t = Pattern.compile("\\[|\\]|-?\\d+(?:\\.\\d+)?").matcher(w);
            List<String> tok = new ArrayList<>();
            while (t.find()) {
                tok.add(t.group());
            }
            int i = 0;
            while (i < tok.size()) {
                if (tok.get(i).equals("[") || tok.get(i).equals("]")) {
                    i++;
                    continue;
                }
                int c1 = (int) Double.parseDouble(tok.get(i));
                if (i + 1 < tok.size() && tok.get(i + 1).equals("[")) {
                    int j = i + 2;
                    int code = c1;
                    while (j < tok.size() && !tok.get(j).equals("]")) {
                        f.widths.put(code++, Double.parseDouble(tok.get(j)));
                        j++;
                    }
                    i = j + 1;
                } else if (i + 2 < tok.size()) {
                    int c2 = (int) Double.parseDouble(tok.get(i + 1));
                    double wv = Double.parseDouble(tok.get(i + 2));
                    if (c2 - c1 < 70000) {
                        for (int code = c1; code <= c2; code++) {
                            f.widths.put(code, wv);
                        }
                    }
                    i += 3;
                } else {
                    break;
                }
            }
        } else {
            int first = intAfter(fo.dict, "/FirstChar", 0);
            String w = arrayValue(doc, fo.dict, "/Widths");
            if (w == null) {
                return;
            }
            Matcher t = Pattern.compile("-?\\d+(?:\\.\\d+)?").matcher(w);
            int code = first;
            while (t.find()) {
                f.widths.put(code++, Double.parseDouble(t.group()));
            }
        }
    }

    private static final Pattern HEX = Pattern.compile("<([0-9A-Fa-f\\s]*)>");

    private static void parseCMap(String cmap, PdfFont f) {
        // codespace ranges decide the code length
        Matcher cs = Pattern.compile("begincodespacerange\\s*<([0-9A-Fa-f]+)>").matcher(cmap);
        if (cs.find()) {
            f.twoByte = cs.group(1).length() >= 4;
        }
        int idx = 0;
        while (true) {
            int b = cmap.indexOf("beginbfchar", idx);
            if (b < 0) {
                break;
            }
            int e = cmap.indexOf("endbfchar", b);
            if (e < 0) {
                e = cmap.length();
            }
            Matcher m = Pattern.compile("<([0-9A-Fa-f]+)>\\s*<([0-9A-Fa-f]*)>").matcher(cmap.substring(b, e));
            while (m.find()) {
                f.toUni.put(Integer.parseInt(m.group(1), 16), utf16(m.group(2)));
                f.hasMap = true;
            }
            idx = e;
        }
        idx = 0;
        while (true) {
            int b = cmap.indexOf("beginbfrange", idx);
            if (b < 0) {
                break;
            }
            int e = cmap.indexOf("endbfrange", b);
            if (e < 0) {
                e = cmap.length();
            }
            String block = cmap.substring(b + 12, e);
            Matcher m = Pattern.compile("<([0-9A-Fa-f]+)>\\s*<([0-9A-Fa-f]+)>\\s*(<[0-9A-Fa-f]*>|\\[[^\\]]*\\])").matcher(block);
            while (m.find()) {
                int lo = Integer.parseInt(m.group(1), 16);
                int hi = Integer.parseInt(m.group(2), 16);
                String dst = m.group(3);
                if (hi - lo > 65535) {
                    continue;
                }
                if (dst.startsWith("[")) {
                    Matcher hm = HEX.matcher(dst);
                    int code = lo;
                    while (hm.find() && code <= hi) {
                        f.toUni.put(code++, utf16(hm.group(1)));
                    }
                } else {
                    String base = utf16(dst.substring(1, dst.length() - 1));
                    for (int c = lo; c <= hi; c++) {
                        if (base.isEmpty()) {
                            break;
                        }
                        int last = base.codePointBefore(base.length());
                        String prefix = base.substring(0, base.length() - Character.charCount(last));
                        f.toUni.put(c, prefix + new String(Character.toChars(last + (c - lo))));
                    }
                }
                f.hasMap = true;
            }
            idx = e;
        }
    }

    private static String utf16(String hex) {
        hex = hex.replaceAll("\\s+", "");
        if (hex.length() % 4 != 0) {
            // single byte codes
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i + 2 <= hex.length(); i += 2) {
                sb.append((char) Integer.parseInt(hex.substring(i, i + 2), 16));
            }
            return sb.toString();
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i + 4 <= hex.length(); i += 4) {
            sb.append((char) Integer.parseInt(hex.substring(i, i + 4), 16));
        }
        return sb.toString();
    }

    /* ----- content stream interpreter ----- */

    private static class Tok {
        static final int NUM = 0, STR = 1, NAME = 2, OP = 3, ARR = 4;
        int type;
        double num;
        String str;   // string bytes as latin1, name without slash, or operator
        List<Tok> arr;
    }

    private static class Frag {
        double x, w, fs;
        String text;
        boolean bold, italic;
        int family;
    }

    private static class TLine {
        double y, fs;
        final List<Frag> frags = new ArrayList<>();
    }

    private static String interpret(PdfDoc doc, String c, Map<String, Integer> fontRefs) {
        return linesToText(interpretLines(doc, c, fontRefs, null, null));
    }

    /** imgs (may be null) collects {objectId, x, y, scaleX, scaleY} of every picture drawn with "Do". */
    private static List<TLine> interpretLines(PdfDoc doc, String c, Map<String, Integer> fontRefs,
                                              Map<String, Integer> xobjects, List<double[]> imgs) {
        List<TLine> lines = new ArrayList<>();
        List<Tok> stack = new ArrayList<>();
        PdfFont font = null;
        double fontSize = 10;
        double charSp = 0, wordSp = 0, leading = 0;
        // text matrix: origin (e, f) and scale (a, d); pen is the text-space offset from that origin
        double a = 1, d = 1, e = 0, f = 0;
        double lineOrigin = 0, pen = 0;
        // current transformation matrix (scale + translation only), with q/Q stack
        double csx = 1, csy = 1, ctx = 0, cty = 0;
        List<double[]> ctmStack = new ArrayList<>();

        int[] pos = {0};
        Tok t;
        while ((t = nextTok(c, pos)) != null) {
            if (t.type != Tok.OP) {
                stack.add(t);
                if (stack.size() > 64) {
                    stack.remove(0);
                }
                continue;
            }
            String op = t.str;
            int n = stack.size();
            switch (op) {
                case "q":
                    ctmStack.add(new double[]{csx, csy, ctx, cty});
                    break;
                case "Q":
                    if (!ctmStack.isEmpty()) {
                        double[] v = ctmStack.remove(ctmStack.size() - 1);
                        csx = v[0];
                        csy = v[1];
                        ctx = v[2];
                        cty = v[3];
                    }
                    break;
                case "cm":
                    if (n >= 6) {
                        double ca = stack.get(n - 6).num;
                        double cd = stack.get(n - 3).num;
                        double ce = stack.get(n - 2).num;
                        double cf = stack.get(n - 1).num;
                        ctx = csx * ce + ctx;
                        cty = csy * cf + cty;
                        csx = csx * ca;
                        csy = csy * cd;
                    }
                    break;
                case "Do":
                    if (imgs != null && xobjects != null && n >= 1 && stack.get(n - 1).type == Tok.NAME) {
                        Integer xid = xobjects.get(stack.get(n - 1).str);
                        if (xid != null) {
                            imgs.add(new double[]{xid, ctx, cty, csx, csy});
                        }
                    }
                    break;
                case "BT":
                    a = 1;
                    d = 1;
                    e = 0;
                    f = 0;
                    lineOrigin = 0;
                    pen = 0;
                    break;
                case "Tf":
                    if (n >= 2 && stack.get(n - 2).type == Tok.NAME) {
                        Integer ref = fontRefs.get(stack.get(n - 2).str);
                        font = ref == null ? null : fontFor(doc, ref);
                        fontSize = stack.get(n - 1).num;
                        if (fontSize == 0) {
                            fontSize = 10;
                        }
                    }
                    break;
                case "Tc":
                    if (n >= 1) {
                        charSp = stack.get(n - 1).num;
                    }
                    break;
                case "Tw":
                    if (n >= 1) {
                        wordSp = stack.get(n - 1).num;
                    }
                    break;
                case "TL":
                    if (n >= 1) {
                        leading = stack.get(n - 1).num;
                    }
                    break;
                case "Td":
                case "TD":
                case "T*":
                case "'":
                case "\"": {
                    double tx = 0, ty = 0;
                    if (op.equals("Td") || op.equals("TD")) {
                        if (n < 2) {
                            break;
                        }
                        tx = stack.get(n - 2).num;
                        ty = stack.get(n - 1).num;
                        if (op.equals("TD")) {
                            leading = -ty;
                        }
                    } else {
                        ty = -leading;
                    }
                    e += (lineOrigin + tx) * a;
                    f += ty * d;
                    lineOrigin = 0;
                    pen = 0;
                    if ((op.equals("'") || op.equals("\"")) && n >= 1 && stack.get(n - 1).type == Tok.STR) {
                        String raw = stack.get(n - 1).str;
                        addFrag(lines, showString(raw, font), csx * (e + pen * a) + ctx, csy * f + cty,
                                showAdvance(raw, font, fontSize, charSp, wordSp) * Math.abs(a * csx), Math.abs(fontSize * d * csy), font);
                        pen += showAdvance(raw, font, fontSize, charSp, wordSp);
                    }
                    break;
                }
                case "Tm":
                    if (n >= 6) {
                        double na = stack.get(n - 6).num;
                        double nd = stack.get(n - 3).num;
                        a = na == 0 ? 1 : na;
                        d = nd == 0 ? 1 : nd;
                        e = stack.get(n - 2).num;
                        f = stack.get(n - 1).num;
                        lineOrigin = 0;
                        pen = 0;
                    }
                    break;
                case "Tj":
                    if (n >= 1 && stack.get(n - 1).type == Tok.STR) {
                        String raw = stack.get(n - 1).str;
                        double adv = showAdvance(raw, font, fontSize, charSp, wordSp);
                        addFrag(lines, showString(raw, font), csx * (e + pen * a) + ctx, csy * f + cty,
                                adv * Math.abs(a * csx), Math.abs(fontSize * d * csy), font);
                        pen += adv;
                    }
                    break;
                case "TJ":
                    if (n >= 1 && stack.get(n - 1).type == Tok.ARR) {
                        for (Tok el : stack.get(n - 1).arr) {
                            if (el.type == Tok.STR) {
                                double adv = showAdvance(el.str, font, fontSize, charSp, wordSp);
                                addFrag(lines, showString(el.str, font), csx * (e + pen * a) + ctx, csy * f + cty,
                                        adv * Math.abs(a * csx), Math.abs(fontSize * d * csy), font);
                                pen += adv;
                            } else if (el.type == Tok.NUM) {
                                pen -= el.num / 1000.0 * fontSize;
                            }
                        }
                    }
                    break;
                default:
                    break;
            }
            stack.clear();
        }
        return lines;
    }

    private static String linesToText(List<TLine> lines) {
        StringBuilder out = new StringBuilder();
        for (TLine l : lines) {
            java.util.Collections.sort(l.frags, new java.util.Comparator<Frag>() {
                @Override
                public int compare(Frag p, Frag q) {
                    return Double.compare(p.x, q.x);
                }
            });
            StringBuilder sb = new StringBuilder();
            Frag prev = null;
            for (Frag fr : l.frags) {
                if (prev != null) {
                    double gap = fr.x - (prev.x + prev.w);
                    boolean needSpace = gap > 0.18 * Math.max(fr.fs, 1);
                    boolean hasSpace = sb.length() > 0 && sb.charAt(sb.length() - 1) == ' ';
                    boolean startsSpace = !fr.text.isEmpty() && fr.text.charAt(0) == ' ';
                    if (needSpace && !hasSpace && !startsSpace) {
                        sb.append(' ');
                    }
                }
                sb.append(fr.text);
                prev = fr;
            }
            String ls = sb.toString().replaceAll("[ \\t]+$", "");
            if (!ls.isEmpty()) {
                out.append(ls).append('\n');
            }
        }
        return out.toString().trim();
    }

    private static void addFrag(List<TLine> lines, String text, double x, double y, double w, double fs, PdfFont font) {
        if (text == null || text.isEmpty()) {
            return;
        }
        Frag fr = new Frag();
        if (font != null) {
            fr.bold = font.bold;
            fr.italic = font.italic;
            fr.family = font.family;
        }
        fr.text = text;
        fr.x = x;
        fr.w = w;
        fr.fs = fs <= 0 ? 10 : fs;
        TLine target = null;
        int from = Math.max(0, lines.size() - 12);
        for (int i = lines.size() - 1; i >= from; i--) {
            TLine l = lines.get(i);
            if (Math.abs(l.y - y) <= 0.4 * Math.max(l.fs, fr.fs)) {
                target = l;
                break;
            }
        }
        if (target == null) {
            target = new TLine();
            target.y = y;
            target.fs = fr.fs;
            lines.add(target);
        }
        target.frags.add(fr);
    }

    private static double showAdvance(String raw, PdfFont font, double fontSize, double charSp, double wordSp) {
        double adv = 0;
        if (font != null && font.twoByte) {
            for (int i = 0; i + 1 < raw.length(); i += 2) {
                int code = (raw.charAt(i) << 8) | (raw.charAt(i + 1) & 0xFF);
                adv += font.widthOf(code) * fontSize + charSp;
            }
            return adv;
        }
        for (int i = 0; i < raw.length(); i++) {
            int code = raw.charAt(i) & 0xFF;
            adv += (font == null ? 0.5 : font.widthOf(code)) * fontSize + charSp;
            if (code == 32) {
                adv += wordSp;
            }
        }
        return adv;
    }

    private static String showString(String raw, PdfFont font) {
        StringBuilder sb = new StringBuilder();
        if (font != null && font.hasMap) {
            if (font.twoByte) {
                for (int i = 0; i + 1 < raw.length(); i += 2) {
                    int code = (raw.charAt(i) << 8) | (raw.charAt(i + 1) & 0xFF);
                    String u = font.toUni.get(code);
                    if (u != null) {
                        sb.append(u);
                    }
                }
            } else {
                for (int i = 0; i < raw.length(); i++) {
                    int code = raw.charAt(i) & 0xFF;
                    String u = font.toUni.get(code);
                    if (u != null) {
                        sb.append(u);
                    } else if (code >= 32) {
                        sb.append(winAnsi(code));
                    }
                }
            }
            return sb.toString();
        }
        if (font != null && font.twoByte) {
            return ""; // composite font without a ToUnicode map: unreadable
        }
        for (int i = 0; i < raw.length(); i++) {
            int code = raw.charAt(i) & 0xFF;
            if (code >= 32) {
                sb.append(winAnsi(code));
            }
        }
        return sb.toString();
    }

    private static char winAnsi(int code) {
        if (code >= 0x80 && code <= 0x9F) {
            byte[] b = {(byte) code};
            String s = new String(b, Charset.forName("windows-1252"));
            return s.isEmpty() ? '?' : s.charAt(0);
        }
        return (char) code;
    }

    private static Tok nextTok(String c, int[] pos) {
        int i = pos[0];
        int n = c.length();
        while (i < n) {
            char ch = c.charAt(i);
            if (isWs(ch)) {
                i++;
                continue;
            }
            if (ch == '%') {
                while (i < n && c.charAt(i) != '\n' && c.charAt(i) != '\r') {
                    i++;
                }
                continue;
            }
            break;
        }
        if (i >= n) {
            pos[0] = i;
            return null;
        }
        char ch = c.charAt(i);
        Tok t = new Tok();
        if (ch == '(') {
            StringBuilder sb = new StringBuilder();
            int depth = 0;
            i++;
            depth = 1;
            while (i < n) {
                char d = c.charAt(i);
                if (d == '\\' && i + 1 < n) {
                    char e = c.charAt(i + 1);
                    i += 2;
                    switch (e) {
                        case 'n':
                            sb.append('\n');
                            break;
                        case 'r':
                            sb.append('\r');
                            break;
                        case 't':
                            sb.append('\t');
                            break;
                        case 'b':
                            sb.append('\b');
                            break;
                        case 'f':
                            sb.append('\f');
                            break;
                        case '\r':
                            if (i < n && c.charAt(i) == '\n') {
                                i++;
                            }
                            break;
                        case '\n':
                            break;
                        default:
                            if (e >= '0' && e <= '7') {
                                int v = e - '0';
                                int k = 0;
                                while (k < 2 && i < n && c.charAt(i) >= '0' && c.charAt(i) <= '7') {
                                    v = v * 8 + (c.charAt(i) - '0');
                                    i++;
                                    k++;
                                }
                                sb.append((char) (v & 0xFF));
                            } else {
                                sb.append(e);
                            }
                    }
                    continue;
                }
                if (d == '(') {
                    depth++;
                } else if (d == ')') {
                    depth--;
                    if (depth == 0) {
                        i++;
                        break;
                    }
                }
                sb.append(d);
                i++;
            }
            t.type = Tok.STR;
            t.str = sb.toString();
            pos[0] = i;
            return t;
        }
        if (ch == '<') {
            if (i + 1 < n && c.charAt(i + 1) == '<') {
                // inline dictionary: skip it
                int depth = 0;
                while (i < n - 1) {
                    if (c.charAt(i) == '<' && c.charAt(i + 1) == '<') {
                        depth++;
                        i += 2;
                    } else if (c.charAt(i) == '>' && c.charAt(i + 1) == '>') {
                        depth--;
                        i += 2;
                        if (depth == 0) {
                            break;
                        }
                    } else {
                        i++;
                    }
                }
                pos[0] = i;
                return nextTok(c, pos);
            }
            int end = c.indexOf('>', i);
            if (end < 0) {
                end = n - 1;
            }
            String hex = c.substring(i + 1, end).replaceAll("\\s+", "");
            if (hex.length() % 2 == 1) {
                hex += "0";
            }
            StringBuilder sb = new StringBuilder();
            for (int k = 0; k + 2 <= hex.length(); k += 2) {
                try {
                    sb.append((char) Integer.parseInt(hex.substring(k, k + 2), 16));
                } catch (NumberFormatException ignored) {
                }
            }
            t.type = Tok.STR;
            t.str = sb.toString();
            pos[0] = end + 1;
            return t;
        }
        if (ch == '[') {
            t.type = Tok.ARR;
            t.arr = new ArrayList<>();
            pos[0] = i + 1;
            while (true) {
                int save = pos[0];
                // peek for ']'
                int k = save;
                while (k < n && isWs(c.charAt(k))) {
                    k++;
                }
                if (k >= n) {
                    pos[0] = k;
                    break;
                }
                if (c.charAt(k) == ']') {
                    pos[0] = k + 1;
                    break;
                }
                Tok e = nextTok(c, pos);
                if (e == null) {
                    break;
                }
                if (e.type != Tok.OP) {
                    t.arr.add(e);
                }
            }
            return t;
        }
        if (ch == ']' || ch == '>' || ch == ')' || ch == '{' || ch == '}') {
            pos[0] = i + 1;
            return nextTok(c, pos);
        }
        if (ch == '/') {
            int k = i + 1;
            while (k < n && !isWs(c.charAt(k)) && "/<>[]()%".indexOf(c.charAt(k)) < 0) {
                k++;
            }
            t.type = Tok.NAME;
            t.str = c.substring(i + 1, k);
            pos[0] = k;
            return t;
        }
        int k = i;
        while (k < n && !isWs(c.charAt(k)) && "/<>[]()%".indexOf(c.charAt(k)) < 0) {
            k++;
        }
        String word = c.substring(i, k);
        if (k == i) {
            pos[0] = i + 1;
            return nextTok(c, pos);
        }
        pos[0] = k;
        if (isNumber(word)) {
            t.type = Tok.NUM;
            try {
                t.num = Double.parseDouble(word);
            } catch (NumberFormatException e) {
                t.num = 0;
            }
            return t;
        }
        t.type = Tok.OP;
        t.str = word;
        if (word.equals("BI")) {
            // inline image: skip to EI
            int ei = c.indexOf("EI", k);
            while (ei >= 0 && !(ei > 0 && isWs(c.charAt(ei - 1)) && (ei + 2 >= n || isWs(c.charAt(ei + 2))))) {
                ei = c.indexOf("EI", ei + 2);
            }
            pos[0] = ei < 0 ? n : ei + 2;
            return nextTok(c, pos);
        }
        return t;
    }

    private static boolean isNumber(String w) {
        boolean digit = false;
        for (int i = 0; i < w.length(); i++) {
            char ch = w.charAt(i);
            if (ch >= '0' && ch <= '9') {
                digit = true;
            } else if (ch == '.' || ((ch == '-' || ch == '+') && i == 0)) {
                // ok
            } else {
                return false;
            }
        }
        return digit;
    }


    /* ======================================================================
     *  PDF with pictures: lines of text with positions, and the pictures themselves
     * ====================================================================== */

    public static class RichFrag {
        public double x, w, fs;
        public String text;
        public boolean bold, italic;
        public int family; // 0 sans, 1 serif, 2 monospace
    }

    public static class RichLine {
        public double y, fs;
        public final List<RichFrag> frags = new ArrayList<>();
    }

    public static class RichImage {
        public double x, y, w, h;   // bottom-left corner and size on the page, in points
        public int pxW, pxH;
        public String ext;          // "png" or "jpeg"
        public byte[] data;
    }

    public static class RichPage {
        public double width = 595, height = 842; // points (from the MediaBox)
        public final List<RichLine> lines = new ArrayList<>();
        public final List<RichImage> images = new ArrayList<>();
    }

    public static class RichResult {
        public final List<RichPage> pages = new ArrayList<>();
        public boolean encrypted;
        public int skippedImages;
    }

    private static final int MAX_RICH_IMAGES = 80;
    private static final int MAX_IMAGE_BYTES = 8 * 1024 * 1024;

    public static RichResult extractPdfRich(byte[] pdf) {
        RichResult result = new RichResult();
        if (pdf == null || pdf.length < 20 || pdf.length > MAX_PDF) {
            return result;
        }
        PdfDoc doc = new PdfDoc();
        try {
            String s = new String(pdf, LATIN1);
            loadObjects(s, pdf, doc);
            result.encrypted = doc.encrypted;
            if (doc.encrypted) {
                return result;
            }
            Map<Integer, RichImage> cache = new HashMap<>();
            Set<Integer> failed = new HashSet<>();
            int taken = 0;
            for (int pid : orderedPages(doc)) {
                RichPage rp = new RichPage();
                result.pages.add(rp);
                try {
                    PdfObj page = doc.objs.get(pid);
                    if (page == null) {
                        continue;
                    }
                    try {
                        double[] mb = mediaBoxOf(doc, page);
                        if (mb != null) {
                            rp.width = mb[2] - mb[0];
                            rp.height = mb[3] - mb[1];
                        }
                    } catch (Throwable ignored) {
                    }
                    Map<String, Integer> fontRefs = fontsOfPage(doc, page);
                    Map<String, Integer> xobjs = resourceNames(doc, page, "/XObject");
                    List<double[]> imgs = new ArrayList<>();
                    List<TLine> lines = interpretLines(doc, pageContent(doc, page), fontRefs, xobjs, imgs);
                    for (TLine l : lines) {
                        RichLine rl = new RichLine();
                        rl.y = l.y;
                        rl.fs = l.fs;
                        for (Frag f : l.frags) {
                            RichFrag rf = new RichFrag();
                            rf.x = f.x;
                            rf.w = f.w;
                            rf.fs = f.fs;
                            rf.text = f.text;
                            rf.bold = f.bold;
                            rf.italic = f.italic;
                            rf.family = f.family;
                            rl.frags.add(rf);
                        }
                        rp.lines.add(rl);
                    }
                    for (double[] im : imgs) {
                        int id = (int) im[0];
                        double w = Math.abs(im[3]);
                        double h = Math.abs(im[4]);
                        if (w < 12 || h < 12) {
                            continue;
                        }
                        if (failed.contains(id)) {
                            continue;
                        }
                        RichImage src = cache.get(id);
                        if (src == null) {
                            if (taken >= MAX_RICH_IMAGES) {
                                result.skippedImages++;
                                continue;
                            }
                            src = decodeImage(doc, doc.objs.get(id));
                            if (src == null) {
                                failed.add(id);
                                result.skippedImages++;
                                continue;
                            }
                            cache.put(id, src);
                            taken++;
                        }
                        RichImage placed = new RichImage();
                        placed.pxW = src.pxW;
                        placed.pxH = src.pxH;
                        placed.ext = src.ext;
                        placed.data = src.data;
                        placed.w = w;
                        placed.h = h;
                        placed.x = im[3] < 0 ? im[1] + im[3] : im[1];
                        placed.y = im[4] < 0 ? im[2] + im[4] : im[2];
                        rp.images.add(placed);
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
        return result;
    }

    private static double[] mediaBoxOf(PdfDoc doc, PdfObj page) {
        PdfObj cur = page;
        int guard = 0;
        while (cur != null && guard++ < 20) {
            Matcher m = Pattern.compile("/MediaBox\\s*\\[\\s*(-?[0-9.]+)\\s+(-?[0-9.]+)\\s+(-?[0-9.]+)\\s+(-?[0-9.]+)\\s*\\]").matcher(cur.dict);
            if (m.find()) {
                double[] v = new double[4];
                for (int i = 0; i < 4; i++) {
                    v[i] = Double.parseDouble(m.group(i + 1));
                }
                if (v[2] - v[0] > 50 && v[3] - v[1] > 50) {
                    return v;
                }
                return null;
            }
            Matcher pm = Pattern.compile("/Parent\\s+(\\d+)\\s+\\d+\\s+R").matcher(cur.dict);
            if (!pm.find()) {
                break;
            }
            cur = doc.objs.get(Integer.parseInt(pm.group(1)));
        }
        return null;
    }

    private static Map<String, Integer> resourceNames(PdfDoc doc, PdfObj page, String key) {
        Map<String, Integer> map = new HashMap<>();
        PdfObj cur = page;
        int guard = 0;
        while (cur != null && guard++ < 20) {
            String res = valueOf(doc, cur.dict, "/Resources");
            if (res != null) {
                String part = valueOf(doc, res, key);
                if (part != null) {
                    Matcher m = Pattern.compile("/([^\\s/<>\\[\\]()]+)\\s+(\\d+)\\s+\\d+\\s+R").matcher(part);
                    while (m.find()) {
                        map.put(m.group(1), Integer.parseInt(m.group(2)));
                    }
                    return map;
                }
            }
            Matcher pm = Pattern.compile("/Parent\\s+(\\d+)\\s+\\d+\\s+R").matcher(cur.dict);
            if (!pm.find()) {
                break;
            }
            cur = doc.objs.get(Integer.parseInt(pm.group(1)));
        }
        return map;
    }

    /** Names of the filters of a stream, in order (without the slash). */
    private static List<String> filterList(String d) {
        List<String> out = new ArrayList<>();
        int fi = d.indexOf("/Filter");
        if (fi < 0) {
            return out;
        }
        int i = fi + 7;
        while (i < d.length() && isWs(d.charAt(i))) {
            i++;
        }
        String names;
        if (i < d.length() && d.charAt(i) == '[') {
            int e = d.indexOf(']', i);
            names = d.substring(i + 1, e < 0 ? d.length() : e);
        } else {
            Matcher m = Pattern.compile("^/[A-Za-z0-9]+").matcher(d.substring(Math.min(i, d.length())));
            names = m.find() ? m.group() : "";
        }
        Matcher fm = Pattern.compile("/([A-Za-z0-9]+)").matcher(names);
        while (fm.find()) {
            out.add(fm.group(1));
        }
        return out;
    }

    private static int colorComponents(PdfDoc doc, String d) {
        int ci = d.indexOf("/ColorSpace");
        if (ci < 0) {
            return 0;
        }
        String rest = d.substring(ci + 11, Math.min(d.length(), ci + 160));
        String t = rest.trim();
        if (t.startsWith("/DeviceRGB") || t.startsWith("/CalRGB") || t.startsWith("/RGB")) {
            return 3;
        }
        if (t.startsWith("/DeviceGray") || t.startsWith("/CalGray") || t.startsWith("/G")) {
            return 1;
        }
        if (t.startsWith("[") && t.substring(1).trim().startsWith("/ICCBased")) {
            Matcher m = Pattern.compile("/ICCBased\\s+(\\d+)\\s+\\d+\\s+R").matcher(t);
            if (m.find()) {
                PdfObj icc = doc.objs.get(Integer.parseInt(m.group(1)));
                if (icc != null) {
                    int n = intAfter(icc.dict, "/N", 0);
                    if (n == 1 || n == 3) {
                        return n;
                    }
                }
            }
        }
        if (t.startsWith("[") && (t.substring(1).trim().startsWith("/CalRGB"))) {
            return 3;
        }
        if (t.startsWith("[") && (t.substring(1).trim().startsWith("/CalGray"))) {
            return 1;
        }
        return 0;
    }

    private static RichImage decodeImage(PdfDoc doc, PdfObj o) {
        if (o == null || o.stream == null || !Pattern.compile("/Subtype\\s*/Image").matcher(o.dict).find()) {
            return null;
        }
        String d = o.dict;
        int w = intAfter(d, "/Width", 0);
        int h = intAfter(d, "/Height", 0);
        if (w <= 0 || h <= 0 || (long) w * h > 40000000L) {
            return null;
        }
        List<String> filters = filterList(d);
        RichImage r = new RichImage();
        r.pxW = w;
        r.pxH = h;
        if (!filters.isEmpty() && (filters.get(filters.size() - 1).equals("DCTDecode") || filters.get(filters.size() - 1).equals("DCT"))) {
            byte[] jpg = o.stream;
            for (int fi = 0; fi < filters.size() - 1 && jpg != null; fi++) {
                String f = filters.get(fi);
                if (f.equals("FlateDecode") || f.equals("Fl")) {
                    jpg = inflate(jpg);
                } else if (f.equals("ASCII85Decode") || f.equals("A85")) {
                    jpg = ascii85(jpg);
                } else if (f.equals("ASCIIHexDecode") || f.equals("AHx")) {
                    jpg = asciiHex(jpg);
                } else {
                    jpg = null;
                }
            }
            if (jpg == null) {
                return null;
            }
            if (jpg.length > MAX_IMAGE_BYTES || jpg.length < 4 || (jpg[0] & 0xFF) != 0xFF || (jpg[1] & 0xFF) != 0xD8) {
                return null;
            }
            int comps = jpegComponents(jpg);
            if (comps != 1 && comps != 3) {
                return null; // CMYK and others are not shown by Word
            }
            r.ext = "jpeg";
            r.data = jpg;
            return r;
        }
        for (String f : filters) {
            if (!(f.equals("FlateDecode") || f.equals("Fl") || f.equals("ASCII85Decode") || f.equals("A85")
                    || f.equals("ASCIIHexDecode") || f.equals("AHx"))) {
                return null;
            }
        }
        int bpc = intAfter(d, "/BitsPerComponent", 8);
        int comps = colorComponents(doc, d);
        if (bpc != 8 || comps == 0) {
            return null;
        }
        byte[] raw = decodeStream(o);
        if (raw == null) {
            return null;
        }
        int predictor = intAfter(d, "/Predictor", 1);
        int rowLen = w * comps;
        byte[] png = null;
        Matcher sm = Pattern.compile("/SMask\\s+(\\d+)\\s+\\d+\\s+R").matcher(d);
        if (sm.find() && (predictor == 1 || predictor >= 10)) {
            png = withTransparency(doc, doc.objs.get(Integer.parseInt(sm.group(1))), w, h, comps, raw, predictor);
        }
        if (png != null) {
            r.ext = "png";
            r.data = png;
            return r;
        }
        if (predictor >= 10) {
            if (intAfter(d, "/Columns", w) != w || intAfter(d, "/Colors", comps) != comps) {
                return null;
            }
            long need = (long) h * (rowLen + 1);
            if (raw.length < need) {
                return null;
            }
            png = buildPng(w, h, comps, raw, 0, true);
        } else if (predictor == 1) {
            if ((long) raw.length < (long) h * rowLen) {
                return null;
            }
            png = buildPng(w, h, comps, raw, 0, false);
        } else {
            return null;
        }
        if (png == null || png.length > MAX_IMAGE_BYTES) {
            return null;
        }
        r.ext = "png";
        r.data = png;
        return r;
    }

    /** Pixels without PNG row filters. predictor 1 = already plain. Returns null when it cannot be read. */
    private static byte[] plainPixels(byte[] raw, int w, int h, int comps, int predictor) {
        int rowLen = w * comps;
        if (predictor == 1) {
            return (long) raw.length >= (long) h * rowLen ? raw : null;
        }
        if (raw.length < (long) h * (rowLen + 1)) {
            return null;
        }
        byte[] out = new byte[h * rowLen];
        for (int y = 0; y < h; y++) {
            int ft = raw[y * (rowLen + 1)] & 0xFF;
            int src = y * (rowLen + 1) + 1;
            int dst = y * rowLen;
            for (int x = 0; x < rowLen; x++) {
                int cur = raw[src + x] & 0xFF;
                int left = x >= comps ? out[dst + x - comps] & 0xFF : 0;
                int up = y > 0 ? out[dst - rowLen + x] & 0xFF : 0;
                int ul = (y > 0 && x >= comps) ? out[dst - rowLen + x - comps] & 0xFF : 0;
                int v;
                switch (ft) {
                    case 0: v = cur; break;
                    case 1: v = cur + left; break;
                    case 2: v = cur + up; break;
                    case 3: v = cur + ((left + up) >> 1); break;
                    case 4: {
                        int p = left + up - ul;
                        int pa = Math.abs(p - left);
                        int pb = Math.abs(p - up);
                        int pc = Math.abs(p - ul);
                        v = cur + (pa <= pb && pa <= pc ? left : pb <= pc ? up : ul);
                        break;
                    }
                    default: return null;
                }
                out[dst + x] = (byte) v;
            }
        }
        return out;
    }

    /** Picture + its soft mask (the "transparent" part) as one PNG with an alpha channel. */
    private static byte[] withTransparency(PdfDoc doc, PdfObj mask, int w, int h, int comps, byte[] raw, int predictor) {
        try {
            if (mask == null || mask.stream == null || intAfter(mask.dict, "/Width", 0) != w || intAfter(mask.dict, "/Height", 0) != h
                    || intAfter(mask.dict, "/BitsPerComponent", 8) != 8) {
                return null;
            }
            for (String f : filterList(mask.dict)) {
                if (!(f.equals("FlateDecode") || f.equals("Fl") || f.equals("ASCII85Decode") || f.equals("A85")
                        || f.equals("ASCIIHexDecode") || f.equals("AHx"))) {
                    return null;
                }
            }
            byte[] mraw = decodeStream(mask);
            if (mraw == null) {
                return null;
            }
            int mpred = intAfter(mask.dict, "/Predictor", 1);
            if (mpred != 1 && mpred < 10) {
                return null;
            }
            byte[] pix = plainPixels(raw, w, h, comps, predictor);
            byte[] alpha = plainPixels(mraw, w, h, 1, mpred);
            if (pix == null || alpha == null) {
                return null;
            }
            byte[] rgba = new byte[w * h * (comps + 1)];
            int di = 0;
            for (int i = 0; i < w * h; i++) {
                for (int c = 0; c < comps; c++) {
                    rgba[di++] = pix[i * comps + c];
                }
                rgba[di++] = alpha[i];
            }
            return buildPng(w, h, comps + 1, comps == 3 ? 6 : 4, rgba, 0, false);
        } catch (Throwable e) {
            return null;
        }
    }

    private static int jpegComponents(byte[] j) {
        int i = 2;
        while (i + 9 < j.length) {
            if ((j[i] & 0xFF) != 0xFF) {
                i++;
                continue;
            }
            int m = j[i + 1] & 0xFF;
            if (m == 0xFF) {
                i++;
                continue;
            }
            if (m >= 0xC0 && m <= 0xCF && m != 0xC4 && m != 0xC8 && m != 0xCC) {
                return j[i + 9] & 0xFF;
            }
            if (m == 0xD8 || (m >= 0xD0 && m <= 0xD7) || m == 0x01) {
                i += 2;
                continue;
            }
            int len = ((j[i + 2] & 0xFF) << 8) | (j[i + 3] & 0xFF);
            i += 2 + Math.max(2, len);
        }
        return 0;
    }

    /** Wraps raw pixels in a PNG file. filtered = rows already start with their PNG filter byte. */
    private static byte[] buildPng(int w, int h, int comps, byte[] raw, int offset, boolean filtered) {
        return buildPng(w, h, comps, comps == 3 ? 2 : 0, raw, offset, filtered);
    }

    private static byte[] buildPng(int w, int h, int comps, int colorType, byte[] raw, int offset, boolean filtered) {
        try {
            int rowLen = w * comps;
            java.util.zip.Deflater def = new java.util.zip.Deflater(6);
            ByteArrayOutputStream idat = new ByteArrayOutputStream();
            java.util.zip.DeflaterOutputStream dos = new java.util.zip.DeflaterOutputStream(idat, def);
            if (filtered) {
                dos.write(raw, offset, h * (rowLen + 1));
            } else {
                byte[] zero = {0};
                for (int y = 0; y < h; y++) {
                    dos.write(zero);
                    dos.write(raw, offset + y * rowLen, rowLen);
                }
            }
            dos.close();
            def.end();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            out.write(new byte[]{(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A});
            byte[] ihdr = new byte[13];
            putInt(ihdr, 0, w);
            putInt(ihdr, 4, h);
            ihdr[8] = 8;
            ihdr[9] = (byte) colorType;
            pngChunk(out, "IHDR", ihdr);
            pngChunk(out, "IDAT", idat.toByteArray());
            pngChunk(out, "IEND", new byte[0]);
            return out.toByteArray();
        } catch (IOException e) {
            return null;
        }
    }

    private static void putInt(byte[] b, int at, int v) {
        b[at] = (byte) (v >>> 24);
        b[at + 1] = (byte) (v >>> 16);
        b[at + 2] = (byte) (v >>> 8);
        b[at + 3] = (byte) v;
    }

    private static void pngChunk(ByteArrayOutputStream out, String type, byte[] data) throws IOException {
        byte[] len = new byte[4];
        putInt(len, 0, data.length);
        out.write(len);
        byte[] t = type.getBytes(StandardCharsets.ISO_8859_1);
        out.write(t);
        out.write(data);
        java.util.zip.CRC32 crc = new java.util.zip.CRC32();
        crc.update(t);
        crc.update(data);
        byte[] c = new byte[4];
        putInt(c, 0, (int) crc.getValue());
        out.write(c);
    }

    /** Joins extracted PDF lines into paragraphs for a Word file. A page break is "\f". */
    public static List<String> pagesToParagraphs(List<String> pages) {
        List<String> out = new ArrayList<>();
        boolean firstPage = true;
        for (String page : pages) {
            if (!firstPage) {
                out.add("\f");
            }
            firstPage = false;
            StringBuilder cur = new StringBuilder();
            String prev = null;
            for (String line : page.split("\n")) {
                String l = line.trim();
                if (l.isEmpty()) {
                    continue;
                }
                if (prev != null) {
                    boolean endsSentence = prev.matches(".*[.!?:;»”\"]$");
                    boolean shortPrev = prev.length() < 45;
                    if (endsSentence || shortPrev) {
                        out.add(cur.toString());
                        cur.setLength(0);
                    } else {
                        cur.append(' ');
                    }
                }
                cur.append(l);
                prev = l;
            }
            if (cur.length() > 0) {
                out.add(cur.toString());
            }
        }
        return out;
    }

    /* ======================================================================
     *  Word <-> Excel (plain content only: text, numbers, tables; no styles)
     * ====================================================================== */

    /** Walks the tags of a small XML text. text = what stands between the previous tag and this one. */
    private static final class Scan {
        final String x;
        int i;
        String name = "";
        String attrs = "";
        boolean closing;
        boolean selfClose;
        String text = "";

        Scan(String x) {
            this.x = x;
        }

        boolean next() {
            final int n = x.length();
            while (i < n) {
                int lt = x.indexOf('<', i);
                if (lt < 0) {
                    i = n;
                    return false;
                }
                text = lt > i ? x.substring(i, lt) : "";
                int gt = lt + 1;
                char quote = 0;
                while (gt < n) {
                    char c = x.charAt(gt);
                    if (quote != 0) {
                        if (c == quote) {
                            quote = 0;
                        }
                    } else if (c == '"' || c == '\'') {
                        quote = c;
                    } else if (c == '>') {
                        break;
                    }
                    gt++;
                }
                if (gt >= n) {
                    i = n;
                    return false;
                }
                String tag = x.substring(lt + 1, gt);
                i = gt + 1;
                if (tag.startsWith("?") || tag.startsWith("!")) {
                    continue;
                }
                selfClose = tag.endsWith("/");
                if (selfClose) {
                    tag = tag.substring(0, tag.length() - 1);
                }
                closing = tag.startsWith("/");
                if (closing) {
                    tag = tag.substring(1);
                }
                int sp = indexOfSpace(tag);
                if (sp >= 0) {
                    name = tag.substring(0, sp);
                    attrs = tag.substring(sp);
                } else {
                    name = tag;
                    attrs = "";
                }
                return true;
            }
            return false;
        }
    }

    /** Attribute value; the key must be a whole attribute name (so "t" never matches inside "st"). */
    private static String xattr(String attrs, String key) {
        String k = " " + key + "=";
        int at = attrs.indexOf(k);
        if (at < 0) {
            return null;
        }
        int q = at + k.length();
        if (q >= attrs.length()) {
            return null;
        }
        char quote = attrs.charAt(q);
        if (quote != '"' && quote != '\'') {
            return null;
        }
        int end = attrs.indexOf(quote, q + 1);
        return end < 0 ? null : attrs.substring(q + 1, end);
    }

    private static final int CELL_MAX_CHARS = 32000;

    private static String cleanCell(CharSequence s) {
        String t = s.toString().replace("\r", "").trim();
        if (t.length() > CELL_MAX_CHARS) {
            t = t.substring(0, CELL_MAX_CHARS);
        }
        return t;
    }

    /**
     * Reads a .docx as rows: a table row gives one list of cells, a normal paragraph gives a row with one cell.
     * A blank row separates a table from the text after it.
     */
    public static List<List<String>> docxToRows(InputStream in) throws IOException {
        byte[] xml = null;
        ZipInputStream zin = new ZipInputStream(in);
        try {
            ZipEntry e;
            while ((e = zin.getNextEntry()) != null) {
                if ("word/document.xml".equals(e.getName())) {
                    xml = readAll(zin, MAX_ENTRY);
                    break;
                }
            }
        } finally {
            try {
                zin.close();
            } catch (IOException ignored) {
            }
        }
        List<List<String>> rows = new ArrayList<>();
        if (xml == null) {
            return rows;
        }
        Scan sc = new Scan(new String(xml, StandardCharsets.UTF_8));
        int depth = 0;
        List<String> row = null;
        StringBuilder cell = null;
        StringBuilder para = new StringBuilder();
        boolean inText = false;
        boolean inTabs = false;
        while (sc.next()) {
            if (inText && !sc.text.isEmpty()) {
                String t = decode(sc.text);
                if (depth > 0) {
                    if (cell != null) {
                        cell.append(t);
                    }
                } else {
                    para.append(t);
                }
            }
            String nm = sc.name;
            if (!sc.closing) {
                switch (nm) {
                    case "w:tbl":
                        depth++;
                        break;
                    case "w:tr":
                        if (depth == 1) {
                            row = new ArrayList<>();
                        }
                        break;
                    case "w:tc":
                        if (depth == 1) {
                            cell = new StringBuilder();
                        }
                        break;
                    case "w:t":
                        inText = !sc.selfClose;
                        break;
                    case "w:tabs":
                        inTabs = !sc.selfClose;
                        break;
                    case "w:tab":
                        if (!inTabs) {
                            if (depth > 0) {
                                if (cell != null) {
                                    cell.append(' ');
                                }
                            } else {
                                para.append(' ');
                            }
                        }
                        break;
                    case "w:br":
                    case "w:cr":
                        if (depth > 0) {
                            if (cell != null) {
                                cell.append('\n');
                            }
                        } else {
                            para.append('\n');
                        }
                        break;
                    default:
                        break;
                }
            } else {
                switch (nm) {
                    case "w:t":
                        inText = false;
                        break;
                    case "w:tabs":
                        inTabs = false;
                        break;
                    case "w:tc":
                        if (depth == 1 && row != null && cell != null) {
                            row.add(cleanCell(cell));
                            cell = null;
                        }
                        break;
                    case "w:tr":
                        if (depth == 1 && row != null) {
                            boolean any = false;
                            for (String c : row) {
                                if (!c.isEmpty()) {
                                    any = true;
                                    break;
                                }
                            }
                            if (any) {
                                rows.add(row);
                            }
                            row = null;
                        }
                        break;
                    case "w:tbl":
                        depth--;
                        if (depth <= 0) {
                            depth = 0;
                            rows.add(new ArrayList<String>());
                        }
                        break;
                    case "w:p":
                        if (depth == 0) {
                            String s = cleanCell(para);
                            para.setLength(0);
                            if (!s.isEmpty()) {
                                List<String> one = new ArrayList<>();
                                one.add(s);
                                rows.add(one);
                            }
                        } else if (cell != null) {
                            cell.append('\n');
                        }
                        break;
                    default:
                        break;
                }
            }
            if (rows.size() > 50000) {
                break;
            }
        }
        // tidy: no blank rows at the start or the end, and never two blank rows in a row
        List<List<String>> tidy = new ArrayList<>();
        for (List<String> r : rows) {
            boolean blank = r.isEmpty();
            if (blank && (tidy.isEmpty() || tidy.get(tidy.size() - 1).isEmpty())) {
                continue;
            }
            tidy.add(r);
        }
        while (!tidy.isEmpty() && tidy.get(tidy.size() - 1).isEmpty()) {
            tidy.remove(tidy.size() - 1);
        }
        return tidy;
    }

    private static String columnName(int index) {
        StringBuilder sb = new StringBuilder();
        int n = index + 1;
        while (n > 0) {
            int r = (n - 1) % 26;
            sb.insert(0, (char) ('A' + r));
            n = (n - 1) / 26;
        }
        return sb.toString();
    }

    private static int columnIndex(String ref) {
        int v = 0;
        int count = 0;
        for (int i = 0; i < ref.length(); i++) {
            char c = ref.charAt(i);
            if (c >= 'A' && c <= 'Z') {
                v = v * 26 + (c - 'A' + 1);
                count++;
            } else if (c >= 'a' && c <= 'z') {
                v = v * 26 + (c - 'a' + 1);
                count++;
            } else {
                break;
            }
        }
        return count == 0 ? -1 : v - 1;
    }

    private static final Pattern PLAIN_NUMBER = Pattern.compile("-?(0|[1-9][0-9]{0,9})(\\.[0-9]{1,9})?");

    /** Builds a simple .xlsx with one sheet. Plain numbers become numbers, everything else is text. */
    public static byte[] writeXlsx(List<List<String>> rows) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        ZipOutputStream z = new ZipOutputStream(bos);
        putEntry(z, "[Content_Types].xml",
                "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
                        + "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">"
                        + "<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>"
                        + "<Default Extension=\"xml\" ContentType=\"application/xml\"/>"
                        + "<Override PartName=\"/xl/workbook.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml\"/>"
                        + "<Override PartName=\"/xl/worksheets/sheet1.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml\"/>"
                        + "<Override PartName=\"/xl/styles.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml\"/>"
                        + "</Types>");
        putEntry(z, "_rels/.rels",
                "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
                        + "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">"
                        + "<Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument\" Target=\"xl/workbook.xml\"/>"
                        + "</Relationships>");
        putEntry(z, "xl/workbook.xml",
                "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
                        + "<workbook xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\" xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\">"
                        + "<sheets><sheet name=\"Sheet1\" sheetId=\"1\" r:id=\"rId1\"/></sheets></workbook>");
        putEntry(z, "xl/_rels/workbook.xml.rels",
                "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
                        + "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">"
                        + "<Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet\" Target=\"worksheets/sheet1.xml\"/>"
                        + "<Relationship Id=\"rId2\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles\" Target=\"styles.xml\"/>"
                        + "</Relationships>");
        putEntry(z, "xl/styles.xml",
                "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
                        + "<styleSheet xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\">"
                        + "<fonts count=\"1\"><font><sz val=\"11\"/><name val=\"Calibri\"/></font></fonts>"
                        + "<fills count=\"2\"><fill><patternFill patternType=\"none\"/></fill><fill><patternFill patternType=\"gray125\"/></fill></fills>"
                        + "<borders count=\"1\"><border><left/><right/><top/><bottom/><diagonal/></border></borders>"
                        + "<cellStyleXfs count=\"1\"><xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" borderId=\"0\"/></cellStyleXfs>"
                        + "<cellXfs count=\"2\"><xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" borderId=\"0\" xfId=\"0\"/>"
                        + "<xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" borderId=\"0\" xfId=\"0\" applyAlignment=\"1\"><alignment vertical=\"top\" wrapText=\"1\"/></xf></cellXfs>"
                        + "<cellStyles count=\"1\"><cellStyle name=\"Normal\" xfId=\"0\" builtinId=\"0\"/></cellStyles>"
                        + "</styleSheet>");

        int maxCols = 1;
        for (List<String> r : rows) {
            maxCols = Math.max(maxCols, r.size());
        }
        int[] width = new int[maxCols];
        for (int ri = 0; ri < rows.size() && ri < 300; ri++) {
            List<String> r = rows.get(ri);
            for (int c = 0; c < r.size(); c++) {
                int longest = 0;
                for (String line : r.get(c).split("\n")) {
                    longest = Math.max(longest, line.length());
                }
                width[c] = Math.max(width[c], longest);
            }
        }
        StringBuilder sh = new StringBuilder();
        sh.append("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>");
        sh.append("<worksheet xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\"><cols>");
        for (int c = 0; c < maxCols; c++) {
            int w = Math.min(60, Math.max(8, width[c] + 2));
            sh.append("<col min=\"").append(c + 1).append("\" max=\"").append(c + 1).append("\" width=\"").append(w).append("\" customWidth=\"1\"/>");
        }
        sh.append("</cols><sheetData>");
        for (int ri = 0; ri < rows.size(); ri++) {
            List<String> r = rows.get(ri);
            sh.append("<row r=\"").append(ri + 1).append("\">");
            for (int c = 0; c < r.size(); c++) {
                String v = r.get(c);
                if (v.isEmpty()) {
                    continue;
                }
                String ref = columnName(c) + (ri + 1);
                if (PLAIN_NUMBER.matcher(v).matches()) {
                    sh.append("<c r=\"").append(ref).append("\"><v>").append(v).append("</v></c>");
                } else {
                    sh.append("<c r=\"").append(ref).append("\" t=\"inlineStr\"").append(v.indexOf('\n') >= 0 ? " s=\"1\"" : "")
                            .append("><is><t xml:space=\"preserve\">").append(escape(v)).append("</t></is></c>");
                }
            }
            sh.append("</row>");
        }
        sh.append("</sheetData></worksheet>");
        putEntry(z, "xl/worksheets/sheet1.xml", sh.toString());
        z.close();
        return bos.toByteArray();
    }

    public static class Sheet {
        public String name = "";
        public final List<List<String>> rows = new ArrayList<>();
        public boolean truncated;
    }

    public static final int XLSX_MAX_ROWS = 3000;
    public static final int XLSX_MAX_COLS = 40;

    /** Reads the sheets of an .xlsx (values only: no formulas, colors or charts). Dates are shown as dd.MM.yyyy. */
    public static List<Sheet> readXlsx(InputStream in) throws IOException {
        Map<String, byte[]> parts = new HashMap<>();
        ZipInputStream zin = new ZipInputStream(in);
        try {
            ZipEntry e;
            long total = 0;
            while ((e = zin.getNextEntry()) != null) {
                String nm = e.getName();
                boolean want = nm.equals("xl/workbook.xml") || nm.equals("xl/_rels/workbook.xml.rels")
                        || nm.equals("xl/sharedStrings.xml") || nm.equals("xl/styles.xml")
                        || (nm.startsWith("xl/worksheets/") && nm.endsWith(".xml"));
                if (!want) {
                    continue;
                }
                byte[] b = readAll(zin, MAX_ENTRY);
                total += b.length;
                if (total > 120L * 1024 * 1024) {
                    throw new IOException("too large");
                }
                parts.put(nm, b);
            }
        } finally {
            try {
                zin.close();
            } catch (IOException ignored) {
            }
        }
        List<Sheet> result = new ArrayList<>();
        if (parts.isEmpty()) {
            return result;
        }

        // shared strings
        List<String> shared = new ArrayList<>();
        byte[] ss = parts.get("xl/sharedStrings.xml");
        if (ss != null) {
            Scan sc = new Scan(new String(ss, StandardCharsets.UTF_8));
            StringBuilder cur = null;
            boolean inT = false;
            int rph = 0;
            while (sc.next()) {
                if (inT && cur != null && rph == 0 && !sc.text.isEmpty()) {
                    cur.append(decode(sc.text));
                }
                if (!sc.closing) {
                    if (sc.name.equals("si")) {
                        cur = new StringBuilder();
                        if (sc.selfClose) {
                            shared.add("");
                            cur = null;
                        }
                    } else if (sc.name.equals("rPh")) {
                        rph++;
                    } else if (sc.name.equals("t")) {
                        inT = !sc.selfClose;
                    }
                } else {
                    if (sc.name.equals("si") && cur != null) {
                        shared.add(cur.toString());
                        cur = null;
                    } else if (sc.name.equals("rPh")) {
                        rph = Math.max(0, rph - 1);
                    } else if (sc.name.equals("t")) {
                        inT = false;
                    }
                }
            }
        }

        // which cell formats are dates
        List<Boolean> dateXf = new ArrayList<>();
        byte[] st = parts.get("xl/styles.xml");
        if (st != null) {
            Scan sc = new Scan(new String(st, StandardCharsets.UTF_8));
            Map<Integer, String> custom = new HashMap<>();
            boolean inXfs = false;
            while (sc.next()) {
                if (!sc.closing) {
                    if (sc.name.equals("numFmt")) {
                        String id = xattr(sc.attrs, "numFmtId");
                        String code = xattr(sc.attrs, "formatCode");
                        if (id != null && code != null) {
                            try {
                                custom.put(Integer.parseInt(id.trim()), decode(code));
                            } catch (NumberFormatException ignored) {
                            }
                        }
                    } else if (sc.name.equals("cellXfs")) {
                        inXfs = true;
                    } else if (inXfs && sc.name.equals("xf")) {
                        int id = 0;
                        String v = xattr(sc.attrs, "numFmtId");
                        if (v != null) {
                            try {
                                id = Integer.parseInt(v.trim());
                            } catch (NumberFormatException ignored) {
                            }
                        }
                        dateXf.add(isDateFormat(id, custom.get(id)));
                    }
                } else if (sc.name.equals("cellXfs")) {
                    inXfs = false;
                }
            }
        }

        // sheet names and files
        List<String> names = new ArrayList<>();
        List<String> files = new ArrayList<>();
        byte[] wb = parts.get("xl/workbook.xml");
        byte[] rels = parts.get("xl/_rels/workbook.xml.rels");
        if (wb != null && rels != null) {
            Map<String, String> target = new HashMap<>();
            Scan rs = new Scan(new String(rels, StandardCharsets.UTF_8));
            while (rs.next()) {
                if (!rs.closing && rs.name.equals("Relationship")) {
                    String id = xattr(rs.attrs, "Id");
                    String tg = xattr(rs.attrs, "Target");
                    if (id != null && tg != null) {
                        target.put(id, tg.startsWith("/") ? tg.substring(1) : "xl/" + tg);
                    }
                }
            }
            Scan ws = new Scan(new String(wb, StandardCharsets.UTF_8));
            while (ws.next()) {
                if (!ws.closing && ws.name.equals("sheet")) {
                    String nm = xattr(ws.attrs, "name");
                    String rid = xattr(ws.attrs, "r:id");
                    String f = rid == null ? null : target.get(rid);
                    if (f != null && parts.containsKey(f)) {
                        names.add(nm == null ? "" : decode(nm));
                        files.add(f);
                    }
                }
            }
        }
        if (files.isEmpty()) {
            List<String> all = new ArrayList<>();
            for (String k : parts.keySet()) {
                if (k.startsWith("xl/worksheets/")) {
                    all.add(k);
                }
            }
            java.util.Collections.sort(all);
            for (String k : all) {
                files.add(k);
                names.add("Sheet" + files.size());
            }
        }

        for (int si = 0; si < files.size(); si++) {
            Sheet sheet = new Sheet();
            sheet.name = names.get(si);
            parseSheet(new String(parts.get(files.get(si)), StandardCharsets.UTF_8), shared, dateXf, sheet);
            // drop empty rows at the end
            while (!sheet.rows.isEmpty() && isBlankRow(sheet.rows.get(sheet.rows.size() - 1))) {
                sheet.rows.remove(sheet.rows.size() - 1);
            }
            result.add(sheet);
        }
        return result;
    }

    private static boolean isBlankRow(List<String> r) {
        for (String c : r) {
            if (!c.isEmpty()) {
                return false;
            }
        }
        return true;
    }

    private static boolean isDateFormat(int id, String code) {
        if ((id >= 14 && id <= 22) || (id >= 27 && id <= 36) || (id >= 45 && id <= 47) || (id >= 50 && id <= 58)) {
            return true;
        }
        if (code == null) {
            return false;
        }
        String s = code.replaceAll("\"[^\"]*\"", "").replaceAll("\\[[^\\]]*\\]", "").replaceAll("\\\\.", "").toLowerCase();
        return s.matches(".*[ymdhs].*") && !s.contains("general");
    }

    private static void parseSheet(String xml, List<String> shared, List<Boolean> dateXf, Sheet sheet) {
        Scan sc = new Scan(xml);
        List<String> row = null;
        StringBuilder v = new StringBuilder();
        StringBuilder is = new StringBuilder();
        boolean inV = false;
        boolean inIs = false;
        boolean inT = false;
        boolean inCell = false;
        String type = "";
        int style = 0;
        int col = 0;
        int nextCol = 0;
        int rowNo = 0;
        while (sc.next()) {
            if (!sc.text.isEmpty()) {
                if (inV) {
                    v.append(decode(sc.text));
                } else if (inIs && inT) {
                    is.append(decode(sc.text));
                }
            }
            if (!sc.closing) {
                switch (sc.name) {
                    case "row": {
                        row = new ArrayList<>();
                        nextCol = 0;
                        String r = xattr(sc.attrs, "r");
                        int target = rowNo + 1;
                        if (r != null) {
                            try {
                                target = Integer.parseInt(r.trim());
                            } catch (NumberFormatException ignored) {
                            }
                        }
                        // keep empty rows between filled ones (a small gap only)
                        int gap = 0;
                        while (rowNo + 1 < target && gap < 5) {
                            sheet.rows.add(new ArrayList<String>());
                            rowNo++;
                            gap++;
                        }
                        rowNo = Math.max(rowNo, target - 1);
                        if (sc.selfClose) {
                            sheet.rows.add(row);
                            rowNo++;
                            row = null;
                        }
                        break;
                    }
                    case "c": {
                        String ref = xattr(sc.attrs, "r");
                        int ci = ref == null ? -1 : columnIndex(ref);
                        col = ci >= 0 ? ci : nextCol;
                        nextCol = col + 1;
                        String t = xattr(sc.attrs, "t");
                        type = t == null ? "" : t;
                        String s = xattr(sc.attrs, "s");
                        style = 0;
                        if (s != null) {
                            try {
                                style = Integer.parseInt(s.trim());
                            } catch (NumberFormatException ignored) {
                            }
                        }
                        v.setLength(0);
                        is.setLength(0);
                        inCell = !sc.selfClose;
                        break;
                    }
                    case "v":
                        inV = !sc.selfClose;
                        break;
                    case "is":
                        inIs = !sc.selfClose;
                        break;
                    case "t":
                        inT = !sc.selfClose;
                        break;
                    default:
                        break;
                }
            } else {
                switch (sc.name) {
                    case "v":
                        inV = false;
                        break;
                    case "t":
                        inT = false;
                        break;
                    case "is":
                        inIs = false;
                        break;
                    case "c":
                        if (inCell && row != null && col < XLSX_MAX_COLS) {
                            String value = cellValue(type, v.toString(), is.toString(), style, shared, dateXf);
                            while (row.size() < col) {
                                row.add("");
                            }
                            if (row.size() == col) {
                                row.add(value);
                            } else {
                                row.set(col, value);
                            }
                        }
                        inCell = false;
                        break;
                    case "row":
                        if (row != null) {
                            sheet.rows.add(row);
                            rowNo++;
                            row = null;
                            if (sheet.rows.size() >= XLSX_MAX_ROWS) {
                                sheet.truncated = true;
                                return;
                            }
                        }
                        break;
                    default:
                        break;
                }
            }
        }
    }

    private static String cellValue(String type, String v, String inline, int style, List<String> shared, List<Boolean> dateXf) {
        String raw = v.trim();
        switch (type) {
            case "s": {
                try {
                    int idx = Integer.parseInt(raw);
                    return idx >= 0 && idx < shared.size() ? shared.get(idx) : "";
                } catch (NumberFormatException e) {
                    return "";
                }
            }
            case "inlineStr":
                return inline;
            case "str":
                return v;
            case "b":
                return raw.equals("1") ? "TRUE" : "FALSE";
            case "e":
                return raw;
            case "d":
                return raw;
            default:
                break;
        }
        if (raw.isEmpty()) {
            return "";
        }
        try {
            if (style >= 0 && style < dateXf.size() && dateXf.get(style)) {
                return serialToDate(Double.parseDouble(raw));
            }
            java.math.BigDecimal bd = new java.math.BigDecimal(raw).round(new java.math.MathContext(12));
            return bd.signum() == 0 ? "0" : bd.stripTrailingZeros().toPlainString();
        } catch (NumberFormatException e) {
            return raw;
        }
    }

    private static String serialToDate(double serial) {
        long days = (long) Math.floor(serial);
        double frac = serial - days;
        int secs = (int) Math.round(frac * 86400);
        if (secs >= 86400) {
            secs = 0;
            days++;
        }
        String time = String.format(java.util.Locale.US, "%02d:%02d", secs / 3600, (secs % 3600) / 60);
        if (days <= 0) {
            return time;
        }
        java.util.GregorianCalendar cal = new java.util.GregorianCalendar(java.util.TimeZone.getTimeZone("UTC"));
        cal.clear();
        cal.set(1899, java.util.Calendar.DECEMBER, 30);
        cal.add(java.util.Calendar.DAY_OF_YEAR, (int) days);
        String date = String.format(java.util.Locale.US, "%02d.%02d.%04d", cal.get(java.util.Calendar.DAY_OF_MONTH),
                cal.get(java.util.Calendar.MONTH) + 1, cal.get(java.util.Calendar.YEAR));
        return secs == 0 ? date : date + " " + time;
    }

    /** Builds a .docx with one table per sheet. A sheet name is written above its table when there are several sheets. */
    public static byte[] writeDocxSheets(List<Sheet> sheets) throws IOException {
        int maxCols = 1;
        for (Sheet s : sheets) {
            for (List<String> r : s.rows) {
                maxCols = Math.max(maxCols, r.size());
            }
        }
        boolean landscape = maxCols > 6;
        int pageW = landscape ? 16838 : 11906;
        int pageH = landscape ? 11906 : 16838;
        int usable = pageW - 2 * 1134;
        int fontHalfPt = maxCols <= 4 ? 22 : maxCols <= 8 ? 18 : 14;

        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        ZipOutputStream z = new ZipOutputStream(bos);
        putEntry(z, "[Content_Types].xml",
                "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
                        + "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">"
                        + "<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>"
                        + "<Default Extension=\"xml\" ContentType=\"application/xml\"/>"
                        + "<Override PartName=\"/word/document.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml\"/>"
                        + "</Types>");
        putEntry(z, "_rels/.rels",
                "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
                        + "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">"
                        + "<Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument\" Target=\"word/document.xml\"/>"
                        + "</Relationships>");

        StringBuilder body = new StringBuilder();
        body.append("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>");
        body.append("<w:document xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\"><w:body>");
        boolean first = true;
        for (Sheet s : sheets) {
            if (s.rows.isEmpty()) {
                continue;
            }
            if (!first) {
                body.append("<w:p><w:r><w:br w:type=\"page\"/></w:r></w:p>");
            }
            first = false;
            if (sheets.size() > 1) {
                body.append("<w:p><w:pPr><w:keepNext/></w:pPr><w:r><w:rPr><w:b/><w:sz w:val=\"28\"/></w:rPr><w:t xml:space=\"preserve\">")
                        .append(escape(s.name)).append("</w:t></w:r></w:p>");
            }
            int cols = 1;
            for (List<String> r : s.rows) {
                cols = Math.max(cols, r.size());
            }
            int gridW = usable / cols;
            body.append("<w:tbl><w:tblPr><w:tblW w:w=\"").append(usable).append("\" w:type=\"dxa\"/><w:tblBorders>");
            String[] sides = {"top", "left", "bottom", "right", "insideH", "insideV"};
            for (String side : sides) {
                body.append("<w:").append(side).append(" w:val=\"single\" w:sz=\"4\" w:space=\"0\" w:color=\"808080\"/>");
            }
            body.append("</w:tblBorders><w:tblLayout w:type=\"fixed\"/><w:tblCellMar><w:left w:w=\"70\" w:type=\"dxa\"/><w:right w:w=\"70\" w:type=\"dxa\"/></w:tblCellMar></w:tblPr><w:tblGrid>");
            for (int c = 0; c < cols; c++) {
                body.append("<w:gridCol w:w=\"").append(gridW).append("\"/>");
            }
            body.append("</w:tblGrid>");
            for (List<String> r : s.rows) {
                body.append("<w:tr>");
                for (int c = 0; c < cols; c++) {
                    String text = c < r.size() ? r.get(c) : "";
                    body.append("<w:tc><w:tcPr><w:tcW w:w=\"").append(gridW).append("\" w:type=\"dxa\"/></w:tcPr>");
                    body.append("<w:p><w:pPr><w:spacing w:after=\"0\"/></w:pPr>");
                    String[] lines = text.split("\n", -1);
                    body.append("<w:r><w:rPr><w:sz w:val=\"").append(fontHalfPt).append("\"/></w:rPr>");
                    for (int li = 0; li < lines.length; li++) {
                        if (li > 0) {
                            body.append("<w:br/>");
                        }
                        body.append("<w:t xml:space=\"preserve\">").append(escape(lines[li])).append("</w:t>");
                    }
                    body.append("</w:r></w:p></w:tc>");
                }
                body.append("</w:tr>");
            }
            body.append("</w:tbl>");
        }
        body.append("<w:p/>");
        body.append("<w:sectPr><w:pgSz w:w=\"").append(pageW).append("\" w:h=\"").append(pageH).append("\"")
                .append(landscape ? " w:orient=\"landscape\"" : "").append("/>"
                + "<w:pgMar w:top=\"1134\" w:right=\"1134\" w:bottom=\"1134\" w:left=\"1134\" w:header=\"708\" w:footer=\"708\" w:gutter=\"0\"/>"
                + "</w:sectPr></w:body></w:document>");
        putEntry(z, "word/document.xml", body.toString());
        z.close();
        return bos.toByteArray();
    }

    /* ----- util ----- */

    private static byte[] readAll(InputStream in, int max) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int r;
        while ((r = in.read(buf)) > 0) {
            out.write(buf, 0, r);
            if (out.size() > max) {
                throw new IOException("too large");
            }
        }
        return out.toByteArray();
    }

    /** Plain text of a docx, one paragraph per line (used for "Matnni ko'rish"). */
    public static String docxToText(InputStream in) throws IOException {
        List<Para> paras = readDocx(in);
        StringBuilder sb = new StringBuilder();
        for (Para p : paras) {
            if (p.bullet) {
                sb.append("• ");
            }
            sb.append(p.plainText()).append('\n');
        }
        return sb.toString().trim();
    }

    // referenced to keep ByteArrayInputStream import useful for callers that wrap byte arrays
    static InputStream wrap(byte[] b) {
        return new ByteArrayInputStream(b);
    }
}

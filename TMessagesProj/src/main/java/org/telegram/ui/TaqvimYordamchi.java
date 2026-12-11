package org.telegram.ui;

import static org.telegram.messenger.AndroidUtilities.dp;

import android.app.Activity;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.drawable.GradientDrawable;
import android.graphics.pdf.PdfDocument;
import android.graphics.pdf.PdfRenderer;
import android.media.ExifInterface;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.util.Xml;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import androidx.annotation.RequiresApi;
import androidx.core.content.FileProvider;
import org.json.JSONArray;
import org.json.JSONObject;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.NotificationCenter;
import org.telegram.ui.ActionBar.BaseFragment;
import org.xmlpull.v1.XmlPullParser;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * "FastMessenger Helper": a chat-like page that converts files on the phone, without internet.
 * Rasm -> PDF, PDF -> Rasm, PDF -> Word, Word -> PDF, Word -> Excel, Excel -> Word, PDF birlashtirish.
 * Every result is kept in this chat (with "Download" and "Share" buttons) until the person clears it.
 * Text of the page: Uzbek, Russian or English, by the app language.
 * Reading and writing Word, Excel and PDF text lives in AssistantDocs.java.
 */
public class TaqvimYordamchi extends FrameLayout implements NotificationCenter.NotificationCenterDelegate {

    private static final int REQ_IMAGES = 7731;
    private static final int REQ_PDF_TO_IMAGES = 7732;
    private static final int REQ_MERGE = 7733;
    private static final int REQ_DOCX = 7734;
    private static final int REQ_PDF_TO_WORD = 7735;
    private static final int REQ_WORD_TO_EXCEL = 7736;
    private static final int REQ_EXCEL_TO_WORD = 7737;
    private static final int REQ_CAMERA = 7740;
    private static final int REQ_CAMERA_PERMISSION = 7741;

    private static final int MAX_IMAGES = 60;
    private static final int MAX_PDF_PAGES = 40;
    private static final int MAX_MERGE_PAGES = 200;
    private static final long MAX_INPUT_BYTES = 150L * 1024 * 1024;
    private static final long MAX_PDF_TEXT_BYTES = 30L * 1024 * 1024;

    private static final int MAX_HISTORY = 30;
    private static final long KEEP_MS = 30L * 24 * 60 * 60 * 1000;
    private static final long MAX_HISTORY_BYTES = 400L * 1024 * 1024;
    private static final String PREFS = "taqvim_yordamchi";
    private static final String KEY_HIST = "hist";

    private static final String MIME_PDF = "application/pdf";
    private static final String MIME_PNG = "image/png";
    private static final String MIME_DOCX = "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
    private static final String MIME_XLSX = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";

    private final BaseFragment fragment;
    private final int textColor;
    private final int accent;
    private final int cardColor;

    private final LinearLayout chat;
    private final ScrollView scroll;

    private LinearLayout panelView;

    private int pendingRequest = 0;
    private File cameraFile;
    private final ArrayList<Uri> cameraShots = new ArrayList<>();
    private volatile boolean busy = false;
    private View statusRow;

    public TaqvimYordamchi(BaseFragment fragment, Context context, int textColor, int accent, int cardColor) {
        super(context);
        this.fragment = fragment;
        this.textColor = textColor;
        this.accent = accent;
        this.cardColor = cardColor;

        scroll = new ScrollView(context);
        scroll.setVerticalScrollBarEnabled(false);
        chat = new LinearLayout(context);
        chat.setOrientation(LinearLayout.VERTICAL);
        chat.setPadding(dp(12), dp(8), dp(12), dp(8));
        scroll.addView(chat, new ScrollView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        addView(scroll, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // conversion buttons
        LinearLayout panel = new LinearLayout(context);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(8), dp(6), dp(8), dp(10));
        addButtonRow(panel, tr("Rasm \u2192 PDF", "\u0424\u043e\u0442\u043e \u2192 PDF", "Image \u2192 PDF"), REQ_IMAGES,
                tr("PDF \u2192 Rasm", "PDF \u2192 \u0424\u043e\u0442\u043e", "PDF \u2192 Image"), REQ_PDF_TO_IMAGES);
        addButtonRow(panel, "PDF \u2192 Word", REQ_PDF_TO_WORD, "Word \u2192 PDF", REQ_DOCX);
        addButtonRow(panel, "Word \u2192 Excel", REQ_WORD_TO_EXCEL, "Excel \u2192 Word", REQ_EXCEL_TO_WORD);
        addButtonRow(panel, tr("PDF birlashtirish", "\u041e\u0431\u044a\u0435\u0434\u0438\u043d\u0438\u0442\u044c PDF", "Merge PDF"), REQ_MERGE, null, 0);
        panelView = panel;
        addView(panel, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        addMessage(welcomeText(), false, null, null);
        loadHistory();
    }

    /**
     * The chat takes the space above the buttons. Sizes are set here directly (no layout weights),
     * so the chat is never squeezed to zero height inside the Telegram fragment container.
     */
    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int width = MeasureSpec.getSize(widthMeasureSpec);
        int height = MeasureSpec.getSize(heightMeasureSpec);
        if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED || height <= 0) {
            height = Math.max(dp(300), AndroidUtilities.displaySize.y - dp(160));
        }
        panelView.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
        int panelHeight = Math.min(panelView.getMeasuredHeight(), height / 2 + dp(120));
        scroll.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(Math.max(0, height - panelHeight), MeasureSpec.EXACTLY));
        setMeasuredDimension(width, height);
    }

    @Override
    protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        int width = right - left;
        int height = bottom - top;
        int panelHeight = panelView.getMeasuredHeight();
        int scrollHeight = scroll.getMeasuredHeight();
        scroll.layout(0, 0, width, scrollHeight);
        panelView.layout(0, scrollHeight, width, Math.min(height, scrollHeight + panelHeight));
    }

    private static String welcomeText() {
        return tr("Salom! Men FastMessenger Helperman. Fayllarni telefoningizning o'zida, internetsiz o'zgartirib beraman.\n\n"
                        + "Pastdagi tugmalardan birini tanlang. Tayyor fayllar shu chatda saqlanadi: keyin ham yuklab olishingiz yoki ulashishingiz mumkin.",
                "\u041f\u0440\u0438\u0432\u0435\u0442! \u042f FastMessenger Helper. \u041f\u0440\u0435\u0432\u0440\u0430\u0449\u0430\u044e \u0444\u0430\u0439\u043b\u044b \u043f\u0440\u044f\u043c\u043e \u043d\u0430 \u0432\u0430\u0448\u0435\u043c \u0442\u0435\u043b\u0435\u0444\u043e\u043d\u0435, \u0431\u0435\u0437 \u0438\u043d\u0442\u0435\u0440\u043d\u0435\u0442\u0430.\n\n"
                        + "\u0412\u044b\u0431\u0435\u0440\u0438\u0442\u0435 \u043a\u043d\u043e\u043f\u043a\u0443 \u0432\u043d\u0438\u0437\u0443. \u0413\u043e\u0442\u043e\u0432\u044b\u0435 \u0444\u0430\u0439\u043b\u044b \u043e\u0441\u0442\u0430\u044e\u0442\u0441\u044f \u0432 \u044d\u0442\u043e\u043c \u0447\u0430\u0442\u0435: \u0438\u0445 \u043c\u043e\u0436\u043d\u043e \u0441\u043a\u0430\u0447\u0430\u0442\u044c \u0438\u043b\u0438 \u043e\u0442\u043f\u0440\u0430\u0432\u0438\u0442\u044c \u043f\u043e\u0437\u0436\u0435.",
                "Hi! I'm FastMessenger Helper. I convert files right on your phone, no internet needed.\n\n"
                        + "Pick a button below. Finished files stay in this chat, so you can download or share them later.");
    }

    /* ---------------- language (uz / ru / en) ---------------- */

    private static int langIdx() {
        try {
            String l = LocaleController.getInstance().getCurrentLocale().getLanguage();
            if ("uz".equals(l)) {
                return 0;
            }
            if ("ru".equals(l) || "kk".equals(l) || "ky".equals(l) || "tg".equals(l) || "uk".equals(l) || "be".equals(l)) {
                return 1;
            }
        } catch (Throwable ignore) {
        }
        return 2;
    }

    /** Picks the text for the app language: Uzbek, Russian (also kk/ky/tg/uk/be), English for everything else. */
    public static String tr(String uz, String ru, String en) {
        int i = langIdx();
        return i == 0 ? uz : i == 1 ? ru : en;
    }

    private static String ready() {
        return tr("Tayyor: ", "\u0413\u043e\u0442\u043e\u0432\u043e: ", "Done: ");
    }

    private static String pagesWord() {
        return tr(" sahifa, ", " \u0441\u0442\u0440., ", " pages, ");
    }

    private static String rowsWord() {
        return tr(" qator, ", " \u0441\u0442\u0440\u043e\u043a, ", " rows, ");
    }

    /* ---------------- lifecycle ---------------- */

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        NotificationCenter.getGlobalInstance().addObserver(this, NotificationCenter.onActivityResultReceived);
        NotificationCenter.getGlobalInstance().addObserver(this, NotificationCenter.onRequestPermissionResultReceived);
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        NotificationCenter.getGlobalInstance().removeObserver(this, NotificationCenter.onActivityResultReceived);
        NotificationCenter.getGlobalInstance().removeObserver(this, NotificationCenter.onRequestPermissionResultReceived);
    }

    @Override
    public void didReceivedNotification(int id, int account, Object... args) {
        if (id == NotificationCenter.onRequestPermissionResultReceived && args != null && args.length >= 3
                && args[0] instanceof Integer && (Integer) args[0] == REQ_CAMERA_PERMISSION) {
            int[] granted = args[2] instanceof int[] ? (int[]) args[2] : null;
            if (granted != null && granted.length > 0 && granted[0] == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                launchCamera();
            } else {
                addMessage(tr("Kameradan foydalanish uchun ruxsat kerak.", "\u041d\u0443\u0436\u043d\u043e \u0440\u0430\u0437\u0440\u0435\u0448\u0435\u043d\u0438\u0435 \u043d\u0430 \u043a\u0430\u043c\u0435\u0440\u0443.", "Camera permission is needed."), false, null, null);
            }
            return;
        }
        if (id != NotificationCenter.onActivityResultReceived || args == null || args.length < 3) {
            return;
        }
        int requestCode = (Integer) args[0];
        int resultCode = (Integer) args[1];
        Intent data = (Intent) args[2];
        if (requestCode != pendingRequest) {
            return;
        }
        pendingRequest = 0;
        if (requestCode == REQ_CAMERA) {
            onCameraResult(resultCode == Activity.RESULT_OK);
            return;
        }
        if (resultCode != Activity.RESULT_OK || data == null) {
            return;
        }
        ArrayList<Uri> uris = new ArrayList<>();
        if (data.getClipData() != null) {
            for (int i = 0; i < data.getClipData().getItemCount(); i++) {
                Uri u = data.getClipData().getItemAt(i).getUri();
                if (u != null) {
                    uris.add(u);
                }
            }
        } else if (data.getData() != null) {
            uris.add(data.getData());
        }
        if (uris.isEmpty()) {
            return;
        }
        switch (requestCode) {
            case REQ_IMAGES:
                openImageEditor(uris);
                break;
            case REQ_PDF_TO_IMAGES:
                pdfToImages(uris.get(0));
                break;
            case REQ_MERGE:
                mergePdfs(uris);
                break;
            case REQ_DOCX:
                docxToPdf(uris.get(0));
                break;
            case REQ_PDF_TO_WORD:
                pdfToWord(uris.get(0));
                break;
            case REQ_WORD_TO_EXCEL:
                wordToExcel(uris.get(0));
                break;
            case REQ_EXCEL_TO_WORD:
                excelToWord(uris.get(0));
                break;
            default:
                break;
        }
    }

    /* ---------------- small UI helpers ---------------- */

    private static int withAlpha(int color, int alpha) {
        return (color & 0x00FFFFFF) | (alpha << 24);
    }

    private void addButtonRow(LinearLayout parent, String label1, int request1, String label2, int request2) {
        LinearLayout row = new LinearLayout(getContext());
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.addView(makeButton(label1, request1), buttonParams());
        if (label2 != null) {
            row.addView(makeButton(label2, request2), buttonParams());
        } else {
            row.addView(new View(getContext()), buttonParams());
        }
        parent.addView(row, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private LinearLayout.LayoutParams buttonParams() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp.setMargins(dp(4), dp(4), dp(4), dp(4));
        return lp;
    }

    private TextView makeButton(String label, final int request) {
        TextView b = new TextView(getContext());
        b.setText(label);
        b.setTextSize(14);
        b.setTextColor(accent);
        b.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        b.setGravity(Gravity.CENTER);
        b.setMaxLines(2);
        b.setPadding(dp(8), dp(12), dp(8), dp(12));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(14));
        bg.setStroke(dp(1), accent);
        bg.setColor(Color.TRANSPARENT);
        b.setBackground(bg);
        b.setOnClickListener(v -> {
            if (request == REQ_IMAGES) {
                showImageSource();
            } else {
                startPick(request);
            }
        });
        return b;
    }

    private TextView makeBubble(String text, boolean mine) {
        TextView bubble = new TextView(getContext());
        bubble.setText(text);
        bubble.setTextSize(15);
        bubble.setTextColor(mine ? Color.WHITE : textColor);
        bubble.setPadding(dp(14), dp(10), dp(14), dp(10));
        bubble.setMaxWidth((int) (AndroidUtilities.displaySize.x * 0.82f));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(18));
        bg.setColor(mine ? accent : cardColor);
        bubble.setBackground(bg);
        return bubble;
    }

    private TextView makeActionButton(String label, final Runnable action) {
        TextView btn = new TextView(getContext());
        btn.setText(label);
        btn.setTextSize(14);
        btn.setTextColor(Color.WHITE);
        btn.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        btn.setPadding(dp(16), dp(9), dp(16), dp(9));
        GradientDrawable bbg = new GradientDrawable();
        bbg.setCornerRadius(dp(16));
        bbg.setColor(accent);
        btn.setBackground(bbg);
        btn.setOnClickListener(v -> action.run());
        return btn;
    }

    private View addMessage(String text, boolean mine, String actionLabel, Runnable action) {
        LinearLayout row = new LinearLayout(getContext());
        row.setOrientation(LinearLayout.VERTICAL);
        row.setGravity(mine ? Gravity.END : Gravity.START);
        row.addView(makeBubble(text, mine), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        if (action != null && actionLabel != null) {
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            blp.topMargin = dp(6);
            row.addView(makeActionButton(actionLabel, action), blp);
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(8);
        chat.addView(row, lp);
        scroll.post(() -> scroll.fullScroll(View.FOCUS_DOWN));
        return row;
    }

    /** A finished conversion: time, text and the Download / Share buttons. */
    private void addResultView(long time, String text, final ArrayList<File> files, final String mime) {
        Context ctx = getContext();
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setGravity(Gravity.START);

        TextView when = new TextView(ctx);
        when.setText(new SimpleDateFormat("d MMM, HH:mm", Locale.getDefault()).format(new Date(time)));
        when.setTextSize(11);
        when.setTextColor(withAlpha(textColor, 0x99));
        when.setPadding(dp(8), 0, 0, dp(2));
        row.addView(when, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        row.addView(makeBubble(text, false), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        if (!files.isEmpty()) {
            LinearLayout buttons = new LinearLayout(ctx);
            buttons.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams first = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            first.rightMargin = dp(8);
            buttons.addView(makeActionButton(tr("Yuklash", "\u0421\u043a\u0430\u0447\u0430\u0442\u044c", "Download"), () -> downloadFiles(files)), first);
            buttons.addView(makeActionButton(tr("Ulashish", "\u041f\u043e\u0434\u0435\u043b\u0438\u0442\u044c\u0441\u044f", "Share"), () -> shareFiles(files, mime)),
                    new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            blp.topMargin = dp(6);
            row.addView(buttons, blp);
        }

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(10);
        chat.addView(row, lp);
        scroll.post(() -> scroll.fullScroll(View.FOCUS_DOWN));
    }

    private void showStatus(String text) {
        clearStatus();
        statusRow = addMessage(text, false, null, null);
    }

    private void clearStatus() {
        if (statusRow != null) {
            chat.removeView(statusRow);
            statusRow = null;
        }
    }

    private void say(String text) {
        AndroidUtilities.runOnUIThread(() -> {
            clearStatus();
            addMessage(text, false, null, null);
            busy = false;
        });
    }

    /** Shows a finished conversion and keeps it in the chat history. */
    private void sayResult(final String text, final ArrayList<File> files, final String mime) {
        AndroidUtilities.runOnUIThread(() -> {
            clearStatus();
            long now = System.currentTimeMillis();
            addHistory(now, text, files, mime);
            addResultView(now, text, files, mime);
            busy = false;
        });
    }

    /* ---------------- chat history (kept between visits) ---------------- */

    private SharedPreferences prefs() {
        return getContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private File baseDir() {
        File dir = new File(getContext().getFilesDir(), "cache");
        dir.mkdirs();
        return dir;
    }

    private static void deleteRecursive(File f) {
        File[] kids = f.listFiles();
        if (kids != null) {
            for (File k : kids) {
                deleteRecursive(k);
            }
        }
        f.delete();
    }

    private void loadHistory() {
        final HashSet<String> keep = new HashSet<>();
        try {
            long now = System.currentTimeMillis();
            JSONArray arr = new JSONArray(prefs().getString(KEY_HIST, "[]"));
            JSONArray fresh = new JSONArray();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                long t = o.optLong("t", 0);
                if (now - t > KEEP_MS) {
                    removeEntryFiles(o);
                    continue;
                }
                fresh.put(o);
                ArrayList<File> files = new ArrayList<>();
                JSONArray fa = o.optJSONArray("files");
                if (fa != null) {
                    for (int j = 0; j < fa.length(); j++) {
                        String rel = fa.getString(j);
                        if (rel.contains("..")) {
                            continue;
                        }
                        File f = new File(baseDir(), rel);
                        if (f.isFile()) {
                            files.add(f);
                            keep.add(f.getParentFile().getName());
                        }
                    }
                }
                String text = o.optString("text");
                if (files.isEmpty()) {
                    text = text + "\n" + tr("(fayl endi yo'q)", "(\u0444\u0430\u0439\u043b\u0430 \u0431\u043e\u043b\u044c\u0448\u0435 \u043d\u0435\u0442)", "(the file is no longer there)");
                }
                addResultView(t, text, files, o.optString("mime", MIME_PDF));
            }
            if (fresh.length() != arr.length()) {
                prefs().edit().putString(KEY_HIST, fresh.toString()).apply();
            }
        } catch (Exception ignored) {
        }
        // delete leftovers (old test files, half-finished work); a fresh folder is left alone
        new Thread(() -> {
            try {
                File[] list = baseDir().listFiles();
                if (list == null) {
                    return;
                }
                long limit = System.currentTimeMillis() - 10L * 60 * 1000;
                for (File f : list) {
                    String n = f.getName();
                    if (!n.startsWith("Fast_") || f.lastModified() > limit) {
                        continue;
                    }
                    if (f.isDirectory()) {
                        if (!keep.contains(n)) {
                            deleteRecursive(f);
                        }
                    } else {
                        f.delete();
                    }
                }
            } catch (Throwable ignored) {
            }
        }).start();
    }

    private void addHistory(long time, String text, ArrayList<File> files, String mime) {
        try {
            JSONArray arr = new JSONArray(prefs().getString(KEY_HIST, "[]"));
            JSONObject o = new JSONObject();
            o.put("t", time);
            o.put("text", text);
            o.put("mime", mime);
            JSONArray fa = new JSONArray();
            for (File f : files) {
                fa.put(f.getParentFile().getName() + "/" + f.getName());
            }
            o.put("files", fa);
            arr.put(o);
            while (arr.length() > MAX_HISTORY) {
                removeEntryFiles(arr.getJSONObject(0));
                arr.remove(0);
            }
            while (arr.length() > 1 && historyBytes(arr) > MAX_HISTORY_BYTES) {
                removeEntryFiles(arr.getJSONObject(0));
                arr.remove(0);
            }
            prefs().edit().putString(KEY_HIST, arr.toString()).apply();
        } catch (Exception ignored) {
        }
    }

    private long historyBytes(JSONArray arr) {
        long total = 0;
        try {
            for (int i = 0; i < arr.length(); i++) {
                JSONArray fa = arr.getJSONObject(i).optJSONArray("files");
                if (fa == null) {
                    continue;
                }
                for (int j = 0; j < fa.length(); j++) {
                    String rel = fa.getString(j);
                    if (!rel.contains("..")) {
                        total += new File(baseDir(), rel).length();
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return total;
    }

    private void removeEntryFiles(JSONObject o) {
        try {
            JSONArray fa = o.optJSONArray("files");
            if (fa == null) {
                return;
            }
            for (int j = 0; j < fa.length(); j++) {
                String rel = fa.getString(j);
                if (rel.contains("..")) {
                    continue;
                }
                File f = new File(baseDir(), rel);
                File parent = f.getParentFile();
                f.delete();
                if (parent != null && !parent.equals(baseDir())) {
                    String[] left = parent.list();
                    if (left == null || left.length == 0) {
                        parent.delete();
                    }
                }
            }
        } catch (Exception ignored) {
        }
    }

    /** Called from the trash button of the page: removes all finished files and empties the chat. */
    public void clearHistory() {
        try {
            JSONArray arr = new JSONArray(prefs().getString(KEY_HIST, "[]"));
            for (int i = 0; i < arr.length(); i++) {
                removeEntryFiles(arr.getJSONObject(i));
            }
        } catch (Exception ignored) {
        }
        prefs().edit().remove(KEY_HIST).apply();
        if (!busy) {
            try {
                File[] list = baseDir().listFiles();
                if (list != null) {
                    for (File f : list) {
                        if (f.getName().startsWith("Fast_")) {
                            deleteRecursive(f);
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        chat.removeAllViews();
        statusRow = null;
        addMessage(welcomeText(), false, null, null);
    }

    /* ---------------- file picking ---------------- */

    private void startPick(int request) {
        if (busy) {
            addMessage(tr("Avvalgi ish tugashini kuting.", "\u0414\u043e\u0436\u0434\u0438\u0442\u0435\u0441\u044c \u043e\u043a\u043e\u043d\u0447\u0430\u043d\u0438\u044f \u043f\u0440\u0435\u0434\u044b\u0434\u0443\u0449\u0435\u0439 \u0440\u0430\u0431\u043e\u0442\u044b.", "Please wait for the previous job to finish."), false, null, null);
            return;
        }
        Activity activity = fragment.getParentActivity();
        if (activity == null) {
            return;
        }
        Intent intent = new Intent(Intent.ACTION_GET_CONTENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        String hint;
        switch (request) {
            case REQ_IMAGES:
                intent.setType("image/*");
                intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                hint = tr("Rasmlarni tanlang (tanlash tartibi sahifalar tartibi bo'ladi).", "\u0412\u044b\u0431\u0435\u0440\u0438\u0442\u0435 \u0444\u043e\u0442\u043e (\u043f\u043e\u0440\u044f\u0434\u043e\u043a \u0432\u044b\u0431\u043e\u0440\u0430 \u0431\u0443\u0434\u0435\u0442 \u043f\u043e\u0440\u044f\u0434\u043a\u043e\u043c \u0441\u0442\u0440\u0430\u043d\u0438\u0446).", "Choose images (the order you pick is the page order).");
                break;
            case REQ_PDF_TO_IMAGES:
                intent.setType(MIME_PDF);
                hint = tr("PDF faylni tanlang.", "\u0412\u044b\u0431\u0435\u0440\u0438\u0442\u0435 PDF-\u0444\u0430\u0439\u043b.", "Choose a PDF file.");
                break;
            case REQ_PDF_TO_WORD:
                intent.setType(MIME_PDF);
                hint = tr("PDF faylni tanlang. Matni Word fayliga o'tadi.", "\u0412\u044b\u0431\u0435\u0440\u0438\u0442\u0435 PDF-\u0444\u0430\u0439\u043b. \u0415\u0433\u043e \u0442\u0435\u043a\u0441\u0442 \u043f\u0435\u0440\u0435\u0439\u0434\u0451\u0442 \u0432 Word.", "Choose a PDF file. Its text goes into a Word file.");
                break;
            case REQ_MERGE:
                intent.setType(MIME_PDF);
                intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                hint = tr("Birlashtiriladigan PDF fayllarni tanlang (kamida 2 ta).", "\u0412\u044b\u0431\u0435\u0440\u0438\u0442\u0435 PDF-\u0444\u0430\u0439\u043b\u044b \u0434\u043b\u044f \u043e\u0431\u044a\u0435\u0434\u0438\u043d\u0435\u043d\u0438\u044f (\u043c\u0438\u043d\u0438\u043c\u0443\u043c 2).", "Choose the PDF files to merge (at least 2).");
                break;
            case REQ_EXCEL_TO_WORD:
                intent.setType("*/*");
                intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{MIME_XLSX});
                hint = tr("Excel (.xlsx) faylni tanlang.", "\u0412\u044b\u0431\u0435\u0440\u0438\u0442\u0435 \u0444\u0430\u0439\u043b Excel (.xlsx).", "Choose an Excel (.xlsx) file.");
                break;
            default:
                intent.setType("*/*");
                intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{MIME_DOCX});
                hint = tr("Word (.docx) faylni tanlang.", "\u0412\u044b\u0431\u0435\u0440\u0438\u0442\u0435 \u0444\u0430\u0439\u043b Word (.docx).", "Choose a Word (.docx) file.");
                break;
        }
        pendingRequest = request;
        try {
            activity.startActivityForResult(Intent.createChooser(intent, tr("Fayl tanlang", "\u0412\u044b\u0431\u0435\u0440\u0438\u0442\u0435 \u0444\u0430\u0439\u043b", "Choose a file")), request);
            addMessage(hint, false, null, null);
        } catch (Exception e) {
            pendingRequest = 0;
            addMessage(tr("Fayl tanlash oynasini ochib bo'lmadi.", "\u041d\u0435 \u0443\u0434\u0430\u043b\u043e\u0441\u044c \u043e\u0442\u043a\u0440\u044b\u0442\u044c \u0432\u044b\u0431\u043e\u0440 \u0444\u0430\u0439\u043b\u0430.", "Could not open the file picker."), false, null, null);
        }
    }

    /* ---------------- files, sharing and saving ---------------- */

    private static String stamp() {
        return new SimpleDateFormat("ddMM_HHmmss", Locale.US).format(new Date());
    }

    private static String sizeText(long bytes) {
        if (bytes >= 1024 * 1024) {
            return String.format(Locale.US, "%.1f MB", bytes / 1048576.0);
        }
        return Math.max(1, bytes / 1024) + " KB";
    }

    private static String mimeOf(File f) {
        String n = f.getName().toLowerCase(Locale.ROOT);
        if (n.endsWith(".pdf")) {
            return MIME_PDF;
        }
        if (n.endsWith(".png")) {
            return MIME_PNG;
        }
        if (n.endsWith(".docx")) {
            return MIME_DOCX;
        }
        if (n.endsWith(".xlsx")) {
            return MIME_XLSX;
        }
        return "application/octet-stream";
    }

    /** A new folder for one result; the file inside keeps a clean name (report.docx). */
    private File newResultDir() {
        File dir = new File(baseDir(), "Fast_" + System.currentTimeMillis());
        dir.mkdirs();
        return dir;
    }

    /** Name of the picked file without its ending, safe to use in a new file name. */
    private String baseName(Uri uri) {
        String name = null;
        try (Cursor c = getContext().getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                name = c.getString(0);
            }
        } catch (Throwable ignored) {
        }
        if (name == null || name.trim().isEmpty()) {
            String seg = uri.getLastPathSegment();
            name = seg == null ? "" : seg;
        }
        int dot = name.lastIndexOf('.');
        if (dot > 0) {
            name = name.substring(0, dot);
        }
        name = name.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_").trim();
        if (name.length() > 60) {
            name = name.substring(0, 60);
        }
        return name.isEmpty() ? tr("hujjat", "\u0434\u043e\u043a\u0443\u043c\u0435\u043d\u0442", "document") : name;
    }

    private File copyToCache(Uri uri) throws IOException {
        File f = new File(baseDir(), "Fast_in_" + System.nanoTime() + ".tmp");
        ContentResolver cr = getContext().getContentResolver();
        long total = 0;
        try (InputStream in = cr.openInputStream(uri); OutputStream out = new FileOutputStream(f)) {
            if (in == null) {
                throw new IOException("no stream");
            }
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) {
                total += n;
                if (total > MAX_INPUT_BYTES) {
                    throw new IOException("too big");
                }
                out.write(buf, 0, n);
            }
        } catch (IOException e) {
            f.delete();
            throw e;
        }
        return f;
    }

    /** Whole file in memory; null when it is bigger than the limit. */
    private byte[] readBytes(Uri uri, long limit) throws IOException {
        try (InputStream in = getContext().getContentResolver().openInputStream(uri)) {
            if (in == null) {
                throw new IOException("no stream");
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[64 * 1024];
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

    private InputStream openInput(Uri uri) throws IOException {
        InputStream in = getContext().getContentResolver().openInputStream(uri);
        if (in == null) {
            throw new IOException("no stream");
        }
        return in;
    }

    private void shareFiles(ArrayList<File> files, String mime) {
        Activity activity = fragment.getParentActivity();
        if (activity == null || files == null || files.isEmpty()) {
            return;
        }
        try {
            Intent intent;
            String authority = ApplicationLoader.getApplicationId() + ".provider";
            if (files.size() == 1) {
                intent = new Intent(Intent.ACTION_SEND);
                intent.setType(mime);
                intent.putExtra(Intent.EXTRA_STREAM, FileProvider.getUriForFile(getContext(), authority, files.get(0)));
            } else {
                intent = new Intent(Intent.ACTION_SEND_MULTIPLE);
                intent.setType(mime);
                ArrayList<Uri> list = new ArrayList<>();
                for (File f : files) {
                    list.add(FileProvider.getUriForFile(getContext(), authority, f));
                }
                intent.putParcelableArrayListExtra(Intent.EXTRA_STREAM, list);
            }
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            activity.startActivity(Intent.createChooser(intent, tr("Yuborish yoki saqlash", "\u041e\u0442\u043f\u0440\u0430\u0432\u0438\u0442\u044c \u0438\u043b\u0438 \u0441\u043e\u0445\u0440\u0430\u043d\u0438\u0442\u044c", "Send or save")));
        } catch (Exception e) {
            addMessage(tr("Ulashib bo'lmadi.", "\u041d\u0435 \u0443\u0434\u0430\u043b\u043e\u0441\u044c \u043f\u043e\u0434\u0435\u043b\u0438\u0442\u044c\u0441\u044f.", "Could not share."), false, null, null);
        }
    }

    /** "Download": copies the files into the Downloads folder of the phone (Download/FastMessenger). */
    private void downloadFiles(final ArrayList<File> files) {
        if (files == null || files.isEmpty()) {
            return;
        }
        if (Build.VERSION.SDK_INT < 29) {
            // old phones: the "send or save" window
            shareFiles(files, mimeOf(files.get(0)));
            return;
        }
        new Thread(() -> {
            int saved = 0;
            for (File f : files) {
                if (saveToDownloads(f)) {
                    saved++;
                }
            }
            final int count = saved;
            AndroidUtilities.runOnUIThread(() -> {
                if (count == files.size()) {
                    addMessage(tr("Yuklab olindi: telefondagi Yuklashlar (Downloads) papkasi, FastMessenger ichida.",
                            "\u0421\u043a\u0430\u0447\u0430\u043d\u043e: \u043f\u0430\u043f\u043a\u0430 \u00ab\u0417\u0430\u0433\u0440\u0443\u0437\u043a\u0438\u00bb (Downloads) \u043d\u0430 \u0442\u0435\u043b\u0435\u0444\u043e\u043d\u0435, \u0432\u043d\u0443\u0442\u0440\u0438 FastMessenger.",
                            "Saved: the Downloads folder of your phone, inside FastMessenger."), false, null, null);
                } else {
                    addMessage(tr("Hammasini yuklab bo'lmadi. \u00abUlashish\u00bb tugmasi orqali saqlab ko'ring.",
                            "\u041d\u0435 \u0432\u0441\u0451 \u0443\u0434\u0430\u043b\u043e\u0441\u044c \u0441\u043a\u0430\u0447\u0430\u0442\u044c. \u041f\u043e\u043f\u0440\u043e\u0431\u0443\u0439\u0442\u0435 \u043a\u043d\u043e\u043f\u043a\u0443 \u00ab\u041f\u043e\u0434\u0435\u043b\u0438\u0442\u044c\u0441\u044f\u00bb.",
                            "Not everything could be saved. Try the Share button."), false, null, null);
                }
            });
        }).start();
    }

    @RequiresApi(29)
    private boolean saveToDownloads(File file) {
        ContentResolver cr = getContext().getContentResolver();
        Uri uri = null;
        try {
            ContentValues cv = new ContentValues();
            cv.put(MediaStore.MediaColumns.DISPLAY_NAME, file.getName());
            cv.put(MediaStore.MediaColumns.MIME_TYPE, mimeOf(file));
            cv.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/FastMessenger");
            cv.put(MediaStore.MediaColumns.IS_PENDING, 1);
            uri = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
            if (uri == null) {
                return false;
            }
            try (OutputStream out = cr.openOutputStream(uri); InputStream in = new FileInputStream(file)) {
                if (out == null) {
                    throw new IOException("no stream");
                }
                byte[] buf = new byte[64 * 1024];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                }
            }
            ContentValues done = new ContentValues();
            done.put(MediaStore.MediaColumns.IS_PENDING, 0);
            cr.update(uri, done, null, null);
            return true;
        } catch (Throwable e) {
            try {
                if (uri != null) {
                    cr.delete(uri, null, null);
                }
            } catch (Throwable ignored) {
            }
            return false;
        }
    }

    /* ---------------- 1. images -> PDF ---------------- */

    private Bitmap decodeImage(Uri uri, int maxSide) {
        try {
            ContentResolver cr = getContext().getContentResolver();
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

    private void imagesToPdf(final ArrayList<Uri> uris) {
        if (busy) {
            return;
        }
        busy = true;
        showStatus(tr("Rasmlar PDF qilinmoqda, kuting...", "\u0424\u043e\u0442\u043e \u043f\u0440\u0435\u0432\u0440\u0430\u0449\u0430\u044e\u0442\u0441\u044f \u0432 PDF, \u043f\u043e\u0434\u043e\u0436\u0434\u0438\u0442\u0435...", "Converting images to PDF, please wait..."));
        final String base = uris.size() == 1 ? baseName(uris.get(0)) : tr("rasmlar_", "\u0444\u043e\u0442\u043e_", "images_") + stamp();
        new Thread(() -> {
            PdfDocument doc = new PdfDocument();
            try {
                int pages = 0;
                Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
                for (Uri uri : uris) {
                    if (pages >= MAX_IMAGES) {
                        break;
                    }
                    Bitmap bmp = decodeImage(uri, 2000);
                    if (bmp == null) {
                        continue;
                    }
                    boolean landscape = bmp.getWidth() > bmp.getHeight();
                    int pw = landscape ? 842 : 595;
                    int ph = landscape ? 595 : 842;
                    PdfDocument.Page page = doc.startPage(new PdfDocument.PageInfo.Builder(pw, ph, pages + 1).create());
                    Canvas c = page.getCanvas();
                    c.drawColor(Color.WHITE);
                    float margin = 14f;
                    float s = Math.min((pw - 2 * margin) / bmp.getWidth(), (ph - 2 * margin) / bmp.getHeight());
                    float dw = bmp.getWidth() * s;
                    float dh = bmp.getHeight() * s;
                    RectF dst = new RectF((pw - dw) / 2f, (ph - dh) / 2f, (pw + dw) / 2f, (ph + dh) / 2f);
                    c.drawBitmap(bmp, null, dst, paint);
                    doc.finishPage(page);
                    bmp.recycle();
                    pages++;
                }
                if (pages == 0) {
                    say(tr("Rasmlarni o'qib bo'lmadi.", "\u041d\u0435 \u0443\u0434\u0430\u043b\u043e\u0441\u044c \u043f\u0440\u043e\u0447\u0438\u0442\u0430\u0442\u044c \u0444\u043e\u0442\u043e.", "Could not read the images."));
                    return;
                }
                File out = new File(newResultDir(), base + ".pdf");
                try (FileOutputStream fo = new FileOutputStream(out)) {
                    doc.writeTo(fo);
                }
                ArrayList<File> files = new ArrayList<>();
                files.add(out);
                sayResult(ready() + out.getName() + "\n" + pages + pagesWord() + sizeText(out.length())
                        + (uris.size() > MAX_IMAGES ? "\n" + tr("(Faqat birinchi " + MAX_IMAGES + " ta rasm olindi)", "(\u0412\u0437\u044f\u0442\u043e \u0442\u043e\u043b\u044c\u043a\u043e \u043f\u0435\u0440\u0432\u044b\u0435 " + MAX_IMAGES + " \u0444\u043e\u0442\u043e)", "(Only the first " + MAX_IMAGES + " images were used)") : ""),
                        files, MIME_PDF);
            } catch (Throwable e) {
                say(tr("PDF yaratilmadi. Rasmlar kamroq yoki kichikroq bo'lsa urinib ko'ring.", "PDF \u043d\u0435 \u0441\u043e\u0437\u0434\u0430\u043d. \u041f\u043e\u043f\u0440\u043e\u0431\u0443\u0439\u0442\u0435 \u043c\u0435\u043d\u044c\u0448\u0435 \u0438\u043b\u0438 \u043c\u0435\u043d\u044c\u0448\u0438\u0435 \u043f\u043e \u0440\u0430\u0437\u043c\u0435\u0440\u0443 \u0444\u043e\u0442\u043e.", "PDF was not created. Try fewer or smaller images."));
            } finally {
                doc.close();
            }
        }).start();
    }

    /* ---------------- camera for "Image -> PDF" ---------------- */

    private void showImageSource() {
        if (busy || fragment.getParentActivity() == null) {
            return;
        }
        cameraShots.clear();
        org.telegram.ui.ActionBar.AlertDialog.Builder b = new org.telegram.ui.ActionBar.AlertDialog.Builder(fragment.getParentActivity());
        b.setTitle(tr("Rasm \u2192 PDF", "\u0424\u043e\u0442\u043e \u2192 PDF", "Image \u2192 PDF"));
        b.setItems(new CharSequence[]{
                tr("Galereyadan tanlash", "\u0412\u044b\u0431\u0440\u0430\u0442\u044c \u0438\u0437 \u0433\u0430\u043b\u0435\u0440\u0435\u0438", "Choose from gallery"),
                tr("Kamera bilan olish", "\u0421\u0434\u0435\u043b\u0430\u0442\u044c \u0444\u043e\u0442\u043e", "Take photos")
        }, (d, which) -> {
            if (which == 0) {
                startPick(REQ_IMAGES);
            } else {
                startCamera();
            }
        });
        fragment.showDialog(b.create());
    }

    private void startCamera() {
        Activity activity = fragment.getParentActivity();
        if (activity == null) {
            return;
        }
        if (Build.VERSION.SDK_INT >= 23 && activity.checkSelfPermission(android.Manifest.permission.CAMERA) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            activity.requestPermissions(new String[]{android.Manifest.permission.CAMERA}, REQ_CAMERA_PERMISSION);
            return;
        }
        launchCamera();
    }

    private void launchCamera() {
        Activity activity = fragment.getParentActivity();
        if (activity == null) {
            return;
        }
        try {
            cameraFile = new File(baseDir(), "cam_" + System.currentTimeMillis() + ".jpg");
            Uri out = FileProvider.getUriForFile(getContext(), ApplicationLoader.getApplicationId() + ".provider", cameraFile);
            Intent intent = new Intent(android.provider.MediaStore.ACTION_IMAGE_CAPTURE);
            intent.putExtra(android.provider.MediaStore.EXTRA_OUTPUT, out);
            intent.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_READ_URI_PERMISSION);
            pendingRequest = REQ_CAMERA;
            activity.startActivityForResult(intent, REQ_CAMERA);
        } catch (Throwable e) {
            pendingRequest = 0;
            addMessage(tr("Kamerani ochib bo'lmadi.", "\u041d\u0435 \u0443\u0434\u0430\u043b\u043e\u0441\u044c \u043e\u0442\u043a\u0440\u044b\u0442\u044c \u043a\u0430\u043c\u0435\u0440\u0443.", "Could not open the camera."), false, null, null);
        }
    }

    private void onCameraResult(boolean ok) {
        File f = cameraFile;
        cameraFile = null;
        if (ok && f != null && f.exists() && f.length() > 0) {
            cameraShots.add(FileProvider.getUriForFile(getContext(), ApplicationLoader.getApplicationId() + ".provider", f));
        } else if (f != null) {
            f.delete();
        }
        if (cameraShots.isEmpty() || fragment.getParentActivity() == null) {
            return;
        }
        final int n = cameraShots.size();
        org.telegram.ui.ActionBar.AlertDialog.Builder b = new org.telegram.ui.ActionBar.AlertDialog.Builder(fragment.getParentActivity());
        b.setTitle(tr(n + " ta rasm olindi", n + " \u0444\u043e\u0442\u043e \u0441\u0434\u0435\u043b\u0430\u043d\u043e", n + " photo(s) taken"));
        b.setMessage(tr("Yana rasm olasizmi yoki tahrirlashga o'tamizmi?", "\u0415\u0449\u0451 \u0444\u043e\u0442\u043e \u0438\u043b\u0438 \u043f\u0435\u0440\u0435\u0439\u0442\u0438 \u043a \u0440\u0435\u0434\u0430\u043a\u0442\u0438\u0440\u043e\u0432\u0430\u043d\u0438\u044e?", "Take another one or go to editing?"));
        b.setPositiveButton(tr("Tayyor", "\u0413\u043e\u0442\u043e\u0432\u043e", "Done"), (d, w) -> {
            ArrayList<Uri> list = new ArrayList<>(cameraShots);
            cameraShots.clear();
            openImageEditor(list);
        });
        b.setNegativeButton(tr("Yana rasm", "\u0415\u0449\u0451 \u0444\u043e\u0442\u043e", "Another"), (d, w) -> startCamera());
        b.setNeutralButton(tr("Bekor qilish", "\u041e\u0442\u043c\u0435\u043d\u0430", "Cancel"), (d, w) -> cameraShots.clear());
        fragment.showDialog(b.create());
    }

    private void openImageEditor(final ArrayList<Uri> uris) {
        if (busy) {
            return;
        }
        ArrayList<Uri> use = uris;
        if (use.size() > MAX_IMAGES) {
            use = new ArrayList<>(use.subList(0, MAX_IMAGES));
        }
        fragment.presentFragment(new ImagePdfEditor(use, specs -> imagesToPdfEdited(specs)));
    }

    private void imagesToPdfEdited(final ArrayList<ImagePdfEditor.Spec> specs) {
        if (busy) {
            return;
        }
        busy = true;
        showStatus(tr("Rasmlar PDF qilinmoqda, kuting...", "\u0424\u043e\u0442\u043e \u043f\u0440\u0435\u0432\u0440\u0430\u0449\u0430\u044e\u0442\u0441\u044f \u0432 PDF, \u043f\u043e\u0434\u043e\u0436\u0434\u0438\u0442\u0435...", "Converting images to PDF, please wait..."));
        final String base = specs.size() == 1 ? baseName(specs.get(0).uri) : tr("rasmlar_", "\u0444\u043e\u0442\u043e_", "images_") + stamp();
        new Thread(() -> {
            PdfDocument doc = new PdfDocument();
            try {
                int pages = 0;
                Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
                for (ImagePdfEditor.Spec spec : specs) {
                    if (pages >= MAX_IMAGES) {
                        break;
                    }
                    Bitmap bmp = ImagePdfEditor.render(getContext(), spec, 2000);
                    if (bmp == null) {
                        continue;
                    }
                    boolean landscape = bmp.getWidth() > bmp.getHeight();
                    int pw = landscape ? 842 : 595;
                    int ph = landscape ? 595 : 842;
                    PdfDocument.Page page = doc.startPage(new PdfDocument.PageInfo.Builder(pw, ph, pages + 1).create());
                    Canvas c = page.getCanvas();
                    c.drawColor(Color.WHITE);
                    float margin = 14f;
                    float s = Math.min((pw - 2 * margin) / bmp.getWidth(), (ph - 2 * margin) / bmp.getHeight());
                    float dw = bmp.getWidth() * s;
                    float dh = bmp.getHeight() * s;
                    RectF dst = new RectF((pw - dw) / 2f, (ph - dh) / 2f, (pw + dw) / 2f, (ph + dh) / 2f);
                    c.drawBitmap(bmp, null, dst, paint);
                    doc.finishPage(page);
                    bmp.recycle();
                    pages++;
                }
                if (pages == 0) {
                    say(tr("Rasmlarni o'qib bo'lmadi.", "\u041d\u0435 \u0443\u0434\u0430\u043b\u043e\u0441\u044c \u043f\u0440\u043e\u0447\u0438\u0442\u0430\u0442\u044c \u0444\u043e\u0442\u043e.", "Could not read the images."));
                    return;
                }
                File out = new File(newResultDir(), base + ".pdf");
                try (FileOutputStream fo = new FileOutputStream(out)) {
                    doc.writeTo(fo);
                }
                ArrayList<File> files = new ArrayList<>();
                files.add(out);
                sayResult(ready() + out.getName() + "\n" + pages + pagesWord() + sizeText(out.length())
                        + (specs.size() > MAX_IMAGES ? "\n" + tr("(Faqat birinchi " + MAX_IMAGES + " ta rasm olindi)", "(\u0412\u0437\u044f\u0442\u043e \u0442\u043e\u043b\u044c\u043a\u043e \u043f\u0435\u0440\u0432\u044b\u0435 " + MAX_IMAGES + " \u0444\u043e\u0442\u043e)", "(Only the first " + MAX_IMAGES + " images were used)") : ""),
                        files, MIME_PDF);
            } catch (Throwable e) {
                say(tr("PDF yaratilmadi. Rasmlar kamroq yoki kichikroq bo'lsa urinib ko'ring.", "PDF \u043d\u0435 \u0441\u043e\u0437\u0434\u0430\u043d. \u041f\u043e\u043f\u0440\u043e\u0431\u0443\u0439\u0442\u0435 \u043c\u0435\u043d\u044c\u0448\u0435 \u0438\u043b\u0438 \u043c\u0435\u043d\u044c\u0448\u0438\u0435 \u043f\u043e \u0440\u0430\u0437\u043c\u0435\u0440\u0443 \u0444\u043e\u0442\u043e.", "PDF was not created. Try fewer or smaller images."));
            } finally {
                doc.close();
            }
        }).start();
    }

    /* ---------------- 2. PDF -> images ---------------- */

    private void pdfToImages(final Uri uri) {
        if (busy) {
            return;
        }
        busy = true;
        showStatus(tr("PDF rasmlarga aylantirilmoqda, kuting...", "PDF \u043f\u0440\u0435\u0432\u0440\u0430\u0449\u0430\u0435\u0442\u0441\u044f \u0432 \u0444\u043e\u0442\u043e, \u043f\u043e\u0434\u043e\u0436\u0434\u0438\u0442\u0435...", "Converting PDF to images, please wait..."));
        final String base = baseName(uri);
        new Thread(() -> {
            File tmp = null;
            PdfRenderer renderer = null;
            try {
                tmp = copyToCache(uri);
                renderer = new PdfRenderer(ParcelFileDescriptor.open(tmp, ParcelFileDescriptor.MODE_READ_ONLY));
                int total = renderer.getPageCount();
                int count = Math.min(total, MAX_PDF_PAGES);
                File dir = newResultDir();
                ArrayList<File> files = new ArrayList<>();
                for (int i = 0; i < count; i++) {
                    PdfRenderer.Page page = renderer.openPage(i);
                    float scale = 1654f / Math.max(1, page.getWidth());
                    if (page.getHeight() * scale > 3000f) {
                        scale = 3000f / page.getHeight();
                    }
                    int w = Math.max(1, Math.round(page.getWidth() * scale));
                    int h = Math.max(1, Math.round(page.getHeight() * scale));
                    Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                    bmp.eraseColor(Color.WHITE);
                    page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                    page.close();
                    File out = new File(dir, base + "_" + (i + 1) + ".png");
                    try (FileOutputStream fo = new FileOutputStream(out)) {
                        bmp.compress(Bitmap.CompressFormat.PNG, 100, fo);
                    }
                    bmp.recycle();
                    files.add(out);
                }
                sayResult(ready() + files.size() + tr(" ta rasm (PNG, yuqori sifat).", " \u0444\u043e\u0442\u043e (PNG, \u0432\u044b\u0441\u043e\u043a\u043e\u0435 \u043a\u0430\u0447\u0435\u0441\u0442\u0432\u043e).", " images (PNG, high quality).")
                        + (total > count ? "\n" + tr("PDF da " + total + " sahifa bor, birinchi " + count + " tasi olindi.", "\u0412 PDF " + total + " \u0441\u0442\u0440., \u0432\u0437\u044f\u0442\u043e \u043f\u0435\u0440\u0432\u044b\u0435 " + count + ".", "The PDF has " + total + " pages, the first " + count + " were used.") : ""),
                        files, MIME_PNG);
            } catch (SecurityException e) {
                say(tr("Bu PDF parol bilan himoyalangan, ochib bo'lmadi.", "\u042d\u0442\u043e\u0442 PDF \u0437\u0430\u0449\u0438\u0449\u0451\u043d \u043f\u0430\u0440\u043e\u043b\u0435\u043c, \u043e\u0442\u043a\u0440\u044b\u0442\u044c \u043d\u0435 \u0443\u0434\u0430\u043b\u043e\u0441\u044c.", "This PDF is password-protected and cannot be opened."));
            } catch (Throwable e) {
                say(tr("PDF ochilmadi yoki buzilgan.", "PDF \u043d\u0435 \u043e\u0442\u043a\u0440\u044b\u043b\u0441\u044f \u0438\u043b\u0438 \u043f\u043e\u0432\u0440\u0435\u0436\u0434\u0451\u043d.", "The PDF could not be opened or is damaged."));
            } finally {
                try {
                    if (renderer != null) {
                        renderer.close();
                    }
                } catch (Throwable ignored) {
                }
                if (tmp != null) {
                    tmp.delete();
                }
            }
        }).start();
    }

    /* ---------------- 3. merge PDFs ---------------- */

    private void mergePdfs(final ArrayList<Uri> uris) {
        if (uris.size() < 2) {
            addMessage(tr("Birlashtirish uchun kamida 2 ta PDF tanlang. Tugmani qayta bosing.", "\u0414\u043b\u044f \u043e\u0431\u044a\u0435\u0434\u0438\u043d\u0435\u043d\u0438\u044f \u0432\u044b\u0431\u0435\u0440\u0438\u0442\u0435 \u043c\u0438\u043d\u0438\u043c\u0443\u043c 2 PDF. \u041d\u0430\u0436\u043c\u0438\u0442\u0435 \u043a\u043d\u043e\u043f\u043a\u0443 \u0435\u0449\u0451 \u0440\u0430\u0437.", "Choose at least 2 PDFs to merge. Tap the button again."), false, null, null);
            return;
        }
        if (busy) {
            return;
        }
        busy = true;
        showStatus(tr("PDF fayllar birlashtirilmoqda, kuting...", "PDF-\u0444\u0430\u0439\u043b\u044b \u043e\u0431\u044a\u0435\u0434\u0438\u043d\u044f\u044e\u0442\u0441\u044f, \u043f\u043e\u0434\u043e\u0436\u0434\u0438\u0442\u0435...", "Merging PDF files, please wait..."));
        final String base = tr("birlashgan_", "\u043e\u0431\u044a\u0435\u0434\u0438\u043d\u0451\u043d\u043d\u044b\u0439_", "merged_") + stamp();
        new Thread(() -> {
            PdfDocument doc = new PdfDocument();
            try {
                int pages = 0;
                Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
                for (Uri uri : uris) {
                    File tmp = null;
                    PdfRenderer renderer = null;
                    try {
                        tmp = copyToCache(uri);
                        renderer = new PdfRenderer(ParcelFileDescriptor.open(tmp, ParcelFileDescriptor.MODE_READ_ONLY));
                        for (int i = 0; i < renderer.getPageCount() && pages < MAX_MERGE_PAGES; i++) {
                            PdfRenderer.Page page = renderer.openPage(i);
                            int pw = Math.max(1, page.getWidth());
                            int ph = Math.max(1, page.getHeight());
                            float scale = 2.2f;
                            Bitmap bmp = Bitmap.createBitmap(Math.round(pw * scale), Math.round(ph * scale), Bitmap.Config.ARGB_8888);
                            bmp.eraseColor(Color.WHITE);
                            page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                            page.close();
                            PdfDocument.Page outPage = doc.startPage(new PdfDocument.PageInfo.Builder(pw, ph, pages + 1).create());
                            outPage.getCanvas().drawBitmap(bmp, null, new RectF(0, 0, pw, ph), paint);
                            doc.finishPage(outPage);
                            bmp.recycle();
                            pages++;
                        }
                    } finally {
                        try {
                            if (renderer != null) {
                                renderer.close();
                            }
                        } catch (Throwable ignored) {
                        }
                        if (tmp != null) {
                            tmp.delete();
                        }
                    }
                }
                if (pages == 0) {
                    say(tr("PDF fayllarni o'qib bo'lmadi.", "\u041d\u0435 \u0443\u0434\u0430\u043b\u043e\u0441\u044c \u043f\u0440\u043e\u0447\u0438\u0442\u0430\u0442\u044c PDF-\u0444\u0430\u0439\u043b\u044b.", "Could not read the PDF files."));
                    return;
                }
                File out = new File(newResultDir(), base + ".pdf");
                try (FileOutputStream fo = new FileOutputStream(out)) {
                    doc.writeTo(fo);
                }
                ArrayList<File> files = new ArrayList<>();
                files.add(out);
                sayResult(ready() + out.getName() + "\n" + pages + pagesWord() + sizeText(out.length())
                        + "\n" + tr("Eslatma: sahifalar rasm ko'rinishida saqlanadi (matnni belgilab bo'lmaydi, lekin ko'rinishi aynan o'sha).", "\u041f\u0440\u0438\u043c\u0435\u0447\u0430\u043d\u0438\u0435: \u0441\u0442\u0440\u0430\u043d\u0438\u0446\u044b \u0441\u043e\u0445\u0440\u0430\u043d\u044f\u044e\u0442\u0441\u044f \u043a\u0430\u043a \u043a\u0430\u0440\u0442\u0438\u043d\u043a\u0438 (\u0442\u0435\u043a\u0441\u0442 \u043d\u0435\u043b\u044c\u0437\u044f \u0432\u044b\u0434\u0435\u043b\u0438\u0442\u044c, \u043d\u043e \u0432\u044b\u0433\u043b\u044f\u0434\u0438\u0442 \u0442\u0430\u043a \u0436\u0435).", "Note: pages are saved as pictures (text cannot be selected, but it looks exactly the same)."),
                        files, MIME_PDF);
            } catch (SecurityException e) {
                say(tr("Parol bilan himoyalangan PDF borligi uchun birlashtirib bo'lmadi.", "\u041e\u0431\u044a\u0435\u0434\u0438\u043d\u0438\u0442\u044c \u043d\u0435 \u0443\u0434\u0430\u043b\u043e\u0441\u044c: \u0435\u0441\u0442\u044c PDF \u0441 \u043f\u0430\u0440\u043e\u043b\u0435\u043c.", "Cannot merge: one of the PDFs is password-protected."));
            } catch (Throwable e) {
                say(tr("Birlashtirib bo'lmadi. Fayllar buzilgan yoki juda katta bo'lishi mumkin.", "\u041d\u0435 \u0443\u0434\u0430\u043b\u043e\u0441\u044c \u043e\u0431\u044a\u0435\u0434\u0438\u043d\u0438\u0442\u044c. \u0424\u0430\u0439\u043b\u044b \u043f\u043e\u0432\u0440\u0435\u0436\u0434\u0435\u043d\u044b \u0438\u043b\u0438 \u0441\u043b\u0438\u0448\u043a\u043e\u043c \u0431\u043e\u043b\u044c\u0448\u0438\u0435.", "Could not merge. The files may be damaged or too large."));
            } finally {
                doc.close();
            }
        }).start();
    }

    /* ---------------- 4. Word (.docx) -> PDF: text, styles, pictures, tables ---------------- */

    private void docxToPdf(final Uri uri) {
        if (busy) {
            return;
        }
        busy = true;
        showStatus(tr("Word PDF qilinmoqda, kuting...", "Word \u043f\u0440\u0435\u0432\u0440\u0430\u0449\u0430\u0435\u0442\u0441\u044f \u0432 PDF, \u043f\u043e\u0434\u043e\u0436\u0434\u0438\u0442\u0435...", "Converting Word to PDF, please wait..."));
        final String base = baseName(uri);
        new Thread(() -> {
            File tmp = null;
            try {
                tmp = copyToCache(uri);
                DocxModel.Doc model;
                try {
                    model = DocxModel.read(tmp);
                } catch (Exception e) {
                    say(tr("Bu .docx fayl emas (eski .doc formatini avval .docx qilib saqlang).", "\u042d\u0442\u043e \u043d\u0435 \u0444\u0430\u0439\u043b .docx (\u0441\u0442\u0430\u0440\u044b\u0439 \u0444\u043e\u0440\u043c\u0430\u0442 .doc \u0441\u043d\u0430\u0447\u0430\u043b\u0430 \u0441\u043e\u0445\u0440\u0430\u043d\u0438\u0442\u0435 \u043a\u0430\u043a .docx).", "This is not a .docx file (save the old .doc format as .docx first)."));
                    return;
                }
                if (model.blocks.isEmpty()) {
                    say(tr("Hujjatda matn topilmadi.", "\u0412 \u0434\u043e\u043a\u0443\u043c\u0435\u043d\u0442\u0435 \u043d\u0435\u0442 \u0442\u0435\u043a\u0441\u0442\u0430.", "No text found in the document."));
                    return;
                }
                File out = new File(newResultDir(), base + ".pdf");
                int pageNo = DocxPdfRenderer.render(tmp, model, out);
                ArrayList<File> files = new ArrayList<>();
                files.add(out);
                sayResult(ready() + out.getName() + "\n" + pageNo + pagesWord() + sizeText(out.length())
                        + "\n" + tr("Matn, qalin/qiya shrift, rang, rasm va jadvallar o'tadi. Murakkab dizayn (ustunlar, rasm atrofidagi matn, maxsus shriftlar) o'zgarishi mumkin.",
                        "\u0422\u0435\u043a\u0441\u0442, \u0436\u0438\u0440\u043d\u044b\u0439 \u0438 \u043a\u0443\u0440\u0441\u0438\u0432, \u0446\u0432\u0435\u0442, \u043a\u0430\u0440\u0442\u0438\u043d\u043a\u0438 \u0438 \u0442\u0430\u0431\u043b\u0438\u0446\u044b \u043f\u0435\u0440\u0435\u043d\u043e\u0441\u044f\u0442\u0441\u044f. \u0421\u043b\u043e\u0436\u043d\u044b\u0439 \u0434\u0438\u0437\u0430\u0439\u043d (\u043a\u043e\u043b\u043e\u043d\u043a\u0438, \u0442\u0435\u043a\u0441\u0442 \u0432\u043e\u043a\u0440\u0443\u0433 \u043a\u0430\u0440\u0442\u0438\u043d\u043e\u043a, \u0441\u043f\u0435\u0446\u0448\u0440\u0438\u0444\u0442\u044b) \u043c\u043e\u0436\u0435\u0442 \u0438\u0437\u043c\u0435\u043d\u0438\u0442\u044c\u0441\u044f.",
                        "Text, bold/italic, colour, pictures and tables are kept. Complex design (columns, text wrapped around pictures, special fonts) may change."),
                        files, MIME_PDF);
            } catch (Throwable e) {
                say(tr("Word fayl PDF qilinmadi.", "\u041d\u0435 \u0443\u0434\u0430\u043b\u043e\u0441\u044c \u043f\u0440\u0435\u0432\u0440\u0430\u0442\u0438\u0442\u044c Word \u0432 PDF.", "Could not convert the Word file to PDF."));
            } finally {
                if (tmp != null) {
                    tmp.delete();
                }
            }
        }).start();
    }

    /* ---------------- 5. PDF -> Word (text only) ---------------- */

    private void pdfToWord(final Uri uri) {
        if (busy) {
            return;
        }
        busy = true;
        showStatus(tr("PDF Word qilinmoqda, kuting...", "PDF \u043f\u0440\u0435\u0432\u0440\u0430\u0449\u0430\u0435\u0442\u0441\u044f \u0432 Word, \u043f\u043e\u0434\u043e\u0436\u0434\u0438\u0442\u0435...", "Converting PDF to Word, please wait..."));
        final String base = baseName(uri);
        new Thread(() -> {
            try {
                byte[] data = readBytes(uri, MAX_PDF_TEXT_BYTES);
                if (data == null) {
                    say(tr("PDF juda katta (30 MB gacha bo'lsin).", "PDF \u0441\u043b\u0438\u0448\u043a\u043e\u043c \u0431\u043e\u043b\u044c\u0448\u043e\u0439 (\u0434\u043e 30 \u041c\u0411).", "The PDF is too big (up to 30 MB)."));
                    return;
                }
                AssistantDocs.RichResult rich = AssistantDocs.extractPdfRich(data);
                data = null;
                if (rich.encrypted) {
                    say(tr("Bu PDF parol bilan himoyalangan, ochib bo'lmadi.", "\u042d\u0442\u043e\u0442 PDF \u0437\u0430\u0449\u0438\u0449\u0451\u043d \u043f\u0430\u0440\u043e\u043b\u0435\u043c, \u043e\u0442\u043a\u0440\u044b\u0442\u044c \u043d\u0435 \u0443\u0434\u0430\u043b\u043e\u0441\u044c.", "This PDF is password-protected and cannot be opened."));
                    return;
                }
                AssistantPdfWord.Result conv = AssistantPdfWord.convert(rich);
                if (conv.textLines == 0 && conv.pictures == 0) {
                    say(tr("PDF dan matn ham, rasm ham chiqmadi. Bu PDF'ni o'qib bo'lmadi.",
                            "\u0418\u0437 PDF \u043d\u0435 \u0443\u0434\u0430\u043b\u043e\u0441\u044c \u0438\u0437\u0432\u043b\u0435\u0447\u044c \u043d\u0438 \u0442\u0435\u043a\u0441\u0442, \u043d\u0438 \u043a\u0430\u0440\u0442\u0438\u043d\u043a\u0438. \u041d\u0435 \u0443\u0434\u0430\u043b\u043e\u0441\u044c \u043f\u0440\u043e\u0447\u0438\u0442\u0430\u0442\u044c \u044d\u0442\u043e\u0442 PDF.",
                            "Neither text nor pictures could be read from this PDF."));
                    return;
                }
                File out = new File(newResultDir(), base + ".docx");
                try (FileOutputStream fo = new FileOutputStream(out)) {
                    fo.write(conv.docx);
                }
                ArrayList<File> files = new ArrayList<>();
                files.add(out);
                String note;
                if (conv.textLines == 0) {
                    note = tr("PDF'da matn yo'q: bu skaner (rasm). Sahifalar rasm bo'lib Word'ga qo'yildi, matn tanilmadi (tanish uchun alohida dastur kerak).",
                            "\u0412 PDF \u043d\u0435\u0442 \u0442\u0435\u043a\u0441\u0442\u0430: \u044d\u0442\u043e \u0441\u043a\u0430\u043d. \u0421\u0442\u0440\u0430\u043d\u0438\u0446\u044b \u0432\u0441\u0442\u0430\u0432\u043b\u0435\u043d\u044b \u0432 Word \u043a\u0430\u043a \u043a\u0430\u0440\u0442\u0438\u043d\u043a\u0438, \u0442\u0435\u043a\u0441\u0442 \u043d\u0435 \u0440\u0430\u0441\u043f\u043e\u0437\u043d\u0430\u043d (\u043d\u0443\u0436\u043d\u0430 \u043e\u0442\u0434\u0435\u043b\u044c\u043d\u0430\u044f \u043f\u0440\u043e\u0433\u0440\u0430\u043c\u043c\u0430 OCR).",
                            "The PDF has no text: it is a scan. Pages were placed in Word as pictures, the text is not recognised (this needs a separate OCR program).");
                } else {
                    note = tr("Matn, rasmlar (" + conv.pictures + " ta) va jadvallar (" + conv.tables + " ta) o'tdi. Jadvallar matn joylashuviga qarab aniqlanadi, murakkab PDF'larda tartib o'zgarishi mumkin.",
                            "\u0422\u0435\u043a\u0441\u0442, \u043a\u0430\u0440\u0442\u0438\u043d\u043a\u0438 (" + conv.pictures + ") \u0438 \u0442\u0430\u0431\u043b\u0438\u0446\u044b (" + conv.tables + ") \u043f\u0435\u0440\u0435\u043d\u0435\u0441\u0435\u043d\u044b. \u0422\u0430\u0431\u043b\u0438\u0446\u044b \u043e\u043f\u0440\u0435\u0434\u0435\u043b\u044f\u044e\u0442\u0441\u044f \u043f\u043e \u0440\u0430\u0441\u043f\u043e\u043b\u043e\u0436\u0435\u043d\u0438\u044e \u0442\u0435\u043a\u0441\u0442\u0430, \u0432 \u0441\u043b\u043e\u0436\u043d\u044b\u0445 PDF \u043f\u043e\u0440\u044f\u0434\u043e\u043a \u043c\u043e\u0436\u0435\u0442 \u043e\u0442\u043b\u0438\u0447\u0430\u0442\u044c\u0441\u044f.",
                            "Text, pictures (" + conv.pictures + ") and tables (" + conv.tables + ") were converted. Tables are guessed from how the text is lined up; in complex PDFs the order may differ.");
                }
                if (rich.skippedImages > 0) {
                    note += "\n" + tr(rich.skippedImages + " ta rasm o'tkazib yuborildi (formati qo'llanmaydi).",
                            rich.skippedImages + " \u043a\u0430\u0440\u0442\u0438\u043d\u043e\u043a \u043f\u0440\u043e\u043f\u0443\u0449\u0435\u043d\u043e (\u0444\u043e\u0440\u043c\u0430\u0442 \u043d\u0435 \u043f\u043e\u0434\u0434\u0435\u0440\u0436\u0438\u0432\u0430\u0435\u0442\u0441\u044f).",
                            rich.skippedImages + " pictures were skipped (unsupported format).");
                }
                sayResult(ready() + out.getName() + "\n" + rich.pages.size() + pagesWord() + sizeText(out.length()) + "\n" + note, files, MIME_DOCX);
            } catch (Throwable e) {
                say(tr("PDF Word qilinmadi.", "\u041d\u0435 \u0443\u0434\u0430\u043b\u043e\u0441\u044c \u043f\u0440\u0435\u0432\u0440\u0430\u0442\u0438\u0442\u044c PDF \u0432 Word.", "Could not convert the PDF to Word."));
            }
        }).start();
    }

    /* ---------------- 6. Word -> Excel ---------------- */

    private void wordToExcel(final Uri uri) {
        if (busy) {
            return;
        }
        busy = true;
        showStatus(tr("Word Excel qilinmoqda, kuting...", "Word \u043f\u0440\u0435\u0432\u0440\u0430\u0449\u0430\u0435\u0442\u0441\u044f \u0432 Excel, \u043f\u043e\u0434\u043e\u0436\u0434\u0438\u0442\u0435...", "Converting Word to Excel, please wait..."));
        final String base = baseName(uri);
        new Thread(() -> {
            try {
                List<List<String>> rows;
                try (InputStream in = openInput(uri)) {
                    rows = AssistantDocs.docxToRows(in);
                }
                if (rows.isEmpty()) {
                    say(tr("Hujjatda matn yoki jadval topilmadi (yoki bu .docx fayl emas).", "\u0412 \u0434\u043e\u043a\u0443\u043c\u0435\u043d\u0442\u0435 \u043d\u0435\u0442 \u0442\u0435\u043a\u0441\u0442\u0430 \u0438\u043b\u0438 \u0442\u0430\u0431\u043b\u0438\u0446 (\u0438\u043b\u0438 \u044d\u0442\u043e \u043d\u0435 \u0444\u0430\u0439\u043b .docx).", "No text or tables found (or this is not a .docx file)."));
                    return;
                }
                byte[] xlsx = AssistantDocs.writeXlsx(rows);
                File out = new File(newResultDir(), base + ".xlsx");
                try (FileOutputStream fo = new FileOutputStream(out)) {
                    fo.write(xlsx);
                }
                ArrayList<File> files = new ArrayList<>();
                files.add(out);
                sayResult(ready() + out.getName() + "\n" + rows.size() + rowsWord() + sizeText(out.length())
                        + "\n" + tr("Diqqat: jadvallar katakchalarga bo'linadi, oddiy matn esa har bir paragraf alohida qatorga tushadi. Rasm, shrift va rang saqlanmaydi.",
                        "\u0412\u043d\u0438\u043c\u0430\u043d\u0438\u0435: \u0442\u0430\u0431\u043b\u0438\u0446\u044b \u0440\u0430\u0441\u043a\u043b\u0430\u0434\u044b\u0432\u0430\u044e\u0442\u0441\u044f \u043f\u043e \u044f\u0447\u0435\u0439\u043a\u0430\u043c, \u0430 \u043e\u0431\u044b\u0447\u043d\u044b\u0439 \u0442\u0435\u043a\u0441\u0442 \u0438\u0434\u0451\u0442 \u043f\u043e \u043e\u0434\u043d\u043e\u043c\u0443 \u0430\u0431\u0437\u0430\u0446\u0443 \u0432 \u0441\u0442\u0440\u043e\u043a\u0443. \u041a\u0430\u0440\u0442\u0438\u043d\u043a\u0438, \u0448\u0440\u0438\u0444\u0442\u044b \u0438 \u0446\u0432\u0435\u0442\u0430 \u043d\u0435 \u0441\u043e\u0445\u0440\u0430\u043d\u044f\u044e\u0442\u0441\u044f.",
                        "Note: tables are split into cells and normal text goes one paragraph per row. Pictures, fonts and colors are not kept."),
                        files, MIME_XLSX);
            } catch (Throwable e) {
                say(tr("Word fayl Excel qilinmadi.", "\u041d\u0435 \u0443\u0434\u0430\u043b\u043e\u0441\u044c \u043f\u0440\u0435\u0432\u0440\u0430\u0442\u0438\u0442\u044c Word \u0432 Excel.", "Could not convert the Word file to Excel."));
            }
        }).start();
    }

    /* ---------------- 7. Excel -> Word ---------------- */

    private void excelToWord(final Uri uri) {
        if (busy) {
            return;
        }
        busy = true;
        showStatus(tr("Excel Word qilinmoqda, kuting...", "Excel \u043f\u0440\u0435\u0432\u0440\u0430\u0449\u0430\u0435\u0442\u0441\u044f \u0432 Word, \u043f\u043e\u0434\u043e\u0436\u0434\u0438\u0442\u0435...", "Converting Excel to Word, please wait..."));
        final String base = baseName(uri);
        new Thread(() -> {
            try {
                List<AssistantDocs.Sheet> sheets;
                try (InputStream in = openInput(uri)) {
                    sheets = AssistantDocs.readXlsx(in);
                }
                int rowCount = 0;
                boolean cut = false;
                for (AssistantDocs.Sheet s : sheets) {
                    rowCount += s.rows.size();
                    cut = cut || s.truncated;
                    for (List<String> r : s.rows) {
                        if (r.size() >= AssistantDocs.XLSX_MAX_COLS) {
                            cut = true;
                        }
                    }
                }
                if (rowCount == 0) {
                    say(tr("Jadvalda ma'lumot topilmadi (yoki bu .xlsx fayl emas; eski .xls ni avval .xlsx qilib saqlang).",
                            "\u0412 \u0442\u0430\u0431\u043b\u0438\u0446\u0435 \u043d\u0435\u0442 \u0434\u0430\u043d\u043d\u044b\u0445 (\u0438\u043b\u0438 \u044d\u0442\u043e \u043d\u0435 \u0444\u0430\u0439\u043b .xlsx; \u0441\u0442\u0430\u0440\u044b\u0439 .xls \u0441\u043d\u0430\u0447\u0430\u043b\u0430 \u0441\u043e\u0445\u0440\u0430\u043d\u0438\u0442\u0435 \u043a\u0430\u043a .xlsx).",
                            "No data found (or this is not an .xlsx file; save an old .xls as .xlsx first)."));
                    return;
                }
                byte[] docx = AssistantDocs.writeDocxSheets(sheets);
                File out = new File(newResultDir(), base + ".docx");
                try (FileOutputStream fo = new FileOutputStream(out)) {
                    fo.write(docx);
                }
                ArrayList<File> files = new ArrayList<>();
                files.add(out);
                sayResult(ready() + out.getName() + "\n" + rowCount + rowsWord() + sizeText(out.length())
                        + "\n" + tr("Diqqat: faqat qiymatlar o'tadi (formula, rang va diagrammalar o'tmaydi). Sanalar kun.oy.yil ko'rinishida yoziladi.",
                        "\u0412\u043d\u0438\u043c\u0430\u043d\u0438\u0435: \u043f\u0435\u0440\u0435\u043d\u043e\u0441\u044f\u0442\u0441\u044f \u0442\u043e\u043b\u044c\u043a\u043e \u0437\u043d\u0430\u0447\u0435\u043d\u0438\u044f (\u0444\u043e\u0440\u043c\u0443\u043b\u044b, \u0446\u0432\u0435\u0442\u0430 \u0438 \u0434\u0438\u0430\u0433\u0440\u0430\u043c\u043c\u044b \u043d\u0435 \u0441\u043e\u0445\u0440\u0430\u043d\u044f\u044e\u0442\u0441\u044f). \u0414\u0430\u0442\u044b \u043f\u0438\u0448\u0443\u0442\u0441\u044f \u043a\u0430\u043a \u0434\u0435\u043d\u044c.\u043c\u0435\u0441\u044f\u0446.\u0433\u043e\u0434.",
                        "Note: only values are converted (formulas, colors and charts are not kept). Dates are written as day.month.year.")
                        + (cut ? "\n" + tr("Katta jadval: har bir varaqdan birinchi " + AssistantDocs.XLSX_MAX_ROWS + " qator va " + AssistantDocs.XLSX_MAX_COLS + " ustun olindi.",
                        "\u0411\u043e\u043b\u044c\u0448\u0430\u044f \u0442\u0430\u0431\u043b\u0438\u0446\u0430: \u0438\u0437 \u043a\u0430\u0436\u0434\u043e\u0433\u043e \u043b\u0438\u0441\u0442\u0430 \u0432\u0437\u044f\u0442\u043e \u043f\u0435\u0440\u0432\u044b\u0435 " + AssistantDocs.XLSX_MAX_ROWS + " \u0441\u0442\u0440\u043e\u043a \u0438 " + AssistantDocs.XLSX_MAX_COLS + " \u0441\u0442\u043e\u043b\u0431\u0446\u043e\u0432.",
                        "Large sheet: the first " + AssistantDocs.XLSX_MAX_ROWS + " rows and " + AssistantDocs.XLSX_MAX_COLS + " columns of each sheet were used.") : ""),
                        files, MIME_DOCX);
            } catch (Throwable e) {
                say(tr("Excel fayl Word qilinmadi.", "\u041d\u0435 \u0443\u0434\u0430\u043b\u043e\u0441\u044c \u043f\u0440\u0435\u0432\u0440\u0430\u0442\u0438\u0442\u044c Excel \u0432 Word.", "Could not convert the Excel file to Word."));
            }
        }).start();
    }
}

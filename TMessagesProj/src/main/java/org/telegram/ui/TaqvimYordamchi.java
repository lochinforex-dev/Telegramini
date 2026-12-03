package org.telegram.ui;

import static org.telegram.messenger.AndroidUtilities.dp;

import android.app.Activity;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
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
import android.os.ParcelFileDescriptor;
import android.text.InputType;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.util.Xml;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import androidx.core.content.FileProvider;
import org.json.JSONArray;
import org.json.JSONObject;
import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.NotificationCenter;
import org.telegram.ui.ActionBar.BaseFragment;
import org.xmlpull.v1.XmlPullParser;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * "Fast yordamchi": a chat-like page inside Kundalik.
 * - Rasm -> PDF, PDF -> Rasm, PDF birlashtirish, Word (.docx) -> PDF: everything is done on the phone, no internet.
 * - Short text commands write to the same phone storage as Vazifalar / Qarzlar (and a small expenses list).
 * All code of the helper lives in this file.
 */
public class TaqvimYordamchi extends FrameLayout implements NotificationCenter.NotificationCenterDelegate {

    private static final int REQ_IMAGES = 7731;
    private static final int REQ_PDF_TO_IMAGES = 7732;
    private static final int REQ_MERGE = 7733;
    private static final int REQ_DOCX = 7734;

    private static final int MAX_IMAGES = 60;
    private static final int MAX_PDF_PAGES = 40;
    private static final int MAX_MERGE_PAGES = 200;
    private static final long MAX_INPUT_BYTES = 150L * 1024 * 1024;

    private final BaseFragment fragment;
    private final int textColor;
    private final int accent;
    private final int cardColor;

    private final LinearLayout chat;
    private final ScrollView scroll;
    private final EditText input;

    private int pendingRequest = 0;
    private volatile boolean busy = false;
    private View statusRow;

    public TaqvimYordamchi(BaseFragment fragment, Context context, int textColor, int accent, int cardColor) {
        super(context);
        this.fragment = fragment;
        this.textColor = textColor;
        this.accent = accent;
        this.cardColor = cardColor;

        LinearLayout column = new LinearLayout(context);
        column.setOrientation(LinearLayout.VERTICAL);
        addView(column, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        scroll = new ScrollView(context);
        scroll.setVerticalScrollBarEnabled(false);
        chat = new LinearLayout(context);
        chat.setOrientation(LinearLayout.VERTICAL);
        chat.setPadding(dp(12), dp(8), dp(12), dp(8));
        scroll.addView(chat, new ScrollView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        column.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // quick buttons
        HorizontalScrollView chipsScroll = new HorizontalScrollView(context);
        chipsScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout chips = new LinearLayout(context);
        chips.setOrientation(LinearLayout.HORIZONTAL);
        chips.setPadding(dp(10), dp(6), dp(10), dp(6));
        chipsScroll.addView(chips, new HorizontalScrollView.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        addChip(chips, tr("Rasm \u2192 PDF", "\u0424\u043e\u0442\u043e \u2192 PDF", "Image \u2192 PDF"), () -> startPick(REQ_IMAGES));
        addChip(chips, tr("PDF \u2192 Rasm", "PDF \u2192 \u0424\u043e\u0442\u043e", "PDF \u2192 Image"), () -> startPick(REQ_PDF_TO_IMAGES));
        addChip(chips, tr("PDF birlashtirish", "\u041e\u0431\u044a\u0435\u0434\u0438\u043d\u0438\u0442\u044c PDF", "Merge PDF"), () -> startPick(REQ_MERGE));
        addChip(chips, "Word \u2192 PDF", () -> startPick(REQ_DOCX));
        addChip(chips, tr("Vazifalar", "\u0417\u0430\u0434\u0430\u0447\u0438", "Tasks"), () -> runText(tr("vazifalar", "\u0437\u0430\u0434\u0430\u0447\u0438", "tasks")));
        addChip(chips, tr("Qarzlar", "\u0414\u043e\u043b\u0433\u0438", "Debts"), () -> runText(tr("qarzlar", "\u0434\u043e\u043b\u0433\u0438", "debts")));
        addChip(chips, tr("Xarajatlar", "\u0420\u0430\u0441\u0445\u043e\u0434\u044b", "Expenses"), () -> runText(tr("xarajatlar", "\u0440\u0430\u0441\u0445\u043e\u0434\u044b", "expenses")));
        column.addView(chipsScroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // input row
        LinearLayout inputRow = new LinearLayout(context);
        inputRow.setOrientation(LinearLayout.HORIZONTAL);
        inputRow.setGravity(Gravity.CENTER_VERTICAL);
        inputRow.setPadding(dp(10), dp(4), dp(10), dp(10));

        input = new EditText(context);
        input.setHint(tr("Yozing: vazifa, qarz, xarajat...", "\u041f\u0438\u0448\u0438\u0442\u0435: \u0437\u0430\u0434\u0430\u0447\u0430, \u0434\u043e\u043b\u0433, \u0440\u0430\u0441\u0445\u043e\u0434...", "Type: task, debt, expense..."));
        input.setHintTextColor(withAlpha(textColor, 0x80));
        input.setTextColor(textColor);
        input.setTextSize(15);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        input.setMaxLines(4);
        input.setPadding(dp(16), dp(10), dp(16), dp(10));
        GradientDrawable inputBg = new GradientDrawable();
        inputBg.setCornerRadius(dp(22));
        inputBg.setColor(cardColor);
        input.setBackground(inputBg);
        inputRow.addView(input, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView send = new TextView(context);
        send.setText(tr("Yuborish", "\u041e\u0442\u043f\u0440\u0430\u0432\u0438\u0442\u044c", "Send"));
        send.setTextColor(Color.WHITE);
        send.setTextSize(14);
        send.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        send.setGravity(Gravity.CENTER);
        send.setPadding(dp(16), dp(11), dp(16), dp(11));
        GradientDrawable sendBg = new GradientDrawable();
        sendBg.setCornerRadius(dp(22));
        sendBg.setColor(accent);
        send.setBackground(sendBg);
        send.setOnClickListener(v -> onSend());
        LinearLayout.LayoutParams sendLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sendLp.leftMargin = dp(8);
        inputRow.addView(send, sendLp);
        column.addView(inputRow, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        addMessage(tr("Salom! Men FastMessenger Helperman. Hammasi telefoningizning o'zida, internetsiz ishlaydi.", "\u041f\u0440\u0438\u0432\u0435\u0442! \u042f FastMessenger Helper. \u0412\u0441\u0451 \u0440\u0430\u0431\u043e\u0442\u0430\u0435\u0442 \u043d\u0430 \u0432\u0430\u0448\u0435\u043c \u0442\u0435\u043b\u0435\u0444\u043e\u043d\u0435, \u0431\u0435\u0437 \u0438\u043d\u0442\u0435\u0440\u043d\u0435\u0442\u0430.", "Hi! I'm FastMessenger Helper. Everything works on your phone, no internet needed.")
                + "\n\n"
                + tr("Pastdagi tugmalardan birini tanlang, yoki yozing:", "\u0412\u044b\u0431\u0435\u0440\u0438\u0442\u0435 \u043a\u043d\u043e\u043f\u043a\u0443 \u0432\u043d\u0438\u0437\u0443 \u0438\u043b\u0438 \u043d\u0430\u043f\u0438\u0448\u0438\u0442\u0435:", "Pick a button below, or type:")
                + "\n\u2022 " + tr("vazifa Dori ichish", "\u0437\u0430\u0434\u0430\u0447\u0430 \u0412\u044b\u043f\u0438\u0442\u044c \u043b\u0435\u043a\u0430\u0440\u0441\u0442\u0432\u043e", "task Buy bread")
                + "\n\u2022 " + tr("qarz Ali 50000  (Ali menga qarz)", "\u0434\u043e\u043b\u0433 \u0410\u043b\u0438 50000  (\u0410\u043b\u0438 \u0434\u043e\u043b\u0436\u0435\u043d \u043c\u043d\u0435)", "debt Ali 50000  (Ali owes me)")
                + "\n\u2022 " + tr("qarz Ali 50000 men  (men Aliga qarzdorman)", "\u0434\u043e\u043b\u0433 \u0410\u043b\u0438 50000 \u044f  (\u044f \u0434\u043e\u043b\u0436\u0435\u043d \u0410\u043b\u0438)", "debt Ali 50000 me  (I owe Ali)")
                + "\n\u2022 " + tr("xarajat 25000 non", "\u0440\u0430\u0441\u0445\u043e\u0434 25000 \u0445\u043b\u0435\u0431", "expense 25000 bread")
                + "\n\u2022 " + tr("yordam", "\u043f\u043e\u043c\u043e\u0449\u044c", "help"), false, null, null);
    }


    /* ---------------- language (uz / ru / en) ---------------- */

    private static int langIdx() {
        try {
            String l = org.telegram.messenger.LocaleController.getInstance().getCurrentLocale().getLanguage();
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

    private static String cur() {
        return tr("so'm", "\u0441\u0443\u043c", "UZS");
    }

    private static String ready() {
        return tr("Tayyor: ", "\u0413\u043e\u0442\u043e\u0432\u043e: ", "Done: ");
    }

    private static String pagesWord() {
        return tr(" sahifa, ", " \u0441\u0442\u0440., ", " pages, ");
    }

    private static boolean isThousand(String w) {
        return w.equals("ming") || w.equals("thousand") || w.equals("\u0442\u044b\u0441") || w.equals("\u0442\u044b\u0441\u044f\u0447") || w.equals("\u0442\u044b\u0441\u044f\u0447\u0438") || w.equals("\u0442\u044b\u0441\u044f\u0447\u0430");
    }

    private static boolean isMillion(String w) {
        return w.equals("mln") || w.equals("million") || w.equals("\u043c\u043b\u043d") || w.equals("\u043c\u0438\u043b\u043b\u0438\u043e\u043d") || w.equals("\u043c\u0438\u043b\u043b\u0438\u043e\u043d\u0430") || w.equals("\u043c\u0438\u043b\u043b\u0438\u043e\u043d\u043e\u0432");
    }

    private static boolean isDollar(String w) {
        return w.equals("$") || w.equals("usd") || w.equals("dollar") || w.equals("dollars") || w.equals("\u0434\u043e\u043b\u043b\u0430\u0440") || w.equals("\u0434\u043e\u043b\u043b\u0430\u0440\u043e\u0432") || w.equals("\u0434\u043e\u043b\u043b");
    }

    private static boolean isMe(String w) {
        return w.equals("men") || w.equals("qarzdorman") || w.equals("oldim") || w.equals("me") || w.equals("i") || w.equals("owe")
                || w.equals("\u044f") || w.equals("\u0434\u043e\u043b\u0436\u0435\u043d") || w.equals("\u043c\u043d\u0435");
    }

    private static String canon(String cmd) {
        switch (cmd) {
            case "vazifa": case "task": case "todo": case "\u0437\u0430\u0434\u0430\u0447\u0430": case "\u0434\u0435\u043b\u043e":
                return "task";
            case "vazifalar": case "tasks": case "\u0437\u0430\u0434\u0430\u0447\u0438": case "\u0434\u0435\u043b\u0430":
                return "tasks";
            case "qarz": case "debt": case "\u0434\u043e\u043b\u0433":
                return "debt";
            case "qarzlar": case "debts": case "\u0434\u043e\u043b\u0433\u0438":
                return "debts";
            case "xarajat": case "expense": case "\u0440\u0430\u0441\u0445\u043e\u0434": case "\u0442\u0440\u0430\u0442\u0430":
                return "exp";
            case "xarajatlar": case "expenses": case "\u0440\u0430\u0441\u0445\u043e\u0434\u044b": case "\u0442\u0440\u0430\u0442\u044b":
                return "exps";
            default:
                return "help";
        }
    }

    /* ---------------- lifecycle ---------------- */

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        NotificationCenter.getGlobalInstance().addObserver(this, NotificationCenter.onActivityResultReceived);
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        NotificationCenter.getGlobalInstance().removeObserver(this, NotificationCenter.onActivityResultReceived);
    }

    @Override
    public void didReceivedNotification(int id, int account, Object... args) {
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
                imagesToPdf(uris);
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
            default:
                break;
        }
    }

    /* ---------------- small UI helpers ---------------- */

    private static int withAlpha(int color, int alpha) {
        return (color & 0x00FFFFFF) | (alpha << 24);
    }

    private void addChip(LinearLayout parent, String label, Runnable action) {
        TextView chip = new TextView(getContext());
        chip.setText(label);
        chip.setTextSize(13);
        chip.setTextColor(accent);
        chip.setGravity(Gravity.CENTER);
        chip.setPadding(dp(14), dp(8), dp(14), dp(8));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(18));
        bg.setStroke(dp(1), accent);
        bg.setColor(Color.TRANSPARENT);
        chip.setBackground(bg);
        chip.setOnClickListener(v -> action.run());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = dp(8);
        parent.addView(chip, lp);
    }

    private View addMessage(String text, boolean mine, String actionLabel, Runnable action) {
        Context ctx = getContext();
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setGravity(mine ? Gravity.END : Gravity.START);

        TextView bubble = new TextView(ctx);
        bubble.setText(text);
        bubble.setTextSize(15);
        bubble.setTextColor(mine ? Color.WHITE : textColor);
        bubble.setPadding(dp(14), dp(10), dp(14), dp(10));
        bubble.setMaxWidth((int) (AndroidUtilities.displaySize.x * 0.82f));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(18));
        bg.setColor(mine ? accent : cardColor);
        bubble.setBackground(bg);
        row.addView(bubble, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        if (action != null && actionLabel != null) {
            TextView btn = new TextView(ctx);
            btn.setText(actionLabel);
            btn.setTextSize(14);
            btn.setTextColor(Color.WHITE);
            btn.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
            btn.setPadding(dp(16), dp(9), dp(16), dp(9));
            GradientDrawable bbg = new GradientDrawable();
            bbg.setCornerRadius(dp(16));
            bbg.setColor(accent);
            btn.setBackground(bbg);
            btn.setOnClickListener(v -> action.run());
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            blp.topMargin = dp(6);
            row.addView(btn, blp);
        }

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(8);
        chat.addView(row, lp);
        scroll.post(() -> scroll.fullScroll(View.FOCUS_DOWN));
        return row;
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

    private void sayWithShare(String text, ArrayList<File> files, String mime) {
        AndroidUtilities.runOnUIThread(() -> {
            clearStatus();
            addMessage(text, false, tr("Ulashish / saqlash", "\u041f\u043e\u0434\u0435\u043b\u0438\u0442\u044c\u0441\u044f / \u0441\u043e\u0445\u0440\u0430\u043d\u0438\u0442\u044c", "Share / save"), () -> shareFiles(files, mime));
            busy = false;
        });
    }

    /* ---------------- text commands ---------------- */

    private void runText(String s) {
        addMessage(s, true, null, null);
        handleCommand(s);
    }

    private void onSend() {
        String s = input.getText().toString().trim();
        if (s.isEmpty()) {
            return;
        }
        input.setText("");
        addMessage(s, true, null, null);
        handleCommand(s);
    }

    private void handleCommand(String s) {
        String low = s.toLowerCase(Locale.ROOT);
        int sp = low.indexOf(' ');
        String cmd = sp < 0 ? low : low.substring(0, sp);
        String rest = sp < 0 ? "" : s.substring(sp + 1).trim();
        switch (canon(cmd)) {
            case "task":
                if (rest.isEmpty()) {
                    addMessage(tr("Vazifa matnini yozing. Masalan: vazifa Dori ichish", "\u041d\u0430\u043f\u0438\u0448\u0438\u0442\u0435 \u0442\u0435\u043a\u0441\u0442 \u0437\u0430\u0434\u0430\u0447\u0438. \u041d\u0430\u043f\u0440\u0438\u043c\u0435\u0440: \u0437\u0430\u0434\u0430\u0447\u0430 \u0412\u044b\u043f\u0438\u0442\u044c \u043b\u0435\u043a\u0430\u0440\u0441\u0442\u0432\u043e", "Write the task text. For example: task Buy bread"), false, null, null);
                } else {
                    addMessage(addTask(rest), false, null, null);
                }
                break;
            case "tasks":
                addMessage(listTasks(), false, null, null);
                break;
            case "debt":
                if (rest.isEmpty()) {
                    addMessage(tr("Masalan: qarz Ali 50000  (Ali menga qarz)\nyoki: qarz Ali 50000 men  (men Aliga qarzdorman)\n$ yoki usd yozsangiz dollar bo'ladi.", "\u041d\u0430\u043f\u0440\u0438\u043c\u0435\u0440: \u0434\u043e\u043b\u0433 \u0410\u043b\u0438 50000  (\u0410\u043b\u0438 \u0434\u043e\u043b\u0436\u0435\u043d \u043c\u043d\u0435)\n\u0438\u043b\u0438: \u0434\u043e\u043b\u0433 \u0410\u043b\u0438 50000 \u044f  (\u044f \u0434\u043e\u043b\u0436\u0435\u043d \u0410\u043b\u0438)\n\u0415\u0441\u043b\u0438 \u0434\u043e\u0431\u0430\u0432\u0438\u0442\u044c $ \u0438\u043b\u0438 usd, \u0441\u0443\u043c\u043c\u0430 \u0431\u0443\u0434\u0435\u0442 \u0432 \u0434\u043e\u043b\u043b\u0430\u0440\u0430\u0445.", "For example: debt Ali 50000  (Ali owes me)\nor: debt Ali 50000 me  (I owe Ali)\nAdd $ or usd for dollars."), false, null, null);
                } else {
                    addMessage(addDebt(rest), false, null, null);
                }
                break;
            case "debts":
                addMessage(listDebts(), false, null, null);
                break;
            case "exp":
                if (rest.isEmpty()) {
                    addMessage(tr("Masalan: xarajat 25000 non", "\u041d\u0430\u043f\u0440\u0438\u043c\u0435\u0440: \u0440\u0430\u0441\u0445\u043e\u0434 25000 \u0445\u043b\u0435\u0431", "For example: expense 25000 bread"), false, null, null);
                } else {
                    addMessage(addExpense(rest), false, null, null);
                }
                break;
            case "exps":
                addMessage(listExpenses(), false, null, null);
                break;
            default:
                addMessage(tr("Buyruqlar:\n\u2022 vazifa <matn>\n\u2022 qarz <ism> <summa> [men] [$]\n\u2022 xarajat <summa> <izoh>\n\u2022 vazifalar, qarzlar, xarajatlar: ro'yxat\n\nPDF ishlari uchun pastdagi tugmalardan foydalaning.", "\u041a\u043e\u043c\u0430\u043d\u0434\u044b:\n\u2022 \u0437\u0430\u0434\u0430\u0447\u0430 <\u0442\u0435\u043a\u0441\u0442>\n\u2022 \u0434\u043e\u043b\u0433 <\u0438\u043c\u044f> <\u0441\u0443\u043c\u043c\u0430> [\u044f] [$]\n\u2022 \u0440\u0430\u0441\u0445\u043e\u0434 <\u0441\u0443\u043c\u043c\u0430> <\u0437\u0430\u043c\u0435\u0442\u043a\u0430>\n\u2022 \u0437\u0430\u0434\u0430\u0447\u0438, \u0434\u043e\u043b\u0433\u0438, \u0440\u0430\u0441\u0445\u043e\u0434\u044b: \u0441\u043f\u0438\u0441\u043a\u0438\n\n\u0414\u043b\u044f \u0440\u0430\u0431\u043e\u0442\u044b \u0441 PDF \u0438\u0441\u043f\u043e\u043b\u044c\u0437\u0443\u0439\u0442\u0435 \u043a\u043d\u043e\u043f\u043a\u0438 \u0432\u043d\u0438\u0437\u0443.", "Commands:\n\u2022 task <text>\n\u2022 debt <name> <amount> [me] [$]\n\u2022 expense <amount> <note>\n\u2022 tasks, debts, expenses: lists\n\nFor PDF work, use the buttons below."), false, null, null);
                break;
        }
    }

    private static int todayKey() {
        Calendar c = Calendar.getInstance();
        return c.get(Calendar.YEAR) * 10000 + (c.get(Calendar.MONTH) + 1) * 100 + c.get(Calendar.DAY_OF_MONTH);
    }

    private static String grouped(long value) {
        return String.format(Locale.US, "%,d", value).replace(',', ' ');
    }

    /** Parses numbers such as 50000, 50.000, 50k, 2mln. Returns -1 when it is not a number. */
    private static long numberOf(String token) {
        try {
            String s = token.toLowerCase(Locale.ROOT).replace("$", "").replace("_", "").replace(",", "");
            long mult = 1;
            if (s.endsWith("mln")) {
                mult = 1000000L;
                s = s.substring(0, s.length() - 3);
            } else if (s.endsWith("k")) {
                mult = 1000L;
                s = s.substring(0, s.length() - 1);
            } else if (s.endsWith("m")) {
                mult = 1000000L;
                s = s.substring(0, s.length() - 1);
            }
            if (s.isEmpty()) {
                return -1;
            }
            if (s.matches("\\d{1,3}(\\.\\d{3})+")) {
                s = s.replace(".", "");
            }
            if (!s.matches("\\d+(\\.\\d+)?")) {
                return -1;
            }
            return Math.round(Double.parseDouble(s) * mult);
        } catch (Exception e) {
            return -1;
        }
    }

    private String addTask(String text) {
        try {
            SharedPreferences p = getContext().getSharedPreferences("taqvim_daily", Context.MODE_PRIVATE);
            JSONArray array = new JSONArray(p.getString("tasks", "[]"));
            if (array.length() >= 100) {
                return tr("Vazifalar to'lgan (eng ko'pi 100 ta). Avval ba'zilarini o'chiring.", "\u0421\u043f\u0438\u0441\u043e\u043a \u0437\u0430\u0434\u0430\u0447 \u0437\u0430\u043f\u043e\u043b\u043d\u0435\u043d (\u043c\u0430\u043a\u0441\u0438\u043c\u0443\u043c 100). \u0421\u043d\u0430\u0447\u0430\u043b\u0430 \u0443\u0434\u0430\u043b\u0438\u0442\u0435 \u043d\u0435\u043a\u043e\u0442\u043e\u0440\u044b\u0435.", "Task list is full (max 100). Delete some first.");
            }
            if (text.length() > 120) {
                text = text.substring(0, 120);
            }
            JSONObject o = new JSONObject();
            o.put("id", String.valueOf(System.nanoTime()));
            o.put("text", text);
            o.put("created", todayKey());
            array.put(o);
            p.edit().putString("tasks", array.toString()).apply();
            return tr("Vazifa qo'shildi: ", "\u0417\u0430\u0434\u0430\u0447\u0430 \u0434\u043e\u0431\u0430\u0432\u043b\u0435\u043d\u0430: ", "Task added: ") + text + "\n" + tr("Uni Kundalik \u2192 Vazifalar bo'limida ko'rasiz.", "\u0415\u0451 \u043c\u043e\u0436\u043d\u043e \u0443\u0432\u0438\u0434\u0435\u0442\u044c \u0432 \u0440\u0430\u0437\u0434\u0435\u043b\u0435 \u0414\u043d\u0435\u0432\u043d\u0438\u043a \u2192 \u0417\u0430\u0434\u0430\u0447\u0438.", "You can see it in Kundalik \u2192 Vazifalar (tasks).");
        } catch (Exception e) {
            return tr("Vazifa saqlanmadi, qayta urinib ko'ring.", "\u0417\u0430\u0434\u0430\u0447\u0430 \u043d\u0435 \u0441\u043e\u0445\u0440\u0430\u043d\u0435\u043d\u0430, \u043f\u043e\u043f\u0440\u043e\u0431\u0443\u0439\u0442\u0435 \u0435\u0449\u0451 \u0440\u0430\u0437.", "Task was not saved, please try again.");
        }
    }

    private String listTasks() {
        try {
            SharedPreferences p = getContext().getSharedPreferences("taqvim_daily", Context.MODE_PRIVATE);
            JSONArray array = new JSONArray(p.getString("tasks", "[]"));
            if (array.length() == 0) {
                return tr("Hali vazifa yo'q. Masalan yozing: vazifa Dori ichish", "\u0417\u0430\u0434\u0430\u0447 \u043f\u043e\u043a\u0430 \u043d\u0435\u0442. \u041d\u0430\u043f\u0440\u0438\u043c\u0435\u0440: \u0437\u0430\u0434\u0430\u0447\u0430 \u0412\u044b\u043f\u0438\u0442\u044c \u043b\u0435\u043a\u0430\u0440\u0441\u0442\u0432\u043e", "No tasks yet. For example: task Buy bread");
            }
            JSONObject marks = new JSONObject(p.getString("marks", "{}"));
            JSONObject today = marks.optJSONObject(String.valueOf(todayKey()));
            StringBuilder sb = new StringBuilder(tr("Vazifalar:", "\u0417\u0430\u0434\u0430\u0447\u0438:", "Tasks:") + "\n");
            int shown = Math.min(array.length(), 20);
            for (int i = 0; i < shown; i++) {
                JSONObject o = array.getJSONObject(i);
                int mark = today == null ? 0 : today.optInt(o.optString("id"), 0);
                sb.append(mark == 1 ? "\u2705 " : "\u2B1C ").append(o.optString("text")).append('\n');
            }
            if (array.length() > shown) {
                sb.append(tr("... va yana ", "... \u0438 \u0435\u0449\u0451 ", "... and ")).append(array.length() - shown).append(tr(" ta", "", " more"));
            }
            return sb.toString().trim();
        } catch (Exception e) {
            return tr("Vazifalarni o'qib bo'lmadi.", "\u041d\u0435 \u0443\u0434\u0430\u043b\u043e\u0441\u044c \u043f\u0440\u043e\u0447\u0438\u0442\u0430\u0442\u044c \u0437\u0430\u0434\u0430\u0447\u0438.", "Could not read tasks.");
        }
    }

    private String addDebt(String rest) {
        String[] tok = rest.split("\\s+");
        int numIndex = -1;
        long amount = -1;
        for (int i = 0; i < tok.length; i++) {
            long n = numberOf(tok[i]);
            if (n > 0) {
                numIndex = i;
                amount = n;
                break;
            }
        }
        if (numIndex <= 0 || amount <= 0) {
            return tr("Ism va summani yozing. Masalan: qarz Ali 50000", "\u041d\u0430\u043f\u0438\u0448\u0438\u0442\u0435 \u0438\u043c\u044f \u0438 \u0441\u0443\u043c\u043c\u0443. \u041d\u0430\u043f\u0440\u0438\u043c\u0435\u0440: \u0434\u043e\u043b\u0433 \u0410\u043b\u0438 50000", "Write a name and an amount. For example: debt Ali 50000");
        }
        StringBuilder who = new StringBuilder();
        for (int i = 0; i < numIndex; i++) {
            if (who.length() > 0) {
                who.append(' ');
            }
            who.append(tok[i]);
        }
        String cur = tok[numIndex].contains("$") ? "USD" : "UZS";
        int dir = 1;
        for (int i = numIndex + 1; i < tok.length; i++) {
            String w = tok[i].toLowerCase(Locale.ROOT);
            if (isThousand(w)) {
                amount *= 1000L;
            } else if (isMillion(w)) {
                amount *= 1000000L;
            } else if (isDollar(w)) {
                cur = "USD";
            } else if (isMe(w)) {
                dir = -1;
            }
        }
        if (amount > 999999999999L) {
            return tr("Summa juda katta.", "\u0421\u0443\u043c\u043c\u0430 \u0441\u043b\u0438\u0448\u043a\u043e\u043c \u0431\u043e\u043b\u044c\u0448\u0430\u044f.", "The amount is too large.");
        }
        String name = who.toString();
        if (name.length() > 60) {
            name = name.substring(0, 60);
        }
        try {
            SharedPreferences p = getContext().getSharedPreferences("taqvim_debts", Context.MODE_PRIVATE);
            JSONArray array = new JSONArray(p.getString("list", "[]"));
            if (array.length() >= 300) {
                return tr("Qarzlar to'lgan (eng ko'pi 300 ta).", "\u0421\u043f\u0438\u0441\u043e\u043a \u0434\u043e\u043b\u0433\u043e\u0432 \u0437\u0430\u043f\u043e\u043b\u043d\u0435\u043d (\u043c\u0430\u043a\u0441\u0438\u043c\u0443\u043c 300).", "Debt list is full (max 300).");
            }
            JSONObject o = new JSONObject();
            o.put("id", String.valueOf(System.nanoTime()));
            o.put("who", name);
            o.put("amount", amount);
            o.put("cur", cur);
            o.put("dir", dir);
            o.put("due", 0);
            o.put("paid", false);
            array.put(o);
            p.edit().putString("list", array.toString()).apply();
            String sum = "USD".equals(cur) ? "$" + grouped(amount) : grouped(amount) + " " + cur();
            String head = dir > 0
                    ? tr(name + " sizga qarz: ", name + " \u0434\u043e\u043b\u0436\u0435\u043d \u0432\u0430\u043c: ", name + " owes you: ")
                    : tr("Siz " + name + "ga qarzdorsiz: ", "\u0412\u044b \u0434\u043e\u043b\u0436\u043d\u044b " + name + ": ", "You owe " + name + ": ");
            return head + sum + "\n"
                    + tr("Muddatni Kundalik \u2192 Qarzlar bo'limida qo'yishingiz mumkin.", "\u0421\u0440\u043e\u043a \u043c\u043e\u0436\u043d\u043e \u0437\u0430\u0434\u0430\u0442\u044c \u0432 \u0440\u0430\u0437\u0434\u0435\u043b\u0435 \u0414\u043d\u0435\u0432\u043d\u0438\u043a \u2192 \u0414\u043e\u043b\u0433\u0438.", "You can set a due date in Kundalik \u2192 Qarzlar (debts).");
        } catch (Exception e) {
            return tr("Qarz saqlanmadi, qayta urinib ko'ring.", "\u0414\u043e\u043b\u0433 \u043d\u0435 \u0441\u043e\u0445\u0440\u0430\u043d\u0451\u043d, \u043f\u043e\u043f\u0440\u043e\u0431\u0443\u0439\u0442\u0435 \u0435\u0449\u0451 \u0440\u0430\u0437.", "Debt was not saved, please try again.");
        }
    }

    private String listDebts() {
        try {
            SharedPreferences p = getContext().getSharedPreferences("taqvim_debts", Context.MODE_PRIVATE);
            JSONArray array = new JSONArray(p.getString("list", "[]"));
            StringBuilder sb = new StringBuilder();
            long owedToMe = 0;
            long iOwe = 0;
            int count = 0;
            for (int i = 0; i < array.length(); i++) {
                JSONObject o = array.getJSONObject(i);
                if (o.optBoolean("paid", false)) {
                    continue;
                }
                count++;
                boolean usd = "USD".equals(o.optString("cur", "UZS"));
                long amount = o.optLong("amount", 0);
                int dir = o.optInt("dir", 1) >= 0 ? 1 : -1;
                if (!usd) {
                    if (dir > 0) {
                        owedToMe += amount;
                    } else {
                        iOwe += amount;
                    }
                }
                if (count <= 15) {
                    sb.append(dir > 0 ? "\u2B06 " : "\u2B07 ").append(o.optString("who")).append(": ")
                            .append(usd ? "$" + grouped(amount) : grouped(amount) + " " + cur()).append('\n');
                }
            }
            if (count == 0) {
                return tr("To'lanmagan qarz yo'q.", "\u041d\u0435\u043e\u043f\u043b\u0430\u0447\u0435\u043d\u043d\u044b\u0445 \u0434\u043e\u043b\u0433\u043e\u0432 \u043d\u0435\u0442.", "No unpaid debts.");
            }
            String head = tr("Qarzlar (\u2b06 menga, \u2b07 men):", "\u0414\u043e\u043b\u0433\u0438 (\u2b06 \u043c\u043d\u0435, \u2b07 \u044f):", "Debts (\u2b06 owed to me, \u2b07 I owe):") + "\n";
            String tail = "\n" + tr("Jami so'mda: menga ", "\u0418\u0442\u043e\u0433\u043e \u0432 \u0441\u0443\u043c\u0430\u0445: \u043c\u043d\u0435 ", "Total in UZS: owed to me ") + grouped(owedToMe) + tr(", men ", ", \u044f ", ", I owe ") + grouped(iOwe);
            return head + sb.toString().trim() + (count > 15 ? "\n" + tr("... va yana ", "... \u0438 \u0435\u0449\u0451 ", "... and ") + (count - 15) + tr(" ta", "", " more") : "") + tail;
        } catch (Exception e) {
            return tr("Qarzlarni o'qib bo'lmadi.", "\u041d\u0435 \u0443\u0434\u0430\u043b\u043e\u0441\u044c \u043f\u0440\u043e\u0447\u0438\u0442\u0430\u0442\u044c \u0434\u043e\u043b\u0433\u0438.", "Could not read debts.");
        }
    }

    private String addExpense(String rest) {
        String[] tok = rest.split("\\s+");
        int numIndex = -1;
        long amount = -1;
        for (int i = 0; i < tok.length; i++) {
            long n = numberOf(tok[i]);
            if (n > 0) {
                numIndex = i;
                amount = n;
                break;
            }
        }
        if (numIndex < 0 || amount <= 0) {
            return tr("Summani yozing. Masalan: xarajat 25000 non", "\u041d\u0430\u043f\u0438\u0448\u0438\u0442\u0435 \u0441\u0443\u043c\u043c\u0443. \u041d\u0430\u043f\u0440\u0438\u043c\u0435\u0440: \u0440\u0430\u0441\u0445\u043e\u0434 25000 \u0445\u043b\u0435\u0431", "Write an amount. For example: expense 25000 bread");
        }
        StringBuilder note = new StringBuilder();
        for (int i = 0; i < tok.length; i++) {
            if (i == numIndex) {
                continue;
            }
            String w = tok[i].toLowerCase(Locale.ROOT);
            if (i == numIndex + 1 && isThousand(w)) {
                amount *= 1000L;
                continue;
            }
            if (i == numIndex + 1 && isMillion(w)) {
                amount *= 1000000L;
                continue;
            }
            if (note.length() > 0) {
                note.append(' ');
            }
            note.append(tok[i]);
        }
        try {
            SharedPreferences p = getContext().getSharedPreferences("taqvim_yordamchi", Context.MODE_PRIVATE);
            JSONArray array = new JSONArray(p.getString("exp", "[]"));
            JSONArray trimmed = array;
            if (array.length() >= 2000) {
                trimmed = new JSONArray();
                for (int i = array.length() - 1500; i < array.length(); i++) {
                    trimmed.put(array.get(i));
                }
            }
            JSONObject o = new JSONObject();
            o.put("t", System.currentTimeMillis());
            o.put("a", amount);
            String n = note.toString();
            o.put("n", n.length() > 60 ? n.substring(0, 60) : n);
            trimmed.put(o);
            p.edit().putString("exp", trimmed.toString()).apply();
            return tr("Xarajat yozildi: ", "\u0420\u0430\u0441\u0445\u043e\u0434 \u0437\u0430\u043f\u0438\u0441\u0430\u043d: ", "Expense saved: ") + grouped(amount) + " " + cur() + (n.isEmpty() ? "" : " (" + n + ")");
        } catch (Exception e) {
            return tr("Xarajat saqlanmadi, qayta urinib ko'ring.", "\u0420\u0430\u0441\u0445\u043e\u0434 \u043d\u0435 \u0441\u043e\u0445\u0440\u0430\u043d\u0451\u043d, \u043f\u043e\u043f\u0440\u043e\u0431\u0443\u0439\u0442\u0435 \u0435\u0449\u0451 \u0440\u0430\u0437.", "Expense was not saved, please try again.");
        }
    }

    private String listExpenses() {
        try {
            SharedPreferences p = getContext().getSharedPreferences("taqvim_yordamchi", Context.MODE_PRIVATE);
            JSONArray array = new JSONArray(p.getString("exp", "[]"));
            if (array.length() == 0) {
                return tr("Hali xarajat yo'q. Masalan yozing: xarajat 25000 non", "\u0420\u0430\u0441\u0445\u043e\u0434\u043e\u0432 \u043f\u043e\u043a\u0430 \u043d\u0435\u0442. \u041d\u0430\u043f\u0440\u0438\u043c\u0435\u0440: \u0440\u0430\u0441\u0445\u043e\u0434 25000 \u0445\u043b\u0435\u0431", "No expenses yet. For example: expense 25000 bread");
            }
            Calendar now = Calendar.getInstance();
            Calendar startDay = (Calendar) now.clone();
            startDay.set(Calendar.HOUR_OF_DAY, 0);
            startDay.set(Calendar.MINUTE, 0);
            startDay.set(Calendar.SECOND, 0);
            startDay.set(Calendar.MILLISECOND, 0);
            Calendar startMonth = (Calendar) startDay.clone();
            startMonth.set(Calendar.DAY_OF_MONTH, 1);
            long today = 0;
            long month = 0;
            for (int i = 0; i < array.length(); i++) {
                JSONObject o = array.getJSONObject(i);
                long t = o.optLong("t", 0);
                long a = o.optLong("a", 0);
                if (t >= startMonth.getTimeInMillis()) {
                    month += a;
                }
                if (t >= startDay.getTimeInMillis()) {
                    today += a;
                }
            }
            StringBuilder sb = new StringBuilder();
            sb.append(tr("Bugun: ", "\u0421\u0435\u0433\u043e\u0434\u043d\u044f: ", "Today: ")).append(grouped(today)).append(" ").append(cur()).append("\n");
            sb.append(tr("Shu oy: ", "\u0412 \u044d\u0442\u043e\u043c \u043c\u0435\u0441\u044f\u0446\u0435: ", "This month: ")).append(grouped(month)).append(" ").append(cur()).append("\n\n").append(tr("Oxirgilari:", "\u041f\u043e\u0441\u043b\u0435\u0434\u043d\u0438\u0435:", "Latest:")).append("\n");
            SimpleDateFormat f = new SimpleDateFormat("d MMM HH:mm", Locale.getDefault());
            for (int i = array.length() - 1, shown = 0; i >= 0 && shown < 5; i--, shown++) {
                JSONObject o = array.getJSONObject(i);
                sb.append(f.format(new Date(o.optLong("t", 0)))).append("  ").append(grouped(o.optLong("a", 0)))
                        .append(o.optString("n").isEmpty() ? "" : "  " + o.optString("n")).append('\n');
            }
            return sb.toString().trim();
        } catch (Exception e) {
            return tr("Xarajatlarni o'qib bo'lmadi.", "\u041d\u0435 \u0443\u0434\u0430\u043b\u043e\u0441\u044c \u043f\u0440\u043e\u0447\u0438\u0442\u0430\u0442\u044c \u0440\u0430\u0441\u0445\u043e\u0434\u044b.", "Could not read expenses.");
        }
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
                intent.setType("application/pdf");
                hint = tr("PDF faylni tanlang.", "\u0412\u044b\u0431\u0435\u0440\u0438\u0442\u0435 PDF-\u0444\u0430\u0439\u043b.", "Choose a PDF file.");
                break;
            case REQ_MERGE:
                intent.setType("application/pdf");
                intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                hint = tr("Birlashtiriladigan PDF fayllarni tanlang (kamida 2 ta).", "\u0412\u044b\u0431\u0435\u0440\u0438\u0442\u0435 PDF-\u0444\u0430\u0439\u043b\u044b \u0434\u043b\u044f \u043e\u0431\u044a\u0435\u0434\u0438\u043d\u0435\u043d\u0438\u044f (\u043c\u0438\u043d\u0438\u043c\u0443\u043c 2).", "Choose the PDF files to merge (at least 2).");
                break;
            default:
                intent.setType("*/*");
                intent.putExtra(Intent.EXTRA_MIME_TYPES,
                        new String[]{"application/vnd.openxmlformats-officedocument.wordprocessingml.document"});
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

    /* ---------------- files and sharing ---------------- */

    private File outDir() {
        File dir = new File(getContext().getFilesDir(), "cache");
        dir.mkdirs();
        File[] old = dir.listFiles();
        if (old != null) {
            long limit = System.currentTimeMillis() - 2L * 24 * 60 * 60 * 1000;
            for (File f : old) {
                if (f.getName().startsWith("Fast_") && f.lastModified() < limit) {
                    f.delete();
                }
            }
        }
        return dir;
    }

    private static String stamp() {
        return new SimpleDateFormat("ddMM_HHmmss", Locale.US).format(new Date());
    }

    private static String sizeText(long bytes) {
        if (bytes >= 1024 * 1024) {
            return String.format(Locale.US, "%.1f MB", bytes / 1048576.0);
        }
        return Math.max(1, bytes / 1024) + " KB";
    }

    private File copyToCache(Uri uri) throws IOException {
        File f = new File(outDir(), "Fast_in_" + System.nanoTime() + ".tmp");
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
                File out = new File(outDir(), "Fast_rasmlar_" + stamp() + ".pdf");
                try (FileOutputStream fo = new FileOutputStream(out)) {
                    doc.writeTo(fo);
                }
                ArrayList<File> files = new ArrayList<>();
                files.add(out);
                sayWithShare(ready() + out.getName() + "\n" + pages + pagesWord() + sizeText(out.length())
                        + (uris.size() > MAX_IMAGES ? "\n" + tr("(Faqat birinchi " + MAX_IMAGES + " ta rasm olindi)", "(\u0412\u0437\u044f\u0442\u043e \u0442\u043e\u043b\u044c\u043a\u043e \u043f\u0435\u0440\u0432\u044b\u0435 " + MAX_IMAGES + " \u0444\u043e\u0442\u043e)", "(Only the first " + MAX_IMAGES + " images were used)") : ""),
                        files, "application/pdf");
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
        new Thread(() -> {
            File tmp = null;
            PdfRenderer renderer = null;
            try {
                tmp = copyToCache(uri);
                renderer = new PdfRenderer(ParcelFileDescriptor.open(tmp, ParcelFileDescriptor.MODE_READ_ONLY));
                int total = renderer.getPageCount();
                int count = Math.min(total, MAX_PDF_PAGES);
                String st = stamp();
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
                    File out = new File(outDir(), "Fast_sahifa" + (i + 1) + "_" + st + ".png");
                    try (FileOutputStream fo = new FileOutputStream(out)) {
                        bmp.compress(Bitmap.CompressFormat.PNG, 100, fo);
                    }
                    bmp.recycle();
                    files.add(out);
                }
                sayWithShare(ready() + files.size() + tr(" ta rasm (PNG, yuqori sifat).", " \u0444\u043e\u0442\u043e (PNG, \u0432\u044b\u0441\u043e\u043a\u043e\u0435 \u043a\u0430\u0447\u0435\u0441\u0442\u0432\u043e).", " images (PNG, high quality).")
                        + (total > count ? "\n" + tr("PDF da " + total + " sahifa bor, birinchi " + count + " tasi olindi.", "\u0412 PDF " + total + " \u0441\u0442\u0440., \u0432\u0437\u044f\u0442\u043e \u043f\u0435\u0440\u0432\u044b\u0435 " + count + ".", "The PDF has " + total + " pages, the first " + count + " were used.") : ""),
                        files, "image/png");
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
                File out = new File(outDir(), "Fast_birlashgan_" + stamp() + ".pdf");
                try (FileOutputStream fo = new FileOutputStream(out)) {
                    doc.writeTo(fo);
                }
                ArrayList<File> files = new ArrayList<>();
                files.add(out);
                sayWithShare(ready() + out.getName() + "\n" + pages + pagesWord() + sizeText(out.length())
                        + "\n" + tr("Eslatma: sahifalar rasm ko'rinishida saqlanadi (matnni belgilab bo'lmaydi, lekin ko'rinishi aynan o'sha).", "\u041f\u0440\u0438\u043c\u0435\u0447\u0430\u043d\u0438\u0435: \u0441\u0442\u0440\u0430\u043d\u0438\u0446\u044b \u0441\u043e\u0445\u0440\u0430\u043d\u044f\u044e\u0442\u0441\u044f \u043a\u0430\u043a \u043a\u0430\u0440\u0442\u0438\u043d\u043a\u0438 (\u0442\u0435\u043a\u0441\u0442 \u043d\u0435\u043b\u044c\u0437\u044f \u0432\u044b\u0434\u0435\u043b\u0438\u0442\u044c, \u043d\u043e \u0432\u044b\u0433\u043b\u044f\u0434\u0438\u0442 \u0442\u0430\u043a \u0436\u0435).", "Note: pages are saved as pictures (text cannot be selected, but it looks exactly the same)."),
                        files, "application/pdf");
            } catch (SecurityException e) {
                say(tr("Parol bilan himoyalangan PDF borligi uchun birlashtirib bo'lmadi.", "\u041e\u0431\u044a\u0435\u0434\u0438\u043d\u0438\u0442\u044c \u043d\u0435 \u0443\u0434\u0430\u043b\u043e\u0441\u044c: \u0435\u0441\u0442\u044c PDF \u0441 \u043f\u0430\u0440\u043e\u043b\u0435\u043c.", "Cannot merge: one of the PDFs is password-protected."));
            } catch (Throwable e) {
                say(tr("Birlashtirib bo'lmadi. Fayllar buzilgan yoki juda katta bo'lishi mumkin.", "\u041d\u0435 \u0443\u0434\u0430\u043b\u043e\u0441\u044c \u043e\u0431\u044a\u0435\u0434\u0438\u043d\u0438\u0442\u044c. \u0424\u0430\u0439\u043b\u044b \u043f\u043e\u0432\u0440\u0435\u0436\u0434\u0435\u043d\u044b \u0438\u043b\u0438 \u0441\u043b\u0438\u0448\u043a\u043e\u043c \u0431\u043e\u043b\u044c\u0448\u0438\u0435.", "Could not merge. The files may be damaged or too large."));
            } finally {
                doc.close();
            }
        }).start();
    }

    /* ---------------- 4. Word (.docx) -> PDF, plain text only ---------------- */

    private static String docxText(File file) throws Exception {
        try (ZipFile zip = new ZipFile(file)) {
            ZipEntry entry = zip.getEntry("word/document.xml");
            if (entry == null) {
                throw new IOException("not docx");
            }
            XmlPullParser p = Xml.newPullParser();
            p.setInput(zip.getInputStream(entry), "UTF-8");
            StringBuilder sb = new StringBuilder();
            boolean inText = false;
            int ev = p.getEventType();
            while (ev != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG) {
                    String n = p.getName();
                    if ("w:t".equals(n)) {
                        inText = true;
                    } else if ("w:tab".equals(n)) {
                        sb.append("    ");
                    } else if ("w:br".equals(n)) {
                        sb.append('\n');
                    }
                } else if (ev == XmlPullParser.TEXT) {
                    if (inText) {
                        sb.append(p.getText());
                    }
                } else if (ev == XmlPullParser.END_TAG) {
                    String n = p.getName();
                    if ("w:t".equals(n)) {
                        inText = false;
                    } else if ("w:p".equals(n)) {
                        sb.append('\n');
                    } else if ("w:tc".equals(n)) {
                        sb.append("   ");
                    }
                }
                if (sb.length() > 2000000) {
                    break;
                }
                ev = p.next();
            }
            return sb.toString();
        }
    }

    private void docxToPdf(final Uri uri) {
        if (busy) {
            return;
        }
        busy = true;
        showStatus(tr("Word PDF qilinmoqda, kuting...", "Word \u043f\u0440\u0435\u0432\u0440\u0430\u0449\u0430\u0435\u0442\u0441\u044f \u0432 PDF, \u043f\u043e\u0434\u043e\u0436\u0434\u0438\u0442\u0435...", "Converting Word to PDF, please wait..."));
        new Thread(() -> {
            File tmp = null;
            PdfDocument doc = new PdfDocument();
            try {
                tmp = copyToCache(uri);
                String text;
                try {
                    text = docxText(tmp);
                } catch (Exception e) {
                    say(tr("Bu .docx fayl emas (eski .doc formatini avval .docx qilib saqlang).", "\u042d\u0442\u043e \u043d\u0435 \u0444\u0430\u0439\u043b .docx (\u0441\u0442\u0430\u0440\u044b\u0439 \u0444\u043e\u0440\u043c\u0430\u0442 .doc \u0441\u043d\u0430\u0447\u0430\u043b\u0430 \u0441\u043e\u0445\u0440\u0430\u043d\u0438\u0442\u0435 \u043a\u0430\u043a .docx).", "This is not a .docx file (save the old .doc format as .docx first)."));
                    return;
                }
                if (text.trim().isEmpty()) {
                    say(tr("Hujjatda matn topilmadi.", "\u0412 \u0434\u043e\u043a\u0443\u043c\u0435\u043d\u0442\u0435 \u043d\u0435\u0442 \u0442\u0435\u043a\u0441\u0442\u0430.", "No text found in the document."));
                    return;
                }
                final int pw = 595;
                final int ph = 842;
                final int margin = 56;
                TextPaint tp = new TextPaint(Paint.ANTI_ALIAS_FLAG);
                tp.setColor(Color.BLACK);
                tp.setTextSize(12f);
                StaticLayout layout = StaticLayout.Builder.obtain(text, 0, text.length(), tp, pw - 2 * margin)
                        .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                        .setLineSpacing(3f, 1f)
                        .setIncludePad(false)
                        .build();
                int lines = layout.getLineCount();
                int usable = ph - 2 * margin;
                int pageNo = 0;
                int line = 0;
                while (line < lines) {
                    int top = layout.getLineTop(line);
                    int end = line;
                    while (end + 1 < lines && layout.getLineBottom(end + 1) - top <= usable) {
                        end++;
                    }
                    int bottom = layout.getLineBottom(end);
                    PdfDocument.Page page = doc.startPage(new PdfDocument.PageInfo.Builder(pw, ph, pageNo + 1).create());
                    Canvas c = page.getCanvas();
                    c.drawColor(Color.WHITE);
                    c.save();
                    c.translate(margin, margin - top);
                    c.clipRect(0, top, pw - 2 * margin, bottom);
                    layout.draw(c);
                    c.restore();
                    doc.finishPage(page);
                    pageNo++;
                    line = end + 1;
                    if (pageNo >= 500) {
                        break;
                    }
                }
                File out = new File(outDir(), "Fast_hujjat_" + stamp() + ".pdf");
                try (FileOutputStream fo = new FileOutputStream(out)) {
                    doc.writeTo(fo);
                }
                ArrayList<File> files = new ArrayList<>();
                files.add(out);
                sayWithShare(ready() + out.getName() + "\n" + pageNo + pagesWord() + sizeText(out.length())
                        + "\n" + tr("Diqqat: faqat oddiy matn o'tadi. Rasm, jadval chiziqlari, shrift va rang saqlanmaydi.", "\u0412\u043d\u0438\u043c\u0430\u043d\u0438\u0435: \u043f\u0435\u0440\u0435\u043d\u043e\u0441\u0438\u0442\u0441\u044f \u0442\u043e\u043b\u044c\u043a\u043e \u043f\u0440\u043e\u0441\u0442\u043e\u0439 \u0442\u0435\u043a\u0441\u0442. \u041a\u0430\u0440\u0442\u0438\u043d\u043a\u0438, \u043b\u0438\u043d\u0438\u0438 \u0442\u0430\u0431\u043b\u0438\u0446, \u0448\u0440\u0438\u0444\u0442\u044b \u0438 \u0446\u0432\u0435\u0442\u0430 \u043d\u0435 \u0441\u043e\u0445\u0440\u0430\u043d\u044f\u044e\u0442\u0441\u044f.", "Note: only plain text is converted. Pictures, table lines, fonts and colors are not kept."),
                        files, "application/pdf");
            } catch (Throwable e) {
                say(tr("Word fayl PDF qilinmadi.", "\u041d\u0435 \u0443\u0434\u0430\u043b\u043e\u0441\u044c \u043f\u0440\u0435\u0432\u0440\u0430\u0442\u0438\u0442\u044c Word \u0432 PDF.", "Could not convert the Word file to PDF."));
            } finally {
                doc.close();
                if (tmp != null) {
                    tmp.delete();
                }
            }
        }).start();
    }
}

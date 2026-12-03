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
        addChip(chips, "Rasm \u2192 PDF", () -> startPick(REQ_IMAGES));
        addChip(chips, "PDF \u2192 Rasm", () -> startPick(REQ_PDF_TO_IMAGES));
        addChip(chips, "PDF birlashtirish", () -> startPick(REQ_MERGE));
        addChip(chips, "Word \u2192 PDF", () -> startPick(REQ_DOCX));
        addChip(chips, "Vazifalar", () -> runText("vazifalar"));
        addChip(chips, "Qarzlar", () -> runText("qarzlar"));
        addChip(chips, "Xarajatlar", () -> runText("xarajatlar"));
        column.addView(chipsScroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // input row
        LinearLayout inputRow = new LinearLayout(context);
        inputRow.setOrientation(LinearLayout.HORIZONTAL);
        inputRow.setGravity(Gravity.CENTER_VERTICAL);
        inputRow.setPadding(dp(10), dp(4), dp(10), dp(10));

        input = new EditText(context);
        input.setHint("Yozing: vazifa, qarz, xarajat...");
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
        send.setText("Yuborish");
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

        addMessage("Salom! Men FastMessenger Helperman. Hammasi telefoningizning o'zida, internetsiz ishlaydi.\n\n"
                + "Pastdagi tugmalardan birini tanlang, yoki yozing:\n"
                + "\u2022 vazifa Dori ichish\n"
                + "\u2022 qarz Ali 50000  (Ali menga qarz)\n"
                + "\u2022 qarz Ali 50000 men  (men Aliga qarzdorman)\n"
                + "\u2022 xarajat 25000 non\n"
                + "\u2022 yordam", false, null, null);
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
            addMessage(text, false, "Ulashish / saqlash", () -> shareFiles(files, mime));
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
        switch (cmd) {
            case "vazifa":
                if (rest.isEmpty()) {
                    addMessage("Vazifa matnini yozing. Masalan: vazifa Dori ichish", false, null, null);
                } else {
                    addMessage(addTask(rest), false, null, null);
                }
                break;
            case "vazifalar":
                addMessage(listTasks(), false, null, null);
                break;
            case "qarz":
                if (rest.isEmpty()) {
                    addMessage("Masalan: qarz Ali 50000  (Ali menga qarz)\nyoki: qarz Ali 50000 men  (men Aliga qarzdorman)\n$ yoki usd yozsangiz dollar bo'ladi.", false, null, null);
                } else {
                    addMessage(addDebt(rest), false, null, null);
                }
                break;
            case "qarzlar":
                addMessage(listDebts(), false, null, null);
                break;
            case "xarajat":
                if (rest.isEmpty()) {
                    addMessage("Masalan: xarajat 25000 non", false, null, null);
                } else {
                    addMessage(addExpense(rest), false, null, null);
                }
                break;
            case "xarajatlar":
                addMessage(listExpenses(), false, null, null);
                break;
            default:
                addMessage("Buyruqlar:\n"
                        + "\u2022 vazifa <matn>\n"
                        + "\u2022 qarz <ism> <summa> [men] [$]\n"
                        + "\u2022 xarajat <summa> <izoh>\n"
                        + "\u2022 vazifalar, qarzlar, xarajatlar: ro'yxat\n\n"
                        + "PDF ishlari uchun pastdagi tugmalardan foydalaning.", false, null, null);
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
                return "Vazifalar to'lgan (eng ko'pi 100 ta). Avval ba'zilarini o'chiring.";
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
            return "Vazifa qo'shildi: " + text + "\nUni Kundalik \u2192 Vazifalar bo'limida ko'rasiz.";
        } catch (Exception e) {
            return "Vazifa saqlanmadi, qayta urinib ko'ring.";
        }
    }

    private String listTasks() {
        try {
            SharedPreferences p = getContext().getSharedPreferences("taqvim_daily", Context.MODE_PRIVATE);
            JSONArray array = new JSONArray(p.getString("tasks", "[]"));
            if (array.length() == 0) {
                return "Hali vazifa yo'q. Masalan yozing: vazifa Dori ichish";
            }
            JSONObject marks = new JSONObject(p.getString("marks", "{}"));
            JSONObject today = marks.optJSONObject(String.valueOf(todayKey()));
            StringBuilder sb = new StringBuilder("Vazifalar:\n");
            int shown = Math.min(array.length(), 20);
            for (int i = 0; i < shown; i++) {
                JSONObject o = array.getJSONObject(i);
                int mark = today == null ? 0 : today.optInt(o.optString("id"), 0);
                sb.append(mark == 1 ? "\u2705 " : "\u2B1C ").append(o.optString("text")).append('\n');
            }
            if (array.length() > shown) {
                sb.append("... va yana ").append(array.length() - shown).append(" ta");
            }
            return sb.toString().trim();
        } catch (Exception e) {
            return "Vazifalarni o'qib bo'lmadi.";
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
            return "Ism va summani yozing. Masalan: qarz Ali 50000";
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
            if (w.equals("ming")) {
                amount *= 1000L;
            } else if (w.equals("mln") || w.equals("million")) {
                amount *= 1000000L;
            } else if (w.equals("$") || w.equals("usd") || w.equals("dollar")) {
                cur = "USD";
            } else if (w.equals("men") || w.equals("qarzdorman") || w.equals("oldim")) {
                dir = -1;
            }
        }
        if (amount > 999999999999L) {
            return "Summa juda katta.";
        }
        String name = who.toString();
        if (name.length() > 60) {
            name = name.substring(0, 60);
        }
        try {
            SharedPreferences p = getContext().getSharedPreferences("taqvim_debts", Context.MODE_PRIVATE);
            JSONArray array = new JSONArray(p.getString("list", "[]"));
            if (array.length() >= 300) {
                return "Qarzlar to'lgan (eng ko'pi 300 ta).";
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
            String sum = "USD".equals(cur) ? "$" + grouped(amount) : grouped(amount) + " so'm";
            return (dir > 0 ? name + " sizga qarz: " : "Siz " + name + "ga qarzdorsiz: ") + sum
                    + "\nMuddatni Kundalik \u2192 Qarzlar bo'limida qo'yishingiz mumkin.";
        } catch (Exception e) {
            return "Qarz saqlanmadi, qayta urinib ko'ring.";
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
                            .append(usd ? "$" + grouped(amount) : grouped(amount) + " so'm").append('\n');
                }
            }
            if (count == 0) {
                return "To'lanmagan qarz yo'q.";
            }
            String head = "Qarzlar (\u2B06 menga, \u2B07 men):\n";
            String tail = "\nJami so'mda: menga " + grouped(owedToMe) + ", men " + grouped(iOwe);
            return head + sb.toString().trim() + (count > 15 ? "\n... va yana " + (count - 15) + " ta" : "") + tail;
        } catch (Exception e) {
            return "Qarzlarni o'qib bo'lmadi.";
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
            return "Summani yozing. Masalan: xarajat 25000 non";
        }
        StringBuilder note = new StringBuilder();
        for (int i = 0; i < tok.length; i++) {
            if (i == numIndex) {
                continue;
            }
            String w = tok[i].toLowerCase(Locale.ROOT);
            if (i == numIndex + 1 && w.equals("ming")) {
                amount *= 1000L;
                continue;
            }
            if (i == numIndex + 1 && (w.equals("mln") || w.equals("million"))) {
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
            return "Xarajat yozildi: " + grouped(amount) + " so'm" + (n.isEmpty() ? "" : " (" + n + ")");
        } catch (Exception e) {
            return "Xarajat saqlanmadi, qayta urinib ko'ring.";
        }
    }

    private String listExpenses() {
        try {
            SharedPreferences p = getContext().getSharedPreferences("taqvim_yordamchi", Context.MODE_PRIVATE);
            JSONArray array = new JSONArray(p.getString("exp", "[]"));
            if (array.length() == 0) {
                return "Hali xarajat yo'q. Masalan yozing: xarajat 25000 non";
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
            sb.append("Bugun: ").append(grouped(today)).append(" so'm\n");
            sb.append("Shu oy: ").append(grouped(month)).append(" so'm\n\nOxirgilari:\n");
            SimpleDateFormat f = new SimpleDateFormat("d MMM HH:mm", Locale.getDefault());
            for (int i = array.length() - 1, shown = 0; i >= 0 && shown < 5; i--, shown++) {
                JSONObject o = array.getJSONObject(i);
                sb.append(f.format(new Date(o.optLong("t", 0)))).append("  ").append(grouped(o.optLong("a", 0)))
                        .append(o.optString("n").isEmpty() ? "" : "  " + o.optString("n")).append('\n');
            }
            return sb.toString().trim();
        } catch (Exception e) {
            return "Xarajatlarni o'qib bo'lmadi.";
        }
    }

    /* ---------------- file picking ---------------- */

    private void startPick(int request) {
        if (busy) {
            addMessage("Avvalgi ish tugashini kuting.", false, null, null);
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
                hint = "Rasmlarni tanlang (tanlash tartibi sahifalar tartibi bo'ladi).";
                break;
            case REQ_PDF_TO_IMAGES:
                intent.setType("application/pdf");
                hint = "PDF faylni tanlang.";
                break;
            case REQ_MERGE:
                intent.setType("application/pdf");
                intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                hint = "Birlashtiriladigan PDF fayllarni tanlang (kamida 2 ta).";
                break;
            default:
                intent.setType("*/*");
                intent.putExtra(Intent.EXTRA_MIME_TYPES,
                        new String[]{"application/vnd.openxmlformats-officedocument.wordprocessingml.document"});
                hint = "Word (.docx) faylni tanlang.";
                break;
        }
        pendingRequest = request;
        try {
            activity.startActivityForResult(Intent.createChooser(intent, "Fayl tanlang"), request);
            addMessage(hint, false, null, null);
        } catch (Exception e) {
            pendingRequest = 0;
            addMessage("Fayl tanlash oynasini ochib bo'lmadi.", false, null, null);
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
            activity.startActivity(Intent.createChooser(intent, "Yuborish yoki saqlash"));
        } catch (Exception e) {
            addMessage("Ulashib bo'lmadi.", false, null, null);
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
        showStatus("Rasmlar PDF qilinmoqda, kuting...");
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
                    say("Rasmlarni o'qib bo'lmadi.");
                    return;
                }
                File out = new File(outDir(), "Fast_rasmlar_" + stamp() + ".pdf");
                try (FileOutputStream fo = new FileOutputStream(out)) {
                    doc.writeTo(fo);
                }
                ArrayList<File> files = new ArrayList<>();
                files.add(out);
                sayWithShare("Tayyor: " + out.getName() + "\n" + pages + " sahifa, " + sizeText(out.length())
                        + (uris.size() > MAX_IMAGES ? "\n(Faqat birinchi " + MAX_IMAGES + " ta rasm olindi)" : ""),
                        files, "application/pdf");
            } catch (Throwable e) {
                say("PDF yaratilmadi. Rasmlar kamroq yoki kichikroq bo'lsa urinib ko'ring.");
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
        showStatus("PDF rasmlarga aylantirilmoqda, kuting...");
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
                sayWithShare("Tayyor: " + files.size() + " ta rasm (PNG, yuqori sifat)."
                        + (total > count ? "\nPDF da " + total + " sahifa bor, birinchi " + count + " tasi olindi." : ""),
                        files, "image/png");
            } catch (SecurityException e) {
                say("Bu PDF parol bilan himoyalangan, ochib bo'lmadi.");
            } catch (Throwable e) {
                say("PDF ochilmadi yoki buzilgan.");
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
            addMessage("Birlashtirish uchun kamida 2 ta PDF tanlang. Tugmani qayta bosing.", false, null, null);
            return;
        }
        if (busy) {
            return;
        }
        busy = true;
        showStatus("PDF fayllar birlashtirilmoqda, kuting...");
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
                    say("PDF fayllarni o'qib bo'lmadi.");
                    return;
                }
                File out = new File(outDir(), "Fast_birlashgan_" + stamp() + ".pdf");
                try (FileOutputStream fo = new FileOutputStream(out)) {
                    doc.writeTo(fo);
                }
                ArrayList<File> files = new ArrayList<>();
                files.add(out);
                sayWithShare("Tayyor: " + out.getName() + "\n" + pages + " sahifa, " + sizeText(out.length())
                        + "\nEslatma: sahifalar rasm ko'rinishida saqlanadi (matnni belgilab bo'lmaydi, lekin ko'rinishi aynan o'sha).",
                        files, "application/pdf");
            } catch (SecurityException e) {
                say("Parol bilan himoyalangan PDF borligi uchun birlashtirib bo'lmadi.");
            } catch (Throwable e) {
                say("Birlashtirib bo'lmadi. Fayllar buzilgan yoki juda katta bo'lishi mumkin.");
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
        showStatus("Word PDF qilinmoqda, kuting...");
        new Thread(() -> {
            File tmp = null;
            PdfDocument doc = new PdfDocument();
            try {
                tmp = copyToCache(uri);
                String text;
                try {
                    text = docxText(tmp);
                } catch (Exception e) {
                    say("Bu .docx fayl emas (eski .doc formatini avval .docx qilib saqlang).");
                    return;
                }
                if (text.trim().isEmpty()) {
                    say("Hujjatda matn topilmadi.");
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
                sayWithShare("Tayyor: " + out.getName() + "\n" + pageNo + " sahifa, " + sizeText(out.length())
                        + "\nDiqqat: faqat oddiy matn o'tadi. Rasm, jadval chiziqlari, shrift va rang saqlanmaydi.",
                        files, "application/pdf");
            } catch (Throwable e) {
                say("Word fayl PDF qilinmadi.");
            } finally {
                doc.close();
                if (tmp != null) {
                    tmp.delete();
                }
            }
        }).start();
    }
}

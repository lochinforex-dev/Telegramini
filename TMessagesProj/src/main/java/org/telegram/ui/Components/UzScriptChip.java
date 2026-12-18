package org.telegram.ui.Components;

import static org.telegram.messenger.AndroidUtilities.dp;

import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.SpannableStringBuilder;
import android.text.TextWatcher;
import android.text.style.ReplacementSpan;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.inputmethod.BaseInputConnection;
import android.widget.EditText;
import android.widget.PopupWindow;
import android.widget.TextView;

import java.util.ArrayList;

/**
 * Automatic writing: when "Avto: yangi lotin" or "Avto: kiril" is chosen in the chip menu, the plain Latin letters
 * that are typed are changed on the spot (lochin -> loçin / лочин). Nothing is chosen at the first start.
 *
 * A small "Аб ⇄ Ab" chip that floats above the message field while there is text in it.
 * The arrow (\u2303) part opens a row of text style buttons (bold, italic, ...).
 * Tap the text part to change the writing system of the typed text (Cyrillic / Latin / new Latin).
 * The text is changed only when the user chooses it, and it can be undone.
 *
 * Usage (one line): UzScriptChip.attach(messageEditText);
 */
public class UzScriptChip {

    private static final java.util.WeakHashMap<View, Boolean> ATTACHED = new java.util.WeakHashMap<>();

    /** Buttons of the right-hand pill: schedule / effect / silent send. Implemented by the input panel. */
    public interface Actions {
        boolean available();
        boolean canSchedule();
        boolean canSilent();
        void schedule();
        void effect();
        void silent();
    }

    public static void attach(EditText edit) {
        attach(edit, null);
    }

    public static void attach(EditText edit, Actions actions) {
        if (edit != null && ATTACHED.put(edit, Boolean.TRUE) == null) {
            new UzScriptChip(edit, actions);
        }
    }

    /**
     * Safer variant: give the whole input panel (ChatActivityEnterView, "this").
     * The message field is looked up inside it a moment later, when it surely exists.
     */
    public static void attachTo(final View root) {
        attachTo(root, null);
    }

    public static void attachTo(final View root, final Actions actions) {
        if (root == null) {
            return;
        }
        final Handler h = new Handler(Looper.getMainLooper());
        final int[] tries = {0};
        final Runnable[] finder = new Runnable[1];
        finder[0] = () -> {
            EditText found = findEdit(root);
            if (found != null) {
                attach(found, actions);
            } else if (++tries[0] < 30) {
                h.postDelayed(finder[0], 300);
            }
        };
        h.post(finder[0]);
    }

    private static EditText findEdit(View v) {
        if (v instanceof EditText) {
            return (EditText) v;
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                EditText r = findEdit(g.getChildAt(i));
                if (r != null) {
                    return r;
                }
            }
        }
        return null;
    }

    private final EditText edit;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private PopupWindow popup;
    private TextView chip;
    private final Actions actions;
    private PopupWindow optsPopup;
    private int lastOx = Integer.MIN_VALUE;
    private int lastOh = -1;
    private int lastOy = Integer.MIN_VALUE;
    private android.widget.LinearLayout optsRow;
    private TextView optSchedule, optEffect, optSilent;
    private final int[] styleFlags = new int[9];
    private final TextView[] styleButtons = new TextView[9];
    private TextView arrow;
    private android.widget.LinearLayout root;
    private android.widget.LinearLayout styleRow;
    private boolean styleOpen;
    private int lastX = Integer.MIN_VALUE;
    private int lastY = Integer.MIN_VALUE;

    private SpannableStringBuilder undoBefore;
    private String undoAfter;

    // automatic writing
    private static final int AUTO_OFF = 0;
    private static final int AUTO_NEW = 1; // plain Latin typed -> new Latin (ş ç ö ğ)
    private static final int AUTO_CYR = 2; // plain Latin typed -> Cyrillic
    private int autoMode;
    // automatic text style: the styles (bit mask of TextStyleSpan flags) that every typed letter gets
    private int autoStyle;
    private int convFrom = -1;
    private int convEnd = -1;
    // the part of the text that the last change touched (does not depend on the cursor position, which the keyboard moves later)
    private int chgStart = -1;
    private int chgEnd = -1;
    private int chgCount;
    private boolean converting;
    private int prevLen;
    private String lastWord = "";
    private String lastRaw = "";
    private int lastWordStart = -1;
    private android.widget.LinearLayout chipRow;

    private final ViewTreeObserver.OnPreDrawListener preDraw = () -> {
        if (popup != null && popup.isShowing() || optsPopup != null && optsPopup.isShowing()) {
            reposition();
        }
        return true;
    };

    private final Runnable visibilityCheck = new Runnable() {
        @Override
        public void run() {
            if (popup != null && popup.isShowing()) {
                if (!edit.isShown() || edit.getWindowToken() == null) {
                    hide();
                } else {
                    handler.postDelayed(this, 500);
                }
            }
        }
    };

    private UzScriptChip(EditText edit, Actions actions) {
        this.edit = edit;
        this.actions = actions;
        try {
            autoMode = edit.getContext().getSharedPreferences("uz_script_chip", Context.MODE_PRIVATE).getInt("auto", AUTO_OFF);
        } catch (Throwable ignored) {
            autoMode = AUTO_OFF;
        }
        try {
            autoStyle = edit.getContext().getSharedPreferences("uz_script_chip", Context.MODE_PRIVATE).getInt("auto_style", 0);
        } catch (Throwable ignored) {
            autoStyle = 0;
        }
        ensureFilter();
        Editable initial = edit.getText();
        prevLen = initial == null ? 0 : initial.length();
        edit.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                if (!converting && !styling) {
                    chgStart = start;
                    chgEnd = start + count;
                    chgCount = count;
                }
            }

            @Override
            public void afterTextChanged(Editable s) {
                final int grew = s.length() - prevLen;
                convFrom = -1;
                convEnd = -1;
                ensureFilter();
                autoConvert(s);
                autoStyleApply(s, grew);
                refresh();
            }
        });
        edit.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(View v) {
                ensureFilter();
                try {
                    v.getViewTreeObserver().addOnPreDrawListener(preDraw);
                } catch (Throwable ignored) {
                }
                refresh();
            }

            @Override
            public void onViewDetachedFromWindow(View v) {
                try {
                    v.getViewTreeObserver().removeOnPreDrawListener(preDraw);
                } catch (Throwable ignored) {
                }
                hide();
                hideOpts();
            }
        });
        if (edit.isAttachedToWindow()) {
            edit.getViewTreeObserver().addOnPreDrawListener(preDraw);
        }
    }

    /* ---------------- show / hide ---------------- */

    private void refresh() {
        try {
            Editable text = edit.getText();
            boolean hasText = text != null && text.length() > 0 && edit.isShown();
            if (hasText && UzScript.detect(text) != UzScript.NONE) {
                show();
            } else {
                hide();
            }
            if (hasText && actions != null && actions.available()) {
                showOpts();
            } else {
                hideOpts();
            }
        } catch (Throwable ignored) {
        }
    }

    private void show() {
        if (edit.getWindowToken() == null) {
            return;
        }
        if (popup == null) {
            Context ctx = edit.getContext();
            root = new android.widget.LinearLayout(ctx);
            root.setOrientation(android.widget.LinearLayout.VERTICAL);

            styleRow = new android.widget.LinearLayout(ctx);
            styleRow.setOrientation(android.widget.LinearLayout.HORIZONTAL);
            styleRow.setGravity(Gravity.CENTER_VERTICAL);
            styleRow.setPadding(dp(6), dp(2), dp(6), dp(2));
            styleRow.setBackground(pill(Color.WHITE, 18));
            styleRow.setVisibility(View.GONE);
            addStyleButton(ctx, "B", 1);
            addStyleButton(ctx, "I", 2);
            addStyleButton(ctx, "U", 3);
            addStyleButton(ctx, "S", 4);
            addStyleButton(ctx, "\u25A6", 5);
            addStyleButton(ctx, "</>", 6);
            addStyleButton(ctx, "\uD83D\uDD17", 7);
            addStyleButton(ctx, "\u275D", 8);
            android.widget.LinearLayout.LayoutParams rowLp = new android.widget.LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rowLp.bottomMargin = dp(6);
            root.addView(styleRow, rowLp);

            chipRow = new android.widget.LinearLayout(ctx);
            chipRow.setOrientation(android.widget.LinearLayout.HORIZONTAL);
            chipRow.setGravity(Gravity.CENTER_VERTICAL);
            chipRow.setBackground(pill(Color.WHITE, 18));

            chip = new TextView(ctx);
            chip.setText("\u0410\u0431 \u21C4 Ab");
            chip.setTextSize(13);
            chip.setTypeface(org.telegram.messenger.AndroidUtilities.bold());
            chip.setTextColor(0xFF1A7FD0);
            chip.setGravity(Gravity.CENTER);
            chip.setPadding(dp(14), dp(8), dp(4), dp(8));
            chip.setOnClickListener(v -> showMenu());
            chipRow.addView(chip, new android.widget.LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            // wide touch zone (about 40dp) so a small finger does not hit the text by mistake
            arrow = new TextView(ctx);
            arrow.setText("\u2303");
            arrow.setTextSize(15);
            arrow.setTypeface(org.telegram.messenger.AndroidUtilities.bold());
            arrow.setTextColor(0xFF1A7FD0);
            arrow.setGravity(Gravity.CENTER);
            arrow.setOnClickListener(v -> toggleStyleRow());
            chipRow.addView(arrow, new android.widget.LinearLayout.LayoutParams(dp(40), dp(34)));
            root.addView(chipRow, new android.widget.LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            updateChipLabel();
            popup = new PopupWindow(root, ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            popup.setFocusable(false);
            popup.setOutsideTouchable(false);
            popup.setTouchable(true);
            popup.setInputMethodMode(PopupWindow.INPUT_METHOD_NOT_NEEDED);
            popup.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            popup.setElevation(dp(6));
        }
        if (!popup.isShowing()) {
            lastX = Integer.MIN_VALUE;
            lastY = Integer.MIN_VALUE;
            try {
                int[] pos = target();
                popup.showAtLocation(edit.getRootView(), Gravity.TOP | Gravity.START, pos[0], pos[1]);
                lastX = pos[0];
                lastY = pos[1];
            } catch (Throwable ignored) {
                popup = null;
                return;
            }
            handler.removeCallbacks(visibilityCheck);
            handler.postDelayed(visibilityCheck, 500);
        }
    }

    private int[] target() {
        root.measure(View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        int[] loc = new int[2];
        edit.getLocationOnScreen(loc);
        int x = dp(12);
        int y = loc[1] - root.getMeasuredHeight() - dp(14);
        return new int[]{x, y};
    }

    private void reposition() {
        try {
            if (optsPopup != null && optsPopup.isShowing()) {
                repositionOpts();
            }
            if (styleOpen) {
                updateActive();
            }
            if (popup == null || !popup.isShowing()) {
                return;
            }
            int[] pos = target();
            if (pos[0] != lastX || pos[1] != lastY) {
                lastX = pos[0];
                lastY = pos[1];
                popup.update(pos[0], pos[1], root.getMeasuredWidth(), root.getMeasuredHeight());
            }
        } catch (Throwable ignored) {
        }
    }

    private void hide() {
        setStyleOpen(false);
        handler.removeCallbacks(visibilityCheck);
        if (popup != null) {
            try {
                popup.dismiss();
            } catch (Throwable ignored) {
            }
        }
    }

    /* ---------------- style row ---------------- */

    private static GradientDrawable pill(int color, int radiusDp) {
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(color);
        bg.setCornerRadius(dp(radiusDp));
        bg.setStroke(dp(1), 0x1F000000);
        return bg;
    }

    private void addStyleButton(Context ctx, String label, final int kind) {
        TextView b = new TextView(ctx);
        android.text.SpannableString ss = new android.text.SpannableString(label);
        if (kind == 1) {
            ss.setSpan(new android.text.style.StyleSpan(android.graphics.Typeface.BOLD), 0, ss.length(), 0);
        } else if (kind == 2) {
            ss.setSpan(new android.text.style.StyleSpan(android.graphics.Typeface.ITALIC), 0, ss.length(), 0);
        } else if (kind == 3) {
            ss.setSpan(new android.text.style.UnderlineSpan(), 0, ss.length(), 0);
        } else if (kind == 4) {
            ss.setSpan(new android.text.style.StrikethroughSpan(), 0, ss.length(), 0);
        }
        b.setText(ss);
        b.setTextSize(kind == 6 ? 12 : 16);
        b.setTextColor(0xFF37474F);
        b.setGravity(Gravity.CENTER);
        b.setOnClickListener(v -> applyStyle(kind));
        if (kind >= 1 && kind <= 6) {
            b.setOnLongClickListener(v -> {
                toggleAutoStyle(kind);
                return true;
            });
        }
        styleButtons[kind] = b;
        styleFlags[kind] = kind == 1 ? TextStyleSpan.FLAG_STYLE_BOLD : kind == 2 ? TextStyleSpan.FLAG_STYLE_ITALIC
                : kind == 3 ? TextStyleSpan.FLAG_STYLE_UNDERLINE : kind == 4 ? TextStyleSpan.FLAG_STYLE_STRIKE
                : kind == 5 ? TextStyleSpan.FLAG_STYLE_SPOILER : kind == 6 ? TextStyleSpan.FLAG_STYLE_MONO
                : kind == 7 ? TextStyleSpan.FLAG_STYLE_URL : TextStyleSpan.FLAG_STYLE_QUOTE;
        styleRow.addView(b, new android.widget.LinearLayout.LayoutParams(dp(36), dp(34)));
    }

    private void toggleStyleRow() {
        setStyleOpen(!styleOpen);
        reposition();
    }

    private void setStyleOpen(boolean open) {
        styleOpen = open;
        if (styleRow == null || arrow == null) {
            return;
        }
        styleRow.setVisibility(open ? View.VISIBLE : View.GONE);
        arrow.setRotation(open ? 180f : 0f);
        arrow.setBackground(open || autoStyle != 0 ? pill(open ? 0xFFDCEBFB : 0xFF9CC9F0, 18) : null);
        if (open) {
            try {
                android.content.SharedPreferences sp = edit.getContext().getSharedPreferences("uz_script_chip", Context.MODE_PRIVATE);
                if (!sp.getBoolean("style_hint", false)) {
                    sp.edit().putBoolean("style_hint", true).apply();
                    android.widget.Toast.makeText(edit.getContext(), org.telegram.ui.TaqvimYordamchi.tr(
                            "Uslubni avto qilish uchun tugmani bosib turing",
                            "Чтобы стиль включался сам, нажмите и удерживайте кнопку",
                            "Press and hold a style button to make it automatic"), android.widget.Toast.LENGTH_LONG).show();
                }
            } catch (Throwable ignored) {
            }
        }
    }

    /* ---------------- automatic style ---------------- */

    private static String styleName(int kind) {
        switch (kind) {
            case 1: return org.telegram.ui.TaqvimYordamchi.tr("qalin", "жирный", "bold");
            case 2: return org.telegram.ui.TaqvimYordamchi.tr("qiya", "курсив", "italic");
            case 3: return org.telegram.ui.TaqvimYordamchi.tr("tagiga chizilgan", "подчёркнутый", "underline");
            case 4: return org.telegram.ui.TaqvimYordamchi.tr("ustidan chizilgan", "зачёркнутый", "strikethrough");
            case 5: return org.telegram.ui.TaqvimYordamchi.tr("yashirin", "скрытый", "spoiler");
            default: return org.telegram.ui.TaqvimYordamchi.tr("kod", "код", "mono");
        }
    }

    private void toggleAutoStyle(int kind) {
        int flag = styleFlags[kind];
        boolean turnOn = (autoStyle & flag) == 0;
        if (turnOn) {
            // mono does not mix with the other styles (same rule as the editor itself)
            if (flag == TextStyleSpan.FLAG_STYLE_MONO) {
                autoStyle = 0;
            } else {
                autoStyle &= ~TextStyleSpan.FLAG_STYLE_MONO;
            }
            autoStyle |= flag;
        } else {
            autoStyle &= ~flag;
        }
        try {
            edit.getContext().getSharedPreferences("uz_script_chip", Context.MODE_PRIVATE)
                    .edit().putInt("auto_style", autoStyle).apply();
        } catch (Throwable ignored) {
        }
        try {
            android.widget.Toast.makeText(edit.getContext(), turnOn
                    ? org.telegram.ui.TaqvimYordamchi.tr("Avto yoqildi: ", "Авто включено: ", "Auto on: ") + styleName(kind)
                    : org.telegram.ui.TaqvimYordamchi.tr("Avto o'chdi: ", "Авто выключено: ", "Auto off: ") + styleName(kind),
                    android.widget.Toast.LENGTH_SHORT).show();
        } catch (Throwable ignored) {
        }
        setStyleOpen(styleOpen);
        updateActive();
    }

    private boolean styling;

    /**
     * Every piece of text that goes into the field (a letter, a keyboard word, dictated words) gets the automatic styles at the
     * moment it is inserted, so it does not depend on the timing of the keyboard at all.
     */
    private final android.text.InputFilter styleFilter = new android.text.InputFilter() {
        @Override
        public CharSequence filter(CharSequence source, int start, int end, android.text.Spanned dest, int dstart, int dend) {
            try {
                if (autoStyle == 0 || styling || !(dest instanceof Editable) || end <= start || end - start > 2000) {
                    return null; // setText (a draft, an edited message) passes an empty dest: left as it is
                }
                int flags = 0;
                for (int k = 1; k <= 6; k++) {
                    if ((autoStyle & styleFlags[k]) != 0) {
                        flags |= styleFlags[k];
                    }
                }
                if (flags == 0) {
                    return null;
                }
                if (source instanceof android.text.Spanned) {
                    android.text.Spanned sp = (android.text.Spanned) source;
                    if (sp.getSpans(start, end, TextStyleSpan.class).length > 0
                            || sp.getSpans(start, end, ReplacementSpan.class).length > 0) {
                        return null; // already styled text or emoji
                    }
                }
                android.text.SpannableStringBuilder out = new android.text.SpannableStringBuilder(source, start, end);
                TextStyleSpan.TextStyleRun run = new TextStyleSpan.TextStyleRun();
                run.flags = flags;
                out.setSpan(new TextStyleSpan(run), 0, out.length(), android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                return out;
            } catch (Throwable t) {
                return null;
            }
        }
    };

    private void ensureFilter() {
        try {
            if (!(edit instanceof EditTextCaption)) {
                return;
            }
            android.text.InputFilter[] old = edit.getFilters();
            for (android.text.InputFilter f : old) {
                if (f == styleFilter) {
                    return;
                }
            }
            android.text.InputFilter[] now = new android.text.InputFilter[old.length + 1];
            System.arraycopy(old, 0, now, 0, old.length);
            now[old.length] = styleFilter;
            edit.setFilters(now);
        } catch (Throwable ignored) {
        }
    }

    private final Runnable recheckStyle = new Runnable() {
        @Override
        public void run() {
            recheckWordStyle();
        }
    };

    /**
     * A moment after typing: the word before the cursor must have every automatic style from its first letter. Some
     * keyboards (and the first letter after a chat was opened) rewrite the text after the change, which drops the style of
     * the first letters; this puts it back.
     */
    private void recheckWordStyle() {
        try {
            if (autoStyle == 0 || styling || converting || !(edit instanceof EditTextCaption)) {
                return;
            }
            Editable e = edit.getText();
            int cursor = edit.getSelectionStart();
            if (e == null || cursor <= 0 || cursor > e.length() || cursor != edit.getSelectionEnd()) {
                return;
            }
            int ws = cursor;
            while (ws > 0 && isWordChar(e.charAt(ws - 1))) {
                ws--;
            }
            int cs = BaseInputConnection.getComposingSpanStart(e);
            int ce = BaseInputConnection.getComposingSpanEnd(e);
            if (cs >= 0 && ce > cs && ce <= cursor + 1 && cs < ws) {
                ws = cs;
            }
            if (ws >= cursor || cursor - ws > 2000) {
                return;
            }
            TextStyleSpan[] spans = e.getSpans(ws, ws + 1, TextStyleSpan.class);
            int have = 0;
            for (TextStyleSpan sp : spans) {
                if (e.getSpanStart(sp) <= ws && e.getSpanEnd(sp) > ws) {
                    have |= sp.getStyleFlags();
                }
            }
            styling = true;
            try {
                EditTextCaption c = (EditTextCaption) edit;
                for (int k = 1; k <= 6; k++) {
                    int flag = styleFlags[k];
                    if ((autoStyle & flag) != 0 && (have & flag) == 0) {
                        c.addStyle(flag, ws, cursor);
                    }
                }
            } finally {
                styling = false;
            }
        } catch (Throwable ignored) {
        }
    }

    /** every letter that was just typed gets the chosen automatic styles */
    private void autoStyleApply(Editable e, int grew) {
        if (autoStyle == 0 || styling || converting || !(edit instanceof EditTextCaption)) {
            return;
        }
        handler.removeCallbacks(recheckStyle);
        handler.postDelayed(recheckStyle, 80);
        int start = chgStart;
        int end = chgEnd;
        if (start < 0 || end < 0) {
            return;
        }
        if (convFrom >= 0 && convEnd > convFrom) {
            start = Math.min(start, convFrom);
            end = Math.max(end, convEnd);
        }
        end = Math.min(end, e.length());
        if (end <= start) {
            return; // a deletion
        }
        int cs = BaseInputConnection.getComposingSpanStart(e);
        int ce = BaseInputConnection.getComposingSpanEnd(e);
        if (cs >= 0 && ce > cs && cs <= end && ce >= start && ce - cs <= 2000) {
            // the keyboard is writing this word (or the spoken phrase): the whole composing part gets the style, because
            // the keyboard rewrites it with every letter and the style of the earlier letters would be lost
            start = Math.min(start, cs);
            end = Math.max(end, ce);
        } else if (chgCount > 1 && !edit.isAttachedToWindow()) {
            return; // a draft that was put in before the field was shown, not typing
        }
        end = Math.min(end, e.length());
        if (start < 0 || start >= end || end - start > 2000) {
            return;
        }
        styling = true;
        try {
            EditTextCaption c = (EditTextCaption) edit;
            for (int k = 1; k <= 6; k++) {
                int flag = styleFlags[k];
                if ((autoStyle & flag) != 0) {
                    c.addStyle(flag, start, end);
                }
            }
        } catch (Throwable ignored) {
        } finally {
            styling = false;
        }
    }

    private void applyStyle(int kind) {
        if (!(edit instanceof EditTextCaption)) {
            return;
        }
        Editable all = edit.getText();
        if (all == null || all.length() == 0) {
            return;
        }
        // nothing selected: apply to the whole text (like the Cyrillic/Latin switch does)
        final boolean wholeText = edit.getSelectionStart() == edit.getSelectionEnd();
        final int cursor = edit.getSelectionEnd();
        if (wholeText) {
            edit.setSelection(0, all.length());
        }
        EditTextCaption c = (EditTextCaption) edit;
        try {
            switch (kind) {
                case 1: case 2: case 3: case 4: case 5: case 6:
                    c.toggleStyleForSelection(styleFlags[kind]);
                    break;
                case 7: c.makeSelectedUrl(); break;
                case 8: c.makeSelectedQuote(); break;
                default: break;
            }
        } catch (Throwable ignored) {
        }
        if (wholeText) {
            try {
                edit.setSelection(Math.min(Math.max(cursor, 0), edit.getText().length()));
            } catch (Throwable ignored) {
            }
        }
    }

    private void updateActive() {
        if (!(edit instanceof EditTextCaption)) {
            return;
        }
        int st = edit.getSelectionStart();
        int en = edit.getSelectionEnd();
        int cur = 0;
        Editable txt = edit.getText();
        if (st == en && txt != null) {
            st = 0;
            en = txt.length();
        }
        if (st != en) {
            try {
                cur = ((EditTextCaption) edit).getCurrentStyle(Math.min(st, en), Math.max(st, en));
            } catch (Throwable ignored) {
            }
        }
        for (int k = 1; k <= 8; k++) {
            TextView b = styleButtons[k];
            if (b == null) {
                continue;
            }
            boolean on = (cur & styleFlags[k]) != 0;
            boolean auto = k <= 6 && (autoStyle & styleFlags[k]) != 0;
            b.setTextColor(auto ? Color.WHITE : on ? 0xFF1A7FD0 : 0xFF37474F);
            b.setBackground(auto ? pill(0xFF1A7FD0, 17) : on ? pill(0xFFDCEBFB, 17) : null);
        }
    }

    /* ---------------- right pill: schedule / effect / silent ---------------- */

    private TextView optButton(Context ctx, String glyph, int color, View.OnClickListener l) {
        TextView t = new TextView(ctx);
        t.setText(glyph);
        t.setTextSize(18);
        t.setTextColor(color);
        t.setGravity(Gravity.CENTER);
        t.setOnClickListener(l);
        optsRow.addView(t, new android.widget.LinearLayout.LayoutParams(dp(40), dp(40)));
        return t;
    }

    private void showOpts() {
        if (edit.getWindowToken() == null) {
            return;
        }
        if (optsPopup == null) {
            Context ctx = edit.getContext();
            optsRow = new android.widget.LinearLayout(ctx);
            // a narrow column right above the send button, so that it covers as little of the chat as possible
            optsRow.setOrientation(android.widget.LinearLayout.VERTICAL);
            optsRow.setGravity(Gravity.CENTER_HORIZONTAL);
            optsRow.setPadding(dp(3), dp(4), dp(3), dp(4));
            optsRow.setBackground(pill(Color.WHITE, 23));
            // only the star is always there; a tap on it opens the calendar and the silent send above it, a second tap sends with an effect
            optSchedule = optButton(ctx, "\uD83D\uDCC5", 0xFF2F86D6, v -> {
                setOptsOpen(false);
                actions.schedule();
            });
            optSilent = optButton(ctx, "\uD83D\uDD15", 0xFFE0603A, v -> {
                setOptsOpen(false);
                actions.silent();
            });
            optEffect = optButton(ctx, "\u2728", 0xFF7A5AF0, v -> {
                if (!optsOpen) {
                    setOptsOpen(true);
                } else {
                    setOptsOpen(false);
                    actions.effect();
                }
            });
            optsPopup = new PopupWindow(optsRow, ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            optsPopup.setFocusable(false);
            optsPopup.setOutsideTouchable(false);
            optsPopup.setTouchable(true);
            optsPopup.setInputMethodMode(PopupWindow.INPUT_METHOD_NOT_NEEDED);
            optsPopup.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            optsPopup.setElevation(dp(6));
        }
        optSchedule.setVisibility(optsOpen && actions.canSchedule() ? View.VISIBLE : View.GONE);
        optSilent.setVisibility(optsOpen && actions.canSilent() ? View.VISIBLE : View.GONE);
        if (!optsPopup.isShowing()) {
            try {
                int[] pos = optsTarget();
                optsPopup.showAtLocation(edit.getRootView(), Gravity.TOP | Gravity.START, pos[0], pos[1]);
                lastOx = pos[0];
                lastOy = pos[1];
            } catch (Throwable ignored) {
                optsPopup = null;
            }
        } else {
            repositionOpts();
        }
    }

    private boolean optsOpen;
    private final Runnable closeOpts = () -> setOptsOpen(false);

    private void setOptsOpen(boolean open) {
        optsOpen = open;
        handler.removeCallbacks(closeOpts);
        if (open) {
            handler.postDelayed(closeOpts, 6000);
        }
        try {
            if (optSchedule != null && optSilent != null && actions != null) {
                optSchedule.setVisibility(open && actions.canSchedule() ? View.VISIBLE : View.GONE);
                optSilent.setVisibility(open && actions.canSilent() ? View.VISIBLE : View.GONE);
                optsRow.requestLayout();
                repositionOpts();
            }
        } catch (Throwable ignored) {
        }
    }

    private int[] optsTarget() {
        optsRow.measure(View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        int[] loc = new int[2];
        edit.getLocationOnScreen(loc);
        int x = edit.getRootView().getWidth() - optsRow.getMeasuredWidth() - dp(9);
        int y = loc[1] - optsRow.getMeasuredHeight() - dp(16);
        return new int[]{x, y};
    }

    private void repositionOpts() {
        try {
            int[] pos = optsTarget();
            if (pos[0] != lastOx || pos[1] != lastOy || optsRow.getMeasuredHeight() != lastOh) {
                lastOx = pos[0];
                lastOy = pos[1];
                lastOh = optsRow.getMeasuredHeight();
                optsPopup.update(pos[0], pos[1], optsRow.getMeasuredWidth(), optsRow.getMeasuredHeight());
            }
        } catch (Throwable ignored) {
        }
    }

    private void hideOpts() {
        optsOpen = false;
        handler.removeCallbacks(closeOpts);
        if (optsPopup != null) {
            try {
                optsPopup.dismiss();
            } catch (Throwable ignored) {
            }
        }
    }

    /* ---------------- automatic writing ---------------- */

    private void setAuto(int mode) {
        autoMode = mode;
        lastWord = "";
        lastRaw = "";
        lastWordStart = -1;
        try {
            edit.getContext().getSharedPreferences("uz_script_chip", Context.MODE_PRIVATE)
                    .edit().putInt("auto", mode).apply();
        } catch (Throwable ignored) {
        }
        updateChipLabel();
        try {
            android.widget.Toast.makeText(edit.getContext(),
                    mode == AUTO_NEW ? "Avto: yangi lotin yoqildi" : mode == AUTO_CYR ? "Avto: kiril yoqildi" : "Avto o'chirildi",
                    android.widget.Toast.LENGTH_SHORT).show();
        } catch (Throwable ignored) {
        }
    }

    private void updateChipLabel() {
        if (chip == null) {
            return;
        }
        chip.setText(autoMode == AUTO_NEW ? "Avto: \u015F \u00E7" : autoMode == AUTO_CYR ? "Avto: \u0410\u0431" : "\u0410\u0431 \u21C4 Ab");
        if (chipRow != null) {
            chipRow.setBackground(pill(autoMode != AUTO_OFF ? 0xFFDCEBFB : Color.WHITE, 18));
        }
    }

    private static boolean isApostropheChar(char c) {
        return c == '\'' || c == '\u2018' || c == '\u2019' || c == '\u02BB' || c == '\u02BC' || c == '`' || c == '\u00B4';
    }

    private static boolean isWordChar(char c) {
        return Character.isLetter(c) || isApostropheChar(c);
    }

    private static boolean isTypedLatin(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || isApostropheChar(c);
    }

    /** Back to plain Latin letters, so the word can be written again from the start. */
    private static String toLatin(String word) {
        int script = UzScript.detect(word);
        if (script == UzScript.NONE || script == UzScript.LAT) {
            return word;
        }
        return UzScript.convert(word, script, UzScript.LAT);
    }

    /**
     * Called after every change of the text. When one plain Latin letter was typed, the word that is being
     * written is converted again from its Latin letters (so "c" + "h" becomes ç / ч at once).
     */
    private void autoConvert(Editable e) {
        final int previous = prevLen;
        prevLen = e.length();
        if (autoMode == AUTO_OFF || converting) {
            return;
        }
        final int cursor = edit.getSelectionStart();
        if (cursor <= 0 || cursor != edit.getSelectionEnd() || cursor > e.length()) {
            return;
        }
        final int grown = e.length() - previous;
        if (grown >= 2 && grown <= 600 && !(grown == 2 && isApostropheChar(e.charAt(cursor - 1)))) {
            convertChunk(e, cursor, grown);
            return;
        }
        int ws = cursor;
        while (ws > 0 && isWordChar(e.charAt(ws - 1))) {
            ws--;
        }
        if (ws == cursor) {
            lastWord = "";
            lastRaw = "";
            lastWordStart = -1;
            return;
        }
        final String word = e.subSequence(ws, cursor).toString();
        final char typed = e.charAt(cursor - 1);

        // links, @names, #tags and /commands are left as they are
        boolean skip = false;
        if (ws > 0) {
            char p = e.charAt(ws - 1);
            skip = p == '/' || p == '@' || p == '#' || p == '_' || p == ':'
                    || (p == '.' && ws >= 2 && Character.isLetter(e.charAt(ws - 2)));
        }
        // some Uzbek keyboards have one key that types o' or g' (two characters at once)
        final int inserted = e.length() - previous;
        final boolean pair = inserted == 2 && word.length() >= 2 && isApostropheChar(typed)
                && "oOgG".indexOf(word.charAt(word.length() - 2)) >= 0;
        if (skip || (inserted != 1 && !pair) || !isTypedLatin(typed)
                || e.getSpans(ws, cursor, ReplacementSpan.class).length > 0) {
            // a paste, a deletion, a cursor jump or a non-Latin letter: only remember the word
            lastWord = word;
            lastRaw = toLatin(word);
            lastWordStart = ws;
            return;
        }

        final int tail = pair ? 2 : 1;
        final String prefix = word.substring(0, word.length() - tail);
        final String rawPrefix = (ws == lastWordStart && prefix.equals(lastWord)) ? lastRaw : toLatin(prefix);
        final String raw = rawPrefix + word.substring(word.length() - tail);
        final String converted = UzScript.convert(raw, UzScript.LAT, autoMode == AUTO_NEW ? UzScript.NEW : UzScript.CYR);
        if (!converted.equals(word)) {
            converting = true;
            try {
                BaseInputConnection.removeComposingSpans(e);
                e.replace(ws, cursor, converted);
                convFrom = ws;
                convEnd = ws + converted.length();
                edit.setSelection(Math.min(ws + converted.length(), e.length()));
            } catch (Throwable ignored) {
            } finally {
                converting = false;
            }
            prevLen = e.length();
        }
        lastWord = converted;
        lastRaw = raw;
        lastWordStart = ws;
    }

    /**
     * Several letters arrived at once (voice typing, a suggestion of the keyboard, a paste): the whole new part is written in
     * the chosen script, like the letters typed one by one.
     */
    private void convertChunk(Editable e, int cursor, int inserted) {
        int from = cursor - inserted;
        int cs = BaseInputConnection.getComposingSpanStart(e);
        int ce = BaseInputConnection.getComposingSpanEnd(e);
        if (cs >= 0 && ce == cursor && cs < ce && ce - cs <= 600) {
            from = Math.min(from, cs);
        }
        // the word that the chunk continues
        while (from > 0 && isWordChar(e.charAt(from - 1))) {
            from--;
        }
        if (from < 0 || from >= cursor) {
            return;
        }
        final String part = e.subSequence(from, cursor).toString();
        lastWord = "";
        lastRaw = "";
        lastWordStart = -1;
        if (part.contains("://") || part.contains("www.") || part.indexOf('@') >= 0 || part.indexOf('#') >= 0
                || part.indexOf('/') >= 0 || e.getSpans(from, cursor, ReplacementSpan.class).length > 0) {
            return;
        }
        if (UzScript.detect(part) != UzScript.LAT) {
            return; // already in the other script, or no letters
        }
        final String converted = UzScript.convert(part, UzScript.LAT, autoMode == AUTO_NEW ? UzScript.NEW : UzScript.CYR);
        if (converted.equals(part)) {
            return;
        }
        converting = true;
        try {
            BaseInputConnection.removeComposingSpans(e);
            e.replace(from, cursor, converted);
            convFrom = from;
            convEnd = from + converted.length();
            edit.setSelection(Math.min(from + converted.length(), e.length()));
        } catch (Throwable ignored) {
        } finally {
            converting = false;
        }
        prevLen = e.length();
    }

    /* ---------------- menu ---------------- */

    private void showMenu() {
        final Editable text = edit.getText();
        if (text == null || text.length() == 0) {
            return;
        }
        final int script = UzScript.detect(text);
        final ArrayList<String> labels = new ArrayList<>();
        final ArrayList<int[]> actions = new ArrayList<>();

        labels.add((autoMode == AUTO_NEW ? "\u2611  " : "\u2610  ") + "Avto: yangi lotin (ş ç ö ğ)");
        actions.add(new int[]{-1, AUTO_NEW});
        labels.add((autoMode == AUTO_CYR ? "\u2611  " : "\u2610  ") + "Avto: kiril");
        actions.add(new int[]{-1, AUTO_CYR});
        if (undoAfter != null && undoBefore != null && text.toString().equals(undoAfter)) {
            labels.add("↶  Qaytarish");
            actions.add(null);
        }
        switch (script) {
            case UzScript.CYR:
                labels.add("Lotinga (hozirgi)");
                actions.add(new int[]{UzScript.CYR, UzScript.LAT});
                labels.add("Yangi alifboga (ş ç ö ğ)");
                actions.add(new int[]{UzScript.CYR, UzScript.NEW});
                break;
            case UzScript.NEW:
                if (UzScript.needsNew(text)) {
                    labels.add("Hammasini yangi alifboga (sh→ş, o'→ö)");
                    actions.add(new int[]{UzScript.NEW, UzScript.NEW});
                }
                labels.add("Hozirgi lotinga");
                actions.add(new int[]{UzScript.NEW, UzScript.LAT});
                labels.add("Kirillga");
                actions.add(new int[]{UzScript.NEW, UzScript.CYR});
                break;
            default:
                if (UzScript.needsNormalize(text)) {
                    labels.add("O‘ va G‘ ni to‘g‘rilash (o' → o‘)");
                    actions.add(new int[]{UzScript.LAT, UzScript.LAT});
                }
                labels.add("Kirillga");
                actions.add(new int[]{UzScript.LAT, UzScript.CYR});
                labels.add("Yangi alifboga (ş ç ö ğ)");
                actions.add(new int[]{UzScript.LAT, UzScript.NEW});
        }

        Context ctx = edit.getContext();
        try {
            new AlertDialog.Builder(ctx)
                    .setTitle("Yozuvni o'zgartirish")
                    .setItems(labels.toArray(new String[0]), (dialog, which) -> {
                        int[] a = actions.get(which);
                        if (a == null) {
                            undo();
                        } else if (a[0] == -1) {
                            // tap the chosen one again to switch the automatic writing off
                            setAuto(autoMode == a[1] ? AUTO_OFF : a[1]);
                        } else {
                            apply(a[0], a[1]);
                        }
                    })
                    .setNegativeButton("Bekor qilish", null)
                    .show();
        } catch (Throwable ignored) {
        }
    }

    private void undo() {
        Editable e = edit.getText();
        if (e != null && undoBefore != null && e.toString().equals(undoAfter)) {
            e.replace(0, e.length(), undoBefore);
            edit.setSelection(edit.getText().length());
        }
        undoBefore = null;
        undoAfter = null;
    }

    private void apply(int from, int to) {
        Editable e = edit.getText();
        if (e == null || e.length() == 0) {
            return;
        }
        SpannableStringBuilder before = new SpannableStringBuilder(e);

        // emoji and custom emoji are spans: keep them as they are, convert only the text between
        ReplacementSpan[] protectedSpans = e.getSpans(0, e.length(), ReplacementSpan.class);
        ArrayList<int[]> ranges = new ArrayList<>();
        int pos = 0;
        ArrayList<int[]> blocked = new ArrayList<>();
        for (ReplacementSpan span : protectedSpans) {
            blocked.add(new int[]{e.getSpanStart(span), e.getSpanEnd(span)});
        }
        java.util.Collections.sort(blocked, (x, y) -> Integer.compare(x[0], y[0]));
        for (int[] b : blocked) {
            if (b[0] > pos) {
                ranges.add(new int[]{pos, b[0]});
            }
            pos = Math.max(pos, b[1]);
        }
        if (pos < e.length()) {
            ranges.add(new int[]{pos, e.length()});
        }
        // from the end, so earlier positions stay valid
        for (int i = ranges.size() - 1; i >= 0; i--) {
            int s = ranges.get(i)[0];
            int t = ranges.get(i)[1];
            String part = e.subSequence(s, t).toString();
            String out = UzScript.convert(part, from, to);
            if (!out.equals(part)) {
                e.replace(s, t, out);
            }
        }
        undoBefore = before;
        undoAfter = e.toString();
        edit.setSelection(edit.getText().length());
    }
}

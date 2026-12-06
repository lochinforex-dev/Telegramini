package org.telegram.ui.Components;

import static org.telegram.messenger.AndroidUtilities.dp;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.text.Editable;
import android.view.Gravity;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;

import org.telegram.messenger.LocaleController;
import org.telegram.messenger.NotificationCenter;

import java.util.ArrayList;
import java.util.Locale;

/**
 * Voice typing: speak, and the words are typed into the message field at the cursor.
 *  - "Avto: yangi lotin" on  -> Uzbek words come out in the new Latin (ş ç ö ğ)
 *  - "Avto: kiril" on        -> Uzbek words come out in Cyrillic
 *  - Auto off                -> plain Latin
 *  - English / Russian       -> typed as the recognizer returns them
 * Tap = start / stop. Long press = choose the language (O'zbekcha, Русский, English).
 * The sound is recognised by the phone's own speech service (Google), nothing is sent to our servers.
 */
public class UzVoice implements RecognitionListener, NotificationCenter.NotificationCenterDelegate {

    private static final int REQ_AUDIO = 7782;

    private final android.view.View root;
    private EditText edit;
    private final TextView button;
    private SpeechRecognizer recognizer;
    private boolean listening;
    private boolean wantPermission;
    private int insertStart = -1;
    private int insertLen;

    /** root = the whole input panel; the message field is looked up inside it when needed. */
    public UzVoice(Context ctx, android.view.View root) {
        this.root = root;
        button = new TextView(ctx);
        button.setText("🎤");
        button.setTextSize(20);
        button.setGravity(Gravity.CENTER);
        paint(false);
        button.setOnClickListener(v -> toggle());
        button.setOnLongClickListener(v -> {
            chooseLanguage();
            return true;
        });
    }

    public TextView view() {
        return button;
    }

    public boolean isListening() {
        return listening;
    }

    private void paint(boolean red) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(red ? 0xFFE53935 : Color.TRANSPARENT);
        d.setStroke(dp(2), red ? 0xFFE53935 : 0xFF1A7FD0);
        button.setBackground(new android.graphics.drawable.InsetDrawable(d, dp(5)));
        button.setTextColor(red ? Color.WHITE : 0xFF1A7FD0);
    }

    /* ---------------- language ---------------- */

    private SharedPrefs prefs() {
        return new SharedPrefs(button.getContext());
    }

    private static class SharedPrefs {
        final android.content.SharedPreferences p;

        SharedPrefs(Context c) {
            p = c.getSharedPreferences("uz_script_chip", Context.MODE_PRIVATE);
        }

        String lang() {
            return p.getString("voice_lang", "");
        }

        void lang(String v) {
            p.edit().putString("voice_lang", v).apply();
        }

        int auto() {
            return p.getInt("auto", 0);
        }
    }

    /** "uz", "ru" or "en". Saved choice first, otherwise the language of the app. */
    private String lang() {
        String saved = "";
        try {
            saved = prefs().lang();
        } catch (Throwable ignored) {
        }
        if (saved.length() > 0) {
            return saved;
        }
        try {
            String l = LocaleController.getInstance().getCurrentLocale().getLanguage();
            if ("ru".equals(l) || "uz".equals(l)) {
                return l;
            }
            if ("en".equals(l)) {
                return "en";
            }
        } catch (Throwable ignored) {
        }
        return "uz";
    }

    private static String tag(String lang) {
        return "ru".equals(lang) ? "ru-RU" : "en".equals(lang) ? "en-US" : "uz-UZ";
    }

    private static String name(String lang) {
        return "ru".equals(lang) ? "Русский" : "en".equals(lang) ? "English" : "O'zbekcha";
    }

    private void chooseLanguage() {
        try {
            final String[] codes = {"uz", "ru", "en"};
            final CharSequence[] labels = {"O'zbekcha", "Русский", "English"};
            int cur = 0;
            for (int i = 0; i < codes.length; i++) {
                if (codes[i].equals(lang())) {
                    cur = i;
                }
            }
            new AlertDialog.Builder(button.getContext())
                    .setTitle(tr("Ovoz tili", "Язык голоса", "Voice language"))
                    .setSingleChoiceItems(labels, cur, (d, which) -> {
                        prefs().lang(codes[which]);
                        d.dismiss();
                        toast(name(codes[which]));
                    })
                    .show();
        } catch (Throwable ignored) {
        }
    }

    private static String tr(String uz, String ru, String en) {
        try {
            String l = LocaleController.getInstance().getCurrentLocale().getLanguage();
            if ("uz".equals(l)) {
                return uz;
            }
            if ("ru".equals(l)) {
                return ru;
            }
        } catch (Throwable ignored) {
        }
        return en;
    }

    private void toast(String s) {
        try {
            Toast.makeText(button.getContext(), s, Toast.LENGTH_SHORT).show();
        } catch (Throwable ignored) {
        }
    }

    /* ---------------- start / stop ---------------- */

    private Activity activity() {
        Context c = button.getContext();
        while (c instanceof ContextWrapper) {
            if (c instanceof Activity) {
                return (Activity) c;
            }
            c = ((ContextWrapper) c).getBaseContext();
        }
        return null;
    }

    private void toggle() {
        if (listening) {
            stop();
        } else {
            start();
        }
    }

    private static EditText findEdit(android.view.View v) {
        if (v instanceof EditText) {
            return (EditText) v;
        }
        if (v instanceof android.view.ViewGroup) {
            android.view.ViewGroup g = (android.view.ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                EditText r = findEdit(g.getChildAt(i));
                if (r != null) {
                    return r;
                }
            }
        }
        return null;
    }

    private void start() {
        if (edit == null) {
            edit = findEdit(root);
        }
        Activity act = activity();
        if (act == null || edit == null) {
            return;
        }
        if (Build.VERSION.SDK_INT >= 23 && act.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            if (!wantPermission) {
                wantPermission = true;
                NotificationCenter.getGlobalInstance().addObserver(this, NotificationCenter.onRequestPermissionResultReceived);
            }
            act.requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_AUDIO);
            return;
        }
        if (!SpeechRecognizer.isRecognitionAvailable(act)) {
            toast(tr("Telefonda ovozni tanish xizmati yo'q (Google ilovasini yangilang)",
                    "На телефоне нет распознавания речи (обновите приложение Google)",
                    "Speech recognition is not available (update the Google app)"));
            return;
        }
        try {
            release();
            recognizer = SpeechRecognizer.createSpeechRecognizer(act);
            recognizer.setRecognitionListener(this);
            Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
            i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
            String t = tag(lang());
            i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, t);
            i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, t);
            i.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
            i.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3);
            i.putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, false);
            i.putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, act.getPackageName());
            Editable e = edit.getText();
            insertStart = Math.max(0, edit.getSelectionStart());
            if (e != null && insertStart > e.length()) {
                insertStart = e.length();
            }
            insertLen = 0;
            listening = true;
            paint(true);
            recognizer.startListening(i);
            toast(tr("Tinglayapman... (" + name(lang()) + ")",
                    "Слушаю... (" + name(lang()) + ")",
                    "Listening... (" + name(lang()) + ")"));
        } catch (Throwable th) {
            finish();
            toast(tr("Ovozni yoqib bo'lmadi", "Не удалось включить голос", "Could not start voice typing"));
        }
    }

    private void stop() {
        try {
            if (recognizer != null) {
                recognizer.stopListening();
            }
        } catch (Throwable ignored) {
        }
        // the final result still arrives; the button turns normal then
    }

    private void finish() {
        listening = false;
        paint(false);
        insertStart = -1;
        insertLen = 0;
    }

    public void release() {
        try {
            if (recognizer != null) {
                recognizer.cancel();
                recognizer.destroy();
            }
        } catch (Throwable ignored) {
        }
        recognizer = null;
        if (wantPermission) {
            wantPermission = false;
            try {
                NotificationCenter.getGlobalInstance().removeObserver(this, NotificationCenter.onRequestPermissionResultReceived);
            } catch (Throwable ignored) {
            }
        }
        if (listening) {
            finish();
        }
    }

    @Override
    public void didReceivedNotification(int id, int account, Object... args) {
        if (id == NotificationCenter.onRequestPermissionResultReceived && args != null && args.length >= 3
                && args[0] instanceof Integer && (Integer) args[0] == REQ_AUDIO) {
            wantPermission = false;
            try {
                NotificationCenter.getGlobalInstance().removeObserver(this, NotificationCenter.onRequestPermissionResultReceived);
            } catch (Throwable ignored) {
            }
            int[] res = (int[]) args[2];
            if (res != null && res.length > 0 && res[0] == PackageManager.PERMISSION_GRANTED) {
                start();
            } else {
                toast(tr("Mikrofonga ruxsat kerak", "Нужно разрешение на микрофон", "Microphone permission is needed"));
            }
        }
    }

    /* ---------------- results ---------------- */

    /** Uzbek only: follow the Avto mode. Other languages stay as they are. */
    private String convert(String text) {
        if (!"uz".equals(lang()) || text == null) {
            return text;
        }
        int mode;
        try {
            mode = prefs().auto();
        } catch (Throwable th) {
            mode = 0;
        }
        try {
            // one kind of apostrophe (oʻ, o’, o` -> o'), then the chosen writing system
            String lat = text;
            if (UzScript.detect(lat) == UzScript.CYR) {
                lat = UzScript.convert(lat, UzScript.CYR, UzScript.LAT);
            }
            lat = lat.replace('\u2018', '\'').replace('\u2019', '\'').replace('\u02BB', '\'')
                    .replace('\u02BC', '\'').replace('`', '\'').replace('\u00B4', '\'');
            try {
                lat = UzScript.normalizeLatin(lat);
            } catch (Throwable ignored) {
            }
            if (mode == 1) {
                return UzScript.convert(lat, UzScript.LAT, UzScript.NEW);
            }
            if (mode == 2) {
                return UzScript.convert(lat, UzScript.LAT, UzScript.CYR);
            }
            return lat;
        } catch (Throwable ignored) {
        }
        return text;
    }

    private void put(String text, boolean last) {
        if (text == null || text.length() == 0 || insertStart < 0) {
            return;
        }
        try {
            Editable e = edit.getText();
            if (e == null) {
                return;
            }
            String out = convert(text);
            int start = Math.min(insertStart, e.length());
            int end = Math.min(start + insertLen, e.length());
            // a space before the new words when the field already has text
            if (out.length() > 0 && Character.isLowerCase(out.charAt(0))) {
                int k = start - 1;
                while (k >= 0 && Character.isWhitespace(e.charAt(k))) {
                    k--;
                }
                if (k < 0 || ".!?".indexOf(e.charAt(k)) >= 0) {
                    out = Character.toUpperCase(out.charAt(0)) + out.substring(1);
                }
            }
            String lead = (start > 0 && !Character.isWhitespace(e.charAt(start - 1))) ? " " : "";
            String s = lead + out;
            e.replace(start, end, s);
            insertLen = s.length();
            edit.setSelection(Math.min(start + s.length(), e.length()));
        } catch (Throwable ignored) {
        }
    }

    private static String first(Bundle b) {
        if (b == null) {
            return null;
        }
        ArrayList<String> list = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
        return list == null || list.isEmpty() ? null : list.get(0);
    }

    @Override
    public void onPartialResults(Bundle partialResults) {
        put(first(partialResults), false);
    }

    @Override
    public void onResults(Bundle results) {
        put(first(results), true);
        finish();
    }

    @Override
    public void onError(int error) {
        boolean quiet = error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT;
        finish();
        if (quiet) {
            toast(tr("Ovoz eshitilmadi", "Голос не слышен", "Nothing heard"));
        } else if (error == 12 || error == 13) {
            toast(tr("Bu til telefonda qo'llab-quvvatlanmaydi. Uzoq bosib tilni almashtiring",
                    "Этот язык не поддерживается. Долго нажмите, чтобы сменить",
                    "This language is not supported. Long-press to change it"));
        } else if (error == SpeechRecognizer.ERROR_NETWORK || error == SpeechRecognizer.ERROR_NETWORK_TIMEOUT) {
            toast(tr("Internet kerak", "Нужен интернет", "Internet is needed"));
        } else {
            toast(tr("Ovoz xatosi (" + error + ")", "Ошибка голоса (" + error + ")", "Voice error (" + error + ")"));
        }
    }

    @Override
    public void onReadyForSpeech(Bundle params) {
    }

    @Override
    public void onBeginningOfSpeech() {
    }

    @Override
    public void onRmsChanged(float rmsdB) {
    }

    @Override
    public void onBufferReceived(byte[] buffer) {
    }

    @Override
    public void onEndOfSpeech() {
    }

    @Override
    public void onEvent(int eventType, Bundle params) {
    }
}

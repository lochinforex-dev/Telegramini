package org.telegram.ui.Cells;

import static org.telegram.messenger.AndroidUtilities.dp;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;

import org.telegram.ui.ActionBar.Theme;

/**
 * "FastMessenger Helper" row of the chat list: looks like a normal chat row
 * (round picture, name, one line of text). Tapping opens the assistant page.
 */
public class AssistantRowCell extends FrameLayout {

    public static final int HEIGHT_DP = 70;

    private final Paint dividerPaint = new Paint();
    private View clickLayer;

    private static class AvatarView extends View {
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private final Path path = new Path();

        AvatarView(Context context) {
            super(context);
            stroke.setStyle(Paint.Style.STROKE);
            stroke.setColor(0xFFFFFFFF);
            stroke.setStrokeCap(Paint.Cap.ROUND);
            stroke.setStrokeJoin(Paint.Join.ROUND);
            dot.setStyle(Paint.Style.FILL);
            dot.setColor(0xFFFFFFFF);
        }

        @Override
        protected void onDraw(Canvas c) {
            float w = getWidth();
            float h = getHeight();
            fill.setShader(new LinearGradient(0, 0, w, h, 0xFF3CCB9B, 0xFF127A62, Shader.TileMode.CLAMP));
            c.drawCircle(w / 2f, h / 2f, Math.min(w, h) / 2f, fill);
            float u = w / 54f;
            stroke.setStrokeWidth(2.6f * u);
            rect.set(13f * u, 15f * u, 41f * u, 35f * u);
            c.drawRoundRect(rect, 7f * u, 7f * u, stroke);
            path.reset();
            path.moveTo(20f * u, 35f * u);
            path.lineTo(18f * u, 41f * u);
            path.lineTo(26f * u, 35f * u);
            c.drawPath(path, stroke);
            c.drawCircle(21f * u, 25f * u, 1.7f * u, dot);
            c.drawCircle(27f * u, 25f * u, 1.7f * u, dot);
            c.drawCircle(33f * u, 25f * u, 1.7f * u, dot);
        }
    }

    private TextView title;
    private TextView sub;
    private int appliedBg = 0;

    /** The colors follow the day/night theme: a row that was built in one theme is repainted when the theme changes. */
    private void applyColors() {
        int bg = Theme.getColor(Theme.key_windowBackgroundWhite);
        if (bg == appliedBg || title == null || sub == null) {
            return;
        }
        appliedBg = bg;
        setBackgroundColor(bg);
        title.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText));
        sub.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText));
        dividerPaint.setColor(Theme.getColor(Theme.key_divider));
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        applyColors();
    }

    public AssistantRowCell(Context context) {
        super(context);
        setWillNotDraw(false);
        setBackgroundColor(Theme.getColor(Theme.key_windowBackgroundWhite));

        AvatarView avatar = new AvatarView(context);
        LayoutParams alp = new LayoutParams(dp(54), dp(54), Gravity.LEFT | Gravity.CENTER_VERTICAL);
        alp.leftMargin = dp(13);
        addView(avatar, alp);

        title = new TextView(context);
        title.setText("FastMessenger Helper");
        title.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 16);
        title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        title.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteBlackText));
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        LayoutParams tlp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.LEFT | Gravity.TOP);
        tlp.leftMargin = dp(78);
        tlp.rightMargin = dp(16);
        tlp.topMargin = dp(15);
        addView(title, tlp);

        sub = new TextView(context);
        sub.setText(org.telegram.ui.TaqvimYordamchi.tr("PDF, Word, Excel: konvertor. Internetsiz ishlaydi",
                "\u041a\u043e\u043d\u0432\u0435\u0440\u0442\u0435\u0440 PDF, Word, Excel. \u0411\u0435\u0437 \u0438\u043d\u0442\u0435\u0440\u043d\u0435\u0442\u0430",
                "PDF, Word, Excel converter. Works offline"));
        sub.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15);
        sub.setTextColor(Theme.getColor(Theme.key_windowBackgroundWhiteGrayText));
        sub.setSingleLine(true);
        sub.setEllipsize(TextUtils.TruncateAt.END);
        LayoutParams slp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.LEFT | Gravity.TOP);
        slp.leftMargin = dp(78);
        slp.rightMargin = dp(16);
        slp.topMargin = dp(38);
        addView(sub, slp);

        dividerPaint.setColor(Theme.getColor(Theme.key_divider));

        // The chat list marks this row as "not enabled" (so it is not treated as a chat), and a disabled view never gets clicks.
        // A clickable child on top receives the tap instead, and the list ignores touches that land on a clickable child.
        clickLayer = new View(context);
        clickLayer.setClickable(true);
        clickLayer.setBackground(Theme.getSelectorDrawable(false));
        addView(clickLayer, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
    }

    @Override
    public void setOnClickListener(OnClickListener l) {
        if (clickLayer != null) {
            clickLayer.setOnClickListener(l);
        } else {
            super.setOnClickListener(l);
        }
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(dp(HEIGHT_DP) + 1, MeasureSpec.EXACTLY));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        applyColors();
        super.onDraw(canvas);
        canvas.drawLine(dp(78), getHeight() - 1, getWidth(), getHeight() - 1, dividerPaint);
    }
}

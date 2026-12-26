package com.termux.app.tertap;

import android.content.Context;
import android.graphics.*;
import android.text.TextPaint;
import android.util.TypedValue;
import android.view.MotionEvent;
import android.view.View;
import com.tertap.core.document.RunStyle;
import com.tertap.core.text.TurkishTextRules;
import com.tertap.core.typography.FontState;
import com.tertap.core.typography.TertapTypography;
import com.termux.app.tertap.text.TurkishHyphenator;
import com.termux.app.tertap.text.TurkishLineBreaker;
import com.termux.app.tertap.text.TurkishLineBreaker.Line;
import com.termux.app.tertap.text.TurkishLineBreaker.Run;
import java.io.*;
import java.util.*;
import static com.termux.app.tertap.Book.*;

/** A passive paragraph owns only display metrics and ranges, never an Editable. */
final class HyphenatedParagraphView extends View {
    interface Tap { void edit(HyphenatedParagraphView view, int offset); }

    private static TurkishHyphenator patterns;
    private static synchronized TurkishHyphenator patterns(Context context) {
        if (patterns == null) {
            try (InputStream in = context.getAssets().open("hyph-tr.pat.txt")) {
                patterns = new TurkishHyphenator(in);
            } catch (IOException error) {
                throw new IllegalStateException("Missing Turkish patterns", error);
            }
        }
        return patterns;
    }

    private final TextPaint paint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TurkishLineBreaker breaker;
    private final int margin;
    private final Rect clip = new Rect();
    private List<Line> lines;
    private String display;
    private int prefix, color, lineHeight, baseline, measuredWidth, indent;
    private char alignment;
    private boolean enabled;
    private float tapX, tapY;

    HyphenatedParagraphView(Context context, Paragraph p, float size, boolean enabled,
                            FontState fontState, TertapFontManager fonts, Tap tap) {
        super(context);
        margin = margin(context);
        setPadding(0, margin / 8, 0, margin / 8);
        paint.density = getResources().getDisplayMetrics().density;
        paint.setTextLocale(TurkishTextRules.TR_LOCALE);
        breaker = new TurkishLineBreaker(patterns(context), paint::measureText);
        style(p, size, enabled, fontState, fonts);
        if (tap != null) setOnClickListener(v -> tap.edit(this, hit(tapX, tapY)));
    }

    static int margin(Context context) {
        return Math.round(context.getResources().getDisplayMetrics().density * 24);
    }

    static float scaledSp(Type type, float size) {
        float scale = type == Type.H1 ? 1.6f : type == Type.H2 ? 1.25f : 1;
        return size * scale;
    }

    static float pixels(Context context, Type type, float size) {
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, scaledSp(type, size),
            context.getResources().getDisplayMetrics());
    }

    static RunStyle runStyle(Type type) {
        return type == Type.H1 || type == Type.H2 ? RunStyle.BOLD : RunStyle.NORMAL;
    }

    void style(Paragraph p, float size, boolean hyphens, FontState fontState, TertapFontManager fonts) {
        enabled = hyphens;
        display = p.type == Type.DIVIDER ? "* * *" : p.text;
        setContentDescription(p.text);
        alignment = p.type == Type.DIVIDER ? 'C' : p.align.name().charAt(0);
        indent = p.indent ? margin : 0;
        prefix = p.type == Type.H1 ? 2 : p.type == Type.H2 ? 3 : 0;
        color = TertapTypography.textColor(fontState.getMode(), prefix != 0);
        float sp = scaledSp(p.type, size);
        paint.setTextSize(pixels(getContext(), p.type, size));
        fonts.applyToPaint(paint, fontState, runStyle(p.type), sp);
        Paint.FontMetricsInt metrics = paint.getFontMetricsInt();
        lineHeight = Math.max(1, metrics.descent - metrics.ascent);
        baseline = -metrics.ascent;
        lines = null;
        requestLayout();
        invalidate();
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int width = MeasureSpec.getSize(widthSpec);
        if (lines == null || measuredWidth != width) {
            measuredWidth = width;
            lines = breaker.wrap(display, width, indent, enabled);
        }
        int height = getPaddingTop() + lineHeight * lines.size() + getPaddingBottom();
        setMeasuredDimension(width, resolveSize(height, heightSpec));
    }

    private float x(int row, int index) {
        return lines.get(row).position(index, measuredWidth, alignment, row == lines.size() - 1);
    }

    int lineTop(int offset) {
        if (lines == null) return getPaddingTop();
        for (int row = lines.size() - 1; row >= 0; row--) {
            List<Run> runs = lines.get(row).runs;
            if (!runs.isEmpty() && runs.get(0).start <= offset)
                return getPaddingTop() + row * lineHeight;
        }
        return getPaddingTop();
    }

    @Override protected void onDraw(Canvas canvas) {
        if (lines == null) return;
        if (!canvas.getClipBounds(clip)) return;
        int first = Math.max(0, (clip.top - getPaddingTop()) / lineHeight - 1);
        int y = getPaddingTop() + baseline + first * lineHeight;
        for (int row = first; row < lines.size() && y < clip.bottom + lineHeight; row++, y += lineHeight) {
            List<Run> runs = lines.get(row).runs;
            for (int i = 0; i < runs.size(); i++) {
                Run run = runs.get(i);
                float left = x(row, i);
                paint.setColor(run.start < prefix ? 0xff777777 : color);
                canvas.drawText(display, run.start, run.end, left, y, paint);
                if (run.hyphen) canvas.drawText("-", left + run.width - paint.measureText("-"), y, paint);
            }
        }
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_UP) {
            tapX = event.getX();
            tapY = event.getY();
        }
        return super.onTouchEvent(event);
    }

    private int hit(float px, float py) {
        if (lines == null) return 0;
        int row = Math.max(0, Math.min(lines.size() - 1, (int) (py - getPaddingTop()) / lineHeight));
        List<Run> runs = lines.get(row).runs;
        int offset = 0;
        float previous = 0;
        for (int i = 0; i < runs.size(); i++) {
            Run run = runs.get(i);
            float left = x(row, i);
            if (px < left) return i == 0 || px > (previous + left) / 2 ? run.start : offset;
            previous = left + run.width;
            offset = run.end;
            if (px < previous) {
                int cut = run.start;
                while (cut < run.end) {
                    int next = display.offsetByCodePoints(cut, 1);
                    float width = paint.measureText(display, cut, next);
                    if (px < left + width / 2) break;
                    cut = next;
                    left += width;
                }
                return cut;
            }
        }
        return offset;
    }
}

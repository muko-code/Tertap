package com.termux.app.tertap;

import android.content.Context;
import android.graphics.*;
import android.os.Build;
import android.text.*;
import android.text.style.*;
import android.view.*;
import android.view.inputmethod.*;
import android.widget.EditText;
import com.tertap.core.text.TurkishTextRules;
import com.tertap.core.typography.FontState;
import com.tertap.core.typography.TertapTypography;
import static com.termux.app.tertap.Book.*;

public final class TertapParagraphEditText extends EditText {
    interface Host {
        void cursor(TertapParagraphEditText field);
        void changed(TertapParagraphEditText field, String value, int oldCursor, int newCursor);
        boolean join(TertapParagraphEditText field);
    }

    private Host host;
    private boolean editing;
    private final ForegroundColorSpan prefix = new ForegroundColorSpan(0xff777777);
    private final LeadingMarginSpan.Standard margin;
    private final Divider divider = new Divider();

    TertapParagraphEditText(Context context, Paragraph p, float size,
                            FontState fontState, TertapFontManager fonts, Host listener) {
        super(context);
        setSaveEnabled(false);
        setBackground(null);
        int dp = HyphenatedParagraphView.margin(context);
        setIncludeFontPadding(false);
        setMinHeight(0);
        setLineSpacing(0, 1);
        setLetterSpacing(0);
        margin = new LeadingMarginSpan.Standard(dp, 0);
        setPadding(0, dp / 8, 0, dp / 8);
        setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE |
            InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        setSingleLine(false);
        setHorizontallyScrolling(false);
        setImeOptions(EditorInfo.IME_FLAG_NO_EXTRACT_UI | EditorInfo.IME_FLAG_NO_ENTER_ACTION);
        setTextLocale(TurkishTextRules.TR_LOCALE);
        // Plain text only, including rich clipboard content, with Unicode NFC gate.
        setFilters(new InputFilter[]{(source, start, end, dest, dstart, dend) -> {
            // Avoid even allocating a string in the normal NFC composing path.
            int i = start;
            while (i < end && "\r\u2028\u2029\u00ad\u200b".indexOf(source.charAt(i)) < 0) i++;
            CharSequence slice = source.subSequence(start, end);
            boolean needsNfc = !TurkishTextRules.isNfc(slice);
            if (i == end && !needsNfc) return null;
            String raw = slice.toString();
            String clean = TurkishTextRules.nfc(raw.replace("\r\n", "\n").replace('\r','\n')
                .replace('\u2028','\n').replace('\u2029','\n').replace("\u00ad","").replace("\u200b",""));
            if (!raw.equals(clean)) return clean;
            return null;
        }});
        getText().append(p.text);
        style(p, size, fontState, fonts);
        host = listener;
        setOnFocusChangeListener((v, focused) -> { if (focused) listener.cursor(this); });
        addTextChangedListener(new TextWatcher() {
            int before, after;
            public void beforeTextChanged(CharSequence s, int start, int count, int added) {
                editing = true;
                before = Math.max(0, getSelectionStart());
            }
            public void onTextChanged(CharSequence s, int start, int removed, int count) {
                after = start + count;
            }
            public void afterTextChanged(Editable value) {
                editing = false;
                listener.changed(TertapParagraphEditText.this, value.toString(), before, after);
            }
        });
    }

    void style(Paragraph p, float size, FontState fontState, TertapFontManager fonts) {
        boolean h1 = p.type == Type.H1, h2 = p.type == Type.H2;
        float sp = HyphenatedParagraphView.scaledSp(p.type, size);
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, HyphenatedParagraphView.pixels(getContext(), p.type, size));
        fonts.applyToTextView(this, fontState, HyphenatedParagraphView.runStyle(p.type), sp);
        setTextColor(TertapTypography.textColor(fontState.getMode(), h1 || h2));
        Align align = p.type == Type.DIVIDER ? Align.C : p.align;
        setGravity(Gravity.TOP | (align == Align.C ? Gravity.CENTER_HORIZONTAL :
            align == Align.R ? Gravity.RIGHT : Gravity.LEFT));
        if (Build.VERSION.SDK_INT >= 23) {
            setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE);
            setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE);
        }
        if (Build.VERSION.SDK_INT >= 26) {
            setJustificationMode(align == Align.J ? Layout.JUSTIFICATION_MODE_INTER_WORD :
                Layout.JUSTIFICATION_MODE_NONE);
        }
        Editable e = getText();
        // Remove only spans owned by this editor, never composing spans.
        e.removeSpan(prefix);
        e.removeSpan(margin);
        e.removeSpan(divider);
        if (h1 || h2) e.setSpan(prefix, 0, h1 ? 2 : 3, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        if (p.indent) e.setSpan(margin, 0, e.length(), Spanned.SPAN_INCLUSIVE_INCLUSIVE);
        if (p.type == Type.DIVIDER) e.setSpan(divider, 0, 3, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    }

    @Override protected void onSelectionChanged(int start, int end) {
        super.onSelectionChanged(start, end);
        if (host != null && !editing && isFocused() && start >= 0) host.cursor(this);
    }

    @Override public boolean onTextContextMenuItem(int id) {
        if (id == android.R.id.paste && Build.VERSION.SDK_INT >= 23)
            return super.onTextContextMenuItem(android.R.id.pasteAsPlainText);
        return super.onTextContextMenuItem(id);
    }

    private boolean merge() {
        return isFocused() && getSelectionStart() == 0 && getSelectionEnd() == 0 && host.join(this);
    }

    @Override public boolean onKeyDown(int code, KeyEvent event) {
        if (code == KeyEvent.KEYCODE_DEL && merge()) return true;
        return super.onKeyDown(code, event);
    }

    @Override public InputConnection onCreateInputConnection(EditorInfo info) {
        InputConnection base = super.onCreateInputConnection(info);
        if (base == null) return null;
        return new InputConnectionWrapper(base, false) {
            @Override public boolean deleteSurroundingText(int before, int after) {
                return (before > 0 && after == 0 && merge()) || super.deleteSurroundingText(before, after);
            }

            @Override public boolean deleteSurroundingTextInCodePoints(int before, int after) {
                if (before > 0 && after == 0 && merge()) return true;
                return Build.VERSION.SDK_INT >= 24 && super.deleteSurroundingTextInCodePoints(before, after);
            }
        };
    }

    private static final class Divider extends ReplacementSpan {
        @Override public int getSize(Paint paint, CharSequence s, int start, int end, Paint.FontMetricsInt metrics) {
            return Math.round(paint.measureText("* * *"));
        }
        @Override public void draw(Canvas canvas, CharSequence s, int start, int end,
                                   float x, int top, int y, int bottom, Paint paint) {
            canvas.drawText("* * *", x, y, paint);
        }
    }
}

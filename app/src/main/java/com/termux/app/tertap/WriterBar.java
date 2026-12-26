package com.termux.app.tertap;

import android.graphics.Typeface;
import android.view.*;
import android.widget.*;
import androidx.viewpager.widget.*;
import androidx.core.widget.TextViewCompat;
import com.termux.R;
import com.termux.shared.termux.extrakeys.ExtraKeysView;
import static com.termux.app.tertap.Book.*;

final class WriterBar extends PagerAdapter {
    private final TertapKeyAction[] slots;
    private final View[] buttons;
    private final ImageView alignment;
    private final TextView indent;
    private final WriterActivity owner;
    final ViewPager pager;
    EditText input;
    TextView promptPrefix;
    TextView hintOverlay;
    View suggestionArea;
    HorizontalScrollView suggestionScroll;
    LinearLayout suggestionRow;
    TextView feedbackView;
    private Paragraph selected;
    private String feedbackMsg;
    static final int HISTORY_MAX = 15;
    static final int SUGGESTION_MAX = 5;
    final java.util.ArrayList<String> history = new java.util.ArrayList<>();
    private int historyPos;
    private String draft = "";
    private boolean navigatingHistory;

    WriterBar(WriterActivity owner) {
        this.owner = owner;
        slots = TertapKeyAction.slots(owner.prefs.getString("lastKey", ""));
        buttons = new View[slots.length];
        alignment = new ImageView(owner);
        alignment.setScaleType(ImageView.ScaleType.CENTER);
        indent = new androidx.appcompat.widget.AppCompatTextView(owner);
        pager = owner.findViewById(R.id.terminal_toolbar_view_pager);
        pager.setSaveEnabled(false);
        pager.setAdapter(this);
        pager.addOnPageChangeListener(new ViewPager.SimpleOnPageChangeListener() {
            @Override public void onPageSelected(int index) {
                if (index == 1 && input != null) {
                    if (owner.editorView != null) owner.editorView.finishComposingAndBlur();
                    owner.keyboard(input);
                } else {
                    if (input != null) input.clearFocus();
                    if (owner.book != null && owner.book.status == Status.ACTIVE && owner.editorView != null) {
                        owner.editorView.requestFocus();
                    } else {
                        owner.hideKeyboard();
                    }
                }
            }
        });
    }

    @Override public int getCount() { return 2; }
    @Override public boolean isViewFromObject(View v, Object item) { return v == item; }
    @Override public void destroyItem(ViewGroup parent, int position, Object item) {
        parent.removeView((View) item);
    }

    @Override public Object instantiateItem(ViewGroup parent, int position) {
        LayoutInflater inflater = owner.getLayoutInflater();
        if (position == 1) {
            View container = inflater.inflate(R.layout.view_terminal_toolbar_text_input, parent, false);
            promptPrefix = container.findViewById(R.id.command_prompt_prefix);
            hintOverlay = container.findViewById(R.id.command_hint_overlay);
            input = container.findViewById(R.id.terminal_toolbar_text_input);
            suggestionArea = container.findViewById(R.id.command_suggestion_area);
            suggestionScroll = container.findViewById(R.id.command_suggestion_scroll);
            suggestionRow = container.findViewById(R.id.command_suggestion_row);
            feedbackView = container.findViewById(R.id.command_feedback);
            if (promptPrefix != null) promptPrefix.setText("~$ ");
            if (hintOverlay != null) {
                hintOverlay.setText(buildCommandHint());
                hintOverlay.setVisibility(input.length() == 0 ? View.VISIBLE : View.GONE);
            }
            // The strip scrolls horizontally inside a horizontally swiping pager: keep the gesture.
            suggestionScroll.setOnTouchListener((v, ev) -> {
                v.getParent().requestDisallowInterceptTouchEvent(true);
                return false;
            });
            input.addTextChangedListener(new android.text.TextWatcher() {
                @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
                @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                    if (hintOverlay != null) {
                        hintOverlay.setVisibility(s == null || s.length() == 0 ? View.VISIBLE : View.GONE);
                    }
                    if (!navigatingHistory) historyPos = history.size();
                    refreshSuggestions(s == null ? "" : s.toString());
                }
                @Override public void afterTextChanged(android.text.Editable s) {}
            });
            input.setOnEditorActionListener((v, action, event) -> {
                if (event != null && event.getAction() != KeyEvent.ACTION_DOWN) return true;
                runCommandLine();
                return true;
            });
            container.findViewById(R.id.command_history_up).setOnClickListener(v -> historyStep(-1));
            container.findViewById(R.id.command_history_down).setOnClickListener(v -> historyStep(1));
            container.findViewById(R.id.command_run).setOnClickListener(v -> runCommandLine());
            parent.addView(container);
            return container;
        }
        ExtraKeysView grid = (ExtraKeysView) inflater.inflate(R.layout.view_terminal_toolbar_extra_keys, parent, false);
        grid.setRowCount(2);
        grid.setColumnCount(7);
        for (int i = 0; i < slots.length; i++) {
            TertapKeyAction item = slots[i];
            View key;
            if (item == TertapKeyAction.ALIGN) {
                key = alignment;
            } else {
                TextView label = item == TertapKeyAction.INDENT ? indent :
                    new androidx.appcompat.widget.AppCompatTextView(owner);
                label.setText(item.label);
                label.setTextColor(0xffffffff);
                label.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
                label.setGravity(Gravity.CENTER);
                label.setSingleLine();
                label.setHorizontallyScrolling(false);
                label.setPadding(2, 0, 2, 0);
                TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(label, 8, 14,
                    1, android.util.TypedValue.COMPLEX_UNIT_SP);
                key = label;
            }
            buttons[i] = key;
            key.setBackgroundResource(android.R.drawable.list_selector_background);
            final int index = i;
            key.setOnClickListener(v -> owner.key(index));
            GridLayout.LayoutParams params = new GridLayout.LayoutParams(
                GridLayout.spec(i / 7, GridLayout.FILL, 1f), GridLayout.spec(i % 7, GridLayout.FILL, 1f));
            params.width = params.height = 0;
            grid.addView(key, params);
        }
        highlight(selected);
        parent.addView(grid);
        return grid;
    }

    private void haptic(View v, int kind) {
        if (v != null) v.performHapticFeedback(kind);
    }

    /** Runs the current `Komut~$` text; keeps/restores the text when the command was rejected. */
    void runCommandLine() {
        if (input == null) return;
        String cmd = input.getText().toString().trim();
        if (cmd.isEmpty()) return;
        haptic(input, HapticFeedbackConstants.KEYBOARD_TAP);
        pushHistory(cmd);
        input.getText().clear();
        pager.setCurrentItem(0, false);
        owner.pendingPrefill = null;
        boolean ok = owner.command(cmd);
        String again = owner.pendingPrefill;
        if (again != null) {
            String msg = feedbackMsg;
            prefillCommand(again);
            showFeedback(msg);
        } else if (!ok) {
            String msg = feedbackMsg;
            prefillCommand(cmd);
            showFeedback(msg);
        }
    }

    void pushHistory(String cmd) {
        history.remove(cmd);
        history.add(cmd);
        while (history.size() > HISTORY_MAX) history.remove(0);
        historyPos = history.size();
    }

    /** `▲` (-1) / `▼` (+1): walks the last 15 commands; `▼` past the newest restores the unsent draft. */
    void historyStep(int direction) {
        if (input == null || history.isEmpty()) return;
        if (historyPos == history.size()) draft = input.getText().toString();
        int next = Math.max(0, Math.min(history.size(), historyPos + direction));
        if (next == historyPos) return;
        historyPos = next;
        String text = historyPos == history.size() ? draft : history.get(historyPos);
        navigatingHistory = true;
        try {
            input.setText(text);
            input.setSelection(text.length());
        } finally {
            navigatingHistory = false;
        }
        haptic(input, HapticFeedbackConstants.CLOCK_TICK);
    }

    /** Shows [message] in the strip row above the command line (null/empty clears it). */
    void showFeedback(String message) {
        if (feedbackView == null) return;
        if (message == null || message.isEmpty()) {
            feedbackMsg = null;
            refreshSuggestions(input == null ? "" : input.getText().toString());
            return;
        }
        feedbackMsg = message;
        feedbackView.setText(message);
        feedbackView.setVisibility(View.VISIBLE);
        suggestionScroll.setVisibility(View.GONE);
        suggestionArea.setVisibility(View.VISIBLE);
    }

    /** Rebuilds the live suggestion strip for [text] (GONE when empty); never takes focus. */
    void refreshSuggestions(String text) {
        if (suggestionArea == null) return;
        feedbackMsg = null;
        feedbackView.setVisibility(View.GONE);
        suggestionRow.removeAllViews();
        java.util.List<TertapCommandRegistry.Entry> hits =
            TertapCommandRegistry.suggest(text, SUGGESTION_MAX);
        if (hits.isEmpty()) {
            suggestionScroll.setVisibility(View.GONE);
            suggestionArea.setVisibility(View.GONE);
            return;
        }
        float density = owner.getResources().getDisplayMetrics().density;
        for (int i = 0; i < hits.size(); i++) {
            TertapCommandRegistry.Entry e = hits.get(i);
            if (i > 0) {
                TextView sep = new TextView(owner);
                sep.setText("│");
                sep.setTextColor(0xFF1F1F1D);
                sep.setTextSize(12);
                sep.setFocusable(false);
                suggestionRow.addView(sep);
            }
            TextView chip = new TextView(owner);
            chip.setText(e.display);
            chip.setTypeface(Typeface.MONOSPACE);
            chip.setTextSize(12);
            chip.setTextColor(0xFFE5E2DC);
            chip.setSingleLine(true);
            chip.setGravity(Gravity.CENTER_VERTICAL);
            chip.setFocusable(false);
            chip.setFocusableInTouchMode(false);
            chip.setClickable(true);
            chip.setPadding(Math.round(8 * density), 0, Math.round(8 * density), 0);
            chip.setTag(e);
            chip.setOnClickListener(v -> {
                haptic(v, HapticFeedbackConstants.CLOCK_TICK);
                if (input == null) return;
                input.setText(e.fill);
                input.setSelection(input.length());
            });
            suggestionRow.addView(chip, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        suggestionScroll.setVisibility(View.VISIBLE);
        suggestionArea.setVisibility(View.VISIBLE);
        suggestionScroll.scrollTo(0, 0);
    }

    void commands() {
        pager.setCurrentItem(1, true);
        if (input != null) owner.keyboard(input);
    }

    /** Switches bottom bar to `Komut~$`, fills [text], places caret at end, and focuses input without running it. */
    void prefillCommand(String text) {
        if (text == null) return;
        pager.setCurrentItem(1, false);
        if (input != null) {
            input.setText(text);
            input.setSelection(text.length());
            owner.keyboard(input);
        }
    }

    TertapKeyAction at(int index) { return slots[index]; }

    void lastKey(TertapKeyAction action) {
        if (!TertapKeyAction.CHOICES.contains(action)) return;
        owner.prefs.edit().putString("lastKey", action.name()).apply();
        int last = slots.length - 1;
        slots[last] = action;
        if (buttons[last] != null) ((TextView) buttons[last]).setText(action.label);
    }

    void highlight(Paragraph p) {
        selected = p;
        if (buttons[0] == null) return;
        boolean active = p != null && p.indent;
        if (indent.isSelected() != active) {
            indent.setSelected(active);
            if (active) indent.setBackgroundColor(0xff262626);
            else indent.setBackgroundResource(android.R.drawable.list_selector_background);
        }
        Align mode = p == null ? Align.J : p.align;
        if (alignment.getTag() == mode && alignment.isSelected() == (p != null)) return;
        alignment.setTag(mode);
        alignment.setSelected(p != null);
        alignment.setBackgroundColor(p == null ? 0xff000000 : 0xff262626);
        switch (mode) {
            case L: icon(R.drawable.align_l, "Sola yaslı"); break;
            case C: icon(R.drawable.align_c, "Ortalanmış"); break;
            case R: icon(R.drawable.align_r, "Sağa yaslı"); break;
            default: icon(R.drawable.align_j, "İki yana yaslı");
        }
    }

    private void icon(int id, String label) {
        alignment.setImageResource(id);
        alignment.setContentDescription("Hizalama, " + label);
    }

    /**
     * Builds the novel-style single-line hint: `“Rehber için [rehber] yaz [enter ↵]”`
     * using clean [PillSpan] (`ReplacementSpan`) pills so spans never clip.
     */
    CharSequence buildCommandHint() {
        float density = owner.getResources().getDisplayMetrics().density;
        android.text.SpannableStringBuilder sb = new android.text.SpannableStringBuilder();
        int muted = 0xFF55524C;

        int s0 = sb.length();
        sb.append("“Rehber için ");
        sb.setSpan(new android.text.style.ForegroundColorSpan(muted), s0, sb.length(),
            android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);

        int s1 = sb.length();
        sb.append("rehber");
        sb.setSpan(new PillSpan(0xFF161614, 0xFFE5E2DC, 0, density, 4f, 0f), s1, sb.length(),
            android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);

        int s2 = sb.length();
        sb.append(" yaz ");
        sb.setSpan(new android.text.style.ForegroundColorSpan(muted), s2, sb.length(),
            android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);

        int s3 = sb.length();
        sb.append("enter ↵");
        sb.setSpan(new PillSpan(0xFF0E0E0D, 0xFFE5E2DC, 0xFF1F1F1D, density, 5f, 0f), s3, sb.length(),
            android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);

        int s4 = sb.length();
        sb.append("”");
        sb.setSpan(new android.text.style.ForegroundColorSpan(muted), s4, sb.length(),
            android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);

        return sb;
    }

    static final class PillSpan extends android.text.style.ReplacementSpan {
        private final int bgColor;
        private final int textColor;
        private final int borderColor;
        private final float strokePx;
        private final float padHPx;
        private final float padVPx;
        final float radiusDp;
        private final float radiusPx;
        private final android.graphics.RectF rect = new android.graphics.RectF();

        PillSpan(int bgColor, int textColor, int borderColor, float density, float padHDp, float radiusDp) {
            this.bgColor = bgColor;
            this.textColor = textColor;
            this.borderColor = borderColor;
            this.strokePx = Math.max(1f, density);
            this.padHPx = padHDp * density;
            this.padVPx = 1.5f * density;
            this.radiusDp = radiusDp;
            this.radiusPx = radiusDp * density;
        }

        @Override public int getSize(android.graphics.Paint paint, CharSequence text, int start, int end,
                                     android.graphics.Paint.FontMetricsInt fm) {
            return Math.round(paint.measureText(text, start, end) + padHPx * 2f);
        }

        @Override public void draw(android.graphics.Canvas canvas, CharSequence text, int start, int end,
                                   float x, int top, int y, int bottom, android.graphics.Paint paint) {
            float textW = paint.measureText(text, start, end);
            android.graphics.Paint.FontMetrics fm = paint.getFontMetrics();
            rect.set(x, y + fm.ascent - padVPx, x + textW + padHPx * 2f, y + fm.descent + padVPx);

            int prevColor = paint.getColor();
            android.graphics.Paint.Style prevStyle = paint.getStyle();
            float prevStroke = paint.getStrokeWidth();

            paint.setStyle(android.graphics.Paint.Style.FILL);
            paint.setColor(bgColor);
            if (radiusPx <= 0f) canvas.drawRect(rect, paint);
            else canvas.drawRoundRect(rect, radiusPx, radiusPx, paint);

            if (borderColor != 0) {
                paint.setStyle(android.graphics.Paint.Style.STROKE);
                paint.setStrokeWidth(strokePx);
                paint.setColor(borderColor);
                if (radiusPx <= 0f) canvas.drawRect(rect, paint);
                else canvas.drawRoundRect(rect, radiusPx, radiusPx, paint);
            }

            paint.setStyle(android.graphics.Paint.Style.FILL);
            paint.setColor(textColor);
            canvas.drawText(text, start, end, x + padHPx, y, paint);

            paint.setColor(prevColor);
            paint.setStyle(prevStyle);
            paint.setStrokeWidth(prevStroke);
        }
    }
}

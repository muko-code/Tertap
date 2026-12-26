package com.termux.app.tertap;

import android.app.Dialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.StateListDrawable;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.widget.NestedScrollView;
import com.termux.R;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * `~/rehber` — flat Termux/TUI command index opened by `rehber` / `yardım` / `?`.
 *
 * - Pure AMOLED (`#080808`), `0dp` corners, no drag-handle pill, top `1dp` `#2A2A2A` border
 *   matching `Yazma ayarları` (`terminal_dialog.xml`).
 * - Panel height is strictly `WRAP_CONTENT`; the scrollable list container caps itself at ~68%
 *   of screen height (`MaxHeightNestedScrollView`, no `layout_weight="1"`, no `fillViewport`).
 * - Collapsible accordion categories immediately trigger `requestLayout()` on toggle so there is
 *   never dead black space at the bottom when categories are collapsed.
 * - Live TR/ASCII-folded filter row narrows commands and auto-expands matching categories.
 * - Tapping a command closes the sheet and prefills `Komut~$` without auto-executing it.
 */
final class CommandGuideSheet extends Dialog {

    interface OnCommandSelected {
        void onSelect(String fillText);
    }

    /** Scroll container that wraps content tightly and only caps at [maxHeightPx]. */
    static final class MaxHeightNestedScrollView extends NestedScrollView {
        final int maxHeightPx;

        MaxHeightNestedScrollView(Context context, int maxHeightPx) {
            super(context);
            this.maxHeightPx = maxHeightPx;
            setFillViewport(false);
        }

        @Override protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            int capped = maxHeightPx > 0
                ? MeasureSpec.makeMeasureSpec(maxHeightPx, MeasureSpec.AT_MOST)
                : heightMeasureSpec;
            super.onMeasure(widthMeasureSpec, capped);
        }
    }

    /** One collapsible category block: header + body rows (+ non-clickable tips for shortcuts). */
    static final class Section {
        final TertapCommandRegistry.Category category;
        boolean expanded;
        View headerView;
        TextView chevronView;
        LinearLayout bodyView;
        final List<View> rows = new ArrayList<>();
        final List<TertapCommandRegistry.Entry> entries = new ArrayList<>();
        final List<View> tips = new ArrayList<>();
        View divider;

        Section(TertapCommandRegistry.Category category, boolean initiallyExpanded) {
            this.category = category;
            this.expanded = initiallyExpanded;
        }
    }

    static final int COLOR_BG = 0xFF000000;
    static final int COLOR_PANEL = 0xFF080808;
    static final int COLOR_TOP_BORDER = 0xFF2A2A2A; // matches Yazma ayarları (terminal_dialog.xml 1dp #2A2A2A)
    static final int COLOR_HAIRLINE = 0xFF1F1F1D;
    static final int COLOR_PRESSED = 0xFF141413;
    static final int COLOR_INK = 0xFFE5E2DC;
    static final int COLOR_DESC = 0xFF7C7972;
    static final int COLOR_LABEL = 0xFF55524C;
    static final int COLOR_BRASS = 0xFFC49A6C;

    private final List<Section> sections = new ArrayList<>();
    private final Map<String, View> commandRows = new LinkedHashMap<>();
    private final List<View> tipRows = new ArrayList<>();
    private final LinearLayout panel;
    private final View topBorder;
    private final MaxHeightNestedScrollView scrollView;
    private final LinearLayout scrollContent;
    private final TextView titleView;
    private final TextView closeButton;
    private final EditText filterInput;
    private final TextView emptyView;

    CommandGuideSheet(Context context, OnCommandSelected onSelect) {
        super(context, R.style.TertapGuideSheet);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        setCancelable(true);
        setCanceledOnTouchOutside(true);

        float density = context.getResources().getDisplayMetrics().density;
        int screenH = context.getResources().getDisplayMetrics().heightPixels;
        int screenW = context.getResources().getDisplayMetrics().widthPixels;
        int hairline = Math.max(1, Math.round(density * 0.5f));
        int topBorderPx = Math.max(1, Math.round(density)); // 1dp, same as Yazma ayarları

        FrameLayout root = new FrameLayout(context);
        root.setBackgroundColor(Color.TRANSPARENT);
        root.setOnClickListener(v -> dismiss());

        panel = new LinearLayout(context);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setClickable(true);
        panel.setBackground(new ColorDrawable(COLOR_PANEL)); // flat 0dp corners, no shadow

        // Top 1dp border matching Yazma ayarları (#2A2A2A); no drag-handle pill.
        topBorder = new View(context);
        topBorder.setBackgroundColor(COLOR_TOP_BORDER);
        panel.addView(topBorder, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, topBorderPx));

        // Header: `~/rehber` .................. `[ESC]`
        LinearLayout header = new LinearLayout(context);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(density, 16), 0, dp(density, 4), 0);

        titleView = new TextView(context);
        titleView.setText("~/rehber");
        titleView.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        titleView.setTextSize(14f);
        titleView.setTextColor(COLOR_INK);
        titleView.setSingleLine(true);
        header.addView(titleView, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        closeButton = new TextView(context);
        closeButton.setText("[ESC]");
        closeButton.setContentDescription("Kapat");
        closeButton.setTypeface(Typeface.MONOSPACE);
        closeButton.setTextSize(12f);
        closeButton.setTextColor(COLOR_DESC);
        closeButton.setGravity(Gravity.CENTER);
        closeButton.setPadding(dp(density, 12), 0, dp(density, 12), 0);
        closeButton.setBackground(pressDrawable());
        closeButton.setOnClickListener(v -> dismiss());
        header.addView(closeButton, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, dp(density, 42)));
        panel.addView(header, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(density, 42)));
        panel.addView(line(context, hairline));

        // Filter row
        LinearLayout filterRow = new LinearLayout(context);
        filterRow.setOrientation(LinearLayout.HORIZONTAL);
        filterRow.setGravity(Gravity.CENTER_VERTICAL);
        filterRow.setPadding(dp(density, 16), 0, dp(density, 16), 0);
        TextView slash = new TextView(context);
        slash.setText("/ ");
        slash.setTypeface(Typeface.MONOSPACE);
        slash.setTextSize(13f);
        slash.setTextColor(COLOR_LABEL);
        filterRow.addView(slash);
        filterInput = new EditText(context);
        filterInput.setHint("filtre...");
        filterInput.setHintTextColor(COLOR_LABEL);
        filterInput.setTextColor(COLOR_INK);
        filterInput.setTypeface(Typeface.MONOSPACE);
        filterInput.setTextSize(13f);
        filterInput.setSingleLine(true);
        filterInput.setBackground(null);
        filterInput.setPadding(0, 0, 0, 0);
        filterInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        filterInput.setImeOptions(EditorInfo.IME_ACTION_DONE | EditorInfo.IME_FLAG_NO_FULLSCREEN);
        filterRow.addView(filterInput, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        panel.addView(filterRow, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(density, 36)));
        panel.addView(line(context, hairline));

        // Scrollable list with maxHeight (~68% of screen), strictly WRAP_CONTENT (no weight, no fillViewport).
        int maxListHeight = screenH > 0 ? Math.round(screenH * 0.68f) : 0;
        scrollView = new MaxHeightNestedScrollView(context, maxListHeight);
        scrollView.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
        scrollView.setVerticalScrollBarEnabled(true);

        scrollContent = new LinearLayout(context);
        scrollContent.setOrientation(LinearLayout.VERTICAL);
        int baseBottomPad = dp(density, 14); // 12dp–16dp clean bottom inset
        scrollContent.setPadding(0, 0, 0, baseBottomPad);

        int maxCmdWidth = Math.round(screenW * 0.58f);
        List<TertapCommandRegistry.Category> categories = TertapCommandRegistry.categories();
        for (int idx = 0; idx < categories.size(); idx++) {
            TertapCommandRegistry.Category category = categories.get(idx);
            Section section = new Section(category, idx == 0);
            if (idx > 0) {
                section.divider = line(context, hairline);
                scrollContent.addView(section.divider);
            }

            LinearLayout secHeader = new LinearLayout(context);
            secHeader.setOrientation(LinearLayout.HORIZONTAL);
            secHeader.setGravity(Gravity.CENTER_VERTICAL);
            secHeader.setPadding(dp(density, 16), dp(density, 11), dp(density, 16), dp(density, 11));
            secHeader.setBackground(pressDrawable());

            TextView chevron = new TextView(context);
            chevron.setTypeface(Typeface.MONOSPACE);
            chevron.setTextSize(11f);
            chevron.setTextColor(COLOR_LABEL);
            chevron.setText(section.expanded ? "▾ " : "▸ ");
            secHeader.addView(chevron, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            TextView label = new TextView(context);
            label.setText(category.label);
            label.setTypeface(Typeface.MONOSPACE);
            label.setTextSize(11f);
            label.setLetterSpacing(0.16f);
            label.setTextColor(COLOR_LABEL);
            label.setSingleLine(true);
            secHeader.addView(label, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            LinearLayout body = new LinearLayout(context);
            body.setOrientation(LinearLayout.VERTICAL);
            body.setVisibility(section.expanded ? View.VISIBLE : View.GONE);
            body.setPadding(0, 0, 0, dp(density, 4));

            for (TertapCommandRegistry.Entry entry : TertapCommandRegistry.entriesOf(category)) {
                View row = buildRow(context, entry, density, maxCmdWidth, onSelect);
                section.rows.add(row);
                section.entries.add(entry);
                commandRows.put(entry.display, row);
                body.addView(row, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            }
            if (category == TertapCommandRegistry.Category.KISAYOLLAR) {
                for (String tip : TertapCommandRegistry.tips()) {
                    TextView t = new TextView(context);
                    t.setTypeface(Typeface.MONOSPACE);
                    t.setTextSize(11.5f);
                    t.setTextColor(COLOR_LABEL);
                    t.setText("# " + tip);
                    t.setClickable(false);
                    t.setFocusable(false);
                    t.setPadding(dp(density, 16), dp(density, 5), dp(density, 16), dp(density, 5));
                    section.tips.add(t);
                    tipRows.add(t);
                    body.addView(t, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                }
            }

            section.headerView = secHeader;
            section.chevronView = chevron;
            section.bodyView = body;
            secHeader.setOnClickListener(v -> toggleSection(section));

            scrollContent.addView(secHeader, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            scrollContent.addView(body, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            sections.add(section);
        }

        emptyView = new TextView(context);
        emptyView.setText("eşleşme yok");
        emptyView.setTypeface(Typeface.MONOSPACE);
        emptyView.setTextSize(12f);
        emptyView.setTextColor(COLOR_LABEL);
        emptyView.setPadding(dp(density, 16), dp(density, 14), dp(density, 16), dp(density, 6));
        emptyView.setVisibility(View.GONE);
        scrollContent.addView(emptyView);

        scrollView.addView(scrollContent, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        panel.addView(scrollView, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // WRAP_CONTENT bottom-anchored panel: never leaves dead black space when collapsed.
        FrameLayout.LayoutParams panelLp = new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        root.addView(panel, panelLp);

        ViewCompat.setOnApplyWindowInsetsListener(root, (v, insets) -> {
            Insets nav = insets.getInsets(WindowInsetsCompat.Type.navigationBars()
                | WindowInsetsCompat.Type.displayCutout());
            scrollContent.setPadding(0, 0, 0, baseBottomPad + nav.bottom);
            relayoutPanel();
            return insets;
        });

        filterInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {
                applyFilter(s == null ? "" : s.toString());
            }
            @Override public void afterTextChanged(Editable s) {}
        });

        setContentView(root, new ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        Window window = getWindow();
        if (window != null) {
            window.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT);
            window.setGravity(Gravity.BOTTOM);
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN
                | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        }
    }

    private void toggleSection(Section section) {
        section.expanded = !section.expanded;
        section.chevronView.setText(section.expanded ? "▾ " : "▸ ");
        section.bodyView.setVisibility(section.expanded ? View.VISIBLE : View.GONE);
        relayoutPanel();
    }

    private void relayoutPanel() {
        scrollContent.requestLayout();
        scrollView.requestLayout();
        panel.requestLayout();
    }

    private View buildRow(Context context, TertapCommandRegistry.Entry entry, float density,
                          int maxCmdWidth, OnCommandSelected onSelect) {
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.TOP);
        row.setPadding(dp(density, 16), dp(density, 8), dp(density, 16), dp(density, 8));
        row.setBackground(pressDrawable());
        row.setClickable(true);

        TextView cmd = new TextView(context);
        cmd.setTypeface(Typeface.MONOSPACE);
        cmd.setTextSize(13f);
        cmd.setTextColor(COLOR_INK);
        cmd.setText(entry.display);
        cmd.setMaxWidth(maxCmdWidth);
        cmd.setSingleLine(false);
        cmd.setMaxLines(2);
        row.addView(cmd, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView desc = new TextView(context);
        desc.setTypeface(Typeface.MONOSPACE);
        desc.setTextSize(11.5f);
        desc.setTextColor(COLOR_DESC);
        desc.setText(entry.description);
        desc.setMaxLines(2);
        desc.setEllipsize(TextUtils.TruncateAt.END);
        desc.setGravity(Gravity.END);
        LinearLayout.LayoutParams descLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        descLp.leftMargin = dp(density, 12);
        descLp.topMargin = dp(density, 1);
        row.addView(desc, descLp);

        row.setOnClickListener(v -> {
            dismiss();
            if (onSelect != null) onSelect.onSelect(entry.fill);
        });
        return row;
    }

    private void applyFilter(String filter) {
        boolean filtering = !TertapCommandRegistry.fold(filter).trim().isEmpty();
        int visibleTotal = 0;
        boolean firstShown = true;
        for (Section s : sections) {
            int visible = 0;
            for (int i = 0; i < s.rows.size(); i++) {
                boolean show = TertapCommandRegistry.matchesFilter(s.entries.get(i), filter);
                s.rows.get(i).setVisibility(show ? View.VISIBLE : View.GONE);
                if (show) visible++;
            }
            for (View tip : s.tips) tip.setVisibility(filtering ? View.GONE : View.VISIBLE);
            boolean showSection = !filtering || visible > 0;
            s.headerView.setVisibility(showSection ? View.VISIBLE : View.GONE);
            if (s.divider != null) {
                s.divider.setVisibility(showSection && !firstShown ? View.VISIBLE : View.GONE);
            }
            if (filtering) {
                s.chevronView.setText(visible > 0 ? "▾ " : "▸ ");
                s.bodyView.setVisibility(visible > 0 ? View.VISIBLE : View.GONE);
            } else {
                s.chevronView.setText(s.expanded ? "▾ " : "▸ ");
                s.bodyView.setVisibility(s.expanded ? View.VISIBLE : View.GONE);
            }
            if (showSection) firstShown = false;
            visibleTotal += visible;
        }
        emptyView.setVisibility(filtering && visibleTotal == 0 ? View.VISIBLE : View.GONE);
        relayoutPanel();
    }

    private static StateListDrawable pressDrawable() {
        StateListDrawable states = new StateListDrawable();
        states.addState(new int[]{android.R.attr.state_pressed}, new ColorDrawable(COLOR_PRESSED));
        states.addState(new int[]{}, new ColorDrawable(Color.TRANSPARENT));
        return states;
    }

    private static View line(Context context, int heightPx) {
        View line = new View(context);
        line.setBackgroundColor(COLOR_HAIRLINE);
        line.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, heightPx));
        return line;
    }

    private static int dp(float density, int value) {
        return Math.round(value * density);
    }

    // --------------------------------------------------- package-private test accessors

    int sectionCount() { return sections.size(); }
    Section section(int index) { return sections.get(index); }
    boolean isSectionExpanded(int index) { return sections.get(index).expanded; }
    View sectionHeaderView(int index) { return sections.get(index).headerView; }
    View sectionBodyView(int index) { return sections.get(index).bodyView; }
    TextView sectionChevronView(int index) { return sections.get(index).chevronView; }
    View commandRowView(String display) { return commandRows.get(display); }
    List<View> tipRowViews() { return tipRows; }
    TextView titleView() { return titleView; }
    TextView closeButton() { return closeButton; }
    EditText filterInput() { return filterInput; }
    TextView emptyView() { return emptyView; }
    LinearLayout panelView() { return panel; }
    View topBorderView() { return topBorder; }
    MaxHeightNestedScrollView scrollView() { return scrollView; }

    int visibleRowCount() {
        int n = 0;
        for (Section s : sections) {
            if (s.bodyView.getVisibility() != View.VISIBLE) continue;
            for (View row : s.rows) if (row.getVisibility() == View.VISIBLE) n++;
        }
        return n;
    }
}

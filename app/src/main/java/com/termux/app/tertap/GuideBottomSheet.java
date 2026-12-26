package com.termux.app.tertap;

import android.content.Context;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.widget.NestedScrollView;
import com.google.android.material.bottomsheet.BottomSheetBehavior;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.termux.R;
import java.util.List;

/** Sharp 0dp TUI accordion bottom sheet for ~/rehber. */
final class GuideBottomSheet {
    interface OnCommandSelected {
        void onSelect(String insertPrefix);
    }

    static final int BG_BLACK = 0xFF000000;
    static final int FG_PRIMARY = 0xFFE5E5E5;
    static final int FG_SECONDARY = 0xFF737373;
    static final int DIVIDER_INNER = 0xFF222222;
    static final int DIVIDER_TOP = 0xFF2A2A2A;

    final BottomSheetDialog dialog;
    final LinearLayout root;
    final MaxHeightNestedScrollView scrollView;
    final LinearLayout listContainer;
    private View sheetView;
    private BottomSheetBehavior<View> behavior;

    private GuideBottomSheet(WriterActivity owner, OnCommandSelected onSelect) {
        dialog = new BottomSheetDialog(owner, R.style.TertapBottomSheetTheme);

        root = new LinearLayout(owner);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG_BLACK);
        root.setLayoutParams(new ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Single top hairline divider matching Yazma ayarları (terminal_dialog.xml: 1dp #2A2A2A), no drag handle.
        root.addView(divider(owner, DIVIDER_TOP));

        // Fixed header area
        LinearLayout header = new LinearLayout(owner);
        header.setOrientation(LinearLayout.VERTICAL);
        header.setBackgroundColor(BG_BLACK);
        header.setPadding(owner.dp(16), owner.dp(12), owner.dp(8), owner.dp(12));

        LinearLayout titleRow = new LinearLayout(owner);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView title = new TextView(owner);
        title.setText("~/rehber");
        title.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        title.setTextSize(15);
        title.setTextColor(FG_PRIMARY);
        titleRow.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView close = new TextView(owner);
        close.setText("×");
        close.setContentDescription("Kapat");
        close.setTypeface(Typeface.MONOSPACE, Typeface.NORMAL);
        close.setTextSize(20);
        close.setTextColor(FG_PRIMARY);
        close.setGravity(Gravity.CENTER);
        close.setMinWidth(owner.dp(40));
        close.setMinHeight(owner.dp(40));
        close.setOnClickListener(v -> dialog.dismiss());
        titleRow.addView(close, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        header.addView(titleRow, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView subtitle = new TextView(owner);
        subtitle.setText("Bir komuta dokun, Komut~$ satırına yerleşsin.");
        subtitle.setTypeface(Typeface.MONOSPACE, Typeface.NORMAL);
        subtitle.setTextSize(12);
        subtitle.setTextColor(FG_SECONDARY);
        subtitle.setPadding(0, owner.dp(2), owner.dp(8), 0);
        header.addView(subtitle, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        root.addView(header, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(divider(owner, DIVIDER_INNER));

        // Directly cap height on the scrollable list container (not the outer LinearLayout).
        int screenHeight = owner.getResources().getDisplayMetrics().heightPixels;
        int maxListHeight = screenHeight > 0 ? Math.round(screenHeight * 0.68f) : owner.dp(420);
        scrollView = new MaxHeightNestedScrollView(owner, maxListHeight);
        scrollView.setBackgroundColor(BG_BLACK);
        scrollView.setFillViewport(false);
        scrollView.setOverScrollMode(View.OVER_SCROLL_NEVER);

        listContainer = new LinearLayout(owner);
        listContainer.setOrientation(LinearLayout.VERTICAL);
        listContainer.setBackgroundColor(BG_BLACK);
        listContainer.setPadding(0, 0, 0, owner.dp(14));

        CommandRegistry.Category[] categories = CommandRegistry.Category.values();
        for (int i = 0; i < categories.length; i++) {
            addCategorySection(owner, categories[i], i < categories.length - 1, onSelect);
        }

        scrollView.addView(listContainer, new ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scrollView, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        ViewCompat.setOnApplyWindowInsetsListener(root, (v, insets) -> {
            Insets nav = insets.getInsets(WindowInsetsCompat.Type.navigationBars());
            v.setPadding(0, 0, 0, nav.bottom);
            return insets;
        });

        dialog.setContentView(root);
        configureSheet();
        dialog.setOnShowListener(d -> configureSheet());
    }

    private void configureSheet() {
        sheetView = dialog.findViewById(com.google.android.material.R.id.design_bottom_sheet);
        if (sheetView != null) {
            sheetView.setBackgroundColor(BG_BLACK);
            sheetView.setElevation(0f);
            ViewGroup.LayoutParams lp = sheetView.getLayoutParams();
            if (lp != null) {
                lp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
                sheetView.setLayoutParams(lp);
            }
            behavior = BottomSheetBehavior.from(sheetView);
            behavior.setFitToContents(true);
            behavior.setSkipCollapsed(true);
            behavior.setPeekHeight(BottomSheetBehavior.PEEK_HEIGHT_AUTO, false);
            behavior.setState(BottomSheetBehavior.STATE_EXPANDED);
        }
    }

    static GuideBottomSheet show(WriterActivity owner, OnCommandSelected onSelect) {
        GuideBottomSheet sheet = new GuideBottomSheet(owner, onSelect);
        sheet.dialog.show();
        return sheet;
    }

    private void addCategorySection(WriterActivity owner, CommandRegistry.Category category,
                                    boolean addBottomDivider, OnCommandSelected onSelect) {
        List<CommandRegistry.GuideItem> items = CommandRegistry.itemsFor(category);

        LinearLayout headerRow = new LinearLayout(owner);
        headerRow.setOrientation(LinearLayout.HORIZONTAL);
        headerRow.setGravity(Gravity.CENTER_VERTICAL);
        headerRow.setBackgroundColor(BG_BLACK);
        headerRow.setPadding(owner.dp(16), owner.dp(12), owner.dp(16), owner.dp(12));
        headerRow.setMinimumHeight(owner.dp(44));
        headerRow.setTag("category:" + category.name());

        TextView arrow = new TextView(owner);
        arrow.setText("▸ ");
        arrow.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        arrow.setTextSize(13);
        arrow.setTextColor(FG_PRIMARY);
        headerRow.addView(arrow, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView name = new TextView(owner);
        name.setText(category.title);
        name.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        name.setTextSize(13);
        name.setTextColor(FG_PRIMARY);
        name.setMaxLines(1);
        name.setEllipsize(TextUtils.TruncateAt.END);
        headerRow.addView(name, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView count = new TextView(owner);
        count.setText(String.valueOf(items.size()));
        count.setTypeface(Typeface.MONOSPACE, Typeface.NORMAL);
        count.setTextSize(12);
        count.setTextColor(FG_SECONDARY);
        headerRow.addView(count, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout itemsBox = new LinearLayout(owner);
        itemsBox.setOrientation(LinearLayout.VERTICAL);
        itemsBox.setBackgroundColor(BG_BLACK);
        itemsBox.setVisibility(View.GONE);
        itemsBox.setTag("items:" + category.name());

        for (CommandRegistry.GuideItem item : items) {
            if (item.tip) {
                itemsBox.addView(buildTipRow(owner, item.display), new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            } else {
                itemsBox.addView(buildCommandRow(owner, item, onSelect), new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            }
        }

        headerRow.setOnClickListener(v -> {
            boolean expanding = itemsBox.getVisibility() != View.VISIBLE;
            itemsBox.setVisibility(expanding ? View.VISIBLE : View.GONE);
            arrow.setText(expanding ? "▾ " : "▸ ");
            relayoutSheet();
        });

        listContainer.addView(headerRow, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        listContainer.addView(itemsBox, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        if (addBottomDivider) {
            listContainer.addView(divider(owner, DIVIDER_INNER));
        }
    }

    private View buildCommandRow(WriterActivity owner, CommandRegistry.GuideItem item, OnCommandSelected onSelect) {
        LinearLayout row = new LinearLayout(owner);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setBackgroundColor(BG_BLACK);
        row.setPadding(owner.dp(28), owner.dp(8), owner.dp(16), owner.dp(8));
        row.setTag("cmd:" + item.display);

        TextView label = new TextView(owner);
        label.setText(item.display);
        label.setTypeface(Typeface.MONOSPACE, Typeface.NORMAL);
        label.setTextSize(13);
        label.setTextColor(FG_PRIMARY);
        row.addView(label, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView desc = new TextView(owner);
        desc.setText(item.description);
        desc.setTypeface(Typeface.MONOSPACE, Typeface.NORMAL);
        desc.setTextSize(11);
        desc.setTextColor(FG_SECONDARY);
        desc.setPadding(0, owner.dp(2), 0, 0);
        row.addView(desc, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        row.setOnClickListener(v -> {
            dialog.dismiss();
            if (onSelect != null && item.insertPrefix != null) {
                onSelect.onSelect(item.insertPrefix);
            }
        });
        return row;
    }

    private View buildTipRow(WriterActivity owner, String text) {
        TextView tip = new TextView(owner);
        tip.setText("• " + text);
        tip.setTypeface(Typeface.MONOSPACE, Typeface.NORMAL);
        tip.setTextSize(12);
        tip.setTextColor(FG_SECONDARY);
        tip.setPadding(owner.dp(28), owner.dp(6), owner.dp(16), owner.dp(6));
        return tip;
    }

    private View divider(WriterActivity owner, int color) {
        View line = new View(owner);
        line.setBackgroundColor(color);
        line.setLayoutParams(new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, owner.dp(1))));
        return line;
    }

    private void relayoutSheet() {
        scrollView.requestLayout();
        root.requestLayout();
        if (sheetView != null) {
            sheetView.requestLayout();
            sheetView.post(() -> {
                if (behavior != null && dialog.isShowing()) {
                    behavior.setState(BottomSheetBehavior.STATE_EXPANDED);
                }
            });
        }
    }

    static final class MaxHeightNestedScrollView extends NestedScrollView {
        final int maxHeight;

        MaxHeightNestedScrollView(Context context, int maxHeight) {
            super(context);
            this.maxHeight = maxHeight;
        }

        @Override protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            int mode = MeasureSpec.getMode(heightMeasureSpec);
            int size = MeasureSpec.getSize(heightMeasureSpec);
            int capped = mode == MeasureSpec.UNSPECIFIED ? maxHeight : Math.min(size, maxHeight);
            super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(capped, MeasureSpec.AT_MOST));
        }
    }
}

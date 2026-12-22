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
    private static final String[] KEYS = {"‹ ÖNC","SONR ›","+SYF","# BLM","≡","GERİ","İLERİ",
        "TAB","—","\"","←","ORTA","→","ENTER"};
    private final TextView[] buttons = new TextView[14];
    private final WriterActivity owner;
    final ViewPager pager;
    EditText input;
    private Paragraph selected;

    WriterBar(WriterActivity owner) {
        this.owner = owner;
        pager = owner.findViewById(R.id.terminal_toolbar_view_pager);
        pager.setSaveEnabled(false);
        pager.setAdapter(this);
        pager.addOnPageChangeListener(new ViewPager.SimpleOnPageChangeListener() {
            @Override public void onPageSelected(int index) {
                if (index == 1 && input != null) owner.keyboard(input);
                else if (owner.editor.current() != null) owner.editor.current().requestFocus();
                else if (input != null) {
                    input.clearFocus();
                    owner.hideKeyboard();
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
            input = (EditText) inflater.inflate(R.layout.view_terminal_toolbar_text_input, parent, false);
            input.setOnEditorActionListener((v, action, event) -> {
                if (event != null && event.getAction() != KeyEvent.ACTION_DOWN) return true;
                String cmd = input.getText().toString().trim();
                input.getText().clear();
                pager.setCurrentItem(0, false);
                if (!cmd.isEmpty()) owner.command(cmd);
                return true;
            });
            parent.addView(input);
            return input;
        }
        ExtraKeysView grid = (ExtraKeysView) inflater.inflate(R.layout.view_terminal_toolbar_extra_keys, parent, false);
        grid.setRowCount(2);
        grid.setColumnCount(7);
        for (int i = 0; i < KEYS.length; i++) {
            TextView key = buttons[i] = new androidx.appcompat.widget.AppCompatTextView(owner);
            key.setText(KEYS[i]);
            key.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
            key.setGravity(Gravity.CENTER);
            key.setSingleLine();
            key.setHorizontallyScrolling(false);
            key.setPadding(2, 0, 2, 0);
            TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(key, 8, i == 4 || i == 10 || i == 12 ? 21 : 14,
                1, android.util.TypedValue.COMPLEX_UNIT_SP);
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

    void highlight(Paragraph p) {
        selected = p;
        if (buttons[0] == null) return;
        for (int i = 0; i < buttons.length; i++) {
            boolean active = p != null && (i == 7 && p.indent || i == 4 && p.align == Align.J ||
                i == 10 && p.align == Align.L || i == 11 && p.align == Align.C || i == 12 && p.align == Align.R);
            if (buttons[i].getTag() != null && buttons[i].isSelected() == active &&
                buttons[i].getTag().equals(p != null)) continue;
            buttons[i].setTag(p != null);
            buttons[i].setTextColor(active ? 0xff80deea : p == null ? 0xff888888 : 0xffffffff);
            buttons[i].setSelected(active);
            if (active) buttons[i].setBackgroundColor(0xff153338);
            else buttons[i].setBackgroundResource(android.R.drawable.list_selector_background);
        }
    }
}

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
    View hintContainer;
    private View inputContainer;
    private String pendingPrefix;
    private Paragraph selected;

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
                    owner.editor.deactivate();
                    owner.keyboard(input);
                }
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
        if (item == inputContainer) {
            inputContainer = null;
            input = null;
            hintContainer = null;
        }
        parent.removeView((View) item);
    }

    @Override public Object instantiateItem(ViewGroup parent, int position) {
        LayoutInflater inflater = owner.getLayoutInflater();
        if (position == 1) {
            inputContainer = inflater.inflate(R.layout.view_terminal_toolbar_text_input, parent, false);
            input = inputContainer.findViewById(R.id.terminal_toolbar_text_input);
            hintContainer = inputContainer.findViewById(R.id.command_hint_container);
            input.addTextChangedListener(new android.text.TextWatcher() {
                @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
                @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
                @Override public void afterTextChanged(android.text.Editable s) {
                    if (hintContainer != null) {
                        hintContainer.setVisibility(s.length() == 0 ? View.VISIBLE : View.GONE);
                    }
                }
            });
            input.setOnEditorActionListener((v, action, event) -> {
                if (event != null && event.getAction() != KeyEvent.ACTION_DOWN) return true;
                String cmd = input.getText().toString().trim();
                input.getText().clear();
                pager.setCurrentItem(0, false);
                if (!cmd.isEmpty()) owner.command(cmd);
                return true;
            });
            if (pendingPrefix != null) {
                String prefix = pendingPrefix;
                pendingPrefix = null;
                input.setText(prefix);
                input.setSelection(prefix.length());
            } else if (hintContainer != null) {
                hintContainer.setVisibility(input.length() == 0 ? View.VISIBLE : View.GONE);
            }
            parent.addView(inputContainer);
            return inputContainer;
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

    void commands() {
        pager.setCurrentItem(1, true);
        if (input != null) owner.keyboard(input);
    }

    void prefill(String prefix) {
        String value = prefix == null ? "" : prefix;
        if (input == null) {
            pendingPrefix = value;
            pager.setCurrentItem(1, false);
        } else {
            pager.setCurrentItem(1, false);
            input.setText(value);
            input.setSelection(value.length());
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
}

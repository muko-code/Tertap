package com.termux.app;

import android.os.Bundle;
import android.view.Gravity;
import android.view.View;

import androidx.appcompat.app.AppCompatActivity;
import androidx.drawerlayout.widget.DrawerLayout;
import androidx.viewpager.widget.ViewPager;

import com.termux.R;
import com.termux.app.terminal.io.TerminalToolbarViewPager;

/** Phase 1 uses the upstream layout without entering the Termux service lifecycle. */
public final class TertapActivity extends AppCompatActivity {
    private DrawerLayout drawer;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        setContentView(R.layout.activity_termux);
        drawer = findViewById(R.id.drawer_layout);
        for (int id : new int[] {R.id.settings_button, R.id.toggle_keyboard_button, R.id.new_session_button}) {
            findViewById(id).setEnabled(false);
        }

        ViewPager toolbar = findViewById(R.id.terminal_toolbar_view_pager);
        toolbar.setAdapter(new TerminalToolbarViewPager.PageAdapter(this, null));
        toolbar.addOnPageChangeListener(new ViewPager.SimpleOnPageChangeListener() {
            @Override
            public void onPageSelected(int position) {
                View input = toolbar.findViewById(R.id.terminal_toolbar_text_input);
                if (input == null) return;
                if (position == 1) input.requestFocus();
                else input.clearFocus();
            }
        });
    }

    @Override
    public void onBackPressed() {
        if (drawer != null && drawer.isDrawerVisible(Gravity.START)) {
            drawer.closeDrawer(Gravity.START);
        } else {
            super.onBackPressed();
        }
    }
}

package com.termux.app.tertap;

import android.content.Context;
import android.util.AttributeSet;
import android.view.MotionEvent;
import androidx.viewpager.widget.ViewPager;

/** Also allow a rightward swipe from the first page, where ViewPager stops at its edge. */
public final class CommandPager extends ViewPager {
    private float x, y;
    private boolean fromKeys;

    public CommandPager(Context context, AttributeSet attrs) { super(context, attrs); }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            x = event.getX();
            y = event.getY();
            fromKeys = getCurrentItem() == 0;
        } else if (event.getActionMasked() == MotionEvent.ACTION_UP && fromKeys) {
            float dx = event.getX() - x;
            if (dx > getWidth() / 6f && dx > Math.abs(event.getY() - y)) {
                MotionEvent cancel = MotionEvent.obtain(event);
                cancel.setAction(MotionEvent.ACTION_CANCEL);
                super.dispatchTouchEvent(cancel);
                cancel.recycle();
                setCurrentItem(1);
                return true;
            }
        }
        return super.dispatchTouchEvent(event);
    }
}

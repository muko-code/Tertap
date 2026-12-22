package com.termux.app.tertap;

import android.content.Context;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.widget.ScrollView;

final class PageScroll extends ScrollView {
    interface Zoom { void scale(float factor); }
    private final ScaleGestureDetector detector;
    private boolean pinching;

    PageScroll(Context context, Zoom zoom) {
        super(context);
        setFillViewport(true);
        detector = new ScaleGestureDetector(context, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override public boolean onScale(ScaleGestureDetector d) {
                zoom.scale(d.getScaleFactor());
                return true;
            }
        });
        detector.setQuickScaleEnabled(false);
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) pinching = false;
        if (!pinching && event.getPointerCount() >= 2) {
            pinching = true;
            MotionEvent cancel = MotionEvent.obtain(event);
            cancel.setAction(MotionEvent.ACTION_CANCEL);
            super.dispatchTouchEvent(cancel);
            cancel.recycle();
            getParent().requestDisallowInterceptTouchEvent(true);
        }
        detector.onTouchEvent(event);
        if (!pinching) return super.dispatchTouchEvent(event);
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL)
            getParent().requestDisallowInterceptTouchEvent(false);
        return true;
    }
}

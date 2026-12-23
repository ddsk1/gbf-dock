package local.gbf.browser;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.view.MotionEvent;
import android.view.ViewConfiguration;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;

/** Two real rows slide together. The inactive row is invisible to touch and accessibility at rest. */
final class SwipeBar extends FrameLayout {
    final LinearLayout tools, links;
    private final float slop, threshold;
    private float startX, startY;
    private boolean dragging, ignore;
    private LinearLayout active;
    private ValueAnimator animator;

    SwipeBar(Context context) {
        super(context);
        tools = new LinearLayout(context);
        links = new LinearLayout(context);
        addView(tools, -1, -1);
        addView(links, -1, -1);
        active = tools;
        slop = ViewConfiguration.get(context).getScaledTouchSlop();
        threshold = Math.max(slop * 2, 30 * getResources().getDisplayMetrics().density);
        reset();
    }

    LinearLayout activeRow() { return active; }

    private LinearLayout other() { return active == tools ? links : tools; }

    private void reset() {
        if (animator != null) animator.cancel();
        dragging = false;
        active.setTranslationX(0);
        active.setVisibility(VISIBLE);
        other().setTranslationX(0);
        other().setVisibility(INVISIBLE);
    }

    void showTools() {
        active = tools;
        reset();
    }

    void toggle() {
        reset();
        settle(0, active == tools ? -1 : 1);
    }

    private void position(LinearLayout outgoing, LinearLayout incoming, float x, int direction) {
        outgoing.setTranslationX(x);
        incoming.setTranslationX(x - direction * getWidth());
        incoming.setVisibility(VISIBLE);
    }

    private void settle(float from, int direction) {
        LinearLayout outgoing = active, incoming = other();
        boolean change = direction != 0;
        if (change) active = incoming;
        if (getWidth() == 0 || !ValueAnimator.areAnimatorsEnabled() || (!change && from == 0)) {
            reset();
            return;
        }
        int side = change ? direction : (from < 0 ? -1 : 1);
        position(outgoing, incoming, from, side);
        animator = ValueAnimator.ofFloat(from, direction * getWidth());
        animator.setDuration(change ? 210 : 145);
        animator.setInterpolator(new DecelerateInterpolator(1.5f));
        animator.addUpdateListener(a -> position(outgoing, incoming, (float) a.getAnimatedValue(), side));
        animator.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator animation) {
                animator = null;
                reset();
            }
        });
        animator.start();
    }

    private float offset(MotionEvent e) {
        return Math.max(-getWidth(), Math.min(getWidth(), e.getX() - startX));
    }

    @Override public boolean onInterceptTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                reset();
                startX = e.getX();
                startY = e.getY();
                ignore = false;
                break;
            case MotionEvent.ACTION_POINTER_DOWN:
                ignore = true;
                break;
            case MotionEvent.ACTION_MOVE:
                float x = offset(e), y = Math.abs(e.getY() - startY);
                if (ignore || Math.max(Math.abs(x), y) <= slop) break;
                if (Math.abs(x) <= 1.5f * y) {
                    ignore = true;
                    break;
                }
                dragging = true;
                position(active, other(), x, x < 0 ? -1 : 1);
                return true;
        }
        return false;
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        if (!dragging) return true;
        float x = offset(e);
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_MOVE:
                position(active, other(), x, x < 0 ? -1 : 1);
                break;
            case MotionEvent.ACTION_UP:
                dragging = false;
                boolean change = Math.abs(x) >= threshold && Math.abs(x) > 1.5f * Math.abs(e.getY() - startY);
                settle(x, change ? (x < 0 ? -1 : 1) : 0);
                break;
            case MotionEvent.ACTION_POINTER_DOWN:
            case MotionEvent.ACTION_CANCEL:
                dragging = false;
                settle(active.getTranslationX(), 0);
                break;
        }
        return true;
    }

    @Override protected void onSizeChanged(int w, int h, int oldW, int oldH) {
        super.onSizeChanged(w, h, oldW, oldH);
        reset();
    }

    @Override protected void onDetachedFromWindow() {
        reset();
        super.onDetachedFromWindow();
    }
}

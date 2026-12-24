package local.gbf.browser;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.ViewConfiguration;
import android.webkit.WebView;
import android.widget.FrameLayout;
import java.util.function.Supplier;

/** Let a single downward gesture scroll to the top and continue into a refresh. */
final class PullRefreshLayout extends FrameLayout {
    private final Supplier<WebView> current;
    private final float dp, slop, distance;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private float startX, startY, fraction;
    private boolean dragging;
    private int refreshes, duringLoad, afterScroll, startScroll;
    private WebView target;
    private ValueAnimator returnAnimation;

    PullRefreshLayout(Context context, Supplier<WebView> current) {
        super(context);
        this.current = current;
        dp = getResources().getDisplayMetrics().density;
        slop = ViewConfiguration.get(context).getScaledTouchSlop();
        distance = 88 * dp;
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeWidth(2.2f * dp);
    }

    int refreshCount() { return refreshes; }
    int refreshesDuringLoad() { return duringLoad; }

    int refreshesAfterScroll() { return afterScroll; }

    void reset() {
        if (returnAnimation != null) returnAnimation.cancel();
        dragging = false;
        target = null;
        fraction = 0;
        invalidate();
    }

    // A child can claim a scroll with requestDisallowInterceptTouchEvent. Observe dispatch
    // without interrupting the scroll, then cancel the child exactly once on handoff.
    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            reset();
            target = current.get();
            if (target != null) {
                startX = event.getX();
                startY = event.getY();
                startScroll = Math.max(0, target.getScrollY());
            }
            // Keep receiving moves even while a loading renderer declines the down event.
            return super.dispatchTouchEvent(event) || target != null;
        }
        if (target == null) return super.dispatchTouchEvent(event);

        float dx = Math.abs(event.getX() - startX);
        float dy = event.getY() - startY;
        boolean wrongAxis = Math.max(dx, Math.abs(dy)) > slop && dy < 1.5f * dx;
        if (event.getPointerCount() != 1 || (action != MotionEvent.ACTION_MOVE
                && action != MotionEvent.ACTION_UP) || current.get() != target || wrongAxis) {
            if (dragging) {
                release();
                return true;
            }
            target = null;
            return super.dispatchTouchEvent(event);
        }

        // WebView scroll offsets and pointer coordinates are both in physical pixels.
        // Only movement beyond the initial distance to the top counts as a pull.
        float excess = dy - startScroll;
        boolean top = target.getScrollY() <= 0 && !target.canScrollVertically(-1);
        if (!dragging) {
            if (!top || excess <= slop || (action == MotionEvent.ACTION_UP && excess < slop + distance)) {
                if (action == MotionEvent.ACTION_UP) target = null;
                return super.dispatchTouchEvent(event) || target != null;
            }
            MotionEvent cancel = MotionEvent.obtain(event);
            cancel.setAction(MotionEvent.ACTION_CANCEL);
            try { super.dispatchTouchEvent(cancel); } finally { cancel.recycle(); }
            dragging = true;
        } else if (!top) {
            release();
            return true;
        }

        update(excess);
        if (action == MotionEvent.ACTION_UP) {
            if (fraction >= 1) {
                // Progress is diagnostic only. Every new pull can restart a pending load.
                if (target.getProgress() < 100) duringLoad++;
                if (startScroll > 0) afterScroll++;
                refreshes++;
                target.reload();
            }
            release();
        }
        return true;
    }

    private void update(float dy) {
        float next = Math.max(0, Math.min(1.35f, (dy - slop) / distance));
        if (fraction < 1 && next >= 1) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
        fraction = next;
        invalidate();
    }

    private void release() {
        dragging = false;
        target = null;
        returnAnimation = ValueAnimator.ofFloat(fraction, 0);
        returnAnimation.setDuration(180);
        returnAnimation.addUpdateListener(a -> {
            fraction = (float) a.getAnimatedValue();
            invalidate();
        });
        returnAnimation.start();
    }

    @Override protected void dispatchDraw(Canvas canvas) {
        super.dispatchDraw(canvas);
        if (fraction <= 0) return;
        // The floating indicator never changes the webpage's measured height or scroll position.
        float progress = Math.min(1, fraction);
        float y = (-21 + progress * 56 + Math.max(0, fraction - 1) * 18) * dp;
        canvas.save();
        canvas.translate(getWidth() / 2f, y);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(fraction >= 1 ? 0xff77dbd4 : 0xff182f4b);
        canvas.drawCircle(0, 0, 19 * dp, paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setColor(fraction >= 1 ? 0xff101d30 : 0xff77dbd4);
        float r = 10 * dp;
        canvas.rotate(180 * progress);
        canvas.drawArc(-r, -r, r, r, -45, progress * 290, false, paint);
        canvas.rotate(progress * 290 - 45);
        canvas.drawLine(r - 4 * dp, -3 * dp, r, dp, paint);
        canvas.drawLine(r + 4 * dp, -3 * dp, r, dp, paint);
        canvas.restore();
    }

    @Override protected void onDetachedFromWindow() {
        reset();
        super.onDetachedFromWindow();
    }
}

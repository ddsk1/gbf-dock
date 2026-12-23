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

/** Intercept only a single-finger downward gesture that started at the top of a game document. */
final class PullRefreshLayout extends FrameLayout {
    private final Supplier<WebView> current;
    private final float dp, slop, distance;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private float startX, startY, fraction;
    private boolean dragging;
    private int refreshes, duringLoad;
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

    private boolean atTop() {
        return target != null && target == current.get() && target.getScrollY() <= 0
                && !target.canScrollVertically(-1);
    }

    void reset() {
        if (returnAnimation != null) returnAnimation.cancel();
        dragging = false;
        target = null;
        fraction = 0;
        invalidate();
    }

    @Override public boolean onInterceptTouchEvent(MotionEvent event) {
        return trackGesture(event);
    }

    private boolean trackGesture(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                reset();
                target = current.get();
                if (!atTop()) target = null;
                startX = event.getX();
                startY = event.getY();
                break;
            case MotionEvent.ACTION_MOVE:
                if (target == null) break;
                float dx = Math.abs(event.getX() - startX), dy = event.getY() - startY;
                if (Math.max(dx, Math.abs(dy)) <= slop) break;
                if (!atTop() || dy < 1.5f * dx || dy <= slop || event.getPointerCount() != 1) {
                    target = null;
                    break;
                }
                dragging = true;
                update(dy);
                return true;
            case MotionEvent.ACTION_POINTER_DOWN:
            case MotionEvent.ACTION_CANCEL:
            case MotionEvent.ACTION_UP:
                target = null;
                break;
        }
        return false;
    }

    private void update(float dy) {
        float next = Math.max(0, Math.min(1.35f, (dy - slop) / distance));
        if (fraction < 1 && next >= 1) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
        fraction = next;
        invalidate();
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        // A loading WebView may decline DOWN. Keep tracking even without a child touch target.
        if (!dragging) {
            if (target == null) return false;
            if (action != MotionEvent.ACTION_DOWN) trackGesture(event);
            return true;
        }
        float dy = event.getY() - startY;
        if (action == MotionEvent.ACTION_CANCEL || event.getPointerCount() != 1 || !atTop()
                || Math.abs(event.getX() - startX) > Math.max(slop, dy)) {
            release();
        } else if (action == MotionEvent.ACTION_MOVE || action == MotionEvent.ACTION_UP) {
            update(dy);
            if (action == MotionEvent.ACTION_UP) {
                if (fraction >= 1) {
                    // Progress is diagnostic only. Every new pull can restart a pending load.
                    if (target.getProgress() < 100) duringLoad++;
                    refreshes++;
                    target.reload();
                }
                release();
            }
        }
        return true;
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

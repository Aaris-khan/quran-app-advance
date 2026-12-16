package com.aaris.quran;

import android.os.SystemClock;
import android.text.Layout;
import android.view.Choreographer;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewParent;
import android.view.ViewTreeObserver;
import android.widget.ScrollView;
import android.widget.TextView;
import com.aaris.quran.core.VoiceGlideMotion;
import com.aaris.quran.core.VoiceFollowYield;

/**
 * Follows an observed source word without replacing text, stealing touches, or queuing
 * competing smoothScroll calls. All methods are called on the main thread.
 *
 * The owner forwards dispatchTouchEvent to onUserTouch before child dispatch. A normal
 * OnTouchListener is insufficient because Arabic word spans consume their own DOWN.
 */
final class VoiceFollowGlide implements Choreographer.FrameCallback, View.OnAttachStateChangeListener {
    private final ScrollView scroll;
    private final Choreographer choreographer = Choreographer.getInstance();
    private final VoiceGlideMotion motion;
    private final VoiceFollowYield userYield = new VoiceFollowYield();
    private final int[] scrollLocation = new int[2], anchorLocation = new int[2];
    private final ViewTreeObserver.OnScrollChangedListener scrollObserver = this::onScrollChanged;
    private final View.OnLayoutChangeListener layoutObserver = (view, l, t, r, b, ol, ot, or, ob) -> schedule();
    private final Runnable afterYield = this::schedule;
    private View card;
    private TextView text;
    private int offset = -1, wordIndex = -1, bottomOcclusionPx;
    private boolean enabled, posted, applyingScroll, disposed, originalKeepScreenOn;
    private boolean observing, revealTarget;
    private long lastFrameNanos;

    VoiceFollowGlide(ScrollView scroll) {
        this.scroll = scroll;
        motion = new VoiceGlideMotion(scroll.getResources().getDisplayMetrics().density);
        scroll.addOnAttachStateChangeListener(this);
        scroll.addOnLayoutChangeListener(layoutObserver);
        attachObserver();
    }

    void setEnabled(boolean value) {
        if (disposed || enabled == value) return;
        enabled = value;
        motion.reset();
        if (enabled) {
            originalKeepScreenOn = scroll.getKeepScreenOn();
            scroll.setKeepScreenOn(true);
            schedule();
        } else {
            stopFrames();
            scroll.removeCallbacks(afterYield);
            scroll.setKeepScreenOn(originalKeepScreenOn);
            clearTarget();
        }
    }

    /** Height obscured by the mic/navigation, measured upward from the scroll viewport bottom. */
    void setBottomOcclusionPx(int pixels) {
        int next = Math.max(0, pixels);
        if (bottomOcclusionPx == next) return;
        bottomOcclusionPx = next;
        schedule();
    }

    /** A trailing spacer this tall allows even the final source line to reach the anchor. */
    int minimumTrailingSpacePx() {
        return Math.max(0, Math.round(scroll.getHeight() - opticalTarget()));
    }

    boolean isYieldingToUser() { return userYield.isBlocked(SystemClock.uptimeMillis()); }

    long remainingUserYieldMs() { return userYield.remainingDelay(SystemClock.uptimeMillis()); }

    /** A negative offset means an ayah-only match; otherwise offset is in rendered UTF-16. */
    void follow(View ayahCard, TextView arabicText, int activeUtf16Offset) {
        follow(ayahCard, arabicText, activeUtf16Offset, false);
    }

    void follow(View ayahCard, TextView arabicText, int activeUtf16Offset, boolean reposition) {
        follow(ayahCard, arabicText, activeUtf16Offset, reposition, -1, 1);
    }

    void follow(View ayahCard, TextView arabicText, int activeUtf16Offset, boolean reposition,
                int activeWordIndex, int matchedWords) {
        if (disposed) return;
        boolean changed = text != arabicText || offset != activeUtf16Offset;
        if (changed) {
            int advance = text == arabicText && wordIndex >= 0
                    ? Math.min(matchedWords, activeWordIndex - wordIndex) : matchedWords;
            motion.onTarget(SystemClock.uptimeMillis(), reposition, advance);
            // A newer word can arrive before layout or the first display frame.
            // Keep the pending reveal, but always use the newest word's line.
            revealTarget |= reposition || text == null;
        }
        wordIndex = activeWordIndex;
        if (text != arabicText) {
            if (text != null) text.removeOnLayoutChangeListener(layoutObserver);
            text = arabicText;
            if (text != null) text.addOnLayoutChangeListener(layoutObserver);
        }
        card = ayahCard == null ? arabicText : ayahCard;
        offset = activeUtf16Offset;
        if (changed && usable() && !isYieldingToUser())
            motion.onLine(SystemClock.uptimeMillis(), scroll.getScrollY() + distanceToAnchor() + opticalTarget(), reposition);
        schedule();
    }

    void clearTarget() {
        if (text != null) text.removeOnLayoutChangeListener(layoutObserver);
        text = null;
        card = null;
        offset = -1;
        wordIndex = -1;
        revealTarget = false;
        motion.clearPace();
        stopFrames();
        scroll.removeCallbacks(afterYield);
    }

    void onUserTouch(MotionEvent event) {
        if (disposed) return;
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_POINTER_DOWN:
                userYield.touchDown(SystemClock.uptimeMillis());
                revealTarget = false;
                motion.clearPace();
                stopFrames();
                scroll.removeCallbacks(afterYield);
                break;
            case MotionEvent.ACTION_MOVE:
                userYield.touchMove(SystemClock.uptimeMillis());
                break;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                userYield.touchUp(SystemClock.uptimeMillis());
                motion.reset();
                schedule();
                break;
            default:
                break;
        }
    }

    /** Call after a successful user accessibility or vertical keyboard scroll command. */
    void onUserScrollCommand() {
        if (disposed) return;
        userYield.scrollCommand(SystemClock.uptimeMillis());
        revealTarget = false;
        motion.clearPace();
        stopFrames();
        scroll.removeCallbacks(afterYield);
        schedule();
    }

    private void onScrollChanged() {
        if (disposed || applyingScroll) return;
        long now = SystemClock.uptimeMillis();
        if (userYield.externalScroll(now)) {
            // A fling may continue after UP. Resume four seconds after its LAST movement.
            stopFrames();
            schedule();
        } else if (enabled) {
            // E.g. a restored position or keyboard/layout adjustment changed the viewport.
            schedule();
        }
    }

    private boolean usable() {
        return enabled && !disposed && scroll.isAttachedToWindow() && scroll.getHeight() > 0
                && card != null && text != null && card.isAttachedToWindow() && text.isAttachedToWindow()
                && descendantOfScroll(card) && descendantOfScroll(text) && card.getHeight() > 0;
    }

    private boolean descendantOfScroll(View view) {
        ViewParent parent = view.getParent();
        while (parent instanceof View) {
            if (parent == scroll) return true;
            parent = parent.getParent();
        }
        return false;
    }

    private void schedule() {
        if (!usable()) { stopFrames(); return; }
        scroll.removeCallbacks(afterYield);
        if (userYield.isTouching()) { stopFrames(); return; }
        long delay = userYield.remainingDelay(SystemClock.uptimeMillis());
        if (delay > 0) {
            stopFrames();
            scroll.postDelayed(afterYield, delay);
            return;
        }
        if (posted) return;
        double distance = distanceToAnchor();
        if (!motion.shouldStart(distance) || !scroll.canScrollVertically(distance > 0 ? 1 : -1)) {
            revealTarget = false;
            return;
        }
        lastFrameNanos = 0;
        posted = true;
        choreographer.postFrameCallback(this);
    }

    @Override public void doFrame(long frameTimeNanos) {
        posted = false;
        if (!usable() || userYield.isBlocked(SystemClock.uptimeMillis())) { schedule(); return; }
        double distance = distanceToAnchor();
        if (motion.isSettled(distance) || !scroll.canScrollVertically(distance > 0 ? 1 : -1)) {
            revealTarget = false;
            stopFrames();
            return;
        }
        double elapsed = lastFrameNanos == 0 ? 1. / 60. : (frameTimeNanos - lastFrameNanos) / 1_000_000_000.;
        lastFrameNanos = frameTimeNanos;
        // An initial lock or an explicit repeat can be several screens away.
        // Reveal the real line on this frame, then glide the last short distance.
        // A batch of sequential words can also outrun smooth scrolling.
        // Rescue a forward line below the viewport on this frame, then
        // glide into place. Small movements and manual yielding are unchanged.
        boolean reveal = revealTarget && Math.abs(distance) > readableHeight() * .38
                || distance > readableHeight() * (1 - VoiceGlideMotion.OPTICAL_CENTER);
        revealTarget = false;
        int delta = reveal ? (int) (distance - Math.copySign(readableHeight() * .12, distance))
                : motion.step(distance, elapsed);
        if (delta != 0) {
            int before = scroll.getScrollY();
            applyingScroll = true;
            try { scroll.scrollBy(0, delta); } finally { applyingScroll = false; }
            if (scroll.getScrollY() == before) { stopFrames(); return; }
        }
        if (enabled && !disposed) {
            posted = true;
            choreographer.postFrameCallback(this);
        }
    }

    private float readableHeight() {
        return VoiceGlideMotion.readableHeight(scroll.getHeight(), scroll.getPaddingTop(), scroll.getPaddingBottom(), bottomOcclusionPx);
    }

    private float opticalTarget() {
        return VoiceGlideMotion.opticalAnchor(scroll.getHeight(), scroll.getPaddingTop(), scroll.getPaddingBottom(), bottomOcclusionPx);
    }

    private double distanceToAnchor() {
        scroll.getLocationInWindow(scrollLocation);
        boolean shortCard = card.getHeight() < readableHeight() * .55f;
        // Short multi-line cards can still cover half a small screen.
        // Follow the actual line as soon as a word has been laid out.
        Layout layout = text.getLayout();
        if (shortCard && (offset < 0 || layout == null || layout.getLineCount() <= 1)) {
            card.getLocationInWindow(anchorLocation);
            return anchorLocation[1] - scrollLocation[1] + card.getHeight() / 2. - opticalTarget();
        }
        if (offset < 0 || layout == null || layout.getText().length() == 0) {
            card.getLocationInWindow(anchorLocation);
            float target = scroll.getPaddingTop() + readableHeight() * VoiceGlideMotion.LONG_PASSAGE_TOP;
            return anchorLocation[1] - scrollLocation[1] - target;
        }
        int safeOffset = Math.min(Math.max(0, offset), layout.getText().length() - 1);
        // A recognizer/source offset must never split a surrogate pair.
        if (safeOffset > 0 && Character.isLowSurrogate(layout.getText().charAt(safeOffset))
                && Character.isHighSurrogate(layout.getText().charAt(safeOffset - 1))) safeOffset--;
        int line = layout.getLineForOffset(safeOffset);
        text.getLocationInWindow(anchorLocation);
        double lineY = anchorLocation[1] - scrollLocation[1] + text.getTotalPaddingTop()
                - text.getScrollY() + (layout.getLineTop(line) + layout.getLineBottom(line)) / 2.;
        return lineY - opticalTarget();
    }

    private void stopFrames() {
        if (posted) choreographer.removeFrameCallback(this);
        posted = false;
        lastFrameNanos = 0;
        motion.reset();
    }

    private void attachObserver() {
        if (observing || disposed || !scroll.getViewTreeObserver().isAlive()) return;
        scroll.getViewTreeObserver().addOnScrollChangedListener(scrollObserver);
        observing = true;
    }

    @Override public void onViewAttachedToWindow(View view) {
        attachObserver();
        if (enabled) scroll.setKeepScreenOn(true);
        schedule();
    }

    @Override public void onViewDetachedFromWindow(View view) {
        stopFrames();
        scroll.removeCallbacks(afterYield);
        if (scroll.getViewTreeObserver().isAlive()) scroll.getViewTreeObserver().removeOnScrollChangedListener(scrollObserver);
        observing = false;
        userYield.reset();
        if (enabled) scroll.setKeepScreenOn(originalKeepScreenOn);
    }

    void dispose() {
        if (disposed) return;
        setEnabled(false);
        clearTarget();
        if (scroll.getViewTreeObserver().isAlive()) scroll.getViewTreeObserver().removeOnScrollChangedListener(scrollObserver);
        observing = false;
        scroll.removeOnAttachStateChangeListener(this);
        scroll.removeOnLayoutChangeListener(layoutObserver);
        disposed = true;
    }
}

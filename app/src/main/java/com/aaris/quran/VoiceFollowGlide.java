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
import com.aaris.quran.core.Ayah;
import com.aaris.quran.core.VoiceGlideMotion;
import com.aaris.quran.core.VoiceFollowYield;
import java.util.List;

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
    private final ReaderLookAhead lookAhead = new ReaderLookAhead();
    private final ViewTreeObserver.OnGlobalLayoutListener afterLayout = this::onLayoutComplete;
    private boolean readingQuran, primaryEnding;
    private View card;
    private TextView text;
    private int offset = -1, wordIndex = -1, bottomOcclusionPx;
    private boolean enabled, posted, applyingScroll, disposed, originalKeepScreenOn;
    private boolean observing, revealTarget, waitingForLayout;
    private int openingTop = Integer.MIN_VALUE;
    private double sourceY;
    private int sourceHeight;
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

    boolean isShowingOpening() { return readingQuran && wordIndex < 0; }

    long remainingUserYieldMs() { return userYield.remainingDelay(SystemClock.uptimeMillis()); }

    // The click that requests Play finishes in the ScrollView too. It is
    // explicit navigation, so it must not start a four-second scroll hold.
    void onPlaybackRequested() {
        if (!userYield.isTouching()) userYield.reset();
    }

    void addOpeningHints(List<String> hints) {
        if (readingQuran && usable() && !isYieldingToUser()) lookAhead.addVisibleHints(hints);
    }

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
            int advance = activeWordIndex < 0 ? matchedWords : Math.min(matchedWords,
                    text == arabicText && wordIndex >= 0 ? activeWordIndex - wordIndex : activeWordIndex + 1);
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
        if (changed && usable() && !isYieldingToUser() && !waitingForLayout) {
            // Only travel between source lines counts. A change to the reading
            // margin on the same line is not evidence of faster recitation.
            measureSource();
            if (isShowingOpening())
                motion.rebaseLine(SystemClock.uptimeMillis(), scroll.getScrollY() + sourceY);
            else motion.onLine(SystemClock.uptimeMillis(), scroll.getScrollY() + sourceY, reposition);
        }
        schedule();
    }

    void followQuran(QuranText verse, int activeOffset, boolean reposition, int word, int matched,
                     QuranText nextVerse, Ayah nextSource) {
        followQuran(verse, activeOffset, reposition, word, matched, nextVerse, nextSource, false);
    }

    void followQuran(QuranText verse, int activeOffset, boolean reposition, int word, int matched,
                     QuranText nextVerse, Ayah nextSource, boolean primaryEnding) {
        if (disposed || !enabled) return;
        readingQuran = true;
        this.primaryEnding = primaryEnding;
        if (verse != text) openingTop = reposition || word < 0 ? Integer.MIN_VALUE : lookAhead.openingTopFor(verse);
        if (lookAhead.bind(verse, nextVerse, nextSource)) {
            // Removing a preview above the new target changes its window Y on
            // the next traversal. Never jump to the pre-removal coordinates.
            waitingForLayout = true;
            stopFrames();
        }
        follow((View) verse.getParent(), verse, activeOffset, reposition, word, matched);
    }

    /** Scroll only. The highlighted word, checkpoint and speech context stay with the reader. */
    void showOpening(QuranText next) {
        if (disposed || !enabled || next == null) return;
        revealTarget = true;
        followQuran(next, 0, false, -1, 0, null, null);
    }

    void clearTarget() {
        readingQuran = false;
        primaryEnding = false;
        waitingForLayout = false;
        openingTop = Integer.MIN_VALUE;
        lookAhead.clear();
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
                openingTop = Integer.MIN_VALUE;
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
        openingTop = Integer.MIN_VALUE;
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

    private void onLayoutComplete() {
        if (waitingForLayout) {
            waitingForLayout = false;
            if (usable() && !isYieldingToUser()) {
                // The real ayah can be several screens below its opening.
                // Place it where that opening was before Android draws the
                // first frame. Only the confirmed word drives later motion.
                if (isShowingOpening() && revealTarget && text.getLayout() != null) {
                    // The preview disappeared above the target. Cross the gap
                    // before drawing a frame of the intervening translation.
                    int delta = (int) Math.round(distanceToAnchor());
                    applyingScroll = true;
                    try { scroll.scrollBy(0, delta); } finally { applyingScroll = false; }
                    revealTarget = false;
                } else if (openingTop != Integer.MIN_VALUE && text.getLayout() != null && offset >= 0) {
                    scroll.getLocationInWindow(scrollLocation);
                    text.getLocationInWindow(anchorLocation);
                    int top = scrollLocation[1] + scroll.getPaddingTop();
                    int delta = anchorLocation[1] + text.getTotalPaddingTop() - text.getScrollY() - openingTop;
                    if (openingTop >= top && openingTop < top + readableHeight() && delta > 0) {
                        applyingScroll = true;
                        try { scroll.scrollBy(0, delta); } finally { applyingScroll = false; }
                    }
                }
                measureSource();
                // The new content Y includes the translation we just skipped.
                // Only the reader's actual word cadence crosses this gap.
                motion.rebaseLine(SystemClock.uptimeMillis(), scroll.getScrollY() + sourceY);
            }
            openingTop = Integer.MIN_VALUE;
        }
        schedule();
    }

    private void schedule() {
        if (waitingForLayout) return;
        if (!usable()) { stopFrames(); return; }
        scroll.removeCallbacks(afterYield);
        if (userYield.isTouching()) { stopFrames(); return; }
        long delay = userYield.remainingDelay(SystemClock.uptimeMillis());
        if (delay > 0) {
            stopFrames();
            scroll.postDelayed(afterYield, delay);
            return;
        }
        if (readingQuran && !scroll.isInLayout()) {
            QuranText next = lookAhead.prepare(offset, motion, readableHeight(), primaryEnding);
            if (next != null) {
                showOpening(next);
                return;
            }
        }
        if (posted) return;
        double distance = distanceToAnchor();
        // A small correction can still expose a clipped line above the microphone.
        // Otherwise retain the normal dead band to avoid jitter on each word.
        boolean clipped = readingQuran && offset >= 0 && !motion.isSettled(distance)
                && (lineReveal() != 0 || distance > 0
                    && lookAhead.clipped(sourceY - scroll.getPaddingTop(), readableHeight()));
        if ((!clipped && !motion.shouldStart(distance)) || !scroll.canScrollVertically(distance > 0 ? 1 : -1)) {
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
                || sourceY > scroll.getPaddingTop() + readableHeight()
                || sourceY < scroll.getPaddingTop() && readingQuran && sourceHeight > 0;
        boolean skipTranslation = revealTarget && isShowingOpening();
        revealTarget = false;
        int delta = skipTranslation ? (int) Math.round(distance)
                : reveal ? (int) (distance - Math.copySign(readableHeight() * .12, distance))
                : motion.step(distance, elapsed);
        // The center may be in view while the baseline or vowel marks
        // are still behind the mic. Use actual shaped line bounds.
        int minimum = lineReveal();
        if (readingQuran && offset >= 0 && distance > 0 && minimum >= 0)
            minimum = Math.max(minimum, lookAhead.revealNextLine(sourceY - scroll.getPaddingTop(), readableHeight()));
        if (Math.abs(minimum) > Math.abs(delta) && Math.signum(minimum) == Math.signum(distance))
            delta = (int) Math.copySign(Math.min(Math.abs(distance), Math.abs(minimum)), distance);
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

    private int lineReveal() {
        return readingQuran ? motion.revealLine(readableHeight(), sourceY - scroll.getPaddingTop(), sourceHeight) : 0;
    }

    private float opticalTarget() {
        return VoiceGlideMotion.opticalAnchor(scroll.getHeight(), scroll.getPaddingTop(), scroll.getPaddingBottom(), bottomOcclusionPx);
    }

    private double distanceToAnchor() {
        int line = measureSource();
        if (line == -2)
            return sourceY - scroll.getPaddingTop() - readableHeight() * VoiceGlideMotion.LONG_PASSAGE_TOP;
        if (readingQuran && line >= 0)
            return sourceY - scroll.getPaddingTop() - lookAhead.anchor(motion, line, readableHeight(), primaryEnding);
        return sourceY - opticalTarget();
    }

    /** Store viewport Y and return the source line, -1 for card center or -2 for card top. */
    private int measureSource() {
        sourceHeight = 0;
        scroll.getLocationInWindow(scrollLocation);
        boolean shortCard = card.getHeight() < readableHeight() * .55f;
        // Short multi-line cards can still cover half a small screen.
        // Follow the actual line as soon as a word has been laid out.
        Layout layout = text.getLayout();
        if (!readingQuran && shortCard && (offset < 0 || layout == null || layout.getLineCount() <= 1)) {
            card.getLocationInWindow(anchorLocation);
            sourceY = anchorLocation[1] - scrollLocation[1] + card.getHeight() / 2.;
            return -1;
        }
        if (offset < 0 || layout == null || layout.getText().length() == 0) {
            card.getLocationInWindow(anchorLocation);
            sourceY = anchorLocation[1] - scrollLocation[1];
            return -2;
        }
        int safeOffset = Math.min(Math.max(0, offset), layout.getText().length() - 1);
        // A recognizer/source offset must never split a surrogate pair.
        if (safeOffset > 0 && Character.isLowSurrogate(layout.getText().charAt(safeOffset))
                && Character.isHighSurrogate(layout.getText().charAt(safeOffset - 1))) safeOffset--;
        int line = layout.getLineForOffset(safeOffset);
        sourceHeight = layout.getLineBottom(line) - layout.getLineTop(line);
        text.getLocationInWindow(anchorLocation);
        sourceY = anchorLocation[1] - scrollLocation[1] + text.getTotalPaddingTop()
                - text.getScrollY() + (layout.getLineTop(line) + layout.getLineBottom(line)) / 2.;
        return line;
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
        scroll.getViewTreeObserver().addOnGlobalLayoutListener(afterLayout);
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
        if (scroll.getViewTreeObserver().isAlive()) {
            scroll.getViewTreeObserver().removeOnScrollChangedListener(scrollObserver);
            scroll.getViewTreeObserver().removeOnGlobalLayoutListener(afterLayout);
        }
        observing = false;
        userYield.reset();
        if (enabled) scroll.setKeepScreenOn(originalKeepScreenOn);
    }

    void dispose() {
        if (disposed) return;
        setEnabled(false);
        clearTarget();
        if (scroll.getViewTreeObserver().isAlive()) {
            scroll.getViewTreeObserver().removeOnScrollChangedListener(scrollObserver);
            scroll.getViewTreeObserver().removeOnGlobalLayoutListener(afterLayout);
        }
        observing = false;
        scroll.removeOnAttachStateChangeListener(this);
        scroll.removeOnLayoutChangeListener(layoutObserver);
        disposed = true;
    }
}

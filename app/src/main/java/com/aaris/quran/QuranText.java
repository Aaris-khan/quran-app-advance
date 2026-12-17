package com.aaris.quran;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Typeface;
import android.graphics.Rect;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.util.TypedValue;
import android.text.*;
import android.text.style.ClickableSpan;
import android.text.method.LinkMovementMethod;
import android.view.*;
import com.aaris.quran.core.Ayah;
import com.aaris.quran.core.Arabic;
import com.aaris.quran.core.VoiceBiasHints;
import com.aaris.quran.core.VoiceFollowTracker;
import com.aaris.quran.core.OpeningLetters;
import java.util.*;

/** Android's text layout owns shaping and wrapping; spans retain exact source word ranges. */
final class QuranText extends ArabicText {
    interface Listener { void onWord(ContentStore.Word word,QuranText owner); }
    private final RoundedTextHighlight highlight;
    private int clauseStart = -1, clauseEnd = -1, clauseInk;
    // Independent paint-only layer: live following must not overwrite a tapped-word selection
    // or introduce metric-affecting spans that rewrap the Quran while somebody is reading.
    private int voiceStart = -1, voiceEnd = -1, voiceInk;
    int voiceWord, voiceWordCount;
    private int flippedStart = -1, flippedEnd = -1;
    private Listener wordListener, holdListener;
    private int linkedStart = -1, linkedEnd = -1, linkedInk;
    private final Paint flipPanel = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF flipBounds = new RectF();
    private final RectF touchBounds = new RectF();
    private StaticLayout flipText;
    private int flipBackground;
    final Ayah ayah;
    private final String source;
    private String plainWords, expandedWords;
    final boolean useHindiWordTouches;
    private final int touchSlop;
    private WordSpan pressedSpan;
    private float downX,downY;
    private boolean longPressTriggered;
    private final Runnable longPress=()->{
        if(pressedSpan==null||!isPressed())return;
        if(holdListener!=null){
            holdListener.onWord(pressedSpan.word,this);
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            longPressTriggered=true;
        }else longPressTriggered=performLongClick();
        if(longPressTriggered)clearPress();
    };
    @SuppressLint("WrongConstant") // SDK 35 annotates this API with LineBreaker constants that are unavailable below API 29.
    QuranText(Context c,Typeface font,Ayah ayah,List<ContentStore.Word> words,float size,Listener listener) {
        super(c);this.ayah=ayah;highlight=new RoundedTextHighlight(c);wordListener=listener;source=ayah.arabic;touchSlop=ViewConfiguration.get(c).getScaledTouchSlop();setTypeface(font);setTextSize(size);
        // Every Quran passage uses the same glyph-bound Hindi hit testing. The old
        // cursor-based route could select a neighboring span at a short word edge.
        useHindiWordTouches = ayah.surah >= 1 && ayah.surah <= 114;
        setTextDirection(View.TEXT_DIRECTION_RTL);setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        setGravity(Gravity.START);setIncludeFontPadding(true);setLineSpacing(Glass.dp(c,10),1.08f);
        setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE);setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE);
        setPadding(Glass.dp(c,3),Glass.dp(c,6),Glass.dp(c,3),Glass.dp(c,8));
        String rendered=source;
        // Tanzil keeps the unnumbered opening Bismillah on the first ayah's source line.
        // Replace only the fourth separator space at render time. This is independent of word
        // gloss alignment (notably the distinct Bismillah diacritics at 95:1 and 97:1), so source
        // bytes, hashes and all source offsets remain unchanged.
        if(ayah.number==1&&ayah.surah!=1&&ayah.surah!=9){
            int split=-1;
            for(int word=0;word<4&&split<source.length();word++)split=source.indexOf(' ',split+1);
            if(split>=0){
                StringBuilder formatted=new StringBuilder(source);formatted.setCharAt(split,'\n');rendered=formatted.toString();
            }
        }
        SpannableString value=new SpannableString(rendered);
        for(ContentStore.Word w:words) {
            // Pack stores Unicode code-point offsets; Android spans require UTF-16 offsets.
            int start=ayah.arabic.offsetByCodePoints(0,w.start),end=ayah.arabic.offsetByCodePoints(0,w.end);
            if(!ayah.arabic.substring(start,end).equals(w.arabic))throw new IllegalArgumentException("Word offset/source mismatch");
            value.setSpan(new WordSpan(w,start,end),start,end,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        setText(value,BufferType.SPANNABLE);setMovementMethod(LinkMovementMethod.getInstance());setHighlightColor(Glass.WORD_HIGHLIGHT);
        setContentDescription(ayah.arabic+". Ayah "+ayah.surah+":"+ayah.number);
        setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
    }
    void setWordListeners(Listener tap, Listener hold) {
        wordListener = tap;
        holdListener = hold;
    }

    int utf16OffsetForCodePoint(int codePointOffset) {
        int safe = Math.max(0, Math.min(codePointOffset, source.codePointCount(0, source.length())));
        return source.offsetByCodePoints(0, safe);
    }

    void setVoiceMatch(VoiceFollowTracker.Match match, int background) {
        setVoiceRangeCodePoints(match.activeStart, match.activeEnd, background);
        if (voiceStart >= 0) {
            voiceWord = match.activeWordIndex + 1;
            voiceWordCount = match.sourceTokens;
        }
    }

    /** Canonical source code-point ranges, the same coordinate system as ContentStore.Word. */
    void setVoiceRangeCodePoints(int start, int end, int background) {
        setVoiceRangeUtf16(utf16OffsetForCodePoint(start), utf16OffsetForCodePoint(end), background);
    }

    /** UTF-16 ranges from source-aware matching; layout and all other selections are preserved. */
    void setVoiceRangeUtf16(int start, int end, int background) {
        int from = Math.max(0, Math.min(start, source.length()));
        int to = Math.max(from, Math.min(end, source.length()));
        if (from > 0 && from < source.length() && Character.isLowSurrogate(source.charAt(from))
                && Character.isHighSurrogate(source.charAt(from - 1))) from--;
        if (to > 0 && to < source.length() && Character.isLowSurrogate(source.charAt(to))
                && Character.isHighSurrogate(source.charAt(to - 1))) to++;
        if (to <= from) { clearVoiceRange(); return; }
        if (voiceStart == from && voiceEnd == to && voiceInk == background) return;
        voiceStart = from;
        voiceEnd = to;
        voiceInk = background;
        invalidate();
    }

    /** Mode selection only. The worker must still prove the exact source position. */
    boolean hearsRecitation(String words) {
        if (words.isEmpty()) return false;
        if (OpeningLetters.heardAt(ayah, words) >= 0) return true;
        if (plainWords == null) {
            plainWords = " " + Arabic.tolerant(source) + " ";
            expandedWords = source.indexOf('\u0670') < 0 ? plainWords
                    : " " + Arabic.expandedAlif(source) + " ";
        }
        return heardIn(plainWords, words) || expandedWords != plainWords && heardIn(expandedWords, words);
    }

    private static boolean heardIn(String source, String words) {
        String phrase = " " + words + " ";
        if (source.equals(phrase)) return true;
        // A provider can batch several ayahs. Require the opening two whole
        // words together in the visible source, or the entire first ayah body.
        int space = words.indexOf(' ');
        String prelude = " بسم الله الرحمن الرحيم ";
        String body = source.startsWith(prelude) ? source.substring(prelude.length() - 1) : source;
        if (body.equals(phrase)) return true;
        if (space < 0) return words.length() >= 6 && body.replace(" ", "").equals(words);
        int end = words.indexOf(' ', space + 1);
        String first = end < 0 ? phrase : phrase.substring(0, end + 2);
        if (source.contains(first)) return true;
        // A rough onset can corrupt the first word. Require a complete
        // adjacent pair in the next two positions before routing to follow.
        if (end < 0) return false;
        int third = words.indexOf(' ', end + 1);
        return source.contains(phrase.substring(space + 1, third < 0 ? phrase.length() : third + 2));
    }

    List<String> voiceHints(int limit) {
        int offset = voiceStart;
        Layout lines = getLayout();
        if (offset < 0 && lines != null && lines.getLineCount() > 1) {
            // A long ayah can start several screens above the user's first
            // word. Seed a new request from what is actually being read.
            Rect visible = new Rect();
            if (getLocalVisibleRect(visible)) {
                int top = visible.top - getTotalPaddingTop();
                int line = lines.getLineForVertical(Math.max(0, top));
                if (line + 1 < lines.getLineCount() && top > (lines.getLineTop(line)
                        + lines.getLineBottom(line)) / 2) line++;
                offset = lines.getLineStart(line);
            }
        }
        return VoiceBiasHints.passagePhrases(source, offset, limit);
    }

    void clearVoiceRange() {
        if (voiceStart < 0 && voiceEnd < 0) return;
        voiceStart = voiceEnd = -1;
        voiceWord = voiceWordCount = 0;
        invalidate();
    }

    int voiceWordCodePoint() {
        return voiceStart < 0 ? -1 : source.codePointCount(0, voiceStart);
    }

    /** Local Y for the last matched word's line; NaN means no laid-out voice range yet. */
    float voiceLineCenterY() {
        Layout layout = getLayout();
        if (layout == null || voiceStart < 0 || voiceEnd <= voiceStart) return Float.NaN;
        int line = layout.getLineForOffset(Math.min(voiceEnd - 1, layout.getText().length() - 1));
        return getTotalPaddingTop() - getScrollY() + (layout.getLineTop(line) + layout.getLineBottom(line)) / 2f;
    }
    private final class WordSpan extends ClickableSpan {
        final ContentStore.Word word;
        final int start, end;

        WordSpan(ContentStore.Word word, int start, int end) {
            this.word = word;
            this.start = start;
            this.end = end;
        }

        @Override public void onClick(View widget) { wordListener.onWord(word, QuranText.this); }
        @Override public void updateDrawState(TextPaint paint) {
            boolean flipped = flipText != null && start >= flippedStart && end <= flippedEnd;
            boolean matched = start >= linkedStart && end <= linkedEnd;
            paint.setColor(flipped ? 0x00000000 : matched ? linkedInk : getCurrentTextColor());
            paint.setUnderlineText(matched && !flipped);
            if (flipped) {
                paint.setShader(null);
                paint.clearShadowLayer();
            }
        }
    }
    private WordSpan spanAt(MotionEvent event){
        Layout layout=getLayout();CharSequence text=getText();
        if(layout==null||!(text instanceof Spanned)||text.length()==0)return null;
        float x=event.getX()-getTotalPaddingLeft()+getScrollX(),y=event.getY()-getTotalPaddingTop()+getScrollY();
        if(x<0||y<0||y>layout.getHeight())return null;
        int line=layout.getLineForVertical((int)y);
        float left=Math.min(layout.getLineLeft(line),layout.getLineRight(line));
        float right=Math.max(layout.getLineLeft(line),layout.getLineRight(line));
        if(x<left||x>right)return null;
        int start=layout.getLineStart(line),end=layout.getLineVisibleEnd(line);
        for(WordSpan span:((Spanned)text).getSpans(start,end,WordSpan.class)){
            int from=Math.max(start,span.start),to=Math.min(end,span.end);
            // The nearest caret can be outside the glyph the reader touched.
            if(from<to&&highlight.boundsForLine(layout,from,to,line,touchBounds)&&touchBounds.contains(x,y))return span;
        }
        return null;
    }
    private void clearPress(){
        removeCallbacks(longPress);
        pressedSpan=null;
        setPressed(false);
        invalidate();
    }
    @Override public boolean onTouchEvent(MotionEvent event){
        switch(event.getActionMasked()){
            case MotionEvent.ACTION_DOWN:
                removeCallbacks(longPress);longPressTriggered=false;
                pressedSpan=spanAt(event);downX=event.getX();downY=event.getY();
                if(pressedSpan==null)return false;
                setPressed(true);invalidate();postDelayed(longPress,ViewConfiguration.getLongPressTimeout());return true;
            case MotionEvent.ACTION_MOVE:
                if(pressedSpan==null)return longPressTriggered;
                if(Math.abs(event.getX()-downX)>touchSlop||Math.abs(event.getY()-downY)>touchSlop){
                    clearPress();
                    ViewParent parent=getParent();if(parent!=null)parent.requestDisallowInterceptTouchEvent(false);
                }
                return true;
            case MotionEvent.ACTION_UP:
                boolean held=longPressTriggered;
                WordSpan tapped=held?null:pressedSpan;
                boolean within=tapped!=null&&Math.abs(event.getX()-downX)<=touchSlop&&Math.abs(event.getY()-downY)<=touchSlop;
                WordSpan released=within?spanAt(event):null;clearPress();longPressTriggered=false;
                if(held)return true;
                if(tapped!=null&&tapped==released){performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);tapped.onClick(this);performClick();}
                return tapped!=null;
            case MotionEvent.ACTION_CANCEL:
                boolean hadPress=pressedSpan!=null||longPressTriggered;clearPress();longPressTriggered=false;return hadPress;
            default:
                return pressedSpan!=null||longPressTriggered;
        }
    }
    @Override public boolean performClick(){super.performClick();return true;}
    void select(ContentStore.Word word) {
        linkedStart = linkedEnd = -1;
        closeMeaningFlip();
        Selection.removeSelection((Spannable)getText());
        clauseStart = word == null ? -1 : source.offsetByCodePoints(0, word.start);
        clauseEnd = word == null ? -1 : source.offsetByCodePoints(0, word.end);
        clauseInk = Glass.WORD_HIGHLIGHT;
        setWordHighlighted(word != null);
        invalidate();
    }
    void selectAligned(int phraseStart, int phraseEnd, int wordStart, int wordEnd, int background, int ink) {
        select(null);
        linkedStart = source.offsetByCodePoints(0, wordStart);
        linkedEnd = source.offsetByCodePoints(0, wordEnd);
        linkedInk = ink;
        clauseStart = source.offsetByCodePoints(0, phraseStart);
        clauseEnd = source.offsetByCodePoints(0, phraseEnd);
        clauseInk = background;
        setWordHighlighted(true);
        invalidate();
    }
    boolean isMeaningFlipped() { return flipText != null; }

    void flipMeaning(ContentStore.Word word, String meaning, int background, int ink) {
        flipAlignedMeaning(word.start, word.end, meaning, background, ink);
    }

    void flipAlignedMeaning(int sourceStart, int sourceEnd, String meaning, int background, int ink) {
        Layout layout = getLayout();
        if (layout == null) return;
        int start = source.offsetByCodePoints(0, sourceStart);
        int end = source.offsetByCodePoints(0, sourceEnd);
        int line = layout.getLineForOffset(start);
        if (line != layout.getLineForOffset(end - 1) || !highlight.boundsForLine(layout, start, end, line, flipBounds)) return;
        flipBounds.offset(getTotalPaddingLeft(), getTotalPaddingTop());
        int inset = Glass.dp(getContext(), 2);
        int width = (int) flipBounds.width() - 2 * inset;
        if (width < Glass.dp(getContext(), 22)) return;
        flipBackground = Appearance.mix(background, ink, .12f);
        TextPaint paint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        paint.setColor(Appearance.readable(ink, flipBackground));
        paint.setTextLocale(java.util.Locale.forLanguageTag("hi-IN"));
        String[] units = meaning.split("\\s+");
        for (int size = 17; size >= 12; size--) {
            paint.setTextSize(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, size, getResources().getDisplayMetrics()));
            paint.setTextScaleX(1f);
            float widest = 1f;
            for (String unit : units) widest = Math.max(widest, paint.measureText(unit));
            float scale = Math.min(1f, (width - 1f) / widest);
            if (scale < .84f) continue;
            paint.setTextScaleX(scale);
            StaticLayout candidate = StaticLayout.Builder.obtain(meaning, 0, meaning.length(), paint, width)
                    .setAlignment(Layout.Alignment.ALIGN_CENTER)
                    .setTextDirection(TextDirectionHeuristics.LTR).setIncludePad(true).build();
            if (candidate.getLineCount() <= 2 && candidate.getHeight() <= flipBounds.height() - 2 * inset) {
                flippedStart = start;
                flippedEnd = end;
                flipText = candidate;
                break;
            }
        }
        if (flipText == null) return;
        announceForAccessibility(meaning);
        invalidate();
    }

    void closeMeaningFlip() {
        if (flipText != null) {
            flipText = null;
            flippedStart = flippedEnd = -1;
            invalidate();
        }
    }

    @Override protected void onDraw(Canvas canvas) {
        highlight.draw(canvas, this, voiceStart, voiceEnd, voiceInk);
        highlight.draw(canvas, this, clauseStart, clauseEnd, clauseInk);
        if (pressedSpan != null) highlight.draw(canvas, this, pressedSpan.start, pressedSpan.end, Glass.WORD_HIGHLIGHT);
        super.onDraw(canvas);
        if (flipText == null) return;
        int saved = canvas.save();
        canvas.clipRect(flipBounds);
        flipPanel.setColor(flipBackground);
        float radius = Glass.dp(getContext(), 6);
        float halfHeight = flipText.getHeight() / 2f + radius;
        canvas.drawRoundRect(flipBounds.left, flipBounds.centerY() - halfHeight,
                flipBounds.right, flipBounds.centerY() + halfHeight, radius, radius, flipPanel);
        canvas.translate(flipBounds.centerX() - flipText.getWidth() / 2f, flipBounds.centerY() - flipText.getHeight() / 2f);
        flipText.draw(canvas);
        canvas.restoreToCount(saved);
    }

    @Override protected void onDetachedFromWindow() {
        closeMeaningFlip();
        clearPress();
        super.onDetachedFromWindow();
    }

    /** Full tapped line bounds in window coordinates; no glyph layout or scroll changes. */
    Rect wordLines(ContentStore.Word word) {
        Layout layout=getLayout();if(layout==null)return null;int[] at=new int[2];getLocationInWindow(at);
        int start=source.offsetByCodePoints(0,word.start),end=source.offsetByCodePoints(0,word.end);
        return new Rect(at[0],at[1]+getTotalPaddingTop()+layout.getLineTop(layout.getLineForOffset(start))-getScrollY(),
            at[0]+getWidth(),at[1]+getTotalPaddingTop()+layout.getLineBottom(layout.getLineForOffset(Math.max(start,end-1)))-getScrollY());
    }
}

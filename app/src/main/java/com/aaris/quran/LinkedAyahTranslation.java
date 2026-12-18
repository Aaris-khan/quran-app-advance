package com.aaris.quran;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.BidiFormatter;
import android.text.Layout;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextPaint;
import android.text.method.LinkMovementMethod;
import android.text.style.ClickableSpan;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.text.style.StyleSpan;
import android.view.Gravity;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.HashMap;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;

/** One explanation and one selection shared by both scripts in the same ayah. */
final class LinkedAyahTranslation extends LinearLayout {
    interface Selection {
        void choose(LinkedAyahTranslation owner, ContentStore.Word word, boolean fromArabic, boolean hold);
    }

    /** The detail sheet keeps the exact selection scope, including every phrase member. */
    static final class DetailsSelection {
        final List<ContentStore.Word> words;
        final String contextMeaning, teacherNote;

        DetailsSelection(List<ContentStore.Word> words, String contextMeaning, String teacherNote) {
            this.words = Collections.unmodifiableList(new ArrayList<>(words));
            this.contextMeaning = contextMeaning;
            this.teacherNote = teacherNote;
        }

        static DetailsSelection single(ContentStore.Word word) {
            return new DetailsSelection(Collections.singletonList(word), "", "");
        }
    }

    private final QuranText arabic;
    private final Appearance appearance;
    private final TextView translation, gloss, note, details;
    private final LinearLayout explanation;
    private final int clauseColor, wordColor, translationColor;
    private final Map<String, Target> targets = new HashMap<>();
    private final List<Passage> passages;
    private final Selection selection;
    private Target selected;
    private ContentStore.Word selectedWord;
    private final RoundedTextHighlight highlight;
    private boolean selectedFromArabic;
    private boolean hindiHeld;
    private Consumer<String> openContinuation;
    private final Map<String, LinkedAyahTranslation> continuationSources = new HashMap<>();
    private final List<LinkedAyahTranslation> continuationReaders = new ArrayList<>();

    void setContinuationListener(Consumer<String> listener) {
        openContinuation = listener;
    }

    void connectContinuationFrom(LinkedAyahTranslation source) {
        if (source == null || source == this) return;
        for (Passage passage : passages) {
            for (ReadingAlignment.Segment segment : passage.clause.hindi) {
                if (segment.continuedFrom != null && source.continuationWord(segment.continuedFrom) != null) {
                    LinkedAyahTranslation previous = continuationSources.put(segment.continuedFrom, source);
                    if (previous != null && previous != source && !continuationSources.containsValue(previous)) {
                        previous.continuationReaders.remove(this);
                    }
                    if (!source.continuationReaders.contains(this)) source.continuationReaders.add(this);
                }
            }
        }
    }

    /** Resolve reviewed on-page continuations using their exact earlier word IDs. */
    void connectDisplayedContinuations(int surah, int ayah, List<LinkedAyahTranslation> earlierReaders) {
        boolean paraFourteen = surah == 15 || surah == 16;
        boolean paraFifteen = surah == 17 || surah == 18 && ayah <= 74;
        boolean paraEightSending = surah == 7 && (ayah == 65 || ayah == 73 || ayah == 80 || ayah == 85);
        if (paraFourteen || paraFifteen || paraEightSending) {
            // A source can be several ayahs earlier and can serve more than one
            // later ayah: 16:8 continues 16:5, 18:1 serves 18:2/4, and
            // 7:59 serves 7:65/73/80/85.
            // connectContinuationFrom still requires the exact authored word ID.
            for (LinkedAyahTranslation source : earlierReaders) connectContinuationFrom(source);
        } else if (!earlierReaders.isEmpty()
                && (surah >= 67 && surah <= 77 || surah == 30 && ayah == 18
                || surah == 4 && ayah == 24
                || surah == 9 && ayah == 118 || surah == 10 && ayah == 105
                || surah == 6 && ayah == 157)) {
            // Para 5 carries the predicate from the exact adjacent 4:23 source.
            // Para 11 carries verbs from the exact adjacent 9:117 and 10:104
            // sources; 6:157 carries the negative purpose from 6:156.
            // These reviewed adjacent continuations retain their narrow policy.
            connectContinuationFrom(earlierReaders.get(earlierReaders.size() - 1));
        }
    }

    private boolean hasContinuationSelection() {
        for (Map.Entry<String, LinkedAyahTranslation> entry : continuationSources.entrySet()) {
            ContentStore.Word word = entry.getValue().selectedWord;
            if (word != null && entry.getKey().equals(word.id)) return true;
        }
        return false;
    }

    private void invalidateContinuationReaders() {
        for (LinkedAyahTranslation reader : continuationReaders) reader.translation.invalidate();
    }

    private void disconnectContinuations() {
        for (LinkedAyahTranslation source : continuationSources.values()) source.continuationReaders.remove(this);
        continuationSources.clear();
        for (LinkedAyahTranslation reader : continuationReaders) {
            reader.continuationSources.entrySet().removeIf(entry -> entry.getValue() == this);
            reader.translation.invalidate();
        }
        continuationReaders.clear();
    }

    private ContentStore.Word continuationWord(String id) {
        Target target = targets.get(id);
        if (target == null || target.link.firstWord != target.link.lastWord) return null;
        return target.passage.wordAt(target.link.firstWord);
    }

    private static final class Passage {
        final ReadingAlignment.Clause clause;
        final List<ContentStore.Word> words;
        final boolean opening;
        final int first, last;

        Passage(ReadingAlignment.Clause clause, List<ContentStore.Word> words, boolean opening) {
            this.clause = clause;
            this.words = words;
            this.opening = opening;
            first = clause.links.get(0).firstWord;
            last = clause.links.get(clause.links.size() - 1).lastWord;
        }

        ContentStore.Word wordAt(int position) { return words.get(position - 1); }
    }

    private static final class Target {
        final Passage passage;
        final ReadingAlignment.Link link;

        Target(Passage passage, ReadingAlignment.Link link) {
            this.passage = passage;
            this.link = link;
        }
    }

    static LinkedAyahTranslation create(Context context, QuranText arabic, List<ContentStore.Word> words,
                                       List<ReadingAlignment.Clause> clauses, List<ReadingAlignment.Clause> opening,
                                       Appearance appearance,
                                       boolean highContrast, Selection selection, Consumer<DetailsSelection> openDetails) {
        List<ContentStore.Word> body = new ArrayList<>();
        List<ContentStore.Word> prefix = new ArrayList<>();
        for (ContentStore.Word word : words) {
            if (word.id.contains(":W:") && word.position > 0) body.add(word);
            else if (word.id.contains(":B:")) prefix.add(word);
        }
        if (clauses.isEmpty() || body.isEmpty()) return null;
        List<ReadingAlignment.Link> lastClause = clauses.get(clauses.size() - 1).links;
        if (lastClause.get(lastClause.size() - 1).lastWord != body.size()) return null;
        for (int i = 0; i < body.size(); i++) if (body.get(i).position != i + 1) return null;
        List<Passage> passages = new ArrayList<>();
        // The unnumbered opening reuses Al-Fatihah 1:1 with its own word IDs and offsets.
        if (!opening.isEmpty() && !prefix.isEmpty()) {
            List<ReadingAlignment.Link> lastOpening = opening.get(opening.size() - 1).links;
            if (lastOpening.get(lastOpening.size() - 1).lastWord == prefix.size()) {
                for (ReadingAlignment.Clause clause : opening) passages.add(new Passage(clause, prefix, true));
            }
        }
        for (ReadingAlignment.Clause clause : clauses) passages.add(new Passage(clause, body, false));
        return new LinkedAyahTranslation(context, arabic, passages, appearance, highContrast, selection, openDetails);
    }

    private LinkedAyahTranslation(Context context, QuranText arabic, List<Passage> passages, Appearance appearance,
                                  boolean highContrast, Selection selection, Consumer<DetailsSelection> openDetails) {
        super(context);
        this.arabic = arabic;
        this.passages = passages;
        this.appearance = appearance;
        this.selection = selection;
        setOrientation(VERTICAL);
        setLayoutDirection(LAYOUT_DIRECTION_LTR);
        highlight = new RoundedTextHighlight(context);
        int surface = appearance.effectiveSurface();
        clauseColor = Appearance.mix(surface, appearance.accent, highContrast ? .22f : .10f);
        wordColor = Appearance.readableAcross(appearance.accent, surface, clauseColor);
        translationColor = Appearance.readableAcross(appearance.translationInk(), surface, clauseColor);
        translation = new TextView(context) {
            @Override protected void onDraw(Canvas canvas) {
                if ((selected != null || hasContinuationSelection())
                        && getText() instanceof Spanned) {
                    Spanned hindi = (Spanned) getText();
                    for (HindiSpan span : hindi.getSpans(0, hindi.length(), HindiSpan.class)) {
                        if (span.isActive()) {
                            highlight.draw(canvas, this, hindi.getSpanStart(span), hindi.getSpanEnd(span), clauseColor);
                        }
                    }
                }
                super.onDraw(canvas);
            }
        };
        styleText(translation, appearance.translationSize, translationColor);
        translation.setPadding(Glass.dp(context, 3), 0, Glass.dp(context, 3), 0);
        translation.setLineSpacing(Glass.dp(context, 4), 1.12f);
        translation.setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE);
        translation.setHighlightColor(0x00000000);
        translation.setMovementMethod(LinkMovementMethod.getInstance());
        for (Passage passage : passages) {
            for (ReadingAlignment.Link link : passage.clause.links) {
                Target target = new Target(passage, link);
                for (int word = link.firstWord; word <= link.lastWord; word++) {
                    targets.put(passage.wordAt(word).id, target);
                }
            }
        }
        renderTranslation(false);
        if (arabic.useHindiWordTouches) installHindiWordTouches(context);
        else installHindiHold(context);
        addView(translation, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        explanation = new LinearLayout(context);
        explanation.setOrientation(VERTICAL);
        GradientDrawable background = new GradientDrawable();
        background.setCornerRadius(Glass.dp(context, Math.min(appearance.corners, 16)));
        background.setColor(clauseColor);
        background.setStroke(Glass.dp(context, 1), Appearance.mix(surface, appearance.accent, .22f));
        explanation.setBackground(background);
        LayoutParams explanationSize = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        explanationSize.topMargin = Glass.dp(context, 9);
        addView(explanation, explanationSize);

        LinearLayout summary = new LinearLayout(context);
        summary.setGravity(Gravity.CENTER_VERTICAL);
        explanation.addView(summary, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        gloss = text(Math.max(15, appearance.translationSize - 1), translationColor);
        gloss.setPadding(Glass.dp(context, 12), Glass.dp(context, 5), 0, Glass.dp(context, 5));
        gloss.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        summary.addView(gloss, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));
        String clearLabel = "Clear word highlight";
        FrameLayout clear = new FrameLayout(context);
        clear.setContentDescription(clearLabel);
        clear.setTooltipText(clearLabel);
        clear.setFocusable(true);
        clear.setBackground(Glass.roundedTouch(context, Color.TRANSPARENT, Color.TRANSPARENT, 12));
        Glass.Icon close = new Glass.Icon(context, "close");
        close.color = wordColor;
        int glyph = Glass.dp(context, 19);
        clear.addView(close, new FrameLayout.LayoutParams(glyph, glyph, Gravity.CENTER));
        clear.setOnClickListener(view -> clearSelection());
        summary.addView(clear, new LayoutParams(Glass.dp(context, 48), Glass.dp(context, 48)));

        note = text(Math.max(14, appearance.translationSize - 2), translationColor);
        note.setPadding(Glass.dp(context, 12), 0, Glass.dp(context, 12), 0);
        note.setLineSpacing(Glass.dp(context, 2), 1.08f);
        explanation.addView(note);
        details = text(14, wordColor);
        details.setText("और समझें");
        details.setPadding(Glass.dp(context, 12), 0, Glass.dp(context, 12), 0);
        details.setMinHeight(Glass.dp(context, 48));
        details.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        details.setFocusable(true);
        details.setOnClickListener(view -> {
            DetailsSelection value = detailsSelection();
            if (value != null) openDetails.accept(value);
        });
        explanation.addView(details);
        explanation.setVisibility(GONE);

        arabic.setWordListeners((word, view) -> {
            if (!targets.containsKey(word.id)) { clearSelection(); openDetails.accept(DetailsSelection.single(word)); }
            else selection.choose(this, word, true, false);
        }, (word, view) -> {
            if (!targets.containsKey(word.id)) { clearSelection(); openDetails.accept(DetailsSelection.single(word)); }
            else selection.choose(this, word, true, true);
        });
    }

    private TextView text(float size, int color) {
        TextView text = new TextView(getContext());
        styleText(text, size, color);
        return text;
    }
    private static void styleText(TextView text, float size, int color) {
        text.setTextSize(size);
        text.setTextColor(color);
        text.setTextLocale(Locale.forLanguageTag("hi-IN"));
        text.setTextDirection(TEXT_DIRECTION_LTR);
        text.setGravity(Gravity.START);
    }
    private void showGloss(Target target, ContentStore.Word word, boolean fromArabic) {
        ReadingAlignment.WordMeaning specific = fromArabic ? target.passage.clause.wordMeanings.get(word.position) : null;
        int first = specific == null ? target.link.firstWord : word.position;
        int last = specific == null ? target.link.lastWord : word.position;
        StringBuilder phrase = new StringBuilder();
        for (int position = first; position <= last; position++) {
            if (phrase.length() > 0) phrase.append(' ');
            phrase.append(target.passage.wordAt(position).arabic);
        }
        SpannableStringBuilder text = new SpannableStringBuilder(BidiFormatter.getInstance(false).unicodeWrap(phrase.toString()));
        int arabicEnd = text.length();
        text.setSpan(new ForegroundColorSpan(wordColor), 0, arabicEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        text.setSpan(new RelativeSizeSpan(1.22f), 0, arabicEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        String meaning = specific == null || specific.contextMeaning.isEmpty() ? target.link.gloss : specific.contextMeaning;
        text.append("  ·  ").append(meaning);
        gloss.setText(text);
    }
    private final class HindiSpan extends ClickableSpan {
        final Target target;
        final List<Target> owners;
        final String continuedFrom;
        HindiSpan(Target target, List<Target> owners, String continuedFrom) {
            this.continuedFrom = continuedFrom;
            this.target = target;
            this.owners = owners;
        }
        @Override public void onClick(View widget) {
            activate(false);
        }
        void activate(boolean hold) {
            if (continuedFrom != null) {
                clearSelection();
                LinkedAyahTranslation source = continuationSources.get(continuedFrom);
                ContentStore.Word sourceWord = source == null ? null : source.continuationWord(continuedFrom);
                if (sourceWord != null) {
                    QuranText sourceArabic = source.arabic;
                    sourceArabic.requestRectangleOnScreen(
                            new Rect(0, 0, sourceArabic.getWidth(), sourceArabic.getHeight()), true);
                    source.selection.choose(source, sourceWord, false, hold);
                } else if (openContinuation != null) {
                    openContinuation.accept(continuedFrom);
                }
                return;
            }
            selection.choose(LinkedAyahTranslation.this, target.passage.wordAt(target.link.firstWord), false, hold);
        }
        boolean isActive() {
            LinkedAyahTranslation source = continuationSources.get(continuedFrom);
            return owners.contains(selected) || source != null && source.selectedWord != null
                    && continuedFrom.equals(source.selectedWord.id);
        }
        @Override public void updateDrawState(TextPaint paint) {
            boolean active = isActive();
            paint.setColor(active ? wordColor : translation.getCurrentTextColor());
            paint.setUnderlineText(active);
        }
    }

    private void renderTranslation(boolean expanded) {
        SpannableStringBuilder hindi = new SpannableStringBuilder();
        boolean afterOpening = false;
        for (Passage passage : passages) {
            if (hindi.length() > 0) hindi.append(expanded || (afterOpening && !passage.opening) ? "\n\n" : " ");
            afterOpening = passage.opening;
            int clauseStart = hindi.length();
            for (ReadingAlignment.Segment segment : passage.clause.hindi) {
                int start = hindi.length();
                hindi.append(segment.text);
                if (segment.link == null && segment.continuedFrom == null) continue;
                while (start < hindi.length() && Character.isWhitespace(hindi.charAt(start))) start++;
                if (start < hindi.length()) {
                    List<Target> owners = new ArrayList<>();
                    for (ReadingAlignment.Link owner : segment.owners) {
                        owners.add(targets.get(passage.wordAt(owner.firstWord).id));
                    }
                    // A shared Hindi fragment keeps its original reverse-tap target.
                    Target primary = segment.link == null ? null : targets.get(passage.wordAt(segment.link.firstWord).id);
                    hindi.setSpan(new HindiSpan(primary, owners, segment.continuedFrom),
                            start, hindi.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                }
            }
            String connector = passage.clause.connector;
            if (expanded && connector != null && !connector.isEmpty()
                    && hindi.subSequence(clauseStart, hindi.length()).toString().startsWith(connector)) {
                hindi.setSpan(new StyleSpan(Typeface.BOLD), clauseStart,
                        clauseStart + connector.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
        }
        translation.setText(hindi, TextView.BufferType.SPANNABLE);
    }

    private HindiSpan hindiSpanAt(MotionEvent event, RectF bounds) {
        Layout layout = translation.getLayout();
        if (layout == null || !(translation.getText() instanceof Spanned)) return null;
        Spanned text = (Spanned) translation.getText();
        float x = event.getX() - translation.getTotalPaddingLeft() + translation.getScrollX();
        float y = event.getY() - translation.getTotalPaddingTop() + translation.getScrollY();
        if (y < 0 || y >= layout.getHeight()) return null;
        int line = layout.getLineForVertical((int) y);
        int start = layout.getLineStart(line), end = layout.getLineVisibleEnd(line);
        for (HindiSpan span : text.getSpans(start, end, HindiSpan.class)) {
            int from = Math.max(start, text.getSpanStart(span));
            int to = Math.min(end, text.getSpanEnd(span));
            while (from < to && Character.isWhitespace(text.charAt(from))) from++;
            while (from < to && Character.isWhitespace(text.charAt(to - 1))) to--;
            if (from < to && highlight.boundsForLine(layout, from, to, line, bounds)
                    && bounds.contains(x, y)) return span;
        }
        return null;
    }

    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private void installHindiWordTouches(Context context) {
        GestureDetector gestures = new GestureDetector(context, new GestureDetector.SimpleOnGestureListener() {
            private final RectF bounds = new RectF();
            private HindiSpan pressed;

            @Override public boolean onDown(MotionEvent event) {
                pressed = hindiSpanAt(event, bounds);
                return true;
            }
            @Override public boolean onSingleTapUp(MotionEvent event) {
                if (pressed != null && pressed == hindiSpanAt(event, bounds)) pressed.onClick(translation);
                return true;
            }
            @Override public void onLongPress(MotionEvent event) {
                if (pressed == null || pressed != hindiSpanAt(event, bounds)) return;
                translation.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
                pressed.activate(true);
            }
        });
        translation.setOnTouchListener((view, event) -> {
            gestures.onTouchEvent(event);
            return true;
        });
    }

    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private void installHindiHold(Context context) {
        GestureDetector gestures = new GestureDetector(context, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent event) { return true; }
            @Override public void onLongPress(MotionEvent event) {
                int offset = translation.getOffsetForPosition(event.getX(), event.getY());
                if (!(translation.getText() instanceof Spanned) || offset < 0) return;
                HindiSpan[] spans = ((Spanned) translation.getText()).getSpans(offset, offset, HindiSpan.class);
                if (spans.length == 0) return;
                hindiHeld = true;
                translation.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
                spans[0].activate(true);
            }
        });
        translation.setOnTouchListener((view, event) -> {
            if (event.getActionMasked() == MotionEvent.ACTION_DOWN) hindiHeld = false;
            gestures.onTouchEvent(event);
            if (hindiHeld) {
                if (event.getActionMasked() == MotionEvent.ACTION_UP || event.getActionMasked() == MotionEvent.ACTION_CANCEL) hindiHeld = false;
                return true;
            }
            return false;
        });
    }

    boolean select(ContentStore.Word word, boolean fromArabic, boolean hold) {
        Target next = targets.get(word.id);
        if (next == null) return false;
        Passage passage = next.passage;
        ReadingAlignment.WordMeaning specific = fromArabic ? passage.clause.wordMeanings.get(word.position) : null;
        ContentStore.Word first = specific == null ? passage.wordAt(next.link.firstWord) : word;
        ContentStore.Word last = specific == null ? passage.wordAt(next.link.lastWord) : word;
        String selectedMeaning = specific == null || specific.contextMeaning.isEmpty() ? next.link.gloss : specific.contextMeaning;
        boolean sameWord = selectedWord != null && selectedWord.id.equals(word.id) && selectedFromArabic == fromArabic;
        if (sameWord && !hold) {
            // Repeated taps toggle only the inline gloss, never the linked Hindi selection.
            if (fromArabic) {
                if (arabic.isMeaningFlipped()) arabic.closeMeaningFlip();
                else arabic.flipAlignedMeaning(first.start, last.end, selectedMeaning, clauseColor, wordColor);
            }
            return false;
        }
        boolean firstSelection = selected == null;
        selected = next;
        selectedWord = word;
        selectedFromArabic = fromArabic;
        if (firstSelection) renderTranslation(true);
        translation.invalidate();
        invalidateContinuationReaders();
        arabic.selectAligned(passage.wordAt(passage.first).start, passage.wordAt(passage.last).end,
                first.start, last.end, clauseColor, wordColor);
        showGloss(next, word, fromArabic);
        note.setText(learningNote(next, word, fromArabic));
        note.setVisibility(VISIBLE);
        details.setVisibility(hold ? VISIBLE : GONE);
        explanation.setVisibility(VISIBLE);
        if (firstSelection && !appearance.reducedEffects && ValueAnimator.areAnimatorsEnabled()) {
            explanation.setAlpha(0f);
            explanation.animate().alpha(1f).setDuration(145).start();
        }
        translation.announceForAccessibility(selectedMeaning);
        return !sameWord || hold;
    }

    private String learningNote(Target target, ContentStore.Word word, boolean fromArabic) {
        ReadingAlignment.Link link = target.link;
        ReadingAlignment.Clause clause = target.passage.clause;
        ReadingAlignment.WordMeaning specific = fromArabic ? clause.wordMeanings.get(word.position) : null;
        String result = mergeLearningNotes(specific == null ? "" : specific.teacherNote,
                link.teacherNote, clause.note);
        String context = link.gloss;
        String base = link.firstWord == link.lastWord ? link.baseMeaning : "";
        if (specific != null) {
            if (!specific.contextMeaning.isEmpty() && !specific.contextMeaning.equals(context)) {
                context = specific.contextMeaning;
                result = "इस शब्द का संदर्भ में अर्थ है " + context + "।\n" + result;
            }
            base = specific.baseMeaning;
        }
        if (!base.isEmpty() && !base.equals(context)) result = "आम अर्थ: " + base + "\n" + result;
        return result;
    }

    private static String mergeLearningNotes(String... candidates) {
        List<String> notes = new ArrayList<>();
        for (String candidate : candidates) {
            String next = candidate.trim();
            if (next.isEmpty()) continue;
            boolean covered = false;
            for (String existing : notes) if (existing.contains(next)) { covered = true; break; }
            if (covered) continue;
            // Prefer the complete explanation when one note already contains another.
            for (int i = notes.size() - 1; i >= 0; i--) {
                if (next.contains(notes.get(i))) notes.remove(i);
            }
            notes.add(next);
        }
        StringBuilder result = new StringBuilder();
        for (String value : notes) {
            if (result.length() > 0) result.append('\n');
            result.append(value);
        }
        return result.toString();
    }

    TextView readingText() { return translation; }
    boolean hasSelection() { return selected != null; }

    DetailsSelection detailsSelection() {
        if (selected == null || selectedWord == null) return null;
        if (selectedFromArabic || selected.link.firstWord == selected.link.lastWord) {
            return DetailsSelection.single(selectedWord);
        }
        List<ContentStore.Word> members = new ArrayList<>();
        for (int position = selected.link.firstWord; position <= selected.link.lastWord; position++) {
            members.add(selected.passage.wordAt(position));
        }
        String groupNote = mergeLearningNotes(selected.link.teacherNote, selected.passage.clause.note);
        return new DetailsSelection(members, selected.link.gloss, groupNote);
    }

    void clearSelection() {
        if (selected == null) return;
        selected = null;
        selectedWord = null;
        renderTranslation(false);
        translation.invalidate();
        invalidateContinuationReaders();
        arabic.select(null);
        explanation.animate().cancel();
        explanation.setAlpha(1);
        explanation.setVisibility(GONE);
    }

    @Override protected void onDetachedFromWindow() {
        clearSelection();
        disconnectContinuations();
        super.onDetachedFromWindow();
    }
}

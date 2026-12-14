package com.aaris.quran;

import static org.junit.Assert.*;

import android.app.Activity;
import android.content.Context;
import android.os.SystemClock;
import android.text.Layout;
import android.text.Spanned;
import android.text.TextPaint;
import android.text.style.ClickableSpan;
import android.view.MotionEvent;
import android.view.View;
import android.widget.TextView;
import com.aaris.quran.core.Ayah;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

/** Dedicated Para 1 coverage supplements every retained ReaderHitTest case. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class ParaOneReviewTest {
    private static final Path REPO = Path.of(System.getProperty("aaris.repo")).toAbsolutePath();
    private static final String DIRECTORY = "juz-01-word-review-2026-12-10";
    private static final Pattern LEXICAL = Pattern.compile("[\\p{L}\\p{M}\\p{N}]+");
    // Edition 1.3.99 (e3e3aff): 1:7 replaces "ग़ज़ब हुआ" with "सख़्त नाराज़गी हुई",
    // adding one linked lexical run while retaining the same Arabic owner.
    private static final int HINDI_TARGETS = 5459;

    @Before public void requireApi35() {
        assertEquals(35, RuntimeEnvironment.getApiLevel());
        assertEquals(35, android.os.Build.VERSION.SDK_INT);
    }

    private static Object helper(String name, Class<?>[] types, Object... args) throws Exception {
        Method method = ReaderHitTest.class.getDeclaredMethod(name, types);
        method.setAccessible(true);
        try { return method.invoke(new ReaderHitTest(), args); }
        catch (InvocationTargetException error) {
            Throwable cause = error.getCause();
            if (cause instanceof Error) throw (Error) cause;
            if (cause instanceof Exception) throw (Exception) cause;
            throw error;
        }
    }

    private static Object field(Object target, String name) throws Exception {
        var value = target.getClass().getDeclaredField(name);
        value.setAccessible(true);
        return value.get(target);
    }

    private static Context assets() throws Exception {
        return (Context) helper("contextWithAssets", new Class<?>[]{});
    }

    @SuppressWarnings("unchecked")
    private static List<ContentStore.Word> words(Ayah ayah) throws Exception {
        return (List<ContentStore.Word>) helper("words", new Class<?>[]{Ayah.class}, ayah);
    }

    @SuppressWarnings("unchecked")
    private static List<String> selectedHindi(LinkedAyahTranslation linked) throws Exception {
        return (List<String>) helper("selectedHindi", new Class<?>[]{LinkedAyahTranslation.class}, linked);
    }

    private static boolean detailsVisible(LinkedAyahTranslation linked) throws Exception {
        // Since 6120973 both gestures keep selection; only a hold shows details.
        return (Boolean) helper("detailsVisible", new Class<?>[]{LinkedAyahTranslation.class}, linked);
    }

    private static QuranText reader(Ayah ayah, List<ContentStore.Word> words, int width) throws Exception {
        QuranText.Listener fallback = (word, owner) -> fail("Unexpected fallback " + word.id);
        return (QuranText) helper("reader", new Class<?>[]{Ayah.class, List.class,
                QuranText.Listener.class, int.class}, ayah, words, fallback, width);
    }

    private static void underline(QuranText arabic, List<ContentStore.Word> words) throws Exception {
        if (words.isEmpty()) {
            Spanned text = (Spanned) arabic.getText();
            for (ClickableSpan span : text.getSpans(0, text.length(), ClickableSpan.class)) {
                TextPaint paint = new TextPaint(); span.updateDrawState(paint);
                assertFalse("A clear reader has no Arabic word underlined", paint.isUnderlineText());
            }
            return;
        }
        helper("assertArabicUnderlinedWords", new Class<?>[]{QuranText.class, List.class}, arabic, words);
    }

    private static void clauseBounds(QuranText arabic, Ayah ayah, List<ContentStore.Word> words,
            int prefix, ReadingAlignment.Clause clause) throws Exception {
        ContentStore.Word first = words.get(prefix + clause.links.get(0).firstWord - 1);
        ContentStore.Word last = words.get(prefix + clause.links.get(clause.links.size() - 1).lastWord - 1);
        assertEquals("Complete source clause start " + first.id,
                ayah.arabic.offsetByCodePoints(0, first.start), field(arabic, "clauseStart"));
        assertEquals("Complete source clause end " + last.id,
                ayah.arabic.offsetByCodePoints(0, last.end), field(arabic, "clauseEnd"));
    }

    private static List<Ayah> verses() throws Exception {
        List<Ayah> result = new ArrayList<>();
        for (String line : Files.readAllLines(REPO.resolve("source-vault/tanzil/quran-uthmani.txt"))) {
            if (!line.matches("^\\d+\\|\\d+\\|.*")) continue;
            String[] parts = line.split("\\|", 3);
            int surah = Integer.parseInt(parts[0]), number = Integer.parseInt(parts[1]);
            if (surah > 2 || surah == 2 && number > 141) break;
            result.add(new Ayah(surah, number, parts[2], "", result.size()));
        }
        assertEquals("The complete first para", 148, result.size());
        return result;
    }

    private static List<ReadingAlignment.Clause> opening(EasyHindiStore store, Ayah ayah) {
        return ayah.surah == 2 && ayah.number == 1 ? store.clauses(1, 1) : List.of();
    }

    private static void assertParaOne(Ayah ayah) {
        assertTrue("Independent case stays inside Para 1", ayah.surah == 1 && ayah.number >= 1 && ayah.number <= 7
                || ayah.surah == 2 && ayah.number >= 1 && ayah.number <= 141);
    }

    private static final class Probe implements LinkedAyahTranslation.Selection {
        int count;
        ContentStore.Word word;
        boolean arabic, hold;
        @Override public void choose(LinkedAyahTranslation owner, ContentStore.Word word,
                boolean fromArabic, boolean hold) {
            count++; this.word = word; this.arabic = fromArabic; this.hold = hold;
            owner.select(word, fromArabic, hold);
        }
        void check(int before, ContentStore.Word expected, boolean arabic, boolean hold) {
            assertEquals("Exactly one new gesture callback " + expected.id, before + 1, count);
            assertSame("Exact callback identity " + expected.id, expected, word);
            assertEquals("Preserved source script " + expected.id, arabic, this.arabic);
            assertEquals("Preserved gesture type " + expected.id, hold, this.hold);
        }
    }

    private static LinkedAyahTranslation linked(Context context, EasyHindiStore store, Ayah ayah,
            QuranText arabic, List<ContentStore.Word> words, Probe probe) {
        Appearance theme = new Appearance(); theme.reducedEffects = true;
        LinkedAyahTranslation value = LinkedAyahTranslation.create(context, arabic, words,
                store.clauses(ayah.surah, ayah.number), opening(store, ayah), theme, false,
                probe, selected -> fail("Unexpected fallback sheet"));
        assertNotNull(ayah.id, value);
        return value;
    }

    private static void start(LinkedAyahTranslation linked, List<ContentStore.Word> words,
            List<ContentStore.Word> target, boolean expanded) throws Exception {
        linked.clearSelection();
        if (!expanded) return;
        ContentStore.Word seed = words.stream().filter(word -> !target.contains(word)).findFirst().orElseThrow();
        assertTrue("A different Arabic word opens the reading clauses", linked.select(seed, true, false));
        assertSame(seed, field(linked, "selectedWord"));
    }

    private static List<String> fragments(ReadingAlignment.Clause clause, ReadingAlignment.Link link) {
        return clause.hindi.stream().filter(segment -> segment.owners.contains(link))
                .map(segment -> segment.text.stripLeading()).toList();
    }

    private static JSONArray cases(String file) throws Exception {
        Path path = REPO.resolve("docs/easy-hindi-reviews/" + DIRECTORY + "/" + file);
        return Files.isRegularFile(path) ? new JSONArray(Files.readString(path)) : new JSONArray();
    }

    private static String lexicalText(String text) {
        List<String> tokens = new ArrayList<>(); Matcher matcher = LEXICAL.matcher(text);
        while (matcher.find()) tokens.add(matcher.group());
        return String.join(" ", tokens);
    }

    private static boolean approvedNeutral(Ayah ayah, String text, JSONArray cases) throws Exception {
        int matches = 0;
        for (int i = 0; i < cases.length(); i++) {
            JSONObject row = cases.optJSONObject(i);
            if (row != null && (ayah.surah + ":" + ayah.number).equals(row.optString("ref"))
                    && lexicalText(text).equals(lexicalText(row.optString("text")))
                    && row.getJSONArray("expectedWords").length() == 0
                    && !row.getString("reason").isBlank()) matches++;
        }
        return matches == 1;
    }

    @Test public void everyArabicWordTapAndHoldAt360() throws Exception { arabicTraversal(360); }
    @Test public void everyArabicWordTapAndHoldAt510() throws Exception { arabicTraversal(510); }

    private void arabicTraversal(int width) throws Exception {
        Context context = assets(); EasyHindiStore store = new EasyHindiStore(context);
        assertTrue(store.available());
        int bodyCount = 0, openingCount = 0, gestures = 0;
        try (var controller = Robolectric.buildActivity(Activity.class).setup().visible()) {
            for (Ayah ayah : verses()) {
                List<ContentStore.Word> words = words(ayah);
                QuranText arabic = reader(ayah, words, width);
                helper("attachJuzSixArabic", new Class<?>[]{Activity.class, QuranText.class, int.class},
                        controller.get(), arabic, width);
                Probe probe = new Probe();
                LinkedAyahTranslation linked = linked(context, store, ayah, arabic, words, probe);
                for (ContentStore.Word word : words) {
                    boolean prefatory = word.id.contains(":B:");
                    int position = prefatory ? words.indexOf(word) + 1 : word.position;
                    if (prefatory) openingCount++; else bodyCount++;
                    List<ReadingAlignment.Clause> clauses = prefatory ? opening(store, ayah)
                            : store.clauses(ayah.surah, ayah.number);
                    ReadingAlignment.Clause clause = clauses.stream().filter(value -> value.links.stream()
                            .anyMatch(link -> link.firstWord <= position && position <= link.lastWord)).findFirst().orElseThrow();
                    ReadingAlignment.Link link = clause.links.stream().filter(value -> value.firstWord <= position
                            && position <= value.lastWord).findFirst().orElseThrow();
                    ReadingAlignment.WordMeaning meaning = store.wordMeaning(word.id, word.ayahId, word.position);
                    assertNotNull("Every body/opening word has an individual card " + word.id, meaning);
                    assertFalse(meaning.baseMeaning.isBlank()); assertFalse(meaning.contextMeaning.isBlank());
                    assertFalse(meaning.teacherNote.isBlank());
                    List<String> expectedHindi = fragments(clause, link);
                    int prefix = !prefatory && !opening(store, ayah).isEmpty() ? 4 : 0;
                    assertTrue("Every Arabic word owns lexical Hindi " + word.id,
                            expectedHindi.stream().anyMatch(text -> LEXICAL.matcher(text).find()));
                    for (boolean expanded : new boolean[]{false, true}) for (boolean hold : new boolean[]{false, true}) {
                        start(linked, words, List.of(word), expanded);
                        int before = probe.count;
                        helper("touchJuzTwentyOneSourceWord", new Class<?>[]{Ayah.class, ContentStore.Word.class,
                                QuranText.class, boolean.class}, ayah, word, arabic, hold);
                        probe.check(before, word, true, hold);
                        assertSame(word, field(linked, "selectedWord"));
                        assertEquals(hold, detailsVisible(linked));
                        underline(arabic, List.of(word));
                        clauseBounds(arabic, ayah, words, prefix, clause);
                        assertEquals(expectedHindi, selectedHindi(linked));
                        assertEquals("An Arabic card retains only that word", List.of(word), linked.detailsSelection().words);
                        TextView gloss = (TextView) field(linked, "gloss"), note = (TextView) field(linked, "note");
                        assertTrue(gloss.getText().toString().endsWith("  ·  " + meaning.contextMeaning));
                        assertEquals(View.VISIBLE, note.getVisibility());
                        assertTrue("The exact individual note stays visible " + word.id,
                                note.getText().toString().contains(meaning.teacherNote.trim()));
                        if (!meaning.baseMeaning.equals(meaning.contextMeaning)) assertTrue(
                                note.getText().toString().contains(meaning.baseMeaning));
                        gestures++;
                    }
                    linked.clearSelection();
                }
            }
        }
        assertEquals(2522, bodyCount); assertEquals(4, openingCount);
        assertEquals((2522 + 4) * 4, gestures);
        System.out.printf("Para 1 Arabic at %d px: 148 ayahs, 2522 body + 4 opening words, %d fresh tap/hold gestures from clear and different-selected starts%n", width, gestures);
    }

    @Test public void everyHindiTargetTapAndHoldAt360() throws Exception { hindiTraversal(360); }
    @Test public void everyHindiTargetTapAndHoldAt510() throws Exception { hindiTraversal(510); }

    private static void layout(TextView view, int width) {
        view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        view.layout(0, 0, view.getMeasuredWidth(), view.getMeasuredHeight());
    }

    private static void touchHindi(TextView view, int from, int to, boolean hold) {
        Layout layout = view.getLayout(); int line = layout.getLineForOffset(from);
        int end = Math.min(to, layout.getLineVisibleEnd(line));
        float right = layout.getLineForOffset(end) == line ? layout.getPrimaryHorizontal(end) : layout.getLineRight(line);
        float x = (layout.getPrimaryHorizontal(from) + right) / 2f + view.getTotalPaddingLeft();
        float y = (layout.getLineTop(line) + layout.getLineBottom(line)) / 2f + view.getTotalPaddingTop();
        long time = SystemClock.uptimeMillis();
        MotionEvent down = MotionEvent.obtain(time, time, MotionEvent.ACTION_DOWN, x, y, 0);
        try { view.dispatchTouchEvent(down); } finally { down.recycle(); }
        if (hold) Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofMillis(
                android.view.ViewConfiguration.getLongPressTimeout() + android.view.ViewConfiguration.getTapTimeout() + 25L));
        MotionEvent up = MotionEvent.obtain(time, hold ? SystemClock.uptimeMillis() : time + 35,
                MotionEvent.ACTION_UP, x, y, 0);
        try { view.dispatchTouchEvent(up); } finally { up.recycle(); }
    }

    private void hindiTraversal(int width) throws Exception {
        Context context = assets(); EasyHindiStore store = new EasyHindiStore(context);
        assertTrue(store.available()); int targets = 0, gestures = 0, neutralTargets = 0;
        JSONArray neutral = cases("neutral-cases.json");
        assertEquals("Exactly the five separately reviewed supplied fragments", 5, neutral.length());
        for (Ayah ayah : verses()) {
            List<ContentStore.Word> words = words(ayah); QuranText arabic = reader(ayah, words, width);
            Probe probe = new Probe(); LinkedAyahTranslation linked = linked(context, store, ayah, arabic, words, probe);
            List<ReadingAlignment.Clause> opening = opening(store, ayah);
            List<ReadingAlignment.Clause> clauses = new ArrayList<>(opening);
            clauses.addAll(store.clauses(ayah.surah, ayah.number));
            TextView translation = (TextView) field(linked, "translation");
            for (boolean expanded : new boolean[]{false, true}) {
                int offset = 0;
                for (int index = 0; index < clauses.size(); index++) {
                    if (index > 0) offset += expanded || !opening.isEmpty() && index == opening.size() ? 2 : 1;
                    ReadingAlignment.Clause clause = clauses.get(index);
                    int prefix = !opening.isEmpty() && index >= opening.size() ? 4 : 0;
                    for (ReadingAlignment.Segment segment : clause.hindi) {
                        int first = offset; offset += segment.text.length();
                        Matcher runs = LEXICAL.matcher(segment.text);
                        if (segment.link == null) {
                            if (runs.find()) {
                                assertTrue("A neutral fragment has no hidden shared owner", segment.owners.isEmpty());
                                assertNull("Para 1 supplies no earlier-ayah continuation", segment.continuedFrom);
                                assertTrue("Unreviewed neutral Hindi in Para 1: " + ayah.id + " " + segment.text,
                                        approvedNeutral(ayah, segment.text, neutral));
                                if (!expanded) {
                                    neutralTargets++;
                                    while (runs.find()) neutralTargets++;
                                }
                            }
                            continue;
                        }
                        ReadingAlignment.Link link = segment.link;
                        ContentStore.Word expected = words.get(prefix + link.firstWord - 1);
                        List<ContentStore.Word> expectedArabic = words.subList(prefix + link.firstWord - 1, prefix + link.lastWord);
                        while (runs.find()) {
                            if (!expanded) targets++;
                            for (boolean hold : new boolean[]{false, true}) {
                                start(linked, words, expectedArabic, expanded); layout(translation, width);
                                assertEquals(segment.text, translation.getText().subSequence(first, offset).toString());
                                int before = probe.count;
                                touchHindi(translation, first + runs.start(), first + runs.end(), hold);
                                probe.check(before, expected, false, hold);
                                assertSame(expected, field(linked, "selectedWord"));
                                assertEquals(hold, detailsVisible(linked));
                                underline(arabic, expectedArabic);
                                clauseBounds(arabic, ayah, words, prefix, clause);
                                assertEquals(fragments(clause, link), selectedHindi(linked));
                                assertEquals("Hindi phrase details retain every member", expectedArabic, linked.detailsSelection().words);
                                TextView gloss = (TextView) field(linked, "gloss"), note = (TextView) field(linked, "note");
                                assertTrue(gloss.getText().toString().endsWith("  ·  " + link.gloss));
                                assertEquals(View.VISIBLE, note.getVisibility());
                                String lesson = link.teacherNote.isEmpty() ? clause.note : link.teacherNote;
                                assertFalse(lesson.isBlank()); assertTrue(note.getText().toString().contains(lesson.trim()));
                                gestures++;
                            }
                        }
                    }
                }
            }
            linked.clearSelection();
        }
        int expectedNeutral = 0;
        for (int i = 0; i < neutral.length(); i++) {
            Matcher tokens = LEXICAL.matcher(neutral.getJSONObject(i).getString("text"));
            while (tokens.find()) expectedNeutral++;
        }
        assertEquals("Every unlinked lexical target has an exact independent neutral case", expectedNeutral, neutralTargets);
        assertEquals(HINDI_TARGETS, targets); assertEquals(HINDI_TARGETS * 4, gestures);
        System.out.printf("Para 1 Hindi at %d px: 148 ayahs, %d linked lexical targets, %d reviewed neutral targets, %d fresh tap/hold gestures in collapsed/expanded layouts%n", width, targets, neutralTargets, gestures);
    }

    @Test public void suppliedHindiNeverInventsAnArabicWordOrChangesSelection() throws Exception {
        JSONArray cases = cases("neutral-cases.json"); int gestures = 0, targets = 0;
        assertEquals("All five supplied fragments require independent explanations", 5, cases.length());
        for (int width : new int[]{360, 510}) {
            Context context = assets(); EasyHindiStore store = new EasyHindiStore(context);
            for (int i = 0; i < cases.length(); i++) {
                JSONObject row = cases.getJSONObject(i); String[] ref = row.getString("ref").split(":");
                assertEquals("A supplied Hindi word has no invented Arabic target", 0, row.getJSONArray("expectedWords").length());
                assertFalse(row.getString("reason").isBlank());
                Ayah ayah = (Ayah) helper("ayah", new Class<?>[]{int.class, int.class},
                        Integer.parseInt(ref[0]), Integer.parseInt(ref[1]));
                assertParaOne(ayah);
                List<ContentStore.Word> words = words(ayah); QuranText arabic = reader(ayah, words, width);
                Probe probe = new Probe(); LinkedAyahTranslation linked = linked(context, store, ayah, arabic, words, probe);
                TextView translation = (TextView) field(linked, "translation");
                Matcher runs = LEXICAL.matcher(row.getString("text"));
                while (runs.find()) {
                    if (width == 360) targets++;
                    // Clear reader, expanded tap selection, and expanded hold selection.
                    for (int state = 0; state < 3; state++) for (boolean hold : new boolean[]{false, true}) {
                        linked.clearSelection();
                        if (state > 0) linked.select(words.get(0), true, state == 2);
                        layout(translation, width);
                        Object selectedWord = field(linked, "selectedWord");
                        boolean beforeDetails = detailsVisible(linked);
                        List<String> paint = selectedHindi(linked);
                        String text = translation.getText().toString(), anchor = row.getString("anchor"), target = row.getString("text");
                        int anchorAt = text.indexOf(anchor), within = anchor.indexOf(target);
                        assertTrue(anchorAt >= 0 && text.indexOf(anchor, anchorAt + 1) < 0 && within >= 0);
                        int before = probe.count;
                        touchHindi(translation, anchorAt + within + runs.start(), anchorAt + within + runs.end(), hold);
                        assertEquals("Neutral text emits no Arabic or Hindi callback", before, probe.count);
                        assertSame("Neutral text keeps the current word", selectedWord, field(linked, "selectedWord"));
                        assertEquals("Neutral text keeps details visibility", beforeDetails, detailsVisible(linked));
                        assertEquals("Neutral text keeps exact Hindi paint", paint, selectedHindi(linked));
                        underline(arabic, state == 0 ? List.of() : List.of(words.get(0)));
                        gestures++;
                    }
                }
                linked.clearSelection();
            }
        }
        assertEquals("The exact reviewed neutral lexical target count", 10, targets);
        assertEquals(targets * 12, gestures);
        System.out.printf("Para 1 supplied Hindi: %d independently explained lexical targets, %d neutral tap/hold gestures preserving selection and details visibility%n", targets, gestures);
    }

    @Test public void reviewedClauseBoundariesAndNotesStayWholeAtBothWidths() throws Exception {
        JSONArray cases = cases("clause-cases.json"); assertTrue(cases.length() > 0); int gestures = 0;
        for (int width : new int[]{360, 510}) {
            Context context = assets(); EasyHindiStore store = new EasyHindiStore(context);
            try (var controller = Robolectric.buildActivity(Activity.class).setup().visible()) {
                for (int i = 0; i < cases.length(); i++) {
                    JSONObject row = cases.getJSONObject(i); String[] ref = row.getString("ref").split(":");
                    Ayah ayah = (Ayah) helper("ayah", new Class<?>[]{int.class, int.class},
                            Integer.parseInt(ref[0]), Integer.parseInt(ref[1]));
                    assertParaOne(ayah);
                    int first = row.getInt("firstWord"), last = row.getInt("lastWord");
                    List<ContentStore.Word> words = words(ayah); QuranText arabic = reader(ayah, words, width);
                    helper("attachJuzSixArabic", new Class<?>[]{Activity.class, QuranText.class, int.class}, controller.get(), arabic, width);
                    Probe probe = new Probe(); LinkedAyahTranslation linked = linked(context, store, ayah, arabic, words, probe);
                    ReadingAlignment.Clause clause = store.clauses(ayah.surah, ayah.number).stream()
                            .filter(value -> value.links.get(0).firstWord == first).findFirst().orElseThrow();
                    assertEquals("Independent complete clause end " + ayah.id, last, clause.links.get(clause.links.size() - 1).lastWord);
                    assertTrue("The clause itself owns the independent explanation", clause.note.contains(row.getString("noteContains")));
                    ContentStore.Word start = words.stream().filter(word -> word.id.contains(":W:") && word.position == first).findFirst().orElseThrow();
                    ContentStore.Word end = words.stream().filter(word -> word.id.contains(":W:") && word.position == last).findFirst().orElseThrow();
                    for (ContentStore.Word boundary : List.of(start, end)) for (boolean hold : new boolean[]{false, true}) {
                        linked.clearSelection(); int before = probe.count;
                        helper("touchJuzTwentyOneSourceWord", new Class<?>[]{Ayah.class, ContentStore.Word.class,
                                QuranText.class, boolean.class}, ayah, boundary, arabic, hold);
                        probe.check(before, boundary, true, hold);
                        assertEquals(ayah.arabic.offsetByCodePoints(0, start.start), field(arabic, "clauseStart"));
                        assertEquals(ayah.arabic.offsetByCodePoints(0, end.end), field(arabic, "clauseEnd"));
                        TextView note = (TextView) field(linked, "note"); assertEquals(View.VISIBLE, note.getVisibility());
                        assertTrue(note.getText().toString().contains(clause.note.trim()));
                        gestures++;
                    }
                    linked.clearSelection();
                }
            }
        }
        assertEquals(cases.length() * 8, gestures);
        System.out.printf("Para 1 independent reading clauses: %d cases, %d boundary tap/hold gestures with complete background ranges and explanations%n", cases.length(), gestures);
    }

    @Test public void independentCompleteHindiSelectionsAtBothWidths() throws Exception {
        helper("verifyReviewedLiteralTargets", new Class<?>[]{String.class, int.class, int.class}, DIRECTORY, 1, 1);
    }

    @Test public void everyPublishedWordCardUsesTheReviewedIndividualFields() throws Exception {
        Map<String, JSONObject> exported = new HashMap<>();
        for (int surah : new int[]{1, 2}) {
            JSONArray rows = new JSONArray(Files.readString(REPO.resolve(String.format("data/easy-hindi/%03d.json", surah))));
            for (int i = 0; i < rows.length(); i++) {
                JSONObject row = rows.getJSONObject(i);
                String ref = row.getString("ref");
                if (surah == 2 && Integer.parseInt(ref.split(":")[1]) > 141) continue;
                JSONArray clauses = row.getJSONArray("clauses");
                for (int c = 0; c < clauses.length(); c++) {
                    JSONArray tokens = clauses.getJSONObject(c).getJSONArray("arTokens");
                    for (int w = 0; w < tokens.length(); w++) {
                        JSONObject token = tokens.getJSONObject(w);
                        String id = "Q:" + ref + ":W:" + token.getString("id").substring(1);
                        assertNull("Unique individual expanded card " + id, exported.put(id, token));
                    }
                }
            }
        }
        assertEquals("All 2522 reviewed body cards are exported individually", 2522, exported.size());
        Context context = (Context) helper("contextWithContentAssets", new Class<?>[]{});
        int body = 0, opening = 0;
        try (ContentStore content = new ContentStore(context)) {
            for (Ayah ayah : verses()) for (ContentStore.Word word : content.words(ayah.id)) {
                boolean prefatory = word.id.contains(":B:");
                String key = prefatory ? "Q:1:1:W:" + word.id.substring(word.id.lastIndexOf(':') + 1) : word.id;
                JSONObject token = exported.get(key); assertNotNull("Every database word keeps its reviewed ID " + word.id, token);
                assertTrue(word.hasGloss("hi")); assertTrue(word.usesAuthoredHindi("hi"));
                assertEquals("आसान हिंदी · Aaris", word.glossAttribution("hi"));
                assertFalse(word.gloss("hi").contains("[["));
                assertNotNull(word.authoredHindi);
                assertEquals(token.getString("baseMeaning"), word.authoredHindi.baseMeaning);
                assertEquals(token.getString("contextMeaning"), word.authoredHindi.contextMeaning);
                assertEquals(token.getString("teacherNote"), word.authoredHindi.teacherNote);
                assertEquals(token.getString("contextMeaning"), word.gloss("hi"));
                int from = ayah.arabic.offsetByCodePoints(0, word.start), to = ayah.arabic.offsetByCodePoints(0, word.end);
                assertEquals("Database source offsets identify the exact original Arabic word", word.arabic, ayah.arabic.substring(from, to));
                if (prefatory) opening++; else body++;
            }
        }
        assertEquals(2522, body); assertEquals(4, opening);
        System.out.println("All 2522 body and 4 opening ContentStore cards retain exact Arabic identities, authored Hindi attribution, and all three reviewed expanded fields.");
    }

    @Test public void independentIndividualMeaningsAndNotesAtBothWidths() throws Exception {
        helper("verifyReviewedWordMeanings", new Class<?>[]{String.class, int.class, int.class}, DIRECTORY, 1, 1);
        // A neighboring clause note must not accidentally satisfy a word-note hint.
        EasyHindiStore store = new EasyHindiStore(assets());
        JSONArray cases = new JSONArray(Files.readString(REPO.resolve("docs/easy-hindi-reviews/" + DIRECTORY + "/note-cases.json")));
        for (int i = 0; i < cases.length(); i++) {
            JSONObject row = cases.getJSONObject(i);
            String id = "Q:" + row.getString("ref"); int position = row.getInt("word");
            ReadingAlignment.WordMeaning meaning = store.wordMeaning(id + ":W:" + position, id, position);
            assertNotNull(meaning);
            assertTrue("The note hint belongs to the exact word", meaning.teacherNote.contains(row.getString("noteContains")));
        }
    }

    @Test public void independentReverseTargetsAtBothWidths() throws Exception {
        JSONArray cases = new JSONArray(Files.readString(REPO.resolve("docs/easy-hindi-reviews/" + DIRECTORY + "/reverse-cases.json")));
        assertTrue(cases.length() > 0); int gestures = 0, targetRuns = 0;
        for (int width : new int[]{360, 510}) {
            Context context = assets(); EasyHindiStore store = new EasyHindiStore(context);
            for (int i = 0; i < cases.length(); i++) {
                JSONObject row = cases.getJSONObject(i); String[] ref = row.getString("ref").split(":");
                int surah = Integer.parseInt(ref[0]), number = Integer.parseInt(ref[1]);
                assertTrue(surah == 1 && number >= 1 && number <= 7 || surah == 2 && number >= 1 && number <= 141);
                Ayah ayah = (Ayah) helper("ayah", new Class<?>[]{int.class, int.class}, surah, number);
                List<ContentStore.Word> words = words(ayah); QuranText arabic = reader(ayah, words, width);
                Probe probe = new Probe(); LinkedAyahTranslation linked = linked(context, store, ayah, arabic, words, probe);
                int primaryPosition = row.getInt("word");
                ContentStore.Word primary = words.stream().filter(word -> word.id.contains(":W:")
                        && word.position == primaryPosition).findFirst().orElseThrow();
                JSONArray positions = row.getJSONArray("expectedWords"); assertTrue(positions.length() > 0);
                assertEquals(primary.position, positions.getInt(0));
                List<ContentStore.Word> expected = new ArrayList<>();
                for (int p = 0; p < positions.length(); p++) {
                    int position = positions.getInt(p);
                    assertFalse("Independent targets contain no duplicate", expected.stream().anyMatch(word -> word.position == position));
                    expected.add(words.stream().filter(word -> word.id.contains(":W:") && word.position == position).findFirst().orElseThrow());
                }
                TextView translation = (TextView) field(linked, "translation");
                String anchor = row.getString("anchor"), target = row.getString("text");
                Matcher runs = LEXICAL.matcher(target); int rowRuns = 0;
                while (runs.find()) {
                    rowRuns++;
                    if (width == 360) targetRuns++;
                    for (boolean expanded : new boolean[]{false, true}) for (boolean hold : new boolean[]{false, true}) {
                        start(linked, words, expected, expanded); layout(translation, width);
                        String text = translation.getText().toString(); int anchorAt = text.indexOf(anchor);
                        assertTrue("Unique independent anchor: " + row, anchorAt >= 0 && text.indexOf(anchor, anchorAt + 1) < 0);
                        int within = anchor.indexOf(target);
                        assertTrue(within >= 0); int from = anchorAt + within;
                        assertEquals(target, text.substring(from, from + target.length()));
                        int before = probe.count; touchHindi(translation, from + runs.start(), from + runs.end(), hold);
                        probe.check(before, primary, false, hold); underline(arabic, expected);
                        assertEquals(expected, linked.detailsSelection().words); assertEquals(hold, detailsVisible(linked));
                        gestures++;
                    }
                }
                assertTrue("The independent reverse fixture has lexical text", rowRuns > 0);
                linked.clearSelection();
            }
        }
        assertEquals(targetRuns * 8, gestures);
        System.out.printf("Independent Para 1 reverse cases: %d, lexical targets: %d, exact fresh tap/hold gestures: %d%n",
                cases.length(), targetRuns, gestures);
    }
}

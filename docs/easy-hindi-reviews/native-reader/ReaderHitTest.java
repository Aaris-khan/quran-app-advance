package com.aaris.quran;

import static android.view.View.MeasureSpec;
import static org.junit.Assert.*;

import android.content.Context;
import android.database.MatrixCursor;
import android.graphics.Typeface;
import android.graphics.RectF;
import android.os.SystemClock;
import android.text.Layout;
import android.text.Spanned;
import android.text.TextPaint;
import android.text.style.ClickableSpan;
import android.view.MotionEvent;
import android.widget.TextView;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.HashMap;
import java.util.Comparator;
import java.util.Set;
import java.util.HashSet;
import java.util.function.Consumer;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.Before;
import org.junit.Test;
import org.json.JSONObject;
import org.json.JSONArray;
import org.json.JSONException;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import com.aaris.quran.core.Ayah;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class ReaderHitTest {
    private static final Path REPO = repositoryPath();

    @Before public void requireActualApi35Runtime() {
        assertEquals("Reader simulation must use Robolectric API 35", 35,
                RuntimeEnvironment.getApiLevel());
        assertEquals("Android framework must report API 35", 35,
                android.os.Build.VERSION.SDK_INT);
    }

    private static Path repositoryPath() {
        String value = System.getProperty("aaris.repo");
        if (value == null || value.isBlank()) throw new IllegalStateException("Set -Daaris.repo to the absolute repository checkout path");
        return Path.of(value).toAbsolutePath().normalize();
    }
    private static final String[] WORD_COLUMNS = {"id", "ayah_id", "position", "start_cp", "end_cp",
            "arabic", "surface", "en", "hi", "ur", "transliteration", "source", "state"};

    private static Ayah ayah(int surah, int number) throws IOException {
        String reference = surah + "|" + number + "|";
        try (var lines = Files.lines(REPO.resolve("source-vault/tanzil/quran-uthmani.txt"))) {
            String text = lines.filter(line -> line.startsWith(reference)).findFirst().orElseThrow().substring(reference.length());
            return new Ayah(surah, number, text, "", 0);
        }
    }

    private static List<ContentStore.Word> words(Ayah ayah) {
        List<ContentStore.Word> words = new ArrayList<>();
        int prefix = ayah.number == 1 && ayah.surah != 1 && ayah.surah != 9 ? 4 : 0;
        Matcher parts = Pattern.compile("\\S+").matcher(ayah.arabic);
        try (MatrixCursor cursor = new MatrixCursor(WORD_COLUMNS)) {
            while (parts.find()) {
                String word = parts.group();
                if (word.chars().noneMatch(c -> (c >= 0x0621 && c <= 0x064a) || c == 0x0671)) continue;
                int index = words.size() + 1;
                int position = index - prefix;
                String tokenId = position > 0 ? ":W:" + position : ":B:" + index;
                cursor.addRow(new Object[] {ayah.id + tokenId, ayah.id, position,
                        ayah.arabic.codePointCount(0, parts.start()), ayah.arabic.codePointCount(0, parts.end()),
                        word, word, null, null, null, null, null, "UNMAPPED"});
                cursor.moveToLast();
                words.add(new ContentStore.Word(cursor));
            }
        }
        return words;
    }

    private static QuranText reader(Ayah ayah, List<ContentStore.Word> words, QuranText.Listener selection, int width) {
        Context context = RuntimeEnvironment.getApplication();
        Typeface font = Typeface.createFromFile(REPO.resolve("app/src/main/assets/fonts/AmiriQuran.ttf").toFile());
        QuranText text = new QuranText(context, font, ayah, words, 48, selection);
        int widthConstraint = MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY);
        text.measure(widthConstraint, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
        text.layout(0, 0, text.getMeasuredWidth(), text.getMeasuredHeight());
        return text;
    }

    private static boolean tap(QuranText view, int line, float textX) {
        Layout layout = view.getLayout();
        float x = textX + view.getTotalPaddingLeft();
        float y = (layout.getLineTop(line) + layout.getLineBottom(line)) / 2f + view.getTotalPaddingTop();
        long time = SystemClock.uptimeMillis();
        MotionEvent down = MotionEvent.obtain(time, time, MotionEvent.ACTION_DOWN, x, y, 0);
        MotionEvent up = MotionEvent.obtain(time, time + 35, MotionEvent.ACTION_UP, x, y, 0);
        try {
            if (!view.onTouchEvent(down)) return false;
            return view.onTouchEvent(up);
        } finally {
            down.recycle();
            up.recycle();
        }
    }

    private static int start(Ayah ayah, ContentStore.Word word) {
        return ayah.arabic.offsetByCodePoints(0, word.start);
    }

    private static int end(Ayah ayah, ContentStore.Word word) {
        return ayah.arabic.offsetByCodePoints(0, word.end);
    }

    private static float wordCenter(Ayah ayah, ContentStore.Word word, Layout layout) {
        return (layout.getPrimaryHorizontal(start(ayah, word)) + layout.getPrimaryHorizontal(end(ayah, word))) / 2f;
    }

    @Test public void finalGlyphOfFirstFatihaWordSelectsTheWordAndWhitespaceDoesNot() throws Exception {
        Ayah ayah = ayah(1, 2);
        List<ContentStore.Word> words = words(ayah);
        AtomicReference<ContentStore.Word> selected = new AtomicReference<>();
        QuranText view = reader(ayah, words, (word, owner) -> selected.set(word), 1100);
        Layout layout = view.getLayout();
        ContentStore.Word first = words.get(0);
        int end = end(ayah, first);
        float endX = layout.getPrimaryHorizontal(end);
        int finalLetter = end - 1;
        while (Character.getType(ayah.arabic.charAt(finalLetter)) == Character.NON_SPACING_MARK) finalLetter--;
        float finalLetterStartX = layout.getPrimaryHorizontal(finalLetter);
        float tapX = endX + (finalLetterStartX - endX) / 4f;
        assertTrue("An RTL glyph has visual width", finalLetterStartX > endX);
        assertEquals("Nearest caret is the following separator", end, layout.getOffsetForHorizontal(0, tapX));
        assertTrue("A touch inside the glyph must be handled", tap(view, 0, tapX));
        assertSame(first, selected.get());
        selected.set(null);
        float nextStart = layout.getPrimaryHorizontal(start(ayah, words.get(1)));
        assertNotEquals("The words are separated by visual whitespace", endX, nextStart, 0.01f);
        assertFalse("Whitespace should not select either word", tap(view, 0, (endX + nextStart) / 2f));
        assertNull(selected.get());
    }

    @Test public void openingBismillahAndAyahBodyKeepTheirExactIdentities() throws Exception {
        Ayah ayah = ayah(2, 1);
        List<ContentStore.Word> words = words(ayah);
        AtomicReference<ContentStore.Word> selected = new AtomicReference<>();
        QuranText view = reader(ayah, words, (word, owner) -> selected.set(word), 1100);
        Layout layout = view.getLayout();
        for (ContentStore.Word expected : words) {
            int line = layout.getLineForOffset(start(ayah, expected));
            selected.set(null);
            assertEquals(expected.id, expected.id.contains(":B:") ? 0 : 1, line);
            assertTrue(expected.id, tap(view, line, wordCenter(ayah, expected, layout)));
            assertSame(expected.id, expected, selected.get());
        }
    }
    private static Path cachedAssets;

    private static synchronized Context contextWithAssets() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        // Every method in one run tests the same frozen packaged inputs. Reuse
        // their archive across Android application resets instead of retaining
        // hundreds of identical APKs until JVM exit. A new run takes a new snapshot.
        if (cachedAssets == null) {
            Path assets = REPO.resolve("app/src/main/assets");
            Path cached = Files.createTempFile("aaris-easy-hindi-", ".apk");
            cached.toFile().deleteOnExit();
            try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(cached))) {
                List<String> paths = new ArrayList<>(List.of("fatiha-hindi.json", "easy-hindi/manifest.json"));
                for (int surah = 2; surah <= 114; surah++) paths.add(String.format("easy-hindi/%03d.json", surah));
                for (String rel : paths) {
                    out.putNextEntry(new ZipEntry("assets/" + rel));
                    Files.copy(assets.resolve(rel), out);
                    out.closeEntry();
                }
            }
            cachedAssets = cached;
        }
        Method add = android.content.res.AssetManager.class.getDeclaredMethod("addAssetPath", String.class);
        add.setAccessible(true);
        assertTrue((Integer) add.invoke(context.getAssets(), cachedAssets.toString()) > 0);
        return context;
    }

    private static Object privateField(Object obj, String name) throws Exception {
        Field field = obj.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(obj);
    }

    // Selections persist on both taps and holds. Only a hold shows “और समझें”.
    // These views are measured off-window, so isShown() would always be false.
    private static boolean detailsVisible(LinkedAyahTranslation linked) throws Exception {
        android.view.View panel = (android.view.View) privateField(linked, "explanation");
        TextView details = (TextView) privateField(linked, "details");
        return panel.getVisibility() == TextView.VISIBLE && details.getVisibility() == TextView.VISIBLE;
    }

    private static List<String> selectedHindi(LinkedAyahTranslation linked) throws Exception {
        TextView translated = (TextView) privateField(linked, "translation");
        Spanned text = (Spanned) translated.getText();
        ClickableSpan[] spans = text.getSpans(0, text.length(), ClickableSpan.class);
        List<ClickableSpan> ordered = new ArrayList<>(List.of(spans));
        ordered.sort(Comparator.comparingInt(text::getSpanStart));
        List<String> selected = new ArrayList<>();
        for (ClickableSpan span : ordered) {
            TextPaint paint = new TextPaint();
            span.updateDrawState(paint);
            if (paint.isUnderlineText()) {
                selected.add(text.subSequence(text.getSpanStart(span), text.getSpanEnd(span)).toString());
            }
        }
        return selected;
    }

    private static ReadingAlignment.Clause expectedClause(List<ReadingAlignment.Clause> clauses, int position) {
        for (ReadingAlignment.Clause clause : clauses) {
            if (position >= clause.links.get(0).firstWord && position <= clause.links.get(clause.links.size() - 1).lastWord) {
                return clause;
            }
        }
        throw new AssertionError("No clause for word " + position);
    }

    private record ExpectedPiece(String anchor, String text) {}
    private record PhraseOracle(int surah, int ayah, int position, List<ExpectedPiece> pieces) {}
    private static ExpectedPiece p(String text) { return new ExpectedPiece(text, text); }
    private static ExpectedPiece p(String anchor, String text) { return new ExpectedPiece(anchor, text); }
    private static PhraseOracle o(int surah, int ayah, int word, ExpectedPiece... pieces) {
        return new PhraseOracle(surah, ayah, word, List.of(pieces));
    }
    private static void addMeaningCharacters(Set<Integer> result, String text, int start, int end) {
        for (int i = start; i < end; i++) {
            char value = text.charAt(i);
            int type = Character.getType(value);
            if (Character.isLetterOrDigit(value) || type == Character.NON_SPACING_MARK
                    || type == Character.COMBINING_SPACING_MARK || type == Character.ENCLOSING_MARK) result.add(i);
        }
    }
    private static Set<Integer> selectedHindiCharacters(LinkedAyahTranslation linked) throws Exception {
        TextView view = (TextView) privateField(linked, "translation");
        Spanned text = (Spanned) view.getText();
        Set<Integer> result = new HashSet<>();
        for (ClickableSpan span : text.getSpans(0, text.length(), ClickableSpan.class)) {
            TextPaint paint = new TextPaint();
            span.updateDrawState(paint);
            if (paint.isUnderlineText()) addMeaningCharacters(result, text.toString(),
                    text.getSpanStart(span), text.getSpanEnd(span));
        }
        return result;
    }

    @Test public void reviewedLiteralPhraseOraclesRetainEveryMeaningWord() throws Exception {
        // These exact original-Hindi expectations were independently selected
        // while reading Arabic + Jalandhry. They are not generated from links,
        // aliases, exports, glosses or parser output. Anchor strings disambiguate
        // repeated particles and pronouns in the same ayah. Only punctuation
        // and whitespace are ignored; each highlighted letter has an exact offset.
        List<PhraseOracle> cases = List.of(
                o(1,5,2,p("हम सिर्फ़ तेरी", "हम"),p("इबादत करते हैं")),
                o(1,5,4,p("हम सिर्फ़ तुझसे", "हम"),p("मदद माँगते हैं")),
                o(2,7,3,p("ताक़त पर", "पर")),
                o(2,7,4,p("उनके दिलों")),
                o(2,7,5,p("दिलों और सुनने", "और"),p("ताक़त पर", "पर")),
                o(2,7,6,p("उनके दिलों", "उनके"),p("सुनने की ताक़त")),
                o(6,3,8,p("तुम्हारी छिपी"),p("खुली बातें", "बातें")),
                o(6,3,9,p("तुम्हारी छिपी", "तुम्हारी"),p("और खुली बातें")),
                o(7,5,1,p("तो उनकी पुकार", "तो"),p("बस")),
                o(7,5,2,p("इतनी थी", "थी")),
                o(7,5,3,p("उनकी पुकार")),
                o(7,5,7,p("बस")),
                o(7,5,8,p("इतनी"),p("थी कि", "कि")),
                o(7,5,9,p("उन्होंने कहा")),
                o(7,20,12,p("सिर्फ़")),
                o(7,20,13,p("तुम्हें"),p("रोका है")),
                o(7,20,14,p("तुम्हारे रब ने")),
                o(7,20,17,p("पेड़")),
                o(7,20,18,p("सिर्फ़")),
                o(7,20,19,p("इसलिए"),p("कि कहीं"),p("न बन जाओ", "न"),p("न हो जाओ", "न")),
                o(7,20,20,p("तुम दोनों"),p("बन जाओ")),
                o(7,20,23,p("तुम दोनों"),p("हो जाओ")),
                o(7,137,11,p("जिसमें")),
                o(7,155,27,p("तू जिसे", "तू"),p("भटका देता है")),
                o(7,155,30,p("तू जिसे", "तू"),p("तू जिसे चाहे", "चाहे")),
                o(7,155,31,p("तू जिसे", "तू"),p("और जिसे चाहे सही राह", "और"),p("सही राह दिखाता है")),
                o(7,155,33,p("तू जिसे", "तू"),p("और जिसे चाहे सही राह", "चाहे")),
                o(8,35,7,p("सीटियाँ बजाना")),
                o(8,35,8,p("और तालियाँ बजाना")),
                o(8,41,30,p("करने की ताक़त", "की")),
                o(8,41,33,p("करने की ताक़त रखता है")),
                o(8,44,2,p("उसने तुम्हारी आँखों", "उसने तुम्हारी"),p("में उनकी तादाद", "उनकी"),p("कम दिखाई और", "दिखाई")),
                o(8,44,3,p("और जब तुम", "जब")),
                o(8,44,4,p("तुम आमने-सामने हुए")),
                o(8,49,4,p("और वे लोग जिनके")),
                o(8,49,6,p("जिनके दिलों")),
                o(8,50,9,p("उनके चेहरों"),p("पीठों पर", "पर")),
                o(8,50,10,p("उनके चेहरों", "उनके"),p("और पीठों पर")),
                o(8,72,6,p("अपना माल"),p("लगाकर")),
                o(8,72,7,p("अपना माल", "अपना"),p("और जान लगाकर")),
                o(8,72,34,p("तो तुम्हें"),p("करनी है")),
                o(8,72,35,p("उनकी मदद")),
                o(9,23,6,p("अपने बापों"),p("भाइयों को", "को")),
                o(9,23,7,p("अपने बापों", "अपने"),p("और भाइयों को")),
                o(9,40,10,p("वे दो लोगों", "वे"),p("में से एक थे", "एक थे")),
                o(9,40,11,p("दो लोगों में से")),
                o(9,40,12,p("उस वक़्त")),
                o(9,40,15,p("गुफ़ा")),
                o(9,46,4,p("तो"),p("तैयारी करते")),
                o(9,54,1,p("बस")),
                o(9,54,2,p("रोकती हैं")),
                o(9,54,3,p("कबूल होने से")),
                o(9,54,4,p("कबूल होने से")),
                o(9,54,5,p("उनका खर्च", "उनका")),
                o(9,54,6,p("उनका खर्च")),
                o(9,54,7,p("बस यही बातें")),
                o(9,54,13,p("वे नमाज़", "वे"),p("आते हैं")),
                o(9,54,14,p("नमाज़ के लिए")),
                o(9,54,17,p("सुस्ती से")),
                o(9,54,19,p("खर्च करते हैं")),
                o(9,60,5,p("जमा करने और बाँटने वाले लोगों"),p("उन लोगों के लिए है जिनके", "के लिए")),
                o(9,60,6,p("ज़कात जमा करने", "ज़कात")),
                o(9,68,3,p("ईमान का दिखावा करने वाले मर्दों"),p("इनकार करने वालों से", "से")),
                o(9,68,4,p("ईमान का दिखावा करने वाले"),p("और औरतों"),p("इनकार करने वालों से", "से")),
                o(9,68,5,p("और इनकार करने वालों से")),
                o(9,71,6,p("वे भलाई", "वे"),p("हुक्म देते हैं")),
                o(9,71,8,p("वे भलाई", "वे"),p("और बुराई", "और"),p("रोकते हैं")),
                o(9,71,11,p("वे भलाई", "वे"),p("और नमाज़", "और"),p("कायम करते हैं")),
                o(9,71,13,p("वे भलाई", "वे"),p("और ज़कात", "और"),p("ज़कात देते हैं", "देते हैं")),
                o(9,71,15,p("वे भलाई", "वे"),p("और अल्लाह और उसके रसूल", "और"),p("बात मानते हैं")),
                o(9,72,1,p("बागों का वादा किया है", "का वादा किया है"),p("भी वादा किया है जहाँ", "वादा किया है")),
                o(9,72,16,p("जहाँ वे सदा बसेंगे")),
                o(9,79,9,p("थोड़ा ही दे पाते हैं", "ही")),
                o(9,79,10,p("दे पाते हैं")),
                o(9,79,11,p("थोड़ा ही दे पाते हैं", "ही")),
                o(9,79,12,p("अपनी हैसियत भर थोड़ा")),
                o(9,80,1,p("तुम उनके लिए माफी माँगो", "तुम"),p("तुम उनके लिए माफी माँगो", "माफी माँगो")),
                o(9,80,5,p("तुम उनके लिए माफी माँगो", "तुम"),p("या उनके लिए माफी न माँगो", "माफी"),p("या उनके लिए माफी न माँगो", "माँगो")),
                o(9,82,1,p("तो वे थोड़ा", "तो वे"),p("हँस लें")),
                o(9,82,3,p("तो वे थोड़ा", "वे"),p("हँस लें और", "और"),p("रोएँ")),
                o(9,83,11,p("कभी तुम नहीं", "तुम"),p("निकलोगे")),
                o(9,83,15,p("कभी तुम नहीं", "तुम"),p("लड़ोगे")),
                o(9,91,9,p("उन लोगों"),p("जिनके")),
                o(9,91,11,p("जिनके पास")),
                o(9,92,11,p("कोई सवारी"),p("जिस पर", "जिस")),
                o(9,92,13,p("जिस पर"))
        );
        verifyLiteralPhrases(cases);
    }

    @Test public void firstTenParasFollowupPhrasesHighlightOnlyTheirMeaning() throws Exception {
        verifyLiteralPhrases(List.of(
                o(1,2,1,p("सारी तारीफ़")),
                o(2,14,12,p("बेशक हम")),
                o(2,14,13,p("तुम्हारे साथ हैं")),
                o(2,156,6,p("बेशक हम अल्लाह", "बेशक हम")),
                o(2,188,10,p("इस इरादे से"),p("कि जानते-बूझते", "कि"),p("खा जाओ")),
                o(4,142,15,p("दिखावा करते हैं और", "और"),p("बहुत थोड़ा ही", "ही")),
                o(4,142,18,p("बहुत थोड़ा ही", "ही")),
                o(4,163,17,p("और उनकी औलाद के क़बीलों")),
                o(6,90,5,p("तो उन्हीं की राह पर")),
                o(6,91,2,p("जैसी कद्र", "कद्र"),p("उन्होंने वैसी", "उन्होंने"),p("नहीं की", "की")),
                o(7,34,8,p("वे उसे"),p("टाल"),p("नहीं सकते", "सकते")),
                o(7,34,11,p("वे उसे"),p("पहले ला सकते हैं"))
        ));
    }

    @Test public void juzTenToTwentyFollowupKeepsCompletePredicatesAndSharedWords() throws Exception {
        verifyLiteralPhrases(List.of(
                o(10,21,22,p("वे सब चालें", "चालें"),p("तुम चलते हो")),
                o(9,94,16,p("तुम्हारे हाल की"),p("कुछ बातें", "बातें")),
                o(9,94,29,p("कि तुम क्या", "तुम"),p("करते रहे थे", "रहे थे")),
                o(9,94,30,p("कि तुम क्या", "तुम"),p("करते रहे थे", "करते")),
                o(9,102,2,p("जिन्होंने"),p("मान लिए")),
                o(9,102,3,p("अपने गुनाह")),
                o(9,105,15,p("कि तुम क्या", "तुम"),p("करते रहे थे", "रहे थे")),
                o(9,105,16,p("कि तुम क्या", "तुम"),p("करते रहे थे", "करते")),
                o(9,118,4,p("मामले का फ़ैसला टाल दिया गया था")),
                o(10,28,15,p("इबादत नहीं करते", "नहीं")),
                o(10,28,16,p("तुम हमारी", "तुम"),p("इबादत नहीं करते थे", "थे")),
                o(10,28,17,p("तुम हमारी इबादत", "हमारी")),
                o(10,28,18,p("तुम हमारी", "तुम"),p("इबादत नहीं करते", "इबादत"),p("इबादत नहीं करते", "करते")),
                o(10,35,18,p("ज़्यादा हक़दार है कि उसके पीछे", "कि")),
                o(10,35,19,p("उसके पीछे चला जाए")),
                o(10,35,20,p("या वह जिसे")),
                o(10,35,21,p("ख़ुद राह नहीं मिलती", "नहीं")),
                o(10,35,22,p("ख़ुद राह नहीं मिलती", "ख़ुद राह"),p("ख़ुद राह नहीं मिलती", "मिलती")),
                o(10,35,23,p("जब तक कि कोई उसे राह न दिखाए", "जब तक"),p("कोई उसे राह न दिखाए", "न")),
                o(10,35,24,p("जब तक कि कोई", "कि")),
                o(10,35,25,p("कोई उसे राह न दिखाए", "कोई उसे राह"),p("कोई उसे राह न दिखाए", "दिखाए")),
                o(11,48,9,p("क़ौमों")),
                o(11,81,3,p("बेशक हम")),
                o(11,103,2,p("इसमें", "में")),
                o(11,103,3,p("इसमें", "इस")),
                o(11,120,12,p("इसमें", "में")),
                o(12,17,3,p("हम तो")),
                o(12,66,23,p("हम जो कह रहे हैं", "हम"),p("कह रहे हैं")),
                o(12,66,22,p("हम जो कह रहे हैं", "जो")),
                o(12,93,8,p("वे देखने", "वे"),p("लगेंगे")),
                o(12,93,9,p("देखने")),
                o(14,6,21,p("और इसमें", "और"),p("इसमें", "में")),
                o(14,6,22,p("इसमें", "इस")),
                o(15,9,1,p("यक़ीनन हमने")),
                o(16,114,11,p("तुम उसी की", "तुम")), o(16,114,13,p("तुम उसी की", "तुम"),p("इबादत करते हो")),
                o(20,128,13,p("इसमें","में")),
                o(20,128,14,p("इसमें","इस")),
                o(21,64,5,p("असल में तुम")),
                o(21,64,6,p("तुम ही")),
                o(22,27,10,p("ये ऊँट"),p("रास्ते से आएँगे", "आएँगे")),
                o(23,15,2,p("तुम ज़रूर")),
                o(23,16,2,p("तुम ज़रूर")),
                o(23,16,5,p("तुम ज़रूर", "तुम"),p("ज़िंदा उठाए जाओगे")),
                o(24,31,66,p("इस तरह"),p("पटकें कि", "कि"),p("पता चल जाए")),
                o(26,92,6,p("पूजते")),
                o(27,90,13,p("करते")),
                o(28,63,18,p("हमारी इबादत", "इबादत"),
                        p("इबादत नहीं करते थे", "करते")),
                o(29,8,21,p("करते"))
        ));
    }

    @Test public void reviewedJuzTenToTwentyPhrasesKeepCompleteMeanings() throws Exception {
        // Literal expectations from the Arabic/Jalandhari reading, independent
        // of the implementation's link IDs, exported glosses and span arrays.
        verifyLiteralPhrases(List.of(
                o(9,120,23,p("प्यास")),
                o(9,120,25,p("थकान")),
                o(9,120,27,p("भूख")),
                o(11,5,4,p("अपने सीने")),
                o(11,5,5,p("छिपने की कोशिश करते हैं")),
                o(11,88,25,p("सुधार")),
                o(11,92,3,p("क्या तुम मेरे परिवार का", "क्या"),p("मेरे परिवार का")),
                o(11,92,5,p("क्या तुम मेरे परिवार का", "तुम")),
                o(12,10,4,p("मार मत डालो", "मत")),
                o(12,10,5,p("मार मत डालो", "मार"),p("मार मत डालो", "डालो")),
                o(12,18,12,p("अब मैं"),p("सब्र करूँगा")),
                o(12,23,17,p("मेरे मालिक ने")),
                o(12,37,7,p("मैं तुम्हें बता दूँगा")),
                o(12,37,8,p("मैं तुम्हें बता दूँगा कि वह कैसा होगा", "कि वह कैसा होगा")),
                o(14,26,6,p("उसे ज़मीन", "उसे"),p("जड़ समेत उखाड़ दिया गया")),
                o(14,26,8,p("के ऊपर")),
                o(16,61,20,p("वे उसे"),p("टाल सकते हैं")),
                o(16,61,23,p("वे उसे"),p("पहले ला सकते हैं")),
                o(16,76,12,p("बोझ है")),
                o(17,28,4,p("क्योंकि तुम"),p("की तलाश में हो")),
                o(17,28,8,p("जिसकी तुम्हें उम्मीद है")),
                o(18,12,6,p("ज़्यादा ठीक बता सकता है")),
                o(18,12,9,p("कितनी देर")),
                o(19,6,8,p("ऐसा"),p("कि तू उससे राज़ी हो")),
                o(19,82,6,p("विरोधी")),
                o(20,72,3,p("हम तुम्हें"),p("से ऊपर नहीं रखेंगे", "ऊपर"),p("से ऊपर नहीं रखेंगे", "रखेंगे"),p("से ऊपर रखेंगे", "ऊपर रखेंगे")),
                o(21,80,2,p("बनाने का हुनर")),
                o(21,80,5,p("ताकि वह कवच"),p("तुम्हें बचाए")),
                o(22,11,6,p("के साथ")),
                o(22,11,7,p("डगमगाते ईमान")),
                o(22,27,8,p("हर दुबले ऊँट", "हर")),
                o(22,27,9,p("दुबले ऊँट")),
                o(22,27,12,p("हर दूर-दराज़", "हर")),
                o(23,44,15,p("बस क़िस्से")),
                o(24,22,8,p("कुछ नहीं देंगे")),
                o(24,61,34,p("अपने ताऊ-चाचाओं के")),
                o(25,42,1,p("भटका ही देता", "ही")),
                o(25,42,2,p("लगभग")),
                o(25,55,14,p("खड़े लोगों का साथ देता")),
                o(26,13,4,p("खुलकर"),p("चलती है")),
                o(26,64,2,p("वहीं")),
                o(26,84,3,p("ज़िक्र")),
                o(26,84,4,p("अच्छा और सच्चा")),
                o(27,15,10,p("हमें"),p("ऊँचा दर्जा दिया")),
                o(27,15,11,p("बहुतों से ऊँचा", "से")),
                o(27,15,12,p("बहुतों")),
                o(27,38,4,p("तुममें से कौन")),
                o(27,38,7,p("इससे पहले")),
                o(28,10,8,p("भेद"),p("खोल देतीं")),
                o(28,10,9,p("उसका")),
                o(28,10,14,p("उनके दिल")),
                o(28,19,24,p("धौंस और ज़ुल्म चलाने वाले")),
                o(28,19,26,p("इस देश")),
                o(28,73,11,p("उसकी मेहरबानी"),p("रोज़ी")),
                o(28,84,8,p("बुराई लेकर आएगा", "आएगा")),
                o(28,84,11,p("बदला दिया जाएगा")),
                o(29,3,7,p("अल्लाह")),
                o(29,3,9,p("सच कहा")),
                o(29,3,11,p("कौन झूठे हैं")),
                o(29,11,6,p("कौन मुनाफ़िक़ हैं")),
                o(29,38,2,p("और समूद को भी")),
                o(29,38,7,p("उनके उजड़े घरों")),
                o(29,45,15,p("और अल्लाह को याद", "और"),p("याद करना"),p("तो और भी", "तो")),
                o(9,97,4,p("और ईमान के दिखावे में")),
                o(9,97,7,p("हदें वे न जानें", "वे"),p("जानें")),
                o(11,12,8,p("इस पैगाम को लेकर")),
                o(11,12,9,p("तुम्हारा दिल")),
                o(11,12,10,p("भारी हो जाए, क्योंकि वे कहते हैं", "क्योंकि")),
                o(11,12,11,p("वे कहते हैं")),
                o(11,89,3,p("तुम्हें इस पर"),p("ले जाए")),
                o(16,38,12,p("अल्लाह के ज़िम्मे")),
                o(16,38,13,p("पक्का")),
                o(16,43,5,p("मर्दों को ही", "ही")),
                o(16,43,6,p("मर्दों को")),
                o(21,67,4,p("जिनकी तुम", "तुम"),p("इबादत करते हो")),
                o(21,67,9,p("क्या तुम समझते", "तुम समझते")),
                // مِن shares the temporal relation; contextual भी belongs to قَبْل.
                o(23,83,6,p("पहले भी", "पहले")),
                o(23,83,7,p("पहले भी")),
                o(29,40,10,p("ऐसे थे जिन्हें तेज़ चीख़", "ऐसे थे जिन्हें")),
                o(29,40,16,p("जिन्हें ज़मीन में", "जिन्हें"))
        ));
    }

    @Test public void juzTwentyToThirtyDistinguishesSpeakersAndRepeatedPhrases() throws Exception {
        for (int width : new int[] {360, 510}) verifyLiteralPhrases(List.of(
                o(40,50,1,p("पहरेदार पूछेंगे")),
                o(40,50,7,p("आग में पड़े लोग कहेंगे")),
                o(40,50,9,p("पहरेदार कहेंगे")),
                o(48,27,14,p("कुछ अपने सिर", "कुछ"),p("मुँडवाए हुए")),
                o(48,27,15,p("अपने सिर")),
                o(48,27,16,p("और कुछ अपने बाल छोटे करवाए हुए")),
                o(60,10,27,p("और उन मर्दों को"),p("वह माल दे दो", "दे दो")),
                o(60,10,36,p("इन औरतों को"),p("उनके मेहर दे दो", "दे दो")),
                o(69,20,4,p("सामना करूँगा")),
                o(74,30,2,p("उन्नीस")),
                o(74,30,3,p("उन्नीस")),
                o(75,16,3,p("उसके साथ-साथ")),
                o(75,16,6,p("क़ुरआन को")),
                o(80,41,1,p("उन्हें ढक रहा होगा")),
                o(96,11,3,p("वह नमाज़ पढ़ने वाला"),p("पर हो", "हो")),
                o(96,13,3,p("रोकने वाले ने झुठलाया"))
        ), width);
    }

    @Test public void juzTwentyToThirtyKeepsCompleteHindiMeanings() throws Exception {
        verifyLiteralPhrases(List.of(
                o(27,56,13,p("ये तो")),
                o(27,76,11,p("जिनमें")),
                o(29,46,2,p("बहस करो")),
                o(29,46,3,p("वालों से")),
                o(29,46,5,p("केवल")),
                // خَلْقُكُمْ repeats the creation action; كَنَفْسٍ retains
                // the complete comparison object जान को.
                o(31,28,2,p("तुम सबको पैदा करना"),p("को पैदा करने", "पैदा करने")),
                o(31,28,4,p("तुम सबको"),p("दोबारा उठाना"),p("और उठाने जैसा", "उठाने")),
                o(32,20,20,p("जिसको")),
                // كُنتُم alone supplies थे; تُكَذِّبُونَ retains the action and shared तुम.
                o(32,20,21,p("तुम झुठलाते थे", "तुम झुठलाते")),
                // مِن supplies only से; the pronoun उस refers to الله next door.
                o(33,17,6,p("उससे तुम्हें","से")),
                o(35,22,3,p("ज़िंदा")),
                o(35,22,5,p("मुर्दे")),
                o(40,56,10,p("कुछ नहीं")),
                o(40,56,14,p("बड़ाई का घमंड है")),
                o(41,37,19,p("अगर तुम","तुम"),p("इबादत करते हो")),
                // ضُرِبَ supplies the passive verb; مَثَلًا supplies its example noun.
                o(43,57,2,p("दी गई")),
                o(43,57,5,p("मिसाल")),
                // بِمَا supplies the reason/relative relation; تَعْمَلُونَ supplies
                // the work, while the separate كُنتُمْ alone owns the past auxiliary.
                o(43,72,5,p("उन कामों की वजह से जो", "उन"),p("उन कामों की वजह से जो", "की वजह से जो")),
                o(43,72,6,p("तुम करते थे", "तुम"),p("तुम करते थे", "थे")),
                o(43,72,7,p("उन कामों की वजह से जो", "कामों"),p("तुम करते थे", "तुम करते")),
                o(46,3,3,p("आसमानों")),
                o(46,3,7,p("ही बनाया है","ही")),
                // كَانُوا alone owns था; the passive promise shares वादा but
                // must not absorb the neighboring past auxiliary.
                o(46,16,17,p("उनसे किया जाता था","था")),
                o(46,16,18,p("सच्चा वादा","वादा"),p("उनसे किया जाता था","उनसे किया जाता")),
                // The relative and its preposition share जिसे; كُنتُم alone
                // owns थे, while the imperfect verb keeps तुम झुठलाते.
                o(52,14,6,p("तुम झुठलाते थे","तुम झुठलाते")),
                o(52,14,3,p("जिसे तुम झुठलाते","जिसे")),
                o(52,14,5,p("जिसे तुम झुठलाते","जिसे")),
                o(52,14,4,p("तुम झुठलाते थे","तुम"),p("तुम झुठलाते थे","थे")),
                o(58,22,25,p("जिनके दिलों")),
                o(58,22,34,p("जिनके नीचे")),
                // Keep the separate past auxiliary with كُنتُمْ here too.
                o(62,8,18,p("जो तुम करते थे","तुम करते")),
                o(62,8,17,p("जो तुम करते थे","तुम"),p("जो तुम करते थे","थे")),
                o(65,7,15,p("बोझ डालता है")),
                o(69,33,4,p("बेशक वह","वह"),p("ईमान नहीं रखता","ईमान"),p("ईमान नहीं रखता","रखता")),
                o(69,33,3,p("ईमान नहीं रखता","नहीं")),
                o(69,33,2,p("बेशक वह","वह"),p("रखता था","था")),
                o(74,45,2,p("और हम","हम"),p("ऐसी ही बातें करते")),
                o(74,45,1,p("और हम"),p("बातें करते थे","थे")),
                o(74,45,3,p("करने वालों के साथ","के साथ")),
                o(74,45,4,p("बेबुनियाद बातें करने वालों")),
                o(78,27,4,p("बेशक वे हिसाब की","वे"),p("उम्मीद नहीं रखते","उम्मीद"),p("उम्मीद नहीं रखते","रखते")),
                o(78,27,2,p("बेशक वे","वे"),p("नहीं रखते थे","थे")),
                o(78,27,3,p("उम्मीद नहीं रखते","नहीं")),
                o(78,35,6,p("झूठ")),
                o(98,1,9,p("अपना इनकार छोड़ने वाले")),
                o(98,1,1,p("छोड़ने वाले नहीं थे","नहीं")),
                o(98,1,2,p("छोड़ने वाले नहीं थे","थे")),
                o(98,1,3,p("जिन्होंने इनकार किया","जिन्होंने"),p("किया, वे अपना","वे")),
                o(101,4,4,p("उड़ने वाले छोटे कीड़ों जैसे")),
                o(104,5,4,p("चूर कर देने वाली आग")),
                o(109,2,2,p("मैं इबादत नहीं करता","मैं इबादत"),p("मैं इबादत नहीं करता","करता")),
                o(109,2,1,p("इबादत नहीं करता","नहीं")),
                o(112,3,4,p("और न वह जन्मा","वह जन्मा")),
                o(112,3,3,p("और न वह जन्मा","और न"))
        ));
    }

    private record NoteOracle(int surah, int ayah, int word, String required, String forbidden) {}

    @Test public void reviewedBaseMeaningsAndOriginalNotesStayVisible() throws Exception {
        List<NoteOracle> cases = List.of(
                new NoteOracle(4,163,17,"याक़ूब की औलाद के क़बीलों",""),
                new NoteOracle(6,91,2,"उन्होंने अल्लाह की वैसी कद्र नहीं की",""),
                new NoteOracle(12,23,17,"मालिक","आम अर्थ: मेरा रब"),
                new NoteOracle(16,76,12,"बोझ","आम अर्थ: हर या सब"),
                new NoteOracle(17,13,4,"पक्षी",""),
                new NoteOracle(17,24,3,"पंख झुकाना माँ-बाप के सामने",""),
                new NoteOracle(18,42,5,"दोनों हथेलियाँ",""),
                new NoteOracle(19,26,4,"आँख ठंडी होने का मुहावरा",""),
                new NoteOracle(20,94,2,"अपनी माँ का रिश्ता",""),
                new NoteOracle(18,32,10,"खजूर के पेड़ अंगूर के दोनों बाग़ों के चारों ओर लगाए गए थे",""),
                new NoteOracle(19,71,2,"पिछली आयतों की जहन्नम",""),
                new NoteOracle(26,64,2,"वहाँ","आम अर्थ: फिर"),
                new NoteOracle(29,11,6,"ईमान का दिखावा करते हैं और दिल से ईमान नहीं रखते",""),
                new NoteOracle(32,9,6,"रूह को अपनी कहने में उसे इज़्ज़त दी गई है",""),
                new NoteOracle(33,4,13,"ज़िहार एक रिवाज था",""),
                new NoteOracle(34,50,12,"नबी अपनी ओर भेजी जाने वाली वह्य","अल्लाह अपनी ओर लौटने"),
                new NoteOracle(34,19,3,"पड़ावों को एक-दूसरे से दूर","पहले वाली के बाद"),
                new NoteOracle(32,17,8,"दिल को सुकून मिले",""),
                new NoteOracle(42,7,7,"उम्मुल-क़ुरा बस्तियों का केंद्र यानी मक्का का नाम है",""),
                new NoteOracle(45,5,10,"यहाँ रोज़ी से बारिश मुराद है",""));
        Context context = contextWithAssets();
        EasyHindiStore store = new EasyHindiStore(context);
        Appearance theme = new Appearance();
        theme.reducedEffects = true;
        for (NoteOracle oracle : cases) {
            Ayah ayah = ayah(oracle.surah, oracle.ayah);
            List<ContentStore.Word> words = words(ayah);
            ContentStore.Word word = words.stream().filter(w -> w.position == oracle.word && w.id.contains(":W:")).findFirst().orElseThrow();
            QuranText view = reader(ayah, words, (w, owner) -> fail("Unexpected fallback " + w.id), 510);
            LinkedAyahTranslation linked = LinkedAyahTranslation.create(context, view, words,
                    store.clauses(oracle.surah, oracle.ayah), List.of(), theme, false,
                    (owner, w, fromArabic, hold) -> owner.select(w, fromArabic, hold),
                    w -> fail("Unexpected details " + w.words.get(0).id));
            Layout layout = view.getLayout();
            int first = start(ayah, word), line = layout.getLineForOffset(first);
            int last = Math.min(end(ayah, word), layout.getLineVisibleEnd(line));
            RectF bounds = new RectF();
            assertTrue(new RoundedTextHighlight(context).boundsForLine(layout, first, last, line, bounds));
            assertTrue(word.id, tap(view, line, bounds.centerX()));
            TextView note = (TextView) privateField(linked, "note");
            assertEquals(word.id, android.view.View.VISIBLE, note.getVisibility());
            String visible = note.getText().toString();
            assertTrue(word.id + ": " + visible, visible.contains(oracle.required));
            if (!oracle.forbidden.isEmpty()) assertFalse(word.id + ": " + visible, visible.contains(oracle.forbidden));
            linked.clearSelection();
        }
        System.out.println("Independent contextual note/base oracles checked: " + cases.size());
    }

    @Test public void juzThreeReviewedBaseMeaningsStayVisibleOnTheirExactWords() throws Exception {
        record MeaningCase(int ayah, int position, String base, String phrase, String note) {}
        // Independently reviewed literal meanings. Do not derive these from runtime link arrays.
        List<MeaningCase> cases = List.of(
                new MeaningCase(256, 21, "उसके लिए", "जो", "यह मज़बूत सहारे की ओर इशारा है।"),
                new MeaningCase(286, 6, "उसकी ताक़त", "उसकी ताक़त", "ताक़त या क्षमता"),
                new MeaningCase(286, 40, "हमसे / हमें", "हमारी ग़लतियाँ", "عَنَّا में हमसे का भाव है।"),
                new MeaningCase(282, 70, "दोनों में से एक", "उनमें से एक", "याद दिलाने वाली"),
                new MeaningCase(282, 71, "दूसरी", "दूसरी को", "जिसे याद दिलाया जाए"));
        Context context = contextWithAssets();
        EasyHindiStore store = new EasyHindiStore(context);
        assertTrue(store.available());
        Appearance theme = new Appearance();
        theme.reducedEffects = true;
        for (MeaningCase oracle : cases) {
            Ayah ayah = ayah(2, oracle.ayah);
            List<ContentStore.Word> words = words(ayah);
            ContentStore.Word word = words.get(oracle.position - 1);
            String expectedId = "Q:2:" + oracle.ayah + ":W:" + oracle.position;
            QuranText view = reader(ayah, words, (w, owner) -> fail("Unexpected fallback " + w.id), 510);
            LinkedAyahTranslation linked = LinkedAyahTranslation.create(context, view, words,
                    store.clauses(2, oracle.ayah), List.of(), theme, false,
                    (owner, w, fromArabic, hold) -> owner.select(w, fromArabic, hold),
                    w -> fail("Unexpected details " + w.words.get(0).id));
            assertNotNull(expectedId, linked);
            Layout layout = view.getLayout();
            int first = start(ayah, word), line = layout.getLineForOffset(first);
            int last = Math.min(end(ayah, word), layout.getLineVisibleEnd(line));
            RectF bounds = new RectF();
            assertTrue(new RoundedTextHighlight(context).boundsForLine(layout, first, last, line, bounds));
            assertTrue(expectedId, tap(view, line, bounds.centerX()));
            ContentStore.Word selected = (ContentStore.Word) privateField(linked, "selectedWord");
            assertNotNull(expectedId, selected);
            assertEquals("Exact tapped Arabic member", expectedId, selected.id);
            TextView note = (TextView) privateField(linked, "note");
            assertEquals(expectedId, TextView.VISIBLE, note.getVisibility());
            String visible = note.getText().toString();
            ReadingAlignment.Clause clause = expectedClause(store.clauses(2, oracle.ayah), oracle.position);
            ReadingAlignment.Link link = clause.links.stream().filter(value -> value.firstWord <= oracle.position
                    && value.lastWord >= oracle.position).findFirst().orElseThrow();
            ReadingAlignment.WordMeaning member = clause.wordMeanings.get(oracle.position);
            String base = member == null ? link.baseMeaning : member.baseMeaning;
            String contextMeaning = member == null ? link.gloss : member.contextMeaning;
            assertEquals(expectedId + " keeps its reviewed word base", oracle.base, base);
            if (!base.equals(contextMeaning)) {
                assertTrue(expectedId + " must expose the separate reviewed word base; actual=" + visible,
                        visible.lines().anyMatch(value -> value.equals("आम अर्थ: " + oracle.base)));
            }
            assertTrue(expectedId + " must explain its contextual meaning; actual=" + visible,
                    visible.contains(oracle.note));
            String gloss = ((TextView) privateField(linked, "gloss")).getText().toString();
            assertTrue(expectedId + " retains its sentence/phrase meaning; actual=" + gloss,
                    gloss.endsWith(oracle.phrase));
            linked.clearSelection();
        }
        System.out.println("Independent Para 3 base and context examples checked: " + cases.size());
    }

    private void verifyLiteralPhrases(List<PhraseOracle> cases) throws Exception {
        verifyLiteralPhrases(cases, 510);
    }

    private static PhraseOracle paraOneReviewedInlineOracle(PhraseOracle original) throws Exception {
        if (!(original.surah == 1 || original.surah == 2 && original.ayah <= 141)) return original;
        byte[] bytes = Files.readAllBytes(REPO.resolve(
                "docs/easy-hindi-reviews/juz-01-word-review-2026-12-10/native-inline-transition-cases.json"));
        assertEquals("Only the exact independently reread Para 1 inline successors are accepted",
                "fd594dcb7af3de1f9d2ebf7e38e1ccadbcde0ac62e0f47b686778b60ba6da5ba",
                ReadingAlignment.sha256(bytes));
        JSONObject contract = new JSONObject(new String(bytes, java.nio.charset.StandardCharsets.UTF_8));
        assertEquals("Supported exact Para 1 inline transition schema", 1, contract.getInt("schema"));
        JSONArray transitions = contract.getJSONArray("transitions");
        assertEquals("Twelve independently read inline expectations change", 12, transitions.length());
        Set<String> identities = Set.of("1:4:1", "2:49:9", "2:57:18", "2:61:48", "2:61:51",
                "2:72:10", "2:75:9", "2:89:13", "2:113:31", "2:134:15", "2:139:14", "2:141:15");
        Set<String> seen = new HashSet<>();
        PhraseOracle successor = null;
        for (int index = 0; index < transitions.length(); index++) {
            JSONObject transition = transitions.getJSONObject(index);
            PhraseOracle before = paraTenInlineOracle(transition.getJSONObject("before"));
            PhraseOracle after = paraTenInlineOracle(transition.getJSONObject("after"));
            String identity = before.surah + ":" + before.ayah + ":" + before.position;
            assertTrue("Every retained Para 1 case has one exact successor", seen.add(identity));
            assertTrue("Only the specifically reviewed Para 1 cases change", identities.contains(identity));
            assertEquals(before.surah, after.surah);
            assertEquals(before.ayah, after.ayah);
            assertEquals(before.position, after.position);
            assertEquals("The successor preserves its original method provenance",
                    before.surah == 1 ? "reviewedParaOneAndTwoWordBoundariesAtBothWidths"
                            : "reviewedJuzOneLiteralTargetsKeepCompleteContext",
                    transition.getString("method"));
            assertFalse("Every successor has a semantic review reason", transition.getString("reason").isBlank());
            assertFalse("Every successor makes an actual correction", before.equals(after));
            // Coordinate, order, anchor and target text must all match the
            // retained predecessor. Other cases for this word stay untouched.
            if (original.equals(before)) successor = after;
        }
        assertEquals("All twelve original inline cases remain active", identities, seen);
        return successor == null ? original : successor;
    }

    private static PhraseOracle paraTenReviewedInlineOracle(PhraseOracle original) throws Exception {
        if (!(original.surah == 8 && original.ayah >= 41
                || original.surah == 9 && original.ayah <= 92)) return original;
        JSONObject contract = new JSONObject(Files.readString(REPO.resolve(
                "docs/easy-hindi-reviews/" + PARA_10_DEEP_REVIEW + "/native-inline-transition-cases.json")));
        JSONArray transitions = contract.getJSONArray("transitions");
        assertEquals("Eight independently reread inline expectations change", 8, transitions.length());
        PhraseOracle successor = null;
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < transitions.length(); i++) {
            JSONObject transition = transitions.getJSONObject(i);
            PhraseOracle before = paraTenInlineOracle(transition.getJSONObject("before"));
            PhraseOracle after = paraTenInlineOracle(transition.getJSONObject("after"));
            assertEquals(before.surah, after.surah);
            assertEquals(before.ayah, after.ayah);
            assertEquals(before.position, after.position);
            assertTrue("An inline successor stays within Para 10",
                    inTanzilJuzRange(10, 10, before.surah, before.ayah));
            assertTrue("Every retained word has one exact successor",
                    seen.add(before.surah + ":" + before.ayah + ":" + before.position));
            assertEquals("Retain the original inline method provenance",
                    "reviewedLiteralPhraseOraclesRetainEveryMeaningWord", transition.getString("method"));
            assertFalse("Every successor has a semantic review reason", transition.getString("reason").isBlank());
            assertFalse("Every successor makes an actual correction", before.equals(after));
            // Record equality compares the coordinate AND the entire ordered anchor/text list.
            // Other independently authored cases for this same word must remain untouched.
            if (original.equals(before)) successor = after;
        }
        return successor == null ? original : successor;
    }

    private static PhraseOracle paraTenInlineOracle(JSONObject row) throws Exception {
        String[] ref = row.getString("ref").split(":");
        List<ExpectedPiece> pieces = new ArrayList<>();
        JSONArray encoded = row.getJSONArray("pieces");
        assertTrue("A reviewed inline successor retains explicit meaning fragments", encoded.length() > 0);
        for (int i = 0; i < encoded.length(); i++) {
            JSONObject piece = encoded.getJSONObject(i);
            pieces.add(p(piece.getString("anchor"), piece.getString("text")));
        }
        return new PhraseOracle(Integer.parseInt(ref[0]), Integer.parseInt(ref[1]), row.getInt("word"), pieces);
    }

    private static PhraseOracle paraSevenReviewedInlineOracle(PhraseOracle original) throws Exception {
        if (!(original.surah == 5 && original.ayah >= 82
                || original.surah == 6 && original.ayah <= 110)) return original;
        byte[] bytes = Files.readAllBytes(REPO.resolve("docs/easy-hindi-reviews/"
                + PARA_7_FRESH_REREAD + "/native-inline-transition-cases.json"));
        assertEquals("Only the exact independently reread Para 7 inline successors are accepted",
                "44b73b3ae1c4523b80a50711be8d13a9847a47af45ee4ded172b0df994faac3c",
                ReadingAlignment.sha256(bytes));
        JSONObject contract = new JSONObject(new String(bytes, java.nio.charset.StandardCharsets.UTF_8));
        assertEquals("Supported exact Para 7 inline transition schema", 1, contract.getInt("schema"));
        JSONArray transitions = contract.getJSONArray("transitions");
        assertEquals("Three reviewed pronoun and adjective inline expectations change", 3, transitions.length());
        PhraseOracle successor = null;
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < transitions.length(); i++) {
            JSONObject transition = transitions.getJSONObject(i);
            PhraseOracle before = paraTenInlineOracle(transition.getJSONObject("before"));
            PhraseOracle after = paraTenInlineOracle(transition.getJSONObject("after"));
            String identity = before.surah + ":" + before.ayah + ":" + before.position;
            assertTrue("Every exact inline predecessor changes once", seen.add(identity));
            assertTrue("Only the three specifically reviewed Arabic identities receive successors",
                    Set.of("6:72:7", "6:32:2", "6:32:3").contains(identity));
            assertEquals("The exact successor keeps its original test provenance",
                    before.ayah == 72 ? "juzSevenSeparatesWordEndingsAndClauseConnectors"
                            : "juzSevenSelectsPreciseHindiPhrases", transition.getString("method"));
            assertEquals(before.surah, after.surah);
            assertEquals(before.ayah, after.ayah);
            assertEquals(before.position, after.position);
            assertFalse("An inline successor has a specific semantic reason", transition.getString("reason").isBlank());
            assertFalse("The exact inline successor makes an actual correction", before.equals(after));
            if (original.equals(before)) successor = after;
        }
        assertEquals("All three retained inline cases remain active", Set.of("6:72:7", "6:32:2", "6:32:3"), seen);
        // Match the complete ordered anchor/text expectation, not just its word ID.
        // The original inline case remains in its historical test unchanged.
        return successor == null ? original : successor;
    }

    private void verifyLiteralPhrases(List<PhraseOracle> cases, int width) throws Exception {
        Context context = contextWithAssets();
        EasyHindiStore store = new EasyHindiStore(context);
        assertTrue(store.available());
        Appearance theme = new Appearance();
        theme.reducedEffects = true;
        for (PhraseOracle original : cases) {
            PhraseOracle oracle = paraOneReviewedInlineOracle(
                    paraSevenReviewedInlineOracle(paraTenReviewedInlineOracle(original)));
            Ayah ayah = ayah(oracle.surah, oracle.ayah);
            List<ContentStore.Word> words = words(ayah);
            ContentStore.Word word = words.stream().filter(w -> w.position == oracle.position && w.id.contains(":W:")).findFirst().orElseThrow();
            QuranText view = reader(ayah, words, (w, owner) -> fail("Unexpected fallback " + w.id), width);
            LinkedAyahTranslation linked = LinkedAyahTranslation.create(context, view, words,
                    store.clauses(oracle.surah, oracle.ayah), List.of(), theme, false,
                    (owner, w, fromArabic, hold) -> owner.select(w, fromArabic, hold),
                    w -> fail("Unexpected details " + w.words.get(0).id));
            assertNotNull(word.id, linked);
            Layout layout = view.getLayout();
            int first = start(ayah, word), line = layout.getLineForOffset(first);
            int last = Math.min(end(ayah, word), layout.getLineVisibleEnd(line));
            RectF bounds = new RectF();
            assertTrue(new RoundedTextHighlight(context).boundsForLine(layout, first, last, line, bounds));
            assertTrue(word.id, tap(view, line, bounds.centerX()));
            String hindi = ((TextView) privateField(linked, "translation")).getText().toString();
            Set<Integer> expected = new HashSet<>();
            for (ExpectedPiece piece : oracle.pieces) {
                int within = piece.anchor.indexOf(piece.text);
                assertTrue("Expected fragment belongs to its anchor", within >= 0);
                String prefix = piece.anchor.substring(0, within);
                String suffix = piece.anchor.substring(within + piece.text.length());
                Matcher match = Pattern.compile(readerLiteral(prefix) + "(" + readerLiteral(piece.text)
                        + ")" + readerLiteral(suffix)).matcher(hindi);
                assertTrue("Missing independent oracle anchor " + word.id + ": " + piece.anchor, match.find());
                addMeaningCharacters(expected, hindi, match.start(1), match.end(1));
                assertFalse("Ambiguous independent oracle anchor " + word.id + ": " + piece.anchor, match.find());
            }
            assertEquals("Exact independently reviewed Hindi characters " + word.id + "; actual=" + selectedHindi(linked),
                    expected, selectedHindiCharacters(linked));
            linked.clearSelection();
        }
        System.out.println("Independent literal phrase oracles at " + width + " px checked: " + cases.size());
    }

    private static String readerLiteral(String text) {
        // An authored space between clauses renders as two newlines when expanded.
        // Capture the fragment in the rendered string to preserve its actual offsets.
        return Pattern.quote(text).replace(" ", "\\E(?: |\\n\\n)\\Q");
    }

    private static ReadingAlignment.Clause sharedPrepositionFixture() throws Exception {
        // The unmodified main-branch first sentence of 2:7, with reviewed exact
        // ownership of its single पर and single उनके. Oracle strings below are
        // independent of the parser and production span ownership.
        JSONObject clause = new JSONObject("""
                {"links":[
                  [1,1,"मुहर लगा दी है","यह मुहर लगाने की क्रिया है।"],
                  [2,2,"अल्लाह ने","यह अल्लाह का नाम है।"],
                  [3,3,"पर","यह दिलों पर मुहर लगने का संबंध है।"],
                  [4,4,"उनके दिलों","उन लोगों के दिल बताए गए हैं।"],
                  [5,5,"और पर","यह सुनने की ताक़त पर भी मुहर का संबंध जोड़ता है।"],
                  [6,6,"उनके सुनने की ताक़त","यह उन्हीं लोगों की सुनने की ताक़त है।"]
                ],"hindi":[
                  [2,"अल्लाह ने "],[4,"उनके ",[6]],[4,"दिलों "],
                  [5,"और "],[6,"सुनने की ताक़त "],[5,"पर ",[3]],
                  [1,"मुहर लगा दी है।"]
                ],"note":"दिल और सुनने की ताक़त पर मुहर बताई गई है।","connector":null}
                """);
        Method read = ReadingAlignment.class.getDeclaredMethod("readClause", JSONObject.class);
        read.setAccessible(true);
        return (ReadingAlignment.Clause) read.invoke(null, clause);
    }

    @Test public void sharedExactFragmentsKeepArabicMeaningNotesAndHindiReverseTarget() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        Ayah ayah = ayah(2, 7);
        List<ContentStore.Word> words = new ArrayList<>(words(ayah).subList(0, 6));
        QuranText text = reader(ayah, words, (word, owner) -> fail("Unexpected fallback"), 510);
        Appearance theme = new Appearance();
        theme.reducedEffects = true;
        LinkedAyahTranslation linked = LinkedAyahTranslation.create(context, text, words,
                List.of(sharedPrepositionFixture()), List.of(), theme, false,
                (owner, word, fromArabic, hold) -> owner.select(word, fromArabic, hold),
                word -> fail("Unexpected details fallback"));
        assertNotNull(linked);
        TextView translated = (TextView) privateField(linked, "translation");
        TextView note = (TextView) privateField(linked, "note");
        assertEquals("अल्लाह ने उनके दिलों और सुनने की ताक़त पर मुहर लगा दी है।", translated.getText().toString());
        List<List<String>> oracle = List.of(
                List.of("मुहर लगा दी है।"), List.of("अल्लाह ने"), List.of("पर"),
                List.of("उनके", "दिलों"), List.of("और", "पर"), List.of("उनके", "सुनने की ताक़त"));
        RoundedTextHighlight geometry = new RoundedTextHighlight(context);
        RectF bounds = new RectF();
        Layout layout = text.getLayout();
        for (int index = 0; index < words.size(); index++) {
            ContentStore.Word word = words.get(index);
            int start = start(ayah, word), line = layout.getLineForOffset(start);
            int end = Math.min(end(ayah, word), layout.getLineVisibleEnd(line));
            assertTrue(geometry.boundsForLine(layout, start, end, line, bounds));
            assertTrue(tap(text, line, bounds.centerX()));
            assertSame(word, privateField(linked, "selectedWord"));
            assertEquals("Exact oracle for " + word.id, oracle.get(index),
                    selectedHindi(linked).stream().map(String::strip).toList());
            assertTrue(note.getText().toString().contains(sharedPrepositionFixture().links.get(index).teacherNote));
            linked.clearSelection();
        }
        Spanned hindi = (Spanned) translated.getText();
        ClickableSpan reverse = null;
        for (ClickableSpan span : hindi.getSpans(0, hindi.length(), ClickableSpan.class)) {
            if (hindi.subSequence(hindi.getSpanStart(span), hindi.getSpanEnd(span)).toString().strip().equals("पर")) {
                reverse = span;
            }
        }
        assertNotNull(reverse);
        reverse.onClick(translated);
        assertSame("Reverse tap keeps primary owner, not alias", words.get(4), privateField(linked, "selectedWord"));
        assertTrue(note.getText().toString().contains("सुनने की ताक़त पर भी"));
        assertFalse(note.getText().toString().contains("यह दिलों पर मुहर"));
        linked.clearSelection();
    }

    @Test public void malformedSharedOwnersAreRejectedByProductionParser() throws Exception {
        Method read = ReadingAlignment.class.getDeclaredMethod("readClause", JSONObject.class);
        read.setAccessible(true);
        for (String bad : List.of("[]", "[1]", "[2,2]", "[9]", "[true]", "[\"2\"]", "[2.0]")) {
            JSONObject clause = new JSONObject("{\"links\":[[1,1,\"पहला\"],[2,2,\"दूसरा\"]],"
                    + "\"hindi\":[[1,\"हिस्सा\"," + bad + "]],\"note\":\"पाठ\"}");
            java.lang.reflect.InvocationTargetException failure = assertThrows(
                    java.lang.reflect.InvocationTargetException.class, () -> read.invoke(null, clause));
            assertTrue(bad, failure.getCause() instanceof JSONException);
        }
    }

    @Test public void arabicMemberNotesSurviveHindiSelectionAndKeepTheGroupNote() throws Exception {
        JSONObject input = new JSONObject("""
                {"links":[[1,2,"अल्लाह ने मुहर लगा दी है","समूह का सही संदर्भ नोट।"],
                [3,3,"पर","दिलों पर संबंध।"],[4,4,"उनके दिलों","दिलों का नोट।"],
                [5,5,"और पर","सुनने पर संबंध।"],[6,6,"उनके सुनने की ताक़त","सुनने का नोट।"]],
                "hindi":[[1,"अल्लाह ने "],[4,"उनके ",[6]],[4,"दिलों "],[5,"और "],
                [6,"सुनने की ताक़त "],[5,"पर ",[3]],[1,"मुहर लगा दी है।"]],
                "wordMeanings":{"1":{"baseMeaning":"मुहर लगाना","contextMeaning":"मुहर लगा दी है",
                "teacherNote":"पहले अरबी सदस्य की क्रिया का सही नोट। समूह का सही संदर्भ नोट।"},
                "2":{"baseMeaning":"अल्लाह","contextMeaning":"अल्लाह ने",
                "teacherNote":"दूसरे अरबी सदस्य के नाम का सही नोट।"}},
                "note":"पूरे वाक्य का सही नोट।","connector":null}
                """);
        Method read = ReadingAlignment.class.getDeclaredMethod("readClause", JSONObject.class);
        read.setAccessible(true);
        ReadingAlignment.Clause clause = (ReadingAlignment.Clause) read.invoke(null, input);
        Context context = RuntimeEnvironment.getApplication();
        Ayah ayah = ayah(2,7);
        List<ContentStore.Word> words = words(ayah).subList(0,6);
        QuranText view = reader(ayah, words, (word, owner) -> fail("Unexpected fallback"), 510);
        Appearance theme = new Appearance();
        theme.reducedEffects = true;
        LinkedAyahTranslation linked = LinkedAyahTranslation.create(context, view, words,
                List.of(clause), List.of(), theme, false,
                (owner, word, fromArabic, hold) -> owner.select(word, fromArabic, hold),
                word -> fail("Unexpected details fallback"));
        assertNotNull(linked);
        TextView translated = (TextView) privateField(linked, "translation");
        TextView note = (TextView) privateField(linked, "note");
        Spanned hindi = (Spanned) translated.getText();
        ClickableSpan first = hindi.getSpans(0,1,ClickableSpan.class)[0];
        first.onClick(translated);
        assertTrue(note.getText().toString().contains("समूह का सही संदर्भ नोट।"));
        assertFalse(note.getText().toString().contains("पहले अरबी सदस्य"));
        for (int index=0; index<2; index++) {
            ContentStore.Word word=words.get(index);
            Layout layout=view.getLayout();
            int start=start(ayah,word), line=layout.getLineForOffset(start);
            RectF bounds=new RectF();
            assertTrue(new RoundedTextHighlight(context).boundsForLine(layout,start,
                    Math.min(end(ayah,word),layout.getLineVisibleEnd(line)),line,bounds));
            assertTrue(tap(view,line,bounds.centerX()));
            assertEquals(TextView.VISIBLE,note.getVisibility());
            String shown=note.getText().toString();
            assertTrue(shown.contains(index==0 ? "पहले अरबी सदस्य की क्रिया का सही नोट।" : "दूसरे अरबी सदस्य के नाम का सही नोट।"));
            assertTrue("Member note must not replace its valid group note",shown.contains("समूह का सही संदर्भ नोट।"));
            assertEquals("An included group note must appear once, while a distinct group note stays visible",
                    shown.indexOf("समूह का सही संदर्भ नोट।"), shown.lastIndexOf("समूह का सही संदर्भ नोट।"));
            assertFalse("Switching from Hindi to Arabic must expose the member note before any meaning flip",view.isMeaningFlipped());
        }
        linked.clearSelection();
    }

    @Test public void reviewedJuzOneLiteralTargetsKeepCompleteContext() throws Exception {
        // Literal expectations selected while reading the Arabic and existing Aaris
        // prose. These are not produced from link IDs, exports or selected spans.
        verifyLiteralPhrases(List.of(
                o(1,2,1,p("सारी तारीफ़")),
                o(1,5,2,p("हम सिर्फ़ तेरी", "हम"),p("इबादत करते हैं")),
                o(1,5,4,p("हम सिर्फ़ तुझसे", "हम"),p("मदद माँगते हैं")),
                o(2,13,10,p("उन बेवक़ूफ़ों की तरह", "की तरह")),
                o(2,13,11,p("ईमान ले आएँ")),
                o(2,13,9,p("क्या हम भी"),p("ईमान ले आएँ")),
                o(2,16,1,p("ये वही लोग हैं")),
                o(2,16,2,p("जिन्होंने")),
                o(2,23,7,p("अपने बंदे पर", "पर")),
                o(2,23,8,p("अपने बंदे")),
                o(2,24,8,p("जिसका")),
                o(2,24,9,p("जिसका ईंधन")),
                o(2,26,10,p("मच्छर या", "या"),p("किसी चीज़")),
                o(2,26,11,p("उससे बढ़कर")),
                o(2,26,35,p("और इसके ज़रिए वह सिर्फ़", "और"),p("सिर्फ़")),
                o(2,26,38,p("सिर्फ़")),
                o(2,28,10,p("वह तुम्हें"),p("ज़िंदा करेगा")),
                o(2,32,10,p("तू ही")),
                o(2,33,15,p("आसमानों"),p("ज़मीन की", "की")),
                o(2,33,21,p("तुम सामने लाते", "तुम"),p("छिपाते रहे हो", "रहे हो")),
                o(2,33,22,p("तुम सामने लाते", "तुम"),p("छिपाते रहे हो", "छिपाते")),
                o(2,37,9,p("वही")),
                o(2,40,12,p("और सिर्फ़ मुझसे")),
                o(2,40,13,p("सिर्फ़ मुझसे डरो", "मुझसे डरो")),
                o(2,41,18,p("सिर्फ़ मुझसे डरो", "मुझसे डरो")),
                o(2,49,9,p("वे तुम्हें", "वे"),p("क़त्ल करते थे")),
                o(2,49,11,p("वे तुम्हें", "वे"),p("और तुम्हारी औरतों", "और"),p("ज़िंदा छोड़ देते थे")),
                o(2,50,5,p("जब हमने तुम्हारे", "हमने"),p("और तुम्हें बचा लिया")),
                o(2,54,24,p("वही")),
                o(2,55,5,p("हम अल्लाह को", "हम"),p("मानेंगे")),
                o(2,57,4,p("और हमने तुम पर", "हमने"),p("और तुम्हारे लिए", "और"),p("उतारीं")),
                o(2,57,18,p("नुक़सान करते थे")),
                o(2,58,18,p("तुम्हारी गलतियाँ")),
                o(2,58,19,p("हम तुम्हारी", "हम"),p("और भलाई करने", "और"),p("और देंगे")),
                o(2,60,25,p("बिगाड़ फैलाते"),p("फिरो")),
                o(2,60,28,p("बिगाड़ फैलाते")),
                o(2,61,19,p("उसकी सब्ज़ियाँ", "उसकी"),p("ककड़ी")),
                o(2,61,20,p("उसकी सब्ज़ियाँ", "उसकी"),p("गेहूँ")),
                o(2,61,21,p("उसकी सब्ज़ियाँ", "उसकी"),p("मसूर")),
                o(2,61,22,p("उसकी सब्ज़ियाँ", "उसकी"),p("और प्याज़")),
                o(2,61,24,p("क्या तुम"),p("उस चीज़ के बदले", "के बदले"),p("लेना चाहते हो")),
                o(2,61,48,p("इनकार करते"),p("मार डालते थे", "थे")),
                o(2,61,51,p("और नबियों को", "और"),p("मार डालते थे")),
                o(2,61,58,p("उनकी नाफ़रमानी", "उनकी"),p("और हद से बढ़ते रहने")),
                o(2,62,16,p("उनका इनाम")),
                o(2,63,4,p("जब हमने तुमसे", "हमने"),p("और तुम्हारे ऊपर", "और"),p("उठाया")),
                o(2,64,10,p("अल्लाह की"),p("और रहमत")),
                o(2,68,18,p("बल्कि"),p("बीच की उम्र की हो")),
                o(2,68,19,p("बीच की")),
                o(2,72,10,p("तुम छिपा रहे थे")),
                o(2,75,9,p("सुनता था")),
                o(2,78,8,p("और वे सिर्फ़", "और"),p("सिर्फ़")),
                o(2,78,10,p("सिर्फ़")),
                o(2,80,23,p("या तुम अल्लाह", "तुम"),p("नहीं जानते", "जानते")),
                o(2,87,5,p("बेशक हमने मूसा", "हमने"),p("और उनके बाद", "और"),p("एक के बाद एक भेजे")),
                o(2,87,14,p("और हमने मरयम", "हमने"),p("और पाक रूह", "और"),p("उनकी मदद की")),
                o(2,89,13,p("जीत की दुआ माँगते थे")),
                o(2,93,4,p("जब हमने तुमसे", "हमने"),p("और तुम्हारे ऊपर", "और"),p("उठाया")),
                o(2,93,14,p("हमने सुना", "हमने"),p("लेकिन नहीं माना")),
                o(2,96,16,p("इतनी उम्र मिलना भी")),
                o(2,96,20,p("इतनी उम्र मिलना")),
                o(2,96,21,p("इतनी उम्र मिलना")),
                o(2,100,2,p("वे कोई वादा", "वे"),p("कोई वादा", "वादा"),p("करते हैं")),
                o(2,100,3,p("कोई वादा")),
                o(2,106,6,p("हम जिस आयत", "हम"),p("उसे भुलवा देते हैं")),
                o(2,106,7,p("हम जिस आयत", "हम"),p("लाते हैं")),
                o(2,107,7,p("आसमानों"),p("ज़मीन की", "की")),
                o(2,108,7,p("सवाल"),p("किए गए थे")),
                o(2,108,12,p("के बदले"),p("चुनता है")),
                o(2,112,9,p("उसका इनाम")),
                o(2,113,31,p("झगड़ते थे")),
                o(2,114,7,p("नाम लेने से")),
                o(2,114,8,p("नाम लेने से")),
                o(2,114,10,p("उसका नाम")),
                o(2,117,2,p("आसमानों"),p("ज़मीन को", "को")),
                o(2,121,2,p("जिन्हें हमने", "जिन्हें"),p("जिन्हें हमने", "हमने"),p("दी है")),
                o(2,127,12,p("तू ही")),
                o(2,128,15,p("तू ही")),
                o(2,129,14,p("तू ही")),
                o(2,132,12,p("इसलिए"),p("मरते दम तक"),p("रहना")),
                o(2,132,13,p("इसलिए"),p("मरते दम तक"),p("रहना")),
                o(2,132,14,p("इसलिए"),p("मरते दम तक"),p("रहना")),
                o(2,133,17,p("आपके ख़ुदा"),p("के ख़ुदा की इबादत", "की")),
                o(2,134,15,p("वे जो करते थे", "वे"),p("करते थे")),
                o(2,136,17,p("मूसा"),p("ईसा को", "को")),
                o(2,137,4,p("जिस पर", "जिस")),
                o(2,137,6,p("जिस पर")),
                o(2,139,14,p("सिर्फ़ उसी के लिए अपना दीन रखते हैं")),
                o(2,141,15,p("वे जो करते थे", "वे"),p("करते थे"))
        ));
    }

    @Test public void reviewedParaOneAndTwoWordBoundariesAtBothWidths() throws Exception {
        List<PhraseOracle> cases = List.of(
                o(1,4,1,p("वह"),p("का मालिक है")),
                o(2,57,6,p("मन्न नाम का मीठा खाना")),
                o(2,79,21,p("और जो वे कमाते", "और"),p("कमाते हैं, उसकी वजह से उनके लिए तबाही है", "तबाही है")),
                o(2,24,12,p("वह इनकार करने वालों", "वह"),p("तैयार की गई है")),
                o(2,29,6,p("में मौजूद")), o(2,29,7,p("ज़मीन में", "ज़मीन")),
                o(2,60,18,p("पानी पीने की अपनी जगह")),
                o(2,104,2,p("ईमान वालो", "वालो")), o(2,104,3,p("ईमान वालो", "ईमान")),
                o(2,198,16,p("मशअरे")), o(2,198,17,p("मशअरे-हराम","हराम")),
                o(2,212,19,p("बेहिसाब","बे")), o(2,212,20,p("बेहिसाब","हिसाब")),
                o(2,100,4,p("उसे ठुकरा देता है")),
                o(2,102,1,p("और वे उन बातों", "और वे"),p("पीछे लग गए"),
                        p("वे उन बातों के भी", "वे"),p("पीछे लगे")),
                o(2,148,5,p("तो तुम"),p("एक-दूसरे से आगे बढ़ने की कोशिश करो")),
                o(2,167,7,p("लौटने का एक और मौक़ा")),
                o(2,220,1,p("के बारे में।", "के बारे में")),
                o(2,236,23,p("यह ज़िम्मेदारी है")), o(2,241,4,p("यह ज़िम्मेदारी है")),
                o(2,105,6,p("किताब वालों", "वालों")), o(2,105,7,p("किताब वालों", "किताब")),
                o(2,144,13,p("मस्जिदे-हराम", "मस्जिदे")), o(2,144,14,p("मस्जिदे-हराम", "हराम")),
                o(2,148,7,p("जहाँ भी", "जहाँ")), o(2,148,8,p("जहाँ भी", "भी")),
                o(2,202,4,p("के बदले")),
                o(2,213,18,p("जिन बातों पर वे अलग-अलग राय रखते थे", "वे अलग-अलग राय रखते थे")),
                o(2,213,19,p("जिन बातों पर", "पर")),
                o(2,233,38,p("रज़ामंदी")), o(2,233,39,p("आपसी")),
                o(2,235,5,p("तुम इशारे में कहो")), o(2,235,6,p("जो बात", "बात")),
                o(2,235,4,p("जो बात"),p("उसमें")), o(2,235,8,p("शादी के प्रस्ताव"))
        );
        for (int width : new int[]{360, 510}) verifyLiteralPhrases(cases, width);
    }

    @Test public void productionTapAndLinkedSpansForEveryJuzOneWord() throws Exception {
        verifyTraversal(1, 1, 2, 141, 148, 2522, 4, 510);
    }

    @Test public void productionTapAndLinkedSpansForEveryJuzOneWordAtNarrowWidth() throws Exception {
        verifyTraversal(1, 1, 2, 141, 148, 2522, 4, 360);
    }

    @Test public void reviewedJuzTwoPhrasesSelectTheirHindiWords() throws Exception {
        verifyLiteralPhrases(List.of(
                o(2,151,6,p("भेजा, जो", "जो"),p("पढ़कर सुनाता है")),
                o(2,163,4,p("कोई"),p("नहीं")),
                o(2,185,6,p("क़ुरआन"),p("यह लोगों", "यह")),
                o(2,187,33,p("जब तक"),p("न लगे", "न")),
                o(2,195,6,p("ख़ुद को"),p("डालो")),
                o(2,196,7,p("रोक दिए जाओ तो", "तो"),p("जो आसानी से मिल सके", "जो"),p("पेश करो")),
                o(2,210,16,p("लौटाए जाते हैं")),
                o(2,217,47,p("बेकार हो जाते हैं")),
                o(2,218,6,p("छोड़ा और", "और"),p("संघर्ष किया")),
                o(2,222,20,p("तुम्हें हुक्म दिया है")),
                o(2,233,11,p("और बच्चे के पिता", "और"),p("पिता पर", "पर"),p("इंतज़ाम करने की ज़िम्मेदारी है")),
                // The repeated wives noun is distinct from the waiting verb's वे.
                o(2,234,5,p("पत्नियाँ छोड़", "पत्नियाँ"),p("वे पत्नियाँ", "पत्नियाँ")),
                // The restored relative phrase separates the consequence marker
                // from its half-payment predicate without changing their owner.
                o(2,237,11,p("तो जो तुमने", "तो"),p("आधा दो")),
                o(2,239,3,p("तो पैदल"),p("नमाज़ पढ़ लो")),
                o(2,239,5,p("सवारी पर ही नमाज़ पढ़ लो")),
                o(2,250,3,p("जालूत"),p("के सामने")),
                o(2,252,4,p("जो हम"),p("पढ़कर सुनाते हैं"))
        ));
    }

    @Test public void paraTwoWordReviewLiteralSelectionsStayExactAtBothWidths() throws Exception {
        verifyReviewedLiteralTargets("juz-02-word-review-2026-12-07", 2, 2);
    }

    @Test public void paraTwoWordReviewIndependentReverseTargetsAtBothWidths() throws Exception {
        verifyReviewedReverseTargets("juz-02-word-review-2026-12-07", 2, 2);
    }

    @Test public void paraTwoWordReviewContextNotesStayVisibleAtBothWidths() throws Exception {
        verifyReviewedWordMeanings("juz-02-word-review-2026-12-07", 2, 2);
    }

    private static final String PARA_2_FRESH_REREAD = "juz-02-fresh-reread-2026-12-10";

    @Test public void paraTwoFreshLiteralTargetsAtBothWidths() throws Exception {
        assertEquals("All 43 independently authored Para 2 literal expectations remain active", 43,
                reviewedCases(PARA_2_FRESH_REREAD, "native-literal-cases.json").length());
        verifyReviewedLiteralTargets(PARA_2_FRESH_REREAD, 2, 2, "native-literal-cases.json");
    }

    @Test public void paraTwoFreshReverseTargetsAtBothWidthsAndLayouts() throws Exception {
        assertEquals("All 50 independently authored Para 2 reverse expectations remain active", 50,
                reviewedCases(PARA_2_FRESH_REREAD, "native-reverse-cases.json").length());
        verifyReviewedReverseTargets(PARA_2_FRESH_REREAD, 2, 2, "native-reverse-cases.json");
    }

    @Test public void paraTwoFreshWordCardsAtBothWidths() throws Exception {
        assertEquals("All 32 independently authored Para 2 word-card expectations remain active", 32,
                reviewedCases(PARA_2_FRESH_REREAD, "native-card-cases.json").length());
        verifyReviewedWordMeanings(PARA_2_FRESH_REREAD, 2, 2, "native-card-cases.json");
    }

    @Test public void paraTwoFreshClausesKeepCompleteSentences() throws Exception {
        JSONArray cases = reviewedCases(PARA_2_FRESH_REREAD, "native-clause-cases.json");
        assertEquals("Nine independently read Para 2 clause expectations remain active", 9, cases.length());
        Context context = contextWithAssets();
        EasyHindiStore store = new EasyHindiStore(context);
        assertTrue("Shipped Hindi assets are available", store.available());
        Appearance theme = new Appearance();
        theme.reducedEffects = true;
        int boundaryTaps = 0;
        for (int width : new int[] {360, 510}) for (int i = 0; i < cases.length(); i++) {
            JSONObject oracle = cases.getJSONObject(i);
            String[] ref = oracle.getString("ref").split(":");
            int surah = Integer.parseInt(ref[0]), number = Integer.parseInt(ref[1]);
            assertTrue("The reviewed complete clause is inside Para 2", inTanzilJuzRange(2, 2, surah, number));
            int firstPosition = oracle.getInt("startWord"), lastPosition = oracle.getInt("endWord");
            Ayah ayah = ayah(surah, number);
            List<ContentStore.Word> words = words(ayah);
            List<ReadingAlignment.Clause> clauses = store.clauses(surah, number);
            List<ReadingAlignment.Clause> matches = clauses.stream().filter(clause ->
                    clause.links.get(0).firstWord == firstPosition
                            && clause.links.get(clause.links.size() - 1).lastWord == lastPosition).toList();
            assertEquals("The independent clause range exists exactly once " + ayah.id, 1, matches.size());
            ReadingAlignment.Clause reviewed = matches.get(0);
            String expectedHindi = oracle.getString("hindi");
            assertEquals("The complete clause retains the independently reviewed Hindi " + ayah.id,
                    expectedHindi, reviewed.hindi.stream().map(segment -> segment.text)
                            .collect(java.util.stream.Collectors.joining()));
            if (oracle.has("noteContains")) assertTrue("The clause keeps its specific explanation " + ayah.id,
                    reviewed.note.contains(oracle.getString("noteContains")));
            QuranText arabic = reader(ayah, words, (word, owner) -> fail("Unexpected source fallback"), width);
            LinkedAyahTranslation linked = LinkedAyahTranslation.create(context, arabic, words,
                    clauses, List.of(), theme, false,
                    (owner, word, fromArabic, hold) -> owner.select(word, fromArabic, hold),
                    details -> fail("Unexpected details action"));
            assertNotNull(ayah.id, linked);
            TextView hindi = (TextView) privateField(linked, "translation");
            assertEquals("The collapsed reader retains the complete paragraph " + ayah.id,
                    store.text(ayah.id), hindi.getText().toString());
            List<String> paragraphs = clauses.stream().map(clause -> clause.hindi.stream()
                    .map(segment -> segment.text).collect(java.util.stream.Collectors.joining())).toList();
            ContentStore.Word first = words.stream().filter(word -> word.id.contains(":W:")
                    && word.position == firstPosition).findFirst().orElseThrow();
            ContentStore.Word last = words.stream().filter(word -> word.id.contains(":W:")
                    && word.position == lastPosition).findFirst().orElseThrow();
            for (ContentStore.Word word : List.of(first, last))
                for (boolean expandedStart : new boolean[] {false, true}) {
                    linked.clearSelection();
                    if (expandedStart) assertTrue("Start from a different selected word",
                            linked.select(words.get((words.indexOf(word) + 1) % words.size()), true, false));
                    Layout layout = arabic.getLayout();
                    int wordStart = start(ayah, word), line = layout.getLineForOffset(wordStart);
                    RectF bounds = new RectF();
                    assertTrue(new RoundedTextHighlight(context).boundsForLine(layout, wordStart,
                            Math.min(end(ayah, word), layout.getLineVisibleEnd(line)), line, bounds));
                    assertTrue("Reviewed clause boundary tap " + word.id, tap(arabic, line, bounds.centerX()));
                    assertSame("Only the touched Arabic word is selected", word, privateField(linked, "selectedWord"));
                    assertArabicUnderlinedWords(arabic, List.of(word));
                    assertEquals("Clause paint starts at the independent boundary",
                            start(ayah, first), privateField(arabic, "clauseStart"));
                    assertEquals("Clause paint ends at the independent boundary",
                            end(ayah, last), privateField(arabic, "clauseEnd"));
                    assertEquals("Expanded layout preserves every clause in order",
                            String.join("\n\n", paragraphs), hindi.getText().toString());
                    TextView note = (TextView) privateField(linked, "note");
                    assertEquals("The complete clause explanation is visible", TextView.VISIBLE, note.getVisibility());
                    assertTrue("The complete reviewed clause note remains visible " + word.id,
                            note.getText().toString().contains(reviewed.note.trim()));
                    boundaryTaps++;
                }
            linked.clearSelection();
        }
        assertEquals("Nine clauses, both boundaries, both starting layouts and both widths", 72, boundaryTaps);
        System.out.println("Para 2 fresh clauses: " + boundaryTaps + " exact native boundary taps");
    }


    @Test public void productionTapsForEveryJuzTwoWord() throws Exception {
        verifyTraversal(2, 142, 2, 252, 111, 2579, 0, 510);
        verifyTraversal(2, 142, 2, 252, 111, 2579, 0, 360);
    }

    @Test public void paraOneAndTwoReportedReverseTargetsKeepPrimaryAndSharedWords() throws Exception {
        // Literal Arabic positions and Hindi anchors are independent of the generated owner arrays.
        int[][] refs = {{9,7,5},{20,25,22},{106,19,16},{109,33,30},{128,3,2},{143,19,13},
                {148,19,16},{177,20,22},{213,23,20},{235,4,6},{196,64,62},{229,33,34}};
        String[] anchors = {"ख़ुद को ही","कर सकता है","कर सकता है","कर सकता है","हम दोनों",
                "बस इसलिए","कर सकता है","माल से मोहब्बत","किताब पाए हुए लोग ही","जो बात",
                "नहीं रहते","देकर"};
        String[] fragments = {"ही","कर","कर","कर","दोनों","बस","कर","माल","ही","बात","रहते","देकर"};
        Context context = contextWithAssets();
        EasyHindiStore store = new EasyHindiStore(context);
        int checks = 0;
        for (int width : new int[] {360,510}) for (int i = 0; i < refs.length; i++) {
            int[] ref = refs[i];Ayah ayah = ayah(2,ref[0]);List<ContentStore.Word> words = words(ayah);
            QuranText arabic = reader(ayah,words,(word,owner)->{},width);
            LinkedAyahTranslation linked = LinkedAyahTranslation.create(context,arabic,words,
                    store.clauses(2,ref[0]),List.of(),new Appearance(),false,
                    (owner,word,fromArabic,hold)->owner.select(word,fromArabic,hold),
                    selection->fail("Unexpected details action"));
            assertNotNull(linked);TextView hindi = (TextView)privateField(linked,"translation");
            for (boolean expanded : new boolean[] {false,true}) for (boolean hold : new boolean[] {false,true}) {
                linked.clearSelection();if(expanded)linked.select(words.get(0),true,true);
                touchHindiFragment(hindi,anchors[i],fragments[i],hold,width);
                ContentStore.Word expected = words.get(ref[1]-1);
                assertSame("Independent primary target "+expected.id+" at "+width+" hold="+hold+" expanded="+expanded,
                        expected,privateField(linked,"selectedWord"));
                assertSame(expected,linked.detailsSelection().words.get(0));
                // The old owner remains a shared highlight for its contribution to the same phrase.
                linked.select(words.get(ref[2]-1),true,true);
                int from = hindiFragmentStart(hindi,anchors[i],fragments[i]);
                Set<Integer> expectedCharacters = new HashSet<>();
                addMeaningCharacters(expectedCharacters,hindi.getText().toString(),from,from+fragments[i].length());
                assertTrue("Shared owner retained at 2:"+ref[0]+" w"+ref[2],selectedHindiCharacters(linked).containsAll(expectedCharacters));
                checks++;
            }
            linked.clearSelection();
        }
        assertEquals(96,checks);
        System.out.println("Independent Para 1/2 reverse targets: 12 literal repairs, 96 real taps/holds at both widths and layouts, with shared owners retained.");
    }

    @Test public void groupDetailsKeepFullHindiSelectionAndExactArabicMembers() throws Exception {
        Context context = contextWithAssets();
        EasyHindiStore store = new EasyHindiStore(context);
        int[][] coordinates = {{22,14,15}, {60,11,12}, {229,11,12}};
        String[] anchors = {"फल", "बारह", "वापस लेना"};
        String[] fragments = {"फल", "बारह", "वापस"};
        int checks = 0;
        for (int width : new int[] {360,510}) for (int index = 0; index < coordinates.length; index++) {
            int[] ref = coordinates[index];
            Ayah ayah = ayah(2,ref[0]);
            List<ContentStore.Word> words = words(ayah);
            QuranText arabic = reader(ayah,words,(word,owner)->{},width);
            AtomicReference<LinkedAyahTranslation.DetailsSelection> opened = new AtomicReference<>();
            LinkedAyahTranslation linked = LinkedAyahTranslation.create(context,arabic,words,
                    store.clauses(2,ref[0]),List.of(),new Appearance(),false,
                    (owner,word,fromArabic,hold)->owner.select(word,fromArabic,hold),opened::set);
            assertNotNull(linked);
            TextView hindi = (TextView) privateField(linked,"translation");
            TextView details = (TextView) privateField(linked,"details");
            for (boolean expanded : new boolean[] {false,true}) {
                linked.clearSelection();
                if (expanded) linked.select(words.get(ref[2]-1),true,true);
                touchHindiFragment(hindi,anchors[index],fragments[index],true,width);
                assertEquals("A Hindi hold exposes details",TextView.VISIBLE,details.getVisibility());
                assertTrue(details.performClick());
                LinkedAyahTranslation.DetailsSelection group = opened.get();
                assertEquals("The complete source phrase survives Understand More",2,group.words.size());
                assertEquals("Q:2:"+ref[0]+":W:"+ref[1],group.words.get(0).id);
                assertEquals("Q:2:"+ref[0]+":W:"+ref[2],group.words.get(1).id);
                assertEquals("Group keeps its authored Hindi, rather than its first member's gloss",anchors[index],group.contextMeaning);
                assertFalse(group.teacherNote.isEmpty());
                for (int position = ref[1]; position <= ref[2]; position++) {
                    ContentStore.Word member = words.get(position-1);
                    linked.select(member,true,true);
                    details.performClick();
                    assertEquals("An Arabic member must not inherit the prior Hindi group",1,opened.get().words.size());
                    assertSame("Notes and Recall actions receive the exact member ID",member,opened.get().words.get(0));
                    checks++;
                }
                // Re-opening an unrelated word after a held phrase must not reuse its first member.
                linked.select(words.get(0),true,true);
                details.performClick();
                assertSame(words.get(0),opened.get().words.get(0));
                linked.clearSelection();
                assertNull(linked.detailsSelection());
            }
        }
        System.out.println("Group details: 12 real Hindi holds across both widths/layouts; " + checks + " exact Arabic member actions; stale selection cleared.");
        int groups = 0, members = 0;
        for (int surah = 1; surah <= 2; surah++) for (int number = 1; number <= (surah==1?7:252); number++) {
            List<ReadingAlignment.Clause> clauses = store.clauses(surah,number);
            boolean hasGroup = clauses.stream().anyMatch(c->c.links.stream().anyMatch(l->l.firstWord<l.lastWord));
            if(!hasGroup)continue;
            Ayah ayah = ayah(surah,number);List<ContentStore.Word> body = words(ayah);
            body.removeIf(word->word.position<1);
            QuranText arabic = reader(ayah,body,(word,owner)->{},510);
            AtomicReference<LinkedAyahTranslation.DetailsSelection> opened = new AtomicReference<>();
            LinkedAyahTranslation linked = LinkedAyahTranslation.create(context,arabic,body,clauses,List.of(),new Appearance(),false,
                    (owner,word,fromArabic,hold)->owner.select(word,fromArabic,hold),opened::set);
            TextView details = (TextView)privateField(linked,"details");
            for(ReadingAlignment.Clause clause:clauses)for(ReadingAlignment.Link link:clause.links){
                if(link.firstWord==link.lastWord)continue;
                linked.select(body.get(link.firstWord-1),false,true);details.performClick();
                assertEquals(ayah.id+" full phrase width",link.lastWord-link.firstWord+1,opened.get().words.size());
                for(int position=link.firstWord;position<=link.lastWord;position++){
                    ContentStore.Word member=body.get(position-1);
                    assertSame(member,opened.get().words.get(position-link.firstWord));
                    members++;
                }
                groups++;
            }
            linked.clearSelection();
        }
        // The Para 2 reread split مِنْ حَيْثُ at 2:222 into two precise owners.
        // Retain the full group traversal and explicitly protect that split.
        ReadingAlignment.Clause split = expectedClause(store.clauses(2,222),18);
        ReadingAlignment.Link from = split.links.stream().filter(link -> link.firstWord == 18).findFirst().orElseThrow();
        ReadingAlignment.Link where = split.links.stream().filter(link -> link.firstWord == 19).findFirst().orElseThrow();
        assertEquals("2:222 min keeps its own postposition",18,from.lastWord);
        assertEquals("2:222 haythu keeps its own relative-place meaning",19,where.lastWord);
        // The fresh Para 2 review gives وَأَن and تَعْفُوا their own exact
        // links. Only the nominalized forgiving action shares the conjunction.
        ReadingAlignment.Clause forgiving = expectedClause(store.clauses(2,237),23);
        ReadingAlignment.Link andThat = forgiving.links.stream().filter(link -> link.firstWord == 23).findFirst().orElseThrow();
        ReadingAlignment.Link forgive = forgiving.links.stream().filter(link -> link.firstWord == 24).findFirst().orElseThrow();
        assertEquals("2:237 conjunction has its own exact Arabic identity",23,andThat.lastWord);
        assertEquals("2:237 forgiving verb has its own exact Arabic identity",24,forgive.lastWord);
        // The complete Para 1 reread also separates individually expressible
        // words. Keep traversing every remaining group and every member.
        assertEquals("All retained Para 1/2 tappable multiword groups are covered",118,groups);
        assertEquals("Every member of the retained Para 1/2 groups is covered",241,members);
        System.out.println("Complete Para 1/2 group-detail traversal: "+groups+" groups and "+members+" retained member identities.");
    }

    private static Context contextWithContentAssets() throws Exception {
        Context context = contextWithAssets();
        Path pack = Files.createTempFile("aaris-source-pack-", ".apk");
        try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(pack))) {
            for (String path : List.of("quran.sqlite","content-manifest.json")) {
                out.putNextEntry(new ZipEntry("assets/"+path));
                Files.copy(REPO.resolve("app/src/main/assets/"+path),out);
                out.closeEntry();
            }
        }
        Method add = android.content.res.AssetManager.class.getDeclaredMethod("addAssetPath",String.class);
        add.setAccessible(true);
        assertTrue((Integer)add.invoke(context.getAssets(),pack.toString()) > 0);
        pack.toFile().deleteOnExit();
        return context;
    }

    @Test public void reviewedHindiDetailsAndRecallShareAuthoredMeaningsAndScopedSources() throws Exception {
        try (ContentStore content = new ContentStore(contextWithContentAssets())) {
            int count = 0;
            Set<String> spans = new HashSet<>();
            for (int surah = 1; surah <= 2; surah++) for (int ayah = 1; ayah <= (surah==1?7:252); ayah++) {
                for (ContentStore.Word word : content.words("Q:"+surah+":"+ayah)) {
                    if (word.position < 1) continue;
                    assertTrue("Every reviewed individual word is available: "+word.id,word.hasGloss("hi"));
                    assertTrue("Authored meanings retain Aaris attribution: "+word.id,word.usesAuthoredHindi("hi"));
                    assertEquals("आसान हिंदी · Aaris",word.glossAttribution("hi"));
                    assertFalse(word.id,word.gloss("hi").contains("[["));
                    assertFalse(word.id,word.gloss("hi").contains("तुम शुक्र अदा को"));
                    for (ContentStore.SourceGlossSpan span : content.sourceGlossSpans(word,"hi")) {
                        assertTrue(span.firstWord < span.lastWord);
                        assertTrue(span.firstWord <= word.position && span.lastWord >= word.position);
                        assertFalse(span.arabic.isEmpty());assertFalse(span.gloss.isEmpty());
                        spans.add(word.ayahId+":"+span.firstWord+":"+span.lastWord);
                    }
                    count++;
                }
            }
            assertEquals(5101,count);
            // Edition 1.3.99 (e3e3aff) adds sixteen reviewed phrase scopes to
            // the existing twenty-seven; the joined source key at 2:181 is unchanged.
            assertEquals("43 reviewed Hindi source phrases and the joined 2:181 phrase",44,spans.size());
            ContentStore.Word negative = content.word("Q:2:190:W:11");
            ContentStore.Word verb = content.word("Q:2:190:W:12");
            assertEquals("नहीं",negative.gloss("hi"));
            assertEquals("पसंद करता",verb.gloss("hi"));
            assertNull("The full negative phrase is not an isolated-verb source gloss",verb.sourceGloss("hi"));
            ContentStore.SourceGlossSpan phrase = content.sourceGlossSpans(verb,"hi").get(0);
            assertEquals(11,phrase.firstWord);assertEquals(12,phrase.lastWord);
            assertEquals("नहीं पसंद करता",phrase.gloss);
            ContentStore.Word typo = content.word("Q:2:185:W:44");
            assertEquals("Source archive stays unchanged", "तुम शुक्र अदा को",typo.hi);
            assertEquals("Primary detail and Recall use reviewed Hindi", "शुक्र करो",typo.gloss("hi"));
            for (int position : new int[] {3,4}) {
                ContentStore.Word member = content.word("Q:2:181:W:"+position);
                assertTrue(member.hasGloss("hi"));assertFalse(member.hasGloss("en"));
                assertNull(member.sourceGloss("hi"));assertNull(member.sourceGloss("en"));
                for (String lang : List.of("hi","en","ur")) {
                    List<ContentStore.SourceGlossSpan> sources = content.sourceGlossSpans(member,lang);
                    assertEquals(1,sources.size());assertEquals(3,sources.get(0).firstWord);assertEquals(4,sources.get(0).lastWord);
                }
                assertTrue("A missing individual English gloss must not crash related-context lookup",content.related(member).isEmpty());
            }
            assertEquals("उसने उसे सुना",content.word("Q:2:181:W:5").gloss("hi"));
            System.out.println("Verified 5,101 authored Hindi word meanings, 44 explicitly scoped Hindi source phrases, source typo preservation, and 2:181 details without shifted identities.");
        }
    }

    @Test public void placeholdersAndPhraseScopedSourceCannotBecomeIndividualRecallAnswers() {
        for (String value : new String[] {null,"","  ","[[MISSING]]","  [[MISSING]]  "}) {
            try (MatrixCursor cursor = new MatrixCursor(WORD_COLUMNS)) {
                cursor.addRow(new Object[] {"Q:2:22:W:14","Q:2:22",14,0,1,"مِنَ","من",value,value,value,null,"source","SOURCE_ALIGNED"});
                cursor.moveToFirst();ContentStore.Word word = new ContentStore.Word(cursor);
                for (String lang : List.of("hi","en","ur")) {
                    assertFalse(word.hasGloss(lang));assertNull(word.sourceGloss(lang));
                    assertFalse(word.gloss(lang).contains("[[MISSING]]"));
                }
                assertEquals("इस शब्द का अलग हिंदी अर्थ अभी उपलब्ध नहीं है।",word.gloss("hi"));
            }
        }
        try (MatrixCursor cursor = new MatrixCursor(WORD_COLUMNS)) {
            cursor.addRow(new Object[] {"Q:2:181:W:3","Q:2:181",3,0,1,"بَعْدَ","بعد","after what","बाद इसके","بعد اس کے",null,"source","SOURCE_ALIGNED_PHRASE_TEXT_ONLY"});
            cursor.moveToFirst();ContentStore.Word word = new ContentStore.Word(cursor);
            for (String lang : List.of("hi","en","ur")) assertFalse(word.hasGloss(lang));
        }
    }

    private static int hindiFragmentStart(TextView view, String anchor, String fragment) {
        return hindiFragmentStart(view, anchor, fragment, anchor.indexOf(fragment));
    }

    private static int hindiFragmentStart(TextView view, String anchor, String fragment, int within) {
        String text = view.getText().toString();
        int first = text.indexOf(anchor);
        assertTrue("Independent focused Hindi anchor is present: " + anchor, first >= 0);
        assertEquals("Independent focused Hindi anchor is unique", -1, text.indexOf(anchor, first + 1));
        assertTrue("Focused fragment is at its exact literal anchor offset",
                within >= 0 && anchor.startsWith(fragment, within));
        return first + within;
    }

    private static void assertHindiFragment(LinkedAyahTranslation linked, TextView view,
            String anchor, String fragment) throws Exception {
        int start = hindiFragmentStart(view, anchor, fragment);
        Set<Integer> expected = new HashSet<>();
        addMeaningCharacters(expected, view.getText().toString(), start, start + fragment.length());
        assertEquals("Only " + fragment + " is selected", expected, selectedHindiCharacters(linked));
    }

    private static void touchHindiFragment(TextView view, String anchor, String fragment, boolean hold) {
        touchHindiFragment(view, anchor, fragment, hold, 510);
    }

    private static void touchHindiFragment(TextView view, String anchor, String fragment, boolean hold, int readerWidth) {
        touchHindiFragmentAt(view, anchor, fragment, anchor.indexOf(fragment), hold, readerWidth);
    }

    private static void touchHindiFragmentAt(TextView view, String anchor, String fragment,
            int within, boolean hold, int readerWidth) {
        int start = hindiFragmentStart(view, anchor, fragment, within), end = start + fragment.length();
        int width = MeasureSpec.makeMeasureSpec(readerWidth, MeasureSpec.EXACTLY);
        view.measure(width, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
        view.layout(0, 0, view.getMeasuredWidth(), view.getMeasuredHeight());
        Layout layout = view.getLayout();
        int line = layout.getLineForOffset(start);
        assertEquals("The focused Hindi fragment stays on one visible line", line, layout.getLineForOffset(end - 1));
        float right = layout.getLineForOffset(end) == line ? layout.getPrimaryHorizontal(end) : layout.getLineRight(line);
        float left = layout.getPrimaryHorizontal(start);
        assertTrue("The focused Hindi fragment has visible width", right > left);
        float x = (left + right) / 2f + view.getTotalPaddingLeft();
        float y = (layout.getLineTop(line) + layout.getLineBottom(line)) / 2f + view.getTotalPaddingTop();
        long time = SystemClock.uptimeMillis();
        MotionEvent down = MotionEvent.obtain(time, time, MotionEvent.ACTION_DOWN, x, y, 0);
        view.dispatchTouchEvent(down);
        down.recycle();
        if (hold) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(
                    java.time.Duration.ofMillis(android.view.ViewConfiguration.getLongPressTimeout()
                            + android.view.ViewConfiguration.getTapTimeout() + 25L));
        }
        MotionEvent up = MotionEvent.obtain(time, hold ? SystemClock.uptimeMillis() : time + 35,
                MotionEvent.ACTION_UP, x, y, 0);
        view.dispatchTouchEvent(up);
        up.recycle();
    }

    @Test public void juzThreeAdjacentHindiPartsAndHoldKeepExactTargets() throws Exception {
        Context context = contextWithAssets();
        EasyHindiStore store = new EasyHindiStore(context);
        Appearance theme = new Appearance();
        theme.reducedEffects = true;
        Ayah ayah = ayah(3, 13);
        List<ContentStore.Word> words = words(ayah);
        QuranText arabic = reader(ayah, words, (word, owner) -> fail("Unexpected fallback " + word.id), 510);
        LinkedAyahTranslation linked = LinkedAyahTranslation.create(context, arabic, words,
                store.clauses(3, 13), List.of(), theme, false,
                (owner, word, fromArabic, hold) -> owner.select(word, fromArabic, hold),
                word -> fail("Unexpected details " + word.words.get(0).id));
        assertNotNull(linked);
        TextView hindi = (TextView) privateField(linked, "translation");
        String anchor = "बेशक इसमें देखने";
        // The Hindi compound इसमें reverses the Arabic order: 25 = فِى, 26 = ذَٰلِكَ.
        // These expectations come from the literal sentence and Arabic, not span owner arrays.
        for (boolean expanded : new boolean[] {false, true}) {
            linked.clearSelection();
            if (expanded) linked.select(words.get(18), true, false);
            touchHindiFragment(hindi, anchor, "में", false);
            ContentStore.Word selected = (ContentStore.Word) privateField(linked, "selectedWord");
            assertNotNull("में selects a word", selected);
            assertEquals("में stays on its own Arabic word; expanded=" + expanded, "Q:3:13:W:25", selected.id);
            assertHindiFragment(linked, hindi, anchor, "में");
            touchHindiFragment(hindi, anchor, "इस", false);
            selected = (ContentStore.Word) privateField(linked, "selectedWord");
            assertNotNull("इस selects a word", selected);
            assertEquals("इस stays on its own adjacent Arabic word; expanded=" + expanded, "Q:3:13:W:26", selected.id);
            assertHindiFragment(linked, hindi, anchor, "इस");
            touchHindiFragment(hindi, "इसमें देखने", " ", false);
            assertSame("Adjacent whitespace must not select either neighbor", selected, privateField(linked, "selectedWord"));

            linked.clearSelection();
            touchHindiFragment(hindi, "इसमें देखने", " ", false);
            assertNull("Whitespace from a clear selection remains unselected", privateField(linked, "selectedWord"));
            if (expanded) linked.select(words.get(18), true, false);
            touchHindiFragment(hindi, anchor, "में", true);
            selected = (ContentStore.Word) privateField(linked, "selectedWord");
            assertNotNull("Holding में selects a word", selected);
            assertEquals("Holding में keeps the exact word; expanded=" + expanded, "Q:3:13:W:25", selected.id);
            assertEquals("Holding shows details", true, detailsVisible(linked));
            assertEquals("Holding exposes the details action", TextView.VISIBLE,
                    ((TextView) privateField(linked, "details")).getVisibility());
            assertHindiFragment(linked, hindi, anchor, "में");
        }
        linked.clearSelection();
    }

    @Test public void reviewedJuzThreeLiteralTargetsKeepCompleteContext() throws Exception {
        // Two cross-reviewers wrote these literal expectations from Arabic and the
        // original Hindi prose, before checking the final mappings. Every changed
        // significant-character selection and retained donor controls are included.
        for (int width : new int[] {360, 510}) verifyLiteralPhrases(List.of(
                o(2,256,21,p("जो टूट नहीं सकता","जो")),
                o(2,259,41,p("वे नहीं बदली हैं","नहीं")),
                o(2,259,42,p("वे नहीं बदली हैं","वे"),p("वे नहीं बदली हैं","बदली हैं")),
                o(2,265,23,p("तो हल्की फुहार ही काफ़ी है","तो हल्की फुहार ही काफ़ी है")),
                o(2,266,14,p("उसमें उसके लिए हर तरह के फलों में से कुछ हो","उसके लिए"),p("उसमें उसके लिए हर तरह के फलों में से कुछ हो","हो")),
                o(2,266,16,p("हर तरह के फलों में से कुछ हो","में से"),p("हर तरह के फलों में से कुछ हो","कुछ")),
                o(2,270,2,p("और जो भी कुछ ख़र्च तुम करो","ख़र्च"),p("और जो भी कुछ ख़र्च तुम करो","तुम"),p("और जो भी कुछ ख़र्च तुम करो","करो")),
                o(2,270,6,p("और जो भी कुछ ख़र्च तुम करो","तुम"),p("या कोई मन्नत मानो","मन्नत मानो")),
                o(2,270,7,p("या कोई मन्नत मानो","कोई")),
                o(2,270,8,p("या कोई मन्नत मानो","मन्नत")),
                o(2,271,7,p("और अगर उन्हें छिपाओ","उन्हें छिपाओ")),
                o(2,271,8,p("और अगर उन्हें छिपाओ","उन्हें"),p("और ज़रूरतमंदों को दो","और"),p("को दो","दो")),
                o(2,272,14,p("और तुम सिर्फ़ अल्लाह की ख़ुशी पाने के लिए ख़र्च करते हो","और"),p("और तुम सिर्फ़ अल्लाह की ख़ुशी पाने के लिए ख़र्च करते हो","सिर्फ़")),
                o(2,275,10,p("जिसे शैतान अपने छूने से पागल कर दे","जिसे"),p("जिसे शैतान अपने छूने से पागल कर दे","पागल कर दे")),
                o(2,275,26,p("तो जिसके रब की ओर से सीख","तो जिसके")),
                o(2,275,30,p("तो जिसके रब की ओर से सीख","जिसके रब")),
                o(2,282,26,p("और जिस पर क़र्ज़ है, वह बोलकर लिखवाए","जिस पर")),
                o(2,282,38,p("फिर अगर जिस पर क़र्ज़ है, वह कम समझ वाला","जिस पर")),
                o(2,282,52,p("और अपने मर्दों में से दो गवाह बना लो","और"),p("और अपने मर्दों में से दो गवाह बना लो","गवाह बना लो")),
                o(2,282,53,p("और अपने मर्दों में से दो गवाह बना लो","दो गवाह")),
                o(2,282,70,p("तो उनमें से एक दूसरी को याद दिला दे","उनमें से एक")),
                o(2,282,71,p("तो उनमें से एक दूसरी को याद दिला दे","दूसरी को")),
                o(2,284,14,p("अपने मन में जो है उसे ज़ाहिर करो या छिपाओ","उसे"),p("अपने मन में जो है उसे ज़ाहिर करो या छिपाओ","छिपाओ")),
                o(2,286,5,p("उसकी ताक़त से बढ़कर","से बढ़कर")),
                o(2,286,6,p("उसकी ताक़त से बढ़कर","उसकी ताक़त")),
                o(2,286,38,p("जिसके लिए हममें ताक़त नहीं","जिसके लिए")),
                o(2,286,40,p("और हमारी ग़लतियाँ माफ़ कर दे","हमारी ग़लतियाँ")),
                o(3,5,2,p("अल्लाह से ज़मीन","अल्लाह")),
                o(3,5,5,p("अल्लाह से ज़मीन","अल्लाह से")),
                o(3,7,15,p("तो जिनके दिलों में टेढ़ापन","जिनके")),
                o(3,7,17,p("तो जिनके दिलों में टेढ़ापन","जिनके दिलों")),
                o(3,7,23,p("उनका मक़सद उलझन फैलाना","उनका मक़सद")),
                o(3,7,25,p("उनका मक़सद उलझन फैलाना और उनका मतलब निकालना होता है","मक़सद"),p("उनका मक़सद उलझन फैलाना और उनका मतलब निकालना होता है","और"),p("उनका मक़सद उलझन फैलाना और उनका मतलब निकालना होता है","होता है")),
                o(3,8,9,p("अपनी ओर से हमें रहमत दे","हमें")),
                o(3,8,10,p("अपनी ओर से हमें रहमत दे","से")),
                o(3,8,11,p("अपनी ओर से हमें रहमत दे","अपनी ओर")),
                o(3,13,5,p("उन दो दलों में एक निशानी थी","में")),
                o(3,13,10,p("अल्लाह की राह में लड़ रहा था","में")),
                o(3,13,25,p("बेशक इसमें देखने-समझने वालों के लिए बड़ी सीख है","में")),
                o(3,13,26,p("बेशक इसमें देखने-समझने वालों के लिए बड़ी सीख है","इस")),
                o(3,19,6,p("और जिन्हें किताब दी गई","और"),p("आ जाने के बाद ही आपस की","ही")),
                o(3,19,11,p("आ जाने के बाद ही आपस की","ही")),
                o(3,22,2,p("यही लोग हैं जिनके काम दुनिया","जिनके")),
                o(3,22,4,p("यही लोग हैं जिनके काम दुनिया","जिनके काम")),
                o(3,24,13,p("और जो झूठ वे गढ़ते रहे","जो"),p("उनके दीन के बारे में उसी ने उन्हें धोखे में डाल दिया","उसी ने")),
                o(3,24,14,p("जो झूठ वे गढ़ते रहे","वे"),p("जो झूठ वे गढ़ते रहे","रहे")),
                o(3,24,15,p("जो झूठ वे गढ़ते रहे","झूठ"),p("जो झूठ वे गढ़ते रहे","वे गढ़ते रहे")),
                o(3,29,8,p("जो है उसे छिपाओ या ज़ाहिर करो","उसे"),p("जो है उसे छिपाओ या ज़ाहिर करो","ज़ाहिर करो")),
                o(3,29,9,p("अल्लाह उसे जानता है","उसे जानता है")),
                o(3,30,15,p("वह चाहेगा कि काश उसके","काश")),
                o(3,30,16,p("वह चाहेगा कि काश उसके","कि")),
                o(3,30,17,p("उसके और उस बुराई के बीच","उसके"),p("उसके और उस बुराई के बीच","बीच")),
                o(3,30,18,p("उसके और उस बुराई के बीच","और उस बुराई के बीच")),
                o(3,30,19,p("बहुत लंबी दूरी होती","दूरी होती")),
                o(3,30,20,p("बहुत लंबी दूरी होती","बहुत लंबी")),
                o(3,38,8,p("अपनी ओर से मुझे अच्छी औलाद दे","मुझे")),
                o(3,38,9,p("अपनी ओर से मुझे अच्छी औलाद दे","से")),
                o(3,38,10,p("अपनी ओर से मुझे अच्छी औलाद दे","अपनी ओर")),
                o(3,55,27,p("तब मैं तुम्हारे बीच उन बातों का फ़ैसला करूँगा","उन बातों का"),p("जिन पर तुम अलग-अलग राय रखते थे","जिन")),
                o(3,55,29,p("जिन पर तुम अलग-अलग राय रखते थे","जिन पर")),
                o(3,56,4,p("मैं उन्हें दुनिया और आख़िरत में सख़्त सज़ा दूँगा","मैं उन्हें"),p("मैं उन्हें दुनिया और आख़िरत में सख़्त सज़ा दूँगा","सज़ा दूँगा")),
                o(3,56,5,p("सख़्त सज़ा दूँगा","सज़ा")),
                o(3,64,8,p("जो हमारे और तुम्हारे बीच बराबर है","जो हमारे"),p("जो हमारे और तुम्हारे बीच बराबर है","बीच")),
                o(3,64,9,p("जो हमारे और तुम्हारे बीच बराबर है","और तुम्हारे बीच")),
                o(3,91,15,p("भले ही उसे देकर वह अपनी रिहाई चाहे","देकर वह अपनी रिहाई चाहे")),
                o(3,91,16,p("भले ही उसे देकर वह अपनी रिहाई चाहे","उसे देकर"))
        ), width);
    }

    @Test public void productionTapsForEveryJuzThreeWord() throws Exception {
        verifyTraversal(2, 253, 3, 92, 126, 2622, 4, 510, true);
        verifyTraversal(2, 253, 3, 92, 126, 2622, 4, 360, true);
    }

    @Test public void paraThreeLinksEveryHindiWordAndCaseMarker() throws Exception {
        EasyHindiStore store = new EasyHindiStore(contextWithAssets());
        assertTrue("Shipped Hindi manifest opens", store.available());
        Pattern lexical = Pattern.compile("[\\p{L}\\p{M}\\p{N}]");
        int ayahs = 0;
        for (int[] range : new int[][] {{2, 253, 286}, {3, 1, 92}}) {
            for (int number = range[1]; number <= range[2]; number++) {
                List<ReadingAlignment.Clause> clauses = store.clauses(range[0], number);
                assertFalse("Para 3 ayah has clauses", clauses.isEmpty());
                for (ReadingAlignment.Clause clause : clauses) {
                    for (ReadingAlignment.Segment segment : clause.hindi) {
                        if (segment.link == null) {
                            assertFalse("Unlinked Hindi word in " + range[0] + ":" + number + ": " + segment.text,
                                    lexical.matcher(segment.text).find());
                        }
                    }
                }
                ayahs++;
            }
        }
        assertEquals("All Para 3 ayahs checked", 126, ayahs);
    }

    @Test public void paraThreeDeepReviewLiteralSelectionsStayExactAtBothWidths() throws Exception {
        verifyReviewedLiteralTargets("juz-03-deep-review-2026-12-07", 3, 3);
    }

    @Test public void paraThreeDeepReviewIndependentReverseTargetsAtBothWidths() throws Exception {
        verifyReviewedReverseTargets("juz-03-deep-review-2026-12-07", 3, 3);
    }

    @Test public void paraThreeDeepReviewIndividualBaseMeaningsStayVisible() throws Exception {
        verifyReviewedWordMeanings("juz-03-deep-review-2026-12-07", 3, 3, "base-cases.json");
    }

    @Test public void paraThreeDeepReviewContextAndGrammarNotesStayVisible() throws Exception {
        verifyReviewedWordMeanings("juz-03-deep-review-2026-12-07", 3, 3);
    }

    private static final String PARA_3_FRESH_REREAD = "juz-03-fresh-reread-2026-12-10";

    @Test public void paraThreeFreshLiteralSelectionsAtBothWidths() throws Exception {
        verifyReviewedLiteralTargets(PARA_3_FRESH_REREAD, 3, 3, "literal-cases.json");
    }

    @Test public void paraThreeFreshReverseTargetsAtBothWidthsAndLayouts() throws Exception {
        verifyReviewedReverseTargets(PARA_3_FRESH_REREAD, 3, 3, "reverse-cases.json");
    }

    @Test public void paraThreeFreshWordCardsAtBothWidths() throws Exception {
        verifyReviewedWordMeanings(PARA_3_FRESH_REREAD, 3, 3, "card-cases.json");
    }

    @Test public void paraThreeFreshClausesKeepCompleteSentences() throws Exception {
        JSONArray cases = reviewedCases(PARA_3_FRESH_REREAD, "clause-cases.json");
        assertTrue("Independent Para 3 clause expectations are present", cases.length() > 0);
        Context context = contextWithAssets();
        EasyHindiStore store = new EasyHindiStore(context);
        assertTrue("Shipped Hindi assets are available", store.available());
        Appearance theme = new Appearance();
        theme.reducedEffects = true;
        int boundaryTaps = 0;
        for (int width : new int[] {360, 510}) for (int i = 0; i < cases.length(); i++) {
            JSONObject oracle = cases.getJSONObject(i);
            String[] ref = oracle.getString("ref").split(":");
            int surah = Integer.parseInt(ref[0]), number = Integer.parseInt(ref[1]);
            assertTrue("The reviewed complete clause is inside Para 3", inTanzilJuzRange(3, 3, surah, number));
            int firstPosition = oracle.getInt("first"), lastPosition = oracle.getInt("last");
            Ayah ayah = ayah(surah, number);
            List<ContentStore.Word> words = words(ayah);
            List<ReadingAlignment.Clause> clauses = store.clauses(surah, number);
            List<ReadingAlignment.Clause> matches = clauses.stream().filter(clause ->
                    clause.links.get(0).firstWord == firstPosition
                            && clause.links.get(clause.links.size() - 1).lastWord == lastPosition).toList();
            assertEquals("The independent clause range exists exactly once " + ayah.id, 1, matches.size());
            ReadingAlignment.Clause reviewed = matches.get(0);
            String expectedHindi = oracle.getString("hindi");
            assertEquals("The complete clause retains the independently reviewed Hindi " + ayah.id,
                    expectedHindi, reviewed.hindi.stream().map(segment -> segment.text)
                            .collect(java.util.stream.Collectors.joining()));
            if (oracle.has("noteContains")) assertTrue("The clause keeps its specific explanation " + ayah.id,
                    reviewed.note.contains(oracle.getString("noteContains")));
            QuranText arabic = reader(ayah, words, (word, owner) -> fail("Unexpected source fallback"), width);
            LinkedAyahTranslation linked = LinkedAyahTranslation.create(context, arabic, words,
                    clauses, List.of(), theme, false,
                    (owner, word, fromArabic, hold) -> owner.select(word, fromArabic, hold),
                    details -> fail("Unexpected details action"));
            assertNotNull(ayah.id, linked);
            TextView hindi = (TextView) privateField(linked, "translation");
            assertEquals("The collapsed reader retains the complete paragraph " + ayah.id,
                    store.text(ayah.id), hindi.getText().toString());
            List<String> paragraphs = clauses.stream().map(clause -> clause.hindi.stream()
                    .map(segment -> segment.text).collect(java.util.stream.Collectors.joining())).toList();
            ContentStore.Word first = words.stream().filter(word -> word.id.contains(":W:")
                    && word.position == firstPosition).findFirst().orElseThrow();
            ContentStore.Word last = words.stream().filter(word -> word.id.contains(":W:")
                    && word.position == lastPosition).findFirst().orElseThrow();
            for (ContentStore.Word word : List.of(first, last))
                for (boolean expandedStart : new boolean[] {false, true}) {
                    linked.clearSelection();
                    if (expandedStart) assertTrue("Start from a different selected word",
                            linked.select(words.get((words.indexOf(word) + 1) % words.size()), true, false));
                    Layout layout = arabic.getLayout();
                    int wordStart = start(ayah, word), line = layout.getLineForOffset(wordStart);
                    RectF bounds = new RectF();
                    assertTrue(new RoundedTextHighlight(context).boundsForLine(layout, wordStart,
                            Math.min(end(ayah, word), layout.getLineVisibleEnd(line)), line, bounds));
                    assertTrue("Reviewed clause boundary tap " + word.id, tap(arabic, line, bounds.centerX()));
                    assertSame("Only the touched Arabic word is selected", word, privateField(linked, "selectedWord"));
                    assertArabicUnderlinedWords(arabic, List.of(word));
                    assertEquals("Clause paint starts at the independent boundary",
                            start(ayah, first), privateField(arabic, "clauseStart"));
                    assertEquals("Clause paint ends at the independent boundary",
                            end(ayah, last), privateField(arabic, "clauseEnd"));
                    assertEquals("Expanded layout preserves every clause in order",
                            String.join("\n\n", paragraphs), hindi.getText().toString());
                    TextView note = (TextView) privateField(linked, "note");
                    assertEquals("The complete clause explanation is visible", TextView.VISIBLE, note.getVisibility());
                    assertTrue("The complete reviewed clause note remains visible " + word.id,
                            note.getText().toString().contains(reviewed.note.trim()));
                    boundaryTaps++;
                }
            linked.clearSelection();
        }
        assertEquals("All reviewed clauses, both boundaries, starting layouts and widths", cases.length() * 8, boundaryTaps);
        System.out.println("Para 3 fresh clauses: " + boundaryTaps + " exact native boundary taps");
    }

    @Test public void paraThreePublishedCardsMatchActualAndroidRuntime() throws Exception {
        EasyHindiStore store = new EasyHindiStore(contextWithAssets());
        assertTrue(store.available());
        Set<String> seen = new HashSet<>();
        int ayahs = 0;
        for (int surah : new int[] {2, 3}) {
            JSONArray rows = new JSONArray(Files.readString(REPO.resolve(
                    String.format(java.util.Locale.ROOT, "data/easy-hindi/%03d.json", surah))));
            for (int index = 0; index < rows.length(); index++) {
                int number = index + 1;
                if (surah == 2 && number < 253 || surah == 3 && number > 92) continue;
                JSONObject row = rows.getJSONObject(index);
                String ref = surah + ":" + number;
                assertEquals("Reviewed ayahs retain their canonical identity", ref, row.getString("ref"));
                assertEquals("Reviewed paragraph reaches the Android reader " + ref,
                        row.getString("fullAyahEasy"), store.text("Q:" + ref));
                JSONArray clauses = row.getJSONArray("clauses");
                for (int c = 0; c < clauses.length(); c++) {
                    JSONArray tokens = clauses.getJSONObject(c).getJSONArray("arTokens");
                    for (int t = 0; t < tokens.length(); t++) {
                        JSONObject expected = tokens.getJSONObject(t);
                        int position = Integer.parseInt(expected.getString("id").substring(1));
                        String id = "Q:" + ref + ":W:" + position;
                        assertTrue("Each reviewed card appears once " + id, seen.add(id));
                        ReadingAlignment.WordMeaning actual = store.wordMeaning(id, "Q:" + ref, position);
                        assertNotNull("Every word exposes its own Android-loaded card " + id, actual);
                        assertEquals("Reviewed base meaning " + id, expected.getString("baseMeaning"), actual.baseMeaning);
                        assertEquals("Reviewed contextual meaning " + id, expected.getString("contextMeaning"), actual.contextMeaning);
                        assertEquals("Reviewed teaching note " + id, expected.getString("teacherNote"), actual.teacherNote);
                    }
                }
                ayahs++;
            }
        }
        assertEquals("Every Para 3 ayah is checked", 126, ayahs);
        assertEquals("Every Para 3 word card is checked", 2622, seen.size());
    }

    @Test public void juzFourHindiBoundaryTapsAndHoldKeepExactTargets() throws Exception {
        Context context = contextWithAssets();
        EasyHindiStore store = new EasyHindiStore(context);
        Appearance theme = new Appearance();
        theme.reducedEffects = true;
        Ayah ayah = ayah(3, 101);
        List<ContentStore.Word> words = words(ayah);
        for (int width : new int[] {510, 360}) {
            QuranText arabic = reader(ayah, words, (word, owner) -> fail("Unexpected fallback " + word.id), width);
            LinkedAyahTranslation linked = LinkedAyahTranslation.create(context, arabic, words,
                    store.clauses(3, 101), List.of(), theme, false,
                    (owner, word, fromArabic, hold) -> owner.select(word, fromArabic, hold),
                    word -> fail("Unexpected details " + word.words.get(0).id));
            assertNotNull(linked);
            TextView hindi = (TextView) privateField(linked, "translation");
            String anchor = "तो उसे सचमुच";
            for (boolean expanded : new boolean[] {false, true}) {
                linked.clearSelection();
                if (expanded) linked.select(words.get(10), true, false);
                touchHindiFragment(hindi, anchor, "तो", false, width);
                ContentStore.Word selected = (ContentStore.Word) privateField(linked, "selectedWord");
                assertNotNull("तो selects its Arabic particle", selected);
                assertEquals("तो selects فَقَدْ at " + width + "; expanded=" + expanded,
                        "Q:3:101:W:13", selected.id);
                Set<Integer> expected = new HashSet<>();
                for (String fragment : new String[] {"तो", "सचमुच"}) {
                    int start = hindiFragmentStart(hindi, anchor, fragment);
                    addMeaningCharacters(expected, hindi.getText().toString(), start, start + fragment.length());
                }
                assertEquals("The emphatic particle selects both तो and सचमुच", expected, selectedHindiCharacters(linked));
                touchHindiFragment(hindi, anchor, "उसे", false, width);
                selected = (ContentStore.Word) privateField(linked, "selectedWord");
                assertNotNull(selected);
                assertEquals("The neighboring correlative keeps its primary owner", "Q:3:101:W:10", selected.id);
                touchHindiFragment(hindi, anchor, " ", false, width);
                assertSame("Whitespace keeps the previous selection", selected, privateField(linked, "selectedWord"));
                linked.clearSelection();
                touchHindiFragment(hindi, anchor, " ", false, width);
                assertNull("Whitespace alone selects nothing", privateField(linked, "selectedWord"));
                if (expanded) linked.select(words.get(10), true, false);
                touchHindiFragment(hindi, anchor, "तो", true, width);
                selected = (ContentStore.Word) privateField(linked, "selectedWord");
                assertNotNull(selected);
                assertEquals("Holding तो keeps the exact Arabic particle", "Q:3:101:W:13", selected.id);
                assertEquals("Holding shows details", true, detailsVisible(linked));
                assertEquals(TextView.VISIBLE, ((TextView) privateField(linked, "details")).getVisibility());
                assertEquals(expected, selectedHindiCharacters(linked));
            }
            linked.clearSelection();
        }
    }

    @Test public void reviewedJuzFourLiteralTargetsKeepCompleteContext() throws Exception {
        // Independently authored from the Arabic and existing Hindi by the three
        // segment reviewers, then cross-reviewed; not derived from link arrays.
        var authored = reviewedCases("juz-04-focused-audit-2026-12-05", "literal-cases.json");
        List<PhraseOracle> cases = new ArrayList<>();
        for (int i = 0; i < authored.length(); i++) {
            JSONObject value = authored.getJSONObject(i);
            var pieces = value.getJSONArray("pieces");
            List<ExpectedPiece> expected = new ArrayList<>();
            for (int j = 0; j < pieces.length(); j++) {
                JSONObject piece = pieces.getJSONObject(j);
                expected.add(p(piece.getString("anchor"), piece.getString("text")));
            }
            cases.add(new PhraseOracle(value.getInt("surah"), value.getInt("ayah"),
                    value.getInt("word"), expected));
        }
        assertEquals("Recorded independent Para 4 examples", 85, cases.size());
        for (int width : new int[] {360, 510}) verifyLiteralPhrases(cases, width);
    }

    @Test public void juzFourReviewedBaseMeaningsStayVisibleOnTheirExactWords() throws Exception {
        record MeaningCase(int surah, int ayah, int position, String base, String phrase, String note) {}
        // Literal reviewed expectations distinguish individual meanings from valid
        // Hindi idioms and shared phrase renderings.
        List<MeaningCase> cases = List.of(
                new MeaningCase(3,101,3,"जबकि तुम","जबकि तुम्हें","एक ही तुम्हें में दोनों का व्यक्ति-संबंध"),
                new MeaningCase(3,151,8,"उन्होंने साझीदार बनाया","उन्होंने साझीदार बनाया","केवल पूजा की बाहरी क्रिया का नाम नहीं"),
                new MeaningCase(3,159,1,"तो … के कारण","तो … से","अल्लाह की रहमत के कारण नरमी मिली"),
                new MeaningCase(3,180,24,"विरासत","सब कुछ आख़िर","इस शब्द का मूल अर्थ विरासत है"),
                new MeaningCase(3,195,2,"उनके लिए / उन्हें","उनकी","لَهُمْ का अर्थ उनके लिए या उन्हें है"),
                new MeaningCase(4,4,11,"अपने मन से / अपनी रज़ामंदी से","अपनी ख़ुशी से","मन की अपनी रज़ामंदी"),
                new MeaningCase(4,5,2,"तुम दो / हवाले करो","हवाले करो","मत अलग अरबी शब्द से आता है"),
                new MeaningCase(4,12,53,"जिसका माल विरासत में मिले","विरासत हो","मरने वाले का माल विरासत में मिले"),
                new MeaningCase(4,16,9,"उन दोनों से","उनका","यह दोनों की ओर इशारा करता है"),
                new MeaningCase(4,23,31,"तुम हो","था","तुमने में दोनों क्रियाओं का तुम साझा है"),
                new MeaningCase(4,23,32,"तुमने प्रवेश किया","तुमने पति-पत्नी का संबंध बनाया","बीवी से अंतरंग शारीरिक संबंध बनाने का मुहावरा"));
        Context context = contextWithAssets();
        EasyHindiStore store = new EasyHindiStore(context);
        assertTrue(store.available());
        Appearance theme = new Appearance();
        theme.reducedEffects = true;
        for (MeaningCase oracle : cases) {
            Ayah ayah = ayah(oracle.surah, oracle.ayah);
            List<ContentStore.Word> words = words(ayah);
            ContentStore.Word word = words.stream().filter(w -> w.position == oracle.position && w.id.contains(":W:")).findFirst().orElseThrow();
            QuranText view = reader(ayah, words, (w, owner) -> fail("Unexpected fallback " + w.id), 510);
            LinkedAyahTranslation linked = LinkedAyahTranslation.create(context, view, words,
                    store.clauses(oracle.surah, oracle.ayah), List.of(), theme, false,
                    (owner, w, fromArabic, hold) -> owner.select(w, fromArabic, hold),
                    w -> fail("Unexpected details " + w.words.get(0).id));
            assertNotNull(word.id, linked);
            Layout layout = view.getLayout();
            int first = start(ayah, word), line = layout.getLineForOffset(first);
            int last = Math.min(end(ayah, word), layout.getLineVisibleEnd(line));
            RectF bounds = new RectF();
            assertTrue(new RoundedTextHighlight(context).boundsForLine(layout, first, last, line, bounds));
            assertTrue(word.id, tap(view, line, bounds.centerX()));
            assertEquals("Exact tapped Arabic member", word.id,
                    ((ContentStore.Word) privateField(linked, "selectedWord")).id);
            TextView note = (TextView) privateField(linked, "note");
            assertEquals(word.id, TextView.VISIBLE, note.getVisibility());
            String visible = note.getText().toString();
            ReadingAlignment.Clause clause = expectedClause(store.clauses(oracle.surah, oracle.ayah), oracle.position);
            ReadingAlignment.WordMeaning member = clause.wordMeanings.get(oracle.position);
            ReadingAlignment.Link link = clause.links.stream().filter(value -> value.firstWord <= oracle.position
                    && value.lastWord >= oracle.position).findFirst().orElseThrow();
            assertEquals("The tapped word retains its reviewed base " + word.id,
                    oracle.base, member == null ? link.baseMeaning : member.baseMeaning);
            if (!oracle.base.equals(oracle.phrase)) {
                assertTrue(word.id + " must show its distinct reviewed base; actual=" + visible,
                        visible.lines().anyMatch(value -> value.equals("आम अर्थ: " + oracle.base)));
            }
            assertTrue(word.id + " must explain the reviewed context; actual=" + visible, visible.contains(oracle.note));
            String gloss = ((TextView) privateField(linked, "gloss")).getText().toString();
            assertTrue(word.id + " must show its reviewed context/sentence meaning; actual=" + gloss, gloss.endsWith(oracle.phrase));
            linked.clearSelection();
        }
        System.out.println("Independent Para 4 base and context examples checked: " + cases.size());
    }

    @Test public void productionTapsForEveryJuzFourWord() throws Exception {
        verifyTraversal(3, 93, 4, 23, 131, 2506, 4, 510, true);
        verifyTraversal(3, 93, 4, 23, 131, 2506, 4, 360, true);
    }


    private static final String PARA_4_FRESH_REREAD = "juz-04-fresh-reread-2026-12-10";

    @Test public void paraFourFreshLiteralSelectionsAtBothWidths() throws Exception {
        verifyReviewedLiteralTargets(PARA_4_FRESH_REREAD, 4, 4, "native-literal-cases.json");
    }

    @Test public void paraFourFreshReverseTargetsAtBothWidthsAndLayouts() throws Exception {
        verifyReviewedReverseTargets(PARA_4_FRESH_REREAD, 4, 4, "native-reverse-cases.json");
    }

    @Test public void paraFourFreshWordCardsAtBothWidths() throws Exception {
        verifyReviewedWordMeanings(PARA_4_FRESH_REREAD, 4, 4, "native-card-cases.json");
    }

    @Test public void paraFourFreshClausesKeepCompleteSentences() throws Exception {
        JSONArray cases = reviewedCases(PARA_4_FRESH_REREAD, "native-clause-cases.json");
        assertTrue("Independent Para 4 clause expectations are present", cases.length() > 0);
        Context context = contextWithAssets();
        EasyHindiStore store = new EasyHindiStore(context);
        assertTrue("Shipped Hindi assets are available", store.available());
        Appearance theme = new Appearance();
        theme.reducedEffects = true;
        int boundaryTaps = 0;
        for (int width : new int[] {360, 510}) for (int i = 0; i < cases.length(); i++) {
            JSONObject oracle = cases.getJSONObject(i);
            String[] ref = oracle.getString("ref").split(":");
            int surah = Integer.parseInt(ref[0]), number = Integer.parseInt(ref[1]);
            assertTrue("The reviewed complete clause is inside Para 4", inTanzilJuzRange(4, 4, surah, number));
            int firstPosition = oracle.getInt("startWord"), lastPosition = oracle.getInt("endWord");
            Ayah ayah = ayah(surah, number);
            List<ContentStore.Word> words = words(ayah);
            List<ReadingAlignment.Clause> clauses = store.clauses(surah, number);
            List<ReadingAlignment.Clause> matches = clauses.stream().filter(clause ->
                    clause.links.get(0).firstWord == firstPosition
                            && clause.links.get(clause.links.size() - 1).lastWord == lastPosition).toList();
            assertEquals("The independent clause range exists exactly once " + ayah.id, 1, matches.size());
            ReadingAlignment.Clause reviewed = matches.get(0);
            String expectedHindi = oracle.getString("hindi");
            assertEquals("The complete clause retains the independently reviewed Hindi " + ayah.id,
                    expectedHindi, reviewed.hindi.stream().map(segment -> segment.text)
                            .collect(java.util.stream.Collectors.joining()));
            if (oracle.has("noteContains")) assertTrue("The clause keeps its specific explanation " + ayah.id,
                    reviewed.note.contains(oracle.getString("noteContains")));
            QuranText arabic = reader(ayah, words, (word, owner) -> fail("Unexpected source fallback"), width);
            LinkedAyahTranslation linked = LinkedAyahTranslation.create(context, arabic, words,
                    clauses, List.of(), theme, false,
                    (owner, word, fromArabic, hold) -> owner.select(word, fromArabic, hold),
                    details -> fail("Unexpected details action"));
            assertNotNull(ayah.id, linked);
            TextView hindi = (TextView) privateField(linked, "translation");
            assertEquals("The collapsed reader retains the complete paragraph " + ayah.id,
                    store.text(ayah.id), hindi.getText().toString());
            List<String> paragraphs = clauses.stream().map(clause -> clause.hindi.stream()
                    .map(segment -> segment.text).collect(java.util.stream.Collectors.joining())).toList();
            ContentStore.Word first = words.stream().filter(word -> word.id.contains(":W:")
                    && word.position == firstPosition).findFirst().orElseThrow();
            ContentStore.Word last = words.stream().filter(word -> word.id.contains(":W:")
                    && word.position == lastPosition).findFirst().orElseThrow();
            for (ContentStore.Word word : List.of(first, last))
                for (boolean expandedStart : new boolean[] {false, true}) {
                    linked.clearSelection();
                    if (expandedStart) assertTrue("Start from a different selected word",
                            linked.select(words.get((words.indexOf(word) + 1) % words.size()), true, false));
                    Layout layout = arabic.getLayout();
                    int wordStart = start(ayah, word), line = layout.getLineForOffset(wordStart);
                    RectF bounds = new RectF();
                    assertTrue(new RoundedTextHighlight(context).boundsForLine(layout, wordStart,
                            Math.min(end(ayah, word), layout.getLineVisibleEnd(line)), line, bounds));
                    assertTrue("Reviewed clause boundary tap " + word.id, tap(arabic, line, bounds.centerX()));
                    assertSame("Only the touched Arabic word is selected", word, privateField(linked, "selectedWord"));
                    assertArabicUnderlinedWords(arabic, List.of(word));
                    assertEquals("Clause paint starts at the independent boundary",
                            start(ayah, first), privateField(arabic, "clauseStart"));
                    assertEquals("Clause paint ends at the independent boundary",
                            end(ayah, last), privateField(arabic, "clauseEnd"));
                    assertEquals("Expanded layout preserves every clause in order",
                            String.join("\n\n", paragraphs), hindi.getText().toString());
                    TextView note = (TextView) privateField(linked, "note");
                    assertEquals("The complete clause explanation is visible", TextView.VISIBLE, note.getVisibility());
                    assertTrue("The complete reviewed clause note remains visible " + word.id,
                            note.getText().toString().contains(reviewed.note.trim()));
                    boundaryTaps++;
                }
            linked.clearSelection();
        }
        assertEquals("All reviewed clauses, both boundaries, starting layouts and widths", cases.length() * 8, boundaryTaps);
        System.out.println("Para 4 fresh clauses: " + boundaryTaps + " exact native boundary taps");
    }

    @Test public void paraFourSuppliedExplanationsNeverSelectAnUnrelatedWord() throws Exception {
        JSONArray cases = reviewedCases(PARA_4_FRESH_REREAD, "neutral-cases.json");
        assertEquals("Only five explicitly read Para 4 supplied fragments remain neutral", 5, cases.length());
        Context context = contextWithAssets();
        EasyHindiStore store = new EasyHindiStore(context);
        int checks = 0;
        for (int width : new int[] {360, 510}) for (int i = 0; i < cases.length(); i++)
            checks += verifySecondReviewNeutral(cases.getJSONObject(i), width, context, store);
        assertEquals("Fourteen supplied lexical runs, both widths and gestures, five prior states", 280, checks);
        System.out.println("Para 4 exact supplied explanations: " + checks + " native no-op checks");
    }

    @Test public void paraFourPublishedCardsMatchActualAndroidRuntime() throws Exception {
        EasyHindiStore store = new EasyHindiStore(contextWithAssets());
        assertTrue(store.available());
        Set<String> seen = new HashSet<>();
        int ayahs = 0;
        for (int surah : new int[] {3, 4}) {
            JSONArray rows = new JSONArray(Files.readString(REPO.resolve(
                    String.format(java.util.Locale.ROOT, "data/easy-hindi/%03d.json", surah))));
            for (int index = 0; index < rows.length(); index++) {
                int number = index + 1;
                if (surah == 3 && number < 93 || surah == 4 && number > 23) continue;
                JSONObject row = rows.getJSONObject(index);
                String ref = surah + ":" + number;
                assertEquals("Reviewed ayahs retain their canonical identity", ref, row.getString("ref"));
                assertEquals("Reviewed paragraph reaches the Android reader " + ref,
                        row.getString("fullAyahEasy"), store.text("Q:" + ref));
                JSONArray clauses = row.getJSONArray("clauses");
                for (int c = 0; c < clauses.length(); c++) {
                    JSONArray tokens = clauses.getJSONObject(c).getJSONArray("arTokens");
                    for (int t = 0; t < tokens.length(); t++) {
                        JSONObject expected = tokens.getJSONObject(t);
                        int position = Integer.parseInt(expected.getString("id").substring(1));
                        String id = "Q:" + ref + ":W:" + position;
                        assertTrue("Each reviewed card appears once " + id, seen.add(id));
                        ReadingAlignment.WordMeaning actual = store.wordMeaning(id, "Q:" + ref, position);
                        assertNotNull("Every word exposes its own Android-loaded card " + id, actual);
                        assertEquals("Reviewed base meaning " + id, expected.getString("baseMeaning"), actual.baseMeaning);
                        assertEquals("Reviewed contextual meaning " + id, expected.getString("contextMeaning"), actual.contextMeaning);
                        assertEquals("Reviewed teaching note " + id, expected.getString("teacherNote"), actual.teacherNote);
                    }
                }
                ayahs++;
            }
        }
        assertEquals("Every Para 4 ayah is checked", 131, ayahs);
        assertEquals("Every Para 4 word card is checked", 2506, seen.size());
    }

    @Test public void paraFourWordReviewLiteralSelectionsStayExactAtBothWidths() throws Exception {
        verifyReviewedLiteralTargets("juz-04-word-review-2026-12-07", 4, 4);
    }

    @Test public void paraFourWordReviewIndependentReverseTargetsAtBothWidths() throws Exception {
        verifyReviewedReverseTargets("juz-04-word-review-2026-12-07", 4, 4);
    }

    @Test public void paraFourWordReviewContextNotesStayVisibleAtBothWidths() throws Exception {
        verifyReviewedWordMeanings("juz-04-word-review-2026-12-07", 4, 4);
    }

    @Test public void juzFiveAdjacentHindiPartsAndHoldKeepExactTargets() throws Exception {
        Context context = contextWithAssets();
        EasyHindiStore store = new EasyHindiStore(context);
        Appearance theme = new Appearance();
        theme.reducedEffects = true;
        Ayah ayah = ayah(4, 24);
        List<ContentStore.Word> words = words(ayah);
        // Independent reading: فَمَا (22) owns फिर/जिस; بِهِۦ (24) owns से and
        // shares जिस through its explicit pronoun. Hindi primary taps remain distinct.
        // In the Hindi compound जिससे, nearest-caret routing can confuse these neighbors.
        for (int width : new int[] {360, 510}) {
            QuranText arabic = reader(ayah, words, (word, owner) -> fail("Unexpected fallback " + word.id), width);
            LinkedAyahTranslation linked = LinkedAyahTranslation.create(context, arabic, words,
                    store.clauses(4, 24), List.of(), theme, false,
                    (owner, word, fromArabic, hold) -> owner.select(word, fromArabic, hold),
                    word -> fail("Unexpected details " + word.words.get(0).id));
            assertNotNull(linked);
            TextView hindi = (TextView) privateField(linked, "translation");
            TextView gloss = (TextView) privateField(linked, "gloss");
            for (boolean expanded : new boolean[] {false, true}) {
                linked.clearSelection();
                if (expanded) linked.select(words.get(22), true, false);
                touchHindiFragment(hindi, "जिससे तुम शादी", "से", false, width);
                ContentStore.Word selected = (ContentStore.Word) privateField(linked, "selectedWord");
                assertNotNull("से selects a word", selected);
                assertEquals("से keeps its independently identified Arabic word at " + width
                        + " px; expanded=" + expanded, "Q:4:24:W:24", selected.id);
                assertHindiFragment(linked, hindi, "जिससे तुम शादी", "जिससे");
                assertTrue("The visible popup for بِهِۦ includes its explicit pronoun",
                        gloss.getText().toString().endsWith("जिससे"));
                assertEquals("The word's teaching note opens on tap", TextView.VISIBLE,
                        ((TextView) privateField(linked, "note")).getVisibility());

                touchHindiFragment(hindi, "जिससे तुम शादी", "जिस", false, width);
                selected = (ContentStore.Word) privateField(linked, "selectedWord");
                assertNotNull("जिस selects a word", selected);
                assertEquals("जिस keeps the adjacent Arabic word", "Q:4:24:W:22", selected.id);
                Set<Integer> expected = new HashSet<>();
                int first = hindiFragmentStart(hindi, "फिर उनमें से", "फिर");
                int second = hindiFragmentStart(hindi, "जिससे तुम शादी", "जिस");
                addMeaningCharacters(expected, hindi.getText().toString(), first, first + "फिर".length());
                addMeaningCharacters(expected, hindi.getText().toString(), second, second + "जिस".length());
                assertEquals("فَمَا highlights both फिर and जिस, without से", expected, selectedHindiCharacters(linked));
                assertTrue("The neighboring popup stays फिर जिस", gloss.getText().toString().endsWith("फिर जिस"));
                touchHindiFragment(hindi, "जिससे तुम", " ", false, width);
                assertSame("Adjacent whitespace keeps the existing selection", selected, privateField(linked, "selectedWord"));

                linked.clearSelection();
                touchHindiFragment(hindi, "जिससे तुम", " ", false, width);
                assertNull("Whitespace from no selection stays unselected", privateField(linked, "selectedWord"));
                if (expanded) linked.select(words.get(22), true, false);
                touchHindiFragment(hindi, "जिससे तुम शादी", "से", true, width);
                selected = (ContentStore.Word) privateField(linked, "selectedWord");
                assertNotNull("Holding से selects a word", selected);
                assertEquals("Holding से keeps its exact Arabic word", "Q:4:24:W:24", selected.id);
                assertEquals("Holding shows details", true, detailsVisible(linked));
                assertEquals("Holding exposes the details action", TextView.VISIBLE,
                        ((TextView) privateField(linked, "details")).getVisibility());
                assertHindiFragment(linked, hindi, "जिससे तुम शादी", "जिससे");
                assertTrue("Holding keeps the complete visible popup जिससे",
                        gloss.getText().toString().endsWith("जिससे"));
            }
            linked.clearSelection();
        }
    }

    @Test public void paraFiveFreshSharedPronounsSelectOnlyTheirOwnPredicates() throws Exception {
        // These exact selections were independently read from the Arabic verbs.
        // Sharing a Hindi subject must never attach another verb's predicate.
        List<PhraseOracle> cases = List.of(
                o(4, 31, 10, p("तो हम तुम्हारी", "हम"), p("और तुम्हें इज़्ज़त", "और तुम्हें"),
                        p("में दाखिल करेंगे", "दाखिल करेंगे")),
                o(4, 39, 8, p("अगर वे अल्लाह", "वे"), p("ईमान लाते और अल्लाह", "और"),
                        p("उसमें से खर्च करते", "खर्च करते")),
                o(4, 40, 11, p("तो वह उसे", "वह"), p("और अपनी तरफ़", "और"),
                        p("इनाम देता है", "देता है")),
                o(4, 133, 3, p("अगर वह चाहे", "वह"), p("तुम्हें हटा सकता है", "तुम्हें हटा सकता है")),
                o(4, 142, 11, p("जब वे नमाज़", "वे"), p("सुस्ती से खड़े होते हैं", "खड़े होते हैं")),
                o(4, 142, 13, p("जब वे नमाज़", "वे"), p("दिखावा करते हैं", "दिखावा करते हैं")),
                o(4, 142, 16, p("जब वे नमाज़", "वे"), p("अल्लाह को याद करते हैं", "याद करते हैं")),
                o(4, 147, 7, p("अगर तुम शुक्र", "तुम"), p("और ईमान रखो", "और ईमान रखो")));
        for (int width : new int[] {360, 510}) verifyLiteralPhrases(cases, width);
    }

    private static JSONObject paraFiveContinuationOracle() throws Exception {
        // Independently read 4:24 carries the passive predicate حُرِّمَتْ from
        // 4:23:1. It is not a second meaning of 4:24's adjective or noun.
        return new JSONObject("""
                {"sourceRef":"4:23","sourceWord":1,"neighborWord":2,
                 "pageRefs":["4:22","4:23","4:24","4:25"],
                 "sourcePieces":[{"anchor":"इनसे निकाह हराम है","text":"इनसे निकाह हराम है"}],
                 "children":[{"ref":"4:24","pieces":[{"anchor":"हराम हैं","text":"हराम हैं"}]}]}
                """);
    }

    @Test public void paraFiveDisplayedContinuationSelectsExactPriorPredicateBothWays() throws Exception {
        JSONObject oracle = paraFiveContinuationOracle();
        Context context = contextWithAssets(); EasyHindiStore store = new EasyHindiStore(context);
        int arabicChecks = 0, hindiChecks = 0;
        try (var controller = org.robolectric.Robolectric.buildActivity(android.app.Activity.class).setup().visible()) {
            for (int width : new int[] {360, 510}) {
                HindiSelectionProbe probe = new HindiSelectionProbe();
                AtomicReference<LinkedAyahTranslation> active = new AtomicReference<>();
                LinkedAyahTranslation.Selection selection = pageContinuationSelection(active, probe);
                android.widget.LinearLayout panel = new android.widget.LinearLayout(controller.get());
                panel.setOrientation(android.widget.LinearLayout.VERTICAL);
                Map<String, ContinuedReader> page = displayedContinuationPage(context, store,
                        oracle.getJSONArray("pageRefs"), width, selection,
                        target -> fail("Displayed 4:23 predicate must select inline: " + target), panel, "", "");
                controller.get().setContentView(panel);
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
                ContinuedReader source = page.get("4:23"), child = page.get("4:24");
                ContentStore.Word expected = continuedWord(source, 1), neighbor = continuedWord(source, 2);
                assertEquals("Only the exact preceding predicate supplies the continued Hindi",
                        Set.of("Q:4:23:W:1"), ((Map<?, ?>) privateField(child.linked, "continuationSources")).keySet());
                for (boolean expanded : new boolean[] {false, true}) for (boolean hold : new boolean[] {false, true}) {
                    clearContinuationPage(page, active);
                    if (expanded) selection.choose(source.linked, neighbor, true, false);
                    clearContinuationInvalidations(page, oracle);
                    int callbacks = probe.totalCallbacks;
                    touchJuzTwentyOneSourceWord(source.ayah, expected, source.arabic, hold);
                    String label = "Para 5 continuation width=" + width + " expanded=" + expanded + " hold=" + hold;
                    assertEquals(label + " dispatches exactly one source selection", callbacks + 1, probe.totalCallbacks);
                    assertConnectedContinuationState(page, oracle, expected, hold, label);
                    assertContinuationInvalidations(page, oracle, label);
                    assertContinuationBitmap(child, width, true);
                    tapArabicNoteFixture(source.ayah, neighbor, source.arabic);
                    assertTrue("The neighboring pronoun cannot paint the continued predicate",
                            selectedHindiCharacters(child.linked).isEmpty());
                    assertContinuationBitmap(child, width, false);
                    arabicChecks++;
                    for (String token : new String[] {"हराम", "हैं"}) {
                        clearContinuationPage(page, active);
                        if (expanded) selection.choose(child.linked, continuedWord(child, 1), true, false);
                        clearContinuationInvalidations(page, oracle);
                        int before = probe.callbacks;
                        callbacks = probe.totalCallbacks;
                        touchHindiFragment(continuedHindi(child), "हराम हैं", token, hold, width);
                        probe.assertGesture(before, expected, hold, label + " reverse " + token);
                        assertEquals("Continued Hindi produces one exact callback", callbacks + 1, probe.totalCallbacks);
                        assertConnectedContinuationState(page, oracle, expected, hold, label + " reverse");
                        assertContinuationInvalidations(page, oracle, label + " reverse");
                        source.linked.clearSelection();
                        assertTrue("Clearing the source clears its continued paint",
                                selectedHindiCharacters(child.linked).isEmpty());
                        assertContinuationBitmap(child, width, false);
                        hindiChecks++;
                    }
                }
                clearContinuationPage(page, active);
                tapArabicNoteFixture(source.ayah, expected, source.arabic);
                panel.removeView(source.linked);
                assertTrue("Detaching 4:23 cannot leave a stale 4:24 highlight",
                        selectedHindiCharacters(child.linked).isEmpty());
                assertTrue("Detaching removes the exact continuation connection",
                        ((Map<?, ?>) privateField(child.linked, "continuationSources")).isEmpty());
                assertContinuationBitmap(child, width, false);
            }
        }
        assertEquals("Two widths, layouts and gestures", 8, arabicChecks);
        assertEquals("Both continued Hindi words at two widths, layouts and gestures", 16, hindiChecks);
        System.out.printf("Para 5 displayed predicate: %d Arabic and %d Hindi gestures%n", arabicChecks, hindiChecks);
    }

    @Test public void paraFiveContinuationWithoutPriorAyahKeepsExactFallback() throws Exception {
        JSONObject oracle = paraFiveContinuationOracle();
        Context context = contextWithAssets(); EasyHindiStore store = new EasyHindiStore(context);
        int checks = 0;
        for (int width : new int[] {360, 510}) for (boolean gap : new boolean[] {false, true}) {
            HindiSelectionProbe probe = new HindiSelectionProbe();
            AtomicReference<LinkedAyahTranslation> active = new AtomicReference<>();
            List<String> opened = new ArrayList<>();
            android.widget.LinearLayout panel = new android.widget.LinearLayout(context);
            Map<String, ContinuedReader> page = displayedContinuationPage(context, store,
                    oracle.getJSONArray("pageRefs"), width, pageContinuationSelection(active, probe), opened::add,
                    panel, gap ? "" : "4:23", gap ? "4:24" : "");
            ContinuedReader child = page.get("4:24");
            assertTrue("Missing immediate source retains the exact fallback",
                    ((Map<?, ?>) privateField(child.linked, "continuationSources")).isEmpty());
            for (boolean expanded : new boolean[] {false, true}) for (boolean hold : new boolean[] {false, true}) {
                for (String token : new String[] {"हराम", "हैं"}) {
                    clearContinuationPage(page, active); opened.clear();
                    if (expanded) child.linked.select(continuedWord(child, 1), true, true);
                    int callbacks = probe.totalCallbacks;
                    touchHindiFragment(continuedHindi(child), "हराम हैं", token, hold, width);
                    assertEquals("Fallback names the actual earlier predicate", List.of("Q:4:23:W:1"), opened);
                    assertEquals("No current or neighboring Arabic word substitutes for the earlier verb", callbacks, probe.totalCallbacks);
                    for (ContinuedReader reader : page.values()) {
                        assertNull(privateField(reader.linked, "selectedWord"));
                        assertTrue(selectedHindiCharacters(reader.linked).isEmpty());
                        assertEquals(false, detailsVisible(reader.linked));
                    }
                    checks++;
                }
            }
        }
        assertEquals("Two words, missing-source states, widths, layouts and gestures", 32, checks);
    }

    @Test public void paraFiveContinuationScrollKeepsNewSourceSelection() throws Exception {
        Context context = contextWithAssets(); EasyHindiStore store = new EasyHindiStore(context);
        int checks = 0;
        try (var controller = org.robolectric.Robolectric.buildActivity(android.app.Activity.class).setup().visible()) {
            for (int width : new int[] {360, 510}) for (boolean hold : new boolean[] {false, true}) {
                HindiSelectionProbe probe = new HindiSelectionProbe();
                AtomicReference<LinkedAyahTranslation> active = new AtomicReference<>();
                android.widget.LinearLayout panel = new android.widget.LinearLayout(controller.get());
                panel.setOrientation(android.widget.LinearLayout.VERTICAL);
                Map<String, ContinuedReader> page = displayedContinuationPage(context, store,
                        new JSONArray().put("4:23").put("4:24"), width, pageContinuationSelection(active, probe),
                        target -> fail("Displayed predicate must stay inline during scroll"), panel, "", "");
                android.widget.ScrollView scroll = new android.widget.ScrollView(controller.get());
                scroll.addView(panel);
                AtomicInteger scrollChanges = new AtomicInteger();
                scroll.setOnScrollChangeListener((android.view.View view, int x, int y, int oldX, int oldY) -> {
                    if (y != oldY) {
                        scrollChanges.incrementAndGet();
                        LinkedAyahTranslation previous = active.getAndSet(null);
                        if (previous != null) previous.clearSelection();
                    }
                });
                controller.get().setContentView(scroll);
                int exactWidth = MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY);
                int exactHeight = MeasureSpec.makeMeasureSpec(240, MeasureSpec.EXACTLY);
                scroll.measure(exactWidth, exactHeight); scroll.layout(0, 0, width, 240);
                scroll.scrollTo(0, panel.getHeight());
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
                int beforeY = scroll.getScrollY(), changes = scrollChanges.get();
                assertTrue("The preceding predicate starts above the visible child", beforeY > 0);
                ContinuedReader source = page.get("4:23"), child = page.get("4:24");
                ContentStore.Word expected = continuedWord(source, 1);
                int callbacks = probe.totalCallbacks;
                touchHindiFragment(continuedHindi(child), "हराम हैं", "हराम", hold, width);
                scroll.measure(exactWidth, exactHeight); scroll.layout(0, 0, width, 240);
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(1000));
                scroll.measure(exactWidth, exactHeight); scroll.layout(0, 0, width, 240);
                assertTrue("Navigation actually reaches the earlier ayah", scrollChanges.get() > changes && scroll.getScrollY() < beforeY);
                assertEquals("Navigation selects exactly once", callbacks + 1, probe.totalCallbacks);
                assertSame("Navigation cannot clear the new source selection", expected, privateField(source.linked, "selectedWord"));
                assertArabicUnderlinedWords(source.arabic, List.of(expected));
                assertEquals("Navigation preserves the requested hold state", hold, detailsVisible(source.linked));
                assertFalse("The continued predicate is visibly selected", selectedHindiCharacters(child.linked).isEmpty());
                scroll.scrollBy(0, 25);
                assertNull("A later user-style scroll still clears the selection", privateField(source.linked, "selectedWord"));
                assertTrue(selectedHindiCharacters(child.linked).isEmpty());
                checks++;
            }
        }
        assertEquals("Both widths and tap/hold survive navigation and later layout", 4, checks);
    }

    @Test public void juzFiveRoutingKeepsNeighboringRangesUnchanged() throws Exception {
        // Keep the earlier reviewed boundaries and the first unreviewed ayah on their intended routes.
        for (int[] ref : new int[][] {{4, 23, 1}, {4, 24, 1}, {4, 147, 1}, {4, 148, 1}, {4, 176, 1}, {5, 1, 1}, {5, 81, 1}, {5, 82, 1}, {6, 110, 1}, {6, 111, 1}, {6, 165, 1}, {7, 1, 1}, {7, 87, 1}, {7, 88, 1}, {7, 206, 1}, {8, 1, 1}, {8, 40, 1}, {8, 41, 1}, {8, 75, 1}, {9, 1, 1}, {9, 92, 1}, {9, 93, 1}, {10, 1, 1}, {11, 5, 1}, {11, 6, 1}, {12, 52, 1}, {12, 53, 1}, {14, 52, 1}, {15, 1, 1}, {16, 128, 1}, {17, 1, 1}, {18, 74, 1}, {18, 75, 1}, {20, 135, 1}, {21, 1, 1}, {29, 45, 1}, {29, 46, 1}, {3, 92, 1}, {3, 93, 1}}) {
            Ayah ayah = ayah(ref[0], ref[1]);
            QuranText view = reader(ayah, words(ayah), (word, owner) -> {}, 510);
            assertEquals("Reviewed touch scope at " + ayah.id, ref[2] == 1, view.useHindiWordTouches);
        }
    }

    private static JSONArray reviewedJuzFiveCases(String name) throws Exception {
        Path path = REPO.resolve("docs/easy-hindi-reviews/juz-05-focused-audit-2026-12-05/" + name);
        JSONArray cases = new JSONArray(Files.readString(path));
        cases = applyParaFiveFixtureTransitions(REPO.relativize(path), Files.readAllBytes(path), cases);
        cases = applyClarityCases(REPO.relativize(path), Files.readAllBytes(path), cases);
        assertTrue("Independent Para 5 cases must not be empty: " + name, cases.length() > 0);
        for (int i = 0; i < cases.length(); i++) {
            JSONObject value = cases.getJSONObject(i);
            assertEquals("Independent case stays in An-Nisa", 4, value.getInt("surah"));
            assertTrue("Independent case stays in Para 5",
                    value.getInt("ayah") >= 24 && value.getInt("ayah") <= 147);
            assertTrue("Independent case has a body-word position", value.getInt("word") > 0);
        }
        return cases;
    }

    @Test public void reviewedJuzFiveLiteralTargetsKeepCompleteContext() throws Exception {
        // The source reviewers author these exact Hindi expectations from Arabic
        // and the sentence. They are never generated from production link arrays.
        JSONArray inputs = reviewedJuzFiveCases("literal-cases.json");
        List<PhraseOracle> cases = new ArrayList<>();
        for (int i = 0; i < inputs.length(); i++) {
            JSONObject value = inputs.getJSONObject(i);
            JSONArray pieces = value.getJSONArray("pieces");
            assertTrue("Every literal case has a significant Hindi selection", pieces.length() > 0);
            List<ExpectedPiece> expected = new ArrayList<>();
            for (int j = 0; j < pieces.length(); j++) {
                JSONObject piece = pieces.getJSONObject(j);
                expected.add(p(piece.getString("anchor"), piece.getString("text")));
            }
            cases.add(new PhraseOracle(value.getInt("surah"), value.getInt("ayah"),
                    value.getInt("word"), expected));
        }
        verifyLiteralPhrases(cases);
    }

    @Test public void juzFiveReviewedMeaningsStayVisibleOnTheirExactWords() throws Exception {
        // Independently reviewed popup/note expectations, separate from mappings.
        JSONArray cases = reviewedJuzFiveCases("meaning-cases.json");
        Context context = contextWithAssets();
        EasyHindiStore store = new EasyHindiStore(context);
        assertTrue(store.available());
        Appearance theme = new Appearance();
        theme.reducedEffects = true;
        for (int i = 0; i < cases.length(); i++) {
            JSONObject oracle = cases.getJSONObject(i);
            Ayah ayah = ayah(oracle.getInt("surah"), oracle.getInt("ayah"));
            List<ContentStore.Word> words = words(ayah);
            ContentStore.Word word = words.get(oracle.getInt("word") - 1);
            QuranText arabic = reader(ayah, words, (w, owner) -> fail("Unexpected fallback " + w.id), 510);
            LinkedAyahTranslation linked = LinkedAyahTranslation.create(context, arabic, words,
                    store.clauses(ayah.surah, ayah.number), List.of(), theme, false,
                    (owner, w, fromArabic, hold) -> owner.select(w, fromArabic, hold),
                    w -> fail("Unexpected details " + w.words.get(0).id));
            assertNotNull(word.id, linked);
            Layout layout = arabic.getLayout();
            int first = start(ayah, word), line = layout.getLineForOffset(first);
            int last = Math.min(end(ayah, word), layout.getLineVisibleEnd(line));
            RectF bounds = new RectF();
            assertTrue(new RoundedTextHighlight(context).boundsForLine(layout, first, last, line, bounds));
            assertTrue(word.id, tap(arabic, line, bounds.centerX()));
            assertSame("The exact reviewed Arabic word is selected " + word.id,
                    word, privateField(linked, "selectedWord"));
            String gloss = ((TextView) privateField(linked, "gloss")).getText().toString();
            String separator = "  ·  ";
            assertTrue("Visible popup separates Arabic and Hindi", gloss.contains(separator));
            assertEquals("The reviewed Hindi popup for " + word.id, oracle.getString("gloss"),
                    gloss.substring(gloss.lastIndexOf(separator) + separator.length()));
            TextView note = (TextView) privateField(linked, "note");
            assertEquals("The reviewed lesson is visible " + word.id, TextView.VISIBLE, note.getVisibility());
            String visible = note.getText().toString();
            String base = oracle.optString("base", "");
            if (base.equals(oracle.getString("gloss"))) assertEquals(base, gloss.substring(gloss.lastIndexOf(separator) + separator.length()));
            else if (!base.isEmpty()) assertTrue(word.id + " exposes its reviewed base; actual=" + visible,
                    visible.lines().anyMatch(value -> value.equals("आम अर्थ: " + base)));
            JSONArray required = oracle.optJSONArray("noteContains");
            if (required != null) for (int j = 0; j < required.length(); j++) {
                String text = required.getString(j);
                assertFalse("Required note text must not be empty", text.isEmpty());
                assertTrue(word.id + " required note: " + text + "; actual=" + visible, visible.contains(text));
            }
            JSONArray forbidden = oracle.optJSONArray("noteNotContains");
            if (forbidden != null) for (int j = 0; j < forbidden.length(); j++) {
                String text = forbidden.getString(j);
                assertFalse("Forbidden note text must not be empty", text.isEmpty());
                assertFalse(word.id + " must not expose another word's meaning: " + text, visible.contains(text));
            }
            linked.clearSelection();
        }
        System.out.println("Independent Para 5 visible meaning/note examples checked: " + cases.length());
    }

    @Test public void productionTapsForEveryJuzFiveWord() throws Exception {
        verifyTraversal(4, 24, 4, 147, 124, 2579, 0, 510);
        verifyTraversal(4, 24, 4, 147, 124, 2579, 0, 360);
    }

    @Test public void paraFiveFinalLiteralSelectionsStayExactAtBothWidths() throws Exception {
        verifyReviewedLiteralTargets("juz-05-final-audit-2026-12-06", 5, 5);
    }

    @Test public void paraFiveFinalIndependentReverseTargetsAtBothWidths() throws Exception {
        verifyReviewedReverseTargets("juz-05-final-audit-2026-12-06", 5, 5);
    }

    @Test public void paraFiveFinalLexicalBasesStayVisibleAtBothWidths() throws Exception {
        verifyReviewedWordMeanings("juz-05-final-audit-2026-12-06", 5, 5, "base-cases.json");
    }

    @Test public void paraFiveFinalContextNotesExplainMorphologyAndPronouns() throws Exception {
        verifyReviewedWordMeanings("juz-05-final-audit-2026-12-06", 5, 5);
    }

    @Test public void paraFiveWordReviewLiteralSelectionsStayExactAtBothWidths() throws Exception {
        verifyReviewedLiteralTargets("juz-05-word-review-2026-12-07", 5, 5);
    }

    @Test public void paraFiveWordReviewIndependentReverseTargetsAtBothWidths() throws Exception {
        verifyReviewedReverseTargets("juz-05-word-review-2026-12-07", 5, 5);
    }

    @Test public void paraFiveWordReviewLexicalBasesStayVisibleAtBothWidths() throws Exception {
        verifyReviewedWordMeanings("juz-05-word-review-2026-12-07", 5, 5, "base-cases.json");
    }

    @Test public void paraFiveWordReviewContextNotesStayVisibleAtBothWidths() throws Exception {
        verifyReviewedWordMeanings("juz-05-word-review-2026-12-07", 5, 5);
    }

    @Test public void paraFiveWordReviewSuppliedHindiStaysNeutralAtBothWidths() throws Exception {
        JSONArray rows = reviewedCases("juz-05-word-review-2026-12-07", "neutral-cases.json");
        assertTrue("Independently reviewed supplied Hindi cases are present", rows.length() > 0);
        Context context = contextWithAssets();
        EasyHindiStore store = new EasyHindiStore(context);
        Pattern tokenPattern = Pattern.compile("[\\p{L}\\p{M}\\p{N}]+");
        int checks = 0, structuralChecks = 0;
        for (int width : new int[] {360, 510}) for (int i = 0; i < rows.length(); i++) {
            JSONObject oracle = rows.getJSONObject(i);
            String[] ref = oracle.getString("ref").split(":");
            assertEquals("Independent neutral reference has surah and ayah", 2, ref.length);
            int surah = Integer.parseInt(ref[0]), number = Integer.parseInt(ref[1]);
            assertTrue("Neutral case belongs to Para 5", inTanzilJuzRange(5, 5, surah, number));
            String anchor = oracle.getString("anchor"), fragment = oracle.getString("text");
            if (oracle.has("replacementWord")) {
                if (width == 360) verifyParaThreeFourReverseCase(surah, number, oracle.getInt("replacementWord"),
                        oracle.getString("replacementAnchor"), oracle.getString("replacementText"));
                continue;
            }
            if (oracle.has("continuedFrom")) {
                Ayah sourceAyah = ayah(surah, number);
                List<ContentStore.Word> body = words(sourceAyah);
                QuranText view = reader(sourceAyah, body, (w, owner) -> fail("Unexpected fallback"), width);
                LinkedAyahTranslation reader = LinkedAyahTranslation.create(context, view, body,
                        store.clauses(surah, number), List.of(), new Appearance(), false,
                        (owner, w, ar, held) -> owner.select(w, ar, held), details -> fail("Unexpected details"));
                List<String> opened = new ArrayList<>();
                reader.setContinuationListener(opened::add);
                TextView line = (TextView) privateField(reader, "translation");
                for (boolean expanded : new boolean[] {false, true}) for (boolean held : new boolean[] {false, true})
                    for (String word : List.of("हराम", "हैं")) {
                        reader.clearSelection();
                        if (expanded) reader.select(body.get(0), true, false);
                        opened.clear();
                        touchHindiFragment(line, anchor, word, held, width);
                        assertEquals(List.of("Q:4:23:W:1"), opened);
                    }
                continue;
            }
            String kind = oracle.getString("kind");
            assertTrue("Independent neutral kind is explicit", List.of("lexical", "punctuation", "spacing").contains(kind));
            assertFalse("Independent neutral fragment is nonempty", fragment.isEmpty());
            assertEquals("Only spacing fixtures have a blank fragment", kind.equals("spacing"), fragment.isBlank());
            assertEquals("Lexical fixtures contain Hindi words", kind.equals("lexical"), tokenPattern.matcher(fragment).find());
            int within = oracle.has("fragmentOffset")
                    ? anchor.offsetByCodePoints(0, oracle.getInt("fragmentOffset")) : anchor.indexOf(fragment);
            assertTrue("Neutral fragment is at its independent anchor offset",
                    within >= 0 && anchor.startsWith(fragment, within));
            if (!oracle.has("fragmentOffset")) assertEquals("Neutral fragment is unique in its independent anchor", -1,
                    anchor.indexOf(fragment, within + 1));
            Ayah ayah = ayah(surah, number);
            List<ContentStore.Word> words = words(ayah);
            QuranText arabic = reader(ayah, words, (word, owner) -> {}, width);
            HindiSelectionProbe selection = new HindiSelectionProbe();
            LinkedAyahTranslation linked = LinkedAyahTranslation.create(context, arabic, words,
                    store.clauses(surah, number), List.of(), new Appearance(), false, selection,
                    details -> fail("Unexpected details action"));
            assertNotNull(oracle.getString("ref"), linked);
            TextView hindi = (TextView) privateField(linked, "translation");
            int caseChecks = 0;
            for (boolean expanded : new boolean[] {false, true}) for (boolean hold : new boolean[] {false, true}) {
                linked.clearSelection();
                if (expanded) linked.select(words.get(0), true, false);
                int structuralStart = hindiFragmentStart(hindi, anchor, fragment, within);
                Spanned rendered = (Spanned) hindi.getText();
                for (ClickableSpan span : rendered.getSpans(structuralStart,
                        structuralStart + fragment.length(), ClickableSpan.class)) {
                    assertFalse(oracle.getString("ref") + " neutral " + kind + " has no clickable span",
                            rendered.getSpanStart(span) < structuralStart + fragment.length()
                                    && rendered.getSpanEnd(span) > structuralStart);
                }
                structuralChecks++;
                // Punctuation is a visible target; layout-only spaces have no
                // stable glyph box and are authenticated by exact span bounds.
                Matcher tokens = (kind.equals("lexical") ? tokenPattern : Pattern.compile("\\S+")).matcher(fragment);
                while (tokens.find()) {
                    linked.clearSelection();
                    if (expanded) linked.select(words.get(0), true, false);
                    int fragmentStart = hindiFragmentStart(hindi, anchor, fragment, within);
                    int start = fragmentStart + tokens.start();
                    int spec = MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY);
                    hindi.measure(spec, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
                    hindi.layout(0, 0, hindi.getMeasuredWidth(), hindi.getMeasuredHeight());
                    Layout layout = hindi.getLayout();
                    int line = layout.getLineForOffset(start);
                    int end = Math.min(fragmentStart + tokens.end(), layout.getLineVisibleEnd(line));
                    float right = layout.getLineForOffset(end) == line
                            ? layout.getPrimaryHorizontal(end) : layout.getLineRight(line);
                    float x = (layout.getPrimaryHorizontal(start) + right) / 2f + hindi.getTotalPaddingLeft();
                    float y = (layout.getLineTop(line) + layout.getLineBottom(line)) / 2f + hindi.getTotalPaddingTop();
                    Object beforeWord = privateField(linked, "selectedWord");
                    Set<Integer> beforePaint = selectedHindiCharacters(linked);
                    int beforeCallbacks = selection.callbacks;
                    long time = SystemClock.uptimeMillis();
                    MotionEvent down = MotionEvent.obtain(time, time, MotionEvent.ACTION_DOWN, x, y, 0);
                    hindi.dispatchTouchEvent(down);
                    down.recycle();
                    if (hold) org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(
                            java.time.Duration.ofMillis(android.view.ViewConfiguration.getLongPressTimeout()
                                    + android.view.ViewConfiguration.getTapTimeout() + 25L));
                    MotionEvent up = MotionEvent.obtain(time, hold ? SystemClock.uptimeMillis() : time + 35,
                            MotionEvent.ACTION_UP, x, y, 0);
                    hindi.dispatchTouchEvent(up);
                    up.recycle();
                    String label = oracle.getString("ref") + " reviewed supplied " + tokens.group()
                            + " at " + width + " expanded=" + expanded + " hold=" + hold;
                    assertEquals(label + " has no callback", beforeCallbacks, selection.callbacks);
                    assertSame(label + " preserves selection", beforeWord, privateField(linked, "selectedWord"));
                    assertEquals(label + " preserves painted selection", beforePaint, selectedHindiCharacters(linked));
                    assertEquals(label + " cannot show details", false, detailsVisible(linked));
                    checks++;
                    caseChecks++;
                }
            }
            assertEquals("Every visible neutral case exercises real gestures; spaces use structural checks",
                    !kind.equals("spacing"), caseChecks > 0);
            linked.clearSelection();
        }
        System.out.printf("Independent Para 5 supplied Hindi: %d cases, %d exact span checks, %d fresh visible token/punctuation tap/hold checks at both widths and layouts%n",
                rows.length(), structuralChecks, checks);
        verifyNeutralHindiTouches(new int[][] {{4, 24, 147}}, "Para 5");
    }

    @Test public void paraFiveConditionalParticleKeepsIndependentReverseOwnerAndSharedVerb() throws Exception {
        // وَإِذَا owns the Hindi conditional pair; أَنْ introduces the second
        // judging action. These Arabic positions are independent of the arrays.
        verifyParaThreeFourReverseCase(4, 58, 9, "तो इंसाफ़ से", "तो");
        verifyParaThreeFourReverseCase(4, 58, 14, "इंसाफ़ से फैसला करो", "फैसला करो");
        for (int width : new int[] {360, 510}) verifyLiteralPhrases(List.of(
                o(4,58,9,p("और जब लोगों", "और जब"),p("तो इंसाफ़ से", "तो")),
                o(4,58,13,p("इंसाफ़ से फैसला करो", "करो")),
                o(4,58,14,p("इंसाफ़ से फैसला करो", "फैसला करो"))
        ), width);
    }

    @Test public void paraFiveInsertedConjunctionsRemainNeutral() throws Exception {
        JSONArray rows = reviewedCases("juz-05-final-audit-2026-12-06", "neutral-cases.json");
        assertEquals("All eight independently identified added conjunctions are retained", 8, rows.length());
        Context context = contextWithAssets();
        EasyHindiStore store = new EasyHindiStore(context);
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.getJSONObject(i);
            String[] ref = row.getString("ref").split(":");
            int surah = Integer.parseInt(ref[0]), number = Integer.parseInt(ref[1]);
            assertTrue("Neutral fixture belongs to Para 5", inTanzilJuzRange(5, 5, surah, number));
            int word = row.getInt("word");
            assertFalse("Supplied conjunction stays absent", store.text("Q:" + surah + ":" + number)
                    .contains(row.getString("anchor")));
            verifyParaThreeFourReverseCase(surah, number, row.getInt("replacementWord"),
                    row.getString("replacementAnchor"), row.getString("replacementText"));
            ReadingAlignment.Clause clause = expectedClause(store.clauses(surah, number), word);
            ReadingAlignment.Link link = clause.links.stream()
                    .filter(value -> value.firstWord <= word && value.lastWord >= word).findFirst().orElseThrow();
            ReadingAlignment.WordMeaning member = clause.wordMeanings.get(word);
            String base = member == null ? link.baseMeaning : member.baseMeaning;
            String meaning = member == null ? link.gloss : member.contextMeaning;
            assertFalse("Added conjunction is excluded from the Arabic card's base " + row.getString("ref"), base.startsWith("और "));
            assertFalse("Added conjunction is excluded from the Arabic card's context " + row.getString("ref"), meaning.startsWith("और "));
        }
        System.out.println("Para 5 added conjunctions: eight reviewed replacements at both widths and layouts.");
    }

    @Test public void paraFiveHijrahWordingKeepsItsOwnArabicVerbs() throws Exception {
        // Both reviewed passages refer to migration, not merely a destination.
        for (int width : new int[] {360, 510}) verifyLiteralPhrases(List.of(
                o(4,97,21,p("कि तुम उसमें", "कि तुम"),p("हिजरत कर जाते")),
                o(4,97,22,p("कि तुम उसमें", "उसमें")),
                o(4,100,16,p("हिजरत करने के लिए निकले", "हिजरत करने के लिए"))
        ), width);
        verifyParaThreeFourReverseCase(4, 97, 21, "हिजरत कर जाते", "हिजरत कर जाते");
        verifyParaThreeFourReverseCase(4, 100, 16, "हिजरत करने के लिए निकले", "हिजरत करने के लिए");
    }

    @Test public void paraFiveAdditiveParticleKeepsItsOwnArabicConjunction() throws Exception {
        // The additive भी comes from وَكَفَىٰ (7), not the noun نَصِيرًا (9).
        verifyParaThreeFourReverseCase(4, 45, 7, "मदद करने के लिए भी", "भी");
        verifyParaThreeFourReverseCase(4, 54, 16, "हुकूमत भी दी थी", "भी");
        verifyParaThreeFourReverseCase(4, 59, 27, "अंजाम में भी सबसे अच्छा", "भी");
        verifyParaThreeFourReverseCase(4, 64, 17, "रसूल भी उनके लिए", "भी");
        verifyParaThreeFourReverseCase(4, 84, 21, "सज़ा देने में भी", "भी");
        for (int width : new int[] {360, 510}) verifyLiteralPhrases(List.of(
                o(4,45,7,p("भी अल्लाह काफी है", "भी"),p("भी अल्लाह काफी है", "काफी है")),
                o(4,45,9,p("मदद करने के लिए भी", "मदद करने के लिए"))
        ), width);
    }

    private static void assertArabicUnderlinedWord(QuranText view, String expected) {
        Spanned text = (Spanned) view.getText();
        List<String> marked = new ArrayList<>();
        for (ClickableSpan span : text.getSpans(0, text.length(), ClickableSpan.class)) {
            TextPaint paint = new TextPaint();
            span.updateDrawState(paint);
            if (paint.isUnderlineText()) marked.add(text.subSequence(text.getSpanStart(span), text.getSpanEnd(span)).toString());
        }
        assertEquals("Exactly the intended Arabic word is visibly marked", List.of(expected), marked);
    }

    private static void assertArabicUnderlinedWords(QuranText view, List<ContentStore.Word> expectedWords) {
        Spanned text = (Spanned) view.getText();
        String rendered = text.toString();
        Set<Integer> expected = new HashSet<>(), actual = new HashSet<>();
        // Canonical word offsets distinguish repeated identical words and exclude
        // standalone pause marks between members of a legitimate phrase group.
        for (ContentStore.Word word : expectedWords) {
            addMeaningCharacters(expected, rendered, rendered.offsetByCodePoints(0, word.start),
                    rendered.offsetByCodePoints(0, word.end));
        }
        for (ClickableSpan span : text.getSpans(0, text.length(), ClickableSpan.class)) {
            TextPaint paint = new TextPaint();
            span.updateDrawState(paint);
            if (paint.isUnderlineText()) {
                addMeaningCharacters(actual, rendered, text.getSpanStart(span), text.getSpanEnd(span));
            }
        }
        assertFalse("The expected Arabic selection contains visible characters", expected.isEmpty());
        assertEquals("Exactly the intended Arabic character positions are visibly marked", expected, actual);
    }

    @Test public void juzSixShortHindiWordTapAndHoldKeepExactTargets() throws Exception {
        Context context = contextWithAssets();
        EasyHindiStore store = new EasyHindiStore(context);
        Appearance theme = new Appearance();
        theme.reducedEffects = true;
        Ayah ayah = ayah(4, 149);
        List<ContentStore.Word> words = words(ayah);
        for (int width : new int[] {510, 360}) {
            QuranText arabic = reader(ayah, words, (word, owner) -> fail("Unexpected fallback " + word.id), width);
            LinkedAyahTranslation linked = LinkedAyahTranslation.create(context, arabic, words,
                    store.clauses(4, 149), List.of(), theme, false,
                    (owner, word, fromArabic, hold) -> owner.select(word, fromArabic, hold),
                    word -> fail("Unexpected details " + word.words.get(0).id));
            assertNotNull(linked);
            TextView hindi = (TextView) privateField(linked, "translation");
            // Independent literal relation: عَن / سُوٓءٍ = को / किसी बुराई.
            // The older 4:148 fixture wrongly treated explanatory مِنَ as object को;
            // keep the short-word geometry regression on this valid relation instead.
            for (boolean expanded : new boolean[] {false, true}) {
                linked.clearSelection();
                if (expanded) linked.select(words.get(10), true, false);
                touchHindiFragment(hindi, "किसी बुराई को माफ़", "को", false, width);
                ContentStore.Word selected = (ContentStore.Word) privateField(linked, "selectedWord");
                assertNotNull("को selects a word", selected);
                assertEquals("को retains its exact word; width=" + width + "; expanded=" + expanded,
                        "Q:4:149:W:8", selected.id);
                assertHindiFragment(linked, hindi, "किसी बुराई को माफ़", "को");
                assertArabicUnderlinedWord(arabic, "عَن");
                touchHindiFragment(hindi, "किसी बुराई को माफ़", "बुराई", false, width);
                selected = (ContentStore.Word) privateField(linked, "selectedWord");
                assertNotNull("बुराई selects its own word", selected);
                assertEquals("The adjacent word remains independent", "Q:4:149:W:9", selected.id);
                assertHindiFragment(linked, hindi, "किसी बुराई को माफ़", "किसी बुराई");
                assertArabicUnderlinedWord(arabic, "سُوٓءٍ");
                touchHindiFragment(hindi, "को माफ़", " ", false, width);
                assertSame("Whitespace must not change the selected word", selected, privateField(linked, "selectedWord"));
                linked.clearSelection();
                touchHindiFragment(hindi, "को माफ़", " ", false, width);
                assertNull("Whitespace from a clear selection remains unselected", privateField(linked, "selectedWord"));
                if (expanded) linked.select(words.get(10), true, false);
                touchHindiFragment(hindi, "किसी बुराई को माफ़", "को", true, width);
                selected = (ContentStore.Word) privateField(linked, "selectedWord");
                assertNotNull("Holding को selects a word", selected);
                assertEquals("Holding keeps the same exact word", "Q:4:149:W:8", selected.id);
                assertEquals("Holding shows details", true, detailsVisible(linked));
                assertEquals("Holding exposes details", TextView.VISIBLE,
                        ((TextView) privateField(linked, "details")).getVisibility());
                assertHindiFragment(linked, hindi, "किसी बुराई को माफ़", "को");
                assertArabicUnderlinedWord(arabic, "عَن");
            }
            linked.clearSelection();
        }
    }

    @Test public void reviewedJuzSixLiteralTargetsKeepCompleteContext() throws Exception {
        // Static expectations authored and cross-reviewed from Arabic and Hindi prose;
        // never derive them from the runtime links under test.
        JSONArray rows = reviewedCases("juz-06-focused-audit-2026-12-05", "literal-cases.json");
        assertEquals("All independent Para 6 literal cases are present", 118, rows.length());
        List<PhraseOracle> cases = new ArrayList<>();
        for (int index = 0; index < rows.length(); index++) {
            JSONObject row = rows.getJSONObject(index);
            JSONArray fragments = row.getJSONArray("pieces");
            assertTrue("Literal case has meaningful fragments", fragments.length() > 0);
            List<ExpectedPiece> pieces = new ArrayList<>();
            for (int part = 0; part < fragments.length(); part++) {
                JSONObject piece = fragments.getJSONObject(part);
                pieces.add(p(piece.getString("anchor"), piece.getString("text")));
            }
            cases.add(new PhraseOracle(row.getInt("surah"), row.getInt("ayah"), row.getInt("word"), pieces));
        }
        verifyLiteralPhrases(cases);
    }

    @Test public void juzSixReviewedBaseMeaningsAndNotesStayVisible() throws Exception {
        JSONArray cases = new JSONArray(Files.readString(REPO.resolve(
                "docs/easy-hindi-reviews/juz-06-focused-audit-2026-12-05/note-cases.json")));
        assertEquals("All independent Para 6 meaning/note cases are present", 6, cases.length());
        Context context = contextWithAssets();
        EasyHindiStore store = new EasyHindiStore(context);
        assertTrue(store.available());
        Appearance theme = new Appearance();
        theme.reducedEffects = true;
        for (int index = 0; index < cases.length(); index++) {
            JSONObject oracle = cases.getJSONObject(index);
            String[] ref = oracle.getString("ref").split(":");
            int surah = Integer.parseInt(ref[0]), number = Integer.parseInt(ref[1]);
            int position = oracle.getInt("word");
            String base = oracle.getString("base");
            Ayah ayah = ayah(surah, number);
            List<ContentStore.Word> words = words(ayah);
            ContentStore.Word word = words.stream().filter(w -> w.position == position && w.id.contains(":W:")).findFirst().orElseThrow();
            List<ReadingAlignment.Clause> body = store.clauses(surah, number);
            List<ReadingAlignment.Clause> opening = number == 1 && surah != 1 && surah != 9 ? store.clauses(1, 1) : List.of();
            QuranText view = reader(ayah, words, (w, owner) -> fail("Unexpected fallback " + w.id), 510);
            LinkedAyahTranslation linked = LinkedAyahTranslation.create(context, view, words, body, opening, theme, false,
                    (owner, w, fromArabic, hold) -> owner.select(w, fromArabic, hold),
                    w -> fail("Unexpected details " + w.words.get(0).id));
            assertNotNull(word.id, linked);
            Layout layout = view.getLayout();
            int first = start(ayah, word), line = layout.getLineForOffset(first);
            int last = Math.min(end(ayah, word), layout.getLineVisibleEnd(line));
            RectF bounds = new RectF();
            assertTrue(new RoundedTextHighlight(context).boundsForLine(layout, first, last, line, bounds));
            assertTrue(word.id, tap(view, line, bounds.centerX()));
            assertSame("The exact Arabic member was selected", word, privateField(linked, "selectedWord"));
            ReadingAlignment.Clause clause = expectedClause(body, position);
            ReadingAlignment.Link link = clause.links.stream()
                    .filter(value -> value.firstWord <= position && value.lastWord >= position).findFirst().orElseThrow();
            ReadingAlignment.WordMeaning specific = clause.wordMeanings.get(position);
            assertEquals("Independently reviewed base for " + word.id, base,
                    specific == null ? link.baseMeaning : specific.baseMeaning);
            TextView note = (TextView) privateField(linked, "note");
            assertEquals(word.id, TextView.VISIBLE, note.getVisibility());
            String visible = note.getText().toString();
            String gloss = ((TextView) privateField(linked, "gloss")).getText().toString();
            assertTrue(word.id + " exposes the reviewed base; note=" + visible + "; gloss=" + gloss,
                    visible.lines().anyMatch(value -> value.equals("आम अर्थ: " + base)) || gloss.endsWith(base));
            assertTrue(word.id + " exposes the reviewed note; actual=" + visible,
                    visible.contains(oracle.getString("required")));
            if (oracle.has("context")) assertTrue(word.id + " keeps the reviewed contextual gloss; actual=" + gloss,
                    gloss.endsWith(oracle.getString("context")));
            if (oracle.has("forbidden")) assertFalse(word.id + " must not expose the old misleading note; actual=" + visible,
                    visible.contains(oracle.getString("forbidden")));
            linked.clearSelection();
        }
        System.out.println("Independent Para 6 base and context examples checked: " + cases.length());
    }

    @Test public void productionTapsForEveryJuzSixWord() throws Exception {
        verifyTraversal(4, 148, 5, 81, 110, 2503, 4, 510);
        verifyTraversal(4, 148, 5, 81, 110, 2503, 4, 360);
    }

    @Test public void juzSixCompleteReviewLiteralTargetsAtBothWidths() throws Exception {
        verifyReviewedLiteralTargets("juz-06-complete-audit-2026-12-07", 6, 6);
    }

    @Test public void juzSixCompleteReviewReverseTargetsAtBothWidthsAndLayouts() throws Exception {
        verifyReviewedReverseTargets("juz-06-complete-audit-2026-12-07", 6, 6);
    }

    @Test public void juzSixCompleteReviewWordMeaningsAtBothWidths() throws Exception {
        verifyReviewedWordMeanings("juz-06-complete-audit-2026-12-07", 6, 6);
    }

    @Test public void juzSixCompleteReviewBaseMeaningsAtBothWidths() throws Exception {
        verifyReviewedWordMeanings("juz-06-complete-audit-2026-12-07", 6, 6, "base-cases.json");
    }

    private static final String PARA_6_FRESH_REREAD = "juz-06-fresh-reread-2026-12-10";

    @Test public void juzSixFreshLiteralTargetsAtBothWidths() throws Exception {
        JSONArray rows = reviewedCases(PARA_6_FRESH_REREAD, "literal-cases.json");
        assertEquals("Every independently reread Para 6 literal case remains", 188, rows.length());
        Context context = contextWithAssets();
        EasyHindiStore store = new EasyHindiStore(context);
        assertTrue(store.available());
        Appearance theme = new Appearance();
        theme.reducedEffects = true;
        int checks = 0;
        try (var controller = org.robolectric.Robolectric.buildActivity(android.app.Activity.class).setup().visible()) {
            for (int width : new int[] {360, 510}) for (int index = 0; index < rows.length(); index++) {
                JSONObject oracle = rows.getJSONObject(index);
                String[] ref = oracle.getString("ref").split(":");
                int surah = Integer.parseInt(ref[0]), number = Integer.parseInt(ref[1]);
                assertTrue("Fresh literal is inside Para 6", inTanzilJuzRange(6, 6, surah, number));
                Ayah ayah = ayah(surah, number);
                List<ContentStore.Word> words = words(ayah);
                int position = oracle.getInt("word");
                ContentStore.Word word = words.stream().filter(value -> value.id.contains(":W:")
                        && value.position == position).findFirst().orElseThrow();
                QuranText arabic = reader(ayah, words, (value, owner) -> fail("Unexpected Para 6 fallback " + value.id), width);
                attachJuzSixArabic(controller.get(), arabic, width);
                HindiSelectionProbe selection = new HindiSelectionProbe();
                LinkedAyahTranslation linked = LinkedAyahTranslation.create(context, arabic, words,
                        store.clauses(surah, number), number == 1 ? store.clauses(1, 1) : List.of(),
                        theme, false, selection, details -> fail("Unexpected Para 6 details fallback"));
                assertNotNull(word.id, linked);
                for (boolean expanded : new boolean[] {false, true}) for (boolean hold : new boolean[] {false, true}) {
                    linked.clearSelection();
                    if (expanded) {
                        ContentStore.Word seed = words.get((words.indexOf(word) + 1) % words.size());
                        assertNotSame("Fresh Arabic selection starts on another word", word, seed);
                        assertTrue("The other word opens the reading clauses", linked.select(seed, true, false));
                    }
                    int callbacks = selection.totalCallbacks;
                    touchJuzTwentyOneSourceWord(ayah, word, arabic, hold);
                    String label = word.id + " at " + width + " expanded=" + expanded + " hold=" + hold;
                    assertEquals(label + " emits one fresh callback", callbacks + 1, selection.totalCallbacks);
                    assertSame(label + " selects exactly the authored word", word, privateField(linked, "selectedWord"));
                    assertEquals(label + " only a hold shows details", hold, detailsVisible(linked));
                    assertArabicUnderlinedWords(arabic, List.of(word));
                    assertEquals(label + " retains one individual word card", List.of(word), linked.detailsSelection().words);
                    String hindi = ((TextView) privateField(linked, "translation")).getText().toString();
                    Set<Integer> expected = new HashSet<>();
                    JSONArray pieces = oracle.getJSONArray("pieces");
                    assertTrue("An independent literal has meaningful fragments", pieces.length() > 0);
                    for (int p = 0; p < pieces.length(); p++) {
                        JSONObject piece = pieces.getJSONObject(p);
                        String anchor = piece.getString("anchor"), fragment = piece.getString("text");
                        int within = anchor.indexOf(fragment);
                        assertFalse("The independent fragment is nonempty", fragment.isBlank());
                        assertTrue("The fragment belongs to its anchor", within >= 0);
                        Matcher match = Pattern.compile(readerLiteral(anchor.substring(0, within))
                                + "(" + readerLiteral(fragment) + ")"
                                + readerLiteral(anchor.substring(within + fragment.length()))).matcher(hindi);
                        assertTrue(label + " contains independent anchor " + anchor, match.find());
                        addMeaningCharacters(expected, hindi, match.start(1), match.end(1));
                        assertFalse(label + " has only one anchor " + anchor, match.find());
                    }
                    assertEquals(label + " paints all and only the independently read Hindi; actual="
                            + selectedHindi(linked), expected, selectedHindiCharacters(linked));
                    assertEquals(label + " exposes the explanation", TextView.VISIBLE,
                            ((TextView) privateField(linked, "note")).getVisibility());
                    checks++;
                }
                linked.clearSelection();
            }
        }
        assertEquals("Each independent literal receives two widths, layouts and gestures", rows.length() * 8, checks);
        System.out.printf("Fresh Para 6 independent literal cases: %d cases, %d real Arabic tap/hold gestures%n", rows.length(), checks);
    }

    @Test public void juzSixFreshReverseTargetsAtBothWidthsAndLayouts() throws Exception {
        assertEquals("Every independent Para 6 reverse case remains", 141,
                reviewedCases(PARA_6_FRESH_REREAD, "reverse-cases.json").length());
        verifyReviewedReverseTargets(PARA_6_FRESH_REREAD, 6, 6);
    }

    @Test public void juzSixFreshIndividualWordCardsAtBothWidths() throws Exception {
        assertEquals("Every independent Para 6 note case remains", 30,
                reviewedCases(PARA_6_FRESH_REREAD, "note-cases.json").length());
        assertEquals("Every independent Para 6 base case remains", 48,
                reviewedCases(PARA_6_FRESH_REREAD, "base-cases.json").length());
        verifyReviewedWordMeanings(PARA_6_FRESH_REREAD, 6, 6);
        verifyReviewedWordMeanings(PARA_6_FRESH_REREAD, 6, 6, "base-cases.json");
    }

    @Test public void juzSixFreshPublishedCardsMatchActualAndroidRuntime() throws Exception {
        EasyHindiStore store = new EasyHindiStore(contextWithAssets());
        assertTrue(store.available());
        Set<String> seen = new HashSet<>();
        int ayahs = 0;
        for (int surah : new int[] {4, 5}) {
            JSONArray rows = new JSONArray(Files.readString(REPO.resolve(
                    String.format(java.util.Locale.ROOT, "data/easy-hindi/%03d.json", surah))));
            for (int index = 0; index < rows.length(); index++) {
                int number = index + 1;
                if (surah == 4 && number < 148 || surah == 5 && number > 81) continue;
                JSONObject row = rows.getJSONObject(index);
                String ref = surah + ":" + number;
                assertEquals("Reviewed paragraph retains canonical identity", ref, row.getString("ref"));
                assertEquals("Every complete reviewed paragraph reaches Android " + ref,
                        row.getString("fullAyahEasy"), store.text("Q:" + ref));
                JSONArray clauses = row.getJSONArray("clauses");
                for (int c = 0; c < clauses.length(); c++) {
                    JSONArray tokens = clauses.getJSONObject(c).getJSONArray("arTokens");
                    for (int t = 0; t < tokens.length(); t++) {
                        JSONObject expected = tokens.getJSONObject(t);
                        int position = Integer.parseInt(expected.getString("id").substring(1));
                        String id = "Q:" + ref + ":W:" + position;
                        assertTrue("Each reviewed body card occurs once " + id, seen.add(id));
                        ReadingAlignment.WordMeaning actual = store.wordMeaning(id, "Q:" + ref, position);
                        assertNotNull("Each individual card reaches Android " + id, actual);
                        assertEquals("Reviewed base meaning " + id, expected.getString("baseMeaning"), actual.baseMeaning);
                        assertEquals("Reviewed contextual meaning " + id, expected.getString("contextMeaning"), actual.contextMeaning);
                        assertEquals("Reviewed teaching note " + id, expected.getString("teacherNote"), actual.teacherNote);
                    }
                }
                ayahs++;
            }
        }
        assertEquals("Every Para 6 ayah is checked", 110, ayahs);
        assertEquals("All reviewed Para 6 body-word triplets are checked", 2503, seen.size());
    }

    private static void attachJuzSixArabic(android.app.Activity activity, QuranText arabic, int width) {
        activity.setContentView(arabic, new android.view.ViewGroup.LayoutParams(width,
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT));
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
        arabic.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
        arabic.layout(0, 0, arabic.getMeasuredWidth(), arabic.getMeasuredHeight());
        assertTrue("A real attached Arabic view is required for scheduled holds", arabic.isAttachedToWindow());
        assertEquals("Native Arabic gestures retain the requested mobile width", width, arabic.getWidth());
    }

    private static final String PARA_7_FRESH_REREAD = "juz-07-reread-2026-12-09";

    @Test public void juzSevenSelectsPreciseHindiPhrases() throws Exception {
        verifyLiteralPhrases(List.of(
                o(5, 82, 17, p("बेशक हम")),
                o(5, 99, 1, p("सिर्फ़")), o(5, 99, 2, p("के ज़िम्मे")),
                o(5, 99, 3, p("रसूल")), o(5, 99, 4, p("सिर्फ़")),
                o(5, 99, 5, p("पैगाम पहुँचा देना है")),
                o(5, 110, 14, p("रूह"), p("पाक रूह के ज़रिए", "के ज़रिए")),
                o(5, 110, 15, p("पाक रूह", "पाक")),
                o(5, 117, 2, p("मैंने"), p("वही कहा", "कहा")), o(5, 117, 3, p("उनसे")),
                o(6, 32, 2, p("की ज़िंदगी")), o(6, 32, 3, p("दुनिया")),
                o(6, 48, 2, p("हम रसूलों", "हम"), p("भेजते हैं")), o(6, 48, 3, p("रसूलों को")),
                o(6, 57, 15, p("फैसला सिर्फ़", "फैसला")),
                o(6, 59, 30, p("सब एक", "एक"), p("किताब")), o(6, 59, 31, p("साफ़")),
                o(6, 109, 1, p("और वे"), p("कसमें खाते हैं")), o(6, 109, 3, p("पक्की-पक्की")),
                o(6, 109, 4, p("कसमें"))));
    }

    @Test public void juzSevenSeparatesWordEndingsAndClauseConnectors() throws Exception {
        for (int width : new int[]{360, 510}) {
            verifyLiteralPhrases(List.of(
                    o(5, 82, 22, p("पादरी")),
                    o(5, 82, 23, p("और ईसाई संन्यासी हैं")),
                    o(5, 89, 2, p("तुम्हें नहीं पकड़ता", "तुम्हें"), p("नहीं पकड़ता", "पकड़ता")),
                    o(5, 89, 8, p("तुम्हें जवाबदेह ठहराता है")),
                    o(6, 17, 14, p("हर चीज़ पर", "पर")),
                    o(5, 87, 2, p("ईमान वालो", "वालो")),
                    o(5, 87, 3, p("ईमान वालो", "ईमान")),
                    o(5, 106, 34, p("अगर तुम्हें शक", "अगर"), p("तो वे अल्लाह", "तो")),
                    o(6, 72, 6, p("जिसके पास", "जिस")),
                    o(6, 72, 7, p("जिसके पास", "के पास"))), width);
        }
        verifyParaThreeFourReverseCase(5, 89, 2, "तुम्हें नहीं पकड़ता", "तुम्हें");
        verifyParaThreeFourReverseCase(5, 89, 8, "तुम्हें जवाबदेह", "तुम्हें");
        verifyParaThreeFourReverseCase(6, 17, 14, "हर चीज़ पर", "पर");
        verifyParaThreeFourReverseCase(5, 106, 34, "तो वे अल्लाह", "तो");
        verifyParaThreeFourReverseCase(6, 72, 7, "जिसके पास", "के");
    }

    @Test public void productionTapsForEveryJuzSevenWord() throws Exception {
        verifyTraversal(5, 82, 6, 110, 149, 2774, 4, 360, true);
        verifyTraversal(5, 82, 6, 110, 149, 2774, 4, 510, true);
    }

    @Test public void juzSevenFreshRereadLiteralTargetsAtBothWidths() throws Exception {
        assertEquals("All 120 independently authored Para 7 literal expectations remain active", 120,
                reviewedCases(PARA_7_FRESH_REREAD, "native-literal-cases.json").length());
        verifyReviewedLiteralTargets(PARA_7_FRESH_REREAD, 7, 7, "native-literal-cases.json");
    }

    @Test public void juzSevenFreshRereadReverseTargetsAtBothWidthsAndLayouts() throws Exception {
        assertEquals("All 94 independently authored Para 7 reverse expectations remain active", 94,
                reviewedCases(PARA_7_FRESH_REREAD, "native-reverse-cases.json").length());
        verifyReviewedReverseTargets(PARA_7_FRESH_REREAD, 7, 7, "native-reverse-cases.json");
    }

    @Test public void juzSevenFreshRereadWordCardsAtBothWidths() throws Exception {
        assertEquals("All 95 independently authored Para 7 word-card expectations remain active", 95,
                reviewedCases(PARA_7_FRESH_REREAD, "native-card-cases.json").length());
        verifyReviewedWordMeanings(PARA_7_FRESH_REREAD, 7, 7, "native-card-cases.json");
    }

    @Test public void juzSevenFreshRereadClausesKeepCompleteSentences() throws Exception {
        JSONArray cases = reviewedCases(PARA_7_FRESH_REREAD, "native-clause-cases.json");
        assertEquals("Twelve independently read Para 7 clause expectations remain active", 12, cases.length());
        Context context = contextWithAssets();
        EasyHindiStore store = new EasyHindiStore(context);
        assertTrue("Shipped Hindi assets are available", store.available());
        Appearance theme = new Appearance();
        theme.reducedEffects = true;
        int boundaryTaps = 0;
        for (int width : new int[] {360, 510}) for (int i = 0; i < cases.length(); i++) {
            JSONObject oracle = cases.getJSONObject(i);
            String[] ref = oracle.getString("ref").split(":");
            int surah = Integer.parseInt(ref[0]), number = Integer.parseInt(ref[1]);
            assertTrue("The reviewed complete clause is inside Para 7", inTanzilJuzRange(7, 7, surah, number));
            int firstPosition = oracle.getInt("startWord"), lastPosition = oracle.getInt("endWord");
            Ayah ayah = ayah(surah, number);
            List<ContentStore.Word> words = words(ayah);
            List<ReadingAlignment.Clause> clauses = store.clauses(surah, number);
            List<ReadingAlignment.Clause> matches = clauses.stream().filter(clause ->
                    clause.links.get(0).firstWord == firstPosition
                            && clause.links.get(clause.links.size() - 1).lastWord == lastPosition).toList();
            assertEquals("The independent clause range exists exactly once " + ayah.id, 1, matches.size());
            ReadingAlignment.Clause reviewed = matches.get(0);
            String expectedHindi = oracle.getString("hindi");
            assertEquals("The complete clause retains the independently reviewed Hindi " + ayah.id,
                    expectedHindi, reviewed.hindi.stream().map(segment -> segment.text)
                            .collect(java.util.stream.Collectors.joining()));
            if (oracle.has("noteContains")) assertTrue("The clause keeps its specific explanation " + ayah.id,
                    reviewed.note.contains(oracle.getString("noteContains")));
            QuranText arabic = reader(ayah, words, (word, owner) -> fail("Unexpected source fallback"), width);
            LinkedAyahTranslation linked = LinkedAyahTranslation.create(context, arabic, words,
                    clauses, List.of(), theme, false,
                    (owner, word, fromArabic, hold) -> owner.select(word, fromArabic, hold),
                    details -> fail("Unexpected details action"));
            assertNotNull(ayah.id, linked);
            TextView hindi = (TextView) privateField(linked, "translation");
            assertEquals("The collapsed reader retains the complete paragraph " + ayah.id,
                    store.text(ayah.id), hindi.getText().toString());
            List<String> paragraphs = clauses.stream().map(clause -> clause.hindi.stream()
                    .map(segment -> segment.text).collect(java.util.stream.Collectors.joining())).toList();
            ContentStore.Word first = words.stream().filter(word -> word.id.contains(":W:")
                    && word.position == firstPosition).findFirst().orElseThrow();
            ContentStore.Word last = words.stream().filter(word -> word.id.contains(":W:")
                    && word.position == lastPosition).findFirst().orElseThrow();
            for (ContentStore.Word word : List.of(first, last))
                for (boolean expandedStart : new boolean[] {false, true}) {
                    linked.clearSelection();
                    if (expandedStart) assertTrue("Start from a different selected word",
                            linked.select(words.get((words.indexOf(word) + 1) % words.size()), true, false));
                    Layout layout = arabic.getLayout();
                    int wordStart = start(ayah, word), line = layout.getLineForOffset(wordStart);
                    RectF bounds = new RectF();
                    assertTrue(new RoundedTextHighlight(context).boundsForLine(layout, wordStart,
                            Math.min(end(ayah, word), layout.getLineVisibleEnd(line)), line, bounds));
                    assertTrue("Reviewed clause boundary tap " + word.id, tap(arabic, line, bounds.centerX()));
                    assertSame("Only the touched Arabic word is selected", word, privateField(linked, "selectedWord"));
                    assertArabicUnderlinedWords(arabic, List.of(word));
                    assertEquals("Clause paint starts at the independent boundary",
                            start(ayah, first), privateField(arabic, "clauseStart"));
                    assertEquals("Clause paint ends at the independent boundary",
                            end(ayah, last), privateField(arabic, "clauseEnd"));
                    assertEquals("Expanded layout preserves every clause in order",
                            String.join("\n\n", paragraphs), hindi.getText().toString());
                    TextView note = (TextView) privateField(linked, "note");
                    assertEquals("The complete clause explanation is visible", TextView.VISIBLE, note.getVisibility());
                    assertTrue("The complete reviewed clause note remains visible " + word.id,
                            note.getText().toString().contains(reviewed.note.trim()));
                    boundaryTaps++;
                }
            linked.clearSelection();
        }
        assertEquals("Twelve clauses, both boundaries, both starting layouts and both widths", 96, boundaryTaps);
        System.out.println("Para 7 fresh clauses: " + boundaryTaps + " exact native boundary taps");
    }

    @Test public void juzSixAndSevenFinalLiteralTargetsAtBothWidths() throws Exception {
        verifyReviewedLiteralTargets("juz-06-07-fixes-2026-12-07", 6, 7);
    }

    @Test public void juzSixAndSevenIndependentReverseTargetsAtBothWidthsAndLayouts() throws Exception {
        verifyReviewedReverseTargets("juz-06-07-fixes-2026-12-07", 6, 7);
    }

    @Test public void juzSixAndSevenFinalWordMeaningsAtBothWidths() throws Exception {
        verifyReviewedWordMeanings("juz-06-07-fixes-2026-12-07", 6, 7);
    }

    @Test public void juzEightSelectsPreciseHindiPhrases() throws Exception {
        verifyLiteralPhrases(List.of(
                o(6, 111, 13, p(" न लाते", "न")),
                o(6, 112, 3, p("हर"), p("नबी के लिए", "के लिए")), o(6, 112, 4, p("नबी")),
                o(6, 116, 11, p("वे सिर्फ़ अंदाज़ों", "सिर्फ़")),
                o(6, 116, 12, p("वे सिर्फ़ अंदाज़ों", "वे"), p("के पीछे चलते हैं")),
                o(6, 116, 13, p("वे सिर्फ़ अंदाज़ों", "सिर्फ़")),
                o(6, 125, 24, p("सज़ा")), o(6, 126, 4, p("सीधा")),
                o(6, 143, 17, p("के पेट")), o(6, 144, 13, p("पल रहे हैं")),
                o(6, 151, 39, p("सीख उसने तुम्हें दी है")),
                o(6, 157, 5, p("उतरती")), o(6, 157, 6, p("हम पर")),
                // Published 1.3.99 clarifies the wrongdoing; the Arabic owner is unchanged.
                o(6, 164, 11, p("जो गुनाह करता है")), o(6, 164, 12, p("हर इंसान", "हर")),
                o(6, 164, 13, p("हर इंसान", "इंसान")), o(6, 164, 14, p("उसी")),
                o(7, 5, 3, p("उनकी पुकार")), o(7, 5, 9, p("उन्होंने कहा")),
                o(7, 12, 2, p("किस बात ने")), o(7, 43, 33, p("तुम्हें इसका वारिस बनाया गया है")),
                o(7, 43, 36, p("काम करते")), o(7, 52, 9, p("लोगों के लिए")),
                o(7, 52, 10, p("ईमान वाले")), o(7, 85, 12, p("इबादत के लायक"))));
    }

    @Test public void productionTapsForEveryJuzEightWord() throws Exception {
        verifyTraversal(6, 111, 7, 87, 142, 2566, 4, 360);
        verifyTraversal(6, 111, 7, 87, 142, 2566, 4, 510);
    }

    private static final String PARA_8_FRESH_REREAD = "juz-08-fresh-reread-2026-12-09";

    @Test public void juzEightFreshLiteralSelectionsAtBothWidths() throws Exception {
        assertEquals("Independent Para 8 literal fixture inventory", 43,
                reviewedCases(PARA_8_FRESH_REREAD, "literal-cases.json").length());
        verifyReviewedLiteralTargets(PARA_8_FRESH_REREAD, 8, 8);
    }

    @Test public void juzEightFreshExactReverseTargetsAtBothWidthsAndLayouts() throws Exception {
        assertEquals("Independent Para 8 reverse fixture inventory", 65,
                reviewedCases(PARA_8_FRESH_REREAD, "reverse-cases.json").length());
        verifyReviewedReverseTargets(PARA_8_FRESH_REREAD, 8, 8);
    }

    @Test public void juzEightFreshIndividualMeaningsAndNotesAtBothWidths() throws Exception {
        assertEquals("Independent Para 8 card fixture inventory", 32,
                reviewedCases(PARA_8_FRESH_REREAD, "base-cases.json").length());
        verifyReviewedWordMeanings(PARA_8_FRESH_REREAD, 8, 8, "base-cases.json");
    }

    @Test public void juzEightPublishedCardsMatchActualAndroidRuntime() throws Exception {
        EasyHindiStore store = new EasyHindiStore(contextWithAssets());
        assertTrue(store.available());
        Set<String> seen = new HashSet<>();
        int ayahs = 0;
        for (int surah : new int[] {6, 7}) {
            JSONArray rows = new JSONArray(Files.readString(REPO.resolve(
                    String.format(java.util.Locale.ROOT, "data/easy-hindi/%03d.json", surah))));
            for (int index = 0; index < rows.length(); index++) {
                int number = index + 1;
                if (surah == 6 && number < 111 || surah == 7 && number > 87) continue;
                JSONObject row = rows.getJSONObject(index);
                String ref = surah + ":" + number;
                assertEquals("Reviewed ayahs retain their canonical identity", ref, row.getString("ref"));
                assertEquals("Reviewed paragraph reaches the Android reader " + ref,
                        row.getString("fullAyahEasy"), store.text("Q:" + ref));
                JSONArray clauses = row.getJSONArray("clauses");
                for (int c = 0; c < clauses.length(); c++) {
                    JSONArray tokens = clauses.getJSONObject(c).getJSONArray("arTokens");
                    for (int t = 0; t < tokens.length(); t++) {
                        JSONObject expected = tokens.getJSONObject(t);
                        int position = Integer.parseInt(expected.getString("id").substring(1));
                        String id = "Q:" + ref + ":W:" + position;
                        assertTrue("Each reviewed card appears once " + id, seen.add(id));
                        ReadingAlignment.WordMeaning actual = store.wordMeaning(id, "Q:" + ref, position);
                        assertNotNull("Every word exposes its own Android-loaded card " + id, actual);
                        assertEquals("Reviewed base meaning " + id, expected.getString("baseMeaning"), actual.baseMeaning);
                        assertEquals("Reviewed contextual meaning " + id, expected.getString("contextMeaning"), actual.contextMeaning);
                        assertEquals("Reviewed teaching note " + id, expected.getString("teacherNote"), actual.teacherNote);
                    }
                }
                ayahs++;
            }
        }
        assertEquals("Every Para 8 ayah is checked", 142, ayahs);
        assertEquals("Every Para 8 word card is checked", 2566, seen.size());
    }

    @Test public void juzEightDisplayedContinuationsSelectOnlyExactEarlierWords() throws Exception {
        JSONArray cases = reviewedCases(PARA_8_FRESH_REREAD, "connected-continuation-cases.json");
        assertEquals("Two independent earlier Arabic identities supply all nine fragments", 2, cases.length());
        Context context = contextWithAssets();
        EasyHindiStore store = new EasyHindiStore(context);
        int arabicChecks = 0, hindiChecks = 0;
        try (var controller = org.robolectric.Robolectric.buildActivity(android.app.Activity.class).setup().visible()) {
            for (int width : new int[] {360, 510}) for (int index = 0; index < cases.length(); index++) {
                JSONObject oracle = cases.getJSONObject(index);
                HindiSelectionProbe probe = new HindiSelectionProbe();
                AtomicReference<LinkedAyahTranslation> active = new AtomicReference<>();
                LinkedAyahTranslation.Selection selection = pageContinuationSelection(active, probe);
                android.widget.LinearLayout panel = new android.widget.LinearLayout(controller.get());
                panel.setOrientation(android.widget.LinearLayout.VERTICAL);
                Map<String, ContinuedReader> page = displayedContinuationPage(context, store,
                        oracle.getJSONArray("pageRefs"), width, selection,
                        target -> fail("An exact displayed source must select inline: " + target), panel, "", "");
                controller.get().setContentView(panel);
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
                ContinuedReader source = page.get(oracle.getString("sourceRef"));
                ContentStore.Word expected = continuedWord(source, oracle.getInt("sourceWord"));
                ContentStore.Word neighbor = continuedWord(source, oracle.getInt("neighborWord"));
                assertNotEquals(expected.id, neighbor.id);
                for (boolean expanded : new boolean[] {false, true}) for (boolean hold : new boolean[] {false, true}) {
                    clearContinuationPage(page, active);
                    if (expanded) selection.choose(source.linked, neighbor, true, false);
                    clearContinuationInvalidations(page, oracle);
                    int callbacks = probe.totalCallbacks;
                    touchJuzTwentyOneSourceWord(source.ayah, expected, source.arabic, hold);
                    String label = expected.id + " displayed at " + width + " expanded=" + expanded + " hold=" + hold;
                    assertEquals(label + " has one source callback", callbacks + 1, probe.totalCallbacks);
                    assertConnectedContinuationState(page, oracle, expected, hold, label);
                    assertContinuationInvalidations(page, oracle, label);
                    JSONArray children = oracle.getJSONArray("children");
                    for (int child = 0; child < children.length(); child++) {
                        assertContinuationBitmap(page.get(children.getJSONObject(child).getString("ref")), width, true);
                    }
                    clearContinuationInvalidations(page, oracle);
                    tapArabicNoteFixture(source.ayah, neighbor, source.arabic);
                    assertContinuationInvalidations(page, oracle, label + " neighbor");
                    for (int child = 0; child < children.length(); child++) {
                        ContinuedReader dependent = page.get(children.getJSONObject(child).getString("ref"));
                        assertTrue(label + " neighboring word clears every child", selectedHindiCharacters(dependent.linked).isEmpty());
                        assertContinuationBitmap(dependent, width, false);
                    }
                    source.linked.clearSelection();
                    arabicChecks++;
                    for (int child = 0; child < children.length(); child++) {
                        JSONObject childOracle = children.getJSONObject(child);
                        ContinuedReader dependent = page.get(childOracle.getString("ref"));
                        JSONArray pieces = childOracle.getJSONArray("pieces");
                        for (int pieceIndex = 0; pieceIndex < pieces.length(); pieceIndex++) {
                            JSONObject piece = pieces.getJSONObject(pieceIndex);
                            String anchor = piece.getString("anchor"), fragment = piece.getString("text");
                            Matcher tokens = Pattern.compile("[\\p{L}\\p{M}\\p{N}]+").matcher(fragment);
                            while (tokens.find()) {
                                clearContinuationPage(page, active);
                                if (expanded) selection.choose(dependent.linked, continuedWord(dependent, 1), true, false);
                                clearContinuationInvalidations(page, oracle);
                                int before = probe.callbacks;
                                callbacks = probe.totalCallbacks;
                                touchHindiFragmentAt(continuedHindi(dependent), anchor, tokens.group(),
                                        anchor.indexOf(fragment) + tokens.start(), hold, width);
                                probe.assertGesture(before, expected, hold, label + " reverse " + tokens.group());
                                assertEquals(label + " reverse emits one exact source callback", callbacks + 1, probe.totalCallbacks);
                                assertConnectedContinuationState(page, oracle, expected, hold, label + " reverse");
                                assertContinuationInvalidations(page, oracle, label + " reverse");
                                clearContinuationInvalidations(page, oracle);
                                source.linked.clearSelection();
                                assertContinuationInvalidations(page, oracle, label + " clear");
                                for (ContinuedReader reader : page.values()) assertTrue(label + " clear removes all paint",
                                        selectedHindiCharacters(reader.linked).isEmpty());
                                hindiChecks++;
                            }
                        }
                    }
                }
                clearContinuationPage(page, active);
            }
        }
        assertEquals("Two sources, two widths, two initial layouts, tap and hold", 16, arabicChecks);
        assertEquals("Nine continued lexical targets, two widths/layouts and gestures", 72, hindiChecks);
        System.out.printf("Para 8 production page routing: %d Arabic and %d Hindi gestures, exact source/child paint, native bitmap paint and all-child invalidation%n",
                arabicChecks, hindiChecks);
    }

    @Test public void juzEightDisplayedContinuationsKeepMissingSourceFallback() throws Exception {
        JSONArray cases = reviewedCases(PARA_8_FRESH_REREAD, "connected-continuation-cases.json");
        Context context = contextWithAssets(); EasyHindiStore store = new EasyHindiStore(context);
        int checks = 0;
        for (int width : new int[] {360, 510}) for (int index = 0; index < cases.length(); index++) {
            JSONObject oracle = cases.getJSONObject(index);
            HindiSelectionProbe probe = new HindiSelectionProbe();
            AtomicReference<LinkedAyahTranslation> active = new AtomicReference<>();
            List<String> opened = new ArrayList<>();
            android.widget.LinearLayout panel = new android.widget.LinearLayout(context);
            Map<String, ContinuedReader> page = displayedContinuationPage(context, store,
                    oracle.getJSONArray("pageRefs"), width, pageContinuationSelection(active, probe), opened::add,
                    panel, oracle.getString("sourceRef"), "");
            String expected = "Q:" + oracle.getString("sourceRef") + ":W:" + oracle.getInt("sourceWord");
            JSONArray children = oracle.getJSONArray("children");
            for (int child = 0; child < children.length(); child++) {
                JSONObject childOracle = children.getJSONObject(child);
                ContinuedReader dependent = page.get(childOracle.getString("ref"));
                JSONArray pieces = childOracle.getJSONArray("pieces");
                for (int pieceIndex = 0; pieceIndex < pieces.length(); pieceIndex++) {
                    JSONObject piece = pieces.getJSONObject(pieceIndex);
                    String anchor = piece.getString("anchor"), fragment = piece.getString("text");
                    for (boolean expanded : new boolean[] {false, true}) for (boolean hold : new boolean[] {false, true}) {
                        Matcher tokens = Pattern.compile("[\\p{L}\\p{M}\\p{N}]+").matcher(fragment);
                        while (tokens.find()) {
                            clearContinuationPage(page, active); opened.clear();
                            if (expanded) dependent.linked.select(continuedWord(dependent, 1), true, true);
                            int callbacks = probe.totalCallbacks;
                            touchHindiFragmentAt(continuedHindi(dependent), anchor, tokens.group(),
                                    anchor.indexOf(fragment) + tokens.start(), hold, width);
                            assertEquals("Missing source opens only its full canonical identity", List.of(expected), opened);
                            assertEquals("No same-position word in another displayed ayah is substituted", callbacks, probe.totalCallbacks);
                            for (ContinuedReader reader : page.values()) {
                                assertNull(privateField(reader.linked, "selectedWord"));
                                assertTrue(selectedHindiCharacters(reader.linked).isEmpty());
                                assertEquals(false, detailsVisible(reader.linked));
                            }
                            checks++;
                        }
                    }
                }
            }
        }
        assertEquals("All nine lexical continuations retain fallback at both widths/layouts and gestures", 72, checks);
        System.out.println("Para 8 production routing missing-source fallback gestures: " + checks);
    }

    @Test public void juzNineSelectsPreciseHindiPhrases() throws Exception {
        verifyLiteralPhrases(List.of(
                o(7, 88, 3, p("घमंड करने वाले", "वाले")), o(7, 88, 4, p("घमंड करने")),
                o(7, 88, 5, p("क़ौम के", "के")), o(7, 88, 10, p("ईमान लाने")),
                o(7, 89, 15, p("और हमारे लिए", "और"), p("मुमकिन नहीं", "नहीं")),
                o(7, 89, 16, p("मुमकिन")), o(7, 89, 17, p("हमारे लिए")),
                o(7, 89, 26, p("समाई हुई है")), o(7, 89, 30, p("की जानकारी में")),
                o(7, 96, 18, p("वे जो करते रहे", "करते")),
                o(7, 100, 4, p("के वारिस बने हैं")),
                o(7, 105, 17, p("की औलाद को")), o(7, 105, 18, p("इस्राईल")),
                o(7, 117, 9, p("निगलने लगी")), o(7, 117, 10, p("जो कुछ"), p("उसे")),
                o(7, 123, 6, p("इससे पहले कि", "कि")), o(7, 123, 8, p("मैं तुम्हें इजाज़त", "तुम्हें")),
                o(7, 147, 13, p("काम करते")), o(7, 150, 24, p("के बेटे")), o(7, 150, 25, p("मेरी माँ")),
                o(7, 158, 8, p("सभी")), o(7, 158, 16, p("सिवा")), o(7, 158, 17, p("उसके सिवा", "उसके")),
                o(7, 163, 27, p("हुक्म तोड़ते")), o(7, 166, 5, p("उन्हें रोका गया था")),
                o(7, 184, 5, p("कोई पागलपन", "कोई")), o(7, 184, 6, p("पागलपन")),
                o(7, 205, 8, p("ऊँची आवाज़")), o(7, 205, 10, p("बोले")),
                o(8, 7, 12, p("हथियार")), o(8, 15, 3, p("ईमान वालो", "ईमान")),
                o(8, 27, 11, p("जानते-बूझते")), o(8, 35, 7, p("सीटियाँ बजाना")),
                o(8, 35, 8, p("और तालियाँ बजाना")), o(8, 39, 15, p("वे जो करते", "वे"), p("करते हैं"))));
    }

    @Test public void productionTapsForEveryJuzNineWord() throws Exception {
        verifyTraversal(7, 88, 8, 40, 159, 2487, 4, 360);
        verifyTraversal(7, 88, 8, 40, 159, 2487, 4, 510);
    }

    @Test public void juzNineFreshReviewedSelectionsAtBothWidths() throws Exception {
        verifyReviewedLiteralTargets("juz-09-deep-review-2026-12-09", 9, 9, "literal-cases.json");
    }

    @Test public void juzNineFreshReviewedHindiOwnersAtBothWidths() throws Exception {
        verifyReviewedReverseTargets("juz-09-deep-review-2026-12-09", 9, 9, "reverse-cases.json");
    }

    @Test public void juzNineFreshReviewedWordCardsAtBothWidths() throws Exception {
        verifyReviewedWordMeanings("juz-09-deep-review-2026-12-09", 9, 9, "base-cases.json");
    }

    @Test public void juzNinePublishedCardsMatchActualAndroidRuntime() throws Exception {
        EasyHindiStore store = new EasyHindiStore(contextWithAssets());
        assertTrue(store.available());
        Set<String> seen = new HashSet<>();
        int ayahs = 0;
        for (int surah : new int[] {7, 8}) {
            JSONArray rows = new JSONArray(Files.readString(REPO.resolve(
                    String.format(java.util.Locale.ROOT, "data/easy-hindi/%03d.json", surah))));
            for (int index = 0; index < rows.length(); index++) {
                int number = index + 1;
                if (surah == 7 && (number < 88 || number > 206)
                        || surah == 8 && (number < 1 || number > 40)) continue;
                JSONObject row = rows.getJSONObject(index);
                String ref = surah + ":" + number;
                assertEquals("Reviewed ayahs retain their canonical identity", ref, row.getString("ref"));
                assertEquals("Reviewed paragraph reaches the Android reader " + ref,
                        row.getString("fullAyahEasy"), store.text("Q:" + ref));
                JSONArray clauses = row.getJSONArray("clauses");
                for (int c = 0; c < clauses.length(); c++) {
                    JSONArray tokens = clauses.getJSONObject(c).getJSONArray("arTokens");
                    for (int t = 0; t < tokens.length(); t++) {
                        JSONObject expected = tokens.getJSONObject(t);
                        int position = Integer.parseInt(expected.getString("id").substring(1));
                        String id = "Q:" + ref + ":W:" + position;
                        assertTrue("Each reviewed card appears once " + id, seen.add(id));
                        ReadingAlignment.WordMeaning actual = store.wordMeaning(id, "Q:" + ref, position);
                        assertNotNull("Every word exposes its own Android-loaded card " + id, actual);
                        assertEquals("Reviewed base meaning " + id,
                                expected.getString("baseMeaning"), actual.baseMeaning);
                        assertEquals("Reviewed contextual meaning " + id,
                                expected.getString("contextMeaning"), actual.contextMeaning);
                        assertEquals("Reviewed teaching note " + id,
                                expected.getString("teacherNote"), actual.teacherNote);
                    }
                }
                ayahs++;
            }
        }
        assertEquals("Every Para 9 ayah is checked", 159, ayahs);
        assertEquals("Every Para 9 word card is checked", 2487, seen.size());
    }

    @Test public void juzTenSelectsPreciseHindiPhrases() throws Exception {
        verifyLiteralPhrases(List.of(
                o(8, 41, 4, p("जो भी माल", "भी")), o(8, 41, 5, p("जो भी माल", "माल")),
                o(8, 43, 19, p("बातें")), o(8, 43, 20, p("दिलों की")),
                o(8, 45, 2, p("वालो")), o(8, 45, 3, p("ऐ ईमान वालो", "ईमान")),
                o(8, 51, 3, p("किए हैं")), o(8, 51, 4, p("तुमने ख़ुद")),
                o(8, 56, 7, p("मौके पर", "पर")), o(8, 56, 8, p("हर मौके", "हर")), o(8, 56, 9, p("मौके")),
                o(9, 7, 19, p("उनके साथ अपना", "उनके साथ")),
                o(9, 17, 9, p("ख़िलाफ़")), o(9, 17, 10, p("अपने ही")), o(9, 17, 11, p("अपने इनकार की")),
                o(9, 29, 8, p("आखिरी")), o(9, 29, 26, p("अपने हाथ से", "से")), o(9, 29, 27, p("अपने हाथ")),
                o(9, 43, 10, p("सच बोलने वालों का", "वालों का")), o(9, 43, 11, p("सच बोलने")),
                o(9, 66, 9, p("एक टोली को", "को")), o(9, 66, 10, p("एक टोली")),
                o(9, 83, 21, p("पहली")), o(9, 83, 22, p("पहली बार", "बार")),
                o(9, 86, 11, p("मालदार लोग", "लोग")), o(9, 86, 12, p("मालदार"))));
    }

    @Test public void productionTapsForEveryJuzTenWord() throws Exception {
        verifyTraversal(8, 41, 9, 92, 127, 2389, 0, 360);
        verifyTraversal(8, 41, 9, 92, 127, 2389, 0, 510);
    }

    private static final String PARA_10_DEEP_REVIEW = "juz-10-deep-review-2026-12-09";

    @Test public void juzTenFreshReviewedSelectionsAtBothWidths() throws Exception {
        verifyReviewedLiteralTargets(PARA_10_DEEP_REVIEW, 10, 10);
    }

    @Test public void juzTenFreshReviewedHindiOwnersAtBothWidths() throws Exception {
        verifyReviewedReverseTargets(PARA_10_DEEP_REVIEW, 10, 10);
    }

    @Test public void juzTenFreshReviewedWordCardsAtBothWidths() throws Exception {
        verifyReviewedWordMeanings(PARA_10_DEEP_REVIEW, 10, 10, "base-cases.json");
    }

    @Test public void juzTenPublishedCardsMatchActualAndroidRuntime() throws Exception {
        EasyHindiStore store = new EasyHindiStore(contextWithAssets());
        assertTrue(store.available());
        Set<String> seen = new HashSet<>();
        int ayahs = 0;
        for (int surah : new int[] {8, 9}) {
            JSONArray rows = new JSONArray(Files.readString(REPO.resolve(
                    String.format(java.util.Locale.ROOT, "data/easy-hindi/%03d.json", surah))));
            for (int index = 0; index < rows.length(); index++) {
                int number = index + 1;
                if (surah == 8 && number < 41 || surah == 9 && number > 92) continue;
                JSONObject row = rows.getJSONObject(index);
                String ref = surah + ":" + number;
                assertEquals("Reviewed ayahs retain their canonical identity", ref, row.getString("ref"));
                assertEquals("Reviewed paragraph reaches the Android reader " + ref,
                        row.getString("fullAyahEasy"), store.text("Q:" + ref));
                JSONArray clauses = row.getJSONArray("clauses");
                for (int c = 0; c < clauses.length(); c++) {
                    JSONArray tokens = clauses.getJSONObject(c).getJSONArray("arTokens");
                    for (int t = 0; t < tokens.length(); t++) {
                        JSONObject expected = tokens.getJSONObject(t);
                        int position = Integer.parseInt(expected.getString("id").substring(1));
                        String id = "Q:" + ref + ":W:" + position;
                        assertTrue("Each reviewed card appears once " + id, seen.add(id));
                        ReadingAlignment.WordMeaning actual = store.wordMeaning(id, "Q:" + ref, position);
                        assertNotNull("Every word exposes its own Android-loaded card " + id, actual);
                        assertEquals("Reviewed base meaning " + id, expected.getString("baseMeaning"), actual.baseMeaning);
                        assertEquals("Reviewed contextual meaning " + id, expected.getString("contextMeaning"), actual.contextMeaning);
                        assertEquals("Reviewed teaching note " + id, expected.getString("teacherNote"), actual.teacherNote);
                    }
                }
                ayahs++;
            }
        }
        assertEquals("Every Para 10 ayah is checked", 127, ayahs);
        assertEquals("Every Para 10 word card is checked", 2389, seen.size());
    }

    @Test public void juzEightToTenReviewedLiteralTargetsAtBothWidths() throws Exception {
        verifyReviewedLiteralTargets("juz-08-10-final-audit-2026-12-07", 8, 10);
    }

    @Test public void juzFiveToTenRereadLiteralTargetsAtBothWidths() throws Exception {
        verifyReviewedLiteralTargets("juz-05-10-rereview-2026-12-07", 5, 10);
    }

    @Test public void juzFiveToTenRereadIndependentReverseTargetsAtBothWidths() throws Exception {
        verifyReviewedReverseTargets("juz-05-10-rereview-2026-12-07", 5, 10);
    }

    @Test public void juzFiveToTenRereadWordMeaningsAtBothWidths() throws Exception {
        verifyReviewedWordMeanings("juz-05-10-rereview-2026-12-07", 5, 10);
    }

    @Test public void juzFiveToTenRereadSuppliedWordsRemainNeutral() throws Exception {
        // These phrases were independently read before the fixtures were authored.
        // A supplied Hindi connector must not create an Arabic callback or alter
        // an existing selection, for either a fresh tap or a hold in either layout.
        JSONArray cases = new JSONArray(Files.readString(REPO.resolve(
                "docs/easy-hindi-reviews/juz-05-10-rereview-2026-12-07/neutral-cases.json")));
        assertTrue("Independently reviewed neutral phrases are present", cases.length() > 0);
        EasyHindiStore store = new EasyHindiStore(contextWithAssets());
        assertTrue(store.available());
        int neutralCases = 0, replacedCases = 0;
        for (int i = 0; i < cases.length(); i++) {
            JSONObject row = cases.getJSONObject(i);
            String[] ref = row.getString("ref").split(":");
            assertEquals("Neutral fixture has surah and ayah", 2, ref.length);
            int surah = Integer.parseInt(ref[0]), number = Integer.parseInt(ref[1]);
            assertTrue("Neutral case belongs to the reviewed paras",
                    inTanzilJuzRange(5, 10, surah, number));
            if (row.has("replacementAnchor")) {
                // The complete Para 6 reread removed supplied lexical connectors
                // instead of assigning them an invented Arabic owner. Retain the
                // old fixture wording as history and check its reviewed replacement;
                // the strict complete traversal tests every remaining Hindi word.
                assertTrue("Only the complete Para 6 reread replaces these historical fixtures",
                        inTanzilJuzRange(6, 6, surah, number));
                String current = store.text("Q:" + surah + ":" + number);
                assertNotNull("Reviewed replacement ayah loads", current);
                assertFalse("Removed supplied wording stays absent: " + row.getString("ref"),
                        current.contains(row.getString("anchor")));
                String replacement = row.getString("replacementAnchor");
                assertFalse("Replacement wording is independently specified", replacement.isBlank());
                assertTrue("Reviewed replacement is present: " + row.getString("ref"),
                        current.contains(replacement));
                replacedCases++;
                continue;
            }
            verifyParaThreeFourNeutralFragment(surah, number,
                    row.getString("anchor"), row.getString("text"));
            neutralCases++;
        }
        System.out.printf("Independent para 5–10 fixtures: %d neutral tap/hold cases at both widths/layouts, %d reviewed wording replacements%n",
                neutralCases, replacedCases);
    }

    @Test public void juzEightToTenRereadPrimaryOwnersFollowTheirOwnWords() throws Exception {
        // Independently read Arabic lexical owners, not values copied from the
        // runtime Hindi primary/shared arrays. Exercise tap and hold in both layouts.
        verifyParaThreeFourReverseCase(7, 51, 1, "और जिन्हें दुनिया", "जिन्हें");
        verifyParaThreeFourReverseCase(7, 115, 10, "या हम डालें", "डालें");
        verifyParaThreeFourReverseCase(7, 156, 27, "और जो हमारी आयतों", "जो");
        verifyParaThreeFourReverseCase(7, 160, 22, "अपनी जगह मालूम हो गई", "मालूम हो गई");
        verifyParaThreeFourReverseCase(7, 166, 4, "जिससे उन्हें रोका गया", "जिस");
        verifyParaThreeFourReverseCase(7, 166, 6, "जिससे उन्हें रोका गया", "से");
        verifyParaThreeFourReverseCase(7, 185, 17, "क़रीब आ गया हो", "आ गया");
        verifyParaThreeFourReverseCase(7, 188, 16, "अपने लिए बहुत सी भलाई", "बहुत सी");
        verifyParaThreeFourReverseCase(8, 2, 5, "ज़िक्र होते ही", "होते");
        verifyParaThreeFourReverseCase(8, 49, 4, "लोग जिनके दिलों", "जिनके");
        verifyParaThreeFourReverseCase(9, 45, 3, "और जिनके दिल शक", "जिनके");
        verifyParaThreeFourReverseCase(9, 91, 9, "उन लोगों पर जिनके पास", "जिनके");
        verifyParaThreeFourReverseCase(9, 92, 11, "जिस पर तुम्हें सवार", "जिस");
        verifyParaThreeFourReverseCase(6, 145, 5, "भेजा गया है, उसमें", "उस");
        verifyParaThreeFourReverseCase(6, 145, 4, "भेजा गया है, उसमें", "में");
        verifyParaThreeFourReverseCase(6, 165, 13, "दिया है, उसमें", "उस");
        verifyParaThreeFourReverseCase(6, 165, 12, "दिया है, उसमें", "में");
        verifyParaThreeFourReverseCase(7, 37, 15, "जो लिखा है, उसमें से", "उस");
        verifyParaThreeFourReverseCase(7, 37, 14, "जो लिखा है, उसमें से", "में से");
        verifyParaThreeFourReverseCase(7, 56, 4, "के बाद उसमें बिगाड़", "उस");
        verifyParaThreeFourReverseCase(7, 56, 3, "के बाद उसमें बिगाड़", "में");
        verifyParaThreeFourReverseCase(7, 85, 29, "के बाद उसमें बिगाड़", "उस");
        verifyParaThreeFourReverseCase(7, 85, 28, "के बाद उसमें बिगाड़", "में");
        verifyParaThreeFourReverseCase(7, 160, 36, "दी हैं, उनमें से खाओ", "उन");
        verifyParaThreeFourReverseCase(7, 160, 34, "दी हैं, उनमें से खाओ", "में से");
        verifyParaThreeFourReverseCase(9, 29, 20, "दी गई थी, उनमें से", "उन");
        verifyParaThreeFourReverseCase(9, 29, 19, "दी गई थी, उनमें से", "में से");
        verifyParaThreeFourReverseCase(9, 84, 4, "मर जाए, उसके जनाज़े", "उस");
        verifyParaThreeFourReverseCase(9, 84, 3, "मर जाए, उसके जनाज़े", "के");
    }

    @Test public void juzEightConnectorsAndVerbsSelectTheirOwnArabicWords() throws Exception {
        verifyParaThreeFourReverseCase(6, 157, 1, "या यह न कहो", "या");
        verifyParaThreeFourReverseCase(6, 157, 2, "या यह न कहो", "कहो");
        verifyParaThreeFourReverseCase(7, 73, 25, "ज़मीन में चरने दो", "चरने");
        verifyParaThreeFourReverseCase(6, 124, 16, "अपना संदेश किसे सौंपना है", "किसे");
    }

    @Test public void juzEightToTenIndependentReverseTargetsAtBothWidthsAndLayouts() throws Exception {
        verifyReviewedReverseTargets("juz-08-10-final-audit-2026-12-07", 8, 10);
    }

    @Test public void juzEightToTenReviewedWordMeaningsAtBothWidths() throws Exception {
        verifyReviewedWordMeanings("juz-08-10-final-audit-2026-12-07", 8, 10, "base-cases.json");
    }

    @Test public void juzEightToTenOpeningWordsKeepTheirOwnIdentities() throws Exception {
        verifyOpeningBismillah(7, 8);
        Ayah tawbah = ayah(9, 1);
        assertTrue("At-Tawbah starts with its numbered body, without an opening Bismillah",
                words(tawbah).stream().allMatch(word -> word.id.contains(":W:") && word.position > 0));
    }

    @Test public void productionTapsForEveryJuzFifteenAndSixteenWord() throws Exception {
        for (int width : new int[] {360, 510}) {
            verifyTraversal(17, 1, 18, 74, 185, 2684, 8, width, true);
            verifyTraversal(18, 75, 20, 135, 269, 2747, 8, width, true);
        }
    }

    private static final String PARA_14_FRESH_REVIEW = "juz-14-fresh-reread-2026-12-09";

    @Test public void productionTapsForEveryJuzFourteenWordAtBothWidthsAndLayouts() throws Exception {
        for (int width : new int[] {360, 510}) {
            verifyTraversal(15, 1, 16, 128, 227, 2499, 8, width, true);
        }
    }

    @Test public void juzFourteenReviewedLiteralTargetsAtBothWidths() throws Exception {
        verifyReviewedLiteralTargets(PARA_14_FRESH_REVIEW, 14, 14);
    }

    @Test public void juzFourteenIndependentReverseTargetsAtBothWidthsAndLayouts() throws Exception {
        verifyReviewedReverseTargets(PARA_14_FRESH_REVIEW, 14, 14);
    }

    @Test public void juzFourteenReviewedWordMeaningsAtBothWidths() throws Exception {
        verifyReviewedWordMeanings(PARA_14_FRESH_REVIEW, 14, 14);
    }

    @Test public void juzFourteenReviewedContinuationsAtBothWidthsAndLayouts() throws Exception {
        verifyReviewedContinuations(PARA_14_FRESH_REVIEW, 14, 14);
    }

    @Test public void juzFourteenDisplayedContinuationsShareExactSourcesAcrossAyahs() throws Exception {
        JSONArray cases = reviewedCases(PARA_14_FRESH_REVIEW, "connected-continuation-cases.json");
        assertEquals("Seven independent earlier Arabic identities supply all seven fragments", 7, cases.length());
        Context context = contextWithAssets();
        EasyHindiStore store = new EasyHindiStore(context);
        int arabicChecks = 0, hindiChecks = 0;
        try (var controller = org.robolectric.Robolectric.buildActivity(android.app.Activity.class).setup().visible()) {
            for (int width : new int[] {360, 510}) for (int index = 0; index < cases.length(); index++) {
                JSONObject oracle = cases.getJSONObject(index);
                HindiSelectionProbe probe = new HindiSelectionProbe();
                AtomicReference<LinkedAyahTranslation> active = new AtomicReference<>();
                LinkedAyahTranslation.Selection selection = pageContinuationSelection(active, probe);
                android.widget.LinearLayout panel = new android.widget.LinearLayout(controller.get());
                panel.setOrientation(android.widget.LinearLayout.VERTICAL);
                Map<String, ContinuedReader> page = displayedContinuationPage(context, store,
                        oracle.getJSONArray("pageRefs"), width, selection,
                        target -> fail("An exact displayed source must select inline: " + target), panel, "", "");
                controller.get().setContentView(panel);
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
                ContinuedReader source = page.get(oracle.getString("sourceRef"));
                ContentStore.Word expected = continuedWord(source, oracle.getInt("sourceWord"));
                ContentStore.Word neighbor = continuedWord(source, oracle.getInt("neighborWord"));
                assertNotEquals(expected.id, neighbor.id);
                for (boolean expanded : new boolean[] {false, true}) for (boolean hold : new boolean[] {false, true}) {
                    clearContinuationPage(page, active);
                    if (expanded) selection.choose(source.linked, neighbor, true, false);
                    clearContinuationInvalidations(page, oracle);
                    int callbacks = probe.totalCallbacks;
                    touchJuzTwentyOneSourceWord(source.ayah, expected, source.arabic, hold);
                    String label = expected.id + " displayed at " + width + " expanded=" + expanded + " hold=" + hold;
                    assertEquals(label + " has one source callback", callbacks + 1, probe.totalCallbacks);
                    assertConnectedContinuationState(page, oracle, expected, hold, label);
                    assertContinuationInvalidations(page, oracle, label);
                    JSONArray children = oracle.getJSONArray("children");
                    for (int child = 0; child < children.length(); child++) {
                        assertContinuationBitmap(page.get(children.getJSONObject(child).getString("ref")), width, true);
                    }
                    clearContinuationInvalidations(page, oracle);
                    tapArabicNoteFixture(source.ayah, neighbor, source.arabic);
                    assertContinuationInvalidations(page, oracle, label + " neighbor");
                    for (int child = 0; child < children.length(); child++) {
                        ContinuedReader dependent = page.get(children.getJSONObject(child).getString("ref"));
                        assertTrue(label + " neighboring word clears every child", selectedHindiCharacters(dependent.linked).isEmpty());
                        assertContinuationBitmap(dependent, width, false);
                    }
                    source.linked.clearSelection();
                    arabicChecks++;
                    for (int child = 0; child < children.length(); child++) {
                        JSONObject childOracle = children.getJSONObject(child);
                        ContinuedReader dependent = page.get(childOracle.getString("ref"));
                        JSONArray pieces = childOracle.getJSONArray("pieces");
                        for (int pieceIndex = 0; pieceIndex < pieces.length(); pieceIndex++) {
                            JSONObject piece = pieces.getJSONObject(pieceIndex);
                            String anchor = piece.getString("anchor"), fragment = piece.getString("text");
                            Matcher tokens = Pattern.compile("[\\p{L}\\p{M}\\p{N}]+").matcher(fragment);
                            while (tokens.find()) {
                                clearContinuationPage(page, active);
                                if (expanded) selection.choose(dependent.linked, continuedWord(dependent, 1), true, false);
                                clearContinuationInvalidations(page, oracle);
                                int before = probe.callbacks;
                                callbacks = probe.totalCallbacks;
                                touchHindiFragmentAt(continuedHindi(dependent), anchor, tokens.group(),
                                        anchor.indexOf(fragment) + tokens.start(), hold, width);
                                probe.assertGesture(before, expected, hold, label + " reverse " + tokens.group());
                                assertEquals(label + " reverse emits one exact source callback", callbacks + 1, probe.totalCallbacks);
                                assertConnectedContinuationState(page, oracle, expected, hold, label + " reverse");
                                assertContinuationInvalidations(page, oracle, label + " reverse");
                                clearContinuationInvalidations(page, oracle);
                                source.linked.clearSelection();
                                assertContinuationInvalidations(page, oracle, label + " clear");
                                for (ContinuedReader reader : page.values()) assertTrue(label + " clear removes all paint",
                                        selectedHindiCharacters(reader.linked).isEmpty());
                                hindiChecks++;
                            }
                        }
                    }
                }
                clearContinuationPage(page, active);
            }
        }
        assertEquals("Seven sources, two widths, two initial layouts, tap and hold", 56, arabicChecks);
        assertEquals("Twelve continued lexical targets, two widths/layouts and gestures", 96, hindiChecks);
        System.out.printf("Para 14 production page routing: %d Arabic and %d Hindi gestures, exact source/child paint, native bitmap paint and all-child invalidation%n",
                arabicChecks, hindiChecks);
    }

    @Test public void juzFourteenDisplayedContinuationsKeepMissingSourceFallback() throws Exception {
        JSONArray cases = reviewedCases(PARA_14_FRESH_REVIEW, "connected-continuation-cases.json");
        Context context = contextWithAssets(); EasyHindiStore store = new EasyHindiStore(context);
        int checks = 0;
        for (int width : new int[] {360, 510}) for (int index = 0; index < cases.length(); index++) {
            JSONObject oracle = cases.getJSONObject(index);
            HindiSelectionProbe probe = new HindiSelectionProbe();
            AtomicReference<LinkedAyahTranslation> active = new AtomicReference<>();
            List<String> opened = new ArrayList<>();
            android.widget.LinearLayout panel = new android.widget.LinearLayout(context);
            Map<String, ContinuedReader> page = displayedContinuationPage(context, store,
                    oracle.getJSONArray("pageRefs"), width, pageContinuationSelection(active, probe), opened::add,
                    panel, oracle.getString("sourceRef"), "");
            String expected = "Q:" + oracle.getString("sourceRef") + ":W:" + oracle.getInt("sourceWord");
            JSONArray children = oracle.getJSONArray("children");
            for (int child = 0; child < children.length(); child++) {
                JSONObject childOracle = children.getJSONObject(child);
                ContinuedReader dependent = page.get(childOracle.getString("ref"));
                JSONArray pieces = childOracle.getJSONArray("pieces");
                for (int pieceIndex = 0; pieceIndex < pieces.length(); pieceIndex++) {
                    JSONObject piece = pieces.getJSONObject(pieceIndex);
                    String anchor = piece.getString("anchor"), fragment = piece.getString("text");
                    for (boolean expanded : new boolean[] {false, true}) for (boolean hold : new boolean[] {false, true}) {
                        Matcher tokens = Pattern.compile("[\\p{L}\\p{M}\\p{N}]+").matcher(fragment);
                        while (tokens.find()) {
                            clearContinuationPage(page, active); opened.clear();
                            if (expanded) dependent.linked.select(continuedWord(dependent, 1), true, true);
                            int callbacks = probe.totalCallbacks;
                            touchHindiFragmentAt(continuedHindi(dependent), anchor, tokens.group(),
                                    anchor.indexOf(fragment) + tokens.start(), hold, width);
                            assertEquals("Missing source opens only its full canonical identity", List.of(expected), opened);
                            assertEquals("No same-position word in another displayed ayah is substituted", callbacks, probe.totalCallbacks);
                            for (ContinuedReader reader : page.values()) {
                                assertNull(privateField(reader.linked, "selectedWord"));
                                assertTrue(selectedHindiCharacters(reader.linked).isEmpty());
                                assertEquals(false, detailsVisible(reader.linked));
                            }
                            checks++;
                        }
                    }
                }
            }
        }
        assertEquals("All twelve lexical continuations retain fallback at both widths/layouts and gestures", 96, checks);
        System.out.println("Para 14 production routing missing-source fallback gestures: " + checks);
    }

    @Test public void juzFourteenContinuationScrollKeepsNewSourceSelection() throws Exception {
        Context context = contextWithAssets(); EasyHindiStore store = new EasyHindiStore(context);
        int checks = 0;
        try (var controller = org.robolectric.Robolectric.buildActivity(android.app.Activity.class).setup().visible()) {
            for (int width : new int[] {360, 510}) for (boolean hold : new boolean[] {false, true}) {
                HindiSelectionProbe probe = new HindiSelectionProbe();
                AtomicReference<LinkedAyahTranslation> active = new AtomicReference<>();
                android.widget.LinearLayout panel = new android.widget.LinearLayout(controller.get());
                panel.setOrientation(android.widget.LinearLayout.VERTICAL);
                Map<String, ContinuedReader> page = displayedContinuationPage(context, store,
                        new JSONArray("[\"16:5\",\"16:6\",\"16:7\",\"16:8\"]"), width,
                        pageContinuationSelection(active, probe), target -> fail("Displayed scroll target must stay inline"),
                        panel, "", "");
                android.widget.ScrollView scroll = new android.widget.ScrollView(controller.get());
                scroll.addView(panel);
                AtomicInteger scrollChanges = new AtomicInteger();
                scroll.setOnScrollChangeListener((android.view.View view, int x, int y, int oldX, int oldY) -> {
                    if (y != oldY) {
                        scrollChanges.incrementAndGet();
                        LinkedAyahTranslation previous = active.getAndSet(null);
                        if (previous != null) previous.clearSelection();
                    }
                });
                controller.get().setContentView(scroll);
                int exactWidth = MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY);
                int exactHeight = MeasureSpec.makeMeasureSpec(240, MeasureSpec.EXACTLY);
                scroll.measure(exactWidth, exactHeight); scroll.layout(0, 0, width, 240);
                scroll.scrollTo(0, panel.getHeight());
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
                int beforeY = scroll.getScrollY(), changes = scrollChanges.get();
                assertTrue("The source starts above the visible child", beforeY > 0);
                ContinuedReader source = page.get("16:5"), child = page.get("16:8");
                ContentStore.Word expected = continuedWord(source, 2);
                int callbacks = probe.totalCallbacks;
                touchHindiFragment(continuedHindi(child), "गधे भी बनाए", "बनाए", hold, width);
                // Flush animation/layout work as well as the immediate event.
                scroll.measure(exactWidth, exactHeight); scroll.layout(0, 0, width, 240);
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(1000));
                scroll.measure(exactWidth, exactHeight); scroll.layout(0, 0, width, 240);
                assertTrue("Navigation actually scrolls to the earlier source", scrollChanges.get() > changes && scroll.getScrollY() < beforeY);
                assertEquals("Programmatic navigation dispatches only one new selection", callbacks + 1, probe.totalCallbacks);
                assertSame("The navigation scroll cannot clear the new source selection", expected, privateField(source.linked, "selectedWord"));
                assertArabicUnderlinedWords(source.arabic, List.of(expected));
                assertEquals("Navigation preserves exact hold state", hold, detailsVisible(source.linked));
                assertTrue("Unrelated intervening ayah stays clear", selectedHindiCharacters(page.get("16:6").linked).isEmpty());
                assertFalse(selectedHindiCharacters(child.linked).isEmpty());
                scroll.scrollBy(0, 25);
                assertNull("Ordinary later user-style scrolling still clears the source", privateField(source.linked, "selectedWord"));
                assertTrue(selectedHindiCharacters(page.get("16:6").linked).isEmpty());
                assertTrue(selectedHindiCharacters(child.linked).isEmpty());
                checks++;
            }
        }
        assertEquals("Both widths and tap/hold survive real scrolling plus later layout", 4, checks);
        System.out.println("Para 14 actual ScrollView continuation navigation checks: " + checks);
    }

    private static final String PARA_15_DEEP_REVIEW = "juz-15-deep-review-2026-12-09";

    @Test public void productionTapsForEveryJuzFifteenWordAtBothWidthsAndLayouts() throws Exception {
        for (int width : new int[] {360, 510}) {
            verifyTraversal(17, 1, 18, 74, 185, 2684, 8, width, true);
        }
    }

    @Test public void juzFifteenReviewedLiteralTargetsAtBothWidths() throws Exception {
        verifyReviewedLiteralTargets(PARA_15_DEEP_REVIEW, 15, 15);
    }

    @Test public void juzFifteenIndependentReverseTargetsAtBothWidthsAndLayouts() throws Exception {
        verifyReviewedReverseTargets(PARA_15_DEEP_REVIEW, 15, 15);
    }

    @Test public void juzFifteenReviewedWordMeaningsAtBothWidths() throws Exception {
        verifyReviewedWordMeanings(PARA_15_DEEP_REVIEW, 15, 15);
    }

    @Test public void juzFifteenReviewedContinuationsAtBothWidthsAndLayouts() throws Exception {
        verifyReviewedContinuations(PARA_15_DEEP_REVIEW, 15, 15);
    }

    @Test public void juzFifteenExactSuppliedTextKeepsSelectionAndPinState() throws Exception {
        JSONArray cases = new JSONArray(Files.readString(REPO.resolve(
                "docs/easy-hindi-reviews/" + PARA_15_DEEP_REVIEW + "/neutral-cases.json")));
        assertEquals("Exactly three reviewed supplied fragments", 3, cases.length());
        Context context = contextWithAssets();
        EasyHindiStore store = new EasyHindiStore(context);
        assertTrue(store.available());
        int neutralCount = 0;
        for (int surah : new int[] {17, 18}) {
            int last = surah == 17 ? 111 : 74;
            for (int number = 1; number <= last; number++) {
                List<ContentStore.Word> words = words(ayah(surah, number));
                for (ReadingAlignment.Clause clause : store.clauses(surah, number)) {
                    for (ReadingAlignment.Segment segment : clause.hindi) {
                        if (segment.link == null && segment.continuedFrom == null
                                && Pattern.compile("[\\p{L}\\p{M}\\p{N}]").matcher(segment.text).find()) {
                            assertTrue("Every neutral lexical fragment is independently reviewed",
                                    isReviewedParaFifteenImpliedText(words, clause, segment));
                            neutralCount++;
                        }
                    }
                }
            }
        }
        assertEquals("No extra neutral words may hide missing links", 3, neutralCount);
        int checks = 0;
        for (int width : new int[] {360, 510}) {
            for (int index = 0; index < cases.length(); index++) {
                checks += verifySecondReviewNeutral(cases.getJSONObject(index), width, context, store);
            }
        }
        System.out.printf("Para 15 independent neutral tap/hold checks in five selection states: %d%n", checks);
    }

    private record ContinuedReader(Ayah ayah, List<ContentStore.Word> words,
            QuranText arabic, LinkedAyahTranslation linked) {}

    private Map<String, ContinuedReader> displayedContinuationPage(Context context, EasyHindiStore store,
            JSONArray refs, int width, LinkedAyahTranslation.Selection selection, Consumer<String> fallback,
            android.widget.LinearLayout panel, String omittedSource, String gapBefore) throws Exception {
        Map<String, ContinuedReader> readers = new java.util.LinkedHashMap<>();
        List<LinkedAyahTranslation> earlier = new ArrayList<>();
        Appearance appearance = new Appearance();
        appearance.reducedEffects = true;
        for (int index = 0; index < refs.length(); index++) {
            String ref = refs.getString(index);
            if (ref.equals(omittedSource)) { earlier.add(null); continue; }
            String[] parts = ref.split(":");
            int surah = Integer.parseInt(parts[0]), number = Integer.parseInt(parts[1]);
            Ayah ayah = ayah(surah, number);
            List<ContentStore.Word> words = words(ayah);
            QuranText arabic = reader(ayah, words, (word, owner) -> fail("Unexpected page fallback " + word.id), width);
            List<ReadingAlignment.Clause> opening = number == 1 && surah != 1 && surah != 9
                    ? store.clauses(1, 1) : List.of();
            LinkedAyahTranslation linked = LinkedAyahTranslation.create(context, arabic, words,
                    store.clauses(surah, number), opening, appearance, false, selection,
                    details -> fail("Continuation opened local details"));
            assertNotNull(ref, linked);
            linked.setContinuationListener(fallback);
            if (ref.equals(gapBefore)) earlier.add(null);
            // This is the production routing entry point invoked by MainActivity.
            linked.connectDisplayedContinuations(surah, number, earlier);
            earlier.add(linked);
            readers.put(ref, new ContinuedReader(ayah, words, arabic, linked));
            for (android.view.View view : List.of(arabic, linked)) panel.addView(view,
                    new android.widget.LinearLayout.LayoutParams(width, android.view.ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        return readers;
    }

    private static ContentStore.Word continuedWord(ContinuedReader reader, int position) {
        return reader.words.stream().filter(word -> word.id.contains(":W:") && word.position == position)
                .findFirst().orElseThrow();
    }

    private static LinkedAyahTranslation.Selection pageContinuationSelection(
            AtomicReference<LinkedAyahTranslation> active, HindiSelectionProbe probe) {
        // MainActivity clears the previously active ayah when the owner changes.
        return (owner, word, fromArabic, hold) -> {
            LinkedAyahTranslation previous = active.get();
            if (previous != null && previous != owner) previous.clearSelection();
            probe.choose(owner, word, fromArabic, hold);
            active.set(owner);
        };
    }

    private static void clearContinuationPage(Map<String, ContinuedReader> page,
            AtomicReference<LinkedAyahTranslation> active) {
        for (ContinuedReader reader : page.values()) reader.linked.clearSelection();
        active.set(null);
    }

    private static TextView continuedHindi(ContinuedReader reader) throws Exception {
        return (TextView) privateField(reader.linked, "translation");
    }

    private static void clearContinuationInvalidations(Map<String, ContinuedReader> page, JSONObject oracle)
            throws Exception {
        JSONArray children = oracle.getJSONArray("children");
        for (int index = 0; index < children.length(); index++) {
            TextView hindi = continuedHindi(page.get(children.getJSONObject(index).getString("ref")));
            org.robolectric.Shadows.shadowOf(hindi).clearWasInvalidated();
        }
    }

    private static void assertContinuationInvalidations(Map<String, ContinuedReader> page, JSONObject oracle,
            String label) throws Exception {
        JSONArray children = oracle.getJSONArray("children");
        for (int index = 0; index < children.length(); index++) {
            String ref = children.getJSONObject(index).getString("ref");
            assertTrue(label + " invalidates every dependent Hindi view, including " + ref,
                    org.robolectric.Shadows.shadowOf(continuedHindi(page.get(ref))).wasInvalidated());
        }
    }

    private static void assertContinuationBitmap(ContinuedReader reader, int width, boolean painted)
            throws Exception {
        TextView hindi = continuedHindi(reader);
        hindi.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
        hindi.layout(0, 0, hindi.getMeasuredWidth(), hindi.getMeasuredHeight());
        android.graphics.Bitmap bitmap = android.graphics.Bitmap.createBitmap(hindi.getWidth(), hindi.getHeight(),
                android.graphics.Bitmap.Config.ARGB_8888);
        hindi.draw(new android.graphics.Canvas(bitmap));
        int[] pixels = new int[bitmap.getWidth() * bitmap.getHeight()];
        bitmap.getPixels(pixels, 0, bitmap.getWidth(), 0, 0, bitmap.getWidth(), bitmap.getHeight());
        int color = (Integer) privateField(reader.linked, "clauseColor");
        int count = 0;
        for (int pixel : pixels) if (pixel == color) count++;
        bitmap.recycle();
        assertEquals("Actual native Hindi background paint " + reader.ayah.id, painted, count > 0);
    }

    private static void assertConnectedContinuationState(Map<String, ContinuedReader> page, JSONObject oracle,
            ContentStore.Word expected, boolean held, String label) throws Exception {
        ContinuedReader source = page.get(oracle.getString("sourceRef"));
        assertSame(label + " selects the exact earlier identity", expected, privateField(source.linked, "selectedWord"));
        assertArabicUnderlinedWords(source.arabic, List.of(expected));
        assertSecondReviewHindiPieces(source.linked, oracle.getJSONArray("sourcePieces"), label + " source");
        assertEquals(label + " shows details only for a hold", held, detailsVisible(source.linked));
        assertEquals(label + " source details have no neighbor", List.of(expected), source.linked.detailsSelection().words);
        Map<String, JSONArray> expectedChildren = new HashMap<>();
        JSONArray children = oracle.getJSONArray("children");
        for (int index = 0; index < children.length(); index++) {
            JSONObject child = children.getJSONObject(index);
            expectedChildren.put(child.getString("ref"), child.getJSONArray("pieces"));
        }
        for (Map.Entry<String, ContinuedReader> entry : page.entrySet()) {
            if (entry.getKey().equals(oracle.getString("sourceRef"))) continue;
            ContinuedReader child = entry.getValue();
            if (expectedChildren.containsKey(entry.getKey())) {
                assertSecondReviewHindiPieces(child.linked, expectedChildren.get(entry.getKey()), label + " " + entry.getKey());
            } else assertTrue(label + " leaves unrelated Hindi clear " + entry.getKey(),
                    selectedHindiCharacters(child.linked).isEmpty());
            assertNull(label + " invents no local word " + entry.getKey(), privateField(child.linked, "selectedWord"));
            assertEquals(label + " leaves local Arabic clear " + entry.getKey(), -1, privateField(child.arabic, "linkedStart"));
            assertEquals(label + " leaves local details hidden " + entry.getKey(), false, detailsVisible(child.linked));
        }
    }

    @Test public void juzFifteenDisplayedContinuationsShareExactSourcesAcrossAyahs() throws Exception {
        JSONArray cases = reviewedCases(PARA_15_DEEP_REVIEW, "connected-continuation-cases.json");
        assertEquals("Five independent earlier Arabic identities supply all eight fragments", 5, cases.length());
        Context context = contextWithAssets();
        EasyHindiStore store = new EasyHindiStore(context);
        int arabicChecks = 0, hindiChecks = 0;
        try (var controller = org.robolectric.Robolectric.buildActivity(android.app.Activity.class).setup().visible()) {
            for (int width : new int[] {360, 510}) for (int index = 0; index < cases.length(); index++) {
                JSONObject oracle = cases.getJSONObject(index);
                HindiSelectionProbe probe = new HindiSelectionProbe();
                AtomicReference<LinkedAyahTranslation> active = new AtomicReference<>();
                LinkedAyahTranslation.Selection selection = pageContinuationSelection(active, probe);
                android.widget.LinearLayout panel = new android.widget.LinearLayout(controller.get());
                panel.setOrientation(android.widget.LinearLayout.VERTICAL);
                Map<String, ContinuedReader> page = displayedContinuationPage(context, store,
                        oracle.getJSONArray("pageRefs"), width, selection,
                        target -> fail("An exact displayed source must select inline: " + target), panel, "", "");
                controller.get().setContentView(panel);
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
                ContinuedReader source = page.get(oracle.getString("sourceRef"));
                ContentStore.Word expected = continuedWord(source, oracle.getInt("sourceWord"));
                ContentStore.Word neighbor = continuedWord(source, oracle.getInt("neighborWord"));
                assertNotEquals(expected.id, neighbor.id);
                for (boolean expanded : new boolean[] {false, true}) for (boolean hold : new boolean[] {false, true}) {
                    clearContinuationPage(page, active);
                    if (expanded) selection.choose(source.linked, neighbor, true, false);
                    clearContinuationInvalidations(page, oracle);
                    int callbacks = probe.totalCallbacks;
                    touchJuzTwentyOneSourceWord(source.ayah, expected, source.arabic, hold);
                    String label = expected.id + " displayed at " + width + " expanded=" + expanded + " hold=" + hold;
                    assertEquals(label + " has one source callback", callbacks + 1, probe.totalCallbacks);
                    assertConnectedContinuationState(page, oracle, expected, hold, label);
                    assertContinuationInvalidations(page, oracle, label);
                    JSONArray children = oracle.getJSONArray("children");
                    for (int child = 0; child < children.length(); child++) {
                        assertContinuationBitmap(page.get(children.getJSONObject(child).getString("ref")), width, true);
                    }
                    clearContinuationInvalidations(page, oracle);
                    tapArabicNoteFixture(source.ayah, neighbor, source.arabic);
                    assertContinuationInvalidations(page, oracle, label + " neighbor");
                    for (int child = 0; child < children.length(); child++) {
                        ContinuedReader dependent = page.get(children.getJSONObject(child).getString("ref"));
                        assertTrue(label + " neighboring word clears every child", selectedHindiCharacters(dependent.linked).isEmpty());
                        assertContinuationBitmap(dependent, width, false);
                    }
                    source.linked.clearSelection();
                    arabicChecks++;
                    for (int child = 0; child < children.length(); child++) {
                        JSONObject childOracle = children.getJSONObject(child);
                        ContinuedReader dependent = page.get(childOracle.getString("ref"));
                        JSONArray pieces = childOracle.getJSONArray("pieces");
                        for (int pieceIndex = 0; pieceIndex < pieces.length(); pieceIndex++) {
                            JSONObject piece = pieces.getJSONObject(pieceIndex);
                            String anchor = piece.getString("anchor"), fragment = piece.getString("text");
                            Matcher tokens = Pattern.compile("[\\p{L}\\p{M}\\p{N}]+").matcher(fragment);
                            while (tokens.find()) {
                                clearContinuationPage(page, active);
                                if (expanded) selection.choose(dependent.linked, continuedWord(dependent, 1), true, false);
                                clearContinuationInvalidations(page, oracle);
                                int before = probe.callbacks;
                                callbacks = probe.totalCallbacks;
                                touchHindiFragmentAt(continuedHindi(dependent), anchor, tokens.group(),
                                        anchor.indexOf(fragment) + tokens.start(), hold, width);
                                probe.assertGesture(before, expected, hold, label + " reverse " + tokens.group());
                                assertEquals(label + " reverse emits one exact source callback", callbacks + 1, probe.totalCallbacks);
                                assertConnectedContinuationState(page, oracle, expected, hold, label + " reverse");
                                assertContinuationInvalidations(page, oracle, label + " reverse");
                                clearContinuationInvalidations(page, oracle);
                                source.linked.clearSelection();
                                assertContinuationInvalidations(page, oracle, label + " clear");
                                for (ContinuedReader reader : page.values()) assertTrue(label + " clear removes all paint",
                                        selectedHindiCharacters(reader.linked).isEmpty());
                                hindiChecks++;
                            }
                        }
                    }
                }
                clearContinuationPage(page, active);
            }
        }
        assertEquals("Five sources, two widths, two initial layouts, tap and hold", 40, arabicChecks);
        assertEquals("Sixteen continued lexical targets, two widths/layouts and gestures", 128, hindiChecks);
        System.out.printf("Para 15 production page routing: %d Arabic and %d Hindi gestures, exact source/child paint, native bitmap paint and all-child invalidation%n",
                arabicChecks, hindiChecks);
    }

    @Test public void juzFifteenDisplayedContinuationsKeepMissingSourceFallback() throws Exception {
        JSONArray cases = reviewedCases(PARA_15_DEEP_REVIEW, "connected-continuation-cases.json");
        Context context = contextWithAssets(); EasyHindiStore store = new EasyHindiStore(context);
        int checks = 0;
        for (int width : new int[] {360, 510}) for (int index = 0; index < cases.length(); index++) {
            JSONObject oracle = cases.getJSONObject(index);
            HindiSelectionProbe probe = new HindiSelectionProbe();
            AtomicReference<LinkedAyahTranslation> active = new AtomicReference<>();
            List<String> opened = new ArrayList<>();
            android.widget.LinearLayout panel = new android.widget.LinearLayout(context);
            Map<String, ContinuedReader> page = displayedContinuationPage(context, store,
                    oracle.getJSONArray("pageRefs"), width, pageContinuationSelection(active, probe), opened::add,
                    panel, oracle.getString("sourceRef"), "");
            String expected = "Q:" + oracle.getString("sourceRef") + ":W:" + oracle.getInt("sourceWord");
            JSONArray children = oracle.getJSONArray("children");
            for (int child = 0; child < children.length(); child++) {
                JSONObject childOracle = children.getJSONObject(child);
                ContinuedReader dependent = page.get(childOracle.getString("ref"));
                JSONArray pieces = childOracle.getJSONArray("pieces");
                for (int pieceIndex = 0; pieceIndex < pieces.length(); pieceIndex++) {
                    JSONObject piece = pieces.getJSONObject(pieceIndex);
                    String anchor = piece.getString("anchor"), fragment = piece.getString("text");
                    for (boolean expanded : new boolean[] {false, true}) for (boolean hold : new boolean[] {false, true}) {
                        Matcher tokens = Pattern.compile("[\\p{L}\\p{M}\\p{N}]+").matcher(fragment);
                        while (tokens.find()) {
                            clearContinuationPage(page, active); opened.clear();
                            if (expanded) dependent.linked.select(continuedWord(dependent, 1), true, true);
                            int callbacks = probe.totalCallbacks;
                            touchHindiFragmentAt(continuedHindi(dependent), anchor, tokens.group(),
                                    anchor.indexOf(fragment) + tokens.start(), hold, width);
                            assertEquals("Missing source opens only its full canonical identity", List.of(expected), opened);
                            assertEquals("No same-position word in another displayed ayah is substituted", callbacks, probe.totalCallbacks);
                            for (ContinuedReader reader : page.values()) {
                                assertNull(privateField(reader.linked, "selectedWord"));
                                assertTrue(selectedHindiCharacters(reader.linked).isEmpty());
                                assertEquals(false, detailsVisible(reader.linked));
                            }
                            checks++;
                        }
                    }
                }
            }
        }
        assertEquals("All sixteen lexical continuations retain fallback at both widths/layouts and gestures", 128, checks);
        System.out.println("Para 15 production routing missing-source fallback gestures: " + checks);
    }

    @Test public void juzFifteenContinuationGraphDetachesWithoutStaleSelection() throws Exception {
        Context context = contextWithAssets(); EasyHindiStore store = new EasyHindiStore(context);
        try (var controller = org.robolectric.Robolectric.buildActivity(android.app.Activity.class).setup().visible()) {
            for (int width : new int[] {360, 510}) {
                HindiSelectionProbe probe = new HindiSelectionProbe();
                AtomicReference<LinkedAyahTranslation> active = new AtomicReference<>();
                List<String> opened = new ArrayList<>();
                android.widget.LinearLayout panel = new android.widget.LinearLayout(controller.get());
                panel.setOrientation(android.widget.LinearLayout.VERTICAL);
                Map<String, ContinuedReader> page = displayedContinuationPage(context, store,
                        new JSONArray("[\"18:1\",\"18:2\",\"18:3\",\"18:4\"]"), width,
                        pageContinuationSelection(active, probe), opened::add, panel, "", "");
                controller.get().setContentView(panel);
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
                ContinuedReader source = page.get("18:1"), first = page.get("18:2"), later = page.get("18:4");
                first.linked.connectDisplayedContinuations(18, 2, List.of(source.linked));
                later.linked.connectDisplayedContinuations(18, 4, List.of(source.linked, first.linked, page.get("18:3").linked));
                assertEquals("Repeated wiring cannot duplicate child readers", 2,
                        ((List<?>) privateField(source.linked, "continuationReaders")).size());
                tapArabicNoteFixture(source.ayah, continuedWord(source, 4), source.arabic);
                assertFalse(selectedHindiCharacters(first.linked).isEmpty());
                assertFalse(selectedHindiCharacters(later.linked).isEmpty());
                panel.removeView(first.linked);
                assertTrue("Detached child forgets earlier identities",
                        ((Map<?, ?>) privateField(first.linked, "continuationSources")).isEmpty());
                assertEquals("The still-visible child remains connected", 1,
                        ((List<?>) privateField(source.linked, "continuationReaders")).size());
                tapArabicNoteFixture(source.ayah, continuedWord(source, 7), source.arabic);
                assertTrue("Detached child cannot paint an old source selection", selectedHindiCharacters(first.linked).isEmpty());
                assertHindiFragment(later.linked, continuedHindi(later), "यह किताब इसलिए भी", "यह किताब");
                panel.removeView(source.linked);
                assertTrue("Removing a source clears the dependent paint", selectedHindiCharacters(later.linked).isEmpty());
                assertTrue("Visible child drops removed source identities",
                        ((Map<?, ?>) privateField(later.linked, "continuationSources")).isEmpty());
                opened.clear();
                touchHindiFragment(continuedHindi(later), "यह किताब इसलिए भी", "किताब", false, width);
                assertEquals("The removed source is reached only through normal fallback", List.of("Q:18:1:W:7"), opened);
            }
        }
    }

    @Test public void continuationPageRoutingPreservesLegacyAdjacentPolicy() throws Exception {
        String[][] cases = {{"30:17", "30:18", "1", "तब भी उसकी पाकी बयान करो", "पाकी", "true"},
                {"69:33", "69:34", "2", "के लिए कहता था", "था", "true"},
                {"77:41", "77:42", "3", "फलों के बीच", "बीच", "true"},
                {"19:12", "19:13", "5", "हमने उसे अपनी ओर", "हमने", "false"}};
        Context context = contextWithAssets(); EasyHindiStore store = new EasyHindiStore(context);
        int checks = 0;
        for (int width : new int[] {360, 510}) for (String[] oracle : cases) for (boolean gap : new boolean[] {false, true}) {
            HindiSelectionProbe probe = new HindiSelectionProbe();
            AtomicReference<LinkedAyahTranslation> active = new AtomicReference<>();
            List<String> opened = new ArrayList<>();
            android.widget.LinearLayout panel = new android.widget.LinearLayout(context);
            Map<String, ContinuedReader> page = displayedContinuationPage(context, store,
                    new JSONArray().put(oracle[0]).put(oracle[1]), width, pageContinuationSelection(active, probe),
                    opened::add, panel, "", gap ? oracle[1] : "");
            ContinuedReader source = page.get(oracle[0]), child = page.get(oracle[1]);
            ContentStore.Word expected = continuedWord(source, Integer.parseInt(oracle[2]));
            boolean inline = Boolean.parseBoolean(oracle[5]) && !gap;
            tapArabicNoteFixture(source.ayah, expected, source.arabic);
            assertEquals("Only the already-reviewed adjacent policy paints this child", inline,
                    !selectedHindiCharacters(child.linked).isEmpty());
            clearContinuationPage(page, active);
            for (boolean hold : new boolean[] {false, true}) {
                opened.clear();
                touchHindiFragment(continuedHindi(child), oracle[3], oracle[4], hold, width);
                if (inline) {
                    assertTrue("Displayed legacy source does not open a sheet", opened.isEmpty());
                    assertSame(expected, privateField(source.linked, "selectedWord"));
                    assertArabicUnderlinedWords(source.arabic, List.of(expected));
                    assertEquals(hold, detailsVisible(source.linked));
                } else {
                    assertEquals("Unaligned previous or unreviewed scope keeps its exact fallback", List.of(expected.id), opened);
                    assertNull(privateField(source.linked, "selectedWord"));
                }
                clearContinuationPage(page, active); checks++;
            }
        }
        assertEquals("Four scope cases, two gaps, two widths and tap/hold", 32, checks);
        System.out.println("Preserved production continuation routing checks: " + checks);
    }

    @Test public void juzFifteenContinuationScrollKeepsNewSourceSelection() throws Exception {
        Context context = contextWithAssets(); EasyHindiStore store = new EasyHindiStore(context);
        int checks = 0;
        try (var controller = org.robolectric.Robolectric.buildActivity(android.app.Activity.class).setup().visible()) {
            for (int width : new int[] {360, 510}) for (boolean hold : new boolean[] {false, true}) {
                HindiSelectionProbe probe = new HindiSelectionProbe();
                AtomicReference<LinkedAyahTranslation> active = new AtomicReference<>();
                android.widget.LinearLayout panel = new android.widget.LinearLayout(controller.get());
                panel.setOrientation(android.widget.LinearLayout.VERTICAL);
                Map<String, ContinuedReader> page = displayedContinuationPage(context, store,
                        new JSONArray("[\"18:1\",\"18:2\",\"18:3\",\"18:4\"]"), width,
                        pageContinuationSelection(active, probe), target -> fail("Displayed scroll target must stay inline"),
                        panel, "", "");
                android.widget.ScrollView scroll = new android.widget.ScrollView(controller.get());
                scroll.addView(panel);
                AtomicInteger scrollChanges = new AtomicInteger();
                scroll.setOnScrollChangeListener((android.view.View view, int x, int y, int oldX, int oldY) -> {
                    if (y != oldY) {
                        scrollChanges.incrementAndGet();
                        LinkedAyahTranslation previous = active.getAndSet(null);
                        if (previous != null) previous.clearSelection();
                    }
                });
                controller.get().setContentView(scroll);
                int exactWidth = MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY);
                int exactHeight = MeasureSpec.makeMeasureSpec(240, MeasureSpec.EXACTLY);
                scroll.measure(exactWidth, exactHeight); scroll.layout(0, 0, width, 240);
                scroll.scrollTo(0, panel.getHeight());
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
                int beforeY = scroll.getScrollY(), changes = scrollChanges.get();
                assertTrue("The source starts above the visible child", beforeY > 0);
                ContinuedReader source = page.get("18:1"), child = page.get("18:4");
                ContentStore.Word expected = continuedWord(source, 4);
                int callbacks = probe.totalCallbacks;
                touchHindiFragment(continuedHindi(child), "यह किताब इसलिए भी उतारी है कि", "उतारी", hold, width);
                // Flush animation/layout work as well as the immediate event.
                scroll.measure(exactWidth, exactHeight); scroll.layout(0, 0, width, 240);
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(1000));
                scroll.measure(exactWidth, exactHeight); scroll.layout(0, 0, width, 240);
                assertTrue("Navigation actually scrolls to the earlier source", scrollChanges.get() > changes && scroll.getScrollY() < beforeY);
                assertEquals("Programmatic navigation dispatches only one new selection", callbacks + 1, probe.totalCallbacks);
                assertSame("The navigation scroll cannot clear the new source selection", expected, privateField(source.linked, "selectedWord"));
                assertArabicUnderlinedWords(source.arabic, List.of(expected));
                assertEquals("Navigation preserves exact hold state", hold, detailsVisible(source.linked));
                assertFalse("Both continued verses retain visible selection state", selectedHindiCharacters(page.get("18:2").linked).isEmpty());
                assertFalse(selectedHindiCharacters(child.linked).isEmpty());
                scroll.scrollBy(0, 25);
                assertNull("Ordinary later user-style scrolling still clears the source", privateField(source.linked, "selectedWord"));
                assertTrue(selectedHindiCharacters(page.get("18:2").linked).isEmpty());
                assertTrue(selectedHindiCharacters(child.linked).isEmpty());
                checks++;
            }
        }
        assertEquals("Both widths and tap/hold survive real scrolling plus later layout", 4, checks);
        System.out.println("Para 15 actual ScrollView continuation navigation checks: " + checks);
    }

    @Test public void juzSixteenReviewedLiteralTargetsAtBothWidths() throws Exception {
        verifyReviewedLiteralTargets("juz-16-precision-review-2026-12-08", 16, 16);
    }

    @Test public void juzSixteenIndependentReverseTargetsAtBothWidthsAndLayouts() throws Exception {
        verifyReviewedReverseTargets("juz-16-precision-review-2026-12-08", 16, 16);
        verifyParaSixteenContinuations();
    }

    @Test public void juzSixteenReviewedWordMeaningsAtBothWidths() throws Exception {
        verifyReviewedWordMeanings("juz-16-precision-review-2026-12-08", 16, 16);
    }

    @Test public void juzSixteenOpeningWordsKeepTheirOwnIdentities() throws Exception {
        // Al-Kahf starts in Para 15. Only the Maryam and Ta-Ha openings belong here.
        verifyOpeningBismillah(19, 20);
    }

    @Test public void juzSixteenFreshRereadLiteralTargetsAtBothWidths() throws Exception {
        assertEquals("All independently reread literal targets remain active", 68,
                reviewedCases(PARA_16_FRESH_REREAD, "literal-cases.json").length());
        verifyReviewedLiteralTargets(PARA_16_FRESH_REREAD, 16, 16);
    }

    @Test public void juzSixteenFreshRereadReverseTargetsAtBothWidthsAndLayouts() throws Exception {
        assertEquals("All independently reread reverse targets remain active", 117,
                reviewedCases(PARA_16_FRESH_REREAD, "reverse-cases.json").length());
        verifyReviewedReverseTargets(PARA_16_FRESH_REREAD, 16, 16);
    }

    @Test public void juzSixteenFreshRereadWordCardsAtBothWidths() throws Exception {
        assertEquals("All independently reread word cards remain active", 50,
                reviewedCases(PARA_16_FRESH_REREAD, "note-cases.json").length());
        verifyReviewedWordMeanings(PARA_16_FRESH_REREAD, 16, 16);
        verifyParaSixteenPublishedCardParity();
    }

    private void verifyParaSixteenPublishedCardParity() throws Exception {
        EasyHindiStore store = new EasyHindiStore(contextWithAssets());
        assertTrue(store.available());
        Set<String> seen = new HashSet<>();
        int ayahs = 0, explicitSourceFields = 0;
        for (int surah : new int[] {18, 19, 20}) {
            JSONArray publishedRows = new JSONArray(Files.readString(REPO.resolve(
                    String.format(java.util.Locale.ROOT, "data/easy-hindi/%03d.json", surah))));
            JSONArray authoredRows = new JSONArray(Files.readString(REPO.resolve(
                    String.format(java.util.Locale.ROOT, "source-vault/easy-hindi/surah-%03d.json", surah))));
            int expectedLength = surah == 18 ? 110 : surah == 19 ? 98 : 135;
            assertEquals("Published surah retains every canonical ayah", expectedLength, publishedRows.length());
            assertEquals("Source surah retains every canonical ayah", expectedLength, authoredRows.length());
            for (int index = surah == 18 ? 74 : 0; index < expectedLength; index++) {
                String ref = surah + ":" + (index + 1);
                JSONObject published = publishedRows.getJSONObject(index), authored = authoredRows.getJSONObject(index);
                assertEquals("Published ayahs retain canonical order", ref, published.getString("ref"));
                assertEquals("Authored ayahs retain canonical order", ref, authored.getString("ref"));
                assertEquals("Source paragraph reaches the published edition " + ref,
                        authored.getString("fullAyahEasy"), published.getString("fullAyahEasy"));
                assertEquals("Source paragraph reaches the Android-loaded edition " + ref,
                        authored.getString("fullAyahEasy"), store.text("Q:" + ref));
                JSONObject explicit = authored.optJSONObject("wordMeanings");
                JSONArray clauses = published.getJSONArray("clauses");
                int position = 0;
                for (int c = 0; c < clauses.length(); c++) {
                    JSONArray tokens = clauses.getJSONObject(c).getJSONArray("arTokens");
                    for (int t = 0; t < tokens.length(); t++) {
                        JSONObject token = tokens.getJSONObject(t);
                        position++;
                        assertEquals("Each published word keeps its exact canonical position " + ref,
                                "w" + position, token.getString("id"));
                        String id = "Q:" + ref + ":W:" + position;
                        assertTrue("Every published word is checked exactly once", seen.add(id));
                        ReadingAlignment.WordMeaning actual = store.wordMeaning(id, "Q:" + ref, position);
                        assertNotNull("Every body word has an individual Android-loaded card " + id, actual);
                        assertEquals("Exact published base reaches Android " + id,
                                token.getString("baseMeaning"), actual.baseMeaning);
                        assertEquals("Exact published context reaches Android " + id,
                                token.getString("contextMeaning"), actual.contextMeaning);
                        assertEquals("Exact published teaching note reaches Android " + id,
                                token.getString("teacherNote"), actual.teacherNote);
                        JSONObject custom = explicit == null ? null : explicit.optJSONObject(Integer.toString(position));
                        if (custom != null) for (String field : List.of("baseMeaning", "contextMeaning", "teacherNote")) {
                            if (!custom.has(field)) continue;
                            assertEquals("Every explicit authored card field reaches the published edition " + id + " " + field,
                                    custom.getString(field), token.getString(field));
                            explicitSourceFields++;
                        }
                    }
                }
                int canonicalCount = (int) words(ayah(surah, index + 1)).stream()
                        .filter(word -> word.id.contains(":W:")).count();
                assertEquals("The publication includes every canonical Arabic body word " + ref, canonicalCount, position);
                ayahs++;
            }
        }
        assertEquals("The complete reviewed Para 16 range is checked", 269, ayahs);
        assertEquals("Every Para 16 body card has exact base/context/note parity", 2747, seen.size());
        assertTrue("The explicit authored card overrides are exercised", explicitSourceFields > 0);
        System.out.printf("Para 16 Android-loaded card parity: %d ayahs, %d exact export/runtime triplets, %d explicit source fields%n",
                ayahs, seen.size(), explicitSourceFields);
    }

    private void verifyParaSixteenContinuations() throws Exception {
        verifyReviewedContinuations("juz-16-precision-review-2026-12-08", 16, 16);
    }

    private void verifyReviewedContinuations(String directory, int firstJuz, int lastJuz) throws Exception {
        JSONArray cases = new JSONArray(Files.readString(REPO.resolve(
                "docs/easy-hindi-reviews/" + directory + "/continuation-cases.json")));
        assertTrue("Independent cross-ayah verb continuations are present", cases.length() > 0);
        Context context = contextWithAssets();
        EasyHindiStore store = new EasyHindiStore(context);
        assertTrue(store.available());
        Appearance theme = new Appearance();
        theme.reducedEffects = true;
        int checks = 0;
        for (int width : new int[] {360, 510}) {
            for (int c = 0; c < cases.length(); c++) {
                JSONObject oracle = cases.getJSONObject(c);
                String[] ref = oracle.getString("ref").split(":");
                int surah = Integer.parseInt(ref[0]), number = Integer.parseInt(ref[1]);
                assertTrue("Continuation belongs to the reviewed para",
                        inTanzilJuzRange(firstJuz, lastJuz, surah, number));
                String expected = oracle.getString("continuedFrom");
                String[] target = expected.split(":");
                assertTrue("Continuation expects a canonical Arabic word", expected.matches("Q:[0-9]+:[0-9]+:W:[0-9]+"));
                assertTrue("Continuation target really exists", words(ayah(Integer.parseInt(target[1]),
                        Integer.parseInt(target[2]))).stream().anyMatch(w -> w.id.equals(expected)));
                assertFalse("Continuation must leave the current ayah", expected.startsWith("Q:" + surah + ":" + number + ":"));
                Ayah ayah = ayah(surah, number);
                List<ContentStore.Word> words = words(ayah);
                if (oracle.has("noteContains")) {
                    String excerpt = oracle.getString("noteContains");
                    assertFalse("Continuation-note expectation is nonempty", excerpt.isBlank());
                    assertTrue("Continued clause explains the cross-ayah source " + ayah.id,
                            store.clauses(surah, number).stream().anyMatch(clause -> clause.note.contains(excerpt)
                                    && clause.hindi.stream().anyMatch(segment -> expected.equals(segment.continuedFrom))));
                }
                QuranText arabic = reader(ayah, words, (word, owner) -> fail("Unexpected source fallback"), width);
                HindiSelectionProbe selection = new HindiSelectionProbe();
                LinkedAyahTranslation linked = LinkedAyahTranslation.create(context, arabic, words,
                        store.clauses(surah, number), List.of(), theme, false, selection,
                        details -> fail("Continuation opened local word details"));
                assertNotNull(ayah.id, linked);
                List<String> opened = new ArrayList<>();
                linked.setContinuationListener(opened::add);
                TextView hindi = (TextView) privateField(linked, "translation");
                String anchor = oracle.getString("anchor"), fragment = oracle.getString("text");
                int within = anchor.indexOf(fragment);
                assertTrue("Continuation fragment has an independent anchor", within >= 0);
                assertEquals("Continuation fragment is unique inside its anchor", -1,
                        anchor.indexOf(fragment, within + 1));
                for (boolean expanded : new boolean[] {false, true}) {
                    for (boolean hold : new boolean[] {false, true}) {
                        Matcher tokens = Pattern.compile("[\\p{L}\\p{M}\\p{N}]+").matcher(fragment);
                        int tokenCount = 0;
                        while (tokens.find()) {
                            linked.clearSelection();
                            if (expanded) assertTrue("Open the current reading clauses", linked.select(words.get(0), true, false));
                            assertEquals("Continuation starts in the requested layout", expanded, linked.hasSelection());
                            if (expanded) assertSame("Expanded layout starts with the local seed",
                                    words.get(0), privateField(linked, "selectedWord"));
                            opened.clear();
                            int callbacks = selection.totalCallbacks;
                            int first = hindiFragmentStart(hindi, anchor, tokens.group(), within + tokens.start());
                            int spec = MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY);
                            hindi.measure(spec, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
                            hindi.layout(0, 0, hindi.getMeasuredWidth(), hindi.getMeasuredHeight());
                            Layout layout = hindi.getLayout();
                            int line = layout.getLineForOffset(first);
                            int last = Math.min(first + tokens.group().length(), layout.getLineVisibleEnd(line));
                            float right = layout.getLineForOffset(last) == line
                                    ? layout.getPrimaryHorizontal(last) : layout.getLineRight(line);
                            float x = (layout.getPrimaryHorizontal(first) + right) / 2f + hindi.getTotalPaddingLeft();
                            float y = (layout.getLineTop(line) + layout.getLineBottom(line)) / 2f + hindi.getTotalPaddingTop();
                            long time = SystemClock.uptimeMillis();
                            MotionEvent down = MotionEvent.obtain(time, time, MotionEvent.ACTION_DOWN, x, y, 0);
                            hindi.dispatchTouchEvent(down);
                            down.recycle();
                            if (hold) org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(
                                    java.time.Duration.ofMillis(android.view.ViewConfiguration.getLongPressTimeout()
                                            + android.view.ViewConfiguration.getTapTimeout() + 25L));
                            MotionEvent up = MotionEvent.obtain(time, hold ? SystemClock.uptimeMillis() : time + 35,
                                    MotionEvent.ACTION_UP, x, y, 0);
                            hindi.dispatchTouchEvent(up);
                            up.recycle();
                            String label = ayah.id + " " + tokens.group() + " at " + width
                                    + " expanded=" + expanded + " hold=" + hold;
                            assertEquals(label + " opens exactly the independently specified source word",
                                    List.of(expected), opened);
                            assertEquals(label + " cannot fall back to a local word", callbacks, selection.totalCallbacks);
                            assertNull(label + " clears the local word selection", privateField(linked, "selectedWord"));
                            assertTrue(label + " leaves no local Hindi highlight", selectedHindiCharacters(linked).isEmpty());
                            assertEquals(label + " leaves no Arabic underline", -1, privateField(arabic, "linkedStart"));
                            assertEquals(label + " cannot show neighboring details", false, detailsVisible(linked));
                            tokenCount++;
                            checks++;
                        }
                        assertTrue("Continuation fixture has lexical tap targets", tokenCount > 0);
                    }
                }
            }
        }
        System.out.printf("Independent Para %d–%d continuation tap/hold checks in both widths/layouts: %d%n",
                firstJuz, lastJuz, checks);
    }

    @Test public void juzFifteenAndSixteenSelectPreciseHindiPhrases() throws Exception {
        verifyLiteralPhrases(List.of(
                o(17, 24, 3, p("पंख")), o(17, 24, 4, p("विनम्रता का")),
                o(17, 24, 5, p("रहमत से", "से")), o(17, 24, 6, p("रहमत")),
                o(17, 17, 4, p("पीढ़ियाँ")),
                o(18, 18, 7, p("दाईं")), o(18, 18, 9, p("बाईं")),
                o(17, 51, 13, p("पहली")), o(17, 51, 14, p("बार")),
                o(18, 25, 4, p("तीन")), o(18, 25, 5, p("सौ")),
                o(18, 76, 11, p("मेरी ओर से", "से")), o(18, 76, 12, p("मेरी ओर")),
                o(19, 29, 8, p("पालने में", "में")), o(19, 29, 9, p("पालने")),
                o(20, 54, 5, p("इसमें", "में")), o(20, 54, 6, p("इसमें", "इस")),
                o(20, 94, 2, p("मेरी माँ के बेटे"))));
        paraFifteenReviewedFragmentsAtBothWidths();
        paraFifteenRepeatedVerbOpensThePreviousAyah();
    }

    private void paraFifteenReviewedFragmentsAtBothWidths() throws Exception {
        List<PhraseOracle> cases = List.of(
                o(17, 19, 10, p("होगी")), o(17, 19, 12, p("क़द्र")),
                o(17, 36, 6, p("जिस बात की", "की")),
                o(17, 47, 15, p("तुम तो बस", "तो बस")), o(17, 47, 17, p("तुम तो बस", "बस")),
                o(17, 51, 23, p("हो सकता है कि", "कि")),
                o(17, 53, 5, p("वही")), o(17, 53, 6, p("सबसे अच्छी हो")),
                o(18, 18, 6, p("दाईं तरफ़", "तरफ़")),
                o(18, 24, 15, p("इससे भी", "से")), o(18, 24, 16, p("इससे भी", "इस")),
                o(18, 50, 13, p("हुक्म से", "से")),
                o(18, 62, 5, p("हमें हमारा", "हमें"), p("लाओ")),
                o(18, 66, 6, p("इस शर्त पर")), o(18, 66, 7, p("कि")));
        for (int width : new int[] {360, 510}) verifyLiteralPhrases(cases, width);
        verifyParaThreeFourReverseCase(17, 36, 6, "जिस बात की", "की");
        verifyParaThreeFourReverseCase(18, 24, 15, "इससे भी", "से");
        verifyParaThreeFourReverseCase(18, 50, 13, "हुक्म से", "से");
    }

    private void paraFifteenRepeatedVerbOpensThePreviousAyah() throws Exception {
        verifyContinuedHindiOpensArabic(17, 51, "Q:17:50:W:2", "चीज़ बन जाओ", "बन", "जाओ");
    }

    private void verifyContinuedHindiOpensArabic(int surah, int number, String expectedWordId,
            String anchor, String... fragments) throws Exception {
        Context context = contextWithAssets();
        EasyHindiStore store = new EasyHindiStore(context);
        Ayah ayah = ayah(surah, number);
        List<ContentStore.Word> words = words(ayah);
        for (int width : new int[] {360, 510}) {
            QuranText arabic = reader(ayah, words, (w, owner) -> fail("Unexpected fallback"), width);
            LinkedAyahTranslation linked = LinkedAyahTranslation.create(context, arabic, words,
                    store.clauses(surah, number), List.of(), new Appearance(), false,
                    (owner, w, ar, held) -> owner.select(w, ar, held), details -> fail("Unexpected details"));
            List<String> opened = new ArrayList<>();
            linked.setContinuationListener(opened::add);
            TextView translation = (TextView) privateField(linked, "translation");
            for (boolean expanded : new boolean[] {false, true}) {
                for (boolean hold : new boolean[] {false, true}) {
                    for (String fragment : fragments) {
                        linked.clearSelection();
                        if (expanded) linked.select(words.get(0), true, false);
                        opened.clear();
                        touchHindiFragment(translation, anchor, fragment, hold, width);
                        assertEquals(List.of(expectedWordId), opened);
                        assertNull(privateField(linked, "selectedWord"));
                        assertTrue(selectedHindiCharacters(linked).isEmpty());
                    }
                }
            }
        }
    }

    @Test public void productionTapsForEveryJuzSeventeenWord() throws Exception {
        verifyTanzilJuz(17, 190, 2443, 8);
    }

    @Test public void juzSeventeenFreshLiteralTargetsAtBothWidths() throws Exception {
        // Literal oracles were agreed while reading the Arabic and Hindi,
        // independently of the production owner arrays. Subword anchors protect
        // the मन/चाही and उस/के लिए boundaries; repeated pronouns remain distinct.
        List<PhraseOracle> cases = List.of(
                o(21, 1, 2, p("लोगों का")),
                o(21, 1, 3, p("लोगों का", "का"), p("हिसाब")),
                o(21, 36, 13, p("हालाँकि"), p("वे ख़ुद", "वे")),
                o(21, 36, 16, p("वे ख़ुद")),
                o(21, 44, 13, p("ज़मीन को")),
                o(21, 44, 14, p("ज़मीन को"), p("घटाते")),
                o(21, 101, 2, p("जिनके")),
                o(21, 101, 4, p("जिनके लिए")),
                o(21, 102, 7, p("मनचाही", "चाही")),
                o(21, 102, 8, p("अपनी"), p("मनचाही", "मन")),
                o(21, 71, 5, p("जिसमें", "जिस")),
                o(21, 71, 7, p("जिसमें")),
                o(21, 77, 11, p("इसलिए"), p("इसलिए उन सबको", "उन"), p("हमने डुबो दिया")),
                o(21, 77, 12, p("सबको")),
                o(21, 81, 8, p("जिसमें", "जिस")),
                o(21, 81, 10, p("जिसमें")),
                o(21, 84, 15, p("रहमत थी और", "और"), p("याद दिलाने वाली बात")),
                o(22, 11, 16, p("वह ईमान से पीछे हट जाता है")),
                o(22, 11, 17, p("वह ईमान से पीछे हट जाता है")),
                o(22, 11, 18, p("वह ईमान से पीछे हट जाता है")),
                o(22, 35, 1, p("ये वे लोग हैं जिनके")),
                o(22, 35, 6, p("जिनके दिल")),
                o(22, 37, 16, p("तुम उसके लिए", "के लिए")),
                o(22, 37, 17, p("जो राह", "जो"), p("तुम उसके लिए", "उस")),
                o(22, 40, 28, p("ज़रूर मदद करेगा")),
                o(22, 40, 30, p("जो उसकी मदद", "जो"), p("अल्लाह उसकी ज़रूर", "उसकी")),
                o(22, 40, 31, p("उसकी मदद करे")),
                o(22, 44, 3, p("मूसा को भी", "भी"), p("झुठलाया गया")),
                o(22, 44, 4, p("मूसा को")),
                o(22, 53, 6, p("उन लोगों के लिए"), p("जिनके दिलों", "जिनके")),
                o(22, 53, 8, p("जिनके दिलों")),
                o(22, 65, 15, p("वह आसमान", "वह"), p("थामे रखता है"), p("न गिर पड़े", "न")),
                o(22, 65, 18, p("ताकि वह", "वह"), p("गिर पड़े")));
        for (int width : new int[] {360, 510}) verifyLiteralPhrases(cases, width);
    }

    @Test public void juzSeventeenFreshReverseOwnersAtBothWidthsAndLayouts() throws Exception {
        // Expected primary positions and the one reviewed three-word idiom are
        // explicit. A forward alias may never silently become the reverse owner.
        JSONArray cases = new JSONArray("""
                [
                  {"ref":"21:1","word":2,"anchor":"लोगों का हिसाब","text":"का"},
                  {"ref":"21:1","word":2,"anchor":"लोगों का हिसाब","text":"लोगों"},
                  {"ref":"21:1","word":3,"anchor":"लोगों का हिसाब","text":"हिसाब"},
                  {"ref":"21:13","word":5,"anchor":"जिस ऐश में","text":"जिस"},
                  {"ref":"21:13","word":6,"anchor":"जिस ऐश में","text":"ऐश"},
                  {"ref":"21:13","word":7,"anchor":"जिस ऐश में","text":"में"},
                  {"ref":"21:29","word":8,"anchor":"तो उसे हम","text":"तो"},
                  {"ref":"21:29","word":8,"anchor":"तो उसे हम","text":"उसे"},
                  {"ref":"21:29","word":9,"anchor":"जहन्नम की सज़ा देंगे","text":"सज़ा"},
                  {"ref":"21:36","word":13,"anchor":"हालाँकि वे ख़ुद","text":"हालाँकि"},
                  {"ref":"21:36","word":16,"anchor":"हालाँकि वे ख़ुद","text":"वे"},
                  {"ref":"21:36","word":16,"anchor":"हालाँकि वे ख़ुद","text":"ख़ुद"},
                  {"ref":"21:41","word":7,"anchor":"जिन लोगों ने उनका","text":"जिन लोगों ने"},
                  {"ref":"21:41","word":7,"anchor":"उन्हें घेर लिया","text":"उन्हें"},
                  {"ref":"21:41","word":6,"anchor":"उन्हें घेर लिया","text":"घेर लिया"},
                  {"ref":"21:44","word":13,"anchor":"ज़मीन को","text":"ज़मीन"},
                  {"ref":"21:44","word":13,"anchor":"ज़मीन को","text":"को"},
                  {"ref":"21:44","word":14,"anchor":"घटाते","text":"घटाते"},
                  {"ref":"21:71","word":5,"anchor":"जिसमें सारे","text":"जिस"},
                  {"ref":"21:71","word":7,"anchor":"जिसमें सारे","text":"में"},
                  {"ref":"21:77","word":11,"anchor":"इसलिए उन सबको","text":"उन"},
                  {"ref":"21:77","word":12,"anchor":"इसलिए उन सबको","text":"सबको"},
                  {"ref":"21:81","word":8,"anchor":"जिसमें हमने","text":"जिस"},
                  {"ref":"21:81","word":10,"anchor":"जिसमें हमने","text":"में"},
                  {"ref":"21:84","word":15,"anchor":"याद दिलाने वाली बात","text":"याद दिलाने वाली बात"},
                  {"ref":"21:101","word":2,"anchor":"जिनके लिए","text":"जिनके"},
                  {"ref":"21:101","word":4,"anchor":"जिनके लिए","text":"लिए"},
                  {"ref":"21:102","word":8,"anchor":"अपनी मनचाही","text":"मन"},
                  {"ref":"21:102","word":8,"anchor":"अपनी मनचाही","text":"अपनी"},
                  {"ref":"21:102","word":7,"anchor":"अपनी मनचाही","text":"चाही"},
                  {"ref":"22:11","word":16,"anchor":"वह ईमान से पीछे हट जाता है","text":"ईमान से पीछे हट जाता है","expectedWords":[16,17,18]},
                  {"ref":"22:35","word":1,"anchor":"जिनके दिल","text":"जिनके"},
                  {"ref":"22:35","word":6,"anchor":"जिनके दिल","text":"दिल"},
                  {"ref":"22:37","word":17,"anchor":"तुम उसके लिए","text":"उस"},
                  {"ref":"22:37","word":16,"anchor":"तुम उसके लिए","text":"के लिए"},
                  {"ref":"22:40","word":31,"anchor":"जो उसकी मदद करे","text":"उसकी"},
                  {"ref":"22:40","word":30,"anchor":"अल्लाह उसकी ज़रूर","text":"उसकी"},
                  {"ref":"22:44","word":4,"anchor":"मूसा को भी","text":"मूसा को"},
                  {"ref":"22:44","word":3,"anchor":"मूसा को भी","text":"भी"},
                  {"ref":"22:53","word":6,"anchor":"जिनके दिलों","text":"जिनके"},
                  {"ref":"22:53","word":8,"anchor":"जिनके दिलों","text":"दिलों"},
                  {"ref":"22:65","word":15,"anchor":"न गिर पड़े","text":"न"},
                  {"ref":"22:65","word":18,"anchor":"न गिर पड़े","text":"गिर पड़े"}
                ]
                """);
        Context context = contextWithAssets();
        EasyHindiStore store = new EasyHindiStore(context);
        assertTrue(store.available());
        int checks = 0;
        for (int width : new int[] {360, 510}) for (int i = 0; i < cases.length(); i++) {
            JSONObject oracle = cases.getJSONObject(i);
            String[] ref = oracle.getString("ref").split(":");
            int surah = Integer.parseInt(ref[0]), number = Integer.parseInt(ref[1]);
            assertTrue("Fresh reverse oracle belongs exactly to Para 17", surah == 21 || surah == 22);
            Ayah ayah = ayah(surah, number);
            List<ContentStore.Word> words = words(ayah);
            QuranText arabic = reader(ayah, words, (word, owner) -> fail("Unexpected Para 17 fallback"), width);
            HindiSelectionProbe selection = new HindiSelectionProbe();
            LinkedAyahTranslation linked = LinkedAyahTranslation.create(context, arabic, words,
                    store.clauses(surah, number), List.of(), new Appearance(), false, selection,
                    details -> fail("Unexpected Para 17 details action"));
            assertNotNull(linked);
            for (boolean expanded : new boolean[] {false, true}) for (boolean hold : new boolean[] {false, true}) {
                checks += verifyExplicitReverseTouches(linked, words, oracle, width, expanded, hold, selection, true);
            }
        }
        assertEquals("Every independent fresh Para 17 reverse fixture is retained", 43, cases.length());
        System.out.printf("Fresh Para 17 reverse oracles: %d cases, %d exact tap/hold checks at both widths/layouts%n",
                cases.length(), checks);
    }

    @Test public void juzSeventeenPublishedCardsMatchRuntime() throws Exception {
        // The baseline had 29 scalar context differences: the expanded edition
        // advertised the authored wording while the app used a concatenated
        // link gloss. Check the actual Android-loaded values for every word.
        EasyHindiStore store = new EasyHindiStore(contextWithAssets());
        assertTrue(store.available());
        Set<String> seen = new HashSet<>();
        int ayahs = 0;
        for (int surah : new int[] {21, 22}) {
            JSONArray rows = new JSONArray(Files.readString(REPO.resolve(
                    String.format(java.util.Locale.ROOT, "data/easy-hindi/%03d.json", surah))));
            assertEquals("The published Para 17 surah has every ayah", surah == 21 ? 112 : 78, rows.length());
            for (int index = 0; index < rows.length(); index++) {
                JSONObject row = rows.getJSONObject(index);
                String ref = surah + ":" + (index + 1);
                assertEquals("Published ayahs keep canonical order", ref, row.getString("ref"));
                assertEquals("Published and runtime paragraphs agree", row.getString("fullAyahEasy"), store.text("Q:" + ref));
                JSONArray clauses = row.getJSONArray("clauses");
                for (int clause = 0; clause < clauses.length(); clause++) {
                    JSONArray tokens = clauses.getJSONObject(clause).getJSONArray("arTokens");
                    for (int token = 0; token < tokens.length(); token++) {
                        JSONObject published = tokens.getJSONObject(token);
                        int position = Integer.parseInt(published.getString("id").substring(1));
                        String id = "Q:" + ref + ":W:" + position;
                        assertTrue("A published word appears exactly once", seen.add(id));
                        ReadingAlignment.WordMeaning actual = store.wordMeaning(id, "Q:" + ref, position);
                        assertNotNull("Every published word has its individual runtime card " + id, actual);
                        assertEquals("Published base reaches the actual runtime " + id,
                                published.getString("baseMeaning"), actual.baseMeaning);
                        assertEquals("Published context reaches the actual runtime " + id,
                                published.getString("contextMeaning"), actual.contextMeaning);
                        assertEquals("Published teaching note reaches the actual runtime " + id,
                                published.getString("teacherNote"), actual.teacherNote);
                    }
                }
                ayahs++;
            }
        }
        assertEquals("Both complete Para 17 surahs are checked", 190, ayahs);
        assertEquals("Every canonical Para 17 Arabic body word has one matching card", 2443, seen.size());
        System.out.println("All 2,443 Para 17 base/context/note triplets match the Android-loaded edition.");
    }

    @Test public void juzSeventeenReviewedCardsAreVisible() throws Exception {
        record Card(int surah, int ayah, int word, String base, String context, String note) {}
        List<Card> cases = List.of(
                new Card(21, 15, 8, "बुझ चुके", "और बुझी हुई आग की तरह … बेजान", "जीवन और हलचल समाप्त"),
                new Card(22, 20, 1, "गलाया जाएगा", "गल जाएगा या गल जाएँगी", "पेट के अंदर की चीज़ें और खालें"),
                new Card(22, 25, 5, "से या के बारे में", "से", "अल्लाह की राह"),
                new Card(22, 46, 5, "तो होते", "जिससे … होते", "जिससे"),
                new Card(22, 11, 16, "पलट गया", "वह पलट जाता है", "ईमान से पीछे हट जाना"),
                new Card(22, 11, 17, "पर", "के बल", "मुँह के बल"),
                new Card(22, 11, 18, "उसका मुँह", "अपना मुँह", "ईमान से पीछे हटना"));
        Context context = contextWithAssets();
        EasyHindiStore store = new EasyHindiStore(context);
        int checks = 0;
        for (int width : new int[] {360, 510}) for (Card oracle : cases) {
            Ayah ayah = ayah(oracle.surah, oracle.ayah);
            List<ContentStore.Word> words = words(ayah);
            ContentStore.Word word = words.stream().filter(value -> value.id.contains(":W:")
                    && value.position == oracle.word).findFirst().orElseThrow();
            QuranText arabic = reader(ayah, words, (value, owner) -> fail("Unexpected word-card fallback"), width);
            LinkedAyahTranslation linked = LinkedAyahTranslation.create(context, arabic, words,
                    store.clauses(oracle.surah, oracle.ayah), List.of(), new Appearance(), false,
                    (owner, value, fromArabic, hold) -> owner.select(value, fromArabic, hold),
                    details -> fail("Unexpected word-card details action"));
            for (boolean expanded : new boolean[] {false, true}) {
                linked.clearSelection();
                if (expanded) linked.select(words.get((words.indexOf(word) + 1) % words.size()), true, false);
                tapArabicNoteFixture(ayah, word, arabic);
                assertSame("The reviewed card belongs to the exact tapped word", word, privateField(linked, "selectedWord"));
                assertArabicUnderlinedWords(arabic, List.of(word));
                ReadingAlignment.WordMeaning actual = store.wordMeaning(word.id, ayah.id, word.position);
                assertEquals("Reviewed literal base " + word.id, oracle.base, actual.baseMeaning);
                assertEquals("Reviewed context " + word.id, oracle.context, actual.contextMeaning);
                TextView gloss = (TextView) privateField(linked, "gloss");
                TextView note = (TextView) privateField(linked, "note");
                assertTrue("The app visibly shows the reviewed context " + word.id,
                        gloss.getText().toString().endsWith("  ·  " + oracle.context));
                assertEquals("The reviewed teaching note is visible", TextView.VISIBLE, note.getVisibility());
                assertTrue("The visible note explains this exact meaning " + word.id,
                        note.getText().toString().contains(oracle.note));
                if (!oracle.base.equals(oracle.context)) assertTrue("The literal base stays visible " + word.id,
                        note.getText().toString().contains("आम अर्थ: " + oracle.base));
                checks++;
            }
            linked.clearSelection();
        }
        assertEquals("Every reviewed word card runs at both widths and both selection states", cases.size() * 4, checks);
        System.out.printf("Fresh Para 17 visible cards: %d independent cases, %d real Arabic taps%n", cases.size(), checks);
    }

    @Test public void productionTapsForEveryJuzEighteenWord() throws Exception {
        verifyTanzilJuz(18, 202, 2641, 12);
    }

    @Test public void juzEighteenReviewedLiteralTargetsAtBothWidths() throws Exception {
        verifyReviewedLiteralTargets("juz-18-deep-review-2026-12-08", 18, 18);
    }

    @Test public void juzEighteenIndependentReverseTargetsAtBothWidthsAndLayouts() throws Exception {
        verifyReviewedReverseTargets("juz-18-deep-review-2026-12-08", 18, 18);
    }

    @Test public void juzEighteenContinuedVerbsOpenTheirExactArabicWord() throws Exception {
        verifyReviewedContinuations("juz-18-deep-review-2026-12-08", 18, 18);
    }

    @Test public void juzEighteenReviewedWordMeaningsAtBothWidths() throws Exception {
        verifyReviewedWordMeanings("juz-18-deep-review-2026-12-08", 18, 18);
    }

    @Test public void juzEighteenOpeningWordsKeepTheirOwnIdentities() throws Exception {
        verifyOpeningBismillah(23, 25);
    }

    @Test public void juzEighteenReviewedClausesKeepTheirBoundariesAndNotes() throws Exception {
        verifyParaEighteenReviewedClauses("juz-18-deep-review-2026-12-08", "clause-cases.json");
    }

    private void verifyParaEighteenReviewedClauses(String directory, String file) throws Exception {
        JSONArray cases = reviewedCases(directory, file);
        assertTrue("Independent Para 18 clause expectations are present", cases.length() > 0);
        Context context = contextWithAssets();
        EasyHindiStore store = new EasyHindiStore(context);
        assertTrue(store.available());
        Appearance theme = new Appearance();
        theme.reducedEffects = true;
        int boundaryTaps = 0, noteChecks = 0;
        for (int width : new int[] {360, 510}) {
            for (int i = 0; i < cases.length(); i++) {
                JSONObject oracle = cases.getJSONObject(i);
                String[] ref = oracle.getString("ref").split(":");
                assertEquals("Clause reference has surah and ayah", 2, ref.length);
                int surah = Integer.parseInt(ref[0]), number = Integer.parseInt(ref[1]);
                assertTrue("Clause belongs to Para 18", inTanzilJuzRange(18, 18, surah, number));
                Ayah ayah = ayah(surah, number);
                List<ContentStore.Word> words = words(ayah);
                List<ReadingAlignment.Clause> clauses = store.clauses(surah, number);
                JSONArray ranges = oracle.getJSONArray("ranges");
                assertTrue("Clause ranges are independently specified", ranges.length() > 0);
                assertEquals("Exact reviewed clause count " + ayah.id, ranges.length(), clauses.size());
                QuranText arabic = reader(ayah, words, (word, owner) -> fail("Unexpected source fallback"), width);
                LinkedAyahTranslation linked = LinkedAyahTranslation.create(context, arabic, words,
                        clauses, List.of(), theme, false,
                        (owner, word, fromArabic, hold) -> owner.select(word, fromArabic, hold),
                        details -> fail("Unexpected word details"));
                assertNotNull(ayah.id, linked);
                List<String> paragraphs = new ArrayList<>();
                for (ReadingAlignment.Clause clause : clauses) {
                    StringBuilder paragraph = new StringBuilder();
                    for (ReadingAlignment.Segment segment : clause.hindi) paragraph.append(segment.text);
                    paragraphs.add(paragraph.toString());
                }
                TextView hindi = (TextView) privateField(linked, "translation");
                assertEquals("Collapsed clauses preserve the complete Hindi sentence " + ayah.id,
                        store.text(ayah.id), hindi.getText().toString());
                for (int c = 0; c < ranges.length(); c++) {
                    JSONArray range = ranges.getJSONArray(c);
                    assertEquals("Clause fixture has first and last word", 2, range.length());
                    int firstPosition = range.getInt(0), lastPosition = range.getInt(1);
                    ReadingAlignment.Clause clause = clauses.get(c);
                    assertEquals("Reviewed first clause word " + ayah.id, firstPosition,
                            clause.links.get(0).firstWord);
                    assertEquals("Reviewed last clause word " + ayah.id, lastPosition,
                            clause.links.get(clause.links.size() - 1).lastWord);
                    ContentStore.Word first = words.stream().filter(word -> word.id.contains(":W:")
                            && word.position == firstPosition).findFirst().orElseThrow();
                    ContentStore.Word last = words.stream().filter(word -> word.id.contains(":W:")
                            && word.position == lastPosition).findFirst().orElseThrow();
                    for (ContentStore.Word word : List.of(first, last)) {
                        linked.clearSelection();
                        Layout layout = arabic.getLayout();
                        int start = start(ayah, word), line = layout.getLineForOffset(start);
                        RectF bounds = new RectF();
                        assertTrue(new RoundedTextHighlight(context).boundsForLine(layout, start,
                                Math.min(end(ayah, word), layout.getLineVisibleEnd(line)), line, bounds));
                        assertTrue("Clause boundary tap " + word.id, tap(arabic, line, bounds.centerX()));
                        assertSame("Clause boundary keeps the tapped word " + word.id,
                                word, privateField(linked, "selectedWord"));
                        assertArabicUnderlinedWords(arabic, List.of(word));
                        assertEquals("Clause paint begins at its independently reviewed word " + word.id,
                                start(ayah, first), privateField(arabic, "clauseStart"));
                        assertEquals("Clause paint ends at its independently reviewed word " + word.id,
                                end(ayah, last), privateField(arabic, "clauseEnd"));
                        assertEquals("Expanded paragraphs keep every reviewed clause " + ayah.id,
                                String.join("\n\n", paragraphs), hindi.getText().toString());
                        TextView note = (TextView) privateField(linked, "note");
                        assertEquals("Clause boundary word exposes its note " + word.id,
                                TextView.VISIBLE, note.getVisibility());
                        boundaryTaps++;
                    }
                }
                JSONArray notes = oracle.optJSONArray("noteCases");
                if (notes != null) for (int n = 0; n < notes.length(); n++) {
                    JSONObject expected = notes.getJSONObject(n);
                    ReadingAlignment.Clause clause = expectedClause(clauses, expected.getInt("start"));
                    assertEquals("Clause-note first word " + ayah.id, expected.getInt("start"),
                            clause.links.get(0).firstWord);
                    assertEquals("Clause-note last word " + ayah.id, expected.getInt("end"),
                            clause.links.get(clause.links.size() - 1).lastWord);
                    String excerpt = expected.getString("contains");
                    assertFalse("Clause-note expectation is nonempty", excerpt.isBlank());
                    assertTrue("Reviewed continuation or idiom note " + ayah.id + ": " + excerpt,
                            clause.note.contains(excerpt));
                    int notePosition = expected.getInt("start");
                    ContentStore.Word noteWord = words.stream().filter(word -> word.id.contains(":W:")
                            && word.position == notePosition).findFirst().orElseThrow();
                    for (boolean expandedStart : new boolean[] {false, true}) {
                        linked.clearSelection();
                        if (expandedStart) {
                            ContentStore.Word seed = words.get((words.indexOf(noteWord) + 1) % words.size());
                            assertNotSame("Clause-note reselection uses another word", noteWord, seed);
                            linked.select(seed, true, false);
                            assertSame("Clause-note expanded start selected its seed", seed,
                                    privateField(linked, "selectedWord"));
                        }
                        Layout layout = arabic.getLayout();
                        int start = start(ayah, noteWord), line = layout.getLineForOffset(start);
                        RectF bounds = new RectF();
                        assertTrue(new RoundedTextHighlight(context).boundsForLine(layout, start,
                                Math.min(end(ayah, noteWord), layout.getLineVisibleEnd(line)), line, bounds));
                        assertTrue("Clause-note Arabic tap " + noteWord.id,
                                tap(arabic, line, bounds.centerX()));
                        assertSame("Clause note belongs to the exact selected word " + noteWord.id,
                                noteWord, privateField(linked, "selectedWord"));
                        assertArabicUnderlinedWords(arabic, List.of(noteWord));
                        TextView note = (TextView) privateField(linked, "note");
                        assertEquals("Reviewed clause note is displayed " + noteWord.id,
                                TextView.VISIBLE, note.getVisibility());
                        assertTrue("Displayed continuation or idiom note " + noteWord.id + ": " + excerpt,
                                note.getText().toString().contains(excerpt));
                        noteChecks++;
                    }
                }
                linked.clearSelection();
            }
        }
        System.out.printf("Independent Para 18 clauses: %d cases, %d boundary taps, %d visible note assertions at both widths%n",
                cases.length(), boundaryTaps, noteChecks);
    }

    // Fresh Para 18 oracles are independently authored from the Arabic/Hindi
    // reading. Fixed counts make accidental omission visible during integration.
    private static final int NATIVE_18_LITERAL_COUNT = 173;
    private static final int NATIVE_18_CARD_COUNT = 105;
    private static final int NATIVE_18_REVERSE_COUNT = 180;
    private static final int NATIVE_18_TEXT_COUNT = 23;
    private static final int NATIVE_18_CLAUSE_COUNT = 11;

    @Test public void juzEighteenFreshRereadLiteralTargetsAtBothWidths() throws Exception {
        verifyParaEighteenFreshArabicFixtures("native-literal-cases.json");
    }

    @Test public void juzEighteenFreshRereadReverseTargetsAtBothWidths() throws Exception {
        assertEquals("All independently authored Para 18 reverse fixtures remain present", NATIVE_18_REVERSE_COUNT,
                reviewedCases(PARA_18_FRESH_REREAD, "native-reverse-cases.json").length());
        verifyReviewedReverseTargets(PARA_18_FRESH_REREAD, 18, 18, "native-reverse-cases.json");
    }

    @Test public void juzEighteenFreshRereadWordCardsAtBothWidths() throws Exception {
        verifyParaEighteenFreshArabicFixtures("native-card-cases.json");
    }

    @Test public void juzEighteenFreshRereadClausesKeepTheirBoundariesAndNotes() throws Exception {
        assertEquals("Every independently reviewed Para 18 clause remains present", NATIVE_18_CLAUSE_COUNT,
                reviewedCases(PARA_18_FRESH_REREAD, "native-clause-cases.json").length());
        verifyParaEighteenReviewedClauses(PARA_18_FRESH_REREAD, "native-clause-cases.json");
    }

    @Test public void juzEighteenFreshRereadFullParagraphsAtBothWidths() throws Exception {
        JSONArray cases = reviewedCases(PARA_18_FRESH_REREAD, "native-text-cases.json");
        assertEquals("Every independently reviewed complete-paragraph correction is retained", NATIVE_18_TEXT_COUNT, cases.length());
        Set<String> refs = new HashSet<>();
        Context context = contextWithAssets();
        EasyHindiStore store = new EasyHindiStore(context);
        assertTrue(store.available());
        Appearance theme = new Appearance();
        theme.reducedEffects = true;
        int checks = 0;
        for (int width : new int[] {360, 510}) for (int i = 0; i < cases.length(); i++) {
            JSONObject oracle = cases.getJSONObject(i);
            String ref = oracle.getString("ref"), expected = oracle.getString("text");
            assertFalse("The independent complete paragraph is nonempty", expected.isBlank());
            if (width == 360) assertTrue("Each complete paragraph has one independent expectation", refs.add(ref));
            String[] parts = ref.split(":");
            int surah = Integer.parseInt(parts[0]), number = Integer.parseInt(parts[1]);
            assertTrue("The complete paragraph belongs to Para 18", inTanzilJuzRange(18, 18, surah, number));
            Ayah ayah = ayah(surah, number);
            List<ContentStore.Word> words = words(ayah);
            List<ReadingAlignment.Clause> clauses = store.clauses(surah, number);
            List<ReadingAlignment.Clause> opening = number == 1 ? store.clauses(1, 1) : List.of();
            String openingText = number == 1
                    ? "अल्लाह के नाम से, जो बहुत मेहरबान, बेहद रहम करने वाला है।\n\n" : "";
            String expectedReader = openingText + expected;
            assertEquals("Stored Hindi retains every independently read word and punctuation mark in " + ref,
                    expected, store.text(ayah.id));
            QuranText arabic = reader(ayah, words, (word, owner) -> fail("Unexpected paragraph fallback"), width);
            HindiSelectionProbe selection = new HindiSelectionProbe();
            LinkedAyahTranslation linked = LinkedAyahTranslation.create(context, arabic, words, clauses, opening,
                    theme, false, selection, details -> fail("Unexpected paragraph detail fallback"));
            assertNotNull(linked);
            TextView hindi = (TextView) privateField(linked, "translation");
            assertEquals("Collapsed paragraph retains exact independently read Hindi in " + ref,
                    expectedReader, hindi.getText().toString());
            checks++;
            List<ContentStore.Word> body = words.stream().filter(word -> word.id.contains(":W:")).toList();
            ContentStore.Word first = body.get(0), last = body.get(body.size() - 1);
            assertNotSame("Complete paragraph checks both beginning and ending words", first, last);
            for (ContentStore.Word word : List.of(first, last)) {
                linked.clearSelection();
                int callbacks = selection.totalCallbacks;
                tapArabicNoteFixture(ayah, word, arabic);
                assertEquals("Paragraph expansion follows a fresh Arabic gesture", callbacks + 1, selection.totalCallbacks);
                assertSame("The exact tapped boundary word opens the paragraph", word, privateField(linked, "selectedWord"));
                assertArabicUnderlinedWords(arabic, List.of(word));
                assertEquals("Word details retain only the tapped paragraph boundary", List.of(word), linked.detailsSelection().words);
                // Only the real clause separators change in expanded mode.
                // Do not trim or normalize away quotation marks or punctuation.
                assertTrue("The exact opening survives paragraph expansion in " + ref,
                        hindi.getText().toString().startsWith(openingText));
                assertEquals("Expanded clauses preserve the complete independent paragraph in " + ref,
                        expected, hindi.getText().toString().substring(openingText.length()).replace("\n\n", " "));
                checks++;
            }
            linked.clearSelection();
            assertEquals("Clearing returns the identical complete paragraph in " + ref,
                    expectedReader, hindi.getText().toString());
        }
        assertEquals("Every reviewed full paragraph has a distinct independent oracle", NATIVE_18_TEXT_COUNT, refs.size());
        assertEquals("Every complete paragraph runs at both widths and three reader states", NATIVE_18_TEXT_COUNT * 6, checks);
        System.out.printf("Fresh Para 18 full paragraphs: %d independent cases, %d exact text checks at both widths and collapsed/expanded states%n",
                cases.length(), checks);
    }

    private void verifyParaEighteenFreshArabicFixtures(String file) throws Exception {
        // These expected strings and owners are authored during the independent
        // Arabic/Hindi reading. Never obtain an oracle from the rendered links.
        JSONArray cases = reviewedCases(PARA_18_FRESH_REREAD, file);
        assertEquals("All independently authored Para 18 Arabic fixtures remain present",
                file.equals("native-literal-cases.json") ? NATIVE_18_LITERAL_COUNT : NATIVE_18_CARD_COUNT, cases.length());
        Context context = contextWithAssets();
        EasyHindiStore store = new EasyHindiStore(context);
        assertTrue(store.available());
        Appearance theme = new Appearance();
        theme.reducedEffects = true;
        int checks = 0;
        for (int width : new int[] {360, 510}) for (int i = 0; i < cases.length(); i++) {
            JSONObject oracle = cases.getJSONObject(i);
            String[] ref = oracle.getString("ref").split(":");
            int surah = Integer.parseInt(ref[0]), number = Integer.parseInt(ref[1]);
            assertTrue("Fresh Arabic fixture belongs to Para 18", inTanzilJuzRange(18, 18, surah, number));
            Ayah ayah = ayah(surah, number);
            List<ContentStore.Word> words = words(ayah);
            int position = oracle.getInt("word");
            ContentStore.Word word = words.stream().filter(value -> value.id.contains(":W:")
                    && value.position == position).findFirst().orElseThrow();
            List<ReadingAlignment.Clause> clauses = store.clauses(surah, number);
            List<ReadingAlignment.Clause> opening = number == 1 ? store.clauses(1, 1) : List.of();
            QuranText arabic = reader(ayah, words, (value, owner) -> fail("Unexpected Para 18 fallback " + value.id), width);
            HindiSelectionProbe selection = new HindiSelectionProbe();
            LinkedAyahTranslation linked = LinkedAyahTranslation.create(context, arabic, words,
                    clauses, opening, theme, false, selection,
                    details -> fail("Unexpected Para 18 details fallback"));
            assertNotNull(word.id, linked);
            for (boolean expandedStart : new boolean[] {false, true}) {
                linked.clearSelection();
                if (expandedStart) {
                    ContentStore.Word seed = words.get((words.indexOf(word) + 1) % words.size());
                    assertNotSame("Independent Para 18 expanded start uses another word", word, seed);
                    assertTrue("Independent Para 18 seed opens the reading clauses", linked.select(seed, true, false));
                }
                Layout layout = arabic.getLayout();
                int from = start(ayah, word), line = layout.getLineForOffset(from);
                RectF bounds = new RectF();
                assertTrue(new RoundedTextHighlight(context).boundsForLine(layout, from,
                        Math.min(end(ayah, word), layout.getLineVisibleEnd(line)), line, bounds));
                int callbacks = selection.totalCallbacks;
                assertTrue(word.id, tap(arabic, line, bounds.centerX()));
                String label = word.id + " at " + width + " expandedStart=" + expandedStart;
                assertEquals(label + " sends one fresh selection callback", callbacks + 1, selection.totalCallbacks);
                assertSame(label + " selects the independently specified Arabic word", word, privateField(linked, "selectedWord"));
                assertArabicUnderlinedWords(arabic, List.of(word));
                assertEquals(label + " opens details for one word only", List.of(word), linked.detailsSelection().words);
                if (oracle.has("pieces")) {
                    String hindi = ((TextView) privateField(linked, "translation")).getText().toString();
                    Set<Integer> expected = new HashSet<>();
                    JSONArray pieces = oracle.getJSONArray("pieces");
                    assertTrue("Complete independent Hindi selection is nonempty", pieces.length() > 0);
                    for (int p = 0; p < pieces.length(); p++) {
                        JSONObject piece = pieces.getJSONObject(p);
                        String anchor = piece.getString("anchor"), fragment = piece.getString("text");
                        int within = anchor.indexOf(fragment);
                        assertFalse("Independent Hindi fragment is nonempty", fragment.isBlank());
                        assertTrue("Independent Hindi fragment belongs to its anchor", within >= 0);
                        assertEquals("Independent Hindi fragment occurs once in its anchor", -1,
                                anchor.indexOf(fragment, within + 1));
                        Matcher match = Pattern.compile(readerLiteral(anchor.substring(0, within))
                                + "(" + readerLiteral(fragment) + ")"
                                + readerLiteral(anchor.substring(within + fragment.length()))).matcher(hindi);
                        assertTrue(label + " contains independent anchor " + anchor, match.find());
                        addMeaningCharacters(expected, hindi, match.start(1), match.end(1));
                        assertFalse(label + " has an unambiguous independent anchor " + anchor, match.find());
                    }
                    assertEquals(label + " selects all and only independently read Hindi characters; actual="
                            + selectedHindi(linked), expected, selectedHindiCharacters(linked));
                } else {
                    ReadingAlignment.Clause clause = expectedClause(clauses, position);
                    ReadingAlignment.Link link = clause.links.stream().filter(value -> value.firstWord == position
                            && value.lastWord == position).findFirst().orElseThrow();
                    ReadingAlignment.WordMeaning member = clause.wordMeanings.get(position);
                    String actualBase = member == null ? link.baseMeaning : member.baseMeaning;
                    String actualContext = member == null ? link.gloss : member.contextMeaning;
                    String expectedBase = oracle.getString("base"), expectedContext = oracle.getString("context");
                    String expectedNote = oracle.getString("noteContains");
                    assertFalse("Independent base meaning is nonempty", expectedBase.isBlank());
                    assertFalse("Independent context meaning is nonempty", expectedContext.isBlank());
                    assertFalse("Independent note reason is nonempty", expectedNote.isBlank());
                    assertEquals(label + " exact independent base meaning", expectedBase, actualBase);
                    assertEquals(label + " exact independent context meaning", expectedContext, actualContext);
                    TextView gloss = (TextView) privateField(linked, "gloss");
                    assertTrue(label + " displays the exact context", gloss.getText().toString().endsWith("  ·  " + expectedContext));
                    TextView note = (TextView) privateField(linked, "note");
                    assertEquals(label + " displays the teaching note", TextView.VISIBLE, note.getVisibility());
                    assertTrue(label + " explains the independently read reason; actual=" + note.getText(),
                            note.getText().toString().contains(expectedNote));
                    JSONArray moreNotes = oracle.optJSONArray("noteContainsAll");
                    if (moreNotes != null) for (int n = 0; n < moreNotes.length(); n++) {
                        String excerpt = moreNotes.getString(n);
                        assertFalse("Each additional independent note expectation is nonempty", excerpt.isBlank());
                        assertTrue(label + " retains every additional note assertion: " + excerpt,
                                note.getText().toString().contains(excerpt));
                    }
                    if (oracle.has("clauseNoteContains")) {
                        String excerpt = oracle.getString("clauseNoteContains");
                        assertFalse("The independently read clause explanation is nonempty", excerpt.isBlank());
                        assertTrue(label + " retains the exact reviewed clause explanation", clause.note.contains(excerpt));
                        assertTrue(label + " visibly displays the reviewed clause explanation; actual=" + note.getText(),
                                note.getText().toString().contains(excerpt));
                    }
                    if (!expectedBase.equals(expectedContext)) assertTrue(label + " displays the distinct base meaning",
                            note.getText().toString().lines().anyMatch(value -> value.equals("आम अर्थ: " + expectedBase)));
                }
                checks++;
            }
            linked.clearSelection();
        }
        assertEquals("Every independent Arabic case runs at both widths and both selection states",
                cases.length() * 4, checks);
        System.out.printf("Fresh Para 18 %s: %d independent cases, %d exact Arabic checks at both widths and layouts%n",
                file, cases.length(), checks);
    }

    @Test public void productionTapsForEveryJuzNineteenWord() throws Exception {
        verifyTanzilJuz(19, 339, 2611, 8);
        verifyOpeningBismillah(26, 27);
        verifyContinuedHindiOpensArabic(26, 30, "Q:26:29:W:6",
                "तब भी मुझे क़ैद करोगे अगर", "मुझे", "क़ैद", "करोगे");
        verifyContinuedHindiOpensArabic(26, 58, "Q:26:57:W:2", "ठिकानों से भी", "से");
        verifyContinuedHindiOpensArabic(26, 134, "Q:26:133:W:2", "सोतों से भी", "से");
        verifyContinuedHindiOpensArabic(26, 148, "Q:26:147:W:1", "पेड़ों में", "में");
        verifyContinuedHindiOpensArabic(26, 219, "Q:26:218:W:2",
                "को भी देखता है", "देखता", "है");
    }

    @Test public void juzNineteenFreshRereadLiteralTargetsAtBothWidths() throws Exception {
        verifyParaNineteenFreshArabicFixtures("native-literal-cases.json");
    }

    @Test public void juzNineteenFreshRereadReverseTargetsAtBothWidths() throws Exception {
        assertEquals("All independently authored Para 19 reverse fixtures remain present", 121,
                reviewedCases(PARA_19_FRESH_REREAD, "native-reverse-cases.json").length());
        verifyReviewedReverseTargets(PARA_19_FRESH_REREAD, 19, 19, "native-reverse-cases.json");
    }

    @Test public void juzNineteenFreshRereadWordCardsAtBothWidths() throws Exception {
        verifyParaNineteenFreshArabicFixtures("native-card-cases.json");
    }

    @Test public void juzNineteenFreshRereadFullParagraphsAtBothWidths() throws Exception {
        JSONArray cases = reviewedCases(PARA_19_FRESH_REREAD, "native-text-cases.json");
        assertEquals("Every independently reviewed complete-paragraph correction is retained", 14, cases.length());
        Set<String> refs = new HashSet<>();
        Context context = contextWithAssets();
        EasyHindiStore store = new EasyHindiStore(context);
        assertTrue(store.available());
        Appearance theme = new Appearance();
        theme.reducedEffects = true;
        int checks = 0;
        for (int width : new int[] {360, 510}) for (int i = 0; i < cases.length(); i++) {
            JSONObject oracle = cases.getJSONObject(i);
            String ref = oracle.getString("ref"), expected = oracle.getString("text");
            assertFalse("The independent complete paragraph is nonempty", expected.isBlank());
            if (width == 360) assertTrue("Each complete paragraph has one independent expectation", refs.add(ref));
            String[] parts = ref.split(":");
            int surah = Integer.parseInt(parts[0]), number = Integer.parseInt(parts[1]);
            assertTrue("The complete paragraph belongs to Para 19", inTanzilJuzRange(19, 19, surah, number));
            assertTrue("These fourteen reviewed paragraphs have no prefatory opening", number > 1);
            Ayah ayah = ayah(surah, number);
            List<ContentStore.Word> words = words(ayah);
            List<ReadingAlignment.Clause> clauses = store.clauses(surah, number);
            assertEquals("Stored Hindi retains every independently read word and punctuation mark in " + ref,
                    expected, store.text(ayah.id));
            QuranText arabic = reader(ayah, words, (word, owner) -> fail("Unexpected paragraph fallback"), width);
            HindiSelectionProbe selection = new HindiSelectionProbe();
            LinkedAyahTranslation linked = LinkedAyahTranslation.create(context, arabic, words, clauses, List.of(),
                    theme, false, selection, details -> fail("Unexpected paragraph detail fallback"));
            assertNotNull(linked);
            TextView hindi = (TextView) privateField(linked, "translation");
            assertEquals("Collapsed paragraph retains exact independently read Hindi in " + ref,
                    expected, hindi.getText().toString());
            checks++;
            ContentStore.Word first = words.get(0), last = words.get(words.size() - 1);
            assertNotSame("Complete paragraph checks both beginning and ending words", first, last);
            for (ContentStore.Word word : List.of(first, last)) {
                linked.clearSelection();
                int callbacks = selection.totalCallbacks;
                tapArabicNoteFixture(ayah, word, arabic);
                assertEquals("Paragraph expansion follows a fresh Arabic gesture", callbacks + 1, selection.totalCallbacks);
                assertSame("The exact tapped boundary word opens the paragraph", word, privateField(linked, "selectedWord"));
                assertArabicUnderlinedWords(arabic, List.of(word));
                assertEquals("Word details retain only the tapped paragraph boundary", List.of(word), linked.detailsSelection().words);
                // Only the real clause separators change in expanded mode.
                // Do not trim or normalize away quotation marks or punctuation.
                assertEquals("Expanded clauses preserve the complete independent paragraph in " + ref,
                        expected, hindi.getText().toString().replace("\n\n", " "));
                checks++;
            }
            linked.clearSelection();
            assertEquals("Clearing returns the identical complete paragraph in " + ref,
                    expected, hindi.getText().toString());
        }
        assertEquals("Only the fourteen reviewed full paragraphs changed", Set.of(
                "25:38", "25:45", "25:58", "25:63", "25:68", "25:69", "26:51", "26:97",
                "26:101", "26:110", "26:215", "27:17", "27:19", "27:33"), refs);
        assertEquals("Every complete paragraph runs at both widths and three reader states", 84, checks);
        System.out.printf("Fresh Para 19 full paragraphs: %d independent cases, %d exact text checks at both widths and collapsed/expanded states%n",
                cases.length(), checks);
    }

    private void verifyParaNineteenFreshArabicFixtures(String file) throws Exception {
        // These expected strings and owners are authored during the independent
        // Arabic/Hindi reading. Never obtain an oracle from the rendered links.
        JSONArray cases = reviewedCases(PARA_19_FRESH_REREAD, file);
        assertEquals("All independently authored Para 19 Arabic fixtures remain present",
                file.equals("native-literal-cases.json") ? 110 : 114, cases.length());
        Context context = contextWithAssets();
        EasyHindiStore store = new EasyHindiStore(context);
        assertTrue(store.available());
        Appearance theme = new Appearance();
        theme.reducedEffects = true;
        int checks = 0;
        for (int width : new int[] {360, 510}) for (int i = 0; i < cases.length(); i++) {
            JSONObject oracle = cases.getJSONObject(i);
            String[] ref = oracle.getString("ref").split(":");
            int surah = Integer.parseInt(ref[0]), number = Integer.parseInt(ref[1]);
            assertTrue("Fresh Arabic fixture belongs to Para 19", inTanzilJuzRange(19, 19, surah, number));
            Ayah ayah = ayah(surah, number);
            List<ContentStore.Word> words = words(ayah);
            int position = oracle.getInt("word");
            ContentStore.Word word = words.stream().filter(value -> value.id.contains(":W:")
                    && value.position == position).findFirst().orElseThrow();
            List<ReadingAlignment.Clause> clauses = store.clauses(surah, number);
            List<ReadingAlignment.Clause> opening = number == 1 ? store.clauses(1, 1) : List.of();
            QuranText arabic = reader(ayah, words, (value, owner) -> fail("Unexpected Para 19 fallback " + value.id), width);
            HindiSelectionProbe selection = new HindiSelectionProbe();
            LinkedAyahTranslation linked = LinkedAyahTranslation.create(context, arabic, words,
                    clauses, opening, theme, false, selection,
                    details -> fail("Unexpected Para 19 details fallback"));
            assertNotNull(word.id, linked);
            for (boolean expandedStart : new boolean[] {false, true}) {
                linked.clearSelection();
                if (expandedStart) {
                    ContentStore.Word seed = words.get((words.indexOf(word) + 1) % words.size());
                    assertNotSame("Independent Para 19 expanded start uses another word", word, seed);
                    assertTrue("Independent Para 19 seed opens the reading clauses", linked.select(seed, true, false));
                }
                Layout layout = arabic.getLayout();
                int from = start(ayah, word), line = layout.getLineForOffset(from);
                RectF bounds = new RectF();
                assertTrue(new RoundedTextHighlight(context).boundsForLine(layout, from,
                        Math.min(end(ayah, word), layout.getLineVisibleEnd(line)), line, bounds));
                int callbacks = selection.totalCallbacks;
                assertTrue(word.id, tap(arabic, line, bounds.centerX()));
                String label = word.id + " at " + width + " expandedStart=" + expandedStart;
                assertEquals(label + " sends one fresh selection callback", callbacks + 1, selection.totalCallbacks);
                assertSame(label + " selects the independently specified Arabic word", word, privateField(linked, "selectedWord"));
                assertArabicUnderlinedWords(arabic, List.of(word));
                assertEquals(label + " opens details for one word only", List.of(word), linked.detailsSelection().words);
                if (oracle.has("pieces")) {
                    String hindi = ((TextView) privateField(linked, "translation")).getText().toString();
                    Set<Integer> expected = new HashSet<>();
                    JSONArray pieces = oracle.getJSONArray("pieces");
                    assertTrue("Complete independent Hindi selection is nonempty", pieces.length() > 0);
                    for (int p = 0; p < pieces.length(); p++) {
                        JSONObject piece = pieces.getJSONObject(p);
                        String anchor = piece.getString("anchor"), fragment = piece.getString("text");
                        int within = anchor.indexOf(fragment);
                        assertFalse("Independent Hindi fragment is nonempty", fragment.isBlank());
                        assertTrue("Independent Hindi fragment belongs to its anchor", within >= 0);
                        assertEquals("Independent Hindi fragment occurs once in its anchor", -1,
                                anchor.indexOf(fragment, within + 1));
                        Matcher match = Pattern.compile(readerLiteral(anchor.substring(0, within))
                                + "(" + readerLiteral(fragment) + ")"
                                + readerLiteral(anchor.substring(within + fragment.length()))).matcher(hindi);
                        assertTrue(label + " contains independent anchor " + anchor, match.find());
                        addMeaningCharacters(expected, hindi, match.start(1), match.end(1));
                        assertFalse(label + " has an unambiguous independent anchor " + anchor, match.find());
                    }
                    assertEquals(label + " selects all and only independently read Hindi characters; actual="
                            + selectedHindi(linked), expected, selectedHindiCharacters(linked));
                } else {
                    ReadingAlignment.Clause clause = expectedClause(clauses, position);
                    ReadingAlignment.Link link = clause.links.stream().filter(value -> value.firstWord == position
                            && value.lastWord == position).findFirst().orElseThrow();
                    ReadingAlignment.WordMeaning member = clause.wordMeanings.get(position);
                    String actualBase = member == null ? link.baseMeaning : member.baseMeaning;
                    String actualContext = member == null ? link.gloss : member.contextMeaning;
                    String expectedBase = oracle.getString("base"), expectedContext = oracle.getString("context");
                    String expectedNote = oracle.getString("noteContains");
                    assertFalse("Independent base meaning is nonempty", expectedBase.isBlank());
                    assertFalse("Independent context meaning is nonempty", expectedContext.isBlank());
                    assertFalse("Independent note reason is nonempty", expectedNote.isBlank());
                    assertEquals(label + " exact independent base meaning", expectedBase, actualBase);
                    assertEquals(label + " exact independent context meaning", expectedContext, actualContext);
                    TextView gloss = (TextView) privateField(linked, "gloss");
                    assertTrue(label + " displays the exact context", gloss.getText().toString().endsWith("  ·  " + expectedContext));
                    TextView note = (TextView) privateField(linked, "note");
                    assertEquals(label + " displays the teaching note", TextView.VISIBLE, note.getVisibility());
                    assertTrue(label + " explains the independently read reason; actual=" + note.getText(),
                            note.getText().toString().contains(expectedNote));
                    JSONArray moreNotes = oracle.optJSONArray("noteContainsAll");
                    if (moreNotes != null) for (int n = 0; n < moreNotes.length(); n++) {
                        String excerpt = moreNotes.getString(n);
                        assertFalse("Each additional independent note expectation is nonempty", excerpt.isBlank());
                        assertTrue(label + " retains every additional note assertion: " + excerpt,
                                note.getText().toString().contains(excerpt));
                    }
                    if (oracle.has("clauseNoteContains")) {
                        String excerpt = oracle.getString("clauseNoteContains");
                        assertFalse("The independently read clause explanation is nonempty", excerpt.isBlank());
                        assertTrue(label + " retains the exact reviewed clause explanation", clause.note.contains(excerpt));
                        assertTrue(label + " visibly displays the reviewed clause explanation; actual=" + note.getText(),
                                note.getText().toString().contains(excerpt));
                    }
                    if (!expectedBase.equals(expectedContext)) assertTrue(label + " displays the distinct base meaning",
                            note.getText().toString().lines().anyMatch(value -> value.equals("आम अर्थ: " + expectedBase)));
                }
                checks++;
            }
            linked.clearSelection();
        }
        assertEquals("Every independent Arabic case runs at both widths and both selection states",
                cases.length() * 4, checks);
        System.out.printf("Fresh Para 19 %s: %d independent cases, %d exact Arabic checks at both widths and layouts%n",
                file, cases.length(), checks);
    }

    @Test public void juzNineteenFreshRereadSuppliedVerbsNeverSelectNeighbors() throws Exception {
        JSONArray cases = reviewedCases(PARA_19_FRESH_REREAD, "native-neutral-cases.json");
        assertEquals("Exactly three independently reviewed supplied remembering verbs", 3, cases.length());
        Set<String> reviewedRefs = new HashSet<>();
        Context context = contextWithAssets();
        EasyHindiStore store = new EasyHindiStore(context);
        assertTrue(store.available());
        int checks = 0;
        for (int width : new int[] {360, 510}) for (int i = 0; i < cases.length(); i++) {
            JSONObject oracle = cases.getJSONObject(i);
            String[] ref = oracle.getString("ref").split(":");
            int surah = Integer.parseInt(ref[0]), number = Integer.parseInt(ref[1]);
            if (width == 360) assertTrue("Every reviewed neutral reference occurs once", reviewedRefs.add(oracle.getString("ref")));
            assertTrue("Exact supplied verb belongs to Para 19", inTanzilJuzRange(19, 19, surah, number));
            Ayah ayah = ayah(surah, number);
            List<ContentStore.Word> words = words(ayah);
            List<ReadingAlignment.Clause> clauses = store.clauses(surah, number);
            int exact = 0;
            for (ReadingAlignment.Clause clause : clauses) for (ReadingAlignment.Segment segment : clause.hindi) {
                if (!segment.text.strip().equals(oracle.getString("sourceFragment"))) continue;
                assertNull("Supplied verb has no invented local owner", segment.link);
                assertTrue("Supplied verb has no invented shared owner", segment.owners.isEmpty());
                assertNull("Supplied verb has no invented earlier-ayah source", segment.continuedFrom);
                assertTrue("Only the exact reviewed Para 19 fragment is neutral", isReviewedParaNineteenImpliedVerb(words, clause, segment));
                assertEquals("Supplied-verb clause begins at the reviewed Arabic word", oracle.getInt("startWord"),
                        clause.links.get(0).firstWord);
                assertEquals("Supplied-verb clause ends at the reviewed Arabic word", oracle.getInt("endWord"),
                        clause.links.get(clause.links.size() - 1).lastWord);
                assertTrue("Sentence note explains the understood verb", clause.note.contains(oracle.getString("noteContains")));
                exact++;
            }
            assertEquals("One exact independently specified neutral fragment", 1, exact);
            QuranText arabic = reader(ayah, words, (word, owner) -> fail("Unexpected neutral Para 19 fallback"), width);
            HindiSelectionProbe selection = new HindiSelectionProbe();
            LinkedAyahTranslation linked = LinkedAyahTranslation.create(context, arabic, words, clauses, List.of(),
                    new Appearance(), false, selection, details -> fail("A supplied verb cannot open details"));
            assertNotNull(linked);
            linked.setContinuationListener(target -> fail("A supplied verb cannot navigate to a different ayah"));
            TextView hindi = (TextView) privateField(linked, "translation");
            JSONArray seeds = oracle.getJSONArray("seedWords");
            assertEquals("Two independently specified neighbors exercise neutral gestures", 2, seeds.length());
            for (int state = 0; state < 5; state++) for (boolean hold : new boolean[] {false, true}) {
                Matcher tokens = Pattern.compile("[\\p{L}\\p{M}\\p{N}]+").matcher(oracle.getString("text"));
                while (tokens.find()) {
                    linked.clearSelection();
                    boolean initialHold = state > 2;
                    if (state != 0) {
                        int seedPosition = seeds.getInt((state - 1) % 2);
                        ContentStore.Word seed = words.stream().filter(word -> word.position == seedPosition
                                && word.id.contains(":W:")).findFirst().orElseThrow();
                        assertTrue(linked.select(seed, true, initialHold));
                        TextView note = (TextView) privateField(linked, "note");
                        assertEquals("The actual selected neighbor exposes the clause explanation", TextView.VISIBLE, note.getVisibility());
                        assertTrue("The displayed clause note explains why the remembering verb is neutral",
                                note.getText().toString().contains(oracle.getString("noteContains")));
                    }
                    // Selection opens the production clauses; clearing closes
                    // them. Verify both real layouts rather than force an
                    // expanded-but-unselected state the reader cannot show.
                    String expectedLayout = String.join(state == 0 ? " " : "\n\n", clauses.stream()
                            .map(clause -> String.join("", clause.hindi.stream().map(segment -> segment.text).toList()))
                            .toList());
                    assertEquals("Neutral gesture starts in the actual "
                            + (state == 0 ? "collapsed" : "expanded") + " reader layout",
                            expectedLayout, hindi.getText().toString());
                    Object previousWord = privateField(linked, "selectedWord");
                    Set<Integer> previousHindi = selectedHindiCharacters(linked);
                    Object previousStart = privateField(arabic, "linkedStart"), previousEnd = privateField(arabic, "linkedEnd");
                    int callbacks = selection.totalCallbacks;
                    touchHindiFragment(hindi, oracle.getString("anchor"), tokens.group(), hold, width);
                    String label = oracle.getString("ref") + " supplied " + tokens.group()
                            + " at " + width + " state=" + state + " hold=" + hold;
                    assertEquals(label + " sends no callback", callbacks, selection.totalCallbacks);
                    assertSame(label + " keeps the previous Arabic word", previousWord, privateField(linked, "selectedWord"));
                    assertEquals(label + " keeps the previous Hindi highlight", previousHindi, selectedHindiCharacters(linked));
                    assertEquals(label + " keeps the Arabic underline start", previousStart, privateField(arabic, "linkedStart"));
                    assertEquals(label + " keeps the Arabic underline end", previousEnd, privateField(arabic, "linkedEnd"));
                    assertEquals(label + " keeps details visibility", initialHold, detailsVisible(linked));
                    assertEquals(label + " keeps its collapsed or expanded clause layout",
                            expectedLayout, hindi.getText().toString());
                    checks++;
                }
            }
            linked.clearSelection();
        }
        assertEquals("Only the three exact Para 19 reminder clauses are exempt",
                Set.of("26:10", "27:7", "27:54"), reviewedRefs);
        assertEquals("Six supplied lexical runs, two widths, five states, and tap/hold", 120, checks);
        System.out.printf("Fresh Para 19 supplied verbs: %d exact fragments, %d no-op checks at both widths, clear/selected/held states%n",
                cases.length(), checks);
    }

    @Test public void productionTapsForEveryJuzTwentyWord() throws Exception {
        verifyTanzilJuz(20, 171, 2554, 8);
        verifyNeutralHindiTouches(new int[][] {{29, 36, 36}, {29, 38, 39}}, "Para 20");
    }

    @Test public void juzTwentyFreshRereadLiteralTargetsAtBothWidths() throws Exception {
        verifyParaTwentyFreshArabicFixtures("native-literal-cases.json");
    }

    @Test public void juzTwentyFreshRereadReverseTargetsAtBothWidths() throws Exception {
        verifyReviewedReverseTargets(PARA_20_FRESH_REREAD, 20, 20, "native-reverse-cases.json");
    }

    @Test public void juzTwentyFreshRereadWordCardsAtBothWidths() throws Exception {
        verifyParaTwentyFreshArabicFixtures("native-card-cases.json");
    }

    @Test public void juzTwentyFreshRereadOpeningWordsAtBothWidths() throws Exception {
        verifyOpeningBismillah(28, 29);
    }

    private void verifyParaTwentyFreshArabicFixtures(String file) throws Exception {
        // These expected strings and owners are authored during the independent
        // Arabic/Hindi reading. Never obtain an oracle from the rendered links.
        JSONArray cases = reviewedCases(PARA_20_FRESH_REREAD, file);
        assertTrue("Fresh Para 20 independent Arabic fixtures are present", cases.length() > 0);
        Context context = contextWithAssets();
        EasyHindiStore store = new EasyHindiStore(context);
        assertTrue(store.available());
        Appearance theme = new Appearance();
        theme.reducedEffects = true;
        int checks = 0;
        for (int width : new int[] {360, 510}) for (int i = 0; i < cases.length(); i++) {
            JSONObject oracle = cases.getJSONObject(i);
            String[] ref = oracle.getString("ref").split(":");
            int surah = Integer.parseInt(ref[0]), number = Integer.parseInt(ref[1]);
            assertTrue("Fresh Arabic fixture belongs to Para 20", inTanzilJuzRange(20, 20, surah, number));
            Ayah ayah = ayah(surah, number);
            List<ContentStore.Word> words = words(ayah);
            int position = oracle.getInt("word");
            ContentStore.Word word = words.stream().filter(value -> value.id.contains(":W:")
                    && value.position == position).findFirst().orElseThrow();
            List<ReadingAlignment.Clause> clauses = store.clauses(surah, number);
            List<ReadingAlignment.Clause> opening = number == 1 ? store.clauses(1, 1) : List.of();
            QuranText arabic = reader(ayah, words, (value, owner) -> fail("Unexpected Para 20 fallback " + value.id), width);
            HindiSelectionProbe selection = new HindiSelectionProbe();
            LinkedAyahTranslation linked = LinkedAyahTranslation.create(context, arabic, words,
                    clauses, opening, theme, false, selection,
                    details -> fail("Unexpected Para 20 details fallback"));
            assertNotNull(word.id, linked);
            for (boolean expandedStart : new boolean[] {false, true}) {
                linked.clearSelection();
                if (expandedStart) {
                    ContentStore.Word seed = words.get((words.indexOf(word) + 1) % words.size());
                    assertNotSame("Independent Para 20 expanded start uses another word", word, seed);
                    assertTrue("Independent Para 20 seed opens the reading clauses", linked.select(seed, true, false));
                }
                Layout layout = arabic.getLayout();
                int from = start(ayah, word), line = layout.getLineForOffset(from);
                RectF bounds = new RectF();
                assertTrue(new RoundedTextHighlight(context).boundsForLine(layout, from,
                        Math.min(end(ayah, word), layout.getLineVisibleEnd(line)), line, bounds));
                int callbacks = selection.totalCallbacks;
                assertTrue(word.id, tap(arabic, line, bounds.centerX()));
                String label = word.id + " at " + width + " expandedStart=" + expandedStart;
                assertEquals(label + " sends one fresh selection callback", callbacks + 1, selection.totalCallbacks);
                assertSame(label + " selects the independently specified Arabic word", word, privateField(linked, "selectedWord"));
                assertArabicUnderlinedWords(arabic, List.of(word));
                assertEquals(label + " opens details for one word only", List.of(word), linked.detailsSelection().words);
                if (oracle.has("pieces")) {
                    String hindi = ((TextView) privateField(linked, "translation")).getText().toString();
                    Set<Integer> expected = new HashSet<>();
                    JSONArray pieces = oracle.getJSONArray("pieces");
                    assertTrue("Complete independent Hindi selection is nonempty", pieces.length() > 0);
                    for (int p = 0; p < pieces.length(); p++) {
                        JSONObject piece = pieces.getJSONObject(p);
                        String anchor = piece.getString("anchor"), fragment = piece.getString("text");
                        int within = anchor.indexOf(fragment);
                        assertFalse("Independent Hindi fragment is nonempty", fragment.isBlank());
                        assertTrue("Independent Hindi fragment belongs to its anchor", within >= 0);
                        assertEquals("Independent Hindi fragment occurs once in its anchor", -1,
                                anchor.indexOf(fragment, within + 1));
                        Matcher match = Pattern.compile(readerLiteral(anchor.substring(0, within))
                                + "(" + readerLiteral(fragment) + ")"
                                + readerLiteral(anchor.substring(within + fragment.length()))).matcher(hindi);
                        assertTrue(label + " contains independent anchor " + anchor, match.find());
                        addMeaningCharacters(expected, hindi, match.start(1), match.end(1));
                        assertFalse(label + " has an unambiguous independent anchor " + anchor, match.find());
                    }
                    assertEquals(label + " selects all and only independently read Hindi characters; actual="
                            + selectedHindi(linked), expected, selectedHindiCharacters(linked));
                } else {
                    ReadingAlignment.Clause clause = expectedClause(clauses, position);
                    ReadingAlignment.Link link = clause.links.stream().filter(value -> value.firstWord == position
                            && value.lastWord == position).findFirst().orElseThrow();
                    ReadingAlignment.WordMeaning member = clause.wordMeanings.get(position);
                    String actualBase = member == null ? link.baseMeaning : member.baseMeaning;
                    String actualContext = member == null ? link.gloss : member.contextMeaning;
                    String expectedBase = oracle.getString("base"), expectedContext = oracle.getString("context");
                    String expectedNote = oracle.getString("noteContains");
                    assertFalse("Independent base meaning is nonempty", expectedBase.isBlank());
                    assertFalse("Independent context meaning is nonempty", expectedContext.isBlank());
                    assertFalse("Independent note reason is nonempty", expectedNote.isBlank());
                    assertEquals(label + " exact independent base meaning", expectedBase, actualBase);
                    assertEquals(label + " exact independent context meaning", expectedContext, actualContext);
                    TextView gloss = (TextView) privateField(linked, "gloss");
                    assertTrue(label + " displays the exact context", gloss.getText().toString().endsWith("  ·  " + expectedContext));
                    TextView note = (TextView) privateField(linked, "note");
                    assertEquals(label + " displays the teaching note", TextView.VISIBLE, note.getVisibility());
                    assertTrue(label + " explains the independently read reason; actual=" + note.getText(),
                            note.getText().toString().contains(expectedNote));
                    if (!expectedBase.equals(expectedContext)) assertTrue(label + " displays the distinct base meaning",
                            note.getText().toString().lines().anyMatch(value -> value.equals("आम अर्थ: " + expectedBase)));
                }
                checks++;
            }
            linked.clearSelection();
        }
        assertEquals("Every independent Arabic case runs at both widths and both selection states",
                cases.length() * 4, checks);
        System.out.printf("Fresh Para 20 %s: %d independent cases, %d exact Arabic checks at both widths and layouts%n",
                file, cases.length(), checks);
    }

    @Test public void juzTwentyFreshRereadSuppliedVerbsNeverSelectNeighbors() throws Exception {
        JSONArray cases = reviewedCases(PARA_20_FRESH_REREAD, "native-neutral-cases.json");
        assertEquals("Eight supplied reminders and three retained supplied verbs", 11, cases.length());
        Context context = contextWithAssets();
        EasyHindiStore store = new EasyHindiStore(context);
        assertTrue(store.available());
        int checks = 0;
        for (int width : new int[] {360, 510}) for (int i = 0; i < cases.length(); i++) {
            JSONObject oracle = cases.getJSONObject(i);
            String[] ref = oracle.getString("ref").split(":");
            int surah = Integer.parseInt(ref[0]), number = Integer.parseInt(ref[1]);
            assertTrue("Exact supplied verb belongs to Para 20", inTanzilJuzRange(20, 20, surah, number));
            Ayah ayah = ayah(surah, number);
            List<ContentStore.Word> words = words(ayah);
            List<ReadingAlignment.Clause> clauses = store.clauses(surah, number);
            int exact = 0;
            for (ReadingAlignment.Clause clause : clauses) for (ReadingAlignment.Segment segment : clause.hindi) {
                if (!segment.text.strip().equals(oracle.getString("sourceFragment"))) continue;
                assertNull("Supplied verb has no invented local owner", segment.link);
                assertTrue("Supplied verb has no invented shared owner", segment.owners.isEmpty());
                assertNull("Supplied verb has no invented earlier-ayah source", segment.continuedFrom);
                assertTrue("Only the exact reviewed Para 20 fragment is neutral", isReviewedParaTwentyImpliedVerb(words, clause, segment));
                assertEquals("Supplied-verb clause begins at the reviewed Arabic word", oracle.getInt("startWord"),
                        clause.links.get(0).firstWord);
                assertEquals("Supplied-verb clause ends at the reviewed Arabic word", oracle.getInt("endWord"),
                        clause.links.get(clause.links.size() - 1).lastWord);
                assertTrue("Sentence note explains the understood verb", clause.note.contains(oracle.getString("noteContains")));
                exact++;
            }
            assertEquals("One exact independently specified neutral fragment", 1, exact);
            QuranText arabic = reader(ayah, words, (word, owner) -> fail("Unexpected neutral Para 20 fallback"), width);
            HindiSelectionProbe selection = new HindiSelectionProbe();
            LinkedAyahTranslation linked = LinkedAyahTranslation.create(context, arabic, words, clauses, List.of(),
                    new Appearance(), false, selection, details -> fail("A supplied verb cannot open details"));
            assertNotNull(linked);
            linked.setContinuationListener(target -> fail("A supplied verb cannot navigate to a different ayah"));
            TextView hindi = (TextView) privateField(linked, "translation");
            JSONArray seeds = oracle.getJSONArray("seedWords");
            assertEquals("Two independently specified neighbors exercise neutral gestures", 2, seeds.length());
            for (int state = 0; state < 5; state++) for (boolean hold : new boolean[] {false, true}) {
                Matcher tokens = Pattern.compile("[\\p{L}\\p{M}\\p{N}]+").matcher(oracle.getString("text"));
                while (tokens.find()) {
                    linked.clearSelection();
                    boolean initialHold = state > 2;
                    if (state != 0) {
                        int seedPosition = seeds.getInt((state - 1) % 2);
                        ContentStore.Word seed = words.stream().filter(word -> word.position == seedPosition
                                && word.id.contains(":W:")).findFirst().orElseThrow();
                        assertTrue(linked.select(seed, true, initialHold));
                    }
                    // Selection opens the production clauses; clearing closes
                    // them. Verify both real layouts rather than force an
                    // expanded-but-unselected state the reader cannot show.
                    String expectedLayout = String.join(state == 0 ? " " : "\n\n", clauses.stream()
                            .map(clause -> String.join("", clause.hindi.stream().map(segment -> segment.text).toList()))
                            .toList());
                    assertEquals("Neutral gesture starts in the actual "
                            + (state == 0 ? "collapsed" : "expanded") + " reader layout",
                            expectedLayout, hindi.getText().toString());
                    Object previousWord = privateField(linked, "selectedWord");
                    Set<Integer> previousHindi = selectedHindiCharacters(linked);
                    Object previousStart = privateField(arabic, "linkedStart"), previousEnd = privateField(arabic, "linkedEnd");
                    int callbacks = selection.totalCallbacks;
                    touchHindiFragment(hindi, oracle.getString("anchor"), tokens.group(), hold, width);
                    String label = oracle.getString("ref") + " supplied " + tokens.group()
                            + " at " + width + " state=" + state + " hold=" + hold;
                    assertEquals(label + " sends no callback", callbacks, selection.totalCallbacks);
                    assertSame(label + " keeps the previous Arabic word", previousWord, privateField(linked, "selectedWord"));
                    assertEquals(label + " keeps the previous Hindi highlight", previousHindi, selectedHindiCharacters(linked));
                    assertEquals(label + " keeps the Arabic underline start", previousStart, privateField(arabic, "linkedStart"));
                    assertEquals(label + " keeps the Arabic underline end", previousEnd, privateField(arabic, "linkedEnd"));
                    assertEquals(label + " keeps details visibility", initialHold, detailsVisible(linked));
                    assertEquals(label + " keeps its collapsed or expanded clause layout",
                            expectedLayout, hindi.getText().toString());
                    checks++;
                }
            }
            linked.clearSelection();
        }
        assertEquals("21 supplied lexical runs, two widths, five states, and tap/hold", 420, checks);
        System.out.printf("Fresh Para 20 supplied verbs: %d exact fragments, %d no-op checks at both widths, clear/selected/held states%n",
                cases.length(), checks);
    }

    private void verifyTanzilJuz(int juz, int ayahs, int bodyWords, int openingWords) throws Exception {
        // Use the app's own boundary table, then stream just this para's canonical rows.
        String metadata = Files.readString(REPO.resolve("source-vault/tanzil/quran-data.js"));
        Matcher table = Pattern.compile("QuranData\\.Juz\\s*=\\s*\\[(.*?)\\];", Pattern.DOTALL).matcher(metadata);
        assertTrue("Tanzil Juz table is present", table.find());
        Matcher start = Pattern.compile("\\[(\\d+),\\s*(\\d+)\\]").matcher(table.group(1));
        List<int[]> starts = new ArrayList<>();
        while (start.find()) starts.add(new int[] {Integer.parseInt(start.group(1)), Integer.parseInt(start.group(2))});
        assertEquals("Thirty para starts and the end sentinel", 31, starts.size());
        int[] first = starts.get(juz - 1), after = starts.get(juz);
        int lastSurah = 0, lastAyah = 0, actualAyahs = 0, actualBody = 0, actualOpening = 0;
        try (var source = Files.lines(REPO.resolve("source-vault/tanzil/quran-uthmani.txt"))) {
            for (String line : (Iterable<String>) source::iterator) {
                if (!line.matches("^\\d+\\|\\d+\\|.*")) continue;
                String[] parts = line.split("\\|", 3);
                int surah = Integer.parseInt(parts[0]), number = Integer.parseInt(parts[1]);
                if (surah < first[0] || surah == first[0] && number < first[1]) continue;
                if (surah > after[0] || surah == after[0] && number >= after[1]) break;
                if (actualAyahs == 0) {
                    assertEquals("First surah in para " + juz, first[0], surah);
                    assertEquals("First ayah in para " + juz, first[1], number);
                }
                actualAyahs++;
                for (ContentStore.Word word : words(new Ayah(surah, number, parts[2], "", actualAyahs - 1))) {
                    if (word.id.contains(":B:")) actualOpening++; else actualBody++;
                }
                lastSurah = surah;
                lastAyah = number;
            }
        }
        assertEquals("Canonical ayahs in para " + juz, ayahs, actualAyahs);
        assertEquals("Canonical body words in para " + juz, bodyWords, actualBody);
        assertEquals("Prefatory Bismillah words in para " + juz, openingWords, actualOpening);
        for (int width : new int[] {360, 510}) {
            System.out.printf("Starting para %d at %d px: %d:%d through %d:%d%n", juz, width,
                    first[0], first[1], lastSurah, lastAyah);
            verifyTraversal(first[0], first[1], lastSurah, lastAyah, ayahs, bodyWords, openingWords, width, true);
        }
    }

    @Test public void juzSeventeenToTwentyTouchScopePreservesReviewedNeighboringParas() throws Exception {
        for (int width : new int[] {360, 510}) {
            for (int[] ref : new int[][] {{20, 135, 1}, {21, 1, 1}, {22, 78, 1}, {23, 1, 1},
                    {25, 20, 1}, {25, 21, 1}, {27, 55, 1}, {27, 56, 1}, {29, 45, 1},
                    {29, 46, 1}, {29, 69, 1}, {30, 1, 1}, {31, 1, 1}, {32, 30, 1}, {33, 1, 1},
                    {36, 27, 1}, {36, 28, 1}}) {
                Ayah ayah = ayah(ref[0], ref[1]);
                QuranText view = reader(ayah, words(ayah), (word, owner) -> {}, width);
                assertEquals("Reviewed Hindi touch scope " + ayah.id + " at " + width,
                        ref[2] == 1, view.useHindiWordTouches);
            }
        }
    }

    private static String meaningCharacters(String text) {
        StringBuilder result = new StringBuilder();
        for (int offset = 0; offset < text.length();) {
            int point = text.codePointAt(offset);
            int type = Character.getType(point);
            if (Character.isLetterOrDigit(point) || type == Character.NON_SPACING_MARK
                    || type == Character.COMBINING_SPACING_MARK || type == Character.ENCLOSING_MARK)
                result.appendCodePoint(point);
            offset += Character.charCount(point);
        }
        return result.toString();
    }

    private static final class HindiSelectionProbe implements LinkedAyahTranslation.Selection {
        int callbacks;
        int totalCallbacks;
        ContentStore.Word lastWord;
        boolean lastHold;

        @Override public void choose(LinkedAyahTranslation owner, ContentStore.Word word,
                boolean fromArabic, boolean hold) {
            totalCallbacks++;
            if (!fromArabic) {
                callbacks++;
                lastWord = word;
                lastHold = hold;
            }
            owner.select(word, fromArabic, hold);
        }

        void assertGesture(int before, ContentStore.Word expected, boolean hold, String context) {
            assertEquals(context + ": one fresh Hindi selection callback", before + 1, callbacks);
            assertSame(context + ": expected " + expected.id + ", selected "
                    + (lastWord == null ? "nothing" : lastWord.id), expected, lastWord);
            assertEquals(context + ": callback preserved tap/hold identity", hold, lastHold);
        }
    }

    @Test public void juzSeventeenToTwentyIndependentMeaningsAndHindiHolds() throws Exception {
        // These literal expectations are authored by the Arabic/Hindi reviewer, never
        // exported from the link arrays whose correctness this test must establish.
        Path casesPath = REPO.resolve("docs/easy-hindi-reviews/juz-17-20-literal-cases.json");
        JSONArray cases = reviewedParaSeventeenHistoricalCases(casesPath);
        assertTrue("Independent para 17–20 examples are present", cases.length() > 0);
        Context context = contextWithAssets();
        EasyHindiStore store = new EasyHindiStore(context);
        assertTrue(store.available());
        Appearance theme = new Appearance();
        theme.reducedEffects = true;
        int[] perJuz = new int[4];
        for (int width : new int[] {360, 510}) {
            int reverseChecks = 0, explicitReverseChecks = 0;
            for (int index = 0; index < cases.length(); index++) {
                JSONObject oracle = cases.getJSONObject(index);
                String[] reference = oracle.getString("ref").split(":");
                assertEquals("Independent case has a surah:ayah reference", 2, reference.length);
                int surah = Integer.parseInt(reference[0]), number = Integer.parseInt(reference[1]);
                assertTrue("Independent case is in the reviewed paras", surah >= 21
                        && (surah < 29 || surah == 29 && number <= 45));
                int juz = surah < 23 ? 17 : surah < 25 || surah == 25 && number < 21 ? 18
                        : surah < 27 || surah == 27 && number < 56 ? 19 : 20;
                if (width == 360) perJuz[juz - 17]++;
                Ayah ayah = ayah(surah, number);
                List<ContentStore.Word> words = words(ayah);
                int position = oracle.getInt("word");
                ContentStore.Word word = words.stream().filter(w -> w.position == position
                        && w.id.contains(":W:")).findFirst().orElseThrow();
                List<ReadingAlignment.Clause> clauses = store.clauses(surah, number);
                ReadingAlignment.Clause clause = expectedClause(clauses, position);
                ReadingAlignment.Link link = clause.links.stream().filter(value -> value.firstWord <= position
                        && value.lastWord >= position).findFirst().orElseThrow();
                QuranText arabic = reader(ayah, words, (w, owner) -> fail("Unexpected fallback " + w.id), width);
                HindiSelectionProbe hindiSelection = new HindiSelectionProbe();
                LinkedAyahTranslation linked = LinkedAyahTranslation.create(context, arabic, words, clauses,
                        number == 1 && (surah == 26 || surah == 27 || surah == 28 || surah == 29)
                                ? store.clauses(1, 1) : List.of(),
                        theme, false, hindiSelection,
                        w -> fail("Unexpected details " + w.words.get(0).id));
                assertNotNull(word.id, linked);
                Layout layout = arabic.getLayout();
                int from = start(ayah, word), line = layout.getLineForOffset(from);
                int to = Math.min(end(ayah, word), layout.getLineVisibleEnd(line));
                RectF bounds = new RectF();
                assertTrue(new RoundedTextHighlight(context).boundsForLine(layout, from, to, line, bounds));
                assertTrue("Independent Arabic touch " + word.id, tap(arabic, line, bounds.centerX()));
                assertSame(word.id, word, privateField(linked, "selectedWord"));
                String expectedHindi = meaningCharacters(oracle.getString("hindi"));
                assertFalse("Independent Hindi expectation is nonempty " + word.id, expectedHindi.isEmpty());
                assertEquals("Independent Hindi selection " + word.id + " at " + width + " px",
                        expectedHindi, meaningCharacters(String.join(" ", selectedHindi(linked))));
                TextView note = (TextView) privateField(linked, "note");
                assertEquals(word.id, TextView.VISIBLE, note.getVisibility());
                if (oracle.has("base")) {
                    ReadingAlignment.WordMeaning specific = clause.wordMeanings.get(position);
                    String actualBase = specific == null ? link.baseMeaning : specific.baseMeaning;
                    assertEquals("Independent base meaning " + word.id, oracle.getString("base"), actualBase);
                    TextView gloss = (TextView) privateField(linked, "gloss");
                    assertTrue("Independent base is visible " + word.id,
                            note.getText().toString().contains(actualBase) || gloss.getText().toString().contains(actualBase));
                }
                JSONArray requiredNotes = oracle.optJSONArray("noteContains");
                if (requiredNotes != null) for (int n = 0; n < requiredNotes.length(); n++) {
                    String expected = requiredNotes.getString(n);
                    assertFalse("Independent note expectation is nonempty", expected.isBlank());
                    assertTrue("Independent note " + word.id + ": " + expected,
                            note.getText().toString().contains(expected));
                }
                linked.clearSelection();
                for (boolean expanded : new boolean[] {false, true}) {
                    for (boolean hold : new boolean[] {false, true}) {
                        reverseChecks += verifyOracleReverseTouches(linked, clauses, words, link,
                                width, expanded, hold, hindiSelection);
                    }
                }
                JSONArray reverse = oracle.optJSONArray("reverse");
                if (reverse != null) {
                    assertTrue("Explicit reverse examples must not be empty", reverse.length() > 0);
                    for (int r = 0; r < reverse.length(); r++) {
                        for (boolean expanded : new boolean[] {false, true}) {
                            for (boolean hold : new boolean[] {false, true}) {
                                explicitReverseChecks += verifyExplicitReverseTouches(linked, words,
                                        reverse.getJSONObject(r), width, expanded, hold, hindiSelection);
                            }
                        }
                    }
                }
            }
            System.out.printf("Independent para 17–20 literals at %d px: %d Arabic selections, %d Hindi tap/hold checks in both layouts%n",
                    width, cases.length(), reverseChecks);
            System.out.printf("Independently specified Hindi-to-Arabic targets at %d px: %d tap/hold checks in both layouts%n",
                    width, explicitReverseChecks);
        }
        for (int index = 0; index < perJuz.length; index++)
            assertTrue("Independent semantic cases cover para " + (index + 17), perJuz[index] > 0);
    }

    private static int verifyExplicitReverseTouches(LinkedAyahTranslation linked, List<ContentStore.Word> words,
            JSONObject oracle, int width, boolean expanded, boolean hold,
            HindiSelectionProbe hindiSelection) throws Exception {
        return verifyExplicitReverseTouches(linked, words, oracle, width, expanded, hold, hindiSelection,
                oracle.has("expectedWords"));
    }

    private static int verifyExplicitReverseTouches(LinkedAyahTranslation linked, List<ContentStore.Word> words,
            JSONObject oracle, int width, boolean expanded, boolean hold,
            HindiSelectionProbe hindiSelection, boolean requireExactArabicWords) throws Exception {
        // Expected identity is authored in the fixture. Do not infer it from the
        // rendered span, its primary owner, a phrase group or the forward oracle.
        int expectedPosition = oracle.getInt("word");
        ContentStore.Word expected = words.stream().filter(word -> word.position == expectedPosition
                && word.id.contains(":W:")).findFirst().orElseThrow();
        int expectedSurah = Integer.parseInt(expected.id.split(":")[1]);
        int expectedAyah = Integer.parseInt(expected.id.split(":")[2]);
        boolean paraTwo = requireExactArabicWords && expectedSurah == 2
                && expectedAyah >= 142 && expectedAyah <= 252;
        boolean paraFour = requireExactArabicWords && (expectedSurah == 3 && expectedAyah >= 93
                || expectedSurah == 4 && expectedAyah <= 23);
        boolean paraSix = requireExactArabicWords && (expectedSurah == 4 && expectedAyah >= 148
                || expectedSurah == 5 && expectedAyah <= 81);
        boolean paraSeven = expectedSurah == 5 && expectedAyah >= 82
                || expectedSurah == 6 && expectedAyah <= 110;
        boolean paraEight = requireExactArabicWords && (expectedSurah == 6 && expectedAyah >= 111
                || expectedSurah == 7 && expectedAyah <= 87);
        boolean paraEleven = requireExactArabicWords && (expectedSurah == 9 && expectedAyah >= 93
                || expectedSurah == 10 || expectedSurah == 11 && expectedAyah <= 5);
        boolean paraFourteen = expectedSurah == 15 || expectedSurah == 16;
        boolean paraFifteen = expectedSurah == 17 || expectedSurah == 18 && expectedAyah <= 74;
        boolean paraSixteen = expectedSurah == 18 && expectedAyah >= 75
                || expectedSurah == 19 || expectedSurah == 20;
        boolean paraSeventeen = expectedSurah == 21 || expectedSurah == 22;
        boolean paraTwentyOne = expectedSurah == 29 && expectedAyah >= 46
                || expectedSurah >= 30 && expectedSurah <= 32
                || expectedSurah == 33 && expectedAyah <= 30;
        boolean paraTwentyNine = expectedSurah >= 67 && expectedSurah <= 77;
        boolean paraEighteen = expectedSurah == 23 || expectedSurah == 24
                || expectedSurah == 25 && expectedAyah <= 20;
        boolean paraNineteen = expectedSurah == 25 && expectedAyah >= 21 || expectedSurah == 26
                || expectedSurah == 27 && expectedAyah <= 55;
        boolean paraTwenty = expectedSurah == 27 && expectedAyah >= 56 || expectedSurah == 28
                || expectedSurah == 29 && expectedAyah <= 45;
        List<ContentStore.Word> expectedArabic = List.of(expected);
        if (paraTwo && oracle.has("expectedWords")) {
            JSONArray positions = oracle.getJSONArray("expectedWords");
            boolean reviewedPhrase = expectedAyah == 177 && (expectedPosition == 23 || expectedPosition == 27);
            assertEquals("Only the two retained Para 2 kinship/traveller idioms have plural reverse targets",
                    reviewedPhrase ? 2 : 1, positions.length());
            assertEquals("Fresh Para 2 target keeps its independently authored primary", expectedPosition, positions.getInt(0));
            if (reviewedPhrase) {
                assertEquals("The Para 2 idiom includes only its exact second member",
                        expectedPosition + 1, positions.getInt(1));
                ContentStore.Word second = words.stream().filter(word -> word.position == expectedPosition + 1
                        && word.id.contains(":W:")).findFirst().orElseThrow();
                expectedArabic = List.of(expected, second);
            }
        } else if (paraFour) {
            JSONArray positions = oracle.getJSONArray("expectedWords");
            assertTrue("Every fresh Para 4 reverse expectation has an explicit Arabic target", positions.length() > 0);
            assertEquals("The expected phrase starts at the independently read primary", expectedPosition, positions.getInt(0));
            List<ContentStore.Word> targets = new ArrayList<>();
            Set<Integer> seenPositions = new HashSet<>();
            for (int p = 0; p < positions.length(); p++) {
                int position = positions.getInt(p);
                assertTrue("A reviewed reverse target cannot repeat a word", seenPositions.add(position));
                targets.add(words.stream().filter(word -> word.position == position && word.id.contains(":W:"))
                        .findFirst().orElseThrow());
            }
            expectedArabic = targets;
        } else if (paraSix) {
            JSONArray positions = oracle.getJSONArray("expectedWords");
            assertTrue("Fresh Para 6 reverse identity has an independent target", positions.length() > 0);
            assertEquals("The independent Para 6 primary starts the exact target", expectedPosition, positions.getInt(0));
            List<ContentStore.Word> authored = new ArrayList<>();
            Set<Integer> unique = new HashSet<>();
            for (int i = 0; i < positions.length(); i++) {
                int position = positions.getInt(i);
                assertTrue("Each independent Arabic target appears once", unique.add(position));
                if (i > 0) assertEquals("A genuine Para 6 phrase includes only adjacent members",
                        positions.getInt(i - 1) + 1, position);
                authored.add(words.stream().filter(value -> value.id.contains(":W:")
                        && value.position == position).findFirst().orElseThrow());
            }
            expectedArabic = List.copyOf(authored);
        } else if (paraEight) {
            JSONArray positions = oracle.getJSONArray("expectedWords");
            boolean reviewedPhrase = expectedSurah == 7 && expectedAyah == 4 && expectedPosition == 1
                    || expectedSurah == 7 && expectedAyah == 57 && expectedPosition == 6;
            assertEquals("Only two independently read Para 8 idioms have plural reverse targets",
                    reviewedPhrase ? 2 : 1, positions.length());
            assertEquals("The Para 8 target keeps its independently authored primary", expectedPosition, positions.getInt(0));
            if (reviewedPhrase) {
                assertEquals("The Para 8 idiom includes only its exact second member",
                        expectedPosition + 1, positions.getInt(1));
                ContentStore.Word second = words.stream().filter(word -> word.position == expectedPosition + 1
                        && word.id.contains(":W:")).findFirst().orElseThrow();
                expectedArabic = List.of(expected, second);
            }
        } else if (paraEleven) {
            boolean reviewedPhrase = expectedSurah == 10 && expectedAyah == 37 && expectedPosition == 13
                    || expectedSurah == 11 && expectedAyah == 3 && expectedPosition == 8;
            if (reviewedPhrase) {
                JSONArray positions = oracle.getJSONArray("expectedWords");
                assertEquals("Each reviewed Para 11 phrase has exactly two members", 2, positions.length());
                assertEquals("The Para 11 phrase retains its independently authored primary", expectedPosition, positions.getInt(0));
                assertEquals("The Para 11 phrase includes only its exact second word", expectedPosition + 1, positions.getInt(1));
                ContentStore.Word second = words.stream().filter(word -> word.position == expectedPosition + 1
                        && word.id.contains(":W:")).findFirst().orElseThrow();
                expectedArabic = List.of(expected, second);
            } else if (oracle.has("expectedWords")) {
                JSONArray positions = oracle.getJSONArray("expectedWords");
                assertEquals("Every other fresh Para 11 reverse target is exactly one word", 1, positions.length());
                assertEquals(expectedPosition, positions.getInt(0));
            }
        } else if (paraFifteen && oracle.has("expectedWords")) {
            JSONArray positions = oracle.getJSONArray("expectedWords");
            assertEquals("Each retained Para 15 phrase has exactly two independently reviewed members", 2, positions.length());
            assertEquals("The phrase keeps its independently specified primary", expectedPosition, positions.getInt(0));
            assertEquals("The phrase includes its next word and no additional neighbor", expectedPosition + 1, positions.getInt(1));
            int secondPosition = positions.getInt(1);
            ContentStore.Word second = words.stream().filter(word -> word.position == secondPosition
                    && word.id.contains(":W:")).findFirst().orElseThrow();
            expectedArabic = List.of(expected, second);
        } else if (requireExactArabicWords && expectedSurah == 22 && expectedAyah == 11 && expectedPosition == 16) {
            JSONArray positions = oracle.getJSONArray("expectedWords");
            assertEquals("The reviewed turning-back idiom has exactly three words", List.of(16, 17, 18),
                    List.of(positions.getInt(0), positions.getInt(1), positions.getInt(2)));
            assertEquals("The idiom cannot swallow a neighboring conditional", 3, positions.length());
            expectedArabic = words.stream().filter(word -> word.id.contains(":W:")
                    && word.position >= 16 && word.position <= 18).toList();
        } else if (paraTwentyOne && expectedSurah == 30 && expectedAyah == 38
                && (expectedPosition == 2 || expectedPosition == 6)) {
            // Dhu al-qurba and ibn al-sabil are genuine two-word idioms.
            // Their complete Arabic target is independently stated in each
            // Hindi reverse fixture, while each member keeps its own card.
            JSONArray positions = oracle.getJSONArray("expectedWords");
            assertEquals("Only the two exact Para 21 idioms have plural reverse targets", 2, positions.length());
            assertEquals("The idiom retains its independently specified primary word", expectedPosition, positions.getInt(0));
            assertEquals("The idiom includes exactly its second Arabic member", expectedPosition + 1, positions.getInt(1));
            ContentStore.Word second = words.stream().filter(word -> word.position == expectedPosition + 1
                    && word.id.contains(":W:")).findFirst().orElseThrow();
            expectedArabic = List.of(expected, second);
        } else if (paraTwentyOne && oracle.has("expectedWords")) {
            JSONArray positions = oracle.getJSONArray("expectedWords");
            assertEquals("Every other reviewed Para 21 reverse target is one Arabic word", 1, positions.length());
            assertEquals(expectedPosition, positions.getInt(0));
        }
        String anchor = oracle.getString("anchor"), fragment = oracle.getString("text");
        assertFalse("Explicit Hindi anchor is nonempty", anchor.isBlank());
        assertFalse("Explicit Hindi fragment is nonempty", fragment.isBlank());
        int within = anchor.indexOf(fragment);
        assertTrue("Explicit Hindi fragment belongs to its anchor", within >= 0);
        assertEquals("Explicit Hindi fragment occurs only once in its anchor", -1,
                anchor.indexOf(fragment, within + 1));
        TextView view = (TextView) privateField(linked, "translation");
        Matcher tokens = Pattern.compile("[\\p{L}\\p{M}\\p{N}]+").matcher(fragment);
        int count = 0;
        while (tokens.find()) {
            linked.clearSelection();
            if (expanded) {
                ContentStore.Word seed = (paraTwo || paraSeven || paraFourteen || paraFifteen || paraSixteen || paraSeventeen || paraEighteen || paraNineteen || paraTwenty || paraTwentyOne || paraTwentyNine) && words.size() > 1
                        ? words.get((words.indexOf(expected) + 1) % words.size()) : expected;
                if ((paraTwo || paraSeven || paraFourteen || paraFifteen || paraSixteen || paraSeventeen || paraEighteen || paraNineteen || paraTwenty || paraTwentyOne || paraTwentyNine) && words.size() > 1) {
                    assertNotSame("Reviewed independent reverse starts on a different word", expected, seed);
                }
                if (paraTwo || paraSix || paraEight || paraEleven) {
                    for (ContentStore.Word candidate : words) {
                        if (!expectedArabic.contains(candidate)) {
                            seed = candidate;
                            break;
                        }
                    }
                    assertFalse("Fresh reverse begins outside the entire expected Arabic target",
                            expectedArabic.contains(seed));
                }
                assertTrue("Open the reading clauses for " + expected.id + " from seed " + seed.id,
                        linked.select(seed, true, false));
            }
            int fragmentStart = hindiFragmentStart(view, anchor, fragment);
            int start = fragmentStart + tokens.start();
            int widthSpec = MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY);
            view.measure(widthSpec, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
            view.layout(0, 0, view.getMeasuredWidth(), view.getMeasuredHeight());
            Layout layout = view.getLayout();
            int line = layout.getLineForOffset(start);
            int end = Math.min(fragmentStart + tokens.end(), layout.getLineVisibleEnd(line));
            float right = layout.getLineForOffset(end) == line ? layout.getPrimaryHorizontal(end) : layout.getLineRight(line);
            float x = (layout.getPrimaryHorizontal(start) + right) / 2f + view.getTotalPaddingLeft();
            float y = (layout.getLineTop(line) + layout.getLineBottom(line)) / 2f + view.getTotalPaddingTop();
            long time = SystemClock.uptimeMillis();
            int before = hindiSelection.callbacks;
            MotionEvent down = MotionEvent.obtain(time, time, MotionEvent.ACTION_DOWN, x, y, 0);
            view.dispatchTouchEvent(down);
            down.recycle();
            if (hold) org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(
                    java.time.Duration.ofMillis(android.view.ViewConfiguration.getLongPressTimeout()
                            + android.view.ViewConfiguration.getTapTimeout() + 25L));
            MotionEvent up = MotionEvent.obtain(time, hold ? SystemClock.uptimeMillis() : time + 35,
                    MotionEvent.ACTION_UP, x, y, 0);
            view.dispatchTouchEvent(up);
            up.recycle();
            hindiSelection.assertGesture(before, expected, hold,
                    "Explicit reverse " + expected.id + " at " + width + " expanded=" + expanded);
            assertSame("Explicit independent reverse target " + expected.id + " for " + tokens.group()
                    + " in " + anchor + " at " + width + " expanded=" + expanded + " hold=" + hold,
                    expected, privateField(linked, "selectedWord"));
            assertEquals("Independent long press shows details for its word", hold, detailsVisible(linked));
            if (requireExactArabicWords) {
                assertArabicUnderlinedWords((QuranText) privateField(linked, "arabic"), expectedArabic);
                LinkedAyahTranslation.DetailsSelection details = linked.detailsSelection();
                assertNotNull("Independent reverse gesture retains exact word details", details);
                assertEquals("Independent reverse gesture includes exactly its reviewed Arabic word or idiom",
                        expectedArabic, details.words);
            }
            TextView note = (TextView) privateField(linked, "note");
            assertEquals("Independent reverse tap opens the note", TextView.VISIBLE, note.getVisibility());
            count++;
        }
        linked.clearSelection();
        assertTrue("Explicit reverse fragment contains a Hindi token", count > 0);
        return count;
    }

    private static int verifyOracleReverseTouches(LinkedAyahTranslation linked, List<ReadingAlignment.Clause> clauses,
            List<ContentStore.Word> words, ReadingAlignment.Link selected, int width, boolean expanded, boolean hold,
            HindiSelectionProbe hindiSelection) throws Exception {
        TextView view = (TextView) privateField(linked, "translation");
        int offset = 0, count = 0;
        String firstWordId = words.get(0).id;
        if (firstWordId.equals("Q:26:1:B:1") || firstWordId.equals("Q:27:1:B:1")
                || firstWordId.equals("Q:28:1:B:1") || firstWordId.equals("Q:29:1:B:1")) {
            // These four inherited fixtures now include their real opening so
            // even the sole body word has a distinct selectable Arabic seed.
            // The opening/body separator is two newlines in both reader layouts.
            String openingPrefix = "अल्लाह के नाम से, जो बहुत मेहरबान, बेहद रहम करने वाला है।\n\n";
            assertTrue("Exact opening precedes inherited body targets for " + firstWordId,
                    view.getText().toString().startsWith(openingPrefix));
            offset = openingPrefix.length();
        }
        Pattern token = Pattern.compile("[\\p{L}\\p{M}\\p{N}]+");
        for (int clauseIndex = 0; clauseIndex < clauses.size(); clauseIndex++) {
            if (clauseIndex > 0) offset += expanded ? 2 : 1;
            for (ReadingAlignment.Segment segment : clauses.get(clauseIndex).hindi) {
                int segmentStart = offset;
                offset += segment.text.length();
                if (!segment.owners.contains(selected)) continue;
                assertNotNull(segment.link);
                ContentStore.Word expected = words.stream().filter(w -> w.position == segment.link.firstWord
                        && w.id.contains(":W:")).findFirst().orElseThrow();
                Matcher tokens = token.matcher(segment.text);
                while (tokens.find()) {
                    linked.clearSelection();
                    if (expanded) assertTrue("Open the reading clauses", linked.select(expected, true, false));
                    int from = segmentStart + tokens.start();
                    int widthSpec = MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY);
                    view.measure(widthSpec, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
                    view.layout(0, 0, view.getMeasuredWidth(), view.getMeasuredHeight());
                    assertEquals(segment.text, view.getText().subSequence(segmentStart, offset).toString());
                    Layout layout = view.getLayout();
                    int line = layout.getLineForOffset(from);
                    int to = Math.min(segmentStart + tokens.end(), layout.getLineVisibleEnd(line));
                    float right = layout.getLineForOffset(to) == line ? layout.getPrimaryHorizontal(to) : layout.getLineRight(line);
                    float x = (layout.getPrimaryHorizontal(from) + right) / 2f + view.getTotalPaddingLeft();
                    float y = (layout.getLineTop(line) + layout.getLineBottom(line)) / 2f + view.getTotalPaddingTop();
                    long time = SystemClock.uptimeMillis();
                    int before = hindiSelection.callbacks;
                    MotionEvent down = MotionEvent.obtain(time, time, MotionEvent.ACTION_DOWN, x, y, 0);
                    view.dispatchTouchEvent(down);
                    down.recycle();
                    if (hold) org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(
                            java.time.Duration.ofMillis(android.view.ViewConfiguration.getLongPressTimeout()
                                    + android.view.ViewConfiguration.getTapTimeout() + 25L));
                    MotionEvent up = MotionEvent.obtain(time, hold ? SystemClock.uptimeMillis() : time + 35,
                            MotionEvent.ACTION_UP, x, y, 0);
                    view.dispatchTouchEvent(up);
                    up.recycle();
                    hindiSelection.assertGesture(before, expected, hold,
                            "Phrase reverse " + expected.id + " at " + width + " expanded=" + expanded);
                    assertSame("Independent phrase reverse target for " + tokens.group() + " at " + width
                            + " expanded=" + expanded + " hold=" + hold, expected, privateField(linked, "selectedWord"));
                    assertEquals("Long press shows details for the word", hold, detailsVisible(linked));
                    TextView note = (TextView) privateField(linked, "note");
                    assertEquals(expected.id, TextView.VISIBLE, note.getVisibility());
                    count++;
                }
            }
        }
        linked.clearSelection();
        assertTrue("Independent phrase has reverse tap targets", count > 0);
        return count;
    }

    @Test public void juzThirteenAndFourteenSelectPreciseHindiPhrases() throws Exception {
        verifyLiteralPhrases(List.of(
                o(1, 1, 1, p("नाम से")), o(1, 1, 2, p("अल्लाह के")),
                o(1, 1, 3, p("जो बहुत मेहरबान"), p("बेहद रहम करने वाला है", "है")),
                o(1, 1, 4, p("जो बहुत मेहरबान", "जो"), p("बेहद रहम करने वाला है")),
                o(12, 106, 1, p("और उनमें", "और"), p("मानते भी हैं", "भी")),
                o(12, 106, 2, p("मानते"), p("मानते भी हैं", "हैं")),
                o(12, 106, 6, p("तो वे", "वे")), o(12, 106, 5, p("तो वे", "तो")),
                o(12, 53, 8, p("मगर"), p("बात अलग है")),
                o(12, 53, 9, p("जिस पर"), p("उसकी बात अलग है", "उसकी")),
                o(12, 53, 10, p("रहम करे")),
                o(12, 66, 13, p("सिवा इसके कि", "कि")),
                o(12, 89, 8, p("जब तुम", "जब"), p("तब यूसुफ़", "तब")),
                o(12, 109, 3, p("तुमसे", "से")), o(12, 109, 21, p("इनसे", "से")),
                o(13, 3, 14, p("दो-दो"), p("क़िस्में")), o(13, 3, 15, p("दो-दो")),
                o(13, 3, 20, p("इसमें", "में")), o(13, 3, 21, p("इसमें", "इस")),
                o(14, 43, 4, p("नहीं")), o(14, 43, 7, p("उनकी नज़र")),
                o(14, 43, 5, p("वापस"), p("लौटेगी")), o(14, 43, 6, p("उनकी ओर")),
                o(15, 2, 3, p("वाले")), o(15, 2, 4, p("इनकार करने")),
                o(15, 2, 5, p("कि काश")), o(15, 15, 7, p("ऐसे लोग हैं")),
                o(15, 38, 3, p("जिसका समय")), o(15, 75, 2, p("इसमें", "में")),
                o(15, 88, 14, p("नर्मी से पेश आओ")),
                o(16, 26, 4, p("इनसे", "से")), o(16, 66, 10, p("बीच से", "से")),
                o(16, 66, 11, p("बीच")), o(16, 84, 14, p("न उन्हें", "उन्हें"), p("अपनी गलती सुधारने का मौक़ा मिलेगा")),
                o(16, 92, 16, p("एक समुदाय")), o(16, 92, 18, p("ज़्यादा बड़ा")),
                o(16, 92, 19, p("समुदाय से", "से")), o(16, 92, 20, p("दूसरे समुदाय")),
                o(16, 121, 5, p("राह पर", "पर")), o(16, 121, 6, p("राह")),
                o(16, 121, 7, p("सीधी")), o(16, 125, 7, p("अच्छी सीख", "अच्छी")),
                o(16, 125, 11, p("सबसे अच्छे")), o(16, 128, 7, p("ख़ुद"))));
    }

    @Test public void paraThirteenSeparatesNeighboursAndCaseMarkers() throws Exception {
        List<PhraseOracle> cases = List.of(
                o(12, 93, 8, p("वे देखने", "वे"), p("लगेंगे")),
                o(12, 93, 9, p("देखने")),
                o(12, 96, 2, p("जैसे ही", "ही")),
                o(12, 98, 2, p("माँगूँगा", "गा")),
                o(12, 107, 3, p("उन पर आ पड़े")),
                o(12, 107, 4, p("कोई घेर लेने वाली आफ़त")),
                o(12, 107, 5, p("सज़ा में से", "में से")),
                o(12, 107, 6, p("सज़ा")),
                o(12, 109, 9, p("रहने वालों में से", "में से")),
                o(13, 22, 4, p("ख़ुशी")),
                o(14, 10, 12, p("तुम्हारे कुछ गुनाहों", "कुछ")),
                o(14, 10, 13, p("तुम्हारे कुछ", "तुम्हारे"), p("गुनाहों की")),
                o(14, 40, 3, p("क़ायम करने वाला"), p("ऐसा")));
        for (int width : new int[]{360, 510}) verifyLiteralPhrases(cases, width);
        verifyParaThreeFourReverseCase(12, 98, 2, "माँगूँगा", "गा");
        verifyParaThreeFourReverseCase(12, 107, 5, "सज़ा में से", "से");
        verifyParaThreeFourReverseCase(13, 22, 5, "अपने रब की ख़ुशी", "की");
        verifyParaThreeFourReverseCase(14, 10, 12, "तुम्हारे कुछ गुनाहों", "कुछ");
    }

    @Test public void paraFourteenSeparatesParticlesAndPredicates() throws Exception {
        List<PhraseOracle> cases = List.of(
                o(15, 7, 1, p("क्यों")), o(15, 7, 2, p("नहीं")),
                o(15, 7, 7, p("में से")), o(15, 7, 8, p("सच बोलने वालों")),
                o(15, 54, 3, p("इस बात के बावजूद")), o(15, 54, 4, p("हो कि", "कि")),
                o(15, 47, 5, p("जो भी", "भी")), o(15, 47, 6, p("रंजिश")),
                o(15, 66, 6, p("जड़")), o(15, 92, 3, p("सब")), o(15, 93, 3, p("कामों"), p("जो वे", "वे"), p("करते")),
                o(16, 2, 11, p("हुक्म यह है कि")), o(16, 2, 13, p("कि बेशक")),
                o(16, 9, 2, p("अल्लाह")), o(16, 59, 8, p("जिस बात"), p("बात की", "की")),
                o(16, 96, 14, p("वे जो", "वे"), p("करते रहे", "रहे")), o(16, 96, 15, p("वे जो", "वे"), p("काम करते")),
                o(16, 97, 5, p("मर्द")), o(16, 97, 18, p("वे जो", "वे"), p("काम करते")),
                o(16, 106, 13, p("लेकिन")), o(16, 106, 14, p("जो लोग")));
        for (int width : new int[]{360, 510}) verifyLiteralPhrases(cases, width);
        verifyParaThreeFourReverseCase(15, 7, 2, "क्यों नहीं", "नहीं");
        verifyParaThreeFourReverseCase(16, 2, 11, "हुक्म यह है कि", "कि");
        verifyParaThreeFourReverseCase(16, 2, 13, "कि बेशक", "कि");
        verifyParaThreeFourReverseCase(16, 59, 8, "बात की", "की");
        verifyParaThreeFourReverseCase(16, 96, 15, "काम करते रहे", "काम");
        verifyParaThreeFourReverseCase(16, 106, 13, "लेकिन जो", "लेकिन");
        verifyParaFourteenContinuationsAndCaseMarkers();
    }

    private void verifyParaFourteenContinuationsAndCaseMarkers() throws Exception {
        List<PhraseOracle> cases = List.of(
                o(15, 13, 4, p("और पिछले लोगों", "और"), p("पहले ही")),
                o(15, 26, 7, p("काले गारे")), o(15, 26, 8, p("सड़े हुए")),
                o(15, 39, 10, p("उन सबको", "सब")),
                o(15, 43, 4, p("सबके लिए", "सब")),
                o(15, 50, 1, p("और यह भी"), p("बता दो कि", "कि")),
                o(15, 95, 3, p("मज़ाक उड़ाने वालों")),
                o(16, 8, 1, p("और घोड़े")),
                o(16, 44, 1, p("साफ़ निशानियों"), p("किताबों के साथ", "के साथ")),
                o(16, 44, 2, p("और किताबों"), p("के साथ")),
                o(16, 86, 13, p("तेरे सिवा", "सिवा")),
                o(16, 86, 14, p("तेरे सिवा")));
        for (int width : new int[] {360, 510}) verifyLiteralPhrases(cases, width);
        verifyParaThreeFourReverseCase(15, 39, 9, "उन सबको", "को");
        verifyParaThreeFourReverseCase(15, 43, 3, "सबके लिए", "के");
        verifyParaThreeFourReverseCase(16, 44, 1, "किताबों के साथ", "के");
        verifyParaThreeFourReverseCase(16, 49, 9, "जो भी जीव", "भी");
        verifyParaThreeFourReverseCase(16, 50, 3, "उनसे ऊपर", "से");
        verifyParaThreeFourReverseCase(16, 67, 6, "उनसे तुम", "उनसे");
        verifyParaThreeFourReverseCase(16, 80, 4, "घरों में", "में");
        verifyParaThreeFourReverseCase(16, 86, 14, "तेरे सिवा", "सिवा");
        verifyParaThreeFourReverseCase(16, 118, 8, "इससे पहले", "इससे");
        verifyContinuedHindiOpensArabic(15, 50, "Q:15:49:W:1", "बता दो कि", "बता", "दो");
        verifyContinuedHindiOpensArabic(16, 8, "Q:16:5:W:2", "भी बनाए", "बनाए");
        verifyContinuedHindiOpensArabic(16, 13, "Q:16:12:W:1", "काम में लगा दिया", "काम", "में", "लगा", "दिया");
        verifyContinuedHindiOpensArabic(16, 16, "Q:16:15:W:1", "बनाईं", "बनाईं");
        verifyContinuedHindiOpensArabic(16, 44, "Q:16:43:W:6", "उन्हें भेजा था", "उन्हें");
        verifyContinuedHindiOpensArabic(16, 44, "Q:16:43:W:2", "उन्हें भेजा था", "भेजा", "था");
        verifyContinuedHindiOpensArabic(16, 121, "Q:16:120:W:3", "शुक्रगुज़ार थे", "थे");
    }

    @Test public void productionTapsForEveryJuzThirteenAndFourteenWord() throws Exception {
        for (int width : new int[] {360, 510}) {
            verifyTraversal(12, 53, 14, 52, 154, 2614, 8, width, true);
            verifyTraversal(15, 1, 16, 128, 227, 2499, 8, width, true);
        }
    }

    @Test public void paraThirteenWordReviewLiteralSelectionsAtBothWidths() throws Exception {
        verifyReviewedLiteralTargets("juz-13-deep-review-2026-12-08", 13, 13);
    }

    @Test public void paraThirteenWordReviewIndependentReverseTargetsAtBothWidths() throws Exception {
        verifyReviewedReverseTargets("juz-13-deep-review-2026-12-08", 13, 13);
    }

    @Test public void paraThirteenWordReviewIndividualMeaningsAndNotesAtBothWidths() throws Exception {
        verifyReviewedWordMeanings("juz-13-deep-review-2026-12-08", 13, 13);
    }

    @Test public void paraThirteenOpeningWordsKeepTheirOwnIdentities() throws Exception {
        verifyOpeningBismillah(13, 14);
    }

    private static void verifyParaThirteenSharedOwners(Ayah ayah,
            List<ReadingAlignment.Clause> clauses, JSONArray fixtures) throws Exception {
        // Arabic suffixes, dual number and repeated emphasis can genuinely share
        // one written Hindi fragment. A frozen independent grammar fixture
        // names every such character and its exact primary/additional owners.
        // This replaces the older blanket ban without allowing extra owners.
        StringBuilder builder = new StringBuilder();
        for (ReadingAlignment.Clause clause : clauses) {
            if (builder.length() > 0) builder.append(' ');
            for (ReadingAlignment.Segment segment : clause.hindi) builder.append(segment.text);
        }
        String text = builder.toString();
        java.util.Map<Integer, String> expected = new java.util.HashMap<>();
        for (int i = 0; i < fixtures.length(); i++) {
            JSONObject fixture = fixtures.getJSONObject(i);
            if (!fixture.getString("ref").equals(ayah.surah + ":" + ayah.number)) continue;
            String anchor = fixture.getString("anchor"), fragment = fixture.getString("text");
            assertEquals("Unique shared anchor in " + ayah.id, text.indexOf(anchor), text.lastIndexOf(anchor));
            assertTrue("Shared anchor exists in " + ayah.id, text.contains(anchor));
            assertEquals("Unique shared fragment", anchor.indexOf(fragment), anchor.lastIndexOf(fragment));
            assertTrue("Shared fragment exists", anchor.contains(fragment));
            Set<Integer> owners = new HashSet<>();
            JSONArray positions = fixture.getJSONArray("owners");
            for (int j = 0; j < positions.length(); j++) owners.add(positions.getInt(j));
            assertTrue("Genuine shared relation has at least two Arabic identities", owners.size() > 1);
            assertTrue("Primary belongs to shared owners", owners.contains(fixture.getInt("primary")));
            assertFalse("Visible sharing has a grammatical reason", fixture.getString("reason").isBlank());
            String value = fixture.getInt("primary") + ":" + owners.stream().sorted().toList();
            int start = text.indexOf(anchor) + anchor.indexOf(fragment);
            Set<Integer> characters = new HashSet<>();
            addMeaningCharacters(characters, text, start, start + fragment.length());
            for (int character : characters) assertNull("Nonoverlapping shared fixtures",
                    expected.put(character, value));
        }
        java.util.Map<Integer, String> actual = new java.util.HashMap<>();
        int offset = 0;
        for (ReadingAlignment.Clause clause : clauses) {
            for (ReadingAlignment.Segment segment : clause.hindi) {
                if (segment.owners.size() > 1) {
                    assertNotNull("Shared text has a primary owner", segment.link);
                    Set<Integer> owners = new HashSet<>();
                    for (ReadingAlignment.Link owner : segment.owners) {
                        assertEquals("Shared grammar still selects a single Arabic word", owner.firstWord, owner.lastWord);
                        owners.add(owner.firstWord);
                    }
                    String value = segment.link.firstWord + ":" + owners.stream().sorted().toList();
                    Set<Integer> characters = new HashSet<>();
                    addMeaningCharacters(characters, text, offset, offset + segment.text.length());
                    for (int character : characters) actual.put(character, value);
                }
                offset += segment.text.length();
            }
            offset++;
        }
        assertEquals("Only independently reviewed shared grammar in " + ayah.id, expected, actual);
    }

    @Test public void productionTapsForEveryJuzElevenAndTwelveWord() throws Exception {
        for (int width : new int[] {360, 510}) {
            verifyTraversal(9, 93, 11, 5, 151, 2657, 8, width);
            verifyTraversal(11, 6, 12, 52, 170, 2693, 4, width);
        }
    }

    @Test public void paraElevenWordReviewLiteralSelectionsAtBothWidths() throws Exception {
        verifyReviewedLiteralTargets("juz-11-word-review-2026-12-07", 11, 11);
    }

    @Test public void paraElevenWordReviewIndependentReverseTargetsAtBothWidths() throws Exception {
        verifyReviewedReverseTargets("juz-11-word-review-2026-12-07", 11, 11);
    }

    @Test public void paraElevenWordReviewIndividualMeaningsAndNotesAtBothWidths() throws Exception {
        verifyReviewedWordMeanings("juz-11-word-review-2026-12-07", 11, 11);
    }

    @Test public void paraElevenOpeningWordsKeepTheirOwnIdentities() throws Exception {
        verifyOpeningBismillah(10, 11);
    }

    private static final String PARA_11_FRESH_REREAD = "juz-11-fresh-reread-2026-12-09";

    @Test public void paraElevenFreshLiteralSelectionsAtBothWidths() throws Exception {
        assertEquals("All independently reviewed forward cases remain active", 55,
                reviewedCases(PARA_11_FRESH_REREAD, "literal-cases.json").length());
        verifyReviewedLiteralTargets(PARA_11_FRESH_REREAD, 11, 11);
    }

    @Test public void paraElevenFreshReverseTargetsAtBothWidthsAndLayouts() throws Exception {
        assertEquals("All independently reviewed reverse cases remain active", 75,
                reviewedCases(PARA_11_FRESH_REREAD, "reverse-cases.json").length());
        verifyReviewedReverseTargets(PARA_11_FRESH_REREAD, 11, 11);
    }

    @Test public void paraElevenFreshIndividualMeaningsAndNotesAtBothWidths() throws Exception {
        assertEquals("All independently reviewed individual card cases remain active", 41,
                reviewedCases(PARA_11_FRESH_REREAD, "note-cases.json").length());
        verifyReviewedWordMeanings(PARA_11_FRESH_REREAD, 11, 11);
    }

    private static boolean isReviewedParaElevenContinuation(List<ContentStore.Word> words,
            ReadingAlignment.Clause clause, ReadingAlignment.Segment segment) {
        if (segment.link != null || !segment.owners.isEmpty()
                || clause.links.get(0).firstWord != 1) return false;
        int last = clause.links.get(clause.links.size() - 1).lastWord;
        return (words.get(0).id.equals("Q:9:118:W:1") && last == 4
                && "तौबा कबूल की ".equals(segment.text)
                && "Q:9:117:W:22".equals(segment.continuedFrom))
                || (words.get(0).id.equals("Q:10:105:W:1") && last == 5
                && ("मुझे यह हुक्म ".equals(segment.text) || "मिला,".equals(segment.text))
                && "Q:10:104:W:22".equals(segment.continuedFrom));
    }

    @Test public void paraElevenFreshContinuationKeepsExactFallbackIdentity() throws Exception {
        Context context = contextWithAssets();
        EasyHindiStore store = new EasyHindiStore(context);
        assertTrue(store.available());
        int continuations = 0;
        for (int[] range : new int[][] {{9, 93, 129}, {10, 1, 109}, {11, 1, 5}}) {
            for (int number = range[1]; number <= range[2]; number++) {
                List<ContentStore.Word> words = words(ayah(range[0], number));
                for (ReadingAlignment.Clause clause : store.clauses(range[0], number)) {
                    for (ReadingAlignment.Segment segment : clause.hindi) {
                        if (segment.continuedFrom == null) continue;
                        assertTrue("Only the two independently read carried verbs have prior-ayah owners",
                                isReviewedParaElevenContinuation(words, clause, segment));
                        continuations++;
                    }
                }
            }
        }
        assertEquals("Three exact fragments from two earlier verbs; no unlinked lexical text is excused", 3, continuations);
        JSONArray cases = new JSONArray(Files.readString(REPO.resolve(
                "docs/easy-hindi-reviews/" + PARA_11_FRESH_REREAD + "/continuation-cases.json")));
        assertEquals("Three independent continuation gesture oracles", 3, cases.length());
        Set<String> identities = new HashSet<>();
        for (int index = 0; index < cases.length(); index++) {
            JSONObject row = cases.getJSONObject(index);
            identities.add(row.getString("ref") + "|" + row.getString("continuedFrom") + "|" + row.getString("text"));
        }
        assertEquals(Set.of("9:118|Q:9:117:W:22|तौबा कबूल की",
                "10:105|Q:10:104:W:22|मुझे यह हुक्म", "10:105|Q:10:104:W:22|मिला"), identities);
        verifyReviewedContinuations(PARA_11_FRESH_REREAD, 11, 11);
    }

    private static JSONArray paraElevenConnectedContinuationOracles() throws Exception {
        JSONArray oracles = reviewedCases(PARA_11_FRESH_REREAD, "connected-continuation-cases.json");
        assertEquals("Two independently reviewed earlier Arabic verb sources", 2, oracles.length());
        Set<String> seen = new HashSet<>();
        for (int index = 0; index < oracles.length(); index++) {
            JSONObject oracle = oracles.getJSONObject(index);
            String source = oracle.getString("sourceRef");
            assertTrue("Each exact source occurs once", seen.add(source));
            assertTrue("Only the two reviewed Para 11 sources connect",
                    source.equals("9:117") || source.equals("10:104"));
            assertEquals("Both reviewed verbs are word 22", 22, oracle.getInt("sourceWord"));
            assertEquals("The immediate neighbor must not inherit the verb", 23, oracle.getInt("neighborWord"));
            boolean tawbah = source.equals("9:117");
            String child = tawbah ? "9:118" : "10:105";
            assertTrue("The independently authored page contains the exact adjacent pair",
                    sameReviewedJson(new JSONArray().put(source).put(child), oracle.getJSONArray("pageRefs")));
            JSONArray children = oracle.getJSONArray("children");
            assertEquals("Each carried verb has one dependent ayah", 1, children.length());
            assertEquals("The dependent ayah is exact", child, children.getJSONObject(0).getString("ref"));
            assertEquals("The exact fragment count is retained", tawbah ? 1 : 2,
                    children.getJSONObject(0).getJSONArray("pieces").length());
            // Display an unrelated ayah on both sides as well, so correct paint
            // on the pair cannot conceal an accidental neighboring selection.
            oracle.put("pageRefs", tawbah
                    ? new JSONArray().put("9:116").put(source).put(child).put("9:119")
                    : new JSONArray().put("10:103").put(source).put(child).put("10:106"));
            oracle.put("localPieces", tawbah
                    ? new JSONArray()
                            .put(new JSONObject().put("anchor", "और उन तीनों").put("text", "और"))
                            .put(new JSONObject().put("anchor", "की भी तौबा कबूल की").put("text", "की भी"))
                    : new JSONArray()
                            .put(new JSONObject().put("anchor", "और मुझे यह हुक्म भी मिला").put("text", "और"))
                            .put(new JSONObject().put("anchor", "और मुझे यह हुक्म भी मिला").put("text", "भी")));
        }
        assertEquals(Set.of("9:117", "10:104"), seen);
        return oracles;
    }

    @Test public void paraElevenFreshDisplayedContinuationPaintsOnlyExactWordsBothWays() throws Exception {
        JSONArray oracles = paraElevenConnectedContinuationOracles();
        Context context = contextWithAssets();
        EasyHindiStore store = new EasyHindiStore(context);
        int arabicChecks = 0, hindiChecks = 0;
        try (var controller = org.robolectric.Robolectric.buildActivity(android.app.Activity.class).setup().visible()) {
            for (int width : new int[] {360, 510}) for (int index = 0; index < oracles.length(); index++) {
                JSONObject oracle = oracles.getJSONObject(index);
                HindiSelectionProbe probe = new HindiSelectionProbe();
                AtomicReference<LinkedAyahTranslation> active = new AtomicReference<>();
                LinkedAyahTranslation.Selection selection = pageContinuationSelection(active, probe);
                android.widget.LinearLayout panel = new android.widget.LinearLayout(controller.get());
                panel.setOrientation(android.widget.LinearLayout.VERTICAL);
                Map<String, ContinuedReader> page = displayedContinuationPage(context, store,
                        oracle.getJSONArray("pageRefs"), width, selection,
                        target -> fail("Displayed exact predecessor must select inline: " + target), panel, "", "");
                controller.get().setContentView(panel);
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
                JSONObject childOracle = oracle.getJSONArray("children").getJSONObject(0);
                ContinuedReader source = page.get(oracle.getString("sourceRef")), child = page.get(childOracle.getString("ref"));
                ContentStore.Word expected = continuedWord(source, oracle.getInt("sourceWord"));
                ContentStore.Word neighbor = continuedWord(source, oracle.getInt("neighborWord"));
                assertEquals("The child registers only its canonical earlier verb",
                        Set.of(expected.id), ((Map<?, ?>) privateField(child.linked, "continuationSources")).keySet());
                JSONArray pieces = childOracle.getJSONArray("pieces");
                for (boolean expanded : new boolean[] {false, true}) for (boolean hold : new boolean[] {false, true}) {
                    clearContinuationPage(page, active);
                    if (expanded) selection.choose(source.linked, neighbor, true, false);
                    clearContinuationInvalidations(page, oracle);
                    int callbacks = probe.totalCallbacks;
                    touchJuzTwentyOneSourceWord(source.ayah, expected, source.arabic, hold);
                    String label = "Para 11 displayed continuation at " + width
                            + " expanded=" + expanded + " hold=" + hold;
                    assertEquals(label + " emits one source callback", callbacks + 1, probe.totalCallbacks);
                    assertConnectedContinuationState(page, oracle, expected, hold, label);
                    assertContinuationInvalidations(page, oracle, label);
                    assertContinuationBitmap(child, width, true);
                    tapArabicNoteFixture(source.ayah, neighbor, source.arabic);
                    assertTrue(label + " adjacent word cannot select the continued verb",
                            selectedHindiCharacters(child.linked).isEmpty());
                    assertContinuationBitmap(child, width, false);
                    arabicChecks++;
                    for (int pieceIndex = 0; pieceIndex < pieces.length(); pieceIndex++) {
                        JSONObject piece = pieces.getJSONObject(pieceIndex);
                        String anchor = piece.getString("anchor"), fragment = piece.getString("text");
                        Matcher tokens = Pattern.compile("[\\p{L}\\p{M}\\p{N}]+").matcher(fragment);
                        while (tokens.find()) {
                            clearContinuationPage(page, active);
                            if (expanded) selection.choose(child.linked, continuedWord(child, 1), true, false);
                            clearContinuationInvalidations(page, oracle);
                            int before = probe.callbacks;
                            callbacks = probe.totalCallbacks;
                            touchHindiFragmentAt(continuedHindi(child), anchor, tokens.group(),
                                    anchor.indexOf(fragment) + tokens.start(), hold, width);
                            probe.assertGesture(before, expected, hold, label + " reverse " + tokens.group());
                            assertEquals(label + " reverse emits one exact callback", callbacks + 1, probe.totalCallbacks);
                            assertConnectedContinuationState(page, oracle, expected, hold, label + " reverse");
                            assertContinuationInvalidations(page, oracle, label + " reverse");
                            source.linked.clearSelection();
                            assertTrue(label + " clearing source clears the child",
                                    selectedHindiCharacters(child.linked).isEmpty());
                            assertContinuationBitmap(child, width, false);
                            hindiChecks++;
                        }
                    }
                }
                clearContinuationPage(page, active);
                tapArabicNoteFixture(child.ayah, continuedWord(child, 1), child.arabic);
                assertSecondReviewHindiPieces(child.linked, oracle.getJSONArray("localPieces"),
                        "The local conjunction never inherits the earlier verb");
                clearContinuationPage(page, active);
                tapArabicNoteFixture(source.ayah, expected, source.arabic);
                assertContinuationBitmap(child, width, true);
                panel.removeView(source.linked);
                assertTrue("Detached source cannot leave a stale continued highlight",
                        selectedHindiCharacters(child.linked).isEmpty());
                assertTrue("Detached source removes the exact source identity",
                        ((Map<?, ?>) privateField(child.linked, "continuationSources")).isEmpty());
                assertContinuationBitmap(child, width, false);
            }
        }
        assertEquals("Two sources, two widths, two initial layouts and two gestures", 16, arabicChecks);
        assertEquals("Seven continued Hindi words at two widths/layouts and gestures", 56, hindiChecks);
        System.out.printf("Para 11 displayed exact-source continuation: %d Arabic and %d Hindi gestures%n",
                arabicChecks, hindiChecks);
    }

    @Test public void paraElevenFreshDisplayedContinuationPreservesMissingPredecessorFallback() throws Exception {
        JSONArray oracles = paraElevenConnectedContinuationOracles();
        Context context = contextWithAssets(); EasyHindiStore store = new EasyHindiStore(context);
        int checks = 0;
        for (int width : new int[] {360, 510}) for (int index = 0; index < oracles.length(); index++)
                for (boolean gap : new boolean[] {false, true}) {
            JSONObject oracle = oracles.getJSONObject(index);
            JSONObject childOracle = oracle.getJSONArray("children").getJSONObject(0);
            String sourceRef = oracle.getString("sourceRef"), childRef = childOracle.getString("ref");
            String expected = "Q:" + sourceRef + ":W:" + oracle.getInt("sourceWord");
            HindiSelectionProbe probe = new HindiSelectionProbe();
            AtomicReference<LinkedAyahTranslation> active = new AtomicReference<>();
            List<String> opened = new ArrayList<>();
            android.widget.LinearLayout panel = new android.widget.LinearLayout(context);
            Map<String, ContinuedReader> page = displayedContinuationPage(context, store,
                    oracle.getJSONArray("pageRefs"), width, pageContinuationSelection(active, probe), opened::add,
                    panel, gap ? "" : sourceRef, gap ? childRef : "");
            ContinuedReader child = page.get(childRef);
            assertTrue("Absent immediate predecessor keeps exact canonical fallback",
                    ((Map<?, ?>) privateField(child.linked, "continuationSources")).isEmpty());
            JSONArray pieces = childOracle.getJSONArray("pieces");
            for (int pieceIndex = 0; pieceIndex < pieces.length(); pieceIndex++) {
                JSONObject piece = pieces.getJSONObject(pieceIndex);
                String anchor = piece.getString("anchor"), fragment = piece.getString("text");
                for (boolean expanded : new boolean[] {false, true}) for (boolean hold : new boolean[] {false, true}) {
                    Matcher tokens = Pattern.compile("[\\p{L}\\p{M}\\p{N}]+").matcher(fragment);
                    while (tokens.find()) {
                        clearContinuationPage(page, active); opened.clear();
                        if (expanded) child.linked.select(continuedWord(child, 1), true, true);
                        int callbacks = probe.totalCallbacks;
                        touchHindiFragmentAt(continuedHindi(child), anchor, tokens.group(),
                                anchor.indexOf(fragment) + tokens.start(), hold, width);
                        assertEquals("Fallback keeps the full earlier word identity", List.of(expected), opened);
                        assertEquals("Fallback never substitutes a local or other displayed word", callbacks, probe.totalCallbacks);
                        for (ContinuedReader reader : page.values()) {
                            assertNull(privateField(reader.linked, "selectedWord"));
                            assertTrue(selectedHindiCharacters(reader.linked).isEmpty());
                            assertEquals(false, detailsVisible(reader.linked));
                        }
                        checks++;
                    }
                }
            }
        }
        assertEquals("Seven words, two missing-source states, widths, layouts and gestures", 112, checks);
    }

    @Test public void juzTwentyOneAndTwentyTwoUsePreciseHindiTouchesWithinTanzilBoundaries() throws Exception {
        for (int[] ref : new int[][] {{29, 45, 1}, {29, 46, 1}, {31, 1, 1}, {32, 30, 1}, {33, 30, 1}, {33, 31, 1}, {36, 27, 1}, {36, 28, 1}, {39, 32, 1}, {41, 46, 1}, {41, 47, 1}, {51, 30, 1}, {51, 31, 1}}) {
            Ayah ayah = ayah(ref[0], ref[1]);
            QuranText view = reader(ayah, words(ayah), (word, owner) -> {}, 510);
            assertEquals("Juz 21/22 touch scope at " + ayah.id, ref[2] == 1, view.useHindiWordTouches);
        }
    }

    @Test public void surahLuqmanKeepsNaturalIsmeinWithSeparateReverseTapTargets() throws Exception {
        verifyLiteralPhrases(List.of(
                o(31, 31, 14, p("इसमें", "में")),
                o(31, 31, 15, p("इसमें", "इस"))));
    }

    @Test public void surahLuqmanGroupedArabicMemberShowsOnlyItsOwnMeaningAndUnderline() throws Exception {
        Context context = contextWithAssets();
        EasyHindiStore store = new EasyHindiStore(context);
        Appearance theme = new Appearance();
        theme.reducedEffects = true;
        Ayah ayah = ayah(31, 6);
        List<ContentStore.Word> words = words(ayah);
        QuranText arabic = reader(ayah, words, (word, owner) -> fail("Unexpected fallback " + word.id), 510);
        LinkedAyahTranslation linked = LinkedAyahTranslation.create(context, arabic, words,
                store.clauses(31, 6), List.of(), theme, false,
                (owner, word, fromArabic, hold) -> owner.select(word, fromArabic, hold),
                word -> fail("Unexpected details " + word.words.get(0).id));
        assertNotNull(linked);
        ContentStore.Word amusement = words.stream().filter(word -> word.position == 5).findFirst().orElseThrow();
        assertTrue(linked.select(amusement, true, false));
        TextView gloss = (TextView) privateField(linked, "gloss");
        assertTrue(gloss.getText().toString().endsWith("बहलाने वाली"));
        assertArabicUnderlinedWord(arabic, "لَهْوَ");
        TextView note = (TextView) privateField(linked, "note");
        assertTrue(note.getText().toString().contains("मन बहलाने वाली चीज़"));
        assertTrue(note.getText().toString().contains("बहलाने वाली बातें"));
    }

    @Test public void surahSajdahKeepsNaturalIsmeinWithSeparateReverseTapTargets() throws Exception {
        verifyLiteralPhrases(List.of(
                o(32, 26, 14, p("इसमें", "में")),
                o(32, 26, 15, p("इसमें", "इस"))));
    }

    @Test public void surahSajdahGroupedArabicMemberShowsOnlyItsOwnMeaningAndUnderline() throws Exception {
        Context context = contextWithAssets();
        EasyHindiStore store = new EasyHindiStore(context);
        Appearance theme = new Appearance();
        theme.reducedEffects = true;
        Ayah ayah = ayah(32, 7);
        List<ContentStore.Word> words = words(ayah);
        QuranText arabic = reader(ayah, words, (word, owner) -> fail("Unexpected fallback " + word.id), 510);
        LinkedAyahTranslation linked = LinkedAyahTranslation.create(context, arabic, words,
                store.clauses(32, 7), List.of(), theme, false,
                (owner, word, fromArabic, hold) -> owner.select(word, fromArabic, hold),
                word -> fail("Unexpected details " + word.words.get(0).id));
        assertNotNull(linked);
        ContentStore.Word thing = words.stream().filter(word -> word.position == 4).findFirst().orElseThrow();
        assertTrue(linked.select(thing, true, false));
        TextView gloss = (TextView) privateField(linked, "gloss");
        assertTrue(gloss.getText().toString().endsWith("चीज़"));
        assertArabicUnderlinedWord(arabic, "شَىْءٍ");
        TextView note = (TextView) privateField(linked, "note");
        assertTrue(note.getText().toString().contains("चीज़"));
        assertTrue(note.getText().toString().contains("अपनी पैदा की हुई हर चीज़"));
    }

    @Test public void juzElevenDistinguishesIndividualWordsInHindiPhrases() throws Exception {
        List<PhraseOracle> cases = List.of(
                o(9, 93, 1, p("सिर्फ़")),
                o(9, 98, 6, p("खर्च करते हैं")),
                o(9, 110, 3, p("उनकी इमारत")),
                o(9, 110, 4, p("जिसे")),
                o(9, 110, 5, p("उन्होंने बनाया")),
                o(9, 117, 14, p("उसके बाद")),
                o(9, 120, 6, p("उनके आसपास रहते थे")),
                o(9, 120, 7, p("में से")),
                o(9, 120, 8, p("रेगिस्तानी अरबों")),
                o(10, 3, 22, p("के बाद")),
                o(10, 3, 23, p("उसकी इजाज़त मिलने")),
                o(10, 4, 14, p("ईमान लाने")),
                o(10, 13, 13, p("ईमान लाने वाले")),
                o(10, 16, 11, p("आख़िर")),
                o(10, 23, 25, p("करते रहे थे", "करते")),
                o(10, 29, 3, p("गवाह के तौर पर")),
                o(10, 61, 6, p("पढ़ो")),
                o(10, 66, 19, p("वे सिर्फ़", "वे"), p("अटकल के पीछे चलते हैं", "के पीछे चलते हैं")),
                o(10, 76, 5, p("हमारी ओर")),
                o(10, 100, 10, p("नापाकी")),
                o(11, 1, 3, p("पुख़्ता बनाई गई हैं")),
                o(11, 3, 16, p("हर भलाई करने वाले", "भलाई")));
        for (int width : new int[]{360, 510}) verifyLiteralPhrases(cases, width);
    }

    @Test public void juzTwelveSelectsOnlyTheReviewedHindiFragments() throws Exception {
        List<PhraseOracle> cases = List.of(
                o(11, 7, 28, p("यह तो बस", "यह")),
                o(11, 8, 21, p("जिस चीज़ का वे", "का")),
                o(11, 28, 12, p("अपने पास से", "से")),
                o(11, 28, 13, p("अपने पास")),
                o(11, 32, 3, p("सचमुच")),
                o(11, 69, 12, p("लाने में", "में")),
                // مِن وراء has one natural Hindi temporal realization. Only
                // "के बाद" is shared; the conjunction and Isaac stay separate.
                o(11, 71, 6, p("इसहाक़ की और इसहाक़", "और"), p("के बाद")),
                o(11, 71, 7, p("के बाद")),
                o(11, 71, 8, p("इसहाक़ के बाद", "इसहाक़")),
                o(11, 79, 2, p("अच्छी तरह")),
                o(11, 93, 3, p("अपने तरीके से", "से")),
                o(11, 111, 3, p("ज़रूर")),
                o(12, 9, 8, p("ध्यान")),
                o(12, 11, 4, p("आपको")),
                o(12, 31, 24, p("अल्लाह पाक है", "अल्लाह")),
                o(12, 37, 10, p("इससे पहले कि", "कि")),
                o(12, 38, 14, p("चीज़ को")),
                o(12, 51, 10, p("पाक है")));
        for (int width : new int[]{360, 510}) verifyLiteralPhrases(cases, width);
        verifyReviewedLiteralTargets("juz-12-deep-review-2026-12-08", 12, 12);
        verifyReviewedWordMeanings("juz-12-deep-review-2026-12-08", 12, 12);
        verifyOpeningBismillah(12, 12);
    }

    @Test public void juzTwelveHindiParticlesSelectTheirArabicWord() throws Exception {
        verifyParaThreeFourReverseCase(11, 8, 21, "जिस चीज़ का वे", "का");
        verifyParaThreeFourReverseCase(11, 28, 12, "अपने पास से", "से");
        verifyParaThreeFourReverseCase(11, 69, 12, "लाने में", "में");
        verifyParaThreeFourReverseCase(11, 71, 6, "इसहाक़ की और इसहाक़", "और");
        verifyParaThreeFourReverseCase(11, 71, 7, "इसहाक़ के बाद", "के");
        verifyParaThreeFourReverseCase(12, 4, 14, "मुझे सजदा", "मुझे");
        verifyParaThreeFourReverseCase(12, 6, 5, "कुछ बातें सिखाएगा", "कुछ");
        verifyParaThreeFourReverseCase(12, 21, 10, "उम्मीद है कि", "कि");
        verifyParaThreeFourReverseCase(12, 37, 10, "इससे पहले कि", "कि");
        verifyParaThreeFourReverseCase(12, 38, 14, "किसी चीज़ को", "को");
        verifyReviewedReverseTargets("juz-12-deep-review-2026-12-08", 12, 12);
        verifyNeutralHindiTouches(new int[][] {{11, 50, 50}, {11, 61, 61}, {11, 84, 84}},
                "Para 12 explicitly supplied sending clauses");
    }

    @Test public void juzTwelveFreshVerbCardKeepsExactIndependentHindiOwners() throws Exception {
        Context context = contextWithAssets();
        EasyHindiStore store = new EasyHindiStore(context);
        assertTrue(store.available());
        ReadingAlignment.WordMeaning card = store.wordMeaning("Q:12:5:W:8", "Q:12:5", 8);
        assertNotNull("The plotting verb has its own word card", card);
        assertEquals("The standalone verb retains the act of plotting", "वे चाल चलेंगे", card.baseMeaning);
        assertEquals("The conditional verb card must not merely say they will go",
                "वरना वे चाल चलेंगे", card.contextMeaning);
        JSONArray verbPieces = new JSONArray()
                .put(new JSONObject().put("anchor", "वरना वे तुम्हारे ख़िलाफ़").put("text", "वरना वे"))
                .put(new JSONObject().put("anchor", "कोई चाल चलेंगे").put("text", "चलेंगे"));
        JSONObject nounReverse = new JSONObject().put("ref", "12:5").put("word", 10)
                .put("anchor", "कोई चाल चलेंगे").put("text", "कोई चाल");
        Appearance theme = new Appearance();
        theme.reducedEffects = true;
        int reverseChecks = 0;
        for (int width : new int[] {360, 510}) {
            Ayah ayah = ayah(12, 5);
            List<ContentStore.Word> words = words(ayah);
            ContentStore.Word verb = words.stream().filter(word -> word.position == 8).findFirst().orElseThrow();
            ContentStore.Word noun = words.stream().filter(word -> word.position == 10).findFirst().orElseThrow();
            QuranText arabic = reader(ayah, words, (word, owner) -> fail("Unexpected fallback " + word.id), width);
            HindiSelectionProbe selection = new HindiSelectionProbe();
            LinkedAyahTranslation linked = LinkedAyahTranslation.create(context, arabic, words,
                    store.clauses(12, 5), List.of(), theme, false, selection,
                    details -> fail("Unexpected details"));
            assertNotNull(linked);
            for (boolean expanded : new boolean[] {false, true}) {
                linked.clearSelection();
                if (expanded) assertTrue("Another word opens the clauses", linked.select(noun, true, false));
                Layout layout = arabic.getLayout();
                int first = start(ayah, verb), line = layout.getLineForOffset(first);
                int last = Math.min(end(ayah, verb), layout.getLineVisibleEnd(line));
                RectF bounds = new RectF();
                assertTrue(new RoundedTextHighlight(context).boundsForLine(layout, first, last, line, bounds));
                assertTrue("The plotting verb receives a real Arabic tap", tap(arabic, line, bounds.centerX()));
                assertSame(verb, privateField(linked, "selectedWord"));
                assertArabicUnderlinedWords(arabic, List.of(verb));
                assertSecondReviewHindiPieces(linked, verbPieces, "12:5 verb at " + width + " expanded=" + expanded);
                TextView gloss = (TextView) privateField(linked, "gloss");
                assertTrue("The visible card keeps the complete verb meaning",
                        gloss.getText().toString().endsWith("  ·  वरना वे चाल चलेंगे"));
                TextView note = (TextView) privateField(linked, "note");
                assertEquals(TextView.VISIBLE, note.getVisibility());
                assertTrue(note.getText().toString().contains("क्रिया चाल चलने की है"));
                for (boolean hold : new boolean[] {false, true}) {
                    reverseChecks += verifyExplicitReverseTouches(linked, words, nounReverse,
                            width, expanded, hold, selection, true);
                }
            }
            linked.clearSelection();
        }
        assertEquals("Both noun words retain word 10 for taps and holds in both layouts and widths", 16, reverseChecks);
    }

    @Test public void juzElevenAndTwelveSelectPreciseHindiPhrases() throws Exception {
        verifyLiteralPhrases(List.of(
                o(9, 119, 2, p("वालो")), o(9, 119, 3, p("ईमान")),
                o(10, 2, 17, p("दर्जा है")), o(10, 2, 18, p("इज़्ज़त का")),
                o(10, 22, 37, p("इससे बचा लिया", "से")), o(10, 22, 38, p("इससे बचा लिया", "इस")),
                o(10, 67, 11, p("इसमें", "में")), o(10, 67, 12, p("इसमें", "इस")),
                o(11, 47, 11, p("जिसकी", "की")), o(11, 120, 13, p("इसमें", "इस")),
                o(12, 18, 13, p("अच्छे ढंग से")), o(12, 25, 5, p("पीछे से", "से")),
                o(12, 25, 6, p("पीछे")), o(12, 26, 14, p("आगे से", "से")),
                o(12, 26, 15, p("आगे")), o(12, 27, 6, p("पीछे")), o(12, 28, 6, p("पीछे"))));
    }

    private static int verifyHindiTouches(LinkedAyahTranslation linked, List<ReadingAlignment.Clause> body,
            List<ReadingAlignment.Clause> opening, List<ContentStore.Word> words, int width,
            boolean requireAllWordsLinked, HindiSelectionProbe hindiSelection) throws Exception {
        return verifyHindiTouches(linked, body, opening, words, width, requireAllWordsLinked, false, hindiSelection);
    }

    private static int verifyHindiTouches(LinkedAyahTranslation linked, List<ReadingAlignment.Clause> body,
            List<ReadingAlignment.Clause> opening, List<ContentStore.Word> words, int width,
            boolean requireAllWordsLinked, boolean expanded, HindiSelectionProbe hindiSelection) throws Exception {
        TextView view = (TextView) privateField(linked, "translation");
        if (expanded) linked.select(words.get(0), true, false);
        int widthSpec = MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY);
        int heightSpec = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);
        List<ReadingAlignment.Clause> clauses = new ArrayList<>(opening);
        clauses.addAll(body);
        int offset = 0, count = 0;
        Pattern hindiWord = Pattern.compile("[\\p{L}\\p{M}\\p{N}]+");
        String[] firstWordId = words.get(0).id.split(":");
        int verseSurah = Integer.parseInt(firstWordId[1]);
        int verseNumber = Integer.parseInt(firstWordId[2]);
        boolean paraThree = verseSurah == 2 && verseNumber >= 253
                || verseSurah == 3 && verseNumber <= 92;
        boolean paraFour = verseSurah == 3 && verseNumber >= 93
                || verseSurah == 4 && verseNumber <= 23;
        boolean paraFive = verseSurah == 4 && verseNumber >= 24 && verseNumber <= 147;
        boolean paraSix = verseSurah == 4 && verseNumber >= 148
                || verseSurah == 5 && verseNumber <= 81;
        boolean paraSeven = verseSurah == 5 && verseNumber >= 82
                || verseSurah == 6 && verseNumber <= 110;
        boolean paraEight = verseSurah == 6 && verseNumber >= 111
                || verseSurah == 7 && verseNumber <= 87;
        boolean paraTen = verseSurah == 8 && verseNumber >= 41
                || verseSurah == 9 && verseNumber <= 92;
        boolean paraEleven = verseSurah == 9 && verseNumber >= 93
                || verseSurah == 10 || verseSurah == 11 && verseNumber <= 5;
        boolean paraFourteen = verseSurah == 15 || verseSurah == 16;
        boolean paraFifteen = verseSurah == 17 || verseSurah == 18 && verseNumber <= 74;
        boolean paraSixteen = verseSurah == 18 && verseNumber >= 75
                || verseSurah == 19 || verseSurah == 20;
        boolean paraSeventeen = verseSurah == 21 || verseSurah == 22;
        boolean paraTwentyOne = verseSurah == 29 && verseNumber >= 46
                || verseSurah >= 30 && verseSurah <= 32 || verseSurah == 33 && verseNumber <= 30;
        boolean paraTwentyThree = verseSurah == 36 && verseNumber >= 28
                || verseSurah == 37 || verseSurah == 38 || verseSurah == 39 && verseNumber <= 31;
        boolean paraTwentyFour = verseSurah == 39 && verseNumber >= 32
                || verseSurah == 40 || verseSurah == 41 && verseNumber <= 46;
        boolean paraTwentySix = verseSurah >= 46 && verseSurah <= 50
                || verseSurah == 51 && verseNumber <= 30;
        boolean paraTwentySeven = verseSurah == 51 && verseNumber >= 31 || verseSurah >= 52 && verseSurah <= 57;
        boolean paraTwentyEight = verseSurah >= 58 && verseSurah <= 66;
        boolean paraTwentyNine = verseSurah >= 67 && verseSurah <= 77;
        boolean paraTwenty = verseSurah == 27 && verseNumber >= 56 || verseSurah == 28
                || verseSurah == 29 && verseNumber <= 45;
        boolean paraNineteen = verseSurah == 25 && verseNumber >= 21 || verseSurah == 26
                || verseSurah == 27 && verseNumber <= 55;
        boolean completeFreshGestures = paraThree || paraFour || paraFive || paraSix || paraSeven || paraEight || paraTen || paraEleven || paraFourteen || paraFifteen || paraSixteen || paraSeventeen || paraNineteen || paraTwenty || paraTwentyOne || paraTwentyThree || paraTwentyFour || paraTwentySix || paraTwentySeven || paraTwentyEight || paraTwentyNine;
        for (int index = 0; index < clauses.size(); index++) {
            boolean afterOpening = !opening.isEmpty() && index == opening.size();
            if (index > 0) offset += expanded || afterOpening ? 2 : 1;
            for (ReadingAlignment.Segment segment : clauses.get(index).hindi) {
                int segmentStart = offset;
                offset += segment.text.length();
                assertEquals(segment.text, view.getText().subSequence(segmentStart, offset).toString());
                if (segment.link == null) {
                    if (paraEleven && segment.continuedFrom != null) {
                        assertTrue("Only the exact reviewed Para 11 earlier-ayah verbs are continued",
                                isReviewedParaElevenContinuation(words, clauses.get(index), segment));
                    }
                    if (requireAllWordsLinked && segment.continuedFrom == null) {
                        assertTrue("Unreviewed unlinked Hindi text: " + segment.text,
                                !hindiWord.matcher(segment.text).find()
                                || isReviewedParaOneImpliedText(words, clauses.get(index), segment)
                                || isReviewedParaFourImpliedText(words, clauses.get(index), segment)
                                || isReviewedParaTwelveImpliedVerb(words, clauses.get(index), segment)
                                || isReviewedParaFifteenImpliedText(words, clauses.get(index), segment)
                                || isReviewedParaNineteenImpliedVerb(words, clauses.get(index), segment)
                                || isReviewedParaTwentyImpliedVerb(words, clauses.get(index), segment)
                                || isReviewedParaTwentyOneImpliedText(words, clauses.get(index), segment)
                                || isReviewedParaTwentyTwoImpliedText(words, clauses.get(index), segment)
                                || isReviewedParaTwentyThreeImpliedText(words, clauses.get(index), segment)
                                || isReviewedParaTwentySixImpliedText(words, clauses.get(index), segment)
                                || isReviewedParaTwentySevenImpliedText(words, clauses.get(index), segment)
                                || isReviewedParaTwentyEightSuppliedConsequent(words, clauses.get(index), segment)
                                || isReviewedParaTwentyNineSuppliedPredicate(words, clauses.get(index), segment));
                    }
                    continue;
                }
                int prefix = !opening.isEmpty() && index >= opening.size() ? 4 : 0;
                ContentStore.Word expected = words.get(prefix + segment.link.firstWord - 1);
                List<ContentStore.Word> expectedArabic = words.subList(prefix + segment.link.firstWord - 1,
                        prefix + segment.link.lastWord);
                if (paraTwentyOne) {
                    boolean reviewedIdiom = verseSurah == 30 && verseNumber == 38
                            && (segment.link.firstWord == 2 || segment.link.firstWord == 6);
                    assertEquals("Every Para 21 reverse target is one word except its two exact reviewed idioms",
                            reviewedIdiom ? 2 : 1, expectedArabic.size());
                    if (reviewedIdiom) assertEquals("The reviewed idiom cannot include another neighbor",
                            segment.link.firstWord + 1, segment.link.lastWord);
                }
                List<String> expectedHindi = clauses.get(index).hindi.stream()
                        .filter(piece -> piece.owners.contains(segment.link))
                        .map(piece -> piece.text.stripLeading()).toList();
                Matcher tokens = hindiWord.matcher(segment.text);
                while (tokens.find()) {
                    for (boolean hold : completeFreshGestures ? new boolean[] {false, true} : new boolean[] {false}) {
                        if (completeFreshGestures) {
                            linked.clearSelection();
                            if (expanded) {
                                ContentStore.Word seed = words.get((words.indexOf(expected) + 1) % words.size());
                                if (paraSix) {
                                    for (ContentStore.Word candidate : words) if (!expectedArabic.contains(candidate)) {
                                        seed = candidate;
                                        break;
                                    }
                                    assertFalse("Fresh Para 6 reverse starts outside the entire target",
                                            expectedArabic.contains(seed));
                                }
                                if (words.size() == 1) {
                                    assertTrue("Only the reviewed Para 27 one-word ayah has no alternative seed", paraTwentySeven);
                                    assertEquals("The sole-word expanded start is exactly 55:64", "Q:55:64:W:1", expected.id);
                                    assertSame("The only available word opens the expanded clause", expected, seed);
                                } else {
                                    assertNotSame("Reviewed reverse starts from a different word", expected, seed);
                                }
                                assertTrue("Reviewed reverse opens the reading clauses", linked.select(seed, true, false));
                            }
                        }
                        view.measure(widthSpec, heightSpec);
                        view.layout(0, 0, view.getMeasuredWidth(), view.getMeasuredHeight());
                        Layout layout = view.getLayout();
                        int start = segmentStart + tokens.start();
                        int line = layout.getLineForOffset(start);
                        int end = Math.min(segmentStart + tokens.end(), layout.getLineVisibleEnd(line));
                        // A soft wrap gives its end caret to the next line. Tap the visible Hindi word on this line.
                        float right = layout.getLineForOffset(end) == line ? layout.getPrimaryHorizontal(end) : layout.getLineRight(line);
                        float x = (layout.getPrimaryHorizontal(start) + right) / 2f
                                + view.getTotalPaddingLeft();
                        float y = (layout.getLineTop(line) + layout.getLineBottom(line)) / 2f + view.getTotalPaddingTop();
                        long time = SystemClock.uptimeMillis();
                        int before = hindiSelection.callbacks;
                        MotionEvent down = MotionEvent.obtain(time, time, MotionEvent.ACTION_DOWN, x, y, 0);
                        try {
                            view.dispatchTouchEvent(down);
                        } finally {
                            down.recycle();
                        }
                        if (hold) org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(
                                java.time.Duration.ofMillis(android.view.ViewConfiguration.getLongPressTimeout()
                                        + android.view.ViewConfiguration.getTapTimeout() + 25L));
                        MotionEvent up = MotionEvent.obtain(time, hold ? SystemClock.uptimeMillis() : time + 35,
                                MotionEvent.ACTION_UP, x, y, 0);
                        try {
                            view.dispatchTouchEvent(up);
                        } finally {
                            up.recycle();
                        }
                        hindiSelection.assertGesture(before, expected, hold,
                                "Complete reverse " + expected.id + " at " + width + " expanded=" + expanded + " hold=" + hold);
                        assertSame(expected.id + " Hindi touch on " + tokens.group(), expected, privateField(linked, "selectedWord"));
                        assertEquals("Only a Hindi hold shows details for " + expected.id, hold, detailsVisible(linked));
                        assertArabicUnderlinedWords((QuranText) privateField(linked, "arabic"), expectedArabic);
                        assertEquals("Reverse Hindi tap paints only its owner's Hindi spans " + expected.id,
                                expectedHindi, selectedHindi(linked));
                        TextView gloss = (TextView) privateField(linked, "gloss");
                        assertTrue("Reverse Hindi tap exposes its owner's meaning " + expected.id,
                                gloss.getText().toString().endsWith("  ·  " + segment.link.gloss));
                        TextView note = (TextView) privateField(linked, "note");
                        assertEquals("Reverse Hindi tap opens the teaching note " + expected.id,
                                TextView.VISIBLE, note.getVisibility());
                        String lesson = segment.link.teacherNote.isEmpty()
                                ? clauses.get(index).note : segment.link.teacherNote;
                        assertTrue("Reverse Hindi tap keeps the owner's lesson " + expected.id,
                                note.getText().toString().contains(lesson));
                        linked.clearSelection();
                        if (expanded) linked.select(words.get(0), true, false);
                    }
                    count++;
                }
            }
        }
        linked.clearSelection();
        return count;
    }

    private static boolean isReviewedParaOneImpliedText(List<ContentStore.Word> words,
            ReadingAlignment.Clause clause, ReadingAlignment.Segment segment) throws Exception {
        // These five supplied Hindi fragments have no separate Arabic word.
        // Keep the traversal strict: both the exact runtime identity and an
        // independent, zero-owner review fixture must agree before accepting one.
        if (words.isEmpty() || clause.links.isEmpty() || segment.link != null
                || !segment.owners.isEmpty() || segment.continuedFrom != null) return false;
        String id = words.get(0).id;
        int first = clause.links.get(0).firstWord, last = clause.links.get(clause.links.size() - 1).lastWord;
        String fixtureText;
        boolean identity;
        switch (id) {
            case "Q:2:63:W:1" -> {
                fixtureText = "तो कहा";
                identity = first == 7 && last == 13 && segment.text.strip().equals("तो कहा, “");
            }
            case "Q:2:93:W:1" -> {
                fixtureText = "तो कहा";
                identity = first == 1 && last == 11 && segment.text.strip().equals("तो कहा, “");
            }
            case "Q:2:97:W:1" -> {
                fixtureText = "वह जाने कि";
                identity = first == 1 && last == 11 && segment.text.strip().equals(fixtureText);
            }
            case "Q:2:127:W:1" -> {
                fixtureText = "उन्होंने कहा";
                identity = first == 1 && last == 10 && segment.text.strip().equals("उन्होंने कहा, “");
            }
            case "Q:2:135:W:1" -> {
                fixtureText = "हम";
                identity = first == 7 && last == 10 && segment.text.strip().equals(fixtureText);
            }
            default -> { return false; }
        }
        if (!identity || !clause.note.contains("अलग")) return false;
        JSONArray cases = reviewedCases("juz-01-word-review-2026-12-10", "neutral-cases.json");
        if (cases.length() != 5) return false;
        String[] parts = id.split(":");
        String ref = parts[1] + ":" + parts[2];
        int matches = 0;
        for (int index = 0; index < cases.length(); index++) {
            JSONObject reviewed = cases.getJSONObject(index);
            if (reviewed.getString("ref").equals(ref)
                    && reviewed.getString("text").equals(fixtureText)
                    && reviewed.getJSONArray("expectedWords").length() == 0
                    && !reviewed.getString("reason").isBlank()) matches++;
        }
        return matches == 1;
    }

    private static boolean isReviewedParaFourImpliedText(List<ContentStore.Word> words,
            ReadingAlignment.Clause clause, ReadingAlignment.Segment segment) {
        if (segment.link != null || !segment.owners.isEmpty() || segment.continuedFrom != null) return false;
        int first = clause.links.get(0).firstWord, last = clause.links.get(clause.links.size() - 1).lastWord;
        return switch (words.get(0).id) {
            case "Q:3:106:W:1" -> first == 6 && last == 12
                    && segment.text.equals("उनसे कहा जाएगा, “")
                    && clause.note.contains("अरबी में अगला सवाल सीधे शुरू होता है");
            case "Q:4:11:W:1" -> first == 49 && last == 55
                    && segment.text.equals("यह बँटवारा ")
                    && clause.note.contains("यह किसी एक अलग अरबी शब्द का अर्थ नहीं है");
            case "Q:4:12:W:1" -> first == 74 && last == 82
                    && segment.text.equals("यह बँटवारा ")
                    && clause.note.contains("यह अलग अरबी शब्द का अर्थ नहीं है");
            case "Q:4:23:W:1" -> first == 20 && last == 28 && segment.text.equals("और ")
                    && clause.note.contains("वहाँ अलग अरबी वाव नहीं है")
                    || first == 29 && last == 36 && segment.text.equals("उनकी बेटियों से निकाह करने में ")
                    && clause.note.contains("हिंदी में संदर्भ स्पष्ट करने के लिए जोड़ा गया है");
            default -> false;
        };
    }

    private static boolean isReviewedParaTwelveImpliedVerb(List<ContentStore.Word> words,
            ReadingAlignment.Clause clause, ReadingAlignment.Segment segment) {
        // 11:50/61/84 each elide a new إرسال verb. وَإِلَى means only
        // "and ... towards"; assigning "we sent" to it invents a word meaning.
        // These six exact supplied fragments have their own independent
        // fixtures, grammatical notes and neutral tap/hold checks. Every other
        // Hindi lexical fragment retains the strict complete-traversal gate.
        String id = words.get(0).id;
        boolean reviewedVerse = id.equals("Q:11:50:W:1") || id.equals("Q:11:61:W:1")
                || id.equals("Q:11:84:W:1");
        return reviewedVerse && clause.links.get(0).firstWord == 1
                && clause.links.get(clause.links.size() - 1).lastWord == 4
                && (segment.text.strip().equals("हमने") || segment.text.strip().equals("भेजा।"))
                && clause.note.contains("हमने") && clause.note.contains("भेजा")
                && clause.note.contains("अलग") && clause.note.contains("अरबी शब्द");
    }

    private static boolean isReviewedParaFifteenImpliedText(List<ContentStore.Word> words,
            ReadingAlignment.Clause clause, ReadingAlignment.Segment segment) {
        // The Arabic does not contain these three supplied predicates. Keep the
        // exception exact: verse, clause, full source fragment and explanation.
        // The focused fixtures test every lexical token in five reader states.
        if (segment.link != null || !segment.owners.isEmpty() || segment.continuedFrom != null) return false;
        int first = clause.links.get(0).firstWord, last = clause.links.get(clause.links.size() - 1).lastWord;
        return switch (words.get(0).id) {
            case "Q:17:7:W:1" -> first == 8 && last == 19
                    && segment.text.equals("हमने उन्हें भेजा ")
                    && clause.note.contains("भेजने की क्रिया अलग से नहीं लिखी है");
            case "Q:17:87:W:1" -> first == 1 && last == 4
                    && segment.text.equals("इस पैगाम का बना रहना ")
                    && clause.note.contains("यह रहमत का शब्दार्थ नहीं है");
            case "Q:18:48:W:1" -> first == 5 && last == 10
                    && segment.text.equals("उनसे कहा जाएगा, “")
                    && clause.note.contains("कहने की क्रिया अलग से नहीं है");
            default -> false;
        };
    }

    private static boolean isReviewedParaNineteenImpliedVerb(List<ContentStore.Word> words,
            ReadingAlignment.Clause clause, ReadingAlignment.Segment segment) {
        // Only these three explicitly reviewed remembering directives supply
        // an absent Arabic verb. Their actual Arabic time/name fragments keep
        // exact local owners, and dedicated tests require visible explanations
        // and no-op taps/holds from clear, selected and held reader states.
        if (segment.link != null || !segment.owners.isEmpty() || segment.continuedFrom != null) return false;
        int first = clause.links.get(0).firstWord, last = clause.links.get(clause.links.size() - 1).lastWord;
        boolean exact = switch (words.get(0).id) {
            case "Q:26:10:W:1" -> first == 1 && last == 8 && segment.text.equals("याद करो ");
            case "Q:27:7:W:1" -> first == 1 && last == 7 && segment.text.equals("याद करो ");
            case "Q:27:54:W:1" -> first == 1 && last == 8 && segment.text.equals("याद करो, ");
            default -> false;
        };
        return exact && clause.note.contains("याद करो") && clause.note.contains("अलग अरबी शब्द");
    }

    private static boolean isReviewedParaTwentyImpliedVerb(List<ContentStore.Word> words,
            ReadingAlignment.Clause clause, ReadingAlignment.Segment segment) {
        if (isReviewedParaTwentyReminder(words, clause, segment)) return true;
        String fragment = segment.text.strip();
        boolean suppliedVerb = switch (words.get(0).id) {
            case "Q:29:36:W:1" -> fragment.equals("भेजा।");
            case "Q:29:38:W:1", "Q:29:39:W:1" -> fragment.equals("तबाह किया।");
            default -> false;
        };
        return suppliedVerb && clause.links.get(0).firstWord == 1
                && clause.note.contains("अलग अरबी शब्द");
    }

    private static boolean isReviewedParaTwentyReminder(List<ContentStore.Word> words,
            ReadingAlignment.Clause clause, ReadingAlignment.Segment segment) {
        // The supplied remember verb is absent from these eight Arabic clauses.
        // Enumerate exact identities, clause boundaries and source fragments;
        // never excuse another unlinked Hindi word by a general text match.
        if (segment.link != null || !segment.owners.isEmpty() || segment.continuedFrom != null) return false;
        int first = clause.links.get(0).firstWord, last = clause.links.get(clause.links.size() - 1).lastWord;
        boolean exact = switch (words.get(0).id) {
            case "Q:27:83:W:1" -> first == 1 && last == 9 && segment.text.equals("याद करो ");
            case "Q:27:87:W:1" -> first == 1 && last == 4 && segment.text.equals("याद करो ");
            case "Q:28:62:W:1", "Q:28:74:W:1" -> first == 1 && last == 8 && segment.text.equals("याद करो ");
            case "Q:28:65:W:1" -> first == 1 && last == 6 && segment.text.equals("याद करो ");
            case "Q:28:76:W:1" -> first == 19 && last == 24 && segment.text.equals("याद करो, ");
            case "Q:29:16:W:1" -> first == 1 && last == 7 && segment.text.equals("याद करो, ");
            case "Q:29:28:W:1" -> first == 1 && last == 14 && segment.text.equals("याद करो, ");
            default -> false;
        };
        return exact && clause.note.contains("याद करो") && clause.note.contains("अलग अरबी शब्द");
    }

    private static boolean isReviewedParaTwentyNineSuppliedPredicate(List<ContentStore.Word> words,
            ReadingAlignment.Clause clause, ReadingAlignment.Segment segment) {
        // إِلَّا means "except/but". The supplied duty predicate in 72:23
        // explains the preceding exception; it must not masquerade as that
        // particle's lexical meaning. This exact phrase has its own no-op
        // tap/hold test. All other lexical fragments retain the strict gate.
        return words.get(0).id.equals("Q:72:23:W:1")
                && clause.links.get(0).firstWord == 1
                && clause.links.get(clause.links.size() - 1).lastWord == 5
                && segment.text.strip().equals("मेरे ज़िम्मे है।")
                && clause.note.contains("अलग अरबी शब्द");
    }

    private static boolean isReviewedParaTwentyEightSuppliedConsequent(List<ContentStore.Word> words,
            ReadingAlignment.Clause clause, ReadingAlignment.Segment segment) {
        // 66:4 supplies the understood consequence of the repentance condition.
        // These three Hindi words have no independent Arabic source word. Only
        // this exact explained fragment is neutral; a dedicated test checks
        // fresh taps/holds from clear, selected and held states.
        return words.get(0).id.equals("Q:66:4:W:1")
                && clause.links.get(0).firstWord == 1
                && clause.links.get(clause.links.size() - 1).lastWord == 7
                && segment.text.equals("तो बेहतर है, ")
                && clause.note.contains("शर्त का परिणाम अरबी में छोड़ा गया है")
                && clause.note.contains("किसी पास के अरबी शब्द से नहीं");
    }

    private static boolean isReviewedParaTwentyOneImpliedText(List<ContentStore.Word> words,
            ReadingAlignment.Clause clause, ReadingAlignment.Segment segment) {
        // Three independently read Hindi additions express an unwritten
        // imperative, an understood endorsement and an understood consequence.
        // None may acquire a neighboring Arabic owner. No other lexical fragment
        // is exempt from the exhaustive Para 21 reverse traversal.
        if (segment.link != null || !segment.owners.isEmpty() || segment.continuedFrom != null) return false;
        String id = words.get(0).id;
        int first = clause.links.get(0).firstWord;
        int last = clause.links.get(clause.links.size() - 1).lastWord;
        if (id.equals("Q:30:30:W:1")) {
            return first == 5 && last == 10 && segment.text.equals("रहो ")
                    && clause.links.get(0).teacherNote.contains("हिंदी रहो के लिए अलग अरबी क्रिया नहीं है");
        }
        if (id.equals("Q:30:35:W:1")) {
            return first == 1 && last == 10 && segment.text.equals("सही ")
                    && clause.note.contains("उसका अलग अरबी शब्द नहीं है")
                    && clause.links.stream().anyMatch(link -> link.firstWord == 7 && link.lastWord == 7
                            && link.teacherNote.contains("“सही” समझाया गया संदर्भ है, इसका शब्दार्थ नहीं"));
        }
        return id.equals("Q:30:41:W:1") && first == 1 && last == 15 && segment.text.equals("अंजाम ")
                && clause.note.contains("अंजाम का अलग अरबी शब्द नहीं है")
                && clause.links.stream().anyMatch(link -> link.firstWord == 10 && link.lastWord == 10
                        && link.teacherNote.contains("अंजाम का अलग अरबी शब्द नहीं है"));
    }

    private static boolean isReviewedParaTwentyTwoImpliedText(List<ContentStore.Word> words,
            ReadingAlignment.Clause clause, ReadingAlignment.Segment segment) {
        // These five additions complete Arabic ellipses. They are not meanings
        // of nearby nouns, prepositions or interrogatives. No other lexical
        // fragment is exempt from the exhaustive Hindi traversal.
        String fragment = segment.text.strip().replaceAll("[।?!,;]+$", "");
        String expected = switch (words.get(0).id) {
            case "Q:33:37:W:1" -> "निकाह करने";
            case "Q:33:53:W:1" -> "कहने";
            case "Q:33:55:W:1" -> "पर्दा न करने में";
            case "Q:34:12:W:1" -> "वश में किया";
            case "Q:35:8:W:1" -> "सही राह वाले जैसा हो सकता है";
            default -> "";
        };
        int first = switch (words.get(0).id) {
            case "Q:33:37:W:1" -> 26;
            case "Q:33:53:W:1" -> 27;
            default -> 1;
        };
        int last = switch (words.get(0).id) {
            case "Q:33:37:W:1" -> 44;
            case "Q:33:53:W:1" -> 38;
            case "Q:33:55:W:1" -> 21;
            case "Q:34:12:W:1" -> 6;
            case "Q:35:8:W:1" -> 7;
            default -> -1;
        };
        return !expected.isEmpty() && fragment.equals(expected)
                && segment.link == null && segment.owners.isEmpty() && segment.continuedFrom == null
                && clause.links.get(0).firstWord == first
                && clause.links.get(clause.links.size() - 1).lastWord == last
                && clause.note.contains(expected) && clause.note.contains("अलग अरबी शब्द")
                && (!words.get(0).id.equals("Q:33:55:W:1") || clause.note.contains("33:53"));
    }

    @Test public void regressionTapsForJuzSeventeenThroughTwenty() throws Exception {
        for (int width : new int[] {360, 510}) {
            verifyTraversal(21, 1, 29, 45, 902, 10249, 36, width);
        }
    }

    @Test public void productionTapsForEveryJuzTwentyOneAndTwentyTwoWord() throws Exception {
        for (int width : new int[] {360, 510}) {
            verifyTraversal(29, 46, 33, 30, 178, 2582, 16, width, true);
            verifyTraversal(33, 31, 36, 27, 169, 2638, 12, width, true);
        }
    }

    @Test public void juzTwentyOneReviewedLiteralTargetsAtBothWidths() throws Exception {
        verifyReviewedLiteralTargets("juz-21-deep-review-2026-12-09", 21, 21);
    }

    @Test public void juzTwentyOneIndependentReverseTargetsAtBothWidthsAndLayouts() throws Exception {
        verifyReviewedReverseTargets("juz-21-deep-review-2026-12-09", 21, 21);
    }

    @Test public void juzTwentyOneReviewedWordMeaningsAtBothWidths() throws Exception {
        verifyReviewedWordMeanings("juz-21-deep-review-2026-12-09", 21, 21, "meaning-cases.json");
    }

    @Test public void juzTwentyOneContinuedPraiseOpensItsExactEarlierWords() throws Exception {
        // Keep the details fallback when the prior ayah is not on this page.
        verifyReviewedContinuations("juz-21-deep-review-2026-12-09", 21, 21);
        verifyJuzTwentyOneConnectedPraise();
    }

    private void verifyJuzTwentyOneConnectedPraise() throws Exception {
        Context context = contextWithAssets();
        EasyHindiStore store = new EasyHindiStore(context);
        Appearance appearance = new Appearance();
        appearance.reducedEffects = true;
        Ayah sourceAyah = ayah(30, 17), continuedAyah = ayah(30, 18);
        List<ContentStore.Word> sourceWords = words(sourceAyah), continuedWords = words(continuedAyah);
        // These four Hindi lexical targets are independently read continuations:
        // praise comes from subhana (1), and its possessive refers to Allah (2).
        String[][] cases = {{"1", "पाकी बयान करो", "पाकी बयान करो"}, {"2", "अल्लाह की", "उसकी"}};
        int arabicChecks = 0, hindiChecks = 0;
        try (var controller = org.robolectric.Robolectric.buildActivity(android.app.Activity.class).setup().visible()) {
            for (int width : new int[] {360, 510}) {
                QuranText sourceArabic = reader(sourceAyah, sourceWords, (word, owner) -> fail("Unexpected source fallback"), width);
                QuranText continuedArabic = reader(continuedAyah, continuedWords, (word, owner) -> fail("Unexpected continued fallback"), width);
                HindiSelectionProbe probe = new HindiSelectionProbe();
                AtomicReference<LinkedAyahTranslation> active = new AtomicReference<>();
                // The real reader clears the previously active ayah when a different
                // ayah receives a word selection. Keep that behavior in this pair.
                LinkedAyahTranslation.Selection selection = (owner, word, fromArabic, hold) -> {
                    LinkedAyahTranslation previous = active.get();
                    if (previous != null && previous != owner) previous.clearSelection();
                    probe.choose(owner, word, fromArabic, hold);
                    active.set(owner);
                };
                LinkedAyahTranslation source = LinkedAyahTranslation.create(context, sourceArabic, sourceWords,
                        store.clauses(30, 17), List.of(), appearance, false, selection,
                        details -> fail("Unexpected source details"));
                LinkedAyahTranslation continued = LinkedAyahTranslation.create(context, continuedArabic, continuedWords,
                        store.clauses(30, 18), List.of(), appearance, false, selection,
                        details -> fail("Unexpected continued details"));
                assertNotNull(source); assertNotNull(continued);
                // View.postDelayed queues callbacks until attachment. Attach both
                // actual reader panels so Arabic long presses use Android's real
                // delayed callback instead of being released as ordinary taps.
                android.widget.LinearLayout panel = new android.widget.LinearLayout(controller.get());
                panel.setOrientation(android.widget.LinearLayout.VERTICAL);
                for (android.view.View view : List.of(sourceArabic, source, continuedArabic, continued)) {
                    panel.addView(view, new android.widget.LinearLayout.LayoutParams(width,
                            android.view.ViewGroup.LayoutParams.WRAP_CONTENT));
                }
                controller.get().setContentView(panel);
                org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
                assertTrue("The source Arabic view receives real delayed touch callbacks", sourceArabic.isAttachedToWindow());
                assertTrue("The continued Arabic view is on the same actual window", continuedArabic.isAttachedToWindow());
                continued.setContinuationListener(target -> fail("A displayed source must select inline: " + target));
                continued.connectContinuationFrom(source);
                TextView sourceHindi = (TextView) privateField(source, "translation");
                TextView continuedHindi = (TextView) privateField(continued, "translation");
                ContentStore.Word neighbor = sourceWords.get(2);
                assertEquals("The clearing neighbor is the independent time word", "Q:30:17:W:3", neighbor.id);
                for (String[] oracle : cases) {
                    ContentStore.Word expected = sourceWords.get(Integer.parseInt(oracle[0]) - 1);
                    for (boolean expanded : new boolean[] {false, true}) for (boolean hold : new boolean[] {false, true}) {
                        source.clearSelection(); continued.clearSelection(); active.set(null);
                        if (expanded) selection.choose(source, neighbor, true, false);
                        int callbacks = probe.totalCallbacks;
                        touchJuzTwentyOneSourceWord(sourceAyah, expected, sourceArabic, hold);
                        assertEquals("One fresh Arabic gesture selects its source", callbacks + 1, probe.totalCallbacks);
                        assertSame(expected, privateField(source, "selectedWord"));
                        assertArabicUnderlinedWords(sourceArabic, List.of(expected));
                        assertHindiFragment(source, sourceHindi, "अल्लाह की पाकी बयान करो", oracle[1]);
                        assertHindiFragment(continued, continuedHindi, "तब भी उसकी पाकी बयान करो", oracle[2]);
                        assertNull("Arabic selection in the source never invents a local continued word",
                                privateField(continued, "selectedWord"));
                        assertEquals("Only a source hold shows source details", hold, detailsVisible(source));
                        tapArabicNoteFixture(sourceAyah, neighbor, sourceArabic);
                        assertTrue("The neighboring source word clears all continued Hindi paint",
                                selectedHindiCharacters(continued).isEmpty());
                        source.clearSelection();
                        assertTrue("Source clear keeps the continued Hindi clear", selectedHindiCharacters(continued).isEmpty());
                        arabicChecks++;

                        for (String token : oracle[2].split(" ")) {
                            source.clearSelection(); continued.clearSelection(); active.set(null);
                            if (expanded) selection.choose(continued, continuedWords.get(0), true, false);
                            int hindiCallbacks = probe.callbacks;
                            callbacks = probe.totalCallbacks;
                            touchHindiFragment(continuedHindi, "तब भी उसकी पाकी बयान करो", token, hold, width);
                            probe.assertGesture(hindiCallbacks, expected, hold,
                                    "30:18 connected " + token + " at " + width + " expanded=" + expanded);
                            assertEquals("Exactly one callback goes to the earlier source", callbacks + 1, probe.totalCallbacks);
                            assertSame(expected, privateField(source, "selectedWord"));
                            assertArabicUnderlinedWords(sourceArabic, List.of(expected));
                            assertHindiFragment(source, sourceHindi, "अल्लाह की पाकी बयान करो", oracle[1]);
                            assertHindiFragment(continued, continuedHindi, "तब भी उसकी पाकी बयान करो", oracle[2]);
                            assertNull("The continued gesture leaves no local selected word", privateField(continued, "selectedWord"));
                            assertEquals("The continued gesture leaves no local Arabic underline", -1,
                                    privateField(continuedArabic, "linkedStart"));
                            assertEquals("Only the continued hold shows earlier source details", hold,
                                    detailsVisible(source));
                            LinkedAyahTranslation.DetailsSelection details = source.detailsSelection();
                            assertNotNull("The source details remain exact", details);
                            assertEquals("No neighboring source word enters details", List.of(expected), details.words);
                            assertTrue("The selected source note explains its later continuation",
                                    ((TextView) privateField(source, "note")).getText().toString().contains("30:18"));
                            tapArabicNoteFixture(sourceAyah, neighbor, sourceArabic);
                            assertTrue("A different Arabic word removes the continued highlight",
                                    selectedHindiCharacters(continued).isEmpty());
                            source.clearSelection();
                            assertTrue("Clearing the earlier source removes continued paint", selectedHindiCharacters(continued).isEmpty());
                            hindiChecks++;
                        }
                    }
                }
                source.clearSelection(); continued.clearSelection();
            }
        }
        assertEquals("Two source words, two widths, two starting layouts and tap/hold", 16, arabicChecks);
        assertEquals("Four continued Hindi words, two widths, two starting layouts and tap/hold", 32, hindiChecks);
        System.out.printf("Para 21 connected continuation: %d Arabic and %d Hindi tap/hold gestures, exact two-ayah paint and neighbor clearing%n",
                arabicChecks, hindiChecks);
    }

    private static void touchJuzTwentyOneSourceWord(Ayah ayah, ContentStore.Word word,
            QuranText arabic, boolean hold) {
        if (!hold) {
            tapArabicNoteFixture(ayah, word, arabic);
            return;
        }
        assertTrue("Arabic hold requires a real attached view", arabic.isAttachedToWindow());
        Layout layout = arabic.getLayout();
        int first = start(ayah, word), line = layout.getLineForOffset(first);
        RectF bounds = new RectF();
        assertTrue("The continued-source Arabic hold has a glyph box", new RoundedTextHighlight(arabic.getContext())
                .boundsForLine(layout, first, Math.min(end(ayah, word), layout.getLineVisibleEnd(line)), line, bounds));
        float x = bounds.centerX() + arabic.getTotalPaddingLeft();
        float y = (layout.getLineTop(line) + layout.getLineBottom(line)) / 2f + arabic.getTotalPaddingTop();
        long time = SystemClock.uptimeMillis();
        MotionEvent down = MotionEvent.obtain(time, time, MotionEvent.ACTION_DOWN, x, y, 0);
        try { assertTrue("Source hold down is handled", arabic.onTouchEvent(down)); }
        finally { down.recycle(); }
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(
                java.time.Duration.ofMillis(android.view.ViewConfiguration.getLongPressTimeout()
                        + android.view.ViewConfiguration.getTapTimeout() + 25L));
        MotionEvent up = MotionEvent.obtain(time, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, x, y, 0);
        try { assertTrue("Source hold release is handled", arabic.onTouchEvent(up)); }
        finally { up.recycle(); }
    }

    @Test public void juzTwentyOneOpeningWordsKeepTheirOwnIdentities() throws Exception {
        verifyOpeningBismillah(30, 33);
    }

    @Test public void juzTwentyOneSuppliedImperativePreservesSelectionAndPinState() throws Exception {
        JSONArray cases = reviewedCases("juz-21-deep-review-2026-12-09", "neutral-cases.json");
        assertEquals("Exactly three independently reviewed supplied Hindi words in Para 21", 3, cases.length());
        Context context = contextWithAssets();
        EasyHindiStore store = new EasyHindiStore(context);
        Set<String> seen = new HashSet<>();
        int checks = 0;
        for (int index = 0; index < cases.length(); index++) {
            JSONObject oracle = cases.getJSONObject(index);
            String ref = oracle.getString("ref");
            assertTrue("Each supplied word has its own exact reviewed ayah", seen.add(ref));
            String expectedText = switch (ref) {
                case "30:30" -> "रहो";
                case "30:35" -> "सही";
                case "30:41" -> "अंजाम";
                default -> throw new AssertionError("Unreviewed supplied Hindi: " + ref);
            };
            int notePosition = switch (ref) { case "30:30" -> 5; case "30:35" -> 7; default -> 10; };
            // Exact Arabic words on both sides of each supplied fragment:
            // fitrah/allati, bima/kanu, and the tasting verb/ba'da.
            int[] seeds = switch (ref) {
                case "30:30" -> new int[] {5, 7};
                case "30:35" -> new int[] {7, 8};
                default -> new int[] {10, 11};
            };
            assertEquals("Exact independently reviewed supplied Hindi", expectedText, oracle.getString("text"));
            assertEquals("The explanation belongs to the independently reviewed word card",
                    notePosition, oracle.getInt("noteWord"));
            int number = Integer.parseInt(ref.split(":")[1]);
            Ayah ayah = ayah(30, number);
            List<ContentStore.Word> words = words(ayah);
            List<ReadingAlignment.Clause> clauses = store.clauses(30, number);
            long reviewed = clauses.stream().flatMap(clause -> clause.hindi.stream()
                    .filter(segment -> isReviewedParaTwentyOneImpliedText(words, clause, segment))).count();
            assertEquals("One exact explained neutral segment is published in " + ref, 1, reviewed);
            for (int width : new int[] {360, 510}) {
                QuranText arabic = reader(ayah, words, (word, owner) -> fail("Unexpected neutral fallback"), width);
                HindiSelectionProbe selection = new HindiSelectionProbe();
                LinkedAyahTranslation linked = LinkedAyahTranslation.create(context, arabic, words,
                        clauses, List.of(), new Appearance(), false, selection,
                        details -> fail("Supplied Hindi cannot open details"));
                assertNotNull(linked);
                linked.setContinuationListener(target -> fail("Supplied Hindi has no earlier source word"));
                ContentStore.Word explainedWord = words.stream().filter(word -> word.position == notePosition
                        && word.id.contains(":W:")).findFirst().orElseThrow();
                assertTrue(linked.select(explainedWord, true, false));
                assertTrue("The actual word card explains the supplied Hindi",
                        ((TextView) privateField(linked, "note")).getText().toString().contains(oracle.getString("noteContains")));
                TextView hindi = (TextView) privateField(linked, "translation");
                for (int state = 0; state < 5; state++) for (boolean hold : new boolean[] {false, true}) {
                    linked.clearSelection();
                    boolean initialHold = state > 2;
                    if (state != 0) {
                        int position = seeds[(state - 1) % 2];
                        ContentStore.Word seed = words.stream().filter(word -> word.position == position
                                && word.id.contains(":W:")).findFirst().orElseThrow();
                        assertTrue(linked.select(seed, true, initialHold));
                    }
                    String fragment = oracle.getString("text");
                    int first = hindiFragmentStart(hindi, oracle.getString("anchor"), fragment);
                    Spanned rendered = (Spanned) hindi.getText();
                    for (ClickableSpan span : rendered.getSpans(first, first + fragment.length(), ClickableSpan.class)) {
                        assertFalse("Supplied Hindi has no clickable Arabic owner",
                                rendered.getSpanStart(span) < first + fragment.length()
                                        && rendered.getSpanEnd(span) > first);
                    }
                    Object beforeWord = privateField(linked, "selectedWord");
                    Set<Integer> beforeHindi = selectedHindiCharacters(linked);
                    Set<Integer> suppliedCharacters = new HashSet<>();
                    addMeaningCharacters(suppliedCharacters, hindi.getText().toString(), first, first + fragment.length());
                    assertTrue("Neither neighbor paints the supplied Hindi",
                            beforeHindi.stream().noneMatch(suppliedCharacters::contains));
                    Object beforeStart = privateField(arabic, "linkedStart");
                    Object beforeEnd = privateField(arabic, "linkedEnd");
                    int beforeCallbacks = selection.totalCallbacks;
                    touchHindiFragment(hindi, oracle.getString("anchor"), fragment, hold, width);
                    String label = ref + " supplied " + fragment + " at " + width + " state=" + state + " hold=" + hold;
                    assertEquals(label + " emits no callback", beforeCallbacks, selection.totalCallbacks);
                    assertSame(label + " preserves the selected word", beforeWord, privateField(linked, "selectedWord"));
                    assertEquals(label + " preserves Hindi paint", beforeHindi, selectedHindiCharacters(linked));
                    assertEquals(label + " preserves Arabic start", beforeStart, privateField(arabic, "linkedStart"));
                    assertEquals(label + " preserves Arabic end", beforeEnd, privateField(arabic, "linkedEnd"));
                    assertEquals(label + " preserves the details visibility", initialHold, detailsVisible(linked));
                    checks++;
                }
                linked.clearSelection();
            }
        }
        assertEquals("The neutral inventory cannot spread beyond its three exact ayahs",
                Set.of("30:30", "30:35", "30:41"), seen);
        assertEquals("Three supplied words, two widths, five selection states and both gestures", 60, checks);
        System.out.println("Para 21 supplied Hindi preserved selection, paint and details visibility: " + checks);
    }

    @Test public void juzTwentyTwoReviewedLiteralTargetsAtBothWidths() throws Exception {
        verifyReviewedLiteralTargets("juz-22-deep-review-2026-12-08", 22, 22);
    }

    @Test public void juzTwentyTwoIndependentReverseTargetsAtBothWidthsAndLayouts() throws Exception {
        verifyReviewedReverseTargets("juz-22-deep-review-2026-12-08", 22, 22);
    }

    @Test public void juzTwentyTwoReviewedWordMeaningsAtBothWidths() throws Exception {
        verifyReviewedWordMeanings("juz-22-deep-review-2026-12-08", 22, 22);
    }

    @Test public void juzTwentyTwoFreshRereadLiteralTargetsAtBothWidths() throws Exception {
        // Full selected-character equality rejects every unlisted neighboring fragment.
        verifyReviewedLiteralTargets(PARA_22_FRESH_REREAD, 22, 22);
    }

    @Test public void juzTwentyTwoFreshRereadReverseTargetsAtBothWidthsAndLayouts() throws Exception {
        // Every tap and hold must return its independently specified Arabic identity,
        // exact underline, Hindi paint and word details in both layouts and widths.
        verifyReviewedReverseTargets(PARA_22_FRESH_REREAD, 22, 22);
    }

    @Test public void juzTwentyTwoFreshRereadWordCardsAtBothWidths() throws Exception {
        // Every changed effective card has a separately read base/context/note oracle.
        verifyReviewedWordMeanings(PARA_22_FRESH_REREAD, 22, 22);
    }

    @Test public void juzTwentyTwoFreshRereadClausesKeepVocativesAndSharedSubjects() throws Exception {
        JSONArray cases = reviewedCases(PARA_22_FRESH_REREAD, "clause-cases.json");
        assertEquals("Six independently read complete-clause corrections", 6, cases.length());
        Context context = contextWithAssets();
        EasyHindiStore store = new EasyHindiStore(context);
        assertTrue("Shipped Hindi assets are available", store.available());
        Appearance theme = new Appearance();
        theme.reducedEffects = true;
        int boundaryTaps = 0;
        for (int width : new int[] {360, 510}) for (int i = 0; i < cases.length(); i++) {
            JSONObject oracle = cases.getJSONObject(i);
            String[] ref = oracle.getString("ref").split(":");
            int surah = Integer.parseInt(ref[0]), number = Integer.parseInt(ref[1]);
            assertTrue("Fresh clause case is inside Para 22", inTanzilJuzRange(22, 22, surah, number));
            Ayah ayah = ayah(surah, number);
            List<ContentStore.Word> words = words(ayah);
            List<ReadingAlignment.Clause> clauses = store.clauses(surah, number);
            JSONArray ranges = oracle.getJSONArray("ranges");
            assertEquals("Complete reviewed clause inventory " + ayah.id, ranges.length(), clauses.size());
            QuranText arabic = reader(ayah, words, (word, owner) -> fail("Unexpected source fallback"), width);
            LinkedAyahTranslation linked = LinkedAyahTranslation.create(context, arabic, words,
                    clauses, List.of(), theme, false,
                    (owner, word, fromArabic, hold) -> owner.select(word, fromArabic, hold),
                    details -> fail("Unexpected details action"));
            assertNotNull(ayah.id, linked);
            List<String> paragraphs = clauses.stream().map(clause -> clause.hindi.stream()
                    .map(segment -> segment.text).collect(java.util.stream.Collectors.joining())).toList();
            TextView hindi = (TextView) privateField(linked, "translation");
            assertEquals("Collapsed layout keeps the complete reviewed paragraph " + ayah.id,
                    store.text(ayah.id), hindi.getText().toString());
            for (int c = 0; c < ranges.length(); c++) {
                JSONArray range = ranges.getJSONArray(c);
                assertEquals("Each independent range has first and last positions", 2, range.length());
                int firstPosition = range.getInt(0), lastPosition = range.getInt(1);
                ReadingAlignment.Clause clause = clauses.get(c);
                assertEquals("Reviewed clause starts with its vocative or connected subject " + ayah.id,
                        firstPosition, clause.links.get(0).firstWord);
                assertEquals("Reviewed clause includes its complete message or shared predicate " + ayah.id,
                        lastPosition, clause.links.get(clause.links.size() - 1).lastWord);
                ContentStore.Word first = words.stream().filter(word -> word.id.contains(":W:")
                        && word.position == firstPosition).findFirst().orElseThrow();
                ContentStore.Word last = words.stream().filter(word -> word.id.contains(":W:")
                        && word.position == lastPosition).findFirst().orElseThrow();
                for (ContentStore.Word word : List.of(first, last))
                    for (boolean expandedStart : new boolean[] {false, true}) {
                        linked.clearSelection();
                        if (expandedStart) assertTrue("Start from a different selected word",
                                linked.select(words.get((words.indexOf(word) + 1) % words.size()), true, false));
                        Layout layout = arabic.getLayout();
                        int wordStart = start(ayah, word), line = layout.getLineForOffset(wordStart);
                        RectF bounds = new RectF();
                        assertTrue(new RoundedTextHighlight(context).boundsForLine(layout, wordStart,
                                Math.min(end(ayah, word), layout.getLineVisibleEnd(line)), line, bounds));
                        assertTrue("Fresh clause boundary tap " + word.id, tap(arabic, line, bounds.centerX()));
                        assertSame("Only the touched Arabic word is selected", word, privateField(linked, "selectedWord"));
                        assertArabicUnderlinedWords(arabic, List.of(word));
                        assertEquals("Clause paint starts at the independently read boundary",
                                start(ayah, first), privateField(arabic, "clauseStart"));
                        assertEquals("Clause paint ends at the independently read boundary",
                                end(ayah, last), privateField(arabic, "clauseEnd"));
                        assertEquals("Expanded layout preserves all reviewed clauses",
                                String.join("\n\n", paragraphs), hindi.getText().toString());
                        assertEquals("Selected clause explanation remains visible", TextView.VISIBLE,
                                ((TextView) privateField(linked, "note")).getVisibility());
                        boundaryTaps++;
                    }
            }
            linked.clearSelection();
        }
        assertEquals("Nineteen clauses, both boundaries, both starting layouts and both widths", 152, boundaryTaps);
        System.out.println("Para 22 fresh clauses: " + boundaryTaps + " exact native boundary taps");
    }

    @Test public void juzTwentyTwoSuppliedContextIgnoresTapsAndHoldsAtBothWidths() throws Exception {
        // Independent Arabic reading found exactly these five ellipses. The
        // expected text is deliberately not inferred from unlinked runtime spans.
        record SuppliedCase(int surah, int ayah, String phrase) {}
        List<SuppliedCase> cases = List.of(
                new SuppliedCase(33, 37, "निकाह करने"),
                new SuppliedCase(33, 53, "कहने"),
                new SuppliedCase(33, 55, "पर्दा न करने में"),
                new SuppliedCase(34, 12, "वश में किया"),
                new SuppliedCase(35, 8, "सही राह वाले जैसा हो सकता है"));
        Context context = contextWithAssets();
        EasyHindiStore store = new EasyHindiStore(context);
        assertTrue("Shipped Hindi assets are available", store.available());
        Appearance theme = new Appearance();
        theme.reducedEffects = true;
        int checks = 0;
        for (int width : new int[] {360, 510}) for (SuppliedCase oracle : cases) {
            assertTrue("Reviewed ellipsis is inside Para 22",
                    inTanzilJuzRange(22, 22, oracle.surah, oracle.ayah));
            Ayah ayah = ayah(oracle.surah, oracle.ayah);
            List<ContentStore.Word> words = words(ayah);
            List<ReadingAlignment.Clause> clauses = store.clauses(oracle.surah, oracle.ayah);
            int found = 0;
            for (ReadingAlignment.Clause clause : clauses) {
                for (ReadingAlignment.Segment segment : clause.hindi) {
                    if (!segment.text.contains(oracle.phrase)) continue;
                    assertTrue("Only the exact independently reviewed ellipsis is neutral in " + ayah.id,
                            isReviewedParaTwentyTwoImpliedText(words, clause, segment));
                    found++;
                }
            }
            assertEquals("Exactly one documented contextual fragment in " + ayah.id, 1, found);
            QuranText arabic = reader(ayah, words, (word, owner) -> fail("Unexpected source fallback"), width);
            HindiSelectionProbe selection = new HindiSelectionProbe();
            LinkedAyahTranslation linked = LinkedAyahTranslation.create(context, arabic, words,
                    clauses, List.of(), theme, false, selection,
                    details -> fail("Supplied context opened word details"));
            assertNotNull(ayah.id, linked);
            List<String> opened = new ArrayList<>();
            linked.setContinuationListener(opened::add);
            TextView hindi = (TextView) privateField(linked, "translation");
            for (boolean expanded : new boolean[] {false, true}) {
                for (boolean hold : new boolean[] {false, true}) {
                    Matcher tokens = Pattern.compile("[\\p{L}\\p{M}\\p{N}]+").matcher(oracle.phrase);
                    while (tokens.find()) {
                        linked.clearSelection();
                        if (expanded) assertTrue("Open local reading clauses", linked.select(words.get(0), true, false));
                        assertEquals("Neutral gesture starts in its requested layout", expanded, linked.hasSelection());
                        int start = hindiFragmentStart(hindi, oracle.phrase, tokens.group(), tokens.start());
                        int end = start + tokens.group().length();
                        Spanned text = (Spanned) hindi.getText();
                        for (ClickableSpan span : text.getSpans(start, end, ClickableSpan.class)) {
                            assertFalse("Supplied Hindi has no local or continuation span",
                                    text.getSpanStart(span) < end && text.getSpanEnd(span) > start);
                        }
                        Object beforeWord = privateField(linked, "selectedWord");
                        Set<Integer> beforePaint = selectedHindiCharacters(linked);
                        Object beforeStart = privateField(arabic, "linkedStart");
                        Object beforeEnd = privateField(arabic, "linkedEnd");
                        int beforeCallbacks = selection.totalCallbacks;
                        opened.clear();
                        touchHindiFragment(hindi, oracle.phrase, tokens.group(), hold, width);
                        String label = ayah.id + " supplied " + tokens.group() + " at " + width
                                + " expanded=" + expanded + " hold=" + hold;
                        assertEquals(label + " has no selection callback", beforeCallbacks, selection.totalCallbacks);
                        assertSame(label + " preserves the selected word", beforeWord, privateField(linked, "selectedWord"));
                        assertEquals(label + " preserves exact Hindi paint", beforePaint, selectedHindiCharacters(linked));
                        assertEquals(label + " preserves Arabic underline start", beforeStart, privateField(arabic, "linkedStart"));
                        assertEquals(label + " preserves Arabic underline end", beforeEnd, privateField(arabic, "linkedEnd"));
                        assertEquals(label + " cannot show neighboring details", false, detailsVisible(linked));
                        assertTrue(label + " cannot navigate to an invented source", opened.isEmpty());
                        checks++;
                    }
                }
            }
            linked.clearSelection();
        }
        assertEquals("Two plus one plus four plus three plus seven supplied Hindi words at both widths/layouts with taps and holds",
                136, checks);
        System.out.println("Para 22 documented ellipses: " + checks + " neutral tap/hold checks at both widths/layouts");
    }

    @Test public void juzTwentyTwoContinuedComparisonOpensItsSourceWordAtBothWidths() throws Exception {
        Context context = contextWithAssets();
        EasyHindiStore store = new EasyHindiStore(context);
        assertTrue("Shipped Hindi assets are available", store.available());
        Appearance theme = new Appearance();
        theme.reducedEffects = true;
        String target = "Q:35:19:W:2";
        assertTrue("The continued comparison has an actual Arabic source word",
                words(ayah(35, 19)).stream().anyMatch(word -> word.id.equals(target)));
        int checks = 0;
        for (int width : new int[] {360, 510}) for (int number : new int[] {20, 21}) {
            Ayah ayah = ayah(35, number);
            List<ContentStore.Word> words = words(ayah);
            List<ReadingAlignment.Clause> clauses = store.clauses(35, number);
            int found = 0;
            for (ReadingAlignment.Clause clause : clauses) for (ReadingAlignment.Segment segment : clause.hindi) {
                if (!segment.text.contains("बराबर")) continue;
                assertEquals("Only the repeated comparison is continued", "बराबर", segment.text.strip());
                assertNull("The comparison has no invented local Arabic owner", segment.link);
                assertTrue("The comparison cannot share a local negation", segment.owners.isEmpty());
                assertEquals("The comparison continues the exact earlier verb", target, segment.continuedFrom);
                assertTrue("The clause explains the previous-ayah verb",
                        clause.note.contains("35:19") && clause.note.contains("बराबर"));
                found++;
            }
            assertEquals("One independently expected comparison in " + ayah.id, 1, found);
            QuranText arabic = reader(ayah, words, (word, owner) -> fail("Unexpected local source fallback"), width);
            HindiSelectionProbe selection = new HindiSelectionProbe();
            LinkedAyahTranslation linked = LinkedAyahTranslation.create(context, arabic, words,
                    clauses, List.of(), theme, false, selection,
                    details -> fail("Continuation opened local word details"));
            assertNotNull(ayah.id, linked);
            List<String> opened = new ArrayList<>();
            linked.setContinuationListener(opened::add);
            TextView hindi = (TextView) privateField(linked, "translation");
            for (boolean expanded : new boolean[] {false, true}) for (boolean hold : new boolean[] {false, true}) {
                linked.clearSelection();
                if (expanded) assertTrue("Expand the current comparison", linked.select(words.get(0), true, false));
                assertEquals("Continuation starts in the requested layout", expanded, linked.hasSelection());
                int callbacks = selection.totalCallbacks;
                opened.clear();
                touchHindiFragment(hindi, "बराबर नहीं", "बराबर", hold, width);
                String label = ayah.id + " continued बराबर at " + width
                        + " expanded=" + expanded + " hold=" + hold;
                assertEquals(label + " requests exactly its earlier source word", List.of(target), opened);
                assertEquals(label + " cannot select a local word", callbacks, selection.totalCallbacks);
                assertNull(label + " clears local selection", privateField(linked, "selectedWord"));
                assertTrue(label + " leaves no local Hindi paint", selectedHindiCharacters(linked).isEmpty());
                assertEquals(label + " leaves no local Arabic underline", -1, privateField(arabic, "linkedStart"));
                assertEquals(label + " leaves local details hidden", false, detailsVisible(linked));
                checks++;
            }
            linked.clearSelection();
        }
        assertEquals("Two continuations at both widths/layouts with taps and holds", 16, checks);
        // The independent source-word oracle also proves that following the
        // navigation request reaches the comparison verb, not a negation.
        verifyLiteralPhrases(List.of(o(35, 19, 2, p("बराबर"))));
        System.out.println("Para 22 comparison continuations: " + checks + " exact-source tap/hold checks");
    }

    @Test public void productionTapsForEveryJuzTwentyThreeWord() throws Exception {
        verifyTanzilJuz(23, 357, 2628, 12);
    }

    @Test public void juzTwentyThreeFreshRereadLiteralTargetsAtBothWidths() throws Exception {
        verifyReviewedLiteralTargets("juz-23-fresh-reread-2026-12-09", 23, 23);
    }

    @Test public void juzTwentyThreeFreshRereadReverseTargetsAtBothWidthsAndLayouts() throws Exception {
        verifyReviewedReverseTargets("juz-23-fresh-reread-2026-12-09", 23, 23);
    }

    @Test public void juzTwentyThreeFreshRereadWordCardsAtBothWidths() throws Exception {
        verifyReviewedWordMeanings("juz-23-fresh-reread-2026-12-09", 23, 23);
    }

    private static boolean isReviewedParaTwentyThreeImpliedText(List<ContentStore.Word> words,
            ReadingAlignment.Clause clause, ReadingAlignment.Segment segment) {
        if (segment.link != null || !segment.owners.isEmpty() || segment.continuedFrom != null) return false;
        String expected = switch (words.get(0).id) {
            case "Q:38:55:W:1" -> "नेक लोगों का हाल।";
            case "Q:39:3:W:1" -> "वे कहते हैं,";
            case "Q:39:9:W:1" -> "इनकार करने वाले जैसा है?";
            case "Q:39:19:W:1" -> "बच सकेगा?";
            case "Q:39:22:W:1" -> "सख़्त दिल वाले जैसा है?";
            case "Q:39:24:W:1" -> "सुरक्षित आदमी जैसा है?";
            default -> "";
        };
        return !expected.isEmpty() && segment.text.strip().equals(expected)
                && clause.note.contains("अलग अरबी शब्द");
    }

    @Test public void juzTwentyThreeSuppliedEllipsesNeverSelectNeighbors() throws Exception {
        JSONArray cases = reviewedCases("juz-23-fresh-reread-2026-12-09", "neutral-cases.json");
        assertEquals("Six independently reviewed supplied speech/comparison fragments", 6, cases.length());
        Context context = contextWithAssets();
        EasyHindiStore store = new EasyHindiStore(context);
        int checks = 0;
        for (int width : new int[] {360, 510}) for (int i = 0; i < cases.length(); i++)
            checks += verifySecondReviewNeutral(cases.getJSONObject(i), width, context, store);
        assertEquals("23 lexical targets, two widths, five selection states and tap/hold", 460, checks);
        System.out.println("Para 23 supplied speech/comparisons preserve exact selection, highlight, note and details visibility: " + checks);
    }

    @Test public void juzTwentyThreeShortHindiTapAndHoldKeepExactTarget() throws Exception {
        Context context = contextWithAssets();
        EasyHindiStore store = new EasyHindiStore(context);
        Appearance theme = new Appearance();
        theme.reducedEffects = true;
        Ayah ayah = ayah(36, 28);
        List<ContentStore.Word> words = words(ayah);
        for (int width : new int[] {360, 510}) {
            QuranText arabic = reader(ayah, words, (word, owner) -> fail("Unexpected fallback " + word.id), width);
            LinkedAyahTranslation linked = LinkedAyahTranslation.create(context, arabic, words,
                    store.clauses(36, 28), List.of(), theme, false,
                    (owner, word, fromArabic, hold) -> owner.select(word, fromArabic, hold),
                    word -> fail("Unexpected details " + word.words.get(0).id));
            assertNotNull(linked);
            TextView hindi = (TextView) privateField(linked, "translation");
            for (boolean expanded : new boolean[] {false, true}) {
                for (boolean hold : new boolean[] {false, true}) {
                    linked.clearSelection();
                    if (expanded) linked.select(words.get(9), true, false);
                    touchHindiFragment(hindi, "आसमान से", "से", hold, width);
                    ContentStore.Word selected = (ContentStore.Word) privateField(linked, "selectedWord");
                    assertNotNull("The short Hindi postposition is selected", selected);
                    assertEquals("से selects مِنَ, not the neighboring sky noun", "Q:36:28:W:9", selected.id);
                    assertHindiFragment(linked, hindi, "आसमान से", "से");
                    assertArabicUnderlinedWord(arabic, "مِّنَ");
                    assertEquals("Only a hold shows details", hold, detailsVisible(linked));
                }
            }
            linked.clearSelection();
        }
        verifyJuzTwentyThreeClauseConnections();
    }

    private void verifyJuzTwentyThreeClauseConnections() throws Exception {
        Path directory = REPO.resolve("docs/easy-hindi-reviews/juz-23-deep-review-2026-12-08");
        Context context = contextWithAssets();
        EasyHindiStore store = new EasyHindiStore(context);
        assertTrue(store.available());
        JSONArray boundaries = new JSONArray(Files.readString(directory.resolve("clause-cases.json")));
        assertTrue("Independent complete-clause expectations exist", boundaries.length() > 0);
        for (int i = 0; i < boundaries.length(); i++) {
            JSONObject oracle = boundaries.getJSONObject(i);
            String[] ref = oracle.getString("ref").split(":");
            int surah = Integer.parseInt(ref[0]), number = Integer.parseInt(ref[1]);
            assertTrue(inTanzilJuzRange(23, 23, surah, number));
            List<ReadingAlignment.Clause> clauses = store.clauses(surah, number);
            JSONArray ranges = oracle.getJSONArray("ranges");
            assertEquals("Complete clause count " + oracle.getString("ref"), ranges.length(), clauses.size());
            for (int c = 0; c < ranges.length(); c++) {
                ReadingAlignment.Clause clause = clauses.get(c);
                assertEquals("Clause start " + oracle.getString("ref"), ranges.getJSONArray(c).getInt(0),
                        clause.links.get(0).firstWord);
                assertEquals("Clause end " + oracle.getString("ref"), ranges.getJSONArray(c).getInt(1),
                        clause.links.get(clause.links.size() - 1).lastWord);
            }
        }
        JSONArray notes = new JSONArray(Files.readString(directory.resolve("clause-note-cases.json")));
        assertTrue("Independent word plus continuation note expectations exist", notes.length() > 0);
        Appearance theme = new Appearance();
        theme.reducedEffects = true;
        int checks = 0;
        for (int width : new int[] {360, 510}) {
            for (int i = 0; i < notes.length(); i++) {
                JSONObject oracle = notes.getJSONObject(i);
                String[] ref = oracle.getString("ref").split(":");
                int surah = Integer.parseInt(ref[0]), number = Integer.parseInt(ref[1]);
                assertTrue(inTanzilJuzRange(23, 23, surah, number));
                Ayah ayah = ayah(surah, number);
                List<ContentStore.Word> words = words(ayah);
                int position = oracle.getInt("word");
                ContentStore.Word target = words.stream().filter(w -> w.position == position
                        && w.id.contains(":W:")).findFirst().orElseThrow();
                ContentStore.Word seed = words.stream().filter(w -> w != target && w.id.contains(":W:"))
                        .findFirst().orElseThrow();
                QuranText arabic = reader(ayah, words, (word, owner) -> fail("Unexpected fallback " + word.id), width);
                LinkedAyahTranslation linked = LinkedAyahTranslation.create(context, arabic, words,
                        store.clauses(surah, number), List.of(), theme, false,
                        (owner, word, fromArabic, hold) -> owner.select(word, fromArabic, hold),
                        word -> fail("Unexpected details " + word.words.get(0).id));
                assertNotNull(linked);
                TextView hindi = (TextView) privateField(linked, "translation");
                for (boolean expanded : new boolean[] {false, true}) {
                    linked.clearSelection();
                    if (expanded) linked.select(seed, true, false);
                    Layout layout = arabic.getLayout();
                    int first = start(ayah, target), line = layout.getLineForOffset(first);
                    RectF bounds = new RectF();
                    assertTrue(new RoundedTextHighlight(context).boundsForLine(layout, first,
                            Math.min(end(ayah, target), layout.getLineVisibleEnd(line)), line, bounds));
                    assertTrue(tap(arabic, line, bounds.centerX()));
                    assertSame(target, privateField(linked, "selectedWord"));
                    assertJuzTwentyThreeNotes(linked, oracle);
                    checks++;
                    for (boolean hold : new boolean[] {false, true}) {
                        linked.clearSelection();
                        if (expanded) linked.select(seed, true, false);
                        touchHindiFragment(hindi, oracle.getString("anchor"), oracle.getString("text"), hold, width);
                        assertSame("Hindi note belongs to the exact primary word", target, privateField(linked, "selectedWord"));
                        assertEquals(hold, detailsVisible(linked));
                        assertJuzTwentyThreeNotes(linked, oracle);
                        checks++;
                    }
                }
                linked.clearSelection();
            }
        }
        System.out.printf("Para 23: %d independent clause boundaries; %d visible word/clause-note native checks at both widths and layouts%n",
                boundaries.length(), checks);
    }

    private static void assertJuzTwentyThreeNotes(LinkedAyahTranslation linked, JSONObject oracle) throws Exception {
        TextView note = (TextView) privateField(linked, "note");
        assertEquals(TextView.VISIBLE, note.getVisibility());
        String visible = note.getText().toString();
        for (String key : new String[] {"wordNoteContains", "noteContains"}) {
            String expected = oracle.getString(key);
            assertTrue("Visible " + key + " " + oracle.getString("ref") + ": " + visible, visible.contains(expected));
            assertEquals("No duplicate note " + oracle.getString("ref"), visible.indexOf(expected), visible.lastIndexOf(expected));
        }
    }

    @Test public void productionTapsForEveryJuzTwentyFourWord() throws Exception {
        verifyTanzilJuz(24, 175, 2520, 8);
    }

    @Test public void paraTwentyFourReviewedLiteralSelectionsAtBothWidths() throws Exception {
        verifyReviewedLiteralTargets("juz-24-deep-review-2026-12-08", 24, 24);
    }

    @Test public void paraTwentyFourIndependentReverseTargetsAtBothWidthsAndLayouts() throws Exception {
        verifyReviewedReverseTargets("juz-24-deep-review-2026-12-08", 24, 24);
    }

    @Test public void paraTwentyFourIndividualMeaningsAndNotesAtBothWidths() throws Exception {
        verifyReviewedWordMeanings("juz-24-deep-review-2026-12-08", 24, 24);
    }

    @Test public void juzTwentyFourFreshRereadLiteralTargetsAtBothWidths() throws Exception {
        // Exact selected-character equality rejects every unlisted neighboring Hindi fragment.
        verifyReviewedLiteralTargets(PARA_24_FRESH_REREAD, 24, 24, "native-literal-cases.json");
    }

    @Test public void juzTwentyFourFreshRereadReverseTargetsAtBothWidths() throws Exception {
        // Taps and holds must resolve one exact Arabic word in both collapsed and expanded layouts.
        verifyReviewedReverseTargets(PARA_24_FRESH_REREAD, 24, 24, "native-reverse-cases.json");
    }

    @Test public void juzTwentyFourFreshRereadWordCardsAtBothWidths() throws Exception {
        verifyReviewedWordMeanings(PARA_24_FRESH_REREAD, 24, 24, "native-card-cases.json");
    }

    @Test public void juzTwentyFourFinalAddendumTargetsAndCardsAtBothWidths() throws Exception {
        verifyReviewedLiteralTargets(PARA_24_FRESH_REREAD, 24, 24, "additional-literal-cases.json");
        verifyReviewedReverseTargets(PARA_24_FRESH_REREAD, 24, 24, "additional-reverse-cases.json");
        verifyReviewedWordMeanings(PARA_24_FRESH_REREAD, 24, 24, "additional-card-cases.json");
    }

    @Test public void juzTwentyFourFollowupWordCardsKeepPossessivesAndSkinSpeakerAtBothWidths() throws Exception {
        JSONArray cases = reviewedCases("juz-24-note-followup-2026-12-09", "native-card-cases.json");
        assertEquals("Three independently reviewed card corrections", 3, cases.length());
        Context context = contextWithAssets();
        EasyHindiStore store = new EasyHindiStore(context);
        assertTrue(store.available());
        Appearance theme = new Appearance();
        theme.reducedEffects = true;
        int checks = 0;
        Set<String> identities = new HashSet<>();
        for (int width : new int[] {360, 510}) for (int i = 0; i < cases.length(); i++) {
            JSONObject oracle = cases.getJSONObject(i);
            String[] ref = oracle.getString("ref").split(":");
            int surah = Integer.parseInt(ref[0]), number = Integer.parseInt(ref[1]);
            assertTrue("Follow-up cards belong to Para 24", inTanzilJuzRange(24, 24, surah, number));
            Ayah ayah = ayah(surah, number);
            List<ContentStore.Word> words = words(ayah);
            int position = oracle.getInt("word");
            ContentStore.Word word = words.stream().filter(value -> value.id.contains(":W:")
                    && value.position == position).findFirst().orElseThrow();
            identities.add(word.id);
            List<ReadingAlignment.Clause> clauses = store.clauses(surah, number);
            QuranText arabic = reader(ayah, words, (value, owner) -> fail("Unexpected card fallback " + value.id), width);
            HindiSelectionProbe selection = new HindiSelectionProbe();
            LinkedAyahTranslation linked = LinkedAyahTranslation.create(context, arabic, words,
                    clauses, List.of(), theme, false, selection, details -> fail("Unexpected card detail fallback"));
            assertNotNull(word.id, linked);
            for (boolean expandedStart : new boolean[] {false, true}) {
                linked.clearSelection();
                if (expandedStart) {
                    ContentStore.Word other = words.get((words.indexOf(word) + 1) % words.size());
                    assertNotSame("Expanded card check starts on another word", word, other);
                    assertTrue(linked.select(other, true, false));
                }
                int callbacks = selection.totalCallbacks;
                tapArabicNoteFixture(ayah, word, arabic);
                String label = word.id + " at " + width + " expandedStart=" + expandedStart;
                assertEquals(label + " sends one fresh callback", callbacks + 1, selection.totalCallbacks);
                assertSame(label + " selects the independently specified word", word, privateField(linked, "selectedWord"));
                assertArabicUnderlinedWords(arabic, List.of(word));
                assertEquals(label + " retains one exact word in details", List.of(word), linked.detailsSelection().words);
                ReadingAlignment.Clause clause = expectedClause(clauses, position);
                ReadingAlignment.Link link = clause.links.stream().filter(value -> value.firstWord == position
                        && value.lastWord == position).findFirst().orElseThrow();
                ReadingAlignment.WordMeaning specific = clause.wordMeanings.get(position);
                String actualBase = specific == null ? link.baseMeaning : specific.baseMeaning;
                String actualContext = specific == null ? link.gloss : specific.contextMeaning;
                String expectedBase = oracle.getString("base"), expectedContext = oracle.getString("context");
                assertEquals(label + " keeps the complete independent base", expectedBase, actualBase);
                assertEquals(label + " keeps the unchanged context", expectedContext, actualContext);
                TextView gloss = (TextView) privateField(linked, "gloss");
                assertTrue(label + " displays the expected context", gloss.getText().toString().endsWith("  ·  " + expectedContext));
                TextView note = (TextView) privateField(linked, "note");
                assertEquals(label + " displays the teaching note", TextView.VISIBLE, note.getVisibility());
                String visible = note.getText().toString();
                assertTrue(label + " displays the complete base; actual=" + visible,
                        visible.lines().anyMatch(value -> value.equals("आम अर्थ: " + expectedBase)));
                assertTrue(label + " explains the independently reviewed meaning; actual=" + visible,
                        visible.contains(oracle.getString("noteContains")));
                if (oracle.has("noteNotContains")) assertFalse(label + " must not teach the obsolete human-speaker note",
                        visible.contains(oracle.getString("noteNotContains")));
                checks++;
            }
            linked.clearSelection();
        }
        assertEquals("Only the three reviewed word identities", Set.of("Q:39:42:W:5", "Q:41:21:W:6", "Q:41:42:W:9"), identities);
        assertEquals("Every card is checked at both widths and both selection states", 12, checks);
        System.out.printf("Para 24 follow-up cards: %d independent cases, %d visible-card checks at both widths and layouts%n",
                cases.length(), checks);
    }

    @Test public void paraTwentyFourOpeningWordsKeepIndependentIdentities() throws Exception {
        verifyOpeningBismillah(40, 41);
    }

    @Test public void productionTapsForEveryJuzTwentyFiveWord() throws Exception {
        verifyTanzilJuz(25, 246, 2668, 16);
    }

    @Test public void juzTwentyFiveRereviewLiteralTargetsAtBothWidths() throws Exception {
        verifyReviewedLiteralTargets("juz-25-deep-review-2026-12-08", 25, 25);
    }

    @Test public void juzTwentyFiveRereviewReverseTargetsAtBothWidths() throws Exception {
        verifyReviewedReverseTargets("juz-25-deep-review-2026-12-08", 25, 25);
    }

    @Test public void juzTwentyFiveRereviewWordMeaningsAtBothWidths() throws Exception {
        verifyReviewedWordMeanings("juz-25-deep-review-2026-12-08", 25, 25);
        verifyReviewedWordMeanings("juz-25-deep-review-2026-12-08", 25, 25, "base-cases.json");
    }

    @Test public void juzTwentyFiveFreshRereadLiteralTargetsAtBothWidths() throws Exception {
        verifyReviewedLiteralTargets(PARA_25_FRESH_REREAD, 25, 25, "native-literal-cases.json");
    }

    @Test public void juzTwentyFiveFreshRereadReverseTargetsAtBothWidths() throws Exception {
        verifyReviewedReverseTargets(PARA_25_FRESH_REREAD, 25, 25, "native-reverse-cases.json");
    }

    @Test public void juzTwentyFiveFreshRereadWordCardsAtBothWidths() throws Exception {
        verifyReviewedWordMeanings(PARA_25_FRESH_REREAD, 25, 25, "native-card-cases.json");
    }

    @Test public void juzTwentyFiveContinuationsAndClauseNotesAtBothWidths() throws Exception {
        verifyContinuedHindiOpensArabic(42, 53, "Q:42:52:W:25", "रास्ते की ओर", "की", "ओर");
        verifyContinuedHindiOpensArabic(45, 5, "Q:45:4:W:1", "आने-जाने में", "में");
        verifyContinuedHindiOpensArabic(45, 5, "Q:45:4:W:1", "रोज़ी में", "में");
        verifyContinuedHindiOpensArabic(45, 5, "Q:45:4:W:1", "बदलने में", "में");
        record ClauseCase(int surah, int number, int position, String required) {}
        List<ClauseCase> cases = List.of(
                new ClauseCase(42, 53, 1, "42:52"),
                new ClauseCase(43, 88, 1, "43:85"),
                new ClauseCase(45, 5, 1, "45:4"));
        Context context = contextWithAssets();
        EasyHindiStore store = new EasyHindiStore(context);
        for (int width : new int[]{360, 510}) for (ClauseCase oracle : cases) {
            Ayah ayah = ayah(oracle.surah, oracle.number);
            List<ContentStore.Word> words = words(ayah);
            List<ReadingAlignment.Clause> clauses = store.clauses(oracle.surah, oracle.number);
            QuranText arabic = reader(ayah, words, (w, owner) -> fail("Unexpected source fallback"), width);
            LinkedAyahTranslation linked = LinkedAyahTranslation.create(context, arabic, words,
                    clauses, List.of(), new Appearance(), false,
                    (owner, w, ar, held) -> owner.select(w, ar, held), details -> fail("Unexpected details"));
            ContentStore.Word word = words.stream().filter(w -> w.position == oracle.position).findFirst().orElseThrow();
            ReadingAlignment.Clause clause = expectedClause(clauses, oracle.position);
            assertTrue("Independent continuation note source", clause.note.contains(oracle.required));
            assertTrue(linked.select(word, true, false));
            String visible = ((TextView) privateField(linked, "note")).getText().toString();
            assertTrue("The visible word card retains its sentence explanation", visible.contains(clause.note));
            assertEquals("Sentence explanation appears once", visible.indexOf(clause.note), visible.lastIndexOf(clause.note));
            linked.clearSelection();
        }
    }

    @Test public void productionTapsForEveryJuzTwentySixWord() throws Exception {
        verifyTanzilJuz(26, 195, 2612, 24);
    }

    private static final String PARA_26_REVIEW = "juz-26-deep-review-2026-12-09";

    @Test public void paraTwentySixFreshLiteralTargetsAtBothWidths() throws Exception {
        verifyReviewedLiteralTargets(PARA_26_REVIEW, 26, 26);
    }

    @Test public void paraTwentySixFreshReverseTargetsAtBothWidths() throws Exception {
        verifyReviewedReverseTargets(PARA_26_REVIEW, 26, 26);
    }

    @Test public void paraTwentySixFreshWordCardsAtBothWidths() throws Exception {
        verifyReviewedWordMeanings(PARA_26_REVIEW, 26, 26);
    }

    private static boolean isReviewedParaTwentySixImpliedText(List<ContentStore.Word> words,
            ReadingAlignment.Clause clause, ReadingAlignment.Segment segment) throws Exception {
        if (segment.link != null || !segment.owners.isEmpty() || segment.continuedFrom != null) return false;
        String[] id = words.get(0).id.split(":");
        String ref = id[1] + ":" + id[2];
        JSONArray cases = reviewedCases(PARA_26_REVIEW, "neutral-cases.json");
        for (int i = 0; i < cases.length(); i++) {
            JSONObject expected = cases.getJSONObject(i);
            if (ref.equals(expected.getString("ref"))
                    && segment.text.strip().equals(expected.getString("sourceFragment"))) {
                return clause.links.get(0).firstWord == expected.getInt("start")
                        && clause.links.get(clause.links.size() - 1).lastWord == expected.getInt("end")
                        && clause.note.contains(expected.getString("noteContains"));
            }
        }
        return false;
    }

    @Test public void paraTwentySixSuppliedEllipsesNeverSelectNeighbors() throws Exception {
        JSONArray cases = reviewedCases(PARA_26_REVIEW, "neutral-cases.json");
        assertEquals("Thirteen exact independently reviewed supplied predicates", 13, cases.length());
        Context context = contextWithAssets();
        EasyHindiStore store = new EasyHindiStore(context);
        int checks = 0;
        for (int width : new int[]{360, 510}) for (int i = 0; i < cases.length(); i++) {
            JSONObject expected = cases.getJSONObject(i);
            String[] ref = expected.getString("ref").split(":");
            assertTrue("Every new ellipsis belongs to Para 26", inTanzilJuzRange(26, 26,
                    Integer.parseInt(ref[0]), Integer.parseInt(ref[1])));
            checks += verifySecondReviewNeutral(expected, width, context, store);
        }
        assertEquals("43 lexical targets, two widths, five selection states and two gestures", 860, checks);
        System.out.println("Para 26 exact neutral fragments preserve selection and highlight: " + checks);
    }

    @Test public void juzTwentySixContinuedHindiOpensTheExactEarlierWord() throws Exception {
        verifyContinuedHindiOpensArabic(46, 25, "Q:46:24:W:15", "वह आँधी अपने", "वह", "आँधी");
        verifyContinuedHindiOpensArabic(48, 19, "Q:48:18:W:17", "भी इनाम में दिया", "भी", "इनाम", "में", "दिया");
        verifyContinuedHindiOpensArabic(51, 21, "Q:51:20:W:3", "भी निशानियाँ हैं", "निशानियाँ", "हैं");
    }

    @Test public void juzTwentyFiveShortHindiTapAndHoldKeepExactTarget() throws Exception {
        Context context = contextWithAssets();
        EasyHindiStore store = new EasyHindiStore(context);
        Appearance theme = new Appearance();
        theme.reducedEffects = true;
        Ayah ayah = ayah(41, 47);
        List<ContentStore.Word> words = words(ayah);
        ContentStore.Word expected = words.get(8); // مِنْ, separate from its following noun.
        assertEquals("Q:41:47:W:9", expected.id);
        for (int width : new int[] {360, 510}) {
            QuranText arabic = reader(ayah, words, (word, owner) -> fail("Unexpected fallback " + word.id), width);
            HindiSelectionProbe selection = new HindiSelectionProbe();
            LinkedAyahTranslation linked = LinkedAyahTranslation.create(context, arabic, words,
                    store.clauses(41, 47), List.of(), theme, false, selection,
                    word -> fail("Unexpected details " + word.words.get(0).id));
            assertNotNull(linked);
            TextView hindi = (TextView) privateField(linked, "translation");
            for (boolean expanded : new boolean[] {false, true}) {
                for (boolean hold : new boolean[] {false, true}) {
                    linked.clearSelection();
                    if (expanded) linked.select(words.get(9), true, false);
                    int before = selection.callbacks;
                    touchHindiFragment(hindi, "अपने खोलों से", "से", hold, width);
                    selection.assertGesture(before, expected, hold,
                            "41:47 से at " + width + " expanded=" + expanded);
                    assertSame("The postposition selects its own Arabic word", expected,
                            privateField(linked, "selectedWord"));
                    assertHindiFragment(linked, hindi, "अपने खोलों से", "से");
                    assertArabicUnderlinedWord(arabic, expected.arabic);
                    assertEquals("Only a hold shows details", hold, detailsVisible(linked));
                }
            }
            linked.clearSelection();
        }
    }

    @Test public void productionTapsForEveryJuzTwentyNineWord() throws Exception {
        verifyTanzilJuz(29, 431, 2661, 44);
    }

    @Test public void paraTwentyNineContinuationHighlightsBothAyahs() throws Exception {
        Context context = contextWithAssets();
        EasyHindiStore store = new EasyHindiStore(context);
        Appearance appearance = new Appearance();
        appearance.reducedEffects = true;
        String[][] cases = {
                {"69", "34", "2", "के लिए कहता था", "था"},
                {"77", "42", "3", "फलों के बीच", "के बीच"}
        };
        for (int width : new int[] {360, 510}) for (String[] expected : cases) {
            int surah = Integer.parseInt(expected[0]), number = Integer.parseInt(expected[1]);
            Ayah sourceAyah = ayah(surah, number - 1), continuedAyah = ayah(surah, number);
            List<ContentStore.Word> sourceWords = words(sourceAyah), continuedWords = words(continuedAyah);
            ContentStore.Word sourceWord = sourceWords.get(Integer.parseInt(expected[2]) - 1);
            QuranText sourceArabic = reader(sourceAyah, sourceWords, (word, view) -> fail("Source fallback"), width);
            QuranText continuedArabic = reader(continuedAyah, continuedWords,
                    (word, view) -> fail("Continued fallback"), width);
            HindiSelectionProbe sourceSelection = new HindiSelectionProbe();
            LinkedAyahTranslation source = LinkedAyahTranslation.create(context, sourceArabic, sourceWords,
                    store.clauses(surah, number - 1), List.of(), appearance, false, sourceSelection,
                    details -> fail("Unexpected source details"));
            LinkedAyahTranslation continued = LinkedAyahTranslation.create(context, continuedArabic, continuedWords,
                    store.clauses(surah, number), List.of(), appearance, false,
                    (owner, word, arabic, hold) -> fail("Continuation selected a local word"),
                    details -> fail("Unexpected continuation details"));
            assertNotNull(sourceAyah.id, source);
            assertNotNull(continuedAyah.id, continued);
            continued.setContinuationListener(id -> fail("Existing same-page source opened a detail sheet: " + id));
            continued.connectContinuationFrom(source);
            TextView hindi = (TextView) privateField(continued, "translation");

            tapArabicNoteFixture(sourceAyah, sourceWord, sourceArabic);
            assertArabicUnderlinedWords(sourceArabic, List.of(sourceWord));
            assertHindiFragment(continued, hindi, expected[3], expected[4]);
            tapArabicNoteFixture(sourceAyah, sourceWords.get(0), sourceArabic);
            assertTrue("Neighboring Arabic clears the continued Hindi paint", selectedHindiCharacters(continued).isEmpty());
            source.clearSelection();

            for (boolean expanded : new boolean[] {false, true}) {
                for (boolean hold : new boolean[] {false, true}) {
                    for (String token : expected[4].split(" ")) {
                        if (expanded) continued.select(continuedWords.get(0), true, false);
                        int callbacks = sourceSelection.callbacks;
                        touchHindiFragment(hindi, expected[3], token, hold, width);
                        sourceSelection.assertGesture(callbacks, sourceWord, hold, continuedAyah.id);
                        assertArabicUnderlinedWords(sourceArabic, List.of(sourceWord));
                        assertHindiFragment(continued, hindi, expected[3], expected[4]);
                        assertNull("No word in the later ayah is selected", privateField(continued, "selectedWord"));
                        assertEquals("No local Arabic underline", -1, privateField(continuedArabic, "linkedStart"));
                        assertEquals("Only a hold shows earlier word details", hold, detailsVisible(source));
                        source.clearSelection();
                        assertTrue("The continued paint clears with its source", selectedHindiCharacters(continued).isEmpty());
                    }
                }
            }
        }
    }

    @Test public void paraTwentyNineLineReviewLiteralTargetsAtBothWidths() throws Exception {
        verifyReviewedLiteralTargets("juz-29-line-review-2026-12-08", 29, 29);
    }

    @Test public void paraTwentyNineLineReviewReverseTargetsAtBothWidthsAndLayouts() throws Exception {
        verifyReviewedReverseTargets("juz-29-line-review-2026-12-08", 29, 29);
    }

    @Test public void paraTwentyNineLineReviewWordMeaningsAtBothWidths() throws Exception {
        verifyReviewedWordMeanings("juz-29-line-review-2026-12-08", 29, 29);
    }

    @Test public void paraTwentyNineLineReviewClausesKeepBoundariesAndVisibleNotes() throws Exception {
        JSONArray cases = new JSONArray(Files.readString(REPO.resolve(
                "docs/easy-hindi-reviews/juz-29-line-review-2026-12-08/native-clause-cases.json")));
        assertTrue("Independently read Para 29 clause cases are present", cases.length() > 0);
        Context context = contextWithAssets();
        EasyHindiStore store = new EasyHindiStore(context);
        Appearance theme = new Appearance();
        theme.reducedEffects = true;
        int boundaryTaps = 0, visibleNotes = 0;
        for (int width : new int[] {360, 510}) for (int index = 0; index < cases.length(); index++) {
            JSONObject oracle = cases.getJSONObject(index);
            String[] ref = oracle.getString("ref").split(":");
            int surah = Integer.parseInt(ref[0]), number = Integer.parseInt(ref[1]);
            assertTrue("Native clause fixture belongs to Para 29", inTanzilJuzRange(29, 29, surah, number));
            Ayah ayah = ayah(surah, number);
            List<ContentStore.Word> words = words(ayah);
            List<ReadingAlignment.Clause> body = store.clauses(surah, number);
            List<ReadingAlignment.Clause> opening = number == 1 ? store.clauses(1, 1) : List.of();
            List<ReadingAlignment.Clause> all = new ArrayList<>(opening);
            all.addAll(body);
            JSONArray ranges = oracle.getJSONArray("ranges");
            JSONArray notes = oracle.optJSONArray("noteCases");
            assertEquals("Exact independently read clause count " + ayah.id, ranges.length(), body.size());
            QuranText arabic = reader(ayah, words, (word, owner) -> fail("Unexpected source fallback"), width);
            LinkedAyahTranslation linked = LinkedAyahTranslation.create(context, arabic, words,
                    body, opening, theme, false,
                    (owner, word, fromArabic, hold) -> owner.select(word, fromArabic, hold),
                    details -> fail("Unexpected details action"));
            assertNotNull(linked);
            List<String> paragraphs = all.stream().map(clause -> clause.hindi.stream()
                    .map(segment -> segment.text).collect(java.util.stream.Collectors.joining())).toList();
            for (int c = 0; c < ranges.length(); c++) {
                JSONArray range = ranges.getJSONArray(c);
                int firstPosition = range.getInt(0), lastPosition = range.getInt(1);
                ReadingAlignment.Clause clause = body.get(c);
                assertEquals("Reviewed clause first word " + ayah.id, firstPosition, clause.links.get(0).firstWord);
                assertEquals("Reviewed clause last word " + ayah.id, lastPosition,
                        clause.links.get(clause.links.size() - 1).lastWord);
                ContentStore.Word first = words.stream().filter(word -> word.id.contains(":W:")
                        && word.position == firstPosition).findFirst().orElseThrow();
                ContentStore.Word last = words.stream().filter(word -> word.id.contains(":W:")
                        && word.position == lastPosition).findFirst().orElseThrow();
                for (ContentStore.Word word : List.of(first, last))
                    for (boolean expandedStart : new boolean[] {false, true}) {
                        linked.clearSelection();
                        if (expandedStart) assertTrue(linked.select(
                                words.get((words.indexOf(word) + 1) % words.size()), true, false));
                        Layout layout = arabic.getLayout();
                        int start = start(ayah, word), line = layout.getLineForOffset(start);
                        RectF bounds = new RectF();
                        assertTrue(new RoundedTextHighlight(context).boundsForLine(layout, start,
                                Math.min(end(ayah, word), layout.getLineVisibleEnd(line)), line, bounds));
                        assertTrue("Clause boundary gesture " + word.id, tap(arabic, line, bounds.centerX()));
                        assertSame(word, privateField(linked, "selectedWord"));
                        assertArabicUnderlinedWords(arabic, List.of(word));
                        assertEquals("Clause paint begins at its reviewed word", start(ayah, first), privateField(arabic, "clauseStart"));
                        assertEquals("Clause paint ends at its reviewed word", end(ayah, last), privateField(arabic, "clauseEnd"));
                        assertEquals("Expanded Hindi preserves the reviewed paragraphs", String.join("\n\n", paragraphs),
                                ((TextView) privateField(linked, "translation")).getText().toString());
                        TextView note = (TextView) privateField(linked, "note");
                        assertEquals("Selected clause explanation is visible", TextView.VISIBLE, note.getVisibility());
                        if (notes != null) for (int n = 0; n < notes.length(); n++) {
                            JSONObject expected = notes.getJSONObject(n);
                            if (expected.getInt("start") != firstPosition) continue;
                            assertEquals("Visible note has the independently read last word", lastPosition, expected.getInt("end"));
                            String excerpt = expected.getString("contains");
                            assertFalse("The independently read note excerpt is nonempty", excerpt.isBlank());
                            assertTrue("Clause retains the explanation " + ayah.id, clause.note.contains(excerpt));
                            assertTrue("Displayed note retains the explanation " + word.id + ": " + excerpt,
                                    note.getText().toString().contains(excerpt));
                            visibleNotes++;
                        }
                        boundaryTaps++;
                    }
            }
            if (notes != null) for (int n = 0; n < notes.length(); n++) {
                JSONObject expected = notes.getJSONObject(n);
                int expectedStart = expected.getInt("start"), expectedEnd = expected.getInt("end");
                assertTrue("Every visible-note oracle names a real reviewed clause", body.stream().anyMatch(clause ->
                        clause.links.get(0).firstWord == expectedStart
                        && clause.links.get(clause.links.size() - 1).lastWord == expectedEnd));
            }
            linked.clearSelection();
        }
        assertTrue("Clause-boundary gestures and visible explanations both executed", boundaryTaps > 0 && visibleNotes > 0);
        System.out.printf("Para 29 independent native clauses: %d cases, %d boundary taps, %d visible note checks%n",
                cases.length(), boundaryTaps, visibleNotes);
    }

    @Test public void juzTwentyNineDeepReviewLiteralTargetsAtBothWidths() throws Exception {
        verifyReviewedLiteralTargets("juz-29-deep-review-2026-12-08", 29, 29);
    }

    @Test public void juzTwentyNineDeepReviewReverseTargetsAtBothWidthsAndLayouts() throws Exception {
        verifyReviewedReverseTargets("juz-29-deep-review-2026-12-08", 29, 29);
        verifyReviewedContinuations("juz-29-deep-review-2026-12-08", 29, 29);
    }

    @Test public void juzTwentyNineDeepReviewWordMeaningsAtBothWidths() throws Exception {
        verifyReviewedWordMeanings("juz-29-deep-review-2026-12-08", 29, 29);
    }

    @Test public void juzTwentyNineDistinctClauseNotesRemainVisibleAtBothWidths() throws Exception {
        JSONArray cases = new JSONArray(Files.readString(REPO.resolve(
                "docs/easy-hindi-reviews/juz-29-deep-review-2026-12-08/clause-note-cases.json")));
        assertEquals("Every independently reviewed clause-note repair has a visible-note case", 23, cases.length());
        Context context = contextWithAssets();
        EasyHindiStore store = new EasyHindiStore(context);
        assertTrue("The shipped Hindi pack is available", store.available());
        Appearance theme = new Appearance();
        theme.reducedEffects = true;
        int checks = 0, dedupChecks = 0;
        for (int width : new int[] {360, 510}) {
            for (int i = 0; i < cases.length(); i++) {
                JSONObject oracle = cases.getJSONObject(i);
                String[] ref = oracle.getString("ref").split(":");
                int surah = Integer.parseInt(ref[0]), number = Integer.parseInt(ref[1]);
                assertTrue("Clause-note fixture belongs to Para 29", inTanzilJuzRange(29, 29, surah, number));
                Ayah ayah = ayah(surah, number);
                List<ContentStore.Word> words = words(ayah);
                int position = oracle.getInt("word");
                ContentStore.Word word = words.stream().filter(value -> value.position == position
                        && value.id.contains(":W:")).findFirst().orElseThrow();
                List<ReadingAlignment.Clause> clauses = store.clauses(surah, number);
                ReadingAlignment.Clause clause = expectedClause(clauses, word.position);
                ReadingAlignment.Link link = clause.links.stream().filter(value -> value.firstWord == word.position)
                        .findFirst().orElseThrow();
                assertEquals("Clause visibility retains the individual word owner", link.firstWord, link.lastWord);
                String wordNote = link.teacherNote.strip(), clauseNote = clause.note.strip();
                assertTrue("Independent word-note wording is present in its own field",
                        wordNote.contains(oracle.getString("wordNoteContains")));
                assertFalse("The distinct clause explanation is not already inside the word note",
                        wordNote.contains(clauseNote));
                QuranText arabic = reader(ayah, words, (value, owner) -> fail("Unexpected source fallback"), width);
                HindiSelectionProbe selection = new HindiSelectionProbe();
                List<ReadingAlignment.Clause> opening = number == 1 ? store.clauses(1, 1) : List.of();
                LinkedAyahTranslation linked = LinkedAyahTranslation.create(context, arabic, words,
                        clauses, opening, theme, false, selection, details -> fail("Unexpected details fallback"));
                assertNotNull(word.id, linked);
                TextView hindi = (TextView) privateField(linked, "translation");
                for (int direction = 0; direction < 3; direction++) {
                    linked.clearSelection();
                    if (direction == 2) linked.select(words.get((words.indexOf(word) + 1) % words.size()), true, false);
                    if (direction == 0) {
                        tapArabicNoteFixture(ayah, word, arabic);
                    } else {
                        int before = selection.callbacks;
                        tapHindiNoteFixture(hindi, oracle.getString("anchor"), oracle.getString("text"), width);
                        selection.assertGesture(before, word, false, "Clause-note reverse " + word.id);
                    }
                    assertSame("The note belongs to the exact tapped word", word, privateField(linked, "selectedWord"));
                    TextView note = (TextView) privateField(linked, "note");
                    assertEquals("Both note levels are visible", TextView.VISIBLE, note.getVisibility());
                    String shown = note.getText().toString();
                    assertTrue("The independently reviewed word note remains visible", shown.contains(oracle.getString("wordNoteContains")));
                    JSONArray required = oracle.getJSONArray("clauseNoteContains");
                    assertTrue("The distinct clause explanation has independent expected wording", required.length() > 0);
                    for (int n = 0; n < required.length(); n++) {
                        assertTrue("The clause field contains its reviewed explanation", clauseNote.contains(required.getString(n)));
                        assertTrue(word.id + " shows the reviewed clause explanation: " + required.getString(n),
                                shown.contains(required.getString(n)));
                    }
                    assertNoteOccursOnce(shown, wordNote);
                    assertNoteOccursOnce(shown, clauseNote);
                    checks++;
                }
                linked.clearSelection();
            }

            // Exercise the actual rendered note, including a clause that contains
            // both earlier notes. This catches duplicate and hidden explanations
            // without treating the production merge helper as its own oracle.
            for (boolean contained : new boolean[] {false, true}) {
                String member = contained ? "शब्द का सही नोट।" : "दोहराव रहित सही नोट।";
                String group = contained ? "समूह का सही नोट।" : member;
                String whole = contained ? member + " " + group + " पूरे वाक्य का सही नोट।" : member;
                JSONObject fixture = new JSONObject("""
                        {"links":[[1,2,"अल्लाह ने मुहर लगा दी है","नोट"]],
                        "hindi":[[1,"अल्लाह ने मुहर लगा दी है।"]],
                        "wordMeanings":{"1":{"baseMeaning":"मुहर लगाना","contextMeaning":"मुहर लगा दी है","teacherNote":"नोट"},
                        "2":{"baseMeaning":"अल्लाह","contextMeaning":"अल्लाह ने","teacherNote":"नाम का सही नोट।"}},
                        "note":"नोट","connector":null}
                        """);
                fixture.getJSONArray("links").getJSONArray(0).put(3, group);
                fixture.getJSONObject("wordMeanings").getJSONObject("1").put("teacherNote", member);
                fixture.put("note", whole);
                Method read = ReadingAlignment.class.getDeclaredMethod("readClause", JSONObject.class);
                read.setAccessible(true);
                ReadingAlignment.Clause clause = (ReadingAlignment.Clause) read.invoke(null, fixture);
                Ayah ayah = ayah(2, 7);
                List<ContentStore.Word> words = words(ayah).subList(0, 2);
                QuranText arabic = reader(ayah, words, (value, owner) -> fail("Unexpected source fallback"), width);
                HindiSelectionProbe selection = new HindiSelectionProbe();
                LinkedAyahTranslation linked = LinkedAyahTranslation.create(context, arabic, words,
                        List.of(clause), List.of(), theme, false, selection, details -> fail("Unexpected details fallback"));
                assertNotNull(linked);
                for (boolean fromArabic : new boolean[] {true, false}) {
                    linked.clearSelection();
                    if (fromArabic) tapArabicNoteFixture(ayah, words.get(0), arabic);
                    else {
                        int before = selection.callbacks;
                        tapHindiNoteFixture((TextView) privateField(linked, "translation"),
                                "अल्लाह ने मुहर", "अल्लाह", width);
                        selection.assertGesture(before, words.get(0), false, "Synthetic note deduplication");
                    }
                    TextView note = (TextView) privateField(linked, "note");
                    assertEquals("Deduplicated notes remain visible", TextView.VISIBLE, note.getVisibility());
                    String shown = note.getText().toString();
                    assertNoteOccursOnce(shown, member);
                    assertNoteOccursOnce(shown, group);
                    assertNoteOccursOnce(shown, whole);
                    dedupChecks++;
                }
                linked.clearSelection();
            }
        }
        assertEquals("23 cases in both widths, with Arabic and both Hindi layouts", 138, checks);
        assertEquals("Identical and contained note controls in both directions and widths", 8, dedupChecks);
        System.out.printf("Para 29 visible clause notes: %d real selection checks and %d rendered deduplication controls%n",
                checks, dedupChecks);
    }

    private static void assertNoteOccursOnce(String shown, String expected) {
        assertFalse("An expected complete note is nonempty", expected.isBlank());
        int first = shown.indexOf(expected);
        assertTrue("Complete note is visible: " + expected, first >= 0);
        assertEquals("Complete note appears only once: " + expected, first, shown.lastIndexOf(expected));
    }

    private static void tapArabicNoteFixture(Ayah ayah, ContentStore.Word word, QuranText arabic) {
        Layout layout = arabic.getLayout();
        int first = start(ayah, word), line = layout.getLineForOffset(first);
        RectF bounds = new RectF();
        assertTrue("The Arabic note target has a glyph box", new RoundedTextHighlight(arabic.getContext())
                .boundsForLine(layout, first, Math.min(end(ayah, word), layout.getLineVisibleEnd(line)), line, bounds));
        assertTrue("The Arabic note tap is delivered", tap(arabic, line, bounds.centerX()));
    }

    private static void tapHindiNoteFixture(TextView hindi, String anchor, String fragment, int width) {
        Matcher token = Pattern.compile("[\\p{L}\\p{M}\\p{N}]+").matcher(fragment);
        assertTrue("The independent Hindi note target has a lexical token", token.find());
        int first = hindiFragmentStart(hindi, anchor, token.group(), anchor.indexOf(fragment) + token.start());
        hindi.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
        hindi.layout(0, 0, hindi.getMeasuredWidth(), hindi.getMeasuredHeight());
        Layout layout = hindi.getLayout();
        int line = layout.getLineForOffset(first);
        int last = Math.min(first + token.group().length(), layout.getLineVisibleEnd(line));
        float right = layout.getLineForOffset(last) == line ? layout.getPrimaryHorizontal(last) : layout.getLineRight(line);
        float x = (layout.getPrimaryHorizontal(first) + right) / 2f + hindi.getTotalPaddingLeft();
        float y = (layout.getLineTop(line) + layout.getLineBottom(line)) / 2f + hindi.getTotalPaddingTop();
        long time = SystemClock.uptimeMillis();
        MotionEvent down = MotionEvent.obtain(time, time, MotionEvent.ACTION_DOWN, x, y, 0);
        MotionEvent up = MotionEvent.obtain(time, time + 35, MotionEvent.ACTION_UP, x, y, 0);
        try {
            hindi.dispatchTouchEvent(down);
            hindi.dispatchTouchEvent(up);
        } finally {
            down.recycle();
            up.recycle();
        }
    }

    @Test public void juzTwentyNineSuppliedPredicateDoesNotSelectANeighbor() throws Exception {
        JSONArray cases = new JSONArray(Files.readString(REPO.resolve(
                "docs/easy-hindi-reviews/juz-29-deep-review-2026-12-08/neutral-cases.json")));
        assertEquals("Only the explicitly reviewed duty predicate is neutral", 1, cases.length());
        JSONObject oracle = cases.getJSONObject(0);
        assertEquals("Exact reviewed supplied-phrase ayah", "72:23", oracle.getString("ref"));
        assertEquals("Exact reviewed supplied Hindi words", "मेरे ज़िम्मे है", oracle.getString("text"));
        Context context = contextWithAssets();
        EasyHindiStore store = new EasyHindiStore(context);
        Ayah ayah = ayah(72, 23);
        List<ContentStore.Word> words = words(ayah);
        List<ReadingAlignment.Clause> clauses = store.clauses(72, 23);
        long reviewed = clauses.stream().flatMap(clause -> clause.hindi.stream()
                .filter(segment -> segment.link == null && segment.continuedFrom == null
                        && isReviewedParaTwentyNineSuppliedPredicate(words, clause, segment))).count();
        assertEquals("One exact explained neutral segment is published", 1, reviewed);
        for (int width : new int[] {360, 510}) {
            QuranText arabic = reader(ayah, words, (word, owner) -> fail("Unexpected source fallback"), width);
            LinkedAyahTranslation linked = LinkedAyahTranslation.create(context, arabic, words,
                    clauses, List.of(), new Appearance(), false,
                    (owner, word, fromArabic, hold) -> owner.select(word, fromArabic, hold),
                    details -> fail("Unexpected details action"));
            assertNotNull(linked);
            TextView hindi = (TextView) privateField(linked, "translation");
            for (boolean expanded : new boolean[] {false, true}) {
                linked.clearSelection();
                if (expanded) linked.select(words.get(0), true, false);
                String fragment = oracle.getString("text");
                int first = hindiFragmentStart(hindi, oracle.getString("anchor"), fragment);
                Spanned rendered = (Spanned) hindi.getText();
                for (ClickableSpan span : rendered.getSpans(first, first + fragment.length(), ClickableSpan.class)) {
                    assertFalse("The supplied duty predicate has no clickable Arabic owner",
                            rendered.getSpanStart(span) < first + fragment.length()
                                    && rendered.getSpanEnd(span) > first);
                }
            }
            linked.clearSelection();
        }
        // Fresh tap and hold for all three words, with no selection and with
        // the neighboring exception word selected, in both layouts/widths.
        verifyNeutralHindiTouches(new int[][] {{72, 23, 23}}, "Para 29 supplied duty predicate");
    }

    @Test public void productionTapsForEveryJuzThirtyWord() throws Exception {
        verifyTanzilJuz(30, 564, 2308, 148);
    }

    @Test public void lastTwoParasOpeningBismillahAtBothWidths() throws Exception {
        verifyOpeningBismillah(67, 114);
    }

    @Test public void lastTwoParasLiteralTargetsAtBothWidths() throws Exception {
        verifyReviewedLiteralTargets("juz-29-30-review", 29, 30);
    }

    @Test public void lastTwoParasReverseOwnersAtBothWidths() throws Exception {
        verifyReviewedReverseTargets("juz-29-30-review", 29, 30);
    }

    @Test public void lastTwoParasIndividualWordMeaningsAtBothWidths() throws Exception {
        verifyReviewedWordMeanings("juz-29-30-review", 29, 30);
    }

    @Test public void juzTwentyFiveAndSixHindiTouchScopeKeepsBothBoundaries() throws Exception {
        for (int width : new int[] {360, 510}) {
            for (int[] ref : new int[][] {{41,46,1}, {41,47,1}, {45,37,1}, {46,1,1},
                    {50,45,1}, {51,1,1}, {51,30,1}, {51,31,1}, {51,60,1}, {52,1,1}}) {
                Ayah ayah = ayah(ref[0], ref[1]);
                QuranText view = reader(ayah, words(ayah), (word, owner) -> {}, width);
                assertEquals("Reviewed Hindi touch scope " + ayah.id + " at " + width,
                        ref[2] == 1, view.useHindiWordTouches);
            }
        }
    }

    @Test public void reviewedOpeningBismillahKeepsFourExactWordMeaningsAtBothWidths() throws Exception {
        verifyOpeningBismillah(37, 41);
    }

    @Test public void juzTwentyFiveAndSixOpeningBismillahKeepsFourExactWordMeanings() throws Exception {
        verifyOpeningBismillah(42, 51);
    }

    private void verifyOpeningBismillah(int firstSurah, int lastSurah) throws Exception {
        Context context = contextWithAssets();
        EasyHindiStore store = new EasyHindiStore(context);
        assertTrue(store.available());
        Appearance theme = new Appearance();
        theme.reducedEffects = true;
        String openingText = "अल्लाह के नाम से, जो बहुत मेहरबान, बेहद रहम करने वाला है।";
        // Shared forward membership is independent of the primary reverse owner:
        // jo selects B3, hai selects B4, while both belong to both mercy descriptions.
        List<List<ExpectedPiece>> forwardPieces = List.of(
                List.of(p(openingText, "नाम से")),
                List.of(p(openingText, "अल्लाह के")),
                List.of(p(openingText, "जो बहुत मेहरबान"), p(openingText, "है")),
                List.of(p(openingText, "जो"), p(openingText, "बेहद रहम करने वाला है")));
        String[] reverseFragments = {"नाम से", "अल्लाह के", "जो बहुत मेहरबान", "बेहद रहम करने वाला है"};
        String[] meanings = {"नाम से", "अल्लाह", "बहुत मेहरबान", "बेहद रहम करने वाला"};
        String[] lessons = {
                "यहाँ अल्लाह का नाम लेकर शुरुआत करने की बात है।",
                "अल्लाह ही का नाम लेकर शुरू किया जा रहा है।",
                "यह अल्लाह की बहुत बड़ी मेहरबानी बताता है।",
                "यह अल्लाह के बेहद रहम करने की बात है।"};
        int openings = 0, arabicChecks = 0, hindiChecks = 0, sharedHindiChecks = 0;
        for (int width : new int[] {360, 510}) {
            for (int surah = firstSurah; surah <= lastSurah; surah++) {
                Ayah ayah = ayah(surah, 1);
                List<ContentStore.Word> words = words(ayah);
                QuranText arabic = reader(ayah, words, (word, owner) -> fail("Unexpected fallback " + word.id), width);
                HindiSelectionProbe selection = new HindiSelectionProbe();
                LinkedAyahTranslation linked = LinkedAyahTranslation.create(context, arabic, words,
                        store.clauses(surah, 1), store.clauses(1, 1), theme, false,
                        selection,
                        word -> fail("Unexpected details " + word.words.get(0).id));
                assertNotNull(ayah.id, linked);
                TextView hindi = (TextView) privateField(linked, "translation");
                assertTrue("Opening Hindi text is complete " + ayah.id, hindi.getText().toString().startsWith(openingText));
                for (boolean expanded : new boolean[] {false, true}) {
                    for (int index = 0; index < 4; index++) {
                        ContentStore.Word word = words.get(index);
                        ContentStore.Word other = words.get((index + 1) % 4);
                        assertEquals("Opening word identity", ayah.id + ":B:" + (index + 1), word.id);
                        Set<Integer> expected = new HashSet<>();
                        for (ExpectedPiece piece : forwardPieces.get(index)) {
                            int from = hindiFragmentStart(hindi, piece.anchor, piece.text);
                            addMeaningCharacters(expected, hindi.getText().toString(), from, from + piece.text.length());
                        }
                        linked.clearSelection();
                        if (expanded) assertTrue("Open clauses on a different word", linked.select(other, true, false));
                        Layout layout = arabic.getLayout();
                        int start = start(ayah, word), line = layout.getLineForOffset(start);
                        RectF bounds = new RectF();
                        assertTrue(new RoundedTextHighlight(context).boundsForLine(layout, start,
                                Math.min(end(ayah, word), layout.getLineVisibleEnd(line)), line, bounds));
                        assertTrue(word.id, tap(arabic, line, bounds.centerX()));
                        assertSame("Opening Arabic tap selects its own ID", word, privateField(linked, "selectedWord"));
                        assertEquals("Exact disjoint opening forward characters " + word.id,
                                expected, selectedHindiCharacters(linked));
                        assertArabicUnderlinedWord(arabic, word.arabic);
                        assertTrue("Opening individual meaning " + word.id,
                                ((TextView) privateField(linked, "gloss")).getText().toString().endsWith(meanings[index]));
                        assertTrue("Opening individual note " + word.id,
                                ((TextView) privateField(linked, "note")).getText().toString().contains(lessons[index]));
                        arabicChecks++;
                        Matcher tokens = Pattern.compile("[\\p{L}\\p{M}\\p{N}]+").matcher(reverseFragments[index]);
                        while (tokens.find()) {
                            for (boolean hold : new boolean[] {false, true}) {
                                // Preserve every previous first-token hold and add the
                                // final shared copula hold; jo is B3's first token.
                                if (hold && tokens.start() != 0 && !tokens.group().equals("है")) continue;
                                linked.clearSelection();
                                if (expanded) assertTrue("Open clauses on a different word", linked.select(other, true, false));
                                int before = selection.callbacks;
                                touchHindiFragment(hindi, openingText, tokens.group(), hold, width);
                                selection.assertGesture(before, word, hold,
                                        "Opening reverse " + word.id + " token=" + tokens.group()
                                                + " at " + width + " expanded=" + expanded);
                                assertSame("Opening Hindi token keeps its primary Bismillah identity: " + tokens.group(),
                                        word, privateField(linked, "selectedWord"));
                                assertEquals("Opening tap/hold details visibility", hold, detailsVisible(linked));
                                assertEquals("Exact disjoint opening reverse highlight " + word.id,
                                        expected, selectedHindiCharacters(linked));
                                assertArabicUnderlinedWord(arabic, word.arabic);
                                assertTrue("Opening reverse meaning " + word.id,
                                        ((TextView) privateField(linked, "gloss")).getText().toString().endsWith(meanings[index]));
                                TextView note = (TextView) privateField(linked, "note");
                                assertEquals("Opening reverse note is visible", TextView.VISIBLE, note.getVisibility());
                                assertTrue("Opening reverse lesson " + word.id, note.getText().toString().contains(lessons[index]));
                                hindiChecks++;
                                if (tokens.group().equals("जो") || tokens.group().equals("है")) sharedHindiChecks++;
                            }
                        }
                        linked.clearSelection();
                    }
                    openings++;
                }
            }
        }
        int count = lastSurah - firstSurah + 1;
        assertEquals("Every reviewed opening at both widths and both layouts", count * 4, openings);
        assertEquals("All four Arabic opening words in every layout", count * 16, arabicChecks);
        assertEquals("Every opening Hindi token tap plus first-token and shared-copula holds", count * 68, hindiChecks);
        assertEquals("Independent jo-to-B3 and hai-to-B4 taps and holds in every layout", count * 16, sharedHindiChecks);
        System.out.printf("Independent Bismillah checks: %d surah openings, %d width/layout instances, %d Arabic taps, %d fresh Hindi tap/hold checks, %d shared jo/hai checks; both widths and both layouts%n",
                count, openings, arabicChecks, hindiChecks, sharedHindiChecks);
    }

    @Test public void juzTwentyThreeAndFourReviewedLiteralTargetsStayExactAtBothWidths() throws Exception {
        verifyReviewedLiteralTargets("juz-23-24-review", 23, 24);
        verifyReviewedLiteralTargets("juz-23-deep-review-2026-12-08", 23, 23);
    }

    @Test public void juzTwentyFiveAndSixReviewedLiteralTargetsStayExactAtBothWidths() throws Exception {
        verifyReviewedLiteralTargets("juz-25-26-review", 25, 26);
    }

    private void verifyReviewedLiteralTargets(String directory, int firstJuz, int lastJuz) throws Exception {
        verifyReviewedLiteralTargets(directory, firstJuz, lastJuz, "literal-cases.json");
    }

    private void verifyReviewedLiteralTargets(String directory, int firstJuz, int lastJuz, String file) throws Exception {
        JSONArray rows = reviewedCases(directory, file);
        String metadata = Files.readString(REPO.resolve("source-vault/tanzil/quran-data.js"));
        int start = metadata.indexOf("QuranData.Juz = [");
        assertTrue("Tanzil juz metadata exists", start >= 0);
        String juzSection = metadata.substring(start, metadata.indexOf("];", start));
        Matcher pairs = Pattern.compile("\\[(\\d+),\\s*(\\d+)\\]").matcher(juzSection);
        List<int[]> boundaries = new ArrayList<>();
        while (pairs.find()) boundaries.add(new int[] {Integer.parseInt(pairs.group(1)), Integer.parseInt(pairs.group(2))});
        assertEquals("Thirty juz starts and final sentinel", 31, boundaries.size());
        List<PhraseOracle> cases = new ArrayList<>();
        Set<Integer> coveredJuz = new HashSet<>();
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.getJSONObject(i);
            String[] ref = row.getString("ref").split(":");
            assertEquals("Surah:ayah fixture reference", 2, ref.length);
            int surah = Integer.parseInt(ref[0]), ayah = Integer.parseInt(ref[1]);
            int juz = 0;
            for (int j = 0; j < 30; j++) {
                int[] boundary = boundaries.get(j);
                if (surah > boundary[0] || surah == boundary[0] && ayah >= boundary[1]) juz = j + 1;
            }
            assertTrue("Literal belongs to the reviewed paras: " + row.getString("ref"), juz >= firstJuz && juz <= lastJuz);
            coveredJuz.add(juz);
            List<ExpectedPiece> pieces = new ArrayList<>();
            JSONArray expected = row.getJSONArray("pieces");
            assertTrue("Independent literal pieces are present", expected.length() > 0);
            for (int p = 0; p < expected.length(); p++) {
                JSONObject piece = expected.getJSONObject(p);
                pieces.add(new ExpectedPiece(piece.getString("anchor"), piece.getString("text")));
            }
            cases.add(new PhraseOracle(surah, ayah, row.getInt("word"), pieces));
        }
        Set<Integer> expectedJuz = new HashSet<>();
        for (int juz = firstJuz; juz <= lastJuz; juz++) expectedJuz.add(juz);
        assertEquals("Each reviewed juz has independently reviewed literals", expectedJuz, coveredJuz);
        for (int width : new int[] {360, 510}) verifyLiteralPhrases(cases, width);
    }

    @Test public void juzTwentyThreeAndFourIndependentHindiReverseTargetsAtBothWidths() throws Exception {
        verifyReviewedReverseTargets("juz-23-24-review", 23, 24);
        verifyReviewedReverseTargets("juz-23-deep-review-2026-12-08", 23, 23);
    }

    @Test public void juzTwentyFiveAndSixIndependentHindiReverseTargetsAtBothWidths() throws Exception {
        verifyReviewedReverseTargets("juz-25-26-review", 25, 26);
    }

    private static boolean inTanzilJuzRange(int firstJuz, int lastJuz, int surah, int ayah) throws IOException {
        String metadata = Files.readString(REPO.resolve("source-vault/tanzil/quran-data.js"));
        Matcher table = Pattern.compile("QuranData\\.Juz\\s*=\\s*\\[(.*?)\\];", Pattern.DOTALL).matcher(metadata);
        assertTrue("Tanzil para boundaries are present", table.find());
        Matcher pair = Pattern.compile("\\[(\\d+),\\s*(\\d+)\\]").matcher(table.group(1));
        List<int[]> starts = new ArrayList<>();
        while (pair.find()) starts.add(new int[] {Integer.parseInt(pair.group(1)), Integer.parseInt(pair.group(2))});
        assertEquals("Thirty para starts and end sentinel", 31, starts.size());
        int[] first = starts.get(firstJuz - 1), after = starts.get(lastJuz);
        return (surah > first[0] || surah == first[0] && ayah >= first[1])
                && (surah < after[0] || surah == after[0] && ayah < after[1]);
    }

    private void verifyReviewedReverseTargets(String directory, int firstJuz, int lastJuz) throws Exception {
        verifyReviewedReverseTargets(directory, firstJuz, lastJuz, "reverse-cases.json");
    }

    private void verifyReviewedReverseTargets(String directory, int firstJuz, int lastJuz, String file) throws Exception {
        JSONArray rows = reviewedCases(directory, file);
        assertTrue("Independently authored reverse targets are present", rows.length() > 0);
        Context context = contextWithAssets();
        EasyHindiStore store = new EasyHindiStore(context);
        assertTrue(store.available());
        Appearance theme = new Appearance();
        theme.reducedEffects = true;
        for (int width : new int[] {360, 510}) {
            int checks = 0;
            for (int i = 0; i < rows.length(); i++) {
                JSONObject oracle = rows.getJSONObject(i);
                String[] ref = oracle.getString("ref").split(":");
                assertEquals("Independent reverse reference has surah and ayah", 2, ref.length);
                int surah = Integer.parseInt(ref[0]), number = Integer.parseInt(ref[1]);
                assertTrue("Reverse case belongs to the reviewed paras", inTanzilJuzRange(firstJuz, lastJuz, surah, number));
                // Exact reviewed migrations keep old cases active as their corrected
                // navigation/no-op behavior, rather than weakening their assertions.
                if (oracle.has("kind")) {
                    switch (oracle.getString("kind")) {
                        case "continuation" -> checks += verifySecondReviewContinuation(oracle, width, context, store);
                        case "neutral" -> checks += verifySecondReviewNeutral(oracle, width, context, store);
                        default -> fail("Unknown reviewed reverse migration: " + oracle);
                    }
                    continue;
                }
                Ayah ayah = ayah(surah, number);
                List<ContentStore.Word> words = words(ayah);
                QuranText arabic = reader(ayah, words, (word, owner) -> fail("Unexpected fallback " + word.id), width);
                HindiSelectionProbe selection = new HindiSelectionProbe();
                List<ReadingAlignment.Clause> opening = number == 1 && surah != 1 && surah != 9
                        ? store.clauses(1, 1) : List.of();
                LinkedAyahTranslation linked = LinkedAyahTranslation.create(context, arabic, words,
                        store.clauses(surah, number), opening, theme, false, selection,
                        word -> fail("Unexpected details " + word.words.get(0).id));
                assertNotNull(oracle.getString("ref"), linked);
                for (boolean expanded : new boolean[] {false, true}) {
                    for (boolean hold : new boolean[] {false, true}) {
                        // Expected primary Arabic identity comes only from the reviewer's
                        // fixture, never from span ownership or an Arabic-forward selection.
                        checks += verifyExplicitReverseTouches(linked, words, oracle,
                                width, expanded, hold, selection,
                                        firstJuz == 2 && lastJuz == 2 && directory.equals(PARA_2_FRESH_REREAD)
                                        || firstJuz == 3 && lastJuz == 3 && directory.equals(PARA_3_FRESH_REREAD)
                                        || firstJuz == 4 && lastJuz == 4 && directory.equals(PARA_4_FRESH_REREAD)
                                        || firstJuz == 6 && lastJuz == 6 && directory.equals(PARA_6_FRESH_REREAD)
                                        || firstJuz == 7 && lastJuz == 7
                                        || firstJuz == 8 && lastJuz == 8 && directory.equals(PARA_8_FRESH_REREAD)
                                        || firstJuz == 11 && lastJuz == 11 && directory.equals(PARA_11_FRESH_REREAD)
                                        || firstJuz == 15 && lastJuz == 15
                                        || firstJuz == 16 && lastJuz == 16
                                        || firstJuz == 18 && lastJuz == 18
                                        || firstJuz == 19 && lastJuz == 19
                                        || firstJuz == 20 && lastJuz == 20
                                        || firstJuz == 21 && lastJuz == 21
                                        || firstJuz == 22 && lastJuz == 22
                                        || firstJuz == 23 && lastJuz == 23
                                        || firstJuz == 24 && lastJuz == 24
                                        || firstJuz == 25 && lastJuz == 25
                                        || firstJuz == 26 && lastJuz == 26
                                        || (surah > 51 || surah == 51 && number >= 31) && surah < 58
                                        || surah >= 67 && surah <= 77);
                    }
                }
                linked.clearSelection();
            }
            System.out.printf("Independent Juz%d–%d reverse fixtures at %d px: %d cases, %d fresh tap/hold checks in both layouts%n",
                    firstJuz, lastJuz, width, rows.length(), checks);
        }
    }

    @Test public void juzTwentyThreeAndFourReviewedWordMeaningsAreVisibleAtBothWidths() throws Exception {
        verifyReviewedWordMeanings("juz-23-24-review", 23, 24);
        verifyReviewedWordMeanings("juz-23-deep-review-2026-12-08", 23, 23);
    }

    @Test public void juzTwentyFiveAndSixReviewedWordMeaningsAreVisibleAtBothWidths() throws Exception {
        verifyReviewedWordMeanings("juz-25-26-review", 25, 26);
    }

    @Test public void juzTwentyFiveAndSixReviewedBaseMeaningsAreVisibleAtBothWidths() throws Exception {
        verifyReviewedWordMeanings("juz-25-26-review", 25, 26, "base-cases.json");
    }

    private void verifyReviewedWordMeanings(String directory, int firstJuz, int lastJuz) throws Exception {
        verifyReviewedWordMeanings(directory, firstJuz, lastJuz, "note-cases.json");
    }

    private void verifyReviewedWordMeanings(String directory, int firstJuz, int lastJuz, String file) throws Exception {
        boolean baseOnly = file.equals("base-cases.json");
        JSONArray rows = reviewedCases(directory, file);
        assertTrue("Independent reviewed word notes are present", rows.length() > 0);
        Context context = contextWithAssets();
        EasyHindiStore store = new EasyHindiStore(context);
        assertTrue(store.available());
        Appearance theme = new Appearance();
        theme.reducedEffects = true;
        for (int width : new int[] {360, 510}) {
            for (int i = 0; i < rows.length(); i++) {
                JSONObject row = rows.getJSONObject(i);
                String[] ref = row.getString("ref").split(":");
                int surah = Integer.parseInt(ref[0]), number = Integer.parseInt(ref[1]);
                assertTrue("Meaning case belongs to the reviewed paras",
                        inTanzilJuzRange(firstJuz, lastJuz, surah, number));
                int position = row.getInt("word");
                String expectedBase = row.getString("base");
                String expectedContext = baseOnly ? row.optString("context", "") : row.getString("context");
                String expectedNote = baseOnly ? row.optString("noteContains", "") : row.getString("noteContains");
                assertFalse("Reviewed base meaning is nonempty", expectedBase.isBlank());
                if (!baseOnly) {
                    assertFalse("Reviewed context meaning is nonempty", expectedContext.isBlank());
                    assertFalse("Reviewed note is nonempty", expectedNote.isBlank());
                }
                Ayah ayah = ayah(surah, number);
                List<ContentStore.Word> words = words(ayah);
                ContentStore.Word word = words.stream().filter(w -> w.position == position && w.id.contains(":W:")).findFirst().orElseThrow();
                List<ReadingAlignment.Clause> clauses = store.clauses(surah, number);
                QuranText arabic = reader(ayah, words, (w, owner) -> fail("Unexpected fallback " + w.id), width);
                LinkedAyahTranslation linked = LinkedAyahTranslation.create(context, arabic, words,
                        clauses, List.of(), theme, false,
                        (owner, w, fromArabic, hold) -> owner.select(w, fromArabic, hold),
                        w -> fail("Unexpected details " + w.words.get(0).id));
                assertNotNull(word.id, linked);
                Layout layout = arabic.getLayout();
                int start = start(ayah, word), line = layout.getLineForOffset(start);
                RectF bounds = new RectF();
                assertTrue(new RoundedTextHighlight(context).boundsForLine(layout, start,
                        Math.min(end(ayah, word), layout.getLineVisibleEnd(line)), line, bounds));
                assertTrue(word.id, tap(arabic, line, bounds.centerX()));
                assertSame("Reviewed note belongs to the tapped Arabic word", word, privateField(linked, "selectedWord"));
                ReadingAlignment.Clause clause = expectedClause(clauses, position);
                ReadingAlignment.Link link = clause.links.stream().filter(value -> value.firstWord <= position && value.lastWord >= position).findFirst().orElseThrow();
                ReadingAlignment.WordMeaning member = clause.wordMeanings.get(position);
                String actualBase = member == null ? link.baseMeaning : member.baseMeaning;
                assertEquals("Exact reviewed base meaning " + word.id, expectedBase, actualBase);
                TextView gloss = (TextView) privateField(linked, "gloss");
                if (!expectedContext.isEmpty()) assertTrue("Popup shows the reviewed context " + word.id + "; actual=" + gloss.getText(),
                        gloss.getText().toString().endsWith("  ·  " + expectedContext));
                TextView note = (TextView) privateField(linked, "note");
                assertEquals("Reviewed note is visible " + word.id, TextView.VISIBLE, note.getVisibility());
                String visible = note.getText().toString();
                if (!expectedNote.isEmpty()) assertTrue("Popup explains the reviewed note " + word.id + "; actual=" + visible, visible.contains(expectedNote));
                if (directory.equals(PARA_6_FRESH_REREAD) && !expectedNote.isEmpty()) {
                    String actualWordNote = member == null ? link.teacherNote : member.teacherNote;
                    assertTrue("The Para 6 note belongs to this exact word " + word.id,
                            actualWordNote.contains(expectedNote));
                    assertTrue("The complete Para 6 individual explanation is visible " + word.id,
                            visible.contains(actualWordNote));
                }
                if ((firstJuz == 7 && lastJuz == 7 || firstJuz == 4 && lastJuz == 4
                        && directory.equals(PARA_4_FRESH_REREAD)) && !expectedNote.isEmpty()) {
                    String actualWordNote = member == null ? link.teacherNote : member.teacherNote;
                    assertTrue("Reviewed note hint belongs to the exact word " + word.id,
                            actualWordNote.contains(expectedNote));
                    assertTrue("The complete Para 7 word note remains visible " + word.id,
                            visible.contains(actualWordNote));
                }
                if ((firstJuz == 15 && lastJuz == 15
                        || firstJuz == 2 && lastJuz == 2 && directory.equals(PARA_2_FRESH_REREAD))
                        && !expectedNote.isEmpty()) {
                    // A short hint must belong to this word's own explanation.
                    // A neighboring clause's unrelated substring (for example
                    // नकार inside इनकार) cannot satisfy an individual card case.
                    String actualWordNote = member == null ? link.teacherNote : member.teacherNote;
                    assertTrue("Reviewed note hint belongs to the exact word " + word.id,
                            actualWordNote.contains(expectedNote));
                    assertTrue("The complete reviewed word note remains visible " + word.id,
                            visible.contains(actualWordNote));
                }
                String actualContext = member == null ? link.gloss : member.contextMeaning;
                if (!expectedBase.equals(actualContext)) {
                    assertTrue("Popup shows the separate base meaning " + word.id + "; actual=" + visible,
                            visible.lines().anyMatch(value -> value.equals("आम अर्थ: " + expectedBase)));
                }
                linked.clearSelection();
            }
        }
        System.out.println("Independent visible " + (baseOnly ? "base" : "base/context/note")
                + " cases at both widths: " + rows.length());
    }

    @Test public void juzTwentyOneAndTwentyTwoSelectReviewedHindiWords() throws Exception {
        verifyLiteralPhrases(List.of(
                o(29, 46, 3, p("वालों से")), o(29, 46, 4, p("किताब")),
                o(31, 14, 7, p("कमज़ोरी पर कमज़ोरी", "पर")), o(32, 7, 3, p("हर")), o(32, 7, 4, p("चीज़")),
                o(33, 41, 5, p("अल्लाह को")), o(34, 16, 4, p("सैलाब")),
                o(34, 16, 5, p("बाँध का")), o(35, 20, 2, p("अँधेरे")),
                o(35, 21, 2, p("छाँव")), o(36, 15, 11, p("कुछ"))));
    }

    private static final String PARA_16_FRESH_REREAD = "juz-16-fresh-reread-2026-12-09";
    private static final String PARA_18_FRESH_REREAD = "juz-18-fresh-reread-2026-12-09";
    private static final String PARA_19_FRESH_REREAD = "juz-19-fresh-reread-2026-12-09";
    private static final String PARA_20_FRESH_REREAD = "juz-20-fresh-reread-2026-12-09";
    private static final String PARA_27_SECOND_REVIEW = "juz-27-second-review-2026-12-08";
    private static final String PARA_27_FRESH_REREAD = "juz-27-fresh-reread-2026-12-09";
    private static final String PARA_25_FRESH_REREAD = "juz-25-fresh-reread-2026-12-09";
    private static final String PARA_24_FRESH_REREAD = "juz-24-fresh-reread-2026-12-09";
    private static final String PARA_22_FRESH_REREAD = "juz-22-fresh-reread-2026-12-09";

    private static JSONArray reviewedParaSeventeenHistoricalCases(Path casesPath) throws Exception {
        // Retain the exact historical file and all three earlier overlays. Eight
        // reviewed assertions have new literal expectations; none is skipped.
        JSONArray rows = applyParaEighteenFreshFixtureTransitions(REPO.relativize(casesPath),
                Files.readAllBytes(casesPath), reviewedParaNineteenHistoricalCases(casesPath));
        Path path = REPO.resolve("docs/easy-hindi-reviews/juz-17-fresh-reread-2026-12-09/native-retained-transitions.json");
        byte[] bytes = Files.readAllBytes(path);
        assertEquals("Only the independently reviewed Para 17 transition document is accepted",
                "4411dc35dc208a31131167f8063b921a6b3cc380c4eb7da15726beabc41ef8d0", ReadingAlignment.sha256(bytes));
        JSONObject overlay = new JSONObject(new String(bytes, java.nio.charset.StandardCharsets.UTF_8));
        assertEquals("Para 17 successors follow the retained Para 18 overlay",
                PARA_18_FRESH_REREAD + "/native-fixture-transitions.json", overlay.getString("appliesAfter"));
        assertEquals("Only the exact inherited Para 17–20 fixture can transition",
                REPO.resolve(overlay.getString("path")), casesPath);
        assertEquals("The original historical fixture remains byte-identical",
                "80d869badd499edd427c1063041e25d5810f2a0e8cad5ed689b683598d788f0a",
                ReadingAlignment.sha256(Files.readAllBytes(casesPath)));
        assertEquals("The transition document records the same original fixture identity",
                "80d869badd499edd427c1063041e25d5810f2a0e8cad5ed689b683598d788f0a", overlay.getString("sourceSha256"));
        assertEquals("All 1,527 inherited cases remain active", 1527, overlay.getInt("caseCount"));
        assertEquals("Earlier overlays preserve every inherited case", 1527, rows.length());
        JSONObject sourceHashes = overlay.getJSONObject("reviewedSourceSha256");
        assertEquals("Exactly the two reviewed Para 17 source files are bound", 2, sourceHashes.length());
        // The original source digests are sealed by the overlay hash above.
        // The 1.3.100 record authenticates the subsequent live files, including
        // the changed selections in this combined Para 17–20 suite.
        byte[] revision = Files.readAllBytes(REPO.resolve(
                "docs/easy-hindi-reviews/juz-10-20-clarity-2026-12-13.json"));
        assertEquals("Known 1.3.100 publication",
                "88b1f82eb292252891e59ab0544f23fccdba947cdd4e5146a6b2e0acc94b39f2",
                ReadingAlignment.sha256(revision));
        JSONObject liveHashes = new JSONObject(new String(revision, java.nio.charset.StandardCharsets.UTF_8))
                .getJSONObject("sha256");
        for (String source : List.of("source-vault/easy-hindi/surah-021.json", "source-vault/easy-hindi/surah-022.json")) {
            assertTrue(sourceHashes.has(source));
            assertEquals("The successor belongs to the published source " + source,
                    liveHashes.getString(source), ReadingAlignment.sha256(Files.readAllBytes(REPO.resolve(source))));
        }
        JSONArray transitions = overlay.getJSONArray("transitions");
        assertEquals("Exactly eight independently reviewed historical cases change", 8, transitions.length());
        Set<Integer> replaced = new HashSet<>();
        for (int i = 0; i < transitions.length(); i++) {
            JSONObject change = transitions.getJSONObject(i);
            int index = change.getInt("index");
            assertTrue("Each retained Para 17 case changes once", replaced.add(index));
            JSONObject before = change.getJSONObject("before"), after = change.getJSONObject("after");
            assertTrue("The historical assertion matches its complete reviewed predecessor at " + index,
                    sameReviewedJson(before, rows.getJSONObject(index)));
            assertEquals("The successor keeps the original ayah", before.getString("ref"), after.getString("ref"));
            assertEquals("The successor keeps the originally tapped Arabic word", before.getInt("word"), after.getInt("word"));
            String[] ref = before.getString("ref").split(":");
            assertTrue("Only Para 17 expected content can change", inTanzilJuzRange(17, 17,
                    Integer.parseInt(ref[0]), Integer.parseInt(ref[1])));
            Set<String> beforeKeys = new HashSet<>(), afterKeys = new HashSet<>();
            before.keys().forEachRemaining(beforeKeys::add);
            after.keys().forEachRemaining(afterKeys::add);
            assertEquals("No inherited assertion type is removed", beforeKeys, afterKeys);
            if (before.has("noteContains")) assertEquals("Every inherited visible-note assertion remains",
                    before.getJSONArray("noteContains").length(), after.getJSONArray("noteContains").length());
            if (before.has("reverse")) assertEquals("Every inherited reverse gesture assertion remains",
                    before.getJSONArray("reverse").length(), after.getJSONArray("reverse").length());
            assertFalse("Each exact successor has an independently reviewed semantic reason",
                    change.getString("reason").isBlank());
            rows.put(index, after);
        }
        assertEquals("Only the eight approved indices can change", Set.of(0, 81, 82, 102, 115, 147, 149, 167), replaced);
        assertEquals("All historical cases survive the fourth overlay", 1527, rows.length());
        return applyClarityCases(REPO.relativize(casesPath), Files.readAllBytes(casesPath), rows);
    }

    private static JSONArray reviewedParaNineteenHistoricalCases(Path casesPath) throws Exception {
        // Compose the exact Para 19 successors after the existing Para 20
        // overlay. Neither review rewrites or removes any historical fixture.
        JSONArray rows = reviewedParaTwentyHistoricalCases(casesPath);
        JSONObject overlay = new JSONObject(Files.readString(REPO.resolve(
                "docs/easy-hindi-reviews/" + PARA_19_FRESH_REREAD + "/native-fixture-transitions.json")));
        assertEquals("Para 19 successors follow the existing Para 20 overlay",
                PARA_20_FRESH_REREAD + "/native-fixture-transitions.json", overlay.getString("appliesAfter"));
        assertEquals("Only the immutable Para 17–20 historical fixture can be overlaid",
                REPO.resolve(overlay.getString("path")), casesPath);
        String digest = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                .digest(Files.readAllBytes(casesPath)));
        assertEquals("Para 19 retains the exact inherited fixture bytes", overlay.getString("sourceSha256"), digest);
        assertEquals("All 1,527 inherited cases remain active", 1527, overlay.getInt("caseCount"));
        assertEquals("No historical case was removed by the earlier overlay", overlay.getInt("caseCount"), rows.length());
        JSONArray transitions = overlay.getJSONArray("transitions");
        Set<Integer> replaced = new HashSet<>();
        for (int i = 0; i < transitions.length(); i++) {
            JSONObject change = transitions.getJSONObject(i);
            int index = change.getInt("index");
            assertTrue("Each Para 19 inherited assertion changes at most once", replaced.add(index));
            JSONObject before = change.getJSONObject("before"), after = change.getJSONObject("after");
            assertTrue("Historical assertion exactly matches its reviewed predecessor at " + index,
                    sameReviewedJson(before, rows.getJSONObject(index)));
            assertEquals("Para 19 successor preserves its ayah identity", before.getString("ref"), after.getString("ref"));
            assertEquals("Para 19 successor preserves its Arabic word identity", before.getInt("word"), after.getInt("word"));
            String[] ref = before.getString("ref").split(":");
            assertTrue("Only Para 19 assertions change in this overlay",
                    inTanzilJuzRange(19, 19, Integer.parseInt(ref[0]), Integer.parseInt(ref[1])));
            Set<String> beforeKeys = new HashSet<>(), afterKeys = new HashSet<>();
            before.keys().forEachRemaining(beforeKeys::add);
            after.keys().forEachRemaining(afterKeys::add);
            assertEquals("Para 19 retains every inherited assertion type", beforeKeys, afterKeys);
            if (before.has("noteContains")) assertTrue("Para 19 retains or strengthens every inherited note assertion",
                    after.getJSONArray("noteContains").length() >= before.getJSONArray("noteContains").length());
            if (before.has("reverse")) {
                boolean splitReviewedVerb = index == 597;
                if (splitReviewedVerb) {
                    assertEquals("Only the exact reviewed discontinuous verb splits its reverse fixture", "25:45", before.getString("ref"));
                    assertEquals("Both separated Hindi words still select the same Arabic verb", 2, before.getInt("word"));
                    JSONArray reverse = after.getJSONArray("reverse");
                    for (int r = 0; r < 2; r++) {
                        JSONObject target = reverse.getJSONObject(r);
                        assertEquals("The exact new Hindi order anchors both retained lexical checks", "ग़ौर नहीं किया कि", target.getString("anchor"));
                        assertEquals("The intervening negation is excluded from both verb checks", r == 0 ? "ग़ौर" : "किया", target.getString("text"));
                        assertEquals("Both retained reverse checks select the original verb", 2, target.getInt("word"));
                    }
                }
                assertEquals("Para 19 retains every inherited reverse assertion; only index597 splits two old lexical checks",
                        before.getJSONArray("reverse").length() + (splitReviewedVerb ? 1 : 0),
                        after.getJSONArray("reverse").length());
            }
            assertFalse("Every Para 19 successor has an independently read semantic reason", change.getString("reason").isBlank());
            rows.put(index, after);
        }
        assertEquals("All inherited cases survive the composed overlays", overlay.getInt("caseCount"), rows.length());
        assertEquals("The independent inline-oracle review required no selection replacement", 0,
                overlay.getJSONArray("inlineTransitions").length());
        return rows;
    }

    private static JSONArray reviewedParaTwentyHistoricalCases(Path casesPath) throws Exception {
        // Keep all inherited fixture bytes and all cases. The fresh word review
        // replaces only explicitly recorded, semantically stale assertions.
        JSONObject overlay = new JSONObject(Files.readString(REPO.resolve(
                "docs/easy-hindi-reviews/" + PARA_20_FRESH_REREAD + "/native-fixture-transitions.json")));
        assertEquals("Only the reviewed immutable Para 17–20 fixture is routed here",
                REPO.resolve(overlay.getString("path")), casesPath);
        byte[] bytes = Files.readAllBytes(casesPath);
        String digest = java.util.HexFormat.of().formatHex(
                java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
        assertEquals("Historical Para 17–20 fixture bytes remain unchanged",
                overlay.getString("sourceSha256"), digest);
        JSONArray rows = new JSONArray(new String(bytes, java.nio.charset.StandardCharsets.UTF_8));
        assertEquals("All inherited review cases remain present", overlay.getInt("caseCount"), rows.length());
        JSONArray transitions = overlay.getJSONArray("transitions");
        Set<Integer> replaced = new HashSet<>();
        for (int i = 0; i < transitions.length(); i++) {
            JSONObject change = transitions.getJSONObject(i);
            int index = change.getInt("index");
            assertTrue("Each inherited assertion has one exact reviewed successor", replaced.add(index));
            JSONObject before = change.getJSONObject("before"), after = change.getJSONObject("after");
            assertTrue("Inherited assertion exactly matches its recorded predecessor at " + index,
                    sameReviewedJson(before, rows.getJSONObject(index)));
            assertEquals("Successor preserves the Arabic ayah identity", before.getString("ref"), after.getString("ref"));
            assertEquals("Successor preserves the Arabic word identity", before.getInt("word"), after.getInt("word"));
            String[] ref = before.getString("ref").split(":");
            assertTrue("Only Para 20 assertions can change in this overlay",
                    inTanzilJuzRange(20, 20, Integer.parseInt(ref[0]), Integer.parseInt(ref[1])));
            Set<String> beforeKeys = new HashSet<>(), afterKeys = new HashSet<>();
            before.keys().forEachRemaining(beforeKeys::add);
            after.keys().forEachRemaining(afterKeys::add);
            assertEquals("The successor retains every inherited assertion type", beforeKeys, afterKeys);
            if (before.has("noteContains")) assertTrue("The successor retains or strengthens every inherited note assertion",
                    after.getJSONArray("noteContains").length() >= before.getJSONArray("noteContains").length());
            if (before.has("reverse")) assertEquals("The successor retains every inherited reverse assertion",
                    before.getJSONArray("reverse").length(), after.getJSONArray("reverse").length());
            assertFalse("Every exact fixture successor has a semantic review reason", change.getString("reason").isBlank());
            rows.put(index, after);
        }
        assertEquals("No inherited case is removed or added", overlay.getInt("caseCount"), rows.length());
        return rows;
    }

    private static boolean sameReviewedJson(Object before, Object actual) throws JSONException {
        if (before instanceof JSONObject left && actual instanceof JSONObject right) {
            Set<String> first = new HashSet<>(), second = new HashSet<>();
            left.keys().forEachRemaining(first::add);
            right.keys().forEachRemaining(second::add);
            if (!first.equals(second)) return false;
            for (String key : first) if (!sameReviewedJson(left.get(key), right.get(key))) return false;
            return true;
        }
        if (before instanceof JSONArray left && actual instanceof JSONArray right) {
            if (left.length() != right.length()) return false;
            for (int i = 0; i < left.length(); i++) if (!sameReviewedJson(left.get(i), right.get(i))) return false;
            return true;
        }
        return java.util.Objects.equals(before, actual);
    }

    private static JSONArray applyParaFiveFixtureTransitions(Path relative, byte[] original, JSONArray rows)
            throws Exception {
        JSONObject receipt = new JSONObject(Files.readString(REPO.resolve(
                "docs/easy-hindi-reviews/juz-05-deep-review-2026-12-09/native-transition-cases.json")));
        assertEquals("Exact Para 5 fixture successor schema", 1, receipt.getInt("schema"));
        assertEquals("Accepted Para 5 baseline", "5d376b0c7badfb3937517aa85a1144480b0c1f09",
                receipt.getString("baselineCommit"));
        String path = relative.toString();
        JSONObject files = receipt.getJSONObject("files");
        if (!files.has(path)) return rows;
        JSONObject file = files.getJSONObject(path);
        assertEquals("Historical fixture bytes stay immutable: " + path, file.getString("sha256"),
                java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(original)));
        int count = rows.length();
        assertEquals("Every historical case remains present", file.getInt("caseCount"), count);
        Set<Integer> replaced = new HashSet<>();
        JSONArray changes = receipt.getJSONArray("transitions");
        for (int i = 0; i < changes.length(); i++) {
            JSONObject change = changes.getJSONObject(i);
            if (!path.equals(change.getString("path"))) continue;
            int index = change.getInt("index");
            assertTrue("Each historical case has one exact successor", replaced.add(index) && index >= 0 && index < count);
            JSONObject before = change.getJSONObject("before"), after = change.getJSONObject("after");
            assertTrue("The exact old expectation must match before applying its successor",
                    sameReviewedJson(before, rows.getJSONObject(index)));
            String ref = before.optString("ref", before.optInt("surah") + ":" + before.optInt("ayah"));
            String nextRef = after.optString("ref", after.optInt("surah") + ":" + after.optInt("ayah"));
            assertEquals("A fixture successor cannot move to another ayah", ref, nextRef);
            String[] parts = ref.split(":");
            assertTrue("Only reviewed Para 5 expectations may change", Integer.parseInt(parts[0]) == 4
                    && Integer.parseInt(parts[1]) >= 24 && Integer.parseInt(parts[1]) <= 147);
            if (before.has("word")) assertEquals("Arabic identity is retained", before.getInt("word"), after.getInt("word"));
            if (before.has("replacementWord")) assertEquals("The reverse target is retained",
                    before.getInt("replacementWord"), after.getInt("replacementWord"));
            Set<String> oldKeys = new HashSet<>(), newKeys = new HashSet<>();
            before.keys().forEachRemaining(oldKeys::add); after.keys().forEachRemaining(newKeys::add);
            assertEquals("All inherited assertion kinds are retained", oldKeys, newKeys);
            for (String kind : new String[] {"pieces", "noteContains", "noteNotContains", "reverse"}) {
                if (before.has(kind)) assertTrue("A successor cannot remove inherited checks: " + kind,
                        after.getJSONArray(kind).length() >= before.getJSONArray(kind).length());
            }
            if (before.has("noteNotContains")) assertTrue("Forbidden meanings remain forbidden",
                    sameReviewedJson(before.getJSONArray("noteNotContains"), after.getJSONArray("noteNotContains")));
            assertFalse("Each successor has a concrete semantic reason", change.getString("reason").isBlank());
            rows.put(index, after);
        }
        assertEquals("No inherited case is added or removed", count, rows.length());
        return rows;
    }

    private static JSONArray reviewedCases(String directory, String file) throws Exception {
        Path relative = Path.of("docs/easy-hindi-reviews", directory, file);
        byte[] bytes = Files.readAllBytes(REPO.resolve(relative));
        JSONArray rows = new JSONArray(new String(bytes, java.nio.charset.StandardCharsets.UTF_8));
        rows = applyParaFiveFixtureTransitions(relative, bytes, rows);
        if (directory.equals("juz-13-deep-review-2026-12-08")) {
            return applyClarityCases(relative, bytes, paraThirteenFreshCases(file, bytes, rows));
        }
        JSONObject overlay = new JSONObject(Files.readString(REPO.resolve(
                "docs/easy-hindi-reviews/" + PARA_27_SECOND_REVIEW + "/native-fixture-transition-cases.json")));
        JSONArray transitions = overlay.getJSONArray("transitions");
        Set<Integer> replaced = new HashSet<>();
        for (int i = 0; i < transitions.length(); i++) {
            JSONObject change = transitions.getJSONObject(i);
            if (!directory.equals(change.getString("directory")) || !file.equals(change.getString("file"))) continue;
            String expectedHash = overlay.getJSONObject("files").getString(relative.toString());
            String actualHash = java.util.HexFormat.of().formatHex(
                    java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
            assertEquals("Inherited fixture bytes are immutable: " + relative, expectedHash, actualHash);
            int index = change.getInt("index");
            assertTrue("Each exact inherited case changes once", replaced.add(index));
            JSONObject before = change.getJSONObject("before"), after = change.getJSONObject("after");
            JSONObject identity = change.getJSONObject("identity");
            assertEquals(identity.getString("ref"), before.getString("ref"));
            assertEquals(identity.getInt("word"), before.getInt("word"));
            assertEquals("Migration keeps the same reviewed ayah", before.getString("ref"), after.getString("ref"));
            assertFalse("Each changed assertion has a review reason", change.getString("reason").isBlank());
            assertTrue("Inherited case must exactly match the documented before value: " + relative + " #" + index,
                    sameReviewedJson(before, rows.getJSONObject(index)));
            rows.put(index, after);
        }
        rows = applyParaEightFreshFixtureTransitions(relative, bytes,
                applyParaElevenFreshFixtureTransitions(relative, bytes,
                applyParaTenFixtureTransitions(relative, bytes,
                applyParaSixteenFreshFixtureTransitions(relative, bytes,
                applyParaEighteenFreshFixtureTransitions(relative, bytes,
                applyPara23FreshFixtureTransitions(directory, file, relative, bytes,
                applyPara22FreshFixtureTransitions(directory, file, relative, bytes,
                applyPara24FreshFixtureTransitions(directory, file, relative, bytes,
                        applyPara25FreshFixtureTransitions(directory, file, relative, bytes,
                                applyPara27FreshFixtureTransitions(directory, file, relative, bytes, rows))))))))));
        rows = applyParaThreeFreshFixtureTransitions(relative, bytes,
                applyParaFourFreshFixtureTransitions(relative, bytes,
                        applyParaTwoFreshFixtureTransitions(relative, bytes,
                                applyParaSixFreshFixtureTransitions(relative, bytes,
                                        applyParaSevenFreshFixtureTransitions(relative, bytes, rows)))));
        return applyClarityCases(relative, bytes, rows);
    }

    private static JSONArray applyClarityCases(Path relative, byte[] bytes, JSONArray rows) throws Exception {
        rows = applyEarlierClarityCases(relative, bytes, rows);
        // Earlier audit files stay immutable. Only replace reviewed Hindi wording
        // after validating the original bytes, predecessor and exact Arabic owner.
        byte[] record = Files.readAllBytes(REPO.resolve(
                "docs/easy-hindi-reviews/juz-20-30-clarity-2026-12-13-fixture-cases.json"));
        assertEquals("Known 1.3.101 fixture changes",
                "ee43e4c83b32add0305e0f4ef1777c92d27d6d51770706f7bc9b909929d3c19b",
                ReadingAlignment.sha256(record));
        JSONObject files = new JSONObject(new String(record, java.nio.charset.StandardCharsets.UTF_8))
                .getJSONObject("files");
        JSONObject fixture = files.optJSONObject(relative.toString());
        if (fixture == null) return rows;
        assertEquals(fixture.getString("sha256"), ReadingAlignment.sha256(bytes));
        JSONArray changes = fixture.getJSONArray("changes");
        Set<Integer> seen = new HashSet<>();
        for (int i = 0; i < changes.length(); i++) {
            JSONObject delta = changes.getJSONObject(i);
            int index = delta.getInt("index");
            JSONObject before = delta.getJSONObject("before"), after = delta.getJSONObject("after");
            assertTrue("Unique case in " + relative, seen.add(index));
            assertTrue("Exact predecessor " + relative + " #" + index,
                    sameReviewedJson(before, rows.getJSONObject(index)));
            assertEquals(before.getString("ref"), after.getString("ref"));
            assertEquals(before.optInt("word", -1), after.optInt("word", -1));
            if (before.has("pieces")) {
                assertEquals(before.getJSONArray("pieces").length(), after.getJSONArray("pieces").length());
            }
            if (before.has("reverse")) {
                JSONArray oldTaps = before.getJSONArray("reverse"), newTaps = after.getJSONArray("reverse");
                assertEquals(oldTaps.length(), newTaps.length());
                for (int n = 0; n < oldTaps.length(); n++) {
                    assertEquals(oldTaps.getJSONObject(n).getInt("word"), newTaps.getJSONObject(n).getInt("word"));
                }
            }
            rows.put(index, after);
        }
        return rows;
    }

    private static JSONArray applyEarlierClarityCases(Path relative, byte[] bytes,
            JSONArray rows) throws Exception {
        // Seventeen successors port the existing offline contract; fifty-two
        // more native successors follow the exact published 1.3.99/1.3.100
        // content deltas. Retain the old files, canonical word identities and
        // every native assertion, including the full shared possessive in 24:24.
        byte[] record = Files.readAllBytes(REPO.resolve(
                "docs/easy-hindi-reviews/juz-01-20-clarity-2026-12-13-native-fixture-cases.json"));
        assertEquals("Known published 1.3.99/1.3.100 native expectation migrations",
                "22369017072c5cd45ba16f113ba3667b773a9de2b70ad58bf6bfcd61b691e457",
                ReadingAlignment.sha256(record));
        JSONObject overlay = new JSONObject(new String(record, java.nio.charset.StandardCharsets.UTF_8));
        assertEquals(1, overlay.getInt("schema"));
        JSONObject publications = overlay.getJSONObject("publications");
        assertEquals("Only the two accepted editions have successors", 2, publications.length());
        for (String edition : List.of("1.3.99", "1.3.100")) {
            JSONObject publication = publications.getJSONObject(edition);
            byte[] publicationBytes = Files.readAllBytes(REPO.resolve(publication.getString("record")));
            assertEquals("The accepted content record is immutable: " + edition,
                    publication.getString("sha256"), ReadingAlignment.sha256(publicationBytes));
            assertEquals(edition, new JSONObject(new String(publicationBytes,
                    java.nio.charset.StandardCharsets.UTF_8)).getString("edition"));
        }
        JSONObject files = overlay.getJSONObject("files");
        assertEquals("Only thirty-five historical fixture files have native successors", 35, files.length());
        int changedCases = 0;
        for (java.util.Iterator<String> names = files.keys(); names.hasNext();) {
            changedCases += files.getJSONObject(names.next()).getJSONArray("changes").length();
        }
        assertEquals("Seventeen existing offline and fifty-two native wording successors remain exact", 69, changedCases);
        JSONObject fixture = files.optJSONObject(relative.toString());
        if (fixture == null) return rows;
        assertEquals("Sealed historical fixture bytes are unchanged: " + relative,
                fixture.getString("sha256"), ReadingAlignment.sha256(bytes));
        int originalCount = rows.length();
        assertEquals("Every inherited case remains present", fixture.getInt("caseCount"), originalCount);
        JSONArray changes = fixture.getJSONArray("changes");
        Set<Integer> seen = new HashSet<>();
        for (int i = 0; i < changes.length(); i++) {
            JSONObject delta = changes.getJSONObject(i);
            int index = delta.getInt("index");
            assertTrue("Each exact historical case changes once", seen.add(index));
            assertTrue("The historical case index remains valid", index >= 0 && index < originalCount);
            assertTrue("Each successor belongs to an authenticated publication",
                    publications.has(delta.getString("publication")));
            assertFalse("Each successor records its accepted-content provenance",
                    delta.getString("expectationProvenance").isBlank());
            assertFalse("Each changed expectation has a concrete wording reason", delta.getString("reason").isBlank());
            JSONObject before = delta.getJSONObject("before"), after = delta.getJSONObject("after");
            assertTrue("Exact inherited predecessor " + relative + " #" + index,
                    sameReviewedJson(before, rows.getJSONObject(index)));
            assertFalse("Only an actual accepted wording change may replace a case", sameReviewedJson(before, after));
            boolean hasRef = before.has("ref");
            assertEquals("The existing reference schema is retained", hasRef, after.has("ref"));
            if (hasRef) {
                assertFalse("Explicit refs do not mix numeric identity fields", before.has("surah") || before.has("ayah")
                        || after.has("surah") || after.has("ayah"));
                assertEquals("The original ayah identity is retained", before.getString("ref"), after.getString("ref"));
            } else {
                assertTrue("The other existing schema requires both numeric coordinates",
                        before.has("surah") && before.has("ayah") && after.has("surah") && after.has("ayah"));
                assertEquals("The original numeric surah is retained", before.getInt("surah"), after.getInt("surah"));
                assertEquals("The original numeric ayah is retained", before.getInt("ayah"), after.getInt("ayah"));
            }
            assertEquals("The original Arabic word identity is retained", before.optInt("word", -1), after.optInt("word", -1));
            if (before.has("primary") || before.has("owners")) {
                assertTrue("Shared grammar keeps its explicit primary and complete owner set",
                        before.has("primary") && before.has("owners") && after.has("primary") && after.has("owners"));
                assertEquals("The exact shared primary is retained", before.getInt("primary"), after.getInt("primary"));
                assertTrue("Every shared Arabic identity remains unchanged",
                        sameReviewedJson(before.getJSONArray("owners"), after.getJSONArray("owners")));
            }
            Set<String> oldKeys = new HashSet<>(), newKeys = new HashSet<>();
            before.keys().forEachRemaining(oldKeys::add);
            after.keys().forEachRemaining(newKeys::add);
            assertEquals("No inherited assertion type is removed", oldKeys, newKeys);
            for (String key : oldKeys) if (before.get(key) instanceof JSONArray oldItems) {
                JSONArray newItems = after.getJSONArray(key);
                assertEquals("All inherited checks remain active: " + key, oldItems.length(), newItems.length());
                for (int n = 0; n < oldItems.length(); n++) if (oldItems.get(n) instanceof JSONObject oldItem) {
                    JSONObject newItem = newItems.getJSONObject(n);
                    assertEquals("Nested Arabic ownership is unchanged: " + key,
                            oldItem.optInt("word", -1), newItem.optInt("word", -1));
                    Set<String> oldItemKeys = new HashSet<>(), newItemKeys = new HashSet<>();
                    oldItem.keys().forEachRemaining(oldItemKeys::add);
                    newItem.keys().forEachRemaining(newItemKeys::add);
                    assertEquals("Every literal/reverse assertion field remains", oldItemKeys, newItemKeys);
                }
            }
            if (before.has("noteNotContains")) assertTrue("Forbidden meanings remain forbidden",
                    sameReviewedJson(before.get("noteNotContains"), after.get("noteNotContains")));
            rows.put(index, after);
        }
        assertEquals("No historical case is removed or added", originalCount, rows.length());
        return rows;
    }

    private static JSONArray applyParaThreeFreshFixtureTransitions(Path relative,
            byte[] bytes, JSONArray rows) throws Exception {
        byte[] contractBytes = Files.readAllBytes(REPO.resolve("docs/easy-hindi-reviews/"
                + PARA_3_FRESH_REREAD + "/native-fixture-transitions.json"));
        assertEquals("Only the exact reviewed Para 3 predecessor/successor assertions are accepted",
                "96d213c6d936b3d7587bab8a6aa59931fa907fb983d10c70974e865ba47b5075",
                ReadingAlignment.sha256(contractBytes));
        JSONObject contract = new JSONObject(new String(contractBytes, java.nio.charset.StandardCharsets.UTF_8));
        assertEquals(1, contract.getInt("schema"));
        assertEquals("6e57ebdb05fff2bc59a812d89bf5717125f20447", contract.getString("baseline"));
        assertEquals("The predecessor overlay remains active",
                PARA_4_FRESH_REREAD + "/native-fixture-transitions.json", contract.getString("appliesAfter"));
        Map<String, Set<Integer>> permitted = Map.of(
                "docs/easy-hindi-reviews/juz-03-deep-review-2026-12-07/note-cases.json", Set.of(25, 94, 95, 117, 118, 125, 139),
                "docs/easy-hindi-reviews/juz-03-deep-review-2026-12-07/literal-cases.json", Set.of(40, 122, 123),
                "docs/easy-hindi-reviews/juz-03-deep-review-2026-12-07/base-cases.json", Set.of(8),
                "docs/easy-hindi-reviews/juz-03-deep-review-2026-12-07/reverse-cases.json", Set.of(134, 135));
        JSONObject files = contract.getJSONObject("files");
        Set<String> fileNames = new HashSet<>();
        files.keys().forEachRemaining(fileNames::add);
        assertEquals("Only four immutable Para 3 fixture files have reviewed successors", permitted.keySet(), fileNames);
        String current = relative.toString();
        if (!permitted.containsKey(current)) return rows;
        JSONObject file = files.getJSONObject(current);
        assertEquals("Historical fixture bytes cannot be rewritten", file.getString("sha256"), ReadingAlignment.sha256(bytes));
        int beforeCount = rows.length();
        assertEquals("No historical case disappeared", file.getInt("caseCount"), beforeCount);
        JSONArray changes = file.getJSONArray("replacements");
        assertEquals("Only the exact reviewed case indices change", permitted.get(current).size(), changes.length());
        Set<Integer> seen = new HashSet<>();
        for (int i = 0; i < changes.length(); i++) {
            JSONObject change = changes.getJSONObject(i);
            int index = change.getInt("index");
            assertTrue("An original assertion changes once", seen.add(index));
            assertTrue("The transition cannot target another assertion", permitted.get(current).contains(index));
            JSONObject before = change.getJSONObject("before"), after = change.getJSONObject("after");
            assertTrue("Complete independently recorded predecessor must match",
                    sameReviewedJson(before, rows.getJSONObject(index)));
            assertEquals("An existing word expectation retains its exact Arabic identity", before.getInt("word"), after.getInt("word"));
            String ref = before.has("ref") ? before.getString("ref")
                    : before.getInt("surah") + ":" + before.getInt("ayah");
            String afterRef = after.has("ref") ? after.getString("ref")
                    : after.getInt("surah") + ":" + after.getInt("ayah");
            assertEquals("The assertion remains on its original ayah", ref, afterRef);
            String[] parts = ref.split(":");
            assertTrue("Fixture migration stays within Para 3", inTanzilJuzRange(3, 3,
                    Integer.parseInt(parts[0]), Integer.parseInt(parts[1])));
            Set<String> beforeKeys = new HashSet<>(), afterKeys = new HashSet<>();
            before.keys().forEachRemaining(beforeKeys::add); after.keys().forEachRemaining(afterKeys::add);
            assertEquals("No assertion field is removed", beforeKeys, afterKeys);
            assertFalse("A semantic or prose-anchor reason is required", change.getString("reason").isBlank());
            rows.put(index, after);
        }
        assertEquals("Every approved successor is applied exactly once", permitted.get(current), seen);
        assertEquals("Every original assertion is still exercised", beforeCount, rows.length());
        return rows;
    }

    private static JSONArray applyParaFourFreshFixtureTransitions(Path relative,
            byte[] bytes, JSONArray rows) throws Exception {
        byte[] contractBytes = Files.readAllBytes(REPO.resolve("docs/easy-hindi-reviews/"
                + PARA_4_FRESH_REREAD + "/native-fixture-transitions.json"));
        assertEquals("Only the exact reviewed Para 4 predecessor/successor assertions are accepted",
                "c1677768c9a745c865ceb413ccbb6087e76f30359804cbfab0c0a146cf28bcc0",
                ReadingAlignment.sha256(contractBytes));
        JSONObject contract = new JSONObject(new String(contractBytes, java.nio.charset.StandardCharsets.UTF_8));
        assertEquals(1, contract.getInt("schema"));
        assertEquals("c83ce2e6da8cac3f3982211cea2a14fb8cf67980", contract.getString("baseline"));
        Map<String, Set<Integer>> permitted = Map.of(
                "docs/easy-hindi-reviews/juz-04-focused-audit-2026-12-05/literal-cases.json", Set.of(22, 43, 44),
                "docs/easy-hindi-reviews/juz-04-word-review-2026-12-07/literal-cases.json", Set.of(109, 143, 144, 168, 169, 184),
                "docs/easy-hindi-reviews/juz-04-word-review-2026-12-07/reverse-cases.json", Set.of(160, 161, 192, 193, 212));
        JSONObject files = contract.getJSONObject("files");
        Set<String> fileNames = new HashSet<>();
        files.keys().forEachRemaining(fileNames::add);
        assertEquals("Only three immutable Para 4 fixture files have reviewed successors", permitted.keySet(), fileNames);
        String current = relative.toString();
        if (!permitted.containsKey(current)) return rows;
        JSONObject file = files.getJSONObject(current);
        assertEquals("Historical fixture bytes cannot be rewritten", file.getString("sha256"), ReadingAlignment.sha256(bytes));
        int beforeCount = rows.length();
        assertEquals("No historical case disappeared", file.getInt("caseCount"), beforeCount);
        JSONArray changes = file.getJSONArray("replacements");
        assertEquals("Only the exact reviewed case indices change", permitted.get(current).size(), changes.length());
        Set<Integer> seen = new HashSet<>();
        for (int i = 0; i < changes.length(); i++) {
            JSONObject change = changes.getJSONObject(i);
            int index = change.getInt("index");
            assertTrue("An original assertion changes once", seen.add(index));
            assertTrue("The transition cannot target another assertion", permitted.get(current).contains(index));
            JSONObject before = change.getJSONObject("before"), after = change.getJSONObject("after");
            assertTrue("Complete independently recorded predecessor must match",
                    sameReviewedJson(before, rows.getJSONObject(index)));
            assertEquals("An existing word expectation retains its exact Arabic identity", before.getInt("word"), after.getInt("word"));
            String ref = before.has("ref") ? before.getString("ref")
                    : before.getInt("surah") + ":" + before.getInt("ayah");
            String afterRef = after.has("ref") ? after.getString("ref")
                    : after.getInt("surah") + ":" + after.getInt("ayah");
            assertEquals("The assertion remains on its original ayah", ref, afterRef);
            String[] parts = ref.split(":");
            assertTrue("Fixture migration stays within Para 4", inTanzilJuzRange(4, 4,
                    Integer.parseInt(parts[0]), Integer.parseInt(parts[1])));
            Set<String> beforeKeys = new HashSet<>(), afterKeys = new HashSet<>();
            before.keys().forEachRemaining(beforeKeys::add); after.keys().forEachRemaining(afterKeys::add);
            assertEquals("No assertion field is removed", beforeKeys, afterKeys);
            assertFalse("A semantic or prose-anchor reason is required", change.getString("reason").isBlank());
            rows.put(index, after);
        }
        assertEquals("Every approved successor is applied exactly once", permitted.get(current), seen);
        assertEquals("Every original assertion is still exercised", beforeCount, rows.length());
        return rows;
    }

    private static JSONArray applyParaTwoFreshFixtureTransitions(Path relative,
            byte[] bytes, JSONArray rows) throws Exception {
        String permitted = "docs/easy-hindi-reviews/juz-02-word-review-2026-12-07/reverse-cases.json";
        if (!relative.toString().equals(permitted)) return rows;
        byte[] overlayBytes = Files.readAllBytes(REPO.resolve("docs/easy-hindi-reviews/"
                + PARA_2_FRESH_REREAD + "/native-fixture-transition-cases.json"));
        assertEquals("Only the independently reread Para 2 successor is accepted",
                "e66396b42ddd89877e9bb220716e39917e88541cd908872ea12662504cc1fb34", ReadingAlignment.sha256(overlayBytes));
        JSONObject overlay = new JSONObject(new String(overlayBytes, java.nio.charset.StandardCharsets.UTF_8));
        assertEquals("Exact Para 2 successor schema", 1, overlay.getInt("schema"));
        assertEquals("The successor names the accepted main baseline",
                "c83ce2e6da8cac3f3982211cea2a14fb8cf67980", overlay.getString("baselineCommit"));
        JSONObject files = overlay.getJSONObject("files");
        assertEquals("Only one historical fixture requires a semantic successor", 1, files.length());
        JSONObject file = files.getJSONObject(permitted);
        assertEquals("The complete historical reverse fixture remains byte-identical",
                file.getString("sha256"), ReadingAlignment.sha256(bytes));
        assertEquals("The complete historical inventory remains recorded", 95, file.getInt("caseCount"));
        assertEquals("All historical reverse cases remain active", 95, rows.length());
        JSONArray replacements = file.getJSONArray("replacements");
        assertEquals("Exactly one independently read reverse expectation changes", 1, replacements.length());
        JSONObject change = replacements.getJSONObject(0);
        assertEquals("Only the reviewed preposition index can change", 8, change.getInt("index"));
        JSONObject before = change.getJSONObject("before"), after = change.getJSONObject("after");
        assertTrue("The complete historical assertion must match its predecessor",
                sameReviewedJson(before, rows.getJSONObject(8)));
        assertEquals("The corrected reverse target remains in the reviewed ayah", "2:169", before.getString("ref"));
        assertEquals("The historical primary was the second coordinated noun", 4, before.getInt("word"));
        assertEquals("The precise primary bears the explicit Arabic preposition", 3, after.getInt("word"));
        JSONObject expected = new JSONObject(before.toString());
        expected.put("word", 3);
        assertTrue("The original Hindi anchor, fragment and every assertion type remain",
                sameReviewedJson(expected, after));
        assertFalse("The successor has an explicit semantic reason", change.getString("reason").isBlank());
        rows.put(8, after);
        assertEquals("No inherited case is removed or added", 95, rows.length());
        return rows;
    }

    private static JSONArray applyParaSixFreshFixtureTransitions(Path relative,
            byte[] bytes, JSONArray rows) throws Exception {
        String prefix = "docs/easy-hindi-reviews/";
        Map<String, Set<Integer>> permitted = Map.of(
                prefix + "juz-05-10-rereview-2026-12-07/literal-cases.json", Set.of(61),
                prefix + "juz-06-07-fixes-2026-12-07/literal-cases.json", Set.of(1),
                prefix + "juz-06-complete-audit-2026-12-07/base-cases.json", Set.of(1, 2, 4, 5, 11, 13, 16, 20, 21, 28, 29, 31, 32),
                prefix + "juz-06-complete-audit-2026-12-07/literal-cases.json", Set.of(37, 49, 51, 52, 61, 68, 72, 74, 96),
                prefix + "juz-06-complete-audit-2026-12-07/note-cases.json", Set.of(0, 1, 8),
                prefix + "juz-06-complete-audit-2026-12-07/reverse-cases.json", Set.of(39, 40),
                prefix + "juz-06-focused-audit-2026-12-05/literal-cases.json", Set.of(34, 48, 56, 60, 61, 74, 76, 77, 89, 97, 99, 116));
        String current = relative.toString();
        if (!permitted.containsKey(current)) return rows;
        byte[] contractBytes = Files.readAllBytes(REPO.resolve(prefix + PARA_6_FRESH_REREAD
                + "/native-fixture-transitions.json"));
        assertEquals("Only the exact independently reread Para 6 successors are accepted",
                "d809a8e1b196dc5622d049bbbf62f999a04d95ff4358956c8bc5f93d8655e09d",
                ReadingAlignment.sha256(contractBytes));
        JSONObject contract = new JSONObject(new String(contractBytes, java.nio.charset.StandardCharsets.UTF_8));
        assertEquals("Supported exact Para 6 fixture transition schema", 1, contract.getInt("schema"));
        assertEquals("The accepted pre-review main commit is explicit",
                "c83ce2e6da8cac3f3982211cea2a14fb8cf67980", contract.getString("baselineCommit"));
        assertEquals("All forty-one reviewed legacy assertions retain exact successors", 41,
                contract.getInt("transitionCount"));
        JSONObject files = contract.getJSONObject("files");
        Set<String> paths = new HashSet<>(); files.keys().forEachRemaining(paths::add);
        assertEquals("Only seven exact historical fixture files receive Para 6 successors", permitted.keySet(), paths);
        JSONObject recorded = files.getJSONObject(current);
        assertEquals("Historical fixture bytes remain unchanged: " + current,
                recorded.getString("sha256"), ReadingAlignment.sha256(bytes));
        int originalCount = rows.length();
        assertEquals("Every historical assertion remains active", recorded.getInt("caseCount"), originalCount);
        JSONArray replacements = recorded.getJSONArray("replacements");
        assertEquals("Only the exact documented indices are replaced", permitted.get(current).size(), replacements.length());
        Set<Integer> seen = new HashSet<>();
        for (int index = 0; index < replacements.length(); index++) {
            JSONObject change = replacements.getJSONObject(index);
            int position = change.getInt("index");
            assertTrue("Every Para 6 assertion changes once", seen.add(position));
            assertTrue("Only an explicitly reviewed index changes", permitted.get(current).contains(position));
            JSONObject before = change.getJSONObject("before"), after = change.getJSONObject("after");
            assertTrue("The entire effective predecessor is authenticated after earlier overlays: " + current + " #" + position,
                    sameReviewedJson(before, rows.getJSONObject(position)));
            String beforeRef = before.has("ref") ? before.getString("ref")
                    : before.getInt("surah") + ":" + before.getInt("ayah");
            String afterRef = after.has("ref") ? after.getString("ref")
                    : after.getInt("surah") + ":" + after.getInt("ayah");
            assertEquals("A successor retains its canonical ayah", beforeRef, afterRef);
            String[] ref = beforeRef.split(":");
            assertTrue("Only Para 6 receives successors", inTanzilJuzRange(6, 6,
                    Integer.parseInt(ref[0]), Integer.parseInt(ref[1])));
            if (current.equals(prefix + "juz-06-complete-audit-2026-12-07/reverse-cases.json") && position == 40) {
                assertEquals("The only corrected primary is the preventive negative in 5:49", "5:49", beforeRef);
                assertEquals("Old negative primary was the positive misleading verb", 12, before.getInt("word"));
                assertEquals("The reviewed negative belongs to the purpose connector", 11, after.getInt("word"));
                assertEquals("The same retained Hindi target is tested", "न", before.getString("text"));
                assertEquals(before.getString("text"), after.getString("text"));
                assertEquals("The historical Hindi anchor remains identical",
                        before.getString("anchor"), after.getString("anchor"));
            } else {
                assertEquals("Every other case retains its Arabic identity", before.getInt("word"), after.getInt("word"));
            }
            Set<String> beforeKeys = new HashSet<>(), afterKeys = new HashSet<>();
            before.keys().forEachRemaining(beforeKeys::add); after.keys().forEachRemaining(afterKeys::add);
            assertEquals("No original assertion type is removed", beforeKeys, afterKeys);
            if (before.has("pieces")) assertTrue("No independent literal-fragment assertion is discarded",
                    after.getJSONArray("pieces").length() >= before.getJSONArray("pieces").length());
            if (before.has("noteContains")) assertFalse("The corrected card still has a visible-note assertion",
                    after.getString("noteContains").isBlank());
            assertFalse("Each exact successor has a semantic review reason", change.getString("reason").isBlank());
            assertFalse("Each successor makes a specific correction", sameReviewedJson(before, after));
            rows.put(position, after);
        }
        assertEquals("No other historical index can change", permitted.get(current), seen);
        assertEquals("No inherited case is added or removed", originalCount, rows.length());
        return rows;
    }

    private static JSONArray applyParaEightFreshFixtureTransitions(Path relative,
            byte[] bytes, JSONArray rows) throws Exception {
        String prefix = "docs/easy-hindi-reviews/juz-08-10-final-audit-2026-12-07/";
        Map<String, Set<Integer>> permitted = Map.of(
                prefix + "literal-cases.json", Set.of(15, 35, 198, 283, 290, 291),
                prefix + "reverse-cases.json", Set.of(16, 190, 246, 251, 252),
                prefix + "base-cases.json", Set.of(12, 248, 272, 273, 277));
        String current = relative.toString();
        if (!permitted.containsKey(current)) return rows;
        Path path = REPO.resolve("docs/easy-hindi-reviews/" + PARA_8_FRESH_REREAD
                + "/native-fixture-transitions.json");
        byte[] overlayBytes = Files.readAllBytes(path);
        assertEquals("Only the exact independently reviewed Para 8 successors are accepted",
                "141ca8399c42851227f46b28be3ff60155d4b3e6233d088efccdd7c9dd0abe69",
                ReadingAlignment.sha256(overlayBytes));
        JSONObject overlay = new JSONObject(new String(overlayBytes, java.nio.charset.StandardCharsets.UTF_8));
        assertEquals(1, overlay.getInt("schema"));
        assertEquals("0e6b6c88084d6959e15a15cc624acd9dc6bd3a21", overlay.getString("baselineCommit"));
        assertEquals("Sixteen exact historical cases have reviewed successors", 16, overlay.getInt("transitionCount"));
        JSONObject files = overlay.getJSONObject("files");
        Set<String> recordedPaths = new HashSet<>(); files.keys().forEachRemaining(recordedPaths::add);
        assertEquals("No other fixture can be changed by the Para 8 overlay", permitted.keySet(), recordedPaths);
        JSONObject recorded = files.getJSONObject(current);
        assertEquals("Historical fixture bytes remain unchanged: " + current,
                recorded.getString("sha256"), ReadingAlignment.sha256(bytes));
        int originalCount = rows.length();
        assertEquals("All inherited cases remain active", recorded.getInt("caseCount"), originalCount);
        JSONArray replacements = recorded.getJSONArray("replacements");
        Set<Integer> seen = new HashSet<>();
        for (int index = 0; index < replacements.length(); index++) {
            JSONObject change = replacements.getJSONObject(index);
            int position = change.getInt("index");
            assertTrue("Each reviewed assertion changes once", seen.add(position));
            JSONObject before = change.getJSONObject("before"), after = change.getJSONObject("after");
            assertTrue("The whole inherited assertion matches before replacement: " + current + " #" + position,
                    sameReviewedJson(before, rows.getJSONObject(position)));
            assertEquals("The reviewed ayah is unchanged", before.getString("ref"), after.getString("ref"));
            assertEquals("The tapped Arabic word is unchanged", before.getInt("word"), after.getInt("word"));
            String[] ref = before.getString("ref").split(":");
            assertTrue("Only Para 8 assertions receive successors", inTanzilJuzRange(8, 8,
                    Integer.parseInt(ref[0]), Integer.parseInt(ref[1])));
            Set<String> beforeKeys = new HashSet<>(), afterKeys = new HashSet<>();
            before.keys().forEachRemaining(beforeKeys::add); after.keys().forEachRemaining(afterKeys::add);
            assertEquals("Every original assertion type remains", beforeKeys, afterKeys);
            assertFalse("The exact successor has a semantic reason", change.getString("reason").isBlank());
            assertFalse("A successor makes an actual reviewed correction", sameReviewedJson(before, after));
            rows.put(position, after);
        }
        assertEquals("Only the explicitly reviewed indices can change", permitted.get(current), seen);
        assertEquals("No inherited assertion is removed or added", originalCount, rows.length());
        return rows;
    }

    private static JSONArray applyParaSevenFreshFixtureTransitions(Path relative,
            byte[] bytes, JSONArray rows) throws Exception {
        byte[] contractBytes = Files.readAllBytes(REPO.resolve("docs/easy-hindi-reviews/"
                + PARA_7_FRESH_REREAD + "/native-fixture-transitions.json"));
        assertEquals("Only the exact independently reread Para 7 historical successors are accepted",
                "69e5544c11077ff1283d25ae6cd5170eb9c9fb499bb7655b8f3e3100accade35",
                ReadingAlignment.sha256(contractBytes));
        JSONObject contract = new JSONObject(new String(contractBytes, java.nio.charset.StandardCharsets.UTF_8));
        assertEquals("Supported exact Para 7 fixture transition schema", 1, contract.getInt("schema"));
        Set<String> permitted = Set.of(
                "docs/easy-hindi-reviews/juz-05-10-rereview-2026-12-07/literal-cases.json",
                "docs/easy-hindi-reviews/juz-05-10-rereview-2026-12-07/reverse-cases.json",
                "docs/easy-hindi-reviews/juz-06-07-fixes-2026-12-07/note-cases.json");
        JSONObject files = contract.getJSONObject("files");
        Set<String> paths = new HashSet<>();
        files.keys().forEachRemaining(paths::add);
        assertEquals("Only three exact historical fixture files receive Para 7 successors", permitted, paths);
        String current = relative.toString();
        if (!permitted.contains(current)) return rows;
        JSONObject preserved = files.getJSONObject(current);
        assertEquals("The complete historical fixture remains byte-identical: " + current,
                preserved.getString("sha256"), ReadingAlignment.sha256(bytes));
        int originalCount = rows.length();
        assertEquals("All historical cases remain present before the Para 7 overlay",
                preserved.getInt("caseCount"), originalCount);
        Set<Integer> expectedIndices = current.endsWith("/literal-cases.json") ? Set.of(86)
                : current.endsWith("/reverse-cases.json") ? Set.of(123, 124)
                : Set.of(20, 21, 27, 43, 44, 55);
        JSONArray replacements = preserved.getJSONArray("replacements");
        assertEquals("Only the specifically reviewed historical cases change", expectedIndices.size(), replacements.length());
        Set<Integer> replaced = new HashSet<>();
        for (int i = 0; i < replacements.length(); i++) {
            JSONObject change = replacements.getJSONObject(i);
            int index = change.getInt("index");
            assertTrue("Every exact historical case changes once", replaced.add(index));
            assertTrue("Only approved historical indices can change", expectedIndices.contains(index));
            JSONObject before = change.getJSONObject("before"), after = change.getJSONObject("after");
            assertTrue("The full predecessor must match the retained case: " + current + " #" + index,
                    sameReviewedJson(before, rows.getJSONObject(index)));
            assertEquals("A successor retains its original ayah", before.getString("ref"), after.getString("ref"));
            assertEquals("A successor retains its original Arabic word", before.getInt("word"), after.getInt("word"));
            String[] ref = before.getString("ref").split(":");
            assertTrue("Only Para 7 content receives a successor", inTanzilJuzRange(7, 7,
                    Integer.parseInt(ref[0]), Integer.parseInt(ref[1])));
            Set<String> beforeKeys = new HashSet<>(), afterKeys = new HashSet<>();
            before.keys().forEachRemaining(beforeKeys::add);
            after.keys().forEachRemaining(afterKeys::add);
            assertEquals("No historical assertion type is removed", beforeKeys, afterKeys);
            if (before.has("pieces")) assertEquals("Every independently reviewed literal fragment remains asserted",
                    before.getJSONArray("pieces").length(), after.getJSONArray("pieces").length());
            if (before.has("noteContains")) assertFalse("Every corrected card retains a visible-note assertion",
                    after.getString("noteContains").isBlank());
            assertFalse("Every exact successor has a semantic review reason", change.getString("reason").isBlank());
            assertFalse("Every exact successor makes a specific correction", sameReviewedJson(before, after));
            rows.put(index, after);
        }
        assertEquals("All and only the approved historical cases are replaced", expectedIndices, replaced);
        assertEquals("No historical case is dropped or added", originalCount, rows.length());
        return rows;
    }

    private static JSONArray applyParaElevenFreshFixtureTransitions(Path relative,
            byte[] bytes, JSONArray rows) throws Exception {
        JSONObject overlay = new JSONObject(Files.readString(REPO.resolve(
                "docs/easy-hindi-reviews/" + PARA_11_FRESH_REREAD + "/native-fixture-transitions.json")));
        assertEquals("Supported exact Para 11 fixture transition schema", 1, overlay.getInt("schema"));
        assertEquals("Known fresh Para 11 reading baseline", "3494c42760bf614c649965ddd54f609eb302202b",
                overlay.getString("baselineCommit"));
        Set<String> permitted = Set.of(
                "docs/easy-hindi-reviews/juz-11-word-review-2026-12-07/literal-cases.json",
                "docs/easy-hindi-reviews/juz-11-word-review-2026-12-07/reverse-cases.json",
                "docs/easy-hindi-reviews/juz-11-word-review-2026-12-07/note-cases.json");
        JSONObject files = overlay.getJSONObject("files");
        Set<String> recordedFiles = new HashSet<>();
        files.keys().forEachRemaining(recordedFiles::add);
        assertFalse("The fresh review has explicit preserved-fixture successors", recordedFiles.isEmpty());
        assertTrue("Only historical Para 11 fixtures may receive reviewed successors",
                permitted.containsAll(recordedFiles));
        String current = relative.toString();
        int originalCount = rows.length();
        for (String path : recordedFiles) {
            JSONObject recorded = files.getJSONObject(path);
            assertTrue("Historical fixture hashes use the full SHA-256 identity",
                    recorded.getString("sha256").matches("[0-9a-f]{64}"));
            int caseCount = recorded.getInt("caseCount");
            assertTrue("Every historical fixture retains its assertions", caseCount > 0);
            if (path.equals(current)) {
                assertEquals("Exact historical fixture bytes remain unchanged: " + current,
                        recorded.getString("sha256"), java.util.HexFormat.of().formatHex(
                                java.security.MessageDigest.getInstance("SHA-256").digest(bytes)));
                assertEquals("Every historical assertion remains present: " + current, caseCount, originalCount);
            }
            JSONArray replacements = recorded.getJSONArray("replacements");
            assertTrue("Each recorded fixture has an explicit reviewed successor", replacements.length() > 0);
            Set<Integer> replaced = new HashSet<>();
            for (int index = 0; index < replacements.length(); index++) {
                JSONObject change = replacements.getJSONObject(index);
                int rowIndex = change.getInt("index");
                assertTrue("Each preserved assertion receives one successor", replaced.add(rowIndex));
                assertTrue("Every historical assertion index remains valid", rowIndex >= 0 && rowIndex < caseCount);
                JSONObject before = change.getJSONObject("before"), after = change.getJSONObject("after");
                assertEquals("The successor retains the same reviewed ayah", before.getString("ref"), after.getString("ref"));
                String[] ref = before.getString("ref").split(":");
                assertTrue("Only Para 11 assertions have successors",
                        inTanzilJuzRange(11, 11, Integer.parseInt(ref[0]), Integer.parseInt(ref[1])));
                assertEquals("The successor retains the same reviewed Arabic word", before.getInt("word"), after.getInt("word"));
                Set<String> beforeKeys = new HashSet<>(), afterKeys = new HashSet<>();
                before.keys().forEachRemaining(beforeKeys::add);
                after.keys().forEachRemaining(afterKeys::add);
                assertEquals("Every inherited assertion type remains active", beforeKeys, afterKeys);
                assertFalse("Every successor has a specific semantic review reason", change.getString("reason").isBlank());
                assertFalse("Every successor makes an actual reviewed correction", sameReviewedJson(before, after));
                if (!path.equals(current)) continue;
                assertTrue("The predecessor must match the exact preserved assertion: " + path + " #" + rowIndex,
                        sameReviewedJson(before, rows.getJSONObject(rowIndex)));
                rows.put(rowIndex, after);
            }
        }
        assertEquals("No historical assertion is removed or added", originalCount, rows.length());
        return rows;
    }

    private static JSONArray applyParaTenFixtureTransitions(Path relative,
            byte[] bytes, JSONArray rows) throws Exception {
        JSONObject overlay = new JSONObject(Files.readString(REPO.resolve(
                "docs/easy-hindi-reviews/" + PARA_10_DEEP_REVIEW + "/native-fixture-transition-cases.json")));
        assertEquals("Known Para 10 review baseline", "3494c42760bf614c649965ddd54f609eb302202b",
                overlay.getString("baselineCommit"));
        assertEquals("8:41", overlay.getJSONObject("scope").getString("first"));
        assertEquals("9:92", overlay.getJSONObject("scope").getString("last"));
        Set<String> permitted = new HashSet<>();
        for (String directory : List.of("juz-08-10-final-audit-2026-12-07", "juz-05-10-rereview-2026-12-07")) {
            for (String file : List.of("literal-cases.json", "reverse-cases.json", "base-cases.json", "note-cases.json")) {
                permitted.add("docs/easy-hindi-reviews/" + directory + "/" + file);
            }
        }
        Set<String> files = new HashSet<>(), observed = new HashSet<>(), seen = new HashSet<>();
        overlay.getJSONObject("files").keys().forEachRemaining(files::add);
        assertTrue("Only retained Para 5–10 fixture families may transition",
                !files.isEmpty() && permitted.containsAll(files));
        String relativeName = relative.toString();
        if (!files.contains(relativeName)) return rows;
        assertEquals("Historical Para 10 fixture bytes remain immutable",
                overlay.getJSONObject("files").getString(relativeName),
                java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes)));
        int count = rows.length();
        JSONArray changes = overlay.getJSONArray("transitions");
        for (int i = 0; i < changes.length(); i++) {
            JSONObject change = changes.getJSONObject(i);
            String path = "docs/easy-hindi-reviews/" + change.getString("directory") + "/" + change.getString("file");
            assertTrue("Each transition has an authenticated predecessor file", files.contains(path));
            observed.add(path);
            int index = change.getInt("index");
            assertTrue("Each exact assertion changes once", index >= 0 && seen.add(path + "#" + index));
            JSONObject identity = change.getJSONObject("identity");
            JSONObject before = change.getJSONObject("before"), after = change.getJSONObject("after");
            String ref = identity.getString("ref");
            assertEquals(ref, before.getString("ref"));
            assertEquals(ref, after.getString("ref"));
            assertEquals(identity.getInt("word"), before.getInt("word"));
            assertEquals(identity.getInt("word"), after.getInt("word"));
            String[] coordinate = ref.split(":");
            assertTrue("Only reviewed Para 10 assertions may transition", inTanzilJuzRange(10, 10,
                    Integer.parseInt(coordinate[0]), Integer.parseInt(coordinate[1])));
            assertFalse("Each correction needs its semantic reason", change.getString("reason").isBlank());
            assertFalse("A transition must change its reviewed expectation", sameReviewedJson(before, after));
            if (!path.equals(relativeName)) continue;
            assertTrue("The historical assertion is in range", index < count);
            assertTrue("Retain the exact historical assertion: " + path + "#" + index,
                    sameReviewedJson(before, rows.getJSONObject(index)));
            rows.put(index, after);
        }
        assertEquals("Every authenticated file has reviewed corrections", files, observed);
        assertEquals("No historical assertion is added or removed", count, rows.length());
        return rows;
    }

    private static JSONArray paraThirteenFreshCases(String file, byte[] original, JSONArray rows) throws Exception {
        byte[] raw = Files.readAllBytes(REPO.resolve(
                "docs/easy-hindi-reviews/juz-13-fresh-reread-2026-12-09/fixture-successors.json"));
        assertEquals("Independently reviewed Para 13 fixture successors remain immutable",
                "900a6d1348f9e4b9e4ca0fc60dd1dec1632018fc474d4dd35ecd17ff209a14cc",
                java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(raw)));
        JSONObject contract = new JSONObject(new String(raw, java.nio.charset.StandardCharsets.UTF_8));
        assertEquals("Every inherited Para 13 fixture file is preserved", contract.getJSONObject("files").getString(file),
                java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(original)));
        JSONArray replacements = contract.getJSONArray("replacements");
        for (int i = 0; i < replacements.length(); i++) {
            JSONObject item = replacements.getJSONObject(i);
            if (!file.equals(item.getString("file"))) continue;
            assertFalse("Exact replacement needs its reading reason", item.getString("reason").isBlank());
            JSONObject before = item.getJSONObject("before");
            int found = -1;
            for (int j = 0; j < rows.length(); j++) {
                if (sameReviewedJson(before, rows.getJSONObject(j))) {
                    assertEquals("Exactly one inherited case is replaced", -1, found);
                    found = j;
                }
            }
            assertTrue("Exact inherited expectation still exists", found >= 0);
            if (item.isNull("after")) {
                assertEquals("Only an explicitly disproved shared allowance may be removed", "shared-cases.json", file);
                rows.remove(found);
            } else {
                JSONObject after = item.getJSONObject("after");
                assertEquals("A corrected fixture retains its ayah", before.getString("ref"), after.getString("ref"));
                rows.put(found, after);
            }
        }
        JSONArray added = contract.getJSONArray("added");
        for (int i = 0; i < added.length(); i++) {
            JSONObject item = added.getJSONObject(i);
            if (!file.equals(item.getString("file"))) continue;
            assertFalse("New expectation needs its reading reason", item.getString("reason").isBlank());
            rows.put(item.getJSONObject("case"));
        }
        return rows;
    }

    private static JSONArray applyParaSixteenFreshFixtureTransitions(Path relative,
            byte[] bytes, JSONArray rows) throws Exception {
        byte[] contract = Files.readAllBytes(REPO.resolve(
                "docs/easy-hindi-reviews/" + PARA_16_FRESH_REREAD + "/fixture-migrations.json"));
        assertEquals("The exact independently reviewed Para 16 successors remain authenticated",
                "effcecbd73fb77e32a5c3145b089cadeb4551e551c502a9bd189c54bfacc4fce",
                java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(contract)));
        JSONObject overlay = new JSONObject(new String(contract, java.nio.charset.StandardCharsets.UTF_8));
        assertEquals("Known Para 16 fresh reread baseline", "82cef20175e6ab9be1cbeeb500fb9602541c9904",
                overlay.getString("baselineCommit"));
        assertEquals("Every earlier fixture overlay remains active",
                PARA_18_FRESH_REREAD + "/native-fixture-transitions.json", overlay.getString("appliesAfter"));
        assertEquals("Supported exact fixture migration schema", 1, overlay.getInt("schema"));
        Set<String> permitted = Set.of(
                "docs/easy-hindi-reviews/juz-16-precision-review-2026-12-08/literal-cases.json",
                "docs/easy-hindi-reviews/juz-16-precision-review-2026-12-08/reverse-cases.json",
                "docs/easy-hindi-reviews/juz-16-precision-review-2026-12-08/note-cases.json");
        JSONObject files = overlay.getJSONObject("files");
        Set<String> recordedFiles = new HashSet<>(), changedFiles = new HashSet<>(), seen = new HashSet<>();
        files.keys().forEachRemaining(recordedFiles::add);
        assertEquals("Only the three preserved Para 16 master fixtures have successors", permitted, recordedFiles);
        String current = relative.toString();
        int originalCount = rows.length();
        if (files.has(current)) {
            JSONObject recorded = files.getJSONObject(current);
            assertEquals("Exact historical fixture bytes remain unchanged: " + current,
                    recorded.getString("sha256"), java.util.HexFormat.of().formatHex(
                            java.security.MessageDigest.getInstance("SHA-256").digest(bytes)));
            assertEquals("Every historical assertion remains present: " + current,
                    recorded.getInt("caseCount"), originalCount);
        }
        JSONArray transitions = overlay.getJSONArray("transitions");
        assertEquals("Seventeen exact assertions have independently reviewed successors", 17, transitions.length());
        for (int i = 0; i < transitions.length(); i++) {
            JSONObject change = transitions.getJSONObject(i);
            String path = change.getString("path");
            int index = change.getInt("index");
            assertTrue("Each successor belongs to a recorded immutable fixture", recordedFiles.contains(path));
            assertTrue("Each inherited assertion has exactly one successor", seen.add(path + "#" + index));
            assertTrue("The inherited assertion index remains valid", index >= 0
                    && index < files.getJSONObject(path).getInt("caseCount"));
            changedFiles.add(path);
            JSONObject before = change.getJSONObject("before"), after = change.getJSONObject("after");
            assertEquals("The successor retains the same ayah", before.getString("ref"), after.getString("ref"));
            String[] ref = before.getString("ref").split(":");
            assertTrue("Only Para 16 assertions have successors",
                    inTanzilJuzRange(16, 16, Integer.parseInt(ref[0]), Integer.parseInt(ref[1])));
            boolean recastHospitality = path.endsWith("/reverse-cases.json") && index == 105
                    && before.getString("ref").equals("18:107") && before.getInt("word") == 7
                    && after.getInt("word") == 10 && before.getString("text").equals("लिए")
                    && after.getString("text").equals("लिए");
            assertTrue("Only the explicitly reviewed hospitality relation changes reverse primary owner",
                    before.getInt("word") == after.getInt("word") || recastHospitality);
            if (path.endsWith("/reverse-cases.json")) assertEquals(
                    "The exact inherited Hindi reverse fragment remains tested", before.getString("text"), after.getString("text"));
            Set<String> beforeKeys = new HashSet<>(), afterKeys = new HashSet<>();
            before.keys().forEachRemaining(beforeKeys::add);
            after.keys().forEachRemaining(afterKeys::add);
            assertEquals("Every inherited assertion type remains active", beforeKeys, afterKeys);
            assertFalse("Every successor has its specific semantic review reason", change.getString("reason").isBlank());
            assertFalse("Each successor makes an actual reviewed correction", sameReviewedJson(before, after));
            if (!path.equals(current)) continue;
            assertTrue("The exact historical predecessor remains present: " + path + " #" + index,
                    sameReviewedJson(before, rows.getJSONObject(index)));
            rows.put(index, after);
        }
        assertEquals("Every recorded fixture has an explicit successor", recordedFiles, changedFiles);
        assertEquals("No historical assertion is removed or added", originalCount, rows.length());
        return rows;
    }

    private static JSONArray applyParaEighteenFreshFixtureTransitions(Path relative,
            byte[] bytes, JSONArray rows) throws Exception {
        // Immutable historical fixtures stay in place. Each corrected assertion
        // has an exact recorded predecessor and a semantic review explanation.
        JSONObject overlay = new JSONObject(Files.readString(REPO.resolve(
                "docs/easy-hindi-reviews/" + PARA_18_FRESH_REREAD + "/native-fixture-transitions.json")));
        assertEquals("Known Para 18 fresh reread baseline", "363add2e85716f52d06115f24e80ca88079acf4e",
                overlay.getString("baselineCommit"));
        assertEquals("General fixture successors follow every earlier overlay",
                "juz-23-fresh-reread-2026-12-09/inherited-fixture-transitions.json",
                overlay.getJSONObject("appliesAfter").getString("reviewedCases"));
        assertEquals("Legacy Para 17–20 successors follow Para 20 and Para 19",
                PARA_19_FRESH_REREAD + "/native-fixture-transitions.json",
                overlay.getJSONObject("appliesAfter").getString("historical"));
        Set<String> permitted = Set.of(
                "docs/easy-hindi-reviews/juz-17-20-literal-cases.json",
                "docs/easy-hindi-reviews/juz-18-deep-review-2026-12-08/literal-cases.json",
                "docs/easy-hindi-reviews/juz-18-deep-review-2026-12-08/reverse-cases.json",
                "docs/easy-hindi-reviews/juz-18-deep-review-2026-12-08/note-cases.json",
                "docs/easy-hindi-reviews/juz-18-deep-review-2026-12-08/clause-cases.json");
        JSONObject files = overlay.getJSONObject("files");
        Set<String> recordedFiles = new HashSet<>(), changedFiles = new HashSet<>(), seen = new HashSet<>();
        files.keys().forEachRemaining(recordedFiles::add);
        assertTrue("Only known immutable Para 18 review inputs may have successors", permitted.containsAll(recordedFiles));
        String current = relative.toString();
        int originalCount = rows.length();
        if (files.has(current)) {
            JSONObject recorded = files.getJSONObject(current);
            String digest = java.util.HexFormat.of().formatHex(
                    java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
            assertEquals("Exact inherited fixture bytes remain unchanged: " + current,
                    recorded.getString("sourceSha256"), digest);
            assertEquals("Every inherited case remains present: " + current,
                    recorded.getInt("caseCount"), rows.length());
        }
        JSONArray transitions = overlay.getJSONArray("transitions");
        assertTrue("The fresh review records exact historical successors", transitions.length() > 0);
        for (int i = 0; i < transitions.length(); i++) {
            JSONObject change = transitions.getJSONObject(i);
            String path = change.getString("path");
            int index = change.getInt("index");
            assertTrue("Each successor belongs to a recorded immutable fixture", recordedFiles.contains(path));
            assertTrue("Each historical assertion has one exact successor", seen.add(path + "#" + index));
            assertTrue("Every successor has a valid historical index", index >= 0
                    && index < files.getJSONObject(path).getInt("caseCount"));
            changedFiles.add(path);
            JSONObject before = change.getJSONObject("before"), after = change.getJSONObject("after");
            assertEquals("The corrected assertion retains its ayah identity", before.getString("ref"), after.getString("ref"));
            if (before.has("word")) assertEquals("The corrected assertion retains its Arabic word identity",
                    before.getInt("word"), after.getInt("word"));
            String[] ref = before.getString("ref").split(":");
            assertTrue("Only Para 18 assertions change in this overlay",
                    inTanzilJuzRange(18, 18, Integer.parseInt(ref[0]), Integer.parseInt(ref[1])));
            Set<String> beforeKeys = new HashSet<>(), afterKeys = new HashSet<>();
            before.keys().forEachRemaining(beforeKeys::add);
            after.keys().forEachRemaining(afterKeys::add);
            assertTrue("Every inherited assertion type remains active", afterKeys.containsAll(beforeKeys));
            for (String arrayKey : List.of("reverse", "noteCases")) if (before.has(arrayKey)) {
                assertTrue("The successor retains or strengthens inherited " + arrayKey + " assertions",
                        after.getJSONArray(arrayKey).length() >= before.getJSONArray(arrayKey).length());
            }
            if (before.opt("noteContains") instanceof JSONArray oldNotes) {
                assertTrue("Every inherited note assertion remains active",
                        after.getJSONArray("noteContains").length() >= oldNotes.length());
            }
            assertFalse("Every exact successor has an independently read semantic reason", change.getString("reason").isBlank());
            assertFalse("Every transition makes a real reviewed correction", sameReviewedJson(before, after));
            if (!path.equals(current)) continue;
            assertTrue("Historical assertion exactly matches its reviewed predecessor: " + path + " #" + index,
                    sameReviewedJson(before, rows.getJSONObject(index)));
            rows.put(index, after);
        }
        assertEquals("Every recorded file has at least one exact successor", recordedFiles, changedFiles);
        assertEquals("No inherited case is added or removed by the Para 18 overlay", originalCount, rows.length());
        return rows;
    }

    private static JSONArray applyPara23FreshFixtureTransitions(String directory, String file,
            Path relative, byte[] bytes, JSONArray rows) throws Exception {
        JSONObject overlay = new JSONObject(Files.readString(REPO.resolve(
                "docs/easy-hindi-reviews/juz-23-fresh-reread-2026-12-09/inherited-fixture-transitions.json")));
        assertEquals("Known Para 23 fresh reread baseline", "c3d3baeebbf023ca6e46cbbface4cfdd1fd6f07e",
                overlay.getString("baselineCommit"));
        assertEquals("Every earlier reviewed overlay remains active",
                "juz-22-fresh-reread-2026-12-09/inherited-fixture-transitions.json", overlay.getString("appliesAfter"));
        Set<String> permitted = Set.of(
                "docs/easy-hindi-reviews/juz-23-24-review/literal-cases.json",
                "docs/easy-hindi-reviews/juz-23-24-review/reverse-cases.json",
                "docs/easy-hindi-reviews/juz-23-24-review/note-cases.json",
                "docs/easy-hindi-reviews/juz-23-deep-review-2026-12-08/literal-cases.json",
                "docs/easy-hindi-reviews/juz-23-deep-review-2026-12-08/reverse-cases.json",
                "docs/easy-hindi-reviews/juz-23-deep-review-2026-12-08/note-cases.json");
        Set<String> files = new HashSet<>(), observedFiles = new HashSet<>(), seen = new HashSet<>();
        overlay.getJSONObject("files").keys().forEachRemaining(files::add);
        assertTrue("Only the retained Para 23 fixture families may transition", permitted.containsAll(files));
        JSONArray changes = overlay.getJSONArray("transitions");
        int originalCount = rows.length();
        for (int i = 0; i < changes.length(); i++) {
            JSONObject change = changes.getJSONObject(i);
            String path = "docs/easy-hindi-reviews/" + change.getString("directory") + "/" + change.getString("file");
            assertTrue("Each changed file has an authenticated predecessor", files.contains(path));
            observedFiles.add(path);
            int index = change.getInt("index");
            assertTrue("Each exact assertion changes once", index >= 0 && seen.add(path + "#" + index));
            JSONObject before = change.getJSONObject("before"), after = change.getJSONObject("after");
            JSONObject identity = change.getJSONObject("identity");
            String ref = identity.getString("ref");
            assertEquals("Retain the prior ayah identity", ref, before.getString("ref"));
            assertEquals("Retain the prior Arabic identity", identity.getInt("word"), before.getInt("word"));
            assertEquals("No migration crosses an ayah", ref, after.getString("ref"));
            String[] coordinate = ref.split(":");
            assertTrue("Only reviewed Para 23 assertions may transition",
                    inTanzilJuzRange(23, 23, Integer.parseInt(coordinate[0]), Integer.parseInt(coordinate[1])));
            boolean fusedHindiPrimary = path.equals("docs/easy-hindi-reviews/juz-23-deep-review-2026-12-08/reverse-cases.json")
                    && index == 11 && ref.equals("37:60") && before.getInt("word") == 3
                    && after.getInt("word") == 2 && after.getString("text").equals("यही");
            assertTrue("An Arabic identity changes only for the explicitly fused यही reverse target",
                    before.getInt("word") == after.getInt("word") || fusedHindiPrimary);
            assertFalse("Every changed expectation has a specific semantic reason", change.getString("reason").isBlank());
            assertFalse("Every transition is an actual correction", sameReviewedJson(before, after));
            if (!directory.equals(change.getString("directory")) || !file.equals(change.getString("file"))) continue;
            String digest = java.util.HexFormat.of().formatHex(
                    java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
            assertEquals("Preserve exact historical fixture bytes: " + path, overlay.getJSONObject("files").getString(path), digest);
            assertTrue("The inherited assertion is in range", index < rows.length());
            assertTrue("Keep the exact predecessor assertion: " + path + "#" + index,
                    sameReviewedJson(before, rows.getJSONObject(index)));
            rows.put(index, after);
        }
        assertEquals("Every authenticated historical file has explicit transitions", files, observedFiles);
        assertEquals("No inherited fixture may be removed or added", originalCount, rows.length());
        return rows;
    }

    private static JSONArray applyPara22FreshFixtureTransitions(String directory, String file,
            Path relative, byte[] bytes, JSONArray rows) throws Exception {
        JSONObject overlay = new JSONObject(Files.readString(REPO.resolve(
                "docs/easy-hindi-reviews/" + PARA_22_FRESH_REREAD + "/inherited-fixture-transitions.json")));
        assertEquals("Known Para 22 fresh reread baseline", "23dc4622397386c1f2b3b559bd116190f7648ad6",
                overlay.getString("baselineCommit"));
        assertEquals("Every older reviewed overlay remains active",
                PARA_25_FRESH_REREAD + "/native-fixture-transitions.json", overlay.getString("appliesAfter"));
        String inheritedDirectory = "juz-22-deep-review-2026-12-08";
        Set<String> files = new HashSet<>();
        overlay.getJSONObject("files").keys().forEachRemaining(files::add);
        assertEquals("Only the exact preserved Para 22 literal fixture file has revised expectations",
                Set.of("docs/easy-hindi-reviews/" + inheritedDirectory + "/literal-cases.json"), files);
        JSONArray changes = overlay.getJSONArray("transitions");
        assertEquals("Four independently reconciled inherited literal assertions", 4, changes.length());
        Set<String> allowed = Set.of("44:34:19:10", "57:34:33:34", "63:34:41:9", "84:35:21:3");
        Set<String> identities = new HashSet<>();
        Set<Integer> replaced = new HashSet<>();
        for (int i = 0; i < changes.length(); i++) {
            JSONObject change = changes.getJSONObject(i);
            assertEquals("Transition keeps its exact historical directory", inheritedDirectory,
                    change.getString("directory"));
            assertEquals("Transition is a complete literal assertion", "literal-cases.json",
                    change.getString("file"));
            int index = change.getInt("index");
            JSONObject before = change.getJSONObject("before"), after = change.getJSONObject("after");
            JSONObject identity = change.getJSONObject("identity");
            String key = index + ":" + identity.getString("ref") + ":" + identity.getInt("word");
            assertTrue("Only an individually reviewed inherited assertion can transition", allowed.contains(key));
            assertTrue("Every inherited transition has a unique identity", identities.add(key));
            assertEquals(identity.getString("ref"), before.getString("ref"));
            assertEquals(identity.getInt("word"), before.getInt("word"));
            assertEquals("The corrected assertion keeps the same ayah", before.getString("ref"), after.getString("ref"));
            assertEquals("The corrected assertion keeps the same Arabic word", before.getInt("word"), after.getInt("word"));
            assertFalse("Each inherited assertion has a specific semantic reason", change.getString("reason").isBlank());
            if (!directory.equals(change.getString("directory")) || !file.equals(change.getString("file"))) continue;
            String actualHash = java.util.HexFormat.of().formatHex(
                    java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
            assertEquals("Para 22 preserves the published fixture bytes: " + relative,
                    overlay.getJSONObject("files").getString(relative.toString()), actualHash);
            assertTrue("Each inherited case changes once and is in range",
                    index >= 0 && index < rows.length() && replaced.add(index));
            assertTrue("The exact predecessor assertion must still be present: " + relative + " #" + index,
                    sameReviewedJson(before, rows.getJSONObject(index)));
            rows.put(index, after);
        }
        assertEquals("All four documented inherited transitions remain enabled", allowed, identities);
        return rows;
    }

    private static JSONArray applyPara24FreshFixtureTransitions(String directory, String file,
            Path relative, byte[] bytes, JSONArray rows) throws Exception {
        byte[] contract = Files.readAllBytes(REPO.resolve(
                "docs/easy-hindi-reviews/" + PARA_24_FRESH_REREAD + "/native-fixture-transitions.json"));
        assertEquals("The exact reviewed Para 24 transition answers remain authenticated",
                "155ad3d4a500847c1b9889c54c0d85a06dbacd3845984916d1892b8ece62dc39",
                java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(contract)));
        JSONObject overlay = new JSONObject(new String(contract, java.nio.charset.StandardCharsets.UTF_8));
        assertEquals("Known Para 24 reread baseline", "23dc4622397386c1f2b3b559bd116190f7648ad6",
                overlay.getString("baselineCommit"));
        assertEquals("All older overlays remain active",
                PARA_25_FRESH_REREAD + "/native-fixture-transitions.json", overlay.getString("appliesAfter"));
        Set<String> files = new HashSet<>();
        overlay.getJSONObject("files").keys().forEachRemaining(files::add);
        assertEquals("Only four reviewed immutable Para 24 files change their live expectations", Set.of(
                "docs/easy-hindi-reviews/juz-23-24-review/literal-cases.json",
                "docs/easy-hindi-reviews/juz-24-deep-review-2026-12-08/literal-cases.json",
                "docs/easy-hindi-reviews/juz-24-deep-review-2026-12-08/reverse-cases.json",
                "docs/easy-hindi-reviews/juz-24-deep-review-2026-12-08/note-cases.json"), files);
        JSONArray transitions = overlay.getJSONArray("transitions");
        assertEquals("18 exact earlier assertions were independently reconciled", 18, transitions.length());
        Set<String> seen = new HashSet<>();
        int initialLength = rows.length();
        for (int i = 0; i < transitions.length(); i++) {
            JSONObject change = transitions.getJSONObject(i);
            String changedPath = "docs/easy-hindi-reviews/" + change.getString("directory") + "/" + change.getString("file");
            assertTrue("The transition file is explicitly reviewed", files.contains(changedPath));
            int index = change.getInt("index");
            assertTrue("Every transition has one valid index", index >= 0 && seen.add(changedPath + "#" + index));
            JSONObject before = change.getJSONObject("before"), after = change.getJSONObject("after");
            JSONObject identity = change.getJSONObject("identity");
            assertEquals("The inherited ayah identity is retained", identity.getString("ref"), before.getString("ref"));
            assertEquals("The inherited word identity is authenticated", identity.getInt("word"), before.getInt("word"));
            String[] ref = identity.getString("ref").split(":");
            assertTrue("Every transition belongs to Para 24",
                    inTanzilJuzRange(24, 24, Integer.parseInt(ref[0]), Integer.parseInt(ref[1])));
            assertEquals("A corrected selection retains its ayah", before.getString("ref"), after.getString("ref"));
            if (before.getInt("word") != after.getInt("word")) {
                assertTrue("Only the reviewed correlative reverse owner may migrate",
                        change.getString("file").equals("reverse-cases.json")
                        && identity.getString("ref").equals("39:61")
                        && before.getInt("word") == 1 && after.getInt("word") == 3);
            }
            assertFalse("Every transition has a specific review reason", change.getString("reason").isBlank());
            if (!directory.equals(change.getString("directory")) || !file.equals(change.getString("file"))) continue;
            assertEquals("Para 24 preserves the historical fixture bytes: " + relative,
                    overlay.getJSONObject("files").getString(relative.toString()),
                    java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes)));
            assertTrue("The reviewed predecessor index is in range", index < rows.length());
            assertTrue("Preserved fixture matches its exact before row: " + relative + " #" + index,
                    sameReviewedJson(before, rows.getJSONObject(index)));
            rows.put(index, after);
        }
        assertEquals("No inherited assertion is removed", initialLength, rows.length());
        return rows;
    }

    private static JSONArray applyPara25FreshFixtureTransitions(String directory, String file,
            Path relative, byte[] bytes, JSONArray rows) throws Exception {
        JSONObject overlay = new JSONObject(Files.readString(REPO.resolve(
                "docs/easy-hindi-reviews/" + PARA_25_FRESH_REREAD + "/native-fixture-transitions.json")));
        assertEquals("Known Para 25 reread baseline", "ae01510318a6ddf82c4bb7d3606fd6d9842864d8",
                overlay.getString("baselineCommit"));
        assertEquals("All older overlays remain active",
                PARA_27_FRESH_REREAD + "/native-fixture-transition-cases.json", overlay.getString("appliesAfter"));
        Set<String> files = new HashSet<>();
        overlay.getJSONObject("files").keys().forEachRemaining(files::add);
        assertEquals("Only the reviewed immutable Para 25/26 literal file changes its live expectations",
                Set.of("docs/easy-hindi-reviews/juz-25-26-review/literal-cases.json"), files);
        JSONArray transitions = overlay.getJSONArray("transitions");
        assertEquals("Three exact earlier assertions were independently reconciled", 3, transitions.length());
        if (directory.equals("juz-25-26-review") && file.equals("literal-cases.json"))
            bytes = paraTwentySixLiteralPredecessor(bytes);
        Set<Integer> replaced = new HashSet<>();
        for (int i = 0; i < transitions.length(); i++) {
            JSONObject change = transitions.getJSONObject(i);
            String changedPath = "docs/easy-hindi-reviews/" + change.getString("directory") + "/" + change.getString("file");
            assertTrue("The transition file is explicitly reviewed", files.contains(changedPath));
            if (!directory.equals(change.getString("directory")) || !file.equals(change.getString("file"))) continue;
            String actualHash = java.util.HexFormat.of().formatHex(
                    java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
            assertEquals("Para 25 preserves the historical fixture bytes: " + relative,
                    overlay.getJSONObject("files").getString(relative.toString()), actualHash);
            int index = change.getInt("index");
            assertTrue("Each inherited assertion has one in-range transition", index >= 0 && index < rows.length() && replaced.add(index));
            JSONObject before = change.getJSONObject("before"), after = change.getJSONObject("after");
            JSONObject identity = change.getJSONObject("identity");
            assertEquals("The exact inherited ayah identity is retained", identity.getString("ref"), before.getString("ref"));
            assertEquals("The exact inherited word identity is retained", identity.getInt("word"), before.getInt("word"));
            assertTrue("Only the three reviewed Para 25 word expectations transition",
                    index == 11 && identity.getString("ref").equals("41:49") && identity.getInt("word") == 10
                    || index == 12 && identity.getString("ref").equals("41:49") && identity.getInt("word") == 11
                    || index == 55 && identity.getString("ref").equals("42:11") && identity.getInt("word") == 9);
            assertEquals("A corrected selection retains its ayah", before.getString("ref"), after.getString("ref"));
            assertEquals("A corrected selection retains its Arabic word", before.getInt("word"), after.getInt("word"));
            assertFalse("Every transition has a specific review reason", change.getString("reason").isBlank());
            assertTrue("The preserved fixture matches the exact reviewed before row: " + relative + " #" + index,
                    sameReviewedJson(before, rows.getJSONObject(index)));
            rows.put(index, after);
        }
        return rows;
    }

    private static byte[] paraTwentySixLiteralPredecessor(byte[] current) throws Exception {
        byte[] predecessor = Files.readAllBytes(REPO.resolve(
                "docs/easy-hindi-reviews/juz-26-main-integration-2026-12-09/para25-literal-predecessor.json"));
        byte[] migrations = Files.readAllBytes(REPO.resolve(
                "docs/easy-hindi-reviews/" + PARA_26_REVIEW + "/fixture-migrations.json"));
        return paraTwentySixLiteralPredecessor(current, predecessor, migrations);
    }

    private static byte[] paraTwentySixLiteralPredecessor(byte[] current, byte[] predecessor,
            byte[] migrations) throws Exception {
        // Restore only the bytes used by Para 25's historical digest. Live rows
        // keep the exact Para 26 corrections and the independent Para 25 overlay.
        java.security.MessageDigest digest = java.security.MessageDigest.getInstance("SHA-256");
        java.util.HexFormat hex = java.util.HexFormat.of();
        assertEquals("Exact reviewed Para 26 literal bytes remain unchanged",
                "92eaae844ff6b88a71c8ff4cf04652f948b0e54cb8884f4e6e3b2a0d4d2c7c40",
                hex.formatHex(digest.digest(current)));
        assertEquals("Authenticated Para 25 literal predecessor remains unchanged",
                "34fec54273033dee5225098db4a825c5f64694ece0386adc257c3f906ffbda35",
                hex.formatHex(digest.digest(predecessor)));
        assertEquals("The sealed Para 26 migration receipt remains unchanged",
                "72de4292f0686ee76e26a8f1d919ce20055bcad83e8dbc8d630e1d28bb5dcfd5",
                hex.formatHex(digest.digest(migrations)));
        JSONArray expected = new JSONArray(new String(predecessor, java.nio.charset.StandardCharsets.UTF_8));
        JSONArray actual = new JSONArray(new String(current, java.nio.charset.StandardCharsets.UTF_8));
        JSONArray changes = new JSONArray(new String(migrations, java.nio.charset.StandardCharsets.UTF_8));
        assertEquals("All independently reviewed migrations remain", 85, changes.length());
        assertEquals("No literal fixture may be added or removed", expected.length(), actual.length());
        Set<Integer> replaced = new HashSet<>();
        for (int i = 0; i < changes.length(); i++) {
            JSONObject change = changes.getJSONObject(i);
            if (!change.getString("file").equals("literal-cases.json")) continue;
            assertEquals("Only the exact reviewed literal file may migrate",
                    "juz-25-26-review", change.getString("directory"));
            int index = change.getInt("index");
            assertTrue("Each migration replaces one in-range fixture",
                    index >= 0 && index < expected.length() && replaced.add(index));
            JSONObject before = change.getJSONObject("before"), after = change.getJSONObject("after");
            JSONObject identity = change.getJSONObject("identity");
            assertEquals(identity.getString("ref"), before.getString("ref"));
            assertEquals(identity.getInt("word"), before.getInt("word"));
            assertEquals("A migration retains its exact ayah", before.getString("ref"), after.getString("ref"));
            assertEquals("A migration retains its exact Arabic word", before.getInt("word"), after.getInt("word"));
            String[] coordinate = identity.getString("ref").split(":");
            int surah = Integer.parseInt(coordinate[0]), ayah = Integer.parseInt(coordinate[1]);
            assertTrue("Every literal migration belongs to Para 26",
                    surah >= 46 && surah <= 50 && ayah > 0 || surah == 51 && ayah > 0 && ayah <= 30);
            assertFalse("Every migration records its independent reason", change.getString("reason").isBlank());
            assertFalse("Every migration contains an actual reviewed change", sameReviewedJson(before, after));
            assertTrue("Each predecessor is the exact reviewed row", sameReviewedJson(before, expected.getJSONObject(index)));
            expected.put(index, after);
        }
        assertEquals("Exactly 46 literal migrations are reviewed", 46, replaced.size());
        assertTrue("The entire current fixture equals the reviewed successor", sameReviewedJson(expected, actual));
        return predecessor;
    }

    private static JSONArray applyPara27FreshFixtureTransitions(String directory, String file,
            Path relative, byte[] bytes, JSONArray rows) throws Exception {
        JSONObject overlay = new JSONObject(Files.readString(REPO.resolve(
                "docs/easy-hindi-reviews/" + PARA_27_FRESH_REREAD + "/native-fixture-transition-cases.json")));
        assertEquals("Fresh transitions follow the preserved second-review overlay",
                PARA_27_SECOND_REVIEW + "/native-fixture-transition-cases.json", overlay.getString("appliesAfter"));
        JSONArray transitions = overlay.getJSONArray("transitions");
        Set<Integer> replaced = new HashSet<>();
        for (int i = 0; i < transitions.length(); i++) {
            JSONObject change = transitions.getJSONObject(i);
            if (!directory.equals(change.getString("directory")) || !file.equals(change.getString("file"))) continue;
            String actualHash = java.util.HexFormat.of().formatHex(
                    java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
            assertEquals("Fresh reread preserves inherited fixture bytes: " + relative,
                    overlay.getJSONObject("files").getString(relative.toString()), actualHash);
            int index = change.getInt("index");
            assertTrue("Each inherited assertion has one fresh transition", replaced.add(index));
            JSONObject before = change.getJSONObject("before"), after = change.getJSONObject("after");
            JSONObject identity = change.getJSONObject("identity");
            assertEquals(identity.getString("ref"), before.getString("ref"));
            assertEquals(identity.getInt("word"), before.getInt("word"));
            assertEquals("Fresh transition preserves the reviewed ayah", before.getString("ref"), after.getString("ref"));
            assertFalse("Fresh assertion transition has a specific reason", change.getString("reason").isBlank());
            assertTrue("Post-second-review assertion must match its exact documented predecessor: " + relative + " #" + index,
                    sameReviewedJson(before, rows.getJSONObject(index)));
            rows.put(index, after);
        }
        return rows;
    }

    @Test public void juzTwentySevenFreshRereadLiteralTargetsAtBothWidths() throws Exception {
        // Full selected-character equality rejects every unlisted neighboring Hindi fragment.
        verifyReviewedLiteralTargets(PARA_27_FRESH_REREAD, 27, 27, "native-literal-cases.json");
    }

    @Test public void juzTwentySevenFreshRereadReverseTargetsAtBothWidths() throws Exception {
        // Para 27 requires one exact Arabic underline/details target for every fresh tap and hold.
        verifyReviewedReverseTargets(PARA_27_FRESH_REREAD, 27, 27, "native-reverse-cases.json");
    }

    @Test public void juzTwentySevenFreshRereadWordCardsAtBothWidths() throws Exception {
        verifyReviewedWordMeanings(PARA_27_FRESH_REREAD, 27, 27, "native-card-cases.json");
    }

    @Test public void juzTwentySevenSecondReviewLiteralTargetsAtBothWidths() throws Exception {
        for (String reviewer : new String[] {"a", "b", "c"})
            verifyReviewedLiteralTargets(PARA_27_SECOND_REVIEW, 27, 27,
                    "reviewer-" + reviewer + "-literal-cases.json");
    }

    @Test public void juzTwentySevenSecondReviewReverseTargetsAtBothWidths() throws Exception {
        for (String reviewer : new String[] {"a", "b", "c"})
            verifyReviewedReverseTargets(PARA_27_SECOND_REVIEW, 27, 27,
                    "reviewer-" + reviewer + "-reverse-cases.json");
    }

    @Test public void juzTwentySevenSecondReviewWordCardsAtBothWidths() throws Exception {
        for (String reviewer : new String[] {"a", "b", "c"})
            verifyReviewedWordMeanings(PARA_27_SECOND_REVIEW, 27, 27,
                    "reviewer-" + reviewer + "-card-cases.json");
    }

    private static void assertSecondReviewHindiPieces(LinkedAyahTranslation linked, JSONArray pieces,
            String label) throws Exception {
        String hindi = ((TextView) privateField(linked, "translation")).getText().toString();
        Set<Integer> expected = new HashSet<>();
        for (int i = 0; i < pieces.length(); i++) {
            JSONObject piece = pieces.getJSONObject(i);
            String anchor = piece.getString("anchor"), text = piece.getString("text");
            int within = anchor.indexOf(text);
            assertTrue("Independent returned-Hindi fragment exists", within >= 0);
            Matcher match = Pattern.compile(readerLiteral(anchor.substring(0, within)) + "("
                    + readerLiteral(text) + ")" + readerLiteral(anchor.substring(within + text.length()))).matcher(hindi);
            assertTrue(label + " has its independently read Hindi anchor " + anchor, match.find());
            addMeaningCharacters(expected, hindi, match.start(1), match.end(1));
            assertFalse(label + " returned Hindi anchor is unique", match.find());
        }
        assertEquals(label + " paints exactly the earlier word's reviewed Hindi", expected, selectedHindiCharacters(linked));
    }

    private int verifySecondReviewContinuation(JSONObject oracle, int width, Context context,
            EasyHindiStore store) throws Exception {
        String[] ref = oracle.getString("ref").split(":");
        int surah = Integer.parseInt(ref[0]), number = Integer.parseInt(ref[1]);
        assertTrue("Exact continuation belongs to Para 27", inTanzilJuzRange(27, 27, surah, number));
        String target = oracle.getString("continuedFrom");
        assertTrue("A continuation identifies one exact Quran word", target.matches("Q:[0-9]+:[0-9]+:W:[0-9]+"));
        String[] prior = target.split(":");
        int priorSurah = Integer.parseInt(prior[1]), priorAyah = Integer.parseInt(prior[2]);
        assertEquals("Continuation remains in this surah", surah, priorSurah);
        assertTrue("Continuation names an earlier written word", priorAyah < number);
        Ayah ayah = ayah(surah, number), previous = ayah(priorSurah, priorAyah);
        List<ContentStore.Word> words = words(ayah), previousWords = words(previous);
        ContentStore.Word expected = previousWords.stream().filter(word -> word.id.equals(target)).findFirst().orElseThrow();
        List<ReadingAlignment.Clause> body = store.clauses(surah, number);
        String sourceFragment = oracle.getString("sourceFragment");
        List<ReadingAlignment.Segment> supplied = body.stream().flatMap(clause -> clause.hindi.stream())
                .filter(segment -> segment.text.strip().equals(sourceFragment)).toList();
        assertEquals("One exact independently reviewed continuation fragment", 1, supplied.size());
        assertNull("Continued text has no local owner", supplied.get(0).link);
        assertTrue("Continued text has no local shared owner", supplied.get(0).owners.isEmpty());
        assertEquals("The fragment retains its exact earlier source", target, supplied.get(0).continuedFrom);
        QuranText arabic = reader(ayah, words, (word, owner) -> fail("Unexpected local fallback"), width);
        HindiSelectionProbe selection = new HindiSelectionProbe();
        LinkedAyahTranslation linked = LinkedAyahTranslation.create(context, arabic, words, body, List.of(),
                new Appearance(), false, selection, details -> fail("Continuation cannot open local details"));
        QuranText priorArabic = reader(previous, previousWords, (word, owner) -> fail("Unexpected previous fallback"), width);
        LinkedAyahTranslation priorLinked = LinkedAyahTranslation.create(context, priorArabic, previousWords,
                store.clauses(priorSurah, priorAyah), List.of(), new Appearance(), false,
                (owner, word, fromArabic, hold) -> owner.select(word, fromArabic, hold),
                details -> fail("Unexpected previous details"));
        assertNotNull(linked); assertNotNull(priorLinked);
        List<String> opened = new ArrayList<>();
        linked.setContinuationListener(id -> {
            opened.add(id);
            ContentStore.Word returned = previousWords.stream().filter(word -> word.id.equals(id)).findFirst().orElseThrow();
            assertTrue("Returned identity is selectable in the previous reader", priorLinked.select(returned, false, false));
        });
        TextView hindi = (TextView) privateField(linked, "translation");
        int checks = 0;
        for (int state = 0; state < 3; state++) for (boolean hold : new boolean[] {false, true}) {
            Matcher tokens = Pattern.compile("[\\p{L}\\p{M}\\p{N}]+").matcher(oracle.getString("text"));
            int lexical = 0;
            while (tokens.find()) {
                linked.clearSelection(); priorLinked.clearSelection(); opened.clear();
                if (state != 0) assertTrue(linked.select(words.get(words.size() - 1), true, state == 2));
                int before = selection.totalCallbacks;
                touchHindiFragment(hindi, oracle.getString("anchor"), tokens.group(), hold, width);
                String label = oracle.getString("ref") + " continuation " + tokens.group()
                        + " at " + width + " state=" + state + " hold=" + hold;
                assertEquals(label + " emits one exact source callback", List.of(target), opened);
                assertEquals(label + " never selects a local neighbor", before, selection.totalCallbacks);
                assertNull(label + " clears the previous local selection", privateField(linked, "selectedWord"));
                assertTrue(label + " leaves no local Hindi paint", selectedHindiCharacters(linked).isEmpty());
                assertEquals(label + " clears local Arabic start", -1, privateField(arabic, "linkedStart"));
                assertEquals(label + " clears local Arabic end", -1, privateField(arabic, "linkedEnd"));
                assertEquals(label + " cannot show neighboring details", false, detailsVisible(linked));
                assertSame(label + " resolves the actual callback to the earlier word", expected, privateField(priorLinked, "selectedWord"));
                assertArabicUnderlinedWords(priorArabic, List.of(expected));
                assertSecondReviewHindiPieces(priorLinked, oracle.getJSONArray("sourcePieces"), label);
                checks++; lexical++;
            }
            assertTrue("Each continued fixture has lexical targets", lexical > 0);
        }
        linked.clearSelection(); priorLinked.clearSelection();
        return checks;
    }

    @Test public void juzTwentySevenSecondReviewContinuationsOpenExactEarlierWords() throws Exception {
        JSONArray cases = reviewedCases(PARA_27_SECOND_REVIEW, "native-continuation-cases.json");
        assertEquals("Nine independently reviewed continued source fragments", 9, cases.length());
        Context context = contextWithAssets(); EasyHindiStore store = new EasyHindiStore(context);
        int checks = 0;
        for (int width : new int[] {360, 510}) for (int i = 0; i < cases.length(); i++)
            checks += verifySecondReviewContinuation(cases.getJSONObject(i), width, context, store);
        assertEquals("15 lexical targets, two widths, three selection states and two gestures", 180, checks);
        System.out.println("Para 27 exact continuation callbacks and returned Arabic/Hindi selections: " + checks);
    }

    private int verifySecondReviewNeutral(JSONObject oracle, int width, Context context,
            EasyHindiStore store) throws Exception {
        String[] ref = oracle.getString("ref").split(":");
        int surah = Integer.parseInt(ref[0]), number = Integer.parseInt(ref[1]);
        boolean paraFour = inTanzilJuzRange(4, 4, surah, number);
        int neutralFirst = paraFour ? oracle.getInt("startWord") : -1;
        int neutralLast = paraFour ? oracle.getInt("endWord") : -1;
        boolean paraFifteen = inTanzilJuzRange(15, 15, surah, number);
        boolean paraTwentySix = inTanzilJuzRange(26, 26, surah, number);
        boolean paraTwentyThree = inTanzilJuzRange(23, 23, surah, number);
        assertTrue("Exact supplied ellipsis belongs to the independently reviewed paras",
                paraFour || paraFifteen || paraTwentyThree || paraTwentySix || inTanzilJuzRange(27, 27, surah, number));
        Ayah ayah = ayah(surah, number); List<ContentStore.Word> words = words(ayah);
        List<ReadingAlignment.Clause> clauses = store.clauses(surah, number);
        int exact = 0;
        for (ReadingAlignment.Clause clause : clauses) for (ReadingAlignment.Segment segment : clause.hindi)
            if (segment.text.strip().equals(oracle.getString("sourceFragment"))
                    && (!paraFour || clause.links.get(0).firstWord == neutralFirst
                    && clause.links.get(clause.links.size() - 1).lastWord == neutralLast)) {
                assertTrue("Only an exact reviewed ellipsis is neutral: " + oracle.getString("ref")
                        + " " + oracle.getString("sourceFragment"), paraFour
                        ? isReviewedParaFourImpliedText(words, clause, segment)
                        : paraFifteen ? isReviewedParaFifteenImpliedText(words, clause, segment)
                        : paraTwentyThree ? isReviewedParaTwentyThreeImpliedText(words, clause, segment)
                        : paraTwentySix ? isReviewedParaTwentySixImpliedText(words, clause, segment)
                        : isReviewedParaTwentySevenImpliedText(words, clause, segment));
                assertTrue("The sentence explains the understood predicate", clause.note.contains(oracle.getString("noteContains")));
                exact++;
            }
        assertEquals("One exact independently specified neutral source fragment", 1, exact);
        QuranText arabic = reader(ayah, words, (word, owner) -> fail("Unexpected neutral fallback"), width);
        HindiSelectionProbe selection = new HindiSelectionProbe();
        LinkedAyahTranslation linked = LinkedAyahTranslation.create(context, arabic, words, clauses, List.of(),
                new Appearance(), false, selection, details -> fail("Neutral text cannot open details"));
        assertNotNull(linked);
        linked.setContinuationListener(target -> fail("An unwritten ellipsis cannot open another word"));
        TextView hindi = (TextView) privateField(linked, "translation");
        JSONArray seeds = oracle.getJSONArray("seedWords");
        assertEquals("Both independently selected neighbors are exercised", 2, seeds.length());
        TextView visibleNote = (TextView) privateField(linked, "note");
        if (paraFour || paraFifteen || paraTwentyThree) {
            String suppliedFragment = oracle.getString("sourceFragment");
            ReadingAlignment.Clause suppliedClause = clauses.stream().filter(clause ->
                    (!paraFour || clause.links.get(0).firstWord == neutralFirst
                    && clause.links.get(clause.links.size() - 1).lastWord == neutralLast)
                    && clause.hindi.stream().anyMatch(segment -> segment.text.strip().equals(suppliedFragment)))
                    .findFirst().orElseThrow();
            int position = suppliedClause.links.get(0).firstWord;
            ContentStore.Word sourceWord = words.stream().filter(word -> word.position == position
                    && word.id.contains(":W:")).findFirst().orElseThrow();
            assertTrue("An actual Arabic word opens the supplied-phrase explanation", linked.select(sourceWord, true, false));
            assertEquals(TextView.VISIBLE, visibleNote.getVisibility());
            assertTrue("The reading explanation visibly distinguishes unwritten words",
                    visibleNote.getText().toString().contains(oracle.getString("noteContains")));
        }
        int checks = 0;
        for (int state = 0; state < 5; state++) for (boolean hold : new boolean[] {false, true}) {
            Matcher tokens = Pattern.compile("[\\p{L}\\p{M}\\p{N}]+").matcher(oracle.getString("text"));
            while (tokens.find()) {
                linked.clearSelection();
                boolean initialHold = state > 2;
                if (state != 0) {
                    int seedPosition = seeds.getInt((state - 1) % 2);
                    ContentStore.Word seed = words.stream().filter(word -> word.position == seedPosition
                            && word.id.contains(":W:")).findFirst().orElseThrow();
                    assertTrue(linked.select(seed, true, initialHold));
                }
                Object previousWord = privateField(linked, "selectedWord");
                Set<Integer> previousHindi = selectedHindiCharacters(linked);
                Object previousStart = privateField(arabic, "linkedStart"), previousEnd = privateField(arabic, "linkedEnd");
                String previousNote = visibleNote.getText().toString();
                int previousNoteVisibility = visibleNote.getVisibility();
                int callbacks = selection.totalCallbacks;
                // A neutral token such as न can also occur earlier inside नहीं.
                // Use the reviewed phrase and regex offset, never the first
                // substring occurrence in a broader contextual anchor.
                String neutralAnchor = oracle.getString("anchor");
                String neutralText = oracle.getString("text");
                assertTrue("The neutral phrase occurs inside its anchor", neutralAnchor.contains(neutralText));
                assertEquals("Neutral target phrase is unique inside its anchor", neutralAnchor.indexOf(neutralText),
                        neutralAnchor.lastIndexOf(neutralText));
                touchHindiFragmentAt(hindi, neutralAnchor, tokens.group(),
                        neutralAnchor.indexOf(neutralText) + tokens.start(), hold, width);
                String label = oracle.getString("ref") + " neutral " + tokens.group()
                        + " at " + width + " state=" + state + " hold=" + hold;
                assertEquals(label + " emits no selection callback", callbacks, selection.totalCallbacks);
                assertSame(label + " preserves the selected word", previousWord, privateField(linked, "selectedWord"));
                assertEquals(label + " preserves Hindi paint", previousHindi, selectedHindiCharacters(linked));
                assertEquals(label + " preserves Arabic start", previousStart, privateField(arabic, "linkedStart"));
                assertEquals(label + " preserves Arabic end", previousEnd, privateField(arabic, "linkedEnd"));
                assertEquals(label + " preserves details visibility", initialHold, detailsVisible(linked));
                if (paraFour || paraFifteen || paraTwentyThree) {
                    assertEquals(label + " preserves the reading note", previousNote, visibleNote.getText().toString());
                    assertEquals(label + " preserves note visibility", previousNoteVisibility, visibleNote.getVisibility());
                }
                checks++;
            }
        }
        linked.clearSelection();
        return checks;
    }

    private static boolean isReviewedParaTwentySevenImpliedText(List<ContentStore.Word> words,
            ReadingAlignment.Clause clause, ReadingAlignment.Segment segment) {
        if (segment.link != null || !segment.owners.isEmpty() || segment.continuedFrom != null) return false;
        int first = clause.links.get(0).firstWord, last = clause.links.get(clause.links.size() - 1).lastWord;
        return words.get(0).id.equals("Q:51:46:W:1") && first == 1 && last == 4
                && (segment.text.strip().equals("हमने") || segment.text.strip().equals("तबाह किया।"))
                && clause.note.contains("अरबी में समझी हुई क्रिया")
                || words.get(0).id.equals("Q:54:48:W:1") && first == 1 && last == 9
                && segment.text.equals("उनसे कहा जाएगा, “")
                && clause.note.contains("अरबी में अलग शब्दों में नहीं लिखा है");
    }

    @Test public void juzTwentySevenSecondReviewSuppliedEllipsesNeverSelectNeighbors() throws Exception {
        JSONArray cases = reviewedCases(PARA_27_SECOND_REVIEW, "native-neutral-cases.json");
        assertEquals("Three exact source fragments explain unwritten predicates", 3, cases.length());
        Context context = contextWithAssets(); EasyHindiStore store = new EasyHindiStore(context);
        int checks = 0;
        for (int width : new int[] {360, 510}) for (int i = 0; i < cases.length(); i++)
            checks += verifySecondReviewNeutral(cases.getJSONObject(i), width, context, store);
        assertEquals("Six lexical targets, two widths, five selection states and two gestures", 120, checks);
        System.out.println("Para 27 supplied ellipses preserve selection, highlight and details visibility: " + checks);
    }

    private static void assertSecondReviewNotes(LinkedAyahTranslation linked, JSONObject oracle,
            ReadingAlignment.Clause clause) throws Exception {
        TextView note = (TextView) privateField(linked, "note");
        assertEquals("Reviewed word and sentence explanations are visible", TextView.VISIBLE, note.getVisibility());
        String visible = note.getText().toString();
        assertTrue("Visible note explains the independently read word", visible.contains(oracle.getString("wordNoteContains")));
        JSONArray excerpts = oracle.getJSONArray("clauseNoteContains");
        for (int i = 0; i < excerpts.length(); i++) {
            String expected = excerpts.getString(i);
            assertFalse("Clause-note excerpt is explicit", expected.isBlank());
            assertTrue("Sentence note preserves the reviewed reason", clause.note.contains(expected));
            assertTrue("The complete displayed lesson includes the sentence reason", visible.contains(expected));
        }
    }

    @Test public void juzTwentySevenSecondReviewClauseNotesAtBothWidths() throws Exception {
        JSONArray cases = reviewedCases(PARA_27_SECOND_REVIEW, "native-clause-note-cases.json");
        assertEquals("Twelve independently authored sentence-note cases", 12, cases.length());
        Context context = contextWithAssets(); EasyHindiStore store = new EasyHindiStore(context);
        int checks = 0;
        for (int width : new int[] {360, 510}) for (int i = 0; i < cases.length(); i++) {
            JSONObject oracle = cases.getJSONObject(i); String[] ref = oracle.getString("ref").split(":");
            int surah = Integer.parseInt(ref[0]), number = Integer.parseInt(ref[1]), position = oracle.getInt("word");
            Ayah ayah = ayah(surah, number); List<ContentStore.Word> words = words(ayah);
            ContentStore.Word target = words.stream().filter(word -> word.position == position && word.id.contains(":W:")).findFirst().orElseThrow();
            ContentStore.Word seed = words.stream().filter(word -> word != target).findFirst().orElseThrow();
            List<ReadingAlignment.Clause> clauses = store.clauses(surah, number);
            ReadingAlignment.Clause clause = expectedClause(clauses, position);
            QuranText arabic = reader(ayah, words, (word, owner) -> fail("Unexpected note fallback"), width);
            HindiSelectionProbe selection = new HindiSelectionProbe();
            LinkedAyahTranslation linked = LinkedAyahTranslation.create(context, arabic, words, clauses, List.of(),
                    new Appearance(), false, selection, details -> fail("Unexpected note details"));
            TextView hindi = (TextView) privateField(linked, "translation");
            for (boolean expanded : new boolean[] {false, true}) {
                linked.clearSelection(); if (expanded) assertTrue(linked.select(seed, true, false));
                Layout layout = arabic.getLayout(); int first = start(ayah, target), line = layout.getLineForOffset(first);
                RectF bounds = new RectF();
                assertTrue(new RoundedTextHighlight(context).boundsForLine(layout, first,
                        Math.min(end(ayah, target), layout.getLineVisibleEnd(line)), line, bounds));
                assertTrue(tap(arabic, line, bounds.centerX()));
                assertSame(target, privateField(linked, "selectedWord"));
                assertArabicUnderlinedWords(arabic, List.of(target));
                assertSecondReviewNotes(linked, oracle, clause); checks++;
                for (boolean hold : new boolean[] {false, true}) {
                    Matcher tokens = Pattern.compile("[\\p{L}\\p{M}\\p{N}]+").matcher(oracle.getString("text"));
                    while (tokens.find()) {
                        linked.clearSelection(); if (expanded) assertTrue(linked.select(seed, true, false));
                        int callbacks = selection.callbacks;
                        touchHindiFragment(hindi, oracle.getString("anchor"), tokens.group(), hold, width);
                        selection.assertGesture(callbacks, target, hold, "Second-review sentence note " + target.id);
                        assertSame(target, privateField(linked, "selectedWord"));
                        assertArabicUnderlinedWords(arabic, List.of(target));
                        assertEquals(hold, detailsVisible(linked));
                        assertSecondReviewNotes(linked, oracle, clause); checks++;
                    }
                }
            }
            linked.clearSelection();
        }
        assertEquals("Twelve Arabic targets and thirteen Hindi lexical targets in both widths/layouts", 152, checks);
        System.out.println("Para 27 second-review independently explained word/clause notes: " + checks + " gestures");
    }

    @Test public void juzTwentySevenAndTwentyEightBidirectionalWordTaps() throws Exception {
        verifyTanzilJuz(27, 399, 2528, 24);
        verifyTanzilJuz(28, 137, 2618, 36);
    }

    @Test public void juzTwentySevenRereviewLiteralTargetsAtBothWidths() throws Exception {
        for (String reviewer : new String[] {"a", "b"}) {
            verifyReviewedLiteralTargets("juz-27-deep-review-2026-12-08", 27, 27,
                    "reviewer-" + reviewer + "-literal-cases.json");
        }
    }

    @Test public void juzTwentySevenRereviewReverseTargetsAtBothWidths() throws Exception {
        for (String reviewer : new String[] {"a", "b"}) {
            verifyReviewedReverseTargets("juz-27-deep-review-2026-12-08", 27, 27,
                    "reviewer-" + reviewer + "-reverse-cases.json");
        }
    }

    @Test public void juzTwentySevenRereviewWordMeaningsAtBothWidths() throws Exception {
        for (String reviewer : new String[] {"a", "b"}) {
            verifyReviewedWordMeanings("juz-27-deep-review-2026-12-08", 27, 27,
                    "reviewer-" + reviewer + "-note-cases.json");
        }
    }

    @Test public void juzTwentySevenRereviewClauseNotesAtBothWidths() throws Exception {
        Path directory = REPO.resolve("docs/easy-hindi-reviews/juz-27-deep-review-2026-12-08");
        Context context = contextWithAssets();
        EasyHindiStore store = new EasyHindiStore(context);
        assertTrue(store.available());
        int boundaryCases = 0, noteCases = 0, checks = 0;
        Appearance theme = new Appearance();
        theme.reducedEffects = true;
        for (String reviewer : new String[] {"a", "b"}) {
            JSONArray boundaries = new JSONArray(Files.readString(directory.resolve(
                    "reviewer-" + reviewer + "-clause-cases.json")));
            for (int i = 0; i < boundaries.length(); i++) {
                JSONObject oracle = boundaries.getJSONObject(i);
                String[] ref = oracle.getString("ref").split(":");
                int surah = Integer.parseInt(ref[0]), number = Integer.parseInt(ref[1]);
                assertTrue("Independently authored clause belongs to Para 27", inTanzilJuzRange(27, 27, surah, number));
                List<ReadingAlignment.Clause> clauses = store.clauses(surah, number);
                JSONArray ranges = oracle.getJSONArray("ranges");
                assertTrue("Complete independent clause ranges are present", ranges.length() > 0);
                assertEquals("Complete Para 27 clause count " + oracle.getString("ref"), ranges.length(), clauses.size());
                for (int c = 0; c < ranges.length(); c++) {
                    ReadingAlignment.Clause clause = clauses.get(c);
                    assertEquals("Para 27 clause start " + oracle.getString("ref"), ranges.getJSONArray(c).getInt(0),
                            clause.links.get(0).firstWord);
                    assertEquals("Para 27 clause end " + oracle.getString("ref"), ranges.getJSONArray(c).getInt(1),
                            clause.links.get(clause.links.size() - 1).lastWord);
                }
                boundaryCases++;
            }
            JSONArray notes = new JSONArray(Files.readString(directory.resolve(
                    "reviewer-" + reviewer + "-clause-note-cases.json")));
            noteCases += notes.length();
            for (int width : new int[] {360, 510}) {
                for (int i = 0; i < notes.length(); i++) {
                    JSONObject oracle = notes.getJSONObject(i);
                    String[] ref = oracle.getString("ref").split(":");
                    int surah = Integer.parseInt(ref[0]), number = Integer.parseInt(ref[1]);
                    assertTrue("Independently authored note belongs to Para 27", inTanzilJuzRange(27, 27, surah, number));
                    Ayah ayah = ayah(surah, number);
                    List<ContentStore.Word> words = words(ayah);
                    int position = oracle.getInt("word");
                    ContentStore.Word target = words.stream().filter(word -> word.position == position
                            && word.id.contains(":W:")).findFirst().orElseThrow();
                    ContentStore.Word seed = words.stream().filter(word -> word != target).findFirst().orElse(null);
                    List<ReadingAlignment.Clause> body = store.clauses(surah, number);
                    ReadingAlignment.Clause expectedClause = expectedClause(body, position);
                    ReadingAlignment.Link expectedCard = expectedClause.links.stream()
                            .filter(link -> link.firstWord == position && link.lastWord == position)
                            .findFirst().orElseThrow();
                    QuranText arabic = reader(ayah, words, (word, owner) -> fail("Unexpected fallback " + word.id), width);
                    HindiSelectionProbe selection = new HindiSelectionProbe();
                    LinkedAyahTranslation linked = LinkedAyahTranslation.create(context, arabic, words,
                            body, List.of(), theme, false, selection,
                            details -> fail("Unexpected details action"));
                    assertNotNull(linked);
                    TextView hindi = (TextView) privateField(linked, "translation");
                    for (boolean expanded : new boolean[] {false, true}) {
                        linked.clearSelection();
                        if (expanded) linked.select(seed == null ? target : seed, true, false);
                        Layout layout = arabic.getLayout();
                        int first = start(ayah, target), line = layout.getLineForOffset(first);
                        RectF bounds = new RectF();
                        assertTrue(new RoundedTextHighlight(context).boundsForLine(layout, first,
                                Math.min(end(ayah, target), layout.getLineVisibleEnd(line)), line, bounds));
                        assertTrue(tap(arabic, line, bounds.centerX()));
                        assertSame("Arabic note belongs to the independently expected word", target, privateField(linked, "selectedWord"));
                        assertArabicUnderlinedWords(arabic, List.of(target));
                        assertJuzTwentySevenNotes(linked, oracle, expectedCard.teacherNote, expectedClause.note);
                        checks++;
                        for (boolean hold : new boolean[] {false, true}) {
                            linked.clearSelection();
                            if (expanded) linked.select(seed == null ? target : seed, true, false);
                            int before = selection.callbacks;
                            touchHindiFragment(hindi, oracle.getString("anchor"), oracle.getString("text"), hold, width);
                            selection.assertGesture(before, target, hold, "Para 27 independent clause-note gesture " + target.id);
                            assertSame("Hindi note belongs to the independently expected word", target, privateField(linked, "selectedWord"));
                            assertArabicUnderlinedWords(arabic, List.of(target));
                            assertEquals("Only a hold shows Para 27 details", hold, detailsVisible(linked));
                            assertJuzTwentySevenNotes(linked, oracle, expectedCard.teacherNote, expectedClause.note);
                            checks++;
                        }
                    }
                    linked.clearSelection();
                }
            }
        }
        assertTrue("Independently reasoned Para 27 clause-boundary cases are required", boundaryCases > 0);
        assertTrue("Independent Para 27 word and sentence-note cases are required", noteCases > 0);
        assertEquals("Every note is checked in three gesture modes, two layouts and both widths", noteCases * 12, checks);
        System.out.printf("Para 27 independent clause checks: %d boundary cases, %d visible word/clause notes, %d native gestures%n",
                boundaryCases, noteCases, checks);
    }

    private static void assertJuzTwentySevenNotes(LinkedAyahTranslation linked, JSONObject oracle,
            String wordNote, String clauseNote) throws Exception {
        TextView note = (TextView) privateField(linked, "note");
        assertEquals(TextView.VISIBLE, note.getVisibility());
        String visible = note.getText().toString();
        for (String key : new String[] {"wordNoteContains", "noteContains"}) {
            String expected = oracle.getString(key);
            assertFalse("Independent note excerpt is nonempty", expected.isBlank());
            assertTrue("Visible Para 27 " + key + " " + oracle.getString("ref") + ": " + visible,
                    visible.contains(expected));
        }
        // A short Contains excerpt may naturally occur in both explanations.
        // Compare complete trimmed lessons and deduplicate only identical ones;
        // the retained general note tests cover containment-based deduplication.
        wordNote = wordNote.trim();
        clauseNote = clauseNote.trim();
        assertFalse("Complete Para 27 word lesson exists", wordNote.isEmpty());
        assertFalse("Complete Para 27 sentence explanation exists", clauseNote.isEmpty());
        assertTrue("Complete Para 27 word lesson stays visible", visible.contains(wordNote));
        assertTrue("Complete Para 27 sentence explanation stays visible", visible.contains(clauseNote));
        if (wordNote.equals(clauseNote)) {
            assertEquals("Identical complete lessons appear once " + oracle.getString("ref"),
                    visible.indexOf(wordNote), visible.lastIndexOf(wordNote));
        }
    }

    @Test public void juzTwentySevenAndEightReviewedLiteralTargetsStayExactAtBothWidths() throws Exception {
        verifyReviewedLiteralTargets("juz-27-28-focused-audit-2026-12-06", 27, 28);
    }

    @Test public void juzTwentySevenAndEightIndependentHindiReverseTargetsAtBothWidths() throws Exception {
        verifyReviewedReverseTargets("juz-27-28-focused-audit-2026-12-06", 27, 28);
    }

    @Test public void juzTwentySevenAndEightReviewedWordMeaningsAreVisibleAtBothWidths() throws Exception {
        verifyReviewedWordMeanings("juz-27-28-focused-audit-2026-12-06", 27, 28);
    }

    @Test public void juzTwentySevenAndEightHindiTouchScopeKeepsBothBoundaries() throws Exception {
        for (int width : new int[] {360, 510}) {
            for (int[] ref : new int[][] {{41,46,1}, {41,47,1}, {46,1,1},
                    {51,30,1}, {51,31,1}, {57,29,1}, {58,1,1},
                    {66,12,1}, {67,1,1}, {77,50,1}, {78,1,1}, {114,6,1}}) {
                Ayah ayah = ayah(ref[0], ref[1]);
                QuranText view = reader(ayah, words(ayah), (word, owner) -> {}, width);
                assertEquals("Juz 27/28 preserves the reviewed touch scope " + ayah.id + " at " + width,
                        ref[2] == 1, view.useHindiWordTouches);
            }
        }
    }

    @Test public void juzTwentySevenAndEightOpeningBismillahKeepsFourExactWordMeanings() throws Exception {
        // Surah 51 begins in Juz 26; only the fifteen openings 52–66 belong here.
        verifyOpeningBismillah(52, 66);
    }

    @Test public void paraTwentyEightReviewedLiteralSelectionsAtBothWidths() throws Exception {
        verifyReviewedLiteralTargets("juz-28-deep-review-2026-12-08", 28, 28);
    }

    @Test public void paraTwentyEightIndependentReverseTargetsAtBothWidthsAndLayouts() throws Exception {
        verifyReviewedReverseTargets("juz-28-deep-review-2026-12-08", 28, 28);
    }

    @Test public void paraTwentyEightIndividualMeaningsAndNotesAtBothWidths() throws Exception {
        verifyReviewedWordMeanings("juz-28-deep-review-2026-12-08", 28, 28);
    }

    @Test public void paraTwentyEightContinuationsOpenFiveExactEarlierWords() throws Exception {
        JSONArray cases = new JSONArray(Files.readString(REPO.resolve(
                "docs/easy-hindi-reviews/juz-28-deep-review-2026-12-08/continuation-cases.json")));
        assertEquals("All five independently read Para 28 continuation fragments remain", 5, cases.length());
        Set<String> actual = new java.util.HashSet<>();
        for (int index = 0; index < cases.length(); index++) {
            JSONObject oracle = cases.getJSONObject(index);
            actual.add(oracle.getString("ref") + "|" + oracle.getString("continuedFrom")
                    + "|" + oracle.getString("text").strip());
        }
        assertEquals("Each continued Hindi fragment keeps its real earlier Arabic word", Set.of(
                "62:3|Q:62:2:W:6|उसे", "62:3|Q:62:2:W:3|भेजा है",
                "64:18|Q:64:17:W:10|वह",
                "66:12|Q:66:11:W:3|मिसाल", "66:12|Q:66:11:W:1|दी"), actual);
        verifyReviewedContinuations("juz-28-deep-review-2026-12-08", 28, 28);
    }

    @Test public void paraTwentyEightFollowupSharedContributionsStayExactAtBothWidths() throws Exception {
        verifyReviewedLiteralTargets("juz-28-followup-2026-12-08", 28, 28);
    }

    @Test public void paraTwentyEightFollowupHindiPrimaryOwnersStayExactAtBothWidths() throws Exception {
        verifyReviewedReverseTargets("juz-28-followup-2026-12-08", 28, 28);
    }

    @Test public void paraTwentyEightFollowupWordCardsKeepTheirReviewedMeanings() throws Exception {
        verifyReviewedWordMeanings("juz-28-followup-2026-12-08", 28, 28);
    }

    @Test public void paraTwentyEightSuppliedConsequentNeverSelectsANeighbor() throws Exception {
        Context context = contextWithAssets();
        EasyHindiStore store = new EasyHindiStore(context);
        Ayah ayah = ayah(66, 4);
        List<ContentStore.Word> words = words(ayah);
        List<ReadingAlignment.Clause> clauses = store.clauses(66, 4);
        int explained = 0;
        for (ReadingAlignment.Clause clause : clauses) for (ReadingAlignment.Segment segment : clause.hindi) {
            if (segment.link == null && segment.continuedFrom == null
                    && Pattern.compile("[\\p{L}\\p{M}\\p{N}]").matcher(segment.text).find()) {
                assertTrue("66:4 permits only its exact explained conditional consequence",
                        isReviewedParaTwentyEightSuppliedConsequent(words, clause, segment));
                explained++;
            }
        }
        assertEquals("Exactly one explained neutral consequence is published", 1, explained);
        int gestures = 0;
        for (int width : new int[] {360, 510}) {
            QuranText arabic = reader(ayah, words, (word, owner) -> fail("Unexpected fallback"), width);
            HindiSelectionProbe selection = new HindiSelectionProbe();
            LinkedAyahTranslation linked = LinkedAyahTranslation.create(context, arabic, words,
                    clauses, List.of(), new Appearance(), false, selection,
                    details -> fail("Neutral text cannot open word details"));
            linked.setContinuationListener(target -> fail("Neutral text cannot open an earlier word"));
            TextView hindi = (TextView) privateField(linked, "translation");
            for (boolean expanded : new boolean[] {false, true})
                for (boolean initialHold : expanded ? new boolean[] {false, true} : new boolean[] {false})
                    for (boolean hold : new boolean[] {false, true})
                        for (String fragment : new String[] {"तो", "बेहतर", "है"}) {
                            linked.clearSelection();
                            if (expanded) assertTrue(linked.select(words.get(words.size() - 1), true, initialHold));
                            Object previousWord = privateField(linked, "selectedWord");
                            Set<Integer> previousHindi = selectedHindiCharacters(linked);
                            Object previousStart = privateField(arabic, "linkedStart");
                            Object previousEnd = privateField(arabic, "linkedEnd");
                            int callbacks = selection.totalCallbacks;
                            touchHindiFragment(hindi, "तो बेहतर है", fragment, hold, width);
                            String label = "66:4 " + fragment + " at " + width + " expanded=" + expanded
                                    + " initialHold=" + initialHold + " hold=" + hold;
                            assertEquals(label + " has no callback", callbacks, selection.totalCallbacks);
                            assertSame(label + " preserves the previous word", previousWord,
                                    privateField(linked, "selectedWord"));
                            assertEquals(label + " preserves the Hindi highlight", previousHindi,
                                    selectedHindiCharacters(linked));
                            assertEquals(label + " preserves Arabic start", previousStart, privateField(arabic, "linkedStart"));
                            assertEquals(label + " preserves Arabic end", previousEnd, privateField(arabic, "linkedEnd"));
                            assertEquals(label + " preserves details visibility", initialHold, detailsVisible(linked));
                            gestures++;
                        }
            linked.clearSelection();
        }
        assertEquals("Three words, both widths, both gestures, and all three selection states", 36, gestures);
        System.out.println("Para 28 exact supplied consequence: " + gestures + " fresh no-op tap/hold checks");
    }

    @Test public void paraTwentyEightReviewedClausesKeepBoundariesAndVisibleNotes() throws Exception {
        JSONArray cases = new JSONArray(Files.readString(REPO.resolve(
                "docs/easy-hindi-reviews/juz-28-deep-review-2026-12-08/native-clause-cases.json")));
        assertTrue("Independently read Para 28 clause cases are present", cases.length() > 0);
        Context context = contextWithAssets();
        EasyHindiStore store = new EasyHindiStore(context);
        Appearance theme = new Appearance();
        theme.reducedEffects = true;
        int boundaryTaps = 0, visibleNotes = 0;
        for (int width : new int[] {360, 510}) for (int index = 0; index < cases.length(); index++) {
            JSONObject oracle = cases.getJSONObject(index);
            String[] ref = oracle.getString("ref").split(":");
            int surah = Integer.parseInt(ref[0]), number = Integer.parseInt(ref[1]);
            assertTrue("Native clause fixture belongs to Para 28", inTanzilJuzRange(28, 28, surah, number));
            Ayah ayah = ayah(surah, number);
            List<ContentStore.Word> words = words(ayah);
            List<ReadingAlignment.Clause> body = store.clauses(surah, number);
            List<ReadingAlignment.Clause> opening = number == 1 ? store.clauses(1, 1) : List.of();
            List<ReadingAlignment.Clause> all = new ArrayList<>(opening);
            all.addAll(body);
            JSONArray ranges = oracle.getJSONArray("ranges");
            JSONArray notes = oracle.optJSONArray("noteCases");
            assertEquals("Exact independently read clause count " + ayah.id, ranges.length(), body.size());
            QuranText arabic = reader(ayah, words, (word, owner) -> fail("Unexpected source fallback"), width);
            LinkedAyahTranslation linked = LinkedAyahTranslation.create(context, arabic, words,
                    body, opening, theme, false,
                    (owner, word, fromArabic, hold) -> owner.select(word, fromArabic, hold),
                    details -> fail("Unexpected details action"));
            assertNotNull(linked);
            List<String> paragraphs = all.stream().map(clause -> clause.hindi.stream()
                    .map(segment -> segment.text).collect(java.util.stream.Collectors.joining())).toList();
            for (int c = 0; c < ranges.length(); c++) {
                JSONArray range = ranges.getJSONArray(c);
                int firstPosition = range.getInt(0), lastPosition = range.getInt(1);
                ReadingAlignment.Clause clause = body.get(c);
                assertEquals("Reviewed clause first word " + ayah.id, firstPosition, clause.links.get(0).firstWord);
                assertEquals("Reviewed clause last word " + ayah.id, lastPosition,
                        clause.links.get(clause.links.size() - 1).lastWord);
                ContentStore.Word first = words.stream().filter(word -> word.id.contains(":W:")
                        && word.position == firstPosition).findFirst().orElseThrow();
                ContentStore.Word last = words.stream().filter(word -> word.id.contains(":W:")
                        && word.position == lastPosition).findFirst().orElseThrow();
                for (ContentStore.Word word : List.of(first, last))
                    for (boolean expandedStart : new boolean[] {false, true}) {
                        linked.clearSelection();
                        if (expandedStart) assertTrue(linked.select(
                                words.get((words.indexOf(word) + 1) % words.size()), true, false));
                        Layout layout = arabic.getLayout();
                        int start = start(ayah, word), line = layout.getLineForOffset(start);
                        RectF bounds = new RectF();
                        assertTrue(new RoundedTextHighlight(context).boundsForLine(layout, start,
                                Math.min(end(ayah, word), layout.getLineVisibleEnd(line)), line, bounds));
                        assertTrue("Clause boundary gesture " + word.id, tap(arabic, line, bounds.centerX()));
                        assertSame(word, privateField(linked, "selectedWord"));
                        assertArabicUnderlinedWords(arabic, List.of(word));
                        assertEquals("Clause paint begins at its reviewed word", start(ayah, first), privateField(arabic, "clauseStart"));
                        assertEquals("Clause paint ends at its reviewed word", end(ayah, last), privateField(arabic, "clauseEnd"));
                        assertEquals("Expanded Hindi preserves the reviewed paragraphs", String.join("\n\n", paragraphs),
                                ((TextView) privateField(linked, "translation")).getText().toString());
                        TextView note = (TextView) privateField(linked, "note");
                        assertEquals("Selected clause explanation is visible", TextView.VISIBLE, note.getVisibility());
                        if (notes != null) for (int n = 0; n < notes.length(); n++) {
                            JSONObject expected = notes.getJSONObject(n);
                            if (expected.getInt("start") != firstPosition) continue;
                            assertEquals("Visible note has the independently read last word", lastPosition, expected.getInt("end"));
                            String excerpt = expected.getString("contains");
                            assertFalse("The independently read note excerpt is nonempty", excerpt.isBlank());
                            assertTrue("Clause retains the explanation " + ayah.id, clause.note.contains(excerpt));
                            assertTrue("Displayed note retains the explanation " + word.id + ": " + excerpt,
                                    note.getText().toString().contains(excerpt));
                            visibleNotes++;
                        }
                        boundaryTaps++;
                    }
            }
            if (notes != null) for (int n = 0; n < notes.length(); n++) {
                JSONObject expected = notes.getJSONObject(n);
                int expectedStart = expected.getInt("start"), expectedEnd = expected.getInt("end");
                assertTrue("Every visible-note oracle names a real reviewed clause", body.stream().anyMatch(clause ->
                        clause.links.get(0).firstWord == expectedStart
                        && clause.links.get(clause.links.size() - 1).lastWord == expectedEnd));
            }
            linked.clearSelection();
        }
        assertTrue("Clause-boundary gestures and visible explanations both executed", boundaryTaps > 0 && visibleNotes > 0);
        System.out.printf("Para 28 independent native clauses: %d cases, %d boundary taps, %d visible note checks%n",
                cases.length(), boundaryTaps, visibleNotes);
    }

    @Test public void productionTapAndLinkedSpansForEveryJuzOneToTenBodyAndOpeningWord() throws Exception {
        verifyTraversal(1, 1, 9, 92, 1327, 25527, 28, 510);
    }

    @Test public void productionTapAndLinkedSpansForEveryJuzTenToTwentyBodyAndOpeningWord() throws Exception {
        verifyTraversal(8, 41, 29, 45, 2185, 28532, 80, 510);
    }

    @Test public void productionTapAndLinkedSpansForEveryJuzTwentyToThirtyBodyAndOpeningWord() throws Exception {
        verifyTraversal(27, 56, 114, 6, 3022, 28317, 348, 510, true);
    }

    @Test public void productionTapAndLinkedSpansForEveryJuzTwentyToThirtyWordAtNarrowWidth() throws Exception {
        verifyTraversal(27, 56, 114, 6, 3022, 28317, 348, 360, true);
    }

    private void verifyTraversal(int firstSurah, int firstAyah, int lastSurah, int lastAyah,
            int expectedAyahs, int expectedBody, int expectedOpening, int width) throws Exception {
        verifyTraversal(firstSurah, firstAyah, lastSurah, lastAyah,
                expectedAyahs, expectedBody, expectedOpening, width, false);
    }

    private void verifyTraversal(int firstSurah, int firstAyah, int lastSurah, int lastAyah,
            int expectedAyahs, int expectedBody, int expectedOpening, int width,
            boolean exhaustiveHindi) throws Exception {
        Context context = contextWithAssets();
        EasyHindiStore store = new EasyHindiStore(context);
        assertTrue("Shipped manifest opens", store.available());
        Appearance theme = new Appearance();
        theme.reducedEffects = true;
        boolean firstJuzOnly = firstSurah == 1 && firstAyah == 1 && lastSurah == 2 && lastAyah == 141;
        boolean secondJuzOnly = firstSurah == 2 && firstAyah == 142 && lastSurah == 2 && lastAyah == 252;
        boolean thirdJuzOnly = firstSurah == 2 && firstAyah == 253 && lastSurah == 3 && lastAyah == 92;
        boolean fourthJuzOnly = firstSurah == 3 && firstAyah == 93 && lastSurah == 4 && lastAyah == 23;
        boolean fifthJuzOnly = firstSurah == 4 && firstAyah == 24 && lastSurah == 4 && lastAyah == 147;
        boolean sixthJuzOnly = firstSurah == 4 && firstAyah == 148 && lastSurah == 5 && lastAyah == 81;
        boolean seventhJuzOnly = firstSurah == 5 && firstAyah == 82 && lastSurah == 6 && lastAyah == 110;
        boolean eighthJuzOnly = firstSurah == 6 && firstAyah == 111 && lastSurah == 7 && lastAyah == 87;
        boolean ninthJuzOnly = firstSurah == 7 && firstAyah == 88 && lastSurah == 8 && lastAyah == 40;
        boolean tenthJuzOnly = firstSurah == 8 && firstAyah == 41 && lastSurah == 9 && lastAyah == 92;
        boolean juzEightToTen = eighthJuzOnly || ninthJuzOnly || tenthJuzOnly;
        boolean eleventhJuzOnly = firstSurah == 9 && firstAyah == 93 && lastSurah == 11 && lastAyah == 5;
        boolean twelfthJuzOnly = firstSurah == 11 && firstAyah == 6 && lastSurah == 12 && lastAyah == 52;
        boolean thirteenthJuzOnly = firstSurah == 12 && firstAyah == 53 && lastSurah == 14 && lastAyah == 52;
        JSONArray paraThirteenShared = thirteenthJuzOnly ? reviewedCases(
                "juz-13-deep-review-2026-12-08", "shared-cases.json") : null;
        boolean fourteenthJuzOnly = firstSurah == 15 && firstAyah == 1 && lastSurah == 16 && lastAyah == 128;
        boolean fifteenthJuzOnly = firstSurah == 17 && firstAyah == 1 && lastSurah == 18 && lastAyah == 74;
        boolean sixteenthJuzOnly = firstSurah == 18 && firstAyah == 75 && lastSurah == 20 && lastAyah == 135;
        boolean seventeenthJuzOnly = firstSurah == 21 && firstAyah == 1 && lastSurah == 22 && lastAyah == 78;
        boolean eighteenthJuzOnly = firstSurah == 23 && firstAyah == 1 && lastSurah == 25 && lastAyah == 20;
        boolean nineteenthJuzOnly = firstSurah == 25 && firstAyah == 21 && lastSurah == 27 && lastAyah == 55;
        boolean fifteenOrSixteen = fifteenthJuzOnly || sixteenthJuzOnly;
        boolean twentiethJuzOnly = firstSurah == 27 && firstAyah == 56 && lastSurah == 29 && lastAyah == 45;
        boolean twentyFirstJuzOnly = firstSurah == 29 && firstAyah == 46 && lastSurah == 33 && lastAyah == 30;
        boolean twentySecondJuzOnly = firstSurah == 33 && firstAyah == 31 && lastSurah == 36 && lastAyah == 27;
        boolean twentyThirdJuzOnly = firstSurah == 36 && firstAyah == 28 && lastSurah == 39 && lastAyah == 31;
        boolean twentyFourthJuzOnly = firstSurah == 39 && firstAyah == 32 && lastSurah == 41 && lastAyah == 46;
        boolean twentyNinthJuzOnly = firstSurah == 67 && firstAyah == 1 && lastSurah == 77 && lastAyah == 50;
        boolean twentyFifthJuzOnly = firstSurah == 41 && firstAyah == 47 && lastSurah == 45 && lastAyah == 37;
        boolean twentySixthJuzOnly = firstSurah == 46 && firstAyah == 1 && lastSurah == 51 && lastAyah == 30;
        boolean twentySeventhJuzOnly = firstSurah == 51 && firstAyah == 31 && lastSurah == 57 && lastAyah == 29;
        boolean twentyEighthJuzOnly = firstSurah == 58 && firstAyah == 1 && lastSurah == 66 && lastAyah == 12;
        boolean thirtiethJuzOnly = firstSurah == 78 && firstAyah == 1 && lastSurah == 114 && lastAyah == 6;
        boolean juz17through20 = firstSurah == 21 && firstAyah == 1 && lastSurah == 29 && lastAyah == 45;
        boolean juz21or22 = twentyFirstJuzOnly || twentySecondJuzOnly;
        boolean juz23or24 = (firstSurah == 36 && firstAyah == 28 && lastSurah == 39 && lastAyah == 31)
                || twentyFourthJuzOnly;
        int hindiTouches = 0;
        int ayahCount = 0, bodyCount = 0, openingCount = 0, localGroupNotes = 0;
        try (var controller = sixthJuzOnly
                ? org.robolectric.Robolectric.buildActivity(android.app.Activity.class).setup().visible() : null;
                var source = Files.lines(REPO.resolve("source-vault/tanzil/quran-uthmani.txt"))) {
            for (String line : (Iterable<String>) source::iterator) {
                if (!line.matches("^\\d+\\|\\d+\\|.*")) continue;
                String[] parts = line.split("\\|", 3);
                int surah = Integer.parseInt(parts[0]), number = Integer.parseInt(parts[1]);
                if (surah < firstSurah || surah == firstSurah && number < firstAyah) continue;
                if (surah > lastSurah || surah == lastSurah && number > lastAyah) break;
                ayahCount++;
                Ayah ayah = new Ayah(surah, number, parts[2], "", ayahCount - 1);
                List<ContentStore.Word> words = words(ayah);
                QuranText text = reader(ayah, words, (word, owner) -> fail("Unexpected source fallback " + word.id), width);
                if (sixthJuzOnly) attachJuzSixArabic(controller.get(), text, width);
                Layout layout = text.getLayout();
                List<ReadingAlignment.Clause> body = store.clauses(surah, number);
                List<ReadingAlignment.Clause> opening = number == 1 && surah != 1 && surah != 9 ? store.clauses(1, 1) : List.of();
                if (seventhJuzOnly || thirteenthJuzOnly || fourteenthJuzOnly
                        || sixteenthJuzOnly || eighteenthJuzOnly || nineteenthJuzOnly
                        || twentiethJuzOnly || twentySecondJuzOnly || twentyFifthJuzOnly || twentySixthJuzOnly
                        || twentySeventhJuzOnly || twentyEighthJuzOnly || twentyNinthJuzOnly || thirtiethJuzOnly) {
                    for (ReadingAlignment.Clause clause : body) {
                        for (ReadingAlignment.Link link : clause.links) {
                            assertEquals("One Arabic owner in " + ayah.id, link.firstWord, link.lastWord);
                        }
                    }
                }
                if (thirteenthJuzOnly) verifyParaThirteenSharedOwners(ayah, body, paraThirteenShared);
                Consumer<LinkedAyahTranslation.DetailsSelection> badFallback = selection -> fail("Unexpected word sheet " + selection.words.get(0).id);
                HindiSelectionProbe hindiSelection = new HindiSelectionProbe();
                LinkedAyahTranslation linked = LinkedAyahTranslation.create(context, text, words, body, opening, theme,
                        false, hindiSelection, badFallback);
                assertNotNull(ayah.id, linked);
                if (firstJuzOnly || secondJuzOnly || thirdJuzOnly || fourthJuzOnly || fifthJuzOnly || sixthJuzOnly || seventhJuzOnly || eighthJuzOnly || ninthJuzOnly || tenthJuzOnly
                        || eleventhJuzOnly || twelfthJuzOnly || thirteenthJuzOnly || fourteenthJuzOnly || fifteenOrSixteen || juz17through20 || juz21or22 || juz23or24 || exhaustiveHindi) {
                    int collapsedTouches = verifyHindiTouches(linked, body, opening, words, width,
                            firstJuzOnly || secondJuzOnly || fifthJuzOnly || sixthJuzOnly || seventhJuzOnly || eighthJuzOnly || ninthJuzOnly || tenthJuzOnly || eleventhJuzOnly || twelfthJuzOnly || thirteenthJuzOnly || fourteenthJuzOnly || fifteenOrSixteen || juz17through20 || juz21or22 || juz23or24 || exhaustiveHindi, hindiSelection);
                    hindiTouches += collapsedTouches;
                    if (exhaustiveHindi || firstJuzOnly || secondJuzOnly || thirdJuzOnly || fourthJuzOnly || fifthJuzOnly
                            || sixthJuzOnly || seventhJuzOnly || juzEightToTen || eleventhJuzOnly || twelfthJuzOnly) {
                        assertEquals("Every Hindi target also works with expanded reading clauses " + ayah.id,
                                collapsedTouches, verifyHindiTouches(linked, body, opening, words, width, exhaustiveHindi || firstJuzOnly || secondJuzOnly || fifthJuzOnly || sixthJuzOnly || seventhJuzOnly || eighthJuzOnly || ninthJuzOnly || tenthJuzOnly || eleventhJuzOnly || twelfthJuzOnly, true, hindiSelection));
                    }
                }
                TextView note = (TextView) privateField(linked, "note");
                TextView gloss = (TextView) privateField(linked, "gloss");
                RoundedTextHighlight geometry = new RoundedTextHighlight(context);
                RectF bounds = new RectF();
                for (int index = 0; index < words.size(); index++) {
                    ContentStore.Word word = words.get(index);
                    boolean pre = word.id.contains(":B:");
                    if (pre) openingCount++;
                    else bodyCount++;
                    int position = pre ? index + 1 : word.position;
                    ReadingAlignment.Clause expected = expectedClause(pre ? opening : body, position);
                    ReadingAlignment.Link expectedLink = expected.links.stream()
                            .filter(link -> link.firstWord <= position && link.lastWord >= position)
                            .findFirst().orElseThrow();
                    List<String> expectedFragments = expected.hindi.stream().filter(segment -> segment.owners.contains(expectedLink))
                            .map(segment -> segment.text.stripLeading()).toList();
                    if (juz23or24 || secondJuzOnly || fourthJuzOnly || fifthJuzOnly || sixthJuzOnly || juzEightToTen || eleventhJuzOnly || twelfthJuzOnly || exhaustiveHindi) {
                        assertTrue("Every Arabic link owns visible Hindi meaning characters " + word.id,
                                expectedFragments.stream().anyMatch(fragment -> Pattern.compile("[\\p{L}\\p{M}\\p{N}]").matcher(fragment).find()));
                    }
                    // Test each Arabic identity both from a clear reader and from a
                    // different selected word with its reading clause already expanded.
                    boolean bothArabicStates = secondJuzOnly || thirdJuzOnly || fourthJuzOnly || fifthJuzOnly
                            || sixthJuzOnly || seventhJuzOnly || juzEightToTen || eleventhJuzOnly || twelfthJuzOnly
                            || thirteenthJuzOnly || fourteenthJuzOnly || fifteenthJuzOnly || sixteenthJuzOnly || seventeenthJuzOnly
                            || eighteenthJuzOnly || nineteenthJuzOnly || twentiethJuzOnly || twentyFirstJuzOnly
                            || twentySecondJuzOnly || twentyThirdJuzOnly || twentyFourthJuzOnly || twentyFifthJuzOnly || twentySixthJuzOnly
                            || twentySeventhJuzOnly || twentyEighthJuzOnly || twentyNinthJuzOnly || thirtiethJuzOnly;
                    for (boolean expandedStart : bothArabicStates && words.size() > 1
                            ? new boolean[]{false, true} : new boolean[]{false}) {
                        for (boolean hold : sixthJuzOnly ? new boolean[]{false, true} : new boolean[]{false}) {
                        if (expandedStart) {
                            ContentStore.Word seed = words.get((index + 1) % words.size());
                            assertNotSame("Expanded start uses another Arabic word", word, seed);
                            linked.select(seed, true, false);
                            assertSame("Expanded start really selected the seed", seed, privateField(linked, "selectedWord"));
                        }
                        int start = start(ayah, word);
                        int lineNo = layout.getLineForOffset(start);
                        int end = Math.min(end(ayah, word), layout.getLineVisibleEnd(lineNo));
                        assertTrue("Glyph advance " + word.id, geometry.boundsForLine(layout, start, end, lineNo, bounds));
                        if (sixthJuzOnly) {
                            int callbacks = hindiSelection.totalCallbacks;
                            touchJuzTwentyOneSourceWord(ayah, word, text, hold);
                            assertEquals("Every Para 6 Arabic gesture emits one fresh callback " + word.id,
                                    callbacks + 1, hindiSelection.totalCallbacks);
                            assertEquals("Only a Para 6 Arabic hold shows details for " + word.id,
                                    hold, detailsVisible(linked));
                            assertArabicUnderlinedWords(text, List.of(word));
                            assertEquals("The individual Para 6 Arabic card contains one exact word " + word.id,
                                    List.of(word), linked.detailsSelection().words);
                        } else {
                            assertTrue("Tap delivered " + word.id, tap(text, lineNo, bounds.centerX()));
                        }
                        assertSame("Selected exact Arabic ID " + word.id, word, privateField(linked, "selectedWord"));
                        assertEquals("Selected Hindi spans " + word.id, expectedFragments, selectedHindi(linked));
                        ReadingAlignment.WordMeaning specific = expected.wordMeanings.get(position);
                        int passageOffset = pre || opening.isEmpty() ? 0 : 4;
                        assertArabicUnderlinedWords(text, specific != null ? List.of(word)
                                : words.subList(passageOffset + expectedLink.firstWord - 1,
                                        passageOffset + expectedLink.lastWord));
                        if (seventhJuzOnly || eighteenthJuzOnly || twentySixthJuzOnly || twentySeventhJuzOnly || twentyEighthJuzOnly || twentyNinthJuzOnly) {
                            assertArabicUnderlinedWords(text, List.of(word));
                        }
                        if ((firstJuzOnly || secondJuzOnly || fourthJuzOnly || fifthJuzOnly || sixthJuzOnly || juzEightToTen || eleventhJuzOnly || twelfthJuzOnly || juz23or24) && expectedLink.firstWord != expectedLink.lastWord) {
                            assertNotNull("Every Arabic phrase member keeps its own meaning " + word.id, specific);
                            assertFalse("Phrase member base meaning " + word.id, specific.baseMeaning.isBlank());
                            assertFalse("Phrase member context meaning " + word.id, specific.contextMeaning.isBlank());
                            assertFalse("Phrase member teaching note " + word.id, specific.teacherNote.isBlank());
                        }
                        String expectedVisibleMeaning = specific == null || specific.contextMeaning.isEmpty()
                                ? expectedLink.gloss : specific.contextMeaning;
                        if (exhaustiveHindi || secondJuzOnly || fourthJuzOnly || fifthJuzOnly || sixthJuzOnly || juzEightToTen || eleventhJuzOnly || twelfthJuzOnly) {
                            assertFalse("Every Arabic word has a meaning " + word.id, expectedVisibleMeaning.isBlank());
                            if (expectedLink.firstWord != expectedLink.lastWord) {
                                assertNotNull("A phrase member has its own word meaning " + word.id, specific);
                                assertFalse("A phrase member has its own context meaning " + word.id, specific.contextMeaning.isBlank());
                            }
                            String base = specific == null ? expectedLink.baseMeaning : specific.baseMeaning;
                            assertFalse("Every Arabic word has a base meaning " + word.id, base.isBlank());
                            if (!base.equals(expectedVisibleMeaning)) {
                                assertTrue("Word base is visible on tap " + word.id, note.getText().toString().contains(base));
                            }
                        }
                        assertTrue("Inline meaning " + word.id, gloss.getText().toString().endsWith(expectedVisibleMeaning));
                        assertEquals("Note visible on tap " + word.id, TextView.VISIBLE, note.getVisibility());
                        String sharedNote = expectedLink.teacherNote.isEmpty() ? expected.note : expectedLink.teacherNote;
                        if (exhaustiveHindi || secondJuzOnly || fourthJuzOnly || fifthJuzOnly || sixthJuzOnly || juzEightToTen || eleventhJuzOnly || twelfthJuzOnly) assertFalse("Every Arabic word has a learning note " + word.id, sharedNote.isBlank());
                        assertTrue("Local phrase or word lesson " + word.id, note.getText().toString().contains(sharedNote));
                        if (twentyThirdJuzOnly || twentySixthJuzOnly || twentySeventhJuzOnly) {
                            assertFalse("Every reviewed reading clause has a sentence explanation " + word.id,
                                    expected.note.isBlank());
                            assertTrue("Every reviewed word keeps its complete clause explanation visible " + word.id,
                                    note.getText().toString().contains(expected.note.trim()));
                        }
                        if (specific != null) {
                            if (!expandedStart && !hold) localGroupNotes++;
                            String visibleNote = note.getText().toString();
                            assertTrue("Word-level lesson inside a phrase " + word.id,
                                    visibleNote.contains(specific.teacherNote));
                            if (!specific.contextMeaning.equals(expectedLink.gloss)) {
                                assertTrue("Word-level context inside a phrase " + word.id,
                                        visibleNote.contains(specific.contextMeaning));
                            }
                            if (!specific.baseMeaning.equals(expectedLink.gloss)
                                    && !specific.baseMeaning.equals(specific.contextMeaning)) {
                                assertTrue("Word-level base inside a phrase " + word.id,
                                        visibleNote.contains(specific.baseMeaning));
                            }
                        }
                        linked.clearSelection();
                        }
                    }
                }
            }
        }
        // Exact local lexical-run totals after the published clarity editions:
        // 1.3.99 (e3e3aff) updates Juz 1–10; 1.3.100 (e96c19a) updates Juz 10–20.
        // Shared owners count once; neutral/continued text has separate checks.
        // In 1:7, the accepted "सख़्त नाराज़गी हुई" replaces "ग़ज़ब हुआ" (+1).
        if (firstJuzOnly) assertEquals("Linked Hindi words in the first juz", 5459, hindiTouches);
        // The published Para 2 wording preserves all Arabic words and exposes
        // 5,584 linked Hindi lexical runs.
        if (secondJuzOnly) assertEquals("Linked Hindi words in the second juz", 5584, hindiTouches);
        // Para 3's fresh complete reading retains 2,225 Baqarah runs,
        // 3,526 Aal Imran runs and 12 opening Bismillah runs after the reviewed repairs.
        if (thirdJuzOnly) assertEquals("Linked Hindi words in the third juz", 5763, hindiTouches);
        // Para 4 published wording and exact subword splits expose 5,578 linked
        // Hindi runs, including the twelve opening Bismillah runs before 4:1.
        if (fourthJuzOnly) assertEquals("Linked Hindi words in the fourth juz", 5578, hindiTouches);
        // The two words continued from 4:23 have a separate cross-ayah gesture test.
        if (fifthJuzOnly) assertEquals("Local Hindi word targets in the fifth juz", 5456, hindiTouches);
        // The published wording has 1,224 An-Nisa and 4,238 Al-Ma'idah lexical targets,
        // plus the twelve opening Bismillah targets before 5:1.
        if (sixthJuzOnly) assertEquals("Every reviewed Hindi target in the sixth juz", 5474, hindiTouches);
        // Every lexical span in the seventh juz has an individually selectable owner.
        if (seventhJuzOnly) assertEquals("6,046 reviewed Hindi body targets and twelve opening targets in the seventh juz", 6058, hindiTouches);
        // Includes twelve opening Bismillah runs before 7:1. The nine earlier-ayah
        // continuation runs have separate exact-source tap and hold tests.
        if (eighthJuzOnly) assertEquals("Linked Hindi words in the eighth juz", 5698, hindiTouches);
        // Para 9 includes the rephrased continuations and separately selectable case markers.
        if (ninthJuzOnly) assertEquals("Linked Hindi words in the ninth juz", 5529, hindiTouches);
        // Both clarity editions affect Para 10: 1,411 Anfal runs and 3,993
        // Tawbah runs; every lexical run has an explicit local owner.
        if (tenthJuzOnly) assertEquals("Linked Hindi words in the tenth juz", 5404, hindiTouches);
        // Seven lexical runs in three exact earlier-ayah fragments have separate
        // continuation tap/hold and displayed-source tests; they are not local targets.
        if (eleventhJuzOnly) assertEquals("Linked Hindi words in the eleventh juz", 5911, hindiTouches);
        // Six supplied elided-verb fragments have separate neutral gesture
        // checks. All 5,949 actual word-linked targets, including the opening,
        // must pass in both Hindi layouts and at each requested width.
        if (twelfthJuzOnly) assertEquals("Linked Hindi words in the twelfth juz", 5949, hindiTouches);
        if (thirteenthJuzOnly) assertEquals("5,856 reviewed body runs and two openings", 5880, hindiTouches);
        // The published local total includes both openings; the 12 continued
        // lexical runs retain their own exact-source tap/hold tests.
        if (fourteenthJuzOnly) assertEquals("Para 14 local Hindi targets, including both openings",
                5698, hindiTouches);
        // Nine repeated-verb runs navigate to their previous-ayah word and have
        // separate tap/hold expectations; this count covers only local owners.
        if (sixteenthJuzOnly) assertEquals("5,899 reviewed local body runs and two openings in the sixteenth juz", 5923, hindiTouches);
        // The published Para 17 count includes 2,548 Al-Anbiya body runs, 2,605
        // Al-Hajj body runs and two twelve-run opening Bismillahs.
        if (seventeenthJuzOnly) assertEquals("Every reviewed Hindi target in Para 17, including both openings",
                5177, hindiTouches);
        // The two Hindi words in the continued verb at 23:20 navigate to 23:19
        // and have separate tap/hold checks; these are all local Hindi targets.
        if (eighteenthJuzOnly) assertEquals("5,489 local body targets and three openings in the eighteenth juz",
                5525, hindiTouches);
        // Published Para 19 wording: 5,697 local body lexical targets plus
        // two twelve-target openings. Eight continued lexical targets and the
        // six supplied remembering words retain separate exact gesture tests.
        if (nineteenthJuzOnly) assertEquals("5,697 local body targets and two openings in Para 19",
                5721, hindiTouches);
        // Edition 1.3.101. Counts include linked opening runs. Supplied text
        // and links to an earlier ayah have separate gesture expectations.
        if (twentiethJuzOnly) assertEquals("Para 20 Hindi targets", 5409, hindiTouches);
        if (twentyFirstJuzOnly) assertEquals("Para 21 Hindi targets", 5462, hindiTouches);
        if (twentySecondJuzOnly) assertEquals("Para 22 Hindi targets", 5516, hindiTouches);
        if (twentyThirdJuzOnly) assertEquals("Para 23 Hindi targets", 5729, hindiTouches);
        if (twentyFourthJuzOnly) assertEquals("Para 24 Hindi targets", 5347, hindiTouches);
        if (twentyFifthJuzOnly) assertEquals("Para 25 Hindi targets", 5745, hindiTouches);
        if (twentySixthJuzOnly) assertEquals("Para 26 Hindi targets", 5825, hindiTouches);
        if (twentySeventhJuzOnly) assertEquals("Para 27 Hindi targets", 5762, hindiTouches);
        if (twentyEighthJuzOnly) assertEquals("Para 28 Hindi targets", 5861, hindiTouches);
        if (twentyNinthJuzOnly) assertEquals("Para 29 Hindi targets", 6019, hindiTouches);
        if (thirtiethJuzOnly) assertEquals("Para 30 Hindi targets", 5678, hindiTouches);
        if (firstSurah == 27 && firstAyah == 56 && lastSurah == 114 && lastAyah == 6) {
            assertEquals("All Hindi targets in Juz 20 through 30", 62353, hindiTouches);
        }
        assertEquals(expectedAyahs, ayahCount);
        assertEquals(expectedBody, bodyCount);
        assertEquals(expectedOpening, openingCount);
        if (!seventhJuzOnly && !fourthJuzOnly && !juz23or24 && !exhaustiveHindi) assertTrue("Authored word notes within a shared phrase are present", localGroupNotes > 0);
        if (exhaustiveHindi) assertTrue("Every para includes reverse Hindi touch targets", hindiTouches > 0);
        System.out.printf("Native Android reader at %d px checked %,d ayahs, %,d exact Arabic body touch targets, %,d opening touch targets, %,d Hindi touch targets, and %d group member meanings%n",
                width, ayahCount, bodyCount, openingCount, hindiTouches, localGroupNotes);
        if (exhaustiveHindi || secondJuzOnly || thirdJuzOnly || fourthJuzOnly || fifthJuzOnly || sixthJuzOnly || juzEightToTen || eleventhJuzOnly || twelfthJuzOnly) System.out.printf("All %,d Hindi targets also passed expanded-clause taps at %d px%n", hindiTouches, width);
        if (seventhJuzOnly) System.out.printf("All %,d Para 7 Arabic targets passed fresh and previously selected starts; all %,d Hindi targets passed fresh taps and long presses in collapsed and expanded layouts at %d px%n", bodyCount + openingCount, hindiTouches, width);
        if (twentySecondJuzOnly || twentySeventhJuzOnly || twentyNinthJuzOnly || thirtiethJuzOnly) System.out.printf("All eligible Arabic targets also passed taps from a different selected word at %d px; one-word ayahs use a clear start only%n", width);
        if (secondJuzOnly || thirdJuzOnly || fourthJuzOnly || fifthJuzOnly || sixthJuzOnly || juzEightToTen || eleventhJuzOnly || twelfthJuzOnly || thirteenthJuzOnly || fourteenthJuzOnly || sixteenthJuzOnly || seventeenthJuzOnly || eighteenthJuzOnly || nineteenthJuzOnly || twentiethJuzOnly || twentyFirstJuzOnly || twentyFourthJuzOnly || twentyEighthJuzOnly) System.out.printf("All %,d Arabic targets also passed taps from a different selected word at %d px%n", bodyCount + openingCount, width);
        if (seventeenthJuzOnly) System.out.printf("All %,d Para 17 Hindi targets passed fresh taps and long presses in collapsed and expanded layouts at %d px%n", hindiTouches, width);
        if (nineteenthJuzOnly) System.out.printf("All %,d Para 19 local Hindi targets also passed fresh taps and long presses in collapsed and expanded layouts at %d px; three supplied remembering verbs and five continued fragments have separate exact gesture checks%n", hindiTouches, width);
        if (twentyFirstJuzOnly) System.out.printf("All %,d Para 21 local Hindi targets also passed fresh taps and long presses in collapsed and expanded layouts at %d px%n", hindiTouches, width);
        if (twentyThirdJuzOnly) System.out.printf("All %,d Para 23 Arabic targets also passed taps from a different selected word, and all %,d Hindi targets passed fresh taps and long presses in collapsed and expanded layouts at %d px%n", bodyCount + openingCount, hindiTouches, width);
        if (twentyFourthJuzOnly) System.out.printf("All %,d Para 24 Hindi targets also passed fresh long presses in collapsed and expanded layouts at %d px%n", hindiTouches, width);
        if (twentySixthJuzOnly) System.out.printf("All %,d Para 26 local Hindi targets also passed fresh taps and long presses in collapsed and expanded layouts at %d px; exact continued and supplied fragments have independent gestures%n", hindiTouches, width);
        if (twentySeventhJuzOnly) System.out.printf("All %,d Para 27 local Hindi targets also passed fresh taps and long presses in collapsed and expanded layouts at %d px; nine continued and three neutral fragments have independent gestures%n", hindiTouches, width);
        if (twentyEighthJuzOnly) System.out.printf("All %,d Para 28 local Hindi targets also passed fresh taps and long presses in collapsed and expanded layouts at %d px; five continued fragments and the supplied consequence have separate independent gestures%n", hindiTouches, width);
        if (twentyNinthJuzOnly) System.out.printf("All %,d Para 29 local Hindi targets also passed fresh taps and long presses in collapsed and expanded layouts at %d px; continued fragments and the supplied predicate have separate independent gestures%n", hindiTouches, width);
    }

    private void verifyParaThreeFourReverseCase(int surah, int number, int position,
            String anchor, String fragment) throws Exception {
        // These Arabic positions come from the reviewed Arabic words, not from
        // the production Hindi arrays. Each gesture must make a fresh callback.
        Context context = contextWithAssets();
        EasyHindiStore store = new EasyHindiStore(context);
        JSONObject oracle = new JSONObject().put("word", position).put("anchor", anchor).put("text", fragment);
        for (int width : new int[] {360, 510}) {
            Ayah ayah = ayah(surah, number);
            List<ContentStore.Word> words = words(ayah);
            QuranText arabic = reader(ayah, words, (word, owner) -> fail("Unexpected fallback " + word.id), width);
            HindiSelectionProbe selection = new HindiSelectionProbe();
            LinkedAyahTranslation linked = LinkedAyahTranslation.create(context, arabic, words,
                    store.clauses(surah, number), List.of(), new Appearance(), false, selection,
                    details -> fail("Unexpected details action"));
            for (boolean expanded : new boolean[] {false, true}) for (boolean hold : new boolean[] {false, true}) {
                verifyExplicitReverseTouches(linked, words, oracle, width, expanded, hold, selection);
            }
            linked.clearSelection();
        }
    }

    @Test public void paraThreeFourDeathHasItsOwnPrimaryTarget() throws Exception {
        verifyParaThreeFourReverseCase(3, 143, 4, "मौत से तुम्हारा", "मौत");
        verifyParaThreeFourReverseCase(3, 143, 2, "पहले तुम उसी", "तुम");
    }

    @Test public void paraThreeFourFinalLiteralSelectionsStayExactAtBothWidths() throws Exception {
        verifyReviewedLiteralTargets("juz-03-04-final-audit-2026-12-06", 3, 4);
    }

    @Test public void paraThreeFourFinalLexicalBasesStayVisibleAtBothWidths() throws Exception {
        verifyReviewedWordMeanings("juz-03-04-final-audit-2026-12-06", 3, 4, "base-cases.json");
    }

    @Test public void paraThreeFourContextNotesExplainSharedAndLiteralMeanings() throws Exception {
        verifyReviewedWordMeanings("juz-03-04-final-audit-2026-12-06", 3, 4);
    }

    @Test public void paraThreeFourExclusiveParticleHasItsOwnPrimaryTarget() throws Exception {
        verifyParaThreeFourReverseCase(3, 65, 11, "उनके बाद ही", "ही");
    }

    @Test public void paraThreeFourSharedAddresseeIncludesBothGroups() throws Exception {
        // لِلَّذِينَ is the primary reverse owner, while وَالْأُمِّيِّينَ also
        // contributes the shared addressee. A correct primary alone is insufficient.
        verifyParaThreeFourReverseCase(3, 20, 10, "उनसे पूछो", "उनसे");
        for (int width : new int[] {360, 510}) verifyLiteralPhrases(List.of(
                o(3,20,13,p("और जिन्हें पहले अल्लाह की किताब नहीं दी गई"),p("उनसे पूछो","उनसे"))
        ), width);
    }

    @Test public void paraThreeFourInsertedConjunctionRemainsNeutral() throws Exception {
        // Both reviewed paras express supplied connectors with natural punctuation.
        // Retain the Para 3 punctuation gesture and Para 4 no-insertion controls.
        verifyParaThreeFourNeutralFragment(2, 273, "रोक दिए गए हैं, ज़मीन", ",");
        EasyHindiStore store = new EasyHindiStore(contextWithAssets());
        assertFalse("The reviewed 3:99 sentence no longer inserts this conjunction",
                store.text("Q:3:99").contains("और उसे टेढ़ा"));
        assertFalse("The reviewed 3:126 description no longer inserts this conjunction",
                store.text("Q:3:126").contains("और हर काम समझदारी से करता है"));
        assertFalse("The reviewed 4:4 descriptions no longer insert this conjunction",
                store.text("Q:4:4").contains("ख़ुशी और बेफ़िक्री से"));
        for (int width : new int[] {360, 510}) verifyLiteralPhrases(List.of(
                o(3,4,17,p("लेने वाला है")),
                o(3,4,18,p("बदला")),
                o(3,6,13,p("हर काम समझ-बूझ से करता है")),
                o(3,126,17,p("हर काम समझदारी से करता है")),
                o(4,4,14,p("बेफ़िक्री"),p("बेफ़िक्री से", "से"))
        ), width);
    }

    @Test public void paraThreeFourRootWawDoesNotInventAConjunction() throws Exception {
        // وَدُّوا starts with root w-d-d. The reviewed Hindi now starts its
        // own sentence instead of inventing a coordinating conjunction.
        EasyHindiStore store = new EasyHindiStore(contextWithAssets());
        assertFalse("Root waw does not reintroduce a Hindi conjunction",
                store.text("Q:3:118").contains("छोड़ते और चाहते हैं"));
        verifyParaThreeFourReverseCase(3, 118, 12, "वे चाहते हैं", "वे");
        for (int width : new int[] {360, 510}) verifyLiteralPhrases(List.of(
                o(3,118,12,p("वे चाहते हैं"))
        ), width);
    }

    private void verifyParaThreeFourNeutralFragment(int surah, int number, String anchor, String fragment) throws Exception {
        Context context = contextWithAssets();
        EasyHindiStore store = new EasyHindiStore(context);
        for (int width : new int[] {360, 510}) {
            Ayah ayah = ayah(surah, number);
            List<ContentStore.Word> words = words(ayah);
            QuranText arabic = reader(ayah, words, (word, owner) -> {}, width);
            HindiSelectionProbe selection = new HindiSelectionProbe();
            LinkedAyahTranslation linked = LinkedAyahTranslation.create(context, arabic, words,
                    store.clauses(surah,number), List.of(), new Appearance(), false, selection,
                    details -> fail("Unexpected details action"));
            TextView hindi = (TextView) privateField(linked, "translation");
            for (boolean expanded : new boolean[] {false, true}) for (boolean hold : new boolean[] {false, true}) {
                linked.clearSelection();
                if (expanded) linked.select(words.get(0), true, false);
                Object beforeWord = privateField(linked, "selectedWord");
                Set<Integer> beforePaint = selectedHindiCharacters(linked);
                int beforeCallbacks = selection.callbacks;
                touchHindiFragment(hindi, anchor, fragment, hold, width);
                assertEquals("The added Hindi conjunction has no Arabic selection callback", beforeCallbacks, selection.callbacks);
                assertSame("A neutral conjunction keeps the existing selection", beforeWord, privateField(linked, "selectedWord"));
                assertEquals("A neutral conjunction adds no highlight", beforePaint, selectedHindiCharacters(linked));
                assertEquals("A neutral conjunction cannot show details", false, detailsVisible(linked));
            }
            linked.clearSelection();
        }
    }

    @Test public void paraThreeFourAllNeutralTokensIgnoreTapsAndHolds() throws Exception {
        verifyNeutralHindiTouches(new int[][] {{2, 253, 286}, {3, 1, 200}, {4, 1, 23}}, "Para 3/4");
    }

    @Test public void juzEightToTenSuppliedContextAndPunctuationDoNotSelectNeighbors() throws Exception {
        verifyNeutralHindiTouches(new int[][] {{6, 111, 165}, {7, 1, 206}, {8, 1, 75}, {9, 1, 92}}, "Para 8/9/10");
    }

    private void verifyNeutralHindiTouches(int[][] ranges, String scope) throws Exception {
        Context context = contextWithAssets();
        EasyHindiStore store = new EasyHindiStore(context);
        Pattern tokenPattern = Pattern.compile("\\S+");
        int checks = 0, reviewedAyahs = 0;
        for (int width : new int[] {360, 510}) {
            for (int[] range : ranges) {
                int surah = range[0], first = range[1], last = range[2];
                for (int number = first; number <= last; number++) {
                    List<ReadingAlignment.Clause> body = store.clauses(surah, number);
                    List<ReadingAlignment.Clause> opening = number == 1 && surah != 9 ? store.clauses(1, 1) : List.of();
                    List<ReadingAlignment.Clause> clauses = new ArrayList<>(opening);
                    clauses.addAll(body);
                    if (clauses.stream().flatMap(clause -> clause.hindi.stream())
                            .noneMatch(segment -> segment.link == null && segment.continuedFrom == null && !segment.text.isBlank())) continue;
                    reviewedAyahs++;
                    Ayah ayah = ayah(surah, number);
                    List<ContentStore.Word> words = words(ayah);
                    QuranText arabic = reader(ayah, words, (word, owner) -> {}, width);
                    HindiSelectionProbe selection = new HindiSelectionProbe();
                    LinkedAyahTranslation linked = LinkedAyahTranslation.create(context, arabic, words,
                            body, opening, new Appearance(), false, selection,
                            details -> fail("Unexpected details action"));
                    TextView hindi = (TextView) privateField(linked, "translation");
                    for (boolean expanded : new boolean[] {false, true}) {
                        int offset = 0;
                        for (int c = 0; c < clauses.size(); c++) {
                            if (c > 0) offset += expanded || !opening.isEmpty() && c == opening.size() ? 2 : 1;
                            for (ReadingAlignment.Segment segment : clauses.get(c).hindi) {
                                int segmentStart = offset;
                                offset += segment.text.length();
                                if (segment.link != null || segment.continuedFrom != null) continue;
                                Matcher tokens = tokenPattern.matcher(segment.text);
                                while (tokens.find()) for (boolean hold : new boolean[] {false, true}) {
                                    linked.clearSelection();
                                    if (expanded) linked.select(words.get(0), true, false);
                                    assertEquals(segment.text, hindi.getText().subSequence(segmentStart, offset).toString());
                                    Object beforeWord = privateField(linked, "selectedWord");
                                    Set<Integer> beforePaint = selectedHindiCharacters(linked);
                                    Object beforeArabicStart = privateField(arabic, "linkedStart");
                                    Object beforeArabicEnd = privateField(arabic, "linkedEnd");
                                    int before = selection.totalCallbacks;
                                    int start = segmentStart + tokens.start(), end = segmentStart + tokens.end();
                                    int spec = MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY);
                                    hindi.measure(spec, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
                                    hindi.layout(0, 0, hindi.getMeasuredWidth(), hindi.getMeasuredHeight());
                                    Layout layout = hindi.getLayout();
                                    int line = layout.getLineForOffset(start);
                                    end = Math.min(end, layout.getLineVisibleEnd(line));
                                    float right = layout.getLineForOffset(end) == line
                                            ? layout.getPrimaryHorizontal(end) : layout.getLineRight(line);
                                    float x = (layout.getPrimaryHorizontal(start) + right) / 2f + hindi.getTotalPaddingLeft();
                                    float y = (layout.getLineTop(line) + layout.getLineBottom(line)) / 2f + hindi.getTotalPaddingTop();
                                    long time = SystemClock.uptimeMillis();
                                    MotionEvent down = MotionEvent.obtain(time, time, MotionEvent.ACTION_DOWN, x, y, 0);
                                    hindi.dispatchTouchEvent(down);
                                    down.recycle();
                                    if (hold) org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(
                                            java.time.Duration.ofMillis(android.view.ViewConfiguration.getLongPressTimeout()
                                                    + android.view.ViewConfiguration.getTapTimeout() + 25L));
                                    MotionEvent up = MotionEvent.obtain(time, hold ? SystemClock.uptimeMillis() : time + 35,
                                            MotionEvent.ACTION_UP, x, y, 0);
                                    hindi.dispatchTouchEvent(up);
                                    up.recycle();
                                    String label = ayah.id + " neutral " + tokens.group() + " at " + width
                                            + " expanded=" + expanded + " hold=" + hold;
                                    assertEquals(label + " has no callback of either origin", before, selection.totalCallbacks);
                                    assertSame(label + " preserves selection", beforeWord, privateField(linked, "selectedWord"));
                                    assertEquals(label + " preserves painted selection", beforePaint, selectedHindiCharacters(linked));
                                    assertEquals(label + " preserves Arabic underline start", beforeArabicStart, privateField(arabic, "linkedStart"));
                                    assertEquals(label + " preserves Arabic underline end", beforeArabicEnd, privateField(arabic, "linkedEnd"));
                                    assertEquals(label + " cannot show details", false, detailsVisible(linked));
                                    checks++;
                                }
                            }
                        }
                    }
                    linked.clearSelection();
                }
            }
        }
        assertTrue(scope + " retains deliberate neutral content", reviewedAyahs > 0 && checks > 0);
        System.out.printf("%s neutral words and punctuation: %d tap/hold checks at both widths and layouts, %d ayah/width combinations%n",
                scope, checks, reviewedAyahs);
    }

    @Test public void revisedParaThreeAndFourPhrases() throws Exception {
        verifyLiteralPhrases(List.of(
            o(2,253,36,p("उनमें आपस में मतभेद हो गया")),
            o(2,280,8,p("और उसका क़र्ज़ माफ़ कर देना", "और"),p("और उसका क़र्ज़ माफ़ कर देना", "देना")),
            o(2,280,9,p("उसका क़र्ज़ माफ़ कर देना")),
            o(3,3,9,p("और उसी ने"),p("उतारी थीं")),
            o(3,140,20,p("गवाह चुने","गवाह"))
        ));
    }

    @Test public void paraThreeAndFourCloseClearsBothScriptsAndAllowsReselection() throws Exception {
        Context context = contextWithAssets();
        EasyHindiStore store = new EasyHindiStore(context);
        int[][] refs = {{3,13},{3,101},{3,143},{4,23}};
        String[] anchors = {"बेशक इसमें देखने", "तो उसे सचमुच", "मौत से तुम्हारा", "उन बीवियों के साथ"};
        String[] fragments = {"में", "उसे", "मौत", "बीवियों"};
        for (int width : new int[] {360, 510}) for (int index = 0; index < refs.length; index++) {
            int[] ref = refs[index];
            Ayah ayah = ayah(ref[0], ref[1]);
            List<ContentStore.Word> words = words(ayah);
            QuranText arabic = reader(ayah, words, (word, owner) -> {}, width);
            LinkedAyahTranslation linked = LinkedAyahTranslation.create(context, arabic, words,
                store.clauses(ref[0], ref[1]), List.of(), new Appearance(), false,
                (owner, word, fromArabic, hold) -> owner.select(word, fromArabic, hold),
                selection -> fail("Unexpected details"));
            ArrayList<android.view.View> buttons = new ArrayList<>();
            TextView hindi = (TextView)privateField(linked, "translation");
            String initial = hindi.getText().toString();
            for (boolean hold : new boolean[]{false, true}) {
                touchHindiFragment(hindi, anchors[index], fragments[index], hold, width);
                assertTrue(linked.hasSelection());
                assertFalse(selectedHindi(linked).isEmpty());
                buttons.clear();
                linked.findViewsWithText(buttons, "Clear word highlight", android.view.View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION);
                assertEquals(1, buttons.size());
                assertTrue(buttons.get(0).performClick());
                assertFalse(linked.hasSelection());
                assertTrue(selectedHindi(linked).isEmpty());
                assertNull(linked.detailsSelection());
                assertEquals(-1, privateField(arabic, "linkedStart"));
                assertEquals(-1, privateField(arabic, "clauseStart"));
                assertEquals(android.view.View.GONE, ((android.view.View)privateField(linked, "explanation")).getVisibility());
                assertEquals(initial, hindi.getText().toString());
            }
        }
    }
}

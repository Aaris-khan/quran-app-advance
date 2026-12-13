package com.aaris.quran;

import android.content.Context;
import android.graphics.RectF;
import android.os.SystemClock;
import android.text.Layout;
import android.view.MotionEvent;
import android.view.View;
import android.widget.ScrollView;
import android.widget.TextView;
import org.json.JSONArray;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.util.ReflectionHelpers;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.Assume;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35, manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class HadithHindiTapTest {
    private static void measure(TextView view, int width) {
        view.setLayoutParams(new android.widget.LinearLayout.LayoutParams(width, -2));
        view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        view.layout(0, 0, width, view.getMeasuredHeight());
    }

    private static void tap(TextView view, HadithHindi.Span part) {
        Layout layout = view.getLayout();
        int line = layout.getLineForOffset(part.start);
        RectF bounds = new RectF();
        assertTrue(new RoundedTextHighlight(view.getContext()).boundsForLine(layout, part.start,
                Math.min(part.end, layout.getLineVisibleEnd(line)), line, bounds));
        touchCenter(view, bounds);
    }

    private static void touchCenter(TextView view, RectF bounds) {
        long time = SystemClock.uptimeMillis();
        for (int action : new int[]{MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP}) {
            MotionEvent event = MotionEvent.obtain(time, time + action * 20L, action,
                    bounds.centerX() + view.getTotalPaddingLeft(),
                    bounds.centerY() + view.getTotalPaddingTop(), 0);
            view.dispatchTouchEvent(event);
            event.recycle();
        }
    }

    @Test public void wrappedRtlRepeatedWordSplitHindiAndReverse() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        String ar = "سَمِعْتُ عُمَرَ سَمِعْتُ";
        String hash = HadithHindi.digest(ar.getBytes(StandardCharsets.UTF_8));
        String row = new JSONArray().put(1).put(hash)
                .put(new JSONArray().put("मैंने").put(1))
                .put(new JSONArray().put(" उमर को").put(2))
                .put(new JSONArray().put(" सुना।").put(1))
                .put(new JSONArray().put(" फिर सुना।").put(3)).toString();
        HadithHindi data = new HadithHindi(HadithHindi.PREFIX + "1", ar, row);
        for (int width : new int[]{145, 530}) {
            VoiceArabicText source = new VoiceArabicText(context, ar);
            source.setTextSize(28);
            source.setTextIsSelectable(true);
            TextView footer = new TextView(context);
            LinkedHadithHindi linked = new LinkedHadithHindi(data, source, footer,
                    new ScrollView(context), new Appearance(), false);
            measure(source, width);
            measure(linked.hindi, width);
            tap(source, data.source.get(0));
            assertTrue(footer.getText().toString(), footer.getText().toString().contains("मैंने सुना"));
            tap(source, data.source.get(2));
            assertTrue(footer.getText().toString(), footer.getText().toString().contains("फिर सुना"));
            tap(linked.hindi, data.translation.get(2));
            assertTrue(footer.getText().toString().contains("मैंने सुना"));
            assertFalse(footer.getText().toString().contains("फिर"));
            tap(linked.hindi, data.translation.get(1));
            assertTrue(footer.getText().toString(), footer.getText().toString().contains("عُمَرَ"));
            assertEquals(ar, source.getText().toString());
            tap(linked.hindi, data.translation.get(1));
            assertEquals(View.GONE, footer.getVisibility());
            tap(linked.hindi, data.translation.get(1));
            assertEquals(View.VISIBLE, footer.getVisibility());
            assertTrue(footer.getText().toString().contains("عُمَرَ"));
        }
    }

    // Derive the expected selection directly from the pack IDs, independently of paired()
    // and hindiGroup(). Shared phrases select all their IDs, split phrases all their pieces.
    private static void checkSelection(String where, HadithHindi row, VoiceArabicText source,
                                       LinkedHadithHindi reader, HadithHindi.Span part, boolean arabic) {
        assertSame(where, part, ReflectionHelpers.getField(reader, "selected"));
        int[] bounds = new int[part.words.length * 2];
        for (int i = 0; i < part.words.length; i++) {
            HadithHindi.Span word = row.source.get(part.words[i] - 1);
            bounds[2 * i] = word.start;
            bounds[2 * i + 1] = word.end;
        }
        assertArrayEquals(where, bounds, ReflectionHelpers.getField(source, "translationRanges"));
        List<HadithHindi.Span> expected = new ArrayList<>();
        for (HadithHindi.Span piece : row.translation) {
            if (arabic ? Arrays.binarySearch(piece.words, part.words[0]) >= 0
                    : Arrays.equals(piece.words, part.words)) expected.add(piece);
        }
        assertEquals(where, expected, ReflectionHelpers.getField(reader, "active"));
    }

    private static int checkWords(int number, HadithHindi row, VoiceArabicText source,
                                  LinkedHadithHindi reader, TextView view, boolean allTaps) {
        List<HadithHindi.Span> parts = view == source ? row.source : row.translation;
        Layout layout = view.getLayout();
        RoundedTextHighlight marker = new RoundedTextHighlight(view.getContext());
        RectF rect = new RectF();
        String text = view.getText().toString();
        int checked = 0;
        for (HadithHindi.Span part : parts) {
            // Use the middle of each actual word, including every wrapped Hindi continuation.
            for (int start = part.start; start < part.end;) {
                if (Character.isWhitespace(text.charAt(start))) { start++; continue; }
                int line = layout.getLineForOffset(start);
                int end = start + 1;
                while (end < part.end && end < layout.getLineEnd(line)
                        && !Character.isWhitespace(text.charAt(end))) end++;
                String where = number + " at " + start + " " + text.substring(start, end);
                assertTrue(where, marker.boundsForLine(layout, start, end, line, rect));
                assertSame(where, part, reader.hit(view, parts, rect.centerX() + view.getTotalPaddingLeft(),
                        rect.centerY() + view.getTotalPaddingTop()));
                if (allTaps) {
                    touchCenter(view, rect);
                    checkSelection(where, row, source, reader, part, view == source);
                }
                checked++;
                start = end;
            }
        }
        assertNull(reader.hit(view, parts, -1, 1));
        assertNull(reader.hit(view, parts, 1, -1));
        return checked;
    }

    private static void checkTap(HadithHindi row, VoiceArabicText source, LinkedHadithHindi reader,
                                 TextView footer, int position, String expected) {
        HadithHindi.Span word = row.source.get(position - 1);
        tap(source, word);
        assertArrayEquals(new int[]{word.start, word.end}, ReflectionHelpers.getField(source, "translationRanges"));
        assertTrue(footer.getText().toString(), footer.getText().toString().contains(expected));
        assertEquals(row.paired(word, true), ReflectionHelpers.getField(reader, "active"));
        for (HadithHindi.Span piece : row.paired(word, true)) {
            // Reverse taps must redraw the exact occurrence, even with identical words elsewhere.
            tap(source, row.source.get(0));
            tap(reader.hindi, piece);
            int[] offsets = new int[piece.words.length * 2];
            for (int i = 0; i < piece.words.length; i++) {
                HadithHindi.Span part = row.source.get(piece.words[i] - 1);
                offsets[2 * i] = part.start;
                offsets[2 * i + 1] = part.end;
            }
            assertEquals(row.hindiGroup(piece), ReflectionHelpers.getField(reader, "active"));
            assertArrayEquals(offsets, ReflectionHelpers.getField(source, "translationRanges"));
            assertTrue(footer.getText().toString().contains(word.read(row.arabic)));
            assertTrue(footer.getText().toString(), footer.getText().toString().contains(expected));
        }
    }

    private static void checkBukhari3001To3999(int n, HadithHindi row, VoiceArabicText source,
                                               LinkedHadithHindi reader, TextView footer) {
        switch (n) {
            case 3001 -> {
                checkTap(row, source, reader, footer, 48, "जहन्नम");
                checkTap(row, source, reader, footer, 51, "जहन्नम");
            }
            case 3004 -> {
                checkTap(row, source, reader, footer, 37, "तीस");
                checkTap(row, source, reader, footer, 58, "साठ");
            }
            case 3034 -> {
                for (int index : new int[]{34, 37, 42})
                    checkTap(row, source, reader, footer, index, "किसने");
            }
            case 3062 -> checkTap(row, source, reader, footer, 2, "बयान करने वाले का नाम");
            case 3113, 3114 -> {
                checkTap(row, source, reader, footer, n == 3113 ? 819 : 423, "क़बूल कर");
                checkTap(row, source, reader, footer, n == 3113 ? 835 : 447, "क़बूल कर");
            }
            case 3162 -> {
                checkTap(row, source, reader, footer, 38, "बढ़कर चुनना");
                checkTap(row, source, reader, footer, 52, "बढ़कर चुनना");
            }
            case 3165 -> {
                for (int index : new int[]{41, 59})
                    checkTap(row, source, reader, footer, index, "ज़रूर रोज़ा रखूँगा");
            }
            case 3200 -> {
                checkTap(row, source, reader, footer, 88, "एक क़ीरात");
                checkTap(row, source, reader, footer, 102, "दो क़ीरात");
                checkTap(row, source, reader, footer, 115, "दो क़ीरात");
            }
            case 3217 -> {
                checkTap(row, source, reader, footer, 22, "उन्होंने कहा");
            }
            case 3233 -> {
                checkTap(row, source, reader, footer, 7, "कुलैब ने");
            }
            case 3311 -> checkTap(row, source, reader, footer, 79, "पंद्रह");
            case 3312 -> checkTap(row, source, reader, footer, 19, "चौदह");
            case 3313 -> {
                for (int index : new int[]{215, 226, 237, 248})
                    checkTap(row, source, reader, footer, index, "दस लोगों को");
            }
            case 3328 -> {
                checkTap(row, source, reader, footer, 231, "सादान");
                checkTap(row, source, reader, footer, 236, "मुजाहिद ने");
            }
            case 3346 -> checkTap(row, source, reader, footer, 33, "मेरे पिता के");
            case 3376 -> {
                for (int index : new int[]{51, 76, 103}) {
                    checkTap(row, source, reader, footer, index, "हाँ");
                    checkTap(row, source, reader, footer, index + 1, "जीत मिलेगी");
                }
            }
            case 3420 -> checkTap(row, source, reader, footer, 232, "अस्सी");
            case 3424 -> {
                checkTap(row, source, reader, footer, 408, "छियासी");
                checkTap(row, source, reader, footer, 409, "छियासी");
                checkTap(row, source, reader, footer, 410, "हज़ार");
                checkTap(row, source, reader, footer, 886, "ख़लीफ़ा");
            }
            case 3429 -> {
                checkTap(row, source, reader, footer, 85, "चौंतीस");
                checkTap(row, source, reader, footer, 88, "तैंतीस");
                checkTap(row, source, reader, footer, 91, "तैंतीस");
            }
            case 3435 -> checkTap(row, source, reader, footer, 71, "दी गई मदद");
            case 3511 -> checkTap(row, source, reader, footer, 10, "व्यक्ति का नाम");
            case 3583 -> checkTap(row, source, reader, footer, 309, "चालीस");
            case 3598 -> {
                for (int index : new int[]{140, 193, 246, 296, 346, 395, 466})
                    checkTap(row, source, reader, footer, index, "हाँ");
                for (int index : new int[]{609, 618, 627, 635})
                    checkTap(row, source, reader, footer, index, "दस");
                checkTap(row, source, reader, footer, 644, "पाँच");
            }
            case 3616 -> {
                for (int index : new int[]{1384, 1390})
                    checkTap(row, source, reader, footer, index, "ईंटें");
                checkTap(row, source, reader, footer, 1437, "शेर");
            }
            case 3681, 3682 -> {
                checkTap(row, source, reader, footer, n == 3681 ? 79 : 36, "सुन रहे हैं");
                checkTap(row, source, reader, footer, n == 3681 ? 86 : 51, "पता चल गया है");
            }
            case 3746 -> {
                for (int index : new int[]{47, 51})
                    checkTap(row, source, reader, footer, index, "नौ");
                checkTap(row, source, reader, footer, 52, "बहनें");
            }
            case 3747 -> {
                checkTap(row, source, reader, footer, 35, "छह");
                checkTap(row, source, reader, footer, 36, "बेटियाँ");
            }
            case 3781 -> checkTap(row, source, reader, footer, 42, "क़ुरआन पढ़ने वाले लोग");
            case 3804 -> {
                for (int index : new int[]{29, 38, 47})
                    checkTap(row, source, reader, footer, index, "मैं");
            }
            case 3826 -> {
                for (int index : new int[]{699, 1005, 1020})
                    checkTap(row, source, reader, footer, index, "आँसू");
                checkTap(row, source, reader, footer, 1569, "अल्लाह की");
            }
            case 3936 -> {
                checkTap(row, source, reader, footer, 25, "सात");
                checkTap(row, source, reader, footer, 32, "नौ");
                checkTap(row, source, reader, footer, 65, "सात");
                checkTap(row, source, reader, footer, 72, "नौ");
            }
            case 3942 -> {
                checkTap(row, source, reader, footer, 42, "अपनी हथेली");
                checkTap(row, source, reader, footer, 45, "अपनी सवारी");
            }
            case 3944 -> {
                checkTap(row, source, reader, footer, 329, "कदा");
                checkTap(row, source, reader, footer, 337, "कुदा");
            }
            case 3963 -> {
                checkTap(row, source, reader, footer, 40, "लोगों का");
                checkTap(row, source, reader, footer, 42, "लोगों का");
                checkTap(row, source, reader, footer, 144, "छह");
                checkTap(row, source, reader, footer, 146, "सात");
            }
            case 3978 -> {
                checkTap(row, source, reader, footer, 103, "कौन");
                checkTap(row, source, reader, footer, 119, "कौन");
                checkTap(row, source, reader, footer, 187, "पहली");
                checkTap(row, source, reader, footer, 370, "पहली");
            }
            case 3992 -> {
                checkTap(row, source, reader, footer, 142, "क्या नहीं");
                checkTap(row, source, reader, footer, 143, "तुम राज़ी हो");
                checkTap(row, source, reader, footer, 61, "अपनी दाईं");
                checkTap(row, source, reader, footer, 77, "अपनी बाईं");
                checkTap(row, source, reader, footer, 72, "हम");
                checkTap(row, source, reader, footer, 88, "हम");
            }
            case 3997 -> {
                checkTap(row, source, reader, footer, 48, "शहद का");
                checkTap(row, source, reader, footer, 51, "जौ का");
            }
            case 3998 -> {
                checkTap(row, source, reader, footer, 44, "जौ");
                checkTap(row, source, reader, footer, 48, "और शहद");
            }
            case 3999 -> {
                checkTap(row, source, reader, footer, 101, "उमर");
            }
        }
    }

    private static void checkBukhari4001To4999(int n, HadithHindi row, VoiceArabicText source,
                                               LinkedHadithHindi reader, TextView footer) {
        switch (n) {
            case 4001 -> {
                checkTap(row, source, reader, footer, 21, "बिन जबल");
                checkTap(row, source, reader, footer, 46, "शुबा");
            }
            case 4009 -> {
                checkTap(row, source, reader, footer, 109, "संदेश लेकर");
                checkTap(row, source, reader, footer, 110, "पैग़ाम");
            }
            case 4020 -> {
                checkTap(row, source, reader, footer, 23, "भिगो");
                checkTap(row, source, reader, footer, 75, "हमें बताइए");
            }
            case 4021 -> checkTap(row, source, reader, footer, 53, "और बुलाएँ");
            case 4022 -> checkTap(row, source, reader, footer, 54, "बताया गया");
            case 4153 -> checkTap(row, source, reader, footer, 147, "पाँच नमाज़ों");
            case 4280 -> {
                checkTap(row, source, reader, footer, 92, "अबू");
                checkTap(row, source, reader, footer, 93, "सईद से");
            }
            case 4286 -> checkTap(row, source, reader, footer, 76, "गिनती");
            case 4287 -> checkTap(row, source, reader, footer, 28, "अत-तौबा");
            case 4381 -> checkTap(row, source, reader, footer, 648, "बेगुनाही");
            case 4406 -> {
                checkTap(row, source, reader, footer, 52, "तो नहीं");
                checkTap(row, source, reader, footer, 68, "अबू");
                checkTap(row, source, reader, footer, 69, "ज़िनाद");
                checkTap(row, source, reader, footer, 70, "जिनसे यह बात मिली");
            }
            case 4419 -> checkTap(row, source, reader, footer, 53, "नहीं");
            case 4421 -> {
                checkTap(row, source, reader, footer, 41, "नहीं");
                checkTap(row, source, reader, footer, 88, "नहीं");
            }
            case 4522 -> checkTap(row, source, reader, footer, 88, "जिनसे यह बात मिली");
            case 4543 -> checkTap(row, source, reader, footer, 90, "दिशा");
            case 4572 -> checkTap(row, source, reader, footer, 59, "संदेश");
            case 4723 -> checkTap(row, source, reader, footer, 42, "मना किया");
            case 4738 -> checkTap(row, source, reader, footer, 24, "उम्र");
            case 4768 -> checkTap(row, source, reader, footer, 35, "मौसी");
            case 4851 -> checkTap(row, source, reader, footer, 16, "तलाक़");
            case 4881 -> {
                checkTap(row, source, reader, footer, 69, "और बारह");
                checkTap(row, source, reader, footer, 70, "और बारह");
            }
            case 4898 -> {
                checkTap(row, source, reader, footer, 151, "और अब्दुल्लाह");
                checkTap(row, source, reader, footer, 152, "और अब्दुल्लाह");
            }
            case 4899 -> {
                checkTap(row, source, reader, footer, 39, "तौबा");
                checkTap(row, source, reader, footer, 49, "तौबा");
                checkTap(row, source, reader, footer, 59, "तौबा");
            }
            case 4943 -> {
                checkTap(row, source, reader, footer, 55, "और अल्लाहु अकबर");
                checkTap(row, source, reader, footer, 56, "और अल्लाहु अकबर");
            }
            case 4952 -> checkTap(row, source, reader, footer, 33, "क़र्ज़");
            case 4953 -> {
                checkTap(row, source, reader, footer, 92, "बेटी");
                checkTap(row, source, reader, footer, 93, "भाई");
            }
            case 4963 -> {
                checkTap(row, source, reader, footer, 66, "या");
                checkTap(row, source, reader, footer, 67, "तोहफ़ा");
            }
        }
    }

    @Test public void installedCorpusHitTargets() throws Exception {
        String fixture = System.getProperty("aaris.hadithFixture");
        Assume.assumeNotNull(fixture);
        Context context = RuntimeEnvironment.getApplication();
        boolean allTaps = Boolean.getBoolean("aaris.hadithAllTaps");
        // Allow exhaustive touch tests to run in independent JVMs on memory-limited hosts.
        int shards = Integer.getInteger("aaris.hadithShardCount", 1);
        int shard = Integer.getInteger("aaris.hadithShard", 0);
        assertTrue(shards > 0 && shard >= 0 && shard < shards);
        int first = Integer.getInteger("aaris.hadithFirst", 1);
        int last = Integer.getInteger("aaris.hadithLast", Integer.MAX_VALUE);
        assertTrue(first > 0 && last >= first);
        int readings = 0, ar = 0, hi = 0;
        try (var input = Files.newBufferedReader(Path.of(fixture))) {
            for (String line; (line = input.readLine()) != null;) {
                int tab = line.indexOf('\t');
                int n = new JSONArray(line.substring(tab + 1)).getInt(0);
                if (n < first || n > last || n % shards != shard) continue;
                readings++;
                HadithHindi row = new HadithHindi(HadithHindi.PREFIX + n,
                        line.substring(0, tab), line.substring(tab + 1));
                VoiceArabicText source = new VoiceArabicText(context, row.arabic);
                source.setTextSize(28);
                source.setTextIsSelectable(true);
                TextView footer = new TextView(context);
                LinkedHadithHindi reader = new LinkedHadithHindi(row, source, footer,
                        new ScrollView(context), new Appearance(), false);
                int[] widths = {260, 340, 480};
                int firstWidth = n % widths.length;
                boolean allWidths = n >= 2001;
                int layouts = allWidths ? widths.length : 1;
                for (int i = 0; i < layouts; i++) {
                    int width = widths[(firstWidth + i) % widths.length];
                    measure(source, width);
                    measure(reader.hindi, width);
                    ar += checkWords(n, row, source, reader, source, allTaps);
                    hi += checkWords(n, row, source, reader, reader.hindi, allTaps);
                    if (n >= 3001 && n <= 3999) checkBukhari3001To3999(n, row, source, reader, footer);
                    if (n == 4000) {
                        for (int pos : new int[]{125, 126, 127})
                            checkTap(row, source, reader, footer, pos, "बात मान ली");
                        checkTap(row, source, reader, footer, 52, "तो उन्हें दावत दो");
                        checkTap(row, source, reader, footer, 53, "इस बात की");
                        checkTap(row, source, reader, footer, 93, "ज़कात");
                        for (int pos : new int[]{69, 86, 104})
                            checkTap(row, source, reader, footer, pos, "इस बात में");
                    }
                    if (n >= 4001 && n <= 4999) checkBukhari4001To4999(n, row, source, reader, footer);
                    if (n == 5000) checkTap(row, source, reader, footer, 52, "ढूँढ़ना");
                    if (n >= 5000 && n <= 6000) checkReviewedTaps(n, row, source, reader, footer);
                    if (n >= 6001) checkFinalVolume(n, row, source, reader, footer);
                }
                if (n == 1) checkTap(row, source, reader, footer, 49, "इरादा");
                if (n == 358) checkTap(row, source, reader, footer, 168, "सिवा");
                if (n == 1000) checkTap(row, source, reader, footer, 42, "नहीं");
                if (n == 1013) checkTap(row, source, reader, footer, 33, "नहीं");
                if (n == 1014) checkTap(row, source, reader, footer, 35, "नहीं");
                if (n == 1017) checkTap(row, source, reader, footer, 37, "नहीं");
                if (n == 1001) checkTap(row, source, reader, footer, 24, "सूरज को");
                if (n == 1002) checkTap(row, source, reader, footer, 52, "ग्रहण लगता");
                if (n == 1018) {
                    checkTap(row, source, reader, footer, 27, "उन्नीस दिन");
                    checkTap(row, source, reader, footer, 34, "उन्नीस दिन");
                }
                if (n == 1102) checkTap(row, source, reader, footer, 45, "और इशा");
                if (n == 1483) {
                    checkTap(row, source, reader, footer, 63, "ज़ुबैर को");
                    checkTap(row, source, reader, footer, 73, "ज़ुबैर के पास");
                }
                if (n == 1607) {
                    for (int index : new int[]{34, 42, 50}) {
                        checkTap(row, source, reader, footer, index, "हरज");
                        checkTap(row, source, reader, footer, index - 1, "नहीं");
                    }
                }
                if (n == 2000) {
                    checkTap(row, source, reader, footer, 51, "छू लेने");
                    checkTap(row, source, reader, footer, 52, "छू लेने");
                }
                // Repeated identical words must move the painted range, even if the
                // footer has the same text. Check every occurrence in both directions.
                if (n == 2127 || n == 2150 || n == 2467 || n == 2529 || n == 2562) {
                    int[] positions = n == 2127 ? new int[]{35, 59, 86}
                            : n == 2150 ? new int[]{55, 82}
                            : n == 2467 ? new int[]{19, 1229, 1231, 1238, 1258}
                            : n == 2529 ? new int[]{1425, 1527, 1822, 1851}
                            : new int[]{58, 75};
                    for (int pos : positions) {
                        HadithHindi.Span word = row.source.get(pos - 1);
                        List<HadithHindi.Span> pair = row.paired(word, true);
                        tap(source, word);
                        assertEquals(pair, ReflectionHelpers.getField(reader, "active"));
                        tap(reader.hindi, pair.get(0));
                        int[] ranges = ReflectionHelpers.getField(source, "translationRanges");
                        assertArrayEquals(new int[]{word.start, word.end}, ranges);
                    }
                }
                if (n == 2002) checkTap(row, source, reader, footer, 32, "छूते");
                if (n == 2178) {
                    checkTap(row, source, reader, footer, 48, "नहीं");
                    checkTap(row, source, reader, footer, 53, "न होती");
                }
                if (n == 2373 || n == 2376) {
                    checkTap(row, source, reader, footer, 61, "रसूल");
                    checkTap(row, source, reader, footer, 62, "अल्लाह के");
                }
                if (n == 2443) checkTap(row, source, reader, footer, 109, "मेरे घर");
                if (n == 2875) checkTap(row, source, reader, footer, 23, "की ओर");
                if (n == 2605) checkTap(row, source, reader, footer, 2, "सुनाने वाले का नाम");
                if (n == 2643) checkTap(row, source, reader, footer, 13, "उबय्य");
                if (n == 2934) {
                    checkTap(row, source, reader, footer, 71, "रहमत भेजे");
                    checkTap(row, source, reader, footer, 74, "और सलामती दे");
                }
                if (n == 2968) {
                    for (int pos : new int[]{95, 131, 165, 201, 237, 274, 330}) {
                        checkTap(row, source, reader, footer, pos, "जिब्रील");
                    }
                }
                if (n == 2982) {
                    for (int pos : new int[]{61, 64, 67, 70, 73}) {
                        checkTap(row, source, reader, footer, pos, "मैंने नमाज़ पढ़ी");
                        checkTap(row, source, reader, footer, pos + 1, "उनके साथ");
                    }
                }
                if (n == 2999) {
                    checkTap(row, source, reader, footer, 71, "मुझे चादर ओढ़ा दो");
                    checkTap(row, source, reader, footer, 72, "मुझे चादर ओढ़ा दो");
                }
                if (n == 3000) {
                    for (int pos : new int[]{44, 57, 68})
                        checkTap(row, source, reader, footer, pos, "मैंने देखा");
                    checkTap(row, source, reader, footer, 69, "दरबान फ़रिश्ते");
                    checkTap(row, source, reader, footer, 72, "और दज्जाल को");
                    checkTap(row, source, reader, footer, 98, "दज्जाल");
                }
                if (n == 2844) {
                    for (int position : new int[]{52, 69, 84, 101}) {
                        checkTap(row, source, reader, footer, position, "मेरी मदद कीजिए");
                    }
                }
                switch (n) {
                    case 5000 -> {
                        checkTap(row, source, reader, footer, 40, "शोरबे");
                        checkTap(row, source, reader, footer, 53, "लौकी");
                        checkTap(row, source, reader, footer, 65, "लौकी");
                    }
                    case 5002 -> {
                        checkTap(row, source, reader, footer, 22, "मैंने देखा");
                        checkTap(row, source, reader, footer, 42, "नहीं");
                    }
                    case 5007 -> {
                        for (int index : new int[]{26, 38, 50, 62})
                            checkTap(row, source, reader, footer, index, "क़ुरआन");
                    }
                    case 5094 -> {
                        for (int index : new int[]{114, 116})
                            checkTap(row, source, reader, footer, index, "कहाँ हैं");
                    }
                    case 5100 -> checkTap(row, source, reader, footer, 27, "गधों का");
                    case 5124 -> {
                        for (int index : new int[]{185, 188})
                            checkTap(row, source, reader, footer, index, "मैंने बात पहुँचा दी");
                    }
                    case 5200 -> {
                        checkTap(row, source, reader, footer, 23, "दो");
                        checkTap(row, source, reader, footer, 35, "तीन बार");
                    }
                    case 5227 -> {
                        checkTap(row, source, reader, footer, 39, "दो तिहाई");
                        checkTap(row, source, reader, footer, 54, "एक तिहाई");
                    }
                    case 5252 -> {
                        for (int index : new int[]{31, 37, 43, 56}) {
                            checkTap(row, source, reader, footer, index, "उसे पिलाओ");
                            checkTap(row, source, reader, footer, index + 1, "शहद");
                        }
                    }
                    case 5288 -> checkTap(row, source, reader, footer, 260, "भागने के लिए");
                    case 5300 -> checkTap(row, source, reader, footer, 32, "शिफ़ा");
                    case 5360 -> {
                        checkTap(row, source, reader, footer, 221, "तीन");
                        checkTap(row, source, reader, footer, 289, "रात");
                        checkTap(row, source, reader, footer, 293, "तीन");
                    }
                    case 5379 -> {
                        for (int index : new int[]{63, 73, 83}) {
                            checkTap(row, source, reader, footer, index, "मैंने पूछा");
                            checkTap(row, source, reader, footer, index + 4, "चोरी की हो");
                        }
                    }
                    case 5400 -> checkTap(row, source, reader, footer, 26, "लाल");
                    case 5422 -> {
                        checkTap(row, source, reader, footer, 95, "इन्होंने पहन ली");
                        checkTap(row, source, reader, footer, 102, "तुमने पहन ली");
                    }
                    case 5460 -> {
                        for (int index : new int[]{35, 37, 38, 42})
                            checkTap(row, source, reader, footer, index, "लब्बैक");
                    }
                    case 5500 -> checkTap(row, source, reader, footer, 59, "नहीं");
                    case 5514 -> {
                        for (int index : new int[]{42, 48, 54})
                            checkTap(row, source, reader, footer, index, "तुम्हारी माँ");
                        checkTap(row, source, reader, footer, 60, "तुम्हारे पिता");
                    }
                    case 5538 -> {
                        checkTap(row, source, reader, footer, 60, "रहम करता");
                        checkTap(row, source, reader, footer, 62, "रहम किया जाता");
                    }
                    case 5600 -> checkTap(row, source, reader, footer, 44, "कमर");
                    case 5605 -> checkTap(row, source, reader, footer, 42, "दिन से");
                    case 5612 -> checkTap(row, source, reader, footer, 41, "रातों से");
                    case 5651 -> {
                        for (int pos : new int[]{33, 38}) {
                            checkTap(row, source, reader, footer, pos, "मत");
                            checkTap(row, source, reader, footer, pos + 1, "ग़ुस्सा करो");
                        }
                    }
                    case 5756 -> {
                        for (int pos : new int[]{43, 48})
                            checkTap(row, source, reader, footer, pos, "तुम पर रहम करे");
                        checkTap(row, source, reader, footer, 51, "तुम्हें सही राह दिखाए");
                    }
                    case 5782 -> {
                        for (int pos : new int[]{120, 130, 172})
                            checkTap(row, source, reader, footer, pos, "बैठ जाओ");
                        checkTap(row, source, reader, footer, 144, "खड़े हो जाओ");
                    }
                    case 5836 -> {
                        checkTap(row, source, reader, footer, 65, "और तेरे नबी पर");
                        checkTap(row, source, reader, footer, 79, "और तेरे रसूल पर");
                        checkTap(row, source, reader, footer, 84, "और तेरे नबी पर");
                    }
                    case 5841 -> {
                        for (int pos : new int[]{101, 104, 107, 110, 113, 115, 117, 119, 121, 124})
                            checkTap(row, source, reader, footer, pos, "नूर");
                    }
                    case 5843 -> {
                        for (int pos : new int[]{77, 78, 80, 81, 83, 84})
                            checkTap(row, source, reader, footer, pos, "तैंतीस");
                        checkTap(row, source, reader, footer, 99, "चौंतीस");
                        checkTap(row, source, reader, footer, 100, "चौंतीस");
                    }
                    case 5900 -> {
                        checkTap(row, source, reader, footer, 55, "मेरा दिल");
                        checkTap(row, source, reader, footer, 60, "मेरे दिल को");
                    }
                    case 5080 -> checkTap(row, source, reader, footer, 2, "सदक़ा ने");
                    case 5255 -> checkTap(row, source, reader, footer, 80, "साम का मतलब मौत है");
                    case 5633 -> checkTap(row, source, reader, footer, 20, "तरीक़ा");
                    case 5914 -> checkTap(row, source, reader, footer, 34, "आख़िरी");
                    case 5924 -> {
                        for (int pos : new int[]{48, 57, 61})
                            checkTap(row, source, reader, footer, pos, "सौ");
                    }
                    case 5956 -> checkTap(row, source, reader, footer, 35, "पेट");
                    case 5957 -> checkTap(row, source, reader, footer, 38, "आँख");
                    case 5959 -> checkTap(row, source, reader, footer, 43, "उसका मुँह");
                    case 5971 -> {
                        for (int pos : new int[]{259, 268, 275})
                            checkTap(row, source, reader, footer, pos, "जी भर जाता");
                        for (int pos : new int[]{323, 328})
                            checkTap(row, source, reader, footer, pos, "पियो");
                    }
                    case 5994 -> {
                        checkTap(row, source, reader, footer, 49, "अपने पड़ोसी को");
                        checkTap(row, source, reader, footer, 57, "अपने मेहमान की");
                    }
                    case 5997 -> {
                        checkTap(row, source, reader, footer, 38, "ख़ुशी");
                        checkTap(row, source, reader, footer, 53, "नाराज़गी");
                    }
                    case 6000 -> checkTap(row, source, reader, footer, 109, "तेरे डर ने");
                }
            }
        }
        int total = 0;
        for (HadithHindiPack.Volume volume : HadithHindiPack.VOLUMES) {
            for (int n = volume.first; n < volume.first + volume.count; n++)
                if (n >= first && n <= last && n % shards == shard) total++;
        }
        assertTrue(total > 0);
        assertEquals(total, readings);
        if (allTaps) System.out.printf("Verified %d complete touch selections%n", ar + hi);
        System.out.printf("Checked %d Arabic and %d Hindi word centers in %d readings%n", ar, hi, readings);
    }

    private static void checkReviewedTaps(int n, HadithHindi row, VoiceArabicText source,
                                          LinkedHadithHindi reader, TextView footer) {
        switch (n) {
            case 5108 -> checkTap(row, source, reader, footer, 41, "तुम ख़रीद लोगे");
            case 5240 -> checkTap(row, source, reader, footer, 42, "अगर न");
            case 5347 -> {
                checkTap(row, source, reader, footer, 43, "जिसमें");
                checkTap(row, source, reader, footer, 44, "जिसमें");
            }
            case 5873 -> {
                checkTap(row, source, reader, footer, 16, "अगर न");
                checkTap(row, source, reader, footer, 51, "अगर न");
            }
            case 5950 -> checkTap(row, source, reader, footer, 21, "अगर न");
            case 5180 -> checkTap(row, source, reader, footer, 44, "और पिया करते");
            case 5253 -> checkTap(row, source, reader, footer, 49, "आपने लोगों को भेजा");
            case 5293 -> {
                checkTap(row, source, reader, footer, 49, "जिसे भेजता था");
                checkTap(row, source, reader, footer, 51, "पर");
                checkTap(row, source, reader, footer, 76, "ज़रूर");
            }
            case 5565 -> checkTap(row, source, reader, footer, 75, "क्या आपने नहीं");
            case 5570 -> {
                checkTap(row, source, reader, footer, 50, "क्या आपने नहीं");
                checkTap(row, source, reader, footer, 55, "क्या तुमने नहीं");
            }
            case 5618 -> checkTap(row, source, reader, footer, 32, "वलीमा यानी");
            case 5786, 5922 -> {
                checkTap(row, source, reader, footer, 57, "क्या आपने नहीं");
                if (n == 5922) checkTap(row, source, reader, footer, 62, "क्या तुमने नहीं");
            }
            case 5806 -> checkTap(row, source, reader, footer, 65, "क्या नहीं हैं");
            case 5830, 5890 -> checkTap(row, source, reader, footer, 7, "अपने पिता");
            case 5907 -> checkTap(row, source, reader, footer, 45, "वलीमा यानी");
            case 5916 -> {
                checkTap(row, source, reader, footer, 60, "क्या आपने नहीं");
                checkTap(row, source, reader, footer, 65, "क्या तुमने नहीं");
            }
            case 5931 -> {
                checkTap(row, source, reader, footer, 27, "ज़रूर");
                checkTap(row, source, reader, footer, 30, "ज़रूर");
                checkTap(row, source, reader, footer, 36, "विषम गिनती यानी");
            }
            case 6000 -> {
                checkTap(row, source, reader, footer, 27, "आपने ज़िक्र किया");
                checkTap(row, source, reader, footer, 28, "एक आदमी का");
            }
        }
    }

    private static void checkFinalVolume(int n, HadithHindi row, VoiceArabicText source,
                                         LinkedHadithHindi reader, TextView footer) {
        switch (n) {
            case 6001 -> {
                checkTap(row, source, reader, footer, 40, "मैंने देखी है");
                checkTap(row, source, reader, footer, 41, "फ़ौज");
                checkTap(row, source, reader, footer, 58, "फ़ौज ने");
            }
            case 6010 -> checkTap(row, source, reader, footer, 77, "मगर न");
            case 6030 -> {
                checkTap(row, source, reader, footer, 2, "हदीस बताने वाले का नाम");
                checkTap(row, source, reader, footer, 25, "हिसाब");
                checkTap(row, source, reader, footer, 40, "तुम्हारी मौत");
            }
            case 6133 -> checkTap(row, source, reader, footer, 48, "तीन");
            case 6158 -> checkTap(row, source, reader, footer, 104, "पाँच");
            case 6188 -> checkTap(row, source, reader, footer, 28, "हल्की हैं");
            case 6328 -> {
                checkTap(row, source, reader, footer, 79, "उमर की");
                checkTap(row, source, reader, footer, 812, "बढ़ाइए");
                checkTap(row, source, reader, footer, 896, "दोनों की जान चली जाए");
            }
            case 6400 -> {
                checkTap(row, source, reader, footer, 57, "क्यों");
                checkTap(row, source, reader, footer, 65, "क्यों");
                checkTap(row, source, reader, footer, 66, "नहीं");
            }
            case 6525 -> {
                checkTap(row, source, reader, footer, 119, "चलिए");
                checkTap(row, source, reader, footer, 120, "चलिए");
                checkTap(row, source, reader, footer, 385, "चलिए");
                checkTap(row, source, reader, footer, 386, "चलिए");
            }
            case 6613 -> {
                checkTap(row, source, reader, footer, 54, "कफ़्फ़ारा दो");
                checkTap(row, source, reader, footer, 57, "और करो");
            }
            case 6614 -> {
                checkTap(row, source, reader, footer, 55, "करो");
                checkTap(row, source, reader, footer, 59, "कफ़्फ़ारा दो");
            }
            case 6620 -> checkTap(row, source, reader, footer, 69, "दान");
            case 6725 -> checkTap(row, source, reader, footer, 12, "तौबा यहाँ हदीस बताने वाले का नाम");
            case 6766 -> {
                checkTap(row, source, reader, footer, 91, "दो भी");
                checkTap(row, source, reader, footer, 97, "दो भी");
                checkTap(row, source, reader, footer, 98, "दो भी");
                checkTap(row, source, reader, footer, 99, "दो भी");
            }
            case 6861 -> {
                checkTap(row, source, reader, footer, 301, "जौ का एक दाना");
                checkTap(row, source, reader, footer, 319, "गेहूँ का एक दाना");
                checkTap(row, source, reader, footer, 337, "एक कण");
            }
            case 6885 -> {
                checkTap(row, source, reader, footer, 510, "इतना ही और");
                checkTap(row, source, reader, footer, 546, "दस");
            }
            case 6886 -> {
                checkTap(row, source, reader, footer, 347, "एक दीनार के");
                checkTap(row, source, reader, footer, 379, "आधे");
                checkTap(row, source, reader, footer, 394, "एक कण के");
                checkTap(row, source, reader, footer, 729, "उन्हें निकालूँगा");
                checkTap(row, source, reader, footer, 788, "उन्हें निकालूँगा");
                checkTap(row, source, reader, footer, 848, "उन्हें निकालूँगा");
            }
            case 6895 -> checkTap(row, source, reader, footer, 80, "दूसरी रिवायतों");
            case 6902 -> checkTap(row, source, reader, footer, 68, "तुम्हें दिया गया");
            case 6908 -> checkTap(row, source, reader, footer, 90, "उन्हें दिया गया");
            case 6942 -> {
                checkTap(row, source, reader, footer, 5, "तुम ख़र्च करो");
                checkTap(row, source, reader, footer, 6, "मैं ख़र्च करूँगा");
            }
            case 6954 -> {
                checkTap(row, source, reader, footer, 81, "अल-इस्कंदरिया");
            }
            case 6956 -> {
                checkTap(row, source, reader, footer, 189, "जौ के एक दाने");
                checkTap(row, source, reader, footer, 229, "एक कण");
                checkTap(row, source, reader, footer, 231, "राई के एक दाने");
                checkTap(row, source, reader, footer, 385, "चौथी बार");
            }
            case 6963 -> {
                checkTap(row, source, reader, footer, 413, "पचास");
                checkTap(row, source, reader, footer, 437, "पचास");
                checkTap(row, source, reader, footer, 490, "दस");
                checkTap(row, source, reader, footer, 506, "पाँच");
                checkTap(row, source, reader, footer, 596, "पचास हैं");
                checkTap(row, source, reader, footer, 601, "पाँच हैं");
            }
            case 6986 -> {
                checkTap(row, source, reader, footer, 74, "आ");
                checkTap(row, source, reader, footer, 75, "आ");
                checkTap(row, source, reader, footer, 76, "आ");
            }
            case 7000 -> {
                checkTap(row, source, reader, footer, 102, "पाँच");
            }
            case 7008 -> {
                checkTap(row, source, reader, footer, 40, "अल्लाह");
                checkTap(row, source, reader, footer, 43, "अल्लाह");
            }
        }
    }
}

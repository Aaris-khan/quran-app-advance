package com.aaris.quran;

import static org.junit.Assert.*;
import android.os.Looper;
import android.app.Dialog;
import android.text.Layout;
import android.text.Spanned;
import android.text.style.BackgroundColorSpan;
import android.text.style.MetricAffectingSpan;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.EditText;
import android.widget.TextView;
import com.aaris.quran.core.SearchEngine;
import com.aaris.quran.core.SourceText;
import com.aaris.quran.core.TextMatch;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import org.junit.Test;
import org.junit.After;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.LooperMode;

/** Original-text excerpts and actual archived Hadith cards; no changed corpus or search ranking. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=35,application=QuranApp.class,qualifiers="w412dp-h892dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
public final class HadithSnippetTest {
    private static final String QUERY="الأعمال بالنيات";

    @After public void closeTestApplication()throws Exception{
        android.app.Application application=RuntimeEnvironment.getApplication();
        // Some source-string-only cases deliberately use a plain Application.
        if(!(application instanceof QuranApp))return;
        QuranApp owned=(QuranApp)application;
        owned.main.removeCallbacksAndMessages(null);
        List<ExecutorService> workers=new ArrayList<>();
        for(Field field:QuranApp.class.getDeclaredFields())if(ExecutorService.class.isAssignableFrom(field.getType())){
            field.setAccessible(true);ExecutorService worker=(ExecutorService)field.get(owned);
            if(worker!=null){workers.add(worker);worker.shutdownNow();}
        }
        for(ExecutorService worker:workers)assertTrue("Test-owned source worker stopped",worker.awaitTermination(15,TimeUnit.SECONDS));
        if(owned.audio!=null)owned.audio.close();
        if(owned.hadith!=null)owned.hadith.close();
        if(owned.translations!=null)owned.translations.close();
        if(owned.content!=null)owned.content.close();
        if(owned.learning!=null)owned.learning.close();
        owned.search=null;owned.main.removeCallbacksAndMessages(null);
        if(Files.exists(owned.getFilesDir().toPath()))try(java.util.stream.Stream<Path> paths=Files.walk(owned.getFilesDir().toPath())){
            for(Path path:(Iterable<Path>)paths.sorted(java.util.Comparator.reverseOrder())::iterator)Files.deleteIfExists(path);
        }
    }

    @Test public void lateMatnAndReorderedWordsUseTheSameOriginalCompactExcerpt(){
        String original="حَدَّثَنَا "+"رَاوٍ ".repeat(30)+"قَالَ 😀 إِنَّمَا الْأَعْمَالُ، بِالنِّيَّاتِ؛ وَإِنَّمَا لِكُلِّ امْرِئٍ مَا نَوَى ثُمَّ خَاتِمَةٌ طَوِيلَةٌ";
        assertTrue("This reproduces the old short-record early-return bug",new SourceText(original).tokens.size()<65);
        String excerpt=SearchHighlights.snippet(original,QUERY);
        assertEquals("Word order must not change the selected source passage",excerpt,SearchHighlights.snippet(original,"بالنيات الأعمال"));
        assertTrue(excerpt.startsWith("… "));assertTrue(excerpt.contains("😀 إِنَّمَا الْأَعْمَالُ، بِالنِّيَّاتِ؛"));
        assertTrue("The excerpt is a verbatim source substring with separate omission markers",original.contains(core(excerpt)));
        assertTrue("Long sanad is outside the result preview",excerpt.indexOf("رَاوٍ")<0);
        CharSequence marked=SearchHighlights.marked(excerpt,QUERY,0xffdaf0dc);
        assertEquals("Paint does not rewrite even one source character",excerpt,marked.toString());
        assertTrue(marked instanceof Spanned);Spanned spans=(Spanned)marked;
        BackgroundColorSpan[] backgrounds=spans.getSpans(0,spans.length(),BackgroundColorSpan.class);
        assertEquals(2,backgrounds.length);Set<String> highlighted=new HashSet<>();
        for(BackgroundColorSpan span:backgrounds){
            int start=spans.getSpanStart(span),end=spans.getSpanEnd(span);
            assertFalse("No highlight starts on half a surrogate",Character.isLowSurrogate(marked.charAt(start)));
            highlighted.add(marked.subSequence(start,end).toString());
        }
        assertTrue(highlighted.contains("الْأَعْمَالُ"));assertTrue(highlighted.contains("بِالنِّيَّاتِ"));
        assertEquals("Highlighting cannot reflow Arabic",0,spans.getSpans(0,spans.length(),MetricAffectingSpan.class).length);
    }

    @Test public void excerptBoundariesKeepNegationAndUnmatchedQueriesDoNotInventHighlights(){
        for(String negative:new String[]{"لَا","وَلَا"}){
            String original="تَمْهِيدٌ "+negative+" يَدْخُلُ "+"شيء ".repeat(22)+"الْجَنَّةَ خَاتِمَةٌ";
            String excerpt=SearchHighlights.snippet(original,"يدخل الجنة");
            assertTrue("A full 24-word match window must retain adjacent negation",excerpt.contains(negative+" يَدْخُلُ"));
            assertTrue(original.contains(core(excerpt)));
        }
        String original="«😀 قَالَ رَاوٍ: "+"نَصٌّ مَحْفُوظٌ ".repeat(35)+"»";
        String fallback=SearchHighlights.snippet(original,"not-in-this-source");
        assertTrue("No literal match uses an honest opening excerpt",fallback.startsWith("«😀 قَالَ"));
        assertTrue(fallback.endsWith(" …"));assertTrue(original.startsWith(core(fallback)));
        CharSequence marked=SearchHighlights.marked(fallback,"not-in-this-source",0xffdaf0dc);
        assertEquals(fallback,marked.toString());
        assertFalse("No translated or fuzzy offset is invented",marked instanceof Spanned);
    }

    @Test public void archivedJoinerKeepsOneSourceWordAndExactPhraseHighlights() throws Exception {
        QuranApp app=readyApp();
        HadithStore.Record record=app.hadith.record("H:hadeethenc:official:4826");
        assertNotNull("The archived source fixture is installed",record);
        String original=record.arabic,word="وَبِحَ\u200dمْدِكَ";
        assertTrue("The source includes its original joining control",original.contains(word));
        String query="سبحانك اللهم وبحمدك استغفرك";
        CharSequence marked=SearchHighlights.marked(original,query,0xffdaf0dc,true);
        assertEquals("Highlighting preserves every original source character",original,marked.toString());
        assertTrue("The visible phrase is one contiguous witness despite its invisible joiner",marked instanceof Spanned);
        Spanned spans=(Spanned)marked;
        BackgroundColorSpan[] highlights=spans.getSpans(0,spans.length(),BackgroundColorSpan.class);
        assertEquals(4,highlights.length);boolean joined=false;
        for(BackgroundColorSpan span:highlights){
            String source=marked.subSequence(spans.getSpanStart(span),spans.getSpanEnd(span)).toString();
            if(source.equals(word))joined=true;
        }
        assertTrue("One source word has one whole-word highlight including its original joiner",joined);
        CharSequence preview=SearchHighlights.preview(original,query,0xffdaf0dc,true);
        assertTrue(preview instanceof Spanned);assertTrue(preview.toString().contains(word));
        assertTrue(original.contains(core(preview.toString())));
        assertEquals(original,app.hadith.record(record.id).arabic);
    }

    @Test @Config(application=android.app.Application.class)
    public void longWitnessedPhraseKeepsItsActualPreviewAndClippedSourceHighlights(){
        String phrase="لَا تَنْسَ "+"كَلامٌ مَحْفُوظٌ ".repeat(20)+"نِهَايَةٌ";
        String original="رَاوٍ ".repeat(40)+"😀 "+phrase+" خَاتِمَةٌ";
        String query="لا تنس "+"كلام محفوظ ".repeat(20)+"نهاية";
        String excerpt=SearchHighlights.snippet(original,query,true);
        assertTrue("A phrase larger than the card budget starts at its actual evidence",excerpt.contains("لَا تَنْسَ"));
        assertFalse("Long evidence must not fall back to the opening sanad",excerpt.startsWith("رَاوٍ"));
        assertFalse("The compact preview keeps a bounded source window",excerpt.contains("نِهَايَةٌ"));
        CharSequence preview=SearchHighlights.preview(original,query,0xffdaf0dc,true);
        assertEquals(excerpt,preview.toString());
        assertTrue("The preview remains a verbatim original substring",original.contains(core(preview.toString())));
        assertTrue(preview instanceof Spanned);Spanned spans=(Spanned)preview;
        BackgroundColorSpan[] backgrounds=spans.getSpans(0,spans.length(),BackgroundColorSpan.class);
        assertTrue("Evidence is highlighted even though its ending is outside the preview",backgrounds.length>10);
        Set<String> observed=new HashSet<>();
        for(BackgroundColorSpan span:backgrounds){
            int start=spans.getSpanStart(span),end=spans.getSpanEnd(span);
            assertFalse(Character.isLowSurrogate(preview.charAt(start)));
            observed.add(preview.subSequence(start,end).toString());
        }
        assertTrue("The witnessed negative remains highlighted",observed.contains("لَا"));
        assertTrue(observed.contains("تَنْسَ"));assertTrue(observed.contains("كَلامٌ"));assertTrue(observed.contains("مَحْفُوظٌ"));
        assertFalse("Omission markers are never source evidence",observed.contains("…"));
    }

    @Test @Config(application=android.app.Application.class)
    public void repeatedPrefixPhraseSelectsTheFirstCompleteWitness(){
        String original="أَمِينٌ ".repeat(1000)+"صَادِقٌ خَاتِمَةٌ";
        String query="أمين ".repeat(80)+"صادق";
        CharSequence marked=SearchHighlights.marked(original,query,0xffdaf0dc,true);
        assertEquals(original,marked.toString());assertTrue(marked instanceof Spanned);
        Spanned spans=(Spanned)marked;BackgroundColorSpan[] backgrounds=spans.getSpans(0,spans.length(),BackgroundColorSpan.class);
        assertEquals(81,backgrounds.length);
        int first=marked.length();for(BackgroundColorSpan span:backgrounds)first=Math.min(first,spans.getSpanStart(span));
        assertEquals("Overlapping prefix retries must reach the full witness, not an earlier partial group", "أَمِينٌ ".repeat(920).length(),first);
        CharSequence preview=SearchHighlights.preview(original,query,0xffdaf0dc,true);
        assertTrue(preview.toString().startsWith("… "));assertTrue(preview instanceof Spanned);
        assertTrue("The shortened long witness retains literal spans",((Spanned)preview).getSpans(0,preview.length(),BackgroundColorSpan.class).length>0);
    }

    @Test public void archivedAbiDawudMatnIsVisibleAndCardStillOpensTheUnchangedFullHadith() throws Exception {
        QuranApp app=(QuranApp)RuntimeEnvironment.getApplication();AtomicBoolean ready=new AtomicBoolean();app.ready(()->ready.set(true));
        await(()->ready.get()&&!app.hadithLoading,90);
        assertNull(app.loadError);assertNotNull("Actual bundled Hadith pack loaded",app.hadith);
        HadithStore.Record record=app.hadith.record("H:abudawud:open-hadith-data-1515f6cba21e:0:1882");
        assertNotNull("The live-reported source record is present",record);
        String untouched=record.arabic;
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            host.create().start().resume().visible();pump(30);MainActivity activity=host.get();
            Class<?> metadata=Class.forName("com.aaris.quran.MainActivity$HadithCardMeta");
            Method card=MainActivity.class.getDeclaredMethod("hadithResultCard",LinearLayout.class,HadithStore.Record.class,metadata,String.class);
            card.setAccessible(true);LinearLayout lastCard=null;String selected=null;
            for(int pass=0;pass<2;pass++){
                RuntimeEnvironment.setFontScale(pass==0?1f:2f);
                LinearLayout parent=new LinearLayout(activity);parent.setOrientation(LinearLayout.VERTICAL);
                card.invoke(activity,parent,record,null,pass==0?QUERY:"بالنيات الأعمال");
                int width=Math.round(372*activity.getResources().getDisplayMetrics().density);
                parent.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(0,View.MeasureSpec.UNSPECIFIED));
                parent.layout(0,0,parent.getMeasuredWidth(),parent.getMeasuredHeight());
                ArabicText source=findArabic(parent);assertNotNull(source);assertNotNull(source.getLayout());
                if(selected==null)selected=source.getText().toString();else assertEquals(selected,source.getText().toString());
                assertTrue(selected.startsWith("… "));assertFalse("Sanad opening cannot hide the late matn",selected.startsWith("حَدَّثَنَا"));
                Spanned marked=(Spanned)source.getText();BackgroundColorSpan[] spans=marked.getSpans(0,marked.length(),BackgroundColorSpan.class);
                assertEquals(2,spans.length);Layout layout=source.getLayout();int firstLine=Integer.MAX_VALUE;
                for(BackgroundColorSpan span:spans){
                    int start=marked.getSpanStart(span),end=marked.getSpanEnd(span);
                    firstLine=Math.min(firstLine,layout.getLineForOffset(start));
                    int line=layout.getLineForOffset(end-1);
                    assertTrue("Selected matn cannot fall beyond a TextView line limit",line<source.getMaxLines());
                    assertEquals("The searched matn is not ellipsized",0,layout.getEllipsisCount(line));
                    assertTrue("Native layout allocates height for every highlighted word",layout.getLineBottom(line)<=source.getHeight()-source.getTotalPaddingTop()-source.getTotalPaddingBottom());
                    assertTrue(TextMatch.tokens(QUERY).contains(TextMatch.normalize(marked.subSequence(start,end).toString())));
                }
                assertTrue("Matching words appear near the beginning, also at 200% font scale",firstLine<4);
                assertNull("The bounded source excerpt needs no second truncation",source.getEllipsize());
                lastCard=(LinearLayout)source.getParent();
            }
            assertNotNull(lastCard);assertTrue(lastCard.performClick());
            await(()->{
                try{HadithStore.Record shown=(HadithStore.Record)field(activity,"voiceHadithRecord");return shown!=null&&shown.id.equals(record.id);}
                catch(Exception e){throw new AssertionError(e);}
            },30);pump(30);
            assertEquals("Opening a result shows the complete archived source",untouched,((TextView)field(activity,"hadithVoiceText")).getText().toString());
            assertEquals("Preview and paint never modify the database record",untouched,app.hadith.record(record.id).arabic);
        }
    }

    @Test public void canceledSourceRequestCannotHighlightAnUnrelatedLaterRecord() throws Exception {
        QuranApp app=readyApp();
        HadithStore.Record first=app.hadith.searchPage("Bukhari 1",1,0).hits.get(0).record;
        HadithStore.Record other=app.hadith.searchPage("Bukhari 2",1,0).hits.get(0).record;
        String query="الله";
        assertTrue(TextMatch.tokens(first.arabic).contains(query));
        assertTrue("The second source deliberately shares the stale query word",TextMatch.tokens(other.arabic).contains(query));
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            host.create().start().resume().visible();pump(30);MainActivity activity=host.get();
            CountDownLatch started=new CountDownLatch(1),release=new CountDownLatch(1);
            app.hadithBrowseWorker.submit(()->{
                started.countDown();
                try{release.await(30,TimeUnit.SECONDS);}catch(InterruptedException interrupted){Thread.currentThread().interrupt();}
            });
            View firstCard;
            try{
                assertTrue("The source worker is held before either record request",started.await(5,TimeUnit.SECONDS));
                Class<?> metadata=Class.forName("com.aaris.quran.MainActivity$HadithCardMeta");
                Method card=MainActivity.class.getDeclaredMethod("hadithResultCard",LinearLayout.class,HadithStore.Record.class,metadata,String.class);
                card.setAccessible(true);LinearLayout parent=new LinearLayout(activity);
                card.invoke(activity,parent,first,null,query);firstCard=parent.getChildAt(0);
                assertTrue(firstCard.performClick());
                Dialog loading=(Dialog)field(activity,"activeDialog");assertNotNull(loading);assertTrue(loading.isShowing());
                loading.cancel();pump(30);
                Method open=MainActivity.class.getDeclaredMethod("hadithRecord",String.class);open.setAccessible(true);
                open.invoke(activity,other.id);
            }finally{release.countDown();}
            await(()->showingRecord(activity,other.id),30);pump(60);
            CharSequence unrelated=((TextView)field(activity,"hadithVoiceText")).getText();
            assertEquals("The second source remains the complete archived record",other.arabic,unrelated.toString());
            int stale=unrelated instanceof Spanned?((Spanned)unrelated).getSpans(0,unrelated.length(),BackgroundColorSpan.class).length:0;
            assertEquals("A canceled request cannot paint its query on a later library/shortcut record",0,stale);

            assertTrue(firstCard.performClick());await(()->showingRecord(activity,first.id),30);pump(60);
            CharSequence original=((TextView)field(activity,"hadithVoiceText")).getText();
            assertEquals(first.arabic,original.toString());
            assertSourceHighlights(original,query,1);
        }
    }

    @Test public void joinedHadithQueryRetainsInputAndHighlightsOnlyAttestedSourceWords() throws Exception {
        QuranApp app=readyApp();String joined="انماالاعمالبالنيات";
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            host.create().start().resume().visible();pump(30);MainActivity activity=host.get();
            openSearch(activity);EditText query=(EditText)field(activity,"searchField");
            query.setText(joined);pump(150);await(()->rendered(activity,joined),60);
            assertEquals("Spacing recovery does not rewrite what the user typed",joined,query.getText().toString());
            HadithStore.Hit found=null;
            for(Object item:(List<?>)field(activity,"hadithHits")){
                HadithStore.Hit hit=(HadithStore.Hit)item;
                if(hit.record.collectionId.equals("bukhari")&&hit.record.number.equals("1")){found=hit;break;}
            }
            assertNotNull("The actual archived Bukhari 1 is retrieved from the joined query",found);
            assertTrue(found.match.spacingRepaired);assertTrue(found.match.verifiedSpacing);assertFalse(found.match.phrase);assertEquals(0,found.match.exact);
            assertEquals("انما الاعمال بالنيات",found.evidenceQuery);
            HadithStore.Record record=found.record;String untouched=record.arabic;
            String description=app.hadith.collection(record.collectionId).nameEn+" "+record.number;
            View card=findDescription(activity.getWindow().getDecorView(),description);assertNotNull(card);
            ArabicText source=findArabic(card);assertNotNull(source);assertTrue(source.getText() instanceof Spanned);
            assertSourceHighlights(source.getText(),found.evidenceQuery,3);
            assertTrue("The compact excerpt comes from the full original source",untouched.contains(core(source.getText().toString())));
            assertTrue(card.performClick());await(()->{
                try{HadithStore.Record shown=(HadithStore.Record)field(activity,"voiceHadithRecord");return shown!=null&&shown.id.equals(record.id);}
                catch(Exception e){throw new AssertionError(e);}
            },30);pump(30);
            assertEquals("Opening the repaired match retains the complete unmodified source",untouched,((TextView)field(activity,"hadithVoiceText")).getText().toString());
            assertEquals(untouched,app.hadith.record(record.id).arabic);
        }
    }

    @Test public void repairedSpacingExcerptCannotMoveToAnEarlierReorderedWordBag(){
        String evidence="انما الاعمال بالنيات";
        String reordered="بِالنِّيَّاتِ الْأَعْمَالُ إِنَّمَا";
        String exact="إِنَّمَا الْأَعْمَالُ بِالنِّيَّاتِ";
        String original="😀 "+reordered+" "+"رَاوٍ ".repeat(30)+exact+" خَاتِمَةٌ";
        String excerpt=SearchHighlights.snippet(original,evidence,true);
        assertTrue(excerpt.startsWith("… "));assertTrue(excerpt.contains(exact));assertFalse(excerpt.contains(reordered));
        assertTrue(original.contains(core(excerpt)));
        CharSequence text=SearchHighlights.marked(original,evidence,0xffdaf0dc,true);
        assertEquals(original,text.toString());assertSourceHighlights(text,evidence,3);
        Spanned spans=(Spanned)text;BackgroundColorSpan[] highlights=spans.getSpans(0,spans.length(),BackgroundColorSpan.class);
        assertEquals("Only the witnessed ordered source span is painted",3,highlights.length);
        for(BackgroundColorSpan span:highlights)assertTrue(spans.getSpanStart(span)>=original.indexOf(exact));
        assertFalse("An orderless bag cannot be painted as the contiguous repair witness",
            SearchHighlights.marked(reordered,evidence,0xffdaf0dc,true) instanceof Spanned);
    }

    @Test public void hindiTopicKeepsOriginalArabicAndHonestResearchLabels() throws Exception {
        QuranApp app=readyApp();String query="अमल नीयत";
        HadithStore.SearchPage page=app.hadith.searchPage(query,50,0);
        HadithStore.Hit target=page.hits.stream().filter(hit->hit.record.collectionId.equals("bukhari")&&hit.record.number.equals("1")).findFirst().orElse(null);
        assertNotNull("The topic resolves to an actual archived source",target);assertEquals(query,page.query);
        assertTrue(target.topic);assertFalse(target.reference);assertFalse(target.match.phrase);assertFalse(target.match.verifiedSpacing);
        String label=ResearchExport.hadithRetrievalLabel(target);
        assertTrue(label.startsWith("RELATED TOPIC"));assertTrue(label.contains("original Arabic source"));
        assertFalse("A Hindi topic must never become a literal-source accuracy claim",label.contains("TEXT MATCH"));
        assertFalse(label.contains("meaningful words"));assertFalse(label.contains("SPACING MATCH"));
        String original=target.record.arabic;String excerpt=SearchHighlights.snippet(original,target.evidenceQuery,false);
        assertTrue("Topic excerpts are original source substrings",original.contains(core(excerpt)));
        CharSequence marked=SearchHighlights.marked(excerpt,target.evidenceQuery,0xffdaf0dc,false);
        assertEquals(excerpt,marked.toString());assertSourceHighlights(marked,target.evidenceQuery,2);
        assertEquals("Topic labels and highlights never rewrite the source",original,app.hadith.record(target.record.id).arabic);
        assertEquals("SELECTED SOURCE · restored selection; search-match details are unavailable.",
            ResearchExport.hadithRetrievalLabel(HadithStore.Hit.selected(target.record)));
        assertEquals("REFERENCE MATCH",ResearchExport.hadithRetrievalLabel(app.hadith.searchPage("Bukhari 1",1,0).hits.get(0)));
    }

    @Test public void joinedQuranQueryShowsOriginalHighlightsAndDoesNotLoseNegation() throws Exception {
        readyApp();
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            host.create().start().resume().visible();pump(30);MainActivity activity=host.get();openSearch(activity);
            EditText query=(EditText)field(activity,"searchField");
            for(String joined:new String[]{"قلهواللهاحد","ولاتقتلواانفسكم","ولاتقتلوا انفسكم"}){
                query.setText(joined);pump(150);await(()->rendered(activity,joined),60);
                assertEquals(joined,query.getText().toString());List<?> hits=(List<?>)field(activity,"quranHits");
                assertFalse("Actual Quran source has a visible supported joined-word match for "+joined+"; "+((TextView)field(activity,"searchStatus")).getText()+"; Hadith visible="+((List<?>)field(activity,"hadithHits")).size(),hits.isEmpty());
                SearchEngine.Result top=(SearchEngine.Result)hits.get(0);
                assertEquals(joined.startsWith("قل")?"Q:112:1":"Q:4:29",top.ayah.id);
                assertTrue(top.match.spacingRepaired);assertTrue(top.match.verifiedSpacing);assertFalse(top.match.phrase);assertEquals(0,top.match.exact);
                if(!joined.startsWith("قل"))for(Object item:hits){
                    String id=((SearchEngine.Result)item).ayah.id;
                    assertFalse("A joined negative cannot support positive-only wording: "+id,id.equals("Q:2:54")||id.equals("Q:4:66"));
                }
                ArabicText source=findArabic(activity.getWindow().getDecorView());assertNotNull(source);
                assertEquals("Highlights paint the full canonical ayah without rewriting it",top.ayah.arabic,source.getText().toString());
                assertSourceHighlights(source.getText(),top.evidenceQuery,joined.startsWith("قل")?4:3);
            }
        }
    }

    private static QuranApp readyApp()throws Exception{
        QuranApp app=(QuranApp)RuntimeEnvironment.getApplication();AtomicBoolean ready=new AtomicBoolean();app.ready(()->ready.set(true));
        await(()->ready.get()&&!app.hadithLoading,90);assertNull(app.loadError);assertNotNull(app.hadith);return app;
    }
    private static void openSearch(MainActivity activity)throws Exception{Method method=MainActivity.class.getDeclaredMethod("searchScreen");method.setAccessible(true);method.invoke(activity);}
    private static boolean rendered(MainActivity activity,String query){try{return query.equals(field(activity,"renderedSearchQuery"))&&field(activity,"searchCancellation")==null;}catch(Exception e){throw new AssertionError(e);}}
    private static boolean showingRecord(MainActivity activity,String id){try{HadithStore.Record record=(HadithStore.Record)field(activity,"voiceHadithRecord");return record!=null&&id.equals(record.id);}catch(Exception e){throw new AssertionError(e);}}
    private static View findDescription(View view,String description){if(description.contentEquals(view.getContentDescription()==null?"":view.getContentDescription()))return view;if(view instanceof ViewGroup)for(int i=0;i<((ViewGroup)view).getChildCount();i++){View found=findDescription(((ViewGroup)view).getChildAt(i),description);if(found!=null)return found;}return null;}
    private static void assertSourceHighlights(CharSequence text,String evidence,int minimum){
        assertTrue("Attested spacing evidence is highlighted",text instanceof Spanned);Spanned marked=(Spanned)text;
        BackgroundColorSpan[] spans=marked.getSpans(0,marked.length(),BackgroundColorSpan.class);assertTrue(spans.length>=minimum);
        Set<String> witnessed=new HashSet<>();
        for(BackgroundColorSpan span:spans){String token=TextMatch.normalize(marked.subSequence(marked.getSpanStart(span),marked.getSpanEnd(span)).toString());assertTrue(TextMatch.tokens(evidence).contains(token));witnessed.add(token);}
        assertTrue(witnessed.containsAll(TextMatch.tokens(evidence)));
        assertEquals("Only paint changes; Arabic metrics never reflow",0,marked.getSpans(0,marked.length(),MetricAffectingSpan.class).length);
    }

    private static String core(String excerpt){int start=excerpt.startsWith("… ")?2:0,end=excerpt.endsWith(" …")?excerpt.length()-2:excerpt.length();return excerpt.substring(start,end);}
    private static ArabicText findArabic(View view){if(view instanceof ArabicText)return (ArabicText)view;if(view instanceof ViewGroup)for(int i=0;i<((ViewGroup)view).getChildCount();i++){ArabicText found=findArabic(((ViewGroup)view).getChildAt(i));if(found!=null)return found;}return null;}
    private static Object field(Object owner,String name)throws Exception{Field f=owner.getClass().getDeclaredField(name);f.setAccessible(true);return f.get(owner);}
    private static void pump(long millis){Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis));}
    private static void await(BooleanSupplier done,int seconds)throws Exception{long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(seconds);while(!done.getAsBoolean()&&System.nanoTime()<until){pump(30);Thread.sleep(10);}assertTrue("Background source operation completed",done.getAsBoolean());}
}

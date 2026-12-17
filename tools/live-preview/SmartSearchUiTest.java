package com.aaris.quran;

import static org.junit.Assert.*;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.TextView;
import com.aaris.quran.core.SearchEngine;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Before;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.LooperMode;

/** Real source stores and Activity workers, with latches controlling only completion order. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=35,application=QuranApp.class,qualifiers="w412dp-h892dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
public final class SmartSearchUiTest {
    private QuranApp app;
    @Before public void ready() throws Exception {
        app=(QuranApp)RuntimeEnvironment.getApplication();AtomicBoolean ready=new AtomicBoolean();app.ready(()->ready.set(true));
        await(()->ready.get()&&!app.hadithLoading,90);
        assertNull(app.loadError);assertNotNull(app.hadithLoadError,app.hadith);
    }
    @After public void closeTestApplication() throws Exception {
        if(app==null)return;
        app.main.removeCallbacksAndMessages(null);
        for(Field f:QuranApp.class.getDeclaredFields())if(ExecutorService.class.isAssignableFrom(f.getType())){
            f.setAccessible(true);((ExecutorService)f.get(app)).shutdownNow();
        }
        for(Field f:QuranApp.class.getDeclaredFields())if(ExecutorService.class.isAssignableFrom(f.getType())){
            f.setAccessible(true);assertTrue("Test-owned worker stopped: "+f.getName(),((ExecutorService)f.get(app)).awaitTermination(10,TimeUnit.SECONDS));
        }
        if(app.hadith!=null)app.hadith.close();
        if(app.translations!=null)app.translations.close();
        if(app.content!=null)app.content.close();
        if(app.learning!=null)app.learning.close();
        app.search=null;
        // Each test owns a 300+ MiB copy. Release it before the next isolated Application.
        try(java.util.stream.Stream<java.nio.file.Path> paths=java.nio.file.Files.walk(app.getFilesDir().toPath())){
            for(java.nio.file.Path path:(Iterable<java.nio.file.Path>)paths.sorted(java.util.Comparator.reverseOrder())::iterator)java.nio.file.Files.deleteIfExists(path);
        }
    }

    @Test public void coldSearchIndexDoesNotBlockPendingResultDelivery() throws Exception {
        assertNull("This regression needs a genuinely cold index",app.search);
        assertNotNull(app.translations);assertTrue(app.translations.easyHindi.available());
        app.publishResearchPdfFailure("Pending PDF result");
        app.exportPrepareBusy.set(true);app.publishPreparedExportFailure("Pending export result");
        app.publishRestoreImportFailure("Pending restore result");
        AtomicReference<Thread> builderThread=new AtomicReference<>(),deliveryThread=new AtomicReference<>(),waiterThread=new AtomicReference<>();
        Future<SearchEngine> building=null,waiting=null;
        try{
            // Hold a real source-store monitor so the full builder stays in progress until
            // result delivery has been checked. No timing estimate or private lock name is used.
            synchronized(app.translations.easyHindi){
                building=app.quranSearchWorker.submit(()->{builderThread.set(Thread.currentThread());return app.searchIndex();});
                await(()->blockedIn(builderThread.get(),EasyHindiStore.class,"surah"),60);
                assertNull("An unfinished index cannot be published",app.search);
                Future<QuranApp.ResearchPdfResult> delivery=app.io.submit(()->{deliveryThread.set(Thread.currentThread());return app.takeResearchPdfResult();});
                await(()->delivery.isDone()||blockedIn(deliveryThread.get(),QuranApp.class,"takeResearchPdfResult"),30);
                assertTrue("Pending results must be delivered while the cold index is still blocked in its source store",delivery.isDone());
                assertEquals("Pending PDF result",delivery.get(10,TimeUnit.SECONDS).error);
                // onPostResume uses these same Application getters on the main thread.
                assertSame(Looper.getMainLooper(),Looper.myLooper());
                assertNull(app.takeResearchPdfResult());
                assertEquals("Pending export result",app.takePreparedExportResult().error);
                assertFalse(app.exportPrepareBusy.get());
                QuranApp.RestoreImportResult restored=app.peekRestoreImportResult();
                assertEquals("Pending restore result",restored.error);
                assertTrue(app.clearRestoreImportResult(restored));assertNull(app.peekRestoreImportResult());
                Future<SearchEngine> other=app.searchDetailsWorker.submit(()->{waiterThread.set(Thread.currentThread());return app.searchIndex();});waiting=other;
                await(()->other.isDone()||blockedIn(waiterThread.get(),QuranApp.class,"searchIndex"),30);
                assertFalse("A second caller waits for the in-progress index",other.isDone());
            }
            SearchEngine built=building.get(60,TimeUnit.SECONDS);
            assertSame("Concurrent callers reuse the same fully built index",built,waiting.get(60,TimeUnit.SECONDS));
            assertSame(built,app.search);assertSame(built,app.searchIndex());
        }finally{
            if(building!=null&&!building.isDone())building.cancel(true);
            if(waiting!=null&&!waiting.isDone())waiting.cancel(true);
        }
    }

    @Test public void coordinatePreviewAndSubmitBypassABusyFullTextWorker() throws Exception {
        try(ActivityController<MainActivity> host=activity();WorkerBlock blocked=new WorkerBlock(app.quranSearchWorker)){
            MainActivity activity=host.get();EditText query=search(activity);
            query.setText("25, 3");pump(180);
            assertTrue("A partially typed coordinate must leave the editor available",(Boolean)field(activity,"searching"));
            query.append("2");pump(180);
            await(()->hasAyah(activity,"Q:25:32"),10);
            assertEquals("The query is displayed exactly as typed","25, 32",query.getText().toString());
            assertTrue("Live preview does not steal focus while the user is typing",(Boolean)field(activity,"searching"));
            query.onEditorAction(EditorInfo.IME_ACTION_SEARCH);pump(40);
            assertFalse("Committing the numeric reference opens the reader directly",(Boolean)field(activity,"searching"));
            assertEquals(25,field(activity,"readerSurah"));
            assertEquals("Q:25:32",((com.aaris.quran.core.ReadingPosition)field(activity,"readingPosition")).anchorId);
        }
    }

    @Test public void passagePreviewOffersDirectAyahLinksAndRejectsStaleTaps() throws Exception {
        try(ActivityController<MainActivity> host=activity()){
            MainActivity activity=host.get();EditText field=search(activity);View root=(View)field(activity,"root");
            TextView boost=(TextView)findDescription(root,"Adjust soft voice boost");
            assertNotNull(boost);
            assertNotNull(boost.getStateDescription());
            assertTrue(boost.getText().toString().endsWith(" · "+boost.getStateDescription()));
            assertTrue(findDescription(root,"Quran").performClick());
            String input="قل هو الله احمد الله الصمد لم يلد ولم يولد";
            field.setText(input);pump(200);
            await(()->findText(root,"POSSIBLE MATCH")!=null&&hasAyah(activity,"Q:112:3"),60);
            assertEquals(input,field.getText().toString());
            View jump=findDescription(root,"Open ayah 112:2");
            View oldPdf=findText(root,"Add to PDF");
            assertNotNull(jump);assertNotNull(oldPdf);
            field.setText(input.replace("احمد","احد"));
            assertTrue(jump.performClick());assertTrue(oldPdf.performClick());
            assertTrue((Boolean)field(activity,"searching"));
            assertTrue(((java.util.Set<?>)field(activity,"selectedEvidence")).isEmpty());
            await(()->findText(root,"MATCHED PASSAGE")!=null,60);
            assertTrue(findDescription(root,"Open ayah 112:2").performClick());pump(50);
            assertFalse((Boolean)field(activity,"searching"));
            assertEquals("Q:112:2",((com.aaris.quran.core.ReadingPosition)field(activity,"readingPosition")).anchorId);
        }
    }

    @Test public void repeatedArabicOffersDistinctLocationsAndRejectsOldSelections() throws Exception {
        try(ActivityController<MainActivity> host=activity()){
            MainActivity activity=host.get();EditText field=search(activity);View root=(View)field(activity,"root");
            assertTrue(findDescription(root,"Quran").performClick());
            field.setText(app.content.ayah("Q:55:13").arabic);pump(200);
            await(()->findDescription(root,"Open ayah 55:77")!=null,60);
            assertNotNull(findText(root,"Same wording in multiple ayahs"));
            View stale=findDescription(root,"Open ayah 55:13");
            assertNotNull(stale);
            assertNull(findDescription(root,"Open ayah 55:14"));
            field.setText("ولا يحض على طعام المسكين");
            assertTrue(stale.performClick());
            assertTrue((Boolean)field(activity,"searching"));
            await(()->findDescription(root,"Open ayah 107:3")!=null,60);
            assertNotNull(findDescription(root,"Open ayah 69:34"));
            VoiceDockLayoutTest.snapshot(activity,"repeated-ayah-locations.png");
            assertTrue(findDescription(root,"Open ayah 107:3").performClick());pump(100);
            assertEquals("Q:107:3",((com.aaris.quran.core.ReadingPosition)field(activity,"readingPosition")).anchorId);
        }
    }

    @Test public void hindiDictationShowsPossiblePassageAndKeepsTheOriginalInput() throws Exception {
        try(ActivityController<MainActivity> host=activity()){
            MainActivity activity=host.get();EditText field=search(activity);View root=(View)field(activity,"root");
            assertTrue(findDescription(root,"Quran").performClick());
            String text="कुल हुवल्लाहु अहद अल्लाहुस समद लम यलिद वलम यूलद";
            field.setText(text);pump(200);
            await(()->findText(root,"POSSIBLE MATCH")!=null&&hasAyah(activity,"Q:112:3"),60);
            assertNotNull(findText(root,"Matched by pronunciation. Check the Arabic before choosing an ayah."));
            assertEquals(text,field.getText().toString());
            assertNull(findText(root,"MATCHED PASSAGE"));
            VoiceDockLayoutTest.snapshot(activity,"hindi-passage-search.png");
            assertTrue(findDescription(root,"Open ayah 112:3").performClick());pump(50);
            assertEquals("Q:112:3",((com.aaris.quran.core.ReadingPosition)field(activity,"readingPosition")).anchorId);
        }
    }

    @Test public void libraryIncludesHindiNamesAndOnlyTheRequestedNumber() throws Exception {
        try(ActivityController<MainActivity> host=activity()){
            MainActivity activity=host.get();
            android.widget.LinearLayout rows=new android.widget.LinearLayout(activity);
            Method fill=MainActivity.class.getDeclaredMethod("fillLibrarySurahs",android.widget.LinearLayout.class,String.class);
            fill.setAccessible(true);
            for(String query:new String[]{"सूरह बकरा","Baqarah","२","٠٠٢","surah 2"}){
                fill.invoke(activity,rows,query);
                assertEquals(query,1,rows.getChildCount());
                assertNotNull(findText(rows,app.content.surah(2).name));
            }
            fill.invoke(activity,rows,"यासीन");
            assertNotNull(findText(rows,app.content.surah(36).name));
            for(String query:new String[]{"-2","2.5","2:5","115","०"}){
                fill.invoke(activity,rows,query);
                assertNotNull(findText(rows,"No Surah matches this name or number."));
            }
        }
    }

    @Test public void misspelledNameNeedsAnExplicitFreshPreviewTap() throws Exception {
        try(ActivityController<MainActivity> host=activity()){
            MainActivity activity=host.get();EditText query=search(activity);
            View root=activity.getWindow().getDecorView();
            String typed="surah al baqraa ayah 255";
            String action="Preview "+app.content.surah(2).name+" 2:255";
            String spoken="सूरह बकरा की आयत २५५ दिखाओ।";
            query.setText(spoken);pump(180);
            assertNotNull(findDescription(root,action));
            assertEquals(spoken,query.getText().toString());
            query.setText(typed);pump(180);
            View stale=findDescription(root,action);assertNotNull(stale);
            assertEquals(typed,query.getText().toString());
            query.setText("surah al baqraa ayah 287");pump(180);
            assertNull(findDescription(root,action));stale.performClick();
            assertEquals("surah al baqraa ayah 287",query.getText().toString());
            query.setText(typed);pump(180);View choice=findDescription(root,action);assertNotNull(choice);
            assertTrue(choice.performClick());pump(180);
            assertEquals("2:255",query.getText().toString());
            assertTrue("A correction previews without navigating",(Boolean)field(activity,"searching"));
            await(()->hasAyah(activity,"Q:2:255"),15);
            assertNull(findDescription(root,action));
        }
    }

    @Test public void typingBurstUsesOnlyTheLastEditAndInvalidSubmitFlushesImmediately() throws Exception {
        try(ActivityController<MainActivity> host=activity()){
            MainActivity activity=host.get();EditText query=search(activity);
            String words="mujhe surah do ki ayat do sau pachpan dikhao";
            for(int i=1;i<=words.length();i++)query.setText(words.substring(0,i));
            assertNull(field(activity,"searchCancellation"));
            assertNotNull(field(activity,"debounce"));
            query.setText("2:287");query.onEditorAction(EditorInfo.IME_ACTION_SEARCH);pump(0);
            assertNull(field(activity,"debounce"));
            assertTrue(((TextView)field(activity,"searchStatus")).getText().toString().contains("286"));
            assertTrue(((List<?>)field(activity,"quranHits")).isEmpty());
            query.setText(words);query.setText("");pump(180);
            assertNull(field(activity,"debounce"));
            assertTrue(((List<?>)field(activity,"quranHits")).isEmpty());
            assertFalse(((View)field(activity,"searchProgress")).getVisibility()==View.VISIBLE);
        }
    }

    @Test public void invalidAndIncompleteReferencesNeverClampToAnotherAyah() throws Exception {
        try(ActivityController<MainActivity> host=activity()){
            MainActivity activity=host.get();EditText query=search(activity);
            for(String value:new String[]{"25,","25, 999","0:1","115:1","1:0","Quran-2:255","surah two verse two hundred eighty-seven",
                    "सूरह २ आयत .५","surah Al-Baqara ayah .5"}){
                query.setText(value);pump(180);query.onEditorAction(EditorInfo.IME_ACTION_SEARCH);pump(40);
                assertTrue("Invalid coordinate remains in search: "+value,(Boolean)field(activity,"searching"));
                assertTrue(((List<?>)field(activity,"quranHits")).isEmpty());
                assertEquals(value,query.getText().toString());
                assertFalse("Invalid coordinate is explained rather than searched forever",((View)field(activity,"searchProgress")).getVisibility()==View.VISIBLE);
            }
            query.setText("सूरह २५ आयत ३२");query.onEditorAction(EditorInfo.IME_ACTION_SEARCH);pump(40);
            assertFalse((Boolean)field(activity,"searching"));assertEquals(25,field(activity,"readerSurah"));
        }
    }

    @Test public void decoratedExactReferencesPreviewAndOpenWithoutRewritingTheInput() throws Exception {
        try(ActivityController<MainActivity> host=activity()){
            MainActivity activity=host.get();
            for(String value:new String[]{"(2:255)","Quran 2:255.","2:255!","मुझे कुरान में सूरह दो आयत दो सौ पचपन बताओ",
                    "mujhe surah 2 ki ayat 255 dikhao","surah two verse two hundred and fifty-five",
                    "mujhe surah do ki ayat do sau pachpan dikhao","سورہ نمبر دو آیت دو سو پچپن",
                    "मुझे सूरह दो की २५५वीं आयत दिखाओ","surah do ki do sau pachpan ayat",
                    "surah do ki do sau pachpanvi ayat","سورہ دو کی دو سو پچپنویں آیت"}){
                EditText query=search(activity);query.setText(value);pump(180);
                await(()->hasAyah(activity,"Q:2:255")&&((View)field(activity,"searchProgress")).getVisibility()!=View.VISIBLE,15);
                assertEquals("Reference cleanup is a retrieval shadow, not an input rewrite",value,query.getText().toString());
                assertTrue("A completed preview keeps the editor open",(Boolean)field(activity,"searching"));
                query.onEditorAction(EditorInfo.IME_ACTION_SEARCH);pump(40);
                assertFalse("Explicit Search opens the exact decorated reference",(Boolean)field(activity,"searching"));
                assertEquals("Q:2:255",((com.aaris.quran.core.ReadingPosition)field(activity,"readingPosition")).anchorId);
            }
        }
    }

    @Test public void combinedTypingErrorsShowSourceWithoutChangingInput() throws Exception {
        app.quranSearchWorker.submit(()->app.searchIndex()).get(60,TimeUnit.SECONDS);
        try(ActivityController<MainActivity> host=activity()){
            MainActivity activity=host.get();EditText query=search(activity);
            String typed="قل هوالله احذ";
            query.setText(typed);pump(180);
            await(()->hasAyah(activity,"Q:112:1")&&((View)field(activity,"searchProgress")).getVisibility()!=View.VISIBLE,30);
            SearchEngine.Result first=(SearchEngine.Result)((List<?>)field(activity,"quranHits")).get(0);
            assertEquals("Q:112:1",first.ayah.id);
            assertEquals(typed,query.getText().toString());
            assertFalse(first.match.phrase||first.match.verifiedSpacing||first.reference);
            View root=(View)field(activity,"root");
            assertTrue(first.match.spacingRepaired);assertFalse(first.match.verifiedSpacing);
            assertNotNull(findText(root,app.content.surah(112).name+" · 112:1"));
            assertNotNull(findText(root,"Add to PDF"));assertNotNull(findText(root,"Save shortcut"));
            assertNoMatchDetails(root);
            assertNotNull(findText(root,app.content.ayah(first.ayah.id).arabic));
        }
    }

    @Test public void joinedAndReorderedQueriesKeepSourcesWithoutRankingLabels() throws Exception {
        app.quranSearchWorker.submit(()->app.searchIndex()).get(60,TimeUnit.SECONDS);
        try(ActivityController<MainActivity> host=activity()){
            MainActivity activity=host.get();EditText query=search(activity);
            String ayah="المستقيم اهدناالصراط";
            query.setText(ayah);pump(180);
            await(()->hasAyah(activity,"Q:1:6")&&((View)field(activity,"searchProgress")).getVisibility()!=View.VISIBLE,30);
            assertEquals(ayah,query.getText().toString());
            SearchEngine.Result first=(SearchEngine.Result)((List<?>)field(activity,"quranHits")).get(0);
            assertEquals("Q:1:6",first.ayah.id);
            assertTrue(first.match.spacingRepaired);assertFalse(first.match.verifiedSpacing);
            assertNoMatchDetails((View)field(activity,"root"));
            assertNotNull(findText((View)field(activity,"root"),app.content.ayah(first.ayah.id).arabic));
            for(String[] example:new String[][]{{"بالنيات انماالاعمال","bukhari","1","approximate"},
                    {"انماالاعمالبالنياث","bukhari","1","pronunciation"},
                    {"ابيتالب قال نحاني","muslim","3876","pronunciation"}}){
                String typed=example[0];
                query.setText(typed);pump(180);
                await(()->typed.equals(field(activity,"renderedSearchQuery"))&&!((List<?>)field(activity,"hadithHits")).isEmpty()
                        &&((View)field(activity,"searchProgress")).getVisibility()!=View.VISIBLE,30);
                HadithStore.Hit hit=(HadithStore.Hit)((List<?>)field(activity,"hadithHits")).get(0);
                assertEquals(typed,query.getText().toString());
                assertEquals(example[1],hit.record.collectionId);assertEquals(example[2],hit.record.number);
                assertFalse(hit.match.phrase||hit.match.verifiedSpacing||hit.reference);
                assertEquals("pronunciation".equals(example[3]),hit.match.pronunciation);
                if(!hit.match.pronunciation)assertTrue(hit.match.spacingRepaired);
                View root=(View)field(activity,"root");
                assertNotNull(findText(root,app.hadith.collection(hit.record.collectionId).nameEn+" · "+hit.record.number));
                assertNotNull(findText(root,"Select for PDF"));assertNoMatchDetails(root);
            }
        }
    }

    @Test public void readyQuranResultsRenderWhileHadithIsStillSearching() throws Exception {
        app.quranSearchWorker.submit(()->app.searchIndex()).get(60,TimeUnit.SECONDS);
        try(ActivityController<MainActivity> host=activity();WorkerBlock blocked=new WorkerBlock(app.searchWorker)){
            MainActivity activity=host.get();search(activity).setText("قل هو الله احد");pump(180);
            await(()->hasAyah(activity,"Q:112:1"),10);
            assertEquals("The remaining source stays visibly busy",View.VISIBLE,((View)field(activity,"searchProgress")).getVisibility());
            assertTrue(((TextView)field(activity,"searchStatus")).getText().toString().contains("Hadith"));
            blocked.release();
            await(()->((View)field(activity,"searchProgress")).getVisibility()!=View.VISIBLE,30);
            assertTrue(hasAyah(activity,"Q:112:1"));
        }
    }

    @Test public void readyHadithResultsDoNotWaitForQuranIndexOrDetailsQueue() throws Exception {
        try(ActivityController<MainActivity> host=activity();WorkerBlock blocked=new WorkerBlock(app.quranSearchWorker)){
            MainActivity activity=host.get();search(activity).setText("إنما الأعمال بالنيات");pump(180);
            await(()->!((List<?>)field(activity,"hadithHits")).isEmpty(),10);
            assertEquals(View.VISIBLE,((View)field(activity,"searchProgress")).getVisibility());
            assertTrue(((TextView)field(activity,"searchStatus")).getText().toString().contains("Quran"));
        }
    }

    @Test public void changingQueryAfterAPartialResultRejectsTheLateOtherCorpus() throws Exception {
        app.quranSearchWorker.submit(()->app.searchIndex()).get(60,TimeUnit.SECONDS);
        try(ActivityController<MainActivity> host=activity();WorkerBlock blocked=new WorkerBlock(app.searchWorker)){
            MainActivity activity=host.get();EditText query=search(activity);query.setText("قل هو الله احد");pump(180);
            await(()->hasAyah(activity,"Q:112:1"),10);
            query.setText("25, 32");pump(180);await(()->hasAyah(activity,"Q:25:32"),10);
            blocked.release();pump(200);
            assertEquals("25, 32",field(activity,"renderedSearchQuery"));
            assertEquals(1,((List<?>)field(activity,"quranHits")).size());
            assertTrue(((List<?>)field(activity,"hadithHits")).isEmpty());
            assertFalse(hasAyah(activity,"Q:112:1"));
        }
    }

    @Test public void clearControlCancelsPendingResultsAndKeepsTheSearchEditor() throws Exception {
        try(ActivityController<MainActivity> host=activity();WorkerBlock blocked=new WorkerBlock(app.quranSearchWorker)){
            MainActivity activity=host.get();EditText query=search(activity);query.setText("الصبر");pump(180);
            View clear=findDescription((View)field(activity,"root"),"Clear search");assertNotNull(clear);assertTrue(clear.performClick());pump(30);
            assertEquals("",query.getText().toString());assertTrue((Boolean)field(activity,"searching"));
            blocked.release();pump(300);
            assertTrue(((List<?>)field(activity,"quranHits")).isEmpty());assertTrue(((List<?>)field(activity,"hadithHits")).isEmpty());
            assertEquals(View.GONE,((View)field(activity,"searchProgress")).getVisibility());
        }
    }

    @Test public void failedOtherCorpusRetainsReadyMatchesAndOffersAWorkingRetry() throws Exception {
        app.quranSearchWorker.submit(()->app.searchIndex()).get(60,TimeUnit.SECONDS);
        try(ActivityController<MainActivity> host=activity()){
            MainActivity activity=host.get();((android.database.sqlite.SQLiteDatabase)field(app.hadith,"db")).close();
            search(activity).setText("قل هو الله احد");pump(180);
            await(()->hasAyah(activity,"Q:112:1")&&((TextView)field(activity,"searchStatus")).isClickable(),15);
            TextView status=(TextView)field(activity,"searchStatus");
            assertTrue(status.getText().toString().contains("Retry")||status.getText().toString().contains("retry"));
            assertEquals(View.GONE,((View)field(activity,"searchProgress")).getVisibility());
            app.hadith=HadithStore.openIfBundled(app);assertNotNull(app.hadith);
            assertTrue(status.performClick());pump(180);
            await(()->!status.isClickable()&&((View)field(activity,"searchProgress")).getVisibility()!=View.VISIBLE,30);
            assertTrue(hasAyah(activity,"Q:112:1"));
        }
    }

    @Test public void wrappedSearchInputStillExposesSearchAndOldSubmitCannotNavigate() throws Exception {
        try(ActivityController<MainActivity> host=activity()){
            MainActivity activity=host.get();EditText old=search(activity);old.requestFocus();
            EditorInfo info=new EditorInfo();assertNotNull(old.onCreateInputConnection(info));
            assertEquals(EditorInfo.IME_ACTION_SEARCH,info.imeOptions&EditorInfo.IME_MASK_ACTION);
            assertEquals(0,info.imeOptions&EditorInfo.IME_FLAG_NO_ENTER_ACTION);
            old.setText("25, 32");EditText current=search(activity);current.setText("112:1");
            old.onEditorAction(EditorInfo.IME_ACTION_SEARCH);pump(30);
            assertTrue("A detached field cannot navigate over the current editor",(Boolean)field(activity,"searching"));
            current.onEditorAction(EditorInfo.IME_ACTION_SEARCH);pump(30);
            assertEquals(112,field(activity,"readerSurah"));
        }
    }

    @Test public void detachedSearchControlsAndTextCallbacksCannotMutateTheCurrentEditor() throws Exception {
        try(ActivityController<MainActivity> host=activity()){
            MainActivity activity=host.get();EditText old=search(activity);
            View oldHadith=findDescription((View)field(activity,"root"),"Hadith");assertNotNull(oldHadith);
            View oldClear=findDescription((View)field(activity,"root"),"Clear search");assertNotNull(oldClear);
            old.setText("25, 32");EditText current=search(activity);current.setText("112:1");pump(180);
            await(()->hasAyah(activity,"Q:112:1")&&((View)field(activity,"searchProgress")).getVisibility()!=View.VISIBLE,15);
            int scope=(Integer)field(activity,"searchScope");
            Field hypotheses=MainActivity.class.getDeclaredField("voiceHypotheses");hypotheses.setAccessible(true);
            List<String> currentHypotheses=java.util.Arrays.asList("112:1","Surah Ikhlas 1");hypotheses.set(activity,currentHypotheses);
            assertTrue(oldHadith.performClick());
            assertEquals("A detached scope cannot silently change the current result filter",scope,field(activity,"searchScope"));
            old.setText("Bukhari 1");
            assertEquals("A late old-editor callback cannot clear current recognition alternatives",currentHypotheses,field(activity,"voiceHypotheses"));
            assertTrue(oldClear.performClick());pump(30);
            assertEquals("112:1",current.getText().toString());assertTrue(hasAyah(activity,"Q:112:1"));
            assertEquals(View.GONE,((View)field(activity,"searchProgress")).getVisibility());
            View liveHadith=findDescription((View)field(activity,"root"),"Hadith");assertNotNull(liveHadith);
            assertTrue("The current scope control remains usable",liveHadith.performClick());
            assertEquals(com.aaris.quran.core.UnifiedQuery.HADITH,field(activity,"searchScope"));
        }
    }

    @Test public void unavailableTranslationKeepsTheOriginalReferenceAndRetryRecovers() throws Exception {
        try(ActivityController<MainActivity> host=activity()){
            MainActivity activity=host.get();Field edition=MainActivity.class.getDeclaredField("translationId");edition.setAccessible(true);edition.set(activity,"hindi_omari");app.translations.close();
            search(activity).setText("25, 32");pump(180);
            await(()->hasAyah(activity,"Q:25:32")&&((TextView)field(activity,"searchStatus")).isClickable(),15);
            TextView status=(TextView)field(activity,"searchStatus");
            assertEquals(View.GONE,((View)field(activity,"searchProgress")).getVisibility());
            assertTrue(status.getText().toString().contains("details"));
            app.translations=new TranslationStore(app);assertTrue(status.performClick());pump(180);
            await(()->hasAyah(activity,"Q:25:32")&&!status.isClickable()&&((View)field(activity,"searchProgress")).getVisibility()!=View.VISIBLE,15);
            assertNull("A successful refresh must clear the previous retry accessibility action",status.getContentDescription());
        }
    }

    @Test public void namedReferenceDoesNotPaintTheSurahNameAsQuotationEvidence() throws Exception {
        try(ActivityController<MainActivity> host=activity()){
            MainActivity activity=host.get();search(activity).setText("سورة الرحمن آية 1");pump(180);
            await(()->hasAyah(activity,"Q:55:1"),15);
            String original=app.content.ayah("Q:55:1").arabic;
            TextView source=findText((View)field(activity,"root"),original);assertNotNull(source);
            CharSequence displayed=source.getText();
            assertEquals(original,displayed.toString());
            if(displayed instanceof android.text.Spanned)assertEquals("A reference selects an ayah without claiming a text quotation match",0,((android.text.Spanned)displayed).getSpans(0,displayed.length(),android.text.style.BackgroundColorSpan.class).length);
        }
    }

    @Test public void broadLiteralPageExposesTheOtherCorpusWithoutWeakeningEvidenceOrder() throws Exception {
        app.quranSearchWorker.submit(()->app.searchIndex()).get(60,TimeUnit.SECONDS);
        try(ActivityController<MainActivity> host=activity()){
            MainActivity activity=host.get();EditText query=search(activity);query.setText("नमाज़");pump(180);
            await(()->"नमाज़".equals(field(activity,"renderedSearchQuery"))&&((View)field(activity,"searchProgress")).getVisibility()!=View.VISIBLE,30);
            assertTrue("The first page preserves complete Quran word matches",((List<?>)field(activity,"hadithHits")).isEmpty());
            TextView jump=findText((View)field(activity,"root"),"Show Hadith matches");assertNotNull(jump);
            assertTrue(jump.performClick());pump(180);
            await(()->!((List<?>)field(activity,"hadithHits")).isEmpty()&&((View)field(activity,"searchProgress")).getVisibility()!=View.VISIBLE,30);
            assertEquals(com.aaris.quran.core.UnifiedQuery.HADITH,field(activity,"searchScope"));
            assertEquals("नमाज़",query.getText().toString());assertTrue(((List<?>)field(activity,"quranHits")).isEmpty());
            View quranScope=findDescription((View)field(activity,"root"),"Quran");assertNotNull(quranScope);assertTrue(quranScope.performClick());
            query.setText("Bukhari 1");int current=(Integer)field(activity,"searchScope");
            assertTrue(jump.performClick());assertEquals("An old result's filter cannot change a newer query",current,field(activity,"searchScope"));
        }
    }

    @Test public void hadithReadinessRefreshesEveryLiveSearchWindow()throws Exception{
        HadithStore installed=app.hadith;
        app.hadith=null;app.hadithLoading=true;
        try(ActivityController<MainActivity> firstHost=activity();ActivityController<MainActivity> secondHost=activity()){
            MainActivity first=firstHost.get(),second=secondHost.get();
            search(first).setText("Bukhari 1");search(second).setText("Bukhari 2");pump(200);
            await(()->((TextView)field(first,"searchStatus")).isClickable()
                &&((TextView)field(second,"searchStatus")).isClickable(),15);
            assertTrue(((List<?>)field(first,"hadithHits")).isEmpty());
            assertTrue(((List<?>)field(second,"hadithHits")).isEmpty());
            app.hadith=installed;app.hadithLoading=false;
            if(app.hadithChanged!=null)app.hadithChanged.run();pump(200);
            await(()->!((List<?>)field(first,"hadithHits")).isEmpty()
                &&!((List<?>)field(second,"hadithHits")).isEmpty(),15);
            HadithStore.Hit one=(HadithStore.Hit)((List<?>)field(first,"hadithHits")).get(0);
            HadithStore.Hit two=(HadithStore.Hit)((List<?>)field(second,"hadithHits")).get(0);
            assertEquals("bukhari",one.record.collectionId);assertEquals("1",one.record.number);
            assertEquals("bukhari",two.record.collectionId);assertEquals("2",two.record.number);
            assertEquals("Bukhari 1",((EditText)field(first,"searchField")).getText().toString());
            assertEquals("Bukhari 2",((EditText)field(second,"searchField")).getText().toString());
        }finally{app.hadith=installed;app.hadithLoading=false;}
    }

    private ActivityController<MainActivity> activity(){ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class);host.create().start().resume().visible();pump(30);return host;}
    private static EditText search(MainActivity activity)throws Exception{invoke(activity,"searchScreen");pump(30);return (EditText)field(activity,"searchField");}
    private static boolean hasAyah(MainActivity activity,String id)throws Exception{for(Object result:(List<?>)field(activity,"quranHits"))if(((SearchEngine.Result)result).ayah.id.equals(id))return true;return false;}
    private static final class WorkerBlock implements AutoCloseable {
        final CountDownLatch exit=new CountDownLatch(1);final Future<?> future;
        WorkerBlock(ExecutorService worker)throws Exception{CountDownLatch entered=new CountDownLatch(1);future=worker.submit(()->{entered.countDown();try{exit.await(45,TimeUnit.SECONDS);}catch(InterruptedException e){Thread.currentThread().interrupt();}});assertTrue(entered.await(30,TimeUnit.SECONDS));}
        void release(){exit.countDown();}
        public void close()throws Exception{release();future.get(10,TimeUnit.SECONDS);}
    }
    private interface Condition {boolean ready()throws Exception;}
    private static boolean blockedIn(Thread thread,Class<?> owner,String method){
        if(thread==null||thread.getState()!=Thread.State.BLOCKED)return false;
        for(StackTraceElement frame:thread.getStackTrace())if(owner.getName().equals(frame.getClassName())&&method.equals(frame.getMethodName()))return true;
        return false;
    }
    private static void await(Condition condition,int seconds)throws Exception{long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(seconds);while(!condition.ready()&&System.nanoTime()<until){pump(10);Thread.sleep(10);}assertTrue("Asynchronous search completed before deadline",condition.ready());}
    private static void pump(long millis){Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis));}
    private static void assertNoMatchDetails(View view){
        if(view instanceof TextView){
            String text=((TextView)view).getText().toString();
            assertFalse(text,text.contains("Why this match?")||text.contains(" MATCH")||text.contains("Remember this match"));
        }
        if(view instanceof ViewGroup){
            ViewGroup group=(ViewGroup)view;
            for(int i=0;i<group.getChildCount();i++)assertNoMatchDetails(group.getChildAt(i));
        }
    }
    private static View findDescription(View view,String description){if(description.contentEquals(view.getContentDescription()==null?"":view.getContentDescription()))return view;if(view instanceof ViewGroup)for(int i=0;i<((ViewGroup)view).getChildCount();i++){View found=findDescription(((ViewGroup)view).getChildAt(i),description);if(found!=null)return found;}return null;}
    private static TextView findText(View view,String text){if(view instanceof TextView&&text.contentEquals(((TextView)view).getText()))return (TextView)view;if(view instanceof ViewGroup)for(int i=0;i<((ViewGroup)view).getChildCount();i++){TextView found=findText(((ViewGroup)view).getChildAt(i),text);if(found!=null)return found;}return null;}
    private static Object field(Object owner,String name)throws Exception{Field f=owner.getClass().getDeclaredField(name);f.setAccessible(true);return f.get(owner);}
    private static void invoke(Object owner,String name)throws Exception{Method m=owner.getClass().getDeclaredMethod(name);m.setAccessible(true);m.invoke(owner);}
}

package com.aaris.quran;

import static org.junit.Assert.*;
import android.os.Looper;
import com.aaris.quran.core.SearchEngine;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.time.Duration;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;

/** Real bundled source stores; only the competing translation builder is deliberately held. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=35,application=QuranApp.class)
@LooperMode(LooperMode.Mode.PAUSED)
public final class ColdRecitationIndexTest {
    private QuranApp app;
    @Before public void ready()throws Exception{
        app=(QuranApp)RuntimeEnvironment.getApplication();AtomicBoolean ready=new AtomicBoolean();
        app.ready(()->ready.set(true));await(()->ready.get()&&!app.hadithLoading,90);
        assertNull(app.loadError);assertNotNull(app.content);assertNotNull(app.translations);
        assertNull("No Activity has requested full search warmup",app.search);
    }
    @After public void closeTestApplication()throws Exception{
        if(app==null)return;app.main.removeCallbacksAndMessages(null);
        for(Field field:QuranApp.class.getDeclaredFields())if(ExecutorService.class.isAssignableFrom(field.getType())){
            field.setAccessible(true);((ExecutorService)field.get(app)).shutdownNow();
        }
        for(Field field:QuranApp.class.getDeclaredFields())if(ExecutorService.class.isAssignableFrom(field.getType())){
            field.setAccessible(true);assertTrue(((ExecutorService)field.get(app)).awaitTermination(10,TimeUnit.SECONDS));
        }
        if(app.audio!=null)app.audio.close();
        if(app.hadith!=null)app.hadith.close();
        if(app.translations!=null)app.translations.close();
        if(app.content!=null)app.content.close();
        if(app.learning!=null)app.learning.close();
        app.main.removeCallbacksAndMessages(null);
        app.search=null;Field cache=QuranApp.class.getDeclaredField("recitationSearch");cache.setAccessible(true);cache.set(app,null);
        try(java.util.stream.Stream<java.nio.file.Path> paths=java.nio.file.Files.walk(app.getFilesDir().toPath())){
            for(java.nio.file.Path path:(Iterable<java.nio.file.Path>)paths.sorted(java.util.Comparator.reverseOrder())::iterator)
                java.nio.file.Files.deleteIfExists(path);
        }
    }
    @Test public void coldReaderDoesNotWaitForTranslationBuilderAndReleasesTemporaryIndex()throws Exception{
        AtomicReference<Thread> builderThread=new AtomicReference<>();
        Future<SearchEngine> building=null;
        try{
            SearchEngine reader;
            // Generic search holds its real index lock while waiting inside a translation pack.
            // Source-only reader construction must finish before that dependency is released.
            synchronized(app.translations.easyHindi){
                building=app.quranSearchWorker.submit(()->{builderThread.set(Thread.currentThread());return app.searchIndex();});
                await(()->blockedIn(builderThread.get(),EasyHindiStore.class,"surah"),60);
                Future<SearchEngine> source=app.readerWorker.submit(app::recitationSearchIndex);
                await(source::isDone,30);reader=source.get(2,TimeUnit.SECONDS);
                assertNull("The deliberately blocked multilingual index is still cold",app.search);
                assertSame(reader,app.recitationSearchIndex());
                SearchEngine.Response response=reader.searchRecitation("قل هو الله احد",16);
                assertEquals("Q:112:1",response.results.get(0).ayah.id);
                assertEquals(app.content.ayah("Q:112:1").arabic,response.results.get(0).ayah.arabic);
                assertEquals(Integer.valueOf(0),response.trace.get("gloss_bm25"));
                assertEquals(Integer.valueOf(0),response.trace.get("phonetic"));
                assertEquals("Q:112:1",reader.uniqueRecitation("قل هو الله أحد").ayah.id);
                assertNull("The Bismillah occurs at many positions",reader.uniqueRecitation("بسم الله الرحمن الرحيم"));
            }
            SearchEngine full=building.get(90,TimeUnit.SECONDS);
            assertNotSame(reader,full);
            assertSame("A ready generic index is reused for subsequent source-only lookups",full,app.recitationSearchIndex());
            assertNull("The temporary lightweight cache is released when the full index is ready",field(app,"recitationSearch"));
        }finally{if(building!=null&&!building.isDone())building.cancel(true);}
    }
    @Test public void unavailableTranslationsAndCancelledBuildCannotDisableArabicReader()throws Exception{
        app.translations.close();
        boolean translationFailed=false;
        try{app.translations.searchFields();}catch(IllegalStateException expected){translationFailed=true;}
        assertTrue("Fixture must expose a genuinely unavailable translation database",translationFailed);
        Future<?> cancelled=app.readerWorker.submit(()->{
            Thread.currentThread().interrupt();
            try{app.recitationSearchIndex();fail("An interrupted cold build must abort");}
            catch(CancellationException expected){}
            finally{Thread.interrupted();}
        });
        cancelled.get(10,TimeUnit.SECONDS);
        assertNull("Cancelled source construction must not publish a partial index",field(app,"recitationSearch"));
        Future<SearchEngine> first=app.readerWorker.submit(app::recitationSearchIndex);
        Future<SearchEngine> second=app.searchDetailsWorker.submit(app::recitationSearchIndex);
        SearchEngine reader=first.get(30,TimeUnit.SECONDS);
        assertSame("Concurrent cold readers share a single completed source index",reader,second.get(30,TimeUnit.SECONDS));
        assertNull("Source-only fallback must never start the failed multilingual builder",app.search);
        assertEquals("Q:1:6",reader.searchRecitation("اهدنا الصراط المستقيم",16).results.get(0).ayah.id);
        assertEquals("Q:1:6",app.recitationSearchIndex().searchRecitation("اهدنا الصراط المستقيم",16).results.get(0).ayah.id);
    }
    @Test public void sharedFullIndexSurvivesQueryCancellationAndKeepsReadinessNonblocking()throws Exception{
        Thread builder=app.searchIndexWorker.submit(Thread::currentThread).get(5,TimeUnit.SECONDS);
        CountDownLatch requested=new CountDownLatch(1),holdQuery=new CountDownLatch(1);
        Future<?> query=null;
        try{
            synchronized(app.translations.easyHindi){
                query=app.quranSearchWorker.submit(()->{
                    app.requestSearchIndex();requested.countDown();
                    try{holdQuery.await();}catch(InterruptedException interrupted){Thread.currentThread().interrupt();}
                });
                assertTrue("The query requests shared preparation without waiting for the builder",requested.await(5,TimeUnit.SECONDS));
                await(()->blockedIn(builder,EasyHindiStore.class,"surah"),60);
                assertNull(app.readySearchIndex());assertTrue(app.searchIndexPreparing());
                assertNull(app.searchIndexError());
                assertTrue("Cancel the individual query while its real shared builder is held",query.cancel(true));
                app.quranSearchWorker.submit(()->{}).get(5,TimeUnit.SECONDS);
                assertFalse("Query interruption never reaches the application-owned builder",builder.isInterrupted());
                assertTrue(app.searchIndexPreparing());
                app.searchDetailsWorker.submit(()->{
                    for(int request=0;request<32;request++){
                        app.requestSearchIndex();
                        assertNull(app.readySearchIndex());assertTrue(app.searchIndexPreparing());assertNull(app.searchIndexError());
                    }
                }).get(5,TimeUnit.SECONDS);
                assertTrue("Readiness polling and repeated requests leave the same actual build running",
                        blockedIn(builder,EasyHindiStore.class,"surah"));
                assertNull("A blocked shared build never publishes a partial index",app.search);
            }
            SearchEngine full=app.searchIndexWorker.submit(app::readySearchIndex).get(90,TimeUnit.SECONDS);
            assertNotNull("The shared build completes even though its initiating query was cancelled",full);
            assertSame(full,app.searchIndex());assertSame(full,app.readySearchIndex());
            assertFalse(app.searchIndexPreparing());assertNull(app.searchIndexError());
            assertEquals("Q:1:2",full.search("الحمد لله رب العالمين",16).results.get(0).ayah.id);
            for(String[] example:new String[][]{{"रहमान रहीन","Q:1:3"},{"rahman rakim","Q:1:3"},
                    {"नमजा सब्र","Q:2:45"},{"sbar namaz","Q:2:45"},{"namza sabr","Q:2:45"},
                    {"alhamdulilah","Q:1:2"},{"اهدنا الصطرا","Q:1:6"}}){
                SearchEngine.Response result=full.searchText(example[0],16);
                assertEquals(example[0],result.query);
                assertFalse("Missing corrected query "+example[0],result.results.isEmpty());
                SearchEngine.Result hit=result.results.get(0);
                assertEquals(example[0],example[1],hit.ayah.id);
                assertEquals(app.content.ayah(example[1]).arabic,hit.ayah.arabic);
                assertFalse(hit.reference||hit.match.phrase);
            }
            app.requestSearchIndex();assertFalse("A ready index does not schedule another build",app.searchIndexPreparing());
        }finally{holdQuery.countDown();if(query!=null&&!query.isDone())query.cancel(true);}
    }
    @Test public void failedSharedPreparationWaitsForExplicitRetryAndNeverPublishesPartialSource()throws Exception{
        Field cacheField=EasyHindiStore.class.getDeclaredField("cache");cacheField.setAccessible(true);
        @SuppressWarnings("unchecked") LinkedHashMap<Integer,ReadingAlignment> original=
                (LinkedHashMap<Integer,ReadingAlignment>)cacheField.get(app.translations.easyHindi);
        assertFalse(original.containsKey(2));GatedHindiCache gated=new GatedHindiCache(original);
        synchronized(app.translations.easyHindi){cacheField.set(app.translations.easyHindi,gated);}
        Thread builder=app.searchIndexWorker.submit(Thread::currentThread).get(5,TimeUnit.SECONDS);
        boolean previousVisible=app.activityVisible;
        try{
            app.requestSearchIndex();
            assertTrue("The shared worker enters the real uncached Hindi asset boundary",gated.entered.await(45,TimeUnit.SECONDS));
            builder.interrupt();gated.release.countDown();
            app.searchIndexWorker.submit(()->{}).get(10,TimeUnit.SECONDS);
            assertNull(app.readySearchIndex());assertFalse(app.searchIndexPreparing());
            String failure=app.searchIndexError();assertNotNull("A failed shared attempt is observable without a listener",failure);
            assertFalse("Interrupted preparation cannot publish an unread Hindi surah",gated.containsKey(2));
            app.activityVisible=true;
            assertFalse("This fixture permits ordinary foreground warmup",
                    ((android.app.ActivityManager)app.getSystemService(android.content.Context.ACTIVITY_SERVICE)).isLowRamDevice());
            Method warmup=QuranApp.class.getDeclaredMethod("scheduleSearchWarmup");warmup.setAccessible(true);warmup.invoke(app);
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1300));
            assertFalse("Passive foreground warmup must not retry a recorded failure",app.searchIndexPreparing());
            assertEquals(failure,app.searchIndexError());assertNull(app.readySearchIndex());
            assertFalse("Failure does not leave a self-retrying delayed warmup",(Boolean)field(app,"searchWarmPending"));
            synchronized(app.translations.easyHindi){
                app.requestSearchIndex();
                assertTrue("A new explicit request may retry",app.searchIndexPreparing());
                assertNull("Only the accepted retry clears the prior error",app.searchIndexError());
            }
            SearchEngine full=app.searchIndexWorker.submit(app::readySearchIndex).get(90,TimeUnit.SECONDS);
            assertNotNull(full);assertSame(full,app.search);assertNull(app.searchIndexError());assertFalse(app.searchIndexPreparing());
            assertEquals(app.content.ayah("Q:1:2").arabic,
                    full.search("الحمد لله رب العالمين",16).results.get(0).ayah.arabic);
        }finally{
            gated.release.countDown();app.activityVisible=previousVisible;
            synchronized(app.translations.easyHindi){cacheField.set(app.translations.easyHindi,original);}
        }
    }
    @Test public void rejectedSharedPreparationIsRecordedWithoutThrowingOnTheCaller()throws Exception{
        app.searchIndexWorker.shutdownNow();
        assertTrue(app.searchIndexWorker.awaitTermination(5,TimeUnit.SECONDS));
        app.requestSearchIndex();
        assertNull(app.readySearchIndex());assertFalse(app.searchIndexPreparing());
        String failure=app.searchIndexError();assertNotNull(failure);
        app.requestSearchIndex();
        assertEquals("An explicit retry on a stopped executor stays a bounded recorded failure",failure,app.searchIndexError());
        assertFalse(app.searchIndexPreparing());assertNull(app.search);
    }
    @Test public void cancelledRealTranslationWarmupDoesNotPublishAnUnreadHindiSurah()throws Exception{
        // Gate a real cache miss after all archived translation fields and Fatiha have
        // already been read. The pipeline itself, its SQL rows and JSON assets remain real.
        Field cacheField=EasyHindiStore.class.getDeclaredField("cache");cacheField.setAccessible(true);
        @SuppressWarnings("unchecked") LinkedHashMap<Integer,ReadingAlignment> original=
                (LinkedHashMap<Integer,ReadingAlignment>)cacheField.get(app.translations.easyHindi);
        assertFalse("Fixture begins with the large Surah 2 pack uncached",original.containsKey(2));
        GatedHindiCache gated=new GatedHindiCache(original);
        synchronized(app.translations.easyHindi){cacheField.set(app.translations.easyHindi,gated);}
        AtomicReference<Thread> builder=new AtomicReference<>();Future<SearchEngine> building=null;
        try{
            building=app.quranSearchWorker.submit(()->{builder.set(Thread.currentThread());return app.searchIndex();});
            assertTrue("Real translation warmup reached the Surah 2 cache miss",gated.entered.await(45,TimeUnit.SECONDS));
            builder.get().interrupt();gated.release.countDown();
            try{building.get(5,TimeUnit.SECONDS);fail("Interrupted warmup must abort rather than publish an index");}
            catch(ExecutionException expected){assertTrue(expected.getCause() instanceof CancellationException);}
            assertNull("A cancelled complete-search build never reaches the shared cache",app.search);
            assertFalse("Interruption before JSON loading does not populate the Hindi cache",gated.containsKey(2));
            ReadingAlignment retry=app.searchDetailsWorker.submit(()->app.translations.easyHindi.surah(2)).get(30,TimeUnit.SECONDS);
            assertEquals("A later normal request still validates every original Hindi row",286,retry.texts().size());
            assertFalse(retry.text(1).isEmpty());
            assertTrue("Only the fully validated retry is cached",gated.containsKey(2));
        }finally{
            gated.release.countDown();if(building!=null&&!building.isDone())building.cancel(true);
            synchronized(app.translations.easyHindi){cacheField.set(app.translations.easyHindi,original);}
        }
    }
    @Test public void realHindiJsonCanCancelInsideParsingWithoutChangingNormalParserOutput()throws Exception{
        String archived=ContentStore.asset(app,"easy-hindi/002.json");AtomicInteger values=new AtomicInteger();
        boolean cancelled=false;
        try{
            new org.json.JSONObject(new ReadingAlignment.InterruptibleJsonTokener(archived){
                @Override public Object nextValue()throws org.json.JSONException{
                    if(values.incrementAndGet()==128)Thread.currentThread().interrupt();
                    return super.nextValue();
                }
            });
        }catch(CancellationException expected){
            cancelled=true;assertTrue("Cancellation preserves the caller's interrupt signal",Thread.currentThread().isInterrupted());
        }finally{Thread.interrupted();}
        assertTrue("The real nested parser, not just its entry point, observes cancellation",cancelled&&values.get()>=128);
        String ordinary=new org.json.JSONObject(archived).toString();
        String interruptible=new org.json.JSONObject(new ReadingAlignment.InterruptibleJsonTokener(archived)).toString();
        assertEquals("Every original JSON value and field order retains standard Android parser semantics",
                ReadingAlignment.sha256(ordinary.getBytes(StandardCharsets.UTF_8)),
                ReadingAlignment.sha256(interruptible.getBytes(StandardCharsets.UTF_8)));
    }
    private static final class GatedHindiCache extends LinkedHashMap<Integer,ReadingAlignment>{
        final CountDownLatch entered=new CountDownLatch(1),release=new CountDownLatch(1);
        private final AtomicBoolean gated=new AtomicBoolean();
        GatedHindiCache(Map<Integer,ReadingAlignment> original){super(3,.75f,true);putAll(original);}
        @Override protected boolean removeEldestEntry(Map.Entry<Integer,ReadingAlignment> eldest){return size()>2;}
        @Override public ReadingAlignment get(Object number){
            if(Integer.valueOf(2).equals(number)&&gated.compareAndSet(false,true)){
                entered.countDown();
                try{release.await();}catch(InterruptedException interrupted){Thread.currentThread().interrupt();}
            }
            return super.get(number);
        }
    }
    private interface Condition{boolean ready()throws Exception;}
    private static void await(Condition condition,int seconds)throws Exception{
        long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(seconds);
        while(!condition.ready()&&System.nanoTime()<until){Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(10));Thread.sleep(10);}
        assertTrue("Asynchronous source operation completed before its deadline",condition.ready());
    }
    private static boolean blockedIn(Thread thread,Class<?> owner,String method){
        if(thread==null||thread.getState()!=Thread.State.BLOCKED)return false;
        for(StackTraceElement frame:thread.getStackTrace())if(owner.getName().equals(frame.getClassName())&&method.equals(frame.getMethodName()))return true;
        return false;
    }
    private static Object field(Object object,String name)throws Exception{Field field=object.getClass().getDeclaredField(name);field.setAccessible(true);return field.get(object);}
}

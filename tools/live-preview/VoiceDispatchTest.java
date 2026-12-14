package com.aaris.quran;

import static org.junit.Assert.*;
import android.Manifest;
import android.app.Dialog;
import android.os.Bundle;
import android.os.Looper;
import android.speech.RecognitionSupport;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.CheckBox;
import android.widget.TextView;
import com.aaris.quran.core.Ayah;
import com.aaris.quran.core.SearchEngine;
import com.aaris.quran.core.UnifiedQuery;
import com.aaris.quran.core.VoiceDispatchQueue;
import com.aaris.quran.core.VoiceTranscript;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.After;
import org.junit.Before;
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
import org.robolectric.shadows.ShadowSpeechRecognizer;

/** Actual Activity, source stores and search workers; only recognized-text callbacks are supplied. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=35,application=QuranApp.class,qualifiers="w412dp-h892dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
public final class VoiceDispatchTest {
    private QuranApp app;
    @Before public void ready() throws Exception {
        app=(QuranApp)RuntimeEnvironment.getApplication();AtomicBoolean ready=new AtomicBoolean();app.ready(()->ready.set(true));
        await(()->ready.get()&&!app.hadithLoading,90);assertNull(app.loadError);assertNotNull(app.hadithLoadError,app.hadith);
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO);
        ShadowSpeechRecognizer.setIsOnDeviceRecognitionAvailable(true);
        app.getSharedPreferences("voice_session",0).edit().clear().putString("language","ar")
            .putInt("provider_policy",1).putBoolean("auto_language",false).commit();
    }

    @After public void closeTestApplication() throws Exception {
        if(app==null)return;
        app.main.removeCallbacksAndMessages(null);
        List<ExecutorService> workers=new ArrayList<>();
        for(Field f:QuranApp.class.getDeclaredFields())if(ExecutorService.class.isAssignableFrom(f.getType())){
            f.setAccessible(true);ExecutorService worker=(ExecutorService)f.get(app);
            if(worker!=null){workers.add(worker);worker.shutdownNow();}
        }
        for(ExecutorService worker:workers)assertTrue("Test-owned worker stopped",worker.awaitTermination(15,TimeUnit.SECONDS));
        app.main.removeCallbacksAndMessages(null);
        if(app.audio!=null)app.audio.close();
        if(app.hadith!=null)app.hadith.close();
        if(app.translations!=null)app.translations.close();
        if(app.content!=null)app.content.close();
        if(app.learning!=null)app.learning.close();
        app.search=null;
        // Every test owns a complete Application, including its copied source packs.
        try(java.util.stream.Stream<java.nio.file.Path> paths=java.nio.file.Files.walk(app.getFilesDir().toPath())){
            for(java.nio.file.Path path:(Iterable<java.nio.file.Path>)paths.sorted(java.util.Comparator.reverseOrder())::iterator)java.nio.file.Files.deleteIfExists(path);
        }
    }

    @Test public void mutedPhoneDoesNotPretendToBeListening() throws Exception {
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            host.create().start().resume().visible();pump(30);MainActivity activity=host.get();
            invoke(activity,"searchScreen");
            android.media.AudioManager audio=activity.getSystemService(android.media.AudioManager.class);
            audio.setMicrophoneMute(true);
            try {
                invoke(activity,"voiceSearch");pump(0);
                assertEquals(PersistentVoiceController.State.UNAVAILABLE,field(activity,"voiceState"));
                assertTrue(((String)field(activity,"voiceDetail")).contains("muted"));
            } finally {audio.setMicrophoneMute(false);}
            invoke(activity,"voiceSearch");readyProvider();
            assertTrue(((PersistentVoiceController)field(activity,"voiceController")).isEnabled());
        }
    }

    @Test public void liveArabicPartialReachesSearchAndAyahBeforeFinal() throws Exception {
        app.getSharedPreferences("voice_session",0).edit().putString("language","hi-IN").putBoolean("auto_language",true).commit();
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            host.create().start().resume().visible();pump(30);MainActivity activity=host.get();
            invoke(activity,"searchScreen");invoke(activity,"voiceSearch");pump(0);
            SpeechRecognizer engine=ShadowSpeechRecognizer.getLatestSpeechRecognizer();
            ShadowSpeechRecognizer provider=Shadows.shadowOf(engine);
            provider.triggerSupportResult(new RecognitionSupport.Builder()
                .setInstalledOnDeviceLanguages(Arrays.asList("hi-IN","ar-SA")).build());pump(0);
            assertEquals("ar-SA",provider.getLastRecognizerIntent().getStringExtra(RecognizerIntent.EXTRA_LANGUAGE));
            assertTrue(provider.getLastRecognizerIntent().getBooleanExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS,false));
            provider.triggerOnReadyForSpeech(new Bundle());pump(0);
            String phrase="الحمد لله رب العالمين";
            Bundle partial=new Bundle();
            partial.putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION,new ArrayList<>(Collections.singletonList(phrase)));
            provider.triggerOnPartialResults(partial);pump(15);
            assertEquals(phrase,((EditText)field(activity,"searchField")).getText().toString());
            await(()->!((List<?>)field(activity,"quranHits")).isEmpty(),45);
            assertEquals("Q:1:2",((SearchEngine.Result)((List<?>)field(activity,"quranHits")).get(0)).ayah.id);
            assertTrue(((PersistentVoiceController)field(activity,"voiceController")).isEnabled());
            invoke(activity,"stopVoice");
        }
    }

    @Test public void coldSourcePreviewKeepsLiveQueueMovingAndFullResultsUseTheLatestQuery() throws Exception {
        // Hold only shared preparation. Real source retrieval, speech callbacks, rendering
        // and the eventual full multilingual constructor all remain active production code.
        try(WorkerBlock preparation=new WorkerBlock(app.searchIndexWorker,120);
                ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            host.create().start().resume().visible();pump(30);MainActivity activity=host.get();
            invoke(activity,"searchScreen");invoke(activity,"voiceSearch");readyProvider();
            ShadowSpeechRecognizer provider=Shadows.shadowOf(ShadowSpeechRecognizer.getLatestSpeechRecognizer());
            VoiceDispatchQueue queue=(VoiceDispatchQueue)field(activity,"voiceDispatchQueue");
            for(String[] phrase:new String[][]{{"الحمد لله رب العالمين","Q:1:2"},{"اهدنا الصراط المستقيم","Q:1:6"}}){
                Bundle partial=new Bundle();partial.putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION,
                    new ArrayList<>(Collections.singletonList(phrase[0])));
                provider.triggerOnPartialResults(partial);pump(15);
                await(()->firstQuran(activity,phrase[1])&&!queue.isBusy()&&!queue.hasPending()
                    &&field(activity,"searchTimeout")==null,45);
                assertEquals(phrase[0],((EditText)field(activity,"searchField")).getText().toString());
                assertNull("Preview does not wait for the held multilingual constructor",app.search);
                assertTrue(app.searchIndexPreparing());
                assertNotNull("Exactly the current round continues waiting for full results",field(activity,"searchIndexReadyCheck"));
                assertTrue(((String)field(activity,"renderedSearchSummary")).contains("More languages are preparing"));
                SearchEngine.Result result=(SearchEngine.Result)((List<?>)field(activity,"quranHits")).get(0);
                assertEquals(app.content.ayah(phrase[1]).arabic,result.ayah.arabic);
            }
            Bundle reference=new Bundle();reference.putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION,
                new ArrayList<>(Arrays.asList("2:255","two fifty five")));
            provider.triggerOnPartialResults(reference);pump(15);
            await(()->firstQuran(activity,"Q:2:255")&&!queue.isBusy()&&!queue.hasPending()
                &&field(activity,"searchTimeout")==null,30);
            assertNull("A mixed reference/free-text hypothesis must still resolve its direct source while cold",app.search);
            // Readiness is background preparation, not an unbounded active query or a busy
            // speech ticket. Advancing past the unchanged20s query deadline preserves it.
            pump(21000);
            assertTrue(firstQuran(activity,"Q:2:255"));
            assertFalse(((TextView)field(activity,"searchStatus")).isClickable());
            assertFalse(queue.isBusy());

            // Typed ALL keeps its honest cross-corpus ranking: exact Hadith quotations can
            // fill the page before a source-normalized Quran match. The available corpus
            // must remain discoverable even while only shared preparation is outstanding.
            ((EditText)field(activity,"searchField")).setText("الحمد لله رب العالمين");pump(150);
            await(()->field(activity,"searchTimeout")==null
                &&findText(activity.getWindow().getDecorView(),"Show Quran matches")!=null,30);
            assertNull(app.search);
            TextView quran=findText(activity.getWindow().getDecorView(),"Show Quran matches");
            assertNotNull(quran);quran.performClick();
            await(()->firstQuran(activity,"Q:1:2")&&field(activity,"searchTimeout")==null,30);
            // The selected scope and a different-language query supersede both previews.
            ((EditText)field(activity,"searchField")).setText("parents kindness");pump(150);
            assertEquals(UnifiedQuery.QURAN,field(activity,"searchScope"));
            preparation.release();
            await(()->app.readySearchIndex()!=null&&field(activity,"searchCancellation")==null
                &&firstQuran(activity,"Q:17:23"),90);
            assertEquals("parents kindness",((EditText)field(activity,"searchField")).getText().toString());
            assertNull(field(activity,"searchIndexReadyCheck"));
            assertFalse(((String)field(activity,"renderedSearchSummary")).contains("preparing"));
            assertEquals(app.content.ayah("Q:17:23").arabic,
                ((SearchEngine.Result)((List<?>)field(activity,"quranHits")).get(0)).ayah.arabic);
        }
    }

    @Test public void failedColdPreparationKeepsSourceAndExplicitRetryCannotResurrectClosedSearch() throws Exception {
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            host.create().start().resume().visible();pump(30);MainActivity activity=host.get();
            invoke(activity,"searchScreen");
            View quran=findDescription(activity.getWindow().getDecorView(),"Quran");assertNotNull(quran);quran.performClick();
            // A real unavailable translation pack is allowed to fail full search, while
            // the independent original Arabic source remains usable and unchanged.
            app.translations.close();
            ((EditText)field(activity,"searchField")).setText("الحمد لله رب العالمين");pump(150);
            await(()->firstQuran(activity,"Q:1:2")&&field(activity,"searchCancellation")==null
                &&((TextView)field(activity,"searchStatus")).isClickable(),45);
            assertNotNull(app.searchIndexError());assertNull(app.search);assertFalse(app.searchIndexPreparing());
            assertNull(field(activity,"searchIndexReadyCheck"));
            String failure=app.searchIndexError();pump(21000);
            assertEquals("A poll or passive warmup cannot retry a failed build",failure,app.searchIndexError());
            assertFalse(app.searchIndexPreparing());assertTrue(firstQuran(activity,"Q:1:2"));

            app.translations=new TranslationStore(app);
            ((TextView)field(activity,"searchStatus")).performClick();pump(150);
            await(()->app.searchIndexPreparing()||app.readySearchIndex()!=null,10);
            invoke(activity,"open",new Class<?>[]{int.class,int.class},25,32);pump(30);
            assertFalse((Boolean)field(activity,"searching"));
            assertNull(field(activity,"searchIndexReadyCheck"));assertNull(field(activity,"searchCancellation"));
            await(()->app.readySearchIndex()!=null,90);pump(500);
            assertFalse("A late shared index cannot reopen a search after manual navigation",(Boolean)field(activity,"searching"));
            assertEquals(25,field(activity,"readerSurah"));
            assertNull(field(activity,"searchIndexReadyCheck"));
            assertNull(app.searchIndexError());
        }
    }

    private static boolean firstQuran(MainActivity activity,String id)throws Exception{
        List<?> hits=(List<?>)field(activity,"quranHits");
        return !hits.isEmpty()&&id.equals(((SearchEngine.Result)hits.get(0)).ayah.id);
    }

    @Test public void readerShowsProviderPrimaryImmediatelyWhileLookupWaitsAndSpansRemainAlternatives() throws Exception {
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            host.create().start().resume().visible();pump(30);MainActivity activity=host.get();
            invoke(activity,"open",new Class<?>[]{int.class,int.class},1,2);pump(30);
            invoke(activity,"voiceSearch");readyProvider();
            String source=app.content.ayah("Q:1:2").arabic;
            QuranText verse=(QuranText)((Map<?,?>)field(activity,"readerVerses")).get("Q:1:2");
            String primary="الحمد لله رب العلمين",alternative="الحمد لله رب العالمين";
            Bundle partial=new Bundle();
            partial.putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION,new ArrayList<>(Collections.singletonList(primary)));
            partial.putParcelableArrayList(SpeechRecognizer.RESULTS_ALTERNATIVES,new ArrayList<>(Collections.singletonList(
                new android.speech.AlternativeSpans(Collections.singletonList(new android.speech.AlternativeSpan(
                    primary.indexOf("العلمين"),primary.length(),Collections.singletonList("العالمين")))))));
            VoiceDock dock=(VoiceDock)field(activity,"voiceDock");
            try(WorkerBlock block=new WorkerBlock((ExecutorService)field(activity,"voiceWorker"))){
                Shadows.shadowOf(ShadowSpeechRecognizer.getLatestSpeechRecognizer()).triggerOnPartialResults(partial);pump(15);
                assertEquals("Heard text is responsive even under source-worker backpressure",primary,field(activity,"voiceHeardText"));
                TextView heard=(TextView)field(dock,"heard");
                assertTrue(heard.getText().toString().contains("Hearing: "+primary));
                assertEquals("The recognizer cannot rewrite the displayed Quran",source,verse.getText().toString());
                assertFalse((Boolean)field(activity,"voiceHeardFinal"));
                block.release();
            }
            VoiceDispatchQueue queue=(VoiceDispatchQueue)field(activity,"voiceDispatchQueue");
            await(()->!queue.isBusy()&&!queue.hasPending(),45);
            assertTrue("Provider span wording reaches bounded retrieval hypotheses",((List<?>)field(activity,"voiceHypotheses")).contains(alternative));
            assertEquals(primary,field(activity,"voiceHeardText"));
            assertEquals(source,verse.getText().toString());
            Shadows.shadowOf(ShadowSpeechRecognizer.getLatestSpeechRecognizer()).triggerOnResults(partial);pump(15);
            assertTrue("Finality is visible without replacing the primary",(Boolean)field(activity,"voiceHeardFinal"));
            assertEquals(primary,field(activity,"voiceHeardText"));
            invoke(activity,"stopVoice");
            assertEquals("",field(activity,"voiceHeardText"));
            assertEquals("",((TextView)field(dock,"heard")).getText().toString());
        }
    }

    @Test public void speechBurstKeepsOneSearchAndDeliversNewestFinalWithoutCancelChurn() throws Exception {
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            host.create().start().resume().visible();pump(30);MainActivity activity=host.get();
            invoke(activity,"searchScreen");invoke(activity,"voiceSearch");readyProvider();
            PersistentVoiceController voice=(PersistentVoiceController)field(activity,"voiceController");
            PersistentVoiceController.Listener listener=(PersistentVoiceController.Listener)field(voice,"listener");
            VoiceDispatchQueue queue=(VoiceDispatchQueue)field(activity,"voiceDispatchQueue");
            CountDownLatch workersEntered=new CountDownLatch(2),release=new CountDownLatch(1);
            Runnable block=()->{workersEntered.countDown();try{release.await(30,TimeUnit.SECONDS);}catch(InterruptedException e){Thread.currentThread().interrupt();}};
            Future<?> first=app.searchWorker.submit(block),second=app.quranSearchWorker.submit(block);
            try{
                assertTrue(workersEntered.await(20,TimeUnit.SECONDS));
                VoiceTranscript words=new VoiceTranscript();
                listener.onTranscript(words.accept(1,Collections.singletonList("إنما"),false,0));pump(150);
                assertTrue(queue.isBusy());int generation=((AtomicInteger)field(activity,"searchGeneration")).get();
                Future<?> retrieval=(Future<?>)field(activity,"searchTask");assertNotNull(retrieval);
                String[] expanding={"إنما الأعمال","إنما الأعمال بالنيات","إنما الأعمال بالنيات وإنما", "إنما الأعمال بالنيات وإنما لكل", "إنما الأعمال بالنيات وإنما لكل امرئ"};
                for(int i=0;i<expanding.length;i++){
                    listener.onTranscript(words.accept(1,Collections.singletonList(expanding[i]),false,200+i*100));pump(100);
                }
                String latest=expanding[expanding.length-1];
                listener.onTranscript(words.accept(1,Collections.singletonList(latest),true,900));pump(0);
                assertTrue(queue.hasPending());assertFalse("An in-progress corpus search survives speech revisions",retrieval.isCancelled());
                assertEquals("Heard words remain live while source retrieval is busy",latest,((EditText)field(activity,"searchField")).getText().toString());
                assertEquals("Burst revisions do not start/cancel a search per word",generation,((AtomicInteger)field(activity,"searchGeneration")).get());
                release.countDown();first.get(20,TimeUnit.SECONDS);second.get(20,TimeUnit.SECONDS);
                await(()->!queue.isBusy()&&!queue.hasPending(),60);
                assertEquals(latest,((EditText)field(activity,"searchField")).getText().toString());
                assertEquals("One original plus one latest retrieval",generation+1,((AtomicInteger)field(activity,"searchGeneration")).get());
            }finally{release.countDown();}
        }
    }

    @Test public void searchOpenedByVoiceKeepsItsTicketAndStopDiscardsPendingWork() throws Exception {
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class);
            WorkerBlock blocked=new WorkerBlock(app.searchDetailsWorker)){
            host.create().start().resume().visible();pump(30);MainActivity activity=host.get();
            invoke(activity,"voiceSearch");readyProvider();
            // The user can open a passage while the persistent microphone remains in search mode.
            set(activity,"voiceFollowMode",false);
            PersistentVoiceController.Listener listener=(PersistentVoiceController.Listener)field(field(activity,"voiceController"),"listener");
            VoiceDispatchQueue queue=(VoiceDispatchQueue)field(activity,"voiceDispatchQueue");
            VoiceTranscript words=new VoiceTranscript();
            listener.onTranscript(words.accept(1,Collections.singletonList("2:255"),true,0));pump(0);
            assertTrue((Boolean)field(activity,"searching"));
            assertTrue("Search-screen construction must not reset its own active speech ticket",queue.isBusy());
            long oldTicket=(Long)field(activity,"voiceSearchTicket");assertTrue(oldTicket>0);
            int activeGeneration=((AtomicInteger)field(activity,"searchGeneration")).get();
            Future<?> reference=(Future<?>)field(activity,"quranSearchTask");assertNotNull(reference);assertFalse(reference.isDone());
            listener.onTranscript(words.accept(2,Arrays.asList("2:256","2:255"),false,100));pump(50);
            assertTrue("New speech waits behind the deliberately held real reference worker",queue.hasPending());
            assertTrue(queue.isActive(oldTicket));assertFalse(reference.isDone());
            assertEquals("Pending speech does not replace the active generation",activeGeneration,((AtomicInteger)field(activity,"searchGeneration")).get());
            String heardBeforeStop=((EditText)field(activity,"searchField")).getText().toString();
            invoke(activity,"stopVoice");pump(0);
            assertFalse(queue.isBusy());assertFalse(queue.hasPending());
            assertTrue("Stop cancels the earlier reference request",reference.isCancelled());
            blocked.release();
            invoke(activity,"completeVoiceDispatch",new Class<?>[]{long.class},oldTicket);pump(500);
            assertFalse("An obsolete result cannot resurrect a stopped microphone",((PersistentVoiceController)field(activity,"voiceController")).isEnabled());
            listener.onTranscript(words.accept(2,Collections.singletonList("2:257"),true,1000));pump(0);
            assertEquals("Stop preserves text already heard but rejects later voice updates",heardBeforeStop,((EditText)field(activity,"searchField")).getText().toString());
        }
    }

    @Test public void manualBackClearsPendingSpeechWithoutTurningTheMicrophoneOff() throws Exception {
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            host.create().start().resume().visible();pump(30);MainActivity activity=host.get();
            invoke(activity,"searchScreen");invoke(activity,"voiceSearch");readyProvider();
            PersistentVoiceController voice=(PersistentVoiceController)field(activity,"voiceController");
            PersistentVoiceController.Listener listener=(PersistentVoiceController.Listener)field(voice,"listener");
            VoiceDispatchQueue queue=(VoiceDispatchQueue)field(activity,"voiceDispatchQueue");
            VoiceTranscript words=new VoiceTranscript();
            listener.onTranscript(words.accept(1,Collections.singletonList("إنما الأعمال"),false,0));
            assertTrue(queue.hasPending());
            activity.onBackPressed();pump(500);
            assertTrue("Manual navigation preserves the user's on switch",voice.isEnabled());
            assertFalse("Previously queued words cannot reopen search after Back",(Boolean)field(activity,"searching"));
            assertFalse(queue.hasPending());assertFalse(queue.isBusy());
        }
    }

    @Test public void repeatingTheSameWordsCanRetryAnActualSearchTimeout() throws Exception {
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class);
            WorkerBlock blocked=new WorkerBlock(app.searchDetailsWorker)){
            host.create().start().resume().visible();pump(30);MainActivity activity=host.get();
            invoke(activity,"searchScreen");invoke(activity,"voiceSearch");readyProvider();
            PersistentVoiceController.Listener listener=(PersistentVoiceController.Listener)field(field(activity,"voiceController"),"listener");
            VoiceDispatchQueue queue=(VoiceDispatchQueue)field(activity,"voiceDispatchQueue");
            try{
                VoiceTranscript words=new VoiceTranscript();
                listener.onTranscript(words.accept(1,Collections.singletonList("2:255"),true,0));pump(0);
                int before=((AtomicInteger)field(activity,"searchGeneration")).get();
                Future<?> reference=(Future<?>)field(activity,"quranSearchTask");assertNotNull(reference);assertFalse(reference.isDone());
                Runnable timeout=(Runnable)field(activity,"searchTimeout");assertNotNull(timeout);timeout.run();pump(0);
                assertFalse(queue.isBusy());assertFalse(queue.hasPending());
                assertTrue("The actual timed-out request was canceled",reference.isCancelled());
                listener.onTranscript(words.accept(2,Collections.singletonList("2:255"),true,6001));pump(0);
                assertTrue("Repeated speech is eligible after a failed retrieval",queue.isBusy());
                assertEquals(before+1,((AtomicInteger)field(activity,"searchGeneration")).get());
                blocked.release();
                await(()->!queue.isBusy()&&!queue.hasPending()&&!((List<?>)field(activity,"quranHits")).isEmpty(),30);
                assertEquals("The repeated reference actually completes after recovery","Q:2:255",((SearchEngine.Result)((List<?>)field(activity,"quranHits")).get(0)).ayah.id);
            }finally{blocked.release();invoke(activity,"stopVoice");}
        }
    }

    @Test public void correctedPartialRestoresCompletedResultsAndShareWithoutAnotherLookup() throws Exception {
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            host.create().start().resume().visible();pump(30);MainActivity activity=host.get();
            invoke(activity,"searchScreen");invoke(activity,"voiceSearch");readyProvider();
            PersistentVoiceController.Listener listener=(PersistentVoiceController.Listener)field(field(activity,"voiceController"),"listener");
            VoiceDispatchQueue queue=(VoiceDispatchQueue)field(activity,"voiceDispatchQueue");
            VoiceTranscript words=new VoiceTranscript();
            listener.onTranscript(words.accept(1,Collections.singletonList("2:255"),true,0));pump(0);
            await(()->!queue.isBusy()&&!queue.hasPending()&&!((List<?>)field(activity,"quranHits")).isEmpty(),60);
            int generation=((AtomicInteger)field(activity,"searchGeneration")).get();
            View screen=activity.getWindow().getDecorView();
            TextView status=(TextView)field(activity,"searchStatus");assertNotNull(status);
            assertEquals("Direct references display their resolved source location","Quran · 2:255",status.getText().toString());
            assertSame("The completed reference status belongs to the visible search screen",status,findText(screen,"Quran · 2:255"));
            String completedStatus=status.getText().toString();
            View share=findDescription(screen,"Share search results as PDF");assertNotNull(share);
            assertNull(field(activity,"activeDialog"));

            // A new utterance after a long pause first mishears B, then corrects back to A
            // before its settle timer. The queue correctly skips a second retrieval of A.
            listener.onTranscript(words.accept(2,Collections.singletonList("2:256"),false,6001));pump(0);
            assertTrue(queue.hasPending());
            assertEquals("2:256",((EditText)field(activity,"searchField")).getText().toString());
            boolean markedProvisional=status.getText().toString().contains("Updating");
            share.performClick();
            boolean blockedStaleShare=field(activity,"activeDialog")==null;
            listener.onTranscript(words.accept(2,Collections.singletonList("2:255"),true,6050));pump(250);

            assertFalse(queue.isBusy());assertFalse(queue.hasPending());
            assertEquals("Correction to completed words needs no redundant corpus lookup",generation,((AtomicInteger)field(activity,"searchGeneration")).get());
            List<?> hits=(List<?>)field(activity,"quranHits");
            assertEquals("The displayed completed snapshot must remain actionable after B→A deduplication",1,hits.size());
            assertEquals("Q:2:255",((SearchEngine.Result)hits.get(0)).ayah.id);
            assertTrue("Retained cards disclose their provisional query mismatch",markedProvisional);
            assertTrue("Old A records cannot be shared under provisional B",blockedStaleShare);
            assertEquals("Corrected words restore the completed status",completedStatus,status.getText().toString());
            share.performClick();Dialog dialog=(Dialog)field(activity,"activeDialog");
            assertNotNull("The real Share button opens the retained source records",dialog);assertTrue(dialog.isShowing());
            assertNotNull(findText(dialog.getWindow().getDecorView(),"Share PDF · 1 records"));
            dialog.dismiss();pump(0);

            // A later page can fail within the same result generation. Its real retry UI
            // must retain ownership of the status through another provisional correction.
            invoke(activity,"offerSearchRetry",new Class<?>[]{TextView.class,int.class,String.class},status,generation,"Search took too long.");
            String retryStatus=status.getText().toString();assertTrue(status.isClickable());
            listener.onTranscript(words.accept(3,Collections.singletonList("2:256"),false,12051));pump(0);
            listener.onTranscript(words.accept(3,Collections.singletonList("2:255"),true,12100));pump(250);
            assertEquals("Voice correction cannot hide an existing retry/error message",retryStatus,status.getText().toString());
            assertTrue(status.performClick());
            assertEquals("The retained retry action still starts retrieval",generation+1,((AtomicInteger)field(activity,"searchGeneration")).get());
            await(()->!((List<?>)field(activity,"quranHits")).isEmpty()&&!status.isClickable(),60);
        }
    }

    @Test public void rotationKeepsTheNewestHeardQueryBeforeItsDispatchTimer() throws Exception {
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            host.create().start().resume().visible();pump(30);MainActivity activity=host.get();
            invoke(activity,"searchScreen");invoke(activity,"voiceSearch");readyProvider();
            PersistentVoiceController.Listener listener=(PersistentVoiceController.Listener)field(field(activity,"voiceController"),"listener");
            VoiceDispatchQueue queue=(VoiceDispatchQueue)field(activity,"voiceDispatchQueue");
            VoiceTranscript words=new VoiceTranscript();
            listener.onTranscript(words.accept(1,Collections.singletonList("2:255"),true,0));pump(0);
            await(()->!queue.isBusy()&&!queue.hasPending()&&!((List<?>)field(activity,"quranHits")).isEmpty(),60);
            listener.onTranscript(words.accept(2,Collections.singletonList("2:256"),false,6001));pump(0);
            assertTrue(queue.hasPending());assertEquals("2:255",field(activity,"searchQuery"));
            assertEquals("2:256",((EditText)field(activity,"searchField")).getText().toString());

            host.recreate();pump(30);MainActivity restored=host.get();
            assertEquals("Rotation preserves the text the user actually saw", "2:256",((EditText)field(restored,"searchField")).getText().toString());
            assertTrue("Only the retained live intent resumes the microphone",((PersistentVoiceController)field(restored,"voiceController")).isEnabled());
            await(()->!((List<?>)field(restored,"quranHits")).isEmpty(),60);
            assertEquals("Q:2:256",((SearchEngine.Result)((List<?>)field(restored,"quranHits")).get(0)).ayah.id);
        }
    }

    @Test public void foregroundReturnRetrievesTheNewestHeardQueryWithoutNewSpeech() throws Exception {
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            host.create().start().resume().visible();pump(30);MainActivity activity=host.get();
            invoke(activity,"searchScreen");invoke(activity,"voiceSearch");readyProvider();
            PersistentVoiceController.Listener listener=(PersistentVoiceController.Listener)field(field(activity,"voiceController"),"listener");
            VoiceDispatchQueue queue=(VoiceDispatchQueue)field(activity,"voiceDispatchQueue");
            VoiceTranscript words=new VoiceTranscript();
            listener.onTranscript(words.accept(1,Collections.singletonList("2:255"),true,0));pump(0);
            await(()->!queue.isBusy()&&!queue.hasPending()&&!((List<?>)field(activity,"quranHits")).isEmpty(),60);
            int generation=((AtomicInteger)field(activity,"searchGeneration")).get();
            listener.onTranscript(words.accept(2,Collections.singletonList("2:256"),false,6001));pump(0);
            assertTrue(queue.hasPending());
            host.pause();pump(0);
            assertFalse("The obsolete dispatch ticket is cancelled while backgrounded",queue.hasPending());
            assertEquals("Backgrounding does not launch retrieval",generation,((AtomicInteger)field(activity,"searchGeneration")).get());
            host.resume();pump(0);
            assertEquals("Foreground return submits the already-heard visible query once",generation+1,((AtomicInteger)field(activity,"searchGeneration")).get());
            await(()->!((List<?>)field(activity,"quranHits")).isEmpty(),60);
            assertEquals("2:256",((EditText)field(activity,"searchField")).getText().toString());
            assertEquals("Q:2:256",((SearchEngine.Result)((List<?>)field(activity,"quranHits")).get(0)).ayah.id);
            assertFalse(((TextView)field(activity,"searchStatus")).getText().toString().contains("Updating"));
            int completed=((AtomicInteger)field(activity,"searchGeneration")).get();
            host.pause().resume();pump(0);
            assertEquals("A settled query is not searched again on every resume",completed,((AtomicInteger)field(activity,"searchGeneration")).get());
        }
    }

    @Test public void rotationKeepsSelectedHadithOnlyForItsOwningQuery() throws Exception {
        await(()->!app.hadithLoading,90);assertNotNull(app.hadith);
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            host.create().start().resume().visible();pump(30);MainActivity activity=host.get();
            invoke(activity,"searchScreen");
            ((EditText)field(activity,"searchField")).setText("Bukhari 1");pump(150);
            await(()->!((List<?>)field(activity,"hadithHits")).isEmpty(),60);
            CheckBox selection=(CheckBox)findText(activity.getWindow().getDecorView(),"Select for PDF");
            assertNotNull(selection);selection.performClick();assertTrue(selection.isChecked());
            Set<?> selected=(Set<?>)field(activity,"selectedHadith");assertEquals(1,selected.size());
            String recordId=(String)selected.iterator().next();
            host.recreate();pump(30);MainActivity restored=host.get();
            assertTrue("Rotation retains selections belonging to the restored query",((Set<?>)field(restored,"selectedHadith")).contains(recordId));
            await(()->!((List<?>)field(restored,"hadithHits")).isEmpty(),60);
            CheckBox restoredSelection=(CheckBox)findText(restored.getWindow().getDecorView(),"Select for PDF");
            assertNotNull(restoredSelection);assertTrue(restoredSelection.isChecked());
            invoke(restored,"voiceSearch");readyProvider();
            PersistentVoiceController.Listener listener=(PersistentVoiceController.Listener)field(field(restored,"voiceController"),"listener");
            listener.onTranscript(new VoiceTranscript().accept(1,Collections.singletonList("Bukhari 2"),false,0));pump(0);
            assertEquals("The spoken correction is still waiting for dispatch","Bukhari 1",field(restored,"hadithQuery"));
            host.recreate();pump(30);MainActivity corrected=host.get();
            assertEquals("Bukhari 2",((EditText)field(corrected,"searchField")).getText().toString());
            assertTrue("A restored new query cannot inherit the previous source selection",((Set<?>)field(corrected,"selectedHadith")).isEmpty());
            await(()->!((List<?>)field(corrected,"hadithHits")).isEmpty(),60);
            assertFalse(((CheckBox)findText(corrected.getWindow().getDecorView(),"Select for PDF")).isChecked());
        }
    }

    @Test public void retainedHadithCheckboxCannotSelectForANewerQueryOrClearItsSelection() throws Exception {
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            host.create().start().resume().visible();pump(30);MainActivity activity=host.get();
            invoke(activity,"searchScreen");EditText query=(EditText)field(activity,"searchField");
            query.setText("Bukhari 1");pump(150);
            await(()->"Bukhari 1".equals(field(activity,"renderedSearchQuery"))
                &&field(activity,"searchCancellation")==null&&!((List<?>)field(activity,"hadithHits")).isEmpty(),60);
            String previousId=((HadithStore.Hit)((List<?>)field(activity,"hadithHits")).get(0)).record.id;
            CheckBox previous=(CheckBox)findText(activity.getWindow().getDecorView(),"Select for PDF");
            assertNotNull(previous);previous.performClick();assertTrue(previous.isChecked());
            assertTrue(((Set<?>)field(activity,"selectedHadith")).contains(previousId));
            previous.performClick();assertFalse(previous.isChecked());
            assertTrue("Current-source unchecking remains functional",((Set<?>)field(activity,"selectedHadith")).isEmpty());

            CountDownLatch entered=new CountDownLatch(2),release=new CountDownLatch(1);
            Runnable block=()->{entered.countDown();try{release.await(30,TimeUnit.SECONDS);}catch(InterruptedException e){Thread.currentThread().interrupt();}};
            Future<?> hadith=app.searchWorker.submit(block),quran=app.quranSearchWorker.submit(block);
            try{
                assertTrue(entered.await(20,TimeUnit.SECONDS));
                query.setText("Bukhari 556");pump(150);
                assertEquals("New retrieval has not replaced the retained source cards yet","Bukhari 1",field(activity,"renderedSearchQuery"));
                assertSame(previous,findText(activity.getWindow().getDecorView(),"Select for PDF"));
                assertTrue(((Set<?>)field(activity,"selectedHadith")).isEmpty());
                // A real tap on the retained card must not assign its source ID to the new query.
                previous.performClick();
                release.countDown();hadith.get(20,TimeUnit.SECONDS);quran.get(20,TimeUnit.SECONDS);
                await(()->"Bukhari 556".equals(field(activity,"renderedSearchQuery"))
                    &&field(activity,"searchCancellation")==null&&!((List<?>)field(activity,"hadithHits")).isEmpty(),60);
            }finally{release.countDown();}
            assertTrue("A retained old card cannot contaminate the new query's PDF selection",
                ((Set<?>)field(activity,"selectedHadith")).isEmpty());
            String currentId=((HadithStore.Hit)((List<?>)field(activity,"hadithHits")).get(0)).record.id;
            assertNotEquals(previousId,currentId);
            CheckBox current=(CheckBox)findText(activity.getWindow().getDecorView(),"Select for PDF");
            assertNotNull(current);assertNotSame(previous,current);
            current.performClick();assertTrue(((Set<?>)field(activity,"selectedHadith")).contains(currentId));
            current.performClick();assertTrue(((Set<?>)field(activity,"selectedHadith")).isEmpty());
            current.performClick();assertTrue(current.isChecked());

            int generation=((AtomicInteger)field(activity,"searchGeneration")).get();
            query.setText("Bukhari 556 ");pump(150);
            await(()->((Integer)field(activity,"renderedSearchGeneration"))>generation
                &&field(activity,"searchCancellation")==null&&!((List<?>)field(activity,"hadithHits")).isEmpty(),60);
            assertTrue(((Set<?>)field(activity,"selectedHadith")).isEmpty());
            CheckBox refreshed=(CheckBox)findText(activity.getWindow().getDecorView(),"Select for PDF");
            assertNotNull(refreshed);assertNotSame(current,refreshed);refreshed.performClick();
            assertEquals(Collections.singleton(currentId),field(activity,"selectedHadith"));
            // Exercise a delayed old-view unchecked callback for the same normalized query/source.
            current.performClick();assertTrue(current.isChecked());
            assertEquals("An obsolete generation cannot unselect the current generation's source",
                Collections.singleton(currentId),field(activity,"selectedHadith"));
            refreshed.performClick();assertTrue(((Set<?>)field(activity,"selectedHadith")).isEmpty());

            invoke(activity,"voiceSearch");readyProvider();
            PersistentVoiceController.Listener listener=(PersistentVoiceController.Listener)field(field(activity,"voiceController"),"listener");
            VoiceDispatchQueue queue=(VoiceDispatchQueue)field(activity,"voiceDispatchQueue");
            VoiceTranscript words=new VoiceTranscript();
            listener.onTranscript(words.accept(1,Collections.singletonList("Bukhari 556"),true,0));pump(0);
            await(()->!queue.isBusy()&&!queue.hasPending()&&!((List<?>)field(activity,"hadithHits")).isEmpty(),60);
            CheckBox spoken=(CheckBox)findText(activity.getWindow().getDecorView(),"Select for PDF");
            assertNotNull(spoken);spoken.performClick();assertTrue(spoken.isChecked());
            assertEquals(Collections.singleton(currentId),field(activity,"selectedHadith"));
            int spokenGeneration=((AtomicInteger)field(activity,"searchGeneration")).get();
            listener.onTranscript(words.accept(2,Collections.singletonList("Bukhari 1"),false,6001));pump(0);
            assertTrue(queue.hasPending());assertEquals("Bukhari 1",query.getText().toString());
            spoken.performClick();
            assertTrue("A rejected provisional uncheck restores the selected source's visible state",spoken.isChecked());
            assertEquals(Collections.singleton(currentId),field(activity,"selectedHadith"));
            listener.onTranscript(words.accept(2,Collections.singletonList("Bukhari 556"),true,6050));pump(250);
            assertFalse(queue.isBusy());assertFalse(queue.hasPending());
            assertEquals("B-to-A correction reuses its completed source snapshot",spokenGeneration,((AtomicInteger)field(activity,"searchGeneration")).get());
            assertSame(spoken,findText(activity.getWindow().getDecorView(),"Select for PDF"));
            assertTrue("Restored source cards and export selection agree without a rerender",spoken.isChecked());
            assertEquals(Collections.singleton(currentId),field(activity,"selectedHadith"));
            spoken.performClick();assertFalse(spoken.isChecked());
            assertTrue(((Set<?>)field(activity,"selectedHadith")).isEmpty());
        }
    }

    @Test public void priorProviderAlternativeSurvivesTheNextEndpointWithoutRewritingThePrimary() throws Exception {
        HadithStore.Record expected=app.hadith.searchPage("Bukhari 1",1,0).hits.get(0).record;
        String source=expected.arabic;
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            host.create().start().resume().visible();pump(30);MainActivity activity=host.get();
            invoke(activity,"searchScreen");invoke(activity,"voiceSearch");readyProvider();
            PersistentVoiceController.Listener listener=(PersistentVoiceController.Listener)field(field(activity,"voiceController"),"listener");
            VoiceDispatchQueue queue=(VoiceDispatchQueue)field(activity,"voiceDispatchQueue");
            VoiceTranscript words=new VoiceTranscript();
            listener.onTranscript(words.accept(1,Arrays.asList("لا الأعمال","إنما الأعمال"),true,1000));pump(0);
            await(()->!queue.isBusy()&&!queue.hasPending(),60);
            listener.onTranscript(words.accept(2,Collections.singletonList("بالنيات"),true,2000));pump(0);
            await(()->!queue.isBusy()&&!queue.hasPending(),60);
            assertEquals("The provider's primary remains visible even when an alternative retrieves the source",
                "لا الأعمال بالنيات",((EditText)field(activity,"searchField")).getText().toString());
            boolean found=false;
            for(Object item:(List<?>)field(activity,"hadithHits")){
                HadithStore.Hit hit=(HadithStore.Hit)item;
                if(expected.id.equals(hit.record.id)){found=true;assertEquals(source,hit.record.arabic);}
            }
            assertTrue("The original archived Hadith remains reachable through the previous provider alternative",found);
            TextView explanation=findText(activity.getWindow().getDecorView(),"Alternative recognition wording from recent speech: إنما الأعمال بالنيات");
            assertNotNull("The result exposes which recognition wording supported it",explanation);
        }
    }

    @Test public void completedNegativeAyahAdvancesToItsConfirmedNextSource() throws Exception {
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            host.create().start().resume().visible();pump(30);MainActivity activity=host.get();
            invoke(activity,"open",new Class<?>[]{int.class,int.class},92,15);pump(30);
            invoke(activity,"voiceSearch");readyProvider();assertTrue((Boolean)field(activity,"voiceFollowMode"));
            PersistentVoiceController.Listener listener=(PersistentVoiceController.Listener)field(field(activity,"voiceController"),"listener");
            VoiceDispatchQueue queue=(VoiceDispatchQueue)field(activity,"voiceDispatchQueue");
            Ayah preceding=app.content.ayah("Q:92:15"),following=app.content.ayah("Q:92:16");
            assertNotNull(preceding);assertNotNull(following);
            VoiceTranscript words=new VoiceTranscript();
            listener.onTranscript(words.accept(1,Collections.singletonList(preceding.arabic),true,1000));pump(0);
            await(()->preceding.id.equals(field(activity,"voiceAnchorId"))&&!queue.isBusy(),30);
            listener.onTranscript(words.accept(2,Collections.singletonList(following.arabic),true,2000));pump(0);
            await(()->following.id.equals(field(activity,"voiceAnchorId"))&&!queue.isBusy(),30);

            assertEquals("The silent checkpoint follows the accepted canonical next ayah",following.id,field(activity,"voiceCheckpointId"));
            Map<?,?> verses=(Map<?,?>)field(activity,"readerVerses");
            QuranText active=(QuranText)verses.get(following.id),previous=(QuranText)verses.get(preceding.id);
            assertNotNull(active);assertNotNull(previous);
            assertEquals("Source text remains verbatim",following.arabic,active.getText().toString());
            int start=(Integer)field(active,"voiceStart"),end=(Integer)field(active,"voiceEnd");
            assertTrue("The accepted word is highlighted on the new source",start>=0&&end>start);
            List<ContentStore.Word> sourceWords=app.content.words(following.id);
            assertEquals(sourceWords.get(sourceWords.size()-1).arabic,following.arabic.substring(start,end));
            assertEquals("Previous ayah no longer appears active",-1,field(previous,"voiceStart"));
            assertFalse((Boolean)field(activity,"searching"));
        }
    }

    private static void readyProvider(){
        pump(0);SpeechRecognizer recognizer=ShadowSpeechRecognizer.getLatestSpeechRecognizer();assertNotNull(recognizer);
        Shadows.shadowOf(recognizer).triggerSupportResult(new RecognitionSupport.Builder().setInstalledOnDeviceLanguages(Collections.singletonList("ar")).build());pump(0);
        Shadows.shadowOf(recognizer).triggerOnReadyForSpeech(new Bundle());pump(0);
    }
    private static final class WorkerBlock implements AutoCloseable {
        final CountDownLatch exit=new CountDownLatch(1);final Future<?> future;
        WorkerBlock(ExecutorService worker)throws Exception{
            this(worker,45);
        }
        WorkerBlock(ExecutorService worker,int seconds)throws Exception{
            CountDownLatch entered=new CountDownLatch(1);
            future=worker.submit(()->{entered.countDown();try{exit.await(seconds,TimeUnit.SECONDS);}catch(InterruptedException e){Thread.currentThread().interrupt();}});
            assertTrue("Real worker accepted the backpressure fixture",entered.await(30,TimeUnit.SECONDS));
        }
        void release(){exit.countDown();}
        public void close()throws Exception{release();future.get(10,TimeUnit.SECONDS);}
    }
    private interface Condition { boolean ready() throws Exception; }
    private static void await(Condition condition,int seconds)throws Exception{
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(seconds);
        while(!condition.ready()&&System.nanoTime()<deadline){pump(20);Thread.sleep(10);}
        assertTrue("Asynchronous work finished within the test deadline",condition.ready());
    }
    private static void pump(long millis){Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis));}
    private static TextView findText(View view,String prefix){
        if(view instanceof TextView&&((TextView)view).getText().toString().startsWith(prefix))return (TextView)view;
        if(view instanceof ViewGroup)for(int i=0;i<((ViewGroup)view).getChildCount();i++){TextView found=findText(((ViewGroup)view).getChildAt(i),prefix);if(found!=null)return found;}
        return null;
    }
    private static View findDescription(View view,String description){
        if(description.contentEquals(view.getContentDescription()==null?"":view.getContentDescription()))return view;
        if(view instanceof ViewGroup)for(int i=0;i<((ViewGroup)view).getChildCount();i++){View found=findDescription(((ViewGroup)view).getChildAt(i),description);if(found!=null)return found;}
        return null;
    }
    private static Object field(Object owner,String name)throws Exception{Field f=owner.getClass().getDeclaredField(name);f.setAccessible(true);return f.get(owner);}
    private static void set(Object owner,String name,Object value)throws Exception{Field f=owner.getClass().getDeclaredField(name);f.setAccessible(true);f.set(owner,value);}
    private static void invoke(Object owner,String name)throws Exception{invoke(owner,name,new Class<?>[0]);}
    private static void invoke(Object owner,String name,Class<?>[] types,Object...args)throws Exception{Method m=owner.getClass().getDeclaredMethod(name,types);m.setAccessible(true);m.invoke(owner,args);}
}

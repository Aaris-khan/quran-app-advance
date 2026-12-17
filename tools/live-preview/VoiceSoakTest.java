package com.aaris.quran;

import static org.junit.Assert.*;

import android.Manifest;
import android.content.Intent;
import android.media.AudioManager;
import android.os.Bundle;
import android.os.Looper;
import android.os.SystemClock;
import android.speech.RecognitionListener;
import android.speech.RecognitionSupport;
import android.speech.SpeechRecognizer;
import android.widget.EditText;
import com.aaris.quran.core.Ayah;
import com.aaris.quran.core.SearchEngine;
import com.aaris.quran.core.SourceText;
import com.aaris.quran.core.VoiceDispatchQueue;
import com.aaris.quran.core.VoiceFollowTracker;
import com.aaris.quran.core.VoiceSessionPolicy;
import com.aaris.quran.core.VoiceTranscript;
import java.lang.management.ManagementFactory;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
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

/**
 * Actual Activity/controller/source-worker endurance using the official speech-provider shadow.
 * -Daaris.voice.soak.seconds=N opts into elapsed wall time; the default runs one short matrix.
 * Synthetic provider text validates application behavior, not microphone or ASR accuracy.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=35,application=QuranApp.class,qualifiers="w412dp-h892dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
public final class VoiceSoakTest {
    private static final long MIB=1024L*1024L;
    private QuranApp app;
    private ActivityController<MainActivity> host;
    private MainActivity activity;
    private Ayah preceding,following;
    private RecognitionListener obsoleteRequest;
    private final List<Long> recentLatencies=new ArrayList<>();
    private long started,telemetryAt,heapAt,heapBaseline,partials,finals,requests,staleCallbacks,modeSwitches;
    private long silences,manualNavigations,manualSourceChanges,recreations,stops,mutes,maxLatency;
    private int matrices,checks,threadBaseline;

    @Before public void ready()throws Exception {
        PacedMicrophone.install();
        app=(QuranApp)RuntimeEnvironment.getApplication();
        AtomicBoolean ready=new AtomicBoolean();app.ready(()->ready.set(true));
        await(()->ready.get()&&!app.hadithLoading,90,"Actual source stores loaded");
        assertNull(app.loadError);assertNotNull(app.hadithLoadError,app.hadith);
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO);
        ShadowSpeechRecognizer.setIsOnDeviceRecognitionAvailable(true);
        app.getSharedPreferences("voice_session",0).edit().clear().putString("language","ar")
                .putInt("provider_policy",1).putBoolean("auto_language",true).commit();
        preceding=app.content.ayah("Q:92:15");following=app.content.ayah("Q:92:16");
        assertNotNull(preceding);assertNotNull(following);
        host=Robolectric.buildActivity(MainActivity.class);host.create().start().resume().visible();
        activity=host.get();advance(30);
    }

    @After public void releaseFixture()throws Exception {
        if(host!=null){host.close();host=null;}
        if(app==null)return;
        app.main.removeCallbacksAndMessages(null);
        List<ExecutorService> workers=new ArrayList<>();
        for(Field field:QuranApp.class.getDeclaredFields())if(ExecutorService.class.isAssignableFrom(field.getType())){
            field.setAccessible(true);ExecutorService worker=(ExecutorService)field.get(app);
            if(worker!=null){workers.add(worker);worker.shutdownNow();}
        }
        for(ExecutorService worker:workers)assertTrue("A test-owned worker stopped",worker.awaitTermination(15,TimeUnit.SECONDS));
        if(app.audio!=null)app.audio.close();
        if(app.hadith!=null)app.hadith.close();
        if(app.translations!=null)app.translations.close();
        if(app.content!=null)app.content.close();
        if(app.learning!=null)app.learning.close();
        app.search=null;
        app.main.removeCallbacksAndMessages(null);
        // Only this isolated test application's copies are removed.
        try(java.util.stream.Stream<Path> paths=Files.walk(app.getFilesDir().toPath())){
            for(Path path:(Iterable<Path>)paths.sorted(java.util.Comparator.reverseOrder())::iterator)Files.deleteIfExists(path);
        }
    }

    @Test public void sustainedProviderEventsKeepSourceFollowingAndLifecycleBounded()throws Exception {
        long seconds=Long.parseLong(System.getProperty("aaris.voice.soak.seconds","0"));
        assertTrue("Duration must be between 0 and 14400 seconds",seconds>=0&&seconds<=14400);
        long requested=TimeUnit.SECONDS.toNanos(seconds);
        started=System.nanoTime();telemetryAt=heapAt=started;
        System.out.printf(Locale.ROOT,"VOICE_SOAK start utc=%s requested_seconds=%d mode=%s%n",
                Instant.now(),seconds,seconds==0?"single-matrix":"paced-wall-time");
        do{
            beginReader();
            splitRecitationAndFinalCorrection();checkpoint();
            wholePreviousToSegmentedNextSource();checkpoint();
            cumulativeSourceInOneEndpoint();checkpoint();
            continuousNextAyahs();checkpoint();
            longerWholePrimarySource();checkpoint();
            firstAyahBodyContinuations();checkpoint();
            immediateSpeechWhileReaderYields();checkpoint();
            heldWorkerFinalBurst();checkpoint();
            silenceAndObsoleteCallbacks();checkpoint();
            explicitSearchAndFollowBoundaries();checkpoint();
            manualNavigationDiscardsPendingSpeech();checkpoint();
            backgroundAndRecreationReleaseCapture();checkpoint();
            muteRequiresANewExplicitSession();checkpoint();
            stopRejectsLateCallbacks();checkpoint();
            matrices++;
            if(heapBaseline==0)measureRetainedHeap(true);
            else if(System.nanoTime()-heapAt>=TimeUnit.MINUTES.toNanos(5))measureRetainedHeap(false);
        }while(System.nanoTime()-started<requested);
        awaitWorkers();measureRetainedHeap(false);telemetry(true);
        assertTrue("The complete provider/lifecycle/source matrix ran",matrices>0&&checks>=14*matrices);
        assertTrue("Every matrix exercised source-bearing provider results",finals>=28L*matrices);
        assertTrue("Every matrix switched both microphone modes",modeSwitches>=2L*matrices);
        assertTrue("Every matrix stopped and recreated its controller",stops>=matrices&&recreations>=matrices);
        assertTrue("Every matrix revoked a live microphone session through device mute",mutes>=matrices);
        assertTrue("Requested duration uses real elapsed time",System.nanoTime()-started>=requested);
    }

    @Test public void immediateSpeechDuringManualYieldKeepsChronologicalSourceContext()throws Exception {
        beginReader();
        immediateSpeechWhileReaderYields();
        prepareDeferredFirstSource();
        Runnable cancelledRetry=(Runnable)field(activity,"voiceTargetRetry");assertNotNull(cancelledRetry);
        RecognitionListener cancelledProvider=providerListener(currentRecognizer());
        invoke(activity,"open",new Class<?>[]{int.class,int.class},112,1);
        cancelledRetry.run();cancelledProvider.onResults(words(following.arabic));advance(1);
        assertNull("A manual source change clears deferred speech",field(activity,"voiceDeferredTarget"));
        assertNull(field(activity,"voiceDeferredHadith"));
        readyCapture();awaitVoiceWorker();awaitManualReaderYield();
        assertEquals("An old deferred retry cannot reopen its source after manual navigation",112,field(activity,"readerSurah"));
        assertEquals("A cancelled deferred target cannot restore its voice anchor","",field(activity,"voiceAnchorId"));
        prepareDeferredFirstSource();
        Runnable stoppedRetry=(Runnable)field(activity,"voiceTargetRetry");assertNotNull(stoppedRetry);
        RecognitionListener late=providerListener(currentRecognizer());
        invoke(activity,"stopVoice");advance(20);awaitVoiceWorker();
        assertNull("Stop clears a source which is still visually deferred",field(activity,"voiceDeferredTarget"));
        assertNull(field(activity,"voiceDeferredHadith"));
        stoppedRetry.run();late.onResults(words(following.arabic));advance(20);awaitManualReaderYield();
        assertFalse(voice().isEnabled());assertEquals("",field(activity,"voiceAnchorId"));
        assertNull("A late result or retry cannot restore a stopped deferred source",field(activity,"voiceDeferredTarget"));
    }

    @Test public void queuedFinalBurstPreservesChronologicalSourceProof()throws Exception {
        beginReader();finish(preceding.arabic);awaitAnchor(preceding,true);readyCapture();
        heldWorkerFinalBurst();
        invoke(activity,"stopVoice");advance(20);awaitVoiceWorker();
    }

    @Test public void firstAyahBodiesContinueWithoutInventingSpokenHeaders()throws Exception {
        beginReader();firstAyahBodyContinuations();
        invoke(activity,"stopVoice");advance(20);awaitVoiceWorker();
    }

    private void firstAyahBodyContinuations()throws Exception {
        for(int chapter:new int[]{90,112}){
            invoke(activity,"open",new Class<?>[]{int.class,int.class},chapter,1);manualSourceChanges++;
            readyCapture();awaitVoiceWorker();awaitManualReaderYield();
            String actualPrimary="";int last=chapter==90?2:4;
            for(int number=1;number<=last;number++){
                Ayah source=app.content.ayah("Q:"+chapter+":"+number);assertNotNull(source);
                SourceText original=new SourceText(source.arabic);
                String spoken=number==1?original.range(4,original.tokens.size()).text:source.arabic;
                if(number>1)assertContinuingPhrase();
                finish(spoken);awaitAnchor(source,true);readyCapture();
                actualPrimary=actualPrimary.isEmpty()?spoken:actualPrimary+" "+spoken;
                assertEquals("Body-only recognition retains the actual primary without inventing a spoken header",
                        actualPrimary,((List<?>)field(activity,"voiceHypotheses")).get(0));
                QuranText view=(QuranText)((Map<?,?>)field(activity,"readerVerses")).get(source.id);
                SourceText.Token active=original.tokens.get(original.tokens.size()-1);
                assertEquals("The final-word highlight starts at the canonical source offset",
                        source.arabic.offsetByCodePoints(0,active.start),field(view,"voiceStart"));
                assertEquals("The final-word highlight ends at the canonical source offset",
                        source.arabic.offsetByCodePoints(0,active.end),field(view,"voiceEnd"));
                assertEquals("The stored source retains its complete header and every original character",
                        source.arabic,app.content.ayah(source.id).arabic);
            }
            System.out.printf(Locale.ROOT,"VOICE_BODY_BOUNDARY chapter=%d final_source=%s provider_finals=%d canonical_offsets=preserved%n",
                    chapter,field(activity,"voiceAnchorId"),last);System.out.flush();
        }
    }

    private void heldWorkerFinalBurst()throws Exception {
        invoke(activity,"open",new Class<?>[]{int.class,int.class},92,15);manualSourceChanges++;
        readyCapture();awaitVoiceWorker();awaitManualReaderYield();
        Ayah third=app.content.ayah("Q:92:17");assertNotNull(third);
        CountDownLatch held=new CountDownLatch(1),release=new CountDownLatch(1);
        Future<?> barrier=((ExecutorService)field(activity,"voiceWorker")).submit(()->{
            held.countDown();
            try{assertTrue("The test-owned worker gate is always released",release.await(10,TimeUnit.SECONDS));}
            catch(InterruptedException interrupted){Thread.currentThread().interrupt();throw new AssertionError(interrupted);}
        });
        await(()->held.getCount()==0,5,"The actual reader worker is held before its first lookup");
        long startUptime=SystemClock.uptimeMillis(),startWall=System.nanoTime(),elapsedUptime=0,elapsedWall=0;
        try{
            burstFinal(preceding.arabic);readyCapture();
            assertContinuingPhrase();burstFinal(following.arabic);readyCapture();
            assertContinuingPhrase();burstFinal(third.arabic);
            elapsedUptime=SystemClock.uptimeMillis()-startUptime;elapsedWall=System.nanoTime()-startWall;
            assertTrue("The first lookup remains active while later actual finals queue",queue().isBusy()&&queue().hasPending());
            assertEquals("Visible heard words update before the blocked source lookup finishes",
                    VoiceTranscript.trailingQuery(third.arabic,12),field(activity,"voiceHeardText"));
            assertTrue((Boolean)field(activity,"voiceHeardFinal"));
            List<String> primary=new ArrayList<>();
            for(Object word:(List<?>)field(field(voice(),"transcript"),"committed"))primary.add(word.toString());
            assertEquals("The controller commits complete primary text while source retrieval is blocked",
                    preceding.arabic+" "+following.arabic+" "+third.arabic,String.join(" ",primary));
        }finally{release.countDown();}
        System.out.printf(Locale.ROOT,"VOICE_FINAL_BURST held_uptime_ms=%d held_wall_ms=%.1f actual_finals=3%n",
                elapsedUptime,elapsedWall/1e6);System.out.flush();
        assertTrue("Normal rearm gaps keep the actual Android callback window below one second",elapsedUptime<1000);
        // Native rendering in the paused-looper host can cost more wall time than
        // the Android callback clock advances. Bound and report that overhead
        // separately; this is a queue-behavior check, not a device-speed claim.
        assertTrue("The test-owned worker hold remains bounded in real time",elapsedWall<TimeUnit.SECONDS.toNanos(4));
        await(barrier::isDone,10,"The test-owned worker gate completed");barrier.get();
        awaitIdle();
        System.out.printf("VOICE_FINAL_BURST after_release visible=%s accepted=%s%n",
                field(activity,"voiceAnchorId"),field(field(activity,"voiceTracker"),"lastAcceptedId"));System.out.flush();
        assertEquals("The latest dispatched source request retains the full unchanged provider context",
                preceding.arabic+" "+following.arabic+" "+third.arabic,
                ((List<?>)field(activity,"voiceHypotheses")).get(0));
        awaitAnchor(third,true);readyCapture();
    }

    private void immediateSpeechWhileReaderYields()throws Exception {
        invoke(activity,"open",new Class<?>[]{int.class,int.class},92,15);manualSourceChanges++;
        readyCapture();awaitVoiceWorker();
        long yieldUntil=(Long)field(activity,"manualVoiceYieldUntilMs");
        assertTrue("The scenario starts during the documented manual-navigation yield",SystemClock.uptimeMillis()<yieldUntil);
        finish(preceding.arabic);awaitIdle();assertDeferredSource(preceding.id,yieldUntil);readyCapture();
        assertContinuingPhrase();finish(following.arabic);awaitIdle();assertDeferredSource(following.id,yieldUntil);readyCapture();
        Ayah third=app.content.ayah("Q:92:17");assertNotNull(third);
        assertContinuingPhrase();finish(third.arabic);
        // Measure provider timing before waiting for lookup: a missed local proof
        // could trigger a cold global lookup that outlasts the original UI yield.
        assertTrue("All three real provider finals arrive while visual movement is still yielding",
                SystemClock.uptimeMillis()<yieldUntil);
        awaitIdle();assertDeferredSource(third.id,yieldUntil);
        awaitAnchor(third,true);
        assertNull("Applying the accepted reader position clears its temporary deferred cursor",field(activity,"voiceDeferredTarget"));
        assertNull(field(activity,"voiceDeferredHadith"));
        assertEquals("Immediate speech retains its complete chronological primary context",
                preceding.arabic+" "+following.arabic+" "+third.arabic,
                ((List<?>)field(activity,"voiceHypotheses")).get(0));
        readyCapture();
    }

    private void prepareDeferredFirstSource()throws Exception {
        invoke(activity,"open",new Class<?>[]{int.class,int.class},92,15);
        readyCapture();awaitVoiceWorker();
        long yieldUntil=(Long)field(activity,"manualVoiceYieldUntilMs");
        finish(preceding.arabic);awaitIdle();assertDeferredSource(preceding.id,yieldUntil);
    }

    private void assertDeferredSource(String source,long yieldUntil)throws Exception {
        traceManualYield(source,yieldUntil);
        assertTrue("Exact local recognition completes before manual yield expires",SystemClock.uptimeMillis()<yieldUntil);
        Object deferred=field(activity,"voiceDeferredTarget");assertNotNull("Accepted speech has a bounded deferred cursor",deferred);
        assertEquals(source,field(deferred,"id"));assertNull(field(activity,"voiceDeferredHadith"));
        assertEquals("Visual follow waits for the documented user grace period","",field(activity,"voiceAnchorId"));
    }

    private void traceManualYield(String spoken,long yieldUntil)throws Exception {
        Object tracker=field(activity,"voiceTracker"),completed=field(tracker,"completedContext");
        System.out.printf(Locale.ROOT,"VOICE_MANUAL_YIELD spoken=%s provider_final_ms=%s now_ms=%d yield_until_ms=%d visible=%s accepted=%s completed=%s%n",
                spoken,field(field(voice(),"transcript"),"lastFinalAt"),SystemClock.uptimeMillis(),yieldUntil,field(activity,"voiceAnchorId"),
                field(tracker,"lastAcceptedId"),completed==null?"":field(completed,"sourceId"));
        System.out.flush();
    }

    private void beginReader()throws Exception {
        assertFalse(voice().isEnabled());
        invoke(activity,"open",new Class<?>[]{int.class,int.class},92,15);advance(30);
        VoiceTap.start(activity);readyCapture();awaitVoiceWorker();
        assertTrue(voice().isEnabled());assertTrue((Boolean)field(activity,"voiceFollowMode"));
        assertFalse((Boolean)field(activity,"searching"));
        obsoleteRequest=providerListener(currentRecognizer());
    }

    private void splitRecitationAndFinalCorrection()throws Exception {
        SourceText source=new SourceText(preceding.arabic);
        String first=source.range(0,2).text,second=source.range(2,source.tokens.size()).text;
        partial("لا يصلها");advance(35);
        partial(first);advance(40);
        finish(first);awaitAnchor(preceding,false);readyCapture();
        partial(source.range(2,3).text);awaitIdle();
        finish(second+".");awaitAnchor(preceding,true);readyCapture();
        finish(following.arabic);awaitAnchor(following,true);readyCapture();
        assertTrue("The visible source was reached through actual segmented controller text",
                ((List<?>)field(activity,"voiceHypotheses")).get(0).toString().contains(second+"."));
        assertEquals("Canonical source retains every original character",following.arabic,app.content.ayah(following.id).arabic);
    }

    private void continuousNextAyahs()throws Exception {
        for(int number=18;number<=19;number++){
            Ayah next=app.content.ayah("Q:92:"+number);assertNotNull(next);
            SourceText words=new SourceText(next.arabic);
            if(words.tokens.size()>2){partial(words.range(0,2).text);advance(45);}
            finish(next.arabic);awaitAnchor(next,true);readyCapture();
        }
    }

    private void cumulativeSourceInOneEndpoint()throws Exception {
        invoke(activity,"open",new Class<?>[]{int.class,int.class},92,15);manualSourceChanges++;
        readyCapture();awaitVoiceWorker();awaitManualReaderYield();
        partial(preceding.arabic);awaitAnchor(preceding,true);
        partial(preceding.arabic+" "+following.arabic);awaitAnchor(following,true);
        Ayah third=app.content.ayah("Q:92:17");assertNotNull(third);
        finish(preceding.arabic+" "+following.arabic+" "+third.arabic);awaitAnchor(third,true);readyCapture();
        assertEquals("Growing provider partials remain the actual cumulative primary",
                preceding.arabic+" "+following.arabic+" "+third.arabic,((List<?>)field(activity,"voiceHypotheses")).get(0));
    }

    private void longerWholePrimarySource()throws Exception {
        Ayah before=app.content.ayah("Q:71:21"),after=app.content.ayah("Q:71:22");assertNotNull(before);assertNotNull(after);
        assertEquals(13,new SourceText(before.arabic).tokens.size());
        invoke(activity,"open",new Class<?>[]{int.class,int.class},71,21);manualSourceChanges++;
        readyCapture();awaitVoiceWorker();awaitManualReaderYield();
        finish(before.arabic);awaitAnchor(before,true);readyCapture();
        assertContinuingPhrase();
        finish(after.arabic);awaitAnchor(after,true);readyCapture();
        assertEquals("A longer complete primary retains the actual combined provider text",before.arabic+" "+after.arabic,
                ((List<?>)field(activity,"voiceHypotheses")).get(0));
    }

    private void wholePreviousToSegmentedNextSource()throws Exception {
        invoke(activity,"open",new Class<?>[]{int.class,int.class},92,15);manualSourceChanges++;
        readyCapture();awaitVoiceWorker();awaitManualReaderYield();
        finish(preceding.arabic);awaitAnchor(preceding,true);readyCapture();
        SourceText source=new SourceText(following.arabic);
        String prefix=source.range(0,1).text,suffix=source.range(1,source.tokens.size()).text;
        assertContinuingPhrase();partial(prefix);awaitIdle();
        assertEquals("One exact prefix word retains the existing movement threshold",preceding.id,field(activity,"voiceAnchorId"));
        finish(prefix);awaitIdle();readyCapture();
        assertContinuingPhrase();
        finish(suffix);awaitAnchor(following,true);readyCapture();
        assertEquals("The provider's real segmented primary text remains displayed",
                preceding.arabic+" "+prefix+" "+suffix,((List<?>)field(activity,"voiceHypotheses")).get(0));
    }

    private void silenceAndObsoleteCallbacks()throws Exception {
        String heard=(String)field(activity,"voiceHeardText");String anchor=(String)field(activity,"voiceAnchorId");
        obsoleteRequest.onPartialResults(words("obsolete telescope radio"));
        obsoleteRequest.onResults(words("obsolete final text"));staleCallbacks+=2;advance(30);
        assertEquals("Old provider requests cannot replace heard words",heard,field(activity,"voiceHeardText"));
        assertEquals("Old provider requests cannot move the reader",anchor,field(activity,"voiceAnchorId"));
        invoke(activity,"open",new Class<?>[]{int.class,int.class},92,15);manualSourceChanges++;
        readyCapture();awaitVoiceWorker();awaitManualReaderYield();finish(preceding.arabic);awaitAnchor(preceding,true);readyCapture();
        SpeechRecognizer healthy=currentRecognizer();advance(1100);
        Shadows.shadowOf(healthy).triggerOnError(SpeechRecognizer.ERROR_SPEECH_TIMEOUT);silences++;
        assertTrue("Silence keeps the user's microphone switch on",voice().isEnabled());
        readyCapture();assertSame("A normal quiet endpoint reuses its healthy provider",healthy,currentRecognizer());
        assertContinuingPhrase();
        finish(following.arabic);awaitAnchor(following,true);readyCapture();
    }

    private void explicitSearchAndFollowBoundaries()throws Exception {
        RecognitionListener prior=providerListener(currentRecognizer());invoke(activity,"searchScreen");modeSwitches++;readyCapture();
        assertFalse((Boolean)field(activity,"voiceFollowMode"));assertTrue((Boolean)field(activity,"searching"));
        String afterSwitch=((EditText)field(activity,"searchField")).getText().toString();
        prior.onPartialResults(words(preceding.arabic+" "+following.arabic));staleCallbacks++;advance(20);
        assertEquals("The previous mode's cumulative callback cannot refill search",afterSwitch,
                ((EditText)field(activity,"searchField")).getText().toString());
        partial("2:25");advance(35);partial("2:255");
        assertEquals("Primary recognition is visible before source lookup","2:255",((EditText)field(activity,"searchField")).getText().toString());
        finish("2:255");
        await(()->"2:255".equals(field(activity,"renderedSearchQuery"))
                &&!(Boolean)field(activity,"voiceLookupRunning")&&!queue().isBusy()&&!queue().hasPending(),30,
                "Immediate new-mode reference finished without previous recitation context");
        List<?> hits=(List<?>)field(activity,"quranHits");assertEquals(1,hits.size());
        assertEquals("Q:2:255",((SearchEngine.Result)hits.get(0)).ayah.id);readyCapture();
        prior=providerListener(currentRecognizer());
        invoke(activity,"open",new Class<?>[]{int.class,int.class},92,16);advance(30);
        modeSwitches++;readyCapture();awaitVoiceWorker();
        assertTrue((Boolean)field(activity,"voiceFollowMode"));
        String heard=(String)field(activity,"voiceHeardText");
        prior.onResults(words("2:255"));staleCallbacks++;advance(20);
        assertEquals("A previous search final cannot reenter the new follow phrase",heard,field(activity,"voiceHeardText"));
        finish(following.arabic);awaitAnchor(following,true);readyCapture();
        assertEquals("The first followed phrase has no old numeric-search prefix",following.arabic,
                ((List<?>)field(activity,"voiceHypotheses")).get(0));
    }

    private void queueReaderPartial(String text)throws Exception {
        // Reader partials dispatch on the next main-loop turn. Inject the
        // lifecycle event in this turn, before that tick can drain the queue.
        assertTrue((Boolean)field(activity,"voiceFollowMode"));
        providerListener(currentRecognizer()).onPartialResults(words(text));
        partials++;
        assertEquals(VoiceTranscript.trailingQuery(text,12),field(activity,"voiceHeardText"));
        assertFalse((Boolean)field(activity,"voiceHeardFinal"));
        assertTrue("An actual reader partial awaits dispatch",queue().hasPending());
        assertFalse(queue().isBusy());
    }

    private void manualNavigationDiscardsPendingSpeech()throws Exception {
        queueReaderPartial("كلمات مختلفة");
        activity.onBackPressed();manualNavigations++;advance(180);awaitVoiceWorker();
        assertTrue("Manual Back preserves the user's on switch",voice().isEnabled());
        assertFalse("Queued speech cannot reopen search after Back",(Boolean)field(activity,"searching"));
        assertFalse(queue().hasPending());assertFalse(queue().isBusy());
        assertFalse("Outside a passage the mic can search again",(Boolean)field(activity,"voiceFollowMode"));
        readyCapture();
        SpeechRecognizer prior=currentRecognizer();RecognitionListener old=providerListener(prior);
        invoke(activity,"open",new Class<?>[]{int.class,int.class},112,1);manualSourceChanges++;advance(1);
        assertTrue("An explicit source change releases the old cumulative provider request",Shadows.shadowOf(prior).isDestroyed());
        String heard=(String)field(activity,"voiceHeardText");
        old.onPartialResults(words(preceding.arabic));old.onResults(words(following.arabic));staleCallbacks+=2;advance(20);
        assertEquals("An old-source callback cannot enter the manually selected source",heard,field(activity,"voiceHeardText"));
        readyCapture();awaitVoiceWorker();awaitManualReaderYield();
        Ayah selected=app.content.ayah("Q:112:1");assertNotNull(selected);
        finish(selected.arabic);awaitAnchor(selected,true);readyCapture();
        assertEquals("Manual navigation starts its own primary phrase without inherited source words",selected.arabic,
                ((List<?>)field(activity,"voiceHypotheses")).get(0));
    }

    private void backgroundAndRecreationReleaseCapture()throws Exception {
        SpeechRecognizer backgrounded=currentRecognizer();RecognitionListener old=providerListener(backgrounded);
        host.pause();advance(20);
        assertTrue(voice().isEnabled());assertEquals(PersistentVoiceController.State.SUSPENDED,voice().state());
        assertTrue("Backgrounding immediately destroys capture",Shadows.shadowOf(backgrounded).isDestroyed());
        assertEquals(0L,policy().activeRequest());
        old.onResults(words("late background words"));staleCallbacks++;advance(20);
        assertEquals("No background callback exposes heard words","",field(activity,"voiceHeardText"));
        host.resume();readyCapture();
        PersistentVoiceController oldVoice=voice();VoiceSessionPolicy oldPolicy=policy();
        SpeechRecognizer beforeRotation=currentRecognizer();ExecutorService oldWorker=(ExecutorService)field(activity,"voiceWorker");
        host.recreate();activity=host.get();recreations++;readyCapture();
        assertNotSame(oldVoice,voice());assertTrue("Destroyed Activity closes its policy",oldPolicy.isClosed());
        assertTrue("Rotation releases the old recognizer",Shadows.shadowOf(beforeRotation).isDestroyed());
        assertTrue("Rotation does not leak its dedicated voice worker",oldWorker.awaitTermination(10,TimeUnit.SECONDS));
        assertTrue("Only the live retained intent resumes",voice().isEnabled());
    }

    private void stopRejectsLateCallbacks()throws Exception {
        SpeechRecognizer stopped=currentRecognizer();RecognitionListener old=providerListener(stopped);
        invoke(activity,"stopVoice");stops++;advance(20);
        old.onReadyForSpeech(new Bundle());old.onRmsChanged(9f);old.onResults(words("late stopped words"));staleCallbacks+=3;
        advance(350);awaitVoiceWorker();
        assertFalse(voice().isEnabled());assertEquals(PersistentVoiceController.State.OFF,voice().state());
        assertEquals(0L,policy().activeRequest());assertNull(field(voice(),"recognizer"));
        assertTrue(Shadows.shadowOf(stopped).isDestroyed());
        assertEquals("Stopped microphone clears only its transient feedback","",field(activity,"voiceHeardText"));
        assertFalse(queue().isBusy());assertFalse(queue().hasPending());
    }

    private void muteRequiresANewExplicitSession()throws Exception {
        SpeechRecognizer muted=currentRecognizer();RecognitionListener old=providerListener(muted);
        queueReaderPartial("unfinished voice phrase");
        AudioManager audio=app.getSystemService(AudioManager.class);
        try {
            audio.setMicrophoneMute(true);
            app.sendBroadcast(new Intent(AudioManager.ACTION_MICROPHONE_MUTE_CHANGED));advance(20);mutes++;
            awaitVoiceWorker();
            assertFalse(voice().isEnabled());
            assertEquals(PersistentVoiceController.State.UNAVAILABLE,voice().state());
            assertTrue(Shadows.shadowOf(muted).isDestroyed());
            assertNull(field(voice(),"recognizer"));
            assertFalse("The muted reader releases its screen-on request",
                ((android.view.View)field(activity,"root")).getKeepScreenOn());
            assertEquals("Mute removes transient heard text","",field(activity,"voiceHeardText"));
            assertFalse(queue().isBusy());assertFalse(queue().hasPending());
            assertEquals("An unavailable microphone owns no live mute receiver",0,muteMonitorCount());
            audio.setMicrophoneMute(false);
            app.sendBroadcast(new Intent(AudioManager.ACTION_MICROPHONE_MUTE_CHANGED));advance(350);
            old.onReadyForSpeech(new Bundle());old.onResults(words("late muted words"));staleCallbacks+=2;advance(20);
            assertFalse("Neither unmute nor stale speech starts a new session",voice().isEnabled());
            assertEquals("",field(activity,"voiceHeardText"));
            assertFalse(queue().hasPending());
            VoiceTap.start(activity);readyCapture();
            assertNotSame("Only the explicit microphone tap creates fresh capture",muted,currentRecognizer());
            assertEquals(1,muteMonitorCount());
        } finally {audio.setMicrophoneMute(false);}
    }

    private int muteMonitorCount() {
        int count=0;
        for(org.robolectric.shadows.ShadowApplication.Wrapper receiver:Shadows.shadowOf(app).getRegisteredReceivers())
            if(receiver.getIntentFilter().hasAction(AudioManager.ACTION_MICROPHONE_MUTE_CHANGED))count++;
        return count;
    }

    private void partial(String text)throws Exception {
        Shadows.shadowOf(currentRecognizer()).triggerOnPartialResults(words(text));partials++;advance(1);
        assertEquals("The app displays the provider's unchanged primary utterance",VoiceTranscript.trailingQuery(text,12),field(activity,"voiceHeardText"));
        assertFalse((Boolean)field(activity,"voiceHeardFinal"));
    }
    private void finish(String text)throws Exception {
        ShadowSpeechRecognizer provider=Shadows.shadowOf(currentRecognizer());
        provider.triggerOnEndOfSpeech();advance(20);
        assertEquals(PersistentVoiceController.State.PROCESSING,voice().state());
        provider.triggerOnResults(words(text));finals++;advance(1);
        assertEquals(VoiceTranscript.trailingQuery(text,12),field(activity,"voiceHeardText"));
        assertTrue((Boolean)field(activity,"voiceHeardFinal"));
    }
    private void burstFinal(String text)throws Exception {
        // A provider may publish its final immediately after the speech endpoint.
        // Keep the normal request rearm gap, but do not make this backpressure probe
        // render an artificial intermediate PROCESSING frame for every result.
        ShadowSpeechRecognizer provider=Shadows.shadowOf(currentRecognizer());
        provider.triggerOnEndOfSpeech();provider.triggerOnResults(words(text));finals++;advance(1);
        assertEquals(VoiceTranscript.trailingQuery(text,12),field(activity,"voiceHeardText"));
        assertTrue((Boolean)field(activity,"voiceHeardFinal"));
    }
    private void readyCapture()throws Exception {
        await(()->field(activity,"voiceController")!=null&&voice().isEnabled()&&policy().activeRequest()!=0
                &&field(voice(),"recognizer")!=null,10,"One foreground capture request is active");
        SpeechRecognizer recognizer=currentRecognizer();ShadowSpeechRecognizer provider=Shadows.shadowOf(recognizer);
        if(provider.getLastRecognizerIntent()==null){
            provider.triggerSupportResult(new RecognitionSupport.Builder().setInstalledOnDeviceLanguages(Collections.singletonList("ar")).build());advance(1);
        }
        provider.triggerOnReadyForSpeech(new Bundle());advance(1);requests++;
        assertEquals(PersistentVoiceController.State.LISTENING,voice().state());assertTrue(voice().isOnDevice());
    }
    private void awaitAnchor(Ayah source,boolean lastWord)throws Exception {
        long before=System.nanoTime();
        await(()->source.id.equals(field(activity,"voiceAnchorId"))&&!queue().isBusy()&&!queue().hasPending()
                &&(!lastWord||lastWordHighlighted(source)),30,"The reader follows the attested source: "+source.id);
        long elapsed=System.nanoTime()-before;recentLatencies.add(elapsed);if(recentLatencies.size()>256)recentLatencies.remove(0);maxLatency=Math.max(maxLatency,elapsed);
        Map<?,?> verses=(Map<?,?>)field(activity,"readerVerses");
        QuranText view=(QuranText)verses.get(source.id);
        if(view==null){
            assertTrue("Only a completed page can be unmounted",lastWord&&source.number%8==0);
            assertEquals(source.id,field(activity,"voiceCheckpointId"));
            assertEquals(source.number+1,field(activity,"readerStart"));
            QuranText opening=(QuranText)verses.get("Q:"+source.surah+":"+(source.number+1));
            assertNotNull(opening);
            assertEquals("Unheard opening has no highlight",-1,field(opening,"voiceStart"));
            return;
        }
        assertEquals("The source backing reader highlights remains canonical",source.arabic,field(view,"source"));
        String display=source.arabic;
        if(source.number==1&&source.surah!=1&&source.surah!=9){
            // The existing reader displays the stored Bismillah on its own line.
            // Permit exactly its fourth separator substitution, preserving every
            // source character and offset otherwise; never normalize the whole text.
            int split=source.arabic.offsetByCodePoints(0,new SourceText(source.arabic).tokens.get(3).end);
            assertEquals(' ',source.arabic.charAt(split));
            display=source.arabic.substring(0,split)+"\n"+source.arabic.substring(split+1);
        }
        assertEquals("Only the documented Bismillah line separator changes in presentation",display,view.getText().toString());
    }
    private boolean lastWordHighlighted(Ayah source)throws Exception {
        QuranText text=(QuranText)((Map<?,?>)field(activity,"readerVerses")).get(source.id);
        List<ContentStore.Word> words=app.content.words(source.id);
        if(text==null){
            VoiceFollowTracker.Candidate ending=(VoiceFollowTracker.Candidate)field(activity,"voiceEnding");
            return ending!=null&&ending.primaryEnding&&source.id.equals(ending.id)
                    &&ending.match.activeText(source.arabic).equals(words.get(words.size()-1).arabic);
        }
        int start=(Integer)field(text,"voiceStart"),end=(Integer)field(text,"voiceEnd");
        return start>=0&&end>start&&source.arabic.substring(start,end).equals(words.get(words.size()-1).arabic);
    }
    private void awaitIdle()throws Exception {await(()->!queue().isBusy()&&!queue().hasPending(),30,"Speech dispatch completed");}
    private void awaitVoiceWorker()throws Exception {
        // A deliberate mode/reset barrier owns only this Activity's voice queue.
        // Generic translation indexing may legitimately still be warming in parallel.
        Future<?> reset=((ExecutorService)field(activity,"voiceWorker")).submit(()->{});
        await(reset::isDone,30,"The Activity's voice reset/cancellation completed");reset.get();advance(1);
    }
    private void awaitManualReaderYield()throws Exception {
        // Manual navigation intentionally gives the user four seconds before
        // automatic reader movement resumes. Let that setup pause finish BEFORE
        // speech starts, so awaitAnchor never inserts it between consecutive ASR
        // endpoints and accidentally creates a new (>5-second) transcript phrase.
        await(()->{
            VoiceFollowGlide glide=(VoiceFollowGlide)field(activity,"readerGlide");
            return SystemClock.uptimeMillis()>=(Long)field(activity,"manualVoiceYieldUntilMs")
                    &&(glide==null||!glide.isYieldingToUser());
        },10,"The documented manual-navigation yield finished before speech starts");
    }
    private void assertContinuingPhrase()throws Exception {
        long committed=(Long)field(field(voice(),"transcript"),"lastFinalAt");
        long elapsed=SystemClock.uptimeMillis()-committed;
        assertTrue("The synthetic consecutive speech stays within the real context gap; elapsed_ms="+elapsed,
                committed!=Long.MIN_VALUE&&elapsed>=0&&elapsed<=5000);
    }
    private void awaitWorkers()throws Exception {
        List<Future<?>> done=Arrays.asList(app.searchWorker.submit(()->{}),app.quranSearchWorker.submit(()->{}),
                app.searchIndexWorker.submit(()->{}),app.searchDetailsWorker.submit(()->{}),
                ((ExecutorService)field(activity,"voiceWorker")).submit(()->{}));
        // Match the existing native cold-index budget. This full barrier is used
        // for retained-heap accounting, never as a prerequisite for live following.
        long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(90);
        while(!done.stream().allMatch(Future::isDone)&&System.nanoTime()<until){
            advance(10);if(started!=0&&System.nanoTime()-telemetryAt>=TimeUnit.SECONDS.toNanos(30))telemetry(false);
        }
        String[] owners={"Hadith search","Quran search","shared Quran index","source details","Activity voice"};
        if(!done.stream().allMatch(Future::isDone)){
            for(Map.Entry<Thread,StackTraceElement[]> thread:Thread.getAllStackTraces().entrySet()){
                if(Arrays.stream(thread.getValue()).noneMatch(frame->frame.getClassName().startsWith("com.aaris.quran.")))continue;
                System.out.printf("VOICE_SOAK blocked worker thread=%s state=%s%n",thread.getKey().getName(),thread.getKey().getState());
                for(int at=0;at<Math.min(16,thread.getValue().length);at++)System.out.println("  at "+thread.getValue()[at]);
            }
            System.out.flush();
        }
        for(int index=0;index<done.size();index++)assertTrue("The owned worker drained: "+owners[index],done.get(index).isDone());
        for(Future<?> future:done)future.get();advance(1);
    }
    private void checkpoint()throws Exception {
        checks++;assertFalse("Completed scenarios retain no pending speech",queue().hasPending());assertFalse(queue().isBusy());
        List<?> hypotheses=(List<?>)field(activity,"voiceHypotheses");assertTrue(hypotheses.size()<=VoiceTranscript.MAX_ALTERNATIVES);
        for(Object hypothesis:hypotheses)assertTrue(hypothesis.toString().length()<=VoiceTranscript.SEARCH_CHARS+VoiceTranscript.NEGATION_CONTEXT_CHARS+1);
        assertEquals("Only the live foreground microphone owns a mute receiver",
            voice().isEnabled()&&policy().isForeground()?1:0,muteMonitorCount());
        assertEquals(preceding.arabic,app.content.ayah(preceding.id).arabic);assertEquals(following.arabic,app.content.ayah(following.id).arabic);
        if(System.nanoTime()-telemetryAt>=TimeUnit.SECONDS.toNanos(30))telemetry(false);
    }
    private void measureRetainedHeap(boolean initial)throws Exception {
        awaitWorkers();System.gc();advance(40);long used=usedHeap(),maximum=Runtime.getRuntime().maxMemory();
        int threads=ManagementFactory.getThreadMXBean().getThreadCount();
        if(initial){heapBaseline=used;threadBaseline=threads;}
        System.out.printf(Locale.ROOT,
                "VOICE_SOAK retained utc=%s elapsed_s=%.1f matrices=%d initial=%s heap_bytes=%d baseline_bytes=%d delta_bytes=%d allowed_growth_bytes=%d maximum_bytes=%d ninety_percent_bytes=%d threads=%d baseline_threads=%d dialog_history=%d%n",
                Instant.now(),(System.nanoTime()-started)/1e9,matrices,initial,used,heapBaseline,used-heapBaseline,128*MIB,
                maximum,maximum*9/10,threads,threadBaseline,org.robolectric.shadows.ShadowDialog.getShownDialogs().size());
        System.out.flush();
        assertTrue("Retained heap remains below 90 percent of the configured limit",used<maximum*9/10);
        // Host-only retention budgets after the full first matrix and cold workers
        // drain. These are fixed leak alarms, not Android-device memory guarantees.
        assertTrue("Repeated provider cycles retain at most 128 MiB above the warmed baseline",used<=heapBaseline+128*MIB);
        assertTrue("Repeated provider cycles retain at most eight additional host threads",threads<=threadBaseline+8);
        heapAt=System.nanoTime();
    }
    private void telemetry(boolean done)throws Exception {
        List<Long> sorted=new ArrayList<>(recentLatencies);Collections.sort(sorted);
        long p50=sorted.isEmpty()?0:sorted.get(sorted.size()/2),p95=sorted.isEmpty()?0:sorted.get(Math.max(0,(int)Math.ceil(sorted.size()*.95)-1));
        System.out.printf(Locale.ROOT,
                "VOICE_SOAK %s utc=%s elapsed_s=%.1f matrices=%d checkpoints=%d partials=%d finals=%d capture_requests=%d stale_callbacks=%d mode_switches=%d silences=%d manual_back=%d manual_source=%d recreations=%d stops=%d mutes=%d recent_n=%d p50_ms=%.1f p95_ms=%.1f max_ms=%.1f heap_mib=%.1f retained_baseline_mib=%.1f threads=%d baseline_threads=%d%n",
                done?"PASS":"progress",Instant.now(),(System.nanoTime()-started)/1e9,matrices,checks,partials,finals,requests,staleCallbacks,
                modeSwitches,silences,manualNavigations,manualSourceChanges,recreations,stops,mutes,sorted.size(),p50/1e6,p95/1e6,maxLatency/1e6,
                usedHeap()/(double)MIB,heapBaseline/(double)MIB,ManagementFactory.getThreadMXBean().getThreadCount(),threadBaseline);
        System.out.flush();telemetryAt=System.nanoTime();
    }
    private interface Condition {boolean ready()throws Exception;}
    private void await(Condition condition,int seconds,String message)throws Exception {
        long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(seconds);
        while(!condition.ready()&&System.nanoTime()<until){advance(10);if(started!=0&&System.nanoTime()-telemetryAt>=TimeUnit.SECONDS.toNanos(30))telemetry(false);}
        assertTrue(message,condition.ready());
    }
    /** Real-paced main-loop advancement. Virtual Android clock jumps never satisfy duration. */
    private static void advance(long millis)throws Exception {
        long until=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(millis);
        do{
            long tick=Math.max(1,Math.min(10,TimeUnit.NANOSECONDS.toMillis(Math.max(0,until-System.nanoTime()))));
            long before=System.nanoTime();Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(tick));
            long remaining=TimeUnit.MILLISECONDS.toNanos(tick)-(System.nanoTime()-before);if(remaining>0)TimeUnit.NANOSECONDS.sleep(remaining);
        }while(System.nanoTime()<until);
    }
    private static long usedHeap(){Runtime runtime=Runtime.getRuntime();return runtime.totalMemory()-runtime.freeMemory();}
    private PersistentVoiceController voice()throws Exception{return (PersistentVoiceController)field(activity,"voiceController");}
    private VoiceSessionPolicy policy()throws Exception{return (VoiceSessionPolicy)field(voice(),"policy");}
    private VoiceDispatchQueue queue()throws Exception{return (VoiceDispatchQueue)field(activity,"voiceDispatchQueue");}
    private SpeechRecognizer currentRecognizer()throws Exception{SpeechRecognizer value=(SpeechRecognizer)field(voice(),"recognizer");assertNotNull(value);return value;}
    private static Bundle words(String... values){Bundle data=new Bundle();data.putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION,new ArrayList<>(Arrays.asList(values)));return data;}
    private static RecognitionListener providerListener(SpeechRecognizer recognizer)throws Exception {
        Method state=ShadowSpeechRecognizer.class.getDeclaredMethod("getState");state.setAccessible(true);
        return (RecognitionListener)field(state.invoke(Shadows.shadowOf(recognizer)),"recognitionListener");
    }
    private static Object field(Object owner,String name)throws Exception {
        for(Class<?> type=owner.getClass();type!=null;type=type.getSuperclass())try{Field field=type.getDeclaredField(name);field.setAccessible(true);return field.get(owner);}catch(NoSuchFieldException ignored){}
        throw new NoSuchFieldException(name);
    }
    private static Object invoke(Object owner,String name)throws Exception{return invoke(owner,name,new Class<?>[0]);}
    private static Object invoke(Object owner,String name,Class<?>[] types,Object... args)throws Exception{Method method=owner.getClass().getDeclaredMethod(name,types);method.setAccessible(true);return method.invoke(owner,args);}
}

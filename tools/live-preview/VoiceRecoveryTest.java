package com.aaris.quran;

import static org.junit.Assert.*;

import android.Manifest;
import android.app.Application;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ResolveInfo;
import android.content.pm.ServiceInfo;
import android.media.AudioManager;
import android.os.Bundle;
import android.os.Looper;
import android.speech.RecognitionListener;
import android.speech.RecognitionSupport;
import android.speech.RecognitionService;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import com.aaris.quran.core.VoiceTranscript;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.shadows.ShadowSpeechRecognizer;
import org.robolectric.shadows.ShadowSpeechRecognizerImpl;

/** Controller lifecycle and provider tests, including synthetic PCM for external microphone input. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=35,application=Application.class)
@LooperMode(LooperMode.Mode.PAUSED)
public final class VoiceRecoveryTest {
    private static final long TEN_MINUTES = 600_000;
    private Application app;
    private boolean reader;
    private PersistentVoiceController voice;
    private final List<VoiceTranscript.Update> updates = new ArrayList<>();

    @Before public void permissionAndProvider() {
        app = RuntimeEnvironment.getApplication();
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO);
        ShadowSpeechRecognizer.setIsOnDeviceRecognitionAvailable(true);
        voice = new PersistentVoiceController(app, new PersistentVoiceController.Listener() {
            @Override public void onStateChanged(PersistentVoiceController.State state, String detail) { }
            @Override public boolean followingReader() { return reader; }
            @Override public void onTranscript(VoiceTranscript.Update update) { updates.add(update); }
        });
    }

    @After public void releaseController() {
        if (voice != null) voice.close();
        pump(0);
    }

    @Test public void levelCallbacksCannotHideMissingReadinessAndOldWorkCannotReviveIt() throws Exception {
        SpeechRecognizer old = start(false);
        RecognitionListener oldListener = listener(old);
        for (int i = 0; i < 11; i++) {
            pump(1000);
            oldListener.onRmsChanged(3f);
        }
        oldListener.onPartialResults(new Bundle());
        assertEquals(PersistentVoiceController.State.STARTING, voice.state());
        pump(1000);
        assertTrue("The real readiness deadline survives RMS/empty partials", Shadows.shadowOf(old).isDestroyed());
        assertEquals(PersistentVoiceController.State.RETRYING, voice.state());
        assertTrue(voice.isEnabled());
        pump(500);
        SpeechRecognizer replacement = ShadowSpeechRecognizer.getLatestSpeechRecognizer();
        assertNotSame(old, replacement);
        oldListener.onReadyForSpeech(new Bundle());
        oldListener.onResults(words("obsolete provider text"));
        oldListener.onError(SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS);
        assertEquals("Stale callbacks cannot disable the replacement", PersistentVoiceController.State.STARTING, voice.state());
        assertTrue(updates.isEmpty());
        assertTrue(voice.isEnabled());
    }

    @Test public void readySilenceStaysArmedForTenMinutesWithoutOptionalCallbacks() throws Exception {
        SpeechRecognizer recognizer = start(true);
        RecognitionListener callbacks = listener(recognizer);
        AtomicInteger stops = countStopListening(recognizer);
        pump(TEN_MINUTES / 2);
        for (int i = 0; i < 30; i++) {
            callbacks.onRmsChanged(-10f);
            callbacks.onPartialResults(words("", "   "));
            pump(10_000);
        }
        assertEquals(PersistentVoiceController.State.LISTENING, voice.state());
        assertTrue(voice.isEnabled());
        assertFalse(Shadows.shadowOf(recognizer).isDestroyed());
        assertSame(recognizer, ShadowSpeechRecognizer.getLatestSpeechRecognizer());
        assertEquals("Quiet readiness is never an automatic stop reason", 0, stops.get());
        assertTrue(updates.isEmpty());
    }

    @Test public void fiveMinuteSpeechNeedsNoPartialsAndLeaseAllowsCapturedFinalBeforeReuse() throws Exception {
        SpeechRecognizer recognizer = start(true);
        RecognitionListener callbacks = listener(recognizer);
        AtomicInteger stops = countStopListening(recognizer);
        callbacks.onBeginningOfSpeech();
        pump(300_000);
        assertEquals("Optional callback silence must not cut five-minute speech", PersistentVoiceController.State.HEARING, voice.state());
        assertEquals(0, stops.get());
        assertFalse(Shadows.shadowOf(recognizer).isDestroyed());
        pump(299_999);
        assertEquals(0, stops.get());
        pump(1);
        assertEquals("At the explicit ten-minute lease, ask for the captured final once", 1, stops.get());
        assertEquals(PersistentVoiceController.State.PROCESSING, voice.state());
        assertFalse("Do not cancel audio before giving its result grace", Shadows.shadowOf(recognizer).isDestroyed());
        pump(14_000);
        callbacks.onResults(words("إنما الأعمال بالنيات"));
        assertEquals(1, updates.size());
        assertTrue(updates.get(0).isFinal);
        assertEquals("إنما الأعمال بالنيات", updates.get(0).displayText);
        pump(300);
        assertSame("A normal terminal callback permits warm sequential reuse", recognizer, ShadowSpeechRecognizer.getLatestSpeechRecognizer());
        assertFalse(Shadows.shadowOf(recognizer).isDestroyed());
        assertNotSame("The next request gets its own fenced listener", callbacks, listener(recognizer));
    }

    @Test public void duplicateEndpointsAndLateReadinessNeverExtendTheFinalDeadline() throws Exception {
        SpeechRecognizer recognizer = start(true);
        RecognitionListener callbacks = listener(recognizer);
        callbacks.onBeginningOfSpeech();
        callbacks.onPartialResults(words("الرحمن الرحيم"));
        callbacks.onEndOfSpeech();
        for (int i = 0; i < 3; i++) {
            pump(4000);
            callbacks.onEndOfSpeech();
            callbacks.onReadyForSpeech(new Bundle());
            callbacks.onBeginningOfSpeech();
            callbacks.onRmsChanged(6f);
            callbacks.onPartialResults(words("الرحمن الرحيم"));
            assertEquals("A late ready/begin callback cannot regress final processing", PersistentVoiceController.State.PROCESSING, voice.state());
        }
        pump(2999);
        assertFalse(Shadows.shadowOf(recognizer).isDestroyed());
        pump(1);
        assertTrue("The first endpoint owns the fixed15-second deadline", Shadows.shadowOf(recognizer).isDestroyed());
        assertEquals(PersistentVoiceController.State.RETRYING, voice.state());
        assertTrue(voice.isEnabled());
        pump(500);
        assertNotSame(recognizer, ShadowSpeechRecognizer.getLatestSpeechRecognizer());
    }

    @Test public void realTextRenewsTheLeaseButRepeatedPartialsLevelsAndBeginningsDoNot() throws Exception {
        SpeechRecognizer recognizer = start(true);
        RecognitionListener callbacks = listener(recognizer);
        AtomicInteger stops = countStopListening(recognizer);
        callbacks.onBeginningOfSpeech();
        String latest = "";
        for (int i = 0; i < 15; i++) {
            latest = "recognized phrase " + i;
            callbacks.onPartialResults(words(latest));
            pump(60_000);
        }
        assertEquals("Changing hypotheses support a session longer than the lease", 0, stops.get());
        assertSame(recognizer, ShadowSpeechRecognizer.getLatestSpeechRecognizer());
        // The last changed text was one minute ago; unchanged callbacks cannot renew it.
        for (int i = 0; i < 8; i++) {
            callbacks.onPartialResults(words(latest));
            callbacks.onPartialResults(new Bundle());
            callbacks.onRmsChanged(5f);
            callbacks.onBeginningOfSpeech();
            pump(60_000);
        }
        pump(59_999);
        assertEquals(0, stops.get());
        pump(1);
        assertEquals(1, stops.get());
        callbacks.onEndOfSpeech();
        callbacks.onSegmentResults(words("a captured final segment"));
        pump(14_999);
        assertFalse(Shadows.shadowOf(recognizer).isDestroyed());
        pump(1);
        assertTrue("A segment cannot cancel the grace after the app requested stop", Shadows.shadowOf(recognizer).isDestroyed());
        assertTrue(voice.isEnabled());
    }

    @Test public void continuingSegmentCompletesItsEndpointWithoutEndingTheSession() throws Exception {
        SpeechRecognizer recognizer = start(true);
        RecognitionListener callbacks = listener(recognizer);
        callbacks.onBeginningOfSpeech();
        callbacks.onPartialResults(words("إنما الأعمال"));
        callbacks.onEndOfSpeech();
        pump(14_000);
        callbacks.onSegmentResults(words("إنما الأعمال بالنيات"));
        assertEquals(PersistentVoiceController.State.LISTENING, voice.state());
        pump(30_000);
        assertFalse("The preceding segment's result deadline was cleared", Shadows.shadowOf(recognizer).isDestroyed());
        callbacks.onBeginningOfSpeech();
        callbacks.onSegmentResults(words("وإنما لكل امرئ ما نوى"));
        assertTrue(updates.get(updates.size() - 1).isFinal);
        assertTrue(updates.get(updates.size() - 1).displayText.contains("وإنما لكل امرئ ما نوى"));
        callbacks.onEndOfSegmentedSession();
        pump(300);
        assertSame(recognizer, ShadowSpeechRecognizer.getLatestSpeechRecognizer());
        assertNotSame(callbacks, listener(recognizer));
    }

    @Test public void normalTerminalsReuseOneRecognizerWhileFaultsAndStaleWorkDoNot() throws Exception {
        SpeechRecognizer recognizer = start(true);
        RecognitionListener old = listener(recognizer);
        old.onResults(words("first phrase"));
        assertFalse(Shadows.shadowOf(recognizer).isDestroyed());
        pump(300);
        RecognitionListener second = listener(recognizer);
        assertNotSame(old, second);
        old.onResults(words("stale phrase"));
        old.onError(SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS);
        assertEquals(1, updates.size());
        assertTrue(voice.isEnabled());
        second.onReadyForSpeech(new Bundle());
        second.onError(SpeechRecognizer.ERROR_SPEECH_TIMEOUT);
        pump(300);
        RecognitionListener third = listener(recognizer);
        assertNotSame(second, third);
        third.onError(SpeechRecognizer.ERROR_NO_MATCH);
        pump(300);
        assertSame("Results, silence and no-match all keep the healthy provider bound", recognizer, ShadowSpeechRecognizer.getLatestSpeechRecognizer());
        RecognitionListener fourth = listener(recognizer);
        fourth.onError(SpeechRecognizer.ERROR_RECOGNIZER_BUSY);
        assertTrue("A real fault releases the provider before retrying", Shadows.shadowOf(recognizer).isDestroyed());
        pump(500);
        assertNotSame(recognizer, ShadowSpeechRecognizer.getLatestSpeechRecognizer());
        assertTrue(voice.isEnabled());
    }

    @Test public void stopBackgroundAndCloseCancelLeaseAndResultWork() throws Exception {
        SpeechRecognizer first = start(true);
        RecognitionListener firstCallbacks = listener(first);
        firstCallbacks.onBeginningOfSpeech();
        voice.setForeground(false);
        pump(TEN_MINUTES * 2);
        assertTrue(voice.isEnabled());
        assertEquals(PersistentVoiceController.State.SUSPENDED, voice.state());
        assertTrue(Shadows.shadowOf(first).isDestroyed());
        assertSame("No request is created in the background", first, ShadowSpeechRecognizer.getLatestSpeechRecognizer());
        firstCallbacks.onResults(words("discard background audio"));
        assertTrue(updates.isEmpty());
        voice.setForeground(true);
        pump(0);
        SpeechRecognizer second = ShadowSpeechRecognizer.getLatestSpeechRecognizer();
        assertNotSame(first, second);
        RecognitionListener secondCallbacks = listener(second);
        secondCallbacks.onReadyForSpeech(new Bundle());
        secondCallbacks.onEndOfSpeech();
        voice.stop();
        pump(TEN_MINUTES * 2);
        secondCallbacks.onResults(words("discard stopped audio"));
        assertFalse(voice.isEnabled());
        assertEquals(PersistentVoiceController.State.OFF, voice.state());
        assertSame(second, ShadowSpeechRecognizer.getLatestSpeechRecognizer());
        assertTrue(updates.isEmpty());
        voice.close();
        voice.start("ar", false, false);
        pump(TEN_MINUTES);
        assertSame("A closed controller can never restart", second, ShadowSpeechRecognizer.getLatestSpeechRecognizer());
    }

    @Test public void sourceHintsAreSnapshotOnlyAndNeverReplaceTheRecognizedWords() throws Exception {
        ArrayList<String> hints = new ArrayList<>(Arrays.asList("  لا إكراه في الدين  ", "الرحمن الرحيم"));
        voice.setBiasingPhrases(hints);
        hints.clear();
        SpeechRecognizer recognizer = start(true);
        Intent firstIntent = Shadows.shadowOf(recognizer).getLastRecognizerIntent();
        assertEquals(Arrays.asList("لا إكراه في الدين", "الرحمن الرحيم"),
            firstIntent.getStringArrayListExtra(RecognizerIntent.EXTRA_BIASING_STRINGS));
        RecognitionListener callbacks = listener(recognizer);
        voice.setBiasingPhrases(Collections.singletonList("إنما الأعمال بالنيات"));
        assertSame("Hint changes must not restart a live request", firstIntent, Shadows.shadowOf(recognizer).getLastRecognizerIntent());
        callbacks.onResults(words("quiet speech as recognized"));
        assertEquals("quiet speech as recognized", updates.get(0).displayText);
        pump(300);
        assertSame(recognizer, ShadowSpeechRecognizer.getLatestSpeechRecognizer());
        assertEquals(Collections.singletonList("إنما الأعمال بالنيات"),
            Shadows.shadowOf(recognizer).getLastRecognizerIntent().getStringArrayListExtra(RecognizerIntent.EXTRA_BIASING_STRINGS));
    }

    @Test public void recoveryNeverChangesOfflineConsentAndRevokedPermissionPreventsWarmReuse() throws Exception {
        SpeechRecognizer recognizer = start(true);
        RecognitionListener callbacks = listener(recognizer);
        callbacks.onError(SpeechRecognizer.ERROR_SERVER_DISCONNECTED);
        pump(500);
        assertTrue("Provider failure never expands offline-only consent", voice.isOnDevice());
        SpeechRecognizer second = ShadowSpeechRecognizer.getLatestSpeechRecognizer();
        RecognitionListener secondCallbacks = listener(second);
        secondCallbacks.onReadyForSpeech(new Bundle());
        secondCallbacks.onResults(words("a valid phrase"));
        Shadows.shadowOf(app).denyPermissions(Manifest.permission.RECORD_AUDIO);
        pump(300);
        assertFalse(voice.isEnabled());
        assertEquals(PersistentVoiceController.State.UNAVAILABLE, voice.state());
        assertTrue("Warm reuse rechecks microphone permission", Shadows.shadowOf(second).isDestroyed());
    }

    @Test public void optionalExtrasRejectedRetryBasicThenDeliverLiveSpeech() throws Exception {
        voice.setBiasingPhrases(Collections.singletonList("الحمد لله"));
        SpeechRecognizer original=start(true);
        listener(original).onError(SpeechRecognizer.ERROR_CLIENT);
        pump(300);
        SpeechRecognizer replacement=ShadowSpeechRecognizer.getLatestSpeechRecognizer();
        assertNotSame(original,replacement);
        Intent request=Shadows.shadowOf(replacement).getLastRecognizerIntent();
        assertFalse(request.hasExtra(RecognizerIntent.EXTRA_BIASING_STRINGS));
        assertTrue(request.getBooleanExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS,false));
        assertTrue(voice.isOnDevice());
        listener(replacement).onPartialResults(words("الحمد لله"));
        assertEquals("الحمد لله",updates.get(0).displayText);
    }

    @Test public void registeredListenerCannotPublishSpeechWhileCheckingModels() throws Exception {
        voice.start("ar",false,false);pump(0);
        SpeechRecognizer engine=ShadowSpeechRecognizer.getLatestSpeechRecognizer();
        RecognitionListener callbacks=listener(engine);
        callbacks.onReadyForSpeech(new Bundle());
        callbacks.onBeginningOfSpeech();
        callbacks.onPartialResults(words("early partial"));
        callbacks.onEndOfSpeech();
        callbacks.onSegmentResults(words("early segment"));
        callbacks.onResults(words("early final"));
        callbacks.onEndOfSegmentedSession();
        assertTrue(updates.isEmpty());
        assertEquals(PersistentVoiceController.State.STARTING,voice.state());
        Shadows.shadowOf(engine).triggerSupportResult(new RecognitionSupport.Builder()
                .setInstalledOnDeviceLanguages(Collections.singletonList("ar")).build());pump(0);
        callbacks.onReadyForSpeech(new Bundle());
        assertEquals(PersistentVoiceController.State.LISTENING,voice.state());
        callbacks.onResults(words("real phrase"));
        assertEquals(1,updates.size());assertEquals("real phrase",updates.get(0).displayText);
    }

    @Test public void capabilityPermissionDenialStopsBeforeCaptureAndLateRepliesCannotRestartIt() throws Exception {
        voice.start("ar", false, false);pump(0);
        SpeechRecognizer denied=ShadowSpeechRecognizer.getLatestSpeechRecognizer();
        Shadows.shadowOf(denied).triggerSupportError(SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS);pump(0);
        assertNull("A capability permission denial must not start audio capture",Shadows.shadowOf(denied).getLastRecognizerIntent());
        assertFalse(voice.isEnabled());
        assertEquals(PersistentVoiceController.State.UNAVAILABLE,voice.state());
        assertTrue(Shadows.shadowOf(denied).isDestroyed());
        Shadows.shadowOf(denied).triggerSupportResult(new RecognitionSupport.Builder()
            .setInstalledOnDeviceLanguages(Collections.singletonList("ar")).build());pump(30_000);
        assertSame("Neither a late capability reply nor its timeout can revive a denied request",denied,ShadowSpeechRecognizer.getLatestSpeechRecognizer());
        assertFalse(voice.isEnabled());assertTrue(updates.isEmpty());
    }

    @Test public void capabilityRateLimitHonorsItsBackoffBeforeCheckingTheReplacement() throws Exception {
        voice.start("ar", false, false);pump(0);
        SpeechRecognizer busy=ShadowSpeechRecognizer.getLatestSpeechRecognizer();
        Shadows.shadowOf(busy).triggerSupportError(SpeechRecognizer.ERROR_TOO_MANY_REQUESTS);pump(0);
        assertNull("Rate-limited capability queries must not immediately try recognition",Shadows.shadowOf(busy).getLastRecognizerIntent());
        assertEquals(PersistentVoiceController.State.RETRYING,voice.state());
        assertTrue(voice.isEnabled());assertTrue(Shadows.shadowOf(busy).isDestroyed());
        pump(4999);assertSame(busy,ShadowSpeechRecognizer.getLatestSpeechRecognizer());
        pump(1);
        SpeechRecognizer recovered=ShadowSpeechRecognizer.getLatestSpeechRecognizer();assertNotSame(busy,recovered);
        assertNull("A failed support check is rechecked on the replacement",Shadows.shadowOf(recovered).getLastRecognizerIntent());
        Shadows.shadowOf(recovered).triggerSupportResult(new RecognitionSupport.Builder()
            .setInstalledOnDeviceLanguages(Collections.singletonList("ar")).build());pump(0);
        listener(recovered).onReadyForSpeech(new Bundle());
        listener(recovered).onPartialResults(words("الحمد لله رب العالمين"));
        assertEquals(PersistentVoiceController.State.HEARING,voice.state());
        assertEquals("الحمد لله رب العالمين",updates.get(0).displayText);
    }

    @Test public void capabilityDisconnectsReachAllowedFallbackWithoutStartingTheBrokenService() throws Exception {
        installPhoneService();voice.start("ar",true,false);pump(0);
        for(int failure=0;failure<3;failure++){
            SpeechRecognizer broken=ShadowSpeechRecognizer.getLatestSpeechRecognizer();
            Shadows.shadowOf(broken).triggerSupportError(SpeechRecognizer.ERROR_SERVER_DISCONNECTED);pump(0);
            assertNull("The disconnected capability service cannot be ready for capture",Shadows.shadowOf(broken).getLastRecognizerIntent());
            assertTrue(Shadows.shadowOf(broken).isDestroyed());
            pump(failure==0?500:failure==1?1000:300);
        }
        assertFalse("Already-allowed phone fallback also covers capability-time disconnects",voice.isOnDevice());
        assertTrue(voice.isEnabled());
        SpeechRecognizer recovered=ShadowSpeechRecognizer.getLatestSpeechRecognizer();
        Shadows.shadowOf(recovered).triggerSupportResult(new RecognitionSupport.Builder().build());pump(0);
        listener(recovered).onResults(words("recognized after capability recovery"));
        assertEquals("recognized after capability recovery",updates.get(0).displayText);
    }

    @Test public void unavailableCapabilityIntrospectionStillAllowsOrdinaryRecognition() throws Exception {
        for(int optionalError:new int[]{SpeechRecognizer.ERROR_CANNOT_CHECK_SUPPORT,9876}){
            voice.stop();voice.start("ar",false,false);pump(0);
            SpeechRecognizer recognizer=ShadowSpeechRecognizer.getLatestSpeechRecognizer();
            Shadows.shadowOf(recognizer).triggerSupportError(optionalError);pump(0);
            assertNotNull("Missing optional introspection does not strand a usable service",Shadows.shadowOf(recognizer).getLastRecognizerIntent());
            listener(recognizer).onPartialResults(words("supported ordinary recognition"));
            assertEquals(PersistentVoiceController.State.HEARING,voice.state());
        }
    }

    @Test public void providerModelTagsAreCanonicalAndMalformedEntriesCannotBreakAutomaticSpeech() throws Exception {
        voice.start("ar",false,true);pump(0);
        SpeechRecognizer recognizer=ShadowSpeechRecognizer.getLatestSpeechRecognizer();
        Shadows.shadowOf(recognizer).triggerSupportResult(new RecognitionSupport.Builder()
            .setInstalledOnDeviceLanguages(Arrays.asList(" ar_SA ",null,"", "hi_IN", "ar-SA", "und")).build());pump(0);
        Intent request=Shadows.shadowOf(recognizer).getLastRecognizerIntent();
        assertNotNull("A malformed advertised model must not prevent usable Arabic capture",request);
        assertEquals("ar-SA",request.getStringExtra(RecognizerIntent.EXTRA_LANGUAGE));
        assertEquals(Arrays.asList("ar-SA","hi-IN"),request.getStringArrayListExtra(RecognizerIntent.EXTRA_LANGUAGE_SWITCH_ALLOWED_LANGUAGES));
        List<String> detection=request.getStringArrayListExtra(RecognizerIntent.EXTRA_LANGUAGE_DETECTION_ALLOWED_LANGUAGES);
        assertTrue("Every switchable regional model must also be eligible for detection",
            detection.containsAll(request.getStringArrayListExtra(RecognizerIntent.EXTRA_LANGUAGE_SWITCH_ALLOWED_LANGUAGES)));
        assertEquals(1,Collections.frequency(detection,"ar-SA"));
        listener(recognizer).onPartialResults(words("الحمد لله رب العالمين"));
        assertEquals(PersistentVoiceController.State.HEARING,voice.state());
        assertTrue(voice.isOnDevice());assertTrue(voice.isEnabled());
        assertEquals("الحمد لله رب العالمين",updates.get(0).displayText);
    }

    @Test public void repeatedFastEmptyEndpointsBackOffAndRecognizedSpeechRestoresWarmReuse() throws Exception {
        SpeechRecognizer first=start(true);
        for(int empty=0;empty<3;empty++){
            RecognitionListener callbacks=listener(first);
            callbacks.onReadyForSpeech(new Bundle());
            if(empty==1)callbacks.onResults(new Bundle());else callbacks.onError(SpeechRecognizer.ERROR_NO_MATCH);
            assertTrue("Empty endpoints preserve the user's microphone switch",voice.isEnabled());
            if(empty<2){pump(300);assertSame(first,ShadowSpeechRecognizer.getLatestSpeechRecognizer());}
        }
        assertTrue("A rapid empty-terminal loop must eventually release the unhealthy request",Shadows.shadowOf(first).isDestroyed());
        pump(499);assertSame(first,ShadowSpeechRecognizer.getLatestSpeechRecognizer());
        pump(1);
        SpeechRecognizer replacement=ShadowSpeechRecognizer.getLatestSpeechRecognizer();assertNotSame(first,replacement);
        RecognitionListener retryCallbacks=listener(replacement);retryCallbacks.onReadyForSpeech(new Bundle());
        retryCallbacks.onError(SpeechRecognizer.ERROR_SPEECH_TIMEOUT);
        pump(999);assertSame("Continuing empty retries use exponential recovery",replacement,ShadowSpeechRecognizer.getLatestSpeechRecognizer());
        pump(1);
        SpeechRecognizer recovered=ShadowSpeechRecognizer.getLatestSpeechRecognizer();assertNotSame(replacement,recovered);
        RecognitionListener callbacks=listener(recovered);callbacks.onReadyForSpeech(new Bundle());
        callbacks.onResults(words("الحمد لله رب العالمين"));pump(300);
        assertSame("A real result restores low-gap warm reuse",recovered,ShadowSpeechRecognizer.getLatestSpeechRecognizer());
        assertEquals(1,updates.size());assertTrue(updates.get(0).isFinal);
        listener(recovered).onError(SpeechRecognizer.ERROR_NO_MATCH);pump(300);
        assertSame("The old fast-empty streak was cleared",recovered,ShadowSpeechRecognizer.getLatestSpeechRecognizer());
    }

    @Test public void emptySegmentedSessionsCannotSpinOrEraseTheFastEmptyStreak() throws Exception {
        SpeechRecognizer first=start(true);
        for(int i=0;i<3;i++){
            RecognitionListener callbacks=listener(first);
            callbacks.onReadyForSpeech(new Bundle());
            callbacks.onSegmentResults(words("   "));
            callbacks.onEndOfSegmentedSession();
            if(i<2)pump(300);
        }
        assertTrue("A session without a usable segment is an empty endpoint",Shadows.shadowOf(first).isDestroyed());
        assertTrue(voice.isEnabled());assertTrue(updates.isEmpty());
        pump(499);assertSame(first,ShadowSpeechRecognizer.getLatestSpeechRecognizer());
        pump(1);SpeechRecognizer recovered=ShadowSpeechRecognizer.getLatestSpeechRecognizer();
        assertNotSame(first,recovered);
        RecognitionListener callbacks=listener(recovered);
        callbacks.onSegmentResults(words("الرحمن الرحيم"));
        callbacks.onEndOfSegmentedSession();pump(300);
        assertEquals(1,updates.size());assertTrue(updates.get(0).isFinal);
        assertSame(recovered,ShadowSpeechRecognizer.getLatestSpeechRecognizer());
        listener(recovered).onEndOfSegmentedSession();pump(300);
        assertFalse("A real segment cleared the failure streak",Shadows.shadowOf(recovered).isDestroyed());
    }

    @Test public void modeReconfigurationCannotEraseProviderBackoff() throws Exception {
        SpeechRecognizer first=start(true);
        listener(first).onError(SpeechRecognizer.ERROR_TOO_MANY_REQUESTS);
        pump(100);
        voice.startNewPhrase();
        voice.start("ar",false,true);
        pump(4899);
        assertSame("Changing automatic detection cannot bypass provider throttling",first,ShadowSpeechRecognizer.getLatestSpeechRecognizer());
        pump(1);SpeechRecognizer second=ShadowSpeechRecognizer.getLatestSpeechRecognizer();
        assertNotSame(first,second);
        listener(second).onError(SpeechRecognizer.ERROR_TOO_MANY_REQUESTS);
        voice.start("hi-IN",false,false);
        pump(9999);
        assertSame("Escalation survives a language change",second,ShadowSpeechRecognizer.getLatestSpeechRecognizer());
        pump(1);SpeechRecognizer third=ShadowSpeechRecognizer.getLatestSpeechRecognizer();
        assertNotSame(second,third);
        Shadows.shadowOf(third).triggerSupportResult(new RecognitionSupport.Builder()
            .setInstalledOnDeviceLanguages(Collections.singletonList("hi-IN")).build());pump(0);
        assertEquals("hi-IN",Shadows.shadowOf(third).getLastRecognizerIntent().getStringExtra(RecognizerIntent.EXTRA_LANGUAGE));
    }

    @Test public void languageReconfigurationKeepsTheCompletedResultReleaseGap() throws Exception {
        assertLanguageReconfigurationReleaseGap(true);
    }

    @Test public void languageReconfigurationReleasesActiveCaptureBeforeRearming() throws Exception {
        assertLanguageReconfigurationReleaseGap(false);
    }

    private void assertLanguageReconfigurationReleaseGap(boolean completeFirst) throws Exception {
        SpeechRecognizer first=start(true);
        RecognitionListener obsolete=listener(first);
        if(completeFirst)obsolete.onResults(words("a completed phrase"));
        pump(100);
        voice.startNewPhrase();
        voice.start("hi-IN",false,false);
        assertTrue("Reconfiguration releases the preceding capture",Shadows.shadowOf(first).isDestroyed());
        assertSame("Changing language keeps the new phrase's full release gap",first,
            ShadowSpeechRecognizer.getLatestSpeechRecognizer());
        obsolete.onResults(words("obsolete provider text"));
        obsolete.onError(SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS);
        assertTrue("Callbacks from the released request remain fenced",voice.isEnabled());
        assertEquals(completeFirst?1:0,updates.size());
        pump(299);assertSame(first,ShadowSpeechRecognizer.getLatestSpeechRecognizer());
        pump(1);SpeechRecognizer second=ShadowSpeechRecognizer.getLatestSpeechRecognizer();
        assertNotSame(first,second);
        Shadows.shadowOf(second).triggerSupportResult(new RecognitionSupport.Builder()
            .setInstalledOnDeviceLanguages(Collections.singletonList("hi-IN")).build());
        pump(0);
        assertEquals("hi-IN",Shadows.shadowOf(second).getLastRecognizerIntent().getStringExtra(RecognizerIntent.EXTRA_LANGUAGE));
    }

    @Test public void normalQuietAndUnrecognizedSpokenEndpointsNeverEnterFastEmptyRecovery() throws Exception {
        SpeechRecognizer recognizer=start(true);
        for(int quiet=0;quiet<5;quiet++){
            RecognitionListener callbacks=listener(recognizer);callbacks.onReadyForSpeech(new Bundle());
            pump(2000);callbacks.onError(SpeechRecognizer.ERROR_SPEECH_TIMEOUT);pump(300);
            assertSame("Ordinary quiet waits are healthy endpoints",recognizer,ShadowSpeechRecognizer.getLatestSpeechRecognizer());
        }
        for(int spoken=0;spoken<5;spoken++){
            RecognitionListener callbacks=listener(recognizer);callbacks.onBeginningOfSpeech();
            callbacks.onError(SpeechRecognizer.ERROR_NO_MATCH);pump(300);
            assertSame("Unrecognized speech is not an immediate empty-provider loop",recognizer,ShadowSpeechRecognizer.getLatestSpeechRecognizer());
        }
        assertTrue(voice.isEnabled());assertFalse(Shadows.shadowOf(recognizer).isDestroyed());
    }

    @Test public void explicitNewPhraseFencesCumulativeCallbacksAndClearsEarlierRecitation() throws Exception {
        SpeechRecognizer old=start(true);
        listener(old).onResults(words("الحمد لله رب العالمين"));pump(300);
        RecognitionListener oldCallbacks=listener(old);
        oldCallbacks.onPartialResults(words("الرحمن الرحيم"));
        assertTrue(updates.get(updates.size()-1).displayText.contains("الحمد لله"));
        int accepted=updates.size();long revision=updates.get(accepted-1).revision;
        voice.startNewPhrase();
        assertTrue("An explicit mode switch preserves the desired microphone state",voice.isEnabled());
        assertTrue("The old request is released so its cumulative text cannot enter the new phrase",Shadows.shadowOf(old).isDestroyed());
        assertEquals(PersistentVoiceController.State.RETRYING,voice.state());
        oldCallbacks.onPartialResults(words("old cumulative partial"));
        oldCallbacks.onResults(words("old cumulative final"));
        assertEquals(accepted,updates.size());
        pump(299);assertSame(old,ShadowSpeechRecognizer.getLatestSpeechRecognizer());pump(1);
        SpeechRecognizer fresh=ShadowSpeechRecognizer.getLatestSpeechRecognizer();assertNotSame(old,fresh);
        RecognitionListener callbacks=listener(fresh);callbacks.onReadyForSpeech(new Bundle());
        oldCallbacks.onResults(words("late old source words"));
        callbacks.onPartialResults(words("2:255"));
        VoiceTranscript.Update query=updates.get(updates.size()-1);
        assertEquals("2:255",query.displayText);
        assertEquals(Collections.singletonList("2:255"),query.hypotheses);
        assertTrue("Transcript identity stays monotonic across an explicit reset",query.revision>revision);
        assertTrue(voice.isOnDevice());assertTrue(voice.isEnabled());
    }

    @Test public void newPhraseWhileRetryingOrSuspendedNeverOverridesStopOrBackground() throws Exception {
        SpeechRecognizer first=start(true);
        listener(first).onError(SpeechRecognizer.ERROR_RECOGNIZER_BUSY);
        voice.startNewPhrase();pump(299);
        assertSame(first,ShadowSpeechRecognizer.getLatestSpeechRecognizer());
        voice.stop();pump(30_000);
        assertSame("Stop cancels the new-phrase retry too",first,ShadowSpeechRecognizer.getLatestSpeechRecognizer());
        assertFalse(voice.isEnabled());

        SpeechRecognizer active=start(true);
        RecognitionListener callbacks=listener(active);callbacks.onResults(words("previous passage"));
        voice.setForeground(false);voice.startNewPhrase();pump(30_000);
        assertEquals(PersistentVoiceController.State.SUSPENDED,voice.state());assertTrue(voice.isEnabled());
        assertSame("A phrase boundary never records in the background",active,ShadowSpeechRecognizer.getLatestSpeechRecognizer());
        callbacks.onResults(words("stale background final"));
        voice.setForeground(true);pump(0);
        SpeechRecognizer fresh=ShadowSpeechRecognizer.getLatestSpeechRecognizer();assertNotSame(active,fresh);
        listener(fresh).onResults(words("new passage"));
        assertEquals("new passage",updates.get(updates.size()-1).displayText);
    }

    @Test public void newPhraseCannotEnableAStoppedOrClosedMicrophone() {
        voice.startNewPhrase();pump(30_000);
        assertFalse(voice.isEnabled());assertEquals(PersistentVoiceController.State.OFF,voice.state());
        assertNull(ShadowSpeechRecognizer.getLatestSpeechRecognizer());
        voice.close();voice.startNewPhrase();pump(30_000);
        assertFalse(voice.isEnabled());assertNull(ShadowSpeechRecognizer.getLatestSpeechRecognizer());
    }

    @Test public void phoneServiceCanBeSelectedDirectlyOnlyWithConsent() throws Exception {
        installPhoneService();
        voice.start("hi-IN",false,false,true);pump(0);
        assertTrue(voice.isOnDevice());
        voice.stop();
        voice.start("hi-IN",true,false,true);pump(0);
        assertFalse(voice.isOnDevice());
        SpeechRecognizer engine=ShadowSpeechRecognizer.getLatestSpeechRecognizer();
        Shadows.shadowOf(engine).triggerSupportResult(new RecognitionSupport.Builder().build());pump(0);
        assertEquals("hi-IN",Shadows.shadowOf(engine).getLastRecognizerIntent().getStringExtra(RecognizerIntent.EXTRA_LANGUAGE));
        listener(engine).onPartialResults(words("सूरह दो आयत दस"));
        assertEquals("सूरह दो आयत दस",updates.get(0).displayText);
    }

    @Test public void repeatedDisconnectedOfflineServiceUsesAlreadyConsentedPhoneFallback() throws Exception {
        installPhoneService();
        voice.start("ar", true, false);pump(0);
        SpeechRecognizer offline=ShadowSpeechRecognizer.getLatestSpeechRecognizer();
        Shadows.shadowOf(offline).triggerSupportResult(new RecognitionSupport.Builder()
            .setInstalledOnDeviceLanguages(Collections.singletonList("ar")).build());pump(0);
        RecognitionListener obsolete=null;
        for(int failure=0;failure<3;failure++){
            SpeechRecognizer current=ShadowSpeechRecognizer.getLatestSpeechRecognizer();
            assertTrue("The preferred service gets a bounded chance to recover",voice.isOnDevice());
            RecognitionListener callbacks=listener(current);callbacks.onReadyForSpeech(new Bundle());
            callbacks.onError(SpeechRecognizer.ERROR_SERVER_DISCONNECTED);obsolete=callbacks;
            assertTrue(Shadows.shadowOf(current).isDestroyed());
            pump(failure==0?500:failure==1?1000:2000);
        }
        assertTrue("Fallback preserves the user's on switch",voice.isEnabled());
        assertFalse("Repeated service disconnects must try the phone provider already allowed by the user",voice.isOnDevice());
        SpeechRecognizer fallback=ShadowSpeechRecognizer.getLatestSpeechRecognizer();
        assertNotSame(offline,fallback);
        Shadows.shadowOf(fallback).triggerSupportResult(new RecognitionSupport.Builder().build());pump(0);
        RecognitionListener fallbackCallbacks=listener(fallback);fallbackCallbacks.onReadyForSpeech(new Bundle());
        obsolete.onResults(words("obsolete offline words"));
        obsolete.onError(SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS);
        assertTrue(voice.isEnabled());assertTrue(updates.isEmpty());
        fallbackCallbacks.onResults(words("recognized by the chosen phone provider"));pump(300);
        assertEquals(1,updates.size());
        assertEquals("recognized by the chosen phone provider",updates.get(0).displayText);
        assertSame("A recovered phone provider is reused without oscillating back",fallback,ShadowSpeechRecognizer.getLatestSpeechRecognizer());
        assertFalse(voice.isOnDevice());
    }

    @Test public void missingReadinessCanFallbackButNeverStartsTheReplacementInBackground() throws Exception {
        installPhoneService();start(false,true);
        SpeechRecognizer lastOffline=null;RecognitionListener oldCallbacks=null;
        for(int failure=0;failure<3;failure++){
            lastOffline=ShadowSpeechRecognizer.getLatestSpeechRecognizer();oldCallbacks=listener(lastOffline);
            oldCallbacks.onRmsChanged(6f);oldCallbacks.onPartialResults(new Bundle());
            pump(12_000);
            assertTrue("Readiness timeout releases the unresponsive capture",Shadows.shadowOf(lastOffline).isDestroyed());
            if(failure<2)pump(failure==0?500:1000);
        }
        voice.setForeground(false);pump(30_000);
        assertTrue(voice.isEnabled());assertEquals(PersistentVoiceController.State.SUSPENDED,voice.state());
        assertSame("A queued fallback cannot create capture in the background",lastOffline,ShadowSpeechRecognizer.getLatestSpeechRecognizer());
        oldCallbacks.onReadyForSpeech(new Bundle());oldCallbacks.onResults(words("stale readiness result"));
        assertTrue(updates.isEmpty());
        voice.setForeground(true);pump(0);
        assertFalse("Foreground return resumes the consented replacement",voice.isOnDevice());
        SpeechRecognizer replacement=ShadowSpeechRecognizer.getLatestSpeechRecognizer();assertNotSame(lastOffline,replacement);
        Shadows.shadowOf(replacement).triggerSupportResult(new RecognitionSupport.Builder().build());pump(0);
        listener(replacement).onReadyForSpeech(new Bundle());
        assertEquals(PersistentVoiceController.State.LISTENING,voice.state());
    }

    @Test public void unavailablePhoneProviderAndOfflineOnlyConsentKeepExistingBoundedRetries() throws Exception {
        assertFalse(SpeechRecognizer.isRecognitionAvailable(app));
        start(true,true);
        for(int failure=0;failure<3;failure++){
            listener(ShadowSpeechRecognizer.getLatestSpeechRecognizer()).onError(SpeechRecognizer.ERROR_SERVER_DISCONNECTED);
            pump(500L<<failure);
        }
        assertTrue("No fallback target leaves the preferred service eligible to recover",voice.isOnDevice());
        assertTrue(voice.isEnabled());
        voice.stop();installPhoneService();start(true,false);
        for(int failure=0;failure<4;failure++){
            listener(ShadowSpeechRecognizer.getLatestSpeechRecognizer()).onError(SpeechRecognizer.ERROR_SERVER_DISCONNECTED);
            pump(500L<<failure);
            assertTrue("Service faults cannot expand offline-only consent",voice.isOnDevice());
        }
        assertTrue(voice.isEnabled());
    }

    @Test public void completedResultsAndNormalQuietEndpointsBreakTheServiceFaultStreak() throws Exception {
        installPhoneService();
        for(int terminal:new int[]{0,SpeechRecognizer.ERROR_SPEECH_TIMEOUT,SpeechRecognizer.ERROR_NO_MATCH}){
            voice.stop();start(true,true);
            for(int failure=0;failure<2;failure++){
                listener(ShadowSpeechRecognizer.getLatestSpeechRecognizer()).onError(SpeechRecognizer.ERROR_SERVER_DISCONNECTED);
                pump(failure==0?500:1000);
            }
            RecognitionListener healthy=listener(ShadowSpeechRecognizer.getLatestSpeechRecognizer());healthy.onReadyForSpeech(new Bundle());
            if(terminal==0)healthy.onResults(words("successfully recognized words"));else healthy.onError(terminal);
            pump(300);
            listener(ShadowSpeechRecognizer.getLatestSpeechRecognizer()).onError(SpeechRecognizer.ERROR_SERVER_DISCONNECTED);pump(500);
            assertTrue("A working completed request breaks consecutive service failures",voice.isOnDevice());
            assertTrue(voice.isEnabled());
        }
    }

    @Test public void audioContentionAndBusyErrorsDoNotTriggerTheServiceFallback() throws Exception {
        installPhoneService();start(true,true);
        for(int failure=0;failure<4;failure++){
            RecognitionListener callbacks=listener(ShadowSpeechRecognizer.getLatestSpeechRecognizer());callbacks.onReadyForSpeech(new Bundle());
            callbacks.onError(failure%2==0?SpeechRecognizer.ERROR_AUDIO:SpeechRecognizer.ERROR_RECOGNIZER_BUSY);
            pump(500L<<failure);
            assertTrue("Audio ownership and contention need their existing retry, not a provider change",voice.isOnDevice());
            assertTrue(voice.isEnabled());
        }
        listener(ShadowSpeechRecognizer.getLatestSpeechRecognizer()).onError(SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS);
        assertFalse(voice.isEnabled());assertEquals(PersistentVoiceController.State.UNAVAILABLE,voice.state());
    }

    /** Model a service advertised as installed whose factory fails before any callback can exist. */
    @Implements(SpeechRecognizer.class)
    public static class FailingFactory extends ShadowSpeechRecognizer {
        static int offlineAttempts;
        static boolean securityFailure;
        @Implementation protected static SpeechRecognizer createOnDeviceSpeechRecognizer(Context context) {
            offlineAttempts++;
            if(securityFailure)throw new SecurityException("Synthetic denied provider construction");
            throw new UnsupportedOperationException("Synthetic unavailable on-device service");
        }
    }

    /** Exercise the public startListening call's synchronous failure, before a result callback. */
    @Implements(className="android.speech.SpeechRecognizerImpl",isInAndroidSdk=false)
    public static class FailingOfflineStart extends ShadowSpeechRecognizerImpl {
        static int offlineAttempts;
        @Implementation protected void startListening(Intent intent) {
            if(intent.getBooleanExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE,false)) {
                offlineAttempts++;
                throw new IllegalStateException("Synthetic disconnected on-device start");
            }
            super.startListening(intent);
        }
    }

    @Implements(className="android.speech.SpeechRecognizerImpl",isInAndroidSdk=false)
    public static class PermissionDeniedSupport extends ShadowSpeechRecognizerImpl {
        @Implementation protected void checkRecognitionSupport(Intent intent, Executor executor,
                android.speech.RecognitionSupportCallback callback) {
            throw new SecurityException("Synthetic permission denial before recognition");
        }
    }

    @Test @Config(shadows=PermissionDeniedSupport.class)
    public void synchronousCapabilityPermissionFailureCannotFallThroughToCapture() throws Exception {
        installPhoneService();voice.start("ar",true,false);pump(30_000);
        SpeechRecognizer denied=ShadowSpeechRecognizer.getLatestSpeechRecognizer();assertNotNull(denied);
        assertNull("A thrown support permission failure must not be treated as optional introspection",Shadows.shadowOf(denied).getLastRecognizerIntent());
        assertTrue(Shadows.shadowOf(denied).isDestroyed());
        assertFalse(voice.isEnabled());assertEquals(PersistentVoiceController.State.UNAVAILABLE,voice.state());
        assertTrue(updates.isEmpty());
    }

    @Test @Config(shadows=FailingFactory.class)
    public void synchronousFactoryFailuresReachTheAlreadyConsentedPhoneProvider() throws Exception {
        installPhoneService();FailingFactory.offlineAttempts=0;FailingFactory.securityFailure=false;
        voice.start("ar",true,false);pump(0);
        assertEquals(1,FailingFactory.offlineAttempts);
        assertEquals(PersistentVoiceController.State.RETRYING,voice.state());
        pump(500);assertEquals(2,FailingFactory.offlineAttempts);
        pump(1000);assertEquals(3,FailingFactory.offlineAttempts);
        pump(300);
        SpeechRecognizer fallback=ShadowSpeechRecognizer.getLatestSpeechRecognizer();
        assertNotNull("A broken on-device factory must not retry forever when phone fallback is allowed",fallback);
        assertFalse(voice.isOnDevice());assertTrue(voice.isEnabled());
        Shadows.shadowOf(fallback).triggerSupportResult(new RecognitionSupport.Builder().build());pump(0);
        listener(fallback).onReadyForSpeech(new Bundle());
        listener(fallback).onResults(words("recognized by the allowed phone provider"));pump(300);
        assertEquals(1,updates.size());assertEquals(3,FailingFactory.offlineAttempts);
        assertEquals("The working fallback remains selected",fallback,ShadowSpeechRecognizer.getLatestSpeechRecognizer());
    }

    @Test @Config(shadows=FailingOfflineStart.class)
    public void synchronousStartFailuresUseBoundedRecoveryAndDoNotBlockTheReplacement() throws Exception {
        installPhoneService();FailingOfflineStart.offlineAttempts=0;
        SpeechRecognizer first=start(false,true);
        assertEquals(1,FailingOfflineStart.offlineAttempts);
        assertTrue("Failed startup releases its recognizer",Shadows.shadowOf(first).isDestroyed());
        pump(500);assertEquals(2,FailingOfflineStart.offlineAttempts);
        pump(1000);assertEquals(3,FailingOfflineStart.offlineAttempts);
        voice.setForeground(false);pump(10_000);
        assertEquals("A queued fallback cannot capture in the background",3,FailingOfflineStart.offlineAttempts);
        assertEquals(PersistentVoiceController.State.SUSPENDED,voice.state());
        voice.setForeground(true);pump(0);
        assertEquals("Foreground return must use the selected fallback, not retry a fourth broken start",3,FailingOfflineStart.offlineAttempts);
        assertEquals(PersistentVoiceController.State.STARTING,voice.state());
        SpeechRecognizer fallback=ShadowSpeechRecognizer.getLatestSpeechRecognizer();
        assertNotSame(first,fallback);assertFalse(voice.isOnDevice());
        Shadows.shadowOf(fallback).triggerSupportResult(new RecognitionSupport.Builder().build());pump(0);
        listener(fallback).onReadyForSpeech(new Bundle());
        assertEquals(PersistentVoiceController.State.LISTENING,voice.state());
        assertEquals(3,FailingOfflineStart.offlineAttempts);
    }

    @Test @Config(shadows=FailingFactory.class)
    public void failingFactoryCannotExpandOfflineOnlyConsentOrOverrideStop() throws Exception {
        installPhoneService();FailingFactory.offlineAttempts=0;FailingFactory.securityFailure=false;
        voice.start("ar",false,false);pump(0);
        pump(500);pump(1000);pump(2000);
        assertEquals(4,FailingFactory.offlineAttempts);
        assertNull("Offline-only policy cannot construct a phone recognizer",ShadowSpeechRecognizer.getLatestSpeechRecognizer());
        assertTrue(voice.isEnabled());assertEquals(PersistentVoiceController.State.RETRYING,voice.state());
        voice.stop();pump(30_000);
        assertEquals("Stop fences the queued factory retry",4,FailingFactory.offlineAttempts);
        assertFalse(voice.isEnabled());assertEquals(PersistentVoiceController.State.OFF,voice.state());
    }

    @Test @Config(shadows=FailingFactory.class)
    public void factorySecurityFailureRemainsFatalInsteadOfChangingProviders() throws Exception {
        installPhoneService();FailingFactory.offlineAttempts=0;FailingFactory.securityFailure=true;
        voice.start("ar",true,false);pump(30_000);
        assertEquals(1,FailingFactory.offlineAttempts);
        assertFalse(voice.isEnabled());assertEquals(PersistentVoiceController.State.UNAVAILABLE,voice.state());
        assertNull("A permission failure cannot be worked around with another provider",ShadowSpeechRecognizer.getLatestSpeechRecognizer());
    }

    @Test public void providerChangesAfterBackgroundDiscardOldLanguageCapabilities() throws Exception {
        installPhoneService();
        voice.start("ar",true,true);pump(0);
        SpeechRecognizer offline=ShadowSpeechRecognizer.getLatestSpeechRecognizer();
        Shadows.shadowOf(offline).triggerSupportResult(new RecognitionSupport.Builder()
            .setInstalledOnDeviceLanguages(Arrays.asList("ar-SA","hi-IN")).build());pump(0);
        assertEquals("ar-SA",Shadows.shadowOf(offline).getLastRecognizerIntent()
            .getStringExtra(RecognizerIntent.EXTRA_LANGUAGE));
        assertTrue(Shadows.shadowOf(offline).getLastRecognizerIntent()
            .hasExtra(RecognizerIntent.EXTRA_ENABLE_LANGUAGE_SWITCH));
        RecognitionListener obsolete=listener(offline);
        voice.setForeground(false);pump(0);
        ShadowSpeechRecognizer.setIsOnDeviceRecognitionAvailable(false);
        voice.setForeground(true);pump(0);
        SpeechRecognizer phone=ShadowSpeechRecognizer.getLatestSpeechRecognizer();
        assertNotSame(offline,phone);assertFalse(voice.isOnDevice());
        assertNull("A different provider must check its own capabilities before capture",
            Shadows.shadowOf(phone).getLastRecognizerIntent());
        obsolete.onResults(words("obsolete offline text"));
        Shadows.shadowOf(phone).triggerSupportResult(new RecognitionSupport.Builder().build());pump(0);
        Intent phoneRequest=Shadows.shadowOf(phone).getLastRecognizerIntent();
        assertEquals("The user's language is restored instead of the old provider's regional model",
            "ar",phoneRequest.getStringExtra(RecognizerIntent.EXTRA_LANGUAGE));
        assertFalse("Old downloaded models do not establish the new provider's switching support",
            phoneRequest.hasExtra(RecognizerIntent.EXTRA_ENABLE_LANGUAGE_SWITCH));
        assertFalse("Detection must not inherit regional models from the old provider",
            phoneRequest.getStringArrayListExtra(RecognizerIntent.EXTRA_LANGUAGE_DETECTION_ALLOWED_LANGUAGES).contains("ar-SA"));
        listener(phone).onResults(words("phone provider phrase"));pump(300);
        assertEquals(1,updates.size());
        // The reverse availability change must be handled even though suspension destroyed the old instance.
        voice.setForeground(false);ShadowSpeechRecognizer.setIsOnDeviceRecognitionAvailable(true);
        voice.setForeground(true);pump(0);
        SpeechRecognizer replacement=ShadowSpeechRecognizer.getLatestSpeechRecognizer();
        assertNotSame(phone,replacement);assertTrue(voice.isOnDevice());
        assertNull(Shadows.shadowOf(replacement).getLastRecognizerIntent());
        Shadows.shadowOf(replacement).triggerSupportResult(new RecognitionSupport.Builder()
            .setInstalledOnDeviceLanguages(Collections.singletonList("ar-EG")).build());pump(0);
        assertEquals("ar-EG",Shadows.shadowOf(replacement).getLastRecognizerIntent()
            .getStringExtra(RecognizerIntent.EXTRA_LANGUAGE));
    }

    @Test public void hintsChangedDuringCapabilityDiscoveryApplyOnlyToTheNextRequest() throws Exception {
        voice.setBiasingPhrases(Collections.singletonList("الحمد لله"));
        voice.start("ar",false,false);pump(0);
        SpeechRecognizer recognizer=ShadowSpeechRecognizer.getLatestSpeechRecognizer();
        voice.setBiasingPhrases(Collections.singletonList("إنما الأعمال بالنيات"));
        Shadows.shadowOf(recognizer).triggerSupportResult(new RecognitionSupport.Builder()
            .setInstalledOnDeviceLanguages(Collections.singletonList("ar")).build());pump(0);
        assertEquals("Support discovery and listening share one immutable hint snapshot",
            Collections.singletonList("الحمد لله"),Shadows.shadowOf(recognizer).getLastRecognizerIntent()
                .getStringArrayListExtra(RecognizerIntent.EXTRA_BIASING_STRINGS));
        listener(recognizer).onResults(words("recognized actual words"));pump(300);
        assertSame(recognizer,ShadowSpeechRecognizer.getLatestSpeechRecognizer());
        assertEquals(Collections.singletonList("إنما الأعمال بالنيات"),
            Shadows.shadowOf(recognizer).getLastRecognizerIntent()
                .getStringArrayListExtra(RecognizerIntent.EXTRA_BIASING_STRINGS));
        assertEquals("recognized actual words",updates.get(0).displayText);
    }

    @Test public void changingFutureHintsCannotDisableCurrentRequestBasicFallback() throws Exception {
        voice.setBiasingPhrases(Collections.singletonList("الحمد لله"));
        SpeechRecognizer original=start(true);
        voice.setBiasingPhrases(Collections.emptyList());
        listener(original).onError(SpeechRecognizer.ERROR_CLIENT);pump(300);
        SpeechRecognizer basic=ShadowSpeechRecognizer.getLatestSpeechRecognizer();
        assertNotSame("The request that actually carried hints gets its basic fallback",original,basic);
        assertFalse(Shadows.shadowOf(basic).getLastRecognizerIntent()
            .hasExtra(RecognizerIntent.EXTRA_BIASING_STRINGS));
        listener(basic).onResults(words("basic provider result"));pump(300);
        assertTrue(voice.isEnabled());assertEquals(1,updates.size());
    }

    @Test public void hintsForFutureRequestCannotInventOptionalExtrasOnTheCurrentOne() throws Exception {
        SpeechRecognizer original=start(true);
        voice.setBiasingPhrases(Collections.singletonList("الحمد لله"));
        listener(original).onError(SpeechRecognizer.ERROR_CLIENT);pump(300);
        assertSame("A real service fault keeps its bounded retry instead of an unrelated basic retry",
            original,ShadowSpeechRecognizer.getLatestSpeechRecognizer());
        pump(200);
        SpeechRecognizer retried=ShadowSpeechRecognizer.getLatestSpeechRecognizer();
        assertNotSame(original,retried);
        assertEquals("The next request still receives the newly supplied hints",
            Collections.singletonList("الحمد لله"),Shadows.shadowOf(retried).getLastRecognizerIntent()
                .getStringArrayListExtra(RecognizerIntent.EXTRA_BIASING_STRINGS));
    }

    @Test public void deviceMuteDuringCooldownPreventsAnAutomaticRestart() throws Exception {
        SpeechRecognizer original=start(false);
        listener(original).onError(SpeechRecognizer.ERROR_TOO_MANY_REQUESTS);
        android.media.AudioManager audio=app.getSystemService(android.media.AudioManager.class);
        try {
            audio.setMicrophoneMute(true);pump(5100);
            assertFalse(voice.isEnabled());assertEquals(PersistentVoiceController.State.UNAVAILABLE,voice.state());
            assertSame(original,ShadowSpeechRecognizer.getLatestSpeechRecognizer());
        } finally {audio.setMicrophoneMute(false);}
        pump(30000);assertFalse(voice.isEnabled());
        assertNotSame(original,start(false));
    }

    @Test public void activeMuteImmediatelyReleasesCaptureAndUnmuteNeedsAnotherTap() throws Exception {
        SpeechRecognizer original=start(true);
        RecognitionListener obsolete=listener(original);
        obsolete.onBeginningOfSpeech();
        obsolete.onPartialResults(words("unfinished old phrase"));
        assertEquals(PersistentVoiceController.State.HEARING,voice.state());
        AudioManager audio=app.getSystemService(AudioManager.class);
        try {
            audio.setMicrophoneMute(true);
            app.sendBroadcast(new Intent(AudioManager.ACTION_MICROPHONE_MUTE_CHANGED));pump(0);
            assertFalse("A user mute ends capture without waiting for a provider endpoint",voice.isEnabled());
            assertTrue(Shadows.shadowOf(original).isDestroyed());
            assertEquals(PersistentVoiceController.State.UNAVAILABLE,voice.state());
            int published=updates.size();
            obsolete.onResults(words("late words after mute"));
            obsolete.onReadyForSpeech(new Bundle());
            obsolete.onError(SpeechRecognizer.ERROR_SERVER);
            assertEquals("Muted capture cannot publish delayed text",published,updates.size());
            audio.setMicrophoneMute(false);
            app.sendBroadcast(new Intent(AudioManager.ACTION_MICROPHONE_MUTE_CHANGED));pump(TEN_MINUTES);
            assertFalse("Unmuting the device does not grant a new microphone session",voice.isEnabled());
            assertSame(original,ShadowSpeechRecognizer.getLatestSpeechRecognizer());
            SpeechRecognizer replacement=start(true);
            assertNotSame(original,replacement);
            listener(replacement).onResults(words("explicit new phrase"));
            assertEquals("Old provisional words stay discarded","explicit new phrase",
                updates.get(updates.size()-1).displayText);
        } finally {audio.setMicrophoneMute(false);}
    }

    @Test public void muteWhileCheckingCapabilitiesRejectsTheDelayedSupportReply() throws Exception {
        voice.start("ar",false,false);pump(0);
        SpeechRecognizer original=ShadowSpeechRecognizer.getLatestSpeechRecognizer();
        assertNull(Shadows.shadowOf(original).getLastRecognizerIntent());
        AudioManager audio=app.getSystemService(AudioManager.class);
        try {
            audio.setMicrophoneMute(true);
            app.sendBroadcast(new Intent(AudioManager.ACTION_MICROPHONE_MUTE_CHANGED));pump(0);
            assertFalse("Pending model discovery cannot keep an armed muted session",voice.isEnabled());
            assertTrue(Shadows.shadowOf(original).isDestroyed());
            audio.setMicrophoneMute(false);
            Shadows.shadowOf(original).triggerSupportResult(new RecognitionSupport.Builder()
                .setInstalledOnDeviceLanguages(Collections.singletonList("ar")).build());pump(30000);
            assertNull("A reply captured before mute cannot open the microphone later",
                Shadows.shadowOf(original).getLastRecognizerIntent());
            assertEquals(PersistentVoiceController.State.UNAVAILABLE,voice.state());
        } finally {audio.setMicrophoneMute(false);}
    }

    @Test public void muteDuringProviderCooldownCancelsIntentBeforeItsDeadline() throws Exception {
        SpeechRecognizer original=start(true);
        listener(original).onError(SpeechRecognizer.ERROR_TOO_MANY_REQUESTS);
        pump(100);
        AudioManager audio=app.getSystemService(AudioManager.class);
        try {
            audio.setMicrophoneMute(true);
            app.sendBroadcast(new Intent(AudioManager.ACTION_MICROPHONE_MUTE_CHANGED));pump(0);
            assertFalse("Mute takes effect during a cooldown, before the scheduled retry",voice.isEnabled());
            assertEquals(PersistentVoiceController.State.UNAVAILABLE,voice.state());
            audio.setMicrophoneMute(false);
            app.sendBroadcast(new Intent(AudioManager.ACTION_MICROPHONE_MUTE_CHANGED));
            voice.setForeground(false);voice.setForeground(true);pump(30000);
            assertSame("A short mute cannot be missed by a later retry",original,
                ShadowSpeechRecognizer.getLatestSpeechRecognizer());
            assertFalse(voice.isEnabled());
        } finally {audio.setMicrophoneMute(false);}
    }

    @Test public void unmutedNotificationsNeverInterruptAQuietProviderOrReenableStop() throws Exception {
        SpeechRecognizer original=start(true);
        for(int i=0;i<3;i++) {
            app.sendBroadcast(new Intent(AudioManager.ACTION_MICROPHONE_MUTE_CHANGED));pump(10);
        }
        assertTrue("Read actual mute state rather than treating every broadcast as a mute",voice.isEnabled());
        assertEquals(PersistentVoiceController.State.LISTENING,voice.state());
        assertFalse(Shadows.shadowOf(original).isDestroyed());
        voice.stop();
        AudioManager audio=app.getSystemService(AudioManager.class);
        try {
            audio.setMicrophoneMute(true);
            app.sendBroadcast(new Intent(AudioManager.ACTION_MICROPHONE_MUTE_CHANGED));pump(0);
            assertEquals("Notifications after Stop leave the user's off state unchanged",
                PersistentVoiceController.State.OFF,voice.state());
            voice.close();
            audio.setMicrophoneMute(false);
            app.sendBroadcast(new Intent(AudioManager.ACTION_MICROPHONE_MUTE_CHANGED));pump(TEN_MINUTES);
            assertEquals(PersistentVoiceController.State.OFF,voice.state());
            assertSame(original,ShadowSpeechRecognizer.getLatestSpeechRecognizer());
        } finally {audio.setMicrophoneMute(false);}
    }

    @Test public void muteMonitorBelongsOnlyToOneLiveForegroundSession() throws Exception {
        assertEquals(0,muteMonitorCount());
        SpeechRecognizer original=start(true);
        assertEquals(1,muteMonitorCount());
        for(org.robolectric.shadows.ShadowApplication.Wrapper receiver:Shadows.shadowOf(app).getRegisteredReceivers()) {
            if(!receiver.getIntentFilter().hasAction(AudioManager.ACTION_MICROPHONE_MUTE_CHANGED))continue;
            assertSame("The receiver registers with the application base, never a retired Activity",
                app.getBaseContext(),receiver.getContext());
            assertTrue("API33+ receivers explicitly remain unexported",
                (receiver.flags&Context.RECEIVER_NOT_EXPORTED)!=0);
        }
        voice.start("ar",false,false);
        voice.startNewPhrase();
        assertEquals("Idempotent starts and phrase changes cannot accumulate receivers",1,muteMonitorCount());
        voice.setForeground(false);assertEquals(0,muteMonitorCount());
        voice.setForeground(true);assertEquals(1,muteMonitorCount());
        pump(300);
        SpeechRecognizer replacement=ShadowSpeechRecognizer.getLatestSpeechRecognizer();
        assertNotSame(original,replacement);
        listener(replacement).onError(SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS);
        assertEquals("Fatal endpoints unregister the foreground observer",0,muteMonitorCount());
        start(true);assertEquals(1,muteMonitorCount());
        voice.stop();assertEquals(0,muteMonitorCount());
        start(true);assertEquals(1,muteMonitorCount());
        voice.close();assertEquals(0,muteMonitorCount());
    }

    private int muteMonitorCount() {
        int count=0;
        for(org.robolectric.shadows.ShadowApplication.Wrapper receiver:Shadows.shadowOf(app).getRegisteredReceivers())
            if(receiver.getIntentFilter().hasAction(AudioManager.ACTION_MICROPHONE_MUTE_CHANGED))count++;
        return count;
    }

    @Test public void rateLimitCooldownSurvivesBackgroundAndCannotStartCaptureEarly() throws Exception {
        SpeechRecognizer original=start(true);
        RecognitionListener obsolete=listener(original);
        obsolete.onError(SpeechRecognizer.ERROR_TOO_MANY_REQUESTS);
        pump(1000);voice.setForeground(false);pump(1000);
        voice.setForeground(true);pump(0);
        assertTrue(voice.isEnabled());
        assertEquals("Foreground return still respects the provider cooldown",
            PersistentVoiceController.State.RETRYING,voice.state());
        assertSame("Resuming the app cannot issue an early rate-limited request",original,
            ShadowSpeechRecognizer.getLatestSpeechRecognizer());
        obsolete.onResults(words("stale rejected request"));
        pump(2999);assertSame(original,ShadowSpeechRecognizer.getLatestSpeechRecognizer());
        pump(1);
        SpeechRecognizer replacement=ShadowSpeechRecognizer.getLatestSpeechRecognizer();
        assertNotSame(original,replacement);
        assertTrue(updates.isEmpty());
        listener(replacement).onReadyForSpeech(new Bundle());
        assertEquals(PersistentVoiceController.State.LISTENING,voice.state());
    }

    private void installPhoneService(){
        ResolveInfo resolved=new ResolveInfo();resolved.serviceInfo=new ServiceInfo();
        resolved.serviceInfo.packageName="com.aaris.test.speech";resolved.serviceInfo.name="PhoneSpeechService";
        Shadows.shadowOf(app.getPackageManager()).addResolveInfoForIntent(new Intent(RecognitionService.SERVICE_INTERFACE),resolved);
        assertTrue("A separate system provider is available in this fixture",SpeechRecognizer.isRecognitionAvailable(app));
    }

    private static final class TestInput implements PersistentVoiceController.AudioInput {
        int starts, closes;
        Runnable unavailable, denied;
        java.util.function.DoubleConsumer level;
        @Override public void attach(Intent intent) { intent.putExtra("test.input",true); }
        @Override public void start(Runnable unavailable,Runnable denied,java.util.function.DoubleConsumer level) {
            starts++;
            this.level=level;
            this.unavailable=unavailable;
            this.denied=denied;
        }
        @Override public void close() { closes++; }
    }

    private final List<Float> boostLevels=new ArrayList<>();
    private void withInput(PersistentVoiceController.InputFactory factory) {
        voice.close();
        voice = new PersistentVoiceController(app,new PersistentVoiceController.Listener(){
            @Override public void onStateChanged(PersistentVoiceController.State state,String detail) { }
            @Override public boolean followingReader() { return reader; }
            @Override public void onTranscript(VoiceTranscript.Update update) { updates.add(update); }
            @Override public void onLevel(float value) { boostLevels.add(value); }
        },factory);
        voice.setSoftVoice(true);
    }

    @Test public void boostOwnsOneLiveInputAndNeverRunsDuringDiscoveryOrInBackground() throws Exception {
        List<TestInput> inputs=new ArrayList<>();
        withInput(()->{TestInput input=new TestInput();inputs.add(input);return input;});
        voice.start("ar",false,false);pump(0);
        assertTrue(inputs.isEmpty());
        SpeechRecognizer provider=ShadowSpeechRecognizer.getLatestSpeechRecognizer();
        Shadows.shadowOf(provider).triggerSupportResult(new RecognitionSupport.Builder()
                .setInstalledOnDeviceLanguages(Collections.singletonList("ar")).build());pump(0);
        assertEquals(1,inputs.get(0).starts);
        assertTrue(Shadows.shadowOf(provider).getLastRecognizerIntent().getBooleanExtra("test.input",false));
        listener(provider).onEndOfSpeech();
        assertEquals(1,inputs.get(0).closes);
        listener(provider).onResults(words("الحمد لله"));pump(300);
        assertEquals(2,inputs.size());
        assertEquals(1,inputs.get(0).closes);
        inputs.get(0).unavailable.run();inputs.get(0).denied.run();pump(0);
        assertTrue(voice.usingSoftVoice());assertTrue(voice.isEnabled());
        voice.setForeground(false);assertEquals(1,inputs.get(1).closes);
        pump(10000);assertEquals(2,inputs.size());assertFalse(voice.usingSoftVoice());
        voice.setForeground(true);pump(0);assertEquals(3,inputs.size());
        voice.stop();assertEquals(1,inputs.get(2).closes);
    }

    @Test public void providerRejectingExternalAudioFallsBackOnceWithoutLosingHintsOrConsent() throws Exception {
        TestInput input=new TestInput();
        withInput(()->input);
        voice.setBiasingPhrases(Collections.singletonList("الحمد لله"));
        SpeechRecognizer provider=start(true);
        listener(provider).onError(SpeechRecognizer.ERROR_CLIENT);
        assertEquals(1,input.closes);pump(300);
        SpeechRecognizer next=ShadowSpeechRecognizer.getLatestSpeechRecognizer();
        assertNotSame(provider,next);
        Intent intent=Shadows.shadowOf(next).getLastRecognizerIntent();
        assertFalse(intent.hasExtra("test.input"));
        assertEquals(Collections.singletonList("الحمد لله"),intent.getStringArrayListExtra(RecognizerIntent.EXTRA_BIASING_STRINGS));
        assertTrue(voice.isOnDevice());assertTrue(voice.softVoiceUnavailable());
        listener(next).onResults(words("رب العالمين"));pump(300);
        assertEquals(1,input.starts);assertEquals("رب العالمين",updates.get(0).displayText);
    }

    @Test public void quickRetapDoesNotKeepOpeningAnUnsupportedInput() throws Exception {
        List<TestInput> pipes=new ArrayList<>();
        withInput(()->{TestInput input=new TestInput();pipes.add(input);return input;});
        SpeechRecognizer original=start(true);
        listener(original).onError(SpeechRecognizer.ERROR_AUDIO);pump(300);
        assertEquals(1,pipes.size());assertEquals(1,pipes.get(0).closes);
        assertFalse(voice.usingSoftVoice());
        voice.stop();SpeechRecognizer next=start(true);
        assertFalse(Shadows.shadowOf(next).getLastRecognizerIntent().hasExtra("test.input"));
        assertTrue(voice.isOnDevice());assertEquals(1,pipes.size());
        voice.stop();pump(61_000);
        start(true);assertTrue(voice.usingSoftVoice());assertEquals(2,pipes.size());
    }

    @Test public void rejectingOnePipeDoesNotDisableAnotherService() throws Exception {
        installPhoneService();
        List<TestInput> pipes=new ArrayList<>();
        withInput(()->{TestInput input=new TestInput();pipes.add(input);return input;});
        SpeechRecognizer original=start(true,true);
        listener(original).onError(SpeechRecognizer.ERROR_AUDIO);pump(300);
        assertFalse(voice.usingSoftVoice());
        listener(ShadowSpeechRecognizer.getLatestSpeechRecognizer()).onError(SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE);
        pump(300);
        SpeechRecognizer fallback=ShadowSpeechRecognizer.getLatestSpeechRecognizer();
        Shadows.shadowOf(fallback).triggerSupportResult(new RecognitionSupport.Builder().build());pump(0);
        assertFalse(voice.isOnDevice());assertTrue(voice.usingSoftVoice());assertEquals(2,pipes.size());
        pipes.get(0).unavailable.run();pump(0);
        assertTrue(voice.usingSoftVoice());assertEquals(0,pipes.get(1).closes);
    }

    @Test public void stalledPipeAndPermissionDenialHaveDifferentOutcomes() {
        TestInput first=new TestInput();withInput(()->first);start(true);
        first.unavailable.run();pump(0);pump(300);
        assertTrue(voice.softVoiceUnavailable());assertTrue(voice.isOnDevice());assertEquals(1,first.closes);
        TestInput second=new TestInput();withInput(()->second);start(true,true);
        second.denied.run();pump(0);
        assertFalse(voice.isEnabled());assertEquals(1,second.closes);
        assertEquals(PersistentVoiceController.State.UNAVAILABLE,voice.state());
    }

    @Test public void realBoostIntentDescribesMonoPcmAndReleasesItsDescriptor() throws Exception {
        SoftVoiceInput input=new SoftVoiceInput();
        Intent request=new Intent();
        try {
            input.attach(request);
            assertEquals(16000,request.getIntExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE,0));
            assertEquals(1,request.getIntExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT,0));
            assertEquals(android.media.AudioFormat.ENCODING_PCM_16BIT,
                    request.getIntExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING,0));
            assertNotNull(request.getParcelableExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE,android.os.ParcelFileDescriptor.class));
        } finally { input.close(); }
    }

    @Test public void softCapturePassesOneConditionedFrameToTheProviderPipe() throws Exception {
        java.util.concurrent.CountDownLatch sent=new java.util.concurrent.CountDownLatch(1);
        AtomicInteger attempts=new AtomicInteger(),failures=new AtomicInteger();
        org.robolectric.shadows.ShadowAudioRecord.setSource(new org.robolectric.shadows.ShadowAudioRecord.AudioRecordSource(){
            @Override public int readInShortArray(short[] data,int offset,int size,boolean blocking) {
                int call=attempts.incrementAndGet();
                if(call>2){sent.countDown();return 0;}
                int count=Math.min(160,size);
                for(int i=0;i<count;i++)data[offset+i]=(short)(i%2==0?180:-180);
                return count;
            }
        });
        SoftVoiceInput input=new SoftVoiceInput();
        try {
            Intent request=new Intent(); input.attach(request);
            android.os.ParcelFileDescriptor read=request.getParcelableExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE,android.os.ParcelFileDescriptor.class);
            assertNotNull(read);
            double[] meter={0};
            input.start(()->{failures.incrementAndGet();sent.countDown();},()->{failures.incrementAndGet();sent.countDown();},v->meter[0]=v);
            assertTrue(sent.await(5,java.util.concurrent.TimeUnit.SECONDS));assertEquals(0,failures.get());
            assertTrue("The provider does not have to send RMS for quiet input to be visible",meter[0]>0&&meter[0]<=1);
            try(java.io.InputStream audio=new android.os.ParcelFileDescriptor.AutoCloseInputStream(read)){
                byte[] pcm=audio.readNBytes(640);
                assertEquals(640,pcm.length);
                java.nio.ByteBuffer samples=java.nio.ByteBuffer.wrap(pcm).order(java.nio.ByteOrder.LITTLE_ENDIAN);
                assertTrue(samples.getShort(636)>180);assertTrue(samples.getShort(638)<-180);
            }
        } finally {
            input.close();
            org.robolectric.shadows.ShadowAudioRecord.clearSource();
        }
    }

    @Test public void repeatedImmediateEmptyBoostResponsesRetryOnTheStandardMic() throws Exception {
        TestInput input=new TestInput();withInput(()->input);
        SpeechRecognizer engine=start(true);
        for(int i=0;i<3;i++){
            listener(engine).onError(SpeechRecognizer.ERROR_NO_MATCH);pump(300);
            engine=ShadowSpeechRecognizer.getLatestSpeechRecognizer();
        }
        assertTrue(voice.isEnabled());assertTrue(voice.isOnDevice());
        assertEquals(3,input.starts);assertEquals(3,input.closes);
        assertFalse(Shadows.shadowOf(engine).getLastRecognizerIntent().hasExtra("test.input"));
    }

    @Test public void boostErrorsAfterSpeechEndKeepHintsAndRetryOnlyTheCapturePath() throws Exception {
        for(int error:new int[]{SpeechRecognizer.ERROR_CLIENT,SpeechRecognizer.ERROR_AUDIO,
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY}) {
            TestInput input=new TestInput();withInput(()->input);
            voice.setBiasingPhrases(Collections.singletonList("الحمد لله"));
            SpeechRecognizer original=start(true);
            listener(original).onEndOfSpeech();
            assertEquals("The endpoint releases capture before final recognition",1,input.closes);
            assertFalse(voice.usingSoftVoice());
            listener(original).onError(error);pump(300);
            SpeechRecognizer replacement=ShadowSpeechRecognizer.getLatestSpeechRecognizer();
            assertNotSame("An external-input error gets a fresh standard capture request",original,replacement);
            Intent request=Shadows.shadowOf(replacement).getLastRecognizerIntent();assertNotNull(request);
            assertFalse(request.hasExtra("test.input"));
            assertEquals("Retrying the input must preserve source hints",Collections.singletonList("الحمد لله"),
                request.getStringArrayListExtra(RecognizerIntent.EXTRA_BIASING_STRINGS));
            assertTrue("The capture fallback retains offline-only consent",voice.isOnDevice());
            assertTrue(voice.softVoiceUnavailable());assertTrue(voice.isEnabled());
            assertEquals(1,input.starts);assertEquals(1,input.closes);
        }
    }

    @Test public void repeatedEmptyBoostEndpointsRememberTheirClosedCapturePath() throws Exception {
        TestInput input=new TestInput();withInput(()->input);
        SpeechRecognizer engine=start(true);
        for(int i=0;i<3;i++) {
            listener(engine).onEndOfSpeech();
            assertFalse("Only recognition remains after the speech endpoint",voice.usingSoftVoice());
            listener(engine).onError(SpeechRecognizer.ERROR_NO_MATCH);pump(300);
            engine=ShadowSpeechRecognizer.getLatestSpeechRecognizer();
        }
        assertTrue("Repeated immediate empty boost requests fall back to standard input",voice.softVoiceUnavailable());
        assertTrue(voice.isOnDevice());assertTrue(voice.isEnabled());
        assertEquals(3,input.starts);assertEquals(3,input.closes);
        assertFalse(Shadows.shadowOf(engine).getLastRecognizerIntent().hasExtra("test.input"));
    }

    @Test public void closedBoostPipeCallbacksCannotDiscardAnAwaitedFinalResult() throws Exception {
        TestInput input=new TestInput();withInput(()->input);
        SpeechRecognizer engine=start(true);RecognitionListener callbacks=listener(engine);
        callbacks.onBeginningOfSpeech();callbacks.onEndOfSpeech();
        input.unavailable.run();input.denied.run();pump(0);
        assertEquals("Capture shutdown cannot supersede a valid pending final",PersistentVoiceController.State.PROCESSING,voice.state());
        assertTrue(voice.isEnabled());assertFalse(Shadows.shadowOf(engine).isDestroyed());
        callbacks.onResults(words("الحمد لله"));
        assertEquals(1,updates.size());assertEquals("الحمد لله",updates.get(0).displayText);
        assertEquals(1,input.closes);
    }

    @Test public void liveMuteClosesBoostAndRevokesBothInputAndProviderCallbacks() throws Exception {
        List<TestInput> inputs=new ArrayList<>();
        withInput(()->{TestInput input=new TestInput();inputs.add(input);return input;});
        SpeechRecognizer original=start(true);RecognitionListener callbacks=listener(original);
        assertEquals(1,muteMonitorCount());assertTrue(voice.usingSoftVoice());
        AudioManager audio=app.getSystemService(AudioManager.class);
        try {
            audio.setMicrophoneMute(true);
            app.sendBroadcast(new Intent(AudioManager.ACTION_MICROPHONE_MUTE_CHANGED));pump(0);
            assertFalse(voice.isEnabled());assertFalse(voice.usingSoftVoice());
            assertEquals(1,inputs.get(0).closes);assertEquals(0,muteMonitorCount());
            assertTrue(Shadows.shadowOf(original).isDestroyed());
            inputs.get(0).unavailable.run();inputs.get(0).denied.run();
            callbacks.onResults(words("obsolete boosted speech"));pump(0);
            assertTrue(updates.isEmpty());
            audio.setMicrophoneMute(false);
            app.sendBroadcast(new Intent(AudioManager.ACTION_MICROPHONE_MUTE_CHANGED));pump(30000);
            assertFalse("Unmute grants no new boosted or standard capture",voice.isEnabled());
            assertEquals(1,inputs.size());assertSame(original,ShadowSpeechRecognizer.getLatestSpeechRecognizer());
            SpeechRecognizer replacement=start(true);
            assertNotSame(original,replacement);assertEquals(2,inputs.size());
            assertTrue(voice.usingSoftVoice());assertEquals(1,muteMonitorCount());
            assertEquals(1,inputs.get(1).starts);
        } finally {audio.setMicrophoneMute(false);}
    }

    @Test public void boostedLevelsCoalesceAndStopAtTheEndpointWithoutAffectingSpeech() throws Exception {
        TestInput input=new TestInput();withInput(()->input);
        SpeechRecognizer engine=start(true);
        boostLevels.clear();
        listener(engine).onRmsChanged(9f);
        for(int i=0;i<100;i++)input.level.accept(i/100d);
        pump(0);
        assertEquals(Collections.singletonList(.99f),boostLevels);
        assertTrue(updates.isEmpty());assertEquals(PersistentVoiceController.State.LISTENING,voice.state());
        input.level.accept(.25);listener(engine).onEndOfSpeech();pump(0);
        assertEquals(1,boostLevels.size());
        assertEquals(PersistentVoiceController.State.PROCESSING,voice.state());
    }

    @Test public void anAudioErrorAfterTheEndpointStillFallsBackFromBoost() throws Exception {
        TestInput input=new TestInput(); withInput(()->input);
        SpeechRecognizer engine=start(true,true);
        RecognitionListener previous=listener(engine);
        previous.onEndOfSpeech();
        assertEquals(1,input.closes);assertFalse(voice.usingSoftVoice());
        // A stale capture error must not interrupt the pending result.
        input.unavailable.run();pump(0);
        assertEquals(PersistentVoiceController.State.PROCESSING,voice.state());
        previous.onError(SpeechRecognizer.ERROR_AUDIO);pump(300);
        assertTrue(voice.softVoiceUnavailable());
        assertTrue(voice.isOnDevice());assertTrue(voice.isEnabled());
        assertEquals(1,input.starts);assertEquals(1,input.closes);
        SpeechRecognizer standard=ShadowSpeechRecognizer.getLatestSpeechRecognizer();
        assertNotSame(engine,standard);
        previous.onError(SpeechRecognizer.ERROR_CLIENT);
        listener(standard).onResults(words("الحمد لله"));pump(300);
        assertEquals(1,updates.size()); assertEquals(1,input.starts);
    }

    @Test public void rapidEmptyEndpointsDoNotReopenAnUnsupportedPipeForever() throws Exception {
        TestInput input=new TestInput(); withInput(()->input);
        SpeechRecognizer engine=start(true);
        for(int i=0;i<3;i++){
            listener(engine).onEndOfSpeech();
            listener(engine).onResults(new Bundle());pump(300);
            engine=ShadowSpeechRecognizer.getLatestSpeechRecognizer();
        }
        assertTrue(voice.softVoiceUnavailable());
        assertEquals(3,input.closes);assertEquals(3,input.starts);
        assertFalse(Shadows.shadowOf(engine).getLastRecognizerIntent().hasExtra("test.input"));
    }

    @Test public void segmentAfterBoostEofCannotLeaveASilentPipeListeningForever() throws Exception {
        TestInput input=new TestInput();withInput(()->input);
        SpeechRecognizer engine=start(true);
        RecognitionListener callbacks=listener(engine);
        callbacks.onEndOfSpeech();pump(14_000);
        callbacks.onSegmentResults(words("الحمد لله"));
        assertEquals(1,updates.size());assertTrue(updates.get(0).isFinal);
        assertEquals(1,input.closes);assertFalse(voice.usingSoftVoice());
        assertEquals(PersistentVoiceController.State.PROCESSING,voice.state());
        pump(999);assertFalse(Shadows.shadowOf(engine).isDestroyed());
        pump(1);assertTrue(Shadows.shadowOf(engine).isDestroyed());
        pump(300);
        assertTrue(voice.softVoiceUnavailable());assertTrue(voice.isOnDevice());
        assertNotSame(engine,ShadowSpeechRecognizer.getLatestSpeechRecognizer());
        callbacks.onResults(words("late provider result"));assertEquals(1,updates.size());
    }

    @Test public void normalSegmentedBoostCanContinueAndRearmAfterARealTerminal() throws Exception {
        List<TestInput> inputs=new ArrayList<>();
        withInput(()->{TestInput next=new TestInput();inputs.add(next);return next;});
        SpeechRecognizer engine=start(true);
        RecognitionListener callbacks=listener(engine);
        callbacks.onSegmentResults(words("الحمد لله"));pump(20_000);
        assertEquals(PersistentVoiceController.State.LISTENING,voice.state());
        assertTrue(voice.usingSoftVoice());assertEquals(0,inputs.get(0).closes);
        callbacks.onEndOfSpeech();
        callbacks.onSegmentResults(words("رب العالمين"));
        callbacks.onEndOfSegmentedSession();pump(300);
        assertEquals(2,updates.size());assertEquals(2,inputs.size());
        assertEquals(1,inputs.get(0).closes);assertEquals(1,inputs.get(1).starts);
        assertSame(engine,ShadowSpeechRecognizer.getLatestSpeechRecognizer());
        assertTrue(voice.usingSoftVoice());assertFalse(voice.softVoiceUnavailable());
        listener(engine).onReadyForSpeech(new Bundle());pump(20_000);
        assertTrue(voice.usingSoftVoice());
    }

    @Test public void optionalInputFactoryFailureDoesNotLoopOrChangeSpeechProvider() throws Exception {
        AtomicInteger attempts=new AtomicInteger();
        withInput(()->{attempts.incrementAndGet();throw new IllegalStateException("Pipe unavailable");});
        voice.setBiasingPhrases(Collections.singletonList("الحمد لله"));
        SpeechRecognizer engine=start(true,true);
        assertTrue(voice.softVoiceUnavailable());assertTrue(voice.isOnDevice());
        assertEquals(PersistentVoiceController.State.LISTENING,voice.state());
        assertEquals(Collections.singletonList("الحمد لله"),Shadows.shadowOf(engine).getLastRecognizerIntent()
                .getStringArrayListExtra(RecognizerIntent.EXTRA_BIASING_STRINGS));
        listener(engine).onResults(words("الحمد لله"));pump(300);
        assertEquals(1,attempts.get());assertTrue(voice.isOnDevice());assertEquals(1,updates.size());
    }

    @Test public void optionalInputFactoryPermissionFailureNeverFallsBack() {
        withInput(()->{throw new SecurityException("Denied");});
        voice.start("ar",true,false);pump(0);
        SpeechRecognizer engine=ShadowSpeechRecognizer.getLatestSpeechRecognizer();
        Shadows.shadowOf(engine).triggerSupportResult(new RecognitionSupport.Builder()
                .setInstalledOnDeviceLanguages(Collections.singletonList("ar")).build());pump(30_000);
        assertFalse(voice.isEnabled());assertEquals(PersistentVoiceController.State.UNAVAILABLE,voice.state());
        assertTrue(Shadows.shadowOf(engine).isDestroyed());
        assertSame(engine,ShadowSpeechRecognizer.getLatestSpeechRecognizer());
    }

    @Test public void timedOutBoostResultRetriesTheSameProviderWithStandardAudio() throws Exception {
        TestInput input=new TestInput();withInput(()->input);
        SpeechRecognizer engine=start(true,true);
        listener(engine).onEndOfSpeech();pump(15300);
        assertTrue(voice.softVoiceUnavailable());assertTrue(voice.isOnDevice());
        assertFalse(voice.usingSoftVoice());assertEquals(1,input.closes);
        assertNotSame(engine,ShadowSpeechRecognizer.getLatestSpeechRecognizer());
    }

    @Test public void oneBackpressuredFrameCanRetryButABrokenPipeCannotLoop() throws Exception {
        final class FakePipe extends java.io.OutputStream {
            int attempts, busy, written;
            int errno = android.system.OsConstants.EAGAIN;
            @Override public void write(int value) { fail("Each frame must be written atomically"); }
            @Override public void write(byte[] frame) throws java.io.IOException {
                if (++attempts <= busy)
                    throw new java.io.IOException(new android.system.ErrnoException("write",errno));
                written += frame.length;
            }
        }
        byte[] frame = new byte[640];
        FakePipe pipe = new FakePipe();
        pipe.busy = 2;
        SoftVoiceInput.writeFrame(pipe,frame);
        assertEquals(3,pipe.attempts);
        assertEquals(640,pipe.written);
        pipe.attempts = 0;
        pipe.busy = 100;
        assertThrows(java.io.IOException.class,()->SoftVoiceInput.writeFrame(pipe,frame));
        assertEquals(5,pipe.attempts);
        pipe.attempts = 0;
        pipe.errno = android.system.OsConstants.EPIPE;
        assertThrows(java.io.IOException.class,()->SoftVoiceInput.writeFrame(pipe,frame));
        assertEquals(1,pipe.attempts);
        assertEquals(640,pipe.written);
    }

    @Test public void optionalDiscoveryCannotSwallowTheFirstTwoSecondsOfSpeech() throws Exception {
        voice.start("ar",false,false);
        pump(0);
        SpeechRecognizer engine = ShadowSpeechRecognizer.getLatestSpeechRecognizer();
        assertNull(Shadows.shadowOf(engine).getLastRecognizerIntent());
        pump(460);
        Intent intent = Shadows.shadowOf(engine).getLastRecognizerIntent();
        assertNotNull(intent);
        assertFalse(intent.hasExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION));
        listener(engine).onPartialResults(words("ربنا آتنا"));
        Shadows.shadowOf(engine).triggerSupportResult(new RecognitionSupport.Builder()
                .setInstalledOnDeviceLanguages(List.of("hi-IN")).build());
        pump(100);
        assertEquals(PersistentVoiceController.State.HEARING,voice.state());
        assertEquals("ربنا آتنا",updates.get(0).displayText);
    }

    @Test public void autoSearchUsesAvailableRegionalModelsWithoutSendingAudioElsewhere() throws Exception {
        voice.start("ar",false,true);
        pump(0);
        SpeechRecognizer engine = ShadowSpeechRecognizer.getLatestSpeechRecognizer();
        Shadows.shadowOf(engine).triggerSupportResult(new RecognitionSupport.Builder()
                .setInstalledOnDeviceLanguages(List.of("ur-PK","hi-IN","en-IN")).build());
        pump(0);
        Intent intent = Shadows.shadowOf(engine).getLastRecognizerIntent();
        assertEquals("hi-IN",intent.getStringExtra(RecognizerIntent.EXTRA_LANGUAGE));
        assertEquals(List.of("ur-PK","hi-IN","en-IN"),
                intent.getStringArrayListExtra(RecognizerIntent.EXTRA_LANGUAGE_SWITCH_ALLOWED_LANGUAGES));
        assertTrue(voice.isOnDevice());
        listener(engine).onResults(words("सूरह बकरा آیت ۲۵۵"));
        assertEquals("सूरह बकरा آیت ۲۵۵",updates.get(0).displayText);
    }

    @Test public void fixedLanguageStartsPromptlyWithoutACapabilityReply() {
        voice.start("ar",false,false);pump(0);
        SpeechRecognizer engine=ShadowSpeechRecognizer.getLatestSpeechRecognizer();
        assertNull(Shadows.shadowOf(engine).getLastRecognizerIntent());
        pump(200);
        assertEquals("ar",Shadows.shadowOf(engine).getLastRecognizerIntent().getStringExtra(RecognizerIntent.EXTRA_LANGUAGE));
        assertTrue(voice.isOnDevice());
    }

    @Test public void frozenFirstReaderPartialCannotHoldTheMicForTenMinutes() throws Exception {
        reader=true;
        SpeechRecognizer engine=start(true);
        RecognitionListener events=listener(engine);
        AtomicInteger stops=countStopListening(engine);
        events.onBeginningOfSpeech();pump(1500);
        events.onPartialResults(words("الرحمن"));pump(9000);
        events.onPartialResults(words("الرَّحْمَنُ","الرحيم"));pump(8999);
        assertEquals(0,stops.get());
        pump(1);assertEquals(1,stops.get());
        events.onResults(words("الرحمن الرحيم"));
        assertTrue(updates.get(updates.size()-1).isFinal);
        pump(300);assertTrue(voice.isEnabled());
        assertNotSame(events,listener(engine));
    }

    @Test public void frozenStreamingReaderRestartsAndStillAcceptsAQueuedFinal() throws Exception {
        reader=true;
        SpeechRecognizer engine=start(true);
        RecognitionListener events=listener(engine);
        AtomicInteger stops=countStopListening(engine);
        events.onPartialResults(words("الحمد"));pump(150);
        events.onPartialResults(words("الحمد لله"));pump(7900);
        assertEquals(0,stops.get());
        events.onPartialResults(words("الحمد لله رب"));pump(7999);
        assertEquals(0,stops.get());
        pump(1);assertEquals(1,stops.get());
        events.onSegmentResults(words("الحمد لله رب العالمين"));pump(3500);
        assertTrue(updates.get(updates.size()-1).isFinal);
        assertTrue(Shadows.shadowOf(engine).isDestroyed());
        assertTrue(voice.isEnabled());
    }

    @Test public void changingAlternativesDoNotKeepAFrozenPrimaryAlive() throws Exception {
        SpeechRecognizer engine = start(true);
        RecognitionListener events = listener(engine);
        AtomicInteger stops = countStopListening(engine);
        events.onPartialResults(words("الحمد"));
        pump(400);
        events.onPartialResults(words("الحمد لله"));
        for (int i=0;i<11;i++) {
            pump(1000);
            events.onPartialResults(words("الحمد لله","بديل "+i));
        }
        assertEquals(0,stops.get());
        pump(1000);
        assertEquals(1,stops.get());
        assertEquals(PersistentVoiceController.State.PROCESSING,voice.state());
        pump(3500);
        assertTrue(Shadows.shadowOf(engine).isDestroyed());
        events.onResults(words("obsolete endpoint"));
        assertFalse(updates.get(updates.size()-1).displayText.contains("obsolete"));
    }

    @Test public void continuousReaderKeepsOnePipeAcrossEndpointsAndClosesOnStop() throws Exception {
        reader = true;
        TestInput input = new TestInput();
        withInput(()->input);
        SpeechRecognizer engine = start(true);
        Intent request = Shadows.shadowOf(engine).getLastRecognizerIntent();
        assertEquals(RecognizerIntent.EXTRA_AUDIO_SOURCE,request.getStringExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION));
        RecognitionListener events = listener(engine);
        events.onEndOfSpeech();
        pump(230);
        events.onSegmentResults(words("الحمد لله رب العالمين"));
        pump(1000);
        events.onSegmentResults(words("الرحمن الرحيم"));
        assertEquals(0,input.closes);
        assertEquals(1,input.starts);
        assertEquals(2,updates.size());
        assertNotEquals(updates.get(0).utteranceId,updates.get(1).utteranceId);
        events.onEndOfSpeech();
        voice.stop();
        assertEquals(1,input.closes);
        pump(16000);
        assertEquals(1,input.closes);
        assertFalse(voice.isEnabled());
    }

    @Test public void duplicateReaderEndpointCannotKeepExternalAudioOpen() throws Exception {
        reader = true;
        TestInput input = new TestInput();
        withInput(()->input);
        RecognitionListener events = listener(start(true));
        events.onEndOfSpeech();
        pump(400);
        events.onEndOfSpeech();
        pump(151);
        assertEquals(1,input.closes);
        events.onSegmentResults(words("رب العالمين"));
        assertFalse(voice.usingSoftVoice());
        assertEquals(PersistentVoiceController.State.PROCESSING,voice.state());
    }

    @Test public void rejectedReaderSegmentationFallsBackWithoutLosingBoostOrLanguage() throws Exception {
        reader = true;
        TestInput input = new TestInput();
        withInput(()->input);
        SpeechRecognizer engine = start(true);
        listener(engine).onError(SpeechRecognizer.ERROR_CLIENT);
        pump(500);
        SpeechRecognizer replacement = ShadowSpeechRecognizer.getLatestSpeechRecognizer();
        assertNotSame(engine,replacement);
        Intent request = Shadows.shadowOf(replacement).getLastRecognizerIntent();
        assertFalse(request.hasExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION));
        assertTrue(request.getBooleanExtra("test.input",false));
        assertEquals(2,input.starts);
        assertEquals(1,input.closes);
        assertEquals("ar",request.getStringExtra(RecognizerIntent.EXTRA_LANGUAGE));
        assertTrue(voice.isOnDevice());
    }

    private SpeechRecognizer start(boolean ready) {
        return start(ready,false);
    }

    private SpeechRecognizer start(boolean ready,boolean allowPhoneProvider) {
        voice.start("ar", allowPhoneProvider, false);
        pump(0);
        SpeechRecognizer recognizer = ShadowSpeechRecognizer.getLatestSpeechRecognizer();
        assertNotNull(recognizer);
        Shadows.shadowOf(recognizer).triggerSupportResult(new RecognitionSupport.Builder()
            .setInstalledOnDeviceLanguages(Collections.singletonList("ar")).build());
        pump(0);
        if (ready) Shadows.shadowOf(recognizer).triggerOnReadyForSpeech(new Bundle());
        pump(0);
        return recognizer;
    }

    private static Bundle words(String... values) {
        Bundle bundle = new Bundle();
        bundle.putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, new ArrayList<>(Arrays.asList(values)));
        return bundle;
    }

    private static RecognitionListener listener(SpeechRecognizer recognizer) throws Exception {
        Method getState = ShadowSpeechRecognizer.class.getDeclaredMethod("getState");
        getState.setAccessible(true);
        Object state = getState.invoke(Shadows.shadowOf(recognizer));
        return (RecognitionListener) field(state, "recognitionListener").get(state);
    }

    /** Count the actual framework stopListening call; do not replace controller logic. */
    private static AtomicInteger countStopListening(SpeechRecognizer recognizer) throws Exception {
        Object implementation = field(recognizer, "mDelegate").get(recognizer);
        Field serviceField = field(implementation, "mService");
        Object service = serviceField.get(implementation);
        assertNotNull(service);
        Class<?> contract = Class.forName("android.speech.IRecognitionService");
        AtomicInteger calls = new AtomicInteger();
        Object counting = Proxy.newProxyInstance(contract.getClassLoader(), new Class<?>[]{contract}, (proxy, method, args) -> {
            if (method.getName().equals("stopListening")) calls.incrementAndGet();
            try { return method.invoke(service, args); }
            catch (InvocationTargetException exception) { throw exception.getCause(); }
        });
        serviceField.set(implementation, counting);
        return calls;
    }

    private static Field field(Object target, String name) throws Exception {
        for (Class<?> type = target.getClass(); type != null; type = type.getSuperclass()) {
            try {
                Field field = type.getDeclaredField(name);
                field.setAccessible(true);
                return field;
            } catch (NoSuchFieldException ignored) { }
        }
        throw new NoSuchFieldException(name);
    }

    private static void pump(long milliseconds) {
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(milliseconds));
    }
}

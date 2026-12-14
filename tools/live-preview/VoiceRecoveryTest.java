package com.aaris.quran;

import static org.junit.Assert.*;

import android.Manifest;
import android.app.Application;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ResolveInfo;
import android.content.pm.ServiceInfo;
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

/** Actual controller scheduling/provider lifecycle tests; no microphone audio is simulated. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=35,application=Application.class)
@LooperMode(LooperMode.Mode.PAUSED)
public final class VoiceRecoveryTest {
    private static final long TEN_MINUTES = 600_000;
    private Application app;
    private PersistentVoiceController voice;
    private final List<VoiceTranscript.Update> updates = new ArrayList<>();

    @Before public void permissionAndProvider() {
        app = RuntimeEnvironment.getApplication();
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO);
        ShadowSpeechRecognizer.setIsOnDeviceRecognitionAvailable(true);
        voice = new PersistentVoiceController(app, new PersistentVoiceController.Listener() {
            @Override public void onStateChanged(PersistentVoiceController.State state, String detail) { }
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

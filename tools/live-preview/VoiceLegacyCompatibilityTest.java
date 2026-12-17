package com.aaris.quran;

import static org.junit.Assert.*;

import android.Manifest;
import android.app.Application;
import android.content.Intent;
import android.media.AudioManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Looper;
import android.speech.RecognitionSupport;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;

import com.aaris.quran.core.VoiceTranscript;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowSpeechRecognizer;

/** Actual Android 13 framework compatibility; no newer speech-span classes are imported. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=33,application=Application.class,manifest=Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
public final class VoiceLegacyCompatibilityTest {
    @Test public void frameworkHasNoApi34SpeechSpanClasses() throws Exception {
        assertEquals(33,Build.VERSION.SDK_INT);
        assertEquals(33,RuntimeEnvironment.getApiLevel());
        for(String name:Arrays.asList("android.speech.AlternativeSpan","android.speech.AlternativeSpans")){
            try{
                Class.forName(name,false,SpeechRecognizer.class.getClassLoader());
                fail("Android 13 must not contain the API34 class "+name);
            }catch(ClassNotFoundException expected){ }
        }
        assertEquals(Collections.singletonList("قل هو الله أحد"),VoiceResultCandidates.read(words("قل هو الله أحد")));
    }

    @Test public void wholeResultsKeepProviderOrderAndUsefulWhitespaceDeduplication() {
        Bundle result=words("  الحمد لله  ","الحمد\tلله","الحمد\u00a0لله","الحمد  لله","الحمد لله","رب العالمين");
        assertEquals(Arrays.asList("  الحمد لله  ","رب العالمين"),VoiceResultCandidates.read(result));
        assertEquals("The provider's primary remains untouched","  الحمد لله  ",
                result.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).get(0));
        assertEquals(Arrays.asList("one","two","three","four","five"),
                VoiceResultCandidates.read(words("one","two","three","four","five","six")));
    }

    @Test public void emptyAndMalformedWholeResultsStaySafeWithoutOptionalApis() {
        assertTrue(VoiceResultCandidates.read(null).isEmpty());
        assertTrue(VoiceResultCandidates.read(new Bundle()).isEmpty());
        assertTrue(VoiceResultCandidates.read(words(null,"", "  ")).isEmpty());
        Bundle wrongType=new Bundle();wrongType.putInt(SpeechRecognizer.RESULTS_RECOGNITION,7);
        assertTrue(VoiceResultCandidates.read(wrongType).isEmpty());
        Bundle usable=words("لا إله إلا الله");
        // The optional API34 metadata key is deliberately plain text on this older framework.
        usable.putString("results_alternatives","malformed optional metadata");
        assertEquals(Collections.singletonList("لا إله إلا الله"),VoiceResultCandidates.read(usable));
    }

    @Test public void onDeviceControllerStartsPublishesAndStopsOnAndroid13() {
        Application app=RuntimeEnvironment.getApplication();
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO);
        ShadowSpeechRecognizer.setIsOnDeviceRecognitionAvailable(true);
        List<VoiceTranscript.Update> updates=new ArrayList<>();
        PersistentVoiceController voice=new PersistentVoiceController(app,new PersistentVoiceController.Listener(){
            @Override public void onStateChanged(PersistentVoiceController.State state,String detail){ }
            @Override public void onTranscript(VoiceTranscript.Update update){updates.add(update);}
        });
        try{
            voice.start("ar",false,true);pump();
            SpeechRecognizer recognizer=ShadowSpeechRecognizer.getLatestSpeechRecognizer();assertNotNull(recognizer);
            ShadowSpeechRecognizer provider=Shadows.shadowOf(recognizer);
            provider.triggerSupportResult(new RecognitionSupport.Builder()
                    .setInstalledOnDeviceLanguages(Arrays.asList("ar-SA","en-US")).build());pump();
            Intent request=provider.getLastRecognizerIntent();assertNotNull(request);
            assertEquals("ar-SA",request.getStringExtra(RecognizerIntent.EXTRA_LANGUAGE));
            assertTrue(request.getBooleanExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS,false));
            assertFalse(request.hasExtra("android.speech.extra.ENABLE_LANGUAGE_DETECTION"));
            assertFalse(request.hasExtra("android.speech.extra.ENABLE_LANGUAGE_SWITCH"));
            assertTrue(voice.isOnDevice());assertTrue(voice.isEnabled());
            provider.triggerOnReadyForSpeech(new Bundle());pump();
            assertEquals(PersistentVoiceController.State.LISTENING,voice.state());
            provider.triggerOnPartialResults(words("الحمد لله"));pump();
            provider.triggerOnResults(words("الحمد لله"));pump();
            assertEquals(2,updates.size());assertFalse(updates.get(0).isFinal);assertTrue(updates.get(1).isFinal);
            assertEquals("الحمد لله",updates.get(1).displayText);
            voice.stop();pump();
            assertFalse(voice.isEnabled());assertEquals(PersistentVoiceController.State.OFF,voice.state());
            assertTrue(provider.isDestroyed());
        }finally{voice.close();pump();}
    }

    @Test public void android13KeepsInstalledSearchLanguageWhenAdaptiveInputIsRejected() {
        Application app=RuntimeEnvironment.getApplication();
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO);
        ShadowSpeechRecognizer.setIsOnDeviceRecognitionAvailable(true);
        PersistentVoiceController voice=new PersistentVoiceController(app,new PersistentVoiceController.Listener(){
            @Override public void onStateChanged(PersistentVoiceController.State state,String detail){ }
            @Override public void onTranscript(VoiceTranscript.Update update){ }
        },()->new PersistentVoiceController.AudioInput(){
            public void attach(Intent request){request.putExtra("test.input",true);}
            public void start(Runnable failed,Runnable denied,java.util.function.DoubleConsumer level){ }
            public void close(){ }
        });
        try{
            voice.setSoftVoice(true);voice.start("ar",false,true);pump();
            ShadowSpeechRecognizer provider=Shadows.shadowOf(ShadowSpeechRecognizer.getLatestSpeechRecognizer());
            provider.triggerSupportResult(new RecognitionSupport.Builder()
                .setInstalledOnDeviceLanguages(Arrays.asList("en-US","hi-IN")).build());pump();
            assertEquals("hi-IN",provider.getLastRecognizerIntent().getStringExtra(RecognizerIntent.EXTRA_LANGUAGE));
            assertTrue(provider.getLastRecognizerIntent().getBooleanExtra("test.input",false));
            provider.triggerOnError(SpeechRecognizer.ERROR_AUDIO);
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(300));
            Intent request=Shadows.shadowOf(ShadowSpeechRecognizer.getLatestSpeechRecognizer()).getLastRecognizerIntent();
            assertFalse(request.hasExtra("test.input"));assertTrue(voice.isOnDevice());
            assertEquals("hi-IN",request.getStringExtra(RecognizerIntent.EXTRA_LANGUAGE));
            assertFalse(request.hasExtra("android.speech.extra.ENABLE_LANGUAGE_SWITCH"));
        }finally{voice.close();pump();}
    }

    @Test public void liveMuteStopsAndroid13CaptureWithoutRestartingOnUnmute() {
        Application app=RuntimeEnvironment.getApplication();
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO);
        ShadowSpeechRecognizer.setIsOnDeviceRecognitionAvailable(true);
        AudioManager audio=app.getSystemService(AudioManager.class);
        PersistentVoiceController voice=new PersistentVoiceController(app,new PersistentVoiceController.Listener(){
            @Override public void onStateChanged(PersistentVoiceController.State state,String detail){ }
            @Override public void onTranscript(VoiceTranscript.Update update){ }
        });
        try {
            voice.start("ar",false,false);pump();
            SpeechRecognizer recognizer=ShadowSpeechRecognizer.getLatestSpeechRecognizer();
            Shadows.shadowOf(recognizer).triggerSupportResult(new RecognitionSupport.Builder()
                .setInstalledOnDeviceLanguages(Collections.singletonList("ar")).build());pump();
            Shadows.shadowOf(recognizer).triggerOnReadyForSpeech(new Bundle());pump();
            assertTrue(voice.isEnabled());
            audio.setMicrophoneMute(true);
            app.sendBroadcast(new Intent(AudioManager.ACTION_MICROPHONE_MUTE_CHANGED));pump();
            assertFalse(voice.isEnabled());
            assertEquals(PersistentVoiceController.State.UNAVAILABLE,voice.state());
            assertTrue(Shadows.shadowOf(recognizer).isDestroyed());
            audio.setMicrophoneMute(false);
            app.sendBroadcast(new Intent(AudioManager.ACTION_MICROPHONE_MUTE_CHANGED));pump();
            assertFalse(voice.isEnabled());
        } finally {audio.setMicrophoneMute(false);voice.close();pump();}
    }

    private static Bundle words(String... values){
        Bundle bundle=new Bundle();bundle.putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION,new ArrayList<>(Arrays.asList(values)));return bundle;
    }
    private static void pump(){Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ZERO);}
}

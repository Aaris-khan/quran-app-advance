package com.aaris.quran;

import static org.junit.Assert.*;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Application;
import android.content.Context;
import android.content.Intent;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.os.Bundle;
import android.os.Looper;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.speech.tts.Voice;
import android.widget.ListView;
import java.time.Duration;
import java.util.Collections;
import java.util.Locale;
import java.util.Set;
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
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowAudioManager;
import org.robolectric.shadows.ShadowAlertDialog;
import org.robolectric.shadows.ShadowTextToSpeech;
import org.robolectric.shadows.ShadowToast;

/** Device-speech routing and asynchronous engine failures; no synthesized audio is generated. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=35,application=Application.class,shadows={TranslationSpeechTest.HeldSpeech.class,TranslationSpeechTest.CountingAudioManager.class})
@LooperMode(LooperMode.Mode.PAUSED)
public final class TranslationSpeechTest {
    private Context context;
    private TranslationSpeech speech;
    private final TranslationStore.Entry first=entry("First source translation");
    private final TranslationStore.Entry second=entry("Second source translation");

    @Before public void speechOwner(){context=RuntimeEnvironment.getApplication();speech=new TranslationSpeech(context);HeldSpeech.rejectStart=false;}
    @After public void closeSpeech(){speech.close();}

    @Test public void installedOfflineVoiceWinsOverUninstalledAndNetworkOnlyVoices(){
        Voice installed=offlineVoice();
        ShadowTextToSpeech.addVoice(new Voice("missing",Locale.ENGLISH,Voice.QUALITY_VERY_HIGH,Voice.LATENCY_VERY_LOW,false,
            Collections.singleton(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED)));
        ShadowTextToSpeech.addVoice(new Voice("online",Locale.ENGLISH,Voice.QUALITY_VERY_HIGH,Voice.LATENCY_VERY_LOW,true,Collections.emptySet()));
        HeldSpeech engine=start(first);
        assertSame(installed,engine.getCurrentVoice());assertEquals(first.text,engine.getLastSpokenText());
        android.media.AudioFocusRequest focus=audio().getLastAudioFocusRequest().audioFocusRequest;
        assertNotNull(focus);assertEquals(AudioAttributes.CONTENT_TYPE_SPEECH,focus.getAudioAttributes().getContentType());
    }

    @Test public void aVoiceWhoseDataIsMissingIsNotOfferedAsUsable(){
        ShadowTextToSpeech.addVoice(new Voice("missing",Locale.ENGLISH,Voice.QUALITY_HIGH,Voice.LATENCY_NORMAL,false,
            Collections.singleton(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED)));
        HeldSpeech engine=start(first);
        assertNull(engine.getLastSpokenText());assertNull(audio().getLastAudioFocusRequest());
        assertFalse("Missing voice data does not imply a disconnected engine",engine.isShutdown());
        assertTrue(ShadowToast.getTextOfLatestToast().contains("Install an offline en"));
    }

    @Test public void deniedAudioFocusCannotBeginTranslationSpeech(){
        offlineVoice();audio().setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_FAILED);
        HeldSpeech engine=start(first);
        assertNull(engine.getLastSpokenText());assertTrue(engine.isStopped());
        assertTrue(ShadowToast.getTextOfLatestToast().contains("Audio is unavailable"));
    }

    @Test public void completionFromReplacedSpeechCannotReleaseNewerPlaybackFocus(){
        offlineVoice();HeldSpeech engine=start(first);String old=engine.utteranceId;
        UtteranceProgressListener listener=engine.getUtteranceProgressListener();assertNotNull(listener);
        speech.speak(second);String current=engine.utteranceId;assertNotEquals(old,current);
        int abandoned=audio().abandonCount;
        listener.onDone(old);pump();
        assertEquals("The previous utterance cannot release the next one's focus",abandoned,audio().abandonCount);
        listener.onDone(current);pump();
        assertEquals(abandoned+1,audio().abandonCount);
        listener.onDone(current);pump();assertEquals("Duplicate completion is idempotent",abandoned+1,audio().abandonCount);
    }

    @Test public void asynchronousEngineFailureReportsAnErrorAndReleasesFocus(){
        offlineVoice();HeldSpeech engine=start(first);String id=engine.utteranceId;
        UtteranceProgressListener oldListener=engine.getUtteranceProgressListener();assertNotNull(oldListener);
        ShadowToast.reset();int abandoned=audio().abandonCount;
        oldListener.onError(id,TextToSpeech.ERROR_SERVICE);pump();
        assertTrue(engine.isStopped());assertTrue(engine.isShutdown());assertEquals(abandoned+1,audio().abandonCount);
        assertTrue(ShadowToast.getTextOfLatestToast().contains("could not speak"));
        speech.speak(second);HeldSpeech fresh=engine();assertNotSame(engine,fresh);assertNull(fresh.getLastSpokenText());
        fresh.getOnInitListener().onInit(TextToSpeech.SUCCESS);pump();String current=fresh.utteranceId;ShadowToast.reset();
        oldListener.onError(id);pump();
        assertNull("An old engine failure must not report failure for a newer request",ShadowToast.getTextOfLatestToast());
        assertEquals(current,fresh.utteranceId);assertFalse(fresh.isStopped());assertFalse(fresh.isShutdown());
    }

    @Test public void immediateEngineFailureAlsoReleasesFocus(){
        offlineVoice();HeldSpeech.rejectStart=true;HeldSpeech engine=start(first);
        assertTrue(engine.isStopped());assertTrue(engine.isShutdown());assertEquals(1,audio().abandonCount);
        assertTrue(ShadowToast.getTextOfLatestToast().contains("could not be spoken"));
        HeldSpeech.rejectStart=false;speech.speak(second);HeldSpeech fresh=engine();assertNotSame(engine,fresh);
        assertNull("A failed request must not replay automatically",fresh.getLastSpokenText());
        fresh.getOnInitListener().onInit(TextToSpeech.SUCCESS);pump();assertEquals(second.text,fresh.getLastSpokenText());
    }

    @Test public void disconnectedVoiceQueryRequiresFreshInitializationAndNeverAutoReplays(){
        offlineVoice();HeldSpeech old=start(first);String oldId=old.utteranceId;
        UtteranceProgressListener listener=old.getUtteranceProgressListener();assertNotNull(listener);
        old.disconnected=true;ShadowToast.reset();speech.speak(second);pump();
        assertTrue(old.isShutdown());assertTrue(old.isStopped());assertEquals(first.text,old.getLastSpokenText());
        assertTrue(ShadowToast.getTextOfLatestToast().contains("could not start"));
        assertSame("Recovery waits for an explicit retry",old,engine());
        speech.speak(second);HeldSpeech fresh=engine();assertNotSame(old,fresh);assertNull(fresh.getLastSpokenText());
        fresh.getOnInitListener().onInit(TextToSpeech.SUCCESS);pump();
        assertEquals(second.text,fresh.getLastSpokenText());assertNotEquals(oldId,fresh.utteranceId);
        ShadowToast.reset();listener.onError(oldId);pump();
        assertFalse(fresh.isShutdown());assertFalse(fresh.isStopped());assertNull(ShadowToast.getTextOfLatestToast());
    }

    @Test public void stillOpenVoiceChooserCanRetryAfterItsPreviewEngineFails(){
        offlineVoice();ActivityController<Activity> host=Robolectric.buildActivity(Activity.class).setup();
        AlertDialog dialog=null;
        try{
            speech.chooseVoice(host.get(),first);HeldSpeech old=engine();
            old.getOnInitListener().onInit(TextToSpeech.SUCCESS);pump();
            dialog=ShadowAlertDialog.getLatestAlertDialog();assertNotNull(dialog);assertTrue(dialog.isShowing());
            ListView choices=dialog.getListView();assertEquals(1,choices.getAdapter().getCount());
            HeldSpeech.rejectStart=true;
            choices.performItemClick(choices.getAdapter().getView(0,null,choices),0,0);pump();
            assertTrue(old.isShutdown());assertTrue("A failed preview leaves the voice chooser available",dialog.isShowing());
            HeldSpeech.rejectStart=false;
            choices.performItemClick(choices.getAdapter().getView(0,null,choices),0,0);pump();
            HeldSpeech fresh=engine();assertNotSame("A preview retry must initialize a new engine",old,fresh);
            assertNull(fresh.getLastSpokenText());fresh.getOnInitListener().onInit(TextToSpeech.SUCCESS);pump();
            assertEquals(first.text,fresh.getLastSpokenText());assertFalse(fresh.isStopped());
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();pump();assertTrue(fresh.isStopped());
        }finally{if(dialog!=null)dialog.dismiss();host.close();}
    }

    @Test public void transientFocusLossStopsSpeechUntilAnotherExplicitPlay(){
        offlineVoice();HeldSpeech engine=start(first);
        ShadowAudioManager.AudioFocusRequest focus=audio().getLastAudioFocusRequest();
        focus.listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK);
        assertTrue(engine.isStopped());assertEquals(1,audio().abandonCount);
        focus.listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN);pump();
        assertEquals("Focus recovery cannot replay an interrupted translation by itself",1,engine.getSpokenTextList().size());
        speech.speak(second);assertFalse(engine.isStopped());assertEquals(2,engine.getSpokenTextList().size());
    }

    @Test public void headsetDisconnectionStopsTranslationBeforeItCanMoveToTheSpeaker(){
        offlineVoice();HeldSpeech engine=start(first);
        context.sendBroadcast(new Intent(AudioManager.ACTION_AUDIO_BECOMING_NOISY));pump();
        assertTrue(engine.isStopped());assertEquals(1,audio().abandonCount);
    }

    @Test public void stopOrCloseDuringInitializationCannotStartDelayedSpeech(){
        offlineVoice();speech.speak(first);HeldSpeech engine=engine();
        speech.stop();engine.getOnInitListener().onInit(TextToSpeech.SUCCESS);pump();
        assertNull(engine.getLastSpokenText());
        speech.speak(second);assertEquals(second.text,engine.getLastSpokenText());
        String id=engine.utteranceId;speech.close();ShadowToast.reset();
        engine.getUtteranceProgressListener().onError(id);pump();
        assertTrue(engine.isShutdown());assertTrue(engine.isStopped());assertNull(ShadowToast.getTextOfLatestToast());
    }

    @Test public void cancelledInitializationFailureStaysQuietAndNewRequestsCanRetry(){
        offlineVoice();speech.speak(first);HeldSpeech old=engine();speech.stop();ShadowToast.reset();
        old.getOnInitListener().onInit(TextToSpeech.ERROR);pump();
        assertTrue(old.isShutdown());assertNull(ShadowToast.getTextOfLatestToast());
        speech.speak(second);HeldSpeech fresh=engine();assertNotSame(old,fresh);
        old.getOnInitListener().onInit(TextToSpeech.SUCCESS);pump();
        assertNull("A stale initializer cannot start the replacement engine",fresh.getLastSpokenText());
        fresh.getOnInitListener().onInit(TextToSpeech.SUCCESS);pump();
        assertEquals(second.text,fresh.getLastSpokenText());
    }

    private HeldSpeech start(TranslationStore.Entry entry){speech.speak(entry);HeldSpeech engine=engine();engine.getOnInitListener().onInit(TextToSpeech.SUCCESS);pump();return engine;}
    private HeldSpeech engine(){return (HeldSpeech)Shadows.shadowOf(ShadowTextToSpeech.getLastTextToSpeechInstance());}
    private CountingAudioManager audio(){return (CountingAudioManager)Shadows.shadowOf(context.getSystemService(AudioManager.class));}
    private static void pump(){Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ZERO);}
    private static Voice offlineVoice(){Voice voice=new Voice("offline",Locale.ENGLISH,Voice.QUALITY_NORMAL,Voice.LATENCY_NORMAL,false,Collections.emptySet());ShadowTextToSpeech.addVoice(voice);return voice;}
    private static TranslationStore.Entry entry(String text){return new TranslationStore.Entry(new TranslationStore.Edition("fixture","en","Fixture translation","","1","Fixture"),text,"");}

    @Implements(TextToSpeech.class)
    public static class HeldSpeech extends ShadowTextToSpeech {
        static boolean rejectStart;
        boolean disconnected;
        String utteranceId;
        @Implementation @Override protected Set<Voice> getVoices(){return disconnected?null:super.getVoices();}
        @Implementation @Override protected int speak(CharSequence text,int queue,Bundle params,String id){
            utteranceId=id;
            if(rejectStart)return TextToSpeech.ERROR;
            // Suppress only the host shadow's instant completion, retaining its normal
            // state/voice/text behavior while the test delivers asynchronous callbacks.
            return super.speak(text,queue,params,null);
        }
    }
    @Implements(AudioManager.class)
    public static class CountingAudioManager extends ShadowAudioManager {
        int abandonCount;
        @Implementation @Override protected int abandonAudioFocusRequest(android.media.AudioFocusRequest request){
            abandonCount++;return super.abandonAudioFocusRequest(request);
        }
    }
}

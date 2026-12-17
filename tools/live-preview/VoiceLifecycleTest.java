package com.aaris.quran;

import static org.junit.Assert.*;
import android.Manifest;
import android.app.AlertDialog;
import android.content.Intent;
import android.os.Bundle;
import android.os.Looper;
import android.os.SystemClock;
import android.speech.RecognitionListener;
import android.speech.RecognitionSupport;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.view.View;
import android.view.ViewGroup;
import com.aaris.quran.core.Ayah;
import com.aaris.quran.core.SourceText;
import com.aaris.quran.core.VoiceFollowTracker;
import com.aaris.quran.core.VoiceSessionPolicy;
import com.aaris.quran.core.VoiceTranscript;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Constructor;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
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
import org.robolectric.shadows.ShadowAlertDialog;
import org.robolectric.shadows.ShadowSpeechRecognizer;
import org.robolectric.shadows.ShadowToast;

/** Actual Activity lifecycle/mode regressions. The speech-provider shadow supplies no real audio. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=35,application=QuranApp.class,qualifiers="w412dp-h892dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
public final class VoiceLifecycleTest {
    private QuranApp app;

    @Before public void readyApplicationAndPreviouslyChosenVoiceSettings() throws Exception {
        PacedMicrophone.install();
        app=(QuranApp)RuntimeEnvironment.getApplication();
        AtomicBoolean ready=new AtomicBoolean();app.ready(()->ready.set(true));
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(90);
        while(!ready.get()&&System.nanoTime()<deadline){pump(30);Thread.sleep(10);}
        assertTrue("Actual source content loaded",ready.get());assertNull(app.loadError);
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO);
        ShadowSpeechRecognizer.setIsOnDeviceRecognitionAvailable(true);
        app.getSharedPreferences("voice_session",0).edit().clear()
            .putString("language","ar").putInt("provider_policy",1).putBoolean("auto_language",false).commit();
    }

    @After public void closeTestApplication()throws Exception{
        if(app==null)return;
        app.main.removeCallbacksAndMessages(null);
        List<ExecutorService> workers=new ArrayList<>();
        List<String> workerNames=new ArrayList<>();
        for(Field field:QuranApp.class.getDeclaredFields())if(ExecutorService.class.isAssignableFrom(field.getType())){
            field.setAccessible(true);ExecutorService worker=(ExecutorService)field.get(app);
            if(worker!=null){workers.add(worker);workerNames.add(field.getName());worker.shutdownNow();}
        }
        for(int index=0;index<workers.size();index++){
            boolean stopped=workers.get(index).awaitTermination(15,TimeUnit.SECONDS);
            if(!stopped)for(java.util.Map.Entry<Thread,StackTraceElement[]> entry:Thread.getAllStackTraces().entrySet()){
                if(!entry.getKey().getName().startsWith("Aaris-"))continue;
                System.err.println("Unfinished test worker "+entry.getKey().getName()+" "+entry.getKey().getState());
                for(StackTraceElement frame:entry.getValue())System.err.println("  at "+frame);
            }
            assertTrue("Test-owned source worker stopped: "+workerNames.get(index),stopped);
        }
        app.main.removeCallbacksAndMessages(null);
        if(app.audio!=null)app.audio.close();
        if(app.hadith!=null)app.hadith.close();
        if(app.translations!=null)app.translations.close();
        if(app.content!=null)app.content.close();
        if(app.learning!=null)app.learning.close();
        app.search=null;
        // Each case owns its disposable copied source packs; no repository assets are removed.
        if(Files.exists(app.getFilesDir().toPath()))try(java.util.stream.Stream<Path> paths=Files.walk(app.getFilesDir().toPath())){
            for(Path path:(Iterable<Path>)paths.sorted(java.util.Comparator.reverseOrder())::iterator)Files.deleteIfExists(path);
        }
    }

    private static View mic(MainActivity activity)throws Exception{
        return ((VoiceDock)field(activity,"voiceDock")).getChildAt(1);
    }

    @Test public void languageTapStartsSearchAndReadingWithoutASecondConfirmation() throws Exception {
        android.content.SharedPreferences settings=app.getSharedPreferences("voice_session",0);
        settings.edit().clear().commit();
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            host.create().start().resume().visible();pump(80);
            MainActivity activity=host.get();
            invoke(activity,"searchScreen");pump(30);
            View button=mic(activity);
            AlertDialog search=VoiceTap.open(button);pump(0);
            assertEquals(5,search.getListView().getCount());
            assertEquals(0,search.getListView().getCheckedItemPosition());
            assertFalse(voice(activity).isEnabled());
            assertNull(ShadowSpeechRecognizer.getLatestSpeechRecognizer());
            assertTrue(button.performClick());assertSame(search,ShadowAlertDialog.getLatestAlertDialog());
            VoiceTap.choose(search,0);pump(0);
            assertTrue(voice(activity).isEnabled());
            assertTrue(voice(activity).isOnDevice());
            assertFalse(voice(activity).usingSoftVoice());
            assertSame("No additional setup on the normal path",search,ShadowAlertDialog.getLatestAlertDialog());
            readyProvider("ar","hi-IN");
            Intent query=Shadows.shadowOf(ShadowSpeechRecognizer.getLatestSpeechRecognizer()).getLastRecognizerIntent();
            assertTrue(query.hasExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE));
            assertTrue(query.getBooleanExtra(RecognizerIntent.EXTRA_ENABLE_LANGUAGE_DETECTION,false));
            assertTrue(button.isSelected());assertTrue(button.performClick());pump(0);
            assertFalse(voice(activity).isEnabled());assertFalse(button.isSelected());
            assertFalse(voice(activity).usingSoftVoice());
            assertFalse(settings.contains("provider_policy"));
            assertFalse(settings.contains("language"));
            settings.edit().putBoolean("soft_voice",false).commit(); // old unchecked first-use box
            invoke(activity,"open",new Class<?>[]{int.class,int.class},2,255);pump(30);
            assertSame(button,mic(activity));
            AlertDialog reader=VoiceTap.open(button);
            assertEquals(4,reader.getListView().getCount());
            assertTrue(reader.getListView().getItemAtPosition(0).toString().contains("العربية"));
            assertFalse(voice(activity).isEnabled());VoiceTap.choose(reader,0);pump(0);
            assertTrue((Boolean)field(activity,"voiceFollowMode"));
            readyProvider("ar-SA","hi-IN");
            Intent follow=Shadows.shadowOf(ShadowSpeechRecognizer.getLatestSpeechRecognizer()).getLastRecognizerIntent();
            assertEquals("ar-SA",follow.getStringExtra(RecognizerIntent.EXTRA_LANGUAGE));
            assertFalse(follow.hasExtra(RecognizerIntent.EXTRA_ENABLE_LANGUAGE_DETECTION));
            assertTrue(follow.hasExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE));
            assertSame(reader,ShadowAlertDialog.getLatestAlertDialog());
            assertTrue(button.performClick());assertFalse(voice(activity).isEnabled());
            assertFalse(reader.isShowing());assertSame(reader,ShadowAlertDialog.getLatestAlertDialog());
        }
    }

    @Test public void explicitLanguagesReachTheRecognizerIncludingARepeatedChoice() throws Exception {
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            host.create().start().resume().visible();pump(40);
            MainActivity activity=host.get();invoke(activity,"searchScreen");pump(30);
            int previous=1;
            String[] labels={"Automatic","العربية","हिन्दी","اردو","English"};
            String[] models={"ar-SA","ar-SA","hi-IN","ur-IN","en-GB"};
            for(int index:new int[]{2,2,3,4,1,0}){
                AlertDialog picker=VoiceTap.open(mic(activity));pump(0);
                assertFalse(voice(activity).isEnabled());
                assertEquals(previous,picker.getListView().getCheckedItemPosition());
                assertTrue(picker.getListView().getItemAtPosition(index).toString().contains(labels[index]));
                VoiceTap.choose(picker,index);pump(0);
                assertTrue(voice(activity).isEnabled());
                readyProvider("ar-SA","hi-IN","ur-IN","en-GB");
                Intent request=Shadows.shadowOf(ShadowSpeechRecognizer.getLatestSpeechRecognizer()).getLastRecognizerIntent();
                assertEquals(models[index],request.getStringExtra(RecognizerIntent.EXTRA_LANGUAGE));
                assertEquals(index==0,request.getBooleanExtra(RecognizerIntent.EXTRA_ENABLE_LANGUAGE_DETECTION,false));
                assertEquals(index==0,request.hasExtra(RecognizerIntent.EXTRA_ENABLE_LANGUAGE_SWITCH));
                assertSame(picker,ShadowAlertDialog.getLatestAlertDialog());
                assertTrue(mic(activity).performClick());pump(20);
                assertFalse(voice(activity).isEnabled());assertFalse(picker.isShowing());
                previous=index;
            }
        }
    }

    @Test public void cancelPlaybackAndRotationCannotStartCaptureFromAnOldList() throws Exception {
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            host.create().start().resume().visible();pump(40);
            MainActivity activity=host.get();
            AlertDialog cancelled=VoiceTap.open(mic(activity));cancelled.cancel();pump(0);
            assertFalse(voice(activity).isEnabled());assertFalse((Boolean)field(activity,"searching"));
            AlertDialog next=VoiceTap.open(mic(activity));
            cancelled.getListView().performItemClick(null,2,2);pump(0);
            assertTrue(next.isShowing());assertFalse(voice(activity).isEnabled());
            invoke(activity,"prepareForExplicitRecitationPlayback");pump(0);
            assertFalse(next.isShowing());next.getListView().performItemClick(null,3,3);
            assertFalse(voice(activity).isEnabled());
            AlertDialog old=VoiceTap.open(mic(activity));host.recreate();pump(60);
            assertFalse(old.isShowing());old.getListView().performItemClick(null,2,2);pump(0);
            assertFalse(voice(host.get()).isEnabled());assertNull(ShadowSpeechRecognizer.getLatestSpeechRecognizer());
            assertEquals("ar",app.getSharedPreferences("voice_session",0).getString("language",""));
        }
    }

    @Test public void nonArabicFromASurahSearchesInThatLanguageAndReadingKeepsThePreference() throws Exception {
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            host.create().start().resume().visible();pump(40);MainActivity activity=host.get();
            invoke(activity,"open",new Class<?>[]{int.class,int.class},2,282);pump(30);
            AlertDialog picker=VoiceTap.open(mic(activity));
            assertTrue(picker.getListView().getItemAtPosition(2).toString().contains("اردو"));
            VoiceTap.choose(picker,2);pump(0);readyProvider("ar","ur-PK");
            assertTrue((Boolean)field(activity,"searching"));assertFalse((Boolean)field(activity,"voiceFollowMode"));
            assertEquals("ur-PK",voice(activity).activeLanguage());
            mic(activity).performClick();pump(10);
            invoke(activity,"open",new Class<?>[]{int.class,int.class},2,282);pump(30);
            VoiceTap.start(activity);pump(0);readyProvider("ar","ur-PK");
            assertTrue((Boolean)field(activity,"voiceFollowMode"));assertEquals("ar",voice(activity).activeLanguage());
            assertEquals("ur-PK",app.getSharedPreferences("voice_session",0).getString("language",""));
        }
    }

    @Test public void missingOfflineRecognitionNeedsConsentBeforePhoneAndRemembersTheAnswer() throws Exception {
        android.content.SharedPreferences settings=app.getSharedPreferences("voice_session",0);
        settings.edit().clear().commit();
        ShadowSpeechRecognizer.setIsOnDeviceRecognitionAvailable(false);
        android.content.pm.ResolveInfo installed=new android.content.pm.ResolveInfo();
        installed.serviceInfo=new android.content.pm.ServiceInfo();
        installed.serviceInfo.packageName="com.aaris.test.speech";installed.serviceInfo.name="PhoneSpeechService";
        Shadows.shadowOf(app.getPackageManager()).addResolveInfoForIntent(
                new Intent(android.speech.RecognitionService.SERVICE_INTERFACE),installed);
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            host.create().start().resume().visible();pump(80);MainActivity activity=host.get();
            invoke(activity,"searchScreen");pump(30);
            VoiceTap.start(activity);pump(0);
            assertFalse(voice(activity).isEnabled());assertNull(ShadowSpeechRecognizer.getLatestSpeechRecognizer());
            AlertDialog consent=ShadowAlertDialog.getLatestAlertDialog();assertTrue(consent.isShowing());
            consent.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();pump(50);
            assertEquals(1,settings.getInt("provider_policy",0));assertFalse(voice(activity).isEnabled());
            AlertDialog offline=VoiceTap.start(activity);pump(20);
            assertFalse(voice(activity).isEnabled());assertNull(ShadowSpeechRecognizer.getLatestSpeechRecognizer());
            assertFalse(consent.isShowing());assertSame(offline,ShadowAlertDialog.getLatestAlertDialog());
            settings.edit().clear().commit();VoiceTap.start(activity);pump(20);
            AlertDialog next=ShadowAlertDialog.getLatestAlertDialog();assertNotSame(consent,next);
            next.getButton(AlertDialog.BUTTON_POSITIVE).performClick();pump(20);
            assertTrue(voice(activity).isEnabled());assertFalse(voice(activity).isOnDevice());
            assertEquals(2,settings.getInt("provider_policy",0));assertNotNull(ShadowSpeechRecognizer.getLatestSpeechRecognizer());
            mic(activity).performClick();AlertDialog allowed=VoiceTap.start(activity);pump(10);
            assertTrue(voice(activity).isEnabled());assertSame(allowed,ShadowAlertDialog.getLatestAlertDialog());
        }
    }

    @Test public void holdingTheSameMicForPreferencesCannotArmAnIdleSession() throws Exception {
        app.getSharedPreferences("voice_session",0).edit().clear().commit();
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            host.create().start().resume().visible();pump(80);MainActivity activity=host.get();
            invoke(activity,"searchScreen");pump(30);
            assertTrue(mic(activity).performLongClick());pump(0);
            AlertDialog options=ShadowAlertDialog.getLatestAlertDialog();assertEquals(2,options.getListView().getCount());
            options.getListView().performItemClick(null,0,0);pump(10);
            AlertDialog language=ShadowAlertDialog.getLatestAlertDialog();
            language.getListView().performItemClick(null,2,2);pump(10);
            assertFalse(voice(activity).isEnabled());assertNull(ShadowSpeechRecognizer.getLatestSpeechRecognizer());
            VoiceTap.start(activity);pump(0);readyProvider("ar","hi-IN");
            assertEquals("hi-IN",voice(activity).activeLanguage());assertFalse(voice(activity).automaticLanguageRequested());
        }
    }

    @Test public void openSurahRechecksAnAutomaticNonArabicFallback() throws Exception {
        app.getSharedPreferences("voice_session",0).edit().putBoolean("auto_language",true).commit();
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            host.create().start().resume().visible();pump(30);
            MainActivity activity=host.get();invoke(activity,"searchScreen");VoiceTap.start(activity);pump(0);
            readyProvider("hi-IN","ur-PK");awaitVoiceWorker(activity);
            assertEquals("hi-IN",voice(activity).activeLanguage());
            invoke(activity,"open",new Class<?>[]{int.class,int.class},112,1);pump(350);
            readyProvider("ar","hi-IN");
            Intent reader=Shadows.shadowOf(ShadowSpeechRecognizer.getLatestSpeechRecognizer()).getLastRecognizerIntent();
            assertEquals("ar",reader.getStringExtra(RecognizerIntent.EXTRA_LANGUAGE));
            assertFalse(reader.hasExtra(RecognizerIntent.EXTRA_ENABLE_LANGUAGE_SWITCH));
            assertTrue(app.getSharedPreferences("voice_session",0).getBoolean("auto_language",false));
        }
    }

    @Test public void configurationRecreationResumesOnlyTheLiveForegroundIntent() throws Exception {
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            host.create().start().resume().visible();pump(30);
            MainActivity before=host.get();invoke(before,"open",new Class<?>[]{int.class,int.class},2,255);pump(30);
            startMicrophone(before);
            PersistentVoiceController oldVoice=voice(before);
            VoiceSessionPolicy oldPolicy=(VoiceSessionPolicy)field(oldVoice,"policy");
            SpeechRecognizer oldRecognizer=ShadowSpeechRecognizer.getLatestSpeechRecognizer();
            assertNotNull(before.onRetainNonConfigurationInstance());

            host.recreate();pump(60);
            MainActivity after=host.get();PersistentVoiceController resumedVoice=voice(after);
            assertNotSame("A new Activity owns the replacement capture",before,after);
            assertNotSame(oldVoice,resumedVoice);
            assertTrue("Old policy cannot accept any later provider callback",oldPolicy.isClosed());
            assertTrue("Old recognizer is released",Shadows.shadowOf(oldRecognizer).isDestroyed());
            assertTrue("Configuration changes preserve the user's on switch",resumedVoice.isEnabled());
            assertTrue("Follow mode is retained",(Boolean)field(after,"voiceFollowMode"));
            assertEquals("New alignment starts from the restored reader","",field(after,"voiceAnchorId"));
            assertEquals(2,field(after,"readerSurah"));
            VoiceSessionPolicy freshPolicy=(VoiceSessionPolicy)field(resumedVoice,"policy");
            assertTrue(freshPolicy.isForeground());assertNotEquals(0L,freshPolicy.activeRequest());
            assertNotSame(oldRecognizer,ShadowSpeechRecognizer.getLatestSpeechRecognizer());
            readyProvider();

            host.pause();pump(0);
            assertTrue("Background suspension preserves desired-on",resumedVoice.isEnabled());
            assertFalse(freshPolicy.isForeground());assertEquals(0L,freshPolicy.activeRequest());
            host.resume();pump(0);
            assertTrue("Return resumes the same live intent",resumedVoice.isEnabled());
            assertNotEquals(0L,freshPolicy.activeRequest());
            invoke(after,"stopVoice");
            host.recreate();pump(30);
            assertFalse("An explicit Stop survives subsequent rotation",voice(host.get()).isEnabled());
            assertNull(host.get().onRetainNonConfigurationInstance());
        }
    }

    @Test public void recreationCannotShortenAProviderCooldown() throws Exception {
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            host.create().start().resume().visible();pump(30);startMicrophone(host.get());
            SpeechRecognizer old=ShadowSpeechRecognizer.getLatestSpeechRecognizer();
            recognitionListener(old).onError(SpeechRecognizer.ERROR_TOO_MANY_REQUESTS);
            long due=((VoiceSessionPolicy)field(voice(host.get()),"policy")).nextStartAt();
            pump(250);host.recreate();pump(60);
            VoiceSessionPolicy policy=(VoiceSessionPolicy)field(voice(host.get()),"policy");
            assertEquals(due,policy.nextStartAt());assertEquals(1,policy.consecutiveFailures());
            assertEquals(PersistentVoiceController.State.RETRYING,voice(host.get()).state());
            pump(due-SystemClock.uptimeMillis()-1);
            assertEquals(0,policy.activeRequest());assertSame(old,ShadowSpeechRecognizer.getLatestSpeechRecognizer());
            pump(1);assertNotEquals(0,policy.activeRequest());
            assertNotSame(old,ShadowSpeechRecognizer.getLatestSpeechRecognizer());
        }
    }

    @Test public void permissionPromptAcrossRotationWaitsForItsActualResult() throws Exception {
        app.getSharedPreferences("voice_session",0).edit().clear().commit();
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            host.create().start().resume().visible();pump(30);
            invoke(host.get(),"searchScreen");pump(30);
            Shadows.shadowOf(app).denyPermissions(Manifest.permission.RECORD_AUDIO);
            AlertDialog picker=VoiceTap.open(mic(host.get()));pump(0);
            assertNull(Shadows.shadowOf(host.get()).getLastRequestedPermission());
            VoiceTap.choose(picker,2);pump(0);
            assertNotNull(Shadows.shadowOf(host.get()).getLastRequestedPermission());
            assertFalse(voice(host.get()).isEnabled());assertFalse(picker.isShowing());
            host.recreate();pump(30);
            MainActivity current=host.get();
            assertFalse(voice(current).isEnabled());assertTrue((Boolean)field(current,"pendingVoiceStart"));
            assertNull(Shadows.shadowOf(current).getLastRequestedPermission());
            Shadows.shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO);
            permissionResult(current,android.content.pm.PackageManager.PERMISSION_GRANTED);pump(0);
            assertTrue(voice(current).isEnabled());assertFalse((Boolean)field(current,"pendingVoiceStart"));
            assertTrue((Boolean)field(current,"searching"));readyProvider("hi-IN","ar");
            assertEquals("hi-IN",voice(current).activeLanguage());
        }
    }

    @Test public void recreationRechecksPermissionAndSettingsWithoutPersistingConsentInABundle() throws Exception {
        Bundle saved=new Bundle();
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            host.create().start().resume().visible();pump(30);startMicrophone(host.get());
            host.saveInstanceState(saved);
            Shadows.shadowOf(app).denyPermissions(Manifest.permission.RECORD_AUDIO);
            host.recreate();pump(30);
            assertFalse("Revoked permission prevents configuration restart",voice(host.get()).isEnabled());
            assertNull("Restoration never asks for permission automatically",Shadows.shadowOf(host.get()).getLastRequestedPermission());
            Shadows.shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO);
            host.recreate();pump(30);
            assertFalse("Granting permission later does not resurrect consumed intent",voice(host.get()).isEnabled());

            startMicrophone(host.get());
            app.getSharedPreferences("voice_session",0).edit().remove("provider_policy").commit();
            host.recreate();pump(30);
            assertFalse("Missing provider choice cannot silently permit capture",voice(host.get()).isEnabled());
        }
        app.getSharedPreferences("voice_session",0).edit().putInt("provider_policy",1).commit();
        // Simulate process-style saved-state restoration with no retained live object.
        try(ActivityController<MainActivity> restored=Robolectric.buildActivity(MainActivity.class)){
            restored.create(saved).start().resume().visible();pump(30);
            assertFalse("A saved Activity Bundle is never microphone consent",voice(restored.get()).isEnabled());
            assertNull(restored.get().onRetainNonConfigurationInstance());
        }
    }

    @Test public void restoringSearchModeKeepsThePassageTheUserOpened() throws Exception {
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            host.create().start().resume().visible();pump(30);startMicrophone(host.get());
            invoke(host.get(),"searchScreen");
            invoke(host.get(),"open",new Class<?>[]{int.class,int.class},103,3);pump(30);
            assertFalse((Boolean)field(host.get(),"voiceFollowMode"));
            host.recreate();pump(30);
            assertTrue("Search-mode microphone intent remains armed",voice(host.get()).isEnabled());
            assertFalse("Recreation preserves search mode",(Boolean)field(host.get(),"voiceFollowMode"));
            assertFalse("Rotation must not navigate away from the restored passage",(Boolean)field(host.get(),"searching"));
            assertEquals(103,field(host.get(),"readerSurah"));
        }
    }

    @Test public void searchToFollowReanchorsToTheVisiblePassageWithAFreshPhrase() throws Exception {
        app.getSharedPreferences("voice_session",0).edit().clear().commit();
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            host.create().start().resume().visible();pump(30);
            MainActivity activity=host.get();invoke(activity,"open",new Class<?>[]{int.class,int.class},2,255);pump(30);
            startMicrophone(activity);
            Ayah previous=app.content.ayah("Q:2:255");
            VoiceFollowTracker tracker=(VoiceFollowTracker)field(activity,"voiceTracker");
            VoiceFollowTracker.Match match=VoiceFollowTracker.sourceMatch(previous.arabic,"الله لا اله الا هو");
            assertNotNull(match);
            assertNotNull(tracker.update(Collections.singletonList(new VoiceFollowTracker.Candidate(previous,match)),
                "previous passage",previous.id,previous.ordinal,0));
            set(activity,"voiceAnchorId",previous.id);set(activity,"voiceCheckpointId",previous.id);
            invoke(activity,"searchScreen");pump(300);readyProvider();
            assertFalse((Boolean)field(activity,"voiceFollowMode"));
            PersistentVoiceController sameVoice=voice(activity);
            SpeechRecognizer sameRecognizer=ShadowSpeechRecognizer.getLatestSpeechRecognizer();
            int generation=((AtomicInteger)field(activity,"voiceGeneration")).get();
            invoke(activity,"open",new Class<?>[]{int.class,int.class},103,3);pump(30);
            awaitVoiceWorker(activity);
            assertTrue((Boolean)field(activity,"voiceFollowMode"));
            assertTrue(sameVoice.isEnabled());assertSame(sameVoice,voice(activity));
            assertTrue("A new mode must fence cumulative results from the earlier request",Shadows.shadowOf(sameRecognizer).isDestroyed());
            pump(300);
            assertNotSame("The same enabled controller begins a fresh phrase after its short release gap",sameRecognizer,ShadowSpeechRecognizer.getLatestSpeechRecognizer());
            readyProvider();
            assertTrue(((AtomicInteger)field(activity,"voiceGeneration")).get()>generation);
            assertEquals("",""+field(activity,"voiceAnchorId"));
            assertEquals("",""+field(activity,"voiceCheckpointId"));
            assertEquals("Old source offsets cannot influence new alignment",-1,tracker.preferredCodePointFor(previous.id));

            Ayah visible=app.content.ayah("Q:103:3");
            VoiceTranscript.Update update=new VoiceTranscript().accept(1,Collections.singletonList(visible.arabic),true,1000);
            invoke(activity,"followRecognizedSpeech",new Class<?>[]{VoiceTranscript.Update.class},update);
            awaitVoiceWorker(activity);pump(0);
            assertEquals("Visible passage needs no distant-jump confirmation",visible.id,field(activity,"voiceAnchorId"));
        }
    }

    @Test public void automaticSearchToArabicFollowReconfiguresTheSameBaseLanguageAndReturnsCleanly() throws Exception {
        app.getSharedPreferences("voice_session",0).edit().putString("language","ar")
            .putBoolean("auto_language",true).commit();
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            host.create().start().resume().visible();pump(30);
            MainActivity activity=host.get();invoke(activity,"searchScreen");VoiceTap.start(activity);pump(0);
            PersistentVoiceController controller=voice(activity);assertTrue(controller.isEnabled());
            readyProvider("ar","hi-IN");awaitVoiceWorker(activity);
            SpeechRecognizer autoSearch=ShadowSpeechRecognizer.getLatestSpeechRecognizer();
            Intent searchRequest=Shadows.shadowOf(autoSearch).getLastRecognizerIntent();
            assertTrue(searchRequest.getBooleanExtra(RecognizerIntent.EXTRA_ENABLE_LANGUAGE_DETECTION,false));
            assertEquals(RecognizerIntent.LANGUAGE_SWITCH_BALANCED,searchRequest.getStringExtra(RecognizerIntent.EXTRA_ENABLE_LANGUAGE_SWITCH));

            invoke(activity,"open",new Class<?>[]{int.class,int.class},103,3);pump(30);
            assertTrue("Opening the Surah selects recitation without a menu",(Boolean)field(activity,"voiceFollowMode"));
            assertTrue(Shadows.shadowOf(autoSearch).isDestroyed());
            assertSame("Mode reconfiguration keeps the provider release gap",autoSearch,ShadowSpeechRecognizer.getLatestSpeechRecognizer());
            pump(300);
            SpeechRecognizer following=ShadowSpeechRecognizer.getLatestSpeechRecognizer();
            assertNotSame(autoSearch,following);
            pump(300);
            assertSame("A config change consumes the queued phrase restart instead of opening another capture",following,ShadowSpeechRecognizer.getLatestSpeechRecognizer());
            readyProvider("ar","hi-IN");
            Intent followRequest=Shadows.shadowOf(following).getLastRecognizerIntent();
            assertEquals("ar",followRequest.getStringExtra(RecognizerIntent.EXTRA_LANGUAGE));
            assertFalse("Arabic following must disable automatic detection even when its base tag stays ar",followRequest.hasExtra(RecognizerIntent.EXTRA_ENABLE_LANGUAGE_DETECTION));
            assertFalse(followRequest.hasExtra(RecognizerIntent.EXTRA_ENABLE_LANGUAGE_SWITCH));
            assertSame(controller,voice(activity));assertTrue(controller.isEnabled());

            invoke(activity,"searchScreen");pump(0);
            assertTrue(Shadows.shadowOf(following).isDestroyed());
            assertSame("Returning to automatic search also keeps the release gap",following,ShadowSpeechRecognizer.getLatestSpeechRecognizer());
            pump(300);
            SpeechRecognizer searchAgain=ShadowSpeechRecognizer.getLatestSpeechRecognizer();
            assertNotSame(following,searchAgain);
            pump(300);assertSame(searchAgain,ShadowSpeechRecognizer.getLatestSpeechRecognizer());
            readyProvider("ar","hi-IN");
            Intent restored=Shadows.shadowOf(searchAgain).getLastRecognizerIntent();
            assertTrue(restored.getBooleanExtra(RecognizerIntent.EXTRA_ENABLE_LANGUAGE_DETECTION,false));
            assertEquals(RecognizerIntent.LANGUAGE_SWITCH_BALANCED,restored.getStringExtra(RecognizerIntent.EXTRA_ENABLE_LANGUAGE_SWITCH));
            assertFalse((Boolean)field(activity,"voiceFollowMode"));assertTrue(controller.isEnabled());
            assertSame(controller,voice(activity));
        }
    }

    @Test public void directSearchNavigationStartsANewQueryAndRejectsThePreviousRecitation() throws Exception {
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            host.create().start().resume().visible();pump(30);
            MainActivity activity=host.get();invoke(activity,"open",new Class<?>[]{int.class,int.class},1,2);pump(30);
            startMicrophone(activity);
            SpeechRecognizer reciting=ShadowSpeechRecognizer.getLatestSpeechRecognizer();
            RecognitionListener oldCallbacks=recognitionListener(reciting);
            oldCallbacks.onResults(recognizedWords("الحمد لله رب العالمين"));pump(0);
            invoke(activity,"searchScreen");pump(0);
            assertFalse((Boolean)field(activity,"voiceFollowMode"));
            assertTrue(Shadows.shadowOf(reciting).isDestroyed());assertTrue(voice(activity).isEnabled());
            oldCallbacks.onPartialResults(recognizedWords("old recitation partial"));
            oldCallbacks.onResults(recognizedWords("old recitation final"));
            pump(300);readyProvider();
            SpeechRecognizer searching=ShadowSpeechRecognizer.getLatestSpeechRecognizer();assertNotSame(reciting,searching);
            recognitionListener(searching).onPartialResults(recognizedWords("2:255"));pump(0);
            android.widget.EditText query=(android.widget.EditText)field(activity,"searchField");
            assertEquals("Opening search directly must discard the recitation prefix immediately","2:255",query.getText().toString());
            oldCallbacks.onResults(recognizedWords("late cumulative old recitation"));pump(0);
            assertEquals("A late final from the closed reader session cannot replace the new search","2:255",query.getText().toString());
            assertSame(searching,ShadowSpeechRecognizer.getLatestSpeechRecognizer());assertTrue(voice(activity).isEnabled());
        }
    }

    @Test public void manualAyahNavigationStartsFreshSpeechWhileRebuildsAndAutomaticFollowingKeepCapture() throws Exception {
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            host.create().start().resume().visible();pump(30);
            MainActivity activity=host.get();invoke(activity,"open",new Class<?>[]{int.class,int.class},92,15);pump(30);
            startMicrophone(activity);
            SpeechRecognizer previous=ShadowSpeechRecognizer.getLatestSpeechRecognizer();
            RecognitionListener obsolete=recognitionListener(previous);
            Ayah oldSource=app.content.ayah("Q:92:15"),chosen=app.content.ayah("Q:112:1");
            Shadows.shadowOf(previous).triggerOnPartialResults(recognizedWords(oldSource.arabic));pump(0);

            invoke(activity,"open",new Class<?>[]{int.class,int.class},112,1);pump(0);
            assertTrue("An explicit ayah choice releases the previous capture",Shadows.shadowOf(previous).isDestroyed());
            assertTrue("The user's microphone on switch is preserved",voice(activity).isEnabled());
            assertTrue((Boolean)field(activity,"voiceFollowMode"));
            obsolete.onPartialResults(recognizedWords(oldSource.arabic));
            obsolete.onResults(recognizedWords(oldSource.arabic+" "+app.content.ayah("Q:92:16").arabic));pump(0);
            assertEquals("Late old speech cannot refill the new passage's feedback","",field(activity,"voiceHeardText"));
            assertEquals("Late old speech cannot restore the previous source anchor","",field(activity,"voiceAnchorId"));
            assertEquals(112,field(activity,"readerSurah"));
            assertTrue(((List<?>)field(activity,"voiceHypotheses")).isEmpty());

            pump(300);readyProvider();
            SpeechRecognizer fresh=ShadowSpeechRecognizer.getLatestSpeechRecognizer();assertNotSame(previous,fresh);
            Shadows.shadowOf(fresh).triggerOnResults(recognizedWords(chosen.arabic));pump(0);awaitVoiceWorker(activity);
            pump(4100);awaitVoiceWorker(activity);
            assertEquals("The new request follows only the user-selected passage",chosen.id,field(activity,"voiceAnchorId"));
            assertEquals(Collections.singletonList(chosen.arabic),field(activity,"voiceHypotheses"));
            readyProvider();SpeechRecognizer continuous=ShadowSpeechRecognizer.getLatestSpeechRecognizer();
            invoke(activity,"show");pump(0);awaitVoiceWorker(activity);
            assertSame("A layout/appearance rebuild does not restart capture",continuous,ShadowSpeechRecognizer.getLatestSpeechRecognizer());
            assertFalse(Shadows.shadowOf(continuous).isDestroyed());

            Ayah automatic=app.content.ayah("Q:105:1");
            VoiceFollowTracker.Match match=VoiceFollowTracker.sourceMatch(automatic.arabic,automatic.arabic);assertNotNull(match);
            set(activity,"manualVoiceYieldUntilMs",0L);
            invoke(activity,"applyVoiceTarget",new Class<?>[]{VoiceFollowTracker.Candidate.class,HadithStore.Record.class},
                new VoiceFollowTracker.Candidate(automatic,match),null);pump(0);
            assertEquals(105,field(activity,"readerSurah"));
            assertEquals(automatic.id,field(activity,"voiceAnchorId"));
            assertSame("An automatic source/page advance keeps its current request",continuous,ShadowSpeechRecognizer.getLatestSpeechRecognizer());
            assertFalse(Shadows.shadowOf(continuous).isDestroyed());
        }
    }

    @Test public void explicitSourceAndBackFenceOldSearchSpeechWithoutChangingTheChosenMode() throws Exception {
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            host.create().start().resume().visible();pump(30);
            MainActivity activity=host.get();invoke(activity,"searchScreen");startMicrophone(activity);
            assertFalse((Boolean)field(activity,"voiceFollowMode"));
            SpeechRecognizer old=ShadowSpeechRecognizer.getLatestSpeechRecognizer();RecognitionListener obsolete=recognitionListener(old);
            Shadows.shadowOf(old).triggerOnPartialResults(recognizedWords("2:25"));pump(0);
            invoke(activity,"open",new Class<?>[]{int.class,int.class},112,1);pump(0);
            assertTrue("Choosing an explicit source fences the previous search phrase",Shadows.shadowOf(old).isDestroyed());
            obsolete.onResults(recognizedWords("2:255"));pump(350);awaitVoiceWorker(activity);
            assertFalse("A late old search result cannot close the chosen reader",(Boolean)field(activity,"searching"));
            assertEquals(112,field(activity,"readerSurah"));
            assertFalse("The user's search mode is retained",(Boolean)field(activity,"voiceFollowMode"));
            readyProvider();SpeechRecognizer fresh=ShadowSpeechRecognizer.getLatestSpeechRecognizer();
            Shadows.shadowOf(fresh).triggerOnResults(recognizedWords("25:32"));pump(0);
            assertTrue("New speech can still open search",(Boolean)field(activity,"searching"));
            assertEquals(Collections.singletonList("25:32"),field(activity,"voiceHypotheses"));
            pump(300);readyProvider();
            old=ShadowSpeechRecognizer.getLatestSpeechRecognizer();obsolete=recognitionListener(old);
            View back=findDescription((View)field(activity,"root"),"Back");assertNotNull(back);
            assertTrue("The visible toolbar Back uses the same exit fence",back.performClick());pump(0);
            assertTrue("Back from search releases its old speech request",Shadows.shadowOf(old).isDestroyed());
            obsolete.onPartialResults(recognizedWords("old partial"));obsolete.onResults(recognizedWords("25:32"));pump(350);
            assertTrue(voice(activity).isEnabled());assertFalse((Boolean)field(activity,"searching"));
            assertEquals("",""+field(activity,"voiceHeardText"));
            readyProvider();
            Shadows.shadowOf(ShadowSpeechRecognizer.getLatestSpeechRecognizer()).triggerOnResults(recognizedWords("2:255"));pump(0);
            assertTrue((Boolean)field(activity,"searching"));
            assertEquals(Collections.singletonList("2:255"),field(activity,"voiceHypotheses"));
        }
    }

    @Test public void hadithOpensAndClosesAboveLiveSearchWithOnlyOneMic() throws Exception {
        long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(90);
        while(app.hadithLoading&&System.nanoTime()<until){pump(30);Thread.sleep(10);}
        assertNotNull(app.hadithLoadError,app.hadith);
        HadithStore.Record record=app.hadith.searchPage("bukhari 1",8,0).hits.get(0).record;
        app.getSharedPreferences("voice_session",0).edit().clear().putString("language","hi-IN").commit();
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            host.create().start().resume().visible();pump(40);
            MainActivity activity=host.get();invoke(activity,"searchScreen");pump(30);
            VoiceDock main=(VoiceDock)field(activity,"voiceDock");
            VoiceTap.start(activity);pump(0);readyProvider("hi-IN","ar");
            assertEquals("hi-IN",voice(activity).activeLanguage());
            RecognitionListener search=recognitionListener(ShadowSpeechRecognizer.getLatestSpeechRecognizer());
            invoke(activity,"hadithRecord",new Class<?>[]{String.class},record.id);
            until=System.nanoTime()+TimeUnit.SECONDS.toNanos(15);
            while(field(activity,"voiceHadithRecord")==null&&System.nanoTime()<until){pump(15);Thread.sleep(8);}
            assertNotNull(field(activity,"voiceHadithRecord"));
            pump(360);readyProvider("ar","hi-IN");
            assertEquals(View.GONE,main.getVisibility());
            VoiceDock dialogMic=(VoiceDock)field(activity,"hadithVoiceDock");
            assertTrue(dialogMic.isShown());assertTrue(dialogMic.getChildAt(1).isSelected());
            assertEquals("ar",voice(activity).activeLanguage());assertTrue((Boolean)field(activity,"voiceFollowMode"));
            search.onResults(recognizedWords("2:255"));pump(5);
            assertEquals("",field(activity,"voiceHeardText"));
            ((android.app.Dialog)field(activity,"activeDialog")).dismiss();pump(360);readyProvider("hi-IN","ar");
            assertTrue(voice(activity).isEnabled());assertEquals("hi-IN",voice(activity).activeLanguage());
            assertFalse((Boolean)field(activity,"voiceFollowMode"));assertTrue(main.isShown());
            assertNull(field(activity,"hadithVoiceDock"));
            assertTrue(mic(activity).performClick());assertFalse(voice(activity).isEnabled());
        }
    }

    @Test public void hadithLanguageListLeavesPageOnCancelAndOpensSearchOnlyAfterChoice() throws Exception {
        long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(90);
        while(app.hadithLoading&&System.nanoTime()<until){pump(30);Thread.sleep(10);}
        assertNotNull(app.hadithLoadError,app.hadith);
        HadithStore.Record record=app.hadith.searchPage("bukhari 1",8,0).hits.get(0).record;
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            host.create().start().resume().visible();pump(40);MainActivity activity=host.get();
            invoke(activity,"hadithRecord",new Class<?>[]{String.class},record.id);
            until=System.nanoTime()+TimeUnit.SECONDS.toNanos(15);
            while(field(activity,"voiceHadithRecord")==null&&System.nanoTime()<until){pump(15);Thread.sleep(8);}
            assertNotNull(field(activity,"voiceHadithRecord"));pump(30);
            View button=((VoiceDock)field(activity,"hadithVoiceDock")).getChildAt(1);
            VoiceTap.open(button).cancel();pump(30);
            assertTrue(button.isShown());assertFalse(voice(activity).isEnabled());
            AlertDialog languages=VoiceTap.open(button);
            assertTrue(languages.getListView().getItemAtPosition(1).toString().contains("हिन्दी"));
            VoiceTap.choose(languages,1);pump(30);readyProvider("ar","hi-IN");
            assertTrue((Boolean)field(activity,"searching"));assertTrue(mic(activity).isShown());
            assertNull(field(activity,"activeDialog"));assertNull(field(activity,"hadithVoiceDock"));
            assertEquals("hi-IN",voice(activity).activeLanguage());
            Shadows.shadowOf(ShadowSpeechRecognizer.getLatestSpeechRecognizer()).triggerOnPartialResults(recognizedWords("सूरह बकरह"));
            pump(0);assertEquals("सूरह बकरह",field(activity,"voiceHeardText"));
        }
    }

    @Test public void hadithPostedVoiceTargetHonorsCancellationOnTheSameAttachedSource() throws Exception {
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(90);
        while(app.hadithLoading&&System.nanoTime()<deadline){pump(30);Thread.sleep(10);}
        assertFalse("The actual Hadith source store finished loading",app.hadithLoading);
        assertNotNull(app.hadithLoadError,app.hadith);
        HadithStore.Record record=null;
        for(HadithStore.Hit hit:app.hadith.searchPage("bukhari 1",8,0).hits)
            if(hit.record!=null&&hit.record.collectionId.equals("bukhari")&&hit.record.number.equals("1")){record=hit.record;break;}
        assertNotNull("The fixture uses the archived Bukhari 1 source",record);
        String original=record.arabic;SourceText sourceWords=new SourceText(original);
        assertTrue(sourceWords.tokens.size()>=4);
        VoiceFollowTracker.Match match=VoiceFollowTracker.sourceMatch(original,sourceWords.range(0,4).text);
        assertNotNull("The posted target has an actual original-source witness",match);
        VoiceFollowTracker.Candidate target=new VoiceFollowTracker.Candidate(record.id,-1,match);

        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            host.create().start().resume().visible();pump(30);MainActivity activity=host.get();
            invoke(activity,"open",new Class<?>[]{int.class,int.class},92,15);pump(30);startMicrophone(activity);
            Class<?> readerType=Class.forName(MainActivity.class.getName()+"$HadithRecordReader");
            Constructor<?> readerConstructor=readerType.getDeclaredConstructor(MainActivity.class,HadithStore.class,String.class,String.class,Runnable.class);
            readerConstructor.setAccessible(true);Object reader=readerConstructor.newInstance(activity,app.hadith,null,null,null);
            pump(30);
            Class<?> detailType=Class.forName(MainActivity.class.getName()+"$HadithDetailMeta");
            Constructor<?> detailConstructor=detailType.getDeclaredConstructor(HadithStore.Record.class,List.class,List.class,HadithStore.Neighbors.class);
            detailConstructor.setAccessible(true);Object detail=detailConstructor.newInstance(record,
                    app.hadith.grades(record.id),app.hadith.references(record.id),app.hadith.neighbors(record,null,null));

            // Positive control: render synchronously into the real attached dialog,
            // leaving only its existing source.post callback in the paused main queue.
            // This reader was opened without a search; keep its request-owned
            // highlight arguments empty while testing the actual posted target.
            set(activity,"pendingVoiceTarget",target);
            invoke(reader,"render",new Class<?>[]{detailType,String.class,boolean.class},detail,"",false);
            VoiceArabicText first=(VoiceArabicText)field(activity,"hadithVoiceText");
            assertTrue("The real source view is attached before its posted target runs",first.isAttachedToWindow());
            assertNull("The renderer has captured and consumed its pending target",field(activity,"pendingVoiceTarget"));
            assertNull("The posted callback has not run inline",field(activity,"voiceDeferredTarget"));
            assertEquals(-1,field(first,"voiceStart"));
            pump(0);
            assertSame("Without cancellation the actual callback defers its accepted target during manual yield",target,field(activity,"voiceDeferredTarget"));
            assertSame(record,field(activity,"voiceDeferredHadith"));
            assertEquals("The positive control preserves the manual reader pause","",field(activity,"voiceAnchorId"));
            long remaining=Math.max(0,(Long)field(activity,"manualVoiceYieldUntilMs")-SystemClock.uptimeMillis());
            pump(remaining+1);
            assertEquals("The valid posted target commits after the unchanged yield deadline",record.id,field(activity,"voiceAnchorId"));
            assertEquals(first.utf16OffsetForCodePoint(match.activeStart),field(first,"voiceStart"));
            assertEquals(first.utf16OffsetForCodePoint(match.activeEnd),field(first,"voiceEnd"));
            assertNull(field(activity,"voiceDeferredTarget"));assertNull(field(activity,"voiceDeferredHadith"));
            assertEquals(original,first.getText().toString());

            invoke(activity,"resetVoiceFollowPosition");awaitVoiceWorker(activity);
            set(activity,"pendingVoiceTarget",target);
            invoke(reader,"render",new Class<?>[]{detailType,String.class,boolean.class},detail,"",false);
            VoiceArabicText sameSource=(VoiceArabicText)field(activity,"hadithVoiceText");
            assertTrue(sameSource.isAttachedToWindow());assertSame(record,field(activity,"voiceHadithRecord"));
            int postedGeneration=((AtomicInteger)field(activity,"voiceGeneration")).get();
            assertEquals(-1,field(sameSource,"voiceStart"));
            // Stop and re-arm on the same source before its posted target runs.
            // Only the dialog mic is visible and the reader stays attached.
            VoiceDock dock=(VoiceDock)field(activity,"hadithVoiceDock");
            assertEquals(View.GONE,((VoiceDock)field(activity,"voiceDock")).getVisibility());
            assertTrue(dock.getChildAt(1).performClick());assertFalse(voice(activity).isEnabled());
            VoiceTap.start(activity);
            assertTrue(((AtomicInteger)field(activity,"voiceGeneration")).get()>postedGeneration);
            assertTrue(voice(activity).isEnabled());assertTrue((Boolean)field(activity,"voiceFollowMode"));
            assertSame(sameSource,field(activity,"hadithVoiceText"));assertTrue(sameSource.isAttachedToWindow());
            pump(0);
            assertNull("The old render callback cannot refill a cleared accepted cursor",field(activity,"voiceDeferredTarget"));
            assertNull(field(activity,"voiceDeferredHadith"));
            assertEquals("The same-source old target cannot re-anchor the new phrase","",field(activity,"voiceAnchorId"));
            assertEquals(-1,field(sameSource,"voiceStart"));assertEquals(-1,field(sameSource,"voiceEnd"));
            assertEquals(original,sameSource.getText().toString());
            assertEquals("Queued paint never changes the archived source",original,app.hadith.record(record.id).arabic);
        }
    }

    @Test public void latePermissionGrantAfterStopCannotRestartOrClaimDenial() throws Exception {
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            host.create().start().resume().visible();pump(30);MainActivity activity=host.get();
            Shadows.shadowOf(app).denyPermissions(Manifest.permission.RECORD_AUDIO);
            VoiceTap.start(activity);assertTrue((Boolean)field(activity,"pendingVoiceStart"));
            invoke(activity,"stopVoice");assertFalse((Boolean)field(activity,"pendingVoiceStart"));
            ShadowToast.reset();Shadows.shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO);
            permissionResult(activity,android.content.pm.PackageManager.PERMISSION_GRANTED);pump(30);
            assertFalse("Stop owns the intent even if a permission sheet replies later",voice(activity).isEnabled());
            assertNull("A stale grant is not a permission denial",ShadowToast.getTextOfLatestToast());
        }
    }

    @Test public void pendingPermissionResultStillStartsOrExplainsARealDenial() throws Exception {
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            host.create().start().resume().visible();pump(30);MainActivity activity=host.get();
            Shadows.shadowOf(app).denyPermissions(Manifest.permission.RECORD_AUDIO);
            VoiceTap.start(activity);assertTrue((Boolean)field(activity,"pendingVoiceStart"));
            ShadowToast.reset();
            permissionResult(activity,android.content.pm.PackageManager.PERMISSION_DENIED);pump(0);
            assertFalse(voice(activity).isEnabled());assertFalse((Boolean)field(activity,"pendingVoiceStart"));
            assertTrue(ShadowToast.getTextOfLatestToast().contains("permission was not granted"));
            VoiceTap.start(activity);assertTrue((Boolean)field(activity,"pendingVoiceStart"));Shadows.shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO);
            assertEquals("The permission provider reports the new grant",android.content.pm.PackageManager.PERMISSION_GRANTED,activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO));
            permissionResult(activity,android.content.pm.PackageManager.PERMISSION_GRANTED);pump(0);
            assertTrue("A current granted request still enables the microphone",voice(activity).isEnabled());
            assertFalse((Boolean)field(activity,"pendingVoiceStart"));readyProvider();
        }
    }

    private static void permissionResult(MainActivity activity,int result)throws Exception{
        // The Android dispatcher clears the in-flight permission request before calling the
        // Activity override. Calling only the override would make a second request look busy.
        android.content.Intent data=new android.content.Intent()
            .putExtra(android.content.pm.PackageManager.EXTRA_REQUEST_PERMISSIONS_NAMES,new String[]{Manifest.permission.RECORD_AUDIO})
            .putExtra(android.content.pm.PackageManager.EXTRA_REQUEST_PERMISSIONS_RESULTS,new int[]{result});
        Method dispatch=android.app.Activity.class.getDeclaredMethod("dispatchRequestPermissionsResult",int.class,android.content.Intent.class);
        dispatch.setAccessible(true);dispatch.invoke(activity,(Integer)field(activity,"VOICE_PERMISSION"),data);
    }

    private static void startMicrophone(MainActivity activity)throws Exception{
        VoiceTap.start(activity);pump(0);assertTrue(voice(activity).isEnabled());readyProvider();awaitVoiceWorker(activity);
    }
    private static void readyProvider(String... languages){
        SpeechRecognizer recognizer=ShadowSpeechRecognizer.getLatestSpeechRecognizer();assertNotNull(recognizer);
        if(Shadows.shadowOf(recognizer).getLastRecognizerIntent()==null){
            Shadows.shadowOf(recognizer).triggerSupportResult(new RecognitionSupport.Builder()
                .setInstalledOnDeviceLanguages(languages.length==0?Collections.singletonList("ar"):Arrays.asList(languages)).build());pump(0);
        }
        Shadows.shadowOf(recognizer).triggerOnReadyForSpeech(new Bundle());pump(0);
    }
    private static Bundle recognizedWords(String... text){
        Bundle result=new Bundle();result.putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION,new ArrayList<>(Arrays.asList(text)));return result;
    }
    private static RecognitionListener recognitionListener(SpeechRecognizer recognizer)throws Exception{
        Method state=ShadowSpeechRecognizer.class.getDeclaredMethod("getState");state.setAccessible(true);
        return (RecognitionListener)field(state.invoke(Shadows.shadowOf(recognizer)),"recognitionListener");
    }
    private static PersistentVoiceController voice(MainActivity activity)throws Exception{return (PersistentVoiceController)field(activity,"voiceController");}
    private static void awaitVoiceWorker(MainActivity activity)throws Exception{
        ((ExecutorService)field(activity,"voiceWorker")).submit(()->{}).get(20,TimeUnit.SECONDS);pump(0);
    }
    private static void pump(long millis){Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis));}
    private static View findDescription(View view,String description){
        if(description.contentEquals(view.getContentDescription()==null?"":view.getContentDescription()))return view;
        if(view instanceof ViewGroup)for(int i=0;i<((ViewGroup)view).getChildCount();i++){
            View found=findDescription(((ViewGroup)view).getChildAt(i),description);if(found!=null)return found;
        }
        return null;
    }
    private static Object field(Object owner,String name)throws Exception{Field f=owner.getClass().getDeclaredField(name);f.setAccessible(true);return f.get(owner);}
    private static void set(Object owner,String name,Object value)throws Exception{Field f=owner.getClass().getDeclaredField(name);f.setAccessible(true);f.set(owner,value);}
    private static void invoke(Object owner,String name)throws Exception{invoke(owner,name,new Class<?>[0]);}
    private static void invoke(Object owner,String name,Class<?>[] types,Object...args)throws Exception{Method m=owner.getClass().getDeclaredMethod(name,types);m.setAccessible(true);m.invoke(owner,args);}
}

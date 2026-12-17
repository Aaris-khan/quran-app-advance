package com.aaris.quran;

import static org.junit.Assert.*;
import android.Manifest;
import android.app.Dialog;
import android.app.Notification;
import android.app.NotificationManager;
import android.content.Intent;
import android.media.MediaPlayer;
import android.media.session.MediaSession;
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
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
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
import org.robolectric.android.controller.ServiceController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowChoreographer;
import org.robolectric.shadows.ShadowSpeechRecognizer;
import org.robolectric.shadows.ShadowMediaPlayer;

/** Actual Activity, source stores and search workers; only recognized-text callbacks are supplied. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=35,application=QuranApp.class,qualifiers="w412dp-h892dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
public final class VoiceDispatchTest {
    private QuranApp app;
    @Before public void ready() throws Exception {
        PacedMicrophone.install();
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
                VoiceTap.start(activity);pump(0);
                assertEquals(PersistentVoiceController.State.UNAVAILABLE,field(activity,"voiceState"));
                assertTrue(((String)field(activity,"voiceDetail")).contains("muted"));
            } finally {audio.setMicrophoneMute(false);}
            VoiceTap.start(activity);readyProvider();
            assertTrue(((PersistentVoiceController)field(activity,"voiceController")).isEnabled());
        }
    }

    @Test public void microphoneCancelsPlayAlreadyWaitingForTheServiceReadyCallback() throws Exception {
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class);
            WorkerBlock blocked=new WorkerBlock(app.recitationWorker)){
            host.create().start().resume().visible();pump(30);MainActivity activity=host.get();
            ServiceController<RecitationService> serviceHost=Robolectric.buildService(RecitationService.class).create();
            CountDownLatch initialized=(CountDownLatch)field(app,"ready"),pendingReadiness=new CountDownLatch(1);
            try{
                // A warm service handles accepted commands inline. Hold the actual
                // initialization boundary so this Play genuinely waits for readiness.
                set(app,"ready",pendingReadiness);assertFalse(app.isReady());
                RecitationService.command(activity,RecitationService.PLAY,1,1);
                Intent play=Shadows.shadowOf(app).getNextStartedService();assertNotNull(play);
                assertEquals(RecitationService.PLAY,play.getAction());
                serviceHost.get().onStartCommand(play,0,1);
                assertFalse("Readiness is still queued, so the active flag cannot identify this Play",app.recitationActive);
                assertNull("Waiting for readiness cannot enqueue an audio fetch",field(serviceHost.get(),"pending"));

                invoke(activity,"startVoiceSession",new Class<?>[]{boolean.class},false);pump(0);
                pendingReadiness.countDown();app.io.submit(()->{}).get(20,TimeUnit.SECONDS);pump(0);

                assertTrue(((PersistentVoiceController)field(activity,"voiceController")).isEnabled());
                assertFalse("An already-dispatched Play must not start behind the microphone",app.recitationActive);
                assertNull("Revoked playback cannot enqueue a remote audio fetch",field(serviceHost.get(),"pending"));
                assertTrue("The unused foreground service is stopped",Shadows.shadowOf(serviceHost.get()).isStoppedBySelf());
            }finally{pendingReadiness.countDown();set(app,"ready",initialized);serviceHost.destroy();}
        }
    }

    @Test public void microphoneCancelsAPlayIntentDeliveredAfterListeningStarts() throws Exception {
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class);
            WorkerBlock blocked=new WorkerBlock(app.recitationWorker)){
            host.create().start().resume().visible();pump(30);MainActivity activity=host.get();
            RecitationService.command(activity,RecitationService.PLAY,1,1);
            Intent oldPlay=Shadows.shadowOf(app).getNextStartedService();assertNotNull(oldPlay);
            assertEquals(RecitationService.PLAY,oldPlay.getAction());
            invoke(activity,"startVoiceSession",new Class<?>[]{boolean.class},false);
            assertFalse(app.recitationActive);

            ServiceController<RecitationService> serviceHost=Robolectric.buildService(RecitationService.class).create();
            try{
                serviceHost.get().onStartCommand(oldPlay,0,1);pump(0);
                assertTrue(((PersistentVoiceController)field(activity,"voiceController")).isEnabled());
                assertFalse("The service must reject a revoked intent even if it did not exist when Mic was tapped",app.recitationActive);
                assertNull(field(serviceHost.get(),"pending"));
                assertTrue(Shadows.shadowOf(serviceHost.get()).isStoppedBySelf());
            }finally{serviceHost.destroy();}

            // Revoking an old command must not permanently disable the user's next explicit Play.
            ServiceController<RecitationService> nextHost=Robolectric.buildService(RecitationService.class).create();
            try{
                RecitationService.command(activity,RecitationService.PLAY,1,2);
                Intent currentPlay=Shadows.shadowOf(app).getNextStartedService();assertNotNull(currentPlay);
                nextHost.get().onStartCommand(currentPlay,0,2);pump(0);
                assertTrue("A new explicit command still starts normally",app.recitationActive);
                assertFalse("New explicit playback takes ownership from the live mic",((PersistentVoiceController)field(activity,"voiceController")).isEnabled());
                assertEquals(2,app.recitationAyah);
                assertNotNull(field(nextHost.get(),"pending"));
            }finally{nextHost.destroy();}
        }
    }

    @Test public void microphoneCancelsDecoderReadinessBeforeThePauseCommandArrives() throws Exception {
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            host.create().start().resume().visible();pump(30);MainActivity activity=host.get();
            ShadowMediaPlayer.setMediaInfoProvider(source->new ShadowMediaPlayer.MediaInfo(60_000,-1));
            File folder=new File(app.getFilesDir(),"recitations-v2-coordinate/"+RecitationDownloads.IDS[0]+"/1");
            assertTrue(folder.isDirectory()||folder.mkdirs());
            File audio=new File(folder,"1.mp3");Files.write(audio.toPath(),new byte[1024]);
            Files.writeString(new File(folder,"1.sha256").toPath(),ContentStore.hash(audio),StandardCharsets.UTF_8);
            ServiceController<RecitationService> serviceHost=Robolectric.buildService(RecitationService.class).create();
            try{
                RecitationService.command(activity,RecitationService.PLAY,1,1);
                Intent play=Shadows.shadowOf(app).getNextStartedService();assertNotNull(play);
                serviceHost.get().onStartCommand(play,0,1);pump(0);
                app.recitationWorker.submit(()->{}).get(20,TimeUnit.SECONDS);pump(0);
                MediaPlayer player=(MediaPlayer)field(serviceHost.get(),"player");assertNotNull(player);
                assertEquals(ShadowMediaPlayer.State.PREPARING,Shadows.shadowOf(player).getState());

                invoke(activity,"startVoiceSession",new Class<?>[]{boolean.class},false);
                Intent pause=Shadows.shadowOf(app).getNextStartedService();assertNotNull(pause);
                assertEquals(RecitationService.PAUSE_ONLY,pause.getAction());
                // Platform readiness can race ahead of delivery of the separate pause intent.
                Shadows.shadowOf(player).invokePreparedListener();
                assertFalse("A decoder prepared after Mic was tapped cannot begin reciting into it",player.isPlaying());

                serviceHost.get().onStartCommand(pause,0,2);pump(0);
                assertTrue(app.recitationPaused);assertNull(field(serviceHost.get(),"player"));
                assertTrue(((PersistentVoiceController)field(activity,"voiceController")).isEnabled());
            }finally{serviceHost.destroy();}
        }
    }

    @Test public void microphoneRevokesOldNotificationResumeAndKeepsTheRefreshedAction() throws Exception {
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            host.create().start().resume().visible();pump(30);MainActivity activity=host.get();
            ShadowMediaPlayer.setMediaInfoProvider(source->new ShadowMediaPlayer.MediaInfo(60_000,-1));
            File folder=new File(app.getFilesDir(),"recitations-v2-coordinate/"+RecitationDownloads.IDS[0]+"/1");
            assertTrue(folder.isDirectory()||folder.mkdirs());
            File audio=new File(folder,"1.mp3");Files.write(audio.toPath(),new byte[1024]);
            Files.writeString(new File(folder,"1.sha256").toPath(),ContentStore.hash(audio),StandardCharsets.UTF_8);
            ServiceController<RecitationService> serviceHost=Robolectric.buildService(RecitationService.class).create();
            try{
                RecitationService service=serviceHost.get();
                RecitationService.command(activity,RecitationService.PLAY,1,1);
                service.onStartCommand(Shadows.shadowOf(app).getNextStartedService(),0,1);pump(0);
                app.recitationWorker.submit(()->{}).get(20,TimeUnit.SECONDS);pump(0);
                MediaPlayer player=(MediaPlayer)field(service,"player");assertNotNull(player);
                Shadows.shadowOf(player).invokePreparedListener();assertTrue(player.isPlaying());
                Shadows.shadowOf(player).setCurrentPosition(4321);
                service.onStartCommand(new Intent(service,RecitationService.class).setAction(RecitationService.PAUSE),0,2);pump(0);
                assertTrue(app.recitationPaused);
                NotificationManager notifications=app.getSystemService(NotificationManager.class);
                Notification oldNotification=Shadows.shadowOf(notifications).getNotification(42);assertNotNull(oldNotification);
                Intent oldResume=new Intent(Shadows.shadowOf(oldNotification.actions[1].actionIntent).getSavedIntent());

                invoke(activity,"startVoiceSession",new Class<?>[]{boolean.class},false);
                Intent pause=Shadows.shadowOf(app).getNextStartedService();assertNotNull(pause);
                assertEquals(RecitationService.PAUSE_ONLY,pause.getAction());
                service.onStartCommand(pause,0,3);pump(0);
                service.onStartCommand(oldResume,0,4);pump(0);
                assertTrue("A notification action sent before Mic cannot restart a paused recitation",app.recitationPaused);
                assertTrue("Rejected old playback cannot stop the newer microphone",((PersistentVoiceController)field(activity,"voiceController")).isEnabled());
                assertFalse(player.isPlaying());assertSame(player,field(service,"player"));
                assertEquals("Repeated microphone pause preserves the listening position",4321,player.getCurrentPosition());

                Notification refreshed=Shadows.shadowOf(notifications).getNotification(42);assertNotNull(refreshed);
                Intent freshResume=new Intent(Shadows.shadowOf(refreshed.actions[1].actionIntent).getSavedIntent());
                service.onStartCommand(freshResume,0,5);pump(0);
                assertTrue("The refreshed notification keeps explicit playback available",player.isPlaying());
                assertFalse("A fresh notification Play stops capture before audio resumes",((PersistentVoiceController)field(activity,"voiceController")).isEnabled());
                assertFalse(app.recitationPaused);assertSame(player,field(service,"player"));
            }finally{serviceHost.destroy();}
        }
    }

    @Test public void explicitBackgroundPlaybackSupersedesTheSuspendedMicrophoneOnReturn() throws Exception {
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            host.create().start().resume().visible();pump(30);MainActivity activity=host.get();
            ShadowMediaPlayer.setMediaInfoProvider(source->new ShadowMediaPlayer.MediaInfo(60_000,-1));
            File folder=new File(app.getFilesDir(),"recitations-v2-coordinate/"+RecitationDownloads.IDS[0]+"/1");
            assertTrue(folder.isDirectory()||folder.mkdirs());
            File audio=new File(folder,"1.mp3");Files.write(audio.toPath(),new byte[1024]);
            Files.writeString(new File(folder,"1.sha256").toPath(),ContentStore.hash(audio),StandardCharsets.UTF_8);
            ServiceController<RecitationService> serviceHost=Robolectric.buildService(RecitationService.class).create();
            try{
                RecitationService service=serviceHost.get();
                RecitationService.command(activity,RecitationService.PLAY,1,1);
                service.onStartCommand(Shadows.shadowOf(app).getNextStartedService(),0,1);pump(0);
                app.recitationWorker.submit(()->{}).get(20,TimeUnit.SECONDS);pump(0);
                MediaPlayer player=(MediaPlayer)field(service,"player");assertNotNull(player);
                Shadows.shadowOf(player).invokePreparedListener();assertTrue(player.isPlaying());
                Shadows.shadowOf(player).setCurrentPosition(4321);
                invoke(activity,"startVoiceSession",new Class<?>[]{boolean.class},false);
                service.onStartCommand(Shadows.shadowOf(app).getNextStartedService(),0,2);readyProvider();
                assertTrue(app.recitationPaused);
                PersistentVoiceController voice=(PersistentVoiceController)field(activity,"voiceController");
                assertTrue(voice.isEnabled());

                host.pause().stop();pump(0);
                Notification notification=Shadows.shadowOf(app.getSystemService(NotificationManager.class)).getNotification(42);
                assertNotNull(notification);
                Intent resume=new Intent(Shadows.shadowOf(notification.actions[1].actionIntent).getSavedIntent());
                service.onStartCommand(resume,0,3);pump(0);
                assertTrue("The explicit notification action can play while capture is suspended",player.isPlaying());
                assertFalse("A new playback choice revokes the earlier suspended microphone intent",voice.isEnabled());
                int positionBeforeReturn=player.getCurrentPosition();

                host.start().resume().visible();pump(0);
                Intent pause=Shadows.shadowOf(app).getNextStartedService();
                assertNull("Foreground return must honor the newer explicit playback choice",pause);
                assertFalse(app.recitationPaused);assertTrue(player.isPlaying());
                assertSame("Returning does not restart or replace the playing recitation",player,field(service,"player"));
                assertTrue("Background listening progress is preserved",player.getCurrentPosition()>=positionBeforeReturn);
                assertSame("Foreground return keeps the stopped voice owner",voice,field(activity,"voiceController"));
                assertFalse(voice.isEnabled());
            }finally{serviceHost.destroy();}
        }
    }

    @Test public void mediaSessionPlayAndSkipStopCaptureButQueuedOlderPlayCannot() throws Exception {
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            host.create().start().resume().visible();pump(30);MainActivity activity=host.get();
            installPlaybackFixtures(1,2);
            ServiceController<RecitationService> serviceHost=Robolectric.buildService(RecitationService.class).create();
            try{
                RecitationService service=serviceHost.get();MediaPlayer player=playSavedRecitation(activity,service,1);
                // Invoke the real callback registered with Android's MediaSession. This tests
                // headset/lock-screen command dispatch without pretending to have audio hardware.
                MediaSession.Callback controls=(MediaSession.Callback)field(field(field(service,"session"),"mCallback"),"mCallback");
                armMicrophoneAndPause(activity,service,2);
                PersistentVoiceController voice=(PersistentVoiceController)field(activity,"voiceController");
                controls.onPause();pump(0);
                assertTrue("A pure media pause does not revoke microphone intent",voice.isEnabled());
                controls.onPlay();pump(0);
                assertTrue(player.isPlaying());assertFalse("Headset Play owns audio before resume",voice.isEnabled());

                armMicrophoneAndPause(activity,service,3);
                controls.onSkipToNext();pump(0);
                assertFalse("Headset Next also transfers audio ownership",voice.isEnabled());
                app.recitationWorker.submit(()->{}).get(20,TimeUnit.SECONDS);pump(0);
                MediaPlayer next=(MediaPlayer)field(service,"player");assertNotNull(next);
                Shadows.shadowOf(next).invokePreparedListener();assertTrue(next.isPlaying());assertEquals(2,app.recitationAyah);

                armMicrophoneAndPause(activity,service,4);
                controls.onSkipToPrevious();pump(0);
                assertFalse("Headset Previous also transfers audio ownership",voice.isEnabled());
                app.recitationWorker.submit(()->{}).get(20,TimeUnit.SECONDS);pump(0);
                MediaPlayer previous=(MediaPlayer)field(service,"player");assertNotNull(previous);
                Shadows.shadowOf(previous).invokePreparedListener();assertTrue(previous.isPlaying());assertEquals(1,app.recitationAyah);

                controls.onPause();assertFalse(previous.isPlaying());
                CountDownLatch initialized=(CountDownLatch)field(app,"ready"),pendingReadiness=new CountDownLatch(1);
                try{
                    // Exercise a genuinely queued media command as well as the warm
                    // Play/Next/Previous paths above, which now run inline.
                    set(app,"ready",pendingReadiness);assertFalse(app.isReady());
                    controls.onPlay();
                    assertFalse("Headset Play waits at the held readiness boundary",previous.isPlaying());
                    invoke(activity,"startVoiceSession",new Class<?>[]{boolean.class},false);pump(0);
                    pendingReadiness.countDown();app.io.submit(()->{}).get(20,TimeUnit.SECONDS);pump(0);
                    assertTrue("A queued older headset command cannot revoke the newer Mic",voice.isEnabled());
                    assertFalse("A queued older headset command cannot resume behind Mic",previous.isPlaying());
                    Intent pause=Shadows.shadowOf(app).getNextStartedService();assertNotNull(pause);
                    assertEquals(RecitationService.PAUSE_ONLY,pause.getAction());service.onStartCommand(pause,0,5);pump(0);
                    assertTrue(voice.isEnabled());assertTrue(app.recitationPaused);
                }finally{pendingReadiness.countDown();set(app,"ready",initialized);}
            }finally{serviceHost.destroy();}
        }
    }

    @Test public void explicitPlaybackDuringRecreationPreventsRetainedMicrophoneRestart() throws Exception {
        ActivityController<MainActivity> old=Robolectric.buildActivity(MainActivity.class);
        ActivityController<MainActivity> replacement=null;
        ServiceController<RecitationService> serviceHost=null;
        boolean oldDestroyed=false;
        try{
            old.create().start().resume().visible();pump(30);MainActivity activity=old.get();
            installPlaybackFixtures(1);serviceHost=Robolectric.buildService(RecitationService.class).create();
            RecitationService service=serviceHost.get();MediaPlayer player=playSavedRecitation(activity,service,1);
            armMicrophoneAndPause(activity,service,2);
            Notification notification=Shadows.shadowOf(app.getSystemService(NotificationManager.class)).getNotification(42);
            Intent resume=new Intent(Shadows.shadowOf(notification.actions[1].actionIntent).getSavedIntent());
            Bundle saved=new Bundle();old.pause().saveInstanceState(saved).stop();
            Object retained=activity.onRetainNonConfigurationInstance();assertNotNull(retained);
            old.destroy();oldDestroyed=true;

            // No Activity callback is installed during this gap. The accepted explicit Play
            // must still supersede the user's older retained microphone-on intent.
            service.onStartCommand(resume,0,3);pump(0);assertTrue(player.isPlaying());
            replacement=Robolectric.buildActivity(MainActivity.class);
            Shadows.shadowOf(replacement.get()).setLastNonConfigurationInstance(retained);
            replacement.create(saved).start().resume().visible();pump(450);
            PersistentVoiceController fresh=(PersistentVoiceController)field(replacement.get(),"voiceController");
            assertFalse("Recreation cannot resurrect Mic over a newer explicit playback action",fresh.isEnabled());
            assertTrue(player.isPlaying());assertFalse(app.recitationPaused);
            assertNull("Stale retained capture cannot enqueue a new pause",Shadows.shadowOf(app).getNextStartedService());

            // A new manual Mic action remains available after rejecting only the old intent.
            armMicrophoneAndPause(replacement.get(),service,4);
            assertTrue(fresh.isEnabled());assertFalse(player.isPlaying());
        }finally{
            if(replacement!=null)replacement.close();
            if(!oldDestroyed)old.close();
            if(serviceHost!=null)serviceHost.destroy();
        }
    }

    @Test public void oldActivityDestructionCannotUnregisterReplacementPlaybackHandoff() throws Exception {
        ActivityController<MainActivity> old=Robolectric.buildActivity(MainActivity.class);
        ActivityController<MainActivity> replacement=null;
        ServiceController<RecitationService> serviceHost=null;
        boolean oldDestroyed=false;
        try{
            old.create().start().resume().visible();pump(30);old.pause().stop();
            replacement=Robolectric.buildActivity(MainActivity.class);
            replacement.create().start().resume().visible();pump(450);
            old.destroy();oldDestroyed=true;
            MainActivity activity=replacement.get();
            invoke(activity,"startVoiceSession",new Class<?>[]{boolean.class},false);readyProvider();
            PersistentVoiceController fresh=(PersistentVoiceController)field(activity,"voiceController");
            assertTrue(fresh.isEnabled());
            installPlaybackFixtures(1);serviceHost=Robolectric.buildService(RecitationService.class).create();
            MediaPlayer player=playSavedRecitation(activity,serviceHost.get(),1);
            assertTrue(player.isPlaying());
            assertFalse("The replacement's handoff survives delayed old Activity destruction",fresh.isEnabled());
        }finally{
            if(replacement!=null)replacement.close();
            if(!oldDestroyed)old.close();
            if(serviceHost!=null)serviceHost.destroy();
        }
    }

    @Test public void notificationPlaybackStopsEverySuspendedActivityMicrophone() throws Exception {
        try(ActivityController<MainActivity> older=Robolectric.buildActivity(MainActivity.class);
            ActivityController<MainActivity> newer=Robolectric.buildActivity(MainActivity.class)){
            older.create().start().resume().visible();pump(30);
            invoke(older.get(),"startVoiceSession",new Class<?>[]{boolean.class},false);readyProvider();
            PersistentVoiceController olderVoice=(PersistentVoiceController)field(older.get(),"voiceController");
            older.pause().stop();pump(0);
            assertTrue("The older Activity retains its suspended microphone intent",olderVoice.isEnabled());

            newer.create().start().resume().visible();pump(450);
            invoke(newer.get(),"startVoiceSession",new Class<?>[]{boolean.class},false);readyProvider();
            PersistentVoiceController newerVoice=(PersistentVoiceController)field(newer.get(),"voiceController");
            installPlaybackFixtures(1);
            ServiceController<RecitationService> serviceHost=Robolectric.buildService(RecitationService.class).create();
            try{
                MediaPlayer player=playSavedRecitation(newer.get(),serviceHost.get(),1);
                assertFalse("Explicit playback revokes every live Activity's suspended capture intent",olderVoice.isEnabled());
                assertFalse(newerVoice.isEnabled());assertTrue(player.isPlaying());
                newer.pause().stop();older.start().resume().visible();pump(0);
                assertFalse("Returning to an older Activity cannot restore capture over newer playback",olderVoice.isEnabled());
                assertNull("The older foreground Activity must not pause the accepted recitation",Shadows.shadowOf(app).getNextStartedService());
                assertTrue(player.isPlaying());assertFalse(app.recitationPaused);
            }finally{serviceHost.destroy();}
        }
    }

    @Test public void simultaneouslyResumedActivitiesCannotKeepAnotherCaptureBehindPlayback() throws Exception {
        try(ActivityController<MainActivity> older=Robolectric.buildActivity(MainActivity.class);
            ActivityController<MainActivity> newer=Robolectric.buildActivity(MainActivity.class)){
            // Modern Android can keep multiple windows resumed. Do not assume registering
            // the newer screen implies that the previous Activity has paused or been destroyed.
            older.create().start().resume().visible();pump(30);
            invoke(older.get(),"startVoiceSession",new Class<?>[]{boolean.class},false);readyProvider();
            PersistentVoiceController olderVoice=(PersistentVoiceController)field(older.get(),"voiceController");
            newer.create().start().resume().visible();pump(450);
            invoke(newer.get(),"startVoiceSession",new Class<?>[]{boolean.class},false);readyProvider();
            PersistentVoiceController newerVoice=(PersistentVoiceController)field(newer.get(),"voiceController");
            assertTrue(olderVoice.isEnabled());assertTrue(newerVoice.isEnabled());
            installPlaybackFixtures(1);
            ServiceController<RecitationService> serviceHost=Robolectric.buildService(RecitationService.class).create();
            try{
                MediaPlayer player=playSavedRecitation(newer.get(),serviceHost.get(),1);
                assertFalse("An older resumed window cannot keep capturing behind explicit playback",olderVoice.isEnabled());
                assertFalse(newerVoice.isEnabled());assertTrue(player.isPlaying());
            }finally{serviceHost.destroy();}
        }
    }

    private void installPlaybackFixtures(int... ayahs)throws Exception{
        ShadowMediaPlayer.setMediaInfoProvider(source->new ShadowMediaPlayer.MediaInfo(60_000,-1));
        File folder=new File(app.getFilesDir(),"recitations-v2-coordinate/"+RecitationDownloads.IDS[0]+"/1");
        assertTrue(folder.isDirectory()||folder.mkdirs());
        for(int ayah:ayahs){
            File audio=new File(folder,ayah+".mp3");Files.write(audio.toPath(),new byte[1024]);
            Files.writeString(new File(folder,ayah+".sha256").toPath(),ContentStore.hash(audio),StandardCharsets.UTF_8);
        }
    }
    private MediaPlayer playSavedRecitation(MainActivity activity,RecitationService service,int ayah)throws Exception{
        RecitationService.command(activity,RecitationService.PLAY,1,ayah);
        Intent play=Shadows.shadowOf(app).getNextStartedService();assertNotNull(play);assertEquals(RecitationService.PLAY,play.getAction());
        service.onStartCommand(play,0,1);pump(0);
        app.recitationWorker.submit(()->{}).get(20,TimeUnit.SECONDS);pump(0);
        MediaPlayer player=(MediaPlayer)field(service,"player");assertNotNull(player);
        Shadows.shadowOf(player).invokePreparedListener();assertTrue(player.isPlaying());return player;
    }
    private void armMicrophoneAndPause(MainActivity activity,RecitationService service,int startId)throws Exception{
        invoke(activity,"startVoiceSession",new Class<?>[]{boolean.class},false);
        Intent pause=Shadows.shadowOf(app).getNextStartedService();assertNotNull(pause);assertEquals(RecitationService.PAUSE_ONLY,pause.getAction());
        service.onStartCommand(pause,0,startId);readyProvider();
        assertTrue(((PersistentVoiceController)field(activity,"voiceController")).isEnabled());assertTrue(app.recitationPaused);
    }

    private static Bundle speech(String... phrases){
        Bundle words=new Bundle();
        words.putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION,new ArrayList<>(Arrays.asList(phrases)));
        return words;
    }

    @Test public void successiveSpokenReferencesStartFreshButSplitReferencesStillJoin() throws Exception {
        // Only pump() should advance the provider clock. Automatic frames from a pending
        // search can otherwise turn a 300 ms interval into a five-second speech pause.
        ShadowChoreographer.setPaused(true);
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(15));
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            host.create().start().resume().visible();pump(30);MainActivity activity=host.get();
            invoke(activity,"searchScreen");VoiceTap.start(activity);readyProvider();
            SpeechRecognizer engine=ShadowSpeechRecognizer.getLatestSpeechRecognizer();
            ShadowSpeechRecognizer provider=Shadows.shadowOf(engine);
            EditText query=(EditText)field(activity,"searchField");
            provider.triggerOnResults(speech("2:255","2:254"));pump(300);
            provider.triggerOnPartialResults(speech("सूरह पच्चीस"));pump(0);
            assertEquals("A finished coordinate must not prefix another search","सूरह पच्चीस",query.getText().toString());
            provider.triggerOnResults(speech("सूरह पच्चीस"));pump(300);
            provider.triggerOnResults(speech("आयत बत्तीस"));pump(0);
            assertEquals("सूरह पच्चीस आयत बत्तीस",query.getText().toString());
            VoiceDispatchQueue queue=(VoiceDispatchQueue)field(activity,"voiceDispatchQueue");
            await(()->!queue.isBusy()&&!queue.hasPending(),45);
            assertEquals(Collections.singletonList("सूरह पच्चीस आयत बत्तीस"),field(activity,"voiceHypotheses"));
            List<?> hits=(List<?>)field(activity,"quranHits");assertEquals(1,hits.size());
            assertEquals("Q:25:32",((SearchEngine.Result)hits.get(0)).ayah.id);
            pump(300);provider.triggerOnResults(speech("2 255"));pump(300);
            assertEquals("2 255",query.getText().toString());
            provider.triggerOnResults(speech("Bukhari 1"));pump(300);
            assertEquals("Bukhari 1",query.getText().toString());
            provider.triggerOnResults(speech("112:1"));pump(0);
            assertEquals("112:1",query.getText().toString());
            assertTrue((Boolean)field(activity,"searching"));
            assertSame("A reference boundary must not rebind the provider",engine,ShadowSpeechRecognizer.getLatestSpeechRecognizer());
            String digits="";
            for(String digit:new String[]{"5","5","6"}){
                pump(300);provider.triggerOnResults(speech(digit));pump(0);
                digits=digits.isEmpty()?digit:digits+" "+digit;
                assertEquals("Keep each spoken digit as it arrives",digits,query.getText().toString());
            }
            assertEquals("A split Hadith number must keep its individual digits","5 5 6",query.getText().toString());
        }
    }

    @Test public void splitSpokenHadithAndNextQuranReferenceKeepTheirOwnSourceAndText() throws Exception {
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            host.create().start().resume().visible();pump(30);MainActivity activity=host.get();
            invoke(activity,"searchScreen");VoiceTap.start(activity);readyProvider();
            SpeechRecognizer engine=ShadowSpeechRecognizer.getLatestSpeechRecognizer();
            ShadowSpeechRecognizer provider=Shadows.shadowOf(engine);
            EditText query=(EditText)field(activity,"searchField");
            VoiceDispatchQueue queue=(VoiceDispatchQueue)field(activity,"voiceDispatchQueue");
            provider.triggerOnResults(speech("बुखारी हदीस नंबर पाँच सौ"));pump(300);
            provider.triggerOnResults(speech("छप्पन"));pump(0);
            String book="बुखारी हदीस नंबर पाँच सौ छप्पन";
            assertEquals(book,query.getText().toString());
            await(()->!queue.isBusy()&&!queue.hasPending()&&book.equals(field(activity,"renderedSearchQuery")),45);
            List<?> hits=(List<?>)field(activity,"hadithHits");
            assertFalse(hits.isEmpty());
            HadithStore.Hit hit=(HadithStore.Hit)hits.get(0);
            assertEquals("bukhari",hit.record.collectionId);assertEquals("556",hit.record.number);
            assertTrue(((List<?>)field(activity,"quranHits")).isEmpty());
            String ayah="मुझे सूरह दो की २५५वीं आयत दिखाओ";
            pump(300);provider.triggerOnResults(speech(ayah));pump(0);
            await(()->!queue.isBusy()&&!queue.hasPending()&&firstQuran(activity,"Q:2:255"),45);
            assertTrue(((List<?>)field(activity,"hadithHits")).isEmpty());
            assertEquals(ayah,query.getText().toString());
            assertTrue((Boolean)field(activity,"searching"));
            assertSame(engine,ShadowSpeechRecognizer.getLatestSpeechRecognizer());
        }
    }

    @Test public void singleMicReportsAutomaticLanguageFallbackWithoutASecondControl() throws Exception {
        app.getSharedPreferences("voice_session",0).edit().putBoolean("auto_language",true).commit();
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            host.create().start().resume().visible();pump(30);MainActivity activity=host.get();
            invoke(activity,"searchScreen");
            VoiceDock dock=(VoiceDock)field(activity,"voiceDock");
            assertEquals(View.GONE,dock.getChildAt(0).getVisibility());
            VoiceTap.start(activity);readyProvider();
            assertTrue(dock.getChildAt(0).getContentDescription().toString().contains("Automatic"));
            Shadows.shadowOf(ShadowSpeechRecognizer.getLatestSpeechRecognizer())
                .triggerOnError(SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED);pump(300);readyProvider();
            String fallback=java.util.Locale.forLanguageTag("ar").getDisplayLanguage();
            assertTrue(dock.getChildAt(0).getContentDescription().toString().contains(fallback));
            assertFalse(dock.getChildAt(0).getContentDescription().toString().contains("Automatic"));
            assertTrue(dock.getChildAt(1).performClick());
            assertEquals(View.GONE,dock.getChildAt(0).getVisibility());
            assertTrue("Fallback must not change the saved choice",app.getSharedPreferences("voice_session",0).getBoolean("auto_language",false));
        }
    }

    @Test public void permissionLossFlushesVisibleSearchTextBeforeDispatch() throws Exception {
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            host.create().start().resume().visible();pump(30);MainActivity activity=host.get();
            invoke(activity,"searchScreen");VoiceTap.start(activity);readyProvider();
            ShadowSpeechRecognizer provider=Shadows.shadowOf(ShadowSpeechRecognizer.getLatestSpeechRecognizer());
            provider.triggerOnPartialResults(speech("2:255"));pump(0);
            assertEquals("2:255",((EditText)field(activity,"searchField")).getText().toString());
            provider.triggerOnError(SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS);pump(0);
            assertEquals(PersistentVoiceController.State.UNAVAILABLE,field(activity,"voiceState"));
            assertEquals("The text already on screen must still be searched","2:255",field(activity,"searchQuery"));
            await(()->!((List<?>)field(activity,"quranHits")).isEmpty(),45);
            assertEquals("Quran · 2:255",((TextView)field(activity,"searchStatus")).getText().toString());
            assertFalse(((PersistentVoiceController)field(activity,"voiceController")).isEnabled());
        }
    }

    @Test public void clearIsImmediatelyUsableDuringTheFirstProvisionalPhrase() throws Exception {
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            host.create().start().resume().visible();pump(30);MainActivity activity=host.get();
            invoke(activity,"searchScreen");VoiceTap.start(activity);readyProvider();
            View clear=findDescription((View)field(activity,"root"),"Clear search");assertNotNull(clear);
            assertEquals("Empty input gives the editor the full width",View.GONE,clear.getVisibility());
            Shadows.shadowOf(ShadowSpeechRecognizer.getLatestSpeechRecognizer()).triggerOnPartialResults(speech("2:255"));pump(0);
            assertEquals(View.VISIBLE,clear.getVisibility());
            assertTrue(clear.performClick());pump(400);
            assertEquals("",((EditText)field(activity,"searchField")).getText().toString());
            assertEquals("Clearing restores the editor width",View.GONE,clear.getVisibility());
            assertFalse(((PersistentVoiceController)field(activity,"voiceController")).isEnabled());
            assertTrue(((List<?>)field(activity,"quranHits")).isEmpty());
        }
    }

    @Test public void liveArabicPartialReachesSearchAndAyahBeforeFinal() throws Exception {
        app.getSharedPreferences("voice_session",0).edit().putString("language","hi-IN").putBoolean("auto_language",true).commit();
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            host.create().start().resume().visible();pump(30);MainActivity activity=host.get();
            invoke(activity,"searchScreen");VoiceTap.start(activity);pump(0);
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
            invoke(activity,"searchScreen");VoiceTap.start(activity);readyProvider();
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
                assertEquals("Source preview keeps the loader until the full index is ready",View.VISIBLE,((View)field(activity,"searchProgress")).getVisibility());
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
            assertEquals(View.GONE,((View)field(activity,"searchProgress")).getVisibility());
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
            VoiceTap.start(activity);readyProvider();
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
            pump(300);
            ShadowSpeechRecognizer next=Shadows.shadowOf(ShadowSpeechRecognizer.getLatestSpeechRecognizer());
            next.triggerOnPartialResults(speech("another provisional phrase"));pump(0);
            assertFalse(((TextView)field(dock,"heard")).getText().toString().isEmpty());
            next.triggerOnError(SpeechRecognizer.ERROR_NO_MATCH);pump(0);
            assertEquals("A discarded partial cannot keep saying Hearing during recovery","",field(activity,"voiceHeardText"));
            assertEquals(View.GONE,((TextView)field(dock,"heard")).getVisibility());
            invoke(activity,"stopVoice");
            assertEquals("",field(activity,"voiceHeardText"));
            assertEquals("",((TextView)field(dock,"heard")).getText().toString());
        }
    }

    @Test public void correctedFinalPreemptsABlockedProvisionalSearch() throws Exception {
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class);
            WorkerBlock blocked=new WorkerBlock(app.quranSearchWorker)) {
            host.create().start().resume().visible();pump(30);
            MainActivity activity=host.get();
            invoke(activity,"searchScreen");VoiceTap.start(activity);readyProvider();
            PersistentVoiceController.Listener listener=(PersistentVoiceController.Listener)
                    field(field(activity,"voiceController"),"listener");
            VoiceTranscript words=new VoiceTranscript();
            listener.onTranscript(words.accept(1,Collections.singletonList("قل اعوذ بحفظ الفلق"),false,0));
            pump(150);
            // A cold index submits a source preview to this same worker.
            Future<?> partial=(Future<?>)field(activity,"quranPreviewTask");
            if (partial == null) partial=(Future<?>)field(activity,"quranSearchTask");
            assertNotNull(partial);
            assertFalse(partial.isDone());
            int generation=((AtomicInteger)field(activity,"searchGeneration")).get();
            listener.onTranscript(words.accept(1,Collections.singletonList("قل اعوذ برب الفلق"),true,400));
            pump(30);
            assertTrue(partial.isCancelled());
            assertEquals(generation+1,((AtomicInteger)field(activity,"searchGeneration")).get());
            assertEquals("قل اعوذ برب الفلق",((EditText)field(activity,"searchField")).getText().toString());
            blocked.release();
            VoiceDispatchQueue queue=(VoiceDispatchQueue)field(activity,"voiceDispatchQueue");
            await(()->!queue.isBusy()&&!queue.hasPending(),60);
        }
    }

    @Test public void speechBurstKeepsOneSearchAndDeliversNewestFinalWithoutCancelChurn() throws Exception {
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            host.create().start().resume().visible();pump(30);MainActivity activity=host.get();
            invoke(activity,"searchScreen");VoiceTap.start(activity);readyProvider();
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
            VoiceTap.start(activity);readyProvider();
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
            invoke(activity,"searchScreen");VoiceTap.start(activity);readyProvider();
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
            invoke(activity,"searchScreen");VoiceTap.start(activity);readyProvider();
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
            invoke(activity,"searchScreen");VoiceTap.start(activity);readyProvider();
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
            invoke(activity,"searchScreen");VoiceTap.start(activity);readyProvider();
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
            invoke(activity,"searchScreen");VoiceTap.start(activity);readyProvider();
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
            VoiceTap.start(restored);readyProvider();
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

            VoiceTap.start(activity);readyProvider();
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
            invoke(activity,"searchScreen");VoiceTap.start(activity);readyProvider();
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
            TextView explanation=findText(activity.getWindow().getDecorView(),"Voice alternative · إنما الأعمال بالنيات");
            assertNotNull("The result exposes which recognition wording supported it",explanation);
        }
    }

    @Test public void oneDistantPartialAcrossTwoAyahsFollowsTheLastSourceWord() throws Exception {
        checkDistantPartial("الحمد لله رب العالمين الرحمن الرحيم","Q:1:3");
    }

    @Test public void oneDistantPartialAcrossThreeAyahsKeepsOrdinarySpellingAndOriginalHighlight() throws Exception {
        checkDistantPartial("الحمد لله رب العالمين الرحمن الرحيم مالك يوم الدين","Q:1:4");
    }

    private void checkDistantPartial(String phrase,String target) throws Exception {
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            host.create().start().resume().visible();pump(30);MainActivity activity=host.get();
            invoke(activity,"open",new Class<?>[]{int.class,int.class},103,1);pump(30);
            VoiceTap.start(activity);readyProvider();
            ShadowSpeechRecognizer provider=Shadows.shadowOf(ShadowSpeechRecognizer.getLatestSpeechRecognizer());
            provider.triggerOnPartialResults(speech(phrase));pump(60);
            VoiceDispatchQueue queue=(VoiceDispatchQueue)field(activity,"voiceDispatchQueue");
            await(()->!queue.isBusy()&&!queue.hasPending(),45);pump(500);
            assertEquals(target,field(activity,"voiceAnchorId"));
            assertEquals(phrase,field(activity,"voiceHeardText"));
            QuranText verse=(QuranText)((Map<?,?>)field(activity,"readerVerses")).get(target);
            assertEquals(app.content.ayah(target).arabic,verse.getText().toString());
            assertTrue((int)field(verse,"voiceStart")>0);
            assertEquals(verse.length(),field(verse,"voiceEnd"));
            assertFalse((Boolean)field(activity,"voiceHeardFinal"));
        }
    }

    @Test public void completedNegativeAyahAdvancesToItsConfirmedNextSource() throws Exception {
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            host.create().start().resume().visible();pump(30);MainActivity activity=host.get();
            invoke(activity,"open",new Class<?>[]{int.class,int.class},92,15);pump(30);
            VoiceTap.start(activity);readyProvider();assertTrue((Boolean)field(activity,"voiceFollowMode"));
            PersistentVoiceController.Listener listener=(PersistentVoiceController.Listener)field(field(activity,"voiceController"),"listener");
            VoiceDispatchQueue queue=(VoiceDispatchQueue)field(activity,"voiceDispatchQueue");
            Ayah preceding=app.content.ayah("Q:92:15"),following=app.content.ayah("Q:92:16");
            assertNotNull(preceding);assertNotNull(following);
            VoiceTranscript words=new VoiceTranscript();
            listener.onTranscript(words.accept(1,Collections.singletonList(preceding.arabic),true,1000));pump(0);
            await(()->preceding.id.equals(field(activity,"voiceAnchorId"))&&!queue.isBusy(),30);
            // Keep the actual views for the last two words: the confirmed ending
            // unmounts this page before the next provider event.
            Map<?,?> verses=(Map<?,?>)field(activity,"readerVerses");
            QuranText active=(QuranText)verses.get(following.id),previous=(QuranText)verses.get(preceding.id);
            assertNotNull(active);assertNotNull(previous);
            listener.onTranscript(words.accept(2,Collections.singletonList(following.arabic),true,2000));pump(0);
            await(()->following.id.equals(field(activity,"voiceAnchorId"))&&!queue.isBusy(),30);

            assertEquals("The silent checkpoint follows the accepted canonical next ayah",following.id,field(activity,"voiceCheckpointId"));
            assertEquals(17,field(activity,"readerStart"));
            QuranText opening=(QuranText)verses.get("Q:92:17");
            assertNotNull(opening);
            assertEquals("Turning the page must not highlight unheard text",-1,field(opening,"voiceStart"));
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

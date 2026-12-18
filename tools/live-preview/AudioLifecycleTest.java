package com.aaris.quran;

import static org.junit.Assert.*;

import android.app.Application;
import android.content.Context;
import android.content.Intent;
import android.content.BroadcastReceiver;
import android.database.MatrixCursor;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.os.Looper;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.CountDownLatch;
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
import org.robolectric.android.controller.ServiceController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowAudioManager;
import org.robolectric.shadows.ShadowMediaPlayer;

/** Real playback owners with deterministic platform callbacks; no audio hardware or network. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=35,application=Application.class,shadows=AudioLifecycleTest.InspectMediaPlayer.class)
@LooperMode(LooperMode.Mode.PAUSED)
public final class AudioLifecycleTest {
    private Context context;
    private QuranAudioStore store;
    private WordAudioPlayer words;
    private List<ContentStore.Word> clips;
    private final List<MediaPlayer> created=new ArrayList<>();

    @Before public void localFixtureAndPlatformPlayback() throws Exception {
        context=RuntimeEnvironment.getApplication();
        InspectMediaPlayer.rejectSource=false;
        InspectMediaPlayer.rejectStart=false;
        ShadowMediaPlayer.setCreateListener((player,shadow)->created.add(player));
        // Leave preparation under each test's control, so delayed/stale platform events can
        // be delivered in the exact order that originally broke playback.
        ShadowMediaPlayer.setMediaInfoProvider(source->new ShadowMediaPlayer.MediaInfo(60_000,-1));
        store=new QuranAudioStore(context,QuranAudioStore.CANONICAL_ALIGNMENT_HASH);
        installSyntheticClips(store);
        clips=Arrays.asList(word(1),word(2));
        words=new WordAudioPlayer(context,store);
    }

    @After public void closePlayback()throws Exception{
        if(words!=null)words.close();
        if(context instanceof QuranApp){
            QuranApp app=(QuranApp)context;
            if(app.audioDownloads!=null)app.audioDownloads.cancel();
            if(app.recitationDownloads!=null){app.recitationDownloads.cancelDownload();app.recitationDownloads.cancelPlaybackFetch();}
            app.main.removeCallbacksAndMessages(null);
            // Robolectric creates one Application per test. Stop its process-owned workers
            // before closing the copied source packs, including a still-opening Hadith pack.
            for(Field field:QuranApp.class.getDeclaredFields())if(ExecutorService.class.isAssignableFrom(field.getType())){
                field.setAccessible(true);((ExecutorService)field.get(app)).shutdownNow();
            }
            boolean stopped=true;
            for(Field field:QuranApp.class.getDeclaredFields())if(ExecutorService.class.isAssignableFrom(field.getType())){
                field.setAccessible(true);stopped&=((ExecutorService)field.get(app)).awaitTermination(15,TimeUnit.SECONDS);
            }
            app.main.removeCallbacksAndMessages(null);
            if(app.audio!=null)app.audio.close();if(app.content!=null)app.content.close();if(app.learning!=null)app.learning.close();
            if(app.hadith!=null)app.hadith.close();if(app.translations!=null)app.translations.close();app.search=null;
            assertTrue("Every isolated application's worker must terminate",stopped);
        }
        if(context!=null)try(java.util.stream.Stream<Path> paths=Files.walk(context.getFilesDir().toPath())){
            for(Path path:(Iterable<Path>)paths.sorted(java.util.Comparator.reverseOrder())::iterator)Files.deleteIfExists(path);
        }
    }

    @Test public void failedDataSourceClosesBothMediaPlayerAndFileDescriptor() {
        InspectMediaPlayer.rejectSource=true;
        assertFalse(words.play(clips.get(0)));
        assertEquals(1,created.size());
        MediaPlayer failed=created.get(0);
        InspectMediaPlayer shadow=(InspectMediaPlayer)Shadows.shadowOf(failed);
        assertNotNull("The failure happened after opening the real file",shadow.descriptor);
        assertFalse("A failed source setup cannot leak a container descriptor",shadow.descriptor.valid());
        assertEquals("A failed source setup cannot leak a MediaPlayer",ShadowMediaPlayer.State.END,shadow.getState());
        ShadowAudioManager audio=audio();
        assertSame(audio.getLastAudioFocusRequest().audioFocusRequest,audio.getLastAbandonedAudioFocusRequest());
    }

    @Test public void lateErrorFromCompletedClipCannotStopTheNextWord() {
        assertTrue(words.play(clips.get(0)));
        MediaPlayer first=created.get(0);
        Shadows.shadowOf(first).invokePreparedListener();
        Shadows.shadowOf(first).invokeCompletionListener();pump();
        assertEquals("Completing a clip must never start another word",1,created.size());
        assertFalse(((InspectMediaPlayer)Shadows.shadowOf(first)).descriptor.valid());
        assertTrue(words.play(clips.get(1)));
        assertEquals(2,created.size());
        MediaPlayer second=created.get(1);
        assertEquals(ShadowMediaPlayer.State.PREPARING,Shadows.shadowOf(second).getState());

        // A late callback from the first tap cannot interrupt the next explicit tap.
        Shadows.shadowOf(first).invokeErrorListener(MediaPlayer.MEDIA_ERROR_UNKNOWN,0);
        pump();
        assertEquals("The new word still owns playback",ShadowMediaPlayer.State.PREPARING,Shadows.shadowOf(second).getState());
        assertTrue(((InspectMediaPlayer)Shadows.shadowOf(second)).descriptor.valid());

        Shadows.shadowOf(second).invokePreparedListener();
        assertTrue(second.isPlaying());
        Shadows.shadowOf(second).invokeCompletionListener();
        pump();
        assertEquals(2,created.size());
        assertFalse(((InspectMediaPlayer)Shadows.shadowOf(second)).descriptor.valid());
    }

    @Test public void replacingOrStoppingPlaybackRejectsLatePreparedCallbacks() {
        assertTrue(words.play(clips.get(0)));MediaPlayer old=created.get(0);
        assertTrue(words.play(clips.get(1)));MediaPlayer current=created.get(1);
        Shadows.shadowOf(old).invokePreparedListener();
        assertEquals(ShadowMediaPlayer.State.END,Shadows.shadowOf(old).getState());
        assertEquals(ShadowMediaPlayer.State.PREPARING,Shadows.shadowOf(current).getState());
        words.stop();
        Shadows.shadowOf(current).invokePreparedListener();
        assertEquals("Stop remains authoritative after decoder readiness",ShadowMediaPlayer.State.END,Shadows.shadowOf(current).getState());
        assertFalse(((InspectMediaPlayer)Shadows.shadowOf(current)).descriptor.valid());
    }

    @Test public void speechDuckingRequestStopsWordAudioInsteadOfOverlappingSpeech() {
        assertTrue(words.play(clips.get(0)));MediaPlayer player=created.get(0);
        Shadows.shadowOf(player).invokePreparedListener();assertTrue(player.isPlaying());
        ShadowAudioManager.AudioFocusRequest requested=audio().getLastAudioFocusRequest();
        requested.listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK);
        assertEquals("Speech is never left playing over another voice",ShadowMediaPlayer.State.END,Shadows.shadowOf(player).getState());
        assertFalse(((InspectMediaPlayer)Shadows.shadowOf(player)).descriptor.valid());
        requested.listener.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN);
        assertEquals("A focus return cannot restart a completed/cancelled word",1,created.size());
    }

    @Test public void disconnectingAHeadsetStopsAndReleasesThePrivateClip() {
        assertTrue(words.play(clips.get(0)));MediaPlayer player=created.get(0);
        Shadows.shadowOf(player).invokePreparedListener();
        context.sendBroadcast(new Intent(AudioManager.ACTION_AUDIO_BECOMING_NOISY));pump();
        assertEquals(ShadowMediaPlayer.State.END,Shadows.shadowOf(player).getState());
        assertFalse(((InspectMediaPlayer)Shadows.shadowOf(player)).descriptor.valid());
    }

    @Test public void deniedFocusDoesNotOpenAudioOrLeaveAPlayer() {
        audio().setNextFocusRequestResponse(AudioManager.AUDIOFOCUS_REQUEST_FAILED);
        assertFalse(words.play(clips.get(0)));
        assertTrue(created.isEmpty());
    }

    @Test @Config(application=QuranApp.class)
    public void microphonePauseIsIdempotentAndKeepsTheRecitationPosition() throws Exception {
        QuranApp app=readyApplication();
        ServiceController<RecitationService> host=Robolectric.buildService(RecitationService.class).create();
        try{
            RecitationService service=host.get();MediaPlayer player=playingRecitation(service,app);
            Shadows.shadowOf(player).setCurrentPosition(4321);
            pauseOnly(service,1);
            assertTrue(app.recitationPaused);assertFalse(player.isPlaying());
            assertEquals(4321,player.getCurrentPosition());
            pauseOnly(service,2);
            assertTrue("Arming the mic cannot toggle a paused recitation on",app.recitationPaused);
            assertSame("Repeated pause retains the loaded source",player,field(service,"player"));
            assertEquals(4321,player.getCurrentPosition());
        }finally{host.destroy();}
    }

    @Test @Config(application=QuranApp.class)
    public void microphonePauseRevokesAnEarlierTransientFocusAutoResume() throws Exception {
        QuranApp app=readyApplication();
        ServiceController<RecitationService> host=Robolectric.buildService(RecitationService.class).create();
        try{
            RecitationService service=host.get();MediaPlayer player=playingRecitation(service,app);
            AudioFocusRequest focus=(AudioFocusRequest)field(service,"focus");
            focus.getOnAudioFocusChangeListener().onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT);
            assertFalse(player.isPlaying());assertTrue((Boolean)field(service,"resumeAfterTransientFocusLoss"));
            pauseOnly(service,1);
            focus.getOnAudioFocusChangeListener().onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN);
            assertTrue(app.recitationPaused);
            assertFalse("Transient focus recovery must not play into an explicitly armed microphone",player.isPlaying());
        }finally{host.destroy();}
    }

    @Test @Config(application=QuranApp.class)
    public void queuedCompletionCannotAdvanceOrRepeatAfterTheUserPauses() throws Exception {
        QuranApp app=readyApplication();
        ServiceController<RecitationService> host=Robolectric.buildService(RecitationService.class).create();
        try{
            RecitationService service=host.get();MediaPlayer player=playingRecitation(service,app);
            app.getSharedPreferences("recitation",0).edit().putInt("repeat",2).commit();
            MediaPlayer.OnCompletionListener completion=Shadows.shadowOf(player).getOnCompletionListener();assertNotNull(completion);
            // Exercise the existing notification action so this race is independent of the
            // separate microphone PAUSE_ONLY contract.
            service.onStartCommand(new Intent(service,RecitationService.class).setAction(RecitationService.PAUSE),0,1);pump();
            assertTrue(app.recitationPaused);assertFalse(player.isPlaying());
            completion.onCompletion(player);pump();
            assertTrue("A queued decoder completion cannot undo an explicit pause",app.recitationPaused);
            assertSame(player,field(service,"player"));assertEquals(0,field(service,"repeatCompleted"));
        }finally{host.destroy();}
    }

    @Test @Config(application=QuranApp.class)
    public void repeatedTransientLossStillResumesWhenFocusActuallyReturns() throws Exception {
        QuranApp app=readyApplication();
        ServiceController<RecitationService> host=Robolectric.buildService(RecitationService.class).create();
        try{
            RecitationService service=host.get();MediaPlayer player=playingRecitation(service,app);
            AudioFocusRequest focus=(AudioFocusRequest)field(service,"focus");
            focus.getOnAudioFocusChangeListener().onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT);
            focus.getOnAudioFocusChangeListener().onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK);
            assertTrue(app.recitationPaused);
            focus.getOnAudioFocusChangeListener().onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN);
            assertTrue("Stacked transient interruptions retain the original play intent",player.isPlaying());
            assertFalse(app.recitationPaused);
        }finally{host.destroy();}
    }

    @Test @Config(application=QuranApp.class)
    public void notificationPauseActionStillTogglesPlayback() throws Exception {
        QuranApp app=readyApplication();
        ServiceController<RecitationService> host=Robolectric.buildService(RecitationService.class).create();
        try{
            RecitationService service=host.get();MediaPlayer player=playingRecitation(service,app);
            service.onStartCommand(new Intent(service,RecitationService.class).setAction(RecitationService.PAUSE),0,1);pump();
            assertTrue(app.recitationPaused);assertFalse(player.isPlaying());
            service.onStartCommand(new Intent(service,RecitationService.class).setAction(RecitationService.PAUSE),0,2);pump();
            assertFalse(app.recitationPaused);assertTrue(player.isPlaying());
        }finally{host.destroy();}
    }

    @Test @Config(application=QuranApp.class)
    public void headsetDisconnectCancelsAQueuedRecitationStartAsWellAsCurrentAudio() throws Exception {
        QuranApp app=readyApplication();
        ServiceController<RecitationService> host=Robolectric.buildService(RecitationService.class).create();
        try{
            RecitationService service=host.get();MediaPlayer player=playingRecitation(service,app);
            BroadcastReceiver noisy=(BroadcastReceiver)field(service,"noisy");
            noisy.onReceive(service,new Intent(AudioManager.ACTION_AUDIO_BECOMING_NOISY));pump();
            assertTrue(app.recitationPaused);assertFalse(player.isPlaying());
            assertSame("Disconnecting the current route preserves the paused player's position",player,field(service,"player"));
        }finally{host.destroy();}

        // Hold the initialization boundary explicitly. An initialized service now handles
        // commands inline; only actual pending app readiness should queue this Play.
        Field readiness=QuranApp.class.getDeclaredField("ready");readiness.setAccessible(true);
        CountDownLatch initialized=(CountDownLatch)readiness.get(app),pending=new CountDownLatch(1);
        readiness.set(app,pending);ServiceController<RecitationService> cold=Robolectric.buildService(RecitationService.class).create();
        try{
            RecitationService service=cold.get();service.onStartCommand(new Intent(service,RecitationService.class).setAction(RecitationService.PLAY)
                .putExtra("surah",1).putExtra("ayah",1),0,1);
            assertFalse("Play waits while initialization is pending",app.recitationActive);assertNull(field(service,"pending"));
            BroadcastReceiver noisy=(BroadcastReceiver)field(service,"noisy");noisy.onReceive(service,new Intent(AudioManager.ACTION_AUDIO_BECOMING_NOISY));
            pending.countDown();app.io.submit(()->{}).get(20,TimeUnit.SECONDS);pump();
            assertTrue(app.recitationPaused);assertNull("The queued Play cannot open a decoder after route loss",field(service,"player"));
            assertNull("The revoked queued Play cannot start a fetch",field(service,"pending"));
        }finally{pending.countDown();readiness.set(app,initialized);cold.destroy();}
    }

    @Test @Config(application=QuranApp.class)
    public void decoderStartFailureCannotCrashThePreparedCallbackOrKeepAudioFocus() throws Exception {
        QuranApp app=readyApplication();
        ServiceController<RecitationService> host=Robolectric.buildService(RecitationService.class).create();
        try{
            RecitationService service=host.get();MediaPlayer player=preparingRecitation(service,app);
            InspectMediaPlayer.rejectStart=true;
            // Preparation finishes asynchronously, outside the setup try/catch in play().
            Shadows.shadowOf(player).invokePreparedListener();
            assertEquals("A decoder failure must release native resources immediately",ShadowMediaPlayer.State.END,Shadows.shadowOf(player).getState());
            assertNull(field(service,"player"));
            assertTrue("The failed foreground service terminates",Shadows.shadowOf(service).isStoppedBySelf());
            assertSame(field(service,"focus"),audio().getLastAbandonedAudioFocusRequest());
        }finally{host.destroy();}
    }

    @Test @Config(application=QuranApp.class)
    public void repeatedMediaPlayMustWaitForTheAcceptedDecoder() throws Exception {
        QuranApp app=readyApplication();
        ServiceController<RecitationService> host=Robolectric.buildService(RecitationService.class).create();
        try{
            RecitationService service=host.get();
            MediaPlayer waiting=preparingRecitation(service,app);
            android.media.session.MediaSession.Callback commands=(android.media.session.MediaSession.Callback)
                    field(field(field(service,"session"),"mCallback"),"mCallback");
            commands.onPlay();pump();
            assertTrue("Only onPrepared can announce playback",app.recitationBuffering);
            assertSame("Duplicate Play must not replace the pending decoder",waiting,field(service,"player"));
            Shadows.shadowOf(waiting).invokePreparedListener();pump();
            assertTrue(waiting.isPlaying());assertFalse(app.recitationBuffering);
            commands.onStop();pump();
            assertFalse("Stop clears the displayed location before onDestroy",app.recitationActive);
            assertEquals("",app.recitationLabel);
            commands.onPlay();commands.onPause();commands.onSkipToNext();pump();
            assertFalse("A stale media callback cannot resurrect a stopped clip",app.recitationActive);
            assertNull(field(service,"pending"));assertEquals("",app.recitationLabel);
        }finally{host.destroy();}
    }

    @Test @Config(application=QuranApp.class)
    public void unaddressedTransportCannotStartAtTheDefaultAyahOnAColdService() throws Exception {
        QuranApp app=readyApplication();
        ServiceController<RecitationService> host=Robolectric.buildService(RecitationService.class).create();
        try{
            RecitationService service=host.get();
            service.onStartCommand(new Intent(service,RecitationService.class).setAction(RecitationService.NEXT),0,1);
            pump();
            assertFalse(app.recitationActive);assertNull(field(service,"pending"));
            assertTrue(Shadows.shadowOf(service).isStoppedBySelf());
        }finally{host.destroy();}
    }

    @Test @Config(application=QuranApp.class)
    public void explicitStopReleasesThePreparingPlayerBeforeServiceDestruction() throws Exception {
        QuranApp app=readyApplication();
        ServiceController<RecitationService> host=Robolectric.buildService(RecitationService.class).create();
        try{
            RecitationService service=host.get();MediaPlayer player=preparingRecitation(service,app);
            MediaPlayer.OnPreparedListener prepared=Shadows.shadowOf(player).getOnPreparedListener();assertNotNull(prepared);
            service.onStartCommand(new Intent(service,RecitationService.class).setAction(RecitationService.STOP),0,1);
            assertEquals("Stop is effective before Android dispatches onDestroy",ShadowMediaPlayer.State.END,Shadows.shadowOf(player).getState());
            assertNull(field(service,"player"));
            // Deliver the callback captured before Stop without asking the platform shadow
            // to artificially move the already released decoder back into PREPARED state.
            prepared.onPrepared(player);pump();
            assertEquals("A queued prepared callback cannot restart stopped audio",ShadowMediaPlayer.State.END,Shadows.shadowOf(player).getState());
            assertSame(field(service,"focus"),audio().getLastAbandonedAudioFocusRequest());
            assertTrue(Shadows.shadowOf(service).isStoppedBySelf());
        }finally{host.destroy();}
    }

    @Test @Config(application=QuranApp.class)
    public void oldCompletionCannotCancelANewerAcceptedPlay() throws Exception {
        assertOldDecoderCannotCancelAcceptedPlay(false);
    }

    @Test @Config(application=QuranApp.class)
    public void oldErrorCannotCancelANewerAcceptedPlay() throws Exception {
        assertOldDecoderCannotCancelAcceptedPlay(true);
    }

    private static void assertOldDecoderCannotCancelAcceptedPlay(boolean error)throws Exception{
        QuranApp app=readyApplication();
        ServiceController<RecitationService> host=Robolectric.buildService(RecitationService.class).create();
        try{
            RecitationService service=host.get();MediaPlayer old=playingRecitation(service,app);
            MediaPlayer.OnCompletionListener completion=Shadows.shadowOf(old).getOnCompletionListener();assertNotNull(completion);
            MediaPlayer.OnErrorListener failure=((InspectMediaPlayer)Shadows.shadowOf(old)).registeredErrorListener;assertNotNull(failure);
            RecitationService.command(app,RecitationService.PLAY,1,1);
            Intent play=Shadows.shadowOf(app).getNextStartedService();assertNotNull(play);
            service.onStartCommand(play,0,1);
            // The command has reached the service on the main thread. Deliver an older
            // decoder event before pumping any remaining readiness work; no Intent is reordered.
            if(error)assertTrue(failure.onError(old,MediaPlayer.MEDIA_ERROR_UNKNOWN,0));else completion.onCompletion(old);
            pump();app.recitationWorker.submit(()->{}).get(20,TimeUnit.SECONDS);pump();
            MediaPlayer current=(MediaPlayer)field(service,"player");
            assertNotNull("An old decoder "+(error?"error":"completion")+" cannot discard an already accepted newer Play",current);
            assertNotSame("The accepted request obtains its own decoder",old,current);
            assertFalse("The old decoder cannot stop the service now owned by the new request",Shadows.shadowOf(service).isStoppedBySelf());
            Shadows.shadowOf(current).invokePreparedListener();assertTrue(current.isPlaying());
        }finally{host.destroy();}
    }

    @Test public void allUrduRangesAreContiguousAndBounded()throws Exception{
        UrduAudio library=new UrduAudio(context.getAssets(),context.getFilesDir());
        int count=0;
        for(int s=1;s<=114;s++){
            UrduAudio.Track track=library.track(s);
            assertTrue(track.url.endsWith("/"+s+".m4a"));
            int[] cues=(int[])field(track,"ms");
            assertEquals(s==1||s==9,track.start(1)==0);
            for(int a=1;a<=track.count;a++){
                count++;
                assertEquals(a,track.ayahAt(a,0));
                for(int first=1;first<=a;first++){
                    int elapsed=cues[a]-cues[first-1];
                    assertEquals(a,track.ayahAt(first,elapsed-1));
                    assertEquals(Math.min(a+1,track.count),track.ayahAt(first,elapsed));
                }
                assertTrue(track.length(a,false)>0);
                assertEquals(track.bytes,track.start(a)+track.length(a,true));
                assertEquals(a==track.count?track.bytes:track.start(a+1),track.start(a)+track.length(a,false));
            }
        }
        assertEquals(6236,count);
        assertEquals(0,library.track(1).start(1));assertEquals(0,library.track(9).start(1));
        assertTrue(library.track(67).start(1)>0);
        assertEquals(30,library.track(67).count);
    }

    @Test public void everyVoiceUsesTheCanonicalGlobalNumberAcrossSurahs()throws Exception{
        String[] voices={"ar.alafasy","ar.husary","ar.minshawi"};
        assertArrayEquals(voices,RecitationDownloads.IDS);
        int ordinal=0;
        for(int s=1;s<=114;s++){
            int count=com.aaris.quran.core.QuranReference.ayahCount(s);
            for(int n=1;n<=count;n++){
                com.aaris.quran.core.Ayah record=new com.aaris.quran.core.Ayah(s,n,"","",ordinal++);
                for(String voice:voices)assertEquals("https://cdn.islamic.network/quran/audio/128/"+voice+"/"+ordinal+".mp3",
                        RecitationDownloads.recitationUrl(voice,record));
            }
        }
        assertEquals(6236,ordinal);
    }

    @Test public void repeatCountsPairsAndNeverSkipsTheLastTranslation(){
        ListeningMode both=ListeningMode.BOTH;
        for(int n:new int[]{1,3,5}){
            for(int i=0;i<n;i++){
                assertEquals(ListeningMode.After.TRANSLATE,both.completed(ListeningMode.Phase.ARABIC,i,n,true,true));
                assertEquals(i+1==n?ListeningMode.After.STOP:ListeningMode.After.REPEAT,
                    both.completed(ListeningMode.Phase.TRANSLATION,i,n,true,true));
            }
        }
        assertEquals(ListeningMode.After.ADVANCE,both.completed(ListeningMode.Phase.TRANSLATION,0,1,true,false));
        assertEquals(ListeningMode.After.STOP,both.completed(ListeningMode.Phase.TRANSLATION,0,1,false,false));
        assertFalse(both.uninterrupted(1,true));assertFalse(ListeningMode.TRANSLATION.uninterrupted(3,true));
        assertEquals(ListeningMode.ARABIC,ListeningMode.from("unknown"));
    }

    @Test @Config(application=QuranApp.class)
    public void bothUsesSameAyahThenUrduOnlyFollowsOneContinuousStream()throws Exception{
        // Optional real recording fixture is external so the app and tests never embed audio.
        String filename=System.getProperty("aaris.urduFatiha","");
        org.junit.Assume.assumeTrue("Supply aaris.urduFatiha for the integration run",!filename.isEmpty());
        QuranApp app=readyApplication();
        byte[] source=Files.readAllBytes(Path.of(filename));
        List<String> requests=new ArrayList<>();
        app.recitationDownloads=new RecitationDownloads(app,url->{
            requests.add(url.toString());
            return new java.net.HttpURLConnection(url){
                public void connect(){}
                public void disconnect(){}
                public boolean usingProxy(){return false;}
                public int getResponseCode(){return 200;}
                public long getContentLengthLong(){return source.length;}
                public java.io.InputStream getInputStream(){return new java.io.ByteArrayInputStream(source);}
            };
        });
        ServiceController<RecitationService> host=Robolectric.buildService(RecitationService.class).create();
        try{
            RecitationService service=host.get();
            android.content.SharedPreferences prefs=app.getSharedPreferences("recitation",0);
            prefs.edit().putString("listeningMode","BOTH").commit();
            MediaPlayer arabic=playingRecitation(service,app);
            assertFalse(app.recitationTranslation);
            app.recitationWorker.submit(()->{}).get(10,java.util.concurrent.TimeUnit.SECONDS);
            assertEquals("Start caching during Arabic",1,requests.size());
            prefs.edit().putBoolean("continuous",true).commit();
            File second=new File(app.getFilesDir(),"recitations-v2-coordinate/ar.alafasy/1/2.mp3");
            Files.write(second.toPath(),new byte[1024]);
            Files.writeString(new File(second.getParentFile(),"2.sha256").toPath(),ContentStore.hash(second));
            Shadows.shadowOf(arabic).invokeCompletionListener();
            MediaPlayer urdu=awaitPrepared(service,app);
            assertTrue(app.recitationTranslation);assertEquals(1,app.recitationAyah);
            assertEquals(1,requests.size());assertTrue(requests.get(0).endsWith("/1.m4a"));
            UrduAudio.Track track=app.recitationDownloads.obtainUrdu(1);
            assertEquals(track.length(1,false),((InspectMediaPlayer)Shadows.shadowOf(urdu)).sourceLength);
            Shadows.shadowOf(urdu).invokeCompletionListener();
            awaitPrepared(service,app);assertFalse(app.recitationTranslation);assertEquals(2,app.recitationAyah);
            prefs.edit().putString("listeningMode","TRANSLATION").commit();
            service.onStartCommand(new Intent(service,RecitationService.class).setAction(RecitationService.PLAY)
                    .putExtra("surah",1).putExtra("ayah",2),0,2);
            MediaPlayer stream=awaitPrepared(service,app);
            InspectMediaPlayer shadow=(InspectMediaPlayer)Shadows.shadowOf(stream);
            assertEquals(track.start(2),shadow.sourceStart);assertEquals(track.length(2,true),shadow.sourceLength);
            shadow.setCurrentPosition(7000);
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(110));
            assertEquals(3,app.recitationAyah);assertTrue(app.recitationTranslation);
            assertSame(stream,field(service,"player"));assertEquals("One cached Surah",1,requests.size());
            pauseOnly(service,3);assertTrue(app.recitationPaused);
            Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(350));
            assertEquals(3,app.recitationAyah);
            prefs.edit().putString("reciter","ar.husary").commit();
            service.onStartCommand(new Intent(service,RecitationService.class).setAction(RecitationService.PAUSE),0,4);
            assertSame("Changing the Arabic voice cannot restart Urdu",stream,field(service,"player"));
            assertTrue(stream.isPlaying());
            pump();
            shadow.setCurrentPosition(10000);
            // MainActivity invalidates queued playback before arming the microphone.
            // The decoder has crossed into 1:4 since the last position tick.
            app.cancelPendingRecitationPlayback();
            pauseOnly(service,5);
            assertEquals("Mic pause between display ticks",4,app.recitationAyah);
            assertTrue(app.recitationPaused);
            assertFalse(stream.isPlaying());
            assertTrue(app.recitationLabel.endsWith("1:4"));
            assertEquals(10000,stream.getCurrentPosition());
            service.onStartCommand(new Intent(service,RecitationService.class).setAction(RecitationService.PAUSE),0,6);
            pump();
            shadow.setCurrentPosition(12000);
            service.onStartCommand(new Intent(service,RecitationService.class).setAction(RecitationService.NEXT),0,7);
            MediaPlayer skipped=awaitPrepared(service,app);
            assertEquals("Skip from the audible ayah",6,app.recitationAyah);
            assertEquals(track.start(6),((InspectMediaPlayer)Shadows.shadowOf(skipped)).sourceStart);
            // Change repeat between the 1:7 cue and the next display tick. The old UI
            // address is still 1:6, but only the last ayah should be repeated.
            ((InspectMediaPlayer)Shadows.shadowOf(skipped)).setCurrentPosition(2300);
            prefs.edit().putInt("repeat",3).commit();
            Intent restart=new Intent(service,RecitationService.class).setAction(RecitationService.RESTART_CURRENT)
                    .putExtra("surah",1).putExtra("ayah",6);
            service.onStartCommand(restart,0,8);
            MediaPlayer last=awaitPrepared(service,app);
            assertEquals(7,app.recitationAyah);
            assertEquals(track.start(7),((InspectMediaPlayer)Shadows.shadowOf(last)).sourceStart);
            pauseOnly(service,9);
            service.onStartCommand(restart,0,10);pump();
            assertTrue(app.recitationPaused);assertSame(last,field(service,"player"));
            assertEquals(1,requests.size());
        }finally{host.destroy();}
    }

    @Test @Config(application=QuranApp.class)
    public void arabicOnlyUsesSelectedVoiceAndAddressWithoutTranslation()throws Exception{
        QuranApp app=readyApplication();
        app.recitationDownloads=new RecitationDownloads(app,url->{throw new AssertionError("Unexpected fetch "+url);});
        ServiceController<RecitationService> host=Robolectric.buildService(RecitationService.class).create();
        try{
            RecitationService service=host.get();
            for(int i=0;i<RecitationDownloads.IDS.length;i++){
                String voice=RecitationDownloads.IDS[i];
                File folder=new File(app.getFilesDir(),"recitations-v2-coordinate/"+voice+"/2");
                assertTrue(folder.isDirectory()||folder.mkdirs());
                File clip=new File(folder,"255.mp3");Files.write(clip.toPath(),new byte[1024+i]);
                Files.writeString(new File(folder,"255.sha256").toPath(),ContentStore.hash(clip));
                app.getSharedPreferences("recitation",0).edit().putString("reciter",voice)
                        .putString("listeningMode","ARABIC").putBoolean("continuous",false).commit();
                service.onStartCommand(new Intent(service,RecitationService.class).setAction(RecitationService.PLAY)
                        .putExtra("surah",2).putExtra("ayah",255),0,i+1);
                MediaPlayer player=awaitPrepared(service,app);
                assertEquals(clip.getAbsolutePath(),((InspectMediaPlayer)Shadows.shadowOf(player)).sourcePath);
                assertEquals(2,app.recitationSurah);assertEquals(255,app.recitationAyah);
                assertTrue(app.recitationLabel.contains(RecitationDownloads.NAMES[i]));
                assertFalse(app.recitationTranslation);
                Shadows.shadowOf(player).invokeCompletionListener();pump();
                assertFalse(app.recitationActive);
            }
        }finally{host.destroy();}
    }
    @Test @Config(application=QuranApp.class)
    public void onlyTheReviewedAlafasyFileSkipsTheRepeatedPreviousAyah()throws Exception{
        QuranApp app=readyApplication();
        com.aaris.quran.core.Ayah target=app.content.ayah("Q:37:152");
        File folder=new File(app.getFilesDir(),"recitations-v2-coordinate/ar.alafasy/37");
        assertTrue(folder.isDirectory()||folder.mkdirs());
        File clip=new File(folder,"152.mp3");
        Files.write(clip.toPath(),new byte[317776]);
        assertEquals("A changed recording must never inherit this cut",0,RecitationDownloads.recitationStart("ar.alafasy",target,clip));
        String filename=System.getProperty("aaris.alafasy3940","");
        if(filename.isEmpty())return;
        Files.write(clip.toPath(),Files.readAllBytes(Path.of(filename)));
        Files.writeString(new File(folder,"152.sha256").toPath(),ContentStore.hash(clip));
        assertEquals(0,RecitationDownloads.recitationStart("ar.husary",target,clip));
        assertEquals(0,RecitationDownloads.recitationStart("ar.alafasy",app.content.ayah("Q:37:151"),clip));
        app.getSharedPreferences("recitation",0).edit().putString("reciter","ar.alafasy")
                .putString("listeningMode","ARABIC").putBoolean("continuous",false).commit();
        ServiceController<RecitationService> host=Robolectric.buildService(RecitationService.class).create();
        try{
            RecitationService service=host.get();
            service.onStartCommand(new Intent(service,RecitationService.class).setAction(RecitationService.PLAY)
                    .putExtra("surah",37).putExtra("ayah",152),0,1);
            InspectMediaPlayer player=(InspectMediaPlayer)Shadows.shadowOf(awaitPrepared(service,app));
            assertEquals(209396L,player.sourceStart);
            assertEquals(clip.length(),player.sourceStart+player.sourceLength);
            assertFalse(app.recitationTranslation);
        }finally{host.destroy();}
    }

    @Test public void reviewedCutsStayBoundToTheOriginalRecording()throws Exception{
        RecitationClips cuts=new RecitationClips(context);
        File changed=new File(context.getCacheDir(),"changed.mp3");
        // Same size as the reviewed 7:118 source. A length check alone is insufficient.
        Files.write(changed.toPath(),new byte[100439]);
        com.aaris.quran.core.Ayah middle=new com.aaris.quran.core.Ayah(7,118,"","",1071);
        RecitationClips.Previous unexpected=()->{throw new AssertionError("Unexpected adjacent download");};
        for(String voice:RecitationDownloads.IDS)
            assertSame(changed,cuts.playback(voice,middle,changed,unexpected));
    }

    @Test @Config(application=QuranApp.class)
    public void reviewedMp3sUseTheOriginalPredecessorEvenForConsecutiveCuts()throws Exception{
        String directory=System.getProperty("aaris.recitationDirectory","");
        org.junit.Assume.assumeTrue("Supply the external recitation fixtures",!directory.isEmpty());
        QuranApp app=readyApplication();
        RecitationClips cuts=new RecitationClips(app);
        org.json.JSONObject catalog;
        try(java.io.InputStream in=app.getAssets().open("recitation-clips.json")){
            catalog=new org.json.JSONObject(new String(in.readAllBytes(),StandardCharsets.UTF_8));
        }
        int joins=0;
        for(java.util.Iterator<String> it=catalog.keys();it.hasNext();){
            String key=it.next();
            String[] parts=key.split(":");
            String voice=parts[0];
            com.aaris.quran.core.Ayah ayah=app.content.ayah("Q:"+parts[1]+":"+parts[2]);
            int number=com.aaris.quran.core.RecitationAddress.globalNumber(ayah);
            Path folder=Path.of(directory,voice.substring(3));
            File source=folder.resolve(number+".mp3").toFile();
            org.json.JSONObject entry=catalog.getJSONObject(key);
            assertEquals(key,entry.getString("sourceSha256"),ContentStore.hash(source));
            boolean prefix=entry.has("prefixEnd");
            AtomicBoolean requested=new AtomicBoolean();
            File clip=cuts.playback(voice,ayah,source,()->{
                assertTrue("No prefix across Surahs",ayah.number>1);
                requested.set(true);
                return folder.resolve((number-1)+".mp3").toFile();
            });
            assertEquals(key,prefix,requested.get());
            if(prefix)joins++;
            assertEquals(key,entry.getString("clipSha256"),ContentStore.hash(clip));
            assertEquals("Source remains untouched",entry.getString("sourceSha256"),ContentStore.hash(source));
            assertEquals(clip,cuts.playback(voice,ayah,source,()->{throw new AssertionError("Cache miss");}));
        }
        assertEquals(53,joins);

        // Direct entry on 7:118 needs both a restored opening and a shortened ending.
        // Start with just the raw files, as after a bulk download or a cache eviction.
        String voice="ar.minshawi";
        com.aaris.quran.core.Ayah middle=app.content.ayah("Q:7:118");
        File original=Path.of(directory,"minshawi","1072.mp3").toFile();
        File cached=cuts.playback(voice,middle,original,()->{throw new AssertionError("Cache miss");});
        Files.write(cached.toPath(),new byte[(int)cached.length()]);
        // A corrupt cached clip must not play. An adjacent file for the wrong
        // ayah cannot be used to rebuild it, even if it decodes as an MP3.
        assertThrows(IOException.class,()->cuts.playback(voice,middle,original,()->original));
        File repaired=cuts.playback(voice,middle,original,()->
                Path.of(directory,"minshawi","1071.mp3").toFile());
        assertEquals(catalog.getJSONObject(voice+":7:118").getString("clipSha256"),ContentStore.hash(repaired));
        File folder=new File(app.getFilesDir(),"recitations-v2-coordinate/"+voice+"/7");
        assertTrue(folder.isDirectory()||folder.mkdirs());
        for(int n=117;n<=119;n++){
            File file=new File(folder,n+".mp3");
            Files.copy(Path.of(directory,"minshawi",(954+n)+".mp3"),file.toPath());
            Files.writeString(new File(folder,n+".sha256").toPath(),ContentStore.hash(file));
            String digest=catalog.getJSONObject(voice+":7:"+n).getString("clipSha256");
            Files.deleteIfExists(new File(app.getCacheDir(),"recitation-clips/"+digest+".mp3").toPath());
        }
        app.recitationDownloads=new RecitationDownloads(app,url->{throw new AssertionError("Unexpected network");});
        app.getSharedPreferences("recitation",0).edit().putString("reciter",voice)
                .putString("listeningMode","ARABIC").putBoolean("continuous",true).commit();
        ServiceController<RecitationService> host=Robolectric.buildService(RecitationService.class).create();
        try{
            RecitationService service=host.get();
            service.onStartCommand(new Intent(service,RecitationService.class).setAction(RecitationService.PLAY)
                    .putExtra("surah",7).putExtra("ayah",118),0,1);
            for(int n=118;n<=119;n++){
                MediaPlayer player=awaitPrepared(service,app);
                File actual=new File(((InspectMediaPlayer)Shadows.shadowOf(player)).sourcePath);
                assertEquals(catalog.getJSONObject(voice+":7:"+n).getString("clipSha256"),ContentStore.hash(actual));
                assertEquals(7,app.recitationSurah);assertEquals(n,app.recitationAyah);
                if(n==118)Shadows.shadowOf(player).invokeCompletionListener();
            }
        }finally{host.destroy();}
    }

    private static MediaPlayer awaitPrepared(RecitationService service,QuranApp app)throws Exception{
        pump();app.recitationWorker.submit(()->{}).get(20,TimeUnit.SECONDS);pump();
        MediaPlayer player=(MediaPlayer)field(service,"player");assertNotNull(player);
        Shadows.shadowOf(player).invokePreparedListener();pump();assertTrue(player.isPlaying());
        return player;
    }

    private static MediaPlayer playingRecitation(RecitationService service,QuranApp app)throws Exception{
        MediaPlayer player=preparingRecitation(service,app);
        Shadows.shadowOf(player).invokePreparedListener();assertTrue(player.isPlaying());return player;
    }
    private static MediaPlayer preparingRecitation(RecitationService service,QuranApp app)throws Exception{
        app.getSharedPreferences("recitation",0).edit().putString("reciter",RecitationDownloads.IDS[0])
            .putInt("repeat",1).putBoolean("continuous",false).commit();
        File folder=new File(app.getFilesDir(),"recitations-v2-coordinate/"+RecitationDownloads.IDS[0]+"/1");
        assertTrue(folder.isDirectory()||folder.mkdirs());
        File audio=new File(folder,"1.mp3");Files.write(audio.toPath(),new byte[1024]);
        Files.writeString(new File(folder,"1.sha256").toPath(),ContentStore.hash(audio),StandardCharsets.UTF_8);
        service.onStartCommand(new Intent(service,RecitationService.class).setAction(RecitationService.PLAY)
            .putExtra("surah",1).putExtra("ayah",1),0,0);pump();
        app.recitationWorker.submit(()->{}).get(20,TimeUnit.SECONDS);pump();
        MediaPlayer player=(MediaPlayer)field(service,"player");assertNotNull("Verified local fixture was opened without network",player);
        return player;
    }
    private static void pauseOnly(RecitationService service,int startId){
        service.onStartCommand(new Intent(service,RecitationService.class).setAction(RecitationService.PAUSE_ONLY),0,startId);pump();
    }
    private static QuranApp readyApplication()throws Exception{
        QuranApp app=(QuranApp)RuntimeEnvironment.getApplication();AtomicBoolean ready=new AtomicBoolean();app.ready(()->ready.set(true));
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(90);
        while(!ready.get()&&System.nanoTime()<deadline){pump();Thread.sleep(10);}
        assertTrue("Actual Quran content opened",ready.get());assertNull(app.loadError);return app;
    }
    private ShadowAudioManager audio(){return Shadows.shadowOf(context.getSystemService(AudioManager.class));}
    private static void pump(){Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ZERO);}
    private static Object field(Object object,String name)throws Exception{Field f=object.getClass().getDeclaredField(name);f.setAccessible(true);return f.get(object);}

    private static ContentStore.Word word(int position){
        try(MatrixCursor cursor=new MatrixCursor(new String[]{"id","ayah","position","start","end","arabic","surface","en","hi","ur","transliteration","source","state"})){
            cursor.addRow(new Object[]{"W:1:1:"+position,"Q:1:1",position,0,7,"fixture","fixture","fixture","fixture","fixture","fixture","test","SOURCE_ALIGNED"});
            assertTrue(cursor.moveToFirst());return new ContentStore.Word(cursor);
        }
    }
    @SuppressWarnings("unchecked")
    private static void installSyntheticClips(QuranAudioStore store)throws Exception{
        // The tiny source fixtures test file ownership, never recording correctness. Production
        // source/catalog files are unchanged; only this test's temporary in-memory catalog differs.
        byte[] index="1\t1\t0\t64\n1\t2\t64\t64\n".getBytes(StandardCharsets.US_ASCII);
        File staged=new File(store.root(),"fixture.aqp");
        try(DataOutputStream out=new DataOutputStream(new FileOutputStream(staged))){
            out.write("AARISQW1\n".getBytes(StandardCharsets.US_ASCII));out.writeInt(index.length);out.write(index);
            for(int i=0;i<2;i++){out.write("OggS".getBytes(StandardCharsets.US_ASCII));out.write(new byte[60]);}
        }
        Map<Integer,QuranAudioStore.PackMeta> catalog=(Map<Integer,QuranAudioStore.PackMeta>)field(store,"catalog");
        catalog.put(1,new QuranAudioStore.PackMeta(1,2,staged.length(),ContentStore.hash(staged),"https://fixture.invalid/001.aqp"));
        store.installDownloaded(1,staged);
    }

    @Implements(MediaPlayer.class)
    public static class InspectMediaPlayer extends ShadowMediaPlayer {
        static boolean rejectSource,rejectStart;
        FileDescriptor descriptor;
        String sourcePath;
        @Implementation @Override protected void setDataSource(String path)throws IOException{
            sourcePath=path;super.setDataSource(path);
        }
        long sourceStart,sourceLength;
        MediaPlayer.OnErrorListener registeredErrorListener;
        @Implementation @Override protected void setOnErrorListener(MediaPlayer.OnErrorListener listener){
            registeredErrorListener=listener;super.setOnErrorListener(listener);
        }
        @Implementation @Override protected void setDataSource(FileDescriptor fd,long offset,long length)throws IOException{
            descriptor=fd;sourceStart=offset;sourceLength=length;
            if(rejectSource)throw new IOException("Injected decoder source failure");
            super.setDataSource(fd,offset,length);
        }
        @Implementation @Override protected void start(){
            if(rejectStart)throw new IllegalStateException("Injected decoder start failure");
            super.start();
        }
    }
}

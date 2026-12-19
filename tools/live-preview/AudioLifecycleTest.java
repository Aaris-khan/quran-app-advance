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
            pauseOnly(service,5);
            assertEquals("Pause between display ticks",4,app.recitationAyah);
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
    public void reviewedJoinsPreserveOtherRecordingsAndPlayTheExactFrames()throws Exception{
        QuranApp app=readyApplication();
        app.recitationDownloads=new RecitationDownloads(app,url->{throw new AssertionError("Unexpected fetch "+url);});
        File probe=new File(app.getFilesDir(),"replacement.mp3");
        Files.write(probe.toPath(),new byte[100439]);
        com.aaris.quran.core.Ayah target=app.content.ayah("Q:7:118");
        assertSame(probe,ReviewedRecitation.playback(probe,app.recitationDownloads,app.content,"ar.minshawi",target));
        String dir=System.getProperty("aaris.joinFixtures","");
        if(dir.isEmpty())return;
        // Voice, Surah, local and CDN ayah numbers, SHA-256 of the independently reviewed output.
        String[][] fixtures={
            {"husary", "2", "232", "239", "ddc40c2ec2fcceccc92c7f5e3932a52b8f7dac01d6b79f4d49b67222a8feb100"},
            {"husary", "2", "233", "240", "f31ec567fe90276d0cbc3e7fdc3aa64d8e50d245257cc1dfc8a374ca3d0612d2"},
            {"husary", "4", "23", "516", "8bed146ef5ba517bff5e6da74349f9b6caa2c4b7c7314d9ba8f9ee8a9c964ae2"},
            {"husary", "4", "24", "517", "3ef7d39b77d19619e0b8c7a6d6016d44d206351a9e68a81a50ba2d2b9ffda39a"},
            {"husary", "4", "67", "560", "7a2b3b8a47c9b9c34109296a9e2a19a8e0a80bb462d9933837c4507949fcb334"},
            {"husary", "4", "68", "561", "c335d51509b4d5188a8188a2bd41a92060acc0f1c9340d06b3e6fcaa33936485"},
            {"husary", "4", "156", "649", "232efc8c3dd0ed746ea40deab69f31e5c0583dd78c6c350176453f985d4e5e97"},
            {"husary", "4", "157", "650", "ae3e0eb9c21b24d46a60fe9d0144fa3157199493b7bac10954a65ba41e4db93e"},
            {"husary", "4", "162", "655", "e076fca8bfc60529b87667f01860d62581d5fee445128e97fdb24d83de8580ff"},
            {"husary", "4", "163", "656", "22bfd4aedb2a3d482207889d3316d0775c764ed47744ece595b261ac7b41e8c6"},
            {"husary", "7", "8", "962", "a851c59c0c46fe28ccf27c82a03cd940af6244461e42408484bf5cc4d0f775b3"},
            {"husary", "7", "9", "963", "14db28bf56056eacbbeb0b070dab058f722eef7bb5e8e9fedddb308e5daacc8c"},
            {"husary", "7", "194", "1148", "83ef1978f61ec0b5a4df10061441af66c1f9aad184e6339706f4037613c40a5c"},
            {"husary", "7", "195", "1149", "18b03de436e7e0bbbb6dc2052e9a1da8155cb27be572bf5295dd230fede69786"},
            {"husary", "9", "26", "1261", "881794a548ac5f88ce8b22dc09e368b29a60626d2cc2a9382f5f200d28b99fd6"},
            {"husary", "9", "27", "1262", "66109a7e15b4305b5ff623b713bf6f1cebefc64fc89d625ddbf21159b89e8e23"},
            {"minshawi", "6", "162", "951", "959c1d6459948ee8ac201934f29909d0385fb09589d542fb94ade6def4276ae4"},
            {"minshawi", "6", "163", "952", "d6b558b45b691eb92eb7997095528ec75b792f8e7b23004b6c726b4d8ca8a0aa"},
            {"minshawi", "7", "117", "1071", "a3daba8c1e33afbd1f039ff02abbf686677e54f9562e4a766ddb51d176d0b3c1"},
            {"minshawi", "7", "118", "1072", "d00c47eaf421516ccd7cc70ec1ed733c96e2dafda9ac151113be9bfb58f93bff"},
            {"minshawi", "7", "119", "1073", "70766e562784c20aba1a84ef40c2fdcc60111f5cbece7ca7a0c05ec8ee3a5964"}
        };
        checkReviewedClips(app,dir,fixtures);
    }

    @Test @Config(application=QuranApp.class)
    public void juz11To20JoinsOnlyApplyToReviewedRecordings()throws Exception{
        QuranApp app=readyApplication();
        app.recitationDownloads=new RecitationDownloads(app,url->{throw new AssertionError("Unexpected fetch "+url);});
        File probe=new File(app.getFilesDir(),"replacement.mp3");
        Files.write(probe.toPath(),new byte[1024]);
        assertSame(probe,ReviewedRecitation.playback(probe,app.recitationDownloads,app.content,
                "ar.husary",app.content.ayah("Q:10:50")));
        String dir=System.getProperty("aaris.joinFixtures11to20","");
        if(dir.isEmpty())return;
        String[][] fixtures={
            {"husary", "9", "98", "1333", "085e3692772f8acb30fb038daa0b142ea0d0a80c5fd319da22c2da0078e5f6a3"},
            {"husary", "9", "99", "1334", "150a7151970ee69ed0065472135b6569f45eecc8d6e995a74d9177488c514c72"},
            {"husary", "9", "119", "1354", "ca66011b24509f9dd15adefd2c75c370bb2bbee6131a557b77d9f6a5c9cf3ce1"},
            {"husary", "9", "120", "1355", "c3f672391d8c6e65c73ac10e12088e73f8aa51f85938582adca401d5675f42aa"},
            {"husary", "10", "49", "1413", "a43dc1f4e5f4434f96d6a76c798ba0c8d3970233e334c8923e50fe30d9dd3bc5"},
            {"husary", "10", "50", "1414", "ced17e3c47321748996d833721cd238766091963711359a54b891ec85190ebd7"},
            {"husary", "12", "73", "1669", "b4cfa0aa892138754988ecbf6d225a69690e963e5502386a9a989dfdabef85f0"},
            {"husary", "12", "74", "1670", "e2758f4564db9591347d4192e85f8ce2b3c4b170f8d28a70171a01eacda3ca47"},
            {"husary", "15", "53", "1855", "af1dfd5799dd15a2c2a41f4b8ac4775e74d3948f6f389557fd45a12500621bdf"},
            {"husary", "15", "54", "1856", "a74f0364b19ea7fc203356fe56ba87aa84cb3f63961e9e4fe33d9d663188e3a0"},
            {"husary", "15", "92", "1894", "d7f69615513677e43049dc980c00b50f44ea3feed4e90452da422c18232eaefe"},
            {"husary", "15", "93", "1895", "5ce80266a19892d1cead5c70038cb7f727eb54130266461a62420d66ef3b5eac"},
            {"husary", "16", "72", "1973", "803d12d4fb6eaa3b43b0576b23d9853bab1edceb3a0fd089dbcce964c5c4b3fa"},
            {"husary", "16", "73", "1974", "3445cce2c5ebc8b79f57f85ffee1697d59756532e8bc8a6518a17e7955812e7a"},
            {"husary", "16", "93", "1994", "aaa05aa673758484463c7645c17295256b2563a5508ea6d41b4ad901d724292c"},
            {"husary", "16", "94", "1995", "04ded1c42829e3bf9ca6fe4855484198ad3e5ae2e97821d4e2f05256b3c93fac"},
            {"husary", "16", "106", "2007", "a72e7e1c6538a7a70c1f9ff9bdfe6e7a7574da0f3bb0ed1054da1f32492a83ae"},
            {"husary", "16", "107", "2008", "b16ee6c0fde8d49053d358580db54b2341410f13395eb7e9886534451afd8534"},
            {"husary", "17", "57", "2086", "1de4315e9c71e45c04bb9d830a80090ce01e47c80e21cb0e4bc94703d99d2c1d"},
            {"husary", "17", "58", "2087", "b68347f7f925af81f1b86a41850a387c9e5e0f7cd7f89e00190213950c8827a6"},
            {"husary", "17", "66", "2095", "a702c712d3a624aaf730477f58b387d5c9b70bdfce28baa26f7a1ef19e3f0ae1"},
            {"husary", "17", "67", "2096", "d0ae391b7cc9020196d559378d5522f3e00190713d07dc9c101b8186d79e0991"},
            {"husary", "18", "2", "2142", "50af4a9c61000425f9d8909b7cc3ed1e91ff566821384d3b9c10ccae49b32dc3"},
            {"husary", "18", "3", "2143", "542a8160b82449a58e2b6161ccd0077e746949f062cada17c707ddee0f8ef4fe"},
            {"husary", "18", "56", "2196", "ef8d37b9736ed6eff73312b1f7e932a615a1283dbcd9ccb5fd5902813c3f8a1c"},
            {"husary", "18", "57", "2197", "ffedbe648dd2f99ddb7a84c1280d2fd3c8e1a9c27ab7f41617d246474c9e88ba"},
            {"husary", "18", "64", "2204", "bd6f4fe06ae6e741e84cb78c7cd53f65e1a5869aa4bfe820dd8fc3f7ee069537"},
            {"husary", "18", "65", "2205", "f6e5e39c8f14f8e944d78ae3e9a048dfedba7f2e1a8c7aa3ff88cc71bb32de64"},
            {"husary", "18", "87", "2227", "5edfbef07007dc4ba276f51b5514bb571723e5ab7b8b0a9c9837c40dd92889aa"},
            {"husary", "18", "88", "2228", "5e60b5e23c84ea5f863910a17db132e5f4c0f5cd2e0abc1d3658f7989f4df131"},
            {"husary", "19", "52", "2302", "23b183324e564e78814d87ec350b9edb8e10d07425cf38d89e81414e23926070"},
            {"husary", "19", "53", "2303", "0ff02a3b84c999d7218fcebe6d65d0ea69f58463c504b9172d39b60f76d2b04b"},
            {"husary", "19", "56", "2306", "4b863de9fa348516ffcdeab20df9ced8f0e6da443a82955857628cc1221f9ff4"},
            {"husary", "19", "57", "2307", "21fea03acb093c10665bffe8d3a8600a7408844427718072efd05ec1ba4b6d22"},
            {"husary", "19", "59", "2309", "a84b7e4ffc9363e6b7ede45b088f8be4ffc7ad8a9ffd317b1603f0ec98933bef"},
            {"husary", "19", "60", "2310", "357eb66c3f29bafbfe480544a2bf96c3c85533fa767817cded9e252b3577c7d8"},
            {"husary", "20", "21", "2369", "c61cfe54fbfc060fb1ffbdf7a814b81ec270cbef763cef3274765b5713d308d0"},
            {"husary", "20", "22", "2370", "0d0653e2433e1284d2c6e311e3a1066d528ec14bc0c3e2fb6fea3b60cf8f9947"},
            {"husary", "21", "8", "2491", "04165ed878121b9abec882c352b4e75864c1f47fc887abd4b43208fcfb368d9b"},
            {"husary", "22", "25", "2620", "9524ffc1158039ed386737bef30543f115269c55c6de7ebb9efab9aa96648c0e"},
            {"husary", "22", "26", "2621", "6578400feb382eaef3920abfd8959bc44ccc3fe706e02353473fda1ed4c16856"},
            {"husary", "23", "77", "2750", "4465a76fb7e0814fc7e97f3793f2b2d0a0a4b834c372098647237ec337cf4c87"},
            {"husary", "23", "78", "2751", "3c0433f4d89323ae628e4c6023396830dde1931843b72a9ba8caae86576a0795"},
            {"husary", "24", "4", "2795", "eecf8a05e78ea4a838f1d10036a6706e3cd0bf8268c94d9d8a0afd27884a8e39"},
            {"husary", "24", "5", "2796", "ba8a1ab601ece144475aaabd1e4eca886d24eda088063bf9650c8c2760e60bc7"},
            {"husary", "24", "8", "2799", "b99abf3ebd8d10e82e08d62044dc49d44027f3ec2eefdb8fbbf9c83d92580e38"},
            {"husary", "24", "9", "2800", "56b010aba3e8d7a820b0bc74b6e9e5e08d796044632ea549412ee90981c84cc9"},
            {"husary", "25", "51", "2906", "b9e278a75101bd2e340dfa181f2bf47b22aab833f6a7cd451b3d99b6a1a619f3"},
            {"husary", "25", "52", "2907", "83a1f2941ce6b2c36f1f8f8441ffa17403fadc80ba5d18d3a1802e165daff25b"},
            {"husary", "26", "91", "3023", "395bc12a7310ec5a0e7046c08d570cb47da937c14de91b5f015523ae270118e9"},
            {"husary", "26", "92", "3024", "8767b0f41a903cc8b9344fca5ec3dc7ce106cc1e874b2307a343f903d520f0f3"},
            {"husary", "26", "139", "3071", "55f97edff8172547961b3ddc6582807f8014ab68b6fc59a3caa8fa7733aa9883"},
            {"husary", "26", "140", "3072", "ef3251022a9c422786ca61c4d57a11ccbdb214c91739765fde89ed6ca83d7f61"},
            {"husary", "27", "49", "3208", "c058c9befca5cefcafe04a83b52d741333fd9a501198f1a3690efaf9bdc93584"},
            {"husary", "27", "50", "3209", "30055fca4c8bdf683b1f89b1079d1591b09697e10bc9f173a982fa3b1d90c395"},
            {"husary", "27", "58", "3217", "b3d9e23766cd0a78da6d2727a0a1c9ede76023bfc1e184127393c1c3fe19ffd8"},
            {"husary", "27", "59", "3218", "74a31bdd4452b11e8799781c8ddfa2781acb2c1d4efaf77f96c2555bd9413b96"},
            {"husary", "28", "5", "3257", "56378d9df8de2e98652a6e1b543901af56390c3ee5195b355fb49049c16da937"},
            {"husary", "28", "6", "3258", "4f6f07f4dfd83543a5138f4f8b28ddffd406d28667a084c78b22b7c5cd3f1d61"},
            {"husary", "28", "86", "3338", "1c101917ad0b97aba66353d1a7f8a9d1416064200e51f4384d9a43602aac35a5"},
            {"husary", "28", "87", "3339", "16315af8ede808d94486e8f7e8aca192722c4907d3d1826c293cd76e5042dc56"},
            {"minshawi", "10", "42", "1406", "f8351aa4e266483245852ad354d5956c5ad621eecc3c96e28a0012aa51bee225"},
            {"minshawi", "10", "43", "1407", "ba581b1d44d6d358a06ae1b66c338cebfb8ea7b7d5a59658ca7ca7fda7c69ab9"},
            {"minshawi", "11", "60", "1533", "6af62a4b88ae49893c1f1e26a63290e76cdfe9cdae5aecad2df0fa9048cdfa51"},
            {"minshawi", "11", "61", "1534", "ab552327ae1c70474866d9812c62ec2d3aaf7dde8d54212a926ef4cb0addaf32"},
            {"minshawi", "12", "57", "1653", "4e3388c65862a75f1898bbc61a9883e4eae018275bc9373dcadb11056cfe0754"},
            {"minshawi", "12", "58", "1654", "1f52c7fa03cb52bfeb983b6e4a82aa7395f951ed43fa7e8ab4e3740de8329973"},
            {"minshawi", "17", "27", "2056", "44d3da9b6e1632f3acd603f7cd3590a2bb4285bbf377bb386748745bd1a43915"},
            {"minshawi", "17", "28", "2057", "061ec4c82e986b71794baaaf28bdc3e68a1e5d5e8ef73cffcca9f24beaaa57e4"}
        };
        checkReviewedClips(app,dir,fixtures);
    }

    private void checkReviewedClips(QuranApp app,String dir,String[][] fixtures)throws Exception{
        for(String[] item:fixtures){
            File folder=new File(app.getFilesDir(),"recitations-v2-coordinate/ar."+item[0]+"/"+item[1]);
            assertTrue(folder.isDirectory()||folder.mkdirs());
            File original=new File(folder,item[2]+".mp3");
            Files.copy(Path.of(dir,item[0]+"-"+item[3]+".mp3"),original.toPath());
            Files.writeString(new File(folder,item[2]+".sha256").toPath(),ContentStore.hash(original));
        }
        ServiceController<RecitationService> host=Robolectric.buildService(RecitationService.class).create();
        try{
            RecitationService service=host.get();
            // Reverse order exercises direct taps before hearing the preceding ayah.
            for(int i=fixtures.length-1;i>=0;i--){
                String[] item=fixtures[i];
                String voice="ar."+item[0];
                int surah=Integer.parseInt(item[1]), verse=Integer.parseInt(item[2]);
                app.getSharedPreferences("recitation",0).edit().putString("reciter",voice)
                    .putString("listeningMode","ARABIC").putBoolean("continuous",false).commit();
                service.onStartCommand(new Intent(service,RecitationService.class).setAction(RecitationService.PLAY)
                    .putExtra("surah",surah).putExtra("ayah",verse),0,fixtures.length-i);
                InspectMediaPlayer player=(InspectMediaPlayer)Shadows.shadowOf(awaitPrepared(service,app));
                assertEquals(voice+" "+surah+":"+verse,item[4],ContentStore.hash(new File(player.sourcePath)));
                assertEquals(surah,app.recitationSurah);
                assertEquals(verse,app.recitationAyah);
                assertFalse(app.recitationTranslation);
                assertTrue(app.recitationDownloads.ayahReady(voice,app.content.ayah("Q:"+surah+":"+verse),
                    app.content.surah(surah).count));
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

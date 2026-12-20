package com.aaris.quran;

import static org.junit.Assert.*;

import android.app.Application;
import android.content.Context;
import android.content.Intent;
import android.content.BroadcastReceiver;
import android.content.res.AssetFileDescriptor;
import android.content.res.AssetManager;
import android.database.MatrixCursor;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.os.Looper;
import com.aaris.quran.core.QuranReference;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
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
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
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

    // A resource-only test ZIP exercises AssetManager.openFd with non-zero APK offsets.
    // The simulator does not include the generated voice assets in its default package.
    private static AssetManager voiceAssets(File apk)throws Exception{
        AssetManager assets=AssetManager.class.getConstructor().newInstance();
        int cookie=(int)AssetManager.class.getMethod("addAssetPath",String.class)
                .invoke(assets,apk.getAbsolutePath());
        assertTrue(cookie>0);
        return assets;
    }

    static void installVoices(QuranApp app)throws Exception{
        app.recitationAudio=new RecitationAudio(voiceAssets(voiceFixture(app)));
        assertTrue(app.recitationAudio.includes(ListeningMode.BOTH));
    }

    private static File voiceFixture(Context context)throws Exception{
        File apk=new File(context.getFilesDir(),"voice-test.apk");
        try(ZipOutputStream zip=new ZipOutputStream(new FileOutputStream(apk))){
            for(String name:new String[]{"alafasy","urdu","swapped"}){
                int size="urdu".equals(name)?67:53;
                byte[] data=new byte[6236*size];
                ByteArrayOutputStream raw=new ByteArrayOutputStream();
                DataOutputStream index=new DataOutputStream(raw);
                index.writeBytes("AAROP01\n");index.writeInt(6236);index.writeInt(data.length);
                int ordinal=0;
                for(int s=1;s<=114;s++)for(int a=1;a<=QuranReference.ayahCount(s);a++){
                    int slot="swapped".equals(name)&&ordinal<2?1-ordinal:ordinal;
                    index.writeInt((s<<20)|(a<<10));index.writeInt(size*slot);index.writeInt(size);
                    ordinal++;
                }
                zip.putNextEntry(new ZipEntry("assets/voice/"+name+".vix"));
                zip.write(raw.toByteArray());zip.closeEntry();
                CRC32 crc=new CRC32();crc.update(data);
                ZipEntry entry=new ZipEntry("assets/voice/"+name+".ogg");
                entry.setMethod(ZipEntry.STORED);entry.setSize(data.length);entry.setCrc(crc.getValue());
                zip.putNextEntry(entry);zip.write(data);zip.closeEntry();
            }
        }
        return apk;
    }

    @Test public void swappedButInBoundsAyahRangesAreRejected()throws Exception{
        try(AssetManager assets=voiceAssets(voiceFixture(context))){
            assertNotNull(OfflineOpus.load(assets,"alafasy",6236));
            assertNull(OfflineOpus.load(assets,"swapped",6236));
        }
    }

    @Test @Config(application=QuranApp.class)
    public void offlineArabicThenUrduBindTheSameAyahBeforeAdvancing()throws Exception{
        QuranApp app=readyApplication();
        String path=System.getProperty("aaris.opusApk");
        try(AssetManager assets=voiceAssets(path==null?voiceFixture(context):new File(path))){
            app.recitationAudio=new RecitationAudio(assets);
            assertTrue(app.recitationAudio.includes(ListeningMode.BOTH));
            app.getSharedPreferences("recitation",0).edit().putString("reciter","retired-voice")
                    .putString("listeningMode","BOTH").putBoolean("continuous",true).putInt("repeat",1).commit();
            ServiceController<RecitationService> host=Robolectric.buildService(RecitationService.class).create();
            try{
                RecitationService service=host.get();
                service.onStartCommand(new Intent(service,RecitationService.class).setAction(RecitationService.PLAY)
                        .putExtra("surah",2).putExtra("ayah",256),0,1);
                for(int verse=256;verse<=257;verse++)for(String name:new String[]{"alafasy","urdu"}){
                    MediaPlayer player=awaitPrepared(service,app);
                    assertEquals(2,app.recitationSurah);assertEquals(verse,app.recitationAyah);
                    assertEquals("urdu".equals(name),app.recitationTranslation);
                    InspectMediaPlayer bound=(InspectMediaPlayer)Shadows.shadowOf(player);
                    try(AssetFileDescriptor fd=assets.openFd("voice/"+name+".ogg");
                        DataInputStream in=new DataInputStream(assets.open("voice/"+name+".vix"))){
                        // Seven verses of Al-Fatiha precede Al-Baqarah in the file.
                        in.skipNBytes(16L+(7+verse-1)*12L);
                        assertEquals((2<<20)|(verse<<10),in.readInt());
                        assertTrue(fd.getStartOffset()>0);
                        assertEquals(fd.getStartOffset()+in.readInt(),bound.sourceStart);
                        assertEquals(in.readInt(),bound.sourceLength);
                    }
                    Shadows.shadowOf(player).invokeCompletionListener();
                }
            }finally{host.destroy();}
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
        InspectMediaPlayer bound=(InspectMediaPlayer)Shadows.shadowOf(second);
        // setDataSource duplicates the descriptor. The app closes its original immediately.
        assertFalse(bound.descriptor.valid());
        assertEquals(64,bound.sourceLength);
        assertEquals(((InspectMediaPlayer)Shadows.shadowOf(first)).sourceStart+64,bound.sourceStart);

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
            UrduAudio.Track track=library.track(s).playback();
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

    @Test public void alafasyUsesTheCanonicalGlobalNumberAcrossSurahs()throws Exception{
        String voice="ar.alafasy";
        AyahArchive archive=new AyahArchive(RuntimeEnvironment.getApplication().getAssets()::open);
        int ordinal=0;
        for(int s=1;s<=114;s++){
            int count=com.aaris.quran.core.QuranReference.ayahCount(s);
            int offset=38;
            String expected="https://github.com/sundamunda299-rok/quran-app-advance/releases/download/"
                    +"quran-ayah-128-ar-alafasy-v1/"+String.format(java.util.Locale.ROOT,"%03d.zip",s);
            assertEquals(expected,AyahArchive.url(voice,s));
            for(int n=1;n<=count;n++){
                com.aaris.quran.core.Ayah record=new com.aaris.quran.core.Ayah(s,n,"","",ordinal++);
                int global=com.aaris.quran.core.RecitationAddress.globalNumber(record);
                assertEquals(ordinal,global);
                AyahArchive.Clip clip=archive.clip(voice,global);
                assertEquals(offset,clip.offset);
                assertEquals("bytes="+(clip.offset+10)+"-"+(clip.offset+clip.length-1),clip.range(10));
                assertEquals(64,clip.sha256.length());
                offset=clip.offset+clip.length+38;
                if(n==count)assertEquals(clip.offset+clip.length+count*54+22,clip.archiveBytes);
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
        assertEquals(ListeningMode.After.TRANSLATE,both.completed(ListeningMode.Phase.ARABIC,7,ListeningMode.FOREVER,true,true));
        assertEquals(ListeningMode.After.REPEAT,both.completed(ListeningMode.Phase.TRANSLATION,7,ListeningMode.FOREVER,true,true));
        assertEquals(ListeningMode.ARABIC,ListeningMode.from("unknown"));
    }

    @Test @Config(application=QuranApp.class)
    public void speedChangesPreserveTheDecoderAndDoNotResumeAPausedClip()throws Exception{
        QuranApp app=readyApplication();
        ServiceController<RecitationService> host=Robolectric.buildService(RecitationService.class).create();
        try{
            RecitationService service=host.get();MediaPlayer player=playingRecitation(service,app);
            android.content.SharedPreferences prefs=app.getSharedPreferences("recitation",0);
            prefs.edit().putInt("speedPercent",125).apply();pump();
            assertSame(player,field(service,"player"));
            InspectMediaPlayer decoder=(InspectMediaPlayer)Shadows.shadowOf(player);
            assertEquals(1.25f,decoder.requestedSpeed,.001f);
            pauseOnly(service,2);
            prefs.edit().putInt("speedPercent",75).apply();pump();
            assertFalse(player.isPlaying());assertTrue(app.recitationPaused);
            assertEquals("Defer speed changes during pause",1.25f,decoder.requestedSpeed,.001f);
            service.onStartCommand(new Intent(service,RecitationService.class).setAction(RecitationService.PAUSE),0,3);
            assertTrue(player.isPlaying());assertEquals(.75f,decoder.requestedSpeed,.001f);
        }finally{host.destroy();}
    }

    @Test @Config(application=QuranApp.class)
    public void urduOnlyRepeatsWholeAyahAndStopsAtSurahEnd()throws Exception{
        QuranApp app=readyApplication();installVoices(app);
        app.getSharedPreferences("recitation",0).edit().putString("listeningMode","TRANSLATION")
            .putBoolean("continuous",true).putInt("repeat",3).commit();
        ServiceController<RecitationService> host=Robolectric.buildService(RecitationService.class).create();
        try{
            RecitationService service=host.get();
            service.onStartCommand(new Intent(service,RecitationService.class).setAction(RecitationService.PLAY)
                .putExtra("surah",114).putExtra("ayah",5),0,1);
            for(int a=5;a<=6;a++)for(int i=0;i<3;i++){
                MediaPlayer player=awaitPrepared(service,app);
                assertTrue(app.recitationTranslation);assertEquals(a,app.recitationAyah);
                assertEquals(67,((InspectMediaPlayer)Shadows.shadowOf(player)).sourceLength);
                Shadows.shadowOf(player).invokeCompletionListener();
            }
            assertFalse(app.recitationActive);assertNull(app.timeline);
        }finally{host.destroy();}
    }

    @Test public void reviewedUrduEndingsPreserveEveryOtherAyah()throws Exception{
        UrduAudio library=new UrduAudio(context.getAssets(),context.getFilesDir());
        for(int[] cue:new int[][]{{45,37},{51,60},{74,37},{77,50},{79,46}}){
            UrduAudio.Track source=library.track(cue[0]),fixed=source.playback();
            assertNotEquals(source.file,fixed.file);
            int verse=cue[1];
            for(int a=1;a<=source.count;a++){
                if(a<=verse)assertEquals(source.start(a),fixed.start(a));
                if(a!=verse)assertEquals(source.length(a,false),fixed.length(a,false));
            }
        }
        UrduAudio.Track fixed=library.track(74).playback();
        assertEquals(2539567L,fixed.start(38));
        int[] cues=(int[])field(fixed,"ms");
        assertEquals(155759,cues[37]);
        assertEquals(37,fixed.ayahAt(37,155758-cues[36]));
        assertEquals(38,fixed.ayahAt(37,155759-cues[36]));
    }

    @Test public void juz21To30UrduOnsetsHaveAacLeadIn()throws Exception{
        UrduAudio library=new UrduAudio(context.getAssets(),context.getFilesDir());
        for(int[] cue:new int[][]{{38,35,301256,4911527},{44,46,231131,3767918}}){
            UrduAudio.Track track=library.track(cue[0]);
            int[] times=(int[])field(track,"ms");
            assertEquals(cue[2],times[cue[1]-1]);
            assertEquals(cue[3],track.start(cue[1]));
            assertEquals(cue[3],track.start(cue[1]-1)+track.length(cue[1]-1,false));
        }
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
        installVoices(app);
        app.getSharedPreferences("recitation",0).edit().putInt("repeat",1).putBoolean("continuous",false).commit();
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
        // The platform shadow has no native playback parameters. Observe the service's calls directly.
        float requestedSpeed=1f;
        @Implementation protected void setPlaybackParams(android.media.PlaybackParams params){
            requestedSpeed=params.getSpeed();
        }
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

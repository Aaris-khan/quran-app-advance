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

    // A resource-only test ZIP exercises AssetManager.openFd with non-zero APK offsets.
    // The simulator does not include the generated voice assets in its default package.
    private static AssetManager voiceAssets(File apk)throws Exception{
        AssetManager assets=AssetManager.class.getConstructor().newInstance();
        int cookie=(int)AssetManager.class.getMethod("addAssetPath",String.class)
                .invoke(assets,apk.getAbsolutePath());
        assertTrue(cookie>0);
        return assets;
    }

    private File voiceFixture()throws Exception{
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
        try(AssetManager assets=voiceAssets(voiceFixture())){
            assertNotNull(OfflineOpus.load(assets,"alafasy",6236));
            assertNull(OfflineOpus.load(assets,"swapped",6236));
        }
    }

    @Test @Config(application=QuranApp.class)
    public void offlineArabicThenUrduBindTheSameAyahBeforeAdvancing()throws Exception{
        QuranApp app=readyApplication();
        String path=System.getProperty("aaris.opusApk");
        try(AssetManager assets=voiceAssets(path==null?voiceFixture():new File(path))){
            app.recitationDownloads=new RecitationDownloads(app,url->{throw new AssertionError("Unexpected fetch "+url);});
            app.recitationDownloads.openBundledAudio(assets);
            assertTrue(app.recitationDownloads.included("both:ar.alafasy"));
            app.getSharedPreferences("recitation",0).edit().putString("reciter","ar.alafasy")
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

    @Test public void everyVoiceUsesTheCanonicalGlobalNumberAcrossSurahs()throws Exception{
        String[] voices={"ar.alafasy","ar.husary","ar.minshawi"};
        assertArrayEquals(voices,RecitationDownloads.IDS);
        AyahArchive archive=new AyahArchive(RuntimeEnvironment.getApplication().getAssets()::open);
        int ordinal=0;
        for(int s=1;s<=114;s++){
            int count=com.aaris.quran.core.QuranReference.ayahCount(s);
            int[] offsets={38,38,38};
            for(String voice:voices){
                String expected="https://github.com/sundamunda299-rok/quran-app-advance/releases/download/"
                        +"quran-ayah-128-"+voice.replace('.', '-')+"-v1/"+String.format(java.util.Locale.ROOT,"%03d.zip",s);
                assertEquals(expected,AyahArchive.url(voice,s));
            }
            for(int n=1;n<=count;n++){
                com.aaris.quran.core.Ayah record=new com.aaris.quran.core.Ayah(s,n,"","",ordinal++);
                int global=com.aaris.quran.core.RecitationAddress.globalNumber(record);
                assertEquals(ordinal,global);
                for(int i=0;i<voices.length;i++){
                    AyahArchive.Clip clip=archive.clip(voices[i],global);
                    assertEquals(offsets[i],clip.offset);
                    assertEquals("bytes="+(clip.offset+10)+"-"+(clip.offset+clip.length-1),clip.range(10));
                    assertEquals(64,clip.sha256.length());
                    offsets[i]=clip.offset+clip.length+38;
                    if(n==count)assertEquals(clip.offset+clip.length+count*54+22,clip.archiveBytes);
                }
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
            // Mic cancels stale Play requests before its pause command reaches the service.
            app.cancelPendingRecitationPlayback();
            pauseOnly(service,5);
            assertTrue(app.recitationPaused);
            assertFalse(stream.isPlaying());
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
    public void continuousArabicFetchesOneUpcomingAyahBeforeCompletionAndReusesTheRequest()throws Exception{
        QuranApp app=readyApplication();
        byte[] bytes=DownloadLifecycleTest.reciterFixture(app,1,2);
        DownloadLifecycleTest.BlockingBytes body=new DownloadLifecycleTest.BlockingBytes(bytes,4096);
        List<String> requests=new java.util.concurrent.CopyOnWriteArrayList<>();
        app.recitationDownloads=new RecitationDownloads(app,DownloadLifecycleTest.archive(bytes),url->{
            requests.add(url.toString());
            return DownloadLifecycleTest.ayahResponse(bytes,body);
        });
        ServiceController<RecitationService> host=Robolectric.buildService(RecitationService.class).create();
        try{
            RecitationService service=host.get();
            MediaPlayer first=preparingRecitation(service,app);
            android.content.SharedPreferences prefs=app.getSharedPreferences("recitation",0);
            prefs.edit().putBoolean("continuous",true).putInt("repeat",2).commit();
            Shadows.shadowOf(first).invokePreparedListener();
            app.recitationWorker.submit(()->{}).get(5,TimeUnit.SECONDS);
            assertTrue("The first repeat needs no new ayah",requests.isEmpty());
            Shadows.shadowOf(first).invokeCompletionListener();
            MediaPlayer repeated=awaitPrepared(service,app);
            assertTrue("The next range should start while the current ayah is playing",body.blocked.await(4,TimeUnit.SECONDS));
            assertEquals(1,app.recitationAyah);
            assertTrue(repeated.isPlaying());
            assertEquals(Arrays.asList(AyahArchive.url("ar.alafasy",1)),requests);
            Shadows.shadowOf(repeated).invokeCompletionListener();
            assertEquals(2,app.recitationAyah);
            assertTrue(app.recitationBuffering);
            prefs.edit().putBoolean("continuous",false).putInt("repeat",1).commit();
            body.release.countDown();
            MediaPlayer second=awaitPrepared(service,app);
            String path=((InspectMediaPlayer)Shadows.shadowOf(second)).sourcePath;
            assertTrue(path.endsWith("/ar.alafasy/1/2.mp3"));
            assertArrayEquals(bytes,Files.readAllBytes(Path.of(path)));
            app.recitationWorker.submit(()->{}).get(5,TimeUnit.SECONDS);
            assertEquals("Reuse the in-flight range and respect single-ayah playback",1,requests.size());
        }finally{body.release.countDown();host.destroy();}
    }

    @Test @Config(application=QuranApp.class)
    public void pausingContinuousArabicReleasesTheUpcomingRequest()throws Exception{
        QuranApp app=readyApplication();
        byte[] bytes=DownloadLifecycleTest.reciterFixture(app,1,2);
        DownloadLifecycleTest.BlockingBytes body=new DownloadLifecycleTest.BlockingBytes(bytes,4096);
        app.recitationDownloads=new RecitationDownloads(app,DownloadLifecycleTest.archive(bytes),
                url->DownloadLifecycleTest.ayahResponse(bytes,body));
        ServiceController<RecitationService> host=Robolectric.buildService(RecitationService.class).create();
        try{
            RecitationService service=host.get();
            MediaPlayer first=preparingRecitation(service,app);
            app.getSharedPreferences("recitation",0).edit().putBoolean("continuous",true).commit();
            Shadows.shadowOf(first).invokePreparedListener();
            assertTrue(body.blocked.await(4,TimeUnit.SECONDS));
            pauseOnly(service,2);
            assertTrue(body.release.await(4,TimeUnit.SECONDS));
            app.recitationWorker.submit(()->{}).get(5,TimeUnit.SECONDS);
            assertTrue(app.recitationPaused);
            assertEquals(1,app.recitationAyah);
            assertFalse(app.recitationDownloads.ayahReady("ar.alafasy",app.content.ayah("Q:1:2"),7));
        }finally{body.release.countDown();host.destroy();}
    }

    @Test @Config(application=QuranApp.class)
    public void continuousArabicRespectsCachedAudioAndTheSurahBoundary()throws Exception{
        QuranApp app=readyApplication();
        List<String> requests=new java.util.concurrent.CopyOnWriteArrayList<>();
        app.recitationDownloads=new RecitationDownloads(app,url->{
            requests.add(url.toString());
            throw new IOException("Offline");
        });
        app.getSharedPreferences("recitation",0).edit().putString("reciter","ar.husary")
                .putString("listeningMode","ARABIC").putBoolean("continuous",true).putInt("repeat",1).commit();
        File folder=new File(app.getFilesDir(),"recitations-v2-coordinate/ar.husary/1");
        Files.createDirectories(folder.toPath());
        for(int n=6;n<=7;n++){
            File file=new File(folder,n+".mp3");
            Files.write(file.toPath(),new byte[1024+n]);
            Files.writeString(new File(folder,n+".sha256").toPath(),ContentStore.hash(file));
        }
        ServiceController<RecitationService> host=Robolectric.buildService(RecitationService.class).create();
        try{
            RecitationService service=host.get();
            service.onStartCommand(new Intent(service,RecitationService.class).setAction(RecitationService.PLAY)
                    .putExtra("surah",1).putExtra("ayah",6),0,1);
            MediaPlayer first=awaitPrepared(service,app);
            Shadows.shadowOf(first).invokeCompletionListener();
            MediaPlayer last=awaitPrepared(service,app);
            assertEquals(7,app.recitationAyah);
            app.recitationWorker.submit(()->{}).get(5,TimeUnit.SECONDS);
            Shadows.shadowOf(last).invokeCompletionListener();pump();
            assertFalse(app.recitationActive);
            assertTrue("No download for saved audio or the next Surah",requests.isEmpty());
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

    @Test @Config(application=QuranApp.class)
    public void juz21To30JoinsOnlyApplyToReviewedRecordings()throws Exception{
        QuranApp app=readyApplication();
        app.recitationDownloads=new RecitationDownloads(app,url->{throw new AssertionError("Unexpected fetch "+url);});
        File probe=new File(app.getFilesDir(),"replacement.mp3");
        Files.write(probe.toPath(),new byte[1024]);
        assertSame(probe,ReviewedRecitation.playback(probe,app.recitationDownloads,app.content,
                "ar.husary",app.content.ayah("Q:42:23")));
        String dir=System.getProperty("aaris.joinFixtures21to30","");
        if(dir.isEmpty())return;
        String[][] fixtures={
            {"husary", "29", "57", "3397", "595f6b19f20fa68e0a858ea96f9c2fd88e70c8e3e2f95bbb663b175487f0e4a7"},
            {"husary", "29", "58", "3398", "4dd6226af2b6ee5b98ac920fe508926bef5528b92dca8a9dda52b20ef3dbdf7a"},
            {"husary", "29", "59", "3399", "4174e68fffc1cc01648480940d82a94c3a73d190b3d6493301580383fbc650bd"},
            {"husary", "33", "49", "3582", "674d56dd9b09f43aa1a95c0dd42a1c81ef86c072a2248a50853936303ede36a9"},
            {"husary", "33", "50", "3583", "5e8cda12a11e931e135faf1ae96ed579c5d80a87ddcec55d72937976a8f7939c"},
            {"husary", "36", "24", "3729", "abe7001dd0d44171fba7b8413ac22e6ed8cddbd97f010e1a3849a25f9d39fb4a"},
            {"husary", "36", "25", "3730", "a5d91f9dab1441ba0b98c76508d7a558d1f216be6d1ba7a10307fe867a80e8aa"},
            {"husary", "37", "93", "3881", "6e5cbb2293733e871391dce31f939c2f840c6fc5e88cd69856966d0ee679e755"},
            {"husary", "37", "94", "3882", "03c2f107f056367f29f12c61eb402dfb324c40413802ef6b01dfec8009c5a38e"},
            {"husary", "38", "70", "4040", "55a27e4cffb24ff7dcfa0d9d42d53cfd43306e2a5ea05854a2c5bcd46449981b"},
            {"husary", "38", "71", "4041", "94084cf41942978d63758546aae6e915cb675165568f162c6c14abe591371c1a"},
            {"husary", "39", "7", "4065", "dd7d381415561d3bc987a4534dddfa9462861880ec2e683495ff6b28da1839a5"},
            {"husary", "39", "8", "4066", "8813e358374e981f24e982b6952d82bbd8e6f63de1eac5755e124120398a8381"},
            {"husary", "39", "59", "4117", "786a243236bd486b228d35eecc4943279c03044481ffe6a8a1713bf01bac1666"},
            {"husary", "39", "60", "4118", "3b3623d0a26c53e04f9284f1fbf46c93d8e0eb06927a3ef2360dee7cb22908c3"},
            {"husary", "39", "62", "4120", "9501fcdb099b198a3c2cb5df4afa42dc294cf3fb963d4ca2e8e14ec914dc79a5"},
            {"husary", "39", "63", "4121", "431df0488235c072ac845c973b9c1d432e4012fc9489c375434f4121cf56cfd8"},
            {"husary", "39", "71", "4129", "cfc4db80367816e3c3523daa474bdee2fad97faff7e83fc802986153d37e90b4"},
            {"husary", "39", "72", "4130", "64736b909f3efbc708f831c07560d203f9c4750fe8f4a257a2f3d77f0c9a5a05"},
            {"husary", "40", "59", "4192", "5bd6adc8418800bcb4cab860afd9cd765d80861a087ddc4d3f3452777f9d49f1"},
            {"husary", "40", "60", "4193", "4d25535bdb7ca5f1b1392ce13c77b895c179552bfd0130d87c1457f24ff625b8"},
            {"husary", "42", "22", "4294", "25806703024b395cb379509d12df6689d8738b257d1cf0a413ce94c86d6d59a4"},
            {"husary", "42", "23", "4295", "72b8384708bc240afde0347b3dce01067d0f653cd169dbc9b66974c41571a99c"},
            {"husary", "45", "16", "4489", "44abcedd38e79484401f3296c27a6efcd559e6de86c6bd3dfa1691e397fc07d1"},
            {"husary", "45", "17", "4490", "b095463a703fbae02f1ff997813e9dd10d2498f3e36090eda223bea395b02520"},
            {"husary", "46", "22", "4532", "4f7fd9f70e7f1ef2a44b553d325b8ca0adacb004d3fbe5a693dc094715356e0a"},
            {"husary", "46", "23", "4533", "713e2b107fed8261cd0a92260bd2485627c4cebf0a31a1dc3e89195d2a5fd3fd"},
            {"husary", "48", "13", "4596", "efff4c4ca9a0cc578e1073768c7360b82840b61abfdf53f597cde5d4e2bee008"},
            {"husary", "48", "14", "4597", "430e18b803f6afb9c03599c7a02f9f9b2ef4b060bc42d8603b3456494b6ed629"},
            {"husary", "48", "28", "4611", "13eb5854aa2530e9e1e776633658ddda4788e086036a0c8c31e240ba3d8f0ecd"},
            {"husary", "48", "29", "4612", "1e12987ba5ae838f8dcc272a06b93f3576c38aa2162bc5a43ca1f7e1ede2f344"},
            {"husary", "51", "45", "4720", "67a91c0c3748742d7b1855ca5f5561cfd8e53fc369d93b98c9c5e803a79c073d"},
            {"husary", "51", "46", "4721", "67c8efdaacc4162ed8ebdd2be1ded32681316abde18baaf403d06c8d76dbd7e1"},
            {"husary", "51", "48", "4723", "fc88beeea332d5b340e5adb72f649ff3731e3ed64aa7e8a4b55288e0b62c4acb"},
            {"husary", "51", "49", "4724", "c38cb91a3227486b5b5b3ba374ba327864043d7af6fa275493f0953ab99544cd"},
            {"husary", "51", "56", "4731", "d20ad23b6c8ae74e7c9ad01e17bd66770d1b25831e9eef71accc763c599d460d"},
            {"husary", "51", "57", "4732", "55da0ad725fcf395d50ec4b5b4795bcbd6c785c0abe2fd08cfb9dc258c886876"},
            {"husary", "52", "48", "4783", "fada825c355388b8534db136e698cc2341de284c209f7bde0087e6189dab6e81"},
            {"husary", "52", "49", "4784", "8627dfc18df04b7cc94c7601f6648d9a3042ca6df1a865a353151644356a8285"},
            {"husary", "54", "28", "4874", "9f5ddb20ff2313f82adf6d7da8c8ed1cc414845a211818ae9ab10a506563ec10"},
            {"husary", "54", "29", "4875", "5acd6636744373ce0af414992b68a16f02a474f9f0fbba3cb921b66ee705be77"},
            {"husary", "54", "33", "4879", "16341117cce02cf5fff63b4be0d6def68f339d95abff7ef0a80de2536f3a0a52"},
            {"husary", "54", "34", "4880", "d801c7c2573391f59fbfa26a9562be5dddc1b508369a3ae6f4da162ea1a35dd8"},
            {"husary", "54", "39", "4885", "6c7877f06bd83632efc4ae62d00a945ced216e52ee88613d472dbae60c7a5d1b"},
            {"husary", "54", "40", "4886", "ea04b42c5e37a4b7f26e5954c312c53e8641367c0e175211e06e238d2609ec94"},
            {"husary", "54", "49", "4895", "a09f2c5be261557f31d4e3c622f957fb0af9e729ab1966d3831e260d88e85fdf"},
            {"husary", "54", "50", "4896", "6467f6f8a52709cfbba87e3a8dd23590112d96a45512eb25135cfadf3667fc66"},
            {"husary", "62", "7", "5184", "0865fa3a2afbc8dabf37bf89e975925185d873f396160093007999b03c0934b5"},
            {"husary", "62", "8", "5185", "927be9279dd1105303d87244877a0cd3b3b828e97efa3d4920d727b820bcd0b3"},
            {"husary", "64", "17", "5216", "ef62f71ab220d6770fcf6014e20a51b8f78aba9609fd27d9823fc158db6e6328"},
            {"husary", "64", "18", "5217", "ad48e3a3d1e2667d48f87e00050366bb9db3a343a596010f2d6a415707323acf"},
            {"husary", "70", "2", "5377", "7b84b1620a05be0a30ffbabc1b444095278dfcd413324e60c656661eb8a81eda"},
            {"husary", "70", "3", "5378", "cb94d949f1227896a47f2fb10932f3c47459309c8f8a1ed7e16f582f4144e0eb"},
            {"husary", "70", "12", "5387", "291e1cebe8b78e8060c0288b1d1849f3b5348dff142a0c8d68c28dab2e6c0a42"},
            {"husary", "70", "13", "5388", "32bfae66064136d49cd062e6cf63acd9161300f22e0b83c97b9d9ddbc8b13625"},
            {"husary", "72", "12", "5459", "6cc8ab099d0d2431d39106b3922315169c5de8df097a7d9483f04a3ecb143fb2"},
            {"husary", "72", "13", "5460", "c9135bdfb2f6965e71743861fe150a247894ab5b6a8a830866b7ff0829ce6b6e"},
            {"husary", "74", "13", "5508", "94bcdd9ab59f851a8b8f492e01363db6ecb4bc3a490886c733954aec4d586077"},
            {"husary", "74", "14", "5509", "8427de13bb5a96bfcb46d76389b83b100828a65c2347dd030f530e01b247de04"},
            {"husary", "74", "46", "5541", "e5f63c5a26d9b328d48eb9c58cf3067cb05a4e1021dfdc5ee602f7e6d1dcabf3"},
            {"husary", "74", "47", "5542", "1fefef0e3b32edd4492761ddf2b9f0626a9b456ccae6c0d080114a5c28d5c05a"},
            {"husary", "79", "18", "5730", "8c57157284fce5397767e07921c58a26acb4a2bca58beec2146adfd3f8f43dec"},
            {"husary", "79", "19", "5731", "4050f90968e87e8ae776b7724ba201f2f633e11c6e1b00fbb62889412a26fff6"},
            {"husary", "79", "37", "5749", "9908908a5f5c39fc92baa28b6207d453c39a9e87b4e80c4d08fc96ec335a7e7a"},
            {"husary", "79", "38", "5750", "e60824febc3feebd1691d09e063178cacc4793df9a4ac0044d179248dce78127"},
            {"husary", "80", "12", "5770", "97b7078ebf33704582f457f54d337fa5be139c0c616a8d7926f6282106b90bdb"},
            {"husary", "80", "13", "5771", "76a88a69de07c79166a3ba1b27c9b8c587c69c6e1dd55a9f58f03990a8cf0447"},
            {"husary", "83", "9", "5857", "c21e6f3b028b75a35c9c285eb15773b1b088d8fd44486f40ee75c2787fb68665"},
            {"husary", "83", "10", "5858", "3133a6ebd318cd3bff526649cf780d9366417c3ec35108dc8374f7f6271e1c1b"},
            {"husary", "89", "9", "6002", "3aa62047ca3fc1dbc2e09dfff2ca3ac84d4c21cf2ccaff5e18c061d0b39f2274"},
            {"husary", "89", "10", "6003", "d08bfbf3b1d12f454aff42e8e0af2f26f272adc1abd2babb26d4d4de5ec78d00"},
            {"husary", "89", "17", "6010", "af0236f01269a2c42d43b158c7f1733d5c845793f086cae980c48d54d9a4819e"},
            {"husary", "89", "18", "6011", "6956ab88994c55075bd2ff5cf035872d85e9b12585b2b6621da2c588dd438e18"},
            {"husary", "92", "20", "6078", "d19c30b7fadc2b7e57c4022447a43d1cfad7c857d024f3136aa2e8ab0e411f18"},
            {"husary", "92", "21", "6079", "b8727e62facc5bbf6e7c7ddc8b6710b5fb8ded3fb3da60c70dce9e17721cb80d"},
            {"husary", "93", "10", "6089", "d7d455fe688c2219cc3a60f1f4558c1eda8f3741e7845703638fe8e59ea2e04e"},
            {"husary", "93", "11", "6090", "5af7bf982487c1f25d92d3b65fa5c201367f7a5b9a9b1aff8cddc8fd6b956c17"},
            {"husary", "96", "6", "6112", "1bdd9fcb3c0494ecb1dc9f9e8dfaec7878f1468f017a1abdd862b77d174b8a78"},
            {"husary", "96", "7", "6113", "d7f370fead88ffeaa1463dbc70b1da06fe4dfc55e3c6f57aa8ddc1e8c5f403de"},
            {"minshawi", "37", "114", "3902", "3ae7022ce39abbf537ad471b9de68cd634fa9a58f46fdba2cc54fa49e6104fd3"},
            {"minshawi", "37", "115", "3903", "a00f27e8efcbb3225733a9930aaafb500e930071dcfa8515469f861ee304e038"},
            {"minshawi", "38", "30", "4000", "3afbe239177c7ad7a88e5dfb38a727fda7d2739853f9c31e6a86f1ffdd2933ab"},
            {"minshawi", "38", "31", "4001", "ec1ca1af2b5a64f920a64a83b8a49e48b9f1418492726fa90e78e6a5e90c3aee"}
        };
        checkReviewedClips(app,dir,fixtures);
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

    @Test public void realUrduEndingsUseOnlyVerifiedLocalAudioOrExactSmallRanges()throws Exception{
        String dir=System.getProperty("aaris.joinFixtures21to30","");
        org.junit.Assume.assumeTrue("Supply the Juz 21–30 fixtures",!dir.isEmpty());
        File root=new File(context.getFilesDir(),"recitations-v2-coordinate");
        UrduAudio library=new UrduAudio(context.getAssets(),root);
        List<String> requests=new ArrayList<>();
        AtomicBoolean corrupt=new AtomicBoolean(true);
        RecitationDownloads.ConnectionFactory factory=url->{
            String name=new File(url.getPath()).getName();
            byte[] source=Files.readAllBytes(Path.of(dir,name));
            int start=name.equals("45.m4a")?813426:727009;
            int end=name.equals("45.m4a")?823885:733815;
            return new java.net.HttpURLConnection(url){
                public void disconnect(){}
                public boolean usingProxy(){return false;}
                public void connect(){}
                public int getResponseCode(){
                    requests.add(name);
                    assertEquals("bytes="+start+"-"+end,getRequestProperty("Range"));
                    return 206;
                }
                public String getHeaderField(String key){return "bytes "+start+"-"+end+"/"+source.length;}
                public long getContentLengthLong(){return end-start+1;}
                public java.io.InputStream getInputStream(){
                    if(corrupt.get())source[start]^=1;
                    return new java.io.ByteArrayInputStream(source,start,end-start+1);
                }
            };
        };
        RecitationDownloads downloads=new RecitationDownloads(context,factory);
        for(int s:new int[]{77,79,45,51,74}){
            UrduAudio.Track original=library.track(s);
            Files.createDirectories(original.file.getParentFile().toPath());
            library.install(s,original,new File(dir,s+".m4a"));
            assertFalse(downloads.ready("ur.translation",s,original.count));
            if(s==77){
                assertEquals(original.file,downloads.obtainUrdu(s).file);
                assertFalse(original.playback().file.exists());
                assertFalse(downloads.ready("ur.translation",s,original.count));
                corrupt.set(false);
                requests.clear();
            }
            RecitationDownloads worker=new RecitationDownloads(context,factory);
            UrduAudio.Track result=worker.obtainUrdu(s);
            assertEquals(original.playback().file,result.file);
            assertTrue(result.valid());
            assertTrue(original.valid());
            assertTrue(worker.ready("ur.translation",s,original.count));
            assertEquals(result.file,worker.obtainUrdu(s).file);
            String output=System.getProperty("aaris.endingOutput","");
            if(!output.isEmpty())Files.copy(result.file.toPath(),Path.of(output,s+".aac"),java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        }
        assertEquals(Arrays.asList("45.m4a","89.m4a"),requests);
        // With the donors cached, both targets can be rebuilt entirely offline.
        library.install(89,library.track(89),new File(dir,"89.m4a"));
        RecitationDownloads offline=new RecitationDownloads(context,url->{throw new AssertionError("Unexpected fetch "+url);});
        for(int s:new int[]{77,79}){
            UrduAudio.Track corrected=library.track(s).playback();
            Files.delete(corrected.file.toPath());
            assertEquals(corrected.file,offline.obtainUrdu(s).file);
            assertTrue(corrected.valid());
        }
    }

    @Test @Config(application=QuranApp.class)
    public void repairedUrduTracksPlayThroughTheServiceOffline()throws Exception{
        String dir=System.getProperty("aaris.joinFixtures21to30","");
        org.junit.Assume.assumeTrue("Supply the Juz 21–30 fixtures",!dir.isEmpty());
        QuranApp app=readyApplication();
        app.recitationDownloads=new RecitationDownloads(app,url->{throw new AssertionError("Unexpected fetch "+url);});
        UrduAudio library=new UrduAudio(app.getAssets(),new File(app.getFilesDir(),"recitations-v2-coordinate"));
        app.getSharedPreferences("recitation",0).edit().putString("listeningMode","TRANSLATION")
                .putInt("repeat",1).putBoolean("continuous",true).commit();
        ServiceController<RecitationService> host=Robolectric.buildService(RecitationService.class).create();
        try{
            RecitationService service=host.get();
            for(int s:new int[]{89,45,51,74,77,79}){
                UrduAudio.Track original=library.track(s);
                Files.createDirectories(original.file.getParentFile().toPath());
                library.install(s,original,new File(dir,s+".m4a"));
                if(s==89)continue;
                int verse=s==74?37:original.count;
                UrduAudio.Track expected=original.playback();
                service.onStartCommand(new Intent(service,RecitationService.class).setAction(RecitationService.PLAY)
                        .putExtra("surah",s).putExtra("ayah",verse),0,s);
                MediaPlayer player=awaitPrepared(service,app);
                InspectMediaPlayer source=(InspectMediaPlayer)Shadows.shadowOf(player);
                assertTrue(app.recitationTranslation);
                assertEquals(verse,app.recitationAyah);
                assertEquals(expected.start(verse),source.sourceStart);
                assertEquals(expected.length(verse,true),source.sourceLength);
                if(s==74){
                    int duration=155759-((int[])field(expected,"ms"))[36];
                    source.setCurrentPosition(duration-300);
                    Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(110));
                    assertEquals(37,app.recitationAyah);
                    source.setCurrentPosition(duration+20);
                    Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(110));
                    assertEquals(38,app.recitationAyah);
                    assertSame(player,field(service,"player"));
                }
            }
        }finally{host.destroy();}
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

    @Test @Config(application=QuranApp.class)
    public void mixedModeUsesBothSidesOfReviewedUrduCuts()throws Exception{
        String dir=System.getProperty("aaris.joinFixtures21to30","");
        org.junit.Assume.assumeTrue("Supply the Juz 21–30 fixtures",!dir.isEmpty());
        QuranApp app=readyApplication();
        app.recitationDownloads=new RecitationDownloads(app,url->{throw new AssertionError("Unexpected fetch "+url);});
        File root=new File(app.getFilesDir(),"recitations-v2-coordinate");
        UrduAudio library=new UrduAudio(app.getAssets(),root);
        app.getSharedPreferences("recitation",0).edit().putString("reciter","ar.alafasy")
            .putString("listeningMode","BOTH").putInt("repeat",1).putBoolean("continuous",true).commit();
        ServiceController<RecitationService> host=Robolectric.buildService(RecitationService.class).create();
        try{
            RecitationService service=host.get();
            for(int[] cue:new int[][]{{38,35,4005},{44,46,4460},{74,38,5533}}){
                int surah=cue[0],next=cue[1];
                UrduAudio.Track track=library.track(surah);
                Files.createDirectories(track.file.getParentFile().toPath());
                library.install(surah,track,new File(dir,surah+".m4a"));
                track=track.playback();
                File folder=new File(root,"ar.alafasy/"+surah);
                Files.createDirectories(folder.toPath());
                for(int v=next-1;v<=next;v++){
                    File target=new File(folder,v+".mp3");
                    Files.copy(Path.of(dir,"alafasy-"+(cue[2]+v-next)+".mp3"),target.toPath());
                    Files.writeString(new File(folder,v+".sha256").toPath(),ContentStore.hash(target));
                }
                service.onStartCommand(new Intent(service,RecitationService.class).setAction(RecitationService.PLAY)
                    .putExtra("surah",surah).putExtra("ayah",next-1),0,surah);
                for(int v=next-1;v<=next;v++){
                    MediaPlayer arabic=awaitPrepared(service,app);
                    assertFalse(app.recitationTranslation);
                    assertEquals(v,app.recitationAyah);
                    Shadows.shadowOf(arabic).invokeCompletionListener();
                    MediaPlayer translation=awaitPrepared(service,app);
                    InspectMediaPlayer source=(InspectMediaPlayer)Shadows.shadowOf(translation);
                    assertTrue(app.recitationTranslation);
                    assertEquals(v,app.recitationAyah);
                    assertEquals(track.start(v),source.sourceStart);
                    assertEquals(track.length(v,false),source.sourceLength);
                    if(v<next)Shadows.shadowOf(translation).invokeCompletionListener();
                }
            }
        }finally{host.destroy();}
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

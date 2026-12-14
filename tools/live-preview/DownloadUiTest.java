package com.aaris.quran;

import static org.junit.Assert.*;
import android.Manifest;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.os.Looper;
import android.view.Choreographer;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ProgressBar;
import android.widget.TextView;
import com.aaris.quran.core.Ayah;
import java.io.ByteArrayInputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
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
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowSpeechRecognizer;
import org.robolectric.shadows.ShadowMediaPlayer;
import org.robolectric.shadows.ShadowChoreographer;
import org.robolectric.shadows.ShadowView;

/** Download progress and related operation controls on the actual native Activity. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=35,application=QuranApp.class,qualifiers="w412dp-h892dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
public final class DownloadUiTest {
    private QuranApp app;
    private ActivityController<MainActivity> host;
    private Choreographer.FrameCallback layoutPulse;
    @Before public void ready()throws Exception{
        app=(QuranApp)RuntimeEnvironment.getApplication();AtomicBoolean ready=new AtomicBoolean();app.ready(()->ready.set(true));
        await(()->ready.get()&&!app.hadithLoading,90);assertNull(app.loadError);
    }
    @After public void close()throws Exception{
        if(layoutPulse!=null)Choreographer.getInstance().removeFrameCallback(layoutPulse);
        if(app.audioDownloads!=null)app.audioDownloads.cancel();if(app.recitationDownloads!=null)app.recitationDownloads.cancelDownload();
        if(host!=null)host.close();app.main.removeCallbacksAndMessages(null);
        for(Field f:QuranApp.class.getDeclaredFields())if(ExecutorService.class.isAssignableFrom(f.getType())){f.setAccessible(true);((ExecutorService)f.get(app)).shutdownNow();}
        for(Field f:QuranApp.class.getDeclaredFields())if(ExecutorService.class.isAssignableFrom(f.getType())){f.setAccessible(true);assertTrue(((ExecutorService)f.get(app)).awaitTermination(15,TimeUnit.SECONDS));}
        if(app.audio!=null)app.audio.close();if(app.content!=null)app.content.close();if(app.learning!=null)app.learning.close();
        if(app.hadith!=null)app.hadith.close();if(app.translations!=null)app.translations.close();app.search=null;
        try(java.util.stream.Stream<Path> paths=Files.walk(app.getFilesDir().toPath())){
            for(Path path:(Iterable<Path>)paths.sorted(java.util.Comparator.reverseOrder())::iterator)Files.deleteIfExists(path);
        }
    }

    @Test public void realDownloadProgressSurvivesRotationAndTheVisiblePauseResumeButtonsWork()throws Exception{
        byte[] bytes=DownloadLifecycleTest.catalogFixture(app.wordAudio);
        DownloadLifecycleTest.BlockingBytes body=new DownloadLifecycleTest.BlockingBytes(bytes,32_768);
        List<DownloadLifecycleTest.FakeConnection> requests=new CopyOnWriteArrayList<>();
        app.audioDownloads=new QuranAudioDownloadManager(app.wordAudio,app.audioWorker,app::notifyOperationChanged,url->{
            DownloadLifecycleTest.FakeConnection c;
            if(requests.isEmpty())c=new DownloadLifecycleTest.FakeConnection(200,bytes.length,body);
            else{
                int saved=(int)app.wordAudio.partialFile(1).length();
                c=new DownloadLifecycleTest.FakeConnection(206,bytes.length-saved,new ByteArrayInputStream(Arrays.copyOfRange(bytes,saved,bytes.length)));
                c.headers.put("Content-Range","bytes "+saved+"-"+(bytes.length-1)+"/"+bytes.length);
            }
            requests.add(c);return c;
        });
        MainActivity activity=activity();invoke(activity,"startSurahAudioDownload",new Class<?>[]{int.class},1);
        await(()->app.audioDownloads.snapshot().bytesDone>0&&body.blocked.getCount()==0,15);pump(200);
        ProgressBar banner=(ProgressBar)field(activity,"operationDownloadProgress");
        assertSpinner(activity,"operationSpinner",true);
        assertEquals(View.VISIBLE,banner.getVisibility());assertFalse(banner.isIndeterminate());
        assertEquals(app.audioDownloads.snapshot().percent(),banner.getProgress());
        assertTrue(((TextView)field(activity,"operationBanner")).getText().toString().contains("KB"));
        snapshot(activity.getWindow().getDecorView(),"download-in-progress.png");

        host.recreate();pump(250);activity=host.get();
        assertTrue(app.audioDownloads.busy());banner=(ProgressBar)field(activity,"operationDownloadProgress");
        assertSpinner(activity,"operationSpinner",true);
        assertEquals(app.audioDownloads.snapshot().percent(),banner.getProgress());assertEquals(View.VISIBLE,banner.getVisibility());
        invoke(activity,"audioControls",new Class<?>[]{Ayah.class},app.content.ayah("Q:1:1"));pump(200);
        assertSpinner(activity,"wordAudioSpinner",true);
        TextView action=(TextView)field(activity,"wordAudioPauseButton");assertTrue(action.performClick());
        await(()->!app.audioDownloads.busy(),15);pump(100);
        assertEquals("Resume word-audio download",action.getText().toString());assertTrue(action.isEnabled());
        assertSpinner(activity,"operationSpinner",false);assertSpinner(activity,"wordAudioSpinner",false);
        assertEquals(32_768,app.wordAudio.partialFile(1).length());
        assertTrue(action.performClick());await(()->app.audioDownloads.snapshot().phase==DownloadProgress.Phase.COMPLETE,15);pump(200);
        ProgressBar detail=(ProgressBar)field(activity,"wordAudioDownloadProgress");
        assertEquals(100,detail.getProgress());assertEquals(View.GONE,action.getVisibility());
        assertTrue(((TextView)field(activity,"wordAudioDownloadStatus")).getText().toString().contains("ready offline"));
        assertSpinner(activity,"wordAudioSpinner",false);assertSpinner(activity,"operationSpinner",false);
        assertTrue(app.wordAudio.installedSurah(1));
        assertEquals(View.GONE,((View)field(activity,"operationBanner")).getVisibility());
    }

    private static void assertSpinner(MainActivity activity,String name,boolean expected)throws Exception{
        ProgressBar ring=(ProgressBar)field(activity,name);
        assertTrue(ring.isIndeterminate());assertEquals(name,expected?View.VISIBLE:View.GONE,ring.getVisibility());
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO,ring.getImportantForAccessibility());
    }

    @Test public void everyLiveWindowReceivesDownloadProgressAndClosingOneKeepsTheOtherCurrent()throws Exception{
        MainActivity first=activity();
        try(ActivityController<MainActivity> secondHost=Robolectric.buildActivity(MainActivity.class)){
            secondHost.create().start().resume().visible();pump(200);
            MainActivity second=secondHost.get();
            DownloadProgress downloading=new DownloadProgress(DownloadProgress.Phase.DOWNLOADING,
                "Word audio · Surah 1",32768,131072,0,1,"Surah",true,"");
            AtomicBoolean busy=(AtomicBoolean)field(app.audioDownloads,"busy");
            set(app.audioDownloads,"snapshot",downloading);busy.set(true);app.notifyOperationChanged();pump(100);
            assertSpinner(first,"operationSpinner",true);assertSpinner(second,"operationSpinner",true);
            assertEquals(25,((ProgressBar)field(first,"operationDownloadProgress")).getProgress());
            assertEquals(25,((ProgressBar)field(second,"operationDownloadProgress")).getProgress());
        }
        DownloadProgress paused=new DownloadProgress(DownloadProgress.Phase.PAUSED,
            "Word audio · Surah 1",65536,131072,0,1,"Surah",true,"");
        set(app.audioDownloads,"snapshot",paused);((AtomicBoolean)field(app.audioDownloads,"busy")).set(false);
        app.notifyOperationChanged();pump(100);
        assertSpinner(first,"operationSpinner",false);
        assertEquals(50,((ProgressBar)field(first,"operationDownloadProgress")).getProgress());
        assertTrue(((TextView)field(first,"operationBanner")).getText().toString().contains("Paused"));
        invoke(first,"audioControls",new Class<?>[]{Ayah.class},app.content.ayah("Q:1:1"));pump(100);
        assertEquals("Resume word-audio download",((TextView)field(first,"wordAudioPauseButton")).getText().toString());
    }

    @Test public void closingANewerWindowCannotStrandTheOlderRecitationTransport()throws Exception{
        // A playing outline schedules further draws. Drive real frames at a bounded
        // cadence, independent of the preceding native-layout test's clock state.
        enableRealFrames();MainActivity first=activity();
        try(ActivityController<MainActivity> secondHost=Robolectric.buildActivity(MainActivity.class)){
            secondHost.create().start().resume().visible();pumpFrames(200);
            app.recitationActive=true;app.recitationPaused=false;app.recitationSurah=1;app.recitationAyah=1;
            app.recitationLabel="Al-Fatihah · 1:1";
            if(app.recitationChanged!=null)app.recitationChanged.run();pumpFrames(100);
            assertEquals(View.VISIBLE,((View)field(first,"recitationBanner")).getVisibility());
            assertEquals(View.VISIBLE,((View)field(secondHost.get(),"recitationBanner")).getVisibility());
        }
        app.recitationPaused=true;
        if(app.recitationChanged!=null)app.recitationChanged.run();pumpFrames(100);
        assertTrue(((View)field(first,"recitationBannerToggle")).getContentDescription().toString().contains("Resume"));
        app.recitationActive=false;
        if(app.recitationChanged!=null)app.recitationChanged.run();pumpFrames(300);
        assertEquals(View.GONE,((View)field(first,"recitationBanner")).getVisibility());
    }

    @Test public void simultaneousDownloadsHaveIndependentRingsAndNoFakeCombinedPercent()throws Exception{
        MainActivity activity=activity();
        DownloadProgress checking=new DownloadProgress(DownloadProgress.Phase.CHECKING,"Audio",0,-1,0,0,"",true,"");
        AtomicBoolean busy=(AtomicBoolean)field(app.audioDownloads,"busy");
        set(app.audioDownloads,"snapshot",checking);busy.set(true);
        set(app.recitationDownloads,"snapshot",checking);app.recitationDownloads.busy=true;
        invoke(activity,"audioControls",new Class<?>[]{Ayah.class},app.content.ayah("Q:1:1"));pump(150);
        assertSpinner(activity,"operationSpinner",true);assertSpinner(activity,"recitationSpinner",true);
        assertSpinner(activity,"wordAudioSpinner",true);
        assertEquals(View.GONE,((View)field(activity,"operationDownloadProgress")).getVisibility());
        assertEquals(View.GONE,((View)field(activity,"wordAudioDownloadProgress")).getVisibility());
        set(app.audioDownloads,"snapshot",checking.phase(DownloadProgress.Phase.FAILED,"Offline"));busy.set(false);
        invoke(activity,"refreshOperationUi");
        assertSpinner(activity,"wordAudioSpinner",false);assertSpinner(activity,"operationSpinner",true);
        set(app.recitationDownloads,"snapshot",checking.phase(DownloadProgress.Phase.PAUSED,""));app.recitationDownloads.busy=false;
        invoke(activity,"refreshOperationUi");
        assertSpinner(activity,"operationSpinner",false);assertSpinner(activity,"recitationSpinner",false);
        assertEquals(View.VISIBLE,((View)field(activity,"operationBanner")).getVisibility());
    }

    @Test public void ownedDownloadControlsShowTheCurrentStateBeforeTheirFirstAttachment()throws Exception{
        MainActivity activity=activity();
        // Dialog.show schedules window attachment. Its children must already carry the
        // current operation state when that first traversal makes them visible.
        TextView reciterStatus=new TextView(activity),reciterAction=new TextView(activity);
        TextView wordStatus=new TextView(activity),wordAction=new TextView(activity);
        reciterAction.setText("Pause reciter download");wordAction.setText("Pause word-audio download");
        set(activity,"recitationDownloadStatus",reciterStatus);set(activity,"recitationPauseButton",reciterAction);
        set(activity,"wordAudioDownloadStatus",wordStatus);set(activity,"wordAudioPauseButton",wordAction);
        assertFalse(reciterAction.isAttachedToWindow());assertFalse(wordAction.isAttachedToWindow());
        DownloadProgress paused=new DownloadProgress(DownloadProgress.Phase.PAUSED,"Mishary Rashid Alafasy · Surah 1",4096,8192,3,7,"ayahs",false,"");
        DownloadProgress failed=new DownloadProgress(DownloadProgress.Phase.FAILED,"Word audio · Surah 1",2048,16000,0,1,"Surah",true,"Network unavailable");
        set(app.recitationDownloads,"snapshot",paused);app.recitationDownloads.progress=paused.text();
        set(app.audioDownloads,"snapshot",failed);invoke(activity,"refreshOperationUi");
        assertEquals("Resume reciter download",reciterAction.getText().toString());
        assertEquals("Retry word-audio download",wordAction.getText().toString());
        assertEquals(View.VISIBLE,reciterAction.getVisibility());assertTrue(reciterAction.isEnabled());
        assertEquals(View.VISIBLE,wordAction.getVisibility());assertTrue(wordAction.isEnabled());
        assertEquals(paused.text(),reciterStatus.getText().toString());assertEquals(failed.text(),wordStatus.getText().toString());

        set(app.recitationDownloads,"snapshot",DownloadProgress.IDLE);app.recitationDownloads.progress="";
        set(app.audioDownloads,"snapshot",DownloadProgress.IDLE);invoke(activity,"refreshOperationUi");
        assertEquals("An idle panel has no misleading Pause action",View.GONE,reciterAction.getVisibility());
        assertEquals(View.GONE,wordAction.getVisibility());
        assertEquals("Reciter downloads are ready.",reciterStatus.getText().toString());
        assertEquals("Word audio downloads are ready.",wordStatus.getText().toString());
    }

    @Test @Config(qualifiers="ldrtl-w320dp-h800dp-mdpi")
    public void largeTextShowsHonestUnknownSizeAndReachableDownloadControls()throws Exception{
        RuntimeEnvironment.setFontScale(2f);MainActivity activity=activity();
        DownloadProgress progress=new DownloadProgress(DownloadProgress.Phase.DOWNLOADING,"Mishary Rashid Alafasy · Surah 2 · Ayah 11",500_000,-1,10,286,"ayahs",false,"");
        set(app.recitationDownloads,"snapshot",progress);app.recitationDownloads.progress=progress.text();app.recitationDownloads.busy=true;
        invoke(activity,"audioControls",new Class<?>[]{Ayah.class},app.content.ayah("Q:2:1"));pump(300);
        TextView status=(TextView)field(activity,"recitationDownloadStatus"),action=(TextView)field(activity,"recitationPauseButton");
        assertTrue(status.getText().toString().contains("500.0 KB downloaded"));assertTrue(status.getText().toString().contains("10/286 ayahs saved"));
        assertFalse("No unknown total byte count is invented",status.getText().toString().contains("/ 0"));
        ProgressBar bar=(ProgressBar)field(activity,"recitationDownloadProgress");
        assertFalse(bar.isIndeterminate());assertEquals(3,bar.getProgress());
        assertTrue(bar.getContentDescription().toString().contains("Current ayah"));
        Dialog dialog=(Dialog)field(activity,"activeDialog");
        TextView repeat=findText(dialog.getWindow().getDecorView(),"Repeat 1 ✓");assertNotNull(repeat);
        assertEquals("Large text repeat controls stay on one readable line",1,repeat.getLineCount());
        assertNotNull(status.getLayout());for(int i=0;i<status.getLayout().getLineCount();i++)assertEquals(0,status.getLayout().getEllipsisCount(i));
        action.requestRectangleOnScreen(new Rect(0,0,action.getWidth(),action.getHeight()),true);pump(200);
        Rect visible=new Rect();assertTrue(action.getGlobalVisibleRect(visible));assertTrue(visible.height()>=48);
        snapshot(((Dialog)field(activity,"activeDialog")).getWindow().getDecorView(),"download-large-text-rtl.png");
        set(activity,"quietReader",true);invoke(activity,"show");pump(150);
        assertEquals(View.GONE,((View)field(activity,"operationBanner")).getVisibility());
        assertEquals(View.GONE,((View)field(activity,"operationDownloadProgress")).getVisibility());
        assertSpinner(activity,"operationSpinner",false);
    }

    @Test @Config(qualifiers="w320dp-h800dp-mdpi")
    public void downloadAndListeningStaySeparateAt320dpAnd150PercentText()throws Exception{checkDownloadDockLayout(1.5f,"320-font150");}

    @Test @Config(qualifiers="ldrtl-w320dp-h800dp-mdpi")
    public void downloadAndListeningStaySeparateAt320dpAnd200PercentRtlText()throws Exception{checkDownloadDockLayout(2f,"320-font200-rtl");}

    @Test @Config(qualifiers="w360dp-h800dp-mdpi")
    public void downloadAndListeningStaySeparateAt360dpAnd150PercentText()throws Exception{checkDownloadDockLayout(1.5f,"360-font150");}

    @Test @Config(qualifiers="w360dp-h800dp-mdpi")
    public void downloadAndListeningStaySeparateAt360dpAnd200PercentText()throws Exception{checkDownloadDockLayout(2f,"360-font200");}

    private void checkDownloadDockLayout(float fontScale,String name)throws Exception{
        RuntimeEnvironment.setFontScale(fontScale);
        enableRealFrames();
        MainActivity activity=activity();pumpFrames(450);
        DownloadProgress progress=new DownloadProgress(DownloadProgress.Phase.DOWNLOADING,"Word audio · Surah 1",32768,131072,0,1,"Surah",true,"");
        AtomicBoolean busy=(AtomicBoolean)field(app.audioDownloads,"busy");
        set(app.audioDownloads,"snapshot",progress);busy.set(true);app.notifyOperationChanged();pumpFrames(300);
        VoiceDock dock=(VoiceDock)field(activity,"voiceDock");
        // Exercise the actual expanded listening view without opening a microphone provider.
        dock.update(true,false,PersistentVoiceController.State.LISTENING,"Listening for Arabic, Hindi and English search. Tap Stop when finished.");pumpFrames(300);
        assertDockClearsFooter(activity,name+" downloading");
        snapshot(activity.getWindow().getDecorView(),"download-voice-"+name+".png");

        // A paused recitation remains a real footer when capture takes over. Moving the
        // dock above download text must not move it onto the reciter's transport buttons.
        app.recitationActive=true;app.recitationPaused=true;app.recitationSurah=1;app.recitationAyah=1;
        invoke(activity,"refreshRecitation");pumpFrames(450);
        assertDockClearsFooter(activity,name+" with paused recitation");
        int aboveBoth=rect(dock).top;
        snapshot(activity.getWindow().getDecorView(),"download-voice-player-"+name+".png");

        set(app.audioDownloads,"snapshot",progress.phase(DownloadProgress.Phase.COMPLETE,""));busy.set(false);
        app.notifyOperationChanged();pumpFrames(300);
        assertEquals(View.GONE,((View)field(activity,"operationBanner")).getVisibility());
        assertDockClearsFooter(activity,name+" after download finishes");
        assertTrue("Removing the download footer releases its space immediately",rect(dock).top>aboveBoth);
        int abovePlayer=rect(dock).top;
        app.recitationActive=false;invoke(activity,"refreshRecitation");pumpFrames(600);
        assertEquals(View.GONE,((View)field(activity,"recitationBanner")).getVisibility());
        assertDockClearsFooter(activity,name+" after recitation closes");
        assertTrue("The recitation dismissal callback releases its space",rect(dock).top>abovePlayer);

        set(app.audioDownloads,"snapshot",progress);busy.set(true);app.notifyOperationChanged();
        invoke(activity,"searchScreen");pumpFrames(450);
        dock.update(true,false,PersistentVoiceController.State.LISTENING,"Listening for search");pumpFrames(300);
        Rect root=rect((View)field(activity,"root")),voice=rect(dock),banner=rect((View)field(activity,"operationBanner"));
        assertEquals(View.VISIBLE,((View)field(activity,"operationBanner")).getVisibility());
        assertFalse("Search places progress near the header and voice at the lower right",Rect.intersects(banner,voice));
        assertTrue("A header banner must not lift the search dock offscreen",voice.bottom<=root.bottom-12&&voice.bottom>=root.bottom-24);
        assertTrue("Search keeps the entire dock inside the viewport",voice.left>=root.left&&voice.top>=root.top&&voice.right<=root.right);
        snapshot(activity.getWindow().getDecorView(),"download-voice-search-"+name+".png");
    }

    private void enableRealFrames(){
        ShadowView.setUseRealViewAnimations(true);ShadowView.setUseRealDrawTraversals(true);
        ShadowChoreographer.setPaused(true);ShadowChoreographer.setFrameDelay(Duration.ofMillis(15));
        layoutPulse=new Choreographer.FrameCallback(){
            public void doFrame(long nanos){Choreographer.getInstance().postFrameCallback(this);}
        };
        Choreographer.getInstance().postFrameCallback(layoutPulse);
    }

    private static void assertDockClearsFooter(MainActivity activity,String name)throws Exception{
        View dock=(View)field(activity,"voiceDock");Rect voice=rect(dock),root=rect((View)field(activity,"root"));
        assertTrue(name+": the full microphone dock remains visible",voice.left>=root.left&&voice.top>=root.top&&voice.right<=root.right&&voice.bottom<=root.bottom);
        for(String field:new String[]{"bottom","operationStatusRow","operationBanner","operationDownloadProgress","recitationBanner"}){
            View footer=(View)field(activity,field);if(footer==null||footer.getVisibility()!=View.VISIBLE)continue;
            Rect bounds=rect(footer);
            assertFalse(name+": microphone and "+field+" touch regions overlap "+voice+" / "+bounds,Rect.intersects(voice,bounds));
            assertTrue(name+": microphone clears "+field+" by a readable gutter",voice.bottom<=bounds.top-12);
        }
    }
    private static Rect rect(View view){int[] at=new int[2];view.getLocationInWindow(at);return new Rect(at[0],at[1],at[0]+view.getWidth(),at[1]+view.getHeight());}
    private static void pumpFrames(long millis){
        for(long elapsed=0;elapsed<millis;elapsed+=15)Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(Math.min(15,millis-elapsed)));
    }

    @Test public void reciterResumeAfterRotationUpdatesTheOpenSurahWithoutTheOldCallback()throws Exception{
        byte[] bytes=DownloadLifecycleTest.reciterFixture(app,1,7);
        DownloadLifecycleTest.BlockingBytes body=new DownloadLifecycleTest.BlockingBytes(bytes,8192);
        List<DownloadLifecycleTest.FakeConnection> requests=new CopyOnWriteArrayList<>();
        app.recitationDownloads=new RecitationDownloads(app,url->{
            DownloadLifecycleTest.FakeConnection c;
            if(requests.isEmpty())c=new DownloadLifecycleTest.FakeConnection(200,bytes.length,body);
            else if(requests.size()==1){
                c=new DownloadLifecycleTest.FakeConnection(206,bytes.length-8192,new ByteArrayInputStream(Arrays.copyOfRange(bytes,8192,bytes.length)));
                c.headers.put("Content-Range","bytes 8192-"+(bytes.length-1)+"/"+bytes.length);
            }else c=new DownloadLifecycleTest.FakeConnection(200,bytes.length,new ByteArrayInputStream(bytes));
            c.headers.put("ETag","\"stable\"");requests.add(c);return c;
        });
        MainActivity activity=activity();Ayah ayah=app.content.ayah("Q:1:1");
        invoke(activity,"audioControls",new Class<?>[]{Ayah.class},ayah);pump(100);
        invoke(activity,"downloadRecitation",new Class<?>[]{String.class,int.class,int.class},"ar.alafasy",1,1);
        await(()->app.recitationDownloads.snapshot().bytesDone>0&&body.blocked.getCount()==0,15);
        assertSpinner(activity,"recitationSpinner",true);
        ViewGroup list=(ViewGroup)field(activity,"recitationSurahDownloadList");
        await(()->list.getChildCount()>1&&list.getChildAt(0).findViewWithTag("download-ring")!=null,5);
        assertNull(list.getChildAt(1).findViewWithTag("download-ring"));
        TextView action=(TextView)field(activity,"recitationPauseButton");assertTrue(action.performClick());
        await(()->!app.recitationDownloads.busy,15);host.recreate();pump(200);activity=host.get();
        invoke(activity,"audioControls",new Class<?>[]{Ayah.class},ayah);pump(100);
        action=(TextView)field(activity,"recitationPauseButton");assertEquals("Resume reciter download",action.getText().toString());
        assertSpinner(activity,"recitationSpinner",false);
        assertTrue(action.performClick());await(()->app.recitationDownloads.snapshot().phase==DownloadProgress.Phase.COMPLETE,15);pump(200);
        assertEquals("Downloaded ✓",((TextView)field(activity,"recitationCurrentDownloadButton")).getText().toString());
        assertTrue(((TextView)field(activity,"recitationCurrentDownloadStatus")).getText().toString().contains("This Surah is downloaded"));
        assertEquals(100,((ProgressBar)field(activity,"recitationDownloadProgress")).getProgress());assertEquals(View.GONE,action.getVisibility());
        assertSpinner(activity,"recitationSpinner",false);
        assertTrue(app.recitationDownloads.ready("ar.alafasy",1,7));
    }

    @Test public void microphoneCannotResumePausedRecitationOrAQueuedEarlierPlay()throws Exception{
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO);ShadowSpeechRecognizer.setIsOnDeviceRecognitionAvailable(true);
        app.getSharedPreferences("voice_session",0).edit().putString("language","ar").putInt("provider_policy",1).commit();
        MainActivity activity=activity();CountDownLatch entered=new CountDownLatch(1),release=new CountDownLatch(1);
        Future<?> block=app.audioStatusWorker.submit(()->{entered.countDown();try{release.await();}catch(InterruptedException e){Thread.currentThread().interrupt();}});
        assertTrue(entered.await(5,TimeUnit.SECONDS));
        try{
            app.wordAudio.refreshSurah(1);invoke(activity,"playAyah",new Class<?>[]{Ayah.class},app.content.ayah("Q:1:1"));
            int queued=(Integer)field(activity,"wordAudioPlayGeneration");
            app.recitationActive=true;app.recitationPaused=true;
            invoke(activity,"startVoiceSession",new Class<?>[]{boolean.class},false);pump(0);
            assertTrue((Integer)field(activity,"wordAudioPlayGeneration")>queued);
            Intent command=Shadows.shadowOf(activity).getNextStartedService();assertNotNull(command);
            assertEquals("Starting capture requests an idempotent pause",RecitationService.PAUSE_ONLY,command.getAction());
            release.countDown();block.get(5,TimeUnit.SECONDS);app.audioStatusWorker.submit(()->{}).get(10,TimeUnit.SECONDS);pump(100);
            assertNull("The earlier Play callback cannot start recitation after capture began",Shadows.shadowOf(activity).getNextStartedService());
            assertTrue(((PersistentVoiceController)field(activity,"voiceController")).isEnabled());
        }finally{release.countDown();}
    }

    @Test public void inspectingAWordKeepsCaptureQuietAndExplicitReplayStopsTheMicrophone()throws Exception{
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO);ShadowSpeechRecognizer.setIsOnDeviceRecognitionAvailable(true);
        app.getSharedPreferences("voice_session",0).edit().putString("language","ar").putInt("provider_policy",1).commit();
        byte[] bytes=DownloadLifecycleTest.catalogFixture(app.wordAudio);
        java.io.File staged=app.wordAudio.partialFile(1);Files.write(staged.toPath(),bytes);app.wordAudio.installDownloaded(1,staged);
        ShadowMediaPlayer.setMediaInfoProvider(source->new ShadowMediaPlayer.MediaInfo(60_000,-1));
        MainActivity activity=activity();ContentStore.Word word=app.content.words("Q:1:1").get(0);
        invoke(activity,"startVoiceSession",new Class<?>[]{boolean.class},false);pump(0);
        PersistentVoiceController voice=(PersistentVoiceController)field(activity,"voiceController");assertTrue(voice.isEnabled());
        invoke(activity,"playWordAudio",new Class<?>[]{ContentStore.Word.class,boolean.class},word,false);pump(0);
        assertTrue("Opening a word meaning does not stop following",voice.isEnabled());
        assertNull("An implicit pronunciation must not start behind live capture",field(app.audio,"player"));
        invoke(activity,"playWordAudio",new Class<?>[]{ContentStore.Word.class,boolean.class},word,true);pump(0);
        assertFalse("An explicit Replay hands audio ownership back to playback",voice.isEnabled());
        assertNotNull("Explicit Replay still opens the verified local clip",field(app.audio,"player"));
    }

    @Test public void theTranslationVoiceChooserStopsCaptureBeforeAPreviewCanStart()throws Exception{
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO);ShadowSpeechRecognizer.setIsOnDeviceRecognitionAvailable(true);
        app.getSharedPreferences("voice_session",0).edit().putString("language","ar").putInt("provider_policy",1).commit();
        MainActivity activity=activity();invoke(activity,"startVoiceSession",new Class<?>[]{boolean.class},false);pump(0);
        PersistentVoiceController voice=(PersistentVoiceController)field(activity,"voiceController");assertTrue(voice.isEnabled());
        invoke(activity,"translationSettings");pump(80);
        Dialog dialog=(Dialog)field(activity,"activeDialog");
        TextView preview=findText(dialog.getWindow().getDecorView(),"Translation voice · Hear sample");assertNotNull(preview);
        assertTrue(preview.performClick());pump(0);assertFalse("The real translation preview button stops the microphone",voice.isEnabled());
    }

    @Test public void cancellingRestoreStaysCancelledButRotationPreservesThePrompt()throws Exception{
        MainActivity activity=activity();app.publishRestoreImport(app.learning.backup(),0);pump(50);
        Dialog first=(Dialog)field(activity,"restorePrompt");assertNotNull(first);assertTrue(first.isShowing());
        first.cancel();pump(0);assertNull(app.peekRestoreImportResult());
        host.pause().resume();pump(30);assertNull(field(activity,"restorePrompt"));
        app.publishRestoreImport(app.learning.backup(),0);pump(30);assertNotNull(app.peekRestoreImportResult());
        host.recreate();pump(120);activity=host.get();
        AlertDialog restored=(AlertDialog)field(activity,"restorePrompt");assertNotNull(restored);assertTrue(restored.isShowing());
        assertNotNull("A lifecycle dismiss does not count as user cancellation",app.peekRestoreImportResult());
        restored.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();pump(0);assertNull(app.peekRestoreImportResult());
    }

    @Test public void aNewerValidatedBackupIsOfferedAfterTheOlderPromptIsDismissed()throws Exception{
        MainActivity activity=activity();app.publishRestoreImport(app.learning.backup(),1);pump(50);
        AlertDialog first=(AlertDialog)field(activity,"restorePrompt");assertNotNull(first);
        app.publishRestoreImport(app.learning.backup(),2);pump(30);
        QuranApp.RestoreImportResult latest=app.peekRestoreImportResult();
        assertSame("The visible older confirmation remains until the user decides",first,field(activity,"restorePrompt"));
        first.getButton(AlertDialog.BUTTON_POSITIVE).performClick();pump(40);
        AlertDialog second=(AlertDialog)field(activity,"restorePrompt");
        assertNotNull("The newer validated file is not stranded behind a dismissed confirmation",second);
        assertNotSame(first,second);assertTrue(second.isShowing());assertSame(latest,app.peekRestoreImportResult());
        second.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();pump(10);assertNull(app.peekRestoreImportResult());
    }

    private MainActivity activity(){host=Robolectric.buildActivity(MainActivity.class);host.create().start().resume().visible();pump(200);return host.get();}
    private static void pump(long millis){Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis));}
    private static Object field(Object object,String name)throws Exception{Field f=object.getClass().getDeclaredField(name);f.setAccessible(true);return f.get(object);}
    private static void set(Object object,String name,Object value)throws Exception{Field f=object.getClass().getDeclaredField(name);f.setAccessible(true);f.set(object,value);}
    private static void invoke(Object object,String name)throws Exception{invoke(object,name,new Class<?>[0]);}
    private static void invoke(Object object,String name,Class<?>[] types,Object... args)throws Exception{Method method=object.getClass().getDeclaredMethod(name,types);method.setAccessible(true);method.invoke(object,args);}
    private static TextView findText(View view,String value){
        if(view instanceof TextView&&value.contentEquals(((TextView)view).getText()))return (TextView)view;
        if(view instanceof ViewGroup)for(int i=0;i<((ViewGroup)view).getChildCount();i++){TextView found=findText(((ViewGroup)view).getChildAt(i),value);if(found!=null)return found;}
        return null;
    }
    private static void await(DownloadLifecycleTest.Condition condition,int seconds)throws Exception{
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(seconds);
        while(!condition.ready()&&System.nanoTime()<deadline){pump(10);Thread.sleep(5);}pump(0);assertTrue(condition.ready());
    }
    private static void snapshot(View view,String name)throws Exception{
        if(view.getWidth()<1||view.getHeight()<1)return;
        Bitmap image=Bitmap.createBitmap(view.getWidth(),view.getHeight(),Bitmap.Config.ARGB_8888);view.draw(new Canvas(image));
        Path output=Path.of(System.getProperty("aaris.simulator.output","build/download-ui"));Files.createDirectories(output);
        try(java.io.OutputStream file=Files.newOutputStream(output.resolve(name))){image.compress(Bitmap.CompressFormat.PNG,100,file);}finally{image.recycle();}
    }
}

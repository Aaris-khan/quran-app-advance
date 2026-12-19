package com.aaris.quran;

import static org.junit.Assert.*;
import android.Manifest;
import android.app.AlertDialog;
import android.app.Dialog;
import android.app.Notification;
import android.app.NotificationManager;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.media.MediaPlayer;
import android.media.session.MediaSession;
import android.os.Looper;
import android.view.Choreographer;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ProgressBar;
import android.widget.TextView;
import com.aaris.quran.core.Ayah;
import java.io.ByteArrayInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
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
import org.robolectric.android.controller.ServiceController;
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
        PacedMicrophone.install();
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
        View toolbar=(View)field(activity,"wordAudioReaderButton");
        TextView value=toolbar.findViewWithTag("word-download-percent");
        assertNotNull(value);
        assertEquals(app.audioDownloads.percent()+"%",value.getText().toString());
        ProgressBar ring=toolbar.findViewWithTag("download-ring");
        assertNotNull("The active reader download spins even with a known size",ring);
        assertTrue(ring.isIndeterminate());assertTrue(ring.isShown());
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO,ring.getImportantForAccessibility());
        assertTrue(toolbar.getContentDescription().toString().contains(value.getText()));
        assertTrue(value.getWidth()<ring.getWidth());
        invoke(activity,"refreshOperationUi");pumpFrames(100);
        assertSame(ring,toolbar.findViewWithTag("download-ring"));
        assertRingFrames(ring);
        assertTrue(toolbar.performClick());pump(200);
        assertSpinner(activity,"wordAudioSpinner",true);
        assertFalse(((View)field(activity,"wordSurahButton")).isEnabled());
        assertFalse(((View)field(activity,"wordAllButton")).isEnabled());
        assertTrue(((TextView)field(activity,"wordSurahButton")).getText().toString().contains("%"));
        TextView action=(TextView)field(activity,"wordAudioPauseButton");assertTrue(action.performClick());
        await(()->!app.audioDownloads.busy(),15);pump(100);
        assertEquals("Resume word-audio download",action.getText().toString());assertTrue(action.isEnabled());
        assertTrue(((View)field(activity,"wordAllButton")).isEnabled());
        assertSpinner(activity,"operationSpinner",false);assertSpinner(activity,"wordAudioSpinner",false);
        assertNull(toolbar.findViewWithTag("word-download-percent"));
        assertNull(toolbar.findViewWithTag("download-ring"));
        assertFalse(ring.isAttachedToWindow());
        assertFalse(((android.graphics.drawable.Animatable)ring.getIndeterminateDrawable()).isRunning());
        assertFalse("Pause removes the pending frame", (Boolean)field(ring.getIndeterminateDrawable(),"framePending"));
        assertTrue(toolbar.getContentDescription().toString().contains("Paused"));
        assertEquals(32_768,app.wordAudio.partialFile(1).length());
        assertTrue(action.performClick());await(()->app.audioDownloads.snapshot().phase==DownloadProgress.Phase.COMPLETE,15);pump(200);
        ProgressBar detail=(ProgressBar)field(activity,"wordAudioDownloadProgress");
        assertEquals(100,detail.getProgress());assertEquals(View.GONE,action.getVisibility());
        assertTrue(((TextView)field(activity,"wordAudioDownloadStatus")).getText().toString().contains("ready offline"));
        assertSpinner(activity,"wordAudioSpinner",false);assertSpinner(activity,"operationSpinner",false);
        assertTrue(app.wordAudio.installedSurah(1));
        assertEquals(View.GONE,((View)field(activity,"operationBanner")).getVisibility());
    }

    private static Bitmap ringFrame(ProgressBar ring){
        Bitmap image=Bitmap.createBitmap(ring.getWidth(),ring.getHeight(),Bitmap.Config.ARGB_8888);
        ring.draw(new Canvas(image));
        int solid=0;
        for(int y=0;y<image.getHeight();y++)for(int x=0;x<image.getWidth();x++)
            if((image.getPixel(x,y)>>>24)>128)solid++;
        assertTrue("The download arc paints visible pixels",solid>24);
        assertEquals("Keep the percentage clear",0,image.getPixel(image.getWidth()/2,image.getHeight()/2)>>>24);
        return image;
    }
    private static void assertRingFrames(ProgressBar ring){
        boolean reduced=Glass.appearance.reducedEffects;
        try{
            Glass.appearance.reducedEffects=false;
            // ProgressBar starts an Animatable at the end of its first draw.
            ringFrame(ring).recycle();
            Bitmap first=ringFrame(ring);pumpFrames(240);Bitmap next=ringFrame(ring);
            assertEquals("The arc turns only when Android allows motion",
                    android.animation.ValueAnimator.areAnimatorsEnabled(),!first.sameAs(next));
            first.recycle();next.recycle();
            Glass.appearance.reducedEffects=true;
            Bitmap still=ringFrame(ring);pumpFrames(240);Bitmap later=ringFrame(ring);
            assertTrue("Reduced effects leaves a static visible arc",still.sameAs(later));
            still.recycle();later.recycle();
        }finally{Glass.appearance.reducedEffects=reduced;}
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
        pumpFrames(240);
        assertSpinner(activity,"operationSpinner",true);assertSpinner(activity,"wordAudioSpinner",true);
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
        app.recitationDownloads=new RecitationDownloads(app,DownloadLifecycleTest.archive(bytes),url->{
            DownloadLifecycleTest.FakeConnection c;
            if(requests.isEmpty())c=DownloadLifecycleTest.ayahResponse(bytes,body);
            else if(requests.size()==1){
                c=DownloadLifecycleTest.ayahRange(bytes,8192,bytes.length);
            }else c=DownloadLifecycleTest.ayahResponse(bytes,new ByteArrayInputStream(bytes));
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
        assertFalse(((View)field(activity,"reciterAllButton")).isEnabled());
        assertFalse(((View)field(activity,"recitationCurrentDownloadButton")).isEnabled());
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
        app.getSharedPreferences("recitation",0).edit().putBoolean("chosen",true).commit();
        MainActivity activity=activity();
        app.wordAudio.refreshSurah(1);
        Intent queued=playAyahCommand(activity,1);
        long generation=app.recitationPlaybackGeneration();
        app.recitationActive=true;app.recitationPaused=true;
        invoke(activity,"startVoiceSession",new Class<?>[]{boolean.class},false);pump(0);
        assertTrue(app.recitationPlaybackGeneration()>generation);
        Intent command=Shadows.shadowOf(app).getNextStartedService();assertNotNull(command);
        assertEquals("Starting capture requests an idempotent pause",RecitationService.PAUSE_ONLY,command.getAction());
        ServiceController<RecitationService> host=Robolectric.buildService(RecitationService.class).create();
        try{
            host.get().onStartCommand(queued,0,1);pump(100);
            assertNull(field(host.get(),"player"));assertTrue(app.recitationPaused);
            assertTrue(((PersistentVoiceController)field(activity,"voiceController")).isEnabled());
        }finally{host.destroy();}
    }

    @Test public void anotherWindowsMicCancelsQueuedAyahWithColdWordStatus()throws Exception{
        assertAnotherWindowMicCancelsPendingAyah(false);
    }

    @Test public void anotherWindowsMicCancelsQueuedAyahWithInstalledWords()throws Exception{
        assertAnotherWindowMicCancelsPendingAyah(true);
    }

    private void assertAnotherWindowMicCancelsPendingAyah(boolean wordsInstalled)throws Exception{
        enableRealFrames();
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO);ShadowSpeechRecognizer.setIsOnDeviceRecognitionAvailable(true);
        app.getSharedPreferences("voice_session",0).edit().putString("language","ar").putInt("provider_policy",1).commit();
        app.getSharedPreferences("recitation",0).edit().putString("reciter",RecitationDownloads.IDS[0]).putBoolean("chosen",true).commit();
        installRecitationFixtures(1,2);if(wordsInstalled)installAyahWordFixture(2);MainActivity first=activity();
        try(ActivityController<MainActivity> secondHost=Robolectric.buildActivity(MainActivity.class)){
            secondHost.create().start().resume().visible();pumpFrames(100);MainActivity second=secondHost.get();
            ServiceController<RecitationService> serviceHost=Robolectric.buildService(RecitationService.class).create();
            try{
                RecitationService service=serviceHost.get();startSavedRecitation(first,service,1,1);
                if(!wordsInstalled)app.wordAudio.refreshSurah(1);
                Intent queued=playAyahCommand(first,2);
                invoke(second,"startVoiceSession",new Class<?>[]{boolean.class},false);pumpFrames(30);
                PersistentVoiceController voice=(PersistentVoiceController)field(second,"voiceController");assertTrue(voice.isEnabled());
                int pauses=0;Intent pause;
                while((pause=Shadows.shadowOf(app).getNextStartedService())!=null){
                    assertEquals(RecitationService.PAUSE_ONLY,pause.getAction());service.onStartCommand(pause,0,2+pauses++);
                }
                assertTrue("Mic requests a pause of the existing recitation",pauses>0);pumpFrames(30);assertTrue(app.recitationPaused);
                service.onStartCommand(queued,0,4);pumpFrames(60);
                assertTrue("An earlier Play cannot cancel the newer capture",voice.isEnabled());
                assertEquals(1,app.recitationAyah);assertTrue(app.recitationPaused);
                assertNull(field(app.audio,"player"));
                Intent fresh=playAyahCommand(first,2);service.onStartCommand(fresh,0,5);pumpFrames(30);
                app.recitationWorker.submit(()->{}).get(10,TimeUnit.SECONDS);pumpFrames(30);
                MediaPlayer player=(MediaPlayer)field(service,"player");assertNotNull(player);Shadows.shadowOf(player).invokePreparedListener();
                assertTrue(player.isPlaying());assertEquals(2,app.recitationAyah);
                assertFalse("The later explicit Play now owns audio",voice.isEnabled());
            }finally{serviceHost.destroy();}
        }
    }

    @Test public void notificationStopCancelsQueuedAyahWithColdWordStatus()throws Exception{
        assertStopCancelsPendingAyah(false,false);
    }

    @Test public void mediaSessionStopCancelsQueuedAyahWithInstalledWords()throws Exception{
        assertStopCancelsPendingAyah(true,true);
    }

    @Test public void notificationStopCancelsQueuedAyahWithInstalledWords()throws Exception{
        assertStopCancelsPendingAyah(true,false);
    }

    private void assertStopCancelsPendingAyah(boolean wordsInstalled,boolean mediaSession)throws Exception{
        enableRealFrames();
        app.getSharedPreferences("recitation",0).edit().putString("reciter",RecitationDownloads.IDS[0]).putBoolean("chosen",true).commit();
        installRecitationFixtures(1,2);
        if(wordsInstalled)installAyahWordFixture(2);
        MainActivity activity=activity();
        ServiceController<RecitationService> serviceHost=Robolectric.buildService(RecitationService.class).create();
        boolean destroyed=false;
        try{
            RecitationService service=serviceHost.get();startSavedRecitation(activity,service,1,1);
            MediaSession.Callback controls=(MediaSession.Callback)field(field(field(service,"session"),"mCallback"),"mCallback");
            if(!wordsInstalled)app.wordAudio.refreshSurah(1);
            Intent queued=playAyahCommand(activity,2);
            if(mediaSession)controls.onStop();
            else{
                Notification notification=Shadows.shadowOf(app.getSystemService(NotificationManager.class)).getNotification(42);assertNotNull(notification);
                notification.actions[3].actionIntent.send();Intent stop=Shadows.shadowOf(app).getNextStartedService();
                assertNotNull(stop);assertEquals(RecitationService.STOP,stop.getAction());service.onStartCommand(stop,0,2);
            }
            assertNull("Explicit Stop releases the current decoder immediately",field(service,"player"));
            serviceHost.destroy();destroyed=true;pumpFrames(30);
            ServiceController<RecitationService> freshHost=Robolectric.buildService(RecitationService.class).create();
            try{
                freshHost.get().onStartCommand(queued,0,1);pumpFrames(60);
                assertFalse("Stop must reject the earlier pending ayah Play",app.recitationActive);
                assertNull(field(freshHost.get(),"player"));assertNull(field(app.audio,"player"));
                Intent fresh=playAyahCommand(activity,2);
                long generation=app.recitationPlaybackGeneration();controls.onStop();
                assertEquals("A destroyed service's late Stop callback cannot revoke newer playback",generation,app.recitationPlaybackGeneration());
                freshHost.get().onStartCommand(fresh,0,2);pumpFrames(30);
                app.recitationWorker.submit(()->{}).get(10,TimeUnit.SECONDS);pumpFrames(30);
                MediaPlayer player=(MediaPlayer)field(freshHost.get(),"player");assertNotNull(player);Shadows.shadowOf(player).invokePreparedListener();assertTrue(player.isPlaying());
            }finally{freshHost.destroy();}
        }finally{if(!destroyed)serviceHost.destroy();}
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

    @Test public void downloadingTheSelectedSurahLetsTheFirstPlayStartWithoutAnotherPicker()throws Exception{
        enableRealFrames();
        app.getSharedPreferences("recitation",0).edit().putBoolean("chosen",false)
                .putString("reciter","ar.alafasy").putString("listeningMode","ARABIC").commit();
        byte[] bytes=DownloadLifecycleTest.reciterFixture(app,1,7);
        app.recitationDownloads=new RecitationDownloads(app,DownloadLifecycleTest.archive(bytes),
                url->DownloadLifecycleTest.ayahResponse(bytes,new ByteArrayInputStream(bytes)));
        MainActivity activity=activity();
        invoke(activity,"audioControls",new Class<?>[]{Ayah.class},app.content.ayah("Q:1:1"));
        await(()->((View)field(activity,"recitationCurrentDownloadButton")).isEnabled(),10);
        assertTrue(((View)field(activity,"recitationCurrentDownloadButton")).performClick());
        await(()->!app.recitationDownloads.busy,15);
        assertTrue(app.recitationDownloads.ready("ar.alafasy",1,7));
        assertNull("Saving must not start playback",Shadows.shadowOf(app).getNextStartedService());
        ((Dialog)field(activity,"recitationControlsDialog")).dismiss();pumpFrames(100);
        host.close();host=null;pumpFrames(100);
        MainActivity reopened=activity();pumpFrames(100);
        View play=(View)((Map<?,?>)field(reopened,"readerPlayButtons")).get("Q:1:2");
        assertTrue(play.performClick());pumpFrames(45);
        assertNull(field(reopened,"recitationControlsDialog"));
        Intent request=Shadows.shadowOf(app).getNextStartedService();
        assertNotNull(request);assertEquals(RecitationService.PLAY,request.getAction());
        assertEquals(1,request.getIntExtra("surah",0));assertEquals(2,request.getIntExtra("ayah",0));
    }

    @Test public void firstPlayWithWordsInstalledStillOffersTheReciterPicker()throws Exception{
        enableRealFrames();
        app.getSharedPreferences("recitation",0).edit().putBoolean("chosen",false).commit();
        installAyahWordFixture(1);
        MainActivity activity=activity();
        assertTrue(((View)field(activity,"readerListenButton")).performClick());pumpFrames(90);
        Dialog picker=(Dialog)field(activity,"recitationControlsDialog");assertNotNull(picker);
        assertNull(field(app.audio,"player"));assertNull(Shadows.shadowOf(app).getNextStartedService());
        TextView choice=findText(picker.getWindow().getDecorView(),RecitationDownloads.NAMES[1]);
        assertNotNull(choice);assertTrue(choice.performClick());pumpFrames(90);
        picker=(Dialog)field(activity,"recitationControlsDialog");
        assertNotNull(findText(picker.getWindow().getDecorView(),"✓ Arabic only"));
        assertNotNull(findText(picker.getWindow().getDecorView(),"Urdu only"));
        TextView both=findText(picker.getWindow().getDecorView(),"Arabic + Urdu");
        assertNotNull(both);assertTrue(both.performClick());pumpFrames(90);
        picker=(Dialog)field(activity,"recitationControlsDialog");
        assertNotNull(findText(picker.getWindow().getDecorView(),"✓ Arabic + Urdu"));
        snapshot(picker.getWindow().getDecorView(),"listening-both.png");
        assertEquals("BOTH",app.getSharedPreferences("recitation",0).getString("listeningMode",""));
        assertNull("Selecting a mode must not start downloads",Shadows.shadowOf(app).getNextStartedService());
        TextView listen=findText(picker.getWindow().getDecorView(),"Listen from 1:1");
        assertNotNull(listen);assertTrue(listen.performClick());pumpFrames(45);
        Intent play=Shadows.shadowOf(app).getNextStartedService();assertNotNull(play);
        assertEquals(RecitationService.PLAY,play.getAction());
        assertEquals("ar.husary",app.getSharedPreferences("recitation",0).getString("reciter",""));
        assertNull(field(app.audio,"player"));
    }

    @Test public void switchingModePreservesTheTappedAyahWhileAnotherSurahIsPaused()throws Exception{
        enableRealFrames();
        MainActivity activity=activity();
        app.recitationActive=true;app.recitationPaused=true;app.recitationSurah=1;app.recitationAyah=3;
        invoke(activity,"audioControls",new Class<?>[]{Ayah.class},app.content.ayah("Q:2:255"));
        pumpFrames(90);
        Dialog picker=(Dialog)field(activity,"recitationControlsDialog");
        assertTrue(findText(picker.getWindow().getDecorView(),"Urdu only").performClick());pumpFrames(90);
        picker=(Dialog)field(activity,"recitationControlsDialog");
        assertNull(Shadows.shadowOf(app).getNextStartedService());
        TextView listen=findText(picker.getWindow().getDecorView(),"Listen from 2:255");
        assertNotNull(listen);assertTrue(listen.performClick());pumpFrames(45);
        Intent play=Shadows.shadowOf(app).getNextStartedService();assertNotNull(play);
        assertEquals(2,play.getIntExtra("surah",0));assertEquals(255,play.getIntExtra("ayah",0));
    }

    @Test public void toolbarHonorsANewlyOpenedAyahEvenWhenPausedNeighborIsVisible()throws Exception{
        enableRealFrames();
        app.getSharedPreferences("recitation",0).edit().putBoolean("chosen",true).commit();
        MainActivity activity=activity();
        app.recitationActive=true;app.recitationPaused=true;app.recitationSurah=112;app.recitationAyah=2;
        invoke(activity,"open",new Class<?>[]{int.class,int.class},112,1);pumpFrames(450);
        View play=(View)field(activity,"readerListenButton");
        assertEquals("Listen from ayah 1",play.getContentDescription());
        assertTrue(play.performClick());
        Intent request=Shadows.shadowOf(app).getNextStartedService();
        assertNotNull(request);assertEquals(RecitationService.PLAY,request.getAction());
        assertEquals(112,request.getIntExtra("surah",0));assertEquals(1,request.getIntExtra("ayah",0));
    }

    @Test public void scrollingPastPausedAudioRetargetsReaderPlayButKeepsTheBanner()throws Exception{
        enableRealFrames();
        app.getSharedPreferences("recitation",0).edit().putBoolean("chosen",true).commit();
        MainActivity activity=activity();
        app.recitationActive=true;app.recitationPaused=true;app.recitationSurah=2;app.recitationAyah=255;
        invoke(activity,"open",new Class<?>[]{int.class,int.class},2,255);pumpFrames(450);
        View play=(View)field(activity,"readerListenButton");
        assertEquals("Resume ayah 255",play.getContentDescription());
        View scroll=(View)field(activity,"readerScroll");
        scroll.scrollTo(0,0);pumpFrames(200);
        assertEquals("Listen from ayah 249",play.getContentDescription());
        View banner=(View)field(activity,"recitationBannerToggle");
        assertTrue(banner.performClick());
        Intent resume=Shadows.shadowOf(app).getNextStartedService();
        assertEquals(RecitationService.PAUSE,resume.getAction());
        assertEquals(255,resume.getIntExtra("ayah",0));
        assertTrue(play.performClick());
        Intent request=Shadows.shadowOf(app).getNextStartedService();
        assertEquals(RecitationService.PLAY,request.getAction());
        assertEquals(2,request.getIntExtra("surah",0));
        assertEquals(249,request.getIntExtra("ayah",0));
    }

    @Test public void inspectingAnotherWordCannotTalkOverRecitation()throws Exception{
        enableRealFrames();
        MainActivity activity=activity();
        installAyahWordFixture(2);
        ContentStore.Word word=app.content.words("Q:1:2").get(0);
        assertTrue(app.audio.canPlay(word));
        app.recitationActive=true;app.recitationSurah=1;app.recitationAyah=1;
        ShadowMediaPlayer.setMediaInfoProvider(source->new ShadowMediaPlayer.MediaInfo(60_000,-1));
        for(boolean buffering:new boolean[]{true,false}){
            app.recitationBuffering=buffering;
            invoke(activity,"playWordAudio",new Class<?>[]{ContentStore.Word.class,boolean.class},word,false);
            assertNull("An automatic pronunciation must not compete with the ayah",field(app.audio,"player"));
            assertEquals(1,app.recitationAyah);
        }
        app.recitationPaused=true;
        invoke(activity,"playWordAudio",new Class<?>[]{ContentStore.Word.class,boolean.class},word,false);
        assertNotNull("A paused reader can still hear a word",field(app.audio,"player"));
    }

    @Test public void fatihaPlaybackKeepsOneCardAndTheChosenReading()throws Exception{
        enableRealFrames();
        MainActivity activity=activity();
        app.recitationActive=true;app.recitationSurah=1;app.recitationAyah=1;
        invoke(activity,"open",new Class<?>[]{int.class,int.class},1,1);pumpFrames(350);
        String edition=(String)field(activity,"translationId");
        assertEquals(EasyHindiStore.ID,edition);
        View scroll=(View)field(activity,"readerScroll");
        TextView title=(TextView)field(activity,"recitationBannerLabel");
        Map<?,?> verses=(Map<?,?>)field(activity,"readerVerses");
        View previous=null;
        for(int n=1;n<=3;n++){
            String id="Q:1:"+n;
            app.recitationAyah=n;app.recitationTranslation=false;
            invoke(activity,"refreshRecitation");pumpFrames(250);
            if(previous!=null)assertNull("Previous card stayed highlighted",previous.getForeground());
            QuranText verse=(QuranText)verses.get(id);
            ViewGroup card=(ViewGroup)verse.getParent();
            TextView hindi=findText(card,app.translations.get(edition,id).text);
            assertNotNull(hindi);
            assertNotNull(card.getForeground());
            assertNull(verse.getForeground());assertNull(hindi.getForeground());
            assertTrue(verse.isActivated());assertFalse(hindi.isActivated());
            int children=card.getChildCount(),y=scroll.getScrollY();
            Rect bounds=rect(card),arabicBounds=rect(verse),hindiBounds=rect(hindi);
            String label=title.getText().toString();
            int arabicInk=verse.getCurrentTextColor(),hindiInk=hindi.getCurrentTextColor();
            if(n==1)snapshot(activity.getWindow().getDecorView(),"reader-arabic.png");
            app.recitationTranslation=true;app.recitationBuffering=true;
            invoke(activity,"refreshRecitation");pumpFrames(100);
            assertEquals("Buffering must not add a reference panel",children,card.getChildCount());
            app.recitationBuffering=false;invoke(activity,"refreshRecitation");pumpFrames(250);
            if(n==1)snapshot(activity.getWindow().getDecorView(),"reader-translation.png");
            assertEquals(edition,field(activity,"translationId"));
            assertEquals(label,title.getText().toString());
            assertEquals(children,card.getChildCount());
            assertSame(hindi,findText(card,app.translations.get(edition,id).text));
            assertNull(findText(card,app.translations.get("urdu_jalandhari",id).text));
            assertEquals(y,scroll.getScrollY());
            assertEquals(bounds,rect(card));assertEquals(arabicBounds,rect(verse));assertEquals(hindiBounds,rect(hindi));
            assertTrue("Arabic stays visible",arabicBounds.top>=rect(scroll).top);
            assertTrue("Translation clears the mic",hindiBounds.bottom<=rect((View)field(activity,"voiceDock")).top);
            assertNotNull(card.getForeground());assertNull(verse.getForeground());assertNull(hindi.getForeground());
            assertFalse(verse.isActivated());assertTrue(hindi.isActivated());
            assertNotEquals(arabicInk,verse.getCurrentTextColor());
            assertNotEquals(hindiInk,hindi.getCurrentTextColor());
            previous=card;
        }
        app.recitationPaused=true;invoke(activity,"refreshRecitation");pumpFrames(100);
        assertNotNull(previous.getForeground());
        app.recitationActive=false;invoke(activity,"refreshRecitation");pumpFrames(200);
        assertNull(previous.getForeground());
    }

    @Test @Config(qualifiers="w320dp-h640dp-mdpi")
    public void urduPlaybackNeverAddsRecordedWordingToTheSelectedEdition()throws Exception{
        enableRealFrames();
        MainActivity activity=activity();
        for(String edition:new String[]{"urdu_jalandhari","urdu_junagarhi","english_saheeh"}){
            set(activity,"translationId",edition);
            invoke(activity,"open",new Class<?>[]{int.class,int.class},73,3);pumpFrames(350);
            Map<?,?> verses=(Map<?,?>)field(activity,"readerVerses");
            app.recitationActive=true;app.recitationTranslation=true;app.recitationSurah=73;
            for(int n=3;n<=5;n++){
                String id="Q:73:"+n;
                View verse=(View)verses.get(id);
                ViewGroup card=(ViewGroup)verse.getParent();
                int children=card.getChildCount();
                TranslationStore.Entry entry=app.translations.get(edition,id);
                TextView original=findText(card,entry.text);assertNotNull(original);
                app.recitationAyah=n;invoke(activity,"refreshRecitation");pumpFrames(120);
                assertEquals(children,card.getChildCount());
                assertSame(original,findText(card,entry.text));
                assertNotNull(card.getForeground());assertNull(original.getForeground());
                assertTrue(original.isActivated());assertFalse(verse.isActivated());
                assertFalse(entry.edition.attribution().contains("snapshot-"));
                if("urdu_jalandhari".equals(edition)){
                    assertEquals(entry.edition.title+" · Tanzil Project",entry.edition.attribution());
                    assertTrue(entry.edition.version.startsWith("snapshot-"));
                }else assertTrue(entry.edition.attribution().contains(" · v"+entry.edition.version));
                assertNotNull(findText(card,entry.edition.attribution()));
                assertEquals(edition,field(activity,"translationId"));
            }
            app.recitationSurah=1;invoke(activity,"refreshRecitation");pumpFrames(100);
            for(Object item:verses.values()){
                View verse=(View)item;
                assertNull(((View)verse.getParent()).getForeground());
                assertFalse(verse.isActivated());
            }
        }
    }

    @Test public void longAyahDoesNotScrollAgainForTranslation()throws Exception{
        enableRealFrames();
        MainActivity activity=activity();
        app.recitationActive=true;app.recitationSurah=2;app.recitationAyah=282;
        invoke(activity,"open",new Class<?>[]{int.class,int.class},2,282);pumpFrames(350);
        View scroll=(View)field(activity,"readerScroll");
        View verse=(View)((Map<?,?>)field(activity,"readerVerses")).get("Q:2:282");
        assertTrue(verse.getHeight()>scroll.getHeight());
        scroll.scrollBy(0,scroll.getHeight()/2);
        int y=scroll.getScrollY();Rect position=rect(verse);
        for(boolean translating:new boolean[]{true,false,true}){
            app.recitationTranslation=translating;invoke(activity,"refreshRecitation");pumpFrames(200);
            assertEquals("Keep the reader's position through both phases and repeat",y,scroll.getScrollY());
            assertEquals(position,rect(verse));
        }
    }

    @Test public void downloadedPronunciationsNeverReplaceReaderOrAyahPlay()throws Exception{
        enableRealFrames();
        // This fixture has one recording. Keep next-ayah prefetch out of the
        // request count for replaying 1:1 from the two different Play buttons.
        app.getSharedPreferences("recitation",0).edit().putString("reciter","ar.alafasy")
                .putBoolean("chosen",true).putBoolean("continuous",false).commit();
        ShadowMediaPlayer.setMediaInfoProvider(source->new ShadowMediaPlayer.MediaInfo(60_000,-1));
        byte[] bytes=DownloadLifecycleTest.reciterFixture(app,1,1);
        List<String> requests=new CopyOnWriteArrayList<>();
        app.recitationDownloads=new RecitationDownloads(app,DownloadLifecycleTest.archive(bytes),url->{
            requests.add(url.getPath());
            return DownloadLifecycleTest.ayahResponse(bytes,new ByteArrayInputStream(bytes));
        });
        MainActivity activity=activity();
        installAyahWordFixture(1);
        View listen=(View)field(activity,"readerListenButton");
        View row=(View)((Map<?,?>)field(activity,"readerPlayButtons")).get("Q:1:1");
        for(View control:new View[]{listen,row}){
            assertNotNull(control);assertTrue(control.performClick());
            app.audioStatusWorker.submit(()->{}).get(10,TimeUnit.SECONDS);pumpFrames(45);
            app.recitationStatusWorker.submit(()->{}).get(10,TimeUnit.SECONDS);pumpFrames(45);
            assertNull("Play must never open the isolated word decoder",field(app.audio,"player"));
            Intent play=Shadows.shadowOf(app).getNextStartedService();
            assertNotNull("Request the selected reciter even when every word is installed",play);
            assertEquals(RecitationService.PLAY,play.getAction());
            assertEquals(1,play.getIntExtra("surah",0));assertEquals(1,play.getIntExtra("ayah",0));
            ServiceController<RecitationService> service=Robolectric.buildService(RecitationService.class).create();
            try{
                service.get().onStartCommand(play,0,1);pumpFrames(30);
                app.recitationWorker.submit(()->{}).get(10,TimeUnit.SECONDS);pumpFrames(60);
                MediaPlayer player=(MediaPlayer)field(service.get(),"player");assertNotNull(player);
                Shadows.shadowOf(player).invokePreparedListener();assertTrue(player.isPlaying());
                app.recitationWorker.submit(()->{}).get(10,TimeUnit.SECONDS);
                assertEquals("The second Play reuses the reciter recording",1,requests.size());
                assertTrue(requests.get(0).endsWith("/quran-ayah-128-ar-alafasy-v1/001.zip"));
                assertNull(field(app.audio,"player"));
            }finally{service.destroy();pumpFrames(30);}
        }
        ContentStore.Word word=app.content.words("Q:1:1").get(0);
        invoke(activity,"playWordAudio",new Class<?>[]{ContentStore.Word.class,boolean.class},word,false);
        MediaPlayer pronunciation=(MediaPlayer)field(app.audio,"player");assertNotNull(pronunciation);
        Shadows.shadowOf(pronunciation).invokePreparedListener();assertTrue(pronunciation.isPlaying());
        Shadows.shadowOf(pronunciation).invokeCompletionListener();pumpFrames(30);
        assertNull("A tapped word ends without advancing to the next word",field(app.audio,"player"));
        assertNull(Shadows.shadowOf(app).getNextStartedService());
    }

    @Test public void freshRecitationWithOnlyWordsInstalledHandsOffTheOtherWindowsMicrophone()throws Exception{
        enableRealFrames();
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO);
        ShadowSpeechRecognizer.setIsOnDeviceRecognitionAvailable(true);
        app.getSharedPreferences("voice_session",0).edit().putString("language","ar").putInt("provider_policy",1).commit();
        app.getSharedPreferences("recitation",0).edit().putString("reciter","ar.husary").putBoolean("chosen",true).commit();
        installRecitationFixtures(1);installAyahWordFixture(2);
        MainActivity first=activity();
        try(ActivityController<MainActivity> secondHost=Robolectric.buildActivity(MainActivity.class)){
            secondHost.create().start().resume().visible();pumpFrames(100);
            MainActivity second=secondHost.get();
            invoke(second,"startVoiceSession",new Class<?>[]{boolean.class},false);pumpFrames(30);
            PersistentVoiceController voice=(PersistentVoiceController)field(second,"voiceController");
            assertTrue("The other window owns a user-enabled microphone before fresh Play",voice.isEnabled());
            assertTrue("Verified word clips cover every word in the target ayah",app.content.words("Q:1:2").stream().allMatch(app.audio::canPlay));
            assertFalse("The target has no saved reciter track",new File(app.getFilesDir(),"recitations-v2-coordinate/ar.husary/1/2.mp3").exists());
            assertNull(Shadows.shadowOf(app).getNextStartedService());
            assertNull("No word decoder existed before the explicit action",field(app.audio,"player"));
            // A missing offline MP3 must try the reciter even when every word is installed.
            List<String> requested=new CopyOnWriteArrayList<>();
            app.recitationDownloads=new RecitationDownloads(app,url->{
                requested.add(url.getPath());throw new java.io.IOException("offline");
            });
            Intent serviceRequest=playAyahCommand(first,2);
            ServiceController<RecitationService> serviceHost=Robolectric.buildService(RecitationService.class).create();
            try{
                serviceHost.get().onStartCommand(serviceRequest,0,1);pumpFrames(60);
                app.recitationWorker.submit(()->{}).get(10,TimeUnit.SECONDS);pumpFrames(60);
                assertFalse("Explicit recitation stops the other microphone",voice.isEnabled());
                assertFalse(requested.isEmpty());assertTrue(requested.get(0).endsWith("/quran-ayah-128-ar-husary-v1/001.zip"));
                assertNull("Offline failure cannot start a word sequence",field(app.audio,"player"));
                assertTrue(Shadows.shadowOf(serviceHost.get()).isStoppedBySelf());
            }finally{serviceHost.destroy();}
        }
    }


    @Test public void explicitWordReplayHandsOffTheOtherWindowsMicrophone()throws Exception{
        enableRealFrames();
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO);
        ShadowSpeechRecognizer.setIsOnDeviceRecognitionAvailable(true);
        app.getSharedPreferences("voice_session",0).edit().putString("language","ar").putInt("provider_policy",1).commit();
        installRecitationFixtures(1);installAyahWordFixture(2);
        MainActivity first=activity();
        try(ActivityController<MainActivity> secondHost=Robolectric.buildActivity(MainActivity.class)){
            secondHost.create().start().resume().visible();pumpFrames(100);
            MainActivity second=secondHost.get();
            invoke(second,"startVoiceSession",new Class<?>[]{boolean.class},false);pumpFrames(30);
            PersistentVoiceController voice=(PersistentVoiceController)field(second,"voiceController");
            assertTrue("The other window owns a user-enabled microphone before explicit Replay",voice.isEnabled());
            ContentStore.Word word=app.content.words("Q:1:2").get(0);
            assertTrue("The requested original word has a verified local clip",app.audio.canPlay(word));
            assertNull("No word decoder existed before Replay",field(app.audio,"player"));
            invoke(first,"playWordAudio",new Class<?>[]{ContentStore.Word.class,boolean.class},word,true);pumpFrames(30);
            assertNull("An explicit isolated word does not start the reciter service",Shadows.shadowOf(app).getNextStartedService());
            MediaPlayer player=(MediaPlayer)field(app.audio,"player");
            assertNotNull("Explicit Replay opened the actual isolated-word player",player);
            Shadows.shadowOf(player).invokePreparedListener();assertTrue("The isolated original word is playing",player.isPlaying());
            System.out.println("FRESH_REPLAY_SETUP_OK actual_local_playing="+player.isPlaying()+" other_window_mic="+voice.isEnabled()+" state="+voice.state());
            System.out.flush();
            assertFalse("Explicit word Replay must stop the other window's live microphone",voice.isEnabled());
        }
    }


    @Test public void toolbarStartsAtChosenAyahAndFollowsOnlyPreparedAudioAcrossPages()throws Exception{
        enableRealFrames();
        app.getSharedPreferences("recitation",0).edit().putBoolean("chosen",true)
                .putString("reciter",RecitationDownloads.IDS[0]).putBoolean("continuous",true).putInt("repeat",1).commit();
        installSurahFixtures(2,255,256,257,258);
        MainActivity activity=activity();
        invoke(activity,"open",new Class<?>[]{int.class,int.class},2,255);pumpFrames(400);
        View play=(View)field(activity,"readerListenButton");
        assertEquals("Listen from ayah 255",play.getContentDescription());
        assertTrue(play.performClick());
        Intent start=Shadows.shadowOf(app).getNextStartedService();
        assertEquals(2,start.getIntExtra("surah",0));
        assertEquals("The page starts at 249, the selected ayah is 255",255,start.getIntExtra("ayah",0));
        ServiceController<RecitationService> serviceHost=Robolectric.buildService(RecitationService.class).create();
        try{
            RecitationService service=serviceHost.get();
            service.onStartCommand(start,0,1);
            for(int ayah=255;ayah<=258;ayah++){
                pumpFrames(60);app.recitationWorker.submit(()->{}).get(10,TimeUnit.SECONDS);pumpFrames(60);
                assertTrue(app.recitationBuffering);
                if(ayah==257)assertEquals("A pending download cannot flip the page",249,field(activity,"readerStart"));
                MediaPlayer player=(MediaPlayer)field(service,"player");assertNotNull(player);
                Shadows.shadowOf(player).invokePreparedListener();pumpFrames(350);
                assertTrue(player.isPlaying());assertEquals(ayah,app.recitationAyah);
                if(ayah==258){
                    assertEquals("Browsing elsewhere detaches follow",112,field(activity,"readerSurah"));
                    // A notification posted before the last advance must resolve at tap time.
                    Intent old=new Intent().putExtra(RecitationService.OPEN_READER,true)
                            .putExtra(RecitationService.OPEN_SURAH,2).putExtra(RecitationService.OPEN_AYAH,255);
                    invoke(activity,"onNewIntent",new Class<?>[]{Intent.class},old);pumpFrames(350);
                }
                assertEquals(ayah<257?249:257,field(activity,"readerStart"));
                QuranText verse=(QuranText)((Map<?,?>)field(activity,"readerVerses")).get("Q:2:"+ayah);
                assertNotNull(verse);
                int first=rect(verse).top+verse.getTotalPaddingTop();
                assertTrue("Opening line must be visible for "+ayah,first>=rect((View)field(activity,"readerScroll")).top
                        &&first+verse.getLayout().getLineBottom(0)<=rect((View)field(activity,"voiceDock")).top);
                assertEquals("Pause ayah "+ayah,((View)field(activity,"readerListenButton")).getContentDescription());
                Map<?,?> buttons=(Map<?,?>)field(activity,"readerPlayButtons");
                for(Map.Entry<?,?> entry:buttons.entrySet())
                    assertEquals("Only the playing ayah has a pause button",entry.getKey().equals("Q:2:"+ayah),
                            ((View)entry.getValue()).isSelected());
                if(ayah==257){invoke(activity,"open",new Class<?>[]{int.class,int.class},112,1);pumpFrames(250);}
                if(ayah<258)Shadows.shadowOf(player).invokeCompletionListener();
            }
        }finally{serviceHost.destroy();}
    }

    @Test public void aReaderPlayTapIsNotAManualScrollAndDoesNotDelayAudioFollow() throws Exception {
        enableRealFrames();
        app.getSharedPreferences("recitation",0).edit().putBoolean("chosen",true)
                .putString("reciter",RecitationDownloads.IDS[0]).commit();
        installSurahFixtures(2,255);
        MainActivity activity=activity();
        invoke(activity,"open",new Class<?>[]{int.class,int.class},2,255);
        pumpFrames(400);
        View verse=(View)((Map<?,?>)field(activity,"readerVerses")).get("Q:2:255");
        android.widget.ScrollView scroll=(android.widget.ScrollView)field(activity,"readerScroll");
        scroll.scrollBy(0,rect(verse).top-rect(scroll).bottom+100);
        View play=(View)((Map<?,?>)field(activity,"readerPlayButtons")).get("Q:2:255");
        Rect location=rect(play),viewport=rect(scroll);
        assertTrue("The real button must be on screen",viewport.contains(location.centerX(),location.centerY()));
        long now=android.os.SystemClock.uptimeMillis();
        for(int action:new int[]{android.view.MotionEvent.ACTION_DOWN,android.view.MotionEvent.ACTION_UP}){
            android.view.MotionEvent event=android.view.MotionEvent.obtain(now,now+action*55,action,
                    location.centerX()-viewport.left,location.centerY()-viewport.top,0);
            try{scroll.dispatchTouchEvent(event);}finally{event.recycle();}
        }
        pumpFrames(100);
        Intent start=Shadows.shadowOf(app).getNextStartedService();
        assertNotNull(start);assertEquals(255,start.getIntExtra("ayah",0));
        ServiceController<RecitationService> host=Robolectric.buildService(RecitationService.class).create();
        try{
            RecitationService service=host.get();
            service.onStartCommand(start,0,1);
            app.recitationWorker.submit(()->{}).get(10,TimeUnit.SECONDS);pumpFrames(60);
            MediaPlayer player=(MediaPlayer)field(service,"player");assertNotNull(player);
            Shadows.shadowOf(player).invokePreparedListener();pumpFrames(180);
            assertTrue(player.isPlaying());
            assertTrue("First Arabic line clears dock directly after a tap",
                    rect(verse).top+verse.getPaddingTop()+((QuranText)verse).getLayout().getLineBottom(0)
                            <=rect((View)field(activity,"voiceDock")).top);
            assertTrue(play.isSelected());
        }finally{host.destroy();}
    }

    private void installRecitationFixtures(int... ayahs)throws Exception{
        installSurahFixtures(1,ayahs);
    }
    private void installSurahFixtures(int surah,int... ayahs)throws Exception{
        ShadowMediaPlayer.setMediaInfoProvider(source->new ShadowMediaPlayer.MediaInfo(60_000,-1));
        File folder=new File(app.getFilesDir(),"recitations-v2-coordinate/"+RecitationDownloads.IDS[0]+"/"+surah);
        assertTrue(folder.isDirectory()||folder.mkdirs());
        for(int ayah:ayahs){
            File audio=new File(folder,ayah+".mp3");Files.write(audio.toPath(),new byte[1024]);
            Files.writeString(new File(folder,ayah+".sha256").toPath(),ContentStore.hash(audio),StandardCharsets.UTF_8);
        }
    }
    @SuppressWarnings("unchecked")
    private void installAyahWordFixture(int ayah)throws Exception{
        // Decoder bytes are synthetic; the real content provides every word identity. Only
        // this isolated application's temporary catalog changes, never the source catalog.
        List<ContentStore.Word> words=app.content.words("Q:1:"+ayah);assertFalse(words.isEmpty());
        StringBuilder rows=new StringBuilder();int offset=0;
        for(ContentStore.Word word:words){rows.append(ayah).append('\t').append(word.position).append('\t').append(offset).append("\t64\n");offset+=64;}
        byte[] index=rows.toString().getBytes(StandardCharsets.US_ASCII);File staged=app.wordAudio.partialFile(1);
        try(DataOutputStream out=new DataOutputStream(new FileOutputStream(staged))){
            out.write("AARISQW1\n".getBytes(StandardCharsets.US_ASCII));out.writeInt(index.length);out.write(index);
            for(ContentStore.Word ignored:words){out.write("OggS".getBytes(StandardCharsets.US_ASCII));out.write(new byte[60]);}
        }
        Map<Integer,QuranAudioStore.PackMeta> catalog=(Map<Integer,QuranAudioStore.PackMeta>)field(app.wordAudio,"catalog");
        catalog.put(1,new QuranAudioStore.PackMeta(1,words.size(),staged.length(),ContentStore.hash(staged),"https://fixture.invalid/001.aqp"));
        app.wordAudio.installDownloaded(1,staged);assertTrue(words.stream().allMatch(app.audio::canPlay));
    }
    private Intent playAyahCommand(MainActivity activity,int ayah)throws Exception{
        invoke(activity,"playAyah",new Class<?>[]{Ayah.class},app.content.ayah("Q:1:"+ayah));
        Intent request=Shadows.shadowOf(app).getNextStartedService();
        assertNotNull("Play goes straight to the recitation service",request);
        assertEquals(RecitationService.PLAY,request.getAction());
        assertEquals(ayah,request.getIntExtra("ayah",0));
        return request;
    }
    private void startSavedRecitation(MainActivity activity,RecitationService service,int ayah,int startId)throws Exception{
        RecitationService.command(activity,RecitationService.PLAY,1,ayah);
        Intent play=Shadows.shadowOf(app).getNextStartedService();assertNotNull(play);assertEquals(RecitationService.PLAY,play.getAction());
        service.onStartCommand(play,0,startId);pumpFrames(30);app.recitationWorker.submit(()->{}).get(10,TimeUnit.SECONDS);pumpFrames(30);
        await(()->field(service,"player")!=null||Shadows.shadowOf(service).isStoppedBySelf(),10);
        MediaPlayer player=(MediaPlayer)field(service,"player");
        assertNotNull("Saved recitation must prepare: "+org.robolectric.shadows.ShadowToast.getTextOfLatestToast(),player);
        Shadows.shadowOf(player).invokePreparedListener();assertTrue(player.isPlaying());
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

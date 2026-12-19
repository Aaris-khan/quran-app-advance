package com.aaris.quran;

import static org.junit.Assert.*;
import android.Manifest;
import android.content.Intent;
import android.os.Bundle;
import android.os.Looper;
import android.os.SystemClock;
import android.speech.RecognitionSupport;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.text.Layout;
import android.text.Spanned;
import android.text.style.ClickableSpan;
import android.widget.TextView;
import android.view.Choreographer;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ScrollView;
import android.view.accessibility.AccessibilityNodeInfo;
import com.aaris.quran.core.Ayah;
import com.aaris.quran.core.ReadingPosition;
import com.aaris.quran.core.SourceText;
import com.aaris.quran.core.VoiceTranscript;
import com.aaris.quran.core.VoiceDispatchQueue;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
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
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowChoreographer;
import org.robolectric.shadows.ShadowSpeechRecognizer;
import org.robolectric.shadows.ShadowView;

/** Native reader geometry and actual lifecycle; provider callbacks supply text, never fake source data. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=35,application=QuranApp.class,qualifiers="w412dp-h892dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
public final class ReaderFollowTest {
    private QuranApp app;
    private final Choreographer.FrameCallback pulse=new Choreographer.FrameCallback(){
        public void doFrame(long nanos){Choreographer.getInstance().postFrameCallback(this);}
    };

    @Before public void ready() throws Exception {
        PacedMicrophone.install();
        ShadowView.setUseRealViewAnimations(true);ShadowView.setUseRealDrawTraversals(true);
        ShadowChoreographer.setPaused(true);ShadowChoreographer.setFrameDelay(Duration.ofMillis(15));
        Choreographer.getInstance().postFrameCallback(pulse);
        app=(QuranApp)RuntimeEnvironment.getApplication();AtomicBoolean loaded=new AtomicBoolean();app.ready(()->loaded.set(true));
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(90);
        while(!loaded.get()&&System.nanoTime()<deadline){pump(30);Thread.sleep(10);}
        assertTrue("Actual source stores loaded",loaded.get());assertNull(app.loadError);
        Shadows.shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO);
        ShadowSpeechRecognizer.setIsOnDeviceRecognitionAvailable(true);
        app.getSharedPreferences("voice_session",0).edit().clear().putString("language","ar").putInt("provider_policy",1).commit();
        Appearance style=Appearance.load(app);style.arabicSize=24;style.save(app);
    }

    @After public void stopFrames()throws Exception{
        Choreographer.getInstance().removeFrameCallback(pulse);
        QuranApp owned=(QuranApp)RuntimeEnvironment.getApplication();
        owned.main.removeCallbacksAndMessages(null);
        List<ExecutorService> workers=new ArrayList<>();
        for(Field field:QuranApp.class.getDeclaredFields())if(ExecutorService.class.isAssignableFrom(field.getType())){
            field.setAccessible(true);ExecutorService worker=(ExecutorService)field.get(owned);
            if(worker!=null){workers.add(worker);worker.shutdownNow();}
        }
        for(ExecutorService worker:workers)assertTrue("Test-owned source worker stopped",worker.awaitTermination(15,TimeUnit.SECONDS));
        if(owned.audio!=null)owned.audio.close();
        if(owned.hadith!=null)owned.hadith.close();
        if(owned.translations!=null)owned.translations.close();
        if(owned.content!=null)owned.content.close();
        if(owned.learning!=null)owned.learning.close();
        owned.search=null;owned.main.removeCallbacksAndMessages(null);
        // Delete only this case's disposable Application copies after their owners have stopped.
        if(Files.exists(owned.getFilesDir().toPath()))try(java.util.stream.Stream<Path> paths=Files.walk(owned.getFilesDir().toPath())){
            for(Path path:(Iterable<Path>)paths.sorted(java.util.Comparator.reverseOrder())::iterator)Files.deleteIfExists(path);
        }
    }

    private static void tapSpan(TextView text,int index) {
        Spanned spans=(Spanned)text.getText();
        spans.getSpans(0,spans.length(),ClickableSpan.class)[index].onClick(text);
    }

    @Test public void longTranslationShowsNextOpeningBeforeMovingTheVoiceAnchor() throws Exception {
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            MainActivity activity=openFocusReader(host,2,282);
            startMicrophone(activity);
            scrollToEnding(activity,282);
        }
    }

    @Test public void nextSurahCanBeSeenButIsNotMarkedBeforeItIsHeard() throws Exception {
        try (ActivityController<MainActivity> host = Robolectric.buildActivity(MainActivity.class)) {
            MainActivity activity = openFocusReader(host, 1, 7);
            startMicrophone(activity);
            QuranText active = verse(activity, "Q:1:7");
            ViewGroup card = (ViewGroup)active.getParent();
            int children = card.getChildCount();
            VoiceTranscript speech = new VoiceTranscript();
            hearLocal(activity, speech.acceptReader(1, Collections.singletonList(
                    app.content.ayah("Q:1:7").arabic), true, 100));
            pump(900);
            assertEquals("Q:1:7",field(activity,"voiceCheckpointId"));
            assertEquals(1, field(activity,"readerSurah"));
            ViewGroup opening = (ViewGroup)card.getChildAt(card.indexOfChild(active)+1);
            TextView text = (TextView)opening.getChildAt(1);
            assertEquals(app.content.ayah("Q:2:1").arabic, text.getText().toString());
            assertTrue(windowY(text)+text.getHeight() <= windowY((View)field(activity,"voiceDock")));
            invoke(activity,"stopVoice");pump(90);
            assertEquals(children,card.getChildCount());
        }
    }

    @Test @Config(qualifiers="w340dp-h640dp-mdpi")
    public void nextPageOpeningFitsAboveTheDockOnASmallPhone() throws Exception {
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            MainActivity activity=openFocusReader(host,2,8);
            startMicrophone(activity);
            scrollToEnding(activity,8);
        }
    }

    @Test @Config(qualifiers="w340dp-h640dp-mdpi")
    public void confirmedPageEndingTurnsOnceWithoutCreditingTheOpening() throws Exception {
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            MainActivity activity=openFocusReader(host,2,24);
            startMicrophone(activity);
            SpeechRecognizer request=ShadowSpeechRecognizer.getLatestSpeechRecognizer();
            QuranText heard=verse(activity,"Q:2:24");
            SourceText words=new SourceText(heard.ayah.arabic);
            VoiceTranscript speech=new VoiceTranscript();
            hearLocal(activity,speech.acceptReader(1,List.of(words.range(0,words.tokens.size()-1).text),false,100));
            pump(450);
            assertEquals(17,field(activity,"readerStart"));
            hearLocal(activity,speech.acceptReader(1,List.of(heard.ayah.arabic),false,700));
            pump(90);
            assertEquals(25,field(activity,"readerStart"));
            assertSame(request,ShadowSpeechRecognizer.getLatestSpeechRecognizer());
            assertEquals(heard.ayah.id,field(activity,"voiceAnchorId"));
            assertEquals(heard.ayah.id,field(activity,"voiceCheckpointId"));
            assertEquals(words.tokens.size(),field(field(activity,"voiceDock"),"word"));
            QuranText next=verse(activity,"Q:2:25");
            assertOpeningVisible(activity,next);
            assertEquals(-1,field(next,"voiceStart"));
            pump(500);
            assertOpeningVisible(activity,next);
            SourceText following=new SourceText(next.ayah.arabic);
            hearLocal(activity,speech.acceptReader(1,List.of(heard.ayah.arabic+" "+following.range(0,4).text),false,1400));
            pump(60);
            assertSame("First words reuse the page",next,verse(activity,next.ayah.id));
            assertEquals(4,next.voiceWord);
            assertEquals(next.ayah.id,field(activity,"voiceCheckpointId"));
        }
    }

    @Test public void backgroundSavesTheSpokenWordEvenWhenThePreviousCardIsVisible() throws Exception {
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            MainActivity activity=openFocusReader(host,55,13);
            startMicrophone(activity);
            Ayah ayah=app.content.ayah("Q:55:13");
            hearLocal(activity,new VoiceTranscript().acceptReader(1,List.of(ayah.arabic),true,200));
            pump(2300);
            app.io.submit(()->{}).get(10,TimeUnit.SECONDS);
            host.pause().stop();
            assertEquals("Visual scroll restoration uses the card above", "Q:55:12",
                    ((ReadingPosition)field(activity,"readingPosition")).anchorId);
            assertSpokenWordSaved(ayah);
        }
    }

    @Test public void delayedFirstWordSaveCannotReplaceTheEndingAfterStop() throws Exception {
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            MainActivity activity=openFocusReader(host,2,282);
            startMicrophone(activity);
            Ayah ayah=app.content.ayah("Q:2:282");
            SourceText source=new SourceText(ayah.arabic);
            int end=source.tokens.size();
            VoiceTranscript speech=new VoiceTranscript();
            CountDownLatch release=new CountDownLatch(1);
            app.io.submit(()->release.await(30,TimeUnit.SECONDS));
            try {
                hearLocal(activity,speech.acceptReader(1,List.of(source.range(end-8,end-1).text),false,100));
                hearLocal(activity,speech.acceptReader(1,List.of(source.range(end-8,end).text),true,700));
                pump(900);
                assertTrue(glide(activity).isShowingOpening());
                host.pause().stop();
                assertSpokenWordSaved(ayah);
            } finally {
                release.countDown();
                app.io.submit(()->{}).get(10,TimeUnit.SECONDS);
            }
            assertSpokenWordSaved(ayah);
        }
    }

    private void assertSpokenWordSaved(Ayah ayah) {
        ReadingPosition saved=app.content.readingPosition(app.learning.get("reader_anchor",""));
        assertNotNull(saved);
        assertEquals(ayah.id,app.learning.get("position",""));
        assertEquals(ayah.id,saved.anchorId);
        SourceText source=new SourceText(ayah.arabic);
        assertEquals("Bookmark retains the last accepted word",source.tokens.get(source.tokens.size()-1).start,saved.codePoint);
    }

    @Test public void pageEndYieldsToTouchAndSavesOnlyTheHeardSourceOnPause() throws Exception {
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            MainActivity activity=openFocusReader(host,2,8);
            startMicrophone(activity);
            ScrollView scroll=(ScrollView)field(activity,"readerScroll");
            Ayah ayah=app.content.ayah("Q:2:8");
            touch(scroll,MotionEvent.ACTION_DOWN);
            hearLocal(activity,new VoiceTranscript().acceptReader(1,List.of(ayah.arabic),true,200));
            touch(scroll,MotionEvent.ACTION_UP);
            pump(3200);
            assertEquals(1,field(activity,"readerStart"));
            assertEquals("",field(activity,"voiceCheckpointId"));
            pump(1300);
            assertEquals(9,field(activity,"readerStart"));
            assertOpeningVisible(activity,verse(activity,"Q:2:9"));
            app.io.submit(()->{}).get(10,TimeUnit.SECONDS);
            host.pause().stop();
            assertEquals(ayah.id,app.learning.get("position",""));
            ReadingPosition saved=app.content.readingPosition(app.learning.get("reader_anchor",""));
            assertEquals(ayah.id,saved.anchorId);
            SourceText source=new SourceText(ayah.arabic);
            assertEquals(source.tokens.get(source.tokens.size()-1).start,saved.codePoint);
        }
    }

    @Test @Config(qualifiers="w360dp-h640dp-mdpi")
    public void largeArabicFitsAboveNavigationAndMicWithoutFocusMode() throws Exception {
        Appearance style=Appearance.load(app);style.arabicSize=34;style.save(app);
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            host.create().start().resume().visible();pump(450);
            MainActivity activity=host.get();
            invoke(activity,"open",new Class<?>[]{int.class,int.class},2,282);pump(450);
            startMicrophone(activity);
            scrollToEnding(activity,282);
        }
    }

    @Test @Config(qualifiers="w360dp-h640dp-mdpi")
    public void aFastLineCannotLeaveItsBaselineUnderTheMicrophone() throws Exception {
        Appearance style=Appearance.load(app);style.arabicSize=34;style.save(app);
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            MainActivity activity=openFocusReader(host,2,282);
            startMicrophone(activity);
            QuranText active=verse(activity,"Q:2:282"),next=verse(activity,"Q:2:283");
            ScrollView scroll=(ScrollView)field(activity,"readerScroll");
            Layout layout=active.getLayout();
            int line=layout.getLineCount()/2;
            VoiceFollowGlide live=glide(activity);
            live.followQuran(active,layout.getLineStart(line-1),false,4,1,next,app.content.ayah("Q:2:283"));
            pump(700);
            int top=windowY(active)+active.getTotalPaddingTop();
            int bottom=windowY(scroll)+scroll.getHeight()-scroll.getPaddingBottom();
            int cut=(layout.getLineBottom(line)-layout.getLineTop(line))/3;
            scroll.scrollBy(0,top+layout.getLineBottom(line)-bottom-cut);
            assertEquals(bottom+cut,windowY(active)+active.getTotalPaddingTop()+layout.getLineBottom(line));
            live.followQuran(active,layout.getLineStart(line),false,8,4,next,app.content.ayah("Q:2:283"));
            pump(42);
            int origin=windowY(active)+active.getTotalPaddingTop();
            assertTrue("The full line is readable immediately",origin+layout.getLineBottom(line)<=bottom);
            assertTrue("No overshoot above the reader",origin+layout.getLineTop(line)>=windowY(scroll));
            assertEquals("A viewport adjustment cannot mark another verse",-1,field(next,"voiceStart"));
        }
    }

    @Test @Config(qualifiers="w360dp-h640dp-mdpi")
    public void aVisibleWordReservesTheNextWrappedLineBeforeItIsSpoken() throws Exception {
        Appearance style=Appearance.load(app);style.arabicSize=34;style.save(app);
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            MainActivity activity=openFocusReader(host,2,282);
            startMicrophone(activity);
            QuranText active=verse(activity,"Q:2:282"),next=verse(activity,"Q:2:283");
            ScrollView scroll=(ScrollView)field(activity,"readerScroll");
            Layout lines=active.getLayout();
            int line=lines.getLineCount()/2;
            VoiceFollowGlide live=glide(activity);
            live.followQuran(active,lines.getLineStart(line-1),false,40,1,next,next.ayah);
            pump(900);
            int bottom=windowY(scroll)+scroll.getHeight()-scroll.getPaddingBottom();
            scroll.scrollBy(0,windowY(active)+active.getTotalPaddingTop()+lines.getLineBottom(line)-bottom);
            int start=lines.getLineStart(line);
            active.setVoiceRangeUtf16(start,lines.getLineVisibleEnd(line),0x40338866);
            live.followQuran(active,start,false,44,4,next,next.ayah);
            pump(30);
            int origin=windowY(active)+active.getTotalPaddingTop();
            assertTrue("Keep the marked line on screen",origin+lines.getLineTop(line)>=windowY(scroll));
            assertTrue("Expose the entire next line before hearing another word",
                    origin+lines.getLineBottom(line+1)<=bottom);
            assertEquals(start,field(active,"voiceStart"));
            assertEquals(-1,field(next,"voiceStart"));
        }
    }

    @Test @Config(qualifiers="w360dp-h640dp-mdpi")
    public void continuousEndingSkipsTheLongTranslationBeforeAnyNextSpeech() throws Exception {
        Appearance style=Appearance.load(app);style.arabicSize=34;style.save(app);
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            host.create().start().resume().visible();pump(450);
            MainActivity activity=host.get();
            invoke(activity,"open",new Class<?>[]{int.class,int.class},2,282);pump(450);
            startMicrophone(activity);
            QuranText active=verse(activity,"Q:2:282"),next=verse(activity,"Q:2:283");
            SourceText source=new SourceText(active.ayah.arabic);
            int end=source.tokens.size();
            VoiceTranscript speech=new VoiceTranscript();
            hearLocal(activity,speech.acceptReader(1,List.of(source.range(end-9,end-1).text),false,100));
            pump(800);
            assertEquals(end-1,active.voiceWord);
            ScrollView scroll=(ScrollView)field(activity,"readerScroll");
            int bottom=windowY(scroll)+scroll.getHeight()-scroll.getPaddingBottom();
            assertTrue("Wait until the last word",windowY(next)>bottom);
            String ending=source.range(end-9,end).text;
            hearLocal(activity,speech.acceptReader(1,List.of(ending),false,900));
            pump(75);
            assertEquals(end,active.voiceWord);
            assertEquals(active.ayah.id,field(activity,"voiceAnchorId"));
            assertEquals(active.ayah.id,field(activity,"voiceCheckpointId"));
            assertEquals(-1,field(next,"voiceStart"));
            assertOpeningVisible(activity,next);
            pump(1200);
            assertOpeningVisible(activity,next);
            VoiceDockLayoutTest.snapshot(activity,"live-handoff-2-283.png");
            SourceText following=new SourceText(next.ayah.arabic);
            hearLocal(activity,speech.acceptReader(1,List.of(ending+" "+following.range(0,4).text),false,2300));
            pump(60);
            assertEquals(next.ayah.id,field(activity,"voiceCheckpointId"));
            assertEquals(4,next.voiceWord);
            assertEquals(-1,field(active,"voiceStart"));
        }
    }

    @Test @Config(qualifiers="w360dp-h640dp-mdpi")
    public void unchangedFinalConfirmsAnIsolatedEndingWithoutAnotherWord() throws Exception {
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            MainActivity activity=openFocusReader(host,2,282);
            startMicrophone(activity);
            VoiceTranscript speech=new VoiceTranscript();
            QuranText active=verse(activity,"Q:2:282"),next=verse(activity,"Q:2:283");
            SourceText source=new SourceText(active.ayah.arabic);
            int n=source.tokens.size();
            String tail=source.range(n-6,n).text;
            hearLocal(activity,speech.acceptReader(1,List.of(tail),false,100));
            pump(800);
            assertEquals(n,active.voiceWord);
            assertFalse("First fragment only locates the ending",glide(activity).isShowingOpening());
            hearLocal(activity,speech.acceptReader(1,List.of(tail),true,900));
            pump(90);
            assertOpeningVisible(activity,next);
            assertEquals(active.ayah.id,field(activity,"voiceAnchorId"));
            assertEquals(-1,field(next,"voiceStart"));
        }
    }

    @Test @Config(qualifiers="w360dp-h640dp-mdpi")
    public void slowLookupKeepsTheEndingAheadOfTheNextShortPartial() throws Exception {
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            MainActivity activity=openFocusReader(host,2,282);
            startMicrophone(activity);
            QuranText active=verse(activity,"Q:2:282"),next=verse(activity,"Q:2:283");
            SourceText source=new SourceText(active.ayah.arabic);
            int n=source.tokens.size();
            String tail=source.range(n-6,n).text;
            String opening=new SourceText(next.ayah.arabic).range(0,1).text;
            VoiceTranscript speech=new VoiceTranscript();
            VoiceDispatchQueue queue=(VoiceDispatchQueue)field(activity,"voiceDispatchQueue");
            PersistentVoiceController.Listener listener=(PersistentVoiceController.Listener)field(voice(activity),"listener");
            CountDownLatch release=new CountDownLatch(1);
            ((ExecutorService)field(activity,"voiceWorker")).submit(()->release.await(30,TimeUnit.SECONDS));
            try {
                listener.onTranscript(speech.acceptReader(1,List.of(tail),false,100));
                pump(60);
                assertTrue("The provisional lookup owns the worker",queue.isBusy());
                listener.onTranscript(speech.acceptReader(1,List.of(tail),true,450));
                listener.onTranscript(speech.acceptReader(2,List.of(opening),false,700));
            } finally {
                release.countDown();
            }
            for(int i=0;i<12&&(queue.hasPending()||queue.isBusy());i++){pump(15);worker(activity);}
            pump(150);
            assertFalse(queue.hasPending()||queue.isBusy());
            assertTrue("A short new partial cannot erase the previous committed ending",glide(activity).isShowingOpening());
            assertOpeningVisible(activity,next);
            assertEquals(active.ayah.id,field(activity,"voiceAnchorId"));
            assertEquals(-1,field(next,"voiceStart"));
        }
    }

    private static void assertOpeningVisible(MainActivity activity,QuranText next) throws Exception {
        ScrollView scroll=(ScrollView)field(activity,"readerScroll");
        int top=windowY(scroll)+scroll.getPaddingTop();
        int bottom=Math.min(windowY((View)field(activity,"voiceDock")),
                windowY(scroll)+scroll.getHeight()-scroll.getPaddingBottom());
        int origin=windowY(next)+next.getTotalPaddingTop()-next.getScrollY();
        assertTrue("First line remains below the header",origin>=top);
        assertTrue("Real Arabic opening clears the mic, origin "+origin+", bottom "+bottom,
                origin+next.getLayout().getLineBottom(Math.min(1,next.getLayout().getLineCount()-1))<=bottom);
    }

    @Test @Config(qualifiers="w320dp-h480dp-mdpi")
    public void compactReaderKeepsTheOpeningAboveTheMicrophone() throws Exception {
        verifyCompactOpening(34);
    }

    @Test @Config(qualifiers="w640dp-h360dp-land-mdpi")
    public void landscapeReaderKeepsTheOpeningAboveTheMicrophone() throws Exception {
        verifyCompactOpening(38);
    }

    @Test @Config(qualifiers="w568dp-h320dp-land-mdpi")
    public void shortLandscapeReaderPreservesOneFullLine() throws Exception {
        verifyCompactOpening(38);
    }

    private void verifyCompactOpening(int fontSize) throws Exception {
        Appearance style=Appearance.load(app);style.arabicSize=fontSize;style.save(app);
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            host.create().start().resume().visible();pump(450);
            MainActivity activity=host.get();
            invoke(activity,"open",new Class<?>[]{int.class,int.class},2,282);pump(450);
            startMicrophone(activity);
            ScrollView scroll=(ScrollView)field(activity,"readerScroll");
            QuranText active=verse(activity,"Q:2:282"),next=verse(activity,"Q:2:283");
            SourceText source=new SourceText(active.ayah.arabic);
            VoiceTranscript speech=new VoiceTranscript();
            int end=source.tokens.size();
            hearLocal(activity,speech.acceptReader(1,List.of(source.range(end-8,end-1).text),false,150));
            pump(600);
            hearLocal(activity,speech.acceptReader(1,List.of(source.range(end-8,end).text),true,750));
            pump(150);
            int top=windowY(scroll)+scroll.getPaddingTop();
            int bottom=Math.min(windowY((View)field(activity,"voiceDock")),
                    windowY(scroll)+scroll.getHeight()-scroll.getPaddingBottom());
            int y=windowY(next)+next.getTotalPaddingTop();
            int lineBottom=y+next.getLayout().getLineBottom(0);
            VoiceDockLayoutTest.snapshot(activity,"compact-handoff-"+scroll.getWidth()+".png");
            assertTrue("Opening "+y+".."+lineBottom+" must fit within "+top+".."+bottom,
                    y>=top&&lineBottom<=bottom);
            assertEquals(-1,field(next,"voiceStart"));
        }
    }

    private void scrollToEnding(MainActivity activity,int ayah) throws Exception {
        String id="Q:2:"+ayah,nextId="Q:2:"+(ayah+1);
        QuranText active=verse(activity,id);
        ViewGroup card=(ViewGroup)active.getParent();
        int count=card.getChildCount(),index=card.indexOfChild(active);
        View translation=card.getChildAt(index+1);
        int[] before=lineStarts(active.getLayout());
        SourceText source=new SourceText(app.content.ayah(id).arabic);
        VoiceTranscript speech=new VoiceTranscript();
        String ending=source.range(source.tokens.size()-6,source.tokens.size()).text;
        hearLocal(activity,speech.acceptReader(1,Collections.singletonList(ending),false,100));
        pump(900);
        assertEquals("Showing the next line cannot mark it read",id,field(activity,"voiceAnchorId"));
        assertEquals(id,field(activity,"voiceCheckpointId"));
        assertEquals(count+1,card.getChildCount());
        ViewGroup opening=(ViewGroup)card.getChildAt(index+1);
        TextView excerpt=(TextView)opening.getChildAt(1);
        assertEquals(app.content.ayah(nextId).arabic,excerpt.getText().toString());
        assertEquals(View.VISIBLE,opening.getVisibility());
        View mic=(View)field(activity,"voiceDock");
        TextView heard=(TextView)field(mic,"heard");
        if(ayah==282){
            int total=source.tokens.size();
            assertTrue("The counter uses source position even after a six-word partial",
                    heard.getLayout().getText().toString().contains(total+"/"+total));
        }
        ScrollView scroll=(ScrollView)field(activity,"readerScroll");
        assertTrue("Live Arabic cannot paint behind the microphone",scroll.getClipToPadding());
        assertTrue(windowY(scroll)+scroll.getHeight()-scroll.getPaddingBottom()<=windowY(mic));
        assertTrue(windowY(active)+active.voiceLineCenterY()>windowY(scroll));
        assertTrue(windowY(excerpt)>windowY(active)+active.voiceLineCenterY());
        assertTrue("The next Arabic line fits before the microphone",
                windowY(excerpt)+excerpt.getTotalPaddingTop()+excerpt.getLayout().getLineBottom(0)<=windowY(mic));
        assertTrue("The bottom of the upcoming Arabic clears the microphone",
                windowY(excerpt)+excerpt.getHeight()<=windowY(mic));
        if (ayah == 282 && scroll.getHeight() >= 700 && scroll.getWidth() >= 400)
            assertTrue("Use the spare viewport for upcoming Arabic", excerpt.getMaxLines() >= 3);
        VoiceDockLayoutTest.snapshot(activity,"live-opening-2-"+ayah+"-"+scroll.getWidth()+".png");
        assertTrue("Translation remains available",translation.isShown());
        ArrayList<String> hints=new ArrayList<>();
        glide(activity).addOpeningHints(hints);
        assertFalse("The visible next opening supplies source context for a fresh request",hints.isEmpty());
        assertTrue("No guessed or unrelated speech",app.content.ayah(nextId).arabic.startsWith(hints.get(0)));
        assertTrue(windowY(translation)>=windowY(excerpt)+excerpt.getHeight());
        assertArrayEquals(before,lineStarts(active.getLayout()));
        assertEquals(ayah==8,verse(activity,nextId)==null);
        if(ayah==282){
            SourceText next=new SourceText(app.content.ayah(nextId).arabic);
            String continuing=ending+" "+next.range(0,5).text;
            hearLocal(activity,speech.acceptReader(1,Collections.singletonList(continuing),false,1200));
            pump(60);
            QuranText arrived = verse(activity,nextId);
            assertTrue("Skip the translation before settling the incoming line",
                    windowY(arrived) + arrived.voiceLineCenterY() < windowY(mic));
            pump(440);
            assertEquals(nextId,field(activity,"voiceAnchorId"));
            assertTrue("The word counter switches with the actual highlight",
                    heard.getLayout().getText().toString().contains("5/"+next.tokens.size()));
            assertEquals(count,card.getChildCount());
            QuranText confirmed=verse(activity,nextId);
            float y=windowY(confirmed)+confirmed.voiceLineCenterY();
            assertTrue("The real line takes over the preview without overshoot",y>=windowY(scroll)&&y<windowY(mic));
        }
        invoke(activity,"stopVoice");pump(100);
        assertEquals(count,card.getChildCount());
        assertSame(translation,card.getChildAt(index+1));
        assertEquals("Stopped reading clears the counter",0,field(mic,"word"));
        assertFalse("Normal scrolling returns after capture",scroll.getClipToPadding());
        hints.clear();glide(activity).addOpeningHints(hints);
        assertTrue(hints.isEmpty());
    }

    @Test @Config(qualifiers="w360dp-h640dp-mdpi")
    public void finalWordImmediatelyRevealsACompleteNextLine() throws Exception {
        try (ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)) {
            MainActivity activity=openFocusReader(host,2,282);
            startMicrophone(activity);
            QuranText active=verse(activity,"Q:2:282"),next=verse(activity,"Q:2:283");
            ScrollView scroll=(ScrollView)field(activity,"readerScroll");
            VoiceFollowGlide live=glide(activity);
            Layout layout=active.getLayout();
            int last=layout.getLineCount()-1;
            live.followQuran(active,layout.getLineStart(last-3),false,4,3,next,next.ayah);
            pump(900);
            int bottom=windowY(scroll)+scroll.getHeight()-scroll.getPaddingBottom();
            scroll.scrollBy(0,windowY(active)+active.getTotalPaddingTop()+layout.getLineBottom(last)-bottom);
            // The final line is readable but its successor has no space yet.
            live.followQuran(active,layout.getLineStart(last),false,16,5,next,next.ayah);
            pump(90);
            ViewGroup card=(ViewGroup)active.getParent();
            ViewGroup band=(ViewGroup)card.getChildAt(card.indexOfChild(active)+1);
            TextView preview=(TextView)band.getChildAt(1);
            assertTrue("Show the first line without waiting for the full glide",
                    windowY(preview)+preview.getTotalPaddingTop()+preview.getLayout().getLineBottom(0)<=bottom);
            assertTrue(windowY(active)+active.getTotalPaddingTop()+layout.getLineTop(last)>=windowY(scroll));
            assertEquals("No advance on preview",-1,field(next,"voiceStart"));
        }
    }

    @Test public void microphoneStartsFromVisibleLinesInsideALongAyah() throws Exception {
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            MainActivity activity=openFocusReader(host,2,282);
            QuranText verse=verse(activity,"Q:2:282");
            ScrollView scroll=(ScrollView)field(activity,"readerScroll");
            Layout lines=verse.getLayout();
            int line=lines.getLineCount()/2;
            int y=windowY(verse)-windowY(scroll)+verse.getTotalPaddingTop()+lines.getLineTop(line);
            scroll.scrollBy(0,y);pump(100);
            String expected=com.aaris.quran.core.VoiceBiasHints.passagePhrases(
                    app.content.ayah("Q:2:282").arabic,lines.getLineStart(line),1).get(0);
            assertEquals(expected,verse.voiceHints(1).get(0));
            startMicrophone(activity);
            Intent request=Shadows.shadowOf(ShadowSpeechRecognizer.getLatestSpeechRecognizer()).getLastRecognizerIntent();
            assertTrue(request.getStringArrayListExtra(RecognizerIntent.EXTRA_BIASING_STRINGS).contains(expected));
            assertEquals("Hints never mark a word read","",field(activity,"voiceAnchorId"));
        }
    }

    @Test @Config(qualifiers="w380dp-h800dp-mdpi")
    public void fastWordBatchesExposeTheOpeningBeforeTheLastLine() throws Exception {
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            MainActivity activity=openFocusReader(host,2,282);
            startMicrophone(activity);
            QuranText active=verse(activity,"Q:2:282"),next=verse(activity,"Q:2:283");
            ViewGroup card=(ViewGroup)active.getParent();
            int count=card.getChildCount(),last=active.getLayout().getLineCount()-1;
            VoiceFollowGlide glide=glide(activity);
            int word=0;
            for(int line=last-4;line<=last-2;line++){
                int offset=active.getLayout().getLineStart(line);
                active.setVoiceRangeUtf16(offset,active.getLayout().getLineVisibleEnd(line),0x40338866);
                glide.followQuran(active,offset,false,word,4,next,app.content.ayah("Q:2:283"));
                word+=4;pump(180);
            }
            pump(850);
            assertEquals(count+1,card.getChildCount());
            ViewGroup band=(ViewGroup)card.getChildAt(card.indexOfChild(active)+1);
            TextView preview=(TextView)band.getChildAt(1);
            assertEquals(3,preview.getMaxLines());
            assertTrue(windowY(preview)+preview.getHeight()<=windowY((View)field(activity,"voiceDock")));
            assertTrue(windowY(active)+active.voiceLineCenterY()>windowY((View)field(activity,"readerScroll")));
            assertNull("No speech has been accepted for the next ayah",field(activity,"pendingVoiceTarget"));
            assertEquals(-1,field(next,"voiceStart"));
            invoke(activity,"resetVoiceFollowPosition");pump(100);
            assertEquals("Starting a new phrase drops the previous preview",count,card.getChildCount());
            assertEquals(-1,field(active,"voiceStart"));
        }
    }

    @Test public void aLiveSearchMicRecognizesTheChosenSurahWithoutAnotherTap() throws Exception {
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            host.create().start().resume().visible();pump(450);
            MainActivity activity=host.get();
            invoke(activity,"searchScreen");pump(100);startMicrophone(activity);
            invoke(activity,"open",new Class<?>[]{int.class,int.class},112,1);pump(350);readyProvider();
            SpeechRecognizer mic=ShadowSpeechRecognizer.getLatestSpeechRecognizer();
            ShadowSpeechRecognizer provider=Shadows.shadowOf(mic);
            QuranText chosen=verse(activity,"Q:112:1");
            assertTrue(chosen.hearsRecitation("قلهواللهاحد"));
            assertTrue(chosen.hearsRecitation("كل هو الله اهد"));
            assertFalse(chosen.hearsRecitation("سورة الاخلاص"));
            for(String text:new String[]{"قل","قل هو الله احد"}){
                Bundle partial=new Bundle();
                partial.putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION,
                        new ArrayList<>(Collections.singletonList(text)));
                provider.triggerOnPartialResults(partial);pump(350);worker(activity);pump(100);
                assertFalse("No jump back to Search during recitation",(Boolean)field(activity,"searching"));
            }
            assertSame("Keep the same live request",mic,ShadowSpeechRecognizer.getLatestSpeechRecognizer());
            assertTrue((Boolean)field(activity,"voiceFollowMode"));
            assertEquals("Q:112:1",field(activity,"voiceAnchorId"));
            assertEquals(verse(activity,"Q:112:1").length(),field(verse(activity,"Q:112:1"),"voiceEnd"));
        }
    }

    @Test public void nextRequestUsesTheMarkedWordInsideALongAyah() throws Exception {
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            MainActivity activity=openFocusReader(host,2,282);
            VoiceTap.start(activity);pump(30);
            SpeechRecognizer recognizer=(SpeechRecognizer)field(voice(activity),"recognizer");
            ShadowSpeechRecognizer provider=Shadows.shadowOf(recognizer);
            provider.triggerSupportResult(new RecognitionSupport.Builder()
                    .setInstalledOnDeviceLanguages(Collections.singletonList("ar")).build());pump(30);
            Intent first=provider.getLastRecognizerIntent();
            assertNotNull("The service received the initial listening request",first);
            provider.triggerOnReadyForSpeech(new Bundle());pump(30);
            QuranText text=verse(activity,"Q:2:282");
            SourceText source=new SourceText(app.content.ayah("Q:2:282").arabic);
            SourceText.Token word=source.tokens.get(40);
            text.setVoiceRangeCodePoints(word.start,word.end,0x40338866);
            String next=text.voiceHints(2).get(0);
            assertTrue(next.contains(source.range(40,41).text));
            assertFalse(first.getStringArrayListExtra(RecognizerIntent.EXTRA_BIASING_STRINGS).contains(next));
            assertSame("Moving the highlight never interrupts capture",first,provider.getLastRecognizerIntent());
            provider.triggerOnError(SpeechRecognizer.ERROR_NO_MATCH);pump(1000);
            Intent second=provider.getLastRecognizerIntent();
            assertNotSame(first,second);
            assertTrue("A fresh request uses current words, even far beyond the opening",
                    second.getStringArrayListExtra(RecognizerIntent.EXTRA_BIASING_STRINGS).contains(next));
            text.clearVoiceRange();
            assertFalse(text.voiceHints(2).contains(next));
            assertEquals(source.original,text.getText().toString());
        }
    }

    @Test public void longAyahSelectionSurvivesScrollingAndOnlyMovesOnAnotherTap() throws Exception {
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            MainActivity activity=openFocusReader(host,2,282);
            QuranText source=verse(activity,"Q:2:282");
            tapSpan(source,0);pump(300);
            LinkedAyahTranslation linked=(LinkedAyahTranslation)field(activity,"activeLinkedTranslation");
            assertNotNull(linked);
            String first=linked.detailsSelection().words.get(0).id;
            ScrollView scroll=(ScrollView)field(activity,"readerScroll");
            int start=scroll.getScrollY();
            scroll.scrollBy(0,scroll.getHeight());pump(100);
            assertTrue(scroll.getScrollY()>start);
            assertTrue("Scroll keeps the selected word",linked.hasSelection());
            pump(5000);
            assertEquals(first,linked.detailsSelection().words.get(0).id);
            assertEquals(View.VISIBLE,((View)field(linked,"explanation")).getVisibility());
            assertTrue((Integer)field(source,"linkedStart")>=0);
            tapSpan(source,0);tapSpan(source,0);pump(100);
            assertEquals(first,linked.detailsSelection().words.get(0).id);
            tapSpan(source,1);pump(100);
            assertNotEquals(first,linked.detailsSelection().words.get(0).id);
            TextView hindi=(TextView)field(linked,"translation");
            tapSpan(hindi,0);tapSpan(hindi,0);pump(4000);
            assertTrue("Repeated Hindi taps keep the selection",linked.hasSelection());
            tapSpan(verse(activity,"Q:2:283"),0);pump(150);
            assertFalse(linked.hasSelection());
            assertEquals(-1,field(source,"linkedStart"));
            LinkedAyahTranslation next=(LinkedAyahTranslation)field(activity,"activeLinkedTranslation");
            assertTrue(next.hasSelection());
            activity.onBackPressed();assertFalse(next.hasSelection());
        }
    }

    @Test public void cumulativePartialsMoveFatihaBeforeAnyEndpoint() throws Exception {
        checkContinuousFatiha(false);
    }

    @Test public void quietRecordingTranscriptTracksTheNextLineDespiteMisheardWords() throws Exception {
        checkContinuousFatiha(true);
    }

    private void checkContinuousFatiha(boolean recorded) throws Exception {
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            MainActivity activity=openFocusReader(host,1,1);
            startMicrophone(activity);
            ShadowSpeechRecognizer provider=Shadows.shadowOf(ShadowSpeechRecognizer.getLatestSpeechRecognizer());
            ScrollView scroll=(ScrollView)field(activity,"readerScroll");
            int startY=scroll.getScrollY();
            String phrase="";
            // Offline timestamps from the attenuated 1.5x recording. They are
            // playback positions, not measurements of Android recognition lag.
            int[] ends={600,1180,1560,3480,4340,6340,7260,7600,9580,10400,10840,11680,13920,
                    14700,15280,17640,18380,19020,19660,20320,20680,21440,22140,22340,25280};
            int count=0;
            String[] ayahs={"الحمد لله رب العالمين","الرحمن الرحيم","مالك يوم الدين",
                    "إياك نعبد وإياك نستعين",recorded?"إهدن الصراط المستقين":"اهدنا الصراط المستقيم",
                    recorded?"صراط الذين أنعمت عليهم غير المغبوب عليهم ولا الضالين":
                            "صراط الذين انعمت عليهم غير المغضوب عليهم ولا الضالين"};
            for(int n=0;n<ayahs.length;n++){
                for(String word:ayahs[n].split(" ")){
                    phrase=phrase.isEmpty()?word:phrase+" "+word;
                    Bundle partial=new Bundle();
                    partial.putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION,
                            new ArrayList<>(Collections.singletonList(phrase)));
                    if(recorded)pump(ends[count]-(count==0?0:ends[count-1])-60);
                    count++;
                    provider.triggerOnPartialResults(partial);
                    pump(15);worker(activity);pump(45);
                }
                String id="Q:1:"+(n+2);
                assertFalse((Boolean)field(activity,"voiceHeardFinal"));
                assertEquals("Latest source after "+phrase,id,field(activity,"voiceAnchorId"));
                QuranText active=verse(activity,id);
                assertEquals(app.content.ayah(id).arabic,active.getText().toString());
                if(recorded && n==4){
                    int end=(Integer)field(active,"voiceEnd");
                    assertTrue("The misheard ending cannot certify the last word",end>0 && end<active.length());
                }else assertEquals("Final spoken word highlighted before silence",active.length(),field(active,"voiceEnd"));
            }
            assertTrue("Fast partials alone scroll the page",scroll.getScrollY()>startY);
            double distance=(Double)result(glide(activity),"distanceToAnchor");
            assertTrue("Last target is inside the viewport",Math.abs(distance)<scroll.getHeight()*.58);
            if(!recorded)assertNull("Continuous reading must not build the cold corpus index",field(app,"recitationSearch"));
        }
    }

    @Test public void mergedOrAccentedSpeechPaintsTheOriginalFinalWord() throws Exception {
        for(String spoken:new String[]{"قلهواللهاحد","كل هو الله اهد"}){
            try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
                MainActivity activity=openFocusReader(host,112,1);startMicrophone(activity);
                Ayah source=app.content.ayah("Q:112:1");QuranText text=verse(activity,source.id);
                String before=text.getText().toString();int[] lines=lineStarts(text.getLayout());
                Bundle heard=new Bundle();
                heard.putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION,
                        new ArrayList<>(Collections.singletonList(spoken)));
                Shadows.shadowOf(ShadowSpeechRecognizer.getLatestSpeechRecognizer()).triggerOnResults(heard);
                pump(300);worker(activity);pump(30);
                assertEquals(spoken,((List<?>)field(activity,"voiceHypotheses")).get(0));
                assertEquals(source.id,field(activity,"voiceAnchorId"));
                assertEquals("أَحَدٌ",text.getText().subSequence((Integer)field(text,"voiceStart"),
                        (Integer)field(text,"voiceEnd")).toString());
                assertEquals(before,text.getText().toString());
                assertArrayEquals(lines,lineStarts(text.getLayout()));
                assertEquals(source.arabic,app.content.ayah(source.id).arabic);
            }
        }
    }

    @Test public void combinedRecognitionErrorsOnlyMarkTheOpenPassage() throws Exception {
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            MainActivity activity=openFocusReader(host,17,44);startMicrophone(activity);
            Ayah source=app.content.ayah("Q:17:44");QuranText text=verse(activity,source.id);
            String input="تسبحله السموت الصبع";
            hearLocal(activity,new VoiceTranscript().accept(1,Collections.singletonList(input),false,1000));
            assertEquals(source.id,field(activity,"voiceAnchorId"));
            assertEquals(source.arabic,text.getText().toString());
            assertEquals(app.content.words(source.id).get(3).arabic,
                    source.arabic.substring((int)field(text,"voiceStart"),(int)field(text,"voiceEnd")));
        }
    }

    @Test public void shortJoinedPrimaryAdvancesThroughOriginalWordsAsThePhraseGrows() throws Exception {
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            MainActivity activity=openFocusReader(host,1,2);startMicrophone(activity);
            Ayah source=app.content.ayah("Q:1:2");QuranText text=verse(activity,source.id);
            VoiceTranscript speech=new VoiceTranscript();
            String[] callbacks={"الحمدلله","الحمدلله رب","الحمدلله رب العالمين"};
            for(int i=0;i<callbacks.length;i++){
                hearLocal(activity,speech.accept(1,Collections.singletonList(callbacks[i]),false,1000+400*i));
                assertEquals(source.id,field(activity,"voiceAnchorId"));
                assertEquals(source.arabic,text.getText().toString());
                assertEquals(app.content.words(source.id).get(i+1).arabic,
                        source.arabic.substring((int)field(text,"voiceStart"),(int)field(text,"voiceEnd")));
            }
        }
    }

    @Test public void continuousProviderCanTurnBackAfterAnOrdinaryAlif() throws Exception {
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            MainActivity activity=openFocusReader(host,1,2);startMicrophone(activity);
            VoiceTranscript speech=new VoiceTranscript();
            String words="الحمد لله رب العالمين";
            hearLocal(activity,speech.accept(1,Collections.singletonList(words),false,1000));pump(300);
            assertEquals("Q:1:2",field(activity,"voiceAnchorId"));
            words+=" الرحمن الرحيم";
            hearLocal(activity,speech.accept(1,Collections.singletonList(words),false,1400));pump(300);
            assertEquals("Q:1:3",field(activity,"voiceAnchorId"));
            hearLocal(activity,speech.accept(1,Collections.singletonList(words+" الحمد لله"),false,1900));
            assertEquals("Q:1:2",field(activity,"voiceAnchorId"));
            assertEquals(-1,field(verse(activity,"Q:1:3"),"voiceStart"));
            QuranText active=verse(activity,"Q:1:2");
            assertEquals(app.content.words("Q:1:2").get(1).arabic,
                    active.getText().toString().substring((int)field(active,"voiceStart"),(int)field(active,"voiceEnd")));
        }
    }

    @Test public void earlierAyahReplacesActiveWordOnFirstDistinctivePartial() throws Exception {
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            MainActivity activity=openFocusReader(host,1,3);startMicrophone(activity);
            VoiceTranscript speech=new VoiceTranscript();
            Ayah third=app.content.ayah("Q:1:3"),second=app.content.ayah("Q:1:2");
            hearLocal(activity,speech.accept(1,Collections.singletonList(third.arabic),true,1000));pump(1500);
            assertEquals(third.id,field(activity,"voiceAnchorId"));
            int before=((ScrollView)field(activity,"readerScroll")).getScrollY();
            hearLocal(activity,speech.accept(2,Collections.singletonList("الحمد لله"),false,2500));
            assertEquals("A backward repeat needs no second callback",second.id,field(activity,"voiceAnchorId"));
            assertEquals(second.id,field(activity,"voiceCheckpointId"));
            assertEquals(-1,field(verse(activity,third.id),"voiceStart"));
            QuranText active=verse(activity,second.id);
            assertEquals(second.arabic,active.getText().toString());
            ContentStore.Word word=app.content.words(second.id).get(1);
            assertEquals(word.arabic,second.arabic.substring((int)field(active,"voiceStart"),(int)field(active,"voiceEnd")));
            pump(800);
            assertTrue("A repeat reverses the actual viewport",((ScrollView)field(activity,"readerScroll")).getScrollY()<before);
            hearLocal(activity,speech.accept(2,Collections.singletonList("الحمد لله رب العالمين"),true,3300));
            word=app.content.words(second.id).get(3);
            assertEquals("Ordinary alif stays aligned with the original small alif",word.arabic,
                    second.arabic.substring((int)field(active,"voiceStart"),(int)field(active,"voiceEnd")));
            hearLocal(activity,speech.accept(3,Collections.singletonList(third.arabic),true,3700));
            assertEquals("Continuous speech can move forward again",third.id,field(activity,"voiceAnchorId"));
        }
    }

    @Test public void rotationKeepsConfirmedOpticalSourceForTheNextAyah() throws Exception {
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            MainActivity before=openFocusReader(host,55,13);startMicrophone(before);
            Ayah active=app.content.ayah("Q:55:13"),next=app.content.ayah("Q:55:14");
            hear(before,new VoiceTranscript().accept(1,Collections.singletonList(active.arabic),true,1000));pump(5000);
            assertEquals(active.id,field(before,"voiceAnchorId"));assertSettled(glide(before));
            invoke(before,"captureReaderPosition");
            ReadingPosition visual=(ReadingPosition)field(before,"readingPosition");
            assertEquals("The actual24sp focus layout shows the previous source above the optical anchor","Q:55:12",visual.anchorId);
            PersistentVoiceController oldVoice=voice(before);

            try(ActivityController<MainActivity> replacement=recreateWithNativeFrames(host)){
                MainActivity after=replacement.get();readyProvider();
                assertNotSame(oldVoice,voice(after));assertTrue("The existing foreground microphone choice resumes",voice(after).isEnabled());
                assertEquals("Visual restoration remains independent of live recognition",visual.anchorId,((ReadingPosition)field(after,"readingPosition")).anchorId);
                hear(after,new VoiceTranscript().accept(1,Collections.singletonList(next.arabic),true,1000));pump(300);
                assertEquals("First exact next-ayah speech must not be treated as an unconfirmed distant jump",next.id,field(after,"voiceAnchorId"));
                assertEquals(next.id,field(after,"voiceCheckpointId"));
                assertEquals("Original source remains unchanged",next.arabic,verse(after,next.id).getText().toString());
            }
        }
    }

    @Test public void manualReadingPositionDoesNotRestoreAnObsoleteVoiceAnchor() throws Exception {
        for(long pausedDelay:new long[]{0,4200}){
            try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
                MainActivity before=openFocusReader(host,55,13);startMicrophone(before);
                Ayah active=app.content.ayah("Q:55:13");
                hear(before,new VoiceTranscript().accept(1,Collections.singletonList(active.arabic),true,1000));pump(5000);
                ScrollView scroll=(ScrollView)field(before,"readerScroll");
                touch(scroll,MotionEvent.ACTION_DOWN);scroll.scrollBy(0,-650);touch(scroll,MotionEvent.ACTION_UP);pump(30);
                assertEquals("The old recognition identity alone is insufficient",active.id,field(before,"voiceAnchorId"));
                assertTrue(glide(before).isYieldingToUser());
                assertTrue("Manual movement places the old word outside the reader",wordWindowY(verse(before,active.id),0)>windowY(scroll)+scroll.getHeight());
                try(ActivityController<MainActivity> replacement=recreateWithNativeFrames(host,pausedDelay)){
                    MainActivity after=replacement.get();
                    assertTrue(voice(after).isEnabled());
                    assertEquals("Recent touch or an offscreen old source must not re-arm its obsolete position","",field(after,"voiceAnchorId"));
                }
            }
        }
    }

    @Test public void longAyahTracksItsOriginalLineAndYieldsThroughTheLastManualMovement() throws Exception {
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            MainActivity activity=openFocusReader(host,2,282);startMicrophone(activity);
            Ayah source=app.content.ayah("Q:2:282");QuranText text=verse(activity,source.id);
            List<ContentStore.Word> words=app.content.words(source.id);assertTrue(words.size()>60);
            Layout layout=text.getLayout();assertNotNull(layout);assertTrue(layout.getLineCount()>10);
            int[] lines=lineStarts(layout);String original=text.getText().toString();
            VoiceFollowGlide glide=glide(activity);ScrollView scroll=(ScrollView)field(activity,"readerScroll");
            ContentStore.Word active=words.get(40);
            text.setVoiceRangeCodePoints(active.start,active.end,0x40338866);
            glide.follow((View)text.getParent(),text,text.utf16OffsetForCodePoint(words.get(38).start),true);
            glide.follow((View)text.getParent(),text,text.utf16OffsetForCodePoint(active.start));
            assertTrue("A second word before vsync preserves the pending reveal",(Boolean)field(glide,"revealTarget"));
            pump(50);
            assertTrue("The newest line comes into view without a long chase",
                    Math.abs((Double)result(glide,"distanceToAnchor"))<scroll.getHeight()*.4);
            pump(12000);assertSettled(glide);
            assertTrue("The active original word is visibly above the microphone",wordWindowY(text,active.start)>windowY(scroll)
                &&wordWindowY(text,active.start)<windowY((View)field(activity,"voiceDock")));
            assertEquals(original,text.getText().toString());assertArrayEquals("Voice paint does not rewrap the source",lines,lineStarts(text.getLayout()));

            touch(scroll,MotionEvent.ACTION_DOWN);scroll.scrollBy(0,-140);touch(scroll,MotionEvent.ACTION_UP);pump(30);
            ContentStore.Word next=words.get(43);text.setVoiceRangeCodePoints(next.start,next.end,0x40338866);
            glide.follow((View)text.getParent(),text,text.utf16OffsetForCodePoint(next.start));
            int manual=scroll.getScrollY();pump(3500);assertEquals("A pending word never fights the user's gesture",manual,scroll.getScrollY());
            scroll.scrollBy(0,-20);pump(30);manual=scroll.getScrollY();pump(3500);
            assertEquals("Later fling movement restarts the quiet interval",manual,scroll.getScrollY());
            pump(800);assertNotEquals("The pending word resumes without requiring another recognition callback",manual,scroll.getScrollY());
            pump(4000);assertSettled(glide);
            assertArrayEquals(lines,lineStarts(text.getLayout()));assertEquals(source.arabic,text.getText().toString());
            invoke(activity,"stopVoice");pump(100);int stopped=scroll.getScrollY();
            glide.follow((View)text.getParent(),text,text.utf16OffsetForCodePoint(words.get(55).start));pump(700);
            assertEquals("Mic off leaves manual position alone",stopped,scroll.getScrollY());
            assertFalse("Mic off unregisters the glide loop",(Boolean)field(glide,"posted"));
        }
    }

    @Test public void accessibilityAndKeyboardScrollingKeepTheSameUserPriority() throws Exception {
        for(int key:new int[]{-1,KeyEvent.KEYCODE_PAGE_DOWN,KeyEvent.KEYCODE_SPACE}){
            try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
                MainActivity activity=openFocusReader(host,55,13);startMicrophone(activity);
                Ayah source=app.content.ayah("Q:55:13");
                hear(activity,new VoiceTranscript().accept(1,Collections.singletonList(source.arabic),true,1000));pump(5000);
                ScrollView scroll=(ScrollView)field(activity,"readerScroll");VoiceFollowGlide glide=glide(activity);
                int before=scroll.getScrollY();
                boolean handled=key>=0
                    ?scroll.executeKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN,key))
                    :scroll.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD,null);
                assertTrue("The native reader accepts the user's scroll command",handled);
                assertTrue("Non-touch scrolling immediately yields to the user",glide.isYieldingToUser());
                pump(600);int manual=scroll.getScrollY();assertTrue("The native scroll command actually moves the reader",manual>before);
                pump(1200);assertEquals("Old voice alignment cannot undo accessibility/keyboard scrolling",manual,scroll.getScrollY());
                pump(3200);assertTrue("The retained word resumes after the last native movement and four-second pause",scroll.getScrollY()<manual);
                assertFalse(glide.isYieldingToUser());
                assertEquals(source.arabic,verse(activity,source.id).getText().toString());
            }
        }
    }

    @Test @Config(qualifiers="w320dp-h580dp-mdpi") public void firstMicPhraseUsesTheVisibleOccurrenceOfARepeatedAyah() throws Exception {
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            MainActivity activity=openFocusReader(host,55,16);
            QuranText visible=verse(activity,"Q:55:13"),previous=verse(activity,"Q:55:16");
            assertEquals(visible.ayah.arabic,previous.ayah.arabic);
            ScrollView scroll=(ScrollView)field(activity,"readerScroll");
            scroll.scrollBy(0,windowY(visible)-windowY(scroll)-12);pump(300);
            assertTrue("Hidden earlier selection "+windowY(previous)+" vs "+(windowY(scroll)+scroll.getHeight()),windowY(previous)>windowY(scroll)+scroll.getHeight()-scroll.getPaddingBottom());
            startMicrophone(activity);
            hearLocal(activity,new VoiceTranscript().acceptReader(1,Collections.singletonList(visible.ayah.arabic),false,100));
            pump(300);
            assertEquals("The hidden occurrence must not pull the reader back","Q:55:13",field(activity,"voiceAnchorId"));
            assertEquals(-1,field(previous,"voiceStart"));
        }
    }

    @Test public void dictatedLetterNamesStayAtTheSelectedOpeningAndContinueNormally() throws Exception {
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            MainActivity activity=openFocusReader(host,2,1);
            QuranText opening=verse(activity,"Q:2:1");
            String before=opening.getText().toString();
            assertTrue(opening.hearsRecitation("الف لاميم"));
            assertFalse(opening.hearsRecitation("الف لا ميم"));
            startMicrophone(activity);
            VoiceTranscript transcript=new VoiceTranscript();
            hearLocal(activity,transcript.acceptReader(1,List.of("ألف لاميم"),true,100));
            assertEquals("Q:2:1",field(activity,"voiceAnchorId"));
            assertEquals(before,opening.getText().toString());
            assertEquals("الٓمٓ",before.substring((int)field(opening,"voiceStart"),(int)field(opening,"voiceEnd")));
            hearLocal(activity,transcript.acceptReader(2,List.of("ذلك الكتاب لا ريب"),false,420));
            assertEquals("Q:2:2",field(activity,"voiceAnchorId"));
            assertEquals(-1,field(opening,"voiceStart"));
        }
    }

    @Test public void firstAyahBodyHighlightsItsOriginalWordAfterTheStoredBismillah() throws Exception {
        for(List<String> alternatives:java.util.Arrays.asList(Collections.singletonList("الرحمن"),java.util.Arrays.asList("noise الرحمن","الرحمن"))){
          try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            MainActivity activity=openFocusReader(host,55,1);startMicrophone(activity);
            Ayah source=app.content.ayah("Q:55:1");QuranText text=verse(activity,source.id);
            assertEquals("بِسْمِ ٱللَّهِ ٱلرَّحْمَٰنِ ٱلرَّحِيمِ ٱلرَّحْمَٰنُ",source.arabic);
            SourceText tokens=new SourceText(source.arabic);assertEquals(5,tokens.tokens.size());
            SourceText.Token body=tokens.tokens.get(4),header=tokens.tokens.get(2);
            String before=text.getText().toString();int[] lines=lineStarts(text.getLayout());
            Bundle heard=new Bundle();heard.putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION,new java.util.ArrayList<>(alternatives));
            Shadows.shadowOf(ShadowSpeechRecognizer.getLatestSpeechRecognizer()).triggerOnResults(heard);pump(300);worker(activity);pump(30);
            List<?> hypotheses=(List<?>)field(activity,"voiceHypotheses");
            assertFalse("The live recognizer dispatched the primary transcript for "+alternatives,hypotheses.isEmpty());
            assertEquals("Source alignment must not rewrite the actual provider's primary transcript",alternatives.get(0),hypotheses.get(0));
            assertEquals(source.id,field(activity,"voiceAnchorId"));assertEquals(source.id,field(activity,"voiceCheckpointId"));
            assertEquals("The active paint begins at the actual ayah body",text.utf16OffsetForCodePoint(body.start),field(text,"voiceStart"));
            assertEquals(text.utf16OffsetForCodePoint(body.end),field(text,"voiceEnd"));
            assertNotEquals("The repeated genitive word in Bismillah is not highlighted",text.utf16OffsetForCodePoint(header.start),field(text,"voiceStart"));
            assertEquals("ٱلرَّحْمَٰنُ",text.getText().subSequence((Integer)field(text,"voiceStart"),(Integer)field(text,"voiceEnd")).toString());
            assertEquals(before,text.getText().toString());assertArrayEquals("Paint-only following cannot rewrap the original reading layout",lines,lineStarts(text.getLayout()));
            assertEquals(source.arabic,app.content.ayah(source.id).arabic);
          }
        }
    }

    @Test public void mouseWheelScrollingKeepsTheSameUserPriority() throws Exception {
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            MainActivity activity=openFocusReader(host,55,13);startMicrophone(activity);
            Ayah source=app.content.ayah("Q:55:13");
            hear(activity,new VoiceTranscript().accept(1,Collections.singletonList(source.arabic),true,1000));pump(5000);worker(activity);
            ScrollView scroll=(ScrollView)field(activity,"readerScroll");VoiceFollowGlide glide=glide(activity);
            assertSettled(glide);int before=scroll.getScrollY();
            MotionEvent.PointerProperties pointer=new MotionEvent.PointerProperties();pointer.id=0;pointer.toolType=MotionEvent.TOOL_TYPE_MOUSE;
            MotionEvent.PointerCoords position=new MotionEvent.PointerCoords();position.x=scroll.getWidth()/2f;position.y=scroll.getHeight()/2f;
            position.setAxisValue(MotionEvent.AXIS_VSCROLL,-3f);
            long now=SystemClock.uptimeMillis();
            MotionEvent event=MotionEvent.obtain(now,now,MotionEvent.ACTION_SCROLL,1,new MotionEvent.PointerProperties[]{pointer},
                new MotionEvent.PointerCoords[]{position},0,0,1f,1f,0,0,android.view.InputDevice.SOURCE_MOUSE,0);
            boolean handled;try{handled=scroll.onGenericMotionEvent(event);}finally{event.recycle();}
            int manual=scroll.getScrollY();assertTrue("The actual native ScrollView accepts mouse-wheel input",handled);
            assertTrue("Mouse-wheel input actually moves the reader",manual>before);assertTrue(glide.isYieldingToUser());
            pump(1200);assertEquals("The previous voice target cannot undo mouse or trackpad scrolling",manual,scroll.getScrollY());
            pump(3200);assertTrue("The retained word resumes after the same four-second pause",scroll.getScrollY()<manual);
            assertFalse(glide.isYieldingToUser());assertEquals(source.arabic,verse(activity,source.id).getText().toString());
        }
    }

    private MainActivity openFocusReader(ActivityController<MainActivity> host,int surah,int number) throws Exception {
        host.create().start().resume().visible();pump(450);MainActivity activity=host.get();
        invoke(activity,"open",new Class<?>[]{int.class,int.class},surah,number);pump(450);
        View focus=description((View)field(activity,"root"),"Focus reading");assertNotNull(focus);assertTrue(focus.performClick());pump(450);
        return activity;
    }
    private static ActivityController<MainActivity> recreateWithNativeFrames(ActivityController<MainActivity> old) throws Exception {
        return recreateWithNativeFrames(old,0);
    }
    private static ActivityController<MainActivity> recreateWithNativeFrames(ActivityController<MainActivity> old,long pausedDelay) throws Exception {
        // Robolectric4.18's recreate() focuses a native window before its first vsync.
        // Use the same actual Android state/nonconfiguration handoff, then give the new window a traversal.
        Bundle saved=new Bundle();old.pause().saveInstanceState(saved).stop();
        if(pausedDelay>0){pump(pausedDelay);assertFalse("Delayed recreation can outlive the touch timer",glide(old.get()).isYieldingToUser());}
        Object retained=old.get().onRetainNonConfigurationInstance();assertNotNull(retained);old.destroy();
        ActivityController<MainActivity> next=Robolectric.buildActivity(MainActivity.class);
        Shadows.shadowOf(next.get()).setLastNonConfigurationInstance(retained);
        next.create(saved).start().resume().visible();pump(500);return next;
    }
    private static void startMicrophone(MainActivity activity) throws Exception {
        VoiceTap.start(activity);readyProvider();worker(activity);
        assertTrue(voice(activity).isEnabled());
        assertEquals(PersistentVoiceController.State.LISTENING,voice(activity).state());
    }
    private static void readyProvider(){pump(0);SpeechRecognizer recognizer=ShadowSpeechRecognizer.getLatestSpeechRecognizer();assertNotNull(recognizer);
        ShadowSpeechRecognizer provider=Shadows.shadowOf(recognizer);
        // A new phrase on the same service reuses the checked language capability.
        if(provider.getLastRecognizerIntent()==null){
            provider.triggerSupportResult(new RecognitionSupport.Builder().setInstalledOnDeviceLanguages(Collections.singletonList("ar")).build());pump(0);
        }
        // With paused native frames a pending traversal can hold the handler that
        // delivers the model reply. A real provider cannot hear speech until startListening.
        for(int frame=0;frame<8&&provider.getLastRecognizerIntent()==null;frame++)pump(15);
        assertNotNull("Reader started capture after the model reply",provider.getLastRecognizerIntent());
        provider.triggerOnReadyForSpeech(new Bundle());pump(0);}
    private static void hearLocal(MainActivity activity,VoiceTranscript.Update update)throws Exception{
        VoiceDispatchQueue queue=(VoiceDispatchQueue)field(activity,"voiceDispatchQueue");
        ((PersistentVoiceController.Listener)field(voice(activity),"listener")).onTranscript(update);
        // A worker barrier alone may run before the UI has dispatched its ticket.
        // Drain both owners on the simulated frame clock, with no extra speech.
        for(int i=0;i<8&&(queue.hasPending()||queue.isBusy());i++){pump(15);worker(activity);}
        assertFalse("The local update settled on the reader clock",queue.hasPending()||queue.isBusy());
    }
    private static void hear(MainActivity activity,VoiceTranscript.Update update) throws Exception {
        ((PersistentVoiceController.Listener)field(voice(activity),"listener")).onTranscript(update);pump(1);worker(activity);pump(30);
    }
    private static void worker(MainActivity activity) throws Exception {((ExecutorService)field(activity,"voiceWorker")).submit(()->{}).get(30,TimeUnit.SECONDS);pump(0);}
    private static PersistentVoiceController voice(MainActivity activity) throws Exception {return (PersistentVoiceController)field(activity,"voiceController");}
    private static VoiceFollowGlide glide(MainActivity activity) throws Exception {return (VoiceFollowGlide)field(activity,"readerGlide");}
    private static QuranText verse(MainActivity activity,String id) throws Exception {return (QuranText)((Map<?,?>)field(activity,"readerVerses")).get(id);}
    private static void assertSettled(VoiceFollowGlide glide) throws Exception {assertTrue("Active line/card reaches its optical anchor",Math.abs((Double)result(glide,"distanceToAnchor"))<=3);}
    private static int windowY(View view){int[] at=new int[2];view.getLocationInWindow(at);return at[1];}
    private static float wordWindowY(QuranText view,int sourceOffset){Layout layout=view.getLayout();int line=layout.getLineForOffset(view.utf16OffsetForCodePoint(sourceOffset));
        return windowY(view)+view.getTotalPaddingTop()-view.getScrollY()+(layout.getLineTop(line)+layout.getLineBottom(line))/2f;}
    private static int[] lineStarts(Layout layout){int[] starts=new int[layout.getLineCount()];for(int i=0;i<starts.length;i++)starts[i]=layout.getLineStart(i);return starts;}
    private static void touch(ScrollView scroll,int action){long now=SystemClock.uptimeMillis();MotionEvent event=MotionEvent.obtain(now,now,action,2,scroll.getHeight()/2f,0);
        try{scroll.dispatchTouchEvent(event);}finally{event.recycle();}}
    private static View description(View view,String label){if(label.contentEquals(view.getContentDescription()==null?"":view.getContentDescription()))return view;
        if(view instanceof ViewGroup){ViewGroup group=(ViewGroup)view;for(int i=0;i<group.getChildCount();i++){View found=description(group.getChildAt(i),label);if(found!=null)return found;}}return null;}
    private static void pump(long millis){if(millis==0){Shadows.shadowOf(Looper.getMainLooper()).idle();return;}
        for(long elapsed=0;elapsed<millis;elapsed+=15)Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(Math.min(15,millis-elapsed)));}
    private static Object field(Object owner,String name) throws Exception {Field f=owner.getClass().getDeclaredField(name);f.setAccessible(true);return f.get(owner);}
    private static Object result(Object owner,String name) throws Exception {Method m=owner.getClass().getDeclaredMethod(name);m.setAccessible(true);return m.invoke(owner);}
    private static void invoke(Object owner,String name) throws Exception {invoke(owner,name,new Class<?>[0]);}
    private static void invoke(Object owner,String name,Class<?>[] types,Object...args) throws Exception {Method m=owner.getClass().getDeclaredMethod(name,types);m.setAccessible(true);m.invoke(owner,args);}
}

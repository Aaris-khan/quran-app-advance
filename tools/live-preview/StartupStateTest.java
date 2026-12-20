package com.aaris.quran;

import static org.junit.Assert.*;

import android.app.Activity;
import android.app.Dialog;
import android.content.Intent;
import android.os.Bundle;
import android.os.Looper;
import android.view.View;
import android.widget.EditText;
import com.aaris.quran.core.ReadingPosition;
import com.aaris.quran.core.UnifiedQuery;
import java.lang.reflect.Field;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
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

/** Actual Activity recreation with source readiness held at a deterministic latch. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=35,application=QuranApp.class,qualifiers="w412dp-h892dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
public final class StartupStateTest {
    private QuranApp app;
    private CountDownLatch sourceReady;

    @Before public void prepareSourcesAndHoldActivityReadiness()throws Exception{
        app=(QuranApp)RuntimeEnvironment.getApplication();AtomicBoolean ready=new AtomicBoolean();app.ready(()->ready.set(true));
        await(()->ready.get()&&!app.hadithLoading,90);assertNull(app.loadError);
        // The real source stores are unchanged. Only readiness notification is held so the
        // splash/recreation order does not depend on host disk speed.
        sourceReady=new CountDownLatch(1);
        Field gate=QuranApp.class.getDeclaredField("ready");gate.setAccessible(true);gate.set(app,sourceReady);
    }

    @After public void closeTestApplication()throws Exception{
        if(sourceReady!=null)sourceReady.countDown();
        if(app==null)return;app.main.removeCallbacksAndMessages(null);
        for(Field field:QuranApp.class.getDeclaredFields())if(ExecutorService.class.isAssignableFrom(field.getType())){
            field.setAccessible(true);((ExecutorService)field.get(app)).shutdownNow();
        }
        for(Field field:QuranApp.class.getDeclaredFields())if(ExecutorService.class.isAssignableFrom(field.getType())){
            field.setAccessible(true);assertTrue("Test-owned worker stopped: "+field.getName(),((ExecutorService)field.get(app)).awaitTermination(15,TimeUnit.SECONDS));
        }
        if(app.audio!=null)app.audio.close();
        if(app.hadith!=null)app.hadith.close();if(app.translations!=null)app.translations.close();
        if(app.content!=null)app.content.close();if(app.learning!=null)app.learning.close();app.search=null;
        try(java.util.stream.Stream<java.nio.file.Path> paths=java.nio.file.Files.walk(app.getFilesDir().toPath())){
            for(java.nio.file.Path path:(Iterable<java.nio.file.Path>)paths.sorted(java.util.Comparator.reverseOrder())::iterator)java.nio.file.Files.deleteIfExists(path);
        }
    }

    @Test public void repeatedSplashRecreationPreservesSearchAndThenSavesCurrentUi()throws Exception{
        Bundle original=new Bundle();
        original.putInt("tab",2);original.putBoolean("reading",false);original.putInt("surah",2);original.putInt("start",249);
        original.putString("reader_anchor",new ReadingPosition("Q:2:249","Q:2:255",4,8,false).encode());
        original.putString("query","2:255");original.putString("hadith_query","2:255");
        original.putBoolean("search_open",true);original.putInt("search_scope",UnifiedQuery.QURAN);
        original.putStringArrayList("evidence",new ArrayList<>(Arrays.asList("Q:2:255")));
        original.putString("selection_trace","{\"Q:2:255\":{\"selection_origin\":\"RESTORED_SELECTION_WITHOUT_TRACE\"}}");
        Bundle first=saveWhileOpening(original),second=saveWhileOpening(first);
        for(Bundle saved:Arrays.asList(first,second)){
            assertEquals("2:255",saved.getString("query"));assertTrue(saved.getBoolean("search_open"));
            assertEquals(UnifiedQuery.QURAN,saved.getInt("search_scope"));assertEquals(2,saved.getInt("tab"));
            assertEquals(original.getString("reader_anchor"),saved.getString("reader_anchor"));
            assertEquals(original.getStringArrayList("evidence"),saved.getStringArrayList("evidence"));
            assertEquals(original.getString("selection_trace"),saved.getString("selection_trace"));
        }
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            host.create(second).start().resume().visible();MainActivity activity=host.get();
            assertNull(field(activity,"content"));sourceReady.countDown();
            await(()->ready(activity)&&hasSearchField(activity),30);
            EditText query=(EditText)field(activity,"searchField");assertEquals("2:255",query.getText().toString());
            assertEquals(UnifiedQuery.QURAN,field(activity,"searchScope"));
            assertTrue(((Set<?>)field(activity,"selectedEvidence")).contains("Q:2:255"));
            assertNull("The startup snapshot is consumed after validated initialization",field(activity,"pendingStartupState"));

            query.setText("1:1");
            Bundle current=new Bundle();host.pause().saveInstanceState(current).stop();
            assertEquals("Later saves must use the user's new query, not the startup snapshot","1:1",current.getString("query"));
        }
    }

    @Test public void restoringSearchShowsTheLocalizedPausedPlayerWithoutOpeningAReader()throws Exception{
        Bundle saved=new Bundle();
        saved.putBoolean("search_open",true);
        app.recitationActive=true;app.recitationPaused=true;
        app.recitationSurah=12;app.recitationAyah=4;
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            host.create(saved).start().resume().visible();MainActivity activity=host.get();
            sourceReady.countDown();
            await(()->ready(activity)&&hasSearchField(activity),30);
            View info=(View)field(activity,"recitationBannerInfo");
            assertTrue(info.isShown());
            assertTrue(info.getContentDescription().toString().contains("12:4"));
            assertEquals("तिलावत जारी रखें",((View)field(activity,"recitationBannerToggle")).getContentDescription());
            assertTrue(app.recitationPaused);
            assertNull(Shadows.shadowOf(app).getNextStartedService());
        }
    }

    @Test public void firstLaunchRotationRetainsTheStoredReaderAnchor()throws Exception{
        ReadingPosition position=new ReadingPosition("Q:2:249","Q:2:255",4,8,false);
        app.learning.setReadingPosition(position.anchorId,position.encode());
        Bundle saved=saveWhileOpening(null);
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            host.create(saved).start().resume().visible();MainActivity activity=host.get();sourceReady.countDown();
            await(()->ready(activity),30);
            assertEquals("Startup defaults must not replace the saved Surah",2,field(activity,"readerSurah"));
            assertEquals(249,field(activity,"readerStart"));
            ReadingPosition restored=(ReadingPosition)field(activity,"readingPosition");assertNotNull(restored);
            assertEquals(position.anchorId,restored.anchorId);
        }
    }

    @Test public void completedPickerAndDeferredTimerIntentKeepTheirCurrentState()throws Exception{
        String token="12345678-1234-1234-1234-123456789abc-"+"a".repeat(64);
        Bundle original=new Bundle();original.putString("pending_export",token);original.putString("query","retained query");
        Bundle saved=new Bundle();
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            host.create(original).start().resume().visible();MainActivity activity=host.get();
            assertNull(field(activity,"content"));assertEquals(token,field(activity,"pendingExport"));
            activity.onActivityResult(700,Activity.RESULT_CANCELED,null);
            activity.onNewIntent(new Intent().putExtra("open_ambient",true));
            host.pause().saveInstanceState(saved).stop();
        }
        assertNull("A completed picker must not resurrect its old staging token",saved.getString("pending_export"));
        assertTrue("An already-consumed timer intent survives the pending splash",saved.getBoolean("ambient_sheet_requested"));
        assertEquals("retained query",saved.getString("query"));
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            host.create(saved).start().resume().visible();MainActivity activity=host.get();sourceReady.countDown();
            await(()->ready(activity),30);
            assertEquals(3,field(activity,"tab"));
            Dialog dialog=(Dialog)field(activity,"activeDialog");assertNotNull(dialog);assertTrue(dialog.isShowing());
            assertNull(field(activity,"pendingExport"));
        }
    }

    @Test public void backDuringStartupExitsOnTheFirstPressAndIgnoresLateReadiness()throws Exception{
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            host.create().start().resume().visible();MainActivity activity=host.get();
            assertNull(field(activity,"content"));assertFalse(activity.isFinishing());
            activity.onBackPressed();
            assertTrue("Back on the splash must reach Android instead of consuming an unseen reader transition",activity.isFinishing());
            sourceReady.countDown();app.io.submit(()->{}).get(10,TimeUnit.SECONDS);pump(30);
            assertNull("A readiness callback must not initialize an Activity the user already left",field(activity,"content"));
        }
    }

    private Bundle saveWhileOpening(Bundle incoming)throws Exception{
        Bundle saved=new Bundle();
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            host.create(incoming).start().resume().visible();
            assertNull("The controlled startup is still showing its splash",field(host.get(),"content"));
            host.pause().saveInstanceState(saved).stop();
        }
        return saved;
    }
    private static boolean ready(MainActivity activity){try{return field(activity,"content")!=null&&field(activity,"pendingStartupState")==null;}catch(Exception e){throw new AssertionError(e);}}
    private static boolean hasSearchField(MainActivity activity){try{return field(activity,"searchField")!=null;}catch(Exception e){throw new AssertionError(e);}}
    private static Object field(Object owner,String name)throws Exception{Field field=owner.getClass().getDeclaredField(name);field.setAccessible(true);return field.get(owner);}
    private static void pump(long millis){Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis));}
    private static void await(BooleanSupplier done,int seconds)throws Exception{long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(seconds);while(!done.getAsBoolean()&&System.nanoTime()<until){pump(30);Thread.sleep(10);}assertTrue("Background source operation completed",done.getAsBoolean());}
}

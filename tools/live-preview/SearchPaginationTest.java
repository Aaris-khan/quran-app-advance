package com.aaris.quran;

import static org.junit.Assert.*;
import android.app.AlertDialog;
import android.app.Dialog;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.graphics.Rect;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ScrollView;
import android.widget.TextView;
import com.aaris.quran.core.SearchEngine;
import com.aaris.quran.core.UnifiedQuery;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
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
import org.robolectric.shadows.ShadowAlertDialog;

/** Real corpus pagination: source IDs and actual card controls, not synthetic result counts. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=35,application=QuranApp.class,qualifiers="w412dp-h892dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
public final class SearchPaginationTest {
    private static final String HADITH_QUERY="رحمة";
    private static final String QURAN_QUERY="الله";
    private QuranApp app;

    @Before public void ready() throws Exception {
        app=(QuranApp)RuntimeEnvironment.getApplication();
        AtomicBoolean ready=new AtomicBoolean();app.ready(()->ready.set(true));
        await(()->ready.get()&&!app.hadithLoading,90,"Bundled source stores became ready");
        assertNull(app.loadError);assertNotNull(app.hadithLoadError,app.hadith);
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
        if(app.audio!=null)app.audio.close();
        if(app.hadith!=null)app.hadith.close();
        if(app.translations!=null)app.translations.close();
        if(app.content!=null)app.content.close();
        if(app.learning!=null)app.learning.close();
        app.search=null;
        // Only the isolated test Application's copied source packs are removed.
        try(java.util.stream.Stream<java.nio.file.Path> paths=java.nio.file.Files.walk(app.getFilesDir().toPath())){
            for(java.nio.file.Path path:(Iterable<java.nio.file.Path>)paths.sorted(java.util.Comparator.reverseOrder())::iterator)java.nio.file.Files.deleteIfExists(path);
        }
    }

    @Test public void hadithPagesStayBoundedAndRetainSelectionAcrossMoreAndStaleControls() throws Exception {
        // An independent source-index query defines the complete IDs, without calling the
        // search or federation code under test. The current archive has 175 such records.
        Set<String> expected=literalHadithIds(HADITH_QUERY);
        assertTrue("Fixture spans more than two UI pages",expected.size()>100);
        assertTrue("One additional source page exhausts this small real fixture",expected.size()<=200);
        try(ActivityController<MainActivity> host=activity()){
            MainActivity activity=host.get();EditText query=search(activity);
            clickScope(activity,"Hadith");query.setText(HADITH_QUERY);pump(180);
            awaitPage(activity,HADITH_QUERY,1,50);
            List<String> first=hadithPage(activity,50,expected);
            assertNull(findText(root(activity),"Previous 50"));
            CheckBox firstChoice=checkboxes(root(activity)).get(0);
            firstChoice.performClick();assertTrue(firstChoice.isChecked());
            Set<String> chosen=new LinkedHashSet<>();chosen.add(first.get(0));
            assertEquals(chosen,selection(activity,"selectedHadith"));
            TextView firstNext=requireText(activity,"Next 50");
            TextView firstMore=requireText(activity,"Load remaining Hadith matches");
            assertReachableFooter(activity,firstMore);

            // Hold the real metadata queue only. A second click cannot enqueue another
            // render or advance a second page while the first page transition is busy.
            try(WorkerBlock blocked=new WorkerBlock(app.searchDetailsWorker)){
                assertTrue(firstNext.performClick());
                assertEquals(View.VISIBLE,progress(activity).getVisibility());
                Object render=field(activity,"searchRenderTask");
                assertTrue(firstNext.performClick());
                assertSame("Repeated old Next cannot replace the in-flight render",render,field(activity,"searchRenderTask"));
                assertEquals(first,hadithIds(activity));
                blocked.release();awaitPage(activity,HADITH_QUERY,51,100);
            }
            List<String> second=hadithPage(activity,50,expected);
            assertTrue("Adjacent pages contain distinct source records",Collections.disjoint(first,second));
            assertEquals("Page changes start at the top",0,scroll(activity).getScrollY());
            CheckBox secondChoice=checkboxes(root(activity)).get(0);
            secondChoice.performClick();assertTrue(secondChoice.isChecked());chosen.add(second.get(0));
            assertEquals(chosen,selection(activity,"selectedHadith"));
            Object secondRender=field(activity,"searchRenderTask");
            assertTrue(firstNext.performClick());
            assertSame("A detached Next cannot rerender the newer page",secondRender,field(activity,"searchRenderTask"));
            assertEquals(second,hadithIds(activity));
            assertEquals(View.GONE,progress(activity).getVisibility());

            assertTrue(requireText(activity,"Previous 50").performClick());awaitPage(activity,HADITH_QUERY,1,50);
            assertEquals(first,hadithPage(activity,50,expected));assertHadithSelection(activity,chosen);
            assertTrue(requireText(activity,"Next 50").performClick());awaitPage(activity,HADITH_QUERY,51,100);
            assertEquals(second,hadithPage(activity,50,expected));assertHadithSelection(activity,chosen);

            TextView previousDuringLoad=requireText(activity,"Previous 50");
            TextView more=requireText(activity,"Load remaining Hadith matches");
            assertReachableFooter(activity,more);
            scroll(activity).scrollTo(0,600);pump(40);
            int scrollBefore=scroll(activity).getScrollY();assertTrue(scrollBefore>0);
            try(WorkerBlock blocked=new WorkerBlock(app.searchWorker)){
                Object render=field(activity,"searchRenderTask");
                assertTrue(more.performClick());
                assertEquals(View.VISIBLE,progress(activity).getVisibility());
                assertTrue(previousDuringLoad.performClick());
                assertSame("Navigation cannot interrupt a source page loading",render,field(activity,"searchRenderTask"));
                assertEquals(second,hadithIds(activity));
                blocked.release();awaitPage(activity,HADITH_QUERY,51,100);
            }
            hadithPage(activity,50,expected);
            assertEquals("A same-query background update retains the current scroll position",scrollBefore,scroll(activity).getScrollY());
            assertEquals(chosen,selection(activity,"selectedHadith"));assertHadithSelection(activity,chosen);
            assertNull("The complete source page stops offering more",findText(root(activity),"Load remaining Hadith matches"));
            Object loadedRender=field(activity,"searchRenderTask");
            assertTrue(previousDuringLoad.performClick());
            assertSame("An older page version cannot move the loaded snapshot",loadedRender,field(activity,"searchRenderTask"));

            // Loading more can legitimately rerank the loaded records. Traverse the stable,
            // fully loaded snapshot from page one before asserting global unique coverage.
            assertTrue(requireText(activity,"Previous 50").performClick());awaitPage(activity,HADITH_QUERY,1,50);
            Set<String> seen=new LinkedHashSet<>();Set<String> selectedSeen=new HashSet<>();
            for(int offset=0;offset<expected.size();offset+=50){
                int end=Math.min(offset+50,expected.size());awaitPage(activity,HADITH_QUERY,offset+1,end);
                List<String> ids=hadithPage(activity,end-offset,expected);assertHadithSelection(activity,chosen);
                for(String id:ids){assertTrue("A record appears on exactly one loaded page: "+id,seen.add(id));if(chosen.contains(id))selectedSeen.add(id);}
                if(end<expected.size())assertTrue(requireText(activity,"Next 50").performClick());
                else assertNull(findText(root(activity),"Next 50"));
            }
            assertEquals("Every matching archived ID is reachable",expected,seen);
            assertEquals("Off-page selections reappear checked on their own pages",chosen,selectedSeen);

            assertSelectedHadithPreviewWhileOnlyQuranIsVisible(activity,chosen);
            clickScope(activity,"Hadith");awaitPage(activity,HADITH_QUERY,1,50);
            hadithPage(activity,50,expected);assertEquals(chosen,selection(activity,"selectedHadith"));

            // Capture a CURRENT Next and then replace the query. This specifically tests
            // generation/signal ownership, not merely a button already stale by page version.
            TextView oldNext=requireText(activity,"Next 50");
            clickScope(activity,"Quran");query.setText("25, 32");pump(180);
            await(()->"25, 32".equals(field(activity,"renderedSearchQuery"))
                &&progress(activity).getVisibility()==View.GONE&&quranIds(activity).equals(Collections.singletonList("Q:25:32")),15,"New exact reference rendered");
            Object newRender=field(activity,"searchRenderTask");
            assertTrue(oldNext.performClick());assertTrue(firstMore.performClick());pump(40);
            assertSame("Detached controls cannot start work for the previous query",newRender,field(activity,"searchRenderTask"));
            assertEquals("25, 32",query.getText().toString());assertEquals(Collections.singletonList("Q:25:32"),quranIds(activity));
            assertTrue(hadithIds(activity).isEmpty());assertTrue(selection(activity,"selectedHadith").isEmpty());
            assertEquals(View.GONE,progress(activity).getVisibility());
        }
    }

    @Test public void quranNextAndPreviousReplaceCardsAndRetainEvidenceIdentity() throws Exception {
        Set<String> expected=app.quranSearchWorker.submit(()->{
            Set<String> ids=new HashSet<>();for(SearchEngine.Result hit:app.searchIndex().search(QURAN_QUERY,6236).results)ids.add(hit.ayah.id);return ids;
        }).get(90,TimeUnit.SECONDS);
        assertTrue("Actual Quran query covers at least three full pages",expected.size()>=150);
        try(ActivityController<MainActivity> host=activity()){
            MainActivity activity=host.get();EditText query=search(activity);clickScope(activity,"Quran");query.setText(QURAN_QUERY);pump(180);
            awaitPage(activity,QURAN_QUERY,1,50);List<String> first=quranPage(activity,expected);
            String selected=first.get(0);assertTrue(evidenceControls(activity).get(selected).get(0).performClick());
            String trace=((Map<?,?>)field(activity,"selectionTrace")).get(selected).toString();
            Set<String> seen=new HashSet<>(first);
            assertTrue(requireText(activity,"Next 50").performClick());awaitPage(activity,QURAN_QUERY,51,100);
            List<String> second=quranPage(activity,expected);for(String id:second)assertTrue(seen.add(id));
            assertTrue(selection(activity,"selectedEvidence").contains(selected));
            assertTrue(requireText(activity,"Next 50").performClick());awaitPage(activity,QURAN_QUERY,101,150);
            for(String id:quranPage(activity,expected))assertTrue("Third page does not append previous source cards",seen.add(id));
            assertEquals(150,seen.size());
            assertTrue(requireText(activity,"Previous 50").performClick());awaitPage(activity,QURAN_QUERY,51,100);
            assertEquals(second,quranPage(activity,expected));
            assertTrue(requireText(activity,"Previous 50").performClick());awaitPage(activity,QURAN_QUERY,1,50);
            assertEquals(first,quranPage(activity,expected));
            assertEquals("Selected ✓",evidenceControls(activity).get(selected).get(0).getText().toString());
            assertEquals(Collections.singleton(selected),selection(activity,"selectedEvidence"));
            assertEquals("Pagination preserves the selected source's retrieval evidence",trace,((Map<?,?>)field(activity,"selectionTrace")).get(selected).toString());
        }
    }

    private void assertSelectedHadithPreviewWhileOnlyQuranIsVisible(MainActivity activity,Set<String> chosen)throws Exception{
        app.quranSearchWorker.submit(()->app.searchIndex()).get(90,TimeUnit.SECONDS);
        clickScope(activity,"Quran");
        await(()->HADITH_QUERY.equals(field(activity,"renderedSearchQuery"))
            &&Integer.valueOf(UnifiedQuery.QURAN).equals(field(activity,"renderedSearchScope"))
            &&progress(activity).getVisibility()==View.GONE&&!quranIds(activity).isEmpty(),30,"The same query rendered Quran-only cards");
        assertTrue("Selected Hadith records are all off the visible page",hadithIds(activity).isEmpty());
        assertEquals(chosen,selection(activity,"selectedHadith"));
        View share=findDescription(root(activity),"Share search results as PDF");assertNotNull(share);assertTrue(share.performClick());pump(30);
        AlertDialog chooser=ShadowAlertDialog.getLatestAlertDialog();assertNotNull(chooser);assertTrue(chooser.isShowing());
        assertEquals(2,chooser.getListView().getAdapter().getCount());
        assertEquals("Quran results",chooser.getListView().getAdapter().getItem(0));
        assertEquals("Hadith results",chooser.getListView().getAdapter().getItem(1));
        assertTrue(chooser.getListView().performItemClick(null,1,1));
        await(()->field(activity,"activeDialog") instanceof Dialog
            &&findText(((Dialog)field(activity,"activeDialog")).getWindow().getDecorView(),"Preview & compare selected records")!=null,
            15,"Selected off-page Hadith records were restored for preview");
        Dialog preview=(Dialog)field(activity,"activeDialog");assertTrue(preview.isShowing());
        View contents=preview.getWindow().getDecorView();assertNotNull(findText(contents,"Share PDF · 2 records"));
        assertTrue(findText(contents,"Preview & compare selected records").performClick());
        await(()->comparisonIds(contents).size()>=chosen.size(),15,"Comparison rendered complete selected source IDs");
        assertEquals("Hydrated records preserve exact IDs and selection order",new ArrayList<>(chosen),comparisonIds(contents));
        List<HadithStore.Record> originals=app.hadithBrowseWorker.submit(()->app.hadith.records(new ArrayList<>(chosen))).get(30,TimeUnit.SECONDS);
        for(HadithStore.Record original:originals)assertNotNull("Comparison preserves the original Arabic for "+original.id,findText(contents,original.arabic));
        assertFalse("Preview alone does not begin PDF delivery",app.researchPdfBusy.get());
        preview.dismiss();pump(30);assertNull(field(activity,"activeDialog"));
    }

    private static List<String> comparisonIds(View view){
        List<String> ids=new ArrayList<>();collectComparisonIds(view,ids);return ids;
    }
    private static void collectComparisonIds(View view,List<String> ids){
        if(view instanceof TextView){String text=((TextView)view).getText().toString();int start=text.lastIndexOf("[H:");
            if(start>=0&&text.endsWith("]"))ids.add(text.substring(start+1,text.length()-1));}
        if(view instanceof ViewGroup)for(int i=0;i<((ViewGroup)view).getChildCount();i++)collectComparisonIds(((ViewGroup)view).getChildAt(i),ids);
    }

    private Set<String> literalHadithIds(String token)throws Exception{
        return app.searchWorker.submit(()->{
            Set<String> ids=new LinkedHashSet<>();SQLiteDatabase db=(SQLiteDatabase)field(app.hadith,"db");
            try(Cursor c=db.rawQuery("SELECT h.id FROM hadith h JOIN search_token t ON t.hadith_rowid=h.rowid WHERE t.token=?",new String[]{token})){
                while(c.moveToNext())assertTrue(ids.add(c.getString(0)));
            }
            return ids;
        }).get(30,TimeUnit.SECONDS);
    }
    private static List<String> hadithPage(MainActivity activity,int size,Set<String> expected)throws Exception{
        List<String> ids=hadithIds(activity);assertEquals(size,ids.size());assertTrue(size<=50);
        assertEquals(size,new HashSet<>(ids).size());assertTrue(expected.containsAll(ids));assertTrue(quranIds(activity).isEmpty());
        assertEquals("Only this page's Hadith source cards remain attached",size,checkboxes(root(activity)).size());
        assertEquals(size,countText(root(activity),"Save shortcut"));return ids;
    }
    private static List<String> quranPage(MainActivity activity,Set<String> expected)throws Exception{
        List<String> ids=quranIds(activity);assertEquals(50,ids.size());assertEquals(50,new HashSet<>(ids).size());
        assertTrue(expected.containsAll(ids));assertTrue(hadithIds(activity).isEmpty());
        assertEquals("Only this page's Quran source cards remain attached",50,countText(root(activity),"Save shortcut"));
        assertEquals(50,evidenceControls(activity).size());return ids;
    }
    private static void assertHadithSelection(MainActivity activity,Set<String> chosen)throws Exception{
        List<String> ids=hadithIds(activity);List<CheckBox> boxes=checkboxes(root(activity));assertEquals(ids.size(),boxes.size());
        for(int i=0;i<ids.size();i++)assertEquals("Selected source ID survives replacement: "+ids.get(i),chosen.contains(ids.get(i)),boxes.get(i).isChecked());
    }
    private static void assertReachableFooter(MainActivity activity,View button)throws Exception{
        assertTrue(button.isEnabled());ScrollView viewport=scroll(activity);
        // This fixture pauses Android's frame clock; exercise the real scroll bounds
        // synchronously rather than depending on the separate animation-test harness.
        boolean smooth=viewport.isSmoothScrollingEnabled();viewport.setSmoothScrollingEnabled(false);
        try{viewport.fullScroll(View.FOCUS_DOWN);}finally{viewport.setSmoothScrollingEnabled(smooth);}pump(40);
        Rect rect=new Rect();
        assertTrue("Load remaining is reachable at the end of this page; scroll="+viewport.getScrollY()
            +", viewport="+viewport.getWidth()+"x"+viewport.getHeight()+", content="+viewport.getChildAt(0).getHeight()
            +", footer="+button.getWidth()+"x"+button.getHeight(),button.getGlobalVisibleRect(rect));
        assertTrue(rect.width()>0&&rect.height()>0);
    }
    private static void awaitPage(MainActivity activity,String query,int from,int through)throws Exception{
        String range="Showing "+from+"–"+through+" ·";
        await(()->query.equals(field(activity,"renderedSearchQuery"))&&progress(activity).getVisibility()==View.GONE
            &&((TextView)field(activity,"searchStatus")).getText().toString().startsWith(range),30,"Page "+from+"–"+through+" rendered");pump(40);
        assertFalse("Pagination did not substitute a failed-search retry",((TextView)field(activity,"searchStatus")).isClickable());
    }
    private ActivityController<MainActivity> activity(){ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class);host.create().start().resume().visible();pump(30);return host;}
    private static EditText search(MainActivity activity)throws Exception{Method m=MainActivity.class.getDeclaredMethod("searchScreen");m.setAccessible(true);m.invoke(activity);pump(30);return(EditText)field(activity,"searchField");}
    private static void clickScope(MainActivity activity,String label)throws Exception{View scope=findDescription(root(activity),label);assertNotNull(scope);assertTrue(scope.performClick());}
    private static View root(MainActivity activity)throws Exception{return(View)field(activity,"root");}
    private static View progress(MainActivity activity)throws Exception{return(View)field(activity,"searchProgress");}
    private static ScrollView scroll(MainActivity activity)throws Exception{return(ScrollView)field(activity,"activeScroll");}
    @SuppressWarnings("unchecked") private static Set<String> selection(MainActivity activity,String name)throws Exception{return new LinkedHashSet<>((Set<String>)field(activity,name));}
    @SuppressWarnings("unchecked") private static Map<String,List<TextView>> evidenceControls(MainActivity activity)throws Exception{return(Map<String,List<TextView>>)field(activity,"evidenceControls");}
    private static List<String> hadithIds(MainActivity activity)throws Exception{List<String> ids=new ArrayList<>();for(Object hit:(List<?>)field(activity,"hadithHits"))ids.add(((HadithStore.Hit)hit).record.id);return ids;}
    private static List<String> quranIds(MainActivity activity)throws Exception{List<String> ids=new ArrayList<>();for(Object hit:(List<?>)field(activity,"quranHits"))ids.add(((SearchEngine.Result)hit).ayah.id);return ids;}
    private static TextView requireText(MainActivity activity,String text)throws Exception{TextView view=findText(root(activity),text);assertNotNull("Control is available: "+text,view);return view;}
    private static List<CheckBox> checkboxes(View view){List<CheckBox> out=new ArrayList<>();collectCheckboxes(view,out);return out;}
    private static void collectCheckboxes(View view,List<CheckBox> out){if(view instanceof CheckBox&&"Select for PDF".contentEquals(((CheckBox)view).getText()))out.add((CheckBox)view);if(view instanceof ViewGroup)for(int i=0;i<((ViewGroup)view).getChildCount();i++)collectCheckboxes(((ViewGroup)view).getChildAt(i),out);}
    private static int countText(View view,String text){int count=view instanceof TextView&&text.contentEquals(((TextView)view).getText())?1:0;if(view instanceof ViewGroup)for(int i=0;i<((ViewGroup)view).getChildCount();i++)count+=countText(((ViewGroup)view).getChildAt(i),text);return count;}
    private static TextView findText(View view,String text){if(view instanceof TextView&&text.contentEquals(((TextView)view).getText()))return(TextView)view;if(view instanceof ViewGroup)for(int i=0;i<((ViewGroup)view).getChildCount();i++){TextView found=findText(((ViewGroup)view).getChildAt(i),text);if(found!=null)return found;}return null;}
    private static View findDescription(View view,String text){if(text.contentEquals(view.getContentDescription()==null?"":view.getContentDescription()))return view;if(view instanceof ViewGroup)for(int i=0;i<((ViewGroup)view).getChildCount();i++){View found=findDescription(((ViewGroup)view).getChildAt(i),text);if(found!=null)return found;}return null;}
    private static Object field(Object owner,String name)throws Exception{Field f=owner.getClass().getDeclaredField(name);f.setAccessible(true);return f.get(owner);}
    private static final class WorkerBlock implements AutoCloseable{
        final CountDownLatch exit=new CountDownLatch(1);final Future<?> future;
        WorkerBlock(ExecutorService worker)throws Exception{CountDownLatch entered=new CountDownLatch(1);future=worker.submit(()->{entered.countDown();try{exit.await(45,TimeUnit.SECONDS);}catch(InterruptedException e){Thread.currentThread().interrupt();}});assertTrue(entered.await(30,TimeUnit.SECONDS));}
        void release(){exit.countDown();}
        public void close()throws Exception{release();future.get(10,TimeUnit.SECONDS);}
    }
    private interface Condition{boolean ready()throws Exception;}
    private static void await(Condition condition,int seconds,String label)throws Exception{long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(seconds);while(!condition.ready()&&System.nanoTime()<until){pump(10);Thread.sleep(10);}assertTrue(label,condition.ready());}
    private static void pump(long millis){Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis));}
}

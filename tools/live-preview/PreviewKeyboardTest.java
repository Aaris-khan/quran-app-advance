package com.aaris.quran;

import static org.junit.Assert.*;
import android.os.Looper;
import android.view.Choreographer;
import android.widget.EditText;
import java.awt.Panel;
import java.awt.datatransfer.Clipboard;
import java.awt.datatransfer.StringSelection;
import java.awt.event.InputEvent;
import java.awt.event.InputMethodEvent;
import java.awt.event.KeyEvent;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.AttributedString;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.Test;
import org.junit.Before;
import org.junit.After;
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
import org.robolectric.shadows.ShadowView;

/** Real focused app EditText, AWT events and Android InputConnection; no query setter/parser shortcut. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=35, application=QuranApp.class, qualifiers="w412dp-h892dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
public final class PreviewKeyboardTest {
    private final Choreographer.FrameCallback pulse=new Choreographer.FrameCallback(){
        public void doFrame(long nanos){Choreographer.getInstance().postFrameCallback(this);}
    };
    @Before public void nativeFrames(){
        ShadowView.setUseRealViewAnimations(true);ShadowView.setUseRealDrawTraversals(true);
        ShadowChoreographer.setPaused(true);ShadowChoreographer.setFrameDelay(Duration.ofMillis(15));
        Choreographer.getInstance().postFrameCallback(pulse);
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
        // This isolated test owns the copied packs; repository assets and live preview stay untouched.
        if(Files.exists(owned.getFilesDir().toPath()))try(java.util.stream.Stream<Path> paths=Files.walk(owned.getFilesDir().toPath())){
            for(Path path:(Iterable<Path>)paths.sorted(java.util.Comparator.reverseOrder())::iterator)Files.deleteIfExists(path);
        }
    }

    @Test public void referenceModifiersUnicodeImeAndClipboardReachActualSearchField() throws Exception {
        QuranApp app=(QuranApp)RuntimeEnvironment.getApplication();
        AtomicBoolean ready=new AtomicBoolean();app.ready(()->ready.set(true));
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(90);
        while(!ready.get()&&System.nanoTime()<deadline){idle(30);Thread.sleep(10);}
        assertTrue("Actual packaged content loaded",ready.get());assertNull(app.loadError);
        try(ActivityController<MainActivity> controller=Robolectric.buildActivity(MainActivity.class)){
            controller.create();idle(0);controller.start().resume().visible();idle(600);
            controller.windowFocusChanged(true);idle(30);
            MainActivity activity=controller.get();
            Method search=MainActivity.class.getDeclaredMethod("searchScreen");search.setAccessible(true);search.invoke(activity);idle(300);
            Field searchField=MainActivity.class.getDeclaredField("searchField");searchField.setAccessible(true);
            EditText field=(EditText)searchField.get(activity);assertTrue(field.requestFocus());idle(30);
            assertTrue("Search input is attached",field.isAttachedToWindow());
            assertTrue("Search input is visible",field.isShown());assertTrue(field.hasFocus());
            Clipboard clipboard=new Clipboard("preview-input-regression");
            PreviewKeyboardBridge bridge=new PreviewKeyboardBridge(()->clipboard);Panel host=new Panel();
            // Queue every event, including Shift release, before Android processes them.
            type(bridge,host,"2");
            bridge.keyPressed(key(host,KeyEvent.KEY_PRESSED,KeyEvent.VK_SHIFT,InputEvent.SHIFT_DOWN_MASK,KeyEvent.CHAR_UNDEFINED));
            bridge.keyPressed(key(host,KeyEvent.KEY_PRESSED,KeyEvent.VK_SEMICOLON,InputEvent.SHIFT_DOWN_MASK,':'));
            bridge.keyTyped(key(host,KeyEvent.KEY_TYPED,KeyEvent.VK_UNDEFINED,InputEvent.SHIFT_DOWN_MASK,':'));
            bridge.keyReleased(key(host,KeyEvent.KEY_RELEASED,KeyEvent.VK_SEMICOLON,InputEvent.SHIFT_DOWN_MASK,':'));
            bridge.keyReleased(key(host,KeyEvent.KEY_RELEASED,KeyEvent.VK_SHIFT,0,KeyEvent.CHAR_UNDEFINED));
            type(bridge,host,"255");idle(0);
            assertEquals("2:255",field.getText().toString());
            assertSearchWatcher(activity,"2:255");
            shortcut(bridge,host,KeyEvent.VK_A);idle(0);
            assertEquals(0,Math.min(field.getSelectionStart(),field.getSelectionEnd()));
            assertEquals(5,Math.max(field.getSelectionStart(),field.getSelectionEnd()));
            String mixed="रहमान الرَّحِيم 😀";
            type(bridge,host,mixed);idle(0);
            assertEquals(mixed,field.getText().toString());assertSearchWatcher(activity,mixed);
            shortcut(bridge,host,KeyEvent.VK_A);idle(0);
            String pasted="हिन्दी · القرآن · 2:255";
            clipboard.setContents(new StringSelection(pasted),null);
            shortcut(bridge,host,KeyEvent.VK_V);idle(0);
            assertEquals(pasted,field.getText().toString());assertSearchWatcher(activity,pasted);
            shortcut(bridge,host,KeyEvent.VK_A);idle(0);
            String composed="अल्लाह الرحمن";
            bridge.inputMethodTextChanged(new InputMethodEvent(host,InputMethodEvent.INPUT_METHOD_TEXT_CHANGED,
                    new AttributedString(composed).getIterator(),composed.length(),null,null));idle(30);
            assertEquals(composed,field.getText().toString());
            // Navigation modifier state must survive release before the Android queue is drained.
            bridge.keyPressed(key(host,KeyEvent.KEY_PRESSED,KeyEvent.VK_HOME,0,KeyEvent.CHAR_UNDEFINED));
            bridge.keyReleased(key(host,KeyEvent.KEY_RELEASED,KeyEvent.VK_HOME,0,KeyEvent.CHAR_UNDEFINED));idle(0);
            assertEquals(0,field.getSelectionStart());
            bridge.keyPressed(key(host,KeyEvent.KEY_PRESSED,KeyEvent.VK_SHIFT,InputEvent.SHIFT_DOWN_MASK,KeyEvent.CHAR_UNDEFINED));
            bridge.keyPressed(key(host,KeyEvent.KEY_PRESSED,KeyEvent.VK_END,InputEvent.SHIFT_DOWN_MASK,KeyEvent.CHAR_UNDEFINED));
            bridge.keyReleased(key(host,KeyEvent.KEY_RELEASED,KeyEvent.VK_END,InputEvent.SHIFT_DOWN_MASK,KeyEvent.CHAR_UNDEFINED));
            bridge.keyReleased(key(host,KeyEvent.KEY_RELEASED,KeyEvent.VK_SHIFT,0,KeyEvent.CHAR_UNDEFINED));idle(0);
            assertEquals(0,Math.min(field.getSelectionStart(),field.getSelectionEnd()));
            assertEquals(composed.length(),Math.max(field.getSelectionStart(),field.getSelectionEnd()));
            type(bridge,host,"A");idle(0);assertEquals("A",field.getText().toString());
            bridge.keyTyped(key(host,KeyEvent.KEY_TYPED,KeyEvent.VK_UNDEFINED,
                    InputEvent.CTRL_DOWN_MASK|InputEvent.ALT_DOWN_MASK|InputEvent.ALT_GRAPH_DOWN_MASK,'€'));idle(0);
            assertEquals("A€",field.getText().toString());
            bridge.keyPressed(key(host,KeyEvent.KEY_PRESSED,KeyEvent.VK_BACK_SPACE,0,'\b'));
            bridge.keyReleased(key(host,KeyEvent.KEY_RELEASED,KeyEvent.VK_BACK_SPACE,0,'\b'));idle(0);
            assertEquals("A",field.getText().toString());
            // Exact text observed in the live noVNC transport report, without normalization.
            String longArabic="الأعمال نوى إنما بالنيات لكل امرئ ما وإنما كانت فمن";
            shortcut(bridge,host,KeyEvent.VK_A);idle(0);
            type(bridge,host,longArabic);idle(30);
            assertEquals("Every Arabic character survives a queued burst",longArabic,field.getText().toString());
            assertSearchWatcher(activity,longArabic);
            String paragraph=(longArabic+" · إِنَّمَا الْأَعْمَالُ بِالنِّيَّاتِ · हिन्दी रहमान रहीम 😀 ").repeat(12);
            shortcut(bridge,host,KeyEvent.VK_A);idle(0);
            type(bridge,host,paragraph);idle(30);
            assertEquals("Long mixed Unicode burst preserves every UTF-16 unit",paragraph,field.getText().toString());
            assertSearchWatcher(activity,paragraph);
            shortcut(bridge,host,KeyEvent.VK_A);idle(0);
            int typed=0;
            for(char character:longArabic.toCharArray()){
                bridge.keyTyped(key(host,KeyEvent.KEY_TYPED,KeyEvent.VK_UNDEFINED,0,character));
                if(++typed%4==0)idle(30);
            }
            idle(30);
            assertEquals("Paced events preserve Arabic while native callbacks run",longArabic,field.getText().toString());
            assertSearchWatcher(activity,longArabic);
            compositionAndExplicitSelection(bridge,host,field,activity,clipboard);
        }
    }

    private static void compositionAndExplicitSelection(PreviewKeyboardBridge bridge,Panel host,
            EditText field,MainActivity activity,Clipboard clipboard)throws Exception{
        shortcut(bridge,host,KeyEvent.VK_A);idle(30);type(bridge,host,"old stable ");idle(30);
        compose(bridge,host,"draft",0);compose(bridge,host,"corrected draft",0);
        assertEquals("Normal IME revisions replace their composing span","old stable corrected draft",field.getText().toString());
        compose(bridge,host,"done नई",5);compose(bridge,host,"नई","नई".length());
        assertEquals("Partial commitment and final IME text are not duplicated","old stable done नई",field.getText().toString());

        shortcut(bridge,host,KeyEvent.VK_A);idle(30);type(bridge,host,"old stable ");idle(30);
        compose(bridge,host,"draft",0);
        shortcut(bridge,host,KeyEvent.VK_A);idle(900);
        assertEquals(0,Math.min(field.getSelectionStart(),field.getSelectionEnd()));
        assertEquals(field.length(),Math.max(field.getSelectionStart(),field.getSelectionEnd()));
        physicalText(bridge,host,"new");idle(30);
        assertEquals("Ctrl+A replaces all selected text, not an older IME composing span","new",field.getText().toString());
        assertSearchWatcher(activity,"new");

        shortcut(bridge,host,KeyEvent.VK_A);idle(30);type(bridge,host,"old stable ");idle(30);
        compose(bridge,host,"draft",0);
        bridge.keyPressed(key(host,KeyEvent.KEY_PRESSED,KeyEvent.VK_HOME,0,KeyEvent.CHAR_UNDEFINED));
        bridge.keyReleased(key(host,KeyEvent.KEY_RELEASED,KeyEvent.VK_HOME,0,KeyEvent.CHAR_UNDEFINED));idle(30);
        assertEquals(0,field.getSelectionStart());
        bridge.keyPressed(key(host,KeyEvent.KEY_PRESSED,KeyEvent.VK_SHIFT,InputEvent.SHIFT_DOWN_MASK,KeyEvent.CHAR_UNDEFINED));
        bridge.keyPressed(key(host,KeyEvent.KEY_PRESSED,KeyEvent.VK_END,InputEvent.SHIFT_DOWN_MASK,KeyEvent.CHAR_UNDEFINED));
        bridge.keyReleased(key(host,KeyEvent.KEY_RELEASED,KeyEvent.VK_END,InputEvent.SHIFT_DOWN_MASK,KeyEvent.CHAR_UNDEFINED));
        bridge.keyReleased(key(host,KeyEvent.KEY_RELEASED,KeyEvent.VK_SHIFT,0,KeyEvent.CHAR_UNDEFINED));idle(30);
        assertEquals(0,Math.min(field.getSelectionStart(),field.getSelectionEnd()));
        assertEquals(field.length(),Math.max(field.getSelectionStart(),field.getSelectionEnd()));
        physicalText(bridge,host,"whole");idle(30);
        assertEquals("Explicit navigation selection wins over an old composing region","whole",field.getText().toString());

        shortcut(bridge,host,KeyEvent.VK_A);idle(30);type(bridge,host,"prefix ");idle(30);
        compose(bridge,host,"draft",0);compose(bridge,host,"",0);
        assertEquals("IME cancellation still removes only its own provisional text","prefix ",field.getText().toString());
        compose(bridge,host,"draft",0);clipboard.setContents(new StringSelection("PASTE"),null);
        shortcut(bridge,host,KeyEvent.VK_V);idle(30);
        assertEquals("Explicit paste finishes composition and inserts at the current cursor","prefix draftPASTE",field.getText().toString());
        assertSearchWatcher(activity,"prefix draftPASTE");
    }

    private static void compose(PreviewKeyboardBridge bridge,Panel host,String text,int committed){
        bridge.inputMethodTextChanged(new InputMethodEvent(host,InputMethodEvent.INPUT_METHOD_TEXT_CHANGED,
            new AttributedString(text).getIterator(),committed,null,null));idle(30);
    }
    private static void physicalText(PreviewKeyboardBridge bridge,Panel host,String text){
        for(char value:text.toCharArray()){
            int code=KeyEvent.getExtendedKeyCodeForChar(value);
            bridge.keyPressed(key(host,KeyEvent.KEY_PRESSED,code,0,value));
            bridge.keyTyped(key(host,KeyEvent.KEY_TYPED,KeyEvent.VK_UNDEFINED,0,value));
            bridge.keyReleased(key(host,KeyEvent.KEY_RELEASED,code,0,value));idle(15);
        }
    }

    private static void assertSearchWatcher(MainActivity activity,String expected)throws Exception{
        Field query=MainActivity.class.getDeclaredField("searchQuery");query.setAccessible(true);
        assertEquals("Normal app TextWatcher received host input",expected,query.get(activity));
    }
    private static void type(PreviewKeyboardBridge bridge,Panel host,String value){
        for(char c:value.toCharArray())bridge.keyTyped(key(host,KeyEvent.KEY_TYPED,KeyEvent.VK_UNDEFINED,0,c));
    }
    private static void shortcut(PreviewKeyboardBridge bridge,Panel host,int key){
        bridge.keyPressed(key(host,KeyEvent.KEY_PRESSED,key,InputEvent.CTRL_DOWN_MASK,(char)(key-KeyEvent.VK_A+1)));
        bridge.keyTyped(key(host,KeyEvent.KEY_TYPED,KeyEvent.VK_UNDEFINED,InputEvent.CTRL_DOWN_MASK,(char)(key-KeyEvent.VK_A+1)));
        bridge.keyReleased(key(host,KeyEvent.KEY_RELEASED,key,InputEvent.CTRL_DOWN_MASK,(char)(key-KeyEvent.VK_A+1)));
    }
    private static KeyEvent key(Panel host,int kind,int key,int modifiers,char character){
        return new KeyEvent(host,kind,System.currentTimeMillis(),modifiers,key,character);
    }
    private static void idle(long millis){
        // Native callbacks can enqueue work just beyond the current clock tick. The live
        // Simulator advances its clock every cycle; assertions also give each gesture a frame.
        if(millis==0)millis=15;
        for(long elapsed=0;elapsed<millis;elapsed+=15)Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(Math.min(15,millis-elapsed)));
    }
}

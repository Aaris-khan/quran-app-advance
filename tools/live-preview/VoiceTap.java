package com.aaris.quran;

import static org.junit.Assert.*;
import android.app.AlertDialog;
import android.view.View;
import android.widget.ListView;
import java.lang.reflect.Field;
import org.robolectric.shadows.ShadowAlertDialog;

/** Exercise the same two taps as a user, including the already-checked choice. */
final class VoiceTap {
    private VoiceTap() {}

    private static VoiceDock dock(MainActivity activity,String name)throws Exception{
        Field field=MainActivity.class.getDeclaredField(name);
        field.setAccessible(true);
        return (VoiceDock)field.get(activity);
    }

    static AlertDialog open(View button){
        assertTrue(button.performClick());
        AlertDialog picker=ShadowAlertDialog.getLatestAlertDialog();
        assertNotNull(picker);
        assertTrue(picker.isShowing());
        assertNotNull(picker.getListView());
        assertEquals(ListView.CHOICE_MODE_SINGLE,picker.getListView().getChoiceMode());
        return picker;
    }

    static void choose(AlertDialog picker,int index){
        ListView choices=picker.getListView();
        assertTrue(index>=0&&index<choices.getCount());
        assertTrue(choices.performItemClick(null,index,choices.getItemIdAtPosition(index)));
        assertFalse(picker.isShowing());
    }

    static AlertDialog start(MainActivity activity)throws Exception{
        VoiceDock overlay=dock(activity,"hadithVoiceDock");
        AlertDialog picker=open((overlay!=null?overlay:dock(activity,"voiceDock")).getChildAt(1));
        choose(picker,picker.getListView().getCheckedItemPosition());
        return picker;
    }
}

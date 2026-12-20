package com.aaris.quran;

import static org.junit.Assert.*;
import android.app.TimePickerDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.location.Location;
import android.location.LocationManager;
import android.os.Looper;
import android.media.MediaPlayer;
import org.robolectric.shadows.ShadowMediaPlayer;
import org.robolectric.android.controller.ServiceController;
import android.view.Choreographer;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.PopupMenu;
import org.robolectric.shadows.ShadowPopupMenu;
import java.io.FileOutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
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
import org.robolectric.shadows.ShadowChoreographer;
import org.robolectric.shadows.ShadowLocationManager;
import org.robolectric.shadows.ShadowView;

/** Actual-app cold layout and accessible microphone geometry; no speech provider is simulated. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=35,application=QuranApp.class,qualifiers="w412dp-h892dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
public final class VoiceDockLayoutTest {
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
        QuranApp app=(QuranApp)RuntimeEnvironment.getApplication();
        app.main.removeCallbacksAndMessages(null);
        List<ExecutorService> workers=new ArrayList<>();
        for(Field field:QuranApp.class.getDeclaredFields())if(ExecutorService.class.isAssignableFrom(field.getType())){
            field.setAccessible(true);ExecutorService worker=(ExecutorService)field.get(app);
            if(worker!=null){workers.add(worker);worker.shutdownNow();}
        }
        for(ExecutorService worker:workers)assertTrue("Test-owned source worker stopped",worker.awaitTermination(15,TimeUnit.SECONDS));
        app.main.removeCallbacksAndMessages(null);
        if(app.audio!=null)app.audio.close();
        if(app.hadith!=null)app.hadith.close();
        if(app.translations!=null)app.translations.close();
        if(app.content!=null)app.content.close();
        if(app.learning!=null)app.learning.close();
        app.search=null;
        // Each case owns its isolated Application, including these disposable source-pack copies.
        try(java.util.stream.Stream<Path> paths=Files.walk(app.getFilesDir().toPath())){
            for(Path path:(Iterable<Path>)paths.sorted(java.util.Comparator.reverseOrder())::iterator)Files.deleteIfExists(path);
        }
    }

    @Test @Config(qualifiers="ldrtl-w360dp-h800dp-mdpi")
    public void todayDatesKeepTheirSidesAndRefreshTheOpenSheet() throws Exception {
        readyApplication();
        try(ActivityController<MainActivity> controller=Robolectric.buildActivity(MainActivity.class)){
            controller.create().start().resume().visible();pump(600);
            MainActivity activity=controller.get();
            LinearLayout nav=(LinearLayout)view(activity,"bottom");
            assertEquals(4,nav.getChildCount());assertTrue(nav.getChildAt(0).performClick());pump(450);
            View strip=findDateItem(view(activity,"body"),null);
            assertNotNull(strip);assertTouchTarget(view(activity,"root"),strip,"Today dates");
            assertEquals(View.LAYOUT_DIRECTION_LTR,strip.getLayoutDirection());
            String initial=strip.getContentDescription().toString();
            assertTrue(initial.contains("Hijri "));snapshot(activity,"today-dates.png");
            TextView progress=(TextView)findDescription(view(activity,"body"),"Ayah 1 of 7");
            assertNotNull(progress);
            String pair=progress.getText().toString();
            assertTrue("Both numeral systems keep the current ayah on the left",
                    progress.getLayout().getPrimaryHorizontal(pair.indexOf('١')) <
                    progress.getLayout().getPrimaryHorizontal(pair.indexOf('٧')));
            assertTrue(strip.performClick());pump(450);
            Field dialog=MainActivity.class.getDeclaredField("activeDialog");dialog.setAccessible(true);
            android.app.Dialog sheet=(android.app.Dialog)dialog.get(activity);
            assertTrue(sheet.isShowing());View root=sheet.getWindow().getDecorView();
            snapshot(root,"today-dates-sheet.png");
            assertTrue(findDateItem(root,"Month calendar").performClick());pump(140);
            snapshot(root,"today-month.png");
            assertTouchTarget(root,findDescription(root,"Next month"),"Calendar next month");
            assertTouchTarget(root,findDescription(root,"Previous month"),"Calendar previous month");
            assertTrue(findDateItem(root,"Date settings").performClick());pump(90);
            View preview=findDateItem(root,null),adjust=findDateItem(root,"+1");
            assertNotNull(preview);assertNotNull(adjust);
            assertTrue(adjust.performClick());pump(120);
            assertTrue(adjust.isSelected());assertNotEquals(initial,strip.getContentDescription().toString());
            assertTrue(strip.getContentDescription().toString().startsWith(preview.getContentDescription().toString()));
            String midnightLabel=android.text.format.DateFormat.is24HourFormat(activity)?"00:00":"12:00 AM";
            View midnight=findDateItem(root,midnightLabel);assertNotNull(midnight);
            assertTrue(midnight.performClick());pump(120);assertTrue(midnight.isSelected());
            sheet.dismiss();pump(150);
            invoke(activity,"show");pump(300);
            assertFalse(strip.isAttachedToWindow());
            assertTrue(findDateItem(view(activity,"body"),null).performClick());pump(300);
            root=((android.app.Dialog)dialog.get(activity)).getWindow().getDecorView();
            assertTrue(findDateItem(root,"+1").isSelected());
            assertTrue(findDateItem(root,midnightLabel).isSelected());
        }
    }

    @Test public void calendarTracksClockChangesAndNeverOpensAStaleJuz() throws Exception {
        readyApplication();
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            host.create().start().resume().visible();pump(300);
            MainActivity activity=host.get();
            SharedPreferences prefs=activity.getSharedPreferences("today_dates",Context.MODE_PRIVATE);
            prefs.edit().clear().putInt("minutes",360).apply(); // Legacy 6 AM entry
            AtomicReference<ZonedDateTime> now=new AtomicReference<>(
                    ZonedDateTime.parse("2027-02-07T17:59:59.950+05:30[Asia/Kolkata]"));
            List<String> opened=new ArrayList<>();
            LinearLayout screen=new LinearLayout(activity),sheet=new LinearLayout(activity);
            screen.setOrientation(LinearLayout.VERTICAL);
            TodayDates dates=new TodayDates(activity,false,()->sheet,
                    (surah,ayah)->opened.add(surah+":"+ayah),now::get);
            screen.addView(dates);screen.addView(sheet);activity.setContentView(screen);
            View card=findDateItem(dates,null);
            assertTrue(card.performClick());
            View preview=findDateItem(sheet,null);
            assertTrue(card.getContentDescription().toString().contains("29 Sha'ban"));
            assertTrue(card.getContentDescription().toString().contains("First fast expected on 8 Feb 2027"));
            now.set(now.get().plusNanos(50000000));pump(120);
            String firstNight=card.getContentDescription().toString();
            assertTrue(firstNight,firstNight.contains("1 Ramadan") && firstNight.contains("Night 1"));
            assertTrue(firstNight,firstNight.contains("First fast expected on 8 Feb 2027"));
            assertFalse(firstNight.contains("Fast "));
            assertTrue(firstNight.startsWith(preview.getContentDescription().toString()));
            assertTrue(findDateItem(dates,"Juz 1 (١)").performClick());
            assertEquals(List.of("1:1"),opened);

            now.set(now.get().withZoneSameInstant(ZoneId.of("Europe/London")));
            activity.sendBroadcast(new Intent(Intent.ACTION_TIMEZONE_CHANGED));pump(90);
            assertTrue(card.getContentDescription().toString().contains("29 Sha'ban"));
            assertEquals(View.GONE,findDateItem(dates,"Juz 1 (١)").getVisibility());
            prefs.edit().putString("city","Delhi").apply();
            now.set(ZonedDateTime.parse("2027-02-08T12:00+05:30[Asia/Kolkata]"));
            activity.sendBroadcast(new Intent(Intent.ACTION_DATE_CHANGED));pump(90);
            String day=card.getContentDescription().toString();
            assertTrue(day,day.contains("Fast 1 ") && day.contains("Delhi Iftar ≈"));
            assertTrue(day.startsWith(preview.getContentDescription().toString()));
            assertTrue(findDateItem(sheet,"Set fixed time").performClick());pump(120);
            TimePickerDialog picker=(TimePickerDialog)ShadowAlertDialog.getLatestAlertDialog();
            picker.updateTime(6,15);
            picker.getButton(TimePickerDialog.BUTTON_POSITIVE).performClick();pump(120);
            assertEquals("Invalid AM entry keeps the chosen city","Delhi",prefs.getString("city",""));

            assertTrue(findDateItem(sheet,"Set fixed time").performClick());pump(120);
            picker=(TimePickerDialog)ShadowAlertDialog.getLatestAlertDialog();
            picker.updateTime(18,19);
            picker.getButton(TimePickerDialog.BUTTON_POSITIVE).performClick();pump(120);
            assertFalse(prefs.contains("city"));
            assertEquals(18*60+19,prefs.getInt("minutes",-1));
            assertFalse(card.getContentDescription().toString().contains("Iftar"));

            now.set(ZonedDateTime.parse("2027-02-11T18:19+05:30[Asia/Kolkata]"));
            activity.sendBroadcast(new Intent(Intent.ACTION_TIME_CHANGED));pump(90);
            View friday=findDateItem(dates,"Al-Kahf · 18 (١٨)");assertTrue(friday.isShown());
            assertTrue(friday.performClick());assertEquals(List.of("1:1","18:1"),opened);
            now.set(now.get().plusDays(1));
            assertTrue(friday.performClick());
            assertEquals("Friday ended at the configured sunset",2,opened.size());
            assertEquals(View.GONE,friday.getVisibility());

            now.set(ZonedDateTime.parse("2027-03-09T18:18:59+05:30[Asia/Kolkata]"));
            activity.sendBroadcast(new Intent(Intent.ACTION_TIME_CHANGED));pump(90);
            View last=findDateItem(dates,"Juz 30 (٣٠)");assertTrue(last.isShown());
            now.set(now.get().plusSeconds(1));
            assertTrue(last.performClick());
            assertEquals("A queued tap at Eid cannot open yesterday's Juz",List.of("1:1","18:1"),opened);
            String eid=card.getContentDescription().toString();
            assertTrue(eid,eid.contains("Eid al-Fitr expected on 10 Mar 2027")
                    && !eid.contains("Fast ") && !eid.contains("Iftar"));
            assertEquals(View.GONE,last.getVisibility());
            activity.setContentView(new View(activity));
            String detached=card.getContentDescription().toString();
            now.set(now.get().plusDays(1));
            activity.sendBroadcast(new Intent(Intent.ACTION_DATE_CHANGED));pump(90);
            assertEquals(detached,card.getContentDescription().toString());
        }
    }

    @Test public void calendarKeepsTheCorrectFastWhenTravelling() throws Exception {
        readyApplication();
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            host.create().start().resume().visible();pump(300);
            MainActivity activity=host.get();
            SharedPreferences prefs=activity.getSharedPreferences("today_dates",Context.MODE_PRIVATE);
            prefs.edit().clear().putString("city","Delhi").putInt("minutes",18*60+19).apply();
            AtomicReference<ZonedDateTime> now=new AtomicReference<>(
                    ZonedDateTime.parse("2022-04-03T12:00+10:00[Australia/Sydney]"));
            LinearLayout screen=new LinearLayout(activity),sheet=new LinearLayout(activity);
            screen.setOrientation(LinearLayout.VERTICAL);
            TodayDates dates=new TodayDates(activity,false,()->sheet,(surah,ayah)->fail("Unexpected navigation"),now::get);
            screen.addView(dates);screen.addView(sheet);activity.setContentView(screen);
            View card=findDateItem(dates,null);
            assertTrue(card.performClick());pump(90);
            View preview=findDateItem(sheet,null);
            String duplicate=card.getContentDescription().toString();
            assertTrue(duplicate,duplicate.contains("Fast 1 ") && !duplicate.contains("Iftar"));
            boolean h24=android.text.format.DateFormat.is24HourFormat(activity);
            String fallback=h24?"18:19":"6:19 PM";
            assertNotNull(findDateItem(sheet,"Fixed · "+fallback));
            assertEquals("The fallback must preserve the chosen city","Delhi",prefs.getString("city",""));

            // The city has reached dawn for fast 21 while the phone is still on February 27.
            prefs.edit().putBoolean("maghrib",false).apply();
            now.set(ZonedDateTime.parse("2027-02-27T18:58:59.950-05:00[America/New_York]"));
            activity.sendBroadcast(new Intent(Intent.ACTION_TIMEZONE_CHANGED));pump(30);
            String odd=card.getContentDescription().toString();
            assertTrue(odd,odd.contains("Odd night 21") && !odd.contains("Iftar"));
            now.set(now.get().plusNanos(50000000));pump(120);
            String fast=card.getContentDescription().toString();
            String nextIftar=h24?"07:50":"7:50 AM";
            assertTrue(fast,fast.contains("Fast 21 ") && !fast.contains("Odd night")
                    && fast.contains("Delhi Iftar ≈ "+nextIftar+" on 28 Feb 2027 (phone time)"));
            assertTrue(fast.startsWith(preview.getContentDescription().toString()));
            assertTrue("Midnight preference preserves the current Juz",findDateItem(dates,"Juz 20 (٢٠)").isShown());
            now.set(ZonedDateTime.parse("2027-02-28T00:00-05:00[America/New_York]"));
            activity.sendBroadcast(new Intent(Intent.ACTION_DATE_CHANGED));pump(90);
            String sameFast=card.getContentDescription().toString();
            assertTrue(sameFast,sameFast.contains("Fast 21 ") && sameFast.contains("Delhi Iftar ≈ "+nextIftar)
                    && !sameFast.contains("on 28 Feb"));
            assertTrue(findDateItem(dates,"Juz 21 (٢١)").isShown());

            // Guwahati's sunset falls in the second occurrence of the same clock minute.
            prefs.edit().putString("city","Guwahati").apply();
            now.set(ZonedDateTime.parse("2005-10-30T01:13-09:00[America/Adak]"));
            activity.sendBroadcast(new Intent(Intent.ACTION_TIMEZONE_CHANGED));pump(90);
            String clock=h24?"01:13":"1:13 AM";
            String early=card.getContentDescription().toString();
            assertTrue(early,early.contains("Fast 27 ") && early.contains(clock+" (UTC-10:00)"));
            now.set(now.get().withLaterOffsetAtOverlap());
            activity.sendBroadcast(new Intent(Intent.ACTION_TIME_CHANGED));pump(90);
            String late=card.getContentDescription().toString();
            assertTrue(late,late.contains("Night 28 ") && !late.contains("Iftar"));
        }
    }

    private static Location fix(double latitude,double longitude){
        Location result=new Location(LocationManager.NETWORK_PROVIDER);
        result.setLatitude(latitude);result.setLongitude(longitude);result.setAccuracy(2000);
        result.setTime(System.currentTimeMillis());
        result.setElapsedRealtimeNanos(android.os.SystemClock.elapsedRealtimeNanos());
        return result;
    }

    private static ShadowLocationManager networkOnly(QuranApp app){
        ShadowLocationManager manager=Shadows.shadowOf(app.getSystemService(LocationManager.class));
        manager.setLocationEnabled(true);
        manager.removeProvider(LocationManager.FUSED_PROVIDER);
        manager.removeProvider(LocationManager.GPS_PROVIDER);
        manager.setProviderEnabled(LocationManager.NETWORK_PROVIDER,true);
        return manager;
    }

    @Test public void calendarPermissionIsOptionalAndOnlyRequestedOnTap() throws Exception {
        readyApplication();
        QuranApp app=(QuranApp)RuntimeEnvironment.getApplication();
        ShadowLocationManager manager=networkOnly(app);
        Shadows.shadowOf(app).denyPermissions(SunsetLocation.PERMISSION);
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            host.create().start().resume().visible();pump(300);
            MainActivity activity=host.get();
            LinearLayout nav=(LinearLayout)view(activity,"bottom");
            assertTrue(nav.getChildAt(0).performClick());pump(150);
            TodayDates dates=(TodayDates)view(activity,"todayDates");
            View card=findDateItem(dates,null);
            assertNull(Shadows.shadowOf(activity).getLastRequestedPermission());
            assertFalse(card.getContentDescription().toString().contains("Iftar"));
            assertTrue(findDateItem(dates,"Use my location for sunset").performClick());
            var request=Shadows.shadowOf(activity).getLastRequestedPermission();
            assertEquals(TodayDates.LOCATION_PERMISSION,request.requestCode);
            assertArrayEquals(new String[]{android.Manifest.permission.ACCESS_COARSE_LOCATION},request.requestedPermissions);
            activity.onRequestPermissionsResult(request.requestCode,request.requestedPermissions,
                    new int[]{android.content.pm.PackageManager.PERMISSION_DENIED});pump(60);
            assertTrue(manager.getLocationUpdateListeners().isEmpty());
            assertFalse(card.getContentDescription().toString().contains("Local sunset"));
            host.pause();
            Shadows.shadowOf(app).grantPermissions(SunsetLocation.PERMISSION);
            manager.setLastKnownLocation(LocationManager.NETWORK_PROVIDER,fix(19.08,72.88));
            host.resume();pump(60);
            assertTrue(card.getContentDescription().toString(),card.getContentDescription().toString().contains("Local sunset"));
            assertEquals("Only the denial flag may be saved",java.util.Set.of("location_denied"),
                    activity.getSharedPreferences("today_dates",Context.MODE_PRIVATE).getAll().keySet());
            host.pause();
            Shadows.shadowOf(app).denyPermissions(SunsetLocation.PERMISSION);
            host.resume();pump(60);
            assertFalse(card.getContentDescription().toString().contains("Local sunset"));
            assertTrue(manager.getLocationUpdateListeners().isEmpty());
        }
    }

    @Test public void automaticSunsetRejectsStaleFixAndMovesWithinOneZone() throws Exception {
        readyApplication();
        QuranApp app=(QuranApp)RuntimeEnvironment.getApplication();
        ShadowLocationManager manager=networkOnly(app);
        Shadows.shadowOf(app).grantPermissions(SunsetLocation.PERMISSION);
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            host.create().start().resume().visible();pump(300);
            MainActivity activity=host.get();
            AtomicReference<ZonedDateTime> now=new AtomicReference<>(
                    ZonedDateTime.parse("2027-02-08T17:45+05:30[Asia/Kolkata]"));
            LinearLayout screen=new LinearLayout(activity),sheet=new LinearLayout(activity);
            screen.setOrientation(LinearLayout.VERTICAL);
            Location old=fix(19.08,72.88);
            old.setElapsedRealtimeNanos(old.getElapsedRealtimeNanos()-TimeUnit.HOURS.toNanos(2));
            manager.setLastKnownLocation(LocationManager.NETWORK_PROVIDER,old);
            TodayDates dates=new TodayDates(activity,false,()->sheet,(s,a)->fail(),now::get);
            screen.addView(dates);screen.addView(sheet);activity.setContentView(screen);pump(90);
            View card=findDateItem(dates,null);
            assertTrue(card.performClick());pump(45);
            String provisional=card.getContentDescription().toString();
            assertTrue(provisional,provisional.contains("Kolkata")&&!provisional.contains("Iftar"));
            assertFalse(manager.getLocationUpdateListeners().isEmpty());
            manager.simulateLocation(fix(19.08,72.88));pump(120);
            String west=card.getContentDescription().toString();
            assertTrue(west,west.contains("Local sunset")&&west.contains("Fast 1 ")&&west.contains("Local Iftar"));
            assertTrue(west.startsWith(findDateItem(sheet,null).getContentDescription().toString()));
            assertNotNull(findDateItem(sheet,"Near Mumbai",true));
            assertTrue(manager.getLocationUpdateListeners().isEmpty());
            dates.setForeground(false);
            manager.setLastKnownLocation(LocationManager.NETWORK_PROVIDER,fix(26.14,91.74));
            dates.setForeground(true);pump(60);
            String east=card.getContentDescription().toString();
            assertTrue(east,east.contains("Night 2")&&!east.contains("Iftar"));
            assertTrue(east.startsWith(findDateItem(sheet,null).getContentDescription().toString()));
            now.set(now.get().withZoneSameInstant(ZoneId.of("America/New_York")));
            activity.sendBroadcast(new Intent(Intent.ACTION_TIMEZONE_CHANGED));pump(90);
            String moved=card.getContentDescription().toString();
            assertTrue(moved,moved.contains("New York")&&!moved.contains("Iftar"));
            manager.simulateLocation(fix(40.71,-74.01));pump(90);
            assertTrue(card.getContentDescription().toString().contains("Local Iftar"));
            manager.setLocationEnabled(false);
            activity.sendBroadcast(new Intent(LocationManager.MODE_CHANGED_ACTION));pump(90);
            assertFalse(card.getContentDescription().toString().contains("Iftar"));
            assertTrue(findDateItem(dates,"Turn on device location").isShown());
            now.set(ZonedDateTime.parse("2028-06-22T23:59Z[Atlantic/Reykjavik]"));
            activity.sendBroadcast(new Intent(Intent.ACTION_TIMEZONE_CHANGED));pump(90);
            String late=card.getContentDescription().toString();
            assertTrue(late,late.contains("on 23 Jun 2028")&&late.contains("22 Jun 2028"));
            now.set(now.get().plusMinutes(4));
            activity.sendBroadcast(new Intent(Intent.ACTION_DATE_CHANGED));pump(90);
            assertFalse(findDateItem(dates,"Al-Kahf · 18 (١٨)").isShown());
            now.set(now.get().plusMinutes(1));
            activity.sendBroadcast(new Intent(Intent.ACTION_TIME_CHANGED));pump(90);
            assertTrue(findDateItem(dates,"Al-Kahf · 18 (١٨)").isShown());
            assertTrue(activity.getSharedPreferences("today_dates",Context.MODE_PRIVATE).getAll().isEmpty());
        }
    }

    @Test public void sunsetRequestExpiresAndRejectsInvalidOrLateResults() throws Exception {
        readyApplication();
        QuranApp app=(QuranApp)RuntimeEnvironment.getApplication();
        ShadowLocationManager manager=networkOnly(app);
        Shadows.shadowOf(app).grantPermissions(SunsetLocation.PERMISSION);
        java.util.concurrent.atomic.AtomicInteger updates=new java.util.concurrent.atomic.AtomicInteger();
        SunsetLocation device=new SunsetLocation(app,updates::incrementAndGet);
        Location bad=fix(19.08,72.88);bad.setAccuracy(100000);
        manager.setLastKnownLocation(LocationManager.NETWORK_PROVIDER,bad);
        assertNull(device.current());
        assertTrue(device.searching());
        var request=manager.getLocationUpdateListeners().get(0);
        request.onLocationChanged(fix(Double.NaN,72.88));
        Location future=fix(19.08,72.88);
        future.setElapsedRealtimeNanos(future.getElapsedRealtimeNanos()+TimeUnit.HOURS.toNanos(1));
        request.onLocationChanged(future);
        assertEquals(0,updates.get());
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(13));
        assertFalse(device.searching());
        assertTrue(manager.getLocationUpdateListeners().isEmpty());
        assertEquals(1,updates.get());
        request.onLocationChanged(fix(19.08,72.88));
        assertNull(device.current());
        assertEquals("No retry loop or stale delivery",1,updates.get());
        assertFalse(device.searching());
    }

    @Test @Config(qualifiers="w320dp-h640dp-mdpi")
    public void calendarBrowsingKeepsTodayLiveAndUsesThatDaysLocalSunset() throws Exception {
        readyApplication();
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            host.create().start().resume().visible();pump(200);
            MainActivity activity=host.get();
            SharedPreferences prefs=activity.getSharedPreferences("today_dates",Context.MODE_PRIVATE);
            prefs.edit().clear().putString("city","Port Blair").putBoolean("city_time",true).apply();
            AtomicReference<ZonedDateTime> now=new AtomicReference<>(
                    ZonedDateTime.parse("2027-02-08T09:00+05:30[Asia/Kolkata]"));
            LinearLayout screen=new LinearLayout(activity),sheet=new LinearLayout(activity);
            screen.setOrientation(LinearLayout.VERTICAL);
            TodayDates dates=new TodayDates(activity,false,()->sheet,(s,a)->fail(),now::get);
            screen.addView(dates);
            android.widget.ScrollView scroll=new android.widget.ScrollView(activity);
            scroll.addView(sheet);screen.addView(scroll);
            activity.setContentView(screen);pump(90);
            View card=findDateItem(dates,null);
            String original=card.getContentDescription().toString();
            assertTrue(card.performClick());pump(45);
            assertTrue(findDateItem(sheet,"Month calendar").performClick());pump(60);
            View fast=findDescription(sheet,"Mon 8 Feb 2027, 1 Ramadan 1448, today");
            assertNotNull(fast);
            assertTrue(fast.isSelected());
            assertEquals("8\n1",((TextView)fast).getText().toString());
            TextView info=(TextView)findDateItem(sheet,"After sunset · 2 Ramadan",true);
            assertNotNull(info);
            assertTrue(info.getText().toString().contains("Port Blair sunset"));
            assertTrue(original.contains(info.getText().toString().split("\n")[1]));
            assertTrue(findDescription(sheet,"Next month").performClick());pump(70);
            View eid=findDescription(sheet,"Wed 10 Mar 2027, 1 Shawwal 1448");
            assertTrue(eid.performClick());pump(60);
            assertTrue(eid.isSelected()&&eid.isAttachedToWindow());
            assertTrue(info.getText().toString(),info.getText().toString().contains("Eid al-Fitr"));
            assertEquals(original,card.getContentDescription().toString());
            assertTrue(findDateItem(dates,"Juz 1 (١)").isShown());
            now.set(now.get().plusDays(1));
            activity.sendBroadcast(new Intent(Intent.ACTION_DATE_CHANGED));pump(70);
            assertTrue(info.getText().toString().contains("Eid al-Fitr"));
            assertTrue(findDateItem(dates,"Juz 2 (٢)").isShown());
            assertTrue(findDateItem(sheet,"Back to today").performClick());pump(60);
            assertTrue(findDescription(sheet,"Tue 9 Feb 2027, 2 Ramadan 1448, today").isSelected());
            now.set(ZonedDateTime.parse("2028-02-29T12:00+05:30[Asia/Kolkata]"));
            activity.sendBroadcast(new Intent(Intent.ACTION_TIME_CHANGED));pump(70);
            assertTrue(info.getText().toString().contains("29 Feb 2028"));
            assertTrue(findDescription(sheet,"Previous month").performClick());pump(40);
            assertNotNull(findDateItem(sheet,"January 2028"));
            assertTrue(findDateItem(sheet,"Back to today").performClick());pump(60);
            prefs.edit().putString("city","Reykjavik").apply();
            now.set(ZonedDateTime.parse("2028-06-22T23:59Z[Atlantic/Reykjavik]"));
            activity.sendBroadcast(new Intent(Intent.ACTION_TIMEZONE_CHANGED));pump(70);
            assertTrue(info.getText().toString(),info.getText().toString().contains("on Fri 23 Jun 2028"));
            assertTrue(findDateItem(sheet,"Date settings").performClick());pump(60);
            assertTrue(findDateItem(sheet,"+1").performClick());
            String midnight=android.text.format.DateFormat.is24HourFormat(activity)?"00:00":"12:00 AM";
            assertTrue(findDateItem(sheet,midnight).performClick());
            assertTrue(findDateItem(sheet,"Month calendar").performClick());pump(60);
            assertTrue(info.getText().toString().contains("At midnight"));
            assertEquals("Reykjavik",prefs.getString("city",""));
            assertEquals(1,prefs.getInt("offset",0));
        }
    }

    @Test public void slowFusedProviderFallsBackWithinTheOriginalDeadline() throws Exception {
        readyApplication();
        QuranApp app=(QuranApp)RuntimeEnvironment.getApplication();
        Shadows.shadowOf(app).grantPermissions(SunsetLocation.PERMISSION);
        ShadowLocationManager manager=Shadows.shadowOf(app.getSystemService(LocationManager.class));
        manager.setLocationEnabled(true);
        manager.setProviderEnabled(LocationManager.FUSED_PROVIDER,true);
        manager.setProviderEnabled(LocationManager.NETWORK_PROVIDER,true);
        var updates=new java.util.concurrent.atomic.AtomicInteger();
        SunsetLocation device=new SunsetLocation(app,updates::incrementAndGet);
        org.robolectric.shadows.ShadowSystemClock.advanceBy(Duration.ofMinutes(7));
        Location cached=fix(19.08,72.88);
        cached.setElapsedRealtimeNanos(cached.getElapsedRealtimeNanos()-TimeUnit.MINUTES.toNanos(6));
        manager.setLastKnownLocation(LocationManager.FUSED_PROVIDER,cached);
        assertNull("A new session ignores a six-minute-old travel fix",device.current());
        var request=manager.getLocationUpdateListeners().get(0);
        request.onLocationChanged(cached);
        assertTrue("Replayed old fix does not consume the request",device.searching());
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(6120));
        assertEquals(1,manager.getLocationUpdateListeners().size());
        request.onProviderDisabled(LocationManager.FUSED_PROVIDER);
        assertTrue("Delayed callback from the first provider must not cancel the second",device.searching());
        manager.simulateLocation(fix(11.62,92.73));pump(100);
        assertFalse(device.searching());
        assertEquals(11.62,device.current().getLatitude(),.001);
        assertTrue(manager.getLocationUpdateListeners().isEmpty());
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(8));
        assertEquals("Only one update",1,updates.get());
        device.stop();
        manager.setLastKnownLocation(LocationManager.FUSED_PROVIDER,null);
        manager.setLastKnownLocation(LocationManager.NETWORK_PROVIDER,null);
        manager.setLastKnownLocation(LocationManager.PASSIVE_PROVIDER,null);
        assertNull(device.current());
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(13));
        assertFalse("Fallback must not restart the 12 second timeout",device.searching());
        assertTrue(manager.getLocationUpdateListeners().isEmpty());
        assertEquals(2,updates.get());
    }

    @Test public void travelClockIsVisibleReversibleAndDoesNotSaveLocation() throws Exception {
        readyApplication();
        QuranApp app=(QuranApp)RuntimeEnvironment.getApplication();
        ShadowLocationManager manager=networkOnly(app);
        Shadows.shadowOf(app).grantPermissions(SunsetLocation.PERMISSION);
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            host.create().start().resume().visible();pump(200);
            MainActivity activity=host.get();
            AtomicReference<ZonedDateTime> now=new AtomicReference<>(
                    ZonedDateTime.parse("2027-02-08T02:00+05:30[Asia/Kolkata]"));
            LinearLayout screen=new LinearLayout(activity),sheet=new LinearLayout(activity);
            screen.setOrientation(LinearLayout.VERTICAL);
            manager.setLastKnownLocation(LocationManager.NETWORK_PROVIDER,fix(40.71,-74.01));
            TodayDates dates=new TodayDates(activity,false,()->sheet,(s,a)->fail(),now::get);
            screen.addView(dates);screen.addView(sheet);activity.setContentView(screen);pump(90);
            View card=findDateItem(dates,null);
            assertTrue(card.performClick());pump(45);
            String local=card.getContentDescription().toString();
            assertTrue(local,local.contains("Near New York · City time")&&local.contains("7 Feb 2027"));
            assertTrue(findDateItem(sheet,"City time").isSelected());
            assertNotNull(findDateItem(sheet,"Phone · 8 Feb 2027",true));
            assertNotNull(findDateItem(sheet,"New York · 7 Feb 2027",true));
            assertTrue(findDateItem(sheet,"Phone time").performClick());pump(60);
            String phone=card.getContentDescription().toString();
            assertTrue(phone,phone.contains("8 Feb 2027")&&phone.contains("Near New York · Phone time"));
            assertTrue(findDateItem(sheet,"City time").performClick());pump(60);
            assertEquals(local,card.getContentDescription().toString());
            assertTrue(activity.getSharedPreferences("today_dates",Context.MODE_PRIVATE).getAll().isEmpty());
            dates.setForeground(false);
            Location uncertain=fix(40.71,-74.01);
            uncertain.setAccuracy(20000);
            manager.setLastKnownLocation(LocationManager.NETWORK_PROVIDER,uncertain);
            dates.setForeground(true);pump(60);
            String warning=card.getContentDescription().toString();
            assertTrue(warning,warning.contains("Check time zone")&&!warning.contains("Iftar"));
            dates.setForeground(false);
            now.set(ZonedDateTime.parse("2027-02-08T11:00+05:30[Asia/Kolkata]"));
            manager.setLastKnownLocation(LocationManager.NETWORK_PROVIDER,fix(24.86,67.05));
            dates.setForeground(true);pump(60);
            String nearby=card.getContentDescription().toString();
            assertTrue(nearby,nearby.contains("Near Karachi")&&nearby.contains("Check time zone")&&!nearby.contains("Iftar"));
            assertTrue(findDateItem(sheet,"City time").performClick());pump(60);
            assertTrue(card.getContentDescription().toString().contains("Local Iftar"));
            SunsetPlaces places=SunsetPlaces.get(activity);
            assertFalse("A neighbouring zone prevents inference",places.closeToCentre(
                    fix(-4.3,15.3),places.city("Kinshasa")));
        }
    }

    @Test public void manualCityOwnsItsDateAndCancelsPendingLocation() throws Exception {
        readyApplication();
        QuranApp app=(QuranApp)RuntimeEnvironment.getApplication();
        ShadowLocationManager manager=networkOnly(app);
        Shadows.shadowOf(app).grantPermissions(SunsetLocation.PERMISSION);
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            host.create().start().resume().visible();pump(300);
            MainActivity activity=host.get();
            SunsetPlaces places=SunsetPlaces.get(activity);
            assertEquals("Kolkata",places.reference(ZoneId.of("Asia/Calcutta")).name);
            assertNull(places.reference(ZoneId.of("UTC")));
            assertEquals("Asia/Kolkata",places.city("Port Blair").zone);
            assertTrue(places.choices().length>=450);
            try(var aliases=new java.io.BufferedReader(new java.io.InputStreamReader(
                    activity.getResources().openRawResource(R.raw.sunset_names),java.nio.charset.StandardCharsets.UTF_8))){
                String line;
                while((line=aliases.readLine())!=null){
                    if(line.startsWith("#")||line.isEmpty())continue;
                    String[] row=line.split("\t");
                    assertNotNull(row[0],places.city(row[0]));
                    for(int i=1;i<row.length;i++){
                        assertTrue(row[i],places.search(activity,row[i],ZoneId.of("Asia/Kolkata"))
                                .contains(places.city(row[0])));
                    }
                }
            }
            for(SunsetPlaces.Place place:places.choices()){
                assertTrue(place.name,Math.abs(place.lat)<90&&Math.abs(place.lon)<=180);
                assertNotNull(place.name,places.city(place.name));
            }
            LinearLayout screen=new LinearLayout(activity),sheet=new LinearLayout(activity);
            screen.setOrientation(LinearLayout.VERTICAL);
            TodayDates dates=new TodayDates(activity,false,()->sheet,(s,a)->fail(),
                    ()->ZonedDateTime.parse("2027-02-08T02:00+05:30[Asia/Kolkata]"));
            screen.addView(dates);screen.addView(sheet);activity.setContentView(screen);pump(90);
            View card=findDateItem(dates,null);
            assertTrue(card.performClick());pump(45);
            assertTrue(findDateItem(sheet,"Choose city").performClick());pump(120);
            android.app.AlertDialog dialog=ShadowAlertDialog.getLatestAlertDialog();
            android.widget.ListView list=dialog.getListView();
            EditText search=(EditText)findDateItem(dialog.getWindow().getDecorView(),"");
            assertNotNull(search);
            assertEquals(0,dialog.getWindow().getAttributes().flags
                    & android.view.WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM);
            for(String query:new String[]{"Sri Vijaya Puram","portblair","अंडमान","पोर्ट ब्लेयर","پورٹ بلیئر"}){
                search.setText(query);pump(30);
                assertEquals(query,1,list.getCount());
                assertEquals("Port Blair",list.getItemAtPosition(0).toString());
            }
            search.setText("دہلی");pump(30);
            assertEquals("Delhi",list.getItemAtPosition(0).toString());
            search.setText("बॉम्बे-NotListed");pump(30);
            assertEquals(0,list.getCount());
            assertTrue(findDateItem(dialog.getWindow().getDecorView(),"No match.",true).isShown());
            search.setText("Mecca");pump(30);
            assertEquals("Makkah",list.getItemAtPosition(0).toString());
            search.setText("");pump(30);
            assertTrue(list.getCount()>=450);
            assertEquals("Asia/Kolkata",((SunsetPlaces.Place)list.getItemAtPosition(0)).zone);
            search.setText("new yo");
            long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(5);
            while(list.getCount()!=1&&System.nanoTime()<deadline){pump(30);Thread.sleep(10);}
            assertEquals(1,list.getCount());
            assertEquals("New York",list.getItemAtPosition(0).toString());
            manager.simulateLocation(fix(11.62,92.73)); // Delivered after the manual selection.
            assertTrue(list.performItemClick(null,0,0));pump(120);
            assertTrue(manager.getLocationUpdateListeners().isEmpty());
            String city=card.getContentDescription().toString();
            assertTrue(city,city.contains("New York")&&city.contains("7 Feb 2027")&&city.contains("29 Sha'ban"));
            assertTrue(findDateItem(sheet,"Phone time").performClick());pump(60);
            assertTrue(card.getContentDescription().toString().contains("8 Feb 2027"));
            assertTrue(findDateItem(sheet,"Automatic").performClick());pump(60);
            assertTrue(card.getContentDescription().toString().contains("Local sunset"));
            manager.setLastKnownLocation(LocationManager.NETWORK_PROVIDER,null);
            manager.setLastKnownLocation(LocationManager.PASSIVE_PROVIDER,null);
            dates.setForeground(false);dates.setForeground(true);pump(60);
            assertFalse(manager.getLocationUpdateListeners().isEmpty());
            activity.setContentView(new View(activity));pump(60);
            assertTrue(manager.getLocationUpdateListeners().isEmpty());
        }
    }

    private static View findDateItem(View view,String label){return findDateItem(view,label,false);}
    private static View findDateItem(View view,String label,boolean partial){
        if(label==null && view instanceof DateStrip)return view;
        if(label!=null && view instanceof TextView){
            String value=((TextView)view).getText().toString();
            if(partial?value.contains(label):value.equals(label))return view;
        }
        if(view instanceof ViewGroup)for(int i=0;i<((ViewGroup)view).getChildCount();i++){
            View result=findDateItem(((ViewGroup)view).getChildAt(i),label,partial);
            if(result!=null)return result;
        }
        return null;
    }

    @Test public void pendingSearchTurnsPagesUntilResultsOrClear() throws Exception {
        readyApplication();
        QuranApp app=(QuranApp)RuntimeEnvironment.getApplication();
        // Hold only the worker that resolves the reference. The UI uses its real search lifecycle.
        CountDownLatch release=new CountDownLatch(1);
        app.searchDetailsWorker.submit(()->{release.await(30,TimeUnit.SECONDS);return null;});
        try(ActivityController<MainActivity> host=Robolectric.buildActivity(MainActivity.class)){
            host.create().start().resume().visible();pump(450);
            MainActivity activity=host.get();invoke(activity,"searchScreen");pump(300);
            View progress=view(activity,"searchProgress");
            assertTrue(progress instanceof QuranSearchLoader);
            assertEquals(View.GONE,progress.getVisibility());
            snapshot(activity,"search-idle.png");
            for(String label:new String[]{"2:255","आयतुल कुर्सी","الصبر","नमाज़","दिल का सुकून"}){
                View chip=findDescription(view(activity,"root"),"Search for "+label);
                assertNotNull(chip);assertTouchTarget(view(activity,"body"),chip,label);
                assertCompleteText((TextView)chip,label);
            }
            View example=findDescription(view(activity,"root"),"Search for 2:255");
            assertNotNull(example);assertTrue(example.performClick());pump(180);
            assertWithin(view(activity,"body"),progress,"Search illustration");
            assertEquals("Searching",progress.getContentDescription());
            assertEquals(View.GONE,view(activity,"searchStatus").getVisibility());
            snapshot(activity,"search-page-turn.png");
            Bitmap first=render(progress);pump(360);
            assertFalse("The lens and page move before a result arrives",first.sameAs(render(progress)));
            EditText query=(EditText)view(activity,"searchField");
            query.setText("");pump(30);
            assertEquals("Clearing cancels loading",View.GONE,progress.getVisibility());

            // With effects off, keep a visible stationary indicator for the entire wait.
            Glass.appearance.reducedEffects=true;
            query.setText("2:255");pump(180);
            assertTrue(progress.isShown());
            Bitmap still=render(progress);pump(300);
            assertTrue("Reduced effects stops motion",still.sameAs(render(progress)));
            release.countDown();awaitReferencePreview(activity,"2:255");
            snapshot(activity,"search-ayah.png");
        }finally{release.countDown();Glass.appearance.reducedEffects=false;}
    }

    private static Bitmap render(View view){
        Bitmap image=Bitmap.createBitmap(view.getWidth(),view.getHeight(),Bitmap.Config.ARGB_8888);
        view.draw(new Canvas(image));return image;
    }

    @Test @Config(qualifiers="w360dp-h800dp-xhdpi")
    public void yusufReaderAndLiveControls() throws Exception { exerciseAudio("yusuf",1f); }

    @Test @Config(qualifiers="w320dp-h568dp-mdpi")
    public void compactReaderAndAudio() throws Exception { exerciseAudio("small",1f); }

    @Test @Config(qualifiers="ldrtl-w320dp-h640dp-mdpi")
    public void largeTextAudioWithPinnedStart() throws Exception { exerciseAudio("large-rtl",2f); }

    private void exerciseAudio(String device,float scale)throws Exception{
        RuntimeEnvironment.setFontScale(scale);readyApplication();
        QuranApp app=(QuranApp)RuntimeEnvironment.getApplication();
        AudioLifecycleTest.installVoices(app);
        AtomicReference<MediaPlayer> decoder=new AtomicReference<>();
        ShadowMediaPlayer.setCreateListener((player,shadow)->decoder.set(player));
        ShadowMediaPlayer.setMediaInfoProvider(source->new ShadowMediaPlayer.MediaInfo(18_967,-1));
        app.getSharedPreferences("recitation",0).edit().putString("listeningMode","BOTH").apply();
        ServiceController<RecitationService> service=Robolectric.buildService(RecitationService.class).create();
        try(ActivityController<MainActivity> controller=Robolectric.buildActivity(MainActivity.class)){
            controller.create().start().resume().visible();pump(450);
            MainActivity activity=controller.get();
            invoke(activity,"open",new Class<?>[]{int.class,int.class},12,4);pump(600);
            View root=view(activity,"root");
            snapshot(activity,device+"-idle.png");
            assertSeparate(view(activity,"voiceDock"),view(activity,"readerScroll"),"Microphone and scripture");
            assertEquals(View.GONE,view(activity,"recitationBanner").getVisibility());
            View pill=findDescription(root,"12:4 से सुनें");assertNotNull(pill);
            assertTouchTarget(view(activity,"readerScroll"),pill,"Direct jump includes the number");
            Field dialog=MainActivity.class.getDeclaredField("recitationControlsDialog");dialog.setAccessible(true);
            assertTrue(findDescription(root,"तिलावत और ऑडियो").performClick());pump(300);
            RecitationSheet idle=(RecitationSheet)dialog.get(activity);
            View idleSheet=idle.getWindow().getDecorView();
            assertTouchTarget(idleSheet,findLabel(idleSheet,"12:4 से सुनें"),"Listen before playback");
            assertFalse(findDescription(idleSheet,"तिलावत बंद करें").isShown());
            assertNull(Shadows.shadowOf(app).getNextStartedService());
            snapshotSheet(activity,idle,device+"-listen.png");
            idle.dismiss();pump(250);
            assertTrue(pill.performClick());pump(60);
            Intent play=Shadows.shadowOf(app).getNextStartedService();assertNotNull(play);
            assertEquals(RecitationService.PLAY,play.getAction());assertEquals(12,play.getIntExtra("surah",0));assertEquals(4,play.getIntExtra("ayah",0));
            service.get().onStartCommand(play,0,1);pump(30);
            app.recitationWorker.submit(()->{}).get(10,TimeUnit.SECONDS);pump(40);
            Shadows.shadowOf(decoder.get()).invokePreparedListener();
            Shadows.shadowOf(decoder.get()).setCurrentPosition(6000);pump(450);
            assertTrue(decoder.get().isPlaying());assertNotNull(app.timeline);
            assertTouchTarget(view(activity,"readerScroll"),pill,"Playing reference");
            snapshot(activity,device+"-playing.png");
            assertTrue(pill.isSelected());assertTouchTarget(root,view(activity,"recitationBannerToggle"),"Pause");
            assertTrue(view(activity,"recitationBannerInfo").performClick());pump(500);
            RecitationSheet panel=(RecitationSheet)dialog.get(activity);
            View sheet=panel.getWindow().getDecorView();
            assertNotNull(findDescription(sheet,"ऑडियो की स्थिति"));
            snapshotSheet(activity,panel,device+"-audio.png");
            assertFalse(view(activity,"recitationBannerToggle").isShown());
            assertTrue(findDescription(sheet,"तिलावत रोकें").isShown());
            assertFalse(findLabel(sheet,"12:4 से सुनें").isShown());
            assertTrue(findDescription(sheet,"तिलावत रोकें").performClick());
            Intent pause=Shadows.shadowOf(app).getNextStartedService();
            assertEquals(RecitationService.PAUSE,pause.getAction());
            service.get().onStartCommand(pause,0,2);pump(200);
            assertFalse(decoder.get().isPlaying());
            assertNotNull(findDescription(sheet,"तिलावत जारी रखें"));
            panel.dismiss();pump(350);snapshot(activity,device+"-paused.png");
            assertTrue(view(activity,"recitationBannerToggle").isShown());
            if(device.equals("yusuf")){
                invoke(activity,"searchScreen");pump(300);
                assertTouchTarget(root,view(activity,"recitationBannerToggle"),"Resume from search");
                assertSeparate(view(activity,"activeScroll"),view(activity,"recitationBanner"),"Results and player");
                snapshot(activity,"search-paused.png");
                activity.onBackPressed();pump(400);
                assertTrue(view(activity,"recitationBannerToggle").isShown());
            }
            invoke(activity,"audioControls",new Class<?>[]{com.aaris.quran.core.Ayah.class},app.content.ayah("Q:12:5"));
            pump(400);panel=(RecitationSheet)dialog.get(activity);sheet=panel.getWindow().getDecorView();
            snapshotSheet(activity,panel,device+"-other.png");
            TextView start=findLabel(sheet,"12:5 से सुनें");
            assertTouchTarget(sheet,start,"Start from a different ayah");
            assertCompleteText(start,"Start from a different ayah");
            if(scale==1f){
                assertTouchTarget(sheet,findLabel(sheet,"सूरह के अंत तक चलाएँ"),"Continue");
                changeOption(sheet,"गति · 1×",2);
                changeOption(sheet,"दोहराव · बंद",3);
                SharedPreferences listening=app.getSharedPreferences("recitation",0);
                assertEquals(125,ListeningMode.speed(listening));assertEquals(ListeningMode.FOREVER,ListeningMode.repeats(listening));
                assertCompleteText(findLabel(sheet,"गति · 1.25×"),"Selected speed");
                assertCompleteText(findLabel(sheet,"दोहराव · ∞"),"Selected repeat");
                assertFalse(decoder.get().isPlaying());
            }
            assertTrue(findLabel(sheet,"उर्दू").performClick());pump(100);
            assertTrue("Changing mode keeps the same sheet",panel.isShowing());
            assertEquals("TRANSLATION",app.getSharedPreferences("recitation",0).getString("listeningMode",""));
            assertNull("Settings must not resume a paused service",Shadows.shadowOf(app).getNextStartedService());
            assertTrue(findDescription(sheet,"तिलावत बंद करें").performClick());
            assertNotNull(Shadows.shadowOf(app).getNextStoppedService());
            service.destroy();service=null;pump(450);
            assertFalse(app.recitationActive);
            snapshotSheet(activity,panel,device+"-start.png");
            assertTouchTarget(sheet,start,"Idle start action");
            assertTrue(start.performClick());pump(300);
            assertEquals(5,Shadows.shadowOf(app).getNextStartedService().getIntExtra("ayah",0));
            assertTrue(((LinearLayout)view(activity,"bottom")).getChildAt(0).performClick());pump(450);
            assertNull(findDescription(root,"Reciter & downloads"));
            assertNull(findLabel(root,"Reciter & downloads"));
            snapshot(activity,device+"-today.png");
        }finally{if(service!=null)service.destroy();}
    }
    private static void changeOption(View sheet,String label,int index){
        assertTrue(((View)findLabel(sheet,label).getParent()).performClick());
        PopupMenu popup=ShadowPopupMenu.getLatestPopupMenu();assertNotNull(popup);
        assertTrue(popup.getMenu().performIdentifierAction(index,0));popup.dismiss();pump(150);
    }

    @Test @Config(qualifiers="w360dp-h800dp-mdpi")
    public void hadithTextAndNavigationClearTheMicrophone()throws Exception{
        readyApplication();
        QuranApp app=(QuranApp)RuntimeEnvironment.getApplication();
        long until=System.nanoTime()+TimeUnit.SECONDS.toNanos(90);
        while(app.hadithLoading&&System.nanoTime()<until){pump(45);Thread.sleep(10);}
        assertNotNull(app.hadithLoadError,app.hadith);
        HadithStore.Record record=app.hadith.searchPage("bukhari 1",8,0).hits.get(0).record;
        try(ActivityController<MainActivity> controller=Robolectric.buildActivity(MainActivity.class)){
            controller.create().start().resume().visible();pump(300);
            MainActivity activity=controller.get();
            invoke(activity,"hadithRecord",new Class<?>[]{String.class},record.id);
            until=System.nanoTime()+TimeUnit.SECONDS.toNanos(15);
            while(view(activity,"hadithVoiceText")==null&&System.nanoTime()<until){pump(30);Thread.sleep(10);}
            pump(500);
            View text=view(activity,"hadithVoiceText"),mic=view(activity,"hadithVoiceDock");
            assertNotNull(text);assertNotNull(mic);assertTrue(mic.isShown());
            assertFalse(view(activity,"voiceDock").isShown());
            assertTrue("Mic stays in the Hadith header",rect(mic)[3]<=rect(text)[1]);
            assertSeparate(mic,findDescription(mic.getRootView(),"Back"),"Hadith navigation and microphone");
            snapshot(mic.getRootView(),"hadith-reader.png");
        }
    }

    @Test @Config(qualifiers="w320dp-h568dp-mdpi")
    public void audioLanguageTracksTranslation()throws Exception{
        readyApplication();
        try(ActivityController<MainActivity> controller=Robolectric.buildActivity(MainActivity.class)){
            controller.create().start().resume().visible();pump(300);
            MainActivity activity=controller.get();
            for(String[] data:new String[][]{{"english_rwwad","Recitation & audio","Listen from 12:4","Arabic + Urdu"},
                    {"urdu_junagarhi","تلاوت اور آڈیو","12:4 سے سنیں","عربی + اردو"}}){
                set(activity,"translationId",data[0]);
                invoke(activity,"open",new Class<?>[]{int.class,int.class},12,4);pump(400);
                assertTrue(findDescription(view(activity,"root"),data[1]).performClick());pump(300);
                Field dialog=MainActivity.class.getDeclaredField("recitationControlsDialog");dialog.setAccessible(true);
                RecitationSheet panel=(RecitationSheet)dialog.get(activity);
                View sheet=panel.getWindow().getDecorView();
                assertTouchTarget(sheet,findLabel(sheet,data[2]),"Localized listen");
                TextView both=findLabel(sheet,data[3]);assertTrue(both.performClick());pump(180);
                assertTrue(both.isSelected());assertCompleteText(both,"Localized segment");
                snapshotSheet(activity,panel,data[0]+"-listen.png");panel.dismiss();pump(150);
            }
        }
    }

    private static TextView findLabel(View view,String value){
        if(view instanceof TextView&&value.contentEquals(((TextView)view).getText()))return (TextView)view;
        if(view instanceof ViewGroup)for(int i=0;i<((ViewGroup)view).getChildCount();i++){
            TextView match=findLabel(((ViewGroup)view).getChildAt(i),value);
            if(match!=null)return match;
        }
        return null;
    }

    @Test public void coldReaderSearchAndReaderRebuildKeepDockClear() throws Exception {
        readyApplication();
        try(ActivityController<MainActivity> controller=Robolectric.buildActivity(MainActivity.class)){
            controller.create();pump(0);
            MainActivity activity=controller.get();
            assertEquals("Inactive banner is initialized before attachment",View.GONE,view(activity,"operationBanner").getVisibility());
            controller.start().resume().visible();pump(600);
            assertReaderDock(activity,"cold reader");snapshot(activity,"cold-reader-layout.png");
            invoke(activity,"searchScreen");pump(450);
            assertEquals("Search does not leave an empty operation panel",View.GONE,view(activity,"operationBanner").getVisibility());
            assertRightCorner(activity);
            int[] root=rect(view(activity,"root")),dock=rect(view(activity,"voiceDock"));
            assertTrue("Search dock clears the viewport edge",dock[3]<=root[3]-12);
            assertSeparate(view(activity,"voiceDock"),view(activity,"activeScroll"),"Search result text");
            assertSeparate(view(activity,"voiceDock"),view(activity,"searchField"),"Search field");
            snapshot(activity,"single-mic-search.png");
            invoke(activity,"open",new Class<?>[]{int.class,int.class},2,255);pump(600);
            assertReaderDock(activity,"search to reader");
            set(activity,"quietReader",true);invoke(activity,"show");pump(450);
            assertEquals(View.GONE,view(activity,"bottom").getVisibility());assertRightCorner(activity);
            set(activity,"quietReader",false);invoke(activity,"show");pump(450);
            assertReaderDock(activity,"navigation restored");snapshot(activity,"reader-rebuilt-layout.png");
        }
    }

    @Test @Config(qualifiers="ldrtl-w320dp-h800dp-mdpi")
    public void largeTextAndRtlKeepStatusAndStopButtonReachable() throws Exception {
        RuntimeEnvironment.setFontScale(2f);readyApplication();
        try(ActivityController<MainActivity> controller=Robolectric.buildActivity(MainActivity.class)){
            controller.create();pump(0);controller.start().resume().visible();pump(600);
            MainActivity activity=controller.get();
            assertNavigationLabels(activity);
            VoiceDock dock=(VoiceDock)view(activity,"voiceDock");
            String detail="Listening for Arabic, Hindi and English search. Tap Stop when finished.";
            // Feed the real view a state to test geometry. No fake microphone or recognition result.
            dock.update(true,false,PersistentVoiceController.State.LISTENING,detail);pump(450);
            TextView status=(TextView)((LinearLayout)dock.getChildAt(0)).getChildAt(0);View button=dock.getChildAt(1);
            assertEquals("The dock remains on the physical right in RTL",View.LAYOUT_DIRECTION_LTR,dock.getLayoutDirection());
            assertReaderDock(activity,"large text RTL");
            assertTrue("Status remains within the viewport",rect(status)[0]>=8);
            assertTrue("Large-font status has usable text width",status.getWidth()-status.getPaddingLeft()-status.getPaddingRight()>=100);
            assertNotNull(status.getLayout());
            for(int line=0;line<status.getLayout().getLineCount();line++)assertEquals("Concise listening state stays readable at 200%",0,status.getLayout().getEllipsisCount(line));
            assertTrue("Full provider detail is available to accessibility",status.getContentDescription().toString().contains(detail));
            assertTrue("Stop touch target stays at least48dp",button.getWidth()>=48&&button.getHeight()>=48);
            assertEquals("Stop is exposed as a button","android.widget.Button",button.getAccessibilityClassName().toString());
            snapshot(activity,"font2-rtl-voice-status-test-state.png");
            dock.setHighContrast(false);
            Object ripple=button.getBackground(),panel=dock.getChildAt(0).getBackground();
            dock.update(true,false,PersistentVoiceController.State.HEARING,detail);
            dock.setHighContrast(false);
            assertSame("Speech state changes retain the active ripple",ripple,button.getBackground());
            assertSame(panel,dock.getChildAt(0).getBackground());
            dock.setHighContrast(true);
            assertNotSame("High contrast still replaces the background",ripple,button.getBackground());
            Object contrast=button.getBackground();
            Glass.apply(Glass.appearance);
            dock.setHighContrast(true);
            assertNotSame("A reapplied palette refreshes the same contrast setting",contrast,button.getBackground());
        }
    }

    @Test @Config(qualifiers="ldrtl-w320dp-h800dp-mdpi")
    public void liveRecitationPreviewStaysSeparateReadableAndClearsWhenStopped() throws Exception {
        RuntimeEnvironment.setFontScale(2f);readyApplication();
        try(ActivityController<MainActivity> controller=Robolectric.buildActivity(MainActivity.class)){
            controller.create();pump(0);controller.start().resume().visible();pump(600);
            MainActivity activity=controller.get();VoiceDock dock=(VoiceDock)view(activity,"voiceDock");
            String original="بسم الله الرحمن الرحيم الحمد لله رب العالمين";
            dock.update(true,true,PersistentVoiceController.State.HEARING,"Listening to Arabic on device");
            dock.transcript(original,false,"1:2");dock.level(.9f);pump(150);
            LinearLayout panel=(LinearLayout)dock.getChildAt(0);
            TextView heard=(TextView)panel.getChildAt(1);View button=dock.getChildAt(1);
            assertReaderDock(activity,"live recitation at large text");
            assertTouchTarget(view(activity,"root"),button,"Stop microphone");
            assertTrue("The heard words are explicitly labelled as recognition",heard.getText().toString().contains("Hearing: "+original));
            assertTrue("The current reader reference is distinct from recognized text",heard.getText().toString().startsWith("Reader 1:2"));
            assertEquals("Rapid provisional words are not a TalkBack live announcement",View.ACCESSIBILITY_LIVE_REGION_NONE,heard.getAccessibilityLiveRegion());
            assertFalse("The focused options control does not announce every provisional word",panel.getContentDescription().toString().contains(original));
            String optionsDescription=panel.getContentDescription().toString();
            dock.transcript("قل هو الله أحد",false,"112:1");
            assertEquals("Partial revisions keep the options accessibility label stable",optionsDescription,panel.getContentDescription().toString());
            dock.transcript(original,false,"1:2");
            assertEquals("The stop icon stays fully readable during level changes",1f,button.getAlpha(),.001f);
            assertTrue("The compact heard preview stays within the reader width",rect(heard)[0]>=8);
            assertEquals("Live words replace the duplicate hearing label",View.GONE,panel.getChildAt(0).getVisibility());
            int listeningHeight=dock.getHeight(),listeningWidth=dock.getWidth();
            dock.transcript("قل",false,"1:2");pump(80);
            assertEquals("Partial length cannot bounce the reading margin",listeningHeight,dock.getHeight());
            assertEquals("The current ayah label stays in one place",listeningWidth,dock.getWidth());
            dock.transcript(original,false,"1:2");pump(80);
            String preview=heard.getLayout().getText().toString();
            assertTrue("Even at 2x size the latest recognized word stays visible",preview.contains("العالمين"));
            assertTrue("The source location remains distinct from recognized speech",preview.contains("1:2"));
            assertEquals("The new word is not hidden by a second end ellipsis",0,
                    heard.getLayout().getEllipsisCount(heard.getLayout().getLineCount()-1));
            snapshot(activity,"font2-rtl-live-recitation.png");
            dock.update(true,true,PersistentVoiceController.State.PROCESSING,"Recognizing your phrase");pump(80);
            assertEquals("An endpoint cannot shift the reading margin",listeningHeight,dock.getHeight());
            assertEquals(View.GONE,panel.getChildAt(0).getVisibility());
            assertTrue(heard.getText().toString().contains("Checking: "+original));
            dock.transcript(original,true,"1:2");pump(30);
            assertTrue(heard.getText().toString().contains("Heard: "+original));
            dock.update(false,true,PersistentVoiceController.State.OFF,"Microphone off");pump(400);
            assertEquals("Stopping clears recognition text", "",heard.getText().toString());
            assertEquals(View.GONE,heard.getVisibility());
            assertFalse("Stopped accessibility text retains no prior utterance",panel.getContentDescription().toString().contains(original));
        }
    }

    @Test @Config(qualifiers="ldrtl-w320dp-h800dp-mdpi")
    public void largeTextRtlSearchControlsAndSourceResultsRemainReachable() throws Exception {
        RuntimeEnvironment.setFontScale(2f);readyApplication();
        try(ActivityController<MainActivity> controller=Robolectric.buildActivity(MainActivity.class)){
            controller.create();pump(0);controller.start().resume().visible();pump(600);
            MainActivity activity=controller.get();invoke(activity,"searchScreen");pump(450);
            EditText query=(EditText)view(activity,"searchField");
            String original="सूरह पच्चीस आयत बत्तीस";query.setText(original);pump(180);
            awaitReferencePreview(activity,"25:32");
            assertEquals("Layout never changes the remembered wording",original,query.getText().toString());

            View root=view(activity,"root");assertWithin(root,query,"Search input");
            assertTrue("The search input retains its full touch height",query.getHeight()>=dp(query,56));
            View clear=findDescription(root,"Clear search"),submit=findDescription(root,"Search now");
            assertNotNull(clear);assertNotNull(submit);
            assertTouchTarget(root,clear,"Clear search");assertTouchTarget(root,submit,"Search now");
            assertSeparate(clear,submit,"Clear and Search actions");
            assertTrue("Search actions cannot cover the editor",rect(query)[3]<=Math.min(rect(clear)[1],rect(submit)[1]));
            View[] scopes={findDescription(root,"All, selected"),findDescription(root,"Quran"),findDescription(root,"Hadith")};
            for(View scope:scopes)assertNotNull("Every corpus control is present",scope);
            for(int selected=0;selected<scopes.length;selected++){
                assertTrue("Every corpus control can be selected",scopes[selected].performClick());pump(180);
                for(int at=0;at<scopes.length;at++){
                    TextView label=(TextView)scopes[at];String name="Corpus control "+at;
                    assertEquals("The selected corpus stays exposed to accessibility",at==selected,label.isSelected());
                    assertTouchTarget(root,label,name);assertCompleteText(label,name);
                    assertEquals("A corpus name never splits even when selected",1,label.getLayout().getLineCount());
                    float scaled=android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP,14,label.getResources().getDisplayMetrics());
                    assertEquals("Corpus labels preserve the selected accessibility text scale",scaled,label.getTextSize(),.5f);
                    for(int other=0;other<at;other++)assertSeparate(scopes[other],label,"Corpus controls");
                }
            }
            assertTrue("Return to the combined search for the final preview",scopes[0].performClick());pump(180);
            awaitReferencePreview(activity,"25:32");assertEquals(original,query.getText().toString());
            assertTrue("A usable scrollable result viewport remains",view(activity,"body").getHeight()>=dp(query,48));
            assertRightCorner(activity);snapshot(activity,"font2-rtl-search-controls.png");
        }
    }

    @Test public void appearancePreviewsStayOpaqueAndStableAcrossFramesAndResize() throws Exception {
        readyApplication();
        try(ActivityController<MainActivity> controller=Robolectric.buildActivity(MainActivity.class)){
            controller.create().start().resume().visible();pump(30);
            android.app.Dialog studio=AppearanceStudio.show(controller.get(),"","",false,()->{});
            try{
                View root=studio.getWindow().getDecorView();
                for(String preset:Appearance.PRESETS){
                    String description=preset+" appearance preset";
                    View card=findDescription(root,description);
                    if(card==null)card=findDescription(root,description+", selected");
                    assertNotNull(preset,card);
                    View scene=((ViewGroup)card).getChildAt(0);
                    for(int width:new int[]{88,144}){
                        scene.layout(0,0,width,62);
                        Bitmap first=Bitmap.createBitmap(width,62,Bitmap.Config.ARGB_8888);
                        Bitmap next=Bitmap.createBitmap(width,62,Bitmap.Config.ARGB_8888);
                        scene.draw(new Canvas(first));scene.draw(new Canvas(next));
                        assertEquals(preset+" has a solid base",255,android.graphics.Color.alpha(first.getPixel(width/2,31)));
                        assertEquals(preset+" covers the resized right edge",255,android.graphics.Color.alpha(first.getPixel(width-10,31)));
                        assertTrue(preset+" must not fade on redraw",first.sameAs(next));
                    }
                }
            }finally{studio.dismiss();}
        }
    }

    private static void awaitReferencePreview(MainActivity activity,String coordinate)throws Exception{
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(20);
        while(view(activity,"searchProgress").getVisibility()==View.VISIBLE&&System.nanoTime()<deadline){pump(30);Thread.sleep(10);}
        assertEquals("The exact source preview finishes at large font size",View.GONE,view(activity,"searchProgress").getVisibility());
        TextView status=(TextView)view(activity,"searchStatus");
        assertFalse("The preview has no hidden load failure",status.isClickable());
        assertTrue("The ready reference remains visible",status.getText().toString().contains(coordinate));
        pump(45);
    }

    private static void readyApplication()throws Exception{
        QuranApp app=(QuranApp)RuntimeEnvironment.getApplication();AtomicBoolean ready=new AtomicBoolean();app.ready(()->ready.set(true));
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(90);
        while(!ready.get()&&System.nanoTime()<deadline){pump(30);Thread.sleep(10);}
        assertTrue("Actual app content loaded",ready.get());assertNull(app.loadError);
    }
    private static void pump(long millis){
        if(millis==0){Shadows.shadowOf(Looper.getMainLooper()).idle();return;}
        // Vsync is triggered by clock advancement. One long idleFor jump is only one frame.
        for(long elapsed=0;elapsed<millis;elapsed+=15)Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(Math.min(15,millis-elapsed)));
    }
    private static void assertReaderDock(MainActivity activity,String context)throws Exception{
        assertEquals(context+": inactive operation banner",View.GONE,view(activity,"operationBanner").getVisibility());
        View dock=view(activity,"voiceDock"),nav=view(activity,"bottom");int[] d=rect(dock),n=rect(nav);
        assertEquals(context+": navigation visible",View.VISIBLE,nav.getVisibility());
        assertTrue(context+": mic bottom "+d[3]+" must clear navigation top "+n[1],d[3]<=n[1]-12);
        assertRightCorner(activity);
    }
    private static void assertRightCorner(MainActivity activity)throws Exception{
        int[] d=rect(view(activity,"voiceDock")),r=rect(view(activity,"root"));
        assertTrue("Dock keeps a right gutter",d[2]<=r[2]-12&&d[2]>=r[2]-24);
        assertTrue("Dock remains inside viewport",d[0]>=r[0]&&d[1]>=r[1]&&d[3]<=r[3]);
    }
    private static void assertNavigationLabels(MainActivity activity)throws Exception{
        LinearLayout navigation=(LinearLayout)view(activity,"bottom");
        String[] titles={"Today","Quran","Hadith","Recall"};assertEquals(titles.length,navigation.getChildCount());
        for(int at=0;at<titles.length;at++){
            LinearLayout item=(LinearLayout)navigation.getChildAt(at);TextView label=(TextView)item.getChildAt(1);
            assertEquals(titles[at],label.getText().toString());assertTouchTarget(view(activity,"root"),item,titles[at]);
            assertCompleteText(label,titles[at]);assertEquals("A navigation word never splits across lines: "+titles[at],1,label.getLayout().getLineCount());
            float scaled=android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP,11,label.getResources().getDisplayMetrics());
            assertEquals("Navigation preserves the selected accessibility text scale",scaled,label.getTextSize(),.5f);
        }
    }
    private static void assertCompleteText(TextView text,String name){
        assertNotNull(name+" has laid-out text",text.getLayout());
        int available=text.getWidth()-text.getCompoundPaddingLeft()-text.getCompoundPaddingRight();
        for(int line=0;line<text.getLayout().getLineCount();line++){
            assertEquals(name+" is never ellipsized",0,text.getLayout().getEllipsisCount(line));
            assertTrue(name+" stays within its text width",text.getLayout().getLineWidth(line)<=available+1);
        }
        assertEquals(name+" includes the complete label",text.length(),text.getLayout().getLineEnd(text.getLayout().getLineCount()-1));
        assertTrue(name+" has room for every line",text.getHeight()-text.getCompoundPaddingTop()-text.getCompoundPaddingBottom()>=text.getLayout().getHeight());
    }
    private static void assertTouchTarget(View root,View control,String name){
        assertWithin(root,control,name);
        assertTrue(name+" remains at least48dp wide",control.getWidth()>=dp(control,48));
        assertTrue(name+" remains at least48dp high",control.getHeight()>=dp(control,48));
    }
    private static void assertWithin(View root,View control,String name){
        assertTrue(name+" is shown",control.isShown());int[] r=rect(root),c=rect(control);
        assertTrue(name+" remains fully within the viewport",c[0]>=r[0]&&c[1]>=r[1]&&c[2]<=r[2]&&c[3]<=r[3]);
    }
    private static void assertSeparate(View first,View second,String name){
        int[] a=rect(first),b=rect(second);
        assertFalse(name+" have separate touch regions",a[0]<b[2]&&b[0]<a[2]&&a[1]<b[3]&&b[1]<a[3]);
    }
    private static int dp(View view,int value){return Math.round(value*view.getResources().getDisplayMetrics().density);}
    private static View findDescription(View view,String description){
        if(description.contentEquals(view.getContentDescription()==null?"":view.getContentDescription()))return view;
        if(view instanceof ViewGroup)for(int at=0;at<((ViewGroup)view).getChildCount();at++){
            View found=findDescription(((ViewGroup)view).getChildAt(at),description);if(found!=null)return found;
        }
        return null;
    }
    private static int[] rect(View view){int[] at=new int[2];view.getLocationInWindow(at);return new int[]{at[0],at[1],at[0]+view.getWidth(),at[1]+view.getHeight()};}
    private static View view(MainActivity activity,String name)throws Exception{Field f=MainActivity.class.getDeclaredField(name);f.setAccessible(true);return (View)f.get(activity);}
    private static void set(MainActivity activity,String name,Object value)throws Exception{Field f=MainActivity.class.getDeclaredField(name);f.setAccessible(true);f.set(activity,value);}
    private static void invoke(MainActivity activity,String name)throws Exception{invoke(activity,name,new Class<?>[0]);}
    private static void invoke(MainActivity activity,String name,Class<?>[] types,Object...args)throws Exception{Method m=MainActivity.class.getDeclaredMethod(name,types);m.setAccessible(true);m.invoke(activity,args);}
    static void snapshot(MainActivity activity,String filename)throws Exception{
        snapshot(activity.getWindow().getDecorView(),filename);
    }
    private static void snapshot(View view,String filename)throws Exception{
        save(render(view),filename);
    }
    // Android renders a dialog in a separate window. Draw the two measured windows in z-order
    // with the dialog's own bottom gravity and dim amount, as a device screenshot would.
    private static void snapshotSheet(MainActivity activity,RecitationSheet dialog,String filename)throws Exception{
        Bitmap image=render(activity.getWindow().getDecorView());
        View sheet=dialog.getWindow().getDecorView();
        assertTrue(sheet.getHeight()<=image.getHeight());assertEquals(image.getWidth(),sheet.getWidth());
        Canvas canvas=new Canvas(image);
        canvas.drawARGB(Math.round(255*dialog.getWindow().getAttributes().dimAmount),0,0,0);
        canvas.translate(0,image.getHeight()-sheet.getHeight());sheet.draw(canvas);
        save(image,filename);
    }
    private static void save(Bitmap image,String filename)throws Exception{
        Path output=Path.of(System.getProperty("aaris.simulator.output"));Files.createDirectories(output);
        try(FileOutputStream stream=new FileOutputStream(output.resolve(filename).toFile())){assertTrue(image.compress(Bitmap.CompressFormat.PNG,100,stream));}
    }
}

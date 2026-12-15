package com.aaris.quran;

import static org.junit.Assert.*;

import android.app.Application;
import android.content.Context;
import com.aaris.quran.core.Recall;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;

/** Backup round trips against the real source pack and real local learning database. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=35,application=Application.class)
@LooperMode(LooperMode.Mode.PAUSED)
public final class StorageLifecycleTest {
    private Context context;
    private ContentStore content;
    private LearningStore learning;

    @Before public void openSourceAndLearning()throws Exception{
        context=RuntimeEnvironment.getApplication();content=new ContentStore(context);
        learning=new LearningStore(context);learning.getWritableDatabase();
    }
    @After public void closeStores()throws Exception{
        if(learning!=null)learning.close();if(content!=null)content.close();
        // These are source copies belonging only to this test's temporary Application.
        if(context!=null)try(java.util.stream.Stream<Path> paths=Files.walk(context.getFilesDir().toPath())){
            for(Path path:(Iterable<Path>)paths.sorted(java.util.Comparator.reverseOrder())::iterator)Files.deleteIfExists(path);
        }
    }

    @Test public void ordinaryReadingAndVoiceSettingsSurviveABackupRoundTrip()throws Exception{
        learning.event("enroll-fixture","Q:1:1",Recall.Kind.ENROLL,"Q:1:1");
        learning.event("rate-fixture","Q:1:1",Recall.Kind.GOOD,"Q:1:1");
        learning.toggleBookmark("Q:1:1");learning.note("Q:1:1","My local study note");
        learning.set("fatiha_easy_hindi","false");
        learning.set("voice_hadith_position","H:hadeethenc:official:1");
        learning.set("arabic_size","54.0");
        learning.set("language","hi");
        JSONObject backup=learning.backup();
        assertEquals("The app must be able to validate its own ordinary backup",2,learning.validateBackup(backup,content));

        // Only this test's isolated database is replaced to simulate a fresh install.
        learning.close();assertTrue(context.deleteDatabase("learning.sqlite"));
        learning=new LearningStore(context);learning.restore(backup,content);
        assertEquals("false",learning.get("fatiha_easy_hindi",""));
        assertEquals("H:hadeethenc:official:1",learning.get("voice_hadith_position",""));
        assertEquals("54.0",learning.get("arabic_size",""));
        assertEquals("My local study note",learning.note("Q:1:1"));
        assertTrue(learning.bookmarked("Q:1:1"));
        assertEquals(1,learning.states().get("Q:1:1").reviews);
        assertEquals(2,learning.events().size());
        assertEquals(2,learning.validateBackup(learning.backup(),content));
    }

    @Test public void optionalHadithCoordinatesDoNotRequireAnInstalledHadithPack()throws Exception{
        for(String id:new String[]{"H:bukhari:arabic:0:123","H:hadeethenc:official:123"}){
            JSONObject backup=emptyBackup();setting(backup,"voice_hadith_position",id);
            assertEquals(0,BackupValidator.validate(backup,content));
        }
        for(String invalid:new String[]{"Q:1:1","H:","H:bukhari:1","H:bukhari:arabic:0:1\n","H:bukhari:../../private:1","H:bukhari:arabic:0:"+"1".repeat(81)}){
            JSONObject backup=emptyBackup();setting(backup,"voice_hadith_position",invalid);
            rejects(backup);
        }
    }

    @Test public void newlySupportedSettingsStayBoundedAndCannotEnableMicrophoneConsent()throws Exception{
        for(String value:new String[]{"true","false"}){
            JSONObject backup=emptyBackup();setting(backup,"fatiha_easy_hindi",value);
            assertEquals(0,BackupValidator.validate(backup,content));
        }
        for(String value:new String[]{"True","yes","1",""}){
            JSONObject backup=emptyBackup();setting(backup,"fatiha_easy_hindi",value);rejects(backup);
        }
        for(String key:new String[]{"microphone_enabled","provider_policy","ambient_enabled","unknown_setting"}){
            JSONObject backup=emptyBackup();setting(backup,key,"true");rejects(backup);
        }
        for(String value:new String[]{"23","55","NaN","Infinity","-Infinity"}){
            JSONObject backup=emptyBackup();setting(backup,"arabic_size",value);rejects(backup);
        }
    }

    @Test public void conflictingImportRollsBackAllNewEventsAndPreservesLocalWork()throws Exception{
        learning.event("existing","Q:1:1",Recall.Kind.ENROLL,"Q:1:1");
        learning.note("Q:1:1","Keep my note");
        JSONObject backup=learning.backup();
        JSONObject existing=new JSONObject(backup.getJSONArray("event").getJSONObject(0).toString());
        JSONObject incoming=new JSONObject(existing.toString()).put("id","new-event");
        JSONObject conflict=new JSONObject(existing.toString()).put("kind","GOOD");
        backup.put("event",new JSONArray().put(incoming).put(conflict));
        try{learning.restore(backup,content);fail("Conflicting immutable event must be rejected");}
        catch(JSONException expected){assertTrue(expected.getMessage().contains("Conflicting event"));}
        List<Recall.Event> events=learning.events();
        assertEquals("An event inserted before the conflict must roll back",1,events.size());
        assertEquals("existing",events.get(0).id);assertEquals(Recall.Kind.ENROLL,events.get(0).kind);
        assertEquals("Keep my note",learning.note("Q:1:1"));
    }

    @Test public void repeatedRestoreDoesNotDuplicateReviewsOrOverwriteNewerLocalNotes()throws Exception{
        learning.event("saved-enroll","Q:1:1",Recall.Kind.ENROLL,"Q:1:1");
        learning.event("saved-review","Q:1:1",Recall.Kind.GOOD,"Q:1:1");
        learning.note("Q:1:1","Original note");JSONObject backup=learning.backup();
        learning.note("Q:1:1","Newer local note");
        learning.restore(backup,content);learning.restore(backup,content);
        assertEquals(2,learning.events().size());assertEquals(1,learning.states().get("Q:1:1").reviews);
        assertEquals("Newer local note",learning.note("Q:1:1"));
    }

    @Test public void backupSchemaAndCitationsMustBeExactIntegers()throws Exception{
        com.aaris.quran.core.Ayah first=content.ayah("Q:1:1");
        JSONObject record=new JSONObject().put("citation_id",first.id).put("arabic",first.arabic)
                .put("sha256",first.sha256).put("surah",1).put("ayah",1);
        JSONObject bundle=new JSONObject().put("schema",1).put("bundle_id","sample")
                .put("records",new JSONArray().put(record));
        JSONObject row=new JSONObject().put("id","sample").put("json",bundle.toString()).put("created",1);
        JSONObject backup=emptyBackup().put("bundle",new JSONArray().put(row));
        assertEquals(0,learning.validateBackup(backup,content));
        for(Object invalid:new Object[]{"1",1.5,4294967297L}){
            rejects(emptyBackup().put("schema",invalid));
            for(String field:new String[]{"schema","surah","ayah"}){
                JSONObject parent=field.equals("schema")?bundle:record;
                parent.put(field,invalid);
                row.put("json",bundle.toString());
                rejects(backup);
                parent.put(field,1);
            }
        }
    }

    private JSONObject emptyBackup()throws JSONException{
        return new JSONObject().put("schema",1).put("app","Aaris Quran")
            .put("event",new JSONArray()).put("bookmark",new JSONArray()).put("note",new JSONArray())
            .put("setting",new JSONArray()).put("bundle",new JSONArray());
    }
    private static void setting(JSONObject backup,String key,String value)throws JSONException{
        backup.getJSONArray("setting").put(new JSONObject().put("key",key).put("value",value));
    }
    private void rejects(JSONObject backup)throws Exception{
        try{BackupValidator.validate(backup,content);fail("Malformed or unsupported backup must be rejected");}
        catch(JSONException expected){assertNotNull(expected.getMessage());}
    }
}

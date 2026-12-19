package com.aaris.quran;

import android.app.Activity;
import android.app.Dialog;
import android.app.Instrumentation;
import android.content.Intent;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.os.Bundle;
import android.os.SystemClock;
import android.text.Spanned;
import android.text.style.ClickableSpan;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.view.inspector.WindowInspector;
import android.widget.TextView;
import com.aaris.quran.core.Ayah;
import java.io.File;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;

/** Temporary instrumented smoke test. No server, player or storage fakes. */
public final class AudioTapProbe extends Instrumentation {
    private MainActivity host;
    private QuranApp app;
    private AudioManager audio;
    private AyahArchive index;
    private String phase;
    private boolean offline;
    private static final String TAG="AarisProbe";
    private static final String FIRST="Q:1:1";
    private static void log(String s){ Log.i(TAG,s); }
    private static void require(boolean value,String reason){
        if(!value)throw new AssertionError(reason);
    }
    private static Object get(Object owner,String name)throws Exception{
        Field field=owner.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(owner);
    }
    private Object field(String name)throws Exception{return get(host,name);}
    private <T> T ui(Callable<T> task)throws Exception{
        FutureTask<T> result=new FutureTask<>(task);
        runOnMainSync(result);
        return result.get();
    }
    private void await(String what,int seconds,Callable<Boolean> ok)throws Exception{
        long until=SystemClock.elapsedRealtime()+1000L*seconds;
        do {
            if(ok.call())return;
            SystemClock.sleep(55);
        } while(SystemClock.elapsedRealtime()<until);
        throw new AssertionError("Timeout: "+what+"; recitation="+app.recitationLabel+
            " active="+app.recitationActive+" buffering="+app.recitationBuffering+
            " audioActive="+audio.isMusicActive()+" downloads="+app.recitationDownloads.progress+
            " words="+(app.audioDownloads==null?"n/a":app.audioDownloads.progress()));
    }
    private static void click(View v,String what) {
        require(v!=null && v.isShown() && v.isEnabled() && v.performClick(),"Unavailable button "+what);
        log("Clicked "+what);
    }
    private static TextView find(View root,String label){
        if(root instanceof TextView && label.contentEquals(((TextView)root).getText()))return (TextView)root;
        if(root instanceof ViewGroup){
            ViewGroup group=(ViewGroup)root;
            for(int i=0;i<group.getChildCount();i++){
                TextView v=find(group.getChildAt(i),label);
                if(v!=null)return v;
            }
        }
        return null;
    }
    private Dialog panel()throws Exception{return (Dialog)field("recitationControlsDialog");}
    private View panelRoot()throws Exception{return panel().getWindow().getDecorView();}
    private View ayah(int verse)throws Exception{
        return (View)((Map<?,?>)field("readerPlayButtons")).get("Q:1:"+verse);
    }
    private void reader()throws Exception{
        ui(()->{
            Method m=MainActivity.class.getDeclaredMethod("open",int.class,int.class);
            m.setAccessible(true);m.invoke(host,1,1);return true;
        });
        await("Fatiha reader",15,()->ui(()->ayah(1)!=null&&ayah(1).isShown()&&ayah(1).isLaidOut()));
    }
    private void openPanel()throws Exception{
        ui(()->{
            Method m=MainActivity.class.getDeclaredMethod("audioControls",Ayah.class);
            m.setAccessible(true);m.invoke(host,app.content.ayah(FIRST));return true;
        });
        await("audio panel",8,()->ui(()->panel()!=null&&panel().isShowing()));
    }
    private void select(String name)throws Exception{
        ui(()->{
            if(find(panelRoot(),"✓ "+name)==null)click(find(panelRoot(),name),name);
            return true;
        });
        await("selected "+name,8,()->ui(()->find(panelRoot(),"✓ "+name)!=null));
    }
    private void closePanel()throws Exception{
        ui(()->{panel().dismiss();return true;});
        await("reader ready",10,()->ui(()->panel()==null&&ayah(1)!=null&&ayah(1).isShown()));
    }
    private void choose(int id,ListeningMode mode)throws Exception{
        openPanel();
        select(RecitationDownloads.NAMES[id]);select(mode.label);
        closePanel();
    }
    private void verifyMp3(String voice,int verse)throws Exception{
        File f=new File(app.getFilesDir(),"recitations-v2-coordinate/"+voice+"/1/"+verse+".mp3");
        AyahArchive.Clip clip=index.clip(voice,verse);
        require(f.length()==clip.length&&ContentStore.hash(f).equals(clip.sha256),voice+" incorrect MP3 "+verse);
    }
    private void checkSaved(String key)throws Exception{
        require(app.recitationDownloads.ready(key,1,7),"Invalid saved Surah "+key);
        if(!key.equals("ur.translation"))for(int v=1;v<=7;v++)verifyMp3(key,v);
        log("Verified saved Surah 1 "+key+" with all seven ayahs");
    }
    private void download(String key)throws Exception{
        openPanel();
        await("Download this Surah",12,()->ui(()->{
            TextView v=(TextView)field("recitationCurrentDownloadButton");
            return v!=null&&v.isEnabled()&&"Download this Surah".contentEquals(v.getText());
        }));
        ui(()->{
            require(key.equals(field("recitationPanelReciter")),"wrong selected download "+key);
            click((View)field("recitationCurrentDownloadButton"),"Download this Surah "+key);return true;
        });
        await("download and completion indicator "+key,105,()->{
            if(app.recitationDownloads.busy)return false;
            return ui(()->{
                TextView v=(TextView)field("recitationCurrentDownloadButton");
                return v!=null&&!v.isEnabled()&&"Downloaded ✓".contentEquals(v.getText());
            });
        });
        checkSaved(key);closePanel();
    }
    private void audioOn(int id,int verse,boolean urdu)throws Exception{
        String name=urdu?"Urdu translation":RecitationDownloads.NAMES[id];
        await("actual playback "+name+" 1:"+verse,offline?12:50,()->
            app.recitationActive && !app.recitationBuffering && !app.recitationPaused &&
            app.recitationSurah==1 && app.recitationAyah==verse && app.recitationTranslation==urdu &&
            app.recitationLabel.startsWith(name+" · ") && audio.isMusicActive());
        SystemClock.sleep(175);
        require(app.recitationActive && audio.isMusicActive(),"Audio cut off "+name);
        log(phase+" native audio active "+app.recitationLabel);
        if(!urdu)verifyMp3(RecitationDownloads.IDS[id],verse);
    }
    private void stop()throws Exception{
        ui(()->host.stopService(new Intent(app,RecitationService.class)));
        await("audio stopped",12,()->!app.recitationActive&&!audio.isMusicActive());
    }
    private void play(int id,int verse,ListeningMode mode)throws Exception{
        ui(()->{click(ayah(verse),"Play ayah 1:"+verse);return true;});
        if(mode!=ListeningMode.TRANSLATION)audioOn(id,verse,false);
        if(mode!=ListeningMode.ARABIC)audioOn(id,verse,true);
        stop();
    }
    private void words()throws Exception{
        if(!offline){
            ui(()->{click((View)field("wordAudioReaderButton"),"Word audio");return true;});
            await("confirm word download",12,()->ui(()->{
                for(View v:WindowInspector.getGlobalWindowViews()){
                    View positive=v.findViewById(android.R.id.button1);
                    if(positive!=null&&positive.isShown()){
                        click(positive,"Download pronunciations");return true;
                    }
                }
                return false;
            }));
            await("word pack installed",75,()->!app.audioDownloads.busy()&&app.wordAudio.installedSurah(1));
        }
        require(app.wordAudio.installedSurah(1),"word pack missing");
        ui(()->{
            QuranText verse=(QuranText)((Map<?,?>)field("readerVerses")).get(FIRST);
            Spanned words=(Spanned)verse.getText();
            ClickableSpan[] spans=words.getSpans(0,words.length(),ClickableSpan.class);
            require(spans.length>0,"No clickable Arabic words");
            spans[0].onClick(verse);return true;
        });
        await("pronunciation MediaPlayer advancing",8,()->ui(()->{
            MediaPlayer p=(MediaPlayer)get(app.audio,"player");
            return p!=null&&p.isPlaying()&&p.getCurrentPosition()>0;
        }));
        log(phase+" pronunciation MediaPlayer advanced");
        await("word completed",12,()->!audio.isMusicActive());
    }
    private void test()throws Exception{
        offline=phase.startsWith("offline");
        host=(MainActivity)startActivitySync(new Intent(getTargetContext(),MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        app=(QuranApp)host.getApplication();
        audio=app.getSystemService(AudioManager.class);
        index=new AyahArchive(app.getAssets()::open);
        await("app startup",135,()->app.loadError!=null||ui(()->field("content")!=null));
        require(app.loadError==null && app.wordAudioLoadError==null,app.loadError+" "+app.wordAudioLoadError);
        reader();
        if(offline){
            HttpURLConnection c=(HttpURLConnection)new URL(AyahArchive.url("ar.alafasy",1)).openConnection();
            c.setConnectTimeout(4000);c.setReadTimeout(4000);c.setUseCaches(false);
            try{int code=c.getResponseCode();throw new AssertionError("Expected no network, HTTP "+code);}
            catch(IOException expected){log("Network unreachable on cold launch "+expected.getClass().getSimpleName());}
            finally{c.disconnect();}
            if("offlineFirst".equals(phase)){
                checkSaved(RecitationDownloads.IDS[0]);
                play(0,2,ListeningMode.ARABIC);
                log("First Play after download and cold launch worked without another chooser");
                return;
            }
        }else if("save".equals(phase)){
            require(!app.getSharedPreferences("recitation",0).getBoolean("chosen",false),"unexpected initial choice");
            download(RecitationDownloads.IDS[0]);
            require(!app.recitationActive && !audio.isMusicActive(),"unexpected autoplay on download");
            return;
        }else{
            ui(()->{click(ayah(1),"Play on a clean install");return true;});
            await("first-listen selector",10,()->ui(()->panel()!=null&&panel().isShowing()));
            ui(()->{click(find(panelRoot(),"Listen from 1:1"),"Listen from 1:1");return true;});
            audioOn(0,1,false);stop();
        }
        for(int id=0;id<3;id++){
            String voice=RecitationDownloads.IDS[id];
            choose(id,ListeningMode.ARABIC);
            if(!offline){
                if(id!=0)play(id,2,ListeningMode.ARABIC);
                download(voice);
            }else checkSaved(voice);
            play(id,7,ListeningMode.ARABIC);
        }
        choose(2,ListeningMode.TRANSLATION);
        if(!offline)download("ur.translation");else checkSaved("ur.translation");
        play(2,2,ListeningMode.TRANSLATION);
        choose(0,ListeningMode.BOTH);play(0,1,ListeningMode.BOTH);
        words();
    }
    @Override public void onCreate(Bundle arguments){
        super.onCreate(arguments);phase=arguments.getString("phase");start();
    }
    @Override public void onStart(){
        Bundle out=new Bundle();
        try{
            log("Testing "+phase);test();out.putString("stream","\nAARIS_PASS "+phase+"\n");
            finish(Activity.RESULT_OK,out);
        }catch(Throwable failure){
            Log.e(TAG,"FAIL "+phase,failure);out.putString("stream","\nAARIS_FAIL "+phase+" "+failure+"\n");
            finish(Activity.RESULT_CANCELED,out);
        }
    }
}

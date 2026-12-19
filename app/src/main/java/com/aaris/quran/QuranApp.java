package com.aaris.quran;

import android.app.Application;
import android.app.Activity;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import com.aaris.quran.core.SearchEngine;
import com.aaris.quran.core.ExportStaging;
import org.json.JSONObject;
import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

public final class QuranApp extends Application {
    private static ExecutorService worker(String name){
        return Executors.newSingleThreadExecutor(r->new Thread(()->{
            try{android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);}catch(RuntimeException ignored){}
            r.run();
        },"Aaris-"+name));
    }
    final ExecutorService io=worker("io");
    final ExecutorService searchWorker=worker("hadith-search");
    final ExecutorService hadithBrowseWorker=worker("hadith-browse");
    final ExecutorService quranSearchWorker=worker("quran-search");
    // Preparing the shared multilingual index outlives any individual query.
    final ExecutorService searchIndexWorker=worker("quran-index");
    // Metadata and exact references must remain available while either full-text index is busy.
    final ExecutorService searchDetailsWorker=worker("search-details");
    final ExecutorService recitationWorker=worker("recitation");
    final ExecutorService recitationStatusWorker=worker("recitation-status");
    final ExecutorService readerWorker=worker("reader-prefetch");
    volatile RecitationDownloads recitationDownloads;
    volatile boolean recitationActive,recitationPaused,recitationBuffering,recitationTranslation;
    volatile int recitationSurah=1,recitationAyah=1;
    volatile String recitationLabel="";
    private final AtomicLong recitationPlaybackGeneration=new AtomicLong();
    private final AtomicLong explicitRecitationSequence=new AtomicLong();
    private final Set<Runnable> explicitRecitationListeners=Collections.newSetFromMap(new IdentityHashMap<>());
    private final Set<Runnable> recitationListeners=Collections.newSetFromMap(new IdentityHashMap<>());
    private final Set<Runnable> hadithListeners=Collections.newSetFromMap(new IdentityHashMap<>());
    private final Set<Runnable> operationListeners=Collections.newSetFromMap(new IdentityHashMap<>());
    final Runnable recitationChanged=()->notifyUiListeners(recitationListeners);
    final Runnable hadithChanged=()->notifyUiListeners(hadithListeners);
    final Runnable operationChanged=()->notifyUiListeners(operationListeners);
    Runnable researchPdfChanged,preparedExportChanged,restoreImportChanged;
    final ExecutorService audioWorker=worker("audio");
    final ExecutorService audioStatusWorker=worker("audio-status");
    final ExecutorService recitationDownloadWorker=worker("recitation-download");
    final Handler main=new Handler(Looper.getMainLooper());
    final AtomicBoolean researchPdfBusy=new AtomicBoolean(false);
    final AtomicBoolean exportPrepareBusy=new AtomicBoolean(false);
    final AtomicBoolean exportWriteBusy=new AtomicBoolean(false);
    private final AtomicBoolean operationNotificationPending=new AtomicBoolean(false);
    volatile ContentStore content;
    volatile LearningStore learning;
    volatile HadithStore hadith;
    volatile boolean hadithLoading;
    volatile TranslationStore translations;
    volatile String translationError;
    volatile QuranAudioStore wordAudio;
    volatile WordAudioPlayer audio;
    volatile QuranAudioDownloadManager audioDownloads;
    volatile SearchEngine search;
    volatile String loadError,hadithLoadError,wordAudioLoadError;
    ExportStaging exports;
    boolean activityVisible,ambientRunning;
    Runnable visibilityChanged;
    private int startedActivities;
    private boolean searchWarmPending;
    private ResearchPdfResult pendingResearchPdf;
    private PreparedExportResult pendingPreparedExport;
    private RestoreImportResult pendingRestoreImport;
    private final CountDownLatch ready=new CountDownLatch(1);
    // A cold index must not hold the Application monitor used by Activity result delivery.
    private final Object searchIndexLock=new Object();
    // Scheduling/status never acquire the lock held by the actual index constructor.
    private final Object searchPreparationLock=new Object();
    private volatile boolean searchPreparationPending;
    private volatile String searchPreparationError;
    // Reader following must not queue behind multilingual translations being indexed.
    private final Object recitationSearchIndexLock=new Object();
    private volatile SearchEngine recitationSearch;

    static final class ResearchPdfResult {
        final Uri uri;final String prompt,error;
        ResearchPdfResult(Uri uri,String prompt,String error){this.uri=uri;this.prompt=prompt;this.error=error;}
    }
    synchronized void publishResearchPdf(Uri uri,String prompt){
        ResearchPdfResult old=pendingResearchPdf;pendingResearchPdf=new ResearchPdfResult(uri,prompt,null);
        if(old!=null&&old.uri!=null)ResearchFiles.discard(this,old.uri);
        notifyResearchPdfChanged();
    }
    synchronized void publishResearchPdfFailure(String error){
        ResearchPdfResult old=pendingResearchPdf;pendingResearchPdf=new ResearchPdfResult(null,null,error);
        if(old!=null&&old.uri!=null)ResearchFiles.discard(this,old.uri);
        notifyResearchPdfChanged();
    }
    synchronized ResearchPdfResult takeResearchPdfResult(){
        ResearchPdfResult result=pendingResearchPdf;pendingResearchPdf=null;return result;
    }
    private void notifyResearchPdfChanged(){
        main.post(()->{Runnable current=researchPdfChanged;if(current!=null)current.run();});
    }

    static final class PreparedExportResult {
        final String token,name,type,error;
        PreparedExportResult(String token,String name,String type,String error){this.token=token;this.name=name;this.type=type;this.error=error;}
    }
    synchronized void publishPreparedExport(String token,String name,String type){
        PreparedExportResult old=pendingPreparedExport;
        pendingPreparedExport=new PreparedExportResult(token,name,type,null);
        discardPreparedExport(old);
        notifyPreparedExportChanged();
    }
    synchronized void publishPreparedExportFailure(String error){
        PreparedExportResult old=pendingPreparedExport;
        pendingPreparedExport=new PreparedExportResult(null,null,null,error);
        discardPreparedExport(old);
        notifyPreparedExportChanged();
    }
    PreparedExportResult takePreparedExportResult(){
        PreparedExportResult result;
        synchronized(this){
            result=pendingPreparedExport;
            if(result==null)return null;
            pendingPreparedExport=null;
            exportPrepareBusy.set(false);
        }
        notifyOperationChanged();
        return result;
    }
    private void discardPreparedExport(PreparedExportResult result){
        if(result==null||result.token==null||exports==null)return;
        try{exports.discard(result.token);}catch(Exception ignored){}
    }
    private void notifyPreparedExportChanged(){
        main.post(()->{Runnable current=preparedExportChanged;if(current!=null)current.run();});
        notifyOperationChanged();
    }

    static final class RestoreImportResult {
        final JSONObject backup;final int count;final String error;
        RestoreImportResult(JSONObject backup,int count,String error){this.backup=backup;this.count=count;this.error=error;}
    }
    synchronized void publishRestoreImport(JSONObject backup,int count){
        pendingRestoreImport=new RestoreImportResult(backup,count,null);
        notifyRestoreImportChanged();
    }
    synchronized void publishRestoreImportFailure(String error){
        pendingRestoreImport=new RestoreImportResult(null,0,error);
        notifyRestoreImportChanged();
    }
    synchronized RestoreImportResult peekRestoreImportResult(){return pendingRestoreImport;}
    synchronized boolean clearRestoreImportResult(RestoreImportResult expected){
        if(pendingRestoreImport!=expected)return false;
        pendingRestoreImport=null;return true;
    }
    private void notifyRestoreImportChanged(){
        main.post(()->{Runnable current=restoreImportChanged;if(current!=null)current.run();});
    }
    private void cleanupLegacyBukhariDownloads(){
        // Older versions stored verified volumes and interrupted downloads here.
        File[] files=getNoBackupFilesDir().listFiles((dir,name)->
            name.startsWith("bukhari-hi-") && name.matches("bukhari-hi-([0-9a-f]{64}\\.jsonl|[0-9]+\\.partial)"));
        if(files==null)return;
        for(File file:files){
            if(file.isFile()&&!file.delete())android.util.Log.w("AarisHadith","Could not remove an obsolete Bukhari download");
        }
    }
    @Override public void onCreate(){
        super.onCreate();
        Glass.apply(Appearance.load(this));
        // Once after upgrading, expose the new modes in the existing first-listen picker.
        android.content.SharedPreferences listening=getSharedPreferences("recitation",0);
        if(!listening.contains("listeningMode"))listening.edit().putString("listeningMode","ARABIC").putBoolean("chosen",false).apply();
        recitationDownloads=new RecitationDownloads(this);
        recitationDownloadWorker.execute(recitationDownloads::cleanupLegacyCache);
        recitationDownloadWorker.execute(this::cleanupLegacyBukhariDownloads);
        AmbientSettings.processStarted(this);
        registerActivityLifecycleCallbacks(new ActivityLifecycleCallbacks(){
            public void onActivityStarted(Activity a){startedActivities++;visibility();}
            public void onActivityStopped(Activity a){startedActivities=Math.max(0,startedActivities-1);visibility();}
            private void visibility(){activityVisible=startedActivities>0;if(activityVisible)scheduleSearchWarmup();if(visibilityChanged!=null)visibilityChanged.run();}
            public void onActivityCreated(Activity a,Bundle b){}
            public void onActivityResumed(Activity a){}
            public void onActivityPaused(Activity a){}
            public void onActivitySaveInstanceState(Activity a,Bundle b){}
            public void onActivityDestroyed(Activity a){}
        });
        exports=new ExportStaging(new File(getFilesDir(),"export-staging"));io.execute(()->{
            try{
                recitationDownloads.openBundledAudio(getAssets());
                content=new ContentStore(this);learning=new LearningStore(this);learning.getWritableDatabase();
                try{translations=new TranslationStore(this);}catch(Exception e){translationError=e.getMessage();}
                try{
                    wordAudio=new QuranAudioStore(this,content.audioAlignmentHash);
                    audio=new WordAudioPlayer(this,wordAudio);
                    audioDownloads=new QuranAudioDownloadManager(wordAudio,audioWorker,this::notifyOperationChanged);
                }catch(Exception e){
                    wordAudio=null;audio=null;audioDownloads=null;
                    wordAudioLoadError="Local Quran audio storage could not be opened: "+e.getMessage();
                }
                hadithLoading=true;
                searchWorker.execute(()->{
                    try{hadith=HadithStore.openIfBundled(this);}
                    catch(Exception e){hadith=null;hadithLoadError="Hadith pack could not be opened: "+e.getMessage();}
                    finally{
                        hadithLoading=false;
                        main.post(()->{Runnable changed=hadithChanged;if(changed!=null)changed.run();});
                    }
                });
            }catch(Exception e){loadError="Offline content could not be opened: "+e.getMessage();}
            finally{
                ready.countDown();
                main.post(this::scheduleSearchWarmup);
            }
        });
    }
    private boolean lowRamDevice(){android.app.ActivityManager manager=(android.app.ActivityManager)getSystemService(ACTIVITY_SERVICE);return manager!=null&&manager.isLowRamDevice();}
    private void scheduleSearchWarmup(){
        if(ready.getCount()!=0||loadError!=null||search!=null||searchWarmPending||lowRamDevice()||!activityVisible
                ||searchIndexPreparing()||searchIndexError()!=null)return;
        searchWarmPending=true;
        main.postDelayed(()->{
            searchWarmPending=false;
            if(ready.getCount()==0&&loadError==null&&search==null&&activityVisible
                    &&!searchIndexPreparing()&&searchIndexError()==null)requestSearchIndex();
        },1200L);
    }
    /** A nonblocking snapshot; reading it never starts or retries preparation. */
    SearchEngine readySearchIndex(){return search;}
    String searchIndexError(){return search==null?searchPreparationError:null;}
    boolean searchIndexPreparing(){return search==null&&searchPreparationPending;}
    /** One explicit new search/retry may request one shared attempt; no Activity is retained. */
    void requestSearchIndex(){
        synchronized(searchPreparationLock){
            if(search!=null||searchPreparationPending)return;
            if(ready.getCount()!=0||content==null||loadError!=null){
                searchPreparationError="Quran content is not ready. Try again.";return;
            }
            searchPreparationPending=true;searchPreparationError=null;
            try{searchIndexWorker.execute(this::prepareSearchIndex);}
            catch(RejectedExecutionException rejected){
                searchPreparationPending=false;
                searchPreparationError="Quran search preparation is unavailable. Try again.";
            }
        }
    }
    private void prepareSearchIndex(){
        String failure="Quran search could not be prepared. Try again.";
        try{searchIndex();failure=null;}
        catch(CancellationException cancelled){failure="Quran search preparation stopped. Try again.";}
        catch(Exception error){android.util.Log.w("AarisSearch","Quran search preparation failed",error);}
        finally{
            synchronized(searchPreparationLock){
                // A concurrent synchronous caller may have published a usable index.
                searchPreparationError=search==null?failure:null;
                searchPreparationPending=false;
            }
        }
    }
    /** Synchronous compatibility: an interrupted caller still owns its own cold build. */
    SearchEngine searchIndex(){
        SearchEngine current=search;if(current!=null)return current;
        synchronized(searchIndexLock){
            current=search;
            if(current==null){current=content.buildSearch(translations);search=current;recitationSearch=null;}
            return current;
        }
    }
    SearchEngine readyRecitationIndex(){
        SearchEngine full=search;
        return full!=null?full:recitationSearch;
    }
    SearchEngine recitationSearchIndex(){
        SearchEngine complete=search;if(complete!=null)return complete;
        SearchEngine current=recitationSearch;if(current!=null)return current;
        synchronized(recitationSearchIndexLock){
            complete=search;if(complete!=null)return complete;
            current=recitationSearch;
            if(current==null){
                current=content.buildRecitationSearch();recitationSearch=current;
                // Publish before checking the full index: whichever builder finishes last
                // releases the temporary source-only cache, without taking the other's lock.
                complete=search;if(complete!=null){recitationSearch=null;return complete;}
            }
            return current;
        }
    }
    long recitationPlaybackGeneration(){return recitationPlaybackGeneration.get();}
    void cancelPendingRecitationPlayback(){recitationPlaybackGeneration.incrementAndGet();}
    long explicitRecitationSequence(){return explicitRecitationSequence.get();}
    void addExplicitRecitationListener(Runnable listener){if(listener!=null)explicitRecitationListeners.add(listener);}
    void removeExplicitRecitationListener(Runnable listener){explicitRecitationListeners.remove(listener);}
    // UI registration and dispatch run on the main thread. Each live Activity owns its
    // observers; opening or destroying another window cannot replace those observers.
    void addRecitationListener(Runnable listener){if(listener!=null)recitationListeners.add(listener);}
    void removeRecitationListener(Runnable listener){recitationListeners.remove(listener);}
    void addHadithListener(Runnable listener){if(listener!=null)hadithListeners.add(listener);}
    void removeHadithListener(Runnable listener){hadithListeners.remove(listener);}
    void addOperationListener(Runnable listener){if(listener!=null)operationListeners.add(listener);}
    void removeOperationListener(Runnable listener){operationListeners.remove(listener);}
    private static void notifyUiListeners(Set<Runnable> listeners){
        for(Runnable current:new ArrayList<>(listeners)){
            // A callback may close a window and remove another observer during dispatch.
            if(listeners.contains(current))current.run();
        }
    }
    void prepareExplicitRecitationPlayback(){
        // Called synchronously on the main thread only after a service command is accepted.
        // The sequence also fences retained microphone intent while no Activity is attached.
        explicitRecitationSequence.incrementAndGet();
        // Multiple tasks/windows can retain live Activities. Playback must revoke all of
        // their capture/preview intent, including a paused screen that may resume later.
        for(Runnable current:new ArrayList<>(explicitRecitationListeners))current.run();
    }
    void notifyOperationChanged(){
        if(Looper.myLooper()==Looper.getMainLooper()){
            Runnable current=operationChanged;if(current!=null)current.run();
        }else if(operationNotificationPending.compareAndSet(false,true))main.post(()->{
            operationNotificationPending.set(false);
            Runnable current=operationChanged;if(current!=null)current.run();
        });
    }
    boolean isReady(){return ready.getCount()==0;}
    void ready(Runnable callback){
        if(callback==null)return;
        if(ready.getCount()==0){main.post(callback);return;}
        io.execute(()->{try{ready.await();main.post(callback);}catch(InterruptedException e){Thread.currentThread().interrupt();}});
    }
}

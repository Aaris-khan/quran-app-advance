package com.aaris.quran;

import android.os.Handler;
import android.os.Looper;
import java.io.*;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;

/** Explicit user-initiated downloader for immutable isolated-word Surah containers. */
final class QuranAudioDownloadManager {
    interface Listener {void onComplete();void onError(int surah,String message);}
    interface ConnectionFactory {HttpURLConnection open(URL url)throws IOException;}
    private static final int CONNECT_TIMEOUT_MS=20_000,READ_TIMEOUT_MS=60_000;
    private static final long STORAGE_HEADROOM_BYTES=16L*1024L*1024L;
    private final QuranAudioStore store;
    private final ExecutorService io;
    private final Runnable changed;
    private final ConnectionFactory connections;
    private final AudioMirror mirror;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final AtomicBoolean busy=new AtomicBoolean(false);
    private final AtomicBoolean notificationPending=new AtomicBoolean(false);
    private volatile AudioTransfer transfer=new AudioTransfer();
    private volatile DownloadProgress snapshot=DownloadProgress.IDLE;
    private volatile int activeSurah,lastRequestedSurah;
    private volatile int percent=-1;

    QuranAudioDownloadManager(QuranAudioStore store,ExecutorService io,Runnable changed){
        this(store,io,changed,url->(HttpURLConnection)url.openConnection(),AudioMirror.RELEASE);
    }
    QuranAudioDownloadManager(QuranAudioStore store,ExecutorService io,Runnable changed,ConnectionFactory connections){
        this(store,io,changed,connections,AudioMirror.ORIGIN_ONLY);
    }
    QuranAudioDownloadManager(QuranAudioStore store,ExecutorService io,Runnable changed,ConnectionFactory connections,AudioMirror mirror){
        this.mirror=mirror;
        this.store=store;this.io=io;this.changed=changed;this.connections=connections;
    }
    boolean busy(){return busy.get();}
    String progress(){return snapshot.text();}
    DownloadProgress snapshot(){return snapshot;}
    int activeSurah(){return activeSurah;}
    int percent(){return percent;}
    void cancel(){
        synchronized(this){
            if(!busy.get()||transfer.paused())return;
            snapshot=snapshot.phase(DownloadProgress.Phase.PAUSING,"");
            transfer.cancel();
        }
        notifyChanged();
    }
    void resume(Listener listener){
        if(!snapshot.resumable())return;
        if(lastRequestedSurah==0)downloadAll(listener);else downloadSurah(lastRequestedSurah,listener);
    }
    int lastRequestedSurah(){return lastRequestedSurah;}

    synchronized void downloadSurah(int surah,Listener listener){
        if(surah<1||surah>114){postError(listener,surah,"Invalid Surah");return;}
        if(!busy.compareAndSet(false,true)){postError(listener,surah,"Audio download is already running");return;}
        transfer=new AudioTransfer();activeSurah=surah;lastRequestedSurah=surah;percent=0;
        publish(new DownloadProgress(DownloadProgress.Phase.CHECKING,"Word audio · Surah "+surah,0,-1,0,1,"Surah",true,""));
        try{
            io.execute(()->{
                String failure=null;
                try{
                    if(!store.installedSurah(surah))downloadOne(surah,0,1,0,store.meta(surah)==null?-1:store.meta(surah).bytes);
                    else if(transfer.paused())throw new IOException("Download cancelled");
                    QuranAudioStore.PackMeta meta=store.meta(surah);
                    publish(new DownloadProgress(DownloadProgress.Phase.COMPLETE,"Word audio · Surah "+surah,
                            meta==null?0:meta.bytes,meta==null?-1:meta.bytes,1,1,"Surah",true,""));
                    percent=100;
                }catch(Exception e){failure=transfer.paused()?"Download cancelled":safeMessage(e);}
                finish(failure);
                if(failure==null)postComplete(listener);else postError(listener,surah,failure);
            });
        }catch(RejectedExecutionException rejected){finish("Audio download could not start");postError(listener,surah,"Audio download could not start");}
    }
    synchronized void downloadAll(Listener listener){
        if(!busy.compareAndSet(false,true)){postError(listener,0,"Audio download is already running");return;}
        transfer=new AudioTransfer();activeSurah=0;lastRequestedSurah=0;percent=-1;
        publish(new DownloadProgress(DownloadProgress.Phase.CHECKING,"All word audio",0,store.totalBytes(),0,114,"Surahs",true,""));
        try{
            io.execute(()->{
                int completed=0,current=0;long completedBytes=0;String failure=null;
                try{
                    QuranAudioStore.InstallationSummary installed=store.installationSummary();
                    completed=installed.installed;completedBytes=installed.installedBytes;
                    for(current=1;current<=114;current++){
                        if(transfer.paused())throw new IOException("Download cancelled");
                        if(store.installedSurah(current))continue;
                        activeSurah=current;percent=0;
                        downloadOne(current,completed,114,completedBytes,store.totalBytes());
                        completed++;completedBytes+=store.meta(current).bytes;
                    }
                    activeSurah=0;percent=100;
                    publish(new DownloadProgress(DownloadProgress.Phase.COMPLETE,"All word audio",completedBytes,
                            store.totalBytes(),114,114,"Surahs",true,""));
                }catch(Exception e){failure=transfer.paused()?"Download cancelled":safeMessage(e);}
                finish(failure);
                if(failure==null)postComplete(listener);else postError(listener,Math.min(114,current),failure);
            });
        }catch(RejectedExecutionException rejected){finish("Audio download could not start");postError(listener,0,"Audio download could not start");}
    }
    private synchronized void finish(String failure){
        if(failure!=null)snapshot=snapshot.phase(transfer.paused()?DownloadProgress.Phase.PAUSED:DownloadProgress.Phase.FAILED,
                transfer.paused()?"":"Stopped · "+failure);
        else snapshot=snapshot.phase(DownloadProgress.Phase.COMPLETE,"");
        // Publish terminal state before releasing the reservation: a new job cannot be overwritten
        // by the preceding worker's late completion or failure text.
        busy.set(false);notifyChanged();
    }
    private void publish(DownloadProgress value){
        // A worker update already in flight must not restore the Pause button after a tap.
        synchronized(this){
            snapshot=transfer.paused()&&value.inProgress()?value.phase(DownloadProgress.Phase.PAUSING,""):value;
        }
        notifyChanged();
    }
    private interface TransferProgress {void changed(long downloaded,long total);}
    private void downloadOne(int surah,int completed,int total,long completedBytes,long totalBytes)throws Exception{
        QuranAudioStore.PackMeta meta=store.meta(surah);
        if(meta==null)throw new IOException("Surah pronunciation catalog missing");
        File partial=store.partialFile(surah);
        String title=total<=1?"Word audio · Surah "+surah:"All word audio · Surah "+surah;
        publish(new DownloadProgress(DownloadProgress.Phase.CONNECTING,title,completedBytes,totalBytes,completed,total,
                total<=1?"Surah":"Surahs",true,""));
        DownloadProgress.TransferRate rate=new DownloadProgress.TransferRate();
        TransferProgress progress=(downloaded,expected)->{
            activeSurah=surah;percent=(int)Math.max(0L,Math.min(99L,(downloaded*100L)/Math.max(1L,expected)));
            DownloadProgress update=new DownloadProgress(DownloadProgress.Phase.DOWNLOADING,
                    title,completedBytes+downloaded,totalBytes,completed,total,total<=1?"Surah":"Surahs",true,"");
            publish(rate.sample(update,System.nanoTime()));
        };
        mirror.fetch(meta.url,address->{
            checkCancelled();
            try{
                if(address.equals(meta.url))downloadResumable(address,partial,meta.bytes,progress,rate);
                else downloadAttempt(address,partial,meta.bytes,progress);
            }catch(IOException failure){
                // A pause or read failure can occur between throttled UI updates.
                long saved=partial.length();
                progress.changed(saved<=meta.bytes?saved:0,meta.bytes);
                checkCancelled();
                throw failure;
            }
            checkCancelled();
            publish(snapshot.phase(DownloadProgress.Phase.VERIFYING,""));
            try{store.installDownloaded(surah,partial);}
            catch(QuranAudioStore.InvalidPackException invalid){
                partial.delete();
                progress.changed(0,meta.bytes);
                throw invalid;
            }
            return null;
        });
        if(!store.installedSurah(surah))throw new IOException("Installed Surah pronunciation verification failed");
        // A pause during the atomic install keeps the newly verified pack. The next pack will stop.
        publish(new DownloadProgress(transfer.paused()?DownloadProgress.Phase.PAUSING:DownloadProgress.Phase.DOWNLOADING,
                title,completedBytes+meta.bytes,totalBytes,completed+1,total,total<=1?"Surah":"Surahs",true,""));
    }
    private void downloadResumable(String address,File target,long expectedBytes,TransferProgress listener,
                                   DownloadProgress.TransferRate rate)throws IOException{
        for(int attempt=1;;attempt++){
            checkCancelled();
            rate.reset();
            try{downloadAttempt(address,target,expectedBytes,listener);return;}
            catch(IOException failure){
                if(transfer.paused())throw new IOException("Download cancelled",failure);
                long delay=AudioTransfer.retryDelay(failure,attempt,true);
                if(delay<0)throw failure;
                long saved=target.length();
                listener.changed(saved<=expectedBytes?saved:0,expectedBytes);
                publish(snapshot.phase(DownloadProgress.Phase.RETRYING,AudioTransfer.retryMessage(attempt)));
                transfer.waitForRetry(delay);
            }
        }
    }
    private void checkCancelled()throws IOException{
        if(transfer.paused())throw new InterruptedIOException("Download cancelled");
        if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Audio download interrupted");
    }
    private void downloadAttempt(String address,File target,long expectedBytes,TransferProgress listener)throws IOException{
        if(expectedBytes<64)throw new IOException("Invalid expected Surah pronunciation size");
        File parent=target.getParentFile();
        if(parent==null||(!parent.exists()&&!parent.mkdirs()))throw new IOException("Temporary audio storage is not available");
        long existing=target.isFile()?target.length():0L;
        if(existing==expectedBytes){listener.changed(expectedBytes,expectedBytes);return;}
        if(existing>expectedBytes){if(target.exists()&&!target.delete())throw new IOException("Invalid partial audio could not be cleared");existing=0;}
        listener.changed(existing,expectedBytes);
        boolean restarted=false;
        int followUps=0;
        while(true){
            checkCancelled();
            HttpURLConnection c=connections.open(new URL(address));
            c.setInstanceFollowRedirects(true);c.setConnectTimeout(CONNECT_TIMEOUT_MS);c.setReadTimeout(READ_TIMEOUT_MS);
            c.setRequestProperty("Accept-Encoding","identity");c.setRequestProperty("User-Agent","Aaris-Quran/0.5 isolated-word-audio");
            if(existing>0)c.setRequestProperty("Range","bytes="+existing+"-");
            transfer.attach(c);
            try{
                int code=c.getResponseCode();
                if(!"https".equalsIgnoreCase(c.getURL().getProtocol()))throw new IOException("Audio download redirected away from HTTPS");
                if(existing>0&&code==416&&!restarted){
                    if(target.exists()&&!target.delete())throw new IOException("Stale partial audio could not be cleared");
                    existing=0;listener.changed(0,expectedBytes);restarted=true;continue;
                }
                if(code!=200&&code!=206)throw AudioTransfer.responseFailure(c,code);
                if(existing==0&&code==206)throw new IOException("Audio source returned an unsolicited partial response");
                boolean append=existing>0&&code==206;
                long declared=c.getContentLengthLong();
                AudioHttpRange.Range range=append?AudioHttpRange.parse(c.getHeaderField("Content-Range"),existing,expectedBytes,declared):null;
                long responseLength=range==null?declared:range.length;
                if(!append&&existing>0){existing=0;listener.changed(0,expectedBytes);}
                long finalDeclared=declared<0?-1:(append?existing+declared:declared);
                if(finalDeclared>expectedBytes)throw new IOException("Surah pronunciation is larger than the verified catalog size");
                long needed=Math.max(0,expectedBytes-(append?existing:0))+STORAGE_HEADROOM_BYTES;
                long usable=parent.getUsableSpace();
                if(usable>0&&usable<needed)throw new IOException("Not enough phone storage for this audio download");
                long received=0,lastProgressNanos=0;
                try(InputStream in=new BufferedInputStream(c.getInputStream());FileOutputStream out=new FileOutputStream(target,append)){
                    byte[] buffer=new byte[64*1024];int n;
                    while((n=in.read(buffer))!=-1){
                        checkCancelled();received+=n;long count=(append?existing:0)+received;
                        if((responseLength>=0&&received>responseLength)||count>expectedBytes){
                            // A later read can reveal extra bytes after the file already reached
                            // its catalog size. Keep only the prefix from before this response,
                            // so retry cannot mistake a malformed response for a complete pack.
                            out.getChannel().truncate(append?existing:0);out.getFD().sync();
                            listener.changed(append?existing:0,expectedBytes);
                            throw new IOException("Audio response exceeded its declared interval");
                        }
                        out.write(buffer,0,n);
                        long now=System.nanoTime();
                        if(count==expectedBytes||lastProgressNanos==0||now-lastProgressNanos>=250_000_000L){lastProgressNanos=now;listener.changed(count,expectedBytes);}
                    }
                    out.getFD().sync();
                }
                if(responseLength>=0&&received!=responseLength)throw new IOException("Audio download was interrupted; retry will resume it");
                long saved=target.length();
                if(range!=null&&range.continuesAt(saved)&&followUps++<AudioHttpRange.MAX_FOLLOW_UPS){
                    // A server may satisfy only part of an open-ended Range request. Its
                    // complete, validated interval is progress, not a failed network attempt.
                    // Bound follow-ups even when the server returns one byte at a time.
                    existing=saved;listener.changed(saved,expectedBytes);continue;
                }
                if(saved!=expectedBytes)throw new IOException("Audio download is incomplete; retry will resume it");
                listener.changed(expectedBytes,expectedBytes);return;
            }finally{
                transfer.release(c);
            }
        }
    }
    private void notifyChanged(){
        if(changed==null)return;
        if(Looper.myLooper()==Looper.getMainLooper())changed.run();
        else if(notificationPending.compareAndSet(false,true))main.post(()->{notificationPending.set(false);changed.run();});
    }
    private void postComplete(Listener listener){if(listener!=null)main.post(listener::onComplete);}
    private void postError(Listener listener,int surah,String message){if(listener!=null)main.post(()->listener.onError(surah,message));}
    private static String safeMessage(Exception error){String message=error.getMessage();return message==null||message.trim().isEmpty()?"Audio download did not complete":message;}
}

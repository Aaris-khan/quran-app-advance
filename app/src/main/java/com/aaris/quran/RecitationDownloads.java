package com.aaris.quran;

import android.content.Context;
import android.media.MediaMetadataRetriever;
import com.aaris.quran.core.Ayah;
import com.aaris.quran.core.RecitationAddress;
import com.aaris.quran.core.QuranReference;
import java.io.*;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import org.json.*;

/** Whole-ayah audio from our GitHub releases. Core builds only read the local indexes. */
final class RecitationDownloads {
    interface ConnectionFactory {HttpURLConnection open(URL url)throws IOException;}
    private interface TransferObserver {void update(DownloadProgress.Phase phase,long bytes,long total);}
    static final class Request {
        final String reciter;final int first,last;
        Request(String reciter,int first,int last){this.reciter=ListeningMode.forKey(reciter).downloadKey(valid(ListeningMode.voice(reciter)));this.first=first;this.last=last;}
    }
    static final String[] IDS={"ar.alafasy","ar.husary","ar.minshawi"};
    static final String[] NAMES={"Mishary Rashid Alafasy","Mahmoud Khalil Al-Husary","Mohamed Siddiq al-Minshawi"};
    static final String ATTRIBUTION="Recitations: Islamic Network / AlQuran.cloud; copyright remains with each reciter. Free non-commercial educational use. https://alquran.cloud/terms-and-conditions";
    private static final int LOCK_STRIPES=64;
    private static final long MAX_AUDIO_BYTES=20L*1024L*1024L;
    private static final long STORAGE_HEADROOM_BYTES=8L*1024L*1024L;
    private final File root;
    private final UrduAudio urdu;
    private volatile OfflineOpus localArabic, localUrdu;

    void openBundledAudio(android.content.res.AssetManager assets) {
        localArabic = OfflineOpus.load(assets, "alafasy", 6236);
        localUrdu = OfflineOpus.load(assets, "urdu", 6236);
    }

    boolean hasUrdu() { return localUrdu != null; }

    boolean included(String reciter) {
        ListeningMode mode = ListeningMode.forKey(reciter);
        return (mode == ListeningMode.ARABIC || hasUrdu())
                && (mode == ListeningMode.TRANSLATION ||
                    ("ar.alafasy".equals(ListeningMode.voice(reciter)) && localArabic != null));
    }

    OfflineOpus.Clip offlineClip(String voice, boolean translation, Ayah ayah) throws IOException {
        OfflineOpus pack = translation ? localUrdu : "ar.alafasy".equals(voice) ? localArabic : null;
        if (pack == null) return null;
        OfflineOpus.Clip clip = pack.find(ayah.surah, ayah.number, 0);
        if (clip == null) throw new IOException("Missing packaged ayah");
        return clip;
    }

    private final AyahArchive archive;
    private final ConnectionFactory connections;
    private final ReentrantLock[] locks=new ReentrantLock[LOCK_STRIPES];
    // Worker-only marker/cache publication locks. Render hot paths consume the concurrent
    // state sets without acquiring these locks or waiting for disk verification.
    private final Object[] completionLocks=new Object[LOCK_STRIPES];
    private final Object playbackConnectionLock=new Object();
    private final Map<String,long[]> completionCache=new java.util.concurrent.ConcurrentHashMap<>();
    private final Set<String> missingCompletions=java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final Set<String> verifiedCompletions=java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final Set<String> invalidCompletions=java.util.concurrent.ConcurrentHashMap.newKeySet();
    private volatile AudioTransfer batch=new AudioTransfer();
    private HttpURLConnection activePlaybackConnection;
    volatile boolean busy;
    volatile String progress="";
    private volatile DownloadProgress snapshot=DownloadProgress.IDLE;
    private volatile Request lastRequest;
    private volatile int activeSurah;
    // v1 cached ordinal-1 audio under the requested coordinate. Its hashes only verify bytes,
    // not verse identity, so those files must never be reused by the corrected mapping.
    private final File legacyRoot;
    RecitationDownloads(Context c){this(c,url->(HttpURLConnection)url.openConnection());}
    RecitationDownloads(Context c,ConnectionFactory connections){
        this(c,new AyahArchive(c.getAssets()::open),connections);
    }
    RecitationDownloads(Context c,AyahArchive archive,ConnectionFactory connections){
        this.archive=archive;
        this.connections=connections;
        root=new File(c.getFilesDir(),"recitations-v2-coordinate");
        urdu=new UrduAudio(c.getAssets(),root);
        legacyRoot=new File(c.getFilesDir(),"recitations-v1");
        for(int i=0;i<locks.length;i++){locks[i]=new ReentrantLock();completionLocks[i]=new Object();}
    }
    /** v1 used ordinal-1 audio under verse coordinates, so its bytes are never valid fallback data. */
    void cleanupLegacyCache(){
        deleteTree(legacyRoot);
    }
    private static void deleteTree(File root){
        if(root==null||!root.exists())return;
        File[] children=root.listFiles();
        if(children!=null)for(File child:children){
            if(child.isDirectory())deleteTree(child);else child.delete();
        }
        root.delete();
    }
    static int index(String id){for(int i=0;i<IDS.length;i++)if(IDS[i].equals(id))return i;return 0;}
    static String valid(String id){return IDS[index(id)];}
    synchronized boolean reserveDownload(){
        if(busy)return false;
        batch=new AudioTransfer();busy=true;activeSurah=0;
        snapshot=new DownloadProgress(DownloadProgress.Phase.CHECKING,"Reciter audio",0,-1,0,0,"ayahs",false,"");
        progress=snapshot.text();return true;
    }
    synchronized boolean reserveDownload(String reciter,int first,int last){
        if(first<1||last>114||first>last)throw new IllegalArgumentException("Invalid Surah range");
        if(!reserveDownload())return false;
        lastRequest=new Request(reciter,first,last);activeSurah=first;return true;
    }
    DownloadProgress snapshot(){return snapshot;}
    Request lastRequest(){return lastRequest;}
    int activeSurah(){return busy?activeSurah:0;}
    synchronized void cancelDownload(){
        if(!busy||batch.paused())return;
        snapshot=snapshot.phase(DownloadProgress.Phase.PAUSING,"");progress=snapshot.text();
        batch.cancel();
    }
    void cancelPlaybackFetch(){
        HttpURLConnection connection;
        synchronized(playbackConnectionLock){
            connection=activePlaybackConnection;
            activePlaybackConnection=null;
        }
        AudioTransfer.disconnectAsync(connection);
    }
    synchronized void releaseDownloadReservation(){
        snapshot=snapshot.phase(DownloadProgress.Phase.FAILED,"Download could not start · tap Retry");
        progress=snapshot.text();busy=false;batch.cancel();
    }
    private ReentrantLock lockFor(String key){return locks[(key.hashCode()&0x7fffffff)%locks.length];}
    private void checkCancelled(boolean batchDownload)throws InterruptedIOException{
        if(Thread.currentThread().isInterrupted()||(batchDownload&&batch.paused()))
            throw new InterruptedIOException(batchDownload?"Download paused":"Playback cancelled");
    }
    private void acquireTransferLock(ReentrantLock lock,boolean batchDownload)throws InterruptedIOException{
        // Playback and an explicit batch may need the same file. Intrinsic monitor entry is
        // not interruptible: a cancelled waiter would occupy its worker until the other
        // request's network timeout. Keep file ownership exclusive while letting the waiter
        // pause without disconnecting or otherwise changing that independent request.
        try{
            while(true){
                checkCancelled(batchDownload);
                if(lock.tryLock(100,TimeUnit.MILLISECONDS))return;
            }
        }catch(InterruptedException interrupted){
            Thread.currentThread().interrupt();
            InterruptedIOException cancelledWait=new InterruptedIOException(batchDownload?"Download paused":"Playback cancelled");
            cancelledWait.initCause(interrupted);throw cancelledWait;
        }
    }
    private Object completionLockFor(String key){return completionLocks[(key.hashCode()&0x7fffffff)%completionLocks.length];}
    private File folder(String reciter,int surah){return new File(new File(root,valid(reciter)),""+surah);}
    private File file(String reciter,Ayah a){return new File(folder(reciter,a.surah),a.number+".mp3");}
    private File hashFile(String reciter,Ayah a){return new File(folder(reciter,a.surah),a.number+".sha256");}
    private String completionKey(String reciter,int surah){return valid(reciter)+":"+surah;}
    private void invalidateCompletion(String reciter,int surah){
        String key=completionKey(reciter,surah);
        synchronized(completionLockFor(key)){
            completionCache.remove(key);missingCompletions.remove(key);verifiedCompletions.remove(key);invalidCompletions.remove(key);
        }
    }
    private long[] completionLengths(String reciter,int surah,int ayahs){
        String key=completionKey(reciter,surah);
        synchronized(completionLockFor(key)){
            long[] cached=completionCache.get(key);
            if(cached!=null)return cached.length==ayahs+1?cached:null;
            if(missingCompletions.contains(key))return null;
            File marker=new File(folder(reciter,surah),"complete.json");
            if(!marker.isFile()){missingCompletions.add(key);return null;}
            try{
                JSONObject m=new JSONObject(new String(java.nio.file.Files.readAllBytes(marker.toPath()),StandardCharsets.UTF_8));
                if(m.length()!=ayahs){missingCompletions.add(key);return null;}
                long[] lengths=new long[ayahs+1];
                for(int i=1;i<=ayahs;i++){long length=m.optLong(""+i,-1);if(length<512){missingCompletions.add(key);return null;}lengths[i]=length;}
                completionCache.put(key,lengths);missingCompletions.remove(key);return lengths;
            }catch(Exception e){missingCompletions.add(key);return null;}
        }
    }
    /**
     * Non-blocking completion state for render hot paths.
     *  1 = known complete, 0 = known incomplete/missing, -1 = not checked in this process yet.
     */
    int markedCompleteState(String reciter,int surah,int ayahs){
        if(included(reciter))return 1;
        ListeningMode mode=ListeningMode.forKey(reciter);
        if(mode==ListeningMode.TRANSLATION)return urdu.state(surah);
        if(mode==ListeningMode.BOTH){
            int a=markedCompleteState(ListeningMode.voice(reciter),surah,ayahs),u=hasUrdu()?1:urdu.state(surah);
            return a==0||u==0?0:a==1&&u==1?1:-1;
        }
        String key=completionKey(reciter,surah);
        if(verifiedCompletions.contains(key))return 1;
        return missingCompletions.contains(key)||invalidCompletions.contains(key)?0:-1;
    }
    /** Worker-only inventory check. Playback/active-Surah UI uses ready() for strong verification. */
    boolean markedComplete(String reciter,int surah,int ayahs){
        if(included(reciter))return true;
        ListeningMode mode=ListeningMode.forKey(reciter);
        if(mode!=ListeningMode.ARABIC){
            boolean installed=hasUrdu()||urdu.installed(surah,false);
            return mode==ListeningMode.TRANSLATION?installed:markedComplete(ListeningMode.voice(reciter),surah,ayahs)&&installed;
        }
        String key=completionKey(reciter,surah);
        synchronized(completionLockFor(key)){
            return !invalidCompletions.contains(key)&&completionLengths(reciter,surah,ayahs)!=null;
        }
    }
    private static boolean verifiedAudioFile(File audio,File digest,long expectedLength){
        if(!audio.isFile()||!digest.isFile()||(expectedLength>=0&&audio.length()!=expectedLength))return false;
        try{
            String expected=new String(java.nio.file.Files.readAllBytes(digest.toPath()),StandardCharsets.UTF_8).trim();
            return expected.matches("[a-f0-9]{64}")&&expected.equals(ContentStore.hash(audio));
        }catch(Exception invalid){return false;}
    }
    /**
     * Verify saved reciter audio on the transfer worker, including partially downloaded Surahs.
     * A completion marker alone cannot detect a same-length corrupt MP3.
     */
    boolean ayahReady(String reciter,Ayah ayah,int ayahs){
        if(ayah==null||ayah.number<1||ayah.number>ayahs)return false;
        if(included(reciter))return true;
        String key=completionKey(reciter,ayah.surah);
        synchronized(completionLockFor(key)){
            File audio=file(reciter,ayah),digest=hashFile(reciter,ayah);
            long[] lengths=completionLengths(reciter,ayah.surah,ayahs);
            long expectedLength=lengths!=null&&ayah.number<lengths.length?lengths[ayah.number]:-1L;
            boolean valid=verifiedAudioFile(audio,digest,expectedLength);
            if(!valid){verifiedCompletions.remove(key);invalidCompletions.add(key);}
            return valid;
        }
    }
    /** Strong whole-Surah verification. Run on the download worker, never a render hot path. */
    boolean ready(String reciter,int surah,int ayahs){
        if(included(reciter))return true;
        ListeningMode mode=ListeningMode.forKey(reciter);
        if(mode!=ListeningMode.ARABIC){
            boolean installed=hasUrdu()||urdu.installed(surah,true);
            return mode==ListeningMode.TRANSLATION?installed:ready(ListeningMode.voice(reciter),surah,ayahs)&&installed;
        }
        String key=completionKey(reciter,surah);
        synchronized(completionLockFor(key)){
            long[] lengths=completionLengths(reciter,surah,ayahs);
            if(lengths==null){verifiedCompletions.remove(key);return false;}
            File directory=folder(reciter,surah);
            for(int i=1;i<=ayahs;i++){
                File audio=new File(directory,i+".mp3"),digest=new File(directory,i+".sha256");
                if(!verifiedAudioFile(audio,digest,lengths[i])){
                    verifiedCompletions.remove(key);invalidCompletions.add(key);return false;
                }
            }
            invalidCompletions.remove(key);verifiedCompletions.add(key);return true;
        }
    }
    private static final class ResumeState {
        final String validator;final long total;
        ResumeState(String validator,long total){this.validator=validator;this.total=total;}
    }
    private static File resumeFile(File temporary){return new File(temporary.getParentFile(),temporary.getName()+".resume");}
    private static ResumeState readResumeState(File file){
        if(!file.isFile()||file.length()>1024)return null;
        try(DataInputStream in=new DataInputStream(new BufferedInputStream(new FileInputStream(file)))){
            String validator=in.readUTF();long total=in.readLong();
            if(in.read()!=-1||validator.trim().isEmpty()||total>96L*1024*1024||total==0||total<-1)return null;
            return new ResumeState(validator,total);
        }catch(IOException invalid){return null;}
    }
    private static void writeResumeState(File file,String validator,long total)throws IOException{
        if(validator==null||validator.trim().isEmpty()||total>96L*1024*1024||total==0||total<-1){
            if(file.exists()&&!file.delete())throw new IOException("Could not clear stale recitation resume state");
            return;
        }
        File temp=new File(file.getParentFile(),file.getName()+".tmp");
        try{
            try(DataOutputStream out=new DataOutputStream(new BufferedOutputStream(new FileOutputStream(temp)))){
                out.writeUTF(validator);out.writeLong(total);out.flush();
            }
            if(file.exists()&&!file.delete())throw new IOException("Could not replace recitation resume state");
            if(!temp.renameTo(file))throw new IOException("Could not save recitation resume state");
        }finally{if(temp.exists())temp.delete();}
    }
    private static String responseValidator(HttpURLConnection connection){
        String etag=connection.getHeaderField("ETag");
        if(etag!=null){etag=etag.trim();if(!etag.isEmpty()&&!etag.regionMatches(true,0,"W/",0,2))return etag;}
        String modified=connection.getHeaderField("Last-Modified");
        return modified==null||modified.trim().isEmpty()?null:modified.trim();
    }
    private static void clearPartial(File temporary,File resume)throws IOException{
        if(temporary.exists()&&!temporary.delete())throw new IOException("Could not clear stale recitation download");
        if(resume.exists()&&!resume.delete())throw new IOException("Could not clear stale recitation resume state");
    }
    File obtain(String reciter,Ayah a)throws Exception{return obtain(reciter,a,null,null);}
    // CDN 3940 for Alafasy includes 37:151 and repeats its last phrase before 37:152.
    // Only this exact MP3 has the reviewed frame boundary. Keep downloaded files intact.
    static long recitationStart(String reciter,Ayah ayah,File file)throws Exception{
        if(ayah.surah==37&&ayah.number==152&&"ar.alafasy".equals(reciter)&&file.length()==317776
                &&"64e7499e7977a274137f5a6c494f540a1096bd8d6468d2d546ab5f96ac124e77".equals(ContentStore.hash(file)))
            return 209396L;
        return 0L;
    }
    private File obtain(String reciter,Ayah a,SurahStream stream,TransferObserver observer)throws Exception{
        boolean batchDownload=stream!=null;
        int global=RecitationAddress.globalNumber(a);
        reciter=valid(reciter);ReentrantLock lock=lockFor(reciter+":"+a.id);
        acquireTransferLock(lock,batchDownload);
        try{
            checkCancelled(batchDownload);
            File target=file(reciter,a),hash=hashFile(reciter,a),directory=target.getParentFile();
            // A batch rebuilds the inventory after all ayahs are saved. Reuse valid clips
            // without waiting for a concurrent inventory read of the previous marker.
            if(batchDownload?verifiedAudioFile(target,hash,-1L):ayahReady(reciter,a,QuranReference.ayahCount(a.surah)))return target;
            File completion=new File(directory,"complete.json");
            synchronized(completionLockFor(completionKey(reciter,a.surah))){
                invalidateCompletion(reciter,a.surah);
                if(completion.exists()&&!completion.delete())throw new IOException("Could not invalidate stale Surah completion state");
            }
            if(!directory.isDirectory()&&!directory.mkdirs())throw new IOException("Audio storage unavailable");
            File temporary=new File(directory,a.number+".download"),resume=resumeFile(temporary);
            AyahArchive.Clip clip=archive.clip(reciter,global);
            URL url=new URL(AyahArchive.url(reciter,a.surah));
            if(stream==null||!stream.copy(url,reciter,a,clip,temporary,resume,observer))
                transfer(url,temporary,resume,clip.length,clip,batchDownload,observer);
            String sha=ContentStore.hash(temporary);
            if(temporary.length()!=clip.length||!clip.sha256.equals(sha)){
                clearPartial(temporary,resume);
                throw new IOException("Ayah recording integrity check failed");
            }
            try{
                MediaMetadataRetriever media=new MediaMetadataRetriever();try{media.setDataSource(temporary.getAbsolutePath());String duration=media.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);if(duration==null||Long.parseLong(duration)<=0)throw new IOException("Invalid audio file");}finally{media.release();}
            }catch(Exception invalid){clearPartial(temporary,resume);throw invalid;}
            if(Thread.currentThread().isInterrupted()||(batchDownload&&batch.paused()))throw new InterruptedIOException(batchDownload?"Download paused":"Playback cancelled");
            if(target.exists()&&!target.delete())throw new IOException("Could not replace audio");
            if(!temporary.renameTo(target))throw new IOException("Could not install audio");
            if(resume.exists()&&!resume.delete())throw new IOException("Could not clear completed recitation resume state");
            // Keep the existing sidecar format so verified v2 downloads remain available offline.
            try(FileOutputStream out=new FileOutputStream(hash)){out.write(sha.getBytes(StandardCharsets.UTF_8));out.getFD().sync();}
            return target;
        }finally{lock.unlock();}
    }
    private void attach(HttpURLConnection connection,boolean batchDownload)throws InterruptedIOException{
        if(batchDownload)batch.attach(connection);
        else{
            synchronized(playbackConnectionLock){
                if(Thread.currentThread().isInterrupted()){AudioTransfer.disconnect(connection);throw new InterruptedIOException("Playback cancelled");}
                activePlaybackConnection=connection;
            }
        }
    }

    private void release(HttpURLConnection connection,boolean batchDownload){
        if(batchDownload)batch.release(connection);
        else{
            boolean owned;
            synchronized(playbackConnectionLock){
                owned=activePlaybackConnection==connection;
                if(owned)activePlaybackConnection=null;
            }
            if(owned)AudioTransfer.disconnect(connection);
        }
    }

    /**
     * For an explicit Surah download, request consecutive missing entries together.
     * Keep only the current MP3 on disk and a small buffer in memory. Each entry still
     * goes through obtain's normal lock, resume, digest, decoder and publication checks.
     */
    private final class SurahStream implements AutoCloseable {
        final int count;
        final byte[] buffer=new byte[32768];
        private HttpURLConnection connection;
        private DataInputStream input;
        private int position,end;
        private boolean capped;
        SurahStream(int count){this.count=count;}

        @Override public void close(){
            if(connection!=null)release(connection,true);
            if(input!=null)try{input.close();}catch(IOException ignored){}
            input=null;connection=null;
        }

        private boolean open(URL url,File directory,String voice,Ayah first,AyahArchive.Clip clip)throws Exception{
            int last=clip.offset+clip.length;
            for(int n=first.number+1;n<=count;n++){
                if(new File(directory,n+".mp3").exists()||new File(directory,n+".download").exists())break;
                AyahArchive.Clip next=archive.clip(voice,first.ordinal+1+n-first.number);
                if(next.archiveBytes!=clip.archiveBytes||next.offset!=last+38)break;
                last=next.offset+next.length;
            }
            if(last==clip.offset+clip.length)return false;
            connection=connect(url);
            connection.setRequestProperty("Range","bytes="+clip.offset+"-"+(last-1));
            attach(connection,true);
            int response=connection.getResponseCode();
            if(!"https".equalsIgnoreCase(connection.getURL().getProtocol()))
                throw new IOException("Reciter source redirected away from HTTPS");
            if(response!=206)throw AudioTransfer.responseFailure(connection,response);
            AudioHttpRange.Range range=AudioHttpRange.parse(connection.getHeaderField("Content-Range"),
                    clip.offset,clip.archiveBytes,connection.getContentLengthLong());
            if(range.end>=last)throw new IOException("Response exceeds the requested Surah range");
            if(range.end!=last-1){
                // A server with a range cap can still serve individual MP3s in parts.
                close();capped=true;return false;
            }
            input=new DataInputStream(connection.getInputStream());
            position=clip.offset;end=last;
            return true;
        }

        boolean copy(URL url,String voice,Ayah ayah,AyahArchive.Clip clip,File temp,File resume,
                     TransferObserver observer)throws Exception{
            if(capped)return false;
            if(temp.length()>0){close();return false;}
            if(input!=null&&position+38!=clip.offset)close();
            if(input==null){
                if(!open(url,temp.getParentFile(),voice,ayah,clip))return false;
            }else{
                // The pinned ZIP layout has a 30-byte local header and an 8-byte name.
                input.readFully(buffer,0,38);
                position+=38;
            }
            long usable=temp.getParentFile().getUsableSpace();
            if(usable>0&&usable<clip.length+STORAGE_HEADROOM_BYTES)
                throw new IOException("Not enough phone storage for recitation audio");
            writeResumeState(resume,responseValidator(connection),clip.length);
            int saved=0;
            long lastProgress=0;
            try(FileOutputStream out=new FileOutputStream(temp)){
                while(saved<clip.length){
                    checkCancelled(true);
                    int n=input.read(buffer,0,Math.min(buffer.length,clip.length-saved));
                    if(n<0)throw new EOFException("Incomplete Surah download");
                    checkCancelled(true);
                    out.write(buffer,0,n);saved+=n;position+=n;
                    long now=System.nanoTime();
                    if(lastProgress==0||now-lastProgress>=250_000_000L||saved==clip.length){
                        observer.update(DownloadProgress.Phase.DOWNLOADING,saved,clip.length);
                        lastProgress=now;
                    }
                }
                out.getFD().sync();
            }
            if(position==end)close();
            checkCancelled(true);
            observer.update(DownloadProgress.Phase.VERIFYING,saved,clip.length);
            return true;
        }
    }

    private HttpURLConnection connect(URL url)throws IOException{
        HttpURLConnection connection=connections.open(url);
        connection.setConnectTimeout(15000);connection.setReadTimeout(30000);
        connection.setInstanceFollowRedirects(true);
        connection.setRequestProperty("Accept-Encoding","identity");
        connection.setRequestProperty("User-Agent","Aaris-Quran/0.5 recitation");
        return connection;
    }

    // Both audio sources use the same cancellation, validators, Range and retry rules.
    private void transfer(URL url,File temporary,File resume,long expected,AyahArchive.Clip clip,boolean batchDownload,TransferObserver observer)throws Exception{
        File directory=temporary.getParentFile();
        long existing=temporary.isFile()?temporary.length():0L;ResumeState state=readResumeState(resume);
        if(existing<0||existing>expected||(existing>0&&state==null)||
                (state!=null&&state.total>0&&state.total!=expected)){
            clearPartial(temporary,resume);existing=0;state=null;
        }else if(existing==0&&resume.exists()){
            if(!resume.delete())throw new IOException("Could not clear stale recitation resume state");
            state=null;
        }
        boolean transferComplete=existing>=512&&state!=null&&state.total==existing;
        if(!transferComplete){
            boolean restarted=false;
            int followUps=0;
            while(true){
                if(Thread.currentThread().isInterrupted())throw new InterruptedIOException(batchDownload?"Download paused":"Playback cancelled");
                if(batchDownload&&batch.paused())throw new InterruptedIOException("Download paused");
                existing=temporary.isFile()?temporary.length():0L;state=readResumeState(resume);
                if(existing>0&&state==null){clearPartial(temporary,resume);existing=0;}
                HttpURLConnection connection=connect(url);
                // Resume offsets on disk are relative to the MP3. HTTP addresses the ZIP.
                if(clip!=null)connection.setRequestProperty("Range",clip.range(existing));
                else if(existing>0)connection.setRequestProperty("Range","bytes="+existing+"-");
                if(existing>0)connection.setRequestProperty("If-Range",state.validator);
                attach(connection,batchDownload);
                try{
                    int response=connection.getResponseCode();
                    if(!"https".equalsIgnoreCase(connection.getURL().getProtocol()))throw new IOException("Reciter source redirected away from HTTPS");
                    if(existing>0&&response==416&&!restarted){
                        clearPartial(temporary,resume);restarted=true;continue;
                    }
                    if(response!=200&&response!=206)throw AudioTransfer.responseFailure(connection,response);
                    if(clip!=null&&response==200){
                        // If-Range can yield the entire ZIP after a validator change. Never
                        // consume it as one verse or fetch a large Surah for a single tap.
                        if(existing>0&&!restarted){clearPartial(temporary,resume);restarted=true;continue;}
                        throw new IOException("Reciter source ignored the requested ayah range");
                    }
                    if(clip==null&&existing==0&&response==206)throw new IOException("Reciter source returned an unsolicited partial response");
                    boolean append=existing>0&&response==206;
                    long base=append?existing:0L;
                    long declared=connection.getContentLengthLong();
                    long start=clip==null?existing:clip.offset+existing;
                    long objectBytes=clip==null?expected:clip.archiveBytes;
                    AudioHttpRange.Range range=response==206?AudioHttpRange.parse(connection.getHeaderField("Content-Range"),start,objectBytes,declared):null;
                    if(clip!=null&&range.end>=clip.offset+clip.length)
                        throw new IOException("Audio response exceeds this ayah");
                    long responseLength=range==null?declared:range.length;
                    long total=clip!=null?clip.length:range==null?(declared>=0?declared:-1L):range.total;
                    if(append&&state.total>0&&total!=state.total){
                        clearPartial(temporary,resume);if(!restarted){restarted=true;continue;}
                        throw new IOException("Reciter source changed during resume");
                    }
                    String validator=responseValidator(connection);
                    // A missing or weak response validator cannot establish that
                    // these bytes belong to the saved recording. Restart cleanly.
                    if(append&&!state.validator.equals(validator)){
                        clearPartial(temporary,resume);if(!restarted){restarted=true;continue;}
                        throw new IOException("Reciter source changed during resume");
                    }
                    String stableValidator=append?state.validator:validator;
                    // A server may replace a saved object with a fresh 200 response. Remove its
                    // old bytes before pairing the partial file with the replacement validator;
                    // getInputStream() can fail before FileOutputStream has a chance to truncate it.
                    if(!append&&existing>0){clearPartial(temporary,resume);existing=0;}
                    writeResumeState(resume,stableValidator,total);
                    long finalDeclared=total>=0?total:(declared<0?-1L:base+declared);
                    if(finalDeclared>0&&finalDeclared!=expected){
                        clearPartial(temporary,resume);throw new IOException("Unexpected audio size");
                    }
                    long needed=finalDeclared<0?-1L:Math.max(0L,finalDeclared-base)+STORAGE_HEADROOM_BYTES;
                    long usable=directory.getUsableSpace();
                    if(needed>=0&&usable>0&&usable<needed)throw new IOException("Not enough phone storage for recitation audio");
                    long received=0,lastProgressNanos=0;
                    if(observer!=null)observer.update(DownloadProgress.Phase.DOWNLOADING,base,finalDeclared);
                    try(InputStream in=connection.getInputStream();FileOutputStream out=new FileOutputStream(temporary,append)){
                        byte[] b=new byte[32768];int n;while((n=in.read(b))!=-1){
                            if(Thread.currentThread().isInterrupted()||(batchDownload&&batch.paused()))throw new InterruptedIOException(batchDownload?"Download paused":"Playback cancelled");
                            received+=n;long count=base+received;
                            if((responseLength>=0&&received>responseLength)||count>expected){
                                // Discard this malformed response, retaining the verified resume
                                // prefix. A full-size partial must not bypass validation on retry.
                                out.getChannel().truncate(base);out.getFD().sync();
                                if(observer!=null)observer.update(DownloadProgress.Phase.DOWNLOADING,base,finalDeclared);
                                throw new IOException("Audio response exceeded its declared interval");
                            }
                            out.write(b,0,n);
                            long now=System.nanoTime();
                            if(observer!=null&&(lastProgressNanos==0||now-lastProgressNanos>=250_000_000L||count==finalDeclared)){
                                lastProgressNanos=now;observer.update(DownloadProgress.Phase.DOWNLOADING,count,finalDeclared);
                            }
                        }out.getFD().sync();
                    }
                    long count=temporary.length();
                    if(responseLength>=0&&received!=responseLength)throw new IOException("Incomplete audio; retry will resume");
                    // A valid 206 may cover only a subset of the requested remaining bytes.
                    // Continue with the saved validator and the next exact offset; malformed
                    // or truncated intervals still fail before reaching this continuation.
                    if(range!=null&&count<total&&stableValidator!=null&&followUps++<AudioHttpRange.MAX_FOLLOW_UPS)continue;
                    if(total>=0&&count!=total)throw new IOException("Incomplete audio; retry will resume");
                    if(count<512){clearPartial(temporary,resume);throw new IOException("Incomplete audio");}
                    transferComplete=true;break;
                }finally{
                    release(connection,batchDownload);
                }
            }
        }
        if(!transferComplete)throw new IOException("Incomplete audio");
        if(Thread.currentThread().isInterrupted()||(batchDownload&&batch.paused()))throw new InterruptedIOException(batchDownload?"Download paused":"Playback cancelled");
        if(observer!=null)observer.update(DownloadProgress.Phase.VERIFYING,temporary.length(),temporary.length());
    }

    UrduAudio.Track obtainUrdu(int surah)throws Exception{return obtainUrdu(surah,false,null);}
    private UrduAudio.Track obtainUrdu(int surah,boolean batchDownload,TransferObserver observer)throws Exception{
        UrduAudio.Track track=urdu.track(surah);
        ReentrantLock lock=lockFor("urdu:"+surah);
        acquireTransferLock(lock,batchDownload);
        try{
            checkCancelled(batchDownload);
            if(urdu.installed(surah,true))return track.playback();
            UrduAudio.Ending edit=track.ending();
            if(edit==null||!track.valid())downloadOriginal(surah,track,batchDownload,observer);
            if(edit==null)return track;
            checkCancelled(batchDownload);
            try{
                byte[] clip=edit.localClip(track);
                if(clip==null){
                    Long failed=endingFailures.get(surah);
                    if(!batchDownload&&failed!=null&&System.nanoTime()-failed<TimeUnit.SECONDS.toNanos(60))
                        return track;
                    clip=fetchEnding(edit,batchDownload);
                }
                checkCancelled(batchDownload);
                UrduAudio.Track result=urdu.installEnding(surah,track,clip);
                endingFailures.remove(surah);
                return result;
            }catch(IOException failure){
                checkCancelled(batchDownload);
                if(batchDownload)throw failure;
                // Keep previously downloaded audio playable offline. Never count it
                // as a completed repair or pair it with the new cue table.
                endingFailures.put(surah,System.nanoTime());
                return track;
            }
        }finally{lock.unlock();}
    }

    private final Map<Integer,Long> endingFailures=new java.util.concurrent.ConcurrentHashMap<>();

    private byte[] fetchEnding(UrduAudio.Ending edit,boolean batchDownload)throws IOException{
        checkCancelled(batchDownload);
        HttpURLConnection connection=connections.open(new URL(edit.donor.url));
        connection.setConnectTimeout(batchDownload?15000:3500);
        connection.setReadTimeout(batchDownload?30000:5000);
        connection.setInstanceFollowRedirects(true);
        connection.setRequestProperty("Accept-Encoding","identity");
        int last=edit.position+edit.payload-1;
        connection.setRequestProperty("Range","bytes="+edit.position+"-"+last);
        attach(connection,batchDownload);
        try{
            int response=connection.getResponseCode();
            if(!"https".equalsIgnoreCase(connection.getURL().getProtocol()))
                throw new IOException("Urdu source redirected away from HTTPS");
            if(response!=206)throw AudioTransfer.responseFailure(connection,response);
            AudioHttpRange.Range range=AudioHttpRange.parse(connection.getHeaderField("Content-Range"),
                edit.position,edit.donor.sourceBytes,connection.getContentLengthLong());
            if(range.end!=last)throw new IOException("Mismatched Urdu ending range");
            try(InputStream in=connection.getInputStream()){
                return UrduAac.rewrapRange(in,edit.sizes);
            }
        }finally{release(connection,batchDownload);}
    }

    private void downloadOriginal(int surah,UrduAudio.Track track,boolean batchDownload,TransferObserver observer)throws Exception{
        File directory=track.file.getParentFile();
        if(!directory.isDirectory()&&!directory.mkdirs()&&!directory.isDirectory())throw new IOException("Audio storage unavailable");
        File temp=new File(directory,track.sourceHash+".download"),resume=resumeFile(temp);
        long needed=track.bytes+Math.max(0,track.sourceBytes-temp.length())+STORAGE_HEADROOM_BYTES;
        long free=directory.getUsableSpace();
        if(free>0&&free<needed)throw new IOException("Not enough phone storage for Urdu audio");
        transfer(new URL(track.url),temp,resume,track.sourceBytes,null,batchDownload,observer);
        if(temp.length()!=track.sourceBytes||!track.sourceHash.equals(ContentStore.hash(temp))){
            clearPartial(temp,resume);
            throw new IOException("Urdu recording integrity check failed");
        }
        checkCancelled(batchDownload);
        urdu.install(surah,track,temp);
        clearPartial(temp,resume);
    }

    private void downloadUrdu(int surah,int saved,int total,String unit,Runnable changed)throws Exception{
        String title="Urdu · Surah "+surah;
        publish(new DownloadProgress(DownloadProgress.Phase.CONNECTING,title,0,-1,saved,total,unit,false,""),changed);
        for(int attempt=1;;attempt++){
            checkCancelled(true);
            DownloadProgress.TransferRate rate=new DownloadProgress.TransferRate();
            try{
                obtainUrdu(surah,true,(phase,bytes,size)->{
                    DownloadProgress value=new DownloadProgress(phase,title,bytes,size,saved,total,unit,false,"");
                    publish(rate.sample(value,System.nanoTime()),changed);
                });
                return;
            }catch(IOException failure){
                long delay=batch.paused()?-1:AudioTransfer.retryDelay(failure,attempt,false);
                if(delay<0)throw failure;
                publish(snapshot.phase(DownloadProgress.Phase.RETRYING,AudioTransfer.retryMessage(attempt)),changed);
                batch.waitForRetry(delay);
            }
        }
    }
    private void publish(DownloadProgress value,Runnable changed){
        synchronized(this){
            snapshot=batch.paused()&&value.inProgress()?value.phase(DownloadProgress.Phase.PAUSING,""):value;
            progress=snapshot.text();
        }
        if(changed!=null)changed.run();
    }
    private File downloadAyah(SurahStream stream,String reciter,Ayah ayah,String title,int saved,int total,String unit,Runnable changed)throws Exception{
        for(int attempt=1;;attempt++){
            checkCancelled(true);
            // Each attempt measures only fresh network bytes. obtain releases its
            // file lock and HTTP connection before the retry delay, so playback
            // may still fetch the same ayah and the next attempt can reuse it.
            DownloadProgress.TransferRate rate=new DownloadProgress.TransferRate();
            try{
                return obtain(reciter,ayah,stream,(phase,bytes,size)->{
                    DownloadProgress update=new DownloadProgress(phase,title,bytes,size,saved,total,unit,false,"");
                    publish(rate.sample(update,System.nanoTime()),changed);
                });
            }catch(Exception failure){
                stream.close();
                // Reconcile throttled progress with the actual validator-bound partial.
                File partial=new File(folder(reciter,ayah.surah),ayah.number+".download");
                ResumeState state=readResumeState(resumeFile(partial));
                long kept=state==null?0:partial.length();
                if(kept>MAX_AUDIO_BYTES||state!=null&&state.total>0&&kept>state.total)kept=0;
                DownloadProgress retained=new DownloadProgress(DownloadProgress.Phase.DOWNLOADING,title,kept,
                        state==null?-1:state.total,saved,total,unit,false,"");
                long delay=failure instanceof IOException&&!batch.paused()
                        ?AudioTransfer.retryDelay((IOException)failure,attempt,false):-1;
                if(delay<0){publish(retained,changed);throw failure;}
                publish(retained.phase(DownloadProgress.Phase.RETRYING,AudioTransfer.retryMessage(attempt)),changed);
                batch.waitForRetry(delay);
            }
        }
    }
    void runReservedDownload(ContentStore content,String reciter,int startSurah,int endSurah,Runnable changed)throws Exception{
        synchronized(this){
            if(!busy)throw new IllegalStateException("Recitation download was not reserved");
            lastRequest=new Request(reciter,startSurah,endSurah);
        }
        ListeningMode mode=ListeningMode.forKey(reciter);
        reciter=ListeningMode.voice(reciter);
        String unit=mode==ListeningMode.TRANSLATION?"Surahs":mode==ListeningMode.BOTH?"tracks":"ayahs";
        int completedAyahs=0,totalAyahs=0;
        DownloadProgress.Phase terminal=DownloadProgress.Phase.COMPLETE;String terminalMessage="";
        try{
            if(startSurah<1||endSurah>114||startSurah>endSurah)throw new IOException("Invalid Surah range");
            for(int s=startSurah;s<=endSurah;s++)
                totalAyahs+=(mode==ListeningMode.TRANSLATION?0:content.surah(s).count)+(mode==ListeningMode.ARABIC?0:1);
            for(int s=startSurah;s<=endSurah&&!batch.paused();s++){
                activeSurah=s;
                if(mode!=ListeningMode.ARABIC){
                    if(!hasUrdu())downloadUrdu(s,completedAyahs,totalAyahs,unit,changed);
                    completedAyahs++;
                    publish(new DownloadProgress(DownloadProgress.Phase.DOWNLOADING,"Urdu · Surah "+s,0,-1,
                            completedAyahs,totalAyahs,unit,false,""),changed);
                    if(mode==ListeningMode.TRANSLATION||batch.paused())continue;
                }
                if(included(reciter)){
                    completedAyahs+=content.surah(s).count;
                    continue;
                }
                JSONObject completed=new JSONObject();int count=content.surah(s).count;
                try(SurahStream stream=new SurahStream(count)){
                    for(int a=1;a<=count&&!batch.paused();a++){
                        final int saved=completedAyahs,total=totalAyahs;
                        final String title=NAMES[index(reciter)]+" · Surah "+s+" · Ayah "+a;
                        publish(new DownloadProgress(DownloadProgress.Phase.CONNECTING,title,0,-1,saved,total,unit,false,""),changed);
                        Ayah ayah=content.ayah("Q:"+s+":"+a);
                        File file=downloadAyah(stream,reciter,ayah,title,saved,total,unit,changed);
                        completed.put(""+a,file.length());completedAyahs++;
                        // The current ayah has joined the completed count; reset its fraction so it
                        // cannot be counted twice in the batch percentage.
                        publish(new DownloadProgress(DownloadProgress.Phase.DOWNLOADING,title,0,-1,completedAyahs,totalAyahs,unit,false,""),changed);
                    }
                }
                if(!batch.paused()){
                    File temp=new File(folder(reciter,s),"complete.tmp"),target=new File(folder(reciter,s),"complete.json");
                    publish(snapshot.phase(DownloadProgress.Phase.VERIFYING,""),changed);
                    try(FileOutputStream out=new FileOutputStream(temp)){
                        out.write(completed.toString().getBytes(StandardCharsets.UTF_8));out.getFD().sync();
                    }
                    synchronized(completionLockFor(completionKey(reciter,s))){
                        invalidateCompletion(reciter,s);
                        if(target.exists()&&!target.delete())throw new IOException("Could not replace Surah completion state");
                        if(!temp.renameTo(target))throw new IOException("Could not finish Surah download");
                        if(!ready(reciter,s,count)){target.delete();invalidateCompletion(reciter,s);throw new IOException("Downloaded Surah verification failed");}
                    }
                }
            }
            terminal=batch.paused()?DownloadProgress.Phase.PAUSED:DownloadProgress.Phase.COMPLETE;
        }catch(Exception failure){
            // SocketTimeoutException is also InterruptedIOException. It is a retryable network
            // failure, not proof that the user paused this download.
            boolean paused=batch.paused()||Thread.currentThread().isInterrupted();
            String message=failure.getMessage();
            terminal=paused?DownloadProgress.Phase.PAUSED:DownloadProgress.Phase.FAILED;
            terminalMessage=paused?"":"Stopped · "+(message==null?"Download failed; tap Retry":message);
            throw failure;
        }finally{
            synchronized(this){snapshot=snapshot.phase(terminal,terminalMessage);progress=snapshot.text();busy=false;}
            if(changed!=null)changed.run();
        }
    }
}

package com.aaris.quran;

import static org.junit.Assert.*;
import android.app.Application;
import android.content.Context;
import android.media.MediaMetadataRetriever;
import android.os.Looper;
import com.aaris.quran.core.Ayah;
import java.io.*;
import java.lang.reflect.Field;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowMediaMetadataRetriever;

/** Real files, download workers and checksums; only the remote HTTP boundary is controlled. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=35,application=Application.class)
@LooperMode(LooperMode.Mode.PAUSED)
public final class DownloadLifecycleTest {
    private Context context;
    private QuranAudioStore store;
    private ExecutorService worker;
    private QuranAudioDownloadManager words;
    private ContentStore content;
    @Before public void setup()throws Exception{
        context=RuntimeEnvironment.getApplication();store=new QuranAudioStore(context,QuranAudioStore.CANONICAL_ALIGNMENT_HASH);
        worker=Executors.newSingleThreadExecutor();
    }
    @After public void close()throws Exception{
        if(words!=null)words.cancel();
        worker.shutdownNow();assertTrue(worker.awaitTermination(5,TimeUnit.SECONDS));
        if(content!=null)content.close();
        try(java.util.stream.Stream<java.nio.file.Path> paths=Files.walk(context.getFilesDir().toPath())){
            for(java.nio.file.Path path:(Iterable<java.nio.file.Path>)paths.sorted(Comparator.reverseOrder())::iterator)Files.deleteIfExists(path);
        }
    }

    @Test public void ratesExcludeSavedBytesAndEstimatesRequireRealTransferTimeAndSize(){
        DownloadProgress.TransferRate meter=new DownloadProgress.TransferRate();
        DownloadProgress saved=new DownloadProgress(DownloadProgress.Phase.DOWNLOADING,"Word",500000,1000000,0,1,"Surah","");
        DownloadProgress current=new DownloadProgress(DownloadProgress.Phase.DOWNLOADING,"Word",600000,1000000,0,1,"Surah","");
        assertEquals(0,meter.sample(saved,0).bytesPerSecond);
        assertEquals(0,meter.sample(current,100_000_000L).bytesPerSecond);
        DownloadProgress measured=meter.sample(current,1_000_000_000L);
        assertEquals(100000,measured.bytesPerSecond);
        assertTrue(measured.detail().contains("100.0 KB/s · ~4s left"));
        assertFalse(measured.phase(DownloadProgress.Phase.PAUSED,"").text().contains("/s"));
        assertFalse(measured.phase(DownloadProgress.Phase.VERIFYING,"").text().contains("left"));
        meter.reset();assertEquals(0,meter.sample(current,2_000_000_000L).bytesPerSecond);
        assertEquals(0,meter.sample(saved,3_000_000_000L).bytesPerSecond);
        DownloadProgress unknown=new DownloadProgress(DownloadProgress.Phase.DOWNLOADING,"Word",700000,-1,1,20,"Surahs","");
        String label=meter.sample(unknown,4_000_000_000L).detail();
        assertTrue(label.contains("200.0 KB/s"));assertFalse(label.contains("~"));
    }

    @Test public void receivingEveryByteDoesNotClaimVerifiedCompletion(){
        DownloadProgress receiving=new DownloadProgress(DownloadProgress.Phase.DOWNLOADING,"Word audio",1000,1000,0,1,"Surah","");
        assertEquals(99,receiving.percent());assertEquals(99,receiving.phase(DownloadProgress.Phase.VERIFYING,"").percent());
        assertEquals(100,receiving.phase(DownloadProgress.Phase.COMPLETE,"").percent());
        DownloadProgress unknown=new DownloadProgress(DownloadProgress.Phase.DOWNLOADING,"Word audio",1000,-1,0,1,"Surah","");
        assertEquals(-1,unknown.percent());assertTrue(unknown.detail().contains("1.0 KB downloaded"));
        DownloadProgress batch=new DownloadProgress(DownloadProgress.Phase.DOWNLOADING,"Word",250,1000,2,10,"Surahs","");
        assertEquals(25,batch.percent());assertTrue(batch.detail().contains("2/10 Surahs saved"));
        assertEquals("",DownloadProgress.IDLE.text());
        for(int percent=0;percent<100;percent++){
            assertEquals(percent,new DownloadProgress(DownloadProgress.Phase.DOWNLOADING,"Words",percent,100,0,1,"Surah","").percent());
        }
        for(DownloadProgress.Phase phase:DownloadProgress.Phase.values()){
            boolean active=Arrays.asList(DownloadProgress.Phase.CHECKING,DownloadProgress.Phase.CONNECTING,
                    DownloadProgress.Phase.DOWNLOADING,DownloadProgress.Phase.RETRYING,DownloadProgress.Phase.VERIFYING).contains(phase);
            assertEquals(phase.name(),active,receiving.phase(phase,"").inProgress());
        }
    }

    @Test public void byteRangeMustMatchStartEndTotalAndDeclaredBody()throws Exception{
        assertEquals(1000,AudioHttpRange.total("bytes 100-999/1000",100,1000,900));
        assertEquals(1000,AudioHttpRange.total("bytes 100-199/1000",100,1000,100));
        for(String header:new String[]{"bytes 101-999/1000","bytes 100-99/1000","bytes 100-1000/1000","bytes 100-999/2000","bytes 100-anything/1000","bytes 100-999/*","bytes 100-999/1000 trailing","bytes 100-999/9999999999999999999999"}){
            try{AudioHttpRange.total(header,100,1000,900);fail("Invalid range accepted: "+header);}catch(IOException expected){}
        }
        try{AudioHttpRange.total("bytes 100-999/1000",100,1000,899);fail("Mismatched response length accepted");}catch(IOException expected){}
    }

    private static FakeConnection boundedRange(byte[] bytes,int start,int limit)throws IOException{
        int end=Math.min(bytes.length,start+limit);
        FakeConnection part=new FakeConnection(206,end-start,new ByteArrayInputStream(Arrays.copyOfRange(bytes,start,end)));
        part.headers.put("Content-Range","bytes "+start+"-"+(end-1)+"/"+bytes.length);
        part.headers.put("ETag","\"stable\"");return part;
    }

    @Test public void completeButCappedRangesDoNotUseUpWordRetryAttempts()throws Exception{
        byte[] bytes=catalogFixture(store);
        File partial=store.partialFile(1);
        Files.write(partial.toPath(),Arrays.copyOf(bytes,1024));
        List<FakeConnection> requests=new CopyOnWriteArrayList<>();
        words=new QuranAudioDownloadManager(store,worker,()->{},url->{
            FakeConnection part=boundedRange(bytes,(int)partial.length(),16384);
            requests.add(part);return part;
        });
        Completion done=new Completion();words.downloadSurah(1,done);
        await(()->done.complete.get()||done.error.get());
        assertTrue(words.progress(),done.complete.get());assertTrue(requests.size()>3);
        for(int i=0;i<requests.size();i++)
            assertEquals("bytes="+(1024+i*16384)+"-",requests.get(i).getRequestProperty("Range"));
        assertArrayEquals(bytes,Files.readAllBytes(store.surahFile(1).toPath()));
        assertEquals(100,words.snapshot().percent());
    }

    @Test public void chunkedWordResumeRejectsBytesBeyondItsAdvertisedRangeAndCanRetry()throws Exception{
        byte[] bytes=catalogFixture(store);int prefix=1024;
        Files.write(store.partialFile(1).toPath(),Arrays.copyOf(bytes,prefix));
        AtomicBoolean valid=new AtomicBoolean();List<FakeConnection> requests=new CopyOnWriteArrayList<>();
        words=new QuranAudioDownloadManager(store,worker,()->{},url->{
            FakeConnection c=new FakeConnection(206,-1,new ByteArrayInputStream(Arrays.copyOfRange(bytes,prefix,bytes.length)));
            c.headers.put("Content-Range","bytes "+prefix+"-"+(valid.get()?bytes.length-1:prefix+511)+"/"+bytes.length);
            requests.add(c);return c;
        });
        Completion failed=new Completion();words.downloadSurah(1,failed);await(()->failed.error.get());
        assertEquals(3,requests.size());assertFalse(failed.complete.get());assertFalse(store.installedSurah(1));
        assertEquals(DownloadProgress.Phase.FAILED,words.snapshot().phase);assertEquals(prefix,words.snapshot().bytesDone);
        assertArrayEquals("Malformed response cannot replace the existing valid prefix",Arrays.copyOf(bytes,prefix),Files.readAllBytes(store.partialFile(1).toPath()));
        valid.set(true);Completion retried=new Completion();words.resume(retried);await(()->retried.complete.get());
        assertEquals("bytes="+prefix+"-",requests.get(3).getRequestProperty("Range"));
        assertArrayEquals(bytes,Files.readAllBytes(store.surahFile(1).toPath()));
    }

    @Test public void aLateExtraChunkCannotTurnMalformedWordAudioIntoACompleteRetryShortcut()throws Exception{
        byte[] bytes=catalogFixture(store);int prefix=bytes.length-1024;
        Files.write(store.partialFile(1).toPath(),Arrays.copyOf(bytes,prefix));
        List<FakeConnection> requests=new CopyOnWriteArrayList<>();
        words=new QuranAudioDownloadManager(store,worker,()->{},url->{
            InputStream body=new SequenceInputStream(new ByteArrayInputStream(Arrays.copyOfRange(bytes,prefix,bytes.length)),new ByteArrayInputStream(new byte[]{1}));
            FakeConnection c=new FakeConnection(206,-1,body);c.headers.put("Content-Range","bytes "+prefix+"-"+(bytes.length-1)+"/"+bytes.length);
            requests.add(c);return c;
        });
        Completion listener=new Completion();words.downloadSurah(1,listener);await(()->listener.error.get());
        assertEquals("Every retry must make a real request after an overlong response",3,requests.size());
        assertFalse(listener.complete.get());assertFalse(store.installedSurah(1));
        assertArrayEquals(Arrays.copyOf(bytes,prefix),Files.readAllBytes(store.partialFile(1).toPath()));
    }

    @Test public void validShortWordRangesContinueWithoutExhaustingTheFailureRetryBudget()throws Exception{
        byte[] bytes=catalogFixture(store);int prefix=8192,segment=16384;
        Files.write(store.partialFile(1).toPath(),Arrays.copyOf(bytes,prefix));
        List<FakeConnection> requests=new CopyOnWriteArrayList<>();
        words=new QuranAudioDownloadManager(store,worker,()->{},url->{
            int start=(int)store.partialFile(1).length(),end=Math.min(bytes.length,start+segment);
            assertTrue("Every successful response must advance the resume offset",end>start);
            FakeConnection connection=new FakeConnection(206,requests.size()%2==0?-1:end-start,
                    new ByteArrayInputStream(Arrays.copyOfRange(bytes,start,end)));
            connection.headers.put("Content-Range","bytes "+start+"-"+(end-1)+"/"+bytes.length);
            requests.add(connection);return connection;
        });
        Completion completion=new Completion();words.downloadSurah(1,completion);
        await(()->completion.complete.get()||completion.error.get());
        assertTrue("Legal server-sized intervals are progress, not failed attempts",completion.complete.get());
        assertFalse(completion.error.get());assertTrue(requests.size()>3);
        assertEquals((bytes.length-prefix+segment-1)/segment,requests.size());
        for(int i=0;i<requests.size();i++)assertEquals("bytes="+(prefix+i*segment)+"-",requests.get(i).getRequestProperty("Range"));
        assertArrayEquals(bytes,Files.readAllBytes(store.surahFile(1).toPath()));
        assertTrue(store.installedSurah(1));assertEquals(DownloadProgress.Phase.COMPLETE,words.snapshot().phase);
    }

    @Test public void wordAudioShowsPartialBytesPausesAndResumesWithoutStartingOver()throws Exception{
        byte[] bytes=catalogFixture(store);
        BlockingBytes firstBody=new BlockingBytes(bytes,32_768);
        FakeConnection first=new FakeConnection(200,bytes.length,firstBody);
        List<FakeConnection> requests=new CopyOnWriteArrayList<>();
        words=new QuranAudioDownloadManager(store,worker,()->{},url->{
            FakeConnection result;
            if(requests.isEmpty())result=first;
            else{
                int saved=(int)store.partialFile(1).length();
                result=new FakeConnection(206,bytes.length-saved,new ByteArrayInputStream(Arrays.copyOfRange(bytes,saved,bytes.length)));
                result.headers.put("Content-Range","bytes "+saved+"-"+(bytes.length-1)+"/"+bytes.length);
            }
            requests.add(result);return result;
        });
        Completion listener=new Completion();words.downloadSurah(1,listener);
        await(()->words.snapshot().bytesDone>0&&firstBody.blocked.getCount()==0);
        assertTrue(words.busy());assertEquals(DownloadProgress.Phase.DOWNLOADING,words.snapshot().phase);
        assertTrue(words.percent()>0&&words.percent()<100);assertTrue(words.progress().contains("KB"));
        words.cancel();await(()->!words.busy());
        assertEquals(DownloadProgress.Phase.PAUSED,words.snapshot().phase);
        long saved=store.partialFile(1).length();assertEquals(32_768,saved);assertFalse(store.installedSurah(1));
        words.resume(listener);await(()->listener.complete.get());
        assertEquals("bytes="+saved+"-",requests.get(1).getRequestProperty("Range"));
        assertEquals(DownloadProgress.Phase.COMPLETE,words.snapshot().phase);assertEquals(100,words.snapshot().percent());
        assertTrue(store.installedSurah(1));assertArrayEquals(bytes,Files.readAllBytes(store.surahFile(1).toPath()));
    }

    @Test public void corruptWordAudioNeverBecomesACompletedDownload()throws Exception{
        byte[] bytes=catalogFixture(store);bytes[bytes.length-1]^=1;
        words=new QuranAudioDownloadManager(store,worker,()->{},url->new FakeConnection(200,bytes.length,new ByteArrayInputStream(bytes)));
        Completion listener=new Completion();words.downloadSurah(1,listener);await(()->listener.error.get());
        assertEquals(DownloadProgress.Phase.FAILED,words.snapshot().phase);assertTrue(words.snapshot().percent()<100);
        assertFalse(store.installedSurah(1));assertFalse(store.partialFile(1).exists());assertFalse(listener.complete.get());
        assertEquals("Discarded corrupt bytes cannot appear as saved progress",0,words.snapshot().bytesDone);
        assertEquals(0,words.percent());
    }

    @Test public void aVerifiedWordDownloadSurvivesInstallFailureAndRetriesWithoutNetwork()throws Exception{
        byte[] bytes=catalogFixture(store);List<FakeConnection> requests=new CopyOnWriteArrayList<>();
        // An obstructed replacement/rollback path makes the real filesystem rename fail
        // after the whole staging file has passed size, SHA-256 and container validation.
        File target=store.surahFile(1),rollback=new File(store.root(),".001.old");
        assertTrue(target.mkdir());assertTrue(rollback.mkdir());
        Files.writeString(new File(target,"held").toPath(),"existing obstruction");
        Files.writeString(new File(rollback,"held").toPath(),"rollback obstruction");
        words=new QuranAudioDownloadManager(store,worker,()->{},url->{
            FakeConnection connection=new FakeConnection(200,bytes.length,new ByteArrayInputStream(bytes));
            requests.add(connection);return connection;
        });
        Completion first=new Completion();words.downloadSurah(1,first);await(()->first.error.get());
        assertFalse(first.complete.get());assertFalse(words.busy());assertEquals(DownloadProgress.Phase.FAILED,words.snapshot().phase);
        assertArrayEquals("A publication failure cannot erase a fully verified download",bytes,Files.readAllBytes(store.partialFile(1).toPath()));
        assertEquals(99,words.snapshot().percent());assertEquals(1,requests.size());
        Files.delete(new File(target,"held").toPath());Files.delete(target.toPath());
        Files.delete(new File(rollback,"held").toPath());Files.delete(rollback.toPath());
        Completion retried=new Completion();words.resume(retried);await(()->retried.complete.get()||retried.error.get());
        assertTrue(retried.complete.get());assertFalse(retried.error.get());
        assertEquals("Retry should revalidate and install existing bytes, without redownloading them",1,requests.size());
        assertArrayEquals(bytes,Files.readAllBytes(target.toPath()));assertTrue(store.installedSurah(1));
    }

    @Test public void invalidWordContainerIsStillDiscardedEvenWhenItsFixtureChecksumMatches()throws Exception{
        byte[] bytes=catalogFixture(store);bytes[0]='X';
        File fixture=new File(store.root(),"malformed-fixture.aqp");Files.write(fixture.toPath(),bytes);
        Field catalogField=QuranAudioStore.class.getDeclaredField("catalog");catalogField.setAccessible(true);
        @SuppressWarnings("unchecked") Map<Integer,QuranAudioStore.PackMeta> catalog=(Map<Integer,QuranAudioStore.PackMeta>)catalogField.get(store);
        catalog.put(1,new QuranAudioStore.PackMeta(1,1,bytes.length,ContentStore.hash(fixture),"https://fixture.invalid/001.aqp"));
        assertTrue(fixture.delete());
        words=new QuranAudioDownloadManager(store,worker,()->{},url->new FakeConnection(200,bytes.length,new ByteArrayInputStream(bytes)));
        Completion failed=new Completion();words.downloadSurah(1,failed);await(()->failed.error.get());
        assertFalse("The full-file retry shortcut cannot retain a malformed container",store.partialFile(1).exists());
        assertFalse(failed.complete.get());assertFalse(store.installedSurah(1));
        assertEquals(DownloadProgress.Phase.FAILED,words.snapshot().phase);
    }

    @Test public void rejectedWorkerReleasesReservationAndOffersRetry()throws Exception{
        worker.shutdown();words=new QuranAudioDownloadManager(store,worker,()->{});
        words.downloadSurah(1,new Completion());assertFalse(words.busy());assertEquals(DownloadProgress.Phase.FAILED,words.snapshot().phase);
        words.cancel();assertEquals("An idle Pause must not erase a retryable failure",DownloadProgress.Phase.FAILED,words.snapshot().phase);
    }

    @Test public void downloadAllInspectionFailureDoesNotLeaveTheManagerBusy()throws Exception{
        Field catalog=QuranAudioStore.class.getDeclaredField("catalog");catalog.setAccessible(true);
        catalog.set(store,new HashMap<Integer,QuranAudioStore.PackMeta>(){
            @Override public QuranAudioStore.PackMeta get(Object key){throw new IllegalStateException("Injected inventory failure");}
        });
        words=new QuranAudioDownloadManager(store,worker,()->{});Completion listener=new Completion();
        words.downloadAll(listener);await(()->listener.error.get());assertFalse(words.busy());
        assertEquals(DownloadProgress.Phase.FAILED,words.snapshot().phase);assertTrue(words.snapshot().resumable());
    }

    @Test public void wordAudioInventoryAndPlaybackLookupsDoNotWaitForDiskVerification()throws Exception{
        byte[] bytes=catalogFixture(store);
        File staging=store.partialFile(1);Files.write(staging.toPath(),bytes);store.installDownloaded(1,staging);
        content=new ContentStore(context);ContentStore.Word word=content.words("Q:1:1").get(0);
        Future<Integer> status;Future<QuranAudioStore.Clip> clip;
        // The store's existing disk monitor is held exactly as a hash/install would hold it.
        // UI-facing reads still complete on another thread without that monitor becoming free.
        synchronized(store){
            status=worker.submit(()->store.installedState(1));
            assertEquals(Integer.valueOf(1),status.get(1,TimeUnit.SECONDS));
            clip=worker.submit(()->store.clip(word));QuranAudioStore.Clip found=clip.get(1,TimeUnit.SECONDS);
            assertNotNull(found);assertEquals(store.surahFile(1),found.container);assertEquals(131072,found.length);
        }
    }

    @Test public void slowDisconnectCannotBlockPauseOrDisruptTheNextReservation()throws Exception{
        byte[] bytes=catalogFixture(store);
        BlockingBytes body=new BlockingBytes(bytes,4096);
        CountDownLatch entered=new CountDownLatch(1),release=new CountDownLatch(1),done=new CountDownLatch(1);
        AtomicReference<Thread> closer=new AtomicReference<>();
        List<FakeConnection> requests=new CopyOnWriteArrayList<>();
        words=new QuranAudioDownloadManager(store,worker,()->{},url->{
            FakeConnection c;
            if(requests.isEmpty())c=new FakeConnection(200,bytes.length,body){
                @Override public void disconnect(){
                    closer.set(Thread.currentThread());entered.countDown();
                    try{release.await(5,TimeUnit.SECONDS);}
                    catch(InterruptedException interrupted){Thread.currentThread().interrupt();}
                    finally{super.disconnect();done.countDown();}
                }
            };
            else c=boundedRange(bytes,4096,bytes.length);
            requests.add(c);return c;
        });
        words.downloadSurah(1,new Completion());
        await(()->body.blocked.getCount()==0);
        try{
            words.cancel();words.cancel();
            assertTrue(entered.await(2,TimeUnit.SECONDS));
            assertNotSame("Disconnect may block, so Pause must never run it inline",Thread.currentThread(),closer.get());
            assertEquals(1,done.getCount());
            body.close();
            await(()->!words.busy());
            assertEquals(DownloadProgress.Phase.PAUSED,words.snapshot().phase);
            Completion next=new Completion();words.resume(next);await(()->next.complete.get()||next.error.get());
            assertTrue(words.progress(),next.complete.get());
            assertEquals("bytes=4096-",requests.get(1).getRequestProperty("Range"));
        }finally{release.countDown();assertTrue(done.await(2,TimeUnit.SECONDS));}
        assertTrue(store.installedSurah(1));assertEquals(DownloadProgress.Phase.COMPLETE,words.snapshot().phase);
    }

    @Test public void serverCooldownIsBoundedAndPermanentHttpErrorsDoNotSpin()throws Exception{
        FakeConnection busy=new FakeConnection(429,0,new ByteArrayInputStream(new byte[0]));
        busy.headers.put("Retry-After","8");
        assertEquals(8000,AudioTransfer.retryDelay(AudioTransfer.responseFailure(busy,429),1));
        busy.headers.put("Retry-After","9".repeat(80));
        assertEquals(-1,AudioTransfer.retryDelay(AudioTransfer.responseFailure(busy,503),1));
        busy.headers.put("Retry-After","31");
        assertEquals(-1,AudioTransfer.retryDelay(AudioTransfer.responseFailure(busy,429),1));
        assertEquals(-1,AudioTransfer.retryDelay(new SocketTimeoutException(),3));
        assertEquals(-1,AudioTransfer.retryDelay(new java.io.InterruptedIOException("Download paused"),1));
        catalogFixture(store);List<FakeConnection> requests=new CopyOnWriteArrayList<>();
        words=new QuranAudioDownloadManager(store,worker,()->{},url->{
            FakeConnection c=new FakeConnection(404,0,new ByteArrayInputStream(new byte[0]));
            requests.add(c);return c;
        });
        Completion result=new Completion();words.downloadSurah(1,result);
        await(()->result.error.get()||result.complete.get());
        assertEquals(1,requests.size());assertTrue(result.error.get());
        assertTrue(words.snapshot().resumable());assertTrue(words.progress().contains("404"));
    }

    @Test public void pauseInterruptsServerCooldownForWordAudio()throws Exception{
        content=new ContentStore(context);catalogFixture(store);
        List<FakeConnection> requests=new CopyOnWriteArrayList<>();
        QuranAudioDownloadManager.ConnectionFactory factory=url->{
            FakeConnection c=new FakeConnection(503,0,new ByteArrayInputStream(new byte[0]));
            c.headers.put("Retry-After","30");requests.add(c);return c;
        };
        words=new QuranAudioDownloadManager(store,worker,()->{},factory);
        words.downloadSurah(1,new Completion());await(()->words.snapshot().phase==DownloadProgress.Phase.RETRYING);
        words.cancel();worker.submit(()->{}).get(2,TimeUnit.SECONDS);
        assertEquals(DownloadProgress.Phase.PAUSED,words.snapshot().phase);
        assertEquals(1,requests.size());
    }

    static byte[] catalogFixture(QuranAudioStore store)throws Exception{
        byte[] index="1\t1\t0\t131072\n".getBytes(StandardCharsets.US_ASCII);
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        try(DataOutputStream out=new DataOutputStream(bytes)){
            out.write("AARISQW1\n".getBytes(StandardCharsets.US_ASCII));out.writeInt(index.length);out.write(index);
            out.write("OggS".getBytes(StandardCharsets.US_ASCII));out.write(new byte[131068]);
        }
        byte[] result=bytes.toByteArray();File fixture=new File(store.root(),"test-catalog.aqp");Files.write(fixture.toPath(),result);
        Field f=QuranAudioStore.class.getDeclaredField("catalog");f.setAccessible(true);
        @SuppressWarnings("unchecked") Map<Integer,QuranAudioStore.PackMeta> catalog=(Map<Integer,QuranAudioStore.PackMeta>)f.get(store);
        catalog.put(1,new QuranAudioStore.PackMeta(1,1,result.length,ContentStore.hash(fixture),"https://fixture.invalid/001.aqp"));
        assertTrue(fixture.delete());return result;
    }
    static class FakeConnection extends HttpURLConnection {
        final int response;final long length;final InputStream body;
        final Map<String,String> headers=new HashMap<>();
        FakeConnection(int response,long length,InputStream body)throws IOException{super(new URL("https://fixture.invalid/audio"));this.response=response;this.length=length;this.body=body;}
        @Override public int getResponseCode()throws IOException{return response;}
        @Override public long getContentLengthLong(){return length;}
        @Override public String getHeaderField(String name){return headers.get(name);}
        @Override public InputStream getInputStream()throws IOException{return body;}
        @Override public void connect(){}
        @Override public boolean usingProxy(){return false;}
        @Override public void disconnect(){try{body.close();}catch(IOException ignored){}}
    }
    static final class BlockingBytes extends InputStream {
        private final byte[] bytes;private final int firstChunk;private int position;
        final CountDownLatch blocked=new CountDownLatch(1),release=new CountDownLatch(1);
        private volatile boolean closed;
        BlockingBytes(byte[] bytes,int firstChunk){this.bytes=bytes;this.firstChunk=firstChunk;}
        @Override public int read()throws IOException{byte[] one=new byte[1];int n=read(one,0,1);return n<0?-1:one[0]&255;}
        @Override public int read(byte[] output,int offset,int length)throws IOException{
            if(position>=firstChunk){
                blocked.countDown();try{if(!release.await(15,TimeUnit.SECONDS))throw new IOException("Test transfer was not released");}
                catch(InterruptedException interrupted){Thread.currentThread().interrupt();throw new InterruptedIOException();}
            }
            if(closed)throw new IOException("Disconnected");if(position==bytes.length)return -1;
            int n=Math.min(length,Math.min(bytes.length-position,position<firstChunk?firstChunk-position:length));
            System.arraycopy(bytes,position,output,offset,n);position+=n;return n;
        }
        @Override public void close(){closed=true;release.countDown();}
    }
    static final class Completion implements QuranAudioDownloadManager.Listener {
        final AtomicBoolean complete=new AtomicBoolean(),error=new AtomicBoolean();
        @Override public void onComplete(){complete.set(true);}
        @Override public void onError(int surah,String message){error.set(true);}
    }
    interface Condition{boolean ready()throws Exception;}
    static void await(Condition condition)throws Exception{
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(15);
        while(!condition.ready()&&System.nanoTime()<deadline){Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ZERO);Thread.sleep(5);}
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ZERO);assertTrue("Download reached the expected state",condition.ready());
    }
}

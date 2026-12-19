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
    private RecitationDownloads recitations;
    private ContentStore content;
    @Before public void setup()throws Exception{
        context=RuntimeEnvironment.getApplication();store=new QuranAudioStore(context,QuranAudioStore.CANONICAL_ALIGNMENT_HASH);
        worker=Executors.newSingleThreadExecutor();
    }
    @After public void close()throws Exception{
        if(words!=null)words.cancel();if(recitations!=null)recitations.cancelDownload();
        worker.shutdownNow();assertTrue(worker.awaitTermination(5,TimeUnit.SECONDS));
        if(content!=null)content.close();
        try(java.util.stream.Stream<java.nio.file.Path> paths=Files.walk(context.getFilesDir().toPath())){
            for(java.nio.file.Path path:(Iterable<java.nio.file.Path>)paths.sorted(Comparator.reverseOrder())::iterator)Files.deleteIfExists(path);
        }
    }

    @Test public void ratesExcludeSavedBytesAndEstimatesRequireRealTransferTimeAndSize(){
        DownloadProgress.TransferRate meter=new DownloadProgress.TransferRate();
        DownloadProgress saved=new DownloadProgress(DownloadProgress.Phase.DOWNLOADING,"Word",500000,1000000,0,1,"Surah",true,"");
        DownloadProgress current=new DownloadProgress(DownloadProgress.Phase.DOWNLOADING,"Word",600000,1000000,0,1,"Surah",true,"");
        assertEquals(0,meter.sample(saved,0).bytesPerSecond);
        assertEquals(0,meter.sample(current,100_000_000L).bytesPerSecond);
        DownloadProgress measured=meter.sample(current,1_000_000_000L);
        assertEquals(100000,measured.bytesPerSecond);
        assertTrue(measured.detail().contains("100.0 KB/s · ~4s left"));
        assertFalse(measured.phase(DownloadProgress.Phase.PAUSED,"").text().contains("/s"));
        assertFalse(measured.phase(DownloadProgress.Phase.VERIFYING,"").text().contains("left"));
        meter.reset();assertEquals(0,meter.sample(current,2_000_000_000L).bytesPerSecond);
        assertEquals(0,meter.sample(saved,3_000_000_000L).bytesPerSecond);
        DownloadProgress unknown=new DownloadProgress(DownloadProgress.Phase.DOWNLOADING,"Reciter",700000,-1,1,20,"ayahs",false,"");
        String label=meter.sample(unknown,4_000_000_000L).detail();
        assertTrue(label.contains("200.0 KB/s"));assertFalse(label.contains("~"));
    }

    @Test public void receivingEveryByteDoesNotClaimVerifiedCompletion(){
        DownloadProgress receiving=new DownloadProgress(DownloadProgress.Phase.DOWNLOADING,"Word audio",1000,1000,0,1,"Surah",true,"");
        assertEquals(99,receiving.percent());assertEquals(99,receiving.phase(DownloadProgress.Phase.VERIFYING,"").percent());
        assertEquals(100,receiving.phase(DownloadProgress.Phase.COMPLETE,"").percent());
        DownloadProgress unknown=new DownloadProgress(DownloadProgress.Phase.DOWNLOADING,"Word audio",1000,-1,0,1,"Surah",true,"");
        assertEquals(-1,unknown.percent());assertTrue(unknown.detail().contains("1.0 KB downloaded"));
        DownloadProgress batch=new DownloadProgress(DownloadProgress.Phase.DOWNLOADING,"Reciter",500,1000,2,10,"ayahs",false,"");
        assertEquals(25,batch.percent());assertTrue(batch.detail().contains("Current ayah"));assertTrue(batch.detail().contains("2/10 ayahs saved"));
        assertEquals("",DownloadProgress.IDLE.text());
        for(int percent=0;percent<100;percent++){
            assertEquals(percent,new DownloadProgress(DownloadProgress.Phase.DOWNLOADING,"Words",percent,100,0,1,"Surah",true,"").percent());
            assertEquals(percent,new DownloadProgress(DownloadProgress.Phase.DOWNLOADING,"Reciter",0,-1,percent,100,"ayahs",false,"").percent());
            assertEquals(percent,new DownloadProgress(DownloadProgress.Phase.DOWNLOADING,"Reciter",percent,100,0,1,"ayahs",false,"").percent());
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

    @Test public void substitutedUrduRecordingIsNeverInstalledAsArabicOrUrdu()throws Exception{
        byte[] wrong=new byte[553423]; // same length as this release's 1.m4a
        recitations=new RecitationDownloads(context,url->{
            assertEquals("https://github.com/sundamunda299-rok/quran-app-advance/releases/download/quran-urdu-2-20220903-v1/1.m4a",url.toString());
            return new FakeConnection(200,wrong.length,new ByteArrayInputStream(wrong));
        });
        try{recitations.obtainUrdu(1);fail("Substituted recording accepted");}
        catch(IOException expected){assertTrue(expected.getMessage().contains("integrity"));}
        assertFalse(recitations.ready("ur.translation",1,7));
        assertFalse(recitations.ready("ar.alafasy",1,7));
        assertFalse(recitations.ready("both:ar.alafasy",1,7));
        assertFalse(recitations.markedComplete("ur.translation",1,7));
    }

    @Test public void interruptedUrduResumesWithPinnedLengthAndSharesOneCacheAcrossVoices()throws Exception{
        String filename=System.getProperty("aaris.urduFatiha","");
        org.junit.Assume.assumeTrue("Supply aaris.urduFatiha for the integration run",!filename.isEmpty());
        byte[] source=Files.readAllBytes(new File(filename).toPath());
        List<FakeConnection> requests=new ArrayList<>();
        recitations=new RecitationDownloads(context,url->{
            int partial=65536;
            FakeConnection c;
            if(requests.isEmpty()){
                c=new FakeConnection(200,source.length,new ByteArrayInputStream(source,0,partial));
                c.headers.put("ETag","\"stable\"");
            }else c=boundedRange(source,partial,source.length);
            requests.add(c);return c;
        });
        try{recitations.obtainUrdu(1);fail("Short file was accepted");}catch(IOException expected){}
        assertFalse(recitations.ready("ur.translation",1,7));
        UrduAudio.Track saved=recitations.obtainUrdu(1);
        assertEquals("bytes=65536-",requests.get(1).getRequestProperty("Range"));
        assertEquals("\"stable\"",requests.get(1).getRequestProperty("If-Range"));
        assertEquals(saved.hash,ContentStore.hash(saved.file));
        assertTrue(recitations.ready("ur.translation",1,7));
        assertFalse(recitations.ready("both:ar.husary",1,7));
        RecitationDownloads offline=new RecitationDownloads(context,url->{throw new AssertionError("Unexpected request");});
        assertEquals(saved.file,offline.obtainUrdu(1).file);
        assertEquals(2,requests.size());
        assertTrue(offline.reserveDownload("both:ar.minshawi",1,114));
        assertEquals("both:ar.minshawi",offline.lastRequest().reciter);
        offline.releaseDownloadReservation();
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

    @Test public void cappedReciterRangesKeepTheValidatorAndResumeAtTheNextByte()throws Exception{
        byte[] bytes=reciterFixture(context,1,1);
        File partial=saveReciterPrefix(1,bytes,8192);
        List<FakeConnection> requests=new ArrayList<>();
        recitations=new RecitationDownloads(context,archive(bytes),url->{
            FakeConnection part=ayahRange(bytes,(int)partial.length(),4096);
            requests.add(part);return part;
        });
        File installed=recitations.obtain("ar.alafasy",new Ayah(1,1,"fixture","fixture",0));
        assertEquals(6,requests.size());
        for(int i=0;i<requests.size();i++){
            assertEquals(requestRange(bytes,8192+i*4096),requests.get(i).getRequestProperty("Range"));
            assertEquals("\"stable\"",requests.get(i).getRequestProperty("If-Range"));
        }
        assertArrayEquals(bytes,Files.readAllBytes(installed.toPath()));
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

    @Test public void chunkedReciterResumeRejectsTheWrongIntervalWithoutLosingItsPrefix()throws Exception{
        byte[] bytes=reciterFixture(context,1,1);int prefix=8192;
        File partial=saveReciterPrefix(1,bytes,prefix);AtomicBoolean valid=new AtomicBoolean();
        List<FakeConnection> requests=new CopyOnWriteArrayList<>();
        recitations=new RecitationDownloads(context,archive(bytes),url->{
            FakeConnection c=new FakeConnection(206,-1,new ByteArrayInputStream(Arrays.copyOfRange(bytes,prefix,bytes.length)));
            c.headers.put("Content-Range",contentRange(bytes,prefix,valid.get()?bytes.length:prefix+512));
            c.headers.put("ETag","\"stable\"");requests.add(c);return c;
        });
        Ayah ayah=new Ayah(1,1,"fixture","fixture",0);
        try{recitations.obtain("ar.alafasy",ayah);fail("Overlong chunked interval must be rejected");}catch(IOException expected){}
        assertArrayEquals(Arrays.copyOf(bytes,prefix),Files.readAllBytes(partial.toPath()));
        assertFalse(new File(partial.getParentFile(),"1.mp3").exists());
        valid.set(true);File installed=recitations.obtain("ar.alafasy",ayah);
        assertEquals(requestRange(bytes,prefix),requests.get(1).getRequestProperty("Range"));
        assertArrayEquals(bytes,Files.readAllBytes(installed.toPath()));
    }

    @Test public void aLateExtraChunkCannotBypassReciterValidationOnTheNextObtain()throws Exception{
        byte[] bytes=reciterFixture(context,1,1);int prefix=bytes.length-1024;
        File partial=saveReciterPrefix(1,bytes,prefix);List<FakeConnection> requests=new CopyOnWriteArrayList<>();
        recitations=new RecitationDownloads(context,archive(bytes),url->{
            InputStream body=new SequenceInputStream(new ByteArrayInputStream(Arrays.copyOfRange(bytes,prefix,bytes.length)),new ByteArrayInputStream(new byte[]{1}));
            FakeConnection c=new FakeConnection(206,-1,body);c.headers.put("Content-Range",contentRange(bytes,prefix,bytes.length));
            c.headers.put("ETag","\"stable\"");requests.add(c);return c;
        });
        Ayah ayah=new Ayah(1,1,"fixture","fixture",0);
        for(int i=0;i<2;i++){
            try{recitations.obtain("ar.alafasy",ayah);fail("Extra bytes must not create a reusable full-size partial");}catch(IOException expected){}
            assertArrayEquals(Arrays.copyOf(bytes,prefix),Files.readAllBytes(partial.toPath()));
        }
        assertEquals(2,requests.size());assertFalse(new File(partial.getParentFile(),"1.mp3").exists());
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

    @Test public void validShortReciterRangesContinueWithTheSameRepresentationValidator()throws Exception{
        byte[] bytes=reciterFixture(context,1,1);int prefix=4096,segment=4096;
        File partial=saveReciterPrefix(1,bytes,prefix);List<FakeConnection> requests=new ArrayList<>();
        recitations=new RecitationDownloads(context,archive(bytes),url->{
            int start=(int)partial.length(),end=Math.min(bytes.length,start+segment);
            assertTrue(end>start);
            FakeConnection connection=new FakeConnection(206,requests.size()%2==0?-1:end-start,
                    new ByteArrayInputStream(Arrays.copyOfRange(bytes,start,end)));
            connection.headers.put("Content-Range",contentRange(bytes,start,end));
            connection.headers.put("ETag","\"stable\"");requests.add(connection);return connection;
        });
        File installed=recitations.obtain("ar.alafasy",new Ayah(1,1,"fixture","fixture",0));
        assertEquals((bytes.length-prefix)/segment,requests.size());
        for(int i=0;i<requests.size();i++){
            assertEquals(requestRange(bytes,prefix+i*segment),requests.get(i).getRequestProperty("Range"));
            assertEquals("\"stable\"",requests.get(i).getRequestProperty("If-Range"));
        }
        assertArrayEquals(bytes,Files.readAllBytes(installed.toPath()));
        assertEquals(ContentStore.hash(installed),Files.readString(new File(installed.getParentFile(),"1.sha256").toPath()));
        assertFalse(partial.exists());assertFalse(new File(partial.getParentFile(),"1.download.resume").exists());
    }

    @Test public void aConcurrentMissingInventoryReadCannotInvalidateTheNewCompletionMarker()throws Exception{
        content=new ContentStore(context);recitations=new RecitationDownloads(context,url->{throw new AssertionError("Cached fixture must not use the network");});
        File directory=new File(context.getFilesDir(),"recitations-v2-coordinate/ar.alafasy/1");assertTrue(directory.mkdirs());
        for(int a=1;a<=7;a++){
            File audio=new File(directory,a+".mp3");Files.write(audio.toPath(),new byte[1024]);
            Files.writeString(new File(directory,a+".sha256").toPath(),ContentStore.hash(audio),StandardCharsets.UTF_8);
        }
        HeldMissingSet missing=new HeldMissingSet();Field field=RecitationDownloads.class.getDeclaredField("missingCompletions");field.setAccessible(true);field.set(recitations,missing);
        ExecutorService status=Executors.newFixedThreadPool(2);CountDownLatch publishing=new CountDownLatch(1);
        try{
            Future<Boolean> oldRead=status.submit(()->{missing.reader=Thread.currentThread();try{return recitations.markedComplete("ar.alafasy",1,7);}finally{missing.readerFinished.countDown();}});
            assertTrue(missing.observedMissing.await(5,TimeUnit.SECONDS));
            assertEquals("Rendering never waits for the worker publication lock",-1,(int)status.submit(()->recitations.markedCompleteState("ar.alafasy",1,7)).get(1,TimeUnit.SECONDS));
            assertTrue(recitations.reserveDownload("ar.alafasy",1,1));
            Future<?> download=worker.submit(()->{recitations.runReservedDownload(content,"ar.alafasy",1,1,()->{
                if(recitations.snapshot().phase==DownloadProgress.Phase.VERIFYING)publishing.countDown();
            });return null;});
            assertTrue(publishing.await(5,TimeUnit.SECONDS));
            // With the old implementation the writer removes the cache entry while the reader
            // is held, then this hook lets that stale missing result reappear before rename.
            // A serialized publisher waits for the reader instead, so release it explicitly.
            if(!missing.invalidated.await(2,TimeUnit.SECONDS))missing.resumeReader.countDown();
            assertFalse(oldRead.get(5,TimeUnit.SECONDS));download.get(10,TimeUnit.SECONDS);
            assertEquals(DownloadProgress.Phase.COMPLETE,recitations.snapshot().phase);
            assertTrue(new File(directory,"complete.json").isFile());
            assertEquals(1,recitations.markedCompleteState("ar.alafasy",1,7));assertTrue(recitations.ready("ar.alafasy",1,7));
        }finally{missing.resumeReader.countDown();missing.readerFinished.countDown();status.shutdownNow();assertTrue(status.awaitTermination(5,TimeUnit.SECONDS));}
    }

    private File saveReciterPrefix(int surah,byte[] bytes,int prefix)throws IOException{
        File directory=new File(context.getFilesDir(),"recitations-v2-coordinate/ar.alafasy/"+surah);if(!directory.isDirectory()&&!directory.mkdirs())throw new IOException("Test folder unavailable");
        File partial=new File(directory,"1.download");Files.write(partial.toPath(),Arrays.copyOf(bytes,prefix));
        try(DataOutputStream out=new DataOutputStream(new FileOutputStream(new File(directory,"1.download.resume")))){out.writeUTF("\"stable\"");out.writeLong(bytes.length);}
        return partial;
    }

    private static final class HeldMissingSet extends AbstractSet<String> {
        private final Set<String> values=ConcurrentHashMap.newKeySet();
        final CountDownLatch observedMissing=new CountDownLatch(1),resumeReader=new CountDownLatch(1),invalidated=new CountDownLatch(1),readerFinished=new CountDownLatch(1);
        volatile Thread reader;
        @Override public Iterator<String> iterator(){return values.iterator();}
        @Override public int size(){return values.size();}
        @Override public boolean contains(Object key){return values.contains(key);}
        @Override public boolean add(String key){if(Thread.currentThread()==reader){observedMissing.countDown();awaitLatch(resumeReader);}return values.add(key);}
        @Override public boolean remove(Object key){
            boolean removed=values.remove(key);
            if(reader!=null&&Thread.currentThread()!=reader){invalidated.countDown();resumeReader.countDown();awaitLatch(readerFinished);}
            return removed;
        }
        private static void awaitLatch(CountDownLatch latch){try{if(!latch.await(10,TimeUnit.SECONDS))throw new AssertionError("Test worker did not reach its release");}catch(InterruptedException interrupted){Thread.currentThread().interrupt();throw new AssertionError(interrupted);}}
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
        recitations=new RecitationDownloads(context);assertTrue(recitations.reserveDownload("ar.husary",1,1));
        recitations.releaseDownloadReservation();assertFalse(recitations.busy);assertTrue(recitations.snapshot().resumable());
        assertEquals("ar.husary",recitations.lastRequest().reciter);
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
        assertEquals(8000,AudioTransfer.retryDelay(AudioTransfer.responseFailure(busy,429),1,false));
        busy.headers.put("Retry-After","9".repeat(80));
        assertEquals(-1,AudioTransfer.retryDelay(AudioTransfer.responseFailure(busy,503),1,true));
        busy.headers.put("Retry-After","31");
        assertEquals(-1,AudioTransfer.retryDelay(AudioTransfer.responseFailure(busy,429),1,false));
        assertEquals(-1,AudioTransfer.retryDelay(new SocketTimeoutException(),3,false));
        assertEquals(-1,AudioTransfer.retryDelay(new IOException("Invalid audio"),1,false));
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

    @Test public void pauseInterruptsServerCooldownForBothDownloadTypes()throws Exception{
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
        recitations=new RecitationDownloads(context,factory::open);
        assertTrue(recitations.reserveDownload("ar.alafasy",1,1));
        Future<?> task=worker.submit(()->{
            try{recitations.runReservedDownload(content,"ar.alafasy",1,1,()->{});}
            catch(InterruptedIOException expected){return null;}
            throw new AssertionError("A paused server wait cannot complete a transfer");
        });
        await(()->recitations.snapshot().phase==DownloadProgress.Phase.RETRYING);
        recitations.cancelDownload();task.get(2,TimeUnit.SECONDS);
        assertEquals(DownloadProgress.Phase.PAUSED,recitations.snapshot().phase);
        assertEquals(2,requests.size());
    }

    @Test public void reciterTimeoutAutomaticallyResumesOnlyTheValidatedPrefix()throws Exception{
        content=new ContentStore(context);byte[] bytes=reciterFixture(context,1,7);
        List<FakeConnection> requests=new CopyOnWriteArrayList<>();
        AtomicReference<DownloadProgress> retry=new AtomicReference<>();
        recitations=new RecitationDownloads(context,archive(bytes),url->{
            FakeConnection next;
            if(requests.isEmpty()){
                InputStream timed=new InputStream(){
                    boolean sent;
                    @Override public int read()throws IOException{throw new SocketTimeoutException();}
                    @Override public int read(byte[] data,int start,int length)throws IOException{
                        if(sent)throw new SocketTimeoutException("Timed out after a partial response");
                        sent=true;System.arraycopy(bytes,0,data,start,4096);return 4096;
                    }
                };
                next=ayahResponse(bytes,timed);next.headers.put("ETag","\"stable\"");
            }else if(requests.size()==1)next=ayahRange(bytes,4096,bytes.length);
            else next=ayahResponse(bytes,new ByteArrayInputStream(bytes));
            requests.add(next);return next;
        });
        assertTrue(recitations.reserveDownload("ar.alafasy",1,1));
        worker.submit(()->{
            recitations.runReservedDownload(content,"ar.alafasy",1,1,()->{
                DownloadProgress state=recitations.snapshot();
                if(state.phase==DownloadProgress.Phase.RETRYING)retry.set(state);
            });return null;
        }).get(15,TimeUnit.SECONDS);
        assertNotNull(retry.get());assertEquals(4096,retry.get().bytesDone);
        assertEquals(0,retry.get().bytesPerSecond);
        assertEquals(8,requests.size());assertEquals(requestRange(bytes,4096),requests.get(1).getRequestProperty("Range"));
        assertEquals("\"stable\"",requests.get(1).getRequestProperty("If-Range"));
        assertEquals(DownloadProgress.Phase.COMPLETE,recitations.snapshot().phase);
        assertTrue(recitations.ready("ar.alafasy",1,7));
        assertArrayEquals(bytes,Files.readAllBytes(new File(context.getFilesDir(),
                "recitations-v2-coordinate/ar.alafasy/1/1.mp3").toPath()));
    }

    @Test public void reciterResumeInstallsOnlyTheCompleteObjectAndMarksTheWholeSurah()throws Exception{
        content=new ContentStore(context);byte[] bytes=reciterFixture(context,1,7);
        BlockingBytes body=new BlockingBytes(bytes,8192);List<FakeConnection> requests=new CopyOnWriteArrayList<>();
        File directory=new File(context.getFilesDir(),"recitations-v2-coordinate/ar.alafasy/1");
        recitations=new RecitationDownloads(context,archive(bytes),url->{
            FakeConnection c;
            if(requests.isEmpty())c=ayahResponse(bytes,body);
            else if(requests.size()==1){
                int saved=(int)new File(directory,"1.download").length();
                c=new FakeConnection(206,bytes.length-saved,new ByteArrayInputStream(Arrays.copyOfRange(bytes,saved,bytes.length)));
                c.headers.put("Content-Range",contentRange(bytes,saved,bytes.length));
            }else c=ayahResponse(bytes,new ByteArrayInputStream(bytes));
            c.headers.put("ETag","\"stable-recording\"");requests.add(c);return c;
        });
        assertTrue(recitations.reserveDownload("ar.alafasy",1,1));
        Future<?> first=worker.submit(()->{try{recitations.runReservedDownload(content,"ar.alafasy",1,1,()->{});}catch(Exception expected){}});
        await(()->recitations.snapshot().bytesDone>0&&body.blocked.getCount()==0);
        recitations.cancelDownload();first.get(5,TimeUnit.SECONDS);
        assertEquals(8192,new File(directory,"1.download").length());assertFalse(new File(directory,"complete.json").exists());
        assertTrue(recitations.reserveDownload("ar.alafasy",1,1));
        worker.submit(()->{recitations.runReservedDownload(content,"ar.alafasy",1,1,()->{});return null;}).get(15,TimeUnit.SECONDS);
        assertEquals(requestRange(bytes,8192),requests.get(1).getRequestProperty("Range"));
        assertEquals("\"stable-recording\"",requests.get(1).getRequestProperty("If-Range"));
        assertEquals(8,requests.size());assertEquals(DownloadProgress.Phase.COMPLETE,recitations.snapshot().phase);
        assertEquals(100,recitations.snapshot().percent());assertEquals(7,recitations.snapshot().itemsDone);
        for(int a=1;a<=7;a++){
            File audio=new File(directory,a+".mp3");assertArrayEquals(bytes,Files.readAllBytes(audio.toPath()));
            assertEquals(ContentStore.hash(audio),Files.readString(new File(directory,a+".sha256").toPath()));
            assertFalse(new File(directory,a+".download").exists());assertFalse(new File(directory,a+".download.resume").exists());
        }
        assertTrue(new File(directory,"complete.json").isFile());assertTrue(recitations.ready("ar.alafasy",1,7));
        assertEquals(1,recitations.markedCompleteState("ar.alafasy",1,7));
    }

    @Test public void reciterDownloadReportsBytesBeforeAnAyahFinishesAndPreservesPause()throws Exception{
        content=new ContentStore(context);byte[] bytes=new byte[100_000];BlockingBytes body=new BlockingBytes(bytes,8192);
        recitations=new RecitationDownloads(context,archive(bytes),url->{FakeConnection c=ayahResponse(bytes,body);c.headers.put("ETag","\"stable\"");return c;});
        assertTrue(recitations.reserveDownload("ar.alafasy",1,1));
        Future<?> downloading=worker.submit(()->{try{recitations.runReservedDownload(content,"ar.alafasy",1,1,()->{});}catch(Exception expected){}});
        await(()->recitations.snapshot().bytesDone>0&&body.blocked.getCount()==0);
        assertEquals(0,recitations.snapshot().itemsDone);assertEquals(7,recitations.snapshot().itemsTotal);
        assertEquals(1,recitations.activeSurah());
        assertEquals(8192,recitations.snapshot().bytesDone);assertTrue(recitations.progress.contains("Current ayah"));
        recitations.cancelDownload();downloading.get(5,TimeUnit.SECONDS);
        assertFalse(recitations.busy);assertEquals(DownloadProgress.Phase.PAUSED,recitations.snapshot().phase);
        assertEquals(0,recitations.activeSurah());
        File partial=new File(context.getFilesDir(),"recitations-v2-coordinate/ar.alafasy/1/1.download");
        assertEquals(8192,partial.length());assertTrue(new File(partial.getParentFile(),"1.download.resume").isFile());
    }

    @Test public void pausingABatchWaitingForPlaybackDoesNotWaitForOrDisconnectThatPlayback()throws Exception{
        content=new ContentStore(context);byte[] bytes=reciterFixture(context,1,1);
        BlockingBytes body=new BlockingBytes(bytes,8192);
        List<FakeConnection> requests=new CopyOnWriteArrayList<>();
        recitations=new RecitationDownloads(context,archive(bytes),url->{
            FakeConnection connection=ayahResponse(bytes,body);
            connection.headers.put("ETag","\"stable\"");requests.add(connection);return connection;
        });
        Future<File> playback=worker.submit(()->recitations.obtain("ar.alafasy",new Ayah(1,1,"fixture","fixture",0)));
        ExecutorService batchWorker=Executors.newSingleThreadExecutor();
        AtomicReference<Thread> waiting=new AtomicReference<>();
        CountDownLatch batchExited=new CountDownLatch(1);
        try{
            assertTrue(body.blocked.await(5,TimeUnit.SECONDS));
            assertTrue(recitations.reserveDownload("ar.alafasy",1,1));
            Future<?> batch=batchWorker.submit(()->{
                waiting.set(Thread.currentThread());
                try{recitations.runReservedDownload(content,"ar.alafasy",1,1,()->{});fail("A paused waiter must abort its request");}
                catch(InterruptedIOException expected){}
                catch(Exception unexpected){throw new AssertionError(unexpected);}
                finally{batchExited.countDown();}
            });
            await(()->waitingInObtain(waiting.get()));
            recitations.cancelDownload();
            assertTrue("Pause must release a waiting batch without waiting for another request's network timeout",batchExited.await(2,TimeUnit.SECONDS));
            batch.get(1,TimeUnit.SECONDS);
            assertFalse(recitations.busy);assertEquals(DownloadProgress.Phase.PAUSED,recitations.snapshot().phase);
            assertFalse("The playback owner keeps its connection",body.closed);
            assertFalse("Playback is still waiting for its independent response",playback.isDone());
            assertEquals("A waiting batch never starts a duplicate HTTP request",1,requests.size());
            body.release.countDown();
            File installed=playback.get(5,TimeUnit.SECONDS);
            assertArrayEquals(bytes,Files.readAllBytes(installed.toPath()));
            assertEquals(ContentStore.hash(installed),Files.readString(new File(installed.getParentFile(),"1.sha256").toPath()));
        }finally{
            body.release.countDown();batchWorker.shutdownNow();
            assertTrue(batchWorker.awaitTermination(5,TimeUnit.SECONDS));
            playback.get(5,TimeUnit.SECONDS);
        }
    }

    @Test public void cancelledPlaybackWaitingForABatchReleasesItsSingleWorkerImmediately()throws Exception{
        content=new ContentStore(context);byte[] bytes=reciterFixture(context,1,7);
        BlockingBytes body=new BlockingBytes(bytes,8192);
        List<FakeConnection> requests=new CopyOnWriteArrayList<>();
        recitations=new RecitationDownloads(context,archive(bytes),url->{
            FakeConnection connection=ayahResponse(bytes,body);
            connection.headers.put("ETag","\"stable\"");requests.add(connection);return connection;
        });
        assertTrue(recitations.reserveDownload("ar.alafasy",1,1));
        Future<?> batch=worker.submit(()->{try{recitations.runReservedDownload(content,"ar.alafasy",1,1,()->{});}catch(IOException expected){}catch(Exception unexpected){throw new AssertionError(unexpected);}});
        ExecutorService playbackWorker=Executors.newSingleThreadExecutor();
        AtomicReference<Thread> waiting=new AtomicReference<>();
        AtomicBoolean interrupted=new AtomicBoolean();CountDownLatch playbackExited=new CountDownLatch(1);
        try{
            assertTrue(body.blocked.await(5,TimeUnit.SECONDS));
            Future<?> playback=playbackWorker.submit(()->{
                waiting.set(Thread.currentThread());
                try{recitations.obtain("ar.alafasy",new Ayah(1,1,"fixture","fixture",0));fail("A cancelled playback must not obtain the file");}
                catch(InterruptedIOException expected){interrupted.set(Thread.currentThread().isInterrupted());}
                catch(Exception unexpected){throw new AssertionError(unexpected);}
                finally{playbackExited.countDown();}
            });
            await(()->waitingInObtain(waiting.get()));
            recitations.cancelPlaybackFetch();playback.cancel(true);
            assertTrue("A cancelled playback must free the single recitation worker for the next command",playbackExited.await(2,TimeUnit.SECONDS));
            assertTrue("Interrupt intent must survive interrupted lock acquisition",interrupted.get());
            assertEquals("A fresh playback task is not stranded behind the download",Boolean.TRUE,playbackWorker.submit(()->Boolean.TRUE).get(1,TimeUnit.SECONDS));
            assertTrue(recitations.busy);assertEquals(DownloadProgress.Phase.DOWNLOADING,recitations.snapshot().phase);
            assertFalse("Cancelling the waiting player cannot pause the independent batch",body.closed);
            assertEquals(1,requests.size());
        }finally{
            recitations.cancelDownload();body.release.countDown();playbackWorker.shutdownNow();
            assertTrue(playbackWorker.awaitTermination(5,TimeUnit.SECONDS));batch.get(5,TimeUnit.SECONDS);
        }
    }

    private static boolean waitingInObtain(Thread thread){
        if(thread==null)return false;
        Thread.State state=thread.getState();
        if(state!=Thread.State.BLOCKED&&state!=Thread.State.WAITING&&state!=Thread.State.TIMED_WAITING)return false;
        for(StackTraceElement frame:thread.getStackTrace())
            if(frame.getClassName().equals(RecitationDownloads.class.getName())&&frame.getMethodName().equals("obtain"))return true;
        return false;
    }

    @Test public void interruptedAyahWithoutAValidatorDoesNotClaimResumableBytes()throws Exception{
        content=new ContentStore(context);
        recitations=new RecitationDownloads(context,archive(new byte[4000]),url->ayahResponse(new byte[4000],new ByteArrayInputStream(new byte[2048])));
        assertTrue(recitations.reserveDownload("ar.alafasy",1,1));
        try{recitations.runReservedDownload(content,"ar.alafasy",1,1,()->{});fail("Short body expected");}catch(IOException expected){}
        assertEquals(DownloadProgress.Phase.FAILED,recitations.snapshot().phase);
        assertEquals(0,recitations.snapshot().bytesDone);
    }

    @Test public void socketTimeoutIsAFailedDownloadRatherThanAUserPause()throws Exception{
        content=new ContentStore(context);
        recitations=new RecitationDownloads(context,url->new FakeConnection(200,1000,new ByteArrayInputStream(new byte[0])){
            @Override public int getResponseCode()throws IOException{throw new SocketTimeoutException("Read timed out");}
        });
        assertTrue(recitations.reserveDownload("ar.alafasy",1,1));
        try{recitations.runReservedDownload(content,"ar.alafasy",1,1,()->{});fail("Timeout expected");}catch(SocketTimeoutException expected){}
        assertFalse(recitations.busy);assertEquals(DownloadProgress.Phase.FAILED,recitations.snapshot().phase);
        assertTrue(recitations.progress.contains("Read timed out"));
    }

    @Test public void replacementResponseCannotBindOldPartialBytesToANewValidator()throws Exception{
        File directory=new File(context.getFilesDir(),"recitations-v2-coordinate/ar.alafasy/1");assertTrue(directory.mkdirs());
        File partial=new File(directory,"1.download");Files.write(partial.toPath(),new byte[1024]);
        try(DataOutputStream state=new DataOutputStream(new FileOutputStream(new File(directory,"1.download.resume")))){state.writeUTF("\"old\"");state.writeLong(4096);}
        List<FakeConnection> requests=new ArrayList<>();
        recitations=new RecitationDownloads(context,archive(new byte[4096]),url->{
            FakeConnection c=new FakeConnection(200,4096,new ByteArrayInputStream(new byte[0])){
                @Override public InputStream getInputStream()throws IOException{throw new IOException("Body unavailable after headers");}
            };
            c.headers.put("ETag","\"replacement\"");requests.add(c);return c;
        });
        Ayah ayah=new Ayah(1,1,"fixture","fixture",0);
        for(int i=0;i<2;i++)try{recitations.obtain("ar.alafasy",ayah);fail("Injected stream failure expected");}catch(IOException expected){}
        assertEquals(requestRange(new byte[4096],1024),requests.get(0).getRequestProperty("Range"));
        assertEquals(requestRange(new byte[4096],0),requests.get(1).getRequestProperty("Range"));
        assertNull(requests.get(1).getRequestProperty("If-Range"));
        assertFalse(partial.exists());
    }

    @Test public void unverifiedPartialResponseRestartsWithoutMixingRecordings()throws Exception{
        byte[] old=reciterFixture(context,1,1),replacement=old.clone();
        Arrays.fill(replacement,0,4096,(byte)42);
        saveReciterPrefix(1,old,4096);
        List<FakeConnection> requests=new ArrayList<>();
        recitations=new RecitationDownloads(context,archive(replacement),url->{
            FakeConnection c;
            if(requests.isEmpty()){
                c=ayahRange(replacement,4096,replacement.length);
                c.headers.remove("ETag");
            }else c=ayahResponse(replacement,new ByteArrayInputStream(replacement));
            requests.add(c);return c;
        });
        File installed=recitations.obtain("ar.alafasy",new Ayah(1,1,"fixture","fixture",0));
        assertEquals(2,requests.size());
        assertEquals(requestRange(replacement,4096),requests.get(0).getRequestProperty("Range"));
        assertEquals(requestRange(replacement,0),requests.get(1).getRequestProperty("Range"));
        assertNull(requests.get(1).getRequestProperty("If-Range"));
        assertArrayEquals(replacement,Files.readAllBytes(installed.toPath()));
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
    private static final int OFFSET=38;
    static AyahArchive archive(byte[] bytes)throws Exception{
        byte[] digest=java.security.MessageDigest.getInstance("SHA-256").digest(bytes);
        java.nio.ByteBuffer records=java.nio.ByteBuffer.allocate(6236*44);
        for(int n=0;n<7;n++)
            records.putInt(OFFSET).putInt(bytes.length).putInt(bytes.length+114).put(digest);
        return new AyahArchive(name->new ByteArrayInputStream(records.array()));
    }
    private static String requestRange(byte[] bytes,int saved){
        return "bytes="+(OFFSET+saved)+"-"+(OFFSET+bytes.length-1);
    }
    private static String contentRange(byte[] bytes,int first,int end){
        return "bytes "+(OFFSET+first)+"-"+(OFFSET+end-1)+"/"+(bytes.length+114);
    }
    static FakeConnection ayahResponse(byte[] bytes,InputStream body)throws IOException{
        FakeConnection response=new FakeConnection(206,bytes.length,body);
        response.headers.put("Content-Range",contentRange(bytes,0,bytes.length));
        return response;
    }
    static FakeConnection ayahRange(byte[] bytes,int start,int limit)throws IOException{
        FakeConnection response=boundedRange(bytes,start,limit);
        response.headers.put("Content-Range",contentRange(bytes,start,Math.min(bytes.length,start+limit)));
        return response;
    }

    @Test public void oneSurahResponseSplitsAtExactMp3BoundariesAndSkipsACachedVerse()throws Exception{
        content=new ContentStore(context);
        int size=reciterFixture(context,1,7).length;
        int stride=size+38;
        byte[] zip=new byte[7*stride+7*54+22];
        java.nio.ByteBuffer records=java.nio.ByteBuffer.allocate(6236*44);
        for(int i=0;i<7;i++){
            int start=i*stride+38;
            byte[] clip=new byte[size];new Random(180+i).nextBytes(clip);
            System.arraycopy(clip,0,zip,start,size);
            records.putInt(start).putInt(size).putInt(zip.length)
                    .put(java.security.MessageDigest.getInstance("SHA-256").digest(clip));
        }
        AyahArchive catalog=new AyahArchive(name->new ByteArrayInputStream(records.array()));
        List<String> requested=new ArrayList<>();
        recitations=new RecitationDownloads(context,catalog,url->new FakeConnection(206,-1,null){
            int first,last;
            @Override public int getResponseCode(){
                String header=getRequestProperty("Range");requested.add(header);
                String[] bounds=header.substring(6).split("-");
                first=Integer.parseInt(bounds[0]);last=Integer.parseInt(bounds[1]);
                headers.put("Content-Range","bytes "+first+"-"+last+"/"+zip.length);
                headers.put("ETag","\"archive\"");
                return 206;
            }
            @Override public InputStream getInputStream(){return new ByteArrayInputStream(zip,first,last-first+1);}
            @Override public void disconnect(){}
        });
        recitations.obtain("ar.alafasy",content.ayah("Q:1:3"));
        assertEquals("bytes="+(2*stride+38)+"-"+(3*stride-1),requested.get(0));
        assertTrue(recitations.reserveDownload("ar.alafasy",1,1));
        recitations.runReservedDownload(content,"ar.alafasy",1,1,()->{});
        assertEquals(3,requested.size());
        assertEquals("bytes=38-"+(2*stride-1),requested.get(1));
        assertEquals("bytes="+(3*stride+38)+"-"+(7*stride-1),requested.get(2));
        assertTrue(recitations.ready("ar.alafasy",1,7));
        for(int i=0;i<7;i++){
            File saved=recitations.obtain("ar.alafasy",content.ayah("Q:1:"+(i+1)));
            assertArrayEquals(Arrays.copyOfRange(zip,i*stride+38,(i+1)*stride),Files.readAllBytes(saved.toPath()));
        }
        assertEquals(3,requested.size());
    }

    @Test public void mirrorIntegrityFailureFallsBackOnceThenUsesVerifiedCache()throws Exception{
        byte[] original=reciterFixture(context,1,2),corrupt=original.clone();
        corrupt[33]^=1;
        List<String> urls=new ArrayList<>();
        AudioMirror mirror=new AudioMirror("https://audio.example.org/");
        recitations=new RecitationDownloads(context,archive(original),url->{
            urls.add(url.toString());
            return ayahResponse(original,new ByteArrayInputStream(urls.size()==1?corrupt:original));
        },mirror);
        Ayah first=new Ayah(1,1,"","",0);
        File cached=recitations.obtain("ar.alafasy",first);
        assertArrayEquals(original,Files.readAllBytes(cached.toPath()));
        assertEquals(cached,recitations.obtain("ar.alafasy",first));
        recitations.obtain("ar.alafasy",new Ayah(1,2,"","",1));
        String key="quran-ayah-128-ar-alafasy-v1/001.zip";
        assertEquals(Arrays.asList("https://audio.example.org/"+key,AyahArchive.BASE+key,AyahArchive.BASE+key),urls);
    }

    @Test public void mirrorTimeoutFallsBackButCancellationDoesNot()throws Exception{
        String source=AyahArchive.url("ar.husary",114);
        List<String> urls=new ArrayList<>();
        AudioMirror mirror=new AudioMirror("https://audio.example.org/");
        try{
            mirror.fetch(source,url->{urls.add(url);throw new InterruptedIOException("Download paused");});
            fail("Paused request retried");
        }catch(InterruptedIOException expected){assertEquals(1,urls.size());}
        assertEquals(source,mirror.fetch(source,url->{
            urls.add(url);
            if(!url.equals(source))throw new SocketTimeoutException();
            return url;
        }));
        assertEquals(3,urls.size());
        assertEquals(urls.get(0),urls.get(1));
        assertEquals(source,urls.get(2));
        try{new AudioMirror("http://insecure.example.org/");fail("Accepted HTTP");}
        catch(IllegalArgumentException expected){}
    }

    @Test public void realUrduAndWordPacksUseTheirOwnMirrorPaths()throws Exception{
        String root=System.getProperty("aaris.audioReleases","");
        org.junit.Assume.assumeTrue("Supply the downloaded release directory",!root.isEmpty());
        AudioMirror mirror=new AudioMirror("https://audio.example.org/");
        List<String> urls=new CopyOnWriteArrayList<>();
        RecitationDownloads.ConnectionFactory fromDisk=url->{
            urls.add(url.toString());
            File file=new File(root,url.getPath().substring(1));
            return new FakeConnection(200,file.length(),new FileInputStream(file));
        };
        recitations=new RecitationDownloads(context,new AyahArchive(context.getAssets()::open),fromDisk,mirror);
        UrduAudio.Track track=recitations.obtainUrdu(1);
        assertTrue(track.valid());
        assertEquals(track.file,recitations.obtainUrdu(1).file);
        words=new QuranAudioDownloadManager(store,worker,()->{},fromDisk::open,mirror);
        Completion done=new Completion();
        words.downloadSurah(1,done);
        await(()->done.complete.get()||done.error.get());
        assertTrue(words.progress(),done.complete.get());
        assertTrue(store.installedSurah(1));
        assertEquals(Arrays.asList("https://audio.example.org/quran-urdu-2-20220903-v1/1.m4a",
                "https://audio.example.org/quran-word-audio-muallim-v1-9796e08/001.aqp"),urls);
    }

    @Test public void wrongGitHubBytesCannotInstallEvenWhenSizeAndDecoderMatch()throws Exception{
        byte[] bytes=reciterFixture(context,1,1),wrong=bytes.clone();
        wrong[100]^=1;
        List<FakeConnection> requests=new ArrayList<>();
        recitations=new RecitationDownloads(context,archive(bytes),url->{
            assertEquals("https://github.com/sundamunda299-rok/quran-app-advance/releases/download/quran-ayah-128-ar-alafasy-v1/001.zip",url.toString());
            FakeConnection response=ayahResponse(bytes,new ByteArrayInputStream(requests.isEmpty()?wrong:bytes));
            requests.add(response);return response;
        });
        Ayah verse=new Ayah(1,1,"","",0);
        try{recitations.obtain("ar.alafasy",verse);fail("Wrong recording accepted");}
        catch(IOException expected){assertTrue(expected.getMessage().contains("integrity"));}
        assertFalse(recitations.ayahReady("ar.alafasy",verse,7));
        File installed=recitations.obtain("ar.alafasy",verse);
        assertArrayEquals(bytes,Files.readAllBytes(installed.toPath()));
        assertEquals(installed,recitations.obtain("ar.alafasy",verse));
        assertEquals(2,requests.size());
        for(FakeConnection request:requests)assertEquals(requestRange(bytes,0),request.getRequestProperty("Range"));
    }

    @Test public void aWholeZipOrAnAdjacentAyahIsNeverTreatedAsOneRecording()throws Exception{
        byte[] bytes=reciterFixture(context,1,1);
        for(int status:new int[]{200,206}){
            recitations=new RecitationDownloads(context,archive(bytes),url->{
                FakeConnection result=new FakeConnection(status,-1,new ByteArrayInputStream(bytes)){
                    @Override public InputStream getInputStream(){throw new AssertionError("Read an invalid interval");}
                };
                result.headers.put("Content-Range",contentRange(bytes,0,bytes.length+1));
                return result;
            });
            try{recitations.obtain("ar.alafasy",new Ayah(1,1,"","",0));fail("Invalid interval accepted");}
            catch(IOException expected){assertTrue(expected.getMessage().contains("ayah"));}
        }
    }

    static byte[] reciterFixture(Context context,int surah,int ayahs){
        // The decoder is the Android boundary shadowed here. Bytes still pass through real resume,
        // file publication and SHA-256 verification; this fixture is not an upstream recording.
        byte[] bytes=new byte[32_768];new Random(291).nextBytes(bytes);
        for(int a=1;a<=ayahs;a++){
            File partial=new File(context.getFilesDir(),"recitations-v2-coordinate/ar.alafasy/"+surah+"/"+a+".download");
            ShadowMediaMetadataRetriever.addMetadata(partial.getAbsolutePath(),MediaMetadataRetriever.METADATA_KEY_DURATION,"1200");
        }
        return bytes;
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

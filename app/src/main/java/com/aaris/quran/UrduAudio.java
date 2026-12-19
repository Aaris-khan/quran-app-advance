package com.aaris.quran;

import android.content.res.AssetManager;
import com.aaris.quran.core.QuranReference;
import java.io.*;
import java.util.Arrays;
import java.util.concurrent.ConcurrentHashMap;
import org.json.*;

/** Immutable, offline index of the exact release bytes and the locally rewrapped audio. */
final class UrduAudio {
    private final AssetManager assets;
    private final File directory;
    private final ConcurrentHashMap<Integer,Long> verified=new ConcurrentHashMap<>();
    private volatile Track[] catalog;

    UrduAudio(AssetManager assets,File root){
        this.assets=assets;
        directory=new File(root,"urdu-v1");
    }

    static final class Track {
        final File file;
        final String url,sourceHash,hash;
        final int sourceBytes,bytes,count;
        private final int[] ms,offset;
        private Ending ending;
        Ending ending(){return ending;}
        Track playback(){return ending==null?this:ending.playback;}
        boolean valid()throws Exception{
            return file.isFile()&&file.length()==bytes&&hash.equals(ContentStore.hash(file));
        }
        Track(int surah,JSONObject entry,String base,File directory)throws JSONException,IOException{
            sourceBytes=entry.getInt("sourceBytes");sourceHash=entry.getString("sourceSha256");
            bytes=entry.getInt("bytes");hash=entry.getString("sha256");
            if(sourceBytes<512||sourceBytes>96*1024*1024||bytes<512||bytes>100*1024*1024
                    ||!sourceHash.matches("[a-f0-9]{64}")||!hash.matches("[a-f0-9]{64}"))
                throw new IOException("Invalid Urdu audio fingerprint");
            file=new File(directory,surah+"-"+hash+".aac");
            url=base+surah+".m4a";
            count=QuranReference.ayahCount(surah);
            ms=boundaries(entry.getJSONArray("ms"),count);
            offset=boundaries(entry.getJSONArray("offset"),count);
            if(offset[count]!=bytes||ms[count]>7200000||(ms[0]==0)!=(offset[0]==0)
                    ||((surah==1||surah==9)&&ms[0]!=0))throw new IOException("Incorrect Urdu boundaries");
        }
        private static int[] boundaries(JSONArray array,int count)throws IOException,JSONException{
            if(count==0||array.length()!=count+1)throw new IOException("Missing Urdu ayah");
            int[] result=new int[count+1];
            for(int i=0;i<=count;i++){
                result[i]=array.getInt(i);
                if(result[i]<0||(i>0&&result[i]<=result[i-1]))throw new IOException("Overlapping Urdu ayahs");
            }
            return result;
        }
        long start(int ayah){return offset[ayah-1];}
        long length(int ayah,boolean continuous){return offset[continuous?count:ayah]-start(ayah);}
        int ayahAt(int first,int elapsed){
            int time=ms[first-1]+Math.max(0,elapsed);
            int i=Arrays.binarySearch(ms,time);
            return Math.min(count,i>=0?i+1:-i-1);
        }
    }

    /** A reviewed replacement runs from cut to the original end of one ayah.
     * The immutable release remains available for offline migration and fallback. */
    static final class Ending {
        final Track donor,playback;
        final int cut,stop,start,end,position,payload;
        final int[] sizes;

        Ending(Track[] tracks,int surah,JSONObject entry,JSONObject edit,String base,File directory)
                throws IOException,JSONException {
            Track original=tracks[surah];
            int verse=edit.getInt("verse"),source=edit.getInt("donor");
            if(source<1||source>=tracks.length||verse<1||verse>original.count)
                throw new IOException("Invalid Urdu ending coordinate");
            donor=tracks[source];
            cut=edit.getInt("cut");
            stop=original.offset[verse];
            start=edit.getInt("start");
            end=edit.getInt("end");
            if(cut<original.start(verse)||cut>=stop||start<0||end<=start||end>donor.bytes
                    ||end-start>65536||(source==surah&&end>cut))throw new IOException("Invalid Urdu ending interval");
            position=edit.optInt("position",-1);
            JSONArray packets=edit.optJSONArray("sizes");
            sizes=new int[packets==null?0:packets.length()];
            int sum=0;
            for(int i=0;i<sizes.length;i++){
                sizes[i]=packets.getInt(i);
                if(sizes[i]<1||sizes[i]>8184)throw new IOException("Invalid Urdu packet");
                sum+=sizes[i];
            }
            payload=sum;
            if(source!=surah&&(position<0||position>donor.sourceBytes-payload||payload+7*sizes.length!=end-start))
                throw new IOException("Invalid Urdu source range");

            // Only the suffix changes. The base arrays have already been copied into original.
            for(String key:new String[]{"offset","ms"}){
                JSONArray values=entry.getJSONArray(key),suffix=edit.getJSONArray(key);
                if(suffix.length()!=values.length()-verse)throw new IOException("Missing Urdu ending cues");
                for(int j=0;j<suffix.length();j++)values.put(verse+j,suffix.getInt(j));
            }
            entry.put("bytes",edit.getInt("bytes")).put("sha256",edit.getString("sha256"));
            playback=new Track(surah,entry,base,directory);
            if(playback.bytes!=original.bytes-stop+cut+end-start||playback.file.equals(original.file))
                throw new IOException("Invalid Urdu playback length or fingerprint");
        }

        byte[] localClip(Track original)throws Exception{
            if(original!=donor&&!donor.valid())return null;
            byte[] clip=new byte[end-start];
            try(RandomAccessFile source=new RandomAccessFile(donor.file,"r")){
                source.seek(start);
                source.readFully(clip);
            }
            return clip;
        }

        void render(Track original,byte[] clip)throws Exception{
            File temp=new File(playback.file.getPath()+".tmp");
            try{
                try(RandomAccessFile in=new RandomAccessFile(original.file,"r");
                    FileOutputStream out=new FileOutputStream(temp)){
                    byte[] buffer=new byte[65536];
                    for(int limit:new int[]{cut,original.bytes}){
                        while(in.getFilePointer()<limit){
                            if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
                            int n=(int)Math.min(buffer.length,limit-in.getFilePointer());
                            in.readFully(buffer,0,n);
                            out.write(buffer,0,n);
                        }
                        if(limit==cut){
                            out.write(clip);
                            in.seek(stop);
                        }
                    }
                    out.getFD().sync();
                }
                if(temp.length()!=playback.bytes||!playback.hash.equals(ContentStore.hash(temp)))
                    throw new IOException("Urdu ending integrity check failed");
                if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
                if(!temp.renameTo(playback.file))throw new IOException("Could not install Urdu ending");
            }finally{if(temp.exists())temp.delete();}
        }
    }

    // Lazy loading keeps both startup and Arabic-only listening independent of this catalog.
    synchronized Track track(int surah)throws IOException,JSONException{
        if(catalog==null){
            JSONObject root;
            try(InputStream in=assets.open("urdu-audio.json");
                BufferedReader reader=new BufferedReader(new InputStreamReader(in,"UTF-8"))){
                StringBuilder text=new StringBuilder();
                for(String line;(line=reader.readLine())!=null;)text.append(line);
                root=new JSONObject(text.toString());
            }
            String base=root.getString("release");
            JSONObject entries=root.getJSONObject("surahs");
            if(root.getInt("schema")!=1||entries.length()!=114||
                    !base.matches("https://github[.]com/sundamunda299-rok/quran-app-advance/releases/download/[a-z0-9-]+/"))
                throw new IOException("Invalid Urdu catalog");
            Track[] tracks=new Track[115];
            for(int i=1;i<=114;i++)tracks[i]=new Track(i,entries.getJSONObject(""+i),base,directory);
            JSONObject edits=root.getJSONObject("endings");
            for(int i=1;i<=114;i++)if(edits.has(""+i))
                tracks[i].ending=new Ending(tracks,i,entries.getJSONObject(""+i),edits.getJSONObject(""+i),base,directory);
            catalog=tracks;
        }
        return catalog[surah];
    }
    int state(int surah){
        Long stamp=verified.get(surah);
        return stamp==null?-1:stamp<0?0:1;
    }
    boolean installed(int surah,boolean verify){
        try{
            Track t=track(surah).playback();
            if(t.file.isFile()&&t.file.length()==t.bytes){
                if(!verify)return true;
                long stamp=t.file.lastModified();
                Long last=verified.get(surah);
                if(last!=null&&stamp>0&&last==stamp)return true;
                if(t.hash.equals(ContentStore.hash(t.file))){
                    verified.put(surah,stamp);
                    return true;
                }
            }
        }catch(Exception ignored){}
        verified.put(surah,-1L);
        return false;
    }
    Track installEnding(int surah,Track original,byte[] clip)throws Exception{
        original.ending.render(original,clip);
        Track result=original.playback();
        verified.put(surah,result.file.lastModified());
        return result;
    }
    void install(int surah,Track track,File m4a)throws Exception{
        File staging=new File(directory,track.file.getName()+".tmp");
        try{
            UrduAac.rewrap(m4a,staging,track.bytes);
            if(!track.hash.equals(ContentStore.hash(staging)))throw new IOException("Urdu audio integrity check failed");
            if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
            if(!staging.renameTo(track.file))throw new IOException("Could not install Urdu audio");
            if(track.ending==null)verified.put(surah,track.file.lastModified());
        }finally{if(staging.exists())staging.delete();}
    }
}

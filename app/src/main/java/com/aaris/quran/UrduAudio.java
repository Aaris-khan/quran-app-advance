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
            Track t=track(surah);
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
    void install(int surah,Track track,File m4a)throws Exception{
        File staging=new File(directory,track.file.getName()+".tmp");
        try{
            UrduAac.rewrap(m4a,staging,track.bytes);
            if(!track.hash.equals(ContentStore.hash(staging)))throw new IOException("Urdu audio integrity check failed");
            if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
            if(!staging.renameTo(track.file))throw new IOException("Could not install Urdu audio");
            verified.put(surah,track.file.lastModified());
        }finally{if(staging.exists())staging.delete();}
    }
}

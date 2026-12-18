package com.aaris.quran;

import android.content.Context;
import android.content.res.AssetManager;
import com.aaris.quran.core.Ayah;
import java.io.*;
import org.json.JSONObject;

/** Reviewed MP3 frame cuts. Originals and their download sidecars stay untouched. */
final class RecitationClips {
    interface Previous { File obtain() throws Exception; }

    private final AssetManager assets;
    private final File cache;
    private JSONObject index;

    RecitationClips(Context context){
        assets=context.getAssets();
        cache=new File(context.getCacheDir(),"recitation-clips");
    }

    private JSONObject index()throws Exception{
        if(index==null){
            try(BufferedReader reader=new BufferedReader(new InputStreamReader(
                    assets.open("recitation-clips.json"),"UTF-8"))){
                StringBuilder text=new StringBuilder();
                for(String line;(line=reader.readLine())!=null;)text.append(line);
                index=new JSONObject(text.toString());
            }
        }
        return index;
    }

    // Called on the single playback worker, after releasing the download lock.
    // The previous file must always be the original, including for consecutive cuts.
    File playback(String voice,Ayah ayah,File source,Previous previous)throws Exception{
        if(!"ar.husary".equals(voice)&&!"ar.minshawi".equals(voice))return source;
        String chapter=voice+":"+ayah.surah+":";
        JSONObject clip=index().optJSONObject(chapter+ayah.number);
        if(clip==null||!clip.getString("sourceSha256").equals(ContentStore.hash(source)))return source;

        String hash=clip.getString("clipSha256");
        if(!hash.matches("[a-f0-9]{64}"))throw new IOException("Invalid recitation fingerprint");
        File result=new File(cache,hash+".mp3");
        if(result.isFile()&&hash.equals(ContentStore.hash(result)))return result;

        File donor=null;
        int start=0,stop=0;
        if(clip.has("prefixEnd")){
            JSONObject prior=index().getJSONObject(chapter+(ayah.number-1));
            donor=previous.obtain();
            if(!prior.getString("sourceSha256").equals(ContentStore.hash(donor)))
                throw new IOException("Adjacent recitation recording changed");
            // Stop before ID3 or a frame already present at the head of this file.
            start=prior.getInt("end");
            stop=clip.getInt("prefixEnd");
        }
        if(!cache.isDirectory()&&!cache.mkdirs())throw new IOException("Recitation cache unavailable");
        File temporary=File.createTempFile("clip-",".tmp",cache);
        try{
            try(OutputStream out=new BufferedOutputStream(new FileOutputStream(temporary))){
                if(donor!=null)copy(donor,start,stop,out);
                copy(source,clip.getInt("start"),clip.getInt("end"),out);
            }
            if(!hash.equals(ContentStore.hash(temporary)))throw new IOException("Incorrect recitation clip");
            if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
            if(!temporary.renameTo(result))throw new IOException("Could not save recitation clip");
            return result;
        }finally{if(temporary.exists())temporary.delete();}
    }

    private static void copy(File file,int start,int end,OutputStream out)throws IOException{
        if(start<0||end<=start||end>file.length())throw new IOException("Invalid MP3 bounds");
        try(RandomAccessFile in=new RandomAccessFile(file,"r")){
            in.seek(start);
            byte[] bytes=new byte[Math.min(32768,end-start)];
            for(int left=end-start;left>0;){
                if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
                int count=Math.min(left,bytes.length);
                in.readFully(bytes,0,count);
                out.write(bytes,0,count);
                left-=count;
            }
        }
    }
}

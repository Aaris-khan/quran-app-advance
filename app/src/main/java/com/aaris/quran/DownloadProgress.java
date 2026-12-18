package com.aaris.quran;

import java.util.Locale;

/** One immutable observation of an explicit audio download, safe to read from the UI. */
final class DownloadProgress {
    enum Phase { IDLE, CHECKING, CONNECTING, DOWNLOADING, VERIFYING, RETRYING, PAUSING, PAUSED, FAILED, COMPLETE }
    static final DownloadProgress IDLE=new DownloadProgress(Phase.IDLE,"",0,-1,0,0,"",true,"");
    final Phase phase;
    final String title,message,itemName;
    final long bytesDone,bytesTotal,bytesPerSecond;
    final int itemsDone,itemsTotal;
    // Word packs have a pinned total byte size. A reciter's batch total is known only in ayahs;
    // its byte counters describe the current ayah, never an invented size for the entire batch.
    final boolean byteBased;

    DownloadProgress(Phase phase,String title,long bytesDone,long bytesTotal,int itemsDone,int itemsTotal,
                     String itemName,boolean byteBased,String message){
        this(phase,title,bytesDone,bytesTotal,itemsDone,itemsTotal,itemName,byteBased,message,0);
    }
    private DownloadProgress(Phase phase,String title,long bytesDone,long bytesTotal,int itemsDone,int itemsTotal,
                             String itemName,boolean byteBased,String message,long speed){
        bytesPerSecond=phase==Phase.DOWNLOADING?Math.max(0,speed):0;
        this.phase=phase;this.title=title==null?"":title;this.message=message==null?"":message;
        this.bytesTotal=bytesTotal>0?bytesTotal:-1;
        this.bytesDone=Math.max(0,bytesDone);
        this.itemsTotal=Math.max(0,itemsTotal);
        this.itemsDone=Math.max(0,Math.min(itemsDone,this.itemsTotal));
        this.itemName=itemName==null?"":itemName;this.byteBased=byteBased;
    }
    DownloadProgress phase(Phase phase,String message){
        return new DownloadProgress(phase,title,bytesDone,bytesTotal,itemsDone,itemsTotal,itemName,byteBased,message);
    }
    // Measure new network bytes only. A saved Range prefix, cached ayahs
    // and disk verification must never inflate the displayed transfer rate.
    static final class TransferRate {
        private long base,started;
        private boolean sampling;
        void reset(){sampling=false;}
        DownloadProgress sample(DownloadProgress progress,long nowNanos){
            if(progress.phase!=Phase.DOWNLOADING){reset();return progress;}
            long bytes=progress.bytesDone;
            if(!sampling||bytes<base||nowNanos<started){
                base=bytes;started=nowNanos;sampling=true;return progress;
            }
            long elapsed=nowNanos-started;
            if(elapsed<750_000_000L||bytes<=base||bytes==progress.bytesTotal)return progress;
            long speed=Math.round((bytes-base)*1_000_000_000d/elapsed);
            return new DownloadProgress(progress.phase,progress.title,bytes,progress.bytesTotal,progress.itemsDone,
                    progress.itemsTotal,progress.itemName,progress.byteBased,progress.message,speed);
        }
    }

    private String transferDetail(){
        if(bytesPerSecond==0)return "";
        String speed=" · "+formatBytes(bytesPerSecond)+"/s";
        if(bytesTotal<=bytesDone)return speed;
        long seconds=(long)Math.ceil((bytesTotal-bytesDone)/(double)bytesPerSecond);
        String time=seconds<60?seconds+"s":seconds<3600?(seconds+59)/60+" min":(seconds+3599)/3600+" h";
        return speed+" · ~"+time+(byteBased?" left":"ayahs".equals(itemName)?" for this ayah":" for this track");
    }

    int percent(){
        if(phase==Phase.COMPLETE)return 100;
        double value;
        if(byteBased){
            if(bytesTotal<=0)return -1;
            value=bytesDone*100d/bytesTotal;
        }else{
            if(itemsTotal<=0)return -1;
            // Multiply first so an exact 29/100 interval cannot floor to 28%.
            double current=bytesTotal>0?Math.min(100d,bytesDone*100d/bytesTotal):0d;
            value=(itemsDone*100d+current)/itemsTotal;
        }
        // Receiving the last byte is not success: validation and installation must finish first.
        return Math.max(0,Math.min(99,(int)Math.floor(value)));
    }
    boolean inProgress(){
        return phase==Phase.CHECKING||phase==Phase.CONNECTING||phase==Phase.DOWNLOADING
                ||phase==Phase.VERIFYING||phase==Phase.RETRYING;
    }
    boolean resumable(){return phase==Phase.PAUSED||phase==Phase.FAILED;}
    boolean visible(){return phase!=Phase.IDLE;}
    String summary(){
        switch(phase){
            case IDLE:return "";
            case CHECKING:return "Checking saved audio…";
            case CONNECTING:return "Connecting…";
            case VERIFYING:return "Verifying audio…";
            case RETRYING:return message.isEmpty()?"Reconnecting…":message;
            case PAUSING:return "Pausing…";
            case PAUSED:return bytesDone>0||itemsDone>0?"Paused · saved progress is kept":"Paused · tap Resume";
            case FAILED:return message.isEmpty()?"Download stopped · tap Retry":message;
            case COMPLETE:return "Downloaded ✓ · ready offline";
            default:int value=percent();return value<0?"Downloading…":value+"%";
        }
    }
    String detail(){
        String bytes="";
        if(bytesTotal>0)bytes=formatBytes(Math.min(bytesDone,bytesTotal))+" / "+formatBytes(bytesTotal);
        else if(bytesDone>0)bytes=formatBytes(bytesDone)+" downloaded";
        String count=itemsTotal>0?itemsDone+"/"+itemsTotal+" "+itemName+" saved":"";
        if(!byteBased&&!bytes.isEmpty())bytes=("ayahs".equals(itemName)?"Current ayah: ":"Current track: ")+bytes;
        bytes+=transferDetail();
        return bytes.isEmpty()?count:count.isEmpty()?bytes:bytes+" · "+count;
    }
    String text(){
        if(phase==Phase.IDLE)return "";
        String detail=detail();
        return title+" · "+summary()+(detail.isEmpty()?"":"\n"+detail);
    }
    static String formatBytes(long bytes){
        long value=Math.max(0,bytes);
        if(value<1000)return value+" B";
        if(value<1_000_000)return String.format(Locale.ROOT,"%.1f KB",value/1000d);
        if(value<1_000_000_000)return String.format(Locale.ROOT,"%.1f MB",value/1_000_000d);
        return String.format(Locale.ROOT,"%.2f GB",value/1_000_000_000d);
    }
}

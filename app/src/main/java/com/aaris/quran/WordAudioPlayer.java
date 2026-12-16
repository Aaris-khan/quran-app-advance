package com.aaris.quran;

import android.content.*;
import android.media.*;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import java.io.*;

/** Plays one isolated clip per word tap. Only the recitation service plays ayahs. */
final class WordAudioPlayer implements AutoCloseable {
    private final QuranAudioStore store;
    private final Context context;
    private final AudioManager audio;
    private final AudioAttributes attributes;
    private final AudioFocusRequest focus;
    private final Handler main=new Handler(Looper.getMainLooper());
    private MediaPlayer player;
    private RandomAccessFile source;
    private int generation;
    private boolean noisyReceiverRegistered;
    private final BroadcastReceiver noisy=new BroadcastReceiver(){
        @Override public void onReceive(Context context,Intent intent){
            if(AudioManager.ACTION_AUDIO_BECOMING_NOISY.equals(intent.getAction()))stop();
        }
    };

    WordAudioPlayer(Context context,QuranAudioStore store){
        this.store=store;
        this.context=context.getApplicationContext();
        audio=this.context.getSystemService(AudioManager.class);
        attributes=new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build();
        focus=new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(attributes)
            .setWillPauseWhenDucked(true)
            .setOnAudioFocusChangeListener(change->{
                if(change==AudioManager.AUDIOFOCUS_LOSS||change==AudioManager.AUDIOFOCUS_LOSS_TRANSIENT||
                    change==AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK)stop();
            },main).build();
    }

    boolean available(){return store!=null;}
    boolean canPlay(ContentStore.Word word){return store!=null&&store.canAddress(word);}

    synchronized boolean play(ContentStore.Word word){
        if(word==null)return false;
        int token=++generation;
        releaseLocked();
        QuranAudioStore.Clip clip=store==null?null:store.clip(word);
        if(clip==null||!clip.container.isFile()||clip.offset<0||clip.length<32)return false;
        if(audio==null||audio.requestAudioFocus(focus)!=AudioManager.AUDIOFOCUS_REQUEST_GRANTED)return false;
        try{
            registerNoisyReceiverLocked();
            RandomAccessFile opened=new RandomAccessFile(clip.container,"r");
            // Take ownership before any platform operation can fail. setDataSource() and even
            // player construction can throw; the common cleanup must also close this descriptor.
            source=opened;
            MediaPlayer next=new MediaPlayer();player=next;
            next.setAudioAttributes(attributes);
            next.setDataSource(opened.getFD(),clip.offset,clip.length);
            next.setOnPreparedListener(p->{
                synchronized(WordAudioPlayer.this){
                    if(player!=p||generation!=token){finishResources(p,opened);return;}
                    try{p.start();}catch(IllegalStateException invalid){finishClip(p,token);}
                }
            });
            next.setOnCompletionListener(p->finishClip(p,token));
            next.setOnErrorListener((p,what,extra)->{finishClip(p,token);return true;});
            next.prepareAsync();
            return true;
        }catch(IOException|RuntimeException failure){
            releaseLocked();return false;
        }
    }

    private synchronized void finishClip(MediaPlayer completed,int token){
        if(player!=completed||generation!=token){safeRelease(completed);return;}
        releaseLocked();
    }

    synchronized void stop(){generation++;releaseLocked();}

    private void releaseLocked(){
        MediaPlayer old=player;player=null;RandomAccessFile opened=source;source=null;
        if(old!=null){try{old.stop();}catch(IllegalStateException ignored){}safeRelease(old);}
        safeClose(opened);
        unregisterNoisyReceiverLocked();abandonFocus();
    }

    private void registerNoisyReceiverLocked(){
        if(noisyReceiverRegistered)return;
        IntentFilter filter=new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
        if(Build.VERSION.SDK_INT>=33)context.registerReceiver(noisy,filter,Context.RECEIVER_NOT_EXPORTED);
        else context.registerReceiver(noisy,filter);
        noisyReceiverRegistered=true;
    }
    private void unregisterNoisyReceiverLocked(){
        if(!noisyReceiverRegistered)return;
        try{context.unregisterReceiver(noisy);}catch(RuntimeException ignored){}
        noisyReceiverRegistered=false;
    }

    private static void finishResources(MediaPlayer p,RandomAccessFile opened){safeRelease(p);safeClose(opened);}
    private void abandonFocus(){if(audio!=null)try{audio.abandonAudioFocusRequest(focus);}catch(RuntimeException ignored){}}
    private static void safeRelease(MediaPlayer p){if(p!=null)try{p.release();}catch(RuntimeException ignored){}}
    private static void safeClose(Closeable c){if(c!=null)try{c.close();}catch(IOException ignored){}}
    @Override public void close(){stop();}
}

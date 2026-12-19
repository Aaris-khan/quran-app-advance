package com.aaris.quran;

import android.content.*;
import android.media.*;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import java.io.*;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Plays one isolated clip per word tap. Only the recitation service plays ayahs. */
final class WordAudioPlayer implements AutoCloseable {
    private final QuranAudioStore store;
    private final Context context;
    private final AudioManager audio;
    private final AudioAttributes attributes;
    private final AudioFocusRequest focus;
    private final Handler main=new Handler(Looper.getMainLooper());
    private MediaPlayer player;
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

    boolean play(ContentStore.Word word){
        return word!=null&&playGroup(Collections.singletonList(word));
    }

    synchronized boolean playGroup(List<ContentStore.Word> words){
        int token=++generation;
        releaseLocked();
        if(store==null||words.isEmpty())return false;
        List<QuranAudioStore.Clip> clips=new ArrayList<>();
        ContentStore.Word previous=null;
        for(ContentStore.Word word:words){
            QuranAudioStore.Clip clip=store.clip(word);
            if(clip==null||clip.offset<0||clip.length<32)return false;
            // Suppress only the second half of a source-joined phrase. Repeated
            // words with the same audio but distinct source positions still play.
            if(previous==null||!"SOURCE_ALIGNED_PHRASE_TEXT_ONLY".equals(word.state)
                    ||word.source==null||!word.source.equals(previous.source)
                    ||!word.ayahId.equals(previous.ayahId)||word.position!=previous.position+1)
                clips.add(clip);
            previous=word;
        }
        if(audio==null||audio.requestAudioFocus(focus)!=AudioManager.AUDIOFOCUS_REQUEST_GRANTED)return false;
        return start(clips,0,token);
    }

    private boolean start(List<QuranAudioStore.Clip> clips,int index,int token){
        QuranAudioStore.Clip clip=clips.get(index);
        try{
            registerNoisyReceiverLocked();
            MediaPlayer next=new MediaPlayer();player=next;
            next.setAudioAttributes(attributes);
            if(clip.asset!=null){
                clip.asset.bind(next);
            }else{
                try(RandomAccessFile opened=new RandomAccessFile(clip.container,"r")){
                    next.setDataSource(opened.getFD(),clip.offset,clip.length);
                }
            }
            next.setOnPreparedListener(p->{
                synchronized(WordAudioPlayer.this){
                    if(player!=p||generation!=token){safeRelease(p);return;}
                    try{p.start();}catch(IllegalStateException invalid){finishClip(p,token);}
                }
            });
            next.setOnCompletionListener(p->{
                synchronized(WordAudioPlayer.this){
                    if(player!=p||generation!=token)return;
                    if(index+1==clips.size()){finishClip(p,token);return;}
                    player=null;safeRelease(p);
                    start(clips,index+1,token);
                }
            });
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
        MediaPlayer old=player;player=null;
        if(old!=null){try{old.stop();}catch(IllegalStateException ignored){}safeRelease(old);}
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

    private void abandonFocus(){if(audio!=null)try{audio.abandonAudioFocusRequest(focus);}catch(RuntimeException ignored){}}
    private static void safeRelease(MediaPlayer p){if(p!=null)try{p.release();}catch(RuntimeException ignored){}}
    @Override public void close(){stop();}
}

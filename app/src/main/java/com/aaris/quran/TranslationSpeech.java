package com.aaris.quran;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.*;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.speech.tts.Voice;
import android.widget.Toast;
import java.util.*;

/** Explicit device voice for translations only; never impersonates a scholar or recites Arabic. */
final class TranslationSpeech implements AutoCloseable {
    private final Context context;private TextToSpeech tts;private boolean ready,closed,starting;
    private final Handler main=new Handler(Looper.getMainLooper());private Runnable afterInit;
    private final AudioManager audio;
    private final AudioAttributes attributes;
    private final AudioFocusRequest focus;
    private boolean focusHeld,noisyReceiverRegistered;
    private int initializationGeneration;
    private long utteranceGeneration;
    private String activeUtterance;
    private final BroadcastReceiver noisy=new BroadcastReceiver(){
        @Override public void onReceive(Context context,Intent intent){
            if(AudioManager.ACTION_AUDIO_BECOMING_NOISY.equals(intent.getAction()))stop();
        }
    };
    TranslationSpeech(Context context){
        this.context=context.getApplicationContext();audio=this.context.getSystemService(AudioManager.class);
        attributes=new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build();
        focus=new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(attributes).setWillPauseWhenDucked(true)
            .setOnAudioFocusChangeListener(change->{
                if(change==AudioManager.AUDIOFOCUS_LOSS||change==AudioManager.AUDIOFOCUS_LOSS_TRANSIENT||
                    change==AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK)stop();
            },main).build();
    }
    private void ensure(Runnable action){
        if(closed)return;
        if(ready){
            try{action.run();}catch(RuntimeException unavailable){resetEngine();message("Device speech is unavailable. Try again.");}
            return;
        }
        afterInit=action;
        if(starting){message("Device voice is starting…");return;}starting=true;
        final int token=++initializationGeneration;
        try{
            tts=new TextToSpeech(context,status->main.post(()->{
                if(closed||token!=initializationGeneration)return;
                starting=false;ready=status==TextToSpeech.SUCCESS;
                Runnable next=afterInit;afterInit=null;
                if(!ready){resetEngine();if(next!=null)message("Device speech is unavailable");return;}
                try{
                    tts.setAudioAttributes(attributes);
                    tts.setOnUtteranceProgressListener(new UtteranceProgressListener(){
                        @Override public void onStart(String id){}
                        @Override public void onDone(String id){completeUtterance(id,false);}
                        @Override public void onError(String id){completeUtterance(id,true);}
                        @Override public void onError(String id,int error){completeUtterance(id,true);}
                        @Override public void onStop(String id,boolean interrupted){completeUtterance(id,false);}
                    });
                    if(next!=null)next.run();
                }catch(RuntimeException unavailable){resetEngine();if(next!=null)message("Device speech is unavailable. Try again.");}
            }));
        }catch(RuntimeException unavailable){resetEngine();message("Device speech is unavailable. Try again.");}
    }
    private List<Voice> voices(String language){
        List<Voice> out=new ArrayList<>();Set<Voice> available=tts.getVoices();
        // Android returns null when its engine connection has failed; an empty set instead
        // means the connected engine has no voices. Only the former requires a fresh binding.
        if(available==null)throw new IllegalStateException("Device voice engine disconnected");
        for(Voice voice:available)if(voice!=null&&!voice.isNetworkConnectionRequired()&&
            voice.getLocale()!=null&&voice.getLocale().getLanguage().equals(language)&&
            (voice.getFeatures()==null||!voice.getFeatures().contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED)))out.add(voice);
        out.sort(Comparator.comparingInt(Voice::getQuality).reversed().thenComparingInt(Voice::getLatency).thenComparing(Voice::getName));
        return out;
    }
    private Voice preferredVoice(String language,List<Voice> available){
        android.content.SharedPreferences preferences=context.getSharedPreferences("translation_speech",0);
        String saved=preferences.getString(language,"");
        if(!saved.isEmpty())for(Voice voice:available)if(voiceKey(voice).equals(saved))return voice;
        Voice fallback=available.get(0);
        preferences.edit().putString(language,voiceKey(fallback)).apply();
        return fallback;
    }
    void speak(TranslationStore.Entry entry){
        if(entry==null||closed)return;ensure(()->speakReady(entry));
    }
    private void speakReady(TranslationStore.Entry entry){
        if(closed||!ready||tts==null||entry==null)return;
        stop();
        try{
            List<Voice> available=voices(entry.edition.language);if(available.isEmpty()){message("Install an offline "+entry.edition.language+" device voice in Android settings");return;}
            Voice selected=preferredVoice(entry.edition.language,available);
            if(tts.setVoice(selected)!=TextToSpeech.SUCCESS){resetEngine();message("This device voice could not be loaded. Try again or choose another offline voice.");return;}
            if(audio==null||audio.requestAudioFocus(focus)!=AudioManager.AUDIOFOCUS_REQUEST_GRANTED){message("Audio is unavailable right now. Try again.");return;}
            focusHeld=true;registerNoisyReceiver();
            activeUtterance="translation-"+(++utteranceGeneration);
            if(tts.speak(entry.text,TextToSpeech.QUEUE_FLUSH,new Bundle(),activeUtterance)!=TextToSpeech.SUCCESS){
                resetEngine();message("This text could not be spoken by the selected device voice");
            }
        }catch(RuntimeException unavailable){resetEngine();message("Device voice could not start. Try again or choose another offline voice.");}
    }
    void chooseVoice(Activity activity,TranslationStore.Entry sample){
        if(sample==null){message("Choose an installed translation first");return;}
        ensure(()->{
            if(activity.isFinishing()||activity.isDestroyed())return;
            List<Voice> available=voices(sample.edition.language);if(available.isEmpty()){message("Install an offline "+sample.edition.language+" voice in Android settings");return;}
            Voice current=preferredVoice(sample.edition.language,available);
            String[] labels=new String[available.size()],keys=new String[available.size()];int checked=0;String saved=voiceKey(current);
            for(int i=0;i<available.size();i++){Voice voice=available.get(i);keys[i]=voiceKey(voice);labels[i]=voice.getLocale().getDisplayName()+" · Voice "+(i+1);if(keys[i].equals(saved))checked=i;}
            new AlertDialog.Builder(activity).setTitle("Device voice · Tap to preview")
                .setSingleChoiceItems(labels,checked,(dialog,which)->{
                    if(closed||activity.isFinishing()||activity.isDestroyed())return;
                    // A failed preview can shut down the engine while this chooser stays open.
                    // Its captured selection identity must remain usable before the next init.
                    context.getSharedPreferences("translation_speech",0).edit().putString(sample.edition.language,keys[which]).apply();
                    speak(sample);
                }).setPositiveButton("Done",(dialog,which)->stop()).setOnCancelListener(dialog->stop()).show();
        });
    }
    private String voiceKey(Voice voice){return tts.getDefaultEngine()+":"+voice.getName();}
    private void completeUtterance(String id,boolean failed){
        // Engines deliver these callbacks from their own thread. Each request gets a unique ID;
        // the completion/stop of a replaced request cannot release the new request's focus.
        main.post(()->{
            if(closed||id==null||!id.equals(activeUtterance))return;
            activeUtterance=null;releaseRouting();
            if(failed){resetEngine();message("Device voice could not speak this text. Try again or choose another offline voice.");}
        });
    }
    private void registerNoisyReceiver(){
        if(noisyReceiverRegistered)return;
        IntentFilter filter=new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
        if(Build.VERSION.SDK_INT>=33)context.registerReceiver(noisy,filter,Context.RECEIVER_NOT_EXPORTED);
        else context.registerReceiver(noisy,filter);
        noisyReceiverRegistered=true;
    }
    private void releaseRouting(){
        if(noisyReceiverRegistered){try{context.unregisterReceiver(noisy);}catch(RuntimeException ignored){}noisyReceiverRegistered=false;}
        if(focusHeld){focusHeld=false;try{audio.abandonAudioFocusRequest(focus);}catch(RuntimeException ignored){}}
    }
    void stop(){afterInit=null;activeUtterance=null;if(tts!=null)try{tts.stop();}catch(RuntimeException ignored){}releaseRouting();}
    private void shutdownEngine(){stop();TextToSpeech old=tts;tts=null;if(old!=null)try{old.shutdown();}catch(RuntimeException ignored){}}
    private void resetEngine(){
        // Retry only on another explicit user action. A disconnected instance must not keep
        // ready=true, and callbacks from its initialization may never revive it afterward.
        ready=false;starting=false;initializationGeneration++;shutdownEngine();
    }
    private void message(String message){if(!closed)Toast.makeText(context,message,Toast.LENGTH_LONG).show();}
    public void close(){closed=true;ready=false;starting=false;initializationGeneration++;shutdownEngine();main.removeCallbacksAndMessages(null);}
}

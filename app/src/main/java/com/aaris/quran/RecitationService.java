package com.aaris.quran;

import android.app.*;
import android.content.*;
import android.media.*;
import android.media.session.*;
import android.os.*;
import com.aaris.quran.core.Ayah;
import java.io.File;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;

/** Whole-ayah playback with one owner, audio focus and Android background controls. */
public final class RecitationService extends Service {
    static final String PLAY="recitation.play",PAUSE="recitation.pause",NEXT="recitation.next",PREVIOUS="recitation.previous",STOP="recitation.stop";
    // Notification/reader PAUSE is a play/pause toggle; microphone startup needs an idempotent pause.
    static final String PAUSE_ONLY="recitation.pause_only";
    private static final String PLAYBACK_GENERATION="recitation.playback_generation";
    static final String OPEN_READER="recitation.open_reader",OPEN_SURAH="recitation.open_surah",OPEN_AYAH="recitation.open_ayah";
    private QuranApp app;private MediaPlayer player;private MediaSession session;private AudioManager audio;private AudioFocusRequest focus;
    private final Handler main=new Handler(Looper.getMainLooper());private Future<?> pending;private int generation,mediaCommandGeneration;private boolean destroyed,resumeAfterTransientFocusLoss,noisyReceiverRegistered;
    private int surah=1,ayah=1,repeatCompleted;private boolean paused,buffering;private String reciter;
    private long playbackGeneration;
    private boolean stopped;
    private final BroadcastReceiver noisy=new BroadcastReceiver(){
        @Override public void onReceive(Context context,Intent intent){
            if(AudioManager.ACTION_AUDIO_BECOMING_NOISY.equals(intent.getAction())){
                // A media command can still be queued behind content readiness. Disconnecting
                // a private route also cancels that intent, even if playback is already paused.
                mediaCommandGeneration++;pause();
            }
        }
    };
    static void command(Context context,String action,int surah,int ayah){
        QuranApp app=(QuranApp)context.getApplicationContext();
        Intent intent=new Intent(context,RecitationService.class).setAction(action)
            .putExtra("surah",surah).putExtra("ayah",ayah)
            .putExtra(PLAYBACK_GENERATION,app.recitationPlaybackGeneration());
        context.startForegroundService(intent);
    }
    @Override public void onCreate(){super.onCreate();app=(QuranApp)getApplication();audio=getSystemService(AudioManager.class);
        NotificationManager notifications=getSystemService(NotificationManager.class);notifications.createNotificationChannel(new NotificationChannel("recitation","Quran recitation",NotificationManager.IMPORTANCE_LOW));
        session=new MediaSession(this,"AarisRecitation");session.setCallback(new MediaSession.Callback(){public void onPlay(){runMediaWhenReady(()->{app.prepareExplicitRecitationPlayback();resume();});}public void onPause(){mediaCommandGeneration++;pause();}public void onStop(){stopExplicitRecitation();}public void onSkipToNext(){runMediaWhenReady(()->move(1));}public void onSkipToPrevious(){runMediaWhenReady(()->move(-1));}});session.setActive(true);
        AudioAttributes attrs=new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build();
        focus=new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN).setAudioAttributes(attrs).setOnAudioFocusChangeListener(change->{
            if(change==AudioManager.AUDIOFOCUS_GAIN){
                if(resumeAfterTransientFocusLoss&&paused){
                    resumeAfterTransientFocusLoss=false;
                    if(playbackGeneration==app.recitationPlaybackGeneration())resume();
                }
                return;
            }
            boolean transientLoss=change==AudioManager.AUDIOFOCUS_LOSS_TRANSIENT||change==AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK;
            if(!transientLoss&&change!=AudioManager.AUDIOFOCUS_LOSS)return;
            // Another transient loss can arrive while a call/navigation prompt already holds
            // focus. Keep the existing resume intent; only a permanent loss or explicit pause
            // cancels it. A manually paused session never gains resume intent from this path.
            if(paused){if(!transientLoss)resumeAfterTransientFocusLoss=false;return;}
            resumeAfterTransientFocusLoss=transientLoss;pausePlayback(!transientLoss);
        },main).build();
        IntentFilter noisyFilter=new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
        if(Build.VERSION.SDK_INT>=33)registerReceiver(noisy,noisyFilter,Context.RECEIVER_NOT_EXPORTED);else registerReceiver(noisy,noisyFilter);
        noisyReceiverRegistered=true;
        reciter=getSharedPreferences("recitation",0).getString("reciter",RecitationDownloads.IDS[0]);startForeground(42,notification("Preparing recitation"));
    }
    @Override public int onStartCommand(Intent intent,int flags,int startId){
        if(intent==null){stopRecitation();return START_NOT_STICKY;}
        String action=intent.getAction();
        if(STOP.equals(action)){stopExplicitRecitation();return START_NOT_STICKY;}
        // Old transport notifications have no source address. A freshly
        // created service must never interpret one as a request for 1:1.
        if(!PLAY.equals(action)&&!app.recitationActive){stopSelf(startId);return START_NOT_STICKY;}
        // A Play intent can already be in Android's service queue when Mic is tapped. Checking
        // only recitationActive misses it: that flag is set later, after content readiness.
        final long commandGeneration=intent.getLongExtra(PLAYBACK_GENERATION,app.recitationPlaybackGeneration());
        if(commandGeneration!=app.recitationPlaybackGeneration()){
            if(!app.recitationActive)stopSelf(startId);
            return START_NOT_STICKY;
        }
        final int commandToken=++mediaCommandGeneration;
        runReadyCommand(()->{
            if(destroyed||commandToken!=mediaCommandGeneration)return;
            if(commandGeneration!=app.recitationPlaybackGeneration()){
                if(!app.recitationActive)stopSelf(startId);
                return;
            }
            if(app.content==null){fail("Quran content is unavailable");return;}
            if(PLAY.equals(action)){
            app.prepareExplicitRecitationPlayback();
            surah=Math.max(1,Math.min(114,intent.getIntExtra("surah",1)));ayah=Math.max(1,Math.min(app.content.surah(surah).count,intent.getIntExtra("ayah",1)));
            reciter=RecitationDownloads.valid(getSharedPreferences("recitation",0).getString("reciter",RecitationDownloads.IDS[0]));
            resetRepeat();play();
        }else if(PAUSE.equals(action)){if(paused){app.prepareExplicitRecitationPlayback();resume();}else pause();}else if(PAUSE_ONLY.equals(action))pause();else if(NEXT.equals(action))move(1);else if(PREVIOUS.equals(action))move(-1);});return START_NOT_STICKY;
    }
    private void runMediaWhenReady(Runnable action){
        if(stopped||destroyed||!app.recitationActive)return;
        final int token=++mediaCommandGeneration;
        final long commandGeneration=app.recitationPlaybackGeneration();
        runReadyCommand(()->{
            if(destroyed||token!=mediaCommandGeneration)return;
            if(commandGeneration!=app.recitationPlaybackGeneration()){
                if(!app.recitationActive)stopSelf();
                return;
            }
            if(app.content==null){fail("Quran content is unavailable");return;}action.run();
        });
    }
    private void runReadyCommand(Runnable command){
        // Service and MediaSession callbacks already run on the main thread. Once content
        // is ready, claim the new request before an old decoder's queued callback can stop it.
        if(app.isReady())command.run();else app.ready(command);
    }
    private boolean ownsPlayback(int token){
        return !destroyed&&token==generation&&playbackGeneration==app.recitationPlaybackGeneration();
    }
    private void play(){
        stopped=false;
        resumeAfterTransientFocusLoss=false;int token=++generation;playbackGeneration=app.recitationPlaybackGeneration();app.recitationDownloads.cancelPlaybackFetch();if(pending!=null)pending.cancel(true);releasePlayer();paused=false;buffering=true;app.recitationActive=true;
        if(app.audio!=null)app.audio.stop();Ayah record=app.content.ayah("Q:"+surah+":"+ayah);if(record==null){stopRecitation();return;}
        update();String voice=reciter;
        pending=null;
        try{
            pending=app.recitationWorker.submit(()->{try{File local=app.recitationDownloads.obtain(voice,record);main.post(()->{if(!ownsPlayback(token))return;try{
                if(audio.requestAudioFocus(focus)!=AudioManager.AUDIOFOCUS_REQUEST_GRANTED){fail("Audio focus unavailable");return;}
                MediaPlayer next=new MediaPlayer();player=next;next.setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build());next.setDataSource(local.getAbsolutePath());
                next.setOnPreparedListener(p->{
                    if(!ownsPlayback(token)||player!=p)return;
                    // Decoder readiness is asynchronous; the setup try/catch has already
                    // returned. A device/decoder start failure must not escape onto the UI loop.
                    try{p.start();}catch(RuntimeException failure){fail("Audio could not play");return;}
                    buffering=false;paused=false;update();
                });
                next.setOnErrorListener((p,what,extra)->{if(ownsPlayback(token)&&player==p)fail("Audio could not play");return true;});
                next.setOnCompletionListener(p->{if(!ownsPlayback(token)||player!=p||paused)return;if(++repeatCompleted<repeatPreference())play();else if(continuousPreference()&&ayah<app.content.surah(surah).count){ayah++;resetRepeat();play();}else stopRecitation();});next.prepareAsync();
            }catch(Exception e){fail("Audio could not play");}});}catch(Exception e){main.post(()->{if(ownsPlayback(token))fail("Recitation unavailable. Check your connection or download the reciter’s audio.");});}});
        }catch(RejectedExecutionException rejected){
            buffering=false;
            fail("Audio could not start");
        }
    }
    private int repeatPreference(){return Math.max(1,Math.min(5,getSharedPreferences("recitation",0).getInt("repeat",1)));}
    private boolean continuousPreference(){return getSharedPreferences("recitation",0).getBoolean("continuous",true);}
    private void resetRepeat(){repeatCompleted=0;}
    private String label(){String name=app!=null&&app.content!=null?app.content.surah(surah).name:"Surah "+surah;return RecitationDownloads.NAMES[RecitationDownloads.index(reciter)]+" · "+name+" · "+surah+":"+ayah;}
    private boolean step(int delta){
        if(app.content==null||delta==0)return false;
        if(delta>0){
            int count=app.content.surah(surah).count;
            if(ayah<count){ayah++;return true;}
            if(surah<114){surah++;ayah=1;return true;}
            return false;
        }
        if(ayah>1){ayah--;return true;}
        if(surah>1){surah--;ayah=app.content.surah(surah).count;return true;}
        return false;
    }
    private void move(int delta){if(step(delta)){app.prepareExplicitRecitationPlayback();resetRepeat();play();}}
    private void pause(){
        if(stopped||destroyed)return;
        resumeAfterTransientFocusLoss=false;
        // Repeated microphone/media pause commands must preserve an already paused player's
        // position. They still revoke automatic resume after a transient focus interruption.
        if(paused){abandonFocus();update();return;}
        pausePlayback(true);
    }
    private void pausePlayback(boolean releaseFocus){
        if(player!=null)try{if(player.isPlaying()){player.pause();buffering=false;paused=true;update();if(releaseFocus)abandonFocus();return;}}catch(IllegalStateException ignored){}
        generation++;app.recitationDownloads.cancelPlaybackFetch();if(pending!=null)pending.cancel(true);releasePlayer();buffering=false;paused=true;update();if(releaseFocus)abandonFocus();
    }
    private void resume(){
        // Headsets can repeat Play while a clip is still being fetched
        // or prepared. Only its accepted onPrepared may publish PLAYING.
        if(app.recitationActive&&!paused&&playbackGeneration==app.recitationPlaybackGeneration())return;
        resumeAfterTransientFocusLoss=false;
        playbackGeneration=app.recitationPlaybackGeneration();
        if(player!=null)try{
            if(audio.requestAudioFocus(focus)!=AudioManager.AUDIOFOCUS_REQUEST_GRANTED){buffering=false;paused=true;update();return;}
            buffering=false;player.start();paused=false;update();return;
        }catch(IllegalStateException ignored){}
        play();
    }
    private void update(){
        String location=label();
        String message=buffering?"Loading · "+location:paused?"Paused · "+location:location;
        app.recitationSurah=surah;app.recitationAyah=ayah;
        app.recitationPaused=paused;app.recitationBuffering=buffering;app.recitationLabel=location;
        app.main.post(app.recitationChanged);
        session.setMetadata(new MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE,message).build());
        int state=buffering?PlaybackState.STATE_BUFFERING:paused?PlaybackState.STATE_PAUSED:PlaybackState.STATE_PLAYING;
        session.setPlaybackState(new PlaybackState.Builder().setActions(PlaybackState.ACTION_PLAY|PlaybackState.ACTION_PAUSE|PlaybackState.ACTION_STOP|PlaybackState.ACTION_SKIP_TO_NEXT|PlaybackState.ACTION_SKIP_TO_PREVIOUS).setState(state,PlaybackState.PLAYBACK_POSITION_UNKNOWN,state==PlaybackState.STATE_PLAYING?1:0).build());getSystemService(NotificationManager.class).notify(42,notification(message));}
    private PendingIntent action(String action,int request){
        Intent intent=new Intent(this,RecitationService.class).setAction(action)
            .putExtra(PLAYBACK_GENERATION,app.recitationPlaybackGeneration());
        return PendingIntent.getService(this,request,intent,PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);
    }
    private Notification notification(String message){
        Intent home=new Intent(this,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP|Intent.FLAG_ACTIVITY_SINGLE_TOP);
        if(app!=null&&app.recitationActive)home.putExtra(OPEN_READER,true).putExtra(OPEN_SURAH,surah).putExtra(OPEN_AYAH,ayah);
        PendingIntent open=PendingIntent.getActivity(this,10,home,PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this,"recitation").setSmallIcon(com.aaris.quran.R.drawable.ic_recall_notification).setContentTitle("Aaris · Recitation").setContentText(message).setContentIntent(open).setOngoing(!paused)
            .addAction(new Notification.Action.Builder(android.R.drawable.ic_media_previous,"Previous",action(PREVIOUS,1)).build())
            .addAction(new Notification.Action.Builder(paused?android.R.drawable.ic_media_play:android.R.drawable.ic_media_pause,paused?"Play":"Pause",action(PAUSE,2)).build())
            .addAction(new Notification.Action.Builder(android.R.drawable.ic_media_next,"Next",action(NEXT,3)).build())
            .addAction(new Notification.Action.Builder(android.R.drawable.ic_menu_close_clear_cancel,"Stop",action(STOP,4)).build())
            .setStyle(new Notification.MediaStyle().setMediaSession(session.getSessionToken()).setShowActionsInCompactView(0,1,2)).build();
    }
    private void stopExplicitRecitation(){
        if(destroyed||stopped)return;
        // A user Stop also revokes Play checks still waiting in another Activity. Natural
        // completion and decoder failures only stop the playback owned by this service.
        app.cancelPendingRecitationPlayback();stopRecitation();
    }
    private void stopRecitation(){
        // stopSelf() schedules service destruction. Revoke callbacks and release audio now,
        // so an already queued prepared/focus callback cannot play during that interval.
        stopped=true;
        generation++;mediaCommandGeneration++;resumeAfterTransientFocusLoss=false;
        app.recitationDownloads.cancelPlaybackFetch();
        if(pending!=null){pending.cancel(true);pending=null;}
        releasePlayer();abandonFocus();buffering=false;paused=true;
        clearPlaybackUi();
        stopSelf();
    }
    private void clearPlaybackUi(){
        if(!app.recitationActive&&!app.recitationPaused&&!app.recitationBuffering&&app.recitationLabel.isEmpty())return;
        app.recitationActive=false;app.recitationPaused=false;app.recitationBuffering=false;app.recitationLabel="";
        app.main.post(app.recitationChanged);
    }
    private void fail(String message){android.widget.Toast.makeText(this,message,android.widget.Toast.LENGTH_LONG).show();stopRecitation();}
    private void abandonFocus(){if(audio!=null&&focus!=null)try{audio.abandonAudioFocusRequest(focus);}catch(RuntimeException ignored){}}
    private void releasePlayer(){MediaPlayer old=player;player=null;if(old!=null)try{old.release();}catch(RuntimeException ignored){}}
    @Override public void onDestroy(){destroyed=true;generation++;mediaCommandGeneration++;buffering=false;app.recitationDownloads.cancelPlaybackFetch();if(pending!=null)pending.cancel(true);main.removeCallbacksAndMessages(null);if(noisyReceiverRegistered){unregisterReceiver(noisy);noisyReceiverRegistered=false;}releasePlayer();abandonFocus();if(session!=null){session.setActive(false);session.release();}clearPlaybackUi();super.onDestroy();}
    @Override public IBinder onBind(Intent intent){return null;}
}

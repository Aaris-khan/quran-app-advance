package com.aaris.quran;

import android.app.*;
import android.content.*;
import android.media.*;
import android.media.session.*;
import android.os.*;
import com.aaris.quran.core.Ayah;
import java.io.File;
import java.io.FileInputStream;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;

/** Whole-ayah playback with one owner, audio focus and Android background controls. */
public final class RecitationService extends Service {
    static final String PLAY="recitation.play",PAUSE="recitation.pause",NEXT="recitation.next",PREVIOUS="recitation.previous",STOP="recitation.stop";
    static final String RESTART_CURRENT="recitation.restart_current";
    // Notification/reader PAUSE is a play/pause toggle; microphone startup needs an idempotent pause.
    static final String PAUSE_ONLY="recitation.pause_only";
    private static final String PLAYBACK_GENERATION="recitation.playback_generation";
    static final String OPEN_READER="recitation.open_reader",OPEN_SURAH="recitation.open_surah",OPEN_AYAH="recitation.open_ayah";
    private QuranApp app;private MediaPlayer player;private MediaSession session;private AudioManager audio;private AudioFocusRequest focus;
    private final Handler main=new Handler(Looper.getMainLooper());private Future<?> pending;private int generation,mediaCommandGeneration;private boolean destroyed,resumeAfterTransientFocusLoss,noisyReceiverRegistered;
    private int surah=1,ayah=1,repeatCompleted;private boolean paused,buffering;private String reciter;
    private ListeningMode mode=ListeningMode.ARABIC;
    private ListeningMode.Phase phase=ListeningMode.Phase.ARABIC;
    private UrduAudio.Track continuousTrack;
    private int firstInStream;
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
            if(RESTART_CURRENT.equals(action)){
                // The playback clock may have crossed a boundary since the last UI update.
                // A queued settings change must never revive a paused or finished session.
                if(stopped||paused||!app.recitationActive)return;
                syncContinuousPosition();
                app.prepareExplicitRecitationPlayback();
                selectAudio();resetRepeat();play();
            }else if(PLAY.equals(action)){
                app.prepareExplicitRecitationPlayback();
                surah=Math.max(1,Math.min(114,intent.getIntExtra("surah",1)));
                ayah=Math.max(1,Math.min(app.content.surah(surah).count,intent.getIntExtra("ayah",1)));
                selectAudio();resetRepeat();play();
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
    private void selectAudio(){
        SharedPreferences prefs=getSharedPreferences("recitation",0);
        reciter=RecitationDownloads.valid(prefs.getString("reciter",RecitationDownloads.IDS[0]));
        mode=ListeningMode.from(prefs.getString("listeningMode",""));
    }
    private Future<?> prefetch;
    private void cancelTransfers(){
        if(prefetch!=null){prefetch.cancel(true);prefetch=null;}
        if(pending!=null){pending.cancel(true);pending=null;}
        app.recitationDownloads.cancelPlaybackFetch();
    }
    private ListeningMode.After afterClip(){
        return mode.completed(phase,repeatCompleted,repeatPreference(),continuousPreference(),
                ayah==app.content.surah(surah).count);
    }
    private void preloadNextClip(){
        // Urdu-only playback already owns the whole Surah. Let the repeat/continuous
        // policy decide whether this clip will actually lead to a new recording.
        if(mode==ListeningMode.TRANSLATION)return;
        ListeningMode.After next=afterClip();
        if(next!=ListeningMode.After.TRANSLATE&&next!=ListeningMode.After.ADVANCE)return;
        boolean translation=next==ListeningMode.After.TRANSLATE;
        int chapter=surah,verse=ayah+1;
        String voice=reciter;
        String key=translation?ListeningMode.TRANSLATION.downloadKey(voice):voice;
        if(app.recitationDownloads.markedCompleteState(key,chapter,app.content.surah(chapter).count)>0)return;
        // The same worker handles playback and its one pending successor. An automatic
        // handover queues behind the transfer and reuses the verified file.
        try{
            prefetch=app.recitationWorker.submit(()->{
                try{
                    if(translation)app.recitationDownloads.obtainUrdu(chapter);
                    else{
                        Ayah upcoming=app.content.ayah("Q:"+chapter+":"+verse);
                        if(upcoming!=null)app.recitationDownloads.obtain(voice,upcoming);
                    }
                }catch(Exception ignored){/* The foreground request retries and reports errors. */}
            });
        }catch(RejectedExecutionException ignored){/* Playback can still request the track. */}
    }
    private void play(){play(false);}
    private void play(boolean continuePrefetch){
        stopped=false;
        resumeAfterTransientFocusLoss=false;
        int token=++generation;
        playbackGeneration=app.recitationPlaybackGeneration();
        if(!continuePrefetch)cancelTransfers();
        releasePlayer();
        paused=false;buffering=true;app.recitationActive=true;
        if(app.audio!=null)app.audio.stop();
        Ayah record=app.content.ayah("Q:"+surah+":"+ayah);
        if(record==null){stopRecitation();return;}
        update();
        String voice=reciter;
        boolean translation=phase==ListeningMode.Phase.TRANSLATION;
        boolean continuous=mode.uninterrupted(repeatPreference(),continuousPreference());
        pending=null;
        try{
            pending=app.recitationWorker.submit(()->{
                try{
                    OfflineOpus.Clip bundled=app.recitationDownloads.offlineClip(voice,translation,record);
                    if(bundled!=null){
                        main.post(()->prepare(token,bundled,null,0,0,null));
                        return;
                    }
                    UrduAudio.Track track=translation?app.recitationDownloads.obtainUrdu(record.surah):null;
                    File source=translation?track.file:app.recitationDownloads.obtain(voice,record);
                    File file=translation?source:ReviewedRecitation.playback(source,app.recitationDownloads,app.content,voice,record);
                    long start=translation?track.start(record.number):RecitationDownloads.recitationStart(voice,record,file);
                    long length=translation?track.length(record.number,continuous):file.length()-start;
                    main.post(()->prepare(token,null,file,start,length,continuous?track:null));
                }catch(Exception e){
                    main.post(()->{if(ownsPlayback(token))fail(translation?
                            "Urdu audio unavailable. Check storage or retry the Surah download.":
                            app.recitationDownloads.included("ar.alafasy")&&!"ar.alafasy".equals(voice)?
                            "This reciter is unavailable. Choose Alafasy to listen offline.":
                            "Recitation unavailable. Check your connection or download the reciter’s audio.");});
                }
            });
        }catch(RejectedExecutionException rejected){fail("Audio could not start");}
    }
    private void prepare(int token,OfflineOpus.Clip bundled,File file,long start,long length,UrduAudio.Track streamTrack){
        if(!ownsPlayback(token))return;
        try{
            if(audio.requestAudioFocus(focus)!=AudioManager.AUDIOFOCUS_REQUEST_GRANTED){fail("Audio focus unavailable");return;}
            MediaPlayer next=new MediaPlayer();player=next;
            next.setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build());
            if(bundled!=null)bundled.bind(next);
            else if(phase==ListeningMode.Phase.ARABIC&&start==0)next.setDataSource(file.getAbsolutePath());
            else{
                // Android duplicates the descriptor. A precise byte limit protects the next ayah
                // even if the main thread is busy or the device is asleep.
                try(FileInputStream stream=new FileInputStream(file)){
                    next.setDataSource(stream.getFD(),start,length);
                }
                if(streamTrack!=null){continuousTrack=streamTrack;firstInStream=ayah;}
            }
            next.setOnPreparedListener(p->{
                if(!ownsPlayback(token)||player!=p)return;
                try{p.start();}catch(RuntimeException failure){fail("Audio could not play");return;}
                buffering=false;paused=false;update();startTracking();preloadNextClip();
            });
            next.setOnErrorListener((p,what,extra)->{
                if(ownsPlayback(token)&&player==p)fail("Audio could not play");
                return true;
            });
            next.setOnCompletionListener(p->{
                if(!ownsPlayback(token)||player!=p||paused)return;
                if(continuousTrack!=null){stopRecitation();return;}
                switch(afterClip()){
                    case TRANSLATE:phase=ListeningMode.Phase.TRANSLATION;play(true);break;
                    case REPEAT:repeatCompleted++;phase=mode.first();play();break;
                    case ADVANCE:ayah++;resetRepeat();play(true);break;
                    default:stopRecitation();
                }
            });
            next.prepareAsync();
        }catch(Exception e){fail("Audio could not play");}
    }
    private final Runnable trackPosition=new Runnable(){
        @Override public void run(){
            if(continuousTrack==null||player==null||paused||buffering||!ownsPlayback(generation))return;
            if(syncContinuousPosition())update();
            main.postDelayed(this,100);
        }
    };
    // A transport tap can arrive just after a cue and before the next display tick.
    private boolean syncContinuousPosition(){
        return ownsPlayback(generation)&&readContinuousPosition();
    }
    private boolean readContinuousPosition(){
        if(continuousTrack==null||player==null||paused||buffering)return false;
        int current;
        try{current=continuousTrack.ayahAt(firstInStream,player.getCurrentPosition());}
        catch(IllegalStateException ended){return false;}
        if(current<=ayah)return false;
        ayah=current;
        return true;
    }
    private void startTracking(){
        main.removeCallbacks(trackPosition);
        if(continuousTrack!=null)main.post(trackPosition);
    }
    private int repeatPreference(){return Math.max(1,Math.min(5,getSharedPreferences("recitation",0).getInt("repeat",1)));}
    private boolean continuousPreference(){return getSharedPreferences("recitation",0).getBoolean("continuous",true);}
    private void resetRepeat(){repeatCompleted=0;phase=mode.first();}
    private String label(){String name=app!=null&&app.content!=null?app.content.surah(surah).name:"Surah "+surah;return (phase==ListeningMode.Phase.TRANSLATION?"Urdu translation":RecitationDownloads.NAMES[RecitationDownloads.index(reciter)])+" · "+name+" · "+surah+":"+ayah;}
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
    private void move(int delta){
        boolean advanced=syncContinuousPosition();
        if(step(delta)){app.prepareExplicitRecitationPlayback();selectAudio();resetRepeat();play();}
        else if(advanced)update();
    }
    private void pause(){
        if(stopped||destroyed)return;
        resumeAfterTransientFocusLoss=false;
        // Repeated microphone/media pause commands must preserve an already paused player's
        // position. They still revoke automatic resume after a transient focus interruption.
        if(paused){abandonFocus();update();return;}
        pausePlayback(true);
    }
    private void pausePlayback(boolean releaseFocus){
        main.removeCallbacks(trackPosition);
        cancelTransfers();
        boolean retained=false;
        if(player!=null)try{
            if(player.isPlaying()){player.pause();retained=true;}
        }catch(IllegalStateException ended){/* Release a decoder that cannot pause. */}
        // Mic has already cancelled queued Play callbacks. Take one synchronous
        // snapshot of the attached decoder at rest before publishing PAUSED.
        readContinuousPosition();
        if(!retained){generation++;releasePlayer();}
        buffering=false;paused=true;update();if(releaseFocus)abandonFocus();
    }
    private void resume(){
        // Headsets can repeat Play while a clip is still being fetched
        // or prepared. Only its accepted onPrepared may publish PLAYING.
        if(app.recitationActive&&!paused&&playbackGeneration==app.recitationPlaybackGeneration())return;
        resumeAfterTransientFocusLoss=false;
        playbackGeneration=app.recitationPlaybackGeneration();
        ListeningMode previousMode=mode;String previousVoice=reciter;
        selectAudio();
        if(mode!=previousMode||(mode!=ListeningMode.TRANSLATION&&!reciter.equals(previousVoice))
                ||continuousTrack!=null&&!mode.uninterrupted(repeatPreference(),continuousPreference())){
            resetRepeat();play();return;
        }
        if(player!=null)try{
            if(audio.requestAudioFocus(focus)!=AudioManager.AUDIOFOCUS_REQUEST_GRANTED){buffering=false;paused=true;update();return;}
            buffering=false;player.start();paused=false;update();startTracking();preloadNextClip();return;
        }catch(IllegalStateException ignored){}
        play();
    }
    private void update(){
        String location=label();
        String message=buffering?"Loading · "+location:paused?"Paused · "+location:location;
        app.recitationSurah=surah;app.recitationAyah=ayah;
        app.recitationTranslation=phase==ListeningMode.Phase.TRANSLATION;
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
        cancelTransfers();
        releasePlayer();abandonFocus();buffering=false;paused=true;
        clearPlaybackUi();
        stopSelf();
    }
    private void clearPlaybackUi(){
        if(!app.recitationActive&&!app.recitationPaused&&!app.recitationBuffering&&app.recitationLabel.isEmpty())return;
        app.recitationActive=false;app.recitationTranslation=false;app.recitationPaused=false;app.recitationBuffering=false;app.recitationLabel="";
        app.main.post(app.recitationChanged);
    }
    private void fail(String message){android.widget.Toast.makeText(this,message,android.widget.Toast.LENGTH_LONG).show();stopRecitation();}
    private void abandonFocus(){if(audio!=null&&focus!=null)try{audio.abandonAudioFocusRequest(focus);}catch(RuntimeException ignored){}}
    private void releasePlayer(){main.removeCallbacks(trackPosition);continuousTrack=null;MediaPlayer old=player;player=null;if(old!=null)try{old.release();}catch(RuntimeException ignored){}}
    @Override public void onDestroy(){destroyed=true;generation++;mediaCommandGeneration++;buffering=false;cancelTransfers();main.removeCallbacksAndMessages(null);if(noisyReceiverRegistered){unregisterReceiver(noisy);noisyReceiverRegistered=false;}releasePlayer();abandonFocus();if(session!=null){session.setActive(false);session.release();}clearPlaybackUi();super.onDestroy();}
    @Override public IBinder onBind(Intent intent){return null;}
}

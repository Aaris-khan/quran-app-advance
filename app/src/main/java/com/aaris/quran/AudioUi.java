package com.aaris.quran;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.*;
import android.os.Build;
import android.os.SystemClock;
import android.view.*;
import android.widget.*;
import static com.aaris.quran.Glass.*;

/** Shared labels and controls for the reader, mini-player and expanded sheet. */
final class AudioUi {
    private final String language;

    AudioUi(String language){this.language=language;}
    String label(String en,String hi,String ur){
        return "hi".equals(language)?hi:"ur".equals(language)?ur:en;
    }
    int direction(){return "ur".equals(language)?View.LAYOUT_DIRECTION_RTL:View.LAYOUT_DIRECTION_LTR;}
    String title(){return label("Recitation & audio","तिलावत और ऑडियो","تلاوت اور آڈیو");}
    String stop(){return label("Stop recitation","तिलावत बंद करें","تلاوت بند کریں");}
    String mode(ListeningMode mode){
        if(mode==ListeningMode.ARABIC)return label("Arabic","अरबी","عربی");
        if(mode==ListeningMode.TRANSLATION)return label("Urdu","उर्दू","اردو");
        return label("Arabic + Urdu","अरबी + उर्दू","عربی + اردو");
    }
    String status(PlaybackState state){
        switch(state){
            case PLAYING:return label("Playing","जारी है","جاری ہے");
            case PAUSED:return label("Paused","रुकी है","موقوف");
            case LOADING:return label("Loading","लोड हो रहा है","لوڈ ہو رہا ہے");
            default:return "";
        }
    }
    static int accent(){return Appearance.readable(appearance.accent,appearance.effectiveSurface());}
    static int onAccent(){return Appearance.readable(Color.WHITE,accent());}
    static int tint(float amount){return Appearance.mix(appearance.effectiveSurface(),accent(),amount);}

    static void describe(View button,String action){
        button.setContentDescription(action);
        button.setTooltipText(action);
    }
    static FrameLayout icon(Context context,String type,String action,boolean primary,Runnable click){
        FrameLayout button=new FrameLayout(context);
        describe(button,action);
        button.setFocusable(true);
        int size=dp(context,primary?26:23);
        Icon glyph=new Icon(context,type);
        glyph.color=primary?onAccent():accent();
        glyph.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        button.addView(glyph,new FrameLayout.LayoutParams(size,size,Gravity.CENTER));
        button.setBackground(roundedTouch(context,primary?accent():Color.TRANSPARENT,Color.TRANSPARENT,32));
        button.setOnClickListener(v->{v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);click.run();});
        return motion(button);
    }
    void bindToggle(FrameLayout button,PlaybackState state){
        boolean paused=state==PlaybackState.PAUSED;
        ((Icon)button.getChildAt(0)).setType(paused?"play":"pause");
        describe(button,paused?label("Resume recitation","तिलावत जारी रखें","تلاوت جاری رکھیں"):
            label("Pause recitation","तिलावत रोकें","تلاوت روکیں"));
        button.setSelected(!paused);
        if(Build.VERSION.SDK_INT>=30)button.setStateDescription(status(state));
    }

    /** The number is a start point. Once active it opens details, leaving transport to the player. */
    final class AyahPill extends LinearLayout {
        private final String address;
        private final TextView number;
        private final Wave wave;
        private PlaybackState state;

        AyahPill(Context context,String address,Runnable play,Runnable details){
            super(context);
            this.address=address;
            setGravity(Gravity.CENTER);
            setFocusable(true);
            setMinimumHeight(dp(context,48));
            setMinimumWidth(dp(context,64));
            LinearLayout badge=row(context);
            pad(badge,12,5);
            badge.setGravity(Gravity.CENTER);
            badge.setMinimumHeight(dp(context,32));
            wave=new Wave(context);
            LayoutParams waveSize=new LayoutParams(dp(context,16),dp(context,16));
            waveSize.setMarginEnd(dp(context,7));
            badge.addView(wave,waveSize);
            number=text(context,address,14,accent());
            number.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));
            number.setTextDirection(TEXT_DIRECTION_LTR);
            badge.addView(number);
            addView(badge);
            setOnClickListener(v->{
                performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                if(state==PlaybackState.IDLE)play.run();else details.run();
            });
            motion(this);
            bind(PlaybackState.IDLE);
        }

        void bind(PlaybackState value){
            if(state==value)return;
            state=value;
            boolean current=value!=PlaybackState.IDLE;
            setSelected(current);
            wave.setVisibility(current?VISIBLE:GONE);
            wave.moving=value==PlaybackState.PLAYING;
            wave.invalidate();
            int fill=current?accent():tint(.08f);
            number.setTextColor(current?onAccent():Appearance.readable(accent(),fill));
            getChildAt(0).setBackground(roundedTouch(getContext(),fill,Color.TRANSPARENT,28));
            String action=current?title()+" · "+address:label("Listen from "+address,address+" से सुनें",address+" سے سنیں");
            describe(this,action);
            if(Build.VERSION.SDK_INT>=30)setStateDescription(current?status(value):null);
        }
    }

    private static final class Wave extends View {
        final Paint ink=new Paint(Paint.ANTI_ALIAS_FLAG);
        boolean moving;
        Wave(Context context){
            super(context);
            ink.setStrokeCap(Paint.Cap.ROUND);
            ink.setColor(onAccent());
            ink.setStrokeWidth(dp(context,2));
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }
        @Override protected void onDraw(Canvas canvas){
            boolean animate=moving&&!appearance.reducedEffects&&ValueAnimator.areAnimatorsEnabled();
            float middle=getHeight()/2f;
            double tick=animate?SystemClock.uptimeMillis()*.008:0;
            for(int i=0;i<4;i++){
                float x=(i+.5f)*getWidth()/4;
                float h=middle*(float)(.24+.54*Math.abs(Math.sin(tick+i*1.1)));
                canvas.drawLine(x,middle-h,x,middle+h,ink);
            }
            if(animate)postInvalidateOnAnimation();
        }
    }
}

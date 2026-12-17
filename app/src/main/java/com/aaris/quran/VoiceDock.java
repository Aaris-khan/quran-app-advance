package com.aaris.quran;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.text.TextUtils;
import android.text.method.TransformationMethod;
import android.view.Gravity;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import static com.aaris.quran.Glass.*;

/** One quiet, accessible microphone control; input level never changes text geometry. */
final class VoiceDock extends LinearLayout {
    private final LinearLayout statusPanel;
    private final TextView status,heard;
    private final FrameLayout button;
    private final Glass.Icon icon;
    private final InputLevel level;
    private final Paint positionPaint=new Paint(Paint.ANTI_ALIAS_FLAG);
    private int word,wordCount,trackInk,positionInk;
    private boolean highContrast,micEnabled,following,finalTranscript;
    private int backgroundVersion=Glass.appearanceVersion();
    private String transcript="",anchor="",fullDetail="";
    private PersistentVoiceController.State state=PersistentVoiceController.State.OFF;

    VoiceDock(Context context,Runnable toggle,Runnable options) {
        super(context);setOrientation(HORIZONTAL);setGravity(Gravity.CENTER_VERTICAL);
        setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        statusPanel=new LinearLayout(context);statusPanel.setOrientation(VERTICAL);
        statusPanel.setPadding(dp(context,12),dp(context,8),dp(context,12),dp(context,8));
        statusPanel.setBackground(new Surface(context,Surface.Kind.PANEL,false));
        statusPanel.setMinimumHeight(dp(context,48));statusPanel.setGravity(Gravity.CENTER_VERTICAL);
        status=Glass.text(context,"",13,MUTED);status.setMaxLines(3);
        status.setEllipsize(TextUtils.TruncateAt.END);
        status.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));
        status.setGravity(Gravity.CENTER_VERTICAL);
        statusPanel.setFocusable(true);statusPanel.setOnClickListener(v->options.run());
        statusPanel.setContentDescription("Voice options");
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        statusPanel.setAccessibilityDelegate(new View.AccessibilityDelegate(){
            @Override public void onInitializeAccessibilityNodeInfo(View host,AccessibilityNodeInfo info){
                super.onInitializeAccessibilityNodeInfo(host,info);info.setClassName(Button.class.getName());
            }
        });
        statusPanel.addView(status,new LinearLayout.LayoutParams(-1,-2));
        positionPaint.setStrokeWidth(dp(context,2));
        positionPaint.setStrokeCap(Paint.Cap.ROUND);
        heard=Glass.text(context,"",13,INK);heard.setMaxLines(2);
        heard.setEllipsize(TextUtils.TruncateAt.END);
        heard.setTextDirection(View.TEXT_DIRECTION_FIRST_STRONG);
        heard.setPadding(0,dp(context,2),0,0);
        // Repeated partials must not make TalkBack speak over the user's recitation.
        // The current heard text is available on demand in Voice options instead.
        heard.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_NONE);
        heard.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        statusPanel.addView(heard,new LinearLayout.LayoutParams(-1,-2));
        LayoutParams labelSize=new LayoutParams(-2,-2);labelSize.setMarginEnd(dp(context,8));addView(statusPanel,labelSize);
        button=new FrameLayout(context){
            @Override public CharSequence getAccessibilityClassName(){return Button.class.getName();}
            @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info){
                super.onInitializeAccessibilityNodeInfo(info);
                info.addAction(new AccessibilityNodeInfo.AccessibilityAction(AccessibilityNodeInfo.ACTION_LONG_CLICK,"Voice options"));
            }
        };
        button.setBackground(Glass.touch(context,Surface.Kind.PRIMARY,false));
        icon=new Glass.Icon(context,"mic");icon.color=Glass.appearance.buttonInk();
        icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        button.addView(icon,new FrameLayout.LayoutParams(dp(context,26),dp(context,26),Gravity.CENTER));
        level=new InputLevel(context);level.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        FrameLayout.LayoutParams meterSize=new FrameLayout.LayoutParams(dp(context,30),dp(context,7),Gravity.BOTTOM|Gravity.CENTER_HORIZONTAL);
        meterSize.bottomMargin=dp(context,5);button.addView(level,meterSize);
        button.setFocusable(true);button.setClickable(true);button.setOnClickListener(v->toggle.run());
        button.setOnLongClickListener(v->{options.run();return true;});
        addView(button,new LayoutParams(dp(context,56),dp(context,56)));
        update(false,false,PersistentVoiceController.State.OFF,"");
    }

    /** The caller refreshes this when its appearance/high-contrast setting changes. */
    void setHighContrast(boolean value){
        // A recognition state change should leave the existing ripple and
        // panel in place, including while a finger is on the stop button.
        if(highContrast==value&&backgroundVersion==Glass.appearanceVersion())return;
        highContrast=value;
        backgroundVersion=Glass.appearanceVersion();
        statusPanel.setBackground(new Surface(getContext(),Surface.Kind.PANEL,value));
        refreshButton();
        refreshInk();
        if(value)icon.setAlpha(1f);
    }

    @Override protected void onMeasure(int widthMeasureSpec,int heightMeasureSpec){
        int available=MeasureSpec.getMode(widthMeasureSpec)==MeasureSpec.UNSPECIFIED
            ?dp(getContext(),getResources().getConfiguration().screenWidthDp):MeasureSpec.getSize(widthMeasureSpec);
        // Leave a readable outer gutter as well as the fixed, always-reachable 56dp button.
        int maximum=Math.max(0,Math.min(dp(getContext(),260),available-getPaddingLeft()-getPaddingRight()-dp(getContext(),80)));
        int textWidth=Math.max(0,maximum-statusPanel.getPaddingLeft()-statusPanel.getPaddingRight());
        if(status.getMaxWidth()!=textWidth)status.setMaxWidth(textWidth);
        if(heard.getMaxWidth()!=textWidth){
            // Do not slide the label sideways on each new partial either.
            heard.setWidth(textWidth);
            // Recompute the visible tail on rotation or font/viewport changes.
            heard.setTransformationMethod(new HeardPreview(textWidth));
        }
        super.onMeasure(widthMeasureSpec,heightMeasureSpec);
    }

    /** Preserve the full labelled value for Voice options. On a small screen,
     * end ellipsis otherwise hides every new word as the utterance grows. */
    private final class HeardPreview implements TransformationMethod {
        private final int width;
        HeardPreview(int width){this.width=width;}
        @Override public CharSequence getTransformation(CharSequence source,View view){
            if(width<=0||TextUtils.isEmpty(source))return source;
            String label=finalTranscript?"Heard":state==PersistentVoiceController.State.PROCESSING?"Checking":"Hearing";
            if(!anchor.isEmpty())label=anchor+" · "+label;
            if(word>0){
                String full=label+" · "+word+"/"+wordCount;
                if(heard.getPaint().measureText(full)<=width)label=full;
            }
            CharSequence title=TextUtils.ellipsize(label,heard.getPaint(),width,TextUtils.TruncateAt.END);
            CharSequence recent=TextUtils.ellipsize(transcript,heard.getPaint(),width,TextUtils.TruncateAt.START);
            return title+"\n"+recent;
        }
        @Override public void onFocusChanged(View view,CharSequence source,boolean focused,int direction,Rect previous){}
    }

    void update(boolean enabled,boolean follow,PersistentVoiceController.State state,String detail) {
        boolean toggle = enabled != micEnabled;
        micEnabled=enabled;following=follow;this.state=state;
        if (toggle) refreshButton();
        icon.type=enabled?"stop":"mic";refreshInk();icon.setAlpha(1f);icon.invalidate();
        String purpose=follow?"voice follow":"voice search";
        String summary=stateLabel(state,follow);
        fullDetail=detail==null||detail.trim().isEmpty()?summary:detail.trim();
        String action=enabled?"Stop microphone":"Start "+purpose;
        button.setContentDescription(action+(Build.VERSION.SDK_INT<30?". "+summary:"")+". Hold for language and voice options");
        if(Build.VERSION.SDK_INT>=30)button.setStateDescription(summary);
        button.setTooltipText(enabled?"Stop microphone":"Start "+purpose+" · Hold for options");
        button.setSelected(enabled);
        boolean notice=enabled||state==PersistentVoiceController.State.UNAVAILABLE;
        statusPanel.setVisibility(notice?View.VISIBLE:View.GONE);
        boolean explain=state==PersistentVoiceController.State.UNAVAILABLE||state==PersistentVoiceController.State.RETRYING;
        CharSequence label=notice?(explain?fullDetail:summary):"";
        if(!TextUtils.equals(status.getText(),label))status.setText(label);
        status.setContentDescription(fullDetail);
        status.setTooltipText(fullDetail);
        button.setAlpha(1f);
        level.setActive(enabled&&(state==PersistentVoiceController.State.LISTENING||state==PersistentVoiceController.State.HEARING));
        if(!enabled){transcript="";anchor="";word=wordCount=0;}
        renderTranscript();
    }

    /** Recognition text is a separately labelled preview, never inserted in scripture. */
    void transcript(String value,boolean isFinal,String sourceAnchor){
        transcript(value,isFinal,sourceAnchor,0,0);
    }

    void transcript(String value,boolean isFinal,String sourceAnchor,int current,int count){
        String text=value==null?"":value,source=sourceAnchor==null?"":sourceAnchor;
        // This is the highlighted word's position in the original Arabic,
        // independent of how many words the provider returned or omitted.
        if(!micEnabled||!following||source.isEmpty()||text.isEmpty()||count<12||current<1||current>count)
            current=count=0;
        if(finalTranscript==isFinal&&transcript.equals(text)&&anchor.equals(source)
                &&current==word&&count==wordCount)return;
        transcript=text;finalTranscript=isFinal;anchor=source;
        word=current;wordCount=count;
        renderTranscript();
        invalidate();
    }

    @Override protected void dispatchDraw(Canvas canvas){
        super.dispatchDraw(canvas);
        if(word<=0||heard.getVisibility()!=VISIBLE||status.getVisibility()!=GONE)return;
        float left=statusPanel.getLeft()+statusPanel.getPaddingLeft();
        float right=statusPanel.getRight()-statusPanel.getPaddingRight();
        float y=statusPanel.getBottom()-dp(getContext(),6);
        if(right<=left)return;
        positionPaint.setColor(trackInk);
        canvas.drawLine(left,y,right,y,positionPaint);
        positionPaint.setColor(positionInk);
        canvas.drawLine(right-(right-left)*word/wordCount,y,right,y,positionPaint);
    }

    private void renderTranscript(){
        boolean show=micEnabled&&following&&!transcript.isEmpty();
        // The caption already names the mic state and current ayah. Give
        // those two lines a stable footprint instead of stacking a duplicate
        // status above them. Retry and permission messages keep their own row.
        boolean checking=state==PersistentVoiceController.State.PROCESSING;
        boolean compact=show&&(state==PersistentVoiceController.State.HEARING
            ||state==PersistentVoiceController.State.LISTENING||checking);
        status.setVisibility(compact?View.GONE:View.VISIBLE);
        String caption=show?(finalTranscript?"Heard: ":checking?"Checking: ":"Hearing: ")+transcript:"";
        if(show&&!anchor.isEmpty())caption="Reader "+anchor+(word>0?" · "+word+"/"+wordCount:"")+" · "+caption;
        if(!TextUtils.equals(heard.getText(),caption))heard.setText(caption);
        heard.setVisibility(show?View.VISIBLE:View.GONE);
        // Keep the focusable options control stable during partials as well: changing
        // its description can otherwise speak over recitation even without a live region.
        String description=fullDetail+". Open voice options for details and recognized words.";
        if(!TextUtils.equals(statusPanel.getContentDescription(),description))statusPanel.setContentDescription(description);
        statusPanel.setTooltipText(description);
    }

    private void refreshButton() {
        if (!micEnabled) {
            button.setBackground(Glass.touch(getContext(),Surface.Kind.PRIMARY,highContrast));
            return;
        }
        // Use a stable filled stop control, including between phrases.
        // Only the meter changes during capture.
        GradientDrawable shape = new GradientDrawable();
        shape.setCornerRadius(dp(getContext(), Glass.appearance.corners));
        shape.setColor(Glass.appearance.accent);
        int ripple = Appearance.readable(0xffffffff, Glass.appearance.accent);
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33000000 | (ripple & 0xffffff)), shape, null));
    }

    private void refreshInk(){
        status.setTextColor(highContrast?INK:MUTED);
        heard.setTextColor(INK);
        int surface=Glass.appearance.effectiveSurface();
        positionInk=highContrast?INK:Appearance.readable(Glass.appearance.accent,surface);
        trackInk=Appearance.mix(surface,positionInk,.18f);
        int fill=micEnabled?Glass.appearance.accent:Appearance.mix(Glass.appearance.buttonSurface(),Glass.appearance.accent,.15f);
        icon.color=micEnabled?Appearance.readable(0xffffffff,fill):Glass.appearance.buttonInk();
        if(highContrast)icon.color=Appearance.readable(icon.color,fill);
        level.ink=icon.color;level.invalidate();
        icon.invalidate();
    }

    private static String stateLabel(PersistentVoiceController.State state,boolean follow){
        switch(state){
            case STARTING:return "Starting microphone…";
            case LISTENING:return follow?"Listening to Arabic":"Listening for search";
            case HEARING:return "Hearing you…";
            case PROCESSING:return "Recognizing your phrase…";
            case RETRYING:return "Preparing to listen again…";
            case SUSPENDED:return "Microphone paused";
            case UNAVAILABLE:return "Microphone unavailable · Tap for details";
            default:return "Microphone off";
        }
    }

    void level(float value){level.offer(value);}

    /** A bounded input meter driven by the active microphone path or the provider RMS callback. */
    private static final class InputLevel extends View {
        private static final float[] WEIGHTS={.45f,.75f,1f,.75f,.45f};
        private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Runnable stale=()->{amount=0f;invalidate();};
        private boolean active;
        private float amount;
        private int ink;
        InputLevel(Context context){super(context);}
        void setActive(boolean value){
            active=value;setVisibility(value?View.VISIBLE:View.INVISIBLE);
            if(!value){removeCallbacks(stale);amount=0f;invalidate();}
        }
        void offer(float value){
            if(!active)return;
            float bounded=Float.isNaN(value)?0f:Math.max(0f,Math.min(1f,value));
            amount+=(bounded-amount)*(bounded>amount?.8f:.4f);
            removeCallbacks(stale);postDelayed(stale,350L);invalidate();
        }
        @Override protected void onDetachedFromWindow(){removeCallbacks(stale);amount=0f;super.onDetachedFromWindow();}
        @Override protected void onDraw(Canvas canvas){
            super.onDraw(canvas);paint.setColor(ink);
            float step=getWidth()/5f,bar=step*.55f,mid=getHeight()/2f;
            for(int i=0;i<5;i++){
                float height=Math.max(1f,getHeight()*(.2f+.8f*amount*WEIGHTS[i]));
                float left=i*step+(step-bar)/2f;
                canvas.drawRoundRect(left,mid-height/2f,left+bar,mid+height/2f,bar/2f,bar/2f,paint);
            }
        }
    }
}

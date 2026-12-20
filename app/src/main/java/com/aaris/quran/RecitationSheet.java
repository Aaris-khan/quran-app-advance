package com.aaris.quran;

import android.app.Dialog;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.view.*;
import com.aaris.quran.Glass.Surface;
import android.widget.*;
import com.aaris.quran.core.Ayah;
import java.util.Locale;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import static com.aaris.quran.Glass.*;
import static com.aaris.quran.AudioUi.*;

/** One live panel. Changing a setting never dismisses it or loses the requested starting ayah. */
final class RecitationSheet extends Dialog {
    private final MainActivity host;
    private final QuranApp app;
    private final AudioUi copy;
    private final SharedPreferences prefs;
    private Ayah target;
    private final boolean followCurrent;
    private final Consumer<String> command;
    private final LinearLayout player, timeline, modes;
    private final TextView status, title, hint, speed, repeat, listen, elapsed, duration;
    private final FrameLayout previous,toggle,next;
    private final SeekBar seek;
    private RecitationService.Timeline drag;
    private final Runnable tick=this::updatePosition;
    private final SharedPreferences.OnSharedPreferenceChangeListener settings=(prefs,key)->refreshOptions();
    private final boolean stack;

    RecitationSheet(MainActivity host,AudioUi copy,Ayah target,Consumer<String> command,
                    Consumer<Ayah> start,BiConsumer<Integer,Integer> open){
        super(host);
        this.host=host;
        this.app=(QuranApp)host.getApplication();
        this.copy=copy;
        this.target=target;
        this.command=command;
        followCurrent=matches();
        prefs=host.getSharedPreferences("recitation",0);
        float scale=host.getResources().getConfiguration().fontScale;
        int width=host.getResources().getConfiguration().screenWidthDp;
        boolean compact=host.getResources().getConfiguration().screenHeightDp<=640;
        int bottomSpace=d(compact?10:14);
        stack=scale>1.3f||width<310||width<350&&scale>1.12f;
        requestWindowFeature(Window.FEATURE_NO_TITLE);

        // Limit measurement on every layout, including mode changes and split-screen resizing.
        LinearLayout sheet=new LinearLayout(host){
            @Override protected void onMeasure(int w,int h){
                int available=MeasureSpec.getSize(h);
                int limit=(int)(getResources().getDisplayMetrics().heightPixels*(compact?.96f:.92f));
                if(available>0)limit=Math.min(limit,available);
                super.onMeasure(w,MeasureSpec.makeMeasureSpec(limit,MeasureSpec.AT_MOST));
            }
        };
        sheet.setOrientation(LinearLayout.VERTICAL);
        sheet.setLayoutDirection(copy.direction());
        sheet.setBackground(new Surface(host,Surface.Kind.SHEET,true));
        int side=d(width<350?14:20);
        sheet.setPadding(side,0,side,bottomSpace);
        sheet.setOnApplyWindowInsetsListener((v,insets)->{
            int left,right,bottom;
            if(Build.VERSION.SDK_INT>=30){
                android.graphics.Insets safe=insets.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout());
                left=safe.left;right=safe.right;bottom=safe.bottom;
            }else{
                left=insets.getSystemWindowInsetLeft();right=insets.getSystemWindowInsetRight();bottom=insets.getSystemWindowInsetBottom();
            }
            v.setPadding(side+left,0,side+right,bottomSpace+bottom);
            return insets;
        });
        View handle=new View(host);
        handle.setBackground(shape(tint(.25f),0,4));
        LinearLayout.LayoutParams grip=new LinearLayout.LayoutParams(d(38),d(4));
        grip.gravity=Gravity.CENTER_HORIZONTAL;grip.topMargin=grip.bottomMargin=d(compact?7:10);
        LinearLayout dragArea=column(host);
        dragArea.addView(handle,grip);
        sheet.addView(dragArea,new LinearLayout.LayoutParams(-1,-2));
        ScrollView scroll=new ScrollView(host);
        scroll.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
        LinearLayout page=column(host);
        scroll.addView(page);
        sheet.addView(scroll,new LinearLayout.LayoutParams(-1,-2,1));
        LinearLayout heading=row(host),titles=column(host);
        TextView name=medium(copy.title(),21,INK);
        if(Build.VERSION.SDK_INT>=28)name.setAccessibilityHeading(true);
        titles.addView(name);
        LinearLayout badge=row(host);
        Icon check=new Icon(host,"check");check.color=accent();
        badge.addView(check,new LinearLayout.LayoutParams(d(16),d(16)));
        TextView offline=text(host,copy.label("Mishary Alafasy · Offline","मिशारी अल-अफ़ासी · ऑफ़लाइन","مشاری العفاسی · آف لائن"),13,accent());
        pad(offline,5,0);badge.addView(offline);
        titles.addView(badge);
        heading.addView(titles,new LinearLayout.LayoutParams(0,-2,1));
        heading.addView(icon(host,"close",copy.label("Close","बंद करें","بند کریں"),false,this::dismiss),square(48));
        page.addView(heading);
        View.OnTouchListener dismissGesture=new View.OnTouchListener(){
            float down;
            @Override public boolean onTouch(View v,MotionEvent event){
                if(event.getActionMasked()==MotionEvent.ACTION_DOWN)down=event.getRawY();
                if(event.getActionMasked()==MotionEvent.ACTION_UP&&event.getRawY()-down>d(48))dismiss();
                return true;
            }
        };
        dragArea.setOnTouchListener(dismissGesture);
        heading.setOnTouchListener(dismissGesture);

        player=column(host);
        pad(player,12,compact?6:10);
        player.setBackground(shape(tint(.055f),tint(.17f),19));
        LinearLayout now=row(host),location=column(host);
        status=text(host,"",12,MUTED);title=medium("",16,INK);
        location.addView(status);location.addView(title);
        now.addView(location,new LinearLayout.LayoutParams(0,-2,1));
        TextView jump=medium(copy.label("Open ayah  ›","आयत खोलें  ›","آیت کھولیں  ›"),13,accent());
        jump.setMaxWidth(d(width*.33f));jump.setGravity(Gravity.CENTER);
        now.addView(jump);
        now.setMinimumHeight(d(48));now.setFocusable(true);
        now.setBackground(roundedTouch(host,Color.TRANSPARENT,Color.TRANSPARENT,10));
        now.setOnClickListener(v->{
            if(!app.recitationActive)return;
            dismiss();open.accept(app.recitationSurah,app.recitationAyah);
        });
        now.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        player.addView(now);
        timeline=row(host);timeline.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        elapsed=text(host,"",12,MUTED);duration=text(host,"",12,MUTED);
        seek=new SeekBar(host);
        seek.setContentDescription(copy.label("Playback position","ऑडियो की स्थिति","آڈیو کی پوزیشن"));
        seek.setProgressTintList(ColorStateList.valueOf(accent()));seek.setThumbTintList(ColorStateList.valueOf(accent()));
        seek.setProgressBackgroundTintList(ColorStateList.valueOf(tint(.2f)));
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            public void onStartTrackingTouch(SeekBar bar){drag=app.timeline;}
            public void onProgressChanged(SeekBar bar,int ms,boolean user){
                elapsed.setText(time(ms));
                if(user&&drag==null&&app.timeline!=null)app.timeline.seek(ms);
            }
            public void onStopTrackingTouch(SeekBar bar){
                if(drag!=null&&drag==app.timeline)drag.seek(bar.getProgress());
                drag=null;updatePosition();
            }
        });
        timeline.addView(elapsed);timeline.addView(seek,new LinearLayout.LayoutParams(0,d(48),1));timeline.addView(duration);
        player.addView(timeline);
        LinearLayout transport=row(host);transport.setGravity(Gravity.CENTER);
        transport.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        previous=control("skip-previous",copy.label("Previous ayah","पिछली आयत","پچھلی آیت"),RecitationService.PREVIOUS);
        toggle=control("pause","",RecitationService.PAUSE);
        next=control("skip-next",copy.label("Next ayah","अगली आयत","اگلی آیت"),RecitationService.NEXT);
        FrameLayout stop=control("stop",copy.stop(),RecitationService.STOP);
        for(FrameLayout button:new FrameLayout[]{previous,toggle,next,stop}){
            LinearLayout.LayoutParams size=square(button==toggle?56:48);
            if(button!=previous)size.setMarginStart(d(width>=350?12:4));
            transport.addView(button,size);
        }
        add(player,transport,compact?2:6);add(page,player,compact?6:14);

        add(page,medium(copy.label("Audio mode","ऑडियो मोड","آڈیو موڈ"),14,INK),compact?8:16);
        modes=stack?column(host):row(host);
        modes.setBackground(shape(tint(.065f),tint(.18f),stack?16:30));
        pad(modes,3,3);
        for(ListeningMode mode:ListeningMode.values()){
            TextView option=medium(copy.mode(mode),13,accent());
            option.setMinHeight(d(48));option.setGravity(Gravity.CENTER);
            option.setFocusable(true);pad(option,2,4);
            option.setOnClickListener(v->{
                if(mode==selected())return;
                prefs.edit().putString("listeningMode",mode.name()).apply();
                if(app.recitationActive&&!app.recitationPaused)command.accept(RecitationService.RESTART_CURRENT);
            });
            modes.addView(option,stack?new LinearLayout.LayoutParams(-1,-2):
                new LinearLayout.LayoutParams(0,-2,mode==ListeningMode.BOTH?1.55f:1f));
        }
        add(page,modes,compact?4:7);
        hint=text(host,"",12,MUTED);add(page,hint,compact?4:7);
        LinearLayout options=stack?column(host):row(host);
        speed=option(options,"clock",()->choose(true));
        repeat=option(options,"repeat",()->choose(false));
        add(page,options,compact?6:14);
        Switch continuous=new Switch(host);
        continuous.setText(copy.label("Continue to end of surah","सूरह के अंत तक चलाएँ","سورت کے آخر تک چلائیں"));
        continuous.setTextColor(INK);continuous.setTextSize(14);continuous.setMinHeight(d(48));continuous.setSwitchPadding(d(12));
        continuous.setChecked(prefs.getBoolean("continuous",true));
        continuous.setThumbTintList(new ColorStateList(new int[][]{{android.R.attr.state_checked},{}},new int[]{accent(),MUTED}));
        continuous.setTrackTintList(ColorStateList.valueOf(tint(.23f)));
        continuous.setOnCheckedChangeListener((button,value)->prefs.edit().putBoolean("continuous",value).apply());
        add(page,continuous,compact?0:5);
        listen=medium(startLabel(),16,onAccent());
        listen.setMinHeight(d(compact?48:52));listen.setGravity(Gravity.CENTER);pad(listen,12,8);
        listen.setBackground(roundedTouch(host,accent(),Color.TRANSPARENT,16));
        listen.setFocusable(true);listen.setOnClickListener(v->{dismiss();start.accept(this.target);});
        add(sheet,motion(listen),compact?5:8);
        setContentView(sheet);
        Window window=getWindow();
        window.setBackgroundDrawableResource(android.R.color.transparent);
        window.setLayout(-1,-2);window.setGravity(Gravity.BOTTOM);
        window.setDimAmount(.38f);window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        setCanceledOnTouchOutside(true);
        refreshOptions();
        Glass.revealSheet(sheet);
    }

    private int d(float value){return dp(host,value);}
    private LinearLayout.LayoutParams square(int side){return new LinearLayout.LayoutParams(d(side),d(side));}
    private void add(LinearLayout parent,View child,int top){
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);
        lp.topMargin=d(top);parent.addView(child,lp);
    }
    private GradientDrawable shape(int fill,int border,int radius){
        GradientDrawable shape=new GradientDrawable();
        shape.setColor(fill);shape.setCornerRadius(d(radius));
        if(border!=0)shape.setStroke(d(1),border);
        return shape;
    }
    private TextView medium(String value,int sp,int color){
        TextView text=Glass.text(host,value,sp,color);
        text.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));
        return text;
    }
    private FrameLayout control(String type,String description,String action){
        return icon(host,type,description,RecitationService.PAUSE.equals(action),()->{
            if(app.recitationActive)command.accept(action);
        });
    }
    private TextView option(LinearLayout row,String type,Runnable choose){
        LinearLayout chip=row(host);chip.setGravity(Gravity.CENTER);
        chip.setMinimumHeight(d(48));chip.setFocusable(true);
        chip.setBackground(roundedTouch(host,appearance.buttonSurface(),tint(.20f),14));
        Icon icon=new Icon(host,type);icon.color=accent();chip.addView(icon,square(19));
        TextView label=medium("",13,INK);pad(label,6,5);chip.addView(label);
        chip.setOnClickListener(v->choose.run());
        LinearLayout.LayoutParams size=stack?new LinearLayout.LayoutParams(-1,-2):new LinearLayout.LayoutParams(0,-2,1);
        if(row.getChildCount()>0){if(stack)size.topMargin=d(8);else size.setMarginStart(d(10));}
        row.addView(motion(chip),size);
        return label;
    }
    private String value(int n,boolean isSpeed){
        if(!isSpeed&&n==1)return copy.label("Off","बंद","بند");
        if(!isSpeed&&n==ListeningMode.FOREVER)return "∞";
        String number=isSpeed?(n==75?"0.75":n==125?"1.25":"1"):String.valueOf(n);
        return copy.direction()==View.LAYOUT_DIRECTION_RTL?"\u2066"+number+"×\u2069":number+"×";
    }
    private void choose(boolean isSpeed){
        int[] values=isSpeed?new int[]{75,100,125}:new int[]{1,3,5,ListeningMode.FOREVER};
        int current=isSpeed?ListeningMode.speed(prefs):ListeningMode.repeats(prefs);
        PopupMenu menu=new PopupMenu(host,(View)(isSpeed?speed:repeat).getParent());
        for(int i=0;i<values.length;i++){
            int n=values[i];
            String label=n==ListeningMode.FOREVER?copy.label("Loop forever","लगातार दोहराएँ","مسلسل دہرائیں"):value(n,isSpeed);
            menu.getMenu().add(1,i,i,label).setCheckable(true).setChecked(n==current);
        }
        menu.setOnMenuItemClickListener(item->{
            prefs.edit().putInt(isSpeed?"speedPercent":"repeat",values[item.getItemId()]).apply();
            return true;
        });
        menu.show();
    }
    private ListeningMode selected(){return ListeningMode.from(prefs.getString("listeningMode",""));}
    private void refreshOptions(){
        ListeningMode selected=selected();
        for(ListeningMode mode:ListeningMode.values()){
            boolean on=mode==selected;
            TextView segment=(TextView)modes.getChildAt(mode.ordinal());
            segment.setSelected(on);
            segment.setTextColor(on?onAccent():Appearance.readable(accent(),tint(.065f)));
            segment.setBackground(roundedTouch(host,on?accent():Color.TRANSPARENT,Color.TRANSPARENT,stack?14:30));
        }
        hint.setVisibility(selected==ListeningMode.ARABIC?View.GONE:View.VISIBLE);
        hint.setText(copy.label("Recorded Urdu may differ from the text shown.",
            "उर्दू ऑडियो के शब्द अनुवाद से अलग हो सकते हैं।","اردو ریکارڈنگ کے الفاظ ترجمے سے مختلف ہو سکتے ہیں۔"));
        speed.setText(copy.label("Speed","गति","رفتار")+" · "+value(ListeningMode.speed(prefs),true));
        repeat.setText(copy.label("Repeat","दोहराव","دہرائیں")+" · "+value(ListeningMode.repeats(prefs),false));
    }
    private String startLabel(){
        String ref=target.surah+":"+target.number;
        return copy.label("Listen from "+ref,ref+" से सुनें",ref+" سے سنیں");
    }
    private boolean matches(){return app.recitationActive&&app.recitationSurah==target.surah&&app.recitationAyah==target.number;}
    void refresh(PlaybackState state){
        boolean active=app.recitationActive;
        player.setVisibility(active?View.VISIBLE:View.GONE);
        listen.setVisibility(active&&(followCurrent||matches())?View.GONE:View.VISIBLE);
        if(active){
            int s=app.recitationSurah,a=app.recitationAyah;
            if(followCurrent&&!matches()){
                // Keep the restart address current even after Stop or the end of the surah.
                target=app.content.ayah("Q:"+s+":"+a);
                listen.setText(startLabel());
            }
            status.setText(copy.status(state)+" · "+copy.mode(app.recitationTranslation?ListeningMode.TRANSLATION:ListeningMode.ARABIC));
            title.setText(app.content.surah(s).name+"  "+s+":"+a);
            copy.bindToggle(toggle,state);
            previous.setEnabled(s>1||a>1);previous.setAlpha(previous.isEnabled()?1f:.35f);
            next.setEnabled(s<114||a<app.content.surah(s).count);next.setAlpha(next.isEnabled()?1f:.35f);
        }
        updatePosition();
    }
    private static String time(int ms){
        int seconds=ms/1000;
        return String.format(Locale.ROOT,"%d:%02d",seconds/60,seconds%60);
    }
    private void updatePosition(){
        timeline.removeCallbacks(tick);
        RecitationService.Timeline clip=app.timeline;
        int length=clip==null?0:clip.duration();
        timeline.setVisibility(length>0?View.VISIBLE:View.GONE);
        if(length<=0)return;
        if(drag==null){
            seek.setMax(length);seek.setProgress(clip.elapsed());
            elapsed.setText(time(seek.getProgress()));duration.setText(time(length));
        }
        if(isShowing()&&!app.recitationPaused)timeline.postDelayed(tick,300);
    }
    @Override protected void onStart(){
        super.onStart();prefs.registerOnSharedPreferenceChangeListener(settings);
    }
    @Override protected void onStop(){
        timeline.removeCallbacks(tick);prefs.unregisterOnSharedPreferenceChangeListener(settings);super.onStop();
    }
}

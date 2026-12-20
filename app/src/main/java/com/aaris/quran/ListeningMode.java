package com.aaris.quran;

import android.content.SharedPreferences;

/** The repeat unit is one ayah including every selected phase. */
enum ListeningMode {
    ARABIC, BOTH, TRANSLATION;
    static final int FOREVER = -1;

    static ListeningMode from(String id){
        for(ListeningMode m:values())if(m.name().equals(id))return m;
        return ARABIC;
    }
    static int speed(SharedPreferences prefs){
        int value=prefs.getInt("speedPercent",100);
        return value==75||value==125?value:100;
    }
    static int repeats(SharedPreferences prefs){
        int value=prefs.getInt("repeat",1);
        return value==3||value==5||value==FOREVER?value:1;
    }
    enum Phase { ARABIC, TRANSLATION }
    enum After { TRANSLATE, REPEAT, ADVANCE, STOP }

    Phase first(){return this==TRANSLATION?Phase.TRANSLATION:Phase.ARABIC;}
    After completed(Phase phase,int repeatsDone,int repeat,boolean continuous,boolean last){
        if(this==BOTH&&phase==Phase.ARABIC)return After.TRANSLATE;
        if(repeat==FOREVER||repeatsDone+1<repeat)return After.REPEAT;
        return continuous&&!last?After.ADVANCE:After.STOP;
    }
}

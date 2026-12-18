package com.aaris.quran;

/** The repeat unit is one ayah including every selected phase. */
enum ListeningMode {
    ARABIC("Arabic only"), BOTH("Arabic + Urdu"), TRANSLATION("Urdu only");

    final String label;
    ListeningMode(String label){this.label=label;}
    static ListeningMode from(String id){
        for(ListeningMode m:values())if(m.name().equals(id))return m;
        return ARABIC;
    }
    enum Phase { ARABIC, TRANSLATION }
    enum After { TRANSLATE, REPEAT, ADVANCE, STOP }

    Phase first(){return this==TRANSLATION?Phase.TRANSLATION:Phase.ARABIC;}
    After completed(Phase phase,int repeatsDone,int repeat,boolean continuous,boolean last){
        if(this==BOTH&&phase==Phase.ARABIC)return After.TRANSLATE;
        if(repeatsDone+1<repeat)return After.REPEAT;
        return continuous&&!last?After.ADVANCE:After.STOP;
    }
    boolean uninterrupted(int repeat,boolean continuous){
        return this==TRANSLATION&&repeat==1&&continuous;
    }
    String downloadKey(String reciter){
        if(this==TRANSLATION)return "ur.translation";
        return this==BOTH?"both:"+reciter:reciter;
    }
    static ListeningMode forKey(String key){
        if("ur.translation".equals(key))return TRANSLATION;
        return key!=null&&key.startsWith("both:")?BOTH:ARABIC;
    }
    static String voice(String key){return forKey(key)==BOTH?key.substring(5):key;}
}

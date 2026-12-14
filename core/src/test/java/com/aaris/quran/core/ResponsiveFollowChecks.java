package com.aaris.quran.core;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CancellationException;

/** Controlled callback timing, primary evidence and reading motion. */
final class ResponsiveFollowChecks {
    private static int checks;
    private static void check(boolean ok,String message){
        checks++;
        if(!ok)throw new AssertionError(message);
    }

    static int run(){
        checks=0;
        dispatch();
        relocation();
        confirmedBoundary();
        movement();
        return checks;
    }

    private static void dispatch(){
        VoiceTranscript words=new VoiceTranscript();
        VoiceDispatchQueue follow=new VoiceDispatchQueue(),search=new VoiceDispatchQueue();
        VoiceTranscript.Update first=words.accept(1,Collections.singletonList("الحمد لله"),false,0);
        follow.offer(first,0,true);search.offer(first,0);
        check(follow.nextDelayMs(0)==35&&search.nextDelayMs(0)==120,"Only follow uses the shorter settle window");
        VoiceDispatchQueue.Ticket active=follow.poll(35);
        check(active!=null&&active.update.observedAtMs==0,"Receipt time is independent of worker latency");
        for(int t=40;t<=140;t+=10){
            follow.offer(words.accept(1,Collections.singletonList("الحمد لله "+t),false,t),t,true);
            check(follow.poll(t)==null,"Bursts do not run two lookups in parallel");
        }
        follow.complete(active.id);
        VoiceDispatchQueue.Ticket latest=follow.poll(140);
        check(latest!=null&&latest.update.observedAtMs==140,"Rapid speech cannot postpone alignment indefinitely");
        follow.complete(latest.id);
        follow.offer(words.accept(1,Collections.singletonList("الحمد لله رب"),false,141),141,true);
        check(follow.nextDelayMs(141)==89,"Follow still rate-limits successive partials");
        follow.offer(words.accept(1,Collections.singletonList("الحمد لله رب العالمين"),true,150),150,true);
        check(follow.poll(150).update.isFinal,"Finals bypass the partial timer");
    }

    private static VoiceFollowTracker.Candidate locate(Ayah current,List<Ayah> window,String primary,String alternative,
                                                       SearchEngine index){
        VoiceFollowTracker tracker=new VoiceFollowTracker();
        List<String> hypotheses=alternative==null?Collections.singletonList(primary):Arrays.asList(primary,alternative);
        VoiceTranscript.Update update=new VoiceTranscript().accept(1,hypotheses,false,100);
        List<VoiceFollowTracker.Candidate> candidates=new ArrayList<>();
        for(Ayah ayah:window)for(String text:hypotheses){
            VoiceFollowTracker.Match m=tracker.matchSource(ayah.id,ayah.arabic,text);
            if(m!=null)candidates.add(tracker.quranCandidate(ayah,m));
        }
        return tracker.update(candidates,update,VoiceFollowTracker.evidenceKey(hypotheses),current.id,current.ordinal,
                200,index==null?null:index.uniqueRecitation(primary));
    }

    private static void relocation(){
        Ayah header=new Ayah(1,1,"بسم الله الرحمن الرحيم","",0);
        Ayah praise=new Ayah(1,2,"الحمد لله رب العَٰلَمِينَ","",1);
        Ayah mercy=new Ayah(1,3,"الرَّحْمَٰنِ الرَّحِيمِ","",2);
        Ayah day=new Ayah(1,4,"مَٰلِكِ يَوْمِ الدِّينِ","",3);
        List<Ayah> local=Arrays.asList(header,praise,mercy,day);
        VoiceFollowTracker.Candidate back=locate(mercy,local,"الحمد لله",null,null);
        check(back!=null&&back.id.equals(praise.id)&&back.match.activeWordIndex==1,"Two opening words return from 1:3 to 1:2");
        back=locate(day,local,"الرحمن الرحيم",null,null);
        check(back!=null&&back.id.equals(mercy.id),"A previous whole ayah beats the same ending inside the Bismillah");
        back=locate(day,local,"الحمد لله رب العالمين",null,null);
        check(back!=null&&back.id.equals(praise.id)&&back.match.activeText(praise.arabic).equals("العَٰلَمِينَ"),
                "A return can cross two ayahs without losing original vowel marks");
        VoiceFollowTracker.Candidate next=locate(mercy,local,"مالك يوم",null,null);
        check(next!=null&&next.id.equals(day.id)&&next.match.exact==1&&next.match.supportedWords()==2,
                "An ordinary alif matches a written dagger alif without earning literal credit");
        check(locate(mercy,local,"الحمد",null,null)==null,"A single common word cannot reverse the page");
        check(locate(mercy,local,"لا الحمد لله",null,null)==null,"A missing negative blocks the shortcut");
        check(locate(mercy,local,"ضوضاء","الحمد لله",null)==null,"An alternative alone cannot reverse the page");
        check(locate(mercy,local,"الحمد رب",null,null)==null,"Gapped words require stronger evidence");
        Ayah repeated=new Ayah(55,13,"فبأي آلاء ربكما تكذبان","",100);
        Ayah copy=new Ayah(55,16,repeated.arabic,"",103);
        Ayah after=new Ayah(55,17,"رب المشرقين ورب المغربين","",104);
        check(locate(after,Arrays.asList(copy,repeated),copy.arabic,null,null)==null,"Repeated complete ayahs stay ambiguous");
        Ayah distant=new Ayah(112,1,"قل هو الله أحد","",6000);
        List<Ayah> all=Arrays.asList(distant,repeated,copy);
        SearchEngine index=SearchEngine.forRecitation(all);
        check(locate(day,all,distant.arabic,null,index).id.equals(distant.id),"A unique four-word primary can relocate immediately");
        check(locate(day,all,"قل هو الله",null,index)==null,"Short distant evidence must grow first");
        check(index.uniqueRecitation(repeated.arabic)==null,"Global uniqueness uses all postings");
        Ayah twice=new Ayah(2,1,distant.arabic+" "+distant.arabic,"",7);
        check(SearchEngine.forRecitation(Collections.singletonList(twice)).uniqueRecitation(distant.arabic)==null,
                "Two positions in one ayah are also ambiguous");
        Thread.currentThread().interrupt();
        try{index.uniqueRecitation(distant.arabic);throw new AssertionError("Cancelled lookup completed");}
        catch(CancellationException expected){checks++;}finally{Thread.interrupted();}
    }

    private static void confirmedBoundary(){
        Ayah current=new Ayah(92,15,"لا يصلاها إلا الأشقى","",6000);
        Ayah earlier=new Ayah(92,14,"فأنذرتكم نارا تلظى","",5999);
        for(boolean cumulative:Arrays.asList(true,false)){
            VoiceTranscript transcript=new VoiceTranscript();
            VoiceFollowTracker tracker=new VoiceFollowTracker();
            VoiceTranscript.Update first=transcript.accept(1,Collections.singletonList(current.arabic),!cumulative,100);
            List<String> before=tracker.followPhrases(first,current.id);
            VoiceFollowTracker.Match complete=tracker.matchSource(current.id,current.arabic,before.get(0));
            check(tracker.update(Collections.singletonList(tracker.quranCandidate(current,complete)),first,
                    VoiceFollowTracker.evidenceKey(before),current.id,current.ordinal,100)!=null,"Current primary is complete");
            String next=(cumulative?current.arabic+" ":"")+earlier.arabic;
            VoiceTranscript.Update back=transcript.accept(cumulative?1:2,Collections.singletonList(next),false,200);
            List<String> after=tracker.followPhrases(back,current.id);
            check(TextMatch.normalize(after.get(0)).equals(TextMatch.normalize(earlier.arabic))
                    &&back.displayText.contains(current.arabic),"Only witnessed preceding text leaves the alignment window");
            VoiceFollowTracker.Match match=tracker.matchSource(earlier.id,earlier.arabic,after.get(0));
            check(tracker.update(Collections.singletonList(tracker.quranCandidate(earlier,match)),back,
                    VoiceFollowTracker.evidenceKey(after),current.id,current.ordinal,200)!=null,
                    "A confirmed earlier negative belongs to its own ayah during a return");
        }
        VoiceTranscript transcript=new VoiceTranscript();
        VoiceFollowTracker tracker=new VoiceFollowTracker();
        VoiceTranscript.Update first=transcript.accept(1,Collections.singletonList(current.arabic),false,100);
        VoiceFollowTracker.Match complete=tracker.matchSource(current.id,current.arabic,current.arabic);
        tracker.update(Collections.singletonList(tracker.quranCandidate(current,complete)),first,
                VoiceFollowTracker.evidenceKey(first.hypotheses),current.id,current.ordinal,100);
        transcript.accept(1,Collections.singletonList(current.arabic+" ولا"),true,150);
        VoiceTranscript.Update back=transcript.accept(2,Collections.singletonList(earlier.arabic),false,200);
        String actual=tracker.followPhrases(back,current.id).get(0);
        check(actual.contains("ولا")&&tracker.matchSource(earlier.id,earlier.arabic,actual)==null,
                "A changed provider final cannot silently remove an added negative");
    }

    private static int distanceAfterQuarterSecond(int interval,int fps){
        VoiceGlideMotion motion=new VoiceGlideMotion(1);
        motion.observe(10,1,6,0);motion.observe(10,2,6,interval);
        motion.observe(10,2,6,interval+10); // a revised transcript on the same source word
        int y=0;
        for(int i=0;i<fps/4;i++)y+=motion.step(100-y,1./fps);
        return y;
    }

    private static void movement(){
        int fast=distanceAfterQuarterSecond(180,60),slow=distanceAfterQuarterSecond(1400,60);
        check(fast>slow+15&&fast<=100&&slow>0,"A faster reader moves farther over the same interval");
        check(Math.abs(fast-distanceAfterQuarterSecond(180,120))<=3,"Cadence is refresh-rate independent");
        VoiceGlideMotion motion=new VoiceGlideMotion(1);
        motion.observe(3,2,4,0);motion.observe(4,0,3,500);
        for(int i=0;i<8;i++)motion.step(200,1./60);
        motion.observe(2,1,4,750);
        int y=300;
        for(int i=0;i<90;i++){
            int delta=motion.step(-y,1./60);
            check(delta<=0&&y+delta>=0,"A reverse target never coasts forward or overshoots");
            y+=delta;
        }
        check(y<=2,"A confirmed return settles without further speech");
    }
}

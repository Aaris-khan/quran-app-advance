package com.aaris.quran.core;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** Deterministic microphone-intent and transcript regressions; no microphone/network required. */
public final class VoiceChecks {
    private static int checks;

    public static void main(String[] args) {
        run();
        System.out.println("Voice session and transcript checks passed: " + checks);
    }

    public static int run() {
        checks = 0;
        persistentSilence();
        pendingFinalAndStaleEvents();
        retryAndLifecycle();
        suspendedRetryDeadlines();
        transcriptRevisions();
        transcriptBoundaries();
        emptyCallbacksDoNotCaptureContext();
        retrievalChangesAndNegationWindows();
        boundedHypotheses();
        checks+=VoiceBeamChecks.run();
        checks+=VoiceDispatchChecks.run();
        return checks;
    }

    private static void persistentSilence() {
        VoiceSessionPolicy p = new VoiceSessionPolicy();
        p.start(0);
        long clock = 0;
        int rounds = 0;
        while (clock < 10 * 60 * 1000) {
            long epoch = p.epoch(), request = p.begin(clock);
            require(request != 0, "Every silence interval can start a request");
            require(p.begin(clock) == 0, "A second recognizer cannot overlap a listening request");
            clock += 6000;
            VoiceSessionPolicy.End cause = rounds % 2 == 0 ? VoiceSessionPolicy.End.SILENCE : VoiceSessionPolicy.End.NO_MATCH;
            require(p.finish(epoch, request, cause, clock), "Silence endpoint completes its request");
            require(p.isEnabled(), "Ten-minute silence/no-match sequence must not turn the user's switch off");
            require(!p.finish(epoch, request, cause, clock), "Duplicate endpoint cannot schedule an extra restart");
            require(p.begin(p.nextStartAt() - 1) == 0, "Rearm respects the minimum provider gap");
            clock = p.nextStartAt();
            rounds++;
        }
        require(rounds > 90, "Test simulates the full ten-minute quiet interval");
        long epoch = p.epoch(), request = p.begin(clock);
        require(p.finish(epoch, request, VoiceSessionPolicy.End.RESULT, clock + 1000), "Speech after long silence is accepted");
        require(p.isEnabled(), "A recognized phrase does not stop the persistent microphone");
    }

    private static void pendingFinalAndStaleEvents() {
        VoiceSessionPolicy p = new VoiceSessionPolicy();
        p.start(0);
        long epoch = p.epoch(), first = p.begin(0);
        // onEndOfSpeech is not a terminal event. Even a long recognition response
        // must not cause a second request until the Android owner ends the first.
        require(p.begin(300000) == 0, "A five-minute active request remains singular until a terminal event");
        require(p.accepts(epoch, first), "Active recognition tokens survive a long utterance");
        p.finish(epoch, first, VoiceSessionPolicy.End.TRANSIENT, 300000);
        long due = p.nextStartAt();
        p.stop();
        require(!p.isEnabled() && p.begin(due + 60000) == 0, "Stopping while retry is queued prevents restart");
        require(!p.accepts(epoch, first), "Late callbacks after stop cannot change search or UI");
        p.start(due + 60000);
        long nextEpoch = p.epoch(), second = p.begin(due + 60000);
        require(second != first && nextEpoch != epoch, "New session has new epoch and request identity");
        require(!p.finish(epoch, first, VoiceSessionPolicy.End.RESULT, due + 60001), "Old final cannot finish the new microphone request");
        require(p.accepts(nextEpoch, second), "Stale event leaves new request active");
    }

    private static void retryAndLifecycle() {
        VoiceSessionPolicy p = new VoiceSessionPolicy();
        p.start(0);
        long clock = 0, previousDelay = 0;
        for (int i = 0; i < 20; i++) {
            long e = p.epoch(), r = p.begin(clock);
            p.finish(e, r, VoiceSessionPolicy.End.TRANSIENT, clock);
            long delay = p.nextStartAt() - clock;
            require(delay >= previousDelay && delay <= 10000, "Transient failures back off without runaway delay");
            previousDelay = delay;
            clock = p.nextStartAt();
        }
        require(previousDelay == 10000 && p.isEnabled(), "Busy providers reach bounded retry while user's intent stays armed");
        long e = p.epoch(), r = p.begin(clock);
        p.finish(e, r, VoiceSessionPolicy.End.SILENCE, clock);
        require(p.consecutiveFailures() == 0, "Silence is normal input, not an accumulating provider failure");
        clock = p.nextStartAt();
        r = p.begin(clock);e = p.epoch();
        p.setForeground(false, clock + 10);
        require(p.isEnabled() && !p.isForeground(), "Background suspension preserves only the user's intent");
        require(!p.accepts(e, r) && p.begin(clock + 10000) == 0, "Suspended audio callbacks and restarts are rejected");
        p.setForeground(true, clock + 20000);
        require(p.begin(clock + 20000) != 0, "Foreground return can resume a still-armed session");
        e=p.epoch();r=p.activeRequest();
        p.finish(e,r,VoiceSessionPolicy.End.FATAL,clock+20001);
        require(!p.isEnabled() && p.begin(clock+40000)==0,"Permission/model failure must not retry forever");
        p.start(clock+40000);require(p.begin(clock+40000)!=0,"An explicit new start can retry after a corrected fatal condition");
        p.close();p.start(clock+50000);
        require(p.isClosed()&&!p.isEnabled()&&p.begin(clock+50000)==0,"Closed activity cannot resurrect capture");

        VoiceSessionPolicy limited=new VoiceSessionPolicy();limited.start(0);clock=0;
        for(int i=0;i<12;i++){
            long request=limited.begin(clock);
            limited.finish(limited.epoch(),request,VoiceSessionPolicy.End.RATE_LIMIT,clock);
            require(limited.nextStartAt()-clock>=5000&&limited.nextStartAt()-clock<=30000,"Rate limits avoid a tight retry loop");
            clock=limited.nextStartAt();
        }
    }

    private static void suspendedRetryDeadlines() {
        VoiceSessionPolicy policy=new VoiceSessionPolicy();policy.start(0);
        long request=policy.begin(0),epoch=policy.epoch();
        policy.finish(epoch,request,VoiceSessionPolicy.End.RATE_LIMIT,100);
        require(policy.nextStartAt()==5100,"The first provider rate limit creates a five-second cooldown");
        policy.setForeground(false,1000);policy.setForeground(true,2000);
        require(policy.nextStartAt()==5100&&policy.begin(5099)==0,
            "Background and foreground retain the existing provider cooldown");
        request=policy.begin(5100);require(request!=0,"The retained cooldown eventually rearms one request");
        require(!policy.accepts(epoch,request),"Foreground return still fences old provider callbacks");
        policy.finish(policy.epoch(),request,VoiceSessionPolicy.End.RATE_LIMIT,5200);
        policy.setForeground(false,5300);policy.setForeground(true,5400);
        require(policy.nextStartAt()==15200&&policy.begin(15199)==0,
            "Repeated rate limits keep their accumulated backoff across foreground changes");
        request=policy.begin(15200);
        policy.setForeground(false,15300);policy.setForeground(true,15400);
        require(policy.begin(15400)!=0,"An interrupted active capture resumes without manufacturing a new cooldown");
        policy.finish(policy.epoch(),policy.activeRequest(),VoiceSessionPolicy.End.TRANSIENT,15500);
        long due=policy.nextStartAt();policy.setForeground(false,15600);policy.setForeground(true,due+1000);
        require(policy.begin(due+1000)!=0,"An elapsed cooldown does not delay a later foreground return");
        policy.finish(policy.epoch(),policy.activeRequest(),VoiceSessionPolicy.End.RATE_LIMIT,due+1100);
        policy.stop();policy.start(due+1200);
        require(policy.begin(due+1200)!=0,"An explicit new user start resets the old session's retry policy");
    }

    private static void transcriptRevisions() {
        VoiceTranscript t=new VoiceTranscript();
        VoiceTranscript.Update first=t.accept(1,Arrays.asList("अल हम दो", "अल हम्दु"),false,100);
        require(first!=null&&!first.isFinal&&first.hypotheses.size()==2,"N-best partials are retained as alternatives");
        VoiceTranscript.Update correction=t.accept(1,Collections.singletonList("अलहम्दुलिल्लाह"),false,200);
        require(correction.displayText.equals("अलहम्दुलिल्लाह"),"Partial corrections replace text instead of duplicating it");
        require(t.accept(1,Collections.singletonList("अलहम्दुलिल्लाह"),false,250)==null,"Identical partial does not trigger another search");
        VoiceTranscript.Update done=t.accept(1,Collections.singletonList("अलहम्दुलिल्लाह"),true,300);
        require(done!=null&&done.isFinal,"A final is delivered even if its words equal the last partial");
        require(t.accept(1,Collections.singletonList("अलहम्दुलिल्लाह"),true,310)==null,"A final is committed only once");
        require(t.accept(1,Collections.singletonList("stale correction"),false,320)==null,"Finalized utterances ignore delayed partials");
        VoiceTranscript.Update next=t.accept(2,Collections.singletonList("رب العالمين"),true,1000);
        require(next.displayText.equals("अलहम्दुलिल्लाह رب العالمين"),"Adjacent utterances retain useful rolling context");
        require(next.utteranceHypotheses.get(0).equals("رب العالمين"),"Caller can retrieve current utterance without old context");
        require(t.accept(1,Collections.singletonList("stale"),true,1100)==null,"Older utterance cannot overwrite newer text");
        VoiceTranscript.Update partial=t.accept(3,Collections.singletonList("uncertain provisional"),false,1200);
        require(partial!=null,"Next partial exists");t.discardPartial(3);
        VoiceTranscript.Update fourth=t.accept(4,Collections.singletonList("new phrase"),true,2000);
        require(!fourth.displayText.contains("uncertain"),"No-match partial is not committed to future context");
    }

    private static void transcriptBoundaries() {
        VoiceTranscript t=new VoiceTranscript();
        t.accept(1,Collections.singletonList("previous unrelated question"),true,1000);
        VoiceTranscript.Update fresh=t.accept(2,Collections.singletonList("إنما الأعمال بالنيات"),true,6001);
        require(fresh.displayText.equals("إنما الأعمال بالنيات"),"A pause over five seconds starts an uncontaminated new query");
        t.reset();
        t.accept(10,Collections.singletonList("فَبِأَيِّ آلَاءِ رَبِّكُمَا تُكَذِّبَانِ"),true,1);
        VoiceTranscript.Update repeated=t.accept(11,Collections.singletonList("فَبِأَيِّ آلَاءِ رَبِّكُمَا تُكَذِّبَانِ"),true,1000);
        require(count(repeated.displayText,"تُكَذِّبَانِ")==2,"A genuinely repeated Quran refrain is not erased");
        t.reset();t.accept(1,Collections.singletonList("one two three four"),true,1);
        VoiceTranscript.Update overlap=t.accept(2,Collections.singletonList("three four five six"),true,500);
        require(overlap.displayText.equals("one two three four three four five six"),"Independent final utterances retain apparent overlap without guessing which words were repeated");
        t.reset();t.accept(1,Collections.singletonList("الله"),true,1);
        VoiceTranscript.Update repeatedWord=t.accept(2,Collections.singletonList("الله أكبر"),true,300);
        require(repeatedWord.displayText.equals("الله الله أكبر"),"Single repeated words are not guessed away");
    }

    private static void emptyCallbacksDoNotCaptureContext() {
        VoiceTranscript t=new VoiceTranscript();
        VoiceTranscript.Update previous=t.accept(1,Collections.singletonList("previous unrelated question"),true,100);
        require(t.accept(2,Arrays.asList("",null," \t"),false,400)==null,"Empty partial publishes no text");
        require(t.accept(1,Collections.singletonList("late old final"),true,500)==null,"An observed newer id still fences stale finals");
        VoiceTranscript.Update fresh=t.accept(2,Collections.singletonList("إنما الأعمال بالنيات"),false,10100);
        require(fresh.displayText.equals("إنما الأعمال بالنيات"),"First meaningful speech after a ten-second pause cannot inherit an empty callback's old context");
        t.discardPartial(3);
        require(t.accept(3,Collections.singletonList("late discarded partial"),false,10200)==null,"A discarded request is fenced even if it never produced text");
        t.reset();
        VoiceTranscript.Update restart=t.accept(1,Collections.singletonList("new session"),true,11000);
        require(restart.revision>fresh.revision&&fresh.revision>previous.revision,"Revision identity stays monotonic across transcript reset");
        require(restart.retrievalChanged,"Reset starts a fresh retrieval identity");
    }

    private static void retrievalChangesAndNegationWindows() {
        VoiceTranscript t=new VoiceTranscript();
        VoiceTranscript.Update partial=t.accept(1,Collections.singletonList("لا تغضب"),false,1);
        VoiceTranscript.Update done=t.accept(1,Collections.singletonList("لا تغضب"),true,2);
        require(partial.retrievalChanged&&done!=null&&done.isFinal&&!done.retrievalChanged,
            "Final state remains published without pretending unchanged text needs new retrieval");
        t.reset();
        t.accept(1,Arrays.asList("first meaning","second meaning"),false,3);
        VoiceTranscript.Update reordered=t.accept(1,Arrays.asList("second meaning","first meaning"),false,4);
        require(reordered.retrievalChanged&&reordered.hypotheses.get(0).equals("second meaning"),"Provider N-best order is preserved as meaningful evidence");
        for(String negative:Arrays.asList("لَا","وَلَا","نہیں","नहीं","not","wala")){
            String utterance=negative+" "+"كلمة ".repeat(24).trim();
            t.reset();VoiceTranscript.Update update=t.accept(1,Collections.singletonList(utterance),true,0);
            require(update.hypotheses.get(0).equals(utterance),"A search window must retain its adjacent source negation: "+negative);
            require(words(update.hypotheses.get(0))<=VoiceTranscript.SEARCH_TOKENS+1,"Negation adds only one bounded context token");
            String follow=negative+" "+"word ".repeat(10).trim();
            require(VoiceTranscript.trailingQuery(follow,10).equals(follow),"Reader-tail truncation retains adjacent negation: "+negative);
        }
        String expanded=VoiceTranscript.trailingQuery("not "+"x".repeat(2000),24);
        require(expanded.startsWith("not "),"The character limit must not silently remove an adjacent negative");
        require(expanded.length()<=VoiceTranscript.SEARCH_CHARS+VoiceTranscript.NEGATION_CONTEXT_CHARS+1,"Character-budget negation exception is bounded");
        require(VoiceTranscript.trailingQuery("one two three four",2).equals("three four"),"Ordinary rolling tails keep their nominal bound");
    }

    private static void boundedHypotheses() {
        VoiceTranscript t=new VoiceTranscript();long clock=0;
        for(int i=1;i<=300;i++){
            List<String> candidates=new ArrayList<>();
            for(int j=0;j<8;j++)candidates.add("word"+i+" alternative"+j+" ending");
            candidates.add(0,candidates.get(0));
            VoiceTranscript.Update u=t.accept(i,candidates,true,clock+=1000);
            require(u.hypotheses.size()<=5&&u.utteranceHypotheses.size()<=5,"N-best cost is bounded over five minutes");
            require(words(u.displayText)<=48,"Five minutes of speech never fills UI with unbounded dictation");
            for(String q:u.hypotheses)require(words(q)<=24,"Retrieval uses a bounded rolling query");
        }
        t.reset();
        String exact="قَالَ\u00a0رَسُولُ\u2003اللهِ ﷺ";
        VoiceTranscript.Update u=t.accept(1,Arrays.asList(null,"",exact,exact),true,0);
        require(u.displayText.equals("قَالَ رَسُولُ اللهِ ﷺ")&&u.hypotheses.size()==1,"Only whitespace is cleaned; scripture characters/diacritics remain unchanged");
        require(t.accept(2,Arrays.asList(null," \t"),false,10)==null,"Empty alternatives cannot wipe the recognized text");
        boolean immutable=false;try{u.hypotheses.add("mutation");}catch(UnsupportedOperationException expected){immutable=true;}
        require(immutable,"Published hypotheses cannot be mutated by UI consumers");
        t.reset();String massive="😀".repeat(10000);
        VoiceTranscript.Update bounded=t.accept(1,Collections.singletonList(massive),true,0);
        require(bounded.displayText.length()<=VoiceTranscript.DISPLAY_CHARS,"A malformed provider's unbroken token still has a display bound");
        require(bounded.hypotheses.get(0).length()<=VoiceTranscript.SEARCH_CHARS,"An unbroken provider token still has a retrieval bound");
        require(!Character.isLowSurrogate(bounded.displayText.charAt(0)),"Character limits do not create an unpaired leading UTF-16 surrogate");
    }

    private static int words(String value){return value.trim().isEmpty()?0:value.trim().split("\\s+").length;}
    private static int count(String value,String needle){int n=0,at=0;while((at=value.indexOf(needle,at))>=0){n++;at+=needle.length();}return n;}
    private static void require(boolean value,String message){checks++;if(!value)throw new AssertionError(message);}
}

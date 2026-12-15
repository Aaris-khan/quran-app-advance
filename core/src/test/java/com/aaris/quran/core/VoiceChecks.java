package com.aaris.quran.core;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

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
        recreatedRetryDeadlines();
        phraseRestartKeepsProviderBackoff();
        explicitPhraseBoundary();
        transcriptRevisions();
        transcriptBoundaries();
        spokenReferenceBoundaries();
        emptyCallbacksDoNotCaptureContext();
        retrievalChangesAndNegationWindows();
        boundedHypotheses();
        checks+=VoiceBeamChecks.run();
        checks+=VoiceDispatchChecks.run();
        return checks;
    }

    private static void recreatedRetryDeadlines() {
        VoiceSessionPolicy original = new VoiceSessionPolicy();
        original.start(10);
        long first = original.begin(10);
        original.finish(original.epoch(),first,VoiceSessionPolicy.End.RATE_LIMIT,50);
        original.setForeground(false,100);
        VoiceSessionPolicy.RetryState delay = original.retryState();
        original.close();
        require(original.retryState()==null,"A closed microphone cannot arm a replacement");
        VoiceSessionPolicy replacement = new VoiceSessionPolicy();
        replacement.start(120,delay);
        require(replacement.nextStartAt()==5050 && replacement.begin(5049)==0,
            "Rotation retains the original absolute deadline without restarting the wait");
        long second = replacement.begin(5050);
        require(second!=0 && replacement.begin(5050)==0,"Only one replacement request may start");
        replacement.finish(replacement.epoch(),second,VoiceSessionPolicy.End.RATE_LIMIT,5100);
        require(replacement.nextStartAt()==15100,"Repeated throttling escalates across rotation");
        VoiceSessionPolicy again = new VoiceSessionPolicy();
        again.setForeground(false,5500);
        again.start(5600,replacement.retryState());
        require(again.begin(16000)==0,"Recreated background owners cannot capture");
        again.setForeground(true,16100);
        require(again.begin(16100)!=0,"An expired cooldown is not replayed");
        again.stop();again.start(16200);
        require(again.consecutiveFailures()==0 && again.begin(16200)!=0,"A fresh explicit start resets backoff");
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

    private static void phraseRestartKeepsProviderBackoff() {
        VoiceSessionPolicy policy = new VoiceSessionPolicy();
        policy.start(0);
        long oldEpoch = policy.epoch(), oldRequest = policy.begin(0);
        require(policy.finish(oldEpoch, oldRequest, VoiceSessionPolicy.End.RATE_LIMIT, 0),
                "The provider creates a real pending rate-limit retry");
        policy.restart(100);
        require(policy.isEnabled() && policy.epoch() != oldEpoch && policy.activeRequest() == 0,
                "A new phrase fences callbacks while retaining microphone intent");
        require(policy.nextStartAt() == 5000 && policy.consecutiveFailures() == 1 && policy.begin(400) == 0,
                "A phrase reset cannot turn a five-second provider cooldown into a 300ms retry");
        require(!policy.finish(oldEpoch, oldRequest, VoiceSessionPolicy.End.RESULT, 400),
                "An old final cannot clear the retained cooldown or failure history");
        policy.restart(200);
        policy.setForeground(false, 250);
        policy.restart(300);
        require(policy.nextStartAt() == Long.MAX_VALUE && policy.begin(10000) == 0,
                "A phrase reset in the background never starts capture");
        policy.setForeground(true, 400);
        require(policy.nextStartAt() == 5000 && policy.begin(4999) == 0,
                "Repeated phrase resets and foreground changes retain the same cooldown");
        long request = policy.begin(5000);
        require(request != 0 && request != oldRequest && policy.begin(5000) == 0,
                "The retained deadline starts exactly one new provider request");
        require(policy.finish(policy.epoch(), request, VoiceSessionPolicy.End.RATE_LIMIT, 5100),
                "A second real rate limit finishes the new request");
        require(policy.nextStartAt() == 15100 && policy.consecutiveFailures() == 2,
                "A phrase boundary does not restart provider backoff escalation at its first delay");
        policy.restart(6000);
        require(policy.nextStartAt() == 15100 && policy.begin(15099) == 0,
                "The escalated cooldown remains in force after another phrase change");
        request = policy.begin(15100);
        long activeEpoch = policy.epoch();
        policy.restart(15200);
        policy.setForeground(false, 15210);
        policy.setForeground(true, 15220);
        require(policy.nextStartAt() == 15500 && policy.begin(15499) == 0,
                "Foreground changes cannot bypass the release gap of an interrupted active phrase");
        require(!policy.accepts(activeEpoch, request) && policy.consecutiveFailures() == 2,
                "Active-phrase reset fences its provider without erasing prior failures");
        request = policy.begin(15500);
        policy.finish(policy.epoch(), request, VoiceSessionPolicy.End.RATE_LIMIT, 15600);
        require(policy.nextStartAt() == 35600 && policy.consecutiveFailures() == 3,
                "Failure escalation still advances after resetting an active request");

        VoiceSessionPolicy bounded = new VoiceSessionPolicy();
        bounded.start(Long.MAX_VALUE - 1000);
        long previous = bounded.begin(Long.MAX_VALUE - 1000);
        bounded.restart(Long.MAX_VALUE - 100);
        require(bounded.nextStartAt() == Long.MAX_VALUE && bounded.begin(Long.MAX_VALUE - 1) == 0,
                "A release deadline near clock overflow saturates rather than allowing an early retry");
        long last = bounded.begin(Long.MAX_VALUE);
        require(last != 0 && last != previous && bounded.begin(Long.MAX_VALUE) == 0,
                "The saturated deadline still admits only one request");
    }

    private static void explicitPhraseBoundary() {
        VoiceSessionPolicy p = new VoiceSessionPolicy();
        p.start(0);
        long oldEpoch = p.epoch(), oldRequest = p.begin(0);
        p.restart(100);
        require(p.isEnabled() && p.isForeground(), "New phrase preserves the active microphone intent");
        require(p.epoch() != oldEpoch && p.activeRequest() == 0, "New phrase invalidates the old provider identity");
        require(!p.accepts(oldEpoch, oldRequest), "A cumulative old final cannot contaminate the new phrase");
        require(p.begin(399) == 0, "Fresh phrase respects the provider release gap");
        long request = p.begin(400);
        require(request != 0 && request != oldRequest, "Exactly one new provider request begins after the gap");
        require(p.begin(400) == 0, "A repeated scheduling callback cannot create overlapping capture");
        p.finish(p.epoch(), request, VoiceSessionPolicy.End.TRANSIENT, 450);
        p.restart(500);
        require(p.isEnabled() && p.nextStartAt() == 950 && p.consecutiveFailures() == 1,
            "A new phrase preserves the provider retry deadline and failure history");
        p.setForeground(false, 600);
        oldEpoch = p.epoch();
        p.restart(650);
        require(p.epoch() != oldEpoch && p.isEnabled() && !p.isForeground(),
            "New phrase while suspended preserves intent without capture");
        require(p.nextStartAt() == Long.MAX_VALUE && p.begin(10000) == 0,
            "A suspended phrase reset cannot start a microphone timer");
        p.setForeground(true, 10001);
        require(p.begin(10001) != 0, "Foreground return resumes the fresh phrase once");
        p.stop(); oldEpoch = p.epoch(); p.restart(20000);
        require(!p.isEnabled() && p.epoch() == oldEpoch && p.begin(30000) == 0,
            "New phrase cannot turn a stopped microphone back on");
        p.close(); p.restart(40000);
        require(p.isClosed() && p.begin(50000) == 0, "Closed owners remain closed across phrase resets");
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

    private static void spokenReferenceBoundaries() {
        for (String[] example:new String[][]{
                {"बुखारी हदीस नंबर पाँच सौ छप्पन","bukhari","556"},
                {"मुझे सही बुखारी की हदीस नम्बर पांच सौ छप्पन दिखाओ।","bukhari","556"},
                {"sahih al-Bukhari hadith number five hundred and fifty-six","bukhari","556"},
                {"mujhe bukhari ki hadees number paanch sau chhappan dikhao","bukhari","556"},
                {"صحیح بخاری حدیث نمبر پانچ سو چھپن","bukhari","556"},
                {"please open Sahih Muslim hadith number five thousand five hundred fifty-six","muslim","5556"},
                {"मुस्लिम हदीस पाँच हज़ार पाँच सौ छप्पन","muslim","5556"},
                {"sahih muslim hadees paanch hazaar paanch sau chappan","muslim","5556"},
                {"صحیح مسلم حدیث نمبر پانچ ہزار پانچ سو چھپن","muslim","5556"},
                {"मुझे बुखारी हदीस नंबर ५५६ दिखाओ","bukhari","556"},
                {"show me Bukhari hadith number 556a","bukhari","556a"}}){
            UnifiedQuery intent=UnifiedQuery.parse(example[0],UnifiedQuery.ALL);
            HadithQuery h=intent.hadithQuery;
            require(!intent.quran&&intent.hadith&&h.isReference()&&example[1].equals(h.collectionId)
                    &&example[2].equals(h.number)&&!h.corrected&&h.raw.equals(example[0])
                    &&h.lookup().args.contains(example[2]),"Spoken collection reference: "+example[0]);
        }
        for(String invalid:new String[]{"Bukhari five hundred","Bukhari do sau pachpan",
                "Bukhari hadith two three","Bukhari hadith number fifty--six",
                "Bukhari hadith no one","Bukhari hadith number -five","Bukhari hadith two thousand thousand",
                "Bukhari hadith one thousand and","Bukhari hadith one hundred thousand",
                "Bukhari hadith no. 1.2","Bukhari hadith number one or two",
                "Bukhari hadith [556]", "Bukhari hadith fifty + six", "Bukhari hadith 55/6",
                "Bukhari hadith one hundred not two", "not Bukhari hadith two",
                "मुझे बुखारी हदीस पाँच सौ छप्पन नहीं दिखाओ", "बुखारी हदीस पाँच सौ छप्पन की बात",
                "बुखारी हदीस दो तीन", "بخاری حدیث پانچ سو چھپن نہیں", "bukhari hadees 5 56 dikhao",
                "Muslim hadith about five hundred people","Malik said hadith five","bukharii hadith five",
                "five hundred fifty six","hadith five", "surah five ayat six"}){
            require(!HadithQuery.parse(invalid).isReference(),"Unproven spoken number: "+invalid);
        }
        Map<String,String> installed=new LinkedHashMap<>();
        installed.put("Reading Collection","reader");
        installed.put("Spaced Form","alpha");
        installed.put("SpacedForm","beta");
        HadithQuery.Titles titles=new HadithQuery.Titles(installed);
        installed.clear();
        require("reader".equals(titles.parse("Reading Collection hadith number five").collectionId)
                &&"reader".equals(titles.parse("Reading Collecton 5").collectionId),
                "Installed titles keep an independent exact and approximate snapshot");
        require(!titles.parse("SpacedFrm 2").isHadithIntent(),"Collapsed title ties cannot pick one collection");
        require(!HadithQuery.parse("Reading Collection hadith number five").isReference(),
                "A pack's added titles cannot change ordinary global intent");
        VoiceTranscript book=new VoiceTranscript();
        VoiceTranscript.Update initial=book.accept(1,Collections.singletonList("बुखारी हदीस नंबर पाँच"),true,10);
        book.markSearchReference(initial,UnifiedQuery.ALL);
        VoiceTranscript.Update hundred=book.accept(2,Collections.singletonList("सौ"),true,20);
        require("500".equals(HadithQuery.parse(hundred.displayText).number),"Spoken hundreds continue across segments");
        book.markSearchReference(hundred,UnifiedQuery.ALL);
        VoiceTranscript.Update end=book.accept(3,Collections.singletonList("छप्पन"),true,30);
        require("556".equals(HadithQuery.parse(end.displayText).number),"Spoken remainder keeps its book");
        book.markSearchReference(end,UnifiedQuery.ALL);
        require(book.accept(4,Collections.singletonList("surah two verse five"),true,40).displayText.equals("surah two verse five"),
                "The next spoken reference cannot inherit a completed book number");
        VoiceTranscript t=new VoiceTranscript();
        VoiceTranscript.Update first=t.accept(1,Arrays.asList("सूरह दो आयत दो सौ","सूरह तीन आयत दो सौ"),true,1);
        t.markSearchReference(first,UnifiedQuery.ALL);
        VoiceTranscript.Update partial=t.accept(2,Collections.singletonList("another phrase"),false,100);
        require(partial.hypotheses.equals(Collections.singletonList("another phrase"))&&partial.previousUtteranceId==-1,
            "A fresh search cannot inherit old coordinate alternatives");
        VoiceTranscript.Update corrected=t.accept(2,Collections.singletonList("पचपन"),true,200);
        require(corrected.displayText.equals("सूरह दो आयत दो सौ पचपन")&&corrected.previousUtteranceId==1
            &&QuranReference.parse(corrected.displayText).canonical.equals("2:255"),
            "An endpoint correction can still complete a spoken number");
        t.markSearchReference(corrected,UnifiedQuery.ALL);
        VoiceTranscript.Update next=t.accept(3,Arrays.asList("Bukhari 5","Bukhari 6"),true,300);
        require(next.hypotheses.equals(Arrays.asList("Bukhari 5","Bukhari 6"))&&next.previousPrimaryText.isEmpty(),
            "The next book lookup starts its own context and keeps provider order");
        t.markSearchReference(next,UnifiedQuery.ALL);
        VoiceTranscript.Update digits=t.accept(4,Collections.singletonList("5 6"),true,400);
        require(digits.displayText.equals("Bukhari 5 5 6")&&"556".equals(HadithQuery.parse(digits.displayText).number),
            "A split collection number keeps its original digits");
        t.markSearchReference(digits,UnifiedQuery.ALL);
        VoiceTranscript.Update chapter=t.accept(5,Collections.singletonList("surah two verse two hundred"),true,500);
        t.markSearchReference(chapter,UnifiedQuery.QURAN);
        VoiceTranscript.Update bad=t.accept(6,Collections.singletonList("ninety"),true,600);
        require(QuranReference.parse(bad.displayText).state==QuranReference.State.INVALID,
            "An out-of-range continuation is still shown as a single invalid reference");

        t.reset();
        VoiceTranscript.Update incomplete=t.accept(1,Arrays.asList("सूरह दो","2:255"),true,1);
        t.markSearchReference(incomplete,UnifiedQuery.ALL);
        VoiceTranscript.Update full=t.accept(2,Collections.singletonList("आयत एक"),true,2);
        require(full.displayText.equals("सूरह दो आयत एक"),"A complete alternative cannot split an incomplete primary");
        t.markSearchReference(full,UnifiedQuery.HADITH);
        require(t.accept(3,Collections.singletonList("text"),true,3).displayText.equals("सूरह दो आयत एक text"),
            "A disabled corpus cannot determine a search boundary");
        t.reset();
        VoiceTranscript.Update delayed=t.accept(1,Collections.singletonList("chapter two verse fifty"),true,1);
        t.markSearchReference(delayed,UnifiedQuery.ALL);
        require(t.accept(2,Collections.singletonList("five"),true,6000).displayText.equals("five"),
            "An expired context cannot extend a spoken number");
        t.reset();
        t.accept(1,Collections.singletonList("2:255"),true,1);
        require(t.accept(2,Collections.singletonList("2:256"),true,2).displayText.equals("2:255 2:256"),
            "Reader transcripts retain their exact history without search-mode intent");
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

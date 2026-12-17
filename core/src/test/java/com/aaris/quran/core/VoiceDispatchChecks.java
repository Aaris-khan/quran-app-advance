package com.aaris.quran.core;

import java.util.Arrays;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Deterministic burst/backpressure checks; no sleeps, UI, recognizer, or network required. */
public final class VoiceDispatchChecks {
    private static int checks;
    public static void main(String[] args){System.out.println("Voice dispatch checks passed: "+run());}
    public static int run(){checks=0;burstsAndFinal();duplicateFinal();orderedAlternatives();staleCompletionAndReset();failedWorkAllowsLaterSpeechRetry();negationCorrection();followEndpointProvenance();followClippedCorrection();followAlternativeEvidence();followFinalSourceContinuity();followPartialFinalOrder();followDedupKeepsFinals();followQueuedFinalCorrection();followOverflowSourceSafety();followFinalNegation();followBurstOwnership();searchFinalsRemainNewest();followFailureKeepsFinals();unresolvedLocalPartial();endingDuringBacklog();return checks;}

    private static void burstsAndFinal(){
        VoiceTranscript transcript=new VoiceTranscript();VoiceDispatchQueue queue=new VoiceDispatchQueue(3);
        for(int i=0;i<=17;i++){
            queue.offer(transcript.accept(1,Collections.singletonList("partial word"+i),false,i*20),i*20);
            require(queue.poll(i*20)==null,"Rapid changing partials settle instead of creating a search per callback");
        }
        require(queue.nextDelayMs(340)==10,"A sustained burst cannot postpone retrieval past the bounded max wait");
        VoiceDispatchQueue.Ticket first=queue.poll(350);
        require(first!=null&&first.update.hypotheses.get(0).equals("partial word17"),"The first due ticket contains the newest bounded partial");
        for(int i=18;i<=100;i++){
            queue.offer(transcript.accept(1,Collections.singletonList("partial word"+i),false,i*20),i*20);
            require(queue.poll(i*20)==null&&queue.isBusy(),"At most one retrieval remains active under continuous provider bursts");
        }
        VoiceTranscript.Update finalText=transcript.accept(1,Collections.singletonList("final corrected phrase"),true,2010);
        queue.offer(finalText,2010);
        require(queue.hasPending()&&queue.nextDelayMs(2010)==Long.MAX_VALUE,"A final becomes pending without cancelling active useful work");
        require(queue.supersedesPartial(first.id) && !queue.supersedesPartial(first.id+1),
                "Only the owner of a corrected provisional search may cancel it");
        require(!queue.isLatest(first.id),"The UI can identify that newer recognized text exists");
        require(queue.complete(first.id),"The actual render/error/timeout releases exactly its ticket");
        require(queue.nextDelayMs(2011)==0,"A final is immediately eligible after the current retrieval completes");
        VoiceDispatchQueue.Ticket latest=queue.poll(2011);
        require(latest!=null&&latest.update==finalText&&latest.id!=first.id,"Only the newest final survives the pending slot");
        require(!queue.supersedesPartial(latest.id),"An active final cannot be preempted as provisional");
        require(queue.isLatest(latest.id),"The newly issued final is current");
        require(!queue.complete(first.id)&&queue.isActive(latest.id),"A duplicate old completion cannot release the new active final");
    }

    private static void unresolvedLocalPartial() {
        for (boolean deliveredEarly : new boolean[]{true, false}) {
            VoiceTranscript speech = new VoiceTranscript();
            VoiceDispatchQueue queue = new VoiceDispatchQueue();
            VoiceTranscript.Update partial = speech.acceptReader(1, Collections.singletonList("نص مختلف"), false, 0);
            queue.offer(partial, 0, true);
            VoiceDispatchQueue.Ticket local = queue.poll(0);
            VoiceTranscript.Update done = speech.acceptReader(1, Collections.singletonList("نص مختلف"), true, 20);
            if (deliveredEarly) require(!queue.offer(done, 20, true), "The active local owner stays exclusive");
            queue.complete(local.id, false);
            if (!deliveredEarly) queue.offer(done, 20, true);
            VoiceDispatchQueue.Ticket discovery = queue.poll(20);
            require(discovery != null && discovery.update == done, "An unresolved local partial retains the real provider final");
            queue.complete(discovery.id, false);
            require(queue.poll(21) == null, "No retry after the final");
        }
    }

    private static void endingDuringBacklog() {
        for (int count = 0; count <= VoiceDispatchQueue.MAX_PENDING_FOLLOW_FINALS; count++) {
            VoiceTranscript speech = new VoiceTranscript();
            VoiceDispatchQueue queue = new VoiceDispatchQueue();
            queue.offer(speech.acceptReader(1, List.of("لله رب العالمين"), false, 0), 0, true);
            VoiceDispatchQueue.Ticket held = queue.poll(0);
            VoiceTranscript.Update ending = speech.acceptReader(1, List.of("لله رب العالمين"), true, 10);
            queue.offer(ending, 10, true);
            for (int i = 0; i < count; i++)
                queue.offer(speech.acceptReader(i + 2, List.of("الرحمن"), true, 20 + i), 20 + i, true);
            VoiceTranscript.Update partial = speech.acceptReader(count + 2, List.of("الرحيم"), false, 40);
            queue.offer(partial, 40, true);
            require(!queue.completeAwaitingEnding(held.id + 1), "An unrelated ticket cannot release an ending");
            require(queue.completeAwaitingEnding(held.id), "The worker can request the committed ending");
            if (count < VoiceDispatchQueue.MAX_PENDING_FOLLOW_FINALS) {
                VoiceDispatchQueue.Ticket first = queue.poll(50);
                require(first != null && first.update == ending, "Deliver the original ending before later words");
                queue.complete(first.id);
            }
            for (int i = 0; i < count; i++) {
                VoiceDispatchQueue.Ticket next = queue.poll(50);
                require(next != null && next.update.utteranceId == i + 2, "Keep the newest finals in order on overflow");
                queue.complete(next.id);
            }
            VoiceDispatchQueue.Ticket newest = queue.poll(50);
            require(newest != null && newest.update == partial, "The next partial survives the confirmation");
            queue.complete(newest.id);
            require(!queue.hasPending(), "There is no repeat confirmation");
        }
    }

    private static void duplicateFinal(){
        VoiceTranscript transcript=new VoiceTranscript();VoiceDispatchQueue queue=new VoiceDispatchQueue();
        VoiceTranscript.Update partial=transcript.accept(1,Collections.singletonList("कुत्ता पानी"),false,0);
        queue.offer(partial,0);require(queue.poll(119)==null,"An unstable first partial has a short settle window");
        VoiceDispatchQueue.Ticket ticket=queue.poll(120);require(ticket!=null,"Stable partial can search before finality");
        VoiceTranscript.Update done=transcript.accept(1,Collections.singletonList("कुत्ता पानी"),true,130);
        require(done!=null&&done.isFinal&&!done.retrievalChanged,"Final publication is separate from text identity");
        require(!queue.offer(done,130)&&!queue.hasPending(),"Same-word final does not duplicate the in-flight retrieval");
        queue.complete(ticket.id);
        require(queue.nextDelayMs(500)==Long.MAX_VALUE&&queue.poll(500)==null,"There is no trailing duplicate search after finality");
    }

    private static void orderedAlternatives(){
        VoiceTranscript transcript=new VoiceTranscript();VoiceDispatchQueue queue=new VoiceDispatchQueue(3);
        queue.offer(transcript.accept(1,Arrays.asList("one","two","three","four","five"),false,0),0);
        VoiceDispatchQueue.Ticket first=queue.poll(120);require(first!=null,"Initial N-best ticket exists");
        VoiceTranscript.Update lowRank=transcript.accept(1,Arrays.asList("one","two","three","different fourth","different fifth"),false,150);
        require(lowRank.retrievalChanged&&!queue.offer(lowRank,150),"Changes outside the consumer's top-three budget do not churn retrieval");
        VoiceTranscript.Update reordered=transcript.accept(1,Arrays.asList("two","one","three","four","five"),false,200);
        require(queue.offer(reordered,200)&&queue.hasPending(),"A provider's changed primary/secondary order remains meaningful");
        queue.complete(first.id);VoiceDispatchQueue.Ticket second=queue.poll(320);
        require(second!=null&&second.update.hypotheses.get(0).equals("two"),"The queue preserves provider order, not a sorted alternative set");
    }

    private static void staleCompletionAndReset(){
        VoiceTranscript transcript=new VoiceTranscript();VoiceDispatchQueue queue=new VoiceDispatchQueue();
        VoiceTranscript.Update old=transcript.accept(1,Collections.singletonList("older text"),false,0);
        queue.offer(old,0);VoiceDispatchQueue.Ticket first=queue.poll(120);
        queue.reset();require(!queue.isBusy()&&!queue.hasPending(),"Stop/reset removes all pending and active ownership");
        transcript.reset();VoiceTranscript.Update fresh=transcript.accept(1,Collections.singletonList("newer text"),true,130);
        queue.offer(fresh,130);VoiceDispatchQueue.Ticket second=queue.poll(130);
        require(second!=null&&second.id!=first.id,"Reset never reuses an in-flight ticket identity");
        require(!queue.complete(first.id)&&queue.isActive(second.id),"Late completion from an old session is fenced");
        queue.offer(old,140);require(queue.isLatest(second.id)&&!queue.hasPending(),"An older published revision cannot overwrite newer text");
        require(queue.complete(second.id)&&!queue.complete(second.id),"Each ticket completes at most once");
    }

    private static void negationCorrection(){
        VoiceTranscript transcript=new VoiceTranscript();VoiceDispatchQueue queue=new VoiceDispatchQueue();
        queue.offer(transcript.accept(1,Collections.singletonList("يدخل الجنة"),false,0),0);
        VoiceDispatchQueue.Ticket first=queue.poll(120);
        VoiceTranscript.Update correction=transcript.accept(1,Collections.singletonList("لا يدخل الجنة"),true,150);
        queue.offer(correction,150);queue.complete(first.id);
        VoiceDispatchQueue.Ticket finalText=queue.poll(150);
        require(finalText!=null&&finalText.update.hypotheses.get(0).equals("لا يدخل الجنة"),"A final adding negation is never hidden by a similarity/length stability heuristic");
    }

    private static void failedWorkAllowsLaterSpeechRetry(){
        VoiceTranscript transcript=new VoiceTranscript();VoiceDispatchQueue queue=new VoiceDispatchQueue();
        queue.offer(transcript.accept(1,Collections.singletonList("same remembered phrase"),true,0),0);
        VoiceDispatchQueue.Ticket failed=queue.poll(0);
        require(queue.complete(failed.id,false),"Failure releases only its active ticket");
        require(!queue.hasPending()&&queue.nextDelayMs(100)==Long.MAX_VALUE&&queue.poll(100)==null,
            "Failure itself never creates an automatic retry loop");
        VoiceTranscript.Update spokenAgain=transcript.accept(2,Collections.singletonList("same remembered phrase"),true,6001);
        require(queue.offer(spokenAgain,6001),"A new speech revision can retry the same query after failed work");
        VoiceDispatchQueue.Ticket retry=queue.poll(6001);
        require(retry!=null&&retry.id!=failed.id,"Retry receives a new active ticket");
        require(!queue.complete(failed.id,false)&&queue.isActive(retry.id)&&queue.isLatest(retry.id),
            "A stale failed completion cannot clear the current query's active state or dedup identity");
        queue.complete(retry.id);
        require(!queue.offer(transcript.accept(3,Collections.singletonList("same remembered phrase"),true,12002),12002),
            "Successfully completed identical text remains deduplicated");

        queue.reset();transcript.reset();
        queue.offer(transcript.accept(1,Collections.singletonList("first phrase"),true,13000),13000);
        VoiceDispatchQueue.Ticket older=queue.poll(13000);
        VoiceTranscript.Update newest=transcript.accept(2,Collections.singletonList("newest phrase"),true,19001);
        queue.offer(newest,19001);
        require(queue.complete(older.id,false)&&queue.hasPending(),"Failure preserves the newest pending speech");
        VoiceDispatchQueue.Ticket next=queue.poll(19001);
        require(next!=null&&next.update==newest,"Pending work is dispatched instead of retrying the failed older query");
    }

    private static void followEndpointProvenance(){
        VoiceTranscript transcript=new VoiceTranscript();
        VoiceDispatchQueue follow=new VoiceDispatchQueue(),search=new VoiceDispatchQueue();
        String words=words(24);
        VoiceTranscript.Update partial=transcript.accept(1,Collections.singletonList(words),false,0);
        follow.offer(partial,0,true);search.offer(partial,0);
        VoiceDispatchQueue.Ticket first=follow.poll(120),firstSearch=search.poll(120);
        require(first!=null&&firstSearch!=null,"Both consumers can dispatch the same provisional text");
        VoiceTranscript.Update finalText=transcript.accept(1,Collections.singletonList(words),true,130);
        require(!follow.offer(finalText,130,true)&&!search.offer(finalText,130),
            "Finality alone creates no duplicate work for follow or search");
        follow.complete(first.id);search.complete(firstSearch.id);
        VoiceTranscript.Update next=transcript.accept(2,Collections.singletonList(words),true,200);
        require(next.primaryContextHypotheses.equals(finalText.primaryContextHypotheses)
                &&next.hypotheses.equals(finalText.hypotheses),"Repeated endpoints can have identical rolling query text");
        require(next.previousUtteranceId==1&&next.previousPrimaryText.equals(words),
            "The next endpoint carries the actual prior final needed for continuity proof");
        require(follow.offer(next,200,true),"Follow must receive a new endpoint even when its rolling text repeats");
        require(!search.offer(next,200),"Search still deduplicates identical rolling retrieval text across endpoints");
        VoiceDispatchQueue.Ticket second=follow.poll(200);
        require(second!=null&&second.update==next&&second.id!=first.id,"The newly attested endpoint owns fresh follow work");
        require(!follow.complete(first.id)&&follow.isActive(second.id),"Old endpoint completion cannot release the current follow owner");
    }

    private static void followClippedCorrection(){
        VoiceTranscript transcript=new VoiceTranscript();VoiceDispatchQueue follow=new VoiceDispatchQueue();
        VoiceDispatchQueue search=new VoiceDispatchQueue();String tail=words(48);
        VoiceTranscript.Update partial=transcript.accept(1,Collections.singletonList(tail),false,0);
        follow.offer(partial,0,true);search.offer(partial,0);
        VoiceDispatchQueue.Ticket first=follow.poll(120);require(first!=null&&search.poll(120)!=null,"The uncut endpoint initially dispatches");
        VoiceTranscript.Update corrected=transcript.accept(1,Collections.singletonList("لا distant "+tail),false,150);
        require(corrected!=null&&!partial.primaryTextTruncated&&corrected.primaryTextTruncated,
            "A provider correction beyond the display window publishes its lost-evidence state");
        require(partial.utteranceHypotheses.equals(corrected.utteranceHypotheses)
                &&partial.primaryContextHypotheses.equals(corrected.primaryContextHypotheses),
            "A clipped negative can change provenance while all visible retrieval text stays identical");
        require(follow.offer(corrected,150,true)&&follow.hasPending(),
            "Clipped primary evidence must reach the tracker instead of leaving an uncut continuation proof cached");
        require(!follow.isLatest(first.id),"The old uncut follow result is no longer the latest evidence");
        require(!search.offer(corrected,150),"A provenance-only correction does not rerun unchanged search text");
        follow.complete(first.id);VoiceDispatchQueue.Ticket updated=follow.poll(320);
        require(updated!=null&&updated.update==corrected,"Follow dispatch retains the exact truncated update");
        VoiceTranscript.Update done=transcript.accept(1,Collections.singletonList("لا distant "+tail),true,330);
        require(!follow.offer(done,330,true)&&!follow.hasPending(),"An identical truncated final does not duplicate corrected work");
    }

    private static void followAlternativeEvidence(){
        VoiceTranscript transcript=new VoiceTranscript();VoiceDispatchQueue follow=new VoiceDispatchQueue(3);
        String tail=words(24);
        VoiceTranscript.Update partial=transcript.accept(1,Arrays.asList("one "+tail,"two "+tail,"three "+tail,"four "+tail,"five "+tail),false,0);
        require(partial.primaryContextHypotheses.size()==1,"Distinct endpoint alternatives may collapse to one rolling tail");
        follow.offer(partial,0,true);VoiceDispatchQueue.Ticket first=follow.poll(120);require(first!=null,"Initial endpoint alternatives dispatch");
        VoiceTranscript.Update unused=transcript.accept(1,Arrays.asList("one "+tail,"two "+tail,"three "+tail,"different fourth "+tail,"different fifth "+tail),false,150);
        require(!follow.offer(unused,150,true),"Alternatives outside the reader's top-three budget do not create follow churn");
        VoiceTranscript.Update revised=transcript.accept(1,Arrays.asList("one "+tail,"لا two "+tail,"three "+tail,"four "+tail,"five "+tail),false,180);
        require(revised.primaryContextHypotheses.equals(partial.primaryContextHypotheses),"The revised negative is before the rolling search cutoff");
        require(follow.offer(revised,180,true),"Changed current alternatives consumed by continuity proof must dispatch despite the same rolling tail");
        follow.complete(first.id);VoiceDispatchQueue.Ticket latest=follow.poll(320);
        require(latest!=null&&latest.update.utteranceHypotheses.get(1).startsWith("لا two"),"The endpoint alternative keeps its original negative and provider order");
    }

    private static void followBurstOwnership(){
        VoiceTranscript transcript=new VoiceTranscript();VoiceDispatchQueue follow=new VoiceDispatchQueue();String words=words(24);
        follow.offer(transcript.accept(1,Collections.singletonList(words),true,0),0,true);
        VoiceDispatchQueue.Ticket active=follow.poll(0);require(active!=null,"Initial follow endpoint owns the worker");
        VoiceTranscript.Update newest=null;
        for(int id=2;id<=64;id++){
            newest=transcript.accept(id,Collections.singletonList(words),true,id*10);
            require(follow.offer(newest,id*10,true)&&follow.hasPending(),"Later finals retain a bounded suffix of endpoint evidence");
            require(follow.poll(id*10)==null&&follow.isActive(active.id),"Endpoint provenance changes never start concurrent follow workers");
        }
        follow.complete(active.id);
        for(int id=62;id<=64;id++){
            VoiceDispatchQueue.Ticket retained=follow.poll(640);
            require(retained!=null&&retained.update.utteranceId==id,"A long burst retains exactly the three newest finals in endpoint order");
            require(!follow.complete(active.id)&&follow.isActive(retained.id),"Stale completion remains fenced under endpoint bursts");
            require(follow.isLatest(retained.id)==(id==64),"Only the last retained endpoint is also the latest recognized evidence");
            if(id==64)require(retained.update==newest,"Overflow preserves the newest immutable transcript update");
            follow.complete(retained.id);
        }
        require(follow.poll(640)==null&&!follow.hasPending(),"Draining a long burst never replays an unbounded final backlog");
        follow.offer(transcript.accept(65,Collections.singletonList(words),true,650),650,true);
        VoiceDispatchQueue.Ticket beforeReset=follow.poll(650);
        follow.offer(transcript.accept(66,Collections.singletonList(words),true,660),660,true);
        follow.offer(transcript.accept(67,Collections.singletonList(words),false,670),670,true);
        follow.reset();require(!follow.hasPending()&&!follow.isBusy(),"Reset clears every follow evidence owner");
        transcript.reset();follow.offer(transcript.accept(1,Collections.singletonList(words),true,680),680,true);
        VoiceDispatchQueue.Ticket afterReset=follow.poll(680);
        require(afterReset!=null&&afterReset.id!=beforeReset.id&&!follow.complete(beforeReset.id)
                &&follow.isActive(afterReset.id),"Late completion cannot release a new owner after finals and partials were reset");
    }

    private static void followFinalSourceContinuity(){
        FollowFixture source=new FollowFixture();VoiceTranscript words=new VoiceTranscript();VoiceDispatchQueue follow=new VoiceDispatchQueue();
        VoiceTranscript.Update first=words.accept(1,Collections.singletonList(source.ayahs.get(0).arabic),true,1000);
        follow.offer(first,1000,true);VoiceDispatchQueue.Ticket held=follow.poll(1000);
        VoiceTranscript.Update second=words.accept(2,Collections.singletonList(source.ayahs.get(1).arabic),true,2000);
        VoiceTranscript.Update third=words.accept(3,Collections.singletonList(source.ayahs.get(2).arabic),true,3000);
        follow.offer(second,2000,true);follow.offer(third,3000,true);
        require(follow.poll(3000)==null&&follow.isActive(held.id),"Three real source endpoints still share one held retrieval");
        require(source.deliver(held.update,3000)!=null,"The held first endpoint confirms the original negative ayah");
        follow.complete(held.id);
        VoiceDispatchQueue.Ticket next=follow.poll(3001);
        VoiceFollowTracker.Candidate advanced=source.deliver(next.update,3001);
        require(advanced!=null&&advanced.id.equals("Q:92:16"),
            "A held 92:15 lookup must not coalesce away the source proof from final 92:16 before 92:17 arrives");
        require(next.update==second&&advanced.match.activeText(source.ayahs.get(1).arabic).equals("وَتَوَلَّىٰ"),
            "The retained final has its actual primary and original last-word offsets");
        follow.complete(next.id);next=follow.poll(3002);advanced=source.deliver(next.update,3002);
        require(next.update==third&&advanced!=null&&advanced.id.equals("Q:92:17")
                &&advanced.match.activeText(source.ayahs.get(2).arabic).equals("ٱلْأَتْقَى"),
            "Chronological final delivery carries exact source completion through 92:17");
        follow.complete(next.id);
        require(!follow.hasPending()&&follow.poll(3003)==null,"Each retained endpoint is consumed once without a retry loop");
        require(first.utteranceHypotheses.get(0).equals(source.ayahs.get(0).arabic)
                &&second.utteranceHypotheses.get(0).equals(source.ayahs.get(1).arabic)
                &&third.utteranceHypotheses.get(0).equals(source.ayahs.get(2).arabic),
            "Dispatch changes neither recognized primary text nor the original scripture fixture");
    }

    private static void followPartialFinalOrder(){
        VoiceTranscript words=new VoiceTranscript();VoiceDispatchQueue follow=new VoiceDispatchQueue();
        follow.offer(words.accept(1,Collections.singletonList("first source"),true,0),0,true);
        VoiceDispatchQueue.Ticket held=follow.poll(0);
        VoiceTranscript.Update second=words.accept(2,Collections.singletonList("second source"),true,100);
        follow.offer(second,100,true);
        follow.offer(words.accept(3,Collections.singletonList("third tentative"),false,200),200,true);
        follow.offer(words.accept(3,Collections.singletonList("third corrected"),false,210),210,true);
        VoiceTranscript.Update third=words.accept(3,Collections.singletonList("third corrected"),true,220);
        follow.offer(third,220,true);
        follow.offer(words.accept(4,Collections.singletonList("fourth tentative"),false,230),230,true);
        VoiceTranscript.Update fourth=words.accept(4,Collections.singletonList("fourth corrected"),false,240);
        follow.offer(fourth,240,true);
        require(follow.offer(second,245,true)&&follow.isActive(held.id),"A stale offered revision cannot replace any retained final or latest partial");
        follow.complete(held.id);
        VoiceDispatchQueue.Ticket issued=follow.poll(250);
        require(issued!=null&&issued.update==second,"Later provisional words do not overwrite a finalized predecessor");
        follow.complete(issued.id);issued=follow.poll(250);
        require(issued!=null&&issued.update==third&&issued.update.isFinal,"A same-endpoint final replaces its pending partial exactly once");
        follow.complete(issued.id);
        require(follow.nextDelayMs(250)==0,"Speech immediately after buffered finals has no search cooldown");
        issued=follow.poll(250);
        require(issued!=null&&issued.update==fourth,"Only the latest provisional correction survives behind retained finals");
        follow.complete(issued.id);require(!follow.hasPending(),"Intermediate partial hypotheses never accumulate");
    }

    private static void followDedupKeepsFinals(){
        VoiceTranscript words=new VoiceTranscript();VoiceDispatchQueue follow=new VoiceDispatchQueue();
        follow.offer(words.accept(1,Collections.singletonList("first source"),true,0),0,true);
        VoiceDispatchQueue.Ticket held=follow.poll(0);
        VoiceTranscript.Update second=words.accept(2,Collections.singletonList("second source"),true,100);
        follow.offer(second,100,true);
        VoiceTranscript.Update partial=words.accept(3,Collections.singletonList("third source"),false,120);
        follow.offer(partial,120,true);
        // The normal transcript fences callbacks for an already finalized endpoint.
        // Exercise the queue's defensive dedup path with a fresh immutable replay revision.
        require(follow.offer(replay(1,"first source",10),130,true)&&follow.hasPending(),
            "An active endpoint duplicate cannot erase another retained final or partial");
        follow.complete(held.id);
        require(follow.offer(replay(1,"first source",11),140,true)&&follow.hasPending(),
            "A last-issued endpoint duplicate cannot erase another retained final or partial");
        VoiceDispatchQueue.Ticket next=follow.poll(140);
        require(next!=null&&next.update==second,"Both duplicate paths preserve the pending predecessor's exact update");
        follow.complete(next.id);next=follow.poll(340);
        require(next!=null&&next.update==partial,"Duplicate handling also preserves newer provisional text");
        follow.complete(next.id);require(!follow.hasPending(),"Duplicate endpoints themselves do not add jobs");
    }

    private static void followQueuedFinalCorrection(){
        FollowFixture source=new FollowFixture();VoiceTranscript words=new VoiceTranscript();VoiceDispatchQueue follow=new VoiceDispatchQueue();
        follow.offer(words.accept(1,Collections.singletonList(source.ayahs.get(0).arabic),true,1000),1000,true);
        VoiceDispatchQueue.Ticket held=follow.poll(1000);
        follow.offer(words.accept(2,Collections.singletonList(source.ayahs.get(1).arabic),true,2000),2000,true);
        VoiceTranscript.Update staleSuccessor=words.accept(3,Collections.singletonList(source.ayahs.get(2).arabic),true,3000);
        follow.offer(staleSuccessor,3000,true);
        VoiceTranscript revised=new VoiceTranscript();
        revised.accept(1,Collections.singletonList(source.ayahs.get(0).arabic),true,1000);
        revised.accept(2,Collections.singletonList("revised prefix"),false,2100);
        revised.accept(2,Collections.singletonList("revised prefix again"),false,2200);
        VoiceTranscript.Update correction=revised.accept(2,Collections.singletonList(source.ayahs.get(1).arabic+" لا"),true,2300);
        follow.offer(correction,3100,true);
        require(source.deliver(held.update,3100)!=null,"A delayed correction cannot change the earlier source endpoint");
        follow.complete(held.id);VoiceDispatchQueue.Ticket next=follow.poll(3101);
        require(next!=null&&next.update==correction,"A correction replaces its queued endpoint in place, ahead of successors");
        require(source.deliver(next.update,3101)==null,"The replacement's newly spoken negative is not consumed as source proof");
        follow.complete(next.id);next=follow.poll(3102);
        require(next!=null&&next.update==staleSuccessor,"Replacement neither reorders nor invents a corrected successor snapshot");
        require(source.deliver(next.update,3102)==null&&source.current==0,
            "A successor captured before that correction cannot bypass the tracker's monotonic revision guard");
        follow.complete(next.id);require(!follow.hasPending(),"A corrected queued endpoint occupies one bounded slot");
    }

    private static void followOverflowSourceSafety(){
        FollowFixture source=new FollowFixture();VoiceTranscript words=new VoiceTranscript();VoiceDispatchQueue follow=new VoiceDispatchQueue();
        follow.offer(words.accept(1,Collections.singletonList(source.ayahs.get(0).arabic),true,1000),1000,true);
        VoiceDispatchQueue.Ticket held=follow.poll(1000);
        String nextSource=source.ayahs.get(1).arabic;
        int boundary=nextSource.indexOf(' ');
        String prefix=nextSource.substring(0,boundary),remainder=nextSource.substring(boundary+1);
        // The omitted first prefix cannot be attested by later repeated one-word prefixes.
        // Keep this under ten words so independent whole-ayah recall cannot mask the gap.
        for(int id=2;id<=5;id++)follow.offer(words.accept(id,Collections.singletonList(id==5?remainder:prefix),true,1000+id*100),1000+id*100,true);
        require(source.deliver(held.update,2000)!=null,"The first source is independently confirmed before overflow drains");
        follow.complete(held.id);
        for(int id=3;id<=5;id++){
            VoiceDispatchQueue.Ticket next=follow.poll(2000+id);
            require(next!=null&&next.update.utteranceId==id,"Overflow retains only the three newest finalized endpoints");
            VoiceFollowTracker.Candidate recovered=source.deliver(next.update,2000+id);
            require(recovered==null,
                "A dropped predecessor cannot become consumed proof even when intervening endpoints repeat its source words: endpoint="+id
                    +" accepted="+(recovered==null?"none":recovered.id)+" primary="+next.update.primaryContextHypotheses);
            follow.complete(next.id);
        }
        require(source.current==0&&!follow.hasPending(),"Overflow favors abstention over an inferred source jump and drains bounded work");
    }

    private static void followFinalNegation(){
        FollowFixture source=new FollowFixture();VoiceTranscript words=new VoiceTranscript();VoiceDispatchQueue follow=new VoiceDispatchQueue();
        follow.offer(words.accept(1,Collections.singletonList(source.ayahs.get(0).arabic),false,1000),1000,true);
        VoiceDispatchQueue.Ticket held=follow.poll(1120);
        VoiceTranscript.Update negative=words.accept(1,Collections.singletonList(source.ayahs.get(0).arabic+" لا"),true,1200);
        follow.offer(negative,1200,true);
        follow.offer(words.accept(2,Collections.singletonList(source.ayahs.get(1).arabic),true,1300),1300,true);
        follow.offer(words.accept(3,Collections.singletonList(source.ayahs.get(2).arabic),true,1400),1400,true);
        require(source.deliver(held.update,1500)!=null,"The original partial can initially look like a complete source ayah");
        follow.complete(held.id);
        for(int index=0;index<3;index++){
            VoiceDispatchQueue.Ticket next=follow.poll(1501+index);
            require(next!=null&&(index!=0||next.update==negative),"The changed final reaches source validation before later endpoints");
            require(source.deliver(next.update,1501+index)==null,"A final negative invalidates the provisional completion instead of authorizing successors");
            follow.complete(next.id);
        }
        require(source.current==0&&!follow.hasPending(),"Final buffering never lowers negative-boundary or source-continuity gates");
    }

    private static void searchFinalsRemainNewest(){
        VoiceTranscript words=new VoiceTranscript();VoiceDispatchQueue search=new VoiceDispatchQueue();
        search.offer(words.accept(1,Collections.singletonList("first query"),true,0),0);
        VoiceDispatchQueue.Ticket held=search.poll(0);VoiceTranscript.Update newest=null;
        for(int id=2;id<=8;id++){
            newest=words.accept(id,Collections.singletonList("query "+id),true,id*6000);
            search.offer(newest,id*6000);
            require(search.poll(id*6000)==null&&search.isActive(held.id),"Search final bursts still run only one active retrieval");
        }
        search.complete(held.id);VoiceDispatchQueue.Ticket last=search.poll(48000);
        require(last!=null&&last.update==newest,"Search retains only its latest final even when FOLLOW can retain predecessors");
        search.complete(last.id);require(!search.hasPending()&&search.poll(48001)==null,"Search never replays intermediate finalized queries");
    }

    private static void followFailureKeepsFinals(){
        VoiceTranscript words=new VoiceTranscript();VoiceDispatchQueue follow=new VoiceDispatchQueue();
        follow.offer(words.accept(1,Collections.singletonList("first source"),true,0),0,true);
        VoiceDispatchQueue.Ticket held=follow.poll(0);
        VoiceTranscript.Update second=words.accept(2,Collections.singletonList("second source"),true,100);
        VoiceTranscript.Update third=words.accept(3,Collections.singletonList("third source"),true,200);
        follow.offer(second,100,true);follow.offer(third,200,true);
        require(follow.complete(held.id,false)&&follow.hasPending(),"A failed active lookup retains actual later speech instead of retrying itself");
        VoiceDispatchQueue.Ticket next=follow.poll(200);
        require(next!=null&&next.update==second,"Failure preserves FIFO order of retained finals");
        require(!follow.complete(held.id,false)&&follow.isActive(next.id),"A stale failure cannot release a later active final");
        follow.complete(next.id,false);next=follow.poll(201);
        require(next!=null&&next.update==third,"A second failed lookup still preserves the newest final snapshot");
        follow.complete(next.id,false);require(!follow.hasPending()&&follow.poll(202)==null,"Repeated failure never schedules an automatic queue retry loop");
    }

    private static VoiceTranscript.Update replay(long endpoint,String text,int revision){
        VoiceTranscript transcript=new VoiceTranscript();
        for(int index=1;index<revision;index++)transcript.accept(endpoint,Collections.singletonList("revision "+index),false,index);
        return transcript.accept(endpoint,Collections.singletonList(text),true,revision);
    }

    private static final class FollowFixture {
        // Verbatim source text and zero-based ordinals from the bundled, unchanged asset.
        final List<Ayah> ayahs=Arrays.asList(
            new Ayah(92,15,"لَا يَصْلَىٰهَآ إِلَّا ٱلْأَشْقَى","source-fixture",6072),
            new Ayah(92,16,"ٱلَّذِى كَذَّبَ وَتَوَلَّىٰ","source-fixture",6073),
            new Ayah(92,17,"وَسَيُجَنَّبُهَا ٱلْأَتْقَى","source-fixture",6074));
        final VoiceFollowTracker tracker=new VoiceFollowTracker();int current;
        VoiceFollowTracker.Candidate deliver(VoiceTranscript.Update update,long now){
            Ayah at=ayahs.get(current);List<String> phrases=new ArrayList<>();
            for(String text:update.primaryContextHypotheses){phrases.add(VoiceTranscript.trailingQuery(text,10));if(phrases.size()==3)break;}
            List<VoiceFollowTracker.Candidate> candidates=new ArrayList<>();
            for(Ayah ayah:ayahs){
                VoiceFollowTracker.Match best=null;
                for(String phrase:phrases){
                    VoiceFollowTracker.Match match=VoiceFollowTracker.sourceMatch(ayah.arabic,phrase,tracker.preferredCodePointFor(ayah.id));
                    if(match!=null&&(best==null||better(match,best)))best=match;
                }
                VoiceFollowTracker.Match continuation=tracker.continuationMatch(ayah,update,at.id,at.ordinal);
                if(continuation!=null&&(best==null||better(continuation,best)))best=continuation;
                if(ayah.id.equals(at.id)||ayah.ordinal==at.ordinal+1){
                    VoiceFollowTracker.Match whole=VoiceFollowTracker.wholePrimaryMatch(ayah,update);
                    if(whole!=null&&(best==null||better(whole,best)))best=whole;
                }
                if(best!=null)candidates.add(tracker.quranCandidate(ayah,best,phrases));
            }
            VoiceFollowTracker.Candidate result=tracker.update(candidates,update,VoiceFollowTracker.evidenceKey(phrases),at.id,at.ordinal,now);
            if(result!=null)for(int index=0;index<ayahs.size();index++)if(ayahs.get(index).id.equals(result.id)){current=index;break;}
            return result;
        }
        private static boolean better(VoiceFollowTracker.Match a,VoiceFollowTracker.Match b){
            if(a.tailTokens!=b.tailTokens)return a.tailTokens>b.tailTokens;
            if(a.matched!=b.matched)return a.matched>b.matched;
            if(a.exact!=b.exact)return a.exact>b.exact;
            return a.score>b.score;
        }
    }

    private static String words(int count){
        StringBuilder words=new StringBuilder();for(int i=0;i<count;i++){if(i>0)words.append(' ');words.append("word").append(i);}return words.toString();
    }

    private static void require(boolean condition,String message){checks++;if(!condition)throw new AssertionError(message);}
}

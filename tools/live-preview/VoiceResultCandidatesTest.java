package com.aaris.quran;

import static org.junit.Assert.*;

import android.app.Application;
import android.os.Bundle;
import android.speech.AlternativeSpan;
import android.speech.AlternativeSpans;
import android.speech.SpeechRecognizer;

import com.aaris.quran.core.VoiceTranscript;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

/** Provider metadata is a hypothesis, never permission to replace the heard/source text. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=35,application=Application.class,manifest=Config.NONE)
public final class VoiceResultCandidatesTest {
    @Test public void spanHypothesisRecoversAnArabicWordWithoutRewritingPrimary() {
        String heard="الحمد لله رب العلمين";
        Bundle result=result(heard);
        spans(result,new AlternativeSpan(heard.indexOf("العلمين"),heard.length(),
                Collections.singletonList("العالمين")));
        List<String> candidates=VoiceResultCandidates.read(result);
        assertEquals(Arrays.asList(heard,"الحمد لله رب العالمين"),candidates);
        VoiceTranscript.Update update=new VoiceTranscript().accept(1,candidates,false,100);
        assertEquals("The visible transcript keeps the provider primary",heard,update.displayText);
        assertEquals("The source worker receives the provider alternative",2,update.hypotheses.size());
        assertEquals("Provider-owned Bundle text is untouched",heard,
                result.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).get(0));
    }

    @Test public void wholeResultOrderAndBudgetTakePrecedenceOverSpanMetadata() {
        Bundle result=result("alpha beta","provider second","provider third","provider fourth");
        spans(result,new AlternativeSpan(0,5,Arrays.asList("first","next","last")));
        assertEquals(Arrays.asList("alpha beta","provider second","provider third","provider fourth","first beta"),
                VoiceResultCandidates.read(result));
        result=result("one","two","three","four","five","six");
        spans(result,new AlternativeSpan(0,3,Collections.singletonList("extra")));
        assertEquals(Arrays.asList("one","two","three","four","five"),VoiceResultCandidates.read(result));
    }

    @Test public void whitespaceAndClippedHistoryDuplicatesCannotHideAUsefulSixthResult() {
        Bundle result=result("alpha beta"," alpha beta ","alpha\tbeta","alpha  beta","alpha\u00a0beta","useful alternative");
        assertEquals(Arrays.asList("alpha beta","useful alternative"),VoiceResultCandidates.read(result));
        String tail="word ".repeat(48);
        result=result("one "+tail,"two "+tail,"three "+tail,"four "+tail,"five "+tail,"useful alternative");
        List<String> candidates=VoiceResultCandidates.read(result);
        assertEquals(2,candidates.size());
        assertEquals("The original primary remains untouched","one "+tail,candidates.get(0));
        assertEquals("useful alternative",candidates.get(1));
    }

    @Test public void spanIndexStaysAttachedToItsOwnPrimaryAfterEmptyProviderEntries() {
        Bundle result=result("", "قل هو الله أحد");
        result.putParcelableArrayList(SpeechRecognizer.RESULTS_ALTERNATIVES,new ArrayList<>(Arrays.asList(
                new AlternativeSpans(Collections.singletonList(new AlternativeSpan(0,1,Collections.singletonList("bad")))),
                new AlternativeSpans(Collections.singletonList(new AlternativeSpan(11,14,Collections.singletonList("احد")))))));
        assertEquals(Arrays.asList("قل هو الله أحد","قل هو الله احد"),VoiceResultCandidates.read(result));
    }

    @Test public void malformedOptionalMetadataNeverLosesUsableText() {
        Bundle result=result("قل هو الله أحد");
        result.putString(SpeechRecognizer.RESULTS_ALTERNATIVES,"wrong parcel type");
        assertEquals(Collections.singletonList("قل هو الله أحد"),VoiceResultCandidates.read(result));
        spans(result,new AlternativeSpan(0,500,Collections.singletonList("invalid bounds")));
        assertEquals(Collections.singletonList("قل هو الله أحد"),VoiceResultCandidates.read(result));
        assertTrue(VoiceResultCandidates.read(null).isEmpty());
        assertTrue(VoiceResultCandidates.read(new Bundle()).isEmpty());
    }

    @Test public void replacementCannotSplitUnicodeOrLeaveDanglingMarks() {
        Bundle result=result("🙂 قُلْ");
        spans(result,
                new AlternativeSpan(1,2,Collections.singletonList("bad")),
                new AlternativeSpan(3,4,Collections.singletonList("ك")),
                new AlternativeSpan(3,7,Collections.singletonList("\ud83d")),
                new AlternativeSpan(3,7,Collections.singletonList("قل")));
        assertEquals(Arrays.asList("🙂 قُلْ","🙂 قل"),VoiceResultCandidates.read(result));
    }

    @Test public void spanAlternativesPreserveEveryProtectedNegativeOccurrence() {
        Bundle result=result("لا ريب ولا خوف");
        spans(result,
                new AlternativeSpan(0,6,Collections.singletonList("ريب")),
                new AlternativeSpan(7,14,Collections.singletonList("خوف")),
                new AlternativeSpan(3,6,Collections.singletonList("ريب")));
        assertEquals(Collections.singletonList("لا ريب ولا خوف"),VoiceResultCandidates.read(result));
        result=result("لا ريب لا خوف");
        spans(result,new AlternativeSpan(7,13,Collections.singletonList("خوف")));
        assertEquals("One retained لا cannot stand for both original occurrences",
                Collections.singletonList("لا ريب لا خوف"),VoiceResultCandidates.read(result));
    }

    @Test public void optionalSpansCannotInsertOrReorderNegatives() {
        String words = "كلمة اخرى";
        Bundle result = result(words);
        spans(result, new AlternativeSpan(0, words.length(), Arrays.asList("لا كلمة اخرى", "كلمة اخري")));
        assertEquals(Arrays.asList(words, "كلمة اخري"), VoiceResultCandidates.read(result));
        words = "لا كلمة ولا اخرى";
        result = result(words);
        spans(result, new AlternativeSpan(0, words.length(), Collections.singletonList("ولا كلمة لا اخرى")));
        assertEquals(Collections.singletonList(words), VoiceResultCandidates.read(result));
    }

    @Test public void spanCannotRemoveBareMaBoundary() {
        assertBoundaryRemovalRejected("ما");
    }

    @Test public void spanCannotRemoveWaMaBoundary() {
        assertBoundaryRemovalRejected("وما");
    }

    @Test public void spanCannotRemoveFaMaBoundary() {
        assertBoundaryRemovalRejected("فما");
    }

    @Test public void spanCannotLoseARepeatedBareMaBoundary() {
        assertBoundaryOccurrenceLossRejected("ما");
    }

    @Test public void spanCannotLoseARepeatedWaMaBoundary() {
        assertBoundaryOccurrenceLossRejected("وما");
    }

    @Test public void spanCannotLoseARepeatedFaMaBoundary() {
        assertBoundaryOccurrenceLossRejected("فما");
    }

    @Test public void ordinarySpanCorrectionsKeepAmbiguousBoundariesAndPrimaryText() {
        for(String particle:Arrays.asList("ما","وما","فما")){
            String heard=particle+" رب العلمين";
            Bundle result=result(heard);
            spans(result,new AlternativeSpan(heard.indexOf("العلمين"),heard.length(),
                    Collections.singletonList("العالمين")));
            List<String> candidates=VoiceResultCandidates.read(result);
            assertEquals(particle+" does not prevent an ordinary provider correction",
                    Arrays.asList(heard,particle+" رب العالمين"),candidates);
            VoiceTranscript.Update update=new VoiceTranscript().accept(1,candidates,false,100);
            assertEquals("The visible primary remains exactly what was heard",heard,update.displayText);
            assertEquals("The retained-boundary alternative still reaches matching",2,update.hypotheses.size());
        }
    }

    private static void assertBoundaryRemovalRejected(String particle) {
        String heard=particle+" رب العلمين";
        Bundle result=result(heard);
        spans(result,new AlternativeSpan(0,(particle+" رب").length(),Collections.singletonList("رب")));
        assertEquals("An optional span cannot remove the heard boundary "+particle,
                Collections.singletonList(heard),VoiceResultCandidates.read(result));
    }

    private static void assertBoundaryOccurrenceLossRejected(String particle) {
        String heard=particle+" رب "+particle+" العلمين";
        Bundle result=result(heard);
        spans(result,new AlternativeSpan(heard.lastIndexOf(particle),heard.length(),
                Collections.singletonList("العلمين")));
        assertEquals("One retained "+particle+" cannot stand for both original occurrences",
                Collections.singletonList(heard),VoiceResultCandidates.read(result));
    }

    @Test public void oneUncertainWordCannotCrowdOutTheNextWordInTheLiveBudget() {
        Bundle result=result("الحمد لله رب العلمين");
        spans(result,new AlternativeSpan(0,5,Arrays.asList("حمد","محمد","أحمد","الحامد")),
                new AlternativeSpan(13,20,Collections.singletonList("العالمين")));
        assertEquals(Arrays.asList("الحمد لله رب العلمين","حمد لله رب العلمين","الحمد لله رب العالمين"),
                VoiceResultCandidates.read(result).subList(0,3));
    }

    @Test public void independentSpanAlternativesDoNotCreateUnattestedCombinations() {
        Bundle result=result("alpha beta");
        spans(result,
                new AlternativeSpan(0,5,Collections.singletonList("first")),
                new AlternativeSpan(6,10,Collections.singletonList("second")));
        assertEquals(Arrays.asList("alpha beta","first beta","alpha second"),VoiceResultCandidates.read(result));
        assertFalse(VoiceResultCandidates.read(result).contains("first second"));
    }

    @Test public void optionalExpansionHasHardBoundsAndDeduplicatesWithoutMutatingLists() {
        Bundle result=result("alpha beta","alpha beta");
        List<String> replacements=Arrays.asList("alpha","x".repeat(300),"", "first");
        spans(result,new AlternativeSpan(0,5,replacements));
        assertEquals(Arrays.asList("alpha beta","first beta"),VoiceResultCandidates.read(result));
        assertEquals(4,replacements.size());
        String longPrimary="a ".repeat(4200);
        result=result(longPrimary);
        spans(result,new AlternativeSpan(0,1,Collections.singletonList("replacement")));
        assertEquals(Collections.singletonList(longPrimary),VoiceResultCandidates.read(result));
    }

    private static Bundle result(String... text) {
        Bundle result=new Bundle();
        result.putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION,new ArrayList<>(Arrays.asList(text)));
        return result;
    }

    private static void spans(Bundle result,AlternativeSpan... spans) {
        result.putParcelableArrayList(SpeechRecognizer.RESULTS_ALTERNATIVES,new ArrayList<>(
                Collections.singletonList(new AlternativeSpans(Arrays.asList(spans)))));
    }
}

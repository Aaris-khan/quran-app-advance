package com.aaris.quran;

import android.content.Context;
import com.aaris.quran.core.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Offline diagnostic. Strict first coordinates include repeated phrases and UI-only suggestions. */
public final class VoiceSearchChallenge {
    public static void main(String[] args) throws Exception {
        boolean recordings = args.length > 2 && "recordings".equals(args[2]);
        if (!recordings) for (int hz : new int[]{30,60,120}) glide(hz);
        Context context = new Context(new File(args[0]), new File(args[1]));
        try (ContentStore content = new ContentStore(context);
             TranslationStore translations = new TranslationStore(context);
             BufferedReader input = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8))) {
            if (!recordings) for (int mode = 0; mode < 9; mode++) drop(content, mode);
            SearchEngine engine = content.buildSearch(translations);
            Map<String,int[]> scores = new LinkedHashMap<>();
            for (String line; (line = input.readLine()) != null;) {
                String[] fields = line.split(" ", 3);
                String group = fields[0], expected = "Q:"+fields[1], text = fields[2];
                int[] score = scores.computeIfAbsent(group, k -> new int[2]);
                boolean voice = (score[1] & 1) == 1 || recordings;
                score[1]++;
                if (text.isBlank()) {
                    System.out.printf("%s expected %s first - (no transcript)%n", group, expected);
                    continue;
                }
                List<String> query = List.of(text);
                if (voice) query = new VoiceTranscript().accept(1, query, true, 0).searchHypotheses;
                List<FederatedSearch.Entry> results = FederatedSearch.merge(
                        FederatedSearch.quran(content, () -> engine, query, UnifiedQuery.QURAN, voice, null), null);
                String actual = results.isEmpty() ? "-" : results.get(0).id;
                if (expected.equals(actual)) score[0]++;
                else System.out.printf("%s expected %s first %s input %s%n", group, expected, actual, text);
            }
            scores.forEach((group, score) -> System.out.printf("%s rank one %d/%d%n", group, score[0], score[1]));
        }
    }

    private static void glide(int hz) throws Exception {
        VoiceGlideMotion motion = new VoiceGlideMotion(1);
        // This same diagnostic can run on a checkout predating line-distance sampling.
        java.lang.reflect.Method line;
        try { line = VoiceGlideMotion.class.getMethod("onLine",long.class,double.class,boolean.class); }
        catch (NoSuchMethodException old) { line = null; }
        int y = 0, target = 0, max = 0, outside = 0, biggest = 0;
        for (int frame = 0; frame < hz*10; frame++) {
            if (frame % (hz/2) == 0) {
                long now = frame*1000L/hz;
                if (frame > 0) target += frame % (hz*2) == 0 ? 120 : 205;
                motion.onTarget(now,false,1);
                if (line != null) line.invoke(motion,now,(double)target,false);
            }
            int step = motion.step(target-y,1./hz);
            biggest = Math.max(biggest,step);
            y += step;
            max = Math.max(max,target-y);
            if (target-y > 300) outside++;
        }
        System.out.printf("Glide %d Hz peak lag %d dp, %d frames over 300 dp, max step %d dp%n",
                hz, max, outside, biggest);
    }

    private static void drop(ContentStore content, int mode) {
        int eligible = 0, locked = 0, recovered = 0, wrong = 0;
        for (int s = 1; s <= 114; s++) {
            for (int i = 1; i < content.surah(s).count; i++) {
                Ayah a = content.ayah("Q:"+s+":"+i), b = content.ayah("Q:"+s+":"+(i+1));
                List<String> left = TextMatch.tokens(a.arabic), right = TextMatch.tokens(b.arabic);
                if (left.size() < 4 || right.size() < 3) continue;
                // Mode 3 finishes the previous ayah. Only two new words are
                // available and a stale alternative repeats its last three.
                // Mode 4 also loses the space between the two new words.
                // Modes 5–6 get just two words after an omitted ending.
                // Modes 7–8 cover one joined pair plus a third word.
                boolean complete = mode == 3 || mode == 4 || mode == 7;
                int end = complete ? left.size() : left.size()-1;
                if (!complete && (VoiceTranscript.preserveBoundaryWord(left.get(end))
                        || VoiceTranscript.preserveBoundaryWord(left.get(end-1)))) continue;
                eligible++;
                RecitationReplay.Reader reader = new RecitationReplay.Reader(content, a.id);
                String before = String.join(" ", left.subList(Math.max(0,end-7), end));
                VoiceFollowTracker.Candidate lock = reader.accept(1, before, true, 0);
                if (lock == null || !lock.id.equals(a.id) || lock.match.activeWordIndex != end-1) continue;
                locked++;
                int fresh = mode >= 3 && mode <= 6 ? 2 : 3;
                String next = String.join(mode == 4 || mode == 6 ? "" : " ", right.subList(0,fresh));
                if (mode == 7) next = right.get(0)+right.get(1)+" "+right.get(2);
                if (mode == 8) next = right.get(0)+" "+right.get(1)+right.get(2);
                List<String> heard = mode == 0 || mode >= 5 ? List.of(next) : mode == 1 ? List.of("ضجيج "+next)
                        : List.of(next, String.join(" ",left.subList(left.size()-3,left.size())));
                VoiceFollowTracker.Candidate target = reader.accept(2, heard, false, 430);
                if (target == null) continue;
                if (target.id.equals(b.id) && target.match.activeWordIndex == fresh-1) recovered++;
                else if (!target.id.equals(a.id) || target.match.activeWordIndex < end-1) wrong++;
            }
        }
        System.out.printf("drop mode=%d eligible=%d initial=%d recovered=%d wrong=%d%n",
                mode, eligible, locked, recovered, wrong);
    }
}

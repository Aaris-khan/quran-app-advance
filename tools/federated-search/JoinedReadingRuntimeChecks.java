package com.aaris.quran;

import com.aaris.quran.core.*;
import java.io.File;
import java.sql.*;
import java.util.*;

/** Simulated provider partials. Each record is already open, with no prior reader position. */
public final class JoinedReadingRuntimeChecks {
    private static final List<String> PREFACE = List.of("بسم", "الله", "الرحمن", "الرحيم");

    private static boolean eligible(String word) {
        return word.length() >= 2 && !TextMatch.negative(word) && !List.of("ما", "وما", "فما").contains(word)
                && word.codePoints().allMatch(c -> Character.isLetter(c)
                        && Character.UnicodeScript.of(c) == Character.UnicodeScript.ARABIC);
    }

    private static VoiceFollowTracker.Candidate read(String id, String arabic, Ayah ayah, String input) {
        VoiceFollowTracker tracker = new VoiceFollowTracker();
        VoiceTranscript.Update turn = new VoiceTranscript().accept(1, List.of(input), false, 100);
        List<String> primary = turn.primaryContextHypotheses;
        Map<String,VoiceFollowTracker.Candidate> found = new LinkedHashMap<>();
        int ordinal = ayah == null ? -1 : ayah.ordinal;
        if (ayah == null) {
            tracker.new Retrieval(primary).considerCurrentHadith(found, id, arabic, turn);
        } else {
            tracker.addLocalCandidates(found, List.of(ayah), primary, turn, id, ordinal);
        }
        return tracker.update(new ArrayList<>(found.values()), turn, VoiceFollowTracker.evidenceKey(primary),
                id, ordinal, 100);
    }

    private static void check(File asset, String query, boolean quran) throws SQLException {
        int records = 0, located = 0, repeated = 0;
        try (Connection db = DriverManager.getConnection("jdbc:sqlite:file:" + asset.getAbsolutePath() + "?mode=ro");
             Statement sql = db.createStatement(); ResultSet row = sql.executeQuery(query)) {
            while (row.next()) {
                records++;
                String id = row.getString("id"), arabic = row.getString("arabic");
                Ayah ayah = quran ? new Ayah(row.getInt("surah"), row.getInt("number"), arabic,
                        row.getString("sha256"), row.getInt("ordinal")) : null;
                SourceText source = new SourceText(arabic);
                List<String> words = new ArrayList<>();
                for (SourceText.Token token : source.tokens) words.add(TextMatch.normalize(token.key));
                // Take the first eligible pair in the body, independently of the passage matcher.
                int start = quran && words.size() > 4 && words.subList(0, 4).equals(PREFACE) ? 4 : 0;
                for (int i = start; i + 1 < words.size(); i++) {
                    String left = words.get(i), right = words.get(i + 1);
                    if (!eligible(left) || !eligible(right) || left.length() + right.length() < 7) continue;
                    String input = left + right;
                    int occurrences = 0;
                    for (int j = 0; j + 1 < words.size(); j++)
                        if ((words.get(j) + words.get(j + 1)).equals(input)) occurrences++;
                    VoiceFollowTracker.Candidate hit = read(id, arabic, ayah, input);
                    if (occurrences > 1 || words.contains(input)) {
                        if (hit != null) throw new AssertionError("Ambiguous pair moved the reader in " + id);
                        repeated++;
                    } else {
                        if (hit == null || !id.equals(hit.id) || hit.isReposition() || hit.match.matched != 2
                                || hit.match.exact != 0 || hit.match.activeWordIndex != i + 1
                                || !hit.match.activeText(arabic).equals(source.range(i + 1, i + 2).text))
                            throw new AssertionError("Lost original second word in " + id + " at " + i);
                        located++;
                    }
                    break;
                }
            }
        }
        if (records != (quran ? 6236 : 65751) || located < records * .9 || repeated == 0)
            throw new AssertionError("Expected complete source pack and both unique and repeated pairs");
        System.out.println(asset.getName() + " open reader, " + records + " records, " + located
                + " original endpoints, " + repeated + " ambiguous pairs held");
    }

    public static void main(String[] args) throws SQLException {
        check(new File(args[0], "quran.sqlite"), "SELECT id,arabic,surah,number,sha256,ordinal FROM ayah", true);
        check(new File(args[0], "hadith.sqlite"), "SELECT id,arabic FROM hadith", false);
    }
}

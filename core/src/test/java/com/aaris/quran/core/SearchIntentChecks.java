package com.aaris.quran.core;

import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/** Reference intent, normalization interoperability and actual-corpus text ranking checks. */
public final class SearchIntentChecks {
    private static void check(boolean ok,String message){if(!ok)throw new AssertionError(message);}
    private static String encode(String s){return Base64.getEncoder().encodeToString(s.getBytes(StandardCharsets.UTF_8));}
    private static String decode(String s){return new String(Base64.getDecoder().decode(s),StandardCharsets.UTF_8);}
    public static void main(String[] args)throws Exception{
        if(args.length>0&&args[0].equals("lookup")){
            HadithQuery.Lookup lookup=HadithQuery.parse(args[1]).lookup();
            System.out.println(encode(lookup.where));for(String value:lookup.args)System.out.println(encode(value));
            return;
        }
        if(args.length>0&&args[0].equals("phrase")){
            HadithSearchPlan plan=HadithSearchPlan.phrase(HadithQuery.parse(args[1]));
            System.out.println(encode(plan.where));for(String value:plan.args)System.out.println(encode(value));return;
        }
        if(args.length>0&&args[0].equals("candidates")){
            List<String> lines=Files.readAllLines(Paths.get(args[1]),StandardCharsets.UTF_8);
            HadithQuery intent=HadithQuery.parse(decode(lines.get(0)));Map<String,Double> weights=new LinkedHashMap<>();Map<String,List<String>> repairs=new LinkedHashMap<>();
            for(String line:lines.subList(1,lines.size())){
                String[] row=line.split("\\t");String term=decode(row[0]);weights.put(term,Double.parseDouble(row[1]));
                LinkedHashSet<String> alternatives=new LinkedHashSet<>(MeaningSearch.alternatives(term));
                if(row.length>2)alternatives.addAll(Arrays.asList(decode(row[2]).split(" ")));
                repairs.put(term,new ArrayList<>(alternatives));
            }
            List<String> anchors=MeaningSearch.focusTokens(TextMatch.tokens(intent.text));
            HadithSearchPlan plan=HadithSearchPlan.candidates(intent,anchors,repairs,weights);
            System.out.println(encode(plan.where));for(String value:plan.args)System.out.println(encode(value));return;
        }
        if(args.length>0&&args[0].equals("longplan")){
            String value=Files.readString(Paths.get(args[1]),StandardCharsets.UTF_8);
            LongQuery.Plan plan=LongQuery.plan(value);
            System.out.println(plan.segmented?"1":"0");
            System.out.println(plan.sourceWindows);
            for(String window:plan.windows)System.out.println(encode(window));
            return;
        }
        if(args.length>0&&args[0].equals("tokens")){
            for(String line:Files.readAllLines(Paths.get(args[1]),StandardCharsets.UTF_8))
                System.out.println(encode(String.join(" ",TextMatch.tokens(decode(line)))));
            return;
        }
        if(args.length>0&&args[0].equals("romanize")){
            for(String line:Files.readAllLines(Paths.get(args[1]),StandardCharsets.UTF_8))
                System.out.println(encode(MeaningSearch.romanizeHindi(decode(line))));
            return;
        }
        if(args.length>0&&args[0].equals("rank")){
            List<String> lines=Files.readAllLines(Paths.get(args[1]),StandardCharsets.UTF_8);
            String[] heading=lines.get(0).split("\t");List<String> query=TextMatch.tokens(decode(heading[0]));
            String wanted=heading[1];List<String> ids=new ArrayList<>();Map<String,TextMatch> matches=new HashMap<>();
            for(String line:lines.subList(1,lines.size())){
                String[] row=line.split("\t");TextMatch match=TextMatch.compare(query,TextMatch.tokens(decode(row[1])),Collections.emptyMap(),Collections.emptyMap());
                if(match.accepted){ids.add(row[0]);matches.put(row[0],match);}
            }
            ids.sort((a,b)->{int c=TextMatch.compareRank(matches.get(a),matches.get(b));return c!=0?c:a.compareTo(b);});
            check(ids.contains(wanted),"Known Arabic hadith absent from candidates/ranking");
            check(matches.get(wanted).band==TextMatch.Band.HIGH,"Exact text must be a high match");
            check(ids.indexOf(wanted)<10,"Known source should rank in top ten: "+ids.indexOf(wanted));
            System.out.println("Arabic corpus query: PASS; expected rank="+(ids.indexOf(wanted)+1)+", candidates="+(lines.size()-1));
            return;
        }
        String[][] cases={
            {"Sahih Bukhari 556","bukhari","556"},{"sahih al-Bukhari hadith number 556","bukhari","556"},
            {"सही बुखारी ५५६","bukhari","556"},{"صَحِيح الْبُخَارِي ٥٥٦","bukhari","556"},
            {"बुखारी हदीस नं. ५५६","bukhari","556"},{"Bukhari num. 556","bukhari","556"},
            {"صحیح بخاری ۵۵۶","bukhari","556"},{"Sahih Muslim hadith no. 5556","muslim","5556"},
            {"सही मुस्लिम 5 5 5 6","muslim","5556"},{"556 Sahih Muslim","muslim","556"},
            {"Bukhari:556a","bukhari","556a"},{"५ ५ ६","","556"},{"556","","556"},
            {"Sunan Abu Dawud 00556","abudawud","556"},{"Jami at-Tirmidhi 1","tirmidhi","1"}
            ,{"sahih bhukhari 556","bukhari","556"},{"bukahri556","bukhari","556"},
            {"muslem 556","muslim","556"},{"सही भुखारी ५५६","bukhari","556"},
            {"सहीह बुखारि ५५६","bukhari","556"},{"सही bhukhari 556","bukhari","556"},
            {"صحيح البخري ٥٥٦","bukhari","556"},{"صحیح بخری ۵۵۶","bukhari","556"},
            {"556 bukahri","bukhari","556"},{"abu dawod 556","abudawud","556"}
        };
        for(String[] c:cases){HadithQuery q=HadithQuery.parse(c[0]);check(Objects.equals(q.collectionId,c[1].isEmpty()?null:c[1])&&c[2].equals(q.number),"Reference intent: "+c[0]);}
        Map<String,String> longTitles=new LinkedHashMap<>();
        longTitles.put("archive reference example sahih bukhari","bukhari");
        longTitles.put("archive reference source example sahih bukhari","bukhari");
        String spokenNumber="hadith number 1 2 3 4 5 6 7 8";
        for(String value:new String[]{"archiv reference example sahih bukhari "+spokenNumber,
                spokenNumber+" archiv reference example sahih bukhari"}){
            HadithQuery longest=HadithQuery.parse(value,longTitles);
            check(longest.corrected&&"bukhari".equals(longest.collectionId)&&"12345678".equals(longest.number),
                "The longest supported fuzzy-title and spoken-number grammar stays complete: "+value);
        }
        HadithQuery exactLongTitle=HadithQuery.parse("archive reference source example sahih bukhari "+spokenNumber,longTitles);
        check(!exactLongTitle.corrected&&"bukhari".equals(exactLongTitle.collectionId)&&"12345678".equals(exactLongTitle.number),
            "Exact installed titles are not constrained by the fuzzy-title token bound");
        String pastedMemory="remembered source wording ".repeat(20000).trim();
        HadithQuery memory=HadithQuery.parse(pastedMemory);
        check(memory.raw.equals(pastedMemory)&&memory.text.equals(pastedMemory)&&!memory.isHadithIntent()&&!memory.corrected,
            "Skipping impossible fuzzy reference shapes preserves every word of a long memory");
        HadithQuery scopedMemory=HadithQuery.parse("Sahih Muslim "+pastedMemory);
        check("muslim".equals(scopedMemory.collectionId)&&scopedMemory.text.equals(pastedMemory)&&!scopedMemory.corrected,
            "Long remembered wording retains the explicit exact collection scope");
        HadithQuery ambiguousMemory=HadithQuery.parse("Muslim "+pastedMemory);
        check(ambiguousMemory.collectionId==null&&ambiguousMemory.text.equals("muslim "+pastedMemory),
            "The long-input shortcut cannot turn a narrator-like prefix into a collection filter");
        for(String value:new String[]{"Bukhari -1","Bukhari +556","Bukhari 1.2","Bukhari 1-2",
                "Bukhari 1/2","Bukhari 1,2","Bukhari 1. 2","Bukhari ½","Bukhari £1",
                "Bukhari 5%","Bukhari ۵۵۶٫","Bukhari [556]","Bukhari [4] 1","2:3",
                "बुखारी नं. -१","Bukhari num. 5.6","बुखारी हदीस नं. १-२"}){
            HadithQuery malformed=HadithQuery.parse(value);
            check(malformed.invalidReference&&malformed.number==null&&!malformed.isCollectionBrowse(),
                "Numeric punctuation must not manufacture a different Hadith number or browse: "+value);
            try{malformed.lookup();throw new AssertionError("Malformed number obtained a source lookup: "+value);}
            catch(IllegalStateException expected){}
        }
        HadithQuery q=HadithQuery.parse("Bukhari إنما الأعمال بالنيات");
        check(q.collectionId.equals("bukhari")&&q.number==null&&q.text.equals("انما الاعمال بالنيات"),"Collection text intent");
        check(HadithQuery.parse("55 6").number==null,"Do not concatenate ambiguous groups of numbers");
        check(HadithQuery.parse("556").referenceValues().contains("556a"),"Reference suffix family");
        check(!HadithQuery.parse("556").referenceValues().contains("5560"),"Number family boundary");
        check(HadithQuery.parse("556a").referenceValues().size()==1,"Explicit suffix stays exact");
        check(HadithQuery.parse("2:255").number==null,"Quran coordinate is not a Hadith number");
        check(HadithQuery.parse("bhukhari").isCollectionBrowse(),"Typo book browsing");
        for(String value:new String[]{"sahih","sahi","صحيح","सही"}){
            HadithQuery title=HadithQuery.parse(value);check(title.sahihCollections&&title.isCollectionBrowse(),"Sahih title browsing: "+value);
            check(!UnifiedQuery.parse(value,UnifiedQuery.ALL).quran,"Collection titles must not turn into Quran pronunciation guesses");
        }
        check(HadithQuery.parse("sahih 556").sahihCollections,"Ambiguous Sahih reference searches both collections");
        for(String original:new String[]{"Bukhari remembered source words","Sahih Muslim remembered source words",
                "Muwatta Malik remembered source words","Musnad Ahmad remembered source words","sahih","ordinary remembered words"}){
            HadithQuery intent=HadithQuery.parse(original);
            for(String words:new String[]{"1 2 3","صحيح البخاري","Muslim 556"}){
                HadithQuery probe=intent.textProbe(words);
                check(Objects.equals(probe.collectionId,intent.collectionId)&&probe.sahihCollections==intent.sahihCollections,
                    "An extracted probe changed the original collection scope: "+original+" / "+words);
                check(!probe.isReference()&&!probe.isCollectionBrowse()&&!probe.invalidReference
                        &&probe.text.equals(TextMatch.normalize(words)),
                    "An extracted source fragment became a new command or lost literal words: "+words);
            }
        }
        check(!HadithQuery.parse("حدثنا قتيبة بن سعيد حدثنا").isHadithIntent(),"Narration text is not a fuzzy collection title");
        check(!HadithQuery.parse("قال مسلم حدثنا").isHadithIntent(),"Names within prose do not change the scope");
        for(String value:new String[]{"Muslim prayer after fard","मुस्लिम नमाज के बाद","مسلم قال الصلاة","Ahmad narrated this","Malik said this"}){
            check(!HadithQuery.parse(value).isHadithIntent(),"Ambiguous collection-name prefix remains natural prose: "+value);
            UnifiedQuery u=UnifiedQuery.parse(value,UnifiedQuery.ALL);
            check(u.quran&&u.hadith,"Natural prose beginning with an ambiguous title searches both corpora: "+value);
        }
        check(HadithQuery.parse("Sahih Muslim prayer").collectionId.equals("muslim"),"Explicit Sahih Muslim text scope remains available");
        check(HadithQuery.parse("Muslim 556").collectionId.equals("muslim"),"Ambiguous title next to a reference still scopes correctly");
        check(HadithQuery.parse("Musnad Ahmad prayer").collectionId.equals("ahmad"),"Explicit Musnad Ahmad scope remains available");
        for(String value:new String[]{"2:255","٢:٢٥٥","Quran 2:255","कुरान २:२५५","2 255","Q 2/255","Quran: 2.255"}){
            UnifiedQuery u=UnifiedQuery.parse(value,UnifiedQuery.ALL);
            check(u.quran&&!u.hadith&&u.quranText.equals("2:255"),"Quran routing: "+value);
        }
        for(String value:new String[]{"556","Sahih Muslim 5556","صحيح البخاري 1","h:bukhari:1:1"}){
            UnifiedQuery u=UnifiedQuery.parse(value,UnifiedQuery.ALL);check(!u.quran&&u.hadith,"Hadith routing: "+value);
        }
        UnifiedQuery quranOnly=UnifiedQuery.parse("556",UnifiedQuery.QURAN);
        check(quranOnly.quran&&!quranOnly.hadith,"Explicit Quran filter must not be overridden by Hadith-looking input");
        UnifiedQuery hadithOnly=UnifiedQuery.parse("2:255",UnifiedQuery.HADITH);
        check(!hadithOnly.quran&&hadithOnly.hadith,"Explicit Hadith filter must not be overridden by Quran-looking input");
        UnifiedQuery both=UnifiedQuery.parse("إِنَّمَا الْأَعْمَالُ",UnifiedQuery.ALL);
        check(both.quran&&both.hadith,"Arabic text searches both corpora");
        String longFreeText=("remembered context ".repeat(180))+" prayer wudu "+("more notes ".repeat(180));
        UnifiedQuery longAll=UnifiedQuery.parse(longFreeText,UnifiedQuery.ALL);
        check(longAll.quran&&longAll.hadith,"Long free text routes to both corpora without reference parsing");
        check(UnifiedQuery.parse(longFreeText,UnifiedQuery.QURAN).quran&&!UnifiedQuery.parse(longFreeText,UnifiedQuery.QURAN).hadith,
            "Long free text respects Quran-only scope");
        check(!UnifiedQuery.parse(longFreeText,UnifiedQuery.HADITH).quran&&UnifiedQuery.parse(longFreeText,UnifiedQuery.HADITH).hadith,
            "Long free text respects Hadith-only scope");
        check(!UnifiedQuery.parse("الاعمال",UnifiedQuery.HADITH).quran,"Explicit Hadith filter");
        check(TextMatch.normalize("إِنَّمَا الأَعْمَالُ بِالنِّيَّاتِ").equals("انما الاعمال بالنيات"),"Harakat normalization");
        check(TextMatch.normalize("ﻻ\u200f تَقْبَلُ").equals("لا تقبل"),"Copied shaping and bidi controls");
        check(TextMatch.normalize("٥۵५").equals("555"),"Unicode digits");
        check(!TextMatch.normalize("की").equals(TextMatch.normalize("क")),"Preserve Hindi vowel signs");
        check(Arabic.lightFormRelated("النيات","وبالنيات"),"Arabic attached clitic should match its simple form");
        check(Arabic.lightFormRelated("الاعمال","فالاعمال"),"Arabic conjunction/article shadow missing");
        check(!Arabic.lightFormRelated("النيات","الصلاة"),"Arabic light stemming became over-aggressive");
        check(!Arabic.lightFormRelated("سعيد","عيد"),"Single-letter clitic stripping damaged a short lexical word");
        check(!Arabic.lightFormRelated("كتاب","تاب"),"Short lexical kaf was mistaken for an attached clitic");

        TextMatch reordered=TextMatch.compare(
            TextMatch.tokens("بالنيات انما الاعمال"),
            TextMatch.tokens("انما الاعمال بالنيات وانما لكل امرئ ما نوى"),
            Collections.emptyMap(),Collections.emptyMap());
        check(reordered.accepted&&reordered.band==TextMatch.Band.HIGH&&!reordered.phrase,
            "Out-of-order remembered Arabic should remain a strong non-phrase match");

        TextMatch sparse=TextMatch.compare(
            TextMatch.tokens("سماء طريق كتاب ماء رجل بيت سوق ليل انما صباح الاعمال بحر شجر باب بالنيات قلم جبل نور صوت"),
            TextMatch.tokens("انما الاعمال بالنيات وانما لكل امرئ ما نوى"),
            Collections.emptyMap(),Collections.emptyMap());
        check(sparse.accepted&&sparse.coverage<.18,
            "A close cluster of remembered Arabic terms should survive unrelated memory noise");

        StringBuilder remembered=new StringBuilder();
        for(int i=0;i<31;i++)remembered.append(" كلمة").append(i);
        HadithRecallQuery.Plan recall=HadithRecallQuery.plan(remembered.toString());
        check(recall.segmented&&recall.probes.size()>=3&&recall.probes.size()<=8,
            "Medium remembered Hadith passage must use bounded overlapping probes");
        for(String probe:recall.probes)check(TextMatch.tokens(probe).size()<=10,
            "Hadith recall probe exceeded bounded token window");
        check(RecitationAddress.globalNumber(new Ayah(1,1,"","",0))==1,"First ayah audio");
        check(RecitationAddress.globalNumber(new Ayah(1,3,"","",2))==3,"Third ayah audio");
        check(RecitationAddress.globalNumber(new Ayah(2,1,"","",7))==8,"Surah boundary audio");
        check(RecitationAddress.globalNumber(new Ayah(114,6,"","",6235))==6236,"Last ayah audio");
        boolean rejected=false;try{RecitationAddress.globalNumber(new Ayah(1,3,"","",1));}catch(IllegalArgumentException expected){rejected=true;}
        check(rejected,"Mismatched identity must fail, not play another ayah");
        System.out.println("Reference, corpus routing, normalization and audio boundary regressions: PASS");
    }
}

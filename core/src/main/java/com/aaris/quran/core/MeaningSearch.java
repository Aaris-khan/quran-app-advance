package com.aaris.quran.core;

import java.util.*;

/**
 * Search-only multilingual bridges. Nothing returned by this class is scripture or a display
 * translation: aliases and roman shadows are retrieval hints that must always resolve back to
 * immutable source evidence.
 */
public final class MeaningSearch {
    private MeaningSearch() {}

    private static final Map<String,List<String>> ALIASES;
    private static final Map<String,Set<String>> SURFACE_EQUIVALENTS;
    private static final Set<String> FILLER=new HashSet<>(Arrays.asList(
        "के","की","का","को","ने","से","में","पर","कि","था","थे","थी","है","हैं","हो","रहे","रही","रहा","और",
        "aur","ke","ki","ka","ko","ne","se","me","mein","par","tha","the","thi","hai","hain","ho","rahe","rahi","raha",
        "the","a","an","of","to","and","in","is","was","were","that","who","he","she","they","it","his","her","their",
        "ये","यह","कहाँ","लिखा","लिखी","लिखे","बताओ","बताइए","बताये","बताएं","कौन","मुझे",
        "ye","yeh","kahan","likha","likhi","likhe","batao","bataiye","bataye","kaun","mujhe",
        "where","written","mentioned","show","find","please","tell","me","which",
        "देखा","देखे","देखी","करते","करता","करती","करना","बना","बनाते","बनाता","बनाती",
        "dekha","dekhe","dekhi","karte","karta","karti","karna","bana","banate","banata","banati"
    ));
    private static final Set<String> REQUEST_ACTIONS=new HashSet<>(Arrays.asList(
        "खोजो","खोजिए","खोजें","ढूंढो","ढूँढो","ढूंढिए","ढूँढिए","दिखाओ","दिखाइए","दिखाएं",
        "बताओ","बताइए","बताएं","बताये","खोजना","तलाश","ढूँढ़ो","ढूंढ़ो",
        "search","find","show","tell","batao","bataiye","dikhao","dikhaiye","khojo","dhundo","dhoondo",
        "ابحث","اعرض","ارني"
    ));
    private static final Set<String> REQUEST_SOURCES=new HashSet<>(Arrays.asList(
        "आयत","आयतें","आयतों","हदीस","हदीसें","हदीसों","कुरान","क़ुरआन","क़ुरान",
        "ayat","ayaat","ayah","ayahs","verse","verses","hadith","hadiths","hadees","hadeeth","quran",
        "اية","ايات","ايت","حديث","احاديث","قران","القران"
    ));
    private static final Set<String> REQUEST_LINKS=new HashSet<>(Arrays.asList(
        "वाली","वाला","वाले","जिसमें","जिसमे","जिसकी","जिसका","जिसके","जिस","किसमें","किसमे","संबंधित",
        "wali","wala","wale","jisme","jismein","related","about","regarding","containing"
    ));
    private static final Set<String> REQUEST_LOCATIVES=new HashSet<>(Arrays.asList("में","mein","me","in","on","عن"));
    static {
        Map<String,LinkedHashSet<String>> map=new HashMap<>();
        Map<String,LinkedHashSet<String>> surface=new HashMap<>();

        // A surface group is the same lexical item across scripts/spellings. It may retrieve as
        // TEXT MATCH. Semantic neighbours/synonyms are added only to the broader alias group.
        surfaceGroup(surface,"नबी","nabi","نبي");
        surfaceGroup(surface,"रसूल","rasul","رسول");
        surfaceGroup(surface,"सहाबी","sahabi","صحابي");
        surfaceGroup(surface,"वुज़ू","वुजू","वजू","wudu","wuzu","wudhu","vuzu","wazoo","vazoo","وضوء");
        surfaceGroup(surface,"नमाज़","नमाज","namaz");
        surfaceGroup(surface,"salah","salat","صلاة","الصلاة");
        surfaceGroup(surface,"फ़र्ज़","फर्ज","farz","fard","فرض");
        surfaceGroup(surface,"रकात","रकअत","rakat","rakah","rakaa","ركعة");
        surfaceGroup(surface,"सुन्नत","sunnat","sunnah","سنة");
        surfaceGroup(surface,"दुआ","dua","دعاء");
        surfaceGroup(surface,"रोज़ा","रोजा","roza");
        surfaceGroup(surface,"ज़कात","जकात","zakat","زكاة");
        surfaceGroup(surface,"हज","hajj","حج");
        surfaceGroup(surface,"ईमान","iman","إيمان","ايمان");
        surfaceGroup(surface,"जन्नत","jannat","جنة");
        surfaceGroup(surface,"जहन्नम","jahannam","جهنم");
        surfaceGroup(surface,"मस्जिद","masjid","مسجد");
        surfaceGroup(surface,"अज़ान","अजान","azan","adhan","أذان","اذان");
        surfaceGroup(surface,"क़िबला","किबला","qibla","قبلة");
        surfaceGroup(surface,"काबा","kaaba","kaba","كعبة");
        surfaceGroup(surface,"नहीं","नही","nahin","nahi","نہیں","نهيں");
        surfaceGroup(surface,"सब्र","sabr","sabar","صبر","الصبر");
        surfaceGroup(surface,"नीयत","नियत","निय्यत","niyat","niyyah","niya","نية");
        surfaceGroup(surface,"अमल","amal","عمل");
        surfaceGroup(surface,"सदका","सदक़ा","sadaqah","sadaqa","صدقة");
        surfaceGroup(surface,"रहमत","rahmat","رحمة");

        group(map,"नबी","nabi","prophet","نبي");
        group(map,"रसूल","rasul","messenger","رسول");
        group(map,"सहाबी","sahabi","companion","صحابي");
        group(map,"वुज़ू","वुजू","वजू","wudu","wuzu","wudhu","vuzu","wazoo","vazoo","ablution","وضوء");
        group(map,"नमाज़","नमाज","namaz","salah","salat","prayer","صلاة","الصلاة");
        group(map,"फ़र्ज़","फर्ज","farz","fard","obligatory","obligation","فرض");
        // The dual ركعتين explicitly encodes two units; it must not become a singular alias.
        group(map,"रकात","रकअत","rakat","rakah","rakaa","ركعة");
        group(map,"सुन्नत","sunnat","sunnah","سنة");
        group(map,"दुआ","dua","supplication","دعاء");
        group(map,"रोज़ा","रोजा","roza","fasting","صوم","صيام");
        group(map,"ज़कात","जकात","zakat","almsgiving","زكاة");
        group(map,"हज","hajj","pilgrimage","حج");
        group(map,"ईमान","iman","faith","belief","إيمان","ايمان");
        group(map,"जन्नत","jannat","paradise","جنة");
        group(map,"जहन्नम","jahannam","hell","جهنم");
        group(map,"मस्जिद","masjid","mosque","مسجد");
        group(map,"अज़ान","अजान","azan","adhan","أذان","اذان");
        group(map,"क़िबला","किबला","qibla","قبلة");
        group(map,"काबा","kaaba","kaba","كعبة");
        group(map,"नहीं","नही","न","ना","nahin","nahi","نہیں","نهيں","not","no","dont");

        // Closed topic vocabulary, grounded in ordinary source words rather than guessed
        // sentence meanings. A bridge is always labelled meaning/topic retrieval by callers.
        // Keep separate religious concepts (for example sadaqah and zakat) separate.
        group(map,"सब्र","धैर्य","sabr","sabar","patience","صبر","الصبر","الصابرين","صابرين");
        group(map,"नीयत","नियत","निय्यत","niyat","niyyah","niya","intention","intentions","نية","النية","نيات","النيات","بالنيات");
        group(map,"अमल","कर्म","कर्मों","amal","aamal","deed","deeds","actions","عمل","العمل","أعمال","الأعمال","الاعمال");
        group(map,"सदका","सदक़ा","दान","खैरात","sadaqah","sadaqa","charity","alms","صدقة","الصدقة","صدقات","الصدقات");
        group(map,"रहमत","दया","करुणा","rahmat","mercy","compassion","رحمة","الرحمة","يرحم");
        group(map,"दयालु","rahim","merciful","رحيم","الرحيم");
        group(map,"भलाई","नेकी","अच्छाई","kindness","benevolence","احسان","إحسان","احسانا","الإحسان","البر");
        group(map,"parents","walidain","माता पिता","माँ बाप","मां बाप","والدين","الوالدين","بالوالدين","والديه");
        group(map,"माँ","मां","माता","अम्मी","maa","mother","الأم","الام","أمك","امك","أمه","امه","أمهات","امهات","والدة","الوالدة");
        group(map,"पिता","बाप","अब्बा","pita","baap","father","أب","اب","والد","الوالد","أبيه","ابيه");
        group(map,"माफी","क्षमा","मगफिरत","forgiveness","pardon","مغفرة","المغفرة","غفران");
        group(map,"कठिनाई","मुश्किल","कठिनाइयों","mushkil","mushkilat","hardship","difficulty","عسر","العسر","عسرا");
        group(map,"आसानी","asani","aasani","ease","يسر","اليسر","يسرا");
        group(map,"पक्षी","पक्षियों","परिंदे","parinde","bird","birds","طير","الطير","طيرا","طائر");
        group(map,"आकाश","आसमान","aasman","asman","sky","سماء","السماء");

        Map<String,List<String>> frozen=new HashMap<>();
        for(Map.Entry<String,LinkedHashSet<String>> e:map.entrySet())
            frozen.put(e.getKey(),Collections.unmodifiableList(new ArrayList<>(e.getValue())));
        ALIASES=Collections.unmodifiableMap(frozen);
        Map<String,Set<String>> frozenSurface=new HashMap<>();
        for(Map.Entry<String,LinkedHashSet<String>> e:surface.entrySet())
            frozenSurface.put(e.getKey(),Collections.unmodifiableSet(new LinkedHashSet<>(e.getValue())));
        SURFACE_EQUIVALENTS=Collections.unmodifiableMap(frozenSurface);
    }

    private static String normalizeAlias(String value){
        return Arabic.glossSearch(value==null?"":value.replace("’","").replace("'","")).trim();
    }
    private static void group(Map<String,LinkedHashSet<String>> map,String... raw){
        LinkedHashSet<String> normalized=new LinkedHashSet<>();
        for(String value:raw){
            String n=normalizeAlias(value);
            if(!n.isEmpty())normalized.add(n);
        }
        for(String value:normalized){
            LinkedHashSet<String> alternatives=map.computeIfAbsent(value,k->new LinkedHashSet<>());
            for(String other:normalized)if(!other.equals(value))alternatives.add(other);
        }
    }

    private static void surfaceGroup(Map<String,LinkedHashSet<String>> map,String... raw){
        LinkedHashSet<String> normalized=new LinkedHashSet<>();
        for(String value:raw){
            String n=normalizeAlias(value);
            if(!n.isEmpty())normalized.add(n);
        }
        for(String value:normalized){
            LinkedHashSet<String> equivalents=map.computeIfAbsent(value,k->new LinkedHashSet<>());
            equivalents.addAll(normalized);
        }
    }

    /**
     * Recognise a small explicit search-request scaffold, rather than guessing what a whole
     * sentence means. Only this secondary formulation may omit request words. The caller keeps
     * the user's original query, labels this as meaning retrieval, and cannot call it a quote.
     * Numbers, negatives and temporal relations (before/after/with) are never discarded.
     * Ordinary source wording, including corpus names used inside a sentence, stays intact.
     */
    public static List<String> requestTokens(List<String> tokens){
        if(tokens==null||tokens.isEmpty())return Collections.emptyList();
        if(tokens.size()>LongQuery.SHORT_TOKENS)return new ArrayList<>(tokens);
        boolean[] remove=new boolean[tokens.size()];boolean request=false;
        for(int i=0;i<tokens.size();i++){
            String token=tokens.get(i),previous=i>0?tokens.get(i-1):"",next=i+1<tokens.size()?tokens.get(i+1):"";
            if(REQUEST_ACTIONS.contains(token)&&(i==0||i==tokens.size()-1
                    ||REQUEST_SOURCES.contains(previous)||REQUEST_SOURCES.contains(next)
                    ||"please".equals(previous)||"कृपया".equals(previous)||"मुझे".equals(previous))){
                remove[i]=true;
                // "show mercy", "tell them", أرني and أعرض are also actual source wording.
                // An action at a boundary alone is not evidence of search-request syntax.
                request|=REQUEST_SOURCES.contains(previous)||REQUEST_SOURCES.contains(next)
                    ||"please".equals(previous)||"कृपया".equals(previous)||"मुझे".equals(previous);
            }
            boolean aboutHindi=("बारे".equals(token)||"bare".equals(token)||"baare".equals(token))
                &&("में".equals(next)||"mein".equals(next)||"me".equals(next));
            if(aboutHindi){remove[i]=remove[i+1]=true;request=true;}
            if(("about".equals(token)||"regarding".equals(token))
                    &&(i==0||REQUEST_SOURCES.contains(previous)||REQUEST_ACTIONS.contains(previous))){
                remove[i]=true;request=true;
            }
            if(REQUEST_SOURCES.contains(token)&&
                (REQUEST_LINKS.contains(previous)||REQUEST_LINKS.contains(next)
                    ||"which".equals(previous)||"कौन".equals(previous)||"किस".equals(previous)
                    ||"सी".equals(previous)&&i>1&&"कौन".equals(tokens.get(i-2)))){
                remove[i]=true;request=true;
                if(REQUEST_LINKS.contains(previous))remove[i-1]=true;
                if(REQUEST_LINKS.contains(next))remove[i+1]=true;
                if("किस".equals(previous))remove[i-1]=true;
                if("सी".equals(previous)&&i>1&&"कौन".equals(tokens.get(i-2)))remove[i-1]=remove[i-2]=true;
            }
            if(i==0&&REQUEST_SOURCES.contains(token)&&REQUEST_LOCATIVES.contains(next)){
                remove[i]=remove[i+1]=true;request=true;
            }
        }
        if(!request)return new ArrayList<>(tokens);
        // A corpus noun is instruction metadata only at a boundary or beside an instruction.
        // For example, the middle "कुरान" in "अल्लाह ने कुरान उतारा आयत दिखाओ" survives.
        for(int i=0;i<tokens.size();i++)if(REQUEST_SOURCES.contains(tokens.get(i))){
            boolean boundary=i==0||i==tokens.size()-1;
            boolean adjacent=i>0&&remove[i-1]||i+1<tokens.size()&&remove[i+1];
            if(boundary||adjacent)remove[i]=true;
        }
        List<String> out=new ArrayList<>();
        for(int i=0;i<tokens.size();i++){
            String token=tokens.get(i);
            if(TextMatch.negative(token)||token.codePoints().anyMatch(Character::isDigit)){
                out.add(token);continue;
            }
            if(remove[i]||FILLER.contains(token)||"कृपया".equals(token)||"please".equals(token))continue;
            if(REQUEST_LINKS.contains(token)&&(i>0&&remove[i-1]||i+1<tokens.size()&&remove[i+1]))continue;
            out.add(token);
        }
        return out;
    }

    /** Shared closed request vocabulary; callers must still establish instruction context. */
    static boolean requestAction(String normalizedToken){return REQUEST_ACTIONS.contains(normalizedToken);}

    /**
     * Remove only low-information grammar tokens for a secondary meaning lane.
     * Negation, numbers, time/order words and religious/content words are deliberately retained.
     */
    public static List<String> focusTokens(List<String> normalizedTokens){
        if(normalizedTokens==null||normalizedTokens.isEmpty())return Collections.emptyList();
        LinkedHashSet<String> focused=new LinkedHashSet<>();
        for(int i=0;i<normalizedTokens.size();i++){
            String token=normalizedTokens.get(i);
            if(token==null||token.isEmpty())continue;
            String previous=i>0?normalizedTokens.get(i-1):"";
            String next=i+1<normalizedTokens.size()?normalizedTokens.get(i+1):"";
            boolean once=("एक".equals(token)&&"बार".equals(next))||
                ("ek".equals(token)&&("bar".equals(next)||"baar".equals(next)));
            if(once){i++;continue;}
            boolean romanWhereTypo="kaha".equals(token)&&("ye".equals(previous)||"yeh".equals(previous))&&
                ("likha".equals(next)||"likhi".equals(next)||"likhe".equals(next));
            if(romanWhereTypo)continue;
            if(TextMatch.negative(token)||!FILLER.contains(token))focused.add(token);
        }
        // The meaning lane is concept-oriented: conversational repetition must not demand
        // duplicate source occurrences. The direct text lane still preserves every token.
        if(focused.size()>=2)return new ArrayList<>(focused);
        return new ArrayList<>(normalizedTokens);
    }

    /** High-confidence, domain-specific aliases only; never generic free-form synonym expansion. */
    public static List<String> alternatives(String normalizedTerm){
        if(normalizedTerm==null)return Collections.emptyList();
        List<String> found=ALIASES.get(normalizedTerm);
        return found==null?Collections.emptyList():found;
    }

    /** Recover an unknown spelling of a supported topic. A standalone correction
     * must be a letter swap. Wider repairs require another known topic, and a tie
     * between unrelated groups never chooses one by map iteration order. */
    static List<String> topicRepairs(String term,List<String> query){
        if(query.size()>8||term.length()<3||term.length()>24||ALIASES.containsKey(term)
                ||Arabic.hasArabic(term)||TextMatch.negative(term)||term.codePoints().anyMatch(Character::isDigit)
                ||Collections.frequency(query,term)!=1)return Collections.emptyList();
        boolean context=false;
        for(String other:query)if(other.length()>=3&&!TextMatch.negative(other)&&ALIASES.containsKey(other)){
            context=true;break;
        }
        if(!context&&query.size()!=1)return Collections.emptyList();
        int limit=context&&term.length()>=5?2:1;
        Set<String> closest=new TreeSet<>();
        for(String word:ALIASES.keySet()){
            if(word.length()<4||word.contains(" ")||TextMatch.negative(word)
                    ||Character.UnicodeScript.of(word.codePointAt(0))!=Character.UnicodeScript.of(term.codePointAt(0)))continue;
            if(term.length()==3&&!word.replace("्","").equals(term))continue;
            int distance=TextMatch.distance(term,word,limit);
            if(distance>limit)continue;
            if(!context&&(!SURFACE_EQUIVALENTS.containsKey(word)||!swapped(term,word)))continue;
            if(distance==2&&(term.charAt(0)!=word.charAt(0)||term.charAt(1)!=word.charAt(1)
                    ||term.charAt(term.length()-1)!=word.charAt(word.length()-1)))continue;
            if(distance<limit){closest.clear();limit=distance;}
            closest.add(word);
        }
        if(closest.isEmpty())return Collections.emptyList();
        String best=closest.iterator().next();
        LinkedHashSet<String> result=new LinkedHashSet<>();
        result.add(best);
        // Only a one-edit surface spelling may also recover its existing scripts.
        // More distant topic repairs must find their own literal vocabulary word.
        if(limit==1)result.addAll(SURFACE_EQUIVALENTS.getOrDefault(best,Collections.emptySet()));
        if(!result.containsAll(closest))return Collections.emptyList();
        return new ArrayList<>(result);
    }

    private static boolean swapped(String a,String b){
        if(a.length()!=b.length())return false;
        int i=0;while(i<a.length()&&a.charAt(i)==b.charAt(i))i++;
        return i+1<a.length()&&a.charAt(i)==b.charAt(i+1)&&a.charAt(i+1)==b.charAt(i)
                &&a.regionMatches(i+2,b,i+2,a.length()-i-2);
    }

    /** True only for a semantic alias; script/transliteration variants stay text evidence. */
    public static boolean usesConceptBridge(List<String> query,List<String> document){
        if(query==null||document==null||query.isEmpty()||document.isEmpty())return false;
        Set<String> words=new HashSet<>(document);
        for(String term:query){
            if(term==null||term.isEmpty()||words.contains(term))continue;
            Set<String> surface=SURFACE_EQUIVALENTS.getOrDefault(term,Collections.emptySet());
            for(String alternative:alternatives(term))
                if(words.contains(alternative)&&!surface.contains(alternative))return true;
        }
        return false;
    }

    /**
     * Deterministic Devanagari -> simple Hinglish retrieval shadow.
     * This is intentionally not a display transliteration and may be lossy.
     */
    public static String romanizeHindi(String input){
        if(input==null||input.isEmpty())return "";
        StringBuilder out=new StringBuilder();
        boolean consonant=false;
        int[] cps=input.codePoints().toArray();
        for(int cp:cps){
            String c=consonant(cp);
            if(c!=null){
                out.append(c).append('a');consonant=true;continue;
            }
            String vowel=independentVowel(cp);
            if(vowel!=null){out.append(vowel);consonant=false;continue;}
            String matra=matra(cp);
            if(matra!=null){
                if(consonant&&out.length()>0&&out.charAt(out.length()-1)=='a')out.setLength(out.length()-1);
                out.append(matra);consonant=false;continue;
            }
            if(cp==0x94d){ // virama
                if(consonant&&out.length()>0&&out.charAt(out.length()-1)=='a')out.setLength(out.length()-1);
                consonant=false;continue;
            }
            if(cp==0x93c){ // nukta; convert the most common search spellings.
                if(ends(out,"ja"))replaceEnd(out,"ja","za");
                else if(ends(out,"pha"))replaceEnd(out,"pha","fa");
                else if(ends(out,"ka"))replaceEnd(out,"ka","qa");
                consonant=true;continue;
            }
            if(cp==0x902||cp==0x901){out.append('n');consonant=false;continue;}
            if(cp==0x903){out.append('h');consonant=false;continue;}
            int digit=Character.digit(cp,10);
            if(digit>=0){finishWord(out,consonant);out.append((char)('0'+digit));consonant=false;continue;}
            if(Character.isLetterOrDigit(cp)){
                finishWord(out,consonant);out.appendCodePoint(Character.toLowerCase(cp));consonant=false;
            }else{
                finishWord(out,consonant);if(out.length()>0&&out.charAt(out.length()-1)!=' ')out.append(' ');consonant=false;
            }
        }
        finishWord(out,consonant);
        return out.toString().trim().replaceAll("\\s+"," ");
    }

    private static void finishWord(StringBuilder out,boolean consonant){
        if(consonant&&out.length()>0&&out.charAt(out.length()-1)=='a')out.setLength(out.length()-1);
    }
    private static boolean ends(StringBuilder b,String suffix){
        if(b.length()<suffix.length())return false;
        for(int i=0;i<suffix.length();i++)if(b.charAt(b.length()-suffix.length()+i)!=suffix.charAt(i))return false;
        return true;
    }
    private static void replaceEnd(StringBuilder b,String suffix,String replacement){
        b.setLength(b.length()-suffix.length());b.append(replacement);
    }
    private static String consonant(int cp){
        switch(cp){
            case 0x915:return "k"; case 0x916:return "kh"; case 0x917:return "g"; case 0x918:return "gh"; case 0x919:return "ng";
            case 0x91a:return "ch";case 0x91b:return "chh";case 0x91c:return "j";case 0x91d:return "jh";case 0x91e:return "ny";
            case 0x91f:return "t";case 0x920:return "th";case 0x921:return "d";case 0x922:return "dh";case 0x923:return "n";
            case 0x924:return "t";case 0x925:return "th";case 0x926:return "d";case 0x927:return "dh";case 0x928:return "n";
            case 0x92a:return "p";case 0x92b:return "ph";case 0x92c:return "b";case 0x92d:return "bh";case 0x92e:return "m";
            case 0x92f:return "y";case 0x930:return "r";case 0x932:return "l";case 0x933:return "l";case 0x935:return "v";
            case 0x936:return "sh";case 0x937:return "sh";case 0x938:return "s";case 0x939:return "h";
            case 0x958:return "q";case 0x959:return "kh";case 0x95a:return "gh";case 0x95b:return "z";case 0x95c:return "d";
            case 0x95d:return "dh";case 0x95e:return "f";case 0x95f:return "y";
            default:return null;
        }
    }
    private static String independentVowel(int cp){
        switch(cp){
            case 0x905:return "a";case 0x906:return "a";case 0x907:return "i";case 0x908:return "i";
            case 0x909:return "u";case 0x90a:return "u";case 0x90b:return "ri";case 0x90f:return "e";
            case 0x910:return "ai";case 0x913:return "o";case 0x914:return "au";
            default:return null;
        }
    }
    private static String matra(int cp){
        switch(cp){
            case 0x93e:return "a";case 0x93f:return "i";case 0x940:return "i";case 0x941:return "u";case 0x942:return "u";
            case 0x943:return "ri";case 0x947:return "e";case 0x948:return "ai";case 0x94b:return "o";case 0x94c:return "au";
            default:return null;
        }
    }
}

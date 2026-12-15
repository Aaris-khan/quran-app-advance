package com.aaris.quran.core;

import java.text.Normalizer;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Collection intent and edition-aware reference lookup, independent of UI and SQLite. */
public final class HadithQuery {
    private static final Map<String,String> ALIASES=new LinkedHashMap<>();
    private static final int MAX_FUZZY_TITLE_WORDS=5,MAX_REFERENCE_WORDS=10;
    private static final Set<String> AMBIGUOUS_PREFIX_COLLECTIONS=
        new HashSet<>(Arrays.asList("muslim","malik","ahmad"));
    private static final Pattern NUMERIC_FOOTNOTE=Pattern.compile("\\[[0-9]+\\]");
    private static final Set<String> NUMBER_LABELS=new HashSet<>(Arrays.asList(
        "no","num","number","नं","नंबर","नम्बर","رقم","نمبر"));
    private static final String HADITH="(?:hadith|hadees|hadeeth|हदीस|हदीथ|حديث|حدیث)";
    private static final Pattern REFERENCE_PREFIX=Pattern.compile(
        "^(?:"+HADITH+"\\s+)?(?:(?:"+String.join("|",NUMBER_LABELS)+")\\s+)?");
    private static final Pattern HAS_LABEL=Pattern.compile(" "+HADITH+" ");
    private static final Pattern SPOKEN_REFERENCE=Pattern.compile(
        "^([\\p{L}\\p{M}]+(?:[ ’'-][\\p{L}\\p{M}]+){0,7}?) (?:(?:ki|की|كي) )?"+HADITH
        +" (?:(?:number|num\\.?|no\\.|नं\\.?|नंबर|नम्बर|رقم|نمبر) )?(.+)$");
    static {
        aliases("bukhari","sahih al bukhari","sahih bukhari","sahi bukhari","bukhari",
            "صحيح البخاري","صحيح بخاري","صحیح بخاری","البخاري","بخاري",
            "सहीह बुखारी","सही बुखारी","साहिह बुखारी","बुखारी");
        aliases("muslim","sahih muslim","sahi muslim","muslim","صحيح مسلم","صحیح مسلم",
            "مسلم","सहीह मुस्लिम","सही मुस्लिम","साहिह मुस्लिम","मुस्लिम");
        aliases("tirmidhi","jami at tirmidhi","jami tirmidhi","tirmidhi","tirmizi",
            "جامع الترمذي","سنن الترمذي","الترمذي","ترمذي","ترمذی","तिर्मिजी","तिर्मिधि");
        aliases("abudawud","sunan abi dawud","sunan abu dawud","abu dawud","abu dawood","abudawud",
            "سنن ابي داود","ابي داود","ابو داود","अबू दाऊद","अबू दाउद");
        aliases("nasai","sunan an nasai","sunan nasai","an nasai","nasai",
            "سنن النسائي","النسائي","نسائي","نسائی","नसाई","नसाइ");
        aliases("ibnmajah","sunan ibn majah","ibn majah","ibn maja","ibnmajah",
            "سنن ابن ماجه","ابن ماجه","ابن ماجہ","इब्न माजा","इब्न माजह");
        aliases("malik","muwatta malik","muwatta imam malik","muwatta","موطا مالك","موطأ مالك","موطا","مالك","मुवत्ता मालिक","मालिक");
        aliases("ahmad","musnad ahmad","musnad ahmed","ahmad","مسند احمد","مسند أحمد","मुस्नद अहमद");
        aliases("darimi","sunan ad darimi","sunan darimi","darimi","سنن الدارمي","الدارمي","سنن دارمی","दारिमी");
    }
    // Precompute title-only forms once per immutable pack. Keep individual
    // entries even when two titles collapse to the same spelling key so a
    // cross-collection tie still abstains. No user's query enters this index.
    private static final class Title {
        final String alias,id,prefix,suffix,key;
        Title(String alias,String id){
            this.alias=alias;this.id=id;prefix=alias+" ";suffix=" "+alias;key=titleKey(alias);
        }
    }
    public static final class Titles {
        private final Map<String,String> exact;
        private final List<Title> entries;
        public Titles(Map<String,String> installed){
            Map<String,String> all=new LinkedHashMap<>(ALIASES);
            for(Map.Entry<String,String> entry:installed.entrySet())
                all.put(TextMatch.normalize(entry.getKey()),entry.getValue());
            List<Title> names=new ArrayList<>(all.size());
            for(Map.Entry<String,String> entry:all.entrySet())
                if(!entry.getKey().isEmpty())names.add(new Title(entry.getKey(),entry.getValue()));
            exact=Collections.unmodifiableMap(all);
            entries=Collections.unmodifiableList(names);
        }
        public HadithQuery parse(String value){return HadithQuery.parse(value,this);}
    }
    private static final Titles BUILTIN=new Titles(Collections.emptyMap());
    public final String raw,collectionId,text,number;
    public final boolean corrected,sahihCollections,invalidReference;
    private HadithQuery(String raw,String collection,String text,String number){
        this(raw,collection,text,number,false,false,false);
    }
    private HadithQuery(String raw,String collection,String text,String number,boolean corrected,boolean sahih,boolean invalidReference){
        this.raw=raw;collectionId=collection;this.text=text;this.number=number;this.corrected=corrected;sahihCollections=sahih;
        this.invalidReference=invalidReference;
    }
    private static void aliases(String id,String... names){
        ALIASES.put(TextMatch.normalize(id),id);
        for(String name:names)ALIASES.put(TextMatch.normalize(name),id);
    }
    public static HadithQuery parse(String value){return BUILTIN.parse(value);}
    /** Installed names supplement known multilingual aliases, so new packs remain searchable. */
    public static HadithQuery parse(String value,Map<String,String> installedAliases){
        return (installedAliases.isEmpty()?BUILTIN:new Titles(installedAliases)).parse(value);
    }
    private static HadithQuery parse(String value,Titles titles){
        String raw=value==null?"":value.trim();if(raw.length()>2&&(raw.charAt(0)=='h'||raw.charAt(0)=='H')&&raw.charAt(1)==':')raw="H:"+raw.substring(2);String query=TextMatch.normalize(raw);
        // Keyboard input often joins the title and number: Bukhari556 / बुखारी५५६.
        query=query.replaceAll("(?<=[\\p{L}\\p{M}])(?=[0-9])", " ");
        if(raw.length()<=256&&HAS_LABEL.matcher(query).find()){
            HadithQuery spoken=spokenReference(raw,titles.exact);
            if(spoken!=null)return spoken;
        }
        String best=null,id=null;
        for(Title entry:titles.entries){
            String alias=entry.alias;
            boolean prefix=query.startsWith(entry.prefix);
            boolean ambiguousProsePrefix=prefix&&AMBIGUOUS_PREFIX_COLLECTIONS.contains(entry.id)&&
                alias.indexOf(' ')<0&&reference(query.substring(entry.prefix.length()))==null;
            if(query.equals(alias)||prefix&&!ambiguousProsePrefix||
                query.endsWith(entry.suffix)&&reference(query.substring(0,query.length()-entry.suffix.length()))!=null){
                if(best==null||alias.length()>best.length()){best=alias;id=entry.id;}
            }
        }
        if(best!=null)query=query.equals(best)?"":query.startsWith(best+" ")?
            query.substring(best.length()).trim():query.substring(0,query.length()-best.length()).trim();
        boolean corrected=false,sahih=false;
        if(id==null){
            String[] words=fuzzyTitleWords(query);
            // Fuzzy titles are accepted only as a standalone book or next to a valid number.
            // A narrator's name inside Arabic prose must not silently become a book filter.
            int bestDistance=Integer.MAX_VALUE,bestLength=0;String fuzzyId=null,remainder=null;boolean ambiguous=false;
            for(int n=1;n<=Math.min(MAX_FUZZY_TITLE_WORDS,words.length);n++)for(boolean prefix:new boolean[]{true,false}){
                if(words.length-n>MAX_REFERENCE_WORDS||!prefix&&n==words.length)continue;
                String label=String.join(" ",Arrays.copyOfRange(words,prefix?0:words.length-n,prefix?n:words.length));
                String rest=String.join(" ",Arrays.copyOfRange(words,prefix?n:0,prefix?words.length:words.length-n));
                if(!rest.isEmpty()&&reference(rest)==null)continue;
                String key=titleKey(label);if(key.length()<4)continue;
                int limit=key.length()>=8?2:1;
                for(Title entry:titles.entries){
                    String target=entry.key;
                    if(Math.abs(key.length()-target.length())>limit)continue;
                    int distance=TextMatch.distance(key,target,limit);
                    if(distance>limit||distance>Math.max(key.length(),target.length())*.25)continue;
                    if(distance<bestDistance||distance==bestDistance&&n>bestLength){
                        bestDistance=distance;bestLength=n;fuzzyId=entry.id;remainder=rest;ambiguous=false;
                    }else if(distance==bestDistance&&n==bestLength&&!entry.id.equals(fuzzyId))ambiguous=true;
                }
            }
            if(fuzzyId!=null&&!ambiguous){id=fuzzyId;query=remainder;corrected=true;}
            else {
                int titleEnd=query.indexOf(' ');
                String title=titleEnd<0?query:query.substring(0,titleEnd);
                if(titleKey(title).equals("sahih")){
                    String rest=query.length()==title.length()?"":query.substring(title.length()).trim();
                    if(rest.isEmpty()||reference(rest)!=null){sahih=true;query=rest;}
                }
            }
        }
        String number=reference(query);
        // Text normalization deliberately drops punctuation and numeric footnotes. It is
        // useful for remembered wording, but cannot prove the identity of a citation:
        // "1.2", "1-2" and "1/2" must never become Hadith 12, or "[556]" a book browse.
        String numericSource=number!=null||query.isEmpty()?numericSource(raw):"";
        boolean invalid=number!=null&&!sameNumberSource(numericSource,number)
            ||query.isEmpty()&&NUMERIC_FOOTNOTE.matcher(numericSource).find();
        if(invalid)number=null;
        return new HadithQuery(raw,id,number==null?query:"",number,corrected,sahih,invalid);
    }
    // The title must match an installed or known alias exactly and the Hadith
    // label is mandatory. Never pick numbers from ordinary prose or fuzzy titles.
    private static HadithQuery spokenReference(String raw,Map<String,String> aliases){
        String request=ReferenceSpeech.stripCommand(ReferenceSpeech.undecorate(ReferenceSpeech.normalize(raw)));
        Matcher match=SPOKEN_REFERENCE.matcher(request);
        if(!match.matches())return null;
        String collection=aliases.get(TextMatch.normalize(match.group(1)));
        if(collection==null)return null;
        String value=match.group(2);
        int cardinal=ReferenceSpeech.spokenCardinal(value);
        if(cardinal>0)return new HadithQuery(raw,collection,"",Integer.toString(cardinal));
        // A polite wrapper may surround an ordinary edition number, e.g. 556a.
        // Only the original source can certify its signs, separators and suffix.
        if(!value.matches("[0-9]{1,8}[a-z]?|[0-9](?: [0-9]){1,7}"))return null;
        String digits=reference(value);
        return digits!=null&&sameNumberSource(numericSource(raw),digits)
                ?new HadithQuery(raw,collection,"",digits):null;
    }
    /**
     * A fuzzy book label has at most five words. The reference grammar can consume at
     * most ten more (Hadith + number label + eight spaced digits). A longer memory
     * cannot match this grammar, so do not split/copy/join the full paste ten times.
     * Exact installed collection prefixes were already resolved without this bound.
     */
    private static String[] fuzzyTitleWords(String query){
        int space=-1;
        for(int word=0;word<MAX_FUZZY_TITLE_WORDS+MAX_REFERENCE_WORDS;word++){
            space=query.indexOf(' ',space+1);
            if(space<0)return query.split(" ");
        }
        return new String[0];
    }
    /** Compatibility/digit folding without erasing numerical signs or separators. */
    private static String numericSource(String raw){
        String compatible=Normalizer.normalize(raw,Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        StringBuilder out=new StringBuilder(compatible.length());
        for(int at=0;at<compatible.length();){
            int cp=compatible.codePointAt(at);at+=Character.charCount(cp);
            if(Character.getType(cp)==Character.FORMAT||Arabic.searchMark(cp))continue;
            int digit=Character.digit(cp,10);
            if(digit>=0)out.append((char)('0'+digit));
            else if(Character.isWhitespace(cp)||Character.isSpaceChar(cp))out.append(' ');
            else out.appendCodePoint(cp);
        }
        return out.toString();
    }
    private static boolean sameNumberSource(String source,String expected){
        int first=-1,end=-1;
        for(int at=0;at<source.length();at++)if(source.charAt(at)>='0'&&source.charAt(at)<='9'){
            if(first<0)first=at;end=at+1;
        }
        if(first<0)return false;
        StringBuilder digits=new StringBuilder();
        for(int at=first;at<end;at++){
            char cp=source.charAt(at);
            if(cp>='0'&&cp<='9')digits.append(cp);else if(cp!=' ')return false;
        }
        char suffix=expected.charAt(expected.length()-1);
        if(suffix>='a'&&suffix<='z'){
            if(end>=source.length()||source.charAt(end)!=suffix)return false;
            digits.append(suffix);end++;
        }
        if(!digits.toString().replaceFirst("^0+(?!$|[a-z]$)","").equals(expected))return false;
        for(int at=0;at<source.length();){
            int cp=source.codePointAt(at),width=Character.charCount(cp);
            if(Character.isLetterOrDigit(cp)||letterPart(cp)||cp==' '){at+=width;continue;}
            // A title may contain al-Bukhari, but a sign next to its number is not a title.
            if(Character.getType(cp)==Character.DASH_PUNCTUATION){
                if(!betweenLetters(source,at,width))return false;
            }else if(cp=='.'){
                if(at<first&&!betweenLetters(source,at,width)){
                    String preceding=source.substring(0,at).trim();
                    if(!NUMBER_LABELS.contains(preceding.substring(preceding.lastIndexOf(' ')+1)))return false;
                }
            }else if(!TextMatch.apostrophe(cp)&&" :#(),!?[]{}\"“”«»،؛؟۔।॥。".indexOf(cp)<0){
                return false;
            }
            at+=width;
        }
        return true;
    }
    private static boolean betweenLetters(String source,int at,int width){
        int left=at,right=at+width;
        while(left>0&&source.charAt(left-1)==' ')left--;
        while(right<source.length()&&source.charAt(right)==' ')right++;
        return left>0&&right<source.length()&&letterPart(source.codePointBefore(left))
            &&letterPart(source.codePointAt(right));
    }
    private static boolean letterPart(int cp){
        int type=Character.getType(cp);
        return Character.isLetter(cp)||type==Character.NON_SPACING_MARK||type==Character.COMBINING_SPACING_MARK;
    }
    private static String titleKey(String value){
        // Title-only aliases permit mixed-script prefixes and common transliterations.
        return value.replaceAll("^(?:sahih|sahi|saheeh|sahihh|सहीह|सही|साहिह|صحیح|صحيح)(?: |$)","sahih ")
            .replace("भुखारी","बुखारी").replace("bukharee","bukhari").replace("bhukhari","bukhari")
            .replace("bhukari","bukhari").replace("bukhary","bukhari").replace("़","").replace(" ","");
    }
    private static String reference(String value){
        String q=REFERENCE_PREFIX.matcher(value).replaceFirst("");
        if(q.matches("[0-9](?:\\s+[0-9]){1,7}"))q=q.replace(" ","");
        if(!q.matches("[0-9]{1,8}[a-z]?"))return null;
        return q.replaceFirst("^0+(?!$|[a-z]$)","");
    }
    public boolean isReference(){return number!=null;}
    public boolean isHadithIntent(){return collectionId!=null||sahihCollections||number!=null||invalidReference||raw.startsWith("H:");}
    public boolean isCollectionBrowse(){return !invalidReference&&(collectionId!=null||sahihCollections)&&text.isEmpty()&&number==null;}
    /** Extracted memory anchors keep the original scope; they cannot create a new citation. */
    public HadithQuery textProbe(String value){
        String text=TextMatch.normalize(value);
        if(text.isEmpty())throw new IllegalArgumentException("A text probe needs source words");
        String scoped=collectionId!=null?collectionId+" "+text:sahihCollections?"sahih "+text:text;
        return new HadithQuery(scoped,collectionId,text,null,false,sahihCollections,false);
    }
    /** Bare 556 includes 556a/556b; an explicit 556a remains exact. Never includes 5560. */
    public List<String> referenceValues(){
        if(number==null)return Collections.emptyList();
        List<String> values=new ArrayList<>();values.add(number);
        if(number.matches("[0-9]+"))for(char c='a';c<='z';c++)values.add(number+c);
        return values;
    }
    public String scopeLabel(){return sahihCollections?"Sahih al-Bukhari & Sahih Muslim":collectionId==null?"All Hadith collections":collectionId;}
    public String scopeSql(){return collectionId!=null?" AND h.collection_id=?":sahihCollections?" AND h.collection_id IN ('bukhari','muslim')":"";}
    public void addScopeArgs(List<String> args){if(collectionId!=null)args.add(collectionId);}
    /** A bound SQLite predicate shared by the runtime and real-pack regression checks. */
    public static final class Lookup {
        public final String where;
        public final List<String> args;
        private Lookup(String where,List<String> args){this.where=where;this.args=Collections.unmodifiableList(args);}
    }
    public Lookup lookup(){
        if(invalidReference)throw new IllegalStateException("Malformed Hadith number is not a reference lookup");
        List<String> args=new ArrayList<>();String where;
        if(number!=null){
            List<String> values=referenceValues();args.addAll(values);args.add(raw);args.addAll(values);
            List<String> refs=new ArrayList<>();
            if(collectionId!=null)for(String value:values)refs.add(collectionId+":"+value);
            args.addAll(refs);
            where="(h.record_number IN ("+marks(values.size())+") OR h.id IN (SELECT hadith_id FROM hadith_reference WHERE scheme NOT LIKE '%urn%' AND value IN ("+
                marks(1+values.size()+refs.size())+")))";
        }else if(raw.startsWith("H:")){where="h.id=?";args.add(raw);}
        else if(isCollectionBrowse())where="1";
        else throw new IllegalStateException("Text query is not a reference lookup");
        where+=scopeSql();addScopeArgs(args);
        return new Lookup(where,args);
    }
    private static String marks(int n){return String.join(",",Collections.nCopies(n,"?"));}
}

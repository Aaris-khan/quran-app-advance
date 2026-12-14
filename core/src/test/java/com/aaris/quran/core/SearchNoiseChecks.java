package com.aaris.quran.core;

import java.util.*;

/** Keyboard/copy-paste adversaries; synthetic evidence is never bundled as scripture. */
public final class SearchNoiseChecks {
    private static int checks;
    private static void check(boolean value,String message){checks++;if(!value)throw new AssertionError(message);}
    private static SearchEngine.Document document(int number,String hints){
        String source="مصدر اختباري "+number;
        return new SearchEngine.Document(new Ayah(2,number,source,References.sha256(source),number-1),hints,"");
    }

    public static int run(){
        checks=0;
        punctuationAndNegation();
        punctuatedPassages();
        plannedTextCannotBecomeCoordinates();
        contextualTypos();
        compoundTypos();
        boundedDistance();
        return checks;
    }

    private static void punctuationAndNegation(){
        SearchEngine search=new SearchEngine(Arrays.asList(document(1,"don't kill yourselves"),
            document(2,"kill yourselves done"),document(3,"do not kill yourselves")));
        for(String contraction:Arrays.asList("don't","don’t","don‘t","donʼt","don＇t","ＤＯＮ＇Ｔ")){
            String query=contraction+" kill yourselves";
            List<String> tokens=TextMatch.tokens(query);
            check(tokens.equals(Arrays.asList("dont","kill","yourselves")),
                "Keyboard punctuation must retain a complete negative token: "+query);
            check(!TextMatch.compare(tokens,TextMatch.tokens("kill yourselves"),Collections.emptyMap(),Collections.emptyMap()).accepted,
                "Compatibility punctuation erased the negative source obligation: "+query);
            SearchEngine.Response result=search.search(query,10);
            check(!result.results.isEmpty()&&result.results.get(0).ayah.number==1&&result.results.get(0).match.phrase,
                "A normalized contraction lost its exact original source words: "+query);
            check(result.results.stream().noneMatch(hit->hit.ayah.number==2),
                "A punctuation variant admitted positive-only evidence: "+query);
            check(result.query.equals(query)&&result.variants.get(0).original.equals(query),
                "Retrieval normalization must not replace the user's wording");
        }
        for(String separator:Arrays.asList(".",",","…","—","।","،","\u00a0","\u202f"))
            check(TextMatch.tokens("mercy"+separator+"forgiveness").equals(Arrays.asList("mercy","forgiveness")),
                "Copied punctuation lost a word boundary: "+separator);
        for(String footnote:Arrays.asList("[12]","[١٢]","[۱۲]","[१२]","［１２］"))
            check(TextMatch.tokens("mercy"+footnote+"forgiveness").equals(Arrays.asList("mercy","forgiveness")),
                "A Unicode-digit footnote became query evidence: "+footnote);
        check(TextMatch.normalize("ＲＡḤＭĀＮ").equals("rahman"),"Compatibility shaping lost Latin accent folding");
        check(!TextMatch.normalize("की").equals(TextMatch.normalize("क")),"Punctuation repair removed a meaningful Hindi sign");
        check(TextMatch.normalize("بِسْمِ اللَّهِ").equals(TextMatch.normalize("بسم الله")),
            "Punctuation repair disturbed Arabic vocalization tolerance");
    }

    private static void punctuatedPassages(){
        SearchEngine search=new SearchEngine(Arrays.asList(document(1,"नमाज वुज़ू"),document(2,"unrelated source")));
        for(String separator:Arrays.asList(".",",",";",":","…","।","،","⚡","\u00a0")){
            String query=("memory"+separator).repeat(300)+"prayer"+separator+"wudu"+separator+("memory"+separator).repeat(300);
            LongQuery.Plan plan=LongQuery.plan(query);
            check(plan.segmented&&!plan.windows.isEmpty()&&plan.windows.size()<=8,
                "Punctuation-only word boundaries lost a long remembered passage: "+separator);
            check(plan.windows.stream().anyMatch(window->window.contains("prayer")&&window.contains("wudu")),
                "Punctuation windows missed the supported middle anchors: "+separator);
            originalTokensOnly(query,plan);
            SearchEngine.Response result=search.search(query,10);
            check(!result.results.isEmpty()&&result.results.get(0).ayah.number==1,
                "Long noisy punctuation failed to retrieve supported meaning evidence: "+separator);
            check(result.query.equals(query),"Punctuated recall overwrote original input");
        }
        for(String separator:Arrays.asList(".",",","…","،","⚡"))for(int start:new int[]{552,556,560,564}){
            String prefix="filler"+separator;
            String raw=prefix.repeat(start/prefix.length())+separator.repeat(start%prefix.length())
                +"don＇t"+separator+"alpha"+separator+"beta"+separator+prefix.repeat(300);
            LongQuery.Plan plan=LongQuery.plan(raw);originalTokensOnly(raw,plan);
            for(String window:plan.windows){
                List<String> tokens=TextMatch.tokens(window);
                check(!tokens.contains("alpha")||tokens.contains("dont"),
                    "Punctuation at a sampled boundary clipped an adjacent negative");
            }
        }
        for(String footnote:Arrays.asList("[123]","[١٢٣]","［１２３］")){
            String raw="filler,".repeat(79)+footnote+".alpha.beta."+"filler,".repeat(300);
            LongQuery.Plan plan=LongQuery.plan(raw);originalTokensOnly(raw,plan);
            check(plan.windows.stream().noneMatch(window->TextMatch.tokens(window).contains("123")),
                "A window exposed digits from a clipped footnote");
        }
        // Compatibility symbols can normalize to letters; they are never artificial separators.
        String shaped="filler,".repeat(78)+"ⓐⓛⓟⓗⓐ"+"beta".repeat(30)+".prayer.wudu."+"filler,".repeat(300);
        originalTokensOnly(shaped,LongQuery.plan(shaped));
        check(LongQuery.plan("a".repeat(5000)).windows.isEmpty(),"A giant lexical token was split into invented words");
    }

    private static void originalTokensOnly(String raw,LongQuery.Plan plan){
        Set<String> original=new HashSet<>(TextMatch.tokens(raw));
        for(String window:plan.windows){
            List<String> tokens=TextMatch.tokens(window);
            check(tokens.size()<=28&&original.containsAll(tokens),
                "Window planning exceeded its token budget or manufactured a partial source token: "+window);
        }
    }

    private static void plannedTextCannotBecomeCoordinates(){
        SearchEngine search=new SearchEngine(Arrays.asList(document(255,"independent fixture"),
            document(256,"another independent fixture")));
        for(String raw:Arrays.asList("2 255 ".repeat(40),"2 255 ".repeat(400),
                "chapter 2 verse 255 ".repeat(150),"٢ ٢٥٥ ".repeat(60))){
            check(LongQuery.plan(raw).segmented,"The numeric-prose fixture must exercise window planning");
            SearchEngine.Response result=search.search(raw,10);
            check(result.results.stream().noneMatch(hit->hit.reference),
                "Compacted numeric prose manufactured an exact Quran coordinate");
            check(result.intent.equals("LONG_TEXT")&&result.query.equals(raw),
                "A sampled numeric window replaced the original long-query intent");
            SearchEngine.Response supplied=search.search("unrelated memory",
                Collections.singletonList(new SearchEngine.Query(raw,SearchEngine.Origin.AI)),10);
            check(supplied.results.stream().noneMatch(hit->hit.reference),
                "An external long formulation manufactured an exact coordinate after planning");
        }
        check(search.search("2:255",10).results.stream().anyMatch(hit->hit.reference&&hit.ayah.number==255),
            "A complete original coordinate must retain its exact reference path");
        SearchEngine.Response explicit=search.search("2:255",
            Collections.singletonList(new SearchEngine.Query("2:256",SearchEngine.Origin.AI)),10);
        check(explicit.results.stream().filter(hit->hit.reference).count()==2,
            "Explicit independent formulations lost their own complete-coordinate intent");
    }

    private static void contextualTypos(){
        Ayah first=new Ayah(1,4,"مَٰلِكِ يَوْمِ ٱلدِّينِ","fixture",3);
        Ayah second=new Ayah(1,5,"اختبار يوم فاصل الدين","fixture",4);
        SearchEngine engine=new SearchEngine(Arrays.asList(
            SearchEngine.Document.withHintFields(first,Arrays.asList(
                SearchEngine.HintField.source("straight path"),SearchEngine.HintField.source("बड़ा मैदान"),
                SearchEngine.HintField.source("تمام لوگوں"),SearchEngine.HintField.source("mercy kindness"),
                SearchEngine.HintField.source("mercy gentle kindness"),SearchEngine.HintField.source("free expression"),
                SearchEngine.HintField.source("done")),""),document(6,"not done"),
            SearchEngine.Document.withHintFields(second,Arrays.asList(
                SearchEngine.HintField.source("straight"),SearchEngine.HintField.source("path"),
                SearchEngine.HintField.generated("mercy kindness"),SearchEngine.HintField.source("kindness mercy")),"")));
        for(String query:Arrays.asList("يغم الدين","straight pth","बड़ा मेधान","बड़ा मैदााााान","تمام لوغئں",
                "mxrcx kindness","mxrcx gentle kindnexz","merccccy kindness","freeeeee expression")){
            SearchEngine.Response response=engine.search(query,8);
            check(!response.results.isEmpty()&&response.results.get(0).ayah==first,"Missing context repair: "+query);
            SearchEngine.Result r=response.results.get(0);
            check(r.match.coverage==1&&!r.match.phrase&&!r.reference&&r.strength==SearchEngine.Strength.RELATED,
                "A context repair became a literal quotation or reference: "+query);
            check(response.query.equals(query)&&response.variants.get(0).original.equals(query),
                "Repair replaced the typed input: "+query);
        }
        for(String query:Arrays.asList("يغم الدين","straight pth","mxrcx kindness"))
            check(engine.search(query,8).results.stream().noneMatch(hit->hit.ayah==second&&hit.match.coverage==1),
                "Context crossed a gap, reordered words, generated text, or a field seam: "+query);
        check(engine.search("يغم",8).results.isEmpty(),"Isolated short word cannot guess a new source word");
        check(engine.searchRecitation("يغم الدين",8).results.isEmpty(),"Typed contextual repairs cannot move a reader");
        check(engine.search("not mxrcx kindness",8).results.isEmpty(),"An added negative needs a source witness");
        check(engine.search("notttttt done",8).results.isEmpty(),"Held keys cannot supply a missing negation");
        check(engine.search("straight pтxh",8).results.isEmpty(),"Mixed-script typo is not an adjacent source witness");
        check(engine.search("straight p2xh",8).results.isEmpty(),"Numbers cannot be repaired as letters by contextual search");
        check(engine.search("straight path",8).results.get(0).match.phrase,"Literal phrase retains priority");
    }

    private static void compoundTypos(){
        Ayah target=new Ayah(1,6,"ٱهْدِنَا ٱلصِّرَٰطَ ٱلْمُسْتَقِيمَ","fixture",5);
        Ayah other=new Ayah(1,7,"اهدنا فاصل الصرط المستقيم","synthetic",6);
        SearchEngine engine=new SearchEngine(Arrays.asList(
            SearchEngine.Document.withHintFields(target,Arrays.asList(
                SearchEngine.HintField.source("bright golden meadow"),
                SearchEngine.HintField.source("सीधा रास्ता दिखाना"),
                SearchEngine.HintField.source("किताब पढ़ना सिखाना")),""),
            SearchEngine.Document.withHintFields(other,Arrays.asList(
                SearchEngine.HintField.source("bright golden"),
                SearchEngine.HintField.source("meadow"),
                SearchEngine.HintField.generated("सीधा रास्ता दिखाना")),"")));
        for(String query:Arrays.asList("اهدناالصراط المستقين","اهذناالصراط المستقيم","اهدناالصرط المستقين")){
            SearchEngine.Response response=engine.search(query,10);
            SearchEngine.Result r=response.results.get(0);
            check(r.ayah==target&&r.match.coverage==1&&r.match.spacingRepaired,"Missing combined typo: "+query);
            check(r.strength==SearchEngine.Strength.RELATED&&r.match.exact==0&&!r.match.verifiedSpacing
                    &&!r.match.phrase&&!r.reference&&r.evidenceQuery.isEmpty(),
                    "A spelling variation cannot become character-verified spacing, a citation or a literal highlight");
            check(query.equals(response.query)&&query.equals(response.variants.get(0).original),"The input must remain editable");
            check(response.results.stream().noneMatch(hit->hit.ayah==other&&hit.match.spacingRepaired),
                    "A missing space plus a typo cannot bridge an intervening word");
            check(engine.searchRecitation(query,10).results.stream().noneMatch(hit->hit.match.spacingRepaired),
                    "Approximate spacing is never microphone evidence");
        }
        for(String query:Arrays.asList("اهدناالصراط المستقين غير","لا اهدناالصراط المستقين","اهدناالصراط المستق2",
                "اهدناالصراط المستقين المستقين","اهدناالصراط مصتقبن","اهدناالصراط المستقeن")){
            check(engine.search(query,10).results.stream().noneMatch(hit->hit.match.spacingRepaired),
                    "No manufactured combined match for negatives, extra words, mixed scripts or digits: "+query);
        }
        for(String query:Arrays.asList("اهدنا الصرااط المسقيم","सीधा रासता दिखानो","bright goldxn meadoz",
                "brightgolden meadwo","किताबपढ़ना सिखानो")){
            SearchEngine.Result r=engine.search(query,10).results.get(0);
            check(r.ayah==target&&r.match.coverage==1&&!r.match.phrase,"Adjacent edits lost their source anchor: "+query);
        }
        SearchEngine.Result literal=engine.search(target.arabic,1).results.get(0);
        check(literal.match.phrase&&!literal.match.spacingRepaired&&literal.match.exact==3,
                "Combined repairs never outrank or relabel an exact source phrase");
    }

    private static void boundedDistance(){
        // Known keyboard errors, including an adjacent transposition and an OSA overlap case.
        check(TextMatch.distance("mercy","mercy",0)==0,"Equal words need no typo repair");
        check(TextMatch.distance("wrod","word",1)==1,"Adjacent transposition recall changed");
        check(TextMatch.distance("mercy","merccy",1)==1,"Insertion recall changed");
        check(TextMatch.distance("mercy","mery",1)==1,"Deletion recall changed");
        check(TextMatch.distance("mercy","mercu",1)==1,"Substitution recall changed");
        check(TextMatch.distance("ca","abc",2)>2,"A character was reused by overlapping transpositions");
        check(TextMatch.distance("dont","done",2)>2&&TextMatch.distance("ولا","ولو",2)>2,
            "A faster distance calculation bypassed protected negatives");

        // Independent unrestricted matrix oracle checks that the budgeted algorithm preserves
        // all accepted distances, including cells at both edges of its moving band.
        List<String> words=new ArrayList<>();words.add("");
        for(int length=1;length<=4;length++)strings(words,new StringBuilder(),length);
        for(String a:words)for(String b:words){
            int expected=fullDistance(a,b);
            for(int limit=0;limit<=2;limit++)check(TextMatch.distance(a,b,limit)==(expected<=limit?expected:limit+1),
                "Bounded typo distance changed: "+a+" / "+b+" / "+limit);
        }
        Random random=new Random(315902);
        String alphabet="abcdرحمنकखग";
        for(int sample=0;sample<400;sample++){
            StringBuilder a=new StringBuilder();int length=1+random.nextInt(64);
            for(int at=0;at<length;at++)a.append(alphabet.charAt(random.nextInt(alphabet.length())));
            StringBuilder b=new StringBuilder(a);
            for(int edit=0;edit<1+sample%4;edit++){
                int at=random.nextInt(b.length()+1);
                if(at==b.length())b.append('z');
                else if(edit%3==0)b.setCharAt(at,'z');
                else if(edit%3==1)b.deleteCharAt(at);
                else b.insert(at,'z');
            }
            int expected=fullDistance(a.toString(),b.toString());
            for(int limit=0;limit<=3;limit++)check(TextMatch.distance(a.toString(),b.toString(),limit)==(expected<=limit?expected:limit+1),
                "Mixed-script bounded typo distance diverged from exact distance");
        }
    }
    private static void strings(List<String> out,StringBuilder value,int remaining){
        if(remaining==0){out.add(value.toString());return;}
        for(char letter:new char[]{'a','b','c'}){
            value.append(letter);strings(out,value,remaining-1);value.deleteCharAt(value.length()-1);
        }
    }
    private static int fullDistance(String a,String b){
        int[][] matrix=new int[a.length()+1][b.length()+1];
        for(int row=0;row<=a.length();row++)matrix[row][0]=row;
        for(int column=0;column<=b.length();column++)matrix[0][column]=column;
        for(int row=1;row<=a.length();row++)for(int column=1;column<=b.length();column++){
            matrix[row][column]=Math.min(Math.min(matrix[row-1][column]+1,matrix[row][column-1]+1),
                matrix[row-1][column-1]+(a.charAt(row-1)==b.charAt(column-1)?0:1));
            if(row>1&&column>1&&a.charAt(row-1)==b.charAt(column-2)&&a.charAt(row-2)==b.charAt(column-1))
                matrix[row][column]=Math.min(matrix[row][column],matrix[row-2][column-2]+1);
        }
        return matrix[a.length()][b.length()];
    }
    public static void main(String[] args){System.out.println("Search punctuation, paste and typo checks: "+run()+" passed");}
}

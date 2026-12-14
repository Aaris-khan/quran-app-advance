package com.aaris.quran;

import java.io.IOException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Validates the entire response interval before appending to a saved audio file. */
final class AudioHttpRange {
    private static final Pattern RANGE=Pattern.compile("bytes ([0-9]+)-([0-9]+)/([0-9]+)",Pattern.CASE_INSENSITIVE);
    // A CDN can cap an open-ended range. Bound the number of follow-ups
    // even if it returns a single byte at a time.
    static final int MAX_FOLLOW_UPS=512;
    static final class Range {
        final long start,end,total,length;
        boolean continuesAt(long saved){
            return saved==end+1 && saved<total;
        }
        Range(long start,long end,long total){this.start=start;this.end=end;this.total=total;length=end-start+1;}
    }
    private AudioHttpRange(){}
    static long total(String header,long expectedStart,long expectedTotal,long declaredLength)throws IOException{
        return parse(header,expectedStart,expectedTotal,declaredLength).total;
    }
    static Range parse(String header,long expectedStart,long expectedTotal,long declaredLength)throws IOException{
        Matcher match=RANGE.matcher(header==null?"":header.trim());
        if(!match.matches())throw new IOException("Audio source returned an invalid partial response");
        try{
            long start=Long.parseLong(match.group(1)),end=Long.parseLong(match.group(2)),total=Long.parseLong(match.group(3));
            if(start!=expectedStart||end<start||end>=total||total<=0
                    ||(expectedTotal>0&&total!=expectedTotal)
                    ||(declaredLength>=0&&declaredLength!=end-start+1))
                throw new IOException("Audio source returned a mismatched partial response");
            return new Range(start,end,total);
        }catch(NumberFormatException invalid){throw new IOException("Audio source returned an invalid partial size",invalid);}
    }
}

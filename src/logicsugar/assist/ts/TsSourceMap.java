package logicsugar.assist.ts;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Bidirectional source map connecting TS lines (1-based), Sugar statement indices (0-based),
 * and compiled mlog instruction ranges (0-based, inclusive start, exclusive end).
 */
public final class TsSourceMap{
    public static final class Entry{
        /** 1-based TS line number. */
        public final int tsLine;
        /** 0-based Sugar statement index (inclusive). */
        public final int sugarStart;
        /** 0-based Sugar statement index (exclusive). */
        public final int sugarEnd;
        /** 0-based mlog line start (inclusive), or -1 if unmapped. */
        public int mlogStart = -1;
        /** 0-based mlog line end (exclusive), or -1 if unmapped. */
        public int mlogEnd = -1;

        public Entry(int tsLine, int sugarStart, int sugarEnd){
            this.tsLine = tsLine;
            this.sugarStart = sugarStart;
            this.sugarEnd = sugarEnd;
        }
    }

    private final List<Entry> entries = new ArrayList<>();

    public void add(int tsLine, int sugarStart, int sugarEnd){
        if(tsLine <= 0 || sugarEnd <= sugarStart) return;
        entries.add(new Entry(tsLine, sugarStart, sugarEnd));
    }

    public List<Entry> entries(){
        return Collections.unmodifiableList(entries);
    }

    /** Maps a 0-based Sugar statement index back to a 1-based TS line, or 1 if unknown. */
    public int tsLineForSugarIndex(int sugarIndex){
        for(int i = 0; i < entries.size(); i++){
            Entry e = entries.get(i);
            if(sugarIndex >= e.sugarStart && sugarIndex < e.sugarEnd){
                return e.tsLine;
            }
        }
        int best = 1;
        for(int i = 0; i < entries.size(); i++){
            Entry e = entries.get(i);
            if(e.sugarStart <= sugarIndex){
                best = e.tsLine;
            }
        }
        return best;
    }

    /** Finds the first Entry matching a 1-based TS line, or null. */
    public Entry entryForTsLine(int tsLine){
        for(int i = 0; i < entries.size(); i++){
            Entry e = entries.get(i);
            if(e.tsLine == tsLine) return e;
        }
        return null;
    }

    /** Maps a 0-based mlog instruction index back to a 1-based TS line, or 1 if unmapped. */
    public int tsLineForMlogIndex(int mlogIndex){
        for(int i = 0; i < entries.size(); i++){
            Entry e = entries.get(i);
            if(e.mlogStart >= 0 && mlogIndex >= e.mlogStart && mlogIndex < e.mlogEnd){
                return e.tsLine;
            }
        }
        return 1;
    }

    /** Binds compiled mlog line ranges proportionally when exact per-statement map is absent. */
    public void bindMlogCount(int totalSugarStatements, int totalMlogInstructions){
        if(entries.isEmpty() || totalSugarStatements <= 0 || totalMlogInstructions <= 0) return;
        for(int i = 0; i < entries.size(); i++){
            Entry e = entries.get(i);
            int s = (int)((long)e.sugarStart * totalMlogInstructions / totalSugarStatements);
            int end = (int)((long)e.sugarEnd * totalMlogInstructions / totalSugarStatements);
            if(end <= s) end = Math.min(totalMlogInstructions, s + 1);
            e.mlogStart = Math.max(0, Math.min(s, totalMlogInstructions - 1));
            e.mlogEnd = Math.max(e.mlogStart + 1, Math.min(end, totalMlogInstructions));
        }
    }
}

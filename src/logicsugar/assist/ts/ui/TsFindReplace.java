package logicsugar.assist.ts.ui;

import java.util.*;

/**
 * Pure, headless-testable literal find & replace engine for the Code View.
 *
 * <p>All matching is case-insensitive ({@link Locale#ROOT}) and strictly literal (no regex
 * meta-character or {@code $1} group expansion in either query or replacement).
 */
public final class TsFindReplace{

    private TsFindReplace(){}

    public static final class Result{
        public final String text;
        public final int cursorPos;
        public final int replacedCount;

        public Result(String text, int cursorPos, int replacedCount){
            this.text = text;
            this.cursorPos = cursorPos;
            this.replacedCount = replacedCount;
        }
    }

    /** Returns all non-overlapping case-insensitive start offsets of {@code query} in {@code text}. */
    public static int[] findAllMatches(String text, String query){
        if(text == null || query == null || query.isEmpty()) return new int[0];
        String loText = text.toLowerCase(Locale.ROOT);
        String loQ = query.toLowerCase(Locale.ROOT);
        List<Integer> list = new ArrayList<>();
        int idx = 0;
        int step = Math.max(1, loQ.length());
        while((idx = loText.indexOf(loQ, idx)) >= 0){
            list.add(idx);
            idx += step;
        }
        int[] out = new int[list.size()];
        for(int i = 0; i < list.size(); i++) out[i] = list.get(i);
        return out;
    }

    /**
     * Replaces a single verified occurrence of {@code query} at {@code matchStart} with
     * {@code replacement}. Returns {@code replacedCount == 0} if {@code matchStart} is out of
     * bounds or no longer matches {@code query}.
     */
    public static Result replaceAt(String text, String query, String replacement, int matchStart){
        String safeText = text == null ? "" : text;
        if(query == null || query.isEmpty()) return new Result(safeText, Math.max(0, Math.min(matchStart, safeText.length())), 0);
        String safeRep = replacement == null ? "" : replacement;
        int qLen = query.length();
        if(matchStart < 0 || matchStart + qLen > safeText.length()){
            return new Result(safeText, Math.max(0, Math.min(matchStart, safeText.length())), 0);
        }
        String slice = safeText.substring(matchStart, matchStart + qLen);
        if(!slice.toLowerCase(Locale.ROOT).equals(query.toLowerCase(Locale.ROOT))){
            return new Result(safeText, matchStart, 0);
        }
        String next = safeText.substring(0, matchStart) + safeRep + safeText.substring(matchStart + qLen);
        return new Result(next, matchStart + safeRep.length(), 1);
    }

    /**
     * Replaces all non-overlapping case-insensitive occurrences of {@code query} with
     * {@code replacement} in a single forward pass. Safe even when {@code replacement} contains
     * {@code query} or regex meta-characters like {@code $} and {@code \}.
     */
    public static Result replaceAll(String text, String query, String replacement){
        String safeText = text == null ? "" : text;
        if(query == null || query.isEmpty()) return new Result(safeText, 0, 0);
        String safeRep = replacement == null ? "" : replacement;
        int[] matches = findAllMatches(safeText, query);
        if(matches.length == 0) return new Result(safeText, 0, 0);

        int qLen = query.length();
        StringBuilder sb = new StringBuilder(safeText.length() + Math.max(0, (safeRep.length() - qLen) * matches.length));
        int pos = 0;
        int lastEnd = 0;
        for(int m : matches){
            sb.append(safeText, pos, m);
            sb.append(safeRep);
            lastEnd = sb.length();
            pos = m + qLen;
        }
        sb.append(safeText, pos, safeText.length());
        return new Result(sb.toString(), lastEnd, matches.length);
    }
}

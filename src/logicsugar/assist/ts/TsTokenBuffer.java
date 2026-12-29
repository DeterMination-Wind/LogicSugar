package logicsugar.assist.ts;

import java.util.Arrays;

/**
 * Zero-allocation flat primitive token buffer shared by {@link TsLexer}, {@link TsParser},
 * {@link TsCaretContext}, and {@code CodeTextArea} syntax highlighting.
 */
public final class TsTokenBuffer{
    // Token kind constants
    public static final int EOF = 0;
    public static final int IDENT = 1;
    public static final int KEYWORD = 2;
    public static final int TYPE_KEYWORD = 3;
    public static final int AT_IDENT = 4;      // @unit, @silicon-smelter, @"custom"
    public static final int NUMBER = 5;        // 123, 3.14, 0xff, 0b1010
    public static final int STRING = 6;        // "...", '...', `...`
    public static final int COLOR = 7;         // %ff00aa
    public static final int COMMENT = 8;       // // ... or /* ... */
    public static final int BOOL = 9;          // true, false
    public static final int NULL = 10;         // null

    // Operators & punctuation
    public static final int LPAREN = 20;       // (
    public static final int RPAREN = 21;       // )
    public static final int LBRACE = 22;       // {
    public static final int RBRACE = 23;       // }
    public static final int LBRACKET = 24;     // [
    public static final int RBRACKET = 25;     // ]
    public static final int SEMI = 26;         // ;
    public static final int COMMA = 27;        // ,
    public static final int DOT = 28;          // .
    public static final int COLON = 29;        // :
    public static final int QUESTION = 30;     // ?

    public static final int ASSIGN = 40;       // =
    public static final int PLUS_ASSIGN = 41;  // +=
    public static final int MINUS_ASSIGN = 42; // -=
    public static final int STAR_ASSIGN = 43;  // *=
    public static final int SLASH_ASSIGN = 44; // /=
    public static final int PERCENT_ASSIGN = 45; // %=
    public static final int POW_ASSIGN = 46;     // **=
    public static final int AMP_ASSIGN = 47;     // &=
    public static final int PIPE_ASSIGN = 48;    // |=
    public static final int CARET_ASSIGN = 49;   // ^=
    public static final int SHL_ASSIGN = 83;     // <<=
    public static final int SHR_ASSIGN = 84;     // >>=

    public static boolean isAssignOp(int k){
        return k == ASSIGN || k == PLUS_ASSIGN || k == MINUS_ASSIGN
            || k == STAR_ASSIGN || k == SLASH_ASSIGN || k == PERCENT_ASSIGN
            || k == POW_ASSIGN || k == AMP_ASSIGN || k == PIPE_ASSIGN
            || k == CARET_ASSIGN || k == SHL_ASSIGN || k == SHR_ASSIGN;
    }

    public static final int PLUS = 50;         // +
    public static final int MINUS = 51;        // -
    public static final int STAR = 52;         // *
    public static final int SLASH = 53;        // /
    public static final int PERCENT = 54;      // %
    public static final int POW = 55;          // **
    public static final int PLUS_PLUS = 56;    // ++
    public static final int MINUS_MINUS = 57;  // --
    public static final int SLASH_SLASH = 58;  // // (Python floor div)
    public static final int PERCENT_PERCENT = 59; // %% (Euclidean mod)

    public static final int EQ = 60;           // ==
    public static final int NEQ = 61;          // !=
    public static final int STRICT_EQ = 62;    // ===
    public static final int STRICT_NEQ = 63;   // !==
    public static final int LT = 64;           // <
    public static final int LTE = 65;          // <=
    public static final int GT = 66;           // >
    public static final int GTE = 67;          // >=

    public static final int AND_AND = 70;      // &&
    public static final int OR_OR = 71;        // ||
    public static final int BANG = 72;         // !
    public static final int AMP = 73;          // &
    public static final int PIPE = 74;         // |
    public static final int CARET = 75;        // ^
    public static final int TILDE = 76;        // ~
    public static final int SHL = 77;          // <<
    public static final int SHR = 78;          // >>
    public static final int USHR = 79;         // >>>
    public static final int ARROW = 80;        // =>
    public static final int COLON_COLON = 81;  // ::
    public static final int THIN_ARROW = 82;   // ->

    public static final int UNKNOWN = 99;

    public String source = "";
    public int[] kinds = new int[256];
    public int[] starts = new int[256];
    public int[] ends = new int[256];
    public int count = 0;

    /** Start char offset of each 0-based line (lineStarts[0] == 0). */
    public int[] lineStarts = new int[64];
    public int lineCount = 1;

    /**
     * Index of the first token that intersects or starts on each 0-based line.
     * Length >= lineCount + 1; lineFirstToken[lineCount] == count.
     */
    public int[] lineFirstToken = new int[65];

    public void reset(String src){
        this.source = src == null ? "" : src;
        this.count = 0;
        this.lineCount = 1;
        this.lineStarts[0] = 0;
    }

    public void addToken(int kind, int start, int end){
        if(count >= kinds.length){
            int next = kinds.length * 2;
            kinds = Arrays.copyOf(kinds, next);
            starts = Arrays.copyOf(starts, next);
            ends = Arrays.copyOf(ends, next);
        }
        kinds[count] = kind;
        starts[count] = start;
        ends[count] = end;
        count++;
    }

    public void addLineStart(int offset){
        if(lineCount >= lineStarts.length){
            lineStarts = Arrays.copyOf(lineStarts, lineStarts.length * 2);
        }
        lineStarts[lineCount++] = offset;
    }

    /** Builds per-line token start index for O(1) visible-line rendering. */
    public void buildLineIndex(){
        if(lineFirstToken.length < lineCount + 1){
            lineFirstToken = new int[Math.max(lineCount + 1, lineFirstToken.length * 2)];
        }
        int tok = 0;
        for(int line = 0; line < lineCount; line++){
            int lineStart = lineStarts[line];
            while(tok < count && ends[tok] <= lineStart){
                tok++;
            }
            lineFirstToken[line] = tok;
        }
        lineFirstToken[lineCount] = count;
    }

    /** Returns 1-based line number for a 0-based char offset using binary search. */
    public int lineOf(int offset){
        if(lineCount <= 1 || offset <= 0) return 1;
        int lo = 0, hi = lineCount - 1;
        while(lo <= hi){
            int mid = (lo + hi) >>> 1;
            int s = lineStarts[mid];
            if(s <= offset){
                lo = mid + 1;
            }else{
                hi = mid - 1;
            }
        }
        return Math.max(1, hi + 1);
    }

    /** Returns 1-based column number for a 0-based char offset. */
    public int colOf(int offset){
        int line = lineOf(offset);
        int ls = lineStarts[line - 1];
        return Math.max(1, offset - ls + 1);
    }

    /** Returns 0-based char offset of the given 1-based line and column (clamped). */
    public int offsetOf(int line, int col){
        int idx = Math.max(0, Math.min(line - 1, lineCount - 1));
        int base = lineStarts[idx];
        int limit = (idx + 1 < lineCount) ? Math.max(base, lineStarts[idx + 1] - 1) : source.length();
        return Math.min(limit, base + Math.max(0, col - 1));
    }

    /** Extracts token lexeme as a String. */
    public String text(int tokenIndex){
        if(tokenIndex < 0 || tokenIndex >= count) return "";
        return source.substring(starts[tokenIndex], ends[tokenIndex]);
    }

    /** Zero-allocation equality check against a literal string. */
    public boolean equalsText(int tokenIndex, String lit){
        if(tokenIndex < 0 || tokenIndex >= count || lit == null) return false;
        int s = starts[tokenIndex];
        int len = ends[tokenIndex] - s;
        if(len != lit.length()) return false;
        for(int i = 0; i < len; i++){
            if(source.charAt(s + i) != lit.charAt(i)) return false;
        }
        return true;
    }

    public static boolean isOperator(int kind){
        return kind >= ASSIGN && kind <= THIN_ARROW;
    }
}

package logicsugar.assist.ts;

/**
 * Classifies the editing context at a given caret offset inside a TypeScript source string
 * so {@link TsCompletionEngine} can offer accurate, context-specific candidates.
 */
public final class TsCaretContext{
    public enum Mode{
        NONE,
        STMT_START,
        EXPR,
        MEMBER,
        AT_SYMBOL,
        TYPE_ANNOTATION,
        STRING_OR_COMMENT
    }

    public final Mode mode;
    /** Prefix already typed at the caret (without leading '@' or '.'). */
    public final String prefix;
    /** Receiver identifier before '.' when mode == MEMBER (e.g. "ucontrol", "draw", "unit"). */
    public final String receiver;
    /** Character offset where replacement should begin. */
    public final int replaceStart;
    /** True if member access had '.@' syntax. */
    public final boolean memberHasAt;
    /** Extended prefix spanning directly-adjacent '-' segments (e.g. "my-v" or "my-"), or equal to {@link #prefix}. */
    public final String hyphenPrefix;
    /** Replacement start offset for {@link #hyphenPrefix}. */
    public final int hyphenReplaceStart;

    public TsCaretContext(Mode mode, String prefix, String receiver, int replaceStart, boolean memberHasAt){
        this(mode, prefix, receiver, replaceStart, memberHasAt, prefix, replaceStart);
    }

    public TsCaretContext(Mode mode, String prefix, String receiver, int replaceStart, boolean memberHasAt,
                          String hyphenPrefix, int hyphenReplaceStart){
        this.mode = mode;
        this.prefix = prefix == null ? "" : prefix;
        this.receiver = receiver == null ? "" : receiver;
        this.replaceStart = Math.max(0, replaceStart);
        this.memberHasAt = memberHasAt;
        this.hyphenPrefix = hyphenPrefix == null ? this.prefix : hyphenPrefix;
        this.hyphenReplaceStart = Math.max(0, hyphenReplaceStart);
    }

    public boolean hasHyphenPrefix(){
        return hyphenReplaceStart < replaceStart && hyphenPrefix.indexOf('-') >= 0;
    }

    public static TsCaretContext analyze(String source, int caretOffset, TsTokenBuffer tokens){
        if(source == null) source = "";
        int caret = Math.max(0, Math.min(caretOffset, source.length()));

        // Check if caret is inside a comment or string literal using token buffer when available
        if(tokens != null && source.equals(tokens.source)){
            for(int i = 0; i < tokens.count; i++){
                int s = tokens.starts[i];
                int e = tokens.ends[i];
                int k = tokens.kinds[i];
                if((k == TsTokenBuffer.COMMENT && caret > s && caret <= e)
                    || (k == TsTokenBuffer.STRING && caret > s && caret < e)){
                    if(true){
                        return new TsCaretContext(Mode.STRING_OR_COMMENT, "", "", caret, false);
                    }
                    break;
                }
                if(s >= caret) break;
            }
        }

        // Scan backward over identifier / @-hyphen characters
        int wordStart = caret;
        while(wordStart > 0 && isIdentChar(source.charAt(wordStart - 1))){
            wordStart--;
        }

        // Check for @-prefixed token (including hyphenated like @copper-wall and Chinese queries like @黑沙)
        int atScan = caret;
        while(atScan > 0 && (isIdentChar(source.charAt(atScan - 1)) || source.charAt(atScan - 1) == '-' || Character.isLetter(source.charAt(atScan - 1)))){
            atScan--;
        }
        if(atScan > 0 && source.charAt(atScan - 1) == '@'){
            int atPos = atScan - 1;
            // Check if preceded by '.' (member.@prop)
            if(atPos > 0 && source.charAt(atPos - 1) == '.'){
                String receiver = scanReceiverBeforeDot(source, atPos - 1);
                String prefix = source.substring(atPos + 1, caret);
                return new TsCaretContext(Mode.MEMBER, prefix, receiver, atPos + 1, true);
            }
            String prefix = source.substring(atPos, caret);
            return new TsCaretContext(Mode.AT_SYMBOL, prefix, "", atPos, false);
        }

        if(atScan > 0 && source.charAt(atScan - 1) == '.' && atScan < wordStart
            && TsCatalog.isDataPatchName(source.substring(atScan, caret))){
            return new TsCaretContext(Mode.MEMBER, source.substring(atScan, caret),
                scanReceiverBeforeDot(source, atScan - 1), atScan, false);
        }

        String prefix = source.substring(wordStart, caret);

        // Also scan backward across directly-adjacent '-' segments for hyphenated variable/building names
        int hyphenStart = wordStart;
        while(hyphenStart > 0 && source.charAt(hyphenStart - 1) == '-'){
            int segEnd = hyphenStart - 1;
            int segStart = segEnd;
            while(segStart > 0 && isIdentChar(source.charAt(segStart - 1))){
                segStart--;
            }
            if(segStart < segEnd && !isAllDigits(source, segStart, segEnd)){
                hyphenStart = segStart;
            }else{
                break;
            }
        }
        String hyphenPrefix = hyphenStart < wordStart ? source.substring(hyphenStart, caret) : prefix;

        // Find previous non-whitespace char before wordStart
        int prev = wordStart - 1;
        while(prev >= 0 && (source.charAt(prev) == ' ' || source.charAt(prev) == '\t')){
            prev--;
        }

        // Member access: receiver.prefix
        if(prev >= 0 && source.charAt(prev) == '.'){
            String receiver = scanReceiverBeforeDot(source, prev);
            return new TsCaretContext(Mode.MEMBER, prefix, receiver, wordStart, false);
        }

        // Type annotation: ': Type' (excluding ternary '? ... :' and 'case X:')
        if(prev >= 0 && source.charAt(prev) == ':'){
            if(looksLikeTypeColon(source, prev)){
                return new TsCaretContext(Mode.TYPE_ANNOTATION, prefix, "", wordStart, false);
            }
        }

        // Statement start vs expression (check before hyphenStart when inside a hyphenated identifier)
        int stmtPrev = hyphenStart - 1;
        while(stmtPrev >= 0 && (source.charAt(stmtPrev) == ' ' || source.charAt(stmtPrev) == '\t')){
            stmtPrev--;
        }
        if(stmtPrev < 0 || source.charAt(stmtPrev) == '\n' || source.charAt(stmtPrev) == ';' || source.charAt(stmtPrev) == '{' || source.charAt(stmtPrev) == '}'){
            return new TsCaretContext(Mode.STMT_START, prefix, "", wordStart, false, hyphenPrefix, hyphenStart);
        }

        return new TsCaretContext(Mode.EXPR, prefix, "", wordStart, false, hyphenPrefix, hyphenStart);
    }

    private static String scanReceiverBeforeDot(String source, int dotPos){
        int end = dotPos;
        while(end > 0 && (source.charAt(end - 1) == ' ' || source.charAt(end - 1) == '\t')) end--;
        int start = end;
        while(start > 0){
            char ch = source.charAt(start - 1);
            if(isIdentChar(ch) || ch == '@' || ch == '-' || ch == '.'){
                start--;
            }else{
                break;
            }
        }
        String raw = source.substring(start, end);
        while(raw.startsWith(".")) raw = raw.substring(1);
        return raw;
    }

    private static boolean looksLikeTypeColon(String source, int colonPos){
        // Find start of current line
        int lineStart = colonPos;
        while(lineStart > 0 && source.charAt(lineStart - 1) != '\n') lineStart--;
        String before = source.substring(lineStart, colonPos).trim();
        if(before.startsWith("case ") || before.equals("default")) return false;
        if(before.contains("?")) return false;
        // Typical TS type positions: `let x:`, `const x:`, `function f(a:`, `function f():`
        return before.startsWith("let ") || before.startsWith("const ") || before.startsWith("var ")
            || before.startsWith("function ") || before.endsWith(")") || before.contains("(");
    }

    private static boolean isAllDigits(String s, int start, int end){
        for(int i = start; i < end; i++){
            char c = s.charAt(i);
            if(c < '0' || c > '9') return false;
        }
        return start < end;
    }

    private static boolean isIdentChar(char c){
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
            || (c >= '0' && c <= '9') || c == '_' || c == '$'
            || (c > 127 && (Character.isUnicodeIdentifierPart(c) || Character.isLetter(c)));
    }
}

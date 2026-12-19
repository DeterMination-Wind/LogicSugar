package logicsugar.assist.autocomplete;

import logicsugar.assist.ts.TsCatalog;

/**
 * Pure headless lexer for the cursor position inside a TextField.
 *
 * <p>Determines whether autocomplete should trigger, distinguishing:
 * <ul>
 *   <li>{@link Mode#MEMBER}: Expr mode right after {@code <receiver>.} or {@code <receiver>.@<prefix>}</li>
 *   <li>{@link Mode#SYMBOL}: identifier or {@code @}-prefixed symbol in Expr or ordinary statement fields</li>
 *   <li>{@link Mode#NONE}: inside quoted strings, comments, or numeric literals</li>
 * </ul>
 */
public final class CaretContext{
    public enum Mode{
        NONE,
        SYMBOL,
        MEMBER
    }

    public static final CaretContext EMPTY = new CaretContext(Mode.NONE, "", "", false, 0, 0, 0);

    public final Mode mode;
    /** Receiver identifier before '.' in {@link Mode#MEMBER}, otherwise empty. */
    public final String receiver;
    /** Typed prefix after '.' (or current symbol token). Leading '@' is stripped in MEMBER mode when {@link #explicitAt} is true. */
    public final String prefix;
    /** True when the user typed {@code receiver.@...} in MEMBER mode. */
    public final boolean explicitAt;
    /** Start index of the receiver token in {@link Mode#MEMBER} (used by postfix completions). */
    public final int receiverStart;
    /** Start index of the prefix token to replace. */
    public final int replaceStart;
    /** Clamped caret position. */
    public final int caret;

    public CaretContext(Mode mode, String receiver, String prefix, boolean explicitAt,
                        int receiverStart, int replaceStart, int caret){
        this.mode = mode;
        this.receiver = receiver;
        this.prefix = prefix;
        this.explicitAt = explicitAt;
        this.receiverStart = receiverStart;
        this.replaceStart = replaceStart;
        this.caret = caret;
    }

    public static CaretContext analyze(String text, int caret, boolean exprMode){
        return analyze(text, caret, exprMode, false);
    }

    /**
     * Analyzes {@code text} at {@code caret}. When {@code forced} is true (e.g. Ctrl+Space),
     * ordinary symbol mode also triggers on an empty prefix.
     */
    public static CaretContext analyze(String text, int caret, boolean exprMode, boolean forced){
        if(text == null) return EMPTY;
        int pos = Math.max(0, Math.min(caret, text.length()));
        if(isInsideStringOrComment(text, pos)) return EMPTY;

        int tokenStart = pos;
        while(tokenStart > 0 && (isIdentPart(text.charAt(tokenStart - 1))
            || (!exprMode && text.charAt(tokenStart - 1) == '-'))){
            tokenStart--;
        }
        // In Expr mode, keep hyphenated @content names (e.g. @copper-wall) intact without breaking a-b subtraction
        if(exprMode){
            int scan = tokenStart;
            while(scan > 0 && (isIdentPart(text.charAt(scan - 1)) || text.charAt(scan - 1) == '-')){
                scan--;
            }
            if(scan < tokenStart && (text.charAt(scan) == '@'
                || (scan > 0 && text.charAt(scan - 1) == '.' && TsCatalog.isDataPatchName(text.substring(scan, pos))))){
                tokenStart = scan;
            }
        }
        String rawPrefix = text.substring(tokenStart, pos);

        // Expr mode: check for `<receiver>.<prefix>` or `<receiver>.@<prefix>`
        if(exprMode && tokenStart > 0 && text.charAt(tokenStart - 1) == '.'){
            int dotIndex = tokenStart - 1;
            int recvEnd = dotIndex;
            int recvStart = recvEnd;
            while(recvStart > 0 && isIdentPart(text.charAt(recvStart - 1))){
                recvStart--;
            }
            if(recvStart < recvEnd){
                String recv = text.substring(recvStart, recvEnd);
                if(!isPureNumber(recv)){
                    boolean at = rawPrefix.startsWith("@");
                    String cleanPrefix = at ? rawPrefix.substring(1) : rawPrefix;
                    return new CaretContext(Mode.MEMBER, recv, cleanPrefix, at, recvStart, tokenStart, pos);
                }
            }
            return EMPTY;
        }

        // Reject pure numeric prefixes (e.g. "123", "0") so typing numbers never pops up suggestions.
        if(!rawPrefix.isEmpty() && isPureNumber(rawPrefix)) return EMPTY;

        if(rawPrefix.isEmpty()){
            if(!forced) return EMPTY;
            return new CaretContext(Mode.SYMBOL, "", "", false, pos, pos, pos);
        }

        // First char must be letter, '_', or '@'
        char first = rawPrefix.charAt(0);
        if(!(Character.isLetter(first) || first == '_' || first == '@')) return EMPTY;

        return new CaretContext(Mode.SYMBOL, "", rawPrefix, first == '@', tokenStart, tokenStart, pos);
    }

    private static boolean isInsideStringOrComment(String text, int caret){
        boolean inString = false;
        for(int i = 0; i < caret; i++){
            char c = text.charAt(i);
            if(inString){
                if(c == '\\' && i + 1 < caret){
                    i++;
                }else if(c == '"'){
                    inString = false;
                }
            }else{
                if(c == '"'){
                    inString = true;
                }else if(c == '#'){
                    return true;
                }
            }
        }
        return inString;
    }

    private static boolean isIdentPart(char c){
        return Character.isLetterOrDigit(c) || c == '_' || c == '@';
    }

    private static boolean isPureNumber(String s){
        if(s.isEmpty()) return false;
        for(int i = 0; i < s.length(); i++){
            char c = s.charAt(i);
            if(c < '0' || c > '9') return false;
        }
        return true;
    }
}

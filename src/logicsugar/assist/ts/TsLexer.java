package logicsugar.assist.ts;

import java.util.List;

/**
 * Single-pass deterministic TypeScript-subset lexer that fills a reusable {@link TsTokenBuffer}.
 *
 * <p>Key deterministic rules agreed across compiler, diagnostics, completion, and highlighter:
 * <ul>
 *   <li>{@code @ident-hyphen}: after {@code @} + identifier, a directly-adjacent {@code -} followed by
 *       a letter {@code [A-Za-z]} (or trailing {@code -} at end of token for mid-typing completion)
 *       stays inside the same {@code AT_IDENT} token (e.g. {@code @silicon-smelter}, {@code @phase-fabric}),
 *       while {@code @thisx-1} or {@code @thisx - y} splits cleanly into {@code AT_IDENT MINUS ...}.</li>
 *   <li>{@code @"custom-name"} is also lexed as {@code AT_IDENT} for arbitrary modded content names.</li>
 *   <li>Comments ({@code //} and {@code /* ... *\/}) are emitted as {@code COMMENT} tokens so both
 *       syntax highlighting and comment-preserving formatting share one buffer.</li>
 * </ul>
 */
public final class TsLexer{
    private TsLexer(){}

    public static TsTokenBuffer lex(String source, List<TsDiagnostic> diagnostics){
        return lex(source, diagnostics, CodeLanguage.TS);
    }

    public static TsTokenBuffer lex(String source, List<TsDiagnostic> diagnostics, CodeLanguage lang){
        TsTokenBuffer buf = new TsTokenBuffer();
        lexInto(source, buf, diagnostics, lang);
        return buf;
    }

    public static void lexInto(String source, TsTokenBuffer out, List<TsDiagnostic> diagnostics){
        lexInto(source, out, diagnostics, CodeLanguage.TS);
    }

    public static void lexInto(String source, TsTokenBuffer out, List<TsDiagnostic> diagnostics, CodeLanguage lang){
        CodeLanguage language = lang == null ? CodeLanguage.TS : lang;
        String src = source == null ? "" : source;
        out.reset(src);
        int len = src.length();
        int i = 0;

        while(i < len){
            char c = src.charAt(i);

            // Whitespace & line tracking
            if(c == ' ' || c == '\t' || c == '\r'){
                i++;
                continue;
            }
            if(c == '\n'){
                i++;
                out.addLineStart(i);
                continue;
            }

            // Python line comment #
            if(language == CodeLanguage.PYTHON && c == '#'){
                int start = i;
                i++;
                while(i < len && src.charAt(i) != '\n') i++;
                out.addToken(TsTokenBuffer.COMMENT, start, i);
                continue;
            }

            // Line comment // (in Python, // at line start is treated as a comment; inline // is floor division)
            if(c == '/' && i + 1 < len && src.charAt(i + 1) == '/'
                && (language != CodeLanguage.PYTHON || isAtLineStart(src, out.lineStarts[out.lineCount - 1], i))){
                int start = i;
                i += 2;
                while(i < len && src.charAt(i) != '\n'){
                    i++;
                }
                out.addToken(TsTokenBuffer.COMMENT, start, i);
                continue;
            }

            // Block comment /* ... */
            if(c == '/' && i + 1 < len && src.charAt(i + 1) == '*'){
                int start = i;
                int startLine = out.lineCount;
                int startCol = start - out.lineStarts[startLine - 1] + 1;
                i += 2;
                boolean closed = false;
                while(i < len){
                    char ch = src.charAt(i);
                    if(ch == '\n'){
                        i++;
                        out.addLineStart(i);
                        continue;
                    }
                    if(ch == '*' && i + 1 < len && src.charAt(i + 1) == '/'){
                        i += 2;
                        closed = true;
                        break;
                    }
                    i++;
                }
                out.addToken(TsTokenBuffer.COMMENT, start, i);
                if(!closed && diagnostics != null){
                    diagnostics.add(TsDiagnostic.error(startLine, startCol, startCol + 2,
                        "ts.lex.unclosed-comment", "logicsugar.ts.diag.unclosed_comment",
                        "Unclosed block comment"));
                }
                continue;
            }

            // String literals: "...", '...', `...`
            if(c == '"' || c == '\'' || c == '`'){
                int start = i;
                int startLine = out.lineCount;
                int startCol = start - out.lineStarts[startLine - 1] + 1;
                char quote = c;
                i++;
                boolean closed = false;
                while(i < len){
                    char ch = src.charAt(i);
                    if(ch == '\\' && i + 1 < len){
                        if(src.charAt(i + 1) == '\n'){
                            i += 2;
                            out.addLineStart(i);
                        }else{
                            i += 2;
                        }
                        continue;
                    }
                    if(ch == quote){
                        i++;
                        closed = true;
                        break;
                    }
                    if(ch == '\n'){
                        if(quote == '`'){
                            i++;
                            out.addLineStart(i);
                            continue;
                        }else{
                            // Unterminated single-line string; stop before newline
                            break;
                        }
                    }
                    i++;
                }
                out.addToken(TsTokenBuffer.STRING, start, i);
                if(!closed && diagnostics != null){
                    diagnostics.add(TsDiagnostic.error(startLine, startCol, startCol + Math.max(1, i - start),
                        "ts.lex.unclosed-string", "logicsugar.ts.diag.unclosed_string",
                        "Unterminated string literal"));
                }
                continue;
            }

            // @ built-in identifier / sensor / content: @unit, @silicon-smelter, @"custom-item"
            if(c == '@'){
                int start = i;
                int patchEnd = TsCatalog.dataPatchEnd(src, start);
                if(patchEnd > start){
                    out.addToken(TsTokenBuffer.AT_IDENT, start, patchEnd);
                    i = patchEnd;
                    continue;
                }
                i++;
                if(i < len && src.charAt(i) == '"'){
                    int startLine = out.lineCount;
                    int startCol = start - out.lineStarts[startLine - 1] + 1;
                    i++;
                    boolean closed = false;
                    while(i < len && src.charAt(i) != '\n'){
                        char qch = src.charAt(i);
                        if(qch == '\\' && i + 1 < len){
                            if(src.charAt(i + 1) == '\n'){ i += 2; out.addLineStart(i); }
                            else i += 2;
                        }else if(qch == '"'){
                            i++;
                            closed = true;
                            break;
                        }else{
                            i++;
                        }
                    }
                    out.addToken(TsTokenBuffer.AT_IDENT, start, i);
                    if(!closed && diagnostics != null){
                        diagnostics.add(TsDiagnostic.error(startLine, startCol, startCol + Math.max(1, i - start),
                            "ts.lex.unclosed-string", "logicsugar.ts.diag.unclosed_string",
                            "Unterminated string literal"));
                    }
                    continue;
                }
                while(i < len && isIdentPart(src.charAt(i))){
                    i++;
                }
                // Deterministic hyphen continuation: only if '-' is followed by a letter [A-Za-z]
                // (or trailing '-' at EOF / whitespace for mid-typing completion like "@silicon-")
                while(i < len && src.charAt(i) == '-'){
                    if(i + 1 < len && isAsciiLetter(src.charAt(i + 1))){
                        i++;
                        while(i < len && isIdentPart(src.charAt(i))){
                            i++;
                        }
                    }else if(i + 1 == len || isTriggerStop(src.charAt(i + 1))){
                        i++;
                        break;
                    }else{
                        break;
                    }
                }
                out.addToken(TsTokenBuffer.AT_IDENT, start, i);
                continue;
            }

            // Packed color literal %rrggbb or %rrggbbaa (must not follow a value token or have trailing ident chars)
            if(c == '%' && !precededByValueToken(out) && i + 6 < len && isHexRun(src, i + 1, 6)){
                int run = (i + 8 < len && isHexRun(src, i + 1, 8)) ? 8 : 6;
                int after = i + 1 + run;
                if(after >= len || !isIdentPart(src.charAt(after))){
                    int start = i;
                    i = after;
                    out.addToken(TsTokenBuffer.COLOR, start, i);
                    continue;
                }
            }

            // Number literal: 0x..., 0b..., 123, 3.14, .5
            if(isDigit(c) || (c == '.' && i + 1 < len && isDigit(src.charAt(i + 1)))){
                int start = i;
                if(c == '0' && i + 1 < len && (src.charAt(i + 1) == 'x' || src.charAt(i + 1) == 'X')){
                    i += 2;
                    while(i < len && (isHex(src.charAt(i)) || src.charAt(i) == '_')) i++;
                }else if(c == '0' && i + 1 < len && (src.charAt(i + 1) == 'b' || src.charAt(i + 1) == 'B')){
                    i += 2;
                    while(i < len && (src.charAt(i) == '0' || src.charAt(i) == '1' || src.charAt(i) == '_')) i++;
                }else{
                    while(i < len && (isDigit(src.charAt(i)) || src.charAt(i) == '_')) i++;
                    if(i < len && src.charAt(i) == '.' && (i + 1 >= len || src.charAt(i + 1) != '.')){
                        i++;
                        while(i < len && (isDigit(src.charAt(i)) || src.charAt(i) == '_')) i++;
                    }
                    if(i < len && (src.charAt(i) == 'e' || src.charAt(i) == 'E')){
                        int exp = i + 1;
                        if(exp < len && (src.charAt(exp) == '+' || src.charAt(exp) == '-')) exp++;
                        if(exp < len && isDigit(src.charAt(exp))){
                            i = exp;
                            while(i < len && isDigit(src.charAt(i))) i++;
                        }
                    }
                }
                out.addToken(TsTokenBuffer.NUMBER, start, i);
                continue;
            }

            // Identifier / keyword / bool / null / type keyword
            if(isIdentStart(c)){
                int start = i;
                if(start > 0 && src.charAt(start - 1) == '.'){
                    int patchEnd = TsCatalog.dataPatchEnd(src, start);
                    if(patchEnd > start){
                        out.addToken(TsTokenBuffer.IDENT, start, patchEnd);
                        i = patchEnd;
                        continue;
                    }
                }
                i++;
                while(i < len && isIdentPart(src.charAt(i))) i++;
                int kind = classifyWord(src, start, i, language);
                out.addToken(kind, start, i);

                continue;
            }

            // Multi-char & single-char operators / punctuation
            int start = i;
            int next = (i + 1 < len) ? src.charAt(i + 1) : 0;
            int next2 = (i + 2 < len) ? src.charAt(i + 2) : 0;

            switch(c){
                case '(': out.addToken(TsTokenBuffer.LPAREN, start, ++i); break;
                case ')': out.addToken(TsTokenBuffer.RPAREN, start, ++i); break;
                case '{': out.addToken(TsTokenBuffer.LBRACE, start, ++i); break;
                case '}': out.addToken(TsTokenBuffer.RBRACE, start, ++i); break;
                case '[': out.addToken(TsTokenBuffer.LBRACKET, start, ++i); break;
                case ']': out.addToken(TsTokenBuffer.RBRACKET, start, ++i); break;
                case ';': out.addToken(TsTokenBuffer.SEMI, start, ++i); break;
                case ',': out.addToken(TsTokenBuffer.COMMA, start, ++i); break;
                case '.': out.addToken(TsTokenBuffer.DOT, start, ++i); break;
                case ':':
                    if(next == ':'){ i += 2; out.addToken(TsTokenBuffer.COLON_COLON, start, i); }
                    else{ out.addToken(TsTokenBuffer.COLON, start, ++i); }
                    break;
                case '?': out.addToken(TsTokenBuffer.QUESTION, start, ++i); break;
                case '~': out.addToken(TsTokenBuffer.TILDE, start, ++i); break;
                case '^':
                    if(next == '='){ i += 2; out.addToken(TsTokenBuffer.CARET_ASSIGN, start, i); }
                    else{ out.addToken(TsTokenBuffer.CARET, start, ++i); }
                    break;
                case '=':
                    if(next == '=' && next2 == '='){ i += 3; out.addToken(TsTokenBuffer.STRICT_EQ, start, i); }
                    else if(next == '='){ i += 2; out.addToken(TsTokenBuffer.EQ, start, i); }
                    else if(next == '>'){ i += 2; out.addToken(TsTokenBuffer.ARROW, start, i); }
                    else{ i++; out.addToken(TsTokenBuffer.ASSIGN, start, i); }
                    break;
                case '!':
                    if(next == '=' && next2 == '='){ i += 3; out.addToken(TsTokenBuffer.STRICT_NEQ, start, i); }
                    else if(next == '='){ i += 2; out.addToken(TsTokenBuffer.NEQ, start, i); }
                    else{ i++; out.addToken(TsTokenBuffer.BANG, start, i); }
                    break;
                case '<':
                    if(next == '='){ i += 2; out.addToken(TsTokenBuffer.LTE, start, i); }
                    else if(next == '<' && next2 == '='){ i += 3; out.addToken(TsTokenBuffer.SHL_ASSIGN, start, i); }
                    else if(next == '<'){ i += 2; out.addToken(TsTokenBuffer.SHL, start, i); }
                    else{ i++; out.addToken(TsTokenBuffer.LT, start, i); }
                    break;
                case '>':
                    if(next == '='){ i += 2; out.addToken(TsTokenBuffer.GTE, start, i); }
                    else if(next == '>' && next2 == '>'){ i += 3; out.addToken(TsTokenBuffer.USHR, start, i); }
                    else if(next == '>' && next2 == '='){ i += 3; out.addToken(TsTokenBuffer.SHR_ASSIGN, start, i); }
                    else if(next == '>'){ i += 2; out.addToken(TsTokenBuffer.SHR, start, i); }
                    else{ i++; out.addToken(TsTokenBuffer.GT, start, i); }
                    break;
                case '+':
                    if(next == '+'){ i += 2; out.addToken(TsTokenBuffer.PLUS_PLUS, start, i); }
                    else if(next == '='){ i += 2; out.addToken(TsTokenBuffer.PLUS_ASSIGN, start, i); }
                    else{ i++; out.addToken(TsTokenBuffer.PLUS, start, i); }
                    break;
                case '-':
                    if(next == '-'){ i += 2; out.addToken(TsTokenBuffer.MINUS_MINUS, start, i); }
                    else if(next == '='){ i += 2; out.addToken(TsTokenBuffer.MINUS_ASSIGN, start, i); }
                    else if(next == '>'){ i += 2; out.addToken(TsTokenBuffer.THIN_ARROW, start, i); }
                    else{ i++; out.addToken(TsTokenBuffer.MINUS, start, i); }
                    break;
                case '*':
                    if(next == '*' && next2 == '='){ i += 3; out.addToken(TsTokenBuffer.POW_ASSIGN, start, i); }
                    else if(next == '*'){ i += 2; out.addToken(TsTokenBuffer.POW, start, i); }
                    else if(next == '='){ i += 2; out.addToken(TsTokenBuffer.STAR_ASSIGN, start, i); }
                    else{ i++; out.addToken(TsTokenBuffer.STAR, start, i); }
                    break;
                case '/':
                    if(language == CodeLanguage.PYTHON && next == '/'){ i += 2; out.addToken(TsTokenBuffer.SLASH_SLASH, start, i); }
                    else if(next == '='){ i += 2; out.addToken(TsTokenBuffer.SLASH_ASSIGN, start, i); }
                    else{ i++; out.addToken(TsTokenBuffer.SLASH, start, i); }
                    break;
                case '%':
                    if(next == '%'){ i += 2; out.addToken(TsTokenBuffer.PERCENT_PERCENT, start, i); }
                    else if(next == '='){ i += 2; out.addToken(TsTokenBuffer.PERCENT_ASSIGN, start, i); }
                    else{ i++; out.addToken(TsTokenBuffer.PERCENT, start, i); }
                    break;
                case '&':
                    if(next == '&'){ i += 2; out.addToken(TsTokenBuffer.AND_AND, start, i); }
                    else if(next == '='){ i += 2; out.addToken(TsTokenBuffer.AMP_ASSIGN, start, i); }
                    else{ i++; out.addToken(TsTokenBuffer.AMP, start, i); }
                    break;
                case '|':
                    if(next == '|'){ i += 2; out.addToken(TsTokenBuffer.OR_OR, start, i); }
                    else if(next == '='){ i += 2; out.addToken(TsTokenBuffer.PIPE_ASSIGN, start, i); }
                    else{ i++; out.addToken(TsTokenBuffer.PIPE, start, i); }
                    break;
                default:
                    i++;
                    out.addToken(TsTokenBuffer.UNKNOWN, start, i);
                    if(diagnostics != null){
                        int line = out.lineCount;
                        int col = start - out.lineStarts[line - 1] + 1;
                        diagnostics.add(TsDiagnostic.error(line, col, col + 1,
                            "ts.lex.unexpected-char", "logicsugar.ts.diag.unexpected_char",
                            "Unexpected character ''{0}''", String.valueOf(c)));
                    }
                    break;
            }
        }

        out.buildLineIndex();
    }

    static int classifyWord(String src, int start, int end, CodeLanguage lang){
        String w = src.substring(start, end);
        if(lang == CodeLanguage.PYTHON){
            if("True".equals(w) || "False".equals(w) || "true".equals(w) || "false".equals(w)) return TsTokenBuffer.BOOL;
            if("None".equals(w) || "null".equals(w)) return TsTokenBuffer.NULL;
            if("and".equals(w)) return TsTokenBuffer.AND_AND;
            if("or".equals(w)) return TsTokenBuffer.OR_OR;
            if("not".equals(w)) return TsTokenBuffer.BANG;
            if("def".equals(w) || "if".equals(w) || "elif".equals(w) || "else".equals(w)
                || "while".equals(w) || "for".equals(w) || "in".equals(w) || "match".equals(w)
                || "case".equals(w) || "return".equals(w) || "break".equals(w) || "continue".equals(w)
                || "pass".equals(w) || "with".equals(w) || "await".equals(w)
                || "goto".equals(w) || "is".equals(w)){
                return TsTokenBuffer.KEYWORD;
            }
            if("int".equals(w) || "float".equals(w) || "str".equals(w) || "bool".equals(w)
                || TsCatalog.TYPE_KEYWORDS.contains(w)){
                return TsTokenBuffer.TYPE_KEYWORD;
            }
            return TsTokenBuffer.IDENT;
        }
        if(lang == CodeLanguage.CPP){
            if("true".equals(w) || "false".equals(w)) return TsTokenBuffer.BOOL;
            if("nullptr".equals(w) || "null".equals(w) || "NULL".equals(w)) return TsTokenBuffer.NULL;
            if("auto".equals(w) || "const".equals(w) || "if".equals(w) || "else".equals(w)
                || "while".equals(w) || "for".equals(w) || "switch".equals(w) || "case".equals(w)
                || "default".equals(w) || "break".equals(w) || "continue".equals(w) || "return".equals(w) || "goto".equals(w) || "constexpr".equals(w) || "co_await".equals(w)){
                return TsTokenBuffer.KEYWORD;
            }
            if("int".equals(w) || "double".equals(w) || "float".equals(w) || "bool".equals(w)
                || "void".equals(w) || "string".equals(w) || TsCatalog.TYPE_KEYWORDS.contains(w)){
                return TsTokenBuffer.TYPE_KEYWORD;
            }
            return TsTokenBuffer.IDENT;
        }
        if("true".equals(w) || "false".equals(w)) return TsTokenBuffer.BOOL;
        if("null".equals(w)) return TsTokenBuffer.NULL;
        if(TsCatalog.KEYWORDS.contains(w) || "await".equals(w)) return TsTokenBuffer.KEYWORD;
        if(TsCatalog.TYPE_KEYWORDS.contains(w)) return TsTokenBuffer.TYPE_KEYWORD;
        return TsTokenBuffer.IDENT;
    }

    private static boolean isDigit(char c){
        return c >= '0' && c <= '9';
    }

    private static boolean isHex(char c){
        return (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
    }

    private static boolean isHexRun(String s, int from, int count){
        if(from + count > s.length()) return false;
        for(int i = 0; i < count; i++){
            if(!isHex(s.charAt(from + i))) return false;
        }
        return true;
    }

    private static boolean isAsciiLetter(char c){
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z');
    }

    private static boolean isIdentStart(char c){
        return isAsciiLetter(c) || c == '_' || c == '$' || (c > 127 && Character.isUnicodeIdentifierStart(c));
    }

    private static boolean isIdentPart(char c){
        return isIdentStart(c) || isDigit(c) || (c > 127 && Character.isUnicodeIdentifierPart(c));
    }

    private static boolean isAtLineStart(String src, int lineStart, int pos){
        for(int k = lineStart; k < pos; k++){
            char ch = src.charAt(k);
            if(ch != ' ' && ch != '\t') return false;
        }
        return true;
    }

    private static boolean isTriggerStop(char c){
        return c == ' ' || c == '\t' || c == '\r' || c == '\n' || c == ')' || c == ',' || c == ';' || c == ']';
    }
    private static boolean precededByValueToken(TsTokenBuffer out){
        for(int k = out.count - 1; k >= 0; k--){
            int kind = out.kinds[k];
            if(kind == TsTokenBuffer.COMMENT) continue;
            return kind == TsTokenBuffer.IDENT || kind == TsTokenBuffer.NUMBER
                || kind == TsTokenBuffer.AT_IDENT || kind == TsTokenBuffer.RPAREN
                || kind == TsTokenBuffer.RBRACKET || kind == TsTokenBuffer.BOOL;
        }
        return false;
    }

}

package logicsugar.assist;

import logicsugar.assist.expr.ExprCompiler;
import logicsugar.assist.expr.ExprStatement;
import mindustry.logic.SugarStatements;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Headless, token-aware symbol rename engine for LogicSugar / MLog programs.
 *
 * <p>Replaces occurrences of a symbol across standard MLog/Sugar statements AND inside
 * quoted expression payloads ({@code ifbegin expr "..."}, {@code whilebegin expr "..."},
 * {@code elseif expr "..."}, {@code forbegin ... expr "..."}, {@code datacall ... "..."},
 * {@code funccall ... "..."}, {@code return "..."}, {@code span ... "..."},
 * {@code funcdef ... "..."}, and {@code # @ls-expr-card <dest> "<expr>"}), while never
 * modifying ordinary string literals (such as {@code print "oldName"}) or regular comments.</p>
 */
public final class SymbolRefactor{

    public record RenameResult(String updatedSource, int replacements, String error){}

    private SymbolRefactor(){}

    private static final Set<String> RESERVED_LITERALS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
        "true", "false", "null"
    )));

    private static final Set<String> CONDITION_OPS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
        "equal", "notEqual", "lessThan", "lessThanEq", "greaterThan", "greaterThanEq", "strictEqual", "always",
        "expr", "exprc", "exprsc", "exprscc"
    )));

    /** Statements whose token at index 1 is a fixed vanilla/Sugar sub-opcode or enum keyword. */
    private static final Set<String> SUB_OPCODE_IDX1 = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
        "op", "draw", "control", "ucontrol", "lookup", "status", "effect", "setrule",
        "fetch", "getblock", "setblock", "cutscene", "setprop", "makemarker", "setmarker",
        "playsound", "message", "datacall", "ifbegin", "whilebegin", "elif", "elseif"
    )));

    private static boolean isProtectedKeywordSlot(String kind, int idx, String tok){
        if(idx == 1 && SUB_OPCODE_IDX1.contains(kind)) return true;
        if(("jump".equals(kind) || "select".equals(kind)) && idx == 2) return true;
        if(("radar".equals(kind) || "uradar".equals(kind)) && idx >= 1 && idx <= 4) return true;
        if("ulocate".equals(kind) && (idx == 1 || idx == 2)) return true;
        if("forbegin".equals(kind) && CONDITION_OPS.contains(tok)) return true;
        return false;
    }

    /** Validates whether {@code name} is a safe user-definable symbol name. */
    public static boolean isValidSymbol(String name){
        if(name == null || name.isEmpty()) return false;
        if(name.startsWith("@")) return false;
        if(name.startsWith("__ls_")) return false;
        if(RESERVED_LITERALS.contains(name)) return false;
        if(MlogLint.isNumericLiteral(name)) return false;
        char first = name.charAt(0);
        if(!isIdentStart(first)) return false;
        for(int i = 1; i < name.length(); i++){
            char c = name.charAt(i);
            if(c == '-'){
                if(i + 1 >= name.length() || name.charAt(i - 1) == '-') return false;
                continue;
            }
            if(!isIdentPart(c)) return false;
        }
        return true;
    }

    /** Renames {@code oldName} to {@code newName} across {@code source}, preserving line structure. */
    public static RenameResult renameSymbol(String source, String oldName, String newName){
        String safeSource = source == null ? "" : source;
        String err = validate(oldName, newName);
        if(err != null){
            return new RenameResult(safeSource, 0, err);
        }
        if(safeSource.isEmpty()){
            return new RenameResult("", 0, null);
        }

        String[] lines = safeSource.split("\n", -1);
        int[] total = {0};
        StringBuilder out = new StringBuilder(safeSource.length());
        for(int i = 0; i < lines.length; i++){
            if(i > 0) out.append('\n');
            String raw = lines[i];
            boolean hasCr = raw.endsWith("\r");
            String line = hasCr ? raw.substring(0, raw.length() - 1) : raw;
            out.append(renameLine(line, oldName, newName, total));
            if(hasCr) out.append('\r');
        }
        return new RenameResult(out.toString(), total[0], null);
    }

    private static String validate(String oldName, String newName){
        if(oldName == null || oldName.isEmpty()) return "Source symbol name cannot be empty.";
        if(newName == null || newName.isEmpty()) return "New symbol name cannot be empty.";
        if(oldName.equals(newName)) return "New symbol name must differ from the old name.";
        if(!isValidSymbol(oldName)) return "Invalid source symbol name: '" + oldName + "'";
        if(!isValidSymbol(newName)) return "Invalid new symbol name: '" + newName + "'";
        return null;
    }

    private static String renameLine(String line, String oldName, String newName, int[] count){
        String trimmed = line.trim();
        if(trimmed.isEmpty()) return line;

        // Comment line: only # @ls-expr-card is rewritten.
        if(trimmed.startsWith("#")){
            if(trimmed.startsWith(ExprStatement.cardMarkerPrefix)){
                return renameCardMarker(line, oldName, newName, count);
            }
            return line;
        }

        // Split into code + optional trailing comment (preserving exact formatting).
        int commentIdx = findInlineComment(line);
        String code = commentIdx >= 0 ? line.substring(0, commentIdx) : line;
        String trailingComment = commentIdx >= 0 ? line.substring(commentIdx) : "";

        List<Span> spans = tokenizeSpans(code);
        if(spans.isEmpty()) return line;

        // Label line (single token ending with ':')
        if(spans.size() == 1 && spans.get(0).text.endsWith(":")) return line;

        String kind = spans.get(0).text;
        // Inline expression assignment (e.g., "x = a + b" or "buf[i] = x")
        if(isInlineAssignment(code, kind)){
            return replaceInExpr(code, oldName, newName, count) + trailingComment;
        }

        StringBuilder out = new StringBuilder(code.length());
        int cursor = 0;
        for(int idx = 0; idx < spans.size(); idx++){
            Span span = spans.get(idx);
            out.append(code, cursor, span.start);
            String replaced = renameToken(kind, spans, idx, oldName, newName, count);
            out.append(replaced);
            cursor = span.end;
        }
        out.append(code, cursor, code.length());
        out.append(trailingComment);
        return out.toString();
    }

    private static String renameToken(String kind, List<Span> spans, int idx,
                                      String oldName, String newName, int[] count){
        String tok = spans.get(idx).text;
        // Never rename statement opcode (token 0).
        if(idx == 0) return tok;

        // Quoted token handling: only expression-bearing slots are rewritten; ordinary string literals are untouched.
        if(tok.startsWith("\"")){
            if("printfmt".equals(kind) && idx == 1){
                return renamePrintfmtTemplate(tok, oldName, newName, count);
            }
            if(isQuotedExprSlot(kind, spans, idx)){
                return renameQuotedExpr(tok, oldName, newName, count);
            }
            return tok;
        }

        // Fixed keyword slots that must never be renamed as variables.
        if(isProtectedKeywordSlot(kind, idx, tok)) return tok;

        if(tok.equals(oldName)){
            count[0]++;
            return newName;
        }
        return tok;
    }

    private static boolean isQuotedExprSlot(String kind, List<Span> spans, int idx){
        if("ifbegin".equals(kind) || "whilebegin".equals(kind) || "elif".equals(kind) || "elseif".equals(kind)){
            return idx == 2 && spans.size() > 1 && isExprModeToken(spans.get(1).text);
        }
        if("forbegin".equals(kind)){
            return idx >= 2 && isExprModeToken(spans.get(idx - 1).text);
        }
        if("datacall".equals(kind)){
            return idx == 3;
        }
        if("funccall".equals(kind)){
            return idx == 2;
        }
        if("funcdef".equals(kind)){
            return idx == 2;
        }
        if("return".equals(kind)){
            return idx == 1;
        }
        if("span".equals(kind)){
            return idx == 2;
        }
        return false;
    }

    private static String renamePrintfmtTemplate(String quotedToken, String oldName, String newName, int[] count){
        if(quotedToken.length() < 2 || quotedToken.charAt(quotedToken.length() - 1) != '"') return quotedToken;
        String inner = SugarStatements.unescapeQuoted(quotedToken.substring(1, quotedToken.length() - 1));
        StringBuilder out = new StringBuilder(inner.length());
        int before = count[0];
        int i = 0, len = inner.length();
        while(i < len){
            char c = inner.charAt(i);
            if(c == '{'){
                if(i + 1 < len && inner.charAt(i + 1) == '{'){ out.append("{{"); i += 2; continue; }
                int end = -1;
                boolean inStr = false;
                int depth = 0;
                for(int j = i + 1; j < len; j++){
                    char ch = inner.charAt(j);
                    if(inStr){ if(ch == '\\' && j + 1 < len) j++; else if(ch == '"') inStr = false; }
                    else if(ch == '"') inStr = true;
                    else if(ch == '{') depth++;
                    else if(ch == '}'){ if(depth == 0){ end = j; break; } depth--; }
                }
                if(end < 0){ out.append(inner.substring(i)); break; }
                String expr = inner.substring(i + 1, end);
                out.append('{').append(replaceInExpr(expr, oldName, newName, count)).append('}');
                i = end + 1;
            }else if(c == '}' && i + 1 < len && inner.charAt(i + 1) == '}'){
                out.append("}}"); i += 2;
            }else{
                out.append(c); i++;
            }
        }
        if(count[0] == before) return quotedToken;
        return "\"" + SugarStatements.escapeQuoted(out.toString()) + "\"";
    }

    private static String renameQuotedExpr(String quotedToken, String oldName, String newName, int[] count){
        if(quotedToken.length() < 2 || quotedToken.charAt(quotedToken.length() - 1) != '"'){
            return quotedToken;
        }
        String inner = SugarStatements.unescapeQuoted(quotedToken.substring(1, quotedToken.length() - 1));
        int before = count[0];
        String updated = replaceInExpr(inner, oldName, newName, count);
        if(count[0] == before) return quotedToken;
        return "\"" + SugarStatements.escapeQuoted(updated) + "\"";
    }

    private static String renameCardMarker(String line, String oldName, String newName, int[] count){
        int prefixIdx = line.indexOf(ExprStatement.cardMarkerPrefix);
        if(prefixIdx < 0) return line;
        String lead = line.substring(0, prefixIdx);
        String rest = line.substring(prefixIdx + ExprStatement.cardMarkerPrefix.length()).trim();
        if(rest.isEmpty()) return line;

        String dest = "";
        String quoted = rest;
        if(!rest.startsWith("\"")){
            int space = rest.indexOf(' ');
            if(space < 0) return line;
            dest = rest.substring(0, space).trim();
            quoted = rest.substring(space + 1).trim();
        }
        if(quoted.length() < 2 || quoted.charAt(0) != '"' || quoted.charAt(quoted.length() - 1) != '"'){
            return line;
        }

        int before = count[0];
        String newDest = dest.isEmpty() ? "" : replaceInExpr(dest, oldName, newName, count);
        String innerExpr = SugarStatements.unescapeQuoted(quoted.substring(1, quoted.length() - 1));
        String newExpr = replaceInExpr(innerExpr, oldName, newName, count);
        if(count[0] == before) return line;

        if(newDest.isEmpty()){
            return lead + ExprStatement.cardMarkerPrefix + "\"" + SugarStatements.escapeQuoted(newExpr) + "\"";
        }
        return lead + ExprStatement.cardMarkerPrefix + newDest + " \"" + SugarStatements.escapeQuoted(newExpr) + "\"";
    }

    /** Expression-aware identifier replacement: skips string literals, @builtins, and .member accesses. */
    static String replaceInExpr(String expr, String oldName, String newName, int[] count){
        StringBuilder out = new StringBuilder(expr.length());
        int len = expr.length();
        int i = 0;
        while(i < len){
            char c = expr.charAt(i);
            if(c == '"'){
                int end = skipQuoted(expr, i);
                out.append(expr, i, end);
                i = end;
                continue;
            }
            int patchEnd = ExprCompiler.dataPatchOperandEnd(expr, i);
            if(patchEnd > i){
                out.append(expr, i, patchEnd);
                i = patchEnd;
                continue;
            }
            if(c == '`'){
                int end = expr.indexOf('`', i + 1);
                if(end == -1){
                    out.append(expr, i, len);
                    break;
                }
                String ident = expr.substring(i + 1, end);
                if(ident.equals(oldName)){
                    if(newName.indexOf('-') >= 0) out.append('`').append(newName).append('`');
                    else out.append(newName);
                    count[0]++;
                }else{
                    out.append(expr, i, end + 1);
                }
                i = end + 1;
                continue;
            }
            if(c == '@'){
                int start = i++;
                while(i < len && (isIdentPart(expr.charAt(i)) || expr.charAt(i) == '-')) i++;
                out.append(expr, start, i);
                continue;
            }
            if(isIdentStart(c)){
                int start = i;
                while(i < len && isIdentPart(expr.charAt(i))) i++;
                String ident = expr.substring(start, i);
                boolean isMemberAccess = start > 0 && expr.charAt(start - 1) == '.';
                if(!isMemberAccess && ident.equals(oldName)){
                    if(newName.indexOf('-') >= 0) out.append('`').append(newName).append('`');
                    else out.append(newName);
                    count[0]++;
                }else{
                    out.append(ident);
                }
                continue;
            }
            out.append(c);
            i++;
        }
        return out.toString();
    }

    private static boolean isInlineAssignment(String code, String firstToken){
        if(MlogLint.isSugarKind(firstToken) || MlogLint.isKnownVanillaKind(firstToken)) return false;
        boolean inQuote = false;
        for(int i = 0; i < code.length(); i++){
            char c = code.charAt(i);
            if(c == '"' && (i == 0 || code.charAt(i - 1) != '\\')){
                inQuote = !inQuote;
                continue;
            }
            if(inQuote) continue;
            if(c == '='){
                char prev = i > 0 ? code.charAt(i - 1) : 0;
                char next = i + 1 < code.length() ? code.charAt(i + 1) : 0;
                if(prev != '=' && prev != '!' && prev != '<' && prev != '>' && next != '='){
                    return true;
                }
            }
        }
        return false;
    }

    private record Span(int start, int end, String text){}

    private static List<Span> tokenizeSpans(String code){
        List<Span> spans = new ArrayList<>();
        int len = code.length();
        int i = 0;
        while(i < len){
            while(i < len && Character.isWhitespace(code.charAt(i))) i++;
            if(i >= len) break;
            int start = i;
            if(code.charAt(i) == '"'){
                i = skipQuoted(code, i);
            }else{
                while(i < len && !Character.isWhitespace(code.charAt(i))) i++;
            }
            spans.add(new Span(start, i, code.substring(start, i)));
        }
        return spans;
    }

    private static int findInlineComment(String line){
        boolean inQuote = false;
        for(int i = 0; i < line.length(); i++){
            char c = line.charAt(i);
            if(c == '"' && (i == 0 || line.charAt(i - 1) != '\\')) inQuote = !inQuote;
            else if(c == '#' && !inQuote) return i;
        }
        return -1;
    }

    private static int skipQuoted(String s, int quoteStart){
        int i = quoteStart + 1;
        while(i < s.length()){
            char c = s.charAt(i);
            if(c == '\\' && i + 1 < s.length()){
                i += 2;
                continue;
            }
            if(c == '"') return i + 1;
            i++;
        }
        return s.length();
    }

    private static boolean isExprModeToken(String token){
        return "expr".equals(token) || "exprc".equals(token) || "exprsc".equals(token) || "exprscc".equals(token);
    }

    private static boolean isIdentStart(char c){
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || c == '_';
    }

    private static boolean isIdentPart(char c){
        return isIdentStart(c) || (c >= '0' && c <= '9');
    }
}

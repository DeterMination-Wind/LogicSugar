package logicsugar.assist;

import logicsugar.assist.expr.ExprStatement;
import mindustry.logic.SugarStatements;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Headless IDE diagnostics engine for LogicSugar / MLog programs.
 *
 * <p>Combines {@link MlogLint} static checks with LogicSugar-specific checks:
 * <ul>
 *   <li>Duplicate data-structure declaration names across all data modules.</li>
 *   <li>Cross-module memory range overlaps across {@code array}, {@code matrix},
 *       {@code stack}, {@code queue}, {@code deque}, {@code bitset}, {@code map},
 *       {@code uset}, {@code list}, {@code heap}, and {@code chain}.</li>
 *   <li>Uninitialized {@code map} / {@code uset} / {@code chain} declarations that are
 *       used in operations without ever calling {@code map_clear} / {@code set_clear} /
 *       {@code chain_init} / {@code chain_clear}.</li>
 * </ul></p>
 */
public final class ProgramDiagnostics{

    public enum Severity{ ERROR, WARNING, INFO }

    public record Diagnostic(int statementIndex, Severity severity, String code, String message){}

    private ProgramDiagnostics(){}

    private static final Set<String> MEMORY_DECL_KINDS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
        "array", "matrix", "stack", "queue", "deque", "bitset", "map", "uset", "list", "heap", "chain"
    )));

    private static final Set<String> ALL_DECL_KINDS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
        "array", "matrix", "span", "record", "stack", "queue", "deque", "bitset", "map", "uset", "list", "heap", "chain"
    )));

    private static final Set<String> MAP_INIT_OPS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
        "map_clear", "mapclear"
    )));
    private static final Set<String> MAP_USE_OPS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
        "map_set", "map_get", "map_contains", "map_erase", "map_size",
        "mapset", "mapget", "maphas", "mapdel", "mapsize"
    )));

    private static final Set<String> SET_INIT_OPS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
        "set_clear", "uclear"
    )));
    private static final Set<String> SET_USE_OPS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
        "set_add", "set_contains", "set_remove", "set_size",
        "uadd", "uhas", "udel", "usize"
    )));

    private static final Set<String> CHAIN_INIT_OPS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
        "chain_init", "chain_clear", "cinit", "cclear"
    )));
    private static final Set<String> CHAIN_USE_OPS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
        "chain_alloc", "chain_free", "chain_get", "chain_set", "chain_next", "chain_link",
        "chain_set_head", "chain_head", "chain_len",
        "cnew", "cfree", "cget", "cset", "cnext", "clink", "cshead", "chead", "clen"
    )));

    private record Decl(int statementIndex, String kind, String name, String memory, int base, int slots){
        int end(){ return base + slots; }
        boolean hasRange(){ return memory != null && !memory.isEmpty() && !memory.equals("~") && base >= 0 && slots > 0; }
    }

    /** Analyzes raw LogicSugar / MLog source text and returns sorted diagnostics. */
    public static List<Diagnostic> analyze(String source){
        List<Diagnostic> result = new ArrayList<>();
        if(source == null || source.isEmpty()) return result;

        String[] rawLines = source.replace("\r\n", "\n").split("\n", -1);
        List<String[]> statements = new ArrayList<>();
        List<String> exprSnippets = new ArrayList<>();
        List<Decl> decls = new ArrayList<>();
        Map<String, Decl> declByName = new LinkedHashMap<>();

        for(String raw : rawLines){
            String trimmed = raw.trim();
            if(trimmed.isEmpty()) continue;

            if(trimmed.startsWith("#")){
                if(trimmed.startsWith(ExprStatement.cardMarkerPrefix)){
                    String expr = extractCardMarkerExpr(trimmed);
                    if(expr != null && !expr.isEmpty()) exprSnippets.add(expr);
                }
                continue;
            }

            String[] tokens = tokenizeLine(trimmed);
            if(tokens.length == 0) continue;
            // Jump label line (e.g. "loop:"): not an executable statement.
            if(tokens.length == 1 && tokens[0].endsWith(":")) continue;

            int stmtIndex = statements.size();
            statements.add(tokens);

            // Collect quoted expressions or inline assignments for init/use analysis.
            collectExprSnippets(trimmed, tokens, exprSnippets);

            // Parse data declarations.
            if(ALL_DECL_KINDS.contains(tokens[0])){
                Decl decl = parseDecl(stmtIndex, tokens);
                if(decl != null){
                    decls.add(decl);
                    Decl prev = declByName.get(decl.name);
                    if(prev != null){
                        result.add(new Diagnostic(stmtIndex, Severity.ERROR, "duplicate-decl",
                            "Duplicate declaration '" + decl.name + "' (previously declared as "
                                + prev.kind + " at #" + prev.statementIndex + ")"));
                    }else{
                        declByName.put(decl.name, decl);
                    }
                }
            }
        }

        // 1. Run MlogLint on tokenized statements, filtering out known Sugar opcodes and inline expr assignments.
        for(MlogLint.Warning warning : MlogLint.lint(statements)){
            if("unknown-kind".equals(warning.code())){
                String[] tokens = statements.get(warning.line());
                if(MlogLint.isSugarKind(tokens[0]) || isInlineAssignment(tokens)){
                    continue;
                }
            }
            result.add(new Diagnostic(warning.line(), mapSeverity(warning.severity()), warning.code(), warning.message()));
        }

        // 2. Cross-module memory range overlap detection.
        for(int i = 0; i < decls.size(); i++){
            Decl a = decls.get(i);
            if(!a.hasRange()) continue;
            for(int j = i + 1; j < decls.size(); j++){
                Decl b = decls.get(j);
                if(!b.hasRange()) continue;
                if(!a.memory.equals(b.memory)) continue;
                if(a.base < b.end() && b.base < a.end()){
                    result.add(new Diagnostic(b.statementIndex, Severity.WARNING, "memory-overlap",
                        b.kind + " '" + b.name + "' (" + b.memory + "[" + b.base + ".." + (b.end() - 1)
                            + "]) overlaps with " + a.kind + " '" + a.name + "' (" + a.memory + "["
                            + a.base + ".." + (a.end() - 1) + "]) at #" + a.statementIndex));
                }
            }
        }

        // 3. Uninitialized map / uset / chain detection.
        checkUninitialized(decls, statements, exprSnippets, result);

        Collections.sort(result, new Comparator<Diagnostic>(){
            @Override public int compare(Diagnostic a, Diagnostic b){
                int c = Integer.compare(a.statementIndex(), b.statementIndex());
                return c != 0 ? c : Integer.compare(severityOrder(a.severity()), severityOrder(b.severity()));
            }
        });
        return result;
    }

    private static void checkUninitialized(List<Decl> decls, List<String[]> statements,
                                           List<String> exprSnippets, List<Diagnostic> out){
        Set<String> mapInited = new HashSet<>(), mapUsed = new HashSet<>();
        Set<String> setInited = new HashSet<>(), setUsed = new HashSet<>();
        Set<String> chainInited = new HashSet<>(), chainUsed = new HashSet<>();

        Map<String, String> trackedKinds = new HashMap<>();
        for(Decl decl : decls){
            if("map".equals(decl.kind) || "uset".equals(decl.kind) || "chain".equals(decl.kind)){
                if(!trackedKinds.containsKey(decl.name)) trackedKinds.put(decl.name, decl.kind);
            }
        }
        if(trackedKinds.isEmpty()) return;

        // Scan datacall statements and unfolded internal references.
        for(String[] tokens : statements){
            String kind = tokens[0];
            if("datacall".equals(kind) && tokens.length >= 4){
                String op = tokens[1].toLowerCase(Locale.ROOT);
                String target = firstArgName(unquote(tokens[3]));
                if(target != null && trackedKinds.containsKey(target)){
                    classifyOp(op, target, mapInited, mapUsed, setInited, setUsed, chainInited, chainUsed);
                }
            }else if("funccall".equals(kind) && tokens.length >= 2){
                String fn = tokens[1].toLowerCase(Locale.ROOT);
                // Unfolded builtin calls pass memory/base/cap, so also check hidden state vars below.
                if(tokens.length >= 3){
                    String args = unquote(tokens[2]);
                    for(Map.Entry<String, String> entry : trackedKinds.entrySet()){
                        String name = entry.getKey();
                        if(fn.contains("mapclear") && containsIdentifier(args, "__ls_map_" + name + "_")){
                            mapInited.add(name);
                        }else if(fn.contains("setclear") && containsIdentifier(args, "__ls_set_" + name + "_")){
                            setInited.add(name);
                        }else if(fn.contains("chninit") && containsIdentifier(args, "__ls_chn_" + name + "_")){
                            chainInited.add(name);
                        }
                    }
                }
            }
            // Also detect unfolded hidden state variable usage (e.g. __ls_map_m_count, __ls_set_s_count, __ls_chn_c_head).
            for(int t = 1; t < tokens.length; t++){
                String tok = tokens[t];
                if(tok.startsWith("__ls_map_")){
                    for(Map.Entry<String, String> e : trackedKinds.entrySet()){
                        if("map".equals(e.getValue()) && tok.startsWith("__ls_map_" + e.getKey() + "_")){
                            mapUsed.add(e.getKey());
                        }
                    }
                }else if(tok.startsWith("__ls_set_")){
                    for(Map.Entry<String, String> e : trackedKinds.entrySet()){
                        if("uset".equals(e.getValue()) && tok.startsWith("__ls_set_" + e.getKey() + "_")){
                            setUsed.add(e.getKey());
                        }
                    }
                }else if(tok.startsWith("__ls_chn_")){
                    for(Map.Entry<String, String> e : trackedKinds.entrySet()){
                        if("chain".equals(e.getValue()) && tok.startsWith("__ls_chn_" + e.getKey() + "_")){
                            chainUsed.add(e.getKey());
                        }
                    }
                }
            }
        }

        // Scan expression snippets for function calls (e.g. map_clear(m), map_set(m, k, v)) and getter sugars (m.get(...), c[i]).
        for(String expr : exprSnippets){
            scanExprCalls(expr, trackedKinds, mapInited, mapUsed, setInited, setUsed, chainInited, chainUsed);
        }

        for(Decl decl : decls){
            if("map".equals(decl.kind) && mapUsed.contains(decl.name) && !mapInited.contains(decl.name)){
                out.add(new Diagnostic(decl.statementIndex, Severity.WARNING, "uninitialized-map",
                    "map '" + decl.name + "' is used without calling map_clear(" + decl.name + ") first"));
            }else if("uset".equals(decl.kind) && setUsed.contains(decl.name) && !setInited.contains(decl.name)){
                out.add(new Diagnostic(decl.statementIndex, Severity.WARNING, "uninitialized-uset",
                    "uset '" + decl.name + "' is used without calling set_clear(" + decl.name + ") first"));
            }else if("chain".equals(decl.kind) && chainUsed.contains(decl.name) && !chainInited.contains(decl.name)){
                out.add(new Diagnostic(decl.statementIndex, Severity.WARNING, "uninitialized-chain",
                    "chain '" + decl.name + "' is used without calling chain_init(" + decl.name
                        + ") or chain_clear(" + decl.name + ") first"));
            }
        }
    }

    private static void classifyOp(String op, String target,
                                   Set<String> mapInited, Set<String> mapUsed,
                                   Set<String> setInited, Set<String> setUsed,
                                   Set<String> chainInited, Set<String> chainUsed){
        if(MAP_INIT_OPS.contains(op)) mapInited.add(target);
        else if(MAP_USE_OPS.contains(op)) mapUsed.add(target);
        else if(SET_INIT_OPS.contains(op)) setInited.add(target);
        else if(SET_USE_OPS.contains(op)) setUsed.add(target);
        else if(CHAIN_INIT_OPS.contains(op)) chainInited.add(target);
        else if(CHAIN_USE_OPS.contains(op)) chainUsed.add(target);
    }

    private static void scanExprCalls(String expr, Map<String, String> trackedKinds,
                                      Set<String> mapInited, Set<String> mapUsed,
                                      Set<String> setInited, Set<String> setUsed,
                                      Set<String> chainInited, Set<String> chainUsed){
        int len = expr.length();
        int i = 0;
        while(i < len){
            char c = expr.charAt(i);
            if(c == '"'){
                i = skipQuoted(expr, i);
                continue;
            }
            if(isIdentStart(c)){
                int start = i;
                while(i < len && isIdentPart(expr.charAt(i))) i++;
                String ident = expr.substring(start, i);
                int next = skipSpaces(expr, i);
                if(next < len && expr.charAt(next) == '('){
                    // Function call: ident(arg0, ...)
                    String firstArg = extractFirstCallArg(expr, next + 1);
                    if(firstArg != null && trackedKinds.containsKey(firstArg)){
                        classifyOp(ident.toLowerCase(Locale.ROOT), firstArg,
                            mapInited, mapUsed, setInited, setUsed, chainInited, chainUsed);
                    }
                }else if(next < len && expr.charAt(next) == '.' && trackedKinds.containsKey(ident)){
                    // Method sugar: m.get(...), m.size(), c.head(), etc.
                    int mStart = skipSpaces(expr, next + 1);
                    int mEnd = mStart;
                    while(mEnd < len && isIdentPart(expr.charAt(mEnd))) mEnd++;
                    String method = expr.substring(mStart, mEnd).toLowerCase(Locale.ROOT);
                    String kind = trackedKinds.get(ident);
                    if("map".equals(kind)){
                        if("clear".equals(method)) mapInited.add(ident);
                        else if(!method.isEmpty()) mapUsed.add(ident);
                    }else if("uset".equals(kind)){
                        if("clear".equals(method)) setInited.add(ident);
                        else if(!method.isEmpty()) setUsed.add(ident);
                    }else if("chain".equals(kind)){
                        if("init".equals(method) || "clear".equals(method)) chainInited.add(ident);
                        else if(!method.isEmpty()) chainUsed.add(ident);
                    }
                }else if(next < len && expr.charAt(next) == '[' && trackedKinds.containsKey(ident)){
                    // Index sugar: m[k], c[i]
                    String kind = trackedKinds.get(ident);
                    if("map".equals(kind)) mapUsed.add(ident);
                    else if("uset".equals(kind)) setUsed.add(ident);
                    else if("chain".equals(kind)) chainUsed.add(ident);
                }
            }else{
                i++;
            }
        }
    }

    private static String extractFirstCallArg(String expr, int openParenNext){
        int i = skipSpaces(expr, openParenNext);
        int start = i;
        while(i < expr.length() && isIdentPart(expr.charAt(i))) i++;
        if(i == start) return null;
        int after = skipSpaces(expr, i);
        if(after < expr.length() && (expr.charAt(after) == ',' || expr.charAt(after) == ')')){
            return expr.substring(start, i);
        }
        return null;
    }

    private static String firstArgName(String args){
        if(args == null) return null;
        int i = skipSpaces(args, 0);
        int start = i;
        while(i < args.length() && isIdentPart(args.charAt(i))) i++;
        if(i == start) return null;
        int after = skipSpaces(args, i);
        if(after == args.length() || args.charAt(after) == ','){
            return args.substring(start, i);
        }
        return null;
    }

    private static void collectExprSnippets(String line, String[] tokens, List<String> snippets){
        String kind = tokens[0];
        if(("ifbegin".equals(kind) || "ifbeginc".equals(kind)) || ("whilebegin".equals(kind) || "whilebeginc".equals(kind)) || ("elif".equals(kind) || "elseif".equals(kind))){
            if(tokens.length >= 3 && isExprModeToken(tokens[1]) && tokens[2].startsWith("\"")){
                snippets.add(unquote(tokens[2]));
            }
        }else if(("forbegin".equals(kind) || "forbeginc".equals(kind))){
            for(int i = 1; i + 1 < tokens.length; i++){
                if(isExprModeToken(tokens[i]) && tokens[i + 1].startsWith("\"")){
                    snippets.add(unquote(tokens[i + 1]));
                }
            }
        }else if("funccall".equals(kind) && tokens.length >= 3 && tokens[2].startsWith("\"")){
            snippets.add(unquote(tokens[2]));
        }else if("printfmt".equals(kind) && tokens.length >= 2 && tokens[1].startsWith("\"")){
            snippets.addAll(mindustry.logic.SugarStatements.PrintFmtStatement.extractInterpolations(unquote(tokens[1])));
        }else if("return".equals(kind) && tokens.length >= 2 && tokens[1].startsWith("\"")){
            snippets.add(unquote(tokens[1]));
        }else if("datacall".equals(kind) && tokens.length >= 4 && tokens[3].startsWith("\"")){
            snippets.add(unquote(tokens[3]));
        }else if(isInlineAssignment(tokens)){
            snippets.add(stripInlineComment(line));
        }
    }

    private static Decl parseDecl(int stmtIndex, String[] tokens){
        String kind = tokens[0];
        if(tokens.length < 2) return null;
        String name = tokens[1];
        if(name.isEmpty() || "~".equals(name)) return null;

        if(!MEMORY_DECL_KINDS.contains(kind)){
            return new Decl(stmtIndex, kind, name, null, -1, 0);
        }

        if("matrix".equals(kind)){
            if(tokens.length < 6) return new Decl(stmtIndex, kind, name, null, -1, 0);
            String mem = tokens[2];
            Integer base = parseInt(tokens[3]);
            Integer rows = parseInt(tokens[4]);
            Integer cols = parseInt(tokens[5]);
            if(base == null || rows == null || cols == null || base < 0 || rows <= 0 || cols <= 0){
                return new Decl(stmtIndex, kind, name, mem, -1, 0);
            }
            return new Decl(stmtIndex, kind, name, mem, base, rows * cols);
        }

        if(tokens.length < 5) return new Decl(stmtIndex, kind, name, null, -1, 0);
        String mem = tokens[2];
        Integer base = parseInt(tokens[3]);
        Integer size = parseInt(tokens[4]);
        if(base == null || size == null || base < 0 || size <= 0){
            return new Decl(stmtIndex, kind, name, mem, -1, 0);
        }
        int slots = ("map".equals(kind) || "chain".equals(kind)) ? size * 2 : size;
        return new Decl(stmtIndex, kind, name, mem, base, slots);
    }

    /** Tokenizes one statement line, preserving quoted strings and stopping at unquoted '#'. */
    public static String[] tokenizeLine(String line){
        if(line == null || line.isEmpty()) return new String[0];
        List<String> tokens = new ArrayList<>();
        int len = line.length();
        int i = 0;
        while(i < len){
            while(i < len && Character.isWhitespace(line.charAt(i))) i++;
            if(i >= len || line.charAt(i) == '#') break;
            if(line.charAt(i) == '"'){
                int start = i;
                i = skipQuoted(line, i);
                tokens.add(line.substring(start, i));
            }else{
                int start = i;
                while(i < len && !Character.isWhitespace(line.charAt(i)) && line.charAt(i) != '#'){
                    i++;
                }
                tokens.add(line.substring(start, i));
            }
        }
        return tokens.toArray(new String[0]);
    }

    private static String extractCardMarkerExpr(String trimmed){
        String rest = trimmed.substring(ExprStatement.cardMarkerPrefix.length()).trim();
        if(rest.isEmpty()) return null;
        if(!rest.startsWith("\"")){
            int space = rest.indexOf(' ');
            if(space < 0) return null;
            rest = rest.substring(space + 1).trim();
        }
        return unquote(rest);
    }

    private static boolean isInlineAssignment(String[] tokens){
        if(tokens == null || tokens.length == 0) return false;
        if(MlogLint.isSugarKind(tokens[0]) || MlogLint.isKnownVanillaKind(tokens[0])) return false;
        if(tokens.length >= 3 && ("=".equals(tokens[1]) || "+=".equals(tokens[1]) || "-=".equals(tokens[1])
            || "*=".equals(tokens[1]) || "/=".equals(tokens[1]) || "%=".equals(tokens[1]) || "//=".equals(tokens[1])))
            return true;
        return tokens[0].contains("=") && !tokens[0].startsWith("\"");
    }

    private static boolean isExprModeToken(String token){
        return "expr".equals(token) || "exprc".equals(token) || "exprsc".equals(token) || "exprscc".equals(token);
    }

    private static String stripInlineComment(String line){
        boolean inQuote = false;
        for(int i = 0; i < line.length(); i++){
            char c = line.charAt(i);
            if(c == '"' && (i == 0 || line.charAt(i - 1) != '\\')) inQuote = !inQuote;
            else if(c == '#' && !inQuote) return line.substring(0, i);
        }
        return line;
    }

    private static String unquote(String token){
        if(token == null) return "";
        if(token.length() >= 2 && token.charAt(0) == '"' && token.charAt(token.length() - 1) == '"'){
            return SugarStatements.unescapeQuoted(token.substring(1, token.length() - 1));
        }
        return token;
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

    private static int skipSpaces(String s, int i){
        while(i < s.length() && Character.isWhitespace(s.charAt(i))) i++;
        return i;
    }

    private static boolean isIdentStart(char c){
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || c == '_';
    }

    private static boolean isIdentPart(char c){
        return isIdentStart(c) || (c >= '0' && c <= '9');
    }

    private static boolean containsIdentifier(String text, String prefix){
        return text != null && text.contains(prefix);
    }

    private static Integer parseInt(String text){
        if(text == null || text.isEmpty()) return null;
        try{
            return Integer.valueOf(text);
        }catch(NumberFormatException ignored){
            return null;
        }
    }

    private static Severity mapSeverity(MlogLint.Severity s){
        return switch(s){
            case ERROR -> Severity.ERROR;
            case WARNING -> Severity.WARNING;
            case INFO -> Severity.INFO;
        };
    }

    private static int severityOrder(Severity s){
        return switch(s){
            case ERROR -> 0;
            case WARNING -> 1;
            case INFO -> 2;
        };
    }
}

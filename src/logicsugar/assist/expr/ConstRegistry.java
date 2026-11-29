package logicsugar.assist.expr;

import arc.scene.Element;
import arc.struct.Seq;
import logicsugar.assist.LiteralParse;
import mindustry.logic.LCanvas;
import mindustry.logic.LStatement;
import mindustry.logic.SugarCanvas;
import mindustry.logic.SugarStatements.ConstStatement;

import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * Compile-time constant registry for {@code const <name> <value>} declarations
 * ({@link ConstStatement}).
 *
 * <p>Constants are pure sugar metadata: declarations emit no mlog instructions themselves.
 * During expression compilation ({@link ExprCompiler}), matching bare identifiers are
 * substituted directly with their numeric or string literal value.</p>
 *
 * <p>Context propagation follows the exact static {@link #enter}/{@link #restore} stack
 * pattern of {@link ArrayRegistry}.</p>
 */
public final class ConstRegistry{
    private ConstRegistry(){}

    /** A single validated compile-time constant declaration. */
    public static final class ConstInfo{
        public final String name;
        public final String rawValue;
        public final Double numericValue;
        public final boolean isString;

        ConstInfo(String name, String rawValue, Double numericValue, boolean isString){
            this.name = name;
            this.rawValue = rawValue;
            this.numericValue = numericValue;
            this.isString = isString;
        }
    }

    private final Map<String, ConstInfo> byName = new LinkedHashMap<>();

    /** @return constant info for {@code name}, or {@code null} if undeclared. */
    public ConstInfo get(String name){
        return name == null ? null : byName.get(name);
    }

    /** @return raw mlog literal token for {@code name}, or {@code null} if undeclared. */
    public String valueOf(String name){
        ConstInfo info = get(name);
        return info == null ? null : info.rawValue;
    }

    public boolean contains(String name){
        return name != null && byName.containsKey(name);
    }

    public boolean isEmpty(){
        return byName.isEmpty();
    }

    public int size(){
        return byName.size();
    }

    public Map<String, ConstInfo> all(){
        return Collections.unmodifiableMap(byName);
    }

    // ===== Strict build (compile path) =====

    /**
     * Collects and strictly validates all {@link ConstStatement} declarations in {@code statements}.
     * Rejects empty/invalid names, reserved {@code __ls_} prefix, duplicates, function name
     * collisions, and non-literal values.
     */
    public static ConstRegistry compileRegistry(Seq<LStatement> statements){
        return compileRegistry(statements, null);
    }

    public static ConstRegistry compileRegistry(Seq<LStatement> statements, Set<String> functionNames){
        ConstRegistry registry = new ConstRegistry();
        if(statements == null) return registry;
        for(int i = 0; i < statements.size; i++){
            if(!(statements.get(i) instanceof ConstStatement card)) continue;
            String name = card.name == null ? "" : card.name.trim();
            validateName(i, name, registry.byName.keySet(), functionNames);
            String raw = card.value == null ? "" : card.value.trim();
            ConstInfo info = parseConstValue(i, name, raw);
            registry.byName.put(name, info);
        }
        return registry;
    }

    private static void validateName(int index, String name, Set<String> existing, Set<String> functionNames){
        if(name.isEmpty()) throw error(index, "name must not be empty");
        if(!LiteralParse.isIdentifier(name)){
            throw error(index, "name '" + name + "' must match [A-Za-z_][A-Za-z0-9_]*");
        }
        if(name.startsWith("__ls_")){
            throw error(index, "name '" + name + "' uses the reserved '__ls_' prefix");
        }
        if(existing.contains(name)){
            throw error(index, "duplicate name '" + name + "'");
        }
        if(functionNames != null && functionNames.contains(name)){
            throw error(index, "name '" + name + "' conflicts with a function of the same name");
        }
    }

    private static ConstInfo parseConstValue(int index, String name, String raw){
        if(raw.isEmpty() || "~".equals(raw)){
            throw error(index, "'" + name + "' value must not be empty");
        }
        Double num = parseNumericLiteral(raw);
        if(num != null){
            return new ConstInfo(name, raw, num, false);
        }
        if(isQuotedStringLiteral(raw)){
            return new ConstInfo(name, raw, null, true);
        }
        throw error(index, "'" + name + "' value must be a numeric or quoted string literal, got '" + raw + "'");
    }

    private static IllegalArgumentException error(int index, String detail){
        return new IllegalArgumentException("const at statement " + index + " " + detail + ".");
    }

    // ===== Lenient build (editor / text-import path) =====

    /** Collects valid {@link ConstStatement} declarations from the current canvas, or null if unavailable. */
    public static ConstRegistry canvasRegistry(){
        try{
            return canvasRegistry(SugarCanvas.current());
        }catch(Throwable t){
            return null;
        }
    }

    /** Collects valid {@link ConstStatement} declarations from a specific canvas, or null if unavailable. */
    public static ConstRegistry canvasRegistry(LCanvas canvas){
        try{
            if(canvas == null || canvas.statements == null) return null;
            Seq<LStatement> statements = new Seq<>(canvas.statements.getChildren().size);
            for(Element child : canvas.statements.getChildren()){
                statements.add(child instanceof LCanvas.StatementElem elem ? elem.st : null);
            }
            return lenientRegistry(statements);
        }catch(Throwable t){
            return null;
        }
    }

    /**
     * Leniently collects {@link ConstStatement} declarations, skipping invalid or duplicate cards
     * (those are flagged red by {@link #markInvalidStatements} and rejected by {@link #compileRegistry}).
     */
    public static ConstRegistry lenientRegistry(Seq<LStatement> statements){
        ConstRegistry registry = new ConstRegistry();
        if(statements == null) return registry;
        for(LStatement st : statements){
            if(!(st instanceof ConstStatement card)) continue;
            String name = card.name == null ? "" : card.name.trim();
            String raw = card.value == null ? "" : card.value.trim();
            if(name.isEmpty() || !LiteralParse.isIdentifier(name) || name.startsWith("__ls_")) continue;
            if(registry.byName.containsKey(name)) continue;
            if(raw.isEmpty() || "~".equals(raw)) continue;
            Double num = parseNumericLiteral(raw);
            if(num != null){
                registry.byName.put(name, new ConstInfo(name, raw, num, false));
            }else if(isQuotedStringLiteral(raw)){
                registry.byName.put(name, new ConstInfo(name, raw, null, true));
            }
        }
        return registry;
    }

    /** Empty sentinel registry (explicitly disables canvas fallback when entered). */
    public static ConstRegistry empty(){
        return new ConstRegistry();
    }

    // ===== Editor invalid-statement marking =====

    public static void markInvalidStatements(Seq<LStatement> statements, boolean[] invalid, Set<String> functionNames){
        if(statements == null || invalid == null) return;
        Set<String> names = new HashSet<>();
        for(int i = 0; i < statements.size; i++){
            if(!(statements.get(i) instanceof ConstStatement card)) continue;
            String name = card.name == null ? "" : card.name.trim();
            String raw = card.value == null ? "" : card.value.trim();
            boolean bad = name.isEmpty()
                || !LiteralParse.isIdentifier(name)
                || name.startsWith("__ls_")
                || names.contains(name)
                || (functionNames != null && functionNames.contains(name))
                || raw.isEmpty()
                || "~".equals(raw)
                || (parseNumericLiteral(raw) == null && !isQuotedStringLiteral(raw));
            if(bad){
                invalid[i] = true;
            }else{
                names.add(name);
            }
        }
    }

    // ===== Static compile-time context =====

    private static ConstRegistry current;

    /** Enters a constant registry context; pair with {@link #restore} in a try/finally block. */
    public static ConstRegistry enter(ConstRegistry registry){
        ConstRegistry previous = current;
        current = registry;
        return previous;
    }

    /** Restores the previous context returned by {@link #enter}. */
    public static void restore(ConstRegistry previous){
        current = previous;
    }

    /** Returns the currently entered registry (may be null outside an explicit enter/restore scope). */
    public static ConstRegistry current(){
        return current;
    }

    /** Active registry: explicit context first, falling back to the current canvas. */
    public static ConstRegistry active(){
        ConstRegistry context = current;
        if(context != null) return context;
        return canvasRegistry();
    }

    // ===== Literal helpers =====

    /** Parses a finite decimal numeric literal (integer or floating-point, optional leading minus). */
    static Double parseNumericLiteral(String token){
        if(token == null || token.isEmpty()) return null;
        int i = 0;
        if(token.charAt(i) == '-') i++;
        int digits = 0, dots = 0;
        for(; i < token.length(); i++){
            char c = token.charAt(i);
            if(c >= '0' && c <= '9'){
                digits++;
            }else if(c == '.' && dots == 0){
                dots++;
            }else{
                return null;
            }
        }
        if(digits == 0) return null;
        try{
            double value = Double.parseDouble(token);
            return Double.isFinite(value) ? value : null;
        }catch(NumberFormatException e){
            return null;
        }
    }

    /** True when {@code token} is a well-formed double-quoted string literal. */
    static boolean isQuotedStringLiteral(String token){
        if(token == null || token.length() < 2) return false;
        if(token.charAt(0) != '"' || token.charAt(token.length() - 1) != '"') return false;
        for(int i = 1; i < token.length() - 1; i++){
            char c = token.charAt(i);
            if(c == '\\'){
                i++;
                if(i >= token.length() - 1) return false;
            }else if(c == '"' || c == '\n' || c == '\r'){
                return false;
            }
        }
        return true;
    }
}

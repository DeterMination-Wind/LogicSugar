package logicsugar.assist.expr;

import arc.struct.Seq;
import mindustry.logic.LStatement;
import mindustry.logic.SugarStatements.FlagLayoutStatement;
import mindustry.logic.SugarStatements.UnitPoolStatement;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Compile-time registry and vanilla-mlog lowering engine for {@code unitpool} (Unit Pool as a
 * first-class virtual memory source alongside {@code span} / mergecell) and {@code flaglayout}
 * (53-bit binary and 15-digit decimal bitfield layouts on {@code @unit.flag}).
 *
 * <p>Both declaration cards emit 0 runtime instructions. Small pools ({@code size <= 4}) lower
 * dynamic indexing to a branchless {@code select} chain; larger pools ({@code size >= 5}) lower
 * to a shared {@code @counter} jump-table subroutine emitted once at the program epilogue.</p>
 */
public final class UnitPoolRegistry{
    public static final int SELECT_THRESHOLD = 4;
    public static final int MAX_BINARY_BITS = 53;
    public static final int MAX_DECIMAL_DIGITS = 15;
    private static final long MASK_53 = (1L << 53) - 1L;

    public static final class UnitPoolInfo{
        public final String name;
        public final int size;
        public final boolean valueMode;
        public final boolean rawTable;

        public UnitPoolInfo(String name, int size, boolean valueMode, boolean rawTable){
            this.name = name;
            this.size = size;
            this.valueMode = valueMode;
            this.rawTable = rawTable;
        }

        public String slotVar(int idx){ return "__ls_up_" + name + "_" + idx; }
        public String idxVar(){ return "__ls_up_" + name + "_idx"; }
        public String valVar(){ return "__ls_up_" + name + "_val"; }
        public String retVar(){ return "__ls_up_" + name + "_ret"; }
        public String getLabel(){ return "__ls_up_" + name + "_get"; }
        public String setLabel(){ return "__ls_up_" + name + "_set"; }
        public String bindLabel(){ return "__ls_up_" + name + "_bind"; }
    }

    public static final class FieldSpec{
        public final String name;
        public final int width;
        /** Binary bit shift (LSB-to-MSB) or decimal digit offset (MSB-to-LSB). */
        public final int offset;
        /** Binary mask (2^w - 1) or decimal mod10 (10^w). */
        public final long maskOrMod;
        /** Binary 53-bit clearMask ((2^53-1) ^ (mask << shift)) or decimal pow10 (10^offset). */
        public final long clearOrPow10;

        public FieldSpec(String name, int width, int offset, long maskOrMod, long clearOrPow10){
            this.name = name;
            this.width = width;
            this.offset = offset;
            this.maskOrMod = maskOrMod;
            this.clearOrPow10 = clearOrPow10;
        }
    }

    public static final class FlagLayoutInfo{
        public final String name;
        public final boolean decimal;
        public final int totalWidth;
        public final LinkedHashMap<String, FieldSpec> fields;

        public FlagLayoutInfo(String name, boolean decimal, int totalWidth, LinkedHashMap<String, FieldSpec> fields){
            this.name = name;
            this.decimal = decimal;
            this.totalWidth = totalWidth;
            this.fields = fields;
        }
    }

    private final Map<String, UnitPoolInfo> pools;
    private final Map<String, FlagLayoutInfo> layouts;
    /** Pools that are read by at least one non-bind operation (get/read/write/readFlag/writeFlag/syncTo/syncFrom). */
    private final Set<String> nonBindReadPools;
    private final Set<String> usedGetSubs = new LinkedHashSet<>();
    private final Set<String> usedSetSubs = new LinkedHashSet<>();
    private final Set<String> usedBindSubs = new LinkedHashSet<>();
    private int labelSeq = 0;

    private static final UnitPoolRegistry EMPTY = new UnitPoolRegistry(Collections.emptyMap(), Collections.emptyMap(), Collections.emptySet());
    private static final ThreadLocal<UnitPoolRegistry> CURRENT = ThreadLocal.withInitial(() -> EMPTY);

    private UnitPoolRegistry(Map<String, UnitPoolInfo> pools, Map<String, FlagLayoutInfo> layouts, Set<String> nonBindReadPools){
        this.pools = pools;
        this.layouts = layouts;
        this.nonBindReadPools = nonBindReadPools;
    }

    public static UnitPoolRegistry empty(){ return EMPTY; }

    public static UnitPoolRegistry active(){
        UnitPoolRegistry r = CURRENT.get();
        return r == null ? EMPTY : r;
    }

    public static UnitPoolRegistry enter(UnitPoolRegistry registry){
        UnitPoolRegistry prev = CURRENT.get();
        CURRENT.set(registry == null ? EMPTY : registry);
        return prev;
    }

    public static void restore(UnitPoolRegistry previous){
        CURRENT.set(previous == null ? EMPTY : previous);
    }

    public static boolean isKnownMethod(String op){
        if(op == null) return false;
        switch(op){
            case "get": case "set": case "bind": case "readFlag": case "writeFlag":
            case "syncTo": case "syncFrom": case "readField": case "writeField":
            case "extract": case "pack":
                return true;
            default:
                return false;
        }
    }

    public static boolean isPool(String name){
        return name != null && active().pools.containsKey(name);
    }

    public static boolean isLayout(String name){
        return name != null && active().layouts.containsKey(name);
    }

    public static UnitPoolInfo poolOf(String name){
        return name == null ? null : active().pools.get(name);
    }

    public static FlagLayoutInfo layoutOf(String name){
        return name == null ? null : active().layouts.get(name);
    }

    public boolean hasUsedSubroutines(){
        return !usedGetSubs.isEmpty() || !usedSetSubs.isEmpty() || !usedBindSubs.isEmpty();
    }

    private int nextId(){ return labelSeq++; }

    /** Parses and validates a flaglayout spec string (returns null if valid, or error message). */
    public static FlagLayoutInfo parseFlagLayout(String name, String rawSpec){
        if(name == null || !isValidIdent(name)){
            throw new IllegalArgumentException("flaglayout: invalid layout name '" + name + "'");
        }
        String spec = rawSpec == null ? "" : rawSpec.trim();
        if(spec.isEmpty()){
            throw new IllegalArgumentException("flaglayout '" + name + "': specification cannot be empty");
        }
        boolean decimal = false;
        if(spec.startsWith("dec ") || spec.startsWith("dec\t")){
            decimal = true;
            spec = spec.substring(4).trim();
        }
        String[] parts = spec.split(",");
        List<String> fNames = new ArrayList<>();
        List<Integer> fWidths = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        int total = 0;
        for(String rawPart : parts){
            String part = rawPart.trim();
            if(part.isEmpty()) continue;
            int colon = part.indexOf(':');
            if(colon <= 0 || colon >= part.length() - 1){
                throw new IllegalArgumentException("flaglayout '" + name + "': expected 'field:width', got '" + part + "'");
            }
            String fn = part.substring(0, colon).trim();
            String ws = part.substring(colon + 1).trim();
            if(!isValidIdent(fn)){
                throw new IllegalArgumentException("flaglayout '" + name + "': invalid field name '" + fn + "'");
            }
            if(!seen.add(fn)){
                throw new IllegalArgumentException("flaglayout '" + name + "': duplicate field '" + fn + "'");
            }
            int w;
            try{
                w = Integer.parseInt(ws);
            }catch(NumberFormatException e){
                throw new IllegalArgumentException("flaglayout '" + name + "': invalid width '" + ws + "' for field '" + fn + "'");
            }
            if(w <= 0){
                throw new IllegalArgumentException("flaglayout '" + name + "': width must be >= 1 for field '" + fn + "'");
            }
            total += w;
            fNames.add(fn);
            fWidths.add(w);
        }
        if(fNames.isEmpty()){
            throw new IllegalArgumentException("flaglayout '" + name + "': no fields declared");
        }
        if(decimal){
            if(total > MAX_DECIMAL_DIGITS){
                throw new IllegalArgumentException("flaglayout '" + name + "': decimal layout total " + total
                    + " digits exceeds IEEE-754 double limit (" + MAX_DECIMAL_DIGITS + ")");
            }
        }else{
            if(total > MAX_BINARY_BITS){
                throw new IllegalArgumentException("flaglayout '" + name + "': binary layout total " + total
                    + " bits exceeds IEEE-754 double limit (" + MAX_BINARY_BITS + ")");
            }
        }

        LinkedHashMap<String, FieldSpec> fields = new LinkedHashMap<>();
        if(decimal){
            int remaining = total;
            for(int i = 0; i < fNames.size(); i++){
                int w = fWidths.get(i);
                remaining -= w;
                long pow10 = pow10(remaining);
                long mod10 = pow10(w);
                fields.put(fNames.get(i), new FieldSpec(fNames.get(i), w, remaining, mod10, pow10));
            }
        }else{
            int shift = 0;
            for(int i = 0; i < fNames.size(); i++){
                int w = fWidths.get(i);
                long mask = (1L << w) - 1L;
                long clearMask = MASK_53 ^ (mask << shift);
                fields.put(fNames.get(i), new FieldSpec(fNames.get(i), w, shift, mask, clearMask));
                shift += w;
            }
        }
        return new FlagLayoutInfo(name, decimal, total, fields);
    }

    /** Builds the strict compile-time registry from all statements in a program. */
    public static UnitPoolRegistry compileRegistry(Seq<LStatement> statements, Set<String> forbiddenNames){
        Map<String, FlagLayoutInfo> layouts = new LinkedHashMap<>();
        Map<String, UnitPoolInfo> pools = new LinkedHashMap<>();
        if(statements == null) return EMPTY;

        // Pass 1: collect flaglayouts
        for(int i = 0; i < statements.size; i++){
            LStatement st = statements.get(i);
            if(st instanceof FlagLayoutStatement fl){
                String name = fl.name == null ? "" : fl.name.trim();
                if(forbiddenNames != null && forbiddenNames.contains(name)){
                    throw new IllegalArgumentException("flaglayout at statement " + i + ": name '" + name + "' shadows a function");
                }
                if(layouts.containsKey(name)){
                    throw new IllegalArgumentException("flaglayout at statement " + i + ": duplicate layout '" + name + "'");
                }
                layouts.put(name, parseFlagLayout(name, fl.spec));
            }
        }

        // Pass 2: collect unitpools
        for(int i = 0; i < statements.size; i++){
            LStatement st = statements.get(i);
            if(st instanceof UnitPoolStatement up){
                String name = up.name == null ? "" : up.name.trim();
                if(!isValidIdent(name)){
                    throw new IllegalArgumentException("unitpool at statement " + i + ": invalid pool name '" + name + "'");
                }
                if(forbiddenNames != null && forbiddenNames.contains(name)){
                    throw new IllegalArgumentException("unitpool at statement " + i + ": name '" + name + "' shadows a function");
                }
                if(pools.containsKey(name) || layouts.containsKey(name) || SpanAccess.isSpan(name)){
                    throw new IllegalArgumentException("unitpool at statement " + i + ": duplicate name '" + name + "'");
                }
                int size;
                try{
                    size = Integer.parseInt(up.size == null ? "" : up.size.trim());
                }catch(NumberFormatException e){
                    throw new IllegalArgumentException("unitpool '" + name + "': size must be a positive integer, got '" + up.size + "'");
                }
                if(size <= 0){
                    throw new IllegalArgumentException("unitpool '" + name + "': size must be >= 1, got " + size);
                }
                pools.put(name, new UnitPoolInfo(name, size, up.valueMode, up.rawTable));
            }
        }
        if(pools.isEmpty() && layouts.isEmpty()) return EMPTY;
        Set<String> nonBindReads = collectNonBindReadPools(statements, pools.keySet());
        return new UnitPoolRegistry(pools, layouts, nonBindReads);
    }

    /**
     * Conservatively identifies which pools are read by operations other than {@code bind(i)}
     * (i.e. {@code get}, {@code read}, {@code write}, {@code readFlag}, {@code writeFlag},
     * {@code syncTo}, {@code syncFrom}). Pools absent from the returned set may lower dynamic
     * {@code bind(i)} directly to a dedicated {@code ubind} jump table when {@code size >= 5}.
     */
    private static Set<String> collectNonBindReadPools(Seq<LStatement> statements, Set<String> poolNames){
        if(poolNames.isEmpty() || statements == null) return Collections.emptySet();
        Set<String> nonBind = new LinkedHashSet<>();
        StringBuilder buf = new StringBuilder();
        for(int i = 0; i < statements.size; i++){
            LStatement st = statements.get(i);
            if(st == null || st instanceof UnitPoolStatement || st instanceof FlagLayoutStatement) continue;
            if(st instanceof mindustry.logic.LStatements.ReadStatement r){
                if(poolNames.contains(r.target)) nonBind.add(r.target);
                continue;
            }
            if(st instanceof mindustry.logic.LStatements.WriteStatement w){
                if(poolNames.contains(w.target)) nonBind.add(w.target);
                continue;
            }
            if(st instanceof logicsugar.assist.data.DataCallStatement dc){
                String op = dc.operation == null ? "" : dc.operation.trim();
                String args = dc.arguments == null ? "" : dc.arguments.trim();
                int comma = args.indexOf(',');
                String recv = (comma >= 0 ? args.substring(0, comma) : args).trim();
                if(poolNames.contains(recv) && !"bind".equals(op) && !"set".equals(op)){
                    nonBind.add(recv);
                }
                continue;
            }
            // Any expression-bearing statement (ExprStatement, If/While/For/Return/PrintFmt, etc.):
            // scan serialized text for `<poolName>.<method>` where method != bind and != set.
            buf.setLength(0);
            try{
                st.write(buf);
            }catch(Throwable ignored){
                continue;
            }
            String text = buf.toString();
            for(String poolName : poolNames){
                if(nonBind.contains(poolName)) continue;
                if(mentionsNonBindMethod(text, poolName)){
                    nonBind.add(poolName);
                }
            }
        }
        return nonBind;
    }

    private static boolean mentionsNonBindMethod(String text, String poolName){
        String needle = poolName + ".";
        int from = 0;
        while(true){
            int idx = text.indexOf(needle, from);
            if(idx < 0) return false;
            if(idx > 0){
                char prev = text.charAt(idx - 1);
                if(Character.isLetterOrDigit(prev) || prev == '_' || prev == '.'){
                    from = idx + needle.length();
                    continue;
                }
            }
            int mStart = idx + needle.length();
            int mEnd = mStart;
            while(mEnd < text.length() && (Character.isLetterOrDigit(text.charAt(mEnd)) || text.charAt(mEnd) == '_')){
                mEnd++;
            }
            String method = text.substring(mStart, mEnd);
            if(!"bind".equals(method) && !"set".equals(method)){
                return true;
            }
            from = mEnd;
        }
    }

    // ===== Virtual Memory Integration (read/write) & Pool Lowering =====

    /** Lowers {@code read dst pool idx} -> zero-ubind {@code sensor dst <slot/val> @flag} (zero redundant copy). */
    public static void appendRead(StringBuilder out, String dst, String poolName, String idx){
        UnitPoolRegistry reg = active();
        UnitPoolInfo pool = reg.pools.get(poolName);
        if(pool == null) throw new IllegalArgumentException("Unknown unitpool '" + poolName + "'");
        String uRef = reg.emitPoolGetRef(out, pool, idx, "__ls_up_u");
        out.append("sensor ").append(dst).append(' ').append(uRef).append(" @flag\n");
    }

    /** Lowers {@code write val pool idx} -> null-guarded {@code ubind <slot/val>; ucontrol flag val} preserving {@code @unit}. */
    public static void appendWrite(StringBuilder out, String val, String poolName, String idx){
        UnitPoolRegistry reg = active();
        UnitPoolInfo pool = reg.pools.get(poolName);
        if(pool == null) throw new IllegalArgumentException("Unknown unitpool '" + poolName + "'");
        String uRef = reg.emitPoolGetRef(out, pool, idx, "__ls_up_u");
        int id = reg.nextId();
        String skip = "__ls_up_wf_" + id;
        out.append("jump ").append(skip).append(" equal ").append(uRef).append(" null\n");
        out.append("set __ls_up_saved_u @unit\n");
        out.append("ubind ").append(uRef).append('\n');
        out.append("ucontrol flag ").append(val).append(" 0 0 0 0\n");
        out.append("ubind __ls_up_saved_u\n");
        out.append(skip).append(":\n");
    }

    /**
     * Handles {@code datacall <op> <dest|~> "<recv, args...>"} when {@code recv} is a declared
     * {@code unitpool} or {@code flaglayout}. Returns {@code true} if handled.
     */
    public static boolean tryEmitDataCall(String operation, String destination, List<String> args, StringBuilder out){
        if(args == null || args.isEmpty()) return false;
        String recv = args.get(0).trim();
        UnitPoolRegistry reg = active();

        UnitPoolInfo pool = reg.pools.get(recv);
        if(pool != null){
            reg.emitPoolCall(pool, operation, destination, args, out);
            return true;
        }
        FlagLayoutInfo layout = reg.layouts.get(recv);
        if(layout != null){
            reg.emitLayoutCall(layout, operation, destination, args, out);
            return true;
        }
        return false;
    }

    private void emitPoolCall(UnitPoolInfo pool, String op, String dest, List<String> args, StringBuilder out){
        String d = (dest == null || dest.isEmpty() || "~".equals(dest)) ? "__ls_up_discard" : dest;
        switch(op){
            case "get": {
                requireArity(pool.name + ".get", args, 2);
                emitPoolGet(out, pool, args.get(1), d);
                return;
            }
            case "set": {
                requireArity(pool.name + ".set", args, 3);
                emitPoolSet(out, pool, args.get(1), args.get(2));
                return;
            }
            case "bind": {
                requireArity(pool.name + ".bind", args, 2);
                emitPoolBind(out, pool, args.get(1));
                return;
            }
            case "readFlag": {
                requireArity(pool.name + ".readFlag", args, 2);
                appendRead(out, d, pool.name, args.get(1));
                return;
            }
            case "writeFlag": {
                requireArity(pool.name + ".writeFlag", args, 3);
                appendWrite(out, args.get(2), pool.name, args.get(1));
                return;
            }
            case "syncTo": {
                requireArity(pool.name + ".syncTo", args, 3);
                emitSyncToSpan(out, pool, args.get(1).trim(), args.get(2).trim());
                return;
            }
            case "syncFrom": {
                requireArity(pool.name + ".syncFrom", args, 3);
                emitSyncFromSpan(out, pool, args.get(1).trim(), args.get(2).trim());
                return;
            }
            default:
                throw new IllegalArgumentException("Unknown unitpool method '" + pool.name + "." + op + "'");
        }
    }

    private void emitLayoutCall(FlagLayoutInfo layout, String op, String dest, List<String> args, StringBuilder out){
        String d = (dest == null || dest.isEmpty() || "~".equals(dest)) ? "__ls_fl_discard" : dest;
        switch(op){
            case "get":
            case "readField": {
                requireArity(layout.name + "." + op, args, 3);
                FieldSpec f = requireField(layout, unquote(args.get(2)));
                out.append("sensor __ls_fl_f ").append(args.get(1).trim()).append(" @flag\n");
                emitExtractField(out, layout, f, "__ls_fl_f", d);
                return;
            }
            case "extract": {
                requireArity(layout.name + ".extract", args, 3);
                FieldSpec f = requireField(layout, unquote(args.get(2)));
                emitExtractField(out, layout, f, args.get(1).trim(), d);
                return;
            }
            case "set":
            case "writeField": {
                requireArity(layout.name + "." + op, args, 4);
                FieldSpec f = requireField(layout, unquote(args.get(2)));
                emitWriteField(out, layout, f, args.get(1).trim(), args.get(3).trim());
                return;
            }
            case "pack": {
                int expected = layout.fields.size() + 1;
                if(args.size() != expected){
                    throw new IllegalArgumentException(layout.name + ".pack expects " + layout.fields.size()
                        + " argument(s), got " + (args.size() - 1));
                }
                emitPackFields(out, layout, args, d);
                return;
            }
            default:
                throw new IllegalArgumentException("Unknown flaglayout method '" + layout.name + "." + op + "'");
        }
    }

    private void emitPoolGet(StringBuilder out, UnitPoolInfo pool, String rawIdx, String dst){
        String idx = rawIdx.trim();
        Integer c = tryParseInt(idx);
        if(c != null){
            if(c < 0 || c >= pool.size){
                out.append("set ").append(dst).append(" null\n");
            }else{
                out.append("set ").append(dst).append(' ').append(pool.slotVar(c)).append('\n');
            }
            return;
        }
        if(pool.size <= SELECT_THRESHOLD){
            String cmpIdx = idx;
            if(!pool.rawTable){
                out.append("op floor __ls_up_i ").append(idx).append(" 0\n");
                cmpIdx = "__ls_up_i";
            }
            out.append("set ").append(dst).append(" null\n");
            for(int k = 0; k < pool.size; k++){
                out.append("select ").append(dst).append(" equal ").append(cmpIdx).append(' ').append(k).append(' ')
                    .append(pool.slotVar(k)).append(' ').append(dst).append('\n');
            }
        }else{
            usedGetSubs.add(pool.name);
            out.append("set ").append(pool.idxVar()).append(' ').append(idx).append('\n');
            out.append("op add ").append(pool.retVar()).append(" @counter 1\n");
            out.append("jump ").append(pool.getLabel()).append(" always x false\n");
            out.append("set ").append(dst).append(' ').append(pool.valVar()).append('\n');
        }
    }

    /**
     * Evaluates {@code pool[rawIdx]} and returns the variable holding the result directly,
     * avoiding a redundant {@code set scratch valVar} copy for constant indices and large jump tables.
     */
    private String emitPoolGetRef(StringBuilder out, UnitPoolInfo pool, String rawIdx, String scratchVar){
        String idx = rawIdx.trim();
        Integer c = tryParseInt(idx);
        if(c != null){
            return (c < 0 || c >= pool.size) ? "null" : pool.slotVar(c);
        }
        if(pool.size <= SELECT_THRESHOLD){
            emitPoolGet(out, pool, idx, scratchVar);
            return scratchVar;
        }
        usedGetSubs.add(pool.name);
        out.append("set ").append(pool.idxVar()).append(' ').append(idx).append('\n');
        out.append("op add ").append(pool.retVar()).append(" @counter 1\n");
        out.append("jump ").append(pool.getLabel()).append(" always x false\n");
        return pool.valVar();
    }

    private void emitPoolBind(StringBuilder out, UnitPoolInfo pool, String rawIdx){
        String idx = rawIdx.trim();
        Integer c = tryParseInt(idx);
        if(c != null){
            if(c < 0 || c >= pool.size){
                out.append("ubind null\n");
            }else{
                out.append("ubind ").append(pool.slotVar(c)).append('\n');
            }
            return;
        }
        if(pool.size > SELECT_THRESHOLD && !pool.valueMode && !nonBindReadPools.contains(pool.name)){
            usedBindSubs.add(pool.name);
            out.append("set ").append(pool.idxVar()).append(' ').append(idx).append('\n');
            out.append("op add ").append(pool.retVar()).append(" @counter 1\n");
            out.append("jump ").append(pool.bindLabel()).append(" always x false\n");
            return;
        }
        String uRef = emitPoolGetRef(out, pool, idx, "__ls_up_u");
        out.append("ubind ").append(uRef).append('\n');
    }

    private void emitPoolSet(StringBuilder out, UnitPoolInfo pool, String rawIdx, String rawUnit){
        String idx = rawIdx.trim();
        String u = rawUnit.trim();
        Integer c = tryParseInt(idx);
        if(c != null){
            if(c >= 0 && c < pool.size){
                out.append("set ").append(pool.slotVar(c)).append(' ').append(u).append('\n');
            }
            return;
        }
        if(pool.size <= SELECT_THRESHOLD){
            String cmpIdx = idx;
            if(!pool.rawTable){
                out.append("op floor __ls_up_i ").append(idx).append(" 0\n");
                cmpIdx = "__ls_up_i";
            }
            for(int k = 0; k < pool.size; k++){
                String sv = pool.slotVar(k);
                out.append("select ").append(sv).append(" equal ").append(cmpIdx).append(' ').append(k).append(' ')
                    .append(u).append(' ').append(sv).append('\n');
            }
        }else{
            usedSetSubs.add(pool.name);
            out.append("set ").append(pool.idxVar()).append(' ').append(idx).append('\n');
            out.append("set ").append(pool.valVar()).append(' ').append(u).append('\n');
            out.append("op add ").append(pool.retVar()).append(" @counter 1\n");
            out.append("jump ").append(pool.setLabel()).append(" always x false\n");
        }
    }

    private void emitSyncToSpan(StringBuilder out, UnitPoolInfo pool, String memTarget, String base){
        int id = nextId();
        String loopLbl = "__ls_up_st_loop_" + id;
        String nextLbl = "__ls_up_st_next_" + id;
        out.append("set __ls_up_si 0\n");
        out.append(loopLbl).append(":\n");
        String uRef = emitPoolGetRef(out, pool, "__ls_up_si", "__ls_up_u");
        out.append("jump ").append(nextLbl).append(" equal ").append(uRef).append(" null\n");
        out.append("sensor __ls_up_dead ").append(uRef).append(" @dead\n");
        out.append("jump ").append(nextLbl).append(" notEqual __ls_up_dead 0\n");
        out.append("sensor __ls_up_uf ").append(uRef).append(" @flag\n");
        out.append("op add __ls_up_addr ").append(base).append(" __ls_up_si\n");
        appendMemRead(out, "__ls_up_sv", memTarget, "__ls_up_addr");
        out.append("jump ").append(nextLbl).append(" equal __ls_up_uf __ls_up_sv\n");
        appendMemWrite(out, "__ls_up_uf", memTarget, "__ls_up_addr");
        out.append(nextLbl).append(":\n");
        out.append("op add __ls_up_si __ls_up_si 1\n");
        out.append("jump ").append(loopLbl).append(" lessThan __ls_up_si ").append(pool.size).append('\n');
    }

    private void emitSyncFromSpan(StringBuilder out, UnitPoolInfo pool, String memTarget, String base){
        int id = nextId();
        String loopLbl = "__ls_up_sf_loop_" + id;
        String nextLbl = "__ls_up_sf_next_" + id;
        out.append("set __ls_up_saved_u @unit\n");
        out.append("set __ls_up_si 0\n");
        out.append(loopLbl).append(":\n");
        String uRef = emitPoolGetRef(out, pool, "__ls_up_si", "__ls_up_u");
        out.append("jump ").append(nextLbl).append(" equal ").append(uRef).append(" null\n");
        out.append("sensor __ls_up_dead ").append(uRef).append(" @dead\n");
        out.append("jump ").append(nextLbl).append(" notEqual __ls_up_dead 0\n");
        out.append("sensor __ls_up_uf ").append(uRef).append(" @flag\n");
        out.append("op add __ls_up_addr ").append(base).append(" __ls_up_si\n");
        appendMemRead(out, "__ls_up_sv", memTarget, "__ls_up_addr");
        out.append("jump ").append(nextLbl).append(" equal __ls_up_uf __ls_up_sv\n");
        out.append("ubind ").append(uRef).append('\n');
        out.append("ucontrol flag __ls_up_sv 0 0 0 0\n");
        out.append(nextLbl).append(":\n");
        out.append("op add __ls_up_si __ls_up_si 1\n");
        out.append("jump ").append(loopLbl).append(" lessThan __ls_up_si ").append(pool.size).append('\n');
        out.append("ubind __ls_up_saved_u\n");
    }

    private static void appendMemRead(StringBuilder out, String dst, String memTarget, String addr){
        if(SpanAccess.isSpan(memTarget)){
            SpanAccess.appendRead(out, dst, memTarget, addr);
        }else{
            out.append("read ").append(dst).append(' ').append(memTarget).append(' ').append(addr).append('\n');
        }
    }

    private static void appendMemWrite(StringBuilder out, String val, String memTarget, String addr){
        if(SpanAccess.isSpan(memTarget)){
            SpanAccess.appendWrite(out, val, memTarget, addr);
        }else{
            out.append("write ").append(val).append(' ').append(memTarget).append(' ').append(addr).append('\n');
        }
    }

    private void emitExtractField(StringBuilder out, FlagLayoutInfo layout, FieldSpec f, String flagVar, String dst){
        if(layout.decimal){
            if(f.offset == 0){
                out.append("op mod ").append(dst).append(' ').append(flagVar).append(' ').append(f.maskOrMod).append('\n');
            }else if(f.offset + f.width == layout.totalWidth){
                out.append("op idiv ").append(dst).append(' ').append(flagVar).append(' ').append(f.clearOrPow10).append('\n');
            }else{
                out.append("op idiv __ls_fl_t ").append(flagVar).append(' ').append(f.clearOrPow10).append('\n');
                out.append("op mod ").append(dst).append(" __ls_fl_t ").append(f.maskOrMod).append('\n');
            }
        }else{
            if(f.offset == 0){
                out.append("op and ").append(dst).append(' ').append(flagVar).append(' ').append(f.maskOrMod).append('\n');
            }else{
                out.append("op shr __ls_fl_t ").append(flagVar).append(' ').append(f.offset).append('\n');
                out.append("op and ").append(dst).append(" __ls_fl_t ").append(f.maskOrMod).append('\n');
            }
        }
    }

    private void emitWriteField(StringBuilder out, FlagLayoutInfo layout, FieldSpec f, String unitVar, String valExpr){
        int id = nextId();
        String endLbl = "__ls_fl_wf_" + id;
        out.append("jump ").append(endLbl).append(" equal ").append(unitVar).append(" null\n");
        out.append("sensor __ls_fl_f ").append(unitVar).append(" @flag\n");
        if(layout.decimal){
            if(f.clearOrPow10 == 1L){
                out.append("op mod __ls_fl_old __ls_fl_f ").append(f.maskOrMod).append('\n');
            }else{
                out.append("op idiv __ls_fl_old __ls_fl_f ").append(f.clearOrPow10).append('\n');
                out.append("op mod __ls_fl_old __ls_fl_old ").append(f.maskOrMod).append('\n');
            }
            out.append("op floor __ls_fl_v ").append(valExpr).append(" 0\n");
            out.append("op max __ls_fl_v __ls_fl_v 0\n");
            out.append("op mod __ls_fl_v __ls_fl_v ").append(f.maskOrMod).append('\n');
            out.append("op sub __ls_fl_d __ls_fl_v __ls_fl_old\n");
            if(f.clearOrPow10 != 1L){
                out.append("op mul __ls_fl_d __ls_fl_d ").append(f.clearOrPow10).append('\n');
            }
            out.append("op add __ls_fl_f __ls_fl_f __ls_fl_d\n");
        }else{
            out.append("op and __ls_fl_f __ls_fl_f ").append(f.clearOrPow10).append('\n');
            out.append("op floor __ls_fl_v ").append(valExpr).append(" 0\n");
            out.append("op max __ls_fl_v __ls_fl_v 0\n");
            out.append("op and __ls_fl_v __ls_fl_v ").append(f.maskOrMod).append('\n');
            if(f.offset > 0){
                out.append("op shl __ls_fl_v __ls_fl_v ").append(f.offset).append('\n');
            }
            out.append("op or __ls_fl_f __ls_fl_f __ls_fl_v\n");
        }
        out.append("set __ls_fl_saved_u @unit\n");
        out.append("ubind ").append(unitVar).append('\n');
        out.append("ucontrol flag __ls_fl_f 0 0 0 0\n");
        out.append("ubind __ls_fl_saved_u\n");
        out.append(endLbl).append(":\n");
    }

    private void emitPackFields(StringBuilder out, FlagLayoutInfo layout, List<String> args, String dst){
        int idx = 1;
        boolean first = true;
        for(FieldSpec f : layout.fields.values()){
            String v = args.get(idx++).trim();
            if(layout.decimal){
                if(first){
                    out.append("op floor __ls_fl_t ").append(v).append(" 0\n");
                    out.append("op max __ls_fl_t __ls_fl_t 0\n");
                    out.append("op mod ").append(dst).append(" __ls_fl_t ").append(f.maskOrMod).append('\n');
                }else{
                    out.append("op mul ").append(dst).append(' ').append(dst).append(' ').append(f.maskOrMod).append('\n');
                    out.append("op floor __ls_fl_t ").append(v).append(" 0\n");
                    out.append("op max __ls_fl_t __ls_fl_t 0\n");
                    out.append("op mod __ls_fl_t __ls_fl_t ").append(f.maskOrMod).append('\n');
                    out.append("op add ").append(dst).append(' ').append(dst).append(" __ls_fl_t\n");
                }
            }else{
                if(first){
                    out.append("op floor __ls_fl_t ").append(v).append(" 0\n");
                    out.append("op max __ls_fl_t __ls_fl_t 0\n");
                    out.append("op and ").append(dst).append(" __ls_fl_t ").append(f.maskOrMod).append('\n');
                }else{
                    out.append("op floor __ls_fl_t ").append(v).append(" 0\n");
                    out.append("op max __ls_fl_t __ls_fl_t 0\n");
                    out.append("op and __ls_fl_t __ls_fl_t ").append(f.maskOrMod).append('\n');
                    if(f.offset > 0){
                        out.append("op shl __ls_fl_t __ls_fl_t ").append(f.offset).append('\n');
                    }
                    out.append("op or ").append(dst).append(' ').append(dst).append(" __ls_fl_t\n");
                }
            }
            first = false;
        }
    }

    /** Emits shared {@code @counter} jump-table subroutines for all referenced large pools ({@code size >= 5}). */
    public void appendSubroutines(StringBuilder out){
        for(String poolName : usedGetSubs){
            UnitPoolInfo pool = pools.get(poolName);
            if(pool == null) continue;
            out.append(pool.getLabel()).append(":\n");
            if(!pool.rawTable){
                String oob = pool.getLabel() + "_oob";
                String ok = pool.getLabel() + "_ok";
                out.append("op floor ").append(pool.idxVar()).append(' ').append(pool.idxVar()).append(" 0\n");
                out.append("jump ").append(ok).append(" greaterThanEq ").append(pool.idxVar()).append(" 0\n");
                out.append("jump ").append(oob).append(" always x false\n");
                out.append(ok).append(":\n");
                out.append("jump ").append(oob).append(" greaterThanEq ").append(pool.idxVar()).append(' ').append(pool.size).append('\n');
            }
            out.append("op mul ").append(pool.idxVar()).append(' ').append(pool.idxVar()).append(" 2\n");
            out.append("op add @counter @counter ").append(pool.idxVar()).append('\n');
            for(int k = 0; k < pool.size; k++){
                out.append("set ").append(pool.valVar()).append(' ').append(pool.slotVar(k)).append('\n');
                out.append("set @counter ").append(pool.retVar()).append('\n');
            }
            if(!pool.rawTable){
                out.append(pool.getLabel()).append("_oob:\n");
                out.append("set ").append(pool.valVar()).append(" null\n");
                out.append("set @counter ").append(pool.retVar()).append('\n');
            }
        }
        for(String poolName : usedSetSubs){
            UnitPoolInfo pool = pools.get(poolName);
            if(pool == null) continue;
            out.append(pool.setLabel()).append(":\n");
            if(!pool.rawTable){
                String oob = pool.setLabel() + "_oob";
                String ok = pool.setLabel() + "_ok";
                out.append("op floor ").append(pool.idxVar()).append(' ').append(pool.idxVar()).append(" 0\n");
                out.append("jump ").append(ok).append(" greaterThanEq ").append(pool.idxVar()).append(" 0\n");
                out.append("jump ").append(oob).append(" always x false\n");
                out.append(ok).append(":\n");
                out.append("jump ").append(oob).append(" greaterThanEq ").append(pool.idxVar()).append(' ').append(pool.size).append('\n');
            }
            out.append("op mul ").append(pool.idxVar()).append(' ').append(pool.idxVar()).append(" 2\n");
            out.append("op add @counter @counter ").append(pool.idxVar()).append('\n');
            for(int k = 0; k < pool.size; k++){
                out.append("set ").append(pool.slotVar(k)).append(' ').append(pool.valVar()).append('\n');
                out.append("set @counter ").append(pool.retVar()).append('\n');
            }
            if(!pool.rawTable){
                out.append(pool.setLabel()).append("_oob:\n");
                out.append("set @counter ").append(pool.retVar()).append('\n');
            }
        }
        for(String poolName : usedBindSubs){
            UnitPoolInfo pool = pools.get(poolName);
            if(pool == null) continue;
            out.append(pool.bindLabel()).append(":\n");
            if(!pool.rawTable){
                String oob = pool.bindLabel() + "_oob";
                String ok = pool.bindLabel() + "_ok";
                out.append("op floor ").append(pool.idxVar()).append(' ').append(pool.idxVar()).append(" 0\n");
                out.append("jump ").append(ok).append(" greaterThanEq ").append(pool.idxVar()).append(" 0\n");
                out.append("jump ").append(oob).append(" always x false\n");
                out.append(ok).append(":\n");
                out.append("jump ").append(oob).append(" greaterThanEq ").append(pool.idxVar()).append(' ').append(pool.size).append('\n');
            }
            out.append("op mul ").append(pool.idxVar()).append(' ').append(pool.idxVar()).append(" 2\n");
            out.append("op add @counter @counter ").append(pool.idxVar()).append('\n');
            for(int k = 0; k < pool.size; k++){
                out.append("ubind ").append(pool.slotVar(k)).append('\n');
                out.append("set @counter ").append(pool.retVar()).append('\n');
            }
            if(!pool.rawTable){
                out.append(pool.bindLabel()).append("_oob:\n");
                out.append("ubind null\n");
                out.append("set @counter ").append(pool.retVar()).append('\n');
            }
        }
    }

    private static FieldSpec requireField(FlagLayoutInfo layout, String fieldName){
        FieldSpec f = layout.fields.get(fieldName);
        if(f == null){
            throw new IllegalArgumentException("flaglayout '" + layout.name + "' has no field '" + fieldName + "'");
        }
        return f;
    }

    private static void requireArity(String op, List<String> args, int expected){
        if(args.size() != expected){
            throw new IllegalArgumentException(op + " expects " + (expected - 1) + " argument(s), got " + (args.size() - 1));
        }
    }

    private static String unquote(String raw){
        if(raw == null) return "";
        String t = raw.trim();
        if(t.length() >= 4 && t.startsWith("\\\"") && t.endsWith("\\\"")){
            return t.substring(2, t.length() - 2);
        }
        if(t.length() >= 2 && ((t.charAt(0) == '"' && t.charAt(t.length() - 1) == '"')
            || (t.charAt(0) == '\'' && t.charAt(t.length() - 1) == '\''))){
            return t.substring(1, t.length() - 1);
        }
        return t;
    }

    private static Integer tryParseInt(String s){
        if(s == null || s.isEmpty()) return null;
        try{
            return Integer.valueOf(s);
        }catch(NumberFormatException e){
            return null;
        }
    }

    private static long pow10(int exp){
        long r = 1L;
        for(int i = 0; i < exp; i++) r *= 10L;
        return r;
    }

    public static boolean isValidIdent(String s){
        if(s == null || s.isEmpty()) return false;
        if(s.startsWith("__ls_") || s.startsWith("@")) return false;
        char c0 = s.charAt(0);
        if(!(Character.isLetter(c0) || c0 == '_')) return false;
        for(int i = 1; i < s.length(); i++){
            char c = s.charAt(i);
            if(!(Character.isLetterOrDigit(c) || c == '_' || c == '-')) return false;
        }
        return true;
    }
}

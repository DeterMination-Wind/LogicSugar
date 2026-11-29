package logicsugar.assist.tutorial;

import logicsugar.assist.data.ChainModule;
import logicsugar.assist.data.DataCallStatement;
import logicsugar.assist.data.MapModule;
import logicsugar.assist.data.SetModule;
import logicsugar.assist.expr.ExprStatement;
import mindustry.logic.LStatement;
import mindustry.logic.SugarStatements;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 轻量前置条件防呆检查器（纯提示，不修改任何编译产物）。
 *
 * <p>检测需要显式初始化/清空的数据结构（{@code map} / {@code uset} / {@code chain}）：
 * 当程序声明了实例并调用了该实例的读写操作，但全程序完全未调用对应的
 * {@code map_clear} / {@code set_clear} / {@code chain_init} / {@code chain_clear}
 * （或其旧名别名）时，产出 {@link Notice} 供 UI 展示非阻塞提醒。</p>
 *
 * <p>纯逻辑实现，不依赖 {@code Core.scene} 或 {@code Vars.ui}，可在无头自测中直接运行。</p>
 */
public final class PreconditionGuard{
    public static final String GUARD_MAP_CLEAR = "logicsugar.tutorial.guard.mapClear";
    public static final String GUARD_SET_CLEAR = "logicsugar.tutorial.guard.setClear";
    public static final String GUARD_CHAIN_INIT = "logicsugar.tutorial.guard.chainInit";

    private static final Set<String> MAP_INIT_OPS = setOf("map_clear", "mapclear");
    private static final Set<String> MAP_USE_OPS = setOf(
        "map_set", "map_get", "map_contains", "map_erase", "map_size",
        "mapset", "mapget", "maphas", "mapdel", "maplen", "mapsize"
    );
    private static final Set<String> MAP_USE_METHODS = setOf(
        "get", "lookup", "has", "contains", "containskey", "size", "set", "erase", "del", "len"
    );
    private static final Set<String> MAP_INIT_METHODS = setOf("clear");

    private static final Set<String> SET_INIT_OPS = setOf("set_clear", "uclear");
    private static final Set<String> SET_USE_OPS = setOf(
        "set_add", "set_contains", "set_remove", "set_size",
        "uadd", "uhas", "udel", "ulen", "usize"
    );
    private static final Set<String> SET_USE_METHODS = setOf(
        "has", "contains", "size", "add", "remove", "del", "len"
    );
    private static final Set<String> SET_INIT_METHODS = setOf("clear");

    private static final Set<String> CHAIN_INIT_OPS = setOf(
        "chain_init", "chain_clear", "cinit", "cclear"
    );
    private static final Set<String> CHAIN_USE_OPS = setOf(
        "chain_alloc", "chain_free", "chain_get", "chain_set",
        "chain_next", "chain_link", "chain_set_head", "chain_head", "chain_len",
        "cnew", "cfree", "cget", "cset", "cnext", "clink", "cshead", "chead", "clen"
    );
    private static final Set<String> CHAIN_USE_METHODS = setOf(
        "get", "next", "head", "len", "size", "alloc", "free", "set", "link", "sethead"
    );
    private static final Set<String> CHAIN_INIT_METHODS = setOf("init", "clear");

    private PreconditionGuard(){
    }

    /** 一条防呆提醒。 */
    public static final class Notice{
        public final String topicId;
        public final String targetName;
        public final String bundleKey;

        public Notice(String topicId, String targetName, String bundleKey){
            this.topicId = topicId;
            this.targetName = targetName;
            this.bundleKey = bundleKey;
        }

        @Override
        public boolean equals(Object obj){
            if(this == obj) return true;
            if(!(obj instanceof Notice other)) return false;
            return Objects.equals(topicId, other.topicId)
                && Objects.equals(targetName, other.targetName)
                && Objects.equals(bundleKey, other.bundleKey);
        }

        @Override
        public int hashCode(){
            return Objects.hash(topicId, targetName, bundleKey);
        }

        @Override
        public String toString(){
            return "Notice{" + topicId + ":" + targetName + " -> " + bundleKey + "}";
        }
    }

    private enum Kind{
        MAP("map", GUARD_MAP_CLEAR, MAP_INIT_OPS, MAP_USE_OPS, MAP_INIT_METHODS, MAP_USE_METHODS, true),
        USET("uset", GUARD_SET_CLEAR, SET_INIT_OPS, SET_USE_OPS, SET_INIT_METHODS, SET_USE_METHODS, false),
        CHAIN("chain", GUARD_CHAIN_INIT, CHAIN_INIT_OPS, CHAIN_USE_OPS, CHAIN_INIT_METHODS, CHAIN_USE_METHODS, true);

        final String topicId;
        final String bundleKey;
        final Set<String> initOps;
        final Set<String> useOps;
        final Set<String> initMethods;
        final Set<String> useMethods;
        final boolean hasSubscript;

        Kind(String topicId, String bundleKey,
             Set<String> initOps, Set<String> useOps,
             Set<String> initMethods, Set<String> useMethods,
             boolean hasSubscript){
            this.topicId = topicId;
            this.bundleKey = bundleKey;
            this.initOps = initOps;
            this.useOps = useOps;
            this.initMethods = initMethods;
            this.useMethods = useMethods;
            this.hasSubscript = hasSubscript;
        }
    }

    private static final class Tracked{
        final String name;
        final Kind kind;
        boolean used;
        boolean initialized;

        Tracked(String name, Kind kind){
            this.name = name;
            this.kind = kind;
        }
    }

    /**
     * 扫描给定语句序列，检查已声明的 {@code map} / {@code uset} / {@code chain} 是否被使用但遗漏初始化/清空。
     */
    public static List<Notice> check(Iterable<LStatement> statements){
        if(statements == null) return Collections.emptyList();

        List<LStatement> list = new ArrayList<>();
        Map<String, Tracked> declared = new LinkedHashMap<>();

        for(LStatement statement : statements){
            if(statement == null) continue;
            list.add(statement);
            registerDeclaration(statement, declared);
        }

        if(declared.isEmpty()) return Collections.emptyList();

        for(LStatement statement : list){
            scanStatement(statement, declared);
        }

        List<Notice> notices = new ArrayList<>();
        for(Tracked tracked : declared.values()){
            if(tracked.used && !tracked.initialized){
                notices.add(new Notice(tracked.kind.topicId, tracked.name, tracked.kind.bundleKey));
            }
        }
        return notices;
    }

    private static void registerDeclaration(LStatement statement, Map<String, Tracked> declared){
        if(statement instanceof MapModule.MapStatement card){
            String name = cleanName(card.map);
            if(name != null && !declared.containsKey(name)) declared.put(name, new Tracked(name, Kind.MAP));
        }else if(statement instanceof SetModule.USetStatement card){
            String name = cleanName(card.uset);
            if(name != null && !declared.containsKey(name)) declared.put(name, new Tracked(name, Kind.USET));
        }else if(statement instanceof ChainModule.ChainDeclStatement card){
            String name = cleanName(card.name);
            if(name != null && !declared.containsKey(name)) declared.put(name, new Tracked(name, Kind.CHAIN));
        }
    }

    private static void scanStatement(LStatement statement, Map<String, Tracked> declared){
        if(statement instanceof DataCallStatement call){
            String op = call.canonicalOperation();
            if(op == null || op.trim().isEmpty()) op = call.operation;
            String normalizedOp = op == null ? "" : op.trim().toLowerCase(Locale.ROOT);
            String firstArg = extractFirstArg(call.arguments);
            recordFunctionCall(normalizedOp, firstArg, declared);
            // 实参本身也可能嵌套表达式调用（如 map_set(m, k, map_get(m2, k2))）
            scanExpression(call.arguments, declared);
            return;
        }

        if(statement instanceof ExprStatement expr){
            scanExpression(expr.expr, declared);
            return;
        }

        if(statement instanceof SugarStatements.IfBeginStatement st && st.expressionMode){
            scanExpression(st.conditionExpr, declared);
        }else if(statement instanceof SugarStatements.ElseIfStatement st && st.expressionMode){
            scanExpression(st.conditionExpr, declared);
        }else if(statement instanceof SugarStatements.WhileBeginStatement st && st.expressionMode){
            scanExpression(st.conditionExpr, declared);
        }else if(statement instanceof SugarStatements.ForBeginStatement st && st.expressionMode){
            scanExpression(st.conditionExpr, declared);
        }else if(statement instanceof SugarStatements.FuncCallStatement st){
            scanExpression(st.args, declared);
        }else if(statement instanceof SugarStatements.ReturnStatement st){
            scanExpression(st.expr, declared);
        }
    }

    private static void recordFunctionCall(String lowerFunc, String firstArg, Map<String, Tracked> declared){
        if(lowerFunc == null || lowerFunc.isEmpty() || firstArg == null || firstArg.isEmpty()) return;
        Tracked tracked = declared.get(firstArg);
        if(tracked == null) return;
        if(tracked.kind.initOps.contains(lowerFunc)){
            tracked.initialized = true;
        }else if(tracked.kind.useOps.contains(lowerFunc)){
            tracked.used = true;
        }
    }

    /**
     * 轻量词法扫描：从表达式文本中识别函数调用 {@code op(target, ...)}、
     * 方法糖 {@code target.method(...)} 与下标糖 {@code target[...]}，自动跳过字符串字面量。
     */
    static void scanExpression(String text, Map<String, Tracked> declared){
        if(text == null || text.isEmpty() || declared.isEmpty()) return;
        int len = text.length();
        int i = 0;
        while(i < len){
            char ch = text.charAt(i);
            if(ch == '"'){
                i = skipString(text, i);
                continue;
            }
            if(!isIdentStart(ch)){
                i++;
                continue;
            }
            int start = i;
            i++;
            while(i < len && isIdentPart(text.charAt(i))) i++;
            String ident = text.substring(start, i);

            int next = skipSpaces(text, i);
            if(next >= len) break;
            char after = text.charAt(next);

            if(after == '('){
                // 函数调用：ident(firstArg, ...)
                String firstArg = readFirstArgAtOpenParen(text, next);
                recordFunctionCall(ident.toLowerCase(Locale.ROOT), firstArg, declared);
            }else if(after == '.'){
                // 方法调用糖：target.method(...)
                Tracked tracked = declared.get(ident);
                if(tracked != null){
                    int mStart = skipSpaces(text, next + 1);
                    if(mStart < len && isIdentStart(text.charAt(mStart))){
                        int mEnd = mStart + 1;
                        while(mEnd < len && isIdentPart(text.charAt(mEnd))) mEnd++;
                        int afterMethod = skipSpaces(text, mEnd);
                        if(afterMethod < len && text.charAt(afterMethod) == '('){
                            String method = text.substring(mStart, mEnd).toLowerCase(Locale.ROOT);
                            if(tracked.kind.initMethods.contains(method)){
                                tracked.initialized = true;
                            }else if(tracked.kind.useMethods.contains(method)){
                                tracked.used = true;
                            }
                        }
                    }
                }
            }else if(after == '['){
                // 只读下标糖：map[k] / chain[i]
                Tracked tracked = declared.get(ident);
                if(tracked != null && tracked.kind.hasSubscript){
                    tracked.used = true;
                }
            }
        }
    }

    private static String extractFirstArg(String args){
        if(args == null || args.isEmpty()) return null;
        int len = args.length();
        int depth = 0;
        int end = len;
        for(int i = 0; i < len; i++){
            char ch = args.charAt(i);
            if(ch == '"'){
                i = skipString(args, i) - 1;
                continue;
            }
            if(ch == '(' || ch == '['){
                depth++;
            }else if(ch == ')' || ch == ']'){
                if(depth > 0) depth--;
            }else if(ch == ',' && depth == 0){
                end = i;
                break;
            }
        }
        return cleanName(args.substring(0, end));
    }

    private static String readFirstArgAtOpenParen(String text, int openParenIndex){
        int len = text.length();
        int start = skipSpaces(text, openParenIndex + 1);
        if(start >= len || text.charAt(start) == ')') return null;
        int depth = 0;
        int end = start;
        for(int i = start; i < len; i++){
            char ch = text.charAt(i);
            if(ch == '"'){
                i = skipString(text, i) - 1;
                continue;
            }
            if(ch == '(' || ch == '['){
                depth++;
            }else if(ch == ')' || ch == ']'){
                if(depth == 0){
                    end = i;
                    break;
                }
                depth--;
            }else if(ch == ',' && depth == 0){
                end = i;
                break;
            }
            end = i + 1;
        }
        return cleanName(text.substring(start, end));
    }

    private static int skipString(String text, int quoteIndex){
        int len = text.length();
        int i = quoteIndex + 1;
        while(i < len){
            char ch = text.charAt(i);
            if(ch == '\\' && i + 1 < len){
                i += 2;
                continue;
            }
            if(ch == '"') return i + 1;
            i++;
        }
        return len;
    }

    private static int skipSpaces(String text, int index){
        int len = text.length();
        int i = index;
        while(i < len && Character.isWhitespace(text.charAt(i))) i++;
        return i;
    }

    private static boolean isIdentStart(char ch){
        return Character.isLetter(ch) || ch == '_' || ch == '@';
    }

    private static boolean isIdentPart(char ch){
        return Character.isLetterOrDigit(ch) || ch == '_' ;
    }

    private static String cleanName(String raw){
        if(raw == null) return null;
        String trimmed = raw.trim();
        if(trimmed.isEmpty() || trimmed.equals("~")) return null;
        return trimmed;
    }

    private static Set<String> setOf(String... values){
        return Collections.unmodifiableSet(new HashSet<>(Arrays.asList(values)));
    }
}

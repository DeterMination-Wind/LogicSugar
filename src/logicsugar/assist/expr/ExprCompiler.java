package logicsugar.assist.expr;

import arc.Core;
import mindustry.logic.LAccess;
import mindustry.logic.SugarCompiler;

import logicsugar.assist.LiteralParse;
import logicsugar.assist.ts.TsCatalog;

import java.lang.reflect.Field;
import java.util.*;

/**
 * 表达式编译器：表达式字符串 ↔ op 语句链双向转换。
 *
 * 正向：x = cos(a) * 10 + x →
 *   op cos _0 a 0
 *   op mul _0 _0 10
 *   op add x _0 x
 *
 * 逆向：上述 op 链 → cos(a) * 10 + x
 *
 * 临时变量策略：统一使用 _0, _1, _2 ... 编号命名，通过栈式分配复用。
 * 每个临时变量写入一次、读取一次，形成线性链，以支持逆向重建。
 *
 * ------------------------------------------------------------
 * 致谢 / Acknowledgements
 * ------------------------------------------------------------
 * 反编译（op 链 → 表达式）思路参考了 mindcode 项目的 MlogDecompiler：
 *   - 项目地址: https://github.com/cardillan/mindcode
 *   - 参考文件: compiler/src/main/java/info/teksol/mc/mindcode/decompiler/MlogDecompiler.java
 *   - 参考内容: collapseExpressions() 用变量定义表跟踪临时变量，
 *     将后续引用替换为 OperationExpression 子树；与本项目 rebuild()
 *     + substituteTemp() 的递归替换思路一致。
 * 运算符分类（一元/函数型二元/符号二元）参考了 mindcode 的 Operation 枚举：
 *   - 参考文件: compiler/src/main/java/info/teksol/mc/mindcode/logic/arguments/Operation.java
 * 表达式优化规则（add x a 0 → a、mul x a 1 → a）参考了 mindcode 文档：
 *   - 参考文件: doc/syntax/optimizations/EXPRESSION-OPTIMIZATION.markdown
 */
public class ExprCompiler{

    // ===== 常量 =====
    public static final String TMP = "_";

    /** 一元运算符（Mindustry LogicOp.unary=true），op 格式：op <name> <dest> <a> 0 */
    // Java 8-compatible set: Set.of is a Java 9 API that is missing on Android < 11.
    static final Set<String> UNARY_OPS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
        "not", "abs", "sign", "log", "log10", "floor", "ceil", "round",
        "sqrt", "rand", "sin", "cos", "tan", "asin", "acos", "atan"
    )));

    /** 函数型二元运算符（LogicOp.func=true），表达式使用 func(a, b) 语法 */
    static final Set<String> FUNC_BINARY_OPS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
        "max", "min", "angle", "angleDiff", "len", "noise", "logn"
    )));

    /** 已知的函数名（一元 + 二元） */
    static final Set<String> KNOWN_FUNCS = new HashSet<>();
    static{
        KNOWN_FUNCS.addAll(UNARY_OPS);
        KNOWN_FUNCS.addAll(FUNC_BINARY_OPS);
    }

    /**
     * 可传感属性表（小写名 → LAccess 规范名）：`unit.Health` 的成员名在此查找，
     * 编译为 `sensor x unit @health`。直接引用 {@link LAccess#senseable} 枚举，
     * 跟随游戏版本自动同步；mod 无法扩展 LAccess（Java 枚举固定），无需手工维护。
     */
    static final Map<String, String> SENSOR_MEMBERS = new HashMap<>();
    static final Map<String, String> PRIVILEGED_SENSOR_MEMBERS = new HashMap<>();
    private static boolean privilegedSensors = true;
    static{
        for(LAccess access : LAccess.senseable){
            SENSOR_MEMBERS.put(access.name().toLowerCase(Locale.ROOT), access.name());
        }
        for(LAccess access : privilegedSenseable()){
            PRIVILEGED_SENSOR_MEMBERS.put(access.name().toLowerCase(Locale.ROOT), access.name());
        }
    }

    /**
     * v160 split the public sensor list into {@code senseable} and
     * {@code senseablePrivileged}.  The latter field does not exist in v159, so it must not be
     * linked from the mod bytecode: a mod built against v160 still has to load on the minimum
     * game version.  On old clients the ordinary list is already the complete list, which is the
     * correct fallback for their pre-privilege semantics.
     */
    private static LAccess[] privilegedSenseable(){
        try{
            Field field = LAccess.class.getDeclaredField("senseablePrivileged");
            field.setAccessible(true);
            Object value = field.get(null);
            if(value instanceof LAccess[] accesses) return accesses;
        }catch(ReflectiveOperationException | RuntimeException ignored){
            // v159 and other forks have no split list; use their complete senseable list.
        }
        return LAccess.senseable;
    }

    /** Installs the processor privilege context for one compile and returns the old value. */
    public static boolean enterPrivilegedSensors(boolean privileged){
        boolean previous = privilegedSensors;
        privilegedSensors = privileged;
        return previous;
    }

    public static void restorePrivilegedSensors(boolean previous){
        privilegedSensors = previous;
    }

    /** Read-only view of all built-in math function names (unary + binary). */
    public static Set<String> knownMathFunctions(){
        return Collections.unmodifiableSet(KNOWN_FUNCS);
    }

    /** Read-only view of canonical LAccess sensor member names for autocomplete. */
    public static Collection<String> sensorMemberNames(boolean privileged){
        Map<String, String> members = privileged ? PRIVILEGED_SENSOR_MEMBERS : SENSOR_MEMBERS;
        return Collections.unmodifiableCollection(members.values());
    }

    /** LAccess 忽略大小写，数据补丁内容按当前地图注册的逻辑名精确匹配。 */
    static String resolveMember(String prop){
        String name = prop.startsWith("@") ? prop.substring(1) : prop;
        if(TsCatalog.isDataPatchName(name)) return TsCatalog.isContentSensorOnly(name) ? name : null;
        Map<String, String> members = privilegedSensors ? PRIVILEGED_SENSOR_MEMBERS : SENSOR_MEMBERS;
        return members.get(name.toLowerCase(Locale.ROOT));
    }

    /** 去掉 type 的 @ 前缀，用于逆向重建时展示成员名（如 @maxHealth → maxHealth）。 */
    static String memberDisplay(String type){
        return type.startsWith("@") ? type.substring(1) : type;
    }

    // ===== 运算符优先级 =====
    static final int PREC_OR = 1, PREC_AND = 2, PREC_EQ = 3, PREC_REL = 4;
    static final int PREC_XOR = 5, PREC_BAND = 6, PREC_SHIFT = 7;
    static final int PREC_ADD = 8, PREC_MUL = 9, PREC_UNARY = 10, PREC_POW = 11;
    static final int PREC_ATOM = 12;

    /** op 名称 → 表达式符号 */
    static final Map<String, String> OP_TO_SYMBOL = new HashMap<>();
    /** op 名称 → 优先级 */
    static final Map<String, Integer> OP_PRECEDENCE = new HashMap<>();
    static{
        put2("or", "||", PREC_OR);
        // `||` lowers to logical-or (nonzero is true), not bitwise `or`. `lor` is not a
        // vanilla opcode; compile emits land/land/or and rebuild folds that shape back.
        put2("lor", "||", PREC_OR);
        put2("land", "&&", PREC_AND);
        put2("equal", "==", PREC_EQ);
        put2("notEqual", "!=", PREC_EQ);
        put2("strictEqual", "===", PREC_EQ);
        put2("lessThan", "<", PREC_REL);
        put2("greaterThan", ">", PREC_REL);
        put2("lessThanEq", "<=", PREC_REL);
        put2("greaterThanEq", ">=", PREC_REL);
        put2("xor", " xor ", PREC_XOR);
        put2("and", "&", PREC_BAND);
        put2("shl", "<<", PREC_SHIFT);
        put2("shr", ">>", PREC_SHIFT);
        put2("ushr", ">>>", PREC_SHIFT);
        put2("add", "+", PREC_ADD);
        put2("sub", "-", PREC_ADD);
        put2("mul", "*", PREC_MUL);
        put2("div", "/", PREC_MUL);
        put2("idiv", "//", PREC_MUL);
        put2("mod", "%", PREC_MUL);
        put2("emod", "%%", PREC_MUL);
        put2("pow", "^", PREC_POW);
    }
    static void put2(String op, String sym, int prec){
        OP_TO_SYMBOL.put(op, sym);
        OP_PRECEDENCE.put(op, prec);
    }

    // ===== AST 节点 =====
    abstract static class Node{}
    static class Num extends Node{ final double val; Num(double v){val=v;} }
    /** String literal substituted from a {@link ConstRegistry} declaration (already quoted). */
    static class Str extends Node{ final String text; Str(String t){text=t;} }
    static class Var extends Node{ final String name; Var(String n){name=n;} }
    static class Unary extends Node{ final String op; final Node operand; Unary(String o,Node n){op=o;operand=n;} }
    static class Binary extends Node{ final String op; final Node l,r; Binary(String o,Node a,Node b){op=o;l=a;r=b;} }
    /** Ternary conditional operator: {@code cond ? thenExpr : elseExpr} (right-associative). */
    static class Ternary extends Node{ final Node cond, thenExpr, elseExpr; Ternary(Node c, Node t, Node e){cond=c; thenExpr=t; elseExpr=e;} }
    /** 成员访问：unit.Health → sensor。base 可以是任意值表达式，prop 是属性名。 */
    static class Member extends Node{ final Node base; final String prop; Member(Node b,String p){base=b;prop=p;} }
    /** 数组下标：buf[i] → read。base 必须是已声明数组的名字（经注册表解析），index 是逻辑下标。
     *  矩阵下标 m[i][j] 解析为 Index(Index(Var m, i), j)，由 {@link #emitArrayAddress} 识别。 */
    static class Index extends Node{ final Node base; final Node index; Index(Node b,Node i){base=b;index=i;} }
    /** 方法糖：s.top() / l.get(i) / l.size() / b.test(i) / c.head() 等。base 是接收者表达式，
     *  name 是方法名，args 是括号里的实参；编译期由数据模块 provider 解析成对应 intrinsic。 */
    static class Method extends Node{ final Node base; final String name; final List<Node> args; Method(Node b,String n,List<Node> a){base=b;name=n;args=a;} }
    /** 单参数 len(buf)：已声明数组的长度，编译期折叠为 size 字面量。len(a,b) 仍是原版向量长度。 */
    static class ArrayLen extends Node{ final Node arg; ArrayLen(Node a){arg=a;} }
    /** 用户函数调用：foo(a, b)。名字不是数学函数时生成，校验推迟到调用方。 */
    static class Call extends Node{ final String name; final List<Node> args; Call(String n,List<Node> a){name=n;args=a;} }

    /** 表达式链中的一行：op / sensor / 函数调用。compile() 返回的链由 Line 组成。 */
    public abstract static class Line{
        /** 序列化为 mlog 文本（op/sensor 为标准指令；funccall 为 sugar 语句文本） */
        public abstract String toText();
        @Override public String toString(){ return toText(); }
    }

    /** 用户函数调用行：funccall <name> "<args>" <result>。args 是已编译的值名。 */
    public static class CallLine extends Line{
        public final String name;
        public final String args;
        public final String dest;
        public CallLine(String name, String args, String dest){
            this.name = name; this.args = args; this.dest = dest;
        }
        @Override public String toText(){
            String result = dest == null || dest.isEmpty() ? "~" : dest;
            return "funccall " + name + " \"" + args + "\" " + result;
        }
    }

    /** 表达式中的函数名校验回调：true 表示该名字是用户函数/库函数。null 表示不校验。 */
    public interface FunctionChecker{
        boolean isFunction(String name);
    }

    /** 链中一行调用的静态信息（analyze 阶段收集 expr 文本内的调用用） */
    public static class CallSite{
        public final String name;
        public final String args;
        /** true = 方法/下标糖解析出的 root intrinsic 调用点：按 intrinsic 处理，不受用户函数遮蔽。 */
        public final boolean intrinsic;
        CallSite(String name, String args){ this(name, args, false); }
        CallSite(String name, String args, boolean intrinsic){
            this.name = name; this.args = args; this.intrinsic = intrinsic;
        }
    }

    // ===== Line =====
    public static class OpLine extends Line{
        public final String op, dest, a, b;
        public OpLine(String op, String dest, String a, String b){
            this.op=op; this.dest=dest; this.a=a; this.b=b;
        }
        @Override public String toText(){
            return "op " + op + " " + dest + " " + a + " " + b;
        }
        public static OpLine fromText(String line){
            String[] parts = line.trim().split("\\s+");
            if(parts.length < 5 || !parts[0].equals("op")) return null;
            return new OpLine(parts[1], parts[2], parts[3], parts[4]);
        }
    }

    /**
     * sensor 指令行：sensor <to> <from> <type>。与 OpLine 同为 4 元组，
     * 映射为 op="sensor"、dest=to、a=from、b=type，下游 toText() 调用点零改动。
     */
    public static class SensorLine extends OpLine{
        public SensorLine(String dest, String from, String type){
            super("sensor", dest, from, type);
        }
        @Override public String toText(){
            return "sensor " + dest + " " + a + " " + b;
        }
    }

    /**
     * read 指令行：read <dest> <memory> <address>（数组下标读）。与 SensorLine 同理继承
     * OpLine（op="read"、dest=结果、a=内存块、b=地址），lineDest() 等下游零改动；
     * 4 参调用点（compile 收尾改名、emitCondition/Return、unfoldAll）按类分支处理。
     * 逆向（折叠）仅在注册表把 memory 解析到已声明数组时进行——用户手写的普通 read
     * 不会被误折，纯原版 mlog 不受影响。
     */
    public static class ReadLine extends OpLine{
        public ReadLine(String dest, String memory, String address){
            super("read", dest, memory, address);
        }
        @Override public String toText(){
            return "read " + dest + " " + a + " " + b;
        }
    }

    /**
     * {@code select result op comp0 comp1 a b}。span 寻址用它在多个内存块之间挑一个建筑。
     * 继承 {@link RawLine} 只是为了未知下游原样输出；发射点必须先按本类型改名，
     * 否则条件/返回表达式里的 {@code _0} 不会进对应命名空间。
     */
    public static class SelectLine extends RawLine{
        public final String result, op, comp0, comp1, a, b;

        public SelectLine(String result, String op, String comp0, String comp1, String a, String b){
            super(format(result, op, comp0, comp1, a, b));
            this.result = result;
            this.op = op;
            this.comp0 = comp0;
            this.comp1 = comp1;
            this.a = a;
            this.b = b;
        }

        public SelectLine rename(java.util.function.UnaryOperator<String> renamer){
            return new SelectLine(renamer.apply(result), op, renamer.apply(comp0), renamer.apply(comp1),
                renamer.apply(a), renamer.apply(b));
        }

        @Override public String toText(){
            return format(result, op, comp0, comp1, a, b);
        }

        private static String format(String result, String op, String comp0, String comp1, String a, String b){
            return "select " + result + " " + op + " " + comp0 + " " + comp1 + " " + a + " " + b;
        }
    }

    /** write 指令行：write <value> <memory> <address>（数组下标赋值）。没有 dest：
     *  作为赋值链的终结行，逆向走 {@link #rebuildAssignment}。 */
    public static class WriteLine extends Line{
        public final String value, memory, address;
        public WriteLine(String value, String memory, String address){
            this.value = value; this.memory = memory; this.address = address;
        }
        @Override public String toText(){
            return "write " + value + " " + memory + " " + address;
        }
    }

    /** 任意文本行：原样输出。用于表达式链里的非 op 指令（数组越界断言行等）。
     *  下游（ExprStatement.write、SugarFunctions 的 lower 路径）按类分支处理：
     *  toText() 即最终 mlog 文本，不参与临时变量改名之外的任何重写。 */
    public static class RawLine extends Line{
        public final String text;
        public RawLine(String text){
            this.text = text;
        }
        @Override public String toText(){
            return text;
        }
    }

    /**
     * 值拷贝：{@code set dest src}。继承 {@link RawLine}，所以所有按 RawLine 分支的下游
     * （条件 / 返回 / datacall 表达式链）无需改动即可原样输出；额外的 dest/src 字段让
     * {@code SugarFunctions.emitArg} 这类调用点可以省掉临时变量。
     *
     * <p>v5 API 起用它替代 {@code op add dest src 0}：后者经 {@code LVar.num()} 把对象
     * （单位/建筑/字符串）折成 1、把 NaN 标记（空对象）折成 0，函数 return、条件临时量与
     * 表达式卡都会因此丢掉值语义。旧存档里的 op 形式由
     * {@link mindustry.logic.SugarCompiler#stripMarkers} 之外的流归一化兼容。</p>
     */
    public static class CopyLine extends RawLine{
        public final String dest, src;
        public CopyLine(String dest, String src){
            super("set " + dest + " " + src);
            this.dest = dest;
            this.src = src;
        }
    }

    // KEEP(P4) — LogicSugar's own debug-build bounds line; not the MDT port, never delete.
    /** 数组/矩阵越界断言行（emit 调试构建专用）：线格式
     *  {@code assertBounds <type> <multiple> <min> <opMin> <value> <opMax> <max> "<message>"}，
     *  消息签名由 {@link mindustry.logic.SugarDebugLines#isGeneratedBoundsMessage} 定义。
     *
     *  <p>KEEP(P4) — 这是 LogicSugar 自己的调试构建发射器（表达式层在非常量下标读写前插入
     *  越界检查），不是 MDT 的移植，不要随 MDT 解耦删除：删掉它 {@code AssertEmit=emit} 就不再
     *  有数组/矩阵越界检查。断言行只存在于编译产物里（strip 构建与糖源码都不含它），
     *  MDT 安装与否都不影响这里。</p>
     *
     *  <p>结构化保存 value，条件/返回表达式 lowering 时按各自命名空间改名临时变量。</p> */
    public static class AssertBoundsLine extends RawLine{
        public final String type, multiple, min, opMin, value, opMax, max, message;

        public AssertBoundsLine(String type, String multiple, String min, String opMin,
                                String value, String opMax, String max, String message){
            super(buildText(type, multiple, min, opMin, value, opMax, max, message));
            this.type = type;
            this.multiple = multiple;
            this.min = min;
            this.opMin = opMin;
            this.value = value;
            this.opMax = opMax;
            this.max = max;
            this.message = message;
        }

        private static String buildText(String type, String multiple, String min, String opMin,
                                        String value, String opMax, String max, String message){
            return "assertBounds " + type + " " + multiple + " " + min + " " + opMin + " "
                + value + " " + opMax + " " + max + " " + message;
        }

        /** 断言操作数改名后的副本（条件/返回表达式的临时变量命名空间转换）。 */
        public AssertBoundsLine withValue(String newValue){
            return new AssertBoundsLine(type, multiple, min, opMin, newValue, opMax, max, message);
        }
    }

    // ===== 异常 =====
    public static class ParseException extends RuntimeException{
        public ParseException(String msg){ super(msg); }
    }

    // ===== Tokenizer =====
    enum TokType{ NUM, IDENT, OP, LPAREN, RPAREN, COMMA, EOF }
    static class Token{
        final TokType type;
        final String text;
        /** token 在原始字符串中的起始与结束位置（用于高亮保留原始空白与反引号变量） */
        final int start;
        final int end;
        Token(TokType t, String s, int start){ this(t, s, start, start + s.length()); }
        Token(TokType t, String s, int start, int end){ this.type = t; this.text = s; this.start = start; this.end = end; }
    }

    static final String[] MULTI_OPS = {"===", ">>>", "<=", ">=", "==", "!=", "<<", ">>", "%%", "//", "&&", "||"};
    /** "." 是成员访问符（a.b）；小数点在前面的数字分支处理（.5、1.5），互不冲突。
     *  "[" "]" 是数组下标符（buf[i]），解析进 Index 节点后按注册表编译为 read/write。 */
    static final String[] SINGLE_OPS = {"+", "-", "*", "/", "%", "^", "<", ">", "&", "|", "~", "!", "?", ":", "(", ")", ",", ".", "[", "]"};

    /** 分词、函数局部变量改名与编辑器重命名共用此边界。裸 dp-x 仍是减法。 */
    public static int dataPatchOperandEnd(String expr, int start){
        if(expr.charAt(start) != '@'){
            if(!Character.isLetter(expr.charAt(start))) return start;
            int prev = start - 1;
            while(prev >= 0 && Character.isWhitespace(expr.charAt(prev))) prev--;
            if(prev < 0 || expr.charAt(prev) != '.') return start;
        }
        return TsCatalog.dataPatchEnd(expr, start);
    }

    static List<Token> tokenize(String expr){
        List<Token> tokens = new ArrayList<>();
        int i = 0, len = expr.length();
        while(i < len){
            char c = expr.charAt(i);
            if(Character.isWhitespace(c)){ i++; continue; }
            if(Character.isDigit(c) || (c == '.' && i+1 < len && Character.isDigit(expr.charAt(i+1)))){
                int start = i;
                while(i < len && (Character.isDigit(expr.charAt(i)) || expr.charAt(i) == '.')) i++;
                tokens.add(new Token(TokType.NUM, expr.substring(start, i), start));
                continue;
            }
            if(c == '`'){
                int start = i;
                int close = expr.indexOf('`', start + 1);
                if(close <= start + 1){
                    throw new ParseException(msg("la.err.unrecognized_char", c, start));
                }
                String ident = expr.substring(start + 1, close);
                char first = ident.charAt(0);
                if(!(Character.isLetter(first) || first == '_')){
                    throw new ParseException(msg("la.err.unrecognized_char", c, start));
                }
                for(int k = 1; k < ident.length(); k++){
                    char ch = ident.charAt(k);
                    if(!(Character.isLetterOrDigit(ch) || ch == '_' || ch == '-')){
                        throw new ParseException(msg("la.err.unrecognized_char", ch, start + 1 + k));
                    }
                }
                tokens.add(new Token(TokType.IDENT, ident, start, close + 1));
                i = close + 1;
                continue;
            }
            if(Character.isLetter(c) || c == '_' || c == '@'){
                int start = i;
                i = dataPatchOperandEnd(expr, start);
                if(i == start){
                    if(c == '@') i++;
                    while(i < len && (Character.isLetterOrDigit(expr.charAt(i)) || expr.charAt(i) == '_')) i++;
                    if(c == '@' && !isNonHyphenBuiltinAt(expr.substring(start, i))){
                        while(i < len && expr.charAt(i) == '-' && i + 1 < len && isAsciiLetter(expr.charAt(i + 1))){
                            i++;
                            while(i < len && (Character.isLetterOrDigit(expr.charAt(i)) || expr.charAt(i) == '_')) i++;
                        }
                    }
                }
                tokens.add(new Token(TokType.IDENT, expr.substring(start, i), start));
                continue;
            }
            if(c == '('){ tokens.add(new Token(TokType.LPAREN, "(", i)); i++; continue; }
            if(c == ')'){ tokens.add(new Token(TokType.RPAREN, ")", i)); i++; continue; }
            if(c == ','){ tokens.add(new Token(TokType.COMMA, ",", i)); i++; continue; }
            boolean matched = false;
            for(String op : MULTI_OPS){
                if(i + op.length() <= len && expr.substring(i, i + op.length()).equals(op)){
                    tokens.add(new Token(TokType.OP, op, i));
                    i += op.length();
                    matched = true;
                    break;
                }
            }
            if(matched) continue;
            for(String op : SINGLE_OPS){
                if(c == op.charAt(0)){
                    tokens.add(new Token(TokType.OP, String.valueOf(c), i));
                    i++;
                    matched = true;
                    break;
                }
            }
            if(matched) continue;
            throw new ParseException(msg("la.err.unrecognized_char", c, i));
        }
        tokens.add(new Token(TokType.EOF, "", i));
        return tokens;
    }

    // ===== Parser（递归下降 + 优先级） =====
    static class Parser{
        final List<Token> tokens;
        final FunctionChecker checker;
        boolean forceRootCall;
        /** 代码视图格式化：常量保留原标识符（{@code @__...} / const 名），不替换成字面量。 */
        final boolean preserveConstants;
        int pos = 0;

        Parser(List<Token> tokens, FunctionChecker checker){
            this(tokens, checker, false, false);
        }

        Parser(List<Token> tokens, FunctionChecker checker, boolean forceRootCall){
            this(tokens, checker, forceRootCall, false);
        }

        Parser(List<Token> tokens, FunctionChecker checker, boolean forceRootCall, boolean preserveConstants){
            this.tokens = tokens;
            this.checker = checker;
            this.forceRootCall = forceRootCall;
            this.preserveConstants = preserveConstants;
        }

        Token peek(){ return tokens.get(pos); }
        Token next(){ return tokens.get(pos++); }
        boolean isOp(String text){ return peek().type == TokType.OP && peek().text.equals(text); }
        boolean isIdent(String text){ return peek().type == TokType.IDENT && peek().text.equalsIgnoreCase(text); }

        Node parse(){
            Node node = parseExpr();
            if(peek().type != TokType.EOF)
                throw new ParseException(msg("la.err.unexpected_token", peek().text));
            return node;
        }

        Node parseExpr(){ return parseTernary(); }

        /** Ternary conditional {@code cond ? thenExpr : elseExpr} (right-associative). */
        Node parseTernary(){
            Node cond = parseOr();
            if(isOp("?")){
                next();
                Node thenExpr = parseTernary();
                if(!isOp(":"))
                    throw new ParseException(msg("la.err.expected_colon"));
                next();
                Node elseExpr = parseTernary();
                return new Ternary(cond, thenExpr, elseExpr);
            }
            return cond;
        }

        Node parseOr(){
            Node left = parseAnd();
            while(isOp("||")){ next(); left = new Binary("lor", left, parseAnd()); }
            return left;
        }

        Node parseAnd(){
            Node left = parseEq();
            while(isOp("&&")){ next(); left = new Binary("land", left, parseEq()); }
            return left;
        }

        Node parseEq(){
            Node left = parseRel();
            while(isOp("==") || isOp("!=") || isOp("===")){
                String sym = next().text;
                String op = sym.equals("==") ? "equal" : sym.equals("!=") ? "notEqual" : "strictEqual";
                left = new Binary(op, left, parseRel());
            }
            return left;
        }

        Node parseRel(){
            Node left = parseXor();
            while(isOp("<") || isOp(">") || isOp("<=") || isOp(">=")){
                String sym = next().text;
                String op = sym.equals("<") ? "lessThan" : sym.equals(">") ? "greaterThan"
                    : sym.equals("<=") ? "lessThanEq" : "greaterThanEq";
                left = new Binary(op, left, parseXor());
            }
            return left;
        }

        Node parseXor(){
            Node left = parseBand();
            while(isIdent("xor")){ next(); left = new Binary("xor", left, parseBand()); }
            return left;
        }

        Node parseBand(){
            Node left = parseShift();
            while(isOp("&")){ next(); left = new Binary("and", left, parseShift()); }
            return left;
        }

        Node parseShift(){
            Node left = parseAdd();
            while(isOp("<<") || isOp(">>") || isOp(">>>")){
                String sym = next().text;
                String op = sym.equals("<<") ? "shl" : sym.equals(">>") ? "shr" : "ushr";
                left = new Binary(op, left, parseAdd());
            }
            return left;
        }

        Node parseAdd(){
            Node left = parseMul();
            while(isOp("+") || isOp("-")){
                String sym = next().text;
                left = new Binary(sym.equals("+") ? "add" : "sub", left, parseMul());
            }
            return left;
        }

        Node parseMul(){
            Node left = parseUnary();
            while(isOp("*") || isOp("/") || isOp("//") || isOp("%") || isOp("%%")){
                String sym = next().text;
                String op;
                switch(sym){
                    case "*": op = "mul"; break;
                    case "/": op = "div"; break;
                    case "//": op = "idiv"; break;
                    case "%": op = "mod"; break;
                    default: op = "emod"; break;
                }
                left = new Binary(op, left, parseUnary());
            }
            return left;
        }

        Node parseUnary(){
            if(isOp("-")){ next(); return new Unary("neg", parseUnary()); }
            if(isOp("!")){ next(); return new Unary("lnot", parseUnary()); }
            if(isOp("~")){ next(); return new Unary("not", parseUnary()); }
            return parsePow();
        }

        /** ^ 右结合 */
        Node parsePow(){
            Node base = parseAtom();
            if(isOp("^")){
                next();
                return new Binary("pow", base, parseUnary());
            }
            return base;
        }

        Node parseAtom(){
            Token tok = peek();
            Node base;
            if(tok.type == TokType.NUM){
                next();
                base = new Num(Double.parseDouble(tok.text));
            }else if(tok.type == TokType.LPAREN){
                next();
                base = parseExpr();
                if(peek().type != TokType.RPAREN)
                    throw new ParseException(msg("la.err.expected_rparen"));
                next();
            }else if(tok.type == TokType.IDENT){
                next();
                String name = tok.text;
                if(peek().type == TokType.LPAREN){
                    boolean forcedRootCall = forceRootCall;
                    forceRootCall = false;
                    List<Node> args = parseArgs();
                    String funcName = resolveFuncName(name);
                    if(forcedRootCall){
                        base = new Call(name, args);
                    }else if(funcName != null){
                        // 数学函数优先：用户函数重名被遮蔽（与既有一致）
                        if(UNARY_OPS.contains(funcName)){
                            if(args.size() != 1) throw new ParseException(msg("la.err.requires_1_arg", funcName));
                            base = new Unary(funcName, args.get(0));
                        }else if("len".equals(funcName) && args.size() == 1){
                            // F1: len(buf) —— 已声明数组的长度（编译期常量 size）；
                            // len(a, b) 两参仍是原版向量长度内置函数（走下面的 Binary 分支）
                            base = new ArrayLen(args.get(0));
                        }else if(ExprIntrinsics.isIntrinsicName(funcName, args.size())){
                            // F2: 1 参 min/max 是数组批量运算（按实参个数分派）；2 参仍是原版内置
                            base = new Call(funcName, args);
                        }else{
                            if(args.size() != 2) throw new ParseException(msg("la.err.requires_2_args", funcName));
                            base = new Binary(funcName, args.get(0), args.get(1));
                        }
                    }else{
                        // F2: intrinsic 名字（sum/avg/count/...，大小写不敏感；用户函数优先）
                        String intrinsic = ExprIntrinsics.canonicalName(name, args.size());
                        if(intrinsic != null){
                            base = new Call(intrinsic, args);
                        }else if(SugarConstants.isReserved(name)){
                            // Constants are values, not functions; do not let an @__ name fall
                            // through to a user-function call and end up as a raw token later.
                            throw new ParseException(SugarConstants.unknown(name));
                        }else if(checker != null && !checker.isFunction(name)){
                            // 编辑期校验：名字不是已知用户函数/库函数
                            throw new ParseException(msg("la.err.unknown_func", name));
                        }else{
                            // 用户函数调用（无 checker 的编译路径不做校验，由 analyze/lower 负责）
                            base = new Call(name, args);
                        }
                    }
                }else if(preserveConstants){
                    // Code View formatting: keep @__ constants and declared const names verbatim.
                    base = new Var(name);
                }else{
                    // Reserved compile-time constants: substitute before the literal leaves the
                    // expression compiler. A name in the @__ namespace that is not registered is
                    // a hard error here, not a silently-null mlog variable.
                    Double constant = SugarConstants.value(name);
                    if(constant != null){
                        base = new Num(constant);
                    }else if(SugarConstants.isReserved(name)){
                        throw new ParseException(SugarConstants.unknown(name));
                    }else{
                        ConstRegistry consts = ConstRegistry.active();
                        ConstRegistry.ConstInfo cinfo = consts == null ? null : consts.get(name);
                        if(cinfo != null){
                            base = cinfo.numericValue != null ? new Num(cinfo.numericValue) : new Str(cinfo.rawValue);
                        }else{
                            base = new Var(name);
                        }
                    }
                }
            }else{
                throw new ParseException(msg("la.err.unexpected_token", tok.text));
            }

            // 后置成员访问、方法糖与数组下标：unit.Health、unit.type.id、cos(a).Health、buf[i]、a.b[0]、
            // s.top()、l.get(i)、l.size()
            while(isOp(".") || isOp("[")){
                if(isOp(".")){
                    next();
                    if(peek().type != TokType.IDENT)
                        throw new ParseException(msg("la.err.expected_member"));
                    String prop = next().text;
                    base = peek().type == TokType.LPAREN ? new Method(base, prop, parseArgs()) : new Member(base, prop);
                }else{
                    next();
                    Node subscript = parseExpr();
                    if(!isOp("]"))
                        throw new ParseException(msg("la.err.expected_rbracket"));
                    next();
                    base = new Index(base, subscript);
                }
            }
            return base;
        }

        /** 解析 '(' 起头的实参列表（已消费结尾的 ')'）。 */
        List<Node> parseArgs(){
            next(); // consume '('
            List<Node> args = new ArrayList<>();
            if(peek().type != TokType.RPAREN){
                args.add(parseExpr());
                while(peek().type == TokType.COMMA){
                    next();
                    args.add(parseExpr());
                }
            }
            if(peek().type != TokType.RPAREN)
                throw new ParseException(msg("la.err.expected_rparen_func"));
            next();
            return args;
        }

        static String resolveFuncName(String name){
            String lower = name.toLowerCase();
            for(String op : UNARY_OPS) if(op.toLowerCase().equals(lower)) return op;
            for(String op : FUNC_BINARY_OPS) if(op.toLowerCase().equals(lower)) return op;
            return null;
        }
    }

    // ===== 临时变量分配器 =====
    static class TempStack{
        int counter = 0;

        /** 分配临时变量，优先复用 operand 中的临时变量 */
        String alloc(String... operands){
            for(String op : operands){
                if(isTemp(op)) return op;
            }
            return TMP + counter++;
        }

        /** 分配全新临时变量（不复用操作数）：sensor 的 dest 必须新分配，避免
         *  出现 `sensor _0 _0 @x` 这类依赖指令内先读后写时序的写法 */
        String fresh(){
            return TMP + counter++;
        }
    }

    // ===== 正向编译：表达式 → op 链 =====

    /**
     * F2: intrinsic provider 的编译上下文。Node/Line 是包私有类型，所以 Ctx 实现必须留在
     * 本包；provider 通过它追加指令行、编译子表达式、分配临时变量并抛统一格式的编译错误。
     */
    static final class IntrinsicCtx implements ExprIntrinsics.Ctx{
        private final List<Line> ops;
        private final TempStack temps;

        IntrinsicCtx(List<Line> ops, TempStack temps){
            this.ops = ops;
            this.temps = temps;
        }

        @Override
        public List<Line> ops(){
            return ops;
        }

        @Override
        public String compile(Node node){
            return compileNode(node, ops, temps);
        }

        @Override
        public String temp(String... operands){
            return temps.alloc(operands);
        }

        @Override
        public boolean isDeclaredName(String name){
            ArrayRegistry registry = ArrayRegistry.active();
            return registry != null && (registry.get(name) != null || registry.getMatrix(name) != null);
        }

        @Override
        public RuntimeException error(String message){
            return new ParseException(message);
        }
    }

    /** 越界断言发射开关（emit 调试构建）。编译路径显式传入，编辑器/预览路径恒为 false：
     *  emit 构建的编译产物在非常量下标读写前带 {@link AssertBoundsLine}，而糖源码、画布展开
     *  和文本展开都不含它（{@code ExprHook} 只对既有文本做透传/透明处理）。 */
    private static boolean boundsAsserts;

    /**
     * 编译表达式为语句链（op / sensor / 函数调用）。
     * @param dest 目标变量名
     * @param expr 表达式字符串（如 "cos(a) * 10 + x"）
     * @return 语句列表，最后一条的 dest 为目标变量
     */
    public static List<Line> compile(String dest, String expr){
        return compile(dest, expr, null);
    }

    /**
     * 编译表达式为语句链，带函数名校验回调（编辑期用：未知函数立即报错标红）。
     * checker 为 null 时不做校验——编译路径（lower 阶段）由 analyze/resolveCall 负责。
     */
    public static List<Line> compile(String dest, String expr, FunctionChecker checker){
        return compile(dest, expr, checker, false);
    }

    /**
     * 编译表达式为语句链，并可选地在非常量下标的 read/write 之前发射数组/矩阵越界断言
     * （{@link AssertBoundsLine}，仅 {@code SugarCompiler.AssertEmit.emit} 调试构建；
     * strip 模式与编辑器路径恒为 false）。编译上下文是静态的（同
     * {@link ArrayRegistry#enter} 的模式），enter/restore 保证嵌套调用后恢复。
     */
    public static List<Line> compile(String dest, String expr, FunctionChecker checker, boolean emitBoundsAsserts){
        boolean previous = boundsAsserts;
        boundsAsserts = emitBoundsAsserts;
        try{
            return compileInternal(dest, expr, checker);
        }finally{
            boundsAsserts = previous;
        }
    }

    /**
     * Compiles a persistent data-card operation as a forced root intrinsic. The operation
     * itself cannot be shadowed by a user function; expressions nested in its arguments are
     * still compiled by the ordinary provider path and therefore retain shadowing semantics.
     */
    public static List<Line> compileForcedIntrinsic(String dest, String operation, String arguments,
                                                    boolean emitBoundsAsserts){
        if(operation == null || operation.trim().isEmpty())
            throw new ParseException(msg("la.err.unknown_func", "<empty>"));
        boolean previous = boundsAsserts;
        boundsAsserts = emitBoundsAsserts;
        try{
            String source = operation + "(" + (arguments == null ? "" : arguments) + ")";
            Parser parser = new Parser(tokenize(source), null, true);
            Node ast = parser.parse();
            if(!(ast instanceof Call call))
                throw new ParseException(msg("la.err.unknown_func", operation));
            List<Line> ops = new ArrayList<>();
            List<Line> expanded = ExprIntrinsics.tryExpandRootCall(call.name, call.args,
                new IntrinsicCtx(ops, new TempStack()));
            if(expanded == null || expanded.isEmpty())
                throw new ParseException(msg("la.err.unknown_func", operation));
            ops.addAll(expanded);
            String result = lineDest(expanded.get(expanded.size() - 1));
            if(result == null)
                throw new ParseException("intrinsic '" + operation + "' did not produce a result operand");
            // Void data cards still use the expression expansion machinery, but discard
            // the intrinsic's legacy sentinel instead of inventing a result assignment.
            if(dest == null || dest.trim().isEmpty()) return ops;
            return finishResult(dest, ops, result);
        }finally{
            boundsAsserts = previous;
        }
    }

    private static List<Line> compileInternal(String dest, String expr, FunctionChecker checker){
        List<Token> tokens = tokenize(expr);
        Parser parser = new Parser(tokens, checker);
        Node ast = parser.parse();

        // 下标赋值：dest 文本形如 arr[<下标表达式>] 时走写路径（write 指令）。仅当 dest
        // 含 '[' 才尝试解析——普通变量名（含命名空间里的怪名字）保持既有语义不变。
        if(dest != null && dest.indexOf('[') >= 0){
            Node target;
            try{
                target = new Parser(tokenize(dest), checker).parse();
            }catch(ParseException e){
                throw e;
            }catch(Exception e){
                throw new ParseException(msg("la.err.assign_target", dest));
            }
            if(!(target instanceof Index))
                throw new ParseException(msg("la.err.assign_target", dest));
            return compileAssignment((Index)target, ast);
        }

        // F2: 成员赋值目标（p.f1 = value）——intrinsic provider 命中时走写路径。
        // 只在 dest 含 '.' 时尝试；解析失败或没有 provider 处理时保持既有"当普通变量名"语义。
        if(dest != null && dest.indexOf('.') >= 0){
            Node target = parseAssignTarget(dest, checker);
            if(target instanceof Member member){
                List<Line> memberOps = new ArrayList<>();
                List<Line> written = ExprIntrinsics.tryWriteMember(member.base, member.prop, ast,
                    new IntrinsicCtx(memberOps, new TempStack()));
                if(written != null){
                    memberOps.addAll(written);
                    return memberOps;
                }
            }
        }

        List<Line> ops = new ArrayList<>();
        TempStack temps = new TempStack();
        boolean previousCounterFold = foldCounterConstants;
        // 目标就是 @counter 时打开常量折叠：`@counter = 5*2` 必须编译成一条 `set @counter 10`，
        // 否则产物是 `op mul _0 5 2` + `set @counter _0`，跳转目标被藏进一个临时变量（2026-09 报告）。
        // 范围刻意收窄到这一个目标：其他表达式卡的产物保持原样，不动任何既有存档的载体校验。
        foldCounterConstants = isCounterName(dest);
        try{
            Node optimized = optimizeNode(ast, true);
            String result = compileNode(optimized, ops, temps);
            return finishResult(dest, ops, result);
        }finally{
            foldCounterConstants = previousCounterFold;
        }
    }

    /** 本编译上下文中是否折叠纯常量算术（只有 {@code @counter} 目标会打开）。 */
    private static boolean foldCounterConstants;

    /** 目标是否是处理器计数器；mlog 变量名大小写不敏感，这里同样忽略大小写。 */
    private static boolean isCounterName(String dest){
        return dest != null && dest.equalsIgnoreCase("@counter");
    }

    /**
     * 二元运算的纯常量折叠：两侧都是数字字面量且运算符是纯标量运算时，直接算出结果。
     *
     * <p>只在 {@link #foldCounterConstants} 打开时被调用。算不出有限值（NaN/Infinity）就返回
     * null，交给原来的运行时计算 —— 与 {@code SugarFunctions.finiteNumber} 同一口径。</p>
     *
     * <p><b>不调用 {@code LogicOp} 的 lambda：</b>它的字段类型是包私有的嵌套接口，模组类加载器
     * 调用会抛 {@code IllegalAccessError}（见 {@code SugarFunctions.constantOperation} 的注释）。
     * 这里与那里是同一套运算，改动时两处要一起改；整数除法的向下取整、{@code emod} 的负数语义
     * 都必须与原版 {@code LExecutor} 一致，不要另行"优化"。</p>
     */
    private static String foldBinaryConstant(String op, String left, String right){
        Double a = finiteNumber(left);
        Double b = finiteNumber(right);
        if(a == null || b == null || op == null || op.isEmpty()) return null;
        Double result = binaryConstant(op, a, b);
        if(result == null || !Double.isFinite(result)) return null;
        return formatNum(result);
    }

    /** 纯标量二元运算的常量求值；未知或不支持的运算符返回 null。 */
    private static Double binaryConstant(String op, double a, double b){
        switch(op){
            case "add": return a + b;
            case "sub": return a - b;
            case "mul": return a * b;
            case "div": return a / b;
            case "idiv": return Math.floor(a / b);
            case "mod": return a % b;
            case "emod": return ((a % b) + b) % b;
            case "pow": return Math.pow(a, b);
            case "max": return Math.max(a, b);
            case "min": return Math.min(a, b);
            case "logn": return Math.log(a) / Math.log(b);
            // Dual of LogicOp.land: only an exact 0 is false. -0 matches 0; NaN is not folded.
            case "lor": return (a != 0d || b != 0d) ? 1d : 0d;
            case "land": return (a != 0d && b != 0d) ? 1d : 0d;
            case "equal": return Math.abs(a - b) < 0.000001d ? 1d : 0d;
            case "notEqual": return Math.abs(a - b) >= 0.000001d ? 1d : 0d;
            case "lessThan": return a < b ? 1d : 0d;
            case "lessThanEq": return a <= b ? 1d : 0d;
            case "greaterThan": return a > b ? 1d : 0d;
            case "greaterThanEq": return a >= b ? 1d : 0d;
            case "and": return (double)((long)a & (long)b);
            case "or": return (double)((long)a | (long)b);
            case "xor": return (double)((long)a ^ (long)b);
            case "shl": return (double)((long)a << (long)b);
            case "shr": return (double)((long)a >> (long)b);
            case "ushr": return (double)((long)a >>> (long)b);
            default: return null;
        }
    }

    /** Safe deterministic unary constant folding (excludes {@code rand} and trig/log/sqrt). */
    private static Double unaryConstant(String op, double v){
        switch(op){
            case "neg": return v == 0.0 ? 0.0 : -v;
            case "lnot": return v == 0.0 ? 1.0 : 0.0;
            case "not": return (double)(~(long)v);
            case "abs": return Math.abs(v);
            case "sign": return Math.signum(v);
            case "floor": return Math.floor(v);
            case "ceil": return Math.ceil(v);
            case "round": return (double)Math.round(v);
            default: return null;
        }
    }

    private static boolean isSimpleLiteralLeaf(Node node){
        return node instanceof Num || node instanceof ArrayLen;
    }

    private static boolean isZeroNum(Node node){
        return node instanceof Num num && num.val == 0.0;
    }

    private static boolean isOneNum(Node node){
        return node instanceof Num num && num.val == 1.0;
    }

    /**
     * Compile-time constant folding and safe algebraic simplification on the AST.
     *
     * <p>Preserves a bare single-operation literal binary at the root of non-{@code @counter}
     * expressions (e.g. {@code result = 5*2}, {@code len(buf) + 1}, {@code @__UNKNOWN__ + 1})
     * so existing saved programs and compatibility tests keep their 1-instruction {@code op}
     * unchanged. Multi-op constant expressions (e.g. {@code 2 + 3 * 4} -&gt; {@code 14}),
     * nested constant subtrees, safe unary constants, and algebraic identities
     * ({@code x + 0}, {@code 0 + x}, {@code x - 0}, {@code x * 1}, {@code 1 * x}, {@code x / 1})
     * are folded/simplified cleanly.</p>
     */
    private static Node optimizeNode(Node node, boolean isRoot){
        if(node instanceof Num || node instanceof Str || node instanceof Var || node instanceof ArrayLen){
            return node;
        }
        if(node instanceof Unary u){
            Node operand = optimizeNode(u.operand, false);
            if(operand instanceof Num num && !"rand".equals(u.op)){
                Double folded = unaryConstant(u.op, num.val);
                if(folded != null && Double.isFinite(folded)){
                    return new Num(folded);
                }
            }
            return operand == u.operand ? u : new Unary(u.op, operand);
        }
        if(node instanceof Binary b){
            // Preserve bare 1-op literal binaries at the root for non-@counter targets
            if(isRoot && !foldCounterConstants && isSimpleLiteralLeaf(b.l) && isSimpleLiteralLeaf(b.r)){
                return b;
            }
            Node left = optimizeNode(b.l, false);
            Node right = optimizeNode(b.r, false);
            // Constant folding on pure numeric literals (avoiding div/idiv/mod/emod by 0)
            if(left instanceof Num ln && right instanceof Num rn){
                boolean divOrMod = "div".equals(b.op) || "idiv".equals(b.op)
                    || "mod".equals(b.op) || "emod".equals(b.op);
                if(!divOrMod || rn.val != 0.0){
                    Double folded = binaryConstant(b.op, ln.val, rn.val);
                    if(folded != null && Double.isFinite(folded)){
                        return new Num(folded);
                    }
                }
            }
            // Safe algebraic identities
            if("add".equals(b.op)){
                if(isZeroNum(right)) return left;
                if(isZeroNum(left)) return right;
            }else if("sub".equals(b.op)){
                if(isZeroNum(right)) return left;
            }else if("mul".equals(b.op)){
                if(isOneNum(right)) return left;
                if(isOneNum(left)) return right;
            }else if("div".equals(b.op)){
                if(isOneNum(right)) return left;
            }
            return (left == b.l && right == b.r) ? b : new Binary(b.op, left, right);
        }
        if(node instanceof Ternary t){
            Node cond = optimizeNode(t.cond, false);
            Node thenExpr = optimizeNode(t.thenExpr, false);
            Node elseExpr = optimizeNode(t.elseExpr, false);
            return (cond == t.cond && thenExpr == t.thenExpr && elseExpr == t.elseExpr)
                ? t : new Ternary(cond, thenExpr, elseExpr);
        }
        if(node instanceof Index ix){
            Node base = optimizeNode(ix.base, false);
            Node idx = optimizeNode(ix.index, false);
            return (base == ix.base && idx == ix.index) ? ix : new Index(base, idx);
        }
        if(node instanceof Member m){
            Node base = optimizeNode(m.base, false);
            return base == m.base ? m : new Member(base, m.prop);
        }
        if(node instanceof Method m){
            Node base = optimizeNode(m.base, false);
            List<Node> args = new ArrayList<>(m.args.size());
            boolean changed = base != m.base;
            for(Node arg : m.args){
                Node opt = optimizeNode(arg, false);
                if(opt != arg) changed = true;
                args.add(opt);
            }
            return changed ? new Method(base, m.name, args) : m;
        }
        if(node instanceof Call c){
            List<Node> args = new ArrayList<>(c.args.size());
            boolean changed = false;
            for(Node arg : c.args){
                Node opt = optimizeNode(arg, false);
                if(opt != arg) changed = true;
                args.add(opt);
            }
            return changed ? new Call(c.name, args) : c;
        }
        return node;
    }

    private static Double finiteNumber(String text){
        if(text == null || text.isEmpty()) return null;
        try{
            double value = Double.parseDouble(text);
            return Double.isFinite(value) ? value : null;
        }catch(NumberFormatException e){
            return null;
        }
    }

    private static List<Line> finishResult(String dest, List<Line> ops, String result){
        if(isTemp(result)){
            if(ops.isEmpty()){
                // dest 本身就是 temp 且结果是简单值（如 compile("_0", "_0")：
                // funccall 实参传递已编译的临时变量）：无法改名，按简单值处理
                ops.add(new OpLine("add", dest, result, "0"));
            }else{
                // 优化：将最后一条指令的 dest 改为目标变量
                Line last = ops.get(ops.size() - 1);
                if(last instanceof SensorLine){
                    SensorLine sl = (SensorLine)last;
                    ops.set(ops.size() - 1, new SensorLine(dest, sl.a, sl.b));
                }else if(last instanceof ReadLine read){
                    ops.set(ops.size() - 1, new ReadLine(dest, read.a, read.b));
                }else if(last instanceof OpLine opLine){
                    ops.set(ops.size() - 1, new OpLine(opLine.op, dest, opLine.a, opLine.b));
                }else if(last instanceof CopyLine copyLine){
                    ops.set(ops.size() - 1, new CopyLine(dest, copyLine.src));
                }else if(last instanceof CallLine callLine){
                    ops.set(ops.size() - 1, new CallLine(callLine.name, callLine.args, dest));
                }else if(last instanceof SelectLine sel){
                    ops.set(ops.size() - 1, new SelectLine(dest, sel.op, sel.comp0, sel.comp1, sel.a, sel.b));
                }else{
                    throw new ParseException(msg("la.err.unknown_node"));
                }
            }
        }else{
            // 结果是简单值（普通变量 / 字面量 / 链接名）：必须用 set 原样复制。
            // `op add dest src 0` 会经 LVar.num() 把对象折成 1、把 NaN 标记（空对象）折成 0，
            // 所以函数 return、条件临时量和表达式卡都会丢掉单位/字符串/空值语义。
            // SugarCompiler.executableStream 会把旧存档里的 op add 形式归一化，兼容 v1。
            ops.add(new CopyLine(dest, result));
        }
        return ops;
    }

    /** 下标赋值写路径：先编译 value 表达式，再编译下标并计算地址（base + idx），
     *  产出 write <value> <memory> <address>。 */
    private static List<Line> compileAssignment(Index target, Node valueAst){
        // 数据结构下标写糖：已声明数组优先；非数组且已注册写 intrinsic 时直接分派到对应 setter。
        if(!isDeclaredArrayBase(target.base) && target.base instanceof Var baseVar){
            String writeIntrinsic = ExprIntrinsics.resolveIndexWrite(baseVar.name);
            if(writeIntrinsic != null){
                List<Line> ops = new ArrayList<>();
                TempStack temps = new TempStack();
                Node optVal = optimizeNode(valueAst, false);
                String effectiveIntrinsic = writeIntrinsic;
                List<Node> args;
                if("bitset_set".equals(writeIntrinsic)){
                    if(optVal instanceof Num n && n.val == 1.0){
                        effectiveIntrinsic = "bitset_set";
                        args = Arrays.asList(baseVar, target.index);
                    }else if(optVal instanceof Num n && n.val == 0.0){
                        effectiveIntrinsic = "bitset_reset";
                        args = Arrays.asList(baseVar, target.index);
                    }else{
                        throw new ParseException(msg("la.err.index_assign_unsupported", nodeToString(target.base)));
                    }
                }else{
                    args = Arrays.asList(baseVar, target.index, optVal);
                }
                List<Line> expanded = ExprIntrinsics.tryExpandRootCall(effectiveIntrinsic, args, new IntrinsicCtx(ops, temps));
                if(expanded != null && !expanded.isEmpty()){
                    ops.addAll(expanded);
                    return ops;
                }
            }
            if(ExprIntrinsics.isIndexSugarBase(target.base)){
                throw new ParseException(msg("la.err.index_assign_unsupported", nodeToString(target.base)));
            }
        }else if(!isDeclaredArrayBase(target.base) && ExprIntrinsics.isIndexSugarBase(target.base)){
            throw new ParseException(msg("la.err.index_assign_unsupported", nodeToString(target.base)));
        }
        List<Line> ops = new ArrayList<>();
        TempStack temps = new TempStack();
        String value = compileNode(optimizeNode(valueAst, false), ops, temps);
        String[] memoryAddress = emitArrayAddress(target, ops, temps);
        ops.add(new WriteLine(value, memoryAddress[0], memoryAddress[1]));
        return ops;
    }

    /** 解析赋值目标文本为 AST；不是合法表达式时返回 null（调用方回退既有语义）。 */
    private static Node parseAssignTarget(String dest, FunctionChecker checker){
        try{
            return new Parser(tokenize(dest), checker).parse();
        }catch(Exception e){
            return null;
        }
    }

    /** 下标基底是否是已声明的一维数组或矩阵（跨模块重名时数组优先）。 */
    private static boolean isDeclaredArrayBase(Node base){
        if(!(base instanceof Var var)) return false;
        ArrayRegistry registry = ArrayRegistry.active();
        return registry != null && (registry.get(var.name) != null || registry.getMatrix(var.name) != null);
    }

    /**
     * 解析下标目标的数组/矩阵信息并发射地址计算，返回 {memory, address}。
     * 一维数组规则：base==0 且下标为字面量 → 地址=下标字面量；base==0 且非字面量 →
     * 地址=下标本身；base&gt;0 且字面量 → 地址折叠为 base+下标字面量；否则先
     * {@code op add _t <base> <下标>}。矩阵 {@code m[i][j]}（解析为 Index(Index(...))）
     * 走 {@link #emitMatrixAddress}，地址 = base + i*cols + j，字面量下标编译期折叠。
     * 注册表存在且非空时做严格校验（未声明名字、字面量下标越界都报错）；
     * 注册表缺失/为空（语法校验场景）退化为按普通变量名发射 read/write，不做检查。
     * emit 调试构建下非常量下标会在 read/write 之前追加 {@code assertBounds} 行。
     */
    private static String[] emitArrayAddress(Index ix, List<Line> ops, TempStack temps){
        ArrayRegistry registry = ArrayRegistry.active();
        boolean strict = registry != null && !registry.isEmpty();

        // 二维下标 m[i][j]：外层 Index 的 base 是内层 Index
        if(ix.base instanceof Index inner){
            if(!(inner.base instanceof Var))
                throw new ParseException(msg("la.err.array_base_var"));
            if(!strict)
                throw new ParseException(msg("la.err.array_base_var"));
            String name = ((Var)inner.base).name;
            ArrayRegistry.MatrixInfo matrix = registry.getMatrix(name);
            if(matrix == null){
                if(registry.get(name) != null)
                    throw new ParseException(msg("la.err.array_extra_index", name));
                throw new ParseException(msg("la.err.array_unknown", name));
            }
            return emitMatrixAddress(matrix, inner.index, ix.index, ops, temps);
        }

        if(!(ix.base instanceof Var))
            throw new ParseException(msg("la.err.array_base_var"));
        String name = ((Var)ix.base).name;
        if(strict && registry.getMatrix(name) != null)
            throw new ParseException(msg("la.err.matrix_two_indices", name));
        ArrayRegistry.ArrayInfo info = strict ? registry.get(name) : null;
        if(strict && info == null)
            throw new ParseException(msg("la.err.array_unknown", name));

        Long literal = literalValue(ix.index);
        if(literal != null){
            if(info != null && !info.inRange(literal))
                throw new ParseException(msg("la.err.array_index_oob", name, formatNum(literal), info.size));
            long address = info == null ? literal : info.addressOf(literal);
            return finishAddress(ops, info == null ? name : info.memory, formatNum(address));
        }
        String subscript = compileNode(ix.index, ops, temps);
        if(info != null) emitBoundsAssert(ops, "array '" + name + "' index", subscript, 0, info.size - 1);
        int base = info == null ? 0 : info.base;
        if(base == 0) return finishAddress(ops, info == null ? name : info.memory, subscript);
        String temp = temps.alloc(subscript);
        ops.add(new OpLine("add", temp, String.valueOf(base), subscript));
        return finishAddress(ops, info == null ? name : info.memory, temp);
    }

    /** 内存名是 span 时，把逻辑地址换成成员建筑 + 格内槽；常量折叠不再追加指令。 */
    private static String[] finishAddress(List<Line> ops, String memory, String address){
        if(SpanAccess.isSpan(memory)) return SpanAccess.relocate(ops, memory, address);
        return new String[]{memory, address};
    }

    /**
     * 矩阵地址计算：地址 = base + row*cols + col（行主序）。字面量下标编译期折叠
     * （含 base 折叠），越界字面量报错；非常量下标用 TempStack 发射 op mul/op add，
     * emit 调试构建下在读写之前追加行/列两条 assertBounds。
     */
    private static String[] emitMatrixAddress(ArrayRegistry.MatrixInfo matrix, Node rowNode, Node colNode,
                                              List<Line> ops, TempStack temps){
        Long rowLit = literalValue(rowNode);
        Long colLit = literalValue(colNode);
        if(rowLit != null && !matrix.inRows(rowLit))
            throw new ParseException(msg("la.err.matrix_row_oob", matrix.name, formatNum(rowLit), matrix.rows));
        if(colLit != null && !matrix.inCols(colLit))
            throw new ParseException(msg("la.err.matrix_col_oob", matrix.name, formatNum(colLit), matrix.cols));

        if(rowLit != null && colLit != null){
            return finishAddress(ops, matrix.memory, formatNum(matrix.addressOf(rowLit, colLit)));
        }

        if(rowLit != null){
            // 行是字面量：地址 = (base + row*cols) + col
            String col = compileNode(colNode, ops, temps);
            emitBoundsAssert(ops, "matrix '" + matrix.name + "' column", col, 0, matrix.cols - 1);
            long offset = matrix.base + rowLit * (long)matrix.cols;
            if(offset == 0) return finishAddress(ops, matrix.memory, col);
            String dest = temps.alloc(col);
            ops.add(new OpLine("add", dest, formatNum(offset), col));
            return finishAddress(ops, matrix.memory, dest);
        }

        if(colLit != null){
            // 列是字面量：地址 = (base + col) + row*cols
            String row = compileNode(rowNode, ops, temps);
            emitBoundsAssert(ops, "matrix '" + matrix.name + "' row", row, 0, matrix.rows - 1);
            String product = row;
            if(matrix.cols != 1){
                product = temps.alloc(row);
                ops.add(new OpLine("mul", product, row, String.valueOf(matrix.cols)));
            }
            long offset = matrix.base + colLit;
            if(offset == 0) return finishAddress(ops, matrix.memory, product);
            String dest = temps.alloc(product);
            ops.add(new OpLine("add", dest, formatNum(offset), product));
            return finishAddress(ops, matrix.memory, dest);
        }

        // 行列都是变量：product = row*cols, sum = product + col, address = base + sum
        String row = compileNode(rowNode, ops, temps);
        emitBoundsAssert(ops, "matrix '" + matrix.name + "' row", row, 0, matrix.rows - 1);
        String col = compileNode(colNode, ops, temps);
        emitBoundsAssert(ops, "matrix '" + matrix.name + "' column", col, 0, matrix.cols - 1);
        // 行、列是同一个临时变量时不能复用它的名字做乘法目标（会先覆盖再相加）；
        // TempStack.alloc 只复用"操作数里的临时变量"，别名场景改发新临时变量。
        boolean alias = isTemp(row) && row.equals(col);
        String product = row;
        if(matrix.cols != 1){
            product = alias ? temps.fresh() : temps.alloc(row);
            ops.add(new OpLine("mul", product, row, String.valueOf(matrix.cols)));
        }
        String sum = temps.alloc(product, col);
        ops.add(new OpLine("add", sum, product, col));
        if(matrix.base == 0) return finishAddress(ops, matrix.memory, sum);
        String dest = temps.alloc(sum);
        ops.add(new OpLine("add", dest, String.valueOf(matrix.base), sum));
        return finishAddress(ops, matrix.memory, dest);
    }

    /** emit 调试构建下发射一条越界断言行（strip 模式与编辑器路径恒不发射）。
     *
     *  <p>KEEP(P4) — 消息必须保持 {@code "<kind> '<name>' ... out of bounds (<min>..<max>)"}
     *  这个精确形状：{@link mindustry.logic.SugarDebugLines#isGeneratedBoundsLine} 用它把
     *  “LogicSugar 生成的检查”与“用户自己写的 assertBounds”区分开（折叠透明、反编译过滤都
     *  依赖它）。同样不要删除本方法或它的调用点——它是 LogicSugar 自己的调试构建功能，不是
     *  MDT 的移植。</p> */
    // KEEP(P4) — own emitter, not the MDT port; call sites and wire format must survive.
    private static void emitBoundsAssert(List<Line> ops, String what, String operand, long min, long max){
        if(!boundsAsserts) return;
        String message = "\"" + what + " out of bounds (" + min + ".." + max + ")\"";
        ops.add(new AssertBoundsLine("integer", "~", String.valueOf(min), "lessThanEq",
            operand, "lessThanEq", String.valueOf(max), message));
    }

    /** 常量折叠裸字面量下标：Num 或 -Num（整数），其余返回 null。 */
    static Long literalValue(Node node){
        if(node instanceof Num){
            double val = ((Num)node).val;
            return val == Math.rint(val) ? (long)val : null;
        }
        if(node instanceof Unary && ((Unary)node).op.equals("neg") && ((Unary)node).operand instanceof Num){
            double val = ((Num)((Unary)node).operand).val;
            return val == Math.rint(val) ? -(long)val : null;
        }
        return null;
    }

    private static boolean isSelectConditionOp(String op){
        return "equal".equals(op) || "notEqual".equals(op)
            || "lessThan".equals(op) || "lessThanEq".equals(op)
            || "greaterThan".equals(op) || "greaterThanEq".equals(op)
            || "strictEqual".equals(op);
    }

    static String compileNode(Node node, List<Line> ops, TempStack temps){
        if(node instanceof Num) return formatNum(((Num)node).val);
        if(node instanceof Str) return ((Str)node).text;
        if(node instanceof Var) return ((Var)node).name;

        if(node instanceof ArrayLen){
            // F1: len(buf) —— 已声明数组的长度，编译期折叠为 size 字面量
            ArrayLen len = (ArrayLen)node;
            if(!(len.arg instanceof Var))
                throw new ParseException(msg("la.err.len_arg_var"));
            String name = ((Var)len.arg).name;
            ArrayRegistry registry = ArrayRegistry.active();
            ArrayRegistry.ArrayInfo info = registry == null ? null : registry.get(name);
            if(info == null){
                if(registry != null && registry.getMatrix(name) != null)
                    throw new ParseException(msg("la.err.len_matrix", name));
                throw new ParseException(msg("la.err.len_unknown", name));
            }
            return String.valueOf(info.size);
        }

        // F2: ExprIntrinsics dispatch point
        if(node instanceof Call){
            Call c = (Call)node;
            // intrinsic 展开（用户 funcdef/库函数优先：被遮蔽的名字在 ExprIntrinsics 里返回 null，
            // 走下面的普通 funccall 路径）
            List<Line> expanded = ExprIntrinsics.tryExpandCall(c.name, c.args, new IntrinsicCtx(ops, temps));
            if(expanded != null){
                ops.addAll(expanded);
                String result = lineDest(expanded.get(expanded.size() - 1));
                if(result == null) throw new ParseException("intrinsic '" + c.name + "' did not produce a result operand");
                return result;
            }
            StringBuilder args = new StringBuilder();
            for(int i = 0; i < c.args.size(); i++){
                if(i > 0) args.append(", ");
                args.append(compileNode(c.args.get(i), ops, temps));
            }
            String temp = temps.fresh();
            ops.add(new CallLine(c.name, args.toString(), temp));
            return temp;
        }

        if(node instanceof Method){
            // 方法糖：s.top() / l.get(i) / l.size() / b.test(i) / c.head() 等，
            // 由各数据模块 provider 解析成对应的 intrinsic 展开。
            Method m = (Method)node;
            List<Line> expanded = ExprIntrinsics.tryExpandMethod(m.base, m.name, m.args, new IntrinsicCtx(ops, temps));
            if(expanded != null){
                ops.addAll(expanded);
                String result = lineDest(expanded.get(expanded.size() - 1));
                if(result == null) throw new ParseException("intrinsic method '" + m.name + "' did not produce a result operand");
                return result;
            }
            throw new ParseException(msg("la.err.unknown_method", m.name));
        }

        if(node instanceof Index){
            Index ix = (Index)node;
            // 数据结构只读下标糖：list[i] → lget、bitset[i] → btest、chain[i] → cget。
            // 已声明数组优先（跨模块重名时保持既有数组语义），未命中再走数组/退化路径。
            if(!isDeclaredArrayBase(ix.base)){
                List<Line> expanded = ExprIntrinsics.tryExpandIndex(ix.base, ix.index, new IntrinsicCtx(ops, temps));
                if(expanded != null){
                    ops.addAll(expanded);
                    String result = lineDest(expanded.get(expanded.size() - 1));
                    if(result == null) throw new ParseException("intrinsic index did not produce a result operand");
                    return result;
                }
            }
            // 数组下标读：地址计算 → read <tmp> <memory> <address>
            String[] memoryAddress = emitArrayAddress(ix, ops, temps);
            String temp = temps.fresh();
            ops.add(new ReadLine(temp, memoryAddress[0], memoryAddress[1]));
            return temp;
        }

        if(node instanceof Member){
            Member m = (Member)node;
            // F2: 记录变量等 intrinsic 成员读（provider 未命中时退回 sensor 属性路径）
            List<Line> expanded = ExprIntrinsics.tryReadMember(m.base, m.prop, new IntrinsicCtx(ops, temps));
            if(expanded != null){
                ops.addAll(expanded);
                String result = lineDest(expanded.get(expanded.size() - 1));
                if(result == null) throw new ParseException("intrinsic member read '" + m.prop + "' did not produce a result operand");
                return result;
            }
            String canonical = resolveMember(m.prop);
            if(canonical == null)
                throw new ParseException(msg("la.err.unknown_member", m.prop));
            String base = compileNode(m.base, ops, temps);
            String temp = temps.fresh();
            ops.add(new SensorLine(temp, base, "@" + canonical));
            return temp;
        }

        if(node instanceof Unary){
            Unary u = (Unary)node;
            String operand = compileNode(u.operand, ops, temps);
            String temp = temps.alloc(operand);
            String opName;
            String a, b;
            switch(u.op){
                case "neg": opName = "sub"; a = "0"; b = operand; break;
                case "lnot": opName = "equal"; a = operand; b = "0"; break;
                default: opName = u.op; a = operand; b = "0"; break;
            }
            ops.add(new OpLine(opName, temp, a, b));
            return temp;
        }

        if(node instanceof Binary){
            Binary bn = (Binary)node;
            if("lor".equals(bn.op)) return compileLogicalOr(bn.l, bn.r, ops, temps);
            if("land".equals(bn.op) && bn.r instanceof Binary rc && isSelectConditionOp(rc.op)){
                return compileLogicalAndCompare(bn.l, rc, ops, temps);
            }
            String left = compileNode(bn.l, ops, temps);
            String right = compileNode(bn.r, ops, temps);
            if(foldCounterConstants){
                // 整棵子树的实参都是字面量时算出常量：`5*2` → `10`。折叠路径不分配临时量、
                // 不发射 op，直接返回字面量（两个操作数本来就只是字面量文本，没有临时量可回收）。
                String folded = foldBinaryConstant(bn.op, left, right);
                if(folded != null) return folded;
            }
            String temp = temps.alloc(left, right);
            ops.add(new OpLine(bn.op, temp, left, right));
            return temp;
        }

        if(node instanceof Ternary t){
            if(t.cond instanceof Binary bc && isSelectConditionOp(bc.op)){
                String lhs = compileNode(bc.l, ops, temps);
                String rhs = compileNode(bc.r, ops, temps);
                String thenVal = compileNode(t.thenExpr, ops, temps);
                String elseVal = compileNode(t.elseExpr, ops, temps);
                String temp = temps.alloc(lhs, rhs, thenVal, elseVal);
                ops.add(new SelectLine(temp, bc.op, lhs, rhs, thenVal, elseVal));
                return temp;
            }
            String condVal = compileNode(t.cond, ops, temps);
            String thenVal = compileNode(t.thenExpr, ops, temps);
            String elseVal = compileNode(t.elseExpr, ops, temps);
            String temp = temps.alloc(condVal, thenVal, elseVal);
            ops.add(new SelectLine(temp, "notEqual", condVal, "0", thenVal, elseVal));
            return temp;
        }

        throw new ParseException(msg("la.err.unknown_node"));
    }

    /**
     * Logical or, the dual of {@code land}: a value is true when it is not an exact 0.
     * Vanilla has no {@code lor} opcode, so this is {@code land(a,a) | land(b,b)} — bitwise
     * or of two 0/1 truth values. Bitwise {@code op or} on the original operands is not used,
     * because that truncates to {@code long} and treats every fraction in (-1, 1) as false.
     */
    private static boolean isBooleanResult(Node node){
        if(node instanceof Binary b){
            return isSelectConditionOp(b.op) || "land".equals(b.op) || "lor".equals(b.op);
        }
        if(node instanceof Unary u){
            return "!".equals(u.op);
        }
        return false;
    }

    /**
     * Compiles {@code left || right} using Mindustry's {@code select} instruction:
     * <ul>
     *   <li>{@code (a == 1) || (b > 2)} -> {@code op equal t a 1; select t greaterThan b 2 1 t} (2 ops, 3 lines with jump).</li>
     *   <li>{@code x || y} -> {@code op notEqual t x 0; select t notEqual y 0 1 t} (2 ops, preserves fractional truthiness).</li>
     * </ul>
     */
    private static String compileLogicalOr(Node leftNode, Node rightNode, List<Line> ops, TempStack temps){
        if(foldCounterConstants && leftNode instanceof Num ln && rightNode instanceof Num rn){
            String folded = foldBinaryConstant("lor", formatNum(ln.val), formatNum(rn.val));
            if(folded != null) return folded;
        }
        String left = compileNode(leftNode, ops, temps);
        String leftBool;
        if(isBooleanResult(leftNode)){
            leftBool = left;
        }else{
            leftBool = temps.alloc(left);
            ops.add(new OpLine("notEqual", leftBool, left, "0"));
        }
        if(rightNode instanceof Binary rc && isSelectConditionOp(rc.op)){
            String rl = compileNode(rc.l, ops, temps);
            String rr = compileNode(rc.r, ops, temps);
            String dest = temps.alloc(rl, rr, leftBool);
            ops.add(new SelectLine(dest, rc.op, rl, rr, "1", leftBool));
            return dest;
        }
        String right = compileNode(rightNode, ops, temps);
        String dest = temps.alloc(right, leftBool);
        ops.add(new SelectLine(dest, "notEqual", right, "0", "1", leftBool));
        return dest;
    }

    /**
     * Compiles {@code left && (rl cmp rr)} using {@code select}:
     * {@code (a == 1) && (b > 2)} -> {@code op equal t a 1; select t greaterThan b 2 t 0} (2 ops, 3 lines with jump).
     */
    private static String compileLogicalAndCompare(Node leftNode, Binary rightCmp, List<Line> ops, TempStack temps){
        String left = compileNode(leftNode, ops, temps);
        String leftBool;
        if(isBooleanResult(leftNode)){
            leftBool = left;
        }else{
            leftBool = temps.alloc(left);
            ops.add(new OpLine("notEqual", leftBool, left, "0"));
        }
        String rl = compileNode(rightCmp.l, ops, temps);
        String rr = compileNode(rightCmp.r, ops, temps);
        String dest = temps.alloc(rl, rr, leftBool);
        ops.add(new SelectLine(dest, rightCmp.op, rl, rr, leftBool, "0"));
        return dest;
    }

    private static boolean isNumericConst(Node n, double expected){
        return n instanceof Num num && Double.doubleToLongBits(num.val) == Double.doubleToLongBits(expected);
    }

    private static Node unwrapNotEqualZero(Node n){
        if(n instanceof Binary b && "notEqual".equals(b.op) && isNumericConst(b.r, 0d)){
            return b.l;
        }
        return null;
    }

    /** Folds both select-based {@code ||}/{@code &&} and legacy {@code (a && a) | (b && b)} back into {@code ||}/{@code &&}. */
    private static Node foldLogicalOr(Node node){
        if(node instanceof Unary){
            Unary unary = (Unary)node;
            Node inner = foldLogicalOr(unary.operand);
            return inner == unary.operand ? unary : new Unary(unary.op, inner);
        }
        if(node instanceof Ternary t){
            Node c = foldLogicalOr(t.cond);
            Node th = foldLogicalOr(t.thenExpr);
            Node el = foldLogicalOr(t.elseExpr);
            // Fold select(cond, 1, leftBool) -> left || rhs
            if(isNumericConst(th, 1d)){
                Node unwrappedEl = unwrapNotEqualZero(el);
                Node lhs = unwrappedEl != null ? unwrappedEl : (isBooleanResult(el) ? el : null);
                if(lhs != null){
                    Node unwrappedC = unwrapNotEqualZero(c);
                    Node rhs = unwrappedC != null ? unwrappedC : (isBooleanResult(c) ? c : null);
                    if(rhs != null){
                        return new Binary("lor", lhs, rhs);
                    }
                }
            }
            // Fold select(cond, leftBool, 0) -> left && cond
            if(isNumericConst(el, 0d) && isBooleanResult(c)){
                Node unwrappedTh = unwrapNotEqualZero(th);
                Node lhs = unwrappedTh != null ? unwrappedTh : (isBooleanResult(th) ? th : null);
                if(lhs != null){
                    return new Binary("land", lhs, c);
                }
            }
            return (c == t.cond && th == t.thenExpr && el == t.elseExpr) ? t : new Ternary(c, th, el);
        }
        if(!(node instanceof Binary)) return node;
        Binary binary = (Binary)node;
        Node left = foldLogicalOr(binary.l);
        Node right = foldLogicalOr(binary.r);
        if("or".equals(binary.op) && isSelfLand(left) && isSelfLand(right)){
            return new Binary("lor", ((Binary)left).l, ((Binary)right).l);
        }
        if(left == binary.l && right == binary.r) return binary;
        return new Binary(binary.op, left, right);
    }

    private static boolean isSelfLand(Node node){
        return node instanceof Binary && "land".equals(((Binary)node).op) && sameNode(((Binary)node).l, ((Binary)node).r);
    }

    private static boolean sameNode(Node a, Node b){
        if(a == b) return true;
        if(a == null || b == null || a.getClass() != b.getClass()) return false;
        if(a instanceof Var) return ((Var)a).name.equals(((Var)b).name);
        if(a instanceof Str) return ((Str)a).text.equals(((Str)b).text);
        if(a instanceof Num) return Double.doubleToLongBits(((Num)a).val) == Double.doubleToLongBits(((Num)b).val);
        if(a instanceof Ternary){
            Ternary ta = (Ternary)a, tb = (Ternary)b;
            return sameNode(ta.cond, tb.cond) && sameNode(ta.thenExpr, tb.thenExpr) && sameNode(ta.elseExpr, tb.elseExpr);
        }
        if(a instanceof Unary) return ((Unary)a).op.equals(((Unary)b).op) && sameNode(((Unary)a).operand, ((Unary)b).operand);
        if(a instanceof Binary){
            return ((Binary)a).op.equals(((Binary)b).op)
                && sameNode(((Binary)a).l, ((Binary)b).l)
                && sameNode(((Binary)a).r, ((Binary)b).r);
        }
        if(a instanceof Member) return ((Member)a).prop.equals(((Member)b).prop) && sameNode(((Member)a).base, ((Member)b).base);
        return false;
    }

    // ===== 逆向重建：op 链 → 表达式 =====

    /**
     * 从语句链重建表达式字符串。
     * @param ops 语句列表，最后一条的 dest 为目标变量
     * @return 表达式字符串（如 "cos(a) * 10 + x"），无法重建时返回 null
     */
    public static String rebuild(List<Line> ops){
        return rebuild(ops, false);
    }

    public static String rebuild(List<Line> ops, boolean allowRawMemoryRead){
        if(ops == null || ops.isEmpty()) return null;
        Map<Line, ArrayFold> folds = resolveArrayFolds(ops);

        // 从最后一条开始（dest 为目标变量，非临时变量）
        Line root = ops.get(ops.size() - 1);
        Node expr = opToNode(root, folds, allowRawMemoryRead);
        if(expr == null) return null;

        // 向前遍历，替换临时变量引用
        for(int i = ops.size() - 2; i >= 0; i--){
            Line op = ops.get(i);
            // base>0 数组的地址加法行已被消费：物理地址临时不再进入表达式
            if(folds != null && folds.get(op) == ArrayFold.CONSUMED) continue;
            String dest = lineDest(op);
            if(dest != null && isTemp(dest)){
                Node sub = opToNode(op, folds, allowRawMemoryRead);
                if(sub == null) return null;
                expr = substituteTemp(expr, dest, sub);
            }
        }

        Node folded = foldLogicalOr(expr);
        // A single vanilla select block stays vanilla (foldableChain's >= 2 threshold also guards
        // this); multi-statement select chains (compiler-lowered || / ternary) rebuild to Ternary.
        if(root instanceof SelectLine && folded instanceof Ternary && ops.size() < 2) return null;
        return nodeToString(folded);
    }

    /**
     * 重建下标赋值链（最后一条为 {@link WriteLine}）：返回 {dest 文本, value 表达式文本}，
     * 例如 {"buf[i + 1]", "a + b"}；注册表缺失、memory 未命中或无法无损重建时返回 null。
     */
    public static String[] rebuildAssignment(List<Line> ops){
        if(ops == null || ops.isEmpty()) return null;
        Line last = ops.get(ops.size() - 1);
        if(!(last instanceof WriteLine)) return null;
        Map<Line, ArrayFold> folds = resolveArrayFolds(ops);
        if(folds == null) return null;
        ArrayFold fold = folds.get(last);
        if(fold == null || fold == ArrayFold.CONSUMED) return null;
        Node dest = foldNode(fold);
        Node value = operandToNode(((WriteLine)last).value);
        for(int i = ops.size() - 2; i >= 0; i--){
            Line line = ops.get(i);
            if(folds.get(line) == ArrayFold.CONSUMED) continue;
            String temp = lineDest(line);
            if(temp != null && isTemp(temp)){
                Node sub = opToNode(line, folds);
                if(sub == null) return null;
                dest = substituteTemp(dest, temp, sub);
                value = substituteTemp(value, temp, sub);
            }
        }
        return new String[]{nodeToString(foldLogicalOr(dest)), nodeToString(foldLogicalOr(value))};
    }

    /** 一条 read/write 行折叠时解析到的数组/矩阵归属。CONSUMED 标记被消费的地址计算行
     *  （其 dest 是物理地址临时，不进入表达式，也不再参与替换）。
     *  <ul>
     *    <li>一维数组：{@link #info} + {@link #indexOperand}（逻辑下标操作数）；</li>
     *    <li>矩阵：{@link #matrix} + {@link #row}/{@link #col}（行/列下标 AST——地址链的
     *        子表达式已展开进 AST，被消费的地址计算行记在 {@link #consumed} 里）。</li>
     *  </ul> */
    static final class ArrayFold{
        static final ArrayFold CONSUMED = new ArrayFold(null, null, null, null, null, null, null);
        final ArrayRegistry.ArrayInfo info;
        final ArrayRegistry.MatrixInfo matrix;
        final String indexOperand;
        final Node row, col;
        final List<Line> consumed;
        /** 非 null 时直接折回这个节点（数据模块的反向层：容器 getter 等，见
         *  {@link ExprIntrinsics.Provider#foldAt}），没有数组/矩阵归属。 */
        final Node node;

        ArrayFold(ArrayRegistry.ArrayInfo info, String indexOperand, Line consumed){
            this(info, null, indexOperand, null, null,
                consumed == null ? null : Collections.singletonList(consumed), null);
        }

        ArrayFold(ArrayRegistry.MatrixInfo matrix, Node row, Node col, List<Line> consumed){
            this(null, matrix, null, row, col, consumed, null);
        }

        /** 数据模块反向层给出的节点（容器 getter 等）。 */
        ArrayFold(Node node){
            this(null, null, null, null, null, null, node);
        }

        private ArrayFold(ArrayRegistry.ArrayInfo info, ArrayRegistry.MatrixInfo matrix, String indexOperand,
                          Node row, Node col, List<Line> consumed, Node node){
            this.info = info;
            this.matrix = matrix;
            this.indexOperand = indexOperand;
            this.row = row;
            this.col = col;
            this.consumed = consumed;
            this.node = node;
        }
    }

    /** 折叠解析结果 → AST：数据模块反向层的节点、一维 {@code buf[i]} 或矩阵 {@code m[i][j]}。 */
    private static Node foldNode(ArrayFold fold){
        if(fold.node != null) return fold.node;
        if(fold.matrix != null){
            return new Index(new Index(new Var(fold.matrix.name), fold.row), fold.col);
        }
        return new Index(new Var(fold.info.name), operandToNode(fold.indexOperand));
    }

    /**
     * 解析链中所有 read/write 行的数组/矩阵归属——仅当注册表存在且 memory 操作数命中已声明
     * 数组/矩阵时（用户手写的普通 read/write 与纯原版 mlog 不受影响）。一维数组规则：
     * <ul>
     *   <li>地址为整数字面量 → 归属区间 [base, base+size) 包含该地址的数组，下标=地址-base；
     *       越界地址不折叠（避免折出下次编译报错的卡片）；</li>
     *   <li>地址非字面量 → 回溯最近一条 {@code op add _t <base> <下标>} 定义行（base 与某数组
     *       相等），下标取其加法操作数（加法前的旧值），并把该定义行标记为 CONSUMED——
     *       这样 {@code buf[i]} 折回后重编译的指令流与原链一致；</li>
     *   <li>无 base 加法定义 → 仅当该内存块上恰有一个 base==0 数组且没有 base==0 矩阵时，
     *       下标=地址本身（base 0 矩阵的地址可能是行主序地址，存在时不折叠）。</li>
     * </ul>
     * 一维未命中时尝试矩阵折叠（{@link #resolveMatrixFold}）：地址字面量直接反解行/列；
     * 变量地址沿链内 {@code op add}/{@code op mul} 定义链反解（{@code base + row*cols + col}
     * 的三种编译器形态的逆）。任何无法唯一确定的归属都返回 null——宁可少折回也不能折错，
     * 最终由 {@link #verifyArrayFold} 的重新编译比对兜底。
     *
     * <p>数组/矩阵/span 都解释不了的一条 {@code read} 行，最后交给数据模块的反向层
     * （{@link ExprIntrinsics#tryFoldAt}）：容器 getter 的展开带一条落在容器内存块上的 read，
     * 通用规则认不出来，不认领的话整条链要么折不出来、要么被折成地址运算的裸表达式
     * （见 {@link logicsugar.assist.expr.ContainerIntrinsics#foldAt}）。</p>
     */
    private static Map<Line, ArrayFold> resolveArrayFolds(List<Line> ops){
        ArrayRegistry registry = ArrayRegistry.active();
        Map<Line, ArrayFold> folds = null;
        for(int p = 0; p < ops.size(); p++){
            Line line = ops.get(p);
            String memory = null, address = null;
            boolean memoryLine = false;
            if(line instanceof ReadLine read){
                memory = read.a;
                address = read.b;
                memoryLine = true;
            }else if(line instanceof WriteLine write){
                memory = write.memory;
                address = write.address;
                memoryLine = true;
            }
            ArrayFold fold = null;
            List<Line> spanConsumed = null;
            if(memoryLine && registry != null && !registry.isEmpty()){
                fold = resolveArrayFold(registry, memory, address, ops, p);
                if(fold == null) fold = resolveMatrixFold(registry, memory, address, ops, p);
                if(fold == null){
                    // span 展开（内存名是 span 成员或固定 scratch）：换一个视角再解一次，
                    // 前导段行随折叠一起消费；多条 span 都能解释时按不可判定放弃
                    for(SpanFoldView view : spanFoldViews(ops, p, memory, address)){
                        ArrayFold candidate = resolveArrayFold(registry, view.memory, view.address, ops, p);
                        if(candidate == null) candidate = resolveMatrixFold(registry, view.memory, view.address, ops, p);
                        if(candidate == null) continue;
                        if(fold != null){
                            fold = null;
                            spanConsumed = null;
                            break;
                        }
                        fold = candidate;
                        spanConsumed = view.prologue;
                    }
                }
            }
            if(fold != null){
                if(folds == null) folds = new IdentityHashMap<>();
                folds.put(line, fold);
                if(fold.consumed != null){
                    for(Line consumed : fold.consumed) folds.put(consumed, ArrayFold.CONSUMED);
                }
                if(spanConsumed != null){
                    for(Line consumed : spanConsumed) folds.put(consumed, ArrayFold.CONSUMED);
                }
                continue;
            }
            // 数据模块的反向层：链上一段以本行为尾的展开 → 源代码节点（容器 getter 等）。
            // 任意行都可能被认领（size getter 的展开就只有一行 op add），因此不做行类别筛选，
            // 预筛由 provider 自己做（只有可疑的行才会去编译形状探针）。
            ExprIntrinsics.Fold getter = ExprIntrinsics.tryFoldAt(ops, p);
            if(getter == null) continue;
            if(folds == null) folds = new IdentityHashMap<>();
            folds.put(line, new ArrayFold(getter.node));
            for(int k = p - getter.lines + 1; k < p; k++){
                folds.put(ops.get(k), ArrayFold.CONSUMED);
            }
        }
        return folds;
    }

    /** span 展开折叠的视角：memory 换成 span 别名、address 换成逻辑地址。 */
    private static final class SpanFoldView{
        final String memory;
        final String address;
        /** 要随折叠一起消费的前导段行（常量格内地址形态没有前导段，为 null）。 */
        final List<Line> prologue;

        SpanFoldView(String memory, String address, List<Line> prologue){
            this.memory = memory;
            this.address = address;
            this.prologue = prologue;
        }
    }

    /**
     * span 展开的两形态反解（见 {@link logicsugar.assist.expr.SpanAccess}）：
     * <ul>
     *   <li><b>常量格内地址</b>：常量下标被折叠成指向选中成员的一条 {@code read}/{@code write}
     *       （例如 {@code read x cell1 3}）。成员序号 k + 格内地址 local → 逻辑地址
     *       {@code k*C + local}，再交给 {@link #resolveArrayFold} 按 span 别名归属。
     *       local 必须落在这一格的容量内，否则原程序就是越界访问，折回去会变语义；</li>
     *   <li><b>变量逻辑地址</b>：前导段 {@code op idiv}/{@code op mod} + N 条 select + read/write
     *       落在固定 scratch 上。成员序列与每格容量反查出 span 别名，逻辑地址就是 idiv 的
     *       被除数操作数（{@code q*C + r} 恰好还原成它），前导段整段记入待消费行。</li>
     * </ul>
     * 空表表示不是 span 展开。多条 span 或重复形态能解释同一段展开时调用方按不可判定
     * 处理（宁可少折回），最终仍有 {@link #verifyArrayFold} 的重新编译比对兜底。
     */
    private static List<SpanFoldView> spanFoldViews(List<Line> ops, int p, String memory, String address){
        List<SpanFoldView> views = new ArrayList<>();
        Long local = LiteralParse.parseIntLiteral(address);
        if(local != null){
            if(local < 0) return views;
            for(ArrayRegistry.SpanInfo span : ArrayRegistry.findSpansByMember(memory)){
                if(local >= span.cellCapacity) continue;
                int member = span.indexOfMember(memory);
                if(member < 0) continue;
                long logical = (long)member * span.cellCapacity + local;
                if(logical > Integer.MAX_VALUE) continue;
                views.add(new SpanFoldView(span.name, Long.toString(logical), null));
            }
            return views;
        }
        if(!SpanAccess.BUILDING.equals(memory) || !SpanAccess.SLOT.equals(address)) return views;
        SpanFoldView prologue = spanPrologueView(ops, p);
        if(prologue != null) views.add(prologue);
        return views;
    }

    /**
     * 识别前导段并从「成员序列 + 每格容量」反查 span 别名（N = 成员数）：
     * <pre>
     * op idiv Q addr C
     * op mod  R addr C
     * select B equal Q 0 m0 0
     * select B equal Q k mk B      (k = 1..N-1)
     * </pre>
     * 名称关系（Q/R/B 是固定 scratch）、序号连续性、失败分支（第一条落到数字 0，
     * 其余保留上一次结果）都要对上；没有 ≥2 个成员、形状反查不到或形状重复时返回 null。
     */
    private static SpanFoldView spanPrologueView(List<Line> ops, int p){
        int k = p - 1;
        List<Line> prologue = new ArrayList<>();
        List<String> members = new ArrayList<>();
        while(k >= 0 && ops.get(k) instanceof SelectLine sel){
            if(!SpanAccess.BUILDING.equals(sel.result) || !"equal".equals(sel.op)
                || !SpanAccess.QUOTIENT.equals(sel.comp0)) break;
            prologue.add(0, sel);
            members.add(0, sel.a);
            k--;
        }
        int count = members.size();
        if(count < 2) return null;
        for(int i = 0; i < count; i++){
            SelectLine sel = (SelectLine)prologue.get(i);
            // prologue 已按地址顺序（k = 0..N-1）排好：第 i 条就是第 i 个成员
            if(!sel.comp1.equals(Integer.toString(i))) return null;
            if(i == 0){
                if(!sel.b.equals("0")) return null;
            }else if(!sel.b.equals(SpanAccess.BUILDING)){
                return null;
            }
        }
        if(k < 1) return null;
        if(!(ops.get(k) instanceof OpLine mod) || !mod.op.equals("mod")
            || !SpanAccess.SLOT.equals(mod.dest)) return null;
        if(!(ops.get(k - 1) instanceof OpLine div) || !div.op.equals("idiv")
            || !SpanAccess.QUOTIENT.equals(div.dest)) return null;
        if(!div.a.equals(mod.a) || !div.b.equals(mod.b)) return null;
        Long capacity = LiteralParse.parseIntLiteral(div.b);
        if(capacity == null || capacity <= 0 || capacity > Integer.MAX_VALUE) return null;
        ArrayRegistry.SpanInfo span = ArrayRegistry.findSpanByShape(members, capacity.intValue());
        if(span == null) return null;
        prologue.add(0, mod);
        prologue.add(0, div);
        return new SpanFoldView(span.name, div.a, prologue);
    }

    /** 一维数组归属解析（规则见 {@link #resolveArrayFolds}），未命中返回 null。 */
    private static ArrayFold resolveArrayFold(ArrayRegistry registry, String memory, String address, List<Line> ops, int p){
        Long literal = LiteralParse.parseIntLiteral(address);
        if(literal != null){
            for(ArrayRegistry.ArrayInfo candidate : registry.byMemory(memory)){
                if(candidate.base <= literal && literal < candidate.base + candidate.size){
                    long index = literal - candidate.base;
                    if(index < 0 || index >= candidate.size) return null;
                    return new ArrayFold(candidate, formatNum(index), null);
                }
            }
            return null;
        }
        for(int j = p - 1; j >= 0; j--){
            Line def = ops.get(j);
            if(!(def instanceof OpLine opdef) || !opdef.op.equals("add") || !opdef.dest.equals(address)) continue;
            Long baseA = LiteralParse.parseIntLiteral(opdef.a);
            Long baseB = baseA == null ? LiteralParse.parseIntLiteral(opdef.b) : null;
            ArrayRegistry.ArrayInfo byA = baseA == null ? null : findByBase(registry, memory, baseA);
            ArrayRegistry.ArrayInfo byB = byA == null && baseB != null ? findByBase(registry, memory, baseB) : null;
            if(byA != null) return new ArrayFold(byA, opdef.b, def);
            if(byB != null) return new ArrayFold(byB, opdef.a, def);
        }
        // 地址即下标：仅当该内存块上恰有一个 base==0 数组、且不存在 base==0 矩阵
        if(registry.hasZeroBaseMatrix(memory)) return null;
        ArrayRegistry.ArrayInfo zero = null;
        for(ArrayRegistry.ArrayInfo candidate : registry.byMemory(memory)){
            if(candidate.base == 0){
                if(zero != null) return null;
                zero = candidate;
            }
        }
        return zero == null ? null : new ArrayFold(zero, address, null);
    }

    /** 矩阵归属解析：地址字面量直接反解；变量地址沿链内 op add/mul 定义反解。 */
    private static ArrayFold resolveMatrixFold(ArrayRegistry registry, String memory, String address, List<Line> ops, int p){
        List<ArrayRegistry.MatrixInfo> candidates = registry.matricesByMemory(memory);
        if(candidates.isEmpty()) return null;

        Long literal = LiteralParse.parseIntLiteral(address);
        if(literal != null){
            ArrayFold found = null;
            for(ArrayRegistry.MatrixInfo matrix : candidates){
                long offset = literal - matrix.base;
                if(offset < 0 || offset >= matrix.size()) continue;
                ArrayFold fold = new ArrayFold(matrix, new Num(offset / matrix.cols), new Num(offset % matrix.cols), null);
                if(found != null) return null; // 多个矩阵区间都能解释该地址 → 不可判定
                found = fold;
            }
            return found;
        }

        Set<Line> absorbed = new LinkedHashSet<>();
        AddrNode root = buildAddrNode(ops, p, address, absorbed);
        if(!resolvableTemps(root, ops, p)) return null;
        ArrayFold found = null;
        for(ArrayRegistry.MatrixInfo matrix : candidates){
            ArrayFold fold = unifyMatrix(matrix, root, absorbed);
            if(fold != null){
                if(found != null) return null; // 多个矩阵都能解释地址链 → 不可判定
                found = fold;
            }
        }
        return found;
    }

    // ===== 矩阵地址逆向：read/write 的 memory/address → m[i][j] =====

    /** 地址操作数的符号表达式：只沿链内 op add/mul 定义展开；其余定值（read/sensor/sub/...）
     *  与普通变量保持为叶子，交给 {@code rebuild} 的临时变量替换机制处理。 */
    abstract static class AddrNode{
        final String operand; // 该子表达式的操作数名（临时变量/变量/字面量）
        AddrNode(String operand){ this.operand = operand; }
    }
    static final class AddrLit extends AddrNode{
        final long value;
        AddrLit(String operand, long value){ super(operand); this.value = value; }
    }
    static final class AddrVar extends AddrNode{
        AddrVar(String operand){ super(operand); }
    }
    static final class AddrBin extends AddrNode{
        final String op; // add / mul
        final AddrNode a, b;
        AddrBin(String operand, String op, AddrNode a, AddrNode b){
            super(operand); this.op = op; this.a = a; this.b = b;
        }
    }

    /** 沿链内 op add/mul 定义展开地址操作数（{@code before} 之前），展开过的定义行记入 used。 */
    private static AddrNode buildAddrNode(List<Line> ops, int before, String operand, Set<Line> used){
        Long literal = LiteralParse.parseIntLiteral(operand);
        if(literal != null) return new AddrLit(operand, literal);
        for(int j = before - 1; j >= 0; j--){
            Line line = ops.get(j);
            String dest = lineDest(line);
            if(dest == null || !dest.equals(operand)) continue;
            if(line instanceof OpLine op && (op.op.equals("add") || op.op.equals("mul"))){
                used.add(line);
                return new AddrBin(operand, op.op,
                    buildAddrNode(ops, j, op.a, used), buildAddrNode(ops, j, op.b, used));
            }
            // 最近的定值行不可逆（read/sub/sensor/...）：保持操作数本身，由替换机制还原
            return new AddrVar(operand);
        }
        return new AddrVar(operand);
    }

    /** DAG 里的临时变量叶子必须在链内有定值行，否则折叠会留下无定义的 _N。 */
    private static boolean resolvableTemps(AddrNode node, List<Line> ops, int p){
        if(node instanceof AddrBin bin) return resolvableTemps(bin.a, ops, p) && resolvableTemps(bin.b, ops, p);
        if(node instanceof AddrVar){
            if(!isTemp(node.operand)) return true;
            for(int j = 0; j < p; j++){
                String dest = lineDest(ops.get(j));
                if(dest != null && dest.equals(node.operand)) return true;
            }
            return false;
        }
        return true;
    }

    /** 把一个候选矩阵与地址 DAG 做模式匹配（编译器三种地址形态的逆），不匹配返回 null。
     *  形态优先级：行列都变量 → 列字面量 → 行字面量（都能重编译成同一指令流时取更具体的）。 */
    private static ArrayFold unifyMatrix(ArrayRegistry.MatrixInfo matrix, AddrNode root, Set<Line> used){
        ArrayFold fold = matchBothVariable(matrix, root, used);
        if(fold == null) fold = matchColLiteral(matrix, root, used);
        if(fold == null) fold = matchRowLiteral(matrix, root, used);
        return fold;
    }

    /** 行列都是变量：地址 = [base +] (row*cols + col)（cols==1 时省略乘法）。 */
    private static ArrayFold matchBothVariable(ArrayRegistry.MatrixInfo matrix, AddrNode root, Set<Line> used){
        AddrNode sum = root;
        if(matrix.base != 0){
            if(!(sum instanceof AddrBin baseAdd) || !baseAdd.op.equals("add") || !isLit(baseAdd.a, matrix.base)) return null;
            sum = baseAdd.b;
        }
        if(!(sum instanceof AddrBin add) || !add.op.equals("add")) return null;
        AddrNode product = add.a, colNode = add.b, rowNode;
        if(matrix.cols != 1){
            if(!(product instanceof AddrBin mul) || !mul.op.equals("mul") || !isLit(mul.b, matrix.cols)) return null;
            rowNode = mul.a;
        }else{
            rowNode = product;
        }
        if(rowNode instanceof AddrLit || colNode instanceof AddrLit) return null; // 字面量下标走其它形态
        return new ArrayFold(matrix, addrToNode(rowNode), addrToNode(colNode), new ArrayList<>(used));
    }

    /** 列是字面量：地址 = [base + col] + row*cols（cols==1 时省略乘法）。 */
    private static ArrayFold matchColLiteral(ArrayRegistry.MatrixInfo matrix, AddrNode root, Set<Line> used){
        AddrNode product;
        long col;
        if(root instanceof AddrBin add && add.op.equals("add") && add.a instanceof AddrLit offset){
            long rel = offset.value - matrix.base;
            if(rel < 0 || rel >= matrix.cols) return null;
            col = rel;
            product = add.b;
        }else if(matrix.base == 0){
            col = 0;
            product = root;
        }else{
            return null;
        }
        AddrNode rowNode;
        if(matrix.cols != 1){
            if(!(product instanceof AddrBin mul) || !mul.op.equals("mul") || !isLit(mul.b, matrix.cols)) return null;
            rowNode = mul.a;
        }else{
            rowNode = product;
        }
        if(rowNode instanceof AddrLit) return null;
        return new ArrayFold(matrix, addrToNode(rowNode), new Num(col), new ArrayList<>(used));
    }

    /** 行是字面量：地址 = [base + row*cols] + col（偏移为 0 时地址就是列操作数）。 */
    private static ArrayFold matchRowLiteral(ArrayRegistry.MatrixInfo matrix, AddrNode root, Set<Line> used){
        if(root instanceof AddrBin add && add.op.equals("add") && add.a instanceof AddrLit offset){
            long rel = offset.value - matrix.base;
            if(rel >= 0 && rel % matrix.cols == 0){
                long row = rel / matrix.cols;
                if(row < matrix.rows && !(add.b instanceof AddrLit)){
                    return new ArrayFold(matrix, new Num(row), addrToNode(add.b), new ArrayList<>(used));
                }
            }
        }
        if(matrix.base == 0 && !(root instanceof AddrLit)){
            return new ArrayFold(matrix, new Num(0), addrToNode(root), new ArrayList<>(used));
        }
        return null;
    }

    private static boolean isLit(AddrNode node, long value){
        return node instanceof AddrLit lit && lit.value == value;
    }

    /** AddrNode（地址 DAG）→ AST 节点。 */
    private static Node addrToNode(AddrNode node){
        if(node instanceof AddrLit lit) return new Num(lit.value);
        if(node instanceof AddrVar) return new Var(node.operand);
        AddrBin bin = (AddrBin)node;
        return new Binary(bin.op, addrToNode(bin.a), addrToNode(bin.b));
    }

    private static boolean hasDataPatchReference(String expr){
        return expr.contains("@dp-") || expr.contains(".dp-")
            || expr.contains("@status-dp-") || expr.contains(".status-dp-");
    }

    /** 把 {@code dest = expr} 重新编译成指令链，要求与 {@code ops} 逐行一致（select 链折叠门）。 */
    public static boolean verifyCompiledStream(List<Line> ops, String dest, String expr, FunctionChecker checker){
        if(dest == null) return false;
        try{
            return sameStream(compile(dest, expr, checker), ops);
        }catch(RuntimeException e){
            return false;
        }
    }

    /** 数组等折叠与含数据补丁名称的链必须逐行通过重编译比对，避免连字符和减号混淆。 */
    public static boolean verifyArrayFold(List<Line> ops, String dest, String expr, FunctionChecker checker){
        if(resolveArrayFolds(ops) == null && !hasDataPatchReference(expr)) return true;
        if(dest == null) return false;
        try{
            return sameStream(compile(dest, expr, checker), ops);
        }catch(RuntimeException e){
            return false;
        }
    }

    /** 两条指令链逐行等价（funccall 实参只比较去掉空白后的值列表）。 */
    private static boolean sameStream(List<Line> a, List<Line> b){
        if(a.size() != b.size()) return false;
        for(int i = 0; i < a.size(); i++){
            if(!sameLine(a.get(i), b.get(i))) return false;
        }
        return true;
    }

    private static boolean sameLine(Line a, Line b){
        if(a instanceof CallLine ca && b instanceof CallLine cb){
            return ca.name.equals(cb.name) && ca.dest.equals(cb.dest)
                && stripSpaces(ca.args).equals(stripSpaces(cb.args));
        }
        return a.toText().equals(b.toText());
    }

    private static String stripSpaces(String text){
        StringBuilder out = new StringBuilder(text.length());
        for(int i = 0; i < text.length(); i++){
            char c = text.charAt(i);
            if(!Character.isWhitespace(c)) out.append(c);
        }
        return out.toString();
    }

    /** 按 base 在同一内存块上找唯一数组；不唯一或 base 非法时返回 null。 */
    private static ArrayRegistry.ArrayInfo findByBase(ArrayRegistry registry, String memory, Long base){
        if(base == null || base < 0 || base > Integer.MAX_VALUE) return null;
        ArrayRegistry.ArrayInfo found = null;
        for(ArrayRegistry.ArrayInfo candidate : registry.byMemory(memory)){
            if(candidate.base == base){
                if(found != null) return null;
                found = candidate;
            }
        }
        return found;
    }

    /** 行写入的变量名（op/sensor 的 dest、funccall 的 result），null 表示不写变量 */
    /** Appends {@code dest = ok ? 1 : -1} for a 0/1 ok flag (two ops, no branch). */
    public static void emitSuccessFlag(List<Line> out, String dest, String ok){
        out.add(new OpLine("mul", dest, ok, "2"));
        out.add(new OpLine("sub", dest, dest, "1"));
    }

    /** Appends {@code dest = ok ? value : -1} for a 0/1 ok flag (three ops, no branch). */
    public static void emitFailureSelect(List<Line> out, String dest, String ok, String value){
        out.add(new OpLine("mul", dest, ok, value));
        out.add(new OpLine("sub", dest, dest, "1"));
        out.add(new OpLine("add", dest, dest, ok));
    }

    static String lineDest(Line line){
        if(line instanceof OpLine op) return op.dest;
        if(line instanceof CallLine call) return call.dest;
        if(line instanceof CopyLine copy) return copy.dest;
        if(line instanceof SelectLine sel) return sel.result;
        return null;
    }

    /** 将一条指令转为 AST 节点，包含简化规则。folds 是 {@link #resolveArrayFolds} 的解析结果
     *  （可为 null）：read 行仅在命中已声明数组时折回 Index 节点，否则保持原样不折叠。 */
    static Node opToNode(Line op, Map<Line, ArrayFold> folds){
        return opToNode(op, folds, false);
    }

    static Node opToNode(Line op, Map<Line, ArrayFold> folds, boolean allowRawMemoryRead){
        // funccall → 函数调用节点（foo(a, b)）
        if(op instanceof CallLine call){
            List<Node> args = new ArrayList<>();
            for(String arg : splitValues(call.args)){
                args.add(operandToNode(arg));
            }
            return new Call(call.name, args);
        }
        // 折叠解析命中的行直接折回它的节点（数组/矩阵下标、span 寻址、数据模块反向层的
        // getter 等）：这些行的语义就是那个源代码节点，不能再走下面的通用简化规则——
        // 例如 q.size() 的展开就是 `op add <dest> <count> 0`，通用规则会把它简化成隐藏状态
        // 变量 __ls_que_q_count，卡片就带着内部名出去了。
        ArrayFold fold = folds == null ? null : folds.get(op);
        if(fold != null && fold != ArrayFold.CONSUMED) return foldNode(fold);
        if(op instanceof SelectLine sel && !SpanAccess.BUILDING.equals(sel.result)
            && !"always".equals(sel.op)){
            Node cond = new Binary(sel.op, operandToNode(sel.comp0), operandToNode(sel.comp1));
            return new Ternary(cond, operandToNode(sel.a), operandToNode(sel.b));
        }
        if(!(op instanceof OpLine opLine)) return null;
        // read 指令行未命中注册表（含手写 read）：Block 模式不折叠，Code 模式仅当内存名为合法标识符时折为 mem[idx]
        if(op instanceof ReadLine){
            return (allowRawMemoryRead && isCodeIdentName(opLine.a))
                ? new Index(operandToNode(opLine.a), operandToNode(opLine.b)) : null;
        }
        // sensor 指令 → 成员访问节点（unit.Health）
        if(op instanceof SensorLine){
            return new Member(operandToNode(opLine.a), memberDisplay(opLine.b));
        }
        // 简化：add x a 0 → a
        if(opLine.op.equals("add") && opLine.b.equals("0")) return operandToNode(opLine.a);
        // 简化：sub x 0 a → -a
        if(opLine.op.equals("sub") && opLine.a.equals("0")) return new Unary("neg", operandToNode(opLine.b));
        // 简化：mul x a 1 → a
        if(opLine.op.equals("mul") && opLine.b.equals("1")) return operandToNode(opLine.a);
        // 简化：equal x a 0 → !a（逻辑非）
        if(opLine.op.equals("equal") && opLine.b.equals("0")) return new Unary("lnot", operandToNode(opLine.a));

        // 一元运算符
        if(UNARY_OPS.contains(opLine.op)) return new Unary(opLine.op, operandToNode(opLine.a));

        // 二元运算符（含函数型）
        return new Binary(opLine.op, operandToNode(opLine.a), operandToNode(opLine.b));
    }

    /** 逗号分隔的值列表（funccall 实参：temp/变量/数字，无嵌套表达式） */
    public static List<String> splitValues(String args){
        List<String> result = new ArrayList<>();
        if(args == null || args.isEmpty()) return result;
        for(String part : args.split(",")){
            result.add(part.trim());
        }
        return result;
    }

    /**
     * 宽松解析表达式文本，收集其中的用户函数调用（数学函数除外）。
     * 供 analyze 阶段登记调用图（递归检测 / normal 模式 reachability / 参数校验）。
     * 未知函数名与未知成员名在此不报错——文本可能引用尚未定义的位置。
     */
    public static List<CallSite> collectCalls(String expr){
        return collectCalls(expr, null);
    }

    /**
     * Collects calls while forcing the first call expression to remain a Call node. This is
     * used for a data card root such as {@code max(buf)}, where the operation name may also be
     * a vanilla binary function or a same-named user function; nested argument calls remain
     * subject to the ordinary parser rules.
     */
    public static List<CallSite> collectCalls(String expr, String forcedRoot){
        List<CallSite> result = new ArrayList<>();
        if(expr == null || expr.isEmpty()) return result;
        try{
            List<Token> tokens = tokenize(expr);
            collectCallNodes(new Parser(tokens, null, forcedRoot != null).parse(), result);
        }catch(Exception ignored){
            // 解析失败的文本（编辑中间态）不产生调用记录；编译路径会另行报错
        }
        return result;
    }

    private static void collectCallNodes(Node node, List<CallSite> out){
        if(node instanceof Call){
            Call c = (Call)node;
            StringBuilder args = new StringBuilder();
            for(int i = 0; i < c.args.size(); i++){
                if(i > 0) args.append(", ");
                args.append(nodeToString(c.args.get(i)));
            }
            out.add(new CallSite(c.name, args.toString()));
            for(Node arg : c.args) collectCallNodes(arg, out);
        }else if(node instanceof Method method){
            collectCallNodes(method.base, out);
            for(Node arg : method.args) collectCallNodes(arg, out);
            // 方法糖在 analyze 阶段解析成 root intrinsic：注入函数必须在此登记可达性，
            // 否则 normal 模式不会 hoist 对应的 __ls_builtin_* 函数体。
            if(method.base instanceof Var receiver){
                String intrinsic = ExprIntrinsics.resolveMethodIntrinsic(receiver.name, method.name, method.args.size());
                if(intrinsic != null){
                    StringBuilder args = new StringBuilder(receiver.name);
                    for(Node arg : method.args) args.append(", ").append(nodeToString(arg));
                    out.add(new CallSite(intrinsic, args.toString(), true));
                }
            }
        }else if(node instanceof Index index){
            collectCallNodes(index.base, out);
            collectCallNodes(index.index, out);
            // 下标糖同理：map[k] → mapget 会调用注入函数，必须在 analyze 阶段登记。
            if(index.base instanceof Var receiver){
                String intrinsic = ExprIntrinsics.resolveIndexIntrinsic(receiver.name);
                if(intrinsic != null){
                    out.add(new CallSite(intrinsic, receiver.name + ", " + nodeToString(index.index), true));
                }
            }
        }else if(node instanceof ArrayLen){
            collectCallNodes(((ArrayLen)node).arg, out);
        }else if(node instanceof Member){
            collectCallNodes(((Member)node).base, out);
        }else if(node instanceof Unary){
            collectCallNodes(((Unary)node).operand, out);
        }else if(node instanceof Binary){
            collectCallNodes(((Binary)node).l, out);
            collectCallNodes(((Binary)node).r, out);
        }else if(node instanceof Ternary t){
            collectCallNodes(t.cond, out);
            collectCallNodes(t.thenExpr, out);
            collectCallNodes(t.elseExpr, out);
        }
    }

    static Node operandToNode(String operand){
        try{
            return new Num(Double.parseDouble(operand));
        }catch(NumberFormatException e){
            return new Var(operand);
        }
    }

    /** 在 AST 中将指定临时变量名替换为 replacement 子树 */
    static Node substituteTemp(Node node, String tempName, Node replacement){
        if(node instanceof Var){
            return ((Var)node).name.equals(tempName) ? replacement : node;
        }
        if(node instanceof Num) return node;
        if(node instanceof Index){
            Index ix = (Index)node;
            return new Index(
                substituteTemp(ix.base, tempName, replacement),
                substituteTemp(ix.index, tempName, replacement));
        }

        if(node instanceof Method){
            Method m = (Method)node;
            List<Node> args = new ArrayList<>(m.args.size());
            for(Node arg : m.args) args.add(substituteTemp(arg, tempName, replacement));
            return new Method(substituteTemp(m.base, tempName, replacement), m.name, args);
        }
        if(node instanceof ArrayLen){
            return new ArrayLen(substituteTemp(((ArrayLen)node).arg, tempName, replacement));
        }
        if(node instanceof Member){
            Member m = (Member)node;
            return new Member(substituteTemp(m.base, tempName, replacement), m.prop);
        }
        if(node instanceof Call){
            Call c = (Call)node;
            List<Node> args = new ArrayList<>(c.args.size());
            for(Node arg : c.args) args.add(substituteTemp(arg, tempName, replacement));
            return new Call(c.name, args);
        }
        if(node instanceof Unary){
            Unary u = (Unary)node;
            return new Unary(u.op, substituteTemp(u.operand, tempName, replacement));
        }
        if(node instanceof Binary){
            Binary b = (Binary)node;
            return new Binary(b.op,
                substituteTemp(b.l, tempName, replacement),
                substituteTemp(b.r, tempName, replacement));
        }
        if(node instanceof Ternary t){
            return new Ternary(
                substituteTemp(t.cond, tempName, replacement),
                substituteTemp(t.thenExpr, tempName, replacement),
                substituteTemp(t.elseExpr, tempName, replacement));
        }
        return node;
    }

    // ===== AST → 字符串 =====

    static String nodeToString(Node node){
        if(node instanceof Num) return formatNum(((Num)node).val);
        if(node instanceof Str) return ((Str)node).text;
        if(node instanceof Var){
            String n = ((Var)node).name;
            if(n.indexOf('-') >= 0 && !n.startsWith("@") && dataPatchOperandEnd(n, 0) != n.length()){
                return "`" + n + "`";
            }
            return n;
        }

        if(node instanceof Call){
            Call c = (Call)node;
            StringBuilder out = new StringBuilder(c.name).append('(');
            for(int i = 0; i < c.args.size(); i++){
                if(i > 0) out.append(", ");
                out.append(nodeToString(c.args.get(i)));
            }
            return out.append(')').toString();
        }

        if(node instanceof Index){
            Index ix = (Index)node;
            String base = nodeToString(ix.base);
            // 下标基底是复合表达式时加括号（当前编译只产 Var 基底，此处兜底）
            if(ix.base instanceof Binary || ix.base instanceof Unary || ix.base instanceof Ternary){
                base = "(" + base + ")";
            }
            return base + "[" + nodeToString(ix.index) + "]";
        }

        if(node instanceof Method){
            Method m = (Method)node;
            StringBuilder out = new StringBuilder(nodeToString(m.base)).append('.').append(m.name).append('(');
            for(int i = 0; i < m.args.size(); i++){
                if(i > 0) out.append(", ");
                out.append(nodeToString(m.args.get(i)));
            }
            return out.append(')').toString();
        }

        if(node instanceof ArrayLen){
            return "len(" + nodeToString(((ArrayLen)node).arg) + ")";
        }

        if(node instanceof Member){
            Member m = (Member)node;
            String base = nodeToString(m.base);
            // 成员访问优先级高于二元/一元：(-a).Health、(a+b).Health 必须加括号
            if(m.base instanceof Binary || m.base instanceof Unary || m.base instanceof Ternary){
                base = "(" + base + ")";
            }
            return base + "." + m.prop;
        }

        if(node instanceof Unary){
            Unary u = (Unary)node;
            String inner = nodeToString(u.operand);
            if(u.op.equals("neg")){
                if(u.operand instanceof Binary || u.operand instanceof Ternary) return "-(" + inner + ")";
                if(u.operand instanceof Num) return "-" + inner;
                if(u.operand instanceof Unary && ((Unary)u.operand).op.equals("neg"))
                    return "-(" + inner + ")";
                return "-" + inner;
            }
            if(u.op.equals("lnot")){
                if(u.operand instanceof Binary || u.operand instanceof Ternary) return "!(" + inner + ")";
                return "!" + inner;
            }
            // 函数调用：cos(a), sin(a) 等
            return u.op + "(" + inner + ")";
        }

        if(node instanceof Binary){
            Binary b = (Binary)node;
            int prec = getPrecedence(b.op);
            String sym = opToSymbol(b.op);
            String left = nodeToString(b.l);
            String right = nodeToString(b.r);

            // 左子节点加括号
            if(b.l instanceof Binary){
                int lp = getPrecedence(((Binary)b.l).op);
                if(lp < prec || (lp == prec && b.op.equals("pow")))
                    left = "(" + left + ")";
            }

            // 右子节点加括号
            if(b.r instanceof Binary){
                int rp = getPrecedence(((Binary)b.r).op);
                if(rp < prec || (rp == prec && !b.op.equals("pow")))
                    right = "(" + right + ")";
            }

            if(b.l instanceof Ternary) left = "(" + left + ")";
            if(b.r instanceof Ternary) right = "(" + right + ")";

            if(FUNC_BINARY_OPS.contains(b.op)){
                return b.op + "(" + left + ", " + right + ")";
            }
            // 即使当前地图也有 dp-ore-1，dp-ore 的数量减 1 仍要能无损重编译。
            if("-".equals(sym) && hasDataPatchReference(left)) sym = " - ";
            return left + sym + right;
        }

        if(node instanceof Ternary t){
            String c = nodeToString(t.cond);
            if(t.cond instanceof Ternary) c = "(" + c + ")";
            return c + " ? " + nodeToString(t.thenExpr) + " : " + nodeToString(t.elseExpr);
        }

        throw new ParseException(msg("la.err.unknown_node"));
    }

    /**
     * Code View 用：把 Sugar 表达式按 TypeScript / C / Python 的运算符优先级重新输出
     * （该加括号的地方补括号），并把 {@code ^}/{@code xor}/{@code //}/{@code %%}/{@code .@prop}
     * 转成代码视图写法。{@code nodeToString} 是 Sugar 表达式语法自身的口径（{@code &} 比比较运算
     * 绑定更紧），直接把它当 TS/C 表达式写回去会改变语义（{@code flags&bit!=0} 在 TS 里是
     * {@code flags & (bit != 0)}），所以这里用独立的优先级表重写；无法解析时返回 null，
     * 调用方退回旧的文本替换。
     */
    private static boolean isAsciiLetter(char ch){
        return (ch >= 'a' && ch <= 'z') || (ch >= 'A' && ch <= 'Z');
    }

    public static String formatCodeExpression(String expr){
        return formatCodeExpression(expr, false);
    }

    public static String formatCodeExpression(String expr, boolean python){
        if(expr == null) return null;
        String s = expr.trim();
        if(s.isEmpty()) return null;
        try{
            Node node = new Parser(tokenize(s), null, false, true).parse();
            return codeNodeToString(node, python);
        }catch(RuntimeException e){
            return null;
        }
    }

    /** Code View number literal: plain decimal, never scientific notation (Sugar/Expr tokenizer has no E syntax). */
    private static String formatCodeNum(double val){
        if(Double.isNaN(val) || Double.isInfinite(val)) return formatNum(val);
        String plain = java.math.BigDecimal.valueOf(val).stripTrailingZeros().toPlainString();
        return plain.isEmpty() ? "0" : plain;
    }

    // TS / C / Python 运算符优先级（数值越大绑定越紧）
    private static final int CODE_PREC_TERNARY = 2, CODE_PREC_OR = 3, CODE_PREC_AND = 4,
        CODE_PREC_BIT_XOR = 6, CODE_PREC_BIT_AND = 7, CODE_PREC_EQ = 8, CODE_PREC_REL = 9,
        CODE_PREC_SHIFT = 10, CODE_PREC_ADD = 11, CODE_PREC_MUL = 12, CODE_PREC_POW = 13,
        CODE_PREC_UNARY = 14, CODE_PREC_ATOM = 15;

    private static int codePrecedence(String op, boolean python){
        if(python){
            switch(op){
                case "lor": case "or": return CODE_PREC_OR;
                case "land": return CODE_PREC_AND;
                case "equal": case "notEqual": case "strictEqual":
                case "lessThan": case "greaterThan": case "lessThanEq": case "greaterThanEq":
                    return 5; // Python: comparisons bind looser than bitwise |, ^, &
                case "xor": return 7;
                case "and": return 8;
                case "shl": case "shr": case "ushr": return CODE_PREC_SHIFT;
                case "add": case "sub": return CODE_PREC_ADD;
                case "mul": case "div": case "mod": return CODE_PREC_MUL;
                case "pow": return CODE_PREC_POW;
                default: return CODE_PREC_ATOM;
            }
        }
        switch(op){
            case "lor": case "or": return CODE_PREC_OR;
            case "land": return CODE_PREC_AND;
            case "xor": return CODE_PREC_BIT_XOR;
            case "and": return CODE_PREC_BIT_AND;
            case "equal": case "notEqual": case "strictEqual": return CODE_PREC_EQ;
            case "lessThan": case "greaterThan": case "lessThanEq": case "greaterThanEq": return CODE_PREC_REL;
            case "shl": case "shr": case "ushr": return CODE_PREC_SHIFT;
            case "add": case "sub": return CODE_PREC_ADD;
            case "mul": case "div": case "mod": return CODE_PREC_MUL;
            case "pow": return CODE_PREC_POW;
            default: return CODE_PREC_ATOM; // idiv/emod/FUNC_BINARY_OPS 输出为函数调用，是原子表达式
        }
    }

    private static String codeBinarySymbol(String op, boolean python){
        switch(op){
            case "lor": case "or": return python ? "or" : "||";
            case "land": return python ? "and" : "&&";
            case "xor": return "^";
            case "and": return "&";
            case "equal": return "==";
            case "notEqual": return "!=";
            case "strictEqual": return python ? "==" : "===";
            case "lessThan": return "<";
            case "greaterThan": return ">";
            case "lessThanEq": return "<=";
            case "greaterThanEq": return ">=";
            case "shl": return "<<";
            case "shr": return ">>";
            case "ushr": return ">>>";
            case "add": return "+";
            case "sub": return "-";
            case "mul": return "*";
            case "div": return "/";
            case "mod": return "%";
            case "pow": return "**";
            default: return op;
        }
    }

    private static String codeOperand(Node node, int parentPrec, boolean rightChild, String parentOp, boolean python){
        String text = codeNodeToString(node, python);
        if(node instanceof Ternary) return "(" + text + ")";
        if("pow".equals(parentOp)){
            // JS 右结合，且左侧一元表达式（-a ** b）是语法错误；左子节点为幂时必须加括号保留
            //  ((a ** b) ** c) 的结合关系，右子节点为幂则自然右结合。
            if(node instanceof Unary) return "(" + text + ")";
            if(!(node instanceof Binary binary)) return text;
            if(!rightChild) return "(" + text + ")";
            return "pow".equals(binary.op) || codePrecedence(binary.op, python) >= CODE_PREC_POW ? text : "(" + text + ")";
        }
        if(!(node instanceof Binary binary)) return text;
        int childPrec = codePrecedence(binary.op, python);
        boolean parens = childPrec < parentPrec || (childPrec == parentPrec && rightChild);
        return parens ? "(" + text + ")" : text;
    }

    private static String codeNodeToString(Node node, boolean python){
        if(node instanceof Num) return formatCodeNum(((Num)node).val);
        if(node instanceof Str) return ((Str)node).text;
        if(node instanceof Var) return ((Var)node).name;

        if(node instanceof Call c){
            StringBuilder out = new StringBuilder(c.name).append('(');
            for(int i = 0; i < c.args.size(); i++){
                if(i > 0) out.append(", ");
                out.append(codeNodeToString(c.args.get(i), python));
            }
            return out.append(')').toString();
        }

        if(node instanceof Index ix){
            String base = codeNodeToString(ix.base, python);
            if(ix.base instanceof Binary || ix.base instanceof Unary || ix.base instanceof Ternary){
                base = "(" + base + ")";
            }
            return base + "[" + codeNodeToString(ix.index, python) + "]";
        }

        if(node instanceof Method m){
            String base = codeNodeToString(m.base, python);
            if(m.base instanceof Binary || m.base instanceof Unary || m.base instanceof Ternary){
                base = "(" + base + ")";
            }
            StringBuilder out = new StringBuilder(base).append('.').append(m.name).append('(');
            for(int i = 0; i < m.args.size(); i++){
                if(i > 0) out.append(", ");
                out.append(codeNodeToString(m.args.get(i), python));
            }
            return out.append(')').toString();
        }

        if(node instanceof ArrayLen) return "len(" + codeNodeToString(((ArrayLen)node).arg, python) + ")";

        if(node instanceof Member m){
            String base = codeNodeToString(m.base, python);
            if(m.base instanceof Binary || m.base instanceof Unary || m.base instanceof Ternary){
                base = "(" + base + ")";
            }
            String prop = m.prop != null && m.prop.startsWith("@") ? m.prop.substring(1) : m.prop;
            return base + "." + prop;
        }

        if(node instanceof Unary u){
            String inner = codeNodeToString(u.operand, python);
            if("neg".equals(u.op)){
                if(u.operand instanceof Binary || u.operand instanceof Ternary
                    || (u.operand instanceof Unary innerUnary && "neg".equals(innerUnary.op))){
                    return "-(" + inner + ")";
                }
                return "-" + inner;
            }
            if("lnot".equals(u.op)){
                if(python){
                    if(u.operand instanceof Binary || u.operand instanceof Ternary) return "not (" + inner + ")";
                    return "not " + inner;
                }
                if(u.operand instanceof Binary || u.operand instanceof Ternary) return "!(" + inner + ")";
                return "!" + inner;
            }
            if("not".equals(u.op)){
                if(u.operand instanceof Binary || u.operand instanceof Ternary || u.operand instanceof Unary){
                    return "~(" + inner + ")";
                }
                return "~" + inner;
            }
            return u.op + "(" + inner + ")";
        }

        if(node instanceof Binary b){
            if("idiv".equals(b.op)){
                String left = codeNodeToString(b.l, python), right = codeNodeToString(b.r, python);
                if(b.l instanceof Binary || b.l instanceof Ternary) left = "(" + left + ")";
                if(b.r instanceof Binary || b.r instanceof Ternary) right = "(" + right + ")";
                return "Math.floor(" + left + " / " + right + ")";
            }
            if("emod".equals(b.op)){
                return "Math.emod(" + codeNodeToString(b.l, python) + ", " + codeNodeToString(b.r, python) + ")";
            }
            if(FUNC_BINARY_OPS.contains(b.op)){
                return b.op + "(" + codeNodeToString(b.l, python) + ", " + codeNodeToString(b.r, python) + ")";
            }
            int prec = codePrecedence(b.op, python);
            String left = codeOperand(b.l, prec, false, b.op, python);
            String right = codeOperand(b.r, prec, true, b.op, python);
            return left + " " + codeBinarySymbol(b.op, python) + " " + right;
        }

        if(node instanceof Ternary t){
            String c = codeNodeToString(t.cond, python);
            if(t.cond instanceof Ternary) c = "(" + c + ")";
            String thenText = codeNodeToString(t.thenExpr, python);
            if(t.thenExpr instanceof Ternary) thenText = "(" + thenText + ")";
            String elseText = codeNodeToString(t.elseExpr, python);
            if(python){
                return thenText + " if " + c + " else " + elseText;
            }
            return c + " ? " + thenText + " : " + elseText;
        }

        return null;
    }

    // ===== 工具方法 =====

    /** 从 bundle 获取本地化消息，找不到时返回 key 本身（开发提醒） */
    private static String msg(String key, Object... args){
        if(Core.bundle == null || !Core.bundle.has(key)) return key;
        return args.length == 0 ? Core.bundle.get(key) : Core.bundle.format(key, args);
    }

    /** 判断变量名是否为临时变量（_0, _1, _2 ... 格式，_ 后必须跟数字） */
    /** Built-in Mindustry @ globals that never have hyphenated content names; e.g. @thisx-a is subtraction. */
    public static boolean isNonHyphenBuiltinAt(String stem){
        if(stem == null) return false;
        switch(stem){
            case "@thisx": case "@thisy": case "@counter": case "@time": case "@tick":
            case "@second": case "@minute": case "@waveNumber": case "@mapw": case "@maph":
            case "@links": case "@ipt": case "@unit": case "@this": case "@client": case "@server":
                return true;
            default:
                return false;
        }
    }

    private static boolean isCodeIdentName(String s){
        if(s == null || s.isEmpty()) return false;
        char c0 = s.charAt(0);
        if(!(Character.isLetter(c0) || c0 == '_')) return false;
        for(int i = 1; i < s.length(); i++){
            char c = s.charAt(i);
            if(!(Character.isLetterOrDigit(c) || c == '_')) return false;
        }
        return true;
    }

    public static boolean isTemp(String name){
        if(name == null || name.length() < 2 || !name.startsWith(TMP)) return false;
        for(int i = 1; i < name.length(); i++){
            if(!Character.isDigit(name.charAt(i))) return false;
        }
        return true;
    }

    static int getPrecedence(String op){
        Integer p = OP_PRECEDENCE.get(op);
        return p != null ? p : PREC_ATOM;
    }

    static String opToSymbol(String op){
        String s = OP_TO_SYMBOL.get(op);
        return s != null ? s : op;
    }

    static String formatNum(double val){
        if(val == (long)val) return String.valueOf((long)val);
        return String.valueOf(val);
    }
}

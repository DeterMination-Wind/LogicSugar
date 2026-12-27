package logicsugar.assist.expr;

import logicsugar.assist.expr.ExprCompiler.Line;
import logicsugar.assist.expr.ExprCompiler.Node;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 表达式内建（intrinsic）展开点：表达式函数名 → 原版指令链的编译期扩展注册表。
 *
 * <p>数据子系统模块（数组批量运算、record、stack、queue…）把「表达式里的函数调用」展开为
 * 原版 {@code op}/{@code read}/{@code write}/{@code funccall} 链。展开发生在
 * {@link ExprCompiler} 的 AST → 指令链阶段（{@code compileNode(Call)} / {@code compileNode(Member)} /
 * 成员赋值路径），因此编辑器展开与 lower 阶段共用同一套语义。</p>
 *
 * <p><b>用户函数优先</b>：{@link #enterUserFunctions(Set)} 安装当前编译的用户函数名集合
 * （本地 funcdef + 库函数），被同名用户函数遮蔽的 intrinsic 名字不再展开（走普通
 * {@code funccall} 路径）。名字匹配大小写不敏感（与 ExprCompiler 的数学内置一致），
 * 但用户函数集合按不区分大小写判遮蔽。</p>
 *
 * <p><b>Provider 实现必须放在本包</b>：{@code Node}/{@code Line} 是
 * {@link ExprCompiler} 的包私有类型，其它包的实现类无法引用这些签名。</p>
 *
 * <p><b>展开结果约定</b>：{@code expandCall}/{@code readMember} 返回的行链，最后一行必须是
 * 写操作（{@code op}/{@code sensor}/{@code read}/{@code funccall}），其 dest 即表达式结果
 * 操作数——调用方（ExprCompiler）据此把结果接到外层表达式链上。{@code writeMember}
 * 返回完整语句链，无结果约定。返回 {@code null} 表示本 provider 不处理该调用
 * （调用方继续走原逻辑）；需要报编译错误时用 {@link Ctx#error(String)} 抛
 * {@link ExprCompiler.ParseException}。</p>
 */
public final class ExprIntrinsics{
    private ExprIntrinsics(){}

    /** 展开上下文：由 ExprCompiler 在编译现场提供。 */
    public interface Ctx{
        /** 追加指令行（顺序即执行顺序）。 */
        List<Line> ops();
        /** 编译子表达式，返回操作数名。 */
        String compile(Node node);
        /** 分配/复用临时变量。 */
        String temp(String... operands);
        /** 名字是否是某个已声明结构（数组/矩阵等）。 */
        boolean isDeclaredName(String name);
        /** 构造统一格式的编译错误（ExprCompiler.ParseException）。 */
        RuntimeException error(String message);
    }

    /** 一个数据结构的表达式扩展提供者。 */
    public interface Provider{
        /** 表达式函数名（小写规范名）。 */
        String[] callNames();
        /** 展开函数调用；null = 不处理（继续走用户函数/未知函数逻辑）。 */
        List<Line> expandCall(String name, List<Node> args, Ctx ctx);
        /** 记录变量等成员基底判定。 */
        boolean isMemberBase(Node base);
        /** 成员读；null = 不处理（退回 sensor 属性路径）。 */
        List<Line> readMember(Node base, String prop, Ctx ctx);
        /** 成员写；null = 不处理（退回普通赋值目标语义）。 */
        List<Line> writeMember(Node base, String prop, Node value, Ctx ctx);
        /** 该名字接受的实参个数；&lt;0 表示任意（默认）。按 arity 分派用。 */
        default int arity(String name){
            return -1;
        }
        /**
         * Whether a palette card should expose the intrinsic's return value.  The
         * expression path still has a temporary result for backwards compatibility;
         * this flag only describes the source-level operation card contract.
         */
        default boolean returnsValue(String name){
            return true;
        }
        /** 展开后会调用的注入函数名（analyze 阶段登记可达性/hoist 用；默认无）。 */
        default List<String> callees(String name, int argc){
            return Collections.emptyList();
        }
        /** 方法糖 receiver.method(args) 的接收者结构种类（stack/queue/deque/list/heap/bitset/chain…）；null = 不参与。 */
        default String kindOf(Node receiver){
            return null;
        }
        /** kind + 方法名 + 实参个数 → intrinsic 规范名；null = 该方法糖不支持。 */
        default String methodIntrinsic(String kind, String method, int argc){
            return null;
        }
        /** kind 的下标糖 intrinsic 名（如 list → lget）；null = 不支持。 */
        default String indexIntrinsic(String kind){
            return null;
        }
        /** kind 的下标写糖 intrinsic 名（如 list → vector_set、map → map_set）；null = 不支持。 */
        default String indexWriteIntrinsic(String target){
            return null;
        }
        /**
         * 该内存块是否是本 provider 的已声明结构（容器声明的内存块、span 的成员块…）。
         * 折叠链把「落在结构内存块上的 {@code read}」也算作链节点，这样 {@link #foldAt}
         * 才有机会把整段展开折回源代码卡片。默认 false：没有反向层的 provider 让这类 read
         * 留在链外——链里多一条折不回来的 read 只会让整条链一起放弃折叠。
         */
        default boolean declaresMemory(String memory){
            return false;
        }
        /**
         * 反向折叠：展开链里下标 {@code index} 处的行 + 它前面同属这段展开的行 → 源代码节点；
         * null = 本 provider 不认领。
         *
         * <p>通用规则能还原的展开（纯 {@code op} 链、数组/矩阵下标、span 寻址）不需要这个钩子；
         * 它存在的理由是那些「展开里带结构私有内存读或隐藏状态变量、通用规则解释不了」的
         * getter：容器 {@code s.top()} / {@code q.size()} / {@code d.back()} 这一类的多行展开，
         * 重开时唯一的还原途径就是编辑器折叠（多行卡片在保存文本里不带自描述标记），没有反向层
         * 就永久退化成裸指令，甚至被折成一条地址运算的临时变量卡。</p>
         *
         * <p>窗口以 {@code index} 结尾：{@code lines} 是从 {@code index} 往前数的行数（含
         * {@code index} 自身），{@code index} 之前那几行会被标记为已消费（它们只是展开的中间行），
         * {@code index} 这一行由节点取代。单行展开就是 {@code lines == 1}。实现方自己负责
         * 快速预筛（只有可疑的行才该去编译形状探针）。</p>
         *
         * <p>折回结果仍然要过 {@code ExprCompiler} 的重新编译比对门（见
         * {@code verifyArrayFold}）：形状没对上、或重编译指令流不同，一律保持原样。</p>
         */
        default Fold foldAt(List<Line> ops, int index){
            return null;
        }
    }

    /**
     * {@link Provider#foldAt} 的结果：还原出的源代码节点 + 该展开占用的行数。
     * {@code lines} 是从 {@code index} 往前数的窗口长度（含 {@code index} 行自身），调用方据此把
     * {@code [index - lines + 1, index]} 里除末行以外的整段标记为折叠已消费；节点里不应再引用
     * 这些行写出的临时变量（它们会随展开一起消失）。
     */
    public static final class Fold{
        final Node node;
        public final int lines;

        public Fold(Node node, int lines){
            this.node = node;
            this.lines = lines;
        }
    }

    /** analyze 阶段的 名字→结构种类 轻量声明表（由 SugarCompiler 安装；编辑器路径为空）。 */
    private static Map<String, String> declaredKinds = Collections.emptyMap();

    private static final List<Provider> providers = new ArrayList<>();
    private static Set<String> userFunctions = Collections.emptySet();

    /** 注册一个 provider（按实现类幂等，重复注册被忽略）。 */
    public static void register(Provider provider){
        if(provider == null) return;
        for(Provider existing : providers){
            if(existing == provider || existing.getClass() == provider.getClass()) return;
        }
        providers.add(provider);
    }

    /** All registered intrinsic call names (canonical casing, for autocomplete). */
    public static List<String> registeredCallNames(){
        List<String> out = new ArrayList<>();
        for(Provider provider : providers){
            String[] names = provider.callNames();
            if(names == null) continue;
            for(String n : names){
                if(n != null && !n.isEmpty()) out.add(n);
            }
        }
        return out;
    }

    /** 是否存在注册了该名字（不区分大小写、不考虑遮蔽）的 intrinsic。 */
    public static boolean isIntrinsic(String name){
        return name != null && providerFor(name) != null;
    }

    /** 该名字 + 实参个数在当前上下文中是否是可展开的 intrinsic（考虑用户函数遮蔽与 arity）。 */
    public static boolean isIntrinsicName(String name, int argc){
        return canonicalName(name, argc) != null;
    }

    /** intrinsic 的规范名（provider 注册时的大小写）；不可展开时返回 null。 */
    public static String canonicalName(String name, int argc){
        if(name == null || isUserFunction(name)) return null;
        return canonicalNameIgnoringUser(name, argc);
    }

    /** Intrinsic canonicalization for a fixed data-card root; deliberately ignores user shadowing. */
    private static String canonicalNameIgnoringUser(String name, int argc){
        if(name == null) return null;
        for(Provider provider : providers){
            String[] names = provider.callNames();
            if(names == null) continue;
            for(String candidate : names){
                if(candidate == null || !candidate.equalsIgnoreCase(name)) continue;
                int arity = provider.arity(candidate);
                if(arity < 0 || arity == argc) return candidate;
            }
        }
        return null;
    }

    /** 展开函数调用；null = 不是 intrinsic / 无 provider 处理。 */
    public static List<Line> tryExpandCall(String name, List<Node> args, Ctx ctx){
        int argc = args == null ? 0 : args.size();
        String canonical = canonicalName(name, argc);
        if(canonical == null) return null;
        for(Provider provider : providers){
            if(!hasCallName(provider, canonical)) continue;
            List<Line> lines = provider.expandCall(canonical, args, ctx);
            if(lines != null && !lines.isEmpty()) return lines;
        }
        return null;
    }

    /**
     * Expands a data-card operation as the root intrinsic, ignoring a same-named user
     * function.  Nested calls compiled through {@link Ctx#compile(Node)} retain the normal
     * user-function shadowing rules.
     */
    public static List<Line> tryExpandRootCall(String name, List<Node> args, Ctx ctx){
        int argc = args == null ? 0 : args.size();
        String canonical = canonicalNameIgnoringUser(name, argc);
        if(canonical == null) return null;
        for(Provider provider : providers){
            if(!hasCallName(provider, canonical)) continue;
            List<Line> lines = provider.expandCall(canonical, args, ctx);
            if(lines != null && !lines.isEmpty()) return lines;
        }
        return null;
    }

    /** 方法糖展开（s.top()、l.get(i)…）：遍历 provider，命中即返回行链；null = 不支持。 */
    public static List<Line> tryExpandMethod(Node receiver, String method, List<Node> args, Ctx ctx){
        if(receiver == null || method == null) return null;
        for(Provider provider : providers){
            String kind = provider.kindOf(receiver);
            if(kind == null) continue;
            String intrinsic = provider.methodIntrinsic(kind, method, args == null ? 0 : args.size());
            if(intrinsic == null) continue;
            List<Node> all = new ArrayList<>((args == null ? 0 : args.size()) + 1);
            all.add(receiver);
            if(args != null) all.addAll(args);
            List<Line> lines = provider.expandCall(intrinsic, all, ctx);
            if(lines != null && !lines.isEmpty()) return lines;
        }
        return null;
    }

    /** 只读下标糖展开（list[i]、bitset[i]、chain[i]）：命中即返回行链；null = 退回数组路径。 */
    public static List<Line> tryExpandIndex(Node receiver, Node index, Ctx ctx){
        if(receiver == null || index == null) return null;
        for(Provider provider : providers){
            String kind = provider.kindOf(receiver);
            if(kind == null) continue;
            String intrinsic = provider.indexIntrinsic(kind);
            if(intrinsic == null) continue;
            List<Node> all = new ArrayList<>(2);
            all.add(receiver);
            all.add(index);
            List<Line> lines = provider.expandCall(intrinsic, all, ctx);
            if(lines != null && !lines.isEmpty()) return lines;
        }
        return null;
    }

    /**
     * 该内存块是否属于某个 provider 的已声明结构（折叠链的 read 行判定用）。
     * 与 {@link #tryFoldAt} 成对：声明了内存的 provider 必须能给出反向折叠，
     * 否则那条 read 只会把整条链拖成「折不回来」。
     */
    public static boolean declaresMemory(String memory){
        if(memory == null || memory.isEmpty()) return false;
        for(Provider provider : providers){
            if(provider.declaresMemory(memory)) return true;
        }
        return false;
    }

    /**
     * 反向折叠：{@code ops} 里下标 {@code index} 处的行（及它前面同属这段展开的行）
     * → 源代码节点；null = 没有 provider 认领。结果做形状校验（窗口必须落在链内），
     * provider 实现不再各自判边界。
     */
    public static Fold tryFoldAt(List<Line> ops, int index){
        if(ops == null || index < 0 || index >= ops.size()) return null;
        for(Provider provider : providers){
            Fold fold = provider.foldAt(ops, index);
            if(fold == null || fold.node == null) continue;
            if(fold.lines < 1 || fold.lines > index + 1) continue;
            return fold;
        }
        return null;
    }

    /** 接收者是否为支持下标糖的已声明结构（赋值路径报错用；不编译）。 */
    public static boolean isIndexSugarBase(Node receiver){
        if(receiver == null) return false;
        for(Provider provider : providers){
            String kind = provider.kindOf(receiver);
            if(kind != null && provider.indexIntrinsic(kind) != null) return true;
        }
        return false;
    }

    /** 基底是否是某个 provider 的成员结构（record 变量等）。 */
    public static boolean isMemberBase(Node base){
        if(base == null) return false;
        for(Provider provider : providers){
            if(provider.isMemberBase(base)) return true;
        }
        return false;
    }

    /** 成员读展开；null = 不处理（退回 sensor 属性路径）。 */
    public static List<Line> tryReadMember(Node base, String prop, Ctx ctx){
        if(base == null || prop == null) return null;
        for(Provider provider : providers){
            if(!provider.isMemberBase(base)) continue;
            List<Line> lines = provider.readMember(base, prop, ctx);
            if(lines != null && !lines.isEmpty()) return lines;
        }
        return null;
    }

    /** 成员写展开；null = 不处理（退回普通赋值目标语义）。 */
    public static List<Line> tryWriteMember(Node base, String prop, Node value, Ctx ctx){
        if(base == null || prop == null) return null;
        for(Provider provider : providers){
            if(!provider.isMemberBase(base)) continue;
            List<Line> lines = provider.writeMember(base, prop, value, ctx);
            if(lines != null && !lines.isEmpty()) return lines;
        }
        return null;
    }

    /** 一次 intrinsic 展开会调用的注入函数名（可达性登记用）。 */
    public static List<String> calleesOf(String name, int argc){
        String canonical = canonicalName(name, argc);
        return calleesOfCanonical(canonical, argc);
    }

    /** Callee lookup for a fixed data-card root; ignores user-function shadowing. */
    public static List<String> calleesOfRoot(String name, int argc){
        return calleesOfCanonical(canonicalNameIgnoringUser(name, argc), argc);
    }

    private static List<String> calleesOfCanonical(String canonical, int argc){
        if(canonical == null) return Collections.emptyList();
        List<String> result = new ArrayList<>();
        for(Provider provider : providers){
            if(!hasCallName(provider, canonical)) continue;
            List<String> callees = provider.callees(canonical, argc);
            if(callees == null) continue;
            for(String callee : callees){
                if(callee != null && !callee.isEmpty() && !result.contains(callee)) result.add(callee);
            }
        }
        return result;
    }

    /** 全部已注册的 intrinsic 名字（编辑器函数名校验用）。 */
    public static Set<String> intrinsicNames(){
        Set<String> result = new LinkedHashSet<>();
        for(Provider provider : providers){
            String[] names = provider.callNames();
            if(names == null) continue;
            for(String name : names){
                if(name != null && !name.isEmpty()) result.add(name);
            }
        }
        return result;
    }

    /** 该变量名是否是当前声明种类表里的结构变量（record/stack/queue/...）。 */
    public static boolean hasDeclaredKind(String name){
        return name != null && declaredKinds.containsKey(name);
    }

    /** 安装 analyze 阶段的声明种类表（名字→结构种类），返回先前的表供恢复。 */
    public static Map<String, String> enterDeclaredKinds(Map<String, String> kinds){
        Map<String, String> previous = declaredKinds;
        declaredKinds = kinds == null ? Collections.emptyMap() : kinds;
        return previous;
    }

    /** 恢复 {@link #enterDeclaredKinds} 返回的表。 */
    public static void restoreDeclaredKinds(Map<String, String> previous){
        declaredKinds = previous == null ? Collections.emptyMap() : previous;
    }

    /** 方法糖解析：按 analyze 阶段的声明种类把 receiver.method(args) 解析成 intrinsic 名；null = 不处理。 */
    public static String resolveMethodIntrinsic(String receiverName, String method, int argc){
        String kind = receiverName == null ? null : declaredKinds.get(receiverName);
        if(kind == null) return null;
        for(Provider provider : providers){
            String intrinsic = provider.methodIntrinsic(kind, method, argc);
            if(intrinsic != null) return intrinsic;
        }
        return null;
    }

    /** 下标糖解析：按 analyze 阶段的声明种类把 receiver[index] 解析成 intrinsic 名；null = 不处理。 */
    public static String resolveIndexIntrinsic(String receiverName){
        String kind = receiverName == null ? null : declaredKinds.get(receiverName);
        if(kind == null) return null;
        for(Provider provider : providers){
            String intrinsic = provider.indexIntrinsic(kind);
            if(intrinsic != null) return intrinsic;
        }
        return null;
    }

    /**
     * 下标写糖解析：把 {@code target[index] = value} 的接收者解析成写操作 intrinsic 规范名
     * （如 {@code list} → {@code vector_set}、{@code map} → {@code map_set}、
     * {@code bitset} → {@code bitset_set}、{@code chain} → {@code chain_set}）。
     * 先查 analyze 阶段的 {@code declaredKinds}，缺失时回退到当前已激活模块注册表（{@link Provider#kindOf}）。
     */
    public static String resolveIndexWrite(String target){
        if(target == null || target.isEmpty()) return null;
        String kind = declaredKinds.get(target);
        if(kind != null){
            for(Provider provider : providers){
                String intrinsic = provider.indexWriteIntrinsic(kind);
                if(intrinsic != null) return intrinsic;
            }
        }
        ExprCompiler.Var receiver = new ExprCompiler.Var(target);
        for(Provider provider : providers){
            String activeKind = provider.kindOf(receiver);
            if(activeKind == null) continue;
            String intrinsic = provider.indexWriteIntrinsic(activeKind);
            if(intrinsic != null) return intrinsic;
        }
        return null;
    }

    /** 安装当前编译的用户函数名集合（遮蔽 intrinsic），返回先前的集合供恢复。 */
    public static Set<String> enterUserFunctions(Set<String> names){
        Set<String> previous = userFunctions;
        userFunctions = names == null ? Collections.emptySet() : names;
        return previous;
    }

    /** 恢复 {@link #enterUserFunctions} 返回的先前集合。 */
    public static void restoreUserFunctions(Set<String> previous){
        userFunctions = previous == null ? Collections.emptySet() : previous;
    }

    /** 清空全部 provider 与遮蔽上下文（仅供测试）。 */
    public static void clearProviders(){
        providers.clear();
        userFunctions = Collections.emptySet();
    }

    /**
     * 本地化文本：bundle 有键时用翻译（{@code {0}} 占位），否则用英文 fallback
     * （bundle 键由集成阶段统一补齐）。provider 抛错时用
     * {@code ctx.error(text("la.err.intrinsic_*", "English {0}", arg))}，与 ExprCompiler
     * 的 {@code la.err.*} 消息风格一致。
     */
    public static String text(String key, String fallback, Object... args){
        try{
            if(arc.Core.bundle != null){
                if(arc.Core.bundle.has(key)){
                    return args.length == 0 ? arc.Core.bundle.get(key) : arc.Core.bundle.format(key, args);
                }
                if(args.length > 0) return arc.Core.bundle.formatString(fallback, args);
            }
        }catch(Throwable ignored){
            // 无头环境（Core.bundle 未初始化）：退回原始 fallback
        }
        return fallback;
    }

    private static boolean isUserFunction(String name){
        if(userFunctions.isEmpty()) return false;
        if(userFunctions.contains(name)) return true;
        for(String user : userFunctions){
            if(user != null && user.equalsIgnoreCase(name)) return true;
        }
        return false;
    }

    private static Provider providerFor(String name){
        for(Provider provider : providers){
            if(hasCallName(provider, name)) return provider;
        }
        return null;
    }

    private static boolean hasCallName(Provider provider, String name){
        String[] names = provider.callNames();
        if(names == null) return false;
        for(String candidate : names){
            if(candidate != null && candidate.equalsIgnoreCase(name)) return true;
        }
        return false;
    }
}

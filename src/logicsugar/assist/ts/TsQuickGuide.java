package logicsugar.assist.ts;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Resolves a symbol under the cursor (e.g. {@code ucontrol}, {@code ucontrol.approach},
 * {@code array}, {@code workers}, {@code @thisx}, or a user-defined function/variable)
 * into a structured {@link GuideCard} for the right-hand Quick Guide side panel.
 * Pure Java / API-21 safe with no Arc UI dependencies.
 */
public final class TsQuickGuide{
    private TsQuickGuide(){}

    public static final class RelatedItem{
        public final String symbol;
        public final String namespace;
        public final String label;
        public final String gloss;

        public RelatedItem(String symbol, String namespace, String label, String gloss){
            this.symbol = symbol;
            this.namespace = namespace;
            this.label = label;
            this.gloss = gloss == null ? "" : gloss;
        }
    }

    public static final class GuideCard{
        public final String title;
        public final String gloss;
        public final String categoryBadge;
        public final String signature;
        public final String description;
        public final String exampleCode;
        public final String parentNamespace;
        public final String tutorialTopic;
        public final int definitionLine;
        public final List<RelatedItem> related = new ArrayList<>();

        public GuideCard(String title, String gloss, String categoryBadge, String signature,
                         String description, String exampleCode, String parentNamespace,
                         String tutorialTopic, int definitionLine){
            this.title = title;
            this.gloss = gloss == null ? "" : gloss;
            this.categoryBadge = categoryBadge == null ? "" : categoryBadge;
            this.signature = signature == null ? "" : signature;
            this.description = description == null ? "" : description;
            this.exampleCode = exampleCode == null ? "" : exampleCode;
            this.parentNamespace = parentNamespace;
            this.tutorialTopic = tutorialTopic;
            this.definitionLine = definitionLine;
        }
    }

    /** Resolves the symbol at {@code offset} inside {@code code}. Returns null if cursor is not on a symbol. */
    public static GuideCard resolveAt(String code, int offset, CodeLanguage lang, TsScopeIndex scope, boolean zh){
        if(code == null || code.isEmpty()) return null;
        int len = code.length();
        int pos = Math.max(0, Math.min(offset, len));
        if(pos == len && pos > 0) pos--;
        if(!isIdentChar(code.charAt(pos)) && pos > 0 && isIdentChar(code.charAt(pos - 1))){
            pos--;
        }
        if(!isIdentChar(code.charAt(pos))) return null;

        int start = pos;
        while(start > 0 && isIdentChar(code.charAt(start - 1))) start--;
        int end = pos + 1;
        while(end < len && isIdentChar(code.charAt(end))) end++;

        // Handle @ident-hyphen built-ins
        if(start > 0 && code.charAt(start - 1) == '@'){
            start--;
            while(end + 1 < len && code.charAt(end) == '-' && Character.isLetter(code.charAt(end + 1))){
                end++;
                while(end < len && isIdentChar(code.charAt(end))) end++;
            }
        }

        String word = code.substring(start, end);
        String ns = null;

        // Check if preceded by "<ns>." (e.g. clicking "approach" in "ucontrol.approach")
        int dot = start - 1;
        while(dot >= 0 && (code.charAt(dot) == ' ' || code.charAt(dot) == '\t')) dot--;
        if(dot >= 0 && code.charAt(dot) == '.'){
            int nsEnd = dot;
            while(nsEnd > 0 && (code.charAt(nsEnd - 1) == ' ' || code.charAt(nsEnd - 1) == '\t')) nsEnd--;
            int nsStart = nsEnd;
            while(nsStart > 0 && isIdentChar(code.charAt(nsStart - 1))) nsStart--;
            if(nsStart < nsEnd){
                ns = code.substring(nsStart, nsEnd);
            }
        }

        return resolveSymbol(word, ns, lang, scope, zh);
    }

    public static GuideCard resolveSymbol(String word, String namespace, CodeLanguage lang, TsScopeIndex scope, boolean zh){
        if(word == null || word.isEmpty()) return null;
        CodeLanguage l = lang == null ? CodeLanguage.TS : lang;

        // 1. Namespace.subcommand (e.g. ucontrol.approach, draw.rect, Math.sin)
        if(namespace != null && !namespace.isEmpty()){
            GuideCard sub = resolveSubcommand(namespace, word, l, zh);
            if(sub != null) return sub;
        }

        // 2. Namespace itself (e.g. clicking "ucontrol", "draw", "control", "ulocate", "Math")
        if(TsCatalog.isNamespace(word) || "Math".equals(word)){
            return buildNamespaceCard(word, l, zh);
        }

        // 3. Built-in @ variable
        if(word.startsWith("@")){
            return buildAtVarCard(word, l, zh);
        }

        // 4. Special LogicSugar data structures / concurrency / const constructs
        GuideCard sugar = buildSugarConstructCard(word, l, zh);
        if(sugar != null) return sugar;

        // 5. Top-level command (ubind, print, printfmt, read, write, etc.)
        TsCatalog.FunctionSpec fnSpec = TsCatalog.FUNCTIONS.get(word);
        if(fnSpec != null){
            return buildFunctionCard(word, fnSpec, l, zh);
        }

        // 6. Unqualified subcommand fallback (e.g. user clicked "approach" or "ore" directly)
        for(Map.Entry<String, Map<String, TsCatalog.SubcommandSpec>> nsEntry : TsCatalog.NAMESPACES.entrySet()){
            TsCatalog.SubcommandSpec spec = nsEntry.getValue().get(word);
            if(spec != null){
                return buildSubcommandCard(nsEntry.getKey(), word, spec, l, zh);
            }
        }
        TsCatalog.SubcommandSpec mathSpec = TsCatalog.MATH_FUNCTIONS.get(word);
        if(mathSpec != null){
            return buildSubcommandCard("Math", word, mathSpec, l, zh);
        }

        // 7. User-defined function or variable from TsScopeIndex
        if(scope != null){
            TsScopeIndex.Symbol fn = scope.getFunction(word);
            if(fn != null){
                String sig = (l == CodeLanguage.PYTHON ? "def " : (l == CodeLanguage.CPP ? "auto " : "function "))
                    + fn.name + (fn.signature != null ? fn.signature : "()");
                String desc = zh
                    ? ("当前程序第 " + fn.line + " 行定义的自定义函数（参数个数：" + Math.max(0, fn.arity) + "）。")
                    : ("User-defined function declared at line " + fn.line + " (" + Math.max(0, fn.arity) + " parameter(s)).");
                return new GuideCard(fn.name, zh ? "自定义函数" : "", zh ? "函数" : "Function",
                    sig, desc, "", null, "func", fn.line);
            }
            TsScopeIndex.Symbol vi = scope.getVariable(word);
            if(vi != null){
                boolean isConst = vi.kind == TsScopeIndex.SymbolKind.CONST;
                String desc = zh
                    ? ("当前程序第 " + vi.line + " 行声明的" + (isConst ? "常量" : "变量") + "（类型：" + vi.typeName + "）。")
                    : ("User " + (isConst ? "constant" : "variable") + " declared at line " + vi.line + " (type: " + vi.typeName + ").");
                return new GuideCard(vi.name, zh ? (isConst ? "常量" : "变量") : "",
                    zh ? (isConst ? "常量" : "变量") : (isConst ? "Const" : "Var"),
                    vi.name + ": " + vi.typeName, desc, "", null, null, vi.line);
            }
        }

        return null;
    }

    private static GuideCard resolveSubcommand(String ns, String sub, CodeLanguage lang, boolean zh){
        Map<String, TsCatalog.SubcommandSpec> subs = "Math".equals(ns) ? TsCatalog.MATH_FUNCTIONS : TsCatalog.subcommandsOf(ns);
        if(subs == null) return null;
        TsCatalog.SubcommandSpec spec = subs.get(sub);
        if(spec == null) return null;
        return buildSubcommandCard(ns, sub, spec, lang, zh);
    }

    private static GuideCard buildNamespaceCard(String ns, CodeLanguage lang, boolean zh){
        String gloss = zh ? TsZhGloss.lookup(new TsCompletionItem(ns, ns, "", "ns", "", TsCompletionItem.Kind.NAMESPACE, 0, 0, 0)) : "";
        String desc;
        String topic = null;
        if("ucontrol".equals(ns)){
            desc = zh
                ? "单位控制指令集。先通过 ubind(@poly) 或 unitfor 绑定单位，再调用 ucontrol.<子命令> 控制移动、采矿、建造、开火或物品搬运。"
                : "Unit control namespace. Bind a unit with ubind() or unitfor() first, then call ucontrol.<cmd> to move, mine, build, shoot, or transfer items.";
            topic = "unit";
        }else if("draw".equals(ns)){
            desc = zh
                ? "逻辑显示屏绘图指令集。所有绘图命令先写入缓冲区，最后必须调用 drawflush(display1) 才会刷新到显示屏上。"
                : "Logic display drawing namespace. Commands buffer until drawflush(display1) flushes them to a linked display.";
        }else if("control".equals(ns)){
            desc = zh
                ? "方块控制指令集。用于开关已链接建筑、控制炮台瞄准/开火或修改分类器/工厂配置。"
                : "Building control namespace. Enable/disable linked buildings, aim/shoot turrets, or change block config.";
        }else if("ulocate".equals(ns)){
            desc = zh
                ? "单位定位指令集。使用已绑定单位搜索矿脉、敌我建筑、刷新点或受损建筑，返回多值元组（支持解构赋值）。"
                : "Unit locator namespace. Uses the bound unit to locate ores, buildings, spawn points, or damaged blocks; returns a tuple.";
            topic = "unit";
        }else if("Math".equals(ns)){
            desc = zh
                ? "数学运算函数库。编译为 Mindustry 原生 op 数学指令（sin/cos/floor/ceil/sqrt/abs/min/max/angle/len 等）。"
                : "Math intrinsic namespace compiled directly to native Mindustry op instructions (sin, cos, floor, sqrt, abs, min, max, angle, len, etc.).";
            topic = "expr";
        }else{
            desc = zh
                ? (ns + " 命名空间，点击下方任意子命令可查看详细参数与示例。")
                : (ns + " namespace. Click any subcommand below to view parameters and examples.");
        }

        String example = buildNamespaceExample(ns, lang);
        GuideCard card = new GuideCard(ns, gloss, zh ? "命名空间" : "Namespace",
            ns + ".<subcommand>(...)", desc, example, null, topic, 0);

        Map<String, TsCatalog.SubcommandSpec> subs = "Math".equals(ns) ? TsCatalog.MATH_FUNCTIONS : TsCatalog.subcommandsOf(ns);
        if(subs != null){
            for(Map.Entry<String, TsCatalog.SubcommandSpec> e : subs.entrySet()){
                String subName = e.getKey();
                String retTag = returnTagOf(e.getValue().outParams);
                String subGloss = zh ? TsZhGloss.lookup(new TsCompletionItem(subName, subName, "", retTag, "", TsCompletionItem.Kind.SUBCOMMAND, 0, 0, 0)) : "";
                card.related.add(new RelatedItem(subName, ns, ns + "." + subName, subGloss));
            }
        }
        return card;
    }

    private static GuideCard buildSubcommandCard(String ns, String name, TsCatalog.SubcommandSpec spec, CodeLanguage lang, boolean zh){
        String fullTitle = ns + "." + name;
        String retTag = returnTagOf(spec.outParams);
        String gloss = zh ? TsZhGloss.lookup(new TsCompletionItem(name, name, "", retTag, spec.detail, TsCompletionItem.Kind.SUBCOMMAND, 0, 0, 0)) : "";
        String sig = ns + "." + name + spec.signature();
        String desc;
        if(zh){
            String zhDetail = TsZhGloss.detail(new TsCompletionItem(name, name, name + spec.signature(), retTag, spec.detail, TsCompletionItem.Kind.SUBCOMMAND, 0, 0, 0));
            int dash = zhDetail.indexOf(" — ");
            desc = dash >= 0 ? zhDetail.substring(dash + 3) : zhDetail;
        }else{
            desc = spec.detail != null ? spec.detail : "";
        }

        String example = buildCallExample(ns, name, spec.inParams, spec.outParams, lang);
        String topic = ("ucontrol".equals(ns) || "ulocate".equals(ns)) ? "unit" : ("Math".equals(ns) ? "expr" : null);

        GuideCard card = new GuideCard(fullTitle, gloss,
            (zh ? "子命令" : "Subcommand") + " · " + retTag,
            sig, desc, example, ns, topic, 0);

        Map<String, TsCatalog.SubcommandSpec> subs = "Math".equals(ns) ? TsCatalog.MATH_FUNCTIONS : TsCatalog.subcommandsOf(ns);
        if(subs != null){
            int count = 0;
            for(Map.Entry<String, TsCatalog.SubcommandSpec> e : subs.entrySet()){
                if(e.getKey().equals(name)) continue;
                if(count++ >= 8) break;
                String sg = zh ? TsZhGloss.lookup(new TsCompletionItem(e.getKey(), e.getKey(), "", returnTagOf(e.getValue().outParams), "", TsCompletionItem.Kind.SUBCOMMAND, 0, 0, 0)) : "";
                card.related.add(new RelatedItem(e.getKey(), ns, e.getKey(), sg));
            }
        }
        return card;
    }

    private static GuideCard buildFunctionCard(String name, TsCatalog.FunctionSpec spec, CodeLanguage lang, boolean zh){
        String retTag = returnTagOf(spec.outParams);
        String gloss = zh ? TsZhGloss.lookup(new TsCompletionItem(name, name, "", retTag, spec.detail, TsCompletionItem.Kind.COMMAND, 0, 0, 0)) : "";
        String sig = name + spec.signature();
        String desc;
        if(zh){
            String zhDetail = TsZhGloss.detail(new TsCompletionItem(name, name, sig, retTag, spec.detail, TsCompletionItem.Kind.COMMAND, 0, 0, 0));
            int dash = zhDetail.indexOf(" — ");
            desc = dash >= 0 ? zhDetail.substring(dash + 3) : zhDetail;
        }else{
            desc = spec.detail != null ? spec.detail : "";
        }
        String example = buildCallExample(null, name, spec.inParams, spec.outParams, lang);
        String topic = "ubind".equals(name) ? "unit" : ("printfmt".equals(name) ? "expr" : null);
        return new GuideCard(name, gloss, (zh ? "指令" : "Command") + " · " + retTag,
            sig, desc, example, null, topic, 0);
    }

    private static GuideCard buildAtVarCard(String atVar, CodeLanguage lang, boolean zh){
        String gloss = zh ? TsZhGloss.lookup(new TsCompletionItem(atVar, atVar, "", "const", "", TsCompletionItem.Kind.AT_VAR, 0, 0, 0)) : "";
        boolean writable = !TsCatalog.isReadonlyAtVar(atVar);
        String desc = zh
            ? (writable ? "可写内置程序计数器：赋值可直接改变下一条执行指令位置（请谨慎使用）。"
                : "Mindustry 只读内置变量 / 内容常量，不能作为赋值左值写入。")
            : (writable ? "Writable built-in program counter. Assigning jumps execution (use with care)."
                : "Read-only Mindustry built-in variable or content constant. Cannot be assigned to.");
        String ex = lang == CodeLanguage.PYTHON
            ? ("val = " + atVar)
            : (lang == CodeLanguage.CPP ? ("auto val = " + atVar + ";") : ("let val = " + atVar + ";"));
        return new GuideCard(atVar, gloss, zh ? "内置常量" : "Built-in",
            atVar + (writable ? " (read/write)" : " (read-only)"), desc, ex, null, null, 0);
    }

    private static GuideCard buildSugarConstructCard(String word, CodeLanguage lang, boolean zh){
        if("array".equals(word) || "matrix".equals(word) || "stack".equals(word) || "queue".equals(word)
            || "deque".equals(word) || "bitset".equals(word) || "map".equals(word) || "uset".equals(word)
            || "list".equals(word) || "heap".equals(word) || "chain".equals(word) || "span".equals(word) || "record".equals(word)){
            String ex;
            if("record".equals(word)){
                ex = lang == CodeLanguage.PYTHON ? "p = record(\"hp, x, y\")"
                    : (lang == CodeLanguage.CPP ? "auto p = record(\"hp, x, y\");" : "let p = record(\"hp, x, y\");");
            }else if("span".equals(word)){
                ex = lang == CodeLanguage.PYTHON ? "mem = span(\"cell1, cell2\")"
                    : (lang == CodeLanguage.CPP ? "auto mem = span(\"cell1, cell2\");" : "let mem = span(\"cell1, cell2\");");
            }else if("matrix".equals(word)){
                ex = lang == CodeLanguage.PYTHON ? "m = matrix(cell1, 0, 4, 4)"
                    : (lang == CodeLanguage.CPP ? "auto m = matrix<cell1>(0, 4, 4);" : "let m = matrix<cell1>(0, 4, 4);");
            }else{
                ex = lang == CodeLanguage.PYTHON ? ("buf = " + word + "(cell1, 0, 16)")
                    : (lang == CodeLanguage.CPP ? ("auto buf = " + word + "<cell1>(0, 16);") : ("let buf = " + word + "<cell1>(0, 16);"));
            }
            String desc = zh
                ? "LogicSugar 编译期数据结构声明（零运行时指令），将内存块区间映射为结构化容器并生成对应读写指令。"
                : "LogicSugar compile-time data structure declaration (0 runtime instructions). Maps a memory range into structured container operations.";
            return new GuideCard(word, zh ? "数据结构声明" : "", zh ? "容器声明" : "Data Decl",
                word + "<memory>(base, size)", desc, ex, null, word, 0);
        }

        if("workers".equals(word) || "shared".equals(word) || "pfor".equals(word) || "worker".equals(word) || "offload".equals(word) || "co_await".equals(word) || "await".equals(word)){
            String ex;
            if(lang == CodeLanguage.PYTHON){
                ex = "pool = workers(\"processor1 + processor2\")\ntotal = shared(cell1, 0)\nfor k in pfor(0, 8, pool):\n  total = total + k";
            }else if(lang == CodeLanguage.CPP){
                ex = "auto pool = workers(\"processor1 + processor2\");\nauto total = shared<cell1>(0);\nfor (auto k : pfor(0, 8, pool)) {\n  total = total + k;\n}";
            }else{
                ex = "let pool = workers(\"processor1 + processor2\");\nlet total = shared<cell1>(0);\nfor (let k of pfor(0, 8, pool)) {\n  total = total + k;\n}";
            }
            String desc = zh
                ? "多处理器并发指令：保存主处理器时自动为已链接的工作处理器编译并部署内核。注意 pfor / offload 内共享变量必须绑定内存块（如 cell1）。"
                : "Multi-processor concurrency construct. Automatically compiles and deploys worker kernels on save. Use memory-backed shared variables inside pfor/offload.";
            return new GuideCard(word, zh ? "多处理器并发" : "", zh ? "并发" : "Concurrency",
                word, desc, ex, null, "multithread", 0);
        }

        if("unitfor".equals(word)){
            String ex = lang == CodeLanguage.PYTHON
                ? "for u in unitfor(@poly, 4):\n  ucontrol.approach(@thisx, @thisy, 8)"
                : (lang == CodeLanguage.CPP
                    ? "for (auto u : unitfor(@poly, 4)) {\n  ucontrol.approach(@thisx, @thisy, 8);\n}"
                    : "for (const u of unitfor(@poly, 4)) {\n  ucontrol.approach(@thisx, @thisy, 8);\n}");
            String desc = zh
                ? "按单位类型与最大认领数量自动轮询并绑定单位，适合批量控制同类型单位采矿、建筑或巡逻。"
                : "Iterates and binds up to N units of the given type automatically via unit flags.";
            return new GuideCard("unitfor", zh ? "单位循环" : "", zh ? "单位控制" : "Unit Control",
                "unitfor(type, count)", desc, ex, null, "unit", 0);
        }

        if("const".equals(word) || "constexpr".equals(word) || "Final".equals(word)){
            String ex = lang == CodeLanguage.PYTHON
                ? "MAX_HP: Final = 500"
                : (lang == CodeLanguage.CPP ? "constexpr auto MAX_HP = 500;" : "const MAX_HP = 500;");
            String desc = zh
                ? "编译期常量声明（0 运行时指令）。编译时直接内联替换为字面量，不可在后续代码中重新赋值。"
                : "Compile-time constant (0 runtime instructions). Inlined directly into expressions at compile time; cannot be reassigned.";
            return new GuideCard(word, zh ? "编译期常量" : "", zh ? "常量" : "Constant",
                ex, desc, ex, null, "expr", 0);
        }

        return null;
    }

    private static String returnTagOf(String[] outParams){
        if(outParams == null || outParams.length == 0) return "void";
        if(outParams.length == 1) return "val";
        return "tuple";
    }

    private static String buildNamespaceExample(String ns, CodeLanguage lang){
        String semi = lang == CodeLanguage.PYTHON ? "" : ";";
        if("ucontrol".equals(ns)) return "ubind(@poly)" + semi + "\nucontrol.approach(@thisx, @thisy, 8)" + semi;
        if("draw".equals(ns)) return "draw.clear(0, 0, 0)" + semi + "\ndraw.rect(0, 0, 20, 20)" + semi + "\ndrawflush(display1)" + semi;
        if("control".equals(ns)) return "control.enabled(conveyor1, 1)" + semi;
        if("ulocate".equals(ns)){
            if(lang == CodeLanguage.PYTHON) return "ox, oy, found = ulocate.ore(@copper)";
            if(lang == CodeLanguage.CPP) return "auto [ox, oy, found] = ulocate.ore(@copper);";
            return "[ox, oy, found] = ulocate.ore(@copper);";
        }
        if("Math".equals(ns)){
            if(lang == CodeLanguage.PYTHON) return "d = Math.len(dx, dy)";
            if(lang == CodeLanguage.CPP) return "auto d = Math.len(dx, dy);";
            return "let d = Math.len(dx, dy);";
        }
        return ns + ".(...)" + semi;
    }

    private static String buildCallExample(String ns, String name, String[] inParams, String[] outParams, CodeLanguage lang){
        String semi = lang == CodeLanguage.PYTHON ? "" : ";";
        StringBuilder args = new StringBuilder();
        if(inParams != null){
            for(int i = 0; i < inParams.length; i++){
                if(i > 0) args.append(", ");
                args.append(inParams[i]);
            }
        }
        String call = (ns != null ? ns + "." : "") + name + "(" + args + ")";
        if(outParams != null && outParams.length > 1){
            StringBuilder lhs = new StringBuilder();
            for(int i = 0; i < outParams.length; i++){
                if(i > 0) lhs.append(", ");
                lhs.append(outParams[i]);
            }
            if(lang == CodeLanguage.PYTHON) return lhs + " = " + call;
            if(lang == CodeLanguage.CPP) return "auto [" + lhs + "] = " + call + ";";
            return "[" + lhs + "] = " + call + ";";
        }
        if(outParams != null && outParams.length == 1){
            if(lang == CodeLanguage.PYTHON) return outParams[0] + " = " + call;
            if(lang == CodeLanguage.CPP) return "auto " + outParams[0] + " = " + call + ";";
            return "let " + outParams[0] + " = " + call + ";";
        }
        return call + semi;
    }

    private static boolean isIdentChar(char c){
        return Character.isLetterOrDigit(c) || c == '_';
    }
}

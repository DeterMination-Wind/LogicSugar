package logicsugar.assist.ts;

import arc.Core;

import java.util.HashMap;
import java.util.Map;

/**
 * Context-aware quick guide resolver for Ctrl+Left-Click right-side guide panel in Code View.
 * Provides dedicated syntax, explanation, runnable example, and pitfalls tailored to
 * TypeScript, C++, and Python styles (with Chinese and English localization).
 */
public final class TsCodeGuideCatalog{
    private TsCodeGuideCatalog(){}

    public static final class GuideDoc{
        public final String symbol;
        public final String title;
        public final String badge;
        public final String syntax;
        public final String summary;
        public final String example;
        public final String pitfall;
        public final String tutorialTopic;

        public GuideDoc(String symbol, String title, String badge, String syntax,
                        String summary, String example, String pitfall, String tutorialTopic){
            this.symbol = symbol;
            this.title = title;
            this.badge = badge;
            this.syntax = syntax;
            this.summary = summary;
            this.example = example;
            this.pitfall = pitfall;
            this.tutorialTopic = tutorialTopic;
        }
    }

    public static boolean isChinese(){
        if(Core.bundle != null && Core.bundle.getLocale() != null){
            if("zh".equalsIgnoreCase(Core.bundle.getLocale().getLanguage())) return true;
        }
        if(Core.settings != null){
            String loc = Core.settings.getString("locale", "");
            if(loc != null && loc.startsWith("zh")) return true;
        }
        return false;
    }

    /** Extracts the identifier, @var, or dotted ns.member expression under cursorOffset. */
    public static String extractSymbolAt(String text, int offset){
        if(text == null || text.isEmpty()) return "";
        int len = text.length();
        int pos = Math.max(0, Math.min(offset, len - 1));
        if(!isSymChar(text, pos) && pos > 0 && isSymChar(text, pos - 1)){
            pos--;
        }
        if(!isSymChar(text, pos)) return "";
        int start = pos;
        while(start > 0 && isSymChar(text, start - 1)) start--;
        int end = pos + 1;
        while(end < len && isSymChar(text, end)) end++;
        String sym = text.substring(start, end);
        while(sym.startsWith(".") || sym.startsWith(":")) sym = sym.substring(1);
        while(sym.endsWith(".") || sym.endsWith(":")) sym = sym.substring(0, sym.length() - 1);
        return sym;
    }

    private static boolean isSymChar(String text, int idx){
        char c = text.charAt(idx);
        if(Character.isLetterOrDigit(c) || c == '_' || c == '.' || c == '@') return true;
        if(c == ':'){
            return (idx + 1 < text.length() && text.charAt(idx + 1) == ':')
                || (idx > 0 && text.charAt(idx - 1) == ':');
        }
        if(c == '-'){
            int k = idx - 1;
            while(k >= 0 && (Character.isLetterOrDigit(text.charAt(k)) || text.charAt(k) == '_' || text.charAt(k) == '-')) k--;
            return k >= 0 && text.charAt(k) == '@';
        }
        return false;
    }

    /** Resolves a language-aware right-side guide doc for the clicked symbol. */
    public static GuideDoc resolve(String rawSymbol, CodeLanguage lang){
        CodeLanguage l = lang == null ? CodeLanguage.TS : lang;
        boolean zh = isChinese();
        String sym = rawSymbol == null ? "" : rawSymbol.trim();
        if(sym.contains("::")){
            sym = sym.replace("::", ".");
        }

        // 1. Dotted namespace.subcommand (ucontrol.approach, draw.rect, control.enabled, ulocate.ore, Math.floor)
        //    or unitpool/flaglayout method calls (squad.bind, squad.syncTo, wf.pack, wf.extract, etc.)
        int dot = sym.indexOf('.');
        if(dot > 0 && dot < sym.length() - 1){
            String ns = sym.substring(0, dot);
            String sub = sym.substring(dot + 1);
            GuideDoc nsDoc = resolveNamespaceMember(ns, sub, l, zh);
            if(nsDoc != null) return nsDoc;
            GuideDoc upDoc = resolveUnitPoolOrLayoutMethod(ns, sub, l, zh);
            if(upDoc != null) return upDoc;
        }

        // 2. Language-specific / Sugar constructs (const, array..record, workers, shared, pfor, worker, offload, await, etc.)
        GuideDoc construct = resolveConstruct(sym, l, zh);
        if(construct != null) return construct;

        // 3. Top-level namespace itself (ucontrol, draw, control, ulocate, Math)
        if(TsCatalog.isNamespace(sym)){
            return resolveNamespaceOverview(sym, l, zh);
        }

        // 4. Built-in top-level command (ubind, print, printfmt, radar, sensor, read, write, etc.)
        TsCatalog.FunctionSpec cmd = TsCatalog.FUNCTIONS.get(sym);
        if(cmd != null){
            return resolveBuiltinCommand(cmd, l, zh);
        }

        // 5. @ built-in variable
        if(sym.startsWith("@")){
            String gloss = TsZhGloss.lookup(new TsCompletionItem(sym, sym, "", "var", "", TsCompletionItem.Kind.AT_VAR, 0, 0, 0));
            String title = zh && !gloss.isEmpty() ? sym + " — " + gloss : sym;
            String summary = zh
                ? "Mindustry 内置只读变量或内容常量。可直接参与运算、条件判断、sensor 属性读取或 ubind 单位绑定。"
                : "Mindustry built-in read-only variable or content constant. Use in expressions, conditions, sensor(), or ubind().";
            String ex = l == CodeLanguage.PYTHON
                ? "val = " + sym + "\nprint(val)\nprintflush(message1)"
                : (l == CodeLanguage.CPP ? "auto val = " + sym + ";\nprint(val);\nprintflush(message1);" : "let val = " + sym + ";\nprint(val);\nprintflush(message1);");
            String pit = zh ? "内置 @ 变量为只读，不能直接赋值写入。" : "Built-in @ variables are read-only and cannot be assigned to.";
            return new GuideDoc(sym, title, l.displayName, sym, summary, ex, pit, "codeview");
        }

        // 6. Fallback: current language overview cheat-sheet
        return languageOverview(l, zh);
    }

    private static GuideDoc resolveNamespaceMember(String ns, String sub, CodeLanguage l, boolean zh){
        Map<String, TsCatalog.SubcommandSpec> map = TsCatalog.subcommandsOf(ns);
        TsCatalog.SubcommandSpec spec = map != null ? map.get(sub) : null;
        if(spec == null) return null;

        String full = ns + "." + sub;
        String callPrefix = l == CodeLanguage.CPP && "Math".equals(ns) ? "std::" + sub : full;
        String paramHint = joinParams(spec.inParams);
        String retType = spec.outParams.length == 0 ? "void" : (spec.outParams.length == 1 ? "any" : "tuple");
        String sig = callPrefix + "(" + paramHint + ")";
        TsCompletionItem tmpItem = new TsCompletionItem(sub, sub, "", retType, spec.detail, TsCompletionItem.Kind.SUBCOMMAND, 0, 0, 0);
        String gloss = TsZhGloss.lookup(tmpItem);
        String detail = zh ? TsZhGloss.detail(tmpItem) : spec.detail;
        String title = zh && !gloss.isEmpty() ? full + " — " + gloss : full;

        String semi = l == CodeLanguage.PYTHON ? "" : ";";
        String ex;
        if(spec.outParams.length > 1){
            String outs = joinParams(spec.outParams);
            if(l == CodeLanguage.PYTHON){
                ex = outs + " = " + callPrefix + "(" + sampleArgs(paramHint, l) + ")";
            }else if(l == CodeLanguage.CPP){
                ex = "auto [" + outs + "] = " + callPrefix + "(" + sampleArgs(paramHint, l) + ");";
            }else{
                ex = "[" + outs + "] = " + callPrefix + "(" + sampleArgs(paramHint, l) + ");";
            }
        }else if(spec.outParams.length == 1){
            String decl = l == CodeLanguage.PYTHON ? "res = " : (l == CodeLanguage.CPP ? "auto res = " : "let res = ");
            ex = decl + callPrefix + "(" + sampleArgs(paramHint, l) + ")" + semi;
        }else{
            ex = callPrefix + "(" + sampleArgs(paramHint, l) + ")" + semi;
        }

        String pit = "ucontrol".equals(ns)
            ? (zh ? "调用 ucontrol 前需先通过 ubind(@poly) 或 unitfor 绑定单位。" : "Bind a unit with ubind(@poly) or unitfor before calling ucontrol.")
            : ("draw".equals(ns)
                ? (zh ? "draw 指令绘制在缓冲区，末尾必须调用 drawflush(display1) 才会显示到屏幕上。" : "Draw calls buffer until you call drawflush(display1).")
                : (zh ? "对应 Mindustry 原版 " + ns + " " + sub + " 指令，编译零额外开销。" : "Maps directly to vanilla mlog `" + ns + " " + sub + "`."));
        return new GuideDoc(full, title, l.displayName + " · " + retType, sig, detail, ex, pit, "codeview");
    }

    private static GuideDoc resolveNamespaceOverview(String ns, CodeLanguage l, boolean zh){
        String gloss = TsZhGloss.lookup(new TsCompletionItem(ns, ns, "", "ns", "", TsCompletionItem.Kind.NAMESPACE, 0, 0, 0));
        String title = zh && !gloss.isEmpty() ? ns + " — " + gloss : ns;
        String semi = l == CodeLanguage.PYTHON ? "" : ";";
        String summary, ex, pit;
        if("ucontrol".equals(ns)){
            summary = zh ? "单位控制命名空间：移动、靠近、攻击、采矿、建造、装卸物品与寻路。键入 ucontrol. 查看全部子命令。" : "Unit control namespace: move, approach, target, mine, build, item transfer, and pathfinding. Type `ucontrol.` for all members.";
            ex = "ubind(@poly)" + semi + "\nucontrol.approach(@thisx, @thisy, 8)" + semi;
            pit = zh ? "单台处理器同时只操作当前 @unit，多单位循环请搭配 unitfor。" : "Operates on current @unit; pair with unitfor to control multiple units.";
        }else if("draw".equals(ns)){
            summary = zh ? "逻辑显示屏绘图命名空间：清屏、设色、画线、矩形、多边形与贴图。键入 draw. 查看全部子命令。" : "Logic display drawing namespace: clear, color, line, rect, poly, image. Type `draw.` for all members.";
            ex = "draw.clear(16, 18, 24)" + semi + "\ndraw.color(255, 211, 127, 255)" + semi + "\ndraw.rect(10, 10, 40, 40)" + semi + "\ndrawflush(display1)" + semi;
            pit = zh ? "别忘了末尾加 drawflush(display1)，否则画面不会刷新。" : "Always end with drawflush(display1) to commit the frame.";
        }else if("ulocate".equals(ns)){
            summary = zh ? "单位定位命名空间：搜索矿脉、建筑、刷怪点与受损建筑，支持多返回值解构。" : "Unit locate namespace: find ore, buildings, spawn, or damaged structures with tuple destructuring.";
            ex = l == CodeLanguage.PYTHON
                ? "ox, oy, found = ulocate.ore(@copper)"
                : (l == CodeLanguage.CPP ? "auto [ox, oy, found] = ulocate.ore(@copper);" : "[ox, oy, found] = ulocate.ore(@copper);");
            pit = zh ? "查找前需先绑定一个单位（ubind）。" : "Requires a bound unit via ubind() first.";
        }else if("control".equals(ns)){
            summary = zh ? "建筑控制命名空间：开关建筑、设置炮台瞄准、修改配置与颜色。" : "Building control namespace: enabled, shoot, shootp, config, and color.";
            ex = "control.enabled(conveyor1, 1)" + semi;
            pit = zh ? "目标建筑必须已链接到当前处理器。" : "Target building must be linked to this processor.";
        }else if("Math".equals(ns) || "std".equals(ns)){
            summary = zh ? "数学函数命名空间：floor、ceil、abs、sqrt、sin、cos、min、max、len、angle 等。" : "Math functions: floor, ceil, abs, sqrt, sin, cos, min, max, len, angle, etc.";
            ex = l == CodeLanguage.PYTHON ? "d = Math.floor(Math.len(dx, dy))"
                : (l == CodeLanguage.CPP ? "auto d = std::floor(Math.len(dx, dy));" : "let d = Math.floor(Math.len(dx, dy));");
            pit = zh ? "角度函数（sin/cos/angle）沿用 Mindustry 原版角度制（0..360°）。" : "Trigonometric ops use degrees (0..360), matching vanilla Mindustry.";
        }else{
            java.util.List<TsCatalog.SubcommandSpec> subs = new java.util.ArrayList<>(TsCatalog.subcommandsOf(ns).values());
            StringBuilder subNames = new StringBuilder();
            for(int i = 0; i < Math.min(subs.size(), 8); i++){
                if(i > 0) subNames.append(", ");
                subNames.append(subs.get(i).name);
            }
            if(subs.size() > 8) subNames.append("...");
            String firstSub = subs.isEmpty() ? "op" : subs.get(0).name;
            summary = (zh ? "提供 " + ns + " 相关的逻辑子命令：" : "Subcommands under " + ns + ": ") + subNames;
            ex = ns + "." + firstSub + "()" + semi;
            pit = zh ? "输入 " + ns + ". 可触发补全查看全部子命令；部分世界处理器指令需特权处理器。"
                : "Type " + ns + ". for autocomplete; world-processor ops require a privileged processor.";
        }
        return new GuideDoc(ns, title, l.displayName + " · ns", ns + ".<subcommand>(...)", summary, ex, pit, "codeview");
    }

    private static GuideDoc resolveBuiltinCommand(TsCatalog.FunctionSpec cmd, CodeLanguage l, boolean zh){
        String paramHint = joinParams(cmd.inParams);
        String retType = cmd.outParams.length == 0 ? "void" : (cmd.outParams.length == 1 ? "any" : "tuple");
        String gloss = TsZhGloss.lookup(new TsCompletionItem(cmd.name, cmd.name, "", retType, "", TsCompletionItem.Kind.COMMAND, 0, 0, 0));
        String title = zh && !gloss.isEmpty() ? cmd.name + " — " + gloss : cmd.name;
        String detail = zh ? TsZhGloss.detail(new TsCompletionItem(cmd.name, cmd.name, "", retType, cmd.detail, TsCompletionItem.Kind.COMMAND, 0, 0, 0)) : cmd.detail;
        String semi = l == CodeLanguage.PYTHON ? "" : ";";
        String sig = cmd.name + "(" + paramHint + ")";
        String ex = cmd.outParams.length == 0
            ? cmd.name + "(" + sampleArgs(paramHint, l) + ")" + semi
            : (l == CodeLanguage.PYTHON ? "res = " : (l == CodeLanguage.CPP ? "auto res = " : "let res = "))
                + cmd.name + "(" + sampleArgs(paramHint, l) + ")" + semi;
        String pit = "printfmt".equals(cmd.name)
            ? (zh ? "编译期拆分为多条原版 print，零运行时代价；字面量花括号请写 {{ 和 }}。" : "Expands at compile time into vanilla print instructions; escape literal braces as {{ and }}.")
            : (zh ? "原版兼容指令，可直接与积木模式无损互转。" : "Vanilla-compatible statement that round-trips cleanly with Blocks Mode.");
        return new GuideDoc(cmd.name, title, l.displayName + " · " + retType, sig, detail, ex, pit, "codeview");
    }

    private static GuideDoc resolveConstruct(String sym, CodeLanguage l, boolean zh){
        // Const / constexpr / Final
        if("const".equals(sym) || "constexpr".equals(sym) || "Final".equals(sym)){
            String syn = l == CodeLanguage.PYTHON ? "MAX_HP: Final = 500"
                : (l == CodeLanguage.CPP ? "constexpr auto MAX_HP = 500;" : "const MAX_HP = 500;");
            return new GuideDoc(sym, zh ? "编译期常量 (const)" : "Compile-time Constant (const)", l.displayName + " · const", syn,
                zh ? "声明零运行时开销的编译期常量，编译时直接内联到表达式与条件中，不占用指令预算。"
                   : "Declares a zero-cost compile-time constant inlined directly into expressions and conditions.",
                syn,
                zh ? "不能在后续代码中给常量重新赋值。" : "Constants cannot be reassigned after declaration.",
                "expr");
        }
        // Data structures: array, matrix, stack, queue, deque, bitset, map, uset, list, heap, chain, span, record
        if(isDataContainer(sym)){
            String syn, ex;
            if("span".equals(sym)){
                syn = l == CodeLanguage.PYTHON ? "big = span(\"cell1 + cell2\")"
                    : (l == CodeLanguage.CPP ? "auto big = span(\"cell1 + cell2\");" : "let big = span(\"cell1 + cell2\");");
                ex = syn;
            }else if("record".equals(sym)){
                syn = l == CodeLanguage.PYTHON ? "unit = record(\"hp, x, y\")"
                    : (l == CodeLanguage.CPP ? "auto unit = record(\"hp, x, y\");" : "let unit = record(\"hp, x, y\");");
                ex = syn;
            }else if("matrix".equals(sym)){
                syn = l == CodeLanguage.PYTHON ? "grid = matrix(cell1, 0, 4, 4)"
                    : (l == CodeLanguage.CPP ? "auto grid = matrix<cell1>(0, 4, 4);" : "let grid = matrix<cell1>(0, 4, 4);");
                ex = syn;
            }else{
                syn = l == CodeLanguage.PYTHON ? "buf = " + sym + "(cell1, 0, 16)"
                    : (l == CodeLanguage.CPP ? "auto buf = " + sym + "<cell1>(0, 16);" : "let buf = " + sym + "<cell1>(0, 16);");
                ex = syn;
            }
            return new GuideDoc(sym, zh ? "数据结构声明：" + sym : "Data Container: " + sym, l.displayName + " · data", syn,
                zh ? "编译期内存布局元数据，本身产出 0 条 mlog 指令；TS/C++ 用尖括号 <cell1> 绑定内存块，Python 用首参传入内存块。"
                   : "Compile-time memory layout metadata (0 mlog instructions). TS/C++ bind memory via `<cell1>`, Python passes memory as the first argument.",
                ex,
                zh ? "注意 base + 容量不要超出内存块格子数（cell=64，bank=512）；map/uset/chain 首次使用前请先 clear/init。"
                   : "Ensure base + size fits the memory block (cell=64, bank=512); initialize map/uset/chain before first use.",
                "arrayinit".equals(sym) ? "array" : sym);
        }
        // Concurrency: workers, shared, pfor, worker, offload, co_await, await
        if("workers".equals(sym)){
            String syn = l == CodeLanguage.PYTHON ? "pool = workers(\"processor1 + processor2\")"
                : (l == CodeLanguage.CPP ? "auto pool = workers(\"processor1 + processor2\");" : "let pool = workers(\"processor1 + processor2\");");
            return new GuideDoc(sym, zh ? "多处理器工作池 (workers)" : "Worker Pool (workers)", l.displayName + " · mt", syn,
                zh ? "将多个链接到主处理器的工作处理器编成一个并发池，供 pfor 并行循环与自动并行排序使用。"
                   : "Groups linked worker processors into a pool for pfor parallel loops and auto parallel sort.",
                syn,
                zh ? "同一台工作处理器不能同时属于池、常驻 worker 或 offload 函数。" : "A processor cannot belong to a pool, a resident worker, and an offload simultaneously.",
                "multithread");
        }
        if("shared".equals(sym)){
            String syn = l == CodeLanguage.PYTHON ? "total = shared(cell1, 0)"
                : (l == CodeLanguage.CPP ? "auto total = shared<cell1>(0);" : "let total = shared<cell1>(0);");
            return new GuideDoc(sym, zh ? "跨处理器共享变量 (shared)" : "Shared Variable (shared)", l.displayName + " · mt", syn,
                zh ? "声明跨处理器共享状态：绑定内存块（如 cell1 槽位 0）可用于全并发场景；不绑内存块的直连型仅限主核与常驻 worker。"
                   : "Declares cross-processor shared state. Memory-backed shared works everywhere; direct shared is restricted to master + resident workers.",
                syn,
                zh ? "在 pfor 或 offload 中严禁使用未绑定内存块的直连型 shared 变量。" : "Never use non-memory-backed direct shared inside pfor or offload.",
                "multithread");
        }
        if("pfor".equals(sym)){
            String syn = l == CodeLanguage.PYTHON ? "for k in pfor(0, 8, pool):\n  total = total + k"
                : (l == CodeLanguage.CPP ? "for (auto k : pfor(0, 8, pool)) {\n  total = total + k;\n}" : "for (let k of pfor(0, 8, pool)) {\n  total = total + k;\n}");
            return new GuideDoc(sym, zh ? "并行循环 (pfor)" : "Parallel Loop (pfor)", l.displayName + " · mt", syn,
                zh ? "把 [start, end) 迭代区间自动拆分给主处理器与 pool 中全部工作处理器并行执行，结束后自动汇合。"
                   : "Splits [start, end) across master + all workers in `pool` and joins automatically.",
                syn,
                zh ? "循环体内禁止嵌套并发块、printfmt 或跨块裸 jump，且共享变量必须绑定内存块。" : "No nested concurrency, printfmt, or cross-block jumps inside pfor; shared vars must be memory-backed.",
                "multithread");
        }
        if("worker".equals(sym) || "with".equals(sym)){
            String syn = l == CodeLanguage.PYTHON ? "with worker(processor3):\n  print(\"bg\")\n  printflush(message1)"
                : "worker (processor3) {\n  print(\"bg\");\n  printflush(message1);\n}";
            return new GuideDoc(sym, zh ? "常驻后台工作核 (worker)" : "Resident Worker (worker)", l.displayName + " · mt", syn,
                zh ? "将代码块编译部署到指定链接处理器上常驻循环执行，与主处理器完全并行。"
                   : "Compiles and deploys a dedicated resident loop onto a linked worker processor.",
                syn,
                zh ? "联机部署时工作处理器需在玩家交互范围内且属于同一阵营。" : "Worker must be linked, same team, and within interaction range in multiplayer.",
                "multithread");
        }
        if("offload".equals(sym) || "await".equals(sym) || "co_await".equals(sym)){
            String syn = l == CodeLanguage.PYTHON
                ? "@offload(processor4)\ndef calc(a, b):\n  return a + b\nans = await calc()"
                : (l == CodeLanguage.CPP
                    ? "offload(processor4) auto calc(auto a, auto b) {\n  return a + b;\n}\nauto ans = co_await calc();"
                    : "offload(processor4) function calc(a, b): any {\n  return a + b;\n}\nlet ans = await calc();");
            return new GuideDoc(sym, zh ? "异步卸载与等待 (offload / await)" : "Async Offload & Await", l.displayName + " · mt", syn,
                zh ? "把重计算函数卸载到指定工作处理器异步执行，主核继续干别的，需要结果时再 await / co_await 取回。"
                   : "Offloads heavy computation to a worker processor; call asynchronously and retrieve results with await / co_await.",
                syn,
                zh ? "每台工作处理器最多只能托管一个 offload 函数。" : "Each worker processor can host at most one offload function.",
                "multithread");
        }
        if("unitpool".equals(sym)){
            String syn = l == CodeLanguage.PYTHON
                ? "squad = unitpool(6)  # 可选 \"value\", \"bounds\", \"inline\""
                : (l == CodeLanguage.CPP
                    ? "auto squad = unitpool(6); // 可选 \"value\", \"bounds\", \"inline\""
                    : "const squad = unitpool(6); // optional: \"value\", \"bounds\", \"inline\"");
            String ex = l == CodeLanguage.PYTHON
                ? "squad = unitpool(6)\nsquad.set(0, @unit)\nsquad.bind(i)\nf = read(squad, 0)\nwrite(f, squad, 0)\nsquad.syncTo(bigmem, 0)"
                : (l == CodeLanguage.CPP
                    ? "auto squad = unitpool(6);\nsquad.set(0, @unit);\nsquad.bind(i);\nauto f = read(squad, 0);\nwrite(f, squad, 0);\nsquad.syncTo(bigmem, 0);"
                    : "const squad = unitpool(6);\nsquad.set(0, @unit);\nsquad.bind(i);\nlet f = read(squad, 0);\nwrite(f, squad, 0);\nsquad.syncTo(bigmem, 0);");
            return new GuideDoc(sym,
                zh ? "单位池 / 寄存器表 (unitpool)" : "Unit / Value Pool (unitpool)",
                l.displayName + " · unit",
                syn,
                zh ? "编译期单位/数值寄存器表（0 运行时指令）。形参说明：\n• size（必填）：编译期正整数 >= 1（如 6，不能填变量），决定槽位数量。\n• mode（可选第 2 参）：\"unit\"（默认，专存单位，纯 bind 走直绑 ubind 跳表）或 \"value\"（纯数值寄存器表）。\n• table（可选第 3 参）：\"raw\"（默认，裸跳表省指令）或 \"bounds\"（开启 floor 与防 NaN 越界保护）。"
                   : "Compile-time unit/value register pool (0 runtime instructions). Parameters:\n• size (required): compile-time positive integer >= 1 (no variables) setting slot count.\n• mode (optional 2nd): \"unit\" (default, direct ubind table when bind-only) or \"value\" (generic register array).\n• table (optional 3rd): \"raw\" (default, bare jump table) or \"bounds\" (floor + NaN-safe guards).",
                ex,
                zh ? "支持 bind/set/get/readFlag/writeFlag/syncTo/syncFrom 与 read/write；若全程序共用同一索引变量或写入值，调用点会自动省去 idx/val 赋值。"
                   : "Supports bind/set/get/readFlag/writeFlag/syncTo/syncFrom and read/write; single index/value across dynamic calls auto-elides call-site copies.",
                "unitpool");
        }
        if("flaglayout".equals(sym)){
            String syn = l == CodeLanguage.PYTHON
                ? "wf = flaglayout(\"owner:16, slot:6, state:4\")"
                : (l == CodeLanguage.CPP
                    ? "auto wf = flaglayout(\"owner:16, slot:6, state:4\");"
                    : "const wf = flaglayout(\"owner:16, slot:6, state:4\");");
            String ex = l == CodeLanguage.PYTHON
                ? "wf = flaglayout(\"owner:16, slot:6, state:4\")\n# 十进制模式：flaglayout(\"dec owner:6, slot:2, state:2\")\nf = wf.pack(1001, 2, 1)\nst = wf.get(@unit, \"state\")\nv = wf.extract(f, \"slot\")\nwf.set(@unit, \"state\", 3)"
                : (l == CodeLanguage.CPP
                    ? "auto wf = flaglayout(\"owner:16, slot:6, state:4\");\n// 十进制模式：flaglayout(\"dec owner:6, slot:2, state:2\")\nauto f = wf.pack(1001, 2, 1);\nauto st = wf.get(@unit, \"state\");\nauto v = wf.extract(f, \"slot\");\nwf.set(@unit, \"state\", 3);"
                    : "const wf = flaglayout(\"owner:16, slot:6, state:4\");\n// Decimal mode: flaglayout(\"dec owner:6, slot:2, state:2\")\nlet f = wf.pack(1001, 2, 1);\nlet st = wf.get(@unit, \"state\");\nlet v = wf.extract(f, \"slot\");\nwf.set(@unit, \"state\", 3);");
            return new GuideDoc(sym,
                zh ? "标记位段布局 (flaglayout)" : "Flag Bitfield Layout (flaglayout)",
                l.displayName + " · unit",
                syn,
                zh ? "编译期 @unit.flag 位段布局（0 运行时指令）。形参说明：\n• spec（必填）：编译期字面量字符串，逗号分隔「字段名:宽度」。默认二进制模式总宽 <= 53 bit（如 \"owner:16, slot:6, state:4\"）；开头加 \"dec \" 切为十进制模式总宽 <= 15 位（如 \"dec owner:6, slot:2, state:2\"）。"
                   : "Compile-time @unit.flag bitfield layout (0 runtime instructions). Parameter:\n• spec (required): compile-time string of comma-separated \"field:width\". Binary default <= 53 bits (e.g. \"owner:16, slot:6, state:4\"); prefix \"dec \" for <= 15 decimal digits.",
                ex,
                zh ? "提供 get(单位, \"字段\") / extract(整数, \"字段\") / set(单位, \"字段\", 值) / pack(v1, ...)；写入前自动 floor + max 0 钳位防污染相邻字段。"
                   : "Provides get(unit, \"field\"), extract(intVal, \"field\"), set(unit, \"field\", val), pack(v1, ...); writes auto-clamp via floor + max 0.",
                "flaglayout");
        }
        if("unitfor".equals(sym)){
            String syn = l == CodeLanguage.PYTHON ? "for u in unitfor(@poly, 4):\n  ucontrol.approach(@thisx, @thisy, 8)"
                : (l == CodeLanguage.CPP ? "for (auto u : unitfor(@poly, 4)) {\n  ucontrol.approach(@thisx, @thisy, 8);\n}"
                    : "for (const u of unitfor(@poly, 4)) {\n  ucontrol.approach(@thisx, @thisy, 8);\n}");
            return new GuideDoc(sym, zh ? "单位批量循环 (unitfor)" : "Unit Loop (unitfor)", l.displayName + " · unit", syn,
                zh ? "按类型与 flag 认领并遍历所有匹配单位，循环体内当前单位已自动绑定。"
                   : "Claims and iterates over all units of the given type/flag, binding each unit automatically.",
                syn,
                zh ? "不要在 unitfor 循环内部随意覆盖 @unit。" : "Avoid overwriting @unit inside a unitfor loop.",
                "unit");
        }
        if("for".equals(sym) || "range".equals(sym)){
            String syn = l == CodeLanguage.PYTHON ? "for i in range(0, 10):\n  total = total + i"
                : (l == CodeLanguage.CPP ? "for (int i = 0; i < 10; i++) {\n  total = total + i;\n}"
                    : "for (let i = 0; i < 10; i++) {\n  total = total + i;\n}");
            return new GuideDoc(sym, zh ? "计数循环 (for)" : "Counting Loop (for)", l.displayName + " · kw", syn,
                zh ? "标准计数循环；Python 风格下 `for i in range(start, end, step):` 直接映射为 LogicSugar `forbegin` 积木。"
                   : "Standard counting loop; in Python style, `for i in range(start, end, step):` maps directly to `forbegin`.",
                syn,
                zh ? "若条件不是 `<`（如 `<=`），Python 风格会自动转为 `while` 并保留末尾步进。" : "Non-`<` conditions in Python lower to `while` with an explicit trailing step.",
                "for");
        }
        if("if".equals(sym) || "elif".equals(sym) || "else".equals(sym)){
            return new GuideDoc(sym,
                zh ? "条件分支 (if / else if / else)" : "Conditional Branch (if / else if / else)",
                l.displayName + " · flow",
                l == CodeLanguage.PYTHON ? "if cond:\n  ...\nelif cond2:\n  ...\nelse:\n  ..." : "if (cond) { ... } else if (cond2) { ... } else { ... }",
                zh ? "根据条件表达式决定执行路径，支持多层 else if（Python 为 elif）与 else 兜底。" : "Branches execution based on conditions; supports else if (elif in Python) and else.",
                l == CodeLanguage.PYTHON ? "if hp > 100:\n  print(\"ok\")\nelif hp > 0:\n  print(\"low\")\nelse:\n  print(\"dead\")"
                    : "if (hp > 100) {\n  print(\"ok\");\n} else if (hp > 0) {\n  print(\"low\");\n} else {\n  print(\"dead\");\n}",
                zh ? "Python 使用 elif 与缩进块；逻辑运算用 and / or / not。" : "Python uses elif + indentation and and/or/not.",
                "codeview");
        }
        if("while".equals(sym) || "break".equals(sym) || "continue".equals(sym) || "pass".equals(sym)){
            return new GuideDoc(sym,
                zh ? "循环与流程控制 (while / break / continue)" : "Loops & Flow Control (while / break / continue)",
                l.displayName + " · flow",
                l == CodeLanguage.PYTHON ? "while cond:\n  if done: break" : "while (cond) {\n  if (done) break;\n}",
                zh ? "while 在条件为真时反复执行；break 跳出循环，continue 进入下一轮；Python 空块写 pass。" : "while repeats while true; break exits; continue skips to next iteration; pass marks empty Python blocks.",
                l == CodeLanguage.PYTHON ? "retry = 3\nwhile retry > 0:\n  retry = retry - 1" : "let retry = 3;\nwhile (retry > 0) {\n  retry = retry - 1;\n}",
                zh ? "确保循环条件可终止，避免死循环占用处理器。" : "Ensure loop conditions terminate.",
                "codeview");
        }
        if("let".equals(sym) || "var".equals(sym) || "auto".equals(sym) || "int".equals(sym) || "double".equals(sym) || "return".equals(sym)){
            return new GuideDoc(sym,
                zh ? "变量声明与函数返回" : "Variables & Return",
                l.displayName + " · basic",
                l == CodeLanguage.PYTHON ? "x = 10\nreturn x" : (l == CodeLanguage.CPP ? "auto x = 10;\nreturn x;" : "let x = 10;\nreturn x;"),
                zh ? "Mindustry 逻辑变量为动态标量（数字/字符串/对象）；return 将结果返回给调用方。" : "Variables hold dynamic scalars (numbers/strings/objects); return hands a value back to the caller.",
                l == CodeLanguage.PYTHON ? "total = 0\ntotal = total + 1" : (l == CodeLanguage.CPP ? "auto total = 0;\ntotal = total + 1;" : "let total = 0;\ntotal = total + 1;"),
                zh ? "不要使用 __ls_ 前缀命名变量（保留给编译器内部状态）。" : "Avoid the __ls_ prefix (reserved for compiler internals).",
                "codeview");
        }
        if("true".equals(sym) || "false".equals(sym) || "null".equals(sym) || "True".equals(sym) || "False".equals(sym) || "None".equals(sym)
            || "and".equals(sym) || "or".equals(sym) || "not".equals(sym)){
            return new GuideDoc(sym,
                zh ? "布尔字面量与逻辑运算符" : "Boolean Literals & Logical Operators",
                l.displayName + " · expr",
                l == CodeLanguage.PYTHON ? "flag = True\nif flag and not dead:" : "let flag = true;\nif (flag && !dead) { ... }",
                zh ? "TS / C++ 用 true/false/null 与 &&/||/!；Python 用 True/False/None 与 and/or/not。" : "TS/C++ use true/false/null and &&/||/!; Python uses True/False/None and and/or/not.",
                l == CodeLanguage.PYTHON ? "ok = True\nif ok and hp > 0:\n  print(\"ready\")" : "let ok = true;\nif (ok && hp > 0) {\n  print(\"ready\");\n}",
                zh ? "Mindustry v160+ 内存越界 read 返回 null（Python 视图为 None）。" : "Out-of-bounds memory reads return null (None in Python).",
                "codeview");
        }
        if("goto".equals(sym) || "jump".equals(sym) || "label".equals(sym)){
            String syn = l == CodeLanguage.PYTHON
                ? "loop:\n  x = x + 1\n  jump(loop, x < 10)"
                : "loop:\n  x = x + 1;\n  if (x < 10) goto loop;\n  // 或 jump(loop, x < 10);";
            return new GuideDoc(sym,
                zh ? "标签跳转 (goto / jump)" : "Label Jump (goto / jump)",
                l.displayName + " · control",
                syn,
                zh ? "支持 `:标签名`（前置冒号无语法冲突）或 `标签名:` 定义零指令跳转目标，再用 `goto 标签;` 或 `jump(标签, 条件);` 编译为原版 `jump`。"
                   : "Define a zero-cost target with `label:` and jump via `goto label;` or `jump(label, cond);` (lowers directly to vanilla `jump`).",
                syn,
                zh ? "也支持 `if (x > 0) goto done;` 或按行号 `jump(0)`；画布中原版 jump 积木切到代码视图会自动生成 `L行号:` 标签。"
                   : "Supports `if (cond) goto label;` and numeric `jump(0)`; vanilla jump blocks convert to `L<n>:` labels automatically.",
                "jump");
        }
        if("switch".equals(sym) || "match".equals(sym) || "case".equals(sym) || "default".equals(sym)){
            String syn = l == CodeLanguage.PYTHON ? "match tier:\n  case 3:\n    print(\"High\")\n  case _:\n    print(\"Low\")"
                : "switch (tier) {\n  case 3:\n    print(\"High\");\n    break;\n  default:\n    print(\"Low\");\n}";
            return new GuideDoc(sym, zh ? "多分支匹配 (" + (l == CodeLanguage.PYTHON ? "match" : "switch") + ")" : "Multi-Branch (" + (l == CodeLanguage.PYTHON ? "match" : "switch") + ")",
                l.displayName + " · kw", syn,
                zh ? "整数多分支跳转；连续整数分支会自动启用原版跳转表优化。"
                   : "Multi-way branch; contiguous integer cases automatically optimize to a jump table.",
                syn,
                zh ? "TS/C++ 分支末尾记得写 break；Python match 不需要 break，默认分支写 case _:" : "Include `break;` in TS/C++ cases; Python `match` uses `case _:` without `break`.",
                "switch");
        }
        if("function".equals(sym) || "def".equals(sym) || "auto".equals(sym)){
            String syn = l == CodeLanguage.PYTHON ? "def add(a, b):\n  return a + b"
                : (l == CodeLanguage.CPP ? "auto add(auto a, auto b) {\n  return a + b;\n}" : "function add(a, b): any {\n  return a + b;\n}");
            return new GuideDoc(sym, zh ? "函数定义 (" + (l == CodeLanguage.PYTHON ? "def" : (l == CodeLanguage.CPP ? "auto" : "function")) + ")" : "Function Definition",
                l.displayName + " · fn", syn,
                zh ? "定义可复用函数，对应 LogicSugar `funcdef` 积木，支持子程序模式与内联模式。"
                   : "Defines a reusable function mapped to `funcdef`, supporting both subroutine and inline modes.",
                syn,
                zh ? "函数不支持递归自调用；函数名不要与数据结构或内建指令重名。" : "Recursion is not supported in mlog; avoid shadowing built-in commands.",
                "func");
        }
        return null;
    }

    private static GuideDoc resolveUnitPoolOrLayoutMethod(String recv, String method, CodeLanguage l, boolean zh){
        String semi = l == CodeLanguage.PYTHON ? "" : ";";
        String decl = l == CodeLanguage.PYTHON ? "v = " : (l == CodeLanguage.CPP ? "auto v = " : "let v = ");
        switch(method){
            case "bind":
                return new GuideDoc(recv + ".bind", zh ? "单位池绑定 (" + recv + ".bind)" : "UnitPool Bind (" + recv + ".bind)",
                    l.displayName + " · unitpool", recv + ".bind(index)" + semi,
                    zh ? "绑定单位池中指定槽位的单位。形参：index 可填常量整数（直接 1 行 ubind）或变量（走 select 或跳表）。"
                       : "Binds the unit stored at `index`. Parameter: `index` accepts a constant integer (1-line ubind) or variable (select/jump table).",
                    recv + ".bind(i)" + semi,
                    zh ? "默认裸表模式需保证 index 为 [0, size) 整数；若可能越界或为 NaN，请将 unitpool 切为 \"bounds\"。"
                       : "Default raw mode assumes integer index in [0, size); switch unitpool to \"bounds\" for NaN-safe null fallback.",
                    "unitpool");
            case "readFlag":
            case "writeFlag":
                return new GuideDoc(recv + "." + method,
                    zh ? "单位池 Flag 读写 (" + recv + "." + method + ")" : "UnitPool Flag I/O (" + recv + "." + method + ")",
                    l.displayName + " · unitpool",
                    "readFlag".equals(method) ? decl + recv + ".readFlag(index)" + semi : recv + ".writeFlag(index, value)" + semi,
                    zh ? "readFlag(i) 零 ubind 读取槽位单位的 @flag（等价于 read(pool, i)）；writeFlag(i, v) 保护当前 @unit 并写入目标单位的 @flag（等价于 write(v, pool, i)）。"
                       : "readFlag(i) reads @flag with zero ubind (same as read(pool, i)); writeFlag(i, v) writes @flag while preserving current @unit (same as write(v, pool, i)).",
                    "readFlag".equals(method) ? decl + recv + ".readFlag(i)" + semi : recv + ".writeFlag(i, 42)" + semi,
                    zh ? "若槽位为 null，writeFlag 会自动跳过，不会误改当前 @unit。" : "writeFlag safely skips null slots without clobbering @unit.",
                    "unitpool");
            case "syncTo":
            case "syncFrom":
                return new GuideDoc(recv + "." + method,
                    zh ? "单位池与内存同步 (" + recv + "." + method + ")" : "UnitPool Memory Sync (" + recv + "." + method + ")",
                    l.displayName + " · unitpool",
                    recv + "." + method + "(memOrSpan, base)" + semi,
                    zh ? "syncTo(mem, base) 将存活单位的 @flag 脏检查同步到内存块或 span；syncFrom(mem, base) 将内存中的值反向写回有变化的单位 @flag。"
                       : "syncTo(mem, base) dirty-syncs alive unit flags to a memory cell/span; syncFrom(mem, base) writes changed memory values back to unit flags.",
                    recv + "." + method + "(bigmem, 0)" + semi,
                    zh ? "支持直接传入 cell1/bank1 或已声明的 span 合并内存名。" : "Accepts either a real memory block (cell1/bank1) or a declared span name.",
                    "unitpool");
            case "extract":
            case "pack":
            case "readField":
            case "writeField":
                return new GuideDoc(recv + "." + method,
                    zh ? "标记位段操作 (" + recv + "." + method + ")" : "FlagLayout Op (" + recv + "." + method + ")",
                    l.displayName + " · flaglayout",
                    "pack".equals(method)
                        ? decl + recv + ".pack(v1, v2, ...)" + semi
                        : ("writeField".equals(method)
                            ? recv + ".writeField(@unit, \"state\", 1)" + semi
                            : decl + recv + "." + method + "(src, \"state\")" + semi),
                    zh ? "按 flaglayout 声明的位宽打包（pack）、从整数提取（extract）或读写单位 @flag 的指定字段（get/readField、set/writeField）。"
                       : "Packs values (pack), extracts a field from a raw integer (extract), or reads/writes a named field on @unit.flag (get/readField, set/writeField).",
                    "pack".equals(method)
                        ? decl + recv + ".pack(1001, 2, 1)" + semi
                        : decl + recv + ".extract(flagVal, \"state\")" + semi,
                    zh ? "字段名必须是在 flaglayout 声明中出现的编译期字符串字面量。" : "Field name must be a compile-time string literal declared in the flaglayout.",
                    "flaglayout");
            case "get":
            case "set":
                return new GuideDoc(recv + "." + method,
                    zh ? "单位池 / 标记布局读写 (" + recv + "." + method + ")" : "Pool / Layout Access (" + recv + "." + method + ")",
                    l.displayName + " · unit",
                    "get".equals(method)
                        ? decl + recv + ".get(indexOrUnit)" + semi
                        : recv + ".set(indexOrUnit, val)" + semi,
                    zh ? "用于 unitpool：get(index) 读取槽位值、set(index, value) 写入单位或任意值（index 填整数或变量，value 填 @unit/变量/常量）；用于 flaglayout：get(unit, \"field\") 读字段、set(unit, \"field\", value) 写字段。"
                       : "On unitpool: get(index) reads a slot, set(index, value) stores a unit or value. On flaglayout: get(unit, \"field\") / set(unit, \"field\", value) reads or writes a named bitfield.",
                    "get".equals(method)
                        ? decl + recv + ".get(0)" + semi
                        : recv + ".set(0, @unit)" + semi,
                    zh ? "unitpool 默认裸表省略越界检查（可传 \"bounds\" 开启）；flaglayout 写入自动 floor + max 0 钳位。"
                       : "unitpool defaults to unchecked raw tables (pass \"bounds\" for guards); flaglayout writes auto-clamp non-negative integers.",
                    "unitpool");
            default:
                return null;
        }
    }

    private static boolean isDataContainer(String s){
        return "array".equals(s) || "arrayinit".equals(s) || "matrix".equals(s) || "stack".equals(s)
            || "queue".equals(s) || "deque".equals(s) || "bitset".equals(s) || "map".equals(s)
            || "uset".equals(s) || "list".equals(s) || "heap".equals(s) || "chain".equals(s)
            || "span".equals(s) || "record".equals(s);
    }

    private static GuideDoc languageOverview(CodeLanguage l, boolean zh){
        if(l == CodeLanguage.CPP){
            return new GuideDoc("C++",
                zh ? "C++ 代码视图速查指南" : "C++ Code View Quick Guide",
                "C++",
                "constexpr auto N = 10;\nauto fn(auto a, auto b) { return a + b; }",
                zh ? "C++ 风格支持 `auto`/`int`/`double` 声明、`constexpr` 常量、`auto [x, y, f] = ulocate.ore(@copper);` 解构、`array<cell1>(0, 16)` 模板内存绑定、`for (auto k : pfor(...))` 并行循环与 `co_await`。按住 Ctrl+左键点击任意关键字、指令或容器名可查看专属说明。"
                   : "C++ style supports `auto`/`int`/`double`, `constexpr` constants, `auto [x, y, f] = ...` unpacking, `array<cell1>(0, 16)` containers, `for (auto k : pfor(...))`, and `co_await`. Ctrl+Left-Click any keyword or command for details.",
                "// C++ 风格示例\nconstexpr auto LIMIT = 10;\nauto sum = 0;\nfor (int i = 0; i < LIMIT; i++) {\n  sum = sum + i;\n}\nprintfmt(\"sum={sum}\");\nprintflush(message1);",
                zh ? "不支持类、指针或 #include；最终编译为原版 mlog（上限 1000 条指令）。" : "No classes, pointers, or #include; compiles to vanilla mlog (1,000-instruction cap).",
                "codeview");
        }
        if(l == CodeLanguage.PYTHON){
            return new GuideDoc("Python",
                zh ? "Python 代码视图速查指南" : "Python Code View Quick Guide",
                "Python",
                "LIMIT: Final = 10\ndef fn(a, b):\n  return a + b",
                zh ? "Python 风格支持 `#` 注释、缩进代码块、`def`、`elif`、`for i in range(...)`、`match/case`、`True`/`False`/`None`、`and`/`or`/`not`、`array(cell1, 0, 16)`、`for k in pfor(...)`、`with worker(...)` 与 `@offload(...)`。按住 Ctrl+左键点击任意符号可查看专属说明。"
                   : "Python style supports `#` comments, indentation blocks, `def`, `elif`, `for i in range(...)`, `match/case`, `True`/`False`/`None`, `and`/`or`/`not`, `array(cell1, 0, 16)`, `pfor`, `with worker(...)`, and `@offload`. Ctrl+Left-Click any symbol for details.",
                "# Python 风格示例\nLIMIT: Final = 10\nsum = 0\nfor i in range(0, LIMIT):\n  sum = sum + i\nprintfmt(\"sum={sum}\")\nprintflush(message1)",
                zh ? "请统一使用空格缩进（不要混用 Tab），空代码块需写 pass。" : "Use consistent spaces for indentation (no mixed tabs) and write `pass` for empty blocks.",
                "codeview");
        }
        return new GuideDoc("TS",
            zh ? "TypeScript 代码视图速查指南" : "TypeScript Code View Quick Guide",
            "TS",
            "const LIMIT = 10;\nfunction fn(a, b): any { return a + b; }",
            zh ? "TypeScript 风格支持 `let`/`const`、`function`、`for`/`while`/`switch`、`[x, y, f] = ulocate.ore(@copper);`、`array<cell1>(0, 16)`、`for (let k of pfor(...))`、`worker (...)` 与 `offload(...)`。按住 Ctrl+左键点击任意符号可查看专属说明。"
               : "TypeScript style supports `let`/`const`, `function`, `for`/`while`/`switch`, `[x, y, f] = ...`, `array<cell1>(0, 16)`, `pfor`, `worker (...)`, and `offload(...)`. Ctrl+Left-Click any symbol for details.",
            "// TS 风格示例\nconst LIMIT = 10;\nlet sum = 0;\nfor (let i = 0; i < LIMIT; i++) {\n  sum = sum + i;\n}\nprintfmt(\"sum={sum}\");\nprintflush(message1);",
            zh ? "不支持 class 或 import；最终编译为原版 mlog（上限 1000 条指令）。" : "No classes or imports; compiles to vanilla mlog (1,000-instruction cap).",
            "codeview");
    }

    private static String joinParams(String[] params){
        if(params == null || params.length == 0) return "";
        StringBuilder sb = new StringBuilder();
        for(int i = 0; i < params.length; i++){
            if(i > 0) sb.append(", ");
            sb.append(params[i]);
        }
        return sb.toString();
    }

    private static String sampleArgs(String paramHint, CodeLanguage l){
        if(paramHint == null || paramHint.trim().isEmpty()) return "";
        String[] parts = paramHint.split(",");
        StringBuilder sb = new StringBuilder();
        for(int i = 0; i < parts.length; i++){
            if(i > 0) sb.append(", ");
            String p = parts[i].trim().replace("?", "");
            if(p.contains("building") || p.contains("link")) sb.append("message1");
            else if(p.contains("display")) sb.append("display1");
            else if(p.contains("type") || p.contains("unit")) sb.append("@poly");
            else if(p.contains("ore") || p.contains("item")) sb.append("@copper");
            else if(p.contains("text") || p.contains("fmt") || p.contains("msg")) sb.append("\"ok\"");
            else if(p.contains("enemy") || p.contains("flag") || p.contains("bool")) sb.append(l == CodeLanguage.PYTHON ? "True" : "true");
            else if(p.equals("x") || p.equals("y") || p.contains("radius") || p.contains("w") || p.contains("h")) sb.append("10");
            else sb.append(p.isEmpty() ? "0" : p);
        }
        return sb.toString();
    }
}

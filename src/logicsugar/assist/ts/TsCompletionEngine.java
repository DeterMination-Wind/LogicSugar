package logicsugar.assist.ts;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Context-aware autocomplete engine for LogicSugar TypeScript.
 *
 * <p>Consumes {@link TsCatalog}, {@link TsCaretContext}, and {@link TsScopeIndex}
 * with 5-tier fuzzy matching and zero duplicate metadata tables.
 */
public final class TsCompletionEngine{
    public static final int MAX_RESULTS = 32;

    private TsCompletionEngine(){}

    /** Fast pre-check for whether typing a character should auto-trigger the popup. */
    public static boolean shouldAutoTrigger(String source, int caretOffset, char typedChar){
        return shouldAutoTrigger(source, caretOffset, typedChar, null);
    }

    public static boolean shouldAutoTrigger(String source, int caretOffset, char typedChar, TsTokenBuffer tokens){
        if(typedChar == '.' || typedChar == '@') return true;
        if(typedChar == ':'){
            TsCaretContext ctx = TsCaretContext.analyze(source, caretOffset, tokens);
            return ctx.mode == TsCaretContext.Mode.TYPE_ANNOTATION;
        }
        if(typedChar == '-'){
            TsCaretContext ctx = TsCaretContext.analyze(source, caretOffset, tokens);
            return ctx.mode == TsCaretContext.Mode.AT_SYMBOL || ctx.hasHyphenPrefix()
                || (ctx.mode == TsCaretContext.Mode.MEMBER && TsCatalog.isDataPatchName(ctx.prefix));
        }
        if(Character.isLetter(typedChar) || typedChar == '_'){
            TsCaretContext ctx = TsCaretContext.analyze(source, caretOffset, tokens);
            return ctx.mode != TsCaretContext.Mode.STRING_OR_COMMENT
                && ctx.mode != TsCaretContext.Mode.NONE
                && ctx.prefix.length() >= 1;
        }
        return false;
    }

    public static List<TsCompletionItem> complete(String source, int caretOffset,
                                                  TsDiagnosticsEngine.FastResult fast,
                                                  TsDiagnosticsEngine.AnalysisContext ctx,
                                                  boolean forced){
        TsTokenBuffer tokens = fast != null ? fast.tokens : null;
        TsCaretContext caret = TsCaretContext.analyze(source, caretOffset, tokens);
        if(caret.mode == TsCaretContext.Mode.STRING_OR_COMMENT || caret.mode == TsCaretContext.Mode.NONE){
            return Collections.emptyList();
        }
        if(!forced && caret.prefix.isEmpty() && !caret.hasHyphenPrefix()
            && caret.mode != TsCaretContext.Mode.MEMBER
            && caret.mode != TsCaretContext.Mode.AT_SYMBOL
            && caret.mode != TsCaretContext.Mode.TYPE_ANNOTATION){
            return Collections.emptyList();
        }

        boolean privileged = ctx != null && ctx.privileged;
        List<TsCompletionItem> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();

        switch(caret.mode){
            case MEMBER:
                collectMemberCompletions(caret, fast, ctx, privileged, out, seen);
                break;
            case AT_SYMBOL:
                collectAtCompletions(caret, out, seen);
                break;
            case TYPE_ANNOTATION:
                collectTypeCompletions(caret, out, seen);
                break;
            case STMT_START: {
                boolean hyphenOnly = !forced && caret.prefix.isEmpty() && caret.hasHyphenPrefix();
                collectScopeCompletions(caret, fast, ctx, forced, out, seen);
                if(!hyphenOnly){
                    collectKeywordAndSnippetCompletions(caret, ctx != null ? ctx.language : CodeLanguage.TS, out, seen);
                    collectNamespaceAndCommandCompletions(caret, privileged, out, seen);
                }
                break;
            }
            case EXPR: {
                boolean hyphenOnly = !forced && caret.prefix.isEmpty() && caret.hasHyphenPrefix();
                collectScopeCompletions(caret, fast, ctx, forced, out, seen);
                if(!hyphenOnly){
                    collectNamespaceAndCommandCompletions(caret, privileged, out, seen);
                    collectExprKeywords(caret, out, seen);
                }
                break;
            }
            default:
                break;
        }

        Collections.sort(out, new Comparator<TsCompletionItem>(){
            @Override
            public int compare(TsCompletionItem a, TsCompletionItem b){
                int c = Integer.compare(b.score, a.score);
                return c != 0 ? c : a.label.compareTo(b.label);
            }
        });
        if(out.size() > MAX_RESULTS){
            return new ArrayList<>(out.subList(0, MAX_RESULTS));
        }
        return out;
    }

    private static void collectMemberCompletions(TsCaretContext caret,
                                                 TsDiagnosticsEngine.FastResult fast,
                                                 TsDiagnosticsEngine.AnalysisContext ctx,
                                                 boolean privileged,
                                                 List<TsCompletionItem> out, Set<String> seen){
        String recv = caret.receiver;
        Map<String, TsCatalog.SubcommandSpec> subs = caret.memberHasAt ? null : TsCatalog.subcommandsOf(recv);
        if(subs != null){
            for(TsCatalog.SubcommandSpec spec : subs.values()){
                if(spec.privileged && !privileged) continue;
                int s = fuzzyScore(caret.prefix, spec.name);
                if(s < 0) continue;
                if(!seen.add(spec.name)) continue;
                String insert = spec.name + "()";
                int cursorOff = spec.inParams.length > 0 ? -1 : 0;
                String typeTag = spec.outParams.length == 0 ? "void" : (spec.outParams.length == 1 ? spec.outParams[0] : "tuple");
                out.add(new TsCompletionItem(spec.name, insert, typeTag, spec.name + spec.signature(),
                    spec.detail, TsCompletionItem.Kind.SUBCOMMAND, caret.replaceStart, cursorOff, s + 100));
            }
            return;
        }

        // Resolve receiver static type (supports chained receivers like u.vel, u.stack, vault1.items)
        String resolvedType = resolveReceiverType(recv, fast, ctx);
        if(!caret.memberHasAt && ("unitpool".equals(resolvedType) || "flaglayout".equals(resolvedType))){
            collectUnitPoolOrLayoutMembers(recv, resolvedType, caret, out, seen);
            return;
        }
        boolean isChainedSubObject = recv != null && recv.contains(".") && resolvedType != null
            && !"unit".equals(resolvedType) && !"building".equals(resolvedType);

        // 1. Mindustry Java-source fields & methods for the resolved type (when not using explicit .@ syntax)
        if(!caret.memberHasAt){
            Map<String, MindustryJavaApi.MemberSpec> javaMembers = MindustryJavaApi.membersForType(resolvedType);
            if(javaMembers != null){
                for(MindustryJavaApi.MemberSpec spec : javaMembers.values()){
                    int s = fuzzyScore(caret.prefix, spec.name);
                    if(s < 0) continue;
                    String key = spec.name + (spec.kind == MindustryJavaApi.MemberKind.METHOD ? "()" : "");
                    if(!seen.add(key)) continue;
                    if(spec.kind == MindustryJavaApi.MemberKind.METHOD){
                        String insert = spec.name + "()";
                        int cursorOff = spec.arity > 0 ? -1 : 0;
                        int bonus = spec.sensorAccess != null ? 92 : 86;
                        out.add(new TsCompletionItem(spec.name + "()", insert, spec.returnType,
                            recv + "." + spec.signature, spec.detail,
                            TsCompletionItem.Kind.SUBCOMMAND, caret.replaceStart, cursorOff, s + bonus));
                    }else{
                        // Also mark bare name seen so identical LAccess property doesn't duplicate
                        seen.add(spec.name);
                        out.add(new TsCompletionItem(spec.name, spec.name, spec.returnType,
                            recv + "." + spec.signature, spec.detail,
                            TsCompletionItem.Kind.SENSOR, caret.replaceStart, 0, s + 94));
                    }
                }
            }
            if(isChainedSubObject){
                // Sub-objects like u.vel (Vec2) or b.items (ItemModule) only expose their own Java members
                return;
            }
        }

        for(TsCatalog.ContentEntry entry : TsCatalog.patchSensors()){
            int score = patchSensorScore(entry, caret.prefix, resolvedType);
            if(score < 0) continue;
            String prop = entry.atName.substring(1);
            if(!seen.add(prop)) continue;
            out.add(new TsCompletionItem(prop, prop, "number", recv + "." + prop,
                entry.atName + " (" + entry.typeTag + ")", TsCompletionItem.Kind.SENSOR,
                caret.replaceStart, 0, score + 50));
        }

        // 2. Classic Mindustry LAccess logic sensor properties (type-filtered for Unit / Building)
        for(String prop : MindustryJavaApi.sensorsForType(resolvedType, privileged)){
            int s = fuzzyScore(caret.prefix, prop);
            if(s < 0) continue;
            if(!seen.add(prop)) continue;
            out.add(new TsCompletionItem(prop, prop, "sensor", recv + "." + prop,
                "LAccess @" + prop, TsCompletionItem.Kind.SENSOR, caret.replaceStart, 0, s + 55));
        }
    }

    /** Match the same live sensor names and receiver constraints in Expr fields and code view. */
    public static int patchSensorScore(TsCatalog.ContentEntry entry, String prefix, String receiverType){
        if("unit".equals(receiverType) && "liquid".equals(entry.typeTag)) return -1;
        if("building".equals(receiverType) && "status".equals(entry.typeTag)) return -1;
        int score = fuzzyScore(prefix, entry.atName.substring(1));
        return score >= 0 ? score : fuzzyScore(prefix, entry.localizedName);
    }

    private static final String[][] UNITPOOL_METHODS = {
        {"bind", "(index)", "void", "Bind unit at slot index (ubind)"},
        {"set", "(index, value)", "void", "Store unit or value at slot index"},
        {"get", "(index)", "unit", "Read unit or value at slot index"},
        {"readFlag", "(index)", "number", "Read @flag of unit at slot index (zero-ubind)"},
        {"writeFlag", "(index, value)", "void", "Write @flag of unit at slot index"},
        {"syncTo", "(mem, base)", "void", "Sync all unit flags to memory/span (dirty-checked)"},
        {"syncFrom", "(mem, base)", "void", "Sync memory/span values back to unit flags"}
    };

    private static final String[][] FLAGLAYOUT_METHODS = {
        {"get", "(unit, \"field\")", "number", "Read named bitfield from unit @flag"},
        {"extract", "(flagVal, \"field\")", "number", "Extract named bitfield from flag integer"},
        {"set", "(unit, \"field\", value)", "void", "Write named bitfield to unit @flag"},
        {"pack", "(v1, v2, ...)", "number", "Pack all layout fields into one flag integer"}
    };

    private static void collectUnitPoolOrLayoutMembers(String recv, String type, TsCaretContext caret,
                                                       List<TsCompletionItem> out, Set<String> seen){
        String[][] methods = "unitpool".equals(type) ? UNITPOOL_METHODS : FLAGLAYOUT_METHODS;
        int rank = methods.length;
        for(String[] m : methods){
            String name = m[0];
            int s = fuzzyScore(caret.prefix, name);
            if(s < 0) continue;
            if(!seen.add(name + "()")) continue;
            out.add(new TsCompletionItem(name + "()", name + "()", m[2],
                recv + "." + name + m[1], m[3],
                TsCompletionItem.Kind.SUBCOMMAND, caret.replaceStart, -1, s + 100 + rank));
            rank--;
        }
    }

    private static String resolveReceiverType(String receiver,
                                              TsDiagnosticsEngine.FastResult fast,
                                              TsDiagnosticsEngine.AnalysisContext ctx){
        if(receiver == null || receiver.isEmpty()) return null;
        String[] parts = receiver.split("\\.");
        if(parts.length == 0) return null;
        String base = parts[0];
        String type = null;
        if("@unit".equals(base)){
            type = "unit";
        }else if("@this".equals(base)){
            type = "building";
        }else{
            if(fast != null && fast.scopeIndex != null){
                TsScopeIndex.Symbol sym = fast.scopeIndex.getVariable(base);
                if(sym != null && !"any".equals(sym.typeName)){
                    type = TsScopeIndex.normalizeType(sym.typeName);
                }
            }
            if(type == null && ctx != null && ctx.linkedBuildings != null && ctx.linkedBuildings.contains(base)){
                type = "building";
            }
        }
        for(int i = 1; i < parts.length; i++){
            String sub = MindustryJavaApi.resolveMemberType(type, parts[i]);
            if(sub == null) return null;
            type = sub;
        }
        return type;
    }

    /**
     * Shared entry point for block-mode and mobile field dialogs so they reuse Code View's
     * exact {@code @} symbol catalog (live content, localized names, built-ins, constants, sensors)
     * and 5-tier fuzzy ranking without maintaining a separate table.
     */
    public static List<TsCompletionItem> completeAtSymbols(String prefix, int replaceStart, int maxResults){
        String q = prefix == null ? "" : prefix;
        TsCaretContext caret = new TsCaretContext(TsCaretContext.Mode.AT_SYMBOL, q, "", replaceStart, false);
        List<TsCompletionItem> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        collectAtCompletions(caret, out, seen);
        Collections.sort(out, new Comparator<TsCompletionItem>(){
            @Override
            public int compare(TsCompletionItem a, TsCompletionItem b){
                int c = Integer.compare(b.score, a.score);
                return c != 0 ? c : a.label.compareTo(b.label);
            }
        });
        int limit = maxResults > 0 ? maxResults : MAX_RESULTS;
        return out.size() > limit ? new ArrayList<>(out.subList(0, limit)) : out;
    }

    private static void collectAtCompletions(TsCaretContext caret, List<TsCompletionItem> out, Set<String> seen){
        String q = caret.prefix;
        String qBare = q.startsWith("@") ? q.substring(1) : q;

        // 1. Live Mindustry content, including mods and map data patches
        for(TsCatalog.ContentEntry entry : TsCatalog.allContentEntries()){
            int s = fuzzyScore(q, entry.atName);
            if(s < 0 && !qBare.isEmpty() && !entry.localizedName.isEmpty()){
                int locScore = fuzzyScore(qBare, entry.localizedName);
                if(locScore >= 0) s = locScore;
            }
            if(s < 0) continue;
            if(!seen.add(entry.atName)) continue;
            int baseBonus = ("item".equals(entry.typeTag) || "liquid".equals(entry.typeTag) || "unit".equals(entry.typeTag)) ? 75 : 52;
            String detail = entry.localizedName.isEmpty() ? ("Mindustry " + entry.typeTag) : (entry.localizedName + " (" + entry.typeTag + ")");
            out.add(new TsCompletionItem(entry.atName, entry.atName, entry.typeTag, entry.atName, detail,
                TsCompletionItem.Kind.CONSTANT, caret.replaceStart, 0, s + baseBonus));
        }

        // 2. Built-in @ global vars & teams (skips items/liquids/units already added above with richer tags)
        for(String v : TsCatalog.BUILTIN_AT_VARS){
            int s = fuzzyScore(q, v);
            if(s < 0) continue;
            if(!seen.add(v)) continue;
            out.add(new TsCompletionItem(v, v, "builtin", v, "Built-in Mindustry variable",
                TsCompletionItem.Kind.AT_VAR, caret.replaceStart, 0, s + 85));
        }

        // 3. Compile-time constants (@__AIR__, @__T1__, etc.)
        for(String c : TsCatalog.compileConstants()){
            int s = fuzzyScore(q, c);
            if(s < 0) continue;
            if(!seen.add(c)) continue;
            out.add(new TsCompletionItem(c, c, "const", c, "LogicSugar compile-time constant",
                TsCompletionItem.Kind.CONSTANT, caret.replaceStart, 0, s + 60));
        }

        // 4. LAccess sensor properties as @prop
        for(String prop : TsCatalog.sensorProperties()){
            String at = "@" + prop;
            int s = fuzzyScore(q, at);
            if(s < 0) continue;
            if(!seen.add(at)) continue;
            out.add(new TsCompletionItem(at, at, "sensor", at, "LAccess sensor property",
                TsCompletionItem.Kind.SENSOR, caret.replaceStart, 0, s + 40));
        }
    }

    private static void collectTypeCompletions(TsCaretContext caret, List<TsCompletionItem> out, Set<String> seen){
        for(String t : TsCatalog.CANONICAL_TYPES){
            int s = fuzzyScore(caret.prefix, t);
            if(s < 0) continue;
            if(!seen.add(t)) continue;
            boolean isJavaType = Character.isUpperCase(t.charAt(0));
            String detail = isJavaType ? "Mindustry Java type (" + t + ")" : "TypeScript / Logic type";
            out.add(new TsCompletionItem(t, t, isJavaType ? "class" : "type", t, detail,
                TsCompletionItem.Kind.TYPE, caret.replaceStart, 0, s + (isJavaType ? 110 : 100)));
        }
    }

    private static int scoreScopeCandidate(TsCaretContext caret, String name, boolean forced, int[] replaceStartOut){
        boolean useHyphen = caret.hasHyphenPrefix() && name.indexOf('-') >= 0;
        if(useHyphen){
            replaceStartOut[0] = caret.hyphenReplaceStart;
            return fuzzyScore(caret.hyphenPrefix, name);
        }
        if(!forced && caret.prefix.isEmpty() && caret.hasHyphenPrefix()){
            return -1;
        }
        replaceStartOut[0] = caret.replaceStart;
        return fuzzyScore(caret.prefix, name);
    }

    private static void collectScopeCompletions(TsCaretContext caret, TsDiagnosticsEngine.FastResult fast,
                                                TsDiagnosticsEngine.AnalysisContext ctx, boolean forced,
                                                List<TsCompletionItem> out, Set<String> seen){
        int[] repStart = new int[1];
        if(fast != null && fast.scopeIndex != null){
            for(TsScopeIndex.Symbol sym : fast.scopeIndex.allVariables()){
                int s = scoreScopeCandidate(caret, sym.name, forced, repStart);
                if(s < 0) continue;
                if(!seen.add(sym.name)) continue;
                TsCompletionItem.Kind kind = sym.kind == TsScopeIndex.SymbolKind.PARAM
                    ? TsCompletionItem.Kind.PARAM
                    : (sym.kind == TsScopeIndex.SymbolKind.CONST ? TsCompletionItem.Kind.CONST_VAR : TsCompletionItem.Kind.VAR);
                out.add(new TsCompletionItem(sym.name, sym.name, sym.typeName, sym.name + ": " + sym.typeName,
                    "Line " + sym.line, kind, repStart[0], 0, s + 120));
            }
            for(Map.Entry<String, Integer> lbl : fast.scopeIndex.allLabels().entrySet()){
                String lname = lbl.getKey();
                int s = scoreScopeCandidate(caret, lname, forced, repStart);
                if(s < 0) continue;
                if(!seen.add(lname)) continue;
                out.add(new TsCompletionItem(lname, lname, "label", lname + ":",
                    "Jump label (line " + lbl.getValue() + ")", TsCompletionItem.Kind.CONSTANT, repStart[0], 0, s + 112));
            }
            for(TsScopeIndex.Symbol fn : fast.scopeIndex.allFunctions()){
                int s = scoreScopeCandidate(caret, fn.name, forced, repStart);
                if(s < 0) continue;
                if(!seen.add(fn.name)) continue;
                String insert = fn.name + "()";
                int cursorOff = fn.arity > 0 ? -1 : 0;
                out.add(new TsCompletionItem(fn.name, insert, fn.typeName, fn.name + fn.signature,
                    "User function (line " + fn.line + ")", TsCompletionItem.Kind.FUNC, repStart[0], cursorOff, s + 115));
            }
        }

        if(ctx != null && ctx.linkedBuildings != null){
            for(String link : ctx.linkedBuildings){
                int s = scoreScopeCandidate(caret, link, forced, repStart);
                if(s < 0) continue;
                if(!seen.add(link)) continue;
                out.add(new TsCompletionItem(link, link, "building", link, "Linked processor building",
                    TsCompletionItem.Kind.VAR, repStart[0], 0, s + 110));
            }
        }
        if(ctx != null && ctx.libraryFunctions != null){
            for(String libFn : ctx.libraryFunctions){
                int s = scoreScopeCandidate(caret, libFn, forced, repStart);
                if(s < 0) continue;
                if(!seen.add(libFn)) continue;
                Integer arityObj = ctx.libraryArity != null ? ctx.libraryArity.get(libFn) : null;
                int arity = arityObj != null ? arityObj : 0;
                out.add(new TsCompletionItem(libFn, libFn + "()", "lib", libFn + "(...)",
                    "Function Library", TsCompletionItem.Kind.FUNC, repStart[0], arity > 0 ? -1 : 0, s + 95));
            }
        }
    }

    private static void collectNamespaceAndCommandCompletions(TsCaretContext caret, boolean privileged,
                                                              List<TsCompletionItem> out, Set<String> seen){
        // Namespaces (draw, control, ucontrol, ulocate, lookup, Math, world namespaces)
        addNamespace(caret, "ucontrol", "Unit control commands", out, seen);
        addNamespace(caret, "draw", "Display draw commands", out, seen);
        addNamespace(caret, "control", "Building control commands", out, seen);
        addNamespace(caret, "ulocate", "Unit locate commands", out, seen);
        addNamespace(caret, "lookup", "Content lookup by ID", out, seen);
        addNamespace(caret, "Math", "Math & trig functions", out, seen);
        if(privileged){
            addNamespace(caret, "getblock", "World tile getter", out, seen);
            addNamespace(caret, "setblock", "World tile setter", out, seen);
            addNamespace(caret, "setrule", "World rule setter", out, seen);
            addNamespace(caret, "message", "World message overlay", out, seen);
            addNamespace(caret, "cutscene", "World camera cutscene", out, seen);
            addNamespace(caret, "fetch", "World entity fetch", out, seen);
            addNamespace(caret, "setmarker", "World marker control", out, seen);
        }

        // Flat commands
        for(TsCatalog.FunctionSpec fn : TsCatalog.FUNCTIONS.values()){
            if(fn.privileged && !privileged) continue;
            if(fn.name.startsWith("__")) continue; // hide __raw / __debug unless explicitly typed
            int s = fuzzyScore(caret.prefix, fn.name);
            if(s < 0) continue;
            if(!seen.add(fn.name)) continue;
            String insert = fn.name + "()";
            int cursorOff = fn.inParams.length > 0 ? -1 : 0;
            String typeTag = fn.outParams.length == 0 ? "void" : (fn.outParams.length == 1 ? fn.outParams[0] : "tuple");
            out.add(new TsCompletionItem(fn.name, insert, typeTag, fn.name + fn.signature(),
                fn.detail, TsCompletionItem.Kind.COMMAND, caret.replaceStart, cursorOff, s + 75));
        }
    }

    private static void addNamespace(TsCaretContext caret, String name, String detail,
                                     List<TsCompletionItem> out, Set<String> seen){
        int s = fuzzyScore(caret.prefix, name);
        if(s < 0 || !seen.add(name)) return;
        out.add(new TsCompletionItem(name, name + ".", "ns", name + ".<subcommand>", detail,
            TsCompletionItem.Kind.NAMESPACE, caret.replaceStart, 0, s + 90));
    }

    private static void collectKeywordAndSnippetCompletions(TsCaretContext caret, CodeLanguage lang, List<TsCompletionItem> out, Set<String> seen){
        if(lang == CodeLanguage.PYTHON){
            addSnippet(caret, "if", "if $0:\n  pass", 0, "if cond:", "Conditional block", out, seen);
            addSnippet(caret, "while", "while $0:\n  pass", 0, "while cond:", "While loop", out, seen);
            addSnippet(caret, "for", "for i in range($0):\n  pass", 0, "for i in range(n):", "Counted for loop", out, seen);
            addSnippet(caret, "unitfor", "for u in unitfor(4, @poly):\n  $0", 0, "for u in unitfor(n, @type):", "Iterate claimed units", out, seen);
            addSnippet(caret, "match", "match $0:\n  case 0:\n    pass\n  case _:\n    pass", 0, "match x: case ...", "Match statement", out, seen);
            addSnippet(caret, "def", "def $0(a, b):\n  return a", 0, "def name(args):", "Define reusable function", out, seen);
            for(String kw : new String[]{"elif", "else", "return", "break", "continue", "pass"}){
                int s = fuzzyScore(caret.prefix, kw);
                if(s < 0 || !seen.add(kw)) continue;
                out.add(new TsCompletionItem(kw, kw + ("return".equals(kw) ? " " : ""), "kw", kw, "Python keyword",
                    TsCompletionItem.Kind.KEYWORD, caret.replaceStart, 0, s + 70));
            }
            return;
        }
        if(lang == CodeLanguage.CPP){
            addSnippet(caret, "if", "if ($0) {\n  \n}", 0, "if (...) { ... }", "Conditional block", out, seen);
            addSnippet(caret, "while", "while ($0) {\n  \n}", 0, "while (...) { ... }", "While loop", out, seen);
            addSnippet(caret, "for", "for (int i = 0; i < 10; i++) {\n  $0\n}", 0, "for (int i = 0; i < n; i++)", "Counted for loop", out, seen);
            addSnippet(caret, "unitfor", "for (auto u : unitfor(4, @poly)) {\n  $0\n}", 0, "for (auto u : unitfor(n, @type))", "Iterate claimed units", out, seen);
            addSnippet(caret, "switch", "switch ($0) {\n  case 0:\n    break;\n  default:\n    break;\n}", 0, "switch (x) { case ... }", "Switch branch", out, seen);
            addSnippet(caret, "auto", "auto $0 = 0;", 0, "auto x = ...;", "Variable declaration", out, seen);
            for(String kw : new String[]{"int", "double", "bool", "void", "const", "else", "return", "break", "continue", "goto"}){
                int s = fuzzyScore(caret.prefix, kw);
                if(s < 0 || !seen.add(kw)) continue;
                String insert = ("break".equals(kw) || "continue".equals(kw)) ? kw + ";" : kw + " ";
                out.add(new TsCompletionItem(kw, insert, "kw", kw, "C++ keyword",
                    TsCompletionItem.Kind.KEYWORD, caret.replaceStart, 0, s + 70));
            }
            return;
        }
        addSnippet(caret, "if", "if ($0) {\n  \n}", 0, "if (...) { ... }", "Conditional block", out, seen);
        addSnippet(caret, "while", "while ($0) {\n  \n}", 0, "while (...) { ... }", "While loop", out, seen);
        addSnippet(caret, "for", "for (let i = 0; i < 10; i++) {\n  $0\n}", 0, "for (let i = 0; i < n; i++)", "Counted for loop", out, seen);
        addSnippet(caret, "unitfor", "for (const u of unitfor(4, @poly)) {\n  $0\n}", 0, "for (const u of unitfor(n, @type))", "Iterate claimed units", out, seen);
        addSnippet(caret, "switch", "switch ($0) {\n  case 0:\n    break;\n  default:\n    break;\n}", 0, "switch (x) { case ... }", "Switch branch", out, seen);
        addSnippet(caret, "function", "function $0(a: number): number {\n  return a;\n}", 0, "function name(...): type", "Define reusable function", out, seen);

        for(String kw : new String[]{"let", "const", "var", "else", "return", "break", "continue", "goto", "type"}){
            int s = fuzzyScore(caret.prefix, kw);
            if(s < 0 || !seen.add(kw)) continue;
            String insert = ("break".equals(kw) || "continue".equals(kw)) ? kw + ";" : kw + " ";
            out.add(new TsCompletionItem(kw, insert, "kw", kw, "TypeScript keyword",
                TsCompletionItem.Kind.KEYWORD, caret.replaceStart, 0, s + 80));
        }
    }

    private static void collectExprKeywords(TsCaretContext caret, List<TsCompletionItem> out, Set<String> seen){
        for(String kw : new String[]{"true", "false", "null"}){
            int s = fuzzyScore(caret.prefix, kw);
            if(s < 0 || !seen.add(kw)) continue;
            out.add(new TsCompletionItem(kw, kw, "lit", kw, "Literal",
                TsCompletionItem.Kind.KEYWORD, caret.replaceStart, 0, s + 60));
        }
    }

    private static void addSnippet(TsCaretContext caret, String label, String insert, int cursorOff,
                                   String sig, String detail, List<TsCompletionItem> out, Set<String> seen){
        int s = fuzzyScore(caret.prefix, label);
        if(s < 0 || !seen.add(label)) return;
        out.add(new TsCompletionItem(label, insert, "snip", sig, detail,
            TsCompletionItem.Kind.SNIPPET, caret.replaceStart, cursorOff, s + 85));
    }

    /**
     * Contiguous whole-text match score:
     * exact (1000) > case-insensitive exact (900) > prefix (750/700) > word-boundary substring (450) > contiguous substring (250).
     * Strips a shared leading '@' so "@oct" matches "@spiroct" and "@ir" matches "@air" as contiguous substrings,
     * while rejecting non-contiguous scattered character matches (e.g. "@oct" will NOT match "@blockCount").
     * Returns -1 if not matched.
     */
    public static int fuzzyScore(String query, String candidate){
        if(candidate == null || candidate.isEmpty()) return -1;
        if(query == null || query.isEmpty()) return 10;
        String q = query;
        String c = candidate;
        if(q.startsWith("@") && c.startsWith("@")){
            q = q.substring(1);
            c = c.substring(1);
            if(q.isEmpty()) return 10;
            if(c.isEmpty()) return -1;
        }
        if(c.equals(q)) return 1000;
        String ql = q.toLowerCase(Locale.ROOT);
        String cl = c.toLowerCase(Locale.ROOT);
        if(cl.equals(ql)) return 900;
        if(c.startsWith(q)) return 750 - Math.min(200, c.length() - q.length());
        if(cl.startsWith(ql)) return 700 - Math.min(200, c.length() - q.length());
        int sub = cl.indexOf(ql);
        if(sub >= 0){
            boolean boundary = sub > 0 && (c.charAt(sub - 1) == '_' || c.charAt(sub - 1) == '-'
                || Character.isUpperCase(c.charAt(sub)));
            return (boundary ? 450 : 250) - Math.min(100, sub * 5);
        }
        return -1;
    }
}

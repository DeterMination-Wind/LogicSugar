package logicsugar.assist.ts;

import logicsugar.assist.expr.ExprCompiler;
import mindustry.logic.SugarCompiler;
import mindustry.logic.SugarDebugLines;
import mindustry.logic.SugarStatements;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Emits clean, idiomatic TypeScript from LogicSugar source text (as returned by
 * {@code SugarCanvas.save()} or {@code SugarDecompiler.openingSource(...)}).
 *
 * <p>Automatically strips entry-skip ({@code set @counter 0}) and any carrier lines
 * ({@code set __ls_sugar ...} / {@code set __ls_lib ...}), preserves comments, and falls back
 * to {@code __debug("...")} / {@code __raw("...")} for lossless round-tripping of MDT debug lines
 * and unknown third-party mod opcodes.
 */
public final class SugarToTs{
    public static final class EmitResult{
        public final String tsCode;
        public final TsSourceMap sourceMap;
        public final List<TsDiagnostic> warnings;

        public EmitResult(String tsCode, TsSourceMap sourceMap, List<TsDiagnostic> warnings){
            this.tsCode = tsCode;
            this.sourceMap = sourceMap;
            this.warnings = warnings;
        }
    }

    private enum BlockKind{
        NORMAL,
        SWITCH,
        FUNC,
        RAW
    }

    private final StringBuilder out = new StringBuilder();
    private final TsSourceMap sourceMap = new TsSourceMap();
    private final List<TsDiagnostic> warnings = new ArrayList<>();
    private final Deque<BlockKind> blockStack = new ArrayDeque<>();
    private final Deque<String> pendingBlockTail = new ArrayDeque<>();
    private final Set<String> declaredVars = new HashSet<>();
    private final Set<String> knownHyphenVars = new HashSet<>();
    private final Set<Integer> jumpLabelIndices = new HashSet<>();
    private final java.util.Map<Integer, String> customLabelNames;
    private final java.util.Map<Integer, String> resolvedLabelNames = new java.util.LinkedHashMap<>();
    private int indent = 0;
    private int currentTsLine = 1;
    private final CodeLanguage lang;
    private final Deque<Boolean> switchCaseStack = new ArrayDeque<>();
    private boolean blockHasBody = false;

    private SugarToTs(CodeLanguage lang, java.util.Map<Integer, String> customLabelNames){
        this.lang = lang == null ? CodeLanguage.TS : lang;
        this.customLabelNames = customLabelNames == null ? java.util.Collections.<Integer, String>emptyMap() : customLabelNames;
    }

    private void resolveUniqueLabelNames(){
        resolvedLabelNames.clear();
        if(jumpLabelIndices.isEmpty()) return;
        java.util.List<Integer> sorted = new ArrayList<>(jumpLabelIndices);
        java.util.Collections.sort(sorted);
        Set<String> used = new HashSet<>();
        // Pass 1: honor valid custom label names first (skipping collisions)
        for(int idx : sorted){
            String custom = customLabelNames.get(idx);
            if(custom != null && !custom.isEmpty() && !used.contains(custom)){
                resolvedLabelNames.put(idx, custom);
                used.add(custom);
            }
        }
        // Pass 2: assign guaranteed-unique fallback names for remaining indices
        for(int idx : sorted){
            if(resolvedLabelNames.containsKey(idx)) continue;
            String base = "L" + idx;
            String candidate = base;
            int suffix = 2;
            while(used.contains(candidate)){
                candidate = base + "_" + (suffix++);
            }
            resolvedLabelNames.put(idx, candidate);
            used.add(candidate);
        }
    }

    private String labelNameFor(int idx){
        String resolved = resolvedLabelNames.get(idx);
        if(resolved != null && !resolved.isEmpty()) return resolved;
        String custom = customLabelNames.get(idx);
        return (custom != null && !custom.isEmpty()) ? custom : ("L" + idx);
    }

    public static EmitResult emit(String sugarCode, boolean privileged){
        return emit(sugarCode, privileged, CodeLanguage.TS, null);
    }

    public static EmitResult emit(String sugarCode, boolean privileged, CodeLanguage lang){
        return emit(sugarCode, privileged, lang, null);
    }

    /** Extracts persisted {@code # @ls-label <idx> <name>} metadata lines from Sugar source text. */
    public static java.util.Map<Integer, String> extractLabelNames(String sugarCode){
        java.util.Map<Integer, String> out = new java.util.LinkedHashMap<>();
        if(sugarCode == null || sugarCode.isEmpty()) return out;
        String[] lines = sugarCode.split("\\r?\\n", -1);
        for(String raw : lines){
            String t = raw.trim();
            if(t.startsWith("# @ls-label ")){
                String rest = t.substring("# @ls-label ".length()).trim();
                int sp = rest.indexOf(' ');
                if(sp > 0 && sp + 1 < rest.length()){
                    try{
                        int idx = Integer.parseInt(rest.substring(0, sp).trim());
                        String name = rest.substring(sp + 1).trim();
                        if(idx >= 0 && !name.isEmpty()) out.put(idx, name);
                    }catch(NumberFormatException ignored){
                    }
                }
            }
        }
        return out;
    }

    /**
     * Extracts jump label names from imported text: prefers persisted {@code # @ls-label <idx> <name>}
     * metadata lines, and falls back to vanilla mlog standalone {@code label:} definitions.
     */
    public static java.util.Map<Integer, String> extractLabelNamesFromImport(String text){
        java.util.Map<Integer, String> out = extractLabelNames(text);
        if(!out.isEmpty() || text == null || text.isEmpty()) return out;
        String[] lines = text.split("\r?\n", -1);
        int stmtIdx = 0;
        for(String raw : lines){
            String t = raw.trim();
            if(t.isEmpty() || t.startsWith("#")) continue;
            if(t.endsWith(":") && t.length() > 1){
                String candidate = t.substring(0, t.length() - 1);
                if(isVanillaLabelName(candidate)){
                    out.putIfAbsent(stmtIdx, candidate);
                    continue;
                }
            }
            stmtIdx++;
        }
        return out;
    }

    private static boolean isVanillaLabelName(String name){
        if(name == null || name.isEmpty()) return false;
        char c0 = name.charAt(0);
        if(!(Character.isLetter(c0) || c0 == '_')) return false;
        for(int i = 1; i < name.length(); i++){
            char c = name.charAt(i);
            if(!(Character.isLetterOrDigit(c) || c == '_' || c == '-')) return false;
        }
        return true;
    }

    public static EmitResult emit(String sugarCode, boolean privileged, CodeLanguage lang,
                                  java.util.Map<Integer, String> customLabelNames){
        java.util.Map<Integer, String> mergedLabels = new java.util.LinkedHashMap<>(extractLabelNames(sugarCode));
        if(customLabelNames != null) mergedLabels.putAll(customLabelNames);
        SugarToTs emitter = new SugarToTs(lang, mergedLabels);
        if(sugarCode == null || sugarCode.isEmpty()){
            return new EmitResult("", emitter.sourceMap, emitter.warnings);
        }
        // Strip carrier lines & internal markers FIRST, capturing expr card/chain hints
        StringBuilder preFiltered = new StringBuilder(sugarCode.length());
        String[] preLines = sugarCode.split("\\r?\\n", -1);
        List<ExprHint> exprHints = new ArrayList<>();
        int preStmtCount = 0;
        for(int i = 0; i < preLines.length; i++){
            String t = preLines[i].trim();
            if(t.startsWith("# @ls-expr-card-chain ")){
                String[] pair = parseExprMarker(t, "# @ls-expr-card-chain ");
                if(pair != null && preStmtCount > 0){
                    exprHints.add(new ExprHint(preStmtCount - 1, pair[0], pair[1], true));
                }
                continue;
            }
            if(t.startsWith("# @ls-expr-card ")){
                String[] pair = parseExprMarker(t, "# @ls-expr-card ");
                if(pair != null && preStmtCount > 0){
                    exprHints.add(new ExprHint(preStmtCount - 1, pair[0], pair[1], false));
                }
                continue;
            }
            if(t.startsWith("# @logic-sugar-") || t.startsWith("# @ls-expr-card") || t.startsWith("# @ls-label ") || t.startsWith("# @ls-printraw ")
                || t.startsWith("set __ls_sugar") || t.startsWith("set __ls_lib")){
                continue;
            }
            if(!t.isEmpty() && !t.startsWith("#")){
                preStmtCount++;
            }
            if(preFiltered.length() > 0) preFiltered.append('\n');
            preFiltered.append(preLines[i]);
        }
        String cleaned = SugarCompiler.withoutEntrySkip(preFiltered.toString());
        String[] rawLines = cleaned.split("\\r?\\n", -1);
        List<String> stmtLines = new ArrayList<>();
        for(int i = 0; i < rawLines.length; i++){
            String t = rawLines[i].trim();
            if(t.isEmpty() || t.startsWith("#")) continue;
            stmtLines.add(t);
        }
        int totalSugarStmts = stmtLines.size();
        for(int i = 0; i < totalSugarStmts; i++){
            String t = stmtLines.get(i);
            if(t.startsWith("jump ")){
                List<String> jtok = tokenizeMlogLine(t);
                if(jtok.size() >= 2){
                    try{
                        int dest = Integer.parseInt(jtok.get(1));
                        if(dest >= 0 && dest < totalSugarStmts){
                            String targetLine = stmtLines.get(dest);
                            // Never emit a label right before switch case/default/elif/else/blockend
                            if(!(targetLine.startsWith("case ") || targetLine.equals("default")
                                || targetLine.startsWith("elif ") || targetLine.equals("else")
                                || targetLine.equals("blockend"))){
                                emitter.jumpLabelIndices.add(dest);
                            }
                        }else if(dest == totalSugarStmts){
                            emitter.jumpLabelIndices.add(dest);
                        }
                    }catch(NumberFormatException ignored){
                    }
                }
            }
        }
        java.util.Map<Integer, FoldedExpr> foldedChains = buildFoldedExprChains(stmtLines, exprHints, emitter.jumpLabelIndices);
        emitter.prescanKnownHyphenVars(stmtLines);
        emitter.resolveUniqueLabelNames();
        int sugarIdx = 0;
        int skipUntilSugarIdx = -1;
        for(int i = 0; i < rawLines.length; i++){
            String trimmed = rawLines[i].trim();
            if(trimmed.isEmpty()) continue;
            if(trimmed.startsWith("#")){
                emitter.writeLine((emitter.lang == CodeLanguage.PYTHON ? "#" : "//") + trimmed.substring(1), -1);
                continue;
            }
            if(sugarIdx <= skipUntilSugarIdx){
                sugarIdx++;
                continue;
            }
            if(emitter.jumpLabelIndices.contains(sugarIdx)){
                emitter.writeLine(":" + emitter.labelNameFor(sugarIdx), -1);
            }
            int peepholeEnd = emitter.tryEmitPeephole(stmtLines, foldedChains, sugarIdx);
            if(peepholeEnd >= sugarIdx){
                skipUntilSugarIdx = peepholeEnd;
                sugarIdx++;
                continue;
            }
            FoldedExpr folded = foldedChains.get(sugarIdx);
            if(folded != null){
                String lhs = folded.dest;
                String prefix = (!lhs.contains("[") && !lhs.startsWith("@") && emitter.declaredVars.add(lhs)) ? emitter.declKeyword() : "";
                int tsLine = emitter.currentTsLine;
                emitter.writeStmt(prefix + lhs + " = " + emitter.formatExpr(TsExprBridge.fromSugarExpr(folded.expr, emitter.lang)), -1);
                emitter.sourceMap.add(tsLine, folded.startIdx, folded.endIdx + 1);
                skipUntilSugarIdx = folded.endIdx;
                sugarIdx++;
                continue;
            }
            emitter.emitSugarLine(trimmed, sugarIdx);
            sugarIdx++;
        }
        // Close any unclosed blocks defensively
        while(!emitter.blockStack.isEmpty()){
            emitter.closeBlock(-1);
        }
        if(emitter.jumpLabelIndices.contains(totalSugarStmts)){
            emitter.writeLine(":" + emitter.labelNameFor(totalSugarStmts), -1);
        }
        String text = emitter.out.toString();
        if(text.endsWith("\n")) text = text.substring(0, text.length() - 1);
        return new EmitResult(text, emitter.sourceMap, emitter.warnings);
    }

    private void emitSugarLine(String line, int sugarIdx){
        // MDT debug lines: lossless passthrough
        if(SugarDebugLines.startsWithDebugOpcode(line)){
            writeLine("__debug(" + TsExprBridge.quoteMlog(line) + ");", sugarIdx);
            return;
        }

        // ExprTextImport style line: `x = a + b` or `arr[i] = expr`
        int eqIdx = findTopLevelAssign(line);
        if(eqIdx > 0){
            String lhs = line.substring(0, eqIdx).trim();
            String rhs = line.substring(eqIdx + 1).trim();
            if(!lhs.contains(" ") || lhs.contains("[")){
                String prefix = (!lhs.contains("[") && !lhs.startsWith("@") && declaredVars.add(lhs)) ? declKeyword() : "";
                writeStmt(prefix + lhs + " = " + formatExpr(TsExprBridge.fromSugarExpr(rhs, lang)), sugarIdx);
                return;
            }
        }

        List<String> tok = tokenizeMlogLine(line);
        if(tok.isEmpty()) return;
        sanitizeTempRegisters(tok);
        String op = tok.get(0);

        // Structured Sugar control flow
        if("ifbegin".equals(op) || "ifbeginc".equals(op)){
            String cond = parseSugarCond(tok, 1);
            writeLine(lang == CodeLanguage.PYTHON ? ("if " + pyCond(cond) + ":") : ("if (" + cond + ") {"), sugarIdx);
            indent++;
            blockStack.push(BlockKind.NORMAL); pendingBlockTail.push("");
            return;
        }
        if("elif".equals(op)){
            if(lang == CodeLanguage.PYTHON && !blockHasBody){
                writeLine("pass", -1);
            }
            indent = Math.max(0, indent - 1);
            String cond = parseSugarCond(tok, 1);
            writeLine(lang == CodeLanguage.PYTHON ? ("elif " + pyCond(cond) + ":") : ("} else if (" + cond + ") {"), sugarIdx);
            indent++;
            blockHasBody = false;
            return;
        }
        if("else".equals(op)){
            if(lang == CodeLanguage.PYTHON && !blockHasBody){
                writeLine("pass", -1);
            }
            indent = Math.max(0, indent - 1);
            writeLine(lang == CodeLanguage.PYTHON ? "else:" : "} else {", sugarIdx);
            indent++;
            blockHasBody = false;
            return;
        }
        if("whilebegin".equals(op) || "whilebeginc".equals(op)){
            String cond = parseSugarCond(tok, 1);
            writeLine(lang == CodeLanguage.PYTHON ? ("while " + pyCond(cond) + ":") : ("while (" + cond + ") {"), sugarIdx);
            indent++;
            blockStack.push(BlockKind.NORMAL); pendingBlockTail.push("");
            return;
        }
        if("forbegin".equals(op) || "forbeginc".equals(op)){
            String var = get(tok, 1, "i");
            String init = get(tok, 2, "~");
            String step = get(tok, 3, "~");
            String mode = get(tok, 4, "lessThan");
            declaredVars.add(var);
            String pyRangeBound = null;
            if(lang == CodeLanguage.PYTHON && !"~".equals(init) && !"~".equals(step)){
                boolean negStep = step.startsWith("-");
                if(!negStep && ("lessThan".equals(mode) || "lessThanEq".equals(mode))){
                    String cmp = get(tok, 5, "0");
                    pyRangeBound = "lessThanEq".equals(mode) ? (cmp + " + 1") : cmp;
                }else if(negStep && ("greaterThan".equals(mode) || "greaterThanEq".equals(mode))){
                    String cmp = get(tok, 5, "0");
                    pyRangeBound = "greaterThanEq".equals(mode) ? (cmp + " - 1") : cmp;
                }else if("expr".equals(mode) || "exprsc".equals(mode)){
                    String rawExpr = TsExprBridge.fromSugarExpr(unquote(get(tok, 5, "true"))).trim();
                    if(rawExpr.startsWith(var + " ")){
                        String rest = rawExpr.substring(var.length()).trim();
                        if(!negStep && rest.startsWith("<= ")){
                            pyRangeBound = rest.substring(3).trim() + " + 1";
                        }else if(!negStep && rest.startsWith("< ")){
                            pyRangeBound = rest.substring(2).trim();
                        }else if(negStep && rest.startsWith(">= ")){
                            pyRangeBound = rest.substring(3).trim() + " - 1";
                        }else if(negStep && rest.startsWith("> ")){
                            pyRangeBound = rest.substring(2).trim();
                        }
                    }
                }
            }
            if(pyRangeBound != null){
                String rangeArgs = "1".equals(step)
                    ? (init + ", " + pyRangeBound)
                    : (init + ", " + pyRangeBound + ", " + step);
                writeLine("for " + var + " in range(" + rangeArgs + "):", sugarIdx);
            }else if(lang == CodeLanguage.PYTHON){
                String condPart = ("expr".equals(mode) || "exprsc".equals(mode))
                    ? pyCond(TsExprBridge.fromSugarExpr(unquote(get(tok, 5, "true")), lang))
                    : (var + " " + TsExprBridge.fromConditionOp(mode) + " " + get(tok, 5, "0"));
                if(!"~".equals(init)) writeLine(var + " = " + init, sugarIdx);
                writeLine("while " + condPart + ":", sugarIdx);
                String tailStep = "";
                if(!"~".equals(step)){
                    if(step.startsWith("-")) tailStep = var + " -= " + step.substring(1);
                    else tailStep = var + " += " + step;
                }
                indent++;
                blockStack.push(BlockKind.NORMAL);
                pendingBlockTail.push(tailStep);
                return;
            }else{
                String initKw = lang == CodeLanguage.CPP ? "int " : "let ";
                String initPart = "~".equals(init) ? "" : (initKw + var + " = " + init);
                String condPart;
                if("expr".equals(mode) || "exprsc".equals(mode)){
                    condPart = TsExprBridge.fromSugarExpr(unquote(get(tok, 5, "true")));
                }else{
                    String cmp = get(tok, 5, "0");
                    condPart = var + " " + TsExprBridge.fromConditionOp(mode) + " " + cmp;
                }
                String stepPart;
                if("~".equals(step)) stepPart = "";
                else if("1".equals(step)) stepPart = var + "++";
                else if("-1".equals(step)) stepPart = var + "--";
                else if(step.startsWith("-")) stepPart = var + " -= " + step.substring(1);
                else stepPart = var + " += " + step;
                writeLine("for (" + initPart + "; " + condPart + "; " + stepPart + ") {", sugarIdx);
            }
            indent++;
            blockStack.push(BlockKind.NORMAL); pendingBlockTail.push("");
            return;
        }
        if("unitfor".equals(op) || "unitforc".equals(op)){
            String cnt = get(tok, 1, "1");
            String type = get(tok, 2, "@poly");
            String var = get(tok, 3, "u");
            if(!isSafeCodeAtom(cnt) || !isSafeCodeAtom(type) || !isSafeDeclTarget(var)){
                writeLine("__raw(" + TsExprBridge.quoteMlog(line) + ");", sugarIdx);
                blockStack.push(BlockKind.RAW); pendingBlockTail.push("");
                return;
            }
            String mode = get(tok, 5, "normal");
            String args = cnt + ", " + type + (("strict".equals(mode) || "force".equals(mode)) ? (", \"" + mode + "\"") : "");
            declaredVars.add(var);
            if(lang == CodeLanguage.PYTHON){
                writeLine("for " + var + " in unitfor(" + args + "):", sugarIdx);
            }else if(lang == CodeLanguage.CPP){
                writeLine("for (auto " + var + " : unitfor(" + args + ")) {", sugarIdx);
            }else{
                writeLine("for (const " + var + " of unitfor(" + args + ")) {", sugarIdx);
            }
            indent++;
            blockStack.push(BlockKind.NORMAL); pendingBlockTail.push("");
            return;
        }
        if("switchbegin".equals(op) || "switchbeginc".equals(op)){
            String val = get(tok, 1, "i");
            writeLine(lang == CodeLanguage.PYTHON ? ("match " + val + ":") : ("switch (" + val + ") {"), sugarIdx);
            indent++;
            blockStack.push(BlockKind.SWITCH); pendingBlockTail.push("");
            switchCaseStack.push(Boolean.FALSE);
            return;
        }
        if("case".equals(op)){
            if(!switchCaseStack.isEmpty() && Boolean.TRUE.equals(switchCaseStack.peek())) indent = Math.max(0, indent - 1);
            writeLine("case " + get(tok, 1, "0") + ":", sugarIdx);
            indent++;
            if(!switchCaseStack.isEmpty()){ switchCaseStack.pop(); switchCaseStack.push(Boolean.TRUE); }
            return;
        }
        if("default".equals(op)){
            if(!switchCaseStack.isEmpty() && Boolean.TRUE.equals(switchCaseStack.peek())) indent = Math.max(0, indent - 1);
            writeLine(lang == CodeLanguage.PYTHON ? "case _:" : "default:", sugarIdx);
            indent++;
            if(!switchCaseStack.isEmpty()){ switchCaseStack.pop(); switchCaseStack.push(Boolean.TRUE); }
            return;
        }
        if("funcdef".equals(op) || "funcdefc".equals(op)){
            String name = unquote(get(tok, 1, "func"));
            String paramsRaw = unquote(get(tok, 2, "~"));
            String params = "~".equals(paramsRaw) ? "" : paramsRaw.replace(",", ", ");
            String retSuffix = "";
            if(tok.size() >= 5){
                String retToken = tok.get(3);
                if("~".equals(retToken) || "void".equals(retToken) || "none".equals(retToken)){
                    retSuffix = ": void";
                }else if("value".equals(retToken) || "val".equals(retToken)){
                    retSuffix = ": any";
                }
            }
            if(lang == CodeLanguage.PYTHON){
                String pyRet = retSuffix.contains("void") ? " -> None" : "";
                writeLine("def " + name + "(" + params + ")" + pyRet + ":", sugarIdx);
            }else if(lang == CodeLanguage.CPP){
                String cppRet = retSuffix.contains("void") ? "void " : "auto ";
                StringBuilder cppParams = new StringBuilder();
                if(!params.isEmpty()){
                    String[] ps = params.split(",");
                    for(int k = 0; k < ps.length; k++){
                        if(k > 0) cppParams.append(", ");
                        cppParams.append("auto ").append(ps[k].trim());
                    }
                }
                writeLine(cppRet + name + "(" + cppParams + ") {", sugarIdx);
            }else{
                writeLine("function " + name + "(" + params + ")" + retSuffix + " {", sugarIdx);
            }
            indent++;
            blockStack.push(BlockKind.FUNC); pendingBlockTail.push("");
            return;
        }
        if("funccall".equals(op)){
            String name = get(tok, 1, "func");
            String rawArgs = unquote(get(tok, 2, "")).trim();
            String args = rawArgs.isEmpty() ? "" : formatExpr(TsExprBridge.fromSugarExpr(rawArgs, lang));
            String res = get(tok, 3, "~");
            if("~".equals(res) || res.isEmpty()){
                writeLine(name + "(" + args + ");", sugarIdx);
            }else{
                writeLine(assignPrefix(res) + name + "(" + args + ");", sugarIdx);
            }
            return;
        }
        if("datacall".equals(op)){
            // Real DataCallStatement format: datacall <operation> <destination|~> "<arguments>"
            String operation = get(tok, 1, "op");
            String res = get(tok, 2, "~");
            String rawArgs = mindustry.logic.SugarStatements.unescapeQuoted(unquote(get(tok, 3, ""))).trim();
            String args = rawArgs.isEmpty() ? "" : formatExpr(TsExprBridge.fromSugarExpr(rawArgs, lang));
            int comma = findTopLevelComma(args);
            String callExpr;
            if(comma > 0){
                String recv = args.substring(0, comma).trim();
                String rest = args.substring(comma + 1).trim();
                callExpr = recv + "." + operation + "(" + rest + ")";
            }else if(!args.isEmpty()){
                callExpr = args.trim() + "." + operation + "()";
            }else{
                callExpr = operation + "()";
            }
            if("~".equals(res) || res.isEmpty()){
                writeLine(callExpr + ";", sugarIdx);
            }else{
                writeLine(assignPrefix(res) + callExpr + ";", sugarIdx);
            }
            return;
        }
        if("return".equals(op)){
            String expr = unquote(get(tok, 1, ""));
            if(expr.isEmpty()){
                writeLine("return;", sugarIdx);
            }else{
                writeLine("return " + formatExpr(TsExprBridge.fromSugarExpr(expr, lang)) + ";", sugarIdx);
            }
            return;
        }
        if("break".equals(op)){
            writeLine("break;", sugarIdx);
            return;
        }
        if("continue".equals(op)){
            writeLine("continue;", sugarIdx);
            return;
        }
        if("workerbegin".equals(op) || "workerbeginc".equals(op)){
            String target = get(tok, 1, "processor1");
            if(lang == CodeLanguage.PYTHON){
                writeLine("with worker(" + target + "):", sugarIdx);
            }else{
                writeLine("worker (" + target + ") {", sugarIdx);
            }
            indent++;
            blockStack.push(BlockKind.NORMAL); pendingBlockTail.push("");
            return;
        }
        if("pforbegin".equals(op) || "pforbeginc".equals(op)){
            String var = get(tok, 1, "k");
            String start = get(tok, 2, "0");
            String end = get(tok, 3, "8");
            String pool = get(tok, 4, "pool");
            declaredVars.add(var);
            if(lang == CodeLanguage.PYTHON){
                writeLine("for " + var + " in pfor(" + start + ", " + end + ", " + pool + "):", sugarIdx);
            }else if(lang == CodeLanguage.CPP){
                writeLine("for (auto " + var + " : pfor(" + start + ", " + end + ", " + pool + ")) {", sugarIdx);
            }else{
                writeLine("for (let " + var + " of pfor(" + start + ", " + end + ", " + pool + ")) {", sugarIdx);
            }
            indent++;
            blockStack.push(BlockKind.NORMAL); pendingBlockTail.push("");
            return;
        }
        if("offloaddef".equals(op) || "offloaddefc".equals(op)){
            String name = get(tok, 1, "fn");
            String paramsRaw = get(tok, 2, "~");
            String ret = get(tok, 3, "void");
            String worker = get(tok, 4, "processor1");
            String params = "~".equals(paramsRaw) ? "" : unquote(paramsRaw).replace(",", ", ");
            if(lang == CodeLanguage.PYTHON){
                writeLine("@offload(" + worker + ")", sugarIdx);
                String pyRet = "void".equals(ret) ? " -> None" : "";
                writeLine("def " + name + "(" + params + ")" + pyRet + ":", sugarIdx);
            }else if(lang == CodeLanguage.CPP){
                String cppParams = formatCppParams(params);
                String cppRet = "void".equals(ret) ? "void" : "auto";
                writeLine("offload(" + worker + ") " + cppRet + " " + name + "(" + cppParams + ") {", sugarIdx);
            }else{
                String tsRet = "void".equals(ret) ? "void" : "any";
                writeLine("offload(" + worker + ") function " + name + "(" + params + "): " + tsRet + " {", sugarIdx);
            }
            indent++;
            blockStack.push(BlockKind.FUNC); pendingBlockTail.push("");
            return;
        }
        if("blockend".equals(op) || "forend".equals(op) || "whileend".equals(op) || "switchend".equals(op)){
            if(!blockStack.isEmpty() && blockStack.peek() == BlockKind.RAW){
                blockStack.pop(); if(!pendingBlockTail.isEmpty()) pendingBlockTail.pop();
                writeLine("__raw(\"blockend\");", sugarIdx);
                return;
            }
            closeBlock(sugarIdx);
            return;
        }

        // Standard Mindustry & LogicSugar statements (preserving exact source opcode names)
        switch(op){
            case "comment": {
                String cmt = unquote(get(tok, 1, ""));
                writeLine((lang == CodeLanguage.PYTHON ? "# " : "// ") + cmt, sugarIdx);
                return;
            }
            case "const": {
                String cname = get(tok, 1, "CONST");
                String cval = get(tok, 2, "0");
                declaredVars.add(cname);
                if(lang == CodeLanguage.PYTHON){
                    writeLine(cname + ": Final = " + pyBool(cval), sugarIdx);
                }else if(lang == CodeLanguage.CPP){
                    writeLine("constexpr auto " + cname + " = " + cval + ";", sugarIdx);
                }else{
                    writeLine("const " + cname + " = " + cval + ";", sugarIdx);
                }
                return;
            }
            case "select": {
                String dst = get(tok, 1, "res");
                String cmpOp = get(tok, 2, "equal");
                String lhs = get(tok, 3, "a");
                String rhs = get(tok, 4, "b");
                String tVal = get(tok, 5, "1");
                String fVal = get(tok, 6, "0");
                if("always".equals(cmpOp) || !isSafeDeclTarget(dst) || !isSafeCodeAtom(lhs) || !isSafeCodeAtom(rhs) || !isSafeCodeAtom(tVal) || !isSafeCodeAtom(fVal)){
                    writeLine("__raw(" + TsExprBridge.quoteMlog(line) + ");", sugarIdx);
                    return;
                }
                String condStr = lhs + " " + TsExprBridge.fromConditionOp(cmpOp) + " " + rhs;
                if(lang == CodeLanguage.PYTHON){
                    declaredVars.add(dst);
                    writeLine(dst + " = " + pyBool(tVal) + " if (" + pyCond(condStr) + ") else " + pyBool(fVal), sugarIdx);
                }else{
                    writeLine(assignPrefix(dst) + "(" + condStr + ") ? " + tVal + " : " + fVal + ";", sugarIdx);
                }
                return;
            }
            case "array":
            case "stack":
            case "queue":
            case "deque":
            case "bitset":
            case "map":
            case "uset":
            case "list":
            case "heap":
            case "chain": {
                String dname = get(tok, 1, "buf");
                String mem = get(tok, 2, "cell1");
                String base = get(tok, 3, "0");
                String sz = get(tok, 4, "16");
                if(lang == CodeLanguage.PYTHON){
                    declaredVars.add(dname);
                    writeLine(dname + " = " + op + "(" + mem + ", " + base + ", " + sz + ")", sugarIdx);
                }else{
                    writeLine(assignPrefix(dname) + op + "<" + mem + ">(" + base + ", " + sz + ");", sugarIdx);
                }
                return;
            }
            case "matrix": {
                String dname = get(tok, 1, "mat");
                String mem = get(tok, 2, "cell1");
                String base = get(tok, 3, "0");
                String rows = get(tok, 4, "4");
                String cols = get(tok, 5, "4");
                if(lang == CodeLanguage.PYTHON){
                    declaredVars.add(dname);
                    writeLine(dname + " = matrix(" + mem + ", " + base + ", " + rows + ", " + cols + ")", sugarIdx);
                }else{
                    writeLine(assignPrefix(dname) + "matrix<" + mem + ">(" + base + ", " + rows + ", " + cols + ");", sugarIdx);
                }
                return;
            }
            case "unitpool": {
                String uname = get(tok, 1, "squad");
                String sz = get(tok, 2, "4");
                String kind = get(tok, 3, "unit");
                String tm = get(tok, 4, "");
                String im = get(tok, 5, "");
                boolean isValue = "value".equals(kind);
                boolean bounded = "bounds".equals(tm);
                boolean inlined = "inline".equals(tm) || "inline".equals(im);
                declaredVars.add(uname);
                String prefix = lang == CodeLanguage.PYTHON ? "" : (lang == CodeLanguage.CPP ? "auto " : "const ");
                String kindStr = isValue ? "value" : "unit";
                String extraArgs;
                if(bounded){
                    extraArgs = ", \"" + kindStr + "\", \"bounds\"" + (inlined ? ", \"inline\"" : "");
                }else if(isValue){
                    extraArgs = ", \"value\"" + (inlined ? ", \"inline\"" : "");
                }else if(inlined){
                    extraArgs = ", \"inline\"";
                }else{
                    extraArgs = "";
                }
                writeStmt(prefix + uname + " = unitpool(" + sz + extraArgs + ")", sugarIdx);
                return;
            }
            case "unitpoolop": {
                String pool = get(tok, 1, "squad");
                String uop = get(tok, 2, "bind");
                String a1 = get(tok, 3, "0");
                if("~".equals(a1)) a1 = "0";
                String a2 = get(tok, 4, "~");
                if("~".equals(a2)) a2 = "";
                String res = get(tok, 5, "~");
                if("~".equals(res)) res = "";
                String callExpr;
                if("set".equals(uop) || "writeFlag".equals(uop) || "syncTo".equals(uop) || "syncFrom".equals(uop)){
                    callExpr = pool + "." + uop + "(" + a1 + ", " + a2 + ")";
                }else{
                    callExpr = pool + "." + uop + "(" + a1 + ")";
                }
                if(("get".equals(uop) || "readFlag".equals(uop)) && !res.isEmpty()){
                    writeStmt(assignPrefix(res) + callExpr, sugarIdx);
                }else{
                    writeStmt(callExpr, sugarIdx);
                }
                return;
            }
            case "flaglayout": {
                String fname = get(tok, 1, "wf");
                String spec = unquote(get(tok, 2, "owner:16, slot:6, state:4"));
                declaredVars.add(fname);
                String prefix = lang == CodeLanguage.PYTHON ? "" : (lang == CodeLanguage.CPP ? "auto " : "const ");
                writeStmt(prefix + fname + " = flaglayout(" + TsExprBridge.quoteMlog(spec) + ")", sugarIdx);
                return;
            }
            case "span": {
                String dname = get(tok, 1, "big");
                String expr = get(tok, 2, "\"cell1 + cell2\"");
                if(!expr.startsWith("\"")) expr = TsExprBridge.quoteMlog(expr);
                writeLine(assignPrefix(dname) + "span(" + expr + ");", sugarIdx);
                return;
            }
            case "record": {
                String dname = get(tok, 1, "rec");
                StringBuilder fields = new StringBuilder();
                for(int k = 2; k < tok.size(); k++){
                    String f = tok.get(k);
                    if(f == null || f.isEmpty() || "~".equals(f)) continue;
                    if(fields.length() > 0) fields.append(", ");
                    fields.append(f);
                }
                writeLine(assignPrefix(dname) + "record(" + TsExprBridge.quoteMlog(fields.toString()) + ");", sugarIdx);
                return;
            }
            case "arrayinit": {
                String aname = get(tok, 1, "arr");
                String vals = get(tok, 2, "\"0\"");
                if(!vals.startsWith("\"")) vals = TsExprBridge.quoteMlog(vals);
                writeLine("arrayinit(" + aname + ", " + vals + ");", sugarIdx);
                return;
            }
            case "workers": {
                String pname = get(tok, 1, "pool");
                String expr = get(tok, 2, "\"processor1\"");
                if(!expr.startsWith("\"")) expr = TsExprBridge.quoteMlog(expr);
                String comm = get(tok, 3, "~");
                String args = ("~".equals(comm) || comm.isEmpty()) ? expr : (expr + ", " + comm);
                writeLine(assignPrefix(pname) + "workers(" + args + ");", sugarIdx);
                return;
            }
            case "shared": {
                String sname = get(tok, 1, "s");
                String mem = get(tok, 2, "~");
                String slot = get(tok, 3, "~");
                if("~".equals(mem) || mem.isEmpty()){
                    writeLine(assignPrefix(sname) + "shared();", sugarIdx);
                }else if(lang == CodeLanguage.PYTHON){
                    declaredVars.add(sname);
                    writeLine(sname + " = shared(" + mem + ", " + slot + ")", sugarIdx);
                }else{
                    writeLine(assignPrefix(sname) + "shared<" + mem + ">(" + slot + ");", sugarIdx);
                }
                return;
            }
            case "asynccall": {
                String fn = get(tok, 1, "fn");
                String rawArgs = get(tok, 2, "~");
                String aList = ("~".equals(rawArgs) || rawArgs.isEmpty()) ? "" : (", " + unquote(rawArgs));
                writeLine("asynccall(" + fn + aList + ");", sugarIdx);
                return;
            }
            case "await": {
                String fn = get(tok, 1, "fn");
                String dst = get(tok, 2, "~");
                String kwAw = lang == CodeLanguage.CPP ? "co_await " : "await ";
                if("~".equals(dst) || dst.isEmpty()){
                    writeLine(kwAw + fn + "();", sugarIdx);
                }else{
                    writeLine(assignPrefix(dst) + kwAw + fn + "();", sugarIdx);
                }
                return;
            }
            case "set": {
                String dst = get(tok, 1, "x");
                String val = get(tok, 2, "0");
                if(!isSafeDeclTarget(dst) || !isSafeCodeAtom(val)){
                    writeLine("__raw(" + TsExprBridge.quoteMlog(line) + ");", sugarIdx);
                    return;
                }
                writeLine(assignPrefix(dst) + val + ";", sugarIdx);
                return;
            }
            case "op": {
                emitOp(tok, line, sugarIdx);
                return;
            }
            case "read": {
                String dst = get(tok, 1, "result"), mem = get(tok, 2, "cell1"), addr = get(tok, 3, "0");
                if(!isSafeDeclTarget(dst) || !isSafeCodeAtom(mem) || !isSafeCodeAtom(addr)){
                    writeLine("__raw(" + TsExprBridge.quoteMlog(line) + ");", sugarIdx);
                    return;
                }
                writeLine(assignPrefix(dst) + "read(" + mem + ", " + addr + ");", sugarIdx);
                return;
            }
            case "write": {
                if(!allSafeAtoms(tok, 1, 4)){ writeLine("__raw(" + TsExprBridge.quoteMlog(line) + ");", sugarIdx); return; }
                String val = get(tok, 1, "0"), mem = get(tok, 2, "cell1"), addr = get(tok, 3, "0");
                if(isSafeDeclTarget(mem)){
                    writeLine(mem + "[" + addr + "] = " + val + ";", sugarIdx);
                }else{
                    writeLine("write(" + val + ", " + mem + ", " + addr + ");", sugarIdx);
                }
                return;
            }
            case "print": {
                String arg = get(tok, 1, "\"\"");
                if(isSafeCodeAtom(arg)){
                    writeLine("print(" + arg + ");", sugarIdx);
                }else{
                    writeLine("__raw(" + TsExprBridge.quoteMlog(line) + ");", sugarIdx);
                }
                return;
            }
            case "printchar": {
                if(!isSafeCodeAtom(get(tok, 1, "65"))){ writeLine("__raw(" + TsExprBridge.quoteMlog(line) + ");", sugarIdx); return; }
                writeLine("printchar(" + get(tok, 1, "65") + ");", sugarIdx);
                return;
            }
            case "format": {
                if(!isSafeCodeAtom(get(tok, 1, "\"\""))){ writeLine("__raw(" + TsExprBridge.quoteMlog(line) + ");", sugarIdx); return; }
                writeLine("format(" + get(tok, 1, "\"\"") + ");", sugarIdx);
                return;
            }
            case "printfmt": {
                StringBuilder sb = new StringBuilder("printfmt(");
                for(int i = 1; i < tok.size(); i++){
                    if(i > 1) sb.append(", ");
                    sb.append(tok.get(i));
                }
                sb.append(");");
                writeLine(sb.toString(), sugarIdx);
                return;
            }
            case "printflush": {
                String target = get(tok, 1, "message1");
                if(isSafeCodeAtom(target)){
                    writeLine("printflush(" + target + ");", sugarIdx);
                }else{
                    writeLine("__raw(" + TsExprBridge.quoteMlog(line) + ");", sugarIdx);
                }
                return;
            }
            case "drawflush": {
                String target = get(tok, 1, "display1");
                if(isSafeCodeAtom(target)){
                    writeLine("drawflush(" + target + ");", sugarIdx);
                }else{
                    writeLine("__raw(" + TsExprBridge.quoteMlog(line) + ");", sugarIdx);
                }
                return;
            }
            case "getlink": {
                String dst = get(tok, 1, "link"), idx = get(tok, 2, "0");
                if(!isSafeDeclTarget(dst) || !isSafeCodeAtom(idx)){
                    writeLine("__raw(" + TsExprBridge.quoteMlog(line) + ");", sugarIdx);
                    return;
                }
                writeLine(assignPrefix(dst) + "getlink(" + idx + ");", sugarIdx);
                return;
            }
            case "sensor": {
                String dst = get(tok, 1, "result");
                String from = get(tok, 2, "block1");
                String prop = get(tok, 3, "@copper");
                if(!isSafeDeclTarget(dst) || !isSafeCodeAtom(from) || !isSafeCodeAtom(prop)){
                    writeLine("__raw(" + TsExprBridge.quoteMlog(line) + ");", sugarIdx);
                    return;
                }
                if(prop.startsWith("@") && TsCatalog.isSensorProperty(prop)){
                    writeLine(assignPrefix(dst) + from + "." + prop.substring(1) + ";", sugarIdx);
                }else{
                    writeLine(assignPrefix(dst) + "sensor(" + from + ", " + prop + ");", sugarIdx);
                }
                return;
            }
            case "control": {
                String sub = get(tok, 1, "enabled");
                String bld = get(tok, 2, "block1");
                int need = "shoot".equals(sub) ? 6 : ("shootp".equals(sub) ? 5 : 4);
                if(!allSafeAtoms(tok, 2, need)){ writeLine("__raw(" + TsExprBridge.quoteMlog(line) + ");", sugarIdx); return; }
                if("shoot".equals(sub)){
                    writeLine("control.shoot(" + bld + ", " + get(tok, 3, "0") + ", " + get(tok, 4, "0") + ", " + get(tok, 5, "0") + ");", sugarIdx);
                }else if("shootp".equals(sub)){
                    writeLine("control.shootp(" + bld + ", " + get(tok, 3, "0") + ", " + get(tok, 4, "0") + ");", sugarIdx);
                }else{
                    writeLine("control." + sub + "(" + bld + ", " + get(tok, 3, "0") + ");", sugarIdx);
                }
                return;
            }
            case "draw":
                emitDrawTs(tok, sugarIdx);
                return;
            case "radar": {
                // radar t1 t2 t3 sort from order output -> output = radar(from, "t1", "t2", "t3", "sort", order);
                String t1 = get(tok, 1, "enemy");
                String t2 = get(tok, 2, "any");
                String t3 = get(tok, 3, "any");
                String sort = get(tok, 4, "distance");
                String from = get(tok, 5, "turret1");
                String order = get(tok, 6, "1");
                String dst = get(tok, 7, "result");
                if(!isSafeDeclTarget(dst) || !isSafeCodeAtom(from) || !isSafeCodeAtom(order)){
                    writeLine("__raw(" + TsExprBridge.quoteMlog(line) + ");", sugarIdx); return;
                }
                writeLine(assignPrefix(dst) + "radar(" + from + ", \"" + t1 + "\", \"" + t2 + "\", \"" + t3 + "\", \"" + sort + "\", " + order + ");", sugarIdx);
                return;
            }
            case "uradar": {
                String t1 = get(tok, 1, "enemy");
                String t2 = get(tok, 2, "any");
                String t3 = get(tok, 3, "any");
                String sort = get(tok, 4, "distance");
                String order = get(tok, 6, "1");
                String dst = get(tok, 7, "result");
                if(!isSafeDeclTarget(dst) || !isSafeCodeAtom(order)){
                    writeLine("__raw(" + TsExprBridge.quoteMlog(line) + ");", sugarIdx); return;
                }
                writeLine(assignPrefix(dst) + "uradar(\"" + t1 + "\", \"" + t2 + "\", \"" + t3 + "\", \"" + sort + "\", " + order + ");", sugarIdx);
                return;
            }
            case "lookup": {
                String dst = get(tok, 2, "result"), idx = get(tok, 3, "0");
                if(!isSafeDeclTarget(dst) || !isSafeCodeAtom(idx)){ writeLine("__raw(" + TsExprBridge.quoteMlog(line) + ");", sugarIdx); return; }
                writeLine(assignPrefix(dst) + "lookup." + get(tok, 1, "item") + "(" + idx + ");", sugarIdx);
                return;
            }
            case "packcolor": {
                String dst = get(tok, 1, "result");
                if(!isSafeDeclTarget(dst) || !allSafeAtoms(tok, 2, 6)){ writeLine("__raw(" + TsExprBridge.quoteMlog(line) + ");", sugarIdx); return; }
                writeLine(assignPrefix(dst) + "packcolor(" + get(tok, 2, "1") + ", " + get(tok, 3, "1") + ", " + get(tok, 4, "1") + ", " + get(tok, 5, "1") + ");", sugarIdx);
                return;
            }
            case "unpackcolor": {
                String r = get(tok, 1, "r"), g = get(tok, 2, "g"), b = get(tok, 3, "b"), a = get(tok, 4, "a"), col = get(tok, 5, "0");
                if(!isSafeDeclTarget(r) || !isSafeDeclTarget(g) || !isSafeDeclTarget(b) || !isSafeDeclTarget(a) || !isSafeCodeAtom(col)){
                    writeLine("__raw(" + TsExprBridge.quoteMlog(line) + ");", sugarIdx); return;
                }
                writeDestructure(new String[]{r, g, b, a}, "unpackcolor(" + col + ")", sugarIdx);
                return;
            }
            case "wait": {
                String sec = get(tok, 1, "0.5");
                if(!isSafeCodeAtom(sec)){ writeLine("__raw(" + TsExprBridge.quoteMlog(line) + ");", sugarIdx); return; }
                writeLine("wait(" + sec + ");", sugarIdx);
                return;
            }
            case "stop":
                writeLine("stop();", sugarIdx);
                return;
            case "end":
                writeLine("end();", sugarIdx);
                return;
            case "noop":
                writeLine("noop();", sugarIdx);
                return;
            case "ubind": {
                if(!isSafeCodeAtom(get(tok, 1, "@poly"))){ writeLine("__raw(" + TsExprBridge.quoteMlog(line) + ");", sugarIdx); return; }
                writeLine("ubind(" + get(tok, 1, "@poly") + ");", sugarIdx);
                return;
            }
            case "ucontrol":
                emitUControlTs(tok, sugarIdx);
                return;
            case "ulocate":
                emitULocateTs(tok, sugarIdx);
                return;
            case "unitbind": {
                String type = get(tok, 1, "@poly"), dst = get(tok, 2, "u");
                if(!isSafeCodeAtom(type) || !isSafeDeclTarget(dst)){
                    writeLine("__raw(" + TsExprBridge.quoteMlog(line) + ");", sugarIdx);
                    return;
                }
                String m = get(tok, 3, "normal");
                String a = type + (("strict".equals(m) || "force".equals(m)) ? (", \"" + m + "\"") : "");
                writeLine(assignPrefix(dst) + "unitbind(" + a + ");", sugarIdx);
                return;
            }
            case "unitnext": {
                String type = get(tok, 1, "@poly"), dst = get(tok, 2, "u");
                if(!isSafeCodeAtom(type) || !isSafeDeclTarget(dst)){
                    writeLine("__raw(" + TsExprBridge.quoteMlog(line) + ");", sugarIdx);
                    return;
                }
                String m = get(tok, 3, "normal");
                String a = type + (("strict".equals(m) || "force".equals(m)) ? (", \"" + m + "\"") : "");
                writeLine(assignPrefix(dst) + "unitnext(" + a + ");", sugarIdx);
                return;
            }
            case "unitfree": {
                if(!isSafeCodeAtom(get(tok, 1, "u"))){ writeLine("__raw(" + TsExprBridge.quoteMlog(line) + ");", sugarIdx); return; }
                writeLine("unitfree(" + get(tok, 1, "u") + ");", sugarIdx);
                return;
            }
            case "getblock": {
                String dst = get(tok, 2, "result");
                if(!isSafeDeclTarget(dst) || !allSafeAtoms(tok, 3, 5)){ writeLine("__raw(" + TsExprBridge.quoteMlog(line) + ");", sugarIdx); return; }
                writeLine(assignPrefix(dst) + "getblock." + get(tok, 1, "block") + "(" + get(tok, 3, "0") + ", " + get(tok, 4, "0") + ");", sugarIdx);
                return;
            }
            case "setblock": {
                if(!allSafeAtoms(tok, 2, 7)){ writeLine("__raw(" + TsExprBridge.quoteMlog(line) + ");", sugarIdx); return; }
                writeLine("setblock." + get(tok, 1, "block") + "(" + get(tok, 2, "@air") + ", " + get(tok, 3, "0") + ", " + get(tok, 4, "0") + ", " + get(tok, 5, "@derelict") + ", " + get(tok, 6, "0") + ");", sugarIdx);
                return;
            }
            case "status":
            case "weatherset": {
                int count = "status".equals(op) ? 4 : 2;
                if(tok.size() != count + 1 || !allSafeAtoms(tok, 1, tok.size())
                    || ("status".equals(op) && !tok.get(2).startsWith("@"))){
                    writeLine("__raw(" + TsExprBridge.quoteMlog(line) + ");", sugarIdx);
                    return;
                }
                writeStmt(op + "(" + String.join(", ", tok.subList(1, tok.size())) + ")", sugarIdx);
                return;
            }
            case "weathersense": {
                if(tok.size() != 3 || !isSafeDeclTarget(tok.get(1)) || !isSafeCodeAtom(tok.get(2))){
                    writeLine("__raw(" + TsExprBridge.quoteMlog(line) + ");", sugarIdx);
                    return;
                }
                writeStmt(assignPrefix(tok.get(1)) + "weathersense(" + tok.get(2) + ")", sugarIdx);
                return;
            }
            case "setrate": {
                if(!isSafeCodeAtom(get(tok, 1, "10"))){ writeLine("__raw(" + TsExprBridge.quoteMlog(line) + ");", sugarIdx); return; }
                writeLine("setrate(" + get(tok, 1, "10") + ");", sugarIdx);
                return;
            }
            case "sync": {
                if(!isSafeCodeAtom(get(tok, 1, "var"))){ writeLine("__raw(" + TsExprBridge.quoteMlog(line) + ");", sugarIdx); return; }
                writeLine("sync(" + get(tok, 1, "var") + ");", sugarIdx);
                return;
            }
            case "getflag": {
                String dst = get(tok, 1, "result");
                if(!isSafeDeclTarget(dst) || !isSafeCodeAtom(get(tok, 2, "\"flag\""))){ writeLine("__raw(" + TsExprBridge.quoteMlog(line) + ");", sugarIdx); return; }
                writeLine(assignPrefix(dst) + "getflag(" + get(tok, 2, "\"flag\"") + ");", sugarIdx);
                return;
            }
            case "setflag": {
                if(!allSafeAtoms(tok, 1, 3)){ writeLine("__raw(" + TsExprBridge.quoteMlog(line) + ");", sugarIdx); return; }
                writeLine("setflag(" + get(tok, 1, "\"flag\"") + ", " + get(tok, 2, "true") + ");", sugarIdx);
                return;
            }
            case "setprop": {
                if(!allSafeAtoms(tok, 1, 4)){ writeLine("__raw(" + TsExprBridge.quoteMlog(line) + ");", sugarIdx); return; }
                writeLine("setprop(" + get(tok, 1, "@copper") + ", " + get(tok, 2, "block1") + ", " + get(tok, 3, "0") + ");", sugarIdx);
                return;
            }
            case "localeprint": {
                if(!isSafeCodeAtom(get(tok, 1, "\"name\""))){ writeLine("__raw(" + TsExprBridge.quoteMlog(line) + ");", sugarIdx); return; }
                writeLine("localeprint(" + get(tok, 1, "\"name\"") + ");", sugarIdx);
                return;
            }
            case "jump": {
                int dest = -1;
                try{ dest = Integer.parseInt(get(tok, 1, "-1")); }catch(NumberFormatException ignored){}
                if(dest >= 0 && jumpLabelIndices.contains(dest)){
                    String lbl = labelNameFor(dest);
                    String condOp = get(tok, 2, "always");
                    if("always".equals(condOp)){
                        writeLine(lang == CodeLanguage.PYTHON ? ("jump(" + lbl + ")") : ("goto " + lbl + ";"), sugarIdx);
                    }else{
                        String lhs = get(tok, 3, "x");
                        String rhs = get(tok, 4, "false");
                        if(!isSafeCodeAtom(lhs) || !isSafeCodeAtom(rhs)){
                            writeLine("__raw(" + TsExprBridge.quoteMlog(line) + ");", sugarIdx);
                            return;
                        }
                        String sym = condSymbolForJump(condOp);
                        String cond = lhs + " " + sym + " " + rhs;
                        if(lang == CodeLanguage.PYTHON){
                            writeLine("jump(" + lbl + ", " + pyCond(cond) + ")", sugarIdx);
                        }else{
                            writeLine("if (" + cond + ") goto " + lbl + ";", sugarIdx);
                        }
                    }
                    return;
                }
                writeLine("__raw(" + TsExprBridge.quoteMlog(line) + ");", sugarIdx);
                return;
            }
            default:
                // Lossless passthrough for raw jumps, data declarations, or third-party mod statements
                writeLine("__raw(" + TsExprBridge.quoteMlog(line) + ");", sugarIdx);
                return;
        }
    }

    /** Pre-scans statement targets so forward-referenced hyphenated variables stay labeled in jump/op/etc. */
    private void prescanKnownHyphenVars(List<String> stmtLines){
        for(String line : stmtLines){
            List<String> tok = tokenizeMlogLine(line);
            if(tok.size() < 2) continue;
            String op = tok.get(0);
            String dst = null;
            if("set".equals(op) || "sensor".equals(op) || "read".equals(op) || "getlink".equals(op)
                || "packcolor".equals(op) || "select".equals(op) || "getflag".equals(op) || "weathersense".equals(op)){
                dst = tok.get(1);
            }else if("op".equals(op) || "lookup".equals(op) || "unitbind".equals(op) || "unitnext".equals(op) || "getblock".equals(op)){
                if(tok.size() >= 3) dst = tok.get(2);
            }else if("unitfor".equals(op) || "unitforc".equals(op)){
                if(tok.size() >= 4) dst = tok.get(3);
            }else if("radar".equals(op) || "uradar".equals(op)){
                if(tok.size() >= 8) dst = tok.get(7);
            }else if("ulocate".equals(op)){
                for(int k = 5; k < Math.min(tok.size(), 9); k++){
                    String v = tok.get(k);
                    if(v.indexOf('-') > 0 && isSafeDeclTarget(v)) knownHyphenVars.add(v);
                }
            }else if("unpackcolor".equals(op)){
                for(int k = 1; k < Math.min(tok.size(), 5); k++){
                    String v = tok.get(k);
                    if(v.indexOf('-') > 0 && isSafeDeclTarget(v)) knownHyphenVars.add(v);
                }
            }else if("ucontrol".equals(op) && tok.size() >= 6){
                if("within".equals(tok.get(1))) dst = tok.get(5);
                else if("getBlock".equals(tok.get(1))){
                    for(int k = 4; k < Math.min(tok.size(), 7); k++){
                        String v = tok.get(k);
                        if(v.indexOf('-') > 0 && isSafeDeclTarget(v)) knownHyphenVars.add(v);
                    }
                }
            }
            if(dst != null && dst.indexOf('-') > 0 && isSafeDeclTarget(dst)){
                knownHyphenVars.add(dst);
            }
        }
    }

    private boolean allSafeAtoms(List<String> tok, int from, int toExclusive){
        int end = Math.min(tok.size(), toExclusive);
        for(int i = from; i < end; i++){
            if(!isSafeCodeAtom(tok.get(i))) return false;
        }
        return true;
    }

    /** Returns true if an mlog variable name can be declared/assigned safely in TS/Py/C++ without turning into subtraction. */
    private boolean isReservedHead(String tok){
        int dash = tok.indexOf('-');
        String head = dash > 0 ? tok.substring(0, dash) : tok;
        int k = TsLexer.classifyWord(head, 0, head.length(), lang);
        return k == TsTokenBuffer.KEYWORD || k == TsTokenBuffer.BOOL || k == TsTokenBuffer.NULL;
    }

    private boolean isSafeDeclTarget(String tok){
        if(tok == null || tok.isEmpty()) return false;
        char c0 = tok.charAt(0);
        if(c0 == '@' && tok.length() > 1){
            for(int i = 1; i < tok.length(); i++){
                char c = tok.charAt(i);
                if(!(Character.isLetterOrDigit(c) || c == '_' || c == '-')) return false;
            }
            return true;
        }
        if(!(Character.isLetter(c0) || c0 == '_' || (c0 >= 0x4E00 && c0 <= 0x9FFF))) return false;
        for(int i = 1; i < tok.length(); i++){
            char c = tok.charAt(i);
            if(c == '-'){
                if(i + 1 >= tok.length()) return false;
                char next = tok.charAt(i + 1);
                if(!(Character.isLetter(next) || next == '_' || (next >= 0x4E00 && next <= 0x9FFF))) return false;
            }else if(!(Character.isLetterOrDigit(c) || c == '_' || (c >= 0x4E00 && c <= 0x9FFF))){
                return false;
            }
        }
        return !isReservedHead(tok);
    }

    /** Returns true if an mlog token is a valid TS/Py/C++ literal, @builtin, or safe identifier. */
    private boolean isSafeCodeAtom(String tok){
        if(tok == null || tok.isEmpty()) return false;
        if(tok.length() >= 2 && tok.charAt(0) == '"' && tok.charAt(tok.length() - 1) == '"') return true;
        if("true".equals(tok) || "false".equals(tok) || "null".equals(tok)) return true;
        char c0 = tok.charAt(0);
        if(c0 == '@' && tok.length() > 1){
            for(int i = 1; i < tok.length(); i++){
                char c = tok.charAt(i);
                if(!(Character.isLetterOrDigit(c) || c == '_' || c == '-')) return false;
            }
            return true;
        }
        // Numeric literal
        boolean allNum = true;
        int dots = 0;
        for(int i = 0; i < tok.length(); i++){
            char c = tok.charAt(i);
            if(i == 0 && (c == '-' || c == '+')) continue;
            if(c == '.'){ dots++; if(dots > 1){ allNum = false; break; } continue; }
            if(!Character.isDigit(c)){ allNum = false; break; }
        }
        if(allNum && !(tok.length() == 1 && (c0 == '-' || c0 == '+' || c0 == '.'))) return true;
        // Identifier: disallow '-' unless it is a declared variable with valid non-numeric hyphen segments
        if(!(Character.isLetter(c0) || c0 == '_' || (c0 >= 0x4E00 && c0 <= 0x9FFF))) return false;
        boolean hasHyphen = false;
        for(int i = 1; i < tok.length(); i++){
            char c = tok.charAt(i);
            if(c == '-'){
                hasHyphen = true;
                if(i + 1 >= tok.length()) return false;
                char next = tok.charAt(i + 1);
                if(!(Character.isLetter(next) || next == '_' || (next >= 0x4E00 && next <= 0x9FFF))) return false;
            }else if(!(Character.isLetterOrDigit(c) || c == '_' || (c >= 0x4E00 && c <= 0x9FFF))){
                return false;
            }
        }
        if(isReservedHead(tok)) return false;
        if(hasHyphen && !declaredVars.contains(tok) && !knownHyphenVars.contains(tok)) return false;
        return true;
    }

    private static String condSymbolForJump(String op){
        switch(op){
            case "equal": return "==";
            case "notEqual": return "!=";
            case "lessThan": return "<";
            case "lessThanEq": return "<=";
            case "greaterThan": return ">";
            case "greaterThanEq": return ">=";
            case "strictEqual": return "===";
            default: return "==";
        }
    }

    private static String compoundAssignSymbol(String opKind){
        switch(opKind){
            case "add": return "+=";
            case "sub": return "-=";
            case "mul": return "*=";
            case "div": return "/=";
            case "mod": return "%=";
            case "pow": return "**=";
            case "shl": return "<<=";
            case "shr": return ">>=";
            case "and": return "&=";
            case "or": return "|=";
            case "xor": return "^=";
            default: return null;
        }
    }

    private static boolean containsIdentToken(String expr, String ident){
        if(expr == null || ident == null || ident.isEmpty()) return false;
        boolean inQuote = false;
        int len = expr.length(), n = ident.length();
        for(int i = 0; i <= len - n; i++){
            char c = expr.charAt(i);
            if(c == '"' && (i == 0 || expr.charAt(i - 1) != '\\')){ inQuote = !inQuote; continue; }
            if(inQuote) continue;
            if(expr.regionMatches(i, ident, 0, n)){
                boolean leftOk = i == 0 || !(Character.isLetterOrDigit(expr.charAt(i - 1)) || expr.charAt(i - 1) == '_' || expr.charAt(i - 1) == '@');
                boolean rightOk = i + n == len || !(Character.isLetterOrDigit(expr.charAt(i + n)) || expr.charAt(i + n) == '_');
                if(leftOk && rightOk) return true;
            }
        }
        return false;
    }

    private static boolean isCompilerTempVar(String name){
        if(name == null || name.length() < 3 || name.charAt(0) != '_' || name.charAt(1) != 't') return false;
        for(int i = 2; i < name.length(); i++){
            if(!Character.isDigit(name.charAt(i))) return false;
        }
        return true;
    }

    /** Formats a single sensor/op/folded-chain producer into an expression string for peephole folding. */
    private String tryFormatTempProducer(List<String> stmtLines, java.util.Map<Integer, FoldedExpr> foldedChains,
                                         int idx, String[] outDest, int[] outEndIdx){
        FoldedExpr folded = foldedChains.get(idx);
        if(folded != null){
            if(!isCompilerTempVar(folded.dest)) return null;
            outDest[0] = folded.dest;
            outEndIdx[0] = folded.endIdx;
            return formatExpr(TsExprBridge.fromSugarExpr(folded.expr, lang));
        }
        String line = stmtLines.get(idx);
        List<String> tok = tokenizeMlogLine(line);
        if(tok.isEmpty()) return null;
        String head = tok.get(0);
        if("sensor".equals(head) && tok.size() >= 4){
            String dst = tok.get(1), obj = tok.get(2), prop = tok.get(3);
            if(!isCompilerTempVar(dst) || !isSafeCodeAtom(obj) || !prop.startsWith("@")) return null;
            String bareProp = prop.substring(1);
            if(!TsCatalog.isSensorProperty(bareProp)) return null;
            outDest[0] = dst;
            outEndIdx[0] = idx;
            return obj + "." + bareProp;
        }
        if("op".equals(head) && tok.size() >= 5){
            String kind = tok.get(1), dst = tok.get(2), a = tok.get(3), b = tok.get(4);
            if(!isCompilerTempVar(dst) || !isSafeCodeAtom(a) || !isSafeCodeAtom(b)) return null;
            String sym;
            switch(kind){
                case "add": sym = "+"; break;
                case "sub": sym = "-"; break;
                case "mul": sym = "*"; break;
                case "div": sym = "/"; break;
                case "mod": sym = "%"; break;
                case "pow": sym = "**"; break;
                case "shl": sym = "<<"; break;
                case "shr": sym = ">>"; break;
                case "and": sym = "&"; break;
                case "or": sym = "|"; break;
                case "xor": sym = "^"; break;
                default: return null;
            }
            outDest[0] = dst;
            outEndIdx[0] = idx;
            return a + " " + sym + " " + b;
        }
        return null;
    }

    /**
     * Peephole-folds compiler-generated `_tN` temp sequences back into clean Code View syntax:
     * 1. `sensor _tN obj @prop; switchbegin _tN ...` -> `match obj.prop:` / `switch (obj.prop) {`
     * 2. `sensor _tN obj @prop; return _tN` -> `return obj.prop`
     * 3. `read _tN mem idx; op <op> _tN _tN rhs; write _tN mem idx` -> `mem[idx] <op>= rhs`
     * 4. Temp-fed `write`: `[_tA = idxExpr;] [_tB = valExpr;] write _tB|val mem _tA|idx` -> `mem[idxExpr] = valExpr`
     */
    private int tryEmitPeephole(List<String> stmtLines, java.util.Map<Integer, FoldedExpr> foldedChains, int sugarIdx){
        int n = stmtLines.size();
        if(sugarIdx < 0 || sugarIdx >= n) return -1;

        List<String> t0 = tokenizeMlogLine(stmtLines.get(sugarIdx));
        if(t0.isEmpty()) return -1;
        String h0 = t0.get(0);

        // 1 & 2: sensor _tN obj @prop followed by switchbegin _tN or return _tN
        if("sensor".equals(h0) && t0.size() >= 4 && sugarIdx + 1 < n && !jumpLabelIndices.contains(sugarIdx + 1)){
            String dst = t0.get(1), obj = t0.get(2), prop = t0.get(3);
            if(isCompilerTempVar(dst) && isSafeCodeAtom(obj) && prop.startsWith("@")){
                String bareProp = prop.substring(1);
                if(TsCatalog.isSensorProperty(bareProp)){
                    List<String> t1 = tokenizeMlogLine(stmtLines.get(sugarIdx + 1));
                    if(!t1.isEmpty()){
                        String h1 = t1.get(0);
                        Set<String> temps = java.util.Collections.singleton(dst);
                        if(("switchbegin".equals(h1) || "switchbeginc".equals(h1))
                            && t1.size() >= 2 && dst.equals(t1.get(1))
                            && !hasExternalTempRead(stmtLines, sugarIdx, sugarIdx + 1, temps)){
                            String expr = obj + "." + bareProp;
                            int tsLine = currentTsLine;
                            writeLine(lang == CodeLanguage.PYTHON ? ("match " + expr + ":") : ("switch (" + expr + ") {"), -1);
                            sourceMap.add(tsLine, sugarIdx, sugarIdx + 2);
                            indent++;
                            blockStack.push(BlockKind.SWITCH); pendingBlockTail.push("");
                            switchCaseStack.push(Boolean.FALSE);
                            return sugarIdx + 1;
                        }
                        if("return".equals(h1) && t1.size() >= 2
                            && dst.equals(unquote(t1.get(1)).trim())
                            && !hasExternalTempRead(stmtLines, sugarIdx, sugarIdx + 1, temps)){
                            String expr = obj + "." + bareProp;
                            int tsLine = currentTsLine;
                            writeLine("return " + expr + ";", -1);
                            sourceMap.add(tsLine, sugarIdx, sugarIdx + 2);
                            return sugarIdx + 1;
                        }
                    }
                }
            }
        }

        // 3: read _tN mem idx; op <compound> _tN _tN rhs; write _tN mem idx -> mem[idx] <op>= rhs
        if("read".equals(h0) && t0.size() >= 4 && sugarIdx + 2 < n
            && !jumpLabelIndices.contains(sugarIdx + 1) && !jumpLabelIndices.contains(sugarIdx + 2)){
            String dst = t0.get(1), mem = t0.get(2), addr = t0.get(3);
            if(isCompilerTempVar(dst) && isSafeDeclTarget(mem) && isSafeCodeAtom(addr)){
                List<String> t1 = tokenizeMlogLine(stmtLines.get(sugarIdx + 1));
                List<String> t2 = tokenizeMlogLine(stmtLines.get(sugarIdx + 2));
                if(t1.size() >= 5 && "op".equals(t1.get(0)) && dst.equals(t1.get(2)) && dst.equals(t1.get(3))
                    && t2.size() >= 4 && "write".equals(t2.get(0))
                    && dst.equals(t2.get(1)) && mem.equals(t2.get(2)) && addr.equals(t2.get(3))){
                    String compound = compoundAssignSymbol(t1.get(1));
                    String rhs = t1.get(4);
                    if(compound != null && isSafeCodeAtom(rhs)
                        && !hasExternalTempRead(stmtLines, sugarIdx, sugarIdx + 2, java.util.Collections.singleton(dst))){
                        int tsLine = currentTsLine;
                        writeLine(mem + "[" + addr + "] " + compound + " " + rhs + ";", -1);
                        sourceMap.add(tsLine, sugarIdx, sugarIdx + 3);
                        return sugarIdx + 2;
                    }
                }
            }
        }

        // 4: 1 or 2 temp producers feeding a `write val mem idx` -> `mem[idxExpr] = valExpr`
        String[] d1 = new String[1];
        int[] e1 = new int[1];
        String expr1 = tryFormatTempProducer(stmtLines, foldedChains, sugarIdx, d1, e1);
        if(expr1 != null){
            int nextIdx = e1[0] + 1;
            if(nextIdx < n && !jumpLabelIndices.contains(nextIdx)){
                // Case 4a: 1 producer + write
                List<String> tw = tokenizeMlogLine(stmtLines.get(nextIdx));
                if(tw.size() >= 4 && "write".equals(tw.get(0)) && allSafeAtoms(tw, 1, 4)){
                    String val = tw.get(1), mem = tw.get(2), addr = tw.get(3);
                    if(isSafeDeclTarget(mem) && (d1[0].equals(val) || d1[0].equals(addr))
                        && !d1[0].equals(mem) && !(d1[0].equals(val) && d1[0].equals(addr))
                        && !hasExternalTempRead(stmtLines, sugarIdx, nextIdx, java.util.Collections.singleton(d1[0]))){
                        String valExpr = d1[0].equals(val) ? expr1 : val;
                        String addrExpr = d1[0].equals(addr) ? expr1 : addr;
                        int tsLine = currentTsLine;
                        writeLine(mem + "[" + addrExpr + "] = " + valExpr + ";", -1);
                        sourceMap.add(tsLine, sugarIdx, nextIdx + 1);
                        return nextIdx;
                    }
                }
                // Case 4b: 2 producers + write (e.g. `_t0 = 3 + index; _t1 = ...; write _t1 counts _t0`)
                String[] d2 = new String[1];
                int[] e2 = new int[1];
                String expr2 = tryFormatTempProducer(stmtLines, foldedChains, nextIdx, d2, e2);
                if(expr2 != null && !d1[0].equals(d2[0]) && !containsIdentToken(expr2, d1[0])){
                    int writeIdx = e2[0] + 1;
                    if(writeIdx < n && !jumpLabelIndices.contains(writeIdx)){
                        List<String> tw2 = tokenizeMlogLine(stmtLines.get(writeIdx));
                        if(tw2.size() >= 4 && "write".equals(tw2.get(0)) && allSafeAtoms(tw2, 1, 4)){
                            String val = tw2.get(1), mem = tw2.get(2), addr = tw2.get(3);
                            boolean matchOrder = (d1[0].equals(addr) && d2[0].equals(val))
                                || (d1[0].equals(val) && d2[0].equals(addr));
                            if(isSafeDeclTarget(mem) && matchOrder && !d1[0].equals(mem) && !d2[0].equals(mem)){
                                Set<String> temps = new HashSet<>(java.util.Arrays.asList(d1[0], d2[0]));
                                if(!hasExternalTempRead(stmtLines, sugarIdx, writeIdx, temps)){
                                    String valExpr = d1[0].equals(val) ? expr1 : expr2;
                                    String addrExpr = d1[0].equals(addr) ? expr1 : expr2;
                                    int tsLine = currentTsLine;
                                    writeLine(mem + "[" + addrExpr + "] = " + valExpr + ";", -1);
                                    sourceMap.add(tsLine, sugarIdx, writeIdx + 1);
                                    return writeIdx;
                                }
                            }
                        }
                    }
                }
            }
        }
        return -1;
    }

    private void emitOp(List<String> tok, String rawLine, int sugarIdx){
        String kind = get(tok, 1, "add");
        String dst = get(tok, 2, "result");
        String a = get(tok, 3, "a");
        String b = get(tok, 4, "b");
        if(!isSafeDeclTarget(dst) || !isSafeCodeAtom(a) || (tok.size() > 4 && !isSafeCodeAtom(b))){
            writeLine("__raw(" + TsExprBridge.quoteMlog(rawLine) + ");", sugarIdx);
            return;
        }
        boolean alreadyDeclared = dst.startsWith("@") || declaredVars.contains(dst);
        String compound = (alreadyDeclared && dst.equals(a)) ? compoundAssignSymbol(kind) : null;
        if(compound != null){
            writeLine(dst + " " + compound + " " + b + ";", sugarIdx);
            return;
        }
        String prefix = assignPrefix(dst);
        switch(kind){
            case "add": writeLine(prefix + a + " + " + b + ";", sugarIdx); return;
            case "sub": writeLine(prefix + a + " - " + b + ";", sugarIdx); return;
            case "mul": writeLine(prefix + a + " * " + b + ";", sugarIdx); return;
            case "div": writeLine(prefix + a + " / " + b + ";", sugarIdx); return;
            case "idiv": writeLine(prefix + "Math.floor(" + a + " / " + b + ");", sugarIdx); return;
            case "mod": writeLine(prefix + a + " % " + b + ";", sugarIdx); return;
            case "pow": writeLine(prefix + a + " ** " + b + ";", sugarIdx); return;
            case "equal": writeLine(prefix + a + " == " + b + ";", sugarIdx); return;
            case "notEqual": writeLine(prefix + a + " != " + b + ";", sugarIdx); return;
            case "strictEqual": writeLine(prefix + a + (lang == CodeLanguage.PYTHON ? " == " : " === ") + b + ";", sugarIdx); return;
            case "lessThan": writeLine(prefix + a + " < " + b + ";", sugarIdx); return;
            case "lessThanEq": writeLine(prefix + a + " <= " + b + ";", sugarIdx); return;
            case "greaterThan": writeLine(prefix + a + " > " + b + ";", sugarIdx); return;
            case "greaterThanEq": writeLine(prefix + a + " >= " + b + ";", sugarIdx); return;
            case "land": writeLine(prefix + a + (lang == CodeLanguage.PYTHON ? " and " : " && ") + b + ";", sugarIdx); return;
            case "shl": writeLine(prefix + a + " << " + b + ";", sugarIdx); return;
            case "shr": writeLine(prefix + a + " >> " + b + ";", sugarIdx); return;
            case "ushr": writeLine(prefix + a + " >>> " + b + ";", sugarIdx); return;
            case "and": writeLine(prefix + a + " & " + b + ";", sugarIdx); return;
            case "or": writeLine(prefix + a + " | " + b + ";", sugarIdx); return;
            case "xor": writeLine(prefix + a + " ^ " + b + ";", sugarIdx); return;
            case "not": writeLine(prefix + "~" + a + ";", sugarIdx); return;
            case "max":
            case "min":
            case "len":
            case "angle":
            case "angleDiff":
            case "noise":
            case "emod":
            case "logn":
                writeLine(prefix + "Math." + kind + "(" + a + ", " + b + ");", sugarIdx);
                return;
            case "abs":
            case "floor":
            case "ceil":
            case "round":
            case "sqrt":
            case "sin":
            case "cos":
            case "tan":
            case "asin":
            case "acos":
            case "atan":
            case "log":
            case "log10":
            case "sign":
                writeLine(prefix + "Math." + kind + "(" + a + ");", sugarIdx);
                return;
            case "rand":
                writeLine(prefix + "Math.random(" + a + ");", sugarIdx);
                return;
            default:
                writeLine("__raw(" + TsExprBridge.quoteMlog(joinTokens(tok)) + ");", sugarIdx);
        }
    }

    private void emitDrawTs(List<String> tok, int sugarIdx){
        String sub = get(tok, 1, "clear");
        TsCatalog.SubcommandSpec spec = TsCatalog.NAMESPACES.get("draw").get(sub);
        int argc = spec != null ? spec.inParams.length : 0;
        for(int i = 0; i < argc; i++){
            String v = get(tok, 2 + i, "0");
            if("print".equals(sub) && i == 2) continue;
            if(!isSafeCodeAtom(v)){
                writeLine("__raw(" + TsExprBridge.quoteMlog(joinTokens(tok)) + ");", sugarIdx);
                return;
            }
        }
        StringBuilder sb = new StringBuilder("draw.").append(sub).append('(');
        for(int i = 0; i < argc; i++){
            if(i > 0) sb.append(", ");
            String v = get(tok, 2 + i, "0");
            if("print".equals(sub) && i == 2 && !v.startsWith("\"")){
                sb.append('"').append(v).append('"');
            }else{
                sb.append(v);
            }
        }
        sb.append(");");
        writeLine(sb.toString(), sugarIdx);
    }

    private void emitUControlTs(List<String> tok, int sugarIdx){
        String sub = get(tok, 1, "idle");
        if("within".equals(sub)){
            String dst = get(tok, 5, "result");
            if(!isSafeDeclTarget(dst) || !allSafeAtoms(tok, 2, 5)){
                writeLine("__raw(" + TsExprBridge.quoteMlog(joinTokens(tok)) + ");", sugarIdx); return;
            }
            writeLine(assignPrefix(dst) + "ucontrol.within(" + get(tok, 2, "0") + ", " + get(tok, 3, "0") + ", " + get(tok, 4, "0") + ");", sugarIdx);
            return;
        }
        if("getBlock".equals(sub)){
            String t = get(tok, 4, "type"), b = get(tok, 5, "building"), f = get(tok, 6, "floor");
            if(!isSafeDeclTarget(t) || !isSafeDeclTarget(b) || !isSafeDeclTarget(f) || !allSafeAtoms(tok, 2, 4)){
                writeLine("__raw(" + TsExprBridge.quoteMlog(joinTokens(tok)) + ");", sugarIdx); return;
            }
            writeDestructure(new String[]{t, b, f}, "ucontrol.getBlock(" + get(tok, 2, "0") + ", " + get(tok, 3, "0") + ")", sugarIdx);
            return;
        }
        TsCatalog.SubcommandSpec spec = TsCatalog.NAMESPACES.get("ucontrol").get(sub);
        int argc = spec != null ? spec.inParams.length : 0;
        if(!allSafeAtoms(tok, 2, 2 + argc)){
            writeLine("__raw(" + TsExprBridge.quoteMlog(joinTokens(tok)) + ");", sugarIdx); return;
        }
        StringBuilder sb = new StringBuilder("ucontrol.").append(sub).append('(');
        for(int i = 0; i < argc; i++){
            if(i > 0) sb.append(", ");
            sb.append(get(tok, 2 + i, "0"));
        }
        sb.append(");");
        writeLine(sb.toString(), sugarIdx);
    }

    private void emitULocateTs(List<String> tok, int sugarIdx){
        String sub = get(tok, 1, "ore");
        String ox = get(tok, 5, "outx");
        String oy = get(tok, 6, "outy");
        String found = get(tok, 7, "found");
        String bld = get(tok, 8, "building");
        if("ore".equals(sub)){
            String ore = get(tok, 4, "@copper");
            if(!isSafeDeclTarget(ox) || !isSafeDeclTarget(oy) || !isSafeDeclTarget(found) || !isSafeCodeAtom(ore)){
                writeLine("__raw(" + TsExprBridge.quoteMlog(joinTokens(tok)) + ");", sugarIdx); return;
            }
            writeDestructure(new String[]{ox, oy, found}, "ulocate.ore(" + ore + ")", sugarIdx);
        }else if("building".equals(sub)){
            if(!isSafeDeclTarget(ox) || !isSafeDeclTarget(oy) || !isSafeDeclTarget(found) || !isSafeDeclTarget(bld)){
                writeLine("__raw(" + TsExprBridge.quoteMlog(joinTokens(tok)) + ");", sugarIdx); return;
            }
            writeDestructure(new String[]{ox, oy, found, bld}, "ulocate.building(\"" + get(tok, 2, "core") + "\", " + pyBool(get(tok, 3, "true")) + ")", sugarIdx);
        }else{
            if(!isSafeDeclTarget(ox) || !isSafeDeclTarget(oy) || !isSafeDeclTarget(found) || !isSafeDeclTarget(bld)){
                writeLine("__raw(" + TsExprBridge.quoteMlog(joinTokens(tok)) + ");", sugarIdx); return;
            }
            writeDestructure(new String[]{ox, oy, found, bld}, "ulocate." + sub + "()", sugarIdx);
        }
    }

    private void closeBlock(int sugarIdx){
        BlockKind kind = blockStack.isEmpty() ? BlockKind.NORMAL : blockStack.pop();
        String tail = pendingBlockTail.isEmpty() ? "" : pendingBlockTail.pop();
        if(!tail.isEmpty()){
            writeLine(tail, sugarIdx);
        }
        if(kind == BlockKind.RAW){
            writeLine("__raw(\"blockend\");", sugarIdx);
            return;
        }
        if(kind == BlockKind.SWITCH){
            boolean wasInCase = !switchCaseStack.isEmpty() && Boolean.TRUE.equals(switchCaseStack.pop());
            if(wasInCase) indent = Math.max(0, indent - 1);
        }
        if(lang == CodeLanguage.PYTHON){
            if(!blockHasBody){
                writeLine("pass", -1);
            }
            indent = Math.max(0, indent - 1);
            blockHasBody = true;
            return;
        }
        indent = Math.max(0, indent - 1);
        writeLine("}", sugarIdx);
    }

    private String declKeyword(){
        if(lang == CodeLanguage.PYTHON) return "";
        if(lang == CodeLanguage.CPP) return "auto ";
        return "let ";
    }

    private String assignPrefix(String dst){
        if(dst.startsWith("@") || !declaredVars.add(dst)){
            return dst + " = ";
        }
        return declKeyword() + dst + " = ";
    }

    private void writeStmt(String stmt, int sugarIdx){
        writeLine(lang == CodeLanguage.PYTHON ? stmt : (stmt + ";"), sugarIdx);
    }

    private void writeDestructure(String[] names, String rhs, int sugarIdx){
        String[] clean = new String[names.length];
        for(int i = 0; i < names.length; i++) clean[i] = "0".equals(names[i]) ? "_" : names[i];
        String joined = joinArray(", ", clean);
        if(lang == CodeLanguage.PYTHON){
            writeLine(joined + " = " + rhs, sugarIdx);
        }else if(lang == CodeLanguage.CPP){
            writeLine("auto [" + joined + "] = " + rhs + ";", sugarIdx);
        }else{
            writeLine("[" + joined + "] = " + rhs + ";", sugarIdx);
        }
    }

    private String pyCond(String cond){
        if(lang != CodeLanguage.PYTHON || cond == null) return cond;
        StringBuilder sb = new StringBuilder(cond.length() + 8);
        int i = 0, len = cond.length();
        while(i < len){
            char c = cond.charAt(i);
            if(c == '"'){
                sb.append(c);
                i++;
                while(i < len){
                    char ch = cond.charAt(i++);
                    sb.append(ch);
                    if(ch == '\\' && i < len){ sb.append(cond.charAt(i++)); }
                    else if(ch == '"') break;
                }
                continue;
            }
            if(c == '=' && i + 2 < len && cond.charAt(i + 1) == '=' && cond.charAt(i + 2) == '='){
                sb.append("==");
                i += 3;
                continue;
            }
            if(c == '!' && i + 2 < len && cond.charAt(i + 1) == '=' && cond.charAt(i + 2) == '='){
                sb.append("!=");
                i += 3;
                continue;
            }
            if(c == '!' && (i + 1 >= len || cond.charAt(i + 1) != '=')){
                if(sb.length() > 0 && Character.isLetterOrDigit(sb.charAt(sb.length() - 1))) sb.append(' ');
                sb.append("not ");
                i++;
                while(i < len && cond.charAt(i) == ' ') i++;
                continue;
            }
            if(c == '&' && i + 1 < len && cond.charAt(i + 1) == '&'){
                if(sb.length() > 0 && sb.charAt(sb.length() - 1) != ' ') sb.append(' ');
                sb.append("and");
                i += 2;
                if(i < len && cond.charAt(i) != ' ') sb.append(' ');
                continue;
            }
            if(c == '|' && i + 1 < len && cond.charAt(i + 1) == '|'){
                if(sb.length() > 0 && sb.charAt(sb.length() - 1) != ' ') sb.append(' ');
                sb.append("or");
                i += 2;
                if(i < len && cond.charAt(i) != ' ') sb.append(' ');
                continue;
            }
            if(Character.isLetter(c) || c == '_'){
                int start = i;
                while(i < len && (Character.isLetterOrDigit(cond.charAt(i)) || cond.charAt(i) == '_')) i++;
                String word = cond.substring(start, i);
                if("true".equals(word)) sb.append("True");
                else if("false".equals(word)) sb.append("False");
                else if("null".equals(word)) sb.append("None");
                else sb.append(word);
                continue;
            }
            sb.append(c);
            i++;
        }
        return sb.toString();
    }

    private String pyBool(String v){
        if(lang != CodeLanguage.PYTHON) return v;
        if("true".equals(v)) return "True";
        if("false".equals(v)) return "False";
        return v;
    }

    private String formatExpr(String e){
        return lang == CodeLanguage.PYTHON ? pyCond(e) : e;
    }

    private void writeLine(String text, int sugarIdx){
        String lineText = text;
        if(lang == CodeLanguage.PYTHON && lineText != null){
            if(lineText.endsWith(";")) lineText = lineText.substring(0, lineText.length() - 1);
            if("break".equals(lineText) && !blockStack.isEmpty() && blockStack.peek() == BlockKind.SWITCH && !switchCaseStack.isEmpty() && Boolean.TRUE.equals(switchCaseStack.peek())) return; // Python match does not need break
        }
        blockHasBody = !lineText.endsWith(":");
        for(int i = 0; i < indent; i++){
            out.append("  ");
        }
        out.append(lineText).append('\n');
        if(sugarIdx >= 0){
            sourceMap.add(currentTsLine, sugarIdx, sugarIdx + 1);
        }
        currentTsLine++;
    }

    private String parseSugarCond(List<String> tok, int start){
        String first = get(tok, start, "true");
        if("expr".equals(first) || "exprsc".equals(first)){
            return TsExprBridge.fromSugarExpr(unquote(get(tok, start + 1, "true")), lang);
        }
        String op = get(tok, start + 1, "notEqual");
        String rhs = get(tok, start + 2, "false");
        if("always".equals(op) || ("true".equals(first) && "notEqual".equals(op) && "false".equals(rhs))){
            return "true";
        }
        return first + " " + TsExprBridge.fromConditionOp(op) + " " + rhs;
    }

    private static int findTopLevelAssign(String line){
        boolean inQuote = false;
        int paren = 0, bracket = 0;
        for(int i = 0; i < line.length(); i++){
            char c = line.charAt(i);
            if(c == '"' && (i == 0 || line.charAt(i - 1) != '\\')){
                inQuote = !inQuote;
                continue;
            }
            if(inQuote) continue;
            if(c == '(') paren++;
            else if(c == ')') paren--;
            else if(c == '[') bracket++;
            else if(c == ']') bracket--;
            else if(c == '=' && paren == 0 && bracket == 0){
                char prev = i > 0 ? line.charAt(i - 1) : 0;
                char next = i + 1 < line.length() ? line.charAt(i + 1) : 0;
                if(prev != '=' && prev != '!' && prev != '<' && prev != '>' && next != '='){
                    return i;
                }
            }
        }
        return -1;
    }

    private static List<String> tokenizeMlogLine(String line){
        List<String> tokens = new ArrayList<>();
        int i = 0, len = line.length();
        while(i < len){
            while(i < len && Character.isWhitespace(line.charAt(i))) i++;
            if(i >= len) break;
            if(line.charAt(i) == '"'){
                int start = i++;
                while(i < len){
                    char ch = line.charAt(i);
                    if(ch == '\\' && i + 1 < len){
                        i += 2;
                    }else if(ch == '"'){
                        i++;
                        break;
                    }else{
                        i++;
                    }
                }
                tokens.add(line.substring(start, i));
            }else{
                int start = i;
                while(i < len && !Character.isWhitespace(line.charAt(i))) i++;
                tokens.add(line.substring(start, i));
            }
        }
        return tokens;
    }

    private static String get(List<String> list, int idx, String def){
        return idx < list.size() ? list.get(idx) : def;
    }

    private static String unquote(String s){
        if(s == null) return "";
        if(s.length() >= 2 && s.charAt(0) == '"' && s.charAt(s.length() - 1) == '"'){
            return s.substring(1, s.length() - 1).replace("\\\"", "\"").replace("\\\\", "\\");
        }
        return s;
    }
    private static void sanitizeTempRegisters(List<String> tok){
        // Rename compiler temp registers _0.._9 to _tmp0.._tmp9 so TS semantic check never rejects them
        String op = tok.get(0);
        if("__raw".equals(op) || "__debug".equals(op)) return;
        for(int i = 1; i < tok.size(); i++){
            String t = tok.get(i);


            if(t.startsWith("__ls_") && t.length() > 5){
                tok.set(i, "_ls_" + t.substring(5));
            }else if(t.length() >= 2 && t.charAt(0) == '_'){
                boolean allDigits = true;
                for(int k = 1; k < t.length(); k++){
                    char c = t.charAt(k);
                    if(c < '0' || c > '9'){ allDigits = false; break; }
                }
                if(allDigits) tok.set(i, "_tmp" + t.substring(1));
            }
        }
    }

    private static int findTopLevelComma(String s){
        int p = 0, b = 0;
        boolean q = false;
        for(int i = 0; i < s.length(); i++){
            char c = s.charAt(i);
            if(c == '"' && (i == 0 || s.charAt(i - 1) != '\\')){ q = !q; continue; }
            if(q) continue;
            if(c == '(') p++;
            else if(c == ')') p--;
            else if(c == '[') b++;
            else if(c == ']') b--;
            else if(c == ',' && p == 0 && b == 0) return i;
        }
        return -1;
    }

    private static String joinTokens(List<String> list){
        StringBuilder sb = new StringBuilder();
        for(int i = 0; i < list.size(); i++){
            if(i > 0) sb.append(' ');
            sb.append(list.get(i));
        }
        return sb.toString();
    }

    private static String joinArray(String sep, String[] arr){
        StringBuilder sb = new StringBuilder();
        for(int i = 0; i < arr.length; i++){
            if(i > 0) sb.append(sep);
            sb.append(arr[i]);
        }
        return sb.toString();
    }


    private static String formatCppParams(String params){
        if(params == null || params.trim().isEmpty()) return "";
        String[] parts = params.split(",");
        StringBuilder sb = new StringBuilder();
        for(int i = 0; i < parts.length; i++){
            String p = parts[i].trim();
            if(p.isEmpty()) continue;
            if(sb.length() > 0) sb.append(", ");
            sb.append("auto ").append(p);
        }
        return sb.toString();
    }

    private static final class ExprHint{
        final int endIdx;
        final String dest;
        final String expr;
        final boolean chain;

        ExprHint(int endIdx, String dest, String expr, boolean chain){
            this.endIdx = endIdx;
            this.dest = dest;
            this.expr = expr;
            this.chain = chain;
        }
    }

    private static final class FoldedExpr{
        final int startIdx;
        final int endIdx;
        final String dest;
        final String expr;

        FoldedExpr(int startIdx, int endIdx, String dest, String expr){
            this.startIdx = startIdx;
            this.endIdx = endIdx;
            this.dest = dest;
            this.expr = expr;
        }
    }

    private static String[] parseExprMarker(String line, String prefix){
        if(line == null || !line.startsWith(prefix)) return null;
        String rest = line.substring(prefix.length()).trim();
        if(rest.isEmpty() || rest.startsWith("\"")) return null;
        int sp = rest.indexOf(' ');
        if(sp <= 0) return null;
        String dest = rest.substring(0, sp).trim();
        String quoted = rest.substring(sp + 1).trim();
        if(dest.isEmpty() || quoted.length() < 2 || quoted.charAt(0) != '"' || quoted.charAt(quoted.length() - 1) != '"'){
            return null;
        }
        String expr = SugarStatements.unescapeQuoted(quoted.substring(1, quoted.length() - 1));
        if(expr.isEmpty()) return null;
        return new String[]{dest, expr};
    }

    private static java.util.Map<Integer, FoldedExpr> buildFoldedExprChains(
        List<String> stmtLines, List<ExprHint> hints, Set<Integer> jumpTargets
    ){
        java.util.Map<Integer, FoldedExpr> folded = new java.util.HashMap<>();
        int n = stmtLines.size();
        if(n == 0) return folded;
        boolean[] claimed = new boolean[n];

        // Pass 1: explicit # @ls-expr-card-chain hints (reverse order so earlier indices stay valid)
        if(hints != null && !hints.isEmpty()){
            List<ExprHint> ordered = new ArrayList<>(hints);
            ordered.sort((a, b) -> Integer.compare(b.endIdx, a.endIdx));
            for(ExprHint hint : ordered){
                if(!hint.chain) continue;
                if(hint.endIdx < 0 || hint.endIdx >= n || hint.dest.isEmpty() || hint.expr.isEmpty()) continue;
                List<ExprCompiler.Line> expected;
                try{
                    expected = ExprCompiler.compile(hint.dest, hint.expr);
                }catch(RuntimeException ignored){
                    continue;
                }
                if(expected.size() < 2) continue;
                int start = hint.endIdx - expected.size() + 1;
                if(start < 0) continue;
                boolean ok = true;
                for(int k = 0; k < expected.size(); k++){
                    int idx = start + k;
                    if(claimed[idx] || (k > 0 && jumpTargets.contains(idx))){
                        ok = false;
                        break;
                    }
                    if(!stmtLines.get(idx).trim().equals(expected.get(k).toText().trim())){
                        ok = false;
                        break;
                    }
                }
                if(!ok) continue;
                for(int idx = start; idx <= hint.endIdx; idx++) claimed[idx] = true;
                folded.put(start, new FoldedExpr(start, hint.endIdx, hint.dest, hint.expr));
            }
        }

        // Pass 2: unmarked multi-line expr chains using compiler temp registers (_0, _1, ...)
        int i = 0;
        while(i < n){
            if(claimed[i]){ i++; continue; }
            ExprCompiler.Line first = parseFoldableLine(stmtLines.get(i));
            String firstDest = foldableLineDest(first);
            if(first == null || !ExprCompiler.isTemp(firstDest)){
                i++;
                continue;
            }
            List<ExprCompiler.Line> ops = new ArrayList<>();
            Set<String> chainTemps = new HashSet<>();
            int j = i;
            String finalDest = null;
            boolean validChain = false;
            while(j < n && !claimed[j]){
                if(j > i && jumpTargets.contains(j)) break;
                ExprCompiler.Line lineObj = parseFoldableLine(stmtLines.get(j));
                if(lineObj == null) break;
                String dest = foldableLineDest(lineObj);
                if(dest == null) break;
                ops.add(lineObj);
                if(ExprCompiler.isTemp(dest)){
                    chainTemps.add(dest);
                    j++;
                }else{
                    finalDest = dest;
                    validChain = ops.size() >= 2;
                    break;
                }
            }
            if(validChain && finalDest != null && !hasExternalTempRead(stmtLines, i, j, chainTemps)){
                String rebuilt = null;
                try{
                    rebuilt = ExprCompiler.rebuild(ops, true);
                }catch(RuntimeException ignored){
                }
                if(rebuilt != null && !rebuilt.isEmpty() && !mentionsTempRegister(rebuilt)){
                    for(int idx = i; idx <= j; idx++) claimed[idx] = true;
                    folded.put(i, new FoldedExpr(i, j, finalDest, rebuilt));
                    i = j + 1;
                    continue;
                }
            }
            i = Math.max(i + 1, j + 1);
        }
        return folded;
    }

    private static ExprCompiler.Line parseFoldableLine(String line){
        if(line == null) return null;
        List<String> tok = tokenizeMlogLine(line);
        if(tok.isEmpty()) return null;
        String head = tok.get(0);
        if("op".equals(head) && tok.size() >= 4){
            String opName = tok.get(1);
            String dest = tok.get(2);
            String a = tok.get(3);
            String b = tok.size() >= 5 ? tok.get(4) : "0";
            return new ExprCompiler.OpLine(opName, dest, a, b);
        }
        if("sensor".equals(head) && tok.size() >= 4){
            return new ExprCompiler.SensorLine(tok.get(1), tok.get(2), tok.get(3));
        }
        if("read".equals(head) && tok.size() >= 4){
            return new ExprCompiler.ReadLine(tok.get(1), tok.get(2), tok.get(3));
        }
        if("select".equals(head) && tok.size() >= 7){
            return new ExprCompiler.SelectLine(tok.get(1), tok.get(2), tok.get(3), tok.get(4), tok.get(5), tok.get(6));
        }
        return null;
    }

    private static String foldableLineDest(ExprCompiler.Line line){
        if(line instanceof ExprCompiler.OpLine op) return op.dest;
        if(line instanceof ExprCompiler.SensorLine sen) return sen.dest;
        if(line instanceof ExprCompiler.ReadLine read) return read.dest;
        if(line instanceof ExprCompiler.SelectLine sel) return sel.result;
        return null;
    }

    private static boolean hasExternalTempRead(List<String> stmtLines, int start, int end, Set<String> temps){
        if(temps.isEmpty()) return false;
        Set<String> live = new HashSet<>(temps);
        for(int idx = end + 1; idx < stmtLines.size() && !live.isEmpty(); idx++){
            List<String> tok = tokenizeMlogLine(stmtLines.get(idx));
            if(tok.isEmpty()) continue;
            String head = tok.get(0);
            int writeIdx = -1;
            if("op".equals(head) && tok.size() >= 3){
                writeIdx = 2;
            }else if(("set".equals(head) || "sensor".equals(head) || "read".equals(head) || "select".equals(head)) && tok.size() >= 2){
                writeIdx = 1;
            }
            for(int k = 1; k < tok.size(); k++){
                if(k == writeIdx) continue;
                if(live.contains(tok.get(k))) return true;
            }
            if(writeIdx >= 0){
                live.remove(tok.get(writeIdx));
            }
        }
        return false;
    }

    private static boolean mentionsTempRegister(String expr){
        if(expr == null || expr.isEmpty()) return false;
        boolean inQuote = false;
        int len = expr.length();
        int i = 0;
        while(i < len){
            char c = expr.charAt(i);
            if(c == '"' && (i == 0 || expr.charAt(i - 1) != '\\')){
                inQuote = !inQuote;
                i++;
                continue;
            }
            if(inQuote){ i++; continue; }
            if(Character.isLetter(c) || c == '_' || c == '@'){
                int start = i++;
                while(i < len && (Character.isLetterOrDigit(expr.charAt(i)) || expr.charAt(i) == '_')){
                    i++;
                }
                if(ExprCompiler.isTemp(expr.substring(start, i))){
                    return true;
                }
                continue;
            }
            i++;
        }
        return false;
    }
}

package logicsugar.assist.ts;

import mindustry.logic.SugarCompiler;
import mindustry.logic.SugarDebugLines;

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
    private int indent = 0;
    private int currentTsLine = 1;
    private final CodeLanguage lang;
    private boolean inSwitchCase = false;
    private boolean blockHasBody = false;

    private SugarToTs(CodeLanguage lang){
        this.lang = lang == null ? CodeLanguage.TS : lang;
    }

    public static EmitResult emit(String sugarCode, boolean privileged){
        return emit(sugarCode, privileged, CodeLanguage.TS);
    }

    public static EmitResult emit(String sugarCode, boolean privileged, CodeLanguage lang){
        SugarToTs emitter = new SugarToTs(lang);
        if(sugarCode == null || sugarCode.isEmpty()){
            return new EmitResult("", emitter.sourceMap, emitter.warnings);
        }
        // Strip carrier lines & internal markers FIRST, then strip trailing entry-skip (set @counter 0)
        StringBuilder preFiltered = new StringBuilder(sugarCode.length());
        String[] preLines = sugarCode.split("\\r?\\n", -1);
        for(int i = 0; i < preLines.length; i++){
            String t = preLines[i].trim();
            if(t.startsWith("# @logic-sugar-") || t.startsWith("# @ls-expr-card")
                || t.startsWith("set __ls_sugar") || t.startsWith("set __ls_lib")){
                continue;
            }
            if(preFiltered.length() > 0) preFiltered.append('\n');
            preFiltered.append(preLines[i]);
        }
        String cleaned = SugarCompiler.withoutEntrySkip(preFiltered.toString());
        String[] rawLines = cleaned.split("\\r?\\n", -1);
        int sugarIdx = 0;
        for(int i = 0; i < rawLines.length; i++){
            String trimmed = rawLines[i].trim();
            if(trimmed.isEmpty()) continue;
            if(trimmed.startsWith("#")){
                emitter.writeLine((emitter.lang == CodeLanguage.PYTHON ? "#" : "//") + trimmed.substring(1), -1);
                continue;
            }
            emitter.emitSugarLine(trimmed, sugarIdx);
            sugarIdx++;
        }
        // Close any unclosed blocks defensively
        while(!emitter.blockStack.isEmpty()){
            emitter.closeBlock(-1);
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
                writeStmt(prefix + lhs + " = " + formatExpr(TsExprBridge.fromSugarExpr(rhs)), sugarIdx);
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
            indent = Math.max(0, indent - 1);
            String cond = parseSugarCond(tok, 1);
            writeLine(lang == CodeLanguage.PYTHON ? ("elif " + pyCond(cond) + ":") : ("} else if (" + cond + ") {"), sugarIdx);
            indent++;
            return;
        }
        if("else".equals(op)){
            indent = Math.max(0, indent - 1);
            writeLine(lang == CodeLanguage.PYTHON ? "else:" : "} else {", sugarIdx);
            indent++;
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
            if(lang == CodeLanguage.PYTHON && "lessThan".equals(mode) && !"~".equals(init)){
                String cmp = get(tok, 5, "0");
                String rangeArgs = "1".equals(step) || "~".equals(step)
                    ? (init + ", " + cmp)
                    : (init + ", " + cmp + ", " + step);
                writeLine("for " + var + " in range(" + rangeArgs + "):", sugarIdx);
            }else if(lang == CodeLanguage.PYTHON){
                String condPart = ("expr".equals(mode) || "exprsc".equals(mode))
                    ? pyCond(TsExprBridge.fromSugarExpr(unquote(get(tok, 5, "true"))))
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
            declaredVars.add(var);
            if(lang == CodeLanguage.PYTHON){
                writeLine("for " + var + " in unitfor(" + cnt + ", " + type + "):", sugarIdx);
            }else if(lang == CodeLanguage.CPP){
                writeLine("for (auto " + var + " : unitfor(" + cnt + ", " + type + ")) {", sugarIdx);
            }else{
                writeLine("for (const " + var + " of unitfor(" + cnt + ", " + type + ")) {", sugarIdx);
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
            inSwitchCase = false;
            return;
        }
        if("case".equals(op)){
            if(inSwitchCase) indent = Math.max(0, indent - 1);
            writeLine("case " + get(tok, 1, "0") + ":", sugarIdx);
            indent++;
            inSwitchCase = true;
            return;
        }
        if("default".equals(op)){
            if(inSwitchCase) indent = Math.max(0, indent - 1);
            writeLine(lang == CodeLanguage.PYTHON ? "case _:" : "default:", sugarIdx);
            indent++;
            inSwitchCase = true;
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
            String args = TsExprBridge.fromSugarExpr(unquote(get(tok, 2, "")));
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
            String args = TsExprBridge.fromSugarExpr(unquote(get(tok, 3, "")));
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
                writeLine("return " + TsExprBridge.fromSugarExpr(expr) + ";", sugarIdx);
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
                writeLine("def " + name + "(" + params + "):", sugarIdx);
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
            case "span": {
                String dname = get(tok, 1, "big");
                String expr = get(tok, 2, "\"cell1 + cell2\"");
                if(!expr.startsWith("\"")) expr = TsExprBridge.quoteMlog(expr);
                writeLine(assignPrefix(dname) + "span(" + expr + ");", sugarIdx);
                return;
            }
            case "record": {
                String dname = get(tok, 1, "rec");
                String fields = get(tok, 2, "\"x, y\"");
                if(!fields.startsWith("\"")) fields = TsExprBridge.quoteMlog(fields);
                writeLine(assignPrefix(dname) + "record(" + fields + ");", sugarIdx);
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
                writeLine(assignPrefix(dst) + val + ";", sugarIdx);
                return;
            }
            case "op": {
                emitOp(tok, sugarIdx);
                return;
            }
            case "read":
                writeLine(assignPrefix(get(tok, 1, "result")) + "read(" + get(tok, 2, "cell1") + ", " + get(tok, 3, "0") + ");", sugarIdx);
                return;
            case "write":
                writeLine("write(" + get(tok, 1, "0") + ", " + get(tok, 2, "cell1") + ", " + get(tok, 3, "0") + ");", sugarIdx);
                return;
            case "print":
                writeLine("print(" + get(tok, 1, "\"\"") + ");", sugarIdx);
                return;
            case "printchar":
                writeLine("printchar(" + get(tok, 1, "65") + ");", sugarIdx);
                return;
            case "format":
                writeLine("format(" + get(tok, 1, "\"\"") + ");", sugarIdx);
                return;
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
            case "printflush":
                writeLine("printflush(" + get(tok, 1, "message1") + ");", sugarIdx);
                return;
            case "drawflush":
                writeLine("drawflush(" + get(tok, 1, "display1") + ");", sugarIdx);
                return;
            case "getlink":
                writeLine(assignPrefix(get(tok, 1, "link")) + "getlink(" + get(tok, 2, "0") + ");", sugarIdx);
                return;
            case "sensor": {
                String dst = get(tok, 1, "result");
                String from = get(tok, 2, "block1");
                String prop = get(tok, 3, "@copper");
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
                writeLine(assignPrefix(dst) + "uradar(\"" + t1 + "\", \"" + t2 + "\", \"" + t3 + "\", \"" + sort + "\", " + order + ");", sugarIdx);
                return;
            }
            case "lookup":
                writeLine(assignPrefix(get(tok, 2, "result")) + "lookup." + get(tok, 1, "item") + "(" + get(tok, 3, "0") + ");", sugarIdx);
                return;
            case "packcolor":
                writeLine(assignPrefix(get(tok, 1, "result")) + "packcolor(" + get(tok, 2, "1") + ", " + get(tok, 3, "1") + ", " + get(tok, 4, "1") + ", " + get(tok, 5, "1") + ");", sugarIdx);
                return;
            case "unpackcolor":
                writeDestructure(new String[]{get(tok, 1, "r"), get(tok, 2, "g"), get(tok, 3, "b"), get(tok, 4, "a")}, "unpackcolor(" + get(tok, 5, "0") + ")", sugarIdx);
                return;
            case "wait":
                writeLine("wait(" + get(tok, 1, "0.5") + ");", sugarIdx);
                return;
            case "stop":
                writeLine("stop();", sugarIdx);
                return;
            case "end":
                writeLine("end();", sugarIdx);
                return;
            case "noop":
                writeLine("noop();", sugarIdx);
                return;
            case "ubind":
                writeLine("ubind(" + get(tok, 1, "@poly") + ");", sugarIdx);
                return;
            case "ucontrol":
                emitUControlTs(tok, sugarIdx);
                return;
            case "ulocate":
                emitULocateTs(tok, sugarIdx);
                return;
            case "unitbind":
                writeLine(assignPrefix(get(tok, 2, "u")) + "unitbind(" + get(tok, 1, "@poly") + ");", sugarIdx);
                return;
            case "unitnext":
                writeLine(assignPrefix(get(tok, 2, "u")) + "unitnext(" + get(tok, 1, "@poly") + ");", sugarIdx);
                return;
            case "unitfree":
                writeLine("unitfree(" + get(tok, 1, "u") + ");", sugarIdx);
                return;
            case "getblock":
                writeLine(assignPrefix(get(tok, 2, "result")) + "getblock." + get(tok, 1, "block") + "(" + get(tok, 3, "0") + ", " + get(tok, 4, "0") + ");", sugarIdx);
                return;
            case "setblock":
                writeLine("setblock." + get(tok, 1, "block") + "(" + get(tok, 2, "@air") + ", " + get(tok, 3, "0") + ", " + get(tok, 4, "0") + ", " + get(tok, 5, "@derelict") + ", " + get(tok, 6, "0") + ");", sugarIdx);
                return;
            case "setrate":
                writeLine("setrate(" + get(tok, 1, "10") + ");", sugarIdx);
                return;
            case "sync":
                writeLine("sync(" + get(tok, 1, "var") + ");", sugarIdx);
                return;
            case "getflag":
                writeLine(assignPrefix(get(tok, 1, "result")) + "getflag(" + get(tok, 2, "\"flag\"") + ");", sugarIdx);
                return;
            case "setflag":
                writeLine("setflag(" + get(tok, 1, "\"flag\"") + ", " + get(tok, 2, "true") + ");", sugarIdx);
                return;
            case "setprop":
                writeLine("setprop(" + get(tok, 1, "@copper") + ", " + get(tok, 2, "block1") + ", " + get(tok, 3, "0") + ");", sugarIdx);
                return;
            case "localeprint":
                writeLine("localeprint(" + get(tok, 1, "\"name\"") + ");", sugarIdx);
                return;
            default:
                // Lossless passthrough for raw jumps, data declarations, or third-party mod statements
                writeLine("__raw(" + TsExprBridge.quoteMlog(line) + ");", sugarIdx);
                return;
        }
    }

    private void emitOp(List<String> tok, int sugarIdx){
        String kind = get(tok, 1, "add");
        String dst = get(tok, 2, "result");
        String a = get(tok, 3, "a");
        String b = get(tok, 4, "b");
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
            case "strictEqual": writeLine(prefix + a + " === " + b + ";", sugarIdx); return;
            case "lessThan": writeLine(prefix + a + " < " + b + ";", sugarIdx); return;
            case "lessThanEq": writeLine(prefix + a + " <= " + b + ";", sugarIdx); return;
            case "greaterThan": writeLine(prefix + a + " > " + b + ";", sugarIdx); return;
            case "greaterThanEq": writeLine(prefix + a + " >= " + b + ";", sugarIdx); return;
            case "land": writeLine(prefix + a + " && " + b + ";", sugarIdx); return;
            case "shl": writeLine(prefix + a + " << " + b + ";", sugarIdx); return;
            case "shr": writeLine(prefix + a + " >> " + b + ";", sugarIdx); return;
            case "ushr": writeLine(prefix + a + " >>> " + b + ";", sugarIdx); return;
            case "and": writeLine(prefix + a + " & " + b + ";", sugarIdx); return;
            case "or": writeLine(prefix + a + " | " + b + ";", sugarIdx); return;
            case "xor": writeLine(prefix + a + " ^ " + b + ";", sugarIdx); return;
            case "not": writeLine(prefix + "~" + a + ";", sugarIdx); return;
            case "max":
            case "min":
            case "atan2":
            case "len":
            case "angle":
            case "angleDiff":
            case "noise":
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
            writeLine(assignPrefix(dst) + "ucontrol.within(" + get(tok, 2, "0") + ", " + get(tok, 3, "0") + ", " + get(tok, 4, "0") + ");", sugarIdx);
            return;
        }
        if("getBlock".equals(sub)){
            writeDestructure(new String[]{get(tok, 4, "type"), get(tok, 5, "building"), get(tok, 6, "floor")}, "ucontrol.getBlock(" + get(tok, 2, "0") + ", " + get(tok, 3, "0") + ")", sugarIdx);
            return;
        }
        TsCatalog.SubcommandSpec spec = TsCatalog.NAMESPACES.get("ucontrol").get(sub);
        int argc = spec != null ? spec.inParams.length : 0;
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
            writeDestructure(new String[]{ox, oy, found}, "ulocate.ore(" + get(tok, 4, "@copper") + ")", sugarIdx);
        }else if("building".equals(sub)){
            writeDestructure(new String[]{ox, oy, found, bld}, "ulocate.building(\"" + get(tok, 2, "core") + "\", " + pyBool(get(tok, 3, "true")) + ")", sugarIdx);
        }else{
            writeDestructure(new String[]{ox, oy, found, bld}, "ulocate." + sub + "()", sugarIdx);
        }
    }

    private void closeBlock(int sugarIdx){
        BlockKind kind = blockStack.isEmpty() ? BlockKind.NORMAL : blockStack.pop();
        String tail = pendingBlockTail.isEmpty() ? "" : pendingBlockTail.pop();
        if(!tail.isEmpty()){
            writeLine(tail, sugarIdx);
        }
        if(kind == BlockKind.SWITCH && inSwitchCase){
            indent = Math.max(0, indent - 1);
            inSwitchCase = false;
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
            if(c == '&' && i + 1 < len && cond.charAt(i + 1) == '&'){
                sb.append(" and ");
                i += 2;
                continue;
            }
            if(c == '|' && i + 1 < len && cond.charAt(i + 1) == '|'){
                sb.append(" or ");
                i += 2;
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
            if("break".equals(lineText) && inSwitchCase) return; // Python match does not need break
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
            return TsExprBridge.fromSugarExpr(unquote(get(tok, start + 1, "true")));
        }
        String op = get(tok, start + 1, "notEqual");
        String rhs = get(tok, start + 2, "false");
        if("true".equals(first) && "notEqual".equals(op) && "false".equals(rhs)){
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
            if(t.length() >= 2 && t.charAt(0) == '_'){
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
}

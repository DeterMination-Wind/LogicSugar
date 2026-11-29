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
        FUNC
    }

    private final StringBuilder out = new StringBuilder();
    private final TsSourceMap sourceMap = new TsSourceMap();
    private final List<TsDiagnostic> warnings = new ArrayList<>();
    private final Deque<BlockKind> blockStack = new ArrayDeque<>();
    private final Set<String> declaredVars = new HashSet<>();
    private int indent = 0;
    private int currentTsLine = 1;
    private boolean inSwitchCase = false;

    private SugarToTs(){}

    public static EmitResult emit(String sugarCode, boolean privileged){
        SugarToTs emitter = new SugarToTs();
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
                emitter.writeLine("//" + trimmed.substring(1), -1);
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
                String prefix = (!lhs.contains("[") && !lhs.startsWith("@") && declaredVars.add(lhs)) ? "let " : "";
                writeLine(prefix + lhs + " = " + TsExprBridge.fromSugarExpr(rhs) + ";", sugarIdx);
                return;
            }
        }

        List<String> tok = tokenizeMlogLine(line);
        if(tok.isEmpty()) return;
        String op = tok.get(0);

        // Structured Sugar control flow
        if("ifbegin".equals(op) || "ifbeginc".equals(op)){
            String cond = parseSugarCond(tok, 1);
            writeLine("if (" + cond + ") {", sugarIdx);
            indent++;
            blockStack.push(BlockKind.NORMAL);
            return;
        }
        if("elif".equals(op)){
            indent = Math.max(0, indent - 1);
            String cond = parseSugarCond(tok, 1);
            writeLine("} else if (" + cond + ") {", sugarIdx);
            indent++;
            return;
        }
        if("else".equals(op)){
            indent = Math.max(0, indent - 1);
            writeLine("} else {", sugarIdx);
            indent++;
            return;
        }
        if("whilebegin".equals(op) || "whilebeginc".equals(op)){
            String cond = parseSugarCond(tok, 1);
            writeLine("while (" + cond + ") {", sugarIdx);
            indent++;
            blockStack.push(BlockKind.NORMAL);
            return;
        }
        if("forbegin".equals(op) || "forbeginc".equals(op)){
            String var = get(tok, 1, "i");
            String init = get(tok, 2, "~");
            String step = get(tok, 3, "~");
            String mode = get(tok, 4, "lessThan");
            String initPart = "~".equals(init) ? "" : ("let " + var + " = " + init);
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
            declaredVars.add(var);
            writeLine("for (" + initPart + "; " + condPart + "; " + stepPart + ") {", sugarIdx);
            indent++;
            blockStack.push(BlockKind.NORMAL);
            return;
        }
        if("unitfor".equals(op) || "unitforc".equals(op)){
            String cnt = get(tok, 1, "1");
            String type = get(tok, 2, "@poly");
            String var = get(tok, 3, "u");
            declaredVars.add(var);
            writeLine("for (const " + var + " of unitfor(" + cnt + ", " + type + ")) {", sugarIdx);
            indent++;
            blockStack.push(BlockKind.NORMAL);
            return;
        }
        if("switchbegin".equals(op) || "switchbeginc".equals(op)){
            String val = get(tok, 1, "i");
            writeLine("switch (" + val + ") {", sugarIdx);
            indent++;
            blockStack.push(BlockKind.SWITCH);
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
            writeLine("default:", sugarIdx);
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
            writeLine("function " + name + "(" + params + ")" + retSuffix + " {", sugarIdx);
            indent++;
            blockStack.push(BlockKind.FUNC);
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
            int comma = args.indexOf(',');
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
        if("blockend".equals(op) || "forend".equals(op) || "whileend".equals(op) || "switchend".equals(op)){
            closeBlock(sugarIdx);
            return;
        }

        // Standard Mindustry & LogicSugar statements (preserving exact source opcode names)
        switch(op){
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
                writeLine("[" + get(tok, 1, "r") + ", " + get(tok, 2, "g") + ", " + get(tok, 3, "b") + ", " + get(tok, 4, "a") + "] = unpackcolor(" + get(tok, 5, "0") + ");", sugarIdx);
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
                writeLine("__raw(" + TsExprBridge.quoteMlog(String.join(" ", tok)) + ");", sugarIdx);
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
            writeLine("[" + get(tok, 4, "type") + ", " + get(tok, 5, "building") + ", " + get(tok, 6, "floor") + "] = ucontrol.getBlock(" + get(tok, 2, "0") + ", " + get(tok, 3, "0") + ");", sugarIdx);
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
            writeLine("[" + ox + ", " + oy + ", " + found + "] = ulocate.ore(" + get(tok, 4, "@copper") + ");", sugarIdx);
        }else if("building".equals(sub)){
            writeLine("[" + ox + ", " + oy + ", " + found + ", " + bld + "] = ulocate.building(\"" + get(tok, 2, "core") + "\", " + get(tok, 3, "true") + ");", sugarIdx);
        }else{
            writeLine("[" + ox + ", " + oy + ", " + found + ", " + bld + "] = ulocate." + sub + "();", sugarIdx);
        }
    }

    private void closeBlock(int sugarIdx){
        BlockKind kind = blockStack.isEmpty() ? BlockKind.NORMAL : blockStack.pop();
        if(kind == BlockKind.SWITCH && inSwitchCase){
            indent = Math.max(0, indent - 1);
            inSwitchCase = false;
        }
        indent = Math.max(0, indent - 1);
        writeLine("}", sugarIdx);
    }

    private String assignPrefix(String dst){
        if(dst.startsWith("@") || !declaredVars.add(dst)){
            return dst + " = ";
        }
        return "let " + dst + " = ";
    }

    private void writeLine(String text, int sugarIdx){
        for(int i = 0; i < indent; i++){
            out.append("  ");
        }
        out.append(text).append('\n');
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
}

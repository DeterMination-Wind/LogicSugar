package logicsugar.assist.ts;

import logicsugar.assist.expr.ExprCompiler;
import logicsugar.assist.expr.ExprTextImport;

import java.util.ArrayList;
import java.util.List;

/**
 * Lowers a parsed {@link TsAst.Program} into valid LogicSugar source text with accurate
 * {@code destIndex} backpatching and {@link TsSourceMap} entries.
 */
public final class TsToSugar{
    public static final class Result{
        public final String sugarCode;
        public final TsSourceMap sourceMap;
        public final List<TsDiagnostic> diagnostics;

        public Result(String sugarCode, TsSourceMap sourceMap, List<TsDiagnostic> diagnostics){
            this.sugarCode = sugarCode;
            this.sourceMap = sourceMap;
            this.diagnostics = diagnostics;
        }
    }

    private final List<String> lines = new ArrayList<>();
    private final TsSourceMap sourceMap = new TsSourceMap();
    private final List<TsDiagnostic> diagnostics;
    private final java.util.Set<String> knownFunctions = new java.util.HashSet<>();
    private int tempSeq = 0;

    private TsToSugar(List<TsDiagnostic> diagnostics){
        this.diagnostics = diagnostics;
    }

    public static Result lower(TsAst.Program program, List<TsDiagnostic> diagnostics){
        List<TsDiagnostic> diags = diagnostics == null ? new ArrayList<>() : diagnostics;
        TsToSugar emitter = new TsToSugar(diags);
        if(program != null){
            for(TsAst.Stmt st : program.statements){
                if(st instanceof TsAst.FuncDeclStmt fn && fn.name != null && !fn.name.isEmpty()){
                    emitter.knownFunctions.add(fn.name);
                }
            }
            for(TsAst.Stmt st : program.statements){
                emitter.emitStmt(st);
            }
        }
        StringBuilder sb = new StringBuilder();
        for(int i = 0; i < emitter.lines.size(); i++){
            if(i > 0) sb.append('\n');
            sb.append(emitter.lines.get(i));
        }
        return new Result(sb.toString(), emitter.sourceMap, diags);
    }

    private int emitLine(int tsLine, String mlog){
        int idx = lines.size();
        lines.add(mlog);
        sourceMap.add(tsLine, idx, idx + 1);
        return idx;
    }

    private void patchDest(int lineIndex, int targetIndex){
        String line = lines.get(lineIndex);
        lines.set(lineIndex, line.replace("__DEST__", String.valueOf(targetIndex)));
    }

    private String nextTemp(){
        return "_t" + (tempSeq++);
    }

    /** Ensures expr is a simple mlog operand; if complex, hoists it into a temp assignment. */
    private String operand(TsAst.Expr expr, int tsLine){
        String simple = TsExprBridge.toMlogOperand(expr);
        if(simple != null) return simple;
        String tmp = nextTemp();
        emitAssignToVar(tmp, expr, tsLine);
        return tmp;
    }

    private void emitStmt(TsAst.Stmt st){
        if(st == null || st instanceof TsAst.ErrorStmt) return;
        if(st instanceof TsAst.CommentStmt cs){
            emitLine(cs.line, "comment " + TsExprBridge.quoteMlog(cs.text));
            return;
        }

        if(st instanceof TsAst.BlockStmt block){
            for(TsAst.Stmt inner : block.statements){
                emitStmt(inner);
            }
            return;
        }

        if(st instanceof TsAst.PForStmt pf){
            String sVal = operand(pf.startExpr, pf.line);
            String eVal = operand(pf.endExpr, pf.line);
            String pVal = operand(pf.poolExpr, pf.line);
            int headerIdx = emitLine(pf.line, "pforbegin " + pf.varName + " " + sVal + " " + eVal + " " + pVal + " __DEST__");
            emitStmt(pf.body);
            int endIdx = emitLine(pf.line, "blockend");
            patchDest(headerIdx, endIdx);
            return;
        }
        if(st instanceof TsAst.WorkerBlockStmt wb){
            int headerIdx = emitLine(wb.line, "workerbegin " + wb.target + " __DEST__");
            emitStmt(wb.body);
            int endIdx = emitLine(wb.line, "blockend");
            patchDest(headerIdx, endIdx);
            return;
        }
        if(st instanceof TsAst.OffloadFuncStmt of){
            TsAst.FuncDeclStmt fn = of.func;
            String params = fn.params.isEmpty() ? "~" : joinParams(fn.params);
            String ret = "void".equals(fn.returnType) ? "void" : "value";
            int headerIdx = emitLine(of.line, "offloaddef " + fn.name + " " + params + " " + ret + " " + of.worker + " __DEST__");
            emitStmt(fn.body);
            int endIdx = emitLine(of.line, "blockend");
            patchDest(headerIdx, endIdx);
            return;
        }
        if(st instanceof TsAst.VarDeclStmt decl){
            if(decl.isConst && decl.init != null && isCompileConstInit(decl.init)){
                emitLine(decl.line, "const " + decl.name + " " + TsExprBridge.toMlogOperand(decl.init));
                return;
            }
            if(decl.init == null){
                emitLine(decl.line, "set " + decl.name + " 0");
            }else{
                emitAssignToVar(decl.name, decl.init, decl.line);
            }
            return;
        }

        if(st instanceof TsAst.DestructureDeclStmt dest){
            emitDestructure(dest);
            return;
        }

        if(st instanceof TsAst.FuncDeclStmt fn){
            StringBuilder p = new StringBuilder();
            for(int i = 0; i < fn.params.size(); i++){
                if(i > 0) p.append(',');
                p.append(fn.params.get(i).name);
            }
            String paramsToken = p.length() == 0 ? "~" : p.toString();
            String retFlag = "";
            if(fn.returnType != null && !fn.returnType.missing){
                retFlag = "void".equals(fn.returnType.name) ? " ~" : " value";
            }
            String fnName = (fn.name == null || fn.name.isEmpty()) ? "~" : fn.name;
            int headIdx = emitLine(fn.line, "funcdef " + fnName + " " + paramsToken + retFlag + " __DEST__");
            if(fn.body != null){
                for(TsAst.Stmt inner : fn.body.statements){
                    emitStmt(inner);
                }
            }
            int endIdx = emitLine(fn.line, "blockend");
            patchDest(headIdx, endIdx);
            return;
        }

        if(st instanceof TsAst.IfStmt ifs){
            int headIdx = emitLine(ifs.line, "ifbegin " + formatCondition(ifs.condition) + " __DEST__");
            if(ifs.thenBranch != null){
                for(TsAst.Stmt inner : ifs.thenBranch.statements){
                    emitStmt(inner);
                }
            }
            for(TsAst.ElseIfBranch eb : ifs.elseIfs){
                emitLine(eb.line, "elif " + formatCondition(eb.condition));
                if(eb.body != null){
                    for(TsAst.Stmt inner : eb.body.statements){
                        emitStmt(inner);
                    }
                }
            }
            if(ifs.elseBranch != null){
                emitLine(ifs.elseBranch.line, "else");
                for(TsAst.Stmt inner : ifs.elseBranch.statements){
                    emitStmt(inner);
                }
            }
            int endIdx = emitLine(ifs.line, "blockend");
            patchDest(headIdx, endIdx);
            return;
        }

        if(st instanceof TsAst.WhileStmt ws){
            int headIdx = emitLine(ws.line, "whilebegin " + formatCondition(ws.condition) + " __DEST__");
            if(ws.body != null){
                for(TsAst.Stmt inner : ws.body.statements){
                    emitStmt(inner);
                }
            }
            int endIdx = emitLine(ws.line, "blockend");
            patchDest(headIdx, endIdx);
            return;
        }

        if(st instanceof TsAst.ForStmt fs){
            emitForStmt(fs);
            return;
        }

        if(st instanceof TsAst.UnitForStmt ufs){
            String cnt = operand(ufs.count, ufs.line);
            String type = operand(ufs.unitType, ufs.line);
            int headIdx = emitLine(ufs.line, "unitfor " + cnt + " " + type + " " + ufs.varName + " __DEST__");
            if(ufs.body != null){
                for(TsAst.Stmt inner : ufs.body.statements){
                    emitStmt(inner);
                }
            }
            int endIdx = emitLine(ufs.line, "blockend");
            patchDest(headIdx, endIdx);
            return;
        }

        if(st instanceof TsAst.SwitchStmt sw){
            String val = operand(sw.value, sw.line);
            int headIdx = emitLine(sw.line, "switchbegin " + val + " __DEST__");
            for(TsAst.SwitchCase sc : sw.cases){
                if(sc.match == null){
                    emitLine(sc.line, "default");
                }else{
                    String mv = TsExprBridge.toMlogOperand(sc.match);
                    emitLine(sc.line, "case " + (mv != null ? mv : "0"));
                }
                for(TsAst.Stmt inner : sc.body){
                    emitStmt(inner);
                }
            }
            int endIdx = emitLine(sw.line, "blockend");
            patchDest(headIdx, endIdx);
            return;
        }

        if(st instanceof TsAst.ReturnStmt ret){
            if(ret.value == null){
                emitLine(ret.line, "return \"\"");
            }else{
                String exprText = TsExprBridge.toSugarExpr(ret.value);
                emitLine(ret.line, "return " + TsExprBridge.quoteMlog(exprText));
            }
            return;
        }

        if(st instanceof TsAst.BreakStmt br){
            emitLine(br.line, "break");
            return;
        }

        if(st instanceof TsAst.ContinueStmt cont){
            emitLine(cont.line, "continue");
            return;
        }

        if(st instanceof TsAst.ExprStmt es){
            emitExprStmt(es.expr, es.line);
        }
    }

    private void emitForStmt(TsAst.ForStmt fs){
        // Try to match canonical LogicSugar forbegin: for (let i = init; i < cmp; i += step)
        String varName = null;
        String initVal = "~";
        String stepVal = "~";
        boolean matchedCanonical = false;

        if(fs.init instanceof TsAst.VarDeclStmt vd){
            varName = vd.name;
            if(vd.init != null){
                String op = TsExprBridge.toMlogOperand(vd.init);
                if(op != null) initVal = op;
            }
        }else if(fs.init instanceof TsAst.ExprStmt es && es.expr instanceof TsAst.AssignExpr ae
            && ae.opKind == TsTokenBuffer.ASSIGN && ae.target instanceof TsAst.IdentExpr id){
            varName = id.name;
            String op = TsExprBridge.toMlogOperand(ae.value);
            if(op != null) initVal = op;
        }

        if(varName != null && fs.update != null){
            if(fs.update instanceof TsAst.UnaryExpr ue && ue.operand instanceof TsAst.IdentExpr id && varName.equals(id.name)){
                if(ue.opKind == TsTokenBuffer.PLUS_PLUS){ stepVal = "1"; matchedCanonical = true; }
                else if(ue.opKind == TsTokenBuffer.MINUS_MINUS){ stepVal = "-1"; matchedCanonical = true; }
            }else if(fs.update instanceof TsAst.AssignExpr ae && ae.target instanceof TsAst.IdentExpr id && varName.equals(id.name)){
                String sv = TsExprBridge.toMlogOperand(ae.value);
                if(ae.opKind == TsTokenBuffer.PLUS_ASSIGN && sv != null){
                    stepVal = sv;
                    matchedCanonical = true;
                }else if(ae.opKind == TsTokenBuffer.MINUS_ASSIGN && sv != null && isNumericLiteral(sv)){
                    stepVal = sv.startsWith("-") ? sv.substring(1) : "-" + sv;
                    matchedCanonical = true;
                }
            }
        }

        if(matchedCanonical && fs.condition != null){
            String condPart = formatForCondition(varName, fs.condition);
            if(condPart != null){
                int headIdx = emitLine(fs.line, "forbegin " + varName + " " + initVal + " " + stepVal + " " + condPart + " __DEST__");
                if(fs.body != null){
                    for(TsAst.Stmt inner : fs.body.statements){
                        emitStmt(inner);
                    }
                }
                int endIdx = emitLine(fs.line, "blockend");
                patchDest(headIdx, endIdx);
                return;
            }
        }

        // General fallback: emit init, then whilebegin(cond) { body; update; }
        if(fs.init != null) emitStmt(fs.init);
        String cond = fs.condition == null ? "true notEqual false" : formatCondition(fs.condition);
        int headIdx = emitLine(fs.line, "whilebegin " + cond + " __DEST__");
        if(fs.body != null){
            for(TsAst.Stmt inner : fs.body.statements){
                emitStmt(inner);
            }
        }
        if(fs.update != null){
            emitExprStmt(fs.update, fs.update.line);
        }
        int endIdx = emitLine(fs.line, "blockend");
        patchDest(headIdx, endIdx);
    }

    private String formatForCondition(String varName, TsAst.Expr cond){
        if(cond instanceof TsAst.BinaryExpr b && b.left instanceof TsAst.IdentExpr id && varName.equals(id.name)){
            String cop = TsExprBridge.toConditionOp(b.opKind);
            String rhs = TsExprBridge.toMlogOperand(b.right);
            if(cop != null && rhs != null){
                return cop + " " + rhs;
            }
        }
        return "expr " + TsExprBridge.quoteMlog(TsExprBridge.toSugarExpr(cond));
    }

    private String formatCondition(TsAst.Expr cond){
        if(cond == null || cond instanceof TsAst.MissingExpr){
            return "true notEqual false";
        }
        if(cond instanceof TsAst.BoolLit b){
            return b.value ? "true notEqual false" : "false notEqual false";
        }
        if(cond instanceof TsAst.BinaryExpr b){
            String cop = TsExprBridge.toConditionOp(b.opKind);
            String l = TsExprBridge.toMlogOperand(b.left);
            String r = TsExprBridge.toMlogOperand(b.right);
            if(cop != null && l != null && r != null){
                return l + " " + cop + " " + r;
            }
        }
        return "expr " + TsExprBridge.quoteMlog(TsExprBridge.toSugarExpr(cond));
    }

    private void emitExprStmt(TsAst.Expr expr, int tsLine){
        if(expr == null || expr instanceof TsAst.MissingExpr) return;

        // Assignment expression
        if(expr instanceof TsAst.AssignExpr ae){
            if(ae.target instanceof TsAst.IdentExpr id){
                if(ae.opKind == TsTokenBuffer.ASSIGN){
                    emitAssignToVar(id.name, ae.value, tsLine);
                }else{
                    String opName = compoundOpName(ae.opKind);
                    String rhs = operand(ae.value, tsLine);
                    emitLine(tsLine, "op " + opName + " " + id.name + " " + id.name + " " + rhs);
                }
                return;
            }
            if(ae.target instanceof TsAst.AtIdentExpr at){
                String atName = TsExprBridge.normalizeAt(at.name);
                String rhs = operand(ae.value, tsLine);
                if(ae.opKind == TsTokenBuffer.ASSIGN){
                    emitLine(tsLine, "set " + atName + " " + rhs);
                }else{
                    emitLine(tsLine, "op " + compoundOpName(ae.opKind) + " " + atName + " " + atName + " " + rhs);
                }
                return;
            }
            if(ae.target instanceof TsAst.IndexExpr idx){
                String obj = operand(idx.object, tsLine);
                String indexOp = operand(idx.index, tsLine);
                if(ae.opKind == TsTokenBuffer.ASSIGN){
                    String valOp = operand(ae.value, tsLine);
                    emitLine(tsLine, "write " + valOp + " " + obj + " " + indexOp);
                }else{
                    String cur = nextTemp();
                    emitLine(tsLine, "read " + cur + " " + obj + " " + indexOp);
                    String rhsOp = operand(ae.value, tsLine);
                    emitLine(tsLine, "op " + compoundOpName(ae.opKind) + " " + cur + " " + cur + " " + rhsOp);
                    emitLine(tsLine, "write " + cur + " " + obj + " " + indexOp);
                }
                return;
            }
        }

        // Prefix / postfix ++ or --
        if(expr instanceof TsAst.UnaryExpr ue
            && (ue.opKind == TsTokenBuffer.PLUS_PLUS || ue.opKind == TsTokenBuffer.MINUS_MINUS)
            && ue.operand instanceof TsAst.IdentExpr id){
            String op = (ue.opKind == TsTokenBuffer.PLUS_PLUS) ? "add" : "sub";
            emitLine(tsLine, "op " + op + " " + id.name + " " + id.name + " 1");
            return;
        }

        // Function / command call
        if(expr instanceof TsAst.CallExpr call){
            emitCall(null, call, tsLine);
            return;
        }

        diagnostics.add(TsDiagnostic.warning(tsLine, expr.column, expr.endColumn,
            "ts.lower.unused-expr", "logicsugar.ts.diag.unused_expr",
            "Expression statement has no effect"));
    }

    private void emitAssignToVar(String targetVar, TsAst.Expr rhs, int tsLine){
        if(rhs instanceof TsAst.TypeCastExpr cast){
            emitAssignToVar(targetVar, cast.expr, tsLine);
            return;
        }
        // Simple operand -> set targetVar operand
        String simple = TsExprBridge.toMlogOperand(rhs);
        if(simple != null){
            emitLine(tsLine, "set " + targetVar + " " + simple);
            return;
        }
        // Member sensor: x = building.health -> sensor x building @health
        if(rhs instanceof TsAst.MemberExpr mem && mem.member != null && !mem.member.isEmpty()
            && (mem.hasAt || TsCatalog.isSensorProperty(mem.member))){
            String obj = operand(mem.object, tsLine);
            emitLine(tsLine, "sensor " + targetVar + " " + obj + " @" + mem.member);
            return;
        }
        // Call expression returning a value
        if(rhs instanceof TsAst.TernaryExpr ter && ter.condition instanceof TsAst.BinaryExpr cmp){
            String condOp = TsExprBridge.toConditionOp(cmp.opKind);
            String lhsOp = TsExprBridge.toMlogOperand(cmp.left);
            String rhsOp = TsExprBridge.toMlogOperand(cmp.right);
            String tOp = TsExprBridge.toMlogOperand(ter.thenExpr);
            String fOp = TsExprBridge.toMlogOperand(ter.elseExpr);
            if(condOp != null && lhsOp != null && rhsOp != null && tOp != null && fOp != null){
                emitLine(tsLine, "select " + targetVar + " " + condOp + " " + lhsOp + " " + rhsOp + " " + tOp + " " + fOp);
                return;
            }
        }
        if(rhs instanceof TsAst.CallExpr call){
            if(call.callee instanceof TsAst.IdentExpr cid && emitSpecialAssignCall(targetVar, cid.name, call.args, tsLine)){
                return;
            }
            if(emitCall(targetVar, call, tsLine)){
                return;
            }
        }
        // Simple binary op -> op <opName> targetVar a b
        if(rhs instanceof TsAst.BinaryExpr bin){
            String l = TsExprBridge.toMlogOperand(bin.left);
            String r = TsExprBridge.toMlogOperand(bin.right);
            String opName = binaryLogicOp(bin.opKind);
            if(l != null && r != null && opName != null){
                emitLine(tsLine, "op " + opName + " " + targetVar + " " + l + " " + r);
                return;
            }
        }
        // General complex expression -> compile via ExprCompiler into real mlog/Sugar statements
        String exprText = TsExprBridge.toSugarExpr(rhs);
        try{
            List<ExprCompiler.Line> compiled = ExprCompiler.compile(targetVar, exprText, fnName -> knownFunctions.contains(fnName) || TsCatalog.FUNCTIONS.containsKey(fnName));
            for(ExprCompiler.Line line : compiled){
                emitLine(tsLine, line.toText());
            }
            if(ExprTextImport.canWriteInline(targetVar, exprText)){
                emitLine(tsLine, ExprTextImport.cardMarker(targetVar, exprText));
            }
        }catch(RuntimeException ex){
            diagnostics.add(TsDiagnostic.error(tsLine, rhs.column, rhs.endColumn,
                "ts.expr.compile-error", "logicsugar.ts.diag.compile_error",
                "{0}", ex.getMessage() == null ? "Invalid expression" : ex.getMessage()));
        }
    }

    private void emitDestructure(TsAst.DestructureDeclStmt dest){
        if(!(dest.init instanceof TsAst.CallExpr call)){
            diagnostics.add(TsDiagnostic.error(dest.line, dest.column, dest.endColumn,
                "ts.lower.destructure-call", "logicsugar.ts.diag.destructure_call",
                "Destructuring assignment requires a multi-return command (e.g. ucontrol.getBlock, ulocate.*, unpackcolor)"));
            return;
        }
        List<String> out = dest.targets;
        if(call.callee instanceof TsAst.MemberExpr mem && mem.object instanceof TsAst.IdentExpr ns){
            String nsName = ns.name;
            String sub = mem.member;
            if("ucontrol".equals(nsName) && "getBlock".equals(sub)){
                String x = argOp(call, 0, "0", dest.line);
                String y = argOp(call, 1, "0", dest.line);
                String t = slotOrZero(out, 0, "0");
                String b = slotOrZero(out, 1, "0");
                String f = slotOrZero(out, 2, "0");
                emitLine(dest.line, "ucontrol getBlock " + x + " " + y + " " + t + " " + b + " " + f);
                return;
            }
            if("ulocate".equals(nsName)){
                String ox = slotOrZero(out, 0, "outx");
                String oy = slotOrZero(out, 1, "outy");
                String found = slotOrZero(out, 2, "found");
                String bld = slotOrZero(out, 3, "building");
                if("ore".equals(sub)){
                    String ore = argOp(call, 0, "@copper", dest.line);
                    emitLine(dest.line, "ulocate ore core true " + ore + " " + ox + " " + oy + " " + found + " " + bld);
                    return;
                }
                if("building".equals(sub)){
                    String group = unquoteIdent(call, 0, "core");
                    String enemy = argOp(call, 1, "true", dest.line);
                    emitLine(dest.line, "ulocate building " + group + " " + enemy + " @copper " + ox + " " + oy + " " + found + " " + bld);
                    return;
                }
                if("spawn".equals(sub) || "damaged".equals(sub)){
                    emitLine(dest.line, "ulocate " + sub + " core true @copper " + ox + " " + oy + " " + found + " " + bld);
                    return;
                }
            }
        }else if(call.callee instanceof TsAst.IdentExpr id && "unpackcolor".equals(id.name)){
            String c = argOp(call, 0, "0", dest.line);
            String r = out.size() > 0 ? out.get(0) : "r";
            String g = out.size() > 1 ? out.get(1) : "g";
            String b = out.size() > 2 ? out.get(2) : "b";
            String a = out.size() > 3 ? out.get(3) : "a";
            emitLine(dest.line, "unpackcolor " + r + " " + g + " " + b + " " + a + " " + c);
            return;
        }
        diagnostics.add(TsDiagnostic.error(dest.line, dest.column, dest.endColumn,
            "ts.lower.unsupported-destructure", "logicsugar.ts.diag.unsupported_destructure",
            "Unsupported destructuring call target"));
    }

    /** Emits a command or function call. Returns true if handled as a statement/command. */
    private boolean emitCall(String targetVar, TsAst.CallExpr call, int tsLine){
        // Namespace dot call: draw.clear(...), ucontrol.move(...), control.enabled(...), lookup.item(...), etc.
        if(call.callee instanceof TsAst.MemberExpr mem && mem.object instanceof TsAst.IdentExpr ns){
            String nsName = ns.name;
            String sub = mem.member;
            if("Math".equals(nsName)){
                // Let ExprCompiler handle Math.* when assigned
                return false;
            }
            if("draw".equals(nsName)){
                emitDraw(sub, call, tsLine);
                return true;
            }
            if("control".equals(nsName)){
                emitControl(sub, call, tsLine);
                return true;
            }
            if("ucontrol".equals(nsName)){
                emitUControl(targetVar, sub, call, tsLine);
                return true;
            }
            if("lookup".equals(nsName)){
                String out = targetVar != null ? targetVar : "result";
                String id = argOp(call, 0, "0", tsLine);
                emitLine(tsLine, "lookup " + sub + " " + out + " " + id);
                return true;
            }
            if("ulocate".equals(nsName)){
                String out = targetVar != null ? targetVar : "found";
                if("ore".equals(sub)){
                    String ore = argOp(call, 0, "@copper", tsLine);
                    emitLine(tsLine, "ulocate ore core true " + ore + " outx outy " + out + " building");
                }else if("building".equals(sub)){
                    String group = unquoteIdent(call, 0, "core");
                    String enemy = argOp(call, 1, "true", tsLine);
                    emitLine(tsLine, "ulocate building " + group + " " + enemy + " @copper outx outy " + out + " building");
                }else{
                    emitLine(tsLine, "ulocate " + sub + " core true @copper outx outy " + out + " building");
                }
                return true;
            }
            if("getblock".equals(nsName)){
                String out = targetVar != null ? targetVar : "result";
                emitLine(tsLine, "getblock " + sub + " " + out + " " + argOp(call, 0, "0", tsLine) + " " + argOp(call, 1, "0", tsLine));
                return true;
            }
            if("setblock".equals(nsName)){
                emitLine(tsLine, "setblock " + sub + " " + argOp(call, 0, "@air", tsLine) + " "
                    + argOp(call, 1, "0", tsLine) + " " + argOp(call, 2, "0", tsLine) + " "
                    + argOp(call, 3, "@derelict", tsLine) + " " + argOp(call, 4, "0", tsLine));
                return true;
            }
            if("setrule".equals(nsName)){
                emitLine(tsLine, "setrule " + sub + " " + argOp(call, 0, "0", tsLine) + " "
                    + argOp(call, 1, "0", tsLine) + " " + argOp(call, 2, "0", tsLine) + " "
                    + argOp(call, 3, "0", tsLine) + " " + argOp(call, 4, "0", tsLine));
                return true;
            }
            if("message".equals(nsName)){
                emitLine(tsLine, "message " + sub + " " + argOp(call, 0, "3", tsLine) + " " + argOp(call, 1, "@wait", tsLine));
                return true;
            }
            if("cutscene".equals(nsName)){
                emitLine(tsLine, "cutscene " + sub + " " + argOp(call, 0, "0", tsLine) + " "
                    + argOp(call, 1, "0", tsLine) + " " + argOp(call, 2, "0", tsLine) + " " + argOp(call, 3, "0", tsLine));
                return true;
            }
            if("fetch".equals(nsName)){
                String out = targetVar != null ? targetVar : "result";
                emitLine(tsLine, "fetch " + sub + " " + out + " " + argOp(call, 0, "@sharded", tsLine) + " "
                    + argOp(call, 1, "0", tsLine) + " " + argOp(call, 2, "@dagger", tsLine));
                return true;
            }
            if("setmarker".equals(nsName)){
                emitLine(tsLine, "setmarker " + sub + " " + argOp(call, 0, "0", tsLine) + " "
                    + argOp(call, 1, "0", tsLine) + " " + argOp(call, 2, "0", tsLine) + " " + argOp(call, 3, "0", tsLine));
                return true;
            }
            // Data method call: obj.method(args) -> datacall <method> <dest|~> "<obj, args>"
            if(targetVar != null || !TsCatalog.isNamespace(nsName)){
                String argsStr = call.args.isEmpty() ? nsName : (nsName + ", " + formatCallArgsString(call.args));
                String res = targetVar == null ? "~" : targetVar;
                emitLine(tsLine, "datacall " + sub + " " + res + " " + TsExprBridge.quoteMlog(argsStr));
                return true;
            }
        }

        // Flat function / command call
        if(call.callee instanceof TsAst.IdentExpr id){
            String fn = id.name;
            switch(fn){
                case "arrayinit":
                    if(call.args.size() >= 2){
                        emitLine(tsLine, "arrayinit " + operand(call.args.get(0), tsLine) + " " + TsExprBridge.quoteMlog(extractStringOrRaw(call.args.get(1))));
                    }
                    return true;
                case "asynccall":
                    if(!call.args.isEmpty()){
                        String fnName = operand(call.args.get(0), tsLine);
                        if(call.args.size() == 1){
                            emitLine(tsLine, "asynccall " + fnName + " ~");
                        }else{
                            StringBuilder ab = new StringBuilder();
                            for(int i = 1; i < call.args.size(); i++){
                                if(i > 1) ab.append(", ");
                                ab.append(operand(call.args.get(i), tsLine));
                            }
                            emitLine(tsLine, "asynccall " + fnName + " " + TsExprBridge.quoteMlog(ab.toString()));
                        }
                    }
                    return true;
                case "__await":
                    if(!call.args.isEmpty()){
                        emitLine(tsLine, "await " + operand(call.args.get(0), tsLine) + " ~");
                    }
                    return true;
                case "__debug":
                case "__raw":
                    if(!call.args.isEmpty() && call.args.get(0) instanceof TsAst.StringLit sl){
                        emitLine(tsLine, sl.value);
                    }
                    return true;
                case "read": {
                    String out = targetVar != null ? targetVar : "result";
                    emitLine(tsLine, "read " + out + " " + argOp(call, 0, "cell1", tsLine) + " " + argOp(call, 1, "0", tsLine));
                    return true;
                }
                case "write":
                    emitLine(tsLine, "write " + argOp(call, 0, "0", tsLine) + " " + argOp(call, 1, "cell1", tsLine) + " " + argOp(call, 2, "0", tsLine));
                    return true;
                case "print":
                    emitLine(tsLine, "print " + argOp(call, 0, "\"\"", tsLine));
                    return true;
                case "printchar":
                    emitLine(tsLine, "printchar " + argOp(call, 0, "65", tsLine));
                    return true;
                case "format":
                    emitLine(tsLine, "format " + argOp(call, 0, "\"\"", tsLine));
                    return true;
                case "printflush":
                    emitLine(tsLine, "printflush " + argOp(call, 0, "message1", tsLine));
                    return true;
                case "drawflush":
                    emitLine(tsLine, "drawflush " + argOp(call, 0, "display1", tsLine));
                    return true;
                case "getlink": {
                    String out = targetVar != null ? targetVar : "link";
                    emitLine(tsLine, "getlink " + out + " " + argOp(call, 0, "0", tsLine));
                    return true;
                }
                case "sensor": {
                    String out = targetVar != null ? targetVar : "result";
                    String prop = argOp(call, 1, "@copper", tsLine);
                    if(!prop.startsWith("@") && TsCatalog.isSensorProperty(prop)) prop = "@" + prop;
                    emitLine(tsLine, "sensor " + out + " " + argOp(call, 0, "block1", tsLine) + " " + prop);
                    return true;
                }
                case "radar": {
                    String out = targetVar != null ? targetVar : "result";
                    // Exact Mindustry order: radar target1 target2 target3 sort radar sortOrder output
                    String from = argOp(call, 0, "turret1", tsLine);
                    String t1 = unquoteIdent(call, 1, "enemy");
                    String t2 = unquoteIdent(call, 2, "any");
                    String t3 = unquoteIdent(call, 3, "any");
                    String sort = unquoteIdent(call, 4, "distance");
                    String order = argOp(call, 5, "1", tsLine);
                    emitLine(tsLine, "radar " + t1 + " " + t2 + " " + t3 + " " + sort + " " + from + " " + order + " " + out);
                    return true;
                }
                case "uradar": {
                    String out = targetVar != null ? targetVar : "result";
                    String t1 = unquoteIdent(call, 0, "enemy");
                    String t2 = unquoteIdent(call, 1, "any");
                    String t3 = unquoteIdent(call, 2, "any");
                    String sort = unquoteIdent(call, 3, "distance");
                    String order = argOp(call, 4, "1", tsLine);
                    emitLine(tsLine, "uradar " + t1 + " " + t2 + " " + t3 + " " + sort + " 0 " + order + " " + out);
                    return true;
                }
                case "packcolor": {
                    String out = targetVar != null ? targetVar : "result";
                    emitLine(tsLine, "packcolor " + out + " " + argOp(call, 0, "1", tsLine) + " "
                        + argOp(call, 1, "1", tsLine) + " " + argOp(call, 2, "1", tsLine) + " " + argOp(call, 3, "1", tsLine));
                    return true;
                }
                case "wait":
                    emitLine(tsLine, "wait " + argOp(call, 0, "0.5", tsLine));
                    return true;
                case "stop":
                    emitLine(tsLine, "stop");
                    return true;
                case "end":
                    emitLine(tsLine, "end");
                    return true;
                case "noop":
                    emitLine(tsLine, "noop");
                    return true;
                case "ubind":
                    emitLine(tsLine, "ubind " + argOp(call, 0, "@poly", tsLine));
                    return true;
                case "unitbind": {
                    String out = targetVar != null ? targetVar : "u";
                    emitLine(tsLine, "unitbind " + argOp(call, 0, "@poly", tsLine) + " " + out);
                    return true;
                }
                case "unitnext": {
                    String out = targetVar != null ? targetVar : "u";
                    emitLine(tsLine, "unitnext " + argOp(call, 0, "@poly", tsLine) + " " + out);
                    return true;
                }
                case "unitfree":
                    emitLine(tsLine, "unitfree " + argOp(call, 0, "u", tsLine));
                    return true;
                case "printfmt": {
                    String tmpl = argOp(call, 0, "\"\"", tsLine);
                    emitLine(tsLine, "printfmt " + tmpl);
                    return true;
                }
                // Privileged world commands
                case "spawn": {
                    String out = targetVar != null ? targetVar : "unit";
                    emitLine(tsLine, "spawn " + argOp(call, 0, "@dagger", tsLine) + " "
                        + argOp(call, 1, "10", tsLine) + " " + argOp(call, 2, "10", tsLine) + " "
                        + argOp(call, 3, "90", tsLine) + " " + argOp(call, 4, "@sharded", tsLine) + " " + out);
                    return true;
                }
                case "status":
                    emitLine(tsLine, "status " + argOp(call, 0, "false", tsLine) + " "
                        + unquoteIdent(call, 1, "wet") + " " + argOp(call, 2, "@unit", tsLine) + " " + argOp(call, 3, "10", tsLine));
                    return true;
                case "weathersense": {
                    String out = targetVar != null ? targetVar : "result";
                    emitLine(tsLine, "weathersense " + out + " " + argOp(call, 0, "@rain", tsLine));
                    return true;
                }
                case "weatherset":
                    emitLine(tsLine, "weatherset " + argOp(call, 0, "@rain", tsLine) + " " + argOp(call, 1, "true", tsLine));
                    return true;
                case "spawnwave":
                    emitLine(tsLine, "spawnwave " + argOp(call, 0, "10", tsLine) + " " + argOp(call, 1, "10", tsLine) + " " + argOp(call, 2, "false", tsLine));
                    return true;
                case "effect":
                    emitLine(tsLine, "effect " + unquoteIdent(call, 0, "warn") + " " + argOp(call, 1, "0", tsLine) + " "
                        + argOp(call, 2, "0", tsLine) + " " + argOp(call, 3, "2", tsLine) + " "
                        + argOp(call, 4, "%ffaaff", tsLine) + " " + argOp(call, 5, "0", tsLine));
                    return true;
                case "explosion":
                    emitLine(tsLine, "explosion " + argOp(call, 0, "@crux", tsLine) + " " + argOp(call, 1, "0", tsLine) + " "
                        + argOp(call, 2, "0", tsLine) + " " + argOp(call, 3, "5", tsLine) + " " + argOp(call, 4, "50", tsLine) + " "
                        + argOp(call, 5, "true", tsLine) + " " + argOp(call, 6, "true", tsLine) + " "
                        + argOp(call, 7, "false", tsLine) + " " + argOp(call, 8, "true", tsLine));
                    return true;
                case "setrate":
                    emitLine(tsLine, "setrate " + argOp(call, 0, "10", tsLine));
                    return true;
                case "sync":
                    emitLine(tsLine, "sync " + argOp(call, 0, "var", tsLine));
                    return true;
                case "getflag": {
                    String out = targetVar != null ? targetVar : "result";
                    emitLine(tsLine, "getflag " + out + " " + argOp(call, 0, "\"flag\"", tsLine));
                    return true;
                }
                case "setflag":
                    emitLine(tsLine, "setflag " + argOp(call, 0, "\"flag\"", tsLine) + " " + argOp(call, 1, "true", tsLine));
                    return true;
                case "setprop":
                    emitLine(tsLine, "setprop " + argOp(call, 0, "@copper", tsLine) + " "
                        + argOp(call, 1, "block1", tsLine) + " " + argOp(call, 2, "0", tsLine));
                    return true;
                case "playsound":
                    emitLine(tsLine, "playsound " + argOp(call, 0, "false", tsLine) + " " + argOp(call, 1, "@sfx-pew", tsLine) + " "
                        + argOp(call, 2, "1", tsLine) + " " + argOp(call, 3, "1", tsLine) + " "
                        + argOp(call, 4, "0", tsLine) + " " + argOp(call, 5, "0", tsLine) + " " + argOp(call, 6, "true", tsLine));
                    return true;
                case "makemarker":
                    emitLine(tsLine, "makemarker " + unquoteIdent(call, 0, "shape") + " " + argOp(call, 1, "0", tsLine) + " "
                        + argOp(call, 2, "0", tsLine) + " " + argOp(call, 3, "0", tsLine) + " " + argOp(call, 4, "true", tsLine));
                    return true;
                case "localeprint":
                    emitLine(tsLine, "localeprint " + argOp(call, 0, "\"name\"", tsLine));
                    return true;
                default: {
                    // User function call or library function call -> funccall <name> "<args>" <result|~>
                    String argsStr = formatCallArgsString(call.args);
                    String res = targetVar == null ? "~" : targetVar;
                    emitLine(tsLine, "funccall " + fn + " " + TsExprBridge.quoteMlog(argsStr) + " " + res);
                    return true;
                }
            }
        }
        return false;
    }

    private void emitDraw(String sub, TsAst.CallExpr call, int tsLine){
        // Mindustry draw format: draw <op> p1 p2 p3 p4 p5 p6
        String p1 = argOp(call, 0, "0", tsLine);
        String p2 = argOp(call, 1, "0", tsLine);
        String p3 = argOp(call, 2, "0", tsLine);
        String p4 = argOp(call, 3, "0", tsLine);
        String p5 = argOp(call, 4, "0", tsLine);
        String p6 = argOp(call, 5, "0", tsLine);
        if("print".equals(sub)){
            p3 = unquoteIdent(call, 2, "center");
        }
        emitLine(tsLine, "draw " + sub + " " + p1 + " " + p2 + " " + p3 + " " + p4 + " " + p5 + " " + p6);
    }

    private void emitControl(String sub, TsAst.CallExpr call, int tsLine){
        String bld = argOp(call, 0, "block1", tsLine);
        String p1 = argOp(call, 1, "0", tsLine);
        String p2 = argOp(call, 2, "0", tsLine);
        String p3 = argOp(call, 3, "0", tsLine);
        String p4 = argOp(call, 4, "0", tsLine);
        emitLine(tsLine, "control " + sub + " " + bld + " " + p1 + " " + p2 + " " + p3 + " " + p4);
    }

    private void emitUControl(String targetVar, String sub, TsAst.CallExpr call, int tsLine){
        if("within".equals(sub)){
            String x = argOp(call, 0, "0", tsLine);
            String y = argOp(call, 1, "0", tsLine);
            String rad = argOp(call, 2, "0", tsLine);
            String res = targetVar != null ? targetVar : argOp(call, 3, "result", tsLine);
            emitLine(tsLine, "ucontrol within " + x + " " + y + " " + rad + " " + res + " 0");
            return;
        }
        String p1 = argOp(call, 0, "0", tsLine);
        String p2 = argOp(call, 1, "0", tsLine);
        String p3 = argOp(call, 2, "0", tsLine);
        String p4 = argOp(call, 3, "0", tsLine);
        String p5 = argOp(call, 4, "0", tsLine);
        emitLine(tsLine, "ucontrol " + sub + " " + p1 + " " + p2 + " " + p3 + " " + p4 + " " + p5);
    }

    private String argOp(TsAst.CallExpr call, int index, String def, int tsLine){
        if(index >= call.args.size()) return def;
        return operand(call.args.get(index), tsLine);
    }

    private String unquoteIdent(TsAst.CallExpr call, int index, String def){
        if(index >= call.args.size()) return def;
        TsAst.Expr e = call.args.get(index);
        if(e instanceof TsAst.StringLit sl) return sl.value;
        if(e instanceof TsAst.IdentExpr id) return id.name;
        String op = TsExprBridge.toMlogOperand(e);
        return op != null ? op : def;
    }

    private String formatCallArgsString(List<TsAst.Expr> args){
        StringBuilder sb = new StringBuilder();
        for(int i = 0; i < args.size(); i++){
            if(i > 0) sb.append(", ");
            sb.append(TsExprBridge.toSugarExpr(args.get(i)));
        }
        return sb.toString();
    }

    private String compoundOpName(int opKind){
        switch(opKind){
            case TsTokenBuffer.PLUS_ASSIGN: return "add";
            case TsTokenBuffer.MINUS_ASSIGN: return "sub";
            case TsTokenBuffer.STAR_ASSIGN: return "mul";
            case TsTokenBuffer.SLASH_ASSIGN: return "div";
            case TsTokenBuffer.PERCENT_ASSIGN: return "mod";
            default: return "add";
        }
    }

    private String binaryLogicOp(int opKind){
        switch(opKind){
            case TsTokenBuffer.PLUS: return "add";
            case TsTokenBuffer.MINUS: return "sub";
            case TsTokenBuffer.STAR: return "mul";
            case TsTokenBuffer.SLASH: return "div";
            case TsTokenBuffer.PERCENT: return "mod";
            case TsTokenBuffer.POW: return "pow";
            case TsTokenBuffer.EQ: return "equal";
            case TsTokenBuffer.NEQ: return "notEqual";
            case TsTokenBuffer.STRICT_EQ: return "strictEqual";
            case TsTokenBuffer.LT: return "lessThan";
            case TsTokenBuffer.LTE: return "lessThanEq";
            case TsTokenBuffer.GT: return "greaterThan";
            case TsTokenBuffer.GTE: return "greaterThanEq";
            case TsTokenBuffer.SHL: return "shl";
            case TsTokenBuffer.SHR: return "shr";
            case TsTokenBuffer.USHR: return "ushr";
            case TsTokenBuffer.AMP: return "and";
            case TsTokenBuffer.PIPE: return "or";
            case TsTokenBuffer.CARET: return "xor";
            case TsTokenBuffer.AND_AND: return "land";
            default: return null;
        }
    }
    private static boolean isNumericLiteral(String s){
        if(s == null || s.isEmpty()) return false;
        int start = (s.charAt(0) == '-' || s.charAt(0) == '+') ? 1 : 0;
        if(start >= s.length()) return false;
        boolean dot = false;
        for(int i = start; i < s.length(); i++){
            char c = s.charAt(i);
            if(c == '.'){ if(dot) return false; dot = true; }
            else if(c < '0' || c > '9') return false;
        }
        return true;
    }

    private static String slotOrZero(List<String> out, int idx, String def){
        if(idx >= out.size()) return def;
        String v = out.get(idx);
        return (v == null || v.isEmpty() || "_".equals(v)) ? "0" : v;
    }


    private static boolean isCompileConstInit(TsAst.Expr e){
        if(e instanceof TsAst.NumberLit || e instanceof TsAst.StringLit || e instanceof TsAst.BoolLit || e instanceof TsAst.AtIdentExpr) return true;
        if(e instanceof TsAst.UnaryExpr u && u.opKind == TsTokenBuffer.MINUS && u.operand instanceof TsAst.NumberLit) return true;
        return false;
    }

    private static String joinParams(List<TsAst.Param> params){
        StringBuilder sb = new StringBuilder();
        for(int i = 0; i < params.size(); i++){
            if(i > 0) sb.append(',');
            sb.append(params.get(i).name);
        }
        return sb.toString();
    }

    private boolean emitSpecialAssignCall(String target, String name, List<TsAst.Expr> args, int tsLine){
        switch(name){
            case "array":
            case "stack":
            case "queue":
            case "deque":
            case "bitset":
            case "map":
            case "uset":
            case "list":
            case "heap":
            case "chain":
                if(args.size() >= 3){
                    emitLine(tsLine, name + " " + target + " " + operand(args.get(0), tsLine) + " "
                        + operand(args.get(1), tsLine) + " " + operand(args.get(2), tsLine));
                    return true;
                }
                return false;
            case "matrix":
                if(args.size() >= 4){
                    emitLine(tsLine, "matrix " + target + " " + operand(args.get(0), tsLine) + " "
                        + operand(args.get(1), tsLine) + " " + operand(args.get(2), tsLine) + " " + operand(args.get(3), tsLine));
                    return true;
                }
                return false;
            case "span":
            case "record":
                if(!args.isEmpty()){
                    emitLine(tsLine, name + " " + target + " " + TsExprBridge.quoteMlog(extractStringOrRaw(args.get(0))));
                    return true;
                }
                return false;
            case "workers":
                if(!args.isEmpty()){
                    String expr = TsExprBridge.quoteMlog(extractStringOrRaw(args.get(0)));
                    String comm = args.size() >= 2 ? operand(args.get(1), tsLine) : "~";
                    emitLine(tsLine, "workers " + target + " " + expr + " " + comm);
                    return true;
                }
                return false;
            case "shared":
                if(args.isEmpty()){
                    emitLine(tsLine, "shared " + target + " ~ ~");
                    return true;
                }else if(args.size() >= 2){
                    emitLine(tsLine, "shared " + target + " " + operand(args.get(0), tsLine) + " " + operand(args.get(1), tsLine));
                    return true;
                }
                return false;
            case "__await":
                if(!args.isEmpty()){
                    emitLine(tsLine, "await " + operand(args.get(0), tsLine) + " " + target);
                    return true;
                }
                return false;
            default:
                return false;
        }
    }


    private String extractStringOrRaw(TsAst.Expr e){
        if(e instanceof TsAst.StringLit sl) return sl.value;
        String op = TsExprBridge.toMlogOperand(e);
        return op == null ? "" : op;
    }
}

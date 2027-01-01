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
        public final java.util.Map<Integer, String> labelNamesByIndex;

        public Result(String sugarCode, TsSourceMap sourceMap, List<TsDiagnostic> diagnostics){
            this(sugarCode, sourceMap, diagnostics, java.util.Collections.<Integer, String>emptyMap());
        }

        public Result(String sugarCode, TsSourceMap sourceMap, List<TsDiagnostic> diagnostics,
                      java.util.Map<Integer, String> labelNamesByIndex){
            this.sugarCode = sugarCode;
            this.sourceMap = sourceMap;
            this.diagnostics = diagnostics;
            this.labelNamesByIndex = labelNamesByIndex == null
                ? java.util.Collections.<Integer, String>emptyMap()
                : java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(labelNamesByIndex));
        }
    }

    private final List<String> lines = new ArrayList<>();
    private final TsSourceMap sourceMap = new TsSourceMap();
    private final List<TsDiagnostic> diagnostics;
    private final java.util.Set<String> knownFunctions = new java.util.HashSet<>();
    private final java.util.Set<String> declaredUnitPools = new java.util.HashSet<>();
    private final java.util.Map<String, Integer> labelTargets = new java.util.LinkedHashMap<>();
    private final java.util.List<int[]> pendingLabelPatches = new java.util.ArrayList<>();
    private final java.util.List<String> pendingLabelNames = new java.util.ArrayList<>();
    private String currentFuncScope = "";
    private int sugarStmtCount = 0;
    private int tempSeq = 0;
    /** Re-entrancy guard: hoisting a node must never hoist the exact same AST node again. */
    private final java.util.IdentityHashMap<TsAst.Expr, Boolean> hoistingExprs = new java.util.IdentityHashMap<>();

    private TsToSugar(List<TsDiagnostic> diagnostics){
        this.diagnostics = diagnostics;
    }

    private TsScopeIndex scopeIndex;

    public static Result lower(TsAst.Program program, List<TsDiagnostic> diagnostics){
        List<TsDiagnostic> diags = diagnostics == null ? new ArrayList<>() : diagnostics;
        TsToSugar emitter = new TsToSugar(diags);
        emitter.scopeIndex = TsScopeIndex.build(program);
        if(program != null){
            for(TsAst.Stmt st : program.statements){
                if(st instanceof TsAst.FuncDeclStmt fn && fn.name != null && !fn.name.isEmpty()){
                    emitter.knownFunctions.add(fn.name);
                }
                emitter.prescanUnitPools(st);
            }
            for(TsAst.Stmt st : program.statements){
                emitter.emitStmt(st);
            }
            emitter.patchPendingLabels();
        }
        StringBuilder sb = new StringBuilder();
        for(int i = 0; i < emitter.lines.size(); i++){
            if(i > 0) sb.append('\n');
            sb.append(emitter.lines.get(i));
        }
        java.util.Map<Integer, String> byIdx = new java.util.LinkedHashMap<>();
        for(java.util.Map.Entry<String, Integer> e : emitter.labelTargets.entrySet()){
            String k = e.getKey();
            int sep = k.indexOf("::");
            String name = sep >= 0 ? k.substring(sep + 2) : k;
            int idx = e.getValue();
            if(!name.isEmpty() && !isAutoLabelName(name) && !byIdx.containsKey(idx)){
                byIdx.put(idx, name);
                if(sb.length() > 0) sb.append('\n');
                sb.append("# @ls-label ").append(idx).append(' ').append(name);
            }
        }
        return new Result(sb.toString(), emitter.sourceMap, diags, byIdx);
    }

    private static boolean isValidSugarConstName(String name){
        if(name == null || name.isEmpty()) return false;
        char c0 = name.charAt(0);
        if(!((c0 >= 'A' && c0 <= 'Z') || (c0 >= 'a' && c0 <= 'z') || c0 == '_')) return false;
        for(int i = 1; i < name.length(); i++){
            char c = name.charAt(i);
            if(!((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_')) return false;
        }
        return true;
    }

    private static boolean isAutoLabelName(String name){
        if(name == null || name.length() < 2 || name.charAt(0) != 'L') return false;
        for(int i = 1; i < name.length(); i++){
            char c = name.charAt(i);
            if(c < '0' || c > '9') return false;
        }
        return true;
    }

    private final List<Integer> lineStmtIndices = new ArrayList<>();

    private int emitLine(int tsLine, String mlog){
        int idx = lines.size();
        lines.add(mlog);
        int stmtIdx = sugarStmtCount;
        if(mlog != null && !mlog.startsWith("#")){
            sugarStmtCount++;
        }
        lineStmtIndices.add(stmtIdx);
        sourceMap.add(tsLine, stmtIdx, stmtIdx + 1);
        return idx;
    }

    private void patchDest(int lineIndex, int endLineIndex){
        int stmtTarget = (endLineIndex >= 0 && endLineIndex < lineStmtIndices.size())
            ? lineStmtIndices.get(endLineIndex)
            : endLineIndex;
        String line = lines.get(lineIndex);
        lines.set(lineIndex, line.replace("__DEST__", String.valueOf(stmtTarget)));
    }

    private void patchPendingLabels(){
        int eofEndIdx = -1;
        for(int i = 0; i < pendingLabelPatches.size(); i++){
            int lineIdx = pendingLabelPatches.get(i)[0];
            String scopedKey = pendingLabelNames.get(i);
            Integer resolved = labelTargets.get(scopedKey);
            int targetIdx = resolved != null ? resolved : 0;
            if(targetIdx >= sugarStmtCount){
                if(eofEndIdx < 0){
                    eofEndIdx = sugarStmtCount;
                    emitLine(0, "end");
                }
                targetIdx = eofEndIdx;
            }
            String line = lines.get(lineIdx);
            lines.set(lineIdx, line.replace("__LBL_" + scopedKey + "__", String.valueOf(targetIdx)));
        }
    }

    private void emitJumpTo(String targetLabel, int targetIndex, TsAst.Expr condition, int tsLine){
        String scopedKey = (targetLabel != null && !targetLabel.isEmpty())
            ? (currentFuncScope + "::" + targetLabel)
            : null;
        String destToken = scopedKey != null
            ? ("__LBL_" + scopedKey + "__")
            : String.valueOf(Math.max(0, targetIndex));

        int emittedIdx;
        if(condition == null){
            emittedIdx = emitLine(tsLine, "jump " + destToken + " always x false");
        }else{
            // Direct mlog `jump` accepts hyphenated variable names natively; only complex sub-expressions
            // lowered through operand() -> ExprCompiler will hoist temps when actually needed.
            TsAst.Expr cond = condition;
            if(cond instanceof TsAst.BinaryExpr b){
                String cop = TsExprBridge.toConditionOp(b.opKind);
                if(cop != null){
                    String lhs = operand(b.left, tsLine);
                    String rhs = operand(b.right, tsLine);
                    emittedIdx = emitLine(tsLine, "jump " + destToken + " " + cop + " " + lhs + " " + rhs);
                }else{
                    String v = operand(cond, tsLine);
                    emittedIdx = emitLine(tsLine, "jump " + destToken + " notEqual " + v + " 0");
                }
            }else if(cond instanceof TsAst.UnaryExpr ue && ue.opKind == TsTokenBuffer.BANG){
                String v = operand(ue.operand, tsLine);
                emittedIdx = emitLine(tsLine, "jump " + destToken + " equal " + v + " 0");
            }else{
                String v = operand(cond, tsLine);
                emittedIdx = emitLine(tsLine, "jump " + destToken + " notEqual " + v + " 0");
            }
        }

        if(scopedKey != null){
            pendingLabelPatches.add(new int[]{emittedIdx});
            pendingLabelNames.add(scopedKey);
        }
    }

    private String nextTemp(){
        return "_t" + (tempSeq++);
    }

    /** Ensures expr is a simple mlog operand; if complex, hoists it into a temp assignment. */
    private String operand(TsAst.Expr expr, int tsLine){
        // @__ compile-time constants are not valid raw mlog operands in set/op/jump/command
        // positions: evaluate them through ExprCompiler first, keeping the source expression on
        // an Expr card so Code View can still show it.
        if(mentionsCompileConstant(expr)){
            int lineStart = lines.size();
            int diagStart = diagnostics.size();
            int tempStart = tempSeq;
            String tmp = nextTemp();
            emitCompiledExpressionAssign(tmp, expr, tsLine);
            if(lines.size() == lineStart || diagnostics.size() > diagStart){
                if(lines.size() == lineStart) tempSeq = tempStart;
                return "0";
            }
            return tmp;
        }
        String simple = TsExprBridge.toMlogOperand(expr);
        if(simple != null) return simple;
        int lineStart = lines.size();
        int diagStart = diagnostics.size();
        int tempStart = tempSeq;
        String tmp = nextTemp();
        emitAssignToVar(tmp, expr, tsLine);
        if(lines.size() == lineStart || diagnostics.size() > diagStart){
            if(lines.size() == lineStart) tempSeq = tempStart;
            return "0";
        }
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
            String ret = (fn.returnType != null && ("void".equals(fn.returnType.name) || "None".equals(fn.returnType.name))) ? "void" : "value";
            int headerIdx = emitLine(of.line, "offloaddef " + fn.name + " " + params + " " + ret + " " + of.worker + " __DEST__");
            emitStmt(fn.body);
            int endIdx = emitLine(of.line, "blockend");
            patchDest(headerIdx, endIdx);
            return;
        }
        if(st instanceof TsAst.VarDeclStmt decl){
            // `const K = @__TILESIZE__` cannot write the @__ token into a `const` line (const only
            // accepts a literal); lower it as a normal expression assignment whose Expr card keeps
            // the source expression, and let the compiler fold the constant.
            if(decl.isConst && decl.init != null && isCompileConstInit(decl.init)
                && !mentionsCompileConstant(decl.init) && isValidSugarConstName(decl.name)){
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
            String prevScope = currentFuncScope;
            currentFuncScope = fn.name == null ? "" : fn.name;
            if(fn.body != null){
                for(TsAst.Stmt inner : fn.body.statements){
                    emitStmt(inner);
                }
            }
            currentFuncScope = prevScope;
            int endIdx = emitLine(fn.line, "blockend");
            patchDest(headIdx, endIdx);
            return;
        }

        if(st instanceof TsAst.IfStmt ifs){
            // Single-instruction fast path: `if (cond) goto lbl;` (no else/elif) lowers to 1 vanilla `jump`!
            if(ifs.elseIfs.isEmpty() && ifs.elseBranch == null
                && ifs.thenBranch != null && ifs.thenBranch.statements.size() == 1
                && ifs.thenBranch.statements.get(0) instanceof TsAst.GotoStmt gt && gt.condition == null){
                emitJumpTo(gt.targetLabel, gt.targetIndex, ifs.condition, ifs.line);
                return;
            }
            boolean anyElifHoist = false;
            for(TsAst.ElseIfBranch eb : ifs.elseIfs){
                if(!isDirectComparison(eb.condition) && needsExprHoisting(eb.condition)){
                    anyElifHoist = true;
                    break;
                }
            }
            int headIdx = emitLine(ifs.line, "ifbegin " + formatIfCondition(ifs.condition) + " __DEST__");
            if(ifs.thenBranch != null){
                for(TsAst.Stmt inner : ifs.thenBranch.statements){
                    emitStmt(inner);
                }
            }
            if(!anyElifHoist){
                for(TsAst.ElseIfBranch eb : ifs.elseIfs){
                    emitLine(eb.line, "elif " + formatCondition(eb.condition));
                    if(eb.body != null){
                        for(TsAst.Stmt inner : eb.body.statements){
                            emitStmt(inner);
                        }
                    }
                }
                if(ifs.elseBranch != null && !ifs.elseBranch.statements.isEmpty()){
                    emitLine(ifs.elseBranch.line, "else");
                    for(TsAst.Stmt inner : ifs.elseBranch.statements){
                        emitStmt(inner);
                    }
                }
            }else{
                // Preserve short-circuit evaluation for elif conditions that require hoisting
                List<Integer> nestedHeads = new ArrayList<>();
                for(TsAst.ElseIfBranch eb : ifs.elseIfs){
                    emitLine(eb.line, "else");
                    int nh = emitLine(eb.line, "ifbegin " + formatIfCondition(eb.condition) + " __DEST__");
                    nestedHeads.add(nh);
                    if(eb.body != null){
                        for(TsAst.Stmt inner : eb.body.statements){
                            emitStmt(inner);
                        }
                    }
                }
                if(ifs.elseBranch != null && !ifs.elseBranch.statements.isEmpty()){
                    emitLine(ifs.elseBranch.line, "else");
                    for(TsAst.Stmt inner : ifs.elseBranch.statements){
                        emitStmt(inner);
                    }
                }
                for(int ni = nestedHeads.size() - 1; ni >= 0; ni--){
                    int nEnd = emitLine(ifs.line, "blockend");
                    patchDest(nestedHeads.get(ni), nEnd);
                }
            }
            int endIdx = emitLine(ifs.line, "blockend");
            patchDest(headIdx, endIdx);
            return;
        }

        if(st instanceof TsAst.WhileStmt ws){
            if(!isDirectComparison(ws.condition) && needsExprHoisting(ws.condition)){
                int headIdx = emitLine(ws.line, "whilebegin x always false __DEST__");
                String condTmp = nextTemp();
                emitAssignToVar(condTmp, ws.condition, ws.line);
                int breakIf = emitLine(ws.line, "ifbegin " + condTmp + " equal 0 __DEST__");
                emitLine(ws.line, "break");
                int breakEnd = emitLine(ws.line, "blockend");
                patchDest(breakIf, breakEnd);
                if(ws.body != null){
                    for(TsAst.Stmt inner : ws.body.statements){
                        emitStmt(inner);
                    }
                }
                int endIdx = emitLine(ws.line, "blockend");
                patchDest(headIdx, endIdx);
                return;
            }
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
            String mSuffix = (ufs.mode != null && !"normal".equals(ufs.mode)) ? (" " + ufs.mode) : "";
            int headIdx = emitLine(ufs.line, "unitfor " + cnt + " " + type + " " + ufs.varName + " __DEST__" + mSuffix);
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
                // The Return card stores a full expression; keep it verbatim whenever ExprCompiler
                // can parse it, and only hoist what the expression language cannot express (e.g.
                // Java-source methods such as u.within(...) / items.get(...)).
                String directExpr = compilesAsExpr(ret.value) ? TsExprBridge.toSugarExpr(ret.value) : null;
                if(directExpr == null){
                    TsAst.Expr hoisted = hoistForExprCompiler(ret.value, ret.line);
                    directExpr = TsExprBridge.toSugarExpr(hoisted);
                }
                emitLine(ret.line, "return " + TsExprBridge.quoteMlog(directExpr));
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

        if(st instanceof TsAst.LabelStmt lbl){
            if(lbl.name != null && !lbl.name.isEmpty()){
                String skey = currentFuncScope + "::" + lbl.name;
                if(!labelTargets.containsKey(skey)){
                    labelTargets.put(skey, sugarStmtCount);
                }
            }
            return;
        }

        if(st instanceof TsAst.GotoStmt gt){
            emitJumpTo(gt.targetLabel, gt.targetIndex, gt.condition, gt.line);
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

        if(varName == null && fs.init == null && fs.update != null){
            if(fs.update instanceof TsAst.UnaryExpr ue && ue.operand instanceof TsAst.IdentExpr id){
                varName = id.name;
            }else if(fs.update instanceof TsAst.AssignExpr ae && ae.target instanceof TsAst.IdentExpr id){
                varName = id.name;
            }
        }
        if(varName == null && fs.init == null && fs.update == null
            && fs.condition instanceof TsAst.BinaryExpr cb && cb.left instanceof TsAst.IdentExpr id){
            varName = id.name;
        }
        if(varName != null){
            if(fs.update == null){
                stepVal = "~";
                matchedCanonical = true;
            }else if(fs.update instanceof TsAst.UnaryExpr ue && ue.operand instanceof TsAst.IdentExpr id && varName.equals(id.name)){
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

        if(matchedCanonical && fs.condition != null && (isDirectComparison(fs.condition) || !needsExprHoisting(fs.condition))){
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
        if(fs.condition != null && !isDirectComparison(fs.condition) && needsExprHoisting(fs.condition)){
            boolean needsFirstFlag = fs.update != null && containsContinue(fs.body);
            String firstFlag = needsFirstFlag ? nextTemp() : null;
            if(firstFlag != null) emitLine(fs.line, "set " + firstFlag + " 1");
            int headIdx = emitLine(fs.line, "whilebegin x always false __DEST__");
            if(firstFlag != null){
                int updIf = emitLine(fs.line, "ifbegin " + firstFlag + " equal 0 __DEST__");
                emitExprStmt(fs.update, fs.update.line);
                int updEnd = emitLine(fs.line, "blockend");
                patchDest(updIf, updEnd);
                emitLine(fs.line, "set " + firstFlag + " 0");
            }
            String condTmp = nextTemp();
            emitAssignToVar(condTmp, fs.condition, fs.line);
            int breakIf = emitLine(fs.line, "ifbegin " + condTmp + " equal 0 __DEST__");
            emitLine(fs.line, "break");
            int breakEnd = emitLine(fs.line, "blockend");
            patchDest(breakIf, breakEnd);
            if(fs.body != null){
                for(TsAst.Stmt inner : fs.body.statements){
                    emitStmt(inner);
                }
            }
            if(!needsFirstFlag && fs.update != null){
                emitExprStmt(fs.update, fs.update.line);
            }
            int endIdx = emitLine(fs.line, "blockend");
            patchDest(headIdx, endIdx);
            return;
        }
        String cond = fs.condition == null ? "x always false" : formatCondition(fs.condition);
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
        if(mentionsCompileConstant(cond)){
            return "expr " + TsExprBridge.quoteMlog(TsExprBridge.toSugarExpr(cond));
        }
        if(cond instanceof TsAst.BinaryExpr b && b.left instanceof TsAst.IdentExpr id && varName.equals(id.name)){
            String cop = TsExprBridge.toConditionOp(b.opKind);
            String rhs = TsExprBridge.toMlogOperand(b.right);
            if(cop != null && rhs != null){
                return cop + " " + rhs;
            }
        }
        return "expr " + TsExprBridge.quoteMlog(TsExprBridge.toSugarExpr(cond));
    }

    private String formatIfCondition(TsAst.Expr cond){
        if(cond == null || cond instanceof TsAst.MissingExpr){
            return "true notEqual false";
        }
        // Compile-time @__ constants are only legal in expression fields/expr conditions.
        if(mentionsCompileConstant(cond)){
            return "expr " + TsExprBridge.quoteMlog(TsExprBridge.toSugarExpr(cond));
        }
        // Keep the If card in expression mode whenever the condition is a valid Sugar expression
        // (sensor/member/call comparisons, calls, methods): hoisting into a `_t0` temp + vanilla
        // op comparison loses the source expression and makes Code View show a temporary variable.
        if(cond instanceof TsAst.UnaryExpr ue && ue.opKind == TsTokenBuffer.BANG
            && (ue.operand instanceof TsAst.CallExpr || ue.operand instanceof TsAst.MemberExpr)){
            if(compilesAsExpr(cond)){
                return "expr " + TsExprBridge.quoteMlog(TsExprBridge.toSugarExpr(cond));
            }
            String v = operand(ue.operand, cond.line);
            return v + " equal 0";
        }
        if(cond instanceof TsAst.CallExpr || cond instanceof TsAst.MemberExpr){
            if(compilesAsExpr(cond)){
                return "expr " + TsExprBridge.quoteMlog(TsExprBridge.toSugarExpr(cond));
            }
            String v = operand(cond, cond.line);
            return v + " notEqual 0";
        }
        if(cond instanceof TsAst.BinaryExpr b){
            String cop = TsExprBridge.toConditionOp(b.opKind);
            if(cop != null){
                String sl = TsExprBridge.toMlogOperand(b.left);
                String sr = TsExprBridge.toMlogOperand(b.right);
                if(sl != null && sr != null){
                    return sl + " " + cop + " " + sr;
                }
                if((b.left instanceof TsAst.CallExpr || b.left instanceof TsAst.MemberExpr)
                    || (b.right instanceof TsAst.CallExpr || b.right instanceof TsAst.MemberExpr)){
                    if(compilesAsExpr(cond)){
                        return "expr " + TsExprBridge.quoteMlog(TsExprBridge.toSugarExpr(cond));
                    }
                    String l = operand(b.left, cond.line);
                    String r = operand(b.right, cond.line);
                    return l + " " + cop + " " + r;
                }
            }
        }
        if(isDirectComparison(cond)){
            return formatCondition(cond);
        }
        return formatCondition(hoistForExprCompiler(cond, cond.line));
    }

    private java.util.Set<String> exprFunctionNames;

    /**
     * True when TsExprBridge's Sugar rendering of this AST compiles with ExprCompiler as-is AND
     * only calls functions the Sugar compiler will accept in an expression (local funcdefs,
     * expression intrinsics/data builtins). Flat commands such as read()/getlink()/sensor() are
     * {@code TsCatalog.FUNCTIONS} commands, not expression functions: treating them as expr mode
     * would emit {@code ifbegin expr "read(...)"} which SugarCompiler rejects as undefined.
     */
    private boolean compilesAsExpr(TsAst.Expr expr){
        if(expr == null) return false;
        try{
            ExprCompiler.compile("_", TsExprBridge.toSugarExpr(expr), this::isExprFunctionName);
            return true;
        }catch(RuntimeException ex){
            return false;
        }
    }

    private boolean isExprFunctionName(String name){
        if(knownFunctions.contains(name)) return true;
        if(exprFunctionNames == null){
            java.util.Set<String> names = new java.util.HashSet<>();
            names.addAll(logicsugar.assist.expr.ExprIntrinsics.intrinsicNames());
            names.addAll(logicsugar.assist.data.DataModules.builtinFunctionNames());
            names.addAll(logicsugar.assist.expr.SpanAccess.builtinFunctionNames());
            names.add(logicsugar.assist.expr.ContainerIntrinsics.BUILTIN_SAFE_READ);
            exprFunctionNames = names;
        }
        return exprFunctionNames.contains(name);
    }

    private static boolean containsContinue(TsAst.Stmt st){
        if(st == null) return false;
        if(st instanceof TsAst.ContinueStmt) return true;
        if(st instanceof TsAst.BlockStmt b){
            for(TsAst.Stmt inner : b.statements) if(containsContinue(inner)) return true;
            return false;
        }
        if(st instanceof TsAst.IfStmt ifs){
            if(containsContinue(ifs.thenBranch)) return true;
            for(TsAst.ElseIfBranch eb : ifs.elseIfs) if(containsContinue(eb.body)) return true;
            return containsContinue(ifs.elseBranch);
        }
        return false;
    }

    private static String invertConditionOp(int opKind){
        switch(opKind){
            case TsTokenBuffer.EQ: return "notEqual";
            case TsTokenBuffer.NEQ: return "equal";
            case TsTokenBuffer.LT: return "greaterThanEq";
            case TsTokenBuffer.LTE: return "greaterThan";
            case TsTokenBuffer.GT: return "lessThanEq";
            case TsTokenBuffer.GTE: return "lessThan";
            default: return null;
        }
    }

    private static boolean isDirectComparison(TsAst.Expr expr){
        if(expr instanceof TsAst.BoolLit) return true;
        if(TsExprBridge.toMlogOperand(expr) != null) return true;
        if(expr instanceof TsAst.BinaryExpr b){
            return TsExprBridge.toConditionOp(b.opKind) != null
                && TsExprBridge.toMlogOperand(b.left) != null
                && TsExprBridge.toMlogOperand(b.right) != null;
        }
        if(expr instanceof TsAst.UnaryExpr ue && ue.opKind == TsTokenBuffer.BANG){
            if(TsExprBridge.toMlogOperand(ue.operand) != null) return true;
            if(ue.operand instanceof TsAst.BinaryExpr b){
                return invertConditionOp(b.opKind) != null
                    && TsExprBridge.toMlogOperand(b.left) != null
                    && TsExprBridge.toMlogOperand(b.right) != null;
            }
        }
        return false;
    }

    private String formatCondition(TsAst.Expr cond){
        if(cond == null || cond instanceof TsAst.MissingExpr){
            return "x always false";
        }
        if(mentionsCompileConstant(cond)){
            return "expr " + TsExprBridge.quoteMlog(TsExprBridge.toSugarExpr(cond));
        }
        if(cond instanceof TsAst.BoolLit b){
            return b.value ? "x always false" : "false notEqual false";
        }
        String bare = TsExprBridge.toMlogOperand(cond);
        if(bare != null){
            return bare + " notEqual 0";
        }
        if(cond instanceof TsAst.UnaryExpr ue && ue.opKind == TsTokenBuffer.BANG){
            String inner = TsExprBridge.toMlogOperand(ue.operand);
            if(inner != null){
                return inner + " equal 0";
            }
            if(ue.operand instanceof TsAst.BinaryExpr b){
                String inv = invertConditionOp(b.opKind);
                String l = TsExprBridge.toMlogOperand(b.left);
                String r = TsExprBridge.toMlogOperand(b.right);
                if(inv != null && l != null && r != null){
                    return l + " " + inv + " " + r;
                }
            }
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
                }else if(mentionsCompileConstant(ae.value)){
                    String exprText = id.name + " " + compoundBinarySymbol(ae.opKind)
                        + " (" + TsExprBridge.toSugarExpr(ae.value) + ")";
                    emitCompiledExpressionText(id.name, exprText, tsLine, ae.column, ae.endColumn);
                }else{
                    String opName = compoundOpName(ae.opKind);
                    String rhs = operand(ae.value, tsLine);
                    emitLine(tsLine, "op " + opName + " " + id.name + " " + id.name + " " + rhs);
                }
                return;
            }
            if(ae.target instanceof TsAst.AtIdentExpr at){
                String atName = TsExprBridge.normalizeAt(at.name);
                if(ae.opKind == TsTokenBuffer.ASSIGN){
                    emitAssignToVar(atName, ae.value, tsLine);
                    return;
                }
                if(mentionsCompileConstant(ae.value)){
                    String exprText = atName + " " + compoundBinarySymbol(ae.opKind)
                        + " (" + TsExprBridge.toSugarExpr(ae.value) + ")";
                    emitCompiledExpressionText(atName, exprText, tsLine, ae.column, ae.endColumn);
                    return;
                }
                String rhs = operand(ae.value, tsLine);
                emitLine(tsLine, "op " + compoundOpName(ae.opKind) + " " + atName + " " + atName + " " + rhs);
                return;
            }
            if(ae.target instanceof TsAst.MemberExpr mem && ae.opKind == TsTokenBuffer.ASSIGN && mem.member != null){
                if("enabled".equals(mem.member)){
                    String bld = operand(mem.object, tsLine);
                    String val = operand(ae.value, tsLine);
                    emitLine(tsLine, "control enabled " + bld + " " + val + " 0 0 0");
                    return;
                }
                if("color".equals(mem.member)){
                    String bld = operand(mem.object, tsLine);
                    String val = operand(ae.value, tsLine);
                    emitLine(tsLine, "control color " + bld + " " + val + " 0 0 0");
                    return;
                }
                if("flag".equals(mem.member)){
                    String val = operand(ae.value, tsLine);
                    emitLine(tsLine, "ucontrol flag " + val + " 0 0 0 0");
                    return;
                }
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
            && (ue.opKind == TsTokenBuffer.PLUS_PLUS || ue.opKind == TsTokenBuffer.MINUS_MINUS)){
            String op = (ue.opKind == TsTokenBuffer.PLUS_PLUS) ? "add" : "sub";
            if(ue.operand instanceof TsAst.IdentExpr id){
                emitLine(tsLine, "op " + op + " " + id.name + " " + id.name + " 1");
                return;
            }
            if(ue.operand instanceof TsAst.AtIdentExpr at){
                String atName = TsExprBridge.normalizeAt(at.name);
                emitLine(tsLine, "op " + op + " " + atName + " " + atName + " 1");
                return;
            }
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

    /** True when the expression mentions a compile-time @__ constant (must go through ExprCompiler
     *  so it is folded; raw set/op/select/math lines reject unresolved @__ tokens). */
    private static boolean mentionsCompileConstant(TsAst.Expr expr){
        if(expr == null) return false;
        if(expr instanceof TsAst.AtIdentExpr at){
            String n = TsExprBridge.normalizeAt(at.name);
            return n != null && n.startsWith("@__");
        }
        if(expr instanceof TsAst.BinaryExpr b){
            return mentionsCompileConstant(b.left) || mentionsCompileConstant(b.right);
        }
        if(expr instanceof TsAst.UnaryExpr u) return mentionsCompileConstant(u.operand);
        if(expr instanceof TsAst.TernaryExpr t){
            return mentionsCompileConstant(t.condition) || mentionsCompileConstant(t.thenExpr)
                || mentionsCompileConstant(t.elseExpr);
        }
        if(expr instanceof TsAst.CallExpr c){
            if(mentionsCompileConstant(c.callee)) return true;
            for(TsAst.Expr a : c.args) if(mentionsCompileConstant(a)) return true;
            return false;
        }
        if(expr instanceof TsAst.MemberExpr m) return mentionsCompileConstant(m.object);
        if(expr instanceof TsAst.IndexExpr ix) return mentionsCompileConstant(ix.object) || mentionsCompileConstant(ix.index);
        if(expr instanceof TsAst.TypeCastExpr tc) return mentionsCompileConstant(tc.expr);
        return false;
    }

    private void emitAssignToVar(String targetVar, TsAst.Expr rhs, int tsLine){
        if(rhs instanceof TsAst.TypeCastExpr cast){
            emitAssignToVar(targetVar, cast.expr, tsLine);
            return;
        }
        boolean compileConstant = mentionsCompileConstant(rhs);
        // Simple operand -> set targetVar operand (except @__ constants: raw set rejects them)
        String simple = TsExprBridge.toMlogOperand(rhs);
        if(simple != null && !compileConstant){
            emitLine(tsLine, "set " + targetVar + " " + simple);
            return;
        }
        // @__ compile-time constants must be folded by ExprCompiler: raw set/op/select/math/sensor
        // lines reject unresolved @__ tokens. Skip every fast path and use the general expression
        // compiler branch (which also preserves the card marker/source expression).
        if(compileConstant){
            emitCompiledExpressionAssign(targetVar, rhs, tsLine);
            return;
        }
        // Direct memory cell read: x = memory-cell1[0] -> read x memory-cell1 0
        if(rhs instanceof TsAst.IndexExpr idx){
            int diagStart = diagnostics.size();
            String obj = operand(idx.object, tsLine);
            if(diagnostics.size() > diagStart) return;
            String indexOp = operand(idx.index, tsLine);
            if(diagnostics.size() > diagStart) return;
            emitLine(tsLine, "read " + targetVar + " " + obj + " " + indexOp);
            return;
        }
        // Chained 2-level Java-source sensor: u.vel.x -> sensor x u @velocityX, u.stack.amount -> @totalItems
        if(rhs instanceof TsAst.MemberExpr outer && !outer.hasAt && outer.object instanceof TsAst.MemberExpr inner && !inner.hasAt){
            String mapped = MindustryJavaApi.resolveChainedSensor(inner.member, outer.member);
            if(mapped != null){
                int diagStart = diagnostics.size();
                String obj = operand(inner.object, tsLine);
                if(diagnostics.size() > diagStart) return;
                emitLine(tsLine, "sensor " + targetVar + " " + obj + " @" + mapped);
                return;
            }
        }
        // Single-level Java-source alias or classic LAccess sensor: u.hitSize -> @size, building.health -> @health
        if(rhs instanceof TsAst.MemberExpr mem && mem.member != null && !mem.member.isEmpty()){
            String javaAlias = mem.hasAt ? null : MindustryJavaApi.resolveSingleSensorAlias(mem.member);
            if(javaAlias != null){
                int diagStart = diagnostics.size();
                String obj = operand(mem.object, tsLine);
                if(diagnostics.size() > diagStart) return;
                emitLine(tsLine, "sensor " + targetVar + " " + obj + " @" + javaAlias);
                return;
            }
            if(mem.hasAt || TsCatalog.isSensorProperty(mem.member)){
                int diagStart = diagnostics.size();
                String obj = operand(mem.object, tsLine);
                if(diagnostics.size() > diagStart) return;
                emitLine(tsLine, "sensor " + targetVar + " " + obj + " @" + mem.member);
                return;
            }
        }
        // Call expression returning a value
        if(rhs instanceof TsAst.TernaryExpr ter){
            String tOp = TsExprBridge.toMlogOperand(ter.thenExpr);
            String fOp = TsExprBridge.toMlogOperand(ter.elseExpr);
            if(tOp != null && fOp != null){
                if(ter.condition instanceof TsAst.BinaryExpr cmp){
                    String lhsOp = TsExprBridge.toMlogOperand(cmp.left);
                    String rhsOp = TsExprBridge.toMlogOperand(cmp.right);
                    if(lhsOp != null && rhsOp != null){
                        if(cmp.opKind == TsTokenBuffer.STRICT_NEQ){
                            emitLine(tsLine, "select " + targetVar + " strictEqual " + lhsOp + " " + rhsOp + " " + fOp + " " + tOp);
                            return;
                        }
                        String condOp = TsExprBridge.toConditionOp(cmp.opKind);
                        if(condOp != null){
                            emitLine(tsLine, "select " + targetVar + " " + condOp + " " + lhsOp + " " + rhsOp + " " + tOp + " " + fOp);
                            return;
                        }
                    }
                }else if(ter.condition instanceof TsAst.UnaryExpr ue && ue.opKind == TsTokenBuffer.BANG){
                    String inner = TsExprBridge.toMlogOperand(ue.operand);
                    if(inner != null){
                        emitLine(tsLine, "select " + targetVar + " equal " + inner + " 0 " + tOp + " " + fOp);
                        return;
                    }
                }else{
                    String bareCond = TsExprBridge.toMlogOperand(ter.condition);
                    if(bareCond != null){
                        emitLine(tsLine, "select " + targetVar + " notEqual " + bareCond + " 0 " + tOp + " " + fOp);
                        return;
                    }
                }
            }
        }
        if(rhs instanceof TsAst.CallExpr call){
            if(call.callee instanceof TsAst.IdentExpr cid && emitSpecialAssignCall(targetVar, cid.name, call.args, tsLine)){
                return;
            }
            if(emitDirectMathAssign(targetVar, call, tsLine)){
                return;
            }
            // Flat expression functions/intrinsics (sin, max, unit_family, local funcdef, ...)
            // must go through ExprCompiler, not emitCall's default funccall path: funccall is for
            // user/library functions only and SugarCompiler rejects sin/max/unit_family there.
            if(call.callee instanceof TsAst.IdentExpr && compilesAsExpr(call)){
                emitCompiledExpressionAssign(targetVar, call, tsLine);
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
        // General complex expression -> hoist hyphenated idents & content sensors before ExprCompiler
        emitCompiledExpressionAssign(targetVar, rhs, tsLine);
    }

    private static String compoundBinarySymbol(int opKind){
        switch(opKind){
            case TsTokenBuffer.MINUS_ASSIGN: return "-";
            case TsTokenBuffer.STAR_ASSIGN: return "*";
            case TsTokenBuffer.SLASH_ASSIGN: return "/";
            case TsTokenBuffer.PERCENT_ASSIGN: return "%";
            case TsTokenBuffer.PLUS_ASSIGN: return "+";
            case TsTokenBuffer.POW_ASSIGN: return "**";
            case TsTokenBuffer.AMP_ASSIGN: return "&";
            case TsTokenBuffer.PIPE_ASSIGN: return "|";
            case TsTokenBuffer.CARET_ASSIGN: return "^";
            case TsTokenBuffer.SHL_ASSIGN: return "<<";
            case TsTokenBuffer.SHR_ASSIGN: return ">>";
            default: return "+";
        }
    }

    /** Lowers an expression through ExprCompiler and appends the card/chain marker that lets
     *  SugarCanvas.load fold the exact source expression back into an Expr card. */
    private void emitCompiledExpressionAssign(String targetVar, TsAst.Expr rhs, int tsLine){
        int diagStart = diagnostics.size();
        TsAst.Expr loweredRhs = hoistForExprCompiler(rhs, tsLine);
        // A failed hoist attempt already recorded the localized diagnostic; do not compile the
        // same invalid expression again and duplicate the error.
        if(diagnostics.size() > diagStart) return;
        String exprText = TsExprBridge.toSugarExpr(loweredRhs);
        emitCompiledExpressionText(targetVar, exprText, tsLine, rhs.column, rhs.endColumn);
    }

    private void emitCompiledExpressionText(String targetVar, String exprText, int tsLine, int col, int endCol){
        try{
            List<ExprCompiler.Line> compiled = ExprCompiler.compile(targetVar, exprText, fnName -> knownFunctions.contains(fnName) || TsCatalog.FUNCTIONS.containsKey(fnName));
            for(ExprCompiler.Line line : compiled){
                emitLine(tsLine, line.toText());
            }
            // Single-line cards take the self-describing card marker; multi-line chains take the
            // chain marker so SugarCanvas.load can fold the exact source expression back into an
            // Expr card (foldAll also handles plain op chains, but select chains need the hint).
            if(compiled.size() == 1){
                if(ExprTextImport.canWriteInline(targetVar, exprText)){
                    emitLine(tsLine, ExprTextImport.cardMarker(targetVar, exprText));
                }
            }else if(compiled.size() > 1){
                emitLine(tsLine, ExprTextImport.chainMarker(targetVar, exprText));
            }
        }catch(RuntimeException ex){
            diagnostics.add(TsDiagnostic.error(tsLine, col, endCol,
                "ts.expr.compile-error", "logicsugar.ts.diag.compile_error",
                "{0}", ex.getMessage() == null ? "Invalid expression" : ex.getMessage()));
        }
    }

    private boolean emitDirectMathAssign(String targetVar, TsAst.CallExpr call, int tsLine){
        if(!(call.callee instanceof TsAst.MemberExpr mem)
            || !(mem.object instanceof TsAst.IdentExpr ns)
            || !("Math".equals(ns.name) || "std".equals(ns.name))){
            return false;
        }
        String fn = "random".equals(mem.member) ? "rand" : mem.member;
        if(fn == null) return false;
        if(call.args.size() == 1){
            switch(fn){
                case "abs":
                case "floor":
                    if("floor".equals(fn) && call.args.get(0) instanceof TsAst.BinaryExpr div && div.opKind == TsTokenBuffer.SLASH){
                        String l = TsExprBridge.toMlogOperand(div.left);
                        String r = TsExprBridge.toMlogOperand(div.right);
                        if(l != null && r != null){
                            emitLine(tsLine, "op idiv " + targetVar + " " + l + " " + r);
                            return true;
                        }
                    }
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
                case "rand":
                case "sign": {
                    String a0 = TsExprBridge.toMlogOperand(call.args.get(0));
                    if(a0 == null) return false;
                    emitLine(tsLine, "op " + fn + " " + targetVar + " " + a0 + " 0");
                    return true;
                }
                default:
                    return false;
            }
        }
        if(call.args.size() == 2){
            switch(fn){
                case "max":
                case "min":
                case "pow":
                case "len":
                case "angle":
                case "angleDiff":
                case "noise":
                case "logn":
                case "idiv":
                case "mod":
                case "emod": {
                    String a0 = TsExprBridge.toMlogOperand(call.args.get(0));
                    String a1 = TsExprBridge.toMlogOperand(call.args.get(1));
                    if(a0 == null || a1 == null) return false;
                    emitLine(tsLine, "op " + fn + " " + targetVar + " " + a0 + " " + a1);
                    return true;
                }
                default:
                    return false;
            }
        }
        return false;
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
        // Chained Java-source module method call: b.items.total(), b.items.first(), b.items.get(@copper), b.liquids.total(), b.liquids.get(@water)
        if(call.callee instanceof TsAst.MemberExpr outer && outer.object instanceof TsAst.MemberExpr inner){
            String mod = inner.member;
            String m = outer.member;
            if("items".equals(mod) || "liquids".equals(mod)){
                String out = targetVar != null ? targetVar : "result";
                String obj = operand(inner.object, tsLine);
                if("total".equals(m) && call.args.isEmpty()){
                    emitLine(tsLine, "sensor " + out + " " + obj + " @" + ("items".equals(mod) ? "totalItems" : "totalLiquids"));
                    return true;
                }
                if("first".equals(m) && "items".equals(mod) && call.args.isEmpty()){
                    emitLine(tsLine, "sensor " + out + " " + obj + " @firstItem");
                    return true;
                }
                if("get".equals(m) && call.args.size() == 1){
                    String prop = resolveSensorArg(call, 0, "@copper", tsLine);
                    emitLine(tsLine, "sensor " + out + " " + obj + " " + prop);
                    return true;
                }
            }
        }

        // Object-oriented Java-source method call on non-namespace receiver (e.g. u.isFlying(), b.configure(v), @unit.move(x, y))
        if(call.callee instanceof TsAst.MemberExpr mem
            && !(mem.object instanceof TsAst.IdentExpr ns && (TsCatalog.isNamespace(ns.name) || "Math".equals(ns.name)))){
            String m = mem.member;
            // 1) Zero-arg getter methods (u.isFlying(), u.isValid(), b.efficiency(), ...)
            MindustryJavaApi.MemberSpec getter = MindustryJavaApi.GETTER_METHOD_MAP.get(m);
            if(getter != null && getter.sensorAccess != null && call.args.isEmpty()){
                String out = targetVar != null ? targetVar : "result";
                String obj = operand(mem.object, tsLine);
                if(getter.invertSensor){
                    String tmp = nextTemp();
                    emitLine(tsLine, "sensor " + tmp + " " + obj + " @" + getter.sensorAccess);
                    emitLine(tsLine, "op strictEqual " + out + " " + tmp + " 0");
                }else{
                    emitLine(tsLine, "sensor " + out + " " + obj + " @" + getter.sensorAccess);
                }
                return true;
            }
            // 2) Building control methods (b.configure(v), b.shoot(x, y, s), b.shootp(u, s), b.setColor(c), b.sense(p))
            MindustryJavaApi.MemberSpec bCtrl = MindustryJavaApi.BUILDING_CONTROL_METHODS.get(m);
            if(bCtrl != null && bCtrl.controlCommand != null){
                String obj = operand(mem.object, tsLine);
                switch(bCtrl.controlCommand){
                    case "config":
                        emitLine(tsLine, "control config " + obj + " " + argOp(call, 0, "0", tsLine) + " 0 0 0");
                        return true;
                    case "shoot":
                        emitLine(tsLine, "control shoot " + obj + " " + argOp(call, 0, "0", tsLine) + " "
                            + argOp(call, 1, "0", tsLine) + " " + argOp(call, 2, "0", tsLine) + " 0");
                        return true;
                    case "shootp":
                        emitLine(tsLine, "control shootp " + obj + " " + argOp(call, 0, "0", tsLine) + " "
                            + argOp(call, 1, "0", tsLine) + " 0 0");
                        return true;
                    case "color":
                        emitLine(tsLine, "control color " + obj + " " + argOp(call, 0, "0", tsLine) + " 0 0 0");
                        return true;
                    case "sensor": {
                        String out = targetVar != null ? targetVar : "result";
                        String prop = resolveSensorArg(call, 0, "@copper", tsLine);
                        emitLine(tsLine, "sensor " + out + " " + obj + " " + prop);
                        return true;
                    }
                    default: break;
                }
            }
            // 3) Unit ucontrol methods (@unit.move(x, y), u.approach(x, y, r), u.mine(x, y), u.within(x, y, r), ...)
            MindustryJavaApi.MemberSpec uCtrl = MindustryJavaApi.UNIT_CONTROL_METHODS.get(m);
            if(uCtrl != null && uCtrl.controlCommand != null){
                if(!(mem.object instanceof TsAst.IdentExpr) && !(mem.object instanceof TsAst.AtIdentExpr)){
                    operand(mem.object, tsLine);
                }
                emitUControl(targetVar, uCtrl.controlCommand, call, tsLine);
                return true;
            }
        }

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
            // UnitPool method call: pool.op(args) -> unitpoolop <pool> <op> <arg1> <arg2|~> <result|~>
            if(declaredUnitPools.contains(nsName) && isUnitPoolOpMethod(sub)){
                boolean twoArg = "set".equals(sub) || "writeFlag".equals(sub) || "syncTo".equals(sub) || "syncFrom".equals(sub);
                boolean hasRes = "get".equals(sub) || "readFlag".equals(sub);
                String a1 = argOp(call, 0, "~", tsLine);
                String a2 = twoArg ? argOp(call, 1, "~", tsLine) : "~";
                String res = (hasRes && targetVar != null) ? targetVar : "~";
                emitLine(tsLine, "unitpoolop " + nsName + " " + sub + " " + a1 + " " + a2 + " " + res);
                return true;
            }
            if(isExclusiveUnitPoolOpMethod(sub) && !TsCatalog.isNamespace(nsName)){
                diagnostics.add(TsDiagnostic.error(call.line, call.column, call.endColumn,
                    "ts.sem.unknown-unitpool", "logicsugar.ts.diag.compile_error",
                    "{0}", "unknown unitpool '" + nsName + "'"));
                return true;
            }
            // Data method call: obj.method(args) -> datacall <method> <dest|~> "<obj, args>"
            if(targetVar != null || !TsCatalog.isNamespace(nsName)){
                String argsStr = call.args.isEmpty() ? nsName : (nsName + ", " + formatCallArgsString(call.args));
                String res = targetVar == null ? "~" : targetVar;
                emitLine(tsLine, "datacall " + sub + " " + res + " \"" + mindustry.logic.SugarStatements.escapeQuoted(argsStr) + "\"");
                return true;
            }
        }

        // Flat function / command call
        if(call.callee instanceof TsAst.IdentExpr id){
            String fn = id.name;
            switch(fn){
                case "unitpool": {
                    String name = targetVar != null ? targetVar : "squad";
                    declaredUnitPools.add(name);
                    String sz = argOp(call, 0, "4", tsLine);
                    String kind = "unit";
                    String tm = "raw";
                    String im = "sub";
                    for(int ai = 1; ai < call.args.size(); ai++){
                        String opt = unquoteIdent(call, ai, "");
                        if("value".equals(opt) || "unit".equals(opt)) kind = opt;
                        else if("bounds".equals(opt) || "raw".equals(opt)) tm = opt;
                        else if("inline".equals(opt) || "sub".equals(opt)) im = opt;
                    }
                    emitLine(tsLine, "unitpool " + name + " " + sz + " " + kind + " " + tm + " " + im);
                    return true;
                }
                case "flaglayout": {
                    String name = targetVar != null ? targetVar : "wf";
                    String spec = unquoteIdent(call, 0, "owner:16, slot:6, state:4");
                    emitLine(tsLine, "flaglayout " + name + " " + TsExprBridge.quoteMlog(spec));
                    return true;
                }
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
                case "jump": {
                    String targetLabel = null;
                    int targetIndex = 0;
                    if(!call.args.isEmpty()){
                        TsAst.Expr a0 = call.args.get(0);
                        if(a0 instanceof TsAst.IdentExpr lid){
                            targetLabel = lid.name;
                        }else if(a0 instanceof TsAst.NumberLit num){
                            try{ targetIndex = (int)Double.parseDouble(num.raw); }catch(NumberFormatException ignored){}
                        }
                    }
                    TsAst.Expr cond = call.args.size() >= 2 ? call.args.get(1) : null;
                    emitJumpTo(targetLabel, targetIndex, cond, tsLine);
                    return true;
                }
                case "noop":
                    emitLine(tsLine, "noop");
                    return true;
                case "ubind":
                    emitLine(tsLine, "ubind " + argOp(call, 0, "@poly", tsLine));
                    return true;
                case "unitbind": {
                    String out = targetVar != null ? targetVar : "u";
                    String m = call.args.size() >= 2 && call.args.get(1) instanceof TsAst.StringLit sl
                        ? mindustry.logic.SugarStatements.normalizeUnitMode(sl.value) : "normal";
                    String mSuffix = !"normal".equals(m) ? (" " + m) : "";
                    emitLine(tsLine, "unitbind " + argOp(call, 0, "@poly", tsLine) + " " + out + mSuffix);
                    return true;
                }
                case "unitnext": {
                    String out = targetVar != null ? targetVar : "u";
                    String m = call.args.size() >= 2 && call.args.get(1) instanceof TsAst.StringLit sl
                        ? mindustry.logic.SugarStatements.normalizeUnitMode(sl.value) : "normal";
                    String mSuffix = !"normal".equals(m) ? (" " + m) : "";
                    emitLine(tsLine, "unitnext " + argOp(call, 0, "@poly", tsLine) + " " + out + mSuffix);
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

    private void prescanUnitPools(TsAst.Stmt st){
        if(st == null) return;
        if(st instanceof TsAst.VarDeclStmt vd && vd.name != null && isUnitPoolCall(vd.init)){
            declaredUnitPools.add(vd.name);
        }else if(st instanceof TsAst.ExprStmt es && es.expr instanceof TsAst.AssignExpr ae
            && ae.opKind == TsTokenBuffer.ASSIGN && ae.target instanceof TsAst.IdentExpr id
            && isUnitPoolCall(ae.value)){
            declaredUnitPools.add(id.name);
        }else if(st instanceof TsAst.BlockStmt blk){
            for(TsAst.Stmt child : blk.statements) prescanUnitPools(child);
        }else if(st instanceof TsAst.FuncDeclStmt fn){
            prescanUnitPools(fn.body);
        }else if(st instanceof TsAst.IfStmt ifs){
            prescanUnitPools(ifs.thenBranch);
            prescanUnitPools(ifs.elseBranch);
        }else if(st instanceof TsAst.WhileStmt ws){
            prescanUnitPools(ws.body);
        }else if(st instanceof TsAst.ForStmt fs){
            prescanUnitPools(fs.init);
            prescanUnitPools(fs.body);
        }else if(st instanceof TsAst.SwitchStmt sw){
            for(TsAst.SwitchCase sc : sw.cases){
                for(TsAst.Stmt child : sc.body) prescanUnitPools(child);
            }
        }
    }

    private static boolean isUnitPoolCall(TsAst.Expr e){
        if(e instanceof TsAst.TypeCastExpr tc) return isUnitPoolCall(tc.expr);
        return e instanceof TsAst.CallExpr c && c.callee instanceof TsAst.IdentExpr id && "unitpool".equals(id.name);
    }

    private static boolean isUnitPoolOpMethod(String m){
        return "bind".equals(m) || "set".equals(m) || "get".equals(m)
            || "readFlag".equals(m) || "writeFlag".equals(m)
            || "syncTo".equals(m) || "syncFrom".equals(m);
    }

    private static boolean isExclusiveUnitPoolOpMethod(String m){
        return "bind".equals(m) || "readFlag".equals(m) || "writeFlag".equals(m)
            || "syncTo".equals(m) || "syncFrom".equals(m);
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
            case TsTokenBuffer.POW_ASSIGN: return "pow";
            case TsTokenBuffer.AMP_ASSIGN: return "and";
            case TsTokenBuffer.PIPE_ASSIGN: return "or";
            case TsTokenBuffer.CARET_ASSIGN: return "xor";
            case TsTokenBuffer.SHL_ASSIGN: return "shl";
            case TsTokenBuffer.SHR_ASSIGN: return "shr";
            default: return "add";
        }
    }

    private String binaryLogicOp(int opKind){
        switch(opKind){
            case TsTokenBuffer.PLUS: return "add";
            case TsTokenBuffer.MINUS: return "sub";
            case TsTokenBuffer.STAR: return "mul";
            case TsTokenBuffer.SLASH: return "div";
            case TsTokenBuffer.SLASH_SLASH: return "idiv";
            case TsTokenBuffer.PERCENT: return "mod";
            case TsTokenBuffer.PERCENT_PERCENT: return "emod";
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
    private String resolveSensorArg(TsAst.CallExpr call, int idx, String def, int tsLine){
        if(idx < call.args.size()){
            TsAst.Expr arg = call.args.get(idx);
            if(arg instanceof TsAst.StringLit sl){
                String raw = sl.value;
                return raw.startsWith("@") ? raw : ("@" + raw);
            }
            if(arg instanceof TsAst.AtIdentExpr at){
                return TsExprBridge.normalizeAt(at.name);
            }
            if(arg instanceof TsAst.IdentExpr id){
                if(scopeIndex != null && scopeIndex.getVariable(id.name) != null){
                    return id.name;
                }
                return TsCatalog.isSensorProperty(id.name) ? ("@" + id.name) : id.name;
            }
        }
        return argOp(call, idx, def, tsLine);
    }

    private static boolean hasHyphenRoot(TsAst.Expr expr){
        TsAst.Expr cur = expr;
        while(cur instanceof TsAst.MemberExpr m) cur = m.object;
        return cur instanceof TsAst.IdentExpr id && id.name != null && id.name.indexOf('-') >= 0;
    }

    private static boolean isHoistableJavaCall(TsAst.CallExpr call){
        if(!(call.callee instanceof TsAst.MemberExpr outer)) return false;
        if(hasHyphenRoot(outer.object)) return true;
        if(outer.object instanceof TsAst.MemberExpr inner
            && ("items".equals(inner.member) || "liquids".equals(inner.member)) && "get".equals(outer.member)){
            return true;
        }
        return "sense".equals(outer.member) || "within".equals(outer.member);
    }

    private boolean needsExprHoisting(TsAst.Expr expr){
        if(expr == null) return false;
        if(expr instanceof TsAst.IndexExpr idx){
            return needsExprHoisting(idx.object) || needsExprHoisting(idx.index);
        }
        if(expr instanceof TsAst.MemberExpr mem && mem.member != null && !mem.member.isEmpty()){
            if(TsCatalog.isContentSensorOnly(mem.member)) return true;
            return needsExprHoisting(mem.object);
        }
        if(expr instanceof TsAst.CallExpr call){
            if(isHoistableJavaCall(call)) return true;
            for(TsAst.Expr a : call.args){
                if(needsExprHoisting(a)) return true;
            }
            return false;
        }
        if(expr instanceof TsAst.BinaryExpr bin){
            return needsExprHoisting(bin.left) || needsExprHoisting(bin.right);
        }
        if(expr instanceof TsAst.UnaryExpr un){
            return needsExprHoisting(un.operand);
        }
        if(expr instanceof TsAst.TernaryExpr ter){
            return needsExprHoisting(ter.condition) || needsExprHoisting(ter.thenExpr) || needsExprHoisting(ter.elseExpr);
        }
        if(expr instanceof TsAst.TypeCastExpr tc){
            return needsExprHoisting(tc.expr);
        }
        return false;
    }

    private TsAst.Expr hoistForExprCompiler(TsAst.Expr expr, int tsLine){
        if(expr == null) return null;
        if(hoistingExprs.put(expr, Boolean.TRUE) != null) return expr;
        try{
            if(expr instanceof TsAst.IndexExpr idx){
                if(needsExprHoisting(idx.object) || needsExprHoisting(idx.index)){
                    int lineStart = lines.size();
                    int diagStart = diagnostics.size();
                    int tempStart = tempSeq;
                    String tmp = nextTemp();
                    emitAssignToVar(tmp, idx, tsLine);
                    if(lines.size() > lineStart && diagnostics.size() == diagStart){
                        return new TsAst.IdentExpr(idx.line, idx.column, idx.endColumn, tmp);
                    }
                    if(lines.size() == lineStart) tempSeq = tempStart;
                }
            }
            if(expr instanceof TsAst.MemberExpr mem && mem.member != null && !mem.member.isEmpty()){
                boolean isContentOnly = TsCatalog.isContentSensorOnly(mem.member);
                boolean hoistableObject = needsExprHoisting(mem.object) && isHandledMemberSensor(mem);
                // Hyphenated identifiers already survive ExprCompiler through backtick quoting.
                // Only hoist members that emitAssignToVar can lower directly (content sensors and
                // sensor/alias members whose receiver needs hoisting); an unknown member such as
                // a partially typed `rec-block.max` must fall through to ExprCompiler's diagnostic
                // instead of re-entering hoistForExprCompiler forever.
                if(isContentOnly || hoistableObject){
                    int lineStart = lines.size();
                    int diagStart = diagnostics.size();
                    int tempStart = tempSeq;
                    String tmp = nextTemp();
                    emitAssignToVar(tmp, mem, tsLine);
                    if(lines.size() > lineStart && diagnostics.size() == diagStart){
                        return new TsAst.IdentExpr(mem.line, mem.column, mem.endColumn, tmp);
                    }
                    if(lines.size() == lineStart) tempSeq = tempStart;
                }
            }
            if(expr instanceof TsAst.CallExpr call && isHoistableJavaCall(call)){
                int lineStart = lines.size();
                int diagStart = diagnostics.size();
                int tempStart = tempSeq;
                String tmp = nextTemp();
                if(emitCall(tmp, call, tsLine) && lines.size() > lineStart && diagnostics.size() == diagStart){
                    return new TsAst.IdentExpr(call.line, call.column, call.endColumn, tmp);
                }
                if(lines.size() == lineStart) tempSeq = tempStart;
            }
            if(expr instanceof TsAst.BinaryExpr bin){
                TsAst.Expr nl = hoistForExprCompiler(bin.left, tsLine);
                TsAst.Expr nr = hoistForExprCompiler(bin.right, tsLine);
                if(nl != bin.left || nr != bin.right){
                    return new TsAst.BinaryExpr(bin.line, bin.column, bin.endColumn, bin.opKind, bin.opText, nl, nr);
                }
            }
            if(expr instanceof TsAst.UnaryExpr un){
                TsAst.Expr no = hoistForExprCompiler(un.operand, tsLine);
                if(no != un.operand){
                    return new TsAst.UnaryExpr(un.line, un.column, un.endColumn, un.opKind, un.opText, no, un.postfix);
                }
            }
            if(expr instanceof TsAst.TernaryExpr ter){
                TsAst.Expr nc = hoistForExprCompiler(ter.condition, tsLine);
                TsAst.Expr nt = hoistForExprCompiler(ter.thenExpr, tsLine);
                TsAst.Expr ne = hoistForExprCompiler(ter.elseExpr, tsLine);
                if(nc != ter.condition || nt != ter.thenExpr || ne != ter.elseExpr){
                    return new TsAst.TernaryExpr(ter.line, ter.column, ter.endColumn, nc, nt, ne);
                }
            }
            if(expr instanceof TsAst.TypeCastExpr tc){
                TsAst.Expr ne = hoistForExprCompiler(tc.expr, tsLine);
                if(ne != tc.expr){
                    return new TsAst.TypeCastExpr(tc.line, tc.column, tc.endColumn, ne, tc.targetType);
                }
            }
            if(expr instanceof TsAst.CallExpr call){
                boolean changed = false;
                List<TsAst.Expr> newArgs = new ArrayList<>(call.args.size());
                for(TsAst.Expr a : call.args){
                    TsAst.Expr na = hoistForExprCompiler(a, tsLine);
                    if(na != a) changed = true;
                    newArgs.add(na);
                }
                if(changed){
                    return new TsAst.CallExpr(call.line, call.column, call.endColumn, call.callee, newArgs, call.incomplete);
                }
            }
            if(expr instanceof TsAst.MemberExpr mem && mem.member != null && !mem.member.isEmpty()){
                TsAst.Expr hoistedObject = hoistForExprCompiler(mem.object, tsLine);
                if(hoistedObject != mem.object){
                    return new TsAst.MemberExpr(mem.line, mem.column, mem.endColumn, hoistedObject,
                        mem.member, mem.hasAt, mem.incomplete);
                }
            }
            return expr;
        }finally{
            hoistingExprs.remove(expr);
        }
    }

    /** True when emitAssignToVar has a direct sensor path for this member. */
    private static boolean isHandledMemberSensor(TsAst.MemberExpr mem){
        if(mem == null || mem.member == null || mem.member.isEmpty()) return false;
        return mem.hasAt
            || MindustryJavaApi.resolveSingleSensorAlias(mem.member) != null
            || TsCatalog.isSensorProperty(mem.member);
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
                if(!args.isEmpty()){
                    emitLine(tsLine, name + " " + target + " " + TsExprBridge.quoteMlog(extractStringOrRaw(args.get(0))));
                    return true;
                }
                return false;
            case "record": {
                // Sugar record wire format is fixed 10 tokens: record <name> <f1>..<f8> (~ pads).
                if(!args.isEmpty()){
                    String raw = extractStringOrRaw(args.get(0));
                    StringBuilder line = new StringBuilder("record ").append(target);
                    int count = 0;
                    for(String part : raw.split(",")){
                        String f = part.trim();
                        if(f.isEmpty()) continue;
                        if(count >= 8) break;
                        line.append(' ').append(f);
                        count++;
                    }
                    for(int k = count; k < 8; k++) line.append(" ~");
                    emitLine(tsLine, line.toString());
                    return true;
                }
                return false;
            }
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

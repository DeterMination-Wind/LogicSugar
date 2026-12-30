package logicsugar.assist.ts;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Phase A semantic & lightweight type checker for LogicSugar TypeScript.
 *
 * <p>Checks:
 * <ul>
 *   <li>Reserved LogicSugar namespaces ({@code __ls_*}, {@code _0}, {@code _1}...).</li>
 *   <li>Read-only built-in {@code @} variable writes (all {@code @*} except {@code @counter},
 *       with a gentle warning when writing {@code @counter} inside structured control flow).</li>
 *   <li>{@code const} reassignment.</li>
 *   <li>{@code break} / {@code continue} / {@code return} placement.</li>
 *   <li>Mindustry namespace subcommand validity, arity checks, and privileged-only command warnings.</li>
 *   <li>Lightweight TS type compatibility (e.g. assigning string literal to {@code number}).</li>
 * </ul>
 */
public final class TsTypeChecker{
    private final TsScopeIndex scope;
    private final List<TsDiagnostic> diagnostics;
    private final boolean privileged;
    private final Map<String, Integer> libraryArity;
    private final CodeLanguage language;
    private final Map<String, List<CallSite>> funcCalls = new java.util.LinkedHashMap<>();

    private static final class CallSite{
        final String callee;
        final int line;
        final int column;
        final int endColumn;

        CallSite(String callee, int line, int column, int endColumn){
            this.callee = callee;
            this.line = line;
            this.column = column;
            this.endColumn = endColumn;
        }
    }

    private int loopDepth = 0;
    private int switchDepth = 0;
    private int funcDepth = 0;
    private int structuredDepth = 0;
    private boolean currentFuncVoid = false;
    private String currentFuncScope = "";
    private String currentIsolatedRegion = "";
    private final java.util.List<String> currentLoopStack = new java.util.ArrayList<>();
    private int regionSeq = 0;

    private TsTypeChecker(TsScopeIndex scope, List<TsDiagnostic> diagnostics, boolean privileged,
                          Map<String, Integer> libraryArity, CodeLanguage language){
        this.scope = scope;
        this.diagnostics = diagnostics;
        this.privileged = privileged;
        this.libraryArity = libraryArity;
        this.language = language == null ? CodeLanguage.TS : language;
    }

    public static void check(TsAst.Program program, TsScopeIndex scope, List<TsDiagnostic> diagnostics,
                             boolean privileged, Map<String, Integer> libraryArity){
        check(program, scope, diagnostics, privileged, libraryArity, CodeLanguage.TS);
    }

    public static void check(TsAst.Program program, TsScopeIndex scope, List<TsDiagnostic> diagnostics,
                             boolean privileged, Map<String, Integer> libraryArity, CodeLanguage language){
        if(program == null || diagnostics == null) return;
        TsTypeChecker checker = new TsTypeChecker(scope, diagnostics, privileged, libraryArity, language);
        if(scope != null){
            for(TsScopeIndex.LabelInfo dup : scope.duplicateLabels()){
                diagnostics.add(TsDiagnostic.error(dup.line, dup.column, dup.endColumn,
                    "ts.check.duplicate-label", "logicsugar.ts.err.duplicate_label",
                    "Duplicate jump label ''{0}'' in the same scope", dup.name));
            }
        }
        for(TsAst.Stmt st : program.statements){
            checker.checkStmt(st);
        }
        checker.checkRecursion();
    }

    private void checkRecursion(){
        if(funcCalls.isEmpty()) return;
        boolean py = language == CodeLanguage.PYTHON;
        Set<String> reported = new java.util.HashSet<>();
        for(Map.Entry<String, List<CallSite>> entry : funcCalls.entrySet()){
            String fn = entry.getKey();
            for(CallSite site : entry.getValue()){
                if(site.callee.equals(fn)){
                    String key = site.line + ":" + site.column + ":" + site.callee;
                    if(!reported.add(key)) continue;
                    if(py){
                        diagnostics.add(TsDiagnostic.error(site.line, site.column, site.endColumn,
                            "ts.sem.recursion", "logicsugar.ts.diag.recursion_py",
                            "Recursive call to ''{0}'' is not supported (check if this line is accidentally indented into the function above)",
                            fn));
                    }else{
                        diagnostics.add(TsDiagnostic.error(site.line, site.column, site.endColumn,
                            "ts.sem.recursion", "logicsugar.ts.diag.recursion",
                            "Recursive call to ''{0}'' is not supported",
                            fn));
                    }
                }else if(canReach(site.callee, fn)){
                    String key = site.line + ":" + site.column + ":" + site.callee;
                    if(!reported.add(key)) continue;
                    if(py){
                        diagnostics.add(TsDiagnostic.error(site.line, site.column, site.endColumn,
                            "ts.sem.recursion", "logicsugar.ts.diag.recursion_indirect_py",
                            "Indirect recursion ''{0}'' -> ''{1}'' is not supported (check if this line is accidentally indented into the function above)",
                            fn, site.callee));
                    }else{
                        diagnostics.add(TsDiagnostic.error(site.line, site.column, site.endColumn,
                            "ts.sem.recursion", "logicsugar.ts.diag.recursion_indirect",
                            "Indirect recursion ''{0}'' -> ''{1}'' is not supported",
                            fn, site.callee));
                    }
                }
            }
        }
    }

    private boolean canReach(String start, String target){
        if(start == null || target == null) return false;
        Set<String> visited = new java.util.HashSet<>();
        java.util.ArrayDeque<String> queue = new java.util.ArrayDeque<>();
        queue.add(start);
        visited.add(start);
        while(!queue.isEmpty()){
            String cur = queue.poll();
            List<CallSite> edges = funcCalls.get(cur);
            if(edges == null) continue;
            for(CallSite edge : edges){
                if(target.equals(edge.callee)) return true;
                if(visited.add(edge.callee)){
                    queue.add(edge.callee);
                }
            }
        }
        return false;
    }

    private void checkStmt(TsAst.Stmt st){
        if(st == null || st instanceof TsAst.ErrorStmt) return;

        if(st instanceof TsAst.BlockStmt b){
            for(TsAst.Stmt s : b.statements) checkStmt(s);
            return;
        }

        if(st instanceof TsAst.VarDeclStmt vd){
            checkReservedName(vd.name, vd.line, vd.column, vd.endColumn);
            if(vd.init != null){
                checkExpr(vd.init);
                if(vd.type != null && !vd.type.missing){
                    checkTypeCompat(TsScopeIndex.normalizeType(vd.type.name), scope.inferExprType(vd.init), vd.init);
                }
            }
            return;
        }

        if(st instanceof TsAst.DestructureDeclStmt dd){
            for(String t : dd.targets){
                if(!"_".equals(t)){
                    checkReservedName(t, dd.line, dd.column, dd.endColumn);
                }
            }
            checkExpr(dd.init);
            return;
        }

        if(st instanceof TsAst.FuncDeclStmt fn){
            checkReservedName(fn.name, fn.line, fn.column, fn.endColumn);
            for(TsAst.Param p : fn.params){
                checkReservedName(p.name, p.line, p.column, p.endColumn);
            }
            boolean prevVoid = currentFuncVoid;
            int prevLoop = loopDepth;
            int prevSwitch = switchDepth;
            String prevFunc = currentFuncScope;
            String prevIso = currentIsolatedRegion;
            java.util.List<String> prevLoops = new java.util.ArrayList<>(currentLoopStack);
            loopDepth = 0;
            switchDepth = 0;
            currentFuncScope = fn.name == null ? "" : fn.name;
            currentIsolatedRegion = "";
            currentLoopStack.clear();
            currentFuncVoid = fn.returnType != null && !fn.returnType.missing && "void".equals(fn.returnType.name);
            funcDepth++;
            structuredDepth++;
            if(fn.body != null) checkStmt(fn.body);
            structuredDepth--;
            funcDepth--;
            loopDepth = prevLoop;
            switchDepth = prevSwitch;
            currentFuncVoid = prevVoid;
            currentFuncScope = prevFunc;
            currentIsolatedRegion = prevIso;
            currentLoopStack.clear();
            currentLoopStack.addAll(prevLoops);
            return;
        }

        if(st instanceof TsAst.IfStmt ifs){
            checkExpr(ifs.condition);
            structuredDepth++;
            checkStmt(ifs.thenBranch);
            for(TsAst.ElseIfBranch eb : ifs.elseIfs){
                checkExpr(eb.condition);
                checkStmt(eb.body);
            }
            if(ifs.elseBranch != null) checkStmt(ifs.elseBranch);
            structuredDepth--;
            return;
        }

        if(st instanceof TsAst.WhileStmt ws){
            checkExpr(ws.condition);
            loopDepth++;
            structuredDepth++;
            checkStmt(ws.body);
            structuredDepth--;
            loopDepth--;
            return;
        }

        if(st instanceof TsAst.ForStmt fs){
            checkStmt(fs.init);
            checkExpr(fs.condition);
            checkExpr(fs.update);
            String loopId = "for:" + (++regionSeq);
            currentLoopStack.add(loopId);
            loopDepth++;
            structuredDepth++;
            checkStmt(fs.body);
            structuredDepth--;
            loopDepth--;
            currentLoopStack.remove(currentLoopStack.size() - 1);
            return;
        }

        if(st instanceof TsAst.PForStmt pf){
            checkExpr(pf.startExpr);
            checkExpr(pf.endExpr);
            checkExpr(pf.poolExpr);
            String prevIso = currentIsolatedRegion;
            currentIsolatedRegion = "pfor:" + (++regionSeq);
            loopDepth++;
            checkStmt(pf.body);
            loopDepth--;
            currentIsolatedRegion = prevIso;
            return;
        }
        if(st instanceof TsAst.WorkerBlockStmt wb){
            String prevIso = currentIsolatedRegion;
            currentIsolatedRegion = "worker:" + (++regionSeq);
            checkStmt(wb.body);
            currentIsolatedRegion = prevIso;
            return;
        }
        if(st instanceof TsAst.OffloadFuncStmt of){
            checkStmt(of.func);
            return;
        }
        if(st instanceof TsAst.UnitForStmt ufs){
            checkReservedName(ufs.varName, ufs.line, ufs.column, ufs.endColumn);
            checkExpr(ufs.count);
            checkExpr(ufs.unitType);
            String loopId = "unitfor:" + (++regionSeq);
            currentLoopStack.add(loopId);
            loopDepth++;
            structuredDepth++;
            checkStmt(ufs.body);
            structuredDepth--;
            loopDepth--;
            currentLoopStack.remove(currentLoopStack.size() - 1);
            return;
        }

        if(st instanceof TsAst.SwitchStmt sw){
            checkExpr(sw.value);
            switchDepth++;
            structuredDepth++;
            int defaultCount = 0;
            for(TsAst.SwitchCase sc : sw.cases){
                if(sc.match == null){
                    defaultCount++;
                    if(defaultCount > 1){
                        diagnostics.add(TsDiagnostic.error(sc.line, sc.column, sc.endColumn,
                            "ts.sem.duplicate-default", "logicsugar.ts.diag.duplicate_default",
                            "Duplicate ''default'' clause in switch statement"));
                    }
                }else{
                    checkExpr(sc.match);
                }
                for(TsAst.Stmt inner : sc.body) checkStmt(inner);
            }
            structuredDepth--;
            switchDepth--;
            return;
        }

        if(st instanceof TsAst.LabelStmt){
            return;
        }

        if(st instanceof TsAst.GotoStmt gt){
            if(gt.targetLabel != null && !gt.targetLabel.isEmpty()){
                validateJumpTarget(gt.targetLabel, gt.line, gt.column, gt.endColumn);
            }
            if(gt.condition != null) checkExpr(gt.condition);
            return;
        }

        if(st instanceof TsAst.BreakStmt br){
            if(loopDepth == 0 && switchDepth == 0){
                diagnostics.add(TsDiagnostic.error(br.line, br.column, br.endColumn,
                    "ts.sem.illegal-break", "logicsugar.ts.diag.illegal_break",
                    "''break'' can only be used inside a loop or switch"));
            }
            return;
        }

        if(st instanceof TsAst.ContinueStmt cont){
            if(loopDepth == 0){
                diagnostics.add(TsDiagnostic.error(cont.line, cont.column, cont.endColumn,
                    "ts.sem.illegal-continue", "logicsugar.ts.diag.illegal_continue",
                    "''continue'' can only be used inside a loop"));
            }
            return;
        }

        if(st instanceof TsAst.ReturnStmt ret){
            if(funcDepth == 0){
                diagnostics.add(TsDiagnostic.error(ret.line, ret.column, ret.endColumn,
                    "ts.sem.illegal-return", "logicsugar.ts.diag.illegal_return",
                    "''return'' can only be used inside a function"));
            }else if(currentFuncVoid && ret.value != null){
                diagnostics.add(TsDiagnostic.error(ret.line, ret.column, ret.endColumn,
                    "ts.sem.void-return-value", "logicsugar.ts.diag.void_return_value",
                    "Function declared '': void'' cannot return a value"));
            }
            if(ret.value != null) checkExpr(ret.value);
            return;
        }

        if(st instanceof TsAst.ExprStmt es){
            checkExpr(es.expr);
        }
    }

    private void checkExpr(TsAst.Expr expr){
        if(expr == null || expr instanceof TsAst.MissingExpr) return;

        if(expr instanceof TsAst.AssignExpr ae){
            if(ae.target instanceof TsAst.AtIdentExpr at){
                String norm = TsExprBridge.normalizeAt(at.name);
                if(TsCatalog.isReadonlyAtVar(norm)){
                    diagnostics.add(TsDiagnostic.error(at.line, at.column, at.endColumn,
                        "ts.sem.readonly-builtin", "logicsugar.ts.diag.readonly_builtin",
                        "Cannot write to read-only built-in variable ''{0}''", norm));
                }else if("@counter".equals(norm) && structuredDepth > 0){
                    diagnostics.add(TsDiagnostic.warning(at.line, at.column, at.endColumn,
                        "ts.sem.counter-in-block", "logicsugar.ts.diag.counter_in_block",
                        "Writing ''@counter'' inside structured control flow may interfere with LogicSugar jumps"));
                }
            }else if(ae.target instanceof TsAst.IdentExpr id){
                checkReservedName(id.name, id.line, id.column, id.endColumn);
                TsScopeIndex.Symbol sym = scope.getVariable(id.name);
                if(sym != null && sym.kind == TsScopeIndex.SymbolKind.CONST){
                    diagnostics.add(TsDiagnostic.error(id.line, id.column, id.endColumn,
                        "ts.sem.const-reassign", "logicsugar.ts.diag.const_reassign",
                        "Cannot reassign constant ''{0}''", id.name));
                }
                if(sym != null && ae.opKind == TsTokenBuffer.ASSIGN){
                    checkTypeCompat(sym.typeName, scope.inferExprType(ae.value), ae.value);
                }
            }
            checkExpr(ae.target);
            checkExpr(ae.value);
            return;
        }

        if(expr instanceof TsAst.BinaryExpr bin){
            checkExpr(bin.left);
            checkExpr(bin.right);
            checkTypeStringComparison(bin);
            return;
        }

        if(expr instanceof TsAst.UnaryExpr un){
            if(un.opKind == TsTokenBuffer.PLUS_PLUS || un.opKind == TsTokenBuffer.MINUS_MINUS){
                if(un.operand instanceof TsAst.IdentExpr id){
                    TsScopeIndex.Symbol sym = scope.getVariable(id.name);
                    if(sym != null && sym.kind == TsScopeIndex.SymbolKind.CONST){
                        diagnostics.add(TsDiagnostic.error(id.line, id.column, id.endColumn,
                            "ts.sem.const-reassign", "logicsugar.ts.diag.const_reassign",
                            "Cannot reassign constant ''{0}''", id.name));
                    }
                }else if(un.operand instanceof TsAst.AtIdentExpr at && TsCatalog.isReadonlyAtVar(TsExprBridge.normalizeAt(at.name))){
                    diagnostics.add(TsDiagnostic.error(at.line, at.column, at.endColumn,
                        "ts.sem.readonly-builtin", "logicsugar.ts.diag.readonly_builtin",
                        "Cannot write to read-only built-in variable ''{0}''", TsExprBridge.normalizeAt(at.name)));
                }
            }
            checkExpr(un.operand);
            return;
        }

        if(expr instanceof TsAst.TernaryExpr ter){
            checkExpr(ter.condition);
            checkExpr(ter.thenExpr);
            checkExpr(ter.elseExpr);
            return;
        }

        if(expr instanceof TsAst.IndexExpr idx){
            checkExpr(idx.object);
            checkExpr(idx.index);
            return;
        }

        if(expr instanceof TsAst.TypeCastExpr cast){
            checkExpr(cast.expr);
            return;
        }

        if(expr instanceof TsAst.MemberExpr mem){
            checkExpr(mem.object);
            return;
        }

        if(expr instanceof TsAst.CallExpr call){
            for(TsAst.Expr arg : call.args) checkExpr(arg);
            checkCall(call);
        }
    }

    private void checkCall(TsAst.CallExpr call){
        // Namespace subcommand call: ucontrol.move(...), draw.clear(...), etc.
        if(call.callee instanceof TsAst.MemberExpr mem && mem.object instanceof TsAst.IdentExpr ns){
            String nsName = ns.name;
            if(TsCatalog.isNamespace(nsName)){
                Map<String, TsCatalog.SubcommandSpec> subs = TsCatalog.subcommandsOf(nsName);
                if(!mem.incomplete && subs != null){
                    TsCatalog.SubcommandSpec spec = subs.get(mem.member);
                    if(spec == null){
                        diagnostics.add(TsDiagnostic.error(mem.line, mem.column, mem.endColumn,
                            "ts.sem.unknown-subcommand", "logicsugar.ts.diag.unknown_subcommand",
                            "Unknown subcommand ''{0}.{1}''", nsName, mem.member));
                    }else{
                        if(spec.privileged && !privileged){
                            diagnostics.add(TsDiagnostic.warning(call.line, call.column, call.endColumn,
                                "ts.sem.privileged-only", "logicsugar.ts.diag.privileged_only",
                                "''{0}.{1}'' requires a World Processor", nsName, mem.member));
                        }
                        if(!call.incomplete && !"setrule".equals(nsName) && !"cutscene".equals(nsName)
                            && !"setmarker".equals(nsName) && !"message".equals(nsName) && !"fetch".equals(nsName)){
                            int expected = spec.inParams.length;
                            if(call.args.size() != expected){
                                diagnostics.add(TsDiagnostic.error(call.line, call.column, call.endColumn,
                                    "ts.sem.arity-mismatch", "logicsugar.ts.diag.arity_mismatch",
                                    "''{0}.{1}'' expects {2} argument(s), got {3}",
                                    nsName, mem.member, expected, call.args.size()));
                            }
                        }
                    }
                }
                return;
            }
        }

        // Java-source object method call validation (e.g. u.isFlying(), b.configure(v), u.move(x, y))
        if(call.callee instanceof TsAst.MemberExpr mem && !mem.incomplete
            && !(mem.object instanceof TsAst.IdentExpr ns && (TsCatalog.isNamespace(ns.name) || "Math".equals(ns.name)))){
            String m = mem.member;
            MindustryJavaApi.MemberSpec spec = MindustryJavaApi.GETTER_METHOD_MAP.get(m);
            if(spec == null) spec = MindustryJavaApi.BUILDING_CONTROL_METHODS.get(m);
            if(spec == null) spec = MindustryJavaApi.UNIT_CONTROL_METHODS.get(m);
            if(spec != null && !call.incomplete && spec.arity >= 0 && call.args.size() != spec.arity){
                diagnostics.add(TsDiagnostic.error(call.line, call.column, call.endColumn,
                    "ts.sem.arity-mismatch", "logicsugar.ts.diag.arity_mismatch",
                    "''{0}'' expects {1} argument(s), got {2}", m, spec.arity, call.args.size()));
            }
            return;
        }

        // Flat function / command call
        if(call.callee instanceof TsAst.IdentExpr id){
            String fnName = id.name;
            if("unitpool".equals(fnName)){
                if(!call.incomplete){
                    if(call.args.size() < 1 || call.args.size() > 4){
                        diagnostics.add(TsDiagnostic.error(call.line, call.column, call.endColumn,
                            "ts.sem.arity-mismatch", "logicsugar.ts.diag.arity_mismatch",
                            "''unitpool'' expects 1 to 4 argument(s), got {0}", call.args.size()));
                    }else{
                        TsAst.Expr a0 = call.args.get(0);
                        boolean validSize = false;
                        if(a0 instanceof TsAst.NumberLit n){
                            try{ validSize = Integer.parseInt(n.raw.replace("_", "")) >= 1; }catch(NumberFormatException ignored){}
                        }
                        if(!validSize){
                            diagnostics.add(TsDiagnostic.error(a0.line, a0.column, a0.endColumn,
                                "ts.sem.unitpool-size", "logicsugar.ts.diag.unitpool_size",
                                "unitpool size must be a positive integer (>= 1)"));
                        }
                        boolean seenKind = false, seenTable = false, seenDispatch = false;
                        for(int ai = 1; ai < call.args.size(); ai++){
                            TsAst.Expr optExpr = call.args.get(ai);
                            String optVal = (optExpr instanceof TsAst.StringLit sl) ? sl.value : null;
                            if("unit".equals(optVal) || "value".equals(optVal)){
                                if(seenKind){
                                    diagnostics.add(TsDiagnostic.error(optExpr.line, optExpr.column, optExpr.endColumn,
                                        "ts.sem.unitpool-option", "logicsugar.ts.diag.compile_error",
                                        "{0}", "duplicate unitpool kind option '" + optVal + "'"));
                                }
                                seenKind = true;
                            }else if("raw".equals(optVal) || "bounds".equals(optVal)){
                                if(seenTable){
                                    diagnostics.add(TsDiagnostic.error(optExpr.line, optExpr.column, optExpr.endColumn,
                                        "ts.sem.unitpool-option", "logicsugar.ts.diag.compile_error",
                                        "{0}", "duplicate unitpool table option '" + optVal + "'"));
                                }
                                seenTable = true;
                            }else if("sub".equals(optVal) || "inline".equals(optVal)){
                                if(seenDispatch){
                                    diagnostics.add(TsDiagnostic.error(optExpr.line, optExpr.column, optExpr.endColumn,
                                        "ts.sem.unitpool-option", "logicsugar.ts.diag.compile_error",
                                        "{0}", "duplicate unitpool dispatch option '" + optVal + "'"));
                                }
                                seenDispatch = true;
                            }else{
                                diagnostics.add(TsDiagnostic.error(optExpr.line, optExpr.column, optExpr.endColumn,
                                    "ts.sem.unitpool-option", "logicsugar.ts.diag.compile_error",
                                    "{0}", "invalid unitpool option (expected \"unit\" | \"value\" | \"raw\" | \"bounds\" | \"sub\" | \"inline\")"));
                            }
                        }
                    }
                }
                return;
            }
            if("flaglayout".equals(fnName)){
                if(!call.incomplete){
                    if(call.args.size() != 1 || !(call.args.get(0) instanceof TsAst.StringLit sl)){
                        diagnostics.add(TsDiagnostic.error(call.line, call.column, call.endColumn,
                            "ts.sem.flaglayout-spec", "logicsugar.ts.diag.flaglayout_spec",
                            "flaglayout expects a specification string (e.g. 'owner:16, slot:6, state:4')"));
                    }else{
                        try{
                            logicsugar.assist.expr.UnitPoolRegistry.parseFlagLayout("layout", sl.value);
                        }catch(IllegalArgumentException ex){
                            diagnostics.add(TsDiagnostic.error(sl.line, sl.column, sl.endColumn,
                                "ts.sem.flaglayout-spec", "logicsugar.ts.diag.flaglayout_spec",
                                ex.getMessage()));
                        }
                    }
                }
                return;
            }
            if("jump".equals(fnName)){
                if(!call.incomplete && (call.args.isEmpty() || call.args.size() > 2)){
                    diagnostics.add(TsDiagnostic.error(call.line, call.column, call.endColumn,
                        "ts.sem.arity-mismatch", "logicsugar.ts.diag.arity_mismatch",
                        "''{0}'' expects 1 to 2 argument(s), got {1}", "jump", call.args.size()));
                }else if(!call.args.isEmpty()){
                    TsAst.Expr targetArg = call.args.get(0);
                    if(targetArg instanceof TsAst.IdentExpr tid){
                        validateJumpTarget(tid.name, tid.line, tid.column, tid.endColumn);
                    }else if(!(targetArg instanceof TsAst.NumberLit)){
                        diagnostics.add(TsDiagnostic.error(targetArg.line, targetArg.column, targetArg.endColumn,
                            "ts.parse.goto-target", "logicsugar.ts.err.goto_target",
                            "Expected label name or line index in ''jump''"));
                    }

                }
                return;
            }
            TsCatalog.FunctionSpec builtin = TsCatalog.FUNCTIONS.get(fnName);
            if(builtin != null){
                if(builtin.privileged && !privileged){
                    diagnostics.add(TsDiagnostic.warning(call.line, call.column, call.endColumn,
                        "ts.sem.privileged-only", "logicsugar.ts.diag.privileged_only",
                        "''{0}'' requires a World Processor", fnName));
                }
                if(!call.incomplete && !"shared".equals(fnName) && !"workers".equals(fnName) && !"asynccall".equals(fnName) && !"__await".equals(fnName)){
                    int maxExpected = builtin.inParams.length;
                    int minExpected = maxExpected;
                    while(minExpected > 0 && builtin.inParams[minExpected - 1].endsWith("?")) minExpected--;
                    if(call.args.size() < minExpected || call.args.size() > maxExpected){
                        diagnostics.add(TsDiagnostic.error(call.line, call.column, call.endColumn,
                            "ts.sem.arity-mismatch", "logicsugar.ts.diag.arity_mismatch",
                            "''{0}'' expects {1} argument(s), got {2}",
                            fnName, maxExpected, call.args.size()));
                    }
                }
                return;
            }
            // User-defined function in current file
            TsScopeIndex.Symbol userFn = scope.getFunction(fnName);
            if(userFn != null){
                if(funcDepth > 0 && currentFuncScope != null && !currentFuncScope.isEmpty()){
                    funcCalls.computeIfAbsent(currentFuncScope, k -> new java.util.ArrayList<>())
                        .add(new CallSite(fnName, call.line, call.column, call.endColumn));
                }
                if(!call.incomplete && userFn.arity >= 0 && call.args.size() != userFn.arity){
                    diagnostics.add(TsDiagnostic.error(call.line, call.column, call.endColumn,
                        "ts.sem.arity-mismatch", "logicsugar.ts.diag.arity_mismatch",
                        "''{0}'' expects {1} argument(s), got {2}",
                        fnName, userFn.arity, call.args.size()));
                }
                return;
            }
            // Library function
            if(libraryArity != null && libraryArity.containsKey(fnName)){
                int expected = libraryArity.get(fnName);
                if(!call.incomplete && expected >= 0 && call.args.size() != expected){
                    diagnostics.add(TsDiagnostic.error(call.line, call.column, call.endColumn,
                        "ts.sem.arity-mismatch", "logicsugar.ts.diag.arity_mismatch",
                        "Library function ''{0}'' expects {1} argument(s), got {2}",
                        fnName, expected, call.args.size()));
                }
            }
        }
    }

    private void validateJumpTarget(String labelName, int line, int col, int endCol){
        if(scope == null || labelName == null || labelName.isEmpty()) return;
        TsScopeIndex.LabelInfo info = scope.getLabelInScope(currentFuncScope, labelName);
        if(info == null){
            if(scope.hasLabelInAnyScope(labelName)){
                diagnostics.add(TsDiagnostic.error(line, col, endCol,
                    "ts.check.jump-cross-func", "logicsugar.ts.err.jump_cross_func",
                    "Cannot jump across function boundary to label ''{0}''", labelName));
            }else{
                diagnostics.add(TsDiagnostic.error(line, col, endCol,
                    "ts.check.unknown-label", "logicsugar.ts.err.unknown_label",
                    "Unknown jump label ''{0}''", labelName));
            }
            return;
        }
        // Disallow jumping into or out of pfor / worker concurrency blocks
        if(!currentIsolatedRegion.equals(info.isolatedRegion)){
            diagnostics.add(TsDiagnostic.error(line, col, endCol,
                "ts.check.jump-cross-region", "logicsugar.ts.err.jump_cross_region",
                "Cannot jump across pfor/worker concurrency boundary to label ''{0}''", labelName));
            return;
        }
        // Allow jumping OUT of for/unitfor (like labeled break), but forbid jumping INTO them
        // (which would bypass loop init / unit claim state machines)
        if(info.loopStack.size() > currentLoopStack.size()){
            diagnostics.add(TsDiagnostic.error(line, col, endCol,
                "ts.check.jump-into-loop", "logicsugar.ts.err.jump_into_loop",
                "Cannot jump into the middle of a for/unitfor loop (label ''{0}'')", labelName));
            return;
        }
        for(int i = 0; i < info.loopStack.size(); i++){
            if(!info.loopStack.get(i).equals(currentLoopStack.get(i))){
                diagnostics.add(TsDiagnostic.error(line, col, endCol,
                    "ts.check.jump-into-loop", "logicsugar.ts.err.jump_into_loop",
                    "Cannot jump into another for/unitfor loop (label ''{0}'')", labelName));
                return;
            }
        }
    }

    private void checkReservedName(String name, int line, int col, int endCol){
        if(TsCatalog.isReservedIdentifier(name)){
            diagnostics.add(TsDiagnostic.error(line, col, endCol,
                "ts.sem.reserved-ident", "logicsugar.ts.diag.reserved_ident",
                "Identifier ''{0}'' uses a LogicSugar reserved prefix (__ls_* or _0.._9)", name));
        }
    }

    /** `.type` is a content object (e.g. @switch), never a display string; comparing it
     *  with a string literal silently evaluates constant false/true at runtime. */
    private void checkTypeStringComparison(TsAst.BinaryExpr bin){
        if(bin.opKind != TsTokenBuffer.EQ && bin.opKind != TsTokenBuffer.NEQ
            && bin.opKind != TsTokenBuffer.STRICT_EQ && bin.opKind != TsTokenBuffer.STRICT_NEQ) return;
        TsAst.MemberExpr member = null;
        TsAst.StringLit literal = null;
        if(bin.left instanceof TsAst.MemberExpr m && bin.right instanceof TsAst.StringLit s){
            member = m;
            literal = s;
        }else if(bin.right instanceof TsAst.MemberExpr m && bin.left instanceof TsAst.StringLit s){
            member = m;
            literal = s;
        }
        if(member == null || !"type".equals(member.member)) return;
        diagnostics.add(TsDiagnostic.warning(bin.line, bin.column, bin.endColumn,
            "ts.sem.type-string-compare", "logicsugar.ts.diag.type_string_compare",
            "Comparing ''.type'' with the string ''{0}'' never matches; use a content constant such as @switch",
            literal.value));
    }

    private void checkTypeCompat(String expected, String actual, TsAst.Expr expr){
        if(expected == null || actual == null || "any".equals(expected) || "any".equals(actual)) return;
        if(expected.equals(actual)) return;
        // Mindustry allows boolean <-> number seamlessly (0/1)
        if(("number".equals(expected) && "boolean".equals(actual))
            || ("boolean".equals(expected) && "number".equals(actual))){
            return;
        }
        if(("content".equals(expected) && "UnitType".equals(actual))
            || ("UnitType".equals(expected) && "content".equals(actual))){
            return;
        }
        diagnostics.add(TsDiagnostic.warning(expr.line, expr.column, expr.endColumn,
            "ts.type.mismatch", "logicsugar.ts.diag.type_mismatch",
            "Type ''{0}'' may not be assignable to ''{1}''", actual, expected));
    }
}

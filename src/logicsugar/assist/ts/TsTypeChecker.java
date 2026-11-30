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

    private int loopDepth = 0;
    private int switchDepth = 0;
    private int funcDepth = 0;
    private int structuredDepth = 0;
    private boolean currentFuncVoid = false;

    private TsTypeChecker(TsScopeIndex scope, List<TsDiagnostic> diagnostics, boolean privileged,
                          Map<String, Integer> libraryArity){
        this.scope = scope;
        this.diagnostics = diagnostics;
        this.privileged = privileged;
        this.libraryArity = libraryArity;
    }

    public static void check(TsAst.Program program, TsScopeIndex scope, List<TsDiagnostic> diagnostics,
                             boolean privileged, Map<String, Integer> libraryArity){
        if(program == null || diagnostics == null) return;
        TsTypeChecker checker = new TsTypeChecker(scope, diagnostics, privileged, libraryArity);
        for(TsAst.Stmt st : program.statements){
            checker.checkStmt(st);
        }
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
            loopDepth = 0;
            switchDepth = 0;
            currentFuncVoid = fn.returnType != null && !fn.returnType.missing && "void".equals(fn.returnType.name);
            funcDepth++;
            structuredDepth++;
            if(fn.body != null) checkStmt(fn.body);
            structuredDepth--;
            funcDepth--;
            loopDepth = prevLoop;
            switchDepth = prevSwitch;
            currentFuncVoid = prevVoid;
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
            loopDepth++;
            structuredDepth++;
            checkStmt(fs.body);
            structuredDepth--;
            loopDepth--;
            return;
        }

        if(st instanceof TsAst.PForStmt pf){
            checkExpr(pf.startExpr);
            checkExpr(pf.endExpr);
            checkExpr(pf.poolExpr);
            loopDepth++;
            checkStmt(pf.body);
            loopDepth--;
            return;
        }
        if(st instanceof TsAst.WorkerBlockStmt wb){
            checkStmt(wb.body);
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
            loopDepth++;
            structuredDepth++;
            checkStmt(ufs.body);
            structuredDepth--;
            loopDepth--;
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
            }
            return;
        }

        // Flat function / command call
        if(call.callee instanceof TsAst.IdentExpr id){
            String fnName = id.name;
            TsCatalog.FunctionSpec builtin = TsCatalog.FUNCTIONS.get(fnName);
            if(builtin != null){
                if(builtin.privileged && !privileged){
                    diagnostics.add(TsDiagnostic.warning(call.line, call.column, call.endColumn,
                        "ts.sem.privileged-only", "logicsugar.ts.diag.privileged_only",
                        "''{0}'' requires a World Processor", fnName));
                }
                if(!call.incomplete && !"shared".equals(fnName) && !"workers".equals(fnName) && !"asynccall".equals(fnName) && !"__await".equals(fnName)){
                    int expected = builtin.inParams.length;
                    if(call.args.size() != expected){
                        diagnostics.add(TsDiagnostic.error(call.line, call.column, call.endColumn,
                            "ts.sem.arity-mismatch", "logicsugar.ts.diag.arity_mismatch",
                            "''{0}'' expects {1} argument(s), got {2}",
                            fnName, expected, call.args.size()));
                    }
                }
                return;
            }
            // User-defined function in current file
            TsScopeIndex.Symbol userFn = scope.getFunction(fnName);
            if(userFn != null){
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

    private void checkReservedName(String name, int line, int col, int endCol){
        if(TsCatalog.isReservedIdentifier(name)){
            diagnostics.add(TsDiagnostic.error(line, col, endCol,
                "ts.sem.reserved-ident", "logicsugar.ts.diag.reserved_ident",
                "Identifier ''{0}'' uses a LogicSugar reserved prefix (__ls_* or _0.._9)", name));
        }
    }

    private void checkTypeCompat(String expected, String actual, TsAst.Expr expr){
        if(expected == null || actual == null || "any".equals(expected) || "any".equals(actual)) return;
        if(expected.equals(actual)) return;
        // Mindustry allows boolean <-> number seamlessly (0/1)
        if(("number".equals(expected) && "boolean".equals(actual))
            || ("boolean".equals(expected) && "number".equals(actual))){
            return;
        }
        diagnostics.add(TsDiagnostic.warning(expr.line, expr.column, expr.endColumn,
            "ts.type.mismatch", "logicsugar.ts.diag.type_mismatch",
            "Type ''{0}'' may not be assignable to ''{1}''", actual, expected));
    }
}

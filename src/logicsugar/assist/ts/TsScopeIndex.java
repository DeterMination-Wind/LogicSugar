package logicsugar.assist.ts;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Lexical symbol table and lightweight type index collected from a {@link TsAst.Program}.
 * Shared by {@link TsTypeChecker} and {@link TsCompletionEngine}.
 */
public final class TsScopeIndex{
    public enum SymbolKind{
        VAR,
        CONST,
        PARAM,
        FUNC
    }

    public static final class Symbol{
        public final String name;
        public final SymbolKind kind;
        public final String typeName;
        public final int line;
        public final int arity;       // for FUNC, else -1
        public final String signature; // for FUNC, e.g. "(a: number, b: number): number"

        public Symbol(String name, SymbolKind kind, String typeName, int line, int arity, String signature){
            this.name = name;
            this.kind = kind;
            this.typeName = typeName == null || typeName.isEmpty() ? "any" : typeName;
            this.line = line;
            this.arity = arity;
            this.signature = signature == null ? "" : signature;
        }
    }

    public static final class LabelInfo{
        public final String name;
        public final String funcScope;       // "" for top-level, else function name
        public final String isolatedRegion;  // e.g. "" or "pfor:1" / "worker:2"
        public final List<String> loopStack; // enclosing for/unitfor IDs
        public final int line;
        public final int column;
        public final int endColumn;

        public LabelInfo(String name, String funcScope, String isolatedRegion, List<String> loopStack,
                         int line, int column, int endColumn){
            this.name = name;
            this.funcScope = funcScope;
            this.isolatedRegion = isolatedRegion;
            this.loopStack = Collections.unmodifiableList(new ArrayList<>(loopStack));
            this.line = line;
            this.column = column;
            this.endColumn = endColumn;
        }
    }

    private final Map<String, Symbol> variables = new LinkedHashMap<>();
    private final Map<String, Symbol> functions = new LinkedHashMap<>();
    private final Map<String, Integer> labels = new LinkedHashMap<>();
    private final Map<String, LabelInfo> scopedLabels = new LinkedHashMap<>();
    private final List<LabelInfo> duplicateLabels = new ArrayList<>();
    private String curFuncScope = "";
    private String curIsolatedRegion = "";
    private final List<String> curLoopStack = new ArrayList<>();
    private int regionSeq = 0;

    public static TsScopeIndex build(TsAst.Program program){
        TsScopeIndex index = new TsScopeIndex();
        if(program != null){
            index.collectBlock(program.statements);
        }
        return index;
    }

    private void collectBlock(List<TsAst.Stmt> stmts){
        if(stmts == null) return;
        for(TsAst.Stmt st : stmts){
            collectStmt(st);
        }
    }

    private void collectStmt(TsAst.Stmt st){
        if(st == null) return;
        if(st instanceof TsAst.VarDeclStmt vd){
            String t = vd.type != null && !vd.type.missing ? normalizeType(vd.type.name) : inferExprType(vd.init);
            putVarIfAbsent(vd.name, new Symbol(vd.name,
                vd.isConst ? SymbolKind.CONST : SymbolKind.VAR, t, vd.line, -1, ""));
        }else if(st instanceof TsAst.DestructureDeclStmt dd){
            for(String target : dd.targets){
                if(target != null && !target.isEmpty() && !"_".equals(target)){
                    putVarIfAbsent(target, new Symbol(target,
                        dd.isConst ? SymbolKind.CONST : SymbolKind.VAR, "any", dd.line, -1, ""));
                }
            }
        }else if(st instanceof TsAst.FuncDeclStmt fn){
            StringBuilder sig = new StringBuilder("(");
            for(int i = 0; i < fn.params.size(); i++){
                TsAst.Param p = fn.params.get(i);
                if(i > 0) sig.append(", ");
                sig.append(p.name);
                if(p.type != null && !p.type.missing){
                    sig.append(": ").append(normalizeType(p.type.name));
                }
                putVarIfAbsent(p.name, new Symbol(p.name, SymbolKind.PARAM,
                    p.type != null && !p.type.missing ? normalizeType(p.type.name) : "any", p.line, -1, ""));
            }
            sig.append(')');
            String retType = fn.returnType != null && !fn.returnType.missing ? normalizeType(fn.returnType.name) : "any";
            if(fn.returnType != null && !fn.returnType.missing){
                sig.append(": ").append(retType);
            }
            if(fn.name != null && !fn.name.isEmpty()){
                functions.put(fn.name, new Symbol(fn.name, SymbolKind.FUNC, retType, fn.line, fn.params.size(), sig.toString()));
            }
            String prevFunc = curFuncScope;
            String prevIso = curIsolatedRegion;
            List<String> prevLoops = new ArrayList<>(curLoopStack);
            curFuncScope = fn.name == null ? "" : fn.name;
            curIsolatedRegion = "";
            curLoopStack.clear();
            if(fn.body != null) collectBlock(fn.body.statements);
            curFuncScope = prevFunc;
            curIsolatedRegion = prevIso;
            curLoopStack.clear();
            curLoopStack.addAll(prevLoops);
        }else if(st instanceof TsAst.LabelStmt lbl){
            if(lbl.name != null && !lbl.name.isEmpty()){
                if(!labels.containsKey(lbl.name)) labels.put(lbl.name, lbl.line);
                String skey = curFuncScope + "::" + lbl.name;
                LabelInfo info = new LabelInfo(lbl.name, curFuncScope, curIsolatedRegion, curLoopStack,
                    lbl.line, lbl.column, lbl.endColumn);
                if(scopedLabels.containsKey(skey)){
                    duplicateLabels.add(info);
                }else{
                    scopedLabels.put(skey, info);
                }
            }
        }else if(st instanceof TsAst.BlockStmt b){
            collectBlock(b.statements);
        }else if(st instanceof TsAst.IfStmt ifs){
            if(ifs.thenBranch != null) collectBlock(ifs.thenBranch.statements);
            for(TsAst.ElseIfBranch eb : ifs.elseIfs){
                if(eb.body != null) collectBlock(eb.body.statements);
            }
            if(ifs.elseBranch != null) collectBlock(ifs.elseBranch.statements);
        }else if(st instanceof TsAst.WhileStmt ws){
            if(ws.body != null) collectBlock(ws.body.statements);
        }else if(st instanceof TsAst.ForStmt fs){
            collectStmt(fs.init);
            String loopId = "for:" + (++regionSeq);
            curLoopStack.add(loopId);
            if(fs.body != null) collectBlock(fs.body.statements);
            curLoopStack.remove(curLoopStack.size() - 1);
        }else if(st instanceof TsAst.PForStmt pf){
            putVarIfAbsent(pf.varName, new Symbol(pf.varName, SymbolKind.VAR, "number", pf.line, -1, ""));
            String prevIso = curIsolatedRegion;
            curIsolatedRegion = "pfor:" + (++regionSeq);
            collectStmt(pf.body);
            curIsolatedRegion = prevIso;
        }else if(st instanceof TsAst.WorkerBlockStmt wb){
            String prevIso = curIsolatedRegion;
            curIsolatedRegion = "worker:" + (++regionSeq);
            collectStmt(wb.body);
            curIsolatedRegion = prevIso;
        }else if(st instanceof TsAst.OffloadFuncStmt of){
            collectStmt(of.func);
        }else if(st instanceof TsAst.UnitForStmt ufs){
            putVarIfAbsent(ufs.varName, new Symbol(ufs.varName, SymbolKind.CONST, "unit", ufs.line, -1, ""));
            String loopId = "unitfor:" + (++regionSeq);
            curLoopStack.add(loopId);
            if(ufs.body != null) collectBlock(ufs.body.statements);
            curLoopStack.remove(curLoopStack.size() - 1);
        }else if(st instanceof TsAst.SwitchStmt sw){
            for(TsAst.SwitchCase sc : sw.cases){
                collectBlock(sc.body);
            }
        }else if(st instanceof TsAst.ExprStmt es && es.expr instanceof TsAst.AssignExpr ae){
            if(ae.target instanceof TsAst.IdentExpr id){
                putVarIfAbsent(id.name, new Symbol(id.name, SymbolKind.VAR, inferExprType(ae.value), ae.line, -1, ""));
            }
        }
    }

    public String inferExprType(TsAst.Expr expr){
        if(expr == null) return "any";
        if(expr instanceof TsAst.NumberLit) return "number";
        if(expr instanceof TsAst.StringLit) return "string";
        if(expr instanceof TsAst.BoolLit) return "boolean";
        if(expr instanceof TsAst.ColorLit) return "color";
        if(expr instanceof TsAst.AtIdentExpr at){
            if(TsCatalog.isDataPatchName(at.name)){
                TsCatalog.ContentEntry entry = TsCatalog.lookupContent(at.name);
                if(entry != null) return "unit".equals(entry.typeTag) ? "UnitType" : "content";
            }
            if("@unit".equals(at.name)) return "unit";
            if("@this".equals(at.name)) return "building";
            if("@thisx".equals(at.name) || "@thisy".equals(at.name) || "@counter".equals(at.name)
                || "@time".equals(at.name) || "@tick".equals(at.name) || "@links".equals(at.name)) return "number";
            return "any";
        }
        if(expr instanceof TsAst.IdentExpr id){
            Symbol s = variables.get(id.name);
            return s != null ? s.typeName : "any";
        }
        if(expr instanceof TsAst.MemberExpr mem){
            if(TsCatalog.isDataPatchName(mem.member) && TsCatalog.isSensorProperty(mem.member)) return "number";
            String ownerType = inferExprType(mem.object);
            String sub = MindustryJavaApi.resolveMemberType(ownerType, mem.member);
            if(sub != null) return normalizeType(sub);
            return "any";
        }
        if(expr instanceof TsAst.CallExpr call){
            if(call.callee instanceof TsAst.IdentExpr id){
                if("unitbind".equals(id.name) || "unitnext".equals(id.name) || "spawn".equals(id.name)) return "unit";
                if("getlink".equals(id.name)) return "building";
                if("read".equals(id.name) || "packcolor".equals(id.name)) return "number";
                if("unitpool".equals(id.name)) return "unitpool";
                if("flaglayout".equals(id.name)) return "flaglayout";
                Symbol fn = functions.get(id.name);
                if(fn != null) return fn.typeName;
            }else if(call.callee instanceof TsAst.MemberExpr mem && mem.object instanceof TsAst.IdentExpr ns){
                if("Math".equals(ns.name)) return "number";
                if("ucontrol".equals(ns.name) && "within".equals(mem.member)) return "boolean";
                if("lookup".equals(ns.name)) return "content";
                Symbol ownerSym = variables.get(ns.name);
                if(ownerSym != null){
                    if("unitpool".equals(ownerSym.typeName)){
                        if("get".equals(mem.member)) return "unit";
                        if("readFlag".equals(mem.member)) return "number";
                    }else if("flaglayout".equals(ownerSym.typeName)){
                        if("get".equals(mem.member) || "readField".equals(mem.member)
                            || "extract".equals(mem.member) || "pack".equals(mem.member)) return "number";
                    }
                }
            }
        }
        if(expr instanceof TsAst.BinaryExpr bin){
            switch(bin.opKind){
                case TsTokenBuffer.EQ:
                case TsTokenBuffer.NEQ:
                case TsTokenBuffer.STRICT_EQ:
                case TsTokenBuffer.STRICT_NEQ:
                case TsTokenBuffer.LT:
                case TsTokenBuffer.LTE:
                case TsTokenBuffer.GT:
                case TsTokenBuffer.GTE:
                case TsTokenBuffer.AND_AND:
                case TsTokenBuffer.OR_OR:
                    return "boolean";
                case TsTokenBuffer.PLUS:
                case TsTokenBuffer.MINUS:
                case TsTokenBuffer.STAR:
                case TsTokenBuffer.SLASH:
                case TsTokenBuffer.SLASH_SLASH:
                case TsTokenBuffer.PERCENT:
                case TsTokenBuffer.PERCENT_PERCENT:
                case TsTokenBuffer.POW:
                    return "number";
                default:
                    return "any";
            }
        }
        return "any";
    }

    public static String normalizeType(String raw){
        if(raw == null || raw.isEmpty()) return "any";
        switch(raw){
            case "Building": return "building";
            case "Unit": return "unit";
            case "UnitType": return "UnitType";
            case "Block":
            case "Item":
            case "Liquid":
            case "Content": return "content";
            case "Team": return "team";
            case "Color": return "color";
            case "Tile": return "Tile";
            default: return raw;
        }
    }

    public Symbol getVariable(String name){
        return variables.get(name);
    }

    public Symbol getFunction(String name){
        return functions.get(name);
    }

    public List<Symbol> allVariables(){
        return Collections.unmodifiableList(new ArrayList<>(variables.values()));
    }

    public List<Symbol> allFunctions(){
        return Collections.unmodifiableList(new ArrayList<>(functions.values()));
    }

    public boolean hasLabel(String name){
        return name != null && labels.containsKey(name);
    }

    public Map<String, Integer> allLabels(){
        return Collections.unmodifiableMap(labels);
    }

    public LabelInfo getLabelInScope(String funcScope, String name){
        if(name == null) return null;
        String fs = funcScope == null ? "" : funcScope;
        return scopedLabels.get(fs + "::" + name);
    }

    public boolean hasLabelInAnyScope(String name){
        return name != null && labels.containsKey(name);
    }

    public List<LabelInfo> duplicateLabels(){
        return Collections.unmodifiableList(duplicateLabels);
    }
    private void putVarIfAbsent(String name, Symbol sym){
        if(!variables.containsKey(name)) variables.put(name, sym);
    }

}

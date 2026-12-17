package logicsugar.assist.autocomplete;

import arc.struct.Seq;
import logicsugar.assist.VarDisplayFilter;
import logicsugar.assist.data.DataCallStatement;
import logicsugar.assist.data.DataModules;
import logicsugar.assist.data.RecordModule;
import logicsugar.assist.expr.ExprStatement;
import mindustry.logic.LExecutor;
import mindustry.logic.LStatement;
import mindustry.logic.LStatements.GetLinkStatement;
import mindustry.logic.LStatements.OperationStatement;
import mindustry.logic.LStatements.PackColorStatement;
import mindustry.logic.LStatements.ReadStatement;
import mindustry.logic.LStatements.SensorStatement;
import mindustry.logic.LStatements.SetStatement;
import mindustry.logic.LVar;
import mindustry.logic.SugarFunctions;
import mindustry.logic.SugarStatements.ArrayStatement;
import mindustry.logic.SugarStatements.BeginStatement;
import mindustry.logic.SugarStatements.BlockEndStatement;
import mindustry.logic.SugarStatements.ForBeginStatement;
import mindustry.logic.SugarStatements.FuncCallStatement;
import mindustry.logic.SugarStatements.FuncDefStatement;
import mindustry.logic.SugarStatements.MatrixStatement;
import mindustry.logic.SugarStatements.SpanStatement;
import mindustry.logic.SugarStatements.UnitBindStatement;
import mindustry.logic.SugarStatements.UnitForBeginStatement;
import mindustry.logic.SugarStatements.UnitNextStatement;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Program-wide symbol index rebuilt only when the canvas structure changes.
 *
 * <p>Collects user variables, scoped function parameters, data structure declarations
 * (array/matrix/span/record/stack/queue/deque/bitset/map/uset/list/heap/chain),
 * local & library functions, and processor-linked building names.</p>
 */
public final class ProgramSymbolIndex{
    public final Set<String> variables = new LinkedHashSet<>();
    public final Set<String> linkedBuildings = new LinkedHashSet<>();
    public final Map<String, String> declaredKinds = new LinkedHashMap<>();
    public final Map<String, List<String>> recordFields = new LinkedHashMap<>();
    public final Set<String> userFunctions = new LinkedHashSet<>();
    public final Set<String> libraryFunctions = new LinkedHashSet<>();
    private final List<FuncScope> funcScopes = new ArrayList<>();

    private static final class FuncScope{
        final int startIndex;
        final int endIndex;
        final List<String> params;

        FuncScope(int startIndex, int endIndex, List<String> params){
            this.startIndex = startIndex;
            this.endIndex = endIndex;
            this.params = params;
        }
    }

    public void clear(){
        variables.clear();
        linkedBuildings.clear();
        declaredKinds.clear();
        recordFields.clear();
        userFunctions.clear();
        libraryFunctions.clear();
        funcScopes.clear();
    }

    /** Rebuilds the symbol index from the current statement list and optional live executor. */
    public void rebuild(List<LStatement> statements, LExecutor executor){
        clear();
        if(statements != null && !statements.isEmpty()){
            declaredKinds.putAll(DataModules.declaredKinds(statements));
            StringBuilder writeBuf = new StringBuilder();
            Deque<Integer> openBeginIndices = new ArrayDeque<>();
            Deque<BeginStatement> openBegins = new ArrayDeque<>();

            for(int i = 0; i < statements.size(); i++){
                LStatement st = statements.get(i);
                if(st == null) continue;

                // Track function scopes (FuncDefStatement .. matching BlockEndStatement)
                if(st instanceof BeginStatement begin){
                    openBeginIndices.push(i);
                    openBegins.push(begin);
                }else if(st instanceof BlockEndStatement && !openBegins.isEmpty()){
                    BeginStatement begin = openBegins.pop();
                    int startIdx = openBeginIndices.pop();
                    if(begin instanceof FuncDefStatement fn){
                        List<String> ps = parseParams(fn.params);
                        if(!ps.isEmpty()){
                            funcScopes.add(new FuncScope(startIdx, i, ps));
                        }
                    }
                }

                collectFromStatement(st, writeBuf);
            }

            // Unclosed FuncDef still exposes its params until the end of the program
            while(!openBegins.isEmpty()){
                BeginStatement begin = openBegins.pop();
                int startIdx = openBeginIndices.pop();
                if(begin instanceof FuncDefStatement fn){
                    List<String> ps = parseParams(fn.params);
                    if(!ps.isEmpty()){
                        funcScopes.add(new FuncScope(startIdx, statements.size() - 1, ps));
                    }
                }
            }
        }

        // Library functions (exclude internal __ls_builtin_* helpers)
        try{
            SugarFunctions.LibraryIndex lib = SugarFunctions.library();
            if(lib != null && lib.functions != null){
                for(String name : lib.functions.keySet()){
                    if(name != null && !name.isEmpty() && !VarDisplayFilter.isSugarInternal(name)){
                        libraryFunctions.add(name);
                    }
                }
            }
        }catch(Throwable ignored){
            // Headless tests may not have initialized the library file.
        }

        // Linked buildings / live processor constants from executor.vars
        if(executor != null && executor.vars != null){
            for(LVar var : executor.vars){
                if(var == null || var.name == null || var.name.isEmpty()) continue;
                String name = var.name;
                if(name.startsWith("@") || VarDisplayFilter.isSugarInternal(name)) continue;
                if(isLiteral(name)) continue;
                if(var.constant){
                    linkedBuildings.add(name);
                }else{
                    variables.add(name);
                }
            }
        }
    }

    /** Convenience overload for Arc {@link Seq}. */
    public void rebuild(Seq<LStatement> statements, LExecutor executor){
        if(statements == null){
            rebuild((List<LStatement>)null, executor);
            return;
        }
        List<LStatement> list = new ArrayList<>(statements.size);
        for(int i = 0; i < statements.size; i++) list.add(statements.get(i));
        rebuild(list, executor);
    }

    /** Returns function parameter names visible at {@code statementIndex}, or empty list outside any function. */
    public List<String> paramsAt(int statementIndex){
        if(statementIndex < 0 || funcScopes.isEmpty()) return Collections.emptyList();
        List<String> result = null;
        for(int i = 0; i < funcScopes.size(); i++){
            FuncScope scope = funcScopes.get(i);
            if(statementIndex >= scope.startIndex && statementIndex <= scope.endIndex){
                if(result == null) result = new ArrayList<>();
                result.addAll(scope.params);
            }
        }
        return result == null ? Collections.emptyList() : result;
    }

    private void collectFromStatement(LStatement st, StringBuilder writeBuf){
        // Vanilla core write statements
        if(st instanceof SetStatement s){
            addVar(s.to);
            return;
        }
        if(st instanceof OperationStatement op){
            addVar(op.dest);
            return;
        }
        if(st instanceof SensorStatement sensor){
            addVar(sensor.to);
            return;
        }
        if(st instanceof ReadStatement read){
            addVar(read.output);
            return;
        }
        if(st instanceof GetLinkStatement link){
            addVar(link.output);
            return;
        }
        if(st instanceof PackColorStatement pack){
            addVar(pack.result);
            return;
        }

        // LogicSugar statements & declarations
        if(st instanceof ExprStatement expr){
            addExprDest(expr.dest);
            return;
        }
        if(st instanceof DataCallStatement dc){
            addVar(dc.destination);
            return;
        }
        if(st instanceof FuncDefStatement fn){
            if(isValidSymbol(fn.name)) userFunctions.add(fn.name.trim());
            for(String p : parseParams(fn.params)) addVar(p);
            return;
        }
        if(st instanceof FuncCallStatement call){
            addVar(call.result);
            return;
        }
        if(st instanceof ForBeginStatement loop){
            addVar(loop.variable);
            return;
        }
        if(st instanceof UnitForBeginStatement ufor){
            addVar(ufor.variable);
            return;
        }
        if(st instanceof UnitBindStatement ubind){
            addVar(ubind.variable);
            return;
        }
        if(st instanceof UnitNextStatement unext){
            addVar(unext.variable);
            return;
        }
        if(st instanceof ArrayStatement arr){
            if(isValidSymbol(arr.array)){
                if(!declaredKinds.containsKey(arr.array.trim())) declaredKinds.put(arr.array.trim(), "array");
                addVar(arr.array);
            }
            return;
        }
        if(st instanceof MatrixStatement mat){
            if(isValidSymbol(mat.matrix)){
                if(!declaredKinds.containsKey(mat.matrix.trim())) declaredKinds.put(mat.matrix.trim(), "matrix");
                addVar(mat.matrix);
            }
            return;
        }
        if(st instanceof SpanStatement span){
            if(isValidSymbol(span.name)){
                if(!declaredKinds.containsKey(span.name.trim())) declaredKinds.put(span.name.trim(), "span");
                addVar(span.name);
            }
            return;
        }
        if(st instanceof RecordModule.RecordStatement rec){
            if(isValidSymbol(rec.name)){
                String rname = rec.name.trim();
                declaredKinds.put(rname, "record");
                recordFields.put(rname, rec.fieldList());
                addVar(rname);
            }
            return;
        }

        // Generic fallback for other vanilla write statements (radar, uradar, ulocate, lookup, fetch, getblock, getflag, unpackcolor)
        writeBuf.setLength(0);
        try{
            st.write(writeBuf);
        }catch(Throwable ignored){
            return;
        }
        String line = writeBuf.toString().trim();
        if(line.isEmpty()) return;
        String[] tokens = line.split("\\s+");
        if(tokens.length < 2) return;
        switch(tokens[0]){
            case "radar":
            case "uradar":
                if(tokens.length >= 7) addVar(tokens[6]);
                break;
            case "ulocate":
                if(tokens.length >= 9){
                    addVar(tokens[5]);
                    addVar(tokens[6]);
                    addVar(tokens[7]);
                    addVar(tokens[8]);
                }
                break;
            case "lookup":
            case "getflag":
                if(tokens.length >= 3) addVar(tokens[2]);
                break;
            case "getblock":
                if(tokens.length >= 3) addVar(tokens[2]);
                break;
            case "fetch":
                if(tokens.length >= 3) addVar(tokens[2]);
                break;
            case "unpackcolor":
                if(tokens.length >= 5){
                    addVar(tokens[1]);
                    addVar(tokens[2]);
                    addVar(tokens[3]);
                    addVar(tokens[4]);
                }
                break;
            default:
                break;
        }
    }

    private void addExprDest(String dest){
        if(dest == null) return;
        String trimmed = dest.trim();
        if(trimmed.isEmpty() || trimmed.indexOf('[') >= 0 || trimmed.indexOf('.') >= 0) return;
        addVar(trimmed);
    }

    private void addVar(String raw){
        if(!isValidMlogVarName(raw)) return;
        String name = raw.trim();
        if(name.startsWith("@") || "~".equals(name)) return;
        if(VarDisplayFilter.isSugarInternal(name)) return;
        if(isLiteral(name)) return;
        variables.add(name);
    }

    private static List<String> parseParams(String params){
        if(params == null || params.trim().isEmpty()) return Collections.emptyList();
        String[] parts = params.split(",");
        List<String> list = new ArrayList<>(parts.length);
        for(String p : parts){
            String t = p.trim();
            if(isValidSymbol(t) && !t.startsWith("@") && !VarDisplayFilter.isSugarInternal(t)){
                list.add(t);
            }
        }
        return list;
    }

    private static boolean isValidSymbol(String raw){
        if(raw == null) return false;
        String t = raw.trim();
        if(t.isEmpty() || t.equals("~")) return false;
        char first = t.charAt(0);
        if(!(Character.isLetter(first) || first == '_')) return false;
        for(int i = 1; i < t.length(); i++){
            char c = t.charAt(i);
            if(!(Character.isLetterOrDigit(c) || c == '_')) return false;
        }
        return true;
    }

    /** Ordinary mlog variable names may contain '-' after the leading letter or '_' (e.g. my-var, unit-hp-1). */
    private static boolean isValidMlogVarName(String raw){
        if(raw == null) return false;
        String t = raw.trim();
        if(t.isEmpty() || t.equals("~")) return false;
        char first = t.charAt(0);
        if(!(Character.isLetter(first) || first == '_')) return false;
        for(int i = 1; i < t.length(); i++){
            char c = t.charAt(i);
            if(!(Character.isLetterOrDigit(c) || c == '_' || c == '-')) return false;
        }
        return true;
    }

    private static boolean isLiteral(String name){
        return "true".equals(name) || "false".equals(name) || "null".equals(name);
    }
}

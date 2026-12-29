package logicsugar.assist.ts;

import logicsugar.assist.InstructionBudget;
import mindustry.logic.SugarCompiler;
import mindustry.logic.SugarFunctions;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Two-phase TypeScript diagnostics engine:
 * <ul>
 *   <li><b>Phase A ({@link #analyzeFast})</b>: Lex + recovering parse + semantic/type checks (&lt;4ms).
 *       Produces shared {@link TsTokenBuffer}, {@link TsAst.Program}, and {@link TsScopeIndex}.</li>
 *   <li><b>Phase B ({@link #analyzeDeep})</b>: Only when Phase A has 0 errors. Lowers to Sugar source,
 *       compiles via {@link SugarCompiler}, computes {@link InstructionBudget} (or library limit),
 *       and maps any compile/budget errors back to TS lines via {@link TsSourceMap}.</li>
 * </ul>
 */
public final class TsDiagnosticsEngine{
    public static final class AnalysisContext{
        public final boolean privileged;
        public final boolean librarySession;
        public final Set<String> linkedBuildings;
        public final Set<String> libraryFunctions;
        public final Map<String, Integer> libraryArity;
        public final CodeLanguage language;

        public AnalysisContext(boolean privileged, boolean librarySession, Set<String> linkedBuildings,
                               Set<String> libraryFunctions, Map<String, Integer> libraryArity){
            this(privileged, librarySession, linkedBuildings, libraryFunctions, libraryArity, CodeLanguage.TS);
        }

        public AnalysisContext(boolean privileged, boolean librarySession, Set<String> linkedBuildings,
                               Set<String> libraryFunctions, Map<String, Integer> libraryArity, CodeLanguage language){
            this.privileged = privileged;
            this.librarySession = librarySession;
            this.linkedBuildings = linkedBuildings == null ? Collections.emptySet() : linkedBuildings;
            this.libraryFunctions = libraryFunctions == null ? Collections.emptySet() : libraryFunctions;
            this.libraryArity = libraryArity == null ? Collections.emptyMap() : libraryArity;
            this.language = language == null ? CodeLanguage.TS : language;
        }

        public static AnalysisContext simple(boolean privileged, CodeLanguage lang){
            return new AnalysisContext(privileged, false, Collections.emptySet(),
                Collections.emptySet(), Collections.emptyMap(), lang);
        }

        public static AnalysisContext simple(boolean privileged){
            return new AnalysisContext(privileged, false, Collections.emptySet(),
                Collections.emptySet(), Collections.emptyMap());
        }
    }

    public static final class CompileContext{
        public final boolean privileged;
        public final boolean librarySession;
        public final SugarCompiler.FuncMode funcMode;
        public final SugarCompiler.SwitchStrategy switchStrategy;
        public final SugarCompiler.AssertEmit assertEmit;
        public final SugarFunctions.LibraryIndex library;
        public final String libraryText;

        public CompileContext(boolean privileged, boolean librarySession,
                              SugarCompiler.FuncMode funcMode,
                              SugarCompiler.SwitchStrategy switchStrategy,
                              SugarCompiler.AssertEmit assertEmit,
                              SugarFunctions.LibraryIndex library,
                              String libraryText){
            this.privileged = privileged;
            this.librarySession = librarySession;
            this.funcMode = funcMode == null ? SugarCompiler.FuncMode.normal : funcMode;
            this.switchStrategy = switchStrategy == null ? SugarCompiler.SwitchStrategy.auto : switchStrategy;
            this.assertEmit = assertEmit == null ? SugarCompiler.AssertEmit.strip : assertEmit;
            this.library = library;
            this.libraryText = libraryText;
        }

        public static CompileContext defaults(boolean privileged, boolean librarySession){
            return new CompileContext(privileged, librarySession,
                SugarCompiler.currentMode(), SugarCompiler.currentStrategy(),
                SugarCompiler.currentAssertEmit(), null, null);
        }
    }

    public static final class FastResult{
        public final long version;
        public final String source;
        public final TsTokenBuffer tokens;
        public final TsAst.Program ast;
        public final TsScopeIndex scopeIndex;
        public final List<TsDiagnostic> diagnostics;
        public final int errorCount;
        public final int warningCount;

        public FastResult(long version, String source, TsTokenBuffer tokens, TsAst.Program ast,
                          TsScopeIndex scopeIndex, List<TsDiagnostic> diagnostics){
            this.version = version;
            this.source = source;
            this.tokens = tokens;
            this.ast = ast;
            this.scopeIndex = scopeIndex;
            this.diagnostics = Collections.unmodifiableList(diagnostics);
            int errs = 0, warns = 0;
            for(TsDiagnostic d : diagnostics){
                if(d.severity == TsDiagnostic.Severity.ERROR) errs++;
                else if(d.severity == TsDiagnostic.Severity.WARNING) warns++;
            }
            this.errorCount = errs;
            this.warningCount = warns;
        }

        public boolean hasErrors(){
            return errorCount > 0;
        }
    }

    public static final class DeepResult{
        public final long version;
        public final String sugarCode;
        public final java.util.Map<Integer, String> labelNamesByIndex;
        public final String compiledMlog;
        public final int instructionCount;
        public final int instructionLimit;
        public final boolean overBudget;
        public final TsSourceMap sourceMap;
        public final List<TsDiagnostic> allDiagnostics;
        public final int errorCount;
        public final int warningCount;

        public DeepResult(long version, String sugarCode, String compiledMlog, int instructionCount,
                          int instructionLimit, boolean overBudget, TsSourceMap sourceMap,
                          List<TsDiagnostic> allDiagnostics){
            this(version, sugarCode, compiledMlog, instructionCount, instructionLimit, overBudget, sourceMap, allDiagnostics, null);
        }

        public DeepResult(long version, String sugarCode, String compiledMlog, int instructionCount,
                          int instructionLimit, boolean overBudget, TsSourceMap sourceMap,
                          List<TsDiagnostic> allDiagnostics, java.util.Map<Integer, String> labelNamesByIndex){
            this.version = version;
            this.sugarCode = sugarCode;
            this.labelNamesByIndex = labelNamesByIndex == null
                ? java.util.Collections.<Integer, String>emptyMap()
                : labelNamesByIndex;
            this.compiledMlog = compiledMlog;
            this.instructionCount = instructionCount;
            this.instructionLimit = instructionLimit;
            this.overBudget = overBudget;
            this.sourceMap = sourceMap;
            this.allDiagnostics = Collections.unmodifiableList(allDiagnostics);
            int errs = 0, warns = 0;
            for(TsDiagnostic d : allDiagnostics){
                if(d.severity == TsDiagnostic.Severity.ERROR) errs++;
                else if(d.severity == TsDiagnostic.Severity.WARNING) warns++;
            }
            this.errorCount = errs;
            this.warningCount = warns;
        }

        public boolean canSave(){
            return errorCount == 0 && !overBudget;
        }
    }

    private TsDiagnosticsEngine(){}

    public static FastResult analyzeFast(String source, long version, AnalysisContext ctx, TsTokenBuffer reuseBuffer){
        String src = source == null ? "" : source;
        TsTokenBuffer buf = reuseBuffer != null ? reuseBuffer : new TsTokenBuffer();
        List<TsDiagnostic> diags = new ArrayList<>();
        CodeLanguage lang = ctx != null ? ctx.language : CodeLanguage.TS;
        TsLexer.lexInto(src, buf, diags, lang);
        TsAst.Program ast = TsParser.parse(buf, diags, lang);
        TsScopeIndex scope = TsScopeIndex.build(ast);
        boolean priv = ctx != null && ctx.privileged;
        Map<String, Integer> libArity = ctx != null ? ctx.libraryArity : Collections.emptyMap();
        TsTypeChecker.check(ast, scope, diags, priv, libArity, lang);
        warnTrailingComments(buf, diags);
        return new FastResult(version, src, buf, ast, scope, diags);
    }

    /**
     * Emits a warning for inline/trailing comments that share a line with preceding code tokens.
     * Mindustry mlog and LogicSugar comment cards only preserve standalone full-line comments, so
     * trailing comments are dropped on save or switch to Blocks mode.
     */
    private static void warnTrailingComments(TsTokenBuffer buf, List<TsDiagnostic> diags){
        if(buf == null || buf.count <= 0) return;
        int lastCodeLine = -1;
        for(int i = 0; i < buf.count; i++){
            int kind = buf.kinds[i];
            int start = buf.starts[i];
            int end = buf.ends[i];
            int startLine = buf.lineOf(start);
            if(kind == TsTokenBuffer.COMMENT){
                if(startLine == lastCodeLine){
                    int col = buf.colOf(start);
                    int endCol = Math.max(col + 1, col + Math.max(1, end - start));
                    diags.add(TsDiagnostic.warning(
                        startLine, col, endCol,
                        "ts.comment.trailing",
                        "logicsugar.ts.diag.trailing_comment",
                        "Trailing comments after code are not saved; place comments on their own line."
                    ));
                }
            }else{
                int endOff = end > start ? end - 1 : start;
                lastCodeLine = buf.lineOf(endOff);
            }
        }
    }

    public static DeepResult analyzeDeep(FastResult fast, CompileContext ctx){
        List<TsDiagnostic> all = new ArrayList<>(fast.diagnostics);
        int limit = (ctx != null && ctx.librarySession)
            ? SugarFunctions.libraryInstructionLimit
            : InstructionBudget.vanillaLimit();

        if(fast.hasErrors()){
            return new DeepResult(fast.version, null, null, -1, limit, false, new TsSourceMap(), all);
        }

        TsToSugar.Result lowered = TsToSugar.lower(fast.ast, all);
        boolean hasLowerErrors = false;
        for(TsDiagnostic d : all){
            if(d.severity == TsDiagnostic.Severity.ERROR){
                hasLowerErrors = true;
                break;
            }
        }
        if(hasLowerErrors){
            return new DeepResult(fast.version, null, null, -1, limit, false, lowered.sourceMap, all);
        }

        String sugar = lowered.sugarCode;
        if(ctx != null && ctx.librarySession){
            int stmts = SugarCompiler.emittedInstructionCount(sugar);
            boolean over = stmts > limit;
            if(over){
                all.add(TsDiagnostic.error(1, 1, 2, "ts.budget.over-library-limit",
                    "logicsugar.ts.diag.over_budget",
                    "Library exceeds statement limit ({0} / {1})", stmts, limit));
            }
            return new DeepResult(fast.version, sugar, null, stmts, limit, over, lowered.sourceMap, all, lowered.labelNamesByIndex);
        }

        // Processor program: compile via SugarCompiler to verify vanilla compatibility & 1000 instruction cap
        try{
            SugarCompiler.FuncMode fm = ctx != null ? ctx.funcMode : SugarCompiler.FuncMode.normal;
            SugarCompiler.SwitchStrategy ss = ctx != null ? ctx.switchStrategy : SugarCompiler.SwitchStrategy.auto;
            SugarCompiler.AssertEmit ae = ctx != null ? ctx.assertEmit : SugarCompiler.AssertEmit.strip;
            SugarFunctions.LibraryIndex lib = ctx != null ? ctx.library : null;
            String libText = ctx != null ? ctx.libraryText : null;
            boolean priv = ctx != null && ctx.privileged;

            String compiled = SugarCompiler.compile(sugar, fm, lib, libText, ss, ae, priv, false);
            int count = SugarCompiler.emittedInstructionCount(compiled);
            int sugarCount = Math.max(1, SugarCompiler.emittedInstructionCount(sugar));
            lowered.sourceMap.bindMlogCount(sugarCount, count);
            boolean over = count > limit;
            if(over){
                all.add(TsDiagnostic.error(1, 1, 2, "ts.budget.over-limit",
                    "logicsugar.ts.diag.over_budget",
                    "Compiled mlog exceeds vanilla limit ({0} / {1} instructions)", count, limit));
            }
            return new DeepResult(fast.version, sugar, compiled, count, limit, over, lowered.sourceMap, all, lowered.labelNamesByIndex);
        }catch(RuntimeException ex){
            String msg = ex.getMessage() == null ? "Compile error" : ex.getMessage();
            int errLine = extractTsLineFromCompilerError(msg, lowered.sourceMap);
            all.add(TsDiagnostic.error(errLine, 1, 2, "ts.compile.error",
                "logicsugar.ts.diag.compile_error", "{0}", msg));
            int rawLines = SugarCompiler.emittedInstructionCount(sugar);
            return new DeepResult(fast.version, sugar, null, rawLines, limit, rawLines > limit, lowered.sourceMap, all);
        }
    }

    private static int extractTsLineFromCompilerError(String msg, TsSourceMap map){
        if(msg == null || map == null) return 1;
        String lower = msg.toLowerCase();
        // SugarFunctions / SugarMultiThread format 0-based statement indices as:
        // "at statement <idx>", "(outer statement <idx>)", or "(statement <idx>)".
        String[] stmtMarkers = {"at statement ", "(outer statement ", "(statement "};
        for(String marker : stmtMarkers){
            int stmtIdx = lower.indexOf(marker);
            if(stmtIdx >= 0){
                int p = stmtIdx + marker.length();
                int val = 0;
                boolean any = false;
                while(p < msg.length() && Character.isDigit(msg.charAt(p))){
                    val = val * 10 + (msg.charAt(p) - '0');
                    any = true;
                    p++;
                }
                if(any && val >= 0){
                    return map.tsLineForSugarIndex(val);
                }
            }
        }
        // SugarCompiler often prefixes errors with "Line N:" or "line N" (1-based)
        int idx = lower.indexOf("line ");
        if(idx >= 0){
            int p = idx + 5;
            int val = 0;
            boolean any = false;
            while(p < msg.length() && Character.isDigit(msg.charAt(p))){
                val = val * 10 + (msg.charAt(p) - '0');
                any = true;
                p++;
            }
            if(any && val > 0){
                return map.tsLineForSugarIndex(val - 1);
            }
        }
        return 1;
    }
}

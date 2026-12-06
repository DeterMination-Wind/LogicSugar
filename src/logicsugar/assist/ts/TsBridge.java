package logicsugar.assist.ts;

/**
 * Single public facade for the LogicSugar TypeScript editor backend.
 * Used by {@code SugarLogicDialog}, {@code TsCodeEditorView}, and headless tests.
 */
public final class TsBridge{
    private TsBridge(){}

    /** Converts LogicSugar source (from SugarCanvas.save() or openingSource) into formatted TS. */
    public static SugarToTs.EmitResult sugarToTs(String sugarCode, boolean privileged){
        return SugarToTs.emit(sugarCode, privileged, CodeLanguage.TS);
    }

    public static SugarToTs.EmitResult sugarToCode(String sugarCode, boolean privileged, CodeLanguage lang){
        return SugarToTs.emit(sugarCode, privileged, lang, null);
    }

    public static SugarToTs.EmitResult sugarToCode(String sugarCode, boolean privileged, CodeLanguage lang,
                                                   java.util.Map<Integer, String> customLabelNames){
        return SugarToTs.emit(sugarCode, privileged, lang, customLabelNames);
    }

    /** Phase A + lowering to Sugar source without running SugarCompiler. */
    public static TsToSugar.Result tsToSugar(String tsCode, TsDiagnosticsEngine.AnalysisContext ctx){
        TsDiagnosticsEngine.FastResult fast = TsDiagnosticsEngine.analyzeFast(tsCode, 1L, ctx, null);
        if(fast.hasErrors()){
            return new TsToSugar.Result(null, new TsSourceMap(), fast.diagnostics);
        }
        return TsToSugar.lower(fast.ast, new java.util.ArrayList<>(fast.diagnostics));
    }

    /** Full Phase A + Phase B compile (TS -> Sugar -> Vanilla mlog + InstructionBudget). */
    public static TsDiagnosticsEngine.DeepResult compile(String tsCode,
                                                         TsDiagnosticsEngine.AnalysisContext aCtx,
                                                         TsDiagnosticsEngine.CompileContext cCtx){
        TsDiagnosticsEngine.FastResult fast = TsDiagnosticsEngine.analyzeFast(tsCode, 1L, aCtx, null);
        return TsDiagnosticsEngine.analyzeDeep(fast, cCtx);
    }

    /**
     * Formats TS source via round-trip through SugarToTs when syntactically valid;
     * falls back to clean brace-based re-indentation if there are syntax errors so code is never lost.
     */
    public static String format(String tsCode, boolean privileged){
        return format(tsCode, privileged, CodeLanguage.TS);
    }

    public static String format(String tsCode, boolean privileged, CodeLanguage lang){
        if(lang == CodeLanguage.PYTHON){
            if(tsCode == null || tsCode.isEmpty()) return "";
            String[] ls = tsCode.split("\\r?\\n", -1);
            StringBuilder py = new StringBuilder(tsCode.length());
            for(int i = 0; i < ls.length; i++){
                if(i > 0) py.append('\n');
                py.append(ls[i].replaceAll("\\s+$", ""));
            }
            return py.toString();
        }
        if(tsCode == null || tsCode.isEmpty()) return "";
        String[] lines = tsCode.split("\\r?\\n", -1);
        StringBuilder out = new StringBuilder(tsCode.length() + 16);
        int indent = 0;
        for(int i = 0; i < lines.length; i++){
            String trimmed = lines[i].trim();
            if(trimmed.isEmpty()){
                if(i > 0) out.append('\n');
                continue;
            }
            if(trimmed.startsWith("}") || trimmed.startsWith("case ") || trimmed.startsWith("default:")){
                indent = Math.max(0, indent - 1);
            }
            if(i > 0) out.append('\n');
            for(int k = 0; k < indent; k++) out.append("  ");
            out.append(trimmed);
            if(trimmed.endsWith("{") || trimmed.startsWith("case ") || trimmed.startsWith("default:")){
                indent++;
            }
        }
        return out.toString();
    }
}

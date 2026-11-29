package logicsugar.assist.ts;

import logicsugar.assist.L10n;

/**
 * Unified diagnostic record shared across lexer, parser, semantic/type checker,
 * Phase B SugarCompiler/MlogLint/InstructionBudget integration, and editor UI.
 */
public final class TsDiagnostic{
    public enum Severity{
        ERROR,
        WARNING,
        INFO
    }

    /** 1-based line number. */
    public final int line;
    /** 1-based inclusive start column. */
    public final int column;
    /** 1-based exclusive end column (always >= column + 1). */
    public final int endColumn;
    public final Severity severity;
    /** Stable machine-readable diagnostic code (e.g. "ts.lex.unclosed-string"). */
    public final String code;
    /** Localization bundle key (e.g. "logicsugar.ts.diag.unclosed_string"). */
    public final String bundleKey;
    /** Rendered human-readable message. */
    public final String message;

    public TsDiagnostic(int line, int column, int endColumn, Severity severity,
                        String code, String bundleKey, String message){
        this.line = Math.max(1, line);
        this.column = Math.max(1, column);
        this.endColumn = Math.max(this.column + 1, endColumn);
        this.severity = severity == null ? Severity.ERROR : severity;
        this.code = code == null ? "" : code;
        this.bundleKey = bundleKey == null ? "" : bundleKey;
        this.message = message == null ? "" : message;
    }

    public static TsDiagnostic error(int line, int column, int endColumn,
                                     String code, String bundleKey, String fallback, Object... args){
        return new TsDiagnostic(line, column, endColumn, Severity.ERROR,
            code, bundleKey, L10n.text(bundleKey, fallback, args));
    }

    public static TsDiagnostic warning(int line, int column, int endColumn,
                                       String code, String bundleKey, String fallback, Object... args){
        return new TsDiagnostic(line, column, endColumn, Severity.WARNING,
            code, bundleKey, L10n.text(bundleKey, fallback, args));
    }

    public static TsDiagnostic info(int line, int column, int endColumn,
                                    String code, String bundleKey, String fallback, Object... args){
        return new TsDiagnostic(line, column, endColumn, Severity.INFO,
            code, bundleKey, L10n.text(bundleKey, fallback, args));
    }

    @Override
    public String toString(){
        return severity + " [" + line + ":" + column + "] (" + code + "): " + message;
    }
}

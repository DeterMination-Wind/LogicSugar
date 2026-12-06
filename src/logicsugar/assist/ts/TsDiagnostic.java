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

    /**
     * Extracts the offending source line and builds a Rust/TypeScript-style caret pointer snippet:
     * <pre>
     *  12 | print("HP:", hp);
     *     | ^^^^^^^^^^^^^^^^^
     * </pre>
     */
    public String formatCaretSnippet(String sourceCode){
        if(sourceCode == null || sourceCode.isEmpty()) return "";
        int curLine = 1;
        int lineStart = 0;
        int len = sourceCode.length();
        while(curLine < line && lineStart < len){
            int nl = sourceCode.indexOf('\n', lineStart);
            if(nl < 0) return "";
            lineStart = nl + 1;
            curLine++;
        }
        if(curLine != line || lineStart > len) return "";
        int lineEnd = sourceCode.indexOf('\n', lineStart);
        if(lineEnd < 0) lineEnd = len;
        if(lineEnd > lineStart && sourceCode.charAt(lineEnd - 1) == '\r') lineEnd--;
        String rawLine = sourceCode.substring(lineStart, lineEnd).replace('\t', ' ');

        int startCol0 = Math.max(0, Math.min(column - 1, rawLine.length()));
        int endCol0 = Math.max(startCol0 + 1, Math.min(endColumn - 1, Math.max(rawLine.length(), startCol0 + 1)));

        // Window long lines around the error span so mobile screens never wrap mid-caret
        int winStart = 0;
        int winEnd = rawLine.length();
        String leadEllipsis = "";
        String tailEllipsis = "";
        if(rawLine.length() > 64){
            winStart = Math.max(0, startCol0 - 20);
            winEnd = Math.min(rawLine.length(), winStart + 64);
            if(winStart > 0) leadEllipsis = "...";
            if(winEnd < rawLine.length()) tailEllipsis = "...";
        }
        String visibleSlice = rawLine.substring(winStart, winEnd);
        String visibleLine = leadEllipsis + visibleSlice + tailEllipsis;
        int localStart = Math.max(0, Math.min(startCol0 - winStart, visibleSlice.length()));
        int localEnd = Math.max(localStart + 1, Math.min(endCol0 - winStart, Math.max(visibleSlice.length(), localStart + 1)));

        int caretOffset = leadEllipsis.length();
        for(int ci = 0; ci < localStart && ci < visibleSlice.length(); ci++){
            caretOffset += visibleSlice.charAt(ci) >= 0x2E80 ? 2 : 1;
        }
        int caretWidth = 0;
        for(int ci = localStart; ci < localEnd && ci < visibleSlice.length(); ci++){
            caretWidth += visibleSlice.charAt(ci) >= 0x2E80 ? 2 : 1;
        }
        if(caretWidth < 1) caretWidth = 1;

        String lineNumStr = String.valueOf(line);
        StringBuilder pad = new StringBuilder();
        for(int i = 0; i < lineNumStr.length(); i++) pad.append(' ');
        StringBuilder caret = new StringBuilder();
        for(int i = 0; i < caretOffset; i++) caret.append(' ');
        for(int i = 0; i < caretWidth; i++) caret.append('^');

        return " " + lineNumStr + " | " + visibleLine + "\n " + pad + " | " + caret;
    }

    /** Formats a full high-level compiler diagnostic block (header + message + source caret snippet). */
    public String formatDetailed(String sourceCode){
        String sev = severity == Severity.ERROR ? "error" : (severity == Severity.WARNING ? "warning" : "info");
        String header = sev + (code.isEmpty() ? "" : "[" + code + "]")
            + " (" + L10n.text("logicsugar.ts.diag.loc", "line {0}, col {1}", line, column) + "): " + message;
        String snippet = formatCaretSnippet(sourceCode);
        return snippet.isEmpty() ? header : (header + "\n" + snippet);
    }

    @Override
    public String toString(){
        return severity + " [" + line + ":" + column + "] (" + code + "): " + message;
    }
}

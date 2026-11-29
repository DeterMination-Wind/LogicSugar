package logicsugar.assist.ts;

/**
 * Single autocomplete suggestion item produced by {@link TsCompletionEngine}.
 */
public final class TsCompletionItem{
    public enum Kind{
        VAR("var"),
        CONST_VAR("con"),
        PARAM("arg"),
        FUNC("fn"),
        NAMESPACE("ns"),
        COMMAND("cmd"),
        SUBCOMMAND("sub"),
        SENSOR("sen"),
        AT_VAR("@"),
        CONSTANT("cst"),
        KEYWORD("kw"),
        TYPE("typ"),
        SNIPPET("snp");

        public final String badge;

        Kind(String badge){
            this.badge = badge;
        }
    }

    public static final class ApplyResult{
        public final String text;
        public final int caret;

        public ApplyResult(String text, int caret){
            this.text = text;
            this.caret = caret;
        }
    }

    public final String label;
    public final String insertText;
    public final String typeTag;
    public final String signature;
    public final String detail;
    public final Kind kind;
    public final int replaceStart;
    /** Offset relative to the end of inserted text (e.g. -1 places caret inside "()"). */
    public final int cursorOffset;
    public final int score;

    public TsCompletionItem(String label, String insertText, String typeTag, String signature,
                            String detail, Kind kind, int replaceStart, int cursorOffset, int score){
        this.label = label == null ? "" : label;
        this.insertText = insertText == null ? this.label : insertText;
        this.typeTag = typeTag == null ? "" : typeTag;
        this.signature = signature == null ? "" : signature;
        this.detail = detail == null ? "" : detail;
        this.kind = kind == null ? Kind.VAR : kind;
        this.replaceStart = Math.max(0, replaceStart);
        this.cursorOffset = cursorOffset;
        this.score = score;
    }

    public ApplyResult apply(String source, int caretOffset){
        String src = source == null ? "" : source;
        int caret = Math.max(0, Math.min(caretOffset, src.length()));
        int start = Math.max(0, Math.min(replaceStart, caret));
        // Auto-indent multiline snippets to match current line's leading indentation
        String inserted = insertText;
        if(inserted.indexOf('\n') >= 0){
            String indent = leadingIndentAt(src, start);
            if(!indent.isEmpty()){
                inserted = inserted.replace("\n", "\n" + indent);
            }
        }
        int marker = inserted.indexOf("$0");
        int nextCaret;
        if(marker >= 0){
            inserted = inserted.substring(0, marker) + inserted.substring(marker + 2);
            nextCaret = start + marker;
        }else{
            nextCaret = start + inserted.length() + cursorOffset;
        }
        String next = src.substring(0, start) + inserted + src.substring(caret);
        nextCaret = Math.max(0, Math.min(next.length(), nextCaret));
        return new ApplyResult(next, nextCaret);
    }

    private static String leadingIndentAt(String src, int offset){
        int lineStart = offset;
        while(lineStart > 0 && src.charAt(lineStart - 1) != '\n') lineStart--;
        int end = lineStart;
        while(end < offset && (src.charAt(end) == ' ' || src.charAt(end) == '\t')) end++;
        return src.substring(lineStart, end);
    }
}

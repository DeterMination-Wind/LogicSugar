package logicsugar.assist.autocomplete;

/**
 * One candidate entry shown in the VSCode-style autocomplete popup.
 */
public final class CompletionItem{
    public enum Kind{
        PARAM("param"),
        VAR("var"),
        DATA("data"),
        MEMBER("field"),
        METHOD("method"),
        SENSOR("sensor"),
        POSTFIX("postfix"),
        FUNC("fn"),
        CONSTANT("const"),
        BUILTIN("builtin");

        public final String badge;

        Kind(String badge){
            this.badge = badge;
        }
    }

    /** Primary display text in the popup list (e.g. {@code health}, {@code top()}, {@code family() -> unit_family(unit)}). */
    public final String label;
    /** Exact text written into the field when accepted. */
    public final String insertText;
    /** Secondary muted detail on the right side (e.g. {@code sensor @health}, {@code stack getter}). */
    public final String detail;
    public final Kind kind;
    /** Start index in the field text to replace (普通补全为当前 token 起点；Postfix 补全为 receiver 起点). */
    public final int replaceStart;
    /** Caret offset relative to {@code replaceStart + insertText.length()} (e.g. -1 places caret inside {@code ()}). */
    public final int cursorOffset;
    /** Ranking score (higher is better). */
    public final int score;

    public CompletionItem(String label, String insertText, String detail, Kind kind,
                          int replaceStart, int cursorOffset, int score){
        this.label = label;
        this.insertText = insertText;
        this.detail = detail == null ? "" : detail;
        this.kind = kind;
        this.replaceStart = replaceStart;
        this.cursorOffset = cursorOffset;
        this.score = score;
    }

    /** Applies this completion to {@code text} up to {@code caret}, returning the new text and caret. */
    public ApplyResult apply(String text, int caret){
        String safe = text == null ? "" : text;
        int end = Math.max(0, Math.min(caret, safe.length()));
        int start = Math.max(0, Math.min(replaceStart, end));
        String updated = safe.substring(0, start) + insertText + safe.substring(end);
        int nextCaret = Math.max(0, Math.min(updated.length(), start + insertText.length() + cursorOffset));
        return new ApplyResult(updated, nextCaret);
    }

    public static final class ApplyResult{
        public final String text;
        public final int caret;

        public ApplyResult(String text, int caret){
            this.text = text;
            this.caret = caret;
        }
    }
}

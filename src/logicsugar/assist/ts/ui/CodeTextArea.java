package logicsugar.assist.ts.ui;

import arc.Core;
import arc.func.Cons;
import arc.graphics.Color;
import arc.graphics.g2d.Draw;
import arc.graphics.g2d.Font;
import arc.input.KeyCode;
import arc.math.Mathf;
import arc.math.geom.Vec2;
import arc.scene.event.InputEvent;
import arc.scene.event.InputListener;
import arc.scene.style.Drawable;
import arc.scene.ui.ScrollPane;
import arc.scene.ui.TextArea;
import arc.scene.ui.TextField;
import arc.util.Tmp;
import logicsugar.assist.ts.CodeLanguage;
import logicsugar.assist.ts.TsCatalog;
import logicsugar.assist.ts.TsCompletionItem;
import logicsugar.assist.ts.TsDiagnostic;
import logicsugar.assist.ts.TsLexer;
import logicsugar.assist.ts.TsTokenBuffer;
import mindustry.gen.Tex;
import mindustry.graphics.Pal;
import mindustry.ui.Fonts;
import mindustry.ui.Styles;

import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Mindustry-styled single-layer TypeScript code editor extending Arc {@link TextArea}.
 *
 * <p>Key invariants:
 * <ul>
 *   <li>Uses ONLY {@code public}/{@code protected} members of {@link TextArea}/{@link TextField}
 *       so {@code CrossLoaderAccessTest} passes on both Desktop and Android.</li>
 *   <li>Runs {@link TsLexer#lexInto} once per text edit (zero allocation into {@link TsTokenBuffer})
 *       and only draws visible lines inside {@link #drawText}, preventing 60fps stutter.</li>
 *   <li>Temporarily disables {@code font.getData().markupEnabled} during {@link #drawText} so
 *       brackets like {@code arr[0]} never trigger Arc color tag parsing or cursor drift.</li>
 * </ul>
 */
public class CodeTextArea extends TextArea{
    // Mindustry-harmonized syntax highlighting palette (derived from Pal.* / LCategory colors)
    private static final Color COL_TEXT = Color.white;
    private static final Color COL_KEYWORD = Color.valueOf("d4816b");     // Pal.logicControl
    private static final Color COL_TYPE = Color.valueOf("877bad");        // Pal.logicOperations
    private static final Color COL_AT_VAR = Pal.accent;                   // #ffd37f
    private static final Color COL_NUMBER = Color.valueOf("98ffa9");      // Pal.heal
    private static final Color COL_STRING = Color.valueOf("a08a8a");      // warm string tone
    private static final Color COL_STRING_BRIGHT = Color.valueOf("f4ba6e");
    private static final Color COL_COMMENT = Color.valueOf("7f8a96");
    private static final Color COL_NAMESPACE = Color.valueOf("6bb2b2");   // Pal.logicUnits / cyan
    private static final Color COL_FUNC = Color.valueOf("ffd37f").lerp(Color.white, 0.25f);
    private static final Color COL_OP = Color.valueOf("cbd5e1");
    private static final Color COL_ERROR_LINE = new Color(Pal.remove).a(0.16f);
    private static final Color COL_WARN_LINE = new Color(Pal.accent).a(0.10f);
    private static final Color COL_ACTIVE_LINE = new Color(1f, 1f, 1f, 0.05f);

    private TsTokenBuffer highlightTokens;
    private CodeLanguage language = CodeLanguage.TS;
    private List<TsDiagnostic> diagnostics = Collections.emptyList();
    private final Map<Integer, TsDiagnostic.Severity> lineSeverity = new HashMap<>();
    private ScrollPane hostScrollPane;
    private float maxLineWidth = 360f;
    private boolean suppressNextNewlineTyped;
    private boolean suppressNextTabTyped;
    private boolean internalTextChange;
    private long documentVersion = 0L;
    public Runnable onTouchDismissPopup;

    public Cons<String> onTextEdited;
    public Runnable onCaretMoved;
    public Cons<Character> onCharTyped;
    public Runnable onTriggerAutocomplete;
    public Runnable onUndoRequested;
    public Runnable onRedoRequested;
    public arc.func.Intc onCtrlClick;
    public KeyHandler externalKeyHandler;

    public interface KeyHandler{
        /** Returns true if the key was consumed (e.g. by the autocomplete popup). */
        boolean handleKeyDown(KeyCode keycode);
    }

    public CodeTextArea(String text){
        super(text == null ? "" : text, createCodeStyle());
        this.writeEnters = true;
        this.focusTraversal = false;
        this.onlyFontChars = false;
        relexNow(this.text);
    }

    private static TextFieldStyle createCodeStyle(){
        TextFieldStyle base = Styles.areaField;
        TextFieldStyle s = new TextFieldStyle(base);
        s.font = Fonts.def;
        s.fontColor = Color.white;
        s.background = Styles.black8;
        s.focusedBackground = Styles.black8;
        s.disabledBackground = Styles.black6;
        if(Tex.whiteui instanceof arc.scene.style.TextureRegionDrawable tr){
            s.selection = tr.tint(Pal.accent.r, Pal.accent.g, Pal.accent.b, 0.28f);
        }
        return s;
    }

    public void setHostScrollPane(ScrollPane pane){
        this.hostScrollPane = pane;
    }


    public long getDocumentVersion(){
        return documentVersion;
    }

    private TsTokenBuffer tokens(){
        if(highlightTokens == null) highlightTokens = new TsTokenBuffer();
        return highlightTokens;
    }

    public void setLanguage(CodeLanguage lang){
        CodeLanguage next = lang == null ? CodeLanguage.TS : lang;
        if(this.language != next){
            this.language = next;
            relexNow(this.text);
        }
    }

    public CodeLanguage getLanguage(){
        return language == null ? CodeLanguage.TS : language;
    }

    public TsTokenBuffer getHighlightTokens(){
        return tokens();
    }

    public int getLineCount(){
        return Math.max(1, tokens().lineCount);
    }

    public float getLineHeight(){
        return (style != null && style.font != null) ? style.font.getLineHeight() : 20f;
    }

    public void setDiagnostics(List<TsDiagnostic> diags){
        this.diagnostics = diags == null ? Collections.emptyList() : diags;
        lineSeverity.clear();
        for(TsDiagnostic d : this.diagnostics){
            TsDiagnostic.Severity prev = lineSeverity.get(d.line);
            if(prev == null || d.severity == TsDiagnostic.Severity.ERROR){
                lineSeverity.put(d.line, d.severity);
            }
        }
    }

    public TsDiagnostic.Severity severityAtLine(int oneBasedLine){
        return lineSeverity == null ? null : lineSeverity.get(oneBasedLine);
    }

    public void setCodeText(String newText){
        String safe = newText == null ? "" : newText.replace("\r\n", "\n").replace("\r", "\n");
        internalTextChange = true;
        boolean prevMarkup = disableFontMarkup();
        try{
            super.setText(safe);
        }finally{
            restoreFontMarkup(prevMarkup);
            internalTextChange = false;
        }
        relexNow(safe);
        invalidateHierarchy();
    }

    @Override
    public void setText(String str){
        if(internalTextChange){
            boolean prevMarkup = disableFontMarkup();
            try{ super.setText(str); }finally{ restoreFontMarkup(prevMarkup); }
            return;
        }
        String safe = str == null ? "" : str.replace("\r\n", "\n").replace("\r", "\n");
        String before = this.text == null ? "" : this.text;
        boolean prevMarkup = disableFontMarkup();
        try{
            super.setText(safe);
        }finally{
            restoreFontMarkup(prevMarkup);
        }
        relexNow(safe);
        invalidateHierarchy();
        if(!before.equals(safe) && onTextEdited != null){
            onTextEdited.get(safe);
        }
    }

    private boolean disableFontMarkup(){
        if(style != null && style.font != null && style.font.getData() != null){
            boolean prev = style.font.getData().markupEnabled;
            style.font.getData().markupEnabled = false;
            return prev;
        }
        return false;
    }

    private void restoreFontMarkup(boolean prev){
        if(style != null && style.font != null && style.font.getData() != null){
            style.font.getData().markupEnabled = prev;
        }
    }

    private void relexNow(String src){
        TsTokenBuffer tok = tokens();
        documentVersion++;
        String safe = src == null ? "" : src;
        TsLexer.lexInto(safe, tok, null, getLanguage());
        // Estimate widest physical line for horizontal scrolling (disables soft-wrap drift)
        int maxChars = 40;
        for(int l = 0; l < tok.lineCount; l++){
            int ls = tok.lineStarts[l];
            int le = (l + 1 < tok.lineCount) ? Math.max(ls, tok.lineStarts[l + 1] - 1) : safe.length();
            int w = 0;
            for(int ci = ls; ci < le; ci++){
                w += safe.charAt(ci) > 127 ? 2 : 1;
            }
            if(w > maxChars) maxChars = w;
        }
        float avgCharW = Math.max(8f, style != null && style.font != null ? style.font.getSpaceXadvance() * 1.45f : 11f);
        this.maxLineWidth = maxChars * avgCharW + 64f;
    }

    @Override
    protected void calculateOffsets(){
        boolean prevMarkup = disableFontMarkup();
        try{ super.calculateOffsets(); }finally{ restoreFontMarkup(prevMarkup); }
        TsTokenBuffer tok = tokens();
        if(text != null && !text.equals(tok.source)){
            relexNow(text);
        }
        // Rebuild linesBreak strictly from physical lines so cursor/selection/clicks never drift due to soft-wrap
        if(linesBreak != null){
            linesBreak.clear();
            int len = text == null ? 0 : text.length();
            for(int l = 0; l < tok.lineCount; l++){
                int ls = tok.lineStarts[l];
                int le = (l + 1 < tok.lineCount) ? Math.max(ls, tok.lineStarts[l + 1] - 1) : len;
                linesBreak.add(ls);
                linesBreak.add(le);
            }
        }
        firstLineShowing = 0;
    }

    @Override
    protected void sizeChanged(){
        super.sizeChanged();
        firstLineShowing = 0;
    }

    @Override
    public float getPrefWidth(){
        float viewW = hostScrollPane != null ? hostScrollPane.getWidth() : 400f;
        return Math.max(360f, Math.max(viewW, maxLineWidth));
    }

    public void ensureCursorVisible(){
        if(hostScrollPane == null) return;
        float lh = getLineHeight();
        int curLine0 = Math.max(0, getCurrentLineOneBased() - 1);
        float lineTop = curLine0 * lh;
        float lineBottom = lineTop + lh * 2f;
        float scrollY = hostScrollPane.getScrollY();
        float viewH = hostScrollPane.getHeight();
        if(viewH <= 0f) return;
        if(lineTop < scrollY){
            hostScrollPane.setScrollY(Math.max(0f, lineTop - lh));
        }else if(lineBottom > scrollY + viewH){
            hostScrollPane.setScrollY(Math.max(0f, lineBottom - viewH + lh));
        }
    }

    @Override
    public float getPrefHeight(){
        int lines = Math.max(12, getLineCount() + 4);
        float lh = getLineHeight();
        Drawable bg = style != null ? style.background : null;
        float pad = bg != null ? (bg.getTopHeight() + bg.getBottomHeight()) : 12f;
        return lines * lh + pad;
    }

    /** Returns 1-based line number for current cursor position. */
    public int getCurrentLineOneBased(){
        return tokens().lineOf(getCursorPosition());
    }

    /** Returns 1-based column number for current cursor position. */
    public int getCurrentColumnOneBased(){
        return tokens().colOf(getCursorPosition());
    }

    /** Applies an autocomplete item and restores caret cleanly. */
    public void applyCompletion(TsCompletionItem item){
        if(item == null) return;
        int cur = getCursorPosition();
        TsCompletionItem.ApplyResult res = item.apply(getText(), cur);
        setCodeText(res.text);
        setCursorPosition(res.caret);
        clearSelection();
        if(onTextEdited != null) onTextEdited.get(res.text);
        if(onCaretMoved != null) onCaretMoved.run();
    }

    /** Jumps to a diagnostic range, selects the offending token, focuses, and scrolls into view. */
    public void jumpToDiagnostic(int line, int column, int endColumn, boolean selectToken){
        int startOff = highlightTokens.offsetOf(line, column);
        int endOff = highlightTokens.offsetOf(line, endColumn);
        if(endOff <= startOff && startOff < text.length()) endOff = startOff + 1;
        final int fStart = Math.max(0, Math.min(startOff, text.length()));
        final int fEnd = Math.max(fStart, Math.min(endOff, text.length()));
        Core.app.post(() -> {
            if(Core.scene != null){
                Core.scene.setKeyboardFocus(this);
            }
            if(selectToken && fEnd > fStart){
                setSelection(fStart, fEnd);
            }else{
                clearSelection();
                setCursorPosition(fStart);
            }
            scrollToLine(line);
            if(onCaretMoved != null) onCaretMoved.run();
        });
    }

    public void scrollToLine(int oneBasedLine){
        if(hostScrollPane == null) return;
        float lh = getLineHeight();
        float targetY = Math.max(0f, (oneBasedLine - 3) * lh);
        hostScrollPane.setScrollY(targetY);
    }

    /**
     * Computes the stage coordinates of the caret and reports whether it lies inside
     * the host ScrollPane viewport (so the autocomplete popup hides if scrolled out of view).
     */
    public boolean getCaretStagePos(Vec2 out){
        float lh = getLineHeight();
        int cur = Math.max(0, Math.min(getCursorPosition(), text.length()));
        int line = highlightTokens.lineOf(cur); // 1-based
        int lineStart = highlightTokens.lineStarts[Math.max(0, Math.min(line - 1, highlightTokens.lineCount - 1))];

        float localX = 8f;
        if(glyphPositions != null && cur < glyphPositions.size && lineStart < glyphPositions.size){
            localX += Math.max(0f, glyphPositions.get(cur) - glyphPositions.get(lineStart));
        }
        Drawable bg = style.background;
        float topPad = bg != null ? bg.getTopHeight() : 4f;
        float localY = getHeight() - topPad - line * lh;

        localToStageCoordinates(out.set(localX, localY));

        if(hostScrollPane != null){
            Vec2 paneMin = Tmp.v1.set(0f, 0f);
            Vec2 paneMax = Tmp.v2.set(hostScrollPane.getWidth(), hostScrollPane.getHeight());
            hostScrollPane.localToStageCoordinates(paneMin);
            hostScrollPane.localToStageCoordinates(paneMax);
            return out.y >= paneMin.y - lh && out.y <= paneMax.y + lh;
        }
        return true;
    }

    @Override
    protected void drawText(Font font, float x, float y){
        firstLineShowing = 0;
        boolean prevMarkup = font.getData().markupEnabled;
        font.getData().markupEnabled = false;
        Color savedFontColor = Tmp.c1.set(font.getColor());
        float lh = font.getLineHeight();
        int totalLines = getLineCount();

        // Determine visible line range from host ScrollPane
        int firstVis = 0;
        int lastVis = totalLines - 1;
        if(hostScrollPane != null){
            float scrollY = hostScrollPane.getVisualScrollY();
            float viewH = hostScrollPane.getHeight();
            firstVis = Math.max(0, (int)(scrollY / lh) - 2);
            lastVis = Math.min(totalLines - 1, (int)((scrollY + viewH) / lh) + 3);
        }

        int activeLine = getCurrentLineOneBased();

        // 1. Draw subtle line backgrounds (active line + diagnostic tint) & 2px diagnostic underlines
        for(int line0 = firstVis; line0 <= lastVis; line0++){
            int line1 = line0 + 1;
            float lineTopY = y - line0 * lh;
            float lineBottomY = lineTopY - lh;
            TsDiagnostic.Severity sev = lineSeverity.get(line1);
            if(sev == TsDiagnostic.Severity.ERROR){
                Draw.color(COL_ERROR_LINE);
                Tex.whiteui.draw(this.x, lineBottomY, this.width, lh);
            }else if(sev == TsDiagnostic.Severity.WARNING){
                Draw.color(COL_WARN_LINE);
                Tex.whiteui.draw(this.x, lineBottomY, this.width, lh);
            }else if(line1 == activeLine){
                Draw.color(COL_ACTIVE_LINE);
                Tex.whiteui.draw(this.x, lineBottomY, this.width, lh);
            }
        }

        // 2. Draw diagnostic 2px underlines using Tex.whiteui (no jagged Lines batch flushes)
        for(int i = 0; i < diagnostics.size(); i++){
            TsDiagnostic d = diagnostics.get(i);
            int line0 = d.line - 1;
            if(line0 < firstVis || line0 > lastVis) continue;
            int lineStart = highlightTokens.lineStarts[Math.min(line0, highlightTokens.lineCount - 1)];
            int sOff = highlightTokens.offsetOf(d.line, d.column);
            int eOff = highlightTokens.offsetOf(d.line, d.endColumn);
            float sx = x + glyphX(lineStart, sOff);
            float ex = x + glyphX(lineStart, Math.max(sOff + 1, eOff));
            float uw = Math.max(8f, ex - sx);
            float uy = y - (line0 + 1) * lh + 2f;
            Draw.color(d.severity == TsDiagnostic.Severity.ERROR ? Pal.remove : Pal.accent);
            Tex.whiteui.draw(sx, uy, uw, 2f);
        }
        Draw.color();

        // 3. Draw syntax-colored tokens for visible lines only (zero per-frame lexing)
        String src = highlightTokens.source;
        int srcLen = src.length();
        for(int line0 = firstVis; line0 <= lastVis; line0++){
            float lineY = y - line0 * lh;
            int lineStart = highlightTokens.lineStarts[line0];
            int lineEnd = (line0 + 1 < highlightTokens.lineCount)
                ? Math.max(lineStart, highlightTokens.lineStarts[line0 + 1] - 1)
                : srcLen;
            if(lineStart >= lineEnd) continue;

            int tokStart = highlightTokens.lineFirstToken[line0];
            int cursorDraw = lineStart;

            for(int t = tokStart; t < highlightTokens.count; t++){
                if(highlightTokens.starts[t] >= lineEnd) break;
                int ts = Math.max(lineStart, highlightTokens.starts[t]);
                int te = Math.min(lineEnd, highlightTokens.ends[t]);
                if(te <= ts) continue;

                // Draw any gap text before token
                if(ts > cursorDraw){
                    font.setColor(COL_TEXT);
                    font.draw(src, x + glyphX(lineStart, cursorDraw), lineY, cursorDraw, ts, 0f, arc.util.Align.left, false);
                }

                font.setColor(colorForToken(t));
                font.draw(src, x + glyphX(lineStart, ts), lineY, ts, te, 0f, arc.util.Align.left, false);
                cursorDraw = te;
            }

            if(cursorDraw < lineEnd){
                font.setColor(COL_TEXT);
                font.draw(src, x + glyphX(lineStart, cursorDraw), lineY, cursorDraw, lineEnd, 0f, arc.util.Align.left, false);
            }
        }

        font.setColor(savedFontColor);
        font.getData().markupEnabled = prevMarkup;
    }

    private float glyphX(int lineStart, int offset){
        if(glyphPositions == null || glyphPositions.size == 0) return 0f;
        int ls = Math.max(0, Math.min(lineStart, glyphPositions.size - 1));
        int off = Math.max(ls, Math.min(offset, glyphPositions.size - 1));
        return Math.max(0f, glyphPositions.get(off) - glyphPositions.get(ls));
    }

    private Color colorForToken(int tokenIdx){
        int k = highlightTokens.kinds[tokenIdx];
        switch(k){
            case TsTokenBuffer.KEYWORD: return COL_KEYWORD;
            case TsTokenBuffer.TYPE_KEYWORD: return COL_TYPE;
            case TsTokenBuffer.AT_IDENT: return COL_AT_VAR;
            case TsTokenBuffer.NUMBER:
            case TsTokenBuffer.BOOL:
            case TsTokenBuffer.NULL:
            case TsTokenBuffer.COLOR: return COL_NUMBER;
            case TsTokenBuffer.STRING: return COL_STRING_BRIGHT;
            case TsTokenBuffer.COMMENT: return COL_COMMENT;
            case TsTokenBuffer.IDENT: {
                String word = highlightTokens.text(tokenIdx);
                if(TsCatalog.isNamespace(word)) return COL_NAMESPACE;
                if(TsCatalog.isBuiltinFunction(word)) return COL_FUNC;
                if(tokenIdx + 1 < highlightTokens.count && highlightTokens.kinds[tokenIdx + 1] == TsTokenBuffer.LPAREN){
                    return COL_FUNC;
                }
                return COL_TEXT;
            }
            default:
                return TsTokenBuffer.isOperator(k) ? COL_OP : COL_TEXT;
        }
    }

    @Override
    protected InputListener createInputListener(){
        InputListener base = super.createInputListener();
        return new InputListener(){
            @Override
            public boolean keyDown(InputEvent event, KeyCode keycode){
                if(externalKeyHandler != null && externalKeyHandler.handleKeyDown(keycode)){
                    event.stop();
                    return true;
                }

                boolean ctrl = Core.input.ctrl();
                if(keycode == KeyCode.f1 && onCtrlClick != null){
                    onCtrlClick.get(getCursorPosition());
                    event.stop();
                    return true;
                }
                if(ctrl && keycode == KeyCode.space){
                    if(onTriggerAutocomplete != null) onTriggerAutocomplete.run();
                    event.stop();
                    return true;
                }
                if(ctrl && keycode == KeyCode.z){
                    if(Core.input.shift()){
                        if(onRedoRequested != null) onRedoRequested.run();
                    }else{
                        if(onUndoRequested != null) onUndoRequested.run();
                    }
                    event.stop();
                    return true;
                }
                if(ctrl && keycode == KeyCode.y){
                    if(onRedoRequested != null) onRedoRequested.run();
                    event.stop();
                    return true;
                }
                if(keycode == KeyCode.tab){
                    suppressNextTabTyped = true;
                    insertAtCursor("  ");
                    event.stop();
                    return true;
                }
                if(keycode == KeyCode.enter){
                    suppressNextNewlineTyped = true;
                    insertAutoIndentedNewline();
                    event.stop();
                    return true;
                }
                if(keycode == KeyCode.escape){
                    if(hasSelection){
                        clearSelection();
                        event.stop();
                        return true;
                    }
                    if(Core.scene != null && Core.scene.getKeyboardFocus() == CodeTextArea.this){
                        Core.scene.setKeyboardFocus(null);
                        event.stop();
                        return true;
                    }
                }

                String before = getText();
                boolean pm = disableFontMarkup();
                boolean handled;
                try{ handled = base.keyDown(event, keycode); }finally{ restoreFontMarkup(pm); }
                String after = getText();
                if(!before.equals(after)){
                    if(after.indexOf('\r') >= 0){
                        int cur = getCursorPosition();
                        after = after.replace("\r\n", "\n").replace("\r", "\n");
                        boolean pmCr = disableFontMarkup();
                        try{ CodeTextArea.super.setText(after); }finally{ restoreFontMarkup(pmCr); }
                        setCursorPosition(Math.min(cur, after.length()));
                    }
                    relexNow(after);
                    invalidateHierarchy();
                    if(onTextEdited != null) onTextEdited.get(after);
                }
                ensureCursorVisible();
                if(onCaretMoved != null) onCaretMoved.run();
                return handled;
            }

            @Override
            public boolean keyTyped(InputEvent event, char character){
                if(character == '\t'){
                    if(suppressNextTabTyped){ suppressNextTabTyped = false; return true; }
                    insertAtCursor("  ");
                    return true;
                }
                if(character == '\r' || character == '\n'){
                    if(suppressNextNewlineTyped){ suppressNextNewlineTyped = false; return true; }
                    insertAutoIndentedNewline();
                    return true;
                }
                int linesBefore = getLineCount();
                String before = getText();
                boolean pm = disableFontMarkup();
                boolean handled;
                try{ handled = base.keyTyped(event, character); }finally{ restoreFontMarkup(pm); }
                String after = getText();
                if(!before.equals(after)){
                    relexNow(after);
                    if(getLineCount() != linesBefore) invalidateHierarchy();
                    if(onTextEdited != null) onTextEdited.get(after);
                    if(onCharTyped != null) onCharTyped.get(character);
                }
                ensureCursorVisible();
                if(onCaretMoved != null) onCaretMoved.run();
                return handled;
            }

            @Override
            public boolean touchDown(InputEvent event, float x, float y, int pointer, KeyCode button){
                if(onTouchDismissPopup != null) onTouchDismissPopup.run();
                boolean res = base.touchDown(event, x, y, pointer, button);
                if(onCaretMoved != null) onCaretMoved.run();
                if(button == KeyCode.mouseLeft && Core.input.ctrl() && onCtrlClick != null){
                    onCtrlClick.get(getCursorPosition());
                }
                return res;
            }

            @Override
            public void touchDragged(InputEvent event, float x, float y, int pointer){
                base.touchDragged(event, x, y, pointer);
                if(onCaretMoved != null) onCaretMoved.run();
            }

            @Override
            public void touchUp(InputEvent event, float x, float y, int pointer, KeyCode button){
                base.touchUp(event, x, y, pointer, button);
                if(onCaretMoved != null) onCaretMoved.run();
            }
        };
    }

    private void insertAtCursor(String snippet){
        String src = getText();
        int cur = Math.max(0, Math.min(getCursorPosition(), src.length()));
        int start = hasSelection ? Math.min(cur, selectionStart) : cur;
        int end = hasSelection ? Math.max(cur, selectionStart) : cur;
        String next = src.substring(0, start) + snippet + src.substring(end);
        setCodeText(next);
        clearSelection();
        setCursorPosition(start + snippet.length());
        ensureCursorVisible();
        if(onTextEdited != null) onTextEdited.get(next);
        if(onCaretMoved != null) onCaretMoved.run();
    }

    private void insertAutoIndentedNewline(){
        String src = getText();
        int cur = Math.max(0, Math.min(getCursorPosition(), src.length()));
        int lineStart = cur;
        while(lineStart > 0 && src.charAt(lineStart - 1) != '\n') lineStart--;
        int indentEnd = lineStart;
        while(indentEnd < cur && (src.charAt(indentEnd) == ' ' || src.charAt(indentEnd) == '\t')) indentEnd++;
        String indent = src.substring(lineStart, indentEnd);
        String lineBefore = src.substring(lineStart, cur).trim();
        if(lineBefore.endsWith("{") || lineBefore.endsWith(":")){
            indent = indent + "  ";
        }
        insertAtCursor("\n" + indent);
    }
}

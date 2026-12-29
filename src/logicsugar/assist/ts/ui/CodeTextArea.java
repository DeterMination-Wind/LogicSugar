package logicsugar.assist.ts.ui;

import arc.Core;
import arc.func.Cons;
import arc.func.Intc;
import arc.util.Time;
import arc.graphics.Color;
import arc.graphics.g2d.Draw;
import arc.graphics.g2d.Font;
import arc.input.KeyCode;
import arc.math.Mathf;
import arc.math.geom.Vec2;
import arc.scene.event.FocusListener;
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

import java.util.ArrayList;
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
public class CodeTextArea extends TextArea implements MobileImeBridge.Client{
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
    private static final Color COL_ACTIVE_LINE = RustwrightTheme.ACTIVE_LINE;
    private static final Color COL_SELECTION_BG = Color.valueOf("2b6cb09e");
    private static final Color COL_COMPOSING_BG = new Color(1f, 1f, 1f, 0.18f);
    private static final Color COL_COMPOSING_LINE = new Color(Pal.accent).a(0.85f);

    private TsTokenBuffer highlightTokens;
    private CodeLanguage language = CodeLanguage.TS;
    private List<TsDiagnostic> diagnostics = Collections.emptyList();
    private final Map<Integer, TsDiagnostic.Severity> lineSeverity = new HashMap<>();
    private ScrollPane hostScrollPane;
    private float maxLineWidth = 360f;
    private boolean suppressNextNewlineTyped;
    private boolean suppressNextTabTyped;
    private boolean internalTextChange;
    private boolean syncingFromIme;
    private boolean draggedDuringTouch;
    private boolean imeSyncPending;
    private int composeStart = -1;
    private int composeEnd = -1;
    private float mobileDownStageX;
    private float mobileDownStageY;
    private float mobileLastStageX;
    private float mobileLastStageY;
    private float mobileDownLocalX;
    private float mobileDownLocalY;
    private boolean mobileTouchPending;
    private boolean mobileTouchMoved;
    private boolean mobileLongPressTriggered;
    private long mobileDownTimeMillis;
    private long mobileLastDragMillis;
    private float mobileFlingVelX;
    private float mobileFlingVelY;
    private boolean mobileBrakedFling;
    // Mobile draggable selection handles (0 = none, 1 = left/start handle, 2 = right/end handle)
    private int mobileDraggingHandle = 0;
    private float leftHandleLocalX, leftHandleLocalY;
    private float rightHandleLocalX, rightHandleLocalY;
    private boolean selectionHandlesValid = false;
    private final Drawable handleKnobDrawable = RustwrightTheme.roundRect(RustwrightTheme.ACCENT_BLUE, null, 6, 0f);
    private long documentVersion = 0L;
    public Runnable onTouchDismissPopup;
    public Intc onCtrlClick;
    public Cons<Float> onFontScaleChanged;

    private static final String PREF_FONT_SCALE = "logicsugar.codeFontScale";
    private float codeFontScale = 1.0f;
    private float codeLineSpacing = 1.2f;
    private float savedScaleX = 1.0f;
    private float savedScaleY = 1.0f;
    private int fontScaleDepth = 0;
    public Runnable onOpenFind;
    public Runnable onOpenReplace;
    private int[] findMatchStarts = new int[0];
    private int findMatchLen = 0;
    private int findActiveIdx = -1;
    private static final Color COL_FIND_MATCH = Color.valueOf("ffd37f").a(0.22f);
    private static final Color COL_FIND_ACTIVE = Color.valueOf("ffd37f").a(0.48f);
    private static final Color COL_BRACKET_CHAR = Color.valueOf("ffe066");

    public static final String PREF_BLOCK_GUIDE_COLOR = "logicsugar.ts.blockGuideColor";
    public static final String DEFAULT_BLOCK_GUIDE_HEX = "58a6ff";
    public static final String[] BLOCK_GUIDE_PRESETS = {"58a6ff", "3fb950", "d2a8ff", "f0883e", "f778ba", "e3b341"};
    private static String cachedGuideHex = null;
    private static final Color guideActiveColor = Color.valueOf(DEFAULT_BLOCK_GUIDE_HEX).a(0.85f);
    private static final Color guideOuterColor = Color.valueOf(DEFAULT_BLOCK_GUIDE_HEX).a(0.30f);

    private String cachedBracketSource;
    private int cachedBracketCursor = -2;
    private int cachedBracketOpen = -1;
    private int cachedBracketClose = -1;

    private String cachedGuideSource;
    private CodeLanguage cachedGuideLang;
    private int cachedGuideCursor = -2;
    private List<BlockGuide> cachedBlockGuides = Collections.emptyList();

    /** Vertical indent/block guide line spanning [startLine0..endLine0] at visual column indentCols. */
    public static final class BlockGuide{
        public final int startLine0;
        public final int endLine0;
        public final int indentCols;
        public final boolean active;
        public final boolean pythonBlock;

        public BlockGuide(int startLine0, int endLine0, int indentCols, boolean active, boolean pythonBlock){
            this.startLine0 = startLine0;
            this.endLine0 = endLine0;
            this.indentCols = indentCols;
            this.active = active;
            this.pythonBlock = pythonBlock;
        }
    }
    private int dragAnchor = -1;
    private boolean draggingSelection = false;
    private long lastClickMillis = 0L;
    private int clickStreak = 0;
    private int lastClickIndex = -1;

    public Cons<String> onTextEdited;
    public Runnable onCaretMoved;
    public Cons<Character> onCharTyped;
    public Runnable onImeTextChanged;
    public Runnable onTriggerAutocomplete;
    public Runnable onUndoRequested;
    public Runnable onRedoRequested;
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
        if(Core.settings != null){
            this.codeFontScale = Mathf.clamp(Core.settings.getFloat(PREF_FONT_SCALE, 1.0f), 0.65f, 6.0f);
        }
        this.codeLineSpacing = logicsugar.LogicSugarSettings.codeLineSpacingScale();
        applyVectorFont();
        updateDisplayText();
        calculateOffsets();
        relexNow(this.text);
        addListener(new FocusListener(){
            @Override
            public void keyboardFocusChanged(FocusEvent event, arc.scene.Element actor, boolean focused){
                if(!focused){
                    cancelKeyRepeat();
                    arc.scene.Element target = event != null ? event.relatedActor : null;
                    if(target == null && Core.scene != null){
                        target = Core.scene.getHoverElement();
                    }
                    if(target == null && Core.scene != null && Core.input != null && Core.input.isTouched()){
                        arc.math.geom.Vec2 stagePos = Core.scene.screenToStageCoordinates(
                            arc.util.Tmp.v1.set(Core.input.mouseX(), Core.input.mouseY()));
                        target = Core.scene.hit(stagePos.x, stagePos.y, true);
                    }
                    if(isMobileAccessoryElement(target)){
                        // Mindustry's UI.update() calls setKeyboardFocus(null) on touchDown over any
                        // non-TextField element (including horizontal drags on TsMobileSymbolBar).
                        // Cancelling the focus event keeps keyboardFocus on CodeTextArea and keeps
                        // the soft keyboard alive without resetting the symbol bar's scroll state.
                        if(event != null) event.cancel();
                        return;
                    }
                    endMobileIme();
                }
            }
        });
    }

    private void cancelKeyRepeat(){
        if(keyRepeatTask != null){
            ((arc.util.Timer.Task)keyRepeatTask).cancel();
        }
    }

    @Override
    public void addInputDialog(){
        // Disable Arc's modal mobile AlertDialog; when MobileImeBridge is available, keep
        // hasInputDialog=true (without attaching any dialog listener) so TextFieldClickListener
        // never calls Core.input.setOnscreenKeyboardVisible(true) on GLSurfaceView.
        if(MobileImeBridge.get().isAvailable()){
            this.hasInputDialog = true;
        }
    }

    static boolean isMobileAccessoryElement(arc.scene.Element el){
        arc.scene.Element cur = el;
        while(cur != null){
            if(cur instanceof TsMobileSymbolBar
                || cur instanceof TsMobileCompletionBar
                || "mobileSelectionBar".equals(cur.name)
                || "codeUndoBtn".equals(cur.name)
                || "codeRedoBtn".equals(cur.name)
                || "codeLangBtn".equals(cur.name)
                || "codeDiagBtn".equals(cur.name)
                || "codeNoticeCloseBtn".equals(cur.name)
                || "codeFormatBtn".equals(cur.name)){
                return true;
            }
            cur = cur.parent;
        }
        return false;
    }

    private boolean hasKeyboardFocus(){
        return Core.scene != null && Core.scene.getKeyboardFocus() == this;
    }

    private void beginMobileIme(){
        if(MobileImeBridge.get().isAvailable()){
            MobileImeBridge.get().begin(this);
        }else if(Core.app != null && Core.app.isMobile() && Core.input != null){
            Core.input.setOnscreenKeyboardVisible(true);
        }
    }

    public boolean isComposing(){
        return composeStart >= 0 && composeEnd > composeStart;
    }

    private void clearComposing(){
        composeStart = -1;
        composeEnd = -1;
    }

    private void syncMobileIme(){
        if(!syncingFromIme && !isComposing() && hasKeyboardFocus() && MobileImeBridge.get().isAvailable()){
            imeSyncPending = true;
        }
    }

    public void flushMobileImeSync(){
        if(imeSyncPending){
            imeSyncPending = false;
            if(!syncingFromIme && !isComposing() && hasKeyboardFocus() && MobileImeBridge.get().isAvailable()){
                MobileImeBridge.get().sync(this);
            }
        }
    }

    @Override
    public void act(float delta){
        super.act(delta);
        flushMobileImeSync();

        // Mobile long-press (420ms stationary hold) -> select word under finger & allow drag-extending selection
        if(mobileTouchPending && !mobileTouchMoved && !mobileLongPressTriggered
            && Time.millis() - mobileDownTimeMillis >= 420L){
            mobileLongPressTriggered = true;
            mobileFlingVelX = 0f;
            mobileFlingVelY = 0f;
            if(onTouchDismissPopup != null) onTouchDismissPopup.run();
            int idx = charIndexAt(mobileDownLocalX, mobileDownLocalY);
            if(Core.scene != null) Core.scene.setKeyboardFocus(this);
            selectWordAt(idx);
            if(!hasSel() && text != null && !text.isEmpty()){
                int s = Math.max(0, Math.min(idx, text.length() - 1));
                setSelection(s, Math.min(text.length(), s + 1));
            }
            dragAnchor = hasSel() ? selStart() : idx;
            draggingSelection = true;
            if(MobileImeBridge.get().isActiveClient(this)){
                syncMobileIme();
            }
            if(onCaretMoved != null) onCaretMoved.run();
        }

        // Smooth inertial fling decay after mobile finger scroll release
        if(!mobileTouchPending && hostScrollPane != null
            && (Math.abs(mobileFlingVelX) > 15f || Math.abs(mobileFlingVelY) > 15f)){
            hostScrollPane.setScrollX(hostScrollPane.getScrollX() - mobileFlingVelX * delta);
            hostScrollPane.setScrollY(hostScrollPane.getScrollY() + mobileFlingVelY * delta);
            hostScrollPane.updateVisualScroll();
            float damp = (float)Math.pow(0.06, delta);
            mobileFlingVelX *= damp;
            mobileFlingVelY *= damp;
            if(Math.abs(mobileFlingVelX) <= 15f) mobileFlingVelX = 0f;
            if(Math.abs(mobileFlingVelY) <= 15f) mobileFlingVelY = 0f;
        }
    }

    /** Explicitly re-raises the soft keyboard and focuses this editor (symbol bar taps & completions needing input). */
    public void forceShowMobileIme(){
        if(Core.scene != null && Core.scene.getKeyboardFocus() != this){
            Core.scene.setKeyboardFocus(this);
        }
        imeSyncPending = false;
        if(MobileImeBridge.get().isAvailable()){
            MobileImeBridge.get().begin(this);
        }else if(Core.app != null && Core.app.isMobile() && Core.input != null){
            Core.input.setOnscreenKeyboardVisible(true);
        }
    }

    /** Keeps the soft keyboard open and focused on this editor (used by mobile chip/symbol bars). */
    public void keepMobileImeAlive(){
        if(Core.scene != null && Core.scene.getKeyboardFocus() != this){
            Core.scene.setKeyboardFocus(this);
        }
        if(MobileImeBridge.get().isAvailable()){
            imeSyncPending = false;
            if(MobileImeBridge.get().isActiveClient(this)){
                MobileImeBridge.get().sync(this);
            }else{
                forceShowMobileIme();
            }
        }
    }

    /** Moves the caret up/down by {@code deltaLine} logical lines (preserving column and optional Shift selection). */
    public void moveCursorLineBy(int deltaLine, boolean extendSelection){
        String src = getText();
        int len = src.length();
        int cur = Math.max(0, Math.min(getCursorPosition(), len));
        int lineStart = cur;
        while(lineStart > 0 && src.charAt(lineStart - 1) != '\n') lineStart--;
        int col = cur - lineStart;

        int nextPos;
        if(deltaLine < 0){
            if(lineStart == 0){
                nextPos = 0;
            }else{
                int prevEnd = lineStart - 1;
                int prevStart = prevEnd;
                while(prevStart > 0 && src.charAt(prevStart - 1) != '\n') prevStart--;
                nextPos = Math.min(prevEnd, prevStart + col);
            }
        }else{
            int lineEnd = cur;
            while(lineEnd < len && src.charAt(lineEnd) != '\n') lineEnd++;
            if(lineEnd >= len){
                nextPos = len;
            }else{
                int nextStart = lineEnd + 1;
                int nextEnd = nextStart;
                while(nextEnd < len && src.charAt(nextEnd) != '\n') nextEnd++;
                nextPos = Math.min(nextEnd, nextStart + col);
            }
        }

        clearComposing();
        if(extendSelection){
            int anchor = hasSel() ? selStart() : cur;
            setDirectionalSelection(anchor, nextPos);
        }else{
            clearSelection();
            setCursorPosition(nextPos);
        }
        ensureCursorVisible();
        syncMobileIme();
        if(onCaretMoved != null) onCaretMoved.run();
    }

    /** Moves the caret left/right by {@code delta} characters and keeps mobile IME synchronized. */
    public void moveCursorBy(int delta){
        String src = getText();
        int cur = Math.max(0, Math.min(getCursorPosition(), src.length()));
        int next = Math.max(0, Math.min(src.length(), cur + delta));
        clearComposing();
        clearSelection();
        setCursorPosition(next);
        ensureCursorVisible();
        keepMobileImeAlive();
        if(onCaretMoved != null) onCaretMoved.run();
    }

    /**
     * Smart Tab key for the mobile accessory bar:
     * - At line start / leading indentation: inserts 2-space indent.
     * - Otherwise: jumps directly before the next {@code )} on the current line (skipping a {@code )}
     *   immediately at the caret so repeated taps advance continuously), or to the end of the current line;
     *   if already at line end, advances to the next line's first {@code )} (or next line end).
     */
    public void smartMobileTab(){
        String src = getText();
        int len = src.length();
        int cur = Math.max(0, Math.min(getCursorPosition(), len));
        int lineStart = cur;
        while(lineStart > 0 && src.charAt(lineStart - 1) != '\n') lineStart--;

        boolean atLineHead = true;
        for(int i = lineStart; i < cur; i++){
            char c = src.charAt(i);
            if(c != ' ' && c != '\t'){
                atLineHead = false;
                break;
            }
        }
        if(atLineHead){
            if(hasSel()){
                indentOrUnindentSelection(false);
            }else{
                insertText("  ", 0);
            }
            return;
        }

        int lineEnd = cur;
        while(lineEnd < len && src.charAt(lineEnd) != '\n') lineEnd++;

        int target = -1;
        if(cur < lineEnd){
            int searchFrom = (src.charAt(cur) == ')') ? (cur + 1) : cur;
            for(int i = searchFrom; i < lineEnd; i++){
                if(src.charAt(i) == ')'){
                    target = i;
                    break;
                }
            }
            if(target < 0) target = lineEnd;
        }else if(lineEnd < len){
            // Already at end of current line: skip blank/whitespace-only lines so repeated taps never stall
            int nextStart = lineEnd + 1;
            while(nextStart < len){
                int nextEnd = nextStart;
                while(nextEnd < len && src.charAt(nextEnd) != '\n') nextEnd++;
                boolean blank = true;
                for(int i = nextStart; i < nextEnd; i++){
                    char c = src.charAt(i);
                    if(c != ' ' && c != '\t'){ blank = false; break; }
                }
                if(!blank){
                    for(int i = nextStart; i < nextEnd; i++){
                        if(src.charAt(i) == ')'){
                            target = i;
                            break;
                        }
                    }
                    if(target < 0) target = nextEnd;
                    break;
                }
                nextStart = nextEnd + 1;
            }
            if(target < 0) target = len;
        }else{
            target = len;
        }

        clearComposing();
        clearSelection();
        setCursorPosition(target);
        ensureCursorVisible();
        keepMobileImeAlive();
        if(onCaretMoved != null) onCaretMoved.run();
    }

    public void endMobileIme(){
        clearComposing();
        imeSyncPending = false;
        if(MobileImeBridge.get().isAvailable()){
            MobileImeBridge.get().end(this);
        }else if(Core.app != null && Core.app.isMobile() && Core.input != null){
            Core.input.setOnscreenKeyboardVisible(false);
        }
    }

    @Override
    public String imeText(){
        return getText();
    }

    @Override
    public int imeSelectionStart(){
        String cur = getText();
        int len = cur == null ? 0 : cur.length();
        int c = Math.max(0, Math.min(getCursorPosition(), len));
        return hasSel() ? Math.max(0, Math.min(selStart(), len)) : c;
    }

    @Override
    public int imeSelectionEnd(){
        String cur = getText();
        int len = cur == null ? 0 : cur.length();
        return Math.max(0, Math.min(getCursorPosition(), len));
    }

    @Override
    public boolean imeMultiline(){
        return true;
    }

    @Override
    public void imeUpdate(String newText, int selStart, int selEnd, int compStart, int compEnd){
        String safe = newText == null ? "" : newText.replace("\r\n", "\n").replace("\r", "\n");
        String before = getText();
        boolean composing = compStart >= 0 && compEnd > compStart;

        // Workbench parity: many mobile IMEs (e.g. Sogou/Gboard) commit "\n" via TextWatcher
        // instead of OnEditorActionListener. Intercept single newline commits to accept open
        // autocomplete or apply auto-indentation.
        if(!before.equals(safe) && !composing){
            int p = 0;
            int lim = Math.min(before.length(), safe.length());
            while(p < lim && before.charAt(p) == safe.charAt(p)) p++;
            int q = 0;
            while(q < lim - p && before.charAt(before.length() - 1 - q) == safe.charAt(safe.length() - 1 - q)) q++;
            String inserted = safe.substring(p, safe.length() - q);
            String removed = before.substring(p, before.length() - q);
            if("\n".equals(inserted) && removed.isEmpty()){
                if(externalKeyHandler != null && externalKeyHandler.handleKeyDown(KeyCode.enter)){
                    syncMobileIme();
                    ensureCursorVisible();
                    return;
                }
                int lineStart = p;
                while(lineStart > 0 && before.charAt(lineStart - 1) != '\n') lineStart--;
                int indentEnd = lineStart;
                while(indentEnd < p && (before.charAt(indentEnd) == ' ' || before.charAt(indentEnd) == '\t')) indentEnd++;
                String indent = before.substring(lineStart, indentEnd);
                String lineBefore = before.substring(lineStart, p).trim();
                if(lineBefore.endsWith("{") || lineBefore.endsWith(":")){
                    indent = indent + "  ";
                }
                if(!indent.isEmpty()){
                    String indented = safe.substring(0, p + 1) + indent + safe.substring(p + 1);
                    int newCaret = p + 1 + indent.length();
                    applyProgrammaticEdit(indented, newCaret, newCaret, false, newCaret);
                    return;
                }
            }
        }

        int len = safe.length();
        int s0 = Math.max(0, Math.min(selStart, len));
        int s1 = Math.max(0, Math.min(selEnd, len));
        if(composing){
            composeStart = Math.max(0, Math.min(compStart, len));
            composeEnd = Math.max(composeStart, Math.min(compEnd, len));
        }else{
            clearComposing();
        }
        syncingFromIme = true;
        boolean pm = disableFontMarkup();
        try{
            if(!before.equals(safe)){
                CodeTextArea.super.setText(safe);
            }
            if(s0 != s1){
                setSelection(s0, s1);
            }else{
                clearSelection();
                setCursorPosition(s1);
            }
        }finally{
            restoreFontMarkup(pm);
            syncingFromIme = false;
        }
        if(!before.equals(safe)){
            relexNow(safe);
            invalidateHierarchy();
            if(onTextEdited != null) onTextEdited.get(safe);
            if(!composing){
                if(onCharTyped != null && safe.length() == before.length() + 1 && s1 > 0 && s1 <= safe.length()){
                    onCharTyped.get(safe.charAt(s1 - 1));
                }else if(onImeTextChanged != null){
                    onImeTextChanged.run();
                }
            }
        }
        ensureCursorVisible();
        if(onCaretMoved != null) onCaretMoved.run();
    }

    @Override
    public void imeAction(){
        if(externalKeyHandler != null && externalKeyHandler.handleKeyDown(KeyCode.enter)){
            syncMobileIme();
            return;
        }
        insertAutoIndentedNewline();
        syncMobileIme();
    }

    public float getCodeFontScale(){
        return codeFontScale <= 0.05f ? 1.0f : codeFontScale;
    }

    private void applyVectorFont(){
        Font vf = TsVectorFontCache.get(getCodeFontScale());
        if(vf != null && this.style != null){
            this.style.font = vf;
        }
    }

    /** Returns the active crisp vector font currently used by this editor. */
    public Font getEditorFont(){
        if(this.style != null && this.style.font != null) return this.style.font;
        return Fonts.def;
    }

    public void setCodeFontScale(float scale){
        float clamped = Math.round(Mathf.clamp(scale, 0.65f, 6.0f) * 20f) / 20f;
        if(Math.abs(clamped - this.codeFontScale) < 0.001f) return;
        this.codeFontScale = clamped;
        if(Core.settings != null){
            Core.settings.put(PREF_FONT_SCALE, clamped);
        }
        applyVectorFont();
        updateDisplayText();
        calculateOffsets();
        relexNow(this.text);
        invalidateHierarchy();
        if(onFontScaleChanged != null) onFontScaleChanged.get(clamped);
    }

    public void adjustFontScale(float delta){
        float step = delta;
        if(this.codeFontScale >= 2.0f && Math.abs(delta) <= 0.15f){
            step = delta > 0 ? 0.25f : -0.25f;
        }
        setCodeFontScale(this.codeFontScale + step);
    }

    /** Temporarily applies codeFontScale to the shared font for drawing/metrics, always paired with endScaledFont(). */
    public boolean beginScaledFont(){
        // Vector font in style.font is already rasterized natively at codeFontScale.
        return false;
    }

    public void endScaledFont(){
    }

    public void setFindHighlights(int[] starts, int matchLen, int activeIdx){
        this.findMatchStarts = starts == null ? new int[0] : starts;
        this.findMatchLen = Math.max(0, matchLen);
        this.findActiveIdx = activeIdx;
    }

    public boolean hasSel(){ return hasSelection && selectionStart != cursor; }

    public void copySelectionToClipboard(){
        String sel = getSelection();
        if(sel != null && !sel.isEmpty() && Core.app != null){
            Core.app.setClipboardText(sel);
        }
    }

    public void cutSelectionToClipboard(){
        String sel = getSelection();
        if(sel == null || sel.isEmpty()) return;
        if(Core.app != null) Core.app.setClipboardText(sel);
        insertText("", 0);
    }

    public void pasteFromClipboard(){
        if(Core.app == null) return;
        String clip = Core.app.getClipboardText();
        if(clip != null && !clip.isEmpty()){
            insertText(clip.replace("\r\n", "\n").replace("\r", "\n"), 0);
        }
    }
    public int selStart(){ return selectionStart; }

    /** Sets a directional selection keeping {@code cursor} at {@code activeCursor} (even when selecting upward). */
    public void setDirectionalSelection(int anchor, int activeCursor){
        int len = text == null ? 0 : text.length();
        int a = Mathf.clamp(anchor, 0, len);
        int c = Mathf.clamp(activeCursor, 0, len);
        if(a == c){
            clearSelection();
            setCursorPosition(c);
            return;
        }
        hasSelection = true;
        selectionStart = a;
        cursor = c;
    }

    @Override
    public void draw(){
        boolean scaled = beginScaledFont();
        try{
            super.draw();
        }finally{
            if(scaled) endScaledFont();
        }
    }

    /** Maps local (x, y) coordinates inside CodeTextArea to exact character offset in text. */
    public int charIndexAt(float localX, float localY){
        String t = this.text == null ? "" : this.text;
        if(t.isEmpty()) return 0;
        TsTokenBuffer tb = tokens();
        float lh = getLineHeight();
        Drawable bg = style != null ? style.background : null;
        float topPad = bg != null ? bg.getTopHeight() : 4f;
        float leftPad = bg != null ? bg.getLeftWidth() : 4f;

        int line0 = (int)Math.floor((getHeight() - topPad - localY) / Math.max(1f, lh));
        line0 = Mathf.clamp(line0, 0, Math.max(0, tb.lineCount - 1));
        int lineStart = tb.lineStarts[line0];
        int lineEnd = (line0 + 1 < tb.lineCount) ? Math.max(lineStart, tb.lineStarts[line0 + 1] - 1) : t.length();
        while(lineEnd > lineStart && (t.charAt(lineEnd - 1) == '\n' || t.charAt(lineEnd - 1) == '\r')) lineEnd--;

        float targetX = Math.max(0f, localX - leftPad);
        if(glyphPositions != null && lineStart < glyphPositions.size){
            float baseX = glyphPositions.get(lineStart);
            int best = lineStart;
            float bestDist = Math.abs(targetX);
            int limit = Math.min(lineEnd, glyphPositions.size - 1);
            for(int i = lineStart; i <= limit; i++){
                float gx = glyphPositions.get(i) - baseX;
                float dist = Math.abs(gx - targetX);
                if(dist <= bestDist){
                    bestDist = dist;
                    best = i;
                }
            }
            return Mathf.clamp(best, lineStart, lineEnd);
        }
        return lineStart;
    }

    private void selectWordAt(int idx){
        String t = this.text == null ? "" : this.text;
        if(t.isEmpty()) return;
        int pos = Mathf.clamp(idx, 0, t.length() - 1);
        if(!isWordChar(t.charAt(pos)) && pos > 0 && isWordChar(t.charAt(pos - 1))) pos--;
        if(!isWordChar(t.charAt(pos))){
            setSelection(pos, Math.min(t.length(), pos + 1));
            return;
        }
        int s = pos, e = pos + 1;
        while(s > 0 && isWordChar(t.charAt(s - 1))) s--;
        while(e < t.length() && isWordChar(t.charAt(e))) e++;
        setSelection(s, e);
    }

    private void selectLineAt(int idx){
        String t = this.text == null ? "" : this.text;
        if(t.isEmpty()) return;
        TsTokenBuffer tb = tokens();
        int line0 = Math.max(0, Math.min(tb.lineCount - 1, tb.lineOf(idx) - 1));
        int s = tb.lineStarts[line0];
        int e = (line0 + 1 < tb.lineCount) ? Math.max(s, tb.lineStarts[line0 + 1] - 1) : t.length();
        setSelection(s, e);
    }

    private static boolean isWordChar(char c){
        return Character.isLetterOrDigit(c) || c == '_' || c == '@';
    }

    private static TextFieldStyle createCodeStyle(){
        TextFieldStyle base = Styles.areaField;
        TextFieldStyle s = new TextFieldStyle(base);
        Font vf = TsVectorFontCache.get(1.0f);
        s.font = vf != null ? vf : Fonts.def;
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

    public float getCodeLineSpacing(){
        return codeLineSpacing;
    }

    public int getCodeLineSpacingPercent(){
        return Math.round(codeLineSpacing * 100f);
    }

    public void setCodeLineSpacing(float scale){
        float clamped = Math.round(Mathf.clamp(scale, 1.0f, 2.2f) * 10f) / 10f;
        if(Math.abs(clamped - this.codeLineSpacing) < 0.001f) return;
        this.codeLineSpacing = clamped;
        if(Core.settings != null){
            Core.settings.put(logicsugar.LogicSugarSettings.settingCodeLineSpacing, Math.round(clamped * 100f));
        }
        invalidateHierarchy();
    }

    public void adjustCodeLineSpacing(int deltaPercent){
        setCodeLineSpacing((getCodeLineSpacingPercent() + deltaPercent) / 100f);
    }

    public void refreshLineSpacingFromSettings(){
        float next = logicsugar.LogicSugarSettings.codeLineSpacingScale();
        if(Math.abs(next - this.codeLineSpacing) >= 0.001f){
            this.codeLineSpacing = next;
            invalidateHierarchy();
        }
    }

    public float getLineHeight(){
        Font f = getEditorFont();
        float base = f != null ? f.getLineHeight() : 20f;
        return base * codeLineSpacing;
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
        clearComposing();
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
        syncMobileIme();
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
        // Use measured glyph widths when available; otherwise fall back to conservative char estimate
        if(glyphPositions != null && glyphPositions.size > safe.length()){
            updateMeasuredMaxLineWidth();
        }else{
            int maxChars = 0;
            for(int l = 0; l < tok.lineCount; l++){
                int ls = tok.lineStarts[l];
                int le = (l + 1 < tok.lineCount) ? Math.max(ls, tok.lineStarts[l + 1] - 1) : safe.length();
                int w = 0;
                for(int ci = ls; ci < le; ci++){
                    w += safe.charAt(ci) > 127 ? 2 : 1;
                }
                if(w > maxChars) maxChars = w;
            }
            float avgCharW = Math.max(10f, style != null && style.font != null ? style.font.getSpaceXadvance() * 1.8f * (fontScaleDepth > 0 ? 1f : codeFontScale) : 12f * codeFontScale);
            float estW = maxChars * avgCharW + arc.scene.ui.layout.Scl.scl(56f);
            if(Math.abs(estW - this.maxLineWidth) > 1f){
                this.maxLineWidth = estW;
                invalidateHierarchy();
                if(hostScrollPane != null) hostScrollPane.invalidate();
            }
        }
    }

    @Override
    protected void updateDisplayText(){
        boolean scaled = beginScaledFont();
        boolean pm = disableFontMarkup();
        try{ super.updateDisplayText(); }finally{ restoreFontMarkup(pm); if(scaled) endScaledFont(); }
        updateMeasuredMaxLineWidth();
    }

    private void updateMeasuredMaxLineWidth(){
        if(glyphPositions == null || glyphPositions.size == 0 || highlightTokens == null) return;
        int len = text == null ? 0 : text.length();
        if(highlightTokens.source == null || highlightTokens.source.length() != len) return;
        float measuredMax = 0f;
        for(int l = 0; l < highlightTokens.lineCount; l++){
            int ls = highlightTokens.lineStarts[l];
            int le = (l + 1 < highlightTokens.lineCount)
                ? Math.max(ls, highlightTokens.lineStarts[l + 1] - 1)
                : len;
            float w = glyphX(ls, le);
            if(w > measuredMax) measuredMax = w;
        }
        Drawable bg = style != null ? style.background : null;
        float bgPad = bg != null ? (bg.getLeftWidth() + bg.getRightWidth()) : 0f;
        float pad = bgPad + arc.scene.ui.layout.Scl.scl(48f);
        float nextW = measuredMax + pad;
        if(Math.abs(nextW - this.maxLineWidth) > 1f){
            this.maxLineWidth = nextW;
            invalidateHierarchy();
            if(hostScrollPane != null) hostScrollPane.invalidate();
        }
    }

    @Override
    protected void calculateOffsets(){
        boolean scaled = beginScaledFont();
        boolean prevMarkup = disableFontMarkup();
        try{ super.calculateOffsets(); }finally{ restoreFontMarkup(prevMarkup); if(scaled) endScaledFont(); }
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
        float viewW = 360f;
        if(hostScrollPane != null){
            float sw = hostScrollPane.getScrollWidth();
            viewW = sw > 0f ? sw : Math.max(0f, hostScrollPane.getWidth() - hostScrollPane.getScrollBarWidth());
        }
        return Math.max(viewW, maxLineWidth);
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
        int cur = Math.max(0, Math.min(getCursorPosition(), text.length()));
        int ls = tokens().lineStarts[Math.max(0, Math.min(curLine0, tokens().lineCount - 1))];
        if(glyphPositions != null && cur < glyphPositions.size && ls < glyphPositions.size){
            float cx = Math.max(0f, glyphPositions.get(cur) - glyphPositions.get(ls));
            float sx = hostScrollPane.getScrollX();
            float vw = hostScrollPane.getScrollWidth() > 0f ? hostScrollPane.getScrollWidth() : hostScrollPane.getWidth();
            float marginL = arc.scene.ui.layout.Scl.scl(24f);
            float marginR = arc.scene.ui.layout.Scl.scl(48f);
            if(cx < sx + marginL){
                hostScrollPane.setScrollX(Math.max(0f, cx - arc.scene.ui.layout.Scl.scl(40f)));
            }else if(cx > sx + vw - marginR){
                hostScrollPane.setScrollX(Math.max(0f, cx - vw + arc.scene.ui.layout.Scl.scl(80f)));
            }
        }
    }

    @Override
    public float getPrefHeight(){
        int lines = Math.max(16, getLineCount() + 12);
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
        clearSelection();
        setCursorPosition(res.caret);
        syncMobileIme();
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
            ensureCursorVisible();
            syncMobileIme();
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
    protected void drawSelection(Drawable selection, Font font, float x, float y){
        // Rendered with exact token/glyph alignment and scaled coordinates inside drawText().
    }

    @Override
    protected void drawCursor(Drawable cursorPatch, Font font, float x, float y){
        if(cursorPatch == null || font == null) return;
        float lh = getLineHeight();
        float glyphH = font.getLineHeight();
        float textOffsetY = (lh - glyphH) * 0.5f;
        int cur = Math.max(0, Math.min(getCursorPosition(), text == null ? 0 : text.length()));
        TsTokenBuffer tb = tokens();
        int line0 = Math.max(0, Math.min(tb.lineOf(cur) - 1, Math.max(0, tb.lineCount - 1)));
        int ls = tb.lineStarts[line0];
        float cx = x + glyphX(ls, cur) + font.getData().cursorX;
        float cy = y - font.getDescent() / 2f - line0 * lh - textOffsetY - glyphH;
        cursorPatch.draw(cx, cy, cursorPatch.getMinWidth(), glyphH);
    }

    @Override
    protected void drawText(Font font, float x, float y){
        firstLineShowing = 0;
        boolean prevMarkup = font.getData().markupEnabled;
        Color fc = font.getColor();
        float savedR = fc.r, savedG = fc.g, savedB = fc.b, savedA = fc.a;
        font.getData().markupEnabled = false;
        try{
        float lh = getLineHeight();
        float glyphH = font.getLineHeight();
        float textOffsetY = (lh - glyphH) * 0.5f;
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
            if(composeStart >= 0 && composeEnd > composeStart){
                int lsC = tokens().lineStarts[line0];
                int leC = (line0 + 1 < totalLines) ? Math.max(lsC, tokens().lineStarts[line0 + 1] - 1) : text.length();
                int c0 = Math.max(composeStart, lsC);
                int c1 = Math.min(composeEnd, leC);
                if(c1 > c0){
                    float cx0 = x + glyphX(lsC, c0);
                    float cx1 = x + glyphX(lsC, c1);
                    float cw = Math.max(4f, cx1 - cx0);
                    Draw.color(COL_COMPOSING_BG);
                    Tex.whiteui.draw(cx0, lineBottomY, cw, lh);
                    Draw.color(COL_COMPOSING_LINE);
                    Tex.whiteui.draw(cx0, lineBottomY, cw, Math.max(1.5f, arc.scene.ui.layout.Scl.scl(1.5f)));
                }
            }
            if(findMatchLen > 0 && findMatchStarts.length > 0){
                int ls = tokens().lineStarts[line0];
                int le = (line0 + 1 < totalLines) ? tokens().lineStarts[line0 + 1] : text.length();
                float baseGx = (glyphPositions != null && ls < glyphPositions.size) ? glyphPositions.get(ls) : 0f;
                for(int mi = 0; mi < findMatchStarts.length; mi++){
                    int ms = findMatchStarts[mi];
                    if(ms >= le) break;
                    int me = Math.min(ms + findMatchLen, le);
                    if(me <= ls) continue;
                    int clampedS = Math.max(ms, ls);
                    float gx1 = (glyphPositions != null && clampedS < glyphPositions.size) ? glyphPositions.get(clampedS) - baseGx : 0f;
                    float gx2 = (glyphPositions != null && me < glyphPositions.size) ? glyphPositions.get(me) - baseGx : gx1 + 12f;
                    Draw.color(mi == findActiveIdx ? COL_FIND_ACTIVE : COL_FIND_MATCH);
                    Tex.whiteui.draw(x + gx1, lineBottomY, Math.max(4f, gx2 - gx1), lh);
                }
            }
        }

        // 1b. Draw crisp translucent selection background across single-line and multi-line selections
        if(hasSelection && selectionStart != cursor){
            int textLen = text != null ? text.length() : 0;
            int selMin = Math.max(0, Math.min(Math.min(selectionStart, cursor), textLen));
            int selMax = Math.max(0, Math.min(Math.max(selectionStart, cursor), textLen));
            if(selMax > selMin){
                float nlPad = 10f * getCodeFontScale();
                Draw.color(COL_SELECTION_BG);
                for(int line0 = firstVis; line0 <= lastVis; line0++){
                    int ls = highlightTokens.lineStarts[Math.min(line0, highlightTokens.lineCount - 1)];
                    int nextLs = (line0 + 1 < highlightTokens.lineCount) ? highlightTokens.lineStarts[line0 + 1] : textLen;
                    int le = (line0 + 1 < highlightTokens.lineCount) ? Math.max(ls, nextLs - 1) : textLen;
                    if(selMax <= ls) break;
                    if(selMin >= nextLs && selMin > le) continue;
                    int segS = Math.max(selMin, ls);
                    int segE = Math.min(selMax, le);
                    float sx = x + glyphX(ls, segS);
                    float ex = x + glyphX(ls, segE);
                    if(selMax > le) ex += nlPad;
                    float w = Math.max(4f, ex - sx);
                    float lineBottomY = y - (line0 + 1) * lh;
                    Tex.whiteui.draw(sx, lineBottomY, w, lh);
                }
                Draw.color();

                // Draw crisp draggable left & right selection handles on mobile
                if(mindustry.Vars.mobile){
                    int sLine0 = Math.max(0, Math.min(highlightTokens.lineOf(selMin) - 1, highlightTokens.lineCount - 1));
                    int eLine0 = Math.max(0, Math.min(highlightTokens.lineOf(selMax) - 1, highlightTokens.lineCount - 1));
                    int sLs = highlightTokens.lineStarts[sLine0];
                    int eLs = highlightTokens.lineStarts[eLine0];
                    float leftX = x + glyphX(sLs, selMin);
                    float leftBotY = y - (sLine0 + 1) * lh;
                    float rightX = x + glyphX(eLs, selMax);
                    float rightBotY = y - (eLine0 + 1) * lh;

                    float stemW = Math.max(2f, arc.scene.ui.layout.Scl.scl(2.2f));
                    float knob = arc.scene.ui.layout.Scl.scl(15f);
                    float shift = arc.scene.ui.layout.Scl.scl(4f);

                    float leftKnobX = Math.max(this.x + arc.scene.ui.layout.Scl.scl(1f), leftX - knob + shift);
                    Draw.color(RustwrightTheme.ACCENT_BLUE);
                    Tex.whiteui.draw(leftX - stemW * 0.5f, leftBotY - knob * 0.3f, stemW, lh + knob * 0.3f);
                    handleKnobDrawable.draw(leftKnobX, leftBotY - knob, knob, knob);
                    Tex.whiteui.draw(rightX - stemW * 0.5f, rightBotY - knob * 0.3f, stemW, lh + knob * 0.3f);
                    handleKnobDrawable.draw(rightX - shift, rightBotY - knob, knob, knob);
                    Draw.color();

                    leftHandleLocalX = (leftKnobX + knob * 0.5f) - this.x;
                    leftHandleLocalY = (leftBotY - knob * 0.5f) - this.y;
                    rightHandleLocalX = (rightX + knob * 0.5f - shift) - this.x;
                    rightHandleLocalY = (rightBotY - knob * 0.5f) - this.y;
                    selectionHandlesValid = true;
                }else{
                    selectionHandlesValid = false;
                }
            }else{
                selectionHandlesValid = false;
            }
        }else{
            selectionHandlesValid = false;
        }

        // 1c. Draw block vertical guide lines (Python indent blocks & TS/C++ brace blocks)
        drawBlockGuides(font, x, y, lh, firstVis, lastVis);

        // 1d. Update matching bracket pair offsets (highlighted directly on the bracket glyphs below)
        updateMatchingBrackets();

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
            float lineY = y - line0 * lh - textOffsetY;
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
                    drawTokenSpan(font, src, x, lineY, lineStart, cursorDraw, ts);
                }

                boolean matchedBracket = (ts == cachedBracketOpen || ts == cachedBracketClose) && te == ts + 1;
                if(matchedBracket){
                    font.setColor(COL_BRACKET_CHAR);
                    drawTokenSpan(font, src, x, lineY, lineStart, ts, te);
                    drawTokenSpan(font, src, x + 0.6f, lineY, lineStart, ts, te);
                }else{
                    font.setColor(colorForToken(t));
                    drawTokenSpan(font, src, x, lineY, lineStart, ts, te);
                }
                cursorDraw = te;
            }

            if(cursorDraw < lineEnd){
                font.setColor(COL_TEXT);
                drawTokenSpan(font, src, x, lineY, lineStart, cursorDraw, lineEnd);
            }
        }

        }finally{
            font.setColor(savedR, savedG, savedB, savedA);
            font.getData().markupEnabled = prevMarkup;
            Draw.color();
        }
    }

    private void drawTokenSpan(Font font, String src, float x, float lineY, int lineStart, int start, int end){
        float drawX = x + glyphX(lineStart, start);
        Font.FontData data = font.getData();
        if(data != null && start < end){
            Font.Glyph g = data.getGlyph(src.charAt(start));
            if(g != null && !g.fixedWidth){
                // FontData.getGlyphs() shifts the first glyph of every draw() call by
                // (-g.xoffset * scaleX - padLeft). Compensate so negative-LSB glyphs like 'j'
                // in jump() align with glyphX/cursor/selection without shifting right.
                drawX += g.xoffset * data.scaleX + data.padLeft;
            }
        }
        font.draw(src, drawX, lineY, start, end, 0f, arc.util.Align.left, false);
    }

    private float glyphX(int lineStart, int offset){
        if(glyphPositions == null || glyphPositions.size == 0) return 0f;
        int ls = Math.max(0, Math.min(lineStart, glyphPositions.size - 1));
        int off = Math.max(ls, Math.min(offset, glyphPositions.size - 1));
        return Math.max(0f, glyphPositions.get(off) - glyphPositions.get(ls));
    }

    // ===== Block Guide Color Settings =====

    public static String normalizeGuideHex(String raw){
        if(raw == null) return DEFAULT_BLOCK_GUIDE_HEX;
        String trimmed = raw.trim().toLowerCase(java.util.Locale.ROOT);
        if(trimmed.isEmpty() || "none".equals(trimmed) || "off".equals(trimmed)) return "none";
        if(trimmed.startsWith("#")) trimmed = trimmed.substring(1);
        if(trimmed.length() == 8) trimmed = trimmed.substring(0, 6);
        if(trimmed.length() != 6) return null;
        for(int i = 0; i < 6; i++){
            char c = trimmed.charAt(i);
            boolean hex = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f');
            if(!hex) return null;
        }
        return trimmed;
    }

    public static String getBlockGuideColorHex(){
        if(cachedGuideHex == null){
            String saved = DEFAULT_BLOCK_GUIDE_HEX;
            try{
                if(Core.settings != null){
                    saved = Core.settings.getString(PREF_BLOCK_GUIDE_COLOR, DEFAULT_BLOCK_GUIDE_HEX);
                }
            }catch(Throwable ignored){}
            String norm = normalizeGuideHex(saved);
            cachedGuideHex = norm != null ? norm : DEFAULT_BLOCK_GUIDE_HEX;
            applyGuideColors(cachedGuideHex);
        }
        return cachedGuideHex;
    }

    public static boolean isBlockGuideEnabled(){
        return !"none".equals(getBlockGuideColorHex());
    }

    public static boolean setBlockGuideColorHex(String raw){
        String norm = normalizeGuideHex(raw);
        if(norm == null) return false;
        cachedGuideHex = norm;
        applyGuideColors(norm);
        try{
            if(Core.settings != null){
                Core.settings.put(PREF_BLOCK_GUIDE_COLOR, norm);
            }
        }catch(Throwable ignored){}
        return true;
    }

    private static void applyGuideColors(String hex){
        if("none".equals(hex)) return;
        try{
            Color base = Color.valueOf(hex);
            guideActiveColor.set(base).a(0.85f);
            guideOuterColor.set(base).a(0.30f);
        }catch(Throwable ignored){
            guideActiveColor.set(Color.valueOf(DEFAULT_BLOCK_GUIDE_HEX)).a(0.85f);
            guideOuterColor.set(Color.valueOf(DEFAULT_BLOCK_GUIDE_HEX)).a(0.30f);
        }
    }

    /** Builds a reusable block-guide color preset + custom hex picker row for desktop & mobile More menus. */
    public static void buildBlockGuideColorRow(arc.scene.ui.layout.Table parent, boolean mobileStyle){
        float rowW = mobileStyle ? 276f : 264f;
        arc.scene.style.Drawable bg = mobileStyle
            ? RustwrightTheme.roundRect(RustwrightTheme.BG_PILL, RustwrightTheme.BORDER_CARD, 8, 1f)
            : mindustry.ui.Styles.black6;
        parent.table(bg, box -> {
            box.left().margin(6f, 8f, 6f, 8f);
            String curHex = getBlockGuideColorHex();
            arc.scene.ui.Label title = new arc.scene.ui.Label(
                logicsugar.assist.L10n.text("logicsugar.ts.blockGuideColor", "Block Guide"),
                mindustry.ui.Styles.defaultLabel);
            title.setFontScale(0.86f);
            if(mobileStyle) title.setColor(RustwrightTheme.TEXT_PRIMARY);
            arc.scene.ui.Label curLbl = new arc.scene.ui.Label(
                "none".equals(curHex) ? logicsugar.assist.L10n.text("logicsugar.ts.blockGuide.off", "Off") : ("#" + curHex),
                mindustry.ui.Styles.defaultLabel);
            curLbl.setFontScale(0.82f);
            if(!"none".equals(curHex)){
                try{ curLbl.setColor(Color.valueOf(curHex)); }catch(Throwable ignored){}
            }else{
                curLbl.setColor(Color.gray);
            }
            box.table(hdr -> {
                hdr.left();
                hdr.add(title).left().growX();
                hdr.add(curLbl).right();
            }).growX().padBottom(4f).row();

            arc.scene.ui.TextField hexField = new arc.scene.ui.TextField("none".equals(curHex) ? ("#" + DEFAULT_BLOCK_GUIDE_HEX) : ("#" + curHex));
            hexField.setMaxLength(7);

            Runnable refreshLabel = () -> {
                String h = getBlockGuideColorHex();
                if("none".equals(h)){
                    curLbl.setText(logicsugar.assist.L10n.text("logicsugar.ts.blockGuide.off", "Off"));
                    curLbl.setColor(Color.gray);
                }else{
                    curLbl.setText("#" + h);
                    try{ curLbl.setColor(Color.valueOf(h)); }catch(Throwable ignored){}
                    hexField.setText("#" + h);
                }
            };

            box.table(swatches -> {
                swatches.left();
                for(String preset : BLOCK_GUIDE_PRESETS){
                    Color pc = Color.valueOf(preset);
                    arc.scene.ui.TextButton btn = swatches.button("", mindustry.ui.Styles.flatBordert, () -> {
                        setBlockGuideColorHex(preset);
                        refreshLabel.run();
                    }).size(26f, 26f).padRight(4f).get();
                    btn.clearChildren();
                    btn.image(Tex.whiteui).color(pc).size(18f, 18f);
                }
                arc.scene.ui.TextButton offBtn = swatches.button(logicsugar.assist.L10n.text("logicsugar.ts.blockGuide.off", "Off"), mindustry.ui.Styles.flatBordert, () -> {
                    setBlockGuideColorHex("none");
                    refreshLabel.run();
                }).height(28f).minWidth(54f).get();
                offBtn.getLabel().setWrap(false);
                offBtn.getLabelCell().padLeft(6f).padRight(6f);
            }).left().growX().padTop(2f).padBottom(6f).row();

            box.table(custom -> {
                custom.left();
                custom.add(hexField).growX().height(30f).padRight(4f);
                arc.scene.ui.TextButton applyBtn = custom.button(logicsugar.assist.L10n.text("logicsugar.ts.blockGuide.apply", "Apply"), mindustry.ui.Styles.flatBordert, () -> {
                    if(setBlockGuideColorHex(hexField.getText())){
                        refreshLabel.run();
                    }
                }).height(30f).minWidth(64f).get();
                applyBtn.getLabel().setWrap(false);
                applyBtn.getLabelCell().padLeft(6f).padRight(6f);
            }).growX();
        }).width(rowW).pad(4f).row();
    }

    // ===== Bracket Pair Matching =====

    private void updateMatchingBrackets(){
        if(highlightTokens == null || highlightTokens.source == null){
            cachedBracketOpen = -1;
            cachedBracketClose = -1;
            return;
        }
        String src = highlightTokens.source;
        int cur = Math.max(0, Math.min(getCursorPosition(), src.length()));
        if(cachedBracketSource != src || cachedBracketCursor != cur){
            cachedBracketSource = src;
            cachedBracketCursor = cur;
            int[] pair = findMatchingBrackets(src, highlightTokens, cur);
            if(pair != null){
                cachedBracketOpen = pair[0];
                cachedBracketClose = pair[1];
            }else{
                cachedBracketOpen = -1;
                cachedBracketClose = -1;
            }
        }
    }

    /**
     * Finds the matching bracket pair ({@code ()}, {@code {}}, {@code []}) for the given cursor
     * offset, skipping strings and comments via {@code tb}. Checks brackets immediately adjacent
     * to the cursor first ({@code cursor - 1}, then {@code cursor}), and falls back to the
     * innermost enclosing bracket pair when the cursor is inside brackets.
     *
     * @return {@code int[]{openOffset, closeOffset}} or {@code null} if no pair matches.
     */
    public static int[] findMatchingBrackets(String src, TsTokenBuffer tb, int cursor){
        if(src == null || src.isEmpty() || tb == null || tb.count == 0) return null;
        int len = src.length();
        int cur = Math.max(0, Math.min(cursor, len));

        // 1. Check bracket immediately to the left of cursor, then immediately to the right
        if(cur > 0){
            int tokIdx = findBracketTokenAt(tb, cur - 1);
            if(tokIdx >= 0){
                int[] pair = matchBracketToken(tb, tokIdx);
                if(pair != null) return pair;
            }
        }
        if(cur < len){
            int tokIdx = findBracketTokenAt(tb, cur);
            if(tokIdx >= 0){
                int[] pair = matchBracketToken(tb, tokIdx);
                if(pair != null) return pair;
            }
        }

        // 2. Cursor is inside brackets: find innermost enclosing opening bracket before cur
        int parenDepth = 0, braceDepth = 0, bracketDepth = 0;
        for(int i = tb.count - 1; i >= 0; i--){
            if(tb.starts[i] >= cur) continue;
            int k = tb.kinds[i];
            if(k == TsTokenBuffer.RPAREN) parenDepth++;
            else if(k == TsTokenBuffer.RBRACE) braceDepth++;
            else if(k == TsTokenBuffer.RBRACKET) bracketDepth++;
            else if(k == TsTokenBuffer.LPAREN){
                if(parenDepth > 0) parenDepth--;
                else return matchBracketToken(tb, i);
            }else if(k == TsTokenBuffer.LBRACE){
                if(braceDepth > 0) braceDepth--;
                else return matchBracketToken(tb, i);
            }else if(k == TsTokenBuffer.LBRACKET){
                if(bracketDepth > 0) bracketDepth--;
                else return matchBracketToken(tb, i);
            }
        }
        return null;
    }

    private static int findBracketTokenAt(TsTokenBuffer tb, int offset){
        int lo = 0, hi = tb.count - 1;
        while(lo <= hi){
            int mid = (lo + hi) >>> 1;
            int s = tb.starts[mid];
            int e = tb.ends[mid];
            if(offset < s){
                hi = mid - 1;
            }else if(offset >= e){
                lo = mid + 1;
            }else{
                int k = tb.kinds[mid];
                if(k == TsTokenBuffer.LPAREN || k == TsTokenBuffer.RPAREN
                    || k == TsTokenBuffer.LBRACE || k == TsTokenBuffer.RBRACE
                    || k == TsTokenBuffer.LBRACKET || k == TsTokenBuffer.RBRACKET){
                    return mid;
                }
                return -1;
            }
        }
        return -1;
    }

    private static int[] matchBracketToken(TsTokenBuffer tb, int tokIdx){
        int kind = tb.kinds[tokIdx];
        int openKind, closeKind;
        boolean forward;
        if(kind == TsTokenBuffer.LPAREN){ openKind = TsTokenBuffer.LPAREN; closeKind = TsTokenBuffer.RPAREN; forward = true; }
        else if(kind == TsTokenBuffer.RPAREN){ openKind = TsTokenBuffer.LPAREN; closeKind = TsTokenBuffer.RPAREN; forward = false; }
        else if(kind == TsTokenBuffer.LBRACE){ openKind = TsTokenBuffer.LBRACE; closeKind = TsTokenBuffer.RBRACE; forward = true; }
        else if(kind == TsTokenBuffer.RBRACE){ openKind = TsTokenBuffer.LBRACE; closeKind = TsTokenBuffer.RBRACE; forward = false; }
        else if(kind == TsTokenBuffer.LBRACKET){ openKind = TsTokenBuffer.LBRACKET; closeKind = TsTokenBuffer.RBRACKET; forward = true; }
        else if(kind == TsTokenBuffer.RBRACKET){ openKind = TsTokenBuffer.LBRACKET; closeKind = TsTokenBuffer.RBRACKET; forward = false; }
        else return null;

        int[] stack = new int[32];
        int sp = 0;
        stack[sp++] = forward ? closeKind : openKind;
        if(forward){
            for(int i = tokIdx + 1; i < tb.count; i++){
                int k = tb.kinds[i];
                if(k == TsTokenBuffer.LPAREN || k == TsTokenBuffer.LBRACE || k == TsTokenBuffer.LBRACKET){
                    if(sp >= stack.length) stack = java.util.Arrays.copyOf(stack, stack.length * 2);
                    stack[sp++] = (k == TsTokenBuffer.LPAREN) ? TsTokenBuffer.RPAREN
                        : (k == TsTokenBuffer.LBRACE ? TsTokenBuffer.RBRACE : TsTokenBuffer.RBRACKET);
                }else if(k == TsTokenBuffer.RPAREN || k == TsTokenBuffer.RBRACE || k == TsTokenBuffer.RBRACKET){
                    if(sp == 0 || stack[sp - 1] != k) return null;
                    sp--;
                    if(sp == 0) return new int[]{tb.starts[tokIdx], tb.starts[i]};
                }
            }
        }else{
            for(int i = tokIdx - 1; i >= 0; i--){
                int k = tb.kinds[i];
                if(k == TsTokenBuffer.RPAREN || k == TsTokenBuffer.RBRACE || k == TsTokenBuffer.RBRACKET){
                    if(sp >= stack.length) stack = java.util.Arrays.copyOf(stack, stack.length * 2);
                    stack[sp++] = (k == TsTokenBuffer.RPAREN) ? TsTokenBuffer.LPAREN
                        : (k == TsTokenBuffer.RBRACE ? TsTokenBuffer.LBRACE : TsTokenBuffer.LBRACKET);
                }else if(k == TsTokenBuffer.LPAREN || k == TsTokenBuffer.LBRACE || k == TsTokenBuffer.LBRACKET){
                    if(sp == 0 || stack[sp - 1] != k) return null;
                    sp--;
                    if(sp == 0) return new int[]{tb.starts[i], tb.starts[tokIdx]};
                }
            }
        }
        return null;
    }

    // ===== Block Vertical Guide Lines =====

    private void drawBlockGuides(Font font, float x, float y, float lh, int firstVis, int lastVis){
        if(!isBlockGuideEnabled() || highlightTokens == null || highlightTokens.source == null) return;
        String src = highlightTokens.source;
        CodeLanguage lang = getLanguage();
        int cur = Math.max(0, Math.min(getCursorPosition(), src.length()));
        if(cachedGuideSource != src || cachedGuideLang != lang || cachedGuideCursor != cur){
            cachedGuideSource = src;
            cachedGuideLang = lang;
            cachedGuideCursor = cur;
            cachedBlockGuides = computeBlockGuides(src, highlightTokens, lang, cur);
        }
        if(cachedBlockGuides == null || cachedBlockGuides.isEmpty()) return;

        float spaceW = 8f * getCodeFontScale();
        Font.FontData data = font != null ? font.getData() : null;
        if(data != null){
            Font.Glyph sp = data.getGlyph(' ');
            if(sp != null && sp.xadvance > 0) spaceW = sp.xadvance * data.scaleX;
        }
        float activeW = Math.max(1.5f, arc.scene.ui.layout.Scl.scl(1.8f));
        float outerW = Math.max(1f, arc.scene.ui.layout.Scl.scl(1.1f));

        for(int i = 0; i < cachedBlockGuides.size(); i++){
            BlockGuide g = cachedBlockGuides.get(i);
            int spanStart = g.startLine0 + 1;
            int spanEnd = g.pythonBlock ? g.endLine0 : Math.max(spanStart, g.endLine0 - 1);
            if(spanStart > spanEnd) continue;
            int drawStart = Math.max(firstVis, spanStart);
            int drawEnd = Math.min(lastVis, spanEnd);
            if(drawStart > drawEnd) continue;
            float gx = x + g.indentCols * spaceW + 1f;
            float topY = y - drawStart * lh;
            float botY = y - (drawEnd + 1) * lh;
            float h = topY - botY;
            if(h <= 0f) continue;
            Draw.color(g.active ? guideActiveColor : guideOuterColor);
            Tex.whiteui.draw(gx, botY, g.active ? activeW : outerW, h);
        }
        Draw.color();
    }

    /**
     * Computes vertical block guide lines enclosing the cursor: Python indentation blocks in
     * Python mode, and brace blocks ({@code { ... }}) in TS/C++ modes. The innermost enclosing
     * block is marked {@code active = true}; outer enclosing blocks are marked {@code active = false}.
     */
    public static List<BlockGuide> computeBlockGuides(String src, TsTokenBuffer tb, CodeLanguage lang, int cursor){
        if(src == null || src.isEmpty() || tb == null || tb.lineCount <= 1) return Collections.emptyList();
        int cur = Math.max(0, Math.min(cursor, src.length()));
        int curLine0 = Math.max(0, Math.min(tb.lineOf(cur) - 1, tb.lineCount - 1));

        List<BlockGuide> enclosing = new ArrayList<>();
        if(lang == CodeLanguage.PYTHON){
            int nLines = tb.lineCount;
            int[] indents = new int[nLines];
            boolean[] blankOrComment = new boolean[nLines];
            for(int ln = 0; ln < nLines; ln++){
                int ls = tb.lineStarts[ln];
                int le = (ln + 1 < nLines) ? Math.max(ls, tb.lineStarts[ln + 1] - 1) : src.length();
                int col = 0;
                int idx = ls;
                while(idx < le){
                    char c = src.charAt(idx);
                    if(c == ' '){ col++; idx++; }
                    else if(c == '\t'){ col += 2; idx++; }
                    else break;
                }
                indents[ln] = col;
                blankOrComment[ln] = (idx >= le) || src.charAt(idx) == '#';
            }

            // Build all indentation blocks via stack
            int[] stackHeader = new int[nLines];
            int[] stackIndent = new int[nLines];
            int sp = 0;
            int prevCodeLine = -1;
            int prevIndent = 0;
            List<int[]> allBlocks = new ArrayList<>(); // {startLine0, endLine0, indentCols}

            for(int ln = 0; ln < nLines; ln++){
                if(blankOrComment[ln]) continue;
                int ind = indents[ln];
                if(prevCodeLine >= 0 && ind > prevIndent){
                    stackHeader[sp] = prevCodeLine;
                    stackIndent[sp] = prevIndent;
                    sp++;
                }else{
                    while(sp > 0 && ind <= stackIndent[sp - 1]){
                        sp--;
                        allBlocks.add(new int[]{stackHeader[sp], prevCodeLine, stackIndent[sp]});
                    }
                }
                prevCodeLine = ln;
                prevIndent = ind;
            }
            while(sp > 0){
                sp--;
                if(prevCodeLine >= stackHeader[sp]){
                    allBlocks.add(new int[]{stackHeader[sp], prevCodeLine, stackIndent[sp]});
                }
            }

            // Filter blocks containing curLine0
            int bestStart = -1;
            int bestIdx = -1;
            List<int[]> matched = new ArrayList<>();
            for(int[] b : allBlocks){
                if(curLine0 >= b[0] && curLine0 <= b[1]){
                    matched.add(b);
                    if(b[0] > bestStart){
                        bestStart = b[0];
                        bestIdx = matched.size() - 1;
                    }
                }
            }
            for(int i = 0; i < matched.size(); i++){
                int[] b = matched.get(i);
                enclosing.add(new BlockGuide(b[0], b[1], b[2], i == bestIdx, true));
            }
        }else{
            // TS / C++: match { ... } tokens skipping strings & comments
            int[] openStack = new int[Math.max(16, tb.count / 4 + 4)];
            int sp = 0;
            List<int[]> matched = new ArrayList<>(); // {openLine0, closeLine0, indentCols}
            int bestStart = -1;
            int bestIdx = -1;
            for(int i = 0; i < tb.count; i++){
                int k = tb.kinds[i];
                if(k == TsTokenBuffer.LBRACE){
                    if(sp >= openStack.length){
                        openStack = java.util.Arrays.copyOf(openStack, openStack.length * 2);
                    }
                    openStack[sp++] = i;
                }else if(k == TsTokenBuffer.RBRACE && sp > 0){
                    int openTok = openStack[--sp];
                    int openLine0 = Math.max(0, tb.lineOf(tb.starts[openTok]) - 1);
                    int closeLine0 = Math.max(0, tb.lineOf(tb.starts[i]) - 1);
                    if(closeLine0 > openLine0 && curLine0 >= openLine0 && curLine0 <= closeLine0){
                        int ls = tb.lineStarts[openLine0];
                        int le = (openLine0 + 1 < tb.lineCount) ? Math.max(ls, tb.lineStarts[openLine0 + 1] - 1) : src.length();
                        int col = 0;
                        for(int pIdx = ls; pIdx < le; pIdx++){
                            char c = src.charAt(pIdx);
                            if(c == ' ') col++;
                            else if(c == '\t') col += 2;
                            else break;
                        }
                        matched.add(new int[]{openLine0, closeLine0, col});
                        if(openLine0 > bestStart){
                            bestStart = openLine0;
                            bestIdx = matched.size() - 1;
                        }
                    }
                }
            }
            for(int i = 0; i < matched.size(); i++){
                int[] b = matched.get(i);
                enclosing.add(new BlockGuide(b[0], b[1], b[2], i == bestIdx, false));
            }
        }
        return enclosing;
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
            private boolean baseOwnsTouch = false;

            @Override
            public boolean keyDown(InputEvent event, KeyCode keycode){
                if(!hasKeyboardFocus()){
                    cancelKeyRepeat();
                    return false;
                }
                if(externalKeyHandler != null && externalKeyHandler.handleKeyDown(keycode)){
                    if(keycode == KeyCode.tab) suppressNextTabTyped = true;
                    if(keycode == KeyCode.enter) suppressNextNewlineTyped = true;
                    cancelKeyRepeat();
                    if(event != null) event.stop();
                    return true;
                }

                boolean ctrl = Core.input.ctrl();
                if(ctrl && keycode == KeyCode.space){
                    if(onTriggerAutocomplete != null) onTriggerAutocomplete.run();
                    cancelKeyRepeat();
                    if(event != null) event.stop();
                    return true;
                }
                if(ctrl && keycode == KeyCode.z){
                    if(Core.input.shift()){
                        if(onRedoRequested != null) onRedoRequested.run();
                    }else{
                        if(onUndoRequested != null) onUndoRequested.run();
                    }
                    cancelKeyRepeat();
                    if(event != null) event.stop();
                    return true;
                }
                if(ctrl && keycode == KeyCode.y){
                    if(onRedoRequested != null) onRedoRequested.run();
                    cancelKeyRepeat();
                    if(event != null) event.stop();
                    return true;
                }
                if(ctrl && keycode == KeyCode.a){
                    selectAll();
                    if(onCaretMoved != null) onCaretMoved.run();
                    cancelKeyRepeat();
                    if(event != null) event.stop();
                    return true;
                }
                if(ctrl && (keycode == KeyCode.equals || keycode == KeyCode.plus)){
                    adjustFontScale(0.1f);
                    cancelKeyRepeat();
                    if(event != null) event.stop();
                    return true;
                }
                if(ctrl && keycode == KeyCode.minus){
                    adjustFontScale(-0.1f);
                    cancelKeyRepeat();
                    if(event != null) event.stop();
                    return true;
                }
                if(ctrl && (keycode == KeyCode.num0 || keycode == KeyCode.numpad0)){
                    setCodeFontScale(1.0f);
                    cancelKeyRepeat();
                    if(event != null) event.stop();
                    return true;
                }
                if(ctrl && keycode == KeyCode.f){
                    if(onOpenFind != null) onOpenFind.run();
                    cancelKeyRepeat();
                    if(event != null) event.stop();
                    return true;
                }
                if(ctrl && keycode == KeyCode.h){
                    if(onOpenReplace != null) onOpenReplace.run();
                    cancelKeyRepeat();
                    if(event != null) event.stop();
                    return true;
                }
                if(ctrl && keycode == KeyCode.slash){
                    toggleLineComment();
                    cancelKeyRepeat();
                    if(event != null) event.stop();
                    return true;
                }
                if(ctrl && keycode == KeyCode.d){
                    duplicateLineOrSelection();
                    cancelKeyRepeat();
                    if(event != null) event.stop();
                    return true;
                }
                if(ctrl && (keycode == KeyCode.home || keycode == KeyCode.end)){
                    int target = keycode == KeyCode.home ? 0 : getText().length();
                    boolean shift = Core.input.shift();
                    if(shift){
                        int anchor = hasSel() ? selStart() : getCursorPosition();
                        setDirectionalSelection(anchor, target);
                    }else{
                        clearSelection();
                        setCursorPosition(target);
                    }
                    ensureCursorVisible();
                    if(onCaretMoved != null) onCaretMoved.run();
                    cancelKeyRepeat();
                    if(event != null) event.stop();
                    return true;
                }
                if(keycode == KeyCode.tab){
                    suppressNextTabTyped = true;
                    indentOrUnindentSelection(Core.input.shift());
                    cancelKeyRepeat();
                    if(event != null) event.stop();
                    return true;
                }
                if(keycode == KeyCode.up || keycode == KeyCode.down){
                    moveCursorLineBy(keycode == KeyCode.up ? -1 : 1, Core.input.shift());
                    cancelKeyRepeat();
                    if(event != null) event.stop();
                    return true;
                }
                if(keycode == KeyCode.enter){
                    suppressNextNewlineTyped = true;
                    insertAutoIndentedNewline();
                    cancelKeyRepeat();
                    if(event != null) event.stop();
                    return true;
                }
                if(keycode == KeyCode.escape){
                    if(hasSelection){
                        clearSelection();
                        cancelKeyRepeat();
                    if(event != null) event.stop();
                        return true;
                    }
                    if(Core.scene != null && Core.scene.getKeyboardFocus() == CodeTextArea.this){
                        Core.scene.setKeyboardFocus(null);
                        cancelKeyRepeat();
                    if(event != null) event.stop();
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
                        int crBefore = 0;
                        int scanEnd = Math.min(cur, after.length());
                        for(int ci = 0; ci < scanEnd; ci++) if(after.charAt(ci) == '\r') crBefore++;
                        after = after.replace("\r\n", "\n").replace("\r", "\n");
                        boolean pmCr = disableFontMarkup();
                        try{ CodeTextArea.super.setText(after); }finally{ restoreFontMarkup(pmCr); }
                        setCursorPosition(Math.max(0, Math.min(cur - crBefore, after.length())));
                    }
                    relexNow(after);
                    invalidateHierarchy();
                    if(onTextEdited != null) onTextEdited.get(after);
                    if(onImeTextChanged != null) onImeTextChanged.run();
                }
                ensureCursorVisible();
                if(onCaretMoved != null) onCaretMoved.run();
                return handled;
            }

            @Override
            public boolean keyUp(InputEvent event, KeyCode keycode){
                return base.keyUp(event, keycode);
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
                if(pointer > 0) return false;
                draggedDuringTouch = false;
                // Prevent base.touchDown from calling Core.input.setOnscreenKeyboardVisible(true)
                // on GLSurfaceView when MobileImeBridge owns the soft keyboard.
                hasInputDialog = MobileImeBridge.get().isAvailable();

                // Workbench parity on mobile: touchDown does NOT move caret or raise IME so
                // scrolling never interrupts composing text or triggers restartInput().
                if(mindustry.Vars.mobile && button == KeyCode.mouseLeft){
                    // Check if finger grabbed either draggable selection handle first (generous 28dp hit radius)
                    if(selectionHandlesValid && hasSelection && selectionStart != cursor){
                        float hitR = arc.scene.ui.layout.Scl.scl(28f);
                        float dL = (x - leftHandleLocalX) * (x - leftHandleLocalX) + (y - leftHandleLocalY) * (y - leftHandleLocalY);
                        float dR = (x - rightHandleLocalX) * (x - rightHandleLocalX) + (y - rightHandleLocalY) * (y - rightHandleLocalY);
                        float hitR2 = hitR * hitR;
                        if(dL <= hitR2 || dR <= hitR2){
                            int textLen = text != null ? text.length() : 0;
                            int selMin = Math.max(0, Math.min(Math.min(selectionStart, cursor), textLen));
                            int selMax = Math.max(0, Math.min(Math.max(selectionStart, cursor), textLen));
                            if(dL <= dR){
                                mobileDraggingHandle = 1;
                                dragAnchor = selMax;
                            }else{
                                mobileDraggingHandle = 2;
                                dragAnchor = selMin;
                            }
                            mobileTouchPending = true;
                            mobileTouchMoved = true;
                            mobileLongPressTriggered = false;
                            mobileFlingVelX = 0f;
                            mobileFlingVelY = 0f;
                            if(Core.scene != null) Core.scene.setKeyboardFocus(CodeTextArea.this);
                            return true;
                        }
                    }
                    mobileBrakedFling = Math.abs(mobileFlingVelX) > 40f || Math.abs(mobileFlingVelY) > 40f;
                    mobileDraggingHandle = 0;
                    mobileTouchPending = true;
                    mobileTouchMoved = false;
                    mobileLongPressTriggered = false;
                    mobileDownTimeMillis = Time.millis();
                    mobileLastDragMillis = mobileDownTimeMillis;
                    mobileFlingVelX = 0f;
                    mobileFlingVelY = 0f;
                    mobileDownStageX = event.stageX;
                    mobileDownStageY = event.stageY;
                    mobileLastStageX = event.stageX;
                    mobileLastStageY = event.stageY;
                    mobileDownLocalX = x;
                    mobileDownLocalY = y;
                    return true;
                }

                if(onTouchDismissPopup != null) onTouchDismissPopup.run();
                boolean prevHasSel = hasSel();
                int prevSelStart = selStart();
                int prevCursor = getCursorPosition();
                if(button == KeyCode.mouseLeft){
                    baseOwnsTouch = false;
                    int idx = charIndexAt(x, y);
                    if(Core.scene != null) Core.scene.setKeyboardFocus(CodeTextArea.this);
                    if(Core.input.ctrl()){
                        clearSelection();
                        setCursorPosition(idx);
                        draggingSelection = false;
                        dragAnchor = -1;
                        if(onCaretMoved != null) onCaretMoved.run();
                        if(onCtrlClick != null) onCtrlClick.get(idx);
                        return true;
                    }
                    if(Core.input.shift()){
                        int anchor = prevHasSel ? prevSelStart : prevCursor;
                        setDirectionalSelection(anchor, idx);
                        dragAnchor = anchor;
                        draggingSelection = true;
                        if(onCaretMoved != null) onCaretMoved.run();
                        return true;
                    }
                    applyTapSelection(idx, true);
                    beginMobileIme();
                    if(onCaretMoved != null) onCaretMoved.run();
                    return true;
                }
                baseOwnsTouch = true;
                boolean scaled = beginScaledFont();
                boolean res;
                try{
                    res = base.touchDown(event, x, y, pointer, button);
                }finally{
                    if(scaled) endScaledFont();
                }
                if(onCaretMoved != null) onCaretMoved.run();
                return res;
            }

            @Override
            public void touchDragged(InputEvent event, float x, float y, int pointer){
                if(pointer != 0) return;
                if(mobileTouchPending){
                    if(mobileDraggingHandle != 0){
                        float targetY = y + getLineHeight() * 0.5f + arc.scene.ui.layout.Scl.scl(7.5f);
                        int curIdx = charIndexAt(x, targetY);
                        if(dragAnchor >= 0){
                            if(curIdx != dragAnchor){
                                setDirectionalSelection(dragAnchor, curIdx);
                            }else{
                                int alt = mobileDraggingHandle == 1
                                    ? Math.max(0, dragAnchor - 1)
                                    : Math.min(getText().length(), dragAnchor + 1);
                                if(alt != dragAnchor) setDirectionalSelection(dragAnchor, alt);
                            }
                            ensureCursorVisible();
                            if(onCaretMoved != null) onCaretMoved.run();
                        }
                        return;
                    }
                    if(mobileLongPressTriggered){
                        // Long-press active: dragging extends/adjusts text selection
                        int curIdx = charIndexAt(x, y);
                        if(dragAnchor >= 0){
                            if(curIdx != dragAnchor){
                                setDirectionalSelection(dragAnchor, curIdx);
                            }else{
                                clearSelection();
                                setCursorPosition(curIdx);
                            }
                            ensureCursorVisible();
                            if(onCaretMoved != null) onCaretMoved.run();
                        }
                        return;
                    }
                    float dx = event.stageX - mobileDownStageX;
                    float dy = event.stageY - mobileDownStageY;
                    float slop = arc.scene.ui.layout.Scl.scl(10f);
                    if(!mobileTouchMoved && dx * dx + dy * dy > slop * slop){
                        mobileTouchMoved = true;
                    }
                    if(mobileTouchMoved && hostScrollPane != null){
                        float stepX = event.stageX - mobileLastStageX;
                        float stepY = event.stageY - mobileLastStageY;
                        hostScrollPane.setScrollX(hostScrollPane.getScrollX() - stepX);
                        hostScrollPane.setScrollY(hostScrollPane.getScrollY() + stepY);
                        hostScrollPane.updateVisualScroll();
                        long now = Time.millis();
                        float dt = Math.max(0.008f, (now - mobileLastDragMillis) / 1000f);
                        mobileFlingVelX = Mathf.clamp(mobileFlingVelX * 0.4f + (stepX / dt) * 0.6f, -2800f, 2800f);
                        mobileFlingVelY = Mathf.clamp(mobileFlingVelY * 0.4f + (stepY / dt) * 0.6f, -2800f, 2800f);
                        mobileLastDragMillis = now;
                    }
                    mobileLastStageX = event.stageX;
                    mobileLastStageY = event.stageY;
                    return;
                }
                draggedDuringTouch = true;
                if(draggingSelection && dragAnchor >= 0){
                    int curIdx = charIndexAt(x, y);
                    if(curIdx != dragAnchor){
                        setDirectionalSelection(dragAnchor, curIdx);
                    }else{
                        clearSelection();
                        setCursorPosition(curIdx);
                    }
                    ensureCursorVisible();
                    if(onCaretMoved != null) onCaretMoved.run();
                    return;
                }
                boolean scaled = beginScaledFont();
                try{ base.touchDragged(event, x, y, pointer); }finally{ if(scaled) endScaledFont(); }
                if(onCaretMoved != null) onCaretMoved.run();
            }

            @Override
            public void touchUp(InputEvent event, float x, float y, int pointer, KeyCode button){
                if(pointer != 0) return;
                if(mobileTouchPending){
                    mobileTouchPending = false;
                    boolean wasHandleDrag = mobileDraggingHandle != 0;
                    mobileDraggingHandle = 0;
                    boolean wasLongPress = mobileLongPressTriggered;
                    mobileLongPressTriggered = false;
                    draggingSelection = false;
                    boolean cancelled = event != null && event.isTouchFocusCancel();
                    if(wasHandleDrag || wasLongPress){
                        mobileFlingVelX = 0f;
                        mobileFlingVelY = 0f;
                        syncMobileIme();
                    }else if(!mobileTouchMoved && !cancelled && !mobileBrakedFling){
                        mobileFlingVelX = 0f;
                        mobileFlingVelY = 0f;
                        if(onTouchDismissPopup != null) onTouchDismissPopup.run();
                        int idx = charIndexAt(mobileDownLocalX, mobileDownLocalY);
                        if(Core.scene != null) Core.scene.setKeyboardFocus(CodeTextArea.this);
                        applyTapSelection(idx, false);
                        beginMobileIme();
                        ensureCursorVisible();
                        if(onCaretMoved != null) onCaretMoved.run();
                    }else if(Time.millis() - mobileLastDragMillis > 80L){
                        // Finger paused before lifting: no accidental fling
                        mobileFlingVelX = 0f;
                        mobileFlingVelY = 0f;
                    }
                    mobileTouchMoved = false;
                    return;
                }
                draggingSelection = false;
                if(baseOwnsTouch){
                    baseOwnsTouch = false;
                    base.touchUp(event, x, y, pointer, button);
                }
                if(draggedDuringTouch){
                    draggedDuringTouch = false;
                    syncMobileIme();
                }
            }

            
        };
    }

    private void indentOrUnindentSelection(boolean unindent){
        String cur = getText();
        int len = cur.length();
        int cPos = Math.max(0, Math.min(getCursorPosition(), len));
        int sStart = hasSel() ? Math.max(0, Math.min(selStart(), len)) : cPos;
        int selMin = Math.min(sStart, cPos);
        int selMax = Math.max(sStart, cPos);

        if(!unindent && selMin == selMax){
            insertAtCursor("  ");
            return;
        }

        int blockStart = selMin;
        while(blockStart > 0 && cur.charAt(blockStart - 1) != '\n') blockStart--;
        int blockEnd = selMax;
        if(blockEnd > selMin && blockEnd > 0 && cur.charAt(blockEnd - 1) == '\n') blockEnd--;
        while(blockEnd < len && cur.charAt(blockEnd) != '\n') blockEnd++;

        String segment = cur.substring(blockStart, blockEnd);
        String[] lines = segment.split("\n", -1);
        StringBuilder replaced = new StringBuilder(segment.length() + lines.length * 2);
        int firstLineDelta = 0;
        for(int i = 0; i < lines.length; i++){
            if(i > 0) replaced.append('\n');
            String l = lines[i];
            if(!unindent){
                replaced.append("  ").append(l);
                if(i == 0) firstLineDelta = 2;
            }else{
                if(l.startsWith("  ")){ replaced.append(l.substring(2)); if(i == 0) firstLineDelta = -2; }
                else if(l.startsWith(" ") || l.startsWith("\t")){ replaced.append(l.substring(1)); if(i == 0) firstLineDelta = -1; }
                else replaced.append(l);
            }
        }
        String next = cur.substring(0, blockStart) + replaced + cur.substring(blockEnd);
        if(next.equals(cur)) return;
        applyProgrammaticEdit(next, blockStart, blockStart + replaced.length(), selMin != selMax, Math.max(blockStart, cPos + firstLineDelta));
    }

    private void toggleLineComment(){
        String cur = getText();
        int len = cur.length();
        int cPos = Math.max(0, Math.min(getCursorPosition(), len));
        int sStart = hasSel() ? Math.max(0, Math.min(selStart(), len)) : cPos;
        int selMin = Math.min(sStart, cPos);
        int selMax = Math.max(sStart, cPos);
        String prefix = language == CodeLanguage.PYTHON ? "# " : "// ";
        String prefixTrim = language == CodeLanguage.PYTHON ? "#" : "//";

        int blockStart = selMin;
        while(blockStart > 0 && cur.charAt(blockStart - 1) != '\n') blockStart--;
        int blockEnd = selMax;
        if(blockEnd > selMin && blockEnd > 0 && cur.charAt(blockEnd - 1) == '\n') blockEnd--;
        while(blockEnd < len && cur.charAt(blockEnd) != '\n') blockEnd++;

        String segment = cur.substring(blockStart, blockEnd);
        String[] lines = segment.split("\n", -1);
        boolean allCommented = true;
        for(String l : lines){
            String t = l.trim();
            if(t.isEmpty()) continue;
            if(!t.startsWith(prefixTrim)){ allCommented = false; break; }
        }
        StringBuilder replaced = new StringBuilder(segment.length() + lines.length * 3);
        int firstDelta = 0;
        for(int i = 0; i < lines.length; i++){
            if(i > 0) replaced.append('\n');
            String l = lines[i];
            int ws = 0;
            while(ws < l.length() && (l.charAt(ws) == ' ' || l.charAt(ws) == '\t')) ws++;
            if(allCommented){
                if(l.startsWith(prefix, ws)){
                    replaced.append(l, 0, ws).append(l.substring(ws + prefix.length()));
                    if(i == 0) firstDelta = -prefix.length();
                }else if(l.startsWith(prefixTrim, ws)){
                    replaced.append(l, 0, ws).append(l.substring(ws + prefixTrim.length()));
                    if(i == 0) firstDelta = -prefixTrim.length();
                }else{
                    replaced.append(l);
                }
            }else{
                replaced.append(l, 0, ws).append(prefix).append(l.substring(ws));
                if(i == 0) firstDelta = prefix.length();
            }
        }
        String next = cur.substring(0, blockStart) + replaced + cur.substring(blockEnd);
        applyProgrammaticEdit(next, blockStart, blockStart + replaced.length(), selMin != selMax, Math.max(blockStart, cPos + firstDelta));
    }

    private void duplicateLineOrSelection(){
        String cur = getText();
        int len = cur.length();
        int cPos = Math.max(0, Math.min(getCursorPosition(), len));
        int sStart = hasSel() ? Math.max(0, Math.min(selStart(), len)) : cPos;
        int selMin = Math.min(sStart, cPos);
        int selMax = Math.max(sStart, cPos);
        if(selMin != selMax){
            String chunk = cur.substring(selMin, selMax);
            String next = cur.substring(0, selMax) + chunk + cur.substring(selMax);
            applyProgrammaticEdit(next, selMax, selMax + chunk.length(), true, selMax + chunk.length());
        }else{
            int ls = cPos;
            while(ls > 0 && cur.charAt(ls - 1) != '\n') ls--;
            int le = cPos;
            while(le < len && cur.charAt(le) != '\n') le++;
            String lineText = cur.substring(ls, le);
            String next = cur.substring(0, le) + "\n" + lineText + cur.substring(le);
            int newPos = le + 1 + (cPos - ls);
            applyProgrammaticEdit(next, newPos, newPos, false, newPos);
        }
    }

    private void applyProgrammaticEdit(String next, int selA, int selB, boolean keepSelection, int caretPos){
        boolean pm = disableFontMarkup();
        try{ CodeTextArea.super.setText(next); }finally{ restoreFontMarkup(pm); }
        if(keepSelection && selA != selB){
            setSelection(Math.max(0, Math.min(selA, next.length())), Math.max(0, Math.min(selB, next.length())));
        }else{
            clearSelection();
            setCursorPosition(Math.max(0, Math.min(caretPos, next.length())));
        }
        relexNow(next);
        invalidateHierarchy();
        ensureCursorVisible();
        syncMobileIme();
        if(onTextEdited != null) onTextEdited.get(next);
        if(onCaretMoved != null) onCaretMoved.run();
    }

    private void applyTapSelection(int idx, boolean allowDrag){
        long now = Time.millis();
        if(now - lastClickMillis < 380L && Math.abs(idx - lastClickIndex) <= 2){
            clickStreak++;
        }else{
            clickStreak = 1;
        }
        lastClickMillis = now;
        lastClickIndex = idx;

        if(clickStreak == 2){
            selectWordAt(idx);
            draggingSelection = false;
            dragAnchor = -1;
        }else if(clickStreak >= 3){
            selectLineAt(idx);
            clickStreak = 0;
            draggingSelection = false;
            dragAnchor = -1;
        }else{
            clearSelection();
            setCursorPosition(idx);
            dragAnchor = idx;
            draggingSelection = allowDrag;
        }
    }

    /** Public insertion helper for mobile symbol/Tab accessory bars (supports cursorBack for paired brackets). */
    /** Inserts a mobile symbol bar snippet, applying smart {@code = -> == -> ===} merging for {@code " = "}. */
    public void insertMobileSymbol(String snippet, int cursorBack){
        if(snippet == null) return;
        if(" = ".equals(snippet) && cursorBack == 0){
            clearComposing();
            String src = getText();
            int cur = Math.max(0, Math.min(getCursorPosition(), src.length()));
            int start = hasSelection ? Math.min(cur, selectionStart) : cur;
            int end = hasSelection ? Math.max(cur, selectionStart) : cur;
            TsMobileSymbolBar.SmartEdit edit = TsMobileSymbolBar.smartInsertEquals(src, start, end);
            setCodeText(edit.text);
            clearSelection();
            setCursorPosition(edit.caret);
            ensureCursorVisible();
            keepMobileImeAlive();
            if(onTextEdited != null) onTextEdited.get(edit.text);
            if(onCaretMoved != null) onCaretMoved.run();
            return;
        }
        insertText(snippet, cursorBack);
    }

    public void insertText(String snippet, int cursorBack){
        if(snippet == null) return;
        clearComposing();
        String src = getText();
        int cur = Math.max(0, Math.min(getCursorPosition(), src.length()));
        int start = hasSelection ? Math.min(cur, selectionStart) : cur;
        int end = hasSelection ? Math.max(cur, selectionStart) : cur;
        String next = src.substring(0, start) + snippet + src.substring(end);
        int caret = Math.max(start, Math.min(next.length(), start + snippet.length() - Math.max(0, cursorBack)));
        setCodeText(next);
        clearSelection();
        setCursorPosition(caret);
        ensureCursorVisible();
        keepMobileImeAlive();
        if(onTextEdited != null) onTextEdited.get(next);
        if(onCaretMoved != null) onCaretMoved.run();
    }

    private void insertAtCursor(String snippet){
        insertText(snippet, 0);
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

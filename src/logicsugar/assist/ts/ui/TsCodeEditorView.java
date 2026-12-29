package logicsugar.assist.ts.ui;

import arc.Core;
import arc.func.Prov;
import arc.math.geom.Vec2;
import arc.input.KeyCode;
import arc.scene.event.InputEvent;
import arc.scene.event.InputListener;
import arc.scene.ui.ScrollPane;
import arc.scene.ui.layout.Table;
import arc.util.Time;
import logicsugar.assist.EditHistory;
import logicsugar.assist.ts.CodeLanguage;
import logicsugar.assist.ts.TsAssistScheduler;
import logicsugar.assist.ts.TsBridge;
import logicsugar.assist.ts.TsCompletionEngine;
import logicsugar.assist.ts.TsCompletionItem;
import logicsugar.assist.ts.TsCodeGuideCatalog;
import logicsugar.assist.ts.TsDiagnostic;
import logicsugar.assist.ts.TsDiagnosticsEngine;
import mindustry.ui.Styles;

import java.util.List;

/**
 * Full TypeScript code editor view composed of {@link CodeGutter}, {@link CodeTextArea}
 * inside a Mindustry {@link ScrollPane}, {@link TsDiagnosticsPanel}, {@link TsAutocompletePopup},
 * {@link TsAssistScheduler}, and {@link EditHistory} undo/redo.
 */
public class TsCodeEditorView extends Table{
    public interface StatusListener{
        void onStatusUpdated(int instructionCount, int instructionLimit, boolean overBudget,
                             int errorCount, int warningCount);
        void onCaretUpdated(int line, int col);
        void onDirtyChanged(boolean dirty);
    }

    private final CodeTextArea codeArea;
    private final CodeGutter gutter;
    private final ScrollPane scrollPane;
    private final TsDiagnosticsPanel diagnosticsPanel;
    private final Table diagnosticsSlot = new Table();
    private final TsAutocompletePopup popup;
    private final TsMobileCompletionBar mobileCompletionBar;
    private final Table mobileCompletionSlot = new Table();
    private final Table mobileSelectionSlot = new Table();
    private final Table mobileSelectionBar = new Table();
    private boolean mobileSelectionBarShown = false;
    private final TsMobileSymbolBar mobileSymbolBar;
    private final DiagnosticStripe diagnosticStripe;
    public arc.func.Boolc onImeVisibilityChanged;
    private boolean lastImeVisible = false;
    private final TsCodeGuidePanel guidePanel;
    private final Table guideSlot = new Table();
    private final Table findSlot = new Table();
    private final Table findBar;
    private final arc.scene.ui.TextField findField;
    private final arc.scene.ui.TextField replaceField;
    private final Table replaceSlot = new Table();
    private final Table replaceRow;
    private final arc.scene.ui.ImageButton replaceToggleBtn;
    private final arc.scene.ui.Label findCountLabel;
    private boolean findVisible = false;
    private boolean replaceVisible = false;
    private int[] findMatches = new int[0];
    private int findActiveIndex = -1;
    private final TsAssistScheduler scheduler = new TsAssistScheduler();
    private final EditHistory history = new EditHistory();
    private final Vec2 tmpCaretPos = new Vec2();

    private Prov<TsDiagnosticsEngine.AnalysisContext> analysisCtxProv;
    private Prov<TsDiagnosticsEngine.CompileContext> compileCtxProv;
    private StatusListener statusListener;
    private boolean dirty = false;
    private boolean applyingHistory = false;
    private float lastScrollY = -1f;
    private float lastImeBottomPad = 0f;
    private final arc.scene.Element imeSpacer = new arc.scene.Element(){
        @Override public float getPrefHeight(){ return lastImeBottomPad; }
        @Override public float getMinHeight(){ return lastImeBottomPad; }
        @Override public float getMaxHeight(){ return lastImeBottomPad; }
    };
    private MobileImeBridge.Client findImeClient;
    private MobileImeBridge.Client replaceImeClient;
    private final TsAssistScheduler.Listener cachedSchedulerListener = schedulerListener();

    public TsCodeEditorView(){
        if(mindustry.Vars.mobile){
            setBackground(RustwrightTheme.solid(RustwrightTheme.BG_CANVAS));
        }else{
            setBackground(Styles.black8);
        }

        codeArea = new CodeTextArea("");
        scrollPane = new ScrollPane(codeArea, Styles.smallPane);
        scrollPane.setFadeScrollBars(false);
        scrollPane.setScrollbarsOnTop(false);
        scrollPane.setScrollingDisabled(false, false);
        // CodeTextArea handles direct 1:1 touch scroll + inertial fling + long-press selection on mobile
        scrollPane.setFlickScroll(false);
        codeArea.setHostScrollPane(scrollPane);

        gutter = new CodeGutter(codeArea, scrollPane);

        diagnosticsPanel = new TsDiagnosticsPanel(diag -> {
            arc.Core.app.post(() -> codeArea.jumpToDiagnostic(diag.line, diag.column, diag.endColumn, true));
        });
        diagnosticsPanel.setOnLayoutChanged(this::syncDiagnosticsSlot);

        popup = new TsAutocompletePopup(item -> {
            codeArea.applyCompletion(item);
            if(Core.scene != null) Core.scene.setKeyboardFocus(codeArea);
        });

        mobileCompletionBar = new TsMobileCompletionBar(item -> {
            codeArea.applyCompletion(item);
            codeArea.keepMobileImeAlive();
        }, this::syncMobileCompletionSlot);
        mobileCompletionBar.setImeHooks(codeArea::endMobileIme, codeArea::keepMobileImeAlive);

        mobileSymbolBar = new TsMobileSymbolBar(new TsMobileSymbolBar.Callbacks(){
            @Override
            public void onTab(){
                if(mobileCompletionBar.isShowing()){
                    mobileCompletionBar.commitSelected();
                }else{
                    codeArea.smartMobileTab();
                }
            }

            @Override
            public void onInsert(String text, int cursorBack){
                if(mobileCompletionBar.isShowing()) mobileCompletionBar.hideBar();
                codeArea.insertMobileSymbol(text, cursorBack);
            }

            @Override
            public void onMoveCursor(int delta){
                codeArea.moveCursorBy(delta);
            }

            @Override
            public void onMultiRowToggled(boolean multiRow){
                codeArea.ensureCursorVisible();
                codeArea.keepMobileImeAlive();
            }
        }, mobileCompletionBar::isShowing);

        diagnosticStripe = new DiagnosticStripe();

        guidePanel = new TsCodeGuidePanel(this::insertGuideExample, () -> {
            guideSlot.clearChildren();
            invalidateHierarchy();
        });

        // Ctrl + Mouse Wheel font zoom on ScrollPane (intercepts before scrolling)
        scrollPane.addCaptureListener(new InputListener(){
            @Override
            public boolean scrolled(InputEvent event, float x, float y, float amountX, float amountY){
                if(Core.input.ctrl()){
                    float step = amountY < 0 ? 0.1f : -0.1f;
                    codeArea.adjustFontScale(step);
                    gutter.invalidateHierarchy();
                    event.stop();
                    return true;
                }
                return false;
            }
        });

        // Collapsible Ctrl+F / Ctrl+H Find & Replace bar
        findBar = new Table(Styles.black8);
        findBar.left().margin(4f, mindustry.Vars.mobile ? 6f : 8f, 4f, mindustry.Vars.mobile ? 6f : 8f);
        findField = createInlineBarField(
            text -> runFind(text, true),
            () -> navigateFind(Core.input.shift() ? -1 : 1),
            true
        );
        findField.setMessageText(logicsugar.assist.L10n.text("logicsugar.ts.find.placeholder", "Find in code..."));
        replaceField = createInlineBarField(
            null,
            this::replaceCurrent,
            false
        );
        replaceField.setMessageText(logicsugar.assist.L10n.text("logicsugar.ts.replace.placeholder", "Replace with..."));
        findCountLabel = new arc.scene.ui.Label("0/0", Styles.defaultLabel);
        findCountLabel.setFontScale(0.82f);
        findCountLabel.setColor(mindustry.graphics.Pal.lightishGray);
        findField.changed(() -> runFind(findField.getText(), true));
        findField.addListener(new arc.scene.event.InputListener(){
            @Override public boolean keyDown(arc.scene.event.InputEvent event, arc.input.KeyCode keycode){
                if(keycode == arc.input.KeyCode.enter){
                    navigateFind(Core.input.shift() ? -1 : 1);
                    return true;
                }
                if(keycode == arc.input.KeyCode.escape){
                    closeFindBar();
                    return true;
                }
                return false;
            }
        });
        replaceField.addListener(new arc.scene.event.InputListener(){
            @Override public boolean keyDown(arc.scene.event.InputEvent event, arc.input.KeyCode keycode){
                if(keycode == arc.input.KeyCode.enter){
                    replaceCurrent();
                    return true;
                }
                if(keycode == arc.input.KeyCode.escape){
                    closeFindBar();
                    return true;
                }
                return false;
            }
        });

        replaceToggleBtn = new arc.scene.ui.ImageButton(mindustry.gen.Icon.editSmall, Styles.clearNonei);
        replaceToggleBtn.clicked(() -> setReplaceVisible(!replaceVisible, true));
        updateReplaceToggleVisual();

        boolean mobileBar = mindustry.Vars.mobile;
        float barIconSize = mobileBar ? 16f : 18f;
        float barBtnSize = mobileBar ? 26f : 28f;

        Table findRow = new Table();
        findRow.left();
        findRow.image(mindustry.gen.Icon.zoomSmall).color(mindustry.graphics.Pal.accent).size(barIconSize).padRight(mobileBar ? 4f : 6f);
        if(mobileBar){
            findRow.add(findField).growX().minWidth(40f).height(30f).padRight(4f);
        }else{
            findRow.add(findField).width(260f).height(30f).padRight(8f);
        }
        findRow.add(findCountLabel).minWidth(mobileBar ? 30f : 36f).padRight(mobileBar ? 2f : 4f);
        findRow.button(mindustry.gen.Icon.upSmall, Styles.clearNonei, () -> navigateFind(-1)).size(barBtnSize).padRight(2f);
        findRow.button(mindustry.gen.Icon.downSmall, Styles.clearNonei, () -> navigateFind(1)).size(barBtnSize).padRight(2f);
        findRow.add(replaceToggleBtn).size(barBtnSize).padRight(2f);
        if(!mobileBar) findRow.add().growX();
        findRow.button(mindustry.gen.Icon.cancelSmall, Styles.clearNonei, this::closeFindBar).size(barBtnSize);

        replaceRow = new Table();
        replaceRow.left().marginTop(4f);
        replaceRow.image(mindustry.gen.Icon.editSmall).color(mindustry.graphics.Pal.accent).size(barIconSize).padRight(mobileBar ? 4f : 6f);
        if(mobileBar){
            replaceRow.add(replaceField).growX().minWidth(40f).height(30f).padRight(4f);
        }else{
            replaceRow.add(replaceField).width(260f).height(30f).padRight(8f);
        }
        arc.scene.ui.Button replaceOneBtn = createFindBarActionBtn(
            logicsugar.assist.L10n.text("logicsugar.ts.replace.one", "Replace"), this::replaceCurrent);
        arc.scene.ui.Button replaceAllBtn = createFindBarActionBtn(
            logicsugar.assist.L10n.text("logicsugar.ts.replace.all", "All"), this::replaceAllMatches);
        replaceRow.add(replaceOneBtn).height(30f).padRight(4f);
        replaceRow.add(replaceAllBtn).height(30f);
        if(!mobileBar) replaceRow.add().growX();

        findBar.add(findRow).growX().minWidth(0f).row();
        findBar.add(replaceSlot).growX().minWidth(0f);

        add(findSlot).growX().minWidth(0f).row();
        add(mobileCompletionSlot).growX().minWidth(0f).row();

        // Main horizontal split: gutter + scrollable code area + right-edge diagnostic stripe + quick guide
        table(main -> {
            main.add(gutter).growY();
            main.add(scrollPane).grow().minWidth(0f);
            main.add(diagnosticStripe).width(5f).growY();
            main.add(guideSlot).growY();
        }).grow().minWidth(0f).row();

        // Bottom collapsible Problems drawer (0dp when clean & collapsed; 1-row bar when issues exist)
        add(diagnosticsSlot).growX().minWidth(0f).row();

        // Mobile keyboard-docked selection action strip & Tab/symbol accessory bar
        if(mindustry.Vars.mobile){
            buildMobileSelectionBar();
            add(mobileSelectionSlot).growX().minWidth(0f).row();
            add(mobileSymbolBar).growX().minWidth(0f).row();
            add(imeSpacer).growX().minWidth(0f);
        }

        wireEditorCallbacks();
    }

    private void wireEditorCallbacks(){
        codeArea.externalKeyHandler = key -> mindustry.Vars.mobile
            ? mobileCompletionBar.handleKeyDown(key)
            : popup.handleKeyDown(key);
        codeArea.onTouchDismissPopup = () -> {
            if(!mindustry.Vars.mobile) popup.hidePopup();
        };

        codeArea.onTextEdited = text -> {
            if(!applyingHistory){
                history.record(text);
            }
            setDirty(true);
            scheduler.onDocumentEdited(text, Time.millis());
        };

        codeArea.onCharTyped = ch -> {
            if(TsCompletionEngine.shouldAutoTrigger(codeArea.getText(), codeArea.getCursorPosition(), ch, codeArea.getHighlightTokens())){
                refreshAutocomplete(false);
            }else if(isPopupShowing()){
                refreshAutocomplete(false);
            }
        };

        codeArea.onImeTextChanged = () -> {
            String t = codeArea.getText();
            int pos = codeArea.getCursorPosition();
            char ch = (t != null && pos > 0 && pos <= t.length()) ? t.charAt(pos - 1) : 0;
            if(isPopupShowing() || (ch != 0 && TsCompletionEngine.shouldAutoTrigger(t, pos, ch, codeArea.getHighlightTokens()))){
                refreshAutocomplete(false);
            }
        };

        codeArea.onTriggerAutocomplete = () -> refreshAutocomplete(true);

        codeArea.onCaretMoved = () -> {
            syncMobileSelectionBar();
            if(statusListener != null){
                statusListener.onCaretUpdated(codeArea.getCurrentLineOneBased(), codeArea.getCurrentColumnOneBased());
            }
        };

        codeArea.onUndoRequested = this::undo;
        codeArea.onOpenFind = this::openFindBar;
        codeArea.onOpenReplace = this::openReplaceBar;
        codeArea.onRedoRequested = this::redo;
        codeArea.onCtrlClick = this::openGuideAt;
        codeArea.onFontScaleChanged = scale -> {
            gutter.invalidateHierarchy();
            if(mindustry.Vars.ui != null){
                int pct = Math.round(scale * 100f);
                mindustry.Vars.ui.showInfoFade((TsCodeGuideCatalog.isChinese() ? "代码字体缩放：" : "Code zoom: ") + pct + "%");
            }
        };
    }

    public void openGuideAt(int offset){
        String sym = TsCodeGuideCatalog.extractSymbolAt(codeArea.getText(), offset);
        guidePanel.showForSymbol(sym, codeArea.getLanguage());
        if(!guideSlot.hasChildren()){
            guideSlot.add(guidePanel).growY();
        }
        invalidateHierarchy();
    }

    public void openFindBar(){
        openFindBar(true);
    }

    private void openFindBar(boolean focusFind){
        findVisible = true;
        findSlot.clearChildren();
        findSlot.add(findBar).growX().minWidth(0f);
        syncReplaceRow();
        String sel = codeArea.getSelection();
        if(sel != null && !sel.isEmpty() && sel.indexOf('\n') < 0 && sel.length() <= 60){
            findField.setText(sel);
        }
        runFind(findField.getText(), false);
        if(focusFind){
            focusInlineBarField(findField, findImeClient);
        }
        invalidateHierarchy();
    }

    public void openReplaceBar(){
        replaceVisible = true;
        openFindBar(false);
        String q = findField.getText();
        if(q != null && !q.isEmpty()){
            focusInlineBarField(replaceField, replaceImeClient);
        }else{
            focusInlineBarField(findField, findImeClient);
        }
    }

    private void setReplaceVisible(boolean visible, boolean focusReplace){
        replaceVisible = visible;
        syncReplaceRow();
        if(visible && focusReplace){
            focusInlineBarField(replaceField, replaceImeClient);
        }
        invalidateHierarchy();
    }

    private void focusInlineBarField(arc.scene.ui.TextField field, MobileImeBridge.Client client){
        if(Core.scene != null) Core.scene.setKeyboardFocus(field);
        if(client != null && MobileImeBridge.get().isAvailable()){
            MobileImeBridge.get().begin(client);
        }
    }

    private void syncReplaceRow(){
        replaceSlot.clearChildren();
        if(replaceVisible){
            replaceSlot.add(replaceRow).growX().minWidth(0f);
        }
        updateReplaceToggleVisual();
        findBar.invalidateHierarchy();
    }

    private void updateReplaceToggleVisual(){
        if(replaceToggleBtn == null) return;
        replaceToggleBtn.getImage().setColor(replaceVisible
            ? mindustry.graphics.Pal.accent : mindustry.graphics.Pal.lightishGray);
    }

    public void closeFindBar(){
        boolean hadBarIme = MobileImeBridge.get().isAvailable()
            && (MobileImeBridge.get().isActiveClient(findImeClient)
                || MobileImeBridge.get().isActiveClient(replaceImeClient)
                || (Core.scene != null && (Core.scene.getKeyboardFocus() == findField || Core.scene.getKeyboardFocus() == replaceField)));
        findVisible = false;
        findSlot.clearChildren();
        findMatches = new int[0];
        findActiveIndex = -1;
        codeArea.setFindHighlights(findMatches, 0, -1);
        if(Core.scene != null) Core.scene.setKeyboardFocus(codeArea);
        if(hadBarIme){
            codeArea.keepMobileImeAlive();
        }
        invalidateHierarchy();
    }

    private void runFind(String query, boolean jumpToFirst){
        runFindFrom(query, codeArea.getCursorPosition(), jumpToFirst);
    }

    private void runFindFrom(String query, int fromOffset, boolean jumpToFirst){
        if(query == null || query.isEmpty()){
            findMatches = new int[0];
            findActiveIndex = -1;
            findCountLabel.setText("0/0");
            codeArea.setFindHighlights(findMatches, 0, -1);
            return;
        }
        findMatches = TsFindReplace.findAllMatches(codeArea.getText(), query);
        if(findMatches.length == 0){
            findActiveIndex = -1;
            findCountLabel.setText("0/0");
            codeArea.setFindHighlights(findMatches, query.length(), -1);
            return;
        }
        findActiveIndex = 0;
        for(int i = 0; i < findMatches.length; i++){
            if(findMatches[i] >= fromOffset){ findActiveIndex = i; break; }
        }
        findCountLabel.setText((findActiveIndex + 1) + "/" + findMatches.length);
        codeArea.setFindHighlights(findMatches, query.length(), findActiveIndex);
        if(jumpToFirst){
            jumpToFindMatch(findActiveIndex, query.length());
        }
    }

    private void applyReplacedText(TsFindReplace.Result result){
        int prevCaret = codeArea.getCursorPosition();
        applyingHistory = true;
        try{
            codeArea.setCodeText(result.text);
            int clamped = Math.max(0, Math.min(result.cursorPos, result.text.length()));
            codeArea.clearSelection();
            codeArea.setCursorPosition(clamped);
        }finally{
            applyingHistory = false;
        }
        history.record(result.text);
        setDirty(true);
        scheduler.onDocumentEdited(result.text, Time.millis());
        if(statusListener != null){
            statusListener.onCaretUpdated(codeArea.getCurrentLineOneBased(), codeArea.getCurrentColumnOneBased());
        }
    }

    private void replaceCurrent(){
        String q = findField.getText();
        if(q == null || q.isEmpty()) return;
        if(findMatches.length == 0 || findActiveIndex < 0 || findActiveIndex >= findMatches.length){
            runFind(q, true);
            if(findMatches.length == 0 || findActiveIndex < 0) return;
        }
        int matchStart = findMatches[findActiveIndex];
        String rep = replaceField.getText();
        TsFindReplace.Result res = TsFindReplace.replaceAt(codeArea.getText(), q, rep, matchStart);
        if(res.replacedCount <= 0){
            runFind(q, true);
            return;
        }
        applyReplacedText(res);
        runFindFrom(q, res.cursorPos, true);
    }

    private void replaceAllMatches(){
        String q = findField.getText();
        if(q == null || q.isEmpty()) return;
        String rep = replaceField.getText();
        TsFindReplace.Result res = TsFindReplace.replaceAll(codeArea.getText(), q, rep);
        if(res.replacedCount <= 0){
            runFind(q, false);
            return;
        }
        applyReplacedText(res);
        runFindFrom(q, res.cursorPos, false);
        if(mindustry.Vars.ui != null){
            mindustry.Vars.ui.showInfoFade(
                logicsugar.assist.L10n.text("logicsugar.ts.replace.done", "Replaced {0} match(es)").replace("{0}", String.valueOf(res.replacedCount))
            );
        }
    }

    private void navigateFind(int delta){
        String q = findField.getText();
        if(q == null || q.isEmpty()) return;
        if(findMatches.length == 0){ runFind(q, true); return; }
        findActiveIndex = (findActiveIndex + delta + findMatches.length) % findMatches.length;
        findCountLabel.setText((findActiveIndex + 1) + "/" + findMatches.length);
        codeArea.setFindHighlights(findMatches, q.length(), findActiveIndex);
        jumpToFindMatch(findActiveIndex, q.length());
    }

    private void jumpToFindMatch(int idx, int len){
        if(idx < 0 || idx >= findMatches.length) return;
        int start = findMatches[idx];
        int end = Math.min(start + len, codeArea.getText().length());
        codeArea.setSelection(start, end);
        codeArea.scrollToLine(codeArea.getHighlightTokens().lineOf(start));
        codeArea.ensureCursorVisible();
        if(statusListener != null) statusListener.onCaretUpdated(codeArea.getCurrentLineOneBased(), codeArea.getCurrentColumnOneBased());
    }

    public void toggleGuidePanel(){
        if(guidePanel.isOpen()){
            guidePanel.closePanel();
        }else{
            openGuideAt(codeArea.getCursorPosition());
        }
    }

    private void insertGuideExample(String example){
        if(example == null || example.isEmpty()) return;
        String cur = codeArea.getText();
        int pos = Math.max(0, Math.min(codeArea.getCursorPosition(), cur.length()));
        String prefix = (pos > 0 && cur.charAt(pos - 1) != '\n') ? "\n" : "";
        String suffix = (pos < cur.length() && cur.charAt(pos) != '\n') ? "\n" : "";
        String next = cur.substring(0, pos) + prefix + example + suffix + cur.substring(pos);
        codeArea.setCodeText(next);
        codeArea.setCursorPosition(pos + prefix.length() + example.length());
        history.record(next);
        setDirty(true);
        scheduler.onDocumentEdited(next, Time.millis());
        if(Core.scene != null) Core.scene.setKeyboardFocus(codeArea);
    }

    public void bindContexts(Prov<TsDiagnosticsEngine.AnalysisContext> aProv,
                             Prov<TsDiagnosticsEngine.CompileContext> cProv,
                             StatusListener listener){
        this.analysisCtxProv = aProv;
        this.compileCtxProv = cProv;
        this.statusListener = listener;
    }

    public void setLanguage(CodeLanguage lang){
        codeArea.setLanguage(lang);
        if(guidePanel != null) guidePanel.refreshLanguage(lang);
    }

    public void loadCode(String tsCode, boolean markDirty){
        codeArea.refreshLineSpacingFromSettings();
        String safe = tsCode == null ? "" : tsCode;
        popup.hidePopup();
        codeArea.setCodeText(safe);
        if(gutter != null) gutter.invalidateHierarchy();
        history.reset(safe);
        setDirty(markDirty);
        TsDiagnosticsEngine.AnalysisContext aCtx = analysisCtxProv != null ? analysisCtxProv.get() : TsDiagnosticsEngine.AnalysisContext.simple(false);
        TsDiagnosticsEngine.CompileContext cCtx = compileCtxProv != null ? compileCtxProv.get() : TsDiagnosticsEngine.CompileContext.defaults(false, false);
        scheduler.runNow(safe, aCtx, cCtx, cachedSchedulerListener);
    }

    public int getCurrentLineOneBased(){ return codeArea != null ? codeArea.getCurrentLineOneBased() : 1; }

    public String getCode(){
        return codeArea.getText();
    }

    public boolean isDirty(){
        return dirty;
    }

    public void setDirty(boolean dirty){
        if(this.dirty != dirty){
            this.dirty = dirty;
            if(statusListener != null) statusListener.onDirtyChanged(dirty);
        }
    }

    public void adjustLineSpacing(int deltaPercent){
        codeArea.adjustCodeLineSpacing(deltaPercent);
        gutter.invalidateHierarchy();
    }

    public int getLineSpacingPercent(){
        return codeArea.getCodeLineSpacingPercent();
    }

    public void pasteFromClipboard(){
        codeArea.pasteFromClipboard();
    }

    public void selectAllCode(){
        codeArea.selectAll();
        focusEditor();
        syncMobileSelectionBar();
        if(codeArea.onCaretMoved != null) codeArea.onCaretMoved.run();
    }

    public void focusEditor(){
        if(Core.scene != null){
            Core.scene.setKeyboardFocus(codeArea);
        }
    }

    public void hidePopup(){
        popup.hidePopup();
        mobileCompletionBar.hideBar();
    }

    public boolean isPopupShowing(){
        return mindustry.Vars.mobile ? mobileCompletionBar.isShowing() : popup.isShowing();
    }

    private void buildMobileSelectionBar(){
        mobileSelectionBar.name = "mobileSelectionBar";
        mobileSelectionBar.clearChildren();
        mobileSelectionBar.setBackground(RustwrightTheme.solid(RustwrightTheme.BG_STRIP));
        mobileSelectionBar.left().margin(3f, 8f, 3f, 8f);
        arc.scene.style.Drawable pillBg = RustwrightTheme.roundRect(RustwrightTheme.BG_PILL, RustwrightTheme.BORDER_CARD, 6, 1f);
        addSelActionBtn(mobileSelectionBar, pillBg, logicsugar.assist.L10n.text("logicsugar.ts.sel.all", "Select All"), () -> {
            codeArea.selectAll();
            if(codeArea.onCaretMoved != null) codeArea.onCaretMoved.run();
            if(MobileImeBridge.get().isActiveClient(codeArea)) codeArea.keepMobileImeAlive();
        });
        addSelActionBtn(mobileSelectionBar, pillBg, logicsugar.assist.L10n.text("logicsugar.ts.sel.copy", "Copy"), () -> {
            codeArea.copySelectionToClipboard();
            codeArea.clearSelection();
            codeArea.keepMobileImeAlive();
            if(mindustry.Vars.ui != null){
                mindustry.Vars.ui.showInfoFade(logicsugar.assist.L10n.text("logicsugar.ts.sel.copied", "Copied"));
            }
        });
        addSelActionBtn(mobileSelectionBar, pillBg, logicsugar.assist.L10n.text("logicsugar.ts.sel.cut", "Cut"), () -> {
            codeArea.cutSelectionToClipboard();
        });
        addSelActionBtn(mobileSelectionBar, pillBg, logicsugar.assist.L10n.text("logicsugar.ts.sel.paste", "Paste"), () -> {
            codeArea.pasteFromClipboard();
        });
    }

    private static arc.scene.ui.Button createFindBarActionBtn(String text, Runnable action){
        arc.scene.ui.Button.ButtonStyle st = new arc.scene.ui.Button.ButtonStyle(Styles.cleart);
        st.up = RustwrightTheme.roundRect(RustwrightTheme.BG_PILL, RustwrightTheme.BORDER_CARD, 5, 1f);
        st.over = RustwrightTheme.roundRect(RustwrightTheme.BG_PILL, RustwrightTheme.ACCENT_BLUE, 5, 1f);
        st.down = RustwrightTheme.roundRect(RustwrightTheme.BG_PILL, RustwrightTheme.ACCENT_BLUE, 5, 1f);
        arc.scene.ui.Button btn = new arc.scene.ui.Button(st);
        arc.scene.ui.Label lbl = new arc.scene.ui.Label(text, Styles.defaultLabel);
        lbl.setFontScale(0.80f);
        lbl.setColor(RustwrightTheme.TEXT_PRIMARY);
        lbl.setWrap(false);
        lbl.setAlignment(arc.util.Align.center);
        btn.center();
        btn.add(lbl).center().pad(0f, mindustry.Vars.mobile ? 8f : 10f, 0f, mindustry.Vars.mobile ? 8f : 10f);
        btn.clicked(action);
        return btn;
    }

    private static void addSelActionBtn(Table bar, arc.scene.style.Drawable bg, String text, Runnable action){
        arc.scene.ui.Button.ButtonStyle st = new arc.scene.ui.Button.ButtonStyle(Styles.cleart);
        st.up = bg;
        st.over = bg;
        st.down = RustwrightTheme.roundRect(RustwrightTheme.BG_PILL, RustwrightTheme.ACCENT_BLUE, 5, 1);
        arc.scene.ui.Button btn = new arc.scene.ui.Button(st);
        arc.scene.ui.Label lbl = new arc.scene.ui.Label(text, Styles.defaultLabel);
        lbl.setFontScale(0.80f);
        lbl.setColor(RustwrightTheme.TEXT_PRIMARY);
        lbl.setWrap(false);
        btn.add(lbl).pad(2f, 10f, 2f, 10f);
        btn.clicked(action);
        bar.add(btn).height(30f).padRight(6f);
    }

    private void syncMobileSelectionBar(){
        boolean show = mindustry.Vars.mobile && codeArea.hasSel();
        if(show == mobileSelectionBarShown) return;
        mobileSelectionBarShown = show;
        if(show && diagnosticsPanel.isExpanded()){
            diagnosticsPanel.setExpanded(false);
        }
        mobileSelectionSlot.clearChildren();
        if(show){
            mobileSelectionSlot.add(mobileSelectionBar).growX().minWidth(0f).height(36f);
        }
        invalidateHierarchy();
    }

    private void syncMobileCompletionSlot(){
        mobileCompletionSlot.clearChildren();
        if(mobileCompletionBar.isShowing()){
            mobileCompletionSlot.add(mobileCompletionBar).growX().minWidth(0f);
        }
        invalidateHierarchy();
    }

    private void syncDiagnosticsSlot(){
        diagnosticsSlot.clearChildren();
        if(diagnosticsPanel.isExpanded() || diagnosticsPanel.hasIssues()){
            diagnosticsSlot.add(diagnosticsPanel).growX().minWidth(0f);
        }
        invalidateHierarchy();
    }

    public void toggleDiagnosticsPanel(){
        diagnosticsPanel.toggle();
    }

    public void showDiagnosticsPanel(){
        diagnosticsPanel.setExpanded(true);
    }

    public void formatCurrentCode(){
        TsDiagnosticsEngine.AnalysisContext ctx = analysisCtxProv != null ? analysisCtxProv.get() : null;
        boolean priv = ctx != null && ctx.privileged;
        CodeLanguage lang = ctx != null ? ctx.language : CodeLanguage.TS;
        String formatted = TsBridge.format(codeArea.getText(), priv, lang);
        if(!formatted.equals(codeArea.getText())){
            int cur = Math.min(codeArea.getCursorPosition(), formatted.length());
            codeArea.setCodeText(formatted);
            codeArea.clearSelection();
            codeArea.setCursorPosition(cur);
            history.record(formatted);
            setDirty(true);
            scheduler.onDocumentEdited(formatted, Time.millis());
        }
    }

    public boolean canUndo(){
        return history.canUndo();
    }

    public boolean canRedo(){
        return history.canRedo();
    }

    /**
     * Computes the cursor position at the end of the undone/redone content by diffing
     * the common prefix and non-overlapping common suffix of {@code before} and {@code after}.
     */
    public static int computeEditEndCursor(String before, String after){
        String a = before == null ? "" : before;
        String b = after == null ? "" : after;
        int aLen = a.length();
        int bLen = b.length();
        int minLen = Math.min(aLen, bLen);
        int prefix = 0;
        while(prefix < minLen && a.charAt(prefix) == b.charAt(prefix)){
            prefix++;
        }
        int suffix = 0;
        int maxSuffix = minLen - prefix;
        while(suffix < maxSuffix && a.charAt(aLen - 1 - suffix) == b.charAt(bLen - 1 - suffix)){
            suffix++;
        }
        return Math.max(0, Math.min(bLen, bLen - suffix));
    }

    private boolean shouldKeepMobileImeForHistoryAction(){
        if(!MobileImeBridge.get().isAvailable()) return false;
        return MobileImeBridge.get().isActiveClient(codeArea)
            || (Core.scene != null && Core.scene.getKeyboardFocus() == codeArea);
    }

    public void undo(){
        boolean keepIme = shouldKeepMobileImeForHistoryAction();
        if(!history.canUndo()){
            if(keepIme) codeArea.keepMobileImeAlive();
            return;
        }
        String before = codeArea.getText();
        String prev = history.undo(before);
        if(prev == null){
            if(keepIme) codeArea.keepMobileImeAlive();
            return;
        }
        applyingHistory = true;
        try{
            codeArea.setCodeText(prev);
            history.applied(prev);
            int targetCaret = computeEditEndCursor(before, prev);
            codeArea.clearSelection();
            codeArea.setCursorPosition(targetCaret);
            codeArea.ensureCursorVisible();
            if(statusListener != null) statusListener.onCaretUpdated(codeArea.getCurrentLineOneBased(), codeArea.getCurrentColumnOneBased());
            setDirty(true);
            scheduler.onDocumentEdited(prev, Time.millis());
        }finally{
            applyingHistory = false;
        }
        if(keepIme){
            codeArea.keepMobileImeAlive();
        }
    }

    public void redo(){
        boolean keepIme = shouldKeepMobileImeForHistoryAction();
        if(!history.canRedo()){
            if(keepIme) codeArea.keepMobileImeAlive();
            return;
        }
        String before = codeArea.getText();
        String next = history.redo(before);
        if(next == null){
            if(keepIme) codeArea.keepMobileImeAlive();
            return;
        }
        applyingHistory = true;
        try{
            codeArea.setCodeText(next);
            history.applied(next);
            int targetCaret = computeEditEndCursor(before, next);
            codeArea.clearSelection();
            codeArea.setCursorPosition(targetCaret);
            codeArea.ensureCursorVisible();
            if(statusListener != null) statusListener.onCaretUpdated(codeArea.getCurrentLineOneBased(), codeArea.getCurrentColumnOneBased());
            setDirty(true);
            scheduler.onDocumentEdited(next, Time.millis());
        }finally{
            applyingHistory = false;
        }
        if(keepIme){
            codeArea.keepMobileImeAlive();
        }
    }

    public TsDiagnosticsEngine.DeepResult compileNow(){
        TsDiagnosticsEngine.AnalysisContext aCtx = analysisCtxProv != null ? analysisCtxProv.get() : TsDiagnosticsEngine.AnalysisContext.simple(false);
        TsDiagnosticsEngine.CompileContext cCtx = compileCtxProv != null ? compileCtxProv.get() : TsDiagnosticsEngine.CompileContext.defaults(false, false);
        TsDiagnosticsEngine.DeepResult res = TsBridge.compile(codeArea.getText(), aCtx, cCtx);
        applyDiagnostics(res.allDiagnostics);
        if(statusListener != null){
            statusListener.onStatusUpdated(res.instructionCount, res.instructionLimit, res.overBudget, res.errorCount, res.warningCount);
        }
        return res;
    }

    public void jumpToFirstError(List<TsDiagnostic> diags){
        if(diags == null) return;
        for(TsDiagnostic d : diags){
            if(d.severity == TsDiagnostic.Severity.ERROR){
                diagnosticsPanel.setExpanded(true);
                codeArea.jumpToDiagnostic(d.line, d.column, d.endColumn, !mindustry.Vars.mobile);
                return;
            }
        }
    }

    @Override
    public void act(float delta){
        super.act(delta);
        if(!visible) return;
        syncMobileSelectionBar();
        // Hide popup if user scrolled or focus left codeArea
        if(popup.isShowing()){
            float sy = scrollPane.getVisualScrollY();
            if((lastScrollY >= 0f && Math.abs(sy - lastScrollY) > 2f)
                || (Core.scene != null && Core.scene.getKeyboardFocus() != codeArea && !popup.isInteracting())){
                popup.hidePopup();
            }
            lastScrollY = sy;
        }else{
            lastScrollY = scrollPane.getVisualScrollY();
        }
        updateMobileImeInset();
        long now = Time.millis();
        if(scheduler.needsTick(now)){
            TsDiagnosticsEngine.AnalysisContext aCtx = analysisCtxProv != null ? analysisCtxProv.get() : TsDiagnosticsEngine.AnalysisContext.simple(false);
            TsDiagnosticsEngine.CompileContext cCtx = compileCtxProv != null ? compileCtxProv.get() : TsDiagnosticsEngine.CompileContext.defaults(false, false);
            scheduler.tick(now, aCtx, cCtx, cachedSchedulerListener);
        }
    }

    private void refreshAutocomplete(boolean forced){
        TsDiagnosticsEngine.AnalysisContext aCtx = analysisCtxProv != null ? analysisCtxProv.get() : TsDiagnosticsEngine.AnalysisContext.simple(false);
        String src = codeArea.getText();
        TsDiagnosticsEngine.FastResult fast = scheduler.latestFast();
        if(fast == null || fast.tokens == null || !src.equals(fast.tokens.source)){
            fast = TsDiagnosticsEngine.analyzeFast(src, 0L, aCtx, null);
        }
        List<TsCompletionItem> items = TsCompletionEngine.complete(
            src, codeArea.getCursorPosition(), fast, aCtx, forced);
        if(mindustry.Vars.mobile){
            popup.hidePopup();
            String query = "";
            if(!items.isEmpty()){
                TsCompletionItem first = items.get(0);
                String full = codeArea.getText();
                int s = Math.max(0, Math.min(first.replaceStart, full.length()));
                int e = Math.max(s, Math.min(codeArea.getCursorPosition(), full.length()));
                query = full.substring(s, e);
            }
            mobileCompletionBar.show(items, codeArea.getCurrentLineOneBased(), forced, query);
            return;
        }
        if(items.isEmpty()){
            popup.hidePopup();
            return;
        }
        if(Core.scene != null && popup.parent != Core.scene.root){
            Core.scene.add(popup);
        }
        if(!codeArea.getCaretStagePos(tmpCaretPos)){
            popup.hidePopup();
            return;
        }
        popup.show(items, tmpCaretPos);
    }

    private void applyDiagnostics(List<TsDiagnostic> diags){
        codeArea.setDiagnostics(diags);
        diagnosticsPanel.setDiagnostics(diags, codeArea.getText());
        diagnosticStripe.setDiagnostics(diags);
    }

    private TsAssistScheduler.Listener schedulerListener(){
        return new TsAssistScheduler.Listener(){
            @Override
            public void onFastReady(TsDiagnosticsEngine.FastResult result){
                applyDiagnostics(result.diagnostics);
                if(statusListener != null){
                    TsDiagnosticsEngine.DeepResult deep = scheduler.latestDeep();
                    int cnt = deep != null ? deep.instructionCount : -1;
                    int lim = deep != null ? deep.instructionLimit : 1000;
                    boolean over = deep != null && deep.overBudget;
                    statusListener.onStatusUpdated(cnt, lim, over, result.errorCount, result.warningCount);
                }
            }

            @Override
            public void onDeepReady(TsDiagnosticsEngine.DeepResult result){
                applyDiagnostics(result.allDiagnostics);
                if(statusListener != null){
                    statusListener.onStatusUpdated(result.instructionCount, result.instructionLimit,
                        result.overBudget, result.errorCount, result.warningCount);
                }
            }
        };
    }

    private boolean isFindBarAccessory(arc.scene.Element el){
        if(el == null || findBar == null) return false;
        arc.scene.Element cur = el;
        boolean insideFindBar = false;
        while(cur != null){
            if(cur instanceof arc.scene.ui.TextField) return false;
            if(cur == findBar){
                insideFindBar = true;
                break;
            }
            cur = cur.parent;
        }
        return insideFindBar;
    }

    private arc.scene.ui.TextField createInlineBarField(
        arc.func.Cons<String> onImeTextChanged,
        Runnable onImeAction,
        boolean isFindField
    ){
        class InlineBarField extends arc.scene.ui.TextField implements MobileImeBridge.Client{
            private boolean syncingFromIme;

            InlineBarField(){
                super("", Styles.nodeField);
                if(MobileImeBridge.get().isAvailable()){
                    this.hasInputDialog = true;
                }
                addListener(new arc.scene.event.FocusListener(){
                    @Override
                    public void keyboardFocusChanged(FocusEvent event, arc.scene.Element actor, boolean focused){
                        if(!focused && MobileImeBridge.get().isAvailable()){
                            arc.scene.Element target = event != null ? event.relatedActor : null;
                            if(target == null && Core.scene != null){
                                target = Core.scene.getHoverElement();
                            }
                            if(target == null && Core.scene != null && Core.input != null && Core.input.isTouched()){
                                arc.math.geom.Vec2 stagePos = Core.scene.screenToStageCoordinates(
                                    arc.util.Tmp.v1.set(Core.input.mouseX(), Core.input.mouseY()));
                                target = Core.scene.hit(stagePos.x, stagePos.y, true);
                            }
                            if(isFindBarAccessory(target)){
                                if(event != null) event.cancel();
                                return;
                            }
                            MobileImeBridge.get().end(InlineBarField.this);
                        }
                    }
                });
                addListener(new InputListener(){
                    @Override
                    public boolean touchDown(InputEvent event, float x, float y, int pointer, arc.input.KeyCode button){
                        hasInputDialog = MobileImeBridge.get().isAvailable();
                        if(pointer == 0 && MobileImeBridge.get().isAvailable()){
                            if(Core.scene != null) Core.scene.setKeyboardFocus(InlineBarField.this);
                            if(MobileImeBridge.get().isActiveClient(InlineBarField.this)){
                                MobileImeBridge.get().sync(InlineBarField.this);
                            }else{
                                MobileImeBridge.get().begin(InlineBarField.this);
                            }
                        }
                        return false;
                    }
                });
            }

            @Override
            public void addInputDialog(){
                // Disable Arc modal mobile AlertDialog; keep hasInputDialog=true when
                // MobileImeBridge is available so TextFieldClickListener never invokes
                // Core.input.setOnscreenKeyboardVisible(true) on GLSurfaceView on first tap.
                if(MobileImeBridge.get().isAvailable()){
                    this.hasInputDialog = true;
                }
            }

            @Override public String imeText(){ return getText(); }
            @Override public int imeSelectionStart(){
                int len = getText().length();
                return Math.max(0, Math.min(getCursorPosition(), len));
            }
            @Override public int imeSelectionEnd(){
                int len = getText().length();
                return Math.max(0, Math.min(getCursorPosition(), len));
            }
            @Override public boolean imeMultiline(){ return false; }

            @Override
            public void imeUpdate(String text, int selStart, int selEnd, int compStart, int compEnd){
                String safe = text == null ? "" : text.replace("\r", "").replace("\n", "");
                syncingFromIme = true;
                try{
                    if(!safe.equals(getText())){
                        setText(safe);
                        if(onImeTextChanged != null) onImeTextChanged.get(safe);
                    }
                    int len = safe.length();
                    int s0 = Math.max(0, Math.min(selStart, len));
                    int s1 = Math.max(0, Math.min(selEnd, len));
                    if(s0 != s1) setSelection(s0, s1);
                    else{ clearSelection(); setCursorPosition(s1); }
                }finally{
                    syncingFromIme = false;
                }
            }

            @Override
            public void imeAction(){
                if(onImeAction != null) onImeAction.run();
            }
        }
        InlineBarField field = new InlineBarField();
        if(isFindField){
            this.findImeClient = field;
        }else{
            this.replaceImeClient = field;
        }
        return field;
    }

    private void updateMobileImeInset(){
        if(!MobileImeBridge.get().isAvailable()) return;
        int kbPx = MobileImeBridge.get().getKeyboardHeightPx();
        boolean imeVisible = kbPx > 0;
        if(imeVisible != lastImeVisible){
            lastImeVisible = imeVisible;
            if(onImeVisibilityChanged != null){
                onImeVisibilityChanged.get(imeVisible);
            }
        }
        float targetPad = 0f;
        if(kbPx > 0 && Core.scene != null && Core.graphics != null){
            float gh = Math.max(1f, Core.graphics.getHeight());
            targetPad = kbPx * (Core.scene.getHeight() / gh);
        }
        if(Math.abs(targetPad - lastImeBottomPad) > 1f){
            lastImeBottomPad = targetPad;
            imeSpacer.invalidateHierarchy();
            invalidateHierarchy();
            if(targetPad > 0f){
                codeArea.ensureCursorVisible();
            }
        }
    }

    /** Slim right-edge diagnostic marker stripe (Workbench Error Stripe parity). */
    private final class DiagnosticStripe extends arc.scene.Element{
        private List<TsDiagnostic> items = java.util.Collections.emptyList();

        DiagnosticStripe(){
            addListener(new InputListener(){
                @Override
                public boolean touchDown(InputEvent event, float lx, float ly, int pointer, arc.input.KeyCode button){
                    if(items.isEmpty() || height <= 0f) return false;
                    int total = Math.max(1, codeArea.getLineCount());
                    float frac = 1f - Math.max(0f, Math.min(1f, ly / height));
                    int targetLine = Math.max(1, Math.min(total, Math.round(frac * total)));
                    TsDiagnostic best = null;
                    int bestDist = Integer.MAX_VALUE;
                    for(TsDiagnostic d : items){
                        int dist = Math.abs(d.line - targetLine);
                        if(dist < bestDist){
                            bestDist = dist;
                            best = d;
                        }
                    }
                    if(best != null){
                        codeArea.jumpToDiagnostic(best.line, best.column, best.endColumn, true);
                        return true;
                    }
                    return false;
                }
            });
        }

        void setDiagnostics(List<TsDiagnostic> diags){
            this.items = diags == null ? java.util.Collections.emptyList() : diags;
        }

        @Override
        public void draw(){
            if(items.isEmpty() || width <= 0f || height <= 0f) return;
            int total = Math.max(1, codeArea.getLineCount());
            float markH = Math.max(3f, arc.scene.ui.layout.Scl.scl(3f));
            for(TsDiagnostic d : items){
                float frac = Math.max(0f, Math.min(1f, (d.line - 0.5f) / total));
                float my = y + height - frac * height - markH * 0.5f;
                my = Math.max(y, Math.min(y + height - markH, my));
                arc.graphics.g2d.Draw.color(d.severity == TsDiagnostic.Severity.ERROR
                    ? RustwrightTheme.ERR_RED : RustwrightTheme.WARN_AMBER);
                mindustry.gen.Tex.whiteui.draw(x, my, width, markH);
            }
            arc.graphics.g2d.Draw.color();
        }
    }

    public void endMobileIme(){
        codeArea.endMobileIme();
        if(findImeClient != null && MobileImeBridge.get().isAvailable()){
            MobileImeBridge.get().end(findImeClient);
        }
        if(replaceImeClient != null && MobileImeBridge.get().isAvailable()){
            MobileImeBridge.get().end(replaceImeClient);
        }
        if(Core.scene != null){
            arc.scene.Element focus = Core.scene.getKeyboardFocus();
            if(focus == codeArea || focus == findField || focus == replaceField){
                Core.scene.setKeyboardFocus(null);
            }
        }
        if(lastImeVisible){
            lastImeVisible = false;
            if(onImeVisibilityChanged != null) onImeVisibilityChanged.get(false);
        }
        if(lastImeBottomPad > 0f){
            lastImeBottomPad = 0f;
            imeSpacer.invalidateHierarchy();
            invalidateHierarchy();
        }
    }

    /** Releases editor buffers, undo history, and diagnostic caches when the logic dialog closes. */
    public void releaseOnHide(){
        cleanupPopup();
        history.reset("");
        findMatches = new int[0];
        findActiveIndex = -1;
        dirty = false;
        codeArea.setDiagnostics(java.util.Collections.emptyList());
        codeArea.setCodeText("");
        diagnosticsPanel.setDiagnostics(java.util.Collections.emptyList(), "");
    }

    public float getImeSpacerHeight(){
        return lastImeBottomPad;
    }

    public TsMobileSymbolBar getMobileSymbolBar(){
        return mobileSymbolBar;
    }

    public boolean isFindBarOpen(){
        return findVisible;
    }

    /** Detaches floating popup from Scene root when dialog closes. */
    public void cleanupPopup(){
        if(lastImeVisible){
            lastImeVisible = false;
            if(onImeVisibilityChanged != null) onImeVisibilityChanged.get(false);
        }
        endMobileIme();
        popup.hidePopup();
        mobileCompletionBar.hideBar();
        popup.remove();
    }
}

package logicsugar.assist.ts.ui;

import arc.Core;
import arc.func.Prov;
import arc.math.geom.Vec2;
import arc.scene.ui.ScrollPane;
import arc.scene.ui.layout.Table;
import arc.util.Time;
import logicsugar.assist.EditHistory;
import logicsugar.assist.ts.CodeLanguage;
import logicsugar.assist.ts.TsAssistScheduler;
import logicsugar.assist.ts.TsBridge;
import logicsugar.assist.ts.TsCompletionEngine;
import logicsugar.assist.ts.TsCompletionItem;
import logicsugar.assist.ts.TsDiagnostic;
import logicsugar.assist.ts.TsDiagnosticsEngine;
import logicsugar.assist.ts.TsQuickGuide;
import logicsugar.assist.ts.TsLexer;
import logicsugar.assist.ts.TsParser;
import logicsugar.assist.ts.TsScopeIndex;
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
    private final TsAutocompletePopup popup;
    private final TsQuickGuidePanel guidePanel;
    private arc.scene.ui.layout.Cell<TsQuickGuidePanel> guideCell;
    private CodeLanguage currentLang = CodeLanguage.TS;
    private final TsAssistScheduler scheduler = new TsAssistScheduler();
    private final EditHistory history = new EditHistory();
    private final Vec2 tmpCaretPos = new Vec2();

    private Prov<TsDiagnosticsEngine.AnalysisContext> analysisCtxProv;
    private Prov<TsDiagnosticsEngine.CompileContext> compileCtxProv;
    private StatusListener statusListener;
    private boolean dirty = false;
    private boolean applyingHistory = false;
    private float lastScrollY = -1f;
    private final TsAssistScheduler.Listener cachedSchedulerListener = schedulerListener();

    public TsCodeEditorView(){
        setBackground(Styles.black8);

        codeArea = new CodeTextArea("");
        scrollPane = new ScrollPane(codeArea, Styles.smallPane);
        scrollPane.setFadeScrollBars(false);
        scrollPane.setScrollingDisabled(false, false);
        if(!mindustry.Vars.mobile) scrollPane.setFlickScroll(false);
        codeArea.setHostScrollPane(scrollPane);

        gutter = new CodeGutter(codeArea, scrollPane);

        diagnosticsPanel = new TsDiagnosticsPanel(diag -> {
            codeArea.jumpToDiagnostic(diag.line, diag.column, diag.endColumn, true);
        });

        popup = new TsAutocompletePopup(item -> {
            codeArea.applyCompletion(item);
            if(Core.scene != null) Core.scene.setKeyboardFocus(codeArea);
        });

        guidePanel = new TsQuickGuidePanel(
            rel -> showGuideForSymbol(rel.symbol, rel.namespace),
            line -> codeArea.jumpToDiagnostic(line, 1, 2, true),
            this::collapseGuideCell
        );

        // Main horizontal split: gutter + scrollable code area + right quick-guide drawer
        table(main -> {
            main.add(gutter).growY();
            main.add(scrollPane).grow();
            guideCell = main.add(guidePanel).growY().width(0f);
        }).grow().row();

        // Bottom collapsible Problems panel
        add(diagnosticsPanel).growX();

        wireEditorCallbacks();
    }

    private void wireEditorCallbacks(){
        codeArea.externalKeyHandler = key -> {
            if(popup.handleKeyDown(key)) return true;
            if(key == arc.input.KeyCode.escape && guidePanel.isOpen()){
                guidePanel.closePanel();
                return true;
            }
            return false;
        };
        codeArea.onCtrlClick = this::showGuideAt;
        codeArea.onTouchDismissPopup = popup::hidePopup;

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
            }else if(popup.isShowing()){
                refreshAutocomplete(false);
            }
        };

        codeArea.onTriggerAutocomplete = () -> refreshAutocomplete(true);

        codeArea.onCaretMoved = () -> {
            if(statusListener != null){
                statusListener.onCaretUpdated(codeArea.getCurrentLineOneBased(), codeArea.getCurrentColumnOneBased());
            }
        };

        codeArea.onUndoRequested = this::undo;
        codeArea.onRedoRequested = this::redo;
    }

    public void bindContexts(Prov<TsDiagnosticsEngine.AnalysisContext> aProv,
                             Prov<TsDiagnosticsEngine.CompileContext> cProv,
                             StatusListener listener){
        this.analysisCtxProv = aProv;
        this.compileCtxProv = cProv;
        this.statusListener = listener;
    }

    public void setLanguage(CodeLanguage lang){
        this.currentLang = lang == null ? CodeLanguage.TS : lang;
        codeArea.setLanguage(this.currentLang);
        if(guidePanel != null && guidePanel.isOpen() && guidePanel.getCurrentCard() != null){
            String curTitle = guidePanel.getCurrentCard().title;
            int dot = curTitle.indexOf('.');
            if(dot > 0){
                showGuideForSymbol(curTitle.substring(dot + 1), curTitle.substring(0, dot));
            }else{
                showGuideForSymbol(curTitle, null);
            }
        }
    }

    public void showGuideAt(int offset){
        TsQuickGuide.GuideCard card = TsQuickGuide.resolveAt(
            codeArea.getText(), offset, currentLang, currentScope(), isChineseLocale());
        if(card != null){
            openGuideCard(card);
        }
    }

    public void showGuideForSymbol(String symbol, String namespace){
        TsQuickGuide.GuideCard card = TsQuickGuide.resolveSymbol(
            symbol, namespace, currentLang, currentScope(), isChineseLocale());
        if(card != null){
            openGuideCard(card);
        }
    }

    public void hideGuide(){
        if(guidePanel != null) guidePanel.closePanel();
    }

    private void openGuideCard(TsQuickGuide.GuideCard card){
        popup.hidePopup();
        guidePanel.showCard(card);
        if(guideCell != null){
            guideCell.width(guidePanel.preferredPanelWidth());
            invalidateHierarchy();
        }
    }

    private void collapseGuideCell(){
        if(guideCell != null){
            guideCell.width(0f);
            invalidateHierarchy();
        }
    }

    private TsScopeIndex currentScope(){
        String src = codeArea.getText();
        return TsScopeIndex.build(TsParser.parse(TsLexer.lex(src, null, currentLang), null, currentLang));
    }

    private static boolean isChineseLocale(){
        if(Core.bundle != null && Core.bundle.getLocale() != null){
            String lang = Core.bundle.getLocale().getLanguage();
            if("zh".equalsIgnoreCase(lang)) return true;
        }
        if(Core.settings != null){
            String loc = Core.settings.getString("locale", "");
            if(loc != null && loc.startsWith("zh")) return true;
        }
        return false;
    }

    public void loadCode(String tsCode, boolean markDirty){
        String safe = tsCode == null ? "" : tsCode;
        popup.hidePopup();
        codeArea.setCodeText(safe);
        history.reset(safe);
        setDirty(markDirty);
        TsDiagnosticsEngine.AnalysisContext aCtx = analysisCtxProv != null ? analysisCtxProv.get() : TsDiagnosticsEngine.AnalysisContext.simple(false);
        TsDiagnosticsEngine.CompileContext cCtx = compileCtxProv != null ? compileCtxProv.get() : TsDiagnosticsEngine.CompileContext.defaults(false, false);
        scheduler.runNow(safe, aCtx, cCtx, cachedSchedulerListener);
    }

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

    public void focusEditor(){
        if(Core.scene != null){
            Core.scene.setKeyboardFocus(codeArea);
        }
    }

    public void hidePopup(){
        popup.hidePopup();
    }

    public boolean isPopupShowing(){
        return popup.isShowing();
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

    public void undo(){
        if(!history.canUndo()) return;
        String prev = history.undo(codeArea.getText());
        if(prev == null) return;
        applyingHistory = true;
        try{
            codeArea.setCodeText(prev);
            history.applied(prev);
            setDirty(true);
            scheduler.onDocumentEdited(prev, Time.millis());
        }finally{
            applyingHistory = false;
        }
    }

    public void redo(){
        if(!history.canRedo()) return;
        String next = history.redo(codeArea.getText());
        if(next == null) return;
        applyingHistory = true;
        try{
            codeArea.setCodeText(next);
            history.applied(next);
            setDirty(true);
            scheduler.onDocumentEdited(next, Time.millis());
        }finally{
            applyingHistory = false;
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
                codeArea.jumpToDiagnostic(d.line, d.column, d.endColumn, true);
                return;
            }
        }
    }

    @Override
    public void act(float delta){
        super.act(delta);
        if(!visible) return;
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
        long now = Time.millis();
        if(scheduler.needsTick(now)){
            TsDiagnosticsEngine.AnalysisContext aCtx = analysisCtxProv != null ? analysisCtxProv.get() : TsDiagnosticsEngine.AnalysisContext.simple(false);
            TsDiagnosticsEngine.CompileContext cCtx = compileCtxProv != null ? compileCtxProv.get() : TsDiagnosticsEngine.CompileContext.defaults(false, false);
            scheduler.tick(now, aCtx, cCtx, cachedSchedulerListener);
        }
    }

    private void refreshAutocomplete(boolean forced){
        TsDiagnosticsEngine.AnalysisContext aCtx = analysisCtxProv != null ? analysisCtxProv.get() : TsDiagnosticsEngine.AnalysisContext.simple(false);
        List<TsCompletionItem> items = TsCompletionEngine.complete(
            codeArea.getText(), codeArea.getCursorPosition(), scheduler.latestFast(), aCtx, forced);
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
        diagnosticsPanel.setDiagnostics(diags);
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

    /** Detaches floating popup from Scene root when dialog closes. */
    public void cleanupPopup(){
        popup.hidePopup();
        popup.remove();
    }
}

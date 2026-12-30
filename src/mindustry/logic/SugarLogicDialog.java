package mindustry.logic;

import arc.Core;
import arc.func.Cons;
import arc.func.Func;
import arc.func.Prov;
import arc.input.KeyCode;
import arc.scene.Element;
import arc.scene.Group;
import arc.scene.style.Drawable;
import arc.graphics.Color;
import arc.scene.ui.Button;
import arc.scene.ui.Dialog;
import arc.scene.ui.Label;
import arc.scene.ui.TextButton;
import arc.scene.ui.TextButton.TextButtonStyle;
import arc.scene.ui.TextField;
import arc.scene.ui.layout.Scl;
import arc.scene.ui.layout.Table;
import arc.struct.Seq;
import arc.util.Align;
import arc.util.Log;
import arc.util.Time;
import mindustry.Vars;
import mindustry.gen.Building;
import mindustry.gen.Icon;
import mindustry.gen.LogicIO;
import mindustry.gen.Tex;
import mindustry.graphics.Pal;
import mindustry.logic.LExecutor;
import mindustry.ui.Fonts;
import mindustry.ui.Styles;
import mindustry.ui.dialogs.BaseDialog;
import mindustry.world.blocks.logic.LogicBlock;
import logicsugar.FunctionLibrary;
import logicsugar.FunctionLibraryDialog;
import logicsugar.assist.BottomBarLayout;
import logicsugar.assist.EditHistory;
import logicsugar.assist.InstructionBudget;
import logicsugar.assist.SelectionClipboardUi;
import logicsugar.assist.SugarTooltip;
import logicsugar.assist.tutorial.FirstAddHintBar;
import logicsugar.assist.tutorial.QuickRefDrawer;
import logicsugar.assist.tutorial.TutorialCatalog;
import logicsugar.assist.tutorial.TutorialHints;
import arc.scene.event.InputEvent;
import arc.scene.event.InputListener;
import logicsugar.assist.ProgramDiagnostics;
import logicsugar.assist.ProgramOutline;
import logicsugar.assist.SymbolRefactor;
import logicsugar.assist.VarClipboard;
import logicsugar.assist.expr.ExprCompiler;
import logicsugar.assist.expr.ExprHook;
import logicsugar.LogicSugarSettings;
import logicsugar.assist.L10n;
import logicsugar.assist.expr.ExprStatement;
import logicsugar.assist.ts.CodeLanguage;
import logicsugar.assist.ts.SugarToTs;
import logicsugar.assist.ts.TsBridge;
import logicsugar.assist.ts.TsDiagnosticsEngine;
import logicsugar.assist.ts.ui.TsCodeEditorView;
import logicsugar.assist.ts.ui.TsMlogPreviewDialog;
import logicsugar.assist.ts.ui.TsTopBar;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Set;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.WeakHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public class SugarLogicDialog extends LogicDialog{
    private static final String compiledCopyName = "logicsugar-copy-compiled";
    private static final String originalViewName = "logicsugar-view-original";
    private static final String unreadableCopyName = "logicsugar-copy-unreadable";
    private static final String ideDiagnosticsName = "logicsugar-ide-diagnostics";
    private static final String ideRenameName = "logicsugar-ide-rename";
    private static final String ideOutlineName = "logicsugar-ide-outline";
    private static final Field consumerField = field(LogicDialog.class, "consumer");
    private static final Field forceRestartField = optionalField(LogicDialog.class, "forceRestart");
    /** LogicDialog.privileged is package-private and lives in the MindustryX mod class loader at
     *  runtime, so it must be read reflectively (cross-loader package access throws
     *  IllegalAccessError). Both this and consumer keep the hard field(): they are load-bearing
     *  for the dialog (there is no degraded mode), unlike SugarCanvas's optional feature fields. */
    private static final Field privilegedField = field(LogicDialog.class, "privileged");
    /** Mirrors LogicBlock.maxCompressedLen (private upstream); read reflectively so the limit
     *  tracks upstream instead of drifting silently when the game adjusts it. */
    private static final int maxCompressedBytes = compressedLimit();
    private final Map<Object, String> drafts = new WeakHashMap<>();

    public enum EditorMode{
        BLOCK,
        CODE
    }

    private EditorMode editorMode = EditorMode.BLOCK;
    private final Map<Object, logicsugar.assist.ts.TsDraftStore.Entry> tsDrafts = new WeakHashMap<>();
    private final Map<Object, Map<Integer, String>> tsLabelNames = new WeakHashMap<>();
    private TsTopBar tsTopBar;
    private TsCodeEditorView tsCodeView;
    private logicsugar.assist.ts.TsSourceMap lastCodeSourceMap;
    private logicsugar.assist.ts.ui.TsMobileEditorDialog mobileCodeDialog;
    /** When closing directly from CODE mode, holds the compiled Sugar source to submit without canvas round-trip. */
    private static final Object LIBRARY_DRAFT_KEY = new Object();
    private String pendingCodeSubmitSugar;
    private boolean codeClosePromptOpen;
    /** Cached copy-button scan results (see {@link #installCompiledCopy}); cleared on hide. */
    private TextButton cachedCopyButton;
    private Table cachedCopyMenu;
    private Dialog cachedCopyDialog;
    /** Set by the edit button's click (see {@link #installEditHook}): the export dialog instance
     *  we may mount menus into was opened by <em>our</em> button. A reference rather than a flag:
     *  a stale flag could latch onto a later foreign dialog, while an instance can be re-checked. */
    private Dialog pendingExportDialog;
    private TextButton originalViewButton;
    private Table originalViewMenu;
    private Dialog originalViewDialog;
    /** Raw code and recovered source for the optional original/Sugar view toggle. */
    private String originalCode;
    private String recoveredSugar;
    private boolean showingOriginal;
    public LExecutor executor;

    /** 原版「变量」按钮由本类保留：它打开原版变量表/内置变量对话框。
     *  本类不再替换它（Vars/Memory/Properties 界面属于 Mlog Dev Tools 的重叠功能，已移除）。 */
    /** When true, a failed compile during a close is passed back to the caller as raw sugar
     *  instead of being dropped. Used by the function library editing session (executor == null),
     *  so processor edits are never affected. */
    public boolean passThroughSugarOnError;
    /** The stored code as it was when the dialog opened (stale-close protection). */
    private String openedCode = "";
    /** The sugar (or compiled fallback) the canvas was loaded with. */
    private String editable = "";
    /** Canvas snapshot (with persisted labels) captured immediately after super.show(...) so an
     *  untouched open-and-close does not recompile or re-configure (restart) the processor. */
    private String openedCanvasSnap = "";
    private boolean openedFromDraft;
    /** Set around internal canvas.load() reloads (undo/redo, rename, original view toggle) so
     *  restoreLabelsFromLoadedText does not wipe tsLabelNames when the reloaded text lacks
     *  # @ls-label lines. */
    private boolean preserveLabelsOnNextLoad;
    /** True when the processor held unparseable code and the editor fell back to an empty canvas. */
    private boolean openedUnreadable;
    /** Embedded plus local library snapshot for this editing session. */
    private SugarCompiler.EffectiveLibrary effectiveLibrary = SugarCompiler.effectiveLibrary("", null, "");
    /** Content hash of the library file when the dialog opened; used to refresh the stale
     *  session snapshot when the library is edited while the processor editor stays open. */
    private int libraryHashAtOpen;
    private boolean editingPrivileged;
    /** Shown only during library-file editing sessions: closes without saving. */
    private Button discardButton;
    private Element editButton;
    private float menuScanTimer;
    /** Ctrl+Z/Y 的长按去抖：正在按住的键；物理松开后清空（见 {@link #pollEditorShortcuts}）。 */
    private KeyCode heldEditorShortcut;
    /** 跨逻辑复制的菜单与 Ctrl+C/V。共存档在对方画布上另挂一份，见 {@link SelectionClipboardUi}。 */
    private final SelectionClipboardUi selectionClipboard = new SelectionClipboardUi();
    /** Live compiled-size banner; rebuilt with the vanilla button row. */
    private Label budgetLabel;
    private float budgetTimer;
    private boolean budgetToastShown;
    /** One-time notice that another mod raised {@code LExecutor.maxInstructions}; LogicSugar
     *  keeps enforcing the vanilla 1000-instruction product limit regardless. */
    private boolean budgetPinNoticeShown;
    /** One-shot: the over-budget escape chose "discard changes and close", so the close-time
     *  submit must not write sugar (the processor keeps the program it opened with). */
    private boolean closingWithoutSave;
    /** The over-budget confirm is modal; this keeps a repeated close attempt from stacking copies. */
    private boolean overBudgetConfirmOpen;
    private InstructionBudget.Snapshot lastBudget;
    private String lastBudgetSugar;
    private SugarCompiler.FuncMode lastBudgetMode;
    private String lastBudgetLibText;
    private final EditHistory history = new EditHistory();
    private String lastHistorySnap = "";
    private float historyTimer;
    private float historyIdle;
    private Button undoButton;
    private Button redoButton;
    private final Table noticeSlot = new Table();
    private String activeNoticeText = null;
    /** Width used by the last desktop bottom-bar layout; changed after the dialog gets a real size. */
    private float bottomButtonsWidth = -1f;

    /** Fixed size of one bottom-bar button cell; vanilla setup() uses the same 160x64.
     *  <p>These are <b>declared</b> units: arc multiplies every Cell size/pad/margin by
     *  {@code Scl.scl}, so the live layout calls them 400px wide on a 2.5x phone. Anything
     *  compared against a measured width must go through {@code Scl.scl} too — see
     *  {@link #layoutBottomButtons()} and {@link BottomBarLayout#scaledWidths}.</p> */
    private static final float barButtonWidth = 160f;
    private static final float barButtonHeight = 64f;
    /** Side padding of every bottom-bar cell, and of every packed row's own edges. */
    private static final float barCellPad = 8f;
    /** Instruction-budget label cell: 180px content plus its side pads. */
    private static final float barBudgetWidth = 180f + 2f * barCellPad;
    /** Horizontal padding reserved by every bottom-bar row. */
    private static final float barRowPad = 2f * barCellPad;

    public SugarLogicDialog(){
        super();
        hidden(() -> {
            FirstAddHintBar.dismiss();
            clearNoticeBanner();
            history.reset("");
            lastHistorySnap = "";
            lastCodeSourceMap = null;
            if(tsCodeView != null) tsCodeView.releaseOnHide();
            if(canvas instanceof SugarCanvas sc) sc.clearForHide();
            if(mobileCodeDialog != null && mobileCodeDialog.isShown()){ mobileCodeDialog.clearActions(); mobileCodeDialog.hide(null); }
        });
        clearChildren();
        canvas = new SugarCanvas();
        if(canvas instanceof SugarCanvas sugarCanvas){
            sugarCanvas.afterMutate = this::recordCanvasHistory;
            sugarCanvas.afterLoad = this::restoreLabelsFromLoadedText;
        }
        tsCodeView = new TsCodeEditorView();
        tsCodeView.visible = false;
        tsTopBar = new TsTopBar(new TsTopBar.Callbacks(){
            @Override public void onSelectBlockMode(){ switchToBlockMode(); }
            @Override public void onSelectCodeMode(){ switchToCodeMode(); }
            @Override public void onToggleDiagnostics(){ tsCodeView.toggleDiagnosticsPanel(); }
            @Override public void onFormatCode(){ tsCodeView.formatCurrentCode(); }
            @Override public void onPreviewMlog(){ openMlogPreview(); }
            @Override public void onCycleLanguage(){ cycleCodeLanguage(); }
            @Override public void onToggleFind(){ if(tsCodeView != null) tsCodeView.openFindBar(); }
            @Override public void onToggleGuide(){ if(tsCodeView != null) tsCodeView.toggleGuidePanel(); }
            @Override public void onUndo(){ if(tsCodeView != null) tsCodeView.undo(); }
            @Override public void onRedo(){ if(tsCodeView != null) tsCodeView.redo(); }
            @Override public void onAdjustLineSpacing(int delta){ if(tsCodeView != null) tsCodeView.adjustLineSpacing(delta); }
            @Override public int getLineSpacingPercent(){ return tsCodeView != null ? tsCodeView.getLineSpacingPercent() : 120; }
        });
        tsCodeView.onImeVisibilityChanged = this::setBottomButtonsCollapsedForIme;
        addCaptureListener(new arc.scene.event.InputListener(){
            @Override
            public boolean keyDown(arc.scene.event.InputEvent event, arc.input.KeyCode keycode){
                if(editorMode == EditorMode.CODE && (keycode == arc.input.KeyCode.back || keycode == arc.input.KeyCode.escape)){
                    logicsugar.assist.ts.ui.MobileImeBridge ime = logicsugar.assist.ts.ui.MobileImeBridge.get();
                    if(ime.isKeyboardVisible()){
                        ime.dismissKeyboard();
                        event.stop();
                        return true;
                    }
                    if(ime.wasKeyboardRecentlyDismissed(250L)){
                        event.stop();
                        return true;
                    }
                }
                return false;
            }
        });
        if(Vars.mobile){
            mobileCodeDialog = new logicsugar.assist.ts.ui.TsMobileEditorDialog(
                new logicsugar.assist.ts.ui.TsMobileEditorDialog.Callbacks(){
                    @Override public void onBackToBlocks(){
                        if(tsCodeView != null && tsCodeView.isFindBarOpen()){
                            tsCodeView.closeFindBar();
                            return;
                        }
                        switchToBlockMode();
                    }
                    @Override public void onSaveAndClose(){ hide(); }
                    @Override public void onToggleDiagnostics(){ if(tsCodeView != null) tsCodeView.toggleDiagnosticsPanel(); }
                    @Override public void onFormatCode(){ if(tsCodeView != null) tsCodeView.formatCurrentCode(); }
                    @Override public void onPreviewMlog(){ openMlogPreview(); }
                    @Override public void onCycleLanguage(){ cycleCodeLanguage(); }
                    @Override public void onToggleFind(){ if(tsCodeView != null) tsCodeView.openFindBar(); }
                    @Override public void onToggleGuide(){ if(tsCodeView != null) tsCodeView.toggleGuidePanel(); }
                    @Override public void onUndo(){ if(tsCodeView != null) tsCodeView.undo(); }
                    @Override public void onRedo(){ if(tsCodeView != null) tsCodeView.redo(); }
                    @Override public boolean canUndo(){ return tsCodeView != null && tsCodeView.canUndo(); }
                    @Override public boolean canRedo(){ return tsCodeView != null && tsCodeView.canRedo(); }
                    @Override public void onAdjustLineSpacing(int delta){ if(tsCodeView != null) tsCodeView.adjustLineSpacing(delta); }
                    @Override public int getLineSpacingPercent(){ return tsCodeView != null ? tsCodeView.getLineSpacingPercent() : 120; }
                    @Override public void onBeforeOpenModal(){ if(tsCodeView != null) tsCodeView.endMobileIme(); }
                    @Override public void onPasteClipboard(){ if(tsCodeView != null) tsCodeView.pasteFromClipboard(); }
                    @Override public void onSelectAll(){ if(tsCodeView != null){ tsCodeView.selectAllCode(); } }
                    @Override public void onDismissNotice(){ clearNoticeBanner(); }
                });
        }
        tsCodeView.bindContexts(this::buildTsAnalysisContext, this::buildTsCompileContext,
            new TsCodeEditorView.StatusListener(){
                @Override
                public void onStatusUpdated(int count, int limit, boolean over, int errs, int warns){
                    tsTopBar.updateBudget(count, limit, over);
                    tsTopBar.updateDiagnostics(errs, warns);
                    if(mobileCodeDialog != null){
                        mobileCodeDialog.updateBudget(count, limit, over);
                        mobileCodeDialog.updateDiagnostics(errs, warns);
                    }
                }
                @Override
                public void onCaretUpdated(int line, int col){
                    tsTopBar.updateCaret(line, col);
                    if(mobileCodeDialog != null){
                        mobileCodeDialog.updateCaret(line, col);
                    }
                }
                @Override
                public void onDirtyChanged(boolean dirty){
                }
            });
        canvas.name = "canvas";
        add(tsTopBar).growX().minWidth(0f).name("logicsugar-ts-topbar");
        row();
        noticeSlot.name = "logicsugar-notice-banner";
        add(noticeSlot).growX().minWidth(0f);
        row();
        if(Vars.mobile){
            add(canvas).grow().minHeight(0f).name("logicsugar-editor-stack");
        }else{
            stack(canvas, tsCodeView).grow().minHeight(0f).name("logicsugar-editor-stack");
        }
        row();
        add(buttons).growX().name("buttons");
        // direct entry to the global function library, next to the other editor actions
        buttons.button("@logicsugar.funclib.open", Icon.book, () -> new FunctionLibraryDialog().show()).name("funclib");
        // library-file editing sessions (executor == null) offer a discard escape so a user
        // who cannot or does not want to fix the library is not trapped in the reopen loop
        discardButton = buttons.button("@logicsugar.funclib.discard", Icon.cancel, this::discardLibraryChanges).get();
        discardButton.name = "funclib-discard";
        discardButton.visible = false;
        // vanilla LogicDialog registers shown(setup), and setup() rebuilds the button row
        // (clearChildren) on EVERY show — wiping anything added outside it. Re-append the
        // Sugar-owned buttons after each rebuild; find() guards make it idempotent.
        shown(this::installSugarButtons);
        // Vanilla's onResize re-runs setup() — which clears `buttons` — whenever LCanvas.isCompact()
        // or the portrait flag flips (window resize, phone rotation). `shown` does not fire again,
        // so without this hook the Sugar buttons stay gone until the editor is reopened. The
        // installer is idempotent (find() guards) and ends in layoutBottomButtons(), so repeating
        // it on a resize neither duplicates listeners nor double-adds a control.
        onResize(this::installSugarButtons);
        update(() -> {
            installEditHook();
            // Device-independent on purpose: mobile and narrow desktop windows take the same
            // width-driven path. Gating this on Vars.mobile/isPortrait() is what left the phone
            // bar on vanilla's fixed-width row, which cannot be compressed to the stage width and
            // so leaves its first and last controls off screen. The width check is what keeps
            // this from re-parenting half the bar every single frame.
            float width = buttons.getWidth();
            if(width > 0f && Math.abs(width - bottomButtonsWidth) > 1f){
                // The shown callback can run before the parent table has measured this
                // row. Re-run once its actual width is available (and after a resize).
                layoutBottomButtons();
            }
            menuScanTimer += Time.delta;
            if(menuScanTimer >= 6f){
                menuScanTimer = 0f;
                installCompiledCopy();
                installOriginalView();
                installInspectionCopy();
                installIdeTools();
            }
            if(editorMode == EditorMode.BLOCK){
                selectionClipboard.tick(canvas, this);
                budgetTimer += Time.delta;
                if(budgetTimer >= 24f){
                    budgetTimer = 0f;
                    refreshInstructionBudget();
                }
                historyTimer += Time.delta;
                if(historyTimer >= 8f){
                    historyTimer = 0f;
                    pollCanvasHistory();
                }
                pollEditorShortcuts();
            }
        });
    }

    /**
     * 编辑器级快捷键：Ctrl+Z / Ctrl+Y 撤销重做。Ctrl+C / Ctrl+V 在 {@link SelectionClipboardUi}。
     *
     * <p>轮询而不是事件驱动，因为事件派发有两个坑，而轮询对两者都不敏感：</p>
     * <ul>
     *   <li><b>焦点。</b>{@code Scene.keyDown} 只把事件交给当前键盘焦点，再沿父链冒泡。对话框
     *       显示时焦点是自己，但用户一旦编辑过某个输入框、随后点了别处，Mindustry 的
     *       {@code UI.update} 会把焦点清成 null —— 此后事件从 root 开始，挂在对话框上的
     *       capture 监听器根本收不到（撤销因此看起来"有时不灵"）。反过来，<b>arc 的
     *       {@code handle()} 只标记 handled、不停止冒泡</b>，所以输入框也没法靠"消费"按键
     *       保护自己（在 Expr 输入框里按 Ctrl+Z 会撤销画布而不是文本）。两件事都靠
     *       {@link arc.scene.Scene#hasField()} 一次问清。</li>
     *   <li><b>生命周期。</b>冲突设置一切换，编辑器实例就被换掉；轮询随实例来去，不必注册和
     *       注销场景监听器，也就没有重复挂载或悬空引用的问题。</li>
     * </ul>
     *
     * <p>帧序上是安全的：按键状态由 {@code input.postUpdate()} 在整帧最后清除，而本回调跑在
     * {@code ApplicationListener.update()} 里、早于它 —— 与 Mindustry 自己的快捷键
     * （{@code Vars.control}）读的是同一份状态。</p>
     */
    private void pollEditorShortcuts(){
        // 松手用物理状态判断，不用 key-up 事件：窗口失焦时事件可能丢，一旦丢了按键就会卡成
        // "一直按着"，之后所有按键都失效。这同时也是唯一需要的去抖 —— keyTap 在系统连发期间
        // 持续为真，不挡住的话按住不放会一直撤销、一直粘贴。
        if(heldEditorShortcut != null && !Core.input.keyDown(heldEditorShortcut)) heldEditorShortcut = null;
        if(heldEditorShortcut != null || Vars.mobile || !isShown()) return;
        // 盖在上面的对话框（MDT 的 Vars / Log / Profiler、函数库编辑器等）拥有快捷键。本对话框
        // 仍然 isShown()，但底下的画布不该再撤销/重做——那会和上面那张各做一次。
        if(!SelectionClipboardUi.isFront(this)) return;
        // 输入框优先。Mindustry 在点击非输入框处就会清掉焦点，所以这一问等价于"用户此刻在打字"。
        if(Core.scene != null && Core.scene.hasField()) return;
        if(!Core.input.ctrl() || Core.input.alt()) return;

        if(Core.input.keyTap(KeyCode.z)){
            heldEditorShortcut = KeyCode.z;
            if(Core.input.shift()){
                performRedo();
            }else{
                performUndo();
            }
        }else if(Core.input.keyTap(KeyCode.y)){
            heldEditorShortcut = KeyCode.y;
            performRedo();
        }
    }

    /** Re-appends the Sugar-owned buttons after vanilla {@code setup()} has rebuilt the row. */
    private void installSugarButtons(){
        if(buttons.find("funclib") == null){
            buttons.button("@logicsugar.funclib.open", Icon.book, () -> new FunctionLibraryDialog().show()).name("funclib");
        }
        if(buttons.find("funclib-discard") == null){
            discardButton = buttons.button("@logicsugar.funclib.discard", Icon.cancel, this::discardLibraryChanges).get();
            discardButton.name = "funclib-discard";
        }
        // show() sets this before super.show() fires the shown callbacks, so re-apply it here
        discardButton.visible = executor == null;
        // The processor-inspection copies (variables dump + print buffer) are mounted into the
        // edit menu by installInspectionCopy(), not here: the bar is width-bound, and two more
        // fixed-width cells are what pushed it off narrow windows.
        installBudgetLabel();
        installHistoryButtons();
        bottomButtonsWidth = -1f;
        layoutBottomButtons();
    }

    /**
     * Keeps the vanilla {@code @add} control in the packed action group: claims it by shape (see
     * {@link BottomBarLayout#claimAddButton}) and, when the row has nothing left to claim — a fork
     * that named or replaced that button — rebuilds the same action under our own name instead of
     * silently dropping it.
     *
     * <p>2026-10 报告（底栏「添加积木」直接消失）的成因是这次声明跑得太晚且靠位置认人：
     * 那次改动先把原版变量按钮摘掉、再把替身接到行尾，位置猜测因此落在函数库
     * 按钮上，真正的 Add 随整行一起被 {@link #layoutBottomButtons} 清掉。按形状认人不看位置，但仍
     * 必须发生在清行之前，所以调用点就在 {@code layoutBottomButtons} 开头。</p>
     * <p>（变量按钮的替身已随 MDT 重叠功能移除，原版按钮现在原样保留；这段历史说明仍适用：
     * 认按钮只按形状，不按位置。）</p>
     */
    private void installAddButton(){
        Element claimed = BottomBarLayout.claimAddButton(buttons);
        if(claimed instanceof Button button){
            // Vanilla disables @add at LExecutor.maxInstructions, which another mod may raise
            // (MDT's slider). The saved product is still capped at the vanilla limit, so replace
            // the predicate with the pinned budget: the control stops where the save would.
            button.setDisabled(() -> canvas.statements.getChildren().size >= InstructionBudget.vanillaLimit());
            return;
        }
        buttons.button("@add", Icon.add, this::showAddDialog).name("add")
            .disabled(t -> canvas.statements.getChildren().size >= InstructionBudget.vanillaLimit());
    }

    /**
     * Rebuilds the bottom bar so that no control is ever squeezed or painted over.
     *
     * <p>Vanilla {@code setup()} leaves {@code buttons.defaults().size(160f, 64f)} on this
     * row. That default sets a positive <em>maximum</em> width as well as a minimum, so every
     * container cell added here used to be clamped to a single button; the fixed 160px
     * children of that container then overflowed it and the inspection controls painted
     * straight over the action controls (buttons-overlapping report, 2026-09). The inherited
     * maximum is cleared before any container is added — a non-positive maximum means
     * "unbounded" in Table's layout math.</p>
     *
     * <p>The width logic runs on <b>every</b> device, mobile included. It used to return early
     * for {@code Vars.mobile || isPortrait()} and keep vanilla's single fixed-width row there,
     * which is the report this method now answers: {@code TextButton} pins its label's minimum
     * width to the text width, so on a phone that row cannot be compressed down to the screen.
     * A row wider than the stage gets pushed out of the visible area once
     * {@code Element.keepInStage()} pulls its overflowing edge back onto the stage, which is how
     * the first and last controls — the back button and the function-library button — end up cut
     * off with no way to press them. Wrapping onto rows that really fit is the only layout that
     * keeps every control on screen at a usable size.</p>
     *
     * <p>Talking about "the width" is only meaningful once the units are fixed. The cells
     * declared here are scaled by {@code Scl.scl} when arc stores them, so on a phone (scale
     * 2.5) one button really occupies 400 scene units. The packer must therefore be handed the
     * scaled widths together with the measured bar width: feeding it the declared 160s against
     * the real bar is what let seven cells share one phone row that truly needed 2000 scene
     * units, pushing the two end buttons off screen (2026-09 phone report).</p>
     */
    private void layoutBottomButtons(){
        // The vanilla @add control is anonymous and this is the pass that consumes (and clears) the
        // row, so it has to be claimed here, before anything is reparented — see installAddButton.
        installAddButton();

        // Add closes the action group: it is the control used most often while editing (a
        // statement lands right where the pointer already is), and keeping it last also puts it
        // next to the inspection readout instead of buried between the view controls.
        Element[] centered = editorMode == EditorMode.CODE ? new Element[]{
            buttons.find("back"),
            buttons.find("edit"),
            buttons.find("variables"),
            buttons.find("funclib"),
            buttons.find("funclib-discard")
        } : new Element[]{
            buttons.find("back"),
            buttons.find("edit"),
            buttons.find("variables"),
            buttons.find("funclib"),
            buttons.find("funclib-discard"),
            buttons.find("logicsugar-undo"),
            buttons.find("logicsugar-redo"),
            buttons.find("add")
        };
        // Only the readout is a bar control now; the two clipboard actions live in the edit menu
        // (see installInspectionCopy), which has room for them and no width budget to blow.
        Element[] debug = {
            buttons.find("instruction-budget")
        };

        buttons.clearChildren();
        // See the method comment: vanilla's 160px default maximum would clamp the containers
        // below to a single button and let their fixed-size children overlap each other.
        buttons.defaults().maxWidth(0f).maxHeight(0f).minHeight(0f);

        Table centeredTable = new Table();
        centeredTable.defaults().size(barButtonWidth, barButtonHeight);
        centeredTable.center();
        for(Element element : centered){
            // Hidden optional actions (for example the library-only discard button) must not
            // reserve an invisible slot, otherwise the visible action group is off-center.
            if(element != null && element.visible) centeredTable.add(element);
        }

        Table debugTable = new Table();
        debugTable.defaults().size(barButtonWidth, barButtonHeight);
        debugTable.right().marginRight(12f);
        for(Element element : debug){
            if(element == null || !element.visible) continue;
            addBarCell(debugTable, element);
        }

        float available = buttons.getWidth();
        // Before the first layout the row has no measured width yet; the screen is an upper
        // bound for it (dialog windows fill their parent), so that first pass is only ever
        // corrected towards a narrower bar by the update() re-check installed above.
        if(available <= 0f) available = Core.graphics.getWidth();
        bottomButtonsWidth = buttons.getWidth();

        // Every Cell size/pad/margin below is multiplied by this scale when arc stores it, so a
        // "160px" button is 160 * uiScale scene units wide (400px on a 2.5x phone). The widths
        // measured off the live layout — available, getPrefWidth() — are already in those scene
        // units, so every declared number used in the comparisons must be scaled the same way.
        // Comparing the declared 160 against the real bar is what packed all seven phone cells
        // into one row that was 2.5x wider than the screen (2026-09 phone report).
        float uiScale = Scl.scl(1f);

        // 1) Everything on one row: actions centered, inspection controls anchored to the
        //    right edge.  Both groups are full-width layers of a stack, so they may only share
        //    the row while their footprints cannot touch.  This is the shape every wide window
        //    uses; the packing below is the fallback for everything narrower.
        float sideWidth = debugTable.getPrefWidth() + Scl.scl(12f);
        float wideEnough = centeredTable.getPrefWidth() + 2f * sideWidth + Scl.scl(barRowPad);
        if(available >= wideEnough){
            if(tsTopBar != null) tsTopBar.setBlockBudgetVisible(false);
            Table debugRegion = new Table();
            debugRegion.right();
            debugRegion.add(debugTable).right();
            buttons.stack(centeredTable, debugRegion).growX().height(barButtonHeight).padLeft(barCellPad).padRight(barCellPad);
            buttons.invalidateHierarchy();
            return;
        }

        // 2a) Narrow Block Mode (mobile portrait / narrow window):
        //     Move instruction & storage readout to the empty top-right corner of TsTopBar,
        //     and pack all bottom actions into a compact 2-row layout:
        //       Row 1 (icon-only): Back, FuncLib, Undo, Redo (+ Discard in library sessions)
        //       Row 2 (icon+text): Variables, Edit, Add
        if(editorMode == EditorMode.BLOCK){
            if(tsTopBar != null) tsTopBar.setBlockBudgetVisible(true);
            Element varsBtn = findInArray(centered, "variables");
            Element editBtn = findInArray(centered, "edit");
            Element addBtn = findInArray(centered, "add");
            Element discardEl = findInArray(centered, "funclib-discard");
            boolean showDiscard = discardEl != null && discardEl.visible;

            Table row1 = new Table();
            row1.center();
            float iconRowH = 58f;
            row1.defaults().growX().height(iconRowH).pad(0f, 1f, 0f, 1f);

            arc.scene.ui.ImageButton cBack = row1.button(Icon.left, Styles.defaulti, this::hide).get();
            cBack.name = "back";
            arc.scene.ui.ImageButton cFunc = row1.button(Icon.book, Styles.defaulti, () -> new FunctionLibraryDialog().show()).get();
            cFunc.name = "funclib";
            arc.scene.ui.ImageButton cUndo = row1.button(Icon.undo, Styles.defaulti, this::performUndo).get();
            cUndo.name = "logicsugar-undo";
            undoButton = cUndo;
            arc.scene.ui.ImageButton cRedo = row1.button(Icon.redo, Styles.defaulti, this::performRedo).get();
            cRedo.name = "logicsugar-redo";
            redoButton = cRedo;
            if(showDiscard){
                arc.scene.ui.ImageButton cDiscard = row1.button(Icon.cancel, Styles.defaulti, this::discardLibraryChanges).get();
                cDiscard.name = "funclib-discard";
                discardButton = cDiscard;
            }
            refreshHistoryButtons();

            Table row2 = new Table();
            row2.center();
            float textRowH = 62f;
            row2.defaults().growX().minWidth(0f).height(textRowH).pad(0f, 1f, 0f, 1f);
            if(varsBtn != null && varsBtn.visible) row2.add(varsBtn);
            if(editBtn != null && editBtn.visible) row2.add(editBtn);
            if(addBtn != null && addBtn.visible) row2.add(addBtn);

            buttons.add(row1).growX().minWidth(0f).height(iconRowH).pad(0f, 3f, 0f, 3f).row();
            buttons.add(row2).growX().minWidth(0f).height(textRowH).pad(0f, 3f, 0f, 3f);
            buttons.invalidateHierarchy();
            return;
        }

        // 2b) Narrow Code Mode fallback: pack the
        //    individual cells into rows that really fit, so nothing is squeezed into its
        //    neighbour.  A cell never shares a row unless that row can hold it; at worst a
        //    single cell keeps a row to itself rather than being dropped or overlapped.
        float rowSpace = available - Scl.scl(barRowPad);
        // The instruction-budget label is not just the widest cell (196px), it is also the only
        // cell that may be given up: on a bar barely wider than the screen it costs a whole extra
        // row of height for a readout the over-budget toast already reports.  A control the user
        // cannot press is a real loss, a readout is not, so every pressable cell stays on the bar
        // whatever the width.  A row too narrow for the label itself never shows it.
        boolean budgetLabelFits = rowSpace >= Scl.scl(barBudgetWidth);
        ArrayList<Element> packed = new ArrayList<>();
        for(Element element : centered){
            if(element != null && element.visible) packed.add(element);
        }
        for(Element element : debug){
            if(element == null || !element.visible) continue;
            if(element == budgetLabel && !budgetLabelFits) continue;
            packed.add(element);
        }
        float[] widths = new float[packed.size()];
        for(int i = 0; i < widths.length; i++){
            widths[i] = packed.get(i) == budgetLabel ? barBudgetWidth : barButtonWidth;
        }

        // Declared units -> scene units; see uiScale above and addBarCell below (the label's cell
        // is declared as 180 + 8 + 8, i.e. barBudgetWidth, so the two stay in step).
        widths = BottomBarLayout.scaledWidths(uiScale, widths);

        int[] rows = BottomBarLayout.packRows(rowSpace, widths);
        int index = 0;
        for(int row = 0; row < rows.length; row++){
            Table rowTable = new Table();
            rowTable.defaults().size(barButtonWidth, barButtonHeight);
            rowTable.center();
            for(int cell = 0; cell < rows[row]; cell++){
                addBarCell(rowTable, packed.get(index++));
            }
            buttons.add(rowTable).growX().height(barButtonHeight).padLeft(barCellPad).padRight(barCellPad);
            if(row < rows.length - 1) buttons.row();
        }
        buttons.invalidateHierarchy();
    }

    /**
     * Adds one bottom-bar cell. The instruction-budget label keeps its wider cell — that cell is
     * where {@link #barBudgetWidth} comes from, so the two must stay in step or the row packing
     * measures a cell the layout does not actually produce.
     */
    private static Element findInArray(Element[] arr, String name){
        if(arr == null || name == null) return null;
        for(Element e : arr){
            if(e != null && name.equals(e.name)) return e;
        }
        return null;
    }

    private void addBarCell(Table row, Element element){
        if(element == budgetLabel){
            row.add(element).width(barBudgetWidth - 2f * barCellPad).height(barButtonHeight)
                .padLeft(barCellPad).padRight(barCellPad);
        }else{
            row.add(element);
        }
    }

    private void installHistoryButtons(){
        if(!Vars.mobile) return;
        if(buttons.find("logicsugar-undo") == null){
            undoButton = buttons.button("@logicsugar.undo", Icon.undo, this::performUndo).get();
            undoButton.name = "logicsugar-undo";
        }else if(buttons.find("logicsugar-undo") instanceof Button button){
            undoButton = button;
        }
        if(buttons.find("logicsugar-redo") == null){
            redoButton = buttons.button("@logicsugar.redo", Icon.redo, this::performRedo).get();
            redoButton.name = "logicsugar-redo";
        }else if(buttons.find("logicsugar-redo") instanceof Button button){
            redoButton = button;
        }
        refreshHistoryButtons();
    }

    private void performUndo(){
        applyHistory(history.undo(canvasSnapshot()));
    }

    private void performRedo(){
        applyHistory(history.redo(canvasSnapshot()));
    }

    /**
     * 只读画布文本（历史/签名比较专用）。
     *
     * <p>{@code LogicDialog.canvas} 的静态类型是原版 {@link LCanvas}，所以这里做一次判定；
     * 本对话框的字段装的始终是 {@link SugarCanvas}，非本实现的回退分支只为不抛异常。</p>
     */
    private String readonlyCanvasText(){
        if(canvas == null) return "";
        // 历史快照必须是能重新解析的**程序文本**（展开态）：{@code save()} 现在就是纯文本读取，
        // 一个积木元素都不动。折叠态文本里多行表达式卡占多条语句，而 jump/begin 记的是画布语句
        // 下标，{@code canvas.load()} 回灌时会静默改掉跳转目标。
        return canvas.save();
    }

    /** 历史快照一律走纯文本读取：{@code save()} 不再 unfold/fold（不会重建积木元素），
     *  下面几条路径（尤其每帧轮询）可以放心调。 */
    private String canvasSnapshot(){
        try{
            return readonlyCanvasText();
        }catch(Throwable ignored){
            return lastHistorySnap;
        }
    }

    private void recordCanvasHistory(){
        try{
            String prevSnap = lastHistorySnap;
            String now = readonlyCanvasText();
            if(editorMode == EditorMode.BLOCK && !now.equals(prevSnap)){
                Object lk = tsDraftKey();
                Map<Integer, String> curLabels = tsLabelNames.get(lk);
                if(curLabels != null && !curLabels.isEmpty()){
                    Map<Integer, String> remapped = remapLabelNamesOnCanvasEdit(prevSnap, now, curLabels);
                    if(remapped.isEmpty()){
                        tsLabelNames.remove(lk);
                    }else{
                        tsLabelNames.put(lk, remapped);
                    }
                }
            }
            history.record(now);
            lastHistorySnap = now;
            historyIdle = 0f;
            refreshHistoryButtons();
        }catch(Throwable ignored){
        }
    }

    private void pollCanvasHistory(){
        if(history.isRestoring()) return;
        try{
            String now = readonlyCanvasText();
            if(!now.equals(lastHistorySnap)){
                lastHistorySnap = now;
                historyIdle = 0f;
            }else{
                historyIdle += 8f;
                if(historyIdle >= 24f){
                    history.record(now);
                    historyIdle = 0f;
                    refreshHistoryButtons();
                }
            }
        }catch(Throwable ignored){
        }
    }

    private void applyHistory(String sugar){
        if(sugar == null) return;
        loadCanvasPreservingLabels(sugar);
        try{
            String actual = readonlyCanvasText();
            history.applied(actual);
            lastHistorySnap = actual;
        }catch(Throwable ignored){
            history.applied(sugar);
            lastHistorySnap = sugar;
        }
        historyIdle = 0f;
        refreshHistoryButtons();
    }

    private void resetEditHistory(){
        try{
            String snap = readonlyCanvasText();
            history.reset(snap);
            lastHistorySnap = snap;
        }catch(Throwable ignored){
            history.reset("");
            lastHistorySnap = "";
        }
        historyIdle = 0f;
        refreshHistoryButtons();
    }

    private void refreshHistoryButtons(){
        if(undoButton != null) undoButton.setDisabled(!history.canUndo());
        if(redoButton != null) redoButton.setDisabled(!history.canRedo());
    }

    private void installBudgetLabel(){
        if(buttons.find("instruction-budget") != null){
            Element found = buttons.find("instruction-budget");
            if(found instanceof Label label) budgetLabel = label;
            return;
        }
        budgetLabel = new Label("");
        budgetLabel.name = "instruction-budget";
        budgetLabel.setAlignment(arc.util.Align.left);
        budgetLabel.setWrap(true);
        buttons.add(budgetLabel).name("instruction-budget").left().growX().padLeft(8f).minWidth(160f).height(40f);
        refreshInstructionBudget();
    }

    private void installEditHook(){
        Element candidate = buttons.find("edit");
        if(candidate == editButton || !(candidate instanceof Button button)) return;
        editButton = candidate;
        button.clicked(() -> Core.app.post(() -> {
            // Keep the dialog instance this click just opened. The scan may only use that exact
            // window, and the instance can be re-validated (still shown / still front) on retry.
            pendingExportDialog = SelectionClipboardUi.exportDialog();
            installCompiledCopy();
            installIdeTools();
        }));
    }

    private static int compressedLimit(){
        try{
            Field field = LogicBlock.class.getDeclaredField("maxCompressedLen");
            field.setAccessible(true);
            return field.getInt(null);
        }catch(Exception exception){
            // upstream renamed/removed the constant; fall back to the known value
            return 16_000;
        }
    }

    /**
     * Mounts the compiled-copy (and later the other menu) actions into the game's export dialog.
     *
     * <p>The scan is deliberately narrow: only the export dialog instance that our own edit
     * button opened ({@link #pendingExportDialog}) is considered, and only while it is still
     * shown and still the front dialog. Scanning the scene by the localized
     * {@code copy.clipboard} text used to latch onto <em>any</em> dialog with such a button —
     * MDT's LogDialog has one — and inject LS's menu into another mod's window.</p>
     */
    private void installCompiledCopy(){
        if(cachedCopyButton != null && (!inSceneTree(cachedCopyButton) || cachedCopyDialog == null
            || !cachedCopyDialog.isShown())){
            // the menu (and its dialog) was closed and detached; rescan from scratch.
            // A bare parent check is not enough: an old edit dialog's menu object may
            // survive hidden in the scene tree, so the stale button keeps matching it.
            clearCompiledCopyCache();
        }
        Dialog export = pendingExportDialog;
        if(export != null && (!export.isShown() || Core.scene == null
            || Core.scene.getDialog() != export)){
            // The captured instance was closed or covered by another dialog; it is no longer
            // ours to mount into.
            pendingExportDialog = null;
            export = null;
        }
        if(export == null && cachedCopyButton == null){
            // Fallback when the click-time capture missed (the export dialog may not have had
            // focus yet): only the game's own export dialog passes the title check, so this
            // still cannot mount into another mod's window such as MDT's LogDialog.
            export = SelectionClipboardUi.exportDialog();
        }
        if(export != null && cachedCopyButton == null){
            TextButton found = findCopyButton(export);
            if(found != null){
                cachedCopyButton = found;
                cachedCopyMenu = found.parent instanceof Table table ? table : null;
                cachedCopyDialog = parentDialog(found);
                pendingExportDialog = null;
            }
        }
        if(cachedCopyButton == null || cachedCopyMenu == null || cachedCopyDialog == null) return;
        if(cachedCopyMenu.find(compiledCopyName) != null) return;

        // Vanilla's "Copy to Clipboard" copies raw canvas.save(), which strips # @ls-label
        // metadata lines. Run right after vanilla's listener to write label-preserving Sugar.
        cachedCopyButton.clicked(() -> Core.app.setClipboardText(currentSugarForExport()));

        Dialog dialog = cachedCopyDialog;
        installMenuButton(cachedCopyMenu, compiledCopyName, "@logicsugar.copy.compiled", Icon.copy, () -> {
            try{
                // copy with the session's effective library, so the embedded functions survive
                Core.app.setClipboardText(SugarCompiler.compile(currentSugarForExport(), SugarCompiler.currentMode(),
                    effectiveLibrary.index, effectiveLibrary.text, SugarCompiler.currentStrategy(),
                    SugarCompiler.currentAssertEmit(), editingPrivileged));
                dialog.hide();
                Vars.ui.showInfoFade("@logicsugar.copy.compiled.done");
            }catch(IllegalArgumentException exception){
                dialog.hide();
                showCompileError(exception, false);
            }
        });
    }

    /**
     * Mounts the processor-inspection clipboard actions (variables dump and print buffer) into the
     * edit menu.
     *
     * <p>They used to be bottom-bar buttons. The bar's cells are fixed-width and the row is the
     * scarce dimension — seven of them overflow a narrow window, which is exactly why the two
     * least-used ones moved here, where a 280x60 row costs nothing. Library-file sessions have no
     * processor to inspect, so they simply do not get the entries.</p>
     */
    private void installInspectionCopy(){
        if(cachedCopyMenu == null || cachedCopyDialog == null) return;
        if(executor == null) return;
        if(cachedCopyMenu.find(VarClipboard.copyVarsButtonName) == null){
            installMenuButton(cachedCopyMenu, VarClipboard.copyVarsButtonName, "@logicsugar.copyvars",
                Icon.copy, () -> copyInspection(VarClipboard::variablesToText));
        }
        if(cachedCopyMenu.find(VarClipboard.copyBufferButtonName) == null){
            installMenuButton(cachedCopyMenu, VarClipboard.copyBufferButtonName, "@logicsugar.copybuffer",
                Icon.copy, () -> copyInspection(VarClipboard::bufferToText));
        }
        if(openedUnreadable && openedCode != null && !openedCode.isEmpty()
            && cachedCopyMenu.find(unreadableCopyName) == null){
            installMenuButton(cachedCopyMenu, unreadableCopyName, "@logicsugar.copy.unreadable",
                Icon.copy, () -> {
                    Core.app.setClipboardText(openedCode);
                    if(cachedCopyDialog != null) cachedCopyDialog.hide();
                    Vars.ui.showInfoFade("@logicsugar.copied");
                });
        }
    }

    /** Mounts IDE assist tools (Diagnostics, Rename Symbol, Outline) into the edit menu. */
    private void installIdeTools(){
        if(editorMode == EditorMode.CODE) return;
        if(cachedCopyMenu == null || cachedCopyDialog == null) return;
        Dialog dialog = cachedCopyDialog;
        if(cachedCopyMenu.find(ideDiagnosticsName) == null){
            installMenuButton(cachedCopyMenu, ideDiagnosticsName,
                Core.bundle.get("logicsugar.menu.diagnostics", "Diagnostics"),
                Icon.warning, () -> {
                    dialog.hide();
                    showDiagnosticsDialog();
                });
        }
        if(cachedCopyMenu.find(ideRenameName) == null){
            installMenuButton(cachedCopyMenu, ideRenameName,
                Core.bundle.get("logicsugar.menu.rename", "Rename Symbol"),
                Icon.edit, () -> {
                    dialog.hide();
                    showRenameDialog();
                });
        }
        if(cachedCopyMenu.find(ideOutlineName) == null){
            installMenuButton(cachedCopyMenu, ideOutlineName,
                Core.bundle.get("logicsugar.menu.outline", "Outline"),
                Icon.list, () -> {
                    dialog.hide();
                    showOutlineDialog();
                });
        }
    }

    private void showDiagnosticsDialog(){
        List<ProgramDiagnostics.Diagnostic> findings = ProgramDiagnostics.analyze(readonlyCanvasText());
        BaseDialog dialog = new BaseDialog(Core.bundle.get("logicsugar.menu.diagnostics", "Diagnostics"));
        float panelWidth = Math.min(680f, Core.graphics.getWidth() / 1.15f / Scl.scl(1f));
        if(findings.isEmpty()){
            dialog.cont.add(Core.bundle.get("logicsugar.diagnostics.empty", "No issues found."))
                .color(Color.lightGray).pad(16f);
        }else{
            dialog.cont.pane(list -> {
                list.top().left();
                for(ProgramDiagnostics.Diagnostic diag : findings){
                    Color sevColor = switch(diag.severity()){
                        case ERROR -> Pal.remove;
                        case WARNING -> Pal.accent;
                        case INFO -> Color.lightGray;
                    };
                    String text = "[" + diag.severity().name() + "] #" + diag.statementIndex()
                        + " (" + diag.code() + "): " + diag.message();
                    TextButton row = list.button(text, Styles.flatt, () -> {
                        dialog.hide();
                        scrollToStatement(diag.statementIndex());
                    }).width(panelWidth - 24f).minHeight(48f).left().padBottom(4f).get();
                    row.getLabel().setAlignment(Align.left);
                    row.getLabel().setWrap(true);
                    row.getLabel().setColor(sevColor);
                    row.getLabelCell().growX().padLeft(8f).padRight(8f);
                    list.row();
                }
            }).width(panelWidth).maxHeight(Core.graphics.getHeight() * 0.7f / Scl.scl(1f));
        }
        dialog.addCloseButton();
        dialog.show();
    }

    private void showRenameDialog(){
        BaseDialog dialog = new BaseDialog(Core.bundle.get("logicsugar.menu.rename", "Rename Symbol"));
        float fieldWidth = Math.min(360f, Core.graphics.getWidth() / 1.5f / Scl.scl(1f));
        TextField[] fromHolder = new TextField[1];
        TextField[] toHolder = new TextField[1];
        Label[] statusHolder = new Label[1];

        dialog.cont.table(form -> {
            form.left();
            form.add(Core.bundle.get("logicsugar.rename.from", "From:")).padRight(8f).left();
            fromHolder[0] = form.field("", text -> {}).width(fieldWidth).get();
            form.row();
            form.add(Core.bundle.get("logicsugar.rename.to", "To:")).padRight(8f).padTop(8f).left();
            toHolder[0] = form.field("", text -> {}).width(fieldWidth).padTop(8f).get();
            form.row();
            statusHolder[0] = form.add("").colspan(2).color(Pal.remove).padTop(8f).width(fieldWidth + 80f).wrap().get();
        }).pad(12f);

        dialog.buttons.defaults().size(180f, 54f).pad(4f);
        dialog.buttons.button("@cancel", Icon.cancel, dialog::hide);
        dialog.buttons.button(Core.bundle.get("logicsugar.rename.apply", "Rename"), Icon.edit, () -> {
            String from = fromHolder[0].getText().trim();
            String to = toHolder[0].getText().trim();
            String current = readonlyCanvasText();
            SymbolRefactor.RenameResult res = SymbolRefactor.renameSymbol(current, from, to);
            if(res.error() != null){
                statusHolder[0].setText(res.error());
                return;
            }
            if(res.replacements() == 0){
                dialog.hide();
                Vars.ui.showInfoFade(Core.bundle.get("logicsugar.rename.none",
                    "No matching symbol occurrences found."));
                return;
            }
            history.record(current);
            loadCanvasPreservingLabels(res.updatedSource());
            recordCanvasHistory();
            dialog.hide();
            String msg = Core.bundle.has("logicsugar.rename.done")
                ? Core.bundle.format("logicsugar.rename.done", res.replacements())
                : "Renamed " + res.replacements() + " occurrence(s).";
            Vars.ui.showInfoFade(msg);
        });
        dialog.show();
    }

    private void showOutlineDialog(){
        List<ProgramOutline.OutlineEntry> entries = ProgramOutline.extract(readonlyCanvasText());
        BaseDialog dialog = new BaseDialog(Core.bundle.get("logicsugar.menu.outline", "Outline"));
        float panelWidth = Math.min(620f, Core.graphics.getWidth() / 1.15f / Scl.scl(1f));
        if(entries.isEmpty()){
            dialog.cont.add(Core.bundle.get("logicsugar.outline.empty", "No outline entries found."))
                .color(Color.lightGray).pad(16f);
        }else{
            dialog.cont.pane(list -> {
                list.top().left();
                for(ProgramOutline.OutlineEntry entry : entries){
                    Color kindColor = switch(entry.kind()){
                        case FUNC -> Pal.accent;
                        case DATA -> Pal.logicOperations;
                        case SECTION -> Color.lightGray;
                    };
                    String detail = entry.detail() == null || entry.detail().isEmpty() ? "" : "  " + entry.detail();
                    String text = "[" + entry.kind().name() + "] #" + entry.statementIndex()
                        + "  " + entry.label() + detail;
                    TextButton row = list.button(text, Styles.flatt, () -> {
                        dialog.hide();
                        scrollToStatement(entry.statementIndex());
                    }).width(panelWidth - 24f).minHeight(44f).left().padBottom(4f).get();
                    row.getLabel().setAlignment(Align.left);
                    row.getLabel().setWrap(true);
                    row.getLabel().setColor(kindColor);
                    row.getLabelCell().growX().padLeft(8f).padRight(8f);
                    list.row();
                }
            }).width(panelWidth).maxHeight(Core.graphics.getHeight() * 0.7f / Scl.scl(1f));
        }
        dialog.addCloseButton();
        dialog.show();
    }

    /** Scrolls the canvas viewport to bring the target unfolded statement index into view. */
    private void scrollToStatement(int unfoldedStatementIndex){
        if(canvas == null || canvas.statements == null || canvas.pane == null) return;
        Seq<Element> children = canvas.statements.getChildren();
        if(children.isEmpty()) return;
        int childIdx = 0;
        int unfoldedCursor = 0;
        for(int i = 0; i < children.size; i++){
            int span = 1;
            Element el = children.get(i);
            if(el instanceof LCanvas.StatementElem se && se.st instanceof ExprStatement exprSt){
                try{
                    List<ExprCompiler.Line> compiled = ExprCompiler.compile(exprSt.dest, exprSt.expr, ExprStatement.functionChecker());
                    if(compiled != null && compiled.size() > 1 && !ExprHook.keepsCard(compiled)) span = compiled.size();
                }catch(Exception ignored){}
            }
            if(unfoldedStatementIndex < unfoldedCursor + span){
                childIdx = i;
                break;
            }
            unfoldedCursor += span;
            childIdx = i;
        }
        canvas.statements.validate();
        canvas.pane.validate();
        int clamped = Math.max(0, Math.min(childIdx, children.size - 1));
        Element target = children.get(clamped);
        canvas.pane.scrollTo(target.getX(Align.left), target.getY(Align.bottom), target.getWidth(), target.getHeight(), false, true);
        canvas.pane.updateVisualScroll();
    }

    /** Reads the live processor at click time (the session may have been re-shown in between),
     *  copies the dump, then closes the menu like the compiled-copy action above it.
     *
     *  <p>Uses {@link Func} rather than {@code java.util.function.Function}: the latter is API 24
     *  and is not backported by D8 here (no core-library desugaring), so it would throw
     *  {@code NoSuchMethodError}/{@code NoClassDefFoundError} on API 21-23 devices.</p> */
    private void copyInspection(Func<LExecutor, String> dump){
        LExecutor current = executor;
        if(current == null) return;
        Core.app.setClipboardText(dump.get(current));
        if(cachedCopyDialog != null) cachedCopyDialog.hide();
        Vars.ui.showInfoFade("@logicsugar.copied");
    }

    /** Adds a menu action for switching between an inferred Sugar view and the stored mlog. */
    private void installOriginalView(){
        if(editorMode == EditorMode.CODE) return;
        if(originalCode == null || recoveredSugar == null) return;
        if(originalViewButton != null && !inSceneTree(originalViewButton)) clearOriginalViewCache();
        if(originalViewButton == null){
            TextButton candidate = findTextButton(Core.scene.root, originalViewName);
            if(candidate != null){
                originalViewButton = candidate;
                originalViewMenu = candidate.parent instanceof Table table ? table : null;
                originalViewDialog = parentDialog(candidate);
            }
        }
        if(originalViewButton != null) return;
        // anchor next to the compiled-copy action, which runs first in the periodic scan
        if(cachedCopyButton == null || cachedCopyMenu == null || cachedCopyDialog == null) return;
        originalViewButton = installMenuButton(cachedCopyMenu, originalViewName,
            "@logicsugar.view.original", Icon.edit, this::toggleOriginalView);
        originalViewMenu = cachedCopyMenu;
        originalViewDialog = cachedCopyDialog;
    }

    /** Mounts one named action into a copy-dialog menu and returns its button. Shared by the
     *  compiled-copy and view-toggle features so their layout stays in lockstep. */
    private static TextButton installMenuButton(Table menu, String name, String labelKey,
                                                Drawable icon, Runnable handler){
        menu.row();
        TextButton result = menu.button(labelKey, icon, Styles.flatt, handler)
            .size(280f, 60f).left().marginLeft(12f).get();
        result.name = name;
        menu.invalidateHierarchy();
        return result;
    }

    private void clearCompiledCopyCache(){
        cachedCopyButton = null;
        cachedCopyMenu = null;
        cachedCopyDialog = null;
    }

    private void clearOriginalViewCache(){
        originalViewButton = null;
        originalViewMenu = null;
        originalViewDialog = null;
    }

    private TextButton findTextButton(Element element, String name){
        if(element instanceof TextButton button && name.equals(button.name)) return button;
        if(element instanceof Group group){
            for(Element child : group.getChildren()){
                TextButton found = findTextButton(child, name);
                if(found != null) return found;
            }
        }
        return null;
    }

    private void toggleOriginalView(){
        if(originalCode == null || recoveredSugar == null) return;
        String target = showingOriginal ? recoveredSugar : originalCode;
        String snapshot = showingOriginal ? originalCode : recoveredSugar;
        String current = safeCanvasSave();
        if(current == null || !current.equals(snapshot)){
            // the current view was edited: loading the other snapshot would drop those
            // edits silently, so switching requires explicit confirmation. A failed
            // save() (uncompilable expression) counts as edited too: an untouched,
            // verified canvas always serializes successfully.
            Vars.ui.showConfirm(
                Core.bundle.get("logicsugar.view.confirm", "Unsaved Changes"),
                Core.bundle.get("logicsugar.view.confirm.text",
                    "The current view has unsaved edits. Switching views discards them.\nContinue?"),
                () -> applyViewSwitch(target));
            return;
        }
        applyViewSwitch(target);
    }

    /** Canvas serialization for change detection. {@code save()} throws on uncompilable
     *  expressions; the caller then treats the view as edited, since an untouched,
     *  verified canvas always serializes successfully. */
    private String safeCanvasSave(){
        try{
            return canvas.save();
        }catch(Throwable exception){
            return null;
        }
    }

    private void applyViewSwitch(String target){
        try{
            loadCanvasPreservingLabels(target);
            editable = target;
            showingOriginal = !showingOriginal;
            updateOriginalViewButton();
            if(originalViewDialog != null) originalViewDialog.hide();
        }catch(Throwable exception){
            showCompileError(new IllegalArgumentException("Cannot switch logic view: " + exception.getMessage()), false);
        }
    }

    private void updateOriginalViewButton(){
        if(originalViewButton == null) return;
        originalViewButton.setText(showingOriginal ? "@logicsugar.view.sugar" : "@logicsugar.view.original");
    }

    private Dialog parentDialog(Element element){
        return SelectionClipboardUi.parentDialog(element);
    }

    /** True when the element is still attached under the scene root (a closed dialog's
     *  children are detached from the tree, so a cached button there is stale). */
    private static boolean inSceneTree(Element element){
        return SelectionClipboardUi.inSceneTree(element);
    }

    private TextButton findCopyButton(Dialog dialog){
        return SelectionClipboardUi.findCopyButton(dialog);
    }

    @Override
    public void showAddDialog(int position){
        BaseDialog dialog = new BaseDialog("@add");
        boolean priv;
        try{
            priv = (boolean)privilegedField.get(this);
        }catch(ReflectiveOperationException exception){
            throw new RuntimeException(exception);
        }
        boolean wideScreen = !Vars.mobile && Core.graphics.getWidth() >= Scl.scl(860f);
        boolean[] guideMode = {false};
        Table[] sideSlotRef = {null};
        arc.scene.ui.layout.Cell<Table>[] sideCellRef = new arc.scene.ui.layout.Cell[]{null};
        Runnable closeSide = () -> {
            if(sideSlotRef[0] != null){
                sideSlotRef[0].clear();
                sideSlotRef[0].visible = false;
            }
            if(sideCellRef[0] != null){
                sideCellRef[0].width(0f).padLeft(0f);
            }
            dialog.cont.invalidateHierarchy();
        };

        Runnable[] rebuild = {() -> {}};
        dialog.cont.table(root -> {
            root.table(table -> {
                String[] searchText = {""};
                Prov[] matched = {null};

                table.background(Tex.button);

                table.table(s -> {
                    s.image(Icon.zoom).padRight(8);
                    var search = s.field(null, text -> {
                        searchText[0] = text;
                        rebuild[0].run();
                    }).growX().get();
                    search.setMessageText("@players.search");

                    // Quick-reference mode toggle: works on both mobile and desktop without guessing long-press.
                    s.button(Icon.infoSmall, Styles.clearNoneTogglei, () -> {
                        guideMode[0] = !guideMode[0];
                        if(!guideMode[0]) closeSide.run();
                    }).checked(b -> guideMode[0]).size(38f).padLeft(4f)
                        .self(c -> SugarTooltip.hint(c, "logicsugar.tutorial.mode.tip"));

                    // Full quick-reference catalog index button.
                    s.button(Icon.bookSmall, Styles.flati, QuickRefDrawer::showIndexDialog)
                        .size(38f).padLeft(2f)
                        .self(c -> SugarTooltip.hint(c, "logicsugar.tutorial.openIndex"));

                    if(!Vars.mobile){
                        Core.app.post(search::requestKeyboard);

                        search.keyDown(KeyCode.enter, () -> {
                            if(!searchText[0].isEmpty() && matched[0] != null){
                                canvas.addAt(position == -1 ? canvas.statements.getChildren().size : position, (LStatement)matched[0].get());
                                dialog.hide();
                            }
                        });
                    }
                }).growX().padBottom(4).row();

                table.pane(t -> {
                    rebuild[0] = () -> {
                        t.clear();

                        var text = searchText[0].toLowerCase(Locale.ROOT);
                        matched[0] = null;

                        java.util.Map<String, Object[]> allByKey = new java.util.LinkedHashMap<>();
                        java.util.Map<LCategory, java.util.List<String>> defaultByCat = new java.util.LinkedHashMap<>();

                        for(Prov<LStatement> prov : LogicIO.allStatements){
                            LStatement example = prov.get();
                            if(example instanceof LStatements.InvalidStatement || example.hidden()
                                || (example.privileged() && !priv) || (example.nonPrivileged() && priv)
                                || (!priv && !Vars.state.rules.logicUnitControl && example.category() == LCategory.unit)) continue;

                            String key = logicsugar.assist.PaletteCustomization.statementKey(example);
                            if(!allByKey.containsKey(key)){
                                allByKey.put(key, new Object[]{prov, example, statementDisplayName(example)});
                            }
                            LCategory category = example.category();
                            if(category == null) continue;
                            java.util.List<String> keys = defaultByCat.get(category);
                            if(keys == null){
                                keys = new java.util.ArrayList<>();
                                defaultByCat.put(category, keys);
                            }
                            if(!keys.contains(key)) keys.add(key);
                        }

                        for(java.util.Map.Entry<LCategory, java.util.List<String>> catEntry : defaultByCat.entrySet()){
                            LCategory category = catEntry.getKey();
                            java.util.List<Object[]> resolved = logicsugar.assist.PaletteCustomization.resolve(
                                category.name, catEntry.getValue(), allByKey);

                            for(Object[] entry : resolved){
                                @SuppressWarnings("unchecked")
                                Prov<LStatement> prov = (Prov<LStatement>)entry[0];
                                LStatement example = (LStatement)entry[1];
                                String displayName = (String)entry[2];
                                // Cards that cover several features (data-operation cards) contribute their
                                // own keywords, so searching a specific operation still finds the family card.
                                String searchTerms = example instanceof SugarStatements.SugarStatement sugar
                                    ? sugar.searchTerms() : null;
                                if(!text.isEmpty() && !displayName.toLowerCase(Locale.ROOT).contains(text)
                                    && !example.name().toLowerCase(Locale.ROOT).contains(text)
                                    && !example.typeName().toLowerCase(Locale.ROOT).contains(text)
                                    && (searchTerms == null || !searchTerms.toLowerCase(Locale.ROOT).contains(text))) continue;

                                if(matched[0] == null){
                                    matched[0] = prov;
                                }

                                Table cat = t.find(category.name);
                                if(cat == null){
                                    t.table(s -> {
                                        if(category.icon != null){
                                            s.image(category.icon, Pal.darkishGray).left().size(15f).padRight(10f);
                                        }
                                        s.add(category.localized()).color(Pal.darkishGray).left()
                                            .self(c -> SugarTooltip.attach(c, category.description()));
                                        s.image(Tex.whiteui, Pal.darkishGray).left().height(5f).growX().padLeft(10f);
                                    }).growX().pad(5f).padTop(10f);

                                    t.row();

                                    cat = t.table(c -> {
                                        c.top().left();
                                    }).name(category.name).top().left().growX().fillY().get();
                                    t.row();
                                }

                                TextButtonStyle style = new TextButtonStyle(Styles.flatt);
                                style.fontColor = category.color;
                                style.font = Fonts.outline;

                                TutorialCatalog.GuideEntry guide = TutorialCatalog.resolve(example);
                                Runnable insertAction = () -> {
                                    canvas.addAt(position == -1 ? canvas.statements.getChildren().size : position, prov.get());
                                    dialog.hide();
                                };
                                Runnable openGuide = guide == null ? null : () -> {
                                    if(wideScreen && sideSlotRef[0] != null){
                                        float panelW = Math.min(360f, Math.max(280f, Core.graphics.getWidth() * 0.30f / Scl.scl(1f)));
                                        sideSlotRef[0].clear();
                                        sideSlotRef[0].add(QuickRefDrawer.buildEmbeddedPanel(guide, insertAction, closeSide, panelW)).grow();
                                        sideSlotRef[0].visible = true;
                                        if(sideCellRef[0] != null){
                                            sideCellRef[0].width(panelW).padLeft(8f);
                                        }
                                        dialog.cont.invalidateHierarchy();
                                    }else{
                                        QuickRefDrawer.showDialog(guide, insertAction);
                                    }
                                };

                                cat.button(displayName, style, () -> {
                                    if(guideMode[0] && openGuide != null){
                                        openGuide.run();
                                    }else{
                                        insertAction.run();
                                    }
                                }).size(130f, 50f).self(c -> {
                                    configurePaletteButton(c.get());
                                    // LogicSugar statements use dedicated hint keys; vanilla ones keep the game's own lookup
                                    String hintKey = paletteHintKey(example);
                                    if(hintKey != null && guide != null && !Vars.mobile){
                                        String base = Core.bundle.get(hintKey);
                                        String suffix = Core.bundle.get("logicsugar.tutorial.rightClickHint", "[lightgray]Right-click for quick guide[]");
                                        SugarTooltip.attach(c, base + "\n" + suffix);
                                    }else{
                                        SugarTooltip.hint(c, hintKey);
                                    }
                                    if(openGuide != null && !Vars.mobile){
                                        c.get().addListener(new InputListener(){
                                            @Override
                                            public boolean touchDown(InputEvent event, float x, float y, int pointer, KeyCode button){
                                                if(button == KeyCode.mouseRight){
                                                    openGuide.run();
                                                    return true;
                                                }
                                                return false;
                                            }
                                        });
                                    }
                                }).top().left();

                                if(cat.getChildren().size % 3 == 0) cat.row();
                            }
                        }
                    };

                    rebuild[0].run();
                }).grow();
            }).fill().growY();

            if(wideScreen){
                sideSlotRef[0] = new Table();
                sideSlotRef[0].visible = false;
                sideCellRef[0] = root.add(sideSlotRef[0]).width(0f).growY().top();
            }
        }).fill().maxHeight(Core.graphics.getHeight() / Math.max(0.5f, Scl.scl(1f)) * 0.8f);
        dialog.addCloseButton();
        float customBtnW = Vars.mobile ? 160f : 210f;
        dialog.buttons.button(logicsugar.assist.L10n.text("logicsugar.palette.customize", "Customize"), Icon.edit, () -> {
            logicsugar.assist.PaletteCustomizationDialog.show(priv, () -> rebuild[0].run());
        }).size(customBtnW, 64f);
        dialog.show();
    }

    /**
     * Arc's {@link TextButton} enables word wrapping by default.  In the v160 fallback-font
     * layout a CJK title that lands exactly on the 130px palette-button boundary can leave the
     * glyph and advance arrays out of sync and crash in {@code GlyphLayout.setText}; the six
     * character Chinese title for {@code blockend} reproduced {@code 6 >= 6}.  Palette entries
     * are single-line names, so truncate unusually long translations instead of wrapping them.
     */
    /**
     * Only warn about external modification when the stored program actually carries a Logic Sugar
     * persistence carrier whose source no longer matches the stored compiled code. Pure vanilla
     * programs (with no Logic Sugar exclusive instructions) never emit a carrier and must open
     * quietly without a false mismatch warning.
     */
    static boolean shouldShowExternalEditNotice(SugarDecompiler.OpeningMode mode, String code){
        return mode == SugarDecompiler.OpeningMode.raw
            && !SugarDecompiler.isBlankCode(code)
            && SugarCompiler.isSugarProgram(code);
    }

    static void configurePaletteButton(TextButton button){
        if(button == null) return;
        button.getLabel().setWrap(false);
        button.getLabel().setEllipsis(true);
        button.getLabelCell().minWidth(0f);
    }

    /**
     * Uses v160's canonical statement localization while preserving Sugar's own bundle keys.
     * {@code localizedName()} exists on MindustryX (and on some later v160 cores) but not on
     * vanilla v159, and Neon compiles this file against a vanilla classpath, so the optional
     * accessor is resolved reflectively and degrades to {@link LStatement#name()}.
     */
    public static String statementDisplayName(LStatement statement){
        if(statement instanceof SugarStatements.SugarStatement) return statement.name();
        if(!Core.settings.getBool("logiclocalization", true)) return statement.name();
        Object localized = optionalStatementString(statement, "localizedName");
        return localized instanceof String ? (String)localized : statement.name();
    }

    /**
     * Palette button hint key for {@code example}, or null when it has no description entry.
     *
     * <p>Two namespaces meet in the plus menu, and mis-resolving either one is silent: the button
     * simply shows no hint. LogicSugar's cards describe themselves under
     * {@code logicsugar.lst.<typeName>}; a vanilla statement's description is the game's
     * {@code lst.*} entry, which vanilla builds as {@code "lst." + statementKey()} on cores that
     * expose v160's accessor and as {@code "lst." + name()} on older ones.</p>
     *
     * <p>The reflective fallback used to return the bare {@code statementKey()} — without the
     * {@code "lst."} prefix — so every vanilla statement asked the bundle for {@code sensor}
     * instead of {@code lst.sensor} and the palette showed no hint at all (issue #24, 2026-10).
     * Falling back to {@code name()} when the accessor is absent is what keeps pre-v160 cores,
     * where the palette used to throw {@code NoSuchMethodError}, working instead.</p>
     *
     * <p>A LogicSugar card never falls back into the game's namespace: a card without its own
     * translation must show no hint rather than the description of an unrelated vanilla statement
     * that happens to share its name — the {@code Set} declaration card is vanilla's
     * {@code lst.set}.</p>
     */
    static String paletteHintKey(LStatement example){
        boolean modOwned = example instanceof SugarStatements.SugarStatement
            || example instanceof ExprStatement;
        Object statementKey = modOwned ? null : optionalStatementString(example, "statementKey");
        return paletteHintKey(example.typeName(),
            statementKey instanceof String ? (String)statementKey : null, example.name(), modOwned);
    }

    /**
     * The rule behind {@link #paletteHintKey(LStatement)}, split out so the version matrix is
     * testable on a core that always exposes {@code statementKey()}: {@code sugarKey} comes from
     * {@code typeName()}, {@code statementKey} is the v160 accessor's value (null on older cores)
     * and {@code name} is {@link LStatement#name()} — what vanilla used before that accessor
     * existed. Returns the key the bundle really has ({@link SugarTooltip#resolveHint} normalizes
     * it), or null when nothing matches.
     */
    static String paletteHintKey(String typeName, String statementKey, String name, boolean modOwned){
        if(modOwned) return SugarTooltip.resolveHint("logicsugar.lst." + typeName.toLowerCase(Locale.ROOT));
        return SugarTooltip.resolveHint("lst." + (statementKey != null ? statementKey : name));
    }

    private static Object optionalStatementString(LStatement statement, String method){
        try{
            return statement.getClass().getMethod(method).invoke(statement);
        }catch(ReflectiveOperationException | RuntimeException ignored){
            return null;
        }
    }

    @Override
    public void show(String code, LExecutor executor, boolean privileged, Cons<String> modified){
        if(code == null) code = "";
        TutorialHints.resetSessionGuards();
        this.executor = executor;
        // Function-library sessions (executor == null) parse with the raised library limit,
        // including the vanilla LCanvas.load inside super.show below.
        if(canvas instanceof SugarCanvas sugarCanvas){
            sugarCanvas.librarySession = executor == null;
            sugarCanvas.activeExecutor = executor;
        }
        this.editingPrivileged = privileged;
        discardButton.visible = executor == null;
        this.openedCode = code == null ? "" : code;
        boolean managedWorker = executor != null && SugarMultiThread.isManagedWorkerCode(code);
        this.openedUnreadable = false;
        this.originalCode = null;
        this.recoveredSugar = null;
        this.showingOriginal = false;
        this.lastBudget = null;
        this.lastBudgetSugar = null;
        this.lastBudgetMode = null;
        this.lastBudgetLibText = null;
        this.budgetToastShown = false;
        this.budgetTimer = 24f;
        this.overBudgetConfirmOpen = false;
        this.closingWithoutSave = false;
        clearOriginalViewCache();
        // drafts are keyed by Building; drop entries whose processor is gone so the map
        // cannot grow without bound over a session
        for(java.util.Iterator<Object> it = drafts.keySet().iterator(); it.hasNext(); ){ Object key = it.next(); if(key instanceof Building build && !build.isValid()) it.remove(); }
        Object key = draftKey(executor);
        boolean fromDraft = key != null && drafts.containsKey(key);
        SugarDecompiler.OpeningMode announceMode = SugarDecompiler.OpeningMode.stored;
        if(fromDraft){
            // a failed compile kept the user's work; trust it over any stored code
            editable = drafts.get(key);
            java.util.Map<Integer, String> restoredLabels = logicsugar.assist.ts.SugarToTs.extractLabelNamesFromImport(editable);
            if(!restoredLabels.isEmpty()){
                tsLabelNames.put(tsDraftKey(), restoredLabels);
            }else{
                tsLabelNames.remove(tsDraftKey());
            }
        }else{
            // What to open with is decided in SugarDecompiler.openingSource (headless-testable):
            // trusted stored sugar as-is, a verified inference from vanilla mlog, or the code.
            SugarDecompiler.Opening opening = SugarDecompiler.openingSource(code, privileged, executor == null);
            editable = opening.source;
            java.util.Map<Integer, String> restoredLabels = logicsugar.assist.ts.SugarToTs.extractLabelNamesFromImport(opening.source);
            if(!restoredLabels.isEmpty()){
                tsLabelNames.put(tsDraftKey(), restoredLabels);
            }else{
                tsLabelNames.remove(tsDraftKey());
            }
            announceMode = opening.mode;
            if(opening.mode == SugarDecompiler.OpeningMode.inferred){
                originalCode = code;
                recoveredSugar = opening.source;
            }
        }
        effectiveLibrary = SugarCompiler.effectiveLibrary(code, SugarFunctions.library(), FunctionLibrary.loadText());
        libraryHashAtOpen = FunctionLibrary.hash();

        // Never open the editor with code it cannot parse: LogicDialog's load fallback
        // (canvas.load("")) would present an empty canvas, and the stale-close guard treats
        // an untouched empty canvas as "edited", so closing would submit an empty program and
        // silently wipe the processor. The decision is shared with the headless tests
        // (SugarDecompiler.openableSource): parse what we intended to open, and fall back to the
        // stored program when only that is readable, so an unreadable draft cannot lock the editor.
        SugarDecompiler.OpenDecision decision = SugarDecompiler.openableSource(editable, code, privileged, executor == null);
        if(decision.source == null){
            hide();
            showCompileError(new IllegalArgumentException("Cannot open the logic editor: " + decision.failure), false);
            return;
        }
        clearNoticeBanner();
        if(decision.unreadable){
            final String reason = decision.failure;
            if(fromDraft) drafts.remove(key);
            editable = decision.source;
            openedUnreadable = true;
            originalCode = null;
            recoveredSugar = null;
            showingOriginal = false;
            clearOriginalViewCache();
            announceMode = null;
            Log.warn("[LogicSugar] processor code could not be parsed, opening an empty editor: @", reason);
            showNoticeBanner(Core.bundle.format("logicsugar.open.unreadable", reason));
        }else if(decision.fallback){
            final String reason = decision.failure;
            if(fromDraft) drafts.remove(key);
            editable = decision.source;
            originalCode = null;
            recoveredSugar = null;
            showingOriginal = false;
            clearOriginalViewCache();
            announceMode = null;
            Log.warn("[LogicSugar] the sugar source could not be parsed, opening the stored program: @", reason);
            showNoticeBanner(Core.bundle.format(fromDraft
                ? "logicsugar.open.draftDropped" : "logicsugar.open.fallback", reason));
        }else if(managedWorker){
            String info = SugarMultiThread.managedWorkerInfo(code);
            showNoticeBanner(Core.bundle.format("logicsugar.worker.managedNotice", info == null ? "" : info));
        }else if(announceMode == SugarDecompiler.OpeningMode.inferred){
            showNoticeBanner(Core.bundle.get("logicsugar.recovered"));
        }else if(shouldShowExternalEditNotice(announceMode, code)){
            showNoticeBanner(Core.bundle.get("logicsugar.external.edit"));
        }

        Cons<String> submit = sugar -> submit(sugar, executor, modified, key, false);
        super.show(editable, executor, privileged, submit);
        this.openedFromDraft = fromDraft;
        this.openedCanvasSnap = withPersistedLabels(canvas.save());

        // LogicDialog normally suppresses equal results. Sugar must always win the
        // close race against remote processor edits, so replace that consumer.
        pendingCodeSubmitSugar = null;
        setConsumer(sugar -> {
            String effective = pendingCodeSubmitSugar != null ? pendingCodeSubmitSugar : sugar;
            pendingCodeSubmitSugar = null;
            submit(effective, executor, modified, key, true);
        });
        resetEditHistory();
        for(java.util.Iterator<Object> it = tsDrafts.keySet().iterator(); it.hasNext(); ){ Object k = it.next(); if(k instanceof Building build && !build.isValid()) it.remove(); }
        initializeEditorModeOnShow(key, code);
    }

    private void submit(String sugar, LExecutor executor, Cons<String> modified, Object key, boolean closing){
        boolean restart = consumeForceRestart();
        if(closing && closingWithoutSave){
            // Over-budget escape (see dismissOverBudget…/discardOverBudgetChanges): the processor
            // keeps its stored program; never write sugar for this close.
            closingWithoutSave = false;
            if(key != null) drafts.remove(key);
            return;
        }
        String effectiveSugar = withPersistedLabels(sugar);
        // Stale-close protection: an untouched canvas must not clobber a save that happened
        // while the dialog was open; an edited canvas (or explicit @logic.restart) always submits.
        if(!restart && executor != null && !SugarCompiler.shouldSubmit(effectiveSugar, editable, openedCode, currentCode(executor), openedUnreadable)){
            return;
        }
        boolean libraryChanged = false;
        if(executor != null){
            // the library file may have been edited while the processor editor stayed open;
            // refresh the session snapshot so calls resolve against the current library
            int hash = FunctionLibrary.hash();
            if(hash != libraryHashAtOpen){
                libraryChanged = true;
                libraryHashAtOpen = hash;
                effectiveLibrary = SugarCompiler.effectiveLibrary(openedCode, SugarFunctions.library(), FunctionLibrary.loadText());
            }
        }
        if(shouldSkipUntouchedSubmit(executor != null, openedFromDraft, libraryChanged, restart,
            effectiveSugar, editable, openedCanvasSnap)){
            return;
        }
        try{
            SugarMultiThread.CompileBundle bundle = SugarCompiler.compileBundle(effectiveSugar, SugarCompiler.currentMode(), effectiveLibrary.index,
                effectiveLibrary.text, SugarCompiler.currentStrategy(), SugarCompiler.currentAssertEmit(), editingPrivileged,
                executor == null);
            String compiled = bundle.masterCode;
            if(executor != null && executor.build != null && !executor.build.isValid()){
                drafts.remove(key);
                return;
            }
            if(executor != null && executor.build != null){
                compiled = enforceStorageLimit(compiled, executor);
            }
            drafts.remove(key);
            clearTsDraft();
            final String finalCompiled = compiled;
            if(!restart && executor != null && !bundle.hasWorkers() && finalCompiled.equals(currentCode(executor))){
                return;
            }
            if(executor != null && executor.build != null && bundle.hasWorkers()){
                java.util.List<String> deployWarnings = SugarMultiThread.deployWorkers(executor.build, bundle, () -> modified.get(finalCompiled));
                if(!deployWarnings.isEmpty()){
                    StringBuilder sbW = new StringBuilder(); for(int wi = 0; wi < deployWarnings.size(); wi++){ if(wi > 0) sbW.append("\n"); sbW.append(deployWarnings.get(wi)); } String msg = sbW.toString();
                    Core.app.post(() -> Vars.ui.showInfoFade(msg));
                }else{
                    int count = bundle.workerCodes.size();
                    Core.app.post(() -> Vars.ui.showInfoFade(
                        Core.bundle.format("logicsugar.worker.deployed", count)));
                }
            }else{
                modified.get(finalCompiled);
            }
        }catch(IllegalArgumentException exception){
            if(closing && key != null) drafts.put(key, effectiveSugar);
            if(closing && executor == null && passThroughSugarOnError){
                // Function library session: hand the raw sugar back so the caller can keep
                // the user's work and reopen the editor instead of dropping it.
                modified.get(sugar);
                return;
            }
            Core.app.post(() -> showCompileError(exception, closing));
        }
    }

    /** The stored code as of right now (the build may have been reconfigured while open). */
    private String currentCode(LExecutor executor){
        return executor.build != null ? executor.build.code : openedCode;
    }

    @Override
    public void hide(){
        if(tsCodeView != null) tsCodeView.cleanupPopup();
        if(canvas instanceof SugarCanvas sc) sc.cleanupOverlays();
        if(closingWithoutSave){
            clearCompiledCopyCache();
            clearOriginalViewCache();
            pendingExportDialog = null;
            if(mobileCodeDialog != null && mobileCodeDialog.isShown()){ mobileCodeDialog.clearActions(); mobileCodeDialog.hide(null); }
            super.hide();
            return;
        }
        if(editorMode == EditorMode.CODE){
            if(tsCodeView != null && tsCodeView.isDirty()){
                TsDiagnosticsEngine.DeepResult res = tsCodeView.compileNow();
                boolean allowLibraryPass = executor == null && passThroughSugarOnError && res.sugarCode != null;
                if(res.canSave() || allowLibraryPass){
                    pendingCodeSubmitSugar = res.sugarCode;
                    clearTsDraft();
                }else{
                    tsCodeView.jumpToFirstError(res.allDiagnostics);
                    Core.app.post(() -> showCodeCloseErrorPrompt(res));
                    return;
                }
            }else{
                pendingCodeSubmitSugar = null;
            }
            clearCompiledCopyCache();
            clearOriginalViewCache();
            pendingExportDialog = null;
            super.hide();
            return;
        }
        // 关闭保存路径（hidden -> canvas.save()）没有 try/catch：ExprStatement.write() 对
        // 从未成功编译的表达式抛 IllegalArgumentException 会冒泡成引擎级报错。这里在
        // hide 之前预检，命中则提示并阻止关闭——画布原样保留（标红可见），不破坏任何状态。
        // 仅处理器会话执行预检：函数库会话（executor == null）有自己的错误处理与
        // "放弃修改"路径（discardLibraryChanges），不应被拦截。
        if(executor != null && !passThroughSugarOnError && hasUncompilableExpression()){
            Core.app.post(() -> showCompileError(
                new IllegalArgumentException(uncompilableExpressionMessage()), true));
            return;
        }
        if(executor != null && !passThroughSugarOnError && overProcessorBudget()){
            // Refusal stays the normal outcome; the confirm is the only supported escape, and it
            // never offers a way to save more than the pinned budget (see discardOverBudgetChanges).
            Core.app.post(this::showOverBudgetClosePrompt);
            return;
        }
        clearCompiledCopyCache();
        clearOriginalViewCache();
        pendingExportDialog = null;
        super.hide();
    }

    /** 画布上是否存在从未成功编译的表达式（ExprStatement.write 会因此抛错）。 */
    private boolean hasUncompilableExpression(){
        return uncompilableExpressionMessage() != null;
    }

    /**
     * The only supported escape from an over-budget program: <b>discard changes and close</b>.
     *
     * <p>The pinned 1000-instruction product limit means a program authored elsewhere at, say,
     * 1200 instructions cannot be saved here — without this prompt the editor could never be
     * closed again. There is deliberately no "save anyway": the processor keeps the program it
     * had when the session opened, and this session's edits are dropped.</p>
     *
     * <p>Reachable only from the over-budget branch of {@link #hide()}; the ordinary refusal
     * (including every close that fits the budget) is unchanged.</p>
     */
    private void showOverBudgetClosePrompt(){
        if(overBudgetConfirmOpen || !isShown()) return;
        overBudgetConfirmOpen = true;
        String message = Core.bundle.format("logicsugar.budget.escape.text",
            budgetCloseError().getMessage(), InstructionBudget.vanillaLimit());
        BaseDialog dialog = new BaseDialog(Core.bundle.get("logicsugar.budget.escape.title"));
        dialog.cont.add(message).width(Vars.mobile ? 400f : 500f).wrap().pad(4f)
            .get().setAlignment(Align.center, Align.center);
        dialog.buttons.defaults().size(220f, 54f).pad(2f);
        dialog.buttons.button("@cancel", Icon.cancel, () -> {
            overBudgetConfirmOpen = false;
            dialog.hide();
        });
        dialog.buttons.button(Core.bundle.get("logicsugar.budget.escape.confirm"), Icon.trash, () -> {
            overBudgetConfirmOpen = false;
            dialog.hide();
            discardOverBudgetChanges();
        });
        // Esc / any other dismissal must clear the guard too, or a later close attempt would
        // silently do nothing.
        dialog.hidden(() -> overBudgetConfirmOpen = false);
        dialog.show();
    }

    /** Closes without writing sugar: the close-time submit is short-circuited and the retained
     *  draft for this processor is dropped, so reopening shows the program that was stored before
     *  this session (the user's over-budget edits are gone, by explicit choice). */
    private void discardOverBudgetChanges(){
        Object key = draftKey(executor);
        if(key != null) drafts.remove(key);
        closingWithoutSave = true;
        // Bypass this class's own close guards; the confirm already replaced them.
        super.hide();
    }

    /** 第一个不可编译表达式的错误消息；全部合法时返回 null。
     *  与 ExprStatement.write() 完全同口径：同样使用 functionChecker() 校验函数名，
     *  否则未定义用户函数（如 noSuch(a)）会在预检中被漏过、保存时才抛错。 */
    private String uncompilableExpressionMessage(){
        if(canvas == null || canvas.statements == null) return null;
        for(Element child : canvas.statements.getChildren()){
            if(child instanceof LCanvas.StatementElem elem && elem.st instanceof ExprStatement expr){
                try{
                    ExprCompiler.compile(expr.dest, expr.expr, ExprStatement.functionChecker());
                }catch(Exception e){
                    return e.getMessage();
                }
            }
        }
        return null;
    }

    /** Library-file editing sessions only: close the editor without saving, so a user who
     *  cannot (or does not want to) fix the library can leave instead of being forced to
     *  reopen until the content validates. The library file keeps its last saved content. */
    private void discardLibraryChanges(){
        if(executor != null) return; // processor sessions keep their normal close semantics
        closingWithoutSave = true;
        passThroughSugarOnError = false;
        drafts.clear();
        clearTsDraft();
        if(tsCodeView != null) tsCodeView.setDirty(false);
        hide();
    }

    /**
     * Pre-checks the 16KB compressed storage limit before the block's own consumer does.
     * Over the limit, the comment marker (redundant sugar source) is stripped and the
     * carrier-based restore is kept; still over, the compile fails loudly so the draft
     * retention path keeps the user's work instead of vanilla's silent drop.
     */
    private String enforceStorageLimit(String compiled, LExecutor executor){
        LogicBlock.LogicBuild build = (LogicBlock.LogicBuild)executor.build;
        Seq<LogicBlock.LogicLink> links = build.relativeConnections();
        byte[] bytes = LogicBlock.compress(compiled, links);
        if(bytes.length <= maxCompressedBytes) return compiled;
        String stripped = SugarCompiler.stripMarkers(compiled);
        byte[] retry = LogicBlock.compress(stripped, links);
        if(retry.length <= maxCompressedBytes) return stripped;
        throw new IllegalArgumentException("Compiled program is too large to store: " + retry.length
            + " compressed bytes (limit " + maxCompressedBytes + "), even without the comment marker.");
    }

    private Object draftKey(LExecutor executor){
        if(executor == null) return null;
        Building build = executor.build;
        return build != null ? build : executor;
    }

    private boolean consumeForceRestart(){
        if(forceRestartField == null) return false;
        try{
            boolean val = forceRestartField.getBoolean(this);
            if(val) forceRestartField.setBoolean(this, false);
            return val;
        }catch(IllegalAccessException ignored){
            return false;
        }
    }

    private static Field optionalField(Class<?> type, String name){
        try{
            Field result = type.getDeclaredField(name);
            result.setAccessible(true);
            return result;
        }catch(NoSuchFieldException ignored){
            return null;
        }
    }

    private void setConsumer(Cons<String> consumer){
        try{
            consumerField.set(this, consumer);
        }catch(IllegalAccessException exception){
            throw new RuntimeException("Unable to configure Logic Sugar save behavior", exception);
        }
    }

    private static Field field(Class<?> type, String name){
        try{
            Field result = type.getDeclaredField(name);
            result.setAccessible(true);
            return result;
        }catch(ReflectiveOperationException exception){
            throw new ExceptionInInitializerError(exception);
        }
    }

    private void showCompileError(IllegalArgumentException exception, boolean draftKept){
        String key = draftKept ? "logicsugar.error.draft" : "logicsugar.error.compile";
        Vars.ui.showErrorMessage(Core.bundle.format(key, exception.getMessage()));
    }

    /** Recompiles the canvas and updates the live instruction-budget banner. */
    private void refreshInstructionBudget(){
        // Sampled from the existing 24-frame tick: a foreign raise of LExecutor.maxInstructions
        // does not change LogicSugar's enforcement (always the pinned vanilla 1000), so say it
        // once instead of letting the banner/limit look inconsistent. Never in headless runs
        // (Vars.ui is null there and the tick does not run anyway).
        noticePinnedBudget();
        if(!isShown() || budgetLabel == null || canvas == null) return;
        String sugar;
        try{
            sugar = canvas.save();
        }catch(Throwable ignored){
            return;
        }
        if(executor == null){
            // 函数库会话不是一个处理器程序：1000 条处理器保存上限不适用，函数库有独立上限。
            // 显示「库源码行数 / 函数库上限」，超限标红提示；仍然不写入 lastBudget，
            // 因为关闭路径只对处理器会话做超限拦截（函数库保存由 FunctionLibrary.save 把关）。

            lastBudget = null;
            int libraryLines = SugarCompiler.emittedInstructionCount(sugar);
            boolean libraryOver = libraryLines > SugarFunctions.libraryInstructionLimit;
            String libText = Core.bundle.format(
                libraryOver ? "logicsugar.budget.library.over" : "logicsugar.budget.library",
                libraryLines, SugarFunctions.libraryInstructionLimit);
            Color libColor = libraryOver ? Pal.remove : Color.lightGray;
            budgetLabel.setText(libText);
            budgetLabel.setColor(libColor);
            if(tsTopBar != null) tsTopBar.updateBlockBudget(libText, libColor);
            return;
        }
        SugarCompiler.FuncMode currentMode = SugarCompiler.currentMode();
        if(lastBudget != null && sugar.equals(lastBudgetSugar) && currentMode == lastBudgetMode
            && java.util.Objects.equals(effectiveLibrary.text, lastBudgetLibText)){
            return;
        }
        lastBudgetSugar = sugar;
        lastBudgetMode = currentMode;
        lastBudgetLibText = effectiveLibrary.text;
        lastBudget = InstructionBudget.of(sugar, currentMode,
            effectiveLibrary.index, effectiveLibrary.text);
        int storage = compressedSize(lastBudget);
        updateBudgetLabel(storage);
        boolean over = lastBudget.over() || storageOver(storage);
        if(over && !budgetToastShown){
            budgetToastShown = true;
            Vars.ui.showInfoFade(Core.bundle.format("logicsugar.budget.toast",
                lastBudget.displayCount(), lastBudget.instructionLimit));
        }
        if(!over) budgetToastShown = false;
    }

    /** One-time notice: {@code LExecutor.maxInstructions} no longer matches vanilla because
     *  another mod (MDT's slider) raised it. LogicSugar keeps enforcing the pinned 1000 limit,
     *  so tell the user instead of letting them believe the larger number applies. */
    private void noticePinnedBudget(){
        if(budgetPinNoticeShown) return;
        if(LExecutor.maxInstructions == InstructionBudget.VANILLA_LIMIT) return;
        if(Vars.ui == null) return; // headless / test runs never warn
        budgetPinNoticeShown = true;
        Vars.ui.showInfoFade(Core.bundle.format("logicsugar.budget.pinned",
            LExecutor.maxInstructions, InstructionBudget.VANILLA_LIMIT));
    }

    private void updateBudgetLabel(int storage){
        if(budgetLabel == null || lastBudget == null) return;
        boolean over = lastBudget.over() || storageOver(storage);
        String text = Core.bundle.format(over ? "logicsugar.budget.over" : "logicsugar.budget",
            lastBudget.displayCount(), lastBudget.instructionLimit);
        if(storage >= 0){
            text += "\n" + Core.bundle.format("logicsugar.budget.storage", storage, maxCompressedBytes);
        }
        Color col = over ? Pal.remove : Color.lightGray;
        budgetLabel.setText(text);
        budgetLabel.setColor(col);
        if(tsTopBar != null) tsTopBar.updateBlockBudget(text, col);
    }

    private int compressedSize(InstructionBudget.Snapshot snapshot){
        if(snapshot == null || snapshot.compiled == null) return -1;
        if(executor == null || !(executor.build instanceof LogicBlock.LogicBuild)) return -1;
        try{
            LogicBlock.LogicBuild build = (LogicBlock.LogicBuild)executor.build;
            Seq<LogicBlock.LogicLink> links = build.relativeConnections();
            int raw = LogicBlock.compress(snapshot.compiled, links).length;
            if(raw <= maxCompressedBytes) return raw;
            // Match enforceStorageLimit(): strip redundant comment markers before judging storage overflow.
            return LogicBlock.compress(SugarCompiler.stripMarkers(snapshot.compiled), links).length;
        }catch(Throwable ignored){
            return -1;
        }
    }

    private boolean storageOver(int storage){
        return storage > maxCompressedBytes;
    }

    private boolean overProcessorBudget(){
        String sugar;
        try{
            sugar = canvas.save();
        }catch(Throwable ignored){
            return false;
        }
        lastBudget = InstructionBudget.of(sugar, SugarCompiler.currentMode(),
            effectiveLibrary.index, effectiveLibrary.text);
        int storage = compressedSize(lastBudget);
        updateBudgetLabel(storage);
        return lastBudget.over() || storageOver(storage);
    }

    private IllegalArgumentException budgetCloseError(){
        if(lastBudget != null && lastBudget.over()){
            String hint = SugarCompiler.currentMode() == SugarCompiler.FuncMode.inline
                ? Core.bundle.get("logicsugar.error.budget.inlineHint") : "";
            return new IllegalArgumentException(Core.bundle.format("logicsugar.error.budget",
                lastBudget.displayCount(), lastBudget.instructionLimit, hint));
        }
        int storage = compressedSize(lastBudget);
        return new IllegalArgumentException(Core.bundle.format("logicsugar.error.storage",
            storage, maxCompressedBytes));
    }
    // ===== TypeScript Code Mode Integration =====

    private void setBottomButtonsCollapsedForIme(boolean collapsed){
        if(buttons == null) return;
        // On mobile with dedicated TsMobileEditorDialog, the code editor lives in its own
        // full-screen modal dialog; never touch SugarLogicDialog's buttons cell constraints
        // (setting cell.minHeight(0f) on buttons lets Arc shrink/clip the bottom bar).
        if(!Vars.mobile || mobileCodeDialog != null){
            if(!buttons.visible){
                buttons.visible = true;
                invalidateHierarchy();
            }
            return;
        }
        boolean hide = collapsed && editorMode == EditorMode.CODE;
        buttons.visible = !hide;
        arc.scene.ui.layout.Cell<?> cell = getCell(buttons);
        if(cell != null){
            cell.maxHeight(hide ? 0f : 0f);
            invalidateHierarchy();
        }
    }

    /** Shows a non-overlapping inline notice banner above the editor area (both Block/Desktop and Mobile Code View). */
    private void showNoticeBanner(String text){
        activeNoticeText = (text == null || text.isEmpty()) ? null : text;
        noticeSlot.clearChildren();
        if(activeNoticeText != null){
            noticeSlot.table(Styles.black8, bar -> {
                bar.left().margin(4f, 10f, 4f, 6f);
                Label lbl = new Label(activeNoticeText, Styles.defaultLabel);
                lbl.setFontScale(0.80f);
                lbl.setColor(Pal.accent);
                lbl.setWrap(true);
                bar.add(lbl).left().growX().minWidth(0f).padRight(6f);
                TextButton close = new TextButton("×", Styles.cleart);
                close.getLabel().setColor(Color.lightGray);
                close.clicked(this::clearNoticeBanner);
                bar.add(close).size(28f).right();
            }).growX().minWidth(0f);
            invalidateHierarchy();
        }
        if(mobileCodeDialog != null){
            mobileCodeDialog.showNotice(activeNoticeText);
        }
    }

    private void clearNoticeBanner(){
        activeNoticeText = null;
        if(noticeSlot.hasChildren()){
            noticeSlot.clearChildren();
            invalidateHierarchy();
        }
        if(mobileCodeDialog != null){
            mobileCodeDialog.clearNotice();
        }
    }

    public EditorMode getEditorMode(){
        return editorMode;
    }

    private Object tsDraftKey(){
        Object k = draftKey(executor);
        return k != null ? k : LIBRARY_DRAFT_KEY;
    }

    private String persistentTsDraftKey(){
        if(executor == null) return "lib";
        Building build = executor.build;
        if(build == null) return null;
        String mapId = "world";
        try{
            if(Vars.state != null && Vars.state.rules != null && Vars.state.rules.sector != null){
                mapId = "sec:" + Vars.state.rules.sector.planet.name + ":" + Vars.state.rules.sector.id;
            }else if(Vars.state != null && Vars.state.map != null && Vars.state.map.name() != null && !Vars.state.map.name().isEmpty()){
                mapId = "map:" + Vars.state.map.name();
            }
        }catch(Throwable ignored){
        }
        String blockName = build.block != null ? build.block.name : "logic";
        return "proc:" + mapId + ":" + blockName + ":" + build.tileX() + "," + build.tileY();
    }

    private void saveTsDraft(String tsCode, String baseCode, CodeLanguage lang){
        String safeBase = baseCode == null ? "" : baseCode;
        logicsugar.assist.ts.TsDraftStore.Entry entry = new logicsugar.assist.ts.TsDraftStore.Entry(tsCode, safeBase, lang);
        tsDrafts.put(tsDraftKey(), entry);
        String pKey = persistentTsDraftKey();
        if(pKey != null){
            logicsugar.assist.ts.TsDraftStore.save(pKey, entry);
        }
        if(Vars.ui != null){
            Core.app.post(() -> Vars.ui.showInfoFade(
                L10n.text("logicsugar.ts.draft.saved", "Code draft saved for this processor.")));
        }
    }

    private logicsugar.assist.ts.TsDraftStore.Entry loadTsDraft(String currentCode){
        String safeCode = currentCode == null ? "" : currentCode;
        Object memKey = tsDraftKey();
        logicsugar.assist.ts.TsDraftStore.Entry draft = tsDrafts.get(memKey);
        if(draft == null){
            String pKey = persistentTsDraftKey();
            if(pKey != null){
                draft = logicsugar.assist.ts.TsDraftStore.load(pKey);
                if(draft != null){
                    tsDrafts.put(memKey, draft);
                }
            }
        }
        if(draft != null && draft.baseOpenedCode.equals(safeCode)){
            return draft;
        }
        return null;
    }

    private void clearTsDraft(){
        tsDrafts.remove(tsDraftKey());
        String pKey = persistentTsDraftKey();
        if(pKey != null){
            logicsugar.assist.ts.TsDraftStore.remove(pKey);
        }
    }

    public static boolean shouldSkipUntouchedSubmit(boolean hasExecutor, boolean openedFromDraft, boolean libraryChanged,
                                             String effectiveSugar, String editable, String openedCanvasSnap){
        return shouldSkipUntouchedSubmit(hasExecutor, openedFromDraft, libraryChanged, false,
            effectiveSugar, editable, openedCanvasSnap);
    }

    public static boolean shouldSkipUntouchedSubmit(boolean hasExecutor, boolean openedFromDraft, boolean libraryChanged,
                                             boolean forceRestart,
                                             String effectiveSugar, String editable, String openedCanvasSnap){
        if(forceRestart) return false;
        if(!hasExecutor || openedFromDraft || libraryChanged) return false;
        if(effectiveSugar == null) return false;
        return effectiveSugar.equals(editable) || effectiveSugar.equals(openedCanvasSnap);
    }

    private void loadCanvasPreservingLabels(String sugar){
        preserveLabelsOnNextLoad = true;
        try{
            canvas.load(sugar);
        }finally{
            preserveLabelsOnNextLoad = false;
        }
    }

    private void restoreLabelsFromLoadedText(String asm){
        Map<Integer, String> restored = logicsugar.assist.ts.SugarToTs.extractLabelNamesFromImport(asm);
        if(!restored.isEmpty()){
            tsLabelNames.put(tsDraftKey(), restored);
        }else if(!preserveLabelsOnNextLoad && !history.isRestoring()){
            tsLabelNames.remove(tsDraftKey());
        }
    }

    private String currentSugarForExport(){
        if(editorMode == EditorMode.CODE && tsCodeView != null && tsCodeView.isDirty()){
            TsDiagnosticsEngine.DeepResult res = tsCodeView.compileNow();
            if(res != null && res.sugarCode != null && !res.sugarCode.isEmpty()){
                return res.sugarCode;
            }
        }
        return withPersistedLabels(canvas.save());
    }

    /** Re-attaches {@code # @ls-label <idx> <name>} metadata lines when saving from Block mode,
     *  since {@code LCanvas.save()} strips comment lines. */
    private String withPersistedLabels(String sugar){
        return attachPersistedLabels(sugar, tsLabelNames.get(tsDraftKey()));
    }

    /** Pure helper shared with tests: appends {@code # @ls-label <idx> <name>} lines for valid indices {@code 0..stmtCount}. */
    public static String attachPersistedLabels(String sugar, Map<Integer, String> labels){
        if(sugar == null || sugar.contains("# @ls-label ")) return sugar;
        if(labels == null || labels.isEmpty()) return sugar;
        int stmtCount = countSugarStatements(sugar);
        if(stmtCount <= 0) return sugar;
        StringBuilder sb = new StringBuilder(sugar);
        for(Map.Entry<Integer, String> e : labels.entrySet()){
            int idx = e.getKey() == null ? -1 : e.getKey();
            String name = e.getValue();
            if(idx >= 0 && idx <= stmtCount && name != null && !name.isEmpty()){
                if(sb.length() > 0) sb.append('\n');
                sb.append("# @ls-label ").append(idx).append(' ').append(name);
            }
        }
        return sb.toString();
    }

    private static int countSugarStatements(String sugar){
        if(sugar == null || sugar.isEmpty()) return 0;
        int count = 0;
        String[] lines = sugar.split("\r?\n", -1);
        for(String raw : lines){
            String t = raw.trim();
            if(t.isEmpty() || t.startsWith("#")) continue;
            count++;
        }
        return count;
    }

    private static java.util.List<String> extractSugarStatementLines(String sugar){
        java.util.List<String> out = new java.util.ArrayList<>();
        if(sugar == null || sugar.isEmpty()) return out;
        String[] lines = sugar.split("\r?\n", -1);
        for(String raw : lines){
            String t = raw.trim();
            if(t.isEmpty() || t.startsWith("#")) continue;
            out.add(t);
        }
        return out;
    }

    static Map<Integer, String> remapLabelNamesOnCanvasEdit(String prevSugar, String nextSugar, Map<Integer, String> existing){
        java.util.Map<Integer, String> out = new java.util.LinkedHashMap<>();
        if(existing == null || existing.isEmpty()) return out;
        java.util.List<String> oldStmts = extractSugarStatementLines(prevSugar);
        java.util.List<String> newStmts = extractSugarStatementLines(nextSugar);
        int oldN = oldStmts.size();
        int newN = newStmts.size();
        if(newN == 0) return out;
        if(oldN == newN){
            for(Map.Entry<Integer, String> e : existing.entrySet()){
                if(e.getKey() != null && e.getKey() >= 0 && e.getKey() < newN){
                    out.put(e.getKey(), e.getValue());
                }
            }
            return out;
        }
        int prefix = 0;
        int minN = Math.min(oldN, newN);
        while(prefix < minN && oldStmts.get(prefix).equals(newStmts.get(prefix))){
            prefix++;
        }
        int suffix = 0;
        while(suffix < minN - prefix
            && oldStmts.get(oldN - 1 - suffix).equals(newStmts.get(newN - 1 - suffix))){
            suffix++;
        }
        int delta = newN - oldN;
        int suffixOldStart = oldN - suffix;
        for(Map.Entry<Integer, String> e : existing.entrySet()){
            if(e.getKey() == null) continue;
            int idx = e.getKey();
            if(idx >= 0 && idx < prefix){
                out.put(idx, e.getValue());
            }else if(idx >= suffixOldStart && idx < oldN){
                int nextIdx = idx + delta;
                if(nextIdx >= 0 && nextIdx < newN){
                    out.put(nextIdx, e.getValue());
                }
            }
        }
        return out;
    }

    private void initializeEditorModeOnShow(Object key, String code){
        codeClosePromptOpen = false;
        setEditorModeVisual(EditorMode.BLOCK, false);
        logicsugar.assist.ts.TsDraftStore.Entry draft = loadTsDraft(code);
        if(draft != null){
            CodeLanguage lang = draft.language != null ? draft.language : LogicSugarSettings.codeStyle();
            if(lang != LogicSugarSettings.codeStyle()){
                LogicSugarSettings.setCodeStyle(lang);
            }
            setEditorModeVisual(EditorMode.CODE);
            tsCodeView.setLanguage(lang);
            tsTopBar.updateLanguage(lang);
            if(mobileCodeDialog != null) mobileCodeDialog.updateLanguage(lang);
            tsCodeView.loadCode(draft.tsCode, true);
            tsCodeView.focusEditor();
            if(Vars.ui != null){
                Core.app.post(() -> Vars.ui.showInfoFade(
                    L10n.text("logicsugar.ts.draft.restored", "Restored saved code draft.")));
            }
            return;
        }
        String pref = LogicSugarSettings.editorDefaultMode();
        boolean openInCode = "code".equals(pref)
            || ("remember".equals(pref) && Core.settings != null
                && "code".equals(Core.settings.getString(LogicSugarSettings.settingLastEditorMode, "block")));
        if(openInCode){
            switchToCodeMode();
        }
    }

    private void setEditorModeVisual(EditorMode mode){
        setEditorModeVisual(mode, true);
    }

    private void setEditorModeVisual(EditorMode mode, boolean persist){
        this.editorMode = mode;
        boolean isCode = mode == EditorMode.CODE;
        if(Vars.mobile && mobileCodeDialog != null){
            if(canvas != null) canvas.visible = true;
            if(tsTopBar != null) tsTopBar.setCodeMode(false);
            if(isCode){
                mobileCodeDialog.clearActions();
                mobileCodeDialog.attachEditor(tsCodeView);
                mobileCodeDialog.showNotice(activeNoticeText);
                if(!mobileCodeDialog.isShown()){
                    mobileCodeDialog.show(Core.scene, null);
                }
            }else{
                if(mobileCodeDialog.isShown()){
                    mobileCodeDialog.clearActions();
                    mobileCodeDialog.hide(null);
                }
                mobileCodeDialog.detachEditor();
                if(tsCodeView != null) tsCodeView.visible = false;
                setBottomButtonsCollapsedForIme(false);
                installSugarButtons();
                invalidateHierarchy();
            }
        }else{
            if(canvas != null) canvas.visible = !isCode;
            if(tsCodeView != null) tsCodeView.visible = isCode;
            if(tsTopBar != null) tsTopBar.setCodeMode(isCode);
            if(!isCode){
                setBottomButtonsCollapsedForIme(false);
                installSugarButtons();
            }else{
                layoutBottomButtons();
            }
        }
        if(persist && Core.settings != null){
            Core.settings.put(LogicSugarSettings.settingLastEditorMode, isCode ? "code" : "block");
        }
    }

    public void switchToCodeMode(){
        if(editorMode == EditorMode.CODE) return;
        try{
            if(showingOriginal && recoveredSugar != null){
                showingOriginal = false;
                loadCanvasPreservingLabels(recoveredSugar);
            }
            String sugar = canvas instanceof SugarCanvas sc ? sc.saveSourceText() : canvas.save();
            CodeLanguage lang = LogicSugarSettings.codeStyle();
            SugarToTs.EmitResult emitted = TsBridge.sugarToCode(sugar, editingPrivileged, lang, tsLabelNames.get(tsDraftKey()));
            lastCodeSourceMap = emitted.sourceMap;
            setEditorModeVisual(EditorMode.CODE);
            tsCodeView.setLanguage(lang);
            tsTopBar.updateLanguage(lang);
            if(mobileCodeDialog != null) mobileCodeDialog.updateLanguage(lang);
            tsCodeView.loadCode(emitted.tsCode, false);
            tsCodeView.focusEditor();
        }catch(Exception ex){
            showCompileError(ex instanceof IllegalArgumentException ? (IllegalArgumentException)ex
                : new IllegalArgumentException(ex.getMessage() == null ? ex.toString() : ex.getMessage()), false);
        }
    }

    public void switchToBlockMode(){
        if(editorMode == EditorMode.BLOCK) return;
        int cursorLine = tsCodeView != null ? tsCodeView.getCurrentLineOneBased() : 1;
        tsCodeView.endMobileIme();
        tsCodeView.hidePopup();
        if(!tsCodeView.isDirty()){
            int targetIdx = lastCodeSourceMap != null ? lastCodeSourceMap.sugarIndexForTsLine(cursorLine) : -1;
            setEditorModeVisual(EditorMode.BLOCK);
            if(targetIdx >= 0 && Core.app != null){
                final int idx = targetIdx;
                Core.app.post(() -> scrollToStatement(idx));
            }
            return;
        }
        TsDiagnosticsEngine.DeepResult res = tsCodeView.compileNow();
        if(res.errorCount == 0 && res.sugarCode != null){
            try{
                canvas.load(res.sugarCode);
            }catch(Exception ex){
                showCompileError(new IllegalArgumentException(ex.getMessage() == null ? ex.toString() : ex.getMessage()), false);
                return;
            }
            tsCodeView.setDirty(false);
            clearTsDraft();
            if(res.labelNamesByIndex != null && !res.labelNamesByIndex.isEmpty()){ tsLabelNames.put(tsDraftKey(), res.labelNamesByIndex); }else{ tsLabelNames.remove(tsDraftKey()); }
            lastCodeSourceMap = res.sourceMap;
            int targetIdx = res.sourceMap != null ? res.sourceMap.sugarIndexForTsLine(cursorLine) : -1;
            originalCode = null;
            recoveredSugar = null;
            showingOriginal = false;
            resetEditHistory();
            setEditorModeVisual(EditorMode.BLOCK);
            refreshInstructionBudget();
            if(targetIdx >= 0 && Core.app != null){
                final int idx = targetIdx;
                Core.app.post(() -> scrollToStatement(idx));
            }
        }else{
            tsCodeView.jumpToFirstError(res.allDiagnostics);
            showCodeSwitchErrorPrompt(res);
        }
    }

    private String formatTopErrorDetails(TsDiagnosticsEngine.DeepResult res){
        if(res == null || res.allDiagnostics == null || res.allDiagnostics.isEmpty()) return "";
        String src = tsCodeView != null ? tsCodeView.getCode() : "";
        StringBuilder sb = new StringBuilder();
        int shown = 0;
        for(logicsugar.assist.ts.TsDiagnostic d : res.allDiagnostics){
            if(d.severity != logicsugar.assist.ts.TsDiagnostic.Severity.ERROR) continue;
            if(shown > 0) sb.append("\n\n");
            sb.append(d.formatDetailed(src));
            if(++shown >= 3) break;
        }
        if(res.errorCount > shown){
            sb.append("\n\n").append(L10n.text("logicsugar.ts.diag.more_errors", "... and {0} more error(s)", res.errorCount - shown));
        }
        return sb.toString();
    }

    private void showCodeSwitchErrorPrompt(TsDiagnosticsEngine.DeepResult res){
        BaseDialog dlg = new BaseDialog(L10n.text("logicsugar.ts.switch.error.title", "TypeScript Errors"));
        float boxW = Vars.mobile ? 340f : 500f;
        dlg.cont.add(L10n.text("logicsugar.ts.switch.error.body",
            "There are {0} error(s) in your TypeScript code. Fix them before switching to Blocks, or discard your code edits.",
            res.errorCount)).width(boxW).wrap().pad(8f).row();
        String detailText = formatTopErrorDetails(res);
        if(!detailText.isEmpty()){
            Table box = new Table(Styles.black8);
            box.left().top().margin(8f);
            arc.scene.ui.Label dl = new arc.scene.ui.Label(detailText.replace("[", "[["), Styles.defaultLabel);
            dl.setFontScale(0.80f);
            dl.setColor(Pal.remove);
            dl.setWrap(true);
            box.add(dl).left().growX().minWidth(0f);
            arc.scene.ui.ScrollPane sp = new arc.scene.ui.ScrollPane(box, Styles.smallPane);
            sp.setScrollingDisabled(true, false);
            sp.setFadeScrollBars(false);
            dlg.cont.add(sp).width(boxW).maxHeight(Vars.mobile ? 180f : 260f).pad(4f, 8f, 8f, 8f).row();
        }
        dlg.buttons.defaults().size(Vars.mobile ? 155f : 200f, 54f).pad(4f);
        dlg.buttons.button(L10n.text("logicsugar.ts.switch.fix", "Fix Errors"), Icon.edit, dlg::hide);
        dlg.buttons.button(L10n.text("logicsugar.ts.switch.discard", "Discard & Switch"), Icon.cancel, () -> {
            dlg.hide();
            tsCodeView.endMobileIme();
            tsCodeView.setDirty(false);
            clearTsDraft();
            setEditorModeVisual(EditorMode.BLOCK);
        });
        dlg.buttons.row();
        dlg.buttons.button(L10n.text("logicsugar.ts.close.save_draft", "Save Draft & Close"), Icon.save, () -> {
            dlg.hide();
            saveTsDraft(tsCodeView.getCode(), openedCode, LogicSugarSettings.codeStyle());
            closingWithoutSave = true;
            hide();
        }).colspan(2).width(Vars.mobile ? 318f : 408f);
        dlg.show();
    }

    private void showCodeCloseErrorPrompt(TsDiagnosticsEngine.DeepResult res){
        if(codeClosePromptOpen) return;
        if(tsCodeView != null) tsCodeView.endMobileIme();
        codeClosePromptOpen = true;
        BaseDialog dlg = new BaseDialog(L10n.text("logicsugar.ts.close.error.title", "Cannot Save TypeScript"));
        dlg.hidden(() -> codeClosePromptOpen = false);
        String reason = res.overBudget
            ? L10n.text("logicsugar.ts.close.over_budget",
                "Compiled program exceeds vanilla instruction limit ({0} / {1}).", res.instructionCount, res.instructionLimit)
            : L10n.text("logicsugar.ts.close.error.body",
                "There are {0} error(s) preventing compilation. Keep editing or save as a local TS draft and close?", res.errorCount);
        float boxW = Vars.mobile ? 340f : 500f;
        dlg.cont.add(reason).width(boxW).wrap().pad(8f).row();
        String detailText = formatTopErrorDetails(res);
        if(!detailText.isEmpty()){
            Table box = new Table(Styles.black8);
            box.left().top().margin(8f);
            arc.scene.ui.Label dl = new arc.scene.ui.Label(detailText.replace("[", "[["), Styles.defaultLabel);
            dl.setFontScale(0.80f);
            dl.setColor(Pal.remove);
            dl.setWrap(true);
            box.add(dl).left().growX().minWidth(0f);
            arc.scene.ui.ScrollPane sp = new arc.scene.ui.ScrollPane(box, Styles.smallPane);
            sp.setScrollingDisabled(true, false);
            sp.setFadeScrollBars(false);
            dlg.cont.add(sp).width(boxW).maxHeight(Vars.mobile ? 180f : 260f).pad(4f, 8f, 8f, 8f).row();
        }
        dlg.buttons.defaults().size(Vars.mobile ? 155f : 210f, 54f).pad(4f);
        dlg.buttons.button(L10n.text("logicsugar.ts.close.keep_editing", "Keep Editing"), Icon.edit, dlg::hide);
        dlg.buttons.button(L10n.text("logicsugar.ts.close.save_draft", "Save Draft & Close"), Icon.save, () -> {
            dlg.hide();
            saveTsDraft(tsCodeView.getCode(), openedCode, LogicSugarSettings.codeStyle());
            closingWithoutSave = true;
            hide();
        });
        dlg.show();
    }

    private void openMlogPreview(){
        tsCodeView.endMobileIme();
        tsCodeView.hidePopup();
        TsDiagnosticsEngine.DeepResult res = tsCodeView.compileNow();
        if(res.compiledMlog != null){
            new TsMlogPreviewDialog(res.compiledMlog, res.instructionCount, res.instructionLimit).show();
        }else if(res.sugarCode != null && executor == null){
            new TsMlogPreviewDialog(res.sugarCode, res.instructionCount, res.instructionLimit).show();
        }else{
            tsCodeView.jumpToFirstError(res.allDiagnostics);
            if(Vars.ui != null){
                Vars.ui.showInfoFade(L10n.text("logicsugar.ts.preview.fix_first", "Fix syntax errors to preview compiled mlog."));
            }
        }
    }

    private TsDiagnosticsEngine.AnalysisContext buildTsAnalysisContext(){
        Set<String> links = new HashSet<>();
        if(executor != null && executor.vars != null){
            for(LVar v : executor.vars){
                if(v != null && v.name != null && !v.name.startsWith("@") && !v.name.startsWith("__ls_")
                    && v.objval instanceof Building){
                    links.add(v.name);
                }
            }
        }
        Set<String> libNames = new HashSet<>();
        Map<String, Integer> libArity = new HashMap<>();
        if(effectiveLibrary != null && effectiveLibrary.index != null && effectiveLibrary.index.functions != null){
            for(Map.Entry<String, SugarFunctions.Function> e : effectiveLibrary.index.functions.entrySet()){
                libNames.add(e.getKey());
                libArity.put(e.getKey(), e.getValue().params == null ? 0 : e.getValue().params.size());
            }
        }
        return new TsDiagnosticsEngine.AnalysisContext(editingPrivileged, executor == null, links, libNames, libArity, LogicSugarSettings.codeStyle());
    }

    private TsDiagnosticsEngine.CompileContext buildTsCompileContext(){
        SugarFunctions.LibraryIndex idx = effectiveLibrary != null ? effectiveLibrary.index : null;
        String text = effectiveLibrary != null ? effectiveLibrary.text : null;
        return new TsDiagnosticsEngine.CompileContext(
            editingPrivileged, executor == null,
            SugarCompiler.currentMode(), SugarCompiler.currentStrategy(),
            SugarCompiler.currentAssertEmit(), idx, text);
    }

    public void cycleCodeLanguage(){
        CodeLanguage cur = LogicSugarSettings.codeStyle();
        CodeLanguage next = cur.next();
        if(editorMode != EditorMode.CODE){
            LogicSugarSettings.setCodeStyle(next);
            tsTopBar.updateLanguage(next);
            if(mobileCodeDialog != null) mobileCodeDialog.updateLanguage(next);
            return;
        }
        tsCodeView.hidePopup();
        // Convert current code via Sugar IR to the new language style if valid
        if(!tsCodeView.isDirty()){
            String sugar = canvas instanceof SugarCanvas sc ? sc.saveSourceText() : canvas.save();
            LogicSugarSettings.setCodeStyle(next);
            tsCodeView.setLanguage(next);
            tsTopBar.updateLanguage(next);
            if(mobileCodeDialog != null) mobileCodeDialog.updateLanguage(next);
            SugarToTs.EmitResult emitted = TsBridge.sugarToCode(sugar, editingPrivileged, next, tsLabelNames.get(tsDraftKey()));
            lastCodeSourceMap = emitted.sourceMap;
            tsCodeView.loadCode(emitted.tsCode, false);
            return;
        }
        TsDiagnosticsEngine.DeepResult res = tsCodeView.compileNow();
        if(res.errorCount == 0 && res.sugarCode != null){
            // Apply the compiled program to the canvas first so expression chains covered by
            // # @ls-expr-card-chain hints fold back into Expr cards; converting res.sugarCode
            // directly would render the flat op/select chains as _tmp0 temporaries.
            try{
                canvas.load(res.sugarCode);
            }catch(Exception ex){
                showCompileError(ex instanceof IllegalArgumentException ? (IllegalArgumentException)ex
                    : new IllegalArgumentException(ex.getMessage() == null ? ex.toString() : ex.getMessage()), false);
                return;
            }
            tsCodeView.setDirty(false);
            clearTsDraft();
            if(res.labelNamesByIndex != null && !res.labelNamesByIndex.isEmpty()){ tsLabelNames.put(tsDraftKey(), res.labelNamesByIndex); }else{ tsLabelNames.remove(tsDraftKey()); }
            originalCode = null;
            recoveredSugar = null;
            showingOriginal = false;
            resetEditHistory();
            refreshInstructionBudget();
            String sugar = canvas instanceof SugarCanvas sc ? sc.saveSourceText() : canvas.save();
            LogicSugarSettings.setCodeStyle(next);
            tsCodeView.setLanguage(next);
            tsTopBar.updateLanguage(next);
            if(mobileCodeDialog != null) mobileCodeDialog.updateLanguage(next);
            SugarToTs.EmitResult emitted = TsBridge.sugarToCode(sugar, editingPrivileged, next, tsLabelNames.get(tsDraftKey()));
            lastCodeSourceMap = emitted.sourceMap;
            tsCodeView.loadCode(emitted.tsCode, false);
        }else{
            tsCodeView.jumpToFirstError(res.allDiagnostics);
            if(Vars.ui != null){
                Vars.ui.showInfoFade(L10n.text("logicsugar.ts.style.fix_first", "Fix errors before switching language style."));
            }
        }
    }

}

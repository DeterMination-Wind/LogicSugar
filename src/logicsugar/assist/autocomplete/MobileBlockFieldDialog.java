package logicsugar.assist.autocomplete;

import arc.Core;
import arc.Input;
import arc.graphics.Color;
import arc.input.KeyCode;
import arc.math.geom.Vec2;
import arc.scene.Element;
import arc.scene.Group;
import arc.scene.event.EventListener;
import arc.scene.event.FocusListener;
import arc.scene.event.InputEvent;
import arc.scene.event.InputListener;
import arc.scene.style.Drawable;
import arc.scene.ui.Button;
import arc.scene.ui.Dialog;
import arc.scene.ui.Label;
import arc.scene.ui.ScrollPane;
import arc.scene.ui.TextField;
import arc.scene.ui.layout.Scl;
import arc.scene.ui.layout.Table;
import arc.struct.Seq;
import arc.util.Align;
import logicsugar.assist.L10n;
import logicsugar.assist.ts.ui.MobileImeBridge;
import logicsugar.assist.ts.ui.RustwrightTheme;
import mindustry.Vars;
import mindustry.gen.Icon;
import mindustry.logic.LCanvas;
import mindustry.logic.LStatement;
import mindustry.logic.SugarCanvas;
import mindustry.ui.Styles;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Custom Android/mobile input dialog for block-editor {@link TextField}s (Issue #41).
 *
 * <p>Replaces Arc's generic system AlertDialog popup on mobile with a Rustwright-themed
 * inline dialog featuring:
 * <ul>
 *   <li>Direct Android soft keyboard integration via {@link MobileImeBridge} (no system popup).</li>
 *   <li>Live syntax &amp; trailing-whitespace validation via {@link BlockFieldValidator}.</li>
 *   <li>Tappable autocomplete badges powered by {@link ProgramSymbolIndex} and
 *       {@link CompletionEngine} (variables, links, functions, data structures, {@code @} constants).</li>
 *   <li>Automatic outer-whitespace trimming on Apply for non-free-text fields.</li>
 * </ul>
 */
public final class MobileBlockFieldDialog extends Dialog{
    public static final String settingEnabled = "logicsugar.mobileFieldDialog";
    private static final float TAP_SLOP_DP = 14f;
    private static final Color OK_GREEN = Color.valueOf("6cc67d");

    private final SugarCanvas canvas;
    private final LStatement statement;
    private final int statementIndex;
    private final TextField targetField;
    private final boolean exprMode;
    private final boolean allowFreeText;
    private final ProgramSymbolIndex symbolIndex = new ProgramSymbolIndex();

    private final MobileFieldInput inputField;
    private final Label statusDot;
    private final Label statusLabel;
    private final Table trimBtnSlot;
    private final Table badgeRow;
    private final ScrollPane badgePane;
    private final Element imeSpacer;
    private Table sheet;
    private boolean closing;
    private float lastImeBottomPad;
    private BlockFieldValidator.ValidationResult lastValidation;
    private List<CompletionItem> currentItems = Collections.emptyList();

    private MobileBlockFieldDialog(SugarCanvas canvas, LStatement statement, int statementIndex,
                                   TextField targetField){
        super("", Styles.fullDialog);
        this.canvas = canvas;
        this.statement = statement;
        this.statementIndex = statementIndex;
        this.targetField = targetField;
        this.exprMode = targetField.userObject == AutocompleteController.EXPR_FIELD_MARKER;
        this.allowFreeText = !exprMode && BlockFieldValidator.isFreeTextStatement(statement);

        rebuildSymbols();

        setFillParent(true);
        background(Styles.black6);
        cont.clearChildren();
        buttons.clearChildren();

        this.imeSpacer = new Element(){
            @Override public float getPrefHeight(){ return lastImeBottomPad; }
            @Override public float getMinHeight(){ return lastImeBottomPad; }
            @Override public float getPrefWidth(){ return 0f; }
        };

        this.inputField = new MobileFieldInput(targetField.getText());
        this.statusDot = new Label("●", Styles.defaultLabel);
        this.statusDot.setFontScale(0.75f);
        this.statusLabel = new Label("", Styles.defaultLabel);
        this.statusLabel.setFontScale(0.78f);
        this.statusLabel.setWrap(false);
        this.statusLabel.setEllipsis(true);
        this.trimBtnSlot = new Table();

        this.badgeRow = new Table();
        this.badgeRow.left().margin(2f, 4f, 2f, 4f);
        this.badgePane = new ScrollPane(badgeRow, Styles.noBarPane);
        this.badgePane.setScrollingDisabled(false, true);
        this.badgePane.setFadeScrollBars(false);
        this.badgePane.setCancelTouchFocus(false);
        this.badgePane.setFlickScrollTapSquareSize(Scl.scl(24f));

        buildLayout();
        refreshState();
    }

    /** Returns whether the custom mobile block-field dialog is enabled in settings. */
    public static boolean isEnabled(){
        return Core.settings == null || Core.settings.getBool(settingEnabled, true);
    }

    /** Returns whether {@code field} currently has the custom mobile field tap hook installed. */
    public static boolean isFieldHooked(TextField field){
        if(field == null) return false;
        for(EventListener listener : field.getListeners()){
            if(listener instanceof FieldTapListener) return true;
        }
        return false;
    }

    /**
     * Installs custom mobile field tap hooks on all {@link TextField}s inside {@code elem},
     * plus a capture-phase fallback so fields recreated dynamically (e.g. changing a Jump
     * condition or Operation/UnitControl mode) never revert to the vanilla input dialog.
     * No-op on desktop or when the user disabled {@link #settingEnabled}.
     */
    public static void installOnStatement(SugarCanvas canvas, LCanvas.StatementElem elem){
        if(canvas != null) installOnContainer(canvas, elem, elem);
    }

    /**
     * Installs the custom mobile field hooks and dynamic-field capture listener on {@code container}.
     * Exposed for dynamic statement containers and headless tests.
     */
    public static void installOnContainer(SugarCanvas canvas, LCanvas.StatementElem elem, Group container){
        if(!Vars.mobile || container == null) return;
        if(!isEnabled()) return;
        ensureCaptureHook(canvas, elem, container);
        installOnGroup(canvas, elem, container);
    }

    /** Installs the custom mobile field tap hook on a single dynamically created {@link TextField}. */
    public static void installOnField(SugarCanvas canvas, LCanvas.StatementElem elem, TextField field){
        if(!Vars.mobile || canvas == null || field == null) return;
        if(!isEnabled()) return;
        hookField(canvas, elem, field);
    }

    private static void ensureCaptureHook(SugarCanvas canvas, LCanvas.StatementElem elem, Group container){
        for(EventListener listener : container.getCaptureListeners()){
            if(listener instanceof DynamicFieldCaptureListener) return;
        }
        container.addCaptureListener(new DynamicFieldCaptureListener(canvas, elem));
    }

    private static final class DynamicFieldCaptureListener extends InputListener{
        private final SugarCanvas canvas;
        private final LCanvas.StatementElem elem;

        DynamicFieldCaptureListener(SugarCanvas canvas, LCanvas.StatementElem elem){
            this.canvas = canvas;
            this.elem = elem;
        }

        @Override
        public boolean touchDown(InputEvent event, float x, float y, int pointer, KeyCode button){
            if(!Vars.mobile || !isEnabled()) return false;
            if(event.targetActor instanceof TextField tf){
                hookField(canvas, elem, tf);
            }
            return false;
        }
    }

    private static void installOnGroup(SugarCanvas canvas, LCanvas.StatementElem elem, Group group){
        for(Element child : group.getChildren()){
            if(child instanceof TextField tf){
                hookField(canvas, elem, tf);
            }else if(child instanceof Group sub){
                installOnGroup(canvas, elem, sub);
            }
        }
    }

    // A field's name belongs to its owner and can change independently of the listeners.
    private abstract static class FieldTapListener extends InputListener{}

    private static void hookField(SugarCanvas canvas, LCanvas.StatementElem elem, TextField field){
        field.removeInputDialog();
        if(isFieldHooked(field)) return;
        field.addListener(new FieldTapListener(){
            private final Vec2 downStage = new Vec2();
            private final Vec2 upStage = new Vec2();
            private boolean tracking;

            @Override
            public boolean touchDown(InputEvent event, float x, float y, int pointer, KeyCode button){
                if(pointer != 0 || field.isDisabled()) return false;
                field.localToStageCoordinates(downStage.set(x, y));
                tracking = true;
                return true;
            }

            @Override
            public void touchUp(InputEvent event, float x, float y, int pointer, KeyCode button){
                if(!tracking || pointer != 0) return;
                tracking = false;
                field.localToStageCoordinates(upStage.set(x, y));
                float slop = Scl.scl(TAP_SLOP_DP);
                if(downStage.dst(upStage) <= slop){
                    if(isEnabled()){
                        open(canvas, elem, field);
                    }else if(Core.input != null){
                        Input.TextInput input = new Input.TextInput();
                        input.text = field.getText();
                        input.accepted = text -> {
                            field.setText(text);
                            field.change();
                        };
                        Core.input.getTextInput(input);
                    }
                }
            }

            @Override
            public void touchDragged(InputEvent event, float x, float y, int pointer){
                if(!tracking || pointer != 0) return;
                field.localToStageCoordinates(upStage.set(x, y));
                if(downStage.dst(upStage) > Scl.scl(TAP_SLOP_DP)){
                    tracking = false;
                }
            }
        });
    }

    /** Opens the custom input dialog for a field, resolving its enclosing canvas/statement automatically. */
    public static MobileBlockFieldDialog openForField(TextField targetField){
        SugarCanvas canvas = SugarCanvas.current();
        LCanvas.StatementElem owner = findOwnerStatement(canvas, targetField);
        return open(canvas, owner, targetField);
    }

    /** Opens the custom input dialog for {@code targetField} and returns the dialog instance. */
    public static MobileBlockFieldDialog open(SugarCanvas canvas, LCanvas.StatementElem elem, TextField targetField){
        LCanvas.StatementElem owner = elem != null ? elem : findOwnerStatement(canvas, targetField);
        int stmtIdx = (canvas != null && canvas.statements != null && owner != null)
            ? canvas.statements.getChildren().indexOf(owner, true)
            : -1;
        LStatement st = owner != null ? owner.st : null;
        MobileBlockFieldDialog dlg = new MobileBlockFieldDialog(canvas, st, stmtIdx, targetField);
        dlg.show();
        dlg.focusInput();
        return dlg;
    }

    private static LCanvas.StatementElem findOwnerStatement(SugarCanvas canvas, TextField field){
        if(field == null) return null;
        for(Element cur = field; cur != null && cur != canvas; cur = cur.parent){
            if(cur instanceof LCanvas.StatementElem se){
                return se;
            }
        }
        return null;
    }

    private void rebuildSymbols(){
        if(canvas == null || canvas.statements == null) return;
        Seq<Element> children = canvas.statements.getChildren();
        List<LStatement> stmts = new ArrayList<>(children.size);
        for(int i = 0; i < children.size; i++){
            Element child = children.get(i);
            if(child instanceof LCanvas.StatementElem se && se.st != null){
                stmts.add(se.st);
            }
        }
        symbolIndex.rebuild(stmts, canvas.activeExecutor);
    }

    private void buildLayout(){
        sheet = new Table();
        sheet.setBackground(RustwrightTheme.roundRect(RustwrightTheme.BG_CARD, RustwrightTheme.BORDER_CARD, 8, 1.5f));
        sheet.margin(10f, 12f, 10f, 12f);
        sheet.top().left();

        // 1. Header: Statement title + input kind badge + Close button
        Table header = new Table();
        header.left();
        String titleText = statement != null && statement.name() != null && !statement.name().isEmpty()
            ? statement.name()
            : L10n.text("logicsugar.field.dialog.title", "Edit Value");
        Label titleLbl = new Label(titleText, Styles.defaultLabel);
        titleLbl.setFontScale(0.95f);
        titleLbl.setColor(RustwrightTheme.TEXT_PRIMARY);
        titleLbl.setWrap(false);
        titleLbl.setEllipsis(true);
        header.add(titleLbl).growX().minWidth(0f).left();

        String kindText = exprMode
            ? L10n.text("logicsugar.field.kind.expr", "Expr")
            : (allowFreeText
                ? L10n.text("logicsugar.field.kind.text", "Text")
                : L10n.text("logicsugar.field.kind.value", "Value"));
        Table kindPill = new Table(RustwrightTheme.roundRect(RustwrightTheme.BG_PILL, RustwrightTheme.BORDER_CARD, 4, 1f));
        Label kindLbl = new Label(kindText, Styles.defaultLabel);
        kindLbl.setFontScale(0.72f);
        kindLbl.setColor(RustwrightTheme.ACCENT_BLUE);
        kindPill.add(kindLbl).pad(1f, 6f, 1f, 6f);
        header.add(kindPill).padLeft(6f).padRight(6f);

        header.button(Icon.cancelSmall, Styles.clearNonei, this::cancelAndClose).size(28f);
        sheet.add(header).growX().minWidth(0f).padBottom(8f).row();

        // 2. Code-editor-style Input Row
        Table inputRow = new Table();
        inputRow.setBackground(RustwrightTheme.roundRect(RustwrightTheme.BG_CANVAS, RustwrightTheme.BORDER_CARD, 6, 1f));
        inputRow.margin(2f, 8f, 2f, 4f);
        inputRow.add(inputField).growX().minWidth(40f).height(36f);
        inputRow.button(Icon.trashSmall, Styles.clearNonei, () -> {
            inputField.setText("");
            inputField.setCursorPosition(0);
            refreshState();
            keepImeAlive();
        }).size(28f).padLeft(4f);
        sheet.add(inputRow).growX().minWidth(0f).padBottom(6f).row();

        // 3. Live Validation Bar
        Table statusRow = new Table();
        statusRow.left();
        statusRow.add(statusDot).padRight(5f);
        statusRow.add(statusLabel).growX().minWidth(0f).left();
        statusRow.add(trimBtnSlot).padLeft(6f).right();
        sheet.add(statusRow).growX().minWidth(0f).height(24f).padBottom(6f).row();

        // 4. Autocomplete Badges Strip
        Table badgeWrap = new Table(RustwrightTheme.solid(RustwrightTheme.BG_STRIP));
        badgeWrap.add(badgePane).grow().minWidth(0f);
        sheet.add(badgeWrap).growX().minWidth(0f).height(42f).padBottom(10f).row();

        // 5. Action Buttons Row (Cancel / Apply)
        Table actionRow = new Table();
        actionRow.right();
        Button cancelBtn = makeActionButton(
            L10n.text("cancel", "Cancel"),
            RustwrightTheme.BG_PILL, RustwrightTheme.BORDER_CARD, RustwrightTheme.TEXT_PRIMARY,
            this::cancelAndClose
        );
        Button applyBtn = makeActionButton(
            L10n.text("ok", "Apply"),
            RustwrightTheme.BG_PILL, RustwrightTheme.ACCENT_BLUE, RustwrightTheme.TEXT_PRIMARY,
            this::applyAndClose
        );
        actionRow.add(cancelBtn).height(42f).minWidth(84f).padRight(10f);
        actionRow.add(applyBtn).height(42f).minWidth(104f);
        sheet.add(actionRow).growX().minWidth(0f).padBottom(4f);

        // Anchor sheet flush above the soft keyboard with flexible top spacer (no bottom gap under Apply)
        cont.top();
        cont.add().growY().row();
        float maxW = Core.scene != null ? Math.min(540f, Math.max(300f, Core.scene.getWidth() / Math.max(0.5f, Scl.scl(1f)) - 16f)) : 400f;
        cont.add(sheet).width(maxW).growX().maxWidth(540f).pad(8f, 8f, 0f, 8f).row();
        cont.add(imeSpacer).growX().minWidth(0f);

        // Only cancel when tapping the dimmed backdrop strictly ABOVE the sheet, so thumb-slips
        // below the Apply/Cancel buttons (into the IME margin) are never misread as Cancel.
        addCaptureListener(new InputListener(){
            @Override
            public boolean touchDown(InputEvent event, float x, float y, int pointer, KeyCode button){
                if(pointer != 0) return false;
                Element target = event != null ? event.targetActor : null;
                if(target == null || !target.isDescendantOf(sheet)){
                    if(shouldCancelForBackdropTap(event != null ? event.stageY : y, sheet)){
                        cancelAndClose();
                    }
                    if(event != null) event.stop();
                    return true;
                }
                return false;
            }
        });
    }

    private static Button makeActionButton(String text, Color bg, Color border, Color fg, Runnable action){
        Button.ButtonStyle st = new Button.ButtonStyle(Styles.cleart);
        st.up = RustwrightTheme.roundRect(bg, border, 5, 1f);
        st.over = RustwrightTheme.roundRect(bg, RustwrightTheme.ACCENT_BLUE, 5, 1f);
        st.down = RustwrightTheme.roundRect(bg, RustwrightTheme.ACCENT_BLUE, 5, 1f);
        Button btn = new Button(st);
        Label lbl = new Label(text, Styles.defaultLabel);
        lbl.setFontScale(0.84f);
        lbl.setColor(fg);
        lbl.setWrap(false);
        lbl.setAlignment(Align.center);
        btn.center();
        btn.add(lbl).center().pad(0f, 12f, 0f, 12f);
        btn.clicked(action);
        return btn;
    }

    private void focusInput(){
        inputField.setCursorPosition(inputField.getText().length());
        refreshState();
        if(Core.scene != null){
            Core.scene.setKeyboardFocus(inputField);
        }
        if(MobileImeBridge.get().isAvailable()){
            MobileImeBridge.get().begin(inputField);
        }else if(Vars.mobile && Core.input != null){
            Core.input.setOnscreenKeyboardVisible(true);
        }
    }

    private void syncIme(){
        if(MobileImeBridge.get().isAvailable() && MobileImeBridge.get().isActiveClient(inputField)){
            MobileImeBridge.get().sync(inputField);
        }
    }

    private void keepImeAlive(){
        if(closing) return;
        if(Core.scene != null && Core.scene.getKeyboardFocus() != inputField){
            Core.scene.setKeyboardFocus(inputField);
        }
        if(MobileImeBridge.get().isAvailable()){
            if(MobileImeBridge.get().isActiveClient(inputField)){
                MobileImeBridge.get().sync(inputField);
            }else{
                MobileImeBridge.get().begin(inputField);
            }
        }else if(Vars.mobile && Core.input != null){
            Core.input.setOnscreenKeyboardVisible(true);
        }
    }

    private void endIme(){
        if(MobileImeBridge.get().isAvailable()){
            MobileImeBridge.get().end(inputField);
        }else if(Vars.mobile && Core.input != null){
            Core.input.setOnscreenKeyboardVisible(false);
        }
        if(Core.scene != null && Core.scene.getKeyboardFocus() == inputField){
            Core.scene.setKeyboardFocus(null);
        }
    }

    public void applyAndClose(){
        closing = true;
        String value = lastValidation != null ? lastValidation.applyValue : inputField.getText();
        endIme();
        if(targetField != null){
            targetField.setText(value);
            targetField.setCursorPosition(value.length());
            targetField.change();
        }
        hide();
    }

    /** Returns true only when a backdrop tap lands strictly above {@code sheet}'s top edge. */
    public static boolean shouldCancelForBackdropTap(float stageY, Element sheet){
        if(sheet == null) return true;
        Vec2 top = sheet.localToStageCoordinates(new Vec2(0f, sheet.getHeight()));
        return stageY > top.y;
    }

    public void cancelAndClose(){
        closing = true;
        endIme();
        hide();
    }

    /** Exposed for headless tests and internal live updates. */
    public void refreshState(){
        String text = inputField.getText();
        int caret = inputField.getCursorPosition();

        // 1. Live validation
        lastValidation = BlockFieldValidator.validate(text, exprMode, allowFreeText, symbolIndex, statementIndex);
        Color statusColor = lastValidation.severity == BlockFieldValidator.Severity.ERROR
            ? RustwrightTheme.ERR_RED
            : (lastValidation.severity == BlockFieldValidator.Severity.WARN
                ? RustwrightTheme.WARN_AMBER : OK_GREEN);
        statusDot.setColor(statusColor);
        statusLabel.setColor(statusColor);
        statusLabel.setText(lastValidation.localizedMessage());

        trimBtnSlot.clearChildren();
        if(lastValidation.hasOuterWhitespace){
            Button trimBtn = makeActionButton(
                L10n.text("logicsugar.field.action.trim", "Trim"),
                RustwrightTheme.BG_PILL, RustwrightTheme.WARN_AMBER, RustwrightTheme.WARN_AMBER,
                () -> {
                    String trimmed = inputField.getText().trim();
                    inputField.setText(trimmed);
                    inputField.setCursorPosition(trimmed.length());
                    refreshState();
                    keepImeAlive();
                }
            );
            trimBtnSlot.add(trimBtn).height(22f);
        }

        // 2. Live autocomplete badges (forced = true so users always see valid references even when empty)
        boolean priv = canvas != null && canvas.isPrivileged();
        CaretContext ctx = CaretContext.analyze(text, caret, exprMode, true);
        if(ctx.mode != CaretContext.Mode.NONE){
            currentItems = CompletionEngine.complete(ctx, symbolIndex, statementIndex, priv, exprMode);
        }else{
            currentItems = Collections.emptyList();
        }
        rebuildBadgeRow();
    }

    private void rebuildBadgeRow(){
        badgeRow.clearChildren();
        if(currentItems.isEmpty()){
            Label empty = new Label(
                L10n.text("logicsugar.field.ac.none", "No matching symbols"),
                Styles.defaultLabel
            );
            empty.setFontScale(0.76f);
            empty.setColor(RustwrightTheme.TEXT_MUTED);
            badgeRow.add(empty).padLeft(6f);
            return;
        }
        Drawable chipBg = RustwrightTheme.roundRect(RustwrightTheme.BG_PILL, RustwrightTheme.BORDER_CARD, 5, 1f);
        Drawable chipDown = RustwrightTheme.roundRect(RustwrightTheme.BG_PILL, RustwrightTheme.ACCENT_BLUE, 5, 1f);
        for(final CompletionItem item : currentItems){
            Button.ButtonStyle st = new Button.ButtonStyle(Styles.cleart);
            st.up = chipBg;
            st.over = chipBg;
            st.down = chipDown;
            Button chip = new Button(st);
            chip.left().margin(2f, 7f, 2f, 7f);

            Label kindLbl = new Label(item.kind.badge, Styles.defaultLabel);
            kindLbl.setFontScale(0.68f);
            kindLbl.setColor(AutocompleteController.colorFor(item.kind));
            chip.add(kindLbl).padRight(5f);

            Label nameLbl = new Label(item.label, Styles.defaultLabel);
            nameLbl.setFontScale(0.78f);
            nameLbl.setColor(RustwrightTheme.TEXT_PRIMARY);
            nameLbl.setWrap(false);
            chip.add(nameLbl);

            if(item.detail != null && !item.detail.isEmpty()
                && !item.detail.equals(item.kind.badge) && !"mlog builtin".equals(item.detail)){
                Label glossLbl = new Label(item.detail, Styles.defaultLabel);
                glossLbl.setFontScale(0.68f);
                glossLbl.setColor(RustwrightTheme.TEXT_MUTED);
                glossLbl.setWrap(false);
                chip.add(glossLbl).padLeft(5f);
            }

            chip.clicked(() -> acceptCompletion(item));
            badgeRow.add(chip).height(30f).padRight(5f);
        }
        badgeRow.pack();
        badgePane.setScrollXForce(0f);
    }

    /** Inserts a tapped completion badge at the current caret and keeps IME alive. */
    public void acceptCompletion(CompletionItem item){
        if(item == null) return;
        CompletionItem.ApplyResult res = item.apply(inputField.getText(), inputField.getCursorPosition());
        inputField.setText(res.text);
        inputField.clearSelection();
        inputField.setCursorPosition(res.caret);
        refreshState();
        keepImeAlive();
    }

    @Override
    public void act(float delta){
        super.act(delta);
        updateImeInset();
    }

    private void updateImeInset(){
        if(!MobileImeBridge.get().isAvailable()) return;
        int kbPx = MobileImeBridge.get().getKeyboardHeightPx();
        float targetPad = 0f;
        if(kbPx > 0 && Core.scene != null && Core.graphics != null){
            float gh = Math.max(1f, Core.graphics.getHeight());
            targetPad = kbPx * (Core.scene.getHeight() / gh);
        }
        if(Math.abs(targetPad - lastImeBottomPad) > 1f){
            lastImeBottomPad = targetPad;
            imeSpacer.invalidateHierarchy();
            invalidateHierarchy();
        }
    }

    private boolean isTouchInsideSheet(Element related){
        if(sheet == null) return false;
        Element target = related;
        if(target == null && Core.scene != null && Core.input != null && Core.input.isTouched()){
            Vec2 stagePos = Core.scene.screenToStageCoordinates(new Vec2(Core.input.mouseX(), Core.input.mouseY()));
            target = Core.scene.hit(stagePos.x, stagePos.y, true);
        }
        if(target == null && Core.scene != null){
            target = Core.scene.getHoverElement();
        }
        return target != null && target.isDescendantOf(sheet);
    }

    // Accessors for headless regression tests
    public TextField getInputField(){ return inputField; }
    public BlockFieldValidator.ValidationResult getLastValidation(){ return lastValidation; }
    public List<CompletionItem> getCurrentItems(){ return currentItems; }

    private final class MobileFieldInput extends TextField implements MobileImeBridge.Client{
        MobileFieldInput(String initial){
            super(initial == null ? "" : initial, Styles.nodeField);
            changed(MobileBlockFieldDialog.this::refreshState);
            addListener(new FocusListener(){
                @Override
                public void keyboardFocusChanged(FocusEvent event, Element actor, boolean focused){
                    if(!focused){
                        if(!closing && isTouchInsideSheet(event != null ? event.relatedActor : null)){
                            // Mindustry's UI.update() calls setKeyboardFocus(null) on touchDown over any
                            // non-TextField element (including completion chips and controls inside the sheet).
                            // Cancelling the focus event keeps keyboardFocus on inputField and keeps IME open.
                            if(event != null) event.cancel();
                            return;
                        }
                        if(MobileImeBridge.get().isAvailable()){
                            MobileImeBridge.get().end(MobileFieldInput.this);
                        }
                    }
                }
            });
            addListener(new InputListener(){
                @Override
                public boolean touchDown(InputEvent event, float x, float y, int pointer, KeyCode button){
                    hasInputDialog = MobileImeBridge.get().isAvailable();
                    if(pointer == 0){
                        keepImeAlive();
                    }
                    return false;
                }

                @Override
                public boolean keyDown(InputEvent event, KeyCode keycode){
                    if(keycode == KeyCode.enter){
                        applyAndClose();
                        event.stop();
                        return true;
                    }
                    if(keycode == KeyCode.escape){
                        cancelAndClose();
                        event.stop();
                        return true;
                    }
                    return false;
                }
            });
        }

        @Override
        public void addInputDialog(){
            // Never spawn Arc's generic system AlertDialog inside our custom input dialog;
            // keep hasInputDialog=true when MobileImeBridge owns the soft keyboard so Arc's
            // TextFieldClickListener never calls setOnscreenKeyboardVisible on GLSurfaceView.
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
            boolean textChanged = !safe.equals(getText());
            int prevCaret = getCursorPosition();
            if(textChanged){
                setText(safe);
            }
            int len = safe.length();
            int s0 = Math.max(0, Math.min(selStart, len));
            int s1 = Math.max(0, Math.min(selEnd, len));
            if(s0 != s1) setSelection(s0, s1);
            else{ clearSelection(); setCursorPosition(s1); }
            if(textChanged || getCursorPosition() != prevCaret){
                refreshState();
            }
        }

        @Override
        public void imeAction(){
            applyAndClose();
        }
    }
}

package logicsugar.assist.ts.ui;

import arc.Core;
import arc.graphics.Color;
import arc.scene.ui.Label;
import arc.scene.ui.TextButton;
import arc.scene.ui.layout.Cell;
import arc.scene.ui.layout.Scl;
import arc.scene.ui.layout.Table;
import logicsugar.assist.L10n;
import logicsugar.assist.ts.CodeLanguage;
import mindustry.Vars;
import mindustry.gen.Icon;
import mindustry.gen.Tex;
import mindustry.graphics.Pal;
import mindustry.ui.Styles;
import mindustry.ui.dialogs.BaseDialog;

/**
 * Compact Mindustry-styled top bar mounted above the editor canvas/code stack in
 * {@code SugarLogicDialog}. Keeps mode switching, instruction budget, diagnostics badge,
 * and TS quick actions out of the bottom {@code buttons} bar so {@code BottomBarLayout}
 * and MDT coexistence stay untouched.
 *
 * <p>On mobile / narrow portrait screens, mirrors Workbench's clean 2-row header:
 * Row 1 exposes mode switcher, language pill, Undo, Redo, Find, and an overflow menu ({@code More})
 * with comfortable 34dp touch targets; Row 2 is a slim borderless status strip showing budget,
 * colored diagnostics count, and caret position.</p>
 */
public class TsTopBar extends Table{
    public interface Callbacks{
        void onSelectBlockMode();
        void onSelectCodeMode();
        void onToggleDiagnostics();
        void onFormatCode();
        void onPreviewMlog();
        void onCycleLanguage();
        default void onToggleFind(){}
        default void onToggleGuide(){}
        default void onUndo(){}
        default void onRedo(){}
        default void onAdjustLineSpacing(int deltaPercent){}
        default int getLineSpacingPercent(){ return 120; }
    }

    private final Callbacks cb;
    private final TextButton blockBtn;
    private final TextButton codeBtn;
    private final Label budgetLabel;
    private final Label blockBudgetLabel;
    private final Label caretLabel;
    private final TextButton diagBtn;
    private final TextButton langBtn;

    private Table codeTools;
    private Table blockBudgetTable;
    private Table compactStatusRow;
    private boolean codeMode = false;
    private boolean blockBudgetVisible = false;
    private boolean compactLayout = false;

    public TsTopBar(Callbacks cb){
        this.cb = cb;
        setBackground(Styles.black8);

        blockBtn = new TextButton(L10n.text("logicsugar.ts.mode.blocks", "Blocks"), Styles.flatBordert);
        blockBtn.getLabel().setWrap(false);
        blockBtn.getLabelCell().pad(0f, 8f, 0f, 8f);
        blockBtn.clicked(() -> {
            if(cb != null) cb.onSelectBlockMode();
        });
        codeBtn = new TextButton(L10n.text("logicsugar.ts.mode.code", "Code View"), Styles.flatBordert);
        codeBtn.getLabel().setWrap(false);
        codeBtn.getLabelCell().pad(0f, 8f, 0f, 8f);
        codeBtn.clicked(() -> {
            if(cb != null) cb.onSelectCodeMode();
        });

        budgetLabel = new Label("0 / 1000", Styles.outlineLabel);
        budgetLabel.setFontScale(0.84f);
        budgetLabel.setColor(Pal.heal);

        blockBudgetLabel = new Label("", Styles.outlineLabel);
        blockBudgetLabel.setFontScale(0.72f);
        blockBudgetLabel.setAlignment(arc.util.Align.right);
        blockBudgetLabel.setWrap(false);
        blockBudgetLabel.setColor(Color.lightGray);

        caretLabel = new Label("L1:1", Styles.outlineLabel);
        caretLabel.setFontScale(0.80f);
        caretLabel.setColor(Pal.lightishGray);

        diagBtn = new TextButton(L10n.text("logicsugar.ts.diag.ok", "OK"), Styles.flatBordert);
        diagBtn.name = "codeDiagBtn";
        diagBtn.getLabel().setFontScale(0.82f);
        diagBtn.getLabel().setWrap(false);
        diagBtn.getLabelCell().pad(0f, 6f, 0f, 6f);
        diagBtn.clicked(() -> {
            if(cb != null) cb.onToggleDiagnostics();
        });

        langBtn = new TextButton("TS", Styles.flatBordert);
        langBtn.name = "codeLangBtn";
        langBtn.getLabel().setFontScale(0.82f);
        langBtn.getLabel().setWrap(false);
        langBtn.getLabelCell().pad(0f, 6f, 0f, 6f);
        langBtn.getLabel().setColor(Pal.accent);
        langBtn.clicked(() -> {
            if(cb != null) cb.onCycleLanguage();
        });

        compactLayout = shouldUseCompact();
        rebuildLayout();
        setCodeMode(false);
    }

    private boolean shouldUseCompact(){
        if(Core.scene != null){
            return Core.scene.getWidth() < Scl.scl(660f);
        }
        return Vars.mobile;
    }

    private void openMobileMoreMenu(){
        if(cb == null) return;
        BaseDialog menu = new BaseDialog(L10n.text("logicsugar.ts.mode.code", "Code View"));
        menu.cont.defaults().size(240f, 48f).pad(4f);
        menu.cont.button(L10n.text("logicsugar.ts.guide.btn", "Guide"), Icon.bookSmall, Styles.flatBordert, () -> {
            menu.hide();
            cb.onToggleGuide();
        }).get().getLabel().setWrap(false);
        menu.cont.row();
        menu.cont.button(L10n.text("logicsugar.ts.action.format", "Format"), Icon.editSmall, Styles.flatBordert, () -> {
            menu.hide();
            cb.onFormatCode();
        }).get().getLabel().setWrap(false);
        menu.cont.row();
        menu.cont.button(L10n.text("logicsugar.ts.action.mlog", "mlog"), Icon.eyeSmall, Styles.flatBordert, () -> {
            menu.hide();
            cb.onPreviewMlog();
        }).get().getLabel().setWrap(false);
        menu.cont.row();
        menu.cont.table(Styles.black6, sp -> {
            sp.left().margin(4f, 8f, 4f, 8f);
            Label title = new Label(L10n.text("logicsugar.ts.lineSpacing", "Line Spacing"), Styles.defaultLabel);
            title.setFontScale(0.88f);
            sp.add(title).left().growX().padRight(6f);
            Label valLbl = new Label(cb.getLineSpacingPercent() + "%", Styles.outlineLabel);
            valLbl.setColor(Pal.accent);
            sp.button("-", Styles.flatBordert, () -> {
                cb.onAdjustLineSpacing(-10);
                valLbl.setText(cb.getLineSpacingPercent() + "%");
            }).size(36f, 34f).padRight(6f);
            sp.add(valLbl).minWidth(48f).center().padRight(6f);
            sp.button("+", Styles.flatBordert, () -> {
                cb.onAdjustLineSpacing(10);
                valLbl.setText(cb.getLineSpacingPercent() + "%");
            }).size(36f, 34f);
        }).size(240f, 46f).pad(4f).row();
        CodeTextArea.buildBlockGuideColorRow(menu.cont, false);
        menu.addCloseButton();
        menu.show();
    }

    private void rebuildLayout(){
        clearChildren();
        codeTools = new Table();
        codeTools.left();
        blockBudgetTable = new Table();
        blockBudgetTable.right();
        blockBudgetTable.add(blockBudgetLabel).right().minWidth(0f);
        compactStatusRow = null;

        if(compactLayout){
            left().margin(2f, 6f, 0f, 6f);
            blockBtn.getLabel().setFontScale(0.80f);
            codeBtn.getLabel().setFontScale(0.80f);
            budgetLabel.setFontScale(0.78f);
            diagBtn.setStyle(Styles.cleart);
            diagBtn.getLabel().setFontScale(0.80f);
            langBtn.getLabel().setFontScale(0.78f);
            caretLabel.setFontScale(0.78f);

            // Row 1: [Blocks] [Code] [TS] <spacer> [Undo] [Redo] [Find] [More]
            table(row1 -> {
                row1.left();
                row1.add(blockBtn).height(32f).padRight(4f);
                row1.add(codeBtn).height(32f).padRight(5f);

                codeTools.add(langBtn).height(30f).padRight(4f);
                codeTools.add().growX();
                codeTools.button(Icon.left, Styles.clearNonei, () -> {
                    if(cb != null) cb.onUndo();
                }).size(34f).padRight(1f).name("codeUndoBtn");
                codeTools.button(Icon.rightOpen, Styles.clearNonei, () -> {
                    if(cb != null) cb.onRedo();
                }).size(34f).padRight(1f).name("codeRedoBtn");
                codeTools.button(Icon.zoomSmall, Styles.clearNonei, () -> {
                    if(cb != null) cb.onToggleFind();
                }).size(34f).padRight(1f);
                codeTools.button(Icon.list, Styles.clearNonei, this::openMobileMoreMenu).size(34f);

                blockBudgetLabel.setFontScale(0.70f);
                row1.stack(codeTools, blockBudgetTable).growX().minWidth(0f);
            }).growX().minWidth(0f).padBottom(2f).row();

            // Row 2 (slim borderless status strip, code mode only): [0 / 1000]  [1警告]  <spacer>  [L12:2]
            compactStatusRow = new Table();
            compactStatusRow.left().margin(0f, 2f, 2f, 2f);
            compactStatusRow.add(budgetLabel).padRight(10f);
            compactStatusRow.add(diagBtn).height(22f).padRight(8f);
            compactStatusRow.add().growX();
            compactStatusRow.add(caretLabel).right();
            add(compactStatusRow).growX().minWidth(0f).row();

            image(Tex.whiteui).color(Pal.gray).height(1f).growX();
        }else{
            left().margin(4f, 8f, 4f, 8f);
            blockBtn.getLabel().setFontScale(0.92f);
            codeBtn.getLabel().setFontScale(0.92f);
            budgetLabel.setFontScale(0.86f);
            diagBtn.setStyle(Styles.flatBordert);
            diagBtn.getLabel().setFontScale(0.82f);
            langBtn.getLabel().setFontScale(0.82f);
            caretLabel.setFontScale(0.82f);

            float btnW = 108f;
            add(blockBtn).size(btnW, 34f).padRight(4f);
            add(codeBtn).size(btnW, 34f).padRight(10f);

            codeTools.add(langBtn).height(32f).minWidth(64f).padRight(8f);
            codeTools.add(budgetLabel).padRight(10f);
            codeTools.add(diagBtn).height(32f).minWidth(100f).padRight(10f);
            codeTools.add(caretLabel).padRight(10f);
            codeTools.add().growX();

            if(Vars.mobile){
                codeTools.button(Icon.left, Styles.clearNonei, () -> {
                    if(cb != null) cb.onUndo();
                }).size(34f).padRight(2f).name("codeUndoBtn");
                codeTools.button(Icon.rightOpen, Styles.clearNonei, () -> {
                    if(cb != null) cb.onRedo();
                }).size(34f).padRight(2f).name("codeRedoBtn");
                codeTools.button(Icon.zoomSmall, Styles.clearNonei, () -> {
                    if(cb != null) cb.onToggleFind();
                }).size(34f).padRight(2f);
                codeTools.button(Icon.bookSmall, Styles.clearNonei, () -> {
                    if(cb != null) cb.onToggleGuide();
                }).size(34f).padRight(2f);
                codeTools.button(Icon.editSmall, Styles.clearNonei, () -> {
                    if(cb != null) cb.onFormatCode();
                }).size(34f).padRight(2f).name("codeFormatBtn");
                codeTools.button(Icon.eyeSmall, Styles.clearNonei, () -> {
                    if(cb != null) cb.onPreviewMlog();
                }).size(34f);
            }else{
                codeTools.button(Icon.zoomSmall, Styles.flati, () -> {
                    if(cb != null) cb.onToggleFind();
                }).size(34f, 32f).padRight(4f);
                arc.scene.ui.TextButton guideBtn = codeTools.button(L10n.text("logicsugar.ts.guide.btn", "Guide"), Icon.bookSmall, Styles.flatBordert, () -> {
                    if(cb != null) cb.onToggleGuide();
                }).height(32f).minWidth(96f).padRight(4f).get();
                guideBtn.getLabel().setWrap(false);
                guideBtn.getLabelCell().padLeft(4f).padRight(6f);
                arc.scene.ui.TextButton formatBtn = codeTools.button(L10n.text("logicsugar.ts.action.format", "Format"), Icon.editSmall, Styles.flatBordert, () -> {
                    if(cb != null) cb.onFormatCode();
                }).height(32f).minWidth(108f).padRight(4f).get();
                formatBtn.getLabel().setWrap(false);
                formatBtn.getLabelCell().padLeft(4f).padRight(6f);
                arc.scene.ui.TextButton mlogBtn = codeTools.button(L10n.text("logicsugar.ts.action.mlog", "mlog"), Icon.eyeSmall, Styles.flatBordert, () -> {
                    if(cb != null) cb.onPreviewMlog();
                }).height(32f).minWidth(104f).padRight(4f).get();
                mlogBtn.getLabel().setWrap(false);
                mlogBtn.getLabelCell().padLeft(4f).padRight(6f);
                codeTools.button(Icon.list, Styles.flati, this::openMobileMoreMenu).size(34f, 32f);
            }

            blockBudgetLabel.setFontScale(0.78f);
            stack(codeTools, blockBudgetTable).growX().minWidth(0f);
            row();
            image(Tex.whiteui).color(Pal.gray).height(2f).growX().colspan(3);
        }

        applyCodeModeVisibility();
        invalidateHierarchy();
    }

    @Override
    public void act(float delta){
        super.act(delta);
        boolean wantCompact = shouldUseCompact();
        if(wantCompact != compactLayout){
            compactLayout = wantCompact;
            rebuildLayout();
        }
    }

    private void applyCodeModeVisibility(){
        blockBtn.setColor(codeMode ? Color.lightGray : Pal.accent);
        codeBtn.setColor(codeMode ? Pal.accent : Color.lightGray);
        blockBtn.getLabel().setColor(codeMode ? Color.lightGray : Pal.accent);
        codeBtn.getLabel().setColor(codeMode ? Pal.accent : Color.lightGray);
        if(codeTools != null) codeTools.visible = codeMode;
        if(blockBudgetTable != null) blockBudgetTable.visible = !codeMode && blockBudgetVisible;
        if(compactStatusRow != null){
            compactStatusRow.visible = codeMode;
            Cell<?> cell = getCell(compactStatusRow);
            if(cell != null){
                cell.height(codeMode ? 24f : 0f);
                invalidateHierarchy();
            }
        }
    }

    public void setCodeMode(boolean isCode){
        this.codeMode = isCode;
        applyCodeModeVisibility();
    }

    public boolean isCodeMode(){
        return codeMode;
    }

    public void updateBudget(int count, int limit, boolean over){
        if(count < 0){
            budgetLabel.setText("? / " + limit);
            budgetLabel.setColor(Pal.gray);
            return;
        }
        budgetLabel.setText(count + " / " + limit);
        if(over){
            budgetLabel.setColor(Pal.remove);
        }else if(count >= limit * 0.85f){
            budgetLabel.setColor(Pal.accent);
        }else{
            budgetLabel.setColor(Pal.heal);
        }
    }

    public void updateDiagnostics(int errors, int warnings){
        if(errors > 0){
            diagBtn.setText(L10n.text("logicsugar.ts.diag.badge_err", "{0}E {1}W", errors, warnings));
            diagBtn.getLabel().setColor(Pal.remove);
        }else if(warnings > 0){
            diagBtn.setText(L10n.text("logicsugar.ts.diag.badge_warn", "{0}W", warnings));
            diagBtn.getLabel().setColor(Pal.accent);
        }else{
            diagBtn.setText(L10n.text("logicsugar.ts.diag.ok", "OK"));
            diagBtn.getLabel().setColor(Pal.heal);
        }
    }

    public void updateCaret(int line, int col){
        caretLabel.setText(line + ":" + col);
    }

    public void updateLanguage(CodeLanguage lang){
        if(langBtn != null && lang != null){
            langBtn.setText(lang.displayName);
        }
    }

    /** Updates the Block Mode instruction & storage readout shown in the top-right corner on compact/narrow screens. */
    public void updateBlockBudget(String text, Color color){
        if(blockBudgetLabel == null) return;
        blockBudgetLabel.setText(text == null ? "" : text);
        if(color != null) blockBudgetLabel.setColor(color);
    }

    /** Controls whether the top-right Block Mode readout is shown (enabled when the bottom bar uses compact 2-row layout). */
    public void setBlockBudgetVisible(boolean visible){
        this.blockBudgetVisible = visible;
        if(blockBudgetTable != null) blockBudgetTable.visible = !codeMode && blockBudgetVisible;
    }
}

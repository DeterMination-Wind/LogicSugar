package logicsugar.assist.ts.ui;

import arc.Core;
import arc.graphics.Color;
import arc.scene.ui.Label;
import arc.scene.ui.TextButton;
import arc.scene.ui.layout.Scl;
import arc.scene.ui.layout.Table;
import logicsugar.assist.L10n;
import logicsugar.assist.ts.CodeLanguage;
import mindustry.Vars;
import mindustry.gen.Icon;
import mindustry.gen.Tex;
import mindustry.graphics.Pal;
import mindustry.ui.Styles;

/**
 * Compact Mindustry-styled top bar mounted above the editor canvas/code stack in
 * {@code SugarLogicDialog}. Keeps mode switching, instruction budget, diagnostics badge,
 * and TS quick actions out of the bottom {@code buttons} bar so {@code BottomBarLayout}
 * and MDT coexistence stay untouched.
 *
 * <p>Uses a responsive 2-row compact layout on mobile / narrow screens so buttons never wrap
 * onto two lines or push the dialog wider than the viewport.</p>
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
    }

    private final Callbacks cb;
    private final TextButton blockBtn;
    private final TextButton codeBtn;
    private final Label budgetLabel;
    private final Label caretLabel;
    private final TextButton diagBtn;
    private final TextButton langBtn;

    private Table codeTools;
    private Table compactStatusRow;
    private boolean codeMode = false;
    private boolean compactLayout = false;

    public TsTopBar(Callbacks cb){
        this.cb = cb;
        setBackground(Styles.black8);

        // Mode switcher: [Blocks | TS Code]
        blockBtn = new TextButton(L10n.text("logicsugar.ts.mode.blocks", "Blocks"), Styles.flatBordert);
        blockBtn.getLabel().setWrap(false);
        blockBtn.clicked(() -> {
            if(cb != null) cb.onSelectBlockMode();
        });
        codeBtn = new TextButton(L10n.text("logicsugar.ts.mode.code", "Code View"), Styles.flatBordert);
        codeBtn.getLabel().setWrap(false);
        codeBtn.clicked(() -> {
            if(cb != null) cb.onSelectCodeMode();
        });

        budgetLabel = new Label("0 / 1000", Styles.outlineLabel);
        budgetLabel.setFontScale(0.84f);
        budgetLabel.setColor(Pal.heal);

        caretLabel = new Label("L1:1", Styles.outlineLabel);
        caretLabel.setFontScale(0.80f);
        caretLabel.setColor(Pal.lightishGray);

        diagBtn = new TextButton(L10n.text("logicsugar.ts.diag.ok", "OK"), Styles.flatBordert);
        diagBtn.getLabel().setFontScale(0.82f);
        diagBtn.getLabel().setWrap(false);
        diagBtn.clicked(() -> {
            if(cb != null) cb.onToggleDiagnostics();
        });

        langBtn = new TextButton("TS", Styles.flatBordert);
        langBtn.getLabel().setFontScale(0.82f);
        langBtn.getLabel().setWrap(false);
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

    private void rebuildLayout(){
        clearChildren();
        codeTools = new Table();
        codeTools.left();
        compactStatusRow = null;

        if(compactLayout){
            left().margin(3f, 6f, 0f, 6f);
            blockBtn.getLabel().setFontScale(0.82f);
            codeBtn.getLabel().setFontScale(0.82f);
            budgetLabel.setFontScale(0.80f);
            diagBtn.getLabel().setFontScale(0.78f);
            langBtn.getLabel().setFontScale(0.78f);

            // Row 1: [Blocks] [Code] [Lang] <spacer> [Find] [Guide] [Format] [mlog]
            table(row1 -> {
                row1.left();
                row1.add(blockBtn).height(30f).padLeft(2f).padRight(4f).minWidth(64f);
                row1.add(codeBtn).height(30f).padRight(6f).minWidth(64f);

                codeTools.add(langBtn).height(28f).minWidth(42f).padRight(4f);
                codeTools.add().growX();
                codeTools.button(Icon.zoomSmall, Styles.clearNonei, () -> {
                    if(cb != null) cb.onToggleFind();
                }).size(30f).padRight(1f);
                codeTools.button(Icon.bookSmall, Styles.clearNonei, () -> {
                    if(cb != null) cb.onToggleGuide();
                }).size(30f).padRight(1f);
                codeTools.button(Icon.editSmall, Styles.clearNonei, () -> {
                    if(cb != null) cb.onFormatCode();
                }).size(30f).padRight(1f);
                codeTools.button(Icon.eyeSmall, Styles.clearNonei, () -> {
                    if(cb != null) cb.onPreviewMlog();
                }).size(30f);

                row1.add(codeTools).growX().minWidth(0f);
            }).growX().minWidth(0f).padBottom(3f).row();

            // Row 2 (code mode only): [0 / 1000] [1警告] <spacer> [L1:1]
            compactStatusRow = new Table();
            compactStatusRow.left().margin(0f, 2f, 3f, 2f);
            compactStatusRow.add(budgetLabel).padRight(8f);
            compactStatusRow.add(diagBtn).height(26f).minWidth(64f).padRight(8f);
            compactStatusRow.add().growX();
            compactStatusRow.add(caretLabel).right();
            add(compactStatusRow).growX().minWidth(0f).row();

            image(Tex.whiteui).color(Pal.gray).height(2f).growX();
        }else{
            left().margin(4f, 8f, 4f, 8f);
            blockBtn.getLabel().setFontScale(0.92f);
            codeBtn.getLabel().setFontScale(0.92f);
            budgetLabel.setFontScale(0.86f);
            diagBtn.getLabel().setFontScale(0.82f);
            langBtn.getLabel().setFontScale(0.82f);

            float btnW = 108f;
            add(blockBtn).size(btnW, 34f).padRight(4f);
            add(codeBtn).size(btnW, 34f).padRight(10f);

            codeTools.add(langBtn).height(32f).minWidth(64f).padRight(8f);
            codeTools.add(budgetLabel).padRight(10f);
            codeTools.add(diagBtn).height(32f).minWidth(100f).padRight(10f);
            codeTools.add(caretLabel).padRight(10f);
            codeTools.add().growX();

            if(Vars.mobile){
                codeTools.button(Icon.zoomSmall, Styles.clearNonei, () -> {
                    if(cb != null) cb.onToggleFind();
                }).size(34f).padRight(2f);
                codeTools.button(Icon.bookSmall, Styles.clearNonei, () -> {
                    if(cb != null) cb.onToggleGuide();
                }).size(34f).padRight(2f);
                codeTools.button(Icon.editSmall, Styles.clearNonei, () -> {
                    if(cb != null) cb.onFormatCode();
                }).size(34f).padRight(2f);
                codeTools.button(Icon.eyeSmall, Styles.clearNonei, () -> {
                    if(cb != null) cb.onPreviewMlog();
                }).size(34f);
            }else{
                codeTools.button(Icon.zoomSmall, Styles.flati, () -> {
                    if(cb != null) cb.onToggleFind();
                }).size(34f, 32f).padRight(4f);
                codeTools.button(L10n.text("logicsugar.ts.guide.btn", "Guide"), Icon.bookSmall, Styles.flatBordert, () -> {
                    if(cb != null) cb.onToggleGuide();
                }).height(32f).minWidth(82f).padRight(4f);
                codeTools.button(L10n.text("logicsugar.ts.action.format", "Format"), Icon.editSmall, Styles.flatBordert, () -> {
                    if(cb != null) cb.onFormatCode();
                }).height(32f).minWidth(92f).padRight(4f);
                codeTools.button(L10n.text("logicsugar.ts.action.mlog", "mlog"), Icon.eyeSmall, Styles.flatBordert, () -> {
                    if(cb != null) cb.onPreviewMlog();
                }).height(32f).minWidth(84f);
            }

            add(codeTools).growX().minWidth(0f);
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
        if(compactStatusRow != null){
            compactStatusRow.visible = codeMode;
            // Collapse Row 2 height to 0 when in block mode so it doesn't waste vertical space.
            arc.scene.ui.layout.Cell<?> cell = getCell(compactStatusRow);
            if(cell != null){
                cell.height(codeMode ? 29f : 0f);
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
        caretLabel.setText("L" + line + ":" + col);
    }

    public void updateLanguage(CodeLanguage lang){
        if(langBtn != null && lang != null){
            langBtn.setText(lang.displayName);
        }
    }
}

package logicsugar.assist.ts.ui;

import arc.graphics.Color;
import arc.scene.ui.Label;
import arc.scene.ui.TextButton;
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

    private final TextButton blockBtn;
    private final TextButton codeBtn;
    private final Table codeTools;
    private final Label budgetLabel;
    private final Label caretLabel;
    private final TextButton diagBtn;
    private final TextButton langBtn;

    private boolean codeMode = false;

    public TsTopBar(Callbacks cb){
        setBackground(Styles.black8);
        left().margin(4f, 8f, 4f, 8f);

        // Mode switcher: [Blocks | TS Code]
        blockBtn = new TextButton(L10n.text("logicsugar.ts.mode.blocks", "Blocks"), Styles.flatBordert);
        blockBtn.clicked(() -> {
            if(cb != null) cb.onSelectBlockMode();
        });
        codeBtn = new TextButton(L10n.text("logicsugar.ts.mode.code", "Code View"), Styles.flatBordert);
        codeBtn.clicked(() -> {
            if(cb != null) cb.onSelectCodeMode();
        });

        float btnW = Vars.mobile ? 88f : 108f;
        add(blockBtn).size(btnW, 34f).padRight(4f);
        add(codeBtn).size(btnW, 34f).padRight(10f);

        // Code-mode-only status & quick action strip
        codeTools = new Table();
        codeTools.left();

        budgetLabel = new Label("0 / 1000", Styles.outlineLabel);
        budgetLabel.setFontScale(0.86f);
        budgetLabel.setColor(Pal.heal);

        caretLabel = new Label("L1:1", Styles.outlineLabel);
        caretLabel.setFontScale(0.82f);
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
        langBtn.clicked(() -> { if(cb != null) cb.onCycleLanguage(); });
        codeTools.add(langBtn).height(32f).minWidth(64f).padRight(8f);
        codeTools.add(budgetLabel).padRight(10f);
        codeTools.add(diagBtn).height(32f).minWidth(100f).padRight(10f);
        if(!Vars.mobile){
            codeTools.add(caretLabel).padRight(10f);
        }

        // Right-aligned quick actions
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

        add(codeTools).growX();
        row();
        image(Tex.whiteui).color(Pal.gray).height(2f).growX().colspan(3);

        setCodeMode(false);
    }

    public void setCodeMode(boolean isCode){
        this.codeMode = isCode;
        blockBtn.setColor(isCode ? Color.lightGray : Pal.accent);
        codeBtn.setColor(isCode ? Pal.accent : Color.lightGray);
        blockBtn.getLabel().setColor(isCode ? Color.lightGray : Pal.accent);
        codeBtn.getLabel().setColor(isCode ? Pal.accent : Color.lightGray);
        codeTools.visible = isCode;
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

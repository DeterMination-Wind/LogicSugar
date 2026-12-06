package logicsugar.assist.ts.ui;

import arc.func.Cons;
import arc.graphics.Color;
import arc.scene.ui.Label;
import arc.scene.ui.ScrollPane;
import arc.scene.ui.layout.Table;
import logicsugar.assist.L10n;
import logicsugar.assist.ts.TsDiagnostic;
import mindustry.Vars;
import mindustry.gen.Icon;
import mindustry.gen.Tex;
import mindustry.graphics.Pal;
import mindustry.ui.Styles;

import java.util.Collections;
import java.util.List;

/**
 * Collapsible Mindustry-styled bottom diagnostics ("Problems") drawer.
 * Shows a compact 1-row clickable bar when collapsed (never blocking the mobile
 * selection action bar) and expands into a scrollable list when tapped.
 */
public class TsDiagnosticsPanel extends Table{
    private final Table rows = new Table();
    private final Table bodySlot = new Table();
    private final ScrollPane bodyPane;
    private final Label headerLabel;
    private final Label toggleLabel;
    private final Cons<TsDiagnostic> onJump;
    private Runnable onLayoutChanged;
    private boolean expanded = false;
    private List<TsDiagnostic> current = Collections.emptyList();

    public TsDiagnosticsPanel(Cons<TsDiagnostic> onJump){
        this.onJump = onJump;
        setBackground(Styles.black8);

        image(Tex.whiteui).color(Pal.gray).height(2f).growX().row();

        headerLabel = new Label("", Styles.defaultLabel);
        headerLabel.setFontScale(0.84f);
        headerLabel.setEllipsis(true);

        toggleLabel = new Label("", Styles.outlineLabel);
        toggleLabel.setFontScale(0.78f);
        toggleLabel.setColor(Pal.lightishGray);

        // Entire header strip is clickable to expand/collapse like the mobile quick bar
        button(h -> {
            h.left().margin(2f, 8f, 2f, 8f);
            h.add(headerLabel).left().minWidth(0f).growX().padRight(6f);
            h.add(toggleLabel).right();
        }, Styles.cleart, this::toggle).growX().minWidth(0f).height(Vars.mobile ? 28f : 26f).row();

        bodyPane = new ScrollPane(rows, Styles.smallPane);
        bodyPane.setFadeScrollBars(false);
        bodyPane.setScrollingDisabled(true, false);

        add(bodySlot).growX().minWidth(0f);
        rebuildBodyVisibility();
    }

    public void setOnLayoutChanged(Runnable onLayoutChanged){
        this.onLayoutChanged = onLayoutChanged;
    }

    public boolean isExpanded(){
        return expanded;
    }

    public boolean hasIssues(){
        return !current.isEmpty();
    }

    public void setExpanded(boolean expanded){
        if(this.expanded == expanded){
            updateToggleText();
            return;
        }
        this.expanded = expanded;
        rebuildBodyVisibility();
        invalidateHierarchy();
        if(onLayoutChanged != null) onLayoutChanged.run();
    }

    public void toggle(){
        setExpanded(!expanded);
    }

    private void updateToggleText(){
        toggleLabel.setText(expanded
            ? L10n.text("logicsugar.ts.problems.collapse", "v Hide")
            : L10n.text("logicsugar.ts.problems.expand", "^ Show"));
    }

    private void rebuildBodyVisibility(){
        bodySlot.clearChildren();
        updateToggleText();
        if(expanded){
            bodySlot.add(bodyPane).growX().minWidth(0f).maxHeight(Vars.mobile ? 150f : 180f);
        }
    }

    public void setDiagnostics(List<TsDiagnostic> list){
        setDiagnostics(list, null);
    }

    public void setDiagnostics(List<TsDiagnostic> list, String sourceCode){
        this.current = list == null ? Collections.emptyList() : list;
        int errs = 0, warns = 0;
        for(TsDiagnostic d : current){
            if(d.severity == TsDiagnostic.Severity.ERROR) errs++;
            else if(d.severity == TsDiagnostic.Severity.WARNING) warns++;
        }
        headerLabel.setText(L10n.text("logicsugar.ts.problems.header",
            "Problems: {0} error(s), {1} warning(s)", errs, warns));
        headerLabel.setColor(errs > 0 ? Pal.remove : (warns > 0 ? Pal.accent : Pal.heal));

        rows.clearChildren();
        rows.top().left();
        if(current.isEmpty()){
            if(expanded){
                expanded = false;
                rebuildBodyVisibility();
            }
            Label ok = new Label(L10n.text("logicsugar.ts.problems.none", "No syntax or semantic issues."), Styles.defaultLabel);
            ok.setColor(Pal.heal);
            ok.setFontScale(0.85f);
            rows.add(ok).left().pad(6f, 10f, 6f, 10f).row();
            if(onLayoutChanged != null) onLayoutChanged.run();
            return;
        }
        for(TsDiagnostic d : current){
            Color col = d.severity == TsDiagnostic.Severity.ERROR ? Pal.remove
                : (d.severity == TsDiagnostic.Severity.WARNING ? Pal.accent : Pal.lightishGray);
            String sevTag = d.severity == TsDiagnostic.Severity.ERROR ? "error"
                : (d.severity == TsDiagnostic.Severity.WARNING ? "warn" : "info");
            String locText = L10n.text("logicsugar.ts.diag.loc", "line {0}, col {1}", d.line, d.column);
            String codeTag = (d.code == null || d.code.isEmpty()) ? "" : (" [[" + d.code.replace("[", "[[") + "]");
            String snippet = d.formatCaretSnippet(sourceCode);

            rows.button(b -> {
                b.left().top().margin(5f, 8f, 5f, 8f);
                b.table(head -> {
                    head.left();
                    head.image(d.severity == TsDiagnostic.Severity.ERROR ? Icon.cancelSmall : Icon.warningSmall)
                        .color(col).size(14f).padRight(5f);
                    Label sevLbl = new Label(sevTag + codeTag, Styles.outlineLabel);
                    sevLbl.setColor(col);
                    sevLbl.setFontScale(0.76f);
                    sevLbl.setEllipsis(true);
                    head.add(sevLbl).left().minWidth(0f).growX().padRight(6f);
                    Label loc = new Label(locText, Styles.outlineLabel);
                    loc.setColor(Pal.accent);
                    loc.setFontScale(0.76f);
                    loc.setWrap(false);
                    head.add(loc).right();
                }).left().growX().minWidth(0f).row();

                Label msg = new Label(d.message == null ? "" : d.message.replace("[", "[["), Styles.defaultLabel);
                msg.setColor(Color.white);
                msg.setFontScale(0.84f);
                msg.setWrap(true);
                b.add(msg).left().growX().minWidth(0f).padTop(2f).row();

                if(!snippet.isEmpty()){
                    String[] snipLines = snippet.split("\n", -1);
                    if(snipLines.length >= 1){
                        Label codeLbl = new Label(snipLines[0].replace("[", "[["), Styles.defaultLabel);
                        codeLbl.setColor(Pal.lightishGray);
                        codeLbl.setFontScale(0.76f);
                        codeLbl.setWrap(false);
                        codeLbl.setEllipsis(true);
                        b.add(codeLbl).left().growX().minWidth(0f).padTop(2f).row();
                    }
                    if(snipLines.length >= 2){
                        Label caretLbl = new Label(snipLines[1].replace("[", "[["), Styles.defaultLabel);
                        caretLbl.setColor(col);
                        caretLbl.setFontScale(0.76f);
                        caretLbl.setWrap(false);
                        caretLbl.setEllipsis(true);
                        b.add(caretLbl).left().growX().minWidth(0f);
                    }
                }
            }, Styles.cleart, () -> {
                if(Vars.mobile) setExpanded(false);
                if(onJump != null) onJump.get(d);
            }).growX().minWidth(0f).padBottom(2f).row();
            rows.image(Tex.whiteui).color(RustwrightTheme.DIVIDER).height(1f).growX().row();
        }
        if(onLayoutChanged != null) onLayoutChanged.run();
    }
}

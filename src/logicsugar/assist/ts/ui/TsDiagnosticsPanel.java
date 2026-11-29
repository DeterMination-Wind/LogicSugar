package logicsugar.assist.ts.ui;

import arc.func.Cons;
import arc.graphics.Color;
import arc.scene.ui.Label;
import arc.scene.ui.ScrollPane;
import arc.scene.ui.layout.Table;
import logicsugar.assist.L10n;
import logicsugar.assist.ts.TsDiagnostic;
import mindustry.gen.Icon;
import mindustry.gen.Tex;
import mindustry.graphics.Pal;
import mindustry.ui.Styles;

import java.util.Collections;
import java.util.List;

/**
 * Collapsible Mindustry-styled bottom diagnostics ("Problems") panel.
 * Clicking any row jumps to and highlights the offending line/column in {@link CodeTextArea}.
 */
public class TsDiagnosticsPanel extends Table{
    private final Table rows = new Table();
    private final Label headerLabel;
    private final Cons<TsDiagnostic> onJump;
    private boolean expanded = false;
    private List<TsDiagnostic> current = Collections.emptyList();

    public TsDiagnosticsPanel(Cons<TsDiagnostic> onJump){
        this.onJump = onJump;
        setBackground(Styles.black8);

        image(Tex.whiteui).color(Pal.gray).height(2f).growX().row();

        headerLabel = new Label("", Styles.defaultLabel);
        headerLabel.setFontScale(0.85f);

        table(Styles.black9, h -> {
            h.left().margin(2f, 8f, 2f, 8f);
            h.add(headerLabel).left().growX();
            h.button(Icon.cancelSmall, Styles.clearNonei, () -> setExpanded(false)).size(24f).right();
        }).growX().height(26f).row();

        ScrollPane pane = new ScrollPane(rows, Styles.smallPane);
        pane.setFadeScrollBars(false);
        pane.setScrollingDisabled(true, false);
        add(pane).growX().maxHeight(120f);

        visible = false;
    }

    public boolean isExpanded(){
        return expanded;
    }

    public void setExpanded(boolean expanded){
        this.expanded = expanded;
        this.visible = expanded;
        invalidateHierarchy();
    }

    public void toggle(){
        setExpanded(!expanded);
    }

    public void setDiagnostics(List<TsDiagnostic> list){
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
            Label ok = new Label(L10n.text("logicsugar.ts.problems.none", "No syntax or semantic issues."), Styles.defaultLabel);
            ok.setColor(Pal.heal);
            ok.setFontScale(0.85f);
            rows.add(ok).left().pad(6f, 10f, 6f, 10f).row();
            return;
        }
        for(TsDiagnostic d : current){
            Color col = d.severity == TsDiagnostic.Severity.ERROR ? Pal.remove
                : (d.severity == TsDiagnostic.Severity.WARNING ? Pal.accent : Pal.lightishGray);
            rows.button(b -> {
                b.left().margin(2f, 8f, 2f, 8f);
                b.image(d.severity == TsDiagnostic.Severity.ERROR ? Icon.cancelSmall : Icon.warningSmall)
                    .color(col).size(14f).padRight(6f);
                Label loc = new Label("L" + d.line + ":" + d.column, Styles.outlineLabel);
                loc.setColor(Pal.accent);
                loc.setFontScale(0.8f);
                b.add(loc).width(56f).left().padRight(6f);
                Label msg = new Label(d.message == null ? "" : d.message.replace("[", "[["), Styles.defaultLabel);
                msg.setColor(Color.white);
                msg.setFontScale(0.85f);
                msg.setEllipsis(true);
                b.add(msg).left().growX().minWidth(0f);
            }, Styles.cleart, () -> {
                if(onJump != null) onJump.get(d);
            }).growX().height(26f).row();
        }
    }
}

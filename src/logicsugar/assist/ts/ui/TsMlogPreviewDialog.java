package logicsugar.assist.ts.ui;

import arc.Core;
import arc.scene.ui.Label;
import arc.scene.ui.ScrollPane;
import arc.scene.ui.layout.Table;
import logicsugar.assist.L10n;
import mindustry.gen.Icon;
import mindustry.graphics.Pal;
import mindustry.ui.Styles;
import mindustry.ui.dialogs.BaseDialog;

/**
 * Mindustry-styled modal dialog showing the compiled vanilla-compatible mlog output
 * produced from the current TypeScript program.
 */
public class TsMlogPreviewDialog extends BaseDialog{
    public TsMlogPreviewDialog(String compiledMlog, int instructionCount, int limit){
        super(L10n.text("logicsugar.ts.preview.title", "Compiled Vanilla mlog Preview"));
        addCloseButton();

        String text = compiledMlog == null ? "" : compiledMlog;
        buttons.button(L10n.text("logicsugar.ts.preview.copy", "Copy mlog"), Icon.copy, () -> {
            Core.app.setClipboardText(text);
            if(mindustry.Vars.ui != null) mindustry.Vars.ui.showInfoFade("@logicsugar.copied");
        }).size(190f, 64f);

        cont.top().left().margin(8f);
        Label info = new Label(L10n.text("logicsugar.ts.preview.count",
            "Instructions: {0} / {1}", Math.max(0, instructionCount), limit), Styles.outlineLabel);
        info.setColor(instructionCount > limit ? Pal.remove : Pal.heal);
        cont.add(info).left().padBottom(6f).row();

        Table body = new Table(Styles.black8);
        body.top().left().margin(8f);
        Label codeLabel = new Label(text.isEmpty() ? L10n.text("logicsugar.ts.preview.empty", "(empty)") : text.replace("[", "[["), Styles.defaultLabel);
        codeLabel.setWrap(false);
        body.add(codeLabel).top().left();

        ScrollPane pane = new ScrollPane(body, Styles.smallPane);
        pane.setFadeScrollBars(false);
        cont.add(pane).grow().minWidth(320f).minHeight(260f);
    }
}

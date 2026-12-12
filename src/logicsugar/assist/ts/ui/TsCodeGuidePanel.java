package logicsugar.assist.ts.ui;

import arc.Core;
import arc.func.Cons;
import arc.scene.ui.Label;
import arc.scene.ui.ScrollPane;
import arc.scene.ui.layout.Table;
import arc.util.Align;
import logicsugar.assist.ts.CodeLanguage;
import logicsugar.assist.ts.TsCodeGuideCatalog;
import logicsugar.assist.tutorial.TutorialCatalog;
import mindustry.Vars;
import mindustry.gen.Icon;
import mindustry.graphics.Pal;
import mindustry.ui.Styles;

/**
 * Right-side docked quick guide panel for Code View (triggered via Ctrl+Left-Click on any
 * symbol/keyword or via the top-bar Guide button). Dynamically adapts to TypeScript, C++,
 * and Python styles and refreshes live when the user cycles languages.
 */
public class TsCodeGuidePanel extends Table{
    /** Default font scale multiplier for the right-side code guide panel (115%). */
    public static final float DEFAULT_GUIDE_SCALE = 1.15f;
    private final Cons<String> onInsertExample;
    private final Runnable onClosed;

    private String currentSymbol = "";
    private CodeLanguage currentLang = CodeLanguage.TS;
    private boolean open = false;

    public TsCodeGuidePanel(Cons<String> onInsertExample, Runnable onClosed){
        this.onInsertExample = onInsertExample;
        this.onClosed = onClosed;
        setBackground(Styles.black6);
        visible = false;
    }

    public boolean isOpen(){
        return open;
    }

    public void showForSymbol(String symbol, CodeLanguage lang){
        this.currentSymbol = symbol == null ? "" : symbol;
        this.currentLang = lang == null ? CodeLanguage.TS : lang;
        this.open = true;
        this.visible = true;
        rebuild();
    }

    public void refreshLanguage(CodeLanguage lang){
        this.currentLang = lang == null ? CodeLanguage.TS : lang;
        if(open){
            rebuild();
        }
    }

    public void closePanel(){
        this.open = false;
        this.visible = false;
        clearChildren();
        if(onClosed != null) onClosed.run();
    }

    private float panelWidth(){
        if(Core.scene != null){
            float sw = Core.scene.getWidth() / Math.max(0.5f, arc.scene.ui.layout.Scl.scl(1f));
            if(Vars.mobile) return Math.min(320f, sw * 0.44f);
            return Math.min(430f, Math.max(330f, sw * 0.30f));
        }
        return 350f;
    }

    private void rebuild(){
        clearChildren();
        boolean zh = TsCodeGuideCatalog.isChinese();
        TsCodeGuideCatalog.GuideDoc doc = TsCodeGuideCatalog.resolve(currentSymbol, currentLang);
        float w = panelWidth();
        float innerW = Math.max(220f, w - 24f);

        // Left vertical accent border + main body
        image().color(Pal.accent).width(2f).growY();

        table(body -> {
            body.top().left().margin(8f);

            // Header row: badge + title + close button
            body.table(hdr -> {
                hdr.left();
                Label badge = new Label("[" + escape(doc.badge) + "]", Styles.defaultLabel);
                badge.setFontScale(0.78f * DEFAULT_GUIDE_SCALE);
                badge.setColor(Pal.accent);
                hdr.add(badge).padRight(6f).left();

                Label title = new Label(escape(doc.title), Styles.defaultLabel);
                title.setFontScale(0.92f * DEFAULT_GUIDE_SCALE);
                title.setColor(Pal.accent);
                title.setWrap(true);
                hdr.add(title).growX().left();

                hdr.button(Icon.cancelSmall, Styles.emptyi, this::closePanel).size(26f).right();
            }).growX().padBottom(4f).row();

            body.image().color(Pal.gray).height(1f).growX().padBottom(6f).row();

            // Scrollable content area
            Table content = new Table();
            content.top().left();

            // Hint banner
            Label hint = new Label(
                zh ? "提示：按住 Ctrl+左键点击任意关键字、指令或容器名可即时查阅"
                   : "Tip: Ctrl+Left-Click any keyword, command, or container to inspect",
                Styles.defaultLabel);
            hint.setFontScale(0.74f * DEFAULT_GUIDE_SCALE);
            hint.setColor(Pal.gray);
            hint.setWrap(true);
            content.add(hint).width(innerW).left().padBottom(8f).row();

            // Summary section
            addSectionTitle(content, zh ? "用法说明" : "Usage");
            Label sum = new Label(escape(doc.summary), Styles.defaultLabel);
            sum.setFontScale(0.84f * DEFAULT_GUIDE_SCALE);
            sum.setWrap(true);
            content.add(sum).width(innerW).left().padBottom(10f).row();

            // Syntax box
            if(doc.syntax != null && !doc.syntax.isEmpty()){
                addSectionTitle(content, zh ? "语法格式 (" + currentLang.displayName + ")" : "Syntax (" + currentLang.displayName + ")");
                addCodeBox(content, doc.syntax, innerW);
            }

            // Minimal runnable example box
            if(doc.example != null && !doc.example.isEmpty()){
                addSectionTitle(content, zh ? "最小示例 (" + currentLang.displayName + ")" : "Minimal Example (" + currentLang.displayName + ")");
                addCodeBox(content, doc.example, innerW);

                // Action buttons: Insert Example + Copy Example
                content.table(acts -> {
                    acts.left();
                    if(onInsertExample != null){
                        arc.scene.ui.TextButton insBtn = acts.button(zh ? "+ 插入示例" : "+ Insert", Styles.flatBordert, () -> onInsertExample.get(doc.example))
                            .minWidth(118f).height(36f).padLeft(4f).padRight(8f).get();
                        insBtn.getLabel().setWrap(false);
                        insBtn.getLabelCell().padLeft(8f).padRight(8f);
                    }
                    arc.scene.ui.TextButton copyBtn = acts.button(zh ? "复制" : "Copy", Styles.flatBordert, () -> {
                        if(Core.app != null) Core.app.setClipboardText(doc.example);
                        if(Vars.ui != null) Vars.ui.showInfoFade(zh ? "已复制示例代码" : "Example copied");
                    }).minWidth(76f).height(36f).padLeft(4f).padRight(8f).get();
                    copyBtn.getLabel().setWrap(false);
                    copyBtn.getLabelCell().padLeft(8f).padRight(8f);
                }).left().padTop(4f).padBottom(10f).row();
            }

            // Pitfall / notes section
            if(doc.pitfall != null && !doc.pitfall.isEmpty()){
                addSectionTitle(content, zh ? "注意事项" : "Notes & Pitfalls");
                Label pit = new Label(escape(doc.pitfall), Styles.defaultLabel);
                pit.setFontScale(0.82f * DEFAULT_GUIDE_SCALE);
                pit.setColor(Pal.lightishGray);
                pit.setWrap(true);
                content.add(pit).width(innerW).left().padBottom(10f).row();
            }

            // Optional online full guide link
            if(doc.tutorialTopic != null && !doc.tutorialTopic.isEmpty()){
                TutorialCatalog.GuideEntry entry = TutorialCatalog.resolveByTopic(doc.tutorialTopic);
                if(entry != null){
                    String url = TutorialCatalog.onlineUrl(entry);
                    if(url != null && !url.isEmpty()){
                        var linkBtn = content.button(zh ? "查看在线完整教程" : "Open Full Online Guide", Styles.flatBordert, () -> {
                            if(Core.app != null) Core.app.openURI(url);
                        }).growX().height(38f).padTop(4f).get();
                        linkBtn.getLabel().setWrap(false);
                        content.row();
                    }
                }
            }

            ScrollPane sp = new ScrollPane(content, Styles.smallPane);
            sp.setScrollingDisabled(true, false);
            sp.setFadeScrollBars(false);
            body.add(sp).grow().row();
        }).width(w).growY();

        invalidateHierarchy();
    }

    private void addSectionTitle(Table parent, String text){
        Label l = new Label(text, Styles.defaultLabel);
        l.setFontScale(0.84f * DEFAULT_GUIDE_SCALE);
        l.setColor(Pal.accent);
        l.setAlignment(Align.left);
        parent.add(l).left().padBottom(3f).row();
    }

    private void addCodeBox(Table parent, String code, float innerW){
        parent.table(Styles.black8, box -> {
            box.left().margin(6f);
            Label cl = new Label(escape(code), Styles.defaultLabel);
            cl.setFontScale(0.80f * DEFAULT_GUIDE_SCALE);
            cl.setWrap(true);
            box.add(cl).width(Math.max(180f, innerW - 14f)).left();
        }).width(innerW).left().padBottom(6f).row();
    }

    private static String escape(String s){
        return s == null ? "" : s.replace("[", "[[");
    }
}

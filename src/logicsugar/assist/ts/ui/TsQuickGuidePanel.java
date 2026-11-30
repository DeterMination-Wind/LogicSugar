package logicsugar.assist.ts.ui;

import arc.Core;
import arc.func.Cons;
import arc.func.Intc;
import arc.scene.ui.Label;
import arc.scene.ui.ScrollPane;
import arc.scene.ui.layout.Table;
import arc.util.Align;
import logicsugar.assist.ts.TsQuickGuide;
import logicsugar.assist.tutorial.QuickRefDrawer;
import logicsugar.assist.tutorial.TutorialCatalog;
import mindustry.Vars;
import mindustry.gen.Icon;
import mindustry.gen.Tex;
import mindustry.graphics.Pal;
import mindustry.ui.Styles;

/**
 * Right-hand collapsible Quick Guide drawer inside {@link TsCodeEditorView},
 * triggered by Ctrl + Left-Click (or F1) on any symbol in the code editor.
 */
public class TsQuickGuidePanel extends Table{
    private final Cons<TsQuickGuide.RelatedItem> onSelectRelated;
    private final Intc onJumpToLine;
    private final Runnable onClose;

    private final Table contentTable;
    private final ScrollPane scrollPane;
    private TsQuickGuide.GuideCard currentCard;
    private boolean open;

    public TsQuickGuidePanel(Cons<TsQuickGuide.RelatedItem> onSelectRelated,
                             Intc onJumpToLine,
                             Runnable onClose){
        this.onSelectRelated = onSelectRelated;
        this.onJumpToLine = onJumpToLine;
        this.onClose = onClose;

        setBackground(Styles.black8);
        this.visible = false;

        // Subtle left accent divider
        image(Tex.whiteui).color(Pal.accent).width(2f).growY();

        Table inner = new Table();
        inner.top().left();

        contentTable = new Table();
        contentTable.top().left().margin(10f);

        scrollPane = new ScrollPane(contentTable, Styles.smallPane);
        scrollPane.setFadeScrollBars(false);
        scrollPane.setScrollingDisabled(true, false);

        inner.add(scrollPane).grow().row();

        // Compact footer hint
        inner.table(Styles.black6, foot -> {
            foot.left().margin(4f, 8f, 4f, 8f);
            boolean zh = isChineseLocale();
            Label hint = new Label(zh ? "Ctrl+左键点击符号查指南 · Esc 关闭" : "Ctrl+Click symbol for guide · Esc close", Styles.defaultLabel);
            hint.setFontScale(0.76f);
            hint.setColor(Pal.lightishGray);
            hint.setWrap(true);
            foot.add(hint).growX().left();
        }).growX();

        add(inner).grow();
    }

    public boolean isOpen(){
        return open;
    }

    public TsQuickGuide.GuideCard getCurrentCard(){
        return currentCard;
    }

    public float preferredPanelWidth(){
        float sceneW = Core.scene != null ? Core.scene.getWidth() : 1280f;
        if(Vars.mobile){
            return Math.min(340f, Math.max(240f, sceneW * 0.48f));
        }
        return Math.min(420f, Math.max(320f, sceneW * 0.30f));
    }

    public void showCard(TsQuickGuide.GuideCard card){
        if(card == null) return;
        this.currentCard = card;
        this.open = true;
        this.visible = true;
        rebuildContent(card);
        scrollPane.setScrollY(0f);
    }

    public void closePanel(){
        if(!open) return;
        open = false;
        currentCard = null;
        this.visible = false;
        if(onClose != null) onClose.run();
    }

    private void rebuildContent(TsQuickGuide.GuideCard card){
        contentTable.clearChildren();
        boolean zh = isChineseLocale();

        // Header row: icon + title + close button
        contentTable.table(head -> {
            head.left();
            head.image(Icon.bookSmall).color(Pal.accent).size(18f).padRight(6f);

            Label titleLbl = new Label(escapeMarkup(card.title), Styles.defaultLabel);
            titleLbl.setColor(Pal.accent);
            titleLbl.setFontScale(1.02f);
            titleLbl.setWrap(true);
            head.add(titleLbl).growX().left();

            head.button(Icon.cancelSmall, Styles.clearNonei, this::closePanel).size(26f).right().padLeft(4f);
        }).growX().padBottom(4f).row();

        // Gloss + category badge row
        contentTable.table(meta -> {
            meta.left();
            if(!card.gloss.isEmpty()){
                Label gl = new Label(escapeMarkup(card.gloss), Styles.defaultLabel);
                gl.setFontScale(0.86f);
                gl.setColor(Pal.heal);
                meta.add(gl).padRight(8f);
            }
            if(!card.categoryBadge.isEmpty()){
                Label cat = new Label("[" + escapeMarkup(card.categoryBadge) + "]", Styles.defaultLabel);
                cat.setFontScale(0.80f);
                cat.setColor(Pal.lightishGray);
                meta.add(cat);
            }
            if(card.parentNamespace != null && !card.parentNamespace.isEmpty()){
                arc.scene.ui.TextButton backBtn = meta.button("<- " + card.parentNamespace, Styles.cleart, () -> {
                    if(onSelectRelated != null){
                        onSelectRelated.get(new TsQuickGuide.RelatedItem(card.parentNamespace, null, card.parentNamespace, ""));
                    }
                }).height(24f).minWidth(105f).padLeft(8f).get();
                backBtn.getLabel().setFontScale(0.80f);
                backBtn.getLabel().setWrap(false);
            }
        }).growX().left().padBottom(8f).row();

        contentTable.image(Tex.whiteui).color(Pal.gray).height(1f).growX().padBottom(8f).row();

        // Signature block
        if(!card.signature.isEmpty()){
            addSectionTitle(zh ? "语法签名" : "Signature");
            contentTable.table(Styles.black6, box -> {
                box.left().margin(6f, 8f, 6f, 8f);
                Label sig = new Label(escapeMarkup(card.signature), Styles.defaultLabel);
                sig.setFontScale(0.84f);
                sig.setColor(Pal.accent);
                sig.setWrap(true);
                box.add(sig).growX().left();
            }).growX().padBottom(10f).row();
        }

        // Description
        if(!card.description.isEmpty()){
            addSectionTitle(zh ? "说明" : "Description");
            Label desc = new Label(escapeMarkup(card.description), Styles.defaultLabel);
            desc.setFontScale(0.86f);
            desc.setWrap(true);
            desc.setAlignment(Align.left);
            contentTable.add(desc).growX().left().padBottom(10f).row();
        }

        // Runnable example in current CodeLanguage
        if(!card.exampleCode.isEmpty()){
            addSectionTitle(zh ? "用法示例" : "Example");
            contentTable.table(Styles.black6, box -> {
                box.left().margin(6f, 8f, 6f, 8f);
                Label ex = new Label(escapeMarkup(card.exampleCode), Styles.defaultLabel);
                ex.setFontScale(0.82f);
                ex.setColor(Pal.lightishGray);
                ex.setWrap(true);
                box.add(ex).growX().left();
            }).growX().padBottom(10f).row();
        }

        // Action buttons: Go to Definition / Open Full Quick Reference
        if(card.definitionLine > 0 || (card.tutorialTopic != null && TutorialCatalog.resolveByTopic(card.tutorialTopic) != null)){
            contentTable.table(actions -> {
                actions.left();
                if(card.definitionLine > 0){
                    actions.button(zh ? ("跳转到第 " + card.definitionLine + " 行") : ("Go to Line " + card.definitionLine),
                        Icon.rightOpen, Styles.flatt, 18f, () -> {
                            if(onJumpToLine != null) onJumpToLine.get(card.definitionLine);
                        }).height(32f).padRight(6f).growX();
                }
                if(card.tutorialTopic != null){
                    TutorialCatalog.GuideEntry entry = TutorialCatalog.resolveByTopic(card.tutorialTopic);
                    if(entry != null){
                        actions.button(zh ? "打开速查手册" : "Open Full Guide",
                            Icon.bookOpenSmall, Styles.flatt, 18f, () -> QuickRefDrawer.showDialog(entry, null))
                            .height(32f).growX();
                    }
                }
            }).growX().padBottom(10f).row();
        }

        // Related / Subcommand quick list
        if(!card.related.isEmpty()){
            addSectionTitle(card.parentNamespace == null
                ? (zh ? "全部子命令（点击查看）" : "Subcommands (Click to inspect)")
                : (zh ? "同命名空间其他子命令" : "Related Subcommands"));

            for(int i = 0; i < card.related.size(); i++){
                final TsQuickGuide.RelatedItem rel = card.related.get(i);
                contentTable.button(btn -> {
                    btn.left().margin(3f, 6f, 3f, 6f);
                    Label nameLbl = new Label(escapeMarkup(rel.label), Styles.defaultLabel);
                    nameLbl.setFontScale(0.84f);
                    nameLbl.setColor(Pal.accent);
                    btn.add(nameLbl).left().growX();
                    if(!rel.gloss.isEmpty()){
                        Label gLbl = new Label(escapeMarkup(rel.gloss), Styles.defaultLabel);
                        gLbl.setFontScale(0.80f);
                        gLbl.setColor(Pal.lightishGray);
                        btn.add(gLbl).right().padLeft(6f);
                    }
                }, Styles.cleart, () -> {
                    if(onSelectRelated != null) onSelectRelated.get(rel);
                }).growX().height(28f).padBottom(2f).row();
            }
        }
    }

    private void addSectionTitle(String text){
        Label l = new Label(escapeMarkup(text), Styles.defaultLabel);
        l.setFontScale(0.82f);
        l.setColor(Pal.gray);
        contentTable.add(l).left().padBottom(3f).row();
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

    private static String escapeMarkup(String s){
        return s == null ? "" : s.replace("[", "[[");
    }
}

package logicsugar.assist.tutorial;

import arc.Core;
import arc.graphics.Color;
import arc.scene.ui.Label;
import arc.scene.ui.ScrollPane;
import arc.scene.ui.TextButton;
import arc.scene.ui.layout.Scl;
import arc.scene.ui.layout.Table;
import arc.util.Align;
import logicsugar.assist.L10n;
import mindustry.Vars;
import mindustry.gen.Icon;
import mindustry.gen.Tex;
import mindustry.graphics.Pal;
import mindustry.ui.Styles;
import mindustry.ui.dialogs.BaseDialog;

import java.util.List;

/**
 * 游戏内语法速查抽屉与弹窗组件。
 *
 * <p>仅使用 Arc 原生富文本（{@code [accent]} / {@code [lightgray]} / {@code [scarlet]}）与
 * {@link ScrollPane} 渲染 {@link TutorialCatalog.GuideEntry}，不依赖任何第三方 Markdown 库。
 * 所有长文本 {@link Label} 均启用 {@code setWrap(true)} 并设置明确宽度约束，避免 v160 CJK 折行崩溃。</p>
 */
public final class QuickRefDrawer{
    private static final float EMBEDDED_DEFAULT_WIDTH = 340f;
    private static final float DIALOG_MAX_WIDTH = 600f;
    private static final float INDEX_SPLIT_THRESHOLD = 780f;
    private static final float INDEX_LIST_WIDTH = 240f;

    private QuickRefDrawer(){
    }

    /**
     * 构建可嵌入 {@code SugarLogicDialog.showAddDialog} 右侧的独立可滚动速查面板。
     *
     * @param entry      要展示的词条；为 {@code null} 时展示空态提示
     * @param onAddBlock 可选「直接添加此积木」回调；为 {@code null} 时隐藏该按钮
     * @param onClose    可选关闭按钮回调；为 {@code null} 时隐藏右上角关闭按钮
     */
    public static Table buildEmbeddedPanel(TutorialCatalog.GuideEntry entry, Runnable onAddBlock, Runnable onClose){
        return buildPanel(entry, onAddBlock, onClose, EMBEDDED_DEFAULT_WIDTH);
    }

    public static Table buildEmbeddedPanel(TutorialCatalog.GuideEntry entry, Runnable onAddBlock, Runnable onClose, float panelWidth){
        return buildPanel(entry, onAddBlock, onClose, Math.max(220f, panelWidth));
    }

    /**
     * 以独立 {@link BaseDialog} 弹窗展示指定词条（供移动端窄屏、卡片标题 {@code ?} 按钮、
     * {@link FirstAddHintBar} 与 {@code SugarCoexist} 共存模式复用）。
     */
    public static void showDialog(TutorialCatalog.GuideEntry entry, Runnable onAddBlock){
        if(Core.scene == null || entry == null) return;

        String dialogTitle = L10n.text("logicsugar.tutorial.title", "Quick Guide");
        BaseDialog dialog = new BaseDialog(dialogTitle);
        float panelWidth = Math.min(DIALOG_MAX_WIDTH, Math.max(280f, screenDesignWidth() - 48f));
        float panelHeight = Math.min(620f, Math.max(260f, screenDesignHeight() - 180f));

        Runnable wrappedAdd = onAddBlock == null ? null : () -> {
            dialog.hide();
            onAddBlock.run();
        };

        Table panel = buildPanel(entry, wrappedAdd, null, panelWidth);
        dialog.cont.add(panel).width(panelWidth).height(panelHeight).grow();
        dialog.addCloseButton();
        dialog.show();
    }

    /**
     * 展示全量速查总览手册弹窗：宽屏采用「左侧目录 + 右侧速查」分栏，窄屏/移动端采用单栏点击打开弹窗。
     */
    public static void showIndexDialog(){
        if(Core.scene == null) return;

        String title = L10n.text("logicsugar.tutorial.indexTitle", "LogicSugar Guide");
        BaseDialog dialog = new BaseDialog(title);
        List<TutorialCatalog.GuideEntry> entries = TutorialCatalog.allEntries();

        if(entries == null || entries.isEmpty()){
            float width = Math.min(460f, Math.max(260f, screenDesignWidth() - 60f));
            Label empty = new Label(L10n.text("logicsugar.tutorial.empty", "No guide entries available."), Styles.outlineLabel);
            empty.setWrap(true);
            empty.setAlignment(Align.center);
            empty.setColor(Color.lightGray);
            dialog.cont.add(empty).width(width).pad(20f);
            dialog.addCloseButton();
            dialog.show();
            return;
        }

        float screenW = screenDesignWidth();
        float screenH = screenDesignHeight();
        float contentHeight = Math.min(640f, Math.max(280f, screenH - 180f));
        boolean splitLayout = !Vars.mobile && screenW >= INDEX_SPLIT_THRESHOLD;

        if(splitLayout){
            float totalWidth = Math.min(920f, screenW - 64f);
            float listWidth = INDEX_LIST_WIDTH;
            float detailWidth = Math.max(320f, totalWidth - listWidth - 16f);

            TutorialCatalog.GuideEntry[] selected = {entries.get(0)};
            Table detailHost = new Table();
            Table listTable = new Table();
            listTable.top().left();

            Runnable[] refresh = {null};
            refresh[0] = () -> {
                listTable.clearChildren();
                for(TutorialCatalog.GuideEntry item : entries){
                    boolean active = selected[0] == item;
                    String itemTitle = entryTitle(item);
                    TextButton btn = listTable.button(active ? "[accent]" + itemTitle : itemTitle, Styles.flatt, () -> {
                        selected[0] = item;
                        refresh[0].run();
                    }).width(listWidth - 12f).minHeight(42f).padBottom(4f).left().get();
                    btn.getLabel().setWrap(true);
                    btn.getLabel().setAlignment(Align.left);
                    listTable.row();
                }

                detailHost.clearChildren();
                detailHost.add(buildPanel(selected[0], null, null, detailWidth))
                    .width(detailWidth).height(contentHeight).grow();
            };

            ScrollPane listPane = new ScrollPane(listTable, Styles.noBarPane);
            listPane.setScrollingDisabled(true, false);
            listPane.setFadeScrollBars(false);

            Table listBox = new Table(Styles.black6);
            listBox.margin(8f);
            listBox.add(listPane).width(listWidth).height(contentHeight - 16f).top().left();

            dialog.cont.add(listBox).width(listWidth + 16f).height(contentHeight).padRight(10f).top();
            dialog.cont.add(detailHost).width(detailWidth).height(contentHeight).top();
            refresh[0].run();
        }else{
            float listWidth = Math.min(520f, Math.max(260f, screenW - 56f));
            Table listTable = new Table();
            listTable.top().left();
            for(TutorialCatalog.GuideEntry item : entries){
                String itemTitle = entryTitle(item);
                TextButton btn = listTable.button(itemTitle, Icon.book, Styles.flatt, () -> showDialog(item, null))
                    .width(listWidth - 16f).minHeight(46f).padBottom(6f).left().get();
                btn.getLabel().setWrap(true);
                btn.getLabel().setAlignment(Align.left);
                listTable.row();
            }

            ScrollPane listPane = new ScrollPane(listTable, Styles.noBarPane);
            listPane.setScrollingDisabled(true, false);
            listPane.setFadeScrollBars(false);

            dialog.cont.add(listPane).width(listWidth).height(contentHeight).top();
        }

        dialog.addCloseButton();
        dialog.show();
    }

    private static Table buildPanel(TutorialCatalog.GuideEntry entry, Runnable onAddBlock, Runnable onClose, float panelWidth){
        Table root = new Table(Styles.black8);
        root.top().left();
        root.margin(10f);

        float innerWidth = Math.max(200f, panelWidth - 28f);

        if(entry == null){
            if(onClose != null){
                root.table(header -> {
                    header.add("").growX();
                    header.button(Icon.cancel, Styles.logici, onClose).size(34f).right();
                }).width(innerWidth).padBottom(6f).row();
            }
            Label empty = new Label(L10n.text("logicsugar.tutorial.empty", "Select a block to view its quick guide."), Styles.outlineLabel);
            empty.setWrap(true);
            empty.setAlignment(Align.center);
            empty.setColor(Color.lightGray);
            root.add(empty).width(innerWidth).pad(16f).grow();
            return root;
        }

        // 标题栏（含可选关闭按钮）
        root.table(header -> {
            header.left();
            float titleWidth = onClose != null ? Math.max(140f, innerWidth - 42f) : innerWidth;
            Label title = new Label("[accent]" + entryTitle(entry), Styles.outlineLabel);
            title.setWrap(true);
            title.setAlignment(Align.left);
            header.add(title).width(titleWidth).left().growX();
            if(onClose != null){
                header.button(Icon.cancel, Styles.logici, onClose).size(34f).padLeft(6f).right();
            }
        }).width(innerWidth).padBottom(6f).row();

        root.image(Tex.whiteui, Pal.darkishGray).width(innerWidth).height(2f).padBottom(8f).row();

        // 可滚动正文区域
        Table content = new Table();
        content.top().left();
        float bodyWidth = Math.max(180f, innerWidth - 10f);

        // 1. 用途说明
        String summary = resolveOptionalText(entry.summaryKey);
        if(!summary.isEmpty()){
            addSectionTitle(content, L10n.text("logicsugar.tutorial.section.usage", "Usage"), "[accent]", bodyWidth);
            addBodyText(content, summary, Color.white, bodyWidth);
        }

        // 2. 字段速查
        String fields = resolveOptionalText(entry.fieldsKey);
        if(!fields.isEmpty()){
            addSectionTitle(content, L10n.text("logicsugar.tutorial.section.fields", "Fields"), "[accent]", bodyWidth);
            addBodyText(content, fields, Color.lightGray, bodyWidth);
        }

        // 3. 代码示例（暗底代码块 + 复制示例按钮）
        String exampleCode = entry.exampleCode == null ? "" : entry.exampleCode.trim();
        if(!exampleCode.isEmpty()){
            addSectionTitle(content, L10n.text("logicsugar.tutorial.section.example", "Example"), "[accent]", bodyWidth);
            Table codeBox = new Table(Styles.black6);
            codeBox.top().left();
            codeBox.margin(8f);

            float codeWidth = Math.max(150f, bodyWidth - 20f);
            // 转义 '[' 为 '[['，防止数组下标如 arr[i] 被 Arc 富文本解析器吞掉
            Label codeLabel = new Label(escapeMarkup(exampleCode), Styles.outlineLabel);
            codeLabel.setWrap(true);
            codeLabel.setFontScale(0.88f);
            codeLabel.setAlignment(Align.left);
            codeLabel.setColor(Color.valueOf("d8f3dc"));
            codeBox.add(codeLabel).width(codeWidth).left().row();

            String copyLabel = L10n.text("logicsugar.tutorial.copyExample", "Copy Example");
            String copiedLabel = L10n.text("logicsugar.tutorial.copied", "Copied!");
            codeBox.table(bar -> {
                bar.right();
                TextButton[] copyBtn = {null};
                copyBtn[0] = bar.button(copyLabel, Icon.copy, Styles.flatt, () -> {
                    if(Core.app != null){
                        Core.app.setClipboardText(exampleCode);
                    }
                    if(copyBtn[0] != null){
                        copyBtn[0].setText(copiedLabel);
                    }
                    if(Vars.ui != null){
                        Vars.ui.showInfoFade(copiedLabel);
                    }
                }).height(32f).padTop(6f).right().get();
            }).width(codeWidth).right();

            content.add(codeBox).width(bodyWidth).padBottom(10f).left().row();
        }

        // 4. 避坑提示区
        String pitfalls = resolveOptionalText(entry.pitfallsKey);
        if(!pitfalls.isEmpty()){
            addSectionTitle(content, L10n.text("logicsugar.tutorial.section.pitfalls", "Pitfalls"), "[scarlet]", bodyWidth);
            Table pitBox = new Table(Styles.black6);
            pitBox.top().left();
            pitBox.margin(8f);
            pitBox.image(Tex.whiteui, Pal.remove).width(3f).growY().padRight(8f);

            Label pitLabel = new Label(pitfalls, Styles.outlineLabel);
            pitLabel.setWrap(true);
            pitLabel.setAlignment(Align.left);
            pitLabel.setColor(Color.valueOf("ffd6d6"));
            pitBox.add(pitLabel).width(Math.max(140f, bodyWidth - 30f)).left();

            content.add(pitBox).width(bodyWidth).padBottom(8f).left().row();
        }

        ScrollPane pane = new ScrollPane(content, Styles.noBarPane);
        pane.setScrollingDisabled(true, false);
        pane.setFadeScrollBars(false);
        root.add(pane).width(innerWidth).grow().top().left().row();

        // 底部按钮栏（可选直接添加 + 在线完整教程）
        String onlineUrl = TutorialCatalog.onlineUrl(entry);
        boolean hasOnline = onlineUrl != null && !onlineUrl.trim().isEmpty();
        if(onAddBlock != null || hasOnline){
            root.image(Tex.whiteui, Pal.darkishGray).width(innerWidth).height(2f).padTop(6f).padBottom(6f).row();
            root.table(footer -> {
                footer.left();
                if(onAddBlock != null){
                    String addText = L10n.text("logicsugar.tutorial.addBlock", "Add Block");
                    footer.button(addText, Icon.add, Styles.flatt, onAddBlock)
                        .height(40f).growX().padRight(hasOnline ? 6f : 0f);
                }
                if(hasOnline){
                    String onlineText = L10n.text("logicsugar.tutorial.openOnline", "Online Guide");
                    footer.button(onlineText, Icon.book, Styles.flatt, () -> {
                        if(Core.app != null){
                            Core.app.openURI(onlineUrl);
                        }
                    }).height(40f).growX();
                }
            }).width(innerWidth).left();
        }

        return root;
    }

    private static void addSectionTitle(Table table, String title, String colorPrefix, float width){
        Label header = new Label(colorPrefix + title, Styles.outlineLabel);
        header.setWrap(true);
        header.setAlignment(Align.left);
        table.add(header).width(width).padTop(4f).padBottom(3f).left().row();
    }

    private static void addBodyText(Table table, String text, Color color, float width){
        Label label = new Label(text, Styles.outlineLabel);
        label.setWrap(true);
        label.setAlignment(Align.left);
        label.setColor(color);
        table.add(label).width(width).padBottom(10f).left().row();
    }

    private static String entryTitle(TutorialCatalog.GuideEntry entry){
        if(entry == null) return "";
        String fallback = entry.topicId != null ? entry.topicId : "";
        return entry.titleKey != null ? L10n.text(entry.titleKey, fallback) : fallback;
    }

    private static String resolveOptionalText(String key){
        if(key == null || key.isEmpty()) return "";
        String text = L10n.text(key, "");
        return text == null ? "" : text.trim();
    }

    private static String escapeMarkup(String raw){
        if(raw == null || raw.indexOf('[') < 0) return raw == null ? "" : raw;
        return raw.replace("[", "[[");
    }

    private static float screenDesignWidth(){
        if(Core.graphics == null) return 960f;
        float scale = Scl.scl(1f);
        return Core.graphics.getWidth() / (scale > 0f ? scale : 1f);
    }

    private static float screenDesignHeight(){
        if(Core.graphics == null) return 640f;
        float scale = Scl.scl(1f);
        return Core.graphics.getHeight() / (scale > 0f ? scale : 1f);
    }
}

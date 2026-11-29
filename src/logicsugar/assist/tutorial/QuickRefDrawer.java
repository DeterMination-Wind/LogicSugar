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
import mindustry.logic.SugarCanvas;
import java.util.ArrayList;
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

    private static Table buildPanel(TutorialCatalog.GuideEntry initialEntry, Runnable onAddBlock, Runnable onClose, float panelWidth){
        Table host = new Table();
        host.top().left();
        List<TutorialCatalog.GuideEntry> history = new ArrayList<>();
        TutorialCatalog.GuideEntry[] active = {initialEntry};
        boolean[] showCode = {false};
        Runnable[] render = {() -> {}};

        render[0] = () -> {
            host.clearChildren();
            TutorialCatalog.GuideEntry entry = active[0];
            boolean isRootEntry = history.isEmpty();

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
                host.add(root).width(panelWidth).growY().top().left();
                return;
            }

            // 标题栏（含返回上一页按钮与可选关闭按钮）
            root.table(header -> {
                header.left();
                float reserved = 0f;
                if(!history.isEmpty()){
                    header.button(Icon.leftSmall, Styles.logici, () -> {
                        active[0] = history.remove(history.size() - 1);
                        showCode[0] = false;
                        render[0].run();
                    }).size(30f).padRight(6f);
                    reserved += 36f;
                }
                if(onClose != null) reserved += 40f;
                float titleWidth = Math.max(120f, innerWidth - reserved);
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

            // 2. 交互式示例（默认微缩 Mlog 积木视图，可切换源码，支持一键插入画布 & 点击积木查说明）
            String exampleCode = entry.exampleCode == null ? "" : entry.exampleCode.trim();
            if(!exampleCode.isEmpty()){
                content.table(sec -> {
                    sec.left();
                    Label secLbl = new Label("[accent]" + L10n.text("logicsugar.tutorial.section.example", "Example"), Styles.outlineLabel);
                    sec.add(secLbl).left().growX();
                    String toggleText = showCode[0]
                        ? L10n.text("logicsugar.tutorial.view.blocks", "Blocks")
                        : L10n.text("logicsugar.tutorial.view.code", "Code");
                    sec.button(toggleText, showCode[0] ? Icon.layersSmall : Icon.fileTextSmall, Styles.flatt, () -> {
                        showCode[0] = !showCode[0];
                        render[0].run();
                    }).height(28f).padLeft(6f).right();
                }).width(bodyWidth).padTop(4f).padBottom(4f).left().row();

                if(!showCode[0]){
                    Table visual = MiniBlockPreview.buildVisual(exampleCode, bodyWidth, entry.topicId, target -> {
                        if(target != null){
                            history.add(entry);
                            active[0] = target;
                            showCode[0] = false;
                            render[0].run();
                        }
                    });
                    content.add(visual).width(bodyWidth).left().row();
                }else{
                    Table codeBox = new Table(Styles.black6);
                    codeBox.top().left();
                    codeBox.margin(8f);
                    float codeWidth = Math.max(150f, bodyWidth - 20f);
                    Label codeLabel = new Label(escapeMarkup(exampleCode), Styles.outlineLabel);
                    codeLabel.setWrap(true);
                    codeLabel.setFontScale(0.86f);
                    codeLabel.setAlignment(Align.left);
                    codeLabel.setColor(Color.valueOf("d8f3dc"));
                    codeBox.add(codeLabel).width(codeWidth).left().row();
                    content.add(codeBox).width(bodyWidth).left().row();
                }

                // 示例动作栏：一键插入示例积木（编辑器内可用）+ 复制示例文本
                content.table(bar -> {
                    bar.left();
                    boolean canInsert = mindustry.Vars.ui != null && mindustry.Vars.ui.logic instanceof mindustry.logic.SugarLogicDialog dlg && dlg.isShown() && dlg.getEditorMode() == mindustry.logic.SugarLogicDialog.EditorMode.BLOCK && SugarCanvas.current() != null;
                    if(canInsert){
                        bar.button(L10n.text("logicsugar.tutorial.insertExample", "Insert Example"), Icon.addSmall, Styles.flatt, () -> {
                            int count = MiniBlockPreview.insertIntoCurrentCanvas(exampleCode);
                            if(count > 0 && Vars.ui != null){
                                String msg = Core.bundle != null && Core.bundle.has("logicsugar.tutorial.insertedExample")
                                    ? Core.bundle.format("logicsugar.tutorial.insertedExample", count)
                                    : "Inserted " + count + " example blocks";
                                Vars.ui.showInfoFade(msg);
                            }
                        }).height(32f).padRight(6f).left();
                    }

                    String copyLabel = L10n.text("logicsugar.tutorial.copyExample", "Copy Example");
                    String copiedLabel = L10n.text("logicsugar.tutorial.copied", "Copied!");
                    TextButton[] copyBtn = {null};
                    copyBtn[0] = bar.button(copyLabel, Icon.copySmall, Styles.flatt, () -> {
                        if(Core.app != null){
                            Core.app.setClipboardText(exampleCode);
                        }
                        if(copyBtn[0] != null){
                            copyBtn[0].setText(copiedLabel);
                        }
                        if(Vars.ui != null){
                            Vars.ui.showInfoFade(copiedLabel);
                        }
                    }).height(32f).left().get();
                }).width(bodyWidth).padTop(4f).padBottom(8f).left().row();
            }

            // 3. 字段速查（带左侧色条的暗底卡片）
            String fields = resolveOptionalText(entry.fieldsKey);
            if(!fields.isEmpty()){
                addSectionTitle(content, L10n.text("logicsugar.tutorial.section.fields", "Fields"), "[accent]", bodyWidth);
                Table fieldBox = new Table(Styles.black6);
                fieldBox.left().margin(8f);
                fieldBox.image(Tex.whiteui).color(Pal.accent).width(3f).growY().padRight(8f);
                Label fLabel = new Label(fields, Styles.outlineLabel);
                fLabel.setWrap(true);
                fLabel.setFontScale(0.88f);
                fLabel.setAlignment(Align.left);
                fLabel.setColor(Color.lightGray);
                fieldBox.add(fLabel).width(Math.max(140f, bodyWidth - 28f)).left();
                content.add(fieldBox).width(bodyWidth).padBottom(8f).left().row();
            }

            // 4. 避坑提示区（醒目红色竖条警示卡片）
            String pitfalls = resolveOptionalText(entry.pitfallsKey);
            if(!pitfalls.isEmpty()){
                addSectionTitle(content, L10n.text("logicsugar.tutorial.section.pitfalls", "Pitfalls"), "[scarlet]", bodyWidth);
                Table pitBox = new Table(Styles.black6);
                pitBox.left().margin(8f);
                pitBox.image(Tex.whiteui).color(Pal.remove).width(3f).growY().padRight(8f);
                Label pitLabel = new Label("[scarlet]" + pitfalls, Styles.outlineLabel);
                pitLabel.setWrap(true);
                pitLabel.setFontScale(0.90f);
                pitLabel.setAlignment(Align.left);
                pitBox.add(pitLabel).width(Math.max(140f, bodyWidth - 28f)).left();
                content.add(pitBox).width(bodyWidth).padBottom(8f).left().row();
            }

            ScrollPane pane = new ScrollPane(content, Styles.noBarPane);
            pane.setScrollingDisabled(true, false);
            pane.setFadeScrollBars(false);
            root.add(pane).width(innerWidth).growY().top().left().padBottom(8f).row();

            // 底部按钮栏
            root.image(Tex.whiteui, Pal.darkishGray).width(innerWidth).height(2f).padBottom(8f).row();
            root.table(footer -> {
                footer.left();
                boolean hasAdd = isRootEntry && onAddBlock != null;
                float btnWidth = hasAdd ? Math.max(110f, (innerWidth - 8f) / 2f) : innerWidth;
                if(hasAdd){
                    TextButton addBtn = footer.button(L10n.text("logicsugar.tutorial.addBlock", "Add Block"),
                        Icon.add, Styles.flatt, onAddBlock).width(btnWidth).height(42f).padRight(8f).get();
                    addBtn.getLabel().setWrap(true);
                }
                TextButton onlineBtn = footer.button(L10n.text("logicsugar.tutorial.openOnline", "Online Guide"),
                    Icon.link, Styles.flatt, () -> { String url = TutorialCatalog.onlineUrl(entry); if(Core.app != null && url != null && !url.isEmpty()) Core.app.openURI(url); }).width(btnWidth).height(42f).get();
                onlineBtn.getLabel().setWrap(true);
            }).width(innerWidth).left();

            host.add(root).width(panelWidth).growY().top().left();
        };

        render[0].run();
        return host;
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

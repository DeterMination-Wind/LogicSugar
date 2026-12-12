package logicsugar.assist;

import arc.Core;
import arc.func.Prov;
import arc.graphics.Color;
import arc.scene.ui.Dialog;
import arc.scene.ui.Label;
import arc.scene.ui.ScrollPane;
import arc.scene.ui.TextButton;
import arc.scene.ui.TextField;
import arc.scene.ui.layout.Table;
import arc.util.Align;
import mindustry.Vars;
import mindustry.gen.Icon;
import mindustry.gen.Tex;
import mindustry.logic.LCategory;
import mindustry.logic.LStatement;
import mindustry.logic.LStatements;
import mindustry.gen.LogicIO;
import mindustry.logic.SugarLogicDialog;
import mindustry.logic.SugarStatements;
import mindustry.ui.Fonts;
import mindustry.ui.Styles;
import mindustry.ui.dialogs.BaseDialog;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Dedicated dialog for customizing the Add-Statement palette:
 * users can switch categories, reorder statements with Up/Down buttons,
 * remove/hide statements, add hidden or cross-category statements, and reset to defaults.
 */
public final class PaletteCustomizationDialog{
    private static final class Entry{
        final String key;
        final LStatement example;
        final LCategory defaultCategory;
        final String displayName;

        Entry(String key, LStatement example, LCategory defaultCategory, String displayName){
            this.key = key;
            this.example = example;
            this.defaultCategory = defaultCategory;
            this.displayName = displayName;
        }
    }

    private PaletteCustomizationDialog(){}

    public static void show(boolean privileged, Runnable onChanged){
        PaletteCustomization.ensureLoaded();

        Map<String, Entry> allByKey = new LinkedHashMap<>();
        Map<LCategory, List<String>> defaultByCat = new LinkedHashMap<>();
        List<LCategory> categories = new ArrayList<>();

        for(Prov<LStatement> prov : LogicIO.allStatements){
            LStatement ex = prov.get();
            if(ex == null || ex instanceof LStatements.InvalidStatement || ex.hidden()
                || (ex.privileged() && !privileged) || (ex.nonPrivileged() && privileged)) continue;
            if(!privileged && Vars.state != null && Vars.state.rules != null
                && !Vars.state.rules.logicUnitControl && ex.category() == LCategory.unit) continue;

            String key = PaletteCustomization.statementKey(ex);
            String name = SugarLogicDialog.statementDisplayName(ex);
            LCategory cat = ex.category();
            if(cat == null) continue;
            if(!allByKey.containsKey(key)){
                allByKey.put(key, new Entry(key, ex, cat, name));
            }
            List<String> list = defaultByCat.get(cat);
            if(list == null){
                list = new ArrayList<>();
                defaultByCat.put(cat, list);
                categories.add(cat);
            }
            if(!list.contains(key)) list.add(key);
        }

        if(categories.isEmpty()) return;

        LCategory initial = categories.contains(SugarStatements.advancedControl)
            ? SugarStatements.advancedControl : categories.get(0);
        final LCategory[] selectedCat = {initial};

        BaseDialog dialog = new BaseDialog(L10n.text("logicsugar.palette.customize.title", "Customize Palette"));
        dialog.setFillParent(false);

        Table catTabs = new Table();
        Table listTable = new Table();
        listTable.top().left();

        Runnable[] rebuildAll = {() -> {}};

        rebuildAll[0] = () -> {
            // 1. Rebuild category selector strip
            catTabs.clearChildren();
            catTabs.left();
            for(final LCategory cat : categories){
                boolean active = cat == selectedCat[0];
                TextButton.TextButtonStyle st = new TextButton.TextButtonStyle(active ? Styles.togglet : Styles.flatt);
                st.fontColor = cat.color != null ? cat.color : Color.white;
                st.font = Fonts.outline;
                TextButton tab = new TextButton(cat.localized(), st);
                tab.setChecked(active);
                tab.getLabel().setWrap(false);
                tab.clicked(() -> {
                    selectedCat[0] = cat;
                    rebuildAll[0].run();
                });
                catTabs.add(tab).height(42f).padRight(4f).padBottom(2f);
            }

            // 2. Rebuild statement list for selected category
            listTable.clearChildren();
            LCategory cat = selectedCat[0];
            List<String> defaults = defaultByCat.getOrDefault(cat, new ArrayList<>());
            List<String> currentKeys = PaletteCustomization.resolveKeys(cat.name, defaults, allByKey.keySet());

            if(currentKeys.isEmpty()){
                Label empty = new Label(L10n.text("logicsugar.palette.customize.empty", "No statements in this category. Tap Add below."), Styles.defaultLabel);
                empty.setColor(Color.lightGray);
                empty.setWrap(true);
                listTable.add(empty).growX().pad(12f).row();
            }else{
                for(int i = 0; i < currentKeys.size(); i++){
                    final int idx = i;
                    final String key = currentKeys.get(i);
                    Entry entry = allByKey.get(key);
                    if(entry == null) continue;

                    Table row = new Table(Tex.button);
                    row.margin(4f, 8f, 4f, 6f);
                    row.left();

                    Label idxLbl = new Label(String.valueOf(i + 1), Styles.defaultLabel);
                    idxLbl.setColor(Color.gray);
                    idxLbl.setFontScale(0.85f);
                    row.add(idxLbl).width(28f).left();

                    Label nameLbl = new Label(entry.displayName, Styles.outlineLabel);
                    nameLbl.setColor(cat.color != null ? cat.color : Color.white);
                    nameLbl.setWrap(false);
                    nameLbl.setEllipsis(true);
                    row.add(nameLbl).growX().minWidth(0f).left().padRight(6f);

                    row.button(Icon.upSmall, Styles.clearNonei, () -> {
                        if(PaletteCustomization.moveUp(cat.name, defaults, allByKey.keySet(), idx)){
                            if(onChanged != null) onChanged.run();
                            rebuildAll[0].run();
                        }
                    }).disabled(i == 0).size(38f).padRight(2f);

                    row.button(Icon.downSmall, Styles.clearNonei, () -> {
                        if(PaletteCustomization.moveDown(cat.name, defaults, allByKey.keySet(), idx)){
                            if(onChanged != null) onChanged.run();
                            rebuildAll[0].run();
                        }
                    }).disabled(i == currentKeys.size() - 1).size(38f).padRight(2f);

                    row.button(Icon.cancelSmall, Styles.clearNonei, () -> {
                        if(PaletteCustomization.remove(cat.name, defaults, allByKey.keySet(), key)){
                            if(onChanged != null) onChanged.run();
                            rebuildAll[0].run();
                        }
                    }).size(38f);

                    listTable.add(row).growX().minWidth(0f).padBottom(4f).row();
                }
            }

            // Add statement button at the bottom of the list
            listTable.button(
                L10n.text("logicsugar.palette.customize.add", "+ Add Statement"),
                Icon.add, Styles.flatt, () -> {
                    showAddPicker(cat, defaults, allByKey, () -> {
                        if(onChanged != null) onChanged.run();
                        rebuildAll[0].run();
                    });
                }
            ).growX().height(48f).padTop(6f).row();
        };

        float dialogW = Core.graphics != null
            ? Math.min(540f, Math.max(320f, Core.graphics.getWidth() / arc.scene.ui.layout.Scl.scl(1f) - 40f))
            : 480f;
        float dialogH = Core.graphics != null
            ? Math.min(520f, Math.max(280f, Core.graphics.getHeight() / arc.scene.ui.layout.Scl.scl(1f) * 0.68f))
            : 440f;

        ScrollPane tabPane = new ScrollPane(catTabs, Styles.noBarPane);
        tabPane.setScrollingDisabled(false, true);
        tabPane.setFadeScrollBars(false);

        ScrollPane listPane = new ScrollPane(listTable, Styles.smallPane);
        listPane.setScrollingDisabled(true, false);
        listPane.setFadeScrollBars(false);

        dialog.cont.add(tabPane).width(dialogW).height(50f).padBottom(6f).row();
        dialog.cont.add(listPane).width(dialogW).height(dialogH).row();

        float btnW = Vars.mobile ? 112f : 185f;
        dialog.buttons.button("@back", Icon.left, dialog::hide).size(btnW, 64f)
            .self(c -> { c.get().getLabel().setWrap(false); c.get().getLabel().setEllipsis(true); });
        dialog.buttons.button(L10n.text("logicsugar.palette.customize.resetCat", "Reset Category"), Icon.refresh, () -> {
            PaletteCustomization.resetCategory(selectedCat[0].name);
            if(onChanged != null) onChanged.run();
            rebuildAll[0].run();
        }).size(btnW, 64f)
            .self(c -> { c.get().getLabel().setWrap(false); c.get().getLabel().setEllipsis(true); });
        dialog.buttons.button(L10n.text("logicsugar.palette.customize.resetAll", "Reset All"), Icon.trash, () -> {
            PaletteCustomization.resetAll();
            if(onChanged != null) onChanged.run();
            rebuildAll[0].run();
        }).size(btnW, 64f)
            .self(c -> { c.get().getLabel().setWrap(false); c.get().getLabel().setEllipsis(true); });

        rebuildAll[0].run();
        dialog.show();
    }

    private static void showAddPicker(LCategory targetCat, List<String> defaultKeys,
                                      Map<String, Entry> allByKey, Runnable onAdded){
        BaseDialog picker = new BaseDialog(L10n.text("logicsugar.palette.customize.addTitle", "Add Statement"));
        final String[] query = {""};
        Table content = new Table();
        content.top().left();

        Runnable[] rebuild = {() -> {}};
        rebuild[0] = () -> {
            content.clearChildren();
            List<String> existing = PaletteCustomization.resolveKeys(targetCat.name, defaultKeys, allByKey.keySet());
            List<String> hiddenDefaults = PaletteCustomization.hiddenDefaultKeys(targetCat.name, defaultKeys);
            String q = query[0].trim().toLowerCase(Locale.ROOT);

            // Section 1: Hidden statements originally belonging to this category
            List<Entry> hiddenMatches = new ArrayList<>();
            for(String key : hiddenDefaults){
                Entry e = allByKey.get(key);
                if(e != null && matches(e, q)) hiddenMatches.add(e);
            }
            if(!hiddenMatches.isEmpty()){
                Label hdr = new Label(L10n.text("logicsugar.palette.customize.hiddenSection", "Removed from this category"), Styles.defaultLabel);
                hdr.setColor(Color.gold);
                content.add(hdr).left().pad(4f, 4f, 4f, 4f).row();
                for(final Entry e : hiddenMatches){
                    addPickerRow(content, targetCat, defaultKeys, allByKey, e, picker, onAdded);
                }
            }

            // Section 2: Statements from other categories not yet in targetCat
            List<Entry> otherMatches = new ArrayList<>();
            for(Entry e : allByKey.values()){
                if(existing.contains(e.key) || hiddenDefaults.contains(e.key)) continue;
                if(matches(e, q)) otherMatches.add(e);
            }
            if(!otherMatches.isEmpty()){
                Label hdr = new Label(L10n.text("logicsugar.palette.customize.otherSection", "Other categories"), Styles.defaultLabel);
                hdr.setColor(Color.lightGray);
                content.add(hdr).left().pad(8f, 4f, 4f, 4f).row();
                for(final Entry e : otherMatches){
                    addPickerRow(content, targetCat, defaultKeys, allByKey, e, picker, onAdded);
                }
            }

            if(hiddenMatches.isEmpty() && otherMatches.isEmpty()){
                Label none = new Label(L10n.text("logicsugar.palette.customize.noAddable", "No available statements to add"), Styles.defaultLabel);
                none.setColor(Color.gray);
                content.add(none).pad(12f).row();
            }
        };

        float w = Core.graphics != null
            ? Math.min(480f, Math.max(300f, Core.graphics.getWidth() / arc.scene.ui.layout.Scl.scl(1f) - 60f))
            : 440f;
        float h = Core.graphics != null
            ? Math.min(440f, Math.max(240f, Core.graphics.getHeight() / arc.scene.ui.layout.Scl.scl(1f) * 0.6f))
            : 380f;

        picker.cont.table(s -> {
            s.image(Icon.zoom).padRight(6f);
            TextField field = s.field("", txt -> {
                query[0] = txt;
                rebuild[0].run();
            }).growX().get();
            field.setMessageText("@players.search");
        }).width(w).padBottom(6f).row();

        ScrollPane pane = new ScrollPane(content, Styles.smallPane);
        pane.setScrollingDisabled(true, false);
        picker.cont.add(pane).width(w).height(h).row();

        picker.addCloseButton();
        rebuild[0].run();
        picker.show();
    }

    private static void addPickerRow(Table parent, LCategory targetCat, List<String> defaultKeys,
                                     Map<String, Entry> allByKey, Entry entry, Dialog picker, Runnable onAdded){
        Table row = new Table(Tex.button);
        row.margin(4f, 8f, 4f, 6f);
        row.left();

        Label name = new Label(entry.displayName, Styles.outlineLabel);
        name.setColor(entry.defaultCategory != null && entry.defaultCategory.color != null
            ? entry.defaultCategory.color : Color.white);
        name.setWrap(false);
        name.setEllipsis(true);
        row.add(name).growX().minWidth(0f).left();

        if(entry.defaultCategory != null && entry.defaultCategory != targetCat){
            Label catTag = new Label(entry.defaultCategory.localized(), Styles.defaultLabel);
            catTag.setColor(Color.gray);
            catTag.setFontScale(0.78f);
            catTag.setAlignment(Align.right);
            row.add(catTag).padRight(8f);
        }

        row.button(Icon.addSmall, Styles.clearNonei, () -> {
            if(PaletteCustomization.add(targetCat.name, defaultKeys, allByKey.keySet(), entry.key)){
                if(onAdded != null) onAdded.run();
                picker.hide();
            }
        }).size(36f);

        parent.add(row).growX().minWidth(0f).padBottom(4f).row();
    }

    private static boolean matches(Entry e, String q){
        if(q == null || q.isEmpty()) return true;
        if(e.displayName != null && e.displayName.toLowerCase(Locale.ROOT).contains(q)) return true;
        if(e.example.name() != null && e.example.name().toLowerCase(Locale.ROOT).contains(q)) return true;
        if(e.example.typeName() != null && e.example.typeName().toLowerCase(Locale.ROOT).contains(q)) return true;
        if(e.defaultCategory != null && e.defaultCategory.localized().toLowerCase(Locale.ROOT).contains(q)) return true;
        return false;
    }
}

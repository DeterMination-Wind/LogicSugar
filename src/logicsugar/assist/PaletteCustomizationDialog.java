package logicsugar.assist;

import arc.Core;
import arc.func.Prov;
import arc.graphics.Color;
import arc.input.KeyCode;
import arc.math.geom.Vec2;
import arc.scene.Element;
import arc.scene.event.InputEvent;
import arc.scene.event.InputListener;
import arc.scene.event.Touchable;
import arc.scene.ui.Button;
import arc.scene.ui.Dialog;
import arc.scene.ui.Image;
import arc.scene.ui.Label;
import arc.scene.ui.ScrollPane;
import arc.scene.ui.TextButton;
import arc.scene.ui.TextField;
import arc.scene.ui.layout.Scl;
import arc.scene.ui.layout.Table;
import arc.util.Align;
import arc.util.Time;
import mindustry.Vars;
import mindustry.gen.Icon;
import mindustry.gen.LogicIO;
import mindustry.gen.Tex;
import mindustry.graphics.Pal;
import mindustry.logic.LCategory;
import mindustry.logic.LStatement;
import mindustry.logic.LStatements;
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
 * users can switch categories, reorder statements by long-pressing any row (or dragging the
 * {@code ≡} handle) as well as Up/Down buttons, remove/hide statements, add hidden or
 * cross-category statements, and reset to defaults.
 */
public final class PaletteCustomizationDialog{
    private static final long LONG_PRESS_MS = 260L;
    private static final float MOVE_SLOP_DP = 12f;
    private static final float EDGE_SCROLL_DP = 46f;
    private static final float EDGE_SCROLL_SPEED = 360f;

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

    private static final class DragSession{
        boolean active;
        int fromIndex = -1;
        int targetIndex = -1;
        float pointerStageY;
        float rowStageX;
        float rowWidth;
        float rowHeight;
        float rowStep;
        float[] baseY;
        Table sourceRow;
        Table ghost;
        Image slotHighlight;

        void cleanup(List<Table> rows){
            if(baseY != null && rows != null){
                for(int i = 0; i < Math.min(baseY.length, rows.size()); i++){
                    Table r = rows.get(i);
                    r.y = baseY[i];
                    r.color.a = 1f;
                }
            }
            if(sourceRow != null){
                sourceRow.color.a = 1f;
                sourceRow = null;
            }
            if(ghost != null){
                ghost.remove();
                ghost = null;
            }
            if(slotHighlight != null){
                slotHighlight.remove();
                slotHighlight = null;
            }
            baseY = null;
            active = false;
            fromIndex = -1;
            targetIndex = -1;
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

        ScrollPane tabPane = new ScrollPane(catTabs, Styles.noBarPane);
        tabPane.setScrollingDisabled(false, true);
        tabPane.setFadeScrollBars(false);

        ScrollPane listPane = new ScrollPane(listTable, Styles.smallPane);
        listPane.setScrollingDisabled(true, false);
        listPane.setFadeScrollBars(false);

        final DragSession drag = new DragSession();
        final List<Table> rowActors = new ArrayList<>();
        final Vec2 tmpVec = new Vec2();

        Runnable updateDropPreview = () -> {
            if(!drag.active || rowActors.isEmpty() || drag.baseY == null) return;

            // Keep ghost centered vertically on finger
            if(drag.ghost != null){
                Vec2 local = dialog.stageToLocalCoordinates(tmpVec.set(drag.rowStageX, drag.pointerStageY - drag.rowHeight * 0.5f));
                drag.ghost.setPosition(local.x, local.y);
                drag.ghost.toFront();
            }

            // Pick target slot from resting baseY centers in listTable coordinates (immune to animation flicker)
            float pointerLocalY = listTable.stageToLocalCoordinates(tmpVec.set(0f, drag.pointerStageY)).y;
            int bestSlot = drag.targetIndex >= 0 ? drag.targetIndex : drag.fromIndex;
            float bestDist = Float.MAX_VALUE;
            int count = Math.min(drag.baseY.length, rowActors.size());
            for(int s = 0; s < count; s++){
                float centerY = drag.baseY[s] + drag.rowHeight * 0.5f;
                float dist = Math.abs(pointerLocalY - centerY);
                if(dist < bestDist){
                    bestDist = dist;
                    bestSlot = s;
                }
            }
            drag.targetIndex = Math.max(0, Math.min(count - 1, bestSlot));

            // Position faint placeholder highlight in the opened gap slot
            if(drag.slotHighlight != null && drag.targetIndex < count){
                float slotStageY = listTable.localToStageCoordinates(tmpVec.set(0f, drag.baseY[drag.targetIndex])).y;
                Vec2 hlLocal = dialog.stageToLocalCoordinates(tmpVec.set(drag.rowStageX, slotStageY));
                drag.slotHighlight.setBounds(hlLocal.x, hlLocal.y, drag.rowWidth, drag.rowHeight);
                if(drag.ghost != null) drag.ghost.toFront();
            }
        };

        // Smooth live displacement ("拖动让位") + edge auto-scroll every frame while dragging
        dialog.update(() -> {
            if(!drag.active || drag.baseY == null) return;
            float dt = Core.graphics != null ? Core.graphics.getDeltaTime() : (1f / 60f);

            // 1. Edge auto-scroll near top/bottom of listPane
            float paneBottom = listPane.localToStageCoordinates(tmpVec.set(0f, 0f)).y;
            float paneTop = paneBottom + listPane.getHeight();
            float zone = Scl.scl(EDGE_SCROLL_DP);
            boolean scrolled = false;
            if(drag.pointerStageY > paneTop - zone){
                float ratio = Math.min(1f, (drag.pointerStageY - (paneTop - zone)) / Math.max(1f, zone));
                listPane.setScrollY(Math.max(0f, listPane.getScrollY() - EDGE_SCROLL_SPEED * ratio * dt));
                scrolled = true;
            }else if(drag.pointerStageY < paneBottom + zone){
                float ratio = Math.min(1f, ((paneBottom + zone) - drag.pointerStageY) / Math.max(1f, zone));
                listPane.setScrollY(Math.min(listPane.getMaxY(), listPane.getScrollY() + EDGE_SCROLL_SPEED * ratio * dt));
                scrolled = true;
            }
            if(scrolled){
                updateDropPreview.run();
            }

            // 2. Smoothly shift non-dragged rows out of the way to open a live gap at drag.targetIndex
            float alpha = Math.min(1f, dt * 18f);
            int count = Math.min(drag.baseY.length, rowActors.size());
            for(int i = 0; i < count; i++){
                Table r = rowActors.get(i);
                float desiredY;
                if(i == drag.fromIndex){
                    desiredY = drag.baseY[drag.targetIndex];
                }else if(drag.targetIndex > drag.fromIndex && i > drag.fromIndex && i <= drag.targetIndex){
                    desiredY = drag.baseY[i] + drag.rowStep;
                }else if(drag.targetIndex < drag.fromIndex && i >= drag.targetIndex && i < drag.fromIndex){
                    desiredY = drag.baseY[i] - drag.rowStep;
                }else{
                    desiredY = drag.baseY[i];
                }
                r.y += (desiredY - r.y) * alpha;
                if(Math.abs(desiredY - r.y) < 0.25f) r.y = desiredY;
            }
        });

        Runnable[] rebuildAll = {() -> {}};

        rebuildAll[0] = () -> {
            drag.cleanup(rowActors);
            rowActors.clear();
            float savedScrollY = listPane.getScrollY();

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
                    listPane.setScrollYForce(0f);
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
                    final Entry entry = allByKey.get(key);
                    if(entry == null) continue;

                    final Table row = new Table(Tex.button);
                    row.margin(4f, 6f, 4f, 6f);
                    row.left();
                    row.touchable = Touchable.enabled;

                    // Dedicated drag handle (starts drag immediately without waiting for long-press)
                    Label handleLbl = new Label("≡", Styles.defaultLabel);
                    handleLbl.setColor(Color.lightGray);
                    handleLbl.setFontScale(1.05f);
                    handleLbl.setAlignment(Align.center);
                    row.add(handleLbl).width(24f).padRight(2f);

                    Label idxLbl = new Label(String.valueOf(i + 1), Styles.defaultLabel);
                    idxLbl.setColor(Color.gray);
                    idxLbl.setFontScale(0.85f);
                    row.add(idxLbl).width(24f).left();

                    Label nameLbl = new Label(entry.displayName, Styles.outlineLabel);
                    nameLbl.setColor(cat.color != null ? cat.color : Color.white);
                    nameLbl.setWrap(false);
                    nameLbl.setEllipsis(true);
                    row.add(nameLbl).growX().minWidth(0f).left().padRight(4f);

                    row.button(Icon.upSmall, Styles.clearNonei, () -> {
                        if(PaletteCustomization.moveUp(cat.name, defaults, allByKey.keySet(), idx)){
                            if(onChanged != null) onChanged.run();
                            rebuildAll[0].run();
                        }
                    }).disabled(i == 0).size(34f).padRight(2f);

                    row.button(Icon.downSmall, Styles.clearNonei, () -> {
                        if(PaletteCustomization.moveDown(cat.name, defaults, allByKey.keySet(), idx)){
                            if(onChanged != null) onChanged.run();
                            rebuildAll[0].run();
                        }
                    }).disabled(i == currentKeys.size() - 1).size(34f).padRight(2f);

                    row.button(Icon.cancelSmall, Styles.clearNonei, () -> {
                        if(PaletteCustomization.remove(cat.name, defaults, allByKey.keySet(), key)){
                            if(onChanged != null) onChanged.run();
                            rebuildAll[0].run();
                        }
                    }).size(34f);

                    // Long-press anywhere on the row (or immediate drag on ≡ handle) to reorder
                    final boolean[] armed = {false};
                    final long[] downTime = {0L};
                    final float[] downStageX = {0f};
                    final float[] downStageY = {0f};

                    final InputListener[] listenerRef = {null};
                    Runnable startDragNow = () -> {
                        if(drag.active) return;
                        armed[0] = false;
                        drag.active = true;
                        drag.fromIndex = idx;
                        drag.targetIndex = idx;
                        drag.sourceRow = row;
                        Vec2 rowOrigin = row.localToStageCoordinates(tmpVec.set(0f, 0f));
                        drag.rowStageX = rowOrigin.x;
                        drag.rowWidth = row.getWidth();
                        drag.rowHeight = row.getHeight();
                        drag.baseY = new float[rowActors.size()];
                        for(int ri = 0; ri < rowActors.size(); ri++){
                            drag.baseY[ri] = rowActors.get(ri).y;
                        }
                        drag.rowStep = rowActors.size() >= 2
                            ? Math.abs(drag.baseY[0] - drag.baseY[1])
                            : (drag.rowHeight + Scl.scl(4f));
                        row.color.a = 0f;

                        listPane.cancel();
                        if(Core.scene != null && listenerRef[0] != null){
                            Core.scene.cancelTouchFocusExcept(listenerRef[0], row);
                        }

                        Image slotHl = new Image(Tex.whiteui);
                        slotHl.setColor(Pal.accent.r, Pal.accent.g, Pal.accent.b, 0.16f);
                        slotHl.touchable = Touchable.disabled;
                        dialog.addChild(slotHl);
                        drag.slotHighlight = slotHl;

                        Table ghost = new Table(Tex.buttonOver);
                        ghost.margin(4f, 8f, 4f, 8f);
                        ghost.left();
                        ghost.touchable = Touchable.disabled;
                        Label gHandle = new Label("≡", Styles.defaultLabel);
                        gHandle.setColor(Pal.accent);
                        ghost.add(gHandle).width(24f).padRight(4f);
                        Label gName = new Label(entry.displayName, Styles.outlineLabel);
                        gName.setColor(cat.color != null ? cat.color : Color.white);
                        gName.setWrap(false);
                        gName.setEllipsis(true);
                        ghost.add(gName).growX().minWidth(0f).left();
                        ghost.setSize(drag.rowWidth, drag.rowHeight);
                        dialog.addChild(ghost);
                        drag.ghost = ghost;

                        updateDropPreview.run();
                    };

                    InputListener dragListener = new InputListener(){
                        @Override
                        public boolean touchDown(InputEvent event, float x, float y, int pointer, KeyCode button){
                            if(pointer != 0 || drag.active) return false;
                            // Don't hijack clicks on Up / Down / Remove action buttons
                            for(Element cur = event.targetActor; cur != null && cur != row; cur = cur.parent){
                                if(cur instanceof Button) return false;
                            }
                            Vec2 st = row.localToStageCoordinates(tmpVec.set(x, y));
                            downStageX[0] = st.x;
                            downStageY[0] = st.y;
                            drag.pointerStageY = st.y;
                            downTime[0] = Time.millis();
                            armed[0] = true;

                            // Immediate drag when touching the left ≡ handle
                            if(event.targetActor == handleLbl || x <= Scl.scl(32f)){
                                startDragNow.run();
                                event.stop();
                            }
                            return true;
                        }

                        @Override
                        public void touchDragged(InputEvent event, float x, float y, int pointer){
                            if(pointer != 0) return;
                            Vec2 st = row.localToStageCoordinates(tmpVec.set(x, y));
                            drag.pointerStageY = st.y;
                            if(drag.active && drag.sourceRow == row){
                                updateDropPreview.run();
                                event.stop();
                                return;
                            }
                            if(armed[0]){
                                float dist = (float)Math.hypot(st.x - downStageX[0], st.y - downStageY[0]);
                                if(dist > Scl.scl(MOVE_SLOP_DP)){
                                    // User is scrolling the list rather than long-pressing
                                    armed[0] = false;
                                }else if(Time.timeSinceMillis(downTime[0]) >= LONG_PRESS_MS){
                                    startDragNow.run();
                                    event.stop();
                                }
                            }
                        }

                        @Override
                        public void touchUp(InputEvent event, float x, float y, int pointer, KeyCode button){
                            if(pointer != 0) return;
                            armed[0] = false;
                            if(drag.active && drag.sourceRow == row){
                                int from = drag.fromIndex;
                                int to = drag.targetIndex;
                                drag.cleanup(rowActors);
                                if(from != to && PaletteCustomization.moveTo(cat.name, defaults, allByKey.keySet(), from, to)){
                                    if(onChanged != null) onChanged.run();
                                    rebuildAll[0].run();
                                }
                                event.stop();
                            }
                        }
                    };
                    listenerRef[0] = dragListener;
                    row.addListener(dragListener);

                    // Fire long-press even if finger stays completely still
                    row.update(() -> {
                        if(armed[0] && !drag.active && Time.timeSinceMillis(downTime[0]) >= LONG_PRESS_MS){
                            startDragNow.run();
                        }
                    });

                    rowActors.add(row);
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

            if(savedScrollY > 0f){
                Core.app.post(() -> listPane.setScrollYForce(Math.min(savedScrollY, listPane.getMaxY())));
            }
        };

        float dialogW = Core.graphics != null
            ? Math.min(540f, Math.max(320f, Core.graphics.getWidth() / Scl.scl(1f) - 40f))
            : 480f;
        float dialogH = Core.graphics != null
            ? Math.min(520f, Math.max(280f, Core.graphics.getHeight() / Scl.scl(1f) * 0.65f))
            : 440f;

        dialog.cont.add(tabPane).width(dialogW).height(50f).padBottom(2f).row();
        Label hintLbl = new Label(
            L10n.text("logicsugar.palette.customize.dragHint", "Long-press any row or drag ≡ to reorder"),
            Styles.defaultLabel
        );
        hintLbl.setColor(Color.lightGray);
        hintLbl.setFontScale(0.78f);
        hintLbl.setAlignment(Align.center);
        dialog.cont.add(hintLbl).width(dialogW).padBottom(4f).row();
        dialog.cont.add(listPane).width(dialogW).height(dialogH).row();

        float btnW = Vars.mobile ? 112f : 185f;
        float fontScale = Vars.mobile ? 0.82f : 1f;
        addBottomButton(dialog.buttons, "@back", Icon.leftSmall, btnW, fontScale, () -> {
            drag.cleanup(rowActors);
            dialog.hide();
        });
        addBottomButton(dialog.buttons,
            L10n.text("logicsugar.palette.customize.resetCat", "Reset Category"),
            Icon.refreshSmall, btnW, fontScale, () -> {
                PaletteCustomization.resetCategory(selectedCat[0].name);
                if(onChanged != null) onChanged.run();
                rebuildAll[0].run();
            });
        addBottomButton(dialog.buttons,
            L10n.text("logicsugar.palette.customize.resetAll", "Reset All"),
            Icon.trashSmall, btnW, fontScale, () -> {
                PaletteCustomization.resetAll();
                if(onChanged != null) onChanged.run();
                rebuildAll[0].run();
            });

        rebuildAll[0].run();
        dialog.show();
    }

    private static void addBottomButton(Table buttons, String text, arc.scene.style.Drawable icon,
                                        float width, float fontScale, Runnable action){
        TextButton btn = buttons.button(text, icon, action).size(width, 58f).get();
        btn.getLabel().setFontScale(fontScale);
        btn.getLabel().setWrap(false);
        btn.getLabel().setEllipsis(true);
        if(!btn.getCells().isEmpty()){
            btn.getCells().first().size(Vars.mobile ? 20f : 26f).padRight(Vars.mobile ? 4f : 8f);
        }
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
            ? Math.min(480f, Math.max(300f, Core.graphics.getWidth() / Scl.scl(1f) - 60f))
            : 440f;
        float h = Core.graphics != null
            ? Math.min(440f, Math.max(240f, Core.graphics.getHeight() / Scl.scl(1f) * 0.6f))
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

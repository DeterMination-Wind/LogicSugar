package logicsugar.assist.ts.ui;

import arc.Core;
import arc.func.Cons;
import arc.graphics.Color;
import arc.input.KeyCode;
import arc.math.Mathf;
import arc.math.geom.Vec2;
import arc.scene.event.InputEvent;
import arc.scene.event.InputListener;
import arc.scene.ui.Label;
import arc.scene.ui.ScrollPane;
import arc.scene.ui.layout.Table;
import arc.util.Align;
import logicsugar.assist.ts.TsCompletionItem;
import logicsugar.assist.ts.TsZhGloss;
import mindustry.Vars;
import mindustry.gen.Tex;
import mindustry.graphics.Pal;
import mindustry.ui.Styles;

import java.util.Collections;
import java.util.List;

/**
 * Mindustry-styled floating autocomplete popup anchored near the caret.
 *
 * <p>Follows the cross-debate layout contract:
 * <ul>
 *   <li>Compact 3-element row: 3px category bar + tiny badge + label + short right-aligned type tag.</li>
 *   <li>Single-line signature &amp; detail footer at the bottom for the selected candidate.</li>
 *   <li>Consumes touch &amp; scroll events so underlying editor scroll does not bleed through.</li>
 * </ul>
 */
public class TsAutocompletePopup extends Table{
    private final Table listTable = new Table();
    private final ScrollPane listPane;
    private final Label footerLabel;
    private List<TsCompletionItem> items = Collections.emptyList();
    private int selectedIndex = 0;
    private Cons<TsCompletionItem> onSelect;
    private boolean interacting;

    public TsAutocompletePopup(Cons<TsCompletionItem> onSelect){
        this.onSelect = onSelect;
        setBackground(Styles.black8);
        visible = false;

        // Top accent hairline
        image(Tex.whiteui).color(Pal.accent).height(2f).growX().row();

        listPane = new ScrollPane(listTable, Styles.smallPane);
        listPane.setFadeScrollBars(false);
        listPane.setScrollingDisabled(true, false);
        add(listPane).growX().maxHeight(Vars.mobile ? 140f : 196f).row();

        // Bottom signature & wrapped detail footer
        footerLabel = new Label("", Styles.outlineLabel);
        footerLabel.setFontScale(0.78f);
        footerLabel.setColor(Pal.lightishGray);
        footerLabel.setWrap(true);
        table(Styles.black9, f -> {
            f.left().margin(4f, 6f, 4f, 6f);
            f.add(footerLabel).left().growX().minWidth(0f);
        }).growX().minHeight(24f);

        // Prevent scroll/touch bleed-through to editor behind popup
        addListener(new InputListener(){
            @Override
            public boolean touchDown(InputEvent event, float x, float y, int pointer, KeyCode button){
                interacting = true;
                event.stop();
                return true;
            }

            @Override
            public void touchUp(InputEvent event, float x, float y, int pointer, KeyCode button){
                interacting = false;
            }

            @Override
            public boolean scrolled(InputEvent event, float x, float y, float amountX, float amountY){
                event.stop();
                return true;
            }
        });
    }

    public boolean isInteracting(){
        return interacting;
    }

    public boolean isShowing(){
        return visible && !items.isEmpty();
    }

    public void show(List<TsCompletionItem> candidates, Vec2 caretStagePos){
        if(candidates == null || candidates.isEmpty()){
            hidePopup();
            return;
        }
        this.items = candidates;
        this.selectedIndex = 0;
        rebuildRows();
        updateFooter();

        boolean zhMode = isChineseLocale();
        float popupW = Vars.mobile
            ? Math.min(zhMode ? 340f : 280f, (Core.scene != null ? Core.scene.getWidth() : 360f) - 16f)
            : (zhMode ? 430f : 310f);
        setWidth(popupW);
        pack();
        setWidth(popupW);

        float stageW = Core.scene != null ? Core.scene.getWidth() : 800f;
        float stageH = Core.scene != null ? Core.scene.getHeight() : 600f;
        float px = Mathf.clamp(caretStagePos.x, 8f, Math.max(8f, stageW - getWidth() - 8f));
        float py = caretStagePos.y - getHeight() - 4f;
        if(py < 8f){
            py = Math.min(stageH - getHeight() - 8f, caretStagePos.y + 24f);
        }
        setPosition(px, py);
        visible = true;
        toFront();
    }

    public void hidePopup(){
        visible = false;
        items = Collections.emptyList();
    }

    public boolean handleKeyDown(KeyCode key){
        if(!isShowing()) return false;
        if(key == KeyCode.down){
            selectedIndex = (selectedIndex + 1) % items.size();
            rebuildRows();
            updateFooter();
            listPane.setScrollY(Math.max(0f, selectedIndex * arc.scene.ui.layout.Scl.scl(26f) - arc.scene.ui.layout.Scl.scl(52f)));
            return true;
        }
        if(key == KeyCode.up){
            selectedIndex = (selectedIndex - 1 + items.size()) % items.size();
            rebuildRows();
            updateFooter();
            listPane.setScrollY(Math.max(0f, selectedIndex * arc.scene.ui.layout.Scl.scl(26f) - arc.scene.ui.layout.Scl.scl(52f)));
            return true;
        }
        if(key == KeyCode.enter || key == KeyCode.tab){
            commitSelected();
            return true;
        }
        if(key == KeyCode.escape){
            hidePopup();
            return true;
        }
        return false;
    }

    public void commitSelected(){
        if(!isShowing()) return;
        TsCompletionItem item = items.get(Mathf.clamp(selectedIndex, 0, items.size() - 1));
        hidePopup();
        if(onSelect != null) onSelect.get(item);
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

    private void rebuildRows(){
        listTable.clearChildren();
        listTable.top().left();
        boolean zhMode = isChineseLocale();
        for(int i = 0; i < items.size(); i++){
            final int idx = i;
            final TsCompletionItem item = items.get(i);
            boolean sel = (i == selectedIndex);
            Table row = new Table(sel ? Styles.black6 : Styles.none);
            row.left();
            row.image(Tex.whiteui).color(colorForKind(item.kind)).width(3f).growY().padRight(4f);
            Label badge = new Label(item.kind.badge, Styles.outlineLabel);
            badge.setFontScale(0.72f);
            badge.setColor(colorForKind(item.kind));
            row.add(badge).width(28f).left().padRight(4f);

            Label name = new Label(escapeMarkup(item.label), Styles.defaultLabel);
            name.setFontScale(0.9f);
            name.setColor(sel ? Pal.accent : Color.white);
            name.setEllipsis(true);
            row.add(name).left().growX().minWidth(0f).padRight(6f);

            if(zhMode){
                String gloss = TsZhGloss.lookup(item);
                if(gloss != null && !gloss.isEmpty()){
                    Label zhLbl = new Label(escapeMarkup(gloss), Styles.defaultLabel);
                    zhLbl.setFontScale(0.78f);
                    zhLbl.setColor(Pal.lightishGray);
                    zhLbl.setAlignment(Align.right);
                    zhLbl.setEllipsis(true);
                    row.add(zhLbl).width(80f).right().padRight(6f);
                }
            }

            Label tag = new Label(escapeMarkup(item.typeTag), Styles.defaultLabel);
            tag.setFontScale(0.78f);
            tag.setColor(Pal.gray);
            tag.setAlignment(Align.right);
            tag.setEllipsis(true);
            row.add(tag).width(68f).right().padRight(4f);

            row.clicked(() -> {
                selectedIndex = idx;
                commitSelected();
            });
            listTable.add(row).growX().height(26f).row();
        }
    }

    private void updateFooter(){
        if(items.isEmpty()){
            footerLabel.setText("");
            return;
        }
        TsCompletionItem sel = items.get(Mathf.clamp(selectedIndex, 0, items.size() - 1));
        String text = sel.signature.isEmpty() ? sel.label : sel.signature;
        String desc = isChineseLocale() ? TsZhGloss.detail(sel) : sel.detail;
        if(desc != null && !desc.isEmpty()){
            text = text + " — " + desc;
        }
        footerLabel.setText(escapeMarkup(text));
        invalidateHierarchy();
    }

    private static Color colorForKind(TsCompletionItem.Kind kind){
        switch(kind){
            case NAMESPACE: return Color.valueOf("6bb2b2");
            case COMMAND:
            case SUBCOMMAND:
            case FUNC: return Pal.accent;
            case KEYWORD:
            case SNIPPET: return Color.valueOf("d4816b");
            case TYPE: return Color.valueOf("877bad");
            case AT_VAR:
            case CONSTANT:
            case SENSOR: return Pal.heal;
            default: return Color.lightGray;
        }
    }
    private static String escapeMarkup(String s){
        return s == null ? "" : s.replace("[", "[[");
    }

}

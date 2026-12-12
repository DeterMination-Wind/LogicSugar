package logicsugar.assist.ts.ui;

import arc.Core;
import arc.func.Cons;
import arc.graphics.Color;
import arc.input.KeyCode;
import arc.math.Mathf;
import arc.math.geom.Vec2;
import arc.scene.event.InputEvent;
import arc.scene.event.InputListener;
import arc.scene.event.Touchable;
import arc.scene.ui.Button;
import arc.scene.ui.Label;
import arc.scene.ui.ScrollPane;
import arc.scene.ui.layout.Scl;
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
 * <p>Touch contract:
 * <ul>
 *   <li>Popup, list container, footer, and every candidate row explicitly use
 *       {@link Touchable#enabled} so taps anywhere inside the popup bounds are consumed by
 *       the popup and never bleed through to the {@link CodeTextArea} behind it.</li>
 *   <li>On mobile, uses larger touch targets (40dp rows), wider viewport-fitted HUD width,
 *       larger fonts, and generous ScrollPane tap tolerance so tapping a candidate reliably
 *       commits it.</li>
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
    private float targetPopupWidth = 0f;

    public TsAutocompletePopup(Cons<TsCompletionItem> onSelect){
        this.onSelect = onSelect;
        setBackground(((arc.scene.style.TextureRegionDrawable)Tex.whiteui).tint(Color.valueOf("12161eff")));
        this.touchable = Touchable.enabled;
        this.listTable.touchable = Touchable.enabled;
        visible = false;

        // Top accent hairline
        image(Tex.whiteui).color(Pal.accent).height(2f).growX().row();

        listPane = new ScrollPane(listTable, Styles.smallPane);
        listPane.setFadeScrollBars(false);
        listPane.setScrollingDisabled(true, false);
        listPane.setCancelTouchFocus(false);
        if(Vars.mobile){
            listPane.setFlickScrollTapSquareSize(Scl.scl(24f));
        }
        add(listPane).growX().minWidth(0f).maxHeight(Vars.mobile ? 210f : 196f).row();

        // Bottom signature & wrapped detail footer
        footerLabel = new Label("", Styles.outlineLabel);
        footerLabel.setFontScale(Vars.mobile ? 0.90f : 0.78f);
        footerLabel.setColor(Pal.lightishGray);
        footerLabel.setWrap(true);
        table(Styles.black9, f -> {
            f.touchable = Touchable.enabled;
            f.left().margin(Vars.mobile ? 6f : 4f, 8f, Vars.mobile ? 6f : 4f, 8f);
            f.add(footerLabel).left().growX().minWidth(0f);
        }).growX().minWidth(0f).minHeight(Vars.mobile ? 32f : 24f);

        // Track interaction in capture phase without stopping child Button clicks,
        // and consume any background/footer touches in bubble phase so they never reach CodeTextArea.
        addCaptureListener(new InputListener(){
            @Override
            public boolean touchDown(InputEvent event, float x, float y, int pointer, KeyCode button){
                interacting = true;
                return false;
            }

            @Override
            public void touchUp(InputEvent event, float x, float y, int pointer, KeyCode button){
                interacting = false;
            }
        });
        addListener(new InputListener(){
            @Override
            public boolean touchDown(InputEvent event, float x, float y, int pointer, KeyCode button){
                interacting = true;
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

    @Override
    public float getPrefWidth(){
        return targetPopupWidth > 0f ? targetPopupWidth : super.getPrefWidth();
    }

    public boolean isInteracting(){
        if(interacting && (Core.input == null || !Core.input.isTouched())){
            interacting = false;
        }
        return interacting;
    }

    public boolean isShowing(){
        return visible && !items.isEmpty();
    }

    public float getRowHeightUnit(){
        return Vars.mobile ? 40f : 26f;
    }

    public void show(List<TsCompletionItem> candidates, Vec2 caretStagePos){
        if(candidates == null || candidates.isEmpty()){
            hidePopup();
            return;
        }
        this.items = candidates;
        this.selectedIndex = 0;

        boolean zhMode = isChineseLocale();
        float stageW = Core.scene != null ? Core.scene.getWidth()
            : (parent != null && parent.getWidth() > 0f ? parent.getWidth() : Scl.scl(800f));
        float stageH = Core.scene != null ? Core.scene.getHeight()
            : (parent != null && parent.getHeight() > 0f ? parent.getHeight() : Scl.scl(600f));
        float margin = Scl.scl(6f);
        float desiredW = Vars.mobile
            ? Math.min(Scl.scl(460f), stageW - margin * 2f)
            : Scl.scl(zhMode ? 480f : 320f);
        float popupW = Math.min(desiredW, Math.max(Scl.scl(220f), stageW - margin * 2f));
        this.targetPopupWidth = popupW;

        rebuildRows();
        updateFooter();

        setWidth(popupW);
        invalidateHierarchy();
        pack();
        setWidth(popupW);
        layout();

        float imeBottom = 0f;
        int kbPx = MobileImeBridge.get().getKeyboardHeightPx();
        if(kbPx > 0 && Core.scene != null && Core.graphics != null){
            imeBottom = kbPx * (stageH / Math.max(1f, Core.graphics.getHeight()));
        }
        float minY = imeBottom + margin;

        float px = Mathf.clamp(caretStagePos.x, margin, Math.max(margin, stageW - getWidth() - margin));
        float py = caretStagePos.y - getHeight() - Scl.scl(4f);
        if(py < minY){
            py = Math.min(stageH - getHeight() - margin, caretStagePos.y + Scl.scl(24f));
            py = Math.max(minY, py);
        }
        setPosition(px, py);
        visible = true;
        toFront();
    }

    public void hidePopup(){
        visible = false;
        interacting = false;
        items = Collections.emptyList();
    }

    public boolean handleKeyDown(KeyCode key){
        if(!isShowing()) return false;
        float rowH = Scl.scl(getRowHeightUnit());
        if(key == KeyCode.down){
            selectedIndex = (selectedIndex + 1) % items.size();
            rebuildRows();
            updateFooter();
            listPane.setScrollY(Math.max(0f, selectedIndex * rowH - rowH * 2f));
            return true;
        }
        if(key == KeyCode.up){
            selectedIndex = (selectedIndex - 1 + items.size()) % items.size();
            rebuildRows();
            updateFooter();
            listPane.setScrollY(Math.max(0f, selectedIndex * rowH - rowH * 2f));
            return true;
        }
        if(key == KeyCode.tab){
            commitSelected();
            return true;
        }
        if(key == KeyCode.enter){
            if(logicsugar.assist.autocomplete.AutocompleteController.isAcceptEnterEnabled()){
                commitSelected();
                return true;
            }
            hidePopup();
            return false;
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
        float rowH = getRowHeightUnit();
        float badgeW = 28f;
        float zhMaxW = Vars.mobile ? 144f : 136f;
        float tagMaxW = Vars.mobile ? 76f : 82f;
        float rightPad = Vars.mobile ? 14f : 8f;

        for(int i = 0; i < items.size(); i++){
            final int idx = i;
            final TsCompletionItem item = items.get(i);
            boolean sel = (i == selectedIndex);

            Button row = new Button(Styles.cleart);
            row.touchable = Touchable.enabled;
            row.setBackground(sel ? Styles.black6 : Styles.none);
            row.left();
            row.image(Tex.whiteui).color(colorForKind(item.kind)).width(4f).growY().padRight(6f);

            Label badge = new Label(item.kind.badge, Styles.outlineLabel);
            badge.setFontScale(Vars.mobile ? 0.82f : 0.72f);
            badge.setColor(colorForKind(item.kind));
            row.add(badge).width(badgeW).left().padRight(5f);

            Label name = new Label(escapeMarkup(item.label), Styles.defaultLabel);
            name.setFontScale(Vars.mobile ? 1.0f : 0.9f);
            name.setColor(sel ? Pal.accent : Color.white);
            name.setEllipsis(true);
            row.add(name).left().growX().minWidth(0f).padRight(6f);

            if(zhMode){
                String gloss = TsZhGloss.lookup(item);
                if(gloss != null && !gloss.isEmpty()){
                    Label zhLbl = new Label(escapeMarkup(gloss), Styles.defaultLabel);
                    zhLbl.setFontScale(Vars.mobile ? 0.88f : 0.78f);
                    zhLbl.setColor(Pal.lightishGray);
                    zhLbl.setAlignment(Align.right);
                    zhLbl.setWrap(false);
                    zhLbl.setEllipsis(true);
                    row.add(zhLbl).right().minWidth(0f).maxWidth(zhMaxW).padRight(6f);
                }
            }

            Label tag = new Label(escapeMarkup(item.typeTag), Styles.defaultLabel);
            tag.setFontScale(Vars.mobile ? 0.84f : 0.78f);
            tag.setColor(Pal.gray);
            tag.setAlignment(Align.right);
            tag.setWrap(false);
            tag.setEllipsis(true);
            row.add(tag).right().minWidth(0f).maxWidth(tagMaxW).padRight(rightPad);

            row.clicked(() -> {
                selectedIndex = idx;
                commitSelected();
            });
            listTable.add(row).growX().minWidth(0f).height(rowH).row();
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

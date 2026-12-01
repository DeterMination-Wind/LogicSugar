package logicsugar.assist.ts.ui;

import arc.Core;
import arc.func.Cons;
import arc.graphics.Color;
import arc.input.KeyCode;
import arc.math.Mathf;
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
import mindustry.gen.Tex;
import mindustry.graphics.Pal;
import mindustry.ui.Styles;

import java.util.Collections;
import java.util.List;

/**
 * Workbench-style top-docked horizontal completion chip strip for mobile code mode.
 *
 * <p>Replaces floating cursor-anchored popups on mobile:
 * <ul>
 *   <li>Row 1: horizontally scrollable pill chips (category bar + identifier + Chinese short gloss).</li>
 *   <li>Row 2: single-line signature &amp; description for the active candidate.</li>
 *   <li>Row 3: compact drag/tap collapse handle that remembers {@code dismissedLine} until the caret
 *       moves to another line or autocomplete is explicitly triggered.</li>
 * </ul>
 * Never steals {@code keyboardFocus} from {@link CodeTextArea} so the soft keyboard stays open
 * without flickering.</p>
 */
public class TsMobileCompletionBar extends Table{
    private static final Color CHIP_ACTIVE_BG = new Color(0.18f, 0.25f, 0.34f, 0.96f);
    private static final Color CHIP_BG = new Color(0.12f, 0.14f, 0.17f, 0.94f);
    private static final Color BAR_BG = new Color(0.08f, 0.09f, 0.11f, 0.96f);

    private final Table chipRow = new Table();
    private final ScrollPane chipPane;
    private final Label detailLabel;
    private final Cons<TsCompletionItem> onSelect;
    private final Runnable onVisibilityChanged;

    private List<TsCompletionItem> items = Collections.emptyList();
    private int selectedIndex = 0;
    private int dismissedLine = -1;
    private int activeLine = -1;

    public TsMobileCompletionBar(Cons<TsCompletionItem> onSelect, Runnable onVisibilityChanged){
        this.onSelect = onSelect;
        this.onVisibilityChanged = onVisibilityChanged;
        this.touchable = Touchable.enabled;
        this.chipRow.touchable = Touchable.enabled;
        setBackground(Styles.black8);
        visible = false;

        // Top hairline
        image(Tex.whiteui).color(Pal.gray).height(1f).growX().row();

        // Row 1: Horizontal scrollable candidate chips
        chipPane = new ScrollPane(chipRow, Styles.smallPane);
        chipPane.setFadeScrollBars(true);
        chipPane.setScrollingDisabled(false, true);
        chipPane.setCancelTouchFocus(false);
        chipPane.setFlickScrollTapSquareSize(Scl.scl(24f));
        add(chipPane).growX().minWidth(0f).height(44f).pad(4f, 6f, 2f, 6f).row();

        // Row 2: Single-line description bar
        detailLabel = new Label("", Styles.defaultLabel);
        detailLabel.setFontScale(0.82f);
        detailLabel.setColor(Pal.lightishGray);
        detailLabel.setEllipsis(true);

        table(Styles.black9, detail -> {
            detail.touchable = Touchable.enabled;
            detail.left().margin(2f, 8f, 2f, 8f);
            detail.add(detailLabel).left().growX().minWidth(0f).padRight(6f);
            Label chevron = new Label(">", Styles.outlineLabel);
            chevron.setFontScale(0.82f);
            chevron.setColor(Pal.gray);
            detail.add(chevron).right();
        }).growX().minWidth(0f).height(24f).row();

        // Row 3: Compact collapse handle (tap to collapse for current line)
        Button handleBtn = new Button(Styles.cleart);
        handleBtn.touchable = Touchable.enabled;
        handleBtn.image(Tex.whiteui).color(Pal.gray).size(36f, 3f);
        handleBtn.clicked(() -> {
            dismissedLine = activeLine;
            hideBar();
        });
        add(handleBtn).growX().minWidth(0f).height(16f).row();

        // Bottom accent separator
        image(Tex.whiteui).color(Pal.gray).height(1f).growX();

        // Consume any stray background touch so it never leaks to the code editor
        addListener(new InputListener(){
            @Override
            public boolean touchDown(InputEvent event, float x, float y, int pointer, KeyCode button){
                return true;
            }
        });
    }

    public boolean isShowing(){
        return visible && !items.isEmpty();
    }

    public int getDismissedLine(){
        return dismissedLine;
    }

    public void resetDismissedLine(){
        dismissedLine = -1;
    }

    public void show(List<TsCompletionItem> candidates, int currentLine, boolean forced){
        this.activeLine = currentLine;
        if(forced){
            dismissedLine = -1;
        }else if(dismissedLine == currentLine && currentLine > 0){
            hideBar();
            return;
        }
        if(candidates == null || candidates.isEmpty()){
            hideBar();
            return;
        }
        if(dismissedLine != -1 && dismissedLine != currentLine){
            dismissedLine = -1;
        }

        boolean wasVisible = visible;
        this.items = candidates;
        this.selectedIndex = 0;
        rebuildChips();
        updateDetail();
        chipPane.setScrollX(0f);
        visible = true;
        invalidateHierarchy();
        if(!wasVisible && onVisibilityChanged != null){
            onVisibilityChanged.run();
        }
    }

    public void hideBar(){
        boolean wasVisible = visible;
        visible = false;
        items = Collections.emptyList();
        chipRow.clearChildren();
        detailLabel.setText("");
        if(wasVisible){
            invalidateHierarchy();
            if(onVisibilityChanged != null){
                onVisibilityChanged.run();
            }
        }
    }

    public boolean handleKeyDown(KeyCode key){
        if(!isShowing()) return false;
        if(key == KeyCode.down || key == KeyCode.right){
            selectedIndex = (selectedIndex + 1) % items.size();
            rebuildChips();
            updateDetail();
            return true;
        }
        if(key == KeyCode.up || key == KeyCode.left){
            selectedIndex = (selectedIndex - 1 + items.size()) % items.size();
            rebuildChips();
            updateDetail();
            return true;
        }
        if(key == KeyCode.enter || key == KeyCode.tab){
            commitSelected();
            return true;
        }
        if(key == KeyCode.escape){
            dismissedLine = activeLine;
            hideBar();
            return true;
        }
        return false;
    }

    public void commitSelected(){
        if(!isShowing()) return;
        TsCompletionItem item = items.get(Mathf.clamp(selectedIndex, 0, items.size() - 1));
        hideBar();
        if(onSelect != null) onSelect.get(item);
    }

    private void rebuildChips(){
        chipRow.clearChildren();
        chipRow.left();
        boolean zhMode = isChineseLocale();
        int limit = Math.min(items.size(), 24);
        for(int i = 0; i < limit; i++){
            final int idx = i;
            final TsCompletionItem item = items.get(i);
            boolean sel = (i == selectedIndex);

            Button chip = new Button(sel ? Styles.flatBordert : Styles.cleart);
            chip.touchable = Touchable.enabled;
            chip.setBackground(sel ? Styles.black6 : Styles.black9);
            chip.left().margin(4f, 8f, 4f, 10f);

            // Left category accent bar
            chip.image(Tex.whiteui).color(colorForKind(item.kind)).width(3f).growY().padRight(6f);

            // Candidate identifier
            Label name = new Label(escapeMarkup(item.label), Styles.defaultLabel);
            name.setFontScale(0.95f);
            name.setColor(sel ? Pal.accent : Color.white);
            chip.add(name).left().padRight(6f);

            // Chinese short gloss (or type tag in non-zh locales)
            String secondary = zhMode ? TsZhGloss.lookup(item) : item.typeTag;
            if((secondary == null || secondary.isEmpty()) && item.typeTag != null){
                secondary = item.typeTag;
            }
            if(secondary != null && !secondary.isEmpty()){
                Label gloss = new Label(escapeMarkup(secondary), Styles.defaultLabel);
                gloss.setFontScale(0.80f);
                gloss.setColor(Pal.lightishGray);
                gloss.setAlignment(Align.right);
                chip.add(gloss).right();
            }

            chip.clicked(() -> {
                selectedIndex = idx;
                commitSelected();
            });
            chipRow.add(chip).height(38f).padRight(6f);
        }
    }

    private void updateDetail(){
        if(items.isEmpty()){
            detailLabel.setText("");
            return;
        }
        TsCompletionItem sel = items.get(Mathf.clamp(selectedIndex, 0, items.size() - 1));
        String text = sel.signature.isEmpty() ? sel.label : sel.signature;
        String desc = isChineseLocale() ? TsZhGloss.detail(sel) : sel.detail;
        if(desc != null && !desc.isEmpty()){
            text = text + " — " + desc;
        }
        detailLabel.setText(escapeMarkup(text));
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

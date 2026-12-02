package logicsugar.assist.ts.ui;

import arc.Core;
import arc.func.Cons;
import arc.graphics.Color;
import arc.graphics.g2d.Draw;
import arc.input.KeyCode;
import arc.math.Mathf;
import arc.scene.event.InputEvent;
import arc.scene.event.InputListener;
import arc.scene.event.Touchable;
import arc.scene.style.Drawable;
import arc.scene.ui.Button;
import arc.scene.ui.Label;
import arc.scene.ui.ScrollPane;
import arc.scene.ui.layout.Scl;
import arc.scene.ui.layout.Table;
import arc.util.Align;
import logicsugar.assist.L10n;
import logicsugar.assist.ts.TsCompletionItem;
import logicsugar.assist.ts.TsZhGloss;
import mindustry.gen.Tex;
import mindustry.graphics.Pal;
import mindustry.ui.Styles;
import mindustry.ui.dialogs.BaseDialog;

import java.util.Collections;
import java.util.List;

/**
 * Rustwright-style top-docked horizontal completion ribbon for mobile code mode.
 *
 * <p>Mirrors Rustwright's {@code IniAssist.Popup} compact ribbon:
 * <ul>
 *   <li>Row 1: horizontally scrollable dark pill chips ({@code #2A2B2E}, selected {@code #353942}
 *       with {@code #4C9CF0} border and 2.5dp left accent bar).</li>
 *   <li>Row 2: single-line signature &amp; description bar with a right chevron; tapping opens
 *       a full detail dialog.</li>
 *   <li>Row 3: compact centered pill collapse handle that remembers {@code dismissedLine} until
 *       the caret moves to another line or autocomplete is explicitly triggered.</li>
 * </ul>
 * Never steals {@code keyboardFocus} from {@link CodeTextArea} so the soft keyboard stays open
 * without flickering.</p>
 */
public class TsMobileCompletionBar extends Table{
    private static final Color BAR_BG = Color.valueOf("18191d");
    private static final Color DETAIL_BG = Color.valueOf("15161a");
    private static final Color PILL_BG = Color.valueOf("2a2b2e");
    private static final Color PILL_SELECTED_BG = Color.valueOf("353942");
    private static final Color HIT_BLUE = Color.valueOf("4c9cf0");
    private static final Color DIVIDER = Color.valueOf("2e3138");
    private static final Color MUTED = Color.valueOf("9aa1ad");
    private static final Color HANDLE_COLOR = Color.valueOf("505560");

    private final Drawable barBgDrawable;
    private final Drawable detailBgDrawable;
    private final Drawable pillBgDrawable;
    private final Drawable pillSelectedBgDrawable;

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
        this.barBgDrawable = solidDrawable(BAR_BG);
        this.detailBgDrawable = solidDrawable(DETAIL_BG);
        this.pillBgDrawable = solidDrawable(PILL_BG);
        this.pillSelectedBgDrawable = solidDrawable(PILL_SELECTED_BG);

        this.touchable = Touchable.enabled;
        this.chipRow.touchable = Touchable.enabled;
        setBackground(barBgDrawable);
        visible = false;

        // Row 1: Horizontal scrollable candidate pills
        ScrollPane.ScrollPaneStyle bareScroll = new ScrollPane.ScrollPaneStyle();
        chipPane = new ScrollPane(chipRow, bareScroll);
        chipPane.setFadeScrollBars(true);
        chipPane.setScrollingDisabled(false, true);
        chipPane.setOverscroll(false, false);
        chipPane.setCancelTouchFocus(false);
        chipPane.setFlickScrollTapSquareSize(Scl.scl(24f));
        add(chipPane).growX().minWidth(0f).height(40f).pad(4f, 8f, 2f, 8f).row();

        // Row 2: Single-line description bar (tappable to open full detail dialog)
        detailLabel = new Label("", Styles.defaultLabel);
        detailLabel.setFontScale(0.80f);
        detailLabel.setColor(MUTED);
        detailLabel.setEllipsis(true);
        detailLabel.setWrap(false);

        Button detailBtn = new Button(Styles.cleart);
        detailBtn.touchable = Touchable.enabled;
        detailBtn.setBackground(detailBgDrawable);
        detailBtn.left().margin(2f, 10f, 2f, 8f);
        detailBtn.add(detailLabel).left().growX().minWidth(0f).padRight(6f);
        Label chevron = new Label(">", Styles.defaultLabel);
        chevron.setFontScale(0.82f);
        chevron.setColor(MUTED);
        detailBtn.add(chevron).right();
        detailBtn.clicked(this::openSelectedDetail);
        add(detailBtn).growX().minWidth(0f).height(24f).row();

        // Row 3: Compact collapse handle (tap to collapse for current line)
        Button handleBtn = new Button(Styles.cleart);
        handleBtn.touchable = Touchable.enabled;
        handleBtn.image(Tex.whiteui).color(HANDLE_COLOR).size(36f, 3f);
        handleBtn.clicked(() -> {
            dismissedLine = activeLine;
            hideBar();
        });
        add(handleBtn).growX().minWidth(0f).height(14f).row();

        // Bottom hairline divider
        image(Tex.whiteui).color(DIVIDER).height(1f).growX();

        // Consume stray background touches so they never leak to the code editor
        addListener(new InputListener(){
            @Override
            public boolean touchDown(InputEvent event, float x, float y, int pointer, KeyCode button){
                return true;
            }
        });
    }

    private static Drawable solidDrawable(Color color){
        return Tex.whiteui != null ? ((arc.scene.style.TextureRegionDrawable)Tex.whiteui).tint(color) : Styles.black8;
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

    private void openSelectedDetail(){
        if(items.isEmpty()) return;
        TsCompletionItem sel = items.get(Mathf.clamp(selectedIndex, 0, items.size() - 1));
        BaseDialog dlg = new BaseDialog(sel.label);
        dlg.cont.table(body -> {
            body.left().top().margin(10f);
            if(sel.signature != null && !sel.signature.isEmpty()){
                Label sig = new Label(escapeMarkup(sel.signature), Styles.outlineLabel);
                sig.setColor(Pal.accent);
                sig.setWrap(true);
                body.add(sig).growX().left().padBottom(8f).row();
            }
            String desc = isChineseLocale() ? TsZhGloss.detail(sel) : sel.detail;
            if((desc == null || desc.isEmpty()) && sel.detail != null) desc = sel.detail;
            if(desc != null && !desc.isEmpty()){
                Label dl = new Label(escapeMarkup(desc), Styles.defaultLabel);
                dl.setColor(Color.lightGray);
                dl.setWrap(true);
                body.add(dl).growX().left();
            }
        }).width(Math.min(420f, Core.scene != null ? Core.scene.getWidth() / Math.max(0.5f, Scl.scl(1f)) - 48f : 340f));
        dlg.addCloseButton();
        dlg.show();
    }

    private void rebuildChips(){
        chipRow.clearChildren();
        chipRow.left();
        boolean zhMode = isChineseLocale();
        int limit = Math.min(items.size(), 24);
        for(int i = 0; i < limit; i++){
            final int idx = i;
            final TsCompletionItem item = items.get(i);
            final boolean sel = (i == selectedIndex);
            final Color kindColor = colorForKind(item.kind);

            Button chip = new Button(Styles.cleart){
                @Override
                protected void drawBackground(float bx, float by){
                    super.drawBackground(bx, by);
                    if(Tex.whiteui == null) return;
                    float bw = Math.max(1f, Scl.scl(1.2f));
                    if(sel){
                        // Rustwright-style blue border + inner left indicator bar
                        Draw.color(HIT_BLUE, color.a * parentAlpha);
                        Tex.whiteui.draw(bx, by, width, bw);
                        Tex.whiteui.draw(bx, by + height - bw, width, bw);
                        Tex.whiteui.draw(bx, by, bw, height);
                        Tex.whiteui.draw(bx + width - bw, by, bw, height);
                        float barW = Math.max(2f, Scl.scl(2.5f));
                        float inset = Scl.scl(6f);
                        Tex.whiteui.draw(bx + Scl.scl(4f), by + inset, barW, Math.max(2f, height - inset * 2f));
                    }else{
                        float barW = Math.max(2f, Scl.scl(2f));
                        float inset = Scl.scl(7f);
                        Draw.color(kindColor, 0.85f * color.a * parentAlpha);
                        Tex.whiteui.draw(bx + Scl.scl(4f), by + inset, barW, Math.max(2f, height - inset * 2f));
                    }
                    Draw.color();
                }
            };
            chip.touchable = Touchable.enabled;
            chip.setBackground(sel ? pillSelectedBgDrawable : pillBgDrawable);
            chip.left().margin(4f, 11f, 4f, 10f);

            // Candidate identifier
            Label name = new Label(escapeMarkup(item.label), Styles.defaultLabel);
            name.setFontScale(0.92f);
            name.setColor(Color.white);
            name.setWrap(false);
            chip.add(name).left().padRight(6f);

            // Chinese short gloss (or type tag in non-zh locales)
            String secondary = zhMode ? TsZhGloss.lookup(item) : item.typeTag;
            if((secondary == null || secondary.isEmpty()) && item.typeTag != null){
                secondary = item.typeTag;
            }
            if(secondary != null && !secondary.isEmpty()){
                if(secondary.length() > 10) secondary = secondary.substring(0, 9) + "…";
                Label gloss = new Label(escapeMarkup(secondary), Styles.defaultLabel);
                gloss.setFontScale(0.78f);
                gloss.setColor(MUTED);
                gloss.setAlignment(Align.right);
                gloss.setWrap(false);
                chip.add(gloss).right();
            }

            chip.clicked(() -> {
                selectedIndex = idx;
                commitSelected();
            });
            chipRow.add(chip).height(34f).padRight(6f);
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

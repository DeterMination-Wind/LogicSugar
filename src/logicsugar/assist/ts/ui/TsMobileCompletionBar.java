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
import arc.scene.ui.Image;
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
import mindustry.ui.dialogs.BaseDialog;

import java.util.Collections;
import java.util.List;

/**
 * Pixel-faithful Rustwright mobile completion card ({@code IniAssist.Popup} compact ribbon).
 *
 * <ul>
 *   <li>Wrapped inside a rounded dark card ({@code #202124}, 12dp radius, {@code #32353C} 1dp border).</li>
 *   <li>Row 1: horizontally scrollable 8dp rounded pills ({@code #2A2B2E} / selected {@code #353942}
 *       with {@code #4C9CF0} rounded border, inner left accent bar, blue substring match highlighting,
 *       and muted Chinese gloss).</li>
 *   <li>Row 2: single-line description bar with crisp thin {@code >} chevron; tapping opens full detail.</li>
 *   <li>Row 3: smooth centered pill handle ({@code 36dp x 3.5dp}) to collapse for the current line.</li>
 * </ul>
 */
public class TsMobileCompletionBar extends Table{
    private final Drawable cardBg;
    private final Drawable pillBg;
    private final Drawable pillSelBg;
    private final Drawable handleBarDrawable;

    private final Table chipRow = new Table();
    private final ScrollPane chipPane;
    private final Label detailLabel;
    private final Cons<TsCompletionItem> onSelect;
    private final Runnable onVisibilityChanged;
    private Runnable onBeforeOpenModal;
    private Runnable onCollapseFocusRestore;

    private List<TsCompletionItem> items = Collections.emptyList();
    private String matchQuery = "";
    private int selectedIndex = 0;
    private int dismissedLine = -1;
    private int activeLine = -1;

    public TsMobileCompletionBar(Cons<TsCompletionItem> onSelect, Runnable onVisibilityChanged){
        this.onSelect = onSelect;
        this.onVisibilityChanged = onVisibilityChanged;
        this.cardBg = RustwrightTheme.roundRect(RustwrightTheme.BG_CARD, RustwrightTheme.BORDER_CARD, 12, 1f);
        this.pillBg = RustwrightTheme.roundRect(RustwrightTheme.BG_PILL, null, 8, 0f);
        this.pillSelBg = RustwrightTheme.roundRect(RustwrightTheme.BG_PILL_SEL, RustwrightTheme.ACCENT_BLUE, 8, 1.3f);
        this.handleBarDrawable = RustwrightTheme.pillBar(RustwrightTheme.TEXT_SUBTLE);

        this.touchable = Touchable.enabled;
        this.chipRow.touchable = Touchable.enabled;
        setBackground(RustwrightTheme.solid(RustwrightTheme.BG_CANVAS));
        margin(2f, 6f, 4f, 6f);
        visible = false;

        ScrollPane.ScrollPaneStyle bareScroll = new ScrollPane.ScrollPaneStyle();
        chipPane = new ScrollPane(chipRow, bareScroll);
        chipPane.setFadeScrollBars(true);
        chipPane.setScrollingDisabled(false, true);
        chipPane.setOverscroll(false, false);
        chipPane.setCancelTouchFocus(false);
        chipPane.setFlickScrollTapSquareSize(Scl.scl(24f));

        detailLabel = new Label("", Styles.defaultLabel);
        detailLabel.setFontScale(0.80f);
        detailLabel.setColor(RustwrightTheme.TEXT_MUTED);
        detailLabel.setEllipsis(true);
        detailLabel.setWrap(false);

        // Rounded Rustwright completion card
        table(cardBg, card -> {
            card.touchable = Touchable.enabled;
            card.margin(6f, 8f, 4f, 8f);

            // Row 1: Horizontal scrollable candidate pills
            card.add(chipPane).growX().minWidth(0f).height(38f).padBottom(4f).row();

            // Subtle hairline divider inside card
            card.image(Tex.whiteui).color(RustwrightTheme.DIVIDER).height(1f).growX().padBottom(2f).row();

            // Row 2: Single-line description bar with thin vector chevron
            Button detailBtn = new Button(Styles.cleart);
            detailBtn.touchable = Touchable.enabled;
            detailBtn.left().margin(2f, 4f, 2f, 2f);
            detailBtn.add(detailLabel).left().growX().minWidth(0f).padRight(6f);
            Image chev = new Image(RustwrightTheme.icon(RustwrightTheme.Glyph.CHEVRON_RIGHT));
            chev.setColor(RustwrightTheme.TEXT_SUBTLE);
            detailBtn.add(chev).size(14f).right();
            detailBtn.clicked(this::openSelectedDetail);
            card.add(detailBtn).growX().minWidth(0f).height(24f).row();

            // Row 3: Centered rounded pill collapse handle
            Button handleBtn = new Button(Styles.cleart);
            handleBtn.touchable = Touchable.enabled;
            handleBtn.image(handleBarDrawable).size(36f, 3.5f);
            handleBtn.clicked(() -> {
                dismissedLine = activeLine;
                hideBar();
                if(onCollapseFocusRestore != null) onCollapseFocusRestore.run();
            });
            card.add(handleBtn).growX().minWidth(0f).height(14f);
        }).growX().minWidth(0f);

        addListener(new InputListener(){
            @Override
            public boolean touchDown(InputEvent event, float x, float y, int pointer, KeyCode button){
                return true;
            }
        });
    }

    public void setImeHooks(Runnable onBeforeOpenModal, Runnable onCollapseFocusRestore){
        this.onBeforeOpenModal = onBeforeOpenModal;
        this.onCollapseFocusRestore = onCollapseFocusRestore;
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
        show(candidates, currentLine, forced, "");
    }

    public void show(List<TsCompletionItem> candidates, int currentLine, boolean forced, String query){
        this.activeLine = currentLine;
        this.matchQuery = query == null ? "" : query;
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
        matchQuery = "";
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
        int visibleCount = Math.min(items.size(), 24);
        if(key == KeyCode.down || key == KeyCode.right){
            selectedIndex = (selectedIndex + 1) % visibleCount;
            rebuildChips();
            updateDetail();
            return true;
        }
        if(key == KeyCode.up || key == KeyCode.left){
            selectedIndex = (selectedIndex - 1 + visibleCount) % visibleCount;
            rebuildChips();
            updateDetail();
            return true;
        }
        if(key == KeyCode.tab){
            commitSelected();
            return true;
        }
        if(key == KeyCode.enter){
            // Rustwright parity: Enter ALWAYS inserts a newline, never overwrites code with a completion
            hideBar();
            return false;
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
        if(onBeforeOpenModal != null) onBeforeOpenModal.run();
        TsCompletionItem sel = items.get(Mathf.clamp(selectedIndex, 0, items.size() - 1));
        BaseDialog dlg = new BaseDialog(sel.label);
        dlg.cont.table(body -> {
            body.left().top().margin(10f);
            if(sel.signature != null && !sel.signature.isEmpty()){
                Label sig = new Label(escapeMarkup(sel.signature), Styles.outlineLabel);
                sig.setColor(RustwrightTheme.ACCENT_BLUE);
                sig.setWrap(true);
                body.add(sig).growX().left().padBottom(8f).row();
            }
            String desc = isChineseLocale() ? TsZhGloss.detail(sel) : sel.detail;
            if((desc == null || desc.isEmpty()) && sel.detail != null) desc = sel.detail;
            if(desc != null && !desc.isEmpty()){
                Label dl = new Label(escapeMarkup(desc), Styles.defaultLabel);
                dl.setColor(RustwrightTheme.TEXT_PRIMARY);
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

            Button chip = new Button(Styles.cleart){
                @Override
                protected void drawBackground(float bx, float by){
                    super.drawBackground(bx, by);
                    if(sel && Tex.whiteui != null){
                        float barW = Math.max(2f, Scl.scl(2.5f));
                        float inset = Scl.scl(7f);
                        Draw.color(RustwrightTheme.ACCENT_BLUE, color.a * parentAlpha);
                        Tex.whiteui.draw(bx + Scl.scl(5f), by + inset, barW, Math.max(2f, height - inset * 2f));
                        Draw.color();
                    }
                }
            };
            chip.touchable = Touchable.enabled;
            chip.setBackground(sel ? pillSelBg : pillBg);
            chip.left().margin(4f, sel ? 13f : 10f, 4f, 10f);

            // Candidate identifier with Rustwright blue matched-character highlighting
            Label name = new Label(formatMatchedLabel(item.label, matchQuery), Styles.defaultLabel);
            name.setFontScale(0.90f);
            name.setColor(RustwrightTheme.TEXT_PRIMARY);
            name.setWrap(false);
            chip.add(name).left().padRight(6f);

            // Chinese short gloss (or type tag in non-zh locales)
            String secondary = zhMode ? TsZhGloss.lookup(item) : item.typeTag;
            if((secondary == null || secondary.isEmpty()) && item.typeTag != null){
                secondary = item.typeTag;
            }
            if(secondary != null && !secondary.isEmpty()){
                if(secondary.length() > 14) secondary = secondary.substring(0, 13) + "…";
                Label gloss = new Label(escapeMarkup(secondary), Styles.defaultLabel);
                gloss.setFontScale(0.76f);
                gloss.setColor(RustwrightTheme.TEXT_MUTED);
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

    /** Formats label with {@code [#4c9cf0]} inline markup on characters matching the typed query. */
    private static String formatMatchedLabel(String label, String query){
        if(label == null || label.isEmpty()) return "";
        if(query == null || query.isEmpty()) return escapeMarkup(label);

        boolean[] hits = new boolean[label.length()];
        int li = 0;
        for(int qi = 0; qi < query.length(); qi++){
            char qc = Character.toLowerCase(query.charAt(qi));
            while(li < label.length() && Character.toLowerCase(label.charAt(li)) != qc) li++;
            if(li >= label.length()) return escapeMarkup(label);
            hits[li++] = true;
        }

        StringBuilder sb = new StringBuilder(label.length() + 24);
        boolean inHit = false;
        for(int i = 0; i < label.length(); i++){
            if(hits[i] != inHit){
                sb.append(hits[i] ? "[#4c9cf0]" : "[#e6e8ec]");
                inHit = hits[i];
            }
            char c = label.charAt(i);
            if(c == '[') sb.append("[[");
            else sb.append(c);
        }
        if(inHit) sb.append("[#e6e8ec]");
        return sb.toString();
    }

    private void updateDetail(){
        if(items.isEmpty()){
            detailLabel.setText("");
            return;
        }
        TsCompletionItem sel = items.get(Mathf.clamp(selectedIndex, 0, items.size() - 1));
        boolean zh = isChineseLocale();
        String sig = sel.signature.isEmpty() ? sel.label : sel.signature;
        String desc = zh ? TsZhGloss.detail(sel) : sel.detail;
        String text;
        if(desc != null && !desc.isEmpty()){
            // In Chinese locale, lead with the Chinese explanation so long signatures never push it off narrow screens
            text = zh ? (desc + " · " + sig) : (sig + " — " + desc);
        }else{
            text = sig;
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

    private static String escapeMarkup(String s){
        return s == null ? "" : s.replace("[", "[[");
    }
}

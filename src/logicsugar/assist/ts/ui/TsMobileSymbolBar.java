package logicsugar.assist.ts.ui;

import arc.func.Boolp;
import arc.graphics.Color;
import arc.graphics.g2d.Draw;
import arc.input.KeyCode;
import arc.scene.event.InputEvent;
import arc.scene.event.InputListener;
import arc.scene.event.Touchable;
import arc.scene.style.Drawable;
import arc.scene.ui.Button;
import arc.scene.ui.Label;
import arc.scene.ui.ScrollPane;
import arc.scene.ui.layout.Scl;
import arc.scene.ui.layout.Table;
import mindustry.gen.Tex;
import mindustry.ui.Styles;

/**
 * Rustwright-style keyboard accessory bar pinned directly above the soft keyboard on mobile.
 *
 * <p>Mirrors Rustwright's {@code IniSymbolBar}:
 * <ul>
 *   <li>Solid dark surface background ({@code #1C1D20}) with a 1dp top divider.</li>
 *   <li>Pinned left {@code ->|} Tab/Accept key that highlights in {@code #4C9CF0} blue while
 *       completion candidates are open and warm accent ({@code #C46B3C}) otherwise.</li>
 *   <li>Horizontally scrollable high-frequency coding symbols ({@code ( ) { } [ ] ; : = . , " @ _ #})
 *       with comfortable 44dp×46dp tap targets and paired-bracket cursor placement.</li>
 * </ul>
 * Tapping any key inserts text without stealing {@code keyboardFocus} or closing the keyboard.</p>
 */
public class TsMobileSymbolBar extends Table{
    public interface Callbacks{
        void onTab();
        void onInsert(String text, int cursorBack);
    }

    private static final Color SURFACE_BG = Color.valueOf("1c1d20");
    private static final Color TAB_BG = Color.valueOf("26282e");
    private static final Color TAB_ACCENT = Color.valueOf("c46b3c");
    private static final Color HIT_BLUE = Color.valueOf("4c9cf0");
    private static final Color DIVIDER = Color.valueOf("2e3138");
    private static final Color SYMBOL_TEXT = Color.valueOf("e6e8ec");

    private static final class SymbolDef{
        final String label;
        final String insert;
        final int cursorBack;

        SymbolDef(String label, String insert, int cursorBack){
            this.label = label;
            this.insert = insert;
            this.cursorBack = cursorBack;
        }
    }

    private static final SymbolDef[] SYMBOLS = {
        new SymbolDef("(", "()", 1),
        new SymbolDef(")", ")", 0),
        new SymbolDef("{", "{}", 1),
        new SymbolDef("}", "}", 0),
        new SymbolDef("[", "[]", 1),
        new SymbolDef("]", "]", 0),
        new SymbolDef(";", ";", 0),
        new SymbolDef(":", ":", 0),
        new SymbolDef("=", " = ", 0),
        new SymbolDef(".", ".", 0),
        new SymbolDef(",", ", ", 0),
        new SymbolDef("\"", "\"\"", 1),
        new SymbolDef("@", "@", 0),
        new SymbolDef("_", "_", 0),
        new SymbolDef("#", "#", 0),
    };

    private final Boolp completionOpen;
    private final Label tabLbl;
    private boolean lastCompletionOpen = false;

    public TsMobileSymbolBar(Callbacks cb){
        this(cb, () -> false);
    }

    public TsMobileSymbolBar(Callbacks cb, Boolp completionOpen){
        this.completionOpen = completionOpen != null ? completionOpen : () -> false;
        this.touchable = Touchable.enabled;
        Drawable surfaceBg = solidDrawable(SURFACE_BG);
        Drawable tabBg = solidDrawable(TAB_BG);
        setBackground(surfaceBg);

        // Top hairline divider
        image(Tex.whiteui).color(DIVIDER).height(1f).growX().row();

        final Label[] tabLblHolder = new Label[1];
        table(row -> {
            row.touchable = Touchable.enabled;
            row.left().margin(2f, 6f, 2f, 4f);

            // Pinned left ->| Tab/Accept button (Rustwright orange-bordered key, turns blue when completion open)
            Button tabBtn = new Button(Styles.cleart){
                @Override
                protected void drawBackground(float bx, float by){
                    super.drawBackground(bx, by);
                    if(Tex.whiteui == null) return;
                    float bw = Math.max(1f, Scl.scl(1.3f));
                    Color border = lastCompletionOpen ? HIT_BLUE : TAB_ACCENT;
                    Draw.color(border, color.a * parentAlpha);
                    Tex.whiteui.draw(bx, by, width, bw);
                    Tex.whiteui.draw(bx, by + height - bw, width, bw);
                    Tex.whiteui.draw(bx, by, bw, height);
                    Tex.whiteui.draw(bx + width - bw, by, bw, height);
                    Draw.color();
                }
            };
            tabBtn.touchable = Touchable.enabled;
            tabBtn.setBackground(tabBg);
            Label lbl = new Label("->|", Styles.defaultLabel);
            lbl.setFontScale(0.92f);
            lbl.setColor(TAB_ACCENT);
            lbl.setWrap(false);
            tabLblHolder[0] = lbl;
            tabBtn.add(lbl);
            tabBtn.clicked(() -> {
                if(cb != null) cb.onTab();
            });
            row.add(tabBtn).size(52f, 38f).padRight(8f);

            // Horizontally scrollable symbol strip (clean flat surface like Rustwright IniSymbolBar)
            Table keys = new Table();
            keys.touchable = Touchable.enabled;
            keys.left();
            for(final SymbolDef sym : SYMBOLS){
                Button btn = new Button(Styles.cleart);
                btn.touchable = Touchable.enabled;
                Label symLbl = new Label(sym.label, Styles.defaultLabel);
                symLbl.setFontScale(1.06f);
                symLbl.setColor(SYMBOL_TEXT);
                symLbl.setWrap(false);
                btn.add(symLbl);
                btn.clicked(() -> {
                    if(cb != null) cb.onInsert(sym.insert, sym.cursorBack);
                });
                keys.add(btn).minWidth(44f).height(42f).padRight(2f);
            }

            ScrollPane.ScrollPaneStyle bareScroll = new ScrollPane.ScrollPaneStyle();
            ScrollPane pane = new ScrollPane(keys, bareScroll);
            pane.setFadeScrollBars(true);
            pane.setScrollingDisabled(false, true);
            pane.setOverscroll(true, false);
            pane.setCancelTouchFocus(false);
            pane.setFlickScrollTapSquareSize(Scl.scl(24f));
            row.add(pane).growX().minWidth(0f).height(42f);
        }).growX().minWidth(0f).height(46f);

        this.tabLbl = tabLblHolder[0];

        addListener(new InputListener(){
            @Override
            public boolean touchDown(InputEvent event, float x, float y, int pointer, KeyCode button){
                return true;
            }
        });
    }

    @Override
    public void act(float delta){
        super.act(delta);
        boolean open = completionOpen.get();
        if(open != lastCompletionOpen){
            lastCompletionOpen = open;
            if(tabLbl != null){
                tabLbl.setColor(open ? HIT_BLUE : TAB_ACCENT);
            }
        }
    }

    private static Drawable solidDrawable(Color color){
        return Tex.whiteui != null ? ((arc.scene.style.TextureRegionDrawable)Tex.whiteui).tint(color) : Styles.black9;
    }
}

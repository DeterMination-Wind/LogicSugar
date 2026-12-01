package logicsugar.assist.ts.ui;

import arc.graphics.Color;
import arc.input.KeyCode;
import arc.scene.event.InputEvent;
import arc.scene.event.InputListener;
import arc.scene.event.Touchable;
import arc.scene.ui.Button;
import arc.scene.ui.Label;
import arc.scene.ui.ScrollPane;
import arc.scene.ui.layout.Scl;
import arc.scene.ui.layout.Table;
import mindustry.gen.Tex;
import mindustry.graphics.Pal;
import mindustry.ui.Styles;

/**
 * Workbench-style keyboard accessory bar pinned directly above the soft keyboard on mobile.
 *
 * <p>Left side pins an accent-bordered Tab key ({@code ->|}, accepts open completion or inserts
 * indent); right side provides horizontally scrollable high-frequency coding symbols
 * ({@code ()}, {@code {}}, {@code []}, {@code ;}, {@code :}, {@code =}, {@code .}, {@code ,},
 * {@code ""}, {@code @}, {@code _}, {@code #}). Tapping any key inserts text without stealing
 * {@code keyboardFocus} or closing the soft keyboard.</p>
 */
public class TsMobileSymbolBar extends Table{
    public interface Callbacks{
        void onTab();
        void onInsert(String text, int cursorBack);
    }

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

    public TsMobileSymbolBar(Callbacks cb){
        this.touchable = Touchable.enabled;
        setBackground(Styles.black9);

        // Top hairline divider
        image(Tex.whiteui).color(Pal.gray).height(1f).growX().row();

        table(row -> {
            row.touchable = Touchable.enabled;
            row.left().margin(3f, 6f, 3f, 6f);

            // Pinned accent Tab button on the left (matches Workbench orange-bordered ->| key)
            Button tabBtn = new Button(Styles.flatBordert);
            tabBtn.touchable = Touchable.enabled;
            tabBtn.setColor(Pal.accent);
            Label tabLbl = new Label("->|", Styles.outlineLabel);
            tabLbl.setFontScale(0.92f);
            tabLbl.setColor(Pal.accent);
            tabBtn.add(tabLbl);
            tabBtn.clicked(() -> {
                if(cb != null) cb.onTab();
            });
            row.add(tabBtn).size(48f, 36f).padRight(8f);

            // Horizontally scrollable symbol strip
            Table keys = new Table();
            keys.touchable = Touchable.enabled;
            keys.left();
            for(final SymbolDef sym : SYMBOLS){
                Button btn = new Button(Styles.cleart);
                btn.touchable = Touchable.enabled;
                btn.setBackground(Styles.black8);
                Label lbl = new Label(sym.label, Styles.defaultLabel);
                lbl.setFontScale(1.02f);
                lbl.setColor(Color.white);
                btn.add(lbl);
                btn.clicked(() -> {
                    if(cb != null) cb.onInsert(sym.insert, sym.cursorBack);
                });
                keys.add(btn).minWidth(38f).height(36f).padRight(4f);
            }

            ScrollPane pane = new ScrollPane(keys, Styles.smallPane);
            pane.setFadeScrollBars(true);
            pane.setScrollingDisabled(false, true);
            pane.setCancelTouchFocus(false);
            pane.setFlickScrollTapSquareSize(Scl.scl(24f));
            row.add(pane).growX().minWidth(0f).height(38f);
        }).growX().minWidth(0f).height(44f);

        addListener(new InputListener(){
            @Override
            public boolean touchDown(InputEvent event, float x, float y, int pointer, KeyCode button){
                return true;
            }
        });
    }
}

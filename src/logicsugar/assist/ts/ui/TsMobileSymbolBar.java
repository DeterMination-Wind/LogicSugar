package logicsugar.assist.ts.ui;

import arc.Core;
import arc.func.Boolp;
import arc.input.KeyCode;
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
import logicsugar.assist.L10n;
import mindustry.gen.Tex;
import mindustry.ui.Styles;

/**
 * Rustwright-style keyboard accessory bar pinned flush above the soft keyboard on mobile.
 *
 * <ul>
 *   <li>Supports toggling between compact <b>1-row scrollable</b> mode (46dp) and expanded
 *       <b>2-row grid</b> mode (86dp, zero horizontal scrolling needed), persisted in settings.</li>
 *   <li>Includes pinned left 8dp rounded {@code ->|} Tab/Accept button (blue while completion
 *       is open, warm terracotta otherwise), dedicated {@code <} / {@code >} cursor-step buttons
 *       for effortless bracket navigation, and paired-bracket symbol insertion.</li>
 * </ul>
 */
public class TsMobileSymbolBar extends Table{
    public interface Callbacks{
        void onTab();
        void onInsert(String text, int cursorBack);
        default void onMoveCursor(int delta){}
        default void onMultiRowToggled(boolean multiRow){}
    }

    private static final String PREF_MULTI_ROW = "logicsugar.mobileSymbolMultiRow";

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

    private static final SymbolDef[] SYMBOLS_ROW1 = {
        new SymbolDef("(", "()", 1),
        new SymbolDef(")", ")", 0),
        new SymbolDef("{", "{}", 1),
        new SymbolDef("}", "}", 0),
        new SymbolDef("[", "[]", 1),
        new SymbolDef("]", "]", 0),
        new SymbolDef("<", "<", 0),
        new SymbolDef(">", ">", 0),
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

    private static final SymbolDef[] SYMBOLS_ROW2 = {
        new SymbolDef(";", ";", 0),
        new SymbolDef(":", ":", 0),
        new SymbolDef("=", " = ", 0),
        new SymbolDef(".", ".", 0),
        new SymbolDef(",", ", ", 0),
        new SymbolDef("\"", "\"\"", 1),
        new SymbolDef("@", "@", 0),
        new SymbolDef("_", "_", 0),
        new SymbolDef("!", "!", 0),
        new SymbolDef("&", " && ", 0),
        new SymbolDef("|", " || ", 0),
        new SymbolDef("+", " + ", 0),
        new SymbolDef("-", " - ", 0),
        new SymbolDef("#", "#", 0),
    };

    /** Result of a smart mobile symbol edit (e.g. tapping {@code =} repeatedly for {@code ==} / {@code ===}). */
    public static final class SmartEdit{
        public final String text;
        public final int caret;

        public SmartEdit(String text, int caret){
            this.text = text;
            this.caret = caret;
        }
    }

    /**
     * Applies smart operator merging when the mobile symbol bar's {@code =} key (which normally
     * inserts {@code " = "}) is tapped repeatedly or after comparison/arithmetic operators:
     * <ul>
     *   <li>{@code " = "} + {@code =} &rarr; {@code " == "}</li>
     *   <li>{@code " == "} + {@code =} &rarr; {@code " === "}</li>
     *   <li>{@code " != "} + {@code =} &rarr; {@code " !== "}</li>
     *   <li>{@code "!"} / {@code " !"} + {@code =} &rarr; {@code " != "}</li>
     *   <li>{@code "<"} / {@code " <"} + {@code =} &rarr; {@code " <= "}</li>
     *   <li>{@code ">"} / {@code " >"} + {@code =} &rarr; {@code " >= "}</li>
     *   <li>{@code " + "} / {@code " - "} + {@code =} &rarr; {@code " += "} / {@code " -= "}</li>
     * </ul>
     */
    public static SmartEdit smartInsertEquals(String src, int start, int end){
        String safe = src == null ? "" : src;
        int s = Math.max(0, Math.min(start, safe.length()));
        int e = Math.max(s, Math.min(end, safe.length()));
        String before = safe.substring(0, s);
        String after = safe.substring(e);
        if(s == e){
            String[][] upgrades = {
                {" == ", " === "},
                {" = ", " == "},
                {" != ", " !== "},
                {" + ", " += "},
                {" - ", " -= "},
                {" !", " != "},
                {"!", " != "},
                {" <", " <= "},
                {"<", " <= "},
                {" >", " >= "},
                {">", " >= "},
                {"==", "=== "},
                {"=", "== "},
            };
            for(String[] pair : upgrades){
                if(before.endsWith(pair[0])){
                    String head = before.substring(0, before.length() - pair[0].length());
                    String rep = pair[1];
                    if(head.endsWith(" ") && rep.startsWith(" ")) rep = rep.substring(1);
                    String next = head + rep + after;
                    return new SmartEdit(next, head.length() + rep.length());
                }
            }
            if(before.endsWith(" ")){
                String next = before + "= " + after;
                return new SmartEdit(next, before.length() + 2);
            }
        }
        String next = before + " = " + after;
        return new SmartEdit(next, before.length() + 3);
    }

    private final Callbacks cb;
    private final Boolp completionOpen;
    private final Drawable tabIdleBg;
    private final Drawable tabActiveBg;
    private final Drawable toggleBg;

    private Button tabBtn;
    private Image tabIcon;
    private boolean lastCompletionOpen = false;
    private boolean multiRow = false;

    public TsMobileSymbolBar(Callbacks cb){
        this(cb, () -> false);
    }

    public TsMobileSymbolBar(Callbacks cb, Boolp completionOpen){
        this.cb = cb;
        this.completionOpen = completionOpen != null ? completionOpen : () -> false;
        this.tabIdleBg = RustwrightTheme.roundRect(RustwrightTheme.BG_TAB_KEY, RustwrightTheme.ACCENT_ORANGE, 8, 1.4f);
        this.tabActiveBg = RustwrightTheme.roundRect(RustwrightTheme.BG_PILL_SEL, RustwrightTheme.ACCENT_BLUE, 8, 1.4f);
        this.toggleBg = RustwrightTheme.roundRect(RustwrightTheme.BG_PILL, RustwrightTheme.BORDER_CARD, 6, 1f);
        this.multiRow = Core.settings != null && Core.settings.getBool(PREF_MULTI_ROW, false);
        this.touchable = Touchable.enabled;
        setBackground(RustwrightTheme.solid(RustwrightTheme.BG_SYMBOL_BAR));

        rebuild();

        addListener(new InputListener(){
            @Override
            public boolean touchDown(InputEvent event, float x, float y, int pointer, KeyCode button){
                return true;
            }
        });
    }

    public boolean isMultiRow(){
        return multiRow;
    }

    public void setMultiRow(boolean enabled){
        if(this.multiRow == enabled) return;
        this.multiRow = enabled;
        if(Core.settings != null){
            Core.settings.put(PREF_MULTI_ROW, enabled);
        }
        rebuild();
        invalidateHierarchy();
        if(cb != null) cb.onMultiRowToggled(enabled);
    }

    private void rebuild(){
        clearChildren();
        // Top hairline divider
        image(Tex.whiteui).color(RustwrightTheme.DIVIDER).height(1f).growX().row();

        if(!multiRow){
            // Single-row compact mode (46dp): [->|] [<] [>] [scrollable symbols] [2行]
            table(row -> {
                row.touchable = Touchable.enabled;
                row.left().margin(3f, 8f, 3f, 6f);
                addPinnedTabAndArrows(row, 38f);
                addScrollableSymbols(row, SYMBOLS_ROW1, 40f);
                addRowToggle(row, L10n.text("logicsugar.ts.symbol.rows2", "2 Rows"), 36f);
            }).growX().minWidth(0f).height(46f);
        }else{
            // Multi-row expanded mode (86dp):
            // Row 1: [->|] [<] [>] [ ( ) { } [ ] ] [1行]
            table(row1 -> {
                row1.touchable = Touchable.enabled;
                row1.left().margin(3f, 8f, 1f, 6f);
                addPinnedTabAndArrows(row1, 36f);
                SymbolDef[] brackets = new SymbolDef[8];
                System.arraycopy(SYMBOLS_ROW1, 0, brackets, 0, 8);
                addScrollableSymbols(row1, brackets, 38f);
                addRowToggle(row1, L10n.text("logicsugar.ts.symbol.rows1", "1 Row"), 34f);
            }).growX().minWidth(0f).height(42f).row();

            // Row 2: [ ; : = . , " @ _ ! & | + - ]
            table(row2 -> {
                row2.touchable = Touchable.enabled;
                row2.left().margin(1f, 8f, 3f, 6f);
                addScrollableSymbols(row2, SYMBOLS_ROW2, 38f);
            }).growX().minWidth(0f).height(42f);
        }
    }

    private void addPinnedTabAndArrows(Table row, float h){
        Button btn = new Button(Styles.cleart);
        btn.touchable = Touchable.enabled;
        btn.setBackground(lastCompletionOpen ? tabActiveBg : tabIdleBg);
        Image icon = new Image(RustwrightTheme.icon(RustwrightTheme.Glyph.TAB));
        icon.setColor(lastCompletionOpen ? RustwrightTheme.ACCENT_BLUE : RustwrightTheme.ACCENT_ORANGE);
        btn.add(icon).size(20f);
        btn.clicked(() -> {
            if(cb != null) cb.onTab();
        });
        this.tabBtn = btn;
        this.tabIcon = icon;
        row.add(btn).size(46f, h).padRight(6f);

        // Dedicated cursor left / right keys for effortless navigation inside ()
        row.add(cursorKey("<", -1)).size(34f, h).padRight(2f);
        row.add(cursorKey(">", 1)).size(34f, h).padRight(6f);
    }

    private Button cursorKey(String text, int delta){
        Button btn = new Button(Styles.cleart);
        btn.touchable = Touchable.enabled;
        btn.setBackground(toggleBg);
        Label lbl = new Label(text, Styles.defaultLabel);
        lbl.setFontScale(0.95f);
        lbl.setColor(RustwrightTheme.TEXT_MUTED);
        lbl.setWrap(false);
        btn.add(lbl);
        btn.clicked(() -> {
            if(cb != null) cb.onMoveCursor(delta);
        });
        return btn;
    }

    private void addScrollableSymbols(Table row, SymbolDef[] defs, float h){
        Table keys = new Table();
        keys.touchable = Touchable.enabled;
        keys.left();
        for(final SymbolDef sym : defs){
            Button key = new Button(Styles.cleart);
            key.touchable = Touchable.enabled;
            Label symLbl = new Label(sym.label, Styles.defaultLabel);
            symLbl.setFontScale(1.04f);
            symLbl.setColor(RustwrightTheme.TEXT_PRIMARY);
            symLbl.setWrap(false);
            key.add(symLbl);
            key.clicked(() -> {
                if(cb != null) cb.onInsert(sym.insert, sym.cursorBack);
            });
            keys.add(key).minWidth(40f).height(h).padRight(2f);
        }

        ScrollPane.ScrollPaneStyle bareScroll = new ScrollPane.ScrollPaneStyle();
        ScrollPane pane = new ScrollPane(keys, bareScroll);
        pane.setFadeScrollBars(true);
        pane.setScrollingDisabled(false, true);
        pane.setOverscroll(true, false);
        pane.setCancelTouchFocus(true);
        pane.setFlickScrollTapSquareSize(Scl.scl(24f));
        row.add(pane).growX().minWidth(0f).height(h);
    }

    private void addRowToggle(Table row, String text, float h){
        Button btn = new Button(Styles.cleart);
        btn.touchable = Touchable.enabled;
        btn.setBackground(toggleBg);
        Label lbl = new Label(text, Styles.defaultLabel);
        lbl.setFontScale(0.76f);
        lbl.setColor(RustwrightTheme.TEXT_MUTED);
        lbl.setWrap(false);
        btn.add(lbl).pad(0f, 5f, 0f, 5f);
        btn.clicked(() -> setMultiRow(!multiRow));
        row.add(btn).height(h).padLeft(4f);
    }

    @Override
    public void act(float delta){
        super.act(delta);
        boolean open = completionOpen.get();
        if(open != lastCompletionOpen){
            lastCompletionOpen = open;
            if(tabBtn != null){
                tabBtn.setBackground(open ? tabActiveBg : tabIdleBg);
            }
            if(tabIcon != null){
                tabIcon.setColor(open ? RustwrightTheme.ACCENT_BLUE : RustwrightTheme.ACCENT_ORANGE);
            }
        }
    }
}

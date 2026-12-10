package logicsugar.assist;

import arc.Application;
import arc.Core;
import arc.scene.Element;
import arc.scene.ui.Button;
import arc.scene.ui.layout.Scl;
import arc.scene.ui.layout.Stack;
import arc.scene.ui.layout.Table;

import java.lang.reflect.Proxy;
import java.util.Arrays;

/**
 * Self-test for the logic editor's bottom bar: {@link BottomBarLayout} row packing plus the
 * arc layout facts the dialog depends on.
 *
 * <p>The second half runs the real {@code arc.scene.ui.layout} engine headlessly and pins the
 * bug from the 2026-09 overlap report: vanilla {@code setup()} leaves a fixed
 * {@code size(160f, 64f)} default cell on the button row, which also caps the <em>maximum</em>
 * width of every container cell added to that row. A clamped container is one button wide, so
 * its fixed-width children spill past it and the inspection group paints over the action
 * group. {@code SugarLogicDialog.layoutBottomButtons()} relaxes that inherited maximum before
 * adding its containers; this test fails if either half regresses.</p>
 *
 * <p>The third part pins the UI-scale trap: arc multiplies every declared Cell size by
 * {@code Scl.scl}, so on a 2.5x phone the bar's 160px cells really occupy 400 scene units. Packing
 * the declared numbers against the measured bar is what made seven cells share one 1260px phone
 * row that truly needed 2800 scene units (the 2026-09 phone report); the packing half must be fed
 * scaled widths.</p>
 *
 * <p>No fonts or OpenGL are involved, so this stays a headless JavaExec task.</p>
 */
public class BottomBarLayoutTest{
    private static final float button = 160f;
    private static final float budgetLabel = 196f;
    /** Mirrors {@code SugarLogicDialog.barRowPad}: padding every bottom-bar row reserves. */
    private static final float rowPad = 16f;

    public static void main(String[] args){
        singleRowWhenEverythingFits();
        exactFitDoesNotWrap();
        wrapsAtCapacity();
        budgetLabelCountsAsItsWiderCell();
        oversizedCellKeepsItsOwnRow();
        neverExceedsRowWidthWithoutBeingAlone();
        keepsEveryCellInOrder();
        emptyInput();
        fitsOneRowMirrorsPacking();
        phoneBarWrapsInsteadOfOverflowing();
        phoneBarRowsReallyFit();
        portraitPhoneActionGroupTakesThreeRows();
        narrowBarBudgetLabelCostsAWholeRow();
        wideBarKeepsItsSingleRow();

        installHeadlessApp();
        unitScaleIsANoOp();
        scaledPhoneRowsReallyFit();
        phoneBarScalesCellWidthsBeforePacking();
        phoneScaleMultipliesDeclaredCellWidths();
        vanillaDefaultClampsTheGroupContainer();
        relaxedDefaultSpansTheBar();
        wideBarKeepsGroupsApart();
        narrowBarWouldOverlapSoItMustWrap();
        anonymousAddButtonSurvivesTheInstallOrder();
        addClaimIsIdempotentAndLeavesNamedButtons();
        tallCanvasNeverPushesBottomBarOffScreen();

        System.out.println("LogicSugar BottomBarLayout self-test passed.");
    }

    // ---------- pure row packing ----------

    private static void singleRowWhenEverythingFits(){
        int[] rows = BottomBarLayout.packRows(1000f, new float[]{button, button, budgetLabel});
        check(rows.length == 1 && rows[0] == 3, "three small cells should share one row, got " + Arrays.toString(rows));
    }

    private static void exactFitDoesNotWrap(){
        float[] widths = new float[]{button, button, button, button, button};
        int[] rows = BottomBarLayout.packRows(5f * button, widths);
        check(rows.length == 1 && rows[0] == 5, "a row that fits exactly must not wrap, got " + Arrays.toString(rows));
    }

    private static void wrapsAtCapacity(){
        float[] widths = new float[]{button, button, button, button, button, button, button, button};
        // 8 buttons (1280px total) into a 800px bar: five fit, the rest follow on the next row
        int[] rows = BottomBarLayout.packRows(800f, widths);
        check(rows.length == 2, "eight 160px buttons need two rows at 800px, got " + Arrays.toString(rows));
        check(rows[0] == 5 && rows[1] == 3, "800px holds exactly five buttons, got " + Arrays.toString(rows));
    }

    private static void budgetLabelCountsAsItsWiderCell(){
        float[] widths = new float[]{button, button, budgetLabel};
        // 160 + 160 + 196 = 516 does not fit 500, so the label moves to row two
        int[] rows = BottomBarLayout.packRows(500f, widths);
        check(rows.length == 2 && rows[0] == 2 && rows[1] == 1, "budget label must use 196px, got " + Arrays.toString(rows));
    }

    private static void oversizedCellKeepsItsOwnRow(){
        float[] widths = new float[]{800f, button, button};
        int[] rows = BottomBarLayout.packRows(300f, widths);
        check(rows.length == 3, "an oversized cell must not swallow its neighbours, got " + Arrays.toString(rows));
        check(rows[0] == 1 && rows[1] == 1 && rows[2] == 1, "each oversized row holds one cell, got " + Arrays.toString(rows));
    }

    private static void neverExceedsRowWidthWithoutBeingAlone(){
        float[] widths = new float[]{button, button, button, button, budgetLabel, button, budgetLabel, button};
        float available = 480f;
        int[] rows = BottomBarLayout.packRows(available, widths);
        int index = 0;
        for(int count : rows){
            float width = BottomBarLayout.rowWidth(widths, index, count);
            check(width <= available || count == 1,
                "row of " + count + " cells is " + width + "px wide (available " + available + ")");
            index += count;
        }
    }

    private static void keepsEveryCellInOrder(){
        float[] widths = new float[]{button, budgetLabel, button, button, budgetLabel};
        int[] rows = BottomBarLayout.packRows(340f, widths);
        int placed = 0;
        for(int count : rows){
            check(count > 0, "empty rows must not be produced");
            placed += count;
        }
        check(placed == widths.length, "every cell must be placed exactly once, placed " + placed);
    }

    private static void emptyInput(){
        check(BottomBarLayout.packRows(500f, new float[0]).length == 0, "an empty bar has no rows");
    }

    private static void fitsOneRowMirrorsPacking(){
        float[] oneRow = new float[]{button, button};
        float[] twoRows = new float[]{button, button, button};
        check(BottomBarLayout.fitsOneRow(320f, oneRow), "two buttons fit into 320px");
        check(!BottomBarLayout.fitsOneRow(320f, twoRows), "three buttons do not fit into 320px");
    }

    // ---------- the phone / narrow-window bar ----------

    /**
     * The reported regression: {@code layoutBottomButtons()} used to return early for
     * {@code Vars.mobile || isPortrait()} and leave vanilla's single fixed-width row in place.
     * {@code TextButton} pins its label's minimum width to the text width, so that row cannot be
     * compressed below the sum of its cells; a row wider than the stage is pushed out of the
     * visible area by {@code Element.keepInStage()}, which takes the back button (leftmost) and
     * the function-library button (rightmost) with it.
     *
     * <p>The five vanilla v160 actions are {@code @back / @edit / @variables / @add} plus the
     * Sugar function-library button. 800px of cells cannot be laid out as one row in a 640px
     * bar, so the width logic has to wrap them rather than squeeze them together.</p>
     */
    private static void phoneBarWrapsInsteadOfOverflowing(){
        float[] actions = new float[]{button, button, button, button, button};
        check(!BottomBarLayout.fitsOneRow(640f, actions),
            "five 160px actions cannot honestly fit a 640px phone bar");

        float rowSpace = 640f - rowPad;
        int[] rows = BottomBarLayout.packRows(rowSpace, actions);
        check(rows.length > 1, "a phone bar must wrap, got " + Arrays.toString(rows));
        check(rowWidth(actions, 0, rows[0]) <= rowSpace,
            "the first wrapped row must fit the bar or the bar overflows again");
    }

    /** Whatever the phone width, every wrapped row has to fit the bar (or hold one cell). */
    private static void phoneBarRowsReallyFit(){
        float[] all = new float[]{button, button, button, button, button, button, button, budgetLabel, button, button};
        for(float available : new float[]{360f, 400f, 480f, 560f, 640f, 720f, 800f, 900f}){
            float rowSpace = available - rowPad;
            int[] rows = BottomBarLayout.packRows(rowSpace, all);
            int index = 0;
            for(int count : rows){
                float width = rowWidth(all, index, count);
                check(width <= rowSpace || count == 1,
                    "row of " + count + " cells is " + width + "px wide in a " + available + "px bar");
                index += count;
            }
            check(index == all.length, "every cell must be placed in a " + available + "px bar");
        }
    }

    /**
     * Portrait phone: the action group alone (5 cells = 800px) already needs three rows once
     * the bar is 360px wide (344px of usable row space holds two 160px cells). This is the
     * height cost the budget-label tradeoff below exists to avoid inflating further.
     */
    private static void portraitPhoneActionGroupTakesThreeRows(){
        float[] actions = new float[]{button, button, button, button, button};
        int[] rows = BottomBarLayout.packRows(360f - rowPad, actions);
        check(rows.length == 3, "five actions need three rows at 360px, got " + Arrays.toString(rows));
        check(rows[0] == 2 && rows[2] == 1, "the 360px portrait bar packs as 2/2/1, got " + Arrays.toString(rows));
    }

    /**
     * The instruction-budget label is 196px — wider than a button. On a bar too narrow to hold
     * a single row's worth of cells, leaving it in costs a whole extra row of bar height for a
     * readout the over-budget toast already reports, so the dialog drops it and keeps the
     * pressable controls.
     *
     * <p>640px of usable row space holds four 160px cells exactly, so eight actions fill two
     * rows with nothing left over and the 196px label can only land on a row of its own.</p>
     */
    private static void narrowBarBudgetLabelCostsAWholeRow(){
        float[] actions = new float[]{button, button, button, button, button, button, button, button};
        float[] withLabel = new float[]{button, button, button, button, button, button, button, button, budgetLabel};
        float rowSpace = 640f;

        int withoutRows = BottomBarLayout.packRows(rowSpace, actions).length;
        int withRows = BottomBarLayout.packRows(rowSpace, withLabel).length;
        check(withoutRows == 2, "eight actions pack as 2 rows in 640px, got " + withoutRows);
        check(withRows == withoutRows + 1,
            "the budget label must be the cell that costs the extra row, got " + withRows + " vs " + withoutRows);
    }

    /** The wide desktop bar keeps its single row: wrapping must not become the default. */
    private static void wideBarKeepsItsSingleRow(){
        float[] all = new float[]{button, button, button, button, button, button, button, budgetLabel, button, button};
        check(BottomBarLayout.fitsOneRow(1920f - rowPad, all),
            "the full bar still fits one row on a wide window");
    }

    private static float rowWidth(float[] widths, int from, int count){
        return BottomBarLayout.rowWidth(widths, from, count);
    }

    // ---------- UI scale (every phone, and any desktop UI-scale setting above 100%) ----------

    /** Scale 1 (the desktop default) must be an exact no-op: the desktop layout stays as it was. */
    private static void unitScaleIsANoOp(){
        float[] declared = new float[]{button, budgetLabel, button};
        float[] scaled = BottomBarLayout.scaledWidths(1f, declared);
        check(Arrays.equals(scaled, declared), "scale 1 must keep declared widths unchanged");
        check(Arrays.equals(BottomBarLayout.packRows(500f, declared), BottomBarLayout.packRows(500f, scaled)),
            "scale 1 must not change the packing result");
    }

    /** Whatever the UI scale, rows packed from scaled widths must never overflow the bar. */
    private static void scaledPhoneRowsReallyFit(){
        float[] declared = new float[]{button, button, button, button, button, button, button, budgetLabel, button, button};
        for(float scale : new float[]{1f, 1.5f, 2f, 2.5f, 3f}){
            float[] scaled = BottomBarLayout.scaledWidths(scale, declared);
            for(float available : new float[]{360f, 400f, 480f, 560f, 640f, 720f, 1260f}){
                float rowSpace = available - rowPad * scale;
                int[] rows = BottomBarLayout.packRows(rowSpace, scaled);
                int index = 0;
                for(int count : rows){
                    float width = rowWidth(scaled, index, count);
                    check(width <= rowSpace || count == 1,
                        "row of " + count + " cells is " + width + " scene units at scale " + scale +
                        " in a " + available + "px bar (row space " + rowSpace + ")");
                    index += count;
                }
                check(index == declared.length,
                    "every cell must be placed at scale " + scale + " in a " + available + "px bar");
            }
        }
    }

    /**
     * The 2026-09 phone report in numbers: the seven mobile actions plus the budget label on a
     * 1260px phone. Packed as declared widths all seven look like one 1120px row; that row really
     * measures 2800 scene units, so it is centred, overflows both sides and leaves the back / add
     * buttons off screen. Scaling the widths first must wrap it into 3/3/2 instead.
     */
    private static void phoneBarScalesCellWidthsBeforePacking(){
        // 2.5x is the scale the report measured off the screenshot: a cell declared 160 wide
        // rendered exactly 400px across on a 1260px-wide screen.
        Scl.setProduct(2.5f);
        try{
            float available = 1260f;
            float rowSpace = available - Scl.scl(rowPad);
            float[] declared = new float[]{button, button, button, button, button, button, button, budgetLabel};

            float[] scaled = BottomBarLayout.scaledWidths(Scl.scl(1f), declared);
            int[] rows = BottomBarLayout.packRows(rowSpace, scaled);
            check(rows.length == 3 && rows[0] == 3 && rows[1] == 3 && rows[2] == 2,
                "the scaled phone bar must pack 3/3/2 (seven actions + label), got " + Arrays.toString(rows));

            int index = 0;
            for(int count : rows){
                check(rowWidth(scaled, index, count) <= rowSpace || count == 1,
                    "a phone row must fit its bar, got " + rowWidth(scaled, index, count) + " in " + rowSpace);
                index += count;
            }

            // The trap, kept on purpose: in declared units those seven actions do look like a
            // single row, and that row is 2800 scene units wide against a 1220-unit row space —
            // the centred overflow the screenshot shows.
            int[] unscaledRows = BottomBarLayout.packRows(rowSpace, declared);
            check(unscaledRows.length == 2 && unscaledRows[0] == 7,
                "declared units are what made the seven actions share one row, got " + Arrays.toString(unscaledRows));
            check(rowWidth(scaled, 0, unscaledRows[0]) > rowSpace,
                "that row really spans " + rowWidth(scaled, 0, unscaledRows[0]) + " scene units, past " + rowSpace);
        }finally{
            Scl.setProduct(1f);
        }
    }

    // ---------- real arc layout geometry ----------

    /** {@code Scl.scl} consults {@code Core.app} to pick the UI scale, so a headless run needs
     *  a desktop-shaped application. Nothing else in the layout path touches the game. */
    private static void installHeadlessApp(){
        Core.app = (Application)Proxy.newProxyInstance(BottomBarLayoutTest.class.getClassLoader(),
            new Class<?>[]{Application.class},
            (proxy, method, args) -> switch(method.getName()){
                case "isDesktop" -> Boolean.TRUE;
                case "isWeb", "isMobile" -> Boolean.FALSE;
                default -> null;
            });
    }

    /**
     * Phone UI scale, measured: arc multiplies every declared Cell size by it, so the bar's
     * "160px" button really occupies 400 scene units on a 2.5x phone. The packing above is only
     * correct against those scene units, not against the declared numbers.
     */
    private static void phoneScaleMultipliesDeclaredCellWidths(){
        Scl.setProduct(2.5f);
        try{
            check(Math.abs(Scl.scl(button) - 400f) < 0.01f,
                "a declared 160px cell must measure 400 scene units at 2.5x, got " + Scl.scl(button));

            Table row = new Table();
            row.defaults().size(button, 64f);
            row.center();
            for(int i = 0; i < 3; i++) row.add(new Element());
            row.validate();
            check(Math.abs(row.getPrefWidth() - 1200f) < 0.01f,
                "three declared cells must measure 1200 scene units at 2.5x, got " + row.getPrefWidth());
        }finally{
            Scl.setProduct(1f);
        }
    }

    /** Vanilla's inherited fixed default cell is the trap this fix has to disarm. */
    private static void vanillaDefaultClampsTheGroupContainer(){
        Stack container = buildBar(false, 1920f);
        check(Math.abs(container.getWidth() - button) < 0.01f,
            "vanilla's size(160, 64) default must clamp a container to one button, got " + container.getWidth());
    }

    /** After relaxing the inherited maximum the container spans the whole row. */
    private static void relaxedDefaultSpansTheBar(){
        Stack container = buildBar(true, 1920f);
        check(Math.abs(container.getWidth() - (1920f - 16f)) < 0.01f,
            "container must span the bar minus its 8px side pads, got " + container.getWidth());
    }

    /** The reported bug: the centred action group and the right-anchored inspection group
     *  must not share pixels on a wide bar. */
    private static void wideBarKeepsGroupsApart(){
        Stack container = buildBar(true, 1920f);
        Bounds centered = centeredContent(container);
        Bounds debug = debugContent(container);
        check(centered.right <= debug.left,
            "action group ends at " + centered.right + " but inspection controls start at " + debug.left);
    }

    /** Below the single-row threshold the groups do overlap, which is exactly why the dialog is
     *  required to wrap instead of stacking there — this documents the threshold's value. */
    private static void narrowBarWouldOverlapSoItMustWrap(){
        Stack container = buildBar(true, 1280f);
        Bounds centered = centeredContent(container);
        Bounds debug = debugContent(container);
        check(centered.right > debug.left, "this fixture must reproduce the overlap the wrap exists for");
    }

    // ---------- vanilla's anonymous @add control ----------

    /**
     * The 2026-10 report (「添加积木」disappeared from the bar) in miniature. Vanilla's
     * {@code setup()} names back / edit / variables but builds Add anonymously, and by the time the
     * row is packed the Sugar install has already appended its own buttons and replaced the
     * variables button — so position no longer identifies Add (the old "fourth vanilla child" guess
     * landed on the function-library button and the real Add was cleared with the rest of the row),
     * while shape still does. {@link BottomBarLayout#claimAddButton} must keep the very element
     * vanilla built.
     */
    private static void anonymousAddButtonSurvivesTheInstallOrder(){
        Table row = vanillaRow();
        Element vanillaAdd = row.getChildren().get(3);
        check(row.find("add") == null, "vanilla leaves its Add button anonymous");

        // SugarLogicDialog.installSugarButtons(): funclib + discard appended, then a replacement
        // variables button removes the vanilla one and is appended at the end of the row.
        row.add(new Button(new Button.ButtonStyle())).name("funclib");
        row.add(new Button(new Button.ButtonStyle())).name("funclib-discard");
        row.find("variables").remove();
        row.add(new Button(new Button.ButtonStyle())).name("variables");

        check(row.getChildren().get(3) != vanillaAdd,
            "this fixture must reproduce the reordering a positional claim cannot survive");

        Element claimed = BottomBarLayout.claimAddButton(row);
        check(claimed == vanillaAdd, "the claim must keep vanilla's own Add button, got " + claimed);
        check("add".equals(claimed.name), "the claimed control must be named for the packed action group");
    }

    /** Claiming is idempotent (the layout pass re-runs on every resize) and never touches the named
     *  vanilla controls; a row with nothing anonymous reports that instead of stealing one. */
    private static void addClaimIsIdempotentAndLeavesNamedButtons(){
        Table row = vanillaRow();
        Element add = BottomBarLayout.claimAddButton(row);
        check(add != null, "the vanilla row has an Add control to claim");
        check(BottomBarLayout.claimAddButton(row) == add, "claiming twice must return the same control");
        check(row.find("back") != null && row.find("edit") != null && row.find("variables") != null,
            "claiming must leave the named vanilla controls alone");

        Table named = new Table();
        named.add(new Button(new Button.ButtonStyle())).name("back");
        named.add(new Button(new Button.ButtonStyle())).name("edit");
        check(BottomBarLayout.claimAddButton(named) == null,
            "a row without an anonymous control must report nothing to claim (the dialog rebuilds Add)");

        // A fork that adds an anonymous button of its own makes the shape ambiguous: claiming either
        // one could rename a foreign control and drop the real Add, so nothing is claimed and the
        // dialog rebuilds the action (the unnamed children are dropped by the packed layout anyway).
        Table ambiguous = vanillaRow();
        ambiguous.add(new Button(new Button.ButtonStyle()));
        check(BottomBarLayout.claimAddButton(ambiguous) == null,
            "an ambiguous row must claim nothing rather than guess between two anonymous buttons");
        check(ambiguous.find("add") == null, "an ambiguous claim must not rename anything");
    }

    /** Vanilla's row shape: back / edit / variables are named, Add is built anonymously. */
    private static Table vanillaRow(){
        Table row = new Table();
        row.add(new Button(new Button.ButtonStyle())).name("back");
        row.add(new Button(new Button.ButtonStyle())).name("edit");
        row.add(new Button(new Button.ButtonStyle())).name("variables");
        row.add(new Button(new Button.ButtonStyle()));
        return row;
    }

    /**
     * Builds the same structure {@code SugarLogicDialog.layoutBottomButtons()} builds for its
     * single-row branch: actions centred on one layer, inspection controls anchored right on
     * the other. Cell widths here mirror barButtonWidth / barBudgetWidth / barRowPad.
     */
    private static Stack buildBar(boolean relaxInheritedMaximum, float barWidth){
        Table bar = new Table();
        bar.defaults().size(button, 64f);
        if(relaxInheritedMaximum) bar.defaults().maxWidth(0f);

        Table centeredTable = new Table();
        centeredTable.defaults().size(button, 64f);
        centeredTable.center();
        for(int i = 0; i < 5; i++) centeredTable.add(new Element());

        Table debugTable = new Table();
        debugTable.defaults().size(button, 64f);
        debugTable.right().marginRight(12f);
        for(int i = 0; i < 2; i++) debugTable.add(new Element());
        // instruction-budget label: 180px content plus its 8px side pads
        debugTable.add(new Element()).width(180f).height(64f).padLeft(8f).padRight(8f);

        Table debugRegion = new Table();
        debugRegion.right();
        debugRegion.add(debugTable).right();

        bar.stack(centeredTable, debugRegion).growX().height(64f).padLeft(8f).padRight(8f);
        bar.setSize(barWidth, 64f);
        bar.validate();
        return (Stack)bar.getChildren().peek();
    }

    private static Bounds centeredContent(Stack container){
        Table centered = (Table)container.getChildren().get(0);
        Element last = centered.getChildren().peek();
        return new Bounds(centered.x, centered.x + last.x + last.getWidth());
    }

    private static Bounds debugContent(Stack container){
        Table debugRegion = (Table)container.getChildren().get(1);
        Table debugTable = (Table)debugRegion.getChildren().get(0);
        Element first = debugTable.getChildren().first();
        Element last = debugTable.getChildren().peek();
        return new Bounds(debugTable.x + first.x, debugTable.x + last.x + last.getWidth());
    }

    private static final class Bounds{
        final float left, right;

        Bounds(float left, float right){
            this.left = left;
            this.right = right;
        }
    }

    private static void tallCanvasNeverPushesBottomBarOffScreen(){
        Scl.setProduct(1f);
        for(int count : new int[]{1, 5, 13, 23, 127, 400, 1000}){
            final int n = count;
            Table dialog = new Table();
            dialog.setBounds(0f, 0f, 420f, 900f);

            Table topBar = new Table(){
                @Override public float getPrefHeight(){ return 40f; }
                @Override public float getMinHeight(){ return 40f; }
            };
            Table canvas = new Table(){
                @Override public float getPrefHeight(){ return 0f; }
                @Override public float getMinHeight(){ return 0f; }
            };
            Element pane = new Element(){
                @Override public float getPrefWidth(){ return 300f; }
                @Override public float getPrefHeight(){ return n * 110f; }
                @Override public float getMinHeight(){ return 0f; }
            };
            canvas.add(pane).grow();

            Table buttons = new Table();
            buttons.defaults().size(160f, 64f);
            buttons.defaults().maxWidth(0f).maxHeight(0f).minHeight(0f);
            Table r1 = new Table(){
                @Override public float getPrefHeight(){ return 58f; }
                @Override public float getMinHeight(){ return 58f; }
            };
            Table r2 = new Table(){
                @Override public float getPrefHeight(){ return 62f; }
                @Override public float getMinHeight(){ return 62f; }
            };
            buttons.add(r1).growX().minWidth(0f).height(58f).pad(0f).row();
            buttons.add(r2).growX().minWidth(0f).height(62f).pad(0f);

            dialog.add(topBar).growX().minWidth(0f).row();
            dialog.add(canvas).grow().minHeight(0f).row();
            dialog.add(buttons).growX();
            dialog.layout();
            buttons.layout();

            check(Math.abs(buttons.y) < 0.5f && Math.abs(buttons.getHeight() - 120f) < 0.5f,
                "bottom bar drifted for n=" + n + ": y=" + buttons.y + " h=" + buttons.getHeight());
            check(Math.abs(r1.y - (r2.y + r2.getHeight())) < 0.5f,
                "gap appeared between row1 and row2: r1.y=" + r1.y + " r2.top=" + (r2.y + r2.getHeight()));
        }
    }

    private static void check(boolean condition, String message){
        if(!condition) throw new AssertionError("BottomBarLayout: " + message);
    }
}

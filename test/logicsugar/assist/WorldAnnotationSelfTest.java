package logicsugar.assist;

import arc.graphics.Color;
import arc.struct.Seq;
import logicsugar.assist.annotation.WorldAnnotationModel;

import java.nio.charset.StandardCharsets;

/**
 * Headless self-test for {@link WorldAnnotationModel}: perimeter geometry (box, diagonal, L-shape
 * concave corner fills), decoupled bounds/edges dirty caches, click-select toggle/paint, text-box
 * creation/dragging/hit-testing, undo history, RLE byte persistence, and line-boundary truncation.
 */
public final class WorldAnnotationSelfTest{
    public static void main(String[] args){
        testBoxPerimeter();
        testSingleAndDiagonalPerimeter();
        testLShapeConcaveCornerFill();
        testDirtyCacheDecoupling();
        testClickSelectToggleAndPaint();
        testTextBoxCrudAndHitTest();
        testUndoStack();
        testSerializationRoundTripAndRle();
        testLineBoundaryTruncationAndPriority();
        testEscapeEdgeCases();
        testMalformedDeserialization();
        System.out.println("WorldAnnotationSelfTest: all assertions passed.");
    }

    private static void testBoxPerimeter(){
        WorldAnnotationModel model = new WorldAnnotationModel();
        // 2x7 rectangle like "stackable animator/memory" in reference screenshot
        WorldAnnotationModel.RegionMark r = model.addRectRegion(10, 5, 11, 11, Color.valueOf("ffeb3b"));
        assertEq(14, r.tileCount(), "2x7 rect should have 14 tiles");
        assertTrue(r.containsTile(10, 5), "contains bottom-left");
        assertTrue(r.containsTile(11, 11), "contains top-right");
        assertTrue(!r.containsTile(9, 5), "does not contain outside tile");

        // Perimeter edges: 2 top + 2 bottom + 7 left + 7 right = 18 edges, 0 inner edges
        Seq<WorldAnnotationModel.EdgeRect> edges = r.perimeterEdges(1.25f);
        assertEq(18, edges.size, "2x7 rect perimeter should emit exactly 18 edge rects");

        // Every edge must stay strictly inside the region's world bounding box
        for(WorldAnnotationModel.EdgeRect e : edges){
            assertTrue(e.cx - e.w * 0.5f >= r.minWorldX() - 0.001f, "edge left inset");
            assertTrue(e.cx + e.w * 0.5f <= r.maxWorldX() + 0.001f, "edge right inset");
            assertTrue(e.cy - e.h * 0.5f >= r.minWorldY() - 0.001f, "edge bottom inset");
            assertTrue(e.cy + e.h * 0.5f <= r.maxWorldY() + 0.001f, "edge top inset");
        }
    }

    private static void testSingleAndDiagonalPerimeter(){
        WorldAnnotationModel model = new WorldAnnotationModel();
        WorldAnnotationModel.RegionMark single = model.addRectRegion(3, 4, 3, 4, Color.valueOf("4caf50"));
        assertEq(4, single.perimeterEdges(1.2f).size, "1x1 tile should have 4 edges");

        // Diagonal 2-tile group like the purple tiles in the screenshot
        WorldAnnotationModel.RegionMark diag = model.createRegion(Color.valueOf("8e24aa"));
        diag.addTile(5, 5);
        diag.addTile(6, 6);
        assertEq(8, diag.perimeterEdges(1.2f).size, "2 diagonal tiles should have 8 edges (two squares touching at corner)");
    }

    private static void testLShapeConcaveCornerFill(){
        WorldAnnotationModel model = new WorldAnnotationModel();
        WorldAnnotationModel.RegionMark lShape = model.createRegion(Color.valueOf("2196f3"));
        // L-shape: (0,0), (1,0), (0,1) -> (0,0) has N and E, but not NE (1,1) => 1 concave elbow fill
        lShape.addTile(0, 0);
        lShape.addTile(1, 0);
        lShape.addTile(0, 1);

        Seq<WorldAnnotationModel.EdgeRect> edges = lShape.perimeterEdges(1.25f);
        assertEq(9, edges.size, "L-shape should emit 8 cardinal edges + 1 concave inner corner fill");
    }

    private static void testDirtyCacheDecoupling(){
        WorldAnnotationModel model = new WorldAnnotationModel();
        WorldAnnotationModel.RegionMark r = model.addRectRegion(0, 0, 5, 5, Color.valueOf("ffeb3b"));
        assertTrue(r.isBoundsDirty(), "new region starts with boundsDirty");
        assertTrue(r.isEdgesDirty(), "new region starts with edgesDirty");

        // Frustum culling queries bounds without computing perimeter edges
        float maxX = r.maxWorldX();
        assertTrue(maxX > 0f, "bounds computed");
        assertTrue(!r.isBoundsDirty(), "ensureBounds must clear boundsDirty immediately");
        assertTrue(r.isEdgesDirty(), "edgesDirty stays true until perimeterEdges is requested");

        r.perimeterEdges(1.25f);
        assertTrue(!r.isEdgesDirty(), "perimeterEdges clears edgesDirty");

        r.addTile(6, 5);
        assertTrue(r.isBoundsDirty() && r.isEdgesDirty(), "mutating tiles dirties both caches");
    }

    private static void testClickSelectToggleAndPaint(){
        WorldAnnotationModel model = new WorldAnnotationModel();
        Color c = Color.valueOf("ff9800");
        WorldAnnotationModel.RegionMark r = model.toggleTileInRegion(null, 2, 2, c);
        assertTrue(r != null && r.containsTile(2, 2), "first click creates region with tile");
        assertEq(1, model.regions.size, "one region");

        r = model.paintTileInRegion(r, 3, 2, true, c);
        assertEq(2, r.tileCount(), "paint adds adjacent tile");

        r = model.toggleTileInRegion(r, 2, 2, c);
        assertTrue(r != null && r.tileCount() == 1, "one tile left");
        r = model.toggleTileInRegion(r, 3, 2, c);
        assertTrue(r == null, "removing last tile returns null");
        assertEq(0, model.regions.size, "empty region auto-removed");
    }

    private static void testTextBoxCrudAndHitTest(){
        WorldAnnotationModel model = new WorldAnnotationModel();
        WorldAnnotationModel.TextBoxMark t1 = model.addTextBox(
            "compiler", 40f, 50f, 1.2f, Color.valueOf("2196f3"), WorldAnnotationModel.OutlineStyle.white
        );
        WorldAnnotationModel.TextBoxMark t2 = model.addTextBox(
            "shared vars", 42f, 52f, 99f, Color.valueOf("f44336"), WorldAnnotationModel.OutlineStyle.none
        );

        assertTrue(Math.abs(t2.fontScale - WorldAnnotationModel.MAX_FONT_SCALE) < 0.001f, "fontScale clamped to max");
        t2.setFontScale(0.01f);
        assertTrue(Math.abs(t2.fontScale - WorldAnnotationModel.MIN_FONT_SCALE) < 0.001f, "fontScale clamped to min");
        t2.setFontScale(Float.NaN);
        assertTrue(Math.abs(t2.fontScale - WorldAnnotationModel.DEFAULT_FONT_SCALE) < 0.001f, "NaN falls back to default");

        WorldAnnotationModel.TextBoundsProvider fixedBounds = (m, out) -> {
            out[0] = 10f;
            out[1] = 4f;
        };
        WorldAnnotationModel.TextBoxMark hit = model.findTextBoxAt(41f, 51f, 2f, fixedBounds);
        assertTrue(hit == t2, "topmost text box should win hit test");

        t2.x = 120f;
        t2.y = 120f;
        assertTrue(model.findTextBoxAt(40f, 50f, 2f, fixedBounds) == t1, "after moving t2, t1 hits at original spot");
        assertTrue(model.findTextBoxAt(120f, 120f, 2f, fixedBounds) == t2, "t2 hits at dragged position");

        model.updateTextBox(t1, "stackable animator/memory", 1.5f, Color.valueOf("ffeb3b"), WorldAnnotationModel.OutlineStyle.dark);
        assertEq("stackable animator/memory", t1.text, "updated text");
        assertTrue(Math.abs(t1.fontScale - 1.5f) < 0.001f, "updated fontScale");
        assertEq(WorldAnnotationModel.OutlineStyle.dark, t1.outline, "updated outline");
    }

    private static void testUndoStack(){
        WorldAnnotationModel model = new WorldAnnotationModel();
        model.addRectRegion(0, 0, 1, 1, Color.valueOf("ffeb3b"));
        model.addTextBox("sync", 16f, 24f, 1.0f, Color.valueOf("ec407a"), WorldAnnotationModel.OutlineStyle.none);
        assertEq(1, model.regions.size, "1 region");
        assertEq(1, model.textBoxes.size, "1 text box");

        model.clearAll();
        assertTrue(model.isEmpty(), "cleared");

        assertTrue(model.undo(), "undo clearAll");
        assertEq(1, model.regions.size, "region restored");
        assertEq(1, model.textBoxes.size, "text box restored");

        assertTrue(model.undo(), "undo addTextBox");
        assertEq(1, model.regions.size, "region still present");
        assertEq(0, model.textBoxes.size, "text box undone");

        assertTrue(model.undo(), "undo addRectRegion");
        assertTrue(model.isEmpty(), "all undone");
        assertTrue(!model.undo(), "no more undo steps");
    }

    private static void testSerializationRoundTripAndRle(){
        WorldAnnotationModel src = new WorldAnnotationModel();
        // Large 100x100 region (10,000 tiles) should compress tightly via row RLE (< 2 KB)
        src.addRectRegion(0, 0, 99, 99, Color.valueOf("ffeb3b"));
        src.addTextBox("主控 | 行1\n行2 \\ test", 123.5f, -45.25f, 1.8f, Color.valueOf("ec407a"), WorldAnnotationModel.OutlineStyle.white);
        src.addTextBox("behavior", 10f, 20f, 0.7f, Color.valueOf("ff9800"), WorldAnnotationModel.OutlineStyle.none);

        byte[] bytes = src.serializeBytes();
        assertTrue(bytes.length < 2048, "100x100 RLE payload should be < 2 KB, got " + bytes.length);

        WorldAnnotationModel dst = new WorldAnnotationModel();
        dst.deserializeBytes(bytes);

        assertEq(1, dst.regions.size, "region count round-trip");
        assertEq(10000, dst.regions.get(0).tileCount(), "100x100 region tile count");
        assertEq("ffeb3b", WorldAnnotationModel.colorToHex(dst.regions.get(0).color), "region color");

        assertEq(2, dst.textBoxes.size, "text box count round-trip");
        WorldAnnotationModel.TextBoxMark t0 = dst.textBoxes.get(0);
        assertEq("主控 | 行1\n行2 \\ test", t0.text, "escaped unicode/pipe/newline/backslash text");
        assertTrue(Math.abs(t0.x - 123.5f) < 0.001f && Math.abs(t0.y + 45.25f) < 0.001f, "text coords");
        assertTrue(Math.abs(t0.fontScale - 1.8f) < 0.001f, "text fontScale");
        assertEq("ec407a", WorldAnnotationModel.colorToHex(t0.color), "text color");
        assertEq(WorldAnnotationModel.OutlineStyle.white, t0.outline, "text outline");

        WorldAnnotationModel.TextBoxMark t1 = dst.textBoxes.get(1);
        assertEq("behavior", t1.text, "second text");
        assertEq(WorldAnnotationModel.OutlineStyle.none, t1.outline, "second outline");

        // Backward compatibility with legacy `tx,ty` single-tile tokens
        WorldAnnotationModel legacy = new WorldAnnotationModel();
        legacy.deserialize("LS_ANN_V1\nR|4caf50|1,2;3,4\n");
        assertEq(1, legacy.regions.size, "legacy region parsed");
        assertTrue(legacy.regions.get(0).containsTile(1, 2) && legacy.regions.get(0).containsTile(3, 4), "legacy tiles restored");
    }

    private static void testLineBoundaryTruncationAndPriority(){
        WorldAnnotationModel src = new WorldAnnotationModel();
        src.addRectRegion(0, 0, 50, 50, Color.valueOf("ffeb3b"));
        src.addTextBox("important label", 10f, 20f, 1.0f, Color.white, WorldAnnotationModel.OutlineStyle.white);

        // Tight byte limit: text box must be kept, huge region skipped cleanly on a line boundary (never half-sliced)
        String capped = src.serialize(120);
        assertTrue(capped.getBytes(StandardCharsets.UTF_8).length <= 120, "UTF-8 byte cap respected");
        assertTrue(capped.endsWith("\n"), "truncation ends cleanly on newline");

        WorldAnnotationModel dst = new WorldAnnotationModel();
        dst.deserialize(capped);
        assertEq(1, dst.textBoxes.size, "text box prioritized and preserved under tight cap");
        assertEq("important label", dst.textBoxes.get(0).text, "preserved text content intact");
        assertEq(0, dst.regions.size, "oversized region cleanly omitted rather than corrupted");
    }

    private static void testEscapeEdgeCases(){
        assertEq("", WorldAnnotationModel.escape(""), "empty escape");
        assertEq("", WorldAnnotationModel.unescape(""), "empty unescape");
        assertEq("a\r\nb", WorldAnnotationModel.unescape(WorldAnnotationModel.escape("a\r\nb")), "CRLF round-trip");
        assertEq("trail\\", WorldAnnotationModel.unescape(WorldAnnotationModel.escape("trail\\")), "trailing backslash round-trip");
        assertEq("lone\\", WorldAnnotationModel.unescape("lone\\"), "dangling single backslash tolerated");
    }

    private static void testMalformedDeserialization(){
        WorldAnnotationModel model = new WorldAnnotationModel();
        model.deserialize(null);
        assertTrue(model.isEmpty(), "null data");
        model.deserialize("GARBAGE\nR|bad|x,y\n");
        assertTrue(model.isEmpty(), "bad header ignored");
        model.deserialize("LS_ANN_V1\nR|zzzzzz|bad,pair;1,2;5:10-12\nT|ffffff|NaN|unknown|abc|def|hi\nT|00ff00|1.2|dark|5|6|ok\n");
        assertEq(1, model.regions.size, "valid tokens kept despite bad sibling");
        assertEq(4, model.regions.get(0).tileCount(), "1 legacy tile + 3 RLE tiles = 4");
        assertEq(1, model.textBoxes.size, "invalid float text line skipped, valid kept");
        assertEq("ok", model.textBoxes.get(0).text, "valid text parsed");
    }

    private static void assertTrue(boolean cond, String msg){
        if(!cond) throw new AssertionError("FAIL: " + msg);
    }

    private static void assertEq(Object expected, Object actual, String msg){
        if(expected == null ? actual != null : !expected.equals(actual)){
            throw new AssertionError("FAIL: " + msg + " (expected=" + expected + ", actual=" + actual + ")");
        }
    }
}

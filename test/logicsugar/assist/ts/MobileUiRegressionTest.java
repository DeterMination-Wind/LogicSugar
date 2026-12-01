package logicsugar.assist.ts;

import arc.Core;
import arc.graphics.g2d.Font;
import arc.input.KeyCode;
import arc.math.geom.Vec2;
import arc.scene.Element;
import arc.scene.Scene;
import arc.scene.event.Touchable;
import arc.scene.style.Drawable;
import arc.scene.style.TextureRegionDrawable;
import arc.scene.ui.ImageButton;
import arc.scene.ui.Label;
import arc.scene.ui.ScrollPane;
import arc.scene.ui.TextButton;
import arc.scene.ui.TextField;
import arc.scene.ui.layout.Scl;
import arc.util.viewport.ScreenViewport;
import logicsugar.assist.ts.ui.CodeTextArea;
import logicsugar.assist.ts.ui.MobileImeBridge;
import logicsugar.assist.ts.ui.TsAutocompletePopup;
import logicsugar.assist.ts.ui.TsTopBar;
import mindustry.Vars;
import mindustry.gen.Tex;
import mindustry.ui.Fonts;
import mindustry.ui.Styles;

import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Headless simulated-click & mobile IME regression tests using a real Arc {@link Scene}
 * ({@code scene.touchDown} -> {@code hit} -> {@code touchFocus} -> {@code scene.touchUp}).
 */
public final class MobileUiRegressionTest{
    private static final class MockBackend implements MobileImeBridge.Backend{
        int beginCount;
        int syncCount;
        int endCount;
        int keyboardHeightPx;
        MobileImeBridge.Client lastClient;

        @Override public boolean isAvailable(){ return true; }
        @Override public void begin(MobileImeBridge.Client c){ beginCount++; lastClient = c; }
        @Override public void sync(MobileImeBridge.Client c){ syncCount++; lastClient = c; }
        @Override public void end(MobileImeBridge.Client c){ endCount++; }
        @Override public int getKeyboardHeightPx(){ return keyboardHeightPx; }
    }

    public static void main(String[] args) throws Exception{
        initMinimalHeadlessUi();

        boolean prevMobile = Vars.mobile;
        Vars.mobile = true;
        MockBackend mockIme = new MockBackend();
        mockIme.keyboardHeightPx = 300;
        MobileImeBridge.setBackendForTest(mockIme);
        try{
            testAutocompleteSimulatedClicksAndSizing(mockIme);
            testCodeTextAreaTapAndImeNewline(mockIme);
            testTopBarPortraitFit();
        }finally{
            Vars.mobile = prevMobile;
            MobileImeBridge.setBackendForTest(null);
            Core.scene = null;
        }

        System.out.println("MobileUiRegressionTest: all simulated-click & IME checks passed.");
    }

    private static void initMinimalHeadlessUi(){
        Font.FontData fd = new Font.FontData(){
            @Override public void setGlyphRegion(Font.Glyph glyph, arc.graphics.g2d.TextureRegion region){}
        };
        fd.lineHeight = 20f;
        fd.capHeight = 14f;
        fd.ascent = -4f;
        fd.descent = -4f;
        fd.down = -20f;
        fd.spaceXadvance = 8f;
        for(char c = 32; c < 127; c++){
            Font.Glyph g = new Font.Glyph();
            g.id = c;
            g.width = 8;
            g.height = 14;
            g.xadvance = 8;
            fd.setGlyph(c, g);
        }
        fd.missingGlyph = fd.getGlyph('?');
        Font testFont = new Font(fd, new arc.graphics.g2d.TextureRegion(), false);
        Fonts.def = testFont;
        Fonts.outline = testFont;

        Drawable dummy = new TextureRegionDrawable(){
            @Override public Drawable tint(arc.graphics.Color tint){ return this; }
            @Override public float imageSize(){ return 16f; }
            @Override public void draw(float x, float y, float width, float height){}
            @Override public void draw(float x, float y, float originX, float originY, float width, float height, float scaleX, float scaleY, float rotation){}
        };
        Tex.whiteui = dummy;
        mindustry.gen.Icon.zoomSmall = (TextureRegionDrawable)dummy;
        mindustry.gen.Icon.bookSmall = (TextureRegionDrawable)dummy;
        mindustry.gen.Icon.editSmall = (TextureRegionDrawable)dummy;
        mindustry.gen.Icon.eyeSmall = (TextureRegionDrawable)dummy;
        Styles.black6 = dummy;
        Styles.black8 = dummy;
        Styles.black9 = dummy;
        Styles.none = dummy;

        Styles.defaultLabel = new Label.LabelStyle(testFont, arc.graphics.Color.white);
        Styles.outlineLabel = new Label.LabelStyle(testFont, arc.graphics.Color.white);
        Styles.smallPane = new ScrollPane.ScrollPaneStyle();
        Styles.cleart = new TextButton.TextButtonStyle(){{
            this.font = testFont;
        }};
        Styles.flatBordert = new TextButton.TextButtonStyle(){{
            this.font = testFont;
            this.up = dummy;
        }};
        Styles.clearNonei = new ImageButton.ImageButtonStyle(){{
            this.up = dummy;
        }};
        Styles.flati = new ImageButton.ImageButtonStyle(){{
            this.up = dummy;
        }};
        Styles.areaField = new TextField.TextFieldStyle(){{
            this.font = testFont;
            this.fontColor = arc.graphics.Color.white;
            this.background = dummy;
            this.cursor = dummy;
            this.selection = dummy;
        }};
        Styles.nodeField = Styles.areaField;

        Core.app = new arc.mock.MockApplication(){
            @Override public ApplicationType getType(){ return ApplicationType.android; }
            @Override public void post(Runnable r){ if(r != null) r.run(); }
        };
        Core.graphics = new arc.mock.MockGraphics(){
            @Override public int getWidth(){ return 412; }
            @Override public int getHeight(){ return 915; }
        };
        Core.input = new arc.mock.MockInput();
        Core.gl = Core.gl20 = (arc.graphics.GL20)java.lang.reflect.Proxy.newProxyInstance(
            arc.graphics.GL20.class.getClassLoader(),
            new Class<?>[]{arc.graphics.GL20.class},
            (proxy, method, mArgs) -> {
                Class<?> rt = method.getReturnType();
                if(rt == boolean.class) return false;
                if(rt == int.class) return 0;
                if(rt == float.class) return 0f;
                return null;
            }
        );
        Core.atlas = new arc.graphics.g2d.TextureAtlas(){
            @Override public boolean has(String s){ return false; }
            @Override public AtlasRegion find(String name){ return new AtlasRegion(); }
        };
    }

    private static Scene createPortraitScene(int w, int h){
        Scene scene = new Scene(new ScreenViewport());
        scene.resize(w, h);
        scene.addStyle(arc.scene.ui.Button.ButtonStyle.class, Styles.cleart);
        scene.addStyle(TextButton.TextButtonStyle.class, Styles.flatBordert);
        scene.addStyle(Label.LabelStyle.class, Styles.defaultLabel);
        Core.scene = scene;
        return scene;
    }

    /** Simulates a real screen touch (down + up) through Arc's Scene input pipeline. */
    private static void simulateSceneTap(Scene scene, float stageX, float stageY){
        int sx = Math.round(stageX);
        int sy = Math.round(stageY);
        scene.touchDown(sx, sy, 0, KeyCode.mouseLeft);
        scene.touchUp(sx, sy, 0, KeyCode.mouseLeft);
    }

    /** Simulates a real mobile finger tap with slight 6px jitter during press. */
    private static void simulateMobileJitterTap(Scene scene, float stageX, float stageY){
        int sx = Math.round(stageX);
        int sy = Math.round(stageY);
        scene.touchDown(sx, sy, 0, KeyCode.mouseLeft);
        scene.touchDragged(sx + 4, sy + 4, 0);
        scene.touchUp(sx + 4, sy + 4, 0, KeyCode.mouseLeft);
    }

    private static void testAutocompleteSimulatedClicksAndSizing(MockBackend mockIme){
        int stageW = 412;
        int stageH = 915;
        Scene scene = createPortraitScene(stageW, stageH);

        // Background editor (same z-order as SugarLogicDialog behind popup)
        AtomicInteger editorTouched = new AtomicInteger();
        CodeTextArea editor = new CodeTextArea("e");
        editor.setBounds(0f, 0f, stageW, stageH);
        editor.onTouchDismissPopup = () -> editorTouched.incrementAndGet();
        scene.add(editor);

        AtomicReference<TsCompletionItem> selected = new AtomicReference<>();
        TsAutocompletePopup popup = new TsAutocompletePopup(selected::set);
        scene.add(popup);

        List<TsCompletionItem> items = Arrays.asList(
            new TsCompletionItem("end()", "end()", "end()", "void", "Jump to start", TsCompletionItem.Kind.COMMAND, 0, 1, 100),
            new TsCompletionItem("else", "else {\n  \n}", "else", "kw", "Else branch", TsCompletionItem.Kind.KEYWORD, 0, 1, 90),
            new TsCompletionItem("getLink", "getLink(i)", "getLink(i)", "building", "Get linked building", TsCompletionItem.Kind.FUNC, 0, 1, 80)
        );

        // Show popup anchored near top-left of mobile portrait screen
        popup.show(items, new Vec2(24f, 780f));
        assertTrue(popup.isShowing(), "Popup should be showing");
        assertTrue(popup.touchable == Touchable.enabled, "Popup must have Touchable.enabled");
        assertTrue(popup.getRowHeightUnit() >= 38f, "Mobile autocomplete row height should be >= 38dp, got " + popup.getRowHeightUnit());
        assertTrue(popup.getWidth() >= 300f, "Mobile autocomplete HUD width too small: " + popup.getWidth());
        assertTrue(popup.getWidth() <= stageW, "Mobile autocomplete HUD width overflows viewport: " + popup.getWidth());
        assertTrue(popup.x >= 0f && popup.x + popup.getWidth() <= stageW + 0.5f,
            "Popup X out of viewport bounds: x=" + popup.x + " w=" + popup.getWidth());
        assertTrue(popup.y >= mockIme.keyboardHeightPx,
            "Popup Y must stay above soft keyboard (" + mockIme.keyboardHeightPx + "), got " + popup.y);

        // Case 1: Simulated tap on popup footer (background/padding area) MUST NOT bleed through to editor!
        float footerX = popup.x + popup.getWidth() * 0.5f;
        float footerY = popup.y + 10f;
        Element footerHit = scene.hit(footerX, footerY, true);
        assertTrue(footerHit != null && footerHit.isDescendantOf(popup),
            "Footer tap bled through popup to: " + footerHit);
        simulateSceneTap(scene, footerX, footerY);
        assertTrue(editorTouched.get() == 0, "Tapping popup footer must not trigger editor touch / dismiss popup");
        assertTrue(popup.isShowing(), "Popup should remain visible after tapping footer");

        // Case 2: Simulated tap on row 1 (second item, open padding area) MUST commit item 1 without hitting editor!
        float rowH = Scl.scl(popup.getRowHeightUnit());
        float topY = popup.y + popup.getHeight() - Scl.scl(2f);
        float row1Y = topY - rowH * 1.5f;
        float row1X = popup.x + popup.getWidth() * 0.65f;
        Element row1Hit = scene.hit(row1X, row1Y, true);
        assertTrue(row1Hit != null && row1Hit.isDescendantOf(popup),
            "Row 1 tap missed popup and hit: " + row1Hit);
        simulateMobileJitterTap(scene, row1X, row1Y);
        assertTrue(editorTouched.get() == 0, "Tapping candidate row must not trigger editor touch");
        assertTrue(selected.get() != null && "else".equals(selected.get().label),
            "Expected tapped candidate 'else', got " + (selected.get() == null ? "null" : selected.get().label));
        assertTrue(!popup.isShowing(), "Popup should close after committing candidate");

        // Case 3: Re-show and tap row 0 on left side
        selected.set(null);
        popup.show(items, new Vec2(24f, 780f));
        float row0Y = popup.y + popup.getHeight() - Scl.scl(2f) - rowH * 0.5f;
        float row0X = popup.x + 20f;
        simulateSceneTap(scene, row0X, row0Y);
        assertTrue(selected.get() != null && "end()".equals(selected.get().label),
            "Expected tapped candidate 'end()', got " + (selected.get() == null ? "null" : selected.get().label));

        // Case 4: Tap outside popup hits editor and triggers dismiss callback
        popup.show(items, new Vec2(24f, 780f));
        float outsideX = stageW - 10f;
        float outsideY = 50f;
        Element outsideHit = scene.hit(outsideX, outsideY, true);
        assertTrue(outsideHit == editor, "Tap outside popup should hit editor, got " + outsideHit);
        simulateSceneTap(scene, outsideX, outsideY);
        assertTrue(editorTouched.get() == 1, "Tap outside popup should notify editor onTouchDismissPopup");
    }

    private static void testCodeTextAreaTapAndImeNewline(MockBackend mockIme) throws Exception{
        Scene scene = createPortraitScene(412, 915);
        mockIme.beginCount = 0;
        mockIme.syncCount = 0;
        mockIme.endCount = 0;

        CodeTextArea area = new CodeTextArea("let x = 1");
        area.setBounds(0f, 0f, 412f, 915f);
        scene.add(area);

        // Plain tap through real Scene pipeline: must call begin() once and sync() 0 times
        simulateSceneTap(scene, 40f, 700f);

        assertTrue(mockIme.beginCount == 1, "Plain tap must call MobileImeBridge.begin() once, got " + mockIme.beginCount);
        assertTrue(mockIme.syncCount == 0, "Plain tap touchUp must NOT call sync() (avoids double restartInput), got " + mockIme.syncCount);
        assertTrue(scene.getKeyboardFocus() == area, "CodeTextArea should hold scene keyboard focus after tap");

        Field hasInputDialogField = TextField.class.getDeclaredField("hasInputDialog");
        hasInputDialogField.setAccessible(true);
        assertTrue((Boolean)hasInputDialogField.get(area),
            "CodeTextArea must keep hasInputDialog=true when MobileImeBridge is active so Arc skips GLSurfaceView keyboard");

        // Sogou/Gboard direct "\n" commit while autocomplete is open -> accepts autocomplete instead of inserting raw newline
        AtomicInteger enterHandled = new AtomicInteger();
        area.externalKeyHandler = key -> {
            if(key == KeyCode.enter){
                enterHandled.incrementAndGet();
                return true;
            }
            return false;
        };
        area.setCodeText("en");
        area.setCursorPosition(2);
        area.imeUpdate("en\n", 3, 3, -1, -1);
        assertTrue(enterHandled.get() == 1, "Direct IME '\\n' commit must consult externalKeyHandler (autocomplete)");
        assertTrue("en".equals(area.getText()), "Accepted autocomplete must not leave stray '\\n', got: " + area.getText());

        // Direct "\n" commit after '{' with no autocomplete -> auto-indents with 2 spaces
        area.externalKeyHandler = null;
        area.setCodeText("if (x > 0) {");
        area.setCursorPosition(12);
        area.imeUpdate("if (x > 0) {\n", 13, 13, -1, -1);
        assertTrue("if (x > 0) {\n  ".equals(area.getText()),
            "Direct IME '\\n' after '{' must auto-indent, got: " + area.getText().replace("\n", "\\n"));
        assertTrue(area.getCursorPosition() == 15, "Caret must sit after auto-indent, got " + area.getCursorPosition());
    }

    private static void testTopBarPortraitFit(){
        createPortraitScene(360, 800);
        TsTopBar bar = new TsTopBar(new TsTopBar.Callbacks(){
            @Override public void onSelectBlockMode(){}
            @Override public void onSelectCodeMode(){}
            @Override public void onToggleDiagnostics(){}
            @Override public void onFormatCode(){}
            @Override public void onPreviewMlog(){}
            @Override public void onCycleLanguage(){}
        });
        bar.setCodeMode(true);
        bar.pack();
        assertTrue(bar.getMinWidth() <= 360f,
            "Compact TsTopBar minWidth must fit 360dp portrait screen, got " + bar.getMinWidth());
    }

    private static void assertTrue(boolean cond, String msg){
        if(!cond) throw new AssertionError(msg);
    }
}

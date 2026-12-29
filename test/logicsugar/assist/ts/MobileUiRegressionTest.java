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
import logicsugar.assist.ts.ui.TsMobileCompletionBar;
import logicsugar.assist.ts.ui.TsMobileSymbolBar;
import logicsugar.assist.ts.ui.TsCodeEditorView;
import logicsugar.assist.ts.ui.TsMobileEditorDialog;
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
    private static int mockGraphicsW = 412;
    private static int mockGraphicsH = 915;
    private static final class MockBackend implements MobileImeBridge.Backend{
        int beginCount;
        int syncCount;
        int endCount;
        int dismissCount;
        int keyboardHeightPx;
        long lastDismissMillis;
        MobileImeBridge.Client lastClient;

        @Override public boolean isAvailable(){ return true; }
        @Override public void begin(MobileImeBridge.Client c){ beginCount++; lastClient = c; }
        @Override public void sync(MobileImeBridge.Client c){ syncCount++; lastClient = c; }
        @Override public void end(MobileImeBridge.Client c){ endCount++; if(lastClient == c) lastClient = null; }
        @Override public boolean isActiveClient(MobileImeBridge.Client c){ return c != null && lastClient == c && keyboardHeightPx > 0; }
        @Override public int getKeyboardHeightPx(){ return keyboardHeightPx; }
        @Override public long getLastKeyboardDismissMillis(){ return lastDismissMillis; }
        @Override public void dismissKeyboard(){ dismissCount++; keyboardHeightPx = 0; lastDismissMillis = System.currentTimeMillis(); }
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
            testMobileDockedCompletionBarSimulatedClicks(mockIme);
            testMobileSymbolBarSimulatedClicks(mockIme);
            testCodeTextAreaMobileGesturesComposingAndCoalescedSync(mockIme);
            testTopBarPortraitFit();
            testMobileEditorDialogHighDpiImeDocking(mockIme);
            testDualJavaSourceCompletionSimulatedClick(mockIme);
            testFindReplaceBarPortraitFit();
            testUndoRedoCursorAndImeRetention(mockIme);
            testFindReplaceFieldFirstTapImeStability(mockIme);
            testV671FindBarAndTopBarImeRetentionAndReleaseOnHide(mockIme);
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
        mindustry.gen.Icon.left = (TextureRegionDrawable)dummy;
        mindustry.gen.Icon.rightOpen = (TextureRegionDrawable)dummy;
        mindustry.gen.Icon.list = (TextureRegionDrawable)dummy;
        mindustry.gen.Icon.zoomSmall = (TextureRegionDrawable)dummy;
        mindustry.gen.Icon.bookSmall = (TextureRegionDrawable)dummy;
        mindustry.gen.Icon.editSmall = (TextureRegionDrawable)dummy;
        mindustry.gen.Icon.eyeSmall = (TextureRegionDrawable)dummy;
        for(Field f : mindustry.gen.Icon.class.getDeclaredFields()){
            if(java.lang.reflect.Modifier.isStatic(f.getModifiers())
                && TextureRegionDrawable.class.isAssignableFrom(f.getType())){
                try{
                    if(f.get(null) == null) f.set(null, (TextureRegionDrawable)dummy);
                }catch(Throwable ignored){}
            }
        }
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
            @Override public int getWidth(){ return mockGraphicsW; }
            @Override public int getHeight(){ return mockGraphicsH; }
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
        mockGraphicsW = w;
        mockGraphicsH = h;
        Scene scene = new Scene(new ScreenViewport());
        scene.resize(w, h);
        scene.addStyle(arc.scene.ui.Button.ButtonStyle.class, Styles.cleart);
        scene.addStyle(TextButton.TextButtonStyle.class, Styles.flatBordert);
        scene.addStyle(Label.LabelStyle.class, Styles.defaultLabel);
        Core.scene = scene;
        return scene;
    }

    private static void simulateSceneTap(Scene scene, float stageX, float stageY){
        int sx = Math.round(stageX);
        int sy = Math.round(stageY);
        scene.touchDown(sx, sy, 0, KeyCode.mouseLeft);
        scene.touchUp(sx, sy, 0, KeyCode.mouseLeft);
    }

    private static void simulateMobileJitterTap(Scene scene, float stageX, float stageY){
        int sx = Math.round(stageX);
        int sy = Math.round(stageY);
        scene.touchDown(sx, sy, 0, KeyCode.mouseLeft);
        scene.touchDragged(sx + 4, sy + 4, 0);
        scene.touchUp(sx + 4, sy + 4, 0, KeyCode.mouseLeft);
    }

    private static void simulateScrollDrag(Scene scene, float stageX, float stageY, float dx, float dy){
        int sx = Math.round(stageX);
        int sy = Math.round(stageY);
        scene.touchDown(sx, sy, 0, KeyCode.mouseLeft);
        scene.touchDragged(Math.round(stageX + dx), Math.round(stageY + dy), 0);
        scene.touchUp(Math.round(stageX + dx), Math.round(stageY + dy), 0, KeyCode.mouseLeft);
    }

    private static void testAutocompleteSimulatedClicksAndSizing(MockBackend mockIme){
        int stageW = 412;
        int stageH = 915;
        Scene scene = createPortraitScene(stageW, stageH);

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

        popup.show(items, new Vec2(24f, 780f));
        assertTrue(popup.isShowing(), "Popup should be showing");
        assertTrue(popup.touchable == Touchable.enabled, "Popup must have Touchable.enabled");
        assertTrue(popup.getRowHeightUnit() >= 38f, "Mobile autocomplete row height should be >= 38dp, got " + popup.getRowHeightUnit());
        assertTrue(popup.getWidth() >= 300f && popup.getWidth() <= stageW, "Mobile autocomplete HUD width invalid: " + popup.getWidth());
        assertTrue(popup.y >= mockIme.keyboardHeightPx, "Popup Y must stay above soft keyboard");

        // Footer tap must not bleed through
        float footerX = popup.x + popup.getWidth() * 0.5f;
        float footerY = popup.y + 10f;
        simulateSceneTap(scene, footerX, footerY);
        assertTrue(editorTouched.get() == 0, "Tapping popup footer must not trigger editor touch");
        assertTrue(popup.isShowing(), "Popup should remain visible after tapping footer");

        // Jitter tap on row 1 commits 'else'
        float rowH = Scl.scl(popup.getRowHeightUnit());
        float topY = popup.y + popup.getHeight() - Scl.scl(2f);
        simulateMobileJitterTap(scene, popup.x + popup.getWidth() * 0.65f, topY - rowH * 1.5f);
        assertTrue(editorTouched.get() == 0, "Tapping candidate row must not trigger editor touch");
        assertTrue(selected.get() != null && "else".equals(selected.get().label), "Expected tapped candidate 'else'");
        assertTrue(!popup.isShowing(), "Popup should close after committing candidate");
    }

    private static void testMobileDockedCompletionBarSimulatedClicks(MockBackend mockIme){
        int stageW = 412;
        int stageH = 915;
        Scene scene = createPortraitScene(stageW, stageH);
        mockIme.endCount = 0;

        AtomicReference<TsCompletionItem> picked = new AtomicReference<>();
        TsMobileCompletionBar bar = new TsMobileCompletionBar(picked::set, null);
        bar.setBounds(0f, 760f, stageW, 92f);
        scene.add(bar);

        List<TsCompletionItem> items = Arrays.asList(
            new TsCompletionItem("print", "print()", "print(v)", "void", "Print text", TsCompletionItem.Kind.FUNC, 0, 1, 100),
            new TsCompletionItem("printFlush", "printFlush()", "printFlush(m)", "void", "Flush buffer", TsCompletionItem.Kind.FUNC, 0, 1, 90)
        );
        bar.show(items, 12, false);
        bar.layout();
        assertTrue(bar.isShowing(), "Mobile docked completion bar must be showing");

        // Simulated jitter tap on first horizontal chip (near top of bar, x=45, y=bar.y + bar.height - 24)
        simulateMobileJitterTap(scene, 45f, bar.y + bar.getHeight() - 24f);
        assertTrue(picked.get() != null && "print".equals(picked.get().label),
            "Tapping first horizontal chip must commit 'print', got " + (picked.get() == null ? "null" : picked.get().label));
        assertTrue(mockIme.endCount == 0, "Tapping completion chip must NOT close soft keyboard");

        // Re-show and tap collapse handle at bottom of bar (y = bar.y + 8)
        bar.show(items, 12, false);
        bar.layout();
        simulateSceneTap(scene, stageW * 0.5f, bar.y + 8f);
        assertTrue(!bar.isShowing(), "Tapping collapse handle must hide completion bar");
        assertTrue(bar.getDismissedLine() == 12, "Collapse handle must remember dismissedLine=12");

        // Same line non-forced refresh stays collapsed; next line re-opens
        bar.show(items, 12, false);
        assertTrue(!bar.isShowing(), "Dismissed line must not auto-reopen on same line");
        bar.show(items, 13, false);
        assertTrue(bar.isShowing(), "Moving to a new line must re-enable completion bar");
    }

    private static void testMobileSymbolBarSimulatedClicks(MockBackend mockIme){
        int stageW = 412;
        int stageH = 915;
        Scene scene = createPortraitScene(stageW, stageH);
        mockIme.endCount = 0;

        CodeTextArea area = new CodeTextArea("foo");
        area.setCursorPosition(3);
        area.setBounds(0f, 350f, stageW, 500f);
        scene.add(area);
        scene.setKeyboardFocus(area);

        AtomicInteger tabCount = new AtomicInteger();
        TsMobileSymbolBar symBar = new TsMobileSymbolBar(new TsMobileSymbolBar.Callbacks(){
            @Override public void onTab(){ tabCount.incrementAndGet(); area.insertText("  ", 0); }
            @Override public void onInsert(String text, int cursorBack){ area.insertText(text, cursorBack); }
        });
        symBar.setBounds(0f, 300f, stageW, 45f);
        scene.add(symBar);
        symBar.layout();

        // Tap pinned Tab button on far left (x=28, y=322)
        simulateSceneTap(scene, 28f, 322f);
        assertTrue(tabCount.get() == 1, "Tapping pinned Tab key must invoke onTab()");
        assertTrue("foo  ".equals(area.getText()), "Tab key should insert 2 spaces, got: " + area.getText());

        // Tap first symbol key '(' after Tab + < + > (x=148, y=322) -> inserts "()" with caret inside!
        simulateSceneTap(scene, 148f, 322f);
        assertTrue("foo  ()".equals(area.getText()), "Tapping '(' key should insert paired '()', got: " + area.getText());
        assertTrue(area.getCursorPosition() == 6, "Caret must land inside '()' at index 6, got " + area.getCursorPosition());
        assertTrue(mockIme.endCount == 0, "Tapping symbol bar must keep soft keyboard alive");
    }

    private static void testCodeTextAreaMobileGesturesComposingAndCoalescedSync(MockBackend mockIme) throws Exception{
        Scene scene = createPortraitScene(412, 915);
        mockIme.beginCount = 0;
        mockIme.syncCount = 0;
        mockIme.endCount = 0;

        CodeTextArea area = new CodeTextArea("let x = 1");
        area.setBounds(0f, 0f, 412f, 915f);
        scene.add(area);

        // 1. Scroll drag (>10dp) on mobile must NOT move caret or trigger beginMobileIme()
        simulateScrollDrag(scene, 100f, 500f, 0f, 40f);
        assertTrue(mockIme.beginCount == 0, "Mobile scroll drag must NOT call begin(), got " + mockIme.beginCount);

        // 2. Plain tap commits in touchUp: calls begin() ONCE and sync() 0 times
        simulateSceneTap(scene, 40f, 700f);
        assertTrue(mockIme.beginCount == 1, "Plain tap must call MobileImeBridge.begin() once, got " + mockIme.beginCount);
        assertTrue(mockIme.syncCount == 0, "Plain tap must NOT call sync(), got " + mockIme.syncCount);
        assertTrue(scene.getKeyboardFocus() == area, "CodeTextArea should hold scene keyboard focus after tap");

        Field hasInputDialogField = TextField.class.getDeclaredField("hasInputDialog");
        hasInputDialogField.setAccessible(true);
        assertTrue((Boolean)hasInputDialogField.get(area),
            "CodeTextArea must keep hasInputDialog=true when MobileImeBridge is active");

        // 3. Composing text tracking: suppresses sync while composing, clears on commit
        area.imeUpdate("p", 1, 1, 0, 1);
        assertTrue(area.isComposing(), "CodeTextArea must track active composing span");
        area.act(0.016f);
        assertTrue(mockIme.syncCount == 0, "Must not call sync() during active IME composition");
        area.imeUpdate("print", 5, 5, -1, -1);
        assertTrue(!area.isComposing(), "Composing span must clear when IME commits text");

        // 4. applyCompletion coalesces multiple edits into at most ONE sync() per frame
        mockIme.syncCount = 0;
        TsCompletionItem item = new TsCompletionItem("print()", "print()", "print()", "void", "", TsCompletionItem.Kind.FUNC, 0, 5, 100);
        area.applyCompletion(item);
        area.act(0.016f);
        assertTrue(mockIme.syncCount == 1, "applyCompletion must coalesce to 1 sync() per frame, got " + mockIme.syncCount);

        // 5. Adjustable line spacing scales getLineHeight(), getPrefHeight(), and charIndexAt() consistently
        area.setCodeText("line0\nline1\nline2");
        area.setCodeLineSpacing(1.0f);
        float lh100 = area.getLineHeight();
        area.setCodeLineSpacing(2.0f);
        float lh200 = area.getLineHeight();
        assertTrue(Math.abs(lh200 - lh100 * 2f) < 0.01f, "200% line spacing must double lineHeight: " + lh100 + " -> " + lh200);
        assertTrue(area.getCodeLineSpacingPercent() == 200, "Expected 200%, got " + area.getCodeLineSpacingPercent());
        area.adjustCodeLineSpacing(50);
        assertTrue(area.getCodeLineSpacingPercent() == 220, "Line spacing must clamp at 220%, got " + area.getCodeLineSpacingPercent());
        area.setCodeLineSpacing(0.5f);
        assertTrue(area.getCodeLineSpacingPercent() == 100, "Line spacing must clamp at 100%, got " + area.getCodeLineSpacingPercent());
        area.setCodeLineSpacing(2.0f);
        float tapYLine1 = area.getHeight() - 4f - area.getLineHeight() * 1.5f;
        int hitIdx = area.charIndexAt(12f, tapYLine1);
        assertTrue(hitIdx >= 6 && hitIdx <= 11, "Tap on line 1 at 200% spacing must land in line1 [6..11], got " + hitIdx);

        // 6. Direct IME "\n" commit after '{' auto-indents
        area.setCodeText("if (x > 0) {");
        area.setCursorPosition(12);
        area.imeUpdate("if (x > 0) {\n", 13, 13, -1, -1);
        assertTrue("if (x > 0) {\n  ".equals(area.getText()),
            "Direct IME '\\n' after '{' must auto-indent, got: " + area.getText().replace("\n", "\\n"));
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

    private static void testMobileEditorDialogHighDpiImeDocking(MockBackend mockIme){
        float prevScl = Scl.scl(1f);
        try{
            // Simulate a real 1080x2400 high-DPI Android phone (Scl = 2.5x)
            Scl.setProduct(2.5f);
            Scene scene = createPortraitScene(1080, 2400);
            mockIme.keyboardHeightPx = 820;

            TsCodeEditorView view = new TsCodeEditorView();
            TsMobileEditorDialog dlg = new TsMobileEditorDialog(new TsMobileEditorDialog.Callbacks(){
                @Override public void onBackToBlocks(){}
                @Override public void onSaveAndClose(){}
                @Override public void onToggleDiagnostics(){}
                @Override public void onFormatCode(){}
                @Override public void onPreviewMlog(){}
                @Override public void onCycleLanguage(){}
                @Override public void onToggleFind(){}
                @Override public void onToggleGuide(){}
                @Override public void onUndo(){}
                @Override public void onRedo(){}
                @Override public void onAdjustLineSpacing(int delta){}
                @Override public int getLineSpacingPercent(){ return 120; }
            });
            dlg.attachEditor(view);
            dlg.setBounds(0f, 0f, 1080f, 2400f);
            scene.add(dlg);

            view.act(0.016f);
            dlg.validate();
            view.validate();

            assertTrue(Math.abs(view.getImeSpacerHeight() - 820f) < 2f,
                "IME spacer must be exact 820px (not double-scaled by Scl=2.5), got " + view.getImeSpacerHeight());

            arc.math.geom.Vec2 symPos = view.getMobileSymbolBar().localToStageCoordinates(new arc.math.geom.Vec2(0f, 0f));
            assertTrue(Math.abs(symPos.y - 820f) < 4f,
                "Symbol bar bottom edge must sit flush at y=820 above soft keyboard (zero gap!), got y=" + symPos.y);
            assertTrue(view.getHeight() > 2100f,
                "Full-screen mobile editor view should span below top bar/status strip, got h=" + view.getHeight());

            // When soft keyboard closes, symbol bar must drop flush to y=0
            mockIme.keyboardHeightPx = 0;
            view.act(0.016f);
            dlg.validate();
            view.validate();
            symPos = view.getMobileSymbolBar().localToStageCoordinates(new arc.math.geom.Vec2(0f, 0f));
            assertTrue(Math.abs(symPos.y) < 4f,
                "Symbol bar must dock flush at y=0 when keyboard is hidden, got y=" + symPos.y);

            // Verify header/status TextButtons (e.g. [TS], OK, Code View) stay single-line and never wrap
            assertNoWrapInChildren(dlg);
        }finally{
            mockIme.keyboardHeightPx = 0;
            Scl.setProduct(prevScl);
        }
    }

    private static void testDualJavaSourceCompletionSimulatedClick(MockBackend mockIme){
        Scene scene = createPortraitScene(412, 915);
        String src = "let u: Unit = @unit;\nlet f = u.isF";
        CodeTextArea area = new CodeTextArea(src);
        area.setCursorPosition(src.length());
        area.setBounds(0f, 0f, 412f, 915f);
        scene.add(area);
        scene.setKeyboardFocus(area);

        TsDiagnosticsEngine.AnalysisContext aCtx = TsDiagnosticsEngine.AnalysisContext.simple(false);
        TsDiagnosticsEngine.FastResult fast = TsDiagnosticsEngine.analyzeFast(src, 1L, aCtx, null);
        java.util.List<TsCompletionItem> items = TsCompletionEngine.complete(src, src.length(), fast, aCtx, false);
        assertTrue(!items.isEmpty() && "isFlying()".equals(items.get(0).label),
            "Expected top Java-source completion isFlying(), got: " + items);

        TsMobileCompletionBar bar = new TsMobileCompletionBar(item -> {
            area.applyCompletion(item);
            area.keepMobileImeAlive();
        }, () -> {});
        bar.setBounds(0f, 740f, 412f, 96f);
        scene.add(bar);
        bar.show(items, 2, false, "isF");
        bar.validate();

        // Simulate tapping the first rounded completion pill in the card
        simulateSceneTap(scene, 72f, 740f + 72f);
        assertTrue(area.getText().endsWith("u.isFlying()"),
            "Tapping Java-source pill must insert u.isFlying(), got: " + area.getText());
        assertTrue(scene.getKeyboardFocus() == area,
            "Keyboard focus must stay on CodeTextArea after tapping Java-source pill");

        // Enter while completion bar is open must dismiss bar and return false (never overwrite text!)
        bar.show(items, 2, false, "isF");
        assertTrue(bar.isShowing(), "Completion bar should be visible before Enter");
        assertTrue(!bar.handleKeyDown(KeyCode.enter), "Enter must NOT commit mobile completion");
        assertTrue(!bar.isShowing(), "Enter should dismiss mobile completion bar");

        // Inserting '()' then pressing Enter must preserve ')' (never swallow closing paren!)
        area.setCodeText("foo");
        area.setCursorPosition(3);
        area.insertText("()", 1);
        assertTrue("foo()".equals(area.getText()) && area.getCursorPosition() == 4,
            "Expected foo() with caret at 4, got: " + area.getText() + " @" + area.getCursorPosition());
        area.imeUpdate("foo(\n)", 5, 5, -1, -1);
        assertTrue("foo(\n)".equals(area.getText()),
            "Enter inside () must preserve ')', got: " + area.getText().replace("\n", "\\n"));

        // Symbol bar multi-row toggle & cursor movement
        TsMobileSymbolBar symBar = new TsMobileSymbolBar(new TsMobileSymbolBar.Callbacks(){
            @Override public void onTab(){}
            @Override public void onInsert(String t, int b){}
            @Override public void onMoveCursor(int d){ area.moveCursorBy(d); }
        });
        assertTrue(!symBar.isMultiRow(), "Default symbol bar should be single-row");
        symBar.setMultiRow(true);
        assertTrue(symBar.isMultiRow(), "Symbol bar should toggle to multi-row");
        int beforeCur = area.getCursorPosition();
        area.moveCursorBy(-1);
        assertTrue(area.getCursorPosition() == beforeCur - 1, "moveCursorBy(-1) must step left by 1");

        // forceShowMobileIme() must explicitly re-raise IME via begin()
        int prevBegin = mockIme.beginCount;
        area.forceShowMobileIme();
        assertTrue(mockIme.beginCount == prevBegin + 1, "forceShowMobileIme() must call begin() to re-raise IME");
    }

    private static void testFindReplaceBarPortraitFit() throws Exception{
        Scene scene = new Scene(new ScreenViewport());
        scene.resize(360, 740);
        Core.scene = scene;

        TsCodeEditorView view = new TsCodeEditorView();
        view.setBounds(0f, 0f, 360f, 640f);
        scene.add(view);
        view.openReplaceBar();
        view.validate();

        Field findBarField = TsCodeEditorView.class.getDeclaredField("findBar");
        findBarField.setAccessible(true);
        arc.scene.ui.layout.Table findBar = (arc.scene.ui.layout.Table)findBarField.get(view);
        assertTrue(findBar.getWidth() <= 360.5f,
            "findBar must fit within 360dp portrait width, got " + findBar.getWidth());

        Field replaceRowField = TsCodeEditorView.class.getDeclaredField("replaceRow");
        replaceRowField.setAccessible(true);
        arc.scene.ui.layout.Table replaceRow = (arc.scene.ui.layout.Table)replaceRowField.get(view);
        assertTrue(replaceRow.getWidth() <= 360.5f,
            "replaceRow must fit within 360dp portrait width, got " + replaceRow.getWidth());
        for(Element child : replaceRow.getChildren()){
            Vec2 rightEdge = child.localToStageCoordinates(new Vec2(child.getWidth(), 0f));
            assertTrue(rightEdge.x <= 360.5f,
                "replaceRow child clipped past 360dp right edge: x=" + rightEdge.x + " class=" + child.getClass().getSimpleName());
            if(child instanceof arc.scene.ui.Button && !(child instanceof TextButton)){
                assertTrue(child.getHeight() >= 28f, "Replace action button height should be >= 28dp");
            }
        }
    }

    private static void testUndoRedoCursorAndImeRetention(MockBackend mockIme) throws Exception{
        Scene scene = createPortraitScene(412, 915);
        mockIme.beginCount = 0;
        mockIme.syncCount = 0;
        mockIme.endCount = 0;
        mockIme.dismissCount = 0;
        mockIme.keyboardHeightPx = 300;

        TsCodeEditorView view = new TsCodeEditorView();
        TsMobileEditorDialog dlg = new TsMobileEditorDialog(new TsMobileEditorDialog.Callbacks(){
            @Override public void onBackToBlocks(){}
            @Override public void onSaveAndClose(){}
            @Override public void onToggleDiagnostics(){}
            @Override public void onFormatCode(){}
            @Override public void onPreviewMlog(){}
            @Override public void onCycleLanguage(){}
            @Override public void onToggleFind(){}
            @Override public void onToggleGuide(){}
            @Override public void onUndo(){ view.undo(); }
            @Override public void onRedo(){ view.redo(); }
            @Override public void onAdjustLineSpacing(int delta){}
            @Override public int getLineSpacingPercent(){ return 120; }
        });
        dlg.attachEditor(view);
        dlg.setBounds(0f, 0f, 412f, 915f);
        scene.add(dlg);
        dlg.validate();
        view.validate();

        Field codeAreaField = TsCodeEditorView.class.getDeclaredField("codeArea");
        codeAreaField.setAccessible(true);
        CodeTextArea area = (CodeTextArea)codeAreaField.get(view);

        // Set initial text and simulate two sequential edits in the middle of the file
        view.loadCode("let a = 1;\nlet b = 2;\nlet c = 3;", false);
        scene.setKeyboardFocus(area);
        area.setCursorPosition(10);
        // Simulate edit 1: insert "0" at end of line 1 -> "let a = 10;\n..."
        area.imeUpdate("let a = 10;\nlet b = 2;\nlet c = 3;", 11, 11, -1, -1);
        // Simulate edit 2: change line 2 "2" -> "25"
        area.imeUpdate("let a = 10;\nlet b = 25;\nlet c = 3;", 22, 22, -1, -1);

        Element undoBtn = dlg.find("codeUndoBtn");
        Element redoBtn = dlg.find("codeRedoBtn");
        assertTrue(undoBtn != null && redoBtn != null, "TsMobileEditorDialog must tag codeUndoBtn and codeRedoBtn");

        Vec2 undoPos = undoBtn.localToStageCoordinates(new Vec2(undoBtn.getWidth() * 0.5f, undoBtn.getHeight() * 0.5f));
        Vec2 redoPos = redoBtn.localToStageCoordinates(new Vec2(redoBtn.getWidth() * 0.5f, redoBtn.getHeight() * 0.5f));

        // 1st Undo tap: reverts "25" -> "2", cursor must land right after "2" (index 21)
        simulateSceneTap(scene, undoPos.x, undoPos.y);
        assertTrue("let a = 10;\nlet b = 2;\nlet c = 3;".equals(area.getText()),
            "1st undo should restore edit 1 text, got: " + area.getText());
        assertTrue(area.getCursorPosition() == 21,
            "1st undo cursor must land at end of restored content (21), got " + area.getCursorPosition());
        assertTrue(scene.getKeyboardFocus() == area, "Keyboard focus must stay on codeArea after 1st undo");
        assertTrue(mockIme.endCount == 0 && mockIme.dismissCount == 0,
            "1st undo tap must NOT close IME (end=" + mockIme.endCount + ", dismiss=" + mockIme.dismissCount + ")");

        // 2nd Undo tap: reverts "10" -> "1", cursor must land right after "1" (index 9)
        simulateSceneTap(scene, undoPos.x, undoPos.y);
        assertTrue("let a = 1;\nlet b = 2;\nlet c = 3;".equals(area.getText()),
            "2nd undo should restore initial text, got: " + area.getText());
        assertTrue(area.getCursorPosition() == 9,
            "2nd undo cursor must land at end of restored content (9), got " + area.getCursorPosition());
        assertTrue(mockIme.endCount == 0 && mockIme.dismissCount == 0,
            "2nd undo tap must NOT close IME");

        // 3rd Undo tap (empty stack boundary): must still keep IME alive and not crash
        simulateSceneTap(scene, undoPos.x, undoPos.y);
        assertTrue(scene.getKeyboardFocus() == area, "Empty-stack undo must keep keyboard focus");
        assertTrue(mockIme.endCount == 0 && mockIme.dismissCount == 0,
            "Repeated undo at empty stack must still keep IME alive");

        // 1st Redo tap: reapplies "10", cursor must land right after "10" (index 10)
        simulateSceneTap(scene, redoPos.x, redoPos.y);
        assertTrue("let a = 10;\nlet b = 2;\nlet c = 3;".equals(area.getText()),
            "1st redo should restore edit 1, got: " + area.getText());
        assertTrue(area.getCursorPosition() == 10,
            "1st redo cursor must land at end of redone content (10), got " + area.getCursorPosition());
        assertTrue(mockIme.endCount == 0 && mockIme.dismissCount == 0,
            "1st redo tap must NOT close IME");

        // 2nd Redo tap: reapplies "25", cursor must land right after "25" (index 22)
        simulateSceneTap(scene, redoPos.x, redoPos.y);
        assertTrue("let a = 10;\nlet b = 25;\nlet c = 3;".equals(area.getText()),
            "2nd redo should restore edit 2, got: " + area.getText());
        assertTrue(area.getCursorPosition() == 22,
            "2nd redo cursor must land at end of redone content (22), got " + area.getCursorPosition());

        // 3rd Redo tap (empty redo stack boundary): must still keep IME alive
        simulateSceneTap(scene, redoPos.x, redoPos.y);
        assertTrue(scene.getKeyboardFocus() == area, "Empty-stack redo must keep keyboard focus");
        assertTrue(mockIme.endCount == 0 && mockIme.dismissCount == 0,
            "Repeated redo at empty stack must still keep IME alive");
    }

    private static void testFindReplaceFieldFirstTapImeStability(MockBackend mockIme) throws Exception{
        Scene scene = createPortraitScene(412, 915);
        mockIme.beginCount = 0;
        mockIme.syncCount = 0;
        mockIme.endCount = 0;
        mockIme.dismissCount = 0;
        mockIme.keyboardHeightPx = 300;
        mockIme.lastClient = null;

        TsCodeEditorView view = new TsCodeEditorView();
        view.setBounds(0f, 0f, 412f, 915f);
        scene.add(view);
        view.validate();

        Field findFieldF = TsCodeEditorView.class.getDeclaredField("findField");
        findFieldF.setAccessible(true);
        TextField findField = (TextField)findFieldF.get(view);

        Field replaceFieldF = TsCodeEditorView.class.getDeclaredField("replaceField");
        replaceFieldF.setAccessible(true);
        TextField replaceField = (TextField)replaceFieldF.get(view);

        Field findClientF = TsCodeEditorView.class.getDeclaredField("findImeClient");
        findClientF.setAccessible(true);
        MobileImeBridge.Client findClient = (MobileImeBridge.Client)findClientF.get(view);

        Field replaceClientF = TsCodeEditorView.class.getDeclaredField("replaceImeClient");
        replaceClientF.setAccessible(true);
        MobileImeBridge.Client replaceClient = (MobileImeBridge.Client)replaceClientF.get(view);

        Field hasInputDialogField = TextField.class.getDeclaredField("hasInputDialog");
        hasInputDialogField.setAccessible(true);

        // Before ANY tap, both inline bar fields must already have hasInputDialog=true
        // so Arc's TextFieldClickListener never triggers GLSurfaceView's competing soft keyboard.
        assertTrue((Boolean)hasInputDialogField.get(findField),
            "findField must have hasInputDialog=true before first tap when MobileImeBridge is available");
        assertTrue((Boolean)hasInputDialogField.get(replaceField),
            "replaceField must have hasInputDialog=true before first tap when MobileImeBridge is available");

        // Open find bar -> must immediately begin IME for findClient
        view.openFindBar();
        view.validate();
        assertTrue(scene.getKeyboardFocus() == findField, "openFindBar must focus findField");
        assertTrue(mockIme.beginCount >= 1 && mockIme.lastClient == findClient,
            "openFindBar must call MobileImeBridge.begin(findClient)");

        // Simulate first direct tap on findField -> must keep IME open without ending/dismissing
        int prevEnd = mockIme.endCount;
        int prevDismiss = mockIme.dismissCount;
        Vec2 findPos = findField.localToStageCoordinates(new Vec2(findField.getWidth() * 0.5f, findField.getHeight() * 0.5f));
        simulateSceneTap(scene, findPos.x, findPos.y);
        assertTrue(scene.getKeyboardFocus() == findField, "First tap on findField must keep keyboard focus");
        assertTrue(mockIme.lastClient == findClient, "First tap on findField must keep findClient active");
        assertTrue(mockIme.endCount == prevEnd && mockIme.dismissCount == prevDismiss,
            "First tap on findField must NOT collapse IME (end=" + mockIme.endCount + ", dismiss=" + mockIme.dismissCount + ")");

        // Open replace bar with query populated -> focuses replaceField & calls begin(replaceClient)
        findField.setText("foo");
        view.openReplaceBar();
        view.validate();
        assertTrue(scene.getKeyboardFocus() == replaceField, "openReplaceBar with query must focus replaceField");
        assertTrue(mockIme.lastClient == replaceClient, "openReplaceBar must switch IME to replaceClient");

        // Simulate first direct tap on replaceField -> must keep IME open
        prevEnd = mockIme.endCount;
        prevDismiss = mockIme.dismissCount;
        Vec2 repPos = replaceField.localToStageCoordinates(new Vec2(replaceField.getWidth() * 0.5f, replaceField.getHeight() * 0.5f));
        simulateSceneTap(scene, repPos.x, repPos.y);
        assertTrue(scene.getKeyboardFocus() == replaceField, "First tap on replaceField must keep keyboard focus");
        assertTrue(mockIme.lastClient == replaceClient, "First tap on replaceField must keep replaceClient active");
        assertTrue(mockIme.endCount == prevEnd && mockIme.dismissCount == prevDismiss,
            "First tap on replaceField must NOT collapse IME");
    }

    private static void testV671FindBarAndTopBarImeRetentionAndReleaseOnHide(MockBackend mockIme) throws Exception{
        Scene scene = createPortraitScene(412, 915);
        mockIme.beginCount = 0;
        mockIme.syncCount = 0;
        mockIme.endCount = 0;
        mockIme.dismissCount = 0;
        mockIme.keyboardHeightPx = 300;
        mockIme.lastClient = null;

        TsCodeEditorView view = new TsCodeEditorView();
        TsMobileEditorDialog dlg = new TsMobileEditorDialog(new TsMobileEditorDialog.Callbacks(){
            @Override public void onBackToBlocks(){}
            @Override public void onSaveAndClose(){}
            @Override public void onToggleDiagnostics(){}
            @Override public void onFormatCode(){}
            @Override public void onPreviewMlog(){}
            @Override public void onCycleLanguage(){}
            @Override public void onToggleFind(){}
            @Override public void onToggleGuide(){}
            @Override public void onUndo(){ view.undo(); }
            @Override public void onRedo(){ view.redo(); }
            @Override public void onAdjustLineSpacing(int delta){}
            @Override public int getLineSpacingPercent(){ return 120; }
        });
        dlg.attachEditor(view);
        dlg.setBounds(0f, 0f, 412f, 915f);
        scene.add(dlg);
        view.loadCode("let foo = 1;\nlet bar = foo;", false);
        dlg.validate();
        view.validate();

        Field codeAreaF = TsCodeEditorView.class.getDeclaredField("codeArea");
        codeAreaF.setAccessible(true);
        CodeTextArea codeArea = (CodeTextArea)codeAreaF.get(view);

        Field findFieldF = TsCodeEditorView.class.getDeclaredField("findField");
        findFieldF.setAccessible(true);
        TextField findField = (TextField)findFieldF.get(view);

        Field replaceFieldF = TsCodeEditorView.class.getDeclaredField("replaceField");
        replaceFieldF.setAccessible(true);
        TextField replaceField = (TextField)replaceFieldF.get(view);

        Field findBarF = TsCodeEditorView.class.getDeclaredField("findBar");
        findBarF.setAccessible(true);
        arc.scene.ui.layout.Table findBar = (arc.scene.ui.layout.Table)findBarF.get(view);

        // 1. Top-bar in-place buttons (codeLangBtn, codeDiagBtn) must keep codeArea IME alive
        scene.setKeyboardFocus(codeArea);
        MobileImeBridge.get().begin(codeArea);
        mockIme.endCount = 0;
        Element langBtn = dlg.find("codeLangBtn");
        Element diagBtn = dlg.find("codeDiagBtn");
        assertTrue(langBtn != null && diagBtn != null, "codeLangBtn and codeDiagBtn must be tagged");
        scene.setKeyboardFocus(langBtn);
        assertTrue(mockIme.endCount == 0 && scene.getKeyboardFocus() == codeArea,
            "Tapping codeLangBtn must cancel focus loss & keep codeArea IME alive");
        scene.setKeyboardFocus(diagBtn);
        assertTrue(mockIme.endCount == 0 && scene.getKeyboardFocus() == codeArea,
            "Tapping codeDiagBtn must cancel focus loss & keep codeArea IME alive");

        // 2. openReplaceBar() with non-empty findField must call begin() ONCE (not twice!)
        findField.setText("foo");
        mockIme.beginCount = 0;
        mockIme.endCount = 0;
        view.openReplaceBar();
        view.validate();
        assertTrue(scene.getKeyboardFocus() == replaceField, "openReplaceBar must focus replaceField");
        assertTrue(mockIme.beginCount == 1, "openReplaceBar must call begin() exactly once, got " + mockIme.beginCount);

        // 3. Re-tapping already-focused replaceField calls sync() instead of begin()
        mockIme.beginCount = 0;
        mockIme.syncCount = 0;
        Vec2 repPos = replaceField.localToStageCoordinates(new Vec2(replaceField.getWidth() * 0.5f, replaceField.getHeight() * 0.5f));
        simulateSceneTap(scene, repPos.x, repPos.y);
        assertTrue(mockIme.beginCount == 0 && mockIme.syncCount >= 1,
            "Re-tapping already-active replaceField must call sync() instead of begin() (begin=" + mockIme.beginCount + ", sync=" + mockIme.syncCount + ")");

        // 4. Simulated focus-clear over a findBar button must cancel focus loss & keep IME alive
        mockIme.endCount = 0;
        Element anyFindBtn = null;
        for(Element c : findBar.getChildren()){
            if(c instanceof arc.scene.Group g){
                for(Element sub : g.getChildren()){
                    if(sub instanceof arc.scene.ui.Button){ anyFindBtn = sub; break; }
                }
            }
            if(anyFindBtn != null) break;
        }
        assertTrue(anyFindBtn != null, "findBar must contain action buttons");
        // FocusListener checks event.relatedActor or hoverElement; set keyboardFocus to anyFindBtn to simulate non-TextField touch
        scene.setKeyboardFocus(anyFindBtn);
        assertTrue(mockIme.endCount == 0, "Focusing findBar accessory button must NOT call MobileImeBridge.end(), got " + mockIme.endCount);
        assertTrue(scene.getKeyboardFocus() == replaceField, "Focus loss to findBar button must be cancelled");

        // 5. closeFindBar() must keep codeArea IME alive by calling begin(codeArea)
        mockIme.beginCount = 0;
        view.closeFindBar();
        assertTrue(scene.getKeyboardFocus() == codeArea, "closeFindBar must focus codeArea");
        assertTrue(mockIme.beginCount >= 1 && mockIme.lastClient == codeArea,
            "closeFindBar must hand IME back to codeArea via begin(codeArea)");

        // 6. releaseOnHide() must NOT flip dirty back to true
        view.loadCode("let x = 1;", false);
        view.releaseOnHide();
        assertTrue(!view.isDirty(), "releaseOnHide() must leave isDirty() == false");
    }

    private static boolean isLabelWrapped(arc.scene.ui.Label lbl){
        try{
            Field f = arc.scene.ui.Label.class.getDeclaredField("wrap");
            f.setAccessible(true);
            return f.getBoolean(lbl);
        }catch(Exception e){
            throw new RuntimeException(e);
        }
    }

    private static void assertNoWrapInChildren(arc.scene.Group group){
        for(arc.scene.Element child : group.getChildren()){
            if(child instanceof TsCodeEditorView) continue;
            if(child instanceof arc.scene.ui.Label lbl){
                assertTrue(!isLabelWrapped(lbl), "Header/strip label must not wrap: " + lbl.getText());
            }
            if(child instanceof arc.scene.ui.TextButton tb){
                assertTrue(!isLabelWrapped(tb.getLabel()), "Header/strip TextButton must not wrap: " + tb.getText());
                assertTrue(tb.getWidth() + 1f >= tb.getPrefWidth(),
                    "TextButton squeezed below prefWidth (" + tb.getText() + "): w=" + tb.getWidth() + " pref=" + tb.getPrefWidth());
            }
            if(child instanceof arc.scene.Group g){
                assertNoWrapInChildren(g);
            }
        }
    }

    private static void assertTrue(boolean cond, String msg){
        if(!cond) throw new AssertionError(msg);
    }
}

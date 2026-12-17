package logicsugar.assist;

import arc.Core;
import arc.graphics.g2d.Font;
import arc.scene.Scene;
import arc.scene.style.Drawable;
import arc.scene.style.TextureRegionDrawable;
import arc.scene.ui.Dialog;
import arc.scene.ui.ImageButton;
import arc.scene.ui.Label;
import arc.scene.ui.ScrollPane;
import arc.scene.ui.TextButton;
import arc.input.KeyCode;
import arc.scene.Element;
import arc.scene.event.InputEvent;
import arc.scene.ui.TextField;
import arc.scene.ui.layout.Table;
import arc.scene.ui.layout.Scl;
import arc.util.viewport.ScreenViewport;
import logicsugar.assist.autocomplete.BlockFieldValidator;
import logicsugar.assist.autocomplete.BlockFieldValidator.Severity;
import logicsugar.assist.autocomplete.BlockFieldValidator.ValidationResult;
import logicsugar.assist.autocomplete.CompletionItem;
import logicsugar.assist.autocomplete.MobileBlockFieldDialog;
import logicsugar.assist.autocomplete.ProgramSymbolIndex;
import logicsugar.assist.ts.ui.MobileImeBridge;
import mindustry.Vars;
import mindustry.gen.Icon;
import mindustry.gen.Tex;
import mindustry.logic.LStatement;
import mindustry.logic.LStatements.PrintStatement;
import mindustry.logic.LStatements.SetStatement;
import mindustry.logic.SugarStatements;
import mindustry.ui.Fonts;
import mindustry.ui.Styles;

import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Headless regression tests for Issue #41:
 * {@link BlockFieldValidator} and {@link MobileBlockFieldDialog}.
 */
public final class BlockFieldDialogSelfTest{
    private static final class MockBackend implements MobileImeBridge.Backend{
        int beginCount;
        int syncCount;
        int endCount;
        int keyboardHeightPx;
        MobileImeBridge.Client lastClient;

        @Override public boolean isAvailable(){ return true; }
        @Override public void begin(MobileImeBridge.Client c){ beginCount++; lastClient = c; }
        @Override public void sync(MobileImeBridge.Client c){ syncCount++; lastClient = c; }
        @Override public void end(MobileImeBridge.Client c){ endCount++; if(lastClient == c) lastClient = null; }
        @Override public boolean isActiveClient(MobileImeBridge.Client c){ return c != null && c == lastClient; }
        @Override public int getKeyboardHeightPx(){ return keyboardHeightPx; }
        @Override public long getLastKeyboardDismissMillis(){ return 0L; }
        @Override public void dismissKeyboard(){ keyboardHeightPx = 0; }
    }

    public static void main(String[] args){
        testValidatorOperands();
        testValidatorExpressions();
        testValidatorFreeText();
        testDialogLifecycleAndTrim();
        testDynamicStatementRebuildKeepsMobileHook();
        System.out.println("BlockFieldDialogSelfTest passed.");
    }

    private static void testValidatorOperands(){
        SetStatement s1 = new SetStatement();
        s1.to = "counter";
        s1.from = "0";
        SetStatement s2 = new SetStatement();
        s2.to = "healthRatio";
        s2.from = "1";
        List<LStatement> stmts = Arrays.asList(s1, s2);
        ProgramSymbolIndex idx = new ProgramSymbolIndex();
        idx.rebuild(stmts, null);

        ValidationResult rKnown = BlockFieldValidator.validate("counter", false, false, idx, 1);
        check(rKnown.severity == Severity.OK, "known var should be OK");
        check(!rKnown.hasOuterWhitespace, "no outer ws");
        check("counter".equals(rKnown.applyValue), "applyValue should be counter");
        check("logicsugar.field.val.knownSymbol".equals(rKnown.messageKey), "expected knownSymbol key");

        ValidationResult rNew = BlockFieldValidator.validate("freshVar", false, false, idx, 1);
        check(rNew.severity == Severity.OK, "new var should be OK");
        check("logicsugar.field.val.newVar".equals(rNew.messageKey), "expected newVar key");

        ValidationResult rWs = BlockFieldValidator.validate("  counter  ", false, false, idx, 1);
        check(rWs.severity == Severity.WARN, "outer whitespace should warn");
        check(rWs.hasOuterWhitespace, "hasOuterWhitespace should be true");
        check("counter".equals(rWs.applyValue), "applyValue must auto-trim outer whitespace");

        ValidationResult rSplit = BlockFieldValidator.validate("hello world", false, false, idx, 1);
        check(rSplit.severity == Severity.ERROR, "unquoted internal space should be ERROR");

        ValidationResult rStr = BlockFieldValidator.validate("\"hello world\"", false, false, idx, 1);
        check(rStr.severity == Severity.OK, "quoted string should be OK");
        check("\"hello world\"".equals(rStr.applyValue), "quoted string preserved");

        ValidationResult rStrWs = BlockFieldValidator.validate("\"hello world\" ", false, false, idx, 1);
        check(rStrWs.severity == Severity.WARN && rStrWs.hasOuterWhitespace, "quoted string with trailing space warns");
        check("\"hello world\"".equals(rStrWs.applyValue), "outer space trimmed around quoted string");

        check(BlockFieldValidator.validate("\"unclosed", false, false, idx, 1).severity == Severity.ERROR,
            "unclosed quote should be ERROR");
        check(BlockFieldValidator.validate("foo\"bar", false, false, idx, 1).severity == Severity.ERROR,
            "stray quote should be ERROR");

        for(String num : new String[]{"0", "42", "-3.14", "1e5", "0xff", "0b1010", "%ff8800", "%ff8800ff"}){
            ValidationResult rn = BlockFieldValidator.validate(num, false, false, idx, 1);
            check(rn.severity == Severity.OK, "numeric literal should be OK: " + num);
        }

        for(String lit : new String[]{"true", "false", "null", "~"}){
            ValidationResult rl = BlockFieldValidator.validate(lit, false, false, idx, 1);
            check(rl.severity == Severity.OK, "literal should be OK: " + lit);
        }

        check(BlockFieldValidator.validate("@unit", false, false, idx, 1).severity == Severity.OK,
            "@unit should be OK");
        check(BlockFieldValidator.validate("@health", false, false, idx, 1).severity == Severity.OK,
            "@health should be OK");
        check(BlockFieldValidator.validate("@", false, false, idx, 1).severity == Severity.ERROR,
            "bare @ should be ERROR");
        check(BlockFieldValidator.validate("@definitely_unknown_xyz_99", false, false, idx, 1).severity == Severity.WARN,
            "unknown @ symbol should be WARN");
    }

    private static void testValidatorExpressions(){
        ValidationResult ok = BlockFieldValidator.validate("a + b * 2", true, false, null, -1);
        check(ok.severity == Severity.OK, "valid expr should be OK");

        ValidationResult ws = BlockFieldValidator.validate(" a + 1 ", true, false, null, -1);
        check(ws.severity == Severity.WARN && ws.hasOuterWhitespace && "a + 1".equals(ws.applyValue),
            "expr with outer ws should warn and auto-trim");

        ValidationResult err = BlockFieldValidator.validate("a + * b", true, false, null, -1);
        check(err.severity == Severity.ERROR, "broken expr should be ERROR");

        ValidationResult empty = BlockFieldValidator.validate("   ", true, false, null, -1);
        check(empty.severity == Severity.WARN && "".equals(empty.applyValue), "empty expr should be WARN");
    }

    private static void testValidatorFreeText(){
        check(BlockFieldValidator.isFreeTextStatement(new PrintStatement()), "PrintStatement is free-text");
        check(BlockFieldValidator.isFreeTextStatement(new SugarStatements.PrintFmtStatement()), "PrintFmtStatement is free-text");
        check(BlockFieldValidator.isFreeTextStatement(new SugarStatements.CommentStatement()), "CommentStatement is free-text");
        check(!BlockFieldValidator.isFreeTextStatement(new SetStatement()), "SetStatement is not free-text");

        ValidationResult preserved = BlockFieldValidator.validate("  keep spaces  ", false, true, null, -1);
        check(preserved.severity == Severity.OK, "free text spaces should be OK");
        check(!preserved.hasOuterWhitespace, "free text should not flag outer ws");
        check("  keep spaces  ".equals(preserved.applyValue), "free text must preserve intentional spaces");

        ValidationResult unclosed = BlockFieldValidator.validate("\"oops", false, true, null, -1);
        check(unclosed.severity == Severity.ERROR, "free text with unclosed opening quote should be ERROR");
    }

    private static void testDialogLifecycleAndTrim(){
        initHeadlessUi();
        MockBackend backend = new MockBackend();
        MobileImeBridge.setBackendForTest(backend);
        boolean prevMobile = Vars.mobile;
        Vars.mobile = true;
        try{
            TextField target = new TextField("  counter  ", Styles.nodeField);
            AtomicInteger changedCount = new AtomicInteger();
            target.changed(changedCount::incrementAndGet);

            MobileBlockFieldDialog dlg = MobileBlockFieldDialog.open(null, null, target);
            check(backend.beginCount == 1, "opening dialog must begin mobile IME");
            check(dlg.getLastValidation() != null && dlg.getLastValidation().hasOuterWhitespace,
                "dialog must detect outer whitespace on open");
            check("counter".equals(dlg.getLastValidation().applyValue),
                "dialog applyValue must trim outer whitespace");

            CompletionItem item = new CompletionItem(
                "targetVar", "targetVar", "", CompletionItem.Kind.VAR, 0, dlg.getInputField().getText().length(), 0);
            dlg.acceptCompletion(item);
            check("targetVar".equals(dlg.getInputField().getText()), "acceptCompletion must update input text");
            check(backend.syncCount >= 1, "acceptCompletion must sync IME");

            dlg.getInputField().setText("targetVar   ");
            dlg.refreshState();
            check(dlg.getLastValidation().hasOuterWhitespace, "trailing space detected before Apply");
            dlg.applyAndClose();

            check("targetVar".equals(target.getText()), "Apply must write trimmed text to targetField, got: '" + target.getText() + "'");
            check(changedCount.get() == 1, "Apply must fire targetField.changed()");
            check(backend.endCount >= 1, "Apply must end mobile IME");

            // Live Android IME updates must move caret BEFORE refreshState() so completions filter live
            MobileBlockFieldDialog dlgIme = MobileBlockFieldDialog.open(null, null, target);
            MobileImeBridge.Client imeClient = (MobileImeBridge.Client)dlgIme.getInputField();
            imeClient.imeUpdate("@coun", 5, 5, -1, -1);
            check(!dlgIme.getCurrentItems().isEmpty(), "typing @coun via IME must produce completions");
            check("@counter".equals(dlgIme.getCurrentItems().get(0).label),
                "top completion for @coun must be @counter, got: " + dlgIme.getCurrentItems().get(0).label);
            boolean hasSubseqOrPrefix = false;
            for(CompletionItem ci : dlgIme.getCurrentItems()){
                String lbl = ci.label.toLowerCase(java.util.Locale.ROOT);
                if(lbl.contains("coun")) hasSubseqOrPrefix = true;
            }
            check(hasSubseqOrPrefix, "expected @counter match for @coun");

            // Contiguous whole-text substring match ("存在匹配" must be contiguous, not scattered single chars):
            // "@items" -> "@totalItems", "@ir" -> "@air", "@oct" -> "@spiroct" (and NOT "@blockCount")
            imeClient.imeUpdate("@items", 6, 6, -1, -1);
            boolean foundTotalItems = false;
            for(CompletionItem ci : dlgIme.getCurrentItems()){
                if("@totalItems".equals(ci.label)) foundTotalItems = true;
            }
            check(foundTotalItems, "contiguous @items must match sensor @totalItems");

            imeClient.imeUpdate("@ir", 3, 3, -1, -1);
            boolean foundAir = false;
            for(CompletionItem ci : dlgIme.getCurrentItems()){
                if("@air".equals(ci.label)) foundAir = true;
            }
            check(foundAir, "contiguous @ir must match @air via Code View engine");

            imeClient.imeUpdate("@oct", 4, 4, -1, -1);
            boolean foundSpiroct = false;
            boolean foundBlockCount = false;
            for(CompletionItem ci : dlgIme.getCurrentItems()){
                if("@spiroct".equals(ci.label)) foundSpiroct = true;
                if("@blockCount".equals(ci.label)) foundBlockCount = true;
            }
            check(!dlgIme.getCurrentItems().isEmpty() && "@oct".equals(dlgIme.getCurrentItems().get(0).label),
                "exact @oct must remain first candidate");
            check(foundSpiroct, "contiguous @oct must match @spiroct");
            check(!foundBlockCount, "contiguous @oct must NOT match scattered @blockCount");

            imeClient.imeUpdate("@hea", 4, 4, -1, -1);
            boolean foundHealth = false;
            for(CompletionItem ci : dlgIme.getCurrentItems()){
                if("@health".equals(ci.label)) foundHealth = true;
            }
            check(foundHealth, "@hea must match sensor @health");
            dlgIme.cancelAndClose();

            MobileBlockFieldDialog dlg2 = MobileBlockFieldDialog.open(null, null, target);
            dlg2.getInputField().setText("abandonedValue");
            dlg2.refreshState();
            dlg2.cancelAndClose();
            check("targetVar".equals(target.getText()), "Cancel must not modify targetField");
            check(changedCount.get() == 1, "Cancel must not fire targetField.changed()");
        }finally{
            Vars.mobile = prevMobile;
            MobileImeBridge.setBackendForTest(null);
        }
    }

    /**
     * Regression: changing a JumpStatement condition (or any dynamic statement mode)
     * clears and rebuilds its inner Table, creating brand-new TextFields with vanilla
     * addInputDialog() attached. Both capture-phase first tap and post-layout re-install
     * must hook the new fields so mobile never falls back to the vanilla input dialog.
     */
    private static void testDynamicStatementRebuildKeepsMobileHook(){
        initHeadlessUi();
        MockBackend backend = new MockBackend();
        MobileImeBridge.setBackendForTest(backend);
        AtomicInteger vanillaInputCalls = new AtomicInteger();
        Core.input = new arc.mock.MockInput(){
            @Override
            public void getTextInput(TextInput input){
                vanillaInputCalls.incrementAndGet();
            }
        };
        boolean prevMobile = Vars.mobile;
        Vars.mobile = true;
        try{
            Table card = new Table();
            Table inner = new Table();
            card.add(inner);

            // Initial build (like JumpStatement with op == 'always' -> 0 fields, or 'equal' -> 2 fields)
            TextField initialField = new TextField("x", Styles.nodeField);
            initialField.addInputDialog();
            inner.add(initialField);

            MobileBlockFieldDialog.installOnContainer(null, null, card);
            check(MobileBlockFieldDialog.isFieldHooked(initialField),
                "initial TextField must be hooked");

            // Simulate JumpStatement changing condition: inner.clearChildren() + new TextFields
            inner.clearChildren();
            TextField rebuiltA = new TextField("hp", Styles.nodeField);
            rebuiltA.addInputDialog();
            TextField rebuiltB = new TextField("100", Styles.nodeField);
            rebuiltB.addInputDialog();
            inner.add(rebuiltA);
            inner.add(rebuiltB);

            Core.scene.add(card);
            card.setBounds(0, 0, 300, 80);
            card.validate();

            // Path A: Tap rebuiltA BEFORE layout() re-install runs — capture listener must hook on the fly
            check(!MobileBlockFieldDialog.isFieldHooked(rebuiltA),
                "sanity: freshly rebuilt field starts unhooked before layout/capture");
            InputEvent down = new InputEvent();
            down.type = InputEvent.InputEventType.touchDown;
            down.targetActor = rebuiltA;
            down.pointer = 0;
            down.keyCode = KeyCode.mouseLeft;
            rebuiltA.fire(down);
            check(MobileBlockFieldDialog.isFieldHooked(rebuiltA),
                "capture listener must hook dynamically rebuilt TextField on first touchDown");

            InputEvent up = new InputEvent();
            up.type = InputEvent.InputEventType.touchUp;
            up.targetActor = rebuiltA;
            up.pointer = 0;
            up.keyCode = KeyCode.mouseLeft;
            rebuiltA.fire(up);

            check(vanillaInputCalls.get() == 0,
                "vanilla Core.input.getTextInput must NOT be invoked on rebuilt field, got: " + vanillaInputCalls.get());
            check(backend.beginCount >= 1,
                "tapping rebuilt Jump field must open MobileBlockFieldDialog (begin mobile IME)");

            // Close any open MobileBlockFieldDialog
            for(Element child : Core.scene.root.getChildren().copy()){
                if(child instanceof MobileBlockFieldDialog d){
                    d.cancelAndClose();
                }
            }

            // Path B: Simulate SugarStatementElem.layout() re-running installOnContainer -> hooks rebuiltB proactively
            MobileBlockFieldDialog.installOnContainer(null, null, card);
            check(MobileBlockFieldDialog.isFieldHooked(rebuiltB),
                "post-layout installOnContainer must hook all remaining dynamically rebuilt TextFields");
        }finally{
            Vars.mobile = prevMobile;
            MobileImeBridge.setBackendForTest(null);
        }
    }

    private static void initHeadlessUi(){
        Scl.setProduct(1f);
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
        Font font = new Font(fd, new arc.graphics.g2d.TextureRegion(), false);
        Fonts.def = font;
        Fonts.outline = font;
        TextureRegionDrawable stub = new TextureRegionDrawable(){
            @Override public Drawable tint(arc.graphics.Color tint){ return this; }
            @Override public float imageSize(){ return 16f; }
            @Override public void draw(float x, float y, float width, float height){}
            @Override public void draw(float x, float y, float originX, float originY, float width, float height, float scaleX, float scaleY, float rotation){}
        };
        Tex.whiteui = stub;
        Styles.black6 = stub;
        Icon.cancelSmall = stub;
        Icon.trashSmall = stub;

        Styles.defaultLabel = new Label.LabelStyle(font, arc.graphics.Color.white);
        Styles.nodeField = new TextField.TextFieldStyle();
        Styles.nodeField.font = font;
        Styles.nodeField.fontColor = arc.graphics.Color.white;
        Styles.nodeField.background = stub;
        Styles.nodeField.cursor = stub;
        Styles.nodeField.selection = stub;

        Styles.cleart = new TextButton.TextButtonStyle();
        Styles.cleart.font = font;
        Styles.cleart.up = stub;
        Styles.cleart.over = stub;
        Styles.cleart.down = stub;

        Styles.clearNonei = new ImageButton.ImageButtonStyle();
        Styles.clearNonei.up = stub;
        Styles.clearNonei.over = stub;
        Styles.clearNonei.down = stub;
        Styles.clearNonei.imageUp = stub;

        Styles.noBarPane = new ScrollPane.ScrollPaneStyle();

        Styles.fullDialog = new Dialog.DialogStyle();
        Styles.fullDialog.titleFont = font;
        Styles.fullDialog.background = stub;

        Core.app = new arc.mock.MockApplication(){
            @Override public ApplicationType getType(){ return ApplicationType.android; }
            @Override public void post(Runnable r){ if(r != null) r.run(); }
        };
        Core.graphics = new arc.mock.MockGraphics(){
            @Override public int getWidth(){ return 360; }
            @Override public int getHeight(){ return 740; }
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
            private final AtlasRegion dummyRegion = new AtlasRegion();
            @Override public boolean has(String s){ return false; }
            @Override public AtlasRegion find(String name){ return dummyRegion; }
            @Override public AtlasRegion white(){ return dummyRegion; }
        };

        Scene scene = new Scene(new ScreenViewport());
        scene.resize(360, 740);
        Core.scene = scene;
    }

    private static void check(boolean cond, String msg){
        if(!cond) throw new AssertionError(msg);
    }
}

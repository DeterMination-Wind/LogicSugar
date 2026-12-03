package logicsugar.assist.annotation;

import arc.Core;
import arc.Events;
import arc.graphics.Color;
import arc.graphics.g2d.Draw;
import arc.graphics.g2d.Fill;
import arc.graphics.g2d.Font;
import arc.graphics.g2d.GlyphLayout;
import arc.graphics.g2d.Lines;
import arc.input.KeyBind;
import arc.input.KeyCode;
import arc.math.Mathf;
import arc.math.geom.Rect;
import arc.math.geom.Vec2;
import arc.scene.Element;
import arc.scene.event.InputEvent;
import arc.scene.event.InputListener;
import arc.scene.event.Touchable;
import arc.scene.ui.Button;
import arc.scene.ui.Label;
import arc.scene.ui.Slider;
import arc.scene.ui.TextArea;
import arc.scene.ui.TextButton;
import arc.scene.ui.layout.Scl;
import arc.scene.ui.layout.Table;
import arc.struct.Seq;
import arc.util.Align;
import arc.util.Log;
import mindustry.Vars;
import mindustry.game.EventType;
import mindustry.gen.Icon;
import mindustry.gen.Tex;
import mindustry.graphics.Drawf;
import mindustry.graphics.Layer;
import mindustry.graphics.Pal;
import mindustry.ui.Fonts;
import mindustry.ui.Styles;
import mindustry.ui.dialogs.BaseDialog;

import static mindustry.Vars.tilesize;

/**
 * Client-side world annotation overlay:
 * <ul>
 *   <li>Player-configurable hotkey: hold to box-select (drag) or click-select tiles and outline
 *       their perimeter in vivid colors, or switch to erase mode to tap-delete.</li>
 *   <li>Add freely positioned world-space text boxes with an inline font-size GUI directly beneath
 *       the text input, plus color and outline style controls.</li>
 *   <li>Drag any text box in world space to reposition it; click to edit or right-click to delete.</li>
 * </ul>
 *
 * <p>Display-only: never modifies mlog or world save bytes, preserving full vanilla multiplayer
 * compatibility. Per-map annotations are stored locally as UTF-8 {@code byte[]} in
 * {@link Core#settings} (avoiding {@code DataOutputStream.writeUTF}'s 64 KB cap).</p>
 */
public final class WorldAnnotationOverlay{
    public static final String KEYBIND_NAME = "logicsugar_region_mark";
    public static final String KEYBIND_CATEGORY = "logicsugar";
    public static final String settingVisible = "logicsugar.regionMark.visible";
    public static final String settingStrokePct = "logicsugar.regionMark.stroke";
    private static final String DATA_KEY_PREFIX = "logicsugar.regionMark.data.";

    private static final float BASE_WORLD_FONT_SCALE = 0.25f;
    private static final float DRAG_THRESHOLD_DP = 5f;
    private static final float TEXT_HIT_PADDING_WORLD = 2.5f;

    public static KeyBind hotkey;

    private static final WorldAnnotationModel model = new WorldAnnotationModel();
    private static final Rect camBounds = new Rect();
    private static final Color tmpColor = new Color();

    private static boolean initialized;
    private static boolean hudInstalled;

    public static volatile boolean visible = true;
    public static volatile int strokePct = 100;

    private static boolean pinned = false;
    private static WorldAnnotationModel.SelectMode selectMode = WorldAnnotationModel.SelectMode.box;
    private static final Color activeColor = Color.valueOf(WorldAnnotationModel.PRESET_HEX[0]);
    private static WorldAnnotationModel.OutlineStyle lastOutline = WorldAnnotationModel.OutlineStyle.white;
    private static float lastFontScale = WorldAnnotationModel.DEFAULT_FONT_SCALE;

    // Active click-select region group (allows building non-rectangular/diagonal shapes)
    private static WorldAnnotationModel.RegionMark activeClickRegion;
    private static WorldAnnotationModel.RegionMark lastCreatedRegion;

    // Drag states
    private static boolean draggingBox;
    private static int boxStartTx, boxStartTy;
    private static int boxCurTx, boxCurTy;

    private static boolean clickPainting;
    private static boolean clickPaintAdd;
    private static int lastPaintedTx = Integer.MIN_VALUE, lastPaintedTy = Integer.MIN_VALUE;

    private static WorldAnnotationModel.TextBoxMark draggingText;
    private static boolean textActuallyDragged;
    private static float textDragStartScreenX, textDragStartScreenY;
    private static float textDragOffsetWorldX, textDragOffsetWorldY;
    private static boolean textDragUndoPushed;

    private static WorldAnnotationModel.TextBoxMark hoveredText;

    // HUD elements
    private static Element captureLayer;
    private static Table toolbarRoot;
    private static TextButton modeButton;
    private static TextButton newGroupButton;
    private static TextButton pinButton;
    private static TextButton visButton;
    private static TextButton undoButton;
    private static Label hintLabel;
    private static final Seq<Button> swatchButtons = new Seq<>();

    private WorldAnnotationOverlay(){}

    public static synchronized void init(){
        if(initialized || Vars.headless) return;
        initialized = true;

        try{
            hotkey = KeyBind.add(KEYBIND_NAME, KeyCode.unset, KEYBIND_CATEGORY);
        }catch(Throwable t){
            Log.warn("LogicSugar: failed to register world annotation keybind.", t);
        }

        applySettings();

        Events.run(EventType.Trigger.drawOver, WorldAnnotationOverlay::drawWorld);
        Events.run(EventType.Trigger.update, WorldAnnotationOverlay::update);
        Events.on(EventType.WorldLoadEvent.class, e -> loadForCurrentMap());
        Events.on(EventType.ResetEvent.class, e -> {
            clearTransientInteraction();
            pinned = false;
            model.resetWithoutUndo();
            activeClickRegion = null;
            lastCreatedRegion = null;
        });
        Events.on(EventType.ClientLoadEvent.class, e -> Core.app.post(WorldAnnotationOverlay::ensureHudInstalled));
        SchematicAnnotations.init();
    }

    public static void applySettings(){
        if(Core.settings == null) return;
        visible = Core.settings.getBool(settingVisible, true);
        strokePct = Mathf.clamp(Core.settings.getInt(settingStrokePct, 100), 60, 200);
        refreshToolbarState();
    }

    public static boolean isPinned(){
        return pinned;
    }

    public static void setPinned(boolean value){
        pinned = value;
        if(!pinned){
            rollbackAndClearDrag();
        }
        refreshToolbarState();
    }

    public static void togglePinned(){
        setPinned(!pinned);
    }

    public static String hotkeyDisplayName(){
        if(hotkey == null || hotkey.isUnset() || hotkey.value == null || hotkey.value.key == null || hotkey.value.key == KeyCode.unset){
            return Core.bundle.get("logicsugar.regionMark.unbound", "Unbound");
        }
        return hotkey.value.key.toString();
    }

    public static void bindHotkey(KeyCode code){
        if(hotkey == null || code == null) return;
        if(code == KeyCode.unset){
            clearHotkey();
            return;
        }
        hotkey.value = new KeyBind.Axis(code);
        hotkey.save();
    }

    public static void clearHotkey(){
        if(hotkey == null) return;
        hotkey.unset();
        hotkey.save();
    }

    private static boolean isHotkeyDown(){
        if(hotkey == null || hotkey.isUnset() || Core.input == null) return false;
        try{
            return Core.input.keyDown(hotkey);
        }catch(Throwable ignored){
            return false;
        }
    }

    private static boolean inPlayableWorld(){
        return Vars.state != null && Vars.state.isGame() && Vars.world != null && Vars.world.width() > 0 && Vars.world.height() > 0;
    }

    private static boolean isUiBlockingInput(){
        if(Core.scene == null) return true;
        return Core.scene.hasDialog() || Core.scene.hasField();
    }

    private static boolean isDragInProgress(){
        return draggingBox || clickPainting || draggingText != null;
    }

    private static boolean isAnnotationModeActive(){
        if(!inPlayableWorld() || isUiBlockingInput()) return false;
        return pinned || isHotkeyDown();
    }

    static float currentBorderThickness(){
        return WorldAnnotationModel.BASE_BORDER_THICKNESS * (strokePct / 100f);
    }

    private static void ensureHudInstalled(){
        if(hudInstalled || Vars.ui == null || Vars.ui.hudGroup == null) return;
        hudInstalled = true;

        captureLayer = new Element(){
            @Override
            public void act(float delta){
                super.act(delta);
                if(Core.scene != null){
                    setBounds(0f, 0f, Core.scene.getWidth(), Core.scene.getHeight());
                }
            }
        };
        captureLayer.setFillParent(true);
        captureLayer.touchable = Touchable.disabled;
        captureLayer.addListener(new InputListener(){
            @Override
            public boolean touchDown(InputEvent event, float x, float y, int pointer, KeyCode button){
                if(pointer != 0) return false;
                if(!inPlayableWorld() || isUiBlockingInput()) return false;
                if(button != KeyCode.mouseLeft && button != KeyCode.mouseRight) return false;

                Vec2 world = Core.input.mouseWorld();
                float wx = world.x;
                float wy = world.y;
                int tx = worldToTileX(wx);
                int ty = worldToTileY(wy);

                if(button == KeyCode.mouseRight){
                    handleRightClick(wx, wy, tx, ty);
                    return true;
                }

                // Eraser mode: tap/click deletes text box or region (essential for touch/mobile).
                if(selectMode == WorldAnnotationModel.SelectMode.erase){
                    deleteAt(wx, wy, tx, ty);
                    return true;
                }

                // Left click: prioritize text box hit so labels can be dragged or edited smoothly.
                WorldAnnotationModel.TextBoxMark hitText = model.findTextBoxAt(wx, wy, TEXT_HIT_PADDING_WORLD, WorldAnnotationOverlay::measureTextHalfBounds);
                if(hitText != null){
                    draggingText = hitText;
                    textActuallyDragged = false;
                    textDragUndoPushed = false;
                    textDragStartScreenX = Core.input.mouseX();
                    textDragStartScreenY = Core.input.mouseY();
                    textDragOffsetWorldX = hitText.x - wx;
                    textDragOffsetWorldY = hitText.y - wy;
                    return true;
                }

                if(selectMode == WorldAnnotationModel.SelectMode.box){
                    draggingBox = true;
                    boxStartTx = tx;
                    boxStartTy = ty;
                    boxCurTx = tx;
                    boxCurTy = ty;
                }else{
                    beginClickPaint(tx, ty);
                }
                return true;
            }

            @Override
            public void touchDragged(InputEvent event, float x, float y, int pointer){
                if(pointer != 0) return;
                Vec2 world = Core.input.mouseWorld();
                float wx = world.x;
                float wy = world.y;

                if(draggingText != null){
                    float threshold = Scl.scl(DRAG_THRESHOLD_DP);
                    float dx = Core.input.mouseX() - textDragStartScreenX;
                    float dy = Core.input.mouseY() - textDragStartScreenY;
                    if(!textActuallyDragged && (dx * dx + dy * dy) >= threshold * threshold){
                        textActuallyDragged = true;
                        if(!textDragUndoPushed){
                            model.pushUndo();
                            textDragUndoPushed = true;
                        }
                    }
                    if(textActuallyDragged){
                        draggingText.x = wx + textDragOffsetWorldX;
                        draggingText.y = wy + textDragOffsetWorldY;
                    }
                    return;
                }

                int tx = worldToTileX(wx);
                int ty = worldToTileY(wy);
                if(draggingBox){
                    boxCurTx = tx;
                    boxCurTy = ty;
                }else if(clickPainting){
                    continueClickPaint(tx, ty);
                }
            }

            @Override
            public void touchUp(InputEvent event, float x, float y, int pointer, KeyCode button){
                if(pointer != 0 || button != KeyCode.mouseLeft) return;

                if(draggingText != null){
                    WorldAnnotationModel.TextBoxMark target = draggingText;
                    boolean moved = textActuallyDragged;
                    draggingText = null;
                    textActuallyDragged = false;
                    textDragUndoPushed = false;
                    if(moved){
                        saveForCurrentMap();
                        refreshToolbarState();
                    }else if(model.textBoxes.contains(target, true)){
                        showTextBoxDialog(target, target.x, target.y);
                    }
                    return;
                }

                if(draggingBox){
                    draggingBox = false;
                    if(inPlayableWorld()){
                        lastCreatedRegion = model.addRectRegion(boxStartTx, boxStartTy, boxCurTx, boxCurTy, activeColor);
                        if(!visible){
                            setVisible(true);
                        }
                        saveForCurrentMap();
                        refreshToolbarState();
                    }
                    return;
                }

                if(clickPainting){
                    clickPainting = false;
                    lastPaintedTx = Integer.MIN_VALUE;
                    lastPaintedTy = Integer.MIN_VALUE;
                    saveForCurrentMap();
                    refreshToolbarState();
                }
            }
        });

        Vars.ui.hudGroup.addChild(captureLayer);

        toolbarRoot = new Table();
        toolbarRoot.setFillParent(true);
        toolbarRoot.top().marginTop(8f);
        toolbarRoot.touchable = Touchable.childrenOnly;
        toolbarRoot.visible = false;

        toolbarRoot.table(Styles.black6, bar -> {
            bar.margin(6f).defaults().pad(2f);

            // Row 1: mode, new group, + text, undo, clear, hide/show, pin/unpin (compact for narrow/mobile screens)
            bar.table(row -> {
                row.defaults().pad(2f);

                modeButton = row.button("", Styles.flatt, () -> {
                    selectMode = switch(selectMode){
                        case box -> WorldAnnotationModel.SelectMode.click;
                        case click -> WorldAnnotationModel.SelectMode.erase;
                        case erase -> WorldAnnotationModel.SelectMode.box;
                    };
                    if(selectMode != WorldAnnotationModel.SelectMode.click){
                        activeClickRegion = null;
                    }
                    refreshToolbarState();
                }).height(34f).minWidth(80f).get();

                newGroupButton = row.button(Core.bundle.get("logicsugar.regionMark.newGroup", "New"), Styles.flatt, () -> {
                    activeClickRegion = null;
                    if(Vars.ui != null){
                        Vars.ui.showInfoFade(Core.bundle.get("logicsugar.regionMark.newGroupToast", "Started a new tile group"));
                    }
                }).height(34f).minWidth(48f).get();

                row.button(Core.bundle.get("logicsugar.regionMark.addText", "+ Text"), Styles.flatt, () -> {
                    float wx = defaultNewTextX();
                    float wy = defaultNewTextY();
                    showTextBoxDialog(null, wx, wy);
                }).height(34f).minWidth(72f);

                undoButton = row.button(Core.bundle.get("logicsugar.regionMark.undo", "Undo"), Styles.flatt, () -> {
                    if(model.undo()){
                        activeClickRegion = null;
                        lastCreatedRegion = model.regions.isEmpty() ? null : model.regions.peek();
                        saveForCurrentMap();
                        refreshToolbarState();
                    }
                }).height(34f).minWidth(50f).get();

                row.button(Core.bundle.get("logicsugar.regionMark.clear", "Clear"), Styles.flatt, () -> {
                    if(model.isEmpty()) return;
                    if(Vars.ui != null){
                        Vars.ui.showConfirm(
                            Core.bundle.get("logicsugar.regionMark.clearTitle", "Clear annotations"),
                            Core.bundle.get("logicsugar.regionMark.clearConfirm", "Remove all region borders and text boxes on this map?"),
                            () -> {
                                model.clearAll();
                                activeClickRegion = null;
                                lastCreatedRegion = null;
                                saveForCurrentMap();
                                refreshToolbarState();
                            }
                        );
                    }
                }).height(34f).minWidth(50f);

                visButton = row.button("", Styles.flatt, () -> {
                    setVisible(!visible);
                    refreshToolbarState();
                }).height(34f).minWidth(50f).get();

                pinButton = row.button("", Styles.flatt, WorldAnnotationOverlay::togglePinned)
                    .height(34f).minWidth(50f).get();
            }).row();

            // Row 2: color swatches + custom color picker
            bar.table(colors -> {
                colors.defaults().pad(2f);
                swatchButtons.clear();
                for(String hex : WorldAnnotationModel.PRESET_HEX){
                    Color swatch = Color.valueOf(hex);
                    Button b = colors.button(btn -> {
                        btn.image(Tex.whiteui).color(swatch).size(18f);
                    }, Styles.flatt, () -> selectActiveColor(swatch)).size(28f).get();
                    b.userObject = hex;
                    swatchButtons.add(b);
                }

                colors.button(btn -> {
                    btn.image(Tex.whiteui).color(activeColor).size(18f).update(img -> img.setColor(activeColor));
                }, Styles.defaultt, () -> {
                    if(Vars.ui != null && Vars.ui.picker != null){
                        Vars.ui.picker.show(activeColor, false, WorldAnnotationOverlay::selectActiveColor);
                    }
                }).size(32f).tooltip(Core.bundle.get("logicsugar.regionMark.customColor", "Custom color"));
            }).row();

            hintLabel = bar.add("").color(Color.lightGray).fontScale(0.8f).padTop(1f).get();
        });

        Vars.ui.hudGroup.addChild(toolbarRoot);
        refreshToolbarState();
    }

    private static void selectActiveColor(Color c){
        if(c == null) return;
        activeColor.set(c);
        activeColor.a = 1f;
        // Switching colors in click mode starts a new color group automatically.
        if(activeClickRegion != null && !WorldAnnotationModel.colorToHex(activeClickRegion.color).equals(WorldAnnotationModel.colorToHex(activeColor))){
            activeClickRegion = null;
        }
        refreshToolbarState();
    }

    private static void setVisible(boolean value){
        visible = value;
        if(Core.settings != null){
            Core.settings.put(settingVisible, visible);
        }
    }

    private static void refreshToolbarState(){
        if(modeButton == null) return;
        modeButton.setText(switch(selectMode){
            case box -> Core.bundle.get("logicsugar.regionMark.mode.box", "Box Select");
            case click -> Core.bundle.get("logicsugar.regionMark.mode.click", "Click Select");
            case erase -> Core.bundle.get("logicsugar.regionMark.mode.erase", "Erase");
        });
        boolean isClick = selectMode == WorldAnnotationModel.SelectMode.click;
        if(newGroupButton != null){
            newGroupButton.setDisabled(!isClick);
            newGroupButton.color.a = isClick ? 1f : 0.45f;
        }
        if(undoButton != null){
            undoButton.setDisabled(!model.canUndo());
        }
        if(visButton != null){
            visButton.setText(visible
                ? Core.bundle.get("logicsugar.regionMark.hide", "Hide")
                : Core.bundle.get("logicsugar.regionMark.show", "Show"));
        }
        if(pinButton != null){
            pinButton.setText(pinned
                ? Core.bundle.get("logicsugar.regionMark.unpin", "Unpin")
                : Core.bundle.get("logicsugar.regionMark.pin", "Pin"));
        }
        String activeHex = WorldAnnotationModel.colorToHex(activeColor);
        for(int i = 0; i < swatchButtons.size; i++){
            Button b = swatchButtons.get(i);
            boolean selected = activeHex.equals(b.userObject);
            b.setStyle(selected ? Styles.defaultt : Styles.flatt);
        }
        if(hintLabel != null){
            hintLabel.setText(switch(selectMode){
                case box -> Core.bundle.get("logicsugar.regionMark.hint.box", "Drag to box-select | Drag text to move | Click text to edit | Right-click to delete");
                case click -> Core.bundle.get("logicsugar.regionMark.hint.click", "Click/drag tiles to mark | Drag text to move | Click text to edit | Right-click to delete");
                case erase -> Core.bundle.get("logicsugar.regionMark.hint.erase", "Click any text box or colored region to delete");
            });
        }
    }

    private static void update(){
        if(!hudInstalled){
            ensureHudInstalled();
            if(!hudInstalled) return;
        }

        if(!inPlayableWorld() || isUiBlockingInput()){
            if(isDragInProgress()) rollbackAndClearDrag();
            captureLayer.touchable = Touchable.disabled;
            toolbarRoot.visible = false;
            hoveredText = null;
            return;
        }

        // Guard against lost touchUp (e.g., Alt+Tab / focus loss while dragging)
        if(isDragInProgress() && Core.input != null && !Core.input.isTouched()){
            rollbackAndClearDrag();
        }

        boolean active = isAnnotationModeActive();
        boolean keepCapture = active || isDragInProgress();
        captureLayer.touchable = keepCapture ? Touchable.enabled : Touchable.disabled;
        toolbarRoot.visible = active;

        if(active && !isDragInProgress() && selectMode != WorldAnnotationModel.SelectMode.erase){
            Vec2 world = Core.input.mouseWorld();
            hoveredText = model.findTextBoxAt(world.x, world.y, TEXT_HIT_PADDING_WORLD, WorldAnnotationOverlay::measureTextHalfBounds);
        }else if(!active){
            hoveredText = null;
        }

        // Ctrl+Z quick undo while annotation mode is active
        if(active && !isDragInProgress() && Core.input.ctrl() && Core.input.keyTap(KeyCode.z)){
            if(model.undo()){
                activeClickRegion = null;
                lastCreatedRegion = model.regions.isEmpty() ? null : model.regions.peek();
                saveForCurrentMap();
                refreshToolbarState();
            }
        }
    }

    private static void rollbackAndClearDrag(){
        if(clickPainting || textDragUndoPushed){
            model.undo();
            activeClickRegion = null;
            lastCreatedRegion = model.regions.isEmpty() ? null : model.regions.peek();
        }
        clearTransientInteraction();
        refreshToolbarState();
    }

    private static void clearTransientInteraction(){
        draggingBox = false;
        clickPainting = false;
        draggingText = null;
        textActuallyDragged = false;
        textDragUndoPushed = false;
        hoveredText = null;
        lastPaintedTx = Integer.MIN_VALUE;
        lastPaintedTy = Integer.MIN_VALUE;
    }

    private static void beginClickPaint(int tx, int ty){
        if(!visible){
            setVisible(true);
        }
        if(activeClickRegion != null && !model.regions.contains(activeClickRegion, true)){
            activeClickRegion = null;
        }
        if(activeClickRegion != null && activeClickRegion.containsTile(tx, ty)){
            clickPaintAdd = false;
        }else{
            clickPaintAdd = true;
        }
        model.pushUndo();
        clickPainting = true;
        lastPaintedTx = tx;
        lastPaintedTy = ty;
        activeClickRegion = model.paintTileInRegion(activeClickRegion, tx, ty, clickPaintAdd, activeColor);
        if(activeClickRegion != null){
            lastCreatedRegion = activeClickRegion;
        }
    }

    private static void continueClickPaint(int tx, int ty){
        if(tx == lastPaintedTx && ty == lastPaintedTy) return;
        lastPaintedTx = tx;
        lastPaintedTy = ty;
        activeClickRegion = model.paintTileInRegion(activeClickRegion, tx, ty, clickPaintAdd, activeColor);
        if(activeClickRegion != null){
            lastCreatedRegion = activeClickRegion;
        }
    }

    private static void handleRightClick(float wx, float wy, int tx, int ty){
        if(isDragInProgress()){
            rollbackAndClearDrag();
            return;
        }
        deleteAt(wx, wy, tx, ty);
    }

    private static void deleteAt(float wx, float wy, int tx, int ty){
        WorldAnnotationModel.TextBoxMark hitText = model.findTextBoxAt(wx, wy, TEXT_HIT_PADDING_WORLD, WorldAnnotationOverlay::measureTextHalfBounds);
        if(hitText != null){
            if(model.removeTextBox(hitText)){
                saveForCurrentMap();
                refreshToolbarState();
            }
            return;
        }
        WorldAnnotationModel.RegionMark hitRegion = model.findRegionAtTile(tx, ty);
        if(hitRegion != null){
            if(hitRegion == activeClickRegion) activeClickRegion = null;
            if(hitRegion == lastCreatedRegion) lastCreatedRegion = null;
            if(model.removeRegion(hitRegion)){
                saveForCurrentMap();
                refreshToolbarState();
            }
        }
    }

    private static float defaultNewTextX(){
        if(lastCreatedRegion != null && model.regions.contains(lastCreatedRegion, true)){
            return lastCreatedRegion.centerWorldX();
        }
        return Core.camera != null ? Core.camera.position.x : 0f;
    }

    private static float defaultNewTextY(){
        if(lastCreatedRegion != null && model.regions.contains(lastCreatedRegion, true)){
            return lastCreatedRegion.topWorldY() + tilesize * 0.6f;
        }
        return Core.camera != null ? Core.camera.position.y : 0f;
    }

    /**
     * Opens the Add/Edit Text Box dialog.
     *
     * <p>Places the interactive font-size GUI (slider + +/- buttons + live percentage) directly
     * beneath the text input field, followed by a live styled preview, color palette, and outline
     * style toggle.</p>
     */
    public static void showTextBoxDialog(WorldAnnotationModel.TextBoxMark existing, float worldX, float worldY){
        boolean isEdit = existing != null;
        String title = isEdit
            ? Core.bundle.get("logicsugar.regionMark.editTextTitle", "Edit Text Box")
            : Core.bundle.get("logicsugar.regionMark.addTextTitle", "Add Text Box");

        BaseDialog dialog = new BaseDialog(title);
        Color chosenColor = new Color(isEdit ? existing.color : activeColor);
        chosenColor.a = 1f;
        float[] chosenScale = {isEdit ? existing.fontScale : lastFontScale};
        WorldAnnotationModel.OutlineStyle[] chosenOutline = {isEdit ? existing.outline : lastOutline};

        float fieldW = Math.min(420f, Core.graphics.getWidth() / 1.25f / Scl.scl(1f));

        dialog.cont.defaults().pad(4f);

        // 1. Text input box
        TextArea input = new TextArea(isEdit ? existing.text : "");
        input.setMessageText(Core.bundle.get("logicsugar.regionMark.textPlaceholder", "Enter label text..."));
        dialog.cont.add(input).width(fieldW).height(76f).row();

        // 2. Font size GUI directly below the text input box
        Label[] previewRef = {null};
        Label[] sizePctLabel = {null};
        Slider[] sliderRef = {null};
        Label.LabelStyle defPreviewStyle = new Label.LabelStyle(Fonts.def, Color.white);
        Label.LabelStyle outlinePreviewStyle = new Label.LabelStyle(Fonts.outline, Color.white);

        Runnable refreshPreview = () -> {
            int pct = Math.round(chosenScale[0] * 100f);
            if(sizePctLabel[0] != null){
                sizePctLabel[0].setText(pct + "%");
            }
            if(sliderRef[0] != null && Math.abs(sliderRef[0].getValue() - pct) > 0.5f){
                sliderRef[0].setValue(pct);
            }
            if(previewRef[0] != null){
                String raw = input.getText().trim().isEmpty()
                    ? Core.bundle.get("logicsugar.regionMark.previewSample", "Sample Label")
                    : input.getText();
                // Escape '[' so Mindustry's color markup parser does not swallow literal brackets
                previewRef[0].setText(raw.replace("[", "[["));
                previewRef[0].setStyle(chosenOutline[0] == WorldAnnotationModel.OutlineStyle.dark ? outlinePreviewStyle : defPreviewStyle);
                previewRef[0].setColor(chosenColor);
                previewRef[0].setFontScale(Mathf.clamp(chosenScale[0] * 0.9f, 0.55f, 1.9f));
            }
        };

        dialog.cont.table(Styles.black3, sizeBar -> {
            sizeBar.margin(6f).defaults().pad(3f);
            sizeBar.add(Core.bundle.get("logicsugar.regionMark.fontSize", "Font Size")).padRight(4f);

            sizeBar.button("-", Styles.flatt, () -> {
                chosenScale[0] = WorldAnnotationModel.clampFontScale(Math.round(chosenScale[0] * 10f - 1f) / 10f);
                refreshPreview.run();
            }).size(32f);

            Slider slider = new Slider(
                WorldAnnotationModel.MIN_FONT_SCALE * 100f,
                WorldAnnotationModel.MAX_FONT_SCALE * 100f,
                10f,
                false
            );
            slider.setValue(Math.round(chosenScale[0] * 100f));
            slider.moved(v -> {
                chosenScale[0] = WorldAnnotationModel.clampFontScale(v / 100f);
                refreshPreview.run();
            });
            sliderRef[0] = slider;
            sizeBar.add(slider).growX().minWidth(120f);

            sizeBar.button("+", Styles.flatt, () -> {
                chosenScale[0] = WorldAnnotationModel.clampFontScale(Math.round(chosenScale[0] * 10f + 1f) / 10f);
                refreshPreview.run();
            }).size(32f);

            sizePctLabel[0] = sizeBar.add(Math.round(chosenScale[0] * 100f) + "%").width(48f).labelAlign(Align.right).get();
        }).width(fieldW).row();

        // 3. Live styled preview
        dialog.cont.table(Styles.black5, box -> {
            box.margin(8f);
            Label prev = box.add("").get();
            prev.setAlignment(Align.center);
            previewRef[0] = prev;
        }).width(fieldW).minHeight(52f).row();

        input.changed(refreshPreview);

        // 4. Color palette + custom color picker (wraps gracefully on narrow screens)
        dialog.cont.table(colors -> {
            colors.left().defaults().pad(2f);
            colors.add(Core.bundle.get("logicsugar.regionMark.color", "Color")).padRight(4f);
            colors.table(grid -> {
                grid.left().defaults().pad(2f);
                int perRow = fieldW < 340f ? 5 : 10;
                int count = 0;
                for(String hex : WorldAnnotationModel.PRESET_HEX){
                    Color swatch = Color.valueOf(hex);
                    grid.button(btn -> btn.image(Tex.whiteui).color(swatch).size(18f), Styles.flatt, () -> {
                        chosenColor.set(swatch);
                        chosenColor.a = 1f;
                        refreshPreview.run();
                    }).size(28f);
                    if(++count % perRow == 0) grid.row();
                }
                grid.button(btn -> btn.image(Tex.whiteui).color(chosenColor).size(18f).update(img -> img.setColor(chosenColor)),
                    Styles.defaultt, () -> {
                        if(Vars.ui != null && Vars.ui.picker != null){
                            Vars.ui.picker.show(chosenColor, false, c -> {
                                chosenColor.set(c);
                                chosenColor.a = 1f;
                                refreshPreview.run();
                            });
                        }
                    }).size(32f);
            }).growX().left();
        }).width(fieldW).row();

        // 5. Outline style selector (White / Dark / None)
        dialog.cont.table(outRow -> {
            outRow.left().defaults().pad(2f);
            outRow.add(Core.bundle.get("logicsugar.regionMark.outline", "Outline")).padRight(4f);
            TextButton[] outlineBtns = new TextButton[WorldAnnotationModel.OutlineStyle.values().length];
            WorldAnnotationModel.OutlineStyle[] styles = WorldAnnotationModel.OutlineStyle.values();
            Runnable syncOutlineButtons = () -> {
                for(int i = 0; i < styles.length; i++){
                    outlineBtns[i].setStyle(chosenOutline[0] == styles[i] ? Styles.defaultt : Styles.flatt);
                }
                refreshPreview.run();
            };
            for(int i = 0; i < styles.length; i++){
                WorldAnnotationModel.OutlineStyle st = styles[i];
                String lbl = Core.bundle.get("logicsugar.regionMark.outline." + st.id, st.id);
                outlineBtns[i] = outRow.button(lbl, Styles.flatt, () -> {
                    chosenOutline[0] = st;
                    syncOutlineButtons.run();
                }).height(36f).minWidth(76f).get();
            }
            syncOutlineButtons.run();
        }).width(fieldW).row();

        dialog.buttons.defaults().size(120f, 48f).pad(4f);
        dialog.buttons.button("@cancel", Icon.cancel, dialog::hide);
        if(isEdit){
            dialog.buttons.button("@delete", Icon.trash, () -> {
                model.removeTextBox(existing);
                saveForCurrentMap();
                refreshToolbarState();
                dialog.hide();
            });
        }
        dialog.buttons.button("@ok", Icon.ok, () -> {
            String text = input.getText().trim();
            if(text.isEmpty()){
                if(isEdit){
                    model.removeTextBox(existing);
                    saveForCurrentMap();
                    refreshToolbarState();
                }
                dialog.hide();
                return;
            }
            lastFontScale = chosenScale[0];
            lastOutline = chosenOutline[0];
            if(isEdit){
                model.updateTextBox(existing, text, chosenScale[0], chosenColor, chosenOutline[0]);
            }else{
                model.addTextBox(text, worldX, worldY, chosenScale[0], chosenColor, chosenOutline[0]);
                if(!visible){
                    setVisible(true);
                }
            }
            saveForCurrentMap();
            refreshToolbarState();
            dialog.hide();
        });

        dialog.closeOnBack();
        dialog.show();
        Core.scene.setKeyboardFocus(input);
    }

    // ===== World Rendering =====

    private static void drawWorld(){
        if(!inPlayableWorld()) return;

        boolean active = isAnnotationModeActive();
        if(!visible && !active && !isDragInProgress()) return;

        Core.camera.bounds(camBounds);
        camBounds.grow(tilesize * 8f);

        float prevZ = Draw.z();
        float thickness = currentBorderThickness();

        // 1. Region borders
        if(visible){
            Draw.z(Layer.overlayUI);
            for(int i = 0; i < model.regions.size; i++){
                WorldAnnotationModel.RegionMark mark = model.regions.get(i);
                if(mark.isEmpty()) continue;
                if(mark.maxWorldX() < camBounds.x || mark.minWorldX() > camBounds.x + camBounds.width
                    || mark.maxWorldY() < camBounds.y || mark.minWorldY() > camBounds.y + camBounds.height){
                    continue;
                }
                Draw.color(mark.color);
                Seq<WorldAnnotationModel.EdgeRect> edges = mark.perimeterEdges(thickness);
                for(int j = 0; j < edges.size; j++){
                    WorldAnnotationModel.EdgeRect e = edges.get(j);
                    Fill.rect(e.cx, e.cy, e.w, e.h);
                }
            }
            Draw.reset();
        }

        // 2. Live box-select preview or click-select tile cursor
        if(draggingBox){
            drawBoxPreview(boxStartTx, boxStartTy, boxCurTx, boxCurTy, thickness);
        }else if(active && selectMode == WorldAnnotationModel.SelectMode.click && draggingText == null && hoveredText == null){
            Vec2 world = Core.input.mouseWorld();
            int tx = worldToTileX(world.x);
            int ty = worldToTileY(world.y);
            Draw.z(Layer.overlayUI + 0.01f);
            Draw.color(activeColor, 0.22f);
            Fill.rect(tx * tilesize, ty * tilesize, tilesize, tilesize);
            Draw.color(activeColor, 0.9f);
            Lines.stroke(0.75f);
            Lines.rect(tx * tilesize - tilesize * 0.5f, ty * tilesize - tilesize * 0.5f, tilesize, tilesize);
            Draw.reset();
        }

        // 3. Text boxes: Drawf.text() switches to Layer.endPixeled when pixelated and returns previous z.
        if(visible && !model.textBoxes.isEmpty()){
            Draw.z(Layer.overlayUI + 0.05f);
            float textPrevZ = Drawf.text();
            for(int i = 0; i < model.textBoxes.size; i++){
                WorldAnnotationModel.TextBoxMark mark = model.textBoxes.get(i);
                if(mark.text.isEmpty()) continue;
                // Coarse frustum cull (generous margin so wide labels never pop out early)
                if(!camBounds.contains(mark.x, mark.y)){
                    float margin = Math.max(tilesize * 12f, mark.text.length() * 3f * mark.fontScale);
                    if(mark.x + margin < camBounds.x || mark.x - margin > camBounds.x + camBounds.width
                        || mark.y + margin < camBounds.y || mark.y - margin > camBounds.y + camBounds.height){
                        continue;
                    }
                }
                boolean highlight = (mark == draggingText) || (active && mark == hoveredText);
                drawTextBox(mark, highlight);
            }
            Draw.reset();
            Draw.z(textPrevZ);
        }

        Draw.z(prevZ);
    }

    private static void drawBoxPreview(int x1, int y1, int x2, int y2, float thickness){
        int minX = Math.min(x1, x2);
        int maxX = Math.max(x1, x2);
        int minY = Math.min(y1, y2);
        int maxY = Math.max(y1, y2);

        float half = tilesize * 0.5f;
        float left = minX * tilesize - half;
        float right = maxX * tilesize + half;
        float bottom = minY * tilesize - half;
        float top = maxY * tilesize + half;
        float w = right - left;
        float h = top - bottom;
        float cx = (left + right) * 0.5f;
        float cy = (bottom + top) * 0.5f;
        float halfT = thickness * 0.5f;

        Draw.z(Layer.overlayUI + 0.02f);
        Draw.color(activeColor, 0.16f);
        Fill.rect(cx, cy, w, h);

        Draw.color(activeColor, 0.95f);
        Fill.rect(cx, top - halfT, w, thickness);
        Fill.rect(cx, bottom + halfT, w, thickness);
        Fill.rect(left + halfT, cy, thickness, h);
        Fill.rect(right - halfT, cy, thickness, h);
        Draw.reset();
    }

    static WorldAnnotationModel model(){
        return model;
    }

    static void addSchematicAnnotations(WorldAnnotationModel transformedLocal, int originTileX, int originTileY){
        if(SchematicAnnotations.instantiateIntoWorld(transformedLocal, model, originTileX, originTileY)){
            if(!visible){
                setVisible(true);
            }
            if(!model.regions.isEmpty()){
                lastCreatedRegion = model.regions.peek();
            }
            saveForCurrentMap();
            refreshToolbarState();
        }
    }

    static void drawTextBoxMark(WorldAnnotationModel.TextBoxMark mark, boolean highlight){
        drawTextBox(mark, highlight);
    }

    private static void drawTextBox(WorldAnnotationModel.TextBoxMark mark, boolean highlight){
        Font font = (mark.outline == WorldAnnotationModel.OutlineStyle.dark) ? Fonts.outline : Fonts.def;
        if(font == null) return;

        float scale = (BASE_WORLD_FONT_SCALE / Scl.scl(1f)) * mark.fontScale;
        boolean prevInts = font.usesIntegerPositions();
        boolean prevMarkup = font.getData().markupEnabled;
        float prevScaleX = font.getData().scaleX;
        float prevScaleY = font.getData().scaleY;
        Color prevColor = tmpColor.set(font.getColor());

        GlyphLayout layout = GlyphLayout.obtain();
        try{
            font.setUseIntegerPositions(false);
            font.getData().markupEnabled = false;
            font.getData().setScale(scale);
            layout.setText(font, mark.text);

            float drawY = mark.y + layout.height * 0.5f;

            if(mark.outline == WorldAnnotationModel.OutlineStyle.white){
                // 8-direction white halo matching the crisp sticker-outline style in the reference screenshot
                float d = 0.36f * mark.fontScale;
                float diag = d * 0.72f;
                font.setColor(Color.white);
                font.draw(mark.text, mark.x - d, drawY, 0f, Align.center, false);
                font.draw(mark.text, mark.x + d, drawY, 0f, Align.center, false);
                font.draw(mark.text, mark.x, drawY - d, 0f, Align.center, false);
                font.draw(mark.text, mark.x, drawY + d, 0f, Align.center, false);
                font.draw(mark.text, mark.x - diag, drawY - diag, 0f, Align.center, false);
                font.draw(mark.text, mark.x + diag, drawY - diag, 0f, Align.center, false);
                font.draw(mark.text, mark.x - diag, drawY + diag, 0f, Align.center, false);
                font.draw(mark.text, mark.x + diag, drawY + diag, 0f, Align.center, false);
            }

            font.setColor(mark.color);
            font.draw(mark.text, mark.x, drawY, 0f, Align.center, false);

            if(highlight){
                float pad = 1.8f;
                float halfW = layout.width * 0.5f + pad;
                float halfH = layout.height * 0.5f + pad;
                Draw.color(Pal.accent, 0.9f);
                Lines.stroke(0.55f);
                Lines.rect(mark.x - halfW, mark.y - halfH, halfW * 2f, halfH * 2f);
                Draw.reset();
            }
        }finally{
            layout.free();
            font.setUseIntegerPositions(prevInts);
            font.getData().markupEnabled = prevMarkup;
            font.getData().setScale(prevScaleX, prevScaleY);
            font.setColor(prevColor);
        }
    }

    static void measureTextHalfBounds(WorldAnnotationModel.TextBoxMark mark, float[] out){
        Font font = (mark.outline == WorldAnnotationModel.OutlineStyle.dark) ? Fonts.outline : Fonts.def;
        if(font == null){
            out[0] = Math.max(8f, mark.text.length() * 2.2f * mark.fontScale);
            out[1] = 3.5f * mark.fontScale;
            return;
        }
        float scale = (BASE_WORLD_FONT_SCALE / Scl.scl(1f)) * mark.fontScale;
        boolean prevInts = font.usesIntegerPositions();
        boolean prevMarkup = font.getData().markupEnabled;
        float prevScaleX = font.getData().scaleX;
        float prevScaleY = font.getData().scaleY;
        GlyphLayout layout = GlyphLayout.obtain();
        try{
            font.setUseIntegerPositions(false);
            font.getData().markupEnabled = false;
            font.getData().setScale(scale);
            layout.setText(font, mark.text);
            out[0] = Math.max(4f, layout.width * 0.5f);
            out[1] = Math.max(3f, layout.height * 0.5f);
        }finally{
            layout.free();
            font.setUseIntegerPositions(prevInts);
            font.getData().markupEnabled = prevMarkup;
            font.getData().setScale(prevScaleX, prevScaleY);
        }
    }

    private static int worldToTileX(float worldX){
        int tx = Mathf.round(worldX / tilesize);
        if(Vars.world != null && Vars.world.width() > 0){
            return Mathf.clamp(tx, 0, Vars.world.width() - 1);
        }
        return tx;
    }

    private static int worldToTileY(float worldY){
        int ty = Mathf.round(worldY / tilesize);
        if(Vars.world != null && Vars.world.height() > 0){
            return Mathf.clamp(ty, 0, Vars.world.height() - 1);
        }
        return ty;
    }

    // ===== Per-map Persistence =====

    static String mapStorageKey(){
        if(Vars.state == null || Vars.world == null) return null;
        String mapName = (Vars.state.map != null && Vars.state.map.name() != null)
            ? Vars.state.map.name()
            : "unnamed";
        int hash = mapName.hashCode();
        return DATA_KEY_PREFIX + Vars.world.width() + "x" + Vars.world.height() + "_" + Integer.toHexString(hash);
    }

    private static void saveForCurrentMap(){
        if(Core.settings == null) return;
        String key = mapStorageKey();
        if(key == null) return;
        if(model.isEmpty()){
            Core.settings.remove(key);
        }else{
            // Store as UTF-8 byte[] (Arc Settings type 5) to avoid DataOutputStream.writeUTF's 64 KB limit.
            Core.settings.put(key, model.serializeBytes());
        }
    }

    private static void loadForCurrentMap(){
        clearTransientInteraction();
        model.resetWithoutUndo();
        activeClickRegion = null;
        lastCreatedRegion = null;
        if(Core.settings == null) return;
        String key = mapStorageKey();
        if(key == null) return;
        byte[] rawBytes = Core.settings.getBytes(key, null);
        if(rawBytes != null && rawBytes.length > 0){
            model.deserializeBytes(rawBytes);
        }else{
            // Backward fallback if an older string entry exists
            String raw = Core.settings.getString(key, "");
            if(raw != null && !raw.isEmpty()){
                model.deserialize(raw);
            }
        }
        if(!model.regions.isEmpty()){
            lastCreatedRegion = model.regions.peek();
        }
        refreshToolbarState();
    }
}

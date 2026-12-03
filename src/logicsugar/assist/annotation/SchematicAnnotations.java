package logicsugar.assist.annotation;

import arc.Core;
import arc.Events;
import arc.graphics.g2d.Draw;
import arc.graphics.g2d.Fill;
import arc.math.Mathf;
import arc.math.geom.Point2;
import arc.scene.Element;
import arc.scene.Group;
import arc.scene.ui.CheckBox;
import arc.scene.ui.Dialog;
import arc.scene.ui.layout.Collapser;
import arc.struct.IntSet;
import arc.struct.ObjectSet;
import arc.struct.Seq;
import arc.util.Log;
import arc.util.Time;
import mindustry.Vars;
import mindustry.entities.units.BuildPlan;
import mindustry.game.EventType;
import mindustry.game.Schematic;
import mindustry.game.Schematics;
import mindustry.gen.Building;
import mindustry.graphics.Drawf;
import mindustry.graphics.Layer;
import mindustry.input.Binding;
import mindustry.input.DesktopInput;
import mindustry.input.InputHandler;
import mindustry.input.MobileInput;
import mindustry.input.PlaceMode;
import mindustry.world.Block;
import mindustry.world.Tile;
import mindustry.world.blocks.ConstructBlock;

import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;

import static mindustry.Vars.tilesize;

/**
 * Persists LogicSugar world region borders & text boxes inside vanilla Mindustry schematics via
 * {@link Schematic#tags} ({@value #TAG_KEY}).
 *
 * <ul>
 *   <li><b>Vanilla compatibility</b>: vanilla clients ignore unknown schematic tags with zero errors
 *       or visual clutter; LogicSugar clients decode and restore them on placement.</li>
 *   <li><b>Hard payload cap</b>: both encoding and decoding enforce {@value #MAX_TAG_BYTES} UTF-8
 *       bytes (line-boundary truncation, text boxes prioritized first).</li>
 *   <li><b>Strict schematic bounds</b>: both encoding and decoding reject any region tile or text
 *       box (full bounding box when font metrics are available) outside the schematic rectangle.</li>
 *   <li><b>Frontend UI</b>: injects default-checked checkboxes into the schematic creation dialog
 *       ({@code @schematic.add}) and schematic import dialog ({@code @editor.import} inside
 *       {@code SchematicsDialog}, plus file-import info view when needed), hidden whenever the
 *       schematic has no LS annotations.</li>
 * </ul>
 */
public final class SchematicAnnotations{
    public static final String TAG_KEY = "ls_ann";
    /** Hard raw UTF-8 byte cap for schematic tag payload (enforced identically on encode & decode). */
    public static final int MAX_TAG_BYTES = 4096;

    private static final String PATCH_MARKER_CREATE = "ls-schem-ann-create-cb";
    private static final String PATCH_MARKER_IMPORT = "ls-schem-ann-import-cb";
    private static final String PATCH_MARKER_INFO = "ls-schem-ann-info-cb";
    private static final float CLIPBOARD_POLL_INTERVAL_TICKS = 30f; // ~0.5s

    private static boolean initialized;

    // Schematic creation & overwrite tracking
    private static boolean packOnCreate = true;
    private static boolean hasSelectionRect;
    private static int selMinX, selMinY, selMaxX, selMaxY;
    private static Schematic pendingCreateSchematic;
    private static String pendingCreatePayload;

    // Schematic import tracking (reference-set diff avoids Schematics.all().sort() index bugs)
    private static boolean importAnnotationsEnabled = true;
    private static boolean importSessionActive = false;
    private static final ObjectSet<Schematic> preImportSchematics = new ObjectSet<>();
    private static Schematic lastFileImportedSchem;
    private static String lastFileImportedRawTag;
    private static String lastCheckedClip;
    private static boolean lastClipHasAnn;
    private static float lastClipPollTime = -1000f;

    // Active schematic placement tracking (preview + rotation/flip + multi-place restore)
    private static BuildPlan trackedFirstPlan;
    private static int trackedPlanCount;
    private static Schematic activePlacementSchem;
    private static WorldAnnotationModel activeLocalModel;
    private static WorldAnnotationModel cachedTransformedModel;
    private static boolean transformedDirty = true;
    private static int placementRotation; // 0..3 CCW 90-degree steps
    private static boolean placementFlipX;
    private static boolean placementFlipY;
    private static boolean hadValidPlacementGhost;
    private static int lastGhostOriginX, lastGhostOriginY;
    private static int prevUnitPlanCount;

    // Reusable temporary mark for preview rendering (zero per-frame allocations)
    private static final WorldAnnotationModel.TextBoxMark previewTextScratch =
        new WorldAnnotationModel.TextBoxMark(0, "", 0f, 0f, 1f, arc.graphics.Color.white, WorldAnnotationModel.OutlineStyle.white);

    // Optional reflection handles for MobileInput schematic selection bounds
    private static Field mobileLineStartXField;
    private static Field mobileLineStartYField;
    private static Field mobileLastLineXField;
    private static Field mobileLastLineYField;

    private SchematicAnnotations(){}

    public static synchronized void init(){
        if(initialized || Vars.headless) return;
        initialized = true;

        try{
            mobileLineStartXField = MobileInput.class.getDeclaredField("lineStartX");
            mobileLineStartXField.setAccessible(true);
            mobileLineStartYField = MobileInput.class.getDeclaredField("lineStartY");
            mobileLineStartYField.setAccessible(true);
            mobileLastLineXField = MobileInput.class.getDeclaredField("lastLineX");
            mobileLastLineXField.setAccessible(true);
            mobileLastLineYField = MobileInput.class.getDeclaredField("lastLineY");
            mobileLastLineYField.setAccessible(true);
        }catch(Throwable ignored){
            // Desktop-only or field renamed: MobileInput tracking degrades gracefully
        }

        Events.on(EventType.SchematicCreateEvent.class, SchematicAnnotations::onSchematicCreated);
        Events.run(EventType.Trigger.update, SchematicAnnotations::update);
        Events.run(EventType.Trigger.drawOver, SchematicAnnotations::drawPlacementPreview);
        Events.on(EventType.ResetEvent.class, e -> clearPlacementTracking());
    }

    // ===== Pure Codec & Transform API (headlessly testable) =====

    /**
     * Returns {@code true} only if {@code schem} carries a non-empty, structurally valid
     * LogicSugar annotation tag with at least one region or text box record.
     */
    public static boolean hasAnnotations(Schematic schem){
        if(schem == null || schem.tags == null) return false;
        String val = schem.tags.get(TAG_KEY);
        if(val == null || val.isEmpty() || !val.startsWith("LS_ANN_V1\n")) return false;
        return val.contains("\nT|") || val.contains("\nR|");
    }

    public static void stripAnnotations(Schematic schem){
        if(schem == null || schem.tags == null) return;
        schem.tags.remove(TAG_KEY);
    }

    /** Convenience overload using center-point bounds check (headless tests). */
    public static String encodeForSchematic(
        WorldAnnotationModel source,
        int originTileX,
        int originTileY,
        int width,
        int height,
        int maxUtf8Bytes
    ){
        return encodeForSchematic(source, originTileX, originTileY, width, height, maxUtf8Bytes, null);
    }

    /**
     * Extracts annotations from {@code source} that fall strictly inside the schematic's
     * {@code [originTileX, originTileX + width - 1] x [originTileY, originTileY + height - 1]}
     * footprint, converts them to schematic-local coordinates, and encodes them under
     * {@code maxUtf8Bytes}.
     *
     * <p>When {@code textBounds} is provided, text boxes are checked by their full rendered
     * bounding box {@code [lx - halfW, lx + halfW] x [ly - halfH, ly + halfH]} so no text extends
     * outside the schematic. Otherwise the text center is checked against {@code [0, width*8] x [0, height*8]}.</p>
     */
    public static String encodeForSchematic(
        WorldAnnotationModel source,
        int originTileX,
        int originTileY,
        int width,
        int height,
        int maxUtf8Bytes,
        WorldAnnotationModel.TextBoundsProvider textBounds
    ){
        if(source == null || source.isEmpty() || width <= 0 || height <= 0) return null;
        int cap = maxUtf8Bytes > 0 ? Math.min(maxUtf8Bytes, MAX_TAG_BYTES) : MAX_TAG_BYTES;

        float originLeft = originTileX * tilesize - tilesize * 0.5f;
        float originBottom = originTileY * tilesize - tilesize * 0.5f;
        float maxW = width * tilesize;
        float maxH = height * tilesize;

        WorldAnnotationModel local = new WorldAnnotationModel();
        float[] halfOut = new float[2];

        for(int i = 0; i < source.textBoxes.size; i++){
            WorldAnnotationModel.TextBoxMark t = source.textBoxes.get(i);
            if(t.text == null || t.text.trim().isEmpty()) continue;
            float lx = t.x - originLeft;
            float ly = t.y - originBottom;
            float halfW = 0f, halfH = 0f;
            if(textBounds != null){
                halfOut[0] = 0f;
                halfOut[1] = 0f;
                textBounds.measure(t, halfOut);
                halfW = Math.max(0f, halfOut[0]);
                halfH = Math.max(0f, halfOut[1]);
            }
            if(isBoxInsideSchematicWorld(lx, ly, halfW, halfH, maxW, maxH)){
                local.addTextBoxWithoutUndo(t.text, lx, ly, t.fontScale, t.color, t.outline);
            }
        }

        for(int i = 0; i < source.regions.size; i++){
            WorldAnnotationModel.RegionMark r = source.regions.get(i);
            if(r.isEmpty()) continue;
            WorldAnnotationModel.RegionMark localRegion = null;
            IntSet.IntSetIterator it = r.tiles.iterator();
            while(it.hasNext){
                int p = it.next();
                int lx = Point2.x(p) - originTileX;
                int ly = Point2.y(p) - originTileY;
                if(lx >= 0 && lx < width && ly >= 0 && ly < height){
                    if(localRegion == null){
                        localRegion = local.createRegion(r.color);
                    }
                    localRegion.addTile(lx, ly);
                }
            }
        }

        if(local.isEmpty()) return null;

        String encoded = local.serialize(cap);
        if(encoded.isEmpty()) return null;
        WorldAnnotationModel check = decodeForSchematic(encoded, width, height, textBounds);
        return check.isEmpty() ? null : encoded;
    }

    /** Convenience overload without font metrics (headless tests). */
    public static WorldAnnotationModel decodeForSchematic(String raw, int width, int height){
        return decodeForSchematic(raw, width, height, null);
    }

    /**
     * Decodes a schematic tag payload and enforces the same strict {@value #MAX_TAG_BYTES} UTF-8
     * byte cap and schematic bounding box as encoding, preventing tampered tags from placing text
     * outside the schematic.
     */
    public static WorldAnnotationModel decodeForSchematic(
        String raw,
        int width,
        int height,
        WorldAnnotationModel.TextBoundsProvider textBounds
    ){
        WorldAnnotationModel out = new WorldAnnotationModel();
        if(raw == null || raw.isEmpty() || width <= 0 || height <= 0) return out;
        if(raw.getBytes(StandardCharsets.UTF_8).length > MAX_TAG_BYTES){
            return out;
        }

        WorldAnnotationModel parsed = new WorldAnnotationModel();
        parsed.deserialize(raw);

        float maxW = width * tilesize;
        float maxH = height * tilesize;
        float[] halfOut = new float[2];

        for(int i = 0; i < parsed.textBoxes.size; i++){
            WorldAnnotationModel.TextBoxMark t = parsed.textBoxes.get(i);
            if(t.text == null || t.text.trim().isEmpty()) continue;
            float halfW = 0f, halfH = 0f;
            if(textBounds != null){
                halfOut[0] = 0f;
                halfOut[1] = 0f;
                textBounds.measure(t, halfOut);
                halfW = Math.max(0f, halfOut[0]);
                halfH = Math.max(0f, halfOut[1]);
            }
            if(isBoxInsideSchematicWorld(t.x, t.y, halfW, halfH, maxW, maxH)){
                out.addTextBoxWithoutUndo(t.text, t.x, t.y, t.fontScale, t.color, t.outline);
            }
        }

        for(int i = 0; i < parsed.regions.size; i++){
            WorldAnnotationModel.RegionMark r = parsed.regions.get(i);
            WorldAnnotationModel.RegionMark filtered = null;
            IntSet.IntSetIterator it = r.tiles.iterator();
            while(it.hasNext){
                int p = it.next();
                int lx = Point2.x(p);
                int ly = Point2.y(p);
                if(lx >= 0 && lx < width && ly >= 0 && ly < height){
                    if(filtered == null){
                        filtered = out.createRegion(r.color);
                    }
                    filtered.addTile(lx, ly);
                }
            }
        }

        return out;
    }

    public static boolean isBoxInsideSchematicWorld(
        float localX,
        float localY,
        float halfW,
        float halfH,
        float schemWorldW,
        float schemWorldH
    ){
        if(!Float.isFinite(localX) || !Float.isFinite(localY)) return false;
        return (localX - halfW) >= 0f && (localX + halfW) <= schemWorldW
            && (localY - halfH) >= 0f && (localY + halfH) <= schemWorldH;
    }

    /**
     * Transforms schematic-local annotations by flip X, flip Y, and {@code rotationSteps}
     * (0..3 counter-clockwise 90-degree turns) into the rotated schematic's local frame.
     */
    public static WorldAnnotationModel transformLocal(
        WorldAnnotationModel local,
        int width,
        int height,
        int rotationSteps,
        boolean flipX,
        boolean flipY
    ){
        WorldAnnotationModel out = new WorldAnnotationModel();
        if(local == null || local.isEmpty() || width <= 0 || height <= 0) return out;

        int rot = ((rotationSteps % 4) + 4) % 4;
        float wWorld = width * tilesize;
        float hWorld = height * tilesize;

        for(int i = 0; i < local.regions.size; i++){
            WorldAnnotationModel.RegionMark src = local.regions.get(i);
            if(src.isEmpty()) continue;
            WorldAnnotationModel.RegionMark dst = out.createRegion(src.color);
            IntSet.IntSetIterator it = src.tiles.iterator();
            while(it.hasNext){
                int p = it.next();
                int tx = Point2.x(p);
                int ty = Point2.y(p);
                if(flipX) tx = (width - 1) - tx;
                if(flipY) ty = (height - 1) - ty;
                int rx, ry;
                switch(rot){
                    case 1 -> { rx = (height - 1) - ty; ry = tx; }
                    case 2 -> { rx = (width - 1) - tx; ry = (height - 1) - ty; }
                    case 3 -> { rx = ty; ry = (width - 1) - tx; }
                    default -> { rx = tx; ry = ty; }
                }
                dst.addTile(rx, ry);
            }
        }

        for(int i = 0; i < local.textBoxes.size; i++){
            WorldAnnotationModel.TextBoxMark t = local.textBoxes.get(i);
            float px = flipX ? (wWorld - t.x) : t.x;
            float py = flipY ? (hWorld - t.y) : t.y;
            float rx, ry;
            switch(rot){
                case 1 -> { rx = hWorld - py; ry = px; }
                case 2 -> { rx = wWorld - px; ry = hWorld - py; }
                case 3 -> { rx = py; ry = wWorld - px; }
                default -> { rx = px; ry = py; }
            }
            out.addTextBoxWithoutUndo(t.text, rx, ry, t.fontScale, t.color, t.outline);
        }

        return out;
    }

    /**
     * Materializes transformed schematic-local annotations into {@code targetWorld} at world tile
     * origin {@code (originTileX, originTileY)}, pushing a single undo snapshot.
     */
    public static boolean instantiateIntoWorld(
        WorldAnnotationModel transformedLocal,
        WorldAnnotationModel targetWorld,
        int originTileX,
        int originTileY
    ){
        if(transformedLocal == null || transformedLocal.isEmpty() || targetWorld == null) return false;
        targetWorld.pushUndo();

        float originLeft = originTileX * tilesize - tilesize * 0.5f;
        float originBottom = originTileY * tilesize - tilesize * 0.5f;

        for(int i = 0; i < transformedLocal.regions.size; i++){
            WorldAnnotationModel.RegionMark src = transformedLocal.regions.get(i);
            if(src.isEmpty()) continue;
            WorldAnnotationModel.RegionMark dst = targetWorld.createRegion(src.color);
            IntSet.IntSetIterator it = src.tiles.iterator();
            while(it.hasNext){
                int p = it.next();
                dst.addTile(originTileX + Point2.x(p), originTileY + Point2.y(p));
            }
        }

        for(int i = 0; i < transformedLocal.textBoxes.size; i++){
            WorldAnnotationModel.TextBoxMark t = transformedLocal.textBoxes.get(i);
            targetWorld.addTextBoxWithoutUndo(
                t.text,
                originLeft + t.x,
                originBottom + t.y,
                t.fontScale,
                t.color,
                t.outline
            );
        }

        return true;
    }

    // ===== Runtime Lifecycle & UI Injection =====

    private static void update(){
        trackSchematicSelectionRect();
        inspectOpenDialogs();
        trackSchematicImportCompletion();
        trackSchematicPlacement();
    }

    private static void trackSchematicSelectionRect(){
        if(Vars.control == null || Vars.control.input == null) return;
        if(Vars.control.input instanceof DesktopInput di){
            if(Core.input != null && Core.input.keyDown(Binding.schematicSelect) && di.schemX != -1 && di.schemY != -1){
                int curX = Mathf.round(Core.input.mouseWorldX() / tilesize);
                int curY = Mathf.round(Core.input.mouseWorldY() / tilesize);
                selMinX = Math.min(di.schemX, curX);
                selMaxX = Math.max(di.schemX, curX);
                selMinY = Math.min(di.schemY, curY);
                selMaxY = Math.max(di.schemY, curY);
                hasSelectionRect = true;
            }
        }else if(Vars.control.input instanceof MobileInput mi && mi.mode == PlaceMode.schematicSelect){
            if(mobileLineStartXField != null && mobileLineStartYField != null
                && mobileLastLineXField != null && mobileLastLineYField != null){
                try{
                    int x1 = mobileLineStartXField.getInt(mi);
                    int y1 = mobileLineStartYField.getInt(mi);
                    int x2 = mobileLastLineXField.getInt(mi);
                    int y2 = mobileLastLineYField.getInt(mi);
                    if(x1 != -1 && y1 != -1){
                        selMinX = Math.min(x1, x2);
                        selMaxX = Math.max(x1, x2);
                        selMinY = Math.min(y1, y2);
                        selMaxY = Math.max(y1, y2);
                        hasSelectionRect = true;
                    }
                }catch(Throwable ignored){
                }
            }
        }
    }

    private static void inspectOpenDialogs(){
        if(Core.scene == null || !Core.scene.hasDialog()) return;
        String addTitle = Core.bundle.get("schematic.add", "Save Schematic");
        // Mindustry v160.1 SchematicsDialog.showImport() uses "@editor.import" as its dialog title
        String importTitle = Core.bundle.get("editor.import", "Import...");
        boolean schemDialogOpen = Vars.ui != null && Vars.ui.schematics != null && Vars.ui.schematics.isShown();

        Group root = Core.scene.root;
        for(int i = 0; i < root.getChildren().size; i++){
            Element child = root.getChildren().get(i);
            if(!(child instanceof Dialog dialog) || !dialog.isShown()) continue;

            String title = dialogTitle(dialog);
            if(title == null) continue;

            if(title.equals(addTitle)){
                patchCreateDialog(dialog);
            }else if(schemDialogOpen && title.equals(importTitle)){
                patchImportDialog(dialog);
            }else if(lastFileImportedSchem != null && title.equals(lastFileImportedSchem.name())){
                patchFileImportedInfoDialog(dialog, lastFileImportedSchem, lastFileImportedRawTag);
            }
        }
    }

    private static String dialogTitle(Dialog dialog){
        if(dialog == null || dialog.title == null) return null;
        CharSequence seq = dialog.title.getText();
        return seq == null ? null : seq.toString();
    }

    /** Injects the default-checked pack toggle into Mindustry's schematic creation dialog (`@schematic.add`). */
    private static void patchCreateDialog(Dialog dialog){
        if(dialog.find(PATCH_MARKER_CREATE) != null) return;

        packOnCreate = true;
        preparePendingCreatePayload();

        String label = Core.bundle.get(
            "logicsugar.regionMark.schem.packCheckbox",
            "Pack LogicSugar region borders & text into schematic"
        );
        CheckBox box = new CheckBox(label);
        box.name = PATCH_MARKER_CREATE;
        box.setChecked(true);
        box.changed(() -> {
            packOnCreate = box.isChecked();
            applyPendingTagToLastSchematic();
        });

        dialog.cont.row();
        dialog.cont.add(box).left().padTop(6f).row();
        dialog.pack();
    }

    /**
     * Pre-computes the encoded annotation payload for {@code lastSchematic} as soon as the save
     * dialog opens, and applies it directly to {@code lastSchematic.tags} so BOTH brand-new saves
     * ({@code SchematicCreateEvent}) AND same-name overwrites ({@code Schematics.overwrite}) carry
     * the exact checkbox state.
     */
    private static void preparePendingCreatePayload(){
        pendingCreateSchematic = null;
        pendingCreatePayload = null;
        if(Vars.control == null || Vars.control.input == null) return;
        Schematic schem = Vars.control.input.lastSchematic;
        if(schem == null) return;

        pendingCreateSchematic = schem;
        WorldAnnotationModel worldModel = WorldAnnotationOverlay.model();
        if(worldModel != null && !worldModel.isEmpty()){
            int[] origin = computeTrimmedSelectionOrigin();
            if(origin != null){
                pendingCreatePayload = encodeForSchematic(
                    worldModel,
                    origin[0],
                    origin[1],
                    schem.width,
                    schem.height,
                    MAX_TAG_BYTES,
                    WorldAnnotationOverlay::measureTextHalfBounds
                );
            }
        }
        applyPendingTagToLastSchematic();
    }

    private static void applyPendingTagToLastSchematic(){
        if(pendingCreateSchematic == null || pendingCreateSchematic.tags == null) return;
        if(packOnCreate && pendingCreatePayload != null && !pendingCreatePayload.isEmpty()){
            pendingCreateSchematic.tags.put(TAG_KEY, pendingCreatePayload);
        }else{
            pendingCreateSchematic.tags.remove(TAG_KEY);
        }
    }

    /**
     * Injects the default-checked import toggle into Mindustry's schematic import dialog
     * ({@code @editor.import} opened from {@code SchematicsDialog}), hidden whenever the clipboard
     * schematic has no LogicSugar annotations.
     */
    private static void patchImportDialog(Dialog dialog){
        if(dialog.find(PATCH_MARKER_IMPORT) != null) return;

        importAnnotationsEnabled = true;
        importSessionActive = true;
        snapshotExistingSchematics();

        String label = Core.bundle.get(
            "logicsugar.regionMark.schem.importCheckbox",
            "Import LogicSugar region borders & text from schematic"
        );
        CheckBox box = new CheckBox(label);
        box.name = PATCH_MARKER_IMPORT;
        box.setChecked(true);
        box.changed(() -> importAnnotationsEnabled = box.isChecked());

        boolean[] hasAnnState = {clipboardHasSchematicAnnotations(true)};
        Collapser collapser = new Collapser(t -> t.add(box).left().padTop(6f), !hasAnnState[0]);
        collapser.setCollapsed(!hasAnnState[0], false);

        dialog.cont.row();
        dialog.cont.add(collapser).left().row();

        box.update(() -> {
            if(Time.time - lastClipPollTime < CLIPBOARD_POLL_INTERVAL_TICKS) return;
            boolean hasAnn = clipboardHasSchematicAnnotations(false);
            if(hasAnn != hasAnnState[0]){
                hasAnnState[0] = hasAnn;
                collapser.setCollapsed(!hasAnn, false);
                dialog.pack();
            }
        });

        dialog.pack();
    }

    /**
     * For `.msch` file imports (where the file isn't known until chosen in the OS file chooser),
     * Mindustry immediately opens {@code SchematicInfoDialog} via {@code importAndShow(Fi)}.
     * If that newly imported file carries LS annotations, surface the same default-checked toggle
     * so the user can strip or restore them immediately.
     */
    private static void patchFileImportedInfoDialog(Dialog dialog, Schematic schem, String rawTag){
        if(dialog.find(PATCH_MARKER_INFO) != null) return;
        if(rawTag == null || rawTag.isEmpty()) return;

        String label = Core.bundle.get(
            "logicsugar.regionMark.schem.importCheckbox",
            "Import LogicSugar region borders & text from schematic"
        );
        CheckBox box = new CheckBox(label);
        box.name = PATCH_MARKER_INFO;
        box.setChecked(hasAnnotations(schem));
        box.changed(() -> {
            if(box.isChecked()){
                schem.tags.put(TAG_KEY, rawTag);
            }else{
                stripAnnotations(schem);
            }
            saveSchematicQuietly(schem);
        });

        dialog.cont.row();
        dialog.cont.add(box).left().padTop(6f).row();
        dialog.hidden(() -> {
            if(lastFileImportedSchem == schem){
                lastFileImportedSchem = null;
                lastFileImportedRawTag = null;
            }
        });
        dialog.pack();
    }

    private static void snapshotExistingSchematics(){
        preImportSchematics.clear();
        if(Vars.schematics == null) return;
        Seq<Schematic> all = Vars.schematics.all();
        for(int i = 0; i < all.size; i++){
            preImportSchematics.add(all.get(i));
        }
    }

    private static boolean clipboardHasSchematicAnnotations(boolean force){
        if(Core.app == null) return false;
        if(!force && Time.time - lastClipPollTime < CLIPBOARD_POLL_INTERVAL_TICKS){
            return lastClipHasAnn;
        }
        lastClipPollTime = Time.time;

        String clip;
        try{
            clip = Core.app.getClipboardText();
        }catch(Throwable ignored){
            return false;
        }
        if(clip == null || clip.isEmpty()){
            lastCheckedClip = "";
            lastClipHasAnn = false;
            return false;
        }
        if(clip.equals(lastCheckedClip)){
            return lastClipHasAnn;
        }
        lastCheckedClip = clip;
        lastClipHasAnn = false;

        String trimmed = clip.trim();
        // Fast vanilla prefix check ("msch" in Base64) before attempting decode
        if(!trimmed.startsWith("bXNjaA")){
            return false;
        }
        try{
            Schematic s = Schematics.readBase64(trimmed);
            lastClipHasAnn = hasAnnotations(s);
        }catch(Throwable ignored){
            lastClipHasAnn = false;
        }
        return lastClipHasAnn;
    }

    /**
     * Detects genuinely newly imported schematics via reference-set diff (immune to
     * {@code Schematics.add()}'s internal {@code all.sort()}).
     */
    private static void trackSchematicImportCompletion(){
        if(!importSessionActive || Vars.schematics == null) return;

        // End import session cleanly once SchematicsDialog is closed (prevents leaking into future creations)
        boolean schemDialogOpen = Vars.ui != null && Vars.ui.schematics != null && Vars.ui.schematics.isShown();
        Seq<Schematic> all = Vars.schematics.all();

        for(int i = 0; i < all.size; i++){
            Schematic s = all.get(i);
            if(preImportSchematics.contains(s)) continue;

            preImportSchematics.add(s);
            if(hasAnnotations(s)){
                String rawTag = s.tags.get(TAG_KEY);
                if(!importAnnotationsEnabled){
                    stripAnnotations(s);
                    saveSchematicQuietly(s);
                }else{
                    // Remember in case this came from .msch file import (importAndShow opens info dialog)
                    lastFileImportedSchem = s;
                    lastFileImportedRawTag = rawTag;
                }
            }
            importAnnotationsEnabled = true;
        }

        if(!schemDialogOpen && (Core.scene == null || !Core.scene.hasDialog())){
            importSessionActive = false;
            importAnnotationsEnabled = true;
            preImportSchematics.clear();
        }
    }

    private static void onSchematicCreated(EventType.SchematicCreateEvent event){
        if(event == null || event.schematic == null) return;
        Schematic schem = event.schematic;
        if(!packOnCreate){
            if(hasAnnotations(schem)){
                stripAnnotations(schem);
                saveSchematicQuietly(schem);
            }
            return;
        }

        if(pendingCreateSchematic == schem && pendingCreatePayload != null && !pendingCreatePayload.isEmpty()){
            schem.tags.put(TAG_KEY, pendingCreatePayload);
            saveSchematicQuietly(schem);
            return;
        }

        WorldAnnotationModel worldModel = WorldAnnotationOverlay.model();
        if(worldModel == null || worldModel.isEmpty()) return;

        int[] origin = computeTrimmedSelectionOrigin();
        if(origin == null) return;

        String payload = encodeForSchematic(
            worldModel,
            origin[0],
            origin[1],
            schem.width,
            schem.height,
            MAX_TAG_BYTES,
            WorldAnnotationOverlay::measureTextHalfBounds
        );
        if(payload != null && !payload.isEmpty()){
            schem.tags.put(TAG_KEY, payload);
            saveSchematicQuietly(schem);
        }
    }

    private static void saveSchematicQuietly(Schematic schem){
        try{
            if(Vars.schematics != null){
                Vars.schematics.saveChanges(schem);
            }else{
                schem.save();
            }
        }catch(Throwable t){
            Log.warn("LogicSugar: failed to save schematic annotations", t);
        }
    }

    /**
     * Mirrors {@code Schematics.create(x, y, x2, y2)} trimming logic (including
     * {@code ConstructBlock.ConstructBuild}) to find the exact trimmed bottom-left world tile
     * {@code [ox, oy]} of the selected schematic without ambiguity.
     */
    private static int[] computeTrimmedSelectionOrigin(){
        if(!hasSelectionRect || Vars.world == null) return null;

        int x1 = Mathf.clamp(selMinX, 0, Vars.world.width() - 1);
        int x2 = Mathf.clamp(selMaxX, 0, Vars.world.width() - 1);
        int y1 = Mathf.clamp(selMinY, 0, Vars.world.height() - 1);
        int y2 = Mathf.clamp(selMaxY, 0, Vars.world.height() - 1);

        int minX = Integer.MAX_VALUE;
        int minY = Integer.MAX_VALUE;

        for(int x = x1; x <= x2; x++){
            for(int y = y1; y <= y2; y++){
                Tile t = Vars.world.tile(x, y);
                if(t == null || t.build == null) continue;
                Building b = t.build;
                Block block = b instanceof ConstructBlock.ConstructBuild cb ? cb.current : b.block;
                if(block == null || !block.isVisible()) continue;
                int offset = (block.size - 1) / 2;
                int left = b.tileX() - offset;
                int bottom = b.tileY() - offset;
                if(left < minX) minX = left;
                if(bottom < minY) minY = bottom;
            }
        }
        if(minX == Integer.MAX_VALUE) return null;
        return new int[]{minX, minY};
    }

    // ===== Schematic Placement Preview & World Restore =====

    private static void trackSchematicPlacement(){
        if(Vars.state == null || !Vars.state.isGame() || Vars.control == null || Vars.control.input == null){
            clearPlacementTracking();
            return;
        }

        InputHandler input = Vars.control.input;
        boolean using = input.isUsingSchematic() && !input.selectPlans.isEmpty();

        if(using){
            BuildPlan firstPlan = input.selectPlans.first();
            int planCount = input.selectPlans.size;
            if(firstPlan != trackedFirstPlan || planCount != trackedPlanCount){
                trackedFirstPlan = firstPlan;
                trackedPlanCount = planCount;
                Schematic resolved = resolveActiveSchematic(input);
                if(resolved != activePlacementSchem){
                    activePlacementSchem = resolved;
                    placementRotation = 0;
                    placementFlipX = false;
                    placementFlipY = false;
                    hadValidPlacementGhost = false;
                    cachedTransformedModel = null;
                    transformedDirty = true;
                    activeLocalModel = hasAnnotations(resolved)
                        ? decodeForSchematic(
                            resolved.tags.get(TAG_KEY),
                            resolved.width,
                            resolved.height,
                            WorldAnnotationOverlay::measureTextHalfBounds
                        )
                        : null;
                }
            }

            if(activeLocalModel != null && !activeLocalModel.isEmpty()){
                boolean uiFocused = isUiBlockingPlacementKeys();
                if(!uiFocused && Core.input != null){
                    // Binding.rotate is a scroll/axis bind: positive = CCW 90°, negative = CW 90°
                    float rotAxis = Core.input.axisTap(Binding.rotate);
                    if(rotAxis != 0f){
                        int dir = Mathf.sign(rotAxis);
                        placementRotation = Mathf.mod(placementRotation + dir, 4);
                        transformedDirty = true;
                    }
                    if(Core.input.keyTap(Binding.schematicFlipX)){
                        if((placementRotation & 1) == 0){
                            placementFlipX = !placementFlipX;
                        }else{
                            placementFlipY = !placementFlipY;
                        }
                        transformedDirty = true;
                    }
                    if(Core.input.keyTap(Binding.schematicFlipY)){
                        if((placementRotation & 1) == 0){
                            placementFlipY = !placementFlipY;
                        }else{
                            placementFlipX = !placementFlipX;
                        }
                        transformedDirty = true;
                    }
                }

                int[] ghostOrigin = currentGhostOrigin(input);
                if(ghostOrigin != null){
                    lastGhostOriginX = ghostOrigin[0];
                    lastGhostOriginY = ghostOrigin[1];
                    hadValidPlacementGhost = true;
                }

                // Desktop placement: DesktopInput keeps selectPlans alive after stamping so users can stamp
                // multiple times; detect each actual left-click stamp directly while using == true.
                if(input instanceof DesktopInput && hadValidPlacementGhost && !uiFocused
                    && Core.input != null && Core.scene != null && !Core.scene.hasMouse()
                    && Core.input.keyTap(Binding.select)){
                    stampCurrentPlacement();
                }

                prevUnitPlanCount = currentUnitPlanCount();
            }
        }else{
            // Mobile placement: confirming the mobile checkmark flushes selectPlans into unit.plans and clears selectPlans.
            if(!(input instanceof DesktopInput)
                && activePlacementSchem != null && activeLocalModel != null && !activeLocalModel.isEmpty()
                && hadValidPlacementGhost
                && currentUnitPlanCount() > prevUnitPlanCount){
                stampCurrentPlacement();
            }
            clearPlacementTracking();
        }
    }

    private static void stampCurrentPlacement(){
        WorldAnnotationModel transformed = getOrComputeTransformed();
        if(transformed != null && !transformed.isEmpty()){
            WorldAnnotationOverlay.addSchematicAnnotations(transformed, lastGhostOriginX, lastGhostOriginY);
        }
    }

    private static WorldAnnotationModel getOrComputeTransformed(){
        if(activePlacementSchem == null || activeLocalModel == null || activeLocalModel.isEmpty()){
            return null;
        }
        if(transformedDirty || cachedTransformedModel == null){
            cachedTransformedModel = transformLocal(
                activeLocalModel,
                activePlacementSchem.width,
                activePlacementSchem.height,
                placementRotation,
                placementFlipX,
                placementFlipY
            );
            transformedDirty = false;
        }
        return cachedTransformedModel;
    }

    private static boolean isUiBlockingPlacementKeys(){
        if(Core.scene == null) return true;
        if(Core.scene.hasDialog() || Core.scene.hasField() || Core.scene.hasKeyboard()) return true;
        return Vars.ui != null && Vars.ui.chatfrag != null && Vars.ui.chatfrag.shown();
    }

    /**
     * Resolves the {@link Schematic} behind {@code input.selectPlans}.
     * On desktop, choosing a schematic from {@code SchematicsDialog} leaves {@code input.lastSchematic}
     * null, so we also match {@code selectPlans} against annotated schematics in {@code Vars.schematics.all()}.
     */
    private static Schematic resolveActiveSchematic(InputHandler input){
        if(input.lastSchematic != null && hasAnnotations(input.lastSchematic)){
            return input.lastSchematic;
        }
        if(Vars.schematics == null || input.selectPlans.isEmpty()) return input.lastSchematic;

        Seq<BuildPlan> plans = input.selectPlans;
        int minPlanLeft = Integer.MAX_VALUE, minPlanBottom = Integer.MAX_VALUE;
        for(int i = 0; i < plans.size; i++){
            BuildPlan p = plans.get(i);
            if(p == null || p.block == null) continue;
            int off = (p.block.size - 1) / 2;
            if(p.x - off < minPlanLeft) minPlanLeft = p.x - off;
            if(p.y - off < minPlanBottom) minPlanBottom = p.y - off;
        }
        if(minPlanLeft == Integer.MAX_VALUE) return input.lastSchematic;

        Seq<Schematic> all = Vars.schematics.all();
        for(int i = 0; i < all.size; i++){
            Schematic cand = all.get(i);
            if(!hasAnnotations(cand) || cand.tiles == null || cand.tiles.size < plans.size) continue;
            if(matchesSchematicPlans(cand, plans, minPlanLeft, minPlanBottom)){
                return cand;
            }
        }
        return input.lastSchematic;
    }

    private static boolean matchesSchematicPlans(Schematic cand, Seq<BuildPlan> plans, int minPlanLeft, int minPlanBottom){
        // Verify every plan's block and relative position matches a Stile in cand
        int checkCount = Math.min(plans.size, 8);
        int step = Math.max(1, plans.size / checkCount);
        for(int i = 0; i < plans.size; i += step){
            BuildPlan p = plans.get(i);
            if(p == null || p.block == null) continue;
            int relX = p.x - minPlanLeft;
            int relY = p.y - minPlanBottom;
            boolean found = false;
            for(int j = 0; j < cand.tiles.size; j++){
                Schematic.Stile st = cand.tiles.get(j);
                if(st.block == p.block && st.x == relX && st.y == relY){
                    found = true;
                    break;
                }
            }
            if(!found) return false;
        }
        return true;
    }

    private static int currentUnitPlanCount(){
        if(Vars.player == null || Vars.player.unit() == null || Vars.player.unit().plans == null) return 0;
        return Vars.player.unit().plans.size;
    }

    /**
     * Computes the schematic ghost's absolute world bottom-left tile coordinate directly from
     * {@code input.selectPlans} (whose {@code BuildPlan.x/y} are already absolute world tile coords).
     */
    private static int[] currentGhostOrigin(InputHandler input){
        if(input == null || input.selectPlans.isEmpty()) return null;

        int minLeft = Integer.MAX_VALUE;
        int minBottom = Integer.MAX_VALUE;
        for(int i = 0; i < input.selectPlans.size; i++){
            BuildPlan plan = input.selectPlans.get(i);
            if(plan == null || plan.block == null) continue;
            int offset = (plan.block.size - 1) / 2;
            int left = plan.x - offset;
            int bottom = plan.y - offset;
            if(left < minLeft) minLeft = left;
            if(bottom < minBottom) minBottom = bottom;
        }
        if(minLeft == Integer.MAX_VALUE) return null;
        return new int[]{minLeft, minBottom};
    }

    private static void drawPlacementPreview(){
        if(activePlacementSchem == null || activeLocalModel == null || activeLocalModel.isEmpty()) return;
        if(!hadValidPlacementGhost || Vars.state == null || !Vars.state.isGame()) return;

        WorldAnnotationModel transformed = getOrComputeTransformed();
        if(transformed == null || transformed.isEmpty()) return;

        float prevZ = Draw.z();
        float thickness = WorldAnnotationOverlay.currentBorderThickness();
        float originLeft = lastGhostOriginX * tilesize - tilesize * 0.5f;
        float originBottom = lastGhostOriginY * tilesize - tilesize * 0.5f;

        Draw.z(Layer.overlayUI + 0.03f);
        for(int i = 0; i < transformed.regions.size; i++){
            WorldAnnotationModel.RegionMark r = transformed.regions.get(i);
            Draw.color(r.color, 0.78f);
            Seq<WorldAnnotationModel.EdgeRect> edges = r.perimeterEdges(thickness);
            for(int j = 0; j < edges.size; j++){
                WorldAnnotationModel.EdgeRect e = edges.get(j);
                Fill.rect(lastGhostOriginX * tilesize + e.cx, lastGhostOriginY * tilesize + e.cy, e.w, e.h);
            }
        }
        Draw.reset();

        if(!transformed.textBoxes.isEmpty()){
            Draw.z(Layer.overlayUI + 0.06f);
            Drawf.text();
            for(int i = 0; i < transformed.textBoxes.size; i++){
                WorldAnnotationModel.TextBoxMark t = transformed.textBoxes.get(i);
                previewTextScratch.text = t.text;
                previewTextScratch.x = originLeft + t.x;
                previewTextScratch.y = originBottom + t.y;
                previewTextScratch.fontScale = t.fontScale;
                previewTextScratch.setColor(t.color);
                previewTextScratch.outline = t.outline;
                WorldAnnotationOverlay.drawTextBoxMark(previewTextScratch, false);
            }
            Draw.reset();
        }

        Draw.z(prevZ);
    }

    private static void clearPlacementTracking(){
        trackedFirstPlan = null;
        trackedPlanCount = 0;
        activePlacementSchem = null;
        activeLocalModel = null;
        cachedTransformedModel = null;
        transformedDirty = true;
        placementRotation = 0;
        placementFlipX = false;
        placementFlipY = false;
        hadValidPlacementGhost = false;
        prevUnitPlanCount = 0;
    }
}

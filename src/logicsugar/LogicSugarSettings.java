package logicsugar;

import arc.Core;
import arc.scene.ui.Button;
import arc.scene.ui.layout.Scl;
import arc.util.Log;
import mindustry.Vars;
import mindustry.gen.Icon;
import mindustry.logic.SugarCompiler;
import mindustry.ui.Styles;
import mindustry.ui.dialogs.SettingsMenuDialog;

import java.util.HashMap;
import java.util.Map;

/**
 * Logic Sugar settings: function expansion mode (normal/inline), the function library
 * editor entry, processor-status / unit-flag overlays, the standalone telemetry opt-out, and
 * (when not bundled elsewhere) jump line coloring.
 *
 * <p>Everything is added through the {@link SettingsTable} list API so the "reset" button
 * and category rebuilds cannot drop entries.
 */
public final class LogicSugarSettings{
    public static final String settingFuncMode = "logicsugar.funcMode";
    public static final String settingSwitchStrategy = "logicsugar.switchStrategy";
    /** KEEP(P4) — key 名不要改、不要随 MDT 解耦删除。它是保存产物语义的唯一切换点
     *  （strip / emit），也是联机门禁的入口：{@code SugarCompiler.currentAssertEmit()} 在网络
     *  会话中强制 strip。改 key 会让老存档的设置静默回落到默认值，删掉则失去单机调试构建能力。 */
    public static final String settingAssertEmit = "logicsugar.assertEmit";
    public static final String settingReconstructMlog = "logicsugar.reconstructMlog";
    public static final String settingEditorDefaultMode = "logicsugar.editorDefaultMode";
    public static final String settingLastEditorMode = "logicsugar.lastEditorMode";
    public static final String settingCodeStyle = "logicsugar.codeStyle";
    public static final String settingCodeLineSpacing = "logicsugar.codeLineSpacing";

    /** The page this mod owns. Kept so its descriptions can be re-flowed whenever the page is
     *  opened: the line breaks depend on the window width, which can change while the game runs. */
    private static SettingsMenuDialog.SettingsTable settingsTable;
    /** Description text exactly as the bundle delivered it, keyed by setting name. Re-flowing
     *  always starts from this, never from a previously wrapped string, so a wider window really
     *  does get wider lines back instead of staying at the narrowest width ever seen. */
    private static final Map<String, String> rawDescriptions = new HashMap<>();

    private LogicSugarSettings(){}

    /** Adds the Logic Sugar settings category (idempotent). */
    public static void setup(boolean includeJumpLines){
        try{
            SettingsMenuDialog dialog = Vars.ui.settings;
            if(dialog == null) return;
            for(SettingsMenuDialog.SettingsCategory category : dialog.getCategories()){
                if(category.name.equals("@logicsugar.settings")) return;
            }
            dialog.addCategory("@logicsugar.settings", Icon.edit, table -> build(table, includeJumpLines));
            if(settingsTable != null){
                // Vanilla gives a tooltip no width limit at all — it only clamps the position — so
                // a 500-character description slides off both edges. Re-flow it for the window in
                // use at open time; the pass costs nothing when the widths already agree.
                dialog.shown(() -> reflowDescriptions(settingsTable));
            }
        }catch(Exception e){
            Log.warn("LogicSugar: failed to setup settings: @", e);
        }
    }

    private static void build(SettingsMenuDialog.SettingsTable table, boolean includeJumpLines){
        settingsTable = table;
        table.pref(new FuncModeSetting(settingFuncMode, "normal"));
        table.pref(new SwitchStrategySetting(settingSwitchStrategy, "auto"));
        table.pref(new AssertEmitSetting(settingAssertEmit, "strip"));
        table.checkPref(settingReconstructMlog, true);
        table.pref(new EditorConflictSetting(LogicSugarMod.settingEditorConflict, LogicSugarMod.EditorConflict.ask.id));
        table.pref(new LibraryButtonSetting("logicsugar.funclib"));
        addUnitFlagsPref(table);
        addWorldAnnotationPrefs(table);
        addBoxSelectPrefs(table);
        addCompactCardsPref(table);
        addAutocompletePref(table);
        addTutorialPrefs(table);
        addAutoDataParallelPref(table);
        addTsEditorPrefs(table);
        if(includeJumpLines){
            logicsugar.assist.JumpLineColor.buildSettings(table);
        }
        // Telemetry opt-out is standalone-only by design: bundled Neon builds do not install
        // LogicSugar's reporter and instead expose Neon's own neon-telemetry-enabled switch.
        if(!LogicSugarMod.bekBundled){
            addTelemetryPref(table);
        }
        // 反馈按钮固定在设置页最底部；Neon 聚合页在 bekBuildSettings 里同样追加这一行。
        table.pref(new FeedbackButtonSetting());
        // Settings descriptions are prose and run to ~500 characters, while vanilla's tooltip has
        // no width limit at all, so they used to slide off both edges of the screen. Re-flow them
        // once the list is complete — addDesc() captured the raw text while each setting was being
        // added, which is what the rebuild at the end of reflowDescriptions() corrects. The
        // deferred pass from setup() retries this for whatever window is in use when the page is
        // actually opened, and re-does it after a resize.
        reflowDescriptions(table);
    }

    /**
     * Re-wraps every setting description in place so its hover tooltip fits on screen.
     *
     * <p>Rewriting {@code description} rather than the tooltip label is what makes this survive the
     * "Reset to Defaults" button: that calls {@code SettingsTable.rebuild()}, which re-runs
     * {@code add()} for every setting and builds a fresh tooltip from the same field.</p>
     */
    static void reflowDescriptions(SettingsMenuDialog.SettingsTable table){
        try{
            boolean changed = false;
            for(SettingsMenuDialog.SettingsTable.Setting setting : table.getSettings()){
                if(setting.name == null || setting.description == null || setting.description.isEmpty()) continue;
                // always re-flow the bundle text, never a previous result: wrapping can only split
                // lines further, so starting from a wrapped string would never widen back after
                // the window grows
                String raw = rawDescriptions.get(setting.name);
                if(raw == null){
                    raw = setting.description;
                    rawDescriptions.put(setting.name, raw);
                }
                String wrapped = logicsugar.assist.SugarTooltip.fit(raw);
                if(!wrapped.equals(setting.description)){
                    setting.description = wrapped;
                    changed = true;
                }
            }
            if(changed) table.rebuild();
        }catch(Exception e){
            Log.warn("LogicSugar: could not re-flow setting descriptions: @", e);
        }
    }

    /** Standalone toggle for anonymous usage telemetry ({@link PostHogReporter#keyTelemetryEnabled}). */
    static void addTelemetryPref(SettingsMenuDialog.SettingsTable table){
        table.checkPref(PostHogReporter.keyTelemetryEnabled, true);
    }

    /** Checkbox for the compact card layout (zero spacing between statement cards). */
    static void addCompactCardsPref(SettingsMenuDialog.SettingsTable table){
        table.checkPref(mindustry.logic.SugarCanvas.settingCompactCards, true, b -> {
            mindustry.logic.SugarCanvas.refreshLayoutSpace();
        });
    }

    /** Checkboxes for editor autocomplete popup and custom mobile block-field input dialog. */
    static void addAutocompletePref(SettingsMenuDialog.SettingsTable table){
        table.checkPref(logicsugar.assist.autocomplete.AutocompleteController.settingEnabled, true);
        table.checkPref(logicsugar.assist.autocomplete.AutocompleteController.settingAcceptEnter, true);
        table.checkPref(logicsugar.assist.autocomplete.MobileBlockFieldDialog.settingEnabled, true);
    }

    /** Tutorial hints toggle, quick-reference manual entry, and reset-seen-hints button. */
    static void addTutorialPrefs(SettingsMenuDialog.SettingsTable table){
        table.checkPref(logicsugar.assist.tutorial.TutorialHints.settingEnabled, true);
        table.pref(new TutorialActionsSetting());
    }

    /** Checkbox for automatic multi-processor acceleration of data-structure bulk operations. */
    static void addAutoDataParallelPref(SettingsMenuDialog.SettingsTable table){
        table.checkPref(mindustry.logic.SugarMultiThread.settingAutoDataParallel, true);
    }

    /** Checkboxes for BoxSelect drag behavior (Ctrl+click copy and Ctrl+drag copy). */
    static void addBoxSelectPrefs(SettingsMenuDialog.SettingsTable table){
        table.checkPref(logicsugar.assist.BoxSelect.settingCtrlClickCopy, true);
        table.checkPref(logicsugar.assist.BoxSelect.settingCtrlDragCopy, true);
        // 拖动时是否临时把积木间距扩到 10f。关闭可根治视野/虚拟块偏移，但往折叠语句拖语句会更"随机"。
        table.checkPref(logicsugar.assist.BoxSelect.settingDragExpandSpacing, false);
    }

    /** Checkboxes for drawing unit flags and assigning distinct colors per flag value. */
    static void addUnitFlagsPref(SettingsMenuDialog.SettingsTable table){
        table.checkPref(logicsugar.assist.UnitFlags.settingShowFlags, false,
            b -> logicsugar.assist.UnitFlags.enabled = b);
        table.checkPref(logicsugar.assist.UnitFlags.settingColorizeFlags, false,
            b -> logicsugar.assist.UnitFlags.colorize = b);
    }

    /** Click-to-cycle picker for the function expansion mode. */
    public static class FuncModeSetting extends SettingsMenuDialog.SettingsTable.Setting{
        private final String def;
        private String current;
        private Button button;

        public FuncModeSetting(String name, String def){
            super(name);
            this.def = def;
            Core.settings.defaults(name, def);
            this.current = Core.settings.getString(name, def);
        }

        @Override
        public void add(SettingsMenuDialog.SettingsTable table){
            current = Core.settings.getString(name, def);
            // single-cell row: the settings table is a grid, so splitting title/control
            // into two cells would get pushed right past the panel by the wide vanilla rows.
            // The button uses minWidth, never a fixed width: the value label (e.g. English
            // "auto (table when cheaper)") is wider than any fixed width would allow, and a
            // fixed cell made the label overflow onto the title text.
            addDesc(table.table(box -> {
                box.left();
                box.add(title).padRight(12f).padLeft(4f);
                button = box.button(button -> button.add(label()), Styles.logict, () -> {
                    current = SugarCompiler.FuncMode.parse(current) == SugarCompiler.FuncMode.normal ? "inline" : "normal";
                    Core.settings.put(name, current);
                    button.clearChildren();
                    button.add(label());
                }).minWidth(150f).height(44f).get();
            }).minWidth(Math.min(500f, Core.graphics.getWidth() / 1.2f / Scl.scl(1f))).fillX().left().padTop(4f).get());
            table.row();
        }

        private String label(){
            return Core.bundle.get("logicsugar.settings.funcmode." + current, current);
        }
    }

    /** Click-to-cycle picker for the switch lowering strategy (auto / chainOnly). */
    public static class SwitchStrategySetting extends SettingsMenuDialog.SettingsTable.Setting{
        private final String def;
        private String current;
        private Button button;

        public SwitchStrategySetting(String name, String def){
            super(name);
            this.def = def;
            Core.settings.defaults(name, def);
            this.current = Core.settings.getString(name, def);
        }

        @Override
        public void add(SettingsMenuDialog.SettingsTable table){
            current = Core.settings.getString(name, def);
            // single-cell row: the settings table is a grid, so splitting title/control
            // into two cells would get pushed right past the panel by the wide vanilla rows.
            // The button uses minWidth, never a fixed width: the value label (e.g. English
            // "auto (table when cheaper)") is wider than any fixed width would allow, and a
            // fixed cell made the label overflow onto the title text.
            addDesc(table.table(box -> {
                box.left();
                box.add(title).padRight(12f).padLeft(4f);
                button = box.button(button -> button.add(label()), Styles.logict, () -> {
                    current = SugarCompiler.SwitchStrategy.parse(current) == SugarCompiler.SwitchStrategy.auto
                        ? "chainOnly" : "auto";
                    Core.settings.put(name, current);
                    button.clearChildren();
                    button.add(label());
                }).minWidth(150f).height(44f).get();
            }).minWidth(Math.min(500f, Core.graphics.getWidth() / 1.2f / Scl.scl(1f))).fillX().left().padTop(4f).get());
            table.row();
        }

        private String label(){
            return Core.bundle.get("logicsugar.settings.switchstrategy." + current, current);
        }
    }

    public static class AssertEmitSetting extends SettingsMenuDialog.SettingsTable.Setting{
        private final String def;
        private String current;
        private Button button;

        public AssertEmitSetting(String name, String def){
            super(name);
            this.def = def;
            Core.settings.defaults(name, def);
            this.current = Core.settings.getString(name, def);
        }

        @Override
        public void add(SettingsMenuDialog.SettingsTable table){
            current = Core.settings.getString(name, def);
            // single-cell row: the settings table is a grid, so splitting title/control
            // into two cells would get pushed right past the panel by the wide vanilla rows.
            // The button uses minWidth, never a fixed width: the value label (e.g. English
            // "auto (table when cheaper)") is wider than any fixed width would allow, and a
            // fixed cell made the label overflow onto the title text.
            addDesc(table.table(box -> {
                box.left();
                box.add(title).padRight(12f).padLeft(4f);
                button = box.button(button -> button.add(label()), Styles.logict, () -> {
                    current = SugarCompiler.AssertEmit.parse(current) == SugarCompiler.AssertEmit.strip
                        ? "emit" : "strip";
                    Core.settings.put(name, current);
                    button.clearChildren();
                    button.add(label());
                }).minWidth(150f).height(44f).get();
            }).minWidth(Math.min(500f, Core.graphics.getWidth() / 1.2f / Scl.scl(1f))).fillX().left().padTop(4f).get());
            table.row();
        }

        private String label(){
            return Core.bundle.get("logicsugar.settings.assertemit." + current, current);
        }
    }

    /** Click-to-cycle picker for how the install pass treats a logic editor another mod already owns. */
    public static class EditorConflictSetting extends SettingsMenuDialog.SettingsTable.Setting{
        private final String def;
        private String current;
        private Button button;

        public EditorConflictSetting(String name, String def){
            super(name);
            this.def = def;
            Core.settings.defaults(name, def);
            this.current = Core.settings.getString(name, def);
        }

        @Override
        public void add(SettingsMenuDialog.SettingsTable table){
            current = Core.settings.getString(name, def);
            // single-cell row for the same grid alignment reason as FuncModeSetting
            addDesc(table.table(box -> {
                box.left();
                box.add(title).padRight(12f).padLeft(4f);
                button = box.button(button -> button.add(label()), Styles.logict, () -> {
                    current = next(LogicSugarMod.EditorConflict.parse(current)).id;
                    Core.settings.put(name, current);
                    button.clearChildren();
                    button.add(label());
                    // Apply it now: the setting used to be read only during startup, so switching it
                    // looked broken until the next launch, and the two states the user could see
                    // (label vs. live editor) disagreed.
                    LogicSugarMod.reapplyEditorConflict();
                }).minWidth(150f).height(44f).get();
            }).minWidth(Math.min(500f, Core.graphics.getWidth() / 1.2f / Scl.scl(1f))).fillX().left().padTop(4f).get());
            table.row();
        }

        /** takeover -> ask -> stepAside -> coexist -> takeover, so the default is one click away in
         *  either direction. Package-private so the test can pin the invariant that actually matters:
         *  one lap visits every state exactly once and returns to the start. */
        static LogicSugarMod.EditorConflict next(LogicSugarMod.EditorConflict value){
            return switch(value){
                case takeover -> LogicSugarMod.EditorConflict.ask;
                case ask -> LogicSugarMod.EditorConflict.stepAside;
                case stepAside -> LogicSugarMod.EditorConflict.coexist;
                case coexist -> LogicSugarMod.EditorConflict.takeover;
            };
        }

        private String label(){
            return Core.bundle.get("logicsugar.settings.editorconflict." + current, current);
        }
    }

    /** Button entry to the function library editor; part of the settings list so rebuilds keep it. */
    public static class LibraryButtonSetting extends SettingsMenuDialog.SettingsTable.Setting{
        public LibraryButtonSetting(String name){
            super(name);
        }

        @Override
        public void add(SettingsMenuDialog.SettingsTable table){
            // single-cell row for the same grid alignment reason as FuncModeSetting
            addDesc(table.table(box -> {
                box.left();
                box.add(title).padRight(12f).padLeft(4f);
                box.button("@logicsugar.funclib.open", Icon.book, () -> new FunctionLibraryDialog().show()).size(220f, 46f);
            }).minWidth(Math.min(500f, Core.graphics.getWidth() / 1.2f / Scl.scl(1f))).fillX().left().padTop(4f).get());
            table.row();
        }
    }

    /** Quick-reference manual & reset-hints row; shared by standalone and Neon aggregate settings. */
    public static class TutorialActionsSetting extends SettingsMenuDialog.SettingsTable.Setting{
        public TutorialActionsSetting(){
            super(null);
        }

        @Override
        public void add(SettingsMenuDialog.SettingsTable table){
            table.table(box -> {
                box.left();
                var openBtn = box.button("@logicsugar.tutorial.openIndex", Icon.book,
                    logicsugar.assist.tutorial.QuickRefDrawer::showIndexDialog).minWidth(190f).height(46f).padRight(8f).get();
                openBtn.getLabel().setWrap(false);
                openBtn.getLabelCell().padLeft(6f).padRight(6f);
                var resetBtn = box.button("@logicsugar.tutorial.resetHints", Icon.refresh, () -> {
                    logicsugar.assist.tutorial.TutorialHints.resetAll();
                    if(Vars.ui != null) Vars.ui.showInfoFade("@logicsugar.tutorial.resetHints");
                }).minWidth(190f).height(46f).get();
                resetBtn.getLabel().setWrap(false);
                resetBtn.getLabelCell().padLeft(6f).padRight(6f);
            }).minWidth(Math.min(500f, Core.graphics.getWidth() / 1.2f / Scl.scl(1f))).fillX().left().padTop(4f);
            table.row();
        }
    }

    /** 打开反馈对话框的按钮；放在设置页最底部，独立形态与 Neon 聚合形态共用。 */
    public static class FeedbackButtonSetting extends SettingsMenuDialog.SettingsTable.Setting{
        public FeedbackButtonSetting(){
            super(null);
        }

        @Override
        public void add(SettingsMenuDialog.SettingsTable table){
            table.table(box -> {
                box.left();
                box.button("@logicsugar.feedback", Icon.chat, () -> new FeedbackDialog().show()).size(240f, 48f);
            }).minWidth(Math.min(500f, Core.graphics.getWidth() / 1.2f / Scl.scl(1f))).fillX().left().padTop(4f);
            table.row();
        }
    }
    /** Whether vanilla Mlog without LogicSugar metadata should be automatically reconstructed on open. */
    public static boolean reconstructMlog(){
        try{
            return Core.settings == null || Core.settings.getBool(settingReconstructMlog, true);
        }catch(Throwable ignored){
            return true;
        }
    }

    /** Default editor mode preference ("block" | "code" | "remember"), registered in both standalone and Neon modes. */
    public static String editorDefaultMode(){
        try{
            return Core.settings == null ? "block" : Core.settings.getString(settingEditorDefaultMode, "block");
        }catch(Throwable ignored){
            return "block";
        }
    }

    public static logicsugar.assist.ts.CodeLanguage codeStyle(){
        try{
            return logicsugar.assist.ts.CodeLanguage.fromId(Core.settings == null ? "ts" : Core.settings.getString(settingCodeStyle, "ts"));
        }catch(Throwable ignored){
            return logicsugar.assist.ts.CodeLanguage.TS;
        }
    }

    public static void setCodeStyle(logicsugar.assist.ts.CodeLanguage lang){
        try{
            if(Core.settings != null && lang != null) Core.settings.put(settingCodeStyle, lang.id);
        }catch(Throwable ignored){}
    }

    public static float codeLineSpacingScale(){
        int pct = Core.settings != null ? Core.settings.getInt(settingCodeLineSpacing, 120) : 120;
        return arc.math.Mathf.clamp(pct, 100, 220) / 100f;
    }

    public static void addTsEditorPrefs(SettingsMenuDialog.SettingsTable table){
        table.pref(new EditorDefaultModeSetting(settingEditorDefaultMode, "block"));
        table.pref(new CodeStyleSetting(settingCodeStyle, "ts"));
        table.sliderPref(settingCodeLineSpacing, 120, 100, 220, 10, i -> i + "%");
    }

    public static class CodeStyleSetting extends SettingsMenuDialog.SettingsTable.Setting{
        private static final String[] styles = {"ts", "cpp", "python"};
        private final String def;

        public CodeStyleSetting(String name, String def){
            super(name);
            this.def = def;
            Core.settings.defaults(name, def);
        }

        @Override
        public void add(SettingsMenuDialog.SettingsTable table){
            logicsugar.assist.annotation.WorldAnnotationOverlay.applySettings();
            addDesc(table.table(box -> {
                box.left();
                box.add(title).left().growX().wrap().padRight(8f);
                arc.scene.ui.TextButton[] btnRef = {null};
                btnRef[0] = box.button(valueLabel(Core.settings.getString(name, def)), Styles.logict, () -> {
                    String now = Core.settings.getString(name, def);
                    int idx = 0;
                    for(int i = 0; i < styles.length; i++){
                        if(styles[i].equals(now)){ idx = i; break; }
                    }
                    String next = styles[(idx + 1) % styles.length];
                    Core.settings.put(name, next);
                    if(btnRef[0] != null) btnRef[0].setText(valueLabel(next));
                }).minWidth(150f).height(44f).right().get();
            }).minWidth(Math.min(500f, Core.graphics.getWidth() / 1.2f / Scl.scl(1f))).fillX().left().padTop(4f).get());
            table.row();
        }

        private String valueLabel(String style){
            return Core.bundle.get("logicsugar.ts.setting.style." + style, style);
        }
    }

    public static class EditorDefaultModeSetting extends SettingsMenuDialog.SettingsTable.Setting{
        private static final String[] modes = {"block", "code", "remember"};
        private final String def;

        public EditorDefaultModeSetting(String name, String def){
            super(name);
            this.def = def;
            Core.settings.defaults(name, def);
        }

        @Override
        public void add(SettingsMenuDialog.SettingsTable table){
            addDesc(table.table(box -> {
                box.left();
                box.add(title).left().growX().wrap().padRight(8f);
                arc.scene.ui.TextButton[] btnRef = {null};
                btnRef[0] = box.button(valueLabel(Core.settings.getString(name, def)), Styles.logict, () -> {
                    String now = Core.settings.getString(name, def);
                    int idx = 0;
                    for(int i = 0; i < modes.length; i++){
                        if(modes[i].equals(now)){ idx = i; break; }
                    }
                    String next = modes[(idx + 1) % modes.length];
                    Core.settings.put(name, next);
                    if(btnRef[0] != null) btnRef[0].setText(valueLabel(next));
                }).minWidth(150f).height(44f).right().get();
            }).minWidth(Math.min(500f, Core.graphics.getWidth() / 1.2f / Scl.scl(1f))).fillX().left().padTop(4f).get());
            table.row();
        }

        private String valueLabel(String mode){
            return Core.bundle.get("logicsugar.ts.setting.mode." + mode, mode);
        }
    }

    /** World region border & text-box annotation hotkey, visibility, thickness, and pin toggle. */
    public static void addWorldAnnotationPrefs(SettingsMenuDialog.SettingsTable table){
        table.pref(new RegionMarkHotkeySetting("logicsugar.regionMark.hotkey"));
        table.checkPref(logicsugar.assist.annotation.WorldAnnotationOverlay.settingVisible, true,
            b -> logicsugar.assist.annotation.WorldAnnotationOverlay.visible = b);
        table.sliderPref(logicsugar.assist.annotation.WorldAnnotationOverlay.settingStrokePct, 100, 60, 200, 10, i -> {
            logicsugar.assist.annotation.WorldAnnotationOverlay.strokePct = i;
            return i + "%";
        });
    }

    /** Interactive hotkey binder + clear + pin-mode toggle for world region & text annotations. */
    public static class RegionMarkHotkeySetting extends SettingsMenuDialog.SettingsTable.Setting{
        public RegionMarkHotkeySetting(String name){
            super(name);
        }

        @Override
        public void add(SettingsMenuDialog.SettingsTable table){
            addDesc(table.table(box -> {
                box.left();
                box.add(title).padRight(10f).padLeft(4f);
                arc.scene.ui.TextButton[] keyBtn = {null};
                keyBtn[0] = box.button(
                    logicsugar.assist.annotation.WorldAnnotationOverlay.hotkeyDisplayName(),
                    Styles.logict,
                    () -> openCaptureDialog(keyBtn[0])
                ).minWidth(120f).height(44f).padRight(6f).get();
                keyBtn[0].getLabel().setWrap(false);
                keyBtn[0].getLabelCell().padLeft(8f).padRight(8f);
                keyBtn[0].update(() -> keyBtn[0].setText(logicsugar.assist.annotation.WorldAnnotationOverlay.hotkeyDisplayName()));

                arc.scene.ui.TextButton clearBtn = box.button(Core.bundle.get("logicsugar.regionMark.clearKey", "Clear"), Styles.logict, () -> {
                    logicsugar.assist.annotation.WorldAnnotationOverlay.clearHotkey();
                    if(keyBtn[0] != null){
                        keyBtn[0].setText(logicsugar.assist.annotation.WorldAnnotationOverlay.hotkeyDisplayName());
                    }
                }).minWidth(92f).height(44f).padRight(6f).get();
                clearBtn.getLabel().setWrap(false);
                clearBtn.getLabelCell().padLeft(8f).padRight(8f);

                arc.scene.ui.TextButton[] pinBtn = {null};
                pinBtn[0] = box.button("", Styles.logict, () -> {
                    logicsugar.assist.annotation.WorldAnnotationOverlay.togglePinned();
                }).minWidth(96f).height(44f).get();
                pinBtn[0].getLabel().setWrap(false);
                pinBtn[0].getLabelCell().padLeft(8f).padRight(8f);
                pinBtn[0].update(() -> pinBtn[0].setText(
                    logicsugar.assist.annotation.WorldAnnotationOverlay.isPinned()
                        ? Core.bundle.get("logicsugar.regionMark.unpin", "Unpin")
                        : Core.bundle.get("logicsugar.regionMark.pin", "Pin")
                ));
            }).minWidth(Math.min(500f, Core.graphics.getWidth() / 1.2f / Scl.scl(1f))).fillX().left().padTop(4f).get());
            table.row();
        }

        private static void openCaptureDialog(arc.scene.ui.TextButton keyBtn){
            mindustry.ui.dialogs.BaseDialog d = new mindustry.ui.dialogs.BaseDialog(
                Core.bundle.get("logicsugar.regionMark.bindTitle", "Bind Annotation Hotkey")
            );
            d.cont.add(Core.bundle.get("logicsugar.regionMark.bindPrompt", "Press any key to bind (Esc to cancel)..."))
                .pad(16f).row();
            d.buttons.button("@cancel", d::hide).size(140f, 48f);
            d.addListener(new arc.scene.event.InputListener(){
                @Override
                public boolean keyDown(arc.scene.event.InputEvent event, arc.input.KeyCode keycode){
                    if(keycode == arc.input.KeyCode.escape || keycode == arc.input.KeyCode.back){
                        d.hide();
                        return true;
                    }
                    if(keycode == arc.input.KeyCode.unknown || keycode == arc.input.KeyCode.unset){
                        return true;
                    }
                    logicsugar.assist.annotation.WorldAnnotationOverlay.bindHotkey(keycode);
                    if(keyBtn != null){
                        keyBtn.setText(logicsugar.assist.annotation.WorldAnnotationOverlay.hotkeyDisplayName());
                    }
                    d.hide();
                    return true;
                }
            });
            d.show();
        }
    }

}

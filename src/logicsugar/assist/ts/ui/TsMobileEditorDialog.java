package logicsugar.assist.ts.ui;

import arc.graphics.Color;
import arc.input.KeyCode;
import arc.scene.event.InputEvent;
import arc.scene.event.InputListener;
import arc.scene.style.Drawable;
import arc.scene.ui.Dialog;
import arc.scene.ui.Label;
import arc.scene.ui.TextButton;
import arc.scene.ui.layout.Table;
import logicsugar.assist.L10n;
import logicsugar.assist.ts.CodeLanguage;
import mindustry.gen.Icon;
import mindustry.gen.Tex;
import mindustry.graphics.Pal;
import mindustry.ui.Styles;
import mindustry.ui.dialogs.BaseDialog;

/**
 * Dedicated full-screen mobile code editor page modeled after Rustwright's editor layout.
 *
 * <p>Keeps mobile code editing on its own opaque full-screen {@link Dialog} with zero
 * {@code LogicDialog} bottom-button chrome or dialog margins:
 * <ol>
 *   <li>Clean single-row top bar: Back-to-Blocks button on the left; Find, Undo, Redo, Save,
 *       and More ({@code ...}) icon actions on the right.</li>
 *   <li>Slim Rustwright-style breadcrumb &amp; status strip: {@code Code View > TS} language
 *       toggle on the left; diagnostics count, instruction budget, and {@code line:col} on the right.</li>
 *   <li>Full-height {@link TsCodeEditorView} (top-docked completion bar, code canvas, right-edge
 *       diagnostic stripe, keyboard-docked symbol bar, and exact IME spacer).</li>
 * </ol></p>
 */
public class TsMobileEditorDialog extends Dialog{
    public interface Callbacks{
        void onBackToBlocks();
        void onSaveAndClose();
        void onToggleDiagnostics();
        void onFormatCode();
        void onPreviewMlog();
        void onCycleLanguage();
        void onToggleFind();
        void onToggleGuide();
        void onUndo();
        void onRedo();
        void onAdjustLineSpacing(int deltaPercent);
        int getLineSpacingPercent();
    }

    private static final Color PAGE_BG = Color.valueOf("141518");
    private static final Color TOPBAR_BG = Color.valueOf("1c1d20");
    private static final Color STRIP_BG = Color.valueOf("18191d");
    private static final Color DIVIDER = Color.valueOf("2e3138");
    private static final Color ACCENT_WARM = Color.valueOf("d4816b");
    private static final Color MUTED = Color.valueOf("9aa1ad");

    private final Callbacks cb;
    private final Table editorHost = new Table();
    private final TextButton langBtn;
    private final TextButton diagBtn;
    private final Label budgetLabel;
    private final Label caretLabel;

    public TsMobileEditorDialog(Callbacks cb){
        super("", new DialogStyle(){{
            titleFont = mindustry.ui.Fonts.def;
            background = solidDrawable(PAGE_BG);
        }});
        this.cb = cb;

        setFillParent(true);
        setMovable(false);
        setModal(true);
        clearChildren();
        margin(0f);
        defaults().pad(0f);

        // Row 1: Rustwright-style clean icon top bar
        table(solidDrawable(TOPBAR_BG), topBar -> {
            topBar.left().margin(2f, 6f, 2f, 4f);

            arc.scene.ui.Button backBtn = new arc.scene.ui.Button(Styles.cleart);
            backBtn.left().margin(0f, 4f, 0f, 8f);
            backBtn.image(Icon.left).size(18f).color(Color.white).padRight(5f);
            Label backLbl = new Label(L10n.text("logicsugar.ts.mode.blocks", "Blocks"), Styles.defaultLabel);
            backLbl.setFontScale(0.88f);
            backLbl.setColor(Color.white);
            backLbl.setWrap(false);
            backBtn.add(backLbl).left();
            backBtn.clicked(() -> {
                if(cb != null) cb.onBackToBlocks();
            });
            topBar.add(backBtn).height(40f).padRight(4f);

            topBar.add().growX();

            topBar.button(Icon.zoomSmall, Styles.clearNonei, () -> {
                if(cb != null) cb.onToggleFind();
            }).size(40f).padRight(2f);
            topBar.button(Icon.left, Styles.clearNonei, () -> {
                if(cb != null) cb.onUndo();
            }).size(40f).padRight(2f);
            topBar.button(Icon.rightOpen, Styles.clearNonei, () -> {
                if(cb != null) cb.onRedo();
            }).size(40f).padRight(2f);
            topBar.button(Icon.save, Styles.clearNonei, () -> {
                if(cb != null) cb.onSaveAndClose();
            }).size(40f).padRight(2f);
            topBar.button(Icon.list, Styles.clearNonei, this::openMoreMenu).size(40f);
        }).growX().minWidth(0f).height(44f).row();

        // Row 2: Rustwright-style breadcrumb & status strip (all single-line, zero wrapping)
        langBtn = new TextButton("[TS]", Styles.cleart);
        langBtn.getLabel().setFontScale(0.82f);
        langBtn.getLabel().setColor(ACCENT_WARM);
        langBtn.getLabel().setWrap(false);
        langBtn.getLabelCell().pad(0f, 4f, 0f, 4f);
        langBtn.clicked(() -> {
            if(cb != null) cb.onCycleLanguage();
        });

        diagBtn = new TextButton(L10n.text("logicsugar.ts.diag.ok", "OK"), Styles.cleart);
        diagBtn.getLabel().setFontScale(0.80f);
        diagBtn.getLabel().setColor(Pal.heal);
        diagBtn.getLabel().setWrap(false);
        diagBtn.getLabelCell().pad(0f, 4f, 0f, 4f);
        diagBtn.clicked(() -> {
            if(cb != null) cb.onToggleDiagnostics();
        });

        budgetLabel = new Label("0/1000", Styles.defaultLabel);
        budgetLabel.setFontScale(0.78f);
        budgetLabel.setColor(MUTED);
        budgetLabel.setWrap(false);

        caretLabel = new Label("1:1", Styles.defaultLabel);
        caretLabel.setFontScale(0.78f);
        caretLabel.setColor(MUTED);
        caretLabel.setWrap(false);

        table(solidDrawable(STRIP_BG), strip -> {
            strip.left().margin(0f, 10f, 0f, 10f);
            Label crumb = new Label(L10n.text("logicsugar.ts.mode.code", "Code View") + " > ", Styles.defaultLabel);
            crumb.setFontScale(0.80f);
            crumb.setColor(MUTED);
            crumb.setWrap(false);
            strip.add(crumb).left();
            strip.add(langBtn).height(26f).padRight(6f);
            strip.add().growX();
            strip.add(diagBtn).height(26f).padRight(8f);
            strip.add(budgetLabel).padRight(8f);
            strip.add(caretLabel).right();
        }).growX().minWidth(0f).height(28f).row();

        // Hairline divider
        image(Tex.whiteui).color(DIVIDER).height(1f).growX().row();

        // Row 3: Full-height editor host (edge-to-edge down to y=0 / soft keyboard)
        add(editorHost).grow().minWidth(0f);

        // Mobile Back / Escape handling: dismiss soft keyboard first, never accidentally close page
        addCaptureListener(new InputListener(){
            @Override
            public boolean keyDown(InputEvent event, KeyCode keycode){
                if(keycode == KeyCode.back || keycode == KeyCode.escape){
                    MobileImeBridge ime = MobileImeBridge.get();
                    if(ime.isKeyboardVisible()){
                        ime.dismissKeyboard();
                        event.stop();
                        return true;
                    }
                    if(ime.wasKeyboardRecentlyDismissed(250L)){
                        event.stop();
                        return true;
                    }
                    if(cb != null){
                        cb.onBackToBlocks();
                        event.stop();
                        return true;
                    }
                }
                return false;
            }
        });
    }

    public void attachEditor(TsCodeEditorView view){
        editorHost.clearChildren();
        if(view != null){
            view.visible = true;
            editorHost.add(view).grow().minWidth(0f);
        }
        invalidateHierarchy();
    }

    public void detachEditor(){
        editorHost.clearChildren();
    }

    public void updateLanguage(CodeLanguage lang){
        String shortName = lang != null ? "[" + lang.displayName + "]" : "[TS]";
        langBtn.setText(shortName);
        langBtn.getLabel().setColor(ACCENT_WARM);
        langBtn.invalidateHierarchy();
    }

    public void updateBudget(int count, int limit, boolean overBudget){
        budgetLabel.setText(count + "/" + limit);
        if(overBudget){
            budgetLabel.setColor(Pal.remove);
        }else if(count >= (int)(limit * 0.85f)){
            budgetLabel.setColor(Pal.accent);
        }else{
            budgetLabel.setColor(MUTED);
        }
    }

    public void updateDiagnostics(int errors, int warnings){
        if(errors > 0){
            String t = L10n.text("logicsugar.ts.diag.errors", "{0} Error(s)", errors);
            if(warnings > 0) t += " · " + L10n.text("logicsugar.ts.diag.warnings", "{0} Warn", warnings);
            diagBtn.setText(t);
            diagBtn.getLabel().setColor(Pal.remove);
        }else if(warnings > 0){
            diagBtn.setText(L10n.text("logicsugar.ts.diag.warnings", "{0} Warn", warnings));
            diagBtn.getLabel().setColor(Pal.accent);
        }else{
            diagBtn.setText(L10n.text("logicsugar.ts.diag.ok", "OK"));
            diagBtn.getLabel().setColor(Pal.heal);
        }
        diagBtn.invalidateHierarchy();
    }

    public void updateCaret(int line, int col){
        caretLabel.setText(line + ":" + col);
    }

    private void openMoreMenu(){
        if(cb == null) return;
        BaseDialog menu = new BaseDialog(L10n.text("logicsugar.ts.mode.code", "Code View"));
        menu.cont.defaults().size(260f, 48f).pad(4f);
        menu.cont.button(L10n.text("logicsugar.ts.guide.btn", "Guide"), Icon.bookSmall, Styles.flatBordert, () -> {
            menu.hide();
            cb.onToggleGuide();
        }).row();
        menu.cont.button(L10n.text("logicsugar.ts.action.format", "Format"), Icon.editSmall, Styles.flatBordert, () -> {
            menu.hide();
            cb.onFormatCode();
        }).row();
        menu.cont.button(L10n.text("logicsugar.ts.action.mlog", "mlog"), Icon.eyeSmall, Styles.flatBordert, () -> {
            menu.hide();
            cb.onPreviewMlog();
        }).row();
        menu.cont.table(Styles.black6, sp -> {
            sp.left().margin(4f, 8f, 4f, 8f);
            Label title = new Label(L10n.text("logicsugar.ts.lineSpacing", "Line Spacing"), Styles.defaultLabel);
            title.setFontScale(0.88f);
            title.setWrap(false);
            sp.add(title).left().growX().padRight(6f);
            Label valLbl = new Label(cb.getLineSpacingPercent() + "%", Styles.outlineLabel);
            valLbl.setColor(Pal.accent);
            sp.button("-", Styles.flatBordert, () -> {
                cb.onAdjustLineSpacing(-10);
                valLbl.setText(cb.getLineSpacingPercent() + "%");
            }).size(36f, 34f).padRight(6f);
            sp.add(valLbl).minWidth(48f).center().padRight(6f);
            sp.button("+", Styles.flatBordert, () -> {
                cb.onAdjustLineSpacing(10);
                valLbl.setText(cb.getLineSpacingPercent() + "%");
            }).size(36f, 34f);
        }).size(260f, 46f).pad(4f).row();
        menu.addCloseButton();
        menu.show();
    }

    private static Drawable solidDrawable(Color color){
        return Tex.whiteui != null ? ((arc.scene.style.TextureRegionDrawable)Tex.whiteui).tint(color) : Styles.black9;
    }
}

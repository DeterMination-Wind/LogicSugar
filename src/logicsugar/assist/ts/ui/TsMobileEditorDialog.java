package logicsugar.assist.ts.ui;

import arc.graphics.Color;
import arc.input.KeyCode;
import arc.scene.event.InputEvent;
import arc.scene.event.InputListener;
import arc.scene.ui.Button;
import arc.scene.ui.Dialog;
import arc.scene.ui.Image;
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
 * Pixel-faithful Rustwright full-screen mobile code editor page.
 *
 * <ol>
 *   <li>Row 1 (48dp, {@code #17181B}): thin-stroke Back-to-Blocks button on the left;
 *       Search, Undo (auto-dimmed when empty), Redo (auto-dimmed when empty), Save,
 *       mlog Document Preview, and vertical-dots More menu on the right.</li>
 *   <li>Row 2 (30dp, {@code #1B1C20}): {@code Code View > [TS]} terracotta breadcrumb on the left;
 *       amber/red diagnostics count, {@code line:col}, instruction budget, and diagnostic
 *       chevron on the right — all strictly single-line with zero wrapping.</li>
 *   <li>Body: full-height edge-to-edge {@link TsCodeEditorView} on {@code #18191C} canvas.</li>
 * </ol>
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
        default boolean canUndo(){ return true; }
        default boolean canRedo(){ return true; }
        void onAdjustLineSpacing(int deltaPercent);
        int getLineSpacingPercent();
        default void onBeforeOpenModal(){}
        default void onPasteClipboard(){}
        default void onSelectAll(){}
        default void onDismissNotice(){}
    }

    private final Callbacks cb;
    private final Table noticeSlot = new Table();
    private final Table editorHost = new Table();
    private final TextButton langBtn;
    private final TextButton diagBtn;
    private final Label budgetLabel;
    private final Label caretLabel;
    private final Image undoIcon;
    private final Image redoIcon;

    public TsMobileEditorDialog(Callbacks cb){
        super("", new DialogStyle(){{
            titleFont = mindustry.ui.Fonts.def;
            background = RustwrightTheme.solid(RustwrightTheme.BG_CANVAS);
        }});
        this.cb = cb;

        setFillParent(true);
        setMovable(false);
        setModal(true);
        clearChildren();
        margin(0f);
        defaults().pad(0f);

        final Image[] undoHolder = new Image[1];
        final Image[] redoHolder = new Image[1];

        // Row 1: Rustwright-style thin-stroke icon top bar (48dp)
        table(RustwrightTheme.solid(RustwrightTheme.BG_TOPBAR), topBar -> {
            topBar.left().margin(2f, 6f, 2f, 4f);

            Button backBtn = new Button(Styles.cleart);
            backBtn.left().margin(0f, 4f, 0f, 8f);
            Image backImg = new Image(RustwrightTheme.icon(RustwrightTheme.Glyph.BACK));
            backImg.setColor(RustwrightTheme.TEXT_PRIMARY);
            backBtn.add(backImg).size(22f).padRight(5f);
            Label backLbl = new Label(L10n.text("logicsugar.ts.mode.blocks", "Blocks"), Styles.defaultLabel);
            backLbl.setFontScale(0.86f);
            backLbl.setColor(RustwrightTheme.TEXT_PRIMARY);
            backLbl.setWrap(false);
            backBtn.add(backLbl).left();
            backBtn.clicked(() -> {
                if(cb != null) cb.onBackToBlocks();
            });
            topBar.add(backBtn).height(42f).padRight(4f);

            topBar.add().growX();

            topBar.add(iconButton(RustwrightTheme.Glyph.SEARCH, RustwrightTheme.TEXT_PRIMARY, () -> {
                if(cb != null) cb.onToggleFind();
            }, null)).size(36f).padRight(1f);

            Button undoBtn = iconButton(RustwrightTheme.Glyph.UNDO, RustwrightTheme.TEXT_PRIMARY, () -> {
                if(cb != null) cb.onUndo();
            }, undoHolder);
            undoBtn.name = "codeUndoBtn";
            topBar.add(undoBtn).size(36f).padRight(1f);

            Button redoBtn = iconButton(RustwrightTheme.Glyph.REDO, RustwrightTheme.TEXT_PRIMARY, () -> {
                if(cb != null) cb.onRedo();
            }, redoHolder);
            redoBtn.name = "codeRedoBtn";
            topBar.add(redoBtn).size(36f).padRight(1f);

            topBar.add(iconButton(RustwrightTheme.Glyph.SAVE, RustwrightTheme.TEXT_PRIMARY, () -> {
                if(cb != null) cb.onSaveAndClose();
            }, null)).size(36f).padRight(1f);

            topBar.add(iconButton(RustwrightTheme.Glyph.DOC, RustwrightTheme.TEXT_PRIMARY, () -> {
                if(cb != null) cb.onPreviewMlog();
            }, null)).size(36f).padRight(1f);

            topBar.add(iconButton(RustwrightTheme.Glyph.MORE, RustwrightTheme.TEXT_PRIMARY, this::openMoreMenu, null))
                .size(36f);
        }).growX().minWidth(0f).height(48f).row();

        this.undoIcon = undoHolder[0];
        this.redoIcon = redoHolder[0];

        // Row 2: Rustwright-style breadcrumb & status strip (30dp, strictly single-line)
        langBtn = new TextButton("[TS]", Styles.cleart);
        langBtn.name = "codeLangBtn";
        langBtn.getLabel().setFontScale(0.82f);
        langBtn.getLabel().setColor(RustwrightTheme.ACCENT_CRUMB);
        langBtn.getLabel().setWrap(false);
        langBtn.getLabelCell().pad(0f, 4f, 0f, 4f);
        langBtn.clicked(() -> {
            if(cb != null) cb.onCycleLanguage();
        });

        diagBtn = new TextButton(L10n.text("logicsugar.ts.diag.ok", "OK"), Styles.cleart);
        diagBtn.name = "codeDiagBtn";
        diagBtn.getLabel().setFontScale(0.80f);
        diagBtn.getLabel().setColor(Pal.heal);
        diagBtn.getLabel().setWrap(false);
        diagBtn.getLabelCell().pad(0f, 4f, 0f, 4f);
        diagBtn.clicked(() -> {
            if(cb != null) cb.onToggleDiagnostics();
        });

        budgetLabel = new Label("0/1000", Styles.defaultLabel);
        budgetLabel.setFontScale(0.76f);
        budgetLabel.setColor(RustwrightTheme.TEXT_SUBTLE);
        budgetLabel.setWrap(false);

        caretLabel = new Label("1:1", Styles.defaultLabel);
        caretLabel.setFontScale(0.78f);
        caretLabel.setColor(RustwrightTheme.TEXT_MUTED);
        caretLabel.setWrap(false);

        table(RustwrightTheme.solid(RustwrightTheme.BG_STRIP), strip -> {
            strip.left().margin(0f, 10f, 0f, 8f);
            Label crumb = new Label(L10n.text("logicsugar.ts.mode.code", "Code View") + " > ", Styles.defaultLabel);
            crumb.setFontScale(0.80f);
            crumb.setColor(RustwrightTheme.TEXT_MUTED);
            crumb.setWrap(false);
            crumb.setEllipsis(true);
            strip.add(crumb).left().minWidth(0f);
            strip.add(langBtn).height(28f).padRight(6f);
            strip.add().growX();
            strip.add(diagBtn).height(28f).padRight(6f);
            strip.add(caretLabel).padRight(8f);
            strip.add(budgetLabel).padRight(4f);

            Button diagChev = new Button(Styles.cleart);
            diagChev.name = "codeDiagBtn";
            Image chevImg = new Image(RustwrightTheme.icon(RustwrightTheme.Glyph.CHEVRON_UP));
            chevImg.setColor(RustwrightTheme.ACCENT_ORANGE);
            diagChev.add(chevImg).size(15f);
            diagChev.clicked(() -> {
                if(cb != null) cb.onToggleDiagnostics();
            });
            strip.add(diagChev).size(24f).right();
        }).growX().minWidth(0f).height(30f).row();

        // Hairline divider
        image(Tex.whiteui).color(RustwrightTheme.DIVIDER).height(1f).growX().row();

        // Inline notice banner (layout-participating, pushes editor down instead of overlapping line 1)
        noticeSlot.name = "logicsugar-mobile-notice";
        add(noticeSlot).growX().minWidth(0f).row();

        // Row 3: Full-height editor host (edge-to-edge down to y=0 / soft keyboard)
        add(editorHost).grow().minWidth(0f).minHeight(0f);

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

    private static Button iconButton(RustwrightTheme.Glyph glyph, Color tint, Runnable action, Image[] outIcon){
        Button btn = new Button(Styles.cleart);
        Image img = new Image(RustwrightTheme.icon(glyph));
        img.setColor(tint);
        if(outIcon != null && outIcon.length > 0) outIcon[0] = img;
        btn.add(img).size(20f);
        btn.clicked(action);
        return btn;
    }

    @Override
    public void act(float delta){
        super.act(delta);
        if(cb != null){
            if(undoIcon != null){
                undoIcon.setColor(cb.canUndo() ? RustwrightTheme.TEXT_PRIMARY : RustwrightTheme.ICON_DISABLED);
            }
            if(redoIcon != null){
                redoIcon.setColor(cb.canRedo() ? RustwrightTheme.TEXT_PRIMARY : RustwrightTheme.ICON_DISABLED);
            }
        }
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

    /** Shows a non-overlapping inline notice strip above the code editor (pushes line 1 down cleanly). */
    public void showNotice(String text){
        noticeSlot.clearChildren();
        if(text == null || text.isEmpty()){
            invalidateHierarchy();
            return;
        }
        noticeSlot.table(RustwrightTheme.solid(RustwrightTheme.BG_STRIP), bar -> {
            bar.left().margin(4f, 10f, 4f, 6f);
            Label lbl = new Label(text, Styles.defaultLabel);
            lbl.setFontScale(0.76f);
            lbl.setColor(RustwrightTheme.WARN_AMBER);
            lbl.setWrap(true);
            bar.add(lbl).left().growX().minWidth(0f).padRight(6f);
            TextButton close = new TextButton("×", Styles.cleart);
            close.name = "codeNoticeCloseBtn";
            close.getLabel().setFontScale(0.95f);
            close.getLabel().setColor(RustwrightTheme.TEXT_MUTED);
            close.clicked(() -> {
                clearNotice();
                if(cb != null) cb.onDismissNotice();
            });
            bar.add(close).size(28f).right();
        }).growX().minWidth(0f).row();
        noticeSlot.image(Tex.whiteui).color(RustwrightTheme.DIVIDER).height(1f).growX();
        invalidateHierarchy();
    }

    public void clearNotice(){
        if(noticeSlot.hasChildren()){
            noticeSlot.clearChildren();
            invalidateHierarchy();
        }
    }

    public void updateLanguage(CodeLanguage lang){
        String shortName = lang != null ? "[" + lang.displayName + "]" : "[TS]";
        langBtn.setText(shortName);
        langBtn.getLabel().setColor(RustwrightTheme.ACCENT_CRUMB);
        langBtn.invalidateHierarchy();
    }

    public void updateBudget(int count, int limit, boolean overBudget){
        if(count < 0){
            budgetLabel.setText("?/" + limit);
            budgetLabel.setColor(RustwrightTheme.TEXT_SUBTLE);
            return;
        }
        budgetLabel.setText(count + "/" + limit);
        if(overBudget){
            budgetLabel.setColor(RustwrightTheme.ERR_RED);
        }else if(count >= (int)(limit * 0.85f)){
            budgetLabel.setColor(RustwrightTheme.WARN_AMBER);
        }else{
            budgetLabel.setColor(RustwrightTheme.TEXT_SUBTLE);
        }
    }

    public void updateDiagnostics(int errors, int warnings){
        if(errors > 0){
            diagBtn.setText(L10n.text("logicsugar.ts.diag.badge_err", "{0}E {1}W", errors, warnings));
            diagBtn.getLabel().setColor(RustwrightTheme.ERR_RED);
        }else if(warnings > 0){
            diagBtn.setText(L10n.text("logicsugar.ts.diag.badge_warn", "{0}W", warnings));
            diagBtn.getLabel().setColor(RustwrightTheme.WARN_AMBER);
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
        cb.onBeforeOpenModal();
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
        menu.cont.table(clipRow -> {
            clipRow.defaults().size(126f, 44f).pad(2f);
            clipRow.button(L10n.text("logicsugar.ts.sel.paste", "Paste"), Icon.pasteSmall, Styles.flatBordert, () -> {
                menu.hide();
                cb.onPasteClipboard();
            });
            clipRow.button(L10n.text("logicsugar.ts.sel.all", "Select All"), Icon.listSmall, Styles.flatBordert, () -> {
                menu.hide();
                cb.onSelectAll();
            });
        }).pad(2f).row();
        menu.cont.table(RustwrightTheme.roundRect(RustwrightTheme.BG_PILL, RustwrightTheme.BORDER_CARD, 8, 1f), sp -> {
            sp.left().margin(4f, 10f, 4f, 10f);
            Label title = new Label(L10n.text("logicsugar.ts.lineSpacing", "Line Spacing"), Styles.defaultLabel);
            title.setFontScale(0.88f);
            title.setColor(RustwrightTheme.TEXT_PRIMARY);
            title.setWrap(false);
            sp.add(title).left().growX().padRight(6f);
            Label valLbl = new Label(cb.getLineSpacingPercent() + "%", Styles.defaultLabel);
            valLbl.setColor(RustwrightTheme.ACCENT_BLUE);
            valLbl.setWrap(false);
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
        CodeTextArea.buildBlockGuideColorRow(menu.cont, true);
        menu.addCloseButton();
        menu.show();
    }
}

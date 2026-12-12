package logicsugar.assist.autocomplete;

import arc.Core;
import arc.graphics.Color;
import arc.input.KeyCode;
import arc.math.geom.Vec2;
import arc.scene.Element;
import arc.scene.event.InputEvent;
import arc.scene.event.InputListener;
import arc.scene.ui.Label;
import arc.scene.ui.ScrollPane;
import arc.scene.ui.TextField;
import arc.scene.ui.layout.Scl;
import arc.scene.ui.layout.Table;
import arc.struct.Seq;
import arc.util.Align;
import mindustry.graphics.Pal;
import mindustry.logic.LCanvas;
import mindustry.logic.LStatement;
import mindustry.logic.SugarCanvas;
import mindustry.ui.Styles;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * VSCode-style autocomplete popup overlay attached to {@link SugarCanvas}.
 *
 * <p>Uses only public Arc/Mindustry APIs ({@link Core#scene}, {@link TextField}, {@link Table},
 * {@link ScrollPane}, {@link InputListener}) so it stays 100% compatible with LogicSugar's
 * cross-classloader constraints and multiplayer vanilla mlog baseline.</p>
 *
 * <p>Key interaction design:
 * <ul>
 *   <li>A scene-level capture listener intercepts Up/Down/Enter/Tab/Escape while the popup is
 *       visible and calls {@link InputEvent#stop()} so Arc does not bubble the key to the
 *       TextField or close the parent LogicDialog.</li>
 *   <li>Mouse clicks commit immediately in {@code touchDown} (not {@code clicked}/{@code touchUp})
 *       and restore keyboard focus to the target field, preventing {@code ExprStatement} and
 *       {@code ExpressionEditor} from collapsing the TextField back to a Label on blur.</li>
 * </ul>
 */
public final class AutocompleteController{
    public static final String settingEnabled = "logicsugar.autocomplete";
    public static final String settingAcceptEnter = "logicsugar.autocompleteAcceptEnter";

    public static boolean isAcceptEnterEnabled(){
        try{
            return Core.settings == null || Core.settings.getBool(settingAcceptEnter, true);
        }catch(Throwable ignored){
            return true;
        }
    }
    /** Assigned to {@code TextField.userObject} on ExprStatement / ExpressionEditor inputs. */
    public static final Object EXPR_FIELD_MARKER = new Object();
    /** Optional marker for pure numeric fields that should suppress symbol autocomplete. */
    public static final Object NO_AUTOCOMPLETE_MARKER = new Object();

    private static final float POPUP_WIDTH = 280f;
    private static final float POPUP_MAX_HEIGHT = 210f;
    private static final float ROW_HEIGHT = 28f;

    /** Field whose blur check should be suppressed for the current click frame. */
    private static TextField holdingField;
    private static long holdingUntilFrame;

    private final ProgramSymbolIndex symbolIndex = new ProgramSymbolIndex();
    private final Vec2 anchor = new Vec2();
    private final Vec2 paneMin = new Vec2();
    private final Vec2 paneMax = new Vec2();

    private Table popup;
    private ScrollPane scrollPane;
    private Table listTable;
    private InputListener captureListener;
    private boolean listenerInstalled;

    private TextField activeField;
    private String lastText;
    private int lastCaret = -1;
    private int lastStructureSig = Integer.MIN_VALUE;
    private boolean dismissedForSnapshot;

    private List<CompletionItem> items = Collections.emptyList();
    private int selectedIndex;

    /** True when the popup is actively committing a mouse selection for {@code field}. */
    public static boolean isHolding(TextField field){
        if(field == null || holdingField != field) return false;
        long frame = Core.graphics == null ? 0L : Core.graphics.getFrameId();
        if(frame > holdingUntilFrame){
            holdingField = null;
            return false;
        }
        return true;
    }

    private static void holdFocus(TextField field){
        holdingField = field;
        long frame = Core.graphics == null ? 0L : Core.graphics.getFrameId();
        holdingUntilFrame = frame + 2L;
    }

    /** Called once per frame from {@link SugarCanvas} update loop. */
    public void cleanup(){
        hide(true);
    }

    public void update(SugarCanvas canvas){
        if(!Core.settings.getBool(settingEnabled, true)){
            hide(true);
            return;
        }
        Element focus = Core.scene == null ? null : Core.scene.getKeyboardFocus();
        if(!(focus instanceof TextField field) || !canShow(canvas, field)){
            // If we are mid-click on the popup, keep it alive for this frame
            if(activeField != null && isHolding(activeField)){
                return;
            }
            hide(canvas == null || Core.scene == null || canvas.getScene() != Core.scene);
            return;
        }
        if(field.userObject == NO_AUTOCOMPLETE_MARKER){
            hide(false);
            return;
        }

        ensureListener();

        String text = field.getText();
        int caret = field.getCursorPosition();
        boolean fieldChanged = field != activeField;
        boolean inputChanged = fieldChanged || !text.equals(lastText) || caret != lastCaret;

        if(inputChanged){
            activeField = field;
            lastText = text;
            lastCaret = caret;
            dismissedForSnapshot = false;
            refreshCandidates(canvas, field, text, caret, false);
        }

        if(popup != null && popup.visible){
            positionPopup(field, canvas.pane);
            popup.toFront();
        }
    }

    private void refreshCandidates(SugarCanvas canvas, TextField field, String text, int caret, boolean forced){
        if(dismissedForSnapshot && !forced){
            hide(false);
            return;
        }
        boolean exprMode = field.userObject == EXPR_FIELD_MARKER;
        CaretContext ctx = CaretContext.analyze(text, caret, exprMode, forced);
        if(ctx.mode == CaretContext.Mode.NONE){
            hide(false);
            return;
        }

        ensureIndexFresh(canvas);
        int stmtIdx = findStatementIndex(canvas, field);
        List<CompletionItem> next = CompletionEngine.complete(
            ctx, symbolIndex, stmtIdx, canvas.isPrivileged(), exprMode);

        if(next.isEmpty()){
            hide(false);
            return;
        }

        items = next;
        selectedIndex = 0;
        rebuildPopupRows();
        showPopup(field, canvas.pane);
    }

    private void ensureIndexFresh(SugarCanvas canvas){
        if(canvas == null || canvas.statements == null) return;
        Seq<Element> children = canvas.statements.getChildren();
        int sig = children.size * 31 + System.identityHashCode(canvas.activeExecutor);
        for(int i = 0; i < children.size; i++){
            Element child = children.get(i);
            if(child instanceof LCanvas.StatementElem elem){
                sig = 31 * sig + System.identityHashCode(elem.st);
            }
        }
        if(sig == lastStructureSig) return;
        lastStructureSig = sig;

        List<LStatement> stmts = new ArrayList<>(children.size);
        for(int i = 0; i < children.size; i++){
            Element child = children.get(i);
            if(child instanceof LCanvas.StatementElem elem && elem.st != null){
                stmts.add(elem.st);
            }
        }
        symbolIndex.rebuild(stmts, canvas.activeExecutor);
    }

    private static int findStatementIndex(SugarCanvas canvas, TextField field){
        if(canvas == null || canvas.statements == null) return -1;
        Element current = field;
        LCanvas.StatementElem owner = null;
        while(current != null && current != canvas){
            if(current instanceof LCanvas.StatementElem elem){
                owner = elem;
                break;
            }
            current = current.parent;
        }
        if(owner == null) return -1;
        return canvas.statements.getChildren().indexOf(owner, true);
    }

    private void ensurePopup(){
        if(popup != null) return;
        listTable = new Table();
        listTable.top().left();
        scrollPane = new ScrollPane(listTable, Styles.noBarPane);
        scrollPane.setScrollingDisabled(true, false);
        scrollPane.setFadeScrollBars(false);

        popup = new Table(Styles.black8);
        popup.top().left();
        popup.add(scrollPane).width(POPUP_WIDTH).maxHeight(POPUP_MAX_HEIGHT).growX();
        popup.visible = false;
    }

    private void rebuildPopupRows(){
        ensurePopup();
        listTable.clearChildren();

        for(int i = 0; i < items.size(); i++){
            final int rowIdx = i;
            final CompletionItem item = items.get(i);
            Table row = new Table(i == selectedIndex ? Styles.black6 : Styles.none);
            row.left().margin(2f, 6f, 2f, 6f);

            Label badge = new Label("[" + item.kind.badge + "]", Styles.outlineLabel);
            badge.setFontScale(0.7f);
            badge.setColor(colorFor(item.kind));
            row.add(badge).padRight(6f).left();

            Label title = new Label(item.label, Styles.outlineLabel);
            title.setFontScale(0.82f);
            title.setColor(i == selectedIndex ? Pal.accent : Color.white);
            title.setEllipsis(true);
            row.add(title).growX().minWidth(0f).left();

            if(!item.detail.isEmpty()){
                Label detail = new Label(item.detail, Styles.outlineLabel);
                detail.setFontScale(0.7f);
                detail.setColor(Color.lightGray);
                detail.setAlignment(Align.right);
                row.add(detail).padLeft(8f).right();
            }

            row.addListener(new InputListener(){
                @Override
                public boolean touchDown(InputEvent event, float x, float y, int pointer, KeyCode button){
                    if(activeField != null){
                        holdFocus(activeField);
                        selectedIndex = rowIdx;
                        acceptSelected();
                    }
                    event.stop();
                    return true;
                }
            });

            listTable.add(row).width(POPUP_WIDTH).height(ROW_HEIGHT).growX().row();
        }
        listTable.pack();
        popup.pack();
        syncScrollToSelection();
    }

    private void syncScrollToSelection(){
        if(scrollPane == null || items.isEmpty()) return;
        float rowH = Scl.scl(ROW_HEIGHT);
        float maxH = Scl.scl(POPUP_MAX_HEIGHT);
        float top = selectedIndex * rowH;
        float bottom = top + rowH;
        float viewTop = scrollPane.getScrollY();
        float viewHeight = Math.min(maxH, items.size() * rowH);
        if(top < viewTop){
            scrollPane.setScrollY(top);
        }else if(bottom > viewTop + viewHeight){
            scrollPane.setScrollY(bottom - viewHeight);
        }
    }

    private void showPopup(TextField field, ScrollPane pane){
        ensurePopup();
        if(popup.parent != Core.scene.root){
            if(popup.parent != null) popup.remove();
            Core.scene.root.addChild(popup);
        }
        popup.visible = true;
        positionPopup(field, pane);
        popup.toFront();
    }

    private void positionPopup(TextField field, ScrollPane pane){
        if(popup == null || field == null) return;
        popup.pack();
        float screenW = Core.scene != null ? Core.scene.getWidth() : (Core.graphics == null ? 1920f : Core.graphics.getWidth());
        float screenH = Core.scene != null ? Core.scene.getHeight() : (Core.graphics == null ? 1080f : Core.graphics.getHeight());
        float popupW = Math.min(screenW - Scl.scl(8f), Math.max(Scl.scl(POPUP_WIDTH), popup.getPrefWidth()));
        float maxH = Scl.scl(POPUP_MAX_HEIGHT);
        float rowH = Scl.scl(ROW_HEIGHT);
        float padV = popup.getBackground() != null
            ? (popup.getBackground().getTopHeight() + popup.getBackground().getBottomHeight()) : Scl.scl(8f);
        float popupH = Math.min(maxH, Math.max(rowH, items.size() * rowH)) + padV + Scl.scl(4f);
        popup.setSize(popupW, popupH);
        popup.validate();

        field.localToStageCoordinates(anchor.set(0f, 0f));
        float x = anchor.x;
        float y = anchor.y - popupH - Scl.scl(2f);

        float minY = Scl.scl(4f);
        if(pane != null){
            pane.localToStageCoordinates(paneMin.set(0f, 0f));
            pane.localToStageCoordinates(paneMax.set(pane.getWidth(), pane.getHeight()));
            minY = Math.max(minY, paneMin.y);
        }
        // Flip above field when space below is insufficient, clamped to top edge
        if(y < minY){
            y = Math.min(screenH - popupH - Scl.scl(4f), anchor.y + field.getHeight() + Scl.scl(2f));
        }
        if(y < Scl.scl(4f)) y = Scl.scl(4f);
        if(x + popupW > screenW - Scl.scl(4f)){
            x = Math.max(Scl.scl(4f), screenW - popupW - Scl.scl(4f));
        }
        popup.setPosition(x, y);
    }

    private void acceptSelected(){
        if(activeField == null || items.isEmpty()) return;
        int idx = Math.max(0, Math.min(selectedIndex, items.size() - 1));
        CompletionItem chosen = items.get(idx);
        TextField target = activeField;
        String current = target.getText();
        int caret = target.getCursorPosition();
        CompletionItem.ApplyResult applied = chosen.apply(current, caret);

        holdFocus(target);
        target.setText(applied.text);
        target.setCursorPosition(applied.caret);
        target.change();
        if(Core.scene != null){
            Core.scene.setKeyboardFocus(target);
            Core.scene.setScrollFocus(target);
        }
        lastText = applied.text;
        lastCaret = applied.caret;
        dismissedForSnapshot = true;
        hide(false);
    }

    private void ensureListener(){
        if(listenerInstalled || Core.scene == null) return;
        listenerInstalled = true;
        captureListener = new InputListener(){
            @Override
            public boolean keyDown(InputEvent event, KeyCode keycode){
                if(popup == null || !popup.visible || activeField == null) return false;
                if(Core.scene.getKeyboardFocus() != activeField) return false;

                if(keycode == KeyCode.down){
                    if(!items.isEmpty()){
                        selectedIndex = (selectedIndex + 1) % items.size();
                        rebuildPopupRows();
                    }
                    event.stop();
                    return true;
                }
                if(keycode == KeyCode.up){
                    if(!items.isEmpty()){
                        selectedIndex = (selectedIndex - 1 + items.size()) % items.size();
                        rebuildPopupRows();
                    }
                    event.stop();
                    return true;
                }
                if(keycode == KeyCode.tab){
                    acceptSelected();
                    event.stop();
                    return true;
                }
                if(keycode == KeyCode.enter){
                    if(isAcceptEnterEnabled()){
                        acceptSelected();
                        event.stop();
                        return true;
                    }
                    dismissedForSnapshot = true;
                    hide(false);
                    return false;
                }
                if(keycode == KeyCode.escape){
                    dismissedForSnapshot = true;
                    hide(false);
                    event.stop();
                    return true;
                }
                return false;
            }
        };
        Core.scene.addCaptureListener(captureListener);
    }

    private void hide(boolean detach){
        if(popup != null){
            popup.visible = false;
            if(detach && popup.parent != null) popup.remove();
        }
        items = Collections.emptyList();
        selectedIndex = 0;
        if(detach){
            activeField = null;
            lastText = null;
            lastCaret = -1;
            if(listenerInstalled && captureListener != null && Core.scene != null){
                Core.scene.removeCaptureListener(captureListener);
                listenerInstalled = false;
            }
        }
    }

    private static boolean canShow(SugarCanvas canvas, TextField field){
        if(canvas == null || Core.scene == null || canvas.getScene() != Core.scene
            || !canvas.visible || !field.visible || field.getScene() != Core.scene
            || canvas.pane == null || !canvas.pane.visible) return false;
        for(Element current = field; current != null && current != canvas; current = current.parent){
            if(!current.visible) return false;
        }
        for(Element current = field; current != null; current = current.parent){
            if(current == canvas) return true;
        }
        return false;
    }

    static Color colorFor(CompletionItem.Kind kind){
        switch(kind){
            case PARAM: return Color.valueOf("ffb45c");
            case VAR: return Color.valueOf("66c2ff");
            case DATA: return Color.valueOf("79d98b");
            case MEMBER:
            case METHOD: return Color.valueOf("d58cff");
            case SENSOR: return Color.valueOf("ffe066");
            case POSTFIX: return Color.valueOf("ff7f91");
            case FUNC: return Color.valueOf("ff9e64");
            case CONSTANT: return Color.valueOf("7dcfff");
            default: return Color.lightGray;
        }
    }
}

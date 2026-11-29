package logicsugar.assist.tutorial;

import arc.Core;
import arc.graphics.Color;
import arc.scene.actions.Actions;
import arc.scene.event.Touchable;
import arc.scene.ui.Label;
import arc.scene.ui.layout.Scl;
import arc.scene.ui.layout.Table;
import arc.util.Align;
import logicsugar.assist.L10n;
import mindustry.gen.Icon;
import mindustry.gen.Tex;
import mindustry.graphics.Pal;
import mindustry.ui.Styles;

/**
 * 非模态、非阻塞顶部悬浮提示横幅，挂在 {@code Core.scene.root} 顶部居中。
 *
 * <p>外层容器使用 {@link Touchable#childrenOnly}，不拦截横幅外围点击，且绝不抢占
 * {@code TextField} 键盘焦点；同时只展示一条，新提示自动替换旧提示，约 10 秒后自动淡出移除。</p>
 */
public final class FirstAddHintBar{
    private static final float MAX_BAR_WIDTH = 620f;
    private static final float MIN_BAR_WIDTH = 260f;
    private static final float DISPLAY_SECONDS = 10f;
    private static final float FADE_IN_SECONDS = 0.2f;
    private static final float FADE_OUT_SECONDS = 0.4f;

    private static Table currentBar;

    private FirstAddHintBar(){
    }

    /** 展示首次添加某类高级积木时的轻提示。 */
    public static void show(String topicId, TutorialCatalog.GuideEntry entry){
        if(Core.scene == null || Core.scene.root == null) return;
        TutorialCatalog.GuideEntry resolved = entry != null ? entry : TutorialCatalog.resolveByTopic(topicId);
        String hintKey = topicId == null ? null : TutorialCatalog.firstAddHintKey(topicId);
        String message = hintKey != null
            ? L10n.text(hintKey, fallbackHint(topicId))
            : fallbackHint(topicId);
        showBanner(message, resolved, Pal.accent);
    }

    /** 展示防呆检查器产出的非阻塞轻提示。 */
    public static void showGuard(PreconditionGuard.Notice notice){
        if(notice == null || Core.scene == null || Core.scene.root == null) return;
        String fallback = fallbackGuard(notice);
        String message = notice.bundleKey != null
            ? L10n.text(notice.bundleKey, fallback, notice.targetName)
            : fallback;
        TutorialCatalog.GuideEntry entry = TutorialCatalog.resolveByTopic(notice.topicId);
        showBanner(message, entry, Pal.remove);
    }

    /** 立即关闭当前显示的横幅（无横幅或无 scene 时静默返回）。 */
    public static void dismiss(){
        if(currentBar != null){
            Table bar = currentBar;
            currentBar = null;
            bar.clearActions();
            bar.remove();
        }
    }

    private static void showBanner(String message, TutorialCatalog.GuideEntry entry, Color accentColor){
        if(message == null || message.isEmpty()) return;
        if(Core.scene == null || Core.scene.root == null) return;

        dismiss();

        float screenDesignWidth = screenDesignWidth();
        float barWidth = Math.min(MAX_BAR_WIDTH, Math.max(MIN_BAR_WIDTH, screenDesignWidth - 40f));
        float textWidth = Math.max(160f, barWidth - 36f);

        Table root = new Table();
        root.setFillParent(true);
        root.top();
        root.touchable = Touchable.childrenOnly;

        Table card = new Table(Styles.black8);
        card.touchable = Touchable.enabled;
        card.margin(10f, 14f, 10f, 14f);

        // 左侧色条区分首次提示（Pal.accent）与防呆提醒（Pal.remove）
        card.image(Tex.whiteui, accentColor).width(4f).growY().padRight(10f);

        card.table(body -> {
            body.left();

            Label label = new Label(message, Styles.outlineLabel);
            label.setWrap(true);
            label.setAlignment(Align.left);
            label.setColor(Color.white);
            body.add(label).width(textWidth).left().row();

            body.table(actions -> {
                actions.right();
                if(entry != null){
                    String openLabel = L10n.text("logicsugar.tutorial.firstAdd.openGuide", "Quick Guide");
                    actions.button(openLabel, Icon.book, Styles.flatt, () -> {
                        dismiss();
                        QuickRefDrawer.showDialog(entry, null);
                    }).height(36f).padRight(8f).padTop(6f);
                }
                String dismissLabel = L10n.text("logicsugar.tutorial.firstAdd.dismiss", "Got it");
                actions.button(dismissLabel, Icon.cancel, Styles.flatt, FirstAddHintBar::dismiss)
                    .height(36f).padTop(6f);
            }).growX().right();
        }).growX().left();

        root.add(card).width(barWidth).padTop(16f);

        currentBar = root;
        Core.scene.root.addChild(root);
        root.toFront();

        root.actions(Actions.sequence(
            Actions.alpha(0f),
            Actions.fadeIn(FADE_IN_SECONDS),
            Actions.delay(DISPLAY_SECONDS),
            Actions.fadeOut(FADE_OUT_SECONDS),
            Actions.run(() -> {
                if(currentBar == root) currentBar = null;
            }),
            Actions.remove()
        ));
    }

    private static float screenDesignWidth(){
        if(Core.graphics == null) return MAX_BAR_WIDTH + 40f;
        float scale = Scl.scl(1f);
        return Core.graphics.getWidth() / (scale > 0f ? scale : 1f);
    }

    private static String fallbackHint(String topicId){
        if(topicId == null || topicId.isEmpty()){
            return "Tip: Open the Quick Guide to see usage examples and pitfalls.";
        }
        return "Tip (" + topicId + "): Open the Quick Guide to see usage examples and pitfalls.";
    }

    private static String fallbackGuard(PreconditionGuard.Notice notice){
        if("map".equals(notice.topicId)){
            return "Map '" + notice.targetName + "' is used without calling map_clear(" + notice.targetName + ") first.";
        }
        if("uset".equals(notice.topicId)){
            return "Set '" + notice.targetName + "' is used without calling set_clear(" + notice.targetName + ") first.";
        }
        if("chain".equals(notice.topicId)){
            return "Chain '" + notice.targetName + "' is used without calling chain_init(" + notice.targetName + ") first.";
        }
        return "Initialize '" + notice.targetName + "' before using it.";
    }
}

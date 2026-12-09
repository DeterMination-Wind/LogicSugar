package logicsugar.assist.tutorial;

import arc.Core;
import mindustry.logic.LStatement;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 首次添加轻提示与防呆提醒的状态管理入口。
 *
 * <p>在无头自测环境（{@code Core.settings == null} 或 {@code Core.scene == null}）下安全降级：
 * 已读状态退回到进程内 {@link #memorySeen}，UI 展示静默跳过，纯逻辑判定完全可测。</p>
 */
public final class TutorialHints{
    public static final String settingEnabled = "logicsugar.tutorialHints";
    public static final String seenPrefix = "logicsugar.tutorial.seen.";
    public static final String[] firstAddTopics = {"expr", "map", "uset", "chain", "span", "unit", "unitpool", "flaglayout"};

    /** 无头环境（Core.settings == null）的已读状态回退集合。 */
    private static final Set<String> memorySeen = new HashSet<>();
    /** 同一次编辑器会话内的防呆提示去重键（topicId + ":" + targetName）。 */
    private static final Set<String> shownGuards = new HashSet<>();

    private TutorialHints(){
    }

    /** 教学提示开关（默认开启）。 */
    public static boolean enabled(){
        if(Core.settings == null) return true;
        try{
            return Core.settings.getBool(settingEnabled, true);
        }catch(Throwable ignored){
            return true;
        }
    }

    /** 指定主题是否已经展示过首次添加提示。 */
    public static boolean hasSeen(String topicId){
        if(topicId == null || topicId.isEmpty()) return true;
        if(Core.settings == null){
            return memorySeen.contains(topicId);
        }
        try{
            return Core.settings.getBool(seenPrefix + topicId, false);
        }catch(Throwable ignored){
            return memorySeen.contains(topicId);
        }
    }

    /** 将指定主题标记为已读。 */
    public static void markSeen(String topicId){
        if(topicId == null || topicId.isEmpty()) return;
        memorySeen.add(topicId);
        if(Core.settings != null){
            try{
                Core.settings.put(seenPrefix + topicId, true);
            }catch(Throwable ignored){
                // 无头环境静默忽略持久化
            }
        }
    }

    /** 重置全部首次添加已读状态与会话级防呆去重记录。 */
    public static void resetAll(){
        memorySeen.clear();
        shownGuards.clear();
        if(Core.settings != null){
            for(String topic : firstAddTopics){
                try{
                    Core.settings.put(seenPrefix + topic, false);
                }catch(Throwable ignored){
                    // 无头环境静默忽略
                }
            }
        }
    }

    /** 仅重置当前编辑器会话的防呆去重记录（例如重新打开逻辑编辑器时调用）。 */
    public static void resetSessionGuards(){
        shownGuards.clear();
    }

    /** 判断添加该语句时是否应弹出首次添加轻提示。 */
    public static boolean shouldShowFirstAdd(LStatement statement){
        if(statement == null || !enabled()) return false;
        String topic = TutorialCatalog.firstAddTopic(statement);
        return topic != null && !topic.isEmpty() && !hasSeen(topic);
    }

    /**
     * 语句被添加到画布后调用：若命中未读首次添加主题，则标记已读并在有 UI 场景时展示顶部轻提示。
     */
    public static boolean onStatementAdded(LStatement statement){
        if(!shouldShowFirstAdd(statement)) return false;
        String topicId = TutorialCatalog.firstAddTopic(statement);
        if(topicId == null || topicId.isEmpty()) return false;
        markSeen(topicId);
        if(Core.scene != null){
            FirstAddHintBar.show(topicId, TutorialCatalog.resolveByTopic(topicId));
        }
        return true;
    }

    /**
     * 对当前语句列表运行防呆检查；若存在尚未在本次会话提示过的问题且教学提示已开启，
     * 展示一条非阻塞顶部轻提示并对 {@code topicId + targetName} 去重。
     */
    public static void showGuardToastIfNeeded(Iterable<LStatement> statements){
        if(statements == null || !enabled()) return;
        List<PreconditionGuard.Notice> notices = PreconditionGuard.check(statements);
        if(notices.isEmpty()) return;

        for(PreconditionGuard.Notice notice : notices){
            if(notice == null) continue;
            String dedupKey = notice.topicId + ":" + notice.targetName;
            if(!shownGuards.add(dedupKey)) continue;
            if(Core.scene != null){
                FirstAddHintBar.showGuard(notice);
            }
            return;
        }
    }
}

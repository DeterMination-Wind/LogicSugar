package logicsugar.assist.ts;

import java.util.HashMap;
import java.util.Map;

/**
 * Concise Chinese glosses displayed to the left of the type tag in {@code TsAutocompletePopup}
 * when the game locale is Chinese ({@code zh_CN} / {@code zh_TW}).
 *
 * <p>Uses only Java 7 / Android API 21 safe collection calls.
 */
public final class TsZhGloss{
    private static final Map<String, String> BY_NAME = new HashMap<>();

    static{
        // Namespaces
        put("ucontrol", "单位控制");
        put("draw", "绘图指令");
        put("control", "方块控制");
        put("ulocate", "单位定位");
        put("Math", "数学函数");
        put("world", "世界指令");

        // ucontrol.* subcommands
        put("approach", "靠近目标");
        put("autoPathfind", "自动寻路");
        put("boost", "推进升空");
        put("build", "建造方块");
        put("flag", "设置标记");
        put("getBlock", "获取方块");
        put("idle", "原地待命");
        put("itemDrop", "卸载物品");
        put("itemTake", "拾取物品");
        put("mine", "挖掘矿物");
        put("move", "移至坐标");
        put("pathfind", "寻路移动");
        put("payDrop", "卸载载荷");
        put("payEnter", "进入载荷");
        put("payTake", "拾取载荷");
        put("stop", "停止动作");
        put("target", "瞄准坐标");
        put("targetp", "瞄准单位");
        put("unbind", "解除绑定");
        put("within", "距离判定");

        // draw.* subcommands
        put("clear", "清空画布");
        put("color", "设置颜色");
        put("col", "打包颜色");
        put("stroke", "设置线宽");
        put("line", "绘制线段");
        put("rect", "实心矩形");
        put("lineRect", "空心矩形");
        put("poly", "正多边形");
        put("linePoly", "空心多边形");
        put("triangle", "三角形");
        put("image", "绘制图标");
        put("translate", "平移画布");
        put("scale", "缩放画布");
        put("rotate", "旋转画布");
        put("reset", "重置变换");

        // control.* subcommands
        put("enabled", "启停开关");
        put("shoot", "瞄准射击");
        put("shootp", "预测射击");
        put("config", "配置方块");

        // ulocate.* subcommands
        put("ore", "查找矿脉");
        put("building", "查找建筑");
        put("spawn", "刷怪点");
        put("damaged", "受损建筑");

        // Math.* functions
        put("sin", "正弦");
        put("cos", "余弦");
        put("tan", "正切");
        put("asin", "反正弦");
        put("acos", "反余弦");
        put("atan", "反正切");
        put("atan2", "方位角");
        put("abs", "绝对值");
        put("floor", "向下取整");
        put("ceil", "向上取整");
        put("round", "四舍五入");
        put("sqrt", "平方根");
        put("log", "自然对数");
        put("log10", "常用对数");
        put("max", "最大值");
        put("min", "最小值");
        put("pow", "幂运算");
        put("random", "随机数");
        put("rand", "随机数");
        put("noise", "柏林噪声");
        put("sign", "符号函数");
        put("angle", "向量角度");
        put("angleDiff", "角度差");
        put("len", "向量长度");

        // Top-level commands & LogicSugar statements
        put("print", "打印文本");
        put("printfmt", "模板打印");
        put("printflush", "输出信息板");
        put("drawflush", "输出显示屏");
        put("read", "读取内存");
        put("write", "写入内存");
        put("sensor", "读取属性");
        put("ubind", "绑定单位");
        put("uradar", "单位雷达");
        put("radar", "炮台雷达");
        put("wait", "等待秒数");
        put("end", "回到开头");
        put("lookup", "查找内容");
        put("packcolor", "打包颜色");
        put("getlink", "获取链接");
        put("printchar", "打印字符");
        put("format", "格式化槽");
        put("localeprint", "本地化打印");
        put("getflag", "读取全局标记");
        put("setflag", "设置全局标记");
        put("unitbind", "认领单位");
        put("unitnext", "下个单位");
        put("unitfor", "遍历单位");
        put("unitfree", "释放单位");
        put("comment", "注释说明");
        put("__raw", "原样糖指令");
        put("__debug", "MDT调试行");

        // Keywords
        put("function", "定义函数");
        put("def", "定义函数");
        put("let", "声明变量");
        put("const", "编译常量");
        put("var", "声明变量");
        put("auto", "自动类型");
        put("int", "整数类型");
        put("double", "浮点类型");
        put("void", "无返回值");
        put("return", "返回结果");
        put("if", "条件分支");
        put("else", "否则分支");
        put("elif", "否则如果");
        put("for", "计数循环");
        put("while", "条件循环");
        put("switch", "多路分支");
        put("match", "模式匹配");
        put("case", "分支项");
        put("default", "默认分支");
        put("break", "跳出循环");
        put("continue", "继续下轮");
        put("pass", "空语句");
        put("true", "逻辑真");
        put("false", "逻辑假");
        put("null", "空值");
        put("True", "逻辑真");
        put("False", "逻辑假");
        put("None", "空值");

        // Common @ built-ins & sensors
        put("@this", "当前处理器");
        put("@thisx", "处理器X");
        put("@thisy", "处理器Y");
        put("@unit", "绑定单位");
        put("@time", "运行毫秒");
        put("@tick", "游戏刻");
        put("@second", "运行秒数");
        put("@minute", "运行分钟");
        put("@counter", "指令指针");
        put("@links", "链接数量");
        put("@mapw", "地图宽度");
        put("@maph", "地图高度");
        put("@ipt", "每刻指令");
        put("@x", "X坐标");
        put("@y", "Y坐标");
        put("@health", "当前血量");
        put("@maxHealth", "最大血量");
        put("@dead", "是否失效");
        put("@shooting", "正在射击");
        put("@boosting", "正在升空");
        put("@flag", "单位标记");
        put("@totalItems", "总物品数");
        put("@firstItem", "首个物品");
        put("@itemCapacity", "物品容量");
        put("@totalLiquids", "总液体量");
        put("@liquidCapacity", "液体容量");
        put("@totalPower", "总电量");
        put("@powerCapacity", "电量容量");
        put("@enabled", "启用状态");
        put("@controlled", "控制状态");
        put("@team", "所属阵营");
        put("@type", "单位类型");
        put("@copper", "铜");
        put("@lead", "铅");
        put("@graphite", "石墨");
        put("@silicon", "硅");
        put("@titanium", "钛");
        put("@thorium", "钍");
        put("@poly", "幻型");
        put("@mega", "巨像");
        put("@flare", "星辉");
        put("@mono", "矿机");
    }

    private TsZhGloss(){}

    private static void put(String key, String zh){
        BY_NAME.put(key, zh);
    }

    /** Returns a concise Chinese gloss for the completion item, or empty string if none. */
    public static String lookup(TsCompletionItem item){
        if(item == null) return "";
        String exact = BY_NAME.get(item.label);
        if(exact != null) return exact;
        if(item.label != null && item.label.startsWith("@")){
            return "内置常量";
        }
        if(item.kind != null){
            switch(item.kind){
                case VAR: return "变量";
                case CONST_VAR: return "常量";
                case PARAM: return "函数参数";
                case FUNC: return "函数";
                case SENSOR: return "属性读取";
                case AT_VAR: return "内置变量";
                case CONSTANT: return "常量";
                case TYPE: return "类型";
                case SNIPPET: return "代码模板";
                case KEYWORD: return "关键字";
                case NAMESPACE: return "命名空间";
                case COMMAND: return "指令";
                case SUBCOMMAND: return "子命令";
                default: return "";
            }
        }
        return "";
    }
}

package logicsugar.assist.ts;

import arc.Core;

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
        put("jump", "条件跳转");
        put("goto", "跳转标签");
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
        put("unitpool", "单位/数值池");
        put("flaglayout", "标记位段布局");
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
        put("@mono", "独影");
        put("@waveNumber", "当前波次");
        put("@waveTime", "下波倒计时");
        put("@wait", "等待状态");
        put("@server", "服务端");
        put("@client", "客户端");
        put("@clientLocale", "客户端语言");
        put("@clientUnit", "玩家单位");
        put("@clientName", "玩家名称");
        put("@clientTeam", "玩家阵营");
        put("@clientMobile", "移动设备");
        put("@ctrlProcessor", "处理器控制");
        put("@ctrlPlayer", "玩家控制");
        put("@ctrlCommand", "指令控制");
        put("@itemCount", "物品总数");
        put("@liquidCount", "液体总数");
        put("@unitCount", "单位总数");
        put("@blockCount", "方块总数");
        put("@solid", "实心方块");
        put("@air", "空气地块");
        put("@derelict", "废墟阵营");
        put("@sharded", "黄队");
        put("@crux", "红队");
        put("@malis", "紫队");
        put("@green", "绿队");
        put("@blue", "蓝队");
        put("@neoplastic", "肿瘤阵营");
        put("@velocityX", "X速度");
        put("@velocityY", "Y速度");
        put("@rotation", "朝向角度");
        put("@speed", "移动速度");
        put("@range", "射程");
        put("@shootX", "瞄准X");
        put("@shootY", "瞄准Y");
        put("@mineX", "采矿X");
        put("@mineY", "采矿Y");
        put("@mining", "正在采矿");
        put("@flying", "正在飞行");
        put("@ammo", "弹药量");
        put("@ammoCapacity", "弹药容量");
        put("@progress", "生产进度");
        put("@timescale", "时间倍率");
        put("@efficiency", "工作效率");
        put("@heat", "热量");
        put("@shield", "护盾值");
        put("@armor", "护甲值");
        put("@size", "方块尺寸");
        put("@config", "方块配置");
        put("@color", "颜色值");
        put("@payloadCount", "载荷数量");
        put("@payloadType", "载荷类型");
        put("@payloadCapacity", "载荷容量");
        put("@powerNetStored", "电网储电");
        put("@powerNetCapacity", "电网容量");
        put("@powerNetIn", "电网发电");
        put("@powerNetOut", "电网耗电");
        put("@controller", "控制者");
        put("@name", "名称");
        put("@id", "内容ID");

        // Additional LAccess sensors (Mindustry v7 / v8 / v160)
        put("@currentAmmoType", "当前弹药类型");
        put("@memoryCapacity", "内存容量");
        put("@cameraX", "相机X");
        put("@cameraY", "相机Y");
        put("@cameraWidth", "相机宽度");
        put("@cameraHeight", "相机高度");
        put("@displayWidth", "显示屏宽度");
        put("@displayHeight", "显示屏高度");
        put("@bufferSize", "文本缓冲大小");
        put("@operations", "绘制队列数");
        put("@buildX", "建造X");
        put("@buildY", "建造Y");
        put("@pingX", "标记X");
        put("@pingY", "标记Y");
        put("@pingText", "标记文本");
        put("@building", "正在建造");
        put("@breaking", "正在拆除");
        put("@totalPayload", "载荷总面积");
        put("@maxUnits", "单位上限");
        put("@selectedBlock", "选中方块");
        put("@selectedRotation", "选中朝向");
        put("@bulletLifetime", "子弹寿命");
        put("@bulletTime", "子弹已存时间");
        put("@shoot", "瞄准射击");
        put("@shootp", "预测射击");

        // Additional GlobalVars built-in constants
        put("@pi", "圆周率π");
        put("@e", "自然常数e");
        put("@degToRad", "角度转弧度");
        put("@radToDeg", "弧度转角度");
        put("@clientMusicPlaying", "正在播放音乐");
        put("@clientCurrentMusic", "当前播放音乐");
        put("@unitCap", "单位上限");
        put("@teamCount", "阵营总数");
        put("@weatherCount", "天气总数");
        put("@soundCount", "音效总数");
        put("@statusCount", "状态总数");

        // Vanilla items, liquids & units fallback glosses (when Vars.content lookup is unavailable)
        put("@metaglass", "钢化玻璃");
        put("@sand", "沙");
        put("@coal", "煤炭");
        put("@scrap", "废料");
        put("@plastanium", "塑钢");
        put("@phase-fabric", "相织布");
        put("@surge-alloy", "巨浪合金");
        put("@spore-pod", "孢子荚");
        put("@blast-compound", "爆炸混合物");
        put("@pyratite", "硫化物");
        put("@beryllium", "铍");
        put("@tungsten", "钨");
        put("@oxide", "氧化物");
        put("@carbide", "碳化物");
        put("@water", "水");
        put("@slag", "矿渣");
        put("@oil", "石油");
        put("@cryofluid", "冷冻液");
        put("@neoplasm", "肿瘤液");
        put("@arkycite", "芳油");
        put("@gallium", "镓");
        put("@ozone", "臭氧");
        put("@hydrogen", "氢气");
        put("@nitrogen", "氮气");
        put("@cyanogen", "氰气");
        put("@dagger", "尖刀");
        put("@mace", "狼牙");
        put("@fortress", "堡垒");
        put("@scepter", "权杖");
        put("@reign", "帝君");
        put("@nova", "新星");
        put("@pulsar", "脉冲");
        put("@quasar", "耀星");
        put("@vela", "灾星");
        put("@corvus", "死星");
        put("@crawler", "爬虫");
        put("@atrax", "毒蛛");
        put("@spiroct", "血蛭");
        put("@arkyid", "凶蛛");
        put("@toxopid", "天蝎");
        put("@horizon", "天垠");
        put("@zenith", "苍穹");
        put("@antumbra", "昏星");
        put("@eclipse", "日蚀");
        put("@quad", "雷霆");
        put("@oct", "要塞");
        put("@risso", "梭鱼");
        put("@minke", "戟鲸");
        put("@bryde", "鲸鲨");
        put("@sei", "巨鲸");
        put("@omura", "海王");
        put("@retusa", "海螺");
        put("@oxynoe", "海蜗");
        put("@cyerce", "海天使");
        put("@aegires", "海盾");
        put("@navanax", "海神");
        put("@alpha", "阿尔法");
        put("@beta", "贝塔");
        put("@gamma", "伽马");
        put("@stell", "星辉战车");
        put("@locus", "轨迹");
        put("@precept", "戒律");
        put("@vanquish", "征服");
        put("@conquer", "霸主");
        put("@merui", "梅鲁");
        put("@cleroi", "克勒罗");
        put("@anthicus", "安提库斯");
        put("@tecta", "泰克塔");
        put("@collaris", "科拉里斯");
        put("@elude", "幽影");
        put("@avert", "驱逐");
        put("@obviate", "消除");
        put("@quell", "镇压");
        put("@disrupt", "瓦解");
        put("@evoke", "唤起");
        put("@incite", "煽动");
        put("@emanate", "散逸");
    }

    private TsZhGloss(){}

    private static void put(String key, String zh){
        BY_NAME.put(key, zh);
    }

    /** Resolves an @-symbol's display name directly from Mindustry's live Vars.content / Core.bundle. */
    private static String lookupBundleAtName(String atLabel){
        if(atLabel == null || !atLabel.startsWith("@")) return null;
        TsCatalog.ContentEntry ce = TsCatalog.lookupContent(atLabel);
        if(ce != null && ce.localizedName != null && !ce.localizedName.isEmpty()){
            return ce.localizedName;
        }
        try{
            if(Core.bundle != null && atLabel.length() > 1){
                String bare = atLabel.substring(1);
                String[] prefixes = {"unit.", "item.", "liquid.", "block.", "team."};
                for(String p : prefixes){
                    String v = Core.bundle.getOrNull(p + bare + ".name");
                    if(v != null && !v.isEmpty()) return v;
                }
            }
        }catch(Throwable ignored){
        }
        return null;
    }

    /** Returns a concise Chinese gloss for the completion item, or empty string if none. */
    public static String lookup(TsCompletionItem item){
        if(item == null) return "";
        String key = item.label == null ? "" : item.label.trim();
        int paren = key.indexOf('(');
        if(paren > 0) key = key.substring(0, paren);
        // Always prefer Mindustry's active bundle / Vars.content localizedName for @ content & team symbols
        if(key.startsWith("@")){
            String bundleName = lookupBundleAtName(key);
            if(bundleName != null) return bundleName;
        }
        String exact = BY_NAME.get(key);
        if(exact != null) return exact;
        if(!key.startsWith("@")){
            String atGloss = BY_NAME.get("@" + key);
            if(atGloss != null) return atGloss;
            if(item.kind == TsCompletionItem.Kind.SENSOR){
                TsCatalog.ContentEntry ce = TsCatalog.lookupContent(key);
                if(ce != null && !ce.localizedName.isEmpty()){
                    return ce.localizedName;
                }
            }
        }
        if(item.label != null && item.label.startsWith("@")){
            String bare = item.label.substring(1);
            String bareGloss = BY_NAME.get(bare);
            if(bareGloss != null) return bareGloss;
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

    private static final Map<String, String> DETAIL = new HashMap<>();

    static{
        DETAIL.put("idle", "令已绑定单位停止当前动作并原地待命");
        DETAIL.put("stop", "令已绑定单位立即停止移动");
        DETAIL.put("move", "令已绑定单位直线移动至目标坐标 (x, y)");
        DETAIL.put("approach", "令已绑定单位靠近坐标 (x, y) 的 radius 半径内");
        DETAIL.put("pathfind", "使用寻路算法引导单位前往坐标 (x, y)");
        DETAIL.put("autoPathfind", "令单位自动寻路至最近的敌方核心或目标");
        DETAIL.put("boost", "开关单位的推进/飞行模式（enable 非 0 时开启）");
        DETAIL.put("target", "令单位瞄准坐标 (x, y)，shoot 非 0 时开火");
        DETAIL.put("targetp", "令单位瞄准指定单位/建筑，shoot 非 0 时开火");
        DETAIL.put("itemDrop", "向目标建筑卸载最多 amount 个携带物品");
        DETAIL.put("itemTake", "从目标建筑拿取指定类型 item 的物品");
        DETAIL.put("payDrop", "放下单位当前携带的载荷");
        DETAIL.put("payTake", "拾取载荷（takeUnits 非 0 时拾取单位）");
        DETAIL.put("payEnter", "令单位进入所在位置的载荷建筑");
        DETAIL.put("mine", "令单位开采坐标 (x, y) 处的矿石");
        DETAIL.put("flag", "为单位设置自定义数字标记（常用于单位分组）");
        DETAIL.put("build", "令单位在 (x, y) 处按朝向与配置建造方块");
        DETAIL.put("getBlock", "查询坐标 (x, y) 处的方块类型、建筑引用与地板类型");
        DETAIL.put("within", "检测单位是否位于坐标 (x, y) 的 radius 半径内");
        DETAIL.put("unbind", "解除当前处理器对单位的绑定控制");
        DETAIL.put("clear", "用指定 RGB 颜色清空逻辑显示屏");
        DETAIL.put("color", "设置后续绘图指令的前景色 RGBA（0–255）");
        DETAIL.put("col", "使用打包颜色值设置后续绘图前景色");
        DETAIL.put("stroke", "设置线条与空心图形的线宽（像素）");
        DETAIL.put("line", "在 (x, y) 与 (x2, y2) 之间绘制线段");
        DETAIL.put("rect", "绘制左下角在 (x, y)、宽高为 width×height 的实心矩形");
        DETAIL.put("lineRect", "绘制空心矩形边框");
        DETAIL.put("poly", "绘制以 (x, y) 为中心、sides 条边的实心正多边形");
        DETAIL.put("linePoly", "绘制空心正多边形边框");
        DETAIL.put("triangle", "绘制由三个顶点组成的实心三角形");
        DETAIL.put("image", "在 (x, y) 处绘制指定内容图标（如 @copper）");
        DETAIL.put("print", "向文本缓冲区追加字符串或变量值（配合 printflush 输出）");
        DETAIL.put("translate", "平移后续绘图的坐标系原点");
        DETAIL.put("scale", "缩放后续绘图的坐标系比例");
        DETAIL.put("rotate", "旋转后续绘图的坐标系角度");
        DETAIL.put("reset", "重置坐标系变换矩阵为默认状态");
        DETAIL.put("ore", "搜索距离单位最近的指定矿石坐标");
        DETAIL.put("building", "搜索指定分组（如 core/storage）的己方或敌方建筑");
        DETAIL.put("spawn", "搜索最近的敌方刷怪点坐标");
        DETAIL.put("damaged", "搜索距离最近的受损己方建筑");
        DETAIL.put("enabled", "开启或关闭目标建筑的运行状态");
        DETAIL.put("shoot", "令目标炮台瞄准 (x, y) 并控制开火");
        DETAIL.put("shootp", "令目标炮台预判瞄准目标单位并控制开火");
        DETAIL.put("config", "修改目标建筑的配置（如分类器物品、卸载器等）");
        DETAIL.put("printfmt", "按 {变量名} 模板展开并输出文本（编译期零额外开销）");
        DETAIL.put("printflush", "将 print 缓冲区内容刷新到指定信息板（如 message1）");
        DETAIL.put("drawflush", "将绘图缓冲区内容刷新到指定逻辑显示屏（如 display1）");
        DETAIL.put("ubind", "按类型绑定下一台可用单位（如 ubind(@poly)）");
        DETAIL.put("read", "从内存单元/内存库的指定索引槽读取数值");
        DETAIL.put("write", "向内存单元/内存库的指定索引槽写入数值");
        DETAIL.put("sensor", "读取目标建筑或单位的属性（如 @health、@totalItems）");
        DETAIL.put("wait", "暂停处理器执行指定秒数");
        DETAIL.put("end", "立即跳回程序开头重新执行");
        DETAIL.put("jump", "无条件或按条件跳转到指定标签（编译为原版 jump 积木）");
        DETAIL.put("goto", "跳转到指定标签位置，例如 loop: ... goto loop;（零开销原版 jump）");

        // Mindustry Java-source types & members (dual syntax parity)
        put("Unit", "单位类");
        put("Building", "建筑类");
        put("UnitType", "单位类型");
        put("Block", "方块类型");
        put("Item", "物品类型");
        put("Liquid", "液体类型");
        put("Team", "阵营类");
        put("Color", "颜色类");
        put("Content", "内容基类");
        put("Tile", "地块类");
        put("vel", "速度向量");
        put("stack", "物品堆");
        put("mineTile", "采矿地块");
        put("payloads", "载荷列表");
        put("hitSize", "碰撞体积");
        put("aimX", "瞄准X");
        put("aimY", "瞄准Y");
        put("isFlying", "是否飞行");
        put("isShooting", "是否开火");
        put("isBuilding", "是否建造");
        put("isValid", "是否有效");
        put("isDead", "是否死亡");
        put("setFlag", "设标记");
        put("items", "物品模块");
        put("liquids", "液体模块");
        put("power", "电力模块");
        put("block", "方块类型");
        put("tileX", "格坐标X");
        put("tileY", "格坐标Y");
        put("configure", "修改配置");
        put("setColor", "设颜色");
        put("sense", "读取属性");
        put("amount", "数量");
        put("total", "总量");
        put("first", "首个物品");
        put("get", "按项读取");
        put("status", "电力效率");

        DETAIL.put("Unit", "Mindustry 单位对象（源码类），同时支持源码字段/方法与 LAccess 属性");
        DETAIL.put("Building", "Mindustry 建筑对象（源码类），支持 items/liquids/enabled/configure 等");
        DETAIL.put("vel", "速度向量 Vec2：vel.x -> @velocityX，vel.y -> @velocityY（格/秒）");
        DETAIL.put("stack", "携带物品堆 ItemStack：stack.amount -> @totalItems，stack.item -> @firstItem");
        DETAIL.put("mineTile", "当前采矿地块 Tile：mineTile.x -> @mineX，mineTile.y -> @mineY");
        DETAIL.put("payloads", "载荷列表 PayloadSeq：payloads.size -> @payloadCount");
        DETAIL.put("isFlying", "判断单位是否处于飞行状态（零开销脱糖为 sensor @flying）");
        DETAIL.put("isShooting", "判断单位是否正在开火（零开销脱糖为 sensor @shooting）");
        DETAIL.put("isBuilding", "判断单位是否正在建造（零开销脱糖为 sensor @building）");
        DETAIL.put("isValid", "判断单位或建筑是否存活有效（@dead == 0）");
        DETAIL.put("items", "建筑物品模块 ItemModule：支持 items.total()、items.first()、items.get(@copper)");
        DETAIL.put("liquids", "建筑液体模块 LiquidModule：支持 liquids.total()、liquids.get(@water)");
        DETAIL.put("configure", "修改建筑配置（脱糖为 control config）");
        DETAIL.put("setFlag", "设置当前绑定单位的数值标记（脱糖为 ucontrol flag）");
    }

    /** Returns a Chinese detail description for the autocomplete HUD footer when in Chinese locale. */
    public static String detail(TsCompletionItem item){
        if(item == null) return "";
        String key = item.label == null ? "" : item.label.trim();
        int paren = key.indexOf('(');
        if(paren > 0) key = key.substring(0, paren);
        String d = DETAIL.get(key);
        if(d != null) return d;
        if(item.label != null && item.label.startsWith("@")){
            TsCatalog.ContentEntry ce = TsCatalog.lookupContent(item.label);
            if(ce != null && !ce.localizedName.isEmpty()){
                return ce.categoryZh.isEmpty() ? ce.localizedName : (ce.categoryZh + " · " + ce.localizedName);
            }
        }
        String g = lookup(item);
        if(g != null && !g.isEmpty()) return g;
        return item.detail == null ? "" : item.detail;
    }
}

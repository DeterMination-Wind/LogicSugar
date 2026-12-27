package logicsugar.assist.expr;

import arc.*;
import arc.graphics.*;
import arc.input.*;
import arc.math.*;
import arc.scene.*;
import arc.scene.event.*;
import arc.scene.ui.*;
import arc.scene.ui.layout.*;
import arc.util.*;
import mindustry.logic.*;
import mindustry.logic.LExecutor.*;
import mindustry.logic.LStatements.*;
import logicsugar.assist.autocomplete.AutocompleteController;
import mindustry.ui.Styles;

import java.util.*;

/**
 * 表达式语句：在逻辑编辑器中以表达式形式显示，保存时自动展开为 op 链。
 *
 * 折叠态：[dest] = [expr Label 覆盖 TextField，点击 Label 切换编辑]
 * 展开态：op cos _0 a 0 / op mul _0 _0 10 / op add x _0 x
 *
 * 关键设计：
 * - write() 输出 op 链文本，保证保存的代码始终是标准 mlog
 * - copy() 直接复制字段，不走 write→read 序列化（防止复制时展开）
 * - 行号显示由 LogicCanvas 管理，不在此类处理
 */
public class ExprStatement extends LStatement{

    /** This card already owns a wrapped expression and a dedicated error row. */
    public boolean useWrapping(){
        return false;
    }

    /** 目标变量名 */
    public String dest = "result";
    /** 表达式字符串 */
    public String expr = "0";

    /** 上次编译的语句链（用于 fallback、行号计算和调试） */
    public transient List<ExprCompiler.Line> lastOps;

    /** 上次尝试编译的表达式快照（避免未编译成功时每帧重复抛异常） */
    public transient String lastAttemptedExpr = null;

    /** 上次编译的错误消息（null = 无错误）。作为字段保持，避免 build() 重建时丢失错误状态 */
    public transient String lastError = null;

    /** 与结构引导线一致的六色调色板（常量复用，避免每次高亮分配） */
    private static final String[] BRACKET_PALETTE = {
        "#66c2ff", "#ffb45c", "#79d98b", "#d58cff", "#ffe066", "#ff7f91"
    };

    /**
     * 表达式卡的自描述标记：{@code # @ls-expr-card <dest> "<expr>"}，写在卡片展开行的
     * <b>后一行</b>（标记认领紧邻它上面的那一行）。
     *
     * <p>保存文本里的单行卡与普通 {@code set}/{@code op}/{@code read}/{@code write}
     * 积木逐字相同：单行表达式卡（{@code x = 0}、{@code x = a + b}、{@code x = cos(a)}、
     * {@code x = buf[3]}）重开处理器、撤销重做都只能靠猜测。而数组声明本身不是证据——
     * {@code array buf cell1 0 8} 只说明这些 cell 归数组所有，画布上的原版读写积木（默认目标
     * 也正是 {@code cell1}）不能因此被猜成下标卡（2026-10 报告）。标记给了确定证据：它是注释
     * （原版 LParser 直接忽略，可执行流、语句条数与 jump 下标都不受影响），随载体一起保存，
     * 加载时由 {@link ExprTextImport} 把上一行还原成卡片。</p>
     */
    public static final String cardMarkerPrefix = "# @ls-expr-card ";

    /**
     * 多行表达式链（flat op/select 链）的自描述标记：{@code # @ls-expr-card-chain <dest> "<expr>"}。
     * 写在链尾语句之后，加载时由 {@link ExprTextImport#plan} 收作 {@link ExprTextImport.Hint}，
     * 再交给 {@code ExprHook.foldAll} 在链逐行匹配后折回同一张卡（select 链等普通折叠认不出的
     * 形状也能保留原始表达式文本）。与单行卡 marker 区分开，避免被当成“只认领上一行”的标记。
     */
    public static final String chainMarkerPrefix = "# @ls-expr-card-chain ";

    /**
     * 代码视图用的源码形态：一张表达式卡就是一行 {@code dest = expr}，不展开成 op 链。
     * 只供积木 → 代码视图的显示文本（{@code SugarCanvas.saveSourceText()}）使用，不是处理器
     * 产物格式；{@link #write(StringBuilder)} 仍保持展开后的原版 mlog 形态。
     *
     * <p>依赖声明上下文的表达式（数组/矩阵/span 名、{@code const} 名、record/容器等结构变量）
     * 不写成内联源码：代码视图的 TS 脱糖没有这些声明上下文，写成
     * {@code x = buf[3]} 再切回积木会把 memory 错写成别名 {@code buf}。这类卡退回
     * {@link #write(StringBuilder)} 的展开形态（由 {@code ExprHook.sourceText} 进入声明注册表后
     * 编译成正确的物理 {@code read}/{@code write} 行）。其余情况一行写不下的才退回展开形态。</p>
     */
    public void writeSource(StringBuilder out){
        String d = dest == null ? "" : dest.trim();
        String e = expr == null ? "" : expr;
        boolean hasNewline = d.indexOf('\n') >= 0 || d.indexOf('\r') >= 0
            || e.indexOf('\n') >= 0 || e.indexOf('\r') >= 0;
        boolean topLevelSpaceInTarget = (d.indexOf(' ') >= 0 || d.indexOf('\t') >= 0) && d.indexOf('[') < 0;
        if(!d.isEmpty() && !e.isEmpty() && !hasNewline && !topLevelSpaceInTarget
            && !usesDeclarationContext(d) && !usesDeclarationContext(e)){
            out.append(d).append(" = ").append(e);
        }else{
            write(out);
        }
    }

    /** True when an identifier in {@code text} depends on compile-time declaration context. */
    private static boolean usesDeclarationContext(String text){
        if(text == null || text.isEmpty()) return false;
        try{
            for(ExprCompiler.Token tok : ExprCompiler.tokenize(text)){
                if(tok.type != ExprCompiler.TokType.IDENT) continue;
                String name = tok.text;
                if(name == null || name.isEmpty()) continue;
                ArrayRegistry arrays = ArrayRegistry.active();
                if(arrays != null && (arrays.get(name) != null || arrays.getMatrix(name) != null
                    || arrays.span(name) != null)) return true;
                ConstRegistry consts = ConstRegistry.active();
                if(consts != null && consts.contains(name)) return true;
                if(ExprIntrinsics.hasDeclaredKind(name)) return true;
            }
            return false;
        }catch(Exception ignored){
            // Unknown token shape: stay conservative and use the expanded form.
            return true;
        }
    }

    @Override
    public void write(StringBuilder builder){
        List<ExprCompiler.Line> lines;
        try{
            lines = ExprCompiler.compile(dest, expr, functionChecker());
            lastOps = lines;
        }catch(Exception e){
            // 编译失败：有上次成功的链则回退输出（编辑中间态不破坏存档）；
            // 从未成功编译过则阻止保存——静默 fallback 成 op add dest dest 0 会
            // 让错误表达式"编译成功"但语义变成 dest+0（如 foo(a) → x+0）
            lines = lastOps;
            if(lines == null || lines.isEmpty()){
                throw new IllegalArgumentException("Invalid expression '" + expr + "': " + e.getMessage());
            }
        }
        for(int i = 0; i < lines.size(); i++){
            if(i > 0) builder.append("\n");
            ExprCompiler.Line line = lines.get(i);
            if(line instanceof ExprCompiler.ReadLine read){
                builder.append(SpanAccess.renderRead(read.dest, read.a, read.b));
            }else if(line instanceof ExprCompiler.WriteLine write){
                builder.append(SpanAccess.renderWrite(write.value, write.memory, write.address));
            }else{
                builder.append(line.toText());
            }
        }
        // 单行卡片额外写一行自描述标记（注释）：让重开/撤销能把这一行还原成卡片而不是普通
        // 积木。多行卡片由 foldAll 的 >= 2 门槛折回，不需要标记（那会改变语句条数）；单行
        // read/write 同样写标记——数组声明只说明这些 cell 归数组所有，不能说明这一行是下标
        // 访问，声明卡旁边的原版读写积木必须保持原版（2026-10 报告）。
        // write() 恒按 strip 口径编译：emit 构建的越界检查只属于编译产物，糖源码不含它。
        if((ExprHook.keepsCard(lines) || (lines.size() == 1 && lines.get(0) instanceof ExprCompiler.SelectLine)) && dest != null){
            builder.append('\n').append(ExprTextImport.cardMarker(dest, expr));
        }
    }

    /** 编辑期函数名校验：本地 funcdef + 库函数 + 数据子系统 intrinsic（数学函数由 ExprCompiler 内置处理）。 */
    public static ExprCompiler.FunctionChecker functionChecker(){
        Set<String> names = new HashSet<>();
        SugarFunctions.LibraryIndex library = SugarFunctions.library();
        if(library != null) names.addAll(library.functions.keySet());
        // F2: 数据模块的表达式函数名（sum/avg/count/... 以及 record 成员等）在编辑器里合法
        names.addAll(ExprIntrinsics.intrinsicNames());
        names.addAll(logicsugar.assist.data.DataModules.builtinFunctionNames());
        // span 的两个注入函数与编译器同口径：它们会并进本次编译的函数库，
        // 编辑器不能把它们当未定义函数（编辑与提交的行为必须一致）。
        names.addAll(SpanAccess.builtinFunctionNames());
        names.add(ContainerIntrinsics.BUILTIN_SAFE_READ);
        SugarCanvas canvas = SugarCanvas.current();
        if(canvas != null && canvas.statements != null){
            for(arc.scene.Element child : canvas.statements.getChildren()){
                if(child instanceof LCanvas.StatementElem elem
                    && elem.st instanceof SugarStatements.FuncDefStatement def){
                    names.add(def.name);
                }
            }
        }
        return names::contains;
    }

    @Override
    public void build(Table table){
        // 重新验证：lastError 不为 null 时，expr 可能已被外部修正（如 foldAll），需重新编译检查
        if(lastError != null){
            try{
                ExprCompiler.compile(dest, expr, functionChecker());
                lastError = null;
            }catch(Exception e){
                lastError = e.getMessage();
            }
        }

        // 初始化 lastOps：手动添加的 Expr 可能还没有编译过
        if(lastOps == null){
            try{
                lastOps = ExprCompiler.compile(dest, expr, functionChecker());
            }catch(Exception e){
                lastError = e.getMessage();
            }
        }

        table.left();
        // dest 字段
        field(table, dest, str -> dest = str);
        table.add(" = ");

        // 表达式显示：Label（高亮 + 自动换行）与 TextField（编辑）切换
        // Label 复用 Styles.nodeField 的背景，保证非编辑态也有白色横杠
        Label exprLabel = new Label("");
        Label.LabelStyle labelStyle = new Label.LabelStyle(exprLabel.getStyle());
        if(Styles.nodeField.background != null){
            labelStyle.background = Styles.nodeField.background;
        }
        exprLabel.setStyle(labelStyle);
        exprLabel.setWrap(true);
        exprLabel.setAlignment(Align.left);
        exprLabel.touchable = Touchable.enabled;

        // 错误信息 Label：显示在表达式下方，仅错误时可见
        Label errorLabel = new Label("");
        errorLabel.setStyle(new Label.LabelStyle(Styles.outlineLabel));
        errorLabel.setColor(Color.scarlet);
        errorLabel.setWrap(true);
        errorLabel.setAlignment(Align.left);
        errorLabel.visible = false;

        // 更新 Label 的高亮文本与错误提示
        // 不调用 pack()——pack() 会把宽度设为 getPrefWidth()，而 setWrap(true) 时
        // getPrefWidth() 返回 0，导致 Label 宽度为 0 无法接收点击。 setText() 已触发
        // invalidateHierarchy()，Stack 的 layout() 会用正确宽度重新布局。
        Runnable updateLabel = () -> {
            if(lastError != null){
                exprLabel.setColor(Color.scarlet);
                // 只转义 `[`（Arc 把 `[[` 渲染成一个 `[`）；`]` 是普通字符，转义成 `]]`
                // 会在界面上多显示一个 `]`
                String safe = lastError.replace("[", "[[");
                errorLabel.setText("[#ff5555]" + safe);
                errorLabel.visible = true;
            }else{
                exprLabel.setColor(Color.white);
                errorLabel.visible = false;
            }
            if(exprLabel.visible){
                exprLabel.setText(ExprStatement.highlight(expr));
            }
        };
        updateLabel.run();

        TextField exprField = new TextField(expr);
        exprField.userObject = AutocompleteController.EXPR_FIELD_MARKER;
        exprField.setStyle(Styles.nodeField);
        exprField.setMessageText("expr");
        // 允许所有字符（含空格、运算符），不走 LStatement.field() 的 sanitize
        exprField.setFilter((f, c) -> true);
        exprField.setMaxLength(0);
        exprField.changed(() -> {
            expr = exprField.getText();
            lastAttemptedExpr = expr;
            try{
                lastOps = ExprCompiler.compile(dest, expr, functionChecker());
                lastError = null;
            }catch(Exception e){
                // 输入中的语法错误，保留旧 lastOps，记录错误消息
                lastError = e.getMessage();
            }
            // 编辑中实时更新错误提示
            updateLabel.run();
        });

        // Stack 叠放 Label 和 TextField，占同一空间
        // 覆盖 getPrefWidth() 返回 0，让外层 cell 不被 Stack 的 prefWidth 撑开
        arc.scene.ui.layout.Stack stack = new arc.scene.ui.layout.Stack(){
            @Override
            public float getPrefWidth(){ return 0; }
        };
        stack.add(exprLabel);
        stack.add(exprField);
        table.add(stack).growX().padLeft(4f).fillX();
        // TextField 默认隐藏：不参与 Stack 高度计算，Label 换行高度自然撑开 Stack
        exprField.visible = false;
        exprField.touchable = Touchable.disabled;

        // 错误信息行：占满整行（合并上方 3 列），visible=false 时不占高度
        table.row();
        table.add(errorLabel).growX().padLeft(4f).padTop(2f).colspan(3);

        // 点击 Label → 编辑表达式
        // 移动端：直接弹出原生输入对话框（TextField 被隐藏，其 touchDown 不会触发，
        //         导致 setOnscreenKeyboardVisible 不被调用，焦点立即丢失）
        // 桌面端：切换 Label/TextField 可见性，设置焦点进行内联编辑
        exprLabel.addListener(new InputListener(){
            @Override
            public boolean touchDown(InputEvent event, float x, float y, int pointer, KeyCode button){
                if(Core.app.isMobile() && !Core.input.useKeyboard()){
                    if(logicsugar.assist.autocomplete.MobileBlockFieldDialog.isEnabled()){
                        exprField.setText(expr == null ? "" : expr);
                        logicsugar.assist.autocomplete.MobileBlockFieldDialog.openForField(exprField);
                        event.stop();
                        return true;
                    }
                    Input.TextInput input = new Input.TextInput();
                    input.text = expr;
                    input.accepted = text -> {
                        expr = text;
                        exprField.setText(text);
                        exprField.change();
                    };
                    Core.input.getTextInput(input);
                    event.stop();
                    return true;
                }
                exprField.setText(expr);
                exprField.setCursorPosition(expr == null ? 0 : expr.length());
                exprLabel.visible = false;
                exprLabel.touchable = Touchable.disabled;
                exprField.visible = true;
                exprField.touchable = Touchable.enabled;
                Core.scene.setKeyboardFocus(exprField);
                Core.scene.setScrollFocus(exprField);
                event.stop();
                return true;
            }
        });

        // 失焦检测：TextField 失焦时切回 Label 显示
        final boolean[] wasFocused = {false};
        exprField.update(() -> {
            boolean focused = Core.scene.getKeyboardFocus() == exprField
                || AutocompleteController.isHolding(exprField);
            if(wasFocused[0] && !focused){
                exprField.visible = false;
                exprField.touchable = Touchable.disabled;
                exprLabel.visible = true;
                exprLabel.touchable = Touchable.enabled;
                updateLabel.run();
            }
            wasFocused[0] = focused;
        });
    }

    /** 把表达式转为带颜色标记的富文本，用于 Label 高亮显示。
     *  复用 ExprCompiler.tokenize 分类着色，用 token.start 保留原始空白；括号按配对、嵌套深度和同层兄弟循环着色：
     *  - 数字：金色
     *  - 函数名：珊瑚色（后跟左括号）
     *  - 变量名：白色
     *  - 括号：彩虹色，未匹配括号为错误色
     *  - 运算符/逗号：浅灰 */
    public static String highlight(String expr){
        if(expr == null || expr.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        try{
            List<ExprCompiler.Token> tokens = ExprCompiler.tokenize(expr);
            // 与结构引导线一致的六色调色板；每个深度从对应颜色开始，同层兄弟继续循环。
            String[] bracketPalette = BRACKET_PALETTE;
            String unmatchedBracketColor = "#ff5555";
            Map<Integer, Integer> bracketColors = new HashMap<>();
            Map<Integer, Integer> nextSiblingColor = new HashMap<>();
            Deque<Integer> openBrackets = new ArrayDeque<>();

            // 先配对括号。每个括号组单独循环兄弟颜色，并让子括号从父括号的下一色开始，
            // 因此配对括号同色、嵌套必换色、同层兄弟也会循环换色。
            for(int i = 0; i < tokens.size(); i++){
                ExprCompiler.Token tok = tokens.get(i);
                if(tok.type == ExprCompiler.TokType.LPAREN){
                    int parent = openBrackets.isEmpty() ? -1 : openBrackets.peek();
                    int sibling = nextSiblingColor.getOrDefault(parent, 0);
                    nextSiblingColor.put(parent, sibling + 1);
                    int colorIndex = parent < 0
                        ? Math.floorMod(sibling, bracketPalette.length)
                        : Math.floorMod(bracketColors.get(parent) + sibling + 1, bracketPalette.length);
                    bracketColors.put(i, colorIndex);
                    openBrackets.push(i);
                }else if(tok.type == ExprCompiler.TokType.RPAREN){
                    if(openBrackets.isEmpty()){
                        bracketColors.put(i, -1);
                    }else{
                        int openIndex = openBrackets.pop();
                        bracketColors.put(i, bracketColors.get(openIndex));
                    }
                }
            }
            // 栈中剩余的左括号没有配对，覆盖其暂定颜色为错误色标记。
            while(!openBrackets.isEmpty()) bracketColors.put(openBrackets.pop(), -1);

            int lastEnd = 0;
            for(int i = 0; i < tokens.size(); i++){
                ExprCompiler.Token tok = tokens.get(i);
                if(tok.type == ExprCompiler.TokType.EOF) break;

                // 输出上一个 token 到当前 token 之间的原始空白
                if(tok.start > lastEnd){
                    sb.append(expr, lastEnd, tok.start);
                }

                String color;
                if(tok.type == ExprCompiler.TokType.LPAREN || tok.type == ExprCompiler.TokType.RPAREN){
                    Integer bracketColor = bracketColors.get(i);
                    color = bracketColor == null || bracketColor < 0
                        ? unmatchedBracketColor : bracketPalette[bracketColor];
                }else if(tok.type == ExprCompiler.TokType.NUM){
                    color = "goldenrod";
                }else if(tok.type == ExprCompiler.TokType.IDENT){
                    boolean isFunc = (i + 1 < tokens.size()
                        && tokens.get(i + 1).type == ExprCompiler.TokType.LPAREN);
                    // 成员访问：`.` 之后的标识符（unit.Health 的 Health）用天蓝色区分
                    boolean isMember = (i > 0 && tokens.get(i - 1).type == ExprCompiler.TokType.OP
                        && tokens.get(i - 1).text.equals("."));
                    color = isFunc ? "coral" : isMember ? "sky" : "white";
                }else{
                    color = "lightgray";
                }
                // 富文本里只有 `[` 需要转义：Arc 的标记解析把 `[[` 当作字面量 `[`，
                // 而 `]` 本来就是普通字符——把 `]` 也转义成 `]]` 会在卡片上多显示一个 `]`
                // （`result = list[1]` 显示成 `list[1]]`，见 highlightTextIsUnchanged 回归）。
                String raw = expr.substring(tok.start, Math.min(expr.length(), tok.end));
                String text = raw.replace("[", "[[");
                sb.append("[").append(color).append("]").append(text).append("[]");
                lastEnd = tok.end;
            }
            // 尾部空白
            if(lastEnd < expr.length()){
                sb.append(expr, lastEnd, expr.length());
            }
        }catch(Exception e){
            // 词法失败时原样返回（只转义 `[`），编辑态不能因中间输入抛异常。
            sb.setLength(0);
            sb.append(expr.replace("[", "[["));
        }
        return sb.toString();
    }

    @Override
    public LStatement copy(){
        Log.debug("[LogicAssist] ExprStatement.copy() called: dest=@ expr=@", dest, expr);
        ExprStatement copy = new ExprStatement();
        copy.dest = this.dest;
        copy.expr = this.expr;
        copy.lastOps = this.lastOps;
        return copy;
    }

    @Override
    public LInstruction build(LAssembler builder){
        // 正常流程下不会走到这里：ExprStatement 只由编辑器造出来（文本里的表达式行由
        // ExprTextImport 换成哨兵后再换回卡片），而交给 LAssembler 的文本永远是展开态
        // （save() 的 unfoldedText / 载体的展开文本）——解析出一条 ExprStatement 是不可能的。
        // 但如果代码通过 customParsers 加载后直接执行（不经过编辑器），
        // 返回一个 no-op 指令防止静默跳过。
        List<ExprCompiler.Line> ops;
        try{
            ops = ExprCompiler.compile(dest, expr);
        }catch(Exception e){
            ops = lastOps;
        }
        if(ops == null || ops.isEmpty()){
            return new OpI(LogicOp.add, builder.var(dest), builder.var("0"), builder.var(dest));
        }
        // 返回第一条可执行指令，后续指令在 write() 中输出为文本。
        // RawLine（数组/矩阵越界断言等非 op 行）没有可映射的 LInstruction，跳过；
        // 编辑器/预览路径不产生断言行，这里只是让 Line 列表对未知行保持健壮。
        ExprCompiler.Line first = null;
        for(ExprCompiler.Line line : ops){
            if(!(line instanceof ExprCompiler.RawLine)){
                first = line;
                break;
            }
        }
        if(first == null){
            return new NoopI();
        }
        if(first instanceof ExprCompiler.SensorLine sensor){
            // sensor to from type → SenseI(from, to, type)
            return new SenseI(builder.var(sensor.a), builder.var(sensor.dest), builder.var(sensor.b));
        }
        if(first instanceof ExprCompiler.ReadLine read){
            // read dest memory address → ReadI(target=memory, position=address, output=dest)
            return new ReadI(builder.var(read.a), builder.var(read.b), builder.var(read.dest));
        }
        if(first instanceof ExprCompiler.WriteLine write){
            // write value memory address → WriteI(target=memory, position=address, value=input)
            return new WriteI(builder.var(write.memory), builder.var(write.address), builder.var(write.value));
        }
        if(first instanceof ExprCompiler.CallLine){
            // 函数调用无法映射为单条原版指令：该路径本不该出现（正常流程先 unfold）
            throw new IllegalArgumentException("expression contains a function call and cannot execute directly");
        }
        ExprCompiler.OpLine op = (ExprCompiler.OpLine)first;
        return new OpI(LogicOp.valueOf(op.op),
                        builder.var(op.a), builder.var(op.b), builder.var(op.dest));
    }

    @Override
    public String name(){
        return "Expr";
    }

    @Override
    public LCategory category(){
        return LCategory.operation;
    }
}

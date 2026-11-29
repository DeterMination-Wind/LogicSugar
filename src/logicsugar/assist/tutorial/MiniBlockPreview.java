package logicsugar.assist.tutorial;

import arc.Core;
import arc.func.Cons;
import arc.graphics.Color;
import arc.scene.ui.Label;
import arc.scene.ui.layout.Table;
import arc.struct.Seq;
import arc.util.Align;
import logicsugar.assist.L10n;
import logicsugar.assist.data.DataCallStatement;
import logicsugar.assist.expr.ExprStatement;
import logicsugar.assist.expr.ExprTextImport;
import mindustry.gen.Icon;
import mindustry.gen.Tex;
import mindustry.graphics.Pal;
import mindustry.logic.LAssembler;
import mindustry.logic.LStatement;
import mindustry.logic.LStatements;
import mindustry.logic.SugarCanvas;
import mindustry.logic.SugarStatements;
import mindustry.ui.Fonts;
import mindustry.ui.Styles;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Renders LogicSugar tutorial examples as interactive miniature Mlog statement blocks
 * (real parsed {@link LStatement} instances with authentic category colors, block nesting
 * indentation, compact field chips, click-to-inspect details, and one-click canvas insertion).
 *
 * <p>Uses only public Mindustry/Arc APIs (cross-loader safe) and bounded label widths so it
 * never overflows narrow drawers or triggers v160 CJK wrap crashes.</p>
 */
public final class MiniBlockPreview{
    private MiniBlockPreview(){
    }

    /** A single compact parameter badge rendered inside a miniature block card. */
    public static final class FieldChip{
        public final String label;
        public final String value;

        public FieldChip(String label, String value){
            this.label = label == null ? "" : label;
            this.value = value == null ? "" : value;
        }
    }

    /** One parsed miniature block row with nesting depth and display metadata. */
    public static final class BlockRow{
        public final int index;
        public final int depth;
        public final LStatement statement;
        public final Color color;
        public final String title;
        public final List<FieldChip> chips;
        public final boolean closingBar;
        public final TutorialCatalog.GuideEntry guide;
        public final String hintText;

        public BlockRow(int index, int depth, LStatement statement, Color color, String title,
                        List<FieldChip> chips, boolean closingBar,
                        TutorialCatalog.GuideEntry guide, String hintText){
            this.index = index;
            this.depth = depth;
            this.statement = statement;
            this.color = color;
            this.title = title;
            this.chips = chips;
            this.closingBar = closingBar;
            this.guide = guide;
            this.hintText = hintText;
        }
    }

    /**
     * Parses a multi-line Sugar/Mlog example string into real {@link LStatement} objects and
     * computes miniature-block layout metadata (nesting depth, colors, field chips, hints).
     */
    public static List<BlockRow> parse(String exampleCode){
        Seq<LStatement> parsed = parseStatements(exampleCode);
        List<BlockRow> rows = new ArrayList<>(parsed.size);
        int depth = 0;

        for(int i = 0; i < parsed.size; i++){
            LStatement st = parsed.get(i);
            boolean isEnd = st instanceof SugarStatements.BlockEndStatement;
            boolean isMidBranch = st instanceof SugarStatements.ElseIfStatement
                || st instanceof SugarStatements.ElseStatement
                || st instanceof SugarStatements.CaseStatement
                || st instanceof SugarStatements.DefaultStatement;
            boolean isBegin = st instanceof SugarStatements.BeginStatement;

            int rowDepth;
            if(isEnd){
                depth = Math.max(0, depth - 1);
                rowDepth = depth;
            }else if(isMidBranch){
                rowDepth = Math.max(0, depth - 1);
            }else{
                rowDepth = depth;
                if(isBegin) depth++;
            }

            Color color = st.category() != null && st.category().color != null
                ? st.category().color : Pal.accent;
            String title = displayTitle(st);
            List<FieldChip> chips = extractChips(st);
            TutorialCatalog.GuideEntry guide = TutorialCatalog.resolve(st);
            String hint = resolveHintText(st);

            rows.add(new BlockRow(i, rowDepth, st, color, title, chips, isEnd, guide, hint));
        }
        return rows;
    }

    /** Parses an example snippet into fresh {@link LStatement} instances ready for preview or canvas insertion. */
    public static Seq<LStatement> parseStatements(String exampleCode){
        if(exampleCode == null || exampleCode.trim().isEmpty()) return new Seq<>();
        String normalized = stripLeadingIndent(exampleCode);
        ExprTextImport.Plan plan = ExprTextImport.plan(normalized);
        Seq<LStatement> statements = LAssembler.read(plan.text(), false);
        if(!plan.isEmpty()){
            ExprTextImport.applyToStatements(statements, plan);
        }
        return statements;
    }

    /**
     * Inserts the parsed example statements directly into the currently active {@link SugarCanvas}.
     *
     * @return number of top-level statements inserted, or 0 if no LogicSugar canvas is active
     */
    public static int insertIntoCurrentCanvas(String exampleCode){
        SugarCanvas canvas = SugarCanvas.current();
        if(canvas == null || canvas.statements == null) return 0;
        Seq<LStatement> statements = parseStatements(exampleCode);
        if(statements.isEmpty()) return 0;

        boolean prevSuppress = canvas.suppressHistory;
        canvas.suppressHistory = true;
        try{
            int baseIndex = canvas.statements.getChildren().size;
            // Rebase relative block pairs (-1 destIndex) so BeginStatement pairs with its matching BlockEndStatement.
            pairBlocks(statements, baseIndex);
            for(int i = 0; i < statements.size; i++){
                canvas.addAt(baseIndex + i, statements.get(i));
            }
        }finally{
            canvas.suppressHistory = prevSuppress;
        }
        canvas.refreshStructureLayout();
        if(canvas.afterMutate != null) canvas.afterMutate.run();
        return statements.size;
    }

    /**
     * Builds the interactive miniature-block preview widget with click-to-inspect strip.
     */
    public static Table buildVisual(String exampleCode, float contentWidth,
                                    String currentTopicId,
                                    Cons<TutorialCatalog.GuideEntry> onNavigateTopic){
        Table root = new Table();
        root.top().left();

        List<BlockRow> rows = parse(exampleCode);
        if(rows.isEmpty()){
            return root;
        }

        float innerWidth = Math.max(160f, contentWidth - 12f);
        Table inspector = new Table(Styles.black6);
        inspector.margin(6f);
        inspector.top().left();

        int[] selectedIndex = {-1};
        Runnable[] refreshCards = {() -> {}};

        Cons<BlockRow> showInspector = row -> {
            inspector.clear();
            if(row == null){
                Label tip = new Label(L10n.text("logicsugar.tutorial.clickBlockTip",
                    "Click any block above to inspect it"), Styles.outlineLabel);
                tip.setColor(Color.lightGray);
                tip.setWrap(true);
                tip.setFontScale(0.84f);
                inspector.add(tip).width(innerWidth - 12f).left();
                return;
            }

            inspector.table(head -> {
                head.left();
                head.image(Tex.whiteui).color(row.color).size(8f, 16f).padRight(6f);
                Label name = new Label("[accent]#" + row.index + "[] " + escapeMarkup(row.title), Styles.outlineLabel);
                name.setFontScale(0.90f);
                head.add(name).left().growX();
                if(row.guide != null && onNavigateTopic != null
                    && (currentTopicId == null || !currentTopicId.equals(row.guide.topicId))){
                    head.button(L10n.text("logicsugar.tutorial.jumpToGuide", "Open Guide"), Styles.flatt,
                        () -> onNavigateTopic.get(row.guide)).height(24f).padLeft(6f);
                }
            }).width(innerWidth - 12f).left().row();

            if(row.hintText != null && !row.hintText.isEmpty()){
                Label desc = new Label(row.hintText, Styles.outlineLabel);
                desc.setColor(Color.lightGray);
                desc.setWrap(true);
                desc.setFontScale(0.84f);
                inspector.add(desc).width(innerWidth - 12f).left().padTop(3f);
            }
        };

        Table stack = new Table(Styles.black5);
        stack.margin(6f);
        stack.top().left();

        refreshCards[0] = () -> {
            stack.clear();
            for(BlockRow row : rows){
                boolean selected = selectedIndex[0] == row.index;
                float indent = Math.min(row.depth, 4) * 12f;
                float cardWidth = Math.max(130f, innerWidth - 12f - indent);

                Table line = new Table();
                line.left();
                if(indent > 0f){
                    line.table(rail -> {
                        rail.left();
                        for(int d = 0; d < Math.min(row.depth, 4); d++){
                            rail.image(Tex.whiteui).color(Pal.gray).size(2f, 22f).padLeft(4f).padRight(6f);
                        }
                    }).width(indent).growY();
                }

                Table card = buildMiniCard(row, cardWidth, selected);
                card.clicked(() -> {
                    selectedIndex[0] = (selectedIndex[0] == row.index) ? -1 : row.index;
                    showInspector.get(selectedIndex[0] >= 0 ? row : null);
                    refreshCards[0].run();
                });

                line.add(card).width(cardWidth).left();
                stack.add(line).width(innerWidth - 12f).left().padBottom(row.closingBar ? 4f : 3f).row();
            }
        };

        refreshCards[0].run();
        showInspector.get(null);

        root.add(stack).width(innerWidth).left().row();
        root.add(inspector).width(innerWidth).left().padTop(4f).row();
        return root;
    }

    private static Table buildMiniCard(BlockRow row, float cardWidth, boolean selected){
        Color headerColor = row.color.cpy().mul(selected ? 1.05f : 0.78f);
        Color borderColor = selected ? Pal.accent : row.color.cpy().mul(0.55f);

        Table card = new Table(Tex.whitePane);
        card.setColor(borderColor);
        card.margin(1.5f);
        card.top().left();

        Table inner = new Table(Styles.black6);
        inner.top().left();

        if(row.closingBar){
            inner.table(Tex.whiteui, bar -> {
                bar.setColor(headerColor);
                bar.left().marginLeft(6f).marginRight(6f).marginTop(2f).marginBottom(2f);
                Label idx = new Label(String.valueOf(row.index), Styles.outlineLabel);
                idx.setColor(Color.lightGray);
                idx.setFontScale(0.75f);
                bar.add(idx).padRight(6f);
                Label lbl = new Label(escapeMarkup(row.title), Styles.outlineLabel);
                lbl.setFontScale(0.80f);
                bar.add(lbl).left().growX();
            }).width(cardWidth - 3f).height(20f).left();
            card.add(inner).width(cardWidth - 3f).left();
            return card;
        }

        // Colored Mlog header bar
        inner.table(Tex.whiteui, bar -> {
            bar.setColor(headerColor);
            bar.left().marginLeft(6f).marginRight(6f).marginTop(2f).marginBottom(2f);
            Label idx = new Label(String.valueOf(row.index), Styles.outlineLabel);
            idx.setColor(Color.lightGray);
            idx.setFontScale(0.76f);
            bar.add(idx).padRight(6f);

            Label lbl = new Label(escapeMarkup(row.title), Styles.outlineLabel);
            lbl.setFontScale(0.84f);
            lbl.setEllipsis(true);
            bar.add(lbl).left().minWidth(0f).growX();

            if(selected){
                bar.image(Icon.infoSmall).color(Color.white).size(14f).padLeft(4f);
            }
        }).width(cardWidth - 3f).height(22f).left().row();

        // Compact recessed field chips body
        if(!row.chips.isEmpty()){
            inner.table(body -> {
                body.top().left().marginLeft(6f).marginRight(6f).marginTop(4f).marginBottom(4f);
                float bodyW = Math.max(100f, cardWidth - 15f);
                StringBuilder inline = new StringBuilder();
                for(int i = 0; i < row.chips.size(); i++){
                    FieldChip chip = row.chips.get(i);
                    if(i > 0) inline.append("  ");
                    if(!chip.label.isEmpty()){
                        inline.append("[lightgray]").append(escapeMarkup(chip.label)).append("[] ");
                    }
                    inline.append("[accent]").append(escapeMarkup(chip.value)).append("[]");
                }
                Label chipsLabel = new Label(inline.toString(), Styles.outlineLabel);
                chipsLabel.setWrap(true);
                chipsLabel.setFontScale(0.84f);
                chipsLabel.setAlignment(Align.left);
                body.add(chipsLabel).width(bodyW).left();
            }).width(cardWidth - 3f).left();
        }

        card.add(inner).width(cardWidth - 3f).left();
        return card;
    }

    private static void pairBlocks(Seq<LStatement> statements, int baseIndex){
        List<Integer> stack = new ArrayList<>();
        for(int i = 0; i < statements.size; i++){
            LStatement st = statements.get(i);
            if(st instanceof SugarStatements.BeginStatement begin){
                stack.add(i);
                begin.destIndex = -1;
            }else if(st instanceof SugarStatements.BlockEndStatement){
                if(!stack.isEmpty()){
                    int openIdx = stack.remove(stack.size() - 1);
                    SugarStatements.BeginStatement begin = (SugarStatements.BeginStatement)statements.get(openIdx);
                    begin.destIndex = baseIndex + i;
                }
            }
        }
    }

    private static String stripLeadingIndent(String code){
        String[] lines = code.replace("\r\n", "\n").split("\n");
        StringBuilder out = new StringBuilder(code.length());
        for(int i = 0; i < lines.length; i++){
            if(i > 0) out.append('\n');
            out.append(lines[i].trim());
        }
        return out.toString();
    }

    private static String displayTitle(LStatement st){
        if(st instanceof ExprStatement){
            return L10n.text("logicsugar.expr.card", "Expr");
        }
        if(st instanceof DataCallStatement call){
            String op = call.canonicalOperation();
            String labelKey = "logicsugar." + DataCallStatement.operationLabelKey(op);
            String opLabel = Core.bundle != null && Core.bundle.has(labelKey) ? Core.bundle.get(labelKey) : op;
            return st.name() + " · " + opLabel;
        }
        String name = st.name();
        return name == null || name.isEmpty() ? st.typeName() : name;
    }

    private static List<FieldChip> extractChips(LStatement st){
        if(st instanceof SugarStatements.BlockEndStatement
            || st instanceof SugarStatements.ElseStatement
            || st instanceof SugarStatements.DefaultStatement
            || st instanceof SugarStatements.BreakStatement
            || st instanceof SugarStatements.ContinueStatement){
            return Collections.emptyList();
        }

        List<FieldChip> chips = new ArrayList<>();
        if(st instanceof ExprStatement expr){
            String dest = expr.dest == null ? "" : expr.dest.trim();
            if(!dest.isEmpty() && !"~".equals(dest)){
                chips.add(new FieldChip("", dest + " = " + (expr.expr == null ? "" : expr.expr)));
            }else{
                chips.add(new FieldChip("", expr.expr == null ? "" : expr.expr));
            }
            return chips;
        }

        if(st instanceof DataCallStatement call){
            String dest = call.destination;
            String args = call.arguments;
            if(dest != null && !dest.isEmpty() && !"~".equals(dest)){
                chips.add(new FieldChip("→", dest));
            }
            chips.add(new FieldChip(call.canonicalOperation(), "(" + (args == null ? "" : args) + ")"));
            return chips;
        }

        // Generic token-based extraction from write() — works cleanly for all SugarStatements,
        // DataDeclaration cards, and vanilla LStatements without accessing any non-public fields.
        StringBuilder sb = new StringBuilder();
        st.write(sb);
        List<String> tokens = tokenize(sb.toString().trim());
        if(tokens.size() <= 1) return chips;

        String head = tokens.get(0);
        switch(head){
            case "ifbegin":
            case "whilebegin":
                if(tokens.size() >= 3 && "expr".equals(tokens.get(1))){
                    chips.add(new FieldChip("cond", unquote(tokens.get(2))));
                }else if(tokens.size() >= 4){
                    chips.add(new FieldChip("cond", tokens.get(1) + " " + opSymbol(tokens.get(2)) + " " + tokens.get(3)));
                }
                break;
            case "elif":
                if(tokens.size() >= 3 && "expr".equals(tokens.get(1))){
                    chips.add(new FieldChip("cond", unquote(tokens.get(2))));
                }else if(tokens.size() >= 4){
                    chips.add(new FieldChip("cond", tokens.get(1) + " " + opSymbol(tokens.get(2)) + " " + tokens.get(3)));
                }
                break;
            case "forbegin":
                if(tokens.size() >= 6){
                    chips.add(new FieldChip("var", tokens.get(1) + " = " + tokens.get(2)));
                    chips.add(new FieldChip("step", "+" + tokens.get(3)));
                    if("expr".equals(tokens.get(4))){
                        chips.add(new FieldChip("while", unquote(tokens.get(5))));
                    }else if(tokens.size() >= 6){
                        chips.add(new FieldChip("while", tokens.get(1) + " " + opSymbol(tokens.get(4)) + " " + tokens.get(5)));
                    }
                }
                break;
            case "switchbegin":
                if(tokens.size() >= 2) chips.add(new FieldChip("val", unquote(tokens.get(1))));
                break;
            case "case":
                if(tokens.size() >= 2) chips.add(new FieldChip("match", unquote(tokens.get(1))));
                break;
            case "funcdef":
                if(tokens.size() >= 2) chips.add(new FieldChip("fn", tokens.get(1)));
                if(tokens.size() >= 3 && !"~".equals(tokens.get(2))) chips.add(new FieldChip("args", "(" + unquote(tokens.get(2)) + ")"));
                if(tokens.size() >= 4 && !"~".equals(tokens.get(3)) && !"-1".equals(tokens.get(3))) chips.add(new FieldChip("ret", tokens.get(3)));
                break;
            case "funccall":
                if(tokens.size() >= 2) chips.add(new FieldChip("call", tokens.get(1) + "(" + (tokens.size() >= 3 ? unquote(tokens.get(2)) : "") + ")"));
                if(tokens.size() >= 4 && !"~".equals(tokens.get(3))) chips.add(new FieldChip("→", tokens.get(3)));
                break;
            case "return":
                if(tokens.size() >= 2 && !"~".equals(tokens.get(1))) chips.add(new FieldChip("val", unquote(tokens.get(1))));
                break;
            case "span":
                if(tokens.size() >= 2) chips.add(new FieldChip("name", tokens.get(1)));
                if(tokens.size() >= 3) chips.add(new FieldChip("=", unquote(tokens.get(2))));
                break;
            case "unitfor":
                if(tokens.size() >= 4){
                    chips.add(new FieldChip("count", tokens.get(1)));
                    chips.add(new FieldChip("type", tokens.get(2)));
                    chips.add(new FieldChip("as", tokens.get(3)));
                }
                break;
            case "array":
            case "stack":
            case "queue":
            case "deque":
            case "list":
            case "heap":
            case "chain":
            case "map":
            case "uset":
                if(tokens.size() >= 5){
                    chips.add(new FieldChip("name", tokens.get(1)));
                    chips.add(new FieldChip("mem", tokens.get(2)));
                    chips.add(new FieldChip("base", tokens.get(3)));
                    chips.add(new FieldChip("size", tokens.get(4)));
                }
                break;
            case "bitset":
                if(tokens.size() >= 5){
                    chips.add(new FieldChip("name", tokens.get(1)));
                    chips.add(new FieldChip("mem", tokens.get(2)));
                    chips.add(new FieldChip("base", tokens.get(3)));
                    chips.add(new FieldChip("words", tokens.get(4)));
                }
                break;
            case "matrix":
                if(tokens.size() >= 6){
                    chips.add(new FieldChip("name", tokens.get(1)));
                    chips.add(new FieldChip("mem", tokens.get(2)));
                    chips.add(new FieldChip("base", tokens.get(3)));
                    chips.add(new FieldChip("dim", tokens.get(4) + "×" + tokens.get(5)));
                }
                break;
            case "record":
                if(tokens.size() >= 2){
                    chips.add(new FieldChip("name", tokens.get(1)));
                    StringBuilder fields = new StringBuilder();
                    for(int i = 2; i < tokens.size(); i++){
                        if(i > 2) fields.append(", ");
                        fields.append(tokens.get(i));
                    }
                    if(fields.length() > 0) chips.add(new FieldChip("fields", fields.toString()));
                }
                break;
            case "ucontrol":
                if(tokens.size() >= 2){
                    chips.add(new FieldChip("cmd", tokens.get(1)));
                    if(tokens.size() >= 4){
                        chips.add(new FieldChip("pos", tokens.get(2) + ", " + tokens.get(3)));
                    }
                }
                break;
            default:
                for(int i = 1; i < Math.min(tokens.size(), 5); i++){
                    String tk = tokens.get(i);
                    if(!"~".equals(tk) && !"-1".equals(tk)){
                        chips.add(new FieldChip("", unquote(tk)));
                    }
                }
                break;
        }
        return chips;
    }

    private static String opSymbol(String cond){
        switch(cond){
            case "equal": return "==";
            case "notEqual": return "!=";
            case "lessThan": return "<";
            case "lessThanEq": return "<=";
            case "greaterThan": return ">";
            case "greaterThanEq": return ">=";
            case "strictEqual": return "===";
            default: return cond;
        }
    }

    private static String resolveHintText(LStatement st){
        if(Core.bundle == null) return "";
        if(st instanceof ExprStatement){
            return Core.bundle.get("logicsugar.lst.expr", "");
        }
        if(st instanceof DataCallStatement call){
            String opKey = "logicsugar.hint.datacall." + call.canonicalOperation();
            if(Core.bundle.has(opKey)) return Core.bundle.get(opKey);
        }
        if(st instanceof SugarStatements.SugarStatement){
            String key = "logicsugar.lst." + st.typeName().toLowerCase(Locale.ROOT);
            if(Core.bundle.has(key)) return Core.bundle.get(key);
        }
        String vanilla = "lst." + st.name().toLowerCase(Locale.ROOT).replace(" ", "");
        if(Core.bundle.has(vanilla)) return Core.bundle.get(vanilla);
        return "";
    }

    private static List<String> tokenize(String line){
        List<String> out = new ArrayList<>();
        int n = line.length();
        int i = 0;
        while(i < n){
            while(i < n && Character.isWhitespace(line.charAt(i))) i++;
            if(i >= n) break;
            if(line.charAt(i) == '"'){
                int start = i++;
                while(i < n && line.charAt(i) != '"'){
                    if(line.charAt(i) == '\\' && i + 1 < n) i++;
                    i++;
                }
                if(i < n) i++;
                out.add(line.substring(start, i));
            }else{
                int start = i;
                while(i < n && !Character.isWhitespace(line.charAt(i))) i++;
                out.add(line.substring(start, i));
            }
        }
        return out;
    }

    private static String unquote(String s){
        if(s == null) return "";
        if(s.length() >= 2 && s.startsWith("\"") && s.endsWith("\"")){
            return s.substring(1, s.length() - 1);
        }
        return s;
    }

    private static String escapeMarkup(String text){
        return text == null ? "" : text.replace("[", "[[");
    }
}

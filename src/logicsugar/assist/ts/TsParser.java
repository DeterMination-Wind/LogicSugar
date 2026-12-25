package logicsugar.assist.ts;

import java.util.ArrayList;
import java.util.List;

/**
 * Recovering recursive-descent + Pratt expression parser for LogicSugar TypeScript.
 * Consumes a {@link TsTokenBuffer} directly and never throws on malformed or mid-typing input.
 */
public final class TsParser{
    private final TsTokenBuffer buf;
    private final List<TsDiagnostic> diagnostics;
    private final CodeLanguage lang;
    private final java.util.Set<String> declaredHyphenIdents = new java.util.HashSet<>();
    private final java.util.Set<String> declaredSimpleIdents = new java.util.HashSet<>();
    private int pos = 0;
    private int iterLinksSeq = 0;

    private TsParser(TsTokenBuffer buf, List<TsDiagnostic> diagnostics, CodeLanguage lang){
        this.buf = buf;
        this.diagnostics = diagnostics;
        this.lang = lang == null ? CodeLanguage.TS : lang;
    }

    public static TsAst.Program parse(TsTokenBuffer buf, List<TsDiagnostic> diagnostics){
        return parse(buf, diagnostics, CodeLanguage.TS);
    }

    public static TsAst.Program parse(TsTokenBuffer buf, List<TsDiagnostic> diagnostics, CodeLanguage lang){
        if(buf == null) return new TsAst.Program();
        TsParser parser = new TsParser(buf, diagnostics, lang);
        return parser.parseProgram();
    }

    private TsAst.Program parseProgram(){
        prescanDeclaredHyphenIdents();
        TsAst.Program prog = new TsAst.Program();
        int guard = 0;
        while(pos < buf.count && guard++ < 100000){
            int before = pos;
            TsAst.Stmt stmt = parseStatement();
            if(stmt != null){
                prog.statements.add(stmt);
            }
            if(pos == before && !isAtEnd()){
                advance();
            }
        }
        return prog;
    }

    private TsAst.Stmt parseStatement(){
        if(pos < buf.count && buf.kinds[pos] == TsTokenBuffer.COMMENT){
            boolean standalone = (pos == 0 || lineOf(pos) != lineOf(pos - 1));
            int tok = pos++;
            if(standalone){
                String raw = text(tok);
                String body = raw;
                if(body.startsWith("//")) body = body.substring(2).trim();
                else if(body.startsWith("#")) body = body.substring(1).trim();
                else if(body.startsWith("/*") && body.endsWith("*/") && body.length() >= 4) body = body.substring(2, body.length() - 2).trim();
                return new TsAst.CommentStmt(lineOf(tok), colOf(tok), endColOf(tok), body);
            }
            return null;
        }
        if(isAtEnd()) return null;

        int k = peekKind();
        if(k == TsTokenBuffer.SEMI){
            advance();
            return null;
        }
        if(k == TsTokenBuffer.LBRACE){
            return parseBlock();
        }
        // Python-specific statements
        if(lang == CodeLanguage.PYTHON){
            if(k == TsTokenBuffer.AT_IDENT && "@offload".equals(text(pos))){
                return parsePythonOffloadDef();
            }
            if(k == TsTokenBuffer.KEYWORD){
                if(peekText("def")) return parsePythonDef();
                if(peekText("if")) return parsePythonIf();
                if(peekText("while")) return parsePythonWhile();
                if(peekText("for")) return parsePythonFor();
                if(peekText("match")) return parsePythonMatch();
                if(peekText("with")) return parsePythonWithWorker();
                if(peekText("pass")){ advance(); return null; }
            }
            if(looksLikePythonTupleAssign()){
                return parsePythonTupleAssign();
            }
            if(looksLikePythonTypedVar()){
                return parsePythonTypedVar();
            }
        }

        // C++-specific type-prefixed declarations & functions: `int add(int a, int b) { ... }`, `auto x = 1;`, `double hp = ...;`
        if(lang == CodeLanguage.CPP && k == TsTokenBuffer.KEYWORD && peekText("constexpr")){
            advance();
            if(peekKind() == TsTokenBuffer.TYPE_KEYWORD || (peekKind() == TsTokenBuffer.KEYWORD && (peekText("auto") || peekText("const")))){
                advance();
            }
            int nameTok = isIdentLike(peekKind(), pos) ? advance() : pos;
            String name = consumeHyphenIdent(nameTok, true);
            int nameEndTok = Math.max(nameTok, pos - 1);
            TsAst.Expr init = null;
            if(peekKind() == TsTokenBuffer.ASSIGN){ advance(); init = parseExpression(); }
            consumeOptionalSemi();
            return new TsAst.VarDeclStmt(lineOf(nameTok), colOf(nameTok), endColOf(nameEndTok), true, name, null, init);
        }
        if(k == TsTokenBuffer.IDENT && peekText("worker") && peekKindAt(1) == TsTokenBuffer.LPAREN){
            return parseWorkerBlock();
        }
        if(k == TsTokenBuffer.IDENT && peekText("offload") && peekKindAt(1) == TsTokenBuffer.LPAREN){
            return parseOffloadFunc();
        }
        if(lang == CodeLanguage.CPP && looksLikeCppDeclOrFunc()){
            return parseCppDeclOrFunc();
        }

        if(k == TsTokenBuffer.KEYWORD){
            if(peekText("let") || peekText("const") || peekText("var") || (lang == CodeLanguage.CPP && peekText("auto"))){
                return parseVarOrDestructureDecl();
            }
            if(peekText("function")){
                return parseFunctionDecl();
            }
            if(peekText("if")){
                return parseIf();
            }
            if(peekText("while")){
                return parseWhile();
            }
            if(peekText("for")){
                return parseFor();
            }
            if(peekText("switch")){
                return parseSwitch();
            }
            if(peekText("return")){
                return parseReturn();
            }
            if(peekText("break")){
                int tok = advance();
                consumeOptionalSemi();
                return new TsAst.BreakStmt(lineOf(tok), colOf(tok), endColOf(tok));
            }
            if(peekText("continue")){
                int tok = advance();
                consumeOptionalSemi();
                return new TsAst.ContinueStmt(lineOf(tok), colOf(tok), endColOf(tok));
            }
            if(peekText("goto")){
                return parseGoto();
            }
            if(peekText("type") && looksLikeTypeAlias()){
                // Skip TypeScript type alias declarations cleanly: type Foo = ...;
                // `type` is also an ordinary variable name (Mindustry's getBlock destructure
                // writes `type building floor`), so only `type <Ident> …` is a declaration.
                advance();
                while(!isAtEnd() && peekKind() != TsTokenBuffer.SEMI && !isNewLineBefore(pos)){
                    advance();
                }
                consumeOptionalSemi();
                return null;
            }
        }

        // Prefix-colon label statement: `:loop` or `:loop-top` (same line so stray ':' never eats next line)
        if(k == TsTokenBuffer.COLON && nextNonCommentPos() + 1 < buf.count
            && lineOf(nextNonCommentPos()) == lineOf(nextNonCommentPos() + 1)
            && isIdentLike(peekKindAt(1), nextNonCommentPos() + 1)){
            int colonTok = advance();
            int lblStart = nextNonCommentPos();
            String lblName = consumeHyphenIdent(advance(), true);
            return new TsAst.LabelStmt(lineOf(colonTok), colOf(colonTok), endColOf(Math.max(lblStart, pos - 1)), lblName);
        }

        // Postfix-colon label statement: `loop:` or `loop-top:` (not a Python typed var `x: int = 1`)
        if(k == TsTokenBuffer.IDENT && !(peekText("case") || peekText("default"))){
            int saveLbl = pos;
            int lblStart = nextNonCommentPos();
            String lblName = consumeHyphenIdent(advance(), true);
            if(peekKind() == TsTokenBuffer.COLON && !(lang == CodeLanguage.PYTHON && looksLikePythonTypedVarAfterColon())){
                int endTok = Math.max(lblStart, pos - 1);
                advance(); // consume ':'
                return new TsAst.LabelStmt(lineOf(lblStart), colOf(lblStart), endColOf(endTok), lblName);
            }
            pos = saveLbl;
        }

        // Destructuring assignment: [a, b, c] = expr;
        if(k == TsTokenBuffer.LBRACKET && looksLikeDestructureAssign()){
            return parseDestructureAssign(false, false);
        }

        // Expression statement
        int startTok = pos;
        TsAst.Expr expr = parseExpression();
        consumeOptionalSemi();
        if(expr instanceof TsAst.MissingExpr){
            synchronizeStatement();
            return new TsAst.ErrorStmt(lineOf(startTok), colOf(startTok), endColOf(startTok), text(startTok));
        }
        return new TsAst.ExprStmt(expr.line, expr.column, expr.endColumn, expr);
    }

    /**
     * Lowers {@code for link in iterlinks() [if condition]:} to the existing block statements
     * {@code for __lsi_iterlinks_N = 0; idx < @links; idx++ { link = getlink(idx);
     * if (link === null) continue; [if (condition) {] body [}] }}. Only existing cards are
     * emitted, so the persistence carrier verifies/reopens on older versions too; the text
     * editor shows the desugared loop after reopening from the carrier.
     */
    private TsAst.Stmt iterLinksLoop(int line, int column, int endColumn, int varTok, String varName,
                                     TsAst.Expr filter, TsAst.BlockStmt body){
        String idxName = nextIterLinksIndexName();
        int varEnd = Math.max(varTok, pos - 1);
        TsAst.Expr idxInit = new TsAst.NumberLit(line, column, column + 1, "0");
        TsAst.Stmt init = new TsAst.VarDeclStmt(line, column, varEnd, false, idxName, null, idxInit);
        TsAst.Expr cond = new TsAst.BinaryExpr(line, column, endColumn, TsTokenBuffer.LT, "<",
            new TsAst.IdentExpr(line, column, endColumn, idxName),
            new TsAst.AtIdentExpr(line, column, endColumn, "@links"));
        TsAst.Expr update = new TsAst.UnaryExpr(line, column, endColumn, TsTokenBuffer.PLUS_PLUS, "++",
            new TsAst.IdentExpr(line, column, endColumn, idxName), true);
        List<TsAst.Expr> args = new ArrayList<>(1);
        args.add(new TsAst.IdentExpr(line, column, endColumn, idxName));
        TsAst.Expr getlink = new TsAst.CallExpr(line, column, endColumn,
            new TsAst.IdentExpr(line, column, endColumn, "getlink"), args, false);
        TsAst.Expr assign = new TsAst.AssignExpr(line, column, endColumn, TsTokenBuffer.ASSIGN, "=",
            new TsAst.IdentExpr(line, column, endColumn, varName), getlink);
        TsAst.Expr nullCond = new TsAst.BinaryExpr(line, column, endColumn, TsTokenBuffer.STRICT_EQ, "===",
            new TsAst.IdentExpr(line, column, endColumn, varName), new TsAst.NullLit(line, column, endColumn));
        TsAst.BlockStmt guardBody = new TsAst.BlockStmt(line, column, endColumn);
        guardBody.statements.add(new TsAst.ContinueStmt(line, column, endColumn));
        TsAst.BlockStmt loopBody = new TsAst.BlockStmt(line, column, endColumn);
        loopBody.statements.add(new TsAst.ExprStmt(line, column, endColumn, assign));
        loopBody.statements.add(new TsAst.IfStmt(line, column, endColumn, nullCond, guardBody));
        if(filter != null){
            TsAst.BlockStmt filteredBody = new TsAst.BlockStmt(filter.line, filter.column, filter.endColumn);
            if(body != null) filteredBody.statements.addAll(body.statements);
            loopBody.statements.add(new TsAst.IfStmt(filter.line, filter.column, filter.endColumn, filter, filteredBody));
        }else if(body != null){
            loopBody.statements.addAll(body.statements);
        }
        return new TsAst.ForStmt(line, column, endColumn, init, cond, update, loopBody);
    }

    /** Parses the optional Python-only {@code if}/{@code where} filter after {@code iterlinks()}. */
    private TsAst.Expr parseIterLinksFilter(){
        if(isNewLineBefore(pos)) return null;
        if((peekKind() == TsTokenBuffer.KEYWORD && peekText("if"))
            || (peekKind() == TsTokenBuffer.IDENT && peekText("where"))){
            advance();
            return parseExpression();
        }
        return null;
    }

    /** Hidden index name ({@code __lsi_iterlinks_N} avoids the reserved {@code __ls_} prefix). */
    private String nextIterLinksIndexName(){
        while(true){
            String candidate = "__lsi_iterlinks_" + (iterLinksSeq++);
            boolean used = false;
            for(int i = 0; i < buf.count; i++){
                if(buf.kinds[i] == TsTokenBuffer.IDENT && buf.equalsText(i, candidate)){
                    used = true;
                    break;
                }
            }
            if(!used) return candidate;
        }
    }

    /**
     * Disambiguates a TS type alias ({@code type Foo = ...}, {@code type Foo<T> = ...})
     * from a statement using {@code type} as a variable ({@code type = link.type},
     * {@code type == x}, {@code type.field = 1}). Only an identifier on the same line
     * after {@code type} starts a type alias declaration.
     */
    private boolean looksLikeTypeAlias(){
        int i = pos;
        if(i >= buf.count || !buf.equalsText(i, "type")) return false;
        int next = i + 1;
        while(next < buf.count && buf.kinds[next] == TsTokenBuffer.COMMENT) next++;
        return next < buf.count && lineOf(next) == lineOf(i) && isIdentLike(buf.kinds[next], next);
    }

    private void skipHyphenTail(int lastTok){
        while(pos + 1 < buf.count
            && buf.kinds[pos] == TsTokenBuffer.MINUS
            && buf.starts[pos] == buf.ends[lastTok]
            && buf.starts[pos + 1] == buf.ends[pos]
            && isHyphenWordSegment(buf.kinds[pos + 1])){
            advance();
            lastTok = advance();
        }
    }

    private boolean looksLikeDestructureAssign(){
        int save = pos;
        if(peekKind() != TsTokenBuffer.LBRACKET) return false;
        advance();
        boolean ok = false;
        while(!isAtEnd() && peekKind() != TsTokenBuffer.RBRACKET){
            if(isIdentLike(peekKind(), pos)){
                skipHyphenTail(advance());
            }else if(peekKind() == TsTokenBuffer.COMMA){
                advance();
            }else{
                pos = save;
                return false;
            }
        }
        if(peekKind() == TsTokenBuffer.RBRACKET){
            advance();
            ok = peekKind() == TsTokenBuffer.ASSIGN;
        }
        pos = save;
        return ok;
    }

    private TsAst.Stmt parseVarOrDestructureDecl(){
        int kw = advance();
        boolean isConst = buf.equalsText(kw, "const");
        if(peekKind() == TsTokenBuffer.LBRACKET){
            return parseDestructureAssign(true, isConst);
        }
        if(!isIdentLike(peekKind(), pos)){
            errorAtCurrent("ts.parse.expected-ident", "logicsugar.ts.diag.expected_ident",
                "Expected variable name after ''{0}''", text(kw));
            synchronizeStatement();
            return new TsAst.ErrorStmt(lineOf(kw), colOf(kw), endColOf(kw), text(kw));
        }
        int nameTok = advance();
        String name = consumeHyphenIdent(nameTok, true);
        TsAst.TypeRef type = null;
        if(peekKind() == TsTokenBuffer.COLON){
            type = parseTypeAnnotation();
        }
        TsAst.Expr init = null;
        if(peekKind() == TsTokenBuffer.ASSIGN){
            advance();
            init = parseExpression();
        }
        consumeOptionalSemi();
        return new TsAst.VarDeclStmt(lineOf(kw), colOf(kw), endColOf(pos - 1), isConst, name, type, init);
    }

    private TsAst.Stmt parseDestructureAssign(boolean isDecl, boolean isConst){
        int startTok = advance(); // '['
        List<String> targets = new ArrayList<>();
        while(!isAtEnd() && peekKind() != TsTokenBuffer.RBRACKET){
            if(isIdentLike(peekKind(), pos)){
                targets.add(consumeHyphenIdent(advance(), true));
            }else if(peekKind() == TsTokenBuffer.COMMA){
                targets.add("_");
            }else{
                errorAtCurrent("ts.parse.expected-ident", "logicsugar.ts.diag.expected_ident",
                    "Expected identifier in destructuring target");
                break;
            }
            if(peekKind() == TsTokenBuffer.COMMA){
                advance();
            }else{
                break;
            }
        }
        expect(TsTokenBuffer.RBRACKET, "ts.parse.expected-rbracket", "logicsugar.ts.diag.expected_token",
            "Expected '']''");
        expect(TsTokenBuffer.ASSIGN, "ts.parse.expected-assign", "logicsugar.ts.diag.expected_token",
            "Expected ''='' in destructuring assignment");
        TsAst.Expr init = parseExpression();
        consumeOptionalSemi();
        return new TsAst.DestructureDeclStmt(lineOf(startTok), colOf(startTok), endColOf(startTok),
            isDecl, isConst, targets, init);
    }

    private TsAst.TypeRef parseTypeAnnotation(){
        int colon = advance(); // ':'
        if(isAtEnd() || (peekKind() != TsTokenBuffer.TYPE_KEYWORD && peekKind() != TsTokenBuffer.IDENT)){
            errorAt(colon, "ts.parse.expected-type", "logicsugar.ts.diag.expected_type",
                "Expected type name after '':''");
            return new TsAst.TypeRef(lineOf(colon), colOf(colon), endColOf(colon), "", true);
        }
        int typeTok = advance();
        StringBuilder name = new StringBuilder(text(typeTok));
        // Optional array suffix []
        if(peekKind() == TsTokenBuffer.LBRACKET){
            int save = pos;
            advance();
            if(peekKind() == TsTokenBuffer.RBRACKET){
                advance();
                name.append("[]");
            }else{
                pos = save;
            }
        }
        return new TsAst.TypeRef(lineOf(typeTok), colOf(typeTok), endColOf(typeTok), name.toString(), false);
    }

    private TsAst.Stmt parseFunctionDecl(){
        int kw = advance(); // function
        String name = "";
        int nameTok = kw;
        if(isIdentLike(peekKind(), nextNonCommentPos())){
            nameTok = nextNonCommentPos();
            name = consumeHyphenIdent(advance(), true);
        }else{
            errorAtCurrent("ts.parse.expected-func-name", "logicsugar.ts.diag.expected_func_name",
                "Expected function name");
        }
        expect(TsTokenBuffer.LPAREN, "ts.parse.expected-lparen", "logicsugar.ts.diag.expected_token",
            "Expected ''('' after function name");
        List<TsAst.Param> params = new ArrayList<>();
        while(!isAtEnd() && peekKind() != TsTokenBuffer.RPAREN && peekKind() != TsTokenBuffer.LBRACE){
            if(isIdentLike(peekKind(), pos)){
                int pTok = advance();
                String pName = consumeHyphenIdent(pTok, true);
                int pEndTok = Math.max(pTok, pos - 1);
                TsAst.TypeRef pType = null;
                if(peekKind() == TsTokenBuffer.QUESTION) advance(); // optional param marker ?
                if(peekKind() == TsTokenBuffer.COLON){
                    pType = parseTypeAnnotation();
                }
                params.add(new TsAst.Param(lineOf(pTok), colOf(pTok), endColOf(pEndTok), pName, pType));
            }else{
                errorAtCurrent("ts.parse.expected-param", "logicsugar.ts.diag.expected_param",
                    "Expected parameter name");
                advance();
            }
            if(peekKind() == TsTokenBuffer.COMMA){
                advance();
            }else{
                break;
            }
        }
        expect(TsTokenBuffer.RPAREN, "ts.parse.expected-rparen", "logicsugar.ts.diag.expected_token",
            "Expected '')'' after parameter list");
        TsAst.TypeRef retType = null;
        if(peekKind() == TsTokenBuffer.COLON){
            retType = parseTypeAnnotation();
        }
        TsAst.BlockStmt body = parseBlockOrSingle();
        return new TsAst.FuncDeclStmt(lineOf(kw), colOf(kw), endColOf(nameTok), name, params, retType, body);
    }

    private TsAst.Stmt parseIf(){
        int kw = advance(); // if
        expect(TsTokenBuffer.LPAREN, "ts.parse.expected-lparen", "logicsugar.ts.diag.expected_token",
            "Expected ''('' after ''if''");
        TsAst.Expr cond = parseExpression();
        expect(TsTokenBuffer.RPAREN, "ts.parse.expected-rparen", "logicsugar.ts.diag.expected_token",
            "Expected '')'' after condition");
        TsAst.BlockStmt thenBranch = parseBlockOrSingle();
        TsAst.IfStmt stmt = new TsAst.IfStmt(lineOf(kw), colOf(kw), endColOf(kw), cond, thenBranch);

        while(peekKind() == TsTokenBuffer.KEYWORD && peekText("else")){
            int elseTok = advance();
            if(peekKind() == TsTokenBuffer.KEYWORD && peekText("if")){
                int elifTok = advance();
                expect(TsTokenBuffer.LPAREN, "ts.parse.expected-lparen", "logicsugar.ts.diag.expected_token",
                    "Expected ''('' after ''else if''");
                TsAst.Expr elifCond = parseExpression();
                expect(TsTokenBuffer.RPAREN, "ts.parse.expected-rparen", "logicsugar.ts.diag.expected_token",
                    "Expected '')'' after ''else if'' condition");
                TsAst.BlockStmt elifBody = parseBlockOrSingle();
                stmt.elseIfs.add(new TsAst.ElseIfBranch(lineOf(elifTok), colOf(elifTok), endColOf(elifTok), elifCond, elifBody));
            }else{
                stmt.elseBranch = parseBlockOrSingle();
                break;
            }
        }
        return stmt;
    }

    private TsAst.Stmt parseWhile(){
        int kw = advance();
        expect(TsTokenBuffer.LPAREN, "ts.parse.expected-lparen", "logicsugar.ts.diag.expected_token",
            "Expected ''('' after ''while''");
        TsAst.Expr cond = parseExpression();
        expect(TsTokenBuffer.RPAREN, "ts.parse.expected-rparen", "logicsugar.ts.diag.expected_token",
            "Expected '')'' after ''while'' condition");
        TsAst.BlockStmt body = parseBlockOrSingle();
        return new TsAst.WhileStmt(lineOf(kw), colOf(kw), endColOf(kw), cond, body);
    }

    private TsAst.Stmt parseFor(){
        int kw = advance(); // for
        expect(TsTokenBuffer.LPAREN, "ts.parse.expected-lparen", "logicsugar.ts.diag.expected_token",
            "Expected ''('' after ''for''");

        // Check for: for (const u of unitfor(count, @poly)) { ... }
        if(looksLikeUnitFor()){
            if((peekKind() == TsTokenBuffer.KEYWORD && (peekText("const") || peekText("let") || peekText("var") || peekText("auto"))) || (lang == CodeLanguage.CPP && peekKind() == TsTokenBuffer.TYPE_KEYWORD)){
                advance();
            }
            int varTok = advance();
            String varName = consumeHyphenIdent(varTok, true);
            if(lang != CodeLanguage.CPP && peekKind() == TsTokenBuffer.COLON){
                parseTypeAnnotation();
            }
            advance(); // 'of' or C++ ':'
            TsAst.Expr iterExpr = parseExpression();
            expect(TsTokenBuffer.RPAREN, "ts.parse.expected-rparen", "logicsugar.ts.diag.expected_token",
                "Expected '')'' after for-of header");
            TsAst.BlockStmt body = parseBlockOrSingle();
            if(iterExpr instanceof TsAst.CallExpr call && call.callee instanceof TsAst.IdentExpr id && "iterlinks".equals(id.name)){
                if(!call.args.isEmpty()){
                    errorAt(kw, "ts.parse.iterlinks-args", "logicsugar.ts.diag.iterlinks_args",
                        "iterlinks() does not take arguments");
                }
                return iterLinksLoop(lineOf(kw), colOf(kw), endColOf(kw), varTok, varName, null, body);
            }
            TsAst.Expr countExpr = new TsAst.NumberLit(lineOf(kw), colOf(kw), endColOf(kw), "1");
            TsAst.Expr typeExpr = new TsAst.AtIdentExpr(lineOf(kw), colOf(kw), endColOf(kw), "@poly");
            String unitMode = "normal";
            if(iterExpr instanceof TsAst.CallExpr call && call.callee instanceof TsAst.IdentExpr id && "unitfor".equals(id.name)){
                if(call.args.size() >= 1) countExpr = call.args.get(0);
                if(call.args.size() >= 2) typeExpr = call.args.get(1);
                if(call.args.size() >= 3 && call.args.get(2) instanceof TsAst.StringLit sl){
                    unitMode = mindustry.logic.SugarStatements.normalizeUnitMode(sl.value);
                }
                if(call.args.size() < 2 || call.args.size() > 3){
                    errorAt(kw, "ts.parse.unitfor-args", "logicsugar.ts.diag.unitfor_args",
                        "unitfor(count, type[, mode]) requires 2 or 3 arguments");
                }
            }else if(iterExpr instanceof TsAst.CallExpr call && call.callee instanceof TsAst.IdentExpr id && "pfor".equals(id.name)){
                TsAst.Expr sExpr = call.args.size() >= 1 ? call.args.get(0) : new TsAst.NumberLit(lineOf(kw), colOf(kw), endColOf(kw), "0");
                TsAst.Expr eExpr = call.args.size() >= 2 ? call.args.get(1) : new TsAst.NumberLit(lineOf(kw), colOf(kw), endColOf(kw), "0");
                TsAst.Expr pExpr = call.args.size() >= 3 ? call.args.get(2) : new TsAst.IdentExpr(lineOf(kw), colOf(kw), endColOf(kw), "pool");
                return new TsAst.PForStmt(lineOf(kw), colOf(kw), endColOf(kw), varName, sExpr, eExpr, pExpr, body);
            }else{
                errorAt(kw, "ts.parse.forof-only-unitfor", "logicsugar.ts.diag.forof_only_unitfor",
                    "for..of only supports unitfor(count, @unitType) or iterlinks() in LogicSugar");
            }
            return new TsAst.UnitForStmt(lineOf(kw), colOf(kw), endColOf(kw), varName, countExpr, typeExpr, unitMode, body);
        }

        // Standard C-style for (init; cond; update)
        TsAst.Stmt init = null;
        if(peekKind() != TsTokenBuffer.SEMI){
            if((peekKind() == TsTokenBuffer.KEYWORD && (peekText("let") || peekText("const") || peekText("var") || peekText("auto"))) || (lang == CodeLanguage.CPP && peekKind() == TsTokenBuffer.TYPE_KEYWORD)){
                init = parseVarOrDestructureDeclNoSemi();
            }else{
                TsAst.Expr initExpr = parseExpression();
                init = new TsAst.ExprStmt(initExpr.line, initExpr.column, initExpr.endColumn, initExpr);
            }
        }
        expect(TsTokenBuffer.SEMI, "ts.parse.expected-semi", "logicsugar.ts.diag.expected_token",
            "Expected '';'' after for initializer");

        TsAst.Expr cond = null;
        if(peekKind() != TsTokenBuffer.SEMI){
            cond = parseExpression();
        }
        expect(TsTokenBuffer.SEMI, "ts.parse.expected-semi", "logicsugar.ts.diag.expected_token",
            "Expected '';'' after for condition");

        TsAst.Expr update = null;
        if(peekKind() != TsTokenBuffer.RPAREN){
            update = parseExpression();
        }
        expect(TsTokenBuffer.RPAREN, "ts.parse.expected-rparen", "logicsugar.ts.diag.expected_token",
            "Expected '')'' after for clauses");
        TsAst.BlockStmt body = parseBlockOrSingle();
        return new TsAst.ForStmt(lineOf(kw), colOf(kw), endColOf(kw), init, cond, update, body);
    }

    private boolean looksLikeUnitFor(){
        int save = pos;
        if((peekKind() == TsTokenBuffer.KEYWORD && (peekText("const") || peekText("let") || peekText("var") || peekText("auto"))) || (lang == CodeLanguage.CPP && peekKind() == TsTokenBuffer.TYPE_KEYWORD)){
            advance();
        }
        if(!isIdentLike(peekKind(), pos)){
            pos = save;
            return false;
        }
        int lastTok = advance();
        while(pos + 1 < buf.count
            && buf.kinds[pos] == TsTokenBuffer.MINUS
            && buf.starts[pos] == buf.ends[lastTok]
            && buf.starts[pos + 1] == buf.ends[pos]
            && isHyphenWordSegment(buf.kinds[pos + 1])){
            advance();
            lastTok = advance();
        }
        if(lang != CodeLanguage.CPP && peekKind() == TsTokenBuffer.COLON){
            advance();
            if(peekKind() == TsTokenBuffer.IDENT || peekKind() == TsTokenBuffer.TYPE_KEYWORD) advance();
        }
        boolean isOf = (peekKind() == TsTokenBuffer.KEYWORD && peekText("of")) || (lang == CodeLanguage.CPP && peekKind() == TsTokenBuffer.COLON);
        pos = save;
        return isOf;
    }

    private TsAst.Stmt parseVarOrDestructureDeclNoSemi(){
        int kw = advance();
        boolean isConst = buf.equalsText(kw, "const");
        if(!isIdentLike(peekKind(), pos)){
            errorAtCurrent("ts.parse.expected-ident", "logicsugar.ts.diag.expected_ident", "Expected variable name");
            return new TsAst.ErrorStmt(lineOf(kw), colOf(kw), endColOf(kw), text(kw));
        }
        int nameTok = advance();
        String varName = consumeHyphenIdent(nameTok, true);
        TsAst.TypeRef type = null;
        if(peekKind() == TsTokenBuffer.COLON){
            type = parseTypeAnnotation();
        }
        TsAst.Expr init = null;
        if(peekKind() == TsTokenBuffer.ASSIGN){
            advance();
            init = parseExpression();
        }
        return new TsAst.VarDeclStmt(lineOf(kw), colOf(kw), endColOf(pos - 1), isConst, varName, type, init);
    }

    private TsAst.Stmt parseSwitch(){
        int kw = advance();
        expect(TsTokenBuffer.LPAREN, "ts.parse.expected-lparen", "logicsugar.ts.diag.expected_token",
            "Expected ''('' after ''switch''");
        TsAst.Expr value = parseExpression();
        expect(TsTokenBuffer.RPAREN, "ts.parse.expected-rparen", "logicsugar.ts.diag.expected_token",
            "Expected '')'' after switch value");
        expect(TsTokenBuffer.LBRACE, "ts.parse.expected-lbrace", "logicsugar.ts.diag.expected_token",
            "Expected ''{'' for switch body");
        TsAst.SwitchStmt sw = new TsAst.SwitchStmt(lineOf(kw), colOf(kw), endColOf(kw), value);
        while(!isAtEnd() && peekKind() != TsTokenBuffer.RBRACE){
            if(peekKind() == TsTokenBuffer.KEYWORD && peekText("case")){
                int cTok = advance();
                TsAst.Expr match = parseExpression();
                expect(TsTokenBuffer.COLON, "ts.parse.expected-colon", "logicsugar.ts.diag.expected_token",
                    "Expected '':'' after case value");
                TsAst.SwitchCase sc = new TsAst.SwitchCase(lineOf(cTok), colOf(cTok), endColOf(cTok), match);
                parseSwitchCaseBody(sc);
                sw.cases.add(sc);
            }else if(peekKind() == TsTokenBuffer.KEYWORD && peekText("default")){
                int dTok = advance();
                expect(TsTokenBuffer.COLON, "ts.parse.expected-colon", "logicsugar.ts.diag.expected_token",
                    "Expected '':'' after ''default''");
                TsAst.SwitchCase sc = new TsAst.SwitchCase(lineOf(dTok), colOf(dTok), endColOf(dTok), null);
                parseSwitchCaseBody(sc);
                sw.cases.add(sc);
            }else{
                errorAtCurrent("ts.parse.expected-case", "logicsugar.ts.diag.expected_case",
                    "Expected ''case'' or ''default'' inside switch");
                advance();
            }
        }
        expect(TsTokenBuffer.RBRACE, "ts.parse.expected-rbrace", "logicsugar.ts.diag.expected_token",
            "Expected ''}'' to close switch");
        return sw;
    }

    private void parseSwitchCaseBody(TsAst.SwitchCase sc){
        while(!isAtEnd() && peekKind() != TsTokenBuffer.RBRACE){
            if(peekKind() == TsTokenBuffer.KEYWORD && (peekText("case") || peekText("default"))){
                break;
            }
            int before = pos;
            TsAst.Stmt st = parseStatement();
            if(st != null) sc.body.add(st);
            if(pos == before && !isAtEnd()) advance();
        }
    }

    private TsAst.Stmt parseGoto(){
        int kw = advance(); // consume 'goto'
        String targetLabel = null;
        int targetIndex = -1;
        int endCol = endColOf(kw);
        if(peekKind() == TsTokenBuffer.NUMBER){
            int numTok = advance();
            endCol = endColOf(numTok);
            try{
                targetIndex = (int)Double.parseDouble(text(numTok));
            }catch(NumberFormatException ignored){
                targetIndex = 0;
            }
        }else if(isIdentLike(peekKind(), nextNonCommentPos())){
            int lblStart = nextNonCommentPos();
            targetLabel = consumeHyphenIdent(advance(), true);
            endCol = endColOf(Math.max(lblStart, pos - 1));
        }else{
            errorAtCurrent("ts.parse.goto-target", "logicsugar.ts.err.goto_target",
                "Expected label name or line index after ''goto''");
        }
        consumeOptionalSemi();
        return new TsAst.GotoStmt(lineOf(kw), colOf(kw), endCol, targetLabel, targetIndex, null);
    }

    private TsAst.Stmt parseReturn(){
        int kw = advance();
        TsAst.Expr value = null;
        if(!isAtEnd() && peekKind() != TsTokenBuffer.SEMI && peekKind() != TsTokenBuffer.RBRACE && !isNewLineBefore(pos)){
            value = parseExpression();
        }
        consumeOptionalSemi();
        return new TsAst.ReturnStmt(lineOf(kw), colOf(kw), endColOf(kw), value);
    }

    private TsAst.BlockStmt parseBlockOrSingle(){
        if(peekKind() == TsTokenBuffer.LBRACE){
            return parseBlock();
        }
        int start = Math.min(pos, Math.max(0, buf.count - 1));
        TsAst.BlockStmt block = new TsAst.BlockStmt(lineOf(start), colOf(start), endColOf(start));
        TsAst.Stmt single = parseStatement();
        if(single != null) block.statements.add(single);
        return block;
    }

    private TsAst.BlockStmt parseBlock(){
        int lb = advance(); // '{'
        TsAst.BlockStmt block = new TsAst.BlockStmt(lineOf(lb), colOf(lb), endColOf(lb));
        while(pos < buf.count){
            if(buf.kinds[pos] != TsTokenBuffer.COMMENT && peekKind() == TsTokenBuffer.RBRACE) break;
            int before = pos;
            TsAst.Stmt st = parseStatement();
            if(st != null) block.statements.add(st);
            if(pos == before && pos < buf.count){
                if(buf.kinds[pos] == TsTokenBuffer.COMMENT) pos++;
                else advance();
            }
        }
        expect(TsTokenBuffer.RBRACE, "ts.parse.expected-rbrace", "logicsugar.ts.diag.expected_token",
            "Expected ''}'' to close block");
        return block;
    }

    // ===== Pratt Expression Parser =====

    private TsAst.Expr parseExpression(){
        return parseAssignment();
    }

    private TsAst.Expr parseAssignment(){
        TsAst.Expr left = parseTernary();
        int k = peekKind();
        if(k == TsTokenBuffer.ASSIGN || k == TsTokenBuffer.PLUS_ASSIGN || k == TsTokenBuffer.MINUS_ASSIGN
            || k == TsTokenBuffer.STAR_ASSIGN || k == TsTokenBuffer.SLASH_ASSIGN || k == TsTokenBuffer.PERCENT_ASSIGN){
            int op = advance();
            TsAst.Expr right = parseAssignment();
            return new TsAst.AssignExpr(left.line, left.column, right.endColumn, k, text(op), left, right);
        }
        return left;
    }

    private TsAst.Expr parseTernary(){
        TsAst.Expr cond = parseBinary(1);
        if(peekKind() == TsTokenBuffer.QUESTION){
            advance();
            TsAst.Expr thenExpr = parseExpression();
            expect(TsTokenBuffer.COLON, "ts.parse.expected-colon", "logicsugar.ts.diag.expected_token",
                "Expected '':'' in conditional expression");
            TsAst.Expr elseExpr = parseTernary();
            return new TsAst.TernaryExpr(cond.line, cond.column, elseExpr.endColumn, cond, thenExpr, elseExpr);
        }
        if(lang == CodeLanguage.PYTHON && peekKind() == TsTokenBuffer.KEYWORD && peekText("if") && !isNewLineBefore(pos)){
            advance(); // if
            TsAst.Expr condExpr = parseBinary(1);
            if(peekKind() == TsTokenBuffer.KEYWORD && peekText("else")){
                advance();
                TsAst.Expr elseExpr = parseTernary();
                return new TsAst.TernaryExpr(cond.line, cond.column, elseExpr.endColumn, condExpr, cond, elseExpr);
            }
        }
        return cond;
    }

    private TsAst.Expr parseBinary(int minPrec){
        TsAst.Expr left = parseUnary();
        while(pos < buf.count){
            // Handle TypeScript 'expr as Type'
            if(peekKind() == TsTokenBuffer.KEYWORD && peekText("as")){
                advance();
                if(peekKind() == TsTokenBuffer.TYPE_KEYWORD || peekKind() == TsTokenBuffer.IDENT){
                    int t = advance();
                    left = new TsAst.TypeCastExpr(left.line, left.column, endColOf(t), left,
                        new TsAst.TypeRef(lineOf(t), colOf(t), endColOf(t), text(t), false));
                }
                continue;
            }
            int opKind = peekKind();
            int prec = precedence(opKind);
            if(prec < minPrec) break;
            int opTok = advance();
            String opText = text(opTok);
            if(lang == CodeLanguage.PYTHON && opKind == TsTokenBuffer.KEYWORD && "is".equals(opText)){
                if(peekKind() == TsTokenBuffer.BANG && peekText("not")){
                    advance();
                    opKind = TsTokenBuffer.STRICT_NEQ;
                    opText = "!==";
                }else{
                    opKind = TsTokenBuffer.STRICT_EQ;
                    opText = "===";
                }
            }
            int nextMin = (opKind == TsTokenBuffer.POW) ? prec : prec + 1;
            if(isAtEnd() || (lang == CodeLanguage.PYTHON && isNewLineBefore(pos))){
                errorAt(opTok, "ts.parse.expected-expr", "logicsugar.ts.diag.expected_expr",
                    "Expected expression after ''{0}''", opText);
                TsAst.Expr missing = new TsAst.MissingExpr(lineOf(opTok), endColOf(opTok), endColOf(opTok) + 1);
                left = new TsAst.BinaryExpr(left.line, left.column, missing.endColumn, opKind, opText, left, missing);
                break;
            }
            TsAst.Expr right = parseBinary(nextMin);
            left = new TsAst.BinaryExpr(left.line, left.column, right.endColumn, opKind, opText, left, right);
        }
        return left;
    }

    private boolean looksLikePythonTypedVarAfterColon(){
        int p = nextNonCommentPos();
        if(p >= buf.count || buf.kinds[p] != TsTokenBuffer.COLON) return false;
        int t = p + 1;
        while(t < buf.count && buf.kinds[t] == TsTokenBuffer.COMMENT) t++;
        if(t >= buf.count) return false;
        return buf.kinds[t] == TsTokenBuffer.TYPE_KEYWORD || (buf.kinds[t] == TsTokenBuffer.IDENT && buf.equalsText(t, "Final"));
    }

    private int precedence(int kind){
        if(lang == CodeLanguage.PYTHON && kind == TsTokenBuffer.KEYWORD && peekText("is")){
            return 6;
        }
        switch(kind){
            case TsTokenBuffer.OR_OR: return 1;
            case TsTokenBuffer.AND_AND: return 2;
            case TsTokenBuffer.PIPE: return 3;
            case TsTokenBuffer.CARET: return 4;
            case TsTokenBuffer.AMP: return 5;
            case TsTokenBuffer.EQ:
            case TsTokenBuffer.NEQ:
            case TsTokenBuffer.STRICT_EQ:
            case TsTokenBuffer.STRICT_NEQ: return 6;
            case TsTokenBuffer.LT:
            case TsTokenBuffer.LTE:
            case TsTokenBuffer.GT:
            case TsTokenBuffer.GTE: return 7;
            case TsTokenBuffer.SHL:
            case TsTokenBuffer.SHR:
            case TsTokenBuffer.USHR: return 8;
            case TsTokenBuffer.PLUS:
            case TsTokenBuffer.MINUS: return 9;
            case TsTokenBuffer.STAR:
            case TsTokenBuffer.SLASH:
            case TsTokenBuffer.SLASH_SLASH:
            case TsTokenBuffer.PERCENT:
            case TsTokenBuffer.PERCENT_PERCENT: return 10;
            case TsTokenBuffer.POW: return 11;
            default: return 0;
        }
    }

    private TsAst.Expr parseUnary(){
        int k = peekKind();
        if(k == TsTokenBuffer.MINUS || k == TsTokenBuffer.PLUS || k == TsTokenBuffer.BANG
            || k == TsTokenBuffer.TILDE || k == TsTokenBuffer.PLUS_PLUS || k == TsTokenBuffer.MINUS_MINUS){
            int op = advance();
            TsAst.Expr operand = parseUnary();
            return new TsAst.UnaryExpr(lineOf(op), colOf(op), operand.endColumn, k, text(op), operand, false);
        }
        return parsePostfix();
    }

    private TsAst.Expr parsePostfix(){
        TsAst.Expr expr = parsePrimary();
        while(!isAtEnd()){
            int k = peekKind();
            if(k == TsTokenBuffer.DOT || (lang == CodeLanguage.CPP && k == TsTokenBuffer.COLON_COLON)){
                int dot = advance();
                if(peekKind() == TsTokenBuffer.AT_IDENT){
                    int m = advance();
                    String raw = text(m);
                    String clean = raw.startsWith("@") ? raw.substring(1) : raw;
                    boolean incomplete = clean.isEmpty();
                    if(incomplete){
                        errorAt(m, "ts.parse.expected-member", "logicsugar.ts.diag.expected_member",
                            "Expected property name after ''.@''");
                    }
                    expr = new TsAst.MemberExpr(expr.line, expr.column, endColOf(m), expr, clean, true, incomplete);
                }else if(peekKind() == TsTokenBuffer.IDENT || peekKind() == TsTokenBuffer.TYPE_KEYWORD
                    || peekKind() == TsTokenBuffer.KEYWORD){
                    int m = advance();
                    String memberName = consumeHyphenSensorMember(m);
                    expr = new TsAst.MemberExpr(expr.line, expr.column, endColOf(pos - 1), expr, memberName, false, false);
                }else{
                    // Mid-typing recovery: `ucontrol.` -> IncompleteMemberExpr
                    errorAt(dot, "ts.parse.expected-member", "logicsugar.ts.diag.expected_member",
                        "Expected member name after ''.''");
                    expr = new TsAst.MemberExpr(expr.line, expr.column, endColOf(dot), expr, "", false, true);
                    break;
                }
            }else if(k == TsTokenBuffer.LT && expr instanceof TsAst.IdentExpr && looksLikeGenericCall()){
                advance(); // '<'
                TsAst.Expr typeArg = parsePrimary();
                if(peekKind() == TsTokenBuffer.GT) advance();
                if(peekKind() == TsTokenBuffer.LPAREN){
                    advance();
                    List<TsAst.Expr> args = new ArrayList<>();
                    args.add(typeArg);
                    while(!isAtEnd() && peekKind() != TsTokenBuffer.RPAREN && peekKind() != TsTokenBuffer.SEMI && peekKind() != TsTokenBuffer.RBRACE){
                        args.add(parseExpression());
                        if(peekKind() == TsTokenBuffer.COMMA){
                            advance();
                            if(peekKind() == TsTokenBuffer.RPAREN) break;
                        }else{
                            break;
                        }
                    }
                    int rp = peekKind() == TsTokenBuffer.RPAREN ? advance() : pos;
                    expr = new TsAst.CallExpr(expr.line, expr.column, endColOf(rp), expr, args, false);
                }
            }else if(k == TsTokenBuffer.LPAREN){
                int lp = advance();
                List<TsAst.Expr> args = new ArrayList<>();
                boolean incomplete = false;
                while(!isAtEnd() && peekKind() != TsTokenBuffer.RPAREN && peekKind() != TsTokenBuffer.SEMI && peekKind() != TsTokenBuffer.RBRACE){
                    args.add(parseExpression());
                    if(peekKind() == TsTokenBuffer.COMMA){
                        advance();
                        if(peekKind() == TsTokenBuffer.RPAREN) break;
                    }else{
                        break;
                    }
                }
                if(peekKind() == TsTokenBuffer.RPAREN){
                    int rp = advance();
                    expr = new TsAst.CallExpr(expr.line, expr.column, endColOf(rp), expr, args, false);
                }else{
                    incomplete = true;
                    errorAt(lp, "ts.parse.expected-rparen", "logicsugar.ts.diag.expected_token",
                        "Expected '')'' to close argument list");
                    expr = new TsAst.CallExpr(expr.line, expr.column, endColOf(lp), expr, args, incomplete);
                    break;
                }
            }else if(k == TsTokenBuffer.LBRACKET){
                advance();
                TsAst.Expr index = parseExpression();
                int rb = expect(TsTokenBuffer.RBRACKET, "ts.parse.expected-rbracket", "logicsugar.ts.diag.expected_token",
                    "Expected '']'' after index");
                expr = new TsAst.IndexExpr(expr.line, expr.column, rb >= 0 ? endColOf(rb) : index.endColumn, expr, index);
            }else if((k == TsTokenBuffer.PLUS_PLUS || k == TsTokenBuffer.MINUS_MINUS) && !isNewLineBefore(pos)){
                int op = advance();
                expr = new TsAst.UnaryExpr(expr.line, expr.column, endColOf(op), k, text(op), expr, true);
            }else{
                break;
            }
        }
        return expr;
    }

    private TsAst.Expr parsePrimary(){
        skipComments();
        if(isAtEnd()){
            int errTok = Math.max(0, buf.count - 1);
            if(buf.count > 0){
                errorAt(errTok, "ts.parse.expected-expr", "logicsugar.ts.diag.expected_expr",
                    "Expected expression, got end of file");
            }
            int line = Math.max(1, buf.lineCount);
            return new TsAst.MissingExpr(line, 1, 2);
        }
        int k = peekKind();
        int tok = pos;
        switch(k){
            case TsTokenBuffer.NUMBER:
                advance();
                return new TsAst.NumberLit(lineOf(tok), colOf(tok), endColOf(tok), text(tok));
            case TsTokenBuffer.STRING:
                advance();
                String raw = text(tok);
                return new TsAst.StringLit(lineOf(tok), colOf(tok), endColOf(tok), raw, unquote(raw));
            case TsTokenBuffer.BOOL:
                advance();
                return new TsAst.BoolLit(lineOf(tok), colOf(tok), endColOf(tok), buf.equalsText(tok, "true") || buf.equalsText(tok, "True"));
            case TsTokenBuffer.NULL:
                advance();
                return new TsAst.NullLit(lineOf(tok), colOf(tok), endColOf(tok));
            case TsTokenBuffer.COLOR:
                advance();
                return new TsAst.ColorLit(lineOf(tok), colOf(tok), endColOf(tok), text(tok));
            case TsTokenBuffer.AT_IDENT:
                advance();
                return new TsAst.AtIdentExpr(lineOf(tok), colOf(tok), endColOf(tok), text(tok));
            case TsTokenBuffer.IDENT:
            case TsTokenBuffer.TYPE_KEYWORD: {
                advance();
                String merged = consumeHyphenIdent(tok, false);
                return new TsAst.IdentExpr(lineOf(tok), colOf(tok), endColOf(pos - 1), merged);
            }
            case TsTokenBuffer.KEYWORD:
                if(peekText("await") || peekText("co_await")){
                    int aw = advance();
                    TsAst.Expr target = parsePostfix();
                    TsAst.Expr fnRef = target;
                    if(target instanceof TsAst.CallExpr c) fnRef = c.callee;
                    List<TsAst.Expr> aArgs = new ArrayList<>();
                    aArgs.add(fnRef);
                    return new TsAst.CallExpr(lineOf(aw), colOf(aw), target.endColumn,
                        new TsAst.IdentExpr(lineOf(aw), colOf(aw), endColOf(aw), "__await"), aArgs, false);
                }
                if(isContextualIdent(tok)){
                    advance();
                    return new TsAst.IdentExpr(lineOf(tok), colOf(tok), endColOf(tok), text(tok));
                }
                errorAtCurrent("ts.parse.expected-expr", "logicsugar.ts.diag.expected_expr", "Expected expression, got ''{0}''", text(tok));
                return new TsAst.MissingExpr(lineOf(tok), colOf(tok), endColOf(tok));
            case TsTokenBuffer.LPAREN:
                advance();
                TsAst.Expr inner = parseExpression();
                expect(TsTokenBuffer.RPAREN, "ts.parse.expected-rparen", "logicsugar.ts.diag.expected_token",
                    "Expected '')''");
                return inner;
            default:
                errorAtCurrent("ts.parse.expected-expr", "logicsugar.ts.diag.expected_expr",
                    "Expected expression, got ''{0}''", text(tok));
                return new TsAst.MissingExpr(lineOf(tok), colOf(tok), endColOf(tok));
        }
    }

    private String unquote(String raw){
        if(raw.length() < 2) return raw;
        char q = raw.charAt(0);
        int end = (raw.charAt(raw.length() - 1) == q) ? raw.length() - 1 : raw.length();
        StringBuilder sb = new StringBuilder(end - 1);
        for(int i = 1; i < end; i++){
            char c = raw.charAt(i);
            if(c == '\\' && i + 1 < end){
                char n = raw.charAt(++i);
                switch(n){
                    case 'n': sb.append('\n'); break;
                    case 't': sb.append('\t'); break;
                    case 'r': sb.append('\r'); break;
                    case '\\': sb.append('\\'); break;
                    case '"': sb.append('"'); break;
                    case '\'': sb.append('\''); break;
                    default: sb.append('\\').append(n); break;
                }
            }else{
                sb.append(c);
            }
        }
        return sb.toString();
    }

    // ===== Helpers =====

    private void skipComments(){
        while(pos < buf.count && buf.kinds[pos] == TsTokenBuffer.COMMENT){
            pos++;
        }
    }

    private int nextNonCommentPos(){
        int p = pos;
        while(p < buf.count && buf.kinds[p] == TsTokenBuffer.COMMENT) p++;
        return p;
    }

    private boolean isAtEnd(){
        return nextNonCommentPos() >= buf.count;
    }

    private int peekKind(){
        int p = nextNonCommentPos();
        return p < buf.count ? buf.kinds[p] : TsTokenBuffer.EOF;
    }

    private boolean peekText(String lit){
        int p = nextNonCommentPos();
        return p < buf.count && buf.equalsText(p, lit);
    }

    private int advance(){
        skipComments();
        int cur = pos;
        if(pos < buf.count) pos++;
        return cur;
    }

    private void consumeOptionalSemi(){
        if(pos < buf.count && buf.kinds[pos] == TsTokenBuffer.SEMI){
            pos++;
        }
    }

    private int expect(int kind, String code, String bundleKey, String fallback, Object... args){
        if(peekKind() == kind){
            return advance();
        }
        errorAtCurrent(code, bundleKey, fallback, args);
        return -1;
    }

    private boolean isNewLineBefore(int tokenIdx){
        if(tokenIdx <= 0 || tokenIdx >= buf.count) return false;
        int prev = tokenIdx - 1;
        while(prev > 0 && buf.kinds[prev] == TsTokenBuffer.COMMENT) prev--;
        return buf.lineOf(buf.starts[tokenIdx]) > buf.lineOf(buf.ends[prev]);
    }

    /** Pre-scans declarations and assignment LHS for both simple and hyphenated variable names. */
    private void prescanDeclaredHyphenIdents(){
        for(int i = 0; i < buf.count; i++){
            int k = buf.kinds[i];
            if(k != TsTokenBuffer.IDENT && k != TsTokenBuffer.TYPE_KEYWORD) continue;

            boolean afterDeclKw = i > 0 && (
                (buf.kinds[i - 1] == TsTokenBuffer.KEYWORD
                    && (buf.equalsText(i - 1, "let") || buf.equalsText(i - 1, "const") || buf.equalsText(i - 1, "var") || buf.equalsText(i - 1, "auto")))
                || buf.kinds[i - 1] == TsTokenBuffer.TYPE_KEYWORD);

            if(i + 2 < buf.count
                && buf.kinds[i + 1] == TsTokenBuffer.MINUS && buf.starts[i + 1] == buf.ends[i]
                && buf.starts[i + 2] == buf.ends[i + 1] && isHyphenWordSegment(buf.kinds[i + 2])){
                int scan = i + 1;
                int lastTok = i;
                StringBuilder sb = new StringBuilder(text(i));
                while(scan + 1 < buf.count
                    && buf.kinds[scan] == TsTokenBuffer.MINUS
                    && buf.starts[scan] == buf.ends[lastTok]
                    && buf.starts[scan + 1] == buf.ends[scan]
                    && isHyphenWordSegment(buf.kinds[scan + 1])){
                    sb.append('-').append(text(scan + 1));
                    lastTok = scan + 1;
                    scan += 2;
                }
                int nextPos = scan;
                while(nextPos < buf.count && buf.kinds[nextPos] == TsTokenBuffer.COMMENT) nextPos++;
                int nk = nextPos < buf.count ? buf.kinds[nextPos] : TsTokenBuffer.EOF;
                boolean beforeAssign = (nk == TsTokenBuffer.ASSIGN || nk == TsTokenBuffer.PLUS_ASSIGN
                    || nk == TsTokenBuffer.MINUS_ASSIGN || nk == TsTokenBuffer.STAR_ASSIGN
                    || nk == TsTokenBuffer.SLASH_ASSIGN || nk == TsTokenBuffer.PERCENT_ASSIGN);
                if(!beforeAssign && (nk == TsTokenBuffer.COMMA || nk == TsTokenBuffer.RBRACKET)){
                    int line0 = lineOf(i);
                    boolean isIndexExpr = false;
                    int bScan = i - 1;
                    while(bScan >= 0 && lineOf(bScan) == line0){
                        int bk = buf.kinds[bScan];
                        if(bk == TsTokenBuffer.LBRACKET){
                            int prev = bScan - 1;
                            if(prev >= 0 && lineOf(prev) == line0){
                                int pk = buf.kinds[prev];
                                if(pk == TsTokenBuffer.IDENT || pk == TsTokenBuffer.TYPE_KEYWORD
                                    || pk == TsTokenBuffer.AT_IDENT || pk == TsTokenBuffer.RBRACKET
                                    || pk == TsTokenBuffer.RPAREN || pk == TsTokenBuffer.NUMBER
                                    || pk == TsTokenBuffer.STRING){
                                    isIndexExpr = true;
                                }
                            }
                            break;
                        }
                        if(bk == TsTokenBuffer.ASSIGN || bk == TsTokenBuffer.SEMI || bk == TsTokenBuffer.LBRACE) break;
                        bScan--;
                    }
                    if(!isIndexExpr){
                        int kScan = nextPos;
                        while(kScan < buf.count && lineOf(kScan) == line0){
                            int tk = buf.kinds[kScan];
                            if(tk == TsTokenBuffer.ASSIGN){ beforeAssign = true; break; }
                            if(tk == TsTokenBuffer.LPAREN || tk == TsTokenBuffer.RPAREN || tk == TsTokenBuffer.SEMI) break;
                            kScan++;
                        }
                    }
                }
                if(afterDeclKw || beforeAssign){
                    declaredHyphenIdents.add(sb.toString());
                }
                i = lastTok;
                continue;
            }

            // Record simple declared variables / assignment LHS so `x2-x1` or `a-cell1` is never misread as a building
            int nextPos = i + 1;
            while(nextPos < buf.count && buf.kinds[nextPos] == TsTokenBuffer.COMMENT) nextPos++;
            int nk = nextPos < buf.count ? buf.kinds[nextPos] : TsTokenBuffer.EOF;
            boolean beforeAssign = (nk == TsTokenBuffer.ASSIGN || nk == TsTokenBuffer.PLUS_ASSIGN
                || nk == TsTokenBuffer.MINUS_ASSIGN || nk == TsTokenBuffer.STAR_ASSIGN
                || nk == TsTokenBuffer.SLASH_ASSIGN || nk == TsTokenBuffer.PERCENT_ASSIGN);
            if(afterDeclKw || beforeAssign){
                declaredSimpleIdents.add(text(i));
            }
        }
    }

    private String consumeHyphenSensorMember(int memberTok){
        String base = text(memberTok);
        if(pos >= buf.count || buf.kinds[pos] != TsTokenBuffer.MINUS || buf.starts[pos] != buf.ends[memberTok]){
            return base;
        }
        int scan = pos;
        int lastTok = memberTok;
        StringBuilder sb = new StringBuilder(base);
        while(scan + 1 < buf.count
            && buf.kinds[scan] == TsTokenBuffer.MINUS
            && buf.starts[scan] == buf.ends[lastTok]
            && buf.starts[scan + 1] == buf.ends[scan]
            && isHyphenWordSegment(buf.kinds[scan + 1])){
            sb.append('-').append(text(scan + 1));
            lastTok = scan + 1;
            scan += 2;
        }
        String candidate = sb.toString();
        if(lastTok != memberTok && TsCatalog.isSensorProperty(candidate)){
            pos = scan;
            return candidate;
        }
        return base;
    }

    private String consumeHyphenIdent(int startTok, boolean forceDeclaration){
        String base = text(startTok);
        if(pos >= buf.count || buf.kinds[pos] != TsTokenBuffer.MINUS) return base;
        if(buf.starts[pos] != buf.ends[startTok]) return base;

        // Only merge non-numeric word segments (never pure NUMBER tokens like `count-1` or `hp-1.5`!)
        int scan = pos;
        int lastTok = startTok;
        StringBuilder sb = new StringBuilder(base);
        while(scan + 1 < buf.count
            && buf.kinds[scan] == TsTokenBuffer.MINUS
            && buf.starts[scan] == buf.ends[lastTok]
            && buf.starts[scan + 1] == buf.ends[scan]
            && isHyphenWordSegment(buf.kinds[scan + 1])){
            sb.append('-').append(text(scan + 1));
            lastTok = scan + 1;
            scan += 2;
        }
        if(lastTok == startTok) return base;

        String candidate = sb.toString();
        if(forceDeclaration){
            pos = scan;
            declaredHyphenIdents.add(candidate);
            return candidate;
        }

        int nextPos = scan;
        while(nextPos < buf.count && buf.kinds[nextPos] == TsTokenBuffer.COMMENT) nextPos++;
        int nextKind = nextPos < buf.count ? buf.kinds[nextPos] : TsTokenBuffer.EOF;

        boolean isAssignLhs = (nextKind == TsTokenBuffer.ASSIGN || nextKind == TsTokenBuffer.PLUS_ASSIGN
            || nextKind == TsTokenBuffer.MINUS_ASSIGN || nextKind == TsTokenBuffer.STAR_ASSIGN
            || nextKind == TsTokenBuffer.SLASH_ASSIGN || nextKind == TsTokenBuffer.PERCENT_ASSIGN);
        boolean isKnownDeclared = declaredHyphenIdents.contains(candidate);
        boolean bothSidesDeclaredVar = declaredSimpleIdents.contains(base) && declaredSimpleIdents.contains(text(lastTok));
        boolean isBuildingName = !bothSidesDeclaredVar && looksLikeMindustryBuilding(candidate);

        if(isAssignLhs || isKnownDeclared || isBuildingName){
            pos = scan;
            if(isAssignLhs) declaredHyphenIdents.add(candidate);
            return candidate;
        }
        return base;
    }

    private static boolean isHyphenWordSegment(int kind){
        return kind == TsTokenBuffer.IDENT || kind == TsTokenBuffer.TYPE_KEYWORD
            || kind == TsTokenBuffer.KEYWORD || kind == TsTokenBuffer.BOOL
            || kind == TsTokenBuffer.NULL;
    }

    private static final java.util.Set<String> KNOWN_HYPHEN_BLOCKS = new java.util.HashSet<>(java.util.Arrays.asList(
        "memory-cell", "memory-bank", "logic-display", "large-logic-display", "tile-logic-display",
        "micro-processor", "logic-processor", "hyper-processor", "world-processor", "world-cell", "world-message", "world-switch",
        "reinforced-message", "reinforced-vault", "reinforced-container", "reinforced-liquid-container", "reinforced-liquid-tank",
        "item-source", "item-void", "liquid-source", "liquid-void", "power-source", "power-void", "heat-source",
        "power-node", "power-node-large", "surge-tower", "battery-large", "solar-panel", "solar-panel-large",
        "beam-node", "beam-tower", "beam-link",
        "combustion-generator", "thermal-generator", "steam-generator", "differential-generator", "rtg-generator",
        "thorium-reactor", "impact-reactor", "turbine-condenser", "chemical-combustion-chamber", "pyrolysis-generator",
        "flux-reactor", "neoplasia-reactor",
        "mechanical-drill", "pneumatic-drill", "laser-drill", "airblast-drill", "water-extractor", "oil-extractor",
        "cliff-crusher", "plasma-bore", "large-plasma-bore", "impact-drill", "eruption-drill",
        "graphite-press", "multi-press", "silicon-smelter", "silicon-crucible", "kiln", "plastanium-compressor",
        "phase-weaver", "surge-smelter", "cryofluid-mixer", "pyratite-mixer", "blast-mixer", "spore-press",
        "coal-centrifuge", "silicon-arc-furnace", "electrolyzer", "atmospheric-concentrator", "oxidation-chamber",
        "electric-heater", "slag-heater", "phase-heater", "heat-redirector", "heat-router", "slag-incinerator",
        "carbide-crucible", "slag-centrifuge", "surge-crucible", "cyanogen-synthesizer", "phase-synthesizer",
        "liquid-container", "liquid-tank", "liquid-router", "liquid-junction", "bridge-conduit", "phase-conduit",
        "plated-conduit", "pulse-conduit", "reinforced-conduit", "reinforced-pump", "reinforced-bridge-conduit",
        "reinforced-liquid-router", "reinforced-liquid-junction", "rotary-pump", "impulse-pump",
        "titanium-conveyor", "plastanium-conveyor", "armored-conveyor", "bridge-conveyor", "phase-conveyor",
        "overflow-gate", "underflow-gate", "inverted-sorter", "mass-driver", "duct-bridge", "duct-router",
        "duct-unloader", "surge-conveyor", "surge-router", "armored-duct", "overflow-duct", "underflow-duct",
        "payload-conveyor", "payload-router", "payload-loader", "payload-unloader", "payload-mass-driver",
        "large-payload-mass-driver", "payload-source", "payload-void",
        "ground-factory", "air-factory", "naval-factory", "additive-reconstructor", "multiplicative-reconstructor",
        "exponential-reconstructor", "tetrative-reconstructor", "tank-fabricator", "ship-fabricator", "mech-fabricator",
        "tank-refabricator", "mech-refabricator", "ship-refabricator", "prime-refabricator",
        "tank-assembler", "ship-assembler", "mech-assembler", "basic-assembler-module", "unit-repair-tower",
        "unit-cargo-loader", "unit-cargo-unload-point",
        "repair-point", "repair-turret", "mend-projector", "overdrive-projector", "overdrive-dome",
        "force-projector", "shock-mine", "build-tower", "regen-projector", "launch-pad", "interplanetary-accelerator",
        "copper-wall-large", "titanium-wall-large", "plastanium-wall-large", "thorium-wall-large",
        "phase-wall-large", "surge-wall-large", "beryllium-wall-large", "tungsten-wall-large", "carbide-wall-large",
        "shielded-wall", "door-large", "core-shard", "core-foundation", "core-nucleus", "core-bastion", "core-citadel", "core-acropolis"
    ));

    private static boolean looksLikeMindustryBuilding(String full){
        if(full == null || full.length() < 5) return false;
        int end = full.length();
        while(end > 0 && full.charAt(end - 1) >= '0' && full.charAt(end - 1) <= '9') end--;
        if(end == full.length() || end < 3) return false; // must end with >=1 digit
        String prefix = full.substring(0, end);
        if(prefix.indexOf('-') < 0) return false;
        if(KNOWN_HYPHEN_BLOCKS.contains(prefix)) return true;
        try{
            if(mindustry.Vars.content != null && mindustry.Vars.content.blocks() != null){
                return mindustry.Vars.content.block(prefix) != null;
            }
        }catch(Throwable ignored){
        }
        return false;
    }

    private void synchronizeStatement(){
        while(!isAtEnd()){
            int k = peekKind();
            if(k == TsTokenBuffer.SEMI){
                advance();
                return;
            }
            if(k == TsTokenBuffer.RBRACE) return;
            if(k == TsTokenBuffer.KEYWORD){
                if(peekText("let") || peekText("const") || peekText("var") || peekText("function")
                    || peekText("if") || peekText("while") || peekText("for") || peekText("switch")
                    || peekText("return") || peekText("break") || peekText("continue")){
                    return;
                }
            }
            advance();
        }
    }

    private void errorAtCurrent(String code, String bundleKey, String fallback, Object... args){
        if(diagnostics == null) return;
        if(pos < buf.count){
            errorAt(pos, code, bundleKey, fallback, args);
        }else{
            int line = Math.max(1, buf.lineCount);
            int col = buf.source.length() - buf.lineStarts[line - 1] + 1;
            diagnostics.add(TsDiagnostic.error(line, col, col + 1, code, bundleKey, fallback, args));
        }
    }

    private void errorAt(int tok, String code, String bundleKey, String fallback, Object... args){
        if(diagnostics == null) return;
        diagnostics.add(TsDiagnostic.error(lineOf(tok), colOf(tok), endColOf(tok), code, bundleKey, fallback, args));
    }

    private int lineOf(int tok){
        if(tok < 0 || tok >= buf.count) return Math.max(1, buf.lineCount);
        return buf.lineOf(buf.starts[tok]);
    }

    private int colOf(int tok){
        if(tok < 0 || tok >= buf.count) return 1;
        return buf.colOf(buf.starts[tok]);
    }

    private int endColOf(int tok){
        if(tok < 0 || tok >= buf.count) return 2;
        int s = buf.starts[tok];
        int e = buf.ends[tok];
        int line = buf.lineOf(s);
        int endLine = buf.lineOf(Math.max(s, e - 1));
        if(endLine != line) return colOf(tok) + 1;
        return buf.colOf(s) + Math.max(1, e - s);
    }

    private String text(int tok){
        return buf.text(tok);
    }
    private boolean isIdentLike(int kind, int tokIdx){
        return kind == TsTokenBuffer.IDENT || kind == TsTokenBuffer.TYPE_KEYWORD
            || (kind == TsTokenBuffer.KEYWORD && isContextualIdent(tokIdx));
    }

    private boolean isContextualIdent(int tokIdx){
        return tokIdx >= 0 && tokIdx < buf.count
            && (buf.equalsText(tokIdx, "type") || buf.equalsText(tokIdx, "of") || buf.equalsText(tokIdx, "as"));
    }

    // ===== C++ Declarations & Functions =====

    private boolean looksLikeCppDeclOrFunc(){
        int save = pos;
        if(peekKind() == TsTokenBuffer.KEYWORD && peekText("const")) advance();
        if(peekKind() != TsTokenBuffer.TYPE_KEYWORD && !(peekKind() == TsTokenBuffer.KEYWORD && peekText("auto"))){
            pos = save;
            return false;
        }
        advance();
        if(peekKind() == TsTokenBuffer.LBRACKET){
            pos = save;
            return true; // auto [a, b] = ...
        }
        boolean ok = isIdentLike(peekKind(), pos);
        pos = save;
        return ok;
    }

    private TsAst.Stmt parseCppDeclOrFunc(){
        int startTok = pos;
        boolean isConst = false;
        if(peekKind() == TsTokenBuffer.KEYWORD && peekText("const")){
            isConst = true;
            advance();
        }
        int typeTok = advance();
        String typeName = text(typeTok);
        if(peekKind() == TsTokenBuffer.LBRACKET){
            return parseDestructureAssign(true, isConst);
        }
        int nameTok = advance();
        String name = consumeHyphenIdent(nameTok, true);
        int nameEndTok = pos - 1;
        // Function definition: `int add(int a, int b) { ... }`
        if(peekKind() == TsTokenBuffer.LPAREN){
            advance(); // '('
            List<TsAst.Param> params = new ArrayList<>();
            while(!isAtEnd() && peekKind() != TsTokenBuffer.RPAREN && peekKind() != TsTokenBuffer.LBRACE){
                TsAst.TypeRef pType = null;
                if(peekKind() == TsTokenBuffer.KEYWORD && peekText("const")) advance();
                if(peekKind() == TsTokenBuffer.TYPE_KEYWORD || (peekKind() == TsTokenBuffer.KEYWORD && peekText("auto"))){
                    int pt = advance();
                    pType = new TsAst.TypeRef(lineOf(pt), colOf(pt), endColOf(pt), normalizeCppType(text(pt)), false);
                }
                if(isIdentLike(peekKind(), pos)){
                    int pn = advance();
                    String pName = consumeHyphenIdent(pn, true);
                    int pEnd = Math.max(pn, pos - 1);
                    params.add(new TsAst.Param(lineOf(pn), colOf(pn), endColOf(pEnd), pName, pType));
                }else{
                    advance();
                }
                if(peekKind() == TsTokenBuffer.COMMA) advance();
                else break;
            }
            expect(TsTokenBuffer.RPAREN, "ts.parse.expected-rparen", "logicsugar.ts.diag.expected_token", "Expected '')''");
            TsAst.BlockStmt body = parseBlockOrSingle();
            TsAst.TypeRef retRef = "auto".equals(typeName) ? null
                : new TsAst.TypeRef(lineOf(typeTok), colOf(typeTok), endColOf(typeTok), normalizeCppType(typeName), false);
            return new TsAst.FuncDeclStmt(lineOf(startTok), colOf(startTok), endColOf(nameTok), name, params, retRef, body);
        }
        // Variable declaration: `int x = 0;`
        TsAst.Expr init = null;
        if(peekKind() == TsTokenBuffer.ASSIGN){
            advance();
            init = parseExpression();
        }
        consumeOptionalSemi();
        TsAst.TypeRef tr = "auto".equals(typeName) ? null
            : new TsAst.TypeRef(lineOf(typeTok), colOf(typeTok), endColOf(typeTok), normalizeCppType(typeName), false);
        return new TsAst.VarDeclStmt(lineOf(startTok), colOf(startTok), endColOf(nameEndTok), isConst, name, tr, init);
    }

    private static String normalizeCppType(String t){
        if("int".equals(t) || "double".equals(t) || "float".equals(t)) return "number";
        if("bool".equals(t)) return "boolean";
        if("str".equals(t)) return "string";
        if("auto".equals(t)) return "any";
        return t;
    }

    // ===== Python Indentation-Based Statements =====

    private boolean looksLikePythonTupleAssign(){
        int save = pos;
        if(!isIdentLike(peekKind(), pos)) return false;
        int line = lineOf(pos);
        skipHyphenTail(advance());
        if(peekKind() != TsTokenBuffer.COMMA){ pos = save; return false; }
        while(!isAtEnd() && lineOf(pos) == line && peekKind() == TsTokenBuffer.COMMA){
            advance();
            if(!isIdentLike(peekKind(), pos)){ pos = save; return false; }
            skipHyphenTail(advance());
        }
        boolean ok = !isAtEnd() && lineOf(pos) == line && peekKind() == TsTokenBuffer.ASSIGN;
        pos = save;
        return ok;
    }

    private TsAst.Stmt parsePythonTupleAssign(){
        int startTok = pos;
        List<String> targets = new ArrayList<>();
        targets.add(consumeHyphenIdent(advance(), true));
        while(peekKind() == TsTokenBuffer.COMMA){
            advance();
            targets.add(consumeHyphenIdent(advance(), true));
        }
        expect(TsTokenBuffer.ASSIGN, "ts.parse.expected-assign", "logicsugar.ts.diag.expected_token", "Expected ''=''");
        TsAst.Expr init = parseExpression();
        consumeOptionalSemi();
        return new TsAst.DestructureDeclStmt(lineOf(startTok), colOf(startTok), endColOf(startTok), true, false, targets, init);
    }

    private boolean looksLikePythonTypedVar(){
        int save = pos;
        if(!isIdentLike(peekKind(), pos)) return false;
        int line = lineOf(pos);
        advance();
        boolean ok = false;
        if(!isAtEnd() && lineOf(pos) == line && peekKind() == TsTokenBuffer.COLON){
            advance();
            // Only treat as Python typed var when followed on the same line by a known type name (e.g. `x: int = 1`)
            if(!isAtEnd() && lineOf(pos) == line){
                int tk = peekKind();
                String tName = text(pos);
                ok = tk == TsTokenBuffer.TYPE_KEYWORD || TsCatalog.TYPE_KEYWORDS.contains(tName)
                    || "int".equals(tName) || "float".equals(tName) || "str".equals(tName)
                    || "bool".equals(tName) || "Final".equals(tName);
            }
        }
        pos = save;
        return ok;
    }

    private TsAst.Stmt parsePythonTypedVar(){
        int nameTok = advance();
        String name = text(nameTok);
        TsAst.TypeRef tr = parseTypeAnnotation();
        if(tr != null && !tr.missing){
            tr = new TsAst.TypeRef(tr.line, tr.column, tr.endColumn, normalizeCppType(tr.name), false);
        }
        TsAst.Expr init = null;
        if(peekKind() == TsTokenBuffer.ASSIGN){
            advance();
            init = parseExpression();
        }
        consumeOptionalSemi();
        boolean isFinal = tr != null && "Final".equals(tr.name);
        return new TsAst.VarDeclStmt(lineOf(nameTok), colOf(nameTok), endColOf(nameTok), isFinal, name, isFinal ? null : tr, init);
    }

    private TsAst.BlockStmt parsePythonSuite(int headerIndent, int headerLine){
        TsAst.BlockStmt block = new TsAst.BlockStmt(headerLine, headerIndent, headerIndent + 1);
        // Skip only inline trailing comments on the header line (e.g. `if x > 0: # note`)
        while(pos < buf.count && buf.kinds[pos] == TsTokenBuffer.COMMENT && lineOf(pos) == headerLine){
            pos++;
        }
        if(pos >= buf.count) return block;
        // Same-line single statement: `if x > 0: print(x)`
        if(lineOf(pos) == headerLine){
            TsAst.Stmt single = parseStatement();
            if(single != null) block.statements.add(single);
            return block;
        }
        // Determine bodyIndent from the first non-comment token (or comment if comment-only at EOF)
        int probe = pos;
        while(probe < buf.count && buf.kinds[probe] == TsTokenBuffer.COMMENT) probe++;
        int bodyIndent = probe < buf.count ? colOf(probe) : colOf(pos);
        if(bodyIndent <= headerIndent){
            return block;
        }
        int guard = 0;
        while(pos < buf.count && guard++ < 10000){
            int nextCode = pos;
            while(nextCode < buf.count && buf.kinds[nextCode] == TsTokenBuffer.COMMENT) nextCode++;
            if(buf.kinds[pos] == TsTokenBuffer.COMMENT){
                if(colOf(pos) < bodyIndent && (nextCode >= buf.count || colOf(nextCode) < bodyIndent)) break;
            }else{
                if(colOf(pos) < bodyIndent) break;
            }
            int before = pos;
            TsAst.Stmt st = parseStatement();
            if(st != null) block.statements.add(st);
            if(pos == before && pos < buf.count){
                if(buf.kinds[pos] == TsTokenBuffer.COMMENT) pos++;
                else advance();
            }
        }
        return block;
    }

    private TsAst.Stmt parsePythonDef(){
        int kw = advance(); // def
        int headerIndent = colOf(kw);
        int headerLine = lineOf(kw);
        String name = "";
        int nameTok = kw;
        if(isIdentLike(peekKind(), pos)){
            nameTok = advance();
            name = text(nameTok);
        }else{
            errorAtCurrent("ts.parse.expected-func-name", "logicsugar.ts.diag.expected_func_name", "Expected function name");
        }
        expect(TsTokenBuffer.LPAREN, "ts.parse.expected-lparen", "logicsugar.ts.diag.expected_token", "Expected ''(''");
        List<TsAst.Param> params = new ArrayList<>();
        while(!isAtEnd() && peekKind() != TsTokenBuffer.RPAREN && peekKind() != TsTokenBuffer.COLON){
            if(isIdentLike(peekKind(), pos)){
                int pt = advance();
                String pName = consumeHyphenIdent(pt, true);
                int pEnd = Math.max(pt, pos - 1);
                TsAst.TypeRef pType = null;
                if(peekKind() == TsTokenBuffer.COLON){
                    TsAst.TypeRef raw = parseTypeAnnotation();
                    pType = raw.missing ? raw : new TsAst.TypeRef(raw.line, raw.column, raw.endColumn, normalizeCppType(raw.name), false);
                }
                params.add(new TsAst.Param(lineOf(pt), colOf(pt), endColOf(pEnd), pName, pType));
            }else{
                advance();
            }
            if(peekKind() == TsTokenBuffer.COMMA) advance();
            else break;
        }
        expect(TsTokenBuffer.RPAREN, "ts.parse.expected-rparen", "logicsugar.ts.diag.expected_token", "Expected '')''");
        TsAst.TypeRef retType = null;
        if(peekKind() == TsTokenBuffer.THIN_ARROW){
            advance();
            if(isIdentLike(peekKind(), pos) || peekKind() == TsTokenBuffer.NULL){
                int rt = advance();
                String rName = "None".equals(text(rt)) ? "void" : normalizeCppType(text(rt));
                retType = new TsAst.TypeRef(lineOf(rt), colOf(rt), endColOf(rt), rName, false);
            }
        }
        expect(TsTokenBuffer.COLON, "ts.parse.expected-colon", "logicsugar.ts.diag.expected_token", "Expected '':'' after def header");
        TsAst.BlockStmt body = parsePythonSuite(headerIndent, headerLine);
        return new TsAst.FuncDeclStmt(headerLine, headerIndent, endColOf(nameTok), name, params, retType, body);
    }

    private TsAst.Stmt parsePythonIf(){
        int kw = advance(); // if
        int headerIndent = colOf(kw);
        int headerLine = lineOf(kw);
        TsAst.Expr cond = parseExpression();
        expect(TsTokenBuffer.COLON, "ts.parse.expected-colon", "logicsugar.ts.diag.expected_token", "Expected '':'' after if condition");
        TsAst.BlockStmt thenBranch = parsePythonSuite(headerIndent, headerLine);
        TsAst.IfStmt stmt = new TsAst.IfStmt(headerLine, headerIndent, endColOf(kw), cond, thenBranch);

        while(!isAtEnd() && colOf(pos) == headerIndent && peekKind() == TsTokenBuffer.KEYWORD && peekText("elif")){
            int ekw = advance();
            int eLine = lineOf(ekw);
            TsAst.Expr eCond = parseExpression();
            expect(TsTokenBuffer.COLON, "ts.parse.expected-colon", "logicsugar.ts.diag.expected_token", "Expected '':'' after elif condition");
            TsAst.BlockStmt eBody = parsePythonSuite(headerIndent, eLine);
            stmt.elseIfs.add(new TsAst.ElseIfBranch(eLine, headerIndent, endColOf(ekw), eCond, eBody));
        }
        if(!isAtEnd() && colOf(pos) == headerIndent && peekKind() == TsTokenBuffer.KEYWORD && peekText("else")){
            int elkw = advance();
            int elLine = lineOf(elkw);
            expect(TsTokenBuffer.COLON, "ts.parse.expected-colon", "logicsugar.ts.diag.expected_token", "Expected '':'' after else");
            stmt.elseBranch = parsePythonSuite(headerIndent, elLine);
        }
        return stmt;
    }

    private TsAst.Stmt parsePythonWhile(){
        int kw = advance();
        int headerIndent = colOf(kw);
        int headerLine = lineOf(kw);
        TsAst.Expr cond = parseExpression();
        expect(TsTokenBuffer.COLON, "ts.parse.expected-colon", "logicsugar.ts.diag.expected_token", "Expected '':'' after while condition");
        TsAst.BlockStmt body = parsePythonSuite(headerIndent, headerLine);
        return new TsAst.WhileStmt(headerLine, headerIndent, endColOf(kw), cond, body);
    }

    private TsAst.Stmt parsePythonFor(){
        int kw = advance(); // for
        int headerIndent = colOf(kw);
        int headerLine = lineOf(kw);
        int varTok = isIdentLike(peekKind(), pos) ? advance() : kw;
        String varName = varTok != kw ? consumeHyphenIdent(varTok, true) : text(varTok);
        if(peekKind() == TsTokenBuffer.KEYWORD && peekText("in")){
            advance();
        }else{
            errorAtCurrent("ts.parse.expected-token", "logicsugar.ts.diag.expected_token", "Expected ''in'' in Python for loop");
        }

        // for link in iterlinks() [if|where condition]:
        // Handle the no-argument form directly so the optional filter is not consumed as a Python ternary.
        if(peekKind() == TsTokenBuffer.IDENT && peekText("iterlinks")
            && peekKindAt(1) == TsTokenBuffer.LPAREN && peekKindAt(2) == TsTokenBuffer.RPAREN){
            advance(); // iterlinks
            advance(); // (
            advance(); // )
            TsAst.Expr filter = parseIterLinksFilter();
            expect(TsTokenBuffer.COLON, "ts.parse.expected-colon", "logicsugar.ts.diag.expected_token", "Expected '':'' after for header");
            TsAst.BlockStmt iterBody = parsePythonSuite(headerIndent, headerLine);
            return iterLinksLoop(headerLine, headerIndent, endColOf(kw), varTok, varName, filter, iterBody);
        }

        TsAst.Expr iter = parseExpression();
        expect(TsTokenBuffer.COLON, "ts.parse.expected-colon", "logicsugar.ts.diag.expected_token", "Expected '':'' after for header");
        TsAst.BlockStmt body = parsePythonSuite(headerIndent, headerLine);

        // for link in iterlinks(args) -> reported here as an argument-count error.
        if(iter instanceof TsAst.CallExpr call && call.callee instanceof TsAst.IdentExpr id && "iterlinks".equals(id.name)){
            if(!call.args.isEmpty()){
                errorAt(kw, "ts.parse.iterlinks-args", "logicsugar.ts.diag.iterlinks_args",
                    "iterlinks() does not take arguments");
            }
            return iterLinksLoop(headerLine, headerIndent, endColOf(kw), varTok, varName, null, body);
        }

        // for u in unitfor(count, @poly):
        if(iter instanceof TsAst.CallExpr call && call.callee instanceof TsAst.IdentExpr id && "unitfor".equals(id.name)){
            if(call.args.size() < 2 || call.args.size() > 3){
                errorAt(kw, "ts.parse.unitfor-args", "logicsugar.ts.diag.unitfor_args",
                    "unitfor(count, type[, mode]) requires 2 or 3 arguments");
            }
            TsAst.Expr cnt = call.args.size() >= 1 ? call.args.get(0) : new TsAst.NumberLit(headerLine, headerIndent, headerIndent + 1, "1");
            TsAst.Expr typ = call.args.size() >= 2 ? call.args.get(1) : new TsAst.AtIdentExpr(headerLine, headerIndent, headerIndent + 1, "@poly");
            String unitMode = (call.args.size() >= 3 && call.args.get(2) instanceof TsAst.StringLit sl)
                ? mindustry.logic.SugarStatements.normalizeUnitMode(sl.value) : "normal";
            return new TsAst.UnitForStmt(headerLine, headerIndent, endColOf(kw), varName, cnt, typ, unitMode, body);
        }

        // for k in pfor(start, end, pool):
        if(iter instanceof TsAst.CallExpr call && call.callee instanceof TsAst.IdentExpr id && "pfor".equals(id.name)){
            TsAst.Expr sExpr = call.args.size() >= 1 ? call.args.get(0) : new TsAst.NumberLit(headerLine, headerIndent, headerIndent + 1, "0");
            TsAst.Expr eExpr = call.args.size() >= 2 ? call.args.get(1) : new TsAst.NumberLit(headerLine, headerIndent, headerIndent + 1, "0");
            TsAst.Expr pExpr = call.args.size() >= 3 ? call.args.get(2) : new TsAst.IdentExpr(headerLine, headerIndent, headerIndent + 1, "pool");
            return new TsAst.PForStmt(headerLine, headerIndent, endColOf(kw), varName, sExpr, eExpr, pExpr, body);
        }

        // for i in range(stop) / range(start, stop) / range(start, stop, step):
        if(iter instanceof TsAst.CallExpr call && call.callee instanceof TsAst.IdentExpr id && "range".equals(id.name) && !call.args.isEmpty()){
            TsAst.Expr startExpr;
            TsAst.Expr stopExpr;
            TsAst.Expr stepExpr = new TsAst.NumberLit(headerLine, headerIndent, headerIndent + 1, "1");
            if(call.args.size() == 1){
                startExpr = new TsAst.NumberLit(headerLine, headerIndent, headerIndent + 1, "0");
                stopExpr = call.args.get(0);
            }else{
                startExpr = call.args.get(0);
                stopExpr = call.args.get(1);
                if(call.args.size() >= 3) stepExpr = call.args.get(2);
            }
            TsAst.Stmt init = new TsAst.VarDeclStmt(headerLine, headerIndent, endColOf(varTok), false, varName, null, startExpr);
            TsAst.IdentExpr varRef = new TsAst.IdentExpr(headerLine, headerIndent, endColOf(varTok), varName);
            boolean negStep = stepExpr instanceof TsAst.UnaryExpr u && u.opKind == TsTokenBuffer.MINUS;
            int condOp = negStep ? TsTokenBuffer.GT : TsTokenBuffer.LT;
            String condSym = negStep ? ">" : "<";
            TsAst.Expr condBound = stopExpr;
            if(!negStep && stopExpr instanceof TsAst.BinaryExpr sb && sb.opKind == TsTokenBuffer.PLUS
                && sb.right instanceof TsAst.NumberLit nl && "1".equals(nl.raw)
                && !(sb.left instanceof TsAst.NumberLit lnl && lnl.raw.indexOf('.') >= 0)){
                condOp = TsTokenBuffer.LTE;
                condSym = "<=";
                condBound = sb.left;
            }else if(negStep && stopExpr instanceof TsAst.BinaryExpr sb && sb.opKind == TsTokenBuffer.MINUS
                && sb.right instanceof TsAst.NumberLit nl && "1".equals(nl.raw)
                && !(sb.left instanceof TsAst.NumberLit lnl && lnl.raw.indexOf('.') >= 0)){
                condOp = TsTokenBuffer.GTE;
                condSym = ">=";
                condBound = sb.left;
            }
            TsAst.Expr cond = new TsAst.BinaryExpr(headerLine, headerIndent, endColOf(kw),
                condOp, condSym, varRef, condBound);
            TsAst.Expr upd = new TsAst.AssignExpr(headerLine, headerIndent, endColOf(kw),
                TsTokenBuffer.PLUS_ASSIGN, "+=", varRef, stepExpr);
            return new TsAst.ForStmt(headerLine, headerIndent, endColOf(kw), init, cond, upd, body);
        }

        errorAt(kw, "ts.parse.python-for", "logicsugar.ts.diag.forof_only_unitfor",
            "Python for loop supports range(...), unitfor(count, @type) or iterlinks()");
        return new TsAst.WhileStmt(headerLine, headerIndent, endColOf(kw), new TsAst.BoolLit(headerLine, headerIndent, headerIndent + 1, false), body);
    }

    private TsAst.Stmt parsePythonMatch(){
        int kw = advance(); // match
        int headerIndent = colOf(kw);
        int headerLine = lineOf(kw);
        TsAst.Expr value = parseExpression();
        expect(TsTokenBuffer.COLON, "ts.parse.expected-colon", "logicsugar.ts.diag.expected_token", "Expected '':'' after match value");
        TsAst.SwitchStmt sw = new TsAst.SwitchStmt(headerLine, headerIndent, endColOf(kw), value);
        skipComments();
        if(isAtEnd()) return sw;
        int caseIndent = colOf(pos);
        if(caseIndent <= headerIndent) return sw;
        int guard = 0;
        while(!isAtEnd() && guard++ < 1000){
            skipComments();
            if(isAtEnd() || colOf(pos) < caseIndent) break;
            if(peekKind() == TsTokenBuffer.KEYWORD && peekText("case")){
                int cTok = advance();
                int cLine = lineOf(cTok);
                TsAst.Expr matchExpr = null;
                if(peekKind() == TsTokenBuffer.IDENT && peekText("_")){
                    advance(); // case _: -> default
                }else{
                    matchExpr = parseExpression();
                }
                expect(TsTokenBuffer.COLON, "ts.parse.expected-colon", "logicsugar.ts.diag.expected_token", "Expected '':'' after case");
                TsAst.BlockStmt cBody = parsePythonSuite(caseIndent, cLine);
                TsAst.SwitchCase sc = new TsAst.SwitchCase(cLine, caseIndent, endColOf(cTok), matchExpr);
                sc.body.addAll(cBody.statements);
                // Python match cases do not fall through when non-empty; keep empty cases falling through
                // so TS/C++ `case 0: case 1:` round-trips cleanly through Python `match`.
                if(!sc.body.isEmpty() && !(sc.body.get(sc.body.size() - 1) instanceof TsAst.BreakStmt)
                    && !(sc.body.get(sc.body.size() - 1) instanceof TsAst.ReturnStmt)){
                    sc.body.add(new TsAst.BreakStmt(cLine, caseIndent, caseIndent + 1));
                }
                sw.cases.add(sc);
            }else{
                break;
            }
        }
        return sw;
    }


    private boolean looksLikeGenericCall(){
        int save = pos;
        if(peekKind() != TsTokenBuffer.LT) return false;
        advance();
        if(!isIdentLike(peekKind(), pos)){ pos = save; return false; }
        advance();
        if(peekKind() != TsTokenBuffer.GT){ pos = save; return false; }
        advance();
        boolean ok = peekKind() == TsTokenBuffer.LPAREN;
        pos = save;
        return ok;
    }

    private TsAst.Stmt parseWorkerBlock(){
        int kw = advance(); // worker
        expect(TsTokenBuffer.LPAREN, "ts.parse.expected-lparen", "logicsugar.ts.diag.expected_token", "Expected ''('' after worker");
        int t = isIdentLike(peekKind(), pos) ? advance() : kw;
        String target = text(t);
        expect(TsTokenBuffer.RPAREN, "ts.parse.expected-rparen", "logicsugar.ts.diag.expected_token", "Expected '')'' after worker target");
        TsAst.BlockStmt body = parseBlockOrSingle();
        return new TsAst.WorkerBlockStmt(lineOf(kw), colOf(kw), endColOf(kw), target, body);
    }

    private TsAst.Stmt parsePythonWithWorker(){
        int kw = advance(); // with
        int headerIndent = colOf(kw);
        int headerLine = lineOf(kw);
        if(peekText("worker")) advance();
        expect(TsTokenBuffer.LPAREN, "ts.parse.expected-lparen", "logicsugar.ts.diag.expected_token", "Expected ''('' after with worker");
        int t = isIdentLike(peekKind(), pos) ? advance() : kw;
        String target = text(t);
        expect(TsTokenBuffer.RPAREN, "ts.parse.expected-rparen", "logicsugar.ts.diag.expected_token", "Expected '')'' after worker target");
        expect(TsTokenBuffer.COLON, "ts.parse.expected-colon", "logicsugar.ts.diag.expected_token", "Expected '':'' after with worker");
        TsAst.BlockStmt body = parsePythonSuite(headerIndent, headerLine);
        return new TsAst.WorkerBlockStmt(headerLine, headerIndent, endColOf(kw), target, body);
    }

    private TsAst.Stmt parseOffloadFunc(){
        int kw = advance(); // offload
        expect(TsTokenBuffer.LPAREN, "ts.parse.expected-lparen", "logicsugar.ts.diag.expected_token", "Expected ''('' after offload");
        int w = isIdentLike(peekKind(), pos) ? advance() : kw;
        String worker = text(w);
        expect(TsTokenBuffer.RPAREN, "ts.parse.expected-rparen", "logicsugar.ts.diag.expected_token", "Expected '')'' after offload worker");
        TsAst.Stmt inner = parseStatement();
        if(inner instanceof TsAst.FuncDeclStmt fn){
            return new TsAst.OffloadFuncStmt(lineOf(kw), colOf(kw), endColOf(kw), worker, fn);
        }
        return inner;
    }

    private TsAst.Stmt parsePythonOffloadDef(){
        int dec = advance(); // @offload
        expect(TsTokenBuffer.LPAREN, "ts.parse.expected-lparen", "logicsugar.ts.diag.expected_token", "Expected ''('' after @offload");
        int w = isIdentLike(peekKind(), pos) ? advance() : dec;
        String worker = text(w);
        expect(TsTokenBuffer.RPAREN, "ts.parse.expected-rparen", "logicsugar.ts.diag.expected_token", "Expected '')'' after @offload worker");
        skipComments();
        TsAst.Stmt inner = parseStatement();
        if(inner instanceof TsAst.FuncDeclStmt fn){
            return new TsAst.OffloadFuncStmt(lineOf(dec), colOf(dec), endColOf(dec), worker, fn);
        }
        return inner;
    }


    private int peekKindAt(int offset){
        int idx = pos + offset;
        return (idx >= 0 && idx < buf.count) ? buf.kinds[idx] : TsTokenBuffer.EOF;
    }
}

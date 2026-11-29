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
    private int pos = 0;

    private TsParser(TsTokenBuffer buf, List<TsDiagnostic> diagnostics){
        this.buf = buf;
        this.diagnostics = diagnostics;
        skipComments();
    }

    public static TsAst.Program parse(TsTokenBuffer buf, List<TsDiagnostic> diagnostics){
        if(buf == null) return new TsAst.Program();
        TsParser parser = new TsParser(buf, diagnostics);
        return parser.parseProgram();
    }

    private TsAst.Program parseProgram(){
        TsAst.Program prog = new TsAst.Program();
        int guard = 0;
        while(!isAtEnd() && guard++ < 100000){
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
        skipComments();
        if(isAtEnd()) return null;

        int k = peekKind();
        if(k == TsTokenBuffer.SEMI){
            advance();
            return null;
        }
        if(k == TsTokenBuffer.LBRACE){
            return parseBlock();
        }
        if(k == TsTokenBuffer.KEYWORD){
            if(peekText("let") || peekText("const") || peekText("var")){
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
            if(peekText("type")){
                // Skip type alias declaration cleanly: type Foo = ...;
                advance();
                while(!isAtEnd() && peekKind() != TsTokenBuffer.SEMI && !isNewLineBefore(pos)){
                    advance();
                }
                consumeOptionalSemi();
                return null;
            }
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

    private boolean looksLikeDestructureAssign(){
        int save = pos;
        if(peekKind() != TsTokenBuffer.LBRACKET) return false;
        advance();
        boolean ok = false;
        while(!isAtEnd() && peekKind() != TsTokenBuffer.RBRACKET){
            if(isIdentLike(peekKind(), pos) || peekKind() == TsTokenBuffer.COMMA){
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
        String name = text(nameTok);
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
        return new TsAst.VarDeclStmt(lineOf(kw), colOf(kw), endColOf(nameTok), isConst, name, type, init);
    }

    private TsAst.Stmt parseDestructureAssign(boolean isDecl, boolean isConst){
        int startTok = advance(); // '['
        List<String> targets = new ArrayList<>();
        while(!isAtEnd() && peekKind() != TsTokenBuffer.RBRACKET){
            if(isIdentLike(peekKind(), pos)){
                targets.add(text(advance()));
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
        if(isIdentLike(peekKind(), pos)){
            nameTok = advance();
            name = text(nameTok);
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
                TsAst.TypeRef pType = null;
                if(peekKind() == TsTokenBuffer.QUESTION) advance(); // optional param marker ?
                if(peekKind() == TsTokenBuffer.COLON){
                    pType = parseTypeAnnotation();
                }
                params.add(new TsAst.Param(lineOf(pTok), colOf(pTok), endColOf(pTok), text(pTok), pType));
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
            if(peekKind() == TsTokenBuffer.KEYWORD && (peekText("const") || peekText("let") || peekText("var"))){
                advance();
            }
            int varTok = advance();
            String varName = text(varTok);
            if(peekKind() == TsTokenBuffer.COLON){
                parseTypeAnnotation();
            }
            advance(); // 'of'
            TsAst.Expr iterExpr = parseExpression();
            expect(TsTokenBuffer.RPAREN, "ts.parse.expected-rparen", "logicsugar.ts.diag.expected_token",
                "Expected '')'' after for-of header");
            TsAst.BlockStmt body = parseBlockOrSingle();
            TsAst.Expr countExpr = new TsAst.NumberLit(lineOf(kw), colOf(kw), endColOf(kw), "1");
            TsAst.Expr typeExpr = new TsAst.AtIdentExpr(lineOf(kw), colOf(kw), endColOf(kw), "@poly");
            if(iterExpr instanceof TsAst.CallExpr call && call.callee instanceof TsAst.IdentExpr id && "unitfor".equals(id.name)){
                if(call.args.size() >= 1) countExpr = call.args.get(0);
                if(call.args.size() >= 2) typeExpr = call.args.get(1);
                if(call.args.size() != 2){
                    errorAt(kw, "ts.parse.unitfor-args", "logicsugar.ts.diag.unitfor_args",
                        "unitfor(count, type) requires 2 arguments");
                }
            }else{
                errorAt(kw, "ts.parse.forof-only-unitfor", "logicsugar.ts.diag.forof_only_unitfor",
                    "for..of only supports unitfor(count, @unitType) in LogicSugar");
            }
            return new TsAst.UnitForStmt(lineOf(kw), colOf(kw), endColOf(kw), varName, countExpr, typeExpr, body);
        }

        // Standard C-style for (init; cond; update)
        TsAst.Stmt init = null;
        if(peekKind() != TsTokenBuffer.SEMI){
            if(peekKind() == TsTokenBuffer.KEYWORD && (peekText("let") || peekText("const") || peekText("var"))){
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
        if(peekKind() == TsTokenBuffer.KEYWORD && (peekText("const") || peekText("let") || peekText("var"))){
            advance();
        }
        if(!isIdentLike(peekKind(), pos)){
            pos = save;
            return false;
        }
        advance();
        if(peekKind() == TsTokenBuffer.COLON){
            advance();
            if(peekKind() == TsTokenBuffer.IDENT || peekKind() == TsTokenBuffer.TYPE_KEYWORD) advance();
        }
        boolean isOf = peekKind() == TsTokenBuffer.KEYWORD && peekText("of");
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
        TsAst.TypeRef type = null;
        if(peekKind() == TsTokenBuffer.COLON){
            type = parseTypeAnnotation();
        }
        TsAst.Expr init = null;
        if(peekKind() == TsTokenBuffer.ASSIGN){
            advance();
            init = parseExpression();
        }
        return new TsAst.VarDeclStmt(lineOf(kw), colOf(kw), endColOf(nameTok), isConst, text(nameTok), type, init);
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
        while(!isAtEnd() && peekKind() != TsTokenBuffer.RBRACE){
            int before = pos;
            TsAst.Stmt st = parseStatement();
            if(st != null) block.statements.add(st);
            if(pos == before && !isAtEnd()) advance();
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
        return cond;
    }

    private TsAst.Expr parseBinary(int minPrec){
        TsAst.Expr left = parseUnary();
        while(!isAtEnd()){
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
            int nextMin = (opKind == TsTokenBuffer.POW) ? prec : prec + 1;
            TsAst.Expr right = parseBinary(nextMin);
            left = new TsAst.BinaryExpr(left.line, left.column, right.endColumn, opKind, text(opTok), left, right);
        }
        return left;
    }

    private int precedence(int kind){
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
            case TsTokenBuffer.PERCENT: return 10;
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
            if(k == TsTokenBuffer.DOT){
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
                    expr = new TsAst.MemberExpr(expr.line, expr.column, endColOf(m), expr, text(m), false, false);
                }else{
                    // Mid-typing recovery: `ucontrol.` -> IncompleteMemberExpr
                    errorAt(dot, "ts.parse.expected-member", "logicsugar.ts.diag.expected_member",
                        "Expected member name after ''.''");
                    expr = new TsAst.MemberExpr(expr.line, expr.column, endColOf(dot), expr, "", false, true);
                    break;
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
                return new TsAst.BoolLit(lineOf(tok), colOf(tok), endColOf(tok), buf.equalsText(tok, "true"));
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
            case TsTokenBuffer.TYPE_KEYWORD:
                advance();
                return new TsAst.IdentExpr(lineOf(tok), colOf(tok), endColOf(tok), text(tok));
            case TsTokenBuffer.KEYWORD:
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

    private boolean isAtEnd(){
        skipComments();
        return pos >= buf.count;
    }

    private int peekKind(){
        skipComments();
        return pos < buf.count ? buf.kinds[pos] : TsTokenBuffer.EOF;
    }

    private boolean peekText(String lit){
        skipComments();
        return pos < buf.count && buf.equalsText(pos, lit);
    }

    private int advance(){
        skipComments();
        int cur = pos;
        if(pos < buf.count) pos++;
        skipComments();
        return cur;
    }

    private void consumeOptionalSemi(){
        if(peekKind() == TsTokenBuffer.SEMI){
            advance();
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

}

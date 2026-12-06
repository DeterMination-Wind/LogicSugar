package logicsugar.assist.ts;

import java.util.ArrayList;
import java.util.List;

/**
 * Unified AST shared by {@link TsParser}, {@link TsTypeChecker}, {@link TsToSugar},
 * and {@link TsCompletionEngine}. Includes recovery nodes for mid-typing IntelliSense.
 */
public final class TsAst{
    private TsAst(){}

    public abstract static class Node{
        public final int line;
        public final int column;
        public final int endColumn;

        protected Node(int line, int column, int endColumn){
            this.line = Math.max(1, line);
            this.column = Math.max(1, column);
            this.endColumn = Math.max(this.column + 1, endColumn);
        }
    }

    public static final class Program extends Node{
        public final List<Stmt> statements = new ArrayList<>();

        public Program(){
            super(1, 1, 2);
        }
    }

    // ===== Type annotations =====

    public static class TypeRef extends Node{
        public final String name;
        public final boolean missing;

        public TypeRef(int line, int column, int endColumn, String name, boolean missing){
            super(line, column, endColumn);
            this.name = name;
            this.missing = missing;
        }
    }

    public static final class Param extends Node{
        public final String name;
        public final TypeRef type;

        public Param(int line, int column, int endColumn, String name, TypeRef type){
            super(line, column, endColumn);
            this.name = name;
            this.type = type;
        }
    }

    // ===== Statements =====

    public abstract static class Stmt extends Node{
        protected Stmt(int line, int column, int endColumn){
            super(line, column, endColumn);
        }
    }

    public static final class BlockStmt extends Stmt{
        public final List<Stmt> statements = new ArrayList<>();

        public BlockStmt(int line, int column, int endColumn){
            super(line, column, endColumn);
        }
    }

    public static final class VarDeclStmt extends Stmt{
        public final boolean isConst;
        public final String name;
        public final TypeRef type;
        public final Expr init;

        public VarDeclStmt(int line, int column, int endColumn, boolean isConst, String name, TypeRef type, Expr init){
            super(line, column, endColumn);
            this.isConst = isConst;
            this.name = name;
            this.type = type;
            this.init = init;
        }
    }

    public static final class DestructureDeclStmt extends Stmt{
        public final boolean isDecl;
        public final boolean isConst;
        public final List<String> targets;
        public final Expr init;

        public DestructureDeclStmt(int line, int column, int endColumn, boolean isDecl, boolean isConst,
                                   List<String> targets, Expr init){
            super(line, column, endColumn);
            this.isDecl = isDecl;
            this.isConst = isConst;
            this.targets = targets;
            this.init = init;
        }
    }

    public static final class FuncDeclStmt extends Stmt{
        public final String name;
        public final List<Param> params;
        public final TypeRef returnType;
        public final BlockStmt body;

        public FuncDeclStmt(int line, int column, int endColumn, String name, List<Param> params,
                            TypeRef returnType, BlockStmt body){
            super(line, column, endColumn);
            this.name = name;
            this.params = params;
            this.returnType = returnType;
            this.body = body;
        }
    }

    public static final class IfStmt extends Stmt{
        public final Expr condition;
        public final BlockStmt thenBranch;
        public final List<ElseIfBranch> elseIfs = new ArrayList<>();
        public BlockStmt elseBranch;

        public IfStmt(int line, int column, int endColumn, Expr condition, BlockStmt thenBranch){
            super(line, column, endColumn);
            this.condition = condition;
            this.thenBranch = thenBranch;
        }
    }

    public static final class ElseIfBranch extends Node{
        public final Expr condition;
        public final BlockStmt body;

        public ElseIfBranch(int line, int column, int endColumn, Expr condition, BlockStmt body){
            super(line, column, endColumn);
            this.condition = condition;
            this.body = body;
        }
    }

    public static final class WhileStmt extends Stmt{
        public final Expr condition;
        public final BlockStmt body;

        public WhileStmt(int line, int column, int endColumn, Expr condition, BlockStmt body){
            super(line, column, endColumn);
            this.condition = condition;
            this.body = body;
        }
    }

    public static final class ForStmt extends Stmt{
        public final Stmt init;
        public final Expr condition;
        public final Expr update;
        public final BlockStmt body;

        public ForStmt(int line, int column, int endColumn, Stmt init, Expr condition, Expr update, BlockStmt body){
            super(line, column, endColumn);
            this.init = init;
            this.condition = condition;
            this.update = update;
            this.body = body;
        }
    }

    public static final class UnitForStmt extends Stmt{
        public final String varName;
        public final Expr count;
        public final Expr unitType;
        public final String mode;
        public final BlockStmt body;

        public UnitForStmt(int line, int column, int endColumn, String varName, Expr count, Expr unitType, BlockStmt body){
            this(line, column, endColumn, varName, count, unitType, "normal", body);
        }

        public UnitForStmt(int line, int column, int endColumn, String varName, Expr count, Expr unitType, String mode, BlockStmt body){
            super(line, column, endColumn);
            this.varName = varName;
            this.count = count;
            this.unitType = unitType;
            this.mode = mode == null ? "normal" : mode;
            this.body = body;
        }
    }

    public static final class SwitchCase extends Node{
        public final Expr match; // null for default
        public final List<Stmt> body = new ArrayList<>();

        public SwitchCase(int line, int column, int endColumn, Expr match){
            super(line, column, endColumn);
            this.match = match;
        }
    }

    public static final class PForStmt extends Stmt{
        public final String varName;
        public final Expr startExpr;
        public final Expr endExpr;
        public final Expr poolExpr;
        public final BlockStmt body;
        public PForStmt(int line, int col, int endCol, String varName, Expr startExpr, Expr endExpr, Expr poolExpr, BlockStmt body){
            super(line, col, endCol);
            this.varName = varName;
            this.startExpr = startExpr;
            this.endExpr = endExpr;
            this.poolExpr = poolExpr;
            this.body = body;
        }
    }

    public static final class WorkerBlockStmt extends Stmt{
        public final String target;
        public final BlockStmt body;
        public WorkerBlockStmt(int line, int col, int endCol, String target, BlockStmt body){
            super(line, col, endCol);
            this.target = target;
            this.body = body;
        }
    }

    public static final class OffloadFuncStmt extends Stmt{
        public final String worker;
        public final FuncDeclStmt func;
        public OffloadFuncStmt(int line, int col, int endCol, String worker, FuncDeclStmt func){
            super(line, col, endCol);
            this.worker = worker;
            this.func = func;
        }
    }

    public static final class SwitchStmt extends Stmt{
        public final Expr value;
        public final List<SwitchCase> cases = new ArrayList<>();

        public SwitchStmt(int line, int column, int endColumn, Expr value){
            super(line, column, endColumn);
            this.value = value;
        }
    }

    public static final class ReturnStmt extends Stmt{
        public final Expr value; // null for bare return

        public ReturnStmt(int line, int column, int endColumn, Expr value){
            super(line, column, endColumn);
            this.value = value;
        }
    }

    public static final class BreakStmt extends Stmt{
        public BreakStmt(int line, int column, int endColumn){
            super(line, column, endColumn);
        }
    }

    public static final class ContinueStmt extends Stmt{
        public ContinueStmt(int line, int column, int endColumn){
            super(line, column, endColumn);
        }
    }

    public static final class LabelStmt extends Stmt{
        public final String name;

        public LabelStmt(int line, int column, int endColumn, String name){
            super(line, column, endColumn);
            this.name = name;
        }
    }

    public static final class GotoStmt extends Stmt{
        public final String targetLabel; // null if numeric targetIndex >= 0
        public final int targetIndex;    // >= 0 if numeric literal target
        public final Expr condition;     // null for unconditional always-jump

        public GotoStmt(int line, int column, int endColumn, String targetLabel, int targetIndex, Expr condition){
            super(line, column, endColumn);
            this.targetLabel = targetLabel;
            this.targetIndex = targetIndex;
            this.condition = condition;
        }
    }

    public static final class ExprStmt extends Stmt{
        public final Expr expr;

        public ExprStmt(int line, int column, int endColumn, Expr expr){
            super(line, column, endColumn);
            this.expr = expr;
        }
    }

    public static final class CommentStmt extends Stmt{
        public final String text;
        public CommentStmt(int line, int col, int endCol, String text){
            super(line, col, endCol);
            this.text = text == null ? "" : text;
        }
    }

    public static final class ErrorStmt extends Stmt{
        public final String text;

        public ErrorStmt(int line, int column, int endColumn, String text){
            super(line, column, endColumn);
            this.text = text;
        }
    }

    // ===== Expressions =====

    public abstract static class Expr extends Node{
        protected Expr(int line, int column, int endColumn){
            super(line, column, endColumn);
        }
    }

    public static final class NumberLit extends Expr{
        public final String raw;

        public NumberLit(int line, int column, int endColumn, String raw){
            super(line, column, endColumn);
            this.raw = raw;
        }
    }

    public static final class StringLit extends Expr{
        public final String raw;
        public final String value;

        public StringLit(int line, int column, int endColumn, String raw, String value){
            super(line, column, endColumn);
            this.raw = raw;
            this.value = value;
        }
    }

    public static final class BoolLit extends Expr{
        public final boolean value;

        public BoolLit(int line, int column, int endColumn, boolean value){
            super(line, column, endColumn);
            this.value = value;
        }
    }

    public static final class NullLit extends Expr{
        public NullLit(int line, int column, int endColumn){
            super(line, column, endColumn);
        }
    }

    public static final class ColorLit extends Expr{
        public final String raw;

        public ColorLit(int line, int column, int endColumn, String raw){
            super(line, column, endColumn);
            this.raw = raw;
        }
    }

    public static final class IdentExpr extends Expr{
        public final String name;

        public IdentExpr(int line, int column, int endColumn, String name){
            super(line, column, endColumn);
            this.name = name;
        }
    }

    public static final class AtIdentExpr extends Expr{
        public final String name; // includes leading '@'

        public AtIdentExpr(int line, int column, int endColumn, String name){
            super(line, column, endColumn);
            this.name = name;
        }
    }

    public static final class UnaryExpr extends Expr{
        public final int opKind;
        public final String opText;
        public final Expr operand;
        public final boolean postfix;

        public UnaryExpr(int line, int column, int endColumn, int opKind, String opText, Expr operand, boolean postfix){
            super(line, column, endColumn);
            this.opKind = opKind;
            this.opText = opText;
            this.operand = operand;
            this.postfix = postfix;
        }
    }

    public static final class BinaryExpr extends Expr{
        public final int opKind;
        public final String opText;
        public final Expr left;
        public final Expr right;

        public BinaryExpr(int line, int column, int endColumn, int opKind, String opText, Expr left, Expr right){
            super(line, column, endColumn);
            this.opKind = opKind;
            this.opText = opText;
            this.left = left;
            this.right = right;
        }
    }

    public static final class TernaryExpr extends Expr{
        public final Expr condition;
        public final Expr thenExpr;
        public final Expr elseExpr;

        public TernaryExpr(int line, int column, int endColumn, Expr condition, Expr thenExpr, Expr elseExpr){
            super(line, column, endColumn);
            this.condition = condition;
            this.thenExpr = thenExpr;
            this.elseExpr = elseExpr;
        }
    }

    public static final class AssignExpr extends Expr{
        public final int opKind;
        public final String opText;
        public final Expr target;
        public final Expr value;

        public AssignExpr(int line, int column, int endColumn, int opKind, String opText, Expr target, Expr value){
            super(line, column, endColumn);
            this.opKind = opKind;
            this.opText = opText;
            this.target = target;
            this.value = value;
        }
    }

    public static final class CallExpr extends Expr{
        public final Expr callee;
        public final List<Expr> args;
        public final boolean incomplete;

        public CallExpr(int line, int column, int endColumn, Expr callee, List<Expr> args, boolean incomplete){
            super(line, column, endColumn);
            this.callee = callee;
            this.args = args;
            this.incomplete = incomplete;
        }
    }

    public static final class MemberExpr extends Expr{
        public final Expr object;
        public final String member;
        public final boolean hasAt;
        public final boolean incomplete;

        public MemberExpr(int line, int column, int endColumn, Expr object, String member, boolean hasAt, boolean incomplete){
            super(line, column, endColumn);
            this.object = object;
            this.member = member;
            this.hasAt = hasAt;
            this.incomplete = incomplete;
        }
    }

    public static final class IndexExpr extends Expr{
        public final Expr object;
        public final Expr index;

        public IndexExpr(int line, int column, int endColumn, Expr object, Expr index){
            super(line, column, endColumn);
            this.object = object;
            this.index = index;
        }
    }

    public static final class TypeCastExpr extends Expr{
        public final Expr expr;
        public final TypeRef targetType;

        public TypeCastExpr(int line, int column, int endColumn, Expr expr, TypeRef targetType){
            super(line, column, endColumn);
            this.expr = expr;
            this.targetType = targetType;
        }
    }

    public static final class MissingExpr extends Expr{
        public MissingExpr(int line, int column, int endColumn){
            super(line, column, endColumn);
        }
    }
}

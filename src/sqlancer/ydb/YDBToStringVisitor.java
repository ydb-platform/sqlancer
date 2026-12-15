package sqlancer.ydb;

import sqlancer.common.ast.newast.ColumnReferenceNode;
import sqlancer.common.ast.newast.NewToStringVisitor;
import sqlancer.common.ast.newast.NewUnaryPrefixOperatorNode;
import sqlancer.common.ast.newast.TableReferenceNode;
import sqlancer.ydb.ast.YDBCall;
import sqlancer.ydb.ast.YDBConstant;
import sqlancer.ydb.ast.YDBExpression;
import sqlancer.ydb.ast.YDBSelect;

/**
 * Renders the AST as YQL. A new node kind is a new branch in {@link #visitSpecific}, unless the generic visitor already
 * renders it (binary, prefix and postfix operators, functions, BETWEEN, IN, CASE).
 */
public class YDBToStringVisitor extends NewToStringVisitor<YDBExpression> {

    @Override
    public void visit(YDBExpression expr) {
        if (expr instanceof ColumnReferenceNode<?, ?>) {
            // queries read one table, so a column is referenced by its name alone
            sb.append(((ColumnReferenceNode<?, ?>) expr).getColumn().getName());
        } else {
            super.visit(expr);
        }
    }

    @Override
    public void visitSpecific(YDBExpression expr) {
        if (expr instanceof YDBConstant) {
            sb.append(expr.toString());
        } else if (expr instanceof YDBSelect) {
            visit((YDBSelect) expr);
        } else if (expr instanceof YDBCall) {
            visit((YDBCall) expr);
        } else {
            throw new AssertionError(expr.getClass());
        }
    }

    @Override
    public void visit(TableReferenceNode<YDBExpression, ?> tableRef) {
        sb.append(YDBGlobalState.quote(((YDBSchema.YDBTable) tableRef.getTable()).getPath()));
    }

    @Override
    public void visit(NewUnaryPrefixOperatorNode<YDBExpression> opNode) {
        // the operand in its own parentheses: "NOT NULL" alone would read as a constraint
        sb.append("(");
        sb.append(opNode.getOperatorRepresentation());
        sb.append(" (");
        visit(opNode.getExpr());
        sb.append("))");
    }

    private void visit(YDBCall call) {
        String[] parts = call.getTemplate().split("%s", -1);
        sb.append(parts[0]);
        for (int i = 1; i < parts.length; i++) {
            visit(call.getArgs().get(i - 1));
            sb.append(parts[i]);
        }
    }

    private void visit(YDBSelect select) {
        sb.append("SELECT ");
        visit(select.getFetchColumns());
        sb.append(" FROM ");
        visit(select.getFromList());
        if (select.getWhereClause() != null) {
            sb.append(" WHERE ");
            visit(select.getWhereClause());
        }
        if (!select.getOrderByClauses().isEmpty()) {
            sb.append(" ORDER BY ");
            visit(select.getOrderByClauses());
        }
    }

    public static String asString(YDBExpression expr) {
        YDBToStringVisitor visitor = new YDBToStringVisitor();
        visitor.visit(expr);
        return visitor.get();
    }

}

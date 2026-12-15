package sqlancer.ydb.ast;

import sqlancer.common.ast.newast.Expression;
import sqlancer.ydb.YDBSchema.YDBColumn;

public interface YDBExpression extends Expression<YDBColumn> {
}

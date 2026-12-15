package sqlancer.ydb;

import java.sql.SQLException;

import sqlancer.OracleFactory;
import sqlancer.common.oracle.TLPWhereOracle;
import sqlancer.common.oracle.TestOracle;
import sqlancer.common.query.ExpectedErrors;
import sqlancer.ydb.gen.YDBExpressionGenerator;

/**
 * The oracles of <code>--oracle</code>. A new oracle is a new constant.
 */
public enum YDBOracleFactory implements OracleFactory<YDBGlobalState> {

    WHERE {
        @Override
        public TestOracle<YDBGlobalState> create(YDBGlobalState globalState) throws SQLException {
            ExpectedErrors errors = new ExpectedErrors();
            YDBErrors.addExpressionErrors(errors);
            return new TLPWhereOracle<>(globalState, new YDBExpressionGenerator(globalState), errors);
        }
    };

}

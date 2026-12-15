package sqlancer.ydb;

import java.sql.SQLException;
import java.util.List;

import sqlancer.OracleFactory;
import sqlancer.common.oracle.CompositeTestOracle;
import sqlancer.common.oracle.NoRECOracle;
import sqlancer.common.oracle.TestOracle;
import sqlancer.common.query.ExpectedErrors;
import sqlancer.ydb.oracle.YDBDmlOracle;
import sqlancer.ydb.oracle.YDBOracleGenerator;
import sqlancer.ydb.oracle.YDBReadModesOracle;
import sqlancer.ydb.oracle.YDBTLPAggregateOracle;
import sqlancer.ydb.oracle.YDBTLPDistinctOracle;
import sqlancer.ydb.oracle.YDBTLPGroupByOracle;
import sqlancer.ydb.oracle.YDBTLPHavingOracle;
import sqlancer.ydb.oracle.YDBTLPWhereOracle;
import sqlancer.ydb.oracle.YDBTwinOracle;

/**
 * The oracles of <code>--oracle</code>. A new oracle is a new constant.
 */
public enum YDBOracleFactory implements OracleFactory<YDBGlobalState> {

    WHERE {
        @Override
        public TestOracle<YDBGlobalState> create(YDBGlobalState globalState) throws SQLException {
            return new YDBTLPWhereOracle(globalState);
        }
    },
    HAVING {
        @Override
        public TestOracle<YDBGlobalState> create(YDBGlobalState globalState) {
            return new YDBTLPHavingOracle(globalState);
        }
    },
    AGGREGATE {
        @Override
        public TestOracle<YDBGlobalState> create(YDBGlobalState globalState) {
            return new YDBTLPAggregateOracle(globalState);
        }
    },
    DISTINCT {
        @Override
        public TestOracle<YDBGlobalState> create(YDBGlobalState globalState) {
            return new YDBTLPDistinctOracle(globalState);
        }
    },
    GROUP_BY {
        @Override
        public TestOracle<YDBGlobalState> create(YDBGlobalState globalState) {
            return new YDBTLPGroupByOracle(globalState);
        }
    },
    QUERY_PARTITIONING {
        @Override
        public TestOracle<YDBGlobalState> create(YDBGlobalState globalState) throws Exception {
            return new CompositeTestOracle<>(List.of(WHERE.create(globalState), HAVING.create(globalState),
                    AGGREGATE.create(globalState), DISTINCT.create(globalState), GROUP_BY.create(globalState)),
                    globalState);
        }
    },
    NOREC {
        @Override
        public TestOracle<YDBGlobalState> create(YDBGlobalState globalState) {
            ExpectedErrors errors = new ExpectedErrors();
            YDBErrors.addExpressionErrors(errors);
            return new NoRECOracle<>(globalState, new YDBOracleGenerator(globalState), errors);
        }
    },
    TWIN {
        @Override
        public TestOracle<YDBGlobalState> create(YDBGlobalState globalState) {
            // the twins are copies made once per database: an oracle that changes the data would make them stale
            for (YDBOracleFactory oracle : globalState.getDbmsSpecificOptions().getTestOracleFactory()) {
                if (oracle.changesData()) {
                    throw new IllegalArgumentException(
                            "--oracle TWIN cannot be combined with " + oracle + ", which changes the data");
                }
            }
            return new YDBTwinOracle(globalState);
        }
    },
    DML {
        @Override
        public TestOracle<YDBGlobalState> create(YDBGlobalState globalState) throws SQLException {
            return new YDBDmlOracle(globalState);
        }

        @Override
        public boolean changesData() {
            return true;
        }
    },
    READ_MODES {
        @Override
        public TestOracle<YDBGlobalState> create(YDBGlobalState globalState) throws SQLException {
            return new YDBReadModesOracle(globalState);
        }
    };

    /**
     * Whether the oracle writes the tables between its checks.
     *
     * @return whether the oracle changes the data
     */
    public boolean changesData() {
        return false;
    }

}

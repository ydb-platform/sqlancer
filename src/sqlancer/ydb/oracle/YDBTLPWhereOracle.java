package sqlancer.ydb.oracle;

import java.util.Map;

import sqlancer.Randomly;
import sqlancer.ydb.YDBGlobalState;

/**
 * TLP WHERE: <code>SELECT cols FROM t</code> against the UNION ALL of the same select with WHERE p, WHERE NOT p and
 * WHERE p IS NULL. The results are compared as multisets of whole rows, so a row replaced by another one or a changed
 * duplicate count is reported (SQLancer's generic TLPWhereOracle compares the values of the first column as a set).
 */
public class YDBTLPWhereOracle extends YDBOracleBase {

    public YDBTLPWhereOracle(YDBGlobalState state) {
        super(state);
    }

    @Override
    public void check() {
        gen.setRandomTable();
        String cols = YDBOracleGenerator.names(Randomly.nonEmptySubset(gen.getTable().getColumns()));
        String branch = "SELECT " + cols + " FROM " + gen.from() + " WHERE ";
        compare("SELECT " + cols + " FROM " + gen.from(), unionAll(branches(branch, gen.generatePartitions(), "")),
                false, Map.of());
    }

}

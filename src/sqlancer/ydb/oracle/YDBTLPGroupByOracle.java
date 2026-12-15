package sqlancer.ydb.oracle;

import java.util.Map;

import sqlancer.Randomly;
import sqlancer.ydb.YDBGlobalState;

/**
 * TLP GROUP BY: <code>SELECT cols FROM t GROUP BY cols</code> against the same GROUP BY over the UNION ALL of the
 * grouped partitions p, NOT p, p IS NULL.
 */
public class YDBTLPGroupByOracle extends YDBOracleBase {

    public YDBTLPGroupByOracle(YDBGlobalState state) {
        super(state);
    }

    @Override
    public void check() {
        gen.setRandomTable();
        String cols = YDBOracleGenerator.names(Randomly.nonEmptySubset(gen.getGroupableColumns()));
        String original = "SELECT " + cols + " FROM " + gen.from() + " GROUP BY " + cols;
        String branch = "SELECT " + cols + " FROM " + gen.from() + " WHERE ";
        String combined = "SELECT " + cols + " FROM ("
                + unionAll(branches(branch, gen.generatePartitions(), " GROUP BY " + cols)) + ") GROUP BY " + cols;
        compare(original, combined, false, Map.of());
    }

}

package sqlancer.ydb.oracle;

import java.util.Map;

import sqlancer.Randomly;
import sqlancer.ydb.YDBGlobalState;

/**
 * TLP DISTINCT: <code>SELECT DISTINCT cols FROM t</code> against the distinct rows of the three partitions p, NOT p, p
 * IS NULL, taken either with UNION or with SELECT DISTINCT over their UNION ALL.
 */
public class YDBTLPDistinctOracle extends YDBOracleBase {

    public YDBTLPDistinctOracle(YDBGlobalState state) {
        super(state);
    }

    @Override
    public void check() {
        gen.setRandomTable();
        String cols = YDBOracleGenerator.names(Randomly.nonEmptySubset(gen.getGroupableColumns()));
        String original = "SELECT DISTINCT " + cols + " FROM " + gen.from();
        String[] partitions = gen.generatePartitions();
        String branch = "SELECT " + cols + " FROM " + gen.from() + " WHERE ";
        String combined;
        if (Randomly.getBoolean()) {
            combined = String.join(" UNION ", branches(branch, partitions, ""));
        } else {
            combined = "SELECT DISTINCT " + cols + " FROM (" + unionAll(branches(branch, partitions, "")) + ")";
        }
        compare(original, combined, false, Map.of());
    }

}

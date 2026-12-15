package sqlancer.ydb.oracle;

import java.util.ArrayList;
import java.util.List;

import sqlancer.Randomly;
import sqlancer.ydb.YDBGlobalState;
import sqlancer.ydb.YDBSchema.YDBColumn;
import sqlancer.ydb.ast.YDBExpression;
import sqlancer.ydb.ast.YDBOracleAggregate;

/**
 * TLP HAVING: <code>SELECT keys, aggregates FROM t GROUP BY keys</code> against the UNION ALL of the same query with
 * <code>HAVING p</code>, <code>HAVING NOT p</code> and <code>HAVING p IS NULL</code>. The keys may be empty (HAVING
 * without GROUP BY, one group). p is typed and refers to the keys and to aggregates over any column.
 */
public class YDBTLPHavingOracle extends YDBOracleBase {

    private static final int MAX_AGGREGATES = 2;

    public YDBTLPHavingOracle(YDBGlobalState state) {
        super(state);
    }

    @Override
    public void check() {
        gen.setRandomTable();
        List<YDBColumn> keys = Randomly.subset(gen.getGroupableColumns());
        List<YDBOracleAggregate> aggregates = new ArrayList<>();
        for (int i = Randomly.smallNumber() % MAX_AGGREGATES; i >= 0; i--) {
            aggregates.add(gen.generateFoldableAggregate());
        }
        String names = YDBOracleGenerator.names(keys);
        String original = "SELECT " + (keys.isEmpty() ? "" : names + ", ") + aggregateList(aggregates) + " FROM "
                + gen.from() + (keys.isEmpty() ? "" : " GROUP BY " + names);
        YDBExpression p = gen.generateHavingPredicate(keys);
        String[] partitions = { YDBOracleGenerator.asString(p), YDBOracleGenerator.asString(gen.negatePredicate(p)),
                YDBOracleGenerator.asString(gen.isNull(p)) };
        String combined = unionAll(branches(original + " HAVING ", partitions, ""));
        compare(original, combined, false, tolerances(aggregates, keys.size(), gen.from()));
    }

}

package sqlancer.ydb.oracle;

import java.util.ArrayList;
import java.util.List;

import sqlancer.Randomly;
import sqlancer.ydb.YDBGlobalState;
import sqlancer.ydb.ast.YDBOracleAggregate;

/**
 * TLP aggregate: MIN, MAX, SUM, COUNT(col), COUNT(*) over the whole table against the fold of the aggregates over the
 * partitions p, NOT p, p IS NULL (MIN of MIN, MAX of MAX, SUM of SUM, SUM of COUNT).
 */
public class YDBTLPAggregateOracle extends YDBOracleBase {

    private static final int MAX_AGGREGATES = 3;

    public YDBTLPAggregateOracle(YDBGlobalState state) {
        super(state);
    }

    @Override
    public void check() {
        gen.setRandomTable();
        List<YDBOracleAggregate> aggregates = new ArrayList<>();
        for (int i = Randomly.smallNumber() % MAX_AGGREGATES; i >= 0; i--) {
            aggregates.add(gen.generateFoldableAggregate());
        }
        String list = aggregateList(aggregates);
        String original = "SELECT " + list + " FROM " + gen.from();
        StringBuilder fold = new StringBuilder();
        for (int i = 0; i < aggregates.size(); i++) {
            fold.append(i == 0 ? "" : ", ").append(aggregates.get(i).getFoldFunction()).append("(a").append(i)
                    .append(") AS a").append(i);
        }
        String combined = "SELECT " + fold + " FROM ("
                + unionAll(branches(original + " WHERE ", gen.generatePartitions(), "")) + ")";
        compare(original, combined, false, tolerances(aggregates, 0, gen.from()));
    }

}

package sqlancer.ydb.gen;

import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;

import sqlancer.Randomly;
import sqlancer.ydb.YDBSchema.YDBDataType;
import sqlancer.ydb.YDBSchema.YDBStoreType;
import sqlancer.ydb.YDBToStringVisitor;
import sqlancer.ydb.ast.YDBConstant;

/**
 * Extra items of the WITH clause of CREATE TABLE (core/yql/reference/syntax/create_table/with.md,
 * core/concepts/datamodel/_includes/table.md). A column table may get a TTL on its first key column; its partitioning
 * (PARTITION BY HASH and AUTO_PARTITIONING_MIN_PARTITIONS_COUNT) is chosen by YDBTableGenerator. A row table gets a
 * random set of partitioning settings, with at most four partitions: whenever a setting can make partitions,
 * AUTO_PARTITIONING_MAX_PARTITIONS_COUNT caps them.
 */
public final class YDBTableOptions {

    static final int MAX_PARTITIONS = 4;

    // table.md: recommended 10 MiB .. 2048 MiB
    private static final int MIN_PARTITION_SIZE_MB = 10;
    private static final int MAX_PARTITION_SIZE_MB = 2048;

    // PARTITION_AT_KEYS boundaries are small non-negative numbers: the database does not parse Int32("-5") there
    private static final int MAX_BOUNDARY = 1000;

    private YDBTableOptions() {
    }

    /**
     * The extra WITH items for a new table.
     *
     * @param r
     *            the source of randomness
     * @param storeType
     *            the store type of the new table
     * @param firstKeyColumn
     *            the name of the first column of the primary key
     * @param firstKeyType
     *            its type
     *
     * @return the items, possibly empty
     */
    public static List<String> getOptions(Randomly r, YDBStoreType storeType, String firstKeyColumn,
            YDBDataType firstKeyType) {
        List<String> options = new ArrayList<>();
        if (storeType == YDBStoreType.COLUMN) {
            if (Randomly.getBoolean()) {
                String ttl = YDBTtlGenerator.createTableTtl(storeType, firstKeyColumn, firstKeyType);
                if (ttl != null) {
                    options.add(ttl);
                }
            }
            return options;
        }
        if (Randomly.getBoolean()) {
            return options;
        }
        int maxPartitions = (int) r.getInteger(1, MAX_PARTITIONS + 1);
        boolean bySize = Randomly.getBoolean();
        if (Randomly.getBoolean()) {
            options.add("AUTO_PARTITIONING_BY_SIZE = " + (bySize ? "ENABLED" : "DISABLED"));
        }
        if (Randomly.getBoolean()) {
            options.add("AUTO_PARTITIONING_BY_LOAD = " + Randomly.fromOptions("ENABLED", "DISABLED"));
        }
        if (bySize && Randomly.getBoolean()) {
            // the size is refused while partitioning by size is off: "Auto partitioning partition size is set while
            // auto partitioning by size is disabled" (observed on YDB)
            options.add("AUTO_PARTITIONING_PARTITION_SIZE_MB = "
                    + r.getInteger(MIN_PARTITION_SIZE_MB, MAX_PARTITION_SIZE_MB + 1));
        }
        if (Randomly.getBoolean()) {
            options.add("AUTO_PARTITIONING_MIN_PARTITIONS_COUNT = " + r.getInteger(1, maxPartitions + 1));
        }
        options.add("AUTO_PARTITIONING_MAX_PARTITIONS_COUNT = " + maxPartitions);
        if (Randomly.getBoolean()) {
            String initial = Randomly.getBoolean() ? uniformPartitions(r, firstKeyType, maxPartitions)
                    : partitionAtKeys(r, firstKeyType, maxPartitions);
            if (initial != null) {
                options.add(initial);
            }
        }
        if (Randomly.getBooleanWithRatherLowProbability()) {
            // deprecated, still accepted (table.md)
            options.add("KEY_BLOOM_FILTER = " + Randomly.fromOptions("ENABLED", "DISABLED"));
        }
        return Randomly.nonEmptySubset(options, options.size());
    }

    // table.md: the first key column must be Uint64 or Uint32
    private static String uniformPartitions(Randomly r, YDBDataType firstKeyType, int maxPartitions) {
        switch (firstKeyType) {
        case UINT64:
            return "UNIFORM_PARTITIONS = " + r.getInteger(1, maxPartitions + 1);
        default:
            return null;
        }
    }

    // values of the first key column, ascending; n boundaries make n + 1 partitions
    private static String partitionAtKeys(Randomly r, YDBDataType firstKeyType, int maxPartitions) {
        if (maxPartitions < 2) {
            return null;
        }
        TreeSet<Integer> boundaries = new TreeSet<>();
        int nr = (int) r.getInteger(1, maxPartitions);
        while (boundaries.size() < nr) {
            boundaries.add((int) r.getInteger(0, MAX_BOUNDARY + 1));
        }
        List<String> literals = new ArrayList<>();
        for (int value : boundaries) {
            YDBConstant literal;
            switch (firstKeyType) {
            case INT32:
                literal = YDBConstant.createInt32(value);
                break;
            case INT64:
                literal = YDBConstant.createInt64(value);
                break;
            case UINT64:
                literal = YDBConstant.createUint64(value);
                break;
            default:
                return null;
            }
            literals.add(YDBToStringVisitor.asString(literal));
        }
        return "PARTITION_AT_KEYS = (" + String.join(", ", literals) + ")";
    }

}

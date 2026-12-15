package sqlancer.ydb.gen;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;

import sqlancer.GlobalState;
import sqlancer.Randomly;
import sqlancer.SQLConnection;
import sqlancer.common.query.ExpectedErrors;
import sqlancer.common.query.SQLQueryAdapter;
import sqlancer.ydb.YDBErrors;
import sqlancer.ydb.YDBGlobalState;
import sqlancer.ydb.YDBSchema.YDBColumn;
import sqlancer.ydb.YDBSchema.YDBDataType;
import sqlancer.ydb.YDBSchema.YDBStoreType;
import sqlancer.ydb.YDBSchema.YDBTable;

/**
 * Local indexes of column tables: <code>ALTER TABLE ... ADD INDEX &lt;name&gt; LOCAL USING bloom_filter |
 * bloom_ngram_filter | min_max ON (&lt;column&gt;) [WITH (...)]</code> and <code>ALTER TABLE ... DROP INDEX
 * &lt;name&gt;</code> (core/yql/reference/syntax/alter_table/indexes.md). Column tables take exactly one column per
 * local index.
 *
 * <p>
 * The table description of the YDB SDK does not return the local indexes of a column table (checked on YDB), so the
 * names live in a registry: global state to table path to index name to column and kind. An index is registered only
 * after its ADD INDEX succeeded and removed after its DROP INDEX succeeded; if the registry and the database disagree
 * (a statement that took effect but failed with a transient error), the refusal is an expected error.
 * </p>
 */
public final class YDBLocalIndexGenerator {

    // per global state: a thread reuses the database name, and so the table paths, for every new database it generates,
    // with a new global state each time; weak keys let finished databases go
    private static final Map<YDBGlobalState, Map<String, Map<String, LocalIndex>>> REGISTRY = Collections
            .synchronizedMap(new WeakHashMap<>());

    // core/yql/reference/syntax/_includes/bloom_skip_index_parameters.md: (0, 1); the documented default is 0.1
    private static final String[] BLOOM_FALSE_POSITIVE_PROBABILITIES = { "0.0001", "0.001", "0.01", "0.05", "0.1" };

    // a lower bound of the same documented range (0, 1) for n-gram filters, which are kept at 0.05 or less
    private static final String[] NGRAM_FALSE_POSITIVE_PROBABILITIES = { "0.0001", "0.001", "0.01", "0.05" };

    // bloom_skip_index_parameters.md: ngram_size is an integer from 3 to 8
    private static final int MIN_NGRAM_SIZE = 3;
    private static final int MAX_NGRAM_SIZE = 8;

    /*
     * Off for now: database nodes restarted during trial runs while ADD INDEX ... bloom_ngram_filter was in flight, and
     * what triggers the restarts is not established. The syntax itself works. Set to true to generate this kind again.
     */
    private static final boolean NGRAM_INDEX_ENABLED = false;

    private YDBLocalIndexGenerator() {
    }

    enum Kind {
        BLOOM_FILTER("bloom_filter"), //
        BLOOM_NGRAM_FILTER("bloom_ngram_filter"), //
        MIN_MAX("min_max");

        private final String yqlName;

        Kind(String yqlName) {
            this.yqlName = yqlName;
        }
    }

    static final class LocalIndex {
        final String column;
        final Kind kind;

        LocalIndex(String column, Kind kind) {
            this.column = column;
            this.kind = kind;
        }
    }

    /**
     * Whether a column of the given type can be indexed by the given kind of local index of a column table.
     *
     * @param kind
     *            the kind of index
     * @param type
     *            the column type
     *
     * @return whether the database accepts the index on such a column
     */
    static boolean supports(Kind kind, YDBDataType type) {
        if (kind == Kind.BLOOM_NGRAM_FILTER && !NGRAM_INDEX_ENABLED) {
            return false;
        }
        switch (type) {
        case UTF8:
            return true; // the only String/Utf8 type: bloom_ngram_filter takes String and Utf8 columns
        case INT32:
        case INT64:
        case UINT64:
        case DOUBLE:
        case BOOL:
        case TIMESTAMP:
            // bloom_filter: types with equality except Yson/Json/JsonDocument; min_max: all but Json/JsonDocument
            return kind != Kind.BLOOM_NGRAM_FILTER;
        default:
            return false;
        }
    }

    static boolean hasMinMaxIndex(YDBGlobalState globalState, YDBTable table, String column) {
        return indexesOf(globalState, table).values().stream()
                .anyMatch(i -> i.kind == Kind.MIN_MAX && i.column.equals(column));
    }

    private static Map<String, LocalIndex> indexesOf(YDBGlobalState globalState, YDBTable table) {
        return tablesOf(globalState).getOrDefault(table.getPath(), Map.of());
    }

    private static Map<String, Map<String, LocalIndex>> tablesOf(YDBGlobalState globalState) {
        return REGISTRY.computeIfAbsent(globalState, g -> new ConcurrentHashMap<>());
    }

    public static SQLQueryAdapter addIndex(YDBGlobalState globalState) {
        Kind kind = Randomly.fromOptions(Kind.values());
        YDBTable table = globalState.getSchema().getRandomTableOrBailout(t -> t.getStoreType() == YDBStoreType.COLUMN
                && t.getColumns().stream().anyMatch(c -> supports(kind, c.getPrimitiveType())));
        // the database refuses a second index of the same kind on a column, so such a column is not chosen
        YDBColumn column = table
                .getRandomColumnOrBailout(c -> supports(kind, c.getPrimitiveType()) && indexesOf(globalState, table)
                        .values().stream().noneMatch(i -> i.kind == kind && i.column.equals(c.getName())));
        String name = freeIndexName(globalState, table);
        StringBuilder sb = new StringBuilder("ALTER TABLE ");
        sb.append(globalState.getQuotedTablePath(table.getName()));
        sb.append(" ADD INDEX ").append(name).append(" LOCAL USING ").append(kind.yqlName);
        sb.append(" ON (").append(column.getName()).append(')');
        List<String> parameters = new ArrayList<>();
        switch (kind) {
        case BLOOM_FILTER:
            if (Randomly.getBoolean()) {
                parameters.add(
                        "false_positive_probability = " + Randomly.fromOptions(BLOOM_FALSE_POSITIVE_PROBABILITIES));
            }
            break;
        case BLOOM_NGRAM_FILTER:
            if (Randomly.getBoolean()) {
                parameters.add(
                        "ngram_size = " + globalState.getRandomly().getInteger(MIN_NGRAM_SIZE, MAX_NGRAM_SIZE + 1));
            }
            parameters.add("false_positive_probability = " + Randomly.fromOptions(NGRAM_FALSE_POSITIVE_PROBABILITIES));
            if (Randomly.getBoolean()) {
                parameters.add("case_sensitive = " + Randomly.getBoolean());
            }
            break;
        case MIN_MAX:
            break; // min_max_index_parameters.md: no parameters
        default:
            throw new AssertionError(kind);
        }
        if (!parameters.isEmpty()) {
            sb.append(" WITH (").append(String.join(", ", parameters)).append(')');
        }
        ExpectedErrors errors = new ExpectedErrors();
        YDBErrors.addLocalIndexErrors(errors);
        return new RegistryUpdate(sb.toString(), errors, table.getPath(), name, column.getName(), kind);
    }

    public static SQLQueryAdapter dropIndex(YDBGlobalState globalState) {
        YDBTable table = globalState.getSchema().getRandomTableOrBailout(t -> !indexesOf(globalState, t).isEmpty());
        String name = Randomly.fromList(new ArrayList<>(indexesOf(globalState, table).keySet()));
        String sql = "ALTER TABLE " + globalState.getQuotedTablePath(table.getName()) + " DROP INDEX " + name;
        ExpectedErrors errors = new ExpectedErrors();
        YDBErrors.addLocalIndexErrors(errors);
        return new RegistryUpdate(sql, errors, table.getPath(), name, null, null);
    }

    private static String freeIndexName(YDBGlobalState globalState, YDBTable table) {
        Map<String, LocalIndex> indexes = indexesOf(globalState, table);
        for (int i = 0;; i++) {
            if (!indexes.containsKey("i" + i)) {
                return "i" + i;
            }
        }
    }

    /**
     * A statement that updates the registry once it succeeded: registers the index, or removes it if kind is null.
     */
    private static final class RegistryUpdate extends SQLQueryAdapter {

        private static final long serialVersionUID = 1L;

        private final String path;
        private final String name;
        private final String column;
        private final Kind kind;

        RegistryUpdate(String sql, ExpectedErrors errors, String path, String name, String column, Kind kind) {
            super(sql, errors, false);
            this.path = path;
            this.name = name;
            this.column = column;
            this.kind = kind;
        }

        @Override
        public <G extends GlobalState<?, ?, SQLConnection>> boolean execute(G globalState, String... fills)
                throws SQLException {
            boolean success = super.execute(globalState, fills);
            if (success) {
                if (kind == null) {
                    tablesOf((YDBGlobalState) globalState).getOrDefault(path, new LinkedHashMap<>()).remove(name);
                } else {
                    register((YDBGlobalState) globalState, path, name, column, kind);
                }
            }
            return success;
        }
    }

    static void register(YDBGlobalState globalState, String path, String name, String column, Kind kind) {
        tablesOf(globalState).computeIfAbsent(path, p -> new LinkedHashMap<>()).put(name, new LocalIndex(column, kind));
    }

}

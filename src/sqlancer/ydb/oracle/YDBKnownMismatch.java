package sqlancer.ydb.oracle;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import sqlancer.ydb.YDBSchema.YDBTable;
import sqlancer.ydb.bugs.YDBKnownBug;

/**
 * An unordered comparison has no server status. Only a reviewed pair of queries, schema and both complete bags of rows
 * may identify a known mismatch. A different value or multiplicity must still fail.
 */
final class YDBKnownMismatch {

    private static final Map<String, YDBKnownBug> REVIEWED = Map.of(
            // Date primary key compared to wide dates outside its range (local-ydb 26.4.1.5).
            // WHERE, NOT BETWEEN with a lower bound in 4797, 21 -> 7
            "LdLti1rWA3fkCLQ8mNrYf9ATPksKASRcVDvaXb195jA=", YDBKnownBug.NARROW_DATE_KEY_AGAINST_WIDE_DATE,
            // GROUP BY, <= 1969-12-31, 21 -> 0
            "yXoDJ7jiEVh4ncE99LCuv41uU40Cvx7/Zqc4o2CE9NA=", YDBKnownBug.NARROW_DATE_KEY_AGAINST_WIDE_DATE,
            // DISTINCT, > 148107-12-31, 21 -> 0
            "xqwuPYAg4pajPDd4WWwEeb3kVWKKNlPcGSzMXhavIC4=", YDBKnownBug.NARROW_DATE_KEY_AGAINST_WIDE_DATE,
            // DISTINCT, BETWEEN with an upper bound before 1970, 21 -> 0
            "MCESEG1CybMvAnpojXxm0Mejiai86IE9wwDyvLPBEYs=", YDBKnownBug.NARROW_DATE_KEY_AGAINST_WIDE_DATE,
            // HAVING, >= -144169-01-01, 21 -> 0
            "a5B45KNgdK+7Q1XBmvSG8n50c9OS9aFlqguxMjpOS3o=", YDBKnownBug.NARROW_DATE_KEY_AGAINST_WIDE_DATE,
            // MAX, BETWEEN with a lower bound in 54612, 2101-10-17 -> NULL
            "UQcg3k23Y27qa61HZX6PxZg7DcbAfJNUpk6YMxHhGr8=", YDBKnownBug.NARROW_DATE_KEY_AGAINST_WIDE_DATE,
            // WHERE, range on Decimal(22,9) column table key, 16 -> 7
            "kBctiZPKGDt2lUXymGBf5DbikBxhh7AkQfDSUsHYiKo=", YDBKnownBug.DECIMAL_KEY_ON_COLUMN_TABLES);

    static void validateSignatures() {
        for (String signature : REVIEWED.keySet()) {
            if (Base64.getDecoder().decode(signature).length != 32) {
                throw new AssertionError(signature);
            }
        }
    }

    private YDBKnownMismatch() {
    }

    static YDBKnownBug find(YDBTable table, String from, String first, String second, List<List<String>> left,
            List<List<String>> right) {
        String schema = table.getStoreType() + table.getColumns().stream()
                .map(c -> c.getName() + ":" + c.getType() + ":" + c.isPrimaryKey()).collect(Collectors.joining(","));
        String key = fingerprint(schema, first.replace(from, "{table}"), second.replace(from, "{table}"), left, right);
        System.err.println("YDB mismatch fingerprint " + key + " " + schema);
        return REVIEWED.get(key);
    }

    static String fingerprint(String schema, String first, String second, List<List<String>> left,
            List<List<String>> right) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            String data = field(schema) + field(first) + field(second) + field(bag(left)) + field(bag(right));
            return Base64.getEncoder().encodeToString(digest.digest(data.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new AssertionError(e);
        }
    }

    private static String bag(List<List<String>> rows) {
        return rows.stream().map(row -> row.stream().map(YDBKnownMismatch::field).collect(Collectors.joining()))
                .sorted().map(YDBKnownMismatch::field).collect(Collectors.joining());
    }

    private static String field(String value) {
        return value.length() + ":" + value;
    }
}

package sqlancer.ydb.bugs;

import java.util.Collections;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import tech.ydb.core.StatusCode;

/**
 * Known bugs of YDB that SQLancer runs into, with their tickets, how each shows (an error with a status and a text, a
 * crash of the node with a VERIFY in its log, or a wrong result) and a reproduction checked on local-ydb 26.4.1.5. In
 * the SQL of a reproduction, <code>{t}</code> stands for the table <code>t</code> in the directory of the run, and
 * {@link #BEGIN} and {@link #COMMIT} mark a transaction.
 */
public enum YDBKnownBug {

    MIN_MAX_OF_WIDE_DATE_TYPES("minMaxOfWideDateTypes", "YDB-3841", Kind.ERROR, StatusCode.INTERNAL_ERROR,
            "Unsupported builtin function: (Date32|Datetime64|Timestamp64|Interval64)\\?? (Max|Min)\\(", List.of(),
            "SELECT MAX_OF(Timestamp64(\"2020-01-01T00:00:00Z\"), Timestamp64(\"2021-01-01T00:00:00Z\"))",
            Expected.value("2021-01-01T00:00:00Z"), true),

    NARROW_DATE_KEY_AGAINST_WIDE_DATE("narrowDateKeyAgainstWideDate", "YDB-3833", Kind.WRONG_RESULT, null, null,
            List.of("CREATE TABLE {t} (c0 Int8 NOT NULL, c1 Datetime NOT NULL, PRIMARY KEY (c1, c0))",
                    "UPSERT INTO {t} (c0, c1) VALUES (Int8(\"-1\"), Datetime(\"1970-01-16T00:00:00Z\")), "
                            + "(Int8(\"127\"), Datetime(\"1970-01-01T00:00:00Z\"))"),
            "SELECT COUNT(*) FROM {t} WHERE c1 > Timestamp64(\"1969-12-31T00:00:00Z\")",
            Expected.valueInsteadOf("2", "0"), true),

    MINUS_OVER_FOLDED_SIGNED_MINIMUM("minusOverFoldedSignedMinimum", "YDB-3840", Kind.ERROR, StatusCode.GENERIC_ERROR,
            "Bad atom format for type: Int(8|16|32|64), value: \"(128|32768|2147483648|9223372036854775808)\"",
            List.of(), "SELECT (- COALESCE(Int8(\"-128\"), Int8(\"1\")))", Expected.value("-128"), true),

    PAD_ERROR_IS_INTERNAL_ON_COLUMN_TABLES("padErrorIsInternalOnColumnTables", "YDB-3843", Kind.ERROR,
            StatusCode.INTERNAL_ERROR, "Not 1 symbol in paddingSymbol|Padding length \\(",
            List.of(columnTable("k Int64 NOT NULL, s String"), "UPSERT INTO {t} (k, s) VALUES (1, \"ab\"s)"),
            "SELECT String::RightPad(s, 5ul, \"xy\"s) FROM {t}",
            Expected.status(StatusCode.PRECONDITION_FAILED, "Not 1 symbol in paddingSymbol"), true),

    INFINITY_LITERAL_IN_COLUMN_TABLE_FILTER("infinityLiteralInColumnTableFilter", "YDB-3846", Kind.ERROR,
            StatusCode.INTERNAL_ERROR, "cannot parse float\\((-?nan|-?inf)\\)",
            List.of(columnTable("k Int64 NOT NULL, c Double"), "UPSERT INTO {t} (k, c) VALUES (1, 1.5), (2, NULL)"),
            "SELECT COUNT(*) FROM {t} WHERE c < Double(\"inf\")", Expected.value("1"), true),

    DECIMAL_KEY_AGAINST_OTHER_PRECISION("decimalKeyAgainstOtherPrecision", "YDB-3842", Kind.ERROR,
            StatusCode.INTERNAL_ERROR, "Unsupported types in rounding: Decimal\\(",
            List.of("CREATE TABLE {t} (k Decimal(35,10) NOT NULL, PRIMARY KEY (k))",
                    "UPSERT INTO {t} (k) VALUES (Decimal(\"1\", 35, 10)), (Decimal(\"3\", 35, 10))"),
            "SELECT COUNT(*) FROM {t} WHERE k < Decimal(\"2\", 22, 9)", Expected.value("1"), true),

    DECIMAL_KEY_ON_COLUMN_TABLES("decimalKeyOnColumnTables", "YDBBUGS-840", Kind.WRONG_RESULT, null, null,
            List.of("CREATE TABLE {t} (a Decimal(22,9) NOT NULL, PRIMARY KEY (a)) PARTITION BY HASH(a) "
                    + "WITH (STORE = COLUMN, AUTO_PARTITIONING_MIN_PARTITIONS_COUNT = 1)",
                    "UPSERT INTO {t} (a) VALUES (Decimal(\"-1\", 22, 9)), (Decimal(\"0\", 22, 9)), "
                            + "(Decimal(\"1\", 22, 9))"),
            "SELECT COUNT(*) FROM {t} WHERE a < Decimal(\"0\", 22, 9)", Expected.valueInsteadOf("1", "0"), true),

    NON_UTF8_STRING_ON_COLUMN_TABLES("nonUtf8StringOnColumnTables", "YDB-3844", Kind.ERROR, StatusCode.INTERNAL_ERROR,
            "json_reader\\.cpp:\\d+: Offset: \\d+, Code: 12, Error: Invalid encoding in string|malformed value, parameter: .*type: Utf8",
            List.of(columnTable("k Int64 NOT NULL, c2 String"),
                    "UPSERT INTO {t} (k, c2) VALUES (1, \"a\"s), (2, \"\\xD0\\x01\"s)"),
            "SELECT COUNT(*) FROM {t} WHERE c2 > \"\\x94\"s", Expected.value("1"), true),

    OLAP_FILTER_NOT_CONSTRUCTED("olapFilterNotConstructed", "YDB-3847", Kind.ERROR, StatusCode.INTERNAL_ERROR,
            "KqpOlapFilter was not constructed",
            List.of(columnTable("k Int64 NOT NULL, c1 Int64"),
                    "UPSERT INTO {t} (k, c1) VALUES (1, 1), (2, 2), (3, NULL)"),
            "SELECT COUNT(*) FROM {t} WHERE MIN_OF(c1 = 1l, false) AND (\"ab\"s NOT LIKE \"_\"s)", Expected.value("0"),
            true),

    CONSTANT_ILIKE_IN_OLAP_FILTER("constantIlikeInOlapFilter", "YDB-3845", Kind.ERROR, StatusCode.GENERIC_ERROR,
            "Function local_function has no kernel matching input types \\(scalar\\[uint8\\]\\)",
            List.of(columnTable("k Int64 NOT NULL, c2 Utf8"), "UPSERT INTO {t} (k, c2) VALUES (1, \"a\"u), (2, NULL)"),
            "SELECT COUNT(*) FROM {t} WHERE (\"a\"u NOT ILIKE \"%\"u) OR (c2 IS NULL)", Expected.value("1"), true),

    IN_LIST_WITH_ITS_OWN_COLUMN("inListWithItsOwnColumn", "YDB-3823", Kind.CRASH, null,
            "filter\\.cpp:501[\\s\\S]{0,300}Filter1\\.RecordsCount == Filter2\\.RecordsCount",
            List.of(columnTable("k Int64 NOT NULL, c1 Int64 NOT NULL"),
                    "UPSERT INTO {t} (k, c1) VALUES (1, 1), (2, -5), (3, 7)"),
            "SELECT COUNT(*) FROM {t} WHERE (Int32(\"1\") != Int32(\"2\")) XOR (c1 IN (c1, 5))", Expected.value("0"),
            true),

    // no reproduction has shown it: the scenario checks the data after writes between ADD and DROP COLUMN
    ALTER_COLUMN_OF_COLUMN_TABLES("alterColumnOfColumnTables", "YDB-3821", Kind.CRASH, null,
            "validation\\.cpp:7[\\s\\S]{0,300}Schema at index 1 was different",
            List.of(columnTable("k Int64 NOT NULL, c Int64"), "UPSERT INTO {t} (k, c) VALUES (1, 10), (2, 20)",
                    "ALTER TABLE {t} ADD COLUMN w Uint64", "UPSERT INTO {t} (k, c, w) VALUES (2, 21, 2), (3, 30, 3)",
                    "ALTER TABLE {t} DROP COLUMN w", "UPSERT INTO {t} (k, c) VALUES (3, 31), (4, 40)",
                    "ALTER TABLE {t} ADD COLUMN w Utf8",
                    "UPSERT INTO {t} (k, c, w) VALUES (1, 11, \"a\"u), (5, 50, \"b\"u)"),
            "SELECT CAST(COUNT(*) AS String) || \"/\" || CAST(SUM(c) AS String) || \"/\" || CAST(COUNT(w) AS String) "
                    + "FROM {t}",
            Expected.value("5/153/2"), false),

    CTAS_FAILS_WITHOUT_ERROR_ISSUE("ctasFailsWithoutErrorIssue", "YDB-3852", Kind.ERROR, StatusCode.GENERIC_ERROR,
            // only warnings among the issues; the statement must be a CREATE TABLE AS SELECT (getStatement)
            "^(?![\\s\\S]*\\(S_(ERROR|FATAL)\\))(?=[\\s\\S]*\\(S_WARNING\\))[\\s\\S]*At function: PersistableRepr",
            List.of("CREATE TABLE {t0} (c0 Int64 NOT NULL, c1 Uint32 NOT NULL, c2 String, PRIMARY KEY (c0)) "
                    + "PARTITION BY HASH(c0) WITH (STORE = COLUMN, AUTO_PARTITIONING_MIN_PARTITIONS_COUNT = 1)",
                    "UPSERT INTO {t0} (c0, c1, c2) VALUES (1, 5u, \"ab\"s), (2, 0u, NULL), (3, 1802032602u, \"[\"s)",
                    "CREATE TABLE {t} (PRIMARY KEY (c1)) WITH (STORE = COLUMN, AUTO_PARTITIONING_MIN_PARTITIONS_COUNT = 1) "
                            + "AS SELECT c0, c2, c1 FROM {t0} WHERE (String::ToLower(COALESCE(c2, c2)) BETWEEN "
                            + "IF((c1 NOT BETWEEN 1802032601ul AND Uint32(\"0\")), NVL(\"[\"u, \"!p<\"u), "
                            + "CAST(\"'\"u AS Utf8)) AND ((IF(true, \"%Z'\"s, c2)) || (c2)))"),
            "SELECT COUNT(*) FROM {t}",
            Expected.sameAs("SELECT COUNT(*) FROM {t0} WHERE (String::ToLower(COALESCE(c2, c2)) BETWEEN "
                    + "IF((c1 NOT BETWEEN 1802032601ul AND Uint32(\"0\")), NVL(\"[\"u, \"!p<\"u), "
                    + "CAST(\"'\"u AS Utf8)) AND ((IF(true, \"%Z'\"s, c2)) || (c2)))"),
            true),

    COLUMN_COMPRESSION_OR_ENCODING_CHANGE("columnCompressionOrEncodingChange", "YDB-3822", Kind.CRASH, null,
            "it != Accessors\\.end\\(\\);fline=collection\\.h:504",
            // first seen after SET COMPRESSION / SET ENCODING, which alone does not reproduce it; the same VERIFY
            // comes from the query of IN_LIST_WITH_ITS_OWN_COLUMN
            List.of("CREATE TABLE {t} (k Int64 NOT NULL, c1 Int64 NOT NULL, PRIMARY KEY (k)) PARTITION BY HASH(k) "
                    + "WITH (STORE = COLUMN)", "UPSERT INTO {t} (k, c1) VALUES (1, 1), (2, -5), (3, 7)"),
            "SELECT COUNT(*) FROM {t} WHERE (Int32(\"1\") != Int32(\"2\")) XOR (c1 IN (c1, 5))", Expected.value("0"),
            true),

    // the row table {r} goes through the same transaction as a control: the bug gives 2/3
    SECOND_UPDATE_IN_TRANSACTION_ON_COLUMN_TABLES("columnTableTransactions", "YDB-3836", Kind.WRONG_RESULT, null, null,
            List.of(columnTable("k Int64 NOT NULL, v Int64"),
                    "CREATE TABLE {r} (k Int64 NOT NULL, v Int64, PRIMARY KEY (k))",
                    "UPSERT INTO {t} (k, v) VALUES (1, 1)", "UPSERT INTO {r} (k, v) VALUES (1, 1)", YDBKnownBug.BEGIN,
                    "UPDATE {t} SET v = 2", "UPDATE {t} SET v = 3", YDBKnownBug.COMMIT, YDBKnownBug.BEGIN,
                    "UPDATE {r} SET v = 2", "UPDATE {r} SET v = 3", YDBKnownBug.COMMIT),
            "$c = (SELECT v FROM {t} WHERE k = 1); $r = (SELECT v FROM {r} WHERE k = 1); "
                    + "SELECT CAST($c AS String) || \"/\" || CAST($r AS String)",
            Expected.valueInsteadOf("3/3", "2/3"), true);

    /** A setup step that starts a serializable transaction: autocommit is off until {@link #COMMIT}. */
    public static final String BEGIN = "-- begin a serializable transaction";
    /** A setup step that commits the transaction and turns autocommit back on. */
    public static final String COMMIT = "-- commit";

    private static final Pattern TABLE = Pattern.compile("\\{(\\w+)\\}");
    private static final Pattern CTAS = Pattern.compile("^\\s*CREATE TABLE\\b[\\s\\S]*\\bAS\\s+SELECT\\b",
            Pattern.CASE_INSENSITIVE);

    private final String flag;
    private final String ticket;
    private final Kind kind;
    private final StatusCode status;
    private final Pattern signature;
    private final List<String> setup;
    private final String trigger;
    private final Expected expected;
    private final boolean reproduced;

    YDBKnownBug(String flag, String ticket, Kind kind, StatusCode status, String signature, List<String> setup,
            String trigger, Expected expected, boolean reproduced) {
        this.flag = flag;
        this.ticket = ticket;
        this.kind = kind;
        this.status = status;
        this.signature = signature == null ? null : Pattern.compile(signature);
        this.setup = Collections.unmodifiableList(setup);
        this.trigger = trigger;
        this.expected = expected;
        this.reproduced = reproduced;
    }

    private static String columnTable(String columns) {
        return "CREATE TABLE {t} (" + columns + ", PRIMARY KEY (k)) PARTITION BY HASH(k) "
                + "WITH (STORE = COLUMN, AUTO_PARTITIONING_MIN_PARTITIONS_COUNT = 1)";
    }

    /** @return the name of the bug in the generator, as the YDBBugs flag was called */
    public String getFlag() {
        return flag;
    }

    /** @return the tracker ticket */
    public String getTicket() {
        return ticket;
    }

    public Kind getKind() {
        return kind;
    }

    /** @return the status of an ERROR bug, null for the other kinds */
    public StatusCode getStatus() {
        return status;
    }

    /** @return the text of the error (ERROR) or of the VERIFY in the node log (CRASH), null for WRONG_RESULT */
    public Pattern getSignature() {
        return signature;
    }

    /** @return the statements before the trigger */
    public List<String> getSetup() {
        return setup;
    }

    /** @return the query whose single value (or error) shows the bug */
    public String getTrigger() {
        return trigger;
    }

    public Expected getExpected() {
        return expected;
    }

    /** @return the first value the trigger gives because of a WRONG_RESULT bug, null for the other kinds */
    public String getBuggyValue() {
        return expected.buggyValue;
    }

    /**
     * @return whether the reproduction has shown the bug; if not, it is a regression scenario and its correct answer
     *         only makes the bug a candidate for a fix
     */
    public boolean isReproduced() {
        return reproduced;
    }

    /** @return whether the bug shows only on column tables, so the same failure elsewhere is not this bug */
    public boolean isColumnTablesOnly() {
        switch (this) {
        case PAD_ERROR_IS_INTERNAL_ON_COLUMN_TABLES:
        case INFINITY_LITERAL_IN_COLUMN_TABLE_FILTER:
        case NON_UTF8_STRING_ON_COLUMN_TABLES:
        case OLAP_FILTER_NOT_CONSTRUCTED:
        case CONSTANT_ILIKE_IN_OLAP_FILTER:
            return true;
        default:
            return false;
        }
    }

    /** @return what the failing statement must be (from its start) for an ERROR bug, null if any statement */
    public Pattern getStatement() {
        return this == CTAS_FAILS_WITHOUT_ERROR_ISSUE ? CTAS : null;
    }

    /**
     * Puts the tables of a statement into a directory.
     *
     * @param sql
     *            the statement, with <code>{t}</code> for table t
     * @param dir
     *            the directory, relative to the database
     *
     * @return the statement with quoted paths
     */
    public String inDirectory(String sql, String dir) {
        Matcher m = TABLE.matcher(sql);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            m.appendReplacement(sb, Matcher.quoteReplacement("`" + dir + "/" + m.group(1) + "`"));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    /** How a bug shows. */
    public enum Kind {
        /** A statement fails with a status and a text that the correct answer would not have. */
        ERROR,
        /** The node aborts; the VERIFY is in the node log. */
        CRASH,
        /** A query gives a wrong answer. */
        WRONG_RESULT
    }

    /**
     * The correct answer of a reproduction: the value of the trigger, the value of a reference query run after the
     * setup, or an error status with its text.
     */
    public static final class Expected {
        private final String value;
        private final String reference;
        private final StatusCode status;
        private final Pattern text;
        private final String buggyValue;

        private Expected(String value, String reference, StatusCode status, String text, String buggyValue) {
            this.value = value;
            this.buggyValue = buggyValue;
            this.reference = reference;
            this.status = status;
            this.text = text == null ? null : Pattern.compile(text);
        }

        static Expected value(String value) {
            return new Expected(value, null, null, null, null);
        }

        // the WRONG_RESULT bug gives buggyValue
        static Expected valueInsteadOf(String value, String buggyValue) {
            return new Expected(value, null, null, null, buggyValue);
        }

        static Expected sameAs(String reference) {
            return new Expected(null, reference, null, null, null);
        }

        static Expected status(StatusCode status, String text) {
            return new Expected(null, null, status, text, null);
        }

        /** @return the correct value of the trigger, null if it comes from the reference query or is an error */
        public String getValue() {
            return value;
        }

        /** @return the query whose value the trigger must give, or null */
        public String getReference() {
            return reference;
        }

        /** @return the correct error status, null if the trigger must succeed */
        public StatusCode getStatus() {
            return status;
        }

        /** @return the text the correct error has, or null */
        public Pattern getText() {
            return text;
        }
    }

}

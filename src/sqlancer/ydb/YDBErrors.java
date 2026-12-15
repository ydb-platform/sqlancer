package sqlancer.ydb;

import java.util.EnumSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

import sqlancer.common.query.ExpectedErrors;
import tech.ydb.core.StatusCode;
import tech.ydb.jdbc.exception.YdbStatusable;

/**
 * The single catalog of the errors the provider expects from YDB.
 *
 * <p>
 * Rules: every entry is an exact substring of a real error message, with its source (a documentation page or an
 * observation on YDB) in a comment next to it. Broad patterns that would swallow a real bug ("Error", "Internal error",
 * "Unexpected", a bare status code such as GENERIC_ERROR) are not allowed. One entry is one line.
 * </p>
 *
 * <p>
 * Transient states of the shared database are not expected errors: they are recognised by their status code (see
 * {@link #isTransient(StatusCode)}), and the statement is skipped through IgnoreMeException by {@link YDBConnection},
 * instead of being matched against message text.
 * </p>
 */
public final class YDBErrors {

    /**
     * Status codes of transient states. Sources: the YDB documentation on server status codes
     * (core/reference/ydb-sdk/ydb-status-codes.md: ABORTED, UNAVAILABLE, OVERLOADED, BAD_SESSION, SESSION_EXPIRED are
     * retryable, UNDETERMINED is conditionally retryable) and the retry policy of the YDB Java SDK the JDBC driver is
     * built on (tech.ydb.core.StatusCode RETRYABLE_STATUSES and IDEMPOTENT_RETRYABLE_STATUSES, plus TIMEOUT and the
     * client deadlines, which the driver's ExceptionFactory reports as transient SQL exceptions). A statement that
     * fails with one of them may or may not have taken effect, so it is skipped and not retried. One status is one
     * line.
     */
    private static final Set<StatusCode> TRANSIENT = EnumSet.noneOf(StatusCode.class);
    private static final AtomicLong TRANSPORT_UNAVAILABLE = new AtomicLong();

    static {
        TRANSIENT.add(StatusCode.ABORTED);
        TRANSIENT.add(StatusCode.UNAVAILABLE);
        TRANSIENT.add(StatusCode.OVERLOADED);
        TRANSIENT.add(StatusCode.BAD_SESSION);
        TRANSIENT.add(StatusCode.SESSION_EXPIRED);
        TRANSIENT.add(StatusCode.SESSION_BUSY);
        TRANSIENT.add(StatusCode.TIMEOUT);
        TRANSIENT.add(StatusCode.UNDETERMINED);
        TRANSIENT.add(StatusCode.TRANSPORT_UNAVAILABLE);
        TRANSIENT.add(StatusCode.CLIENT_RESOURCE_EXHAUSTED);
        TRANSIENT.add(StatusCode.CLIENT_CANCELLED);
        TRANSIENT.add(StatusCode.CLIENT_INTERNAL_ERROR);
        TRANSIENT.add(StatusCode.CLIENT_DEADLINE_EXCEEDED);
        TRANSIENT.add(StatusCode.CLIENT_DEADLINE_EXPIRED);
    }

    private YDBErrors() {
    }

    /**
     * Errors of generated expressions (WHERE predicates and the SELECTs of the oracles). One entry is one line:
     * <code>errors.add("exact substring"); // source</code>.
     *
     * @param errors
     *            the expected errors to add to
     */
    public static void addExpressionErrors(ExpectedErrors errors) {
        // the expression generator is typed and only builds expressions that type-check; these are runtime errors
        // String::LeftPad/RightPad runtime errors match only with their status: a column table reports the same text as
        // INTERNAL_ERROR, and that must stay unexpected
        errors.addRegexString("(?s)PRECONDITION_FAILED.*Padding length \\("); // observed on YDB
        errors.addRegexString("(?s)PRECONDITION_FAILED.*Not 1 symbol in paddingSymbol"); // observed on YDB
        if (YDBBugs.padErrorIsInternalOnColumnTables) {
            errors.add("Padding length (");
            errors.add("Not 1 symbol in paddingSymbol");
        }
        if (YDBBugs.infinityLiteralInColumnTableFilter) {
            errors.addRegexString("(?s)INTERNAL_ERROR.*cannot parse float\\((-?nan|-?inf)\\)");
        }
        if (YDBBugs.decimalKeyAgainstOtherPrecision) {
            errors.add("Unsupported types in rounding: Decimal(");
        }
        if (YDBBugs.nonUtf8StringOnColumnTables) {
            errors.add("Invalid encoding in string");
            errors.addRegexString("malformed value, parameter: .*type: Utf8");
        }
        if (YDBBugs.olapFilterNotConstructed) {
            errors.add("KqpOlapFilter was not constructed");
        }
        if (YDBBugs.constantIlikeInOlapFilter) {
            errors.add("has no kernel matching input types (scalar[uint8])");
        }
        if (YDBBugs.minusOverFoldedSignedMinimum) {
            errors.addRegexString(
                    "Bad atom format for type: Int(8|16|32|64), value: \"(128|32768|2147483648|9223372036854775808)\"");
        }
    }

    /**
     * Errors of CREATE TABLE.
     *
     * @param errors
     *            the expected errors to add to
     */
    public static void addCreateTableErrors(ExpectedErrors errors) {
        // none yet: key and PARTITION BY HASH columns only use the types YDBDataType.isKeyType allows
    }

    /**
     * Errors of UPSERT and other writes.
     *
     * @param errors
     *            the expected errors to add to
     */
    public static void addWriteErrors(ExpectedErrors errors) {
        // none yet: literals have exactly the column type, NULL goes only into Optional columns, and every NOT NULL
        // column is written
    }

    /**
     * Errors of ALTER TABLE ADD COLUMN, DROP COLUMN and ALTER COLUMN. A TTL column cannot be dropped
     * (core/concepts/ttl.md); a column table says so in the words below.
     *
     * @param errors
     *            the expected errors to add to
     */
    public static void addAlterTableErrors(ExpectedErrors errors) {
        errors.add("Incorrect ttl column - not found in scheme"); // ttl.md; observed on YDB
    }

    /**
     * Errors of ADD INDEX ... LOCAL and DROP INDEX on column tables: a second index of the same kind on a column, an
     * index the database does not have (the name registry disagrees with it), the min_max index a TTL depends on
     * (core/yql/reference/syntax/create_table/with.md).
     *
     * @param errors
     *            the expected errors to add to
     */
    public static void addLocalIndexErrors(ExpectedErrors errors) {
        errors.add("it already has BLOOM_FILTER index"); // observed on YDB
        errors.add("it already has MIN_MAX index"); // observed on YDB
        errors.add("Unknown index for drop"); // observed on YDB
        errors.add("TTL column must either be the first PK column, or have a MIN_MAX index"); // with.md
    }

    /**
     * Errors of ALTER TABLE SET (TTL = ...): a column table needs the TTL column to be the first key column or to have
     * a min_max index (core/yql/reference/syntax/create_table/with.md), and the schema read back from the database does
     * not keep the order of the key columns.
     *
     * @param errors
     *            the expected errors to add to
     */
    public static void addTtlErrors(ExpectedErrors errors) {
        errors.add("TTL column must either be the first PK column, or have a MIN_MAX index"); // with.md
    }

    /**
     * Errors of ANALYZE: ANALYZE ... SAMPLE (core/yql/reference/syntax/analyze.md) is switched off on this database.
     *
     * @param errors
     *            the expected errors to add to
     */
    public static void addAnalyzeErrors(ExpectedErrors errors) {
        errors.add("ANALYZE sampling is disabled"); // observed on YDB
        errors.add("ANALYZE command is not supported because `EnableColumnStatistics` feature flag is off");
    }

    /**
     * Errors of ALTER TABLE ... COMPACT: CASCADE compacts secondary indexes too (core/yql/reference/syntax/alter_table/
     * compact.md), and column tables have none.
     *
     * @param errors
     *            the expected errors to add to
     */
    public static void addCompactErrors(ExpectedErrors errors) {
        errors.add("Cascade compaction is not supported for column tables"); // observed on YDB
    }

    /**
     * Errors of INSERT: a key that is already in the table, or a key repeated inside one INSERT (row tables). Only
     * INSERT statements get them; UPSERT and REPLACE overwrite.
     *
     * @param errors
     *            the expected errors to add to
     */
    public static void addInsertErrors(ExpectedErrors errors) {
        errors.add("Conflict with existing key"); // core/yql/reference/syntax/insert_into.md (PRECONDITION_FAILED),
                                                  // observed on YDB
    }

    /**
     * Errors of one statement or one transaction that writes and also reads or writes tables of the other store kind (a
     * row and a column table). Only statements and transactions that mix the kinds on purpose get it.
     *
     * @param errors
     *            the expected errors to add to
     */
    public static void addMixedStoreWriteErrors(ExpectedErrors errors) {
        // core/yql/reference/_includes/limitation-column-row-in-read-only-tx.md, observed on YDB
        errors.add(
                "Write transactions that use both row-oriented and column-oriented tables are disabled at current time");
    }

    /**
     * Errors of a write inside a read-only transaction. Only the transactions that try it on purpose get it.
     *
     * @param errors
     *            the expected errors to add to
     */
    public static void addTransactionErrors(ExpectedErrors errors) {
        errors.add("can't be performed in read only transaction"); // core/concepts/_includes/transactions.md (Snapshot
                                                                   // Read-Only: writes are not allowed), observed on
                                                                   // YDB
    }

    /**
     * Errors of the oracles' own reads (COUNT(*), whole-table SELECT): the node has no memory left for the query in its
     * Resource Manager pool. The read is a plain SELECT of a small table, so the error says nothing about its result;
     * it was observed only right after a database node was lost. Only oracle reads get it, never generated statements.
     *
     * @param errors
     *            the expected errors to add to
     */
    public static void addOracleReadErrors(ExpectedErrors errors) {
        errors.add("Not enough resources to execute query"); // PRECONDITION_FAILED, observed on YDB; query pool of the
                                                             // node:
                                                             // core/reference/configuration/memory_controller_config.md
    }

    public static boolean isTransient(StatusCode code) {
        if (code == StatusCode.TRANSPORT_UNAVAILABLE) {
            TRANSPORT_UNAVAILABLE.incrementAndGet();
        }
        return TRANSIENT.contains(code);
    }

    /**
     * How many TRANSPORT_UNAVAILABLE statuses {@link #isTransient(StatusCode)} has seen, also through
     * {@link #isTransient(Throwable)}: the client could not reach the database. Such a statement is skipped as
     * transient; a test against a local database can require that there was none.
     *
     * @return the number of TRANSPORT_UNAVAILABLE statuses so far
     */
    public static long getTransportUnavailableCount() {
        return TRANSPORT_UNAVAILABLE.get();
    }

    /**
     * Whether an exception, or one of its causes, is a YDB error with a transient status code.
     *
     * @param t
     *            the exception
     *
     * @return whether the statement that threw it should be skipped
     */
    public static boolean isTransient(Throwable t) {
        for (Throwable current = t; current != null; current = current.getCause()) {
            if (current instanceof YdbStatusable && isTransient(((YdbStatusable) current).getStatus().getCode())) {
                return true;
            }
        }
        return false;
    }

}

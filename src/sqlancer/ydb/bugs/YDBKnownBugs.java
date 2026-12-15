package sqlancer.ydb.bugs;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import tech.ydb.core.StatusCode;

/**
 * Tells whether a failure is one of the known YDB bugs of {@link YDBKnownBug}.
 */
public final class YDBKnownBugs {

    private static final String VERIFY = "VERIFY failed";
    private static final Pattern STATEMENT_IN_MESSAGE = Pattern.compile("'[A-Z_]+ >>\\s+");
    // a VERIFY record names the requirement and the place in its first lines
    private static final int VERIFY_LINES = 6;

    private YDBKnownBugs() {
    }

    /**
     * The known bug a failure is. If the node log has VERIFY records, the failure is a CRASH bug whose signature (the
     * requirement and the place) is in the record, and only if every record is a known one: an unknown VERIFY is never
     * hidden behind a known one. Without a VERIFY, an ERROR bug matches if the failure has its status (as
     * <code>Status{code = X(...)</code> or <code>code: X</code>) and its text. A WRONG_RESULT bug has no text and is
     * never matched.
     *
     * @param failureText
     *            the error message, with its causes, or null
     * @param nodeLog
     *            the log of the YDB node during the run, or null
     *
     * @return the bug, empty if the failure is none of them
     */
    public static Optional<YDBKnownBug> match(String failureText, String nodeLog) {
        List<String> verifies = verifyRecords(nodeLog);
        if (!verifies.isEmpty()) {
            YDBKnownBug first = null;
            for (String record : verifies) {
                YDBKnownBug bug = crashOf(record);
                if (bug == null) {
                    return Optional.empty();
                }
                if (first == null) {
                    first = bug;
                }
            }
            return Optional.of(first);
        }
        if (failureText == null) {
            return Optional.empty();
        }
        // the JDBC message holds the statement after "'<KIND> >>" and a space or a line break; the store type is not
        // known
        Matcher statement = STATEMENT_IN_MESSAGE.matcher(failureText);
        return errorBug(failureText, statement.find() ? failureText.substring(statement.end()) : "", true);
    }

    /**
     * The known ERROR bug a failed statement is: the status text has the status and the text of the bug, the statement
     * is of the kind the bug needs (CREATE TABLE AS SELECT for YDB-3852), and a bug of column tables only matches on a
     * column table. Crashes are matched by {@link #match(String, String)} with the node log.
     *
     * @param status
     *            the status with its issues, without the statement
     * @param sql
     *            the statement
     * @param columnTable
     *            whether the statement touches a column table
     *
     * @return the bug, empty if the failure is none of them
     */
    public static Optional<YDBKnownBug> matchStatement(String status, String sql, boolean columnTable) {
        return status == null || sql == null ? Optional.empty() : errorBug(status, sql, columnTable);
    }

    private static Optional<YDBKnownBug> errorBug(String status, String sql, boolean columnTable) {
        for (YDBKnownBug bug : YDBKnownBug.values()) {
            if (bug.getKind() == YDBKnownBug.Kind.ERROR && (columnTable || !bug.isColumnTablesOnly())
                    && hasStatus(status, bug.getStatus()) && bug.getSignature().matcher(status).find()
                    && (bug.getStatement() == null || bug.getStatement().matcher(sql).find())) {
                return Optional.of(bug);
            }
        }
        return Optional.empty();
    }

    /**
     * The VERIFY records of a node log, each with its first lines, up to the next record.
     *
     * @param nodeLog
     *            the log, or null
     *
     * @return the records, empty if there are none
     */
    public static List<String> verifyRecords(String nodeLog) {
        List<String> records = new ArrayList<>();
        if (nodeLog == null) {
            return records;
        }
        for (int at = nodeLog.indexOf(VERIFY); at >= 0; at = nodeLog.indexOf(VERIFY, at + 1)) {
            int end = at;
            for (int i = 0; i < VERIFY_LINES && end >= 0; i++) {
                end = nodeLog.indexOf('\n', end + 1);
            }
            // a record ends at the line of the next one, so that it is never told by the lines of another
            int next = nodeLog.indexOf(VERIFY, at + 1);
            if (end < 0 || next >= 0 && next < end) {
                int lineOfNext = next < 0 ? nodeLog.length() : nodeLog.lastIndexOf('\n', next) + 1;
                end = lineOfNext > at ? lineOfNext : next;
            }
            records.add(nodeLog.substring(at, end));
        }
        return records;
    }

    private static YDBKnownBug crashOf(String record) {
        for (YDBKnownBug bug : YDBKnownBug.values()) {
            if (bug.getKind() == YDBKnownBug.Kind.CRASH && bug.getSignature().matcher(record).find()) {
                return bug;
            }
        }
        return null;
    }

    /**
     * Whether a message holds a status, in either form the SDK prints: <code>Status{code = INTERNAL_ERROR(code=400030),
     * ...}</code> or <code>..., code: INTERNAL_ERROR, ...</code>.
     *
     * @param text
     *            the message
     * @param status
     *            the status
     *
     * @return whether the status is in the message
     */
    public static boolean hasStatus(String text, StatusCode status) {
        return Pattern.compile("code(?: = |: )" + status.name() + "\\b").matcher(text).find();
    }

}

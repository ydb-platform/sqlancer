package sqlancer.ydb.bugs;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

import sqlancer.ydb.YDBOptions;
import tech.ydb.core.StatusCode;

/**
 * Runs the reproduction of one known bug ({@link YDBKnownBug}) in a directory of its own and prints
 * <code>YDBKnownBug &lt;ID&gt; &lt;ticket&gt; &lt;verdict&gt; &lt;detail&gt;</code>: KNOWN_BUG if the bug still shows,
 * POSSIBLY_FIXED if the reproduction gives the correct answer, NEW_BUG if it gives anything else. The exit code is 1
 * for NEW_BUG, 0 otherwise. A CRASH bug takes the node down, so each run needs a YDB of its own
 * (scripts/ydb/ydb-isolated.sh) and its node log.
 *
 * <pre>
 * YDBKnownBugRunner --bug ID [--url JDBC_URL] [--node-log FILE] [--path-prefix DIR]
 * YDBKnownBugRunner --list
 * </pre>
 *
 * The URL and the node log default to the environment variables YDB_URL and YDB_NODE_LOG. A bug without a reproduction
 * prints NO_REPRODUCTION.
 */
public final class YDBKnownBugRunner {

    private static final int VERIFY_WAIT_SECONDS = 20;

    private YDBKnownBugRunner() {
    }

    /** The verdict of a reproduction and what was seen. */
    public static final class Result {
        private final YDBBugVerdict verdict;
        private final String detail;

        Result(YDBBugVerdict verdict, String detail) {
            this.verdict = verdict;
            this.detail = detail;
        }

        public YDBBugVerdict getVerdict() {
            return verdict;
        }

        public String getDetail() {
            return detail;
        }
    }

    /** What a reproduction gave: an error in the setup or the trigger, or the rows of the trigger. */
    static final class Outcome {
        final String error;
        final boolean inSetup;
        final String value;
        final int rows;
        final String referenceValue;

        private Outcome(String error, boolean inSetup, String value, int rows, String referenceValue) {
            this.error = error;
            this.inSetup = inSetup;
            this.value = value;
            this.rows = rows;
            this.referenceValue = referenceValue;
        }

        static Outcome setupFailed(String error) {
            return new Outcome(error, true, null, 0, null);
        }

        static Outcome triggerFailed(String error) {
            return new Outcome(error, false, null, 0, null);
        }

        static Outcome gave(String value, int rows, String referenceValue) {
            return new Outcome(null, false, value, rows, referenceValue);
        }
    }

    public static void main(String[] args) throws Exception {
        if (args.length == 1 && "--list".equals(args[0])) {
            for (YDBKnownBug bug : YDBKnownBug.values()) {
                System.out.println(bug.name());
            }
            return;
        }
        String bugName = null;
        String url = System.getenv().getOrDefault("YDB_URL", YDBOptions.DEFAULT_URL);
        String nodeLog = System.getenv("YDB_NODE_LOG");
        String prefix = "sqlancer/known-bugs";
        for (int i = 0; i + 1 < args.length; i += 2) {
            switch (args[i]) {
            case "--bug":
                bugName = args[i + 1];
                break;
            case "--url":
                url = args[i + 1];
                break;
            case "--node-log":
                nodeLog = args[i + 1];
                break;
            case "--path-prefix":
                prefix = args[i + 1];
                break;
            default:
                throw new IllegalArgumentException("unknown option " + args[i]);
            }
        }
        if (bugName == null) {
            throw new IllegalArgumentException("--bug ID is required, one of " + Arrays.toString(YDBKnownBug.values()));
        }
        YDBKnownBug bug = YDBKnownBug.valueOf(bugName);
        Result result = run(bug, url, nodeLog == null ? null : Paths.get(nodeLog), prefix);
        System.out.println("YDBKnownBug " + bug.name() + " " + bug.getTicket() + " " + result.getVerdict() + " "
                + result.getDetail());
        System.exit(result.getVerdict() == YDBBugVerdict.NEW_BUG ? 1 : 0);
    }

    /**
     * Runs the reproduction of a bug: the setup, the reference query (if the correct value comes from one), and the
     * trigger, which must give one row.
     *
     * @param bug
     *            the bug
     * @param url
     *            the JDBC URL of the database
     * @param nodeLog
     *            the log of the node, null if there is none (a crash then cannot be told apart)
     * @param prefix
     *            the directory, relative to the database, for the tables of the run
     *
     * @return the verdict
     *
     * @throws SQLException
     *             if the connection cannot be opened
     */
    public static Result run(YDBKnownBug bug, String url, Path nodeLog, String prefix) throws SQLException {
        String dir = prefix + "/" + bug.name().toLowerCase(Locale.ROOT) + "-" + System.nanoTime();
        Outcome outcome;
        try (Connection con = DriverManager.getConnection(url); Statement s = con.createStatement()) {
            outcome = reproduce(bug, con, s, dir);
        }
        if (outcome.error != null) {
            System.err.println(outcome.error);
        }
        String log = readNodeLog(nodeLog,
                outcome.error != null && YDBKnownBugs.hasStatus(outcome.error, StatusCode.TRANSPORT_UNAVAILABLE));
        return classify(bug, outcome, log);
    }

    private static Outcome reproduce(YDBKnownBug bug, Connection con, Statement s, String dir) {
        String referenceValue = null;
        try {
            for (String sql : bug.getSetup()) {
                if (YDBKnownBug.BEGIN.equals(sql)) {
                    con.setTransactionIsolation(Connection.TRANSACTION_SERIALIZABLE);
                    con.setAutoCommit(false);
                } else if (YDBKnownBug.COMMIT.equals(sql)) {
                    con.commit();
                    con.setAutoCommit(true);
                } else {
                    s.execute(bug.inDirectory(sql, dir));
                }
            }
            if (bug.getExpected().getReference() != null) {
                try (ResultSet rs = s.executeQuery(bug.inDirectory(bug.getExpected().getReference(), dir))) {
                    referenceValue = rs.next() ? rs.getString(1) : null;
                }
            }
        } catch (SQLException e) {
            return Outcome.setupFailed(text(e));
        }
        try (ResultSet rs = s.executeQuery(bug.inDirectory(bug.getTrigger(), dir))) {
            String value = null;
            int rows = 0;
            while (rs.next()) {
                if (rows++ == 0) {
                    value = rs.getString(1);
                }
            }
            return Outcome.gave(value, rows, referenceValue);
        } catch (SQLException e) {
            return Outcome.triggerFailed(text(e));
        }
    }

    /**
     * The verdict of a reproduction from what it gave. A failed setup is never a fix; a reproduction that has never
     * shown its bug can only make it a candidate.
     *
     * @param bug
     *            the bug
     * @param outcome
     *            what the reproduction gave
     * @param nodeLog
     *            the node log, or null
     *
     * @return the verdict
     */
    static Result classify(YDBKnownBug bug, Outcome outcome, String nodeLog) {
        Optional<YDBKnownBug> matched = YDBKnownBugs.match(outcome.error, nodeLog);
        if (matched.isPresent()) {
            return matched.get() == bug ? new Result(YDBBugVerdict.KNOWN_BUG, oneLine(outcome.error, nodeLog))
                    : new Result(YDBBugVerdict.KNOWN_BUG,
                            "shows " + matched.get().name() + " (" + matched.get().getTicket() + ") instead");
        }
        if (!YDBKnownBugs.verifyRecords(nodeLog).isEmpty()) {
            return new Result(YDBBugVerdict.NEW_BUG, oneLine(null, nodeLog));
        }
        YDBKnownBug.Expected expected = bug.getExpected();
        if (outcome.error != null) {
            if (outcome.inSetup) {
                return new Result(YDBBugVerdict.NEW_BUG, "setup failed: " + oneLine(outcome.error, null));
            }
            boolean expectedError = expected.getStatus() != null
                    && YDBKnownBugs.hasStatus(outcome.error, expected.getStatus())
                    && expected.getText().matcher(outcome.error).find();
            return expectedError ? fixed(bug, "the expected " + expected.getStatus() + " " + expected.getText())
                    : new Result(YDBBugVerdict.NEW_BUG, oneLine(outcome.error, null));
        }
        if (outcome.rows != 1) {
            return new Result(YDBBugVerdict.NEW_BUG, "gives " + outcome.rows + " rows, expected 1");
        }
        if (bug.getBuggyValue() != null && bug.getBuggyValue().equals(outcome.value)) {
            return new Result(YDBBugVerdict.KNOWN_BUG,
                    "gives " + outcome.value + ", expected " + expectedValue(expected, outcome));
        }
        if (expected.getStatus() != null) {
            return new Result(YDBBugVerdict.NEW_BUG, "succeeded, expected " + expected.getStatus());
        }
        String correct = expectedValue(expected, outcome);
        if (correct == null || !correct.equals(outcome.value)) {
            return new Result(YDBBugVerdict.NEW_BUG, "gives " + outcome.value + ", expected " + correct);
        }
        return fixed(bug, "gives " + outcome.value);
    }

    private static String expectedValue(YDBKnownBug.Expected expected, Outcome outcome) {
        return expected.getReference() != null ? outcome.referenceValue : expected.getValue();
    }

    private static Result fixed(YDBKnownBug bug, String detail) {
        return new Result(YDBBugVerdict.POSSIBLY_FIXED,
                bug.isReproduced() ? detail : detail + " (candidate: the bug has no stable reproduction)");
    }

    // the node writes VERIFY some time after the connection breaks; without a broken connection a short wait is enough
    private static String readNodeLog(Path nodeLog, boolean transportBroken) {
        if (nodeLog == null) {
            return null;
        }
        long deadline = System.currentTimeMillis() + (transportBroken ? VERIFY_WAIT_SECONDS : 2) * 1000L;
        String log = "";
        boolean seen = false;
        do {
            try {
                log = new String(Files.readAllBytes(nodeLog), StandardCharsets.UTF_8);
            } catch (IOException e) {
                throw new AssertionError(nodeLog.toString(), e);
            }
            if (!seen && !YDBKnownBugs.verifyRecords(log).isEmpty()) {
                // the lines of the record with the place follow the first one
                seen = true;
                deadline = System.currentTimeMillis() + 1000;
            }
            try {
                Thread.sleep(500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return log;
            }
        } while (System.currentTimeMillis() < deadline);
        return log;
    }

    private static String text(Throwable t) {
        StringBuilder sb = new StringBuilder();
        for (Throwable current = t; current != null; current = current.getCause()) {
            sb.append(current.getMessage()).append('\n');
        }
        return sb.toString();
    }

    private static String oneLine(String error, String nodeLog) {
        String text = error;
        List<String> verifies = YDBKnownBugs.verifyRecords(nodeLog);
        if (!verifies.isEmpty()) {
            text = verifies.get(0);
        }
        if (text == null) {
            return "";
        }
        String line = text.replaceAll("\\s+", " ").trim();
        return line.length() > 300 ? line.substring(0, 300) : line;
    }

}

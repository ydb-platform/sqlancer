package sqlancer.ydb;

import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

import sqlancer.ydb.bugs.YDBKnownBug;
import sqlancer.ydb.bugs.YDBKnownBugs;
import tech.ydb.jdbc.exception.YdbStatusable;

/**
 * Known failures encountered during random generation. Match the server status alone: a string in a generated query, an
 * earlier failure or an unrelated exception must never turn a new bug into a known one.
 */
public final class YDBBugs {

    private static final AtomicLong OCCURRENCES = new AtomicLong();

    private YDBBugs() {
    }

    public static boolean reportKnownError(Throwable failure, String sql, boolean columnTable) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof YdbStatusable) {
                String status = ((YdbStatusable) cause).getStatus().toString();
                Optional<YDBKnownBug> match = YDBKnownBugs.matchStatement(status, sql, columnTable);
                if (match.isEmpty() || match.get().getStatus() != ((YdbStatusable) cause).getStatus().getCode()) {
                    return false;
                }
                report(match.get(), String.valueOf(cause.getMessage()));
                return true;
            }
        }
        return false;
    }

    public static void report(YDBKnownBug bug, String message) {
        OCCURRENCES.incrementAndGet();
        System.err.println("YDB KNOWN_BUG " + bug.getTicket() + " "
                + String.valueOf(message).replace('\n', ' ').replace('\r', ' '));
    }

    public static long getOccurrences() {
        return OCCURRENCES.get();
    }

}

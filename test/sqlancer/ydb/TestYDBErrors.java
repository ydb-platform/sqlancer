package sqlancer.ydb;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Collections;
import java.util.List;

import org.junit.jupiter.api.Test;

import sqlancer.IgnoreMeException;
import tech.ydb.core.Status;
import tech.ydb.core.StatusCode;
import tech.ydb.core.UnexpectedResultException;
import tech.ydb.jdbc.exception.ExceptionFactory;

/**
 * Transient errors without a database: a TRANSPORT_UNAVAILABLE status is counted whether it comes as a status or inside
 * an exception, however long its message, and other transient statuses are not counted; a result set of the provider's
 * connection skips and counts it too.
 */
public class TestYDBErrors {

    @Test
    public void testTransportUnavailableIsCounted() {
        long before = YDBErrors.getTransportUnavailableCount();
        String query = String.join("", Collections.nCopies(10000, "x"));
        Exception e = new RuntimeException(ExceptionFactory.createException("Cannot execute '" + query + "'",
                new UnexpectedResultException("unavailable", Status.of(StatusCode.TRANSPORT_UNAVAILABLE))));
        assertTrue(YDBErrors.isTransient(e));
        assertTrue(YDBErrors.isTransient(StatusCode.TRANSPORT_UNAVAILABLE));
        assertEquals(before + 2, YDBErrors.getTransportUnavailableCount());
        assertTrue(YDBErrors.isTransient(StatusCode.OVERLOADED));
        assertEquals(before + 2, YDBErrors.getTransportUnavailableCount());
    }

    // a statement that succeeds and a result set that fails: the transient error is skipped and counted, any other
    // error comes through as it is
    @Test
    public void testResultSetErrors() throws SQLException {
        SQLException unavailable = ExceptionFactory.createException("Cannot read",
                new UnexpectedResultException("unavailable", Status.of(StatusCode.TRANSPORT_UNAVAILABLE)));
        SQLException other = new SQLException("other");
        for (SQLException error : List.of(unavailable, other)) {
            // only next() fails; close() and every other method of the proxies return null
            ResultSet rs = proxy(ResultSet.class, (p, m, a) -> {
                if ("next".equals(m.getName())) {
                    throw error;
                }
                return null;
            });
            Statement statement = proxy(Statement.class, (p, m, a) -> "executeQuery".equals(m.getName()) ? rs : null);
            Connection connection = proxy(Connection.class,
                    (p, m, a) -> "createStatement".equals(m.getName()) ? statement : null);
            long before = YDBErrors.getTransportUnavailableCount();
            try (YDBConnection con = new YDBConnection(connection); Statement s = con.createStatement();
                    ResultSet read = s.executeQuery("SELECT 1")) {
                if (error == unavailable) {
                    assertThrows(IgnoreMeException.class, read::next);
                    assertEquals(before + 1, YDBErrors.getTransportUnavailableCount());
                } else {
                    assertSame(other, assertThrows(SQLException.class, read::next));
                    assertEquals(before, YDBErrors.getTransportUnavailableCount());
                }
            }
        }
    }

    private static <T> T proxy(Class<T> type, InvocationHandler handler) {
        return type
                .cast(Proxy.newProxyInstance(TestYDBErrors.class.getClassLoader(), new Class<?>[] { type }, handler));
    }

}

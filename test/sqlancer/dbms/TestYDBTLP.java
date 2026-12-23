package sqlancer.dbms;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

/**
 * TLP WHERE against a real YDB database, see {@link YDBTestRun}.
 */
public class TestYDBTLP {

    @Test
    public void testKnownCrashRequiresConnectionLoss() {
        String cause = "Caused by: tech.ydb.core.UnexpectedResultException: Unexpected status, code: UNAVAILABLE, issues: []";
        String transport = "YDBTestRun transport unavailable=1";
        assertTrue(YDBTestRun.connectionLost(List.of(cause)));
        assertTrue(YDBTestRun.connectionLost(List.of(transport)));
        assertFalse(YDBTestRun.connectionLost(List.of("YDBTestRun transport unavailable=0")));
        assertFalse(YDBTestRun.connectionLost(List.of(transport, "Caused by: java.lang.IllegalStateException")));
        assertFalse(YDBTestRun.connectionLost(List.of(cause, "-- The results of the queries differ (1 and 2 rows)")));
    }

    @Test
    public void testYDBTLPWhere() throws Exception {
        YDBTestRun.run("WHERE");
    }

}

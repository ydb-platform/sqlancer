package sqlancer.dbms;

import org.junit.jupiter.api.Test;

/**
 * The DML and READ_MODES oracles against a real YDB database, see {@link YDBTestRun}. Includes multi-statement writes
 * to column tables.
 */
public class TestYDBDml {

    @Test
    public void testYDBDmlOracle() throws Exception {
        YDBTestRun.run("DML");
    }

    @Test
    public void testYDBReadModesOracle() throws Exception {
        YDBTestRun.run("READ_MODES");
    }

}

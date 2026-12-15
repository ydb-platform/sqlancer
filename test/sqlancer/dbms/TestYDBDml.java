package sqlancer.dbms;

import org.junit.jupiter.api.Test;

/**
 * The DML and READ_MODES oracles against a real YDB database, see {@link YDBTestRun}. Multi-statement write
 * transactions stay on row tables (--column-table-transactions false): on column tables both oracles hit a known YDB
 * issue with multi-statement writes to column tables.
 */
public class TestYDBDml {

    @Test
    public void testYDBDmlOracle() throws Exception {
        YDBTestRun.run("DML", "--column-table-transactions", "false");
    }

    @Test
    public void testYDBReadModesOracle() throws Exception {
        YDBTestRun.run("READ_MODES", "--column-table-transactions", "false");
    }

}

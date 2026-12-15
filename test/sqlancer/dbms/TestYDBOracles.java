package sqlancer.dbms;

import org.junit.jupiter.api.Test;

/**
 * Each oracle of sqlancer.ydb.oracle against a real YDB database, see {@link YDBTestRun}.
 */
public class TestYDBOracles {

    @Test
    public void testHaving() throws Exception {
        YDBTestRun.run("HAVING");
    }

    @Test
    public void testAggregate() throws Exception {
        YDBTestRun.run("AGGREGATE");
    }

    @Test
    public void testDistinct() throws Exception {
        YDBTestRun.run("DISTINCT");
    }

    @Test
    public void testGroupBy() throws Exception {
        YDBTestRun.run("GROUP_BY");
    }

    @Test
    public void testQueryPartitioning() throws Exception {
        YDBTestRun.run("QUERY_PARTITIONING");
    }

    @Test
    public void testNoREC() throws Exception {
        YDBTestRun.run("NOREC");
    }

    @Test
    public void testTwin() throws Exception {
        YDBTestRun.run("TWIN");
    }

}

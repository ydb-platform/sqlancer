package sqlancer.dbms;

import org.junit.jupiter.api.Test;

/**
 * TLP WHERE against a real YDB database, see {@link YDBTestRun}.
 */
public class TestYDBTLP {

    @Test
    public void testYDBTLPWhere() throws Exception {
        YDBTestRun.run("WHERE");
    }

}

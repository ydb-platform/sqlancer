package sqlancer.ydb;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

public class TestYDBPaths {

    @Test
    public void testValidPaths() {
        assertEquals("sqlancer/database0", YDBGlobalState.buildPath("sqlancer", "database0", null));
        assertEquals("sqlancer/database0/t1", YDBGlobalState.buildPath("sqlancer", "database0", "t1"));
        assertEquals("p/_db/T_2", YDBGlobalState.buildPath("p", "_db", "T_2"));
        assertEquals("`sqlancer/d/t0`", YDBGlobalState.quote(YDBGlobalState.buildPath("sqlancer", "d", "t0")));
    }

    @Test
    public void testRejectedPrefixes() {
        for (String prefix : new String[] { null, "", "/sqlancer", "/", "my-dir/../x", "..", "a/..", "my-dir/sql`ancer",
                "sqlancer/", "my-dir//sqlancer", "a/./b", ".", "a b", "a\\b", "-a" }) {
            assertThrows(IllegalArgumentException.class, () -> YDBGlobalState.buildPath(prefix, "database0", "t0"),
                    String.valueOf(prefix));
        }
    }

    @Test
    public void testRejectedNames() {
        for (String name : new String[] { null, "", "..", "a/b", "a`b", "0db", "db-1", "db.1", "db 1", "/db", "t;" }) {
            assertThrows(IllegalArgumentException.class, () -> YDBGlobalState.buildPath("sqlancer", name, null),
                    String.valueOf(name));
            if (name != null) { // a null table name is the database directory itself
                assertThrows(IllegalArgumentException.class,
                        () -> YDBGlobalState.buildPath("sqlancer", "database0", name), name);
            }
        }
    }

}

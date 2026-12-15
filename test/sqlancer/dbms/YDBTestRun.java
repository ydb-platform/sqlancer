package sqlancer.dbms;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

import sqlancer.Main;
import sqlancer.ydb.YDBErrors;

/**
 * One short SQLancer run of a YDB oracle against a real YDB database (by default the local one in
 * YDBOptions.DEFAULT_URL), off unless YDB_AVAILABLE=true, so that a plain mvn test does not connect anywhere. The run
 * is one database (<code>--num-tries 1 --max-generated-databases 1</code>) in the directory
 * <code>sqlancer/oracle-&lt;oracle&gt;</code>, tested only if all its tables have rows
 * (<code>--test-only-nonempty-tables</code>). It must finish within the timeout, find nothing and complete at least one
 * oracle check: a run whose checks were all skipped passes nothing. YDB must stay reachable: the provider skips a
 * statement that fails with TRANSPORT_UNAVAILABLE as transient, so the run counts these statuses
 * ({@link YDBErrors#getTransportUnavailableCount}) and must have none.
 *
 * <p>
 * Each run is a JVM of its own ({@link #main}): Main keeps its counters in static fields and does not stop its threads
 * after <code>--timeout-seconds</code>, so a run in the JVM of the tests would leave them to the next test.
 * </p>
 */
final class YDBTestRun {

    private static final int TIMEOUT_SECONDS = 600;
    private static final String CHECKS = "YDBTestRun checks=";
    private static final String FINISHED = "YDBTestRun finished threads=";
    private static final String TRANSPORT_UNAVAILABLE = "YDBTestRun transport unavailable=";

    private YDBTestRun() {
    }

    static void run(String oracle, String... options) throws IOException, InterruptedException {
        assumeTrue(TestConfig.isEnvironmentTrue("YDB_AVAILABLE"));
        List<String> command = new ArrayList<>(List.of(
                Paths.get(System.getProperty("java.home"), "bin", "java").toString(), "-cp",
                System.getProperty("surefire.test.class.path", System.getProperty("java.class.path")),
                YDBTestRun.class.getName(), "--random-seed", "0", "--timeout-seconds", String.valueOf(TIMEOUT_SECONDS),
                "--num-threads", "1", "--num-tries", "1", "--max-generated-databases", "1", "--num-queries", "100",
                "--test-only-nonempty-tables", "true", "ydb", "--path-prefix",
                "sqlancer/oracle-" + oracle.toLowerCase(Locale.ROOT), "--oracle", oracle));
        command.addAll(List.of(options));
        Path log = Paths.get("target", "YDBTestRun-" + oracle + ".log");
        Files.createDirectories(log.getParent());
        Process process = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log.toFile()).start();
        boolean exited = process.waitFor(TIMEOUT_SECONDS + 120, TimeUnit.SECONDS);
        if (!exited) {
            process.destroyForcibly().waitFor();
        }
        List<String> output = Files.readAllLines(log, StandardCharsets.UTF_8);
        output.forEach(System.out::println);
        assertTrue(exited, "the run of " + oracle + " did not exit, see " + log);
        assertEquals(0, process.exitValue(), "the run of " + oracle + " failed, see " + log);
        assertEquals("0", value(output, TRANSPORT_UNAVAILABLE),
                "YDB could not be reached (TRANSPORT_UNAVAILABLE) during the run of " + oracle + ", see " + log);
        assertEquals("1", value(output, FINISHED), "the run of " + oracle + " did not finish within the timeout");
        assertTrue(Long.parseLong(value(output, CHECKS)) > 0,
                "no " + oracle + " check completed on a database with rows");
    }

    private static String value(List<String> output, String prefix) {
        return output.stream().filter(l -> l.startsWith(prefix)).map(l -> l.substring(prefix.length())).findFirst()
                .orElse("-1");
    }

    /**
     * Runs SQLancer with the given arguments, prints the completed checks, the finished threads and the
     * TRANSPORT_UNAVAILABLE statuses, and exits, which also stops the threads a timeout left running.
     *
     * @param args
     *            the SQLancer arguments
     */
    public static void main(String[] args) {
        int exitCode = Main.executeMain(args);
        System.out.println(CHECKS + Main.nrQueries.get());
        System.out.println(FINISHED + Main.threadsShutdown.get());
        System.out.println(TRANSPORT_UNAVAILABLE + YDBErrors.getTransportUnavailableCount());
        System.exit(exitCode);
    }

}

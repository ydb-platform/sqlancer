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
import java.util.Optional;
import java.util.concurrent.TimeUnit;

import sqlancer.Main;
import sqlancer.ydb.YDBBugs;
import sqlancer.ydb.YDBErrors;
import sqlancer.ydb.YDBOptions;
import sqlancer.ydb.bugs.YDBKnownBug;
import sqlancer.ydb.bugs.YDBKnownBugs;

/**
 * One short SQLancer run of a YDB oracle against a real YDB database (by default the local one in
 * YDBOptions.DEFAULT_URL), off unless YDB_AVAILABLE=true, so that a plain mvn test does not connect anywhere. The run
 * is one database (<code>--num-tries 1 --max-generated-databases 1</code>) in the directory
 * <code>sqlancer/oracle-&lt;oracle&gt;</code>, tested only if all its tables have rows
 * (<code>--test-only-nonempty-tables</code>). It must finish within the timeout, find no new bug and complete at least
 * one oracle check: a run whose checks were all skipped passes nothing. YDB must stay reachable: the provider skips a
 * statement that fails with TRANSPORT_UNAVAILABLE as transient, so the run counts these statuses
 * ({@link YDBErrors#getTransportUnavailableCount}) and must have none.
 *
 * <p>
 * YDB_ISOLATED=true starts each run on a disposable node. A known crash is reported and retried with another seed on a
 * new node. A failed comparison, unknown crash or exhausted retry budget fails the test. Each run is a JVM of its own
 * ({@link #main}): Main keeps its counters in static fields and does not stop its threads after
 * <code>--timeout-seconds</code>, so a run in the JVM of the tests would leave them to the next test.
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
        boolean isolated = TestConfig.isEnvironmentTrue("YDB_ISOLATED");
        long seed = Long.parseLong(System.getenv().getOrDefault("YDB_SEED", "0"));
        for (int attempt = 0; attempt < (isolated ? 3 : 1); attempt++) {
            if (runOnce(oracle, seed + attempt, isolated, options)) {
                return;
            }
        }
        throw new AssertionError("no complete run of " + oracle + " after known crashes");
    }

    private static boolean runOnce(String oracle, long seed, boolean isolated, String[] options)
            throws IOException, InterruptedException {
        Path dir = Paths.get("target", "ydb-random", oracle + "-" + seed);
        Files.createDirectories(dir);
        List<String> command = new ArrayList<>();
        if (isolated) {
            command.addAll(List.of("scripts/ydb/ydb-isolated.sh", "--log-dir", dir.toString(), "--", "timeout",
                    String.valueOf(TIMEOUT_SECONDS + 120)));
        }
        command.addAll(List.of(Paths.get(System.getProperty("java.home"), "bin", "java").toString(), "-cp",
                System.getProperty("surefire.test.class.path", System.getProperty("java.class.path")),
                YDBTestRun.class.getName(), "--random-seed", Long.toString(seed), "--timeout-seconds",
                String.valueOf(TIMEOUT_SECONDS), "--num-threads", "1", "--num-tries", "1", "--max-generated-databases",
                "1", "--num-queries", "100", "--test-only-nonempty-tables", "true", "ydb", "--path-prefix",
                "sqlancer/oracle-" + oracle.toLowerCase(Locale.ROOT), "--oracle", oracle));
        command.addAll(List.of(options));
        Path log = dir.resolve("run.log");
        Process process = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log.toFile()).start();
        boolean exited = process.waitFor(TIMEOUT_SECONDS + (isolated ? 540 : 120), TimeUnit.SECONDS);
        if (!exited) {
            process.destroyForcibly().waitFor();
        }
        List<String> output = Files.readAllLines(log, StandardCharsets.UTF_8);
        output.forEach(System.out::println);
        String label = oracle + " seed=" + seed;
        assertTrue(exited, "timeout: " + label);
        if (isolated) {
            String verify = new String(Files.readAllBytes(dir.resolve("verify.txt")), StandardCharsets.UTF_8);
            if (!verify.isBlank()) {
                Optional<YDBKnownBug> crash = YDBKnownBugs.match(null, verify);
                assertTrue(crash.isPresent(), "NEW_BUG " + label + " " + verify);
                assertTrue(connectionLost(output), "VERIFY accompanied by an unrelated failure: " + label);
                assertTrue(process.exitValue() == 0 || process.exitValue() == 255, "runner failed: " + label);
                System.out.println("YDB KNOWN_BUG " + crash.get().getTicket() + " " + label);
                return false;
            }
        }
        assertEquals(0, process.exitValue(), "NEW_BUG or failed run: " + label + ", see " + log);
        assertEquals("1", value(output, FINISHED), "unfinished: " + label);
        assertEquals("0", value(output, TRANSPORT_UNAVAILABLE), "YDB unreachable: " + label);
        assertTrue(Long.parseLong(value(output, CHECKS)) > 0, "no completed checks: " + label);
        String known = value(output, "YDBTestRun known bugs=");
        System.out.println("YDBRun " + label + ("0".equals(known) ? " PASS" : " KNOWN_BUG") + " occurrences=" + known
                + " checks=" + value(output, CHECKS));
        return true;
    }

    // A known node failure alone cannot excuse an unrelated query error in the same process.
    static boolean connectionLost(List<String> output) {
        if (output.stream().anyMatch(line -> line.startsWith("-- The results of the queries differ")
                || line.startsWith("java.lang.AssertionError: Found a potential bug"))) {
            return false;
        }
        Optional<String> cause = output.stream().filter(line -> line.startsWith("Caused by: ")).reduce((a, b) -> b);
        if (cause.isPresent()) {
            return cause.get().matches("Caused by: tech[.]ydb[.]core[.]UnexpectedResultException: Unexpected status, "
                    + "code: (TRANSPORT_UNAVAILABLE|UNAVAILABLE|BAD_SESSION|SESSION_EXPIRED|CLIENT_DEADLINE_EXCEEDED),.*");
        }
        return Long.parseLong(value(output, TRANSPORT_UNAVAILABLE)) > 0
                && output.stream().noneMatch(line -> line.startsWith("java.lang.AssertionError"));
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
        List<String> arguments = new ArrayList<>(List.of(args));
        arguments.addAll(List.of("--url", System.getenv().getOrDefault("YDB_URL", YDBOptions.DEFAULT_URL)));
        int exitCode = Main.executeMain(arguments.toArray(new String[0]));
        System.out.println("YDBTestRun known bugs=" + YDBBugs.getOccurrences());
        System.out.println(CHECKS + Main.nrQueries.get());
        System.out.println(FINISHED + Main.threadsShutdown.get());
        System.out.println(TRANSPORT_UNAVAILABLE + YDBErrors.getTransportUnavailableCount());
        System.exit(exitCode);
    }

}

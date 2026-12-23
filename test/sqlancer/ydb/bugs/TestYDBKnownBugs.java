package sqlancer.ydb.bugs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.Test;

import sqlancer.ydb.bugs.YDBKnownBugRunner.Outcome;

/**
 * The known bugs without a database: the registry is complete, failures are matched by status and text in both forms
 * the SDK prints, crashes by the requirement and place of every VERIFY record, and reproductions get their verdicts.
 */
public class TestYDBKnownBugs {

    private static final String OLAP = "KqpOlapFilter was not constructed.";
    private static final String TRANSPORT = "Status{code = TRANSPORT_UNAVAILABLE(code=401010), issues = [Socket closed]}";
    private static final String FILTER_VERIFY = "[ydb|node_1|stderr] VERIFY failed (2026-12-15T12:53:18.668233Z):\n"
            + "[ydb|node_1|stderr]   ydb/core/formats/arrow/filter/filter.cpp:501\n"
            + "[ydb|node_1|stderr]   Merge(): requirement Filter1.RecordsCount == Filter2.RecordsCount failed\n";
    private static final String ACCESSORS_VERIFY = "[ydb|node_1|stderr] VERIFY failed (2026-12-15T17:34:02Z): "
            + "verification=it != Accessors.end();fline=collection.h:504;id=5;\n"
            + "[ydb|node_1|stderr]   ydb/library/actors/core/log.cpp:918\n";
    private static final String UNKNOWN_VERIFY = "[ydb|node_1|stderr] VERIFY failed (2026-12-15T17:35:00Z):\n"
            + "[ydb|node_1|stderr]   ydb/core/tx/columnshard/other.cpp:12\n"
            + "[ydb|node_1|stderr]   requirement Filter1.RecordsCount == Filter2.RecordsCount failed\n";

    @Test
    public void testRegistry() {
        Set<String> flags = new HashSet<>();
        for (YDBKnownBug bug : YDBKnownBug.values()) {
            assertTrue(flags.add(bug.getFlag()), bug.name());
            assertTrue(bug.getTicket().matches("YDB(BUGS)?-\\d+"), bug.name());
            assertEquals(bug.getKind() == YDBKnownBug.Kind.ERROR, bug.getStatus() != null, bug.name());
            assertEquals(bug.getKind() != YDBKnownBug.Kind.WRONG_RESULT, bug.getSignature() != null, bug.name());
            assertEquals(bug.getKind() == YDBKnownBug.Kind.WRONG_RESULT, bug.getBuggyValue() != null, bug.name());
            assertNotNull(bug.getTrigger(), bug.name());
            YDBKnownBug.Expected expected = bug.getExpected();
            assertEquals(1, (expected.getValue() == null ? 0 : 1) + (expected.getReference() == null ? 0 : 1)
                    + (expected.getStatus() == null ? 0 : 1), bug.name());
            assertEquals(expected.getStatus() != null, expected.getText() != null, bug.name());
        }
        assertEquals(15, flags.size());
    }

    @Test
    public void testMatchByStatusAndText() {
        String status = "Status{code = INTERNAL_ERROR(code=400030), issues = [" + OLAP + " (S_FATAL)]}";
        String unexpected = "Cannot execute 'SELECT 1' with Unexpected status, code: INTERNAL_ERROR, issues: [" + OLAP
                + "]";
        assertEquals(Optional.of(YDBKnownBug.OLAP_FILTER_NOT_CONSTRUCTED), YDBKnownBugs.match(status, null));
        assertEquals(Optional.of(YDBKnownBug.OLAP_FILTER_NOT_CONSTRUCTED), YDBKnownBugs.match(unexpected, null));
        // the same text with another status is not the bug: RightPad on a row table answers PRECONDITION_FAILED
        assertEquals(Optional.empty(), YDBKnownBugs.match(status.replace("INTERNAL_ERROR", "GENERIC_ERROR"), null));
        assertEquals(Optional.empty(), YDBKnownBugs.match(
                "Status{code = PRECONDITION_FAILED(code=400120), issues = [Not 1 symbol in paddingSymbol]}", null));
        assertEquals(Optional.of(YDBKnownBug.PAD_ERROR_IS_INTERNAL_ON_COLUMN_TABLES), YDBKnownBugs
                .match("Status{code = INTERNAL_ERROR(code=400030), issues = [Not 1 symbol in paddingSymbol]}", null));
        assertEquals(Optional.empty(), YDBKnownBugs.match(null, null));
    }

    @Test
    public void testMatchOptionalTypes() {
        String plain = "Status{code = INTERNAL_ERROR(code=400030), issues = [mkql_builtins.cpp:259: "
                + "Unsupported builtin function: Timestamp64 Max(Timestamp64, Timestamp64) (S_FATAL)]}";
        String optional = "Status{code = INTERNAL_ERROR(code=400030), issues = [mkql_builtins.cpp:259: "
                + "Unsupported builtin function: Interval64? Min(Interval64?, Interval64?) (S_FATAL)]}";
        assertEquals(Optional.of(YDBKnownBug.MIN_MAX_OF_WIDE_DATE_TYPES), YDBKnownBugs.match(plain, null));
        assertEquals(Optional.of(YDBKnownBug.MIN_MAX_OF_WIDE_DATE_TYPES), YDBKnownBugs.match(optional, null));
    }

    @Test
    public void testMatchCtasOnlyWithWarnings() {
        String ctas = "Cannot call 'SCHEME_QUERY >> CREATE TABLE `d/t` (PRIMARY KEY (c1)) WITH (STORE = COLUMN) "
                + "AS SELECT c0, c2, c1 FROM `d/t0` WHERE c2 > \"a\"s' with Status{code = GENERIC_ERROR(code=400080), "
                + "issues = [At function: PersistableRepr (S_WARNING), Deprecated UDF function 'String::ToLower' "
                + "(S_WARNING)]}";
        assertEquals(Optional.of(YDBKnownBug.CTAS_FAILS_WITHOUT_ERROR_ISSUE), YDBKnownBugs.match(ctas, null));
        // the driver puts a line break after the kind of the query
        assertEquals(Optional.of(YDBKnownBug.CTAS_FAILS_WITHOUT_ERROR_ISSUE),
                YDBKnownBugs.match(ctas.replace("SCHEME_QUERY >> ", "SCHEME_QUERY >>\n"), null));
        assertEquals(Optional.empty(),
                YDBKnownBugs.match(ctas.replace("]}", ", Member not found: c (S_ERROR)]}"), null));
        // a SELECT with a missing column has PersistableRepr among its issues too
        assertEquals(Optional.empty(), YDBKnownBugs.match("Cannot execute 'SELECT c FROM `d/t`' with "
                + "Status{code = GENERIC_ERROR(code=400080), issues = [At function: PersistableRepr (S_WARNING), "
                + "Member not found: c (S_ERROR)]}", null));
        assertEquals(Optional.empty(), YDBKnownBugs.match("Cannot execute 'SELECT c FROM `d/t`' with "
                + "Status{code = GENERIC_ERROR(code=400080), issues = [At function: PersistableRepr (S_WARNING)]}",
                null));
    }

    @Test
    public void testMatchStatement() {
        String pad = "Status{code = INTERNAL_ERROR(code=400030), issues = [Not 1 symbol in paddingSymbol (S_ERROR)]}";
        String select = "SELECT String::RightPad(s, 5ul, \"xy\"s) FROM `d/t`";
        assertEquals(Optional.of(YDBKnownBug.PAD_ERROR_IS_INTERNAL_ON_COLUMN_TABLES),
                YDBKnownBugs.matchStatement(pad, select, true));
        // the same failure on a row table is not the bug of column tables
        assertEquals(Optional.empty(), YDBKnownBugs.matchStatement(pad, select, false));
        // a bug of any table matches on a row table
        String rounding = "Status{code = INTERNAL_ERROR(code=400030), issues = [Unsupported types in rounding: "
                + "Decimal(35,10) (S_FATAL)]}";
        assertEquals(Optional.of(YDBKnownBug.DECIMAL_KEY_AGAINST_OTHER_PRECISION),
                YDBKnownBugs.matchStatement(rounding, "SELECT 1", false));
        // CTAS is told by the real statement, not by the status
        String ctas = "Status{code = GENERIC_ERROR(code=400080), issues = [At function: PersistableRepr (S_WARNING)]}";
        assertEquals(Optional.of(YDBKnownBug.CTAS_FAILS_WITHOUT_ERROR_ISSUE), YDBKnownBugs.matchStatement(ctas,
                "CREATE TABLE `d/t` (PRIMARY KEY (c1)) WITH (STORE = COLUMN) AS SELECT c0, c1 FROM `d/t0`", true));
        assertEquals(Optional.empty(), YDBKnownBugs.matchStatement(ctas, "SELECT c FROM `d/t`", true));
        assertEquals(Optional.empty(), YDBKnownBugs.matchStatement(ctas, "", true));
        // a string literal with a CTAS in another statement is not a CTAS
        assertEquals(Optional.empty(),
                YDBKnownBugs.matchStatement(ctas, "SELECT \"CREATE TABLE x AS SELECT 1\" FROM `d/t`", true));
        assertEquals(Optional.empty(), YDBKnownBugs.match(
                "Cannot execute 'STREAM_QUERY >> SELECT \"CREATE TABLE x " + "AS SELECT 1\"' with " + ctas, null));
        assertEquals(Optional.empty(), YDBKnownBugs.matchStatement(ctas.replace("]}", ", x (S_ERROR)]}"),
                "CREATE TABLE `d/t` (PRIMARY KEY (c1)) AS SELECT c0, c1 FROM `d/t0`", true));
        assertEquals(Optional.empty(), YDBKnownBugs.matchStatement(null, select, true));
        assertTrue(YDBKnownBug.CONSTANT_ILIKE_IN_OLAP_FILTER.isColumnTablesOnly());
        assertTrue(!YDBKnownBug.MIN_MAX_OF_WIDE_DATE_TYPES.isColumnTablesOnly());
    }

    @Test
    public void testMatchCrashByVerifyRecord() {
        assertEquals(Optional.of(YDBKnownBug.IN_LIST_WITH_ITS_OWN_COLUMN),
                YDBKnownBugs.match(TRANSPORT, "[ydb|node_1|stderr] started\n" + FILTER_VERIFY));
        assertEquals(Optional.of(YDBKnownBug.COLUMN_COMPRESSION_OR_ENCODING_CHANGE),
                YDBKnownBugs.match(null, ACCESSORS_VERIFY));
        assertEquals(Optional.empty(), YDBKnownBugs.match(TRANSPORT, "[ydb|node_1|stderr] started"));
        // the requirement without its place, or outside a VERIFY record, is not the bug
        assertEquals(Optional.empty(), YDBKnownBugs.match(TRANSPORT, UNKNOWN_VERIFY));
        assertEquals(Optional.empty(),
                YDBKnownBugs.match(TRANSPORT, "fline=collection.h:504 it != Accessors.end();fline=collection.h:504"));
        // an unknown VERIFY is not hidden behind a known one, nor behind an error that is a known bug
        assertEquals(Optional.empty(), YDBKnownBugs.match(TRANSPORT, FILTER_VERIFY + UNKNOWN_VERIFY));
        assertEquals(Optional.empty(), YDBKnownBugs
                .match("Status{code = INTERNAL_ERROR(code=400030), issues = [" + OLAP + "]}", UNKNOWN_VERIFY));
        assertEquals(2, YDBKnownBugs.verifyRecords(FILTER_VERIFY + ACCESSORS_VERIFY).size());
        // an unknown record right before a known one is not told by the lines of the known one
        String unknownFirst = "[ydb|node_1|stderr] VERIFY failed (2026-12-15T17:35:00Z):\n"
                + "[ydb|node_1|stderr]   ydb/core/tx/columnshard/other.cpp:12\n" + FILTER_VERIFY;
        assertEquals(2, YDBKnownBugs.verifyRecords(unknownFirst).size());
        assertTrue(YDBKnownBugs.verifyRecords(unknownFirst).get(0).endsWith("other.cpp:12\n"));
        assertEquals(Optional.empty(), YDBKnownBugs.match(TRANSPORT, unknownFirst));
        assertEquals(2, YDBKnownBugs.verifyRecords("VERIFY failed: a.cpp:1 VERIFY failed: b.cpp:2").size());
    }

    @Test
    public void testVerdicts() {
        YDBKnownBug pad = YDBKnownBug.PAD_ERROR_IS_INTERNAL_ON_COLUMN_TABLES;
        assertEquals(YDBBugVerdict.KNOWN_BUG, verdict(pad, Outcome.triggerFailed(
                "Status{code = INTERNAL_ERROR(code=400030), issues = [Not 1 symbol in paddingSymbol]}")));
        assertEquals(YDBBugVerdict.POSSIBLY_FIXED, verdict(pad, Outcome.triggerFailed(
                "Status{code = PRECONDITION_FAILED(code=400120), issues = [Not 1 symbol in paddingSymbol]}")));
        // the expected status with another reason is not the fix
        assertEquals(YDBBugVerdict.NEW_BUG, verdict(pad,
                Outcome.triggerFailed("Status{code = PRECONDITION_FAILED(code=400120), issues = [other]}")));
        assertEquals(YDBBugVerdict.NEW_BUG, verdict(pad, Outcome.gave("abxyx", 1, null)));
        YDBKnownBug range = YDBKnownBug.DECIMAL_KEY_ON_COLUMN_TABLES;
        assertEquals(YDBBugVerdict.KNOWN_BUG, verdict(range, Outcome.gave("0", 1, null)));
        assertEquals(YDBBugVerdict.POSSIBLY_FIXED, verdict(range, Outcome.gave("1", 1, null)));
        assertEquals(YDBBugVerdict.NEW_BUG, verdict(range, Outcome.gave("3", 1, null)));
        assertEquals(YDBBugVerdict.NEW_BUG, verdict(range, Outcome.gave("1", 2, null)));
        assertEquals(YDBBugVerdict.NEW_BUG, verdict(range, Outcome.gave(null, 0, null)));
        // a failed setup is never a fix
        assertEquals(YDBBugVerdict.NEW_BUG, verdict(range,
                Outcome.setupFailed("Status{code = SCHEME_ERROR(code=400070), issues = [Path does not exist]}")));
        assertEquals(YDBBugVerdict.NEW_BUG,
                YDBKnownBugRunner.classify(range, Outcome.gave("1", 1, null), UNKNOWN_VERIFY).getVerdict());
        YDBKnownBug ctas = YDBKnownBug.CTAS_FAILS_WITHOUT_ERROR_ISSUE;
        assertEquals(YDBBugVerdict.POSSIBLY_FIXED, verdict(ctas, Outcome.gave("0", 1, "0")));
        assertEquals(YDBBugVerdict.NEW_BUG, verdict(ctas, Outcome.gave("1", 1, "0")));
        YDBKnownBugRunner.Result alter = YDBKnownBugRunner.classify(YDBKnownBug.ALTER_COLUMN_OF_COLUMN_TABLES,
                Outcome.gave("5/153/2", 1, null), null);
        assertEquals(YDBBugVerdict.POSSIBLY_FIXED, alter.getVerdict());
        assertTrue(alter.getDetail().contains("candidate"), alter.getDetail());
        assertEquals(YDBBugVerdict.KNOWN_BUG, YDBKnownBugRunner
                .classify(YDBKnownBug.IN_LIST_WITH_ITS_OWN_COLUMN, Outcome.triggerFailed(TRANSPORT), ACCESSORS_VERIFY)
                .getVerdict());
    }

    @Test
    public void testInDirectory() {
        assertEquals("SELECT * FROM `d/x/t0` JOIN `d/x/t`",
                YDBKnownBug.CTAS_FAILS_WITHOUT_ERROR_ISSUE.inDirectory("SELECT * FROM {t0} JOIN {t}", "d/x"));
    }

    private static YDBBugVerdict verdict(YDBKnownBug bug, Outcome outcome) {
        return YDBKnownBugRunner.classify(bug, outcome, null).getVerdict();
    }

}

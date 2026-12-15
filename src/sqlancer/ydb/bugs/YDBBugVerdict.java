package sqlancer.ydb.bugs;

/**
 * What a run says about YDB: for a run of the generator, PASS (nothing found), KNOWN_BUG (the failure is one of
 * {@link YDBKnownBug}) or NEW_BUG; for a reproduction of a known bug, KNOWN_BUG (it still shows), POSSIBLY_FIXED (the
 * reproduction gives the correct answer) or NEW_BUG (it gives something else).
 */
public enum YDBBugVerdict {
    PASS, KNOWN_BUG, NEW_BUG, POSSIBLY_FIXED
}

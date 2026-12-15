package sqlancer.ydb;

/**
 * Bugs of YDB that are not fixed yet (see CONTRIBUTING.md, "Unfixed Bugs"). While a flag is true, the provider does not
 * generate the pattern that triggers the bug. Observed on YDB 26.4.
 */
public final class YDBBugs {

    // MIN_OF, MAX_OF, GREATEST and LEAST over Date32, Datetime64, Timestamp64 or Interval64 fail with INTERNAL_ERROR
    // "Unsupported builtin function: Timestamp64 Max(Timestamp64, Timestamp64)"
    public static boolean minMaxOfWideDateTypes = true;

    // a key column of Date, Datetime or Timestamp compared with a Date32, Datetime64 or Timestamp64 value outside its
    // range
    // drops rows in any direction of the comparison (wrong results of WHERE, BETWEEN and NOT BETWEEN)
    public static boolean narrowDateKeyAgainstWideDate = true;

    // a unary minus over an expression that folds to the minimum of a signed integer type, e.g. -(CASE ... THEN
    // Int8("-128") ... END), fails type annotation with "Bad atom format for type: Int8, value: "128"" instead of being
    // computed; while the flag is set this error is expected
    public static boolean minusOverFoldedSignedMinimum = true;

    // String::LeftPad and RightPad with a bad length or padding symbol: the runtime error comes as INTERNAL_ERROR
    // ("Terminate was called ... Not 1 symbol in paddingSymbol") on a column table; while the flag is set it is
    // expected
    public static boolean padErrorIsInternalOnColumnTables = true;

    // a filter of a column table that compares with a Float or Double infinity or NaN (a literal, Math::Sqrt of a
    // negative number, Math::Exp of a large one) fails with INTERNAL_ERROR "cannot parse float(inf)" or "float(nan)";
    // while the flag is set no infinity literals are generated and this INTERNAL_ERROR is expected
    public static boolean infinityLiteralInColumnTableFilter = true;

    // a key column of Decimal(p,s) compared with a Decimal of another precision or scale fails with INTERNAL_ERROR
    // "Unsupported types in rounding: Decimal(22,9) RoundDown to Decimal(35,10)"; while the flag is set it is expected
    public static boolean decimalKeyAgainstOtherPrecision = true;

    // ranges over a Decimal key of a column table compare the bytes, not the numbers, so they lose and add rows, and IN
    // over such a key fails with BAD_REQUEST; while the flag is set Decimal is not a key type of column tables
    public static boolean decimalKeyOnColumnTables = true;

    // a comparison of a column table column with a String literal that is not UTF-8 fails with INTERNAL_ERROR
    // "json_reader.cpp:427 ... Invalid encoding in string" or "malformed value ... type: Utf8"; while the flag is set
    // these errors are expected
    public static boolean nonUtf8StringOnColumnTables = true;

    // MIN_OF over a condition in AND with a constant LIKE on a column table fails with INTERNAL_ERROR "KqpOlapFilter
    // was
    // not constructed"; while the flag is set this error is expected
    public static boolean olapFilterNotConstructed = true;

    // a constant ILIKE or NOT ILIKE in OR with a column condition on a column table fails with GENERIC_ERROR "Function
    // local_function has no kernel matching input types (scalar[uint8])"; while the flag is set this error is expected
    public static boolean constantIlikeInOlapFilter = true;

    // on a column table, a constant condition in XOR or = with c IN (c, ...) (the list holds the tested column) aborts
    // the node: VERIFY "Filter1.RecordsCount == Filter2.RecordsCount" in arrow/filter/filter.cpp; while the flag is set
    // a column is not generated in its own IN list (a literal takes its place)
    public static boolean inListWithItsOwnColumn = true;

    // ADD COLUMN or DROP COLUMN of a column table followed by writes crashes the node: VERIFY "Schema at index 1 was
    // different" in columnshard/operations/batch_builder/restore.cpp while existing rows are merged
    public static boolean alterColumnOfColumnTables = true;

    // CREATE TABLE ... AS SELECT with some WHERE predicates fails with GENERIC_ERROR whose issues hold only warnings
    // ("At function: PersistableRepr"); while the flag is set this answer is expected
    public static boolean ctasFailsWithoutErrorIssue = true;

    // after ALTER COLUMN SET COMPRESSION or SET ENCODING of a column table, writes and reads of that table crash the
    // node: VERIFY "it != Accessors.end()" in program/collection.h:504; while the flag is set neither is generated
    public static boolean columnCompressionOrEncodingChange = true;

    private YDBBugs() {
    }

}

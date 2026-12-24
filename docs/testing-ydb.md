# Testing YDB

Use a disposable local YDB. Generated queries include cases known to crash a node. Do not point these tests at a shared database. The provider creates and drops tables under the configured path prefix.

On Linux with JDK 11, Maven, Docker, Python 3, Bash and GNU timeout, run the following from the repository root.

```bash
mvn -B package -DskipTests
scripts/ydb/ydb-known-bugs.sh
YDB_AVAILABLE=true YDB_ISOLATED=true mvn -B -Djacoco.skip=true -Dtest=sqlancer.dbms.TestYDBTLP,sqlancer.dbms.TestYDBOracles,sqlancer.dbms.TestYDBDml test
YDB_AVAILABLE=true scripts/ydb/ydb-isolated.sh --log-dir target/ydb-expressions -- timeout 900 mvn -B -Djacoco.skip=true -Dtest=sqlancer.dbms.TestYDBExpressions,sqlancer.ydb.oracle.TestYDBReproducer test
```

The [registry](../src/sqlancer/ydb/bugs/YDBKnownBug.java) gives the ticket, SQL, expected result and failure signature. To replay a single case, pass its enum name to the first script. Each replay and each isolated oracle gets a fresh local-ydb container. To explore other databases, set YDB_SEED on the oracle command. The default is 0. A known crash starts a fresh attempt with the next seed, up to three attempts total. At least one attempt must finish with completed checks.

| Verdict | Meaning |
| --- | --- |
| PASS | A check completed without a finding. |
| KNOWN_BUG | The server status and diagnostic, node failure or incorrect result matched a reviewed case. |
| NEW_BUG | An unexpected failure or result requires investigation. This can also be a provider error. |
| POSSIBLY_FIXED | The regression case returned its expected answer. Confirm on the target version before closing the ticket. |

A timeout, a missing result, a lost connection without a matching crash or an oracle with no completed checks fails CI. A known failure is reported separately from successful checks. See `target/known-bugs/summary.txt` for the replays and `target/ydb-random/<oracle>-<seed>/` for the generated workload and node logs. The CI summary groups repeated events by ticket.

For unordered comparisons, [reviewed signatures](../src/sqlancer/ydb/oracle/YDBKnownMismatch.java) include both queries with the table path normalized, the table schema and the complete row multisets. Changing the generator can change the SQL and produce a NEW_BUG for an existing issue. A change to either result, including a duplicate count, also requires fresh review. Before registering a mismatch, reproduce it independently and run a control with the suspected condition removed. For the Date cases, the same queries agreed with a Date32 key and with Date outside the key. For Decimal, they agreed with Decimal outside the key. Never register a mismatch based only on the types in a query.

## DDL coverage

The schema statements the provider generates are written by hand, while the YQL dialect keeps changing. `scripts/ydb/ddl-coverage.py` (Python 3, standard library only) reads the [YQL grammar](https://github.com/ydb-platform/ydb/blob/main/yql/essentials/sql/v1/SQLv1Antlr4.g.in), lists the statements of `sql_stmt_core` and the constructs inside the schema statements, and joins them with [ddl-coverage.tsv](../scripts/ydb/ddl-coverage.tsv), the hand-maintained list of what the generators emit.

```bash
python3 scripts/ydb/ddl-coverage.py --self-test                       # the parser and the diff on a small grammar
python3 scripts/ydb/ddl-coverage.py --out target/ddl-coverage.md      # the coverage report for the current main
python3 scripts/ydb/ddl-coverage.py --diff                            # has the dialect changed since the snapshot?
python3 scripts/ydb/ddl-coverage.py --repo ../ydb --ref origin/main   # the grammar from a local clone, any git ref
```

Without options the grammar is fetched from the main branch of ydb-platform/ydb on GitHub. `--ref` selects another branch, tag or commit, `--repo PATH` reads the ref from a local clone with `git show`, and `--grammar` takes a file or a URL. To compare two versions of the dialect, write the snapshot of the older one elsewhere: `--ref <old> --update-snapshot --snapshot /tmp/old.txt`, then `--ref <new> --diff --snapshot /tmp/old.txt`.

A construct is named `<grammar rule> :: <part>`: an alternative of the rule, an optional part in brackets, or a branch of a group, for example `alter_table_action :: alter_table_add_index`, `create_table_stmt :: [IF NOT EXISTS]` or `create_table_stmt :: TEMP TABLE`. The names are derived from the grammar. Statements that are not schema statements (queries, DML, transaction control) are marked `out-of-scope` in the mapping; the rules they share with schema statements, such as expressions, are not tracked. A construct under a `covered` or `partial` line needs its own line. Everything under a `not-generated` line is not generated either and needs none.

The [ydb-ddl-coverage workflow](../.github/workflows/ydb-ddl-coverage.yml) runs the self-test and `--diff` against ydb-platform/ydb main every Monday, on demand and on changes to these files, and attaches the report to the run.

`--diff` compares the grammar with [ddl-grammar-snapshot.txt](../scripts/ydb/ddl-grammar-snapshot.txt) and prints the constructs that were added (`+`) or removed (`-`) and the rules whose text changed (`~`). The exit code is 1 if the grammar differs from the snapshot or a construct that needs a line in the mapping has none, and 2 if the grammar could not be read or parsed. When it fails:

1. Read the printed changes. For each `not in the mapping` line, add the construct to `ddl-coverage.tsv`: `not-generated` if no generator emits it, otherwise `covered` or `partial` with the generator and a note on what is left out. Decide whether a generator should learn the new construct.
2. For a changed rule (`~`), check that the generators which emit it still produce valid syntax and that the notes in the mapping are still true.
3. Remove the lines reported as `in the mapping, not in the grammar`.
4. Run `python3 scripts/ydb/ddl-coverage.py --update-snapshot` and commit the snapshot together with the mapping.
5. If the script exits with 2 on a grammar it could read, the grammar uses ANTLR syntax the script does not parse. Extend the parser in the script and its self-test.

The mapping also has to follow the generators: when a generator in `src/sqlancer/ydb/gen` gains or loses a clause, update its lines. The script does not read the Java code, and it does not see the names of settings (`WITH (name = value)`), index kinds or built-in functions, which are plain identifiers in the grammar.

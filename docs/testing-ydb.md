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

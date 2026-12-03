# CCM scenario demos

Run any scenario from any working directory:

```bash
/path/to/dynamitedb/scripts/ccm-demo/scenario-1.sh
/path/to/dynamitedb/scripts/ccm-demo/scenario-2.sh
/path/to/dynamitedb/scripts/ccm-demo/scenario-3.sh
/path/to/dynamitedb/scripts/ccm-demo/scenario-4.sh
```

Prerequisite: Java 21 (Gradle wrapper downloads/uses the configured Gradle version).
These are standalone demonstrations using the real CCM lock manager and protocols with an in-memory mock FRM/WAL; they do not connect to a database or persist data.

1. Reads A and writes B under STRICT_2PL and STRICT_TIMESTAMP, records a concrete before/after change, and checks `BEGIN -> CHANGE -> COMMIT` and `COMMITTED`.
2. Under STRICT_2PL, T2 waits for T1's read lock on A, then obtains the write lock after T1 commits; both commit.
3. Under STRICT_2PL, a two-transaction lock cycle aborts/rolls back youngest T2 and resumes T1.
4. Under STRICT_TIMESTAMP, older T1's read is rejected after newer T2 writes X; T1 aborts, and a fresh T3 can read after T2 commits.

Any failed assertion exits nonzero. Each script runs exactly one scenario.

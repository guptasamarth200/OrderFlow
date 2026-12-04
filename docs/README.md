# OrderFlow study notes

Notes from auditing OrderFlow (original: https://github.com/AdityaGupta2804/OrderFlow, commit `3799ee0`) and preparing for interviews with it. The application code is the original author's; these notes are mine.

Start with [PROJECT_OVERVIEW.md](PROJECT_OVERVIEW.md).

| # | Document | Topic |
|---|---|---|
| 1 | [PROJECT_OVERVIEW.md](PROJECT_OVERVIEW.md) | What it is, features, modules, how to run |
| 2 | [ARCHITECTURE.md](ARCHITECTURE.md) | Layers, DI, SOLID, transactions, concurrency, API, security |
| 3 | [EXECUTION_FLOW.md](EXECUTION_FLOW.md) | Every flow traced, with failure paths |
| 4 | [DATABASE_DESIGN.md](DATABASE_DESIGN.md) | Schema, indexes, locking, 7 failure scenarios, fix designs, SQL practice |
| 5 | [DESIGN_PATTERNS.md](DESIGN_PATTERNS.md) | 13 patterns: used, missing, proposed |
| 6 | [LLD_PREPARATION.md](LLD_PREPARATION.md) | 7 LLD problems; runnable code in [`lld/`](lld/) |
| 7 | [DSA_MAPPING.md](DSA_MAPPING.md) | Real DSA in the code; 23 problems in [`dsa/`](dsa/) |
| 8 | [SYSTEM_DESIGN.md](SYSTEM_DESIGN.md) | Scaling roadmap, Kafka, sharding, observability |
| 9 | [INTERVIEW_QUESTIONS.md](INTERVIEW_QUESTIONS.md) | Pitches, hiring-manager kit, 113 questions |
| 10 | [PROJECT_IMPROVEMENTS.md](PROJECT_IMPROVEMENTS.md) | 16 findings, prioritized fix plan |

Run the practice code (Java 17+):
```
java docs/dsa/DsaPractice.java
java docs/lld/OrderMatchingLld.java      # and the other files in docs/lld/
```

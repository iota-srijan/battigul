# Low-level design

All decisions live in the `core` module: plain Java, no Spring, no database, no `Instant.now()`. Time is always passed in. That is why 38 tests of the core run in about a second, and why a test can say "ten minutes later" without waiting.

## The idea that shapes everything: decide first, act later

`OutagePlanner.plan(...)` does not open or close anything. It **returns a list of decisions**:

```java
List<Decision> decisions = planner.plan(substation, verdicts, openOutages, recentlyRestored, now);
// [Open(S1-F2), Merge(S1-F2-T1 into S1-F2), Merge(S1-F2-T3 into S1-F2)]
```

`OutageService` then carries them out inside one transaction. The hard logic stays a pure function that is easy to test, and the risky part stays short.

## From signals to outages

```
Signal ──► FeederState ──► Evidence ──► DetectionRule ──► Verdict ──► OutagePlanner ──► Decision ──► Outage
           what every      counts per   meters? people?   DARK,        compare with      Open,        changes
           home last said  transformer  both?             SUSPECT...   open outages      Merge...     its state
```

`FeederState.apply` handles messy signals with one rule: **per home, only the signal with the newest event time counts.** Late, repeated and reordered signals all end in the same state, so none of them needs special code.

## Patterns, and the problem each one solved

| Pattern | Where | Without it |
|---|---|---|
| **Composite** | `GridNode`: a substation contains feeders, which contain transformers | Every question ("which homes are under X?") would need three versions |
| **State** | `OutageStatus`: each state knows which states may follow | `if` chains in every method, and one day a closed outage gets a crew |
| **Strategy** | `DetectionRule` (meters, people), `CrewSelector` (nearest, least busy) | Adding a rule would mean editing the detector |
| **Composite of strategies** | `CombinedRule`: asks several rules and merges their verdicts | The detector would have to know how many rules exist |
| **Chain of Responsibility** | `ReportChain`: rate limit → known home → connected → planned work → duplicate | One long method, where the order is an accident. Here cheap checks come first, and the duplicate check is last because it leaves a mark |
| **Builder** | `Grid.Builder` | A half-built grid could be used. `build()` checks everything once, and then the grid never changes |
| **Observer** | `LiveHub` for browsers; Kafka consumers for services | The detector would have to know about pages, messages and caches |
| **Ports** (dependency inversion) | `Checks.RateLimiter`, `Checks.FirstTime`, `CrewFinder` | The core would depend on Redis |
| **Template** | `ConsumerLoop` owns poll, retry and commit; `RecordHandler` owns the work | Three copies of the most error-prone code in the project |

A pattern is worth it only when it removes a real problem. There is no factory and no event bus here, because nothing needed them.

## The life of an outage

```
SUSPECTED ──► CONFIRMED ──► CREW_ASSIGNED ──► RESTORED ──► CLOSED
    │             │               │
    │             └───────────────┴──► MERGED  (part of a bigger outage; also possible from SUSPECTED)
    └──► FALSE_ALARM
```

Every change goes through the `Outage` object. It checks the step, changes itself and records an `OutageEvent`. Nobody can change the status and forget the history. The exact allowed steps are in `OutageStatus`.

## Thread safety, by three different means

| Where | Means | Why this one |
|---|---|---|
| `Grid` | Never changes after `build()` | Safe for any number of threads, with no locks |
| `FeederState` | Used by one thread only | Kafka gives a partition to one thread, so locks would be wasted |
| `AreaStatusCache`, `LiveHub` | `ConcurrentHashMap`, `CompletableFuture` | Really shared. `putIfAbsent` picks one loader, and the others wait for its result |

The cheapest lock is the one you do not need.

## A bug worth studying

`AreaStatusLoader` first ran one query *inside the row mapper of another*. Each request then held one database connection while waiting for a second. With 30 connections and 30 simultaneous requests, everyone held one and nobody could get the next: a **deadlock without a single `synchronized`**.

It is the same shape as two threads taking two locks, or `join()` while holding the lock the other thread needs. All functional tests passed. Only the load test exposed it. See `manyVisitorsDoNotLockUpTheConnectionPool` in `ConcurrencyTest`, and the story in [RESULTS.md](RESULTS.md).

# The book, chapter by chapter, in this code

*Designing Data-Intensive Applications*, first edition chapter numbers. The way to use this page:

1. Read the chapter.
2. Read the question here and **answer it yourself before opening the file**.
3. Open the file, and then the test.
4. Break the code in the way described and watch the test fail. That is when it sticks.

| Ch. | Idea | The question in BattiGul | Open this | Break it |
|---|---|---|---|---|
| 1 | Describing load, percentiles | Why does the page say "usually 72 minutes, nearly always 162" and not an average? | `AreaStatusLoader.usualDuration`, [RESULTS.md](RESULTS.md) | Use `avg` and add one outage of two days |
| 2 | Data models | The grid is a tree. Why store it in tables anyway, and why load it into memory? | `V1__schema.sql`, `GridStore`, `GridNode` | Answer "all homes under S1" with SQL only |
| 3 | Log or index | Why do signals go to a log and outages to indexed tables? Why is the index for open outages *partial*? | `V1__schema.sql`, `one_open_outage_per_node` | Drop the `WHERE` from the index and open a second outage on the same node |
| 4 | Encoding and evolution | A new meter sends a field that old servers do not know. What happens? | `SignalCodec`, `SignalCodecTest` | Throw on unknown tags instead of skipping them |
| 5 | Replication lag, read-your-own-writes | You reported a cut. The cached answer is 4 seconds old. How do you still see your own report? | `StatusService`, `ReportMemory.ownReport` | Take `yourReportAt` from the cached part |
| 6 | Partitioning | Why is the key the feeder and not the home? What does that cost? | `Topics.partitionOf` | Partition by home and run the first end-to-end test |
| 7 | Transactions, write skew | Two crews go off duty at the same moment, and each sees the other still working. Who stops them? | `CrewService.goOffDuty`, `ConcurrencyTest` | Change SERIALIZABLE to REPEATABLE READ |
| 7 | Phantoms | Why is a row lock not enough to prevent two outages on one node? | `OutageRepository.lockSubstation` | Remove the lock. The unique index catches you, with an ugly error |
| 8 | Unreliable networks | A meter is silent. Is the power out, or is its network down? | `MeterRule` | Count silent meters as dark |
| 8 | Unreliable clocks | A meter's clock is an hour ahead. Why would its message win against every later one? | `Signal.effectiveTime` | Return the meter's own time |
| 8 | Process pauses | A server freezes for 10 seconds and wakes up. How does it find out it lost its job? | `Leadership`, `FenceService` | Remove `fence.check` from `assignCrew` |
| 9 | Consensus, ordering | Why does the token come from PostgreSQL and not from Redis? | `FenceService.take` | Think: what does Redis answer after it loses its memory? |
| 10 | Batch processing | Last month's report had a bug. How do you fix it safely? | `ReliabilityService.build` | Remove the `DELETE` and run it twice |
| 11 | Event time | "Power lost" arrives after "power restored". Which one counts? | `FeederState.apply` | Use the arrival time |
| 11 | Exactly-once *effect* | Kafka delivers an event twice. Why does a home get one message? | `Notifier`, primary key of `notification` | Drop the key |
| 11 | Checkpoints | Why are the state and the log position saved in the same transaction? | `CheckpointStore.save` | Save the position first and kill the server in between |
| 11 | Dual writes | Why not simply call Kafka after the commit? | `Outbox` | Send directly and throw right after |
| 12 | Derived data | Which tables and keys could you delete and rebuild? | `theWholeDetectorStateCanBeRebuiltFromTheLog` | Delete them, as the test does |

Chapter 5 is only partly covered. The cache plays the role of the slow replica here; no real read replica was run.

## Redis, use by use

| Use | Commands | Open this | Without Redis |
|---|---|---|---|
| Area status | `GET`, `SET` with expiry | `AreaStatusCache` | Ask PostgreSQL |
| Duplicate reports | `SET key value NX EX 600` | `ReportMemory.isFirst` | PostgreSQL checks again in any case |
| Rate limit | `INCR` and `PEXPIRE` in one Lua script | `ReportMemory.allow` | No limit |
| Neighbours who reported | Sorted set with the time as score: `ZADD`, `ZCOUNT` | `ReportMemory.neighboursDark` | Count in PostgreSQL |
| Nearest crew | `GEOADD`, `GEOSEARCH` | `CrewLocator` | Work out distances in Java |
| Live updates | `PUBLISH`, `SUBSCRIBE` | `LiveChannel` | Only browsers on the same server |
| One dispatcher | `SET NX PX` and Lua to extend and release | `Leadership` | Everyone tries; tokens and constraints keep it correct |

Three questions interviewers like, all answered in this code:

- **Why a Lua script for the rate limit?** If the server dies between `INCR` and `EXPIRE`, the counter never expires and that person is locked out for ever.
- **Why check the owner before deleting a lock?** Yours may have expired, and you would delete somebody else's.
- **What is a cache stampede?** The entry expires, a thousand requests miss at the same moment, and all thousand ask the database. See the three modes in `AreaStatusCache`.

## An order that works

1. `core`, in the order of the arrows in [LLD.md](LLD.md). No frameworks, and the tests explain the rules.
2. Run the demo and watch the map.
3. `ReportService` and `OutageService`: PostgreSQL, transactions, outbox (chapters 3 and 7).
4. The seven Redis uses, one at a time. Kill Redis after each one and see what changes.
5. `ConsumerLoop`, then `SignalDetector`. This is the hardest file. Read chapters 8 and 11 first.
6. `ConcurrencyTest` from top to bottom. Each test is a possible interview question.

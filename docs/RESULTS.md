# Measurements

Measured on 2026-12-19. **One laptop** ran everything: servers, PostgreSQL, Kafka, Redis and the load generator
(Ryzen 7 7840HS, 8 cores, 15 GB RAM available, Windows 11, Redis inside WSL). So:

- Compare the rows with each other. Do not read them as what a real data centre would do.
- There is no real network in these times.

City for all tests: 10 substations, 200 feeders, 2,000 transformers, 100,000 homes, 80,000 of them with a meter.

## 1. Everyone opens the status page at once

1,000 visitors from one dark feeder refresh about every 100 ms for 20 seconds. 5,000 finished outages are in the history. Three runs each.

| Cache mode | Requests per second | Median | Slowest 1% (p99) | Status worked out in PostgreSQL |
|---|---|---|---|---|
| OFF | 7,900 to 8,000 | 10 to 12 ms | 210 to 222 ms | 159,000 to 161,000 times |
| NAIVE | 8,400 to 8,600 | 9 ms | 40 to 63 ms | 303 to 474 times |
| PROTECTED | 8,200 to 8,600 | 7 to 8 ms | 36 to 163 ms | **40 times** |

What this shows, and what it does not:

- **The cache did not make this system "20 times faster".** The median barely moved, and PostgreSQL alone served everything without an error. The cache took away about 99.9% of PostgreSQL's status work and made the slowest requests faster.
- **40 is the smallest possible number**: 10 transformers, refreshed every 5 seconds, for 20 seconds.
- **NAIVE and PROTECTED felt the same to visitors here**, because one lookup takes only about a millisecond. The difference is 8 to 12 times as many lookups. It becomes dangerous when a lookup is slow: in `CacheStampedeTest` one takes 50 ms, and 200 simultaneous visitors cause 1 load in PROTECTED mode and more than 50 in NAIVE mode.

### The first measurement was wrong

The first run looked wonderful for Redis:

| Cache mode | Requests per second | Failed |
|---|---|---|
| OFF | 156 to 173 | 86 to 96% |
| NAIVE | 3,004 to 3,904 | 2 to 3% |
| PROTECTED | 8,400 | none |

"Redis makes it 50 times faster" would have been an easy headline. But eight successful lookups per second is absurd for small queries with indexes. The failures also took almost exactly 5 seconds, which is the timeout for getting a database connection.

The cause was a bug: a query inside the row mapper of another query, so each request needed two connections at once. With 30 in the pool, 30 requests could each hold one and wait for the other. **The cache was hiding a deadlock.** The bug now has a test that failed before the fix and passes after it, and the first table comes from the fixed code.

The lesson: when a result looks too good, explain it before you use it.

## 2. A storm

60 feeders fail at the same instant. All 24,000 meters send their last message as fast as possible. Three runs each.

| Servers | Signals accepted per second | Failed feeders found | Time until confirmed, median | Time until the last one |
|---|---|---|---|---|
| 1 | 186,000 to 281,000 | 60 of 60 | 0.25 to 0.48 s | 0.32 to 0.60 s |
| 2 | 174,000 to 313,000 | 60 of 60 | 0.16 to 0.37 s | 0.23 to 0.43 s |

- The estimate for a city of a million meters was 6,700 signals per second. One server on this laptop accepts far more than that.
- The bursts last only about a tenth of a second, so the rates are rough. They are not a rate that was held for minutes.
- This is **processing time only**. Real signals trickle in over many seconds, and a real detection takes as long as the signals need to arrive.
- After all runs there were 360,278 notification rows and no duplicate.

## 3. Repeat it

Start the load-test databases on their own ports (add 100 to each), so your demo data stays clean. Arguments are the data folder and the port offset:

```
.\mvnw.cmd -q -pl devinfra exec:java "-Dexec.args=C:/Users/you/.battigul/data-load 100"
```

Start the app with `DB_URL=jdbc:postgresql://localhost:54440/battigul`, `KAFKA_BOOTSTRAP=localhost:19192` and `REDIS_PORT=16479`, and with
`--battigul.city.substations=10 --battigul.city.feeders=20 --battigul.city.transformers=10 --battigul.detector.silent-after=2h --battigul.cache.mode=OFF`.
Run `docs/loadtest-history.sql` once, cut one feeder, and then:

```
scripts\simulator.cmd stampede "--city=10x20x10x50x80" "--visitors=1000" "--seconds=20" "--think=100"
scripts\simulator.cmd storm "--city=10x20x10x50x80" "--feeders=60"
```

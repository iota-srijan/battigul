# High-level design

Read [REQUIREMENTS.md](REQUIREMENTS.md) first. The design follows from three facts found there:

1. Signals are **many, simple and messy**. → an append-only log
2. Outages are **few, but must be exactly right**. → a relational database with transactions
3. Reads are **many and nearly identical**. → a cache

So there are three stores, and one rule that keeps them apart:

> **PostgreSQL holds the truth about outages. Kafka holds the truth about signals. Redis holds only fast copies and short-lived data.**

If Redis is wiped, nothing is lost. That is tested.

## The path of one power cut

1. Feeder F2 fails. 200 meters send "power lost" with their last bit of energy. About 15% never arrive, some arrive twice, some late.
2. `POST /api/meters/signals` writes them to the Kafka topic `grid-signals` and answers 202: *stored, not yet judged*.
3. The topic has 12 partitions, and **the feeder decides the partition**. All signals about F2 are therefore in one partition, read by one thread on one server.
4. That thread keeps the state of every home under F2 in memory. It judges each transformer, then the feeder.
5. First T1 looks dark, then T3, and transformer outages open. Then three of five are dark, so the feeder must have failed. The small outages are merged into one.
6. In **one PostgreSQL transaction** it saves the outage, its history and the outgoing message (the outbox).
7. The outbox relay sends the message to the Kafka topic `outage-events`.
8. Two independent consumers read it. One updates the cache and the live pages. The other tells the homes.
9. The dispatcher waits a little, because small outages often turn out to be a bigger one, and then sends the nearest free crew.

## Decisions

Each one lists what it costs, because every design choice has a price.

### Kafka between the meters and the detector
A storm brings several times the normal load within seconds. The log absorbs it, and the detector catches up. It also lets us **replay**: delete all detector state and it can be rebuilt.
*Price:* an answer is not immediate. 202 means "stored", not "judged".

### Partition by feeder
Deciding "has F2 failed?" needs all signals of F2 in one place. Partitioning by home would spread the load better, but then no single reader could answer the question.
*Price:* a hot feeder cannot be split over servers. One feeder has only a few hundred homes, so this is acceptable here.

### One transaction per substation at a time
Merging touches a whole subtree: close five outages, open one. Row locks protect rows that exist, but they cannot stop a *new* row from appearing. So each change first takes a PostgreSQL advisory lock on the substation.
*Price:* two feeders of one substation wait for each other. These transactions are rare and short.

### The outbox
Saving to PostgreSQL and then sending to Kafka are two steps, and a crash between them loses the message. Sending first can announce something that was then rolled back. So the message is saved **in the same transaction**, and a relay sends it afterwards until Kafka confirms.
*Price:* a message can be sent twice, so every consumer must tolerate repeats. Notifications do it with a primary key on (outage, home, kind).

### Leases and fencing tokens
Only one server should dispatch crews. A Redis lock with an expiry picks it. But think about this:

```
server 1 gets the lock ── freezes for 10 s ─────────────── wakes up, still thinks it is in charge ── writes!
                             lock expires ── server 2 gets the lock ── writes
```

No lock service can prevent this, because server 1 does not know that it was frozen. So each new owner takes a **number that only goes up**, and every write checks, in the same transaction, that its number is still the newest. Server 1 comes back with an old number and is refused.

The lock saves work. The number protects the data. The same numbers protect detector partitions, where Kafka picks the owner instead of Redis.

> The first plan was a Redis lock for every feeder too. Kafka's consumer group already assigns each partition to one reader, so a second mechanism would only have added ways to disagree. Redis locks are used for the dispatcher and for cache refreshes.

### Cache per transformer, not per home
Everybody on transformer T7 gets the same answer, so one entry serves 50 homes. What is personal ("you reported this at 8:14") is looked up separately.

### Detector state in memory with checkpoints
Writing every signal to PostgreSQL would be thousands of rows per second that nobody reads. Instead, changed feeders are saved every few seconds **together with the log position**. After a crash, the next owner loads both and replays the rest.

## What happens when something dies

| What dies | What users notice | Why nothing is lost | Tested |
|---|---|---|---|
| One server | Detection for its feeders pauses for the session timeout (6 s in demo mode, 10 s normally) | Signals are in Kafka; the next owner loads the checkpoint and replays | Yes, real process kill |
| Redis | Status pages are slower, no rate limit, live pages may update only by their 15-second refresh | Every use has a fallback in `RedisSafely` | Yes |
| Detector state | Nothing, after a longer replay | Rebuilt from the log | Yes |
| A frozen server that wakes up | Nothing | Fencing token | Yes |
| Kafka | Meters get an error and must send again; reports from people are still accepted and wait in the outbox | Outbox, retries | No |
| PostgreSQL | Detection pauses; signals keep collecting in Kafka | The batch is repeated until it works | No |
| The disk under Kafka or PostgreSQL | **Data loss** | Real use needs 3 Kafka brokers and a PostgreSQL standby | No |

## If it had to be ten times bigger

In the order in which things would break:

1. **Status reads.** Add servers; they share Redis. Then Redis replicas.
2. **Detector.** Add servers, up to 12, one per partition. More partitions would move feeders to other partitions, so choose that number generously on day one.
3. **PostgreSQL.** Read replicas for history and reports. Beware: someone who just reported must not read from a replica that is behind. Next, split by substation: no transaction ever touches two of them.
4. **Notifications.** A city-wide cut means a million messages. Split them by home and send them through a queue with a speed limit.

## API

| Request | Purpose |
|---|---|
| `POST /api/meters/signals` | Meters, in batches of up to 5,000 |
| `POST /api/reports` | A person says "no power" or "power is back" |
| `GET /api/homes/{id}/status` | Is it only my house? |
| `GET /api/homes/{id}/notifications` | Messages sent to a home |
| `GET /api/homes/{id}/live`, `GET /api/live` | Live events (server-sent events) |
| `GET /api/grid`, `GET /api/outages/open` | The map |
| `GET /api/outages?before={id}` | History, with cursor paging |
| `GET /api/outages/{id}/events` | What happened during one outage |
| `GET /api/crews`, `POST /api/crews/{id}/complete`, `/off-duty`, `/on-duty` | Crews |
| `POST /api/planned-work` | Announce maintenance |
| `GET` and `POST /api/reliability/{yyyy-MM}` | Read or rebuild the monthly report |

# Requirements and estimates

Written before the code. The numbers here decide the design.

## The problem

The power goes out at home. Two questions come up at once: *is it only my house?* and *when will it be back?*
The electricity company has a related problem: thousands of scattered signals arrive, and it has to work out which
single piece of equipment failed and send one crew there.

## What the system must do

| # | Requirement |
|---|---|
| F1 | Accept meter signals: "power lost" (a last message before the meter dies), "power restored", and a regular heartbeat |
| F2 | Accept reports from people, including homes without a smart meter |
| F3 | Work out the failed node: one transformer, a whole feeder, or a substation |
| F4 | Merge small outages into one when a bigger cause is found, and split out homes that stay dark after a repair |
| F5 | Send the right free crew. Never send two crews to one outage, or one crew to two outages |
| F6 | Tell each affected home once |
| F7 | Answer "is it only my house?" for any home, with live updates |
| F8 | Never leave a zone with no crew on duty |
| F9 | Produce a monthly reliability report per feeder |

Left out on purpose: login and roles, real SMS, billing, AI features, containers and deployment.

## What the system must be

| Quality | Target | What it forces |
|---|---|---|
| Detect quickly | An outage is confirmed within 10 s of the signals arriving | Stream processing, not a nightly job |
| Correct after a crash | Killing any one server loses no accepted signal | Durable log, checkpoints, replay |
| Right when messages are bad | Late, duplicate, lost and wrongly timed signals are normal | Event time, idempotent updates, thresholds below 100% |
| Readable under a rush | Everyone in a dark area opens the app together | Cache with stampede protection |
| Degrades gently | Losing Redis may slow the app down but loses nothing | PostgreSQL and Kafka hold the truth |

## Back-of-the-envelope numbers

Assume one large city with 10 lakh (1,000,000) meters.

| Quantity | Working | Result |
|---|---|---|
| Normal signal rate | 1,000,000 heartbeats / 900 s | about 1,100 per second |
| Storm burst | 20% of homes go dark, all inside 30 s: 200,000 / 30 | about 6,700 per second |
| Size of one signal | id, type, home, two times | about 60 bytes in binary, about 170 as JSON |
| Log growth | 1,100 x 60 B x 86,400 s | about 5.7 GB per day before replication |
| Status reads in a storm | 200,000 homes, each refreshing every 10 s | 20,000 per second |
| Outages open at once | a bad storm | hundreds, not millions |

What this tells us:

- **Writes are many and simple**, so they go to an append-only log (Kafka), not to one PostgreSQL row each.
- **Outages are few but must be exact**, so they live in PostgreSQL with transactions and constraints.
- **Reads are 3 times the writes and nearly identical** (everyone under T7 wants the same answer), so they are cached per transformer.

# BattiGul

*"Batti gul" is what people say when the power goes out.*

BattiGul collects thousands of scattered signals from smart meters and people, works out **which single piece of
equipment failed**, sends **one** crew there, tells each home **once**, and answers the question everybody asks:
*is it only my house?*

It is a study project for low-level design (LLD) and high-level design (HLD). Java 21, Spring Boot, PostgreSQL, Redis, Kafka.
There is no AI, no Docker and no login in it, on purpose.

```
           meters ─┐                       ┌─► detector ──► PostgreSQL ──► outbox ─┐
                   ├─► Spring Boot ─► Kafka┘   (one owner    (the truth)           │
           people ─┘        │      grid-signals per feeder)        ▲               ▼
                            │                                      │         Kafka outage-events
                         Redis ◄── fast copies, limits,        dispatcher       │          │
                            ▲      locks, live channel         sends crews   live page  messages
                            └──────────────────────────────────────────────────┘
```

## Run it

You need Windows, Java 21 with `JAVA_HOME` pointing at it, and WSL with Ubuntu for Redis. The first command downloads PostgreSQL and Kafka as ordinary Java
libraries, so there is nothing else to install. Run these from this folder.

| Step | Command | What it does |
|---|---|---|
| Once | `wsl bash scripts/redis-setup.sh` | Puts Redis in your WSL home folder. No root needed |
| Once | `scripts\build.cmd` | Compiles everything |
| Window 1 | `scripts\infra.cmd` | PostgreSQL, Kafka and Redis. Wait for "Ready" |
| Window 2 | `scripts\app.cmd` | Server 1 |
| Window 3 | `scripts\simulator.cmd` | The city: meters, people and crews |
| Browser | http://localhost:8080 | The live map. Click a feeder to break it |

A second server: `scripts\app.cmd 8081 app-2`. All tests: `scripts\build.cmd test` (about 3 minutes; stop the app first,
because Windows locks a jar that is running).

## Try these five things

1. **Click transformer S1-F4-T5, then at once feeder S1-F4.** One outage appears, not six. After about 30 seconds the crew
   repairs the feeder, T5 stays dark, and T5 gets an outage of its own.
2. **Start two servers and close the window of one in the middle of a cut.** The other takes over within about 6 seconds and carries on.
3. **Kill Redis** with `wsl pkill redis-server` while a feeder is dark. Everything keeps working, only slower.
4. **Press "My power is out" twice.** The second one is recognised as a duplicate, even with Redis gone.
5. **Call `POST /api/crews/S1-C1/off-duty`, then the same for `S1-C2`.** The second is refused: a zone never has zero crews.

## What to read

| File | For |
|---|---|
| [docs/REQUIREMENTS.md](docs/REQUIREMENTS.md) | The problem, the targets and the numbers behind the design |
| [docs/DESIGN.md](docs/DESIGN.md) | HLD: the parts, why each exists, what happens when each one dies |
| [docs/LLD.md](docs/LLD.md) | LLD: the classes, the patterns and why they were needed |
| [docs/DDIA-MAP.md](docs/DDIA-MAP.md) | *Designing Data-Intensive Applications*, chapter by chapter, with the file to open. **Start here to study** |
| [docs/RESULTS.md](docs/RESULTS.md) | Measurements, including one that was wrong at first and why |

## Modules

| Module | Contains |
|---|---|
| `core` | All the thinking. Plain Java, no Spring, no database, no clock of its own |
| `app` | Spring Boot: the edges around the core |
| `simulator` | The fake city and the load tests |
| `devinfra` | Starts real PostgreSQL, Kafka and Redis on your machine |

## What was checked, and what was not

**Checked by tests or by running it on one Windows laptop:** 61 tests; two real server processes, one of them killed in the middle of an outage;
Redis crashed and restarted; all detector state deleted and rebuilt from Kafka; the live page in a browser, also at phone width;
the same live events arriving on both servers.

**Not checked, or not there:**

- **One Kafka broker and one PostgreSQL.** The design says what replicas would add, but none were run, so there is no proof about losing either machine.
- **No real network.** Everything runs on one laptop, so the measured times contain no network delay.
- **No real meters and no real SMS.** A message to a home is a row in the `notification` table.
- **No login.** Anyone who can reach a server can send crews home. The rate limit trusts the `X-Client-Id` header, which a real attacker would simply change.
- **The thresholds** (60% dark means failed, and so on) are sensible guesses. They were not tuned on real outage data.

## License

[MIT](LICENSE)

# nqPulse — Idea Doc (the raw doc)

This is the source-of-truth idea document for building nqPulse (working name; may change later). It is intentionally
thin. It describes **what** the system is and the **rules** for building it. It does
**not** prescribe package layouts, class hierarchies, or optimizations. Those emerge
slice by slice, written only when needed.

---

> **New agent?** Read `CLAUDE.md` alongside this doc. This doc is the **rules + per-slice history**;
> `CLAUDE.md` is the **current code state, build/run instructions, full codebase map, and next steps.**

## 0. INSTRUCTIONS TO THE AI AGENT — READ FIRST, EVERY SESSION

This system is built **piece by piece. Never in one go.** This is not a preference,
it is the hard requirement. Violating it is the main failure mode we are designing
against.

Rules you must follow:

1. **Build exactly one slice at a time.** A slice is the smallest useful increment.
   Do not build ahead. Do not add the interface, the persistence layer, the second
   strategy, or any abstraction for a future slice. If it is not in the current slice,
   it does not get written.
2. **Stop and wait after each slice.** When a slice is done, stop. The owner (Vinoth)
   reviews it, runs it, and must be satisfied before the next slice begins. You do not
   proceed to the next slice on your own.
3. **Comprehension is the acceptance test.** Every piece you write must be explainable.
   As you write, explain what each part does and what would break if it were removed.
   If the owner cannot explain a piece back in their own words, it is not done —
   simplify until they can.
4. **Keep it boring and concrete.** Plain Java. Prefer simple loops and a logger over
   frameworks and cleverness. **Spring Boot orchestrates the app lifecycle** — it boots,
   binds typed config, and runs startup `ApplicationRunner`s — but the strategy/provider
   logic stays plain Java that Spring merely constructs and launches. No performance
   optimization until something is *measured* to be too slow.
5. **Only two interfaces exist** (Section 5). Everything else is concrete classes.
   Do not introduce new interfaces, abstractions, or "seams" unless there are two real
   implementations that need them right now.
6. **Anchor to reality, not to imagination.** At the start of each session you will be
   given this doc plus the Build Log (Section 8) of what already exists and is
   understood. Build the new slice so it attaches to what is really there.
7. **Stay on the agreed stack** (Section 4). Do not change Java/Spring/Maven/UI
   versions or introduce new heavy dependencies without the owner deciding it.

If a request would have you build more than one slice, or build something not yet
needed, push back and propose the single next slice instead.

---

## 1. What this is (one paragraph)

nqPulse is a tick-level backtesting and live-trading system for NIFTY index
strategies, replacing AmiBroker. A strategy runs its formula over a stream of ticks,
finds entries and exits, and emits signals. The **same strategy code** runs in two
modes: in **backtest** the ticks come from a database and signals go to a results
printer; in **live** the ticks come from a market feed (Accelpix/TrueData) and signals
go to a live execution API. A UI shows the strategy moving in both modes, with a speed
control in backtest.

> **Origin / extraction source.** nqPulse is a clean, slice-by-slice rebuild of an
> existing working-but-unmaintainable app, **afl-bridge** (`C:\Users\Vinoth M\Documents\afl-bridge`).
> afl-bridge replicates an AmiBroker AFL strategy ("Swing Master") to field-by-field
> parity over ~1.27M 1-min NIFTY bars. We extract its crucial logic and data shapes
> piece by piece; afl-bridge is the reference, nqPulse is built fresh under these rules.

## 2. Why we are building it

AmiBroker is fine for backtesting but outdated for live, and it is Windows-only, which
forces expensive Windows cloud hosting. nqPulse runs on plain Linux (GCP), uses one
codebase for backtest and live, and is small enough for one person to fully understand
and operate — including debugging it during a live session.

## 3. Principles (the constitution — check every slice against these)

1. **Backtest and live run the same strategy code.** The only things that change
   between modes are where ticks come in and where signals go out.
2. **Data flows by pull.** The consumer (strategy) asks for the next tick; the provider
   hands one over. The provider never decides speed.
3. **I merge nothing I cannot explain.** Comprehension is the gate, not "it works."
4. **Optimize only when measured.** No flyweights, no zero-allocation rules, no
   special binary formats, no queues until a real, measured wall demands them.
5. **Build only what the current slice needs.** No building ahead.

If a proposed piece contradicts any of these, stop and reconcile before continuing.
These principles change rarely and deliberately. Editing a principle to justify
something you just built is a red flag, not a routine update.

## 3.5 Coding ground rules (apply to every slice, like the principles)

Non-negotiable style rules for all code in this repo. Check each slice against them.

1. **Comments live above the method, never inside it.** A method body contains no inline
   `//` comments. If a line needs explaining, the explanation goes in the Javadoc/block
   comment directly above the method (or field, or class) — or the method is split until the
   body reads for itself. Rationale: comprehension (Principle 3) is read at the declaration
   boundary, and an inline comment is usually a sign the method is doing too much.
2. **No `System.out` / `System.err` — ever.** All output goes through an SLF4J logger
   (`private static final Logger log = LoggerFactory.getLogger(Xxx.class);`) at an appropriate
   level. There are no plain-main demos; the app logs through Spring's Logback.
3. **Every piece ships with a proper test.** A slice is not done until its test is green — the
   test is part of the acceptance gate, alongside comprehension.

### Test style

- **Framework:** JUnit 5 (Jupiter), bundled with `spring-boot-starter-test` (test scope).
  Assertions use JUnit's `Assertions` (`assertEquals`, `assertNull`, …); AssertJ is also on the
  classpath if a check reads more clearly with it.
- **Default to plain unit tests — no Spring context.** Construct the class under test directly
  (`new DbTickProvider(...)`) and assert on its behavior. Fast and boring. Use `@SpringBootTest`
  only when the Spring wiring itself is the thing under test.
- **DB-touching pieces seed a throwaway SQLite file** via JUnit's `@TempDir` and plain JDBC, then
  point the class at it. **Never touch the real `nifty.db`** in a test.
- **One test class per piece:** `<Piece>Test`, same package, under `src/test/java`.
- **Test method names describe the behavior**, not the mechanics — e.g.
  `pullsMatchingBarsInTimeOrderThenReturnsNull`, `filtersOutOtherSymbols`. Ground rule 1 applies
  to tests too: no inline comments inside test methods.
- **Runnable with `./mvnw test`**, and green before the build-log note is written.

## 4. Tech stack (chosen for GCP; verified June 2026)

The system will run on Google Cloud Platform. The whole point of leaving AmiBroker is
to run on plain Linux instead of Windows, so every choice below is a standard
JVM/Linux choice that runs on GCP with no friction. The owner may tweak any of these
later; until then, the agent stays on them.

| Concern | Choice | Why (GCP-oriented) |
|---|---|---|
| Language / runtime | **Java 25 (LTS)** | Current LTS (released Sep 2025), free updates to ~Sep 2028. GCP's own guidance is to pick the latest GA LTS for new projects, and it lists Java 25 as the best choice. Java 21's free updates end ~Sep 2026, so it is the wrong starting point now. Use an OpenJDK build (e.g. Eclipse Temurin) — installs cleanly on Ubuntu. |
| Framework | **Spring Boot 4.0.x** (on Spring Framework 7) | GA since Nov 2025; first-class Java 25 support. **Spring Boot owns the app lifecycle**: it boots, binds typed config (`@ConfigurationProperties`), and runs startup `ApplicationRunner`s (e.g. the backtest run). The strategy and providers themselves are plain Java — Spring just constructs and launches them. The whole app ships as one fat jar run with a bare `java -jar nqpulse.jar` (no args, no JVM flags; native access for the SQLite driver is enabled via the `Enable-Native-Access` jar-manifest attribute). |
| Build tool | **Maven 3.9.16** + **Maven Wrapper (`mvnw`)** | Current recommended stable release. Maven 4 is still a release candidate — avoid for now. The wrapper pins the exact Maven version per-project so it builds identically on the dev machine and on the GCP VM. |
| Database (backtest source) | **SQLite** (`org.xerial:sqlite-jdbc`) via **plain JDBC** | The backtest reads 1-min OHLC bars from the same SQLite DB afl-bridge uses (Section 9). Plain `java.sql` — no JPA/Hibernate (keep it boring). |
| UI language | **TypeScript**, compiled to static JS | Chosen for **type-safety and maintainability, not speed.** TypeScript compiles away to plain JavaScript before it runs — zero runtime cost. Its value: it catches data-shape bugs (e.g. paise vs rupees, a mistyped `bar.open`) at compile time, and the types mirroring the server's API act as documentation that can't drift. Runs in the browser; the Spring app serves the built static files plus a JSON/WebSocket API. |
| UI rendering (this is what makes candles fast) | **Canvas-based time-series chart library** — TradingView **Lightweight Charts** | Rendering speed comes from the **library and its drawing surface, not the language.** Lightweight Charts draws to HTML5 **Canvas** rather than SVG, so hundreds of thousands of candles pan/zoom smoothly. It is the open-source engine extracted from TradingView's own charts (~45kb), purpose-built for streaming OHLC with live last-bar updates and markers. **Feed it correctly:** use `update()` for the live forming bar, reserve `setData()` for initial load and history prepends, and rely on the server throttling forming-bar updates so fast backtests don't saturate the browser. |
| OS / deploy target | **Ubuntu 24.04 LTS on a GCE VM**, app packaged as a single Spring Boot **fat jar**, run under **systemd** | On a Linux VM you install whatever JDK you want, so the stack above runs as-is. "Runs seamlessly on GCP" = build one self-contained jar, copy it to the VM, run it as a systemd service with `java -jar nqpulse.jar` (no args; config comes from env vars the launcher sets, never command-line params). Portable later to Cloud Run if ever wanted, with no code change. |

Stack rules for the agent:
- Target and compile for **Java 25**; do not use preview features unless the owner asks.
- Build with the **Maven Wrapper** (`./mvnw`), never a machine-global Maven.
- Keep dependencies minimal. Each new dependency must be justified by the current slice
  and named in its Build Log entry. No Chronicle Queue, no special binary formats, no
  message brokers until measured necessity (see Principle 4).
- **Prod run is `java -jar nqpulse.jar` with zero arguments.** Environment-specific
  config (DB path, symbol, …) is supplied by the launcher as environment variables, not
  CLI args. The fat jar name is pinned to `nqpulse.jar`; version is CalVer (`2026.06`).
- Produce a runnable artifact at each slice (`./mvnw spring-boot:run` locally; fat jar
  for the VM) so the owner can run it the same way every time.

## 5. The shape — three pieces, two seams

The strategy sits in the middle, unchanged across modes. Ticks come in through one
seam; signals go out through another.

```
 SEAM 1: ticks in                                   SEAM 2: signals out
 ----------------                                   -------------------
 DbTickProvider   (backtest: reads database)        PrinterSink   (backtest: stores trades)
 LiveTickProvider (live: Accelpix/TrueData)         LiveApiSink   (live: -> broker piece)
        \                                                   /
         \                                                 /
          \           +------------------+               /
           --- pull -->|  Strategy core  |--- emit ------
            nextTick() | same both modes |   signal
                       +------------------+
                                |
                                v
                           UI feed (bars, indicators, signals; both modes)
                                ^
                                |
                          speed control (backtest only: throttles how fast we pull)
```

**The two — and only two — interfaces:**

```java
// SEAM 1 — where ticks come in. The strategy never knows the source.
interface TickProvider {
    Tick nextTick();   // backtest: returns immediately. live: blocks until next real tick.
                       // returns null (or a DONE marker) only in backtest, at end of data.
}

// SEAM 2 — where signals go out. The strategy never knows the destination.
interface SignalSink {
    void onSignal(Signal signal);   // backtest: printer/results. live: live execution API.
}
```

Everything else — providers, sinks, the strategy, the UI — is concrete. **Note:** these
two interfaces are introduced only when a second implementation actually exists. Until
then the single provider (`DbTickProvider`) and the payload type (`Bar`, see Section 9)
are plain concrete classes (Rule 5).

## 6. How the modes wire up (same object, two wirings)

- **Backtest:** `new Strategy(new DbTickProvider(...), new PrinterSink(...))`
- **Live:** `new Strategy(new LiveTickProvider(...), new LiveApiSink(...))`

The strategy is identical in both. Only what you hand it differs. The wiring happens in a
single composition root (a Spring `ApplicationRunner`); swapping `DbTickProvider` for the
Accelpix/TrueData provider is a one-line change there. The live execution API (talking to
the broker) is a **separate piece, out of scope for now** — `LiveApiSink` just writes
signals to it.

## 7. Where speed lives

Speed is **not** in the provider. It is in the strategy's pull loop: ask for the next
tick, process it, and in backtest optionally sleep a little before asking again. The UI
speed control sets that sleep — zero means full speed, larger means slow enough to
watch candles print. In live there is no sleep; the blocking `nextTick()` paces things
naturally. One loop, both modes, speed controlled in exactly one place.

## 8. Build order — the slices

Build in this order. **One slice per session. Stop and wait for sign-off after each.**
Mark each slice's status and write the "what it does / what breaks if removed" note in
your own words once it works — that note is the proof of comprehension and the gate to
the next slice. A slice is not done until its test is green (Section 3.5).

> **Note on ordering (2026-06-14):** the owner chose to build `DbTickProvider` (Slice 2)
> first, ahead of the Slice 1 interfaces. The `TickProvider`/`SignalSink` interfaces are
> deliberately **deferred** until a second implementation exists (Rule 5). The seam payload
> is the concrete `Bar` type for now, not a `Tick`.

| # | Slice | Done when | Status | Build-log note |
|---|-------|-----------|--------|----------------|
| 0 | Project skeleton: Maven Wrapper, Java 25, empty Spring Boot 4 app that starts | `./mvnw spring-boot:run` starts and stops cleanly | ✅ Done | Maven-Wrapper-pinned (3.9.16, `only-script`), Java 25 (Temurin), Spring Boot 4.0.0. App boots and exits cleanly (no web server yet). CalVer version `2026.06`; fat jar pinned to `nqpulse.jar`; virtual threads enabled; `JAVA_HOME` set to JDK 25. |
| 1 | `Tick`, `Signal`, and the two interfaces | A dozen lines compile; types match the real DB row (Section 9) | ◑ Partial / deferred | `Bar` (1-min OHLC, mirrors the `candles` row) was built as part of Slice 2 instead of a `Tick`. `Signal` is now built as `execution.Signal` (record: timeMillis, symbol, type, price). The two interfaces are still **not** built — they wait for a second implementation (Rule 5). |
| 2 | `DbTickProvider` | Pull 10 bars from the DB, log them, eyeball them | ✅ Done | Plain-JDBC `DbTickProvider` streams 1-min bars from SQLite `candles` (forward-only cursor, never loads all rows). Runs on app startup via `BacktestRunner` (an `ApplicationRunner`, the composition root); DB path/symbol are typed config (`nqpulse.backtest.*`), overridable by the launcher's env vars; output via SLF4J. Verified: 10 bars from 2011-01-03 09:15 IST onward match the raw DB rows. Test `DbTickProviderTest` (throwaway SQLite via `@TempDir`) covers time-ordering and symbol filtering — green. New deps: `sqlite-jdbc`, `spring-boot-starter-test`. |
| 3 | `PrinterSink` | Hand it a signal; it logs/stores it | ✅ Done | Built as `execution.SignalListener` (renamed from `PrinterSink`) — a single concrete sink shared by **both** backtest and live strategies (owner's choice: one listener, not one per mode), so no `SignalSink` interface yet (Section 5). It receives a `Signal` and logs it. Strategies now emit `signalListener.onSignal(new Signal(...))` instead of logging inline. The future live-execution sink would be a sibling in `execution`. Test covers the formatting. |
| 4 | `Strategy` + pull loop + the strategy formula | First real backtest runs; trades checked against a trusted chart | ◑ Scaffold (placeholder logic) | The first strategy is **`SwingMaster`**, one class per mode: `strategy.backtest.SwingMaster` (pulls bars, runs over the first 2000 for the demo) and `strategy.live.SwingMaster` (pulls live ticks, runs until stopped). Each owns its pull loop (Section 7) and is the mode entry point (`@ConditionalOnProperty` on `--mode`), so the old `dataprovider` runners were deleted. The rule is currently a simple momentum **placeholder**, to be replaced by the real Swing Master rules. **Deviation from Principle 1, by owner's decision (2026-06-14):** the logic is **duplicated** in both classes rather than shared — the two will need to be kept in sync until the real engine lands. The real "Swing Master" engine (extracted from afl-bridge) is ~1087 lines — hourly + 15-min aggregation, Wilder ATR(14)/ATR(145), VWAP, LinearReg, PercentRank, Flip/ExRem/ValueWhen, 4-stage signals, stop logic, circuit-breaker handling — and will be **many** slices. Also this turn: trimmed classes (folded `QuoteResponse` into the provider, removed `package-info` files) — 13 → 9 classes. |
| 5 | UI feed + speed control | Watch the strategy move; slider changes pull speed | ◑ Backend pipe done | **Step 5a-i (backend, 2026-06-14):** added `spring-boot-starter-web` + `-websocket`; `web.WebSocketConfig` (STOMP, `/ws`, `/topic`); `strategy.backtest.BacktestReplay` — a UI-driven, controllable replay (start/pause/resume/stop/setSpeed) that pulls from `DbTickProvider`, runs `SwingMaster`, and broadcasts each bar (`web.CandleUpdate` → `/topic/candles`) + status (`/topic/replay/status`); `web.ReplayController` REST surface. **Speed = per-bar sleep `delayMs` (0 = full speed), Section 7.** Backtest `SwingMaster` refactored from an `ApplicationRunner` into plain `process()`+`reset()` logic driven by the replay — so **backtest no longer auto-runs on startup; the app stays up as a web server and waits for the UI/REST to trigger a run.** Graceful shutdown re-enabled. Verified headlessly: Tomcat on 8080, `POST /api/replay/start?delayMs=2` → status advanced to bar 960 in 3s, signals logged. Tests: `BacktestReplayTest` (broadcast + speed clamp) + existing — 15 green. Owner chose **React+TS+Vite** for the frontend. **Step 5a-ii (frontend, 2026-06-14) DONE:** `frontend/` is a React 18 + TS + Vite 5 app using **TradingView Lightweight Charts v4** + `@stomp/stompjs` v7, built into `src/main/resources/static` by `frontend-maven-plugin` (local Node v20, `npm install` + `npm run build` in `generate-resources`). `CandleChart.tsx` draws candles imperatively via `series.update()` with BUY/SELL arrow markers; `useReplayStream.ts` opens the STOMP connection (`/topic/candles`, `/topic/replay/status`); `App.tsx` has Start/Pause/Resume/Stop + a speed slider hitting `/api/replay/*`. Verified: `java -jar` serves the chart at `http://localhost:8080/` (HTTP 200) and a replay streams/advances. **Run:** `./mvnw package` then `java -jar target/nqpulse.jar`, open `http://localhost:8080/`, click Start. (Frontend dev: `npm run dev` in `frontend/` on :5173 with proxy.) Slice 5a complete. **Reworked further (2026-06-14, same session) — see `CLAUDE.md` Section 6 for the authoritative detail:** (a) **timeframes 1m/5m/15m** added; aggregation moved **server-side** (`web.TimeframeAggregator`, anchored to 09:15 IST open) streaming COMPLETE candles via `web.ChartUpdate {reset, candles}` — so full history renders cleanly (15m≈5.6k, 5m≈17k candles); 1m at full scale is downsampled. (b) **Engine/screen decoupled (owner's hard requirement):** `BacktestReplay` is now an **engine thread** (computes every bar full-speed into a buffer, no sleep/no WS — full 1.27M backtest in ~4s) + a **`@Scheduled` 50ms publisher** that reveals candles at the **UI playback speed** with a rate-accumulator capped at ~40 candles/sec (can never flood). `delayMs` is now **UI playback only — never slows the engine**; `delayMs=0` = instant full result. Status carries `played`/`computed`. (c) **Styling matched to afl-bridge:** hollow green-up / solid red-down candles, IST axis, single compact toolbar with status pill + `#3949ab` timeframe pills. New: `TimeframeAggregator`, `ChartUpdate`; deps unchanged. Tests: 20 green (added `TimeframeAggregatorTest`, `clampTf`/`clampMaxBars`/`downsample`). **Session ended mid-UI-polish.** **Next:** start-date / go-to-date picker (afl-bridge `GoToDate`); position-based candle coloring once the real engine lands; markers/indicators (5b); live-mode chart (5d). |
| 6 | `LiveTickProvider` + `LiveApiSink` (later) | Swap them in; strategy untouched; signals reach the live piece | ◑ Partial | `AccelpixTickProvider` built under `dataprovider.live` (extracted from the nqTicker gateway: `/quote` POST with `api_token`, trust-all SSL, `tkr/pr/op/...` field mapping — nothing else). Background poller (250ms) → blocking pull `next()`; payload is a live `Tick` (ltp/bid/ask/ohlc/vol/oi). Mode chosen at startup by the single param `--mode=live\|backtest` (default backtest) via `@ConditionalOnProperty`; live runs until stopped. api-key supplied by launcher env (`NQPULSE_LIVE_APIKEY`), never committed. Verified: `--mode=live` reaches AccelPix over HTTPS (HTTP 401 with blank key — SSL + wiring confirmed). Test `AccelpixTickProviderTest` covers the JSON→Tick mapping. New deps: `okhttp`, `jackson-databind`. **Still open:** `LiveApiSink` not built; the `TickProvider` interface is still deferred because live `Tick` and backtest `Bar` are different granularities — unifying them is tied to the strategy slice. **Liveness (2026-06-14):** `monitor.LivenessMonitor` (live-only, `@Scheduled` every 10s) reads three cheap heartbeats — provider `lastPollMillis`/`lastTickMillis`, strategy `lastProcessedMillis` — and reports STARTING / MARKET_CLOSED / HEALTHY / POLLER_DEAD / FEED_STALLED / STRATEGY_HUNG. Market-hours + weekday guarded so off-hours empty feed is not a false alarm. Pure `evaluate()` is unit-tested. The WARN branch is the hook for the future stall-notifier. Overhead: 3 volatile writes per poll + one read every 10s. **Push, not poll (2026-10-25):** `AccelpixTickProvider` rewritten as a client of AccelPix's streaming hub — ASP.NET Core SignalR (JSON records, `0x1E`-terminated) over an OkHttp WebSocket at `/api/fda/apidata/stream`, the transport the vendor's own `pix-apidata` SDK uses (read from its source, not guessed). Negotiate → handshake → invoke `Ticks([symbols])` → server pushes `t` invocations `{ticker, price, qty, volume, oi, time}`; each becomes one `Tick` with `volume` = that trade's `qty` (the per-tick increment the bar pipeline already expects — the planned cumulative→incremental normaliser is unnecessary) and `receivedAtMillis` = exchange time (`time` = seconds since 1980-01-01 IST). Client ping 15s; auto-reconnect with 1s→30s backoff + re-subscribe. Consumer API (`next()` blocking) unchanged, so `SwingMaster` and the monitor needed only renames: `lastPollMillis`→`lastServerMessageMillis`, `POLLER_DEAD`→`CONNECTION_DEAD` at 45s (3 missed keep-alives). `nqpulse.live.poll-interval-ms` removed. **Deviation noted:** the `Tick` record keeps its legacy ohlc/bid/ask fields (zeroed) and the `receivedAtMillis` name (now the exchange time) to avoid churning every caller — documented on the record. New test dep: `okhttp3:mockwebserver` (test scope) — it accepts a WebSocket upgrade, so a fake SignalR hub tests negotiate/handshake/subscribe/record-splitting and reconnect offline; protocol helpers are static and unit-tested (9 tests). Verified against the real hub with the owner's key on a closed-market Saturday: connected, handshake ok, subscribed, keep-alives sustained the link for 45s, monitor reported MARKET_CLOSED. **Next:** replace the placeholder live `SwingMaster` with `TickBarAdapter` → `BreakoutEngine` → `BreakoutPositionManager`. |
| P | Performance pass on the Java 25 / Boot 4.1 code (branch `feature/coderefactor`, 2026-10-25) | Hot paths measurably faster; `--mode=diff` report byte-identical to `main`; all tests green | ✅ Done | Owner's ask: the runtime upgrade alone gained nothing in the source, so make the per-tick/per-bar code use it. Measured first (single-file bench on the JDK 25 in use): CSV tick row parse 1010 → 127 ns (hand-scanned fixed-width date/time, date parsed once per day, price kept on `Double.parseDouble` for bit-identity, 1 MB buffer); VWAP window snapshot 441 → 182 ns (`afl.DoubleWindow` primitive ring replaces five `Deque<Double>`; `AflSeries.RefBool` replaces `Ref<Boolean>`); IST minute-of-day 28 → 2 ns and zero garbage (`breakout.IstTime` constant-offset arithmetic replaces `Instant.atZone` on every tick in `LiveSessionCore`, `BreakoutTickReplay`, `BarLevelReplay`, `OrderBook`, `BreakoutEngine`). `AccelpixTickProvider` parses each SignalR record once (was up to three times) and moved to Jackson 3 (`tools.jackson`, already shipped by Boot 4) — **dependency removed:** `com.fasterxml.jackson.core:jackson-databind`. No-fill `OrderBook.onTick` returns `List.of()`; `BarAggregator` gained a tick-form `accept` so `TickBarAdapter` builds no `Bar` per tick; `DbTickProvider` reads columns by ordinal. **Deviation from "prod config via env, never args" resolved in Java:** `com.nqpulse.JvmTuning` self-relaunches the JVM with `-XX:+UseCompactObjectHeaders` (JEP 519) and an optional `nqpulse.aot` AOT cache (JEP 514/515) when they are not already in effect — `java -jar` with no flags gets them; a caller who sets those flags on the command line wins. Perf-neutral Java 21+ idioms (`Math.clamp`, `getFirst/getLast`, unnamed `_`). Gate: `main` built in a throwaway `git worktree`, both jars ran `--mode=diff`, reports identical; 203 tests green (new: `IstTimeTest`, `DoubleWindowTest`, `JvmTuningTest`, parser/aggregator/order-book cases). Not done: end-to-end timing of the full tick-CSV ledger run (F: drive not mounted). Section 11's "performance only when measured" rule was honoured — every change was measured before it was made. |

Do not start a slice while the previous one's checks are red or its build-log note is unwritten.

## 9. Tick / DB shape — RESOLVED (2026-06-14)

Resolved by extracting from afl-bridge (its `schema.sql` + the live SQLite DB):

- **Database:** SQLite, driver `org.xerial:sqlite-jdbc`, accessed with **plain JDBC** (no JPA).
  Dev file: `D:/Softwares/sqlite/nifty.db` (~213 MB, 1,272,764 bars, 2011-01-03 → 2024-12-31).
  Path is configurable (`nqpulse.backtest.db-path`).
- **The backtest unit is a 1-min OHLC `Bar`, not a sub-minute tick.** afl-bridge replays
  `candles` rows directly; there are no stored sub-minute ticks. The `Bar` record mirrors
  the `candles` row exactly:

  | field | type | note |
  |---|---|---|
  | `symbol` | String / TEXT | e.g. "NIFTY" |
  | `windowStart` / `windowEnd` | long / INTEGER | Unix epoch **millis**, 1-min boundary |
  | `open` / `high` / `low` / `close` | double / REAL | |
  | `volume` | long / INTEGER | |
  | `tickCount` | int / INTEGER | |

- **Sub-minute tick synthesis stays parked** (Section 11). The seam payload is `Bar` until a
  slice (synthesis, or the live feed) actually needs a finer tick type. afl-bridge does have
  a `Tick` record, but only for its live WebSocket feed — not for backtest.

## 10. Working agreement on using AI (for the owner's reference)

- Ask the AI to build **one small piece** at a time, and to **explain** code (existing
  or new): "walk me through this file; what breaks if I remove this method?"
- The owner stays the author and reviewer. The AI is a faster pair of hands and a tutor,
  never the architect of something inherited blind.
- Two living documents support this: **this Idea Doc** (stable; the map and the rules)
  and the **Build Log** (Section 8; one honest entry per completed slice). Both are given
  to the AI at the start of every session so a fresh session never reinvents the system
  incompatibly.

## 11. Deliberately not decided yet

These are real future topics, parked on purpose. Do **not** design for them now;
raise them only when a slice actually reaches them:

- Tick synthesis quality (how realistically backtest ticks are generated from OHLC).
- Persistence of results/bars beyond simple logging.
- Multiple concurrent strategies.
- GCP specifics beyond the stack in Section 4: the VM scheduling, EOD jobs, the live
  execution/broker piece, and the prod launcher / systemd unit (the env vars it sets).
- Any performance work (only if and when measured too slow). *One measured pass was done 2026-10-25 (Section 8,
  row P) because the Java 25 upgrade had bought nothing in the source; the rule stands for anything further.*
- Stall **notification/alerting** — the `LivenessMonitor` already detects stalls and logs WARN; pushing that to the owner (so they can restart the app) is a separate future project. The WARN branch in `LivenessMonitor.report()` is the hook. For now the owner watches the logs.

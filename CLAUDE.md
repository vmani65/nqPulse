# CLAUDE.md — nqPulse working notes (read first)

This is the handoff doc for any agent picking up nqPulse. Read this **and** `nqPulse-Idea-Doc.md`
(the constitution + per-slice Build Log) before changing anything. This file is the **current state**;
the Idea Doc is the **rules and history**.

---

> ## ⚠️ READ FIRST — the project pivoted (2026-06-24). Current work is in **Section 0** below.
>
> Sections 1–9 describe the **earlier swingmaster-based app**. They are still correct for **build/run, stack,
> and the UI/replay infrastructure**, and the `swingmaster` engine package is kept as a **read-only reference**.
> But the live work is now a **brand-new two-layer replication of a different AFL (`breakout.afl`)** — see
> Section 0. A running AI-memory summary also lives at
> `~/.claude/projects/.../memory/nqpulse-breakout-two-layer-rebuild.md`.

---

## 0. CURRENT STATE — `breakout.afl` two-layer rebuild

### 0.1 What we're building (the pivot)

A from-scratch, tick-accurate replication of the AmiBroker **`breakout.afl`** NIFTY strategy (a **positional,
15-minute** breakout system), replacing AmiBroker. **Two layers:**

- **Layer 1 — signal/level engine, on 15-min bars** (`BreakoutEngine`). Reproduces `breakout.afl`'s math
  exactly: VWAP/yVWAP, ATR(1)/ATR(14), the hourly `ATR(50)→LinearReg→PercentRank→PRBATR→istate` regime,
  15-min `HHV/LLV(4)→pct_hour`, the volatility-tiered bands, then the signal cascade
  (`Cross→BarsSince→iBuy/Flip→iBuy2/iShort2→iBuy2High/iShort2Low levels→Buy/Short/Stops→ExRem×2`). Output per
  bar = the **`BarIndicators`** record (every AFL field + regime + frozen levels + signals).
- **Layer 2 — execution engine, on TICKS** (BUILT — `strategy/breakout/exec/`). Holds resting stop orders at
  Layer-1's levels and fills at the **real tick price** (fills at the trigger on a continuous intraday cross, at
  the tick on a session gap). Entry→protective-stop→stop-and-reverse; real trade ledger with real-vs-level
  slippage. See 0.3/0.5/0.6 for status and the one open exit question.

**Driver spec:** `AFL_TO_JAVA_HANDOFF.md` (pasted into chat by the owner; may not be committed — ask if absent).
**The AFL source:** `C:\Users\Vinoth M\breakout.afl` (the real file; build to it, not to paraphrase).
**Reference engine (read-only):** afl-bridge's `SwingSignalEngine` (a field-by-field-validated port of a
near-identical AFL at 1-min base) at `C:\Users\Vinoth M\Documents\afl-bridge` — its `CLAUDE.md` is a deep lab
notebook of every AFL parity fix. A copy lives in `com.nqpulse.strategy.backtest.swingmaster` (reference only;
do NOT extend it).

### 0.2 Key decisions (locked — do not silently revisit)

1. **`pct_hour` = the *intended* `HHV(H,4)`/`LLV(L,4)`.** The literal `breakout.afl` writes `Highest(4)`, which
   in AFL is the running max of the constant `4` → `pct_hour ≡ 0` and bands always tier-1. The owner chose to
   implement the **intended windowed high/low** (live `pct_hour`, active tiers) — a deliberate deviation that
   *changes signals vs the published AFL stats*. `BreakoutEngine` defaults to this (HHV). It also has a
   **`literal` toggle** (`new BreakoutEngine(true)`) that forces `pct_hour≡0` to reproduce the unmodified AFL —
   used by the validation gate (see 0.5).
2. **Timeframe = OPERATING PERIODICITY** (TradingView/AmiBroker style): the engine *recomputes* on the selected
   base bar; it is NOT a display zoom. UI selector = **{1, 3, 5, 15}** min (30+ excluded: the formula
   references `in15Minute`, finer than a 30-min base). Everything is sourced from **1-min** (or ticks) and
   higher frames are built independently by `BarAggregator`. Base-relative constructs (ATR(1), ATR(14), lvwap
   window, VWAP, crosses/signals, bands) recompute on the base; absolute ones (`inHourly`, `in15Minute`, daily
   VWAP reset, the 09:30 filter) stay clock-anchored.
3. **Hourly windows are anchored to `:30`** → `[HH:30-(HH+1):29]`, i.e. each hour = the four 15-min bars
   `[HH:30, HH:45, (HH+1):00, (HH+1):15]` stamped at its `:15` last bar, with the day's first hour the `09:15`
   singleton. This was **re-derived field-by-field from AmiBroker's per-bar log** (the earlier `:15` guess was
   wrong; fixing `:15→:30` collapsed the regime chain from 97% wrong to ~0). Implemented via
   `new BarAggregator(60, 30)`. Plus **expandLast timing**: in `parity` mode the hour's regime turns over at its
   own last (`:15`) bar; in live mode it applies from the next hour's first bar (no look-ahead).
4. **Tick data of record = the F: CSVs** (see 0.7). The on-disk `D:/Softwares/sqlite/nifty_ticks.db` is the
   WRONG dataset (one week, mixed symbols, ltp=0) — ignore it. A clean SQLite import of the CSV is still the
   planned Layer-2 tick source; the demo/validation currently stream the CSV directly.
5. **One slice at a time, comprehension-gated, every piece ships a test** (the Idea Doc constitution still holds).

### 0.3 DONE — Layer 1 + Layer 2 built & tested (run `./mvnw test`)

- **AFL primitives** (`strategy/breakout/afl`): `AflMath` (trueRange, Wilder `atr`, `linearRegEndpoint`,
  `percentRank`, `hhv`/`llv`, `sum`, + float32 variants) and `AflSeries` (`Ref`/`BarsSince`/`Cross`/`Flip`/
  `ExRem`/`ValueWhen`). Hand-computed unit tests.
- **Bar building** (`strategy/breakout`): `BarAggregator` (1-min→tf, IST wall-clock flooring, `anchorMinutes`;
  streaming `accept`/`flush`/`forming`); `TickBarAdapter` (tick→bars).
- **Layer-1 engine** `BreakoutEngine` (streaming `process(Bar)`→`BarIndicators`): VWAP/ATR, hourly regime
  (`ATR(50)→LinReg→PercentRank→istate`, **`:30`-anchored**), `HHV/LLV(4)→pct_hour`+bands, `SignalChain`. Has a
  **`literal`** flag (pct_hour≡0, matches unmodified AFL) and a **`parity`** flag (expandLast/within-period
  look-ahead vs live-causal — parity needed to match AmiBroker's structure; `process` live vs
  `processParity`/`flushParity` batched). `BarIndicators` now also carries `hourlyAtr`/`hourlyLr`.
- **Layer-1 VALIDATED ~98% (BOTH variants)** via the column-diff gate (see 0.5). Anchor `:15→:30` + expandLast
  were the wins.
- **Layer 2 — tick execution, COMPLETE** (`strategy/breakout/exec`): `StopOrder` + `OrderBook` (resting
  role-keyed stops; **fills at the trigger on a continuous intraday cross, at the tick price on a session gap /
  when price already past** — the realistic model, fixed from naive first-touch which overshot); `Trade`
  (real+level fill prices); `BreakoutPositionManager` (entry→protective stop→stop-and-reverse, re-armed each
  bar); `TradeLedger` (real vs idealized/level P&L + slippage); `BreakoutTickReplay` (drive loop);
  `SignalPairing` (pairs Buy/Sell/Short/Cover at levels = AmiBroker's fill method). All unit-tested.
- **Reconciliation** (`validation`): `ColumnDiff`+`AmiBarLogReader` (`--mode=diff`, per-bar column diff vs the
  printVariableLogs export); `TradeReconciliation` (`--mode=reconcile`, our trades vs AmiBroker trade list,
  same-trade slippage + 3-way idealized/real split); `LedgerRunner` (`--mode=ledger`); `ReproductionRunner`
  (`--mode=reproduce`, parity+level fills = faithful AmiBroker reproduction).
- **Tick replay + UI** (unchanged from before): `CsvTickProvider`, `BacktestReplay` `source=ticks` with
  VWAP/band overlays + BUY/SELL/SHORT/COVER markers.
- **INTRABAR PREVIEW + TICK ORACLE (2026-07-02) — forming-bar semantics DECODED.**
  `BreakoutEngine.preview(formingBar)` evaluates the still-forming bar side-effect-free by DEEP-CLONING the
  engine (copy ctors on `AflSeries` ops/`SignalChain`/`BarAggregator`/`BreakoutEngine`) and running the real
  path on the copy; `previewPartialHour` is the refuted alternative kept for the differ. Oracle:
  `C:\Users\Vinoth M\breakout_printTickLogs.afl` (per-refresh appender; `T` rows = forming snapshots, `F` =
  frozen finals at rollover; capture via Bar Replay — Speed caps at 5, the real lever is STEP INTERVAL,
  15-sec ≈ 5 min/day) → `D:/amilogs/breakout_15m_tick_log.txt`. `--mode=tickdiff` grades preview vs oracle
  with NO tick data (warms on the per-bar HHV log, previews bars rebuilt from each T row's own OHLCV).
  **Decoded, conclusively — and 100% ACHIEVED (2026-07-02, 9,021 snapshots + 165 finals over 7 days
  (12-Jan-21, 20-Apr-21, 16/17/21/22/23-May-24): ZERO mismatches on ALL 34 fields).** The ONE principle that
  unifies everything: *a period paints on its last bar the moment the period completes — never before.* Three
  consequences implemented: (1) the forming bar holds the last CLOSED hour's regime (AmiBroker never repaints
  the forming hour intrabar); (2) intrabar `h_hour`/`l_hour` HOLD the last completed 15-min period
  (`formingHold` in phase1); (3) **a COMMITTED hour-final (:15) bar advances and carries its OWN hour** —
  causal (the hour is complete the instant that bar closes) — the old live rule applied it one bar late
  (at :30), which flipped knife-edge crosses at regime turnovers and latched wrong ValueWhen levels for
  weeks. With (3), live-causal `process()` now matches the parity gate ~100% post-warmup too (istate 5 /
  len 5 / iBuy zero post-warmup onsets over 6 yrs) — the live/parity regime distinction is essentially moot
  for closed bars. `BarIndicators` now also exposes raw `iBuy`/`iBuy2`/`iShort2` (diffed), and
  `ColumnDiffRunner` prints iBuy divergence onsets with cross margins. `lvwap` uses
  `linearRegEndpointFloat` (AmiBroker-faithful; proven neutral).
- **PERFORMANCE PASS (2026-10-25, branch `feature/coderefactor`) — hot paths rewritten, parity preserved.**
  The Java 25 / Boot 4.1 bump alone changed no source; this pass made the per-tick/per-bar code use it. Measured
  first (single-file JMH-less bench on this JDK), then changed, then gated: `--mode=diff` report **byte-identical**
  to `main`'s (built in a throwaway `git worktree` of `main`), 203 tests green. What changed and why:
  (1) `CsvTickProvider.parse` hand-scans the fixed-width date/time (date parsed by `java.time` only when it
  changes, cached per day; price still `Double.parseDouble` so values are bit-identical) + 1 MB read buffer —
  1010 → 127 ns/row, the dominant cost of `--mode=ledger`/`reconcile` and the UI tick replay.
  (2) `afl/DoubleWindow` (primitive ring buffer, two-`arraycopy` snapshot, flat clone) replaces the five
  `Deque<Double>` windows in `BreakoutEngine` (441 → 182 ns per VWAP snapshot; `preview`'s per-tick deep copy
  is now five array clones); `AflSeries.RefBool` replaces `Ref<Boolean>` in `SignalChain`.
  (3) `strategy/breakout/IstTime` (`minuteOfDay`/`epochDay` by constant-offset arithmetic — IST has no DST, so
  it is exact) replaces `Instant.atZone(IST)` in `LiveSessionCore.entriesAllowed` (per tick), `BreakoutTickReplay`,
  `BarLevelReplay`, `OrderBook` and `BreakoutEngine.phase1` (28 → 2 ns, zero garbage; the engine derives
  year-month once per day).
  (4) `AccelpixTickProvider` parses each SignalR record ONCE and dispatches on `type` (was up to 3 Jackson
  parses per tick), and moved to **Jackson 3** (`tools.jackson`, what Boot 4 ships) — the explicit Jackson 2
  dependency is gone, so one JSON library instead of two. `AccelpixHistoryClient` + tests follow.
  (5) No-garbage no-fill path: `OrderBook.onTick` returns `List.of()` unless something fills;
  `BarAggregator.accept(symbol, time, price, volume)` lets `TickBarAdapter` fold a tick without building a `Bar`.
  (6) `DbTickProvider.next` reads columns by ordinal. (7) **`JvmTuning` self-relaunch** (see 0.4) applies
  `-XX:+UseCompactObjectHeaders` (JEP 519) and an optional AOT cache from Java, no launcher flags.
  (8) Java 21+ idioms where they read better, perf-neutral: `Math.clamp`, `getFirst()`/`getLast()`, unnamed `_`
  in ignored catches. NOT done: no timing of the full ledger run (the F: tick drive was not mounted).

### 0.4 How to run

- **Build/test:** `./mvnw test` (skip the slow frontend with `-Dskip.installnodenpm=true -Dskip.npm=true`).
  Full jar: `./mvnw clean package` (builds the React frontend too). Run: `java -jar target/nqpulse.jar`.
  **Windows locks the jar while running** — stop the process before repackaging. The UI app binds **:8080**.
- **JVM flags are applied from Java, not the launcher (`com.nqpulse.JvmTuning`, 2026-10-25):** `main` checks
  whether `UseCompactObjectHeaders` is on; if not, it relaunches the same JVM (same java, VM args, jar/classpath,
  program args) with `-XX:+UseCompactObjectHeaders` and `-Dnqpulse.relaunched=true`, inherits its stdio, waits,
  and exits with its code — so `java -jar nqpulse.jar` alone gets the flags. Log lines: `Relaunching with [...]`
  (parent) then `Tuned JVM (pid N): UseCompactObjectHeaders=true` (child). It stays out of the way when the
  caller already set `UseCompactObjectHeaders`/`AOTCache*` on the command line, and tests never go through
  `main`. **AOT cache (JEP 514/515, optional):** if `nqpulse.aot` sits next to the jar it is passed as
  `-XX:AOTCache=`. Produce it with a training run — `java -XX:AOTCacheOutput=target/nqpulse.aot
  -Dspring.context.exit=onRefresh -jar target/nqpulse.jar` (the `AOTCache*` arg suppresses the relaunch) — ideally
  against the extracted jar (`java -Djarmode=tools -jar target/nqpulse.jar extract`), since classes loaded from
  nested jars are not archived. Startup-only gain (the analysis modes); not yet measured here.
- **Parity-gating a refactor:** build `main` in a throwaway worktree (`git worktree add ../nqPulse-baseline main`,
  `./mvnw -q package -DskipTests -Dskip.installnodenpm=true -Dskip.npm=true`, `java -jar target/nqpulse.jar
  --mode=diff --server.port=0` there), then run the same on the branch and `diff` the two
  `target/column-diff-report.txt` files — they must be identical. (Running from `target/classes` is unreliable:
  stale classes survive recompiles, and Git Bash mangles a `;` classpath.)
- **UI (breakout tick replay):** default mode is `backtest` with `nqpulse.backtest.source=ticks` (set in
  `application.properties`). `java -jar target/nqpulse.jar`, open `http://localhost:8080/backtest`, set Bars (~2000),
  ms/bar (~10), timeframe 15m, **Start** → watch candles form tick-by-tick with VWAP/bands + entry/exit markers.
  (Set `source=candles` for the legacy swingmaster path.)
- **The analysis modes** (each an `ApplicationRunner`, `--mode=X`, writes to `target/` then `System.exit`):
  - `--mode=diff` — per-bar column diff of `BreakoutEngine` vs the printVariableLogs export. Config
    `nqpulse.diff.*` (currently → `D:/amilogs/breakout_15m_hhv_log.txt`, `literal=false`, `parity=true`). This
    is THE Layer-1 gate; writes `target/column-diff-report.txt`.
  - `--mode=reconcile` — Layer-2 trades vs the AmiBroker trade list (`nqpulse.reconcile.*`) →
    `target/reconcile-report.txt` + `reconcile-trades.csv`.
  - `--mode=ledger` — full backtest, writes `target/backtest-trades.txt` (real tick fills, `Side⇥entry⇥exit⇥
    entryPx⇥exitPx`, `d-MMM-yy h:mm:ss a`) + `target/trade-ledger.txt` (levels + real + slippage). Config
    `nqpulse.ledger.*` (currently `literal=false` HHV, full 2011-2024 CSV).
  - `--mode=reproduce` — parity + level fills = faithful AmiBroker reproduction → `target/amibroker-reproduction.txt`.
  - `--mode=tickdiff` — THE intrabar gate: `preview`/`previewPartialHour` vs the per-tick oracle log,
    per-field, split by hour-final slot (`nqpulse.tickdiff.*`) → `target/tick-diff-report.txt`.
  - `--mode=validate` — the OLD trade-list gate (`ValidationRunner`, `nqpulse.validate.*`). Superseded by `diff`.
- **Live:** `--mode=live` runs the REAL breakout strategy via `strategy.live.LiveSession` (slice 2, 2026-10-25):
  opens the AccelPix stream, warms up from the store + AccelPix 1-min history, stitches back-ticks, then
  streams. Needs `NQPULSE_LIVE_APIKEY` in the env. UI at **`http://localhost:8080/live`** (history drawn from
  the snapshot, forming bar tick-by-tick, levels, position-coloured candles, markers, status pills).
  Quick check from classes without touching a running jar: `MODE=live SERVER_PORT=0 NQPULSE_LIVE_APIKEY=…
  ./mvnw spring-boot:run` (env binding; `-Dspring-boot.run.arguments` gets mangled on this shell).
- **AmiBroker per-bar log AFL:** `C:\Users\Vinoth M\breakout_printVariableLogs.afl` — now set to **HHV**
  (`HHV(H,4)`/`LLV(L,4)`), writes `D:\amilogs\breakout_15m_hhv_log.txt`. Apply at 15-min periodicity (NOT
  backtest). Literal log is `breakout_15m_literal_log.txt`.

### 0.5 Validation status — Layer 1 VALIDATED (~98%, both variants)

**Method (the real gate = `--mode=diff`):** feed `BreakoutEngine` the 15-min bars **straight from AmiBroker's
per-bar `printVariableLogs` export** and diff every `BarIndicators` field in AFL order → the first diverging
field on the first bar it diverges points at the bug. AmiBroker's null sentinel `-1e10` maps to NaN.

**Result — LITERAL** (vs `breakout_15m_literal_log.txt`, `literal=true`) and **HHV** (vs
`breakout_15m_hhv_log.txt`, `literal=false`, `parity=true`): **both ~98%.** With warmup excluded, bars 550→18070
(~3 yrs) had **zero** divergence; residuals are (a) a ~1-hourly-bar warmup-onset off-by-one (`iPRBATR` validates
one bar early — likely AmiBroker's first hourly TR is Null), (b) day-1 AmiBroker Null quirks, (c) rare float32
PercentRank rank-flips. HHV extras all match (`pct_hour`/`hHour`/`lHour` match; only warmup mismatches). **The
two wins that got here:** hourly anchor `:15→:30` (collapsed the regime chain from 97% wrong to ~0) and the
expandLast turnover. VWAP/ATR(1)/ATR(14) always matched.

**Layer-2 fill model (the OTHER big fix):** `OrderBook` originally filled at the first tick *past* the trigger,
which overshoots by tick-discreteness and is **always adverse** — the owner (who trades live) confirmed real
fills are the level ±1, sometimes better. Fixed to fill **at the trigger on a continuous intraday cross**, at
the tick price only on a session gap. Entries now fill at the level ±1 (88% within 1pt), matching live.

**The AmiBroker-vs-reality finding (proven, keep this straight):** AmiBroker's backtest is **optimistic on
exits.** `breakout.afl` sets `SellPrice = ShortPrice = iShort2Low` (often a level *above* the exit bar);
AmiBroker's backtester **clamps it to the bar HIGH** — verified: a 07-Jun-19 long exit the owner's report shows
at `11878.40` = that bar's High exactly, while the stop actually triggered near the Low (`11858`). So AmiBroker
books stop exits ~17pts better than reality. Our engine fills stops at the realistic level. (Earlier I wrongly
called this a stale-level *pricing* bug then over-corrected — the truth is the bar-High CLAMP, proven by OHLC.)

### 0.6 PENDING — pick up here

**THE ONE OPEN QUESTION (owner to answer from live trading; decides everything):** when a long genuinely stops
out, does the real fill land near the **bar HIGH (~11878, = AmiBroker's clamp)** or near the **stop/low
(~11858-11861, = realistic / our engine)**?
- If **~the stop** → AmiBroker's backtest overstates exits, our realistic ledger is the truthful number, and the
  rebuild is essentially DONE (the gap to the owner's AmiBroker is AmiBroker flattering itself).
- If **~the high** → there is a real exit rule (limit-on-strength?) not yet modeled; build it into
  `BreakoutPositionManager`.

**Known caveat — the owner trades HHV, and `--mode=ledger`/`reproduce` build bars from the tick CSV** (which
differ from AmiBroker's bars — the CSV is missing ~95 days incl. crash days like 2022-02-24, and has real
overnight gaps). `--mode=diff` matches ~98% because it's fed AmiBroker's *own* bars. So to reproduce the owner's
exact trade list, the remaining sources of divergence are: (1) the exit-clamp question above, (2) tick-built
bars ≠ AmiBroker bars, (3) the ~10-15% Layer-1 regime-flip divergence (iBuyPos/iShortPos in choppy periods —
same root as the 24-Jan-19 case where AmiBroker churns shorts and our engine holds).

**Then, in order:**
1. Resolve the exit-clamp question → finalize the realistic ledger OR model the real exit.
2. ✅ **RESOLVED (2026-07-02): the "regime-flip divergence" was the live engine applying each hour's regime
   one bar late** (own-hour must paint at the committed :15 bar — see 0.3). Post-warmup `iBuy` onsets over
   6 years: ZERO (parity AND live); the old 228-bar residual is entirely warmup-Null seeding (first bars
   ≤529). `--mode=tickdiff` = 0 mismatches on all fields, 9k+ snapshots, 7 days. Re-run `--mode=ledger`/
   `reconcile` — trade lists will shift (for the better) since the live regime now turns over at :15.
3. **Live path:** wire AccelPix → `TickBarAdapter` → `BreakoutEngine`/`BreakoutPositionManager` into a runnable
   `--mode=live` (replacing the placeholder). **Step 1 DONE (2026-10-25): the feed is now PUSH, not poll** —
   `AccelpixTickProvider` is a SignalR-over-WebSocket client of AccelPix's streaming hub and emits one `Tick`
   per trade with the exchange time and the per-trade `qty` as volume, so the planned cumulative→incremental
   volume normalizer is no longer needed. Verified against the real hub (negotiate → handshake → `Ticks`
   subscribe ok; market closed so no trades).
   **LIVE DESIGN (owner-locked 2026-10-25):** the app OWNS a local market-data store (TradingView-style cache,
   `nqpulse.data.path`, SQLite, same `candles` schema + unique key) holding ≥1 year once grown; at startup it
   backfills from the store's last bar to now via AccelPix history, warms the engine from the store, stitches
   to the stream; each live day is appended. Instrument = NIFTY-1 (continuous future) ONLY. 1-min history
   today, ticks later (additive `ticks` table). Bar close = clock-driven at the boundary. Live slices:
   (1) ✅ history client + store (DONE 2026-10-25); (2) ✅ live session (DONE 2026-10-25 — `LiveSession` +
   `LiveSessionCore`; placeholder `SwingMaster` DELETED; **this app persists NOTHING by owner decision** — a
   future common data app will record ticks for all strategies, so the store is read-only here and the
   missing tail is fetched into memory each start; acceptance = `LiveSessionCoreTest` equivalence: 60
   synthetic days through the live core (clock-close, per-tick 09:30 re-arm) and through `BreakoutTickReplay`
   → 31 identical trades); (3) ✅ DONE 2026-10-25, **no journal — the owner's call, and the right one:** the
   strategy is positional so the position is a function of the data; (3a) warm-up walks every 1-min history
   bar against the resting orders with `BarLevelReplay.walk` (open→nearer extreme→farther extreme→close), so
   a restart comes up LONG/SHORT when history says so (proven: 60 synthetic days via ticks vs via 1-min bars →
   same 31 trades, same position, same levels); (3b) on every stream reconnect (`provider.connections()`
   grew) `LiveSession.step` sets aside the queued ticks, gap-fills with back-ticks from the core's last fed
   time, then feeds the set-aside ticks (dedup drops the overlap) — fake-hub tested end to end;
   (4) ✅ live UI at `/live` (DONE 2026-10-25): `LivePublisher` (queue drained every 250 ms on a scheduler
   thread → the engine is never gated by the screen; warm-up bars kept as history only, live closed bars +
   indicator points sent as increments on the backtest's topics, forming bar coalesced to the latest per
   flush, status on `/topic/live/status`), `GET /api/live/snapshot` for a browser joining mid-session,
   `LiveApp.tsx` (no controls: LIVE badge, state/feed/position pills, last price, both breakout levels,
   regime, counters) on the shared `CandleChart` which now draws the two levels as dashed step lines and
   colours candles by position (long = hollow/green, short = solid red) when the payload carries one.
   Spring gotcha hit here: a bean with two constructors needs `@Autowired` on the one Spring should use.
   **NEXT: a run on a trading day** (ticks, clock closes at :15/:30/:45/:00, levels vs AmiBroker, HEALTHY).
   **Slice 1 findings (real hub, probed 2026-10-25 via `AccelpixHistoryProbeTest`, env-gated):** history is
   SignalR hub invocations on the stream socket, NOT REST: `IEod`[ticker, yyyyMMdd, yyyyMMdd, "1"] → 1-min
   bars `{td(IST local, bar START), op,hp,lp,cp,vol,oi}`; `TicksHistory`[ticker, "yyyyMMdd HH:mm:ss"] → ticks
   `{tkr(blank), tm(secs since 1980 IST = stream clock), pr, qt, oi}` (~1 tick / 2 s, i.e. second-level
   aggregates like the CSV; NO row cap — 6,261 rows for a 12:00 cut-off). **Depth is ~60 days, fixed start
   (2026-08-25 when probed), whatever range is asked** → the store grows forward from first run; a year
   accrues over time. Any range excluding today gets a junk `today 00:00` placeholder row (filtered by
   `withinDays`). One year in one call = 15,812 bars in 2.5 s. **⚠️ ONE hub connection per api key:** opening a
   second connection makes the server close the first (type 7) — found when a separate history connection
   bounced the live stream. Hence history calls ride the live socket (`AccelpixTickProvider.invoke`,
   completions matched by `invocationId`), never a second connection; verified: stream stays connected
   across history calls. **⚠️ Bars run to 15:40** (23-Oct-26: 386
   1-min bars, real volume 15:30–15:39, a 1-lot print at 15:40) — the F&O session appears extended past
   15:30; the engine's day/hour structure (validated on 15:15-final days) must be checked against this
   before live signals are trusted. ASK THE OWNER.
4. Optional: clean/gapless tick data (or model gaps from daily OHLC); costs/sizing model.
5. **Cleanup/debt:** UI still bolted onto legacy `BacktestReplay` via `source=ticks`; retire the swingmaster
   path + placeholder live `SwingMaster` once the breakout engine is the real driver.

### 0.7 Breakout codebase map (new code; the swingmaster map is in Section 5)

| Area | Files |
|---|---|
| AFL primitives | `strategy/breakout/afl/AflMath.java`, `AflSeries.java` (+`RefBool`), `DoubleWindow.java` (primitive bounded ring window behind every windowed function) |
| Bar building | `strategy/breakout/BarAggregator.java` (+ tick-form `accept(symbol, time, price, volume)`), `TickBarAdapter.java`, `IstTime.java` (constant-offset IST `minuteOfDay`/`epochDay` — the per-tick time arithmetic) |
| Layer-1 engine | `strategy/breakout/BreakoutEngine.java` (`literal`+`parity` flags, `process`/`processParity`/`flushParity`, intrabar `preview`/`previewPartialHour` via deep-copy ctor), `BarIndicators.java` (+`hourlyAtr`/`hourlyLr`), `SignalChain.java` |
| **Layer-2 exec** | `strategy/breakout/exec/`: `StopOrder`, `OrderBook` (fill model), `Trade` (real+level prices), `BreakoutPositionManager`, `TradeLedger`, `BreakoutTickReplay`, `SignalPairing`; runners `LedgerRunner` (`--mode=ledger`) + `LedgerProperties`, `ReproductionRunner` (`--mode=reproduce`) |
| Tick source | `dataprovider/backtest/CsvTickProvider.java` (hand-scanned rows, per-day date cache, 1 MB buffer) |
| JVM tuning | `JvmTuning.java` (self-relaunch with `-XX:+UseCompactObjectHeaders` + optional `nqpulse.aot`; pure `command(...)` builder unit-tested) |
| **Live session (slices 2–3)** | `strategy/live/LiveSessionCore.java` (I/O-free loop: `warmUp` with bar-path position reconstruction/`onTick`/`onClock`, clock-close, signals, ledger, status), `LiveSession.java` (the `--mode=live` runner: stream→warm-up→stitch→`step` loop with reconnect gap-fill); `exec/BarLevelReplay.walk` (public, any bar size); `TickBarAdapter.accept(Bar)` (1-min history into the tick aggregator), `AccelpixTickProvider.poll(ms)`, `BreakoutPositionManager.entryPrice()`; tests `LiveSessionCoreTest` (replay equivalence) + `LiveSessionTest` |
| **Live data (slice 1)** | `dataprovider/live/AccelpixHistoryClient.java` (hub `IEod`/`TicksHistory` sent over the LIVE stream socket via `AccelpixTickProvider.invoke` — one connection per api key; `intradayBars`/`backTicks`), `dataprovider/store/MarketDataStore.java` (app-owned SQLite cache, upsert, first/last/count; readable by `DbTickProvider`), `DataProperties` (`nqpulse.data.{path,symbol,history-days}`); tests incl. `AccelpixHistoryProbeTest` (real hub, runs only with `NQPULSE_LIVE_APIKEY`) |
| UI overlay | `web/IndicatorBar.java`, `web/IndicatorUpdate.java`; `BacktestReplay` (`computeFromTicks`, markers); `frontend/src/CandleChart.tsx`, `useReplayStream.ts`, `App.tsx`, `types.ts` |
| Validation/diff | `validation/`: `AmiBarLogReader` + `ColumnDiff` + `ColumnDiffRunner` (`--mode=diff`) + `DiffProperties`; `TickLogReader` + `TickDiffRunner` (`--mode=tickdiff`) + `TickDiffProperties`; `TradeReconciliation` + `ReconcileRunner` (`--mode=reconcile`) + `ReconcileProperties`; `AmiTrade`/`AmiTradeListReader`/`TradeComparison`/`ValidationRunner` (`--mode=validate`, older) |
| Config | `application.properties` (`nqpulse.{backtest,validate,diff,tickdiff,reconcile,ledger}.*`) |
| Tick oracle AFL | `C:\Users\Vinoth M\breakout_printTickLogs.afl` → `D:/amilogs/breakout_15m_tick_log.txt` (per-refresh forming-bar snapshots; run via Bar Replay, 15-sec step) |

**Data locations:** 1-min candles `D:/Softwares/sqlite/nifty.db` (2011-2024, clean); historical ticks
`F:/NIFTY Data/Tick Data/NIFTY_{2011-01-01_2024-12-31, 2019-01-01_2024-12-31}.csv` (columns
`Ticker,Date,Time,Close,Volume`; IST; Close=ltp; Volume=incremental; **~95 days missing incl. crash days**);
AmiBroker refs: trade list `F:/backtestresults/tickdataresults.txt` (literal, 805 trades); **per-bar logs**
`D:/amilogs/breakout_15m_{literal,hhv}_log.txt` (THE validation oracle for `--mode=diff`). AFL that generates
them: `C:/Users/Vinoth M/breakout_printVariableLogs.afl` (currently HHV). Owner's live/monthly HHV report (the
target to eventually match) was pasted in chat, not committed.

---

## 1. What nqPulse is

A tick-level **backtesting + live-trading** system for NIFTY index strategies, replacing AmiBroker.
Same strategy code runs in two modes; only the data-in seam and signal-out seam change. Backtest reads
1-min bars from SQLite; live reads ticks from AccelPix. A web UI (TradingView Lightweight Charts) shows
the strategy moving, with a playback-speed control in backtest.

It is built **strictly one slice at a time, comprehension-gated** — see Idea Doc Section 0. Do not build
ahead. Stop and wait for the owner (Vinoth) after each slice.

**Two source apps we extract from (do not modify them, only read):**
- `C:\Users\Vinoth M\Documents\afl-bridge` — the working-but-messy app nqPulse rebuilds. Java/Spring, replicates
  an AmiBroker AFL strategy "Swing Master" to field-by-field parity over ~1.27M 1-min NIFTY bars (2011–2024).
  Its `CLAUDE.md` is a deep lab notebook. Its UI (React + Lightweight Charts) is what nqPulse's UI mirrors.
- `C:\Users\Vinoth M\Documents\nqTicker` — a low-latency AccelPix feed app. We originally extracted its AccelPix
  REST polling; nqPulse's live provider has since moved to AccelPix's push stream (see Section 5). nqTicker's
  `application.properties` still holds the owner's AccelPix api key (`accelpix.api.key`) — export it as
  `NQPULSE_LIVE_APIKEY` to run `--mode=live`; never copy it into this repo.

---

## 2. Build & run

- **Source control (since 2026-10-25):** private GitHub repo `https://github.com/vmani65/nqPulse`, branch `main`,
  remote `origin` over HTTPS (Git Credential Manager holds the login). Commit/push only when the owner asks.
  `.gitignore` excludes `target/`, `frontend/node*`, the baked `static/`, `*.db`/`*.log`, and
  `.claude/settings.local.json`; the AccelPix key is never committed (env `NQPULSE_LIVE_APIKEY`).

- **JDK:** Java 25 (Temurin `jdk-25.0.3.9`). `JAVA_HOME` is already set permanently for the user to that JDK.
  The machine's default `java` is 17 — do NOT rely on it; a fresh terminal picks up JDK 25 via `JAVA_HOME`.
- **Build:** `mvn clean install` (or `.\mvnw.cmd clean package`). The Maven Wrapper pins Maven 3.9.16.
  The build also compiles the React/Vite frontend into `src/main/resources/static` via `frontend-maven-plugin`
  (downloads a local Node v24 LTS the first time — needs internet, takes a few minutes).
  **Gotcha when bumping `nodeVersion` in the pom:** the plugin extracts the new Node over the old
  `frontend/node/` tree and leaves npm's nested modules mixed → `npm install` dies with
  "Class extends value undefined is not a constructor". Fix: `rm -rf frontend/node` and rebuild.
- **Run:** `java -jar target\nqpulse.jar` (no args, no JVM flags — native access is baked into the jar manifest;
  the performance flags are applied by `JvmTuning`'s self-relaunch, Section 0.4).
  Default mode is **backtest**; web UI at **http://localhost:8080/backtest** (live mode serves it at
  **/live**). `ModeRouteController` redirects `/` and the other mode's path to the active mode's path, so the
  URL always states the mode; the page reads the mode off its path and shows it as a toolbar badge.
- **Mode switch (the ONLY launch param):** `--mode=live` or `--mode=backtest` (default backtest).
- **`spring-boot:run` does NOT rebuild the frontend** (plugin is bound to `generate-resources`, not the run goal).
  Use `mvn clean install` + `java -jar`, or for UI dev run `npm run dev` in `frontend/` (Vite :5173, proxies
  `/api` and `/ws` to :8080).
- Version is CalVer `2026.06`; fat jar is pinned to `nqpulse.jar`.

To run the app for the owner to test, start it (background) and confirm `GET http://localhost:8080/` is 200.
After editing frontend, you must **rebuild the jar and restart** (the running jar serves a baked-in `static/`,
and Windows locks the jar while running — stop the java process before `mvn package`).

---

## 3. Hard rules (also Idea Doc Sections 0 and 3.5)

1. **One slice at a time. Stop and wait.** Comprehension is the acceptance test.
2. **Coding ground rules:**
   - **Comments live above the method, never inside the body.** No inline `//` comments in method bodies.
   - **No `System.out`/`System.err`** — SLF4J loggers only.
   - **Every piece ships with a JUnit 5 test.** Plain unit tests by default (no Spring context). DB-touching
     tests seed a throwaway SQLite file via `@TempDir` — never touch the real `nifty.db`.
3. **Only two interfaces are sanctioned** (`TickProvider`, `SignalSink`) and they are introduced ONLY when a
   second implementation exists. Today **neither exists yet** — everything is concrete classes.
4. **Optimize only when measured. Keep it boring.** Plain JDBC (no JPA), plain Java.
5. Each new dependency must be justified by its slice and named in the Build Log.

---

## 4. Stack / config

- Java 25, Spring Boot 4.1.2 (bumped from 4.0.0 on 2026-10-25 together with sqlite-jdbc 3.53.4.0,
  frontend-maven-plugin 1.15.4, Node v24.22.1; all tests green, jar smoke-tested), Maven (wrapper). Spring Boot **owns the app lifecycle** (startup runners, typed
  `@ConfigurationProperties`, DI). Strategy/provider logic is plain Java that Spring wires and launches.
- DB: **SQLite** (`org.xerial:sqlite-jdbc`) via plain JDBC. Dev file: `D:/Softwares/sqlite/nifty.db`
  (~213 MB, table `candles`, 1,272,764 1-min NIFTY bars, 2011-01-03 → 2024-12-31).
- Web: `spring-boot-starter-web` + `-websocket` (STOMP). Frontend: React 19 + TypeScript 7 + Vite 8 + Lightweight
  Charts v5 + `@stomp/stompjs` 7.5 (frontend stack upgraded 2026-10-25; verified by a headless-Chrome replay
  screenshot showing candles, VWAP/bands and BUY/SELL markers). Live feed: `okhttp` + **Jackson 3**
  (`tools.jackson.databind`, the JSON library Boot 4 ships via `starter-web`; the explicit Jackson 2
  `jackson-databind` dependency was removed 2026-10-25 — do not re-add it).
- Config in `src/main/resources/application.properties`:
  - `nqpulse.backtest.db-path`, `nqpulse.backtest.symbol`
  - `nqpulse.live.base-url`, `nqpulse.live.api-key` (BLANK in repo — supply via env `NQPULSE_LIVE_APIKEY`),
    `nqpulse.live.symbols`, `nqpulse.live.http-timeout-ms` (no poll interval — AccelPix pushes),
    `nqpulse.live.{tf,literal,stop-loss-atr}` = the strategy setup live runs (15 / false=HHV / 1.0, same as
    the validated backtest)
  - `nqpulse.data.path` (app-owned market-data store, default `D:/nqpulse/data/nifty-fut.db`, prod via
    `NQPULSE_DATA_PATH`), `nqpulse.data.symbol` (`NIFTY-1`), `nqpulse.data.history-days` (first-backfill reach)
  - `spring.threads.virtual.enabled=true`, graceful shutdown.
- Prod config comes from the launcher's **environment variables**, never command-line args (except `--mode`).

---

## 5. Codebase map (every class)

### `com.nqpulse`
- `NqPulseApplication` — `@SpringBootApplication @ConfigurationPropertiesScan @EnableScheduling`. `main` calls
  `JvmTuning.relaunch(args)` first and exits with the child's code when a relaunch happened.
- `JvmTuning` — the Java-side way to apply JVM flags (Section 0.4): HotSpot flag check via
  `HotSpotDiagnosticMXBean`, child command built by the pure `command(java, vmArgs, classPath, sunJavaCommand,
  args, aotCache)` (jar launch → `-jar <jar>`, class-path launch → `-cp <cp> <main>`), `inheritIO`, shutdown hook
  gives the child 25 s to stop gracefully before `destroy()`.

### `dataprovider.backtest` (backtest data-in)
- `Bar` — record mirroring a `candles` row (symbol, windowStart/End millis, OHLC, volume, tickCount).
- `DbTickProvider` — plain-JDBC, forward-only streaming cursor over `candles` ordered by time; `next()` returns
  one `Bar` or null at end. The swappable backtest SEAM-1 source (concrete; no interface yet).
- `BacktestProperties` — `@ConfigurationProperties("nqpulse.backtest")` record (dbPath, symbol).

### `dataprovider.live` (live data-in, AccelPix — extracted from nqTicker)
- `Tick` — record of one traded tick (symbol, ltp, volume = THIS trade's qty, oi, receivedAtMillis = exchange
  trade time). The ohlc/bid/ask fields are legacy from the REST poll, left 0 by both the stream and the CSV.
  `TickBarAdapter` consumes only time/ltp/volume.
- `AccelpixTickProvider` — **PUSH stream (2026-10-25), replaced the 250ms REST poll.** ASP.NET Core SignalR
  (JSON protocol, records end in `0x1E`) over an OkHttp WebSocket — the same transport as the vendor's
  `pix-apidata` Python SDK. Sequence: `POST {base}/api/fda/apidata/stream/negotiate?negotiateVersion=1&api_token=K`
  → `connectionToken`; open WS `{base}/api/fda/apidata/stream?api_token=K&id=TOKEN`; send handshake
  `{"protocol":"json","version":1}`; invoke hub method `Ticks` with the symbol list; server pushes invocations
  with target `t` = `{ticker, price, qty, volume(cumulative), oi, time}` where `time` = seconds since
  1980-01-01 00:00 IST. One `Tick` per trade (`volume`=qty, time=exchange time). The `_t` subscribe snapshot is
  ignored (can be stale). Client ping every 15s; connector thread reconnects with bounded backoff
  (1s…30s) and re-subscribes. Still trust-all SSL. Blocking `next()` unchanged. Heartbeats
  `lastServerMessageMillis()` (transport; server keep-alives ~15s even off-hours) / `lastTickMillis()` (data).
  `invoke(method, args)` sends any hub invocation on the live socket and returns a future of its completion's
  `result` (used for history; fails fast when not connected, fails pending calls on socket loss);
  `awaitConnected`/`isConnected`/`poll(ms)`/`connections()` (handshakes completed so far; a consumer that
  sees it grow gap-fills). Protocol helpers are static + unit-tested; connect/subscribe/reconnect tested against a fake hub
  (`mockwebserver`, test scope). Verified live against the real hub on a closed-market day: handshake ok, subscribed.
- `LiveProperties` — `@ConfigurationProperties("nqpulse.live")` record (baseUrl, apiKey, symbols, httpTimeoutMs).
- `AccelpixHistoryClient` — AccelPix HISTORY over the LIVE stream socket (slice 1 of live, 2026-10-25): wraps
  `AccelpixTickProvider.invoke` (request/response on the one allowed connection; completion matched by
  `invocationId`, awaited with a 180 s bound). `intradayBars(from, to, resMinutes)` = hub `IEod` (1-min bars incl. today up to
  now; placeholder row outside the range dropped); `backTicks(fromIst)` = hub `TicksHistory` (second-level
  ticks, stream clock). Row shapes/depth/quirks are in Section 0.6 step 3. Fake-hub tested; real-hub probe
  `AccelpixHistoryProbeTest` is env-gated.

### `dataprovider.store` (the app-owned market-data store — live warm-up source)
- `MarketDataStore` — SQLite file at `nqpulse.data.path`, created with parents on first open (WAL). `candles`
  table = the historical DB's shape + `UNIQUE(symbol, window_start)`; `upsert(List<Bar>)` is one transaction
  and idempotent (re-backfills and forming→final bars just overwrite); `firstWindowStart`/`lastWindowStart`/
  `count`. `DbTickProvider` reads it unchanged. `ticks` table for tick-level history is a future additive step.
- `DataProperties` — `@ConfigurationProperties("nqpulse.data")` record (path, symbol, historyDays).

### `strategy.backtest`
- `BacktestReplay` — `@Component` (mode=backtest). **The decoupled engine+publisher** (see Section 6). Owns a
  `swingmaster.SwingSignalEngine`, drives the backtest, streams aggregated candles to the chart, exposes
  start/pause/resume/stop/setSpeed/setTimeframe + status. **Now wired to the REAL engine** (2026-06-14): per bar
  it converts `Bar`→`OhlcCandle` (`toCandle`), calls `engine.process()` then `engine.checkBarSignals()` (afl-bridge
  order), and maps `SignalType`→label (LONG_ENTRY=BUY, SHORT_ENTRY=SHORT, LONG_EXIT=SELL, SHORT_EXIT=COVER). The
  old placeholder `SwingMaster` (backtest) was DELETED. Verified: 300k-bar run → 4,622 real signals, all 4 types.
- `swingmaster.*` — the real Swing Master engine ported from afl-bridge (7 files, plain Java, untouched internals so
  AFL parity is preserved). See Section 8 for the file list and the one sanctioned `pct_hour` deviation.

### `strategy.live` (the breakout strategy, live side — slice 2, 2026-10-25; placeholder `SwingMaster` deleted)
- `LiveSessionCore` — plain, single-threaded, NO I/O: the `BreakoutTickReplay` pipeline (`TickBarAdapter` →
  `BreakoutEngine.process` per closed bar → `BreakoutPositionManager` re-armed → each tick matched) behind three
  calls: `warmUp(1-min Bar)`, `onTick(Tick)`, `onClock(nowMillis)`. **Clock-driven bar close** (flush once
  `now ≥ bucketEnd + 1.5s` grace; late ticks for a closed bucket dropped+counted); the 09:30 entry filter is
  re-evaluated per tick and the book re-armed when it flips, which makes clock-close trade-identical to the
  replay's close-on-next-tick (proven by `LiveSessionCoreTest`: 60 synthetic days, 31 trades, byte-identical).
  Ticks older than the newest fed are dropped (stitch overlap), same-second ticks kept. Emits `Signal`s from
  position transitions (FLAT→LONG=BUY, LONG→FLAT=SELL, LONG→SHORT=SELL+SHORT, …), keeps a `TradeLedger`,
  exposes `status()`/`forming()`/`lastBar()`/`lastFedMillis()` for the UI and the gap-fill. **Position is
  reconstructed from history (3a):** each warm-up 1-min bar is walked through `BarLevelReplay.walk` against the
  resting orders, so a restart resumes an open position (level-priced, counted in `reconstructedTrades`; no
  signals emitted for history).
- `LiveSession` — `@Component` `ApplicationRunner` (mode=live), runs the core on its own `live-session` thread:
  (1) open `AccelpixTickProvider` FIRST (ticks queue); (2) warm-up: store bars within `history-days` via
  `DbTickProvider` (read-only), then `AccelpixHistoryClient.intradayBars` for everything newer, COMPLETE
  minutes only; (3) stitch `backTicks` from the first un-fed minute (capped at today 00:00); (4) `goLive()`,
  then loop `step()`: `provider.poll(250ms)` → `onTick`, `onClock`; **reconnect gap-fill (3b):** when
  `provider.connections()` changed, drain the queue aside, `stitch` back-ticks from `core.lastFedMillis()`,
  then feed the drained ticks. Warm-up failure = session FAILED (logged, web app stays up). Exposes
  `provider()`/`lastProcessedMillis()`/`core()`; `status()` builds the UI's `LiveStatus` (state STARTING/
  WARMING/LIVE/FAILED). WARNs if < 25 days warm.
- `LivePublisher` — `@Component` (mode=live). The core's `Consumer<Update>` sink: O(1) queue add on the session
  thread; `@Scheduled` `flush()` every 250 ms drains → history (bounded 3000, closed bars + indicator points),
  increments on `/topic/candles` + `/topic/indicators` (live bars only), the latest forming bar, and the
  status. `snapshot()` for `LiveController`. Test ctor takes a `BiConsumer<String,Object>` sender.

### `execution` (signal-out, SEAM 2)
- `Signal` — record (timeMillis, symbol, type, price).
- `SignalListener` — `@Component`, the single concrete sink for BOTH modes (owner chose one listener, not one
  per mode). `onSignal(Signal)` just logs via a testable static `format()`. Future live-execution sink = sibling here.

### `monitor` (live-only)
- `LivenessMonitor` — `@Component` (mode=live), `@Scheduled` 10s; watches `LiveSession`; market close = 15:40
  (NSE F&O extension, 3-Aug-2026). Reads 3 heartbeats (provider
  lastServerMessage/lastTick, strategy lastProcessed) and reports STARTING / MARKET_CLOSED / HEALTHY /
  CONNECTION_DEAD (no server message for 45s = 3 missed keep-alives) / FEED_STALLED / STRATEGY_HUNG
  (market-hours + weekday guarded). Pure `evaluate()` is unit-tested. The WARN branch in `report()`
  is the hook for a FUTURE stall-notifier (explicitly NOT built — owner watches logs / restarts manually).

### `web`
- `WebSocketConfig` — STOMP `/ws` endpoint, simple broker `/topic`.
- `CandleUpdate` — record (time in epoch SECONDS, OHLC, nullable signal). The candle payload.
- `ChartUpdate` — record (boolean reset, List<CandleUpdate>). `reset=true` → client `setData`; `false` → incremental.
- `TimeframeAggregator` — static, pure. `floorToBucket` (anchored to 09:15 IST market open) + `aggregate(oneMin, tfMinutes)`.
  Unit-tested. The server-side 1m→5m/15m rollup.
- `ReplayController` — `@RestController` (mode=backtest) `/api/replay/{start,pause,resume,stop,speed,tf,status}`.
- `ModeRouteController` — `@Controller` (both modes). Serves the SPA at `/backtest` or `/live` per the `mode`
  property; `/` and the other mode's path 302 to the active one. Analysis modes fall back to `/backtest`.
- `LiveController` — `@RestController` (mode=live) `GET /api/live/snapshot` → `LiveSnapshot` (candles incl. the
  forming bar, indicator points, `LiveStatus`). `LiveStatus` = state/feed/position/levels/counters record pushed
  on `/topic/live/status`. `CandleUpdate` gained a nullable `position` (live only → position colouring) and
  `IndicatorBar` nullable `buyLevel`/`shortLevel` (live only → level lines); both keep their old constructors.

### `frontend/src` (React + TS + Vite; built into `static/`)
- `main.tsx` — bootstraps `<App/>`.
- `App.tsx` — single 42px toolbar (afl-bridge style: bold nqPulse·NIFTY·status pill badge on left; timeframe
  pills `#3949ab`, Bars input, Start/Pause/Stop, ms/bar number+slider, played/computed on right) + the chart.
- `CandleChart.tsx` — Lightweight Charts v5 (`chart.addSeries(CandlestickSeries|LineSeries, …)`; markers live
  in the `createSeriesMarkers` plugin held in `markersPluginRef`, since v5 removed `series.setMarkers`),
  imperative `setSeries`/`updateCandles`. afl-bridge candle style:
  **hollow white-up bodies with green (#26a69a) border/wick, solid red (#e53935) down**. IST axis + magnet
  crosshair. Markers keyed by time (BUY green ↑ below, SELL red ↓ above).
- `useReplayStream.ts` — one STOMP connection; forwards `/topic/candles` (ChartMessage) and `/topic/replay/status`.
- `mode.ts` — `MODE` read off the path (`/live` → live, else backtest); sets the tab title. `App.tsx` renders
  `LiveApp` or the backtest toolbar accordingly (its style map `S` is exported and shared).
- `LiveApp.tsx` + `useLiveStream.ts` — the live page: on every STOMP (re)connect fetch `/api/live/snapshot`
  (setSeries/setIndicators), then follow `/topic/candles`, `/topic/indicators`, `/topic/live/status`. No controls.
- `types.ts` — `CandleUpdate`, `ChartMessage`, `ReplayStatus {state, played, computed, delayMs, tf}`.

---

## 6. UI architecture — the backtest replay (this is the subtle part)

**Decoupled engine + publisher (producer/consumer), so compute is never gated by the screen** (owner's hard
requirement). In `BacktestReplay`:

- **Engine thread (`compute()`, "backtest-engine"):** pulls every bar via `DbTickProvider`, runs `SwingMaster`,
  writes each result `CandleUpdate` into a pre-sized `buffer[maxBars]`, increments a volatile `produced`. **No
  sleep, no WebSocket.** Runs at full CPU speed; the full 1.27M-bar backtest finishes in ~4 seconds. Sets
  `computeDone`. This is "the backend has no delay in calc."
- **Publisher (`publishTick()`, `@Scheduled` every 50ms):** reveals buffered candles to the chart at the **UI
  playback speed** (`delayMs`), aggregates them server-side into the selected timeframe (`TimeframeAggregator`),
  and sends bounded `ChartUpdate`s. It trails the engine and never blocks it.
  - Pacing uses a **rate accumulator** with a hard cap: `revealBudget += 50/delayMs` per tick, capped at
    `MAX_REVEAL_PER_TICK=2` (≈40 candles/sec max — can never flood the browser). `delayMs<=0` jumps to the end.
  - Single-writer lock-free buffer: engine writes `buffer[produced]` then volatile `produced++`; publisher reads
    `produced` then those slots. Aggregation/forming-bucket state guarded by `pubLock`.
- **On finish / timeframe switch:** the publisher sends the **complete aggregated series** as one `reset` (capped
  at `SERIES_CAP=30000`), so the chart's final/authoritative view is the full correct data. 15m of 14 years ≈
  ~5,600 candles, 5m ≈ 17k (sent in full); only 1m at full scale is downsampled.
- **Status** carries `played` (playhead) and `computed` (engine) so the UI shows the engine racing ahead.

**WebSocket topics:** `/topic/candles` (ChartUpdate), `/topic/replay/status` (ReplayStatus).
**REST:** `POST /api/replay/start?delayMs=&maxBars=&tf=`, `/pause`, `/resume`, `/stop`, `/speed?delayMs=`,
`/tf?tf=`, `GET /status`. Clamps: delayMs [0,2000], maxBars [1,2_000_000], tf ∈ {1,5,15}.

**Speed control semantics (current):** `delayMs=0` = instant (show full computed series). `delayMs>0` = animate
at ≈ min(1000/delayMs, 40) candles/sec. The slider is UI playback only — it NEVER slows the engine.

---

## 7. Slice status (see Idea Doc Section 8 for the authoritative table)

- **Slice 0 — skeleton:** ✅ done (Maven wrapper, Java 25, Boot 4, CalVer, virtual threads, `java -jar` clean).
- **Slice 1 — types/interfaces:** `Bar`, `Tick`, `Signal` exist. The `TickProvider`/`SignalSink` interfaces are
  deferred (only one impl each).
- **Slice 2 — DbTickProvider:** ✅ done.
- **Slice 3 — sink:** ✅ done as `execution.SignalListener` (one sink, both modes).
- **Slice 4 — strategy:** ◑ **backtest now runs the REAL engine.** `BacktestReplay` drives the ported
  `swingmaster.SwingSignalEngine` (faithful afl-bridge port: hourly/15-min aggregation, Wilder ATR(14)/ATR(145),
  VWAP, LinearReg, PercentRank, Flip/ExRem/ValueWhen, 4-stage signals, stops, circuit-breaker handling). Backtest
  placeholder deleted. **Still TODO:** map `Bar`→`OhlcCandle` is a per-bar adapter (works, but allocates an
  `OhlcCandle` per bar — fine for now); **live mode still uses the placeholder `strategy.live.SwingMaster`** (wire
  the engine into live later); validate the port against the afl-bridge reference log; decide on the `pct_hour` stub.
- **Slice 5 — UI + speed:** ◑ working, in active iteration. Web+STOMP, server-side aggregation, decoupled
  engine/publisher with playback control, afl-bridge styling. **This session ended mid-polish of the UI.**
- **Slice 6 — live:** ◑ the real strategy now runs live (`LiveSession`/`LiveSessionCore`, see Section 0.6
  step 3 for the 4-slice plan: 1 ✅ history+store, 2 ✅ session, 3 ✅ reconstruction+gap-fill, 4 ✅ live UI).
  `LiveApiSink` not built. Not yet run on a trading day.

**Tests:** 203 JUnit tests, all green (4 skipped = the env-gated real-hub probe). Run
`./mvnw test -Dskip.installnodenpm=true -Dskip.npm=true`.

---

## 8. Known limitations / likely next steps

- **Backtest only replays from the very start (2011-01-03).** No start-date / "go-to-date" picker yet
  (afl-bridge has `GoToDate` + `useHistoricalCandles` to copy). This is the most-requested natural next add.
- **1m timeframe over the full history is downsampled** (1.27M candles is unreadable/heavy); 5m/15m are exact.
- **Candles are colored by up/down**, not by strategy position. afl-bridge colors by `iBuyPos` (long=white/green,
  short=red) from its real engine. Switch to position-based coloring once the real engine provides per-bar position.
- **Strategy logic is a placeholder** and **duplicated** across backtest/live. The big upcoming work is porting
  the real Swing Master engine from afl-bridge (`src/main/java/com/trading/nifty/signal/SwingSignalEngine.java`,
  ~1087 lines) — read afl-bridge's CLAUDE.md first; it documents every AFL construct and the parity fixes.
  - **The engine is a faithful, construct-for-construct port of `swing_master.afl` plus parity scaffolding
    (float32 ATR/LR/PercentRank, `:14`-aligned hourly windows, circuit-breaker gaps, 15:28/15:29/15:30 tail
    rewind, AFL null semantics). Owner's decision: port it to match the AFL EXACTLY.**
  - **⚠️ The ONE sanctioned deviation to preserve and ANNOTATE in the ported code:** the 15-min
    `Highest(4)/Lowest(4) → pct_hour` block is stubbed (`SwingSignalEngine.java:893-899`, `pctHour≡0`), so the
    envelope is always Tier 1 (`±atrIntraday +5/-20`) and `flag≡1`. This matches the reference log, NOT the AFL
    source. When porting, leave a loud comment at the `pctHour` site noting this is a deliberate stub.
  - **DONE — files COPIED in (2026-06-14), NOT yet wired:** `com.nqpulse.strategy.backtest.swingmaster` now holds
    the 7-file closure: `SwingSignalEngine` (with `@Service` + Spring import stripped → plain class, no-arg ctor
    uses `StrategyParams.DEFAULT`), `IndicatorUtils` (float32 LR + PercentRank), `StrategyParams`, `SignalType`,
    `SwingBarResult`, `SwingBarLogEntry`, and `OhlcCandle`. All flattened into the single `swingmaster` package
    (afl-bridge's signal/indicator/backtest/model packages all repointed). `OhlcCandle` was copied (engine input
    type) — **still to be mapped to nqPulse's `Bar`**. Compiles clean (2 harmless unused-field warnings from
    afl-bridge: `lrScratch`, `hBarIdx`). The two AFL reference files are in `src/main/resources/strategy/`
    (`swing_master.afl` = ground truth, `printVariableLogs` = instrumented logger). **Next: wire it in (replace the
    placeholder `SwingMaster.process()` path), map `Bar`→`OhlcCandle`, and migrate/validate piece by piece per the
    order in the §"piece-by-piece migration" notes.** `LinearRegressionCalculator`/`RollingCandleBuffer` are NOT
    used by the engine and were not copied.
  - **The engine is a 1-MINUTE base-timeframe strategy.** It MUST be fed 1-min bars; it derives hourly (PRBATR)
    and 15-min (H4/L4) internally from the 1-min stream. Do NOT feed it 15-min bars. UI timeframe (1/5/15) is
    DISPLAY-ONLY (server aggregates for the chart); the engine always computes on 1-min and signals land on the
    1-min bar they occur in (shown on whatever TF candle that bar falls into).
- **TEMP trades panel — DELETED (2026-06-24).** The throwaway `com.nqpulse.tradepanel` package + `TradePanel.tsx`
  were removed; `BacktestReplay` no longer has the `tradeFeed` wiring.
- **Live mode UI** (chart fed by live ticks, forming-bar updates) not built (Slice 5d).
- **Stall notifier** (the LivenessMonitor WARN hook) is a parked future project — owner watches logs for now.
- **`LiveApiSink`** (signals → broker) is out of scope until the owner reaches it.
- Memory note: full-history backtest holds up to ~1.27M `CandleUpdate` in the engine buffer (~100MB) — fine on a
  dev box, but if it ever matters, a rolling window or smaller default `maxBars` is the lever.

---

## 9. Owner working style (important)

- The owner stays the author/reviewer; the AI is a fast pair of hands + tutor. **Explain every piece; stop after
  each slice.** The owner has iterated heavily on the UI feel — they care about responsiveness and that the
  *engine* is never throttled by the *screen*.
- Decisions are recorded honestly in the Idea Doc Build Log even when they deviate from a principle (e.g.,
  duplicated strategy logic, one sink for both modes, Spring-lifecycle orchestration vs the doc's original
  "plain main"). When you deviate, record it; don't silently rewrite a principle.

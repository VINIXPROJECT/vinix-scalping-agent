# Pre-trade audit gate

Every candidate the autonomous agent finds is audited before `paper.candidate()` is created.
Each check returns PASS, WARN or BLOCK with a reason. One BLOCK means no recommendation.
WARNs are shown with the recommendation. If a check crashes, it counts as BLOCK (fail closed).

Coverage: NSE options on NIFTY, BANKNIFTY, other NSE indices and all F&O stocks, plus BSE index
options (SENSEX, BANKEX) from the Upstox BSE instrument master.

## The checks

| Category | Check | BLOCK when | WARN when |
|---|---|---|---|
| DATA | live-tick, spread | no fresh tick, invalid quote, spread > 2% | spread > 1% |
| DATA | option-candles, underlying-candles | no candles today, last candle > 180 s old, warming up, > 10 missing minutes (underlying) | > 3 missing minutes |
| HISTORY | daily-trend | | trade is against the underlying's daily SMA5/SMA20 trend |
| HISTORY | previous-day-levels | | CE just under previous-day high, PE just above previous-day low |
| HISTORY | setup-backtest | negative expectancy after costs on this contract's last ~8 sessions of 1-minute candles | fewer than 8 trades (no evidence), win rate < 30% |
| LIVE | underlying-5m | underlying 5-minute EMA9/EMA20 trend is opposite to the option | trend neutral |
| LIVE | underlying-15m | | 15-minute trend opposite |
| LIVE | underlying-vwap, relative-volume (stocks) | | wrong side of VWAP, weak volume |
| LIVE | option-vwap | | premium below its own VWAP |
| LIVE | session | outside 09:15-15:30, after 15:15 | after 15:00, before 09:30 |
| EVENTS | expiry | expired | expiry day |
| EVENTS | calendar (events.csv) | event today with BLOCK severity (results default to BLOCK) | event within 2 days |
| EVENTS | fno-ban (stocks) | stock in NSE F&O ban | ban list could not be fetched |
| EVENTS | fundamentals (stocks) | auditor opinion not clean, auditor resigned, pledge >= 50% | no data on file, loss-making quarter, profit down >= 50% YoY, pledge >= 25%, auditor changed, data > 150 days old |
| EVENTS | india-vix | VIX up >= 15% on the day | VIX up >= 6% or above 22 |
| RISK | position-size | cannot fund one lot | |
| RISK | broker-funds | Upstox available margin is below the trade's value | funds not checked yet; spread advice (check margin yourself) |
| RISK | costs | costs + slippage + spread > 35% of target gain, or net reward:risk < 1.2 | > 20% or < 1.5 |
| RISK | expected-move | target needs > 5x the underlying's average 5-minute range (uses live delta) | > 2.5x |
| RISK | exit-depth | best bid quantity below one lot | below order size |

All thresholds are in `application.yml` under `audit:`.

## The exact plan

An approved candidate carries a plan, for example:

`BUY 75 (1 lot x 75) NIFTY 26000 CE, LIMIT 110.10 (do not chase above it); STOP-LOSS 104.60; TARGET 121.11; gross risk INR 413, gross reward INR 826; time stop 11:30 IST; exit early if NIFTY closes a 5-minute candle below 26085.40 (5-min EMA20)`

It is in the candidate's `reason`, in the Telegram alert, and in the input to the AI explainer.

## Reference data: pulled automatically from NSE

`NseReferenceFetcher` pulls this from the NSE website about a minute after startup and again after 07:30 and 19:30 IST,
and writes it to `data/auto/events.csv` and `data/auto/fundamentals.csv`:

| Data | NSE source | Used by |
|---|---|---|
| Trading holidays | `/api/holiday-master?type=trading` | calendar (BLOCK on the day, WARN 2 days before) |
| Results dates of F&O stocks | `/api/event-calendar`, `/api/corporate-board-meetings` | calendar (BLOCK on the day) |
| Promoter pledge % | `/api/corporate-pledgedata` | fundamentals |
| Latest quarterly profit, previous quarter, YoY % | `/api/results-comparision?symbol=` (one call per F&O stock) | fundamentals |
| Statutory auditor resigned / changed | `/api/corporate-announcements` (last 120 days) | fundamentals |
| F&O ban list | `fo_secban.csv` (daily) | fno-ban |

Not pulled: the auditor's opinion (qualified/adverse sits inside filed audit reports), RBI policy dates and the Budget date.
Add those to `data/events.csv` and `data/fundamentals.csv` by hand. Rows there override the generated files.

These are NSE website endpoints, not an official API. NSE can change or block them without notice, and NSE's website terms
restrict automated access. If a source fails or its format changes, it is skipped and shown as FAILED/EMPTY in
`GET /api/v1/audit/reference`; the affected checks then WARN ("no data on file"), they never PASS on missing data.
Check that report after the first run and compare a few values with the NSE website. Set `audit.nse.enabled: false` to turn it off.

## Endpoints

- `GET /api/v1/audit/reference`: what the NSE fetcher pulled per source, with failures.
- `POST /api/v1/audit/reference/refresh`: pull now (runs in the background for a few minutes).

- `GET /api/v1/audit`: latest reports (newest first) and data-loading status.
- `GET /api/v1/audit/evaluate?instrument=NSE_FO|12345`: audit one contract on demand (needs a live subscription for the tick checks).

Every report is written to the H2 table `agent_events` with kind `PRE_TRADE_AUDIT`.
Approved reports are always written; if that write fails, no candidate is created.

## Limits

- The backtest covers about 8 sessions of one contract's history. That is a sanity check, not proof of an edge.
- Charges in `audit.cost` are Dec 2026 NSE/Upstox rates. BSE charges differ slightly; check your contract notes.
- No exchange holiday calendar yet: add holidays to `events.csv` with severity BLOCK.

## Share buys (scalp mode)

The same checks run when the scalp buys a stock's shares, with these differences: the stock is both the instrument and the
underlying (delta 1, lot 1); **expiry** passes ("no expiry", closed by the square-off); being in the **F&O ban** is a WARN, not a
BLOCK, because buying shares is still allowed; the option-premium VWAP check is skipped; and **costs** use intraday share charges
(Upstox, Dec 2026: brokerage INR 20 or 0.05% per order, STT 0.025% on sell, NSE 0.00325%, SEBI INR 10/crore, stamp 0.003% on buy, GST 18%).

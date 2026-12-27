# How recommendations are made

## Choosing the strategy

The **Strategy** tab has a switch with six modes; one is active at a time and the choice is remembered after a restart.

| Mode | What you get | Orders |
|---|---|---|
| Auto: best tested | Each index traded only with the rule the strategy finder approved; none approved = no suggestions | You approve, the app orders (NSE) |
| Scalp: calls and shares | Buy-only 1-minute scalps: an index call, or a stock's shares (or call) | You approve, the app orders (NSE options and shares) |
| Opening-range breakout | Buy one option when the underlying breaks its opening range | You approve, the app orders (NSE only) |
| Debit spread (advice) | Same signal as a bull call or bear put spread | None: you place both legs in Upstox |
| Credit spread (advice) | Same signal as a bull put or bear call spread | None: you place both legs in Upstox |
| Premium momentum (old) | The original EMA/RSI rule on the option premium | You approve, the app orders |

Spread ideas show both legs with limit prices, net debit or credit, max profit, max loss and breakeven. They stay on screen
for 5 minutes, and the forward test follows both legs to the underlying stop, target or time stop, in rupees after charges on both legs.
A credit spread needs margin for the sold leg: check it in Upstox before placing.

## AI trader

The AI (OpenAI) judges rule signals and proposes its own trades. AI decisions cannot be history-tested honestly (the model
has read about past markets), so they are proven forward: in Shadow mode its choices are followed by the no-money forward
test, and Live mode lets each part place real orders only after 20+ profitable shadow trades (for judging: its picks must
also beat what it skipped). See the README for details.

## Strategy finder and "Auto: best tested"

No rule wins every trade; a good one wins 40-60% of the time and makes money because winners are larger than losers.
The finder looks for such a rule per underlying without fooling itself.

**What it tests:** NIFTY, BANKNIFTY, SENSEX and 15 liquid F&O stocks (`strategy.finder.stocks` in application.yml:
RELIANCE, HDFCBANK, ICICIBANK, SBIN, INFY, TCS, AXISBANK, KOTAKBANK, BHARTIARTL, LT, ITC, BAJFINANCE, MARUTI, M&M,
SUNPHARMA). Stock options are tested with double slippage because their spreads are wider.

**74 rule versions per underlying, after charges:**

| Rule type | Versions | Direction |
|---|---|---|
| Scalp (1-minute breakout above VWAP) | 48: 5 or 10-minute breakout, target 1.5/2/2.5x, out in 15/30 min, 5-minute trend filter on/off, 11:30-13:30 pause on/off | Calls |
| Opening-range breakout | 12: target 1.5/2/3x, out in 60/120 min, buffer 0.10/0.25 | Calls or puts |
| VWAP pullback (trend, pullback to VWAP, turn) | 4: target 1.5/2x, out in 30/60 min | Calls or puts |
| Previous-day high/low break (first 5-minute close beyond) | 6: target 1.5/2/3x, out in 60/120 min | Calls or puts |
| Gap reversal (gap of 0.4%+ fails through the opening range, aims at yesterday's close) | 4: target 1.5/2x, out in 60/120 min | Calls or puts |

**How one is approved:**
1. The days are split: the **older two thirds train**, the **newest third is unseen**.
2. One version is picked on the training days only: 25+ trades, positive per trade, profit factor 1.20+, ranked by average R x
   square root of trades.
3. It is **approved** only if, on the unseen days, it has 15+ trades, is positive per trade with profit factor 1.15+, **and** the
   newest month on its own (last 21 sessions) is positive with 3+ trades. If the training pick fails, nothing is approved for that
   underlying: no second tries on the unseen data.

It runs by itself in the background once a day after login (no click needed; about 10-30 minutes for all 18 underlyings);
**Find the best strategy** only forces an extra run. In **Auto** mode the agent trades each underlying only with its approved
rule; approved stocks have their option chains streamed with priority. No approval = no suggestions there.
Even an approved rule can lose in future months: keep the risk per trade small and watch the forward test.

## Scalp mode: calls and shares, buy only

For short-term profit on up-moves. It never buys puts and never sells short.

1. **Signal (1-minute candles of the index or stock), 09:25-14:45.** A completed candle closes above the high of the previous
   5 minutes (fresh: the candle before had not), above VWAP but not more than 3x the normal 1-minute range above it, with EMA9
   above EMA21. For stocks the candle's volume must be at least 1.5x average (indices have no volume).
2. **What to buy.** Indices: the call nearest delta 0.5 within 0.45-0.65. Stocks (`stock-instrument: auto`): a call if one lot
   fits your risk, otherwise the shares, bought intraday.
3. **Exits.** Stop below the 5-minute base, target 1.5x the risk, closed after 15 minutes at the latest, all on the stock or index
   price. For shares the stop and target are the share price levels themselves.
4. **Size.** Shares = risk available / (price - stop), never more than your risk capital (no leverage is assumed).
5. **Proof.** The history test replays this rule every minute (up to 3 trades per underlying per day) and the forward test labels
   results "Scalp call" or "Scalp shares". The scalp's tests are kept separately from the breakout's.

**Costs matter more for shares.** With INR 5,000 a share scalp's 1.5x target is often only INR 15-30, and charges plus slippage
take most of it, so the audit's cost check will block many share scalps until the position is larger. Index calls are the
practical scalp at small capital.

## The setup: opening-range breakout on the underlying

1. **Direction comes from the underlying** (NIFTY, BANKNIFTY, SENSEX, plus up to 7 of the most active F&O stocks), never from the option premium.
2. **Opening range** = high and low of 09:15-09:30.
3. **Signal** when a completed 5-minute candle closes beyond the range (plus a small buffer) for the first time, in line with the 5-minute trend.
   Skipped when the range is unusually narrow or wide for that underlying, after 14:30, or when price has already run away.
4. **Option**: nearest expiry that is not today, delta 0.40-0.60, spread at most 1%, open interest present.
5. **Exits on the underlying**: stop at the breakout candle's opposite end (0.5-2x the normal 5-minute range), target 2x the risk,
   time stop after 60 minutes, square-off 15:15. Upstox also holds a backup stop-loss order on the option premium.
6. **Size** from the real stop distance, within your risk per trade and capital.
7. **Audit**: every pre-trade check still applies, and the history test for that underlying becomes the `HISTORY/setup-backtest` check
   (loses money = BLOCK, fewer than 30 trades = WARN).

All settings are under `strategy:` in `application.yml`. Set `strategy.mode: momentum` to go back to the old premium rule.

## Proving it

- **History test** (Strategy tab): the same code replays months of 1-minute underlying candles (Upstox has data from January 2022).
  Results are in R (1R = risk to the stop) after charges, split by trend vs range day, direction, earlier vs most recent days, and month.
  Index underlyings are tested automatically each day after login; a stock is tested the first time it signals.
  Not modelled: option time decay and implied volatility, and the audit's event/VIX/ban checks.
- **Forward test without money** (Strategy tab): every recommendation is followed on live prices to its stop, target or time stop,
  whether you approve it or not. Judge the strategy on at least 50 of these before trading it live.

## Live orders

When you approve, `ExecutionLedger` now uses the trade's own levels: the backup stop-loss order at the plan's premium stop,
and it exits as soon as the underlying reaches the stop or target, or at the time stop. Older trades without a plan keep the
original 95% / 110% rule. Live orders are still only accepted for NSE contracts; SENSEX options are recommended but not ordered.

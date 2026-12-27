# VINIX: AI-powered algorithmic trading for NSE and BSE

A Spring Boot app that watches NIFTY, BANKNIFTY, SENSEX and the most active F&O stocks through Upstox, finds trade
setups, audits each one, and shows you an exact plan. **You approve every order.** Spread ideas are advice only.

It is a research and decision tool, not a guarantee of profit. Most individual F&O traders lose money; prove a strategy
with the history test and the no-money forward test before trading it.

## Run it

Requirements: Java 21, Maven, an Upstox developer app (client id, secret, redirect URI).

1. Copy `.env.example` to `.env` (or set the variables in IntelliJ's run configuration) and fill in the Upstox values.
2. Start: `mvn spring-boot:run` from this folder, or run `ScalpingAgentApplication` in IntelliJ. Docker: `docker compose up --build`.
3. Open `http://localhost:8080` (the app only listens on 127.0.0.1).
4. Follow the three setup steps on the page: log in to Upstox, connect the market feed, start the agent.

Tests: `mvn test`.

## Settings

| Variable | Default | Meaning |
|---|---|---|
| `UPSTOX_CLIENT_ID`, `UPSTOX_CLIENT_SECRET`, `UPSTOX_REDIRECT_URI` | | Upstox app credentials; redirect `http://localhost:8080/api/v1/auth/upstox/callback` |
| `MARKETAI_CAPITAL` | 5000 | Risk capital used for sizing (keep it at or below what is in Upstox) |
| `MARKETAI_RISK` | 250 | Maximum loss per trade, INR |
| `MARKETAI_DAILY_LOSS` | 2000 | Daily loss limit, INR (realised loss plus loss on open positions) |
| `MARKETAI_DAILY_TRADES` | 5 | Live buy orders per day |
| `MARKETAI_LIVE_EXECUTION` | false | Allow the Approve button to place real Upstox orders |
| `MARKETAI_ELIGIBILITY_CONFIRMED` | false | With the one above: live orders on at startup. Otherwise use the Broker tab switch |
| `WHATSAPP_PHONE`, `CALLMEBOT_APIKEY` | | Optional WhatsApp alerts through CallMeBot (free). Phone with country code, digits only, e.g. 919876543210 |
| `TWILIO_SID`, `TWILIO_TOKEN`, `WHATSAPP_PHONE`, `TWILIO_FROM` | | WhatsApp alerts through Twilio instead (`TWILIO_FROM` defaults to the sandbox number). `WHATSAPP_PROVIDER` = AUTO, CALLMEBOT, TWILIO or OFF |
| `MARKETAI_PIN` | (none) | Dashboard PIN, 6 or more characters. With it, every page and API call needs a login. Without it, only this computer can open the dashboard |
| `MARKETAI_SESSION_HOURS` | 12 | How long a PIN login lasts |
| `TELEGRAM_BOT_TOKEN`, `TELEGRAM_CHAT_ID` | | Telegram alerts (recommended). Token from @BotFather, your ID from @userinfobot; send your bot "hi" first |
| `OPENAI_API_KEY`, `OPENAI_MODEL`, `OLLAMA_BASE_URL`, `OLLAMA_MODEL` | | Optional AI explanations and research |
| `AI_ANALYSIS_PROVIDER`, `AI_RESEARCH_PROVIDER` | AUTO | Who writes the short explanations: `CLAUDE`, `OPENAI`, `OLLAMA`, or `AUTO` (Claude when `ANTHROPIC_API_KEY` is set). Remove an old `OLLAMA` value in IntelliJ or it stays on Ollama |
| `ANTHROPIC_ANALYSIS_MODEL` | claude-sonnet-5-5 | Model for those explanations (the AI trader uses `ANTHROPIC_MODEL`) |
| `SERVER_PORT` | 8080 | Port |

Strategy and audit thresholds are in `src/main/resources/application.yml` under `strategy:` and `audit:`.

## How a recommendation is made

1. **Scan (every 5 s).** The feed always watches the index option chains and rotates through active stock underlyings.
2. **Signal on the underlying.** Auto mode: each index uses the rule the strategy finder approved (profitable on training
   months and on unseen months); none approved = no suggestion. Scalp mode: a fresh 1-minute breakout above VWAP in an uptrend (buy only; calls and shares).
   Opening-range breakout: a completed 5-minute candle closes beyond the 09:15-09:30 range,
   in line with the 5-minute trend. See [STRATEGY.md](STRATEGY.md).
3. **Option or spread.** Breakout mode buys the option nearest delta 0.5 (0.40-0.60), not expiring today. Spread modes build a
   debit or credit spread from the same signal.
4. **Plan.** Stop and target on the underlying (target 2x the risk; scalps 1.5x), 60-minute time stop (scalps 15 minutes),
   size from the real stop distance. Shares are bought intraday (product I) and closed the same day.
5. **Pre-trade audit.** About 25 checks across data quality, history, live market, events and company data, and risk, including
   Upstox funds. One BLOCK means no recommendation. See [AUDIT_GATE.md](AUDIT_GATE.md).
6. **You decide** within 60 seconds. Approve sends a limit buy; the app then places a stop-loss order at Upstox and exits on the
   underlying levels, target, time stop or at 15:20. NSE options and NSE shares can be ordered by the app; SENSEX/BSE contracts are recommended but must be ordered by you.

## AI trader (Claude or OpenAI)

Strategy tab, **AI trader** panel.
- **Claude (recommended, most capable):** set `ANTHROPIC_API_KEY` (from the Anthropic console; a Claude chat subscription is
  separate). Model `ANTHROPIC_MODEL`, default `claude-opus-5-5`; cheaper: `claude-sonnet-5-5`, `claude-haiku-5-5`.
- **OpenAI:** set `OPENAI_API_KEY` (model `OPENAI_MODEL`, default gpt-4.1-mini).
- With both keys, Claude is used; force one with `AI_TRADER_PROVIDER=CLAUDE` or `OPENAI`.
- **Memory:** every request includes the AI's own last 15 closed trades (kind, direction, result, R, rupees), so it can learn
  from what worked and what lost.
- **Judge:** every rule signal that passes the audit is sent to the AI, which answers TAKE or SKIP, a size (25-100%) and may
  tighten (never widen) the stop or target.
- **Own ideas:** every 10 minutes from 09:30 to 14:30 the AI reads a snapshot of the watched underlyings and may propose up to
  2 trades. Each idea is checked in code (stop/target on the right side, reward at least 1.5x risk, risk 0.3-3x the normal
  5-minute range, time limit 15-120 minutes), then goes through option selection, sizing and the full audit.
- **Modes:** Off; **Shadow** (default when a key is set: decisions are only followed by the no-money forward test, labelled
  "AI took", "AI skipped" and "AI idea"); **Live** (type LIVE): the app places real orders on the AI's decisions without your
  click, but each part only after its own shadow record is proven (20+ closed trades, profitable after charges, and for
  judging its picks beat the signals it skipped). After a restart the AI is back in Shadow.
- The AI can never override the audit, the risk limits, the daily loss limit or the live-orders switch. Every decision is
  logged with its reason; live orders are announced on Telegram.

## Context agent (shadow only)

Strategy tab, **Context agent** panel. A second AI that runs before the rules. Every 30 minutes (`AI_CONTEXT_MINUTES`,
minimum 10) from 09:20 to 14:30, while the agent runs, it labels each watched underlying **Go**, **Caution** or **Skip** and
gives a lean (up, down, neutral) with a short reason. It sees candles, gap, VWAP, trend, the F&O ban list and your event file;
it has no news feed.
- **It never blocks or changes anything.** Labels are recorded only.
- Every closed rule signal is matched to the label that was current when it appeared (the latest label up to 3 hours old).
  The panel shows signals, win rate and R per signal by label, and by signal direction against the lean.
- The panel says whether Skip days really did worse than Go days, but only after 30 labelled signals and at least 10 on
  both Go and Skip. Using the labels as a filter is a separate decision for later, and needs that evidence.
- It needs the AI key and the AI trader not Off. Its own checkbox turns just this agent off. It adds roughly 11 requests a
  trading day, counted in the AI trader's calls and tokens.
- Endpoint: `GET /api/v1/context`, `POST /api/v1/context/switch?on=`.

## Stock picker agent (shadow only)

A third AI agent, next to the context agent. Every `ai.picker.minutes` (default 60, 09:25-14:00, while the agent runs) it looks at the same snapshot of every watched index and F&O stock and ranks up to five that look best to focus on, each with a direction and a short reason. It sees candles, gap, trend, the F&O ban list and your event file, not news. Banned stocks and unknown names are dropped.

- It is **shadow only**: the scanner still looks at everything, and nothing is blocked or changed. When a suggestion (any rule, scalp, finder rule, option or share) is on a picked stock, its text and Telegram alert get a "Picker: #n pick, leans up/down" note.
- Each rule signal the forward test closes is matched to the list that was current when it appeared. The Strategy tab shows whether signals on picked stocks in the picked direction did better than the others. It needs 40 matched signals and 15 in each group before it gives a reading.
- Needs the AI key and the AI trader not Off. Own switch on the Strategy tab; endpoints `GET /api/v1/picker` and `POST /api/v1/picker/switch?on=`.

## Losing-streak pause

If the last 3 closed app trades in a row all lost money, new suggestions and orders stop for the rest of that day and the next trading day, and resume at 09:15 on the day after. Example: three losses by Monday afternoon mean off until Wednesday 09:15. Weekends are skipped; exchange holidays are not known to the app, so a holiday counts as a trading day.

- While the app is off, an AI agent writes a post-mortem: for each trade, why it lost (bad luck or an avoidable mistake, from the plan, the reasons it was suggested, the context label, the picker rank and the underlying's 5-minute candles), what the three have in common, and up to three changes to consider. It needs the AI key; it tries every 5 minutes up to 6 times. Without a key the pause still applies and the dashboard shows plain facts (same stock, same direction, how each trade closed).
- You get a Telegram message when the pause starts and when the analysis is ready. The Safety section of the dashboard shows the three trades, the facts, the AI review and the resume time. An alert after a pause started is information only; nothing is ordered.
- Only trades that close after this feature was first started count, and after a pause only trades closed after it ended. A break-even trade counts as not a loss. The pause is saved, so a restart does not lift it.
- Settings: `MARKETAI_LOSS_STREAK_TRADES` (default 3, 0 turns it off) and `MARKETAI_LOSS_STREAK_OFF_DAYS` (default 1 full trading day after the loss day). Pending suggestions cannot be approved while paused. The AI trader's own live ideas also stop; its shadow ideas keep being recorded.

### Pause-day study

While trading is off, the AI also works on how to be profitable. After the review of the losing trades, it writes a study once, and refreshes it once in the last 45 minutes before trading resumes. It reads past rule-signal results grouped by rule, underlying, direction and hour of day (groups under 3 signals are left out), a daily-candle summary for each watched underlying (change, range, EMA 9/20/50 and trend, RSI 14, ATR, gaps), India VIX (level, change, percentile, regime), the list of rules and checks the project runs, rule status, events and the ban list, and the context and picker evidence. The result is a market view, stocks to focus on, things to avoid, rule ideas to test and a plan for the next session. It shows in the Losing-streak section of the Safety panel and goes to Telegram.

The study is research only. It never changes a rule, limit or setting. For 5 days after trading resumes, the AI judge gets the plan as extra context, and the rule and the audit still decide. The "What past signals show" table is also shown when there is no pause.

### AI pilot and real orders (locked until proven)

The pilot stays on paper by default. With live orders on, it makes no decisions and suggestions wait for you. To let it act with real money for ONE day, the Safety panel shows a checklist under the pilot and an "Arm live for today" box:

- All of these must be met: the live-orders switch is on, the AI trader is in Live mode, the AI judge has a proven shadow record (profitable over at least 20 trades, the same gate as before), and today is not paused by the loss stop or a losing streak.
- Then type LIVE. Arming lasts until the end of the day and is cleared by a restart. A Telegram message confirms it.
- Armed, the AI judge decides every suggestion (and its own ideas, if that part also has a proven record) and real orders are placed through the normal path: the risk limit, daily loss stop, losing-streak pause, rule guard and the pre-trade audit all still apply. The pilot also resumes its morning strategy pick and evening report.
- Disarm any time with "Disarm live now". Arming never relaxes a gate: with no proven record, the button refuses and says which check is missing.

## Focus: index calls or stocks (one at a time)

Strategy tab, top switch. It keeps the two groups apart so each is easy to follow:

- **Index calls (NIFTY, BANKNIFTY, SENSEX)** is the default. Only the three indices are scanned and suggested, call options only. In the Auto family of strategies the rule must be a calls-only rule that passed the finder's tests (see Index calls mode).
- **Stocks** scans and suggests only F&O stocks, with the Auto rules the finder approved (for example BHARTIARTL, TCS).
- **One group at a time.** The other group is not scanned, so its signals do not appear. The paper tiers follow the same split.
- **The AI agents work the group in focus equally:** the AI judge, its own ideas (index focus allows call ideas only) and the AI pilot's daily pick and report. The focus is remembered after a restart.
- Choose the group first, then the strategy under it.

## Index calls mode (NIFTY, BANKNIFTY, SENSEX call options)

Strategy switch: "Index calls: tested first". It puts the focus on the three indices, call options only, and keeps the same rule: nothing is suggested unless it passed the tests.

- **Rules:** only calls-only rules (scalp, bounce after a fall, range scalp at support). The finder gives the three indices 8 extra calls-only variants (shallower and deeper falls, shorter and longer ranges), so each index is tested with 90 rules instead of 82.
- **Same bar:** the best calls-only rule must be profitable on the training months, on the unseen months and in the newest month alone. The result is shown per index in the Strategy finder panel (the audit line names the calls-only rule used).
- **No passing rule = no suggestion** on that index. Its untested rules are followed on paper only ("Second tier: ..."), so evidence builds up without risk. Nothing here makes an edge appear: if no rule passes, the mode stays quiet.
- **Indices first:** when several signals are ready, the indices are looked at before stocks. Stocks keep their Auto rules.
- The AI pilot may pick this mode for the day. Auto-start after login still starts in Auto unless you have already chosen Index calls.

## The crew (new dashboard page: /crew.html, "Crew" button in the top bar)

Seven agents take every trade from pick to journal. The page shows each one's last activity, a "Why this trade?" checklist for every recent candidate, the lessons notebook, and a kill button.

| Agent | Job | Where it lives in the code |
|---|---|---|
| Scout | live data health, events, market mood | data and event checks, context agent |
| Strategist | picks the index and rule | Auto: best tested, focus switch, AI pilot's morning pick |
| Hunter | finds the setup | finder rules, AI rule researcher, expiry-day calls, AI ideas |
| Analyst (AI) | take or skip, shrink, tighten | the AI judge |
| Guardian | risk, size, loss stop, veto (fixed rules, not AI) | option picker, planner, pre-trade audit, rule guard |
| Executioner | orders, exits, kill | paper/live approval, exit plans, kill button |
| Chronicler | lessons, backtests, skip filters | lessons notebook, strategy finder, researcher |

- **Why this trade?** Every candidate gets one line per agent (OK, warning, blocked), and an outcome: suggested, placed, skipped by the AI, blocked by the audit, or skipped by a lesson filter. In memory only; a view, not an input to any decision.
- **Lessons notebook:** after each closed trade (paper or live, any rule or AI decision) the AI writes one short lesson (it needs the AI trader on). The latest 10 lessons go to the AI judge with every setup.
- **Skip filters (app, not AI):** closed trades are grouped by underlying, direction and time window (09-11, 11-13, 13-15 IST). A group with at least 8 closed trades in the last 60 days averaging -0.3R or worse becomes a filter: matching setups are skipped (still followed on paper, labelled "Filtered: lesson filter", so a wrong filter fades out when results improve). Filters only ever skip more; the AI cannot create, loosen or remove one, and no agent can raise limits or remove an audit check.
- **Are the AI's choices helping?** Closed trades the AI took against ones it skipped (count, win rate, average R); it says "too early" until about 20 closed trades.
- **Kill: stop new orders:** the agent halts and pending suggestions expire, live orders switch off, expiry-day and AI-pilot live arming and auto-trading go off. Open positions stay open at the broker. **Kill and exit positions** also uses the existing emergency exit (asks the broker to exit agent-owned positions; sets a persistent halt that needs review before live orders can be turned on again). Start the agent again from the dashboard to resume.

## AI rule researcher (index calls)

For NIFTY, BANKNIFTY and SENSEX, when no tested rule passes, the AI helps find candidates without lowering the bar. Strategy tab, "AI rule researcher".

- **What the AI does:** after 15:40 on trading days (or the "Run research now" button), it reads each index's finder result and proposes up to 6 new calls-only variants: a "bounce" after a fall, or a "range" scalp at support, with different numbers (target, entry window, size of the fall, range length, touches). Everything is clamped in the app to a fixed box (entries only 09:20-14:30, target 1.0-3.0x). It cannot write code or touch limits, the audit or the live switches.
- **What the app does:** it tests every proposal on the finder's history with the same training/unseen split, charges and slippage, and the same approval bar as the finder. The AI never grades its own idea. At most 6 new rules per index per day, every tried rule is remembered and never tried twice, and the unseen profit-factor bar rises by 0.02 for every 50 rules tried (to at most 0.15), because more tries means more luck.
- **Life of a rule:** rejected (only counted) -> **watch** (passed history; followed on paper only, labelled "Watch: AI rule ...", at most 5 per index) -> **confirmed** (20 closed paper trades, positive in R and in rupees after charges; it then counts as the index's approved calls rule and goes through the audit, the AI judge and the live gates like any approved rule) or **retired** (20 paper trades, not positive).
- **Telegram:** a daily note on what was tried and passed, and a message when a rule is confirmed or retired.
- **Honest limit:** this finds candidates faster; it cannot create an edge that is not in the market. If nothing passes, the indices stay quiet.
- It needs the AI trader on (Shadow is enough) and a finished strategy finder run.

## Expiry day (cheap calls: paper, and real orders when you arm them)

On an index's own expiry day, its rules (the approved calls rule, if any, and the second-tier rules) run with a different contract choice: only a **call that expires today with an ask of INR 2 to INR 20**, a spread of at most 5%, open interest above zero, and **one lot only**. A lot can therefore never cost more than 20 x lot size. The most responsive call under the cap is taken (no delta band, because such a call is far from the money).

- **Paper by default:** labelled "Expiry day: ..." in the paper results; never suggested or ordered, and kept out of the AI's live gate and the rule guard.
- **Real orders (Safety and alerts, "Expiry-day live orders"):** type **LIVE** to arm them for today only. Then, while the live orders switch is on and the day is not paused, a signal on an index's expiry day places a real order by itself, with: the pre-trade audit, your risk limit and the daily loss stop; **at most 2 trades a day and no new trade after the first loss**. Labelled "Expiry live: ..." in the results. Arming is not saved: a restart or the next day disarms it. It does not need the AI judge's 20-trade record, because you chose to go without it; Telegram sends a message when it is armed and for every order.
- Settings: `strategy.expiry-day.paper` (true), `max-premium` (20), `min-premium` (2), `max-spread-pct` (5).
- A cheap call can lose all of its premium within minutes; the cap limits the amount, not the chance. These rules have not been tested on expiry days. Funds at Upstox must cover one lot (the ask times the lot size).
- Only strikes the app streams (5 each side of the money) can be chosen.

## Paper tiers: watch rules and second-tier rules

Auto: best tested only suggests rules that pass the full check. To get more evidence without lowering that bar, two paper-only tiers feed the Shadow record:

- **Watch rules.** The finder now covers 40 liquid F&O stocks (was 15), plus the indices. When the best rule for an underlying is rejected but still made money on the unseen months (at least 10 trades, average above 0, profit factor at least 1.0), it becomes that underlying's watch rule. Each signal is followed as a paper trade labelled "Watch: ...". If the rule later passes the full check, it is approved as before.
- **Second tier (indices only).** For NIFTY, BANKNIFTY and SENSEX with no approved rule and no watch rule, three fixed untested rules (bounce after a fall, range scalp at support, scalp breakout) are followed on paper, labelled "Second tier: ...".
- **Never live.** Both tiers are never suggested, never traded, never count toward the live gate and never feed the rule guard. They show in the Trades tab and the forward-test comparison, so you can compare them with the approved rules after about 20 closed trades each.
- The first run over 40 stocks takes much longer than before (it loads candles and tests 82 rules for each stock). Watch the progress line in the Strategy finder panel.

## AI pilot (paper only)

Safety panel, "AI pilot". Turn it on by typing PILOT. It lets the AI agent run the day on **paper** from start to end:

- **Decides every suggestion.** The AI judge's TAKE or SKIP is final for each audited suggestion, from any strategy (tested or not), and the AI's own ideas are followed too. Both are paper trades, because the pilot never runs while the live-orders switch is on: turn live orders on and it goes quiet (it stays switched on and resumes when live orders are off).
- **Picks the day's strategy.** Between 09:05 and 14:30 (once a day) it chooses Auto: best tested, Opening range or Scalp from the finder results, the paper record per strategy and the rule guard, and tells you on Telegram. It prefers Auto when something is approved. It never picks the spread or momentum modes.
- **Sends an end-of-day report.** From 15:35 on Telegram: what the day was, what went well, what went wrong, a plan for tomorrow, and the plain numbers (paper trades closed, R, rupees after charges). If the AI cannot be reached, you still get the plain numbers.
- **Limits stay.** Risk per trade, the daily loss limit, the losing-streak pause, the rule guard and the pre-trade audit all still apply. The AI cannot raise a limit or skip a check.
- **Still manual:** the daily Upstox login, and keeping the computer awake.
- It needs the AI trader on (Shadow is enough) with a working key. The setting is remembered after a restart, because it can only act on paper.

## Bounce rule (calls, tested first)

A new rule type for falling days, tested by the strategy finder like every other (82 variants now). After the underlying has fallen far below VWAP (6x or 10x its normal 1-minute range), a 1-minute candle closes back above VWAP for the first time, above the previous three candles' highs, off a low made in the last 20 minutes. It buys a call. The stop is below the last 10 candles' low, the target 1.5x or 2.0x the risk, and it exits within 30 minutes.

It is never used on a hunch: "Auto: best tested" trades it on an underlying only if it made money on the training months, on the unseen months and in the newest month. Until then it is just one more row the finder tries. The finder re-runs by itself after login because new rule types were added.

## Range scalp at support (calls, tested first)

Another finder-tested rule, calls only. In a sideways 1-minute range (30 or 45 candles, 4 to 15 times the normal 1-minute range wide, with no drift), after price has touched the bottom at least twice, a candle that touches the support zone and closes back up buys a call. The stop is just under the support, the target 1.0x or 1.5x the risk and always inside the range, and it exits within 20 minutes. It stays out of trending days and if support breaks. Like every rule, "Auto: best tested" trades it on an underlying only after it passes the training, unseen-months and newest-month checks.

## AI ideas and your risk limit

The AI trader's own ideas are sized like every other trade: the loss at the stop must fit inside the risk available (`MARKETAI_RISK`, and what is left of the daily loss limit). One NIFTY or BANKNIFTY lot often risks more than that, so:

- The AI is told the risk budget and, for each underlying, what one lot would roughly risk (`oneLotRiskInr`, `fitsBudget`), so it prefers trades that fit (usually stock options).
- An idea that is too big is **never traded**. It is followed as one lot on paper and shown in its own row, "Own ideas too big for your risk limit (paper, 1 lot)". That row is for comparison only: it can never switch the AI to live and never feeds the rule guard.
- The "20 shadow trades" gate for live ideas counts only ideas that fit your risk limit.

## AI connection errors

A line such as `PrematureCloseException: Connection prematurely closed BEFORE response` in the log means the connection to Anthropic or OpenAI was closed before an answer came back. The app now drops idle AI connections after 15 seconds and tries the call again up to 3 times for that error only (not for a rejected key or a rate limit). If it still fails, the AI panels show "Connection to the AI provider was dropped". Then check the internet connection, VPN, proxy or antivirus. A faster model also helps: `ANTHROPIC_MODEL=claude-sonnet-5-5` answers sooner than the default claude-opus-5-5.

## Auto-trading

Safety panel, "Auto-trading". When it is on, the agent approves a suggestion from the strategy finder's approved rule by itself, through the same approve step as a click, so nothing is skipped: pre-trade audit, risk limits, daily loss stop (default INR 2000, `MARKETAI_DAILY_LOSS`), losing-streak pause (3 losses in a row) and the live-orders switch all still apply. If any of them says no, the suggestion stays on the dashboard for 60 seconds as before and Telegram says why.

- It is off after every restart. Turning it on needs the word AUTO typed in; turning it off is one click.
- Only suggestions from a rule the strategy finder approved are placed automatically. Manual or unproven rules still wait for you.
- Orders reach Upstox only while the live-orders switch is on. With it off, nothing real is placed.
- Every automatic order is sent to Telegram ("AUTO ORDER PLACED"). The AI trader's own Live mode is separate and works as before.
- The loss limit counts closed trades plus the loss on open positions. When it is reached, no new trade is suggested or placed that day. Stops already sit with the broker for open positions.

## Support/resistance room and Target 1 / Target 2

- The pre-trade audit has a **room-to-target** check (warning only, never a block). It looks for the nearest real level between the entry and the target: previous-day high/low/close, daily swing highs and lows (last 40 days), today's high/low and 5-minute swings. If one sits less than 75% of the way to the target (`audit.levels-warn-share`), the check warns that price may stall there.
- Every suggestion shows **Target 1** (the first level or 1R, whichever is nearer, placed just before the level) and **Target 2** (the rule's own target). The AI judge may suggest its own Target 1 and Target 2 using the nearby levels; they are used only if they are in order, on the profit side, and not beyond the rule's target. Otherwise the level-based numbers are shown.
- Target 1 is advice for booking part of the position by hand. The automatic exit still closes everything at the final target, the stop or the time exit. The prices are on the underlying (index or share), shown in the suggestion text, the trades table and the Telegram alert.

## Automatic start after login

With **Start automatically after login** ticked (next to Stop agent; on by default), each time the Upstox login becomes valid
the app selects **Auto: best tested**, connects the market feed and starts the agent, once per login. Stopping the agent by hand
is respected until the next login or app restart. Live orders are never turned on automatically: use the Broker tab.

## The dashboard

- **Top bar:** Upstox, feed, market and agent status; the active strategy; Start, Stop and Emergency exit.
- **Recommendation ticket:** the exact plan, a 60-second countdown, the audit checklist and Approve/Reject. Spread ideas show both legs.
- **Scanner:** opening-range status per underlying and every watched option with the reason it is or isn't tradable.
- **Audit:** every audit with its checks, and the NSE reference data (holidays, results dates, pledge, profit, auditor changes).
- **Strategy:** the strategy switch, history tests (months of 1-minute data, results in R after charges) and the no-money forward test.
- **Trades:** every recommendation and its status: PENDING, BROKER_SUBMITTED, OPEN, CLOSED, NOT_FILLED, EXPIRED, REJECTED, ADVICE.
- **Contracts, Broker, Research:** contract browser and watchlist, Upstox account and execution ledger, AI review and candles.

## Data you can add

- `data/events.csv`: results dates, RBI policy, Budget and other events (holidays and results dates are also pulled from NSE).
- `data/fundamentals.csv`: overrides for company data, such as an auditor's qualified opinion.

Generated files go to `data/auto/`. The H2 database (`data/agent.mv.db`) holds the journal; do not commit it.

## Safety and alerts (Broker tab)

- **Dashboard PIN.** Set `MARKETAI_PIN` (6 or more characters) in IntelliJ's environment variables and restart: the dashboard and every API call then ask for the PIN
  first, on every device, this computer included. A login lasts 12 hours (`MARKETAI_SESSION_HOURS`) and there is a **Log out** button in the top bar.
  5 wrong PINs lock that address for 5 minutes. Restarting the app logs everyone out. **Without a PIN, only this computer can open the dashboard**:
  any other address is refused with a message that says how to set a PIN. (Docker: the app sees the host as another address, so set `MARKETAI_PIN` in `.env`.)
  The PIN is a lock for you, not strong security: use it with a private link such as Tailscale and HTTPS, never by opening the port to the internet.

- **Today's loss stop.** The top bar shows today's result against your daily loss limit. Closed trades plus the loss on open positions count
  (a paper profit on an open position never hides a loss). When the loss reaches `MARKETAI_DAILY_LOSS`, or the trade count reaches
  `MARKETAI_DAILY_TRADES`, suggestions pause for the rest of the day and you get an alert.
- **Rule guard.** Every approved rule is watched on live signals, including the ones you did not approve. It is switched off after
  4 lost signals in a row, or when its last 8 signals (at least 5) add up to -2.5R or worse (`guard:` in application.yml). A switched-off rule gives
  no suggestions and returns only when the strategy finder runs again later and approves it on fresh data. There is no manual override.
  R is measured on the underlying before charges.
- **Telegram (and optional WhatsApp) alerts.** A message for each new suggestion, when suggestions pause for the day, and when a rule is switched off or back on
  (and the broker warnings). At most 200 a day on Telegram (60 on WhatsApp), the same text is not repeated within 30 seconds, and sending never slows the agent.
  Alerts only inform you: approving is still done on the dashboard within 60 seconds, there is no link that places an order.
  Set it up with the steps in the Broker tab (Safety and alerts), then press **Send test message**.

## Safety design

- Live orders are off unless they are switched on and the ledger is reconciled with Upstox. Switch them on or off in the
  **Broker** tab (or the "Live orders" chip in the top bar): turning on needs a ticked confirmation and typing LIVE; turning off
  is one click and never cancels the stop-loss or exits of an open position. The switch is not saved: after a restart it goes back
  to `MARKETAI_LIVE_EXECUTION` and `MARKETAI_ELIGIBILITY_CONFIRMED` (both false = off).
- Before each buy: no existing exposure, no outstanding orders, daily order and loss limits, fresh quote, spread at most 2%, price moved
  at most 0.5% since the recommendation, enough Upstox funds, risk to the stop within limits. Refusals say exactly which check failed.
- Only the stop-loss sits at Upstox; target, underlying-level and time-stop exits need the app running.
- Upstox auto-squares off intraday F&O at 3:25 PM (with a charge); the app exits by 15:20.

## Endpoints

`/api/v1/autonomy`, `/api/v1/paper`, `/api/v1/audit`, `/api/v1/strategy` (switch: `POST /api/v1/strategy/mode?value=orb|debit-spread|credit-spread|momentum`),
`/api/v1/safety` (loss stop, rule guard, Telegram and WhatsApp tests), `/api/v1/nse-options`, `/api/v1/broker/*`, `/api/v1/history`, `/api/v1/ai/*`, `/api/v1/context` (context agent).

## Executioner: trailing stop (measured first, live only once proven)

The Executioner agent looks after the exits of real positions. Its one new tool is a trailing stop on the underlying: after the underlying has moved +1R in your favour the exit level moves to your entry price, and after +1.5R it trails 0.5R behind the best price. It only ever moves in your favour.

- **Paper first.** Every forward-tested single-leg trade also records what it would have made with the trailing stop (`rTrail`) next to what it really made (`r`). Real exits and the numbers the finder and RuleGuard use are not changed.
- **Live only once proven.** The Executioner raises the exit level of real open trades only after at least 20 tracked closed trades show the trailing stop gaining 0.05R or more on average. Until then the Crew page shows how many trades are tracked and the average with and without it.
- **Switch off.** `executioner.trailing=off` disables it completely.
- **What it does not do.** It never loosens a stop, never touches the target, the time exit or the order quantities. The broker order management in `ExecutionLedger` only got one new method, `raiseUnderlyingStop`.
- **Not built:** a partial exit at Target 1. It changes order quantities in the live ledger and cannot be tested safely without the real broker, so it is left out on purpose.

## The new look (v49)

All pages share one light theme in `static/vinix.css` (navy top bar, white cards, green for profit and red for loss). The dashboard markup and scripts are unchanged, so nothing about how the agent works changed.

- **Top bar:** the daily buttons (Crew, Start agent, Stop agent, Emergency exit) stay visible. "Start automatically after login" and "Log out" moved into the **More** menu.
- **Recommendation:** bigger numbers, a large green **Approve and send order** button, and **Skip** (it was "Reject"). The Approve button only shows while live orders are on, as before.
- **Tabs in plain words:** Live scan (was Scanner), Safety checks (was Audit), My trades (was Trades). Strategy, Contracts, Broker and Research keep their names.
- **Phones:** the tabs become a bar at the bottom of the screen, the Approve and Skip buttons fill the width, and tables scroll sideways.
- The PIN page can load `/vinix.css` before login (it is the only new public file).

## The research desk (v50)

Five more agents look at every trade the Analyst would take, before it reaches you or the order path: **Bull researcher** (best case for the trade), **Bear researcher** (best case against it), **Market analyst** (index trend and mood), **News analyst** (today's headlines for the index) and **Portfolio manager** (proceed, shrink or skip).

- **One AI call, five notes.** The desk is a single structured debate per trade, not five separate calls, so it costs one extra AI call for each trade the judge says TAKE. A skipped setup is not debated.
- **It can only skip or shrink.** The Portfolio manager can never raise the size, move a stop or target, or loosen any limit or audit check. A major news risk is turned into at most half size by code, even if the AI said proceed.
- **Same rules as the judge.** In Shadow mode the desk's skip or shrink is recorded and followed on paper, so the Crew page's accuracy table shows whether it helps. It only changes live trades once the AI trader itself is live.
- **News.** Headlines come from public RSS feeds read from this computer and cached for 10 minutes (`news.feeds` to change them, `news.enabled=false` to switch off). If no feed can be read, the News analyst is told there is no news and says so; trading is not blocked.
- **Switch off.** `ai.desk.enabled=false` removes the desk. It is also off when the AI trader is Off.
- **See it.** The Crew page has a Research desk row, and each candidate's "Why this trade?" checklist shows all five notes.

## Responsive dashboard and a daily AI limit (v51)

- **Slow AI calls no longer freeze the dashboard.** The judge, the research desk and the news read used to run while the agent held the lock that `status()`, Start and Stop also need, so a slow AI answer (up to 60 seconds) could hang the dashboard refresh and the Stop agent button. They now run on another thread and the lock is released while they run (`OffLock`). A scan that is already running is not started a second time, and if you press Stop or Kill while the AI is thinking, that scan ends without placing anything.
- **News is read in the background** every 5 minutes, so a scan normally finds it already loaded.
- **Daily AI limit.** `ai.max-calls-per-day` (default 400, 0 = no limit). The background agents (context, picker, ideas, lessons, researcher, study) stop at 70% of it. The judge and the research desk may use the rest, so trade decisions keep working. At the limit the judge returns no answer, which means a live AI skips and Shadow records nothing new. The Crew page shows "N of 400 AI calls today" on the Analyst card, and the AI decisions list shows a note once the limit is reached. It resets the next day.

## Square-off time and minimum days to expiry (v53)

- **One square-off time.** The strategy closed trades at 15:15 while the audit judged "too late" against 15:20. Both now use 15:15 (`strategy.square-off-minute` and `audit.square-off-minute` are both 915).
- **Minimum days to expiry.** Regular option trades now use an expiry at least `strategy.min-days-to-expiry` calendar days away (default 2). The day before an expiry the app uses the next expiry instead of the one-day option. Set 0 for the old behaviour. With `avoid-expiry-day: false` the nearest expiry is used as before.
- **Expiry-day calls now get quotes.** While `avoid-expiry-day` was on, the app only subscribed to the regular expiry, so the expiry-day mode (cheap calls expiring today) never saw a call that expires today. On an index's expiry day the app now also subscribes to that day's calls (the 16 nearest strikes from the current price upward), as long as `strategy.expiry-day.paper` is on. This setting also switches the expiry-day live mode on or off, because both use the same quotes.

## One trading-mode switch (v54)
A three-way switch at the top of the dashboard and the Crew page replaces turning on live orders, auto-trading, the AI pilot, the AI trader's Live mode and expiry-day live one by one (those panels still work as "advanced").
- **Paper**: no real orders. The AI runs the day on paper. Switching to Paper is immediate and needs no typing.
- **Semi-automatic**: real orders on, every suggestion waits for your Approve (60 seconds). The AI only advises. Needs one confirm click and the account tick-box (the API still takes confirm=LIVE).
- **Fully automatic**: real orders on, the tested rule is approved by the agent itself, expiry-day cheap calls are armed for the day, and the AI pilot is armed. The AI judge places real orders only once its own forward test is proven (20 profitable shadow trades); until then it advises and the screen says so. It starts by itself when proven. New day: the day-scoped arming is repeated by the app.
- Nothing is relaxed: risk limits, pre-trade audit, daily loss stop, Guardian, kill switch all apply. A restart or the Kill button returns to Paper. Switches set by hand show as "Custom".
- API: `GET /api/v1/mode`, `POST /api/v1/mode?to=PAPER|SEMI|FULL&confirm=LIVE&eligible=true`. Code: `strategy/TradingMode`, `ModeSwitches`, `TradingModeController`, `static/mode.js`. Test: `TradingModeTest`.

## Stock ideas to Telegram (v56)
An agent that looks for investment ideas (not intraday trades) and sends them to Telegram. It never places orders.
- **When:** automatic. The app checks every 10 minutes and runs the scan once each weekday after 16:30 (also if the app or the Upstox login only comes up later that evening, until 23:00; a failed scan is tried again up to 3 times). Nothing needs clicking; the "Scan all stocks now" button is optional. It reads about two thousand NSE stocks' daily history from Upstox (roughly 10 to 15 minutes; needs the Upstox login and an AI key).
- **Shortlist (price and volume, in code):** *quality* = liquid stocks (INR 5 crore a day or more) in a healthy uptrend near their 52-week high; *penny* = price INR 5 to INR 50, at least INR 25 lakh traded a day, above the 200-day average, up 10% to 150% in six months, not spiked in the last month, no +15% day in the last 20 days. Each needs a reward-to-risk of 1.5 or better.
- **Levels (in code, from the chart):** stop below the recent low (at most 12% away, 25% for penny), nearby target = nearest swing high (or 3 x ATR), next target = measured move or the 52-week high.
- **AI analyst:** each shortlisted stock goes to the AI, which checks profit trend, debt, promoter pledging, regulatory or surveillance flags and news on the web (Claude web search; with only an OpenAI key it judges from numbers and says so). Only BUY with at least 70% confidence is sent. Its long-term estimate (1 to 2 years, penny stocks) is labelled a guess and shown only if above the price.
- **Limits:** at most 6 ideas a day, the same stock not repeated for 14 days, 40 AI calls a day. Settings under `invest:` in application.yml.
- Nothing proves a stock will multiply: penny stocks fail often and trade thinly. Treat each message as a starting point for your own research and use the stop.
- API: `GET /api/v1/invest`, `POST /api/v1/invest/scan`, `POST /api/v1/invest/stop`. Code: `invest/StockScreen`, `InvestUniverse`, `InvestAgent`, `ai/InvestAi`; tests `StockScreenTest`, `InvestAiTest`.

## Keep Windows awake (v58)
Locking the screen does not stop the app; sleep and hibernate do. While the app runs on Windows it now asks Windows not to sleep (a hidden PowerShell helper, checked every 30 seconds, ends by itself when the app ends). The screen can still turn off and lock. It cannot stop a manual Sleep, a closed laptop lid that is set to sleep, or a shutdown: in Windows Settings > System > Power set "Sleep" to Never while plugged in, and "Lid close" to Do nothing. Setting `app.keep-awake: false` turns the helper off.

## AI for Scout, Strategist and Hunter (v59)

Scout, Strategist and Hunter are fixed-rule code. v59 adds an optional AI brain to each, and the brain can only narrow, never widen:

- **Scout** (AI, once an hour, 09:25 to 14:30): reads the watched underlyings and today's headlines and names up to 6 to **watch out for** (a big gap, a results or policy event).
- **Strategist** (same call): names up to 6 underlyings whose approved rule should **sit out** today because the day does not suit it.
- **Hunter** (one call when two or more setups are ready, at most one every 10 minutes for the same set): names the one to **look at first**. The others stay as fallbacks. It cannot add a trade, move a stop or a target, or make a trade bigger.

The trading-mode switch controls it (v59): **Paper turns it off; Semi-automatic and Fully automatic turn it on**, and a restart or the Kill button turns it off again. "On" means `LIVE`, which acts right away: no waiting for paper trades. `ai.crew-brain.mode` (env `AI_CREW_BRAIN`) is only the starting value and defaults to `OFF`:

| Mode | What happens |
|------|--------------|
| `OFF` | No extra AI calls. |
| `SHADOW` | Nothing changes. Every setup the AI would have skipped, and every setup it would have put first, is followed on paper (labels `Crew AI skip:` and `Crew AI pick:`; they never feed the rule guard or the rule evidence). |
| `LIVE` | Acts right away: skips are dropped and the Hunter's pick goes first. The paper copies are still followed (see `/api/v1/brain`). Set `ai.crew-brain.require-proof: true` to make it wait until 20 closed paper trades prove it (skipped ones lost on balance, picked ones won on balance). |

It uses the AI trader's provider, model and daily call cap (background calls stop at 70% of the cap so the judge and the desk keep going), so with `AI_TRADER_PROVIDER=CLAUDE` it is Claude only. It is off whenever the AI trader is Off. `GET /api/v1/brain` shows the last brief, the last Hunter pick and the paper results. The Scout, Strategist and Hunter cards on the Crew page add one line with the AI's view.

## Start directly in Semi or Fully automatic (v60)

`trading.start-mode` (env `MARKETAI_START_MODE`, default `SEMI`) is the mode the app switches itself to after it starts: `PAPER` (no real orders), `SEMI` (real orders, you approve each one) or `FULL` (real orders placed by the agents). The app tries once a minute, because live orders need your Upstox login first; the mode card shows what it is waiting for. Choosing a mode on the Crew page, or pressing Kill, cancels it for that run, and the next restart applies it again. Setting the variable means you have confirmed that your Upstox account may place API orders from this computer. Every limit stays the same in all modes (risk budget, audit gate, daily loss stop, kill switch). To start on paper again, set `MARKETAI_START_MODE=PAPER`. Real orders need enough funds for one lot.

## AI judge without the 20-trade proof (v62)

`ai.trader.require-proof` (env `AI_TRADER_PROOF`, default `false`). With `false`, the AI judge, and the AI's own ideas, place real orders as soon as the AI trader is Live: in Fully automatic the trading-mode switch sets it Live and arms the AI pilot for the day without waiting for 20 profitable shadow trades. Semi-automatic is unchanged: the judge only advises and you approve each order. Set `true` to bring back the old rule (20 closed shadow trades, profitable, and better than the signals it skipped). Everything else still holds in every mode: the risk budget, the audit gate, the research desk (it can only skip or shrink), RuleGuard, the daily loss stop and the Kill button. Older sections that say the judge "needs 20 profitable shadow trades" apply only when `require-proof` is `true`. The Safety checks list shows the judge's record for information when the proof is not required.

## Live candle chart (v63)

Open `/chart.html` (the **Live chart** button on the dashboard and the Crew page). Pick an underlying (NIFTY, BANKNIFTY, SENSEX or any stock the agent is watching) and you see today's 5-minute candles, redrawn every 5 seconds.

It shows the same picture the AI agents are given: completed 5-minute candles only, session VWAP, EMA 9 and EMA 20, the previous day's high, low and close, today's high and low, and the live price as a dotted line. The panel on the right lists the numbers the AI is told right now (price against VWAP, trend from the two EMAs, average 5-minute range, gap at the open) and the latest AI decisions on that underlying (judge, skips, picks) with their reasons. Hover a candle to see its open, high, low, close, VWAP and EMAs.

The chart only reads data; it cannot place or change anything. For indices there is no volume, so VWAP is the average of typical prices, exactly as the AI's own snapshot computes it. Before the first 5-minute candle closes (09:20) or before the agent has loaded candles, the page says so instead of drawing.

API: `GET /api/v1/chart/underlyings` and `GET /api/v1/chart?symbol=NIFTY`.

## Paper mode runs the crew AI too (v64)

In Paper mode the AI for Scout, Strategist and Hunter now runs in record-only mode (Shadow). It reads the same snapshot, writes its brief and picks, and the agent records what it would have skipped or picked, but it never removes or reorders a real trade. After a week of Paper you can see its record at `/api/v1/brain`: whether its skips would have avoided losses and whether its picks beat the rules' first choice. The AI judge, the research desk and the other AI helpers already ran on paper in Paper mode. Semi and Fully automatic make the crew AI live as before. It uses the same daily AI call allowance (400) as the other helpers.

## Start at 09:10 and the Upstox login nudge (v67)

**Start by itself.** Upstox needs your own OTP or PIN every day, so the login itself cannot be automatic, but the start can be. The `scripts` folder has three files:

- `install-autostart.ps1`: run it once from PowerShell (`powershell -ExecutionPolicy Bypass -File scripts\install-autostart.ps1`). It creates a Windows task "VINIX start 09:10" that runs on weekdays, wakes the PC from sleep, and starts the app.
- `start-vinix.ps1` (and `start-vinix.bat`, to start by hand): starts the built jar from `target\`, writes a log to `logs\`, and does nothing if the app is already running.
- `uninstall-autostart.ps1`: removes the task.

Things this needs: build the jar once (IntelliJ Maven panel: `package`, or `mvn clean package`), put your settings in **Windows user environment variables** (Start menu: "Edit environment variables for your account"), because the scheduled task does not use IntelliJ's run settings, and stay signed in to Windows (lock the screen, do not sign out; the PC may sleep but not be shut down).

**Login nudge.** On weekdays from 09:00 to 15:15, if the app is running and Upstox is not logged in, it opens the Upstox login page on your PC and sends a Telegram message, up to 4 times, 10 minutes apart. You enter your OTP or PIN; the agent then starts by itself (auto-start after login). Nothing secret is stored or filled in. Turn it off with `LOGIN_REMINDER=false`.

## AI exit watch (v68)

About once a minute the AI looks at every open position (real and paper) with the underlying's latest 5-minute candles, VWAP and EMAs, and answers HOLD or EXIT. It asks at most 2 positions per minute, each position at most every 3 minutes, and not in the first 2 minutes of a trade.

**It can only make an exit earlier.** It never moves or removes a stop, never touches the target, the Upstox stop order or the quantity, and never opens or adds to a trade. If the AI is slow, wrong or silent, nothing changes and the normal exits run as before.

- **Paper (crew AI in Shadow):** EXIT advice is only recorded. Fifteen minutes later it is judged against the option price: right to leave (price fell more than 0.5%), wrong (rose more than 0.5%) or neutral.
- **Semi and Full (crew AI LIVE):** for real positions an EXIT answer raises the underlying exit level to the current price through the execution ledger (in the trade's favour only), so the ledger's normal exit runs on its next 5-second check, and a Telegram message says why. Paper positions are still only recorded.

See `/api/v1/exit-watch` for the advice, its reasons and how it turned out. The record is kept in memory and is empty after a restart. It uses the same daily AI call allowance as the other helpers.

## v70: the AI helpers look at what the strategy scans

The context agent, the stock picker and the crew brief (AI Scout and AI Strategist) now look only at the underlyings the rule scanner watched in its last scan. Under "Index calls: tested first" that is NIFTY, BANKNIFTY and SENSEX; under Auto it is the indices plus the stocks the finder approved (for the focus in use); under Scalp it is the focus group (up to `max-stock-underlyings` stocks). Before the first scan they look at everything. This also lowers the AI token use when the focus is on the indices. The Strategist card on the Crew page now shows the real strategy name, so "Index calls: tested first" no longer reads as "Auto: best tested".

## v71: "Paper trades running now" on the My trades tab

In Paper mode nothing is approved by hand, so "All recommendations" fills with expired rows and looks empty. The My trades tab now starts with a panel that lists the paper trades the forward test is following right now (started, contract, strategy, entry, quantity, underlying stop and target). Finished ones, with R and rupee results after charges, stay in the Forward test on the Strategy tab. Paper trades are not orders: the approve step sends a real broker order, so nothing in Paper uses it.

## v72: end-of-day report and stock ideas no longer stop on an unusable AI answer

- The end-of-day report asks Claude for up to 1,400 tokens (was 700). If the answer was not usable JSON, it asks once more with 2,400. Key, limit and network errors are not repeated.
- If the AI still cannot write the report, the AI pilot waits one more 5-minute round and then sends the plain numbers report (trades closed, wins, total R, rupees after charges) instead of waiting until 20:00.
- The stock ideas agent allows up to 3,000 tokens per answer (was 1,500), because the answer follows up to 4 web searches. A missing "JSON verdict" is asked once more; the second ask counts as one of the agent's daily AI calls.

## v73: revised scalp rule, tested beside the original

Scalp mode and the second-tier "Scalp (calls): 5-min breakout, target 1.5x, out in 15 min" are one rule (`scalp-t1.5-m15-b5`). Today it lost 5 of 5 on paper, mostly quick midday stops that hit NIFTY, BANKNIFTY and SENSEX together, and on a rising day it never fired because the price was far above the session VWAP.

The revised rule (`scalp2-...`) keeps the same breakout above the previous 5 one-minute highs, the 1-minute EMA9 over EMA21 and the same stop, target and time stop, and changes three things:
- The 5-minute EMA9 must also be above EMA20.
- The breakout candle must close in the top 35% of its own range and be at least 0.8x a normal 1-minute range tall. Weak, wicky breakouts that fail within minutes are skipped.
- "Not stretched" is measured against the 1-minute EMA21 (at most 3x the normal range above it), not against the session VWAP. VWAP lags far behind on a trend day and blocked every later entry. Price must still be above VWAP.

How it is tested before it is used:
- The strategy finder now tries 8 revised variants (target 1.0x or 1.5x, out in 10 or 15 minutes, with or without skipping 11:30-13:30) beside the 82 old ones, under the same rules: training months, unseen months, newest month. In Strategy, Strategy finder, each row has "Scalp: original against revised" with the original's and the best revised variant's training, unseen and newest-month results. The best revised variant is picked on the training months only.
- The revised rule also runs as a second-tier paper rule, so the Forward test lists it beside the original under its own name.
- Scalp mode itself keeps the original rule until you set `SCALP_V2=true` (yml `strategy.scalp.v2`). That also switches the Strategy tab's "Test the setup on history" for Scalp to the revised rule.
- More variants mean a slightly higher chance that one looks good by luck, so the approval gates are unchanged.


## v74: AI scalper (calls only, NIFTY, BANKNIFTY, SENSEX)

The AI now decides scalps itself, from live indicators, instead of from a history-tested rule.

How it works:
- Every 20 seconds, for each of the three indices (between the scalp start and the last entry time), the app computes from 1-minute candles: the last 30 candles, EMA9 and EMA21 (the double EMA pair, with gap, slope and how long the cross has stood), DEMA9, VWAP with its slope, the 5-minute trend, 1- and 5-minute normal ranges, day open/high/low, yesterday's high/low/close, the opening range, the 20-minute high/low and the shape of the last candle (`ScalpIndicators`).
- It notices events: VWAP reclaimed, EMA9 crossing above EMA21, a bounce off EMA21 or VWAP in an uptrend, a break of the 10-minute high, a strong green candle, the opening range or yesterday's high broken. An event only wakes the AI; with no event there is no AI call and no cost.
- The AI (Claude, through the existing AI trader settings) gets the indicators, up to four call options (strike, premium, spread, delta, open interest, lot), the risk budget, its open scalps and its last 10 closed scalps with their R results. It answers BUY_CALL or SKIP, plus the option, a stop and a target on the index level, a time limit of 5-20 minutes and its confidence.
- The code checks the answer (`ScalpAi.invalid`): calls only (stop below and target above the price), confidence at least 0.6, reward at least 1.2x risk, risk 0.5-3x the normal 1-minute range, time limit 5-20 minutes, a real option id. Then the normal sizing (`TradePlanner`), audit, daily loss stop and exits apply.
- Limits (yml `ai.scalper.*`): one look per index every 3 minutes, 60 looks a day, 4 calls per index a day, 2 open at once, never a second call on an index that already has an open AI scalp. Expected cost: about 20-40 AI calls a day.
- Paper and Semi: the AI's calls are followed in the forward test only (label "AI scalp", or "AI scalp (too big)" when one lot is above the risk limit; one lot is followed on paper). Full with live orders ON, AI mode Live and the judge's record eligible: a real order is placed after the audit, with a Telegram message. Paper cannot place real orders.
- It always looks at the three indices, whatever Focus is set to. Crew page: the Hunter line ends with "AI scalper: looks, calls taken". The AI log shows each look as kind SCALP (Skip, Rejected with the reason, Paper, ORDER PLACED, Not sized).
- Switch off with `AI_SCALPER=false`. Judge it on the Forward test table: after about 50 "AI scalp" trades compare it with the rule-based scalp.
- Not tested here: Maven build, Spring wiring, real Claude or Upstox calls, market behaviour. The 17 new tests cover the indicators, events, validator, option shortlist, parser and limits.

### v75: AI scalper VWAP starts at 09:45
The VWAP the AI scalper sees is now anchored at 09:45 instead of the 09:15 open (with at least 5 candles behind it; its slope needs 15). Before about 09:50 the AI is told VWAP is not available and works from the EMAs and price action; the VWAP-based wake-up events (reclaim, bounce) are off until then. The rule-based scalp strategies keep their own session VWAP.

### v76: pre-trade audit also runs for AI scalps in Paper
Before an AI scalp is followed on paper, it now goes through the same pre-trade audit as a live order. A call the audit blocks (for example the 5-minute trend disagrees, a wide spread, no fresh tick) is logged as "Audit blocked" and not followed, so the Paper record matches what live would have done. "Too big" calls (one lot above the risk limit) are still followed on paper without the audit.

### v77: trade details in the evening Telegram report
The end-of-day AI pilot report (and the plain-facts version) now ends with one line per closed paper trade: time in and out, option, rule label (for example "AI scalp"), how it ended, R, rupees after charges and the entry and exit premiums, then a total per rule. Up to 25 trades are listed and the message is cut at 3,800 characters (Telegram's limit is 4,096).

### v78: stock ideas scan always reports
The evening stock-ideas scan (quality stocks and penny stocks, from 16:30) used to message you only when a stock qualified, so a scan that found nothing, or failed, was silent. It now sends one summary every time it finishes: stocks screened, shortlist sizes, how many the AI checked (and how many had no usable answer), ideas sent, and one line for each stock the AI checked but did not send (rating, confidence, short reason; up to 20). A scan that stops with an error (for example the Upstox login expired) sends the reason. Ideas that qualify still arrive as their own messages as before.

### v79: paper trades on the live chart
The live chart (chart page) now draws the paper trades on the underlying you are looking at, so you can see what the AI and the rules do. Each trade (any rule, including "AI scalp") shows as a triangle at its entry, labelled BUY CALL or BUY PUT with the rule name. While the trade is open, its stop (red) and target (green) are drawn as dashed lines on the index level. When it closes, a green or red line runs from the entry to the exit with a dot, the R result and how it ended (target, stop, time). A new panel "Paper trades today on this underlying" lists each trade with times, levels, outcome, R and rupees after charges. The levels are on the index price, as the AI and the rules set them, not the option premium. Data: `/api/v1/chart` has a new `trades` list (from the forward test). Browser rendering was not tested here; hard-refresh (Ctrl+Shift+R) after restarting.

## v80: scalping safeguards, alerts and richer AI scalper data

Safety and alerts
- **Price re-check at approval:** before a real order is sent (`PaperController.approve`), the underlying must have a fresh price that is still between the stop and the target. Otherwise nothing is ordered ("The price has already reached the stop or the target"). The existing quote and 60-second window checks stay.
- **Telegram for broker orders (`ExecutionLedger.notifyChanges`):** BUY filled or partly filled, protective stop order placed at the broker, SELL filled or partly filled (stop or exit) with the buy and sell prices and the gross rupee result before brokerage and taxes, and broker rejections. Read-only: it never changes orders or exits, and orders that existed at start-up are not announced again. Trailing-stop moves were already sent by the Executioner.
- **Market feed alerts:** Telegram when the feed drops during the session and again when it is back (`AgentRunner.feedWatch`). New buys were already blocked without a fresh price.
- **Reconnect backoff:** the feed retries after 15, 30, 60 and then 120 seconds at most, and resets once connected (`UniverseScanner.backoffSeconds`). It used to retry every 15 seconds.

AI scalper data (all calls-only, NIFTY, BANKNIFTY, SENSEX)
- New context for the AI: `regime` (SIDEWAYS, TREND_UP, TREND_DOWN, MIXED), `emaCrossesLast20m`, `range20mInAtr`, `greenCandlesInARow`, `runLast10mInAtr` (late-entry check) and `failedBreakoutAbove` (a poke above the 20-minute high that closed back below it).
- Per option: `volumeToday`, `bidQty`, `askQty`, `openInterest`, `iv`, `oiChangeSinceFirstSeenTodayPct` (since the app first saw the contract today, not since the open) and `premiumChangeLast5mPct`, so the AI can check that the option premium confirms the index move and does not buy only because a premium rose.
- Options traded less than `ai.scalper.min-option-volume` (default 1,000) today, or with no quantity on either side of the book, are not offered to the AI.
- The AI prompt now tells it how to use these. They are information for the AI, not hard rules, except the volume and depth filter.

Not built (and why): the weighted 100-point scoring model and wiring `SignalEngine` into the flow (the project approves rules by history tests and lets the AI judge live data; `SignalEngine` can also suggest shorting, which this project never does), scanning every F&O stock, gamma and vega, theta ranking, subscription acknowledgements, and expiry alerts for unapproved suggestions. Relative volume stays an audit warning because index data has no volume.

Tested here: unit tests only (325 pass). Not tested: Maven build, Spring wiring, the real Upstox feed and orders, the Telegram messages, a live Claude run.

### v81: adaptive contract rotation
Which option contracts are streamed used to be re-chosen only every 180 seconds. Now (`UniverseScanner.rotate`):
- **Adaptive interval** from how fast the fastest underlying moved over about the last minute: 20 seconds at 0.30% or more, 30 seconds at 0.15%, 60 seconds at 0.05%, 120 seconds when quiet. `autonomy.rotation-seconds` set above 0 forces a fixed interval instead (0 = adaptive).
- **Event-driven look:** a move of 0.30% or more in an underlying whose options are not streamed triggers a rotation within 20 seconds, and the fastest movers get the free slots first.
- **Pending suggestions stay streamed:** the contracts of suggestions still waiting for approval are kept subscribed until they are approved, rejected or expired (open positions already were).
- Unchanged: the three indices and the strategy finder's approved stocks are always streamed (the index chains with 36 strikes), only the free slots rotate, subscription changes are incremental (only added or removed contracts), and the underlying prices of every stock are always streaming, so ranking uses fresh prices every scan (about 5 seconds). The AI scalper trades the indices only, so it was never affected by rotation.

## Dashboard additions (v82)

From a 28-point UI wish list, only the parts that were missing and useful for trading were added. The rest already existed or were left out on purpose.

- **Top tiles** (Live and Paper dashboards): trades today against the limit set in your settings (`MARKETAI_DAILY_TRADES`, no longer a fixed 5), risk left today (daily loss limit plus today's result), capital in use against risk capital, net result after charges, and whether the market is open.
- **Approval ticket**: shows the estimated result after brokerage and charges if the target is hit and if the stop-loss is hit (`CostModel`).
- **Live scan**: the agent line shows how many option contracts are being watched and the countdown to the next rotation (adaptive since v81).
- **Paper trades running now**: new "Open for" column in minutes.
- **Chart**: the trailing stop is drawn in amber on an open paper trade once it has moved from the first stop.
- Not added: a multi-factor score, RSI, Greeks/IV and market-depth panels, a bullish/bearish split. They would only display numbers the agent does not trade on.

# Independent trading providers — implementation and verification report

Baseline: `indian-options-scalping-agent-contracts(20261230-210926).zip` (inner `indian-options-scalping-agent` project). This is one patch against that source, not the previous December 30 patches. Scope: paper-trading provider selection, independent commodity strategy registry, safety and observability. It does not authorize live trading.

## Behavior

- Index and commodity selections are independent and persisted. OWN uses deterministic Java, CLAUDE selects, HYBRID retains local main and an independent Claude paper comparison. Commodity Claude is no longer just EMA-cross approval: existing approved families produce candidates on completed candles; Claude can choose a candidate or SKIP. It cannot invent an executable price, strategy or quantity. Candidate levels are anchored to a fresh executable fill; final admission rechecks data, stop/target, regime, costs, margin, risk and deadline. No fallback to OWN on remote failure.
- Index OFF stays OFF on selection. Provider changes invalidate main index pending results and commodity asynchronous requests. Open main positions retain deterministic exit management. Separate research accounts are excluded from main P&L; interrupted hybrid research positions are explicitly estimated, not verified.
- Existing commodity strategy registry, risk controls and ML trainer preserved. New commodity provider decisions and research trades are persisted; existing approved lab ML opinions are used as context, not automatically retrained on Claude outcomes. No new model is promoted.
- Shared **attempt** budget defaults: index 400, commodity 60, overall 460 actual trading-provider HTTP attempts per IST day (existing index scalp look limit still 60). Attempts are reserved durably before HTTP dispatch. Token counts and request latency are recorded; these are not a monetary budget or invoice. Other startup-configured external research providers are outside this ledger.
- Legacy approval is retained as a separately labelled advisory field and test hook; no independent executed legacy approval account. Exit and post-trade advice are nonbinding. No cross-commodity ranking or provider-specific live proof. Shared account-level simulated capital across index and commodity is not added. A complete rejected-opportunity counterfactual ledger, causal contribution for every agent, provider-specific ML training and grouped train/test leakage protection remain incomplete.

## Verification actually performed

- All 277 main Java sources compiled with Java 21 against the dependency JARs from the supplied project; standalone `ProviderIntegrationChecks` passed 30 assertions (H2 persisted provider state, nine combinations, OFF, 61 local evaluations, atomic attempt cap, restart, non-EMA candidate response parsing for BUY/SELL, invalid candidate/stop/confidence, deadline, higher timeframe completeness). These are offline state and schema checks, not a full market replay or a live API test.
- `node --check` passed on depth.js, commodity.js and provider-switches.js. Browser integration not exercised.
- Maven is not installed in the review environment; full JUnit suite not run. Run `mvn clean test` locally. No paid Claude API calls, no live orders and no broker connectivity test were made. No profitability claims.

## Checklist semantics

SOURCE = implementation present in the relevant source path (not proof of runtime operation). PARTIAL = scope or validation gap remains. NOT IMPLEMENTED = no new feature fulfilling the item. OFFLINE = specific state/schema fixture passed, not an end-to-end test. NOT RUN = regression requirement not verified. Overlapping requirements remain separate in the report; do not treat them as independent features. Items not explicitly covered are marked PARTIAL rather than presumed complete.


## Claude commodity decision engine (173 requirements)

| # | Requirement | Status | Limit / evidence |
|---:|---|---|---|
| 1 | Create an independent CommodityDecisionProvider abstraction. | SOURCE |  |
| 2 | Implement LocalCommodityDecisionProvider. | SOURCE |  |
| 3 | Implement ClaudeCommodityDecisionProvider. | SOURCE |  |
| 4 | Implement HybridCommodityDecisionProvider. | SOURCE |  |
| 5 | Connect the Commodity dashboard provider switch to this abstraction. | SOURCE |  |
| 6 | Remove commodity dependency on the index AiTrader provider selection. | SOURCE |  |
| 7 | Preserve the existing local commodity strategy. | SOURCE |  |
| 8 | Preserve the existing Claude TAKE/SKIP policy as a separately versioned research baseline. | PARTIAL | Legacy approval class retained; bundled approval is advisory. A separate executed legacy approval policy is not present. |
| 9 | Implement independent Claude commodity opportunity generation. | SOURCE |  |
| 10 | Do not require an existing EMA50 crossover before invoking Claude's independent strategy analysis. | SOURCE |  |
| 11 | Evaluate Claude only at appropriate completed-candle intervals. | SOURCE |  |
| 12 | Prevent duplicate evaluations of the same market snapshot. | SOURCE |  |
| 13 | Keep all commodity execution paper-only. | SOURCE |  |
| 14 | Create a structured CommodityMarketContext. | SOURCE |  |
| 15 | Include commodity, contract, expiry, tick size and lot size. | SOURCE |  |
| 16 | Include completed 5-minute candles. | SOURCE |  |
| 17 | Include completed 15-minute candles. | SOURCE |  |
| 18 | Include completed 30-minute and 60-minute candles. | SOURCE |  |
| 19 | Include EMA9, EMA20, EMA21 and EMA50 where available. | SOURCE |  |
| 20 | Include directional EMA slope. | SOURCE |  |
| 21 | Include EMA crossing frequency. | SOURCE |  |
| 22 | Include ATR and ADX. | SOURCE |  |
| 23 | Include RSI. | SOURCE |  |
| 24 | Include true futures VWAP. | SOURCE |  |
| 25 | Include previous-day high and low. | SOURCE |  |
| 26 | Include current-day high and low. | SOURCE |  |
| 27 | Include opening range and recent support/resistance. | SOURCE |  |
| 28 | Include market regime and volatility classification. | SOURCE |  |
| 29 | Include current price and percentage change. | SOURCE |  |
| 30 | Include relative volume and volume trends. | SOURCE |  |
| 31 | Include OI change and directional buildup. | SOURCE |  |
| 32 | Include available CVD and order-flow confirmation. | PARTIAL | Existing estimated flow snapshot reused, not new exchange-confirmed CVD. |
| 33 | Include bid/ask spread and executable market depth. | SOURCE |  |
| 34 | Include inventory-report and scheduled-event restrictions. | SOURCE |  |
| 35 | Include remaining trading-session duration. | SOURCE |  |
| 36 | Include recent verified commodity trade outcomes. | PARTIAL | Recent verified main-desk outcomes only. |
| 37 | Include historical performance by strategy and market regime. | PARTIAL | Recent main-desk groups, not complete lab history. |
| 38 | Include available approved ML predictions. | PARTIAL | Existing approved lab model opinions only, not a new Claude model. |
| 39 | Include remaining portfolio risk and relevant commodity restrictions. | PARTIAL | Main desk snapshot; no unified cross-market capital book. |
| 40 | Clearly mark unavailable or stale evidence. | SOURCE |  |
| 41 | Use only information available at the decision timestamp. | SOURCE |  |
| 42 | Limit and compress context appropriately to control API expenditure. | SOURCE |  |
| 43 | Implement Claude market-regime interpretation. | SOURCE |  |
| 44 | Implement bullish and bearish market evidence analysis. | SOURCE |  |
| 45 | Implement Claude technical strategy evaluation. | SOURCE |  |
| 46 | Implement Claude order-flow evidence interpretation. | SOURCE |  |
| 47 | Implement Claude commodity event-risk interpretation. | SOURCE |  |
| 48 | Implement independent strategy selection. | SOURCE |  |
| 49 | Implement opportunity ranking when multiple commodities qualify. | PARTIAL | Per-contract candidate selection; no global cross-commodity ranker. |
| 50 | Implement historical strategy-performance evaluation. | SOURCE |  |
| 51 | Implement Claude post-trade analysis. | SOURCE |  |
| 52 | Implement advisory exit analysis. | SOURCE |  |
| 53 | Reuse existing Java indicator calculations. | SOURCE |  |
| 54 | Reuse existing commodity strategy implementations. | SOURCE |  |
| 55 | Avoid making separate paid API calls for every agent when one structured request can perform the analysis. | SOURCE |  |
| 56 | Record which agent responsibilities were actually executed. | PARTIAL | Evidence and decisions recorded; no per-responsibility independent invocation ledger. |
| 57 | Record the supporting evidence for every Claude recommendation. | SOURCE |  |
| 58 | Allow Claude to evaluate EMA50 crossover opportunities. | SOURCE |  |
| 59 | Allow Claude to evaluate EMA pullbacks. | SOURCE |  |
| 60 | Allow Claude to evaluate VWAP reclaim and rejection. | SOURCE |  |
| 61 | Allow Claude to evaluate support and resistance breakouts. | SOURCE |  |
| 62 | Allow Claude to evaluate range reversals. | SOURCE |  |
| 63 | Allow Claude to evaluate open-interest buildup. | SOURCE |  |
| 64 | Allow Claude to evaluate order-flow momentum. | SOURCE |  |
| 65 | Allow Claude to evaluate liquidity sweeps. | SOURCE |  |
| 66 | Allow Claude to return SKIP when no suitable strategy exists. | SOURCE |  |
| 67 | Evaluate BUY and SELL independently. | SOURCE |  |
| 68 | Do not force Claude to select an EMA-cross strategy. | SOURCE |  |
| 69 | Require the selected strategy to belong to an approved strategy registry. | SOURCE |  |
| 70 | Validate the selected strategy's technical conditions using Java. | SOURCE |  |
| 71 | Validate Claude-proposed entry, stop and target against deterministic strategy rules. | SOURCE |  |
| 72 | Reject invented strategies, arbitrary price levels and invalid contracts. | SOURCE |  |
| 73 | Never allow Claude to determine final position size or override capital limits. | SOURCE |  |
| 74 | Preserve the existing commodity-wide daily loss restrictions. | SOURCE |  |
| 75 | Preserve market regime, EMA slope and whipsaw protections where applicable. | SOURCE |  |
| 76 | Define a strict CommodityDecision response schema. | SOURCE |  |
| 77 | Include decision: BUY, SELL or SKIP. | SOURCE |  |
| 78 | Include approved strategy identifier. | SOURCE |  |
| 79 | Include market regime assessment. | SOURCE |  |
| 80 | Include proposed entry zone. | SOURCE |  |
| 81 | Include proposed technical invalidation level. | SOURCE |  |
| 82 | Include proposed target. | SOURCE |  |
| 83 | Include supporting bullish evidence. | SOURCE |  |
| 84 | Include supporting bearish evidence. | SOURCE |  |
| 85 | Include missing or contradictory evidence. | SOURCE |  |
| 86 | Include confidence as a finite value between zero and one. | SOURCE |  |
| 87 | Include setup expiration timestamp. | SOURCE |  |
| 88 | Include a concise decision explanation. | SOURCE |  |
| 89 | Include provider, model, generation and opportunity identifier. | PARTIAL | Provider/model/generation/opportunity stored by host, not trusted model output. |
| 90 | Reject malformed, expired or unsupported responses. | SOURCE |  |
| 91 | Do not interpret self-reported Claude confidence as a calibrated probability of winning. | SOURCE |  |
| 92 | Do not silently fall back to Own Agents after Claude failure. | SOURCE |  |
| 93 | Capture the commodity provider generation before making a request. | SOURCE |  |
| 94 | Reject outdated responses after provider switching. | SOURCE |  |
| 95 | Enforce strict response deadlines. | SOURCE |  |
| 96 | Revalidate the selected contract before execution. | SOURCE |  |
| 97 | Revalidate the complete technical setup. | SOURCE |  |
| 98 | Revalidate current market regime. | SOURCE |  |
| 99 | Revalidate entry price, stop and target. | SOURCE |  |
| 100 | Revalidate inventory events and market hours. | SOURCE |  |
| 101 | Revalidate spread, depth and executable quantity. | SOURCE |  |
| 102 | Recalculate realistic execution costs. | SOURCE |  |
| 103 | Recalculate net reward-to-risk. | SOURCE |  |
| 104 | Apply existing capital and margin restrictions. | SOURCE |  |
| 105 | Apply aggregate portfolio risk restrictions. | SOURCE |  |
| 106 | Apply commodity-wide daily losing-trade limits. | SOURCE |  |
| 107 | Apply consecutive-loss restrictions. | SOURCE |  |
| 108 | Apply correlated commodity exposure restrictions. | SOURCE |  |
| 109 | Reserve risk atomically before recording a paper trade. | SOURCE |  |
| 110 | Keep final execution authority deterministic. | SOURCE |  |
| 111 | Keep mandatory stop-loss, target and emergency exits independent from Claude. | SOURCE |  |
| 112 | Preserve existing open positions during provider switching. | SOURCE |  |
| 113 | Implement independent Own Agent and Claude decisions from the same market snapshot. | PARTIAL | Same candle context; local main and remote research have separate fills, but local selection is visible in the advisory input. |
| 114 | Preserve identical market data availability timestamps. | SOURCE |  |
| 115 | Record different decision latencies. | PARTIAL | Claude latency recorded; local latency uses existing instrumentation. |
| 116 | Simulate realistic execution after each decision becomes available. | SOURCE |  |
| 117 | Preserve independent strategy selection and exit assumptions. | PARTIAL | Independent strategy selection; deterministic common desk exits, not all lab exit variations. |
| 118 | Assign common opportunity identifiers where genuinely comparable. | PARTIAL | Snapshot ID is shared; exact counterfactual opportunities may differ. |
| 119 | Record opportunities selected only by Own Agents. | PARTIAL | Reports own-only fills, not all own-only decisions. |
| 120 | Record opportunities selected only by Claude. | PARTIAL | Reports Claude-only fills, not all Claude-only decisions. |
| 121 | Record opportunities selected by both. | PARTIAL | Both fills compared, not all joint decisions. |
| 122 | Record opportunities rejected by both. | PARTIAL | No exhaustive joint rejection ledger. |
| 123 | Prevent duplicate experimental trades from entering actual portfolio totals. | SOURCE |  |
| 124 | Compare net expectancy, profit factor, drawdown and win rate. | SOURCE |  |
| 125 | Measure missed profitable trades and avoided losses. | PARTIAL | Unavailable counterfactuals not valued; cannot measure all missed gains/avoided losses. |
| 126 | Include actual Claude API expenditure. | PARTIAL | Tokens and attempts measured; actual invoiced expenditure not available. |
| 127 | Distinguish matched comparisons from independent opportunity generation. | PARTIAL | Comparison labelled common snapshot, not causal. |
| 128 | Preserve existing laboratory strategy accounts. | SOURCE |  |
| 129 | Separate Own Agent, Claude and Hybrid trade attribution. | PARTIAL | Commodity host attribution present; full index metadata incomplete. |
| 130 | Separate incompatible strategy and provider versions. | PARTIAL | Commodity versions distinct; no general provider-specific dataset migration. |
| 131 | Preserve automatic ML training. | SOURCE |  |
| 132 | Record verified provider-specific trade outcomes. | PARTIAL | Provider-specific commodity trades retained; no new Claude training dataset. |
| 133 | Prevent duplicate opportunity leakage into training and validation. | NOT IMPLEMENTED | No cross-provider grouped train/test split implemented. |
| 134 | Implement daily Claude commodity performance reviews. | PARTIAL | Daily deterministic provider report plus advisory text; no scheduled dedicated daily Claude review. |
| 135 | Implement structured post-trade loss analysis. | PARTIAL | Existing post-trade analysis plus advisory text; not full provider-specific new loss taxonomy. |
| 136 | Measure incremental contribution of Claude strategy selection. | PARTIAL | Verified common-snapshot fill differences only. |
| 137 | Measure incremental contribution of Claude approval filtering. | PARTIAL | Bundled legacy approval advisory recorded; no full causal comparison. |
| 138 | Measure decision latency and missed execution opportunities. | PARTIAL | Latency and rejection reason recorded, missed executions not fully quantified. |
| 139 | Measure API expenditure relative to trading performance. | PARTIAL | Usage available; monetary billing not available. |
| 140 | Do not automatically change strategy parameters after a single losing session. | SOURCE |  |
| 141 | Keep adaptive strategy recommendations advisory until validated. | SOURCE |  |
| 142 | Add an independent Commodity Own Agents / Claude / Hybrid switch. | SOURCE |  |
| 143 | Display the actual active commodity decision provider. | SOURCE |  |
| 144 | Display the active Claude model. | SOURCE |  |
| 145 | Display the latest Claude commodity market analysis. | SOURCE |  |
| 146 | Display bullish and bearish evidence. | SOURCE |  |
| 147 | Display the selected strategy and direction. | SOURCE |  |
| 148 | Display BUY, SELL or SKIP decisions. | PARTIAL | Proposed BUY/SELL/SKIP preserved; display shows execution state and candidate fields. |
| 149 | Display proposed versus validated entry, stop and target. | SOURCE |  |
| 150 | Display final rejection reasons. | SOURCE |  |
| 151 | Display provider-specific agent activity. | PARTIAL | Decision evidence available, not every separate agent invocation. |
| 152 | Display pending requests and expired responses. | SOURCE |  |
| 153 | Display actual API calls, tokens, latency and failures. | PARTIAL | Attempts, tokens, latency, failures; billed cost unavailable. |
| 154 | Display Own Agent versus Claude performance. | PARTIAL | Commodity daily separate results and matched fills; index attribution partial. |
| 155 | Display independent laboratory performance. | SOURCE |  |
| 156 | Display all mandatory portfolio restrictions. | SOURCE |  |
| 157 | Test independent Claude signal generation without an EMA50 crossover. | NOT RUN | Requires regression or runtime verification. |
| 158 | Test Claude strategy selection in trending and sideways markets. | NOT RUN | Requires regression or runtime verification. |
| 159 | Test independent BUY and SELL proposals. | OFFLINE | State/schema fixture only; full desk/market integration not established. |
| 160 | Test invalid strategy identifiers and malformed responses. | OFFLINE | State/schema fixture only; full desk/market integration not established. |
| 161 | Test missing market data. | NOT RUN | Requires regression or runtime verification. |
| 162 | Test response deadlines. | OFFLINE | State/schema fixture only; full desk/market integration not established. |
| 163 | Test provider switching during outstanding requests. | NOT RUN | Requires regression or runtime verification. |
| 164 | Test independent Index and Commodity switches. | OFFLINE | State/schema fixture only; full desk/market integration not established. |
| 165 | Test final technical setup invalidation. | NOT RUN | Requires regression or runtime verification. |
| 166 | Test daily loss, margin and portfolio risk restrictions. | NOT RUN | Requires regression or runtime verification. |
| 167 | Test mandatory exits during Claude API failure. | NOT RUN | Requires regression or runtime verification. |
| 168 | Test hybrid comparisons and duplicate opportunity handling. | NOT RUN | Requires regression or runtime verification. |
| 169 | Test provider-specific performance and ML attribution. | NOT RUN | Requires regression or runtime verification. |
| 170 | Test restart persistence. | NOT RUN | Requires regression or runtime verification. |
| 171 | Execute the complete Maven regression suite. | NOT RUN | Requires regression or runtime verification. |
| 172 | Verify dashboard integration. | NOT RUN | Requires regression or runtime verification. |
| 173 | Verify automatic ML functionality. | NOT RUN | Requires regression or runtime verification. |


## Independent index/commodity switches (75 requirements)

| # | Requirement | Status | Limit / evidence |
|---:|---|---|---|
| 1 | Create an independent provider configuration for Index Options. | SOURCE |  |
| 2 | Create an independent provider configuration for Commodity Trading. | SOURCE |  |
| 3 | Support LOCAL, CLAUDE and HYBRID for each trading system. | SOURCE |  |
| 4 | Default both providers to LOCAL. | SOURCE |  |
| 5 | Maintain separate atomic provider states. | SOURCE |  |
| 6 | Maintain separate provider generation IDs. | SOURCE |  |
| 7 | Persist both provider selections independently across application restarts. | SOURCE |  |
| 8 | Migrate the existing shared provider configuration safely. | PARTIAL | Existing index selection retained; commodity defaults OWN independently, intentionally not copied from old shared switch. |
| 9 | Do not change one provider when switching the other. | SOURCE |  |
| 10 | Connect the Index Options switch to the normal index scalper and applicable index decision components. | SOURCE |  |
| 11 | Explicitly identify which index research strategies remain independent of the provider selection. | PARTIAL | Main scalp routes; not every separately configured research service is inventoried. |
| 12 | Maintain separate index pending requests and setup queues. | SOURCE |  |
| 13 | Invalidate outdated index requests when the index provider changes. | SOURCE |  |
| 14 | Maintain separate index Claude call counters and cooldowns. | SOURCE |  |
| 15 | Maintain separate index provider performance statistics. | PARTIAL | Existing strategy-version research statistics, not full provider ledger. |
| 16 | Preserve existing order-flow, VWAP, EMA and strategy laboratory research. | SOURCE |  |
| 17 | Ensure commodity provider changes do not interrupt index trading. | SOURCE |  |
| 18 | Connect the Commodity switch to CommodityDesk and CommodityClaude. | SOURCE |  |
| 19 | Remove commodity dependency on the shared AiTrader provider selection. | SOURCE |  |
| 20 | Maintain independent commodity Claude request queues. | SOURCE |  |
| 21 | Invalidate pending commodity approvals when the commodity provider changes. | SOURCE |  |
| 22 | Maintain separate commodity Claude call counters and cooldowns. | SOURCE |  |
| 23 | Maintain separate commodity provider performance statistics. | PARTIAL | Daily commodity provider report; legacy labels may be ambiguous. |
| 24 | Preserve commodity market-regime checks. | SOURCE |  |
| 25 | Preserve EMA slope and whipsaw protection. | SOURCE |  |
| 26 | Preserve commodity-wide daily loss limits. | SOURCE |  |
| 27 | Preserve commodity portfolio capital, margin and risk restrictions. | SOURCE |  |
| 28 | Preserve independent commodity laboratory research. | SOURCE |  |
| 29 | Ensure index provider changes do not interrupt commodity trading. | SOURCE |  |
| 30 | Clearly distinguish Claude commodity approval filtering from independent Claude strategy generation. | SOURCE |  |
| 31 | Capture provider and generation ID when each evaluation begins. | SOURCE |  |
| 32 | Reject outdated asynchronous responses. | SOURCE |  |
| 33 | Revalidate the appropriate provider generation before final execution. | SOURCE |  |
| 34 | Prevent old Claude responses from becoming Own Agent trades. | SOURCE |  |
| 35 | Prevent silent fallback to another provider. | SOURCE |  |
| 36 | Enforce request deadlines independently. | SOURCE |  |
| 37 | Validate Claude responses and confidence values strictly. | SOURCE |  |
| 38 | Revalidate technical setups immediately before execution. | SOURCE |  |
| 39 | Preserve existing open positions when either provider changes. | SOURCE |  |
| 40 | Keep deterministic exit management independent from provider selection. | SOURCE |  |
| 41 | Keep trading mode independent from provider selection. | SOURCE |  |
| 42 | Never activate an OFF trading system by selecting Claude. | SOURCE |  |
| 43 | Preserve the global emergency stop. | SOURCE |  |
| 44 | Preserve shared account-level capital and exposure restrictions. | PARTIAL | Existing per-market limits retained; no shared cross-market simulated capital reservation. |
| 45 | Maintain separate index and commodity evaluation counters. | SOURCE |  |
| 46 | Do not count local evaluations against paid Claude limits. | SOURCE |  |
| 47 | Implement a shared overall Claude API expenditure limit. | PARTIAL | Atomic shared attempt cap, not a hard dollar expenditure cap. |
| 48 | Record actual API requests, token usage, failures and latency separately. | SOURCE |  |
| 49 | Record provider, model and strategy version on every trade. | PARTIAL | Commodity host metadata; index version grouping, not universal per-trade model/generation. |
| 50 | Separate provider-specific trading memory. | SOURCE |  |
| 51 | Separate incompatible ML training outcomes. | PARTIAL | Existing lab version isolation preserved; provider-specific new training datasets missing. |
| 52 | Compare Own Agents and Claude using matched paper opportunities. | PARTIAL | Common-snapshot research fills, not exhaustive paired decisions. |
| 53 | Calculate provider-specific net P&L, expectancy, drawdown and profit factor. | PARTIAL | Commodity daily net/PF/DD/expectancy; full index provider report missing. |
| 54 | Include API expenditure in contribution reporting. | PARTIAL | Tokens/attempts recorded; no actual invoice or dollar-adjusted performance. |
| 55 | Preserve automatic ML training without manual Python commands. | SOURCE |  |
| 56 | Add an Index Options provider switch to the index dashboard. | SOURCE |  |
| 57 | Add a Commodity provider switch to the commodity dashboard. | SOURCE |  |
| 58 | Display both switches in the Own Agents dashboard. | SOURCE |  |
| 59 | Clearly display the currently selected provider for each trading system. | SOURCE |  |
| 60 | Display independent API health, call limits and pending requests. | SOURCE |  |
| 61 | Display provider-specific P&L and agent contribution. | PARTIAL | Commodity reports present; index per-provider contribution not complete. |
| 62 | Display independent trading status. | SOURCE |  |
| 63 | Clearly identify observational, advisory and mandatory decision agents. | PARTIAL | Commodity mode labels; no comprehensive per-agent authority matrix. |
| 64 | Prevent stale dashboard responses from overwriting a newer provider selection. | SOURCE |  |
| 65 | Test all nine combinations of LOCAL, CLAUDE and HYBRID. | OFFLINE | State/schema fixture only; full desk/market integration not established. |
| 66 | Test switching the index provider while commodity trades are active. | NOT RUN | Requires regression or runtime verification. |
| 67 | Test switching the commodity provider while index trades are active. | NOT RUN | Requires regression or runtime verification. |
| 68 | Test simultaneous provider changes. | NOT RUN | Requires regression or runtime verification. |
| 69 | Test outdated asynchronous responses for both trading systems. | NOT RUN | Requires regression or runtime verification. |
| 70 | Test independent provider persistence after restart. | OFFLINE | State/schema fixture only; full desk/market integration not established. |
| 71 | Test independent API call limits and shared expenditure limits. | OFFLINE | State/schema fixture only; full desk/market integration not established. |
| 72 | Test switching while either trading system is OFF. | OFFLINE | State/schema fixture only; full desk/market integration not established. |
| 73 | Test mandatory exits during provider changes and API failures. | NOT RUN | Requires regression or runtime verification. |
| 74 | Test shared portfolio risk restrictions and emergency stop. | NOT RUN | Requires regression or runtime verification. |
| 75 | Execute the complete Maven regression suite. | NOT RUN | Requires regression or runtime verification. |


## Shared provider safety (90 requirements)

| # | Requirement | Status | Limit / evidence |
|---:|---|---|---|
| 1 | Represent the selected provider using an immutable provider configuration containing provider, model, credentials reference and generation ID. | PARTIAL | Commodity immutable selection; index generation guarded by locks but legacy provider fields remain. |
| 2 | Update provider configuration atomically. | SOURCE |  |
| 3 | Capture the provider generation at the beginning of every trading evaluation. | PARTIAL | Main index/commodity paths guarded, not every auxiliary AI job. |
| 4 | Attach provider generation to all asynchronous index and commodity requests. | SOURCE |  |
| 5 | Reject responses belonging to an outdated provider generation. | SOURCE |  |
| 6 | Revalidate provider generation immediately before final trade admission. | SOURCE |  |
| 7 | Cancel outstanding provider requests where possible. | SOURCE |  |
| 8 | Clear pending index setups when switching providers. | SOURCE |  |
| 9 | Clear pending commodity Claude verdicts when switching providers. | SOURCE |  |
| 10 | Invalidate old order-flow retries and queued research comparisons where appropriate. | PARTIAL | Index pending/comparison contexts cleared; independent flow research retries not universally reset. |
| 11 | Never allow an old Claude response to become an Own Agent trade. | SOURCE |  |
| 12 | Never allow an Own Agent decision to be recorded as a Claude trade. | SOURCE |  |
| 13 | Prevent old Claude approvals from being reused after switching OWN → CLAUDE again. | SOURCE |  |
| 14 | Preserve existing open positions and deterministic exit management. | SOURCE |  |
| 15 | Persist provider changes reliably and expose persistence failures. | PARTIAL | Commodity journal fail-closed; index startup restore error handling remains incomplete. |
| 16 | Keep decision provider and trading mode independent. | SOURCE |  |
| 17 | Remove automatic OFF-to-SHADOW activation when selecting Claude. | SOURCE |  |
| 18 | Do not allow provider switching to override emergency-stop restrictions. | SOURCE |  |
| 19 | Keep Own Agent decisions paper-only. | SOURCE |  |
| 20 | Ensure selecting Own Agents cannot accidentally leave an unintended automatic live execution path active. | PARTIAL | Own mode cannot arm AI LIVE; other explicit broker paths remain independent. |
| 21 | Require explicit live-trading authorization separately from provider selection. | PARTIAL | Existing explicit LIVE confirmation retained; no new provider-specific approval. |
| 22 | Bind live-trading approval and shadow proof to the correct provider and strategy version. | PARTIAL | Provider-specific live proof not implemented; keep live disabled. |
| 23 | Keep deterministic risk checks mandatory for all providers. | SOURCE |  |
| 24 | Separate local strategy evaluations from paid Claude evaluations. | SOURCE |  |
| 25 | Do not count free local evaluations against Claude's daily call allowance. | SOURCE |  |
| 26 | Maintain separate provider cooldown and evaluation counters. | PARTIAL | Index local/paid counters separate; no new per-provider local cooldown ledger. |
| 27 | Preserve shared portfolio risk and trade-count restrictions across provider changes. | SOURCE |  |
| 28 | Reserve API call budget atomically before dispatching requests. | SOURCE |  |
| 29 | Account for failed requests and retries in request-attempt monitoring. | SOURCE |  |
| 30 | Persist daily API usage across application restarts. | SOURCE |  |
| 31 | Report actual API calls, successful responses, failed responses, latency and token usage. | PARTIAL | Actual trading-provider HTTP attempts, tokens and latency recorded; successes mean HTTP/JSON transport success, not always valid trade. |
| 32 | Display whether Claude is unavailable because of the key, network, model, credits or call limit. | PARTIAL | Errors exposed; not a full classification of credits/network/model failure for every route. |
| 33 | Enforce the configured Claude response deadline using actual request and response timestamps. | SOURCE |  |
| 34 | Reject every response received after the deadline. | SOURCE |  |
| 35 | Remove inconsistent 45-second versus 120-second response validity behaviour. | SOURCE |  |
| 36 | Validate Claude decision values strictly as TAKE or SKIP. | SOURCE |  |
| 37 | Validate confidence as a finite number between zero and one. | SOURCE |  |
| 38 | Treat missing, malformed, low-confidence and expired responses as SKIP. | SOURCE |  |
| 39 | Never silently fall back to Own Agents after a failed Claude request. | SOURCE |  |
| 40 | Recalculate the current commodity setup before acting on Claude's approval. | PARTIAL | New independent path revalidates; legacy approval hook retained for tests, not production execution. |
| 41 | Recalculate current market regime and EMA confirmation. | SOURCE |  |
| 42 | Verify that the original contract and signal identifiers remain valid. | SOURCE |  |
| 43 | Recalculate trading hours and inventory restrictions. | SOURCE |  |
| 44 | Verify that the original stop and setup have not already been invalidated. | SOURCE |  |
| 45 | Revalidate final quote freshness, depth and executable quantity. | SOURCE |  |
| 46 | Recalculate costs, net reward-to-risk and portfolio risk. | SOURCE |  |
| 47 | Reject materially changed opportunities. | SOURCE |  |
| 48 | Record original Claude approval, final execution validation and actual decision provider. | SOURCE |  |
| 49 | Provide explicit OWN, CLAUDE and HYBRID modes. | SOURCE |  |
| 50 | Ensure pure OWN mode does not generate paid Claude requests. | SOURCE |  |
| 51 | Clearly identify which agents are controlled by the provider switch. | PARTIAL | Main switches labelled; full component inventory incomplete. |
| 52 | Clearly identify separately configured analysis and research providers. | PARTIAL | Analysis/research providers are still startup settings. |
| 53 | Display the active provider, model, trading mode and provider generation. | SOURCE |  |
| 54 | Display pending provider requests and expired responses. | SOURCE |  |
| 55 | Display API health separately from API key availability. | PARTIAL | Key status vs last error; no active separate connectivity probe for commodity. |
| 56 | Display actual Claude failure reasons instead of generic unavailable messages. | PARTIAL | HTTP code and generic failure; not full provider diagnostics. |
| 57 | Prevent stale dashboard responses from overwriting a newer provider selection. | SOURCE |  |
| 58 | Display a clear confirmation after a successful provider change. | SOURCE |  |
| 59 | Record provider, model, configuration and strategy version on every trade. | PARTIAL | Commodity full metadata, index strategy version, not every trade model/generation. |
| 60 | Separate Own Agent and Claude recent-trade memory. | SOURCE |  |
| 61 | Separate provider-specific ML labels and outcome datasets. | PARTIAL | No new Claude training pipeline; existing automatic ML preserved. |
| 62 | Preserve common market opportunity identifiers. | PARTIAL | Commodity common snapshot ID; index compare context IDs existing. |
| 63 | Implement independent HYBRID paper comparisons using identical market snapshots. | PARTIAL | Independent hybrid research implemented for main paths; not exhaustive opportunity universe. |
| 64 | Compare Own Agents and Claude decisions without placing duplicate real orders. | SOURCE |  |
| 65 | Include Claude latency in realistic execution comparisons. | SOURCE |  |
| 66 | Calculate provider-specific P&L, expectancy, profit factor and drawdown. | PARTIAL | Commodity metrics present, comprehensive index per-provider metrics missing. |
| 67 | Measure missed profitable trades and avoided losses. | PARTIAL | Matched verified fills only; no full rejected-outcome counterfactuals. |
| 68 | Measure incremental contribution after trading costs and API expenditure. | PARTIAL | No actual billed cost or dollar-adjusted expectancy. |
| 69 | Separate individual research results from actual portfolio performance. | SOURCE |  |
| 70 | Preserve existing agent-intelligence and commodity-intelligence dashboards. | SOURCE |  |
| 71 | Retain automatic ML training. | SOURCE |  |
| 72 | Do not automatically promote a provider based on one profitable day. | SOURCE |  |
| 73 | Test switching providers while the application is idle. | NOT RUN | Requires regression or runtime verification. |
| 74 | Test switching while an index decision is in progress. | NOT RUN | Requires regression or runtime verification. |
| 75 | Test switching while a commodity Claude request is pending. | NOT RUN | Requires regression or runtime verification. |
| 76 | Test old Claude TAKE and SKIP responses arriving after switching to OWN. | NOT RUN | Requires regression or runtime verification. |
| 77 | Test switching OWN → CLAUDE → OWN → CLAUDE rapidly. | NOT RUN | Requires regression or runtime verification. |
| 78 | Test late and malformed Claude responses. | OFFLINE | State/schema fixture only; full desk/market integration not established. |
| 79 | Test confidence values outside the zero-to-one range. | OFFLINE | State/schema fixture only; full desk/market integration not established. |
| 80 | Test switching to Claude after more than 60 local evaluations. | OFFLINE | State/schema fixture only; full desk/market integration not established. |
| 81 | Test simultaneous requests at the API call limit. | OFFLINE | State/schema fixture only; full desk/market integration not established. |
| 82 | Test provider changes while trading mode is OFF. | OFFLINE | State/schema fixture only; full desk/market integration not established. |
| 83 | Test provider changes while emergency stop is active. | NOT RUN | Requires regression or runtime verification. |
| 84 | Test provider changes with existing open positions. | NOT RUN | Requires regression or runtime verification. |
| 85 | Test mandatory exits during Claude network failure. | NOT RUN | Requires regression or runtime verification. |
| 86 | Test provider persistence and API usage after restart. | OFFLINE | State/schema fixture only; full desk/market integration not established. |
| 87 | Test provider-specific strategy version and ML attribution. | NOT RUN | Requires regression or runtime verification. |
| 88 | Test commodity regime invalidation while waiting for Claude. | NOT RUN | Requires regression or runtime verification. |
| 89 | Test contract changes during pending commodity requests. | NOT RUN | Requires regression or runtime verification. |
| 90 | Run the complete Maven regression suite and dashboard integration tests. | NOT RUN | Requires regression or runtime verification. |


Checklist totals: SOURCE: 223, PARTIAL: 68, NOT IMPLEMENTED: 1, NOT RUN: 32, OFFLINE: 14.

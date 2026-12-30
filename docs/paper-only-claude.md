# Claude main-paper-only policy

Baseline: indian-options-scalping-agent-contracts(20261230-223101).zip.

Both selectors allow OWN and CLAUDE; old HYBRID configuration is treated as OWN. A provider selection never enables a stopped desk. AI trader LIVE mode is refused. The two remaining Anthropic HTTP call sites are the index main paper scalper and the commodity main desk. All legacy paid crew, judge, idea, comparison, exit, research and connection-test calls are disabled. Existing local exit advice is observational; mandatory exits are unaffected. Existing investment OpenAI path is not changed into a Claude path (OpenAI is a separate service).

## Requirements

| Requested items | Implementation | Verification / limitation |
|---|---|---|
| 1–5 | Independent selectors, paper-only routes, HYBRID rejected, old configuration migrated | Four switch combinations, OFF and LIVE restrictions checked offline |
| 6–10 | Local lab paths; no paid research/ML/backtest or legacy comparative requests | Source inspection and compile; not an instrumented full application replay |
| 11–12 | Existing local post-trade analysis, deterministic exits, local exit advice and crew scans | Existing agent/commodity standalone checks passed |
| 13–15 | One structured request; index approved local candidate; commodity multiple existing approved BUY/SELL families, not EMA-only | Non-EMA response validation checked; runtime candidate frequency unknown |
| 16–20 | Freshness, technical candidate, execution, capital, loss, time, mode, emergency and portfolio preflight; recheck before dispatch/admission | Existing commodity risk tests pass; actual session and broker-feed integration untested |
| 21–24 | Stable opportunity key, persistent atomic attempt reservation; defaults 30 index / 30 commodity / 60 combined | Duplicate/restart and concurrent cap checks pass |
| 25–26 | Counts, failures, in/out tokens, model-level usage, estimated standard token charges | Cost math and missing usage checked; estimate not provider invoice |

The index preflight intentionally uses the current local selector's first eligible candidate and constrains the Claude response to that option and direction. It does not search all lower-ranked candidates after a downstream failure. It conservatively blocks new paid requests while a correlated normal index position is open or a same-day outcome is unknown. Separate lab experiments may continue on local rules. The patch does not establish a combined index/commodity capital pool or disable unrelated manual broker controls. Claude's model access and market profitability are unverified.

## Configuration

* `AI_INDEX_API_ATTEMPTS=30`
* `AI_COMMODITY_API_ATTEMPTS=30`
* `AI_TOTAL_API_ATTEMPTS=60`
* `AI_CLAUDE_MODEL_PRICES=model=inputUSDPerMillion:outputUSDPerMillion;other-model=inputUSDPerMillion:outputUSDPerMillion`

Use the actual requested model identifiers and current rates from your Anthropic account. Blank/unknown rates, failed requests and missing token usage make the total estimate unavailable; known token costs can still be inspected via the API. Requests are capped, not actual monetary expenditure. Failed attempts count toward the cap. No automatic paid retries. Existing persisted use is preserved; environment overrides of attempt limits remain effective. Index HTTP wait capped at 30 seconds, commodity at 45 seconds. No paid connection test.

## Tredye-noti research

`docs/ORDER_BLOCK_BACKTEST.md` in the supplied Tredye project reported 40,258 equity observations: 1.5R gross +0.001% and net -0.049% per trade at 0.05% costs. Its selected fresh/VWAP-aligned variant (5,928 observations) reported +0.022% gross, -0.028% net at the same costs. This is not evidence of a positive net edge in VINIX derivatives. The new `OrderBlockContext` is a lightweight independent price-zone implementation, not a verbatim port. Completed continuous session candles, displacement confirmation, invalidation, distance, age, retest count and normalized width are reported. Index evidence uses normal candle range; commodity evidence uses ATR. It is advisory context only, not an entry trigger, score bonus, mandatory rule, or new paid request. The existing flow tracker is not replaced. Further paired net-cost-aware research is needed before promoting a filter.

## Tests performed

* Compiled all 279 main Java source files using JDK 21 and the dependencies packaged in the supplied ZIP.
* ProviderIntegrationChecks: 37 assertions passed (including H2 deduplication, budget, cost, provider selection, response validation and price-zone evidence).
* CommodityIntelligenceChecks and AgentIntelligenceChecks: passed.
* JavaScript syntax check for provider-switches.js and commodity.js: passed.
* Full Maven suite, browser dashboard, live market replay and real Claude connectivity: not executed; Maven unavailable. No paid Claude calls or broker orders made.

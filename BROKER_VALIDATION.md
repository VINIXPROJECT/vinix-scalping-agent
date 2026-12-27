# Broker integration preview
Live approval remains locked. This build adds read-only order stream and account dashboard plus isolated sandbox BUY/SELL limit payload submission. It does not implement live order placement, automatic exits, durable fill reconciliation or ownership recovery. Do not use it to manage live positions.

Set UPSTOX_SANDBOX_TOKEN to a separate sandbox token. POST /api/v1/broker/sandbox/order with JSON {"instrument":"NSE_FO|<actual sandbox key>","quantity":<valid lot quantity>,"price":<valid tick price>,"side":"BUY","confirmation":"SANDBOX ONLY"}. SELL is also accepted for sandbox payload tests. No automatic retries. Check the sandbox response and broker portal. Never supply live token. Sandbox support for other APIs is not assumed.

Run mvn clean test, then mvn spring-boot:run. Verify funds, positions, orders, and stream status in dashboard. Test token expiry, disconnect and reconnect. No authenticated tests were run in the build environment. Before live enablement implement persisted intents, reconciliation by order ID/tag, partial fills, position ownership, exchange session/holiday checks, broker-native protection, and recovery tests.

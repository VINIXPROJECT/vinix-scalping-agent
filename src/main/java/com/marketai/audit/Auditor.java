package com.marketai.audit;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Supplier;

/**
 * Pre-trade audit gate. Pure logic: give it data, get PASS/WARN/BLOCK per check plus an exact trade plan.
 * Any check that throws becomes a BLOCK (fail closed). A single BLOCK means no recommendation.
 */
public final class Auditor {
    private static final String DATA = "DATA", HIST = "HISTORY", LIVE = "LIVE", EVENT = "EVENTS", RISK = "RISK";
    private final AuditConfig cfg;

    public Auditor(AuditConfig cfg) { this.cfg = cfg; }

    public AuditReport audit(AuditInputs in) {
        var checks = new ArrayList<Check>();
        checks.addAll(safe(DATA, () -> dataIntegrity(in)));
        checks.addAll(safe(HIST, () -> historical(in)));
        checks.addAll(safe(LIVE, () -> live(in)));
        checks.addAll(safe(EVENT, () -> events(in)));
        checks.addAll(safe(RISK, () -> risk(in)));
        String plan;
        try { plan = plan(in); } catch (RuntimeException e) { plan = ""; checks.add(Check.block(RISK, "plan", "Could not build an exact trade plan: " + e)); }
        return AuditReport.of(in.instrumentKey(), in.symbol(), in.underlyingSymbol(), checks, plan, in.now());
    }

    private static List<Check> safe(String category, Supplier<List<Check>> s) {
        try { return s.get(); }
        catch (RuntimeException e) {
            return List.of(Check.block(category, "internal-error", "Check failed and was treated as BLOCK: " + e));
        }
    }

    /** Buying shares (intraday) instead of an option. */
    private static boolean shares(AuditInputs in) { return "EQ".equalsIgnoreCase(in.optionType()); }

    private CostModel cost(AuditInputs in) { return shares(in) ? CostModel.equityIntraday() : cfg.cost; }

    private static List<Ohlcv> nz(List<Ohlcv> l) { return l == null ? List.of() : l; }

    private static String f(String fmt, Object... a) { return String.format(Locale.ROOT, fmt, a); }

    private static String hhmm(int minuteOfDay) { return f("%02d:%02d", minuteOfDay / 60, minuteOfDay % 60); }

    // ---------------------------------------------------------------- EXACT PLAN
    /** Entry limit, stop, target, quantity, time stop and the underlying level that invalidates the idea. */
    private String plan(AuditInputs in) {
        if (in.quantity() < 1 || !(in.entry() > 0)) return "";
        int lots = in.quantity() / Math.max(1, in.lotSize());
        boolean ce = !in.optionType().equalsIgnoreCase("PE"); // CE and EQ (shares) are long
        int now = Candles.minuteOfDay(in.now());
        int exitBy = in.timeStopMinute() > 0 ? in.timeStopMinute() : Math.min(now + cfg.timeStopMinutes, cfg.squareOffMinute);
        String invalidation = "";
        var m5 = Candles.aggregate(nz(in.underlyingMinutes()), 5, in.now());
        if (in.hasUnderlyingLevels()) {
            invalidation = f("; exit at once if %s %s %.2f (setup stop) or %s %.2f (setup target)", in.underlyingSymbol(),
                    ce ? "falls to" : "rises to", in.underlyingStop(), ce ? "reaches" : "falls to", in.underlyingTarget());
        } else if (m5.size() >= 21) {
            double e20 = Candles.ema(Candles.closes(m5), 20);
            invalidation = f("; exit early if %s closes a 5-minute candle %s %.2f (5-min EMA20)",
                    in.underlyingSymbol(), ce ? "below" : "above", e20);
        }
        double risk = (in.entry() - in.stop()) * in.quantity(), reward = (in.target() - in.entry()) * in.quantity();
        if (shares(in))
            return f("BUY %d shares of %s (intraday), LIMIT %.2f (do not chase above it); STOP-LOSS %.2f; TARGET %.2f; "
                            + "gross risk INR %.0f, gross reward INR %.0f; time stop %s IST%s",
                    in.quantity(), in.underlyingSymbol(), in.entry(), in.stop(), in.target(), risk, reward, hhmm(exitBy), invalidation);
        return f("BUY %d (%d lot%s x %d) %s, LIMIT %.2f (do not chase above it); STOP-LOSS %.2f; TARGET %.2f; "
                        + "gross risk INR %.0f, gross reward INR %.0f; time stop %s IST%s",
                in.quantity(), lots, lots == 1 ? "" : "s", in.lotSize(), in.symbol(), in.entry(), in.stop(), in.target(),
                risk, reward, hhmm(exitBy), invalidation);
    }

    // ---------------------------------------------------------------- 1. DATA INTEGRITY
    private List<Check> dataIntegrity(AuditInputs in) {
        var out = new ArrayList<Check>();
        if (!in.tickFresh()) {
            out.add(Check.block(DATA, "live-tick", "No fresh live tick (missing or older than 5 s)"));
        } else if (!(in.bid() > 0 && in.ask() >= in.bid() && in.ltp() > 0)) {
            out.add(Check.block(DATA, "live-tick", "Invalid bid/ask/ltp"));
        } else {
            double spread = (in.ask() - in.bid()) / in.ask() * 100;
            if (spread > cfg.maxSpreadPct) out.add(Check.block(DATA, "spread", f("Spread %.2f%% exceeds %.2f%%", spread, cfg.maxSpreadPct)));
            else if (spread > cfg.warnSpreadPct) out.add(Check.warn(DATA, "spread", f("Wide spread %.2f%%", spread)));
            else out.add(Check.pass(DATA, "spread", f("Bid %.2f / ask %.2f, spread %.2f%%", in.bid(), in.ask(), spread)));
        }
        LocalDate today = Candles.day(in.now());
        out.add(candleHealth("option-candles", Candles.forDay(nz(in.optionMinutes()), today), in, cfg.minOptionBarsToday, false));
        out.add(candleHealth("underlying-candles", Candles.forDay(nz(in.underlyingMinutes()), today), in, cfg.minUnderlyingBarsToday, true));
        return out;
    }

    /** Name of the check that stops real orders but not the paper scalpers. */
    public static final String THIN = "costs-real-order";

    private Check candleHealth(String name, List<Ohlcv> day, AuditInputs in, int minBars, boolean strictGaps) {
        if (!Candles.isSession(in.now())) return Check.pass(DATA, name, "Outside regular session; freshness not evaluated");
        if (day.isEmpty()) return Check.block(DATA, name, "No candles received for today");
        long lag = in.now().getEpochSecond() - (day.get(day.size() - 1).time().getEpochSecond() + 60);
        if (lag > cfg.maxCandleLagSeconds) return Check.block(DATA, name, "Last completed candle is " + lag + " s old");
        if (day.size() < minBars) return Check.block(DATA, name, "Warming up: " + day.size() + "/" + minBars + " candles today");
        int missing = Candles.missingMinutes(day);
        if (strictGaps && missing > cfg.blockMissingMinutes) return Check.block(DATA, name, missing + " minutes missing in today's candles");
        if (missing > cfg.warnMissingMinutes)
            return Check.warn(DATA, name, missing + " minutes without a candle" + (strictGaps ? "" : " (thinly traded contract)"));
        return Check.pass(DATA, name, day.size() + " candles today, " + missing + " gaps, last " + lag + " s ago");
    }

    // ---------------------------------------------------------------- 2. HISTORICAL
    private List<Check> historical(AuditInputs in) {
        var out = new ArrayList<Check>();
        LocalDate today = Candles.day(in.now());
        boolean ce = !in.optionType().equalsIgnoreCase("PE"); // CE and EQ (shares) are long
        var daily = Candles.before(nz(in.underlyingDaily()), today);
        if (daily.size() < 20) {
            out.add(Check.warn(HIST, "daily-trend", "Only " + daily.size() + " completed daily candles for the underlying"));
            out.add(Check.warn(HIST, "previous-day-levels", "Previous-day levels unavailable"));
        } else {
            var cl = Candles.closes(daily);
            double last = cl.get(cl.size() - 1), s5 = Candles.sma(cl, 5), s20 = Candles.sma(cl, 20);
            String trend = last > s20 && s5 > s20 ? "UP" : last < s20 && s5 < s20 ? "DOWN" : "SIDEWAYS";
            String text = f("Daily trend %s (close %.2f, SMA5 %.2f, SMA20 %.2f)", trend, last, s5, s20);
            if ((ce && trend.equals("DOWN")) || (!ce && trend.equals("UP")))
                out.add(Check.warn(HIST, "daily-trend", text + "; trade is against the daily trend"));
            else out.add(Check.pass(HIST, "daily-trend", text));

            Ohlcv pd = daily.get(daily.size() - 1);
            var und = nz(in.underlyingMinutes());
            if (und.isEmpty()) {
                out.add(Check.warn(HIST, "previous-day-levels", "No underlying price to compare with previous-day levels"));
            } else {
                double spot = und.get(und.size() - 1).close();
                double near = cfg.nearLevelPct / 100.0;
                String lv = f("PDH %.2f, PDL %.2f, PDC %.2f, spot %.2f", pd.high(), pd.low(), pd.close(), spot);
                var todayBars = Candles.forDay(und, today);
                if (!todayBars.isEmpty()) lv += f(", gap %.2f%%", (todayBars.get(0).open() / pd.close() - 1) * 100);
                if (ce && spot < pd.high() && spot >= pd.high() * (1 - near))
                    out.add(Check.warn(HIST, "previous-day-levels", lv + "; spot is just under previous-day high (resistance)"));
                else if (!ce && spot > pd.low() && spot <= pd.low() * (1 + near))
                    out.add(Check.warn(HIST, "previous-day-levels", lv + "; spot is just above previous-day low (support)"));
                else out.add(Check.pass(HIST, "previous-day-levels", lv));
            }
        }
        out.add(backtest(in));
        return out;
    }

    private Check backtest(AuditInputs in) {
        if (in.setupEvidence() != null) return in.setupEvidence();
        var r = Backtester.run(nz(in.optionMinutes()), in.lotSize(), cfg.cost, cfg.slippageBps, cfg.stopPct, cfg.targetPct);
        String t = "Same entry rule and exits on this contract's stored candles: " + r.text();
        if (r.trades() < cfg.backtestMinTrades)
            return Check.warn(HIST, "setup-backtest", t + ". Too few trades (" + r.trades() + " < " + cfg.backtestMinTrades + ") to judge; no historical evidence either way");
        if (r.expectancy() < 0) return Check.block(HIST, "setup-backtest", t + ". Negative expectancy after costs");
        if (r.winRatePct() < cfg.backtestWarnWinRatePct) return Check.warn(HIST, "setup-backtest", t + ". Low win rate");
        return Check.pass(HIST, "setup-backtest", t);
    }

    // ---------------------------------------------------------------- 3. LIVE + CANDLES
    private enum Dir { BULL, BEAR, NEUTRAL }

    private static Dir direction(List<Ohlcv> bars) {
        var c = Candles.closes(bars);
        double e9 = Candles.ema(c, 9), e20 = Candles.ema(c, 20), last = c.get(c.size() - 1);
        return e9 > e20 && last > e20 ? Dir.BULL : e9 < e20 && last < e20 ? Dir.BEAR : Dir.NEUTRAL;
    }

    private List<Check> live(AuditInputs in) {
        var out = new ArrayList<Check>();
        boolean ce = !in.optionType().equalsIgnoreCase("PE"); // CE and EQ (shares) are long
        Dir want = ce ? Dir.BULL : Dir.BEAR;
        var m1 = nz(in.underlyingMinutes());
        LocalDate today = Candles.day(in.now());

        var m5 = Candles.aggregate(m1, 5, in.now());
        if (m5.size() < 21) out.add(Check.block(LIVE, "underlying-5m", "Only " + m5.size() + " completed 5-minute candles for the underlying"));
        else {
            Dir d = direction(m5);
            String t = "Underlying " + in.underlyingSymbol() + " 5-minute trend " + d + " (EMA9/EMA20), option is " + in.optionType();
            if (d == want) out.add(Check.pass(LIVE, "underlying-5m", t));
            else if (d == Dir.NEUTRAL) out.add(Check.warn(LIVE, "underlying-5m", t + "; no clear direction"));
            else out.add(Check.block(LIVE, "underlying-5m", t + "; underlying disagrees with the option's direction"));
        }
        var m15 = Candles.aggregate(m1, 15, in.now());
        if (m15.size() < 21) out.add(Check.warn(LIVE, "underlying-15m", "Only " + m15.size() + " completed 15-minute candles"));
        else {
            Dir d = direction(m15);
            String t = "15-minute trend " + d;
            out.add(d == want || d == Dir.NEUTRAL ? Check.pass(LIVE, "underlying-15m", t)
                    : Check.warn(LIVE, "underlying-15m", t + "; higher timeframe disagrees"));
        }

        var todayUnd = Candles.forDay(m1, today);
        if (in.index()) {
            out.add(Check.pass(LIVE, "underlying-vwap", "Index candles carry no volume; VWAP not applicable"));
        } else {
            double vw = Candles.vwap(todayUnd);
            if (Double.isNaN(vw) || todayUnd.isEmpty()) out.add(Check.warn(LIVE, "underlying-vwap", "No underlying volume today to compute VWAP"));
            else {
                double spot = todayUnd.get(todayUnd.size() - 1).close();
                String t = f("Underlying %.2f vs VWAP %.2f", spot, vw);
                out.add((ce && spot > vw) || (!ce && spot < vw) ? Check.pass(LIVE, "underlying-vwap", t)
                        : Check.warn(LIVE, "underlying-vwap", t + "; wrong side of VWAP for this trade"));
            }
            if (m5.size() >= 6) {
                double lastVol = m5.get(m5.size() - 1).volume(), sum = 0;
                int from = Math.max(0, m5.size() - 21), n = 0;
                for (int i = from; i < m5.size() - 1; i++) { sum += m5.get(i).volume(); n++; }
                double rel = n == 0 || sum == 0 ? 0 : lastVol / (sum / n);
                out.add(rel >= 0.8 ? Check.pass(LIVE, "relative-volume", f("5-minute relative volume %.2f", rel))
                        : Check.warn(LIVE, "relative-volume", f("Weak participation: relative volume %.2f", rel)));
            }
        }
        var todayOpt = Candles.forDay(nz(in.optionMinutes()), today);
        double ovw = Candles.vwap(todayOpt);
        if (!shares(in) && !Double.isNaN(ovw) && !todayOpt.isEmpty()) {
            double last = todayOpt.get(todayOpt.size() - 1).close();
            String t = f("Option premium %.2f vs its own VWAP %.2f", last, ovw);
            out.add(last >= ovw ? Check.pass(LIVE, "option-vwap", t) : Check.warn(LIVE, "option-vwap", t + "; premium is below its VWAP"));
        }
        int mod = Candles.minuteOfDay(in.now());
        if (!Candles.isSession(in.now())) out.add(Check.block(LIVE, "session", "Outside regular trading session"));
        else if (mod >= cfg.noEntryAfterMinute) out.add(Check.block(LIVE, "session", "Too close to the close for a new entry"));
        else if (mod >= cfg.lateWarnMinute) out.add(Check.warn(LIVE, "session", "Late session: little time left"));
        else if (mod < cfg.earlyWarnMinute) out.add(Check.warn(LIVE, "session", "Opening volatility window"));
        else out.add(Check.pass(LIVE, "session", "Inside the normal trading window"));
        return out;
    }

    // ---------------------------------------------------------------- 4. EVENTS + FUNDAMENTALS
    private List<Check> events(AuditInputs in) {
        var out = new ArrayList<Check>();
        LocalDate today = Candles.day(in.now());
        if (shares(in)) out.add(Check.pass(EVENT, "expiry", "Shares bought intraday: no expiry; closed by the square-off"));
        else if (in.expiry() == null || in.expiry().isBefore(today)) out.add(Check.block(EVENT, "expiry", "Contract expired or expiry unknown"));
        else if (in.expiry().equals(today)) out.add(Check.warn(EVENT, "expiry", "Expiry day: extreme theta and gamma, fast decay"));
        else out.add(Check.pass(EVENT, "expiry", "Expires " + in.expiry()));

        var ev = EventCalendar.applicable(in.events(), in.underlyingSymbol(), in.index(), today, cfg.eventLookaheadDays);
        if (ev.isEmpty()) out.add(Check.pass(EVENT, "calendar", "No listed event in the next " + cfg.eventLookaheadDays + " day(s)"));
        for (Event e : ev) {
            Status s = e.date().equals(today) ? e.severity() : Status.WARN;
            out.add(new Check(EVENT, "calendar", s, e.type() + " on " + e.date() + (e.note().isEmpty() ? "" : " (" + e.note() + ")")));
        }

        if (in.index()) {
            out.add(Check.pass(EVENT, "fno-ban", "Index options are not subject to the F&O ban list"));
            out.add(Check.pass(EVENT, "fundamentals", "Index: no company fundamentals or auditor flags apply"));
        } else {
            if (in.banned() == null) out.add(Check.warn(EVENT, "fno-ban", "F&O ban list could not be fetched; ban status unverified"));
            else if (in.banned().contains(in.underlyingSymbol().toUpperCase(Locale.ROOT)))
                out.add(shares(in) ? Check.warn(EVENT, "fno-ban", in.underlyingSymbol() + " is in the F&O ban period (heavy speculation); buying shares is still allowed")
                        : Check.block(EVENT, "fno-ban", in.underlyingSymbol() + " is in the F&O ban period"));
            else out.add(Check.pass(EVENT, "fno-ban", "Not in the F&O ban list"));
            out.add(fundamentals(in, today));
        }
        out.add(vix(in, today));
        return out;
    }

    private Check fundamentals(AuditInputs in, LocalDate today) {
        var fu = in.fundamentals();
        if (!in.fundamentalsLoaded() || fu == null) {
            String t = "No fundamentals/auditor data on file for " + in.underlyingSymbol() + " (add it to data/fundamentals.csv)";
            return cfg.requireFundamentals ? Check.block(EVENT, "fundamentals", t) : Check.warn(EVENT, "fundamentals", t);
        }
        var blocks = new ArrayList<String>();
        var warns = new ArrayList<String>();
        long age = java.time.temporal.ChronoUnit.DAYS.between(fu.asOf(), today);
        if (age > cfg.fundamentalsMaxAgeDays) warns.add("data is " + age + " days old");
        String op = fu.auditorOpinion();
        if (!op.isEmpty() && !op.equals("UNQUALIFIED") && !op.equals("CLEAN")) blocks.add("auditor opinion " + op);
        String ch = fu.auditorChange();
        if (ch.startsWith("RESIGN")) blocks.add("auditor resigned");
        else if (ch.equals("CHANGED")) warns.add("auditor changed");
        if (fu.pledgePct() != null) {
            if (fu.pledgePct() >= cfg.pledgeBlockPct) blocks.add(f("promoter pledge %.1f%%", fu.pledgePct()));
            else if (fu.pledgePct() >= cfg.pledgeWarnPct) warns.add(f("promoter pledge %.1f%%", fu.pledgePct()));
        }
        if (fu.quarterPat() != null && fu.quarterPat() < 0) warns.add(f("latest quarter loss-making (PAT %.1f Cr)", fu.quarterPat()));
        if (fu.yoyPatChangePct() != null && fu.yoyPatChangePct() <= -50) warns.add(f("PAT down %.0f%% year on year", -fu.yoyPatChangePct()));
        String base = "As of " + fu.asOf() + (fu.notes().isEmpty() ? "" : " (" + fu.notes() + ")") + ": ";
        if (!blocks.isEmpty()) return Check.block(EVENT, "fundamentals", base + String.join("; ", blocks));
        if (!warns.isEmpty()) return Check.warn(EVENT, "fundamentals", base + String.join("; ", warns));
        return Check.pass(EVENT, "fundamentals", base + "no profit, auditor or pledge red flags");
    }

    private Check vix(AuditInputs in, LocalDate today) {
        var daily = Candles.before(nz(in.vixDaily()), today);
        var intraday = Candles.forDay(nz(in.vixMinutes()), today);
        if (daily.isEmpty() || intraday.isEmpty()) return Check.warn(EVENT, "india-vix", "India VIX data unavailable");
        double prev = daily.get(daily.size() - 1).close(), now = intraday.get(intraday.size() - 1).close();
        double chg = (now / prev - 1) * 100;
        String t = f("India VIX %.2f (%+.1f%% vs previous close)", now, chg);
        if (chg >= cfg.vixBlockChangePct) return Check.block(EVENT, "india-vix", t + "; volatility spike");
        if (chg >= cfg.vixWarnChangePct || now >= cfg.vixWarnLevel) return Check.warn(EVENT, "india-vix", t + "; elevated volatility, premiums are expensive");
        return Check.pass(EVENT, "india-vix", t);
    }

    // ---------------------------------------------------------------- 5. RISK + COSTS
    private List<Check> risk(AuditInputs in) {
        var out = new ArrayList<Check>();
        if (in.quantity() < 1) {
            out.add(Check.block(RISK, "position-size", "Cannot fund one lot within capital and risk limits"));
            return out;
        }
        out.add(Check.pass(RISK, "position-size", in.quantity() + " units (" + (in.quantity() / Math.max(1, in.lotSize())) + " lot(s)) within risk limits"));
        if (in.adviceOnly()) out.add(Check.warn(RISK, "broker-funds", "Spread advice: check the margin for both legs in Upstox before placing"));
        else if (Double.isNaN(in.brokerFunds())) out.add(Check.warn(RISK, "broker-funds", "Upstox funds not checked yet (refreshed every minute after login)"));
        else {
            double need = in.entry() * in.quantity();
            out.add(in.brokerFunds() < need
                    ? Check.block(RISK, "broker-funds", f("Upstox has INR %.0f available; this trade needs INR %.0f", in.brokerFunds(), need))
                    : Check.pass(RISK, "broker-funds", f("Upstox has INR %.0f available; this trade needs INR %.0f", in.brokerFunds(), need)));
        }

        int q = in.quantity();
        double slip = cfg.slippageBps / 10000.0;
        double grossGain = (in.target() - in.entry()) * q, grossLoss = (in.entry() - in.stop()) * q;
        double spreadCost = Math.max(0, in.ask() - in.bid()) * q;
        double gainCost = cost(in).roundTrip(in.entry(), in.target(), q) + (in.entry() + in.target()) * slip * q + spreadCost;
        double lossCost = cost(in).roundTrip(in.entry(), in.stop(), q) + (in.entry() + in.stop()) * slip * q + spreadCost;
        double netGain = grossGain - gainCost, netLoss = grossLoss + lossCost;
        if (grossGain <= 0 || netGain <= 0) {
            out.add(Check.block(RISK, "costs", f("Target gain INR %.0f does not cover costs INR %.0f", grossGain, gainCost)));
        } else {
            double share = gainCost / grossGain, rr = netGain / netLoss, breakeven = netLoss / (netGain + netLoss) * 100;
            String t = f("Target gain INR %.0f, costs INR %.0f (%.0f%% of gain), stop loss INR %.0f incl. costs, net reward:risk %.2f, break-even win rate %.0f%%",
                    grossGain, gainCost, share * 100, netLoss, rr, breakeven);
            if (share > cfg.maxCostShare || rr < cfg.paperMinNetRR) out.add(Check.block(RISK, "costs", t + "; costs eat too much of the edge"));
            // too thin for real money, but good enough to try on paper: still a block for every order; only the paper scalpers may pass it
            else if (rr < cfg.minNetRR) out.add(Check.block(RISK, THIN, t + f("; a real order needs %.1f", cfg.minNetRR)));
            else if (share > cfg.warnCostShare || rr < cfg.warnNetRR) out.add(Check.warn(RISK, "costs", t));
            else out.add(Check.pass(RISK, "costs", t));
        }

        out.add(expectedMove(in));
        if (in.hasUnderlyingLevels()) out.add(roomToTarget(in));

        if (in.bidQty() > 0 || in.askQty() > 0) {
            if (in.bidQty() < in.lotSize()) out.add(Check.block(RISK, "exit-depth", "Best bid quantity " + in.bidQty() + " is below one lot; exit may not fill"));
            else if (in.bidQty() < q) out.add(Check.warn(RISK, "exit-depth", "Best bid quantity " + in.bidQty() + " is below order size " + q));
            else out.add(Check.pass(RISK, "exit-depth", "Bid depth " + in.bidQty() + " covers the order"));
        }
        return out;
    }

    /** Is a support or resistance level in the way between the entry and the setup's target? Warns only; never blocks. */
    private Check roomToTarget(AuditInputs in) {
        var und = nz(in.underlyingMinutes());
        var m5 = Candles.aggregate(und, 5, in.now());
        var daily = Candles.before(nz(in.underlyingDaily()), Candles.day(in.now()));
        if (und.isEmpty() || m5.size() < 15 || daily.size() < 5)
            return Check.warn(RISK, "room-to-target", "Too few candles to look for support and resistance");
        boolean up = !in.optionType().equalsIgnoreCase("PE");
        double spot = und.get(und.size() - 1).close();
        double atr = Candles.averageRange(m5, 14);
        var lv = com.marketai.strategy.Levels.find(m5, daily, Candles.day(in.now()), atr);
        var t = com.marketai.strategy.Levels.plan(up, spot, in.underlyingStop(), in.underlyingTarget(), lv, atr);
        if (t == null) return Check.pass(RISK, "room-to-target", "Price is already past the setup's levels; not checked");
        String text = t.note() + f(" (Target 1 %.2f, Target 2 %.2f)", t.target1(), t.target2());
        if (t.blocker() != null && t.blockerShare() < cfg.levelsWarnShare)
            return Check.warn(RISK, "room-to-target", text + "; price may stall there");
        return Check.pass(RISK, "room-to-target", text);
    }

    /** How far must the underlying move for the premium to reach the target, versus its normal 5-minute range. */
    private Check expectedMove(AuditInputs in) {
        var m5 = Candles.aggregate(nz(in.underlyingMinutes()), 5, in.now());
        double delta = Math.abs(in.delta());
        if (m5.size() < 15 || !(delta > 0.05)) return Check.warn(RISK, "expected-move", "Cannot compare required move with normal range (no delta or too few candles)");
        double atr = Candles.averageRange(m5, 14);
        if (!(atr > 0)) return Check.warn(RISK, "expected-move", "Underlying 5-minute range is zero");
        double need = (in.target() - in.entry()) / delta, ratio = need / atr;
        String t = f("Target needs about %.2f underlying points (delta %.2f) = %.1f x the average 5-minute range of %.2f", need, delta, ratio, atr);
        if (ratio > cfg.moveRatioBlock) return Check.block(RISK, "expected-move", t + "; unrealistic for a scalp");
        if (ratio > cfg.moveRatioWarn) return Check.warn(RISK, "expected-move", t);
        return Check.pass(RISK, "expected-move", t);
    }
}

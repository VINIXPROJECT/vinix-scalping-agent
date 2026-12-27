package com.marketai.audit;

import com.marketai.autonomy.Momentum;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * Replays the live entry rule (Momentum.evaluate, the rule AgentRunner uses) on stored 1-minute
 * candles of one contract, with the same exits the paper engine uses (stop/target as % of entry),
 * intrabar stop/target using high/low, costs and slippage.
 * Conservative choices: signal state resets every session (no overnight gap leaking into EMA/RSI);
 * entry at NEXT candle open plus slippage; if stop and target are both inside one candle the stop
 * is assumed to hit first; no entry on a candle with zero traded volume; no entry after 15:00.
 */
public final class Backtester {
    private Backtester() {}

    public record Result(int sessions, int trades, int wins, double winRatePct, double netPnl,
                         double expectancy, double profitFactor, double maxDrawdown) {
        public String text() {
            return String.format(java.util.Locale.ROOT,
                    "%d trades over %d sessions, win rate %.0f%%, net INR %.0f (INR %.0f per trade, 1 lot, after costs), profit factor %.2f, max drawdown INR %.0f",
                    trades, sessions, winRatePct, netPnl, expectancy, profitFactor, maxDrawdown);
        }
    }

    public static Result run(List<Ohlcv> bars, int lot, CostModel cost, double slippageBps,
                             double stopPct, double targetPct) {
        double slip = slippageBps / 10000.0;
        var days = new ArrayList<List<Ohlcv>>();
        LocalDate cur = null;
        for (Ohlcv b : bars) {
            LocalDate d = Candles.day(b.time());
            if (!d.equals(cur)) { days.add(new ArrayList<>()); cur = d; }
            days.get(days.size() - 1).add(b);
        }
        int trades = 0, wins = 0;
        double net = 0, peak = 0, dd = 0, grossWin = 0, grossLoss = 0;
        for (var day : days) {
            var closes = Candles.closes(day);
            int i = 21;
            while (i < day.size() - 1) {
                if (Candles.minuteOfDay(day.get(i).time()) > 15 * 60
                        || !Momentum.evaluate(closes.subList(Math.max(0, i - 199), i + 1)).eligible()) { i++; continue; }
                int j = i + 1;
                Ohlcv eb = day.get(j);
                double entry = eb.open() * (1 + slip);
                if (!(entry > 0) || !(eb.volume() > 0)) { i++; continue; }
                double stop = Math.round(entry * (100 - stopPct)) / 100.0;
                double target = Math.round(entry * (100 + targetPct)) / 100.0;
                double exit = Double.NaN;
                int k = j;
                for (; k < day.size(); k++) {
                    Ohlcv b = day.get(k);
                    if (b.low() <= stop) { exit = Math.min(stop, b.open()) * (1 - slip); break; }
                    if (b.high() >= target) { exit = Math.max(target, b.open()) * (1 - slip); break; }
                    if (k == day.size() - 1) exit = b.close() * (1 - slip);
                }
                if (Double.isNaN(exit)) break;
                double pnl = (exit - entry) * lot - cost.roundTrip(entry, exit, lot);
                trades++;
                if (pnl > 0) { wins++; grossWin += pnl; } else grossLoss += -pnl;
                net += pnl;
                peak = Math.max(peak, net);
                dd = Math.max(dd, peak - net);
                i = k + 2; // two-candle cooldown, as the live agent's 120 s cooldown
            }
        }
        double pf = grossLoss == 0 ? (grossWin > 0 ? 99 : 0) : grossWin / grossLoss;
        return new Result(days.size(), trades, wins, trades == 0 ? 0 : 100.0 * wins / trades, net,
                trades == 0 ? 0 : net / trades, pf, dd);
    }
}

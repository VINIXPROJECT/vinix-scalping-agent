package com.marketai.market;

import com.marketai.config.AgentProperties;
import com.marketai.domain.OptionContract;
import com.marketai.domain.OptionQuote;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.Comparator;
import java.util.List;

@Component
public class OptionSelector {
    private final AgentProperties config;
    public OptionSelector(AgentProperties config) { this.config = config; }

    public List<OptionContract> nearAtm(List<OptionContract> contracts,
                                        BigDecimal spot, String optionType) {
        return contracts.stream()
                .filter(c -> c.optionType().equalsIgnoreCase(optionType))
                .sorted(Comparator.comparing(c -> c.strikePrice().subtract(spot).abs()))
                .limit(1 + 2 * config.atmStrikesEachSide())
                .toList();
    }

    public boolean liquidEnough(OptionQuote q) {
        if (q == null || q.ltp() == null || q.bid() == null || q.ask() == null
                || q.ltp().signum() <= 0 || q.bid().signum() <= 0
                || q.ask().compareTo(q.bid()) < 0) return false;
        BigDecimal spreadPct = q.ask().subtract(q.bid())
                .multiply(BigDecimal.valueOf(100))
                .divide(q.ltp(), 4, java.math.RoundingMode.HALF_UP);
        return spreadPct.doubleValue() <= config.maxSpreadPercent()
                && q.volume() >= config.minVolume()
                && q.openInterest() >= config.minOpenInterest();
    }
}

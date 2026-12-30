package com.marketai.broker;

import org.springframework.stereotype.Component;

/** Tells the paper commodity desk whether the emergency stop is on, without giving it the order ledger itself. */
@Component
public class CommodityEmergencyStop implements com.marketai.commodity.EmergencyStop {
    private final ExecutionLedger ledger;
    public CommodityEmergencyStop(ExecutionLedger ledger) { this.ledger = ledger; }
    @Override public boolean active() { return Boolean.TRUE.equals(ledger.status().get("emergencyHalt")); }
}

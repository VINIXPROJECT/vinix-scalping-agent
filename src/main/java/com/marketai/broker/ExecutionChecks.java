package com.marketai.broker;

final class ExecutionChecks {
    private ExecutionChecks() {}
    static java.math.BigDecimal stopTrigger(double average) {
        return java.math.BigDecimal.valueOf(average).multiply(new java.math.BigDecimal("0.95")).divide(new java.math.BigDecimal("0.05"),0,java.math.RoundingMode.CEILING).multiply(new java.math.BigDecimal("0.05"));
    }
    static boolean validFill(int previous, int requested, int filled, double average, String status) {
        return requested > 0 && previous >= 0 && filled >= previous && filled <= requested
            && Double.isFinite(average) && (filled == 0 || average > 0)
            && (!"complete".equalsIgnoreCase(status) || filled == requested)
            && (!"rejected".equalsIgnoreCase(status) || filled == 0);
    }
    static boolean entryAllowed(double price, double original, int quantity, double funds, double pnl) {
        if (!Double.isFinite(price) || !Double.isFinite(original) || !Double.isFinite(funds)
            || !Double.isFinite(pnl) || price <= 0 || original <= 0 || quantity <= 0 || funds < 0) return false;
        double cost = price * quantity;
        return Math.abs(price-original)/original <= .005 && cost <= Math.min(5000, funds)
            && cost * .05 <= Math.min(250, 500+pnl);
    }
}

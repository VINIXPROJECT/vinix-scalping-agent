package com.marketai.audit;

public record Check(String category, String name, Status status, String reason) {
    public static Check pass(String category, String name, String reason) { return new Check(category, name, Status.PASS, reason); }
    public static Check warn(String category, String name, String reason) { return new Check(category, name, Status.WARN, reason); }
    public static Check block(String category, String name, String reason) { return new Check(category, name, Status.BLOCK, reason); }
    public String label() { return category + "/" + name; }
}

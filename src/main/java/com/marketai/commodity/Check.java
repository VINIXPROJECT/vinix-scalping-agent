package com.marketai.commodity;

/** One line of the checklist. ok = null means "not known", which counts as a no. */
public record Check(String name, Boolean ok, String text) {
    static Check of(String name, boolean ok, String text) { return new Check(name, ok, text); }
    static Check unknown(String name, String text) { return new Check(name, null, text); }
    public boolean passed() { return Boolean.TRUE.equals(ok); }
}

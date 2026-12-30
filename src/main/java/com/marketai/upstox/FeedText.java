package com.marketai.upstox;

/** What the end of a price line means, in plain words for the log. Pure. */
public final class FeedText {
    private FeedText() {}

    public static String closed(int code, String reason) {
        String r = reason == null ? "" : reason;
        if (r.contains(" 403")) return "Upstox refused a new price line (403). Most often too many lines are open: a normal account may have 2 and this app uses both. Another copy of the app, or a line that was closed a moment ago, also counts. It tries again by itself.";
        if (r.contains(" 401")) return "Upstox refused a new price line (401): the login is not valid any more. Log in to Upstox again.";
        return "The Upstox price line closed (" + code + (r.isBlank() ? "" : " " + r) + "). It connects again by itself while the market is open.";
    }
}

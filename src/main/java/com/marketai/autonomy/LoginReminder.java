package com.marketai.autonomy;

import com.marketai.phase4.Telegram;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Locale;

/**
 * Upstox needs your own OTP or PIN every day, and its token runs out overnight, so nobody can log in for you.
 * This does the next best thing on trading mornings: when the app is up and Upstox is not logged in, it opens the Upstox login page on this PC
 * and sends a Telegram message. You approve with your OTP or PIN; the agent then starts by itself (auto-start after login).
 * It stores nothing secret and never fills in anything. It reminds at most 4 times a day, 10 minutes apart, between 09:00 and 15:15 on weekdays.
 */
@Component
public class LoginReminder {
    static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    static final int FROM_MIN = 9 * 60, TO_MIN = 15 * 60 + 15, MAX_PER_DAY = 4, GAP_MINUTES = 10;

    private final UniverseScanner universe;
    private final Telegram telegram;
    private final boolean enabled, openBrowser;
    private final int port;
    private LocalDate day;
    private int sentToday;
    private Instant last;
    private volatile String state = "waiting";

    public LoginReminder(UniverseScanner universe, Telegram telegram,
                         @Value("${login-reminder.enabled:true}") boolean enabled,
                         @Value("${login-reminder.open-browser:true}") boolean openBrowser,
                         @Value("${server.port:8080}") int port) {
        this.universe = universe; this.telegram = telegram; this.enabled = enabled; this.openBrowser = openBrowser; this.port = port;
        if (!enabled) state = "switched off";
    }

    /** Pure: whether a reminder is due now. */
    static boolean due(ZonedDateTime now, boolean loggedIn, int sentToday, Instant last) {
        if (loggedIn) return false;
        DayOfWeek d = now.getDayOfWeek();
        if (d == DayOfWeek.SATURDAY || d == DayOfWeek.SUNDAY) return false;
        int min = now.getHour() * 60 + now.getMinute();
        if (min < FROM_MIN || min > TO_MIN) return false;
        if (sentToday >= MAX_PER_DAY) return false;
        return last == null || !last.plusSeconds(GAP_MINUTES * 60L).isAfter(now.toInstant());
    }

    @Scheduled(initialDelay = 45_000, fixedDelay = 60_000)
    public synchronized void tick() {
        if (!enabled) return;
        try {
            ZonedDateTime now = ZonedDateTime.now(IST);
            if (!now.toLocalDate().equals(day)) { day = now.toLocalDate(); sentToday = 0; last = null; }
            boolean ok;
            try { ok = "VALID".equals(universe.authentication()); } catch (RuntimeException e) { ok = false; }
            if (ok) { state = "logged in"; return; }
            if (!due(now, false, sentToday, last)) return;
            sentToday++; last = now.toInstant();
            String url = "http://localhost:" + port + "/api/v1/auth/upstox/login";
            boolean opened = openBrowser && open(url);
            state = "reminder " + sentToday + " sent" + (opened ? ", login page opened" : "");
            telegram.send("VINIX: Upstox login needed. " + (opened ? "The login page was opened on your PC. " : "Open " + url + " on your PC. ")
                    + "Enter your OTP or PIN; the agent starts by itself afterwards. Reminder " + sentToday + " of " + MAX_PER_DAY + ".");
        } catch (RuntimeException ignored) { }
    }

    private static boolean open(String url) {
        if (!System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win")) return false;
        try {
            new ProcessBuilder("rundll32.exe", "url.dll,FileProtocolHandler", url).redirectErrorStream(true)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
            return true;
        } catch (Exception e) { return false; }
    }

    public String state() { return state; }
}

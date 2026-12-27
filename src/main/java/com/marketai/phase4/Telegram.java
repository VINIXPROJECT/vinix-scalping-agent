package com.marketai.phase4;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Alert hub. Every alert goes to Telegram (when TELEGRAM_BOT_TOKEN and TELEGRAM_CHAT_ID are set) and to WhatsApp (when set up).
 * The class name is kept so existing call sites work. Sending never blocks the agent: messages go through a one-thread queue,
 * the same text is not repeated within 30 seconds, and at most 200 are sent a day.
 */
@Service
public class Telegram {
    public record Result(boolean ok, String message) {}

    public static final int DAILY_CAP = 200;

    private final WhatsApp whatsApp;
    private final String token, chat, apiUrl;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private final ExecutorService queue = Executors.newSingleThreadExecutor(r -> { var t = new Thread(r, "telegram-sender"); t.setDaemon(true); return t; });
    private volatile String lastError = "", lastText = "";
    private volatile Instant lastAt, lastOkAt, lastTextAt = Instant.EPOCH;
    private volatile LocalDate day = today();
    private volatile int sentToday = 0, skippedToday = 0;

    @Autowired
    public Telegram(WhatsApp whatsApp,
                    @Value("${telegram.token:}") String token,
                    @Value("${telegram.chat-id:}") String chat,
                    @Value("${telegram.api-url:https://api.telegram.org}") String apiUrl) {
        this.whatsApp = whatsApp;
        this.token = token == null ? "" : token.trim();
        this.chat = chat == null ? "" : chat.trim();
        this.apiUrl = apiUrl;
    }

    private static LocalDate today() { return LocalDate.now(ZoneId.of("Asia/Kolkata")); }

    public boolean configured() { return !token.isEmpty() && !chat.isEmpty(); }

    /** Sends to every channel that is set up. Returns true when at least one accepted the message. Never blocks. */
    public boolean send(String message) {
        if (message == null || message.isBlank()) return false;
        String text = message.startsWith("VINIX") ? message : "VINIX: " + message;
        boolean queued = whatsApp != null && whatsApp.send(text);
        if (!configured()) return queued;
        synchronized (this) {
            var d = today();
            if (!d.equals(day)) { day = d; sentToday = 0; skippedToday = 0; }
            if (text.equals(lastText) && lastTextAt.plusSeconds(30).isAfter(Instant.now())) return queued;
            if (sentToday >= DAILY_CAP) { skippedToday++; return queued; }
            sentToday++;
            lastText = text; lastTextAt = Instant.now();
        }
        queue.execute(() -> deliver(text));
        return true;
    }

    /** Sends one test message now and reports exactly what happened. */
    public Result test() {
        if (!configured()) return new Result(false, "Not set up. Set TELEGRAM_BOT_TOKEN and TELEGRAM_CHAT_ID in IntelliJ and restart.");
        return deliver("VINIX test: Telegram alerts are working. You will get suggestions, protection stops and rule changes here.");
    }

    Result deliver(String text) {
        String msg = text.length() > 3500 ? text.substring(0, 3497) + "..." : text;
        Result r;
        try {
            String form = "chat_id=" + URLEncoder.encode(chat, StandardCharsets.UTF_8) + "&text=" + URLEncoder.encode(msg, StandardCharsets.UTF_8);
            var req = HttpRequest.newBuilder(URI.create(apiUrl + "/bot" + token + "/sendMessage")).timeout(Duration.ofSeconds(15))
                    .header("Content-Type", "application/x-www-form-urlencoded").POST(HttpRequest.BodyPublishers.ofString(form)).build();
            var res = http.send(req, HttpResponse.BodyHandlers.ofString());
            String body = res.body() == null ? "" : res.body();
            if (res.statusCode() / 100 == 2 && body.contains("\"ok\":true")) r = new Result(true, "Sent through Telegram");
            else {
                Matcher m = Pattern.compile("\"description\"\\s*:\\s*\"([^\"]*)\"").matcher(body);
                String why = m.find() ? m.group(1) : "HTTP " + res.statusCode();
                String low = why.toLowerCase(java.util.Locale.ROOT);
                String fix = res.statusCode() == 401 || low.contains("unauthorized") ? " Check TELEGRAM_BOT_TOKEN (copy it again from @BotFather)."
                        : low.contains("chat not found") ? " Open your bot in Telegram and send it \"hi\" first, then check TELEGRAM_CHAT_ID (message @userinfobot to see your ID)."
                        : low.contains("blocked") || low.contains("forbidden") ? " Open your bot in Telegram, press Start, and make sure you have not blocked it." : "";
                r = new Result(false, "Telegram said: " + why + "." + fix);
            }
        } catch (Exception e) {
            r = new Result(false, "Could not reach Telegram: " + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()));
        }
        lastAt = Instant.now();
        if (r.ok()) { lastError = ""; lastOkAt = lastAt; } else lastError = r.message();
        return r;
    }

    public Map<String, Object> status() {
        var m = new LinkedHashMap<String, Object>();
        m.put("configured", configured());
        m.put("to", chat.length() > 4 ? "chat …" + chat.substring(chat.length() - 3) : chat.isEmpty() ? "" : "chat set");
        m.put("sentToday", sentToday);
        m.put("dailyCap", DAILY_CAP);
        m.put("lastAt", lastAt == null ? null : lastAt.toString());
        m.put("lastOkAt", lastOkAt == null ? null : lastOkAt.toString());
        m.put("lastError", lastError);
        return m;
    }
}

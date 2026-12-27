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
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * WhatsApp alerts to your own phone. Two ways to send, picked by what you set in IntelliJ:
 * <ul>
 * <li><b>CallMeBot</b> (free, personal): WHATSAPP_PHONE (with country code, e.g. 919876543210) and CALLMEBOT_APIKEY.</li>
 * <li><b>Twilio</b> (WhatsApp sandbox or approved sender): TWILIO_SID, TWILIO_TOKEN, WHATSAPP_PHONE, and optionally TWILIO_FROM
 *     (default is Twilio's sandbox number).</li>
 * </ul>
 * WHATSAPP_PROVIDER = AUTO (default: Twilio when its SID and token are set, otherwise CallMeBot), CALLMEBOT, TWILIO or OFF.
 * Sending never blocks the agent: messages go through a one-thread queue. The same message is not repeated within 30 seconds,
 * and at most 60 are sent a day. Alerts are information only: there is no link that can place an order.
 */
@Service
public class WhatsApp {
    public record Result(boolean ok, String message) {}
    private record Setting(boolean on) {}

    public static final int DAILY_CAP = 60;
    private static final String KEY = "whatsapp-v1";

    private final String provider, phone, callMeBotKey, twilioSid, twilioToken, twilioFrom, callMeBotUrl, twilioUrl;
    private final Journal journal;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private final ExecutorService queue = Executors.newSingleThreadExecutor(r -> { var t = new Thread(r, "whatsapp-sender"); t.setDaemon(true); return t; });
    private volatile boolean on = true;
    private volatile String lastError = "", lastText = "";
    private volatile Instant lastAt, lastTextAt = Instant.EPOCH, lastOkAt;
    private volatile LocalDate day = today();
    private volatile int sentToday = 0, skippedToday = 0;

    @Autowired
    public WhatsApp(@Value("${whatsapp.provider:AUTO}") String provider,
                    @Value("${whatsapp.phone:}") String phone,
                    @Value("${whatsapp.callmebot-key:}") String callMeBotKey,
                    @Value("${whatsapp.twilio-sid:}") String twilioSid,
                    @Value("${whatsapp.twilio-token:}") String twilioToken,
                    @Value("${whatsapp.twilio-from:whatsapp:+14155238886}") String twilioFrom,
                    @Value("${whatsapp.callmebot-url:https://api.callmebot.com/whatsapp.php}") String callMeBotUrl,
                    @Value("${whatsapp.twilio-url:https://api.twilio.com}") String twilioUrl,
                    Journal journal) {
        this.phone = phone == null ? "" : phone.replaceAll("[^0-9]", "");
        this.callMeBotKey = callMeBotKey == null ? "" : callMeBotKey.trim();
        this.twilioSid = twilioSid == null ? "" : twilioSid.trim();
        this.twilioToken = twilioToken == null ? "" : twilioToken.trim();
        this.twilioFrom = twilioFrom == null || twilioFrom.isBlank() ? "whatsapp:+14155238886" : twilioFrom.trim();
        this.callMeBotUrl = callMeBotUrl;
        this.twilioUrl = twilioUrl;
        this.journal = journal;
        this.provider = resolve(provider == null ? "AUTO" : provider.trim().toUpperCase(java.util.Locale.ROOT));
        if (journal != null) {
            try { journal.load(KEY, Setting.class).ifPresent(s -> on = s.on()); } catch (RuntimeException ignored) { }
        }
    }

    private String resolve(String wanted) {
        boolean twilio = !twilioSid.isEmpty() && !twilioToken.isEmpty() && !phone.isEmpty();
        boolean bot = !callMeBotKey.isEmpty() && !phone.isEmpty();
        return switch (wanted) {
            case "OFF" -> "NONE";
            case "TWILIO" -> twilio ? "TWILIO" : "NONE";
            case "CALLMEBOT" -> bot ? "CALLMEBOT" : "NONE";
            default -> twilio ? "TWILIO" : bot ? "CALLMEBOT" : "NONE";
        };
    }

    private static LocalDate today() { return LocalDate.now(ZoneId.of("Asia/Kolkata")); }

    public boolean configured() { return !"NONE".equals(provider); }
    public boolean on() { return on; }

    public void setOn(boolean value) {
        on = value;
        if (journal != null) { try { journal.save(KEY, new Setting(value)); } catch (RuntimeException ignored) { } }
    }

    /** Queues a message. Returns false when alerts are off, not set up, repeated, or over today's cap. Never blocks. */
    public boolean send(String text) {
        if (!configured() || !on || text == null || text.isBlank()) return false;
        synchronized (this) {
            var d = today();
            if (!d.equals(day)) { day = d; sentToday = 0; skippedToday = 0; }
            if (text.equals(lastText) && lastTextAt.plusSeconds(30).isAfter(Instant.now())) return false;
            if (sentToday >= DAILY_CAP) { skippedToday++; return false; }
            sentToday++;
            lastText = text; lastTextAt = Instant.now();
        }
        final String body = text;
        queue.execute(() -> deliver(body));
        return true;
    }

    /** Sends now and reports exactly what happened (for the Test button). */
    public Result test() {
        if (!configured()) return new Result(false, "Not set up. Set WHATSAPP_PHONE and CALLMEBOT_APIKEY (or the Twilio values) in IntelliJ and restart.");
        return deliver("VINIX test: WhatsApp alerts are working. You will get suggestions, protection stops and rule changes here.");
    }

    Result deliver(String text) {
        String msg = text.length() > 900 ? text.substring(0, 897) + "..." : text;
        Result r;
        try {
            r = "TWILIO".equals(provider) ? viaTwilio(msg) : viaCallMeBot(msg);
        } catch (Exception e) {
            r = new Result(false, "Could not reach the WhatsApp service: " + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage()));
        }
        lastAt = Instant.now();
        if (r.ok()) { lastError = ""; lastOkAt = lastAt; } else lastError = r.message();
        return r;
    }

    private static String enc(String s) { return URLEncoder.encode(s, StandardCharsets.UTF_8); }

    private Result viaCallMeBot(String msg) throws Exception {
        var uri = URI.create(callMeBotUrl + "?phone=" + enc(phone) + "&text=" + enc(msg) + "&apikey=" + enc(callMeBotKey));
        var res = http.send(HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(15)).GET().build(), HttpResponse.BodyHandlers.ofString());
        String body = res.body() == null ? "" : res.body().replaceAll("<[^>]*>", " ").replaceAll("\\s+", " ").trim();
        if (res.statusCode() / 100 == 2 && !body.toLowerCase(java.util.Locale.ROOT).contains("error")) return new Result(true, "Sent through CallMeBot");
        return new Result(false, "CallMeBot said (HTTP " + res.statusCode() + "): " + (body.length() > 200 ? body.substring(0, 200) : body)
                + ". Check the phone number (with country code) and the API key you got from the CallMeBot WhatsApp message.");
    }

    private Result viaTwilio(String msg) throws Exception {
        String to = "whatsapp:+" + phone;
        String form = "Body=" + enc(msg) + "&From=" + enc(twilioFrom) + "&To=" + enc(to);
        String auth = Base64.getEncoder().encodeToString((twilioSid + ":" + twilioToken).getBytes(StandardCharsets.UTF_8));
        var req = HttpRequest.newBuilder(URI.create(twilioUrl + "/2010-04-01/Accounts/" + enc(twilioSid) + "/Messages.json"))
                .timeout(Duration.ofSeconds(15)).header("Authorization", "Basic " + auth).header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form)).build();
        var res = http.send(req, HttpResponse.BodyHandlers.ofString());
        if (res.statusCode() / 100 == 2) return new Result(true, "Sent through Twilio");
        Matcher m = Pattern.compile("\"message\"\\s*:\\s*\"([^\"]*)\"").matcher(res.body() == null ? "" : res.body());
        String why = m.find() ? m.group(1) : "HTTP " + res.statusCode();
        return new Result(false, "Twilio said: " + why + (res.statusCode() == 401 ? ". Check TWILIO_SID and TWILIO_TOKEN." : "")
                + (why.toLowerCase(java.util.Locale.ROOT).contains("sandbox") || why.toLowerCase(java.util.Locale.ROOT).contains("not a valid") ? ". Join the Twilio WhatsApp sandbox from your phone first." : ""));
    }

    public Map<String, Object> status() {
        var m = new LinkedHashMap<String, Object>();
        m.put("configured", configured());
        m.put("provider", provider);
        m.put("on", on);
        m.put("to", phone.length() > 4 ? "+" + phone.substring(0, Math.min(2, phone.length() - 4)) + "******" + phone.substring(phone.length() - 3) : "");
        m.put("sentToday", sentToday);
        m.put("dailyCap", DAILY_CAP);
        m.put("skippedToday", skippedToday);
        m.put("lastAt", lastAt == null ? null : lastAt.toString());
        m.put("lastOkAt", lastOkAt == null ? null : lastOkAt.toString());
        m.put("lastError", lastError);
        return m;
    }
}

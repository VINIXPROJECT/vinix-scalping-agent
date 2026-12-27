package com.marketai.phase4;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Runs the real sender against a small local web server that pretends to be CallMeBot or Twilio. No message leaves the computer. */
class WhatsAppTest {
    record Hit(String method, String path, String query, String body, String auth) {}

    static HttpServer server(List<Hit> hits, int status, String reply) throws Exception {
        var s = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        s.createContext("/", ex -> {
            String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            hits.add(new Hit(ex.getRequestMethod(), ex.getRequestURI().getPath(), ex.getRequestURI().getRawQuery(), body, ex.getRequestHeaders().getFirst("Authorization")));
            byte[] b = reply.getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(status, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        s.start();
        return s;
    }

    static String url(HttpServer s) { return "http://127.0.0.1:" + s.getAddress().getPort(); }
    static String dec(String s) { return URLDecoder.decode(s, StandardCharsets.UTF_8); }

    static WhatsApp bot(HttpServer s, String phone, String key) {
        return new WhatsApp("AUTO", phone, key, "", "", "", url(s) + "/whatsapp.php", "http://127.0.0.1:1", null);
    }

    @Test void callMeBotGetsPhoneKeyAndText() throws Exception {
        var hits = new CopyOnWriteArrayList<Hit>();
        var s = server(hits, 200, "<p>Message queued. You will receive it in a few seconds.</p>");
        try {
            var w = bot(s, "+91 98765 43210", "123456");
            assertTrue(w.configured());
            assertEquals("CALLMEBOT", w.status().get("provider"));
            var r = w.test();
            assertTrue(r.ok(), r.message());
            assertEquals(1, hits.size());
            var h = hits.get(0);
            assertEquals("GET", h.method());
            assertTrue(h.query().contains("phone=919876543210"), "phone has digits only: " + h.query());
            assertTrue(h.query().contains("apikey=123456"));
            assertTrue(dec(h.query()).contains("WhatsApp alerts are working"));
            assertFalse(w.status().get("to").toString().contains("9876543210"), "number is masked on the dashboard");
        } finally { s.stop(0); }
    }

    @Test void callMeBotErrorIsExplained() throws Exception {
        var hits = new CopyOnWriteArrayList<Hit>();
        var s = server(hits, 203, "<p>APIKey is invalid or phone number not registered. Error</p>");
        try {
            var r = bot(s, "919876543210", "bad").test();
            assertFalse(r.ok());
            assertTrue(r.message().contains("CallMeBot said"), r.message());
            assertTrue(r.message().contains("API key"), r.message());
        } finally { s.stop(0); }
    }

    @Test void twilioPostsFormWithLogin() throws Exception {
        var hits = new CopyOnWriteArrayList<Hit>();
        var s = server(hits, 201, "{\"sid\":\"SM1\"}");
        try {
            var w = new WhatsApp("TWILIO", "919876543210", "", "ACabc", "secret", "whatsapp:+14155238886", "http://127.0.0.1:1", url(s), null);
            assertEquals("TWILIO", w.status().get("provider"));
            var r = w.test();
            assertTrue(r.ok(), r.message());
            var h = hits.get(0);
            assertEquals("POST", h.method());
            assertEquals("/2010-04-01/Accounts/ACabc/Messages.json", h.path());
            assertEquals("Basic " + Base64.getEncoder().encodeToString("ACabc:secret".getBytes(StandardCharsets.UTF_8)), h.auth());
            assertTrue(h.body().contains("To=whatsapp%3A%2B919876543210"), h.body());
            assertTrue(h.body().contains("From=whatsapp%3A%2B14155238886"), h.body());
        } finally { s.stop(0); }
    }

    @Test void twilioErrorShowsTwilioMessage() throws Exception {
        var s = server(new CopyOnWriteArrayList<>(), 401, "{\"code\":20003,\"message\":\"Authenticate\",\"status\":401}");
        try {
            var w = new WhatsApp("TWILIO", "919876543210", "", "ACabc", "wrong", "", "http://127.0.0.1:1", url(s), null);
            var r = w.test();
            assertFalse(r.ok());
            assertTrue(r.message().contains("Authenticate") && r.message().contains("TWILIO_TOKEN"), r.message());
        } finally { s.stop(0); }
    }

    @Test void notSetUpDoesNothing() {
        var w = new WhatsApp("AUTO", "", "", "", "", "", "http://127.0.0.1:1", "http://127.0.0.1:1", null);
        assertFalse(w.configured());
        assertFalse(w.send("hello"));
        assertFalse(w.test().ok());
        assertEquals("NONE", w.status().get("provider"));
        // a phone number alone is not enough
        assertFalse(new WhatsApp("AUTO", "919876543210", "", "", "", "", "http://127.0.0.1:1", "http://127.0.0.1:1", null).configured());
    }

    @Test void sameMessageIsNotRepeatedAndSwitchWorks() throws Exception {
        var hits = new CopyOnWriteArrayList<Hit>();
        var s = server(hits, 200, "Message queued");
        try {
            var w = bot(s, "919876543210", "1");
            assertTrue(w.send("NEW SUGGESTION: NIFTY call"));
            assertFalse(w.send("NEW SUGGESTION: NIFTY call"), "same text within 30 seconds is skipped");
            assertTrue(w.send("PAUSED FOR TODAY"));
            for (int i = 0; i < 50 && hits.size() < 2; i++) Thread.sleep(100);
            assertEquals(2, hits.size());
            w.setOn(false);
            assertFalse(w.send("anything else"), "alerts switched off");
            assertFalse((Boolean) w.status().get("on"));
        } finally { s.stop(0); }
    }

    @Test void dailyCapStopsFlood() throws Exception {
        var s = server(new CopyOnWriteArrayList<>(), 200, "Message queued");
        try {
            var w = bot(s, "919876543210", "1");
            int queued = 0;
            for (int i = 0; i < WhatsApp.DAILY_CAP + 10; i++) if (w.send("message " + i)) queued++;
            assertEquals(WhatsApp.DAILY_CAP, queued);
            assertEquals(10, w.status().get("skippedToday"));
        } finally { s.stop(0); }
    }

    @Test void alertHubSendsToWhatsAppAndNotTwiceWithPrefix() throws Exception {
        var hits = new CopyOnWriteArrayList<Hit>();
        var s = server(hits, 200, "Message queued");
        try {
            var t = new Telegram(bot(s, "919876543210", "1"), "", "", "http://127.0.0.1:1");
            assertTrue(t.send("PAUSED FOR TODAY: loss limit"), "queued on WhatsApp even though Telegram is not set up");
            assertTrue(t.send("VINIX: Prior-day exposure requires broker review"));
            for (int i = 0; i < 50 && hits.size() < 2; i++) Thread.sleep(100);
            var texts = hits.stream().map(h -> dec(h.query())).toList();
            assertTrue(texts.stream().anyMatch(x -> x.contains("text=VINIX: PAUSED FOR TODAY")), texts.toString());
            assertTrue(texts.stream().noneMatch(x -> x.contains("VINIX: VINIX:")), "prefix is not doubled");
        } finally { s.stop(0); }
    }
}

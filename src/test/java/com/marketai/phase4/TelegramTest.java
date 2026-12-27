package com.marketai.phase4;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

/** Runs the real sender against a local web server that pretends to be the Telegram Bot API. Nothing leaves the computer. */
class TelegramTest {
    record Hit(String path, String body) {}

    static HttpServer server(List<Hit> hits, int status, String reply) throws Exception {
        var s = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        s.createContext("/", ex -> {
            hits.add(new Hit(ex.getRequestURI().getPath(), new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)));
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
    static Telegram tg(HttpServer s, String token, String chat) { return new Telegram(null, token, chat, url(s)); }

    @Test void testMessageGoesToTheBotWithChatAndText() throws Exception {
        var hits = new CopyOnWriteArrayList<Hit>();
        var s = server(hits, 200, "{\"ok\":true,\"result\":{}}");
        try {
            var t = tg(s, "123:ABC", "987654321");
            assertTrue(t.configured());
            var r = t.test();
            assertTrue(r.ok(), r.message());
            assertEquals("/bot123:ABC/sendMessage", hits.get(0).path());
            assertTrue(hits.get(0).body().contains("chat_id=987654321"));
            assertTrue(dec(hits.get(0).body()).contains("Telegram alerts are working"));
            assertFalse(t.status().get("to").toString().contains("987654321"), "chat id is masked");
        } finally { s.stop(0); }
    }

    @Test void wrongTokenIsExplained() throws Exception {
        var s = server(new CopyOnWriteArrayList<>(), 401, "{\"ok\":false,\"error_code\":401,\"description\":\"Unauthorized\"}");
        try {
            var r = tg(s, "bad", "1").test();
            assertFalse(r.ok());
            assertTrue(r.message().contains("Unauthorized") && r.message().contains("TELEGRAM_BOT_TOKEN"), r.message());
        } finally { s.stop(0); }
    }

    @Test void chatNotFoundSaysToMessageTheBotFirst() throws Exception {
        var s = server(new CopyOnWriteArrayList<>(), 400, "{\"ok\":false,\"error_code\":400,\"description\":\"Bad Request: chat not found\"}");
        try {
            var r = tg(s, "123:ABC", "1").test();
            assertFalse(r.ok());
            assertTrue(r.message().contains("chat not found") && r.message().contains("send it \"hi\""), r.message());
        } finally { s.stop(0); }
    }

    @Test void notSetUpDoesNothing() {
        var t = new Telegram(null, "", "", "http://127.0.0.1:1");
        assertFalse(t.configured());
        assertFalse(t.send("hello"));
        assertFalse(t.test().ok());
        assertFalse(new Telegram(null, "123:ABC", "", "http://127.0.0.1:1").configured(), "a token alone is not enough");
    }

    @Test void alertsAreQueuedPrefixedOnceAndNotRepeated() throws Exception {
        var hits = new CopyOnWriteArrayList<Hit>();
        var s = server(hits, 200, "{\"ok\":true}");
        try {
            var t = tg(s, "123:ABC", "1");
            assertTrue(t.send("PAUSED FOR TODAY: loss limit"));
            assertFalse(t.send("PAUSED FOR TODAY: loss limit"), "same text within 30 seconds is skipped");
            assertTrue(t.send("VINIX: Prior-day exposure requires broker review"));
            for (int i = 0; i < 50 && hits.size() < 2; i++) Thread.sleep(100);
            assertEquals(2, hits.size());
            var texts = hits.stream().map(h -> dec(h.body())).toList();
            assertTrue(texts.stream().anyMatch(x -> x.contains("text=VINIX: PAUSED FOR TODAY")), texts.toString());
            assertTrue(texts.stream().noneMatch(x -> x.contains("VINIX: VINIX:")), "prefix is not doubled");
        } finally { s.stop(0); }
    }

    @Test void sendsToBothTelegramAndWhatsApp() throws Exception {
        var tgHits = new CopyOnWriteArrayList<Hit>();
        var waHits = new CopyOnWriteArrayList<WhatsAppTest.Hit>();
        var ts = server(tgHits, 200, "{\"ok\":true}");
        var ws = WhatsAppTest.server(waHits, 200, "Message queued");
        try {
            var wa = new WhatsApp("AUTO", "919876543210", "1", "", "", "", WhatsAppTest.url(ws) + "/whatsapp.php", "http://127.0.0.1:1", null);
            var t = new Telegram(wa, "123:ABC", "1", url(ts));
            assertTrue(t.send("NEW SUGGESTION: NIFTY call"));
            for (int i = 0; i < 50 && (tgHits.isEmpty() || waHits.isEmpty()); i++) Thread.sleep(100);
            assertEquals(1, tgHits.size());
            assertEquals(1, waHits.size());
        } finally { ts.stop(0); ws.stop(0); }
    }
}

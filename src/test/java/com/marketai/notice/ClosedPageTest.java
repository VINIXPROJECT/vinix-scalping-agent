package com.marketai.notice;

import com.marketai.upstox.FeedText;
import org.junit.jupiter.api.Test;

import java.io.IOException;

import static org.junit.jupiter.api.Assertions.*;

/** A page that was closed is not an error; everything else still is. And a refused price line is explained. */
class ClosedPageTest {
    @Test void onlyAClosedPageIsQuiet() throws Exception {
        for (String m : new String[]{"An established connection was aborted by the software in your host machine", "Broken pipe", "Connection reset by peer", "An existing connection was forcibly closed by the remote host"}) { assertTrue(ClosedPage.left(new IOException(m)), m); assertTrue(ClosedPage.left(new IOException("x", new IOException(m)))); new ClosedPage().gone(new IOException(m), null, null); }
        var disk = new IOException("There is not enough space on the disk"); assertFalse(ClosedPage.left(disk)); assertFalse(ClosedPage.left(new IOException((String) null)));
        boolean told = false; try { new ClosedPage().gone(disk, null, null); } catch (IOException e) { told = true; } assertTrue(told, "a real error is passed on");
    }
    @Test void aRefusedLineIsExplained() {
        assertTrue(FeedText.closed(1002, "Invalid status code received: 403 Status line: HTTP/1.1 403 Forbidden").contains("too many lines")); assertTrue(FeedText.closed(1002, "Invalid status code received: 401 Status line: HTTP/1.1 401 Unauthorized").contains("Log in to Upstox again"));
        assertTrue(FeedText.closed(1006, null).contains("(1006)")); assertTrue(FeedText.closed(1000, "bye").contains("(1000 bye)"));
    }
}

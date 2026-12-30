package com.marketai.notice;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.io.IOException;
import java.util.Locale;

/**
 * A browser page that is closed, reloaded or put to sleep leaves the message line to it open; the next message then fails. That is normal and the page asks for a new line by itself, so it is
 * not an error for the log. Every other error stays an error.
 */
@RestControllerAdvice
public class ClosedPage {
    @ExceptionHandler(IOException.class)
    public void gone(IOException e, HttpServletRequest request, HttpServletResponse response) throws IOException {
        if (!left(e)) throw e;
    }
    static boolean left(Throwable e) {
        for (int i = 0; e != null && i < 6; i++, e = e.getCause()) {
            if ("ClientAbortException".equals(e.getClass().getSimpleName())) return true;
            String m = e.getMessage() == null ? "" : e.getMessage().toLowerCase(Locale.ROOT);
            if (m.contains("connection was aborted") || m.contains("broken pipe") || m.contains("connection reset") || m.contains("forcibly closed")) return true;
        }
        return false;
    }
}

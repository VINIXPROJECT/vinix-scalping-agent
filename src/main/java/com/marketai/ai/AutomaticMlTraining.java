package com.marketai.ai;

import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;

/** Runs bounded candidate-only training outside the trading scheduler. */
@Service
public class AutomaticMlTraining {
    private final Path dir, script;
    private final String python;
    private final boolean enabled;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "ml-training"); t.setDaemon(true); return t;
    });
    private volatile Future<?> task;
    private volatile Process process;
    private volatile String state = "WAITING", note = "", lastRun = "";
    public AutomaticMlTraining(@Value("${ai.local.model-dir:data/local-ml}") String dir,
            @Value("${ai.local.training.enabled:true}") boolean enabled,
            @Value("${ai.local.training.python:}") String python,
            @Value("${ai.local.training.script:scripts/train_all.py}") String script) {
        this.dir = Path.of(dir).toAbsolutePath().normalize();
        this.script = Path.of(script).toAbsolutePath().normalize();
        this.enabled = enabled; this.python = python;
    }
    @Scheduled(initialDelay = 30000, fixedDelayString = "${ai.local.training.interval-ms:300000}")
    public synchronized void tick() {
        if (!enabled || worker.isShutdown() || (task != null && !task.isDone())) return;
        task = worker.submit(this::run);
    }
    private void run() {
        state = "RUNNING"; note = ""; lastRun = Instant.now().toString();
        try {
            Files.createDirectories(dir);
            if (!Files.isRegularFile(script)) throw new IllegalStateException("Missing training script: " + script);
            // Lock across application instances; OS releases the lock on process exit.
            try (var channel = java.nio.channels.FileChannel.open(dir.resolve("training.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                 var lock = channel.tryLock()) {
                if (lock == null) { state = "BUSY"; return; }
                var cmd = new ArrayList<String>();
                if (!python.isBlank()) cmd.add(python);
                else if (System.getProperty("os.name").toLowerCase(Locale.ROOT).contains("win")) cmd.addAll(List.of("py", "-3.12"));
                else cmd.add("python3");
                cmd.addAll(List.of("-u", script.toString(), "--dir", dir.toString()));
                process = new ProcessBuilder(cmd).directory(script.getParent().getParent().toFile())
                        .redirectErrorStream(true).redirectOutput(dir.resolve("training.log").toFile()).start();
                if (!process.waitFor(20, TimeUnit.MINUTES)) { process.destroyForcibly(); process.waitFor(); throw new IllegalStateException("Training timed out"); }
                int code = process.exitValue();
                state = code == 0 ? "IDLE" : "ERROR";
                if (code != 0) note = "Python exit " + code + "; see training.log";
            }
        } catch (InterruptedException e) { Thread.currentThread().interrupt(); state = "STOPPED"; }
        catch (Exception e) { state = "ERROR"; note = String.valueOf(e.getMessage()); }
        finally { var p = process; if (p != null && p.isAlive()) p.destroyForcibly(); process = null; }
    }
    public Map<String,Object> status() {
        return Map.of("state", enabled ? state : "DISABLED", "note", note, "lastRun", lastRun, "directory", dir.toString());
    }
    @PreDestroy public synchronized void close() {
        worker.shutdownNow(); var p = process; if (p != null && p.isAlive()) p.destroyForcibly();
    }
}

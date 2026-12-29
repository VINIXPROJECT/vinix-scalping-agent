package com.marketai.commodity;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.marketai.audit.Ohlcv;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.zip.*;

/** Keeps the 5-minute candles of every contract on this computer. Upstox gives no candles of an MCX contract once it has expired, so what is not kept is lost for later tests. */
@Component
public class CandleArchive {
    private final Path dir; private final ObjectMapper json = new ObjectMapper(); private volatile String problem;
    @Autowired public CandleArchive(LabConfig c) { this(Path.of(c.archiveDir)); }
    CandleArchive(Path dir) { this.dir = dir.toAbsolutePath().normalize(); }
    public String problem() { return problem; }
    private Path file(String commodity, String key, LocalDate expiry) { return dir.resolve(commodity).resolve(expiry + "_" + key.replaceAll("[^A-Za-z0-9]", "-") + ".json.gz"); }

    /** Adds what is new; a candle that is already there is replaced by the newer version of itself. */
    synchronized void add(String commodity, String key, LocalDate expiry, List<Ohlcv> bars) {
        if (bars.isEmpty() || expiry == null) return;
        try {
            var f = file(commodity, key, expiry); var m = new TreeMap<Long, double[]>(); for (var b : read(f)) m.put(b.time().getEpochSecond(), row(b)); int had = m.size(); boolean changed = false; for (var b : bars) { var r = row(b); if (!Arrays.equals(r, m.put(b.time().getEpochSecond(), r))) changed = true; } if (!changed && m.size() == had) return;
            Files.createDirectories(f.getParent()); var tmp = f.resolveSibling(f.getFileName() + ".tmp"); try (var out = new GZIPOutputStream(Files.newOutputStream(tmp))) { out.write(json.writeValueAsBytes(m.values())); } Files.move(tmp, f, StandardCopyOption.REPLACE_EXISTING); problem = null;
        } catch (IOException e) { problem = "Candles could not be kept: " + e.getMessage(); }
    }
    private static double[] row(Ohlcv b) { return new double[]{b.time().getEpochSecond(), b.open(), b.high(), b.low(), b.close(), b.volume(), b.oi()}; }
    private List<Ohlcv> read(Path f) throws IOException {
        var l = new ArrayList<Ohlcv>(); if (!Files.isRegularFile(f)) return l; try (var in = new GZIPInputStream(Files.newInputStream(f))) { for (var r : json.readValue(in, double[][].class)) if (r.length == 7) l.add(new Ohlcv(Instant.ofEpochSecond((long) r[0]), r[1], r[2], r[3], r[4], r[5], r[6])); } return l;
    }
    /** Every contract kept for this commodity. A file that cannot be read is left out and said. */
    synchronized List<Stitch.Part> parts(String commodity) {
        var l = new ArrayList<Stitch.Part>(); var d = dir.resolve(commodity); if (!Files.isDirectory(d)) return l;
        try (var s = Files.list(d)) { for (var f : s.filter(x -> x.toString().endsWith(".json.gz")).sorted().toList()) try { var n = f.getFileName().toString(); l.add(new Stitch.Part(n.substring(11, n.length() - 8), LocalDate.parse(n.substring(0, 10)), read(f))); } catch (IOException | RuntimeException e) { problem = "Kept candles could not be read: " + f.getFileName(); } } catch (IOException e) { problem = "Kept candles could not be read"; } return l;
    }
}

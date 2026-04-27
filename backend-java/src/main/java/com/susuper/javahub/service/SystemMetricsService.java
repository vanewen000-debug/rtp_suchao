package com.susuper.javahub.service;

import java.io.BufferedReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

@Service
public class SystemMetricsService {

    private static final List<String> VIRTUAL_PREFIXES = List.of("veth", "br-", "docker", "virbr", "tun", "tap");
    private static final Path HOST_PROC_NET_DEV = Paths.get("/host/proc/net/dev");
    private static final Path LOCAL_PROC_NET_DEV = Paths.get("/proc/net/dev");

    private final AtomicReference<NetworkStats> stats = new AtomicReference<NetworkStats>(new NetworkStats(0.0, 0.0));
    private long prevRx;
    private long prevTx;
    private Instant prevTime;

    @Scheduled(fixedDelay = 2000L, initialDelay = 1000L)
    public void sample() {
        try {
            long[] current = readBytes();
            Instant now = Instant.now();
            if (prevTime != null) {
                double seconds = (now.toEpochMilli() - prevTime.toEpochMilli()) / 1000.0;
                if (seconds > 0 && current[0] >= prevRx && current[1] >= prevTx) {
                    double down = round2(((current[0] - prevRx) * 8d / 1_000_000d) / seconds);
                    double up = round2(((current[1] - prevTx) * 8d / 1_000_000d) / seconds);
                    stats.set(new NetworkStats(up, down));
                }
            }
            prevRx = current[0];
            prevTx = current[1];
            prevTime = now;
        } catch (Exception ignored) {
        }
    }

    public NetworkStats getStats() {
        return stats.get();
    }

    private long[] readBytes() throws Exception {
        Path path = Files.exists(HOST_PROC_NET_DEV) ? HOST_PROC_NET_DEV : LOCAL_PROC_NET_DEV;
        long rx = 0;
        long tx = 0;
        try (BufferedReader reader = Files.newBufferedReader(path)) {
            String line;
            while ((line = reader.readLine()) != null) {
                String trimmed = line.trim();
                if (!trimmed.contains(":")) {
                    continue;
                }
                String[] pair = trimmed.split(":", 2);
                String iface = pair[0].trim();
                if ("lo".equals(iface) || isVirtual(iface)) {
                    continue;
                }
                String[] fields = pair[1].trim().split("\\s+");
                if (fields.length < 9) {
                    continue;
                }
                rx += Long.parseLong(fields[0]);
                tx += Long.parseLong(fields[8]);
            }
        }
        return new long[]{rx, tx};
    }

    private boolean isVirtual(String iface) {
        for (String prefix : VIRTUAL_PREFIXES) {
            if (iface.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    private double round2(double value) {
        return Math.round(value * 100d) / 100d;
    }

    public static class NetworkStats {
        private final double uploadMbps;
        private final double downloadMbps;

        public NetworkStats(double uploadMbps, double downloadMbps) {
            this.uploadMbps = uploadMbps;
            this.downloadMbps = downloadMbps;
        }

        public double getUploadMbps() {
            return uploadMbps;
        }

        public double getDownloadMbps() {
            return downloadMbps;
        }
    }
}

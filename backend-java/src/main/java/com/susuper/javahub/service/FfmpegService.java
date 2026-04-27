package com.susuper.javahub.service;

import com.susuper.javahub.config.AppProperties;
import com.susuper.javahub.support.ApiException;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
public class FfmpegService {

    private static final Logger log = LoggerFactory.getLogger(FfmpegService.class);

    private final Map<Long, CitySession> sessions = new ConcurrentHashMap<Long, CitySession>();
    private final JdbcTemplate jdbcTemplate;
    private final AppProperties properties;
    private final SmsService smsService;

    public FfmpegService(JdbcTemplate jdbcTemplate, AppProperties properties, SmsService smsService) {
        this.jdbcTemplate = jdbcTemplate;
        this.properties = properties;
        this.smsService = smsService;
    }

    public boolean hasSession(long cityId) {
        return sessions.containsKey(cityId);
    }

    public synchronized void startCity(long cityId, long scheduleId, PlaybackItem firstItem) {
        if (sessions.containsKey(cityId)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "city " + cityId + " already has an active session");
        }
        StreamConfig config = loadStreamConfig(cityId);
        if (config.pushUrl == null || config.pushUrl.isBlank() || config.pushKey == null || config.pushKey.isBlank()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "city " + cityId + ": push_url or push_key not configured");
        }

        CitySession session = new CitySession(cityId, scheduleId);
        sessions.put(cityId, session);
        try {
            ManagedProcess push = startManaged(session, "push", buildPushArgs(config));
            session.push = push;
            Thread.sleep(500L);
            ManagedProcess inject = startManaged(session, "inject", buildInjectArgs(config, firstItem, false));
            session.inject = inject;
            if ("live_stream".equals(firstItem.getItemType())) {
                session.currentSourceUrl = firstItem.getStreamUrl();
            }
            updateDbStatus(cityId, scheduleId, "streaming", firstItem.getId(), 0, push.pid(), inject.pid());
        } catch (Exception ex) {
            sessions.remove(cityId);
            stopProcesses(session);
            throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, ex.getMessage());
        }
    }

    public void switchSource(long cityId, PlaybackItem item) {
        CitySession session = requireSession(cityId);
        StreamConfig config = loadStreamConfig(cityId);
        synchronized (session.lock) {
            try {
                ManagedProcess oldInject = session.inject;
                if (oldInject != null) {
                    oldInject.discarded = true;
                }
                ManagedProcess nextInject = startManaged(session, "inject", buildInjectArgs(config, item, session.muted));
                session.inject = nextInject;
                if (oldInject != null) {
                    killProcess(oldInject);
                }
                if ("live_stream".equals(item.getItemType())) {
                    session.currentSourceUrl = item.getStreamUrl();
                }
                updateDbStatus(cityId, session.scheduleId, "streaming", item.getId(), 0,
                    session.push == null ? null : session.push.pid(),
                    session.inject == null ? null : session.inject.pid());
            } catch (Exception ex) {
                throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, ex.getMessage());
            }
        }
    }

    public synchronized void stopCity(long cityId) {
        CitySession session = sessions.remove(cityId);
        if (session == null) {
            return;
        }
        session.stopping = true;
        stopProcesses(session);
        updateDbStatus(cityId, 0L, "idle", null, 0, null, null);
    }

    public void setMute(long cityId, boolean muted) {
        CitySession session = requireSession(cityId);
        if (session.currentSourceUrl == null || session.currentSourceUrl.isBlank()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "city " + cityId + ": source URL not recorded");
        }
        PlaybackItem item = new PlaybackItem();
        item.setItemType("live_stream");
        item.setStreamUrl(session.currentSourceUrl);
        StreamConfig config = loadStreamConfig(cityId);
        synchronized (session.lock) {
            try {
                ManagedProcess oldInject = session.inject;
                if (oldInject != null) {
                    oldInject.discarded = true;
                }
                ManagedProcess nextInject = startManaged(session, "inject", buildInjectArgs(config, item, muted));
                session.inject = nextInject;
                session.muted = muted;
                if (oldInject != null) {
                    killProcess(oldInject);
                }
            } catch (Exception ex) {
                throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, ex.getMessage());
            }
        }
    }

    public void startPromoInsert(long cityId, long promoVideoId, boolean loop) {
        CitySession session = requireSession(cityId);
        synchronized (session.lock) {
            if (session.promo != null) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "promo already playing");
            }
            PromoVideo promoVideo = loadPromoVideo(cityId, promoVideoId);
            ManagedProcess oldInject = session.inject;
            if (oldInject != null) {
                oldInject.discarded = true;
                killProcess(oldInject);
                session.inject = null;
            }
            try {
                ManagedProcess promo = startManaged(session, "inject-promo", buildPromoArgs(promoVideo.transcodedPath, promoVideo.cityCode, loop), true);
                session.promo = promo;
                session.promoLoop = loop;
                session.promoStartedAt = Instant.now();
                session.promoVideoDuration = promoVideo.duration;
                watchPromo(session, promo, oldInject);
            } catch (Exception ex) {
                if (oldInject != null) {
                    try {
                        session.inject = startManaged(session, "inject", oldInject.args);
                    } catch (Exception ignored) {
                    }
                }
                throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, ex.getMessage());
            }
        }
    }

    public void stopPromoInsert(long cityId) {
        CitySession session = requireSession(cityId);
        synchronized (session.lock) {
            if (session.promo == null) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "no promo playing");
            }
            session.promo.discarded = true;
            killProcess(session.promo);
        }
    }

    public PromoStatus promoStatus(long cityId) {
        CitySession session = sessions.get(cityId);
        if (session == null || session.promo == null || session.promoStartedAt == null) {
            return new PromoStatus(false, false, 0, null, 0);
        }
        int duration = session.promoVideoDuration;
        int elapsed = (int) Duration.between(session.promoStartedAt, Instant.now()).getSeconds();
        if (session.promoLoop) {
            int remaining = duration <= 0 ? -1 : duration - (elapsed % duration);
            return new PromoStatus(true, true, remaining, session.promoStartedAt, duration);
        }
        int remaining = duration - elapsed;
        if (remaining <= 0) {
            return new PromoStatus(false, false, 0, null, 0);
        }
        return new PromoStatus(true, false, remaining, session.promoStartedAt, duration);
    }

    public String getStatus(long cityId) {
        return jdbcTemplate.query(
            "SELECT status FROM ffmpeg_processes WHERE city_id=?",
            rs -> rs.next() ? rs.getString(1) : "idle",
            cityId
        );
    }

    private CitySession requireSession(long cityId) {
        CitySession session = sessions.get(cityId);
        if (session == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "city " + cityId + ": no active session");
        }
        return session;
    }

    private ManagedProcess startManaged(CitySession session, String type, List<String> args) throws Exception {
        return startManaged(session, type, args, false);
    }

    private ManagedProcess startManaged(CitySession session, String type, List<String> args, boolean promoOnly) throws Exception {
        ProcessBuilder builder = new ProcessBuilder(args);
        Process process = builder.start();
        ManagedProcess managed = new ManagedProcess(type, args, process);
        if (!promoOnly) {
            Thread stderrReader = new Thread(() -> readStderr(managed), "ffmpeg-stderr-" + session.cityId + "-" + type);
            stderrReader.setDaemon(true);
            stderrReader.start();
            Thread waiter = new Thread(() -> waitForProcess(session, managed), "ffmpeg-wait-" + session.cityId + "-" + type);
            waiter.setDaemon(true);
            waiter.start();
        }
        return managed;
    }

    private void readStderr(ManagedProcess managed) {
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(managed.process.getErrorStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                managed.lastErrorLine = line;
                log.info("[ffmpeg][{}] {}", managed.type, line);
            }
        } catch (Exception ignored) {
        }
    }

    private void waitForProcess(CitySession session, ManagedProcess managed) {
        try {
            int exit = managed.process.waitFor();
            if (session.stopping || managed.discarded) {
                return;
            }
            session.retries++;
            String reason = classifyError(managed.lastErrorLine, exit);
            logAlert(session.cityId, "warn",
                "[" + managed.type + "] 进程退出 (重试 " + session.retries + "/" + properties.getFfmpegMaxRetries() + ")：" + reason);
            if (session.retries >= properties.getFfmpegMaxRetries()) {
                triggerBreaker(session, managed.type, reason);
                return;
            }
            Thread.sleep(properties.getFfmpegRetryDelaySeconds() * 1000L);
            if (session.stopping || managed.discarded || !sessions.containsKey(session.cityId)) {
                return;
            }
            ManagedProcess restarted = startManaged(session, managed.type, managed.args);
            synchronized (session.lock) {
                if ("push".equals(managed.type)) {
                    session.push = restarted;
                } else if ("inject".equals(managed.type)) {
                    session.inject = restarted;
                }
            }
            updateDbStatus(session.cityId, session.scheduleId, "streaming", null, session.retries,
                session.push == null ? null : session.push.pid(),
                session.inject == null ? null : session.inject.pid());
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        } catch (Exception ex) {
            log.warn("process wait loop failed", ex);
        }
    }

    private void triggerBreaker(CitySession session, String type, String reason) {
        updateDbStatus(session.cityId, session.scheduleId, "breaker_open", null, session.retries, null, null);
        if (session.scheduleId > 0) {
            jdbcTemplate.update("UPDATE schedules SET status='stopped' WHERE id=?", session.scheduleId);
        }
        String procName = "push".equals(type) ? "推流进程（中台→视频号）" : "注入进程（直播源→中台）";
        String message = "【苏超直播告警】" + procName + " 连续失败 " + properties.getFfmpegMaxRetries()
            + " 次，城市 ID=" + session.cityId + "。故障原因：" + reason + "。请检查推流密钥/网络/直播源后点「清除熔断」重启。";
        logAlert(session.cityId, "critical", message);
        smsService.sendCityAlert(session.cityId, message);
        stopCity(session.cityId);
    }

    private void watchPromo(CitySession session, ManagedProcess promo, ManagedProcess oldInject) {
        Thread thread = new Thread(() -> {
            try {
                int exit = promo.process.waitFor();
                synchronized (session.lock) {
                    session.promo = null;
                    session.promoStartedAt = null;
                    if (oldInject != null && !session.stopping) {
                        ManagedProcess restored = startManaged(session, "inject", oldInject.args);
                        session.inject = restored;
                    }
                }
                if (promo.discarded) {
                    return;
                }
                if (exit != 0) {
                    String reason = classifyError(promo.lastErrorLine, exit);
                    logAlert(session.cityId, "warn", "宣传片插播异常退出：" + reason);
                }
            } catch (Exception ex) {
                log.warn("promo watcher failed", ex);
            }
        }, "promo-watch-" + session.cityId);
        thread.setDaemon(true);
        thread.start();
    }

    private void stopProcesses(CitySession session) {
        killProcess(session.promo);
        killProcess(session.inject);
        killProcess(session.push);
    }

    private void killProcess(ManagedProcess managed) {
        if (managed == null || managed.process == null) {
            return;
        }
        managed.process.destroy();
        try {
            if (!managed.process.waitFor(3, java.util.concurrent.TimeUnit.SECONDS)) {
                managed.process.destroyForcibly();
            }
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }

    private StreamConfig loadStreamConfig(long cityId) {
        return jdbcTemplate.query(
            "SELECT push_url, push_key, volume_gain, srs_app, srs_stream FROM stream_configs WHERE city_id=?",
            rs -> rs.next()
                ? new StreamConfig(rs.getString("push_url"), rs.getString("push_key"), rs.getDouble("volume_gain"),
                rs.getString("srs_app"), rs.getString("srs_stream"))
                : null,
            cityId
        );
    }

    private PromoVideo loadPromoVideo(long cityId, long promoVideoId) {
        PromoVideo promoVideo = jdbcTemplate.query(
            "SELECT pv.transcoded_path, c.code, COALESCE(pv.duration_seconds, 0) " +
                "FROM promotional_videos pv JOIN cities c ON pv.city_id=c.id " +
                "WHERE pv.id=? AND pv.city_id=? AND pv.transcode_status='done'",
            rs -> rs.next() ? new PromoVideo(rs.getString(1), rs.getString(2), rs.getInt(3)) : null,
            promoVideoId, cityId
        );
        if (promoVideo == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "promo video not found or not transcoded");
        }
        return promoVideo;
    }

    private List<String> buildPushArgs(StreamConfig config) {
        List<String> args = new ArrayList<String>();
        args.add(properties.getFfmpegBin());
        args.add("-rtmp_live");
        args.add("live");
        args.add("-i");
        args.add(buildSrsTarget(config.srsApp, config.srsStream));
        args.add("-c");
        args.add("copy");
        args.add("-f");
        args.add("flv");
        args.add("-flvflags");
        args.add("no_duration_filesize");
        args.add(trimTrailingSlash(config.pushUrl) + "/" + config.pushKey);
        return args;
    }

    private List<String> buildInjectArgs(StreamConfig config, PlaybackItem item, boolean muted) {
        String srsTarget = buildSrsTarget(config.srsApp, config.srsStream);
        List<String> args = new ArrayList<String>();
        args.add(properties.getFfmpegBin());
        if ("promo_video".equals(item.getItemType())) {
            if (item.getTranscodedPath() == null || item.getTranscodedPath().isBlank()) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "promo video not ready");
            }
            args.add("-re");
            args.add("-stream_loop");
            args.add("-1");
            args.add("-fflags");
            args.add("+genpts");
            args.add("-i");
            args.add(item.getTranscodedPath());
            args.add("-c");
            args.add("copy");
            args.add("-flvflags");
            args.add("no_duration_filesize");
            args.add("-f");
            args.add("flv");
            args.add(srsTarget);
            return args;
        }
        if (item.getStreamUrl() == null || item.getStreamUrl().isBlank()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "stream source not loaded");
        }
        double gain = muted ? 0.0d : Math.max(1.0d, Math.min(2.0d, config.volumeGain));
        args.add("-rtmp_live");
        args.add("live");
        args.add("-i");
        args.add(item.getStreamUrl());
        args.add("-c:v");
        args.add("copy");
        args.add("-c:a");
        args.add("aac");
        args.add("-b:a");
        args.add("128k");
        args.add("-ar");
        args.add("44100");
        args.add("-ac");
        args.add("2");
        args.add("-af");
        args.add("volume=" + String.format(java.util.Locale.US, "%.2f", gain));
        args.add("-async");
        args.add("1");
        args.add("-f");
        args.add("flv");
        args.add(srsTarget);
        return args;
    }

    private List<String> buildPromoArgs(String transcodedPath, String cityCode, boolean loop) {
        List<String> args = new ArrayList<String>();
        args.add(properties.getFfmpegBin());
        args.add("-re");
        args.add("-stream_loop");
        args.add(loop ? "-1" : "0");
        args.add("-fflags");
        args.add("+genpts");
        args.add("-i");
        args.add(transcodedPath);
        args.add("-c");
        args.add("copy");
        args.add("-flvflags");
        args.add("no_duration_filesize");
        args.add("-f");
        args.add("flv");
        args.add(properties.getSrsRtmpBase() + "/live/" + cityCode);
        return args;
    }

    private String buildSrsTarget(String app, String stream) {
        return properties.getSrsRtmpBase() + "/" + app + "/" + stream;
    }

    private String trimTrailingSlash(String value) {
        return value.endsWith("/") ? value.substring(0, value.length() - 1) : value;
    }

    private String classifyError(String lastLine, int exitCode) {
        String line = lastLine == null ? "" : lastLine.toLowerCase();
        if (line.contains("403") || line.contains("forbidden") || line.contains("401") || line.contains("unauthorized")) {
            return "推流密钥被拒绝（密钥失效或错误）";
        }
        if (line.contains("connection refused")) {
            return "推流服务器拒绝连接（地址可能错误）";
        }
        if (line.contains("timed out") || line.contains("i/o timeout")) {
            return "连接超时（网络问题或服务器不可达）";
        }
        if (line.contains("connection reset") || line.contains("broken pipe")) {
            return "连接被重置（直播源或推流服务器断开）";
        }
        if (line.contains("no such file") || line.contains("not found")) {
            return "视频文件不存在（转码未完成或文件已删除）";
        }
        if (line.contains("invalid data") || line.contains("invalid argument")) {
            return "视频流格式错误（直播源或宣传片编码异常）";
        }
        if (!line.isBlank()) {
            return line;
        }
        return "进程异常退出：" + exitCode;
    }

    private void updateDbStatus(Long cityId, Long scheduleId, String status, Long currentItemId, int retryCount, Long pushPid, Long injectPid) {
        jdbcTemplate.update(
            "UPDATE ffmpeg_processes SET schedule_id=?, status=?, current_item_id=?, retry_count=?, push_pid=?, inject_pid=?, " +
                "updated_at=CURRENT_TIMESTAMP, last_started_at=CASE WHEN ?='streaming' THEN datetime('now','localtime') ELSE last_started_at END " +
                "WHERE city_id=?",
            scheduleId == null || scheduleId <= 0 ? null : scheduleId,
            status,
            currentItemId,
            retryCount,
            pushPid,
            injectPid,
            status,
            cityId
        );
    }

    private void logAlert(long cityId, String level, String message) {
        jdbcTemplate.update("INSERT INTO alert_logs (city_id, level, message) VALUES (?,?,?)", cityId, level, message);
    }

    private static class CitySession {
        private final long cityId;
        private final long scheduleId;
        private final Object lock = new Object();
        private volatile ManagedProcess push;
        private volatile ManagedProcess inject;
        private volatile ManagedProcess promo;
        private volatile boolean stopping;
        private volatile int retries;
        private volatile boolean muted;
        private volatile String currentSourceUrl;
        private volatile Instant promoStartedAt;
        private volatile int promoVideoDuration;
        private volatile boolean promoLoop;

        private CitySession(long cityId, long scheduleId) {
            this.cityId = cityId;
            this.scheduleId = scheduleId;
        }
    }

    private static class ManagedProcess {
        private final String type;
        private final List<String> args;
        private final Process process;
        private volatile boolean discarded;
        private volatile String lastErrorLine;

        private ManagedProcess(String type, List<String> args, Process process) {
            this.type = type;
            this.args = new ArrayList<String>(args);
            this.process = process;
        }

        private Long pid() {
            try {
                return process.pid();
            } catch (Throwable ignored) {
                return null;
            }
        }
    }

    private static class StreamConfig {
        private final String pushUrl;
        private final String pushKey;
        private final double volumeGain;
        private final String srsApp;
        private final String srsStream;

        private StreamConfig(String pushUrl, String pushKey, double volumeGain, String srsApp, String srsStream) {
            this.pushUrl = pushUrl;
            this.pushKey = pushKey;
            this.volumeGain = volumeGain;
            this.srsApp = srsApp == null || srsApp.isBlank() ? "live" : srsApp;
            this.srsStream = srsStream;
        }
    }

    private static class PromoVideo {
        private final String transcodedPath;
        private final String cityCode;
        private final int duration;

        private PromoVideo(String transcodedPath, String cityCode, int duration) {
            this.transcodedPath = transcodedPath;
            this.cityCode = cityCode;
            this.duration = duration;
        }
    }

    public static class PromoStatus {
        private final boolean inserting;
        private final boolean loop;
        private final int remainingSecs;
        private final Instant startedAt;
        private final int videoDuration;

        public PromoStatus(boolean inserting, boolean loop, int remainingSecs, Instant startedAt, int videoDuration) {
            this.inserting = inserting;
            this.loop = loop;
            this.remainingSecs = remainingSecs;
            this.startedAt = startedAt;
            this.videoDuration = videoDuration;
        }

        public boolean isInserting() {
            return inserting;
        }

        public boolean isLoop() {
            return loop;
        }

        public int getRemainingSecs() {
            return remainingSecs;
        }

        public Instant getStartedAt() {
            return startedAt;
        }

        public int getVideoDuration() {
            return videoDuration;
        }
    }
}

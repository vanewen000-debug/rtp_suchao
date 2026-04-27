package com.susuper.javahub.service;

import com.susuper.javahub.config.AppProperties;
import com.susuper.javahub.support.ApiException;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.annotation.PostConstruct;
import javax.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
public class TranscodeService {

    private static final Logger log = LoggerFactory.getLogger(TranscodeService.class);

    private final JdbcTemplate jdbcTemplate;
    private final AppProperties properties;
    private final BlockingQueue<Long> queue = new LinkedBlockingQueue<Long>(200);
    private final AtomicBoolean running = new AtomicBoolean(true);
    private final List<Thread> workers = new ArrayList<Thread>();

    public TranscodeService(JdbcTemplate jdbcTemplate, AppProperties properties) {
        this.jdbcTemplate = jdbcTemplate;
        this.properties = properties;
    }

    @PostConstruct
    public void startWorkers() {
        for (int i = 0; i < Math.max(1, properties.getTranscodeConcurrency()); i++) {
            Thread thread = new Thread(this::workerLoop, "transcode-worker-" + i);
            thread.setDaemon(true);
            thread.start();
            workers.add(thread);
        }
    }

    @PreDestroy
    public void shutdown() {
        running.set(false);
        for (Thread worker : workers) {
            worker.interrupt();
        }
    }

    public void enqueueVideo(long videoId) {
        if (!queue.offer(videoId)) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "transcode queue is full, try again later");
        }
    }

    public void requeuePending() {
        jdbcTemplate.query(
            "SELECT id FROM promotional_videos WHERE transcode_status IN ('pending','processing') ORDER BY id",
            rs -> {
                long id = rs.getLong(1);
                jdbcTemplate.update(
                    "UPDATE promotional_videos SET transcode_status='pending', progress_pct=0 WHERE id=?",
                    id
                );
                queue.offer(id);
            }
        );
    }

    private void workerLoop() {
        while (running.get()) {
            try {
                Long videoId = queue.take();
                process(videoId.longValue());
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                return;
            } catch (Exception ex) {
                log.warn("transcode worker error", ex);
            }
        }
    }

    private void process(long videoId) {
        VideoRow video = jdbcTemplate.query(
            "SELECT city_id, upload_path, stored_filename, transcode_status FROM promotional_videos WHERE id=?",
            rs -> rs.next()
                ? new VideoRow(rs.getLong("city_id"), rs.getString("upload_path"), rs.getString("stored_filename"), rs.getString("transcode_status"))
                : null,
            videoId
        );
        if (video == null || !"pending".equals(video.transcodeStatus)) {
            return;
        }

        jdbcTemplate.update(
            "UPDATE promotional_videos SET transcode_status='processing', transcode_error=NULL, progress_pct=0 WHERE id=?",
            videoId
        );

        try {
            String baseName = stripExt(video.storedFilename) + "_std.mp4";
            Path output = Paths.get(properties.getTranscodeDir(), String.valueOf(video.cityId), baseName).toAbsolutePath();
            Files.createDirectories(output.getParent());
            int srcDuration = probeDuration(Paths.get(video.uploadPath).toAbsolutePath());
            ProcessBuilder builder = new ProcessBuilder(buildTranscodeArgs(video.uploadPath, output.toString()));
            builder.redirectErrorStream(false);
            Process process = builder.start();

            StringBuilder stderr = new StringBuilder();
            try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(process.getErrorStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    stderr.append(line).append('\n');
                    int index = line.indexOf("time=");
                    if (index >= 0 && srcDuration > 0) {
                        String[] tokens = line.substring(index + 5).trim().split("\\s+");
                        if (tokens.length > 0) {
                            int secs = parseFfmpegTime(tokens[0]);
                            if (secs > 0) {
                                int pct = Math.min(99, (int) ((secs * 100.0) / srcDuration));
                                jdbcTemplate.update("UPDATE promotional_videos SET progress_pct=? WHERE id=?", pct, videoId);
                            }
                        }
                    }
                }
            }

            int exit = process.waitFor();
            if (exit != 0) {
                Files.deleteIfExists(output);
                fail(videoId, "ffmpeg exit code " + exit + "\n" + truncate(stderr.toString(), 1000));
                return;
            }

            int duration = probeDuration(output);
            String thumb = output.toString().replace(".mp4", "_thumb.jpg");
            createThumbnail(output, Paths.get(thumb));
            jdbcTemplate.update(
                "UPDATE promotional_videos SET transcode_status='done', transcoded_path=?, thumbnail_path=?, " +
                    "duration_seconds=?, transcode_error=NULL, progress_pct=100 WHERE id=?",
                output.toString(),
                Files.exists(Paths.get(thumb)) ? thumb : null,
                duration,
                videoId
            );
        } catch (Exception ex) {
            fail(videoId, ex.getMessage());
        }
    }

    private void fail(long videoId, String reason) {
        jdbcTemplate.update(
            "UPDATE promotional_videos SET transcode_status='failed', transcode_error=?, progress_pct=0 WHERE id=?",
            truncate(reason, 1000),
            videoId
        );
    }

    private List<String> buildTranscodeArgs(String inputPath, String outputPath) {
        String scale = properties.getTranscodeResolution().replace("x", ":");
        List<String> args = new ArrayList<String>();
        args.add(properties.getFfmpegBin());
        args.add("-i");
        args.add(inputPath);
        args.add("-c:v");
        args.add("libx264");
        args.add("-preset");
        args.add("veryfast");
        args.add("-profile:v");
        args.add("main");
        args.add("-level");
        args.add("4.0");
        args.add("-vf");
        args.add("scale=" + scale + ",fps=" + properties.getTranscodeFps() + ",format=yuv420p");
        args.add("-g");
        args.add(properties.getTranscodeGop());
        args.add("-keyint_min");
        args.add(properties.getTranscodeGop());
        args.add("-sc_threshold");
        args.add("0");
        args.add("-b:v");
        args.add("2500k");
        args.add("-maxrate");
        args.add("3000k");
        args.add("-bufsize");
        args.add("6000k");
        args.add("-c:a");
        args.add("aac");
        args.add("-b:a");
        args.add(properties.getTranscodeAudioBitrate());
        args.add("-ar");
        args.add(properties.getTranscodeAudioRate());
        args.add("-ac");
        args.add("2");
        args.add("-movflags");
        args.add("+faststart");
        args.add("-y");
        args.add(outputPath);
        return args;
    }

    private int probeDuration(Path filePath) throws Exception {
        Process process = new ProcessBuilder(
            properties.getFfprobeBin(),
            "-v", "error",
            "-show_entries", "format=duration",
            "-of", "default=noprint_wrappers=1:nokey=1",
            filePath.toString()
        ).start();
        String output;
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
            output = reader.readLine();
        }
        int exit = process.waitFor();
        if (exit != 0 || output == null || output.isBlank()) {
            return 0;
        }
        return (int) Double.parseDouble(output.trim());
    }

    private void createThumbnail(Path videoPath, Path thumbPath) {
        try {
            Process process = new ProcessBuilder(
                properties.getFfmpegBin(),
                "-ss", "1",
                "-i", videoPath.toString(),
                "-frames:v", "1",
                "-q:v", "3",
                "-y", thumbPath.toString()
            ).start();
            process.waitFor();
        } catch (Exception ignored) {
        }
    }

    private int parseFfmpegTime(String value) {
        try {
            String[] parts = value.split(":");
            if (parts.length != 3) {
                return 0;
            }
            int hours = Integer.parseInt(parts[0]);
            int minutes = Integer.parseInt(parts[1]);
            double seconds = Double.parseDouble(parts[2]);
            return (int) (hours * 3600 + minutes * 60 + seconds);
        } catch (Exception ex) {
            return 0;
        }
    }

    private String stripExt(String filename) {
        int index = filename.lastIndexOf('.');
        return index > 0 ? filename.substring(0, index) : filename;
    }

    private String truncate(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() <= max ? value : value.substring(0, max);
    }

    private static class VideoRow {
        private final long cityId;
        private final String uploadPath;
        private final String storedFilename;
        private final String transcodeStatus;

        private VideoRow(long cityId, String uploadPath, String storedFilename, String transcodeStatus) {
            this.cityId = cityId;
            this.uploadPath = uploadPath;
            this.storedFilename = storedFilename;
            this.transcodeStatus = transcodeStatus;
        }
    }
}

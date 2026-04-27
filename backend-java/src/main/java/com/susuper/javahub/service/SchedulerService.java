package com.susuper.javahub.service;

import com.susuper.javahub.support.ApiException;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
public class SchedulerService {

    private static final Logger log = LoggerFactory.getLogger(SchedulerService.class);

    private final JdbcTemplate jdbcTemplate;
    private final FfmpegService ffmpegService;
    private final Map<Long, Thread> runningThreads = new ConcurrentHashMap<Long, Thread>();
    private final Map<Long, ManualState> manualStates = new ConcurrentHashMap<Long, ManualState>();

    public SchedulerService(JdbcTemplate jdbcTemplate, FfmpegService ffmpegService) {
        this.jdbcTemplate = jdbcTemplate;
        this.ffmpegService = ffmpegService;
    }

    public boolean isRunning(long cityId) {
        Thread thread = runningThreads.get(cityId);
        return thread != null && thread.isAlive();
    }

    public void runSchedule(long cityId, long scheduleId, boolean forceNow) {
        if (isRunning(cityId)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "city " + cityId + " scheduler already running");
        }
        List<PlaybackItem> items = loadItems(scheduleId);
        if (items.isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "schedule " + scheduleId + " has no items");
        }
        updateScheduleStatus(scheduleId, "running");
        Thread thread = new Thread(() -> runTimed(cityId, scheduleId, items, forceNow), "scheduler-" + cityId);
        thread.setDaemon(true);
        runningThreads.put(cityId, thread);
        thread.start();
    }

    public void runScheduleManual(long cityId, long scheduleId) {
        if (isRunning(cityId) || manualStates.containsKey(cityId)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "city " + cityId + " scheduler already running");
        }
        List<PlaybackItem> items = loadItems(scheduleId);
        if (items.isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "schedule " + scheduleId + " has no items");
        }
        updateScheduleStatus(scheduleId, "running");
        ffmpegService.startCity(cityId, scheduleId, items.get(0));
        manualStates.put(cityId, new ManualState(scheduleId, items, 0));
    }

    public void advanceSchedule(long cityId) {
        ManualState state = manualStates.get(cityId);
        if (state == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "city " + cityId + " is not in manual mode");
        }
        state.index++;
        if (state.index >= state.items.size()) {
            manualStates.remove(cityId);
            ffmpegService.stopCity(cityId);
            updateScheduleStatus(state.scheduleId, "finished");
            return;
        }
        ffmpegService.switchSource(cityId, state.items.get(state.index));
    }

    public void stopSchedule(long cityId, long scheduleId) {
        Thread thread = runningThreads.remove(cityId);
        if (thread != null) {
            thread.interrupt();
        }
        manualStates.remove(cityId);
        ffmpegService.stopCity(cityId);
        updateScheduleStatus(scheduleId, "stopped");
    }

    public List<PlaybackItem> loadItems(long scheduleId) {
        return jdbcTemplate.query(
            "SELECT si.id, si.schedule_id, si.order_index, si.item_type, si.promo_video_id, si.loop_count, " +
                "si.stream_source_id, si.start_time, pv.transcoded_path, pv.transcode_status, ss.url " +
                "FROM schedule_items si " +
                "LEFT JOIN promotional_videos pv ON pv.id=si.promo_video_id " +
                "LEFT JOIN stream_sources ss ON ss.id=si.stream_source_id " +
                "WHERE si.schedule_id=? ORDER BY si.order_index ASC",
            (rs, rowNum) -> {
                PlaybackItem item = new PlaybackItem();
                item.setId(rs.getLong("id"));
                item.setScheduleId(rs.getLong("schedule_id"));
                item.setOrderIndex(rs.getInt("order_index"));
                item.setItemType(rs.getString("item_type"));
                long promoId = rs.getLong("promo_video_id");
                item.setPromoVideoId(rs.wasNull() ? null : promoId);
                item.setLoopCount(rs.getInt("loop_count"));
                long sourceId = rs.getLong("stream_source_id");
                item.setStreamSourceId(rs.wasNull() ? null : sourceId);
                item.setStartTime(rs.getString("start_time"));
                item.setTranscodedPath(rs.getString("transcoded_path"));
                item.setTranscodeStatus(rs.getString("transcode_status"));
                item.setStreamUrl(rs.getString("url"));
                if ("promo_video".equals(item.getItemType()) && !"done".equals(item.getTranscodeStatus())) {
                    throw new ApiException(HttpStatus.BAD_REQUEST,
                        "promo video id=" + item.getPromoVideoId() + " is not transcoded yet");
                }
                return item;
            },
            scheduleId
        );
    }

    private void runTimed(long cityId, long scheduleId, List<PlaybackItem> items, boolean forceNow) {
        try {
            if (!forceNow) {
                sleepUntil(items.get(0).getStartTime());
            }
            ffmpegService.startCity(cityId, scheduleId, items.get(0));
            for (int i = 1; i < items.size(); i++) {
                sleepUntil(items.get(i).getStartTime());
                ffmpegService.switchSource(cityId, items.get(i));
            }
            while (!Thread.currentThread().isInterrupted()) {
                Thread.sleep(1000L);
            }
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        } catch (Exception ex) {
            log.warn("scheduler run failed for city {}", cityId, ex);
        } finally {
            runningThreads.remove(cityId);
            ffmpegService.stopCity(cityId);
            String current = jdbcTemplate.query(
                "SELECT status FROM schedules WHERE id=?",
                rs -> rs.next() ? rs.getString(1) : "stopped",
                scheduleId
            );
            if (!"stopped".equals(current)) {
                updateScheduleStatus(scheduleId, "finished");
            }
        }
    }

    private void sleepUntil(String hhmm) throws InterruptedException {
        LocalDateTime target = LocalDateTime.of(LocalDate.now(ZoneId.systemDefault()), LocalTime.parse(hhmm + ":00".substring(hhmm.length() > 5 ? 0 : 0)));
        if (hhmm.length() == 5) {
            target = LocalDateTime.of(LocalDate.now(ZoneId.systemDefault()), LocalTime.parse(hhmm));
        }
        long millis = Duration.between(LocalDateTime.now(), target).toMillis();
        if (millis > 0) {
            Thread.sleep(millis);
        }
    }

    private void updateScheduleStatus(long scheduleId, String status) {
        jdbcTemplate.update("UPDATE schedules SET status=?, updated_at=CURRENT_TIMESTAMP WHERE id=?", status, scheduleId);
    }

    private static class ManualState {
        private final long scheduleId;
        private final List<PlaybackItem> items;
        private int index;

        private ManualState(long scheduleId, List<PlaybackItem> items, int index) {
            this.scheduleId = scheduleId;
            this.items = items;
            this.index = index;
        }
    }
}

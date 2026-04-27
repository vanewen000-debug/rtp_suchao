package com.susuper.javahub.controller;

import com.susuper.javahub.config.AppProperties;
import com.susuper.javahub.service.FfmpegService;
import com.susuper.javahub.service.PlaybackItem;
import com.susuper.javahub.service.SchedulerService;
import com.susuper.javahub.service.SystemMetricsService;
import com.susuper.javahub.service.TranscodeService;
import com.susuper.javahub.support.ApiException;
import com.susuper.javahub.support.AuthUser;
import com.susuper.javahub.support.JwtService;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import javax.servlet.http.HttpServletRequest;
import javax.validation.Valid;
import javax.validation.constraints.NotBlank;
import javax.validation.constraints.NotNull;
import javax.validation.constraints.Size;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementCreator;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@Validated
public class ApiController {

    private final JdbcTemplate jdbcTemplate;
    private final JwtService jwtService;
    private final AppProperties properties;
    private final TranscodeService transcodeService;
    private final FfmpegService ffmpegService;
    private final SchedulerService schedulerService;
    private final SystemMetricsService systemMetricsService;
    private final BCryptPasswordEncoder passwordEncoder = new BCryptPasswordEncoder();

    public ApiController(
        JdbcTemplate jdbcTemplate,
        JwtService jwtService,
        AppProperties properties,
        TranscodeService transcodeService,
        FfmpegService ffmpegService,
        SchedulerService schedulerService,
        SystemMetricsService systemMetricsService
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.jwtService = jwtService;
        this.properties = properties;
        this.transcodeService = transcodeService;
        this.ffmpegService = ffmpegService;
        this.schedulerService = schedulerService;
        this.systemMetricsService = systemMetricsService;
    }

    @GetMapping("/health")
    public Map<String, Object> health() {
        return mapOf("status", "ok", "ts", Instant.now().getEpochSecond());
    }

    @PostMapping("/hooks/srs/publish")
    public Map<String, Object> srsPublish() {
        return Collections.<String, Object>singletonMap("code", 0);
    }

    @PostMapping("/hooks/srs/unpublish")
    public Map<String, Object> srsUnpublish() {
        return Collections.<String, Object>singletonMap("code", 0);
    }

    @PostMapping("/api/auth/login")
    public Map<String, Object> login(@Valid @RequestBody LoginRequest request, HttpServletRequest httpRequest) {
        Map<String, Object> row = jdbcTemplate.query(
            "SELECT id, username, password_hash, role, city_id FROM users WHERE username=?",
            rs -> {
                if (!rs.next()) {
                    return null;
                }
                Map<String, Object> data = new HashMap<String, Object>();
                data.put("id", rs.getLong("id"));
                data.put("username", rs.getString("username"));
                data.put("password_hash", rs.getString("password_hash"));
                data.put("role", rs.getString("role"));
                long cityId = rs.getLong("city_id");
                data.put("city_id", rs.wasNull() ? null : cityId);
                return data;
            },
            request.username
        );
        if (row == null) {
            writeAuditLog(null, request.username, "", "LOGIN_FAIL", "用户不存在", clientIp(httpRequest));
            throw new ApiException(HttpStatus.UNAUTHORIZED, "invalid credentials");
        }
        if (!passwordEncoder.matches(request.password, String.valueOf(row.get("password_hash")))) {
            writeAuditLog(
                ((Number) row.get("id")).longValue(),
                String.valueOf(row.get("username")),
                String.valueOf(row.get("role")),
                "LOGIN_FAIL",
                "密码错误",
                clientIp(httpRequest)
            );
            throw new ApiException(HttpStatus.UNAUTHORIZED, "invalid credentials");
        }

        Long cityId = row.get("city_id") == null ? null : ((Number) row.get("city_id")).longValue();
        String token = jwtService.createToken(
            ((Number) row.get("id")).longValue(),
            String.valueOf(row.get("username")),
            String.valueOf(row.get("role")),
            cityId
        );
        writeAuditLog(
            ((Number) row.get("id")).longValue(),
            String.valueOf(row.get("username")),
            String.valueOf(row.get("role")),
            "LOGIN",
            "",
            clientIp(httpRequest)
        );
        Map<String, Object> user = mapOf(
            "id", row.get("id"),
            "username", row.get("username"),
            "role", row.get("role"),
            "cityId", cityId
        );
        return ok(mapOf("token", token, "user", user));
    }

    @GetMapping("/api/system/metrics")
    public Map<String, Object> metrics() {
        SystemMetricsService.NetworkStats stats = systemMetricsService.getStats();
        return ok(mapOf("uploadMbps", stats.getUploadMbps(), "downloadMbps", stats.getDownloadMbps()));
    }

    @GetMapping("/api/cities")
    public Map<String, Object> listCities() {
        List<Map<String, Object>> cities = jdbcTemplate.query(
            "SELECT id, name, code FROM cities ORDER BY id",
            (rs, rowNum) -> mapOf("id", rs.getLong("id"), "name", rs.getString("name"), "code", rs.getString("code"))
        );
        return ok(cities);
    }

    @PostMapping("/api/cities")
    @Transactional
    public Map<String, Object> createCity(@Valid @RequestBody CreateCityRequest request, HttpServletRequest httpRequest) {
        requireSuperAdmin(currentUser(httpRequest));
        String name = request.name.trim();
        String code = request.code.trim().toLowerCase(Locale.ROOT);
        try {
            KeyHolder keyHolder = new GeneratedKeyHolder();
            jdbcTemplate.update(connection -> {
                java.sql.PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO cities (name, code) VALUES (?, ?)",
                    new String[]{"id"}
                );
                ps.setString(1, name);
                ps.setString(2, code);
                return ps;
            }, keyHolder);
            Number key = keyHolder.getKey();
            if (key == null) {
                throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "create city failed");
            }
            long cityId = key.longValue();
            jdbcTemplate.update("INSERT INTO stream_configs (city_id, srs_stream) VALUES (?, ?)", cityId, code);
            jdbcTemplate.update("INSERT INTO ffmpeg_processes (city_id, status) VALUES (?, 'idle')", cityId);
            AuthUser user = currentUser(httpRequest);
            writeAuditLog(user.getUserId(), user.getUsername(), user.getRole(),
                "CREATE_CITY", "新增分省: " + name + "(" + code + ")", clientIp(httpRequest));
            return ok(Collections.<String, Object>singletonMap("id", cityId));
        } catch (Exception ex) {
            if (ex.getMessage() != null && ex.getMessage().contains("UNIQUE")) {
                throw new ApiException(HttpStatus.CONFLICT, "city name or code already exists");
            }
            if (ex instanceof ApiException) {
                throw (ApiException) ex;
            }
            throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, ex.getMessage());
        }
    }

    @DeleteMapping("/api/cities/{cityId}")
    public Map<String, Object> deleteCity(@PathVariable long cityId, HttpServletRequest request) {
        requireSuperAdmin(currentUser(request));
        Map<String, Object> city = jdbcTemplate.query(
            "SELECT id, name, code FROM cities WHERE id=?",
            rs -> rs.next() ? mapOf("id", rs.getLong("id"), "name", rs.getString("name"), "code", rs.getString("code")) : null,
            cityId
        );
        if (city == null) {
            throw new ApiException(HttpStatus.NOT_FOUND, "city not found");
        }
        jdbcTemplate.update("DELETE FROM cities WHERE id=?", cityId);
        AuthUser user = currentUser(request);
        writeAuditLog(user.getUserId(), user.getUsername(), user.getRole(),
            "DELETE_CITY", "删除分省: " + city.get("name") + "(" + city.get("code") + ")", clientIp(request));
        return ok(Collections.<String, Object>singletonMap("deleted", true));
    }

    @GetMapping("/api/cities/{cityId}/status")
    public Map<String, Object> cityStatus(@PathVariable long cityId, HttpServletRequest request) {
        assertCityAccess(currentUser(request), cityId);
        Map<String, Object> base = jdbcTemplate.query(
            "SELECT id, city_id, schedule_id, push_pid, inject_pid, status, current_item_id, retry_count, " +
                "strftime('%Y-%m-%d %H:%M:%S', last_started_at) AS last_started_at, direct_source_name " +
                "FROM ffmpeg_processes WHERE city_id=?",
            rs -> {
                if (!rs.next()) {
                    return null;
                }
                Map<String, Object> data = new LinkedHashMap<String, Object>();
                data.put("id", rs.getLong("id"));
                data.put("cityId", rs.getLong("city_id"));
                long scheduleId = rs.getLong("schedule_id");
                data.put("scheduleId", rs.wasNull() ? null : scheduleId);
                long pushPid = rs.getLong("push_pid");
                data.put("pushPid", rs.wasNull() ? null : pushPid);
                long injectPid = rs.getLong("inject_pid");
                data.put("injectPid", rs.wasNull() ? null : injectPid);
                data.put("status", rs.getString("status"));
                long currentItemId = rs.getLong("current_item_id");
                data.put("currentItemId", rs.wasNull() ? null : currentItemId);
                data.put("retryCount", rs.getInt("retry_count"));
                data.put("lastStartedAt", rs.getString("last_started_at"));
                data.put("directSourceName", rs.getString("direct_source_name"));
                return data;
            },
            cityId
        );
        if (base == null) {
            throw new ApiException(HttpStatus.NOT_FOUND, "status not found");
        }

        String status = String.valueOf(base.get("status"));
        if (("streaming".equals(status) || "warming".equals(status)) && !ffmpegService.hasSession(cityId)) {
            jdbcTemplate.update("UPDATE ffmpeg_processes SET status='idle', current_item_id=NULL WHERE city_id=?", cityId);
            base.put("status", "idle");
            base.put("currentItemId", null);
        }

        Map<String, Object> result = new LinkedHashMap<String, Object>(base);
        result.remove("directSourceName");
        if (base.get("directSourceName") != null && !String.valueOf(base.get("directSourceName")).isBlank()) {
            result.put("currentItemName", base.get("directSourceName"));
        }
        result.put("schedulerActive", schedulerService.isRunning(cityId));
        FfmpegService.PromoStatus promoStatus = ffmpegService.promoStatus(cityId);
        result.put("promoInserting", promoStatus.isInserting());
        result.put("promoLoop", promoStatus.isLoop());
        result.put("promoRemainingSecs", promoStatus.getRemainingSecs());
        result.put("promoVideoDuration", promoStatus.getVideoDuration());
        result.put("promoStartedAt", promoStatus.getStartedAt() == null ? null : promoStatus.getStartedAt().toString());

        Long scheduleId = asLong(base.get("scheduleId"));
        if (scheduleId != null) {
            String scheduleStatus = jdbcTemplate.query(
                "SELECT status FROM schedules WHERE id=?",
                rs -> rs.next() ? rs.getString(1) : null,
                scheduleId
            );
            result.put("scheduleStatus", scheduleStatus);
        }

        Long currentItemId = asLong(base.get("currentItemId"));
        if (currentItemId != null) {
            Map<String, Object> item = jdbcTemplate.query(
                "SELECT item_type, promo_video_id, stream_source_id, order_index FROM schedule_items WHERE id=?",
                rs -> rs.next() ? mapOf(
                    "itemType", rs.getString("item_type"),
                    "promoVideoId", nullableLong(rs, "promo_video_id"),
                    "streamSourceId", nullableLong(rs, "stream_source_id"),
                    "orderIndex", rs.getInt("order_index")
                ) : null,
                currentItemId
            );
            if (item != null) {
                String name = resolveItemName(item);
                if (name != null && !name.isBlank()) {
                    result.put("currentItemName", name);
                }
                int orderIndex = ((Number) item.get("orderIndex")).intValue();
                result.put("currentItemIndex", orderIndex + 1);
                if (scheduleId != null) {
                    Map<String, Object> next = jdbcTemplate.query(
                        "SELECT item_type, start_time, stream_source_id, promo_video_id FROM schedule_items " +
                            "WHERE schedule_id=? AND order_index=?",
                        rs -> rs.next() ? mapOf(
                            "itemType", rs.getString("item_type"),
                            "startTime", rs.getString("start_time"),
                            "streamSourceId", nullableLong(rs, "stream_source_id"),
                            "promoVideoId", nullableLong(rs, "promo_video_id")
                        ) : null,
                        scheduleId, orderIndex + 1
                    );
                    if (next != null) {
                        result.put("nextItemTime", next.get("startTime"));
                        String nextName = resolveItemName(next);
                        if (nextName != null && !nextName.isBlank()) {
                            result.put("nextItemName", nextName);
                        }
                    }
                }
            }
        } else {
            result.put("currentItemIndex", 0);
        }

        int todayItemCount = jdbcTemplate.query(
            "SELECT COUNT(*) FROM schedule_items si JOIN schedules s ON si.schedule_id=s.id WHERE s.city_id=? AND s.date=?",
            rs -> rs.next() ? rs.getInt(1) : 0,
            cityId, LocalDate.now().toString()
        );
        result.put("todayItemCount", todayItemCount);
        return ok(result);
    }

    @GetMapping("/api/users")
    public Map<String, Object> listUsers(HttpServletRequest request) {
        requireSuperAdmin(currentUser(request));
        List<Map<String, Object>> users = jdbcTemplate.query(
            "SELECT id, username, role, city_id, phone, strftime('%Y-%m-%d %H:%M:%S', created_at) created_at FROM users ORDER BY id",
            (rs, rowNum) -> mapOf(
                "id", rs.getLong("id"),
                "username", rs.getString("username"),
                "role", rs.getString("role"),
                "cityId", nullableLong(rs, "city_id"),
                "phone", rs.getString("phone"),
                "createdAt", rs.getString("created_at")
            )
        );
        return ok(users);
    }

    @PostMapping("/api/users")
    public Map<String, Object> createUser(@Valid @RequestBody CreateUserRequest body, HttpServletRequest request) {
        requireSuperAdmin(currentUser(request));
        if ("city_admin".equals(body.role) && body.cityId == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "cityId required for city_admin");
        }
        try {
            KeyHolder keyHolder = new GeneratedKeyHolder();
            jdbcTemplate.update(connection -> {
                java.sql.PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO users (username, password_hash, role, city_id, phone) VALUES (?,?,?,?,?)",
                    new String[]{"id"}
                );
                ps.setString(1, body.username);
                ps.setString(2, passwordEncoder.encode(body.password));
                ps.setString(3, body.role);
                if (body.cityId == null) {
                    ps.setObject(4, null);
                } else {
                    ps.setLong(4, body.cityId);
                }
                ps.setString(5, body.phone == null || body.phone.isBlank() ? null : body.phone.trim());
                return ps;
            }, keyHolder);
            long id = Objects.requireNonNull(keyHolder.getKey()).longValue();
            AuthUser user = currentUser(request);
            writeAuditLog(user.getUserId(), user.getUsername(), user.getRole(),
                "CREATE_USER", "新用户: " + body.username + "(" + body.role + ")", clientIp(request));
            return ok(Collections.<String, Object>singletonMap("id", id));
        } catch (Exception ex) {
            if (ex.getMessage() != null && ex.getMessage().contains("UNIQUE")) {
                throw new ApiException(HttpStatus.CONFLICT, "username already exists");
            }
            throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, ex.getMessage());
        }
    }

    @DeleteMapping("/api/users/{userId}")
    public Map<String, Object> deleteUser(@PathVariable long userId, HttpServletRequest request) {
        AuthUser caller = currentUser(request);
        requireSuperAdmin(caller);
        if (caller.getUserId() == userId) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "不能删除自己的账号");
        }
        String role = jdbcTemplate.query("SELECT role FROM users WHERE id=?", rs -> rs.next() ? rs.getString(1) : null, userId);
        if (role == null) {
            throw new ApiException(HttpStatus.NOT_FOUND, "用户不存在");
        }
        if ("super_admin".equals(role)) {
            Integer count = jdbcTemplate.query("SELECT COUNT(*) FROM users WHERE role='super_admin'", rs -> rs.next() ? rs.getInt(1) : 0);
            if (count != null && count <= 1) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "不能删除最后一个超级管理员");
            }
        }
        jdbcTemplate.update("DELETE FROM users WHERE id=?", userId);
        writeAuditLog(caller.getUserId(), caller.getUsername(), caller.getRole(),
            "DELETE_USER", "删除用户 ID: " + userId, clientIp(request));
        return ok(Collections.<String, Object>singletonMap("deleted", true));
    }

    @PutMapping("/api/users/{userId}/password")
    public Map<String, Object> changePassword(@PathVariable long userId, @Valid @RequestBody ChangePasswordRequest body,
                                              HttpServletRequest request) {
        AuthUser caller = currentUser(request);
        requireSuperAdmin(caller);
        Integer exists = jdbcTemplate.query("SELECT COUNT(*) FROM users WHERE id=?", rs -> rs.next() ? rs.getInt(1) : 0, userId);
        if (exists == null || exists == 0) {
            throw new ApiException(HttpStatus.NOT_FOUND, "用户不存在");
        }
        jdbcTemplate.update("UPDATE users SET password_hash=? WHERE id=?", passwordEncoder.encode(body.password), userId);
        writeAuditLog(caller.getUserId(), caller.getUsername(), caller.getRole(),
            "CHANGE_PASSWORD", "重置用户 ID: " + userId + " 的密码", clientIp(request));
        return ok(Collections.<String, Object>singletonMap("updated", true));
    }

    @GetMapping("/api/stream-sources")
    public Map<String, Object> listStreamSources() {
        List<Map<String, Object>> rows = jdbcTemplate.query(
            "SELECT id, name, url, match_datetime, round, channel, remark, is_active, " +
                "strftime('%Y-%m-%d %H:%M:%S', created_at) created_at FROM stream_sources ORDER BY id",
            (rs, rowNum) -> mapOf(
                "id", rs.getLong("id"),
                "name", rs.getString("name"),
                "url", rs.getString("url"),
                "matchDatetime", rs.getString("match_datetime"),
                "round", rs.getString("round"),
                "channel", rs.getString("channel"),
                "remark", rs.getString("remark"),
                "isActive", rs.getInt("is_active") == 1,
                "createdAt", rs.getString("created_at")
            )
        );
        return ok(rows);
    }

    @PostMapping("/api/stream-sources")
    public Map<String, Object> createStreamSource(@Valid @RequestBody StreamSourceRequest body, HttpServletRequest request) {
        requireSuperAdmin(currentUser(request));
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            java.sql.PreparedStatement ps = connection.prepareStatement(
                "INSERT INTO stream_sources (name, url, match_datetime, round, channel, remark, is_active) VALUES (?,?,?,?,?,?,?)",
                new String[]{"id"}
            );
            ps.setString(1, body.name);
            ps.setString(2, body.url);
            ps.setString(3, body.matchDatetime);
            ps.setString(4, body.round);
            ps.setString(5, body.channel);
            ps.setString(6, body.remark);
            ps.setInt(7, body.isActive == null || body.isActive ? 1 : 0);
            return ps;
        }, keyHolder);
        return ok(Collections.<String, Object>singletonMap("id", Objects.requireNonNull(keyHolder.getKey()).longValue()));
    }

    @PutMapping("/api/stream-sources/{id}")
    public Map<String, Object> updateStreamSource(@PathVariable long id, @Valid @RequestBody StreamSourceRequest body,
                                                  HttpServletRequest request) {
        requireSuperAdmin(currentUser(request));
        jdbcTemplate.update(
            "UPDATE stream_sources SET name=?, url=?, match_datetime=?, round=?, channel=?, remark=?, is_active=? WHERE id=?",
            body.name, body.url, body.matchDatetime, body.round, body.channel, body.remark,
            body.isActive == null || body.isActive ? 1 : 0, id
        );
        return ok(Collections.<String, Object>singletonMap("updated", true));
    }

    @DeleteMapping("/api/stream-sources/{id}")
    public Map<String, Object> deleteStreamSource(@PathVariable long id, HttpServletRequest request) {
        requireSuperAdmin(currentUser(request));
        jdbcTemplate.update("DELETE FROM stream_sources WHERE id=?", id);
        return ok(Collections.<String, Object>singletonMap("deleted", true));
    }

    @GetMapping("/api/stream-sources/template")
    public ResponseEntity<byte[]> downloadTemplate(HttpServletRequest request) {
        requireSuperAdmin(currentUser(request));
        String csv = "\uFEFF名称,比赛时间,轮次,所属频道,直播流地址,备注\n"
            + "泰州 vs 南京,2025-06-01 19:30,第3轮,JSTV-2,rtmp://example.com/live/streamA,示例行请删除\n";
        return ResponseEntity.ok()
            .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"stream_sources_template.csv\"")
            .contentType(MediaType.parseMediaType("text/csv; charset=utf-8"))
            .body(csv.getBytes(StandardCharsets.UTF_8));
    }

    @PostMapping("/api/stream-sources/import")
    public Map<String, Object> importStreamSources(@RequestParam("file") MultipartFile file, HttpServletRequest request) throws IOException {
        requireSuperAdmin(currentUser(request));
        List<String> lines = Files.readAllLines(copyMultipartToTemp(file), StandardCharsets.UTF_8);
        if (lines.isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "empty CSV");
        }
        int imported = 0;
        int skipped = 0;
        for (int i = 1; i < lines.size(); i++) {
            String line = lines.get(i).trim();
            if (line.isEmpty()) {
                continue;
            }
            String[] cols = line.split(",", -1);
            String name = cols.length > 0 ? cols[0].trim() : "";
            String matchDatetime = cols.length > 1 ? normalizeMatchDatetime(cols[1].trim()) : null;
            String round = cols.length > 2 ? nullableBlank(cols[2].trim()) : null;
            String channel = cols.length > 3 ? nullableBlank(cols[3].trim()) : null;
            String url = cols.length > 4 ? cols[4].trim() : "";
            String remark = cols.length > 5 ? nullableBlank(cols[5].trim()) : null;
            if (url.isBlank()) {
                skipped++;
                continue;
            }
            if (name.isBlank()) {
                name = url;
            }
            try {
                jdbcTemplate.update(
                    "INSERT INTO stream_sources (name, url, match_datetime, round, channel, remark, is_active) VALUES (?,?,?,?,?,?,1)",
                    name, url, nullableBlank(matchDatetime), round, channel, remark
                );
                imported++;
            } catch (Exception ex) {
                skipped++;
            }
        }
        return ok(mapOf("imported", imported, "skipped", skipped));
    }

    @GetMapping("/api/cities/{cityId}/videos")
    public Map<String, Object> listVideos(@PathVariable long cityId, HttpServletRequest request) {
        assertCityAccess(currentUser(request), cityId);
        List<Map<String, Object>> videos = jdbcTemplate.query(
            "SELECT id, city_id, original_filename, stored_filename, transcode_status, transcode_error, duration_seconds, " +
                "display_name, thumbnail_path, strftime('%Y-%m-%d %H:%M:%S', created_at) created_at, progress_pct " +
                "FROM promotional_videos WHERE city_id=? ORDER BY created_at DESC",
            (rs, rowNum) -> {
                String thumbPath = rs.getString("thumbnail_path");
                return mapOf(
                    "id", rs.getLong("id"),
                    "cityId", rs.getLong("city_id"),
                    "originalFilename", rs.getString("original_filename"),
                    "storedFilename", rs.getString("stored_filename"),
                    "displayName", rs.getString("display_name"),
                    "hasThumbnail", thumbPath != null && !thumbPath.isBlank(),
                    "transcodeStatus", rs.getString("transcode_status"),
                    "transcodeError", rs.getString("transcode_error"),
                    "durationSeconds", nullableInteger(rs, "duration_seconds"),
                    "createdAt", rs.getString("created_at"),
                    "progressPct", rs.getInt("progress_pct")
                );
            },
            cityId
        );
        return ok(videos);
    }

    @PutMapping("/api/cities/{cityId}/videos/{videoId}")
    public Map<String, Object> updateVideo(@PathVariable long cityId, @PathVariable long videoId,
                                           @Valid @RequestBody RenameVideoRequest body, HttpServletRequest request) {
        assertCityAccess(currentUser(request), cityId);
        jdbcTemplate.update("UPDATE promotional_videos SET display_name=? WHERE id=? AND city_id=?", body.displayName, videoId, cityId);
        return ok(Collections.<String, Object>singletonMap("updated", true));
    }

    @GetMapping("/api/cities/{cityId}/videos/{videoId}/thumbnail")
    public ResponseEntity<FileSystemResource> thumbnail(@PathVariable long cityId, @PathVariable long videoId,
                                                        HttpServletRequest request) {
        assertCityAccess(currentUser(request), cityId);
        String thumbPath = jdbcTemplate.query(
            "SELECT COALESCE(thumbnail_path,'') FROM promotional_videos WHERE id=? AND city_id=?",
            rs -> rs.next() ? rs.getString(1) : "",
            videoId, cityId
        );
        if (thumbPath == null || thumbPath.isBlank() || !Files.exists(Paths.get(thumbPath))) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
        }
        return ResponseEntity.ok(new FileSystemResource(thumbPath));
    }

    @PostMapping("/api/cities/{cityId}/videos/upload")
    public ResponseEntity<Map<String, Object>> uploadVideo(@PathVariable long cityId, @RequestParam("file") MultipartFile file,
                                                           HttpServletRequest request) throws IOException {
        assertCityAccess(currentUser(request), cityId);
        if (file.isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "file required");
        }
        String originalName = file.getOriginalFilename() == null ? "" : file.getOriginalFilename();
        if (!originalName.toLowerCase(Locale.ROOT).endsWith(".mp4")) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "only .mp4 files allowed");
        }

        Path cityUploadDir = Paths.get(properties.getUploadDir(), String.valueOf(cityId)).toAbsolutePath();
        Files.createDirectories(cityUploadDir);
        long usedBytes = dirSize(cityUploadDir);
        long maxBytes = 1L << 30;
        if (usedBytes + file.getSize() > maxBytes) {
            throw new ApiException(HttpStatus.PAYLOAD_TOO_LARGE, "存储配额已满（上限 1 GB），请删除旧文件后重试");
        }

        String storedName = System.nanoTime() + "_" + originalName;
        Path uploadPath = cityUploadDir.resolve(storedName);
        file.transferTo(uploadPath);

        KeyHolder keyHolder = new GeneratedKeyHolder();
        AuthUser user = currentUser(request);
        jdbcTemplate.update(connection -> {
            java.sql.PreparedStatement ps = connection.prepareStatement(
                "INSERT INTO promotional_videos (city_id, original_filename, stored_filename, upload_path, created_by) VALUES (?,?,?,?,?)",
                new String[]{"id"}
            );
            ps.setLong(1, cityId);
            ps.setString(2, originalName);
            ps.setString(3, storedName);
            ps.setString(4, uploadPath.toString());
            ps.setLong(5, user.getUserId());
            return ps;
        }, keyHolder);
        long videoId = Objects.requireNonNull(keyHolder.getKey()).longValue();
        try {
            transcodeService.enqueueVideo(videoId);
            return ResponseEntity.ok(ok(mapOf("id", videoId, "transcodeStatus", "pending")));
        } catch (ApiException ex) {
            return ResponseEntity.status(HttpStatus.ACCEPTED).body(ok(mapOf("id", videoId, "warning", ex.getMessage())));
        }
    }

    @DeleteMapping("/api/cities/{cityId}/videos/{videoId}")
    public Map<String, Object> deleteVideo(@PathVariable long cityId, @PathVariable long videoId, HttpServletRequest request) {
        assertCityAccess(currentUser(request), cityId);
        Map<String, Object> paths = jdbcTemplate.query(
            "SELECT upload_path, transcoded_path, thumbnail_path FROM promotional_videos WHERE id=? AND city_id=?",
            rs -> rs.next() ? mapOf("upload", rs.getString(1), "transcoded", rs.getString(2), "thumb", rs.getString(3)) : null,
            videoId, cityId
        );
        jdbcTemplate.update("DELETE FROM promotional_videos WHERE id=? AND city_id=?", videoId, cityId);
        if (paths != null) {
            deleteQuietly(stringVal(paths.get("upload")));
            deleteQuietly(stringVal(paths.get("transcoded")));
            deleteQuietly(stringVal(paths.get("thumb")));
        }
        return ok(Collections.<String, Object>singletonMap("deleted", true));
    }

    @PostMapping("/api/cities/{cityId}/videos/{videoId}/retranscode")
    public Map<String, Object> retranscode(@PathVariable long cityId, @PathVariable long videoId, HttpServletRequest request) {
        assertCityAccess(currentUser(request), cityId);
        Map<String, Object> row = jdbcTemplate.query(
            "SELECT upload_path, transcode_status FROM promotional_videos WHERE id=? AND city_id=?",
            rs -> rs.next() ? mapOf("uploadPath", rs.getString(1), "status", rs.getString(2)) : null,
            videoId, cityId
        );
        if (row == null) {
            throw new ApiException(HttpStatus.NOT_FOUND, "video not found");
        }
        if ("processing".equals(row.get("status"))) {
            throw new ApiException(HttpStatus.CONFLICT, "transcode already in progress");
        }
        if (!Files.exists(Paths.get(String.valueOf(row.get("uploadPath"))))) {
            throw new ApiException(HttpStatus.GONE, "source file not found on disk");
        }
        jdbcTemplate.update(
            "UPDATE promotional_videos SET transcode_status='pending', transcode_error=NULL, progress_pct=0 WHERE id=?",
            videoId
        );
        transcodeService.enqueueVideo(videoId);
        return ok(Collections.<String, Object>singletonMap("queued", true));
    }

    @GetMapping("/api/cities/{cityId}/stream-config")
    public Map<String, Object> getStreamConfig(@PathVariable long cityId, HttpServletRequest request) {
        assertCityAccess(currentUser(request), cityId);
        Map<String, Object> config = jdbcTemplate.query(
            "SELECT id, city_id, push_url, push_key, volume_gain, srs_app, srs_stream, config_locked FROM stream_configs WHERE city_id=?",
            rs -> rs.next() ? mapOf(
                "id", rs.getLong("id"),
                "cityId", rs.getLong("city_id"),
                "pushUrl", rs.getString("push_url"),
                "pushKey", rs.getString("push_key"),
                "volumeGain", rs.getDouble("volume_gain"),
                "srsApp", rs.getString("srs_app"),
                "srsStream", rs.getString("srs_stream"),
                "configLocked", rs.getInt("config_locked") == 1
            ) : null,
            cityId
        );
        if (config == null) {
            throw new ApiException(HttpStatus.NOT_FOUND, "stream config not found");
        }
        return ok(config);
    }

    @PutMapping("/api/cities/{cityId}/stream-config")
    public Map<String, Object> updateStreamConfig(@PathVariable long cityId, @RequestBody UpdateStreamConfigRequest body,
                                                  HttpServletRequest request) {
        assertCityAccess(currentUser(request), cityId);
        if (body.volumeGain != null && (body.volumeGain < 1.0 || body.volumeGain > 2.0)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "volumeGain must be between 1.0 and 2.0");
        }
        List<String> setParts = new ArrayList<String>();
        List<Object> args = new ArrayList<Object>();
        setParts.add("updated_at=CURRENT_TIMESTAMP");
        if (body.pushUrl != null) {
            setParts.add("push_url=?");
            args.add(body.pushUrl);
        }
        if (body.pushKey != null) {
            setParts.add("push_key=?");
            args.add(body.pushKey);
            setParts.add("config_locked=" + (body.pushKey.isBlank() ? "0" : "1"));
        }
        if (body.volumeGain != null) {
            setParts.add("volume_gain=?");
            args.add(body.volumeGain);
        }
        args.add(cityId);
        jdbcTemplate.update("UPDATE stream_configs SET " + String.join(",", setParts) + " WHERE city_id=?", args.toArray());
        return ok(Collections.<String, Object>singletonMap("updated", true));
    }

    @GetMapping("/api/cities/{cityId}/schedules")
    public Map<String, Object> listSchedules(@PathVariable long cityId, @RequestParam(value = "date", required = false) String date,
                                             HttpServletRequest request) {
        assertCityAccess(currentUser(request), cityId);
        List<Map<String, Object>> schedules = jdbcTemplate.query(
            date == null || date.isBlank()
                ? "SELECT id, city_id, date, status, strftime('%Y-%m-%d %H:%M:%S', created_at) created_at, " +
                    "strftime('%Y-%m-%d %H:%M:%S', updated_at) updated_at FROM schedules WHERE city_id=? ORDER BY date DESC LIMIT 30"
                : "SELECT id, city_id, date, status, strftime('%Y-%m-%d %H:%M:%S', created_at) created_at, " +
                    "strftime('%Y-%m-%d %H:%M:%S', updated_at) updated_at FROM schedules WHERE city_id=? AND date=? ORDER BY date DESC",
            (rs, rowNum) -> mapOf(
                "id", rs.getLong("id"),
                "cityId", rs.getLong("city_id"),
                "date", rs.getString("date"),
                "status", rs.getString("status"),
                "createdAt", rs.getString("created_at"),
                "updatedAt", rs.getString("updated_at")
            ),
            date == null || date.isBlank() ? new Object[]{cityId} : new Object[]{cityId, date}
        );
        for (Map<String, Object> schedule : schedules) {
            long scheduleId = ((Number) schedule.get("id")).longValue();
            if ("running".equals(schedule.get("status")) && !schedulerService.isRunning(cityId)) {
                String fpStatus = jdbcTemplate.query(
                    "SELECT status FROM ffmpeg_processes WHERE city_id=? AND schedule_id=?",
                    rs -> rs.next() ? rs.getString(1) : "",
                    cityId, scheduleId
                );
                if (!"streaming".equals(fpStatus) && !"warming".equals(fpStatus)) {
                    schedule.put("status", "stopped");
                    jdbcTemplate.update("UPDATE schedules SET status='stopped' WHERE id=?", scheduleId);
                }
            }
            List<Map<String, Object>> items = jdbcTemplate.query(
                "SELECT id, schedule_id, order_index, item_type, promo_video_id, loop_count, stream_source_id, start_time " +
                    "FROM schedule_items WHERE schedule_id=? ORDER BY order_index ASC",
                (rs, rowNum) -> mapOf(
                    "id", rs.getLong("id"),
                    "scheduleId", rs.getLong("schedule_id"),
                    "orderIndex", rs.getInt("order_index"),
                    "itemType", rs.getString("item_type"),
                    "promoVideoId", nullableLong(rs, "promo_video_id"),
                    "loopCount", rs.getInt("loop_count"),
                    "streamSourceId", nullableLong(rs, "stream_source_id"),
                    "startTime", rs.getString("start_time")
                ),
                scheduleId
            );
            schedule.put("items", items);
        }
        return ok(schedules);
    }

    @PostMapping("/api/cities/{cityId}/schedules")
    public Map<String, Object> createSchedule(@PathVariable long cityId, @Valid @RequestBody CreateScheduleRequest body,
                                              HttpServletRequest request) {
        assertCityAccess(currentUser(request), cityId);
        try {
            KeyHolder keyHolder = new GeneratedKeyHolder();
            jdbcTemplate.update(connection -> {
                java.sql.PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO schedules (city_id, date) VALUES (?,?)",
                    new String[]{"id"}
                );
                ps.setLong(1, cityId);
                ps.setString(2, body.date);
                return ps;
            }, keyHolder);
            return ok(Collections.<String, Object>singletonMap("id", Objects.requireNonNull(keyHolder.getKey()).longValue()));
        } catch (Exception ex) {
            if (ex.getMessage() != null && ex.getMessage().contains("UNIQUE")) {
                throw new ApiException(HttpStatus.CONFLICT, "schedule for this date already exists");
            }
            throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, ex.getMessage());
        }
    }

    @PutMapping("/api/cities/{cityId}/schedules/{scheduleId}/items")
    @Transactional
    public Map<String, Object> updateScheduleItems(@PathVariable long cityId, @PathVariable long scheduleId,
                                                   @RequestBody List<ScheduleItemRequest> items, HttpServletRequest request) {
        assertCityAccess(currentUser(request), cityId);
        String status = jdbcTemplate.query(
            "SELECT status FROM schedules WHERE id=? AND city_id=?",
            rs -> rs.next() ? rs.getString(1) : null,
            scheduleId, cityId
        );
        if (status == null) {
            throw new ApiException(HttpStatus.NOT_FOUND, "schedule not found");
        }
        if (!"draft".equals(status) && !"stopped".equals(status)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "can only edit draft or stopped schedules");
        }
        checkTimeOverlap(items);
        jdbcTemplate.update("DELETE FROM schedule_items WHERE schedule_id=?", scheduleId);
        items.sort(Comparator.comparingInt(a -> a.orderIndex));
        for (int i = 0; i < items.size(); i++) {
            ScheduleItemRequest item = items.get(i);
            jdbcTemplate.update(
                "INSERT INTO schedule_items (schedule_id, order_index, item_type, promo_video_id, loop_count, stream_source_id, start_time) " +
                    "VALUES (?,?,?,?,?,?,?)",
                scheduleId,
                i,
                item.itemType,
                item.promoVideoId,
                item.loopCount == 0 ? -1 : item.loopCount,
                item.streamSourceId,
                item.startTime
            );
        }
        return ok(Collections.<String, Object>singletonMap("updated", items.size()));
    }

    @PostMapping("/api/cities/{cityId}/schedules/{scheduleId}/start")
    public Map<String, Object> startSchedule(@PathVariable long cityId, @PathVariable long scheduleId,
                                             @RequestBody(required = false) StartScheduleRequest body, HttpServletRequest request) {
        assertCityAccess(currentUser(request), cityId);
        boolean manual = body != null && body.manual;
        boolean forceNow = body != null && body.forceNow;
        if (manual) {
            schedulerService.runScheduleManual(cityId, scheduleId);
        } else {
            schedulerService.runSchedule(cityId, scheduleId, forceNow);
        }
        return ok(mapOf("started", true, "manual", manual, "forceNow", forceNow));
    }

    @PostMapping("/api/cities/{cityId}/schedules/{scheduleId}/stop")
    public Map<String, Object> stopSchedule(@PathVariable long cityId, @PathVariable long scheduleId, HttpServletRequest request) {
        assertCityAccess(currentUser(request), cityId);
        schedulerService.stopSchedule(cityId, scheduleId);
        return ok(Collections.<String, Object>singletonMap("stopped", true));
    }

    @PostMapping("/api/cities/{cityId}/schedules/{scheduleId}/advance")
    public Map<String, Object> advanceSchedule(@PathVariable long cityId, @PathVariable long scheduleId, HttpServletRequest request) {
        assertCityAccess(currentUser(request), cityId);
        schedulerService.advanceSchedule(cityId);
        return ok(Collections.<String, Object>singletonMap("advanced", true));
    }

    @DeleteMapping("/api/cities/{cityId}/schedules/{scheduleId}")
    public Map<String, Object> deleteSchedule(@PathVariable long cityId, @PathVariable long scheduleId, HttpServletRequest request) {
        assertCityAccess(currentUser(request), cityId);
        schedulerService.stopSchedule(cityId, scheduleId);
        jdbcTemplate.update("DELETE FROM schedules WHERE id=? AND city_id=?", scheduleId, cityId);
        return ok(Collections.<String, Object>singletonMap("deleted", true));
    }

    @GetMapping("/api/cities/{cityId}/alerts")
    public Map<String, Object> listAlerts(@PathVariable long cityId, HttpServletRequest request) {
        assertCityAccess(currentUser(request), cityId);
        List<Map<String, Object>> alerts = jdbcTemplate.query(
            "SELECT id, city_id, level, message, sms_sent, strftime('%Y-%m-%d %H:%M:%S', created_at) created_at " +
                "FROM alert_logs WHERE city_id=? ORDER BY created_at DESC LIMIT 50",
            (rs, rowNum) -> mapOf(
                "id", rs.getLong("id"),
                "cityId", rs.getLong("city_id"),
                "level", rs.getString("level"),
                "message", rs.getString("message"),
                "smsSent", rs.getInt("sms_sent") == 1,
                "createdAt", rs.getString("created_at")
            ),
            cityId
        );
        return ok(alerts);
    }

    @PostMapping("/api/cities/{cityId}/alerts/clear")
    public Map<String, Object> clearAlerts(@PathVariable long cityId, HttpServletRequest request) {
        assertCityAccess(currentUser(request), cityId);
        ffmpegService.stopCity(cityId);
        jdbcTemplate.update(
            "UPDATE ffmpeg_processes SET status='idle', retry_count=0, current_item_id=NULL, push_pid=NULL, inject_pid=NULL, " +
                "last_started_at=NULL, direct_source_name=NULL WHERE city_id=?",
            cityId
        );
        jdbcTemplate.update("DELETE FROM alert_logs WHERE city_id=?", cityId);
        return ok(Collections.<String, Object>singletonMap("cleared", true));
    }

    @PostMapping("/api/cities/{cityId}/ffmpeg/reset")
    public Map<String, Object> resetFfmpeg(@PathVariable long cityId, HttpServletRequest request) {
        assertCityAccess(currentUser(request), cityId);
        Long runningScheduleId = jdbcTemplate.query(
            "SELECT id FROM schedules WHERE city_id=? AND status='running' ORDER BY created_at DESC LIMIT 1",
            rs -> rs.next() ? rs.getLong(1) : null,
            cityId
        );
        if (runningScheduleId != null) {
            schedulerService.stopSchedule(cityId, runningScheduleId);
        }
        ffmpegService.stopCity(cityId);
        jdbcTemplate.update(
            "UPDATE ffmpeg_processes SET status='idle', retry_count=0, current_item_id=NULL, push_pid=NULL, inject_pid=NULL, direct_source_name=NULL WHERE city_id=?",
            cityId
        );
        return ok(Collections.<String, Object>singletonMap("reset", true));
    }

    @PostMapping("/api/cities/{cityId}/ffmpeg/direct-push")
    public Map<String, Object> directPush(@PathVariable long cityId, @Valid @RequestBody DirectPushRequest body,
                                          HttpServletRequest request) {
        AuthUser user = currentUser(request);
        assertCityAccess(user, cityId);
        Map<String, Object> source = jdbcTemplate.query(
            "SELECT url, name FROM stream_sources WHERE id=? AND is_active=1",
            rs -> rs.next() ? mapOf("url", rs.getString("url"), "name", rs.getString("name")) : null,
            body.streamSourceId
        );
        if (source == null) {
            throw new ApiException(HttpStatus.NOT_FOUND, "stream source not found or inactive");
        }
        Integer locked = jdbcTemplate.query(
            "SELECT config_locked FROM stream_configs WHERE city_id=?",
            rs -> rs.next() ? rs.getInt(1) : 0,
            cityId
        );
        if (locked == null || locked == 0) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "推流配置未锁定，请先保存推流密钥");
        }
        ffmpegService.stopCity(cityId);
        PlaybackItem item = new PlaybackItem();
        item.setId(0L);
        item.setItemType("live_stream");
        item.setStreamUrl(String.valueOf(source.get("url")));
        ffmpegService.startCity(cityId, 0L, item);
        jdbcTemplate.update("UPDATE ffmpeg_processes SET direct_source_name=? WHERE city_id=?", source.get("name"), cityId);
        writeAuditLog(user.getUserId(), user.getUsername(), user.getRole(),
            "START_STREAM", "直推: " + source.get("name"), clientIp(request));
        return ok(mapOf("started", true, "sourceName", source.get("name")));
    }

    @PostMapping("/api/cities/{cityId}/ffmpeg/mute")
    public Map<String, Object> setMute(@PathVariable long cityId, @RequestBody(required = false) MuteRequest body,
                                       HttpServletRequest request) {
        assertCityAccess(currentUser(request), cityId);
        ffmpegService.setMute(cityId, body != null && body.muted);
        return ok(Collections.<String, Object>singletonMap("muted", body != null && body.muted));
    }

    @PostMapping("/api/cities/{cityId}/ffmpeg/insert-promo")
    public Map<String, Object> insertPromo(@PathVariable long cityId, @Valid @RequestBody InsertPromoRequest body,
                                           HttpServletRequest request) {
        assertCityAccess(currentUser(request), cityId);
        ffmpegService.startPromoInsert(cityId, body.promoVideoId, body.loop);
        return ok(mapOf("inserting", true, "loop", body.loop));
    }

    @PostMapping("/api/cities/{cityId}/ffmpeg/stop-promo")
    public Map<String, Object> stopPromo(@PathVariable long cityId, HttpServletRequest request) {
        assertCityAccess(currentUser(request), cityId);
        ffmpegService.stopPromoInsert(cityId);
        return ok(Collections.<String, Object>singletonMap("stopped", true));
    }

    @GetMapping("/api/audit-logs")
    public Map<String, Object> listAuditLogs(
        @RequestParam(value = "page", defaultValue = "1") int page,
        @RequestParam(value = "page_size", defaultValue = "50") int pageSize,
        @RequestParam(value = "action", required = false) String action,
        @RequestParam(value = "username", required = false) String username,
        HttpServletRequest request
    ) {
        requireSuperAdmin(currentUser(request));
        page = Math.max(1, page);
        pageSize = Math.min(200, Math.max(1, pageSize));
        int offset = (page - 1) * pageSize;

        StringBuilder where = new StringBuilder(" WHERE 1=1");
        List<Object> args = new ArrayList<Object>();
        if (action != null && !action.isBlank()) {
            where.append(" AND action=?");
            args.add(action);
        }
        if (username != null && !username.isBlank()) {
            where.append(" AND username LIKE ?");
            args.add("%" + username + "%");
        }

        Integer total = jdbcTemplate.query("SELECT COUNT(*) FROM audit_logs" + where, rs -> rs.next() ? rs.getInt(1) : 0, args.toArray());
        List<Object> rowArgs = new ArrayList<Object>(args);
        rowArgs.add(pageSize);
        rowArgs.add(offset);
        List<Map<String, Object>> logs = jdbcTemplate.query(
            "SELECT id, user_id, username, role, action, detail, ip, strftime('%Y-%m-%d %H:%M:%S', created_at) created_at " +
                "FROM audit_logs" + where + " ORDER BY created_at DESC LIMIT ? OFFSET ?",
            (rs, rowNum) -> mapOf(
                "id", rs.getLong("id"),
                "userId", nullableLong(rs, "user_id"),
                "username", rs.getString("username"),
                "role", rs.getString("role"),
                "action", rs.getString("action"),
                "detail", rs.getString("detail"),
                "ip", rs.getString("ip"),
                "createdAt", rs.getString("created_at")
            ),
            rowArgs.toArray()
        );
        return ok(mapOf("total", total, "logs", logs));
    }

    private AuthUser currentUser(HttpServletRequest request) {
        Object user = request.getAttribute(AuthUser.REQUEST_ATTR);
        if (!(user instanceof AuthUser)) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "missing token");
        }
        return (AuthUser) user;
    }

    private void requireSuperAdmin(AuthUser user) {
        if (!user.isSuperAdmin()) {
            throw new ApiException(HttpStatus.FORBIDDEN, "super admin only");
        }
    }

    private void assertCityAccess(AuthUser user, long cityId) {
        if (user.isSuperAdmin()) {
            return;
        }
        if ("observer".equals(user.getRole())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "observers have read-only dashboard access");
        }
        if (user.getCityId() == null || user.getCityId() != cityId) {
            throw new ApiException(HttpStatus.FORBIDDEN, "access denied for this city");
        }
    }

    private Map<String, Object> ok(Object data) {
        return Collections.<String, Object>singletonMap("data", data);
    }

    private Map<String, Object> mapOf(Object... pairs) {
        Map<String, Object> map = new LinkedHashMap<String, Object>();
        for (int i = 0; i < pairs.length; i += 2) {
            map.put(String.valueOf(pairs[i]), pairs[i + 1]);
        }
        return map;
    }

    private void writeAuditLog(Long userId, String username, String role, String action, String detail, String ip) {
        jdbcTemplate.update(
            "INSERT INTO audit_logs (user_id, username, role, action, detail, ip) VALUES (?,?,?,?,?,?)",
            userId, username, role, action, detail, ip
        );
    }

    private String clientIp(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return forwarded.split(",")[0].trim();
        }
        return request.getRemoteAddr();
    }

    private Long nullableLong(java.sql.ResultSet rs, String column) throws java.sql.SQLException {
        long value = rs.getLong(column);
        return rs.wasNull() ? null : value;
    }

    private Integer nullableInteger(java.sql.ResultSet rs, String column) throws java.sql.SQLException {
        int value = rs.getInt(column);
        return rs.wasNull() ? null : value;
    }

    private Long asLong(Object value) {
        return value == null ? null : ((Number) value).longValue();
    }

    private String resolveItemName(Map<String, Object> item) {
        String itemType = String.valueOf(item.get("itemType"));
        if ("live_stream".equals(itemType) && item.get("streamSourceId") != null) {
            return jdbcTemplate.query(
                "SELECT name FROM stream_sources WHERE id=?",
                rs -> rs.next() ? rs.getString(1) : null,
                item.get("streamSourceId")
            );
        }
        if ("promo_video".equals(itemType) && item.get("promoVideoId") != null) {
            return jdbcTemplate.query(
                "SELECT COALESCE(display_name, original_filename) FROM promotional_videos WHERE id=?",
                rs -> rs.next() ? rs.getString(1) : null,
                item.get("promoVideoId")
            );
        }
        return null;
    }

    private void checkTimeOverlap(List<ScheduleItemRequest> items) {
        Map<String, Boolean> seen = new HashMap<String, Boolean>();
        for (ScheduleItemRequest item : items) {
            if (seen.containsKey(item.startTime)) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "duplicate start_time " + item.startTime + " detected");
            }
            seen.put(item.startTime, true);
        }
    }

    private Path copyMultipartToTemp(MultipartFile file) throws IOException {
        Path temp = Files.createTempFile("stream-sources-", ".csv");
        file.transferTo(temp);
        return temp;
    }

    private String normalizeMatchDatetime(String value) {
        if (value == null || value.isBlank()) {
            return "";
        }
        List<DateTimeFormatter> formatters = List.of(
            DateTimeFormatter.ofPattern("yyyy/M/d HH:mm"),
            DateTimeFormatter.ofPattern("yyyy/MM/dd HH:mm"),
            DateTimeFormatter.ofPattern("yyyy-M-d HH:mm"),
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"),
            DateTimeFormatter.ofPattern("yyyy/M/d"),
            DateTimeFormatter.ofPattern("yyyy/MM/dd"),
            DateTimeFormatter.ofPattern("yyyy-M-d"),
            DateTimeFormatter.ofPattern("yyyy-MM-dd")
        );
        for (DateTimeFormatter formatter : formatters) {
            try {
                if (formatter.toString().contains("H")) {
                    return LocalDateTime.parse(value, formatter).format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"));
                }
                return LocalDate.parse(value, formatter).toString();
            } catch (Exception ignored) {
            }
        }
        return value;
    }

    private long dirSize(Path path) throws IOException {
        if (!Files.exists(path)) {
            return 0L;
        }
        final long[] size = new long[]{0L};
        Files.walk(path).filter(Files::isRegularFile).forEach(file -> {
            try {
                size[0] += Files.size(file);
            } catch (IOException ignored) {
            }
        });
        return size[0];
    }

    private String nullableBlank(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    private void deleteQuietly(String path) {
        if (path == null || path.isBlank()) {
            return;
        }
        try {
            Files.deleteIfExists(Paths.get(path));
        } catch (Exception ignored) {
        }
    }

    private String stringVal(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    public static class LoginRequest {
        @NotBlank
        public String username;
        @NotBlank
        public String password;
    }

    public static class CreateCityRequest {
        @NotBlank
        public String name;
        @NotBlank
        public String code;
    }

    public static class CreateUserRequest {
        @NotBlank
        public String username;
        @NotBlank
        @Size(min = 8)
        public String password;
        @NotBlank
        public String role;
        public Long cityId;
        public String phone;
    }

    public static class ChangePasswordRequest {
        @NotBlank
        @Size(min = 8)
        public String password;
    }

    public static class StreamSourceRequest {
        @NotBlank
        public String name;
        @NotBlank
        public String url;
        public Boolean isActive;
        public String matchDatetime;
        public String round;
        public String channel;
        public String remark;
    }

    public static class RenameVideoRequest {
        @NotBlank
        public String displayName;
    }

    public static class UpdateStreamConfigRequest {
        public String pushUrl;
        public String pushKey;
        public Double volumeGain;
    }

    public static class CreateScheduleRequest {
        @NotBlank
        public String date;
    }

    public static class ScheduleItemRequest {
        public int orderIndex;
        @NotBlank
        public String itemType;
        public Long promoVideoId;
        public int loopCount;
        public Long streamSourceId;
        @NotBlank
        public String startTime;
    }

    public static class StartScheduleRequest {
        public boolean manual;
        public boolean forceNow;
    }

    public static class DirectPushRequest {
        @NotNull
        public Long streamSourceId;
    }

    public static class MuteRequest {
        public boolean muted;
    }

    public static class InsertPromoRequest {
        @NotNull
        public Long promoVideoId;
        public boolean loop;
    }
}

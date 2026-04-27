package com.susuper.javahub.service;

import com.susuper.javahub.config.AppProperties;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.sql.Connection;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import javax.annotation.PostConstruct;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;

@Service
public class BootstrapService {

    private static final Logger log = LoggerFactory.getLogger(BootstrapService.class);

    private final DataSource dataSource;
    private final JdbcTemplate jdbcTemplate;
    private final AppProperties properties;
    private final TranscodeService transcodeService;
    private final BCryptPasswordEncoder passwordEncoder = new BCryptPasswordEncoder();

    public BootstrapService(
        DataSource dataSource,
        JdbcTemplate jdbcTemplate,
        AppProperties properties,
        TranscodeService transcodeService
    ) {
        this.dataSource = dataSource;
        this.jdbcTemplate = jdbcTemplate;
        this.properties = properties;
        this.transcodeService = transcodeService;
    }

    @PostConstruct
    public void initialize() throws Exception {
        Files.createDirectories(Paths.get(properties.getUploadDir()).toAbsolutePath());
        Files.createDirectories(Paths.get(properties.getTranscodeDir()).toAbsolutePath());

        try (Connection connection = dataSource.getConnection()) {
            executeStatement(connection, "PRAGMA journal_mode=WAL");
            executeStatement(connection, "PRAGMA foreign_keys=OFF");
            executeSchemaDefinitions(connection);
            executeStatement(connection, "PRAGMA foreign_keys=ON");
        }

        ignoreAlter("ALTER TABLE stream_sources ADD COLUMN match_datetime TEXT");
        ignoreAlter("ALTER TABLE stream_sources ADD COLUMN round TEXT");
        ignoreAlter("ALTER TABLE stream_sources ADD COLUMN channel TEXT");
        ignoreAlter("ALTER TABLE stream_sources ADD COLUMN remark TEXT");
        ignoreAlter("ALTER TABLE promotional_videos ADD COLUMN thumbnail_path TEXT");
        ignoreAlter("ALTER TABLE promotional_videos ADD COLUMN display_name TEXT");
        ignoreAlter("ALTER TABLE promotional_videos ADD COLUMN progress_pct INTEGER NOT NULL DEFAULT 0");
        ignoreAlter("ALTER TABLE stream_configs ADD COLUMN config_locked INTEGER NOT NULL DEFAULT 0");
        ignoreAlter("ALTER TABLE ffmpeg_processes ADD COLUMN direct_source_name TEXT");

        migrateUsersForObserver();
        repairBrokenForeignKeys();
        seedCoreData();
        ensureAdminPassword();
        initFixedChannels();
        cleanupStaleStates();
        transcodeService.requeuePending();
    }

    @Scheduled(cron = "0 0 5 * * *", zone = "Asia/Shanghai")
    public void resetKeysDaily() {
        jdbcTemplate.update("UPDATE stream_configs SET push_key=NULL, config_locked=0");
        log.info("push_key cleared for all cities at {}", LocalDateTime.now());
    }

    private void ignoreAlter(String sql) {
        try {
            jdbcTemplate.execute(sql);
        } catch (Exception ignored) {
        }
    }

    private void executeSchemaDefinitions(Connection connection) throws Exception {
        String schema = new String(
            new ClassPathResource("db/schema.sql").getInputStream().readAllBytes(),
            StandardCharsets.UTF_8
        );
        List<String> statements = splitSqlStatements(schema);
        for (String statement : statements) {
            String normalized = statement
                .replace('\n', ' ')
                .replace('\r', ' ')
                .trim()
                .toUpperCase();
            if (normalized.startsWith("CREATE TABLE") || normalized.startsWith("CREATE INDEX")) {
                ScriptUtils.executeSqlScript(
                    connection,
                    new org.springframework.core.io.ByteArrayResource((statement + ";\n").getBytes(StandardCharsets.UTF_8))
                );
            }
        }
    }

    private void executeStatement(Connection connection, String sql) throws Exception {
        try (Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    private List<String> splitSqlStatements(String sql) {
        StringBuilder cleaned = new StringBuilder();
        for (String line : sql.split("\\R")) {
            String trimmed = line.trim();
            if (trimmed.startsWith("--")) {
                continue;
            }
            cleaned.append(line).append('\n');
        }

        List<String> statements = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        for (char ch : cleaned.toString().toCharArray()) {
            if (ch == ';') {
                String statement = current.toString().trim();
                if (!statement.isEmpty()) {
                    statements.add(statement);
                }
                current.setLength(0);
            } else {
                current.append(ch);
            }
        }

        String tail = current.toString().trim();
        if (!tail.isEmpty()) {
            statements.add(tail);
        }
        return statements;
    }

    private void ensureAdminPassword() {
        String hash = jdbcTemplate.query(
            "SELECT password_hash FROM users WHERE username='admin'",
            rs -> rs.next() ? rs.getString(1) : null
        );
        if ("$2a$12$placeholder".equals(hash)) {
            jdbcTemplate.update(
                "UPDATE users SET password_hash=? WHERE username='admin'",
                passwordEncoder.encode(properties.getAdminInitialPassword())
            );
        }
    }

    private void seedCoreData() {
        jdbcTemplate.update(
            "INSERT OR IGNORE INTO cities (name, code) VALUES " +
                "('南京', 'nj'), ('苏州', 'sz'), ('无锡', 'wx'), ('常州', 'cz'), " +
                "('南通', 'nt'), ('扬州', 'yz'), ('镇江', 'zj'), ('泰州', 'tz'), " +
                "('盐城', 'yc'), ('连云港', 'lyg'), ('淮安', 'ha'), " +
                "('宿迁', 'sq'), ('徐州', 'xz')"
        );
        jdbcTemplate.update(
            "INSERT OR IGNORE INTO users (username, password_hash, role) " +
                "VALUES ('admin', '$2a$12$placeholder', 'super_admin')"
        );
        jdbcTemplate.update("INSERT OR IGNORE INTO stream_configs (city_id, srs_stream) SELECT id, code FROM cities");
        jdbcTemplate.update("INSERT OR IGNORE INTO ffmpeg_processes (city_id, status) SELECT id, 'idle' FROM cities");
    }

    private void migrateUsersForObserver() {
        String sql = jdbcTemplate.query(
            "SELECT sql FROM sqlite_master WHERE type='table' AND name='users'",
            rs -> rs.next() ? rs.getString(1) : ""
        );
        if (sql != null && sql.contains("'observer'")) {
            return;
        }

        jdbcTemplate.execute("PRAGMA legacy_alter_table=ON");
        jdbcTemplate.execute("ALTER TABLE users RENAME TO users_pre_observer");
        jdbcTemplate.execute("CREATE TABLE users (" +
            "id INTEGER PRIMARY KEY AUTOINCREMENT," +
            "username TEXT NOT NULL UNIQUE," +
            "password_hash TEXT NOT NULL," +
            "role TEXT NOT NULL CHECK (role IN ('super_admin','city_admin','observer'))," +
            "city_id INTEGER REFERENCES cities(id) ON DELETE SET NULL," +
            "phone TEXT," +
            "created_at DATETIME DEFAULT CURRENT_TIMESTAMP" +
            ")");
        jdbcTemplate.execute("INSERT INTO users SELECT * FROM users_pre_observer");
        jdbcTemplate.execute("DROP TABLE users_pre_observer");
        jdbcTemplate.execute("PRAGMA legacy_alter_table=OFF");
    }

    private void repairBrokenForeignKeys() {
        String promoSql = jdbcTemplate.query(
            "SELECT sql FROM sqlite_master WHERE type='table' AND name='promotional_videos'",
            rs -> rs.next() ? rs.getString(1) : ""
        );
        String scheduleSql = jdbcTemplate.query(
            "SELECT sql FROM sqlite_master WHERE type='table' AND name='schedule_items'",
            rs -> rs.next() ? rs.getString(1) : ""
        );
        String ffmpegSql = jdbcTemplate.query(
            "SELECT sql FROM sqlite_master WHERE type='table' AND name='ffmpeg_processes'",
            rs -> rs.next() ? rs.getString(1) : ""
        );

        boolean promoBroken = promoSql != null && promoSql.contains("users_pre_observer");
        boolean scheduleBroken = scheduleSql != null && scheduleSql.contains("promotional_videos_broken_fk");
        boolean ffmpegBroken = ffmpegSql != null && ffmpegSql.contains("schedule_items_broken_fk");
        if (!promoBroken && !scheduleBroken && !ffmpegBroken) {
            return;
        }

        jdbcTemplate.execute("PRAGMA legacy_alter_table=ON");
        if (promoBroken) {
            jdbcTemplate.execute("ALTER TABLE promotional_videos RENAME TO promotional_videos_broken_fk");
            jdbcTemplate.execute("CREATE TABLE promotional_videos (" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT," +
                "city_id INTEGER NOT NULL REFERENCES cities (id) ON DELETE CASCADE," +
                "original_filename TEXT NOT NULL," +
                "stored_filename TEXT NOT NULL UNIQUE," +
                "upload_path TEXT NOT NULL," +
                "transcoded_path TEXT," +
                "thumbnail_path TEXT," +
                "display_name TEXT," +
                "transcode_status TEXT NOT NULL DEFAULT 'pending' " +
                    "CHECK (transcode_status IN ('pending', 'processing', 'done', 'failed'))," +
                "transcode_error TEXT," +
                "duration_seconds INTEGER," +
                "created_at DATETIME DEFAULT CURRENT_TIMESTAMP," +
                "created_by INTEGER REFERENCES users (id) ON DELETE SET NULL," +
                "progress_pct INTEGER NOT NULL DEFAULT 0" +
                ")");
            jdbcTemplate.execute(
                "INSERT INTO promotional_videos (" +
                    "id, city_id, original_filename, stored_filename, upload_path, transcoded_path, " +
                    "thumbnail_path, display_name, transcode_status, transcode_error, " +
                    "duration_seconds, created_at, created_by, progress_pct" +
                    ") " +
                    "SELECT id, city_id, original_filename, stored_filename, upload_path, transcoded_path, " +
                    "thumbnail_path, display_name, transcode_status, transcode_error, " +
                    "duration_seconds, created_at, created_by, progress_pct " +
                    "FROM promotional_videos_broken_fk"
            );
            jdbcTemplate.execute("DROP TABLE promotional_videos_broken_fk");
            jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_promo_city ON promotional_videos (city_id)");
            jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_promo_status ON promotional_videos (transcode_status)");
        }

        if (scheduleBroken) {
            jdbcTemplate.execute("ALTER TABLE schedule_items RENAME TO schedule_items_broken_fk");
            jdbcTemplate.execute("CREATE TABLE schedule_items (" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT," +
                "schedule_id INTEGER NOT NULL REFERENCES schedules (id) ON DELETE CASCADE," +
                "order_index INTEGER NOT NULL," +
                "item_type TEXT NOT NULL CHECK (item_type IN ('promo_video', 'live_stream'))," +
                "promo_video_id INTEGER REFERENCES promotional_videos (id) ON DELETE SET NULL," +
                "loop_count INTEGER NOT NULL DEFAULT -1," +
                "stream_source_id INTEGER REFERENCES stream_sources (id) ON DELETE SET NULL," +
                "start_time TEXT NOT NULL," +
                "UNIQUE (schedule_id, order_index)" +
                ")");
            jdbcTemplate.execute(
                "INSERT INTO schedule_items (" +
                    "id, schedule_id, order_index, item_type, promo_video_id, loop_count, stream_source_id, start_time" +
                    ") " +
                    "SELECT id, schedule_id, order_index, item_type, promo_video_id, loop_count, stream_source_id, start_time " +
                    "FROM schedule_items_broken_fk"
            );
            jdbcTemplate.execute("DROP TABLE schedule_items_broken_fk");
            jdbcTemplate.execute("CREATE INDEX IF NOT EXISTS idx_item_schedule ON schedule_items (schedule_id)");
        }

        if (scheduleBroken || ffmpegBroken) {
            jdbcTemplate.execute("ALTER TABLE ffmpeg_processes RENAME TO ffmpeg_processes_broken_fk");
            jdbcTemplate.execute("CREATE TABLE ffmpeg_processes (" +
                "id INTEGER PRIMARY KEY AUTOINCREMENT," +
                "city_id INTEGER NOT NULL UNIQUE REFERENCES cities (id) ON DELETE CASCADE," +
                "schedule_id INTEGER REFERENCES schedules (id) ON DELETE SET NULL," +
                "push_pid INTEGER," +
                "inject_pid INTEGER," +
                "status TEXT NOT NULL DEFAULT 'idle' " +
                    "CHECK (status IN ('idle', 'warming', 'streaming', 'failed', 'breaker_open'))," +
                "current_item_id INTEGER REFERENCES schedule_items (id) ON DELETE SET NULL," +
                "retry_count INTEGER NOT NULL DEFAULT 0," +
                "last_started_at DATETIME," +
                "last_failed_at DATETIME," +
                "updated_at DATETIME DEFAULT CURRENT_TIMESTAMP," +
                "promo_inserting INTEGER NOT NULL DEFAULT 0," +
                "direct_source_name TEXT" +
                ")");
            jdbcTemplate.execute(
                "INSERT INTO ffmpeg_processes (" +
                    "id, city_id, schedule_id, push_pid, inject_pid, status, current_item_id, retry_count, " +
                    "last_started_at, last_failed_at, updated_at, promo_inserting, direct_source_name" +
                    ") " +
                    "SELECT id, city_id, schedule_id, push_pid, inject_pid, status, current_item_id, retry_count, " +
                    "last_started_at, last_failed_at, updated_at, promo_inserting, direct_source_name " +
                    "FROM ffmpeg_processes_broken_fk"
            );
            jdbcTemplate.execute("DROP TABLE ffmpeg_processes_broken_fk");
        }

        jdbcTemplate.execute("PRAGMA legacy_alter_table=OFF");
        if (promoBroken) {
            log.info("repaired promotional_videos.created_by foreign key to reference users");
        }
        if (scheduleBroken) {
            log.info("repaired schedule_items.promo_video_id foreign key to reference promotional_videos");
        }
        if (scheduleBroken || ffmpegBroken) {
            log.info("repaired ffmpeg_processes.current_item_id foreign key to reference schedule_items");
        }
    }

    private void initFixedChannels() {
        jdbcTemplate.update("INSERT OR IGNORE INTO cities (name, code) VALUES ('江苏移动','jsyd'),('会员任我选','vips')");
        jdbcTemplate.update("INSERT OR IGNORE INTO stream_configs (city_id, srs_stream) SELECT id, code FROM cities WHERE code IN ('jsyd','vips')");
        jdbcTemplate.update("INSERT OR IGNORE INTO ffmpeg_processes (city_id, status) SELECT id, 'idle' FROM cities WHERE code IN ('jsyd','vips')");
        String encoded = passwordEncoder.encode(properties.getAdminInitialPassword());
        jdbcTemplate.update(
            "INSERT OR IGNORE INTO users (username, password_hash, role, city_id) " +
                "SELECT 'admin_jsyd', ?, 'city_admin', id FROM cities WHERE code='jsyd'",
            encoded
        );
        jdbcTemplate.update(
            "INSERT OR IGNORE INTO users (username, password_hash, role, city_id) " +
                "SELECT 'admin_vips', ?, 'city_admin', id FROM cities WHERE code='vips'",
            encoded
        );
    }

    private void cleanupStaleStates() {
        jdbcTemplate.update(
            "UPDATE ffmpeg_processes SET status='idle', retry_count=0, current_item_id=NULL, " +
                "push_pid=NULL, inject_pid=NULL WHERE status IN ('streaming','warming','failed')"
        );
        jdbcTemplate.update("UPDATE schedules SET status='stopped' WHERE status='running'");
    }
}

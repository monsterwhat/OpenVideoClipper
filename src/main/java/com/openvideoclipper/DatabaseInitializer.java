package com.openvideoclipper;

import io.quarkus.runtime.StartupEvent;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import static com.openvideoclipper.utils.LogUtil.info;
import static com.openvideoclipper.utils.LogUtil.error;
import com.openvideoclipper.config.OvcConfig;
import jakarta.inject.Inject;
import javax.sql.DataSource;

@ApplicationScoped
public class DatabaseInitializer {

    @Inject
    OvcConfig config;

    @Inject
    DataSource dataSource;

    void onStart(@Observes StartupEvent ev) {
        try {
            // Ensure the storage directory exists before Hibernate attempts to connect to the DB
            Path storagePath = config.getStoragePath();
            if (storagePath != null) {
                Files.createDirectories(storagePath);
            }
        } catch (IOException e) {
            error("Critical Error: Failed to create storage directory during startup: " + e.getMessage(), e);
        }
        // Run schema migration for existing databases where CHECK constraint
        // was generated before TRANSCRIPTION_REVIEW was added to the JobStatus enum
        migrateVideoJobsCheckConstraint();
        createSceneBoundariesTable();
        ensureAnalysisSchema();
        ensureStudioSchema();
    }

    /** Studio schema: editConfig/aiMeta columns, brand_kits, job_assets, render_records, job media fields. */
    private void ensureStudioSchema() {
        try (Connection conn = dataSource.getConnection();
             Statement stmt = conn.createStatement()) {
            boolean hasEditConfig = false;
            boolean hasAiMeta = false;
            try (ResultSet cols = stmt.executeQuery("PRAGMA table_info(clip_suggestions)")) {
                while (cols.next()) {
                    String name = cols.getString("name");
                    if ("editConfig".equalsIgnoreCase(name)) hasEditConfig = true;
                    if ("aiMeta".equalsIgnoreCase(name)) hasAiMeta = true;
                }
            }
            if (!hasEditConfig) {
                stmt.execute("ALTER TABLE clip_suggestions ADD COLUMN editConfig TEXT");
                info("[DB Migration] Added editConfig column to clip_suggestions");
            }
            if (!hasAiMeta) {
                stmt.execute("ALTER TABLE clip_suggestions ADD COLUMN aiMeta TEXT");
                info("[DB Migration] Added aiMeta column to clip_suggestions");
            }

            boolean hasOptions = false;
            boolean hasMediaInfo = false;
            try (ResultSet cols = stmt.executeQuery("PRAGMA table_info(video_jobs)")) {
                while (cols.next()) {
                    String name = cols.getString("name");
                    if ("analysisOptionsJson".equalsIgnoreCase(name)) hasOptions = true;
                    if ("mediaInfoJson".equalsIgnoreCase(name)) hasMediaInfo = true;
                }
            }
            if (!hasOptions) {
                stmt.execute("ALTER TABLE video_jobs ADD COLUMN analysisOptionsJson TEXT");
                info("[DB Migration] Added analysisOptionsJson column to video_jobs");
            }
            if (!hasMediaInfo) {
                stmt.execute("ALTER TABLE video_jobs ADD COLUMN mediaInfoJson TEXT");
                info("[DB Migration] Added mediaInfoJson column to video_jobs");
            }

            stmt.execute("CREATE TABLE IF NOT EXISTS brand_kits (" +
                "id blob NOT NULL, " +
                "name varchar(120) NOT NULL, " +
                "logoAssetId varchar(64), " +
                "configJson TEXT, " +
                "createdAt timestamp NOT NULL, " +
                "updatedAt timestamp, " +
                "PRIMARY KEY (id))");

            stmt.execute("CREATE TABLE IF NOT EXISTS job_assets (" +
                "id blob NOT NULL, " +
                "job_id blob NOT NULL, " +
                "kind varchar(24) NOT NULL, " +
                "filename varchar(255) NOT NULL, " +
                "storedPath varchar(1000) NOT NULL, " +
                "mime varchar(128), " +
                "size bigint, " +
                "durationSeconds float, " +
                "createdAt timestamp NOT NULL, " +
                "PRIMARY KEY (id))");
            stmt.execute("CREATE INDEX IF NOT EXISTS idx_ja_job ON job_assets (job_id)");

            stmt.execute("CREATE TABLE IF NOT EXISTS render_records (" +
                "id blob NOT NULL, " +
                "job_id blob NOT NULL, " +
                "suggestionId blob, " +
                "status varchar(16) NOT NULL, " +
                "format varchar(16), " +
                "resolution varchar(32), " +
                "outputPath varchar(1000), " +
                "srtPath varchar(1000), " +
                "coverPath varchar(1000), " +
                "errorMessage varchar(2000), " +
                "progress integer, " +
                "fileSize bigint, " +
                "createdAt timestamp NOT NULL, " +
                "startedAt timestamp, " +
                "completedAt timestamp, " +
                "PRIMARY KEY (id))");
            stmt.execute("CREATE INDEX IF NOT EXISTS idx_rr_job ON render_records (job_id)");
            info("[DB Migration] studio tables ensured");
        } catch (Exception e) {
            error("[DB Migration] Failed to ensure studio schema: " + e.getMessage(), e);
        }
    }

    /**
     * Ensures the analysis_events table and the scoring columns on
     * clip_suggestions exist for databases created before those features.
     */
    private void ensureAnalysisSchema() {
        try (Connection conn = dataSource.getConnection();
             Statement stmt = conn.createStatement()) {
            stmt.execute("CREATE TABLE IF NOT EXISTS analysis_events (" +
                "id blob NOT NULL, " +
                "job_id blob NOT NULL, " +
                "type varchar(64) NOT NULL, " +
                "startTimeSeconds float NOT NULL, " +
                "endTimeSeconds float NOT NULL, " +
                "label varchar(255) NOT NULL, " +
                "confidence float, " +
                "metadataJson TEXT, " +
                "createdAt timestamp NOT NULL, " +
                "PRIMARY KEY (id))");
            stmt.execute("CREATE INDEX IF NOT EXISTS idx_ae_job_id ON analysis_events (job_id)");
            stmt.execute("CREATE INDEX IF NOT EXISTS idx_ae_job_type ON analysis_events (job_id, type)");
            info("[DB Migration] analysis_events table ensured");

            boolean hasMomentScore = false;
            boolean hasScoreBreakdown = false;
            try (ResultSet cols = stmt.executeQuery("PRAGMA table_info(clip_suggestions)")) {
                while (cols.next()) {
                    String name = cols.getString("name");
                    if ("momentScore".equalsIgnoreCase(name)) hasMomentScore = true;
                    if ("scoreBreakdown".equalsIgnoreCase(name)) hasScoreBreakdown = true;
                }
            }
            if (!hasMomentScore) {
                stmt.execute("ALTER TABLE clip_suggestions ADD COLUMN momentScore float");
                info("[DB Migration] Added momentScore column to clip_suggestions");
            }
            if (!hasScoreBreakdown) {
                stmt.execute("ALTER TABLE clip_suggestions ADD COLUMN scoreBreakdown TEXT");
                info("[DB Migration] Added scoreBreakdown column to clip_suggestions");
            }
        } catch (Exception e) {
            error("[DB Migration] Failed to ensure analysis schema: " + e.getMessage(), e);
        }
    }

    /**
     * Ensures the scene_boundaries table exists for databases created before the
     * SceneBoundary entity was introduced. Hibernate's database.generation=update
     * creates it for new databases; this only adds the table and never alters
     * existing tables or columns.
     */
    private void createSceneBoundariesTable() {
        try (Connection conn = dataSource.getConnection();
             Statement stmt = conn.createStatement()) {
            stmt.execute("CREATE TABLE IF NOT EXISTS scene_boundaries (" +
                "id uuid NOT NULL, " +
                "job_id uuid NOT NULL, " +
                "start_time_seconds double precision, " +
                "end_time_seconds double precision, " +
                "scene_index integer, " +
                "PRIMARY KEY (id))");
            info("[DB Migration] scene_boundaries table ensured");
        } catch (Exception e) {
            error("[DB Migration] Failed to ensure scene_boundaries table: " + e.getMessage(), e);
        }
    }

    /**
     * Ensures the video_jobs.status CHECK constraint includes TRANSCRIPTION_REVIEW.
     * Hibernate's database.generation=update does NOT modify existing CHECK constraints,
     * so we need a manual migration for databases created before TRANSCRIPTION_REVIEW existed.
     */
    private void migrateVideoJobsCheckConstraint() {
        try (Connection conn = dataSource.getConnection();
             Statement stmt = conn.createStatement()) {
            ResultSet rs = stmt.executeQuery(
                "SELECT sql FROM sqlite_master WHERE type='table' AND name='video_jobs'"
            );
            if (rs.next()) {
                String createSql = rs.getString("sql");
                if (createSql != null && !createSql.contains("TRANSCRIPTION_REVIEW")) {
                    info("[DB Migration] Adding TRANSCRIPTION_REVIEW to video_jobs CHECK constraint...");
                    int parenStart = createSql.indexOf('(');
                    int parenEnd = createSql.lastIndexOf(')');
                    if (parenStart < 0 || parenEnd < 0 || parenEnd <= parenStart) {
                        error("[DB Migration] Could not parse video_jobs schema, skipping");
                        rs.close();
                        return;
                    }
                    String columns = createSql.substring(parenStart, parenEnd + 1);
                    String updatedColumns = columns.replace(
                        "'UPLOADED','TRANSCRIBING','ANALYZING'",
                        "'UPLOADED','TRANSCRIBING','TRANSCRIPTION_REVIEW','ANALYZING'"
                    );
                    String newTableSql = "CREATE TABLE video_jobs_new " + updatedColumns;

                    // Sequential DDL: SQLite may auto-commit each DDL, so run bare without tx wrapping
                    try (Statement migStmt = conn.createStatement()) {
                        migStmt.execute("PRAGMA foreign_keys=OFF");
                        migStmt.execute(newTableSql);
                        migStmt.execute("INSERT INTO video_jobs_new SELECT * FROM video_jobs");
                        migStmt.execute("DROP TABLE video_jobs");
                        migStmt.execute("ALTER TABLE video_jobs_new RENAME TO video_jobs");
                        info("[DB Migration] Successfully added TRANSCRIPTION_REVIEW to CHECK constraint");
                    } catch (Exception e) {
                        error("[DB Migration] Failed to migrate video_jobs table: " + e.getMessage(), e);
                    } finally {
                        try (Statement fkStmt = conn.createStatement()) {
                            fkStmt.execute("PRAGMA foreign_keys=ON");
                        } catch (Exception fkErr) {
                            error("[DB Migration] Failed to re-enable foreign keys: " + fkErr.getMessage(), fkErr);
                        }
                    }
                } else if (createSql != null) {
                    info("[DB Migration] CHECK constraint already has TRANSCRIPTION_REVIEW, skipping");
                }
            }
            rs.close();
        } catch (Exception e) {
            error("[DB Migration] Error checking/migrating video_jobs table: " + e.getMessage(), e);
        }
    }
}

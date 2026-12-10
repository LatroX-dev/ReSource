package dev.latrox.resourceunified.migration;

import com.mojang.logging.LogUtils;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;

/** Server-safe progress listener and periodic logger for transactional world migrations. */
public interface MigrationProgress {
    MigrationProgress NOOP = snapshot -> {};

    enum Stage {
        PREPARING(0.00f, 0.02f),
        BACKING_UP(0.02f, 0.22f),
        VERIFYING_BACKUP(0.22f, 0.30f),
        STAGING(0.30f, 0.42f),
        CONVERTING(0.42f, 0.82f),
        RELIGHTING(0.82f, 0.86f),
        FINALIZING(0.86f, 0.94f),
        INSTALLING(0.94f, 1.00f);

        private final float start;
        private final float end;

        Stage(float start, float end) {
            this.start = start;
            this.end = end;
        }

        public float start() { return start; }
        public float end() { return end; }
    }

    record Snapshot(
        Stage stage,
        long completed,
        long total,
        long bytesDone,
        long bytesTotal,
        long secondaryDone,
        long secondaryTotal
    ) {
        public static Snapshot of(Stage stage) {
            return new Snapshot(stage, 0L, 0L, 0L, 0L, 0L, 0L);
        }

        public float stageFraction() {
            if (bytesTotal > 0L) {
                return clamp01((float) bytesDone / (float) bytesTotal);
            }
            if (total > 0L) {
                return clamp01((float) completed / (float) total);
            }
            return 0.0f;
        }

        public float overallFraction() {
            return clamp01(stage.start() + (stage.end() - stage.start()) * stageFraction());
        }

        public int overallPercent() {
            return Math.max(0, Math.min(100, Math.round(overallFraction() * 100.0f)));
        }

        public String formattedCounters() {
            return switch (stage) {
                case PREPARING -> "";
                case BACKING_UP, VERIFYING_BACKUP, STAGING, FINALIZING -> {
                    if (total <= 0L && bytesTotal <= 0L) yield "";
                    StringBuilder sb = new StringBuilder();
                    if (total > 0L) sb.append(completed).append(" / ").append(total).append(" files");
                    if (bytesTotal > 0L) {
                        if (!sb.isEmpty()) sb.append("  •  ");
                        sb.append(formatMb(bytesDone)).append(" / ").append(formatMb(bytesTotal)).append(" MB");
                    }
                    yield sb.toString();
                }
                case CONVERTING -> {
                    StringBuilder sb = new StringBuilder();
                    if (total > 0L) sb.append(completed).append(" / ").append(total).append(" regions");
                    if (secondaryDone > 0L) {
                        if (!sb.isEmpty()) sb.append("  •  ");
                        sb.append(secondaryDone).append(" chunks inspected");
                        if (secondaryTotal > 0L) sb.append(" (").append(secondaryTotal).append(" updated)");
                    }
                    yield sb.toString();
                }
                case RELIGHTING -> total > 0L ? completed + " / " + total + " regions" : "";
                case INSTALLING -> total > 0L ? completed + " / " + total + " files" : "";
            };
        }

        private static float clamp01(float value) {
            if (Float.isNaN(value) || value < 0.0f) return 0.0f;
            return Math.min(1.0f, value);
        }

        static String formatMb(long bytes) {
            double mb = Math.max(0L, bytes) / (1024.0 * 1024.0);
            return mb >= 100.0
                ? String.format(Locale.ROOT, "%.0f", mb)
                : String.format(Locale.ROOT, "%.1f", mb);
        }
    }

    void update(Snapshot snapshot);

    static MigrationProgress safe(@Nullable MigrationProgress progress) {
        return progress == null ? NOOP : progress;
    }

    /** Wraps an optional UI listener and emits periodic INFO log lines on stage changes and every ~3 seconds. */
    static MigrationProgress logging(String worldName, @Nullable MigrationProgress delegate) {
        return new LoggingProgress(worldName == null || worldName.isBlank() ? "world" : worldName, safe(delegate), 3_000_000_000L);
    }

    static MigrationProgress logging(String worldName, @Nullable MigrationProgress delegate, long intervalNanos) {
        return new LoggingProgress(worldName == null || worldName.isBlank() ? "world" : worldName, safe(delegate), intervalNanos);
    }

    final class LoggingProgress implements MigrationProgress {
        private static final Logger LOG = LogUtils.getLogger();
        private final String worldName;
        private final MigrationProgress delegate;
        private final long intervalNanos;
        private final AtomicReference<Stage> lastStage = new AtomicReference<>();
        private final AtomicLong lastLogNanos = new AtomicLong(0L);

        LoggingProgress(String worldName, MigrationProgress delegate, long intervalNanos) {
            this.worldName = worldName;
            this.delegate = delegate;
            this.intervalNanos = Math.max(1L, intervalNanos);
        }

        @Override
        public void update(Snapshot snapshot) {
            if (snapshot == null) return;
            delegate.update(snapshot);
            long now = System.nanoTime();
            Stage prev = lastStage.get();
            boolean stageChanged = prev != snapshot.stage();
            if (stageChanged) {
                lastStage.set(snapshot.stage());
                lastLogNanos.set(now);
                logSnapshot(snapshot);
                return;
            }
            long prevTime = lastLogNanos.get();
            if (now - prevTime >= intervalNanos && lastLogNanos.compareAndSet(prevTime, now)) {
                logSnapshot(snapshot);
            }
        }

        private void logSnapshot(Snapshot snapshot) {
            String counters = snapshot.formattedCounters();
            String label = switch (snapshot.stage()) {
                case PREPARING -> "preparing";
                case BACKING_UP -> "creating backup";
                case VERIFYING_BACKUP -> "verifying backup";
                case STAGING -> "preparing working copy";
                case CONVERTING -> "updating regions and saved data";
                case RELIGHTING -> "updating neighbor lighting";
                case FINALIZING -> "verifying updated world";
                case INSTALLING -> "applying changes";
            };
            if (counters.isEmpty()) {
                LOG.info("Updating world {}: {} ({}%)", worldName, label, snapshot.overallPercent());
            } else {
                LOG.info("Updating world {}: {} ({}, {}%)", worldName, label, counters, snapshot.overallPercent());
            }
        }
    }
}

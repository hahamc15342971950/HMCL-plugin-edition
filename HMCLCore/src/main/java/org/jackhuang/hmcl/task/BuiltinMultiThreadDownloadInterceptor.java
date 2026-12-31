// SPDX-FileCopyrightText: Copyright (C) 2026 The HMCL Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.jackhuang.hmcl.task;

import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.io.Writer;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;

/// The launcher's built-in multi-threaded downloader.
///
/// It is installed as the default [DownloadInterceptor] by the launcher, so every file download
/// started by the launcher (mods, game files, libraries, assets, Java runtimes, modpacks, ...)
/// is transferred with parallel HTTP range requests without requiring any plugin.
///
/// The download is performed into a private temporary directory, then copied sequentially into
/// the launcher-provided [DownloadInterceptContext]; the launcher keeps its own checksum
/// verification, caching and final file placement, and falls back to its single-connection
/// downloader on any failure.
@NotNullByDefault
public final class BuiltinMultiThreadDownloadInterceptor implements DownloadInterceptor {

    /// The default number of parallel connections per file.
    public static final int DEFAULT_THREADS = 8;

    /// The default maximum number of files transferred concurrently.
    public static final int DEFAULT_MAX_CONCURRENT = 8;

    /// The default minimum file size in kilobytes (`0` takes over every file).
    public static final int DEFAULT_MIN_SIZE_KB = 1;

    /// The buffer size used when copying the temporary file into the launcher sink.
    private static final int COPY_BUFFER_SIZE = 64 * 1024;

    /// Generates unique temporary directory names.
    private static final AtomicLong SEQUENCE = new AtomicLong();

    /// The immutable settings snapshot used for one interception decision.
    ///
    /// @param enabled      whether the built-in multi-threaded downloader is enabled
    /// @param threads      the number of parallel connections per file (1-32)
    /// @param maxConcurrent the maximum number of files transferred in parallel (1-32)
    /// @param minSizeKB    the smallest file size to take over, in kilobytes (`0` takes over everything)
    public record Settings(boolean enabled, int threads, int maxConcurrent, int minSizeKB) {
        /// Creates a validated settings snapshot.
        public Settings {
            threads = Math.max(1, Math.min(threads, 32));
            maxConcurrent = Math.max(1, Math.min(maxConcurrent, 32));
            minSizeKB = Math.max(0, Math.min(minSizeKB, 1048576));
        }

        /// Returns the minimum size in bytes.
        ///
        /// @return the minimum size in bytes
        public long minSizeBytes() {
            return minSizeKB * 1024L;
        }
    }

    /// The configuration file storing the settings, or `null` to keep them in memory.
    private final @Nullable Path configFile;

    /// The directory where temporary download directories are created.
    private final Path tempRoot;

    /// The current settings snapshot.
    private volatile Settings settings = new Settings(true, DEFAULT_THREADS, DEFAULT_MAX_CONCURRENT, DEFAULT_MIN_SIZE_KB);

    /// The semaphore limiting concurrent file transfers; replaced when `maxConcurrent` changes.
    private volatile Semaphore slots = new Semaphore(DEFAULT_MAX_CONCURRENT);

    /// The permit count of [#slots], used to detect concurrency changes.
    private volatile int slotPermits = DEFAULT_MAX_CONCURRENT;

    /// The downloaders currently transferring a file, so they can be cancelled on shutdown.
    private final List<MultiThreadDownloader> activeDownloaders = new CopyOnWriteArrayList<>();

    /// The number of launcher downloads offered to this interceptor.
    private final AtomicLong offeredCount = new AtomicLong();

    /// The number of downloads taken over and completed.
    private final AtomicLong takenOverCount = new AtomicLong();

    /// The total number of bytes transferred by taken-over downloads.
    private final AtomicLong takenOverBytes = new AtomicLong();

    /// The number of downloads skipped because the built-in downloader is disabled.
    private final AtomicLong declinedDisabledCount = new AtomicLong();

    /// The number of downloads skipped because the file is smaller than the configured minimum.
    private final AtomicLong declinedSmallCount = new AtomicLong();

    /// The number of downloads skipped because they were cancelled or unusable.
    private final AtomicLong declinedOtherCount = new AtomicLong();

    /// The number of downloads that failed after being taken over.
    private final AtomicLong failedCount = new AtomicLong();

    /// A description of the most recent interception decision.
    private volatile String lastDecision = "";

    /// Creates an interceptor, loading persisted settings when `configFile` exists.
    ///
    /// @param configFile the properties file storing the settings, or `null` for in-memory settings
    /// @param tempRoot   the directory where temporary download directories are created
    public BuiltinMultiThreadDownloadInterceptor(@Nullable Path configFile, Path tempRoot) {
        this.configFile = configFile == null ? null : configFile.toAbsolutePath().normalize();
        this.tempRoot = tempRoot.toAbsolutePath().normalize();
        loadConfig();
        applySettings(this.settings);
    }

    /// Returns the current settings snapshot.
    ///
    /// @return the settings
    public Settings getSettings() {
        return settings;
    }

    /// Applies and persists new settings; running transfers keep their current thread count.
    ///
    /// @param newSettings the new settings snapshot
    public synchronized void configure(Settings newSettings) {
        Settings validated = new Settings(newSettings.enabled(), newSettings.threads(),
                newSettings.maxConcurrent(), newSettings.minSizeKB());
        applySettings(validated);
        saveConfig();
    }

    /// Applies settings in memory without persisting them.
    ///
    /// @param newSettings the validated settings
    private void applySettings(Settings newSettings) {
        this.settings = newSettings;
        if (slotPermits != newSettings.maxConcurrent()) {
            slots = new Semaphore(newSettings.maxConcurrent());
            slotPermits = newSettings.maxConcurrent();
        }
    }

    /// Cancels every transfer currently taken over by this interceptor.
    public void cancelActive() {
        for (MultiThreadDownloader downloader : activeDownloaders) {
            downloader.cancel();
        }
    }

    /// Returns how many launcher downloads were offered to this interceptor.
    ///
    /// @return the offered download count
    public long getOfferedCount() {
        return offeredCount.get();
    }

    /// Returns how many launcher downloads were taken over and completed.
    ///
    /// @return the taken-over count
    public long getTakenOverCount() {
        return takenOverCount.get();
    }

    /// Returns the total number of bytes transferred by taken-over downloads.
    ///
    /// @return the transferred byte count
    public long getTakenOverBytes() {
        return takenOverBytes.get();
    }

    /// Returns how many downloads were skipped because the built-in downloader is disabled.
    ///
    /// @return the declined count
    public long getDeclinedDisabledCount() {
        return declinedDisabledCount.get();
    }

    /// Returns how many downloads were skipped because they are smaller than the minimum size.
    ///
    /// @return the declined count
    public long getDeclinedSmallCount() {
        return declinedSmallCount.get();
    }

    /// Returns how many downloads were skipped because they were cancelled or unusable.
    ///
    /// @return the declined count
    public long getDeclinedOtherCount() {
        return declinedOtherCount.get();
    }

    /// Returns how many taken-over downloads failed and fell back to the built-in downloader.
    ///
    /// @return the failed count
    public long getFailedCount() {
        return failedCount.get();
    }

    /// Returns a short description of the most recent interception decision.
    ///
    /// @return the description, possibly empty
    public String getLastDecision() {
        return lastDecision;
    }

    /// {@inheritDoc}
    @Override
    public boolean intercept(DownloadInterceptContext context) throws Exception {
        offeredCount.incrementAndGet();
        Settings current = settings;
        if (!current.enabled()) {
            return decline(context, declinedDisabledCount, "built-in multi-threaded download is disabled");
        }
        long declaredLength = context.getContentLength();
        if (declaredLength == 0) {
            return decline(context, declinedOtherCount, "the server did not announce a file size");
        }
        if (declaredLength > 0 && declaredLength < current.minSizeBytes()) {
            return decline(context, declinedSmallCount, "smaller than the minimum size ("
                    + formatSize(declaredLength) + " < " + formatSize(current.minSizeBytes()) + ")");
        }

        URI uri;
        try {
            uri = URI.create(context.getUrl());
        } catch (IllegalArgumentException e) {
            return decline(context, declinedOtherCount, "invalid URL");
        }
        String scheme = uri.getScheme();
        if (scheme == null || !(scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https"))) {
            return decline(context, declinedOtherCount, "not an http/https URL");
        }

        Semaphore acquired = acquireSlot(context);
        if (acquired == null) {
            return decline(context, declinedOtherCount, "download cancelled");
        }

        long startNanos = System.nanoTime();
        Path workDir = tempRoot.resolve("mt-" + SEQUENCE.incrementAndGet() + "-" + Long.toHexString(System.nanoTime()));
        try {
            Files.createDirectories(workDir);
            MultiThreadDownloader downloader = new MultiThreadDownloader();
            activeDownloaders.add(downloader);
            try {
                MultiThreadDownloader.Result result = downloader.download(uri, workDir, context.getFileName(),
                        current.threads(), new MultiThreadDownloader.Listener() {
                            @Override
                            public void onProgress(long downloadedBytes, long totalBytes) {
                                long total = totalBytes > 0 ? totalBytes : (declaredLength > 0 ? declaredLength : -1);
                                if (!context.isCancelled()) {
                                    try {
                                        context.reportProgress(downloadedBytes, total);
                                    } catch (RuntimeException ignored) {
                                        // Progress reporting must never abort the transfer.
                                    }
                                }
                            }
                        });

                if (result.cancelled() || context.isCancelled()) {
                    throw new IOException("Download cancelled");
                }

                long copied = copyIntoContext(result.file(), context);
                if (declaredLength >= 0 && copied != declaredLength) {
                    throw new IOException("Size mismatch: the server announced " + declaredLength
                            + " bytes but the multi-threaded download produced " + copied + " bytes");
                }

                takenOverCount.incrementAndGet();
                takenOverBytes.addAndGet(copied);
                lastDecision = "took over " + describe(context) + " (" + formatSize(copied) + ", "
                        + result.threadsUsed() + " threads, "
                        + ((System.nanoTime() - startNanos) / 1_000_000L) + " ms)";
                return true;
            } finally {
                activeDownloaders.remove(downloader);
            }
        } catch (Throwable e) {
            failedCount.incrementAndGet();
            lastDecision = "failed " + describe(context) + ": "
                    + (e.getMessage() == null || e.getMessage().isBlank() ? e.getClass().getSimpleName() : e.getMessage());
            if (e instanceof Exception exception) {
                throw exception;
            }
            throw new IOException(e);
        } finally {
            acquired.release();
            deleteRecursively(workDir);
        }
    }

    /// Records a declined interception and returns `false` so the launcher downloads the file itself.
    ///
    /// @param context the declined context
    /// @param counter the counter to increment
    /// @param reason  the reason shown in diagnostics
    /// @return always `false`
    private boolean decline(DownloadInterceptContext context, AtomicLong counter, String reason) {
        counter.incrementAndGet();
        lastDecision = "skipped " + describe(context) + " (" + reason + ")";
        return false;
    }

    /// Waits for a free concurrency slot while polling cancellation.
    ///
    /// @param context the transfer context
    /// @return the acquired semaphore, or `null` when the task was cancelled while waiting
    /// @throws InterruptedException if the thread was interrupted while waiting
    private @Nullable Semaphore acquireSlot(DownloadInterceptContext context) throws InterruptedException {
        while (true) {
            if (context.isCancelled()) {
                return null;
            }
            Semaphore current = slots;
            if (current.tryAcquire(200, TimeUnit.MILLISECONDS)) {
                if (context.isCancelled()) {
                    current.release();
                    return null;
                }
                return current;
            }
        }
    }

    /// Copies the downloaded temporary file into the launcher sink in sequential order.
    ///
    /// @param file    the completed temporary file
    /// @param context the launcher sink
    /// @return the number of bytes copied
    /// @throws IOException if reading or writing fails, or the task was cancelled
    private static long copyIntoContext(Path file, DownloadInterceptContext context) throws IOException {
        long copied = 0L;
        byte[] buffer = new byte[COPY_BUFFER_SIZE];
        try (InputStream in = Files.newInputStream(file)) {
            while (true) {
                if (context.isCancelled()) {
                    throw new IOException("Download cancelled");
                }
                int read = in.read(buffer);
                if (read < 0) {
                    break;
                }
                if (read == 0) {
                    continue;
                }
                context.write(buffer, 0, read);
                copied += read;
            }
        }
        return copied;
    }

    /// Returns a short display name for a download context.
    ///
    /// @param context the context
    /// @return the file name, the last URL path segment, or the URL
    private static String describe(DownloadInterceptContext context) {
        String fileName = context.getFileName();
        if (fileName != null && !fileName.isBlank()) {
            return fileName;
        }
        String url = context.getUrl();
        int query = url.indexOf('?');
        String path = query >= 0 ? url.substring(0, query) : url;
        int slash = path.lastIndexOf('/');
        String last = slash >= 0 ? path.substring(slash + 1) : path;
        return last.isBlank() ? url : last;
    }

    /// Formats a byte count for decision messages.
    ///
    /// @param bytes the byte count
    /// @return the formatted string
    private static String formatSize(long bytes) {
        if (bytes < 1024) {
            return bytes + " B";
        }
        if (bytes < 1024 * 1024) {
            return String.format(Locale.ROOT, "%.1f KB", bytes / 1024.0);
        }
        return String.format(Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024.0));
    }

    /// Deletes a temporary directory recursively, ignoring I/O failures.
    ///
    /// @param directory the directory to delete
    private static void deleteRecursively(Path directory) {
        if (!Files.exists(directory)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(directory)) {
            List<Path> paths = walk.sorted((a, b) -> b.getNameCount() - a.getNameCount()).toList();
            for (Path path : paths) {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                    // Best-effort cleanup of temporary files.
                }
            }
        } catch (IOException ignored) {
            // Best-effort cleanup of temporary files.
        }
    }

    /// Loads persisted settings, keeping defaults for missing or invalid entries.
    private void loadConfig() {
        Path file = configFile;
        if (file == null || !Files.isRegularFile(file)) {
            return;
        }
        Properties props = new Properties();
        try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            props.load(reader);
        } catch (IOException e) {
            return;
        }
        boolean enabled = parseBoolean(props.getProperty("enabled"), true);
        int threads = parseInt(props.getProperty("threads"), DEFAULT_THREADS);
        int concurrent = parseInt(props.getProperty("concurrent"), DEFAULT_MAX_CONCURRENT);
        int minSizeKB = parseInt(props.getProperty("minSizeKB"), DEFAULT_MIN_SIZE_KB);
        this.settings = new Settings(enabled, threads, concurrent, minSizeKB);
    }

    /// Persists the current settings.
    private synchronized void saveConfig() {
        Path file = configFile;
        if (file == null) {
            return;
        }
        Properties props = new Properties();
        Settings current = settings;
        props.setProperty("enabled", String.valueOf(current.enabled()));
        props.setProperty("threads", String.valueOf(current.threads()));
        props.setProperty("concurrent", String.valueOf(current.maxConcurrent()));
        props.setProperty("minSizeKB", String.valueOf(current.minSizeKB()));
        try {
            if (file.getParent() != null) {
                Files.createDirectories(file.getParent());
            }
            try (Writer writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
                props.store(writer, "HMCL built-in multi-threaded downloader settings");
            }
        } catch (IOException ignored) {
            // Settings persistence is best-effort.
        }
    }

    /// Parses a boolean property.
    ///
    /// @param text         the raw value
    /// @param defaultValue the value used when `text` is missing or invalid
    /// @return the parsed boolean
    private static boolean parseBoolean(@Nullable String text, boolean defaultValue) {
        if (text == null) {
            return defaultValue;
        }
        String value = text.trim().toLowerCase(Locale.ROOT);
        if (value.equals("true") || value.equals("1") || value.equals("yes")) {
            return true;
        }
        if (value.equals("false") || value.equals("0") || value.equals("no")) {
            return false;
        }
        return defaultValue;
    }

    /// Parses an integer property.
    ///
    /// @param text         the raw value
    /// @param defaultValue the value used when `text` is missing or invalid
    /// @return the parsed integer
    private static int parseInt(@Nullable String text, int defaultValue) {
        if (text == null) {
            return defaultValue;
        }
        try {
            return Integer.parseInt(text.trim());
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }
}

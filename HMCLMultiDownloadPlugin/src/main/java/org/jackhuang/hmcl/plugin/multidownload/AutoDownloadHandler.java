// SPDX-FileCopyrightText: Copyright (C) 2026 The HMCL Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.jackhuang.hmcl.plugin.multidownload;

import org.jackhuang.hmcl.plugin.api.download.DownloadContext;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalTime;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.stream.Stream;

/// Takes over launcher-initiated downloads (mods, game files, libraries, assets, modpacks, ...)
/// and transfers them with [MultiThreadDownloader].
///
/// The handler downloads the resource with parallel range requests into a private temporary
/// directory, then copies the bytes sequentially into the launcher-provided [DownloadContext].
/// The launcher keeps running its own integrity checks, cache updates and the final file move,
/// so a failure at any point can safely fall back to the built-in downloader.
public final class AutoDownloadHandler {

    /// The immutable settings snapshot used for one interception decision.
    ///
    /// @param enabled           whether automatic takeover is enabled
    /// @param threads           the number of parallel connections per file (1-32)
    /// @param minSizeBytes     smallest file size to take over, in bytes (`0` takes over everything)
    /// @param maxConcurrent    maximum number of files transferred in parallel by the plugin
    public record Settings(boolean enabled, int threads, long minSizeBytes, int maxConcurrent) {
        /// Creates a validated settings snapshot.
        ///
        /// @param enabled        whether automatic takeover is enabled
        /// @param threads        the number of parallel connections per file
        /// @param minSizeBytes  smallest file size to take over, in bytes
        /// @param maxConcurrent maximum number of files transferred in parallel
        public Settings {
            threads = Math.max(1, Math.min(threads, 32));
            minSizeBytes = Math.max(0L, minSizeBytes);
            maxConcurrent = Math.max(1, Math.min(maxConcurrent, 32));
        }
    }

    /// A completed automatic takeover, shown in the plugin page log and statistics.
    ///
    /// @param time           the completion time
    /// @param fileName       the file name of the resource
    /// @param bytes          the number of bytes transferred
    /// @param threads        the number of connections actually used
    /// @param rangeSupported whether the server supported range requests
    /// @param elapsedMillis  the wall-clock duration in milliseconds
    public record AutoRecord(LocalTime time, String fileName, long bytes, int threads,
                             boolean rangeSupported, long elapsedMillis) {
        /// Returns the average transfer speed in bytes per second.
        ///
        /// @return the average speed, or `0` when the duration is zero
        public double averageBytesPerSecond() {
            return elapsedMillis <= 0 ? bytes : bytes * 1000.0 / elapsedMillis;
        }
    }

    /// The default number of parallel connections per file.
    public static final int DEFAULT_THREADS = 8;

    /// The default minimum file size in kilobytes (`1` takes over every non-empty file).
    public static final int DEFAULT_MIN_SIZE_KB = 1;

    /// The default maximum number of files transferred concurrently by the plugin.
    public static final int DEFAULT_MAX_CONCURRENT = 8;

    /// The buffer size used when copying the temporary file into the launcher sink.
    private static final int COPY_BUFFER_SIZE = 64 * 1024;

    /// Generates unique temporary directory names.
    private static final AtomicLong SEQUENCE = new AtomicLong();

    /// The directory where temporary download directories are created.
    private final Path tempRoot;

    /// The current settings snapshot.
    private volatile Settings settings;

    /// The semaphore limiting concurrent file transfers; replaced when `maxConcurrent` changes.
    private volatile Semaphore slots;

    /// The permit count of [#slots], used to detect concurrency changes.
    private volatile int slotPermits;

    /// The downloaders currently transferring a file, so they can be cancelled on shutdown.
    private final List<MultiThreadDownloader> activeDownloaders = new CopyOnWriteArrayList<>();

    /// The number of launcher downloads offered to [#intercept] since the launcher started.
    private final AtomicLong offeredCount = new AtomicLong();

    /// The number of launcher downloads taken over and completed.
    private final AtomicLong takenOverCount = new AtomicLong();

    /// The number of downloads skipped because automatic takeover is disabled.
    private final AtomicLong declinedDisabledCount = new AtomicLong();

    /// The number of downloads skipped because the file is smaller than the configured minimum.
    private final AtomicLong declinedSmallCount = new AtomicLong();

    /// The number of downloads skipped because the task was cancelled or the request is unusable.
    private final AtomicLong declinedOtherCount = new AtomicLong();

    /// A description of the most recent interception decision, for diagnostics in the plugin page.
    private volatile String lastDecision = "";

    /// An optional observer notified about every declined download (called from download threads).
    private volatile Consumer<String> decisionListener;

    /// Creates a handler.
    ///
    /// @param tempRoot the directory where temporary download directories are created
    /// @param settings the initial settings
    public AutoDownloadHandler(Path tempRoot, Settings settings) {
        this.tempRoot = tempRoot.toAbsolutePath().normalize();
        configure(settings);
    }

    /// Applies new settings; running transfers keep their current thread count.
    ///
    /// @param settings the new settings snapshot
    public void configure(Settings settings) {
        Settings validated = new Settings(settings.enabled(), settings.threads(), settings.minSizeBytes(), settings.maxConcurrent());
        this.settings = validated;
        if (slots == null || slotPermits != validated.maxConcurrent()) {
            slots = new Semaphore(validated.maxConcurrent());
            slotPermits = validated.maxConcurrent();
        }
    }

    /// Returns the current settings snapshot.
    ///
    /// @return the settings
    public Settings getSettings() {
        return settings;
    }

    /// Cancels every transfer currently taken over by this handler.
    public void cancelActive() {
        for (MultiThreadDownloader downloader : activeDownloaders) {
            downloader.cancel();
        }
    }

    /// Sets an observer that is notified with a short description every time a launcher download
    /// is declined (disabled, too small, cancelled, ...). It is never invoked for taken-over
    /// downloads; the caller already receives those as the return value of [#intercept].
    ///
    /// @param listener the observer, or `null` to clear it
    public void setDecisionListener(Consumer<String> listener) {
        this.decisionListener = listener;
    }

    /// Returns how many launcher downloads were offered to this handler.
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

    /// Returns how many downloads were skipped because automatic takeover is disabled.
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

    /// Returns a short description of the most recent interception decision.
    ///
    /// @return the description, possibly empty
    public String getLastDecision() {
        return lastDecision;
    }

    /// Tries to take over a launcher download.
    ///
    /// Returns `null` when the transfer is declined (automatic takeover disabled, resource too
    /// small, non-HTTP URL, no free concurrency slot or the task was cancelled). In that case
    /// nothing has been written to `context` and the launcher downloads the file itself.
    ///
    /// @param context the launcher-provided transfer description and sink
    /// @return the completion record, or `null` when the transfer was declined
    /// @throws IOException          if the parallel transfer or the copy into the sink failed
    /// @throws InterruptedException if the calling thread was interrupted while waiting for a slot
    public AutoRecord intercept(DownloadContext context) throws IOException, InterruptedException {
        offeredCount.incrementAndGet();
        Settings current = settings;
        if (!current.enabled()) {
            return decline(context, declinedDisabledCount, "自动接管已关闭");
        }
        long declaredLength = context.getContentLength();
        if (declaredLength == 0) {
            return decline(context, declinedOtherCount, "服务器未提供文件大小");
        }
        if (declaredLength > 0 && declaredLength < current.minSizeBytes()) {
            return decline(context, declinedSmallCount, "小于最小接管大小（" + formatSize(declaredLength)
                    + " < " + formatSize(current.minSizeBytes()) + "）");
        }

        URI uri;
        try {
            uri = URI.create(context.getUrl());
        } catch (IllegalArgumentException e) {
            return decline(context, declinedOtherCount, "链接格式无效");
        }
        String scheme = uri.getScheme();
        if (scheme == null || !(scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https"))) {
            return decline(context, declinedOtherCount, "非 http/https 链接");
        }

        Semaphore acquired = acquireSlot(context);
        if (acquired == null) {
            return decline(context, declinedOtherCount, "下载已取消");
        }

        long startNanos = System.nanoTime();
        Path workDir = tempRoot.resolve("auto-" + SEQUENCE.incrementAndGet() + "-" + Long.toHexString(System.nanoTime()));
        try {
            Files.createDirectories(workDir);
            MultiThreadDownloader downloader = new MultiThreadDownloader();
            activeDownloaders.add(downloader);
            try {
                MultiThreadDownloader.Result result = downloader.download(uri, workDir, context.getFileName(), current.threads(),
                        new MultiThreadDownloader.Listener() {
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
                            + " bytes but the parallel download produced " + copied + " bytes");
                }

                long elapsedMillis = (System.nanoTime() - startNanos) / 1_000_000L;
                String fileName = context.getFileName();
                if (fileName == null || fileName.isBlank()) {
                    fileName = result.file().getFileName() == null ? "download.bin" : result.file().getFileName().toString();
                }
                takenOverCount.incrementAndGet();
                lastDecision = "已接管：" + fileName + "（" + formatSize(copied) + "，" + result.threadsUsed() + " 线程）";
                return new AutoRecord(LocalTime.now().withNano(0), fileName, copied,
                        result.threadsUsed(), result.rangeSupported(), elapsedMillis);
            } finally {
                activeDownloaders.remove(downloader);
            }
        } finally {
            acquired.release();
            deleteRecursively(workDir);
        }
    }

    /// Records a declined interception and returns `null` so the launcher downloads the file itself.
    ///
    /// @param context the declined context
    /// @param counter the counter to increment
    /// @param reason  the human-readable reason shown in the plugin page
    /// @return always `null`
    private AutoRecord decline(DownloadContext context, AtomicLong counter, String reason) {
        counter.incrementAndGet();
        String message = "跳过：" + describe(context) + "（" + reason + "）";
        lastDecision = message;
        Consumer<String> listener = decisionListener;
        if (listener != null) {
            try {
                listener.accept(message);
            } catch (Throwable ignored) {
                // Observers must never break a download decision.
            }
        }
        return null;
    }

    /// Returns a short display name for a download context.
    ///
    /// @param context the context
    /// @return the file name, the last URL path segment, or the URL
    private static String describe(DownloadContext context) {
        String fileName = context.getFileName();
        if (fileName != null && !fileName.isBlank()) {
            return fileName;
        }
        String url = context.getUrl();
        if (url == null) {
            return "未知文件";
        }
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
            return String.format(java.util.Locale.ROOT, "%.1f KB", bytes / 1024.0);
        }
        return String.format(java.util.Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024.0));
    }

    /// Waits for a free concurrency slot while polling cancellation.
    ///
    /// @param context the transfer context
    /// @return the acquired semaphore, or `null` when the task was cancelled while waiting
    /// @throws InterruptedException if the thread was interrupted while waiting
    private Semaphore acquireSlot(DownloadContext context) throws InterruptedException {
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
    private static long copyIntoContext(Path file, DownloadContext context) throws IOException {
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
}

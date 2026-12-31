// SPDX-FileCopyrightText: Copyright (C) 2026 The HMCL Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.jackhuang.hmcl.plugin.multidownload;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.Authenticator;
import java.net.URI;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/// A pure-JDK multi-threaded HTTP downloader supporting `Range` requests.
///
/// The downloader first probes the resource with `Range: bytes=0-0`:
/// - if the server answers `206 Partial Content`, the file is split into contiguous ranges and
///   each range is downloaded by a worker thread straight into its position of a temporary
///   `.part` file;
/// - if the server ignores `Range` (answers `200 OK`) or the size is unknown, the file is
///   downloaded by a single stream instead.
///
/// Each range is retried on transient failures, resuming from the last written position. On
/// success the `.part` file is atomically moved to the final file name; on failure or
/// cancellation the temporary file is removed. An existing target name is never overwritten:
/// a ` (1)`, ` (2)`, ... suffix is inserted before the extension instead.
///
/// A downloader instance handles exactly one download. Progress callbacks are invoked on the
/// thread that called [#download], while [#cancel()] may be called from any thread.
public final class MultiThreadDownloader {

    /// The lifecycle state of a download.
    public enum State {
        /// No download has been started yet.
        IDLE,
        /// The resource is being probed for size and range support.
        PROBING,
        /// Bytes are being transferred.
        DOWNLOADING,
        /// The download finished and the target file was written.
        COMPLETED,
        /// The download was cancelled by the caller.
        CANCELLED,
        /// The download failed with an error.
        FAILED
    }

    /// Receives progress notifications from [#download].
    public interface Listener {
        /// Called once after the resource was probed and the final file name is known.
        ///
        /// @param uri            the requested URI
        /// @param fileName       the resolved target file name inside the target directory
        /// @param totalBytes     the total size in bytes, or `-1` when unknown
        /// @param rangeSupported whether the server supports range requests
        /// @param threads        the number of worker threads that will be used
        default void onPrepared(URI uri, String fileName, long totalBytes, boolean rangeSupported, int threads) {
        }

        /// Called periodically with the number of bytes downloaded so far.
        ///
        /// @param downloadedBytes the bytes written so far
        /// @param totalBytes      the total size in bytes, or `-1` when unknown
        default void onProgress(long downloadedBytes, long totalBytes) {
        }
    }

    /// The outcome of a finished [#download] call.
    ///
    /// @param file           the written file, or `null` when the download was cancelled
    /// @param totalBytes     the total number of bytes transferred
    /// @param threadsUsed    the number of worker threads actually used
    /// @param rangeSupported whether the server supported range requests
    /// @param cancelled      whether the download was cancelled
    /// @param elapsedMillis  the wall-clock duration in milliseconds
    public record Result(Path file, long totalBytes, int threadsUsed, boolean rangeSupported,
                         boolean cancelled, long elapsedMillis) {
    }

    /// A server reply to the range probe.
    ///
    /// @param totalBytes        the total resource size, or `-1` when unknown
    /// @param rangeSupported    whether the server supports range requests
    /// @param contentDisposition the raw `Content-Disposition` header, or `null`
    private record Probe(long totalBytes, boolean rangeSupported, String contentDisposition) {
    }

    /// Signals that the download was cancelled internally.
    private static final class CancelledException extends IOException {
        /// Serialization version.
        private static final long serialVersionUID = 1L;

        /// Creates a cancellation exception.
        CancelledException() {
            super("Download cancelled");
        }
    }

    /// The smallest file size per worker thread.
    private static final long MIN_CHUNK_SIZE = 16 * 1024L;

    /// The transfer buffer size per worker thread.
    private static final int BUFFER_SIZE = 64 * 1024;

    /// The maximum number of consecutive attempts for one range before giving up.
    private static final int MAX_RETRIES = 5;

    /// The minimum interval between progress callbacks.
    private static final long PROGRESS_INTERVAL_NANOS = 100_000_000L;

    /// The pattern extracting the total size from a `Content-Range` header.
    private static final Pattern CONTENT_RANGE_TOTAL = Pattern.compile("(?i)bytes\\s+(?:\\*|\\d+-\\d+)/(\\d+|\\*)");

    /// The pattern extracting a quoted `filename` from `Content-Disposition`.
    private static final Pattern DISPOSITION_FILENAME_QUOTED = Pattern.compile("(?i)filename\\s*=\\s*\"([^\"]*)\"");

    /// The pattern extracting an extended `filename*` from `Content-Disposition`.
    private static final Pattern DISPOSITION_FILENAME_EXT = Pattern.compile("(?i)filename\\*\\s*=\\s*([^;]+)");

    /// The pattern extracting an unquoted `filename` from `Content-Disposition`.
    private static final Pattern DISPOSITION_FILENAME = Pattern.compile("(?i)filename\\s*=\\s*([^;]+)");

    /// Characters not allowed in file names on common file systems plus control characters.
    private static final Pattern INVALID_FILE_NAME_CHARS = Pattern.compile("[\\\\/:*?\"<>|\\p{Cntrl}]");

    /// The User-Agent sent with every request.
    ///
    /// The launcher sets `http.agent` (`HMCL/<version>`) for its own connections; resolving the
    /// same property keeps mirror nodes, signed CDN URLs and servers that treat the launcher
    /// specially working exactly like the built-in downloader does.
    private static final String USER_AGENT = resolveUserAgent();

    /// Resolves the User-Agent from the launcher's `http.agent` property.
    ///
    /// @return the configured agent, or `"HMCL"` when unset (the launcher's own default)
    private static String resolveUserAgent() {
        String agent = System.getProperty("http.agent");
        if (agent == null || agent.isBlank()) {
            return "HMCL";
        }
        return agent;
    }

    /// The shared HTTP client.
    private final HttpClient httpClient;

    /// The base delay between retries, multiplied by the attempt number.
    private final long retryBaseDelayMillis;

    /// Set once by [#cancel]; may be triggered from any thread.
    private final AtomicBoolean cancelRequested = new AtomicBoolean();

    /// Set when a worker fails so sibling workers stop quickly.
    private final AtomicBoolean abortWorkers = new AtomicBoolean();

    /// Total bytes written so far.
    private final AtomicLong downloadedBytes = new AtomicLong();

    /// The first unexpected worker failure.
    private final AtomicReference<Throwable> workerError = new AtomicReference<>();

    /// The response streams currently being read, closed on cancellation or abort.
    private final List<InputStream> activeStreams = new CopyOnWriteArrayList<>();

    /// The current lifecycle state.
    private volatile State state = State.IDLE;

    /// The total resource size, or `-1` when unknown.
    private volatile long totalBytes = -1;

    /// Whether the server supports range requests.
    private volatile boolean rangeSupported;

    /// The number of worker threads used by the current or last download.
    private volatile int threadsUsed;

    /// The human-readable error message of the last failure.
    private volatile String errorMessage;

    /// Creates a downloader with a default HTTP client.
    public MultiThreadDownloader() {
        this(createDefaultClient(), 300L);
    }

    /// Creates the default HTTP client used for downloads.
    ///
    /// The client follows the default proxy selector (the launcher installs its proxy settings
    /// there), reuses the launcher's authenticator for authenticated proxies, and speaks
    /// HTTP/1.1 to stay compatible with simple CDN/mirror nodes and HTTP proxies.
    ///
    /// @return the HTTP client
    private static HttpClient createDefaultClient() {
        HttpClient.Builder builder = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NORMAL)
                .connectTimeout(Duration.ofSeconds(15))
                .version(HttpClient.Version.HTTP_1_1);
        Authenticator authenticator = Authenticator.getDefault();
        if (authenticator != null) {
            builder.authenticator(authenticator);
        }
        return builder.build();
    }

    /// Creates a downloader with the given client and retry delay.
    ///
    /// @param httpClient           the HTTP client used for all requests
    /// @param retryBaseDelayMillis the base delay between retry attempts
    MultiThreadDownloader(HttpClient httpClient, long retryBaseDelayMillis) {
        this.httpClient = httpClient;
        this.retryBaseDelayMillis = Math.max(1L, retryBaseDelayMillis);
    }

    /// Returns the current lifecycle state.
    ///
    /// @return the state
    public State getState() {
        return state;
    }

    /// Returns the number of bytes downloaded so far.
    ///
    /// @return the downloaded byte count
    public long getDownloadedBytes() {
        return downloadedBytes.get();
    }

    /// Returns the total resource size, or `-1` when unknown.
    ///
    /// @return the total size in bytes, or `-1`
    public long getTotalBytes() {
        return totalBytes;
    }

    /// Returns whether the server supports range requests.
    ///
    /// @return whether ranges are supported
    public boolean isRangeSupported() {
        return rangeSupported;
    }

    /// Returns the number of worker threads used by the current or last download.
    ///
    /// @return the thread count
    public int getThreadsUsed() {
        return threadsUsed;
    }

    /// Returns the error message of the last failure.
    ///
    /// @return the error message, or `null` when no failure occurred
    public String getErrorMessage() {
        return errorMessage;
    }

    /// Returns whether cancellation has been requested.
    ///
    /// @return whether [#cancel()] was called
    public boolean isCancelled() {
        return cancelRequested.get();
    }

    /// Requests cancellation of the running download.
    ///
    /// Running workers detect the flag and close their streams, so this method may be called
    /// from any thread, including the UI thread.
    public void cancel() {
        if (cancelRequested.compareAndSet(false, true)) {
            closeActiveStreams();
        }
    }

    /// Downloads the given resource into the target directory.
    ///
    /// @param uri               the HTTP or HTTPS URI of the resource
    /// @param targetDirectory   the directory that receives the downloaded file
    /// @param fileNameOverride  an explicit file name, or `null`/blank to derive it from the URL or
    ///                          the `Content-Disposition` response header
    /// @param threadCount       the requested number of worker threads (clamped to 1-64)
    /// @param listener          an optional progress listener, may be `null`
    /// @return the download result
    /// @throws IllegalArgumentException if the URI scheme is not HTTP/HTTPS
    /// @throws IllegalStateException    if this downloader was already used
    /// @throws IOException              if the download failed
    /// @throws InterruptedException     if the calling thread was interrupted
    public Result download(URI uri, Path targetDirectory, String fileNameOverride, int threadCount,
                           Listener listener) throws IOException, InterruptedException {
        if (state != State.IDLE) {
            throw new IllegalStateException("This downloader has already been used");
        }
        String scheme = uri.getScheme();
        if (scheme == null || !(scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https"))) {
            throw new IllegalArgumentException("Unsupported URL scheme: " + scheme);
        }

        int requestedThreads = Math.max(1, Math.min(threadCount, 64));
        long startNanos = System.nanoTime();
        state = State.PROBING;

        Probe probe;
        try {
            probe = probe(uri);
        } catch (IOException e) {
            if (cancelRequested.get()) {
                return finishCancelled(startNanos, 1);
            }
            state = State.FAILED;
            errorMessage = describe(e);
            throw e;
        }
        if (cancelRequested.get()) {
            return finishCancelled(startNanos, 1);
        }

        totalBytes = probe.totalBytes();
        rangeSupported = probe.rangeSupported();

        String fileName = fileNameOverride != null && !fileNameOverride.isBlank()
                ? sanitizeFileName(fileNameOverride)
                : resolveFileName(uri, probe.contentDisposition());
        if (fileName.isEmpty()) {
            fileName = "download.bin";
        }

        Path directory = targetDirectory.toAbsolutePath().normalize();
        Files.createDirectories(directory);
        Path target = uniqueTarget(directory, fileName);

        int effectiveThreads = 1;
        if (rangeSupported && totalBytes > 0 && requestedThreads > 1) {
            long chunks = Math.max(1L, totalBytes / MIN_CHUNK_SIZE);
            effectiveThreads = (int) Math.min(requestedThreads, chunks);
        }
        threadsUsed = effectiveThreads;

        if (listener != null) {
            listener.onPrepared(uri, target.getFileName().toString(), totalBytes, rangeSupported, effectiveThreads);
        }

        state = State.DOWNLOADING;
        Path part = directory.resolve(target.getFileName().toString() + ".part");
        try {
            Files.deleteIfExists(part);
            if (effectiveThreads > 1) {
                downloadRanges(uri, part, effectiveThreads, listener);
            } else {
                downloadSingle(uri, part, listener);
            }
        } catch (IOException e) {
            deleteQuietly(part);
            if (cancelRequested.get()) {
                return finishCancelled(startNanos, effectiveThreads);
            }
            state = State.FAILED;
            errorMessage = describe(e);
            throw e;
        } catch (InterruptedException e) {
            deleteQuietly(part);
            state = State.FAILED;
            errorMessage = "Interrupted";
            throw e;
        }

        if (cancelRequested.get()) {
            deleteQuietly(part);
            return finishCancelled(startNanos, effectiveThreads);
        }

        try {
            try {
                Files.move(part, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(part, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            deleteQuietly(part);
            state = State.FAILED;
            errorMessage = describe(e);
            throw e;
        }

        state = State.COMPLETED;
        long elapsedMillis = (System.nanoTime() - startNanos) / 1_000_000L;
        if (listener != null) {
            listener.onProgress(downloadedBytes.get(), totalBytes);
        }
        return new Result(target, totalBytes, effectiveThreads, rangeSupported, false, elapsedMillis);
    }

    /// Builds the cancellation result and updates the state.
    ///
    /// @param startNanos the download start timestamp
    /// @param threads    the number of worker threads involved
    /// @return a cancelled result
    private Result finishCancelled(long startNanos, int threads) {
        state = State.CANCELLED;
        long elapsedMillis = (System.nanoTime() - startNanos) / 1_000_000L;
        return new Result(null, totalBytes, threads, rangeSupported, true, elapsedMillis);
    }

    /// Probes the resource for its size, range support and `Content-Disposition`.
    ///
    /// @param uri the resource URI
    /// @return the probe result
    /// @throws IOException if the request fails or the server answers with an error status
    private Probe probe(URI uri) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(uri)
                .timeout(Duration.ofSeconds(30))
                .header("User-Agent", USER_AGENT)
                .header("Range", "bytes=0-0")
                .GET()
                .build();
        HttpResponse<InputStream> response = httpClient.send(request, HttpResponse.BodyHandlers.ofInputStream());
        try (InputStream in = track(response.body())) {
            int status = response.statusCode();
            var headers = response.headers();
            String contentRange = headers.firstValue("Content-Range").orElse(null);
            String contentDisposition = headers.firstValue("Content-Disposition").orElse(null);
            if (status == 206) {
                long total = parseContentRangeTotal(contentRange);
                if (total < 0) {
                    total = headers.firstValueAsLong("Content-Length").orElse(-1L);
                }
                return new Probe(total, true, contentDisposition);
            }
            if (status == 200) {
                long length = headers.firstValueAsLong("Content-Length").orElse(-1L);
                return new Probe(length, false, contentDisposition);
            }
            if (status == 416) {
                if (contentRange != null && contentRange.endsWith("/0")) {
                    return new Probe(0, true, contentDisposition);
                }
                throw new IOException("Server responded with HTTP 416 while probing the resource");
            }
            throw new IOException("Server responded with HTTP " + status + " while probing the resource");
        }
    }

    /// Downloads the resource with a single stream into the part file.
    ///
    /// @param uri      the resource URI
    /// @param part     the temporary part file
    /// @param listener the optional progress listener
    /// @throws IOException          if the transfer fails
    /// @throws InterruptedException if interrupted while waiting
    private void downloadSingle(URI uri, Path part, Listener listener) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(uri)
                .timeout(Duration.ofSeconds(30))
                .header("User-Agent", USER_AGENT)
                .GET()
                .build();
        HttpResponse<InputStream> response = httpClient.send(request, HttpResponse.BodyHandlers.ofInputStream());
        int status = response.statusCode();
        if (status != 200 && status != 206) {
            closeQuietly(response.body());
            throw new IOException("Server responded with HTTP " + status);
        }
        if (totalBytes < 0) {
            long length = response.headers().firstValueAsLong("Content-Length").orElse(-1L);
            if (length >= 0) {
                totalBytes = length;
            }
        }
        long position = 0;
        long lastNotify = 0;
        try (InputStream in = track(response.body());
             FileChannel channel = FileChannel.open(part, StandardOpenOption.CREATE,
                     StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)) {
            byte[] buffer = new byte[BUFFER_SIZE];
            int read;
            while ((read = in.read(buffer)) != -1) {
                if (cancelRequested.get()) {
                    throw new CancelledException();
                }
                if (read == 0) {
                    continue;
                }
                ByteBuffer bytes = ByteBuffer.wrap(buffer, 0, read);
                while (bytes.hasRemaining()) {
                    position += channel.write(bytes, position);
                }
                long downloaded = downloadedBytes.addAndGet(read);
                long now = System.nanoTime();
                if (listener != null && now - lastNotify >= PROGRESS_INTERVAL_NANOS) {
                    lastNotify = now;
                    listener.onProgress(downloaded, totalBytes);
                }
            }
        }
        if (totalBytes >= 0 && position != totalBytes) {
            throw new IOException("Incomplete download: expected " + totalBytes + " bytes but received " + position);
        }
        if (totalBytes < 0) {
            totalBytes = position;
        }
    }

    /// Downloads the file by splitting it into contiguous ranges across worker threads.
    ///
    /// @param uri      the resource URI
    /// @param part     the temporary part file
    /// @param threads  the number of worker threads
    /// @param listener the optional progress listener
    /// @throws IOException          if any range fails after retries
    /// @throws InterruptedException if interrupted while waiting
    private void downloadRanges(URI uri, Path part, int threads, Listener listener) throws IOException, InterruptedException {
        long total = totalBytes;
        try (FileChannel preallocate = FileChannel.open(part, StandardOpenOption.CREATE,
                StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)) {
            // Writing one byte at the last position extends the file to its full length up front.
            preallocate.write(ByteBuffer.wrap(new byte[]{0}), total - 1);
        }

        workerError.set(null);
        abortWorkers.set(false);
        CountDownLatch latch = new CountDownLatch(threads);
        ExecutorService executor = Executors.newFixedThreadPool(threads, runnable -> {
            Thread thread = new Thread(runnable, "hmcl-multidownload-worker");
            thread.setDaemon(true);
            return thread;
        });

        for (int i = 0; i < threads; i++) {
            long start = total * i / threads;
            long end = total * (i + 1) / threads - 1;
            executor.execute(() -> {
                try {
                    downloadRange(uri, part, start, end);
                } catch (Throwable e) {
                    if (!cancelRequested.get() && !abortWorkers.get()) {
                        workerError.compareAndSet(null, e);
                    }
                    abortWorkers.set(true);
                    closeActiveStreams();
                } finally {
                    latch.countDown();
                }
            });
        }
        executor.shutdown();

        long lastNotify = 0;
        while (!latch.await(100, TimeUnit.MILLISECONDS)) {
            long now = System.nanoTime();
            if (listener != null && now - lastNotify >= PROGRESS_INTERVAL_NANOS) {
                lastNotify = now;
                listener.onProgress(downloadedBytes.get(), total);
            }
            if (cancelRequested.get()) {
                closeActiveStreams();
            }
        }
        if (listener != null) {
            listener.onProgress(downloadedBytes.get(), total);
        }

        if (cancelRequested.get()) {
            throw new CancelledException();
        }
        Throwable error = workerError.get();
        if (error != null) {
            if (error instanceof IOException io) {
                throw io;
            }
            if (error instanceof RuntimeException runtime) {
                throw new IOException("Download failed: " + describe(runtime), runtime);
            }
            if (error instanceof Error err) {
                throw err;
            }
            throw new IOException("Download failed", error);
        }
        if (downloadedBytes.get() != total) {
            throw new IOException("Incomplete download: expected " + total + " bytes but wrote " + downloadedBytes.get());
        }
    }

    /// Downloads one inclusive byte range into its position of the part file, with retries.
    ///
    /// @param uri   the resource URI
    /// @param part  the temporary part file
    /// @param start the first byte offset (inclusive)
    /// @param end   the last byte offset (inclusive)
    /// @throws IOException          if the range fails after retries
    /// @throws InterruptedException if interrupted while sleeping between retries
    private void downloadRange(URI uri, Path part, long start, long end) throws IOException, InterruptedException {
        long position = start;
        int attempts = 0;
        try (FileChannel channel = FileChannel.open(part, StandardOpenOption.WRITE)) {
            byte[] buffer = new byte[BUFFER_SIZE];
            while (position <= end) {
                if (cancelRequested.get() || abortWorkers.get()) {
                    throw new CancelledException();
                }
                try {
                    HttpRequest request = HttpRequest.newBuilder(uri)
                            .timeout(Duration.ofSeconds(30))
                            .header("User-Agent", USER_AGENT)
                            .header("Range", "bytes=" + position + "-" + end)
                            .GET()
                            .build();
                    HttpResponse<InputStream> response = httpClient.send(request, HttpResponse.BodyHandlers.ofInputStream());
                    int status = response.statusCode();
                    if (status == 500 || status == 502 || status == 503 || status == 504 || status == 429) {
                        closeQuietly(response.body());
                        throw new IOException("Server responded with retryable HTTP " + status);
                    }
                    if (status == 200) {
                        closeQuietly(response.body());
                        throw new IOException("Server ignored the Range header (HTTP 200)");
                    }
                    if (status != 206) {
                        closeQuietly(response.body());
                        throw new IOException("Server responded with HTTP " + status + " for range " + position + "-" + end);
                    }
                    try (InputStream in = track(response.body())) {
                        int read;
                        while (position <= end
                                && (read = in.read(buffer, 0, (int) Math.min(buffer.length, end - position + 1))) != -1) {
                            if (cancelRequested.get() || abortWorkers.get()) {
                                throw new CancelledException();
                            }
                            if (read == 0) {
                                continue;
                            }
                            ByteBuffer bytes = ByteBuffer.wrap(buffer, 0, read);
                            long writePosition = position;
                            while (bytes.hasRemaining()) {
                                writePosition += channel.write(bytes, writePosition);
                            }
                            position = writePosition;
                            downloadedBytes.addAndGet(read);
                            attempts = 0;
                        }
                    }
                    if (position <= end) {
                        throw new IOException("Connection closed before the range was complete (" + position + "-" + end + ")");
                    }
                } catch (CancelledException e) {
                    throw e;
                } catch (IOException e) {
                    if (cancelRequested.get() || abortWorkers.get()) {
                        throw new CancelledException();
                    }
                    attempts++;
                    if (attempts > MAX_RETRIES) {
                        throw new IOException("Range " + position + "-" + end + " failed after " + attempts
                                + " attempts: " + describe(e), e);
                    }
                    try {
                        Thread.sleep(retryBaseDelayMillis * attempts);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw interrupted;
                    }
                }
            }
        }
    }

    /// Wraps a response stream so it can be closed when the download is cancelled or aborted.
    ///
    /// @param in the underlying response stream
    /// @return the tracked stream
    private InputStream track(InputStream in) {
        activeStreams.add(in);
        return new FilterInputStream(in) {
            @Override
            public void close() throws IOException {
                activeStreams.remove(in);
                super.close();
            }
        };
    }

    /// Closes every response stream currently being read, ignoring errors.
    private void closeActiveStreams() {
        for (InputStream in : activeStreams) {
            try {
                in.close();
            } catch (IOException ignored) {
                // Best-effort abort.
            }
        }
        activeStreams.clear();
    }

    /// Closes a stream ignoring errors.
    ///
    /// @param in the stream to close
    private static void closeQuietly(InputStream in) {
        try {
            in.close();
        } catch (IOException ignored) {
            // Best-effort cleanup.
        }
    }

    /// Deletes a file ignoring errors.
    ///
    /// @param path the file to delete
    private static void deleteQuietly(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException ignored) {
            // Best-effort cleanup.
        }
    }

    /// Parses the total size from a `Content-Range` header value such as `bytes 0-0/1234`.
    ///
    /// @param contentRange the header value, may be `null`
    /// @return the total size, or `-1` when unknown or malformed
    static long parseContentRangeTotal(String contentRange) {
        if (contentRange == null) {
            return -1;
        }
        Matcher matcher = CONTENT_RANGE_TOTAL.matcher(contentRange.trim());
        if (!matcher.matches() || "*".equals(matcher.group(1))) {
            return -1;
        }
        try {
            return Long.parseLong(matcher.group(1));
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /// Resolves the target file name from `Content-Disposition`, the URL path, or a fallback.
    ///
    /// @param uri                the resource URI
    /// @param contentDisposition the raw `Content-Disposition` header, may be `null`
    /// @return the sanitized file name, never blank
    static String resolveFileName(URI uri, String contentDisposition) {
        if (contentDisposition != null && !contentDisposition.isBlank()) {
            String name = parseContentDisposition(contentDisposition);
            if (name != null) {
                String sanitized = sanitizeFileName(name);
                if (!sanitized.isEmpty()) {
                    return sanitized;
                }
            }
        }
        String path = uri.getPath();
        if (path != null && !path.isEmpty()) {
            String lastSegment = path.substring(path.lastIndexOf('/') + 1);
            if (!lastSegment.isEmpty()) {
                String sanitized = sanitizeFileName(decodePathSegment(lastSegment));
                if (!sanitized.isEmpty()) {
                    return sanitized;
                }
            }
        }
        return "download.bin";
    }

    /// Extracts the file name from a `Content-Disposition` header value.
    ///
    /// @param contentDisposition the header value
    /// @return the raw file name, or `null` when the header carries none
    static String parseContentDisposition(String contentDisposition) {
        Matcher extended = DISPOSITION_FILENAME_EXT.matcher(contentDisposition);
        if (extended.find()) {
            String value = extended.group(1).trim();
            int quote = value.indexOf('\'');
            if (quote >= 0) {
                int secondQuote = value.indexOf('\'', quote + 1);
                if (secondQuote >= 0) {
                    value = value.substring(secondQuote + 1);
                }
            }
            try {
                return URLDecoder.decode(value.replace("+", "%2B"), StandardCharsets.UTF_8);
            } catch (IllegalArgumentException e) {
                return value;
            }
        }
        Matcher quoted = DISPOSITION_FILENAME_QUOTED.matcher(contentDisposition);
        if (quoted.find()) {
            return quoted.group(1);
        }
        Matcher plain = DISPOSITION_FILENAME.matcher(contentDisposition);
        if (plain.find()) {
            return plain.group(1).trim();
        }
        return null;
    }

    /// Decodes percent-escapes in one URL path segment without treating `+` as a space.
    ///
    /// @param segment the raw path segment
    /// @return the decoded segment
    private static String decodePathSegment(String segment) {
        try {
            return URLDecoder.decode(segment.replace("+", "%2B"), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return segment;
        }
    }

    /// Replaces characters that are invalid in file names and strips trailing dots and spaces.
    ///
    /// @param name the raw file name
    /// @return the sanitized name, or an empty string when nothing usable remains
    static String sanitizeFileName(String name) {
        String trimmed = name == null ? "" : name.trim();
        if (trimmed.length() >= 2 && trimmed.startsWith("\"") && trimmed.endsWith("\"")) {
            trimmed = trimmed.substring(1, trimmed.length() - 1).trim();
        }
        String sanitized = INVALID_FILE_NAME_CHARS.matcher(trimmed).replaceAll("_");
        while (!sanitized.isEmpty() && (sanitized.endsWith(".") || sanitized.endsWith(" "))) {
            sanitized = sanitized.substring(0, sanitized.length() - 1);
        }
        if (sanitized.equals(".") || sanitized.equals("..")) {
            return "";
        }
        if (sanitized.length() > 150) {
            String extension = "";
            int dot = sanitized.lastIndexOf('.');
            if (dot > 0 && sanitized.length() - dot <= 16) {
                extension = sanitized.substring(dot);
            }
            sanitized = sanitized.substring(0, 150 - extension.length()) + extension;
        }
        return sanitized;
    }

    /// Picks a non-existing target file, inserting ` (1)`, ` (2)`, ... before the extension.
    ///
    /// @param directory the target directory
    /// @param fileName  the preferred file name
    /// @return a path that does not exist yet
    private static Path uniqueTarget(Path directory, String fileName) {
        Path candidate = directory.resolve(fileName);
        if (!Files.exists(candidate)) {
            return candidate;
        }
        String base = fileName;
        String extension = "";
        int dot = fileName.lastIndexOf('.');
        if (dot > 0) {
            base = fileName.substring(0, dot);
            extension = fileName.substring(dot);
        }
        for (int i = 1; i < 10_000; i++) {
            Path next;
            try {
                next = directory.resolve(base + " (" + i + ")" + extension);
            } catch (InvalidPathException e) {
                break;
            }
            if (!Files.exists(next)) {
                return next;
            }
        }
        return directory.resolve(base + " (" + System.nanoTime() + ")" + extension);
    }

    /// Describes an error concisely for logs and result messages.
    ///
    /// @param error the error
    /// @return a human-readable description
    private static String describe(Throwable error) {
        String message = error.getMessage();
        return message == null || message.isBlank() ? error.getClass().getSimpleName() : message;
    }
}

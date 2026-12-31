// SPDX-FileCopyrightText: Copyright (C) 2026 The HMCL Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.jackhuang.hmcl.plugin.multidownload;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/// Verifies the range-based multi-threaded downloader against a local HTTP server.
class MultiThreadDownloaderTest {

    /// A handler that may throw [IOException].
    @FunctionalInterface
    private interface ExchangeHandler {
        /// Handles an exchange.
        ///
        /// @param exchange the HTTP exchange
        /// @throws IOException if writing the response fails
        void handle(HttpExchange exchange) throws IOException;
    }

    /// The local test server.
    private HttpServer server;

    /// Whether the test server was started.
    private boolean serverStarted;

    /// All requests received by the server.
    private final AtomicInteger totalRequests = new AtomicInteger();

    /// The number of requests that carried a non-probe `Range` header.
    private final AtomicInteger rangeRequests = new AtomicInteger();

    /// All `Range` header values received by the server.
    private final List<String> rangeHeaders = new CopyOnWriteArrayList<>();

    /// Creates a bound but not yet started server.
    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newCachedThreadPool(runnable -> {
            Thread thread = new Thread(runnable, "test-http-server");
            thread.setDaemon(true);
            return thread;
        }));
    }

    /// Stops the server if it was started.
    @AfterEach
    void tearDown() {
        if (serverStarted) {
            server.stop(0);
        }
    }

    /// Registers a context, starts the server on first use and returns the full URL.
    ///
    /// @param path    the context path
    /// @param handler the request handler
    /// @return the absolute URL of the context
    private String register(String path, ExchangeHandler handler) {
        server.createContext(path, exchange -> {
            totalRequests.incrementAndGet();
            String range = exchange.getRequestHeaders().getFirst("Range");
            if (range != null && !range.equals("bytes=0-0")) {
                rangeRequests.incrementAndGet();
                rangeHeaders.add(range);
            }
            try {
                handler.handle(exchange);
            } catch (Throwable ignored) {
                // The client may have aborted the connection (for example after cancellation).
            } finally {
                exchange.close();
            }
        });
        if (!serverStarted) {
            server.start();
            serverStarted = true;
        }
        return "http://127.0.0.1:" + server.getAddress().getPort() + path;
    }

    /// Generates deterministic test content.
    ///
    /// @param size the size in bytes
    /// @return the content bytes
    private static byte[] makeData(int size) {
        byte[] data = new byte[size];
        for (int i = 0; i < size; i++) {
            data[i] = (byte) ((i * 31 + (i >> 8) * 17) & 0xFF);
        }
        return data;
    }

    /// Parses a `bytes=start-end` header.
    ///
    /// @param header the range header
    /// @param length the resource length
    /// @return the inclusive start and end offsets
    private static long[] parseRange(String header, long length) {
        String spec = header.substring("bytes=".length());
        int dash = spec.indexOf('-');
        long start = Long.parseLong(spec.substring(0, dash));
        long end = dash + 1 < spec.length() ? Long.parseLong(spec.substring(dash + 1)) : length - 1;
        end = Math.min(end, length - 1);
        return new long[]{start, end};
    }

    /// Serves content with or without range support.
    ///
    /// @param exchange     the exchange
    /// @param data         the content
    /// @param supportRange whether the server honours `Range` requests
    /// @throws IOException if writing fails
    private void serveRange(HttpExchange exchange, byte[] data, boolean supportRange) throws IOException {
        String range = exchange.getRequestHeaders().getFirst("Range");
        if (supportRange && range != null) {
            long[] bounds = parseRange(range, data.length);
            long start = bounds[0];
            long end = bounds[1];
            int length = (int) (end - start + 1);
            exchange.getResponseHeaders().set("Accept-Ranges", "bytes");
            exchange.getResponseHeaders().set("Content-Range", "bytes " + start + "-" + end + "/" + data.length);
            exchange.sendResponseHeaders(206, length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(data, (int) start, length);
            }
        } else {
            exchange.getResponseHeaders().set("Accept-Ranges", supportRange ? "bytes" : "none");
            exchange.sendResponseHeaders(200, data.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(data);
            }
        }
    }

    /// Creates a downloader with a short retry delay and a generous connect timeout.
    ///
    /// @param retryDelayMillis the base delay between retries
    /// @return the downloader
    private static MultiThreadDownloader newDownloader(long retryDelayMillis) {
        HttpClient client = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NORMAL)
                .connectTimeout(Duration.ofSeconds(5))
                .build();
        return new MultiThreadDownloader(client, retryDelayMillis);
    }

    /// A range-capable resource is split across the requested number of threads.
    @Test
    void downloadsFileByRangesAcrossThreads(@TempDir Path dir) throws Exception {
        byte[] data = makeData(512 * 1024);
        String url = register("/file.bin", exchange -> serveRange(exchange, data, true));

        AtomicLong lastProgress = new AtomicLong(-1);
        AtomicInteger progressCalls = new AtomicInteger();
        MultiThreadDownloader downloader = newDownloader(10);
        MultiThreadDownloader.Result result = downloader.download(URI.create(url), dir, null, 4,
                new MultiThreadDownloader.Listener() {
                    @Override
                    public void onProgress(long downloadedBytes, long totalBytes) {
                        progressCalls.incrementAndGet();
                        lastProgress.set(downloadedBytes);
                    }
                });

        assertFalse(result.cancelled());
        assertTrue(result.rangeSupported());
        assertEquals(4, result.threadsUsed());
        assertEquals(data.length, result.totalBytes());
        assertEquals(dir.toAbsolutePath().normalize().resolve("file.bin"), result.file());
        assertArrayEquals(data, Files.readAllBytes(result.file()));
        assertFalse(Files.exists(dir.resolve("file.bin.part")));
        assertEquals(MultiThreadDownloader.State.COMPLETED, downloader.getState());
        assertEquals(data.length, downloader.getDownloadedBytes());
        assertEquals(data.length, lastProgress.get());
        assertTrue(progressCalls.get() > 0);
        assertTrue(rangeRequests.get() >= 4, "expected at least 4 range requests, got " + rangeRequests.get());
        assertTrue(totalRequests.get() >= 5, "expected probe plus 4 range requests, got " + totalRequests.get());
        for (String header : rangeHeaders) {
            assertTrue(header.startsWith("bytes="), header);
        }
    }

    /// A server that ignores `Range` is downloaded by a single stream.
    @Test
    void fallsBackToSingleStreamWithoutRangeSupport(@TempDir Path dir) throws Exception {
        byte[] data = makeData(200 * 1024);
        String url = register("/norange.bin", exchange -> serveRange(exchange, data, false));

        MultiThreadDownloader downloader = newDownloader(10);
        MultiThreadDownloader.Result result = downloader.download(URI.create(url), dir, null, 8, null);

        assertFalse(result.cancelled());
        assertFalse(result.rangeSupported());
        assertEquals(1, result.threadsUsed());
        assertEquals(data.length, result.totalBytes());
        assertArrayEquals(data, Files.readAllBytes(result.file()));
        assertFalse(Files.exists(dir.resolve("norange.bin.part")));
        assertEquals(2, totalRequests.get(), "probe + one GET request expected");
    }

    /// Transient server errors are retried until the range completes.
    @Test
    void retriesTransientServerErrors(@TempDir Path dir) throws Exception {
        byte[] data = makeData(128 * 1024);
        AtomicInteger attempts = new AtomicInteger();
        String url = register("/flaky.bin", exchange -> {
            String range = exchange.getRequestHeaders().getFirst("Range");
            if (range != null && !range.equals("bytes=0-0") && attempts.getAndIncrement() < 2) {
                exchange.sendResponseHeaders(503, -1);
                return;
            }
            serveRange(exchange, data, true);
        });

        MultiThreadDownloader downloader = newDownloader(5);
        MultiThreadDownloader.Result result = downloader.download(URI.create(url), dir, null, 2, null);

        assertArrayEquals(data, Files.readAllBytes(result.file()));
        assertEquals(2, result.threadsUsed());
        assertTrue(totalRequests.get() >= 5, "expected 2 failed attempts plus successful retries");
        assertEquals(data.length, downloader.getDownloadedBytes());
    }

    /// The file name comes from `Content-Disposition` and existing files are never overwritten.
    @Test
    void resolvesFileNameFromContentDispositionAndAvoidsOverwrite(@TempDir Path dir) throws Exception {
        byte[] data = makeData(64 * 1024);
        String url = register("/disposition", exchange -> {
            exchange.getResponseHeaders().set("Content-Disposition",
                    "attachment; filename*=UTF-8''%E6%B5%8B%E8%AF%95.bin");
            serveRange(exchange, data, true);
        });

        MultiThreadDownloader.Result first = newDownloader(10).download(URI.create(url), dir, null, 2, null);
        assertEquals("测试.bin", first.file().getFileName().toString());
        assertArrayEquals(data, Files.readAllBytes(first.file()));

        MultiThreadDownloader.Result second = newDownloader(10).download(URI.create(url), dir, null, 2, null);
        assertEquals("测试 (1).bin", second.file().getFileName().toString());
        assertArrayEquals(data, Files.readAllBytes(second.file()));
    }

    /// HTTP redirects are followed and the file name is derived from the original URL.
    @Test
    void followsRedirects(@TempDir Path dir) throws Exception {
        byte[] data = makeData(96 * 1024);
        register("/target.bin", exchange -> serveRange(exchange, data, true));
        String url = register("/redirect", exchange -> {
            exchange.getResponseHeaders().set("Location", "/target.bin");
            exchange.sendResponseHeaders(302, -1);
        });

        MultiThreadDownloader.Result result = newDownloader(10).download(URI.create(url), dir, null, 2, null);

        assertArrayEquals(data, Files.readAllBytes(result.file()));
        assertEquals("redirect", result.file().getFileName().toString());
        assertEquals(data.length, result.totalBytes());
    }

    /// Cancelling stops the workers promptly and removes the temporary file.
    @Test
    void cancelStopsDownloadAndCleansUp(@TempDir Path dir) throws Exception {
        byte[] data = makeData(4 * 1024 * 1024);
        String url = register("/slow.bin", exchange -> {
            String range = exchange.getRequestHeaders().getFirst("Range");
            if (range == null) {
                serveRange(exchange, data, true);
                return;
            }
            long[] bounds = parseRange(range, data.length);
            long start = bounds[0];
            long end = bounds[1];
            int length = (int) (end - start + 1);
            exchange.getResponseHeaders().set("Accept-Ranges", "bytes");
            exchange.getResponseHeaders().set("Content-Range", "bytes " + start + "-" + end + "/" + data.length);
            exchange.sendResponseHeaders(206, length);
            try (OutputStream out = exchange.getResponseBody()) {
                int offset = 0;
                while (offset < length) {
                    int chunk = Math.min(16 * 1024, length - offset);
                    out.write(data, (int) start + offset, chunk);
                    out.flush();
                    offset += chunk;
                    try {
                        Thread.sleep(8);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
            } catch (IOException ignored) {
                // The client closed the connection after cancellation.
            }
        });

        MultiThreadDownloader downloader = newDownloader(10);
        AtomicReference<MultiThreadDownloader.Result> resultRef = new AtomicReference<>();
        AtomicReference<Throwable> errorRef = new AtomicReference<>();
        Thread worker = new Thread(() -> {
            try {
                resultRef.set(downloader.download(URI.create(url), dir, null, 4, null));
            } catch (Throwable t) {
                errorRef.set(t);
            }
        }, "test-download-cancel");
        worker.start();

        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (downloader.getDownloadedBytes() == 0 && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }
        assertTrue(downloader.getDownloadedBytes() > 0, "download should have transferred data before cancellation");

        downloader.cancel();
        worker.join(5000);

        assertFalse(worker.isAlive(), "worker should stop promptly after cancellation");
        assertNull(errorRef.get());
        MultiThreadDownloader.Result result = resultRef.get();
        assertNotNull(result);
        assertTrue(result.cancelled());
        assertNull(result.file());
        assertEquals(MultiThreadDownloader.State.CANCELLED, downloader.getState());
        try (Stream<Path> files = Files.list(dir)) {
            assertEquals(0, files.count(), "partial files must be cleaned up after cancellation");
        }
    }

    /// Input validation: scheme checks, thread clamping and single-use instances.
    @Test
    void validatesSchemeClampsThreadsAndRejectsReuse(@TempDir Path dir) throws Exception {
        MultiThreadDownloader invalid = newDownloader(10);
        assertThrows(IllegalArgumentException.class,
                () -> invalid.download(URI.create("ftp://example.com/file.bin"), dir, null, 4, null));
        assertEquals(MultiThreadDownloader.State.IDLE, invalid.getState());

        byte[] data = makeData(64 * 1024);
        String url = register("/file.bin", exchange -> serveRange(exchange, data, true));

        MultiThreadDownloader downloader = newDownloader(10);
        MultiThreadDownloader.Result result = downloader.download(URI.create(url), dir, null, 0, null);
        assertEquals(1, result.threadsUsed());
        assertArrayEquals(data, Files.readAllBytes(result.file()));

        assertThrows(IllegalStateException.class,
                () -> downloader.download(URI.create(url), dir, null, 1, null));

        MultiThreadDownloader overridden = newDownloader(10);
        MultiThreadDownloader.Result custom = overridden.download(URI.create(url), dir, "custom-name.bin", 2, null);
        assertEquals("custom-name.bin", custom.file().getFileName().toString());
        assertArrayEquals(data, Files.readAllBytes(custom.file()));
    }

    /// File name resolution and sanitization rules.
    @Test
    void resolvesAndSanitizesFileNames() {
        assertEquals("My File.zip",
                MultiThreadDownloader.resolveFileName(URI.create("https://example.com/a/My%20File.zip?x=1#frag"), null));
        assertEquals("report.pdf", MultiThreadDownloader.resolveFileName(URI.create("https://example.com/download"),
                "attachment; filename=\"report.pdf\""));
        assertEquals("plain.txt", MultiThreadDownloader.resolveFileName(URI.create("https://example.com/download"),
                "attachment; filename=plain.txt"));
        assertEquals("测试.bin", MultiThreadDownloader.resolveFileName(URI.create("https://example.com/download"),
                "attachment; filename*=UTF-8''%E6%B5%8B%E8%AF%95.bin"));
        assertEquals("download.bin", MultiThreadDownloader.resolveFileName(URI.create("https://example.com/"), null));
        assertEquals("download.bin", MultiThreadDownloader.resolveFileName(URI.create("https://example.com/dir/"), null));

        assertEquals(".._.._evil_.bin", MultiThreadDownloader.sanitizeFileName("../..\\evil?.bin"));
        assertEquals("a_b_c_.bin", MultiThreadDownloader.sanitizeFileName("a:b*c?.bin  "));
        assertEquals("", MultiThreadDownloader.sanitizeFileName(".."));
        assertEquals("", MultiThreadDownloader.sanitizeFileName("   "));

        assertEquals(12345L, MultiThreadDownloader.parseContentRangeTotal("bytes 0-0/12345"));
        assertEquals(-1L, MultiThreadDownloader.parseContentRangeTotal("bytes 0-0/*"));
        assertEquals(-1L, MultiThreadDownloader.parseContentRangeTotal(null));
        assertEquals(-1L, MultiThreadDownloader.parseContentRangeTotal("garbage"));
    }
}

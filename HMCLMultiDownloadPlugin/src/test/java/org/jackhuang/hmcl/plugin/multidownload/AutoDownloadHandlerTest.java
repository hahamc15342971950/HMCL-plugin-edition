// SPDX-FileCopyrightText: Copyright (C) 2026 The HMCL Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.jackhuang.hmcl.plugin.multidownload;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.jackhuang.hmcl.plugin.api.download.DownloadContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/// Tests [AutoDownloadHandler]: automatic takeover of launcher downloads with fallbacks.
final class AutoDownloadHandlerTest {

    /// Builds deterministic test content.
    private static byte[] payload(int size) {
        byte[] data = new byte[size];
        for (int i = 0; i < size; i++) {
            data[i] = (byte) (i * 31 + i / 256 + 7);
        }
        return data;
    }

    /// Starts a local HTTP server that either honors Range requests or ignores them.
    private static HttpServer startServer(byte[] resource, boolean ranges, int status) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try (exchange) {
                if (status != 200) {
                    exchange.sendResponseHeaders(status, -1);
                    return;
                }
                String range = exchange.getRequestHeaders().getFirst("Range");
                if (ranges && range != null && range.startsWith("bytes=")) {
                    serveRange(exchange, resource, range.substring("bytes=".length()));
                    return;
                }
                exchange.getResponseHeaders().set("Content-Type", "application/octet-stream");
                if (ranges) {
                    exchange.getResponseHeaders().set("Accept-Ranges", "bytes");
                }
                exchange.sendResponseHeaders(200, resource.length);
                exchange.getResponseBody().write(resource);
            }
        });
        server.start();
        return server;
    }

    /// Serves a `start-end` range of the resource with status 206.
    private static void serveRange(HttpExchange exchange, byte[] resource, String rangeSpec) throws IOException {
        int dash = rangeSpec.indexOf('-');
        int start = Integer.parseInt(rangeSpec.substring(0, dash));
        int end = dash + 1 < rangeSpec.length() ? Integer.parseInt(rangeSpec.substring(dash + 1)) : resource.length - 1;
        end = Math.min(end, resource.length - 1);
        if (start < 0 || start > end || start >= resource.length) {
            exchange.getResponseHeaders().set("Content-Range", "bytes */" + resource.length);
            exchange.sendResponseHeaders(416, -1);
            return;
        }
        int length = end - start + 1;
        exchange.getResponseHeaders().set("Accept-Ranges", "bytes");
        exchange.getResponseHeaders().set("Content-Range", "bytes " + start + "-" + end + "/" + resource.length);
        exchange.getResponseHeaders().set("Content-Type", "application/octet-stream");
        exchange.sendResponseHeaders(206, length);
        exchange.getResponseBody().write(resource, start, length);
    }

    /// Counts non-directory leftovers in the temporary root.
    private static long leftoverEntries(Path root) throws IOException {
        if (!Files.exists(root)) {
            return 0;
        }
        try (Stream<Path> list = Files.list(root)) {
            return list.count();
        }
    }

    @Test
    void takesOverRangeServerWithParallelConnections(@TempDir Path tempDir) throws Exception {
        byte[] resource = payload(256 * 1024);
        HttpServer server = startServer(resource, true, 200);
        try {
            AutoDownloadHandler handler = new AutoDownloadHandler(tempDir, new AutoDownloadHandler.Settings(true, 8, 0, 4));
            RecordingContext context = new RecordingContext(url(server) + "/client.jar", "client.jar", resource.length);
            AutoDownloadHandler.AutoRecord record = handler.intercept(context);

            assertNotNull(record);
            assertTrue(record.rangeSupported());
            assertTrue(record.threads() > 1, "expected parallel ranges, got " + record.threads());
            assertEquals("client.jar", record.fileName());
            assertEquals(resource.length, record.bytes());
            assertArrayEquals(resource, context.bytes());
            assertFalse(context.progress.isEmpty());
            assertEquals(0, leftoverEntries(tempDir), "temporary files must be cleaned up");
            assertEquals(1, handler.getOfferedCount());
            assertEquals(1, handler.getTakenOverCount());
            assertTrue(handler.getLastDecision().startsWith("已接管：client.jar"), handler.getLastDecision());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void fallsBackToSingleConnectionWhenRangeUnsupported(@TempDir Path tempDir) throws Exception {
        byte[] resource = payload(200 * 1024);
        HttpServer server = startServer(resource, false, 200);
        try {
            AutoDownloadHandler handler = new AutoDownloadHandler(tempDir, new AutoDownloadHandler.Settings(true, 8, 0, 4));
            RecordingContext context = new RecordingContext(url(server) + "/mod.jar", "mod.jar", resource.length);
            AutoDownloadHandler.AutoRecord record = handler.intercept(context);

            assertNotNull(record);
            assertFalse(record.rangeSupported());
            assertEquals(1, record.threads());
            assertEquals(resource.length, record.bytes());
            assertArrayEquals(resource, context.bytes());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void declinesWhenDisabledOrBelowMinimumSize(@TempDir Path tempDir) throws Exception {
        byte[] resource = payload(100 * 1024);
        HttpServer server = startServer(resource, true, 200);
        try {
            RecordingContext small = new RecordingContext(url(server) + "/small.jar", "small.jar", resource.length);

            List<String> declines = new CopyOnWriteArrayList<>();
            AutoDownloadHandler disabled = new AutoDownloadHandler(tempDir, new AutoDownloadHandler.Settings(false, 8, 0, 4));
            disabled.setDecisionListener(message -> { });
            assertNull(disabled.intercept(small));
            assertEquals(0, small.bytes().length);
            assertEquals(1, disabled.getOfferedCount());
            assertEquals(1, disabled.getDeclinedDisabledCount());
            assertEquals(0, disabled.getTakenOverCount());
            assertTrue(disabled.getLastDecision().contains("small.jar"), disabled.getLastDecision());

            AutoDownloadHandler threshold = new AutoDownloadHandler(tempDir, new AutoDownloadHandler.Settings(true, 8, 1024 * 1024L, 4));
            threshold.setDecisionListener(declines::add);
            assertNull(threshold.intercept(small));
            assertEquals(0, small.bytes().length);
            assertEquals(1, threshold.getDeclinedSmallCount());
            assertEquals(1, declines.size(), "the decision listener must be notified once");
            assertTrue(declines.get(0).startsWith("跳过：small.jar"), declines.get(0));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void declinesCancelledTransfer(@TempDir Path tempDir) throws Exception {
        byte[] resource = payload(64 * 1024);
        HttpServer server = startServer(resource, true, 200);
        try {
            AutoDownloadHandler handler = new AutoDownloadHandler(tempDir, new AutoDownloadHandler.Settings(true, 8, 0, 4));
            RecordingContext context = new RecordingContext(url(server) + "/a.jar", "a.jar", resource.length);
            context.cancelled = true;
            assertNull(handler.intercept(context));
            assertEquals(0, context.bytes().length);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void throwsWithoutWritingWhenServerFails(@TempDir Path tempDir) throws Exception {
        byte[] resource = payload(1024);
        HttpServer server = startServer(resource, true, 404);
        try {
            AutoDownloadHandler handler = new AutoDownloadHandler(tempDir, new AutoDownloadHandler.Settings(true, 8, 0, 4));
            RecordingContext context = new RecordingContext(url(server) + "/missing.jar", "missing.jar", resource.length);
            assertThrows(IOException.class, () -> handler.intercept(context));
            assertEquals(0, context.bytes().length);
            assertEquals(0, leftoverEntries(tempDir));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void defaultThresholdTakesOverModSizedFilesButSkipsTinyOnes(@TempDir Path tempDir) throws Exception {
        byte[] mod = payload(4 * 1024);
        byte[] tiny = payload(400);
        HttpServer modServer = startServer(mod, true, 200);
        HttpServer tinyServer = startServer(tiny, true, 200);
        try {
            AutoDownloadHandler handler = new AutoDownloadHandler(tempDir, new AutoDownloadHandler.Settings(true, 8,
                    AutoDownloadHandler.DEFAULT_MIN_SIZE_KB * 1024L, 4));

            RecordingContext modContext = new RecordingContext(url(modServer) + "/tiny-mod.jar", "tiny-mod.jar", mod.length);
            AutoDownloadHandler.AutoRecord record = handler.intercept(modContext);
            assertNotNull(record, "a 4 KB file must be taken over with the default 1 KB threshold");
            assertArrayEquals(mod, modContext.bytes());

            RecordingContext tinyContext = new RecordingContext(url(tinyServer) + "/icon.png", "icon.png", tiny.length);
            assertNull(handler.intercept(tinyContext), "a 400 B file stays below the default threshold");
            assertEquals(0, tinyContext.bytes().length);
            assertEquals(1, handler.getTakenOverCount());
            assertEquals(1, handler.getDeclinedSmallCount());
            assertEquals(2, handler.getOfferedCount());
        } finally {
            modServer.stop(0);
            tinyServer.stop(0);
        }
    }

    @Test
    void settingsAreClamped() {
        AutoDownloadHandler.Settings settings = new AutoDownloadHandler.Settings(true, 999, -5, 0);
        assertEquals(32, settings.threads());
        assertEquals(0, settings.minSizeBytes());
        assertEquals(1, settings.maxConcurrent());
        assertEquals(1, AutoDownloadHandler.DEFAULT_MIN_SIZE_KB);
    }

    /// Returns the base URL of a local server.
    private static String url(HttpServer server) {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    /// An in-memory [DownloadContext] that records written bytes and progress reports.
    private static final class RecordingContext implements DownloadContext {
        private final String url;
        private final String fileName;
        private final long contentLength;
        private final ByteArrayOutputStream sink = new ByteArrayOutputStream();
        private final List<long[]> progress = new CopyOnWriteArrayList<>();
        private volatile boolean cancelled;

        /// Creates a recording context.
        RecordingContext(String url, String fileName, long contentLength) {
            this.url = url;
            this.fileName = fileName;
            this.contentLength = contentLength;
        }

        @Override
        public String getUrl() {
            return url;
        }

        @Override
        public String getFileName() {
            return fileName;
        }

        @Override
        public long getContentLength() {
            return contentLength;
        }

        @Override
        public synchronized void write(byte[] buffer, int offset, int length) {
            if (cancelled) {
                throw new IllegalStateException("cancelled");
            }
            sink.write(buffer, offset, length);
        }

        @Override
        public void reportProgress(long downloadedBytes, long totalBytes) {
            progress.add(new long[]{downloadedBytes, totalBytes});
        }

        @Override
        public boolean isCancelled() {
            return cancelled;
        }

        /// Returns the written bytes.
        synchronized byte[] bytes() {
            return sink.toByteArray();
        }
    }
}

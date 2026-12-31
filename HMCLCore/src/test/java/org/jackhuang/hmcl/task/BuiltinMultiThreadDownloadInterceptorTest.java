// SPDX-FileCopyrightText: Copyright (C) 2026 The HMCL Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.jackhuang.hmcl.task;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/// Verifies the launcher's built-in multi-threaded download interceptor.
final class BuiltinMultiThreadDownloadInterceptorTest {

    /// Builds deterministic test content.
    private static byte[] payload(int size) {
        byte[] data = new byte[size];
        for (int i = 0; i < size; i++) {
            data[i] = (byte) (i * 17 + i / 128 + 3);
        }
        return data;
    }

    /// Starts a local HTTP server honoring Range requests.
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
                exchange.getResponseHeaders().set("Accept-Ranges", "bytes");
                exchange.sendResponseHeaders(200, resource.length);
                exchange.getResponseBody().write(resource);
            }
        });
        server.start();
        return server;
    }

    /// Serves a `start-end` range with status 206.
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
        exchange.sendResponseHeaders(206, length);
        exchange.getResponseBody().write(resource, start, length);
    }

    /// Records the bytes accepted by a [DownloadInterceptContext] sink.
    private static final class Sink {
        private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        private final List<long[]> progress = new CopyOnWriteArrayList<>();
        private final AtomicBoolean cancelled = new AtomicBoolean();

        DownloadInterceptContext context(String url, String fileName, long length) {
            return new DownloadInterceptContext(url, fileName, length,
                    (buffer, offset, count) -> {
                        if (cancelled.get()) {
                            throw new IOException("cancelled");
                        }
                        bytes.write(buffer, offset, count);
                    },
                    (downloaded, total) -> progress.add(new long[]{downloaded, total}),
                    cancelled::get);
        }

        byte[] toByteArray() {
            return bytes.toByteArray();
        }
    }

    @Test
    void takesOverLauncherDownloadWithParallelRanges(@TempDir Path tempDir) throws Exception {
        byte[] resource = payload(256 * 1024);
        HttpServer server = startServer(resource, true, 200);
        try {
            Path config = tempDir.resolve("builtin-download.properties");
            BuiltinMultiThreadDownloadInterceptor interceptor = new BuiltinMultiThreadDownloadInterceptor(
                    config, tempDir.resolve("tmp"));
            Sink sink = new Sink();
            DownloadInterceptContext context = sink.context(
                    "http://127.0.0.1:" + server.getAddress().getPort() + "/client.jar", "client.jar", resource.length);

            assertTrue(interceptor.intercept(context));
            assertArrayEquals(resource, sink.toByteArray());
            assertEquals(1, interceptor.getOfferedCount());
            assertEquals(1, interceptor.getTakenOverCount());
            assertEquals(resource.length, interceptor.getTakenOverBytes());
            assertEquals(0, interceptor.getFailedCount());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void declinesWhenDisabledOrBelowMinimumSize(@TempDir Path tempDir) throws Exception {
        byte[] resource = payload(32 * 1024);
        HttpServer server = startServer(resource, true, 200);
        try {
            String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/small.jar";

            BuiltinMultiThreadDownloadInterceptor disabled = new BuiltinMultiThreadDownloadInterceptor(
                    null, tempDir.resolve("tmp-disabled"));
            disabled.configure(new BuiltinMultiThreadDownloadInterceptor.Settings(false, 8, 8, 0));
            Sink disabledSink = new Sink();
            assertFalse(disabled.intercept(disabledSink.context(url, "small.jar", resource.length)));
            assertEquals(0, disabledSink.toByteArray().length);
            assertEquals(1, disabled.getDeclinedDisabledCount());

            BuiltinMultiThreadDownloadInterceptor threshold = new BuiltinMultiThreadDownloadInterceptor(
                    null, tempDir.resolve("tmp-threshold"));
            threshold.configure(new BuiltinMultiThreadDownloadInterceptor.Settings(true, 8, 8, 1024));
            Sink thresholdSink = new Sink();
            assertFalse(threshold.intercept(thresholdSink.context(url, "small.jar", resource.length)));
            assertEquals(0, thresholdSink.toByteArray().length);
            assertEquals(1, threshold.getDeclinedSmallCount());
            assertTrue(threshold.getLastDecision().contains("small.jar"), threshold.getLastDecision());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void throwsWithoutWritingWhenServerFails(@TempDir Path tempDir) throws Exception {
        byte[] resource = payload(1024);
        HttpServer server = startServer(resource, true, 404);
        try {
            BuiltinMultiThreadDownloadInterceptor interceptor = new BuiltinMultiThreadDownloadInterceptor(
                    null, tempDir.resolve("tmp"));
            Sink sink = new Sink();
            DownloadInterceptContext context = sink.context(
                    "http://127.0.0.1:" + server.getAddress().getPort() + "/missing.jar", "missing.jar", resource.length);
            assertThrows(Exception.class, () -> interceptor.intercept(context));
            assertEquals(0, sink.toByteArray().length);
            assertEquals(1, interceptor.getFailedCount());
            assertEquals(0, interceptor.getTakenOverCount());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void persistsSettingsToConfigurationFile(@TempDir Path tempDir) {
        Path config = tempDir.resolve("builtin-download.properties");
        BuiltinMultiThreadDownloadInterceptor interceptor = new BuiltinMultiThreadDownloadInterceptor(config, tempDir.resolve("tmp"));
        assertEquals(new BuiltinMultiThreadDownloadInterceptor.Settings(true, 8, 8, 1), interceptor.getSettings());

        interceptor.configure(new BuiltinMultiThreadDownloadInterceptor.Settings(true, 16, 4, 64));
        BuiltinMultiThreadDownloadInterceptor reloaded = new BuiltinMultiThreadDownloadInterceptor(config, tempDir.resolve("tmp"));
        assertEquals(new BuiltinMultiThreadDownloadInterceptor.Settings(true, 16, 4, 64), reloaded.getSettings());
    }

    @Test
    void builtinRunsAfterPluginInterceptors() {
        byte[] served = payload(2048);
        BuiltinMultiThreadDownloadInterceptor builtin = new BuiltinMultiThreadDownloadInterceptor(null, Path.of(System.getProperty("java.io.tmpdir"), "hmcl-test-builtin"));
        DownloadHooks.setBuiltin(builtin);
        try {
            assertTrue(DownloadHooks.hasInterceptors());
            DownloadHooks.Handle handle = DownloadHooks.register("test.plugin", context -> true);
            assertTrue(DownloadHooks.tryIntercept(new Sink().context("http://127.0.0.1:1/x.jar", "x.jar", served.length)));
            assertEquals(0, builtin.getOfferedCount(), "the plugin interceptor must take precedence");
            handle.close();
            assertTrue(DownloadHooks.getBuiltin() == builtin, "clearing plugin hooks must keep the built-in interceptor");
            DownloadHooks.clear();
            assertTrue(DownloadHooks.hasInterceptors());
        } finally {
            DownloadHooks.setBuiltin(null);
        }
        assertFalse(DownloadHooks.hasInterceptors());
    }
}

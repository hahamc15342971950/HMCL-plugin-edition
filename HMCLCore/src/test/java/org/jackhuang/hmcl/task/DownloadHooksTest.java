// SPDX-FileCopyrightText: Copyright (C) 2026 The HMCL Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.jackhuang.hmcl.task;

import com.sun.net.httpserver.HttpServer;
import org.jackhuang.hmcl.util.CacheRepository;
import org.jetbrains.annotations.NotNullByDefault;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/// Verifies download interception hooks and their integration with [FileDownloadTask].
@NotNullByDefault
class DownloadHooksTest {

    /// Removes all hooks after each test so tests stay isolated.
    @AfterEach
    void cleanup() {
        DownloadHooks.clear();
    }

    @Test
    void registeredInterceptorTakesOverDownload(@TempDir Path directory) throws Exception {
        byte[] served = "served-by-server".getBytes(StandardCharsets.UTF_8);
        byte[] fromHook = "plugin-takeover!".getBytes(StandardCharsets.UTF_8);
        HttpServer server = startServer(served);
        try {
            AtomicReference<String> seenUrl = new AtomicReference<>();
            AtomicReference<String> seenName = new AtomicReference<>();
            AtomicReference<Long> seenLength = new AtomicReference<>();
            DownloadHooks.Handle handle = DownloadHooks.register("test.plugin", context -> {
                seenUrl.set(context.getUrl());
                seenName.set(context.getFileName());
                seenLength.set(context.getContentLength());
                context.reportProgress(fromHook.length / 2L, (long) fromHook.length);
                context.write(fromHook, 0, fromHook.length);
                return true;
            });
            try {
                Path target = directory.resolve("client.jar");
                FileDownloadTask task = new FileDownloadTask(url(server, "/client.jar"), target);
                task.setCacheRepository(repository(directory.resolve("cache")));
                task.run();

                assertTrue(Files.exists(target));
                assertEquals("plugin-takeover!", Files.readString(target));
                assertTrue(seenUrl.get().endsWith("/client.jar"));
                assertEquals("client.jar", seenName.get());
                assertEquals((long) served.length, seenLength.get());
            } finally {
                handle.close();
            }
            assertFalse(DownloadHooks.hasInterceptors());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void declaringInterceptorFallsBackToServer(@TempDir Path directory) throws Exception {
        byte[] served = "served-by-server".getBytes(StandardCharsets.UTF_8);
        HttpServer server = startServer(served);
        try {
            DownloadHooks.register("test.declining", context -> false);
            Path target = directory.resolve("mod.jar");
            FileDownloadTask task = new FileDownloadTask(url(server, "/mod.jar"), target);
            task.setCacheRepository(repository(directory.resolve("cache")));
            task.run();

            assertEquals("served-by-server", Files.readString(target));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void failingInterceptorAfterPartialWriteFallsBackToServer(@TempDir Path directory) throws Exception {
        byte[] served = "served-by-server".getBytes(StandardCharsets.UTF_8);
        HttpServer server = startServer(served);
        try {
            var calls = new java.util.concurrent.atomic.AtomicInteger();
            DownloadHooks.register("test.failing", context -> {
                calls.incrementAndGet();
                context.write("partial".getBytes(StandardCharsets.UTF_8), 0, 7);
                throw new IOException("simulated failure");
            });
            Path target = directory.resolve("library.jar");
            FileDownloadTask task = new FileDownloadTask(url(server, "/library.jar"), target);
            task.setCacheRepository(repository(directory.resolve("cache")));
            task.run();

            assertEquals("served-by-server", Files.readString(target));
            assertEquals(1, calls.get());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void interceptorsRunInOrderAndStopWhenOneHandles(@TempDir Path directory) throws Exception {
        byte[] served = "served-by-server".getBytes(StandardCharsets.UTF_8);
        HttpServer server = startServer(served);
        try {
            List<String> calls = new ArrayList<>();
            DownloadHooks.register("test.first", context -> {
                calls.add("first");
                throw new IllegalStateException("broken interceptor");
            });
            DownloadHooks.register("test.second", context -> {
                calls.add("second");
                byte[] bytes = "second-handled!!".getBytes(StandardCharsets.UTF_8);
                context.write(bytes, 0, bytes.length);
                return true;
            });
            DownloadHooks.register("test.third", context -> {
                calls.add("third");
                return true;
            });

            Path target = directory.resolve("asset.bin");
            FileDownloadTask task = new FileDownloadTask(url(server, "/asset.bin"), target);
            task.setCacheRepository(repository(directory.resolve("cache")));
            task.run();

            assertEquals("second-handled!!", Files.readString(target));
            assertEquals(List.of("first", "second"), calls);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void removeAllOnlyRemovesGivenOwner() {
        assertFalse(DownloadHooks.hasInterceptors());
        DownloadHooks.register("plugin.a", context -> false);
        DownloadHooks.register("plugin.b", context -> false);
        assertTrue(DownloadHooks.hasInterceptors());

        DownloadHooks.removeAll("plugin.a");
        assertTrue(DownloadHooks.hasInterceptors());

        DownloadHooks.removeAll("plugin.b");
        assertFalse(DownloadHooks.hasInterceptors());
    }

    /// Starts a local HTTP server serving `body` for every GET request.
    private static HttpServer startServer(byte[] body) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try (exchange) {
                exchange.getResponseHeaders().set("Content-Type", "application/octet-stream");
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        server.start();
        return server;
    }

    /// Builds the URL of a path on the local server.
    private static String url(HttpServer server, String path) {
        return "http://127.0.0.1:" + server.getAddress().getPort() + path;
    }

    /// Creates a cache repository rooted at `directory`.
    private static CacheRepository repository(Path directory) {
        CacheRepository repository = new CacheRepository();
        repository.changeDirectory(directory);
        return repository;
    }
}

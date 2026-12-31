// SPDX-FileCopyrightText: Copyright (C) 2026 The HMCL Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.jackhuang.hmcl.plugin;

import org.jackhuang.hmcl.plugin.api.PluginContext;
import org.jackhuang.hmcl.plugin.api.PluginInfo;
import org.jackhuang.hmcl.plugin.api.PluginLogger;
import org.jackhuang.hmcl.plugin.api.PluginPage;
import org.jackhuang.hmcl.plugin.api.Subscription;
import org.jackhuang.hmcl.plugin.api.download.DownloadContext;
import org.jackhuang.hmcl.plugin.api.download.DownloadInterceptor;
import org.jackhuang.hmcl.task.DownloadHooks;
import org.jackhuang.hmcl.task.DownloadInterceptContext;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;
import java.util.function.Consumer;

import static org.jackhuang.hmcl.util.logging.Logger.LOG;

/// The host implementation of [PluginContext] bound to a single plugin.
@NotNullByDefault
final class PluginContextImpl implements PluginContext {

    /// The owning manager.
    private final PluginManager manager;

    /// The plugin this context belongs to.
    private final LoadedPlugin plugin;

    /// The logger handed to the plugin.
    private final PluginLogger logger;

    /// Creates a context for the given plugin.
    ///
    /// @param manager the owning manager
    /// @param plugin  the plugin this context belongs to
    PluginContextImpl(PluginManager manager, LoadedPlugin plugin) {
        this.manager = manager;
        this.plugin = plugin;
        this.logger = new HostPluginLogger(plugin.getInfo().id());
    }

    /// {@inheritDoc}
    @Override
    public PluginInfo getPluginInfo() {
        return plugin.getInfo();
    }

    /// {@inheritDoc}
    @Override
    public Path getDataDirectory() {
        Path directory = manager.getPluginsDirectory().resolve("data").resolve(plugin.getInfo().id());
        try {
            Files.createDirectories(directory);
        } catch (IOException e) {
            LOG.warning("[Plugin:" + plugin.getInfo().id() + "] Failed to create data directory " + directory, e);
        }
        return directory;
    }

    /// {@inheritDoc}
    @Override
    public PluginLogger getLogger() {
        return logger;
    }

    /// {@inheritDoc}
    @Override
    public void registerPage(PluginPage page) {
        Objects.requireNonNull(page, "page");
        manager.registerPage(plugin.getInfo().id(), page);
    }

    /// {@inheritDoc}
    @Override
    public Subscription registerDownloadInterceptor(DownloadInterceptor interceptor) {
        Objects.requireNonNull(interceptor, "interceptor");
        String pluginId = plugin.getInfo().id();
        DownloadHooks.Handle handle = DownloadHooks.register(pluginId, coreContext -> {
            // The registration survives disabling and re-enabling of the same plugin instance,
            // so activation is checked on every invocation.
            if (!manager.isEnabled(pluginId)) {
                return false;
            }
            return interceptor.intercept(new ApiDownloadContext(coreContext));
        });
        return handle::close;
    }

    /// {@inheritDoc}
    @Override
    public <E> Subscription subscribe(Class<E> eventType, Consumer<? super E> listener) {
        Objects.requireNonNull(eventType, "eventType");
        Objects.requireNonNull(listener, "listener");
        return manager.subscribe(plugin.getInfo().id(), eventType, listener);
    }

    /// {@inheritDoc}
    @Override
    public void runOnUiThread(Runnable action) {
        Objects.requireNonNull(action, "action");
        manager.runOnUiThread(action);
    }

    /// Adapts the launcher's download interception context to the public plugin API.
    @NotNullByDefault
    private static final class ApiDownloadContext implements DownloadContext {

        /// The launcher-side context.
        private final DownloadInterceptContext delegate;

        /// Creates an adapter for the given launcher context.
        ///
        /// @param delegate the launcher-side context
        ApiDownloadContext(DownloadInterceptContext delegate) {
            this.delegate = delegate;
        }

        /// {@inheritDoc}
        @Override
        public String getUrl() {
            return delegate.getUrl();
        }

        /// {@inheritDoc}
        @Override
        public @Nullable String getFileName() {
            return delegate.getFileName();
        }

        /// {@inheritDoc}
        @Override
        public long getContentLength() {
            return delegate.getContentLength();
        }

        /// {@inheritDoc}
        @Override
        public void write(byte[] buffer, int offset, int length) throws IOException {
            delegate.write(buffer, offset, length);
            delegate.reportProgress(delegate.getWritten(), delegate.getContentLength());
        }

        /// {@inheritDoc}
        @Override
        public void reportProgress(long downloadedBytes, long totalBytes) {
            long safeTotal = totalBytes > 0 ? totalBytes : delegate.getContentLength();
            delegate.reportProgress(downloadedBytes, safeTotal);
        }

        /// {@inheritDoc}
        @Override
        public boolean isCancelled() {
            return delegate.isCancelled();
        }
    }

    /// A logger that prefixes messages with the plugin id and writes to the launcher log.
    @NotNullByDefault
    private static final class HostPluginLogger implements PluginLogger {

        /// The prefix prepended to every message.
        private final String prefix;

        /// Creates a logger for the given plugin id.
        ///
        /// @param pluginId the plugin id
        HostPluginLogger(String pluginId) {
            this.prefix = "[Plugin:" + pluginId + "] ";
        }

        /// {@inheritDoc}
        @Override
        public void info(String message) {
            LOG.info(prefix + message);
        }

        /// {@inheritDoc}
        @Override
        public void warn(String message) {
            LOG.warning(prefix + message);
        }

        /// {@inheritDoc}
        @Override
        public void warn(String message, Throwable error) {
            LOG.warning(prefix + message, error);
        }

        /// {@inheritDoc}
        @Override
        public void error(String message) {
            LOG.error(prefix + message);
        }

        /// {@inheritDoc}
        @Override
        public void error(String message, Throwable error) {
            LOG.error(prefix + message, error);
        }
    }
}

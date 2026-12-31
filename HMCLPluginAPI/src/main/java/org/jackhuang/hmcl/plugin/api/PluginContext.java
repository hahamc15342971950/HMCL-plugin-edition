// SPDX-FileCopyrightText: Copyright (C) 2026 The HMCL Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.jackhuang.hmcl.plugin.api;

import org.jackhuang.hmcl.plugin.api.download.DownloadInterceptor;
import org.jetbrains.annotations.NotNullByDefault;

import java.nio.file.Path;
import java.util.function.Consumer;

/// Host services and registration points provided to a single plugin.
///
/// An instance of this interface is created by the launcher and passed to
/// [HmclPlugin#onLoad(PluginContext)]. Every registration made through this context is owned by
/// the plugin: when the plugin is disabled, its pages and listeners become inactive automatically
/// and become active again if the plugin is re-enabled.
@NotNullByDefault
public interface PluginContext {

    /// Returns the metadata of this plugin.
    ///
    /// @return the immutable plugin information
    PluginInfo getPluginInfo();

    /// Returns the private data directory of this plugin.
    ///
    /// The directory is created on first access and is intended for configuration and user data.
    /// Its location is `plugins/data/<plugin id>` under the HMCL local home.
    ///
    /// @return the plugin data directory
    Path getDataDirectory();

    /// Returns the logger of this plugin.
    ///
    /// Messages are written to the HMCL log with a plugin-specific prefix.
    ///
    /// @return the plugin logger
    PluginLogger getLogger();

    /// Registers a page shown in the launcher sidebar and navigator.
    ///
    /// The page appears under the plugin category of the main sidebar while this plugin is active.
    /// Page ids must be unique within a plugin; registering the same id twice is rejected.
    ///
    /// @param page the page description
    /// @throws IllegalArgumentException if the page id was already registered by this plugin
    void registerPage(PluginPage page);

    /// Registers an interceptor that may take over HTTP file downloads initiated by the launcher.
    ///
    /// The interceptor is offered every HTTP(S) file the launcher downloads — game files, libraries,
    /// assets, Java runtimes, mods, modpacks and manual downloads — right after the final response
    /// headers have been received and before the body is read. Return `true` after writing every
    /// byte to [org.jackhuang.hmcl.plugin.api.download.DownloadContext#write] to take over the
    /// transfer, or `false` to let the launcher (or a later interceptor) download the file.
    /// Checksums, caching and placing the file at its destination are still handled by the launcher.
    ///
    /// The interceptor is invoked on the download worker thread while the plugin is enabled and
    /// stops being invoked while the plugin is disabled. It is removed automatically when the
    /// plugin is unloaded.
    ///
    /// @param interceptor the download interceptor
    /// @return a subscription which removes the interceptor when closed
    Subscription registerDownloadInterceptor(DownloadInterceptor interceptor);

    /// Subscribes to launcher events.
    ///
    /// The listener is invoked whenever an event instance is assignable to `eventType` while this
    /// plugin is active. Events may be delivered on the JavaFX application thread or on a
    /// background thread, so listeners that touch UI state must switch to the UI thread with
    /// [#runOnUiThread(Runnable)].
    ///
    /// @param eventType the event class to listen for, for example [org.jackhuang.hmcl.plugin.api.event.GameLaunchEvent]
    /// @param listener  the listener invoked with each matching event
    /// @param <E>       the event type
    /// @return a subscription which removes the listener when closed
    <E> Subscription subscribe(Class<E> eventType, Consumer<? super E> listener);

    /// Executes an action on the JavaFX application thread.
    ///
    /// If called on the UI thread the action runs immediately. If the JavaFX toolkit has not been
    /// started yet, the action is queued and executed once the launcher UI is ready.
    ///
    /// @param action the action to run on the UI thread
    void runOnUiThread(Runnable action);
}

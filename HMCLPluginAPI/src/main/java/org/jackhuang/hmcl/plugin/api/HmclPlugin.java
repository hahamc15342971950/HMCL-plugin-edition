// SPDX-FileCopyrightText: Copyright (C) 2026 The HMCL Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.jackhuang.hmcl.plugin.api;

import org.jetbrains.annotations.NotNullByDefault;

/// The entry point of an HMCL plugin.
///
/// A plugin is a JAR file placed in the `plugins` directory under the HMCL local home.
/// The JAR must contain a `hmcl-plugin.json` descriptor at its root whose `entry` field names
/// a concrete class implementing this interface with a public no-argument constructor.
///
/// Lifecycle:
/// 1. [#onLoad(PluginContext)] is called once after the plugin class is instantiated.
///    Plugins normally register pages and event listeners here.
/// 2. [#onEnable()] is called after [#onLoad(PluginContext)] succeeds, and again whenever a
///    previously disabled plugin is re-enabled.
/// 3. [#onDisable()] is called when the plugin is disabled by the user or when the launcher stops.
///
/// Exceptions thrown by lifecycle methods are caught by the launcher and reported in the
/// plugin management page; a failing plugin never prevents the launcher from starting.
@NotNullByDefault
public interface HmclPlugin {

    /// Called once when the plugin is loaded.
    ///
    /// Registrations made through [context] stay attached to the plugin for its whole lifetime,
    /// so they only need to be performed here once.
    ///
    /// @param context the host-provided context for this plugin
    /// @throws Exception if the plugin fails to initialize; the plugin is marked as failed
    default void onLoad(PluginContext context) throws Exception {
    }

    /// Called when the plugin becomes active.
    ///
    /// This method may be called more than once if the user disables and re-enables the plugin.
    ///
    /// @throws Exception if enabling fails; the plugin is marked as failed
    default void onEnable() throws Exception {
    }

    /// Called when the plugin is disabled or the launcher is shutting down.
    ///
    /// Plugins should release external resources here. The launcher ignores registrations made
    /// through [PluginContext] while the plugin is inactive, so they need not be removed manually.
    ///
    /// @throws Exception if cleanup fails; the exception is logged and ignored
    default void onDisable() throws Exception {
    }
}

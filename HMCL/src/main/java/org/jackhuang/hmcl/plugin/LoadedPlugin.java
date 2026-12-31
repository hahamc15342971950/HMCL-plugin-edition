// SPDX-FileCopyrightText: Copyright (C) 2026 The HMCL Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.jackhuang.hmcl.plugin;

import org.jackhuang.hmcl.plugin.api.HmclPlugin;
import org.jackhuang.hmcl.plugin.api.PluginInfo;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/// The runtime record of one discovered plugin JAR.
///
/// Instances are created and mutated only by [PluginManager]; other classes read the public
/// accessors, for example to render the plugin management page.
@NotNullByDefault
public final class LoadedPlugin {

    /// The lifecycle state of a plugin.
    public enum State {
        /// The plugin class is instantiated and `onLoad` has run, but the plugin is not active yet.
        LOADED,
        /// The plugin is active: its pages and listeners are exposed by the launcher.
        ENABLED,
        /// The plugin is disabled by the user; its class is kept loaded if it was loaded before.
        DISABLED,
        /// The plugin could not be discovered, validated or initialized.
        FAILED
    }

    /// The immutable metadata of the plugin.
    private final PluginInfo info;

    /// The raw descriptor used to initialize the plugin later.
    private final PluginDescriptor descriptor;

    /// The minimum launcher version declared by the plugin, or `null`.
    private final @Nullable String minLauncherVersion;

    /// The ids of plugins this plugin depends on.
    private final List<String> dependencies;

    /// The current lifecycle state; written by [PluginManager], readable from any thread.
    private volatile State state = State.LOADED;

    /// The reason why the plugin failed, or `null` when no failure occurred.
    private volatile @Nullable String errorMessage;

    /// The class loader of the plugin once initialized, or `null` when not loaded yet.
    private volatile @Nullable PluginClassLoader classLoader;

    /// The plugin instance once initialized, or `null` when not loaded yet.
    private volatile @Nullable HmclPlugin instance;

    /// The context handed to the plugin, or `null` when not loaded yet.
    private volatile @Nullable PluginContextImpl context;

    /// Creates a plugin record that has not been initialized yet.
    ///
    /// @param info               the normalized metadata
    /// @param descriptor         the raw descriptor used for later initialization
    /// @param minLauncherVersion the declared minimum launcher version, or `null`
    /// @param dependencies       the declared dependency ids
    LoadedPlugin(PluginInfo info, PluginDescriptor descriptor, @Nullable String minLauncherVersion, List<String> dependencies) {
        this.info = info;
        this.descriptor = descriptor;
        this.minLauncherVersion = minLauncherVersion;
        this.dependencies = List.copyOf(dependencies);
    }

    /// Creates a record for a JAR that failed before it could be initialized.
    ///
    /// @param info         the minimal metadata describing the failed source
    /// @param errorMessage the human-readable failure reason
    /// @return a plugin record in the [State#FAILED] state
    static LoadedPlugin failed(PluginInfo info, String errorMessage) {
        PluginDescriptor empty = new PluginDescriptor();
        LoadedPlugin plugin = new LoadedPlugin(info, empty, null, List.of());
        plugin.state = State.FAILED;
        plugin.errorMessage = errorMessage;
        return plugin;
    }

    /// Returns the plugin metadata.
    ///
    /// @return the plugin metadata
    public PluginInfo getInfo() {
        return info;
    }

    /// Returns the minimum launcher version declared by the plugin.
    ///
    /// @return the minimum launcher version, or `null` when the plugin accepts any version
    public @Nullable String getMinLauncherVersion() {
        return minLauncherVersion;
    }

    /// Returns the ids of plugins this plugin depends on.
    ///
    /// @return an immutable list of dependency ids
    public List<String> getDependencies() {
        return dependencies;
    }

    /// Returns the current lifecycle state.
    ///
    /// @return the state
    public State getState() {
        return state;
    }

    /// Returns whether the plugin is active.
    ///
    /// @return whether the state is [State#ENABLED]
    public boolean isEnabled() {
        return state == State.ENABLED;
    }

    /// Returns whether the plugin failed to load.
    ///
    /// @return whether the state is [State#FAILED]
    public boolean isFailed() {
        return state == State.FAILED;
    }

    /// Returns the failure reason when the plugin failed.
    ///
    /// @return the failure message, or `null` when no failure occurred
    public @Nullable String getErrorMessage() {
        return errorMessage;
    }

    /// Returns the raw descriptor used to initialize the plugin.
    ///
    /// @return the descriptor
    PluginDescriptor getDescriptor() {
        return descriptor;
    }

    /// Returns the class loader of the plugin, or `null` when not loaded yet.
    ///
    /// @return the class loader, or `null`
    @Nullable PluginClassLoader getClassLoader() {
        return classLoader;
    }

    /// Returns the plugin instance, or `null` when not loaded yet.
    ///
    /// @return the plugin instance, or `null`
    @Nullable HmclPlugin getInstance() {
        return instance;
    }

    /// Returns the plugin context, or `null` when not loaded yet.
    ///
    /// @return the context, or `null`
    @Nullable PluginContextImpl getContext() {
        return context;
    }

    /// Stores the initialized runtime parts of the plugin.
    ///
    /// @param classLoader the class loader that loaded the plugin
    /// @param instance    the plugin instance
    /// @param context     the plugin context
    void attach(PluginClassLoader classLoader, HmclPlugin instance, PluginContextImpl context) {
        this.classLoader = classLoader;
        this.instance = instance;
        this.context = context;
    }

    /// Clears the initialized runtime parts of the plugin after it was unloaded or failed.
    void clearRuntime() {
        this.classLoader = null;
        this.instance = null;
        this.context = null;
    }

    /// Updates the lifecycle state.
    ///
    /// @param state the new state
    void setState(State state) {
        this.state = state;
    }

    /// Records a failure and stores the failure message.
    ///
    /// @param message the human-readable failure reason
    void fail(String message) {
        this.state = State.FAILED;
        this.errorMessage = message;
    }

    /// Clears a previous failure message.
    void clearError() {
        this.errorMessage = null;
    }
}

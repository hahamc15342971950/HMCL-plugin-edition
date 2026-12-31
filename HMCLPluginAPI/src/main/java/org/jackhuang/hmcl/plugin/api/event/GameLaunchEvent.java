// SPDX-FileCopyrightText: Copyright (C) 2026 The HMCL Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.jackhuang.hmcl.plugin.api.event;

import org.jackhuang.hmcl.game.GameInstanceID;
import org.jackhuang.hmcl.game.LaunchOptions;
import org.jetbrains.annotations.NotNullByDefault;

import java.nio.file.Path;
import java.util.Map;

/// Fired after the launcher has assembled the launch options of a game instance and before the
/// game process is started.
///
/// Plugins may inspect and modify the launch options through this event, for example to append a
/// JVM argument, add a Java agent or inject an environment variable. Listeners are invoked in
/// registration order on a background task thread; exceptions thrown by listeners are logged and
/// do not abort the launch.
@NotNullByDefault
public final class GameLaunchEvent {

    /// The id of the game instance being launched.
    private final GameInstanceID instanceId;

    /// The game directory of the selected repository.
    private final Path gameDirectory;

    /// The mutable launch options builder owned by the launcher.
    private final LaunchOptions.Builder options;

    /// Creates a launch event.
    ///
    /// @param instanceId    the id of the game instance being launched
    /// @param gameDirectory the game directory of the selected repository
    /// @param options       the launch options builder that is about to be turned into launch options
    public GameLaunchEvent(GameInstanceID instanceId, Path gameDirectory, LaunchOptions.Builder options) {
        this.instanceId = instanceId;
        this.gameDirectory = gameDirectory;
        this.options = options;
    }

    /// Returns the id of the game instance being launched.
    ///
    /// @return the instance id
    public GameInstanceID getInstanceId() {
        return instanceId;
    }

    /// Returns the game directory of the selected repository.
    ///
    /// @return the game directory
    public Path getGameDirectory() {
        return gameDirectory;
    }

    /// Returns the mutable launch options builder.
    ///
    /// Prefer the convenience methods of this event where possible.
    ///
    /// @return the launch options builder
    public LaunchOptions.Builder getOptions() {
        return options;
    }

    /// Appends an argument passed to the game (after the game's own arguments).
    ///
    /// @param argument the argument to append
    public void addGameArgument(String argument) {
        options.getGameArguments().add(argument);
    }

    /// Appends a JVM argument passed to the Java process.
    ///
    /// @param argument the JVM argument to append
    public void addJvmArgument(String argument) {
        options.getJavaArguments().add(argument);
    }

    /// Adds a Java agent, given as `-javaagent` value (path or `path=options`).
    ///
    /// @param agent the agent specification
    public void addJavaAgent(String agent) {
        options.getJavaAgents().add(agent);
    }

    /// Returns the mutable environment-variable map used for the game process.
    ///
    /// @return the mutable environment-variable map
    public Map<String, String> getEnvironmentVariables() {
        return options.getEnvironmentVariables();
    }
}

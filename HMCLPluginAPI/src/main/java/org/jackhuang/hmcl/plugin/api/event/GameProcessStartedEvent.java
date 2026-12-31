// SPDX-FileCopyrightText: Copyright (C) 2026 The HMCL Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.jackhuang.hmcl.plugin.api.event;

import org.jackhuang.hmcl.game.GameInstanceID;
import org.jetbrains.annotations.NotNullByDefault;

import java.nio.file.Path;

/// Fired after a game process has been started successfully.
///
/// Listeners may be invoked on a background task thread; use
/// [org.jackhuang.hmcl.plugin.api.PluginContext#runOnUiThread(Runnable)] before touching UI state.
@NotNullByDefault
public final class GameProcessStartedEvent {

    /// The id of the launched game instance.
    private final GameInstanceID instanceId;

    /// The operating-system process id of the game process.
    private final long processId;

    /// The game directory of the selected repository.
    private final Path gameDirectory;

    /// Creates a process-started event.
    ///
    /// @param instanceId    the id of the launched game instance
    /// @param processId     the process id of the game process
    /// @param gameDirectory the game directory of the selected repository
    public GameProcessStartedEvent(GameInstanceID instanceId, long processId, Path gameDirectory) {
        this.instanceId = instanceId;
        this.processId = processId;
        this.gameDirectory = gameDirectory;
    }

    /// Returns the id of the launched game instance.
    ///
    /// @return the instance id
    public GameInstanceID getInstanceId() {
        return instanceId;
    }

    /// Returns the process id of the game process.
    ///
    /// @return the process id
    public long getProcessId() {
        return processId;
    }

    /// Returns the game directory of the selected repository.
    ///
    /// @return the game directory
    public Path getGameDirectory() {
        return gameDirectory;
    }
}

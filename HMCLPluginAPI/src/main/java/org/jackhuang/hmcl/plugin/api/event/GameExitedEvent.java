// SPDX-FileCopyrightText: Copyright (C) 2026 The HMCL Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.jackhuang.hmcl.plugin.api.event;

import org.jackhuang.hmcl.game.GameInstanceID;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;

/// Fired when a launched game process exits.
///
/// Listeners may be invoked on a background thread; use
/// [org.jackhuang.hmcl.plugin.api.PluginContext#runOnUiThread(Runnable)] before touching UI state.
@NotNullByDefault
public final class GameExitedEvent {

    /// The id of the game instance that exited.
    private final GameInstanceID instanceId;

    /// The process exit code.
    private final int exitCode;

    /// The exit category reported by the launcher's process listener.
    private final String exitType;

    /// Creates a game-exited event.
    ///
    /// @param instanceId the id of the game instance that exited
    /// @param exitCode   the process exit code
    /// @param exitType   the exit category name, such as `NORMAL`, `APPLICATION_ERROR` or `JVM_ERROR`
    public GameExitedEvent(GameInstanceID instanceId, int exitCode, @Nullable String exitType) {
        this.instanceId = instanceId;
        this.exitCode = exitCode;
        this.exitType = exitType != null ? exitType : "UNKNOWN";
    }

    /// Returns the id of the game instance that exited.
    ///
    /// @return the instance id
    public GameInstanceID getInstanceId() {
        return instanceId;
    }

    /// Returns the process exit code.
    ///
    /// @return the exit code
    public int getExitCode() {
        return exitCode;
    }

    /// Returns the exit category name.
    ///
    /// @return the exit category name, never `null`
    public String getExitType() {
        return exitType;
    }
}

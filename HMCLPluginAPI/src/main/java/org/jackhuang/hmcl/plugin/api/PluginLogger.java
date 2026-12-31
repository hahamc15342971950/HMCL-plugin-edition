// SPDX-FileCopyrightText: Copyright (C) 2026 The HMCL Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.jackhuang.hmcl.plugin.api;

import org.jetbrains.annotations.NotNullByDefault;

/// A minimal logger that writes plugin messages into the launcher log.
///
/// Each message is prefixed with the plugin id so messages from different plugins can be
/// told apart in the launcher log file.
@NotNullByDefault
public interface PluginLogger {

    /// Logs an informational message.
    ///
    /// @param message the message text
    void info(String message);

    /// Logs a warning without an exception.
    ///
    /// @param message the message text
    void warn(String message);

    /// Logs a warning together with an exception.
    ///
    /// @param message the message text
    /// @param error   the related exception
    void warn(String message, Throwable error);

    /// Logs an error without an exception.
    ///
    /// @param message the message text
    void error(String message);

    /// Logs an error together with an exception.
    ///
    /// @param message the message text
    /// @param error   the related exception
    void error(String message, Throwable error);
}

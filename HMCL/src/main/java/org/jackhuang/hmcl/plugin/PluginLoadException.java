// SPDX-FileCopyrightText: Copyright (C) 2026 The HMCL Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.jackhuang.hmcl.plugin;

import org.jetbrains.annotations.NotNullByDefault;

/// Signals that a plugin descriptor, class or lifecycle method is invalid.
@NotNullByDefault
final class PluginLoadException extends Exception {

    /// Serialization version.
    private static final long serialVersionUID = 1L;

    /// Creates an exception with a human-readable message.
    ///
    /// @param message the detail message
    PluginLoadException(String message) {
        super(message);
    }

    /// Creates an exception with a message and a cause.
    ///
    /// @param message the detail message
    /// @param cause   the underlying cause
    PluginLoadException(String message, Throwable cause) {
        super(message, cause);
    }
}

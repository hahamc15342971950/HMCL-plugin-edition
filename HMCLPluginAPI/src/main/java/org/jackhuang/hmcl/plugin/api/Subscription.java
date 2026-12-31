// SPDX-FileCopyrightText: Copyright (C) 2026 The HMCL Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.jackhuang.hmcl.plugin.api;

import org.jetbrains.annotations.NotNullByDefault;

/// A handle that cancels a registration when closed.
///
/// Closing a subscription more than once has no additional effect.
@NotNullByDefault
@FunctionalInterface
public interface Subscription extends AutoCloseable {

    /// Cancels the registration.
    @Override
    void close();
}

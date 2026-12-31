// SPDX-FileCopyrightText: Copyright (C) 2026 The HMCL Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.jackhuang.hmcl.plugin.api.event;

import org.jetbrains.annotations.NotNullByDefault;

/// Fired when the launcher is about to stop, before plugins are disabled.
///
/// Listeners are invoked on the JavaFX application thread when the normal shutdown path runs.
/// After this event, [org.jackhuang.hmcl.plugin.api.HmclPlugin#onDisable()] is called for every
/// active plugin.
@NotNullByDefault
public final class ApplicationStoppingEvent {

    /// Creates an application-stopping event.
    public ApplicationStoppingEvent() {
    }
}

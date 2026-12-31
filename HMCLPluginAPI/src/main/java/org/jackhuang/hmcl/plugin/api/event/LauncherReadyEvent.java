// SPDX-FileCopyrightText: Copyright (C) 2026 The HMCL Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.jackhuang.hmcl.plugin.api.event;

import org.jetbrains.annotations.NotNullByDefault;

/// Fired on the JavaFX application thread after the main window and navigation have been
/// initialized and plugin pages are reachable from the sidebar.
///
/// Plugins that need UI-thread initialization (for example starting a timer that updates a page)
/// can subscribe to this event.
@NotNullByDefault
public final class LauncherReadyEvent {

    /// Creates a launcher-ready event.
    public LauncherReadyEvent() {
    }
}

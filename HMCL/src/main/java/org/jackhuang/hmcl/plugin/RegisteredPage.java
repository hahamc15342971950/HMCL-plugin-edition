// SPDX-FileCopyrightText: Copyright (C) 2026 The HMCL Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.jackhuang.hmcl.plugin;

import org.jackhuang.hmcl.plugin.api.PluginPage;
import org.jetbrains.annotations.NotNullByDefault;

/// A plugin page together with the id of the plugin that registered it.
///
/// @param pluginId the id of the owning plugin
/// @param page     the page description
@NotNullByDefault
public record RegisteredPage(String pluginId, PluginPage page) {
}

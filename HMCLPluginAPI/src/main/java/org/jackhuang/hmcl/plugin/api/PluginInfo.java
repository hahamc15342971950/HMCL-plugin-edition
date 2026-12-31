// SPDX-FileCopyrightText: Copyright (C) 2026 The HMCL Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.jackhuang.hmcl.plugin.api;

import org.jetbrains.annotations.NotNullByDefault;

import java.nio.file.Path;

/// Immutable metadata of a loaded plugin, read from its `hmcl-plugin.json` descriptor.
///
/// @param id          the unique plugin id, matching `[a-z0-9][a-z0-9_.-]*`
/// @param name        the display name
/// @param version     the plugin version string
/// @param author      the author, or an empty string when omitted
/// @param description the human-readable description, or an empty string when omitted
/// @param source      the JAR file the plugin was loaded from
@NotNullByDefault
public record PluginInfo(String id, String name, String version, String author, String description, Path source) {

    /// Creates plugin metadata, replacing null optional fields with empty strings.
    public PluginInfo {
        if (author == null) {
            author = "";
        }
        if (description == null) {
            description = "";
        }
    }
}

// SPDX-FileCopyrightText: Copyright (C) 2026 The HMCL Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.jackhuang.hmcl.plugin;

import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/// The raw Gson-mapped form of a `hmcl-plugin.json` descriptor.
///
/// Fields are nullable because the file is supplied by third parties; [PluginManager] validates
/// and normalizes them before use.
@NotNullByDefault
final class PluginDescriptor {

    /// The unique plugin id.
    @Nullable String id;

    /// The display name.
    @Nullable String name;

    /// The plugin version.
    @Nullable String version;

    /// The author.
    @Nullable String author;

    /// The description.
    @Nullable String description;

    /// The fully qualified name of the [org.jackhuang.hmcl.plugin.api.HmclPlugin] implementation.
    @Nullable String entry;

    /// The minimum launcher version required by this plugin, or `null` for any version.
    @Nullable String minLauncherVersion;

    /// The ids of plugins that must be loaded before this plugin, or `null` for none.
    @Nullable List<String> dependencies;

    /// Returns the dependency ids as an immutable non-null list.
    ///
    /// @return the dependency ids
    List<String> dependencyIds() {
        if (dependencies == null) {
            return List.of();
        }
        List<String> result = new ArrayList<>();
        for (String dependency : dependencies) {
            if (dependency != null && !dependency.isBlank()) {
                result.add(dependency.trim());
            }
        }
        return List.copyOf(result);
    }
}

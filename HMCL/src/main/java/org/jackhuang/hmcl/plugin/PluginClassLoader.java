// SPDX-FileCopyrightText: Copyright (C) 2026 The HMCL Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.jackhuang.hmcl.plugin;

import org.jetbrains.annotations.NotNullByDefault;

import java.net.MalformedURLException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;

/// The isolated class loader of one plugin JAR.
///
/// Classes are resolved parent-first: launcher classes, the plugin API, JavaFX and bundled
/// libraries come from the launcher, while classes unique to the plugin JAR are loaded from it.
/// This guarantees that API types have a single identity across the launcher and all plugins.
@NotNullByDefault
final class PluginClassLoader extends URLClassLoader {

    /// Creates a class loader for the given plugin JAR.
    ///
    /// @param jar the plugin JAR file
    /// @throws MalformedURLException if the JAR path cannot be converted to a URL
    PluginClassLoader(Path jar) throws MalformedURLException {
        super(new URL[]{jar.toUri().toURL()}, PluginManager.class.getClassLoader());
    }

    /// Returns a short description naming the JAR this loader belongs to.
    @Override
    public String toString() {
        URL[] urls = getURLs();
        return urls.length > 0 ? "PluginClassLoader[" + urls[0] + "]" : "PluginClassLoader[]";
    }
}

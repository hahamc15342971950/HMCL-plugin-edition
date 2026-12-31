// SPDX-FileCopyrightText: Copyright (C) 2026 The HMCL Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.jackhuang.hmcl.plugin.api;

import javafx.scene.layout.Region;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;
import java.util.function.Supplier;

/// Describes a page contributed by a plugin to the launcher UI.
///
/// The page is listed in the plugin category of the main sidebar. When the user opens it, the
/// launcher calls the content factory on the JavaFX application thread. The returned region is
/// displayed inside the navigator; if it is not already a [ScrollPane], the launcher wraps it in
/// a vertically scrolling, width-fitted scroll pane and applies standard page padding.
///
/// Example:
/// ```java
/// context.registerPage(PluginPage.builder("home", "Example", () -> {
///     Label label = new Label("Hello from plugin");
///     return label;
/// }).icon("EXTENSION").build());
/// ```
@NotNullByDefault
public final class PluginPage {

    /// The page id, unique within the owning plugin.
    private final String id;

    /// The title shown in the sidebar and the title bar.
    private final String title;

    /// The optional name of a built-in HMCL icon (an `SVG` enum constant such as `"EXTENSION"`).
    private final @Nullable String icon;

    /// The factory creating the page content; invoked lazily on the JavaFX application thread.
    private final Supplier<? extends Region> contentFactory;

    /// The sort order among pages of the same plugin; pages with smaller values come first.
    private final int order;

    /// Creates a page description from the given builder.
    private PluginPage(Builder builder) {
        this.id = builder.id;
        this.title = builder.title;
        this.icon = builder.icon;
        this.contentFactory = builder.contentFactory;
        this.order = builder.order;
    }

    /// Returns the page id.
    ///
    /// @return the page id
    public String getId() {
        return id;
    }

    /// Returns the page title.
    ///
    /// @return the page title
    public String getTitle() {
        return title;
    }

    /// Returns the optional icon name.
    ///
    /// @return the icon name, or `null` when no icon was specified
    public @Nullable String getIcon() {
        return icon;
    }

    /// Returns the sort order among pages of the same plugin.
    ///
    /// @return the sort order
    public int getOrder() {
        return order;
    }

    /// Creates the page content.
    ///
    /// Must be called on the JavaFX application thread.
    ///
    /// @return the page content region
    public Region createContent() {
        return Objects.requireNonNull(contentFactory.get(), "Plugin page content factory returned null");
    }

    /// Creates a builder for a plugin page.
    ///
    /// @param id             the page id, unique within the plugin
    /// @param title          the page title shown in the sidebar and title bar
    /// @param contentFactory the factory creating the page content on the JavaFX thread
    /// @return a new builder
    public static Builder builder(String id, String title, Supplier<? extends Region> contentFactory) {
        return new Builder(id, title, contentFactory);
    }

    /// A mutable builder for [PluginPage].
    @NotNullByDefault
    public static final class Builder {
        /// The page id.
        private final String id;
        /// The page title.
        private final String title;
        /// The content factory.
        private final Supplier<? extends Region> contentFactory;
        /// The optional icon name.
        private @Nullable String icon;
        /// The sort order.
        private int order;

        /// Creates a builder.
        private Builder(String id, String title, Supplier<? extends Region> contentFactory) {
            this.id = Objects.requireNonNull(id, "id").trim();
            this.title = Objects.requireNonNull(title, "title").trim();
            this.contentFactory = Objects.requireNonNull(contentFactory, "contentFactory");
        }

        /// Sets the icon name.
        ///
        /// @param icon an `SVG` enum constant name, or `null` for the default plugin icon
        /// @return this builder
        public Builder icon(@Nullable String icon) {
            this.icon = icon;
            return this;
        }

        /// Sets the sort order among pages of the same plugin (smaller values come first).
        ///
        /// @param order the sort order
        /// @return this builder
        public Builder order(int order) {
            this.order = order;
            return this;
        }

        /// Builds the page description.
        ///
        /// @return the immutable page description
        /// @throws IllegalArgumentException if the id or title is blank
        public PluginPage build() {
            if (id.isEmpty() || !id.matches("[a-z0-9][a-z0-9_.-]*")) {
                throw new IllegalArgumentException("Invalid plugin page id: " + id);
            }
            if (title.isEmpty()) {
                throw new IllegalArgumentException("Plugin page title must not be blank");
            }
            return new PluginPage(this);
        }
    }
}

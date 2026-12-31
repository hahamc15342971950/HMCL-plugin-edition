// SPDX-FileCopyrightText: Copyright (C) 2026 The HMCL Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.jackhuang.hmcl.ui.plugin;

import javafx.beans.property.ObjectProperty;
import javafx.beans.property.ReadOnlyObjectProperty;
import javafx.beans.property.SimpleObjectProperty;
import javafx.geometry.Insets;
import javafx.scene.control.ScrollPane;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import org.jackhuang.hmcl.plugin.RegisteredPage;
import org.jackhuang.hmcl.ui.ScrollUtils;
import org.jackhuang.hmcl.ui.construct.SpinnerPane;
import org.jackhuang.hmcl.ui.decorator.DecoratorPage;
import org.jetbrains.annotations.NotNullByDefault;

import static org.jackhuang.hmcl.util.i18n.I18n.i18n;
import static org.jackhuang.hmcl.util.logging.Logger.LOG;

/// Hosts a page contributed by a plugin inside the launcher navigator.
///
/// The plugin content factory is invoked once on the JavaFX application thread when this
/// container is created. If the factory fails, the error message is shown instead of the content.
@NotNullByDefault
public final class PluginPageContainer extends SpinnerPane implements DecoratorPage {

    /// The decorator state carrying the page title.
    private final ObjectProperty<State> state;

    /// Creates a container for the given registered page.
    ///
    /// Must be called on the JavaFX application thread.
    ///
    /// @param registeredPage the plugin page together with its owning plugin id
    public PluginPageContainer(RegisteredPage registeredPage) {
        this.state = new SimpleObjectProperty<>(State.fromTitle(registeredPage.page().getTitle()));
        try {
            Region content = registeredPage.page().createContent();
            if (content instanceof ScrollPane scrollPane) {
                setContent(scrollPane);
            } else {
                StackPane wrapper = new StackPane(content);
                wrapper.setPadding(new Insets(10));
                ScrollPane scrollPane = new ScrollPane(wrapper);
                scrollPane.setFitToWidth(true);
                ScrollUtils.installSmoothScrolling(scrollPane);
                setContent(scrollPane);
            }
        } catch (Throwable e) {
            LOG.warning("Failed to create page '" + registeredPage.page().getId() + "' of plugin " + registeredPage.pluginId(), e);
            String reason = e.getMessage();
            if (reason == null || reason.isBlank()) {
                reason = e.getClass().getSimpleName();
            }
            setFailedReason(i18n("plugin.page.failed", reason));
        }
    }

    /// {@inheritDoc}
    @Override
    public ReadOnlyObjectProperty<State> stateProperty() {
        return state;
    }
}

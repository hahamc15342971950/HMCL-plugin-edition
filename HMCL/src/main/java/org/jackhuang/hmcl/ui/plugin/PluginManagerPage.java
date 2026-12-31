// SPDX-FileCopyrightText: Copyright (C) 2026 The HMCL Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.jackhuang.hmcl.ui.plugin;

import javafx.application.Platform;
import javafx.beans.property.ObjectProperty;
import javafx.beans.property.ReadOnlyObjectProperty;
import javafx.beans.property.SimpleObjectProperty;
import javafx.geometry.Insets;
import javafx.scene.control.ScrollPane;
import javafx.scene.layout.VBox;
import org.jackhuang.hmcl.plugin.LoadedPlugin;
import org.jackhuang.hmcl.plugin.PluginManager;
import org.jackhuang.hmcl.ui.FXUtils;
import org.jackhuang.hmcl.ui.SVG;
import org.jackhuang.hmcl.ui.ScrollUtils;
import org.jackhuang.hmcl.ui.construct.ComponentList;
import org.jackhuang.hmcl.ui.construct.LineButton;
import org.jackhuang.hmcl.ui.construct.LineSwitch;
import org.jackhuang.hmcl.ui.construct.PageAware;
import org.jackhuang.hmcl.ui.decorator.DecoratorPage;
import org.jetbrains.annotations.NotNullByDefault;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static org.jackhuang.hmcl.util.i18n.I18n.i18n;

/// Shows installed plugins and lets the user enable, disable or reload them.
@NotNullByDefault
public final class PluginManagerPage extends ScrollPane implements DecoratorPage, PageAware {

    /// The decorator state carrying the page title.
    private final ObjectProperty<State> state = new SimpleObjectProperty<>(State.fromTitle(i18n("plugin.management")));

    /// The vertical root container of the page.
    private final VBox content = new VBox(10);

    /// Creates the plugin management page.
    public PluginManagerPage() {
        setFitToWidth(true);
        content.setPadding(new Insets(10));
        setContent(content);
        ScrollUtils.installSmoothScrolling(this);
        rebuild();
    }

    /// {@inheritDoc}
    @Override
    public ReadOnlyObjectProperty<State> stateProperty() {
        return state;
    }

    /// Rebuilds the list every time the page becomes visible so external changes are reflected.
    @Override
    public void onPageShown() {
        rebuild();
    }

    /// Rebuilds the page from the current state of the plugin manager.
    private void rebuild() {
        content.getChildren().clear();
        PluginManager manager = PluginManager.getInstance();

        ComponentList actions = new ComponentList();
        LineButton openDirectory = new LineButton();
        openDirectory.setTitle(i18n("plugin.open_directory"));
        openDirectory.setSubtitle(manager.getPluginsDirectory().toString());
        openDirectory.setLeading(SVG.FOLDER_OPEN);
        openDirectory.setOnAction(e -> FXUtils.openFolder(manager.getPluginsDirectory()));

        LineButton reload = new LineButton();
        reload.setTitle(i18n("plugin.reload"));
        reload.setSubtitle(i18n("plugin.reload.subtitle"));
        reload.setLeading(SVG.REFRESH);
        reload.setOnAction(e -> {
            manager.reloadAll();
            rebuild();
        });
        actions.getContent().setAll(openDirectory, reload);
        content.getChildren().add(actions);

        List<LoadedPlugin> plugins = manager.getPlugins();
        if (plugins.isEmpty()) {
            LineButton empty = new LineButton();
            empty.setTitle(i18n("plugin.empty"));
            empty.setDisable(true);
            ComponentList emptyList = new ComponentList();
            emptyList.getContent().add(empty);
            content.getChildren().add(emptyList);
            return;
        }

        ComponentList list = new ComponentList();
        for (LoadedPlugin plugin : plugins) {
            list.getContent().add(createPluginRow(plugin));
        }
        content.getChildren().addAll(ComponentList.createComponentListTitle(i18n("plugin.installed")), list);
    }

    /// Creates a switch row for one plugin.
    ///
    /// @param plugin the plugin to display
    /// @return the row node
    private LineSwitch createPluginRow(LoadedPlugin plugin) {
        LineSwitch row = new LineSwitch();
        row.setTitle(plugin.getInfo().name() + " " + plugin.getInfo().version());
        row.setSubtitle(describe(plugin));
        row.setSelected(plugin.isEnabled());
        if (plugin.isFailed()) {
            row.setDisable(true);
        } else {
            row.selectedProperty().addListener((observable, oldValue, newValue) -> {
                PluginManager.getInstance().setEnabled(plugin.getInfo().id(), newValue);
                // Rebuild after the current event finishes so this row is not removed during its own callback.
                Platform.runLater(this::rebuild);
            });
        }
        return row;
    }

    /// Builds the subtitle text of a plugin row.
    ///
    /// @param plugin the plugin
    /// @return the subtitle text
    private static String describe(LoadedPlugin plugin) {
        List<String> parts = new ArrayList<>();
        parts.add(i18n("plugin.status." + plugin.getState().name().toLowerCase(Locale.ROOT)));
        if (!plugin.getInfo().author().isEmpty()) {
            parts.add(i18n("plugin.author", plugin.getInfo().author()));
        }
        if (!plugin.getInfo().description().isEmpty()) {
            parts.add(plugin.getInfo().description());
        }
        if (plugin.isFailed() && plugin.getErrorMessage() != null) {
            parts.add(plugin.getErrorMessage());
        }
        Path source = plugin.getInfo().source();
        if (source.getFileName() != null) {
            parts.add(source.getFileName().toString());
        }
        return String.join(" · ", parts);
    }
}

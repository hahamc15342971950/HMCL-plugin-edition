// SPDX-FileCopyrightText: Copyright (C) 2026 The HMCL Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.jackhuang.hmcl.ui.instances;

import com.jfoenix.controls.JFXButton;
import com.jfoenix.controls.JFXTextField;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.beans.binding.Bindings;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.beans.value.ObservableValue;
import javafx.collections.FXCollections;
import javafx.collections.ListChangeListener;
import javafx.collections.ObservableList;
import javafx.collections.transformation.FilteredList;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.control.SelectionMode;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.StackPane;
import javafx.stage.FileChooser;
import javafx.util.Duration;
import org.jackhuang.hmcl.game.HMCLGameInstance;
import org.jackhuang.hmcl.task.Schedulers;
import org.jackhuang.hmcl.task.Task;
import org.jackhuang.hmcl.ui.Controllers;
import org.jackhuang.hmcl.ui.FXUtils;
import org.jackhuang.hmcl.ui.ListPaneBase;
import org.jackhuang.hmcl.ui.SVG;
import org.jackhuang.hmcl.ui.WeakListenerHolder;
import org.jackhuang.hmcl.ui.animation.ContainerAnimations;
import org.jackhuang.hmcl.ui.animation.TransitionPane;
import org.jackhuang.hmcl.ui.construct.MessageDialogPane;
import org.jackhuang.hmcl.ui.construct.TwoLineListItem;
import org.jackhuang.hmcl.util.DataSizeUnit;
import org.jackhuang.hmcl.util.StringUtils;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Predicate;
import java.util.stream.Stream;

import static org.jackhuang.hmcl.ui.FXUtils.onEscPressed;
import static org.jackhuang.hmcl.util.i18n.I18n.i18n;
import static org.jackhuang.hmcl.util.logging.Logger.LOG;

/// Manages the shader packs installed in a game instance (`shaderpacks` directory).
///
/// Lists both shader pack ZIP archives and unpacked shader pack folders, supports importing
/// files or folders (including drag and drop), removing them and opening the download page.
public final class ShaderPackListPage extends ListPaneBase<ShaderPackListPage.ShaderPackInfo> {
    /// Switches between toolbar modes.
    private final TransitionPane toolbarPane = new TransitionPane();
    /// Actions available while browsing.
    private final HBox toolbarNormal = new HBox();
    /// Actions on the selected items.
    private final HBox toolbarSelecting = new HBox();
    /// Toolbar containing the search input.
    private final HBox searchBar = new HBox();
    /// Text used to filter the list.
    private final JFXTextField searchField = new JFXTextField();
    /// Whether the search mechanism is currently active.
    private final BooleanProperty isSearching = new SimpleBooleanProperty(false);
    /// Timer for debouncing search input.
    private final PauseTransition searchPause = new PauseTransition(Duration.millis(100));

    /// All loaded items before search filtering.
    private final ObservableList<ShaderPackInfo> sourceItems = FXCollections.observableArrayList();

    /// Source items matching the current search.
    private final FilteredList<ShaderPackInfo> filteredItems = new FilteredList<>(sourceItems);

    private final WeakListenerHolder listenerHolder = new WeakListenerHolder();
    private final ReentrantLock lock = new ReentrantLock();
    private @Nullable HMCLGameInstance gameInstance;
    private @Nullable Path shaderPackDirectory;

    /// Creates a shader-pack list that reloads when `instanceContext` changes.
    ///
    /// @param instanceContext the parent page's instance property
    public ShaderPackListPage(ObservableValue<? extends HMCLGameInstance.Optional> instanceContext) {
        Objects.requireNonNull(instanceContext, "instanceContext");
        FXUtils.applyDragListener(this, ShaderPackListPage::isShaderPackPath, this::addFiles);

        listenerHolder.add(FXUtils.onWeakChangeAndOperate(instanceContext, current -> {
            if (current != null) {
                loadInstance(current);
            }
        }));

        initializeView();
    }

    @Override
    protected ItemCell<ShaderPackInfo> createItemCell(ListView<ShaderPackInfo> listView) {
        return new ShaderPackCell(listView, this);
    }

    /// Returns whether `path` looks like a shader pack file or folder.
    private static boolean isShaderPackPath(Path path) {
        if (Files.isDirectory(path)) {
            return true;
        }
        return Files.isRegularFile(path) && path.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".zip");
    }

    /// Configures the list and its page actions.
    private void initializeView() {
        getStyleClass().add("notice-pane");
        var listView = getListView();
        listView.setItems(filteredItems);

        {
            var selectAllButton = createToolbarButton(i18n("button.select_all"), SVG.SELECT_ALL, () ->
                    listView.getSelectionModel().selectRange(0, listView.getItems().size()));

            ListChangeListener<Object> selectionListener = change -> selectAllButton.setDisable(!listView.getItems().isEmpty()
                    && listView.getSelectionModel().getSelectedItems().size() == listView.getItems().size());
            listView.getSelectionModel().getSelectedItems().addListener(selectionListener);
            listView.getItems().addListener(selectionListener);

            toolbarSelecting.getChildren().setAll(
                    createToolbarButton(i18n("button.remove"), SVG.DELETE_FOREVER, () ->
                            Controllers.confirm(i18n("button.remove.confirm"), i18n("button.remove"), () ->
                                    removeSelected(listView.getSelectionModel().getSelectedItems()), null)),
                    selectAllButton,
                    createToolbarButton(i18n("button.cancel"), SVG.CANCEL, () ->
                            listView.getSelectionModel().clearSelection())
            );

            // Search bar
            searchBar.setAlignment(Pos.CENTER);
            searchBar.setPadding(new Insets(0, 5, 0, 5));
            searchField.setPromptText(i18n("search"));
            HBox.setHgrow(searchField, Priority.ALWAYS);
            searchPause.setOnFinished(e -> search());
            FXUtils.onChange(searchField.textProperty(), newValue -> {
                if (isSearching.get() || !StringUtils.isBlank(newValue)) {
                    searchPause.setRate(1);
                    searchPause.playFromStart();
                }
            });

            JFXButton closeSearchBar = createToolbarButton(null, SVG.CLOSE, () -> {
                changeToolbar(toolbarNormal);

                searchField.clear();
                searchPause.stop();

                isSearching.set(false);
                filteredItems.setPredicate(null);
            });

            onEscPressed(searchField, closeSearchBar::fire);
            searchBar.getChildren().setAll(searchField, closeSearchBar);

            // Normal toolbar
            toolbarNormal.setAlignment(Pos.CENTER_LEFT);
            toolbarNormal.setPickOnBounds(false);
            toolbarNormal.getChildren().setAll(
                    createToolbarButton(i18n("button.refresh"), SVG.REFRESH, this::refresh),
                    createToolbarButton(i18n("shaderpack.add"), SVG.ADD, this::onAddFiles),
                    createToolbarButton(i18n("button.reveal_dir"), SVG.FOLDER_OPEN, this::onOpenFolder),
                    createToolbarButton(i18n("shaderpack.download"), SVG.DOWNLOAD, this::onDownload),
                    createToolbarButton(i18n("search"), SVG.SEARCH, () -> changeToolbar(searchBar))
            );

            FXUtils.onChangeAndOperate(listView.getSelectionModel().selectedItemProperty(), selectedItem -> {
                if (selectedItem == null)
                    changeToolbar(isSearching.get() ? searchBar : toolbarNormal);
                else
                    changeToolbar(toolbarSelecting);
            });
            FXUtils.setOverflowHidden(toolbarPane, 8);
            setToolbar(toolbarPane);

            addEventHandler(KeyEvent.KEY_PRESSED, e -> {
                if (e.getCode() == KeyCode.ESCAPE) {
                    if (listView.getSelectionModel().getSelectedItem() != null) {
                        listView.getSelectionModel().clearSelection();
                        e.consume();
                    }
                }
            });
        }

        {
            listView.getSelectionModel().setSelectionMode(SelectionMode.MULTIPLE);

            StackPane placeholderContainer = new StackPane();
            placeholderContainer.getStyleClass().add("notice-pane");
            Label placeholderLabel = new Label(i18n("shaderpack.empty"));
            placeholderLabel.textProperty().bind(Bindings.createStringBinding(
                    () -> isSearching.get() ? i18n("search.no_results_found") : i18n("shaderpack.empty"),
                    isSearching));
            placeholderContainer.getChildren().add(placeholderLabel);
            listView.setPlaceholder(placeholderContainer);
        }
    }

    /// Loads the shader packs of the supplied instance.
    ///
    /// @param instance the instance context
    public void loadInstance(HMCLGameInstance.Optional instance) {
        this.gameInstance = instance.instance();
        if (this.gameInstance == null) {
            this.shaderPackDirectory = null;
            sourceItems.clear();
            return;
        }
        this.shaderPackDirectory = this.gameInstance.getRunDirectory().resolve("shaderpacks");
        refresh();
    }

    /// Reloads the shader pack list from disk.
    public void refresh() {
        Path directory = shaderPackDirectory;
        if (directory == null) {
            return;
        }
        setLoading(true);
        Task.supplyAsync(Schedulers.io(), () -> {
            lock.lock();
            try {
                if (!Files.isDirectory(directory)) {
                    return List.<ShaderPackInfo>of();
                }
                try (Stream<Path> stream = Files.list(directory)) {
                    return stream
                            .filter(ShaderPackListPage::isShaderPackPath)
                            .map(ShaderPackInfo::new)
                            .sorted(Comparator.comparing(item -> item.path().getFileName().toString().toLowerCase(Locale.ROOT)))
                            .toList();
                }
            } finally {
                lock.unlock();
            }
        }).whenCompleteAsync(Schedulers.javafx(), (result, exception) -> {
            if (exception == null) {
                sourceItems.setAll(result != null ? result : List.of());
            } else {
                LOG.warning("Failed to load shader packs", exception);
                sourceItems.clear();
            }
            setLoading(false);
        }).start();
    }

    /// Copies the supplied files or folders into the shader packs directory.
    ///
    /// @param files the files or folders to import
    public void addFiles(List<Path> files) {
        Path directory = shaderPackDirectory;
        if (directory == null || files.isEmpty()) {
            return;
        }
        List<Path> failures = new ArrayList<>();
        Task.runAsync(() -> {
            try {
                Files.createDirectories(directory);
            } catch (IOException e) {
                LOG.warning("Failed to create shaderpacks directory", e);
                failures.addAll(files);
                return;
            }
            for (Path file : files) {
                if (!isShaderPackPath(file)) {
                    continue;
                }
                try {
                    Path normalizedDirectory = directory.toAbsolutePath().normalize();
                    Path normalizedSource = file.toAbsolutePath().normalize();
                    if (normalizedSource.getParent() != null && normalizedSource.getParent().equals(normalizedDirectory)) {
                        continue;
                    }
                    Path destination = uniqueDestination(directory, file.getFileName().toString());
                    if (Files.isDirectory(file)) {
                        copyDirectory(file, destination);
                    } else {
                        Files.copy(file, destination, StandardCopyOption.REPLACE_EXISTING);
                    }
                } catch (Exception e) {
                    LOG.warning("Failed to add shader pack " + file, e);
                    failures.add(file);
                }
            }
        }).whenCompleteAsync(Schedulers.javafx(), (ignored, exception) -> {
            if (!failures.isEmpty()) {
                StringBuilder message = new StringBuilder(i18n("shaderpack.add.failed"));
                for (Path failure : failures) {
                    message.append("\n").append(failure);
                }
                Controllers.dialog(message.toString(), i18n("message.error"), MessageDialogPane.MessageType.ERROR);
            }
            refresh();
        }).start();
    }

    /// Opens a file chooser and imports the selected shader pack archives.
    private void onAddFiles() {
        FileChooser fileChooser = new FileChooser();
        fileChooser.setTitle(i18n("shaderpack.add.title"));
        fileChooser.getExtensionFilters().add(new FileChooser.ExtensionFilter(i18n("shaderpack.manage"), "*.zip"));
        List<Path> files = Controllers.showOpenMultipleDialog(fileChooser);
        if (files != null && !files.isEmpty()) {
            addFiles(files);
        }
    }

    /// Navigates to the shader pack download page targeting the current instance.
    private void onDownload() {
        HMCLGameInstance instance = gameInstance;
        if (instance == null) {
            return;
        }
        Controllers.getDownloadPage().showShaderDownloads().selectInstance(instance.getId());
        Controllers.navigate(Controllers.getDownloadPage());
    }

    /// Opens the shader packs directory in the system file manager.
    private void onOpenFolder() {
        Path directory = shaderPackDirectory;
        if (directory == null) {
            return;
        }
        try {
            Files.createDirectories(directory);
        } catch (IOException e) {
            LOG.warning("Failed to create shaderpacks directory", e);
        }
        FXUtils.openFolder(directory);
    }

    /// Confirms and deletes the selected shader packs.
    private void removeSelected(List<ShaderPackInfo> selectedItems) {
        Path directory = shaderPackDirectory;
        if (directory == null || selectedItems.isEmpty()) {
            return;
        }
        String message;
        if (selectedItems.size() == 1) {
            message = i18n("shaderpack.delete.confirm", selectedItems.get(0).path().getFileName().toString());
        } else {
            StringBuilder names = new StringBuilder();
            for (ShaderPackInfo item : selectedItems) {
                if (names.length() > 0) {
                    names.append('\n');
                }
                names.append(item.path().getFileName());
            }
            message = i18n("shaderpack.delete.confirm.multiple", selectedItems.size(), names.toString());
        }
        Controllers.confirm(message, i18n("button.remove"), () -> {
            List<Path> paths = selectedItems.stream().map(ShaderPackInfo::path).toList();
            Task.runAsync(() -> {
                for (Path path : paths) {
                    try {
                        deleteRecursively(path);
                    } catch (IOException e) {
                        throw new RuntimeException(e);
                    }
                }
            }).whenCompleteAsync(Schedulers.javafx(), (ignored, exception) -> {
                if (exception != null) {
                    LOG.warning("Failed to delete shader packs", exception);
                    Controllers.dialog(i18n("shaderpack.delete.failed"), i18n("message.error"), MessageDialogPane.MessageType.ERROR);
                }
                refresh();
            }).start();
        }, null);
    }

    /// Deletes a file or a directory tree.
    private static void deleteRecursively(Path path) throws IOException {
        if (!Files.exists(path)) {
            return;
        }
        if (!Files.isDirectory(path)) {
            Files.deleteIfExists(path);
            return;
        }
        try (Stream<Path> walk = Files.walk(path)) {
            for (Path entry : walk.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(entry);
            }
        }
    }

    /// Returns a destination path in `directory` that does not conflict with existing files.
    private static Path uniqueDestination(Path directory, String fileName) {
        Path destination = directory.resolve(fileName);
        if (!Files.exists(destination)) {
            return destination;
        }
        String base = fileName;
        String extension = "";
        int dot = fileName.lastIndexOf('.');
        if (dot > 0) {
            base = fileName.substring(0, dot);
            extension = fileName.substring(dot);
        }
        for (int i = 1; i < 10000; i++) {
            Path candidate = directory.resolve(base + " (" + i + ")" + extension);
            if (!Files.exists(candidate)) {
                return candidate;
            }
        }
        return destination;
    }

    /// Recursively copies `source` into `destination`.
    private static void copyDirectory(Path source, Path destination) throws IOException {
        Files.walkFileTree(source, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                Files.createDirectories(destination.resolve(source.relativize(dir)));
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Files.copy(file, destination.resolve(source.relativize(file)), StandardCopyOption.REPLACE_EXISTING);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    /// Shows the requested toolbar and focuses the search input when appropriate.
    private void changeToolbar(HBox newToolbar) {
        Node oldToolbar = toolbarPane.getCurrentNode();
        if (newToolbar != oldToolbar) {
            toolbarPane.setContent(newToolbar, ContainerAnimations.FADE);
            if (newToolbar == searchBar) {
                Platform.runLater(searchField::requestFocus);
            }
        }
    }

    /// Applies the search text to the displayed items.
    private void search() {
        isSearching.set(true);
        String queryString = searchField.getText();
        if (StringUtils.isBlank(queryString)) {
            filteredItems.setPredicate(null);
            return;
        }
        Predicate<@Nullable String> predicate;
        try {
            predicate = StringUtils.compileQuery(queryString);
        } catch (Throwable e) {
            LOG.warning("Illegal regular expression", e);
            filteredItems.setPredicate(item -> false);
            return;
        }
        filteredItems.setPredicate(item -> predicate.test(item.path().getFileName().toString()));
    }

    /// One shader pack file or folder in the `shaderpacks` directory.
    public static final class ShaderPackInfo {
        private final Path path;
        private final boolean directory;
        private final long size;

        /// Creates info for `path`, computing its size when possible.
        public ShaderPackInfo(Path path) {
            this.path = path;
            this.directory = Files.isDirectory(path);
            long computed = 0;
            if (!directory) {
                try {
                    computed = Files.size(path);
                } catch (IOException e) {
                    computed = 0;
                }
            }
            this.size = computed;
        }

        /// Returns the path of the shader pack.
        public Path path() {
            return path;
        }

        /// Returns whether this shader pack is an unpacked folder.
        public boolean isDirectory() {
            return directory;
        }

        /// Returns the size of the shader pack archive in bytes.
        public long size() {
            return size;
        }

        /// Returns the display name without the `.zip` extension.
        public String displayName() {
            String fileName = path.getFileName().toString();
            return directory ? fileName : fileName.replaceFirst("(?i)\\.zip$", "");
        }

        /// Returns the subtitle shown below the display name.
        public String description() {
            String fileName = path.getFileName().toString();
            if (directory) {
                return fileName;
            }
            return fileName + " · " + DataSizeUnit.format(size);
        }
    }

    private static final class ShaderPackCell extends ItemCell<ShaderPackInfo> {
        private final TwoLineListItem content = new TwoLineListItem();
        private final JFXButton btnReveal = FXUtils.newToggleButton4(SVG.FOLDER_OPEN);

        /// Creates a shader pack row with a reveal button.
        ShaderPackCell(ListView<ShaderPackInfo> listView, ShaderPackListPage page) {
            super(listView);
            getStyleClass().add("resource-pack-list-cell");

            HBox root = new HBox(8);
            root.setPickOnBounds(false);
            root.setAlignment(Pos.CENTER_LEFT);
            root.setPadding(new Insets(0, 8, 0, 8));

            HBox.setHgrow(content, Priority.ALWAYS);
            FXUtils.installFastTooltip(btnReveal, i18n("reveal.in_file_manager"));

            root.getChildren().setAll(content, btnReveal);
            setSelectable();
            StackPane.setMargin(root, new Insets(8));
            setContent(root);
        }

        @Override
        protected void updateListItem(@Nullable ShaderPackInfo item) {
            if (item == null) {
                return;
            }
            content.setTitle(item.displayName());
            content.setSubtitle(item.description());
            btnReveal.setOnAction(event -> FXUtils.showFileInExplorer(item.path()));
        }
    }
}

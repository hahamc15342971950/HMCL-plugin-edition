// SPDX-FileCopyrightText: Copyright (C) 2021 The HMCL Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.jackhuang.hmcl.ui.main;

import com.jfoenix.controls.*;
import javafx.beans.binding.Bindings;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Label;
import javafx.scene.control.Spinner;

import javafx.scene.control.ScrollPane;
import javafx.scene.control.ToggleGroup;
import javafx.scene.layout.*;
import org.jackhuang.hmcl.setting.DownloadSource;
import org.jackhuang.hmcl.setting.EnumCommonDirectory;
import org.jackhuang.hmcl.setting.ProxyType;
import org.jackhuang.hmcl.task.BuiltinMultiThreadDownloadInterceptor;
import org.jackhuang.hmcl.task.DownloadHooks;
import org.jackhuang.hmcl.task.FetchTask;
import org.jackhuang.hmcl.task.Schedulers;
import org.jackhuang.hmcl.task.Task;
import org.jackhuang.hmcl.ui.FXUtils;
import org.jackhuang.hmcl.ui.ScrollUtils;
import org.jackhuang.hmcl.ui.WeakListenerHolder;
import org.jackhuang.hmcl.ui.construct.*;
import org.jackhuang.hmcl.util.FXThread;
import org.jackhuang.hmcl.util.Holder;
import org.jackhuang.hmcl.util.i18n.I18n;
import org.jackhuang.hmcl.util.io.FileUtils;
import org.jackhuang.hmcl.util.javafx.SafeStringConverter;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.function.Function;

import static org.jackhuang.hmcl.setting.SettingsManager.settings;
import static org.jackhuang.hmcl.util.i18n.I18n.i18n;

public class DownloadSettingsPage extends StackPane {

    private final WeakListenerHolder holder = new WeakListenerHolder();

    public DownloadSettingsPage() {
        VBox content = new VBox(10);
        content.setPadding(new Insets(10));
        content.setFillWidth(true);
        ScrollPane scrollPane = new ScrollPane(content);
        ScrollUtils.installSmoothScrolling(scrollPane);
        scrollPane.setFitToWidth(true);
        getChildren().setAll(scrollPane);

        {
            var gameContent = new ComponentList();
            gameContent.getStyleClass().add("card-non-transparent");
            {
                Function<DownloadSource, String> converter = source -> switch (source) {
                    case DEFAULT -> i18n("settings.launcher.download_source.auto");
                    case OFFICIAL -> i18n("download.provider.official");
                    case MIRROR -> i18n("download.provider.mirror");
                };
                Function<DownloadSource, String> descriptionConverter = source -> {
                    String bundleKey = switch (source) {
                        case DEFAULT -> "download.provider.balanced.desc";
                        case OFFICIAL -> "download.provider.official.desc";
                        case MIRROR -> "download.provider.mirror.desc";
                    };
                    return I18n.hasKey(bundleKey) ? i18n(bundleKey) : null;
                };

                var versionListSourcePane = new LineSelectButton<DownloadSource>();
                versionListSourcePane.setTitle(i18n("settings.launcher.version_list_source"));
                versionListSourcePane.setNullSafeConverter(converter);
                versionListSourcePane.setDescriptionConverter(descriptionConverter);
                versionListSourcePane.setItems(DownloadSource.values());
                versionListSourcePane.valueProperty().bindBidirectional(settings().versionListSourceProperty());

                var downloadSourcePane = new LineSelectButton<DownloadSource>();
                downloadSourcePane.setTitle(i18n("settings.launcher.download_source"));
                downloadSourcePane.setNullSafeConverter(converter);
                downloadSourcePane.setDescriptionConverter(descriptionConverter);
                downloadSourcePane.setItems(DownloadSource.values());
                downloadSourcePane.valueProperty().bindBidirectional(settings().fileDownloadSourceProperty());

                var defaultAddonSourcePane = new LineSelectButton<String>();
                defaultAddonSourcePane.setTitle(i18n("settings.launcher.default_addon_source"));
                defaultAddonSourcePane.setNullSafeConverter(key -> I18n.i18n("addon." + key));
                defaultAddonSourcePane.setItems("auto", "modrinth", "curseforge", "github", "gitee");
                defaultAddonSourcePane.valueProperty().bindBidirectional(settings().defaultAddonSourceProperty());

                gameContent.getContent().setAll(versionListSourcePane, downloadSourcePane, defaultAddonSourcePane);
            }

            content.getChildren().addAll(ComponentList.createComponentListTitle(i18n("settings.launcher.game_content")), gameContent);
        }

        {
            var downloadList = new ComponentList();

            ComponentSublist fileCommonLocationSublist = new ComponentSublist(() -> {
                MultiFileItem<EnumCommonDirectory> fileCommonLocation = new MultiFileItem<>();
                fileCommonLocation.loadChildren(Arrays.asList(
                        new MultiFileItem.Option<>(i18n("launcher.cache_directory.default"), EnumCommonDirectory.DEFAULT),
                        new MultiFileItem.FileOption<>(i18n("settings.custom"), EnumCommonDirectory.CUSTOM)
                                .setChooserTitle(i18n("launcher.cache_directory.choose"))
                                .setSelectionMode(FileSelector.SelectionMode.DIRECTORY)
                                .bindBidirectional(settings().commonDirectoryProperty())
                ));
                fileCommonLocation.selectedDataProperty().bindBidirectional(settings().commonDirectoryTypeProperty());
                return List.of(fileCommonLocation);
            });
            fileCommonLocationSublist.setTitle(i18n("launcher.cache_directory"));
            fileCommonLocationSublist.setHasSubtitle(true);
            fileCommonLocationSublist.descriptionProperty().bind(
                    Bindings.createObjectBinding(() -> Optional.ofNullable(settings().getResolvedCommonDirectory())
                                    .orElse(i18n("launcher.cache_directory.disabled")),
                            settings().commonDirectoryProperty(), settings().commonDirectoryTypeProperty()));

            JFXButton cleanButton = FXUtils.newBorderButton(i18n("launcher.cache_directory.clean"));
            cleanButton.setOnAction(e -> clearCacheDirectory(cleanButton));
            fileCommonLocationSublist.setHeaderRight(cleanButton);

            ComponentSublist downloadThreadsSublist = new ComponentSublist(() -> {
                var downloadThreadsList = new RadioChoiceList<Boolean>();
                downloadThreadsList.setChoices(
                        new RadioChoiceList.Choice<>(i18n("settings.launcher.download.threads.auto"), true),
                        new RadioChoiceList.Choice<>(i18n("settings.launcher.download.threads.custom"), false) {
                            @Override
                            protected Node createRightNode() {
                                HBox hbox = new HBox(8);
                                hbox.setViewOrder(-1);
                                hbox.setAlignment(Pos.CENTER);
                                // hbox.setPadding(new Insets(0, 0, 0, 30));
                                hbox.disableProperty().bind(settings().autoDownloadThreadsProperty());

                                JFXSlider slider = new JFXSlider(1, 256, 64);
                                HBox.setHgrow(slider, Priority.ALWAYS);

                                JFXTextField threadsField = new JFXTextField();
                                FXUtils.setLimitWidth(threadsField, 60);
                                FXUtils.bind(threadsField, settings().downloadThreadsProperty(), SafeStringConverter.fromInteger()
                                        .restrict(it -> it > 0)
                                        .fallbackTo(FetchTask.DEFAULT_CONCURRENCY)
                                        .asPredicate(Validator.addTo(threadsField)));

                                var changedByTextField = new Holder<>(false);
                                FXUtils.onChangeAndOperate(settings().downloadThreadsProperty(), value -> {
                                    changedByTextField.value = true;
                                    slider.setValue(value.intValue());
                                    changedByTextField.value = false;
                                });
                                slider.valueProperty().addListener((value, oldVal, newVal) -> {
                                    if (changedByTextField.value) return;
                                    settings().downloadThreadsProperty().set(value.getValue().intValue());
                                });

                                hbox.getChildren().setAll(slider, threadsField);
                                return hbox;
                            }
                        }
                );

                downloadThreadsList.selectedValueProperty().bindBidirectional(settings().autoDownloadThreadsProperty());

                return List.of(downloadThreadsList);
            });
            downloadThreadsSublist.setTitle(i18n("settings.launcher.download.threads"));
            downloadThreadsSublist.descriptionProperty().bind(Bindings.createStringBinding(() -> {
                if (settings().autoDownloadThreadsProperty().get()) {
                    return i18n("settings.launcher.download.threads.auto");
                } else {
                    return Integer.toString(settings().downloadThreadsProperty().get());
                }
            }, settings().autoDownloadThreadsProperty(), settings().downloadThreadsProperty()));

            ComponentSublist gradleBuildSublist = new ComponentSublist(() -> {
                JFXCheckBox build = new JFXCheckBox(i18n("settings.launcher.github_gitee_build"));
                build.selectedProperty().bindBidirectional(settings().githubGiteeGradleBuildProperty());
                return List.of(build);
            });
            gradleBuildSublist.setTitle(i18n("settings.launcher.github_gitee_build"));
            gradleBuildSublist.setHasSubtitle(true);
            gradleBuildSublist.descriptionProperty().bind(Bindings.createStringBinding(
                    () -> i18n("settings.launcher.github_gitee_build.desc"),
                    settings().githubGiteeGradleBuildProperty()));

            downloadList.getContent().addAll(fileCommonLocationSublist, downloadThreadsSublist, gradleBuildSublist);
            if (DownloadHooks.getBuiltin() instanceof BuiltinMultiThreadDownloadInterceptor builtinDownloader) {
                downloadList.getContent().add(createBuiltinDownloadSublist(builtinDownloader));
            }
            content.getChildren().addAll(ComponentList.createComponentListTitle(i18n("download")), downloadList);
        }

        {
            VBox proxyList = new VBox(10);
            proxyList.getStyleClass().add("card-non-transparent");

            HBox proxyTypePane = new HBox();
            {
                proxyTypePane.setPadding(new Insets(10, 0, 0, 0));

                ToggleGroup proxyConfigurationGroup = new ToggleGroup();

                JFXRadioButton chkProxySystem = new JFXRadioButton(i18n("settings.launcher.proxy.default"));
                chkProxySystem.setUserData(ProxyType.SYSTEM);
                chkProxySystem.setToggleGroup(proxyConfigurationGroup);

                JFXRadioButton chkProxyNone = new JFXRadioButton(i18n("settings.launcher.proxy.none"));
                chkProxyNone.setUserData(ProxyType.DIRECT);
                chkProxyNone.setToggleGroup(proxyConfigurationGroup);

                JFXRadioButton chkProxyHttp = new JFXRadioButton(i18n("settings.launcher.proxy.http"));
                chkProxyHttp.setUserData(ProxyType.HTTP);
                chkProxyHttp.setToggleGroup(proxyConfigurationGroup);


                JFXRadioButton chkProxySocks = new JFXRadioButton(i18n("settings.launcher.proxy.socks"));
                chkProxySocks.setUserData(ProxyType.SOCKS);
                chkProxySocks.setToggleGroup(proxyConfigurationGroup);

                switch (settings().proxyTypeProperty().get()) {
                    case DIRECT -> chkProxyNone.setSelected(true);
                    case HTTP -> chkProxyHttp.setSelected(true);
                    case SOCKS -> chkProxySocks.setSelected(true);
                    case SYSTEM -> chkProxySystem.setSelected(true);
                }

                holder.add(FXUtils.onWeakChange(proxyConfigurationGroup.selectedToggleProperty(), toggle -> {
                    settings().proxyTypeProperty().set(toggle != null
                            ? (ProxyType) toggle.getUserData()
                            : ProxyType.SYSTEM);
                }));

                proxyTypePane.getChildren().setAll(chkProxySystem, chkProxyNone, chkProxyHttp, chkProxySocks);
                proxyList.getChildren().add(proxyTypePane);
            }

            VBox proxyPane = new VBox();
            {
                proxyPane.disableProperty().bind(
                        Bindings.createBooleanBinding(() ->
                                        !settings().proxyTypeProperty().get().usesCustomAddress(),
                                settings().proxyTypeProperty()));

                ColumnConstraints colHgrow = new ColumnConstraints();
                colHgrow.setHgrow(Priority.ALWAYS);

                {
                    GridPane gridPane = new GridPane();
                    gridPane.setPadding(new Insets(0, 0, 0, 30));
                    gridPane.setHgap(20);
                    gridPane.setVgap(10);
                    gridPane.getColumnConstraints().setAll(new ColumnConstraints(), colHgrow);
                    gridPane.getRowConstraints().setAll(new RowConstraints(), new RowConstraints());

                    {
                        Label host = new Label(i18n("settings.launcher.proxy.host"));
                        GridPane.setRowIndex(host, 1);
                        GridPane.setColumnIndex(host, 0);
                        gridPane.getChildren().add(host);
                    }

                    {
                        JFXTextField txtProxyHost = new JFXTextField();
                        GridPane.setRowIndex(txtProxyHost, 1);
                        GridPane.setColumnIndex(txtProxyHost, 1);
                        gridPane.getChildren().add(txtProxyHost);
                        FXUtils.bindString(txtProxyHost, settings().proxyHostProperty());
                    }

                    {
                        Label port = new Label(i18n("settings.launcher.proxy.port"));
                        GridPane.setRowIndex(port, 2);
                        GridPane.setColumnIndex(port, 0);
                        gridPane.getChildren().add(port);
                    }

                    {
                        JFXTextField txtProxyPort = new JFXTextField();
                        GridPane.setFillWidth(txtProxyPort, false);
                        txtProxyPort.setMaxWidth(200);
                        GridPane.setRowIndex(txtProxyPort, 2);
                        GridPane.setColumnIndex(txtProxyPort, 1);
                        FXUtils.setValidateWhileTextChanged(txtProxyPort, true);
                        gridPane.getChildren().add(txtProxyPort);

                        FXUtils.bind(txtProxyPort, settings().proxyPortProperty(), SafeStringConverter.fromInteger()
                                .restrict(it -> it >= 0 && it <= 0xFFFF)
                                .fallbackTo(0)
                                .asPredicate(Validator.addTo(txtProxyPort)));
                    }
                    proxyPane.getChildren().add(gridPane);
                }

                VBox chkProxyAuthenticationPane = new VBox();
                {
                    chkProxyAuthenticationPane.setPadding(new Insets(20, 0, 20, 5));

                    JFXCheckBox chkProxyAuthentication = new JFXCheckBox(i18n("settings.launcher.proxy.authentication"));
                    chkProxyAuthenticationPane.getChildren().add(chkProxyAuthentication);
                    chkProxyAuthentication.selectedProperty().bindBidirectional(settings().hasProxyAuthProperty());

                    proxyPane.getChildren().add(chkProxyAuthenticationPane);
                }

                GridPane authPane = new GridPane();
                {
                    authPane.setPadding(new Insets(0, 0, 0, 30));
                    authPane.setHgap(20);
                    authPane.setVgap(10);
                    authPane.getColumnConstraints().setAll(new ColumnConstraints(), colHgrow);
                    authPane.getRowConstraints().setAll(new RowConstraints(), new RowConstraints());
                    authPane.disableProperty().bind(settings().hasProxyAuthProperty().not());

                    {
                        Label username = new Label(i18n("settings.launcher.proxy.username"));
                        GridPane.setRowIndex(username, 0);
                        GridPane.setColumnIndex(username, 0);
                        authPane.getChildren().add(username);
                    }

                    {
                        JFXTextField txtProxyUsername = new JFXTextField();
                        GridPane.setRowIndex(txtProxyUsername, 0);
                        GridPane.setColumnIndex(txtProxyUsername, 1);
                        authPane.getChildren().add(txtProxyUsername);
                        FXUtils.bindString(txtProxyUsername, settings().proxyUserProperty());
                    }

                    {
                        Label password = new Label(i18n("settings.launcher.proxy.password"));
                        GridPane.setRowIndex(password, 1);
                        GridPane.setColumnIndex(password, 0);
                        authPane.getChildren().add(password);
                    }

                    {
                        JFXPasswordField txtProxyPassword = new JFXPasswordField();
                        GridPane.setRowIndex(txtProxyPassword, 1);
                        GridPane.setColumnIndex(txtProxyPassword, 1);
                        authPane.getChildren().add(txtProxyPassword);
                        txtProxyPassword.textProperty().bindBidirectional(settings().proxyPasswordProperty());
                    }

                    proxyPane.getChildren().add(authPane);
                    proxyList.getChildren().add(proxyPane);
                }
            }
            content.getChildren().addAll(ComponentList.createComponentListTitle(i18n("settings.launcher.proxy")), proxyList);
        }

    }

    @FXThread
    private boolean cleaningCache = false;

    /// Clears the common cache asynchronously and restores the button when the task finishes.
    /// Creates the settings section for the launcher's built-in multi-threaded downloader.
    ///
    /// @param builtinDownloader the built-in downloader installed by the launcher
    /// @return the settings section
    private ComponentSublist createBuiltinDownloadSublist(BuiltinMultiThreadDownloadInterceptor builtinDownloader) {
        ComponentSublist sublist = new ComponentSublist(() -> {
            VBox box = new VBox(10);
            box.setPadding(new Insets(4, 0, 0, 0));

            BuiltinMultiThreadDownloadInterceptor.Settings settings = builtinDownloader.getSettings();

            JFXCheckBox enable = new JFXCheckBox(i18n("settings.launcher.builtin_multithread.enable"));
            enable.setSelected(settings.enabled());

            Spinner<Integer> threadsSpinner = new Spinner<>(1, 32, settings.threads());
            threadsSpinner.setEditable(true);
            threadsSpinner.setPrefWidth(110);

            Spinner<Integer> concurrentSpinner = new Spinner<>(1, 32, settings.maxConcurrent());
            concurrentSpinner.setEditable(true);
            concurrentSpinner.setPrefWidth(110);

            Spinner<Integer> minSizeSpinner = new Spinner<>(0, 1048576, settings.minSizeKB());
            minSizeSpinner.setEditable(true);
            minSizeSpinner.setPrefWidth(110);

            Label stats = new Label(formatBuiltinStats(builtinDownloader));
            stats.setWrapText(true);

            HBox threadsRow = new HBox(10, new Label(i18n("settings.launcher.builtin_multithread.threads")), threadsSpinner);
            threadsRow.setAlignment(Pos.CENTER_LEFT);
            HBox concurrentRow = new HBox(10, new Label(i18n("settings.launcher.builtin_multithread.concurrent")), concurrentSpinner);
            concurrentRow.setAlignment(Pos.CENTER_LEFT);
            HBox minSizeRow = new HBox(10, new Label(i18n("settings.launcher.builtin_multithread.minsize")), minSizeSpinner,
                    new Label(i18n("settings.launcher.builtin_multithread.minsize_hint")));
            minSizeRow.setAlignment(Pos.CENTER_LEFT);

            Runnable apply = () -> {
                int threads = readSpinner(threadsSpinner, 1, 32);
                int concurrent = readSpinner(concurrentSpinner, 1, 32);
                int minSize = readSpinner(minSizeSpinner, 0, 1048576);
                builtinDownloader.configure(new BuiltinMultiThreadDownloadInterceptor.Settings(
                        enable.isSelected(), threads, concurrent, minSize));
                stats.setText(formatBuiltinStats(builtinDownloader));
            };
            enable.setOnAction(event -> apply.run());
            for (Spinner<Integer> spinner : List.of(threadsSpinner, concurrentSpinner, minSizeSpinner)) {
                spinner.valueProperty().addListener((observable, oldValue, newValue) -> apply.run());
                spinner.getEditor().setOnAction(event -> apply.run());
                spinner.focusedProperty().addListener((observable, wasFocused, isFocused) -> {
                    if (!isFocused) {
                        apply.run();
                    }
                });
            }

            box.getChildren().setAll(enable, threadsRow, concurrentRow, minSizeRow, stats);
            return List.of(box);
        });
        sublist.setTitle(i18n("settings.launcher.builtin_multithread"));
        sublist.setHasSubtitle(true);
        return sublist;
    }

    /// Builds the statistics text of the built-in multi-threaded downloader.
    ///
    /// @param builtinDownloader the built-in downloader
    /// @return the formatted statistics text
    private static String formatBuiltinStats(BuiltinMultiThreadDownloadInterceptor builtinDownloader) {
        long skipped = builtinDownloader.getDeclinedDisabledCount() + builtinDownloader.getDeclinedSmallCount()
                + builtinDownloader.getDeclinedOtherCount();
        return i18n("settings.launcher.builtin_multithread.stats",
                builtinDownloader.getTakenOverCount(),
                formatSizeBytes(builtinDownloader.getTakenOverBytes()),
                skipped,
                builtinDownloader.getDeclinedDisabledCount(),
                builtinDownloader.getDeclinedSmallCount(),
                builtinDownloader.getDeclinedOtherCount(),
                builtinDownloader.getFailedCount());
    }

    /// Formats a byte count with binary units.
    ///
    /// @param bytes the byte count
    /// @return the formatted string
    private static String formatSizeBytes(long bytes) {
        if (bytes < 1024) {
            return bytes + " B";
        }
        double value = bytes;
        String[] units = {"KB", "MB", "GB", "TB"};
        int unit = -1;
        do {
            value /= 1024.0;
            unit++;
        } while (value >= 1024.0 && unit < units.length - 1);
        return String.format(Locale.ROOT, "%.2f %s", value, units[unit]);
    }

    /// Reads and clamps an integer spinner value from its editor.
    ///
    /// @param spinner the spinner
    /// @param min     the minimum allowed value
    /// @param max     the maximum allowed value
    /// @return the clamped value
    private static int readSpinner(Spinner<Integer> spinner, int min, int max) {
        int value;
        try {
            value = Integer.parseInt(spinner.getEditor().getText().trim());
        } catch (NumberFormatException e) {
            Integer current = spinner.getValue();
            value = current != null ? current : min;
        }
        value = Math.max(min, Math.min(value, max));
        spinner.getEditor().setText(String.valueOf(value));
        return value;
    }

    private void clearCacheDirectory(JFXButton cleanButton) {
        if (cleaningCache) return;
        String commonDirectory = settings().getResolvedCommonDirectory();
        if (commonDirectory != null) {
            cleaningCache = true;
            cleanButton.setMinWidth(cleanButton.getWidth());
            var txt = cleanButton.getText();
            cleanButton.setText("");
            var spinner = new JFXSpinner();
            spinner.setRadius(8);
            cleanButton.setGraphic(spinner);
            Task.runAsync(Schedulers.io(), () -> FileUtils.cleanDirectoryQuietly(Path.of(commonDirectory, "cache")))
                    .setName("Clear Cache Directory")
                    .setSignificance(Task.Significance.MAJOR)
                    .whenCompleteAsync(Schedulers.javafx(), (ignored, failure) -> {
                        cleanButton.setGraphic(null);
                        cleanButton.setText(txt);
                        cleaningCache = false;
                    }).setSignificance(Task.Significance.MINOR)
                    .start();
        }
    }
}

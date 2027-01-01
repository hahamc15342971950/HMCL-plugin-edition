// SPDX-FileCopyrightText: Copyright (C) 2021 The HMCL Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.jackhuang.hmcl.ui.download;

import com.jfoenix.controls.JFXButton;
import javafx.beans.property.ReadOnlyObjectProperty;
import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.scene.Node;
import org.jackhuang.hmcl.addon.AddonDependencyResolver;
import org.jackhuang.hmcl.addon.GradleSourceBuilder;
import org.jackhuang.hmcl.addon.RemoteAddon;
import org.jackhuang.hmcl.addon.mod.ModLoaderType;
import org.jackhuang.hmcl.addon.mod.ModManager;
import org.jackhuang.hmcl.addon.repository.CurseForgeRemoteAddonRepository;
import org.jackhuang.hmcl.download.*;
import org.jackhuang.hmcl.download.game.GameRemoteVersion;
import org.jackhuang.hmcl.game.GameComponentType;
import org.jackhuang.hmcl.game.GameInstanceID;
import org.jackhuang.hmcl.game.HMCLDependencyManager;
import org.jackhuang.hmcl.game.HMCLGameBuilder;
import org.jackhuang.hmcl.game.HMCLGameInstance;
import org.jackhuang.hmcl.game.HMCLGameRepository;
import org.jackhuang.hmcl.setting.DownloadProviders;
import org.jackhuang.hmcl.setting.GameDirectoryManager;
import org.jackhuang.hmcl.task.FileDownloadTask;
import org.jackhuang.hmcl.task.Schedulers;
import org.jackhuang.hmcl.task.Task;
import org.jackhuang.hmcl.ui.Controllers;
import org.jackhuang.hmcl.ui.FXUtils;
import org.jackhuang.hmcl.ui.SVG;
import org.jackhuang.hmcl.ui.WeakListenerHolder;
import org.jackhuang.hmcl.ui.animation.TransitionPane;
import org.jackhuang.hmcl.ui.construct.MessageDialogPane;
import org.jackhuang.hmcl.ui.construct.PromptDialogPane;
import org.jackhuang.hmcl.ui.construct.TabController;
import org.jackhuang.hmcl.ui.construct.TabItem;
import org.jackhuang.hmcl.ui.construct.Validator;
import org.jackhuang.hmcl.ui.decorator.DecoratorAnimatedPage;
import org.jackhuang.hmcl.ui.decorator.DecoratorPage;
import org.jackhuang.hmcl.ui.instances.DownloadListPage;
import org.jackhuang.hmcl.ui.instances.HMCLLocalizedDownloadListPage;
import org.jackhuang.hmcl.ui.instances.Instances;
import org.jackhuang.hmcl.ui.wizard.Navigation;
import org.jackhuang.hmcl.ui.wizard.WizardController;
import org.jackhuang.hmcl.ui.wizard.WizardProvider;
import org.jackhuang.hmcl.util.FileNameSet;
import org.jackhuang.hmcl.util.SettingsMap;
import org.jackhuang.hmcl.util.TaskCancellationAction;
import org.jackhuang.hmcl.util.i18n.I18n;
import org.jackhuang.hmcl.util.io.FileUtils;
import org.jackhuang.hmcl.util.versioning.GameVersionNumber;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;

import static org.jackhuang.hmcl.setting.SettingsManager.settings;
import static org.jackhuang.hmcl.ui.FXUtils.runInFX;
import static org.jackhuang.hmcl.util.i18n.I18n.i18n;
import static org.jackhuang.hmcl.util.logging.Logger.LOG;

public class DownloadPage extends DecoratorAnimatedPage implements DecoratorPage {
    public static final org.jackhuang.hmcl.ui.instances.DownloadPage.DownloadCallback FOR_MOD =
            (downloadProvider, repository, version, mod, file) -> download(downloadProvider, repository, version, file, "mods");
    public static final org.jackhuang.hmcl.ui.instances.DownloadPage.DownloadCallback FOR_RESOURCE_PACK =
            (downloadProvider, repository, version, pack, file) -> download(downloadProvider, repository, version, file, "resourcepacks");
    public static final org.jackhuang.hmcl.ui.instances.DownloadPage.DownloadCallback FOR_SHADER =
            (downloadProvider, repository, version, shader, file) -> download(downloadProvider, repository, version, file, "shaderpacks");

    private final ReadOnlyObjectWrapper<DecoratorPage.State> state = new ReadOnlyObjectWrapper<>(DecoratorPage.State.fromTitle(i18n("download"), -1));
    /// Manages tab selection and content transitions independently of the sidebar.
    private final TabController tabController;
    /// The tab for choosing a game version to install.
    private final TabItem<VersionsPage> newGameTab;
    /// The tab for browsing and importing modpacks.
    private final TabItem<DownloadListPage> modpackTab;
    /// The tab for browsing downloadable mods.
    private final TabItem<DownloadListPage> modTab;
    /// The tab for browsing downloadable resource packs.
    private final TabItem<DownloadListPage> resourcePackTab;
    /// The tab for browsing downloadable shader packs.
    private final TabItem<DownloadListPage> shaderTab;
    /// The tab for browsing downloadable worlds.
    private final TabItem<DownloadListPage> worldTab;
    private final TransitionPane transitionPane = new TransitionPane();
    private final DownloadNavigator versionPageNavigator = new DownloadNavigator();

    private WeakListenerHolder listenerHolder;

    /// Creates the download tabs and fills the shared navigation sidebar.
    public DownloadPage() {
        this(null);
    }

    /// Creates download navigation, optionally targeting an existing instance for modpack installation.
    public DownloadPage(@Nullable GameInstanceID uploadInstance) {
        this.newGameTab = new TabItem<>(() -> new VersionsPage(
                versionPageNavigator,
                i18n("install.installer.choose", i18n("install.installer.game")),
                GameVersionNumber.unknown(),
                DownloadProviders.getDownloadProvider(),
                GameComponentType.GAME, versionPageNavigator::onGameSelected));
        this.modpackTab = newDownloadListTab(() -> {
            DownloadListPage page = HMCLLocalizedDownloadListPage.ofModPack((downloadProvider, repository, __, modpack, file) -> {
                Instances.downloadModpackImpl(downloadProvider, repository, uploadInstance, modpack, file);
            }, false);

            JFXButton installLocalModpackButton = FXUtils.newRaisedButton(i18n("install.modpack"));
            installLocalModpackButton.setOnAction(e -> Instances.importModpack());

            page.getActions().add(installLocalModpackButton);
            return page;
        });
        this.modTab = newDownloadListTab(() -> HMCLLocalizedDownloadListPage.ofMod(FOR_MOD, true));
        this.resourcePackTab = newDownloadListTab(() -> HMCLLocalizedDownloadListPage.ofResourcePack(FOR_RESOURCE_PACK, true));
        this.shaderTab = newDownloadListTab(() -> HMCLLocalizedDownloadListPage.ofShaderPack(FOR_SHADER, true));
        this.worldTab = newDownloadListTab(() -> new DownloadListPage(RemoteAddon.Type.WORLD, CurseForgeRemoteAddonRepository.getInstance()));

        this.tabController = new TabController(transitionPane,
                newGameTab,
                modpackTab,
                modTab,
                resourcePackTab,
                shaderTab,
                worldTab
        );

        GameDirectoryManager.registerVersionsListener(this::loadVersions);

        tabController.selectTab(newGameTab);

        getSidebar()
                .startCategory(i18n("download.game").toUpperCase(Locale.ROOT))
                .addNavigationDrawerTab(tabController, newGameTab, i18n("game"), SVG.STADIA_CONTROLLER, SVG.STADIA_CONTROLLER_FILL)
                .addNavigationDrawerTab(tabController, modpackTab, i18n("modpack"), SVG.PACKAGE2, SVG.PACKAGE2_FILL)
                .startCategory(i18n("download.content").toUpperCase(Locale.ROOT))
                .addNavigationDrawerTab(tabController, modTab, i18n("mods"), SVG.EXTENSION, SVG.EXTENSION_FILL)
                .addNavigationDrawerTab(tabController, resourcePackTab, i18n("resourcepack"), SVG.TEXTURE)
                .addNavigationDrawerTab(tabController, shaderTab, i18n("download.shader"), SVG.WB_SUNNY, SVG.WB_SUNNY_FILL)
                .addNavigationDrawerTab(tabController, worldTab, i18n("world"), SVG.PUBLIC);

        setContent(transitionPane);
    }

    private static TabItem<DownloadListPage> newDownloadListTab(Supplier<DownloadListPage> pageSupplier) {
        return new TabItem<>(() -> {
            DownloadListPage page = pageSupplier.get();
            page.loadInstance(HMCLGameInstance.Optional.empty(GameDirectoryManager.getSelectedRepository()));
            return page;
        });
    }

    public static void download(DownloadProvider downloadProvider, HMCLGameRepository repository, @Nullable GameInstanceID instanceId, RemoteAddon.Version file, String subdirectoryName) {
        @Nullable HMCLGameInstance instance = instanceId != null
                ? repository.findInstance(instanceId)
                : repository.getSelectedInstance();
        Path runDirectory = instance != null ? instance.getRunDirectory() : repository.getBaseDirectory();

        if ("mods".equals(subdirectoryName) && instance != null
                && GradleSourceBuilder.isSourceBuild(file)
                && settings().githubGiteeGradleBuildProperty().get()) {
            startGradleSourceBuild(downloadProvider, instance, file);
            return;
        }

        var targetPath = runDirectory.resolve(subdirectoryName);

        // GitHub/Gitee downloads start immediately on one click, without asking for a file name.
        if (file.source() == RemoteAddon.Source.GITHUB || file.source() == RemoteAddon.Source.GITEE) {
            String fileName = file.file().filename();
            if (fileName == null || fileName.isBlank()) {
                fileName = (file.projectId() != null ? file.projectId().replace('/', '-') : "mod")
                        + "-" + (file.version() != null ? file.version() : "latest") + ".jar";
            }
            Path dest = targetPath.resolve(fileName);
            boolean resolveDependencies = "mods".equals(subdirectoryName) && instance != null;
            if (!resolveDependencies) {
                startDownload(downloadProvider, null, file, dest, targetPath, false, null, List.of(), fileName);
            } else {
                prepareModDownload(downloadProvider, instance, file, dest, targetPath, fileName);
            }
            return;
        }

        FileNameSet existingPaths;
        try {
            existingPaths = FileNameSet.list(targetPath, null);
        } catch (Exception e) {
            LOG.warning("Failed to list folders in " + targetPath, e);
            existingPaths = new FileNameSet(false);
        }

        Controllers.prompt(i18n("archive.file.name"), (result, handler) -> {
            Path dest = targetPath.resolve(result);
            boolean resolveDependencies = "mods".equals(subdirectoryName) && instance != null;
            handler.resolve();
            if (!resolveDependencies) {
                startDownload(downloadProvider, null, file, dest, targetPath, false, null, List.of(), result);
            } else {
                prepareModDownload(downloadProvider, instance, file, dest, targetPath, result);
            }
        }, file.file().filename(), new Validator(i18n("install.new_game.malformed"), FileUtils::isNameValid), new Validator(i18n("game_directory.already_exists"), existingPaths::notContains));

    }

    /// Downloads a GitHub/Gitee source archive, compiles it with Gradle and installs the resulting
    /// jars into the `mods` directory of the target instance.
    ///
    /// @param downloadProvider the download provider
    /// @param instance         the target instance
    /// @param file             the selected source-build mod version
    private static void startGradleSourceBuild(DownloadProvider downloadProvider, HMCLGameInstance instance,
                                               RemoteAddon.Version file) {
        Path modsDirectory = instance.getRunDirectory().resolve("mods");
        String baseName = (file.projectId() != null && !file.projectId().isBlank() ? file.projectId() : "source")
                .replaceAll("[^A-Za-z0-9._-]", "-");
        Path workDirectory = instance.getRunDirectory().resolve(".hmcl-gradle-build")
                .resolve(baseName + "-" + System.currentTimeMillis());
        Path archive = workDirectory.resolve("source.zip");
        try {
            Files.createDirectories(workDirectory);
        } catch (IOException e) {
            Controllers.dialog(I18n.localizeErrorMessage(e), i18n("install.failed.downloading"), MessageDialogPane.MessageType.ERROR);
            return;
        }

        FileDownloadTask downloadTask = new FileDownloadTask(
                downloadProvider.getDownloadCandidates(file.file().url()), archive);
        downloadTask.setName(file.name());
        AtomicReference<List<Path>> built = new AtomicReference<>(List.of());

        Task<?> task = downloadTask.thenCompose(() ->
                Task.supplyAsync(Schedulers.io(), () -> GradleSourceBuilder.build(archive, workDirectory, modsDirectory))
                        .thenAccept(jars -> {
                            built.set(jars);
                            FileUtils.deleteDirectoryQuietly(workDirectory);
                        }));

        Controllers.taskDialog(task.whenCompleteAsync(Schedulers.javafx(), (ignored, exception) -> {
            if (exception != null) {
                if (!(exception instanceof CancellationException)) {
                    Controllers.dialog(i18n("download.gradle_build.failed") + "\n"
                                    + I18n.localizeErrorMessage(exception),
                            i18n("install.failed.downloading"), MessageDialogPane.MessageType.ERROR);
                }
            } else {
                String names = built.get().stream().map(p -> p.getFileName().toString()).reduce((a, b) -> a + ", " + b).orElse("");
                Controllers.showToast(i18n("download.gradle_build.success", names));
            }
        }), i18n("download.gradle_build.title", file.name()), TaskCancellationAction.NORMAL);
    }

    /// Resolves the dependency plan of a mod in the background and, when the mod has optional
    /// dependencies (可选前置), asks the user to tick the ones to download before starting.
    ///
    /// @param downloadProvider the download provider
    /// @param instance         the target instance
    /// @param file             the selected mod version
    /// @param dest             the destination path of the selected file
    /// @param modsDirectory    the `mods` directory of the target instance
    /// @param fileName         the file name chosen by the user
    private static void prepareModDownload(DownloadProvider downloadProvider, HMCLGameInstance instance,
                                           RemoteAddon.Version file, Path dest, Path modsDirectory, String fileName) {
        Task.supplyAsync(Schedulers.io(), () -> resolveDependencyPlan(downloadProvider, instance, file))
                .whenCompleteAsync(Schedulers.javafx(), (plan, exception) -> {
                    if (exception != null) {
                        LOG.warning("Failed to inspect optional dependencies of " + file.name(), exception);
                    }
                    AddonDependencyResolver.Plan resolved = exception == null ? plan : null;
                    List<AddonDependencyResolver.Resolution> optional = resolved != null ? resolved.optional() : List.of();
                    if (optional.isEmpty()) {
                        startDownload(downloadProvider, instance, file, dest, modsDirectory, true, resolved, List.of(), fileName);
                    } else {
                        promptOptionalDependencies(optional, selected ->
                                startDownload(downloadProvider, instance, file, dest, modsDirectory, true, resolved, selected, fileName));
                    }
                }).start();
    }

    /// Resolves the required and optional dependencies of a mod without showing any UI.
    ///
    /// @param downloadProvider the download provider
    /// @param instance         the target instance
    /// @param file             the selected mod version
    /// @return the dependency plan, or `null` when the instance cannot be analyzed
    private static @Nullable AddonDependencyResolver.Plan resolveDependencyPlan(DownloadProvider downloadProvider,
                                                                                HMCLGameInstance instance,
                                                                                RemoteAddon.Version file) {
        try {
            DependencyContext context = createDependencyContext(instance);
            return AddonDependencyResolver.resolve(createVersionFetcher(downloadProvider), file,
                    context.gameVersion(), context.loaderNames(), version -> isInstalled(context.modManager(), version));
        } catch (Throwable e) {
            LOG.warning("Failed to resolve dependencies of " + file.name(), e);
            return null;
        }
    }

    /// Shows a dialog listing the optional dependencies (可选前置) of a mod with one checkbox per
    /// dependency. Ticked dependencies are passed to `onSelected`; closing the dialog cancels the
    /// whole download.
    ///
    /// @param candidates the optional dependencies the user may choose from
    /// @param onSelected invoked with the ticked dependencies
    private static void promptOptionalDependencies(List<AddonDependencyResolver.Resolution> candidates,
                                                   Consumer<List<AddonDependencyResolver.Resolution>> onSelected) {
        List<PromptDialogPane.Builder.BooleanQuestion> checkBoxes = new ArrayList<>();
        PromptDialogPane.Builder builder = new PromptDialogPane.Builder(
                i18n("download.mod.dependencies.optional.title"), (questions, handler) -> {
            List<AddonDependencyResolver.Resolution> selected = new ArrayList<>();
            for (int i = 0; i < checkBoxes.size(); i++) {
                if (Boolean.TRUE.equals(checkBoxes.get(i).getValue())) {
                    selected.add(candidates.get(i));
                }
            }
            handler.resolve();
            javafx.application.Platform.runLater(() -> onSelected.accept(selected));
        });
        builder.addQuestion(new PromptDialogPane.Builder.HintQuestion(i18n("download.mod.dependencies.optional.hint")));
        for (AddonDependencyResolver.Resolution candidate : candidates) {
            PromptDialogPane.Builder.BooleanQuestion question =
                    new PromptDialogPane.Builder.BooleanQuestion(optionalDependencyLabel(candidate), false);
            checkBoxes.add(question);
            builder.addQuestion(question);
        }
        Controllers.prompt(builder);
    }

    /// Returns the checkbox label of an optional dependency.
    private static String optionalDependencyLabel(AddonDependencyResolver.Resolution resolution) {
        RemoteAddon.Version version = resolution.version();
        return version.name() != null && !version.name().isBlank() ? version.name() : resolution.projectId();
    }

    /// Starts the download task dialog of a mod (with automatic dependency handling when enabled)
    /// and shows the completion toast or error dialog.
    ///
    /// @param downloadProvider      the download provider
    /// @param instance              the target instance, or `null` when none is selected
    /// @param file                  the selected addon version
    /// @param dest                  the destination path of the selected file
    /// @param modsDirectory         the `mods` directory of the target instance
    /// @param resolveDependencies   whether dependencies should be resolved and downloaded
    /// @param plan                  the dependency plan resolved before prompting, or `null`
    /// @param selectedOptional      the optional dependencies ticked by the user
    /// @param fileName              the file name chosen by the user
    private static void startDownload(DownloadProvider downloadProvider, @Nullable HMCLGameInstance instance,
                                      RemoteAddon.Version file, Path dest, Path modsDirectory,
                                      boolean resolveDependencies, @Nullable AddonDependencyResolver.Plan plan,
                                      List<AddonDependencyResolver.Resolution> selectedOptional, String fileName) {
        List<String> downloadedDependencies = new ArrayList<>();
        List<String> unresolvedDependencies = new ArrayList<>();
        AtomicBoolean mainDownloaded = new AtomicBoolean();

        Controllers.taskDialog(buildDownloadTask(downloadProvider, instance, file, dest, modsDirectory, resolveDependencies,
                plan, selectedOptional, downloadedDependencies, unresolvedDependencies, mainDownloaded)
                .whenCompleteAsync(Schedulers.javafx(), (ignored, exception) -> {
            if (exception != null) {
                if (!(exception instanceof CancellationException)) {
                    if (mainDownloaded.get()) {
                        // The main file is already in place; only an automatically resolved dependency failed.
                        Controllers.showToast(dependencySummary(downloadedDependencies, unresolvedDependencies)
                                + "\n" + i18n("download.mod.dependencies.failed", I18n.localizeErrorMessage(exception)));
                    } else {
                        Controllers.dialog(I18n.localizeErrorMessage(exception), i18n("install.failed.downloading"), MessageDialogPane.MessageType.ERROR);
                    }
                }
            } else if (!downloadedDependencies.isEmpty() || !unresolvedDependencies.isEmpty()) {
                Controllers.showToast(dependencySummary(downloadedDependencies, unresolvedDependencies));
            } else {
                Controllers.showToast(i18n("install.success"));
            }
        }), i18n("message.downloading.file", fileName), TaskCancellationAction.NORMAL);
    }

    /// Builds the download task of a mod, chaining the automatic download of its required
    /// dependencies (前置) after the selected file when `resolveDependencies` is enabled.
    ///
    /// @param downloadProvider       the download provider
    /// @param instance               the target instance, or `null` when none is selected
    /// @param file                   the selected addon version
    /// @param dest                   the destination path of the selected file
    /// @param modsDirectory          the `mods` directory of the target instance
    /// @param resolveDependencies    whether required dependencies should be resolved and downloaded
    /// @param downloadedDependencies receives the file names of the dependencies to download
    /// @param unresolvedDependencies receives the identifiers of dependencies that cannot be resolved
    /// @param mainDownloaded         set to `true` once the selected file has been downloaded
    /// @param plan                   the dependency plan resolved before prompting, or `null` to resolve now
    /// @param selectedOptional       the optional dependencies ticked by the user
    /// @return the composed task
    private static Task<?> buildDownloadTask(DownloadProvider downloadProvider, @Nullable HMCLGameInstance instance,
                                             RemoteAddon.Version file, Path dest, Path modsDirectory,
                                             boolean resolveDependencies, @Nullable AddonDependencyResolver.Plan plan,
                                             List<AddonDependencyResolver.Resolution> selectedOptional,
                                             List<String> downloadedDependencies,
                                             List<String> unresolvedDependencies, AtomicBoolean mainDownloaded) {
        FileDownloadTask mainTask = new FileDownloadTask(downloadProvider.getDownloadCandidates(file.file().url()), dest);
        mainTask.setName(file.name());
        if (!resolveDependencies || instance == null) {
            return mainTask;
        }
        Task<Void> dependencyTask = Task.composeAsync(() -> {
            List<Task<?>> dependencyTasks = new ArrayList<>();
            try {
                dependencyTasks.addAll(createDependencyTasks(downloadProvider, instance, file, modsDirectory,
                        plan, selectedOptional, downloadedDependencies, unresolvedDependencies));
            } catch (Throwable e) {
                LOG.warning("Failed to resolve required dependencies of " + file.name(), e);
                unresolvedDependencies.add(file.name());
                return Task.<Void>completed(null);
            }
            if (dependencyTasks.isEmpty()) {
                return Task.<Void>completed(null);
            }
            return Task.allOf(dependencyTasks).thenRun(() -> {
            });
        });
        return mainTask.thenCompose(() -> {
            mainDownloaded.set(true);
            return dependencyTask;
        });
    }

    /// Resolves the required dependencies (前置) of a mod for the given instance and builds their
    /// download tasks. Required dependencies of the optional dependencies ticked by the user are
    /// resolved and downloaded as well.
    ///
    /// @param downloadProvider       the download provider
    /// @param instance               the target instance
    /// @param file                   the selected mod version
    /// @param modsDirectory          the `mods` directory of the instance
    /// @param plan                   the dependency plan resolved before prompting, or `null` to resolve now
    /// @param selectedOptional       the optional dependencies ticked by the user
    /// @param downloadedDependencies receives the file names of the dependencies to download
    /// @param unresolvedDependencies receives the identifiers of dependencies that cannot be resolved
    /// @return the download tasks of the missing required dependencies
    /// @throws IOException if the instance cannot be analyzed
    private static List<Task<?>> createDependencyTasks(DownloadProvider downloadProvider, HMCLGameInstance instance,
                                                       RemoteAddon.Version file, Path modsDirectory,
                                                       @Nullable AddonDependencyResolver.Plan plan,
                                                       List<AddonDependencyResolver.Resolution> selectedOptional,
                                                       List<String> downloadedDependencies,
                                                       List<String> unresolvedDependencies) throws IOException {
        DependencyContext context = createDependencyContext(instance);
        AddonDependencyResolver.VersionFetcher fetcher = createVersionFetcher(downloadProvider);
        Predicate<RemoteAddon.Version> installed = version -> isInstalled(context.modManager(), version);

        AddonDependencyResolver.Plan resolvedPlan = plan != null
                ? plan
                : AddonDependencyResolver.resolve(fetcher, file, context.gameVersion(), context.loaderNames(), installed);

        List<AddonDependencyResolver.Resolution> allResolutions = new ArrayList<>(resolvedPlan.required());
        List<String> unresolved = new ArrayList<>(resolvedPlan.unresolved());
        for (AddonDependencyResolver.Resolution optional : selectedOptional) {
            allResolutions.add(optional);
            int remaining = Math.max(0, AddonDependencyResolver.DEFAULT_MAX_DEPENDENCIES - allResolutions.size());
            try {
                AddonDependencyResolver.Result extra = AddonDependencyResolver.resolveRequired(fetcher, optional.version(),
                        context.gameVersion(), context.loaderNames(), installed, remaining);
                allResolutions.addAll(extra.resolutions());
                unresolved.addAll(extra.unresolved());
            } catch (Throwable e) {
                LOG.warning("Failed to resolve dependencies of optional dependency " + optional.projectId(), e);
            }
        }

        List<Task<?>> tasks = new ArrayList<>();
        Set<String> plannedFileNames = new HashSet<>();
        for (AddonDependencyResolver.Resolution resolution : allResolutions) {
            RemoteAddon.File dependencyFile = resolution.version().file();
            if (dependencyFile == null) {
                continue;
            }
            String fileName = dependencyFile.filename();
            if (fileName == null || fileName.isBlank() || !plannedFileNames.add(fileName)) {
                continue;
            }
            Path dependencyDest = modsDirectory.resolve(fileName);
            if (Files.exists(dependencyDest)) {
                continue;
            }
            FileDownloadTask dependencyTask = new FileDownloadTask(
                    downloadProvider.getDownloadCandidates(dependencyFile.url()), dependencyDest, dependencyFile.getIntegrityCheck());
            dependencyTask.setName(resolution.version().name() != null && !resolution.version().name().isBlank()
                    ? resolution.version().name() : fileName);
            tasks.add(dependencyTask);
            downloadedDependencies.add(fileName);
        }
        unresolvedDependencies.addAll(unresolved);
        if (!tasks.isEmpty() || !unresolved.isEmpty() || !selectedOptional.isEmpty()) {
            LOG.info("Dependencies of " + file.name() + ": " + downloadedDependencies.size()
                    + " to download (" + selectedOptional.size() + " optional), " + unresolved.size() + " unresolved");
        }
        return tasks;
    }

    /// Holds the instance information needed to resolve mod dependencies.
    ///
    /// @param modManager  the refreshed mod manager of the instance
    /// @param gameVersion the Minecraft version of the instance, or blank when unknown
    /// @param loaderNames the lower-case names of the mod loaders supported by the instance
    private record DependencyContext(ModManager modManager, String gameVersion, Set<String> loaderNames) {
    }

    /// Refreshes the mod manager of an instance and collects its game version and mod loaders.
    private static DependencyContext createDependencyContext(HMCLGameInstance instance) {
        ModManager modManager = instance.getModManager();
        try {
            modManager.refresh();
        } catch (Throwable e) {
            LOG.warning("Failed to analyze mods of instance " + instance.getId(), e);
        }

        String gameVersion = modManager.getGameVersion();
        if (gameVersion == null || gameVersion.isBlank()) {
            GameVersionNumber version = instance.getVersion();
            gameVersion = version != null ? version.toString() : "";
        }

        Set<String> loaderNames = new HashSet<>();
        try {
            for (ModLoaderType type : modManager.getSupportedLoaders()) {
                loaderNames.addAll(type.names());
            }
        } catch (Throwable e) {
            LOG.warning("Failed to determine mod loaders of instance " + instance.getId(), e);
        }
        return new DependencyContext(modManager, gameVersion, loaderNames);
    }

    /// Creates the version fetcher backed by the repository of each dependency's source.
    private static AddonDependencyResolver.VersionFetcher createVersionFetcher(DownloadProvider downloadProvider) {
        return (source, projectId) -> source.getRepository().getRemoteVersionsById(downloadProvider, projectId);
    }

    /// Returns whether the file of a dependency version is already installed.
    private static boolean isInstalled(ModManager modManager, RemoteAddon.Version version) {
        return version.file() != null && modManager.hasSimpleMod(version.file().filename());
    }

    /// Builds the toast message describing automatically handled dependencies.
    ///
    /// @param downloadedDependencies the dependency file names that were downloaded
    /// @param unresolvedDependencies the identifiers of dependencies that could not be resolved
    /// @return the message
    private static String dependencySummary(List<String> downloadedDependencies, List<String> unresolvedDependencies) {
        StringBuilder message = new StringBuilder(i18n("install.success"));
        if (!downloadedDependencies.isEmpty()) {
            message.append('\n').append(i18n("download.mod.dependencies.downloaded", String.join(", ", downloadedDependencies)));
        }
        if (!unresolvedDependencies.isEmpty()) {
            message.append('\n').append(i18n("download.mod.dependencies.unresolved", String.join(", ", unresolvedDependencies)));
        }
        return message.toString();
    }

    private void loadVersions(HMCLGameRepository repository) {
        listenerHolder = new WeakListenerHolder();
        runInFX(() -> {
            if (repository.getGameDirectory() == GameDirectoryManager.getSelectedGameDirectory()) {
                listenerHolder.add(FXUtils.onWeakChangeAndOperate(GameDirectoryManager.selectedInstanceProperty(), version -> {
                    if (modTab.isInitialized()) {
                        modTab.getNode().loadInstance(HMCLGameInstance.Optional.empty(repository));
                    }
                    if (modpackTab.isInitialized()) {
                        modpackTab.getNode().loadInstance(HMCLGameInstance.Optional.empty(repository));
                    }
                    if (resourcePackTab.isInitialized()) {
                        resourcePackTab.getNode().loadInstance(HMCLGameInstance.Optional.empty(repository));
                    }
                    if (shaderTab.isInitialized()) {
                        shaderTab.getNode().loadInstance(HMCLGameInstance.Optional.empty(repository));
                    }
                    if (worldTab.isInitialized()) {
                        worldTab.getNode().loadInstance(HMCLGameInstance.Optional.empty(repository));
                    }
                }));
            }
        });
    }

    @Override
    public ReadOnlyObjectProperty<State> stateProperty() {
        return state.getReadOnlyProperty();
    }

    public void showGameDownloads() {
        tabController.selectTab(newGameTab, false);
    }

    public void showModpackDownloads() {
        tabController.selectTab(modpackTab, false);
    }

    public DownloadListPage showResourcePackDownloads() {
        tabController.selectTab(resourcePackTab, false);
        return resourcePackTab.getNode();
    }

    /// Opens the shader pack download tab and returns its page.
    ///
    /// @return the shader pack download list page
    public DownloadListPage showShaderDownloads() {
        tabController.selectTab(shaderTab, false);
        return shaderTab.getNode();
    }

    public DownloadListPage showModDownloads() {
        tabController.selectTab(modTab, false);
        return modTab.getNode();
    }

    public void showWorldDownloads() {
        tabController.selectTab(worldTab, false);
    }

    private static final class DownloadNavigator implements Navigation {
        private final SettingsMap settings = new SettingsMap();

        @Override
        public void onStart() {

        }

        @Override
        public void onNext() {

        }

        @Override
        public void onPrev(boolean cleanUp) {
        }

        @Override
        public boolean canPrev() {
            return false;
        }

        @Override
        public void onFinish() {

        }

        @Override
        public void onEnd() {

        }

        @Override
        public void onCancel() {

        }

        @Override
        public SettingsMap getSettings() {
            return settings;
        }

        public void onGameSelected() {
            HMCLGameRepository repository = GameDirectoryManager.getSelectedRepository();
            if (repository.isLoaded()) {
                Controllers.getDecorator().startWizard(new VanillaInstallWizardProvider(repository, (GameRemoteVersion) settings.get("game")), i18n("install.new_game"));
            }
        }

    }

    private static class VanillaInstallWizardProvider implements WizardProvider {
        private final HMCLGameRepository repository;
        private final HMCLDependencyManager dependencyManager;
        private final DownloadProvider downloadProvider;
        private final GameRemoteVersion gameVersion;

        public VanillaInstallWizardProvider(HMCLGameRepository repository, GameRemoteVersion gameVersion) {
            this.repository = repository;
            this.gameVersion = gameVersion;
            this.downloadProvider = DownloadProviders.getDownloadProvider();
            this.dependencyManager = repository.getDependency(downloadProvider);
        }

        @Override
        public void start(SettingsMap settings) {
            settings.put(ModpackPage.GAME_DIRECTORY, repository.getGameDirectory());
            settings.put(ModpackPage.REPOSITORY, repository);
            settings.put(GameComponentType.GAME.getPatchId(), gameVersion);
        }

        /// Captures the installation selections and defers reserving the instance until execution.
        /// Registers cleanup for the eventual builder, including cancellation before its build task
        /// starts. Successful completion selects the installed instance in the original repository.
        ///
        /// @param settings the installer selections and target instance id
        /// @return a deferred build task retaining the builder task's stage hints
        private Task<?> finishVersionDownloadingAsync(SettingsMap settings) {
            @Nullable GameInstanceID instanceId = settings.get(AbstractInstallersPage.INSTANCE_ID);
            if (instanceId == null) {
                throw new IllegalStateException("Instance ID is not set");
            }

            String selectedGameVersion = ((ComponentRemoteVersion) settings.get(GameComponentType.GAME.getPatchId()))
                    .getGameVersion().toString();
            @Unmodifiable List<ComponentRemoteVersion> components = settings.asStringMap().entrySet().stream()
                    .filter(entry -> !GameComponentType.GAME.getPatchId().equals(entry.getKey()))
                    .map(Map.Entry::getValue)
                    .filter(ComponentRemoteVersion.class::isInstance)
                    .map(ComponentRemoteVersion.class::cast)
                    .toList();
            boolean modded = GameComponentType.MOD_LOADERS.stream()
                    .anyMatch(componentType -> settings.get(componentType.getPatchId()) instanceof ComponentRemoteVersion);
            boolean isolated = repository.shouldIsolateNewInstance(modded);

            AtomicReference<@Nullable HMCLGameBuilder> builderReference = new AtomicReference<>();
            settings.put(TaskCleanup.KEY, () -> {
                @Nullable HMCLGameBuilder builder = builderReference.get();
                if (builder != null)
                    builder.abort();
            });

            return Task.composeAsync(() -> {
                try (HMCLGameBuilder builder = dependencyManager.newGameBuilder(instanceId)) {
                    builderReference.set(builder);
                    builder.component(GameComponentType.GAME, selectedGameVersion);
                    components.forEach(builder::component);
                    if (isolated) {
                        builder.enableIsolation();
                    }

                    return builder.buildAsync().thenRunAsync(Schedulers.javafx(),
                            () -> repository.setSelectedInstance(repository.getInstance(instanceId)));
                }
            });
        }

        @Override
        public Object finish(SettingsMap settings) {
            settings.put("title", i18n("install.new_game.installation", settings.get(AbstractInstallersPage.INSTANCE_ID)));
            settings.put("success_message", i18n("install.success"));
            settings.put(FailureCallback.KEY, (settings1, exception, next) -> UpdateInstallerWizardProvider.alertFailureMessage(exception, next));

            return finishVersionDownloadingAsync(settings);
        }

        @Override
        public Node createPage(WizardController controller, int step, SettingsMap settings) {
            switch (step) {
                case 0:
                    return new InstallersPage(controller, repository, ((ComponentRemoteVersion) controller.getSettings().get("game")).getGameVersion(), downloadProvider);
                default:
                    throw new IllegalStateException("error step " + step + ", settings: " + settings + ", pages: " + controller.getPages());
            }
        }

        @Override
        public boolean cancel() {
            return true;
        }
    }
}

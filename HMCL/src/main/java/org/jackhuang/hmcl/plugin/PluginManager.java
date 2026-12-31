// SPDX-FileCopyrightText: Copyright (C) 2026 The HMCL Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.jackhuang.hmcl.plugin;

import com.google.gson.Gson;
import com.google.gson.JsonParseException;
import javafx.application.Platform;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import org.jackhuang.hmcl.Metadata;
import org.jackhuang.hmcl.game.GameInstanceID;
import org.jackhuang.hmcl.game.LaunchOptions;
import org.jackhuang.hmcl.plugin.api.HmclPlugin;
import org.jackhuang.hmcl.plugin.api.PluginInfo;
import org.jackhuang.hmcl.plugin.api.PluginPage;
import org.jackhuang.hmcl.plugin.api.Subscription;
import org.jackhuang.hmcl.task.DownloadHooks;
import org.jackhuang.hmcl.plugin.api.event.ApplicationStoppingEvent;
import org.jackhuang.hmcl.plugin.api.event.GameExitedEvent;
import org.jackhuang.hmcl.plugin.api.event.GameLaunchEvent;
import org.jackhuang.hmcl.plugin.api.event.GameProcessStartedEvent;
import org.jackhuang.hmcl.plugin.api.event.LauncherReadyEvent;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.UnmodifiableView;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.jackhuang.hmcl.util.logging.Logger.LOG;

/// Discovers, loads, manages and shuts down HMCL plugins.
///
/// The manager scans the plugin directory for `*.jar` and `*.hmp` files, reads each plugin's
/// `hmcl-plugin.json` descriptor, builds an isolated class loader per plugin and drives the
/// [HmclPlugin] lifecycle. A failing plugin is recorded as [LoadedPlugin.State#FAILED] and never
/// prevents the launcher or other plugins from starting.
///
/// The singleton instance is accessed through [#getInstance()]. Plugin loading runs before the
/// JavaFX UI starts; runtime changes (enable, disable, reload) must be requested from the JavaFX
/// application thread.
@NotNullByDefault
public final class PluginManager {

    /// The descriptor file name expected at the root of each plugin JAR.
    public static final String DESCRIPTOR_FILE = "hmcl-plugin.json";

    /// The system property that overrides the plugin directory.
    public static final String PLUGINS_DIRECTORY_PROPERTY = "hmcl.plugins.dir";

    /// The file inside the plugin directory that stores the ids of disabled plugins.
    private static final String DISABLED_STATE_FILE = "disabled.txt";

    /// The pattern a plugin id and a page id must match.
    private static final Pattern ID_PATTERN = Pattern.compile("[a-z0-9][a-z0-9_.-]*");

    /// The pattern used to extract numeric components from version strings.
    private static final Pattern DIGITS_PATTERN = Pattern.compile("\\d+");

    /// The file extensions recognized as plugin archives.
    private static final Set<String> PLUGIN_EXTENSIONS = Set.of("jar", "hmp");

    /// The launcher-wide manager instance.
    private static final PluginManager INSTANCE = new PluginManager(resolveDefaultPluginsDirectory());

    /// The directory scanned for plugin archives and holding plugin data.
    private final Path pluginsDirectory;

    /// All discovered plugins in JAR file order, including failed ones.
    private final List<LoadedPlugin> pluginList = new ArrayList<>();

    /// Plugins addressable by their declared id.
    private final Map<String, LoadedPlugin> pluginsById = new ConcurrentHashMap<>();

    /// All pages registered by plugins, including pages of inactive plugins.
    private final List<RegisteredPage> registeredPages = new ArrayList<>();

    /// The active pages of enabled plugins, exposed to the UI.
    private final ObservableList<RegisteredPage> activePages = FXCollections.observableArrayList();

    /// An unmodifiable view of [#activePages].
    private final @UnmodifiableView ObservableList<RegisteredPage> activePagesView = FXCollections.unmodifiableObservableList(activePages);

    /// Event listeners registered by plugins.
    private final CopyOnWriteArrayList<ListenerEntry<?>> listeners = new CopyOnWriteArrayList<>();

    /// The ids of plugins the user disabled; persisted in [#DISABLED_STATE_FILE].
    private final Set<String> disabledIds = new LinkedHashSet<>();

    /// UI actions queued before the JavaFX toolkit was started.
    private final List<Runnable> pendingUiActions = new ArrayList<>();

    /// Whether the plugin directory has been scanned already.
    private boolean loaded;

    /// Whether [#shutdown()] has completed.
    private boolean shutDown;

    /// Gson instance used to parse descriptors.
    private final Gson gson = new Gson();

    /// Returns the launcher-wide plugin manager.
    ///
    /// @return the singleton manager
    public static PluginManager getInstance() {
        return INSTANCE;
    }

    /// Resolves the default plugin directory from the override property or the HMCL local home.
    ///
    /// @return the absolute plugin directory path
    private static Path resolveDefaultPluginsDirectory() {
        String override = System.getProperty(PLUGINS_DIRECTORY_PROPERTY);
        if (override != null && !override.isBlank()) {
            return Path.of(override.trim()).toAbsolutePath().normalize();
        }
        return Metadata.HMCL_LOCAL_HOME.resolve("plugins");
    }

    /// Creates a manager bound to the given directory.
    ///
    /// The launcher uses [#getInstance()]; this constructor exists for tests.
    ///
    /// @param pluginsDirectory the directory scanned for plugin archives
    PluginManager(Path pluginsDirectory) {
        this.pluginsDirectory = Objects.requireNonNull(pluginsDirectory, "pluginsDirectory").toAbsolutePath().normalize();
    }

    /// Returns the directory scanned for plugin archives.
    ///
    /// @return the plugin directory
    public Path getPluginsDirectory() {
        return pluginsDirectory;
    }

    /// Returns all discovered plugins in JAR file order.
    ///
    /// @return an immutable snapshot of the discovered plugins
    public synchronized List<LoadedPlugin> getPlugins() {
        return List.copyOf(pluginList);
    }

    /// Returns a plugin by its id.
    ///
    /// @param pluginId the plugin id
    /// @return the plugin, or `null` when no plugin with that id exists
    public @Nullable LoadedPlugin getPlugin(String pluginId) {
        return pluginsById.get(pluginId);
    }

    /// Returns an observable, unmodifiable view of the pages of enabled plugins.
    ///
    /// The list is updated on the JavaFX application thread when plugins are enabled, disabled
    /// or reloaded, so UI bindings may listen to it directly.
    ///
    /// @return the observable view of active pages
    public @UnmodifiableView ObservableList<RegisteredPage> getActivePages() {
        return activePagesView;
    }

    /// Scans the plugin directory and loads every enabled plugin.
    ///
    /// Calling this method more than once has no effect until [#reloadAll()] or after
    /// [#shutdown()]. Every failure is contained: the affected plugin is recorded as failed and
    /// the remaining plugins still load.
    public synchronized void loadAll() {
        if (loaded || shutDown) {
            return;
        }
        loaded = true;

        try {
            Files.createDirectories(pluginsDirectory);
        } catch (IOException e) {
            LOG.warning("[Plugin] Failed to create plugin directory: " + pluginsDirectory, e);
        }

        disabledIds.clear();
        disabledIds.addAll(readDisabledIds());

        List<Path> jars = discoverPluginFiles();
        LOG.info("[Plugin] Scanning plugin directory " + pluginsDirectory + " (" + jars.size() + " file(s))");
        loadJars(jars);

        int enabled = 0;
        int failed = 0;
        for (LoadedPlugin plugin : pluginList) {
            switch (plugin.getState()) {
                case ENABLED -> enabled++;
                case FAILED -> failed++;
                default -> {
                }
            }
        }
        LOG.info("[Plugin] Loaded " + enabled + " plugin(s), " + failed + " failed, " + pluginList.size() + " discovered");
    }

    /// Reloads every plugin from disk.
    ///
    /// Active plugins are disabled first, all class loaders are closed and the directory is
    /// scanned again. Must be called on the JavaFX application thread when the UI is running.
    public synchronized void reloadAll() {
        teardown(false);
        loaded = false;
        shutDown = false;
        loadAll();
    }

    /// Fires [ApplicationStoppingEvent], disables all plugins and closes their class loaders.
    ///
    /// Subsequent calls have no effect. Must be called on the JavaFX application thread when the
    /// UI is running.
    public synchronized void shutdown() {
        if (shutDown) {
            return;
        }
        shutDown = true;
        loaded = false;
        teardown(true);
        LOG.info("[Plugin] All plugins have been shut down");
    }

    /// Enables or disables a plugin and persists the choice.
    ///
    /// Failed plugins cannot be enabled. When enabling a plugin that was disabled at startup it is
    /// initialized on demand. Runtime errors are logged and mark the plugin as failed.
    ///
    /// @param pluginId the plugin id
    /// @param enabled  `true` to enable, `false` to disable
    public synchronized void setEnabled(String pluginId, boolean enabled) {
        LoadedPlugin plugin = pluginsById.get(pluginId);
        if (plugin == null || plugin.isFailed()) {
            return;
        }
        if (enabled) {
            enablePlugin(plugin);
        } else {
            disablePlugin(plugin);
        }
    }

    /// Returns whether a plugin is currently enabled.
    ///
    /// @param pluginId the plugin id
    /// @return whether the plugin exists and is enabled
    public boolean isEnabled(String pluginId) {
        LoadedPlugin plugin = pluginsById.get(pluginId);
        return plugin != null && plugin.isEnabled();
    }

    /// Fires [LauncherReadyEvent] on the JavaFX application thread and flushes queued UI actions.
    public void fireLauncherReady() {
        List<Runnable> actions;
        synchronized (this) {
            actions = new ArrayList<>(pendingUiActions);
            pendingUiActions.clear();
        }
        for (Runnable action : actions) {
            try {
                action.run();
            } catch (Throwable e) {
                LOG.warning("[Plugin] Queued UI action failed", e);
            }
        }
        fireEvent(new LauncherReadyEvent());
    }

    /// Fires [GameLaunchEvent] so plugins can modify the launch options.
    ///
    /// @param instanceId    the id of the game instance being launched
    /// @param gameDirectory the game directory of the selected repository
    /// @param options       the launch options builder about to be used
    public void fireGameLaunch(GameInstanceID instanceId, Path gameDirectory, LaunchOptions.Builder options) {
        fireEvent(new GameLaunchEvent(instanceId, gameDirectory, options));
    }

    /// Fires [GameProcessStartedEvent].
    ///
    /// @param instanceId    the id of the launched game instance
    /// @param processId     the process id of the game process
    /// @param gameDirectory the game directory of the selected repository
    public void fireGameProcessStarted(GameInstanceID instanceId, long processId, Path gameDirectory) {
        fireEvent(new GameProcessStartedEvent(instanceId, processId, gameDirectory));
    }

    /// Fires [GameExitedEvent].
    ///
    /// @param instanceId the id of the game instance that exited
    /// @param exitCode   the process exit code
    /// @param exitType   the exit category name
    public void fireGameExited(GameInstanceID instanceId, int exitCode, @Nullable String exitType) {
        fireEvent(new GameExitedEvent(instanceId, exitCode, exitType));
    }

    /// Runs an action on the JavaFX application thread, queueing it while the toolkit is not ready.
    ///
    /// @param action the action to run
    public void runOnUiThread(Runnable action) {
        if (Platform.isFxApplicationThread()) {
            try {
                action.run();
            } catch (Throwable e) {
                LOG.warning("[Plugin] UI action failed", e);
            }
            return;
        }
        try {
            Platform.runLater(action);
        } catch (IllegalStateException e) {
            // The JavaFX toolkit has not been started yet; run the action once the UI is ready.
            synchronized (this) {
                pendingUiActions.add(action);
            }
        }
    }

    /// Registers a plugin page; called by [PluginContextImpl].
    ///
    /// @param pluginId the owning plugin id
    /// @param page     the page description
    /// @throws IllegalArgumentException if the plugin already registered a page with the same id
    synchronized void registerPage(String pluginId, PluginPage page) {
        for (RegisteredPage existing : registeredPages) {
            if (existing.pluginId().equals(pluginId) && existing.page().getId().equals(page.getId())) {
                throw new IllegalArgumentException("Duplicate page id '" + page.getId() + "' for plugin " + pluginId);
            }
        }
        registeredPages.add(new RegisteredPage(pluginId, page));
        refreshActivePages();
    }

    /// Subscribes a plugin listener; called by [PluginContextImpl].
    ///
    /// @param pluginId  the owning plugin id
    /// @param eventType the event class to listen for
    /// @param listener  the listener
    /// @param <E>       the event type
    /// @return a subscription which removes the listener when closed
    <E> Subscription subscribe(String pluginId, Class<E> eventType, Consumer<? super E> listener) {
        ListenerEntry<E> entry = new ListenerEntry<>(pluginId, eventType, listener);
        listeners.add(entry);
        return () -> listeners.remove(entry);
    }

    /// Fires an event to all active plugins whose listeners match the event type.
    ///
    /// Listener exceptions are caught and logged so one faulty listener cannot break the event.
    ///
    /// @param event the event object
    void fireEvent(Object event) {
        for (ListenerEntry<?> entry : listeners) {
            if (!entry.eventType.isInstance(event)) {
                continue;
            }
            LoadedPlugin owner = pluginsById.get(entry.pluginId);
            if (owner == null || !owner.isEnabled()) {
                continue;
            }
            try {
                entry.dispatch(event);
            } catch (Throwable e) {
                LOG.warning("[Plugin:" + entry.pluginId + "] Listener for " + event.getClass().getSimpleName() + " failed", e);
            }
        }
    }

    /// Lists plugin archives in the plugin directory, sorted by file name.
    ///
    /// @return the plugin archive paths
    private List<Path> discoverPluginFiles() {
        if (!Files.isDirectory(pluginsDirectory)) {
            return List.of();
        }
        List<Path> result = new ArrayList<>();
        try (Stream<Path> stream = Files.list(pluginsDirectory)) {
            stream.filter(Files::isRegularFile)
                    .filter(path -> {
                        String name = path.getFileName().toString();
                        int dot = name.lastIndexOf('.');
                        if (dot < 0 || dot == name.length() - 1) {
                            return false;
                        }
                        return PLUGIN_EXTENSIONS.contains(name.substring(dot + 1).toLowerCase(Locale.ROOT));
                    })
                    .sorted(Comparator.comparing(path -> path.getFileName().toString()))
                    .forEach(result::add);
        } catch (IOException e) {
            LOG.warning("[Plugin] Failed to list plugin directory: " + pluginsDirectory, e);
        }
        return result;
    }

    /// Reads the persisted disabled plugin ids.
    ///
    /// @return the disabled plugin ids
    private Set<String> readDisabledIds() {
        Path file = pluginsDirectory.resolve(DISABLED_STATE_FILE);
        if (!Files.isRegularFile(file)) {
            return Set.of();
        }
        Set<String> result = new LinkedHashSet<>();
        try {
            for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                String id = line.trim();
                if (!id.isEmpty() && !id.startsWith("#")) {
                    result.add(id);
                }
            }
        } catch (IOException e) {
            LOG.warning("[Plugin] Failed to read plugin state file: " + file, e);
        }
        return result;
    }

    /// Persists the disabled plugin ids.
    private void saveDisabledState() {
        Path file = pluginsDirectory.resolve(DISABLED_STATE_FILE);
        try {
            Files.createDirectories(pluginsDirectory);
            Files.write(file, disabledIds, StandardCharsets.UTF_8);
        } catch (IOException e) {
            LOG.warning("[Plugin] Failed to save plugin state file: " + file, e);
        }
    }

    /// Parses, validates, orders and initializes the discovered plugin archives.
    ///
    /// @param jars the plugin archives in file order
    private void loadJars(List<Path> jars) {
        List<JarRecord> records = new ArrayList<>(jars.size());
        Map<String, JarRecord> byId = new LinkedHashMap<>();

        // First pass: read and validate descriptors.
        for (Path jar : jars) {
            JarRecord record = new JarRecord(jar);
            records.add(record);
            try {
                PendingPlugin pending = readDescriptor(jar);
                record.infoHint = pending.info();
                JarRecord existing = byId.get(pending.info().id());
                if (existing != null) {
                    record.failureMessage = "Duplicate plugin id '" + pending.info().id()
                            + "' (already provided by " + existing.jar.getFileName() + ")";
                    continue;
                }
                if (pending.minLauncherVersion() != null
                        && !isLauncherVersionAtLeast(Metadata.VERSION, pending.minLauncherVersion())) {
                    record.failureMessage = "Requires launcher version " + pending.minLauncherVersion()
                            + " or newer (current: " + Metadata.VERSION + ")";
                    continue;
                }
                record.pending = pending;
                byId.put(pending.info().id(), record);
            } catch (Exception | LinkageError e) {
                record.failureMessage = describeError(e);
            }
        }

        // Second pass: resolve dependencies into initialization order.
        List<PendingPlugin> order = new ArrayList<>();
        Set<String> visiting = new LinkedHashSet<>();
        Set<String> visited = new HashSet<>();
        for (JarRecord record : records) {
            if (record.pending != null) {
                visit(record, byId, order, visiting, visited);
            }
        }

        // Third pass: create records and initialize plugins in dependency order.
        Map<String, LoadedPlugin> pendingToLoaded = new HashMap<>();
        for (JarRecord record : records) {
            if (record.pending == null) {
                continue;
            }
            PendingPlugin pending = record.pending;
            LoadedPlugin plugin = new LoadedPlugin(pending.info(), pending.descriptor(),
                    pending.minLauncherVersion(), pending.dependencies());
            record.loadedPlugin = plugin;
            pendingToLoaded.put(pending.info().id(), plugin);
            pluginsById.put(pending.info().id(), plugin);
        }

        for (PendingPlugin pending : order) {
            LoadedPlugin plugin = pendingToLoaded.get(pending.info().id());
            if (plugin == null) {
                continue;
            }
            if (disabledIds.contains(pending.info().id())) {
                plugin.setState(LoadedPlugin.State.DISABLED);
            } else {
                initialize(plugin);
            }
        }

        for (JarRecord record : records) {
            if (record.loadedPlugin != null) {
                pluginList.add(record.loadedPlugin);
            } else {
                PluginInfo info = record.infoHint != null
                        ? record.infoHint
                        : new PluginInfo(fileStem(record.jar), fileStem(record.jar), "", "", "", record.jar);
                String message = record.failureMessage != null ? record.failureMessage : "Unknown error";
                pluginList.add(LoadedPlugin.failed(info, message));
            }
        }
    }

    /// Resolves one pending plugin and its dependencies into initialization order.
    ///
    /// Failures (missing dependency, circular dependency, failed dependency) are recorded on the
    /// affected record so the plugin is later reported as failed instead of being initialized.
    ///
    /// @param record   the record to visit
    /// @param byId     valid records indexed by plugin id
    /// @param order    receives plugins in dependency-first order
    /// @param visiting ids currently on the recursion stack
    /// @param visited  ids already placed into `order`
    /// @return whether the record is valid and ordered
    private static boolean visit(JarRecord record, Map<String, JarRecord> byId, List<PendingPlugin> order,
                                 Set<String> visiting, Set<String> visited) {
        PendingPlugin pending = record.pending;
        if (pending == null) {
            return false;
        }
        String id = pending.info().id();
        if (visited.contains(id)) {
            return true;
        }
        if (!visiting.add(id)) {
            record.failureMessage = "Circular plugin dependency detected involving '" + id + "'";
            record.pending = null;
            return false;
        }
        for (String dependencyId : pending.dependencies()) {
            JarRecord dependency = byId.get(dependencyId);
            if (dependency == null) {
                record.failureMessage = "Missing plugin dependency: " + dependencyId;
                record.pending = null;
                visiting.remove(id);
                visited.add(id);
                return false;
            }
            if (dependency.pending == null || !visit(dependency, byId, order, visiting, visited)) {
                record.failureMessage = "Plugin dependency failed: " + dependencyId;
                record.pending = null;
                visiting.remove(id);
                visited.add(id);
                return false;
            }
        }
        visiting.remove(id);
        visited.add(id);
        order.add(pending);
        return true;
    }

    /// Instantiates and initializes a plugin, running `onLoad` and `onEnable`.
    ///
    /// @param plugin the plugin record with a valid descriptor
    /// @return whether initialization succeeded
    private boolean initialize(LoadedPlugin plugin) {
        String id = plugin.getInfo().id();
        PluginDescriptor descriptor = plugin.getDescriptor();
        PluginClassLoader classLoader = null;
        HmclPlugin instance = null;
        try {
            String entry = descriptor.entry == null ? "" : descriptor.entry.trim();
            if (entry.isEmpty()) {
                throw new PluginLoadException("Missing 'entry' field in " + DESCRIPTOR_FILE);
            }
            classLoader = new PluginClassLoader(plugin.getInfo().source());
            Class<?> pluginClass;
            try {
                pluginClass = Class.forName(entry, true, classLoader);
            } catch (ClassNotFoundException | LinkageError e) {
                throw new PluginLoadException("Entry class not found: " + entry, e);
            }
            if (!HmclPlugin.class.isAssignableFrom(pluginClass)) {
                throw new PluginLoadException("Entry class does not implement HmclPlugin: " + entry);
            }
            try {
                instance = (HmclPlugin) pluginClass.getDeclaredConstructor().newInstance();
            } catch (ReflectiveOperationException e) {
                throw new PluginLoadException("Failed to instantiate " + entry, e);
            }
            PluginContextImpl context = new PluginContextImpl(this, plugin);
            plugin.attach(classLoader, instance, context);
            plugin.clearError();
            plugin.setState(LoadedPlugin.State.LOADED);
            instance.onLoad(context);
            instance.onEnable();
            plugin.setState(LoadedPlugin.State.ENABLED);
            refreshActivePages();
            LOG.info("[Plugin:" + id + "] Loaded " + plugin.getInfo().name() + " " + plugin.getInfo().version());
            return true;
        } catch (Throwable e) {
            LOG.warning("[Plugin:" + id + "] Failed to load plugin " + plugin.getInfo().source(), e);
            if (instance != null) {
                try {
                    instance.onDisable();
                } catch (Throwable ignored) {
                    // The plugin already failed; ignore cleanup errors.
                }
            }
            removeRegistrations(id);
            plugin.clearRuntime();
            if (classLoader != null) {
                try {
                    classLoader.close();
                } catch (IOException ignored) {
                    // Best-effort cleanup.
                }
            }
            plugin.fail(describeError(e));
            refreshActivePages();
            return false;
        }
    }

    /// Enables a loaded or disabled plugin.
    ///
    /// @param plugin the plugin to enable
    private void enablePlugin(LoadedPlugin plugin) {
        if (plugin.isEnabled()) {
            return;
        }
        String id = plugin.getInfo().id();
        disabledIds.remove(id);
        saveDisabledState();

        if (plugin.getInstance() == null) {
            initialize(plugin);
            return;
        }
        try {
            HmclPlugin instance = plugin.getInstance();
            if (instance != null) {
                instance.onEnable();
            }
            plugin.setState(LoadedPlugin.State.ENABLED);
            refreshActivePages();
            LOG.info("[Plugin:" + id + "] Enabled");
        } catch (Throwable e) {
            LOG.warning("[Plugin:" + id + "] Failed to enable plugin", e);
            removeRegistrations(id);
            plugin.fail(describeError(e));
            refreshActivePages();
        }
    }

    /// Disables an enabled plugin.
    ///
    /// @param plugin the plugin to disable
    private void disablePlugin(LoadedPlugin plugin) {
        if (!plugin.isEnabled()) {
            return;
        }
        String id = plugin.getInfo().id();
        disabledIds.add(id);
        saveDisabledState();

        try {
            HmclPlugin instance = plugin.getInstance();
            if (instance != null) {
                instance.onDisable();
            }
        } catch (Throwable e) {
            LOG.warning("[Plugin:" + id + "] onDisable failed", e);
        }
        plugin.setState(LoadedPlugin.State.DISABLED);
        refreshActivePages();
        LOG.info("[Plugin:" + id + "] Disabled");
    }

    /// Disables plugins, releases their class loaders and clears registrations.
    ///
    /// @param fireStoppingEvent whether to fire [ApplicationStoppingEvent] first
    private void teardown(boolean fireStoppingEvent) {
        if (fireStoppingEvent) {
            fireEvent(new ApplicationStoppingEvent());
        }
        List<LoadedPlugin> snapshot = new ArrayList<>(pluginList);
        for (int i = snapshot.size() - 1; i >= 0; i--) {
            LoadedPlugin plugin = snapshot.get(i);
            if (plugin.isEnabled()) {
                try {
                    HmclPlugin instance = plugin.getInstance();
                    if (instance != null) {
                        instance.onDisable();
                    }
                } catch (Throwable e) {
                    LOG.warning("[Plugin:" + plugin.getInfo().id() + "] onDisable failed", e);
                }
                plugin.setState(LoadedPlugin.State.DISABLED);
            }
            PluginClassLoader classLoader = plugin.getClassLoader();
            plugin.clearRuntime();
            if (classLoader != null) {
                try {
                    classLoader.close();
                } catch (IOException e) {
                    LOG.warning("[Plugin:" + plugin.getInfo().id() + "] Failed to close plugin class loader", e);
                }
            }
        }
        pluginList.clear();
        pluginsById.clear();
        registeredPages.clear();
        listeners.clear();
        DownloadHooks.clear();
        refreshActivePages();
    }

    /// Removes all pages, listeners and download interceptors registered by the given plugin.
    ///
    /// @param pluginId the plugin id
    private void removeRegistrations(String pluginId) {
        registeredPages.removeIf(page -> page.pluginId().equals(pluginId));
        listeners.removeIf(entry -> entry.pluginId.equals(pluginId));
        DownloadHooks.removeAll(pluginId);
    }

    /// Recomputes the active page list from registered pages and plugin states.
    private void refreshActivePages() {
        List<RegisteredPage> active = new ArrayList<>();
        for (RegisteredPage page : registeredPages) {
            LoadedPlugin owner = pluginsById.get(page.pluginId());
            if (owner != null && owner.isEnabled()) {
                active.add(page);
            }
        }
        active.sort(Comparator.comparing(RegisteredPage::pluginId)
                .thenComparingInt(page -> page.page().getOrder())
                .thenComparing(page -> page.page().getId()));
        if (!activePages.equals(active)) {
            activePages.setAll(active);
        }
    }

    /// Reads and validates the descriptor of one plugin JAR.
    ///
    /// @param jar the plugin archive
    /// @return the pending plugin
    /// @throws IOException          if the archive cannot be read
    /// @throws PluginLoadException  if the descriptor is missing or invalid
    private PendingPlugin readDescriptor(Path jar) throws IOException, PluginLoadException {
        try (JarFile jarFile = new JarFile(jar.toFile())) {
            JarEntry entry = jarFile.getJarEntry(DESCRIPTOR_FILE);
            if (entry == null) {
                entry = jarFile.getJarEntry("META-INF/" + DESCRIPTOR_FILE);
            }
            if (entry == null) {
                throw new PluginLoadException("Missing " + DESCRIPTOR_FILE + " in " + jar.getFileName());
            }
            PluginDescriptor descriptor;
            try (InputStream input = jarFile.getInputStream(entry);
                 Reader reader = new InputStreamReader(input, StandardCharsets.UTF_8)) {
                descriptor = gson.fromJson(reader, PluginDescriptor.class);
            } catch (JsonParseException e) {
                throw new PluginLoadException("Invalid " + DESCRIPTOR_FILE + ": " + e.getMessage(), e);
            }
            if (descriptor == null) {
                throw new PluginLoadException(DESCRIPTOR_FILE + " is empty");
            }

            String id = normalize(descriptor.id);
            if (id.isEmpty() || !ID_PATTERN.matcher(id).matches()) {
                throw new PluginLoadException("Invalid plugin id: " + (descriptor.id == null ? "<missing>" : "'" + descriptor.id + "'"));
            }
            String entryClassName = normalize(descriptor.entry);
            if (entryClassName.isEmpty()) {
                throw new PluginLoadException("Missing 'entry' field in " + DESCRIPTOR_FILE);
            }
            String name = normalize(descriptor.name);
            if (name.isEmpty()) {
                name = id;
            }
            String version = normalize(descriptor.version);
            if (version.isEmpty()) {
                version = "0.0.0";
            }
            String minLauncherVersion = normalize(descriptor.minLauncherVersion);
            PluginInfo pluginInfo = new PluginInfo(id, name, version,
                    normalize(descriptor.author), normalize(descriptor.description), jar);
            PluginDescriptor normalized = new PluginDescriptor();
            normalized.id = id;
            normalized.name = name;
            normalized.version = version;
            normalized.author = pluginInfo.author();
            normalized.description = pluginInfo.description();
            normalized.entry = entryClassName;
            normalized.minLauncherVersion = minLauncherVersion.isEmpty() ? null : minLauncherVersion;
            normalized.dependencies = descriptor.dependencyIds();
            return new PendingPlugin(normalized, pluginInfo,
                    normalized.minLauncherVersion,
                    descriptor.dependencyIds());
        }
    }

    /// Trims a nullable string, returning an empty string for `null`.
    ///
    /// @param value the value to normalize
    /// @return the trimmed value, never `null`
    private static String normalize(@Nullable String value) {
        return value == null ? "" : value.trim();
    }

    /// Returns the file name of a path without its extension.
    ///
    /// @param path the path
    /// @return the file stem
    private static String fileStem(Path path) {
        String name = path.getFileName().toString();
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    /// Describes an error for display in the plugin management page.
    ///
    /// @param error the error
    /// @return a concise human-readable description
    static String describeError(Throwable error) {
        String message = error.getMessage();
        String description = message == null || message.isBlank()
                ? error.getClass().getName()
                : error.getClass().getSimpleName() + ": " + message;
        Throwable cause = error.getCause();
        if (cause != null && cause != error) {
            String causeMessage = cause.getMessage();
            String causeText = causeMessage == null || causeMessage.isBlank()
                    ? cause.getClass().getName()
                    : cause.getClass().getSimpleName() + ": " + causeMessage;
            return description + " (" + causeText + ")";
        }
        return description;
    }

    /// Returns whether `currentVersion` is at least `requiredVersion`.
    ///
    /// Versions are compared by their numeric components (for example `3.18.1` against `3.18`).
    /// Development builds whose version contains no digits are treated as satisfying any requirement.
    ///
    /// @param currentVersion  the version of the running launcher
    /// @param requiredVersion the minimum version declared by a plugin
    /// @return whether the requirement is satisfied
    static boolean isLauncherVersionAtLeast(String currentVersion, String requiredVersion) {
        int[] current = parseVersionNumbers(currentVersion);
        int[] required = parseVersionNumbers(requiredVersion);
        if (current.length == 0 || required.length == 0) {
            return true;
        }
        for (int i = 0; i < required.length; i++) {
            int value = i < current.length ? current[i] : 0;
            if (value != required[i]) {
                return value > required[i];
            }
        }
        return true;
    }

    /// Extracts the numeric components of a version string.
    ///
    /// @param version the version string
    /// @return the numeric components in order
    private static int[] parseVersionNumbers(String version) {
        List<Integer> numbers = new ArrayList<>();
        Matcher matcher = DIGITS_PATTERN.matcher(version);
        while (matcher.find()) {
            try {
                numbers.add(Integer.parseInt(matcher.group()));
            } catch (NumberFormatException ignored) {
                numbers.add(Integer.MAX_VALUE);
            }
        }
        int[] result = new int[numbers.size()];
        for (int i = 0; i < result.length; i++) {
            result[i] = numbers.get(i);
        }
        return result;
    }

    /// A validated descriptor waiting to be initialized.
    ///
    /// @param descriptor         the normalized descriptor
    /// @param info               the plugin metadata
    /// @param minLauncherVersion the minimum launcher version, or `null`
    /// @param dependencies       the ids of plugins this plugin depends on
    private record PendingPlugin(PluginDescriptor descriptor, PluginInfo info,
                                 @Nullable String minLauncherVersion, List<String> dependencies) {
    }

    /// Bookkeeping for one JAR file during [#loadAll()].
    @NotNullByDefault
    private static final class JarRecord {
        /// The JAR file.
        private final Path jar;
        /// The validated plugin, or `null` when validation failed.
        private @Nullable PendingPlugin pending;
        /// Metadata parsed before a later validation step failed.
        private @Nullable PluginInfo infoHint;
        /// The reason the plugin failed, or `null`.
        private @Nullable String failureMessage;
        /// The runtime record created for a valid plugin.
        private @Nullable LoadedPlugin loadedPlugin;

        /// Creates a record for the given JAR.
        ///
        /// @param jar the JAR file
        JarRecord(Path jar) {
            this.jar = jar;
        }
    }

    /// One event listener registration.
    ///
    /// @param <E> the event type
    @NotNullByDefault
    private static final class ListenerEntry<E> {
        /// The id of the plugin that registered the listener.
        private final String pluginId;
        /// The event type the listener accepts.
        private final Class<E> eventType;
        /// The listener callback.
        private final Consumer<? super E> listener;

        /// Creates a listener entry.
        ///
        /// @param pluginId  the owning plugin id
        /// @param eventType the event type
        /// @param listener  the listener callback
        ListenerEntry(String pluginId, Class<E> eventType, Consumer<? super E> listener) {
            this.pluginId = pluginId;
            this.eventType = eventType;
            this.listener = listener;
        }

        /// Delivers an event whose runtime type was checked against [#eventType].
        ///
        /// @param event the event object
        void dispatch(Object event) {
            listener.accept(eventType.cast(event));
        }
    }
}

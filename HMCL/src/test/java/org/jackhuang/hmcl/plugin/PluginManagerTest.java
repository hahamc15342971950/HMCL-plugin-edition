// SPDX-FileCopyrightText: Copyright (C) 2026 The HMCL Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.jackhuang.hmcl.plugin;

import org.jackhuang.hmcl.game.GameInstanceID;
import org.jackhuang.hmcl.game.LaunchOptions;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/// Verifies plugin discovery, lifecycle, registration, failure isolation and state persistence.
@NotNullByDefault
class PluginManagerTest {

    /// A fresh temporary plugin directory for each test.
    @TempDir
    Path tempDir;

    /// Resets the observable state of [TestPlugin] before each test.
    @BeforeEach
    void resetPluginState() {
        TestPlugin.reset();
    }

    /// Builds a minimal valid descriptor for [TestPlugin].
    private static String validDescriptor(String id) {
        return """
                {"id":"%s","name":"Test Plugin","version":"1.2.3","author":"Tester","description":"A test plugin","entry":"org.jackhuang.hmcl.plugin.TestPlugin"}
                """.formatted(id);
    }

    /// Writes a plugin JAR containing the given descriptor (if non-null) and class files.
    private static void writeJar(Path jar, @Nullable String descriptorJson, Class<?>... classes) throws IOException {
        try (OutputStream fileOut = Files.newOutputStream(jar);
             JarOutputStream out = new JarOutputStream(fileOut)) {
            if (descriptorJson != null) {
                out.putNextEntry(new JarEntry("hmcl-plugin.json"));
                out.write(descriptorJson.getBytes(StandardCharsets.UTF_8));
                out.closeEntry();
            }
            for (Class<?> clazz : classes) {
                String resource = clazz.getName().replace('.', '/') + ".class";
                try (InputStream in = clazz.getClassLoader().getResourceAsStream(resource)) {
                    out.putNextEntry(new JarEntry(resource));
                    out.write(Objects.requireNonNull(in, resource).readAllBytes());
                    out.closeEntry();
                }
            }
        }
    }

    /// Finds a discovered plugin by its source JAR file name.
    private static @Nullable LoadedPlugin findByFile(PluginManager manager, String fileName) {
        for (LoadedPlugin plugin : manager.getPlugins()) {
            if (plugin.getInfo().source().getFileName().toString().equals(fileName)) {
                return plugin;
            }
        }
        return null;
    }

    /// A valid plugin is discovered, enabled, exposes its page and receives launch events.
    @Test
    void loadsPluginAndFiresEvents() throws IOException {
        writeJar(tempDir.resolve("test-plugin.jar"), validDescriptor("test.plugin"), TestPlugin.class);

        PluginManager manager = new PluginManager(tempDir);
        manager.loadAll();
        LoadedPlugin plugin;
        try {
            List<LoadedPlugin> plugins = manager.getPlugins();
            assertEquals(1, plugins.size());
            plugin = plugins.get(0);
            assertEquals(LoadedPlugin.State.ENABLED, plugin.getState());
            assertEquals("test.plugin", plugin.getInfo().id());
            assertEquals("Test Plugin", plugin.getInfo().name());
            assertEquals("1.2.3", plugin.getInfo().version());
            assertEquals("Tester", plugin.getInfo().author());
            assertEquals("A test plugin", plugin.getInfo().description());
            assertEquals(1, TestPlugin.LOAD_COUNT.get());
            assertEquals(1, TestPlugin.ENABLE_COUNT.get());
            assertEquals(1, manager.getActivePages().size());
            assertEquals("test-page", manager.getActivePages().get(0).page().getId());
            assertEquals("test.plugin", manager.getActivePages().get(0).pluginId());

            assertNotNull(TestPlugin.lastContext);
            assertEquals(Path.of(tempDir.toAbsolutePath().toString(), "data", "test.plugin").normalize(),
                    TestPlugin.lastContext.getDataDirectory());
            assertTrue(Files.isDirectory(TestPlugin.lastContext.getDataDirectory()));

            LaunchOptions.Builder builder = new LaunchOptions.Builder();
            manager.fireGameLaunch(new GameInstanceID("demo"), tempDir, builder);
            assertTrue(builder.getJavaArguments().contains("-Dtest.plugin=true"));

            // runOnUiThread before the JavaFX toolkit starts must queue instead of throwing.
            AtomicBoolean ran = new AtomicBoolean();
            TestPlugin.lastContext.runOnUiThread(() -> ran.set(true));
            manager.fireLauncherReady();
            assertTrue(ran.get());
        } finally {
            manager.shutdown();
        }
        assertEquals(1, TestPlugin.DISABLE_COUNT.get());
        assertEquals(0, manager.getActivePages().size());
        assertEquals(LoadedPlugin.State.DISABLED, plugin.getState());
    }

    /// Invalid archives are reported as failed plugins without affecting valid ones.
    @Test
    void containsInvalidPluginFailures() throws IOException {
        writeJar(tempDir.resolve("01-valid.jar"), validDescriptor("a.valid"), TestPlugin.class);
        writeJar(tempDir.resolve("02-no-descriptor.jar"), null, TestPlugin.class);
        writeJar(tempDir.resolve("03-bad-json.jar"), "{not valid json", TestPlugin.class);
        writeJar(tempDir.resolve("04-bad-id.jar"),
                """
                {"id":"Bad Id!","entry":"org.jackhuang.hmcl.plugin.TestPlugin"}
                """, TestPlugin.class);
        writeJar(tempDir.resolve("05-bad-entry.jar"),
                """
                {"id":"bad.entry","entry":"com.example.DoesNotExist"}
                """, TestPlugin.class);

        PluginManager manager = new PluginManager(tempDir);
        manager.loadAll();
        try {
            assertEquals(5, manager.getPlugins().size());

            LoadedPlugin valid = findByFile(manager, "01-valid.jar");
            assertNotNull(valid);
            assertEquals(LoadedPlugin.State.ENABLED, valid.getState());

            for (String failedName : List.of("02-no-descriptor.jar", "03-bad-json.jar", "04-bad-id.jar", "05-bad-entry.jar")) {
                LoadedPlugin failed = findByFile(manager, failedName);
                assertNotNull(failed, failedName);
                assertTrue(failed.isFailed(), failedName);
                assertNotNull(failed.getErrorMessage(), failedName);
                assertFalse(failed.getErrorMessage().isBlank(), failedName);
            }

            assertEquals(1, manager.getActivePages().size());
            assertEquals(1, TestPlugin.LOAD_COUNT.get());
        } finally {
            manager.shutdown();
        }
    }

    /// A plugin whose `onLoad` throws is marked as failed and leaves no registered pages behind.
    @Test
    void failedLifecycleCleansUpRegistrations() throws IOException {
        writeJar(tempDir.resolve("failing.jar"), validDescriptor("failing.plugin"), TestPlugin.class);
        TestPlugin.failOnLoad = true;

        PluginManager manager = new PluginManager(tempDir);
        manager.loadAll();
        try {
            LoadedPlugin plugin = manager.getPlugin("failing.plugin");
            assertNotNull(plugin);
            assertTrue(plugin.isFailed());
            assertNotNull(plugin.getErrorMessage());
            assertTrue(plugin.getErrorMessage().contains("boom on load"));
            assertTrue(manager.getActivePages().isEmpty());
        } finally {
            manager.shutdown();
        }
    }

    /// Duplicate ids and missing dependencies are rejected while valid plugins still load.
    @Test
    void rejectsDuplicatesAndMissingDependencies() throws IOException {
        writeJar(tempDir.resolve("01-first.jar"), validDescriptor("dup.id"), TestPlugin.class);
        writeJar(tempDir.resolve("02-second.jar"), validDescriptor("dup.id"), TestPlugin.class);
        writeJar(tempDir.resolve("03-dependent.jar"),
                """
                {"id":"dependent.plugin","name":"Dependent","version":"1.0.0","entry":"org.jackhuang.hmcl.plugin.TestPlugin","dependencies":["test.plugin"]}
                """, TestPlugin.class);
        writeJar(tempDir.resolve("04-missing.jar"),
                """
                {"id":"missing.dep.plugin","name":"Missing Dep","version":"1.0.0","entry":"org.jackhuang.hmcl.plugin.TestPlugin","dependencies":["no.such.plugin"]}
                """, TestPlugin.class);
        writeJar(tempDir.resolve("05-test.jar"), validDescriptor("test.plugin"), TestPlugin.class);

        PluginManager manager = new PluginManager(tempDir);
        manager.loadAll();
        try {
            LoadedPlugin first = findByFile(manager, "01-first.jar");
            LoadedPlugin second = findByFile(manager, "02-second.jar");
            LoadedPlugin dependent = findByFile(manager, "03-dependent.jar");
            LoadedPlugin missing = findByFile(manager, "04-missing.jar");
            assertNotNull(first);
            assertNotNull(second);
            assertNotNull(dependent);
            assertNotNull(missing);

            assertEquals(LoadedPlugin.State.ENABLED, first.getState());
            assertTrue(second.isFailed());
            assertNotNull(second.getErrorMessage());
            assertTrue(second.getErrorMessage().contains("Duplicate plugin id"));

            assertEquals(LoadedPlugin.State.ENABLED, dependent.getState());
            assertTrue(missing.isFailed());
            assertNotNull(missing.getErrorMessage());
            assertTrue(missing.getErrorMessage().contains("Missing plugin dependency"));

            assertEquals(3, manager.getActivePages().size());
        } finally {
            manager.shutdown();
        }
    }

    /// Disabling a plugin persists across restarts and enabling initializes it on demand.
    @Test
    void persistsDisabledStateAcrossManagers() throws IOException {
        writeJar(tempDir.resolve("test-plugin.jar"), validDescriptor("test.plugin"), TestPlugin.class);

        PluginManager first = new PluginManager(tempDir);
        first.loadAll();
        first.setEnabled("test.plugin", false);
        LoadedPlugin firstPlugin = first.getPlugin("test.plugin");
        assertNotNull(firstPlugin);
        assertEquals(LoadedPlugin.State.DISABLED, firstPlugin.getState());
        assertTrue(first.getActivePages().isEmpty());
        assertEquals(1, TestPlugin.DISABLE_COUNT.get());
        first.shutdown();
        assertEquals(1, TestPlugin.DISABLE_COUNT.get(), "shutdown must not disable a plugin twice");
        assertTrue(Files.isRegularFile(tempDir.resolve("disabled.txt")));

        TestPlugin.reset();
        PluginManager second = new PluginManager(tempDir);
        second.loadAll();
        try {
            LoadedPlugin plugin = second.getPlugin("test.plugin");
            assertNotNull(plugin);
            assertEquals(LoadedPlugin.State.DISABLED, plugin.getState());
            assertEquals(0, TestPlugin.LOAD_COUNT.get(), "disabled plugins must not be initialized at startup");
            assertTrue(second.getActivePages().isEmpty());

            second.setEnabled("test.plugin", true);
            assertEquals(LoadedPlugin.State.ENABLED, plugin.getState());
            assertEquals(1, TestPlugin.LOAD_COUNT.get());
            assertEquals(1, TestPlugin.ENABLE_COUNT.get());
            assertEquals(1, second.getActivePages().size());
            assertFalse(Files.readString(tempDir.resolve("disabled.txt"), StandardCharsets.UTF_8).contains("test.plugin"));
        } finally {
            second.shutdown();
        }
    }

    /// Reloading re-disables active plugins and picks up JARs added after startup.
    @Test
    void reloadPicksUpNewPlugins() throws IOException {
        writeJar(tempDir.resolve("01-test.jar"), validDescriptor("test.plugin"), TestPlugin.class);

        PluginManager manager = new PluginManager(tempDir);
        manager.loadAll();
        try {
            assertEquals(1, manager.getPlugins().size());

            writeJar(tempDir.resolve("02-extra.jar"), validDescriptor("extra.plugin"), TestPlugin.class);
            manager.reloadAll();

            assertEquals(2, manager.getPlugins().size());
            assertEquals(2, manager.getActivePages().size());
            assertEquals(LoadedPlugin.State.ENABLED, manager.getPlugin("extra.plugin") == null ? null : manager.getPlugin("extra.plugin").getState());
            assertTrue(TestPlugin.DISABLE_COUNT.get() >= 1);
        } finally {
            manager.shutdown();
        }
    }

    /// Exceptions thrown by listeners are contained and do not stop other listeners.
    @Test
    void isolatesListenerFailures() throws IOException {
        writeJar(tempDir.resolve("test-plugin.jar"), validDescriptor("test.plugin"), TestPlugin.class);
        TestPlugin.listenerThrows = true;

        PluginManager manager = new PluginManager(tempDir);
        manager.loadAll();
        try {
            LaunchOptions.Builder builder = new LaunchOptions.Builder();
            assertDoesNotThrow(() -> manager.fireGameLaunch(new GameInstanceID("demo"), tempDir, builder));
            assertTrue(builder.getJavaArguments().contains("-Dtest.plugin=true"));
        } finally {
            manager.shutdown();
        }
    }

    /// Version requirements are compared by numeric components.
    @Test
    void comparesVersionsByNumericComponents() {
        assertTrue(PluginManager.isLauncherVersionAtLeast("3.18.0.123", "3.18"));
        assertTrue(PluginManager.isLauncherVersionAtLeast("3.18", "3.18"));
        assertTrue(PluginManager.isLauncherVersionAtLeast("3.18.2", "3.18.2"));
        assertTrue(PluginManager.isLauncherVersionAtLeast("4.0", "3.18.9"));
        assertFalse(PluginManager.isLauncherVersionAtLeast("3.17.9", "3.18"));
        assertFalse(PluginManager.isLauncherVersionAtLeast("3.18.1", "3.18.2"));
        assertTrue(PluginManager.isLauncherVersionAtLeast("@develop@", "99.0"));
        assertNull(PluginManager.getInstance().getPlugin("no.such.plugin"));
    }
}

// SPDX-FileCopyrightText: Copyright (C) 2026 The HMCL Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.jackhuang.hmcl.plugin;

import javafx.scene.layout.Region;
import org.jackhuang.hmcl.plugin.api.HmclPlugin;
import org.jackhuang.hmcl.plugin.api.PluginContext;
import org.jackhuang.hmcl.plugin.api.PluginPage;
import org.jackhuang.hmcl.plugin.api.event.GameLaunchEvent;
import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;

import java.util.concurrent.atomic.AtomicInteger;

/// A test plugin packaged into temporary JARs by [PluginManagerTest].
@NotNullByDefault
public final class TestPlugin implements HmclPlugin {

    /// Number of `onLoad` invocations.
    public static final AtomicInteger LOAD_COUNT = new AtomicInteger();

    /// Number of `onEnable` invocations.
    public static final AtomicInteger ENABLE_COUNT = new AtomicInteger();

    /// Number of `onDisable` invocations.
    public static final AtomicInteger DISABLE_COUNT = new AtomicInteger();

    /// The last context passed to `onLoad`.
    public static volatile @Nullable PluginContext lastContext;

    /// Whether `onLoad` should throw.
    public static volatile boolean failOnLoad;

    /// Whether the launch listener should throw.
    public static volatile boolean listenerThrows;

    /// Resets all observable state.
    public static void reset() {
        LOAD_COUNT.set(0);
        ENABLE_COUNT.set(0);
        DISABLE_COUNT.set(0);
        lastContext = null;
        failOnLoad = false;
        listenerThrows = false;
    }

    /// {@inheritDoc}
    @Override
    public void onLoad(PluginContext context) throws Exception {
        LOAD_COUNT.incrementAndGet();
        lastContext = context;
        if (failOnLoad) {
            throw new IllegalStateException("boom on load");
        }
        context.registerPage(PluginPage.builder("test-page", "Test Page", Region::new).icon("EDIT").build());
        context.subscribe(GameLaunchEvent.class, event -> {
            event.addJvmArgument("-Dtest.plugin=true");
            if (listenerThrows) {
                throw new IllegalStateException("listener failure");
            }
        });
    }

    /// {@inheritDoc}
    @Override
    public void onEnable() {
        ENABLE_COUNT.incrementAndGet();
    }

    /// {@inheritDoc}
    @Override
    public void onDisable() {
        DISABLE_COUNT.incrementAndGet();
    }
}

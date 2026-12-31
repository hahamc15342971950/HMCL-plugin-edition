// SPDX-FileCopyrightText: Copyright (C) 2026 The HMCL Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.jackhuang.hmcl.plugin.sample;

import javafx.geometry.Insets;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TextArea;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import org.jackhuang.hmcl.plugin.api.HmclPlugin;
import org.jackhuang.hmcl.plugin.api.PluginContext;
import org.jackhuang.hmcl.plugin.api.PluginPage;
import org.jackhuang.hmcl.plugin.api.event.GameExitedEvent;
import org.jackhuang.hmcl.plugin.api.event.GameLaunchEvent;
import org.jackhuang.hmcl.plugin.api.event.GameProcessStartedEvent;
import org.jackhuang.hmcl.plugin.api.event.LauncherReadyEvent;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/// A small example plugin bundled with the launcher sources.
///
/// It demonstrates the main extension points of the plugin API:
/// - registering a page with {@link PluginPage},
/// - subscribing to lifecycle events,
/// - appending a JVM argument when a game is launched,
/// - storing data in the plugin data directory.
public final class SamplePlugin implements HmclPlugin {

    /// The host context handed to the plugin.
    private PluginContext context;

    /// How many game-launch events were observed.
    private volatile int launchEvents;

    /// A human-readable description of the most recent game event.
    private volatile String lastEvent = "暂无";

    /// The statistics label of the page, or `null` before the page is created.
    private Label statsLabel;

    /// {@inheritDoc}
    @Override
    public void onLoad(PluginContext context) {
        this.context = context;

        context.registerPage(PluginPage.builder("home", "启动笔记", this::createPage)
                .icon("EDIT")
                .order(0)
                .build());

        context.subscribe(LauncherReadyEvent.class, event ->
                context.getLogger().info("启动器界面已就绪"));

        context.subscribe(GameLaunchEvent.class, event -> {
            launchEvents++;
            lastEvent = "准备启动实例 " + event.getInstanceId() + "（目录：" + event.getGameDirectory() + "）";
            // Demonstrate launch hook support: pass a harmless system property to the game JVM.
            event.addJvmArgument("-Dhmcl.sample.plugin=true");
            updateStatsLabel();
        });

        context.subscribe(GameProcessStartedEvent.class, event -> {
            lastEvent = "实例 " + event.getInstanceId() + " 已启动，PID = " + event.getProcessId();
            updateStatsLabel();
        });

        context.subscribe(GameExitedEvent.class, event -> {
            lastEvent = "实例 " + event.getInstanceId() + " 已退出，退出码 = " + event.getExitCode()
                    + "（" + event.getExitType() + "）";
            updateStatsLabel();
        });
    }

    /// {@inheritDoc}
    @Override
    public void onEnable() {
        if (context != null) {
            context.getLogger().info("示例插件已启用");
        }
    }

    /// {@inheritDoc}
    @Override
    public void onDisable() {
        if (context != null) {
            context.getLogger().info("示例插件已禁用");
        }
    }

    /// Creates the page content on the JavaFX application thread.
    private VBox createPage() {
        PluginContext ctx = context;
        Path notesFile = ctx.getDataDirectory().resolve("notes.txt");

        VBox root = new VBox(10);
        root.setPadding(new Insets(16));

        Label title = new Label("启动笔记（示例插件）");
        title.setStyle("-fx-font-size: 20px; -fx-font-weight: bold;");

        Label hint = new Label("这个页面由示例插件提供，笔记保存在：" + notesFile);
        hint.setWrapText(true);

        statsLabel = new Label(statsText());

        TextArea notes = new TextArea();
        notes.setPromptText("在这里写下你的笔记，重启后仍然保留");
        notes.setPrefRowCount(6);
        try {
            if (Files.isRegularFile(notesFile)) {
                notes.setText(Files.readString(notesFile, StandardCharsets.UTF_8));
            }
        } catch (IOException e) {
            ctx.getLogger().warn("读取笔记失败", e);
        }

        Button save = new Button("保存笔记");
        save.setOnAction(e -> {
            try {
                Files.writeString(notesFile, notes.getText(), StandardCharsets.UTF_8);
                ctx.getLogger().info("笔记已保存");
                save.setText("已保存");
            } catch (IOException ex) {
                ctx.getLogger().error("保存笔记失败", ex);
                save.setText("保存失败");
            }
        });

        VBox.setVgrow(notes, Priority.ALWAYS);
        root.getChildren().addAll(title, hint, statsLabel, notes, save);
        return root;
    }

    /// Returns the current statistics text.
    private String statsText() {
        return "已捕获游戏启动事件 " + launchEvents + " 次；最近事件：" + lastEvent;
    }

    /// Refreshes the statistics label on the JavaFX application thread.
    private void updateStatsLabel() {
        PluginContext ctx = context;
        if (ctx == null) {
            return;
        }
        ctx.runOnUiThread(() -> {
            Label label = statsLabel;
            if (label != null) {
                label.setText(statsText());
            }
        });
    }
}

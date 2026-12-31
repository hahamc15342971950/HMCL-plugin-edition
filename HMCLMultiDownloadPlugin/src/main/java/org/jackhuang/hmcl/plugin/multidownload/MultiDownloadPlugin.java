// SPDX-FileCopyrightText: Copyright (C) 2026 The HMCL Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.jackhuang.hmcl.plugin.multidownload;

import javafx.geometry.Insets;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressBar;
import javafx.scene.control.Separator;
import javafx.scene.control.Spinner;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import org.jackhuang.hmcl.plugin.api.HmclPlugin;
import org.jackhuang.hmcl.plugin.api.PluginContext;
import org.jackhuang.hmcl.plugin.api.PluginPage;
import org.jackhuang.hmcl.plugin.api.download.DownloadContext;
import org.jackhuang.hmcl.plugin.api.event.LauncherReadyEvent;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/// The multi-threaded download plugin.
///
/// Registers a page under the plugin category of the sidebar and a
/// [org.jackhuang.hmcl.plugin.api.download.DownloadInterceptor]. The interceptor automatically
/// takes over mod, game file and resource downloads initiated by the launcher and transfers them
/// with [AutoDownloadHandler] / [MultiThreadDownloader] (parallel HTTP range requests). The page
/// lets the user toggle and tune the automatic takeover and also offers a manual single-file
/// downloader that accepts a pasted link.
public final class MultiDownloadPlugin implements HmclPlugin {

    /// The host context.
    private PluginContext context;

    /// The handler that takes over launcher-initiated downloads.
    private AutoDownloadHandler autoHandler;

    /// Whether automatic takeover of launcher downloads is enabled.
    private volatile boolean autoEnabled = true;

    /// The number of parallel connections used for each automatically taken-over file.
    private volatile int autoThreads = AutoDownloadHandler.DEFAULT_THREADS;

    /// The maximum number of files transferred concurrently by the plugin.
    private volatile int autoConcurrent = AutoDownloadHandler.DEFAULT_MAX_CONCURRENT;

    /// The minimum file size in kilobytes for a file to be taken over (`0` takes over everything).
    private volatile int autoMinSizeKB = AutoDownloadHandler.DEFAULT_MIN_SIZE_KB;

    /// The persistent configuration file.
    private Path configFile;

    /// The configuration format version written by this plugin release.
    private static final int CONFIG_VERSION = 2;

    /// The threshold default of plugin 1.1.0 that gets migrated to the new default on upgrade.
    private static final int LEGACY_DEFAULT_MIN_SIZE_KB = 64;

    /// The number of files taken over since the launcher started.
    private final AtomicLong autoFileCount = new AtomicLong();

    /// The number of launcher downloads that failed to be taken over and fell back to the built-in downloader.
    private final AtomicLong autoFailCount = new AtomicLong();

    /// A description of the most recent interception decision (taken over, skipped or failed).
    private volatile String lastAutoDecision = "";

    /// Whether a coalesced statistics refresh is already queued on the JavaFX thread.
    private final AtomicBoolean autoUiRefreshPending = new AtomicBoolean();

    /// The decision log file kept under the plugin data directory.
    private Path autoLogFile;

    /// The number of bytes taken over since the launcher started.
    private final AtomicLong autoBytesTotal = new AtomicLong();

    /// The log of automatically taken-over downloads, kept across page re-creations.
    private final StringBuilder autoHistory = new StringBuilder();

    /// The downloader of the running manual task, or `null` when idle.
    private volatile MultiThreadDownloader activeDownloader;

    /// The background worker running the manual download, or `null` when idle.
    private volatile Thread workerThread;

    /// The daemon scheduler polling the manual downloader for progress while a download runs.
    private volatile ScheduledExecutorService poller;

    /// Timestamp of the previous manual speed sample.
    private volatile long lastPollNanos;

    /// Downloaded byte count at the previous manual speed sample.
    private volatile long lastPollBytes;

    /// The automatic takeover checkbox.
    private CheckBox autoCheck;

    /// The automatic takeover thread count input.
    private Spinner<Integer> autoThreadSpinner;

    /// The automatic takeover concurrency input.
    private Spinner<Integer> autoConcurrentSpinner;

    /// The automatic takeover minimum file size input in kilobytes.
    private Spinner<Integer> autoMinSizeSpinner;

    /// The automatic takeover statistics label.
    private Label autoStatsLabel;

    /// The label showing the most recent interception decision.
    private Label autoLastLabel;

    /// The automatic takeover log area.
    private TextArea autoLogArea;

    /// The URL input of the manual downloader.
    private TextField urlField;

    /// The target directory input of the manual downloader.
    private TextField dirField;

    /// The thread count input of the manual downloader.
    private Spinner<Integer> threadSpinner;

    /// The start button of the manual downloader.
    private Button startButton;

    /// The cancel button of the manual downloader.
    private Button cancelButton;

    /// The progress bar of the manual downloader.
    private ProgressBar progressBar;

    /// The status label of the manual downloader.
    private Label statusLabel;

    /// The size and percentage label of the manual downloader.
    private Label detailLabel;

    /// The speed label of the manual downloader.
    private Label speedLabel;

    /// The log area of the manual downloader.
    private TextArea logArea;

    /// {@inheritDoc}
    @Override
    public void onLoad(PluginContext context) {
        this.context = context;
        autoLogFile = context.getDataDirectory().resolve("auto-log.txt");
        loadConfig();
        autoHandler = new AutoDownloadHandler(context.getDataDirectory().resolve("tmp"),
                new AutoDownloadHandler.Settings(autoEnabled, autoThreads, autoMinSizeKB * 1024L, autoConcurrent));
        autoHandler.setDecisionListener(this::onAutoDeclined);
        context.registerDownloadInterceptor(this::interceptAuto);
        context.registerPage(PluginPage.builder("home", "多线程下载", this::createPage)
                .icon("DOWNLOAD")
                .order(0)
                .build());
        String mode = autoEnabled
                ? "自动接管已开启（" + autoThreads + " 线程，同时 " + autoConcurrent + " 个文件，最小 " + autoMinSizeKB + " KB）"
                : "自动接管当前关闭";
        context.getLogger().info("已向启动器注册下载拦截器：" + mode + "；MOD、游戏本体、依赖库、资源、整合包下载都会先经过本插件");
        appendAutoFile("[" + timestamp() + "] 插件已加载：" + mode);
        context.subscribe(LauncherReadyEvent.class, event -> context.getLogger().info("多线程下载插件已就绪：" + mode));
    }

    /// {@inheritDoc}
    @Override
    public void onDisable() {
        saveConfig();
        AutoDownloadHandler handler = autoHandler;
        if (handler != null) {
            handler.cancelActive();
        }
        MultiThreadDownloader downloader = activeDownloader;
        if (downloader != null) {
            downloader.cancel();
        }
        stopPoller();
    }

    /// Takes over a launcher-initiated download when automatic takeover applies.
    ///
    /// Invoked by the launcher on a download worker thread. Returning `true` means every byte
    /// has been written to the launcher sink; any failure returns `false` so the launcher falls
    /// back to its built-in downloader.
    ///
    /// @param downloadContext the launcher-provided transfer description and sink
    /// @return whether the download was taken over and completed
    private boolean interceptAuto(DownloadContext downloadContext) {
        AutoDownloadHandler handler = autoHandler;
        if (handler == null) {
            return false;
        }
        String url = downloadContext.getUrl();
        try {
            AutoDownloadHandler.AutoRecord record = handler.intercept(downloadContext);
            if (record == null) {
                return false;
            }
            autoFileCount.incrementAndGet();
            autoBytesTotal.addAndGet(record.bytes());
            String line = "[" + record.time() + "] " + record.fileName()
                    + "：" + formatSize(record.bytes())
                    + "，" + record.threads() + " 线程"
                    + (record.rangeSupported() ? "" : "（服务器不支持分段，单线程）")
                    + "，用时 " + formatDuration(record.elapsedMillis())
                    + "，平均 " + formatSize((long) record.averageBytesPerSecond()) + "/s";
            lastAutoDecision = "已接管 " + line;
            appendAutoLog(line);
            appendAutoFile("[" + timestamp() + "] 已接管 " + record.fileName() + "（" + record.bytes()
                    + " 字节，" + record.threads() + " 线程）" + url);
            context.getLogger().info("已自动接管下载：" + url + " -> " + record.fileName()
                    + "（" + record.bytes() + " 字节，" + record.threads() + " 线程）");
            return true;
        } catch (Throwable e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            autoFailCount.incrementAndGet();
            String reason = e.getMessage() == null || e.getMessage().isBlank()
                    ? e.getClass().getSimpleName()
                    : e.getMessage();
            lastAutoDecision = "失败并回退内置下载：" + shortName(url) + "（" + reason + "）";
            appendAutoLog("[" + LocalTime.now().withNano(0) + "] 自动接管失败，回退内置下载：" + shortName(url) + "（" + reason + "）");
            appendAutoFile("[" + timestamp() + "] 接管失败 " + url + "：" + e);
            context.getLogger().warn("自动接管下载失败，回退到启动器内置下载：" + url, e);
            scheduleAutoUiRefresh();
            return false;
        }
    }

    /// Handles a download that [AutoDownloadHandler] declined (disabled, too small, cancelled, ...).
    ///
    /// Invoked on a launcher download worker thread. The decision is recorded for the plugin page
    /// and the log file so the user can always see why a file was not taken over.
    ///
    /// @param message the short decision description
    private void onAutoDeclined(String message) {
        lastAutoDecision = message;
        appendAutoFile("[" + timestamp() + "] " + message);
        scheduleAutoUiRefresh();
    }

    /// Queues one coalesced statistics refresh on the JavaFX thread.
    private void scheduleAutoUiRefresh() {
        if (!autoUiRefreshPending.compareAndSet(false, true)) {
            return;
        }
        PluginContext currentContext = context;
        if (currentContext == null) {
            autoUiRefreshPending.set(false);
            return;
        }
        try {
            currentContext.runOnUiThread(() -> {
                autoUiRefreshPending.set(false);
                updateAutoStatsLabel();
            });
        } catch (Throwable e) {
            autoUiRefreshPending.set(false);
        }
    }

    /// Appends one line to the persistent automatic-download log, rotating at 512 KB.
    ///
    /// @param line the line to append
    private synchronized void appendAutoFile(String line) {
        Path file = autoLogFile;
        if (file == null) {
            return;
        }
        try {
            Files.createDirectories(file.getParent());
            if (Files.isRegularFile(file) && Files.size(file) > 512 * 1024) {
                try {
                    Files.move(file, file.resolveSibling("auto-log.old.txt"),
                            java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                } catch (IOException ignored) {
                    // Keep appending to the current file when rotation fails.
                }
            }
            Files.writeString(file, line + System.lineSeparator(), StandardCharsets.UTF_8,
                    java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
        } catch (IOException | RuntimeException ignored) {
            // Diagnostic logging is best-effort and must never affect downloads.
        }
    }

    /// Returns a short display name for a URL.
    ///
    /// @param url the URL
    /// @return the last path segment, or the URL itself
    private static String shortName(String url) {
        if (url == null) {
            return "未知文件";
        }
        int query = url.indexOf('?');
        String path = query >= 0 ? url.substring(0, query) : url;
        int slash = path.lastIndexOf('/');
        String last = slash >= 0 ? path.substring(slash + 1) : path;
        return last.isBlank() ? url : last;
    }

    /// Returns the current local date and time for log lines.
    ///
    /// @return a timestamp such as `2026-12-28 12:00:00`
    private static String timestamp() {
        return LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.ROOT));
    }

    /// Creates the page content on the JavaFX application thread.
    ///
    /// @return the page root
    private Region createPage() {
        Path defaultDir;
        try {
            defaultDir = context.getDataDirectory().resolve("downloads");
        } catch (Throwable e) {
            defaultDir = Path.of(System.getProperty("user.home", "."), "Downloads");
        }

        VBox root = new VBox(12);
        root.setPadding(new Insets(16));

        Label title = new Label("多线程下载");
        title.setStyle("-fx-font-size: 20px; -fx-font-weight: bold;");

        Label subtitle = new Label("基于 HTTP Range 的分段并发下载：服务器支持 Range 时按线程数把文件切分给多个线程同时下载，"
                + "不支持时自动回退为单线程下载；写入启动器时会保留其 SHA-1 校验、缓存与目标路径，失败自动回退到内置下载。");
        subtitle.setWrapText(true);

        // ---- 自动接管区 ----
        Label autoTitle = new Label("自动接管 MOD / 游戏本体下载");
        autoTitle.setStyle("-fx-font-size: 15px; -fx-font-weight: bold;");

        CheckBox check = new CheckBox("自动接管启动器发起的下载（MOD、游戏本体、依赖库、资源文件、整合包等）");
        check.setSelected(autoEnabled);
        autoCheck = check;

        Spinner<Integer> autoThreadsSpinner = createSpinner(1, 32, 1, autoThreads);
        autoThreadSpinner = autoThreadsSpinner;
        Spinner<Integer> autoConcurrentSpinnerWidget = createSpinner(1, 32, 1, autoConcurrent);
        autoConcurrentSpinner = autoConcurrentSpinnerWidget;
        Spinner<Integer> autoMinSpinner = createSpinner(0, 1048576, 64, autoMinSizeKB);
        autoMinSizeSpinner = autoMinSpinner;

        GridPane autoForm = new GridPane();
        autoForm.setHgap(10);
        autoForm.setVgap(8);
        autoForm.add(new Label("每个文件线程数"), 0, 0);
        autoForm.add(autoThreadsSpinner, 1, 0);
        autoForm.add(new Label("同时接管文件数"), 0, 1);
        autoForm.add(autoConcurrentSpinnerWidget, 1, 1);
        autoForm.add(new Label("最小文件大小(KB)"), 0, 2);
        autoForm.add(autoMinSpinner, 1, 2);
        autoForm.add(new Label("0 表示所有文件都接管；小于该值的文件仍由启动器单线程下载"), 2, 2);
        ColumnConstraints autoLabelColumn = new ColumnConstraints();
        autoLabelColumn.setMinWidth(120);
        ColumnConstraints autoFieldColumn = new ColumnConstraints();
        autoFieldColumn.setMinWidth(130);
        autoForm.getColumnConstraints().addAll(autoLabelColumn, autoFieldColumn);

        Label autoHint = new Label("开启后无需手动粘贴链接：启动器下载 MOD、游戏本体（client.jar、依赖库、资源、Java 运行时等）时会自动改用多线程分段下载，"
                + "进度与速度会显示在启动器的下载任务中；下载记录与统计如下。\n"
                + "说明：已被启动器缓存（SHA-1 命中）或 ETag 未变化的文件不会重新下载，因此也不会触发接管；只有真正发起的网络下载才会被拦截。"
                + "每次判断（已接管 / 跳过原因 / 失败原因）都会显示在下方「最近一次」，并写入插件数据目录的 auto-log.txt。");
        autoHint.setWrapText(true);

        Label autoStats = new Label();
        autoStats.setWrapText(true);
        autoStatsLabel = autoStats;

        Label autoLast = new Label();
        autoLast.setWrapText(true);
        autoLastLabel = autoLast;

        TextArea autoLog = new TextArea();
        autoLog.setEditable(false);
        autoLog.setPrefRowCount(5);
        autoLog.setFocusTraversable(false);
        autoLog.setWrapText(true);
        synchronized (autoHistory) {
            autoLog.setText(autoHistory.toString());
        }
        autoLogArea = autoLog;

        check.setOnAction(event -> commitAutoSettingsFromUi());
        List<Spinner<Integer>> autoSpinners = List.of(autoThreadsSpinner, autoConcurrentSpinnerWidget, autoMinSpinner);
        for (Spinner<Integer> spinner : autoSpinners) {
            spinner.valueProperty().addListener((observable, oldValue, newValue) -> commitAutoSettingsFromUi());
            spinner.getEditor().setOnAction(event -> commitAutoSettingsFromUi());
            spinner.focusedProperty().addListener((observable, wasFocused, isFocused) -> {
                if (!isFocused) {
                    commitAutoSettingsFromUi();
                }
            });
        }

        // ---- 手动下载区 ----
        Label manualTitle = new Label("手动下载（粘贴链接）");
        manualTitle.setStyle("-fx-font-size: 15px; -fx-font-weight: bold;");

        urlField = new TextField();
        urlField.setPromptText("https://example.com/file.zip");

        dirField = new TextField(defaultDir.toString());
        dirField.setPromptText("保存目录");

        Spinner<Integer> spinner = new Spinner<>(1, 32, 8);
        spinner.setEditable(true);
        spinner.setPrefWidth(120);
        threadSpinner = spinner;

        GridPane form = new GridPane();
        form.setHgap(10);
        form.setVgap(8);
        form.add(new Label("下载链接"), 0, 0);
        form.add(urlField, 1, 0);
        form.add(new Label("保存目录"), 0, 1);
        form.add(dirField, 1, 1);
        form.add(new Label("线程数"), 0, 2);
        form.add(threadSpinner, 1, 2);
        ColumnConstraints labelColumn = new ColumnConstraints();
        labelColumn.setMinWidth(70);
        ColumnConstraints fieldColumn = new ColumnConstraints();
        fieldColumn.setHgrow(Priority.ALWAYS);
        fieldColumn.setFillWidth(true);
        form.getColumnConstraints().addAll(labelColumn, fieldColumn);

        Button start = new Button("开始下载");
        Button cancel = new Button("取消");
        cancel.setDisable(true);
        HBox buttons = new HBox(10, start, cancel);
        startButton = start;
        cancelButton = cancel;

        ProgressBar bar = new ProgressBar(0);
        bar.setMaxWidth(Double.MAX_VALUE);
        progressBar = bar;

        statusLabel = new Label("就绪");
        detailLabel = new Label("等待开始");
        detailLabel.setWrapText(true);
        speedLabel = new Label("");
        speedLabel.setWrapText(true);

        TextArea log = new TextArea();
        log.setEditable(false);
        log.setPrefRowCount(6);
        log.setFocusTraversable(false);
        log.setWrapText(true);
        logArea = log;

        start.setOnAction(event -> startDownload());
        cancel.setOnAction(event -> {
            MultiThreadDownloader downloader = activeDownloader;
            if (downloader != null) {
                downloader.cancel();
                appendLog("正在取消下载…");
                cancel.setDisable(true);
            }
        });

        updateAutoStatsLabel();
        root.getChildren().addAll(title, subtitle,
                autoTitle, check, autoForm, autoHint, autoStats, autoLast, autoLog,
                new Separator(),
                manualTitle, form, buttons, bar, statusLabel, detailLabel, speedLabel, log);
        return root;
    }

    /// Creates an editable integer spinner.
    ///
    /// @param min     the minimum value
    /// @param max     the maximum value
    /// @param step    the step between values
    /// @param initial the initial value
    /// @return the spinner
    private static Spinner<Integer> createSpinner(int min, int max, int step, int initial) {
        Spinner<Integer> spinner = new Spinner<>(min, max, initial, step);
        spinner.setEditable(true);
        spinner.setPrefWidth(120);
        return spinner;
    }

    /// Applies the automatic takeover settings edited in the UI and persists them.
    private void commitAutoSettingsFromUi() {
        CheckBox check = autoCheck;
        if (check != null) {
            autoEnabled = check.isSelected();
        }
        autoThreads = readSpinner(autoThreadSpinner, autoThreads, 1, 32);
        autoConcurrent = readSpinner(autoConcurrentSpinner, autoConcurrent, 1, 32);
        autoMinSizeKB = readSpinner(autoMinSizeSpinner, autoMinSizeKB, 0, 1048576);
        AutoDownloadHandler handler = autoHandler;
        if (handler != null) {
            handler.configure(new AutoDownloadHandler.Settings(autoEnabled, autoThreads, autoMinSizeKB * 1024L, autoConcurrent));
        }
        saveConfig();
        PluginContext currentContext = context;
        if (currentContext != null) {
            currentContext.getLogger().info("自动接管设置已更新：" + (autoEnabled ? "开启" : "关闭")
                    + "，线程数=" + autoThreads + "，同时接管=" + autoConcurrent + "，最小大小=" + autoMinSizeKB + "KB");
        }
    }

    /// Reads and clamps an integer spinner value from its editor.
    ///
    /// @param spinner  the spinner
    /// @param fallback the value used when the editor does not contain a valid integer
    /// @param min      the minimum allowed value
    /// @param max      the maximum allowed value
    /// @return the clamped value
    private static int readSpinner(Spinner<Integer> spinner, int fallback, int min, int max) {
        if (spinner == null) {
            return fallback;
        }
        int value;
        try {
            value = Integer.parseInt(spinner.getEditor().getText().trim());
        } catch (NumberFormatException e) {
            Integer current = spinner.getValue();
            value = current != null ? current : fallback;
        }
        value = Math.max(min, Math.min(value, max));
        spinner.getEditor().setText(String.valueOf(value));
        return value;
    }

    /// Loads the persisted settings, keeping defaults for missing or invalid entries.
    private void loadConfig() {
        configFile = context.getDataDirectory().resolve("config.properties");
        Properties props = new Properties();
        if (Files.isRegularFile(configFile)) {
            try (Reader reader = Files.newBufferedReader(configFile, StandardCharsets.UTF_8)) {
                props.load(reader);
            } catch (IOException e) {
                context.getLogger().warn("读取插件配置失败，将使用默认设置", e);
            }
        }
        autoEnabled = parseBoolean(props.getProperty("auto.enabled"), true);
        autoThreads = clamp(parseInt(props.getProperty("auto.threads"), AutoDownloadHandler.DEFAULT_THREADS), 1, 32);
        autoConcurrent = clamp(parseInt(props.getProperty("auto.concurrent"), AutoDownloadHandler.DEFAULT_MAX_CONCURRENT), 1, 32);
        autoMinSizeKB = clamp(parseInt(props.getProperty("auto.minSizeKB"), AutoDownloadHandler.DEFAULT_MIN_SIZE_KB), 0, 1048576);
        int configVersion = parseInt(props.getProperty("config.version"), 1);
        if (configVersion < 2 && autoMinSizeKB == LEGACY_DEFAULT_MIN_SIZE_KB) {
            // 1.1.0 saved its old default (64 KB) on every shutdown; upgrade it to the new default
            // so files like small mods, libraries and version JSONs are taken over as well.
            autoMinSizeKB = AutoDownloadHandler.DEFAULT_MIN_SIZE_KB;
        }
    }

    /// Persists the current settings.
    private synchronized void saveConfig() {
        Path file = configFile;
        if (file == null) {
            return;
        }
        Properties props = new Properties();
        props.setProperty("config.version", String.valueOf(CONFIG_VERSION));
        props.setProperty("auto.enabled", String.valueOf(autoEnabled));
        props.setProperty("auto.threads", String.valueOf(autoThreads));
        props.setProperty("auto.concurrent", String.valueOf(autoConcurrent));
        props.setProperty("auto.minSizeKB", String.valueOf(autoMinSizeKB));
        try {
            Files.createDirectories(file.getParent());
            try (Writer writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
                props.store(writer, "HMCL multi-threaded download plugin settings");
            }
        } catch (IOException e) {
            context.getLogger().warn("保存插件配置失败：" + file, e);
        }
    }

    /// Parses a boolean property.
    ///
    /// @param text         the raw value
    /// @param defaultValue the value used when `text` is missing or invalid
    /// @return the parsed boolean
    private static boolean parseBoolean(String text, boolean defaultValue) {
        if (text == null) {
            return defaultValue;
        }
        String value = text.trim().toLowerCase(Locale.ROOT);
        if (value.equals("true") || value.equals("1") || value.equals("yes")) {
            return true;
        }
        if (value.equals("false") || value.equals("0") || value.equals("no")) {
            return false;
        }
        return defaultValue;
    }

    /// Parses an integer property.
    ///
    /// @param text         the raw value
    /// @param defaultValue the value used when `text` is missing or invalid
    /// @return the parsed integer
    private static int parseInt(String text, int defaultValue) {
        if (text == null) {
            return defaultValue;
        }
        try {
            return Integer.parseInt(text.trim());
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }

    /// Clamps an integer into a range.
    ///
    /// @param value the value
    /// @param min   the minimum
    /// @param max   the maximum
    /// @return the clamped value
    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    /// Validates the inputs and starts a new manual download.
    private void startDownload() {
        Thread existing = workerThread;
        if (existing != null && existing.isAlive()) {
            appendLog("已有下载任务进行中");
            return;
        }
        TextField urlInput = urlField;
        TextField dirInput = dirField;
        if (urlInput == null || dirInput == null) {
            return;
        }

        String urlText = urlInput.getText() == null ? "" : urlInput.getText().trim();
        if (urlText.isEmpty()) {
            setStatus("请输入下载链接");
            return;
        }
        URI uri;
        try {
            uri = URI.create(urlText);
        } catch (IllegalArgumentException e) {
            setStatus("链接格式无效：" + e.getMessage());
            appendLog("链接格式无效：" + e.getMessage());
            return;
        }
        String scheme = uri.getScheme();
        if (scheme == null || !(scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https"))) {
            setStatus("仅支持 http / https 链接");
            return;
        }

        String dirText = dirInput.getText() == null ? "" : dirInput.getText().trim();
        if (dirText.isEmpty()) {
            setStatus("请填写保存目录");
            return;
        }
        Path directory;
        try {
            directory = Path.of(dirText);
        } catch (InvalidPathException e) {
            setStatus("保存目录无效：" + e.getMessage());
            return;
        }

        int threads = getThreadCount();
        MultiThreadDownloader downloader = new MultiThreadDownloader();
        activeDownloader = downloader;
        setRunningUi(true);
        if (progressBar != null) {
            progressBar.setProgress(0);
        }
        if (detailLabel != null) {
            detailLabel.setText("正在连接…");
        }
        if (speedLabel != null) {
            speedLabel.setText("");
        }
        setStatus("正在解析资源…");
        appendLog("开始下载：" + uri);
        appendLog("保存目录：" + directory.toAbsolutePath() + "，线程数：" + threads);

        lastPollNanos = System.nanoTime();
        lastPollBytes = 0;
        startPoller(downloader);

        Thread thread = new Thread(() -> runDownload(downloader, uri, directory, threads), "hmcl-multidownload-plugin");
        thread.setDaemon(true);
        workerThread = thread;
        thread.start();
    }

    /// Runs the blocking manual download on the worker thread and updates the UI afterwards.
    ///
    /// @param downloader the downloader of this task
    /// @param uri        the resource URI
    /// @param directory  the target directory
    /// @param threads    the requested thread count
    private void runDownload(MultiThreadDownloader downloader, URI uri, Path directory, int threads) {
        try {
            MultiThreadDownloader.Result result = downloader.download(uri, directory, null, threads,
                    new MultiThreadDownloader.Listener() {
                        @Override
                        public void onPrepared(URI resource, String fileName, long total, boolean ranges, int threadsUsed) {
                            // Invoked on the download worker thread; UI updates must hop to the JavaFX thread.
                            context.runOnUiThread(() -> {
                                appendLog("文件名：" + fileName + "，大小：" + formatSize(total)
                                        + (ranges ? "，支持分段（" + threadsUsed + " 线程）" : "，服务器不支持分段，使用单线程下载"));
                                setStatus(ranges ? "正在下载（" + threadsUsed + " 线程）" : "正在下载（单线程）");
                                if (!ranges && progressBar != null) {
                                    progressBar.setProgress(ProgressBar.INDETERMINATE_PROGRESS);
                                }
                            });
                        }
                    });

            if (result.cancelled()) {
                context.runOnUiThread(() -> finishUi("已取消", "下载已取消，临时文件已清理", false));
                return;
            }
            String message = "下载完成：" + result.file() + "（" + formatSize(result.totalBytes())
                    + "，" + result.threadsUsed() + " 线程，用时 " + formatDuration(result.elapsedMillis()) + "）";
            context.runOnUiThread(() -> {
                if (progressBar != null) {
                    progressBar.setProgress(1);
                }
                setRunningUi(false);
                setStatus("下载完成");
                if (detailLabel != null) {
                    detailLabel.setText(message);
                }
                if (speedLabel != null) {
                    speedLabel.setText("");
                }
                appendLog(message);
            });
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            context.runOnUiThread(() -> finishUi("已取消", "下载被中断", false));
        } catch (Throwable e) {
            String reason = e.getMessage() == null || e.getMessage().isBlank()
                    ? e.getClass().getSimpleName()
                    : e.getMessage();
            context.getLogger().warn("多线程下载失败", e);
            context.runOnUiThread(() -> {
                finishUi("下载失败", "错误：" + reason, false);
                appendLog("下载失败：" + reason);
            });
        } finally {
            stopPoller();
            activeDownloader = null;
            if (workerThread == Thread.currentThread()) {
                workerThread = null;
            }
        }
    }

    /// Starts the progress polling scheduler for a downloader.
    ///
    /// @param downloader the downloader to observe
    private synchronized void startPoller(MultiThreadDownloader downloader) {
        stopPoller();
        ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "hmcl-multidownload-poller");
            thread.setDaemon(true);
            return thread;
        });
        poller = scheduler;
        scheduler.scheduleAtFixedRate(() -> {
            try {
                long now = System.nanoTime();
                long bytes = downloader.getDownloadedBytes();
                long total = downloader.getTotalBytes();
                long previousNanos = lastPollNanos;
                long previousBytes = lastPollBytes;
                double seconds = (now - previousNanos) / 1_000_000_000.0;
                double speed = seconds > 0 ? Math.max(0, (bytes - previousBytes) / seconds) : 0;
                lastPollNanos = now;
                lastPollBytes = bytes;
                context.runOnUiThread(() -> updateProgressUi(downloader, bytes, total, speed));
            } catch (Throwable ignored) {
                // Polling must never kill the scheduler; the download thread reports real errors.
            }
        }, 200, 200, TimeUnit.MILLISECONDS);
    }

    /// Stops the progress polling scheduler if it is running.
    private synchronized void stopPoller() {
        ScheduledExecutorService scheduler = poller;
        poller = null;
        if (scheduler != null) {
            scheduler.shutdownNow();
        }
    }

    /// Updates the progress widgets; runs on the JavaFX application thread.
    ///
    /// @param downloader the observed downloader
    /// @param bytes      bytes downloaded so far
    /// @param total      total size, or `-1` when unknown
    /// @param speed      current speed in bytes per second
    private void updateProgressUi(MultiThreadDownloader downloader, long bytes, long total, double speed) {
        ProgressBar bar = progressBar;
        Label detail = detailLabel;
        Label speedText = speedLabel;
        if (bar == null || detail == null) {
            return;
        }
        if (total > 0) {
            double ratio = Math.min(1.0, (double) bytes / total);
            bar.setProgress(ratio);
            detail.setText(formatSize(bytes) + " / " + formatSize(total)
                    + "（" + String.format(Locale.ROOT, "%.1f", ratio * 100) + "%）");
        } else {
            bar.setProgress(ProgressBar.INDETERMINATE_PROGRESS);
            detail.setText(formatSize(bytes) + " / 未知大小");
        }
        if (speedText != null && downloader.getState() == MultiThreadDownloader.State.DOWNLOADING) {
            String threads = downloader.getThreadsUsed() > 0 ? "，线程：" + downloader.getThreadsUsed() : "";
            speedText.setText("速度：" + formatSize((long) speed) + "/s" + threads);
        }
    }

    /// Switches the manual form controls between running and idle states.
    ///
    /// @param running whether a download is running
    private void setRunningUi(boolean running) {
        if (startButton != null) {
            startButton.setDisable(running);
        }
        if (cancelButton != null) {
            cancelButton.setDisable(!running);
        }
        if (urlField != null) {
            urlField.setDisable(running);
        }
        if (dirField != null) {
            dirField.setDisable(running);
        }
        if (threadSpinner != null) {
            threadSpinner.setDisable(running);
        }
    }

    /// Restores the idle UI and shows the final status.
    ///
    /// @param status  the status headline
    /// @param detail  the detail text
    /// @param success whether the download succeeded
    private void finishUi(String status, String detail, boolean success) {
        setRunningUi(false);
        if (progressBar != null && !success) {
            progressBar.setProgress(0);
        }
        if (statusLabel != null) {
            statusLabel.setText(status);
        }
        if (detailLabel != null) {
            detailLabel.setText(detail);
        }
        if (speedLabel != null) {
            speedLabel.setText("");
        }
    }

    /// Reads and clamps the thread count from the manual spinner editor.
    ///
    /// @return the thread count in `[1, 32]`
    private int getThreadCount() {
        Spinner<Integer> spinner = threadSpinner;
        if (spinner == null) {
            return 8;
        }
        int value;
        try {
            value = Integer.parseInt(spinner.getEditor().getText().trim());
        } catch (NumberFormatException e) {
            Integer current = spinner.getValue();
            value = current != null ? current : 8;
        }
        value = Math.max(1, Math.min(value, 32));
        spinner.getEditor().setText(String.valueOf(value));
        return value;
    }

    /// Sets the manual status headline safely.
    ///
    /// @param text the status text
    private void setStatus(String text) {
        if (statusLabel != null) {
            statusLabel.setText(text);
        }
    }

    /// Appends one timestamped line to the manual log area.
    ///
    /// @param message the message
    private void appendLog(String message) {
        TextArea area = logArea;
        if (area != null) {
            area.appendText("[" + LocalTime.now().withNano(0) + "] " + message + "\n");
        }
    }

    /// Records one automatically taken-over download in the history and refreshes the UI.
    ///
    /// May be called from any download worker thread.
    ///
    /// @param line the formatted log line
    private void appendAutoLog(String line) {
        synchronized (autoHistory) {
            autoHistory.append(line).append('\n');
            if (autoHistory.length() > 40000) {
                autoHistory.delete(0, autoHistory.length() - 40000);
            }
        }
        PluginContext currentContext = context;
        if (currentContext != null) {
            currentContext.runOnUiThread(() -> {
                TextArea area = autoLogArea;
                if (area != null) {
                    area.appendText(line + "\n");
                    area.setScrollTop(Double.MAX_VALUE);
                }
                updateAutoStatsLabel();
            });
        }
    }

    /// Refreshes the automatic takeover statistics and decision labels; runs on the JavaFX thread.
    private void updateAutoStatsLabel() {
        Label label = autoStatsLabel;
        AutoDownloadHandler handler = autoHandler;
        if (label != null) {
            if (handler == null) {
                label.setText("本次启动已自动接管 " + autoFileCount.get() + " 个文件，共 " + formatSize(autoBytesTotal.get()));
            } else {
                long skipped = handler.getDeclinedDisabledCount() + handler.getDeclinedSmallCount() + handler.getDeclinedOtherCount();
                label.setText("启动器共发起 " + handler.getOfferedCount() + " 次文件下载：已接管 " + handler.getTakenOverCount()
                        + " 个（" + formatSize(autoBytesTotal.get()) + "）；跳过 " + skipped
                        + " 个（自动接管关闭 " + handler.getDeclinedDisabledCount()
                        + "，小于最小大小 " + handler.getDeclinedSmallCount()
                        + "，已取消/无法接管 " + handler.getDeclinedOtherCount()
                        + "）；失败回退 " + autoFailCount.get() + " 个");
            }
        }
        Label last = autoLastLabel;
        if (last != null) {
            String decision = lastAutoDecision;
            if ((decision == null || decision.isEmpty()) && handler != null) {
                decision = handler.getLastDecision();
            }
            last.setText("最近一次：" + (decision == null || decision.isEmpty() ? "等待启动器发起下载…" : decision));
        }
    }

    /// Formats a byte count with binary units.
    ///
    /// @param bytes the byte count; negative values mean unknown
    /// @return the formatted string
    private static String formatSize(long bytes) {
        if (bytes < 0) {
            return "未知";
        }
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

    /// Formats a duration in milliseconds.
    ///
    /// @param millis the duration
    /// @return the formatted string
    private static String formatDuration(long millis) {
        if (millis < 1000) {
            return millis + " ms";
        }
        double seconds = millis / 1000.0;
        if (seconds < 60) {
            return String.format(Locale.ROOT, "%.1f 秒", seconds);
        }
        long minutes = (long) (seconds / 60);
        return String.format(Locale.ROOT, "%d 分 %.0f 秒", minutes, seconds - minutes * 60);
    }
}

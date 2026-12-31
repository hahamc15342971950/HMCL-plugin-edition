// SPDX-FileCopyrightText: Copyright (C) 2021 The HMCL Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.jackhuang.hmcl.ui.main;

import com.jfoenix.controls.JFXPopup;
import javafx.beans.property.ReadOnlyObjectProperty;
import javafx.collections.ListChangeListener;
import javafx.scene.layout.Region;
import org.jackhuang.hmcl.plugin.PluginManager;
import org.jackhuang.hmcl.plugin.RegisteredPage;
import org.jackhuang.hmcl.game.GameInstanceID;
import org.jackhuang.hmcl.game.HMCLGameInstance;
import org.jackhuang.hmcl.game.ModpackHelper;
import org.jackhuang.hmcl.setting.Accounts;
import org.jackhuang.hmcl.setting.GameDirectoryManager;
import org.jackhuang.hmcl.terracotta.TerracottaMetadata;
import org.jackhuang.hmcl.ui.Controllers;
import org.jackhuang.hmcl.ui.FXUtils;
import org.jackhuang.hmcl.ui.SVG;
import org.jackhuang.hmcl.ui.animation.AnimationUtils;
import org.jackhuang.hmcl.ui.account.AccountAdvancedListItem;
import org.jackhuang.hmcl.ui.account.AccountListPopupMenu;
import org.jackhuang.hmcl.ui.construct.AdvancedListBox;
import org.jackhuang.hmcl.ui.construct.AdvancedListItem;
import org.jackhuang.hmcl.ui.construct.MessageDialogPane;
import org.jackhuang.hmcl.ui.decorator.DecoratorAnimatedPage;
import org.jackhuang.hmcl.ui.decorator.DecoratorPage;
import org.jackhuang.hmcl.ui.download.ModpackInstallWizardProvider;
import org.jackhuang.hmcl.ui.instances.GameAdvancedListItem;
import org.jackhuang.hmcl.ui.instances.GameListPopupMenu;
import org.jackhuang.hmcl.ui.instances.Instances;
import org.jackhuang.hmcl.ui.nbt.NBTEditorPage;
import org.jackhuang.hmcl.ui.plugin.PluginManagerPage;
import org.jackhuang.hmcl.ui.plugin.PluginPageContainer;
import org.jackhuang.hmcl.ui.nbt.NBTFileType;
import org.jackhuang.hmcl.upgrade.UpdateChecker;
import org.jackhuang.hmcl.util.Lang;
import org.jackhuang.hmcl.util.StringUtils;
import org.jackhuang.hmcl.util.io.FileUtils;
import org.jackhuang.hmcl.util.platform.*;
import org.jetbrains.annotations.Nullable;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import static org.jackhuang.hmcl.util.i18n.I18n.i18n;
import static org.jackhuang.hmcl.util.logging.Logger.LOG;

/// Displays the home content and launcher navigation sidebar.
public class RootPage extends DecoratorAnimatedPage implements DecoratorPage {
    /// The home content, created on first access.
    private @Nullable MainPage mainPage;
    /// The sidebar entry that opens the plugin management page.
    private final AdvancedListItem pluginManagerItem;
    /// The cached plugin management page.
    private @Nullable PluginManagerPage pluginManagerPage;
    /// Sidebar entries of plugin pages, keyed by the registered page.
    private final Map<RegisteredPage, AdvancedListItem> pluginSidebarItems = new HashMap<>();
    /// Cached navigator nodes of plugin pages, keyed by the registered page.
    private final Map<RegisteredPage, PluginPageContainer> pluginPageNodes = new HashMap<>();

    /// Creates the home page and its navigation entries.
    public RootPage() {
        getStyleClass().remove("gray-background");
        getLeft().getStyleClass().add("gray-background");

        // first item in left sidebar
        AccountAdvancedListItem accountListItem = new AccountAdvancedListItem();
        accountListItem.setOnAction(e -> Controllers.navigate(Controllers.getAccountListPage()));
        FXUtils.onSecondaryButtonClicked(accountListItem, () -> AccountListPopupMenu.show(accountListItem, JFXPopup.PopupVPosition.TOP, JFXPopup.PopupHPosition.LEFT, accountListItem.getWidth(), 0));
        accountListItem.accountProperty().bind(Accounts.selectedAccountProperty());

        // second item in left sidebar
        GameAdvancedListItem gameInstanceItem = new GameAdvancedListItem();
        gameInstanceItem.setOnAction(e -> {
            @Nullable HMCLGameInstance instance = GameDirectoryManager.getSelectedRepository().getSelectedInstance();
            if (instance == null) {
                Controllers.navigate(Controllers.getGameListPage());
            } else {
                Instances.modifyGameSettings(instance);
            }
        });
        FXUtils.onScroll(gameInstanceItem, getMainPage().getInstances(), list -> {
            @Nullable HMCLGameInstance currentGame = getMainPage().getCurrentGame();
            @Nullable GameInstanceID currentId = currentGame != null ? currentGame.getId() : null;
            return Lang.indexWhere(list, instance -> instance.getId().equals(currentId));
        }, instance -> instance.getRepository().setSelectedInstance(instance));
        FXUtils.onSecondaryButtonClicked(gameInstanceItem, () -> showGameListPopupMenu(gameInstanceItem));

        if (AnimationUtils.isAnimationEnabled()) {
            gameInstanceItem.setPrepareAction(Controllers::prepareGameInstancePage);
        }

        // third item in left sidebar
        AdvancedListItem gameListItem = new AdvancedListItem();
        gameListItem.setLeftIcon(SVG.FORMAT_LIST_BULLETED);
        gameListItem.setTitle(i18n("instance.manage"));
        gameListItem.setOnAction(e -> Controllers.navigate(Controllers.getGameListPage()));
        FXUtils.onSecondaryButtonClicked(gameListItem, () -> showGameListPopupMenu(gameListItem));

        if (AnimationUtils.isAnimationEnabled()) {
            gameListItem.setPrepareAction(Controllers::prepareGameListPage);
        }

        // forth item in left sidebar
        AdvancedListItem downloadItem = new AdvancedListItem();
        downloadItem.setLeftIcon(SVG.DOWNLOAD);
        downloadItem.setTitle(i18n("download"));
        downloadItem.setOnAction(e -> Controllers.navigate(Controllers.getDownloadPage()));

        if (AnimationUtils.isAnimationEnabled()) {
            downloadItem.setPrepareAction(Controllers::prepareDownloadPage);
        }

        // fifth item in left sidebar
        AdvancedListItem launcherSettingsItem = new AdvancedListItem();
        launcherSettingsItem.setLeftIcon(SVG.SETTINGS);
        launcherSettingsItem.setTitle(i18n("settings"));
        launcherSettingsItem.setOnAction(e -> {
            Controllers.getSettingsPage().showGameSettings(GameDirectoryManager.getSelectedRepository());
            Controllers.navigate(Controllers.getSettingsPage());
        });

        if (AnimationUtils.isAnimationEnabled()) {
            launcherSettingsItem.setPrepareAction(Controllers::prepareSettingsPage);
        }

        // sixth item in left sidebar
        AdvancedListItem terracottaItem = new AdvancedListItem();
        terracottaItem.setLeftIcon(SVG.GRAPH2);
        terracottaItem.setTitle(i18n("terracotta"));
        terracottaItem.setOnAction(e -> {
            if (TerracottaMetadata.PROVIDER != null) {
                Controllers.navigate(Controllers.getTerracottaPage());
            } else {
                String message;
                if (SystemInfo.SYSTEM_ARCH.getBits() == Bits.BIT_32)
                    message = i18n("terracotta.unsupported.arch.32bit");
                else if (SystemInfo.CURRENT_OS == OperatingSystem.WINDOWS
                        && !SystemInfo.SYSTEM_VERSION.isAtLeast(OSVersion.WINDOWS_10))
                    message = i18n("terracotta.unsupported.os.windows.old");
                else if (SystemInfo.SYSTEM_PLATFORM.equals(NativePlatform.LINUX_LOONGARCH64_OW))
                    message = i18n("terracotta.unsupported.arch.loongarch64_ow");
                else
                    message = i18n("terracotta.unsupported");

                Controllers.dialog(message, null, MessageDialogPane.MessageType.WARNING);
            }
        });

        // plugin category: management entry followed by pages contributed by active plugins
        pluginManagerItem = new AdvancedListItem();
        pluginManagerItem.setLeftIcon(SVG.EXTENSION);
        pluginManagerItem.setTitle(i18n("plugin.management"));
        pluginManagerItem.setOnAction(e -> Controllers.navigate(getPluginManagerPage()));

        // the left sidebar
        getSidebar()
                .startCategory(i18n("account").toUpperCase(Locale.ROOT))
                .add(accountListItem)
                .startCategory(i18n("instance").toUpperCase(Locale.ROOT))
                .add(gameInstanceItem)
                .add(gameListItem)
                .add(downloadItem)
                .startCategory(i18n("settings.launcher.general").toUpperCase(Locale.ROOT))
                .add(launcherSettingsItem)
                .add(terracottaItem)
                .addNavigationDrawerItem(i18n("contact.chat"), SVG.CHAT, () -> {
                    Controllers.getSettingsPage().showFeedback();
                    Controllers.navigate(Controllers.getSettingsPage());
                })
                .startCategory(i18n("plugin").toUpperCase(Locale.ROOT))
                .add(pluginManagerItem);

        // keep plugin page entries in sync when plugins are enabled, disabled or reloaded
        refreshPluginSidebarItems();
        PluginManager.getInstance().getActivePages().addListener((ListChangeListener<RegisteredPage>) change -> refreshPluginSidebarItems());

        // the root page, with the sidebar in left, navigator in center.
        setContent(getMainPage());
    }

    @Override
    public ReadOnlyObjectProperty<State> stateProperty() {
        return getMainPage().stateProperty();
    }

    /// Returns the home content with repository bindings and file-drop handling installed.
    public MainPage getMainPage() {
        if (mainPage == null) {
            MainPage mainPage = new MainPage();
            FXUtils.applyDragListener(mainPage,
                    file -> ModpackHelper.isFileModpackByExtension(file) || NBTFileType.isNBTFileByExtension(file) || "json".equalsIgnoreCase(FileUtils.getExtension(file)),
                    modpacks -> {
                        Path file = modpacks.get(0);
                        if (ModpackHelper.isFileModpackByExtension(file)) {
                            Controllers.getDecorator().startWizard(
                                    new ModpackInstallWizardProvider(GameDirectoryManager.getSelectedRepository(), file),
                                    i18n("install.modpack"));
                        } else if (NBTFileType.isNBTFileByExtension(file)) {
                            try {
                                Controllers.navigate(new NBTEditorPage(file));
                            } catch (Throwable e) {
                                LOG.warning("Fail to open nbt file", e);
                                Controllers.dialog(i18n("nbt.open.failed") + "\n\n" + StringUtils.getStackTrace(e),
                                        i18n("message.error"), MessageDialogPane.MessageType.ERROR);
                            }
                        } else if ("json".equalsIgnoreCase(FileUtils.getExtension(file))) {
                            Instances.installFromJson(GameDirectoryManager.getSelectedRepository(), file);
                        }
                    });

            FXUtils.onChangeAndOperate(GameDirectoryManager.selectedInstanceProperty(), mainPage::setCurrentGame);
            mainPage.latestVersionProperty().bind(UpdateChecker.latestVersionProperty());
            this.mainPage = mainPage;
        }
        return mainPage;
    }

    /// Adds or removes sidebar entries for plugin pages based on the active page list.
    ///
    /// Must be called on the JavaFX application thread.
    private void refreshPluginSidebarItems() {
        AdvancedListBox sidebar = getSidebar();
        for (AdvancedListItem item : pluginSidebarItems.values()) {
            sidebar.remove(item);
        }
        pluginSidebarItems.clear();

        Set<RegisteredPage> activePages = new HashSet<>(PluginManager.getInstance().getActivePages());
        pluginPageNodes.keySet().retainAll(activePages);

        int managerIndex = sidebar.indexOf(pluginManagerItem);
        for (RegisteredPage registeredPage : PluginManager.getInstance().getActivePages()) {
            AdvancedListItem item = new AdvancedListItem();
            item.setLeftIcon(resolvePluginIcon(registeredPage.page().getIcon()));
            item.setTitle(registeredPage.page().getTitle());
            item.setOnAction(e -> Controllers.navigate(getPluginPageNode(registeredPage)));
            if (managerIndex >= 0) {
                // Keep plugin pages directly after the plugin management entry.
                sidebar.add(managerIndex + 1 + pluginSidebarItems.size(), item);
            } else {
                sidebar.add(item);
            }
            pluginSidebarItems.put(registeredPage, item);
        }
    }

    /// Returns the cached navigator node for a plugin page, creating it on first access.
    ///
    /// Must be called on the JavaFX application thread.
    ///
    /// @param registeredPage the plugin page
    /// @return the page container
    private PluginPageContainer getPluginPageNode(RegisteredPage registeredPage) {
        return pluginPageNodes.computeIfAbsent(registeredPage, PluginPageContainer::new);
    }

    /// Returns the cached plugin management page, creating it on first access.
    ///
    /// @return the plugin management page
    private PluginManagerPage getPluginManagerPage() {
        if (pluginManagerPage == null) {
            pluginManagerPage = new PluginManagerPage();
        }
        return pluginManagerPage;
    }

    /// Resolves a plugin icon name to a built-in icon, falling back to the generic plugin icon.
    ///
    /// @param name the SVG enum constant name, or `null`
    /// @return the resolved icon
    private static SVG resolvePluginIcon(@Nullable String name) {
        if (name != null && !name.isBlank()) {
            try {
                return SVG.valueOf(name.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                LOG.warning("Unknown plugin icon: " + name);
            }
        }
        return SVG.EXTENSION;
    }

    /// Opens the instance selection menu beside the sidebar entry.
    private void showGameListPopupMenu(Region gameListItem) {
        GameListPopupMenu.show(gameListItem,
                JFXPopup.PopupVPosition.TOP,
                JFXPopup.PopupHPosition.LEFT,
                gameListItem.getWidth(),
                0,
                getMainPage().getInstances());
    }
}

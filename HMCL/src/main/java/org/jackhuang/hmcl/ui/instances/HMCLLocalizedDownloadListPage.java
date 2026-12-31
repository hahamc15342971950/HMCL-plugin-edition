// SPDX-FileCopyrightText: Copyright (C) 2021 The HMCL Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.jackhuang.hmcl.ui.instances;

import javafx.beans.property.SimpleStringProperty;
import javafx.beans.property.StringProperty;
import org.jackhuang.hmcl.addon.AddonSourceProbe;
import org.jackhuang.hmcl.addon.RemoteAddon;
import org.jackhuang.hmcl.game.LocalizedRemoteAddonRepository;
import org.jackhuang.hmcl.addon.RemoteAddonRepository;
import org.jackhuang.hmcl.addon.repository.CurseForgeRemoteAddonRepository;
import org.jackhuang.hmcl.addon.repository.GiteeRemoteAddonRepository;
import org.jackhuang.hmcl.addon.repository.GitHubRemoteAddonRepository;
import org.jackhuang.hmcl.addon.repository.ModrinthRemoteAddonRepository;
import org.jackhuang.hmcl.util.i18n.I18n;

import java.util.MissingResourceException;

import static org.jackhuang.hmcl.setting.SettingsManager.settings;
import static org.jackhuang.hmcl.util.i18n.I18n.i18n;
import static org.jackhuang.hmcl.util.logging.Logger.LOG;

public final class HMCLLocalizedDownloadListPage extends DownloadListPage {
    public static DownloadListPage ofMod(DownloadPage.DownloadCallback callback, boolean instanceSelection) {
        return new HMCLLocalizedDownloadListPage(callback, instanceSelection, RemoteAddon.Type.MOD, true, true, true, true, true);
    }

    public static DownloadListPage ofModrinthMod(DownloadPage.DownloadCallback callback, boolean instanceSelection) {
        return new HMCLLocalizedDownloadListPage(callback, instanceSelection, RemoteAddon.Type.MOD, false, true);
    }

    public static DownloadListPage ofModPack(DownloadPage.DownloadCallback callback, boolean instanceSelection) {
        return new HMCLLocalizedDownloadListPage(callback, instanceSelection, RemoteAddon.Type.MODPACK, true, true);
    }

    public static DownloadListPage ofResourcePack(DownloadPage.DownloadCallback callback, boolean instanceSelection) {
        return new HMCLLocalizedDownloadListPage(callback, instanceSelection, RemoteAddon.Type.RESOURCE_PACK, true, true);
    }

    public static DownloadListPage ofShaderPack(DownloadPage.DownloadCallback callback, boolean instanceSelection) {
        var page = new HMCLLocalizedDownloadListPage(callback, instanceSelection, RemoteAddon.Type.SHADER_PACK, true, true);
        page.supportChinese.set(false);
        return page;
    }

    private HMCLLocalizedDownloadListPage(DownloadPage.DownloadCallback callback, boolean instanceSelection, RemoteAddon.Type type, boolean curseForge, boolean modrinth) {
        this(callback, instanceSelection, type, curseForge, modrinth, false, false, false);
    }

    private HMCLLocalizedDownloadListPage(DownloadPage.DownloadCallback callback, boolean instanceSelection, RemoteAddon.Type type,
                                          boolean curseForge, boolean modrinth, boolean github, boolean gitee, boolean auto) {
        super(type, new Repository(), callback, instanceSelection);
        ((Repository) repository).downloadSource.bind(downloadSource);

        supportChinese.set(true);

        boolean supportedCurseForge = curseForge && CurseForgeRemoteAddonRepository.isAvailable();

        if (auto) {
            downloadSources.add(AddonSourceProbe.AUTO_SOURCE);
        }
        if (modrinth) {
            downloadSources.add("addon.modrinth");
        }
        if (supportedCurseForge) {
            downloadSources.add("addon.curseforge");
        }
        if (github) {
            downloadSources.add("addon.github");
        }
        if (gitee) {
            downloadSources.add("addon.gitee");
        }
        if (downloadSources.isEmpty()) {
            throw new AssertionError("Should not be here.");
        }

        String preferred = "addon." + settings().defaultAddonSourceProperty().get().toLowerCase(java.util.Locale.ROOT);
        if (downloadSources.contains(preferred)) {
            downloadSource.set(preferred);
        } else {
            downloadSource.set(downloadSources.get(0));
        }
    }

    private static class Repository extends LocalizedRemoteAddonRepository {

        public Repository() {
        }

        public final StringProperty downloadSource = new SimpleStringProperty();
        private volatile String resolvedAutoSource;

        /// Resolves "auto select" to a concrete source, keeping the choice stable for this page.
        private String effectiveSource() {
            String source = downloadSource.get();
            if (!AddonSourceProbe.AUTO_SOURCE.equals(source)) {
                return source;
            }
            String resolved = resolvedAutoSource;
            if (resolved == null) {
                resolved = AddonSourceProbe.selectModSource();
                resolvedAutoSource = resolved;
            }
            return resolved;
        }

        @Override
        protected RemoteAddonRepository getBackedRemoteModRepository() {
            String source = effectiveSource();
            if (AddonSourceProbe.MODRINTH.equals(source)) {
                return ModrinthRemoteAddonRepository.getInstance();
            } else if (AddonSourceProbe.CURSEFORGE.equals(source)) {
                return CurseForgeRemoteAddonRepository.getInstance();
            } else if (AddonSourceProbe.GITHUB.equals(source)) {
                return GitHubRemoteAddonRepository.getInstance();
            } else {
                return GiteeRemoteAddonRepository.getInstance();
            }
        }

    }

    @Override
    protected String getLocalizedCategory(String category, Object self) {
        if (category.isEmpty()) {
            return "";
        }

        String source = ((Repository) repository).effectiveSource();
        if (AddonSourceProbe.GITHUB.equals(source) || AddonSourceProbe.GITEE.equals(source)) {
            return category;
        }
        String key = (AddonSourceProbe.MODRINTH.equals(source) ? "modrinth" : "curse") + ".category." + category;
        try {
            return I18n.getResourceBundle().getString(key);
        } catch (MissingResourceException e) {
            LOG.warning("Cannot find key " + key + " in resource bundle");
            if (self instanceof CurseForgeRemoteAddonRepository.Category curseCategory) {
                return curseCategory.getName();
            }
            return category;
        }
    }

    @Override
    protected String getLocalizedOfficialPage() {
        String source = ((Repository) repository).effectiveSource();
        if (AddonSourceProbe.MODRINTH.equals(source)) {
            return i18n("addon.modrinth");
        } else if (AddonSourceProbe.CURSEFORGE.equals(source)) {
            return i18n("addon.curseforge");
        } else if (AddonSourceProbe.GITHUB.equals(source)) {
            return i18n("addon.github");
        } else if (AddonSourceProbe.GITEE.equals(source)) {
            return i18n("addon.gitee");
        } else {
            return i18n("addon.auto");
        }
    }
}

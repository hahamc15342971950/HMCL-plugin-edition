// SPDX-FileCopyrightText: Copyright (C) 2026 The HMCL Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.jackhuang.hmcl.addon;

import org.jackhuang.hmcl.addon.repository.CurseForgeRemoteAddonRepository;

import java.net.HttpURLConnection;
import java.net.URL;
import java.util.List;

import static org.jackhuang.hmcl.util.logging.Logger.LOG;

/// Picks a reachable addon download source for the "auto select" option.
public final class AddonSourceProbe {

    public static final String AUTO_SOURCE = "addon.auto";
    public static final String MODRINTH = "addon.modrinth";
    public static final String CURSEFORGE = "addon.curseforge";
    public static final String GITHUB = "addon.github";
    public static final String GITEE = "addon.gitee";

    private static final int TIMEOUT_MILLIS = 2500;
    private static final long CACHE_MILLIS = 60_000L;

    private static volatile String cachedSource;
    private static volatile long cachedAt;

    private AddonSourceProbe() {
    }

    /// Returns the first reachable addon source, preferring Modrinth, then CurseForge, then GitHub.
    ///
    /// @return the selected source id (for example `addon.modrinth`)
    public static String selectModSource() {
        long now = System.currentTimeMillis();
        String cached = cachedSource;
        if (cached != null && now - cachedAt < CACHE_MILLIS) {
            return cached;
        }
        String selected = MODRINTH;
        for (String source : List.of(MODRINTH, CURSEFORGE, GITHUB)) {
            if (isReachable(healthUrl(source))) {
                selected = source;
                break;
            }
        }
        cachedSource = selected;
        cachedAt = now;
        LOG.info("Auto selected addon download source: " + selected);
        return selected;
    }

    /// Clears the cached auto selection (mainly for tests).
    public static void clearCache() {
        cachedSource = null;
        cachedAt = 0L;
    }

    private static String healthUrl(String source) {
        return switch (source) {
            case MODRINTH -> "https://api.modrinth.com/v2/search?limit=1";
            case CURSEFORGE -> CurseForgeRemoteAddonRepository.healthCheckUrl();
            case GITHUB -> "https://api.github.com/rate_limit";
            default -> null;
        };
    }

    private static boolean isReachable(String url) {
        if (url == null) {
            return false;
        }
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(url).openConnection();
            connection.setRequestMethod("GET");
            connection.setConnectTimeout(TIMEOUT_MILLIS);
            connection.setReadTimeout(TIMEOUT_MILLIS);
            connection.setRequestProperty("User-Agent", "HMCL");
            connection.setInstanceFollowRedirects(true);
            int code = connection.getResponseCode();
            return code >= 200 && code < 400;
        } catch (Exception e) {
            LOG.info("Addon source is not reachable (" + url + "): " + e);
            return false;
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
    }
}

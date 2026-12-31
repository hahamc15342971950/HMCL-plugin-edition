// SPDX-FileCopyrightText: Copyright (C) 2026 The HMCL Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.jackhuang.hmcl.addon;

import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Stream;

/// Resolves the required dependencies (前置) of downloadable addons such as mods.
///
/// The resolver walks the `REQUIRED` dependencies of a version, fetches the dependency versions
/// through a caller-supplied [VersionFetcher], keeps the ones compatible with the target game
/// version and mod loaders, and returns them in discovery order so the caller can download them
/// before their dependents.
@NotNullByDefault
public final class AddonDependencyResolver {

    /// The default upper bound of dependencies downloaded for one addon.
    public static final int DEFAULT_MAX_DEPENDENCIES = 64;

    /// The default upper bound of optional dependencies offered to the user for one addon.
    public static final int DEFAULT_MAX_OPTIONAL_DEPENDENCIES = 32;

    /// Fetches every published version of an addon project.
    @FunctionalInterface
    public interface VersionFetcher {
        /// Returns the versions of `projectId` published on `source`.
        ///
        /// @param source    the repository the dependency belongs to
        /// @param projectId the project identifier in that repository
        /// @return the published versions
        /// @throws IOException if the repository cannot be queried
        Stream<RemoteAddon.Version> fetch(RemoteAddon.Source source, String projectId) throws IOException;
    }

    /// One resolved dependency ready to be downloaded.
    ///
    /// @param source    the repository the dependency comes from
    /// @param projectId the project identifier
    /// @param version   the selected compatible version
    public record Resolution(RemoteAddon.Source source, String projectId, RemoteAddon.Version version) {
    }

    /// The outcome of resolving the required dependencies of an addon version.
    ///
    /// @param resolutions the dependencies to download, in discovery order
    /// @param unresolved  identifiers of required dependencies that could not be resolved
    public record Result(List<Resolution> resolutions, List<String> unresolved) {
    }

    /// The outcome of resolving both required and optional dependencies of an addon version.
    ///
    /// @param required   the required dependencies to download, in discovery order
    /// @param optional   the compatible, not-yet-installed optional dependencies the user may choose to download
    /// @param unresolved identifiers of required dependencies that could not be resolved
    public record Plan(List<Resolution> required, List<Resolution> optional, List<String> unresolved) {
    }

    /// Utility class.
    private AddonDependencyResolver() {
    }

    /// Selects the best compatible version from `versions`.
    ///
    /// A version is compatible when its declared game versions contain `gameVersion` (unless the
    /// version declares none) and at least one of its loaders matches `loaderNames` (unless either
    /// side is empty). Release versions are preferred over beta and alpha versions, then the most
    /// recently published version wins.
    ///
    /// @param versions    the candidate versions
    /// @param gameVersion the target Minecraft version, or blank when unknown
    /// @param loaderNames the lower-case names of the mod loaders supported by the instance
    /// @return the selected version, or empty when no version is compatible
    public static Optional<RemoteAddon.Version> selectCompatibleVersion(Collection<RemoteAddon.Version> versions,
                                                                        @Nullable String gameVersion,
                                                                        Set<String> loaderNames) {
        Comparator<RemoteAddon.Version> preference = Comparator
                .comparingInt(AddonDependencyResolver::versionTypeRank)
                .thenComparing(version -> version.datePublished() == null ? Instant.EPOCH : version.datePublished());
        return versions.stream()
                .filter(version -> version.file() != null && version.file().url() != null && !version.file().url().isBlank())
                .filter(version -> matchesGameVersion(version, gameVersion))
                .filter(version -> matchesLoader(version, loaderNames))
                .max(preference);
    }

    /// Resolves every `REQUIRED` dependency of `root` recursively.
    ///
    /// Dependencies that are already installed according to `isInstalled` are skipped together with
    /// their own requirements. Failures to query one dependency are collected in
    /// [Result#unresolved()] instead of aborting the whole resolution.
    ///
    /// @param fetcher     the version fetcher used to query repositories
    /// @param root        the version whose dependencies are resolved
    /// @param gameVersion the target Minecraft version, or blank when unknown
    /// @param loaderNames the lower-case names of the mod loaders supported by the instance
    /// @param isInstalled tests whether a resolved dependency version is already installed
    /// @return the dependencies to download and the unresolved identifiers
    public static Result resolveRequired(VersionFetcher fetcher,
                                         RemoteAddon.Version root,
                                         @Nullable String gameVersion,
                                         Set<String> loaderNames,
                                         Predicate<RemoteAddon.Version> isInstalled) {
        return resolveRequired(fetcher, root, gameVersion, loaderNames, isInstalled, DEFAULT_MAX_DEPENDENCIES);
    }

    /// Resolves every `REQUIRED` dependency of `root` recursively, up to `maxDependencies` downloads.
    ///
    /// @param fetcher         the version fetcher used to query repositories
    /// @param root            the version whose dependencies are resolved
    /// @param gameVersion     the target Minecraft version, or blank when unknown
    /// @param loaderNames     the lower-case names of the mod loaders supported by the instance
    /// @param isInstalled     tests whether a resolved dependency version is already installed
    /// @param maxDependencies the maximum number of dependencies to return
    /// @return the dependencies to download and the unresolved identifiers
    public static Result resolveRequired(VersionFetcher fetcher,
                                         RemoteAddon.Version root,
                                         @Nullable String gameVersion,
                                         Set<String> loaderNames,
                                         Predicate<RemoteAddon.Version> isInstalled,
                                         int maxDependencies) {
        Plan plan = resolve(fetcher, root, gameVersion, loaderNames, isInstalled, maxDependencies, 0);
        return new Result(plan.required(), plan.unresolved());
    }

    /// Resolves both the `REQUIRED` dependencies and the `OPTIONAL` dependencies of `root`.
    ///
    /// Required dependencies are expanded recursively (广度优先) and returned in [Plan#required()].
    /// Optional dependencies are only collected as candidates for the user to choose from: they are
    /// resolved to a compatible, not-yet-installed version and returned in [Plan#optional()] in
    /// discovery order without expanding their own dependencies. Optional dependencies that have no
    /// compatible version or are already installed are silently skipped instead of being reported as
    /// unresolved.
    ///
    /// @param fetcher     the version fetcher used to query repositories
    /// @param root        the version whose dependencies are resolved
    /// @param gameVersion the target Minecraft version, or blank when unknown
    /// @param loaderNames the lower-case names of the mod loaders supported by the instance
    /// @param isInstalled tests whether a resolved dependency version is already installed
    /// @return the required dependencies, the optional candidates and the unresolved identifiers
    public static Plan resolve(VersionFetcher fetcher,
                               RemoteAddon.Version root,
                               @Nullable String gameVersion,
                               Set<String> loaderNames,
                               Predicate<RemoteAddon.Version> isInstalled) {
        return resolve(fetcher, root, gameVersion, loaderNames, isInstalled,
                DEFAULT_MAX_DEPENDENCIES, DEFAULT_MAX_OPTIONAL_DEPENDENCIES);
    }

    /// Resolves the required and optional dependencies of `root`, up to the given download limits.
    ///
    /// @param fetcher         the version fetcher used to query repositories
    /// @param root            the version whose dependencies are resolved
    /// @param gameVersion     the target Minecraft version, or blank when unknown
    /// @param loaderNames     the lower-case names of the mod loaders supported by the instance
    /// @param isInstalled     tests whether a resolved dependency version is already installed
    /// @param maxDependencies the maximum number of required dependencies to return
    /// @param maxOptional     the maximum number of optional candidates to return
    /// @return the required dependencies, the optional candidates and the unresolved identifiers
    public static Plan resolve(VersionFetcher fetcher,
                               RemoteAddon.Version root,
                               @Nullable String gameVersion,
                               Set<String> loaderNames,
                               Predicate<RemoteAddon.Version> isInstalled,
                               int maxDependencies,
                               int maxOptional) {
        List<Resolution> resolutions = new ArrayList<>();
        List<Resolution> optionals = new ArrayList<>();
        List<String> unresolved = new ArrayList<>();
        Set<String> visited = new HashSet<>();
        Set<String> optionalKeys = new HashSet<>();
        if (root.projectId() != null && root.source() != null) {
            visited.add(key(root.source(), root.projectId()));
        }
        Deque<RemoteAddon.Version> queue = new ArrayDeque<>();
        queue.add(root);
        int optionalLimit = Math.max(0, maxOptional);

        while (!queue.isEmpty()) {
            RemoteAddon.Version current = queue.poll();
            List<RemoteAddon.Dependency> dependencies = current.dependencies();
            if (dependencies == null) {
                continue;
            }
            for (RemoteAddon.Dependency dependency : dependencies) {
                RemoteAddon.DependencyType type = dependency.getType();
                boolean required = type == RemoteAddon.DependencyType.REQUIRED;
                boolean optional = type == RemoteAddon.DependencyType.OPTIONAL;
                if (!required && !optional) {
                    continue;
                }
                RemoteAddon.Source source = dependency.getSource();
                String projectId = dependency.getId();
                if (source == null || projectId == null || projectId.isBlank()) {
                    continue;
                }
                String key = key(source, projectId);
                if (required) {
                    if (!visited.add(key)) {
                        continue;
                    }
                    if (resolutions.size() >= Math.max(0, maxDependencies)) {
                        return new Plan(List.copyOf(resolutions), List.copyOf(optionals), List.copyOf(unresolved));
                    }
                    try {
                        List<RemoteAddon.Version> versions = fetcher.fetch(source, projectId).toList();
                        Optional<RemoteAddon.Version> selected = selectCompatibleVersion(versions, gameVersion, loaderNames);
                        if (selected.isEmpty()) {
                            unresolved.add(displayName(source, projectId));
                            continue;
                        }
                        RemoteAddon.Version version = selected.get();
                        if (isInstalled.test(version)) {
                            continue;
                        }
                        resolutions.add(new Resolution(source, projectId, version));
                        queue.add(version);
                    } catch (IOException | RuntimeException e) {
                        unresolved.add(displayName(source, projectId));
                    }
                } else {
                    if (optionals.size() >= optionalLimit || visited.contains(key) || !optionalKeys.add(key)) {
                        continue;
                    }
                    try {
                        List<RemoteAddon.Version> versions = fetcher.fetch(source, projectId).toList();
                        Optional<RemoteAddon.Version> selected = selectCompatibleVersion(versions, gameVersion, loaderNames);
                        if (selected.isEmpty()) {
                            continue;
                        }
                        RemoteAddon.Version version = selected.get();
                        if (isInstalled.test(version)) {
                            continue;
                        }
                        optionals.add(new Resolution(source, projectId, version));
                    } catch (IOException | RuntimeException e) {
                        // Optional dependencies that cannot be queried are simply not offered.
                    }
                }
            }
        }
        return new Plan(List.copyOf(resolutions), List.copyOf(optionals), List.copyOf(unresolved));
    }

    /// Returns the preference rank of a version type (higher is better).
    private static int versionTypeRank(RemoteAddon.Version version) {
        RemoteAddon.VersionType type = version.versionType();
        if (type == null) {
            return 2;
        }
        return switch (type) {
            case Release -> 3;
            case Beta -> 2;
            case Alpha -> 1;
        };
    }

    /// Returns whether a version supports the target game version.
    private static boolean matchesGameVersion(RemoteAddon.Version version, @Nullable String gameVersion) {
        if (gameVersion == null || gameVersion.isBlank()) {
            return true;
        }
        List<String> declared = version.gameVersions();
        return declared == null || declared.isEmpty() || declared.contains(gameVersion);
    }

    /// Returns whether a version supports at least one of the instance's mod loaders.
    private static boolean matchesLoader(RemoteAddon.Version version, Set<String> loaderNames) {
        if (loaderNames.isEmpty()) {
            return true;
        }
        List<AddonLoader> loaders = version.loaders();
        if (loaders == null || loaders.isEmpty()) {
            return true;
        }
        boolean quilt = loaderNames.contains("quilt");
        for (AddonLoader loader : loaders) {
            String name = loader.name() == null ? "" : loader.name().toLowerCase(Locale.ROOT);
            if (name.isEmpty()) {
                continue;
            }
            if (loaderNames.contains(name) || quilt && "fabric".equals(name)) {
                return true;
            }
        }
        return false;
    }

    /// Builds the deduplication key of a project.
    private static String key(RemoteAddon.Source source, String projectId) {
        return source.name() + ":" + projectId;
    }

    /// Builds the display identifier of an unresolved dependency.
    private static String displayName(RemoteAddon.Source source, String projectId) {
        return source == RemoteAddon.Source.MODRINTH ? projectId : source.name().toLowerCase(Locale.ROOT) + ":" + projectId;
    }
}

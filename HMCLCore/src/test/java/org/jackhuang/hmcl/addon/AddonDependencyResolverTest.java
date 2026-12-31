// SPDX-FileCopyrightText: Copyright (C) 2026 The HMCL Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.jackhuang.hmcl.addon;

import org.jetbrains.annotations.NotNullByDefault;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/// Verifies the required-dependency resolver used when downloading mods.
@NotNullByDefault
class AddonDependencyResolverTest {

    /// Builds a version record with a downloadable file.
    private static RemoteAddon.Version version(String projectId, String versionId, String fileName,
                                               RemoteAddon.VersionType type, Instant published,
                                               List<String> gameVersions, List<String> loaders,
                                               List<RemoteAddon.Dependency> dependencies) {
        RemoteAddon.File file = new RemoteAddon.File(Map.of(), "https://example.invalid/" + fileName, fileName);
        return new RemoteAddon.Version(RemoteAddon.Source.MODRINTH, versionId, projectId, fileName, versionId,
                published, type, file, dependencies, gameVersions,
                loaders.stream().map(AddonLoader::of).toList());
    }

    /// Builds a required dependency on `projectId`.
    private static RemoteAddon.Dependency required(String projectId) {
        return RemoteAddon.Dependency.ofGeneral(RemoteAddon.DependencyType.REQUIRED, RemoteAddon.Source.MODRINTH, projectId);
    }

    /// Builds an optional dependency on `projectId`.
    private static RemoteAddon.Dependency optional(String projectId) {
        return RemoteAddon.Dependency.ofGeneral(RemoteAddon.DependencyType.OPTIONAL, RemoteAddon.Source.MODRINTH, projectId);
    }

    @Test
    void selectsNewestReleaseCompatibleWithGameVersionAndLoader() {
        List<RemoteAddon.Version> candidates = List.of(
                version("p", "alpha-new", "a.jar", RemoteAddon.VersionType.Alpha, Instant.parse("2026-06-01T00:00:00Z"),
                        List.of("1.20.1"), List.of("fabric"), List.of()),
                version("p", "beta", "b.jar", RemoteAddon.VersionType.Beta, Instant.parse("2026-05-01T00:00:00Z"),
                        List.of("1.20.1"), List.of("fabric"), List.of()),
                version("p", "release-old", "r1.jar", RemoteAddon.VersionType.Release, Instant.parse("2026-01-01T00:00:00Z"),
                        List.of("1.20.1"), List.of("fabric"), List.of()),
                version("p", "release-new", "r2.jar", RemoteAddon.VersionType.Release, Instant.parse("2026-03-01T00:00:00Z"),
                        List.of("1.20.1"), List.of("fabric", "quilt"), List.of()),
                version("p", "wrong-game", "g.jar", RemoteAddon.VersionType.Release, Instant.parse("2026-07-01T00:00:00Z"),
                        List.of("1.21.1"), List.of("fabric"), List.of()),
                version("p", "wrong-loader", "l.jar", RemoteAddon.VersionType.Release, Instant.parse("2026-08-01T00:00:00Z"),
                        List.of("1.20.1"), List.of("forge"), List.of()));

        Optional<RemoteAddon.Version> selected = AddonDependencyResolver.selectCompatibleVersion(
                candidates, "1.20.1", Set.of("fabric"));
        assertTrue(selected.isPresent());
        assertEquals("release-new", selected.get().versionId());

        Optional<RemoteAddon.Version> quilt = AddonDependencyResolver.selectCompatibleVersion(
                List.of(version("p", "fabric-only", "f.jar", RemoteAddon.VersionType.Release, Instant.EPOCH,
                        List.of("1.20.1"), List.of("fabric"), List.of())), "1.20.1", Set.of("quilt"));
        assertTrue(quilt.isPresent(), "Quilt instances can load Fabric mods");
    }

    @Test
    void returnsEmptyWhenNothingIsCompatible() {
        List<RemoteAddon.Version> candidates = List.of(
                version("p", "forge-only", "f.jar", RemoteAddon.VersionType.Release, Instant.EPOCH,
                        List.of("1.20.1"), List.of("forge"), List.of()));
        assertTrue(AddonDependencyResolver.selectCompatibleVersion(candidates, "1.20.1", Set.of("fabric")).isEmpty());
        assertTrue(AddonDependencyResolver.selectCompatibleVersion(List.of(), "1.20.1", Set.of("fabric")).isEmpty());
    }

    @Test
    void resolvesTransitiveRequiredDependenciesWithoutCycles() {
        Map<String, List<RemoteAddon.Version>> repository = new HashMap<>();
        RemoteAddon.Version fabricApi = version("fabric-api", "api-1", "fabric-api.jar", RemoteAddon.VersionType.Release,
                Instant.parse("2026-01-01T00:00:00Z"), List.of("1.20.1"), List.of("fabric"), List.of());
        RemoteAddon.Version cloth = version("cloth-config", "cloth-1", "cloth-config.jar", RemoteAddon.VersionType.Release,
                Instant.parse("2026-01-02T00:00:00Z"), List.of("1.20.1"), List.of("fabric"), List.of(required("fabric-api")));
        RemoteAddon.Version sodium = version("sodium", "sodium-1", "sodium.jar", RemoteAddon.VersionType.Release,
                Instant.parse("2026-01-03T00:00:00Z"), List.of("1.20.1"), List.of("fabric"),
                List.of(required("fabric-api"), required("cloth-config"),
                        RemoteAddon.Dependency.ofGeneral(RemoteAddon.DependencyType.OPTIONAL, RemoteAddon.Source.MODRINTH, "optional-lib")));
        repository.put("fabric-api", List.of(fabricApi));
        repository.put("cloth-config", List.of(cloth));

        List<String> fetched = new ArrayList<>();
        AddonDependencyResolver.Result result = AddonDependencyResolver.resolveRequired(
                (source, projectId) -> {
                    fetched.add(projectId);
                    return repository.getOrDefault(projectId, List.of()).stream();
                },
                sodium, "1.20.1", Set.of("fabric"), version -> false);

        assertTrue(result.unresolved().isEmpty(), "unresolved: " + result.unresolved());
        assertEquals(List.of("fabric-api.jar", "cloth-config.jar"),
                result.resolutions().stream().map(r -> r.version().file().filename()).toList());
        assertFalse(fetched.contains("optional-lib"), "optional dependencies must not be downloaded");
        assertFalse(fetched.contains("sodium"), "the root project must not be resolved as its own dependency");
        assertEquals(1, fetched.stream().filter("fabric-api"::equals).count(), "cycles must be visited once");
    }

    @Test
    void skipsInstalledDependenciesAndReportsUnresolvedOnes() throws IOException {
        RemoteAddon.Version installed = version("lib-a", "a-1", "lib-a.jar", RemoteAddon.VersionType.Release,
                Instant.parse("2026-01-01T00:00:00Z"), List.of("1.20.1"), List.of("fabric"), List.of());
        RemoteAddon.Version broken = version("lib-b", "b-1", "lib-b.jar", RemoteAddon.VersionType.Release,
                Instant.parse("2026-01-01T00:00:00Z"), List.of("1.20.1"), List.of("fabric"), List.of());
        RemoteAddon.Version root = version("root", "root-1", "root.jar", RemoteAddon.VersionType.Release,
                Instant.parse("2026-01-02T00:00:00Z"), List.of("1.20.1"), List.of("fabric"),
                List.of(required("lib-a"), required("lib-b"), required("lib-c"), required("lib-broken")));

        AddonDependencyResolver.Result result = AddonDependencyResolver.resolveRequired(
                (source, projectId) -> switch (projectId) {
                    case "lib-a" -> Stream.of(installed);
                    case "lib-b" -> Stream.of(broken);
                    case "lib-c" -> Stream.of(version("lib-c", "c-1", "lib-c.jar", RemoteAddon.VersionType.Release,
                            Instant.parse("2026-01-01T00:00:00Z"), List.of("1.20.1"), List.of("fabric"), List.of()));
                    default -> throw new IOException("network down");
                },
                root, "1.20.1", Set.of("fabric"),
                version -> version.projectId().equals("lib-a") || version.projectId().equals("lib-b"));

        assertEquals(List.of("lib-c.jar"),
                result.resolutions().stream().map(r -> r.version().file().filename()).toList());
        assertEquals(List.of("lib-broken"), result.unresolved());
    }

    @Test
    void respectsMaximumDependencyCount() {
        List<RemoteAddon.Dependency> dependencies = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            dependencies.add(required("lib-" + i));
        }
        RemoteAddon.Version root = version("root", "root-1", "root.jar", RemoteAddon.VersionType.Release,
                Instant.parse("2026-01-02T00:00:00Z"), List.of("1.20.1"), List.of("fabric"), List.copyOf(dependencies));

        AddonDependencyResolver.Result result = AddonDependencyResolver.resolveRequired(
                (source, projectId) -> Stream.of(version(projectId, projectId + "-1", projectId + ".jar",
                        RemoteAddon.VersionType.Release, Instant.EPOCH, List.of("1.20.1"), List.of("fabric"), List.of())),
                root, "1.20.1", Set.of("fabric"), version -> false, 3);

        assertEquals(3, result.resolutions().size());
    }

    @Test
    void collectsCompatibleOptionalDependenciesSeparately() {
        Map<String, List<RemoteAddon.Version>> repository = new HashMap<>();
        repository.put("lib-a", List.of(version("lib-a", "a-1", "lib-a.jar", RemoteAddon.VersionType.Release,
                Instant.parse("2026-01-01T00:00:00Z"), List.of("1.20.1"), List.of("fabric"),
                List.of(optional("opt-of-required")))));
        repository.put("opt-a", List.of(version("opt-a", "opt-a-1", "opt-a.jar", RemoteAddon.VersionType.Release,
                Instant.parse("2026-01-01T00:00:00Z"), List.of("1.20.1"), List.of("fabric"), List.of())));
        repository.put("opt-of-required", List.of(version("opt-of-required", "opt-r-1", "opt-of-required.jar",
                RemoteAddon.VersionType.Release, Instant.parse("2026-01-02T00:00:00Z"),
                List.of("1.20.1"), List.of("fabric"), List.of())));
        repository.put("opt-wrong-game", List.of(version("opt-wrong-game", "opt-g-1", "opt-wrong-game.jar",
                RemoteAddon.VersionType.Release, Instant.EPOCH, List.of("1.21.1"), List.of("fabric"), List.of())));
        repository.put("opt-installed", List.of(version("opt-installed", "opt-i-1", "opt-installed.jar",
                RemoteAddon.VersionType.Release, Instant.EPOCH, List.of("1.20.1"), List.of("fabric"), List.of())));
        repository.put("opt-broken", List.of());

        RemoteAddon.Version root = version("root", "root-1", "root.jar", RemoteAddon.VersionType.Release,
                Instant.parse("2026-01-03T00:00:00Z"), List.of("1.20.1"), List.of("fabric"),
                List.of(required("lib-a"), required("lib-a"), optional("lib-a"), optional("opt-a"),
                        optional("opt-a"), optional("opt-broken"), optional("opt-wrong-game"), optional("opt-installed")));

        AddonDependencyResolver.Plan plan = AddonDependencyResolver.resolve(
                (source, projectId) -> repository.getOrDefault(projectId, List.of()).stream(),
                root, "1.20.1", Set.of("fabric"),
                version -> version.projectId().equals("opt-installed"));

        assertTrue(plan.unresolved().isEmpty(), "optional failures must not be reported as unresolved required dependencies");
        assertEquals(List.of("lib-a.jar"),
                plan.required().stream().map(r -> r.version().file().filename()).toList());
        assertEquals(List.of("opt-a.jar", "opt-of-required.jar"),
                plan.optional().stream().map(r -> r.version().file().filename()).toList());
    }

    @Test
    void limitsOptionalCandidates() {
        List<RemoteAddon.Dependency> dependencies = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            dependencies.add(optional("opt-" + i));
        }
        RemoteAddon.Version root = version("root", "root-1", "root.jar", RemoteAddon.VersionType.Release,
                Instant.EPOCH, List.of("1.20.1"), List.of("fabric"), dependencies);

        AddonDependencyResolver.Plan plan = AddonDependencyResolver.resolve(
                (source, projectId) -> Stream.of(version(projectId, projectId + "-1", projectId + ".jar",
                        RemoteAddon.VersionType.Release, Instant.EPOCH, List.of("1.20.1"), List.of("fabric"), List.of())),
                root, "1.20.1", Set.of("fabric"), version -> false, AddonDependencyResolver.DEFAULT_MAX_DEPENDENCIES, 2);

        assertEquals(0, plan.required().size());
        assertEquals(2, plan.optional().size());
    }
}

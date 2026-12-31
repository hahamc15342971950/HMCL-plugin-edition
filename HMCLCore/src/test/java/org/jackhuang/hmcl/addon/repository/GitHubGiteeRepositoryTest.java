// SPDX-FileCopyrightText: Copyright (C) 2026 The HMCL Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.jackhuang.hmcl.addon.repository;

import org.jackhuang.hmcl.addon.RemoteAddon;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/// Verifies the GitHub and Gitee release conversion and search result mapping.
final class GitHubGiteeRepositoryTest {

    @Test
    void convertsGitHubReleaseJarAssets() {
        List<GitHubRemoteAddonRepository.Release> releases = List.of(
                new GitHubRemoteAddonRepository.Release(101L, "v2.0.0", "Release 2.0.0", "changelog", false, false,
                        Instant.parse("2026-01-01T00:00:00Z"), Instant.parse("2026-01-02T00:00:00Z"),
                        List.of(
                                new GitHubRemoteAddonRepository.Asset(1L, "example-mod-2.0.0.jar",
                                        "https://github.com/owner/example/releases/download/v2.0.0/example-mod-2.0.0.jar",
                                        1234L, "sha256:abcdef"),
                                new GitHubRemoteAddonRepository.Asset(2L, "example-mod-2.0.0-sources.jar",
                                        "https://github.com/owner/example/releases/download/v2.0.0/example-mod-2.0.0-sources.jar",
                                        1L, null),
                                new GitHubRemoteAddonRepository.Asset(3L, "README.txt",
                                        "https://github.com/owner/example/releases/download/v2.0.0/README.txt",
                                        1L, null))),
                new GitHubRemoteAddonRepository.Release(102L, "v2.1.0-beta", null, null, false, true,
                        Instant.parse("2026-02-01T00:00:00Z"), null,
                        List.of(new GitHubRemoteAddonRepository.Asset(4L, "example-mod-2.1.0-beta.jar",
                                "https://github.com/owner/example/releases/download/v2.1.0-beta/example-mod-2.1.0-beta.jar",
                                2048L, null))),
                new GitHubRemoteAddonRepository.Release(103L, "v3.0.0-draft", null, null, true, false,
                        Instant.parse("2026-03-01T00:00:00Z"), null,
                        List.of(new GitHubRemoteAddonRepository.Asset(5L, "draft.jar",
                                "https://github.com/owner/example/releases/download/v3.0.0-draft/draft.jar",
                                1L, null)))
        );

        List<RemoteAddon.Version> versions = GitHubRemoteAddonRepository.toVersions("owner/example", releases);

        assertEquals(2, versions.size());
        RemoteAddon.Version release = versions.get(0);
        assertEquals(RemoteAddon.Source.GITHUB, release.source());
        assertEquals("owner/example", release.projectId());
        assertEquals("101", release.versionId());
        assertEquals("Release 2.0.0", release.name());
        assertEquals("v2.0.0", release.version());
        assertEquals("example-mod-2.0.0.jar", release.file().filename());
        assertEquals(Map.of("sha256", "abcdef"), release.file().hashes());
        assertEquals(RemoteAddon.VersionType.Release, release.versionType());
        assertTrue(release.gameVersions().isEmpty());
        assertEquals(RemoteAddon.VersionType.Beta, versions.get(1).versionType());
        assertEquals("v2.1.0-beta", versions.get(1).name());
    }

    @Test
    void convertsGiteeReleaseJarAssets() {
        List<GiteeRemoteAddonRepository.Release> releases = List.of(
                new GiteeRemoteAddonRepository.Release(201L, "v1.0.0", "Gitee 1.0.0", "body", false,
                        "2026-04-01T10:00:00+08:00",
                        List.of(
                                new GiteeRemoteAddonRepository.Asset("mod-1.0.0.jar",
                                        "https://gitee.com/owner/example/releases/download/v1.0.0/mod-1.0.0.jar"),
                                new GiteeRemoteAddonRepository.Asset("mod-1.0.0-sources.jar",
                                        "https://gitee.com/owner/example/releases/download/v1.0.0/mod-1.0.0-sources.jar"),
                                new GiteeRemoteAddonRepository.Asset("v1.0.0.zip",
                                        "https://gitee.com/owner/example/archive/refs/tags/v1.0.0.zip"))));

        List<RemoteAddon.Version> versions = GiteeRemoteAddonRepository.toVersions("owner/example", releases);

        assertEquals(1, versions.size());
        RemoteAddon.Version version = versions.get(0);
        assertEquals(RemoteAddon.Source.GITEE, version.source());
        assertEquals("owner/example", version.projectId());
        assertEquals("201", version.versionId());
        assertEquals("mod-1.0.0.jar", version.file().filename());
        assertEquals(Instant.parse("2026-04-01T02:00:00Z"), version.datePublished());
        assertEquals(RemoteAddon.VersionType.Release, version.versionType());
    }

    @Test
    void mapsRepositorySearchResultsToAddons() {
        GitHubRemoteAddonRepository.Repo githubRepo = new GitHubRemoteAddonRepository.Repo(1L, "example-mod",
                "owner/example-mod", "A Minecraft mod", "https://github.com/owner/example-mod",
                new GitHubRemoteAddonRepository.Owner("owner", "https://avatars.example/owner.png"),
                List.of("minecraft", "fabric"), 42, 3, "main", Instant.EPOCH, Instant.EPOCH);
        RemoteAddon githubAddon = githubRepo.toAddon();
        assertEquals("owner", githubAddon.author());
        assertEquals("example-mod", githubAddon.title());
        assertEquals("https://avatars.example/owner.png", githubAddon.iconUrl());
        assertEquals(RemoteAddon.Type.MOD, githubAddon.type());

        GiteeRemoteAddonRepository.Repo giteeRepo = new GiteeRemoteAddonRepository.Repo(2L, "example-mod",
                "owner/example-mod", "A Minecraft mod", "https://gitee.com/owner/example-mod",
                new GiteeRemoteAddonRepository.Owner("owner", "https://gitee.example/owner.png"),
                10, 2, "master", "2026-01-01T00:00:00+08:00", "2026-01-01T00:00:00+08:00");
        RemoteAddon giteeAddon = giteeRepo.toAddon();
        assertEquals("owner", giteeAddon.author());
        assertEquals("example-mod", giteeAddon.title());
        assertEquals("https://gitee.com/owner/example-mod", giteeAddon.pageUrl());
        assertEquals(RemoteAddon.Type.MOD, giteeAddon.type());
    }

    @Test
    void createsGitHubSourceBuildVersionFromRepository() {
        GitHubRemoteAddonRepository.Repo repo = new GitHubRemoteAddonRepository.Repo(1L, "example-mod",
                "owner/example-mod", "desc", "https://github.com/owner/example-mod",
                new GitHubRemoteAddonRepository.Owner("owner", null), null, 0, 0,
                "dev", Instant.EPOCH, Instant.parse("2026-05-01T00:00:00Z"));

        RemoteAddon.Version version = GitHubRemoteAddonRepository.createSourceBuildVersion(repo);

        assertEquals(org.jackhuang.hmcl.addon.GradleSourceBuilder.SOURCE_VERSION_ID, version.versionId());
        assertEquals("https://github.com/owner/example-mod/archive/refs/heads/dev.zip", version.file().url());
        assertEquals("example-mod-dev.zip", version.file().filename());
        assertEquals("dev", version.version());
        assertEquals(RemoteAddon.Source.GITHUB, version.source());
    }

    @Test
    void createsGiteeSourceBuildVersionFromRepository() {
        GiteeRemoteAddonRepository.Repo repo = new GiteeRemoteAddonRepository.Repo(2L, "example-mod",
                "owner/example-mod", "desc", "https://gitee.com/owner/example-mod",
                new GiteeRemoteAddonRepository.Owner("owner", null), 0, 0, null,
                "2026-01-01T00:00:00+08:00", "2026-05-01T00:00:00+08:00");

        RemoteAddon.Version version = GiteeRemoteAddonRepository.createSourceBuildVersion(repo);

        assertEquals(org.jackhuang.hmcl.addon.GradleSourceBuilder.SOURCE_VERSION_ID, version.versionId());
        assertEquals("https://gitee.com/owner/example-mod/repository/archive/master.zip", version.file().url());
        assertEquals("example-mod-master.zip", version.file().filename());
        assertEquals(RemoteAddon.Source.GITEE, version.source());
    }
}

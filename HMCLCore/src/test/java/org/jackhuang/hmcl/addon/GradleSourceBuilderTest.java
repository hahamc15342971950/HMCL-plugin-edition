// SPDX-FileCopyrightText: Copyright (C) 2026 The HMCL Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.jackhuang.hmcl.addon;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/// Tests Gradle source-build detection and jar collection.
final class GradleSourceBuilderTest {

    @TempDir
    Path tempDir;

    @Test
    void detectsOnlyGitHubAndGiteeZipArchives() {
        RemoteAddon.Version source = new RemoteAddon.Version(RemoteAddon.Source.GITHUB,
                GradleSourceBuilder.SOURCE_VERSION_ID, "owner/repo", "src", "main", Instant.EPOCH,
                RemoteAddon.VersionType.Release, new RemoteAddon.File(java.util.Map.of(),
                "https://github.com/owner/repo/archive/refs/heads/main.zip", "repo-main.zip"),
                List.of(), List.of(), List.of());
        assertTrue(GradleSourceBuilder.isSourceBuild(source));

        RemoteAddon.Version jar = new RemoteAddon.Version(RemoteAddon.Source.GITEE, "1", "owner/repo",
                "mod", "v1", Instant.EPOCH, RemoteAddon.VersionType.Release,
                new RemoteAddon.File(java.util.Map.of(), "https://gitee.com/owner/repo/x.jar", "mod.jar"),
                List.of(), List.of(), List.of());
        assertFalse(GradleSourceBuilder.isSourceBuild(jar));

        RemoteAddon.Version modrinth = new RemoteAddon.Version(RemoteAddon.Source.MODRINTH, "1", "abc",
                "mod", "v1", Instant.EPOCH, RemoteAddon.VersionType.Release,
                new RemoteAddon.File(java.util.Map.of(), "https://cdn.modrinth.com/x.zip", "mod.zip"),
                List.of(), List.of(), List.of());
        assertFalse(GradleSourceBuilder.isSourceBuild(modrinth));
    }

    @Test
    void collectsUsableBuiltJars() throws Exception {
        Path libs = Files.createDirectories(tempDir.resolve("build/libs"));
        Files.writeString(libs.resolve("example-mod-1.0.0.jar"), "jar");
        Files.writeString(libs.resolve("example-mod-1.0.0-sources.jar"), "sources");
        Files.writeString(libs.resolve("example-mod-1.0.0-javadoc.jar"), "javadoc");
        Files.writeString(libs.resolve("example-mod-1.0.0-dev.jar"), "dev");
        Files.writeString(libs.resolve("example-mod-1.0.0-shadow.jar"), "shadow");
        Files.writeString(libs.resolve("original-example-mod-1.0.0.jar"), "original");
        Files.writeString(libs.resolve("example-mod-1.0.0.pom"), "pom");

        List<Path> jars = GradleSourceBuilder.collectJars(libs);

        assertEquals(1, jars.size());
        assertEquals("example-mod-1.0.0.jar", jars.get(0).getFileName().toString());
    }
}

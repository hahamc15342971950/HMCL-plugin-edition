// SPDX-FileCopyrightText: Copyright (C) 2026 The HMCL Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.jackhuang.hmcl.addon;

import org.jackhuang.hmcl.util.io.FileUtils;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.jackhuang.hmcl.util.logging.Logger.LOG;

/// Builds a mod from a GitHub or Gitee source archive using Gradle and copies the produced
/// jar files into the `mods` directory of an instance.
public final class GradleSourceBuilder {

    /// The version id used for synthetic versions that download and compile a repository's source archive.
    public static final String SOURCE_VERSION_ID = "source-build";

    private GradleSourceBuilder() {
    }

    /// Returns whether the given version represents a source archive that must be compiled with Gradle.
    ///
    /// @param version the addon version
    /// @return `true` when the version is a GitHub/Gitee `.zip` source archive
    public static boolean isSourceBuild(RemoteAddon.Version version) {
        if (version == null || version.file() == null || version.file().filename() == null) {
            return false;
        }
        if (version.source() != RemoteAddon.Source.GITHUB && version.source() != RemoteAddon.Source.GITEE) {
            return false;
        }
        return version.file().filename().toLowerCase(Locale.ROOT).endsWith(".zip");
    }

    /// Extracts the source archive, runs Gradle to build the project, then copies the usable
    /// jars from `build/libs` into the given mods directory.
    ///
    /// @param archive  the downloaded source archive (`.zip`)
    /// @param workDir  a temporary working directory owned by this build
    /// @param modsDir  the `mods` directory of the target instance
    /// @return the paths of the jar files copied into `modsDir`
    /// @throws IOException if extraction, the Gradle build, or jar collection fails
    public static List<Path> build(Path archive, Path workDir, Path modsDir) throws IOException {
        Path projectDir = workDir.resolve("project");
        FileUtils.deleteDirectoryQuietly(projectDir);
        Files.createDirectories(projectDir);
        extractZip(archive, projectDir);

        Path projectRoot = findProjectRoot(projectDir);
        if (projectRoot == null) {
            throw new IOException("build.gradle or build.gradle.kts was not found in the downloaded source archive");
        }

        Path logFile = workDir.resolve("gradle-build.log");
        runGradle(projectRoot, logFile);

        Path libsDir = projectRoot.resolve("build").resolve("libs");
        List<Path> jars = collectJars(libsDir);
        if (jars.isEmpty()) {
            throw new IOException("Gradle build finished but no usable jar was found in " + libsDir
                    + " (log: " + logFile + ")");
        }

        Files.createDirectories(modsDir);
        List<Path> installed = new ArrayList<>();
        for (Path jar : jars) {
            Path target = modsDir.resolve(jar.getFileName().toString());
            Files.copy(jar, target, StandardCopyOption.REPLACE_EXISTING);
            installed.add(target);
        }
        LOG.info("Built " + installed.size() + " jar(s) from " + archive + ": " + installed);
        return installed;
    }

    /// Extracts a zip archive into the target directory, guarding against path traversal.
    private static void extractZip(Path archive, Path targetDir) throws IOException {
        try (InputStream in = Files.newInputStream(archive);
             ZipInputStream zip = new ZipInputStream(in, StandardCharsets.UTF_8)) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                Path resolved = targetDir.resolve(entry.getName()).normalize();
                if (!resolved.startsWith(targetDir)) {
                    throw new IOException("Unsafe zip entry: " + entry.getName());
                }
                if (entry.isDirectory()) {
                    Files.createDirectories(resolved);
                } else {
                    Files.createDirectories(resolved.getParent());
                    try (OutputStream out = Files.newOutputStream(resolved)) {
                        zip.transferTo(out);
                    }
                }
                zip.closeEntry();
            }
        }
    }

    /// Locates the Gradle project root inside the extracted archive (handles the single top-level
    /// directory produced by GitHub/Gitee archive downloads).
    private static Path findProjectRoot(Path extractedDir) throws IOException {
        if (isProjectRoot(extractedDir)) {
            return extractedDir;
        }
        try (Stream<Path> children = Files.list(extractedDir)) {
            List<Path> list = children.toList();
            if (list.size() == 1 && Files.isDirectory(list.get(0)) && isProjectRoot(list.get(0))) {
                return list.get(0);
            }
        }
        try (Stream<Path> walk = Files.walk(extractedDir, 2)) {
            return walk.filter(Files::isDirectory)
                    .filter(p -> p.getNameCount() - extractedDir.getNameCount() <= 2)
                    .filter(GradleSourceBuilder::isProjectRoot)
                    .min(Comparator.comparingInt(Path::getNameCount))
                    .orElse(null);
        }
    }

    private static boolean isProjectRoot(Path dir) {
        return Files.isDirectory(dir)
                && (Files.isRegularFile(dir.resolve("build.gradle"))
                || Files.isRegularFile(dir.resolve("build.gradle.kts"))
                || Files.isRegularFile(dir.resolve("settings.gradle"))
                || Files.isRegularFile(dir.resolve("settings.gradle.kts")));
    }

    /// Invokes the Gradle wrapper when present, falling back to a system `gradle` command.
    private static void runGradle(Path projectRoot, Path logFile) throws IOException {
        boolean windows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
        Path gradlewBat = projectRoot.resolve("gradlew.bat");
        Path gradlew = projectRoot.resolve("gradlew");

        List<String> command = new ArrayList<>();
        if (windows && Files.isRegularFile(gradlewBat)) {
            command.add("cmd.exe");
            command.add("/c");
            command.add(gradlewBat.toString());
        } else if (!windows && Files.isRegularFile(gradlew)) {
            gradlew.toFile().setExecutable(true);
            command.add("/bin/sh");
            command.add(gradlew.toString());
        } else {
            command.add(windows ? "gradle.bat" : "gradle");
        }
        command.add("build");
        command.add("-x");
        command.add("test");
        command.add("--no-daemon");
        command.add("--console=plain");

        ProcessBuilder builder = new ProcessBuilder(command);
        builder.directory(projectRoot.toFile());
        builder.redirectErrorStream(true);
        builder.redirectOutput(logFile.toFile());
        builder.environment().put("JAVA_HOME", System.getProperty("java.home"));
        builder.environment().put("JAVA_TOOL_OPTIONS", "");

        LOG.info("Running Gradle build: " + String.join(" ", command) + " in " + projectRoot);
        Process process;
        try {
            process = builder.start();
        } catch (IOException e) {
            throw new IOException("Failed to start Gradle. Please install Gradle and add it to PATH, or make sure gradlew is included: " + e.getMessage(), e);
        }
        try {
            int exitCode = process.waitFor();
            if (exitCode != 0) {
                throw new IOException("Gradle build failed with exit code " + exitCode
                        + " (log: " + logFile + ")\n" + tail(logFile, 2500));
            }
        } catch (InterruptedException e) {
            process.destroyForcibly();
            Thread.currentThread().interrupt();
            throw new IOException("Gradle build was interrupted", e);
        }
    }

    /// Collects the usable mod jars from `build/libs`, excluding sources, javadoc, dev and
    /// shadow-original artifacts.
    static List<Path> collectJars(Path libsDir) throws IOException {
        if (!Files.isDirectory(libsDir)) {
            return List.of();
        }
        try (Stream<Path> list = Files.list(libsDir)) {
            return list.filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".jar"))
                    .filter(p -> {
                        String name = p.getFileName().toString().toLowerCase(Locale.ROOT);
                        return !name.endsWith("-sources.jar")
                                && !name.endsWith("-javadoc.jar")
                                && !name.endsWith("-dev.jar")
                                && !name.endsWith("-shadow.jar")
                                && !name.startsWith("original-");
                    })
                    .sorted()
                    .toList();
        }
    }

    /// Reads the last `maxChars` characters of a text file for error reporting.
    private static String tail(Path file, int maxChars) {
        try {
            String content = Files.readString(file, StandardCharsets.UTF_8);
            return content.length() <= maxChars ? content : content.substring(content.length() - maxChars);
        } catch (IOException e) {
            return "";
        }
    }
}

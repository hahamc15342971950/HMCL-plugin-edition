// SPDX-FileCopyrightText: Copyright (C) 2026 The HMCL Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.jackhuang.hmcl.addon.repository;

import com.google.gson.annotations.SerializedName;
import com.google.gson.reflect.TypeToken;
import org.jackhuang.hmcl.addon.GradleSourceBuilder;
import org.jackhuang.hmcl.addon.RemoteAddon;
import org.jackhuang.hmcl.addon.RemoteAddonRepository;
import org.jackhuang.hmcl.download.DownloadCandidate;
import org.jackhuang.hmcl.download.DownloadCandidates;
import org.jackhuang.hmcl.download.DownloadProvider;
import org.jackhuang.hmcl.util.StringUtils;
import org.jackhuang.hmcl.util.io.HttpRequest;
import org.jackhuang.hmcl.util.io.NetworkUtils;
import org.jackhuang.hmcl.util.io.NoCandidatesException;
import org.jackhuang.hmcl.util.io.ResponseCodeException;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

import static org.jackhuang.hmcl.util.gson.JsonUtils.listTypeOf;
import static org.jackhuang.hmcl.util.logging.Logger.LOG;

/// Mod repository backed by [Gitee](https://gitee.com) Releases.
///
/// Searching uses the Gitee OpenAPI repository search; a personal access token can be provided
/// through the `GITEE_TOKEN` environment variable or the `hmcl.gitee.token` system property to
/// avoid anonymous rate limits. Every `.jar` asset of a repository release is exposed as a
/// downloadable version.
public final class GiteeRemoteAddonRepository implements RemoteAddonRepository {

    private static final GiteeRemoteAddonRepository INSTANCE = new GiteeRemoteAddonRepository();

    public static GiteeRemoteAddonRepository getInstance() {
        return INSTANCE;
    }

    private static final String PREFIX = "https://gitee.com/api/v5";
    private static final String BASE = "https://gitee.com";

    private GiteeRemoteAddonRepository() {
    }

    @Override
    public String getApiBaseUrl() {
        return PREFIX;
    }

    @Override
    public String getBaseUrl() {
        return BASE;
    }

    /// Returns the optional Gitee access token.
    private static @Nullable String token() {
        String token = System.getProperty("hmcl.gitee.token");
        if (token == null || token.isBlank()) {
            token = System.getenv("GITEE_TOKEN");
        }
        return token == null || token.isBlank() ? null : token.trim();
    }

    /// Appends the access token to `query` when one is configured.
    private static Map<String, String> withToken(Map<String, String> query) {
        String token = token();
        if (token != null) {
            query.put("access_token", token);
        }
        return query;
    }

    /// Executes a GET request returning a JSON object.
    private static <T> T get(DownloadProvider downloadProvider, String url, Class<T> type) throws IOException {
        DownloadCandidates candidates = downloadProvider.getVersionListCandidates(url);
        IOException exception = null;
        for (DownloadCandidate candidate : candidates.getCandidates()) {
            try {
                return HttpRequest.GET(candidate.displayUrl())
                        .header("User-Agent", "HMCL")
                        .getJson(type);
            } catch (IOException e) {
                LOG.warning("Failed to request Gitee API: " + candidate, e);
                IOException wrapper = new IOException("Failed to request Gitee API: " + candidate, e);
                if (candidates.getCandidates().size() == 1) {
                    exception = wrapper;
                } else {
                    if (exception == null) {
                        exception = new IOException("Failed to request Gitee API");
                    }
                    exception.addSuppressed(wrapper);
                }
            }
        }
        throw exception != null ? exception : new NoCandidatesException();
    }

    /// Executes a GET request returning a JSON array.
    private static <T> T get(DownloadProvider downloadProvider, String url, TypeToken<T> type) throws IOException {
        DownloadCandidates candidates = downloadProvider.getVersionListCandidates(url);
        IOException exception = null;
        for (DownloadCandidate candidate : candidates.getCandidates()) {
            try {
                return HttpRequest.GET(candidate.displayUrl())
                        .header("User-Agent", "HMCL")
                        .getJson(type);
            } catch (IOException e) {
                LOG.warning("Failed to request Gitee API: " + candidate, e);
                IOException wrapper = new IOException("Failed to request Gitee API: " + candidate, e);
                if (candidates.getCandidates().size() == 1) {
                    exception = wrapper;
                } else {
                    if (exception == null) {
                        exception = new IOException("Failed to request Gitee API");
                    }
                    exception.addSuppressed(wrapper);
                }
            }
        }
        throw exception != null ? exception : new NoCandidatesException();
    }

    @Override
    public SearchResult search(DownloadProvider downloadProvider, RemoteAddon.Type type, String gameVersion,
                               @Nullable Category category, int pageOffset, int pageSize, String searchFilter,
                               SortType sortType, SortOrder sortOrder) throws IOException {
        if (type != RemoteAddon.Type.MOD) {
            return SearchResult.empty();
        }
        Map<String, String> query = new LinkedHashMap<>();
        String keyword = StringUtils.isNotBlank(searchFilter) ? searchFilter.trim() : "minecraft";
        if (StringUtils.isNotBlank(gameVersion)) {
            keyword += " " + gameVersion;
        }
        query.put("q", keyword);
        query.put("page", Integer.toString(Math.max(0, pageOffset) + 1));
        query.put("per_page", Integer.toString(Math.max(1, Math.min(pageSize, 100))));
        switch (sortType) {
            case POPULARITY, TOTAL_DOWNLOADS -> query.put("sort", "stars_count");
            case LAST_UPDATED, DATE_CREATED -> query.put("sort", "updated_at");
            default -> {
            }
        }
        query.put("order", sortOrder == SortOrder.ASC ? "asc" : "desc");
        withToken(query);

        String url = NetworkUtils.withQuery(PREFIX + "/search/repositories", query);
        List<Repo> repos = get(downloadProvider, url, listTypeOf(Repo.class));
        if (repos == null) {
            return SearchResult.empty();
        }
        // Gitee does not report the total count; assume one more page exists after a full page.
        int totalPages = repos.size() < pageSize ? pageOffset + 1 : pageOffset + 2;
        return new SearchResult(repos.stream().map(Repo::toAddon), totalPages);
    }

    @Override
    public Optional<RemoteAddon.Version> getRemoteVersionByLocalFile(Path file) {
        return Optional.empty();
    }

    @Override
    public RemoteAddon getAddonById(DownloadProvider downloadProvider, String id) throws IOException {
        Map<String, String> query = withToken(new LinkedHashMap<>());
        String url = NetworkUtils.withQuery(PREFIX + "/repos/" + normalizeId(id), query);
        Repo repo = get(downloadProvider, url, Repo.class);
        if (repo == null) {
            throw new IOException("Empty Gitee repository response");
        }
        return repo.toAddon();
    }

    @Override
    public RemoteAddon resolveDependency(DownloadProvider downloadProvider, String id) throws IOException {
        try {
            return getAddonById(downloadProvider, id);
        } catch (IOException e) {
            if (e instanceof NoCandidatesException) {
                throw e;
            }
            List<Throwable> causes = new ArrayList<>(List.of(e));
            causes.addAll(List.of(e.getSuppressed()));
            if (causes.stream().allMatch(t -> {
                var cause = t.getCause();
                return cause == null
                        || cause instanceof FileNotFoundException
                        || cause instanceof ResponseCodeException rce && rce.getResponseCode() == 404;
            })) {
                return RemoteAddon.BROKEN;
            }
            throw e;
        }
    }

    @Override
    public RemoteAddon.File getAddonFile(String projectId, String fileId) {
        throw new UnsupportedOperationException();
    }

    @Override
    public Stream<RemoteAddon.Version> getRemoteVersionsById(DownloadProvider downloadProvider, String id) throws IOException {
        Map<String, String> query = withToken(new LinkedHashMap<>());
        query.put("page", "1");
        query.put("per_page", "100");
        String url = NetworkUtils.withQuery(PREFIX + "/repos/" + normalizeId(id) + "/releases", query);
        List<Release> releases = get(downloadProvider, url, listTypeOf(Release.class));
        List<RemoteAddon.Version> versions = releases != null
                ? new ArrayList<>(toVersions(normalizeId(id), releases))
                : new ArrayList<>();
        if (versions.isEmpty()) {
            // Repositories without prebuilt release jars are offered as a source archive that the
            // launcher compiles automatically with Gradle after downloading.
            Map<String, String> repoQuery = withToken(new LinkedHashMap<>());
            String repoUrl = NetworkUtils.withQuery(PREFIX + "/repos/" + normalizeId(id), repoQuery);
            Repo repo = get(downloadProvider, repoUrl, Repo.class);
            if (repo != null) {
                versions.add(createSourceBuildVersion(repo));
            }
        }
        return versions.stream();
    }

    /// Creates a synthetic version pointing to the repository source archive, which is compiled
    /// with Gradle after downloading.
    ///
    /// @param repo the Gitee repository
    /// @return the source build version
    static RemoteAddon.Version createSourceBuildVersion(Repo repo) {
        String fullName = repo.fullName();
        String branch = repo.defaultBranch() != null && !repo.defaultBranch().isBlank()
                ? repo.defaultBranch() : "master";
        String archiveUrl = BASE + "/" + fullName + "/repository/archive/" + branch + ".zip";
        String fileName = (repo.name() != null && !repo.name().isBlank() ? repo.name() : fullName) + "-" + branch + ".zip";
        return new RemoteAddon.Version(
                RemoteAddon.Source.GITEE,
                GradleSourceBuilder.SOURCE_VERSION_ID,
                fullName,
                "源码构建 (" + branch + ")",
                branch,
                repo.updatedAt() != null ? parseDate(repo.updatedAt()) : null,
                RemoteAddon.VersionType.Release,
                new RemoteAddon.File(Map.of(), archiveUrl, fileName),
                List.of(),
                List.of(),
                List.of()
        );
    }

    /// Converts Gitee releases into downloadable mod versions (one version per `.jar` asset).
    ///
    /// @param projectId the normalized `owner/repo` identifier
    /// @param releases  the releases to convert
    /// @return the converted versions
    static List<RemoteAddon.Version> toVersions(String projectId, List<Release> releases) {
        List<RemoteAddon.Version> versions = new ArrayList<>();
        for (Release release : releases) {
            if (release == null) {
                continue;
            }
            List<Asset> assets = release.assets() != null ? release.assets() : List.of();
            for (Asset asset : assets) {
                if (asset == null || asset.name() == null || asset.browserDownloadUrl() == null
                        || !isJarAsset(asset.name())) {
                    continue;
                }
                RemoteAddon.File file = new RemoteAddon.File(Map.of(), asset.browserDownloadUrl(), asset.name());
                String tag = release.tagName() != null ? release.tagName() : "";
                String versionName = StringUtils.isNotBlank(release.name()) ? release.name() : tag;
                RemoteAddon.VersionType versionType = release.prerelease()
                        ? RemoteAddon.VersionType.Beta : RemoteAddon.VersionType.Release;
                versions.add(new RemoteAddon.Version(
                        RemoteAddon.Source.GITEE,
                        String.valueOf(release.id()),
                        projectId,
                        versionName,
                        tag,
                        parseDate(release.createdAt()),
                        versionType,
                        file,
                        List.of(),
                        List.of(),
                        List.of()
                ));
            }
        }
        return versions;
    }

    @Override
    public Stream<RemoteAddon.Version> getRemoteVersionsById(DownloadProvider downloadProvider, String id, String gameVersion) throws IOException {
        // Gitee releases do not declare supported game versions, so every release is kept.
        return getRemoteVersionsById(downloadProvider, id);
    }

    @Override
    public @Nullable String getAddonChangelog(DownloadProvider downloadProvider, String addonId, String versionId) throws IOException {
        Map<String, String> query = withToken(new LinkedHashMap<>());
        String url = NetworkUtils.withQuery(PREFIX + "/repos/" + normalizeId(addonId) + "/releases/" + versionId, query);
        Release release = get(downloadProvider, url, Release.class);
        return release != null ? release.body() : null;
    }

    @Override
    public @NotNull String getVersionPageUrl(RemoteAddon.Version version) {
        if (GradleSourceBuilder.SOURCE_VERSION_ID.equals(version.versionId())) {
            return BASE + "/" + version.projectId() + "/tree/" + version.version();
        }
        return BASE + "/" + version.projectId() + "/releases";
    }

    @Override
    public Stream<Category> getCategories(RemoteAddon.Type type) {
        return Stream.empty();
    }

    /// Returns whether `name` is a downloadable mod jar (excluding sources and javadoc archives).
    private static boolean isJarAsset(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.endsWith(".jar")
                && !lower.endsWith("-sources.jar")
                && !lower.endsWith("-javadoc.jar");
    }

    /// Strips a URL prefix or leading slash from a repository identifier.
    private static String normalizeId(String id) {
        String normalized = id.trim();
        for (String prefix : List.of(BASE + "/", "https://gitee.com/", "http://gitee.com/")) {
            if (normalized.startsWith(prefix)) {
                normalized = normalized.substring(prefix.length());
                break;
            }
        }
        return StringUtils.removePrefix(normalized, "/");
    }

    /// Parses a Gitee timestamp, falling back to [Instant#EPOCH].
    private static Instant parseDate(@Nullable String value) {
        if (value == null || value.isBlank()) {
            return Instant.EPOCH;
        }
        try {
            return OffsetDateTime.parse(value).toInstant();
        } catch (RuntimeException e) {
            try {
                return Instant.parse(value);
            } catch (RuntimeException ignored) {
                return Instant.EPOCH;
            }
        }
    }

    /// Gitee repository record.
    public record Repo(long id, String name, @SerializedName("full_name") String fullName,
                       @Nullable String description, @SerializedName("html_url") String htmlUrl,
                       @Nullable Owner owner, @SerializedName("stargazers_count") int stargazersCount,
                       @SerializedName("forks_count") int forksCount,
                       @SerializedName("default_branch") @Nullable String defaultBranch,
                       @SerializedName("created_at") @Nullable String createdAt,
                       @SerializedName("updated_at") @Nullable String updatedAt) implements RemoteAddon.IAddon {

        @Override
        public List<RemoteAddon> loadDependencies(RemoteAddonRepository repo, DownloadProvider downloadProvider) {
            return List.of();
        }

        @Override
        public Stream<RemoteAddon.Version> loadVersions(RemoteAddonRepository repo, DownloadProvider downloadProvider) throws IOException {
            return repo.getRemoteVersionsById(downloadProvider, fullName);
        }

        /// Converts this repository into an addon entry shown in the download list.
        public RemoteAddon toAddon() {
            String author = owner != null && owner.login() != null ? owner.login() : "";
            String icon = owner != null && owner.avatarUrl() != null ? owner.avatarUrl() : "";
            String title = name != null && !name.isBlank() ? name : fullName;
            return new RemoteAddon(
                    name != null ? name : fullName,
                    author,
                    title,
                    description != null ? description : "",
                    Collections.emptyList(),
                    htmlUrl != null ? htmlUrl : BASE + "/" + fullName,
                    icon,
                    this,
                    RemoteAddon.Type.MOD
            );
        }
    }

    /// Gitee owner record.
    public record Owner(String login, @SerializedName("avatar_url") String avatarUrl) {
    }

    /// Gitee release record.
    public record Release(long id, @SerializedName("tag_name") String tagName, @Nullable String name,
                          @Nullable String body, boolean prerelease,
                          @SerializedName("created_at") @Nullable String createdAt,
                          @Nullable List<Asset> assets) {
    }

    /// Gitee release asset record.
    public record Asset(@Nullable String name, @SerializedName("browser_download_url") String browserDownloadUrl) {
    }
}

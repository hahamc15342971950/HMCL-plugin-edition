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

/// Mod repository backed by [GitHub](https://github.com) Releases.
///
/// Searching uses the GitHub repository search API limited to Minecraft mod repositories,
/// and every `.jar` asset of a repository release is exposed as a downloadable version.
public final class GitHubRemoteAddonRepository implements RemoteAddonRepository {

    private static final GitHubRemoteAddonRepository INSTANCE = new GitHubRemoteAddonRepository();

    public static GitHubRemoteAddonRepository getInstance() {
        return INSTANCE;
    }

    private static final String PREFIX = "https://api.github.com";
    private static final String BASE = "https://github.com";

    private GitHubRemoteAddonRepository() {
    }

    @Override
    public String getApiBaseUrl() {
        return PREFIX;
    }

    @Override
    public String getBaseUrl() {
        return BASE;
    }

    /// Returns the optional GitHub token used to raise API rate limits.
    private static @Nullable String token() {
        String token = System.getProperty("hmcl.github.token");
        if (token == null || token.isBlank()) {
            token = System.getenv("GITHUB_TOKEN");
        }
        return token == null || token.isBlank() ? null : token.trim();
    }

    /// Executes a GET request against `url` trying every candidate URL of the download provider.
    private static <T> T get(DownloadProvider downloadProvider, String url, TypeToken<T> type) throws IOException {
        DownloadCandidates candidates = downloadProvider.getVersionListCandidates(url);
        IOException exception = null;
        for (DownloadCandidate candidate : candidates.getCandidates()) {
            try {
                HttpRequest request = HttpRequest.GET(candidate.displayUrl())
                        .header("User-Agent", "HMCL")
                        .header("Accept", "application/vnd.github+json")
                        .header("X-GitHub-Api-Version", "2022-11-28");
                String token = token();
                if (token != null) {
                    request.authorization("Bearer", token);
                }
                return request.getJson(type);
            } catch (IOException e) {
                LOG.warning("Failed to request GitHub API: " + candidate, e);
                IOException wrapper = new IOException("Failed to request GitHub API: " + candidate, e);
                if (candidates.getCandidates().size() == 1) {
                    exception = wrapper;
                } else {
                    if (exception == null) {
                        exception = new IOException("Failed to request GitHub API");
                    }
                    exception.addSuppressed(wrapper);
                }
            }
        }
        throw exception != null ? exception : new NoCandidatesException();
    }

    /// Executes a GET request for a single JSON object against `url`.
    private static <T> T get(DownloadProvider downloadProvider, String url, Class<T> type) throws IOException {
        DownloadCandidates candidates = downloadProvider.getVersionListCandidates(url);
        IOException exception = null;
        for (DownloadCandidate candidate : candidates.getCandidates()) {
            try {
                HttpRequest request = HttpRequest.GET(candidate.displayUrl())
                        .header("User-Agent", "HMCL")
                        .header("Accept", "application/vnd.github+json")
                        .header("X-GitHub-Api-Version", "2022-11-28");
                String token = token();
                if (token != null) {
                    request.authorization("Bearer", token);
                }
                return request.getJson(type);
            } catch (IOException e) {
                LOG.warning("Failed to request GitHub API: " + candidate, e);
                IOException wrapper = new IOException("Failed to request GitHub API: " + candidate, e);
                if (candidates.getCandidates().size() == 1) {
                    exception = wrapper;
                } else {
                    if (exception == null) {
                        exception = new IOException("Failed to request GitHub API");
                    }
                    exception.addSuppressed(wrapper);
                }
            }
        }
        throw exception != null ? exception : new NoCandidatesException();
    }

    /// Builds the search query for `type`.
    private static String buildQuery(String searchFilter, String gameVersion) {
        StringBuilder query = new StringBuilder();
        if (StringUtils.isNotBlank(searchFilter)) {
            query.append(searchFilter.trim()).append(' ');
        } else {
            query.append("minecraft ");
        }
        query.append("mod");
        if (StringUtils.isNotBlank(gameVersion)) {
            query.append(" ").append(gameVersion);
        }
        return query.toString();
    }

    @Override
    public SearchResult search(DownloadProvider downloadProvider, RemoteAddon.Type type, String gameVersion,
                               @Nullable Category category, int pageOffset, int pageSize, String searchFilter,
                               SortType sortType, SortOrder sortOrder) throws IOException {
        if (type != RemoteAddon.Type.MOD) {
            return SearchResult.empty();
        }
        Map<String, String> query = new LinkedHashMap<>();
        query.put("q", buildQuery(searchFilter, gameVersion));
        query.put("page", Integer.toString(Math.max(0, pageOffset) + 1));
        query.put("per_page", Integer.toString(Math.max(1, Math.min(pageSize, 100))));
        switch (sortType) {
            case POPULARITY, TOTAL_DOWNLOADS -> query.put("sort", "stars");
            case DATE_CREATED, LAST_UPDATED -> query.put("sort", "updated");
            default -> {
            }
        }
        if (sortOrder == SortOrder.ASC) {
            query.put("order", "asc");
        } else {
            query.put("order", "desc");
        }

        String url = NetworkUtils.withQuery(PREFIX + "/search/repositories", query);
        SearchResponse response = get(downloadProvider, url, SearchResponse.class);
        List<Repo> items = response.items() != null ? response.items() : List.of();
        int totalCount = Math.max(0, response.totalCount());
        int totalPages = pageSize > 0 ? (int) Math.ceil((double) totalCount / pageSize) : 0;
        return new SearchResult(items.stream().map(Repo::toAddon), totalPages);
    }

    @Override
    public Optional<RemoteAddon.Version> getRemoteVersionByLocalFile(Path file) {
        return Optional.empty();
    }

    @Override
    public RemoteAddon getAddonById(DownloadProvider downloadProvider, String id) throws IOException {
        String url = PREFIX + "/repos/" + normalizeId(id);
        Repo repo = get(downloadProvider, url, Repo.class);
        if (repo == null) {
            throw new IOException("Empty GitHub repository response");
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
        String url = PREFIX + "/repos/" + normalizeId(id) + "/releases?per_page=100";
        List<Release> releases = get(downloadProvider, url, listTypeOf(Release.class));
        List<RemoteAddon.Version> versions = releases != null
                ? new ArrayList<>(toVersions(normalizeId(id), releases))
                : new ArrayList<>();
        if (versions.isEmpty()) {
            // Repositories without prebuilt release jars are offered as a source archive that the
            // launcher compiles automatically with Gradle after downloading.
            Repo repo = get(downloadProvider, PREFIX + "/repos/" + normalizeId(id), Repo.class);
            if (repo != null) {
                versions.add(createSourceBuildVersion(repo));
            }
        }
        return versions.stream();
    }

    /// Creates a synthetic version pointing to the repository source archive, which is compiled
    /// with Gradle after downloading.
    ///
    /// @param repo the GitHub repository
    /// @return the source build version
    static RemoteAddon.Version createSourceBuildVersion(Repo repo) {
        String fullName = repo.fullName();
        String branch = repo.defaultBranch() != null && !repo.defaultBranch().isBlank()
                ? repo.defaultBranch() : "main";
        String archiveUrl = BASE + "/" + fullName + "/archive/refs/heads/" + branch + ".zip";
        String fileName = (repo.name() != null && !repo.name().isBlank() ? repo.name() : fullName) + "-" + branch + ".zip";
        return new RemoteAddon.Version(
                RemoteAddon.Source.GITHUB,
                GradleSourceBuilder.SOURCE_VERSION_ID,
                fullName,
                "源码构建 (" + branch + ")",
                branch,
                repo.updatedAt() != null ? repo.updatedAt() : Instant.EPOCH,
                RemoteAddon.VersionType.Release,
                new RemoteAddon.File(Map.of(), archiveUrl, fileName),
                List.of(),
                List.of(),
                List.of()
        );
    }

    /// Converts GitHub releases into downloadable mod versions (one version per `.jar` asset).
    ///
    /// @param projectId the normalized `owner/repo` identifier
    /// @param releases  the releases to convert
    /// @return the converted versions
    static List<RemoteAddon.Version> toVersions(String projectId, List<Release> releases) {
        List<RemoteAddon.Version> versions = new ArrayList<>();
        for (Release release : releases) {
            if (release == null || release.draft()) {
                continue;
            }
            List<Asset> assets = release.assets() != null ? release.assets() : List.of();
            for (Asset asset : assets) {
                if (asset == null || asset.name() == null || asset.browserDownloadUrl() == null
                        || !isJarAsset(asset.name())) {
                    continue;
                }
                Map<String, String> hashes = new LinkedHashMap<>();
                String digest = asset.digest();
                if (digest != null && digest.startsWith("sha256:")) {
                    hashes.put("sha256", digest.substring("sha256:".length()));
                }
                RemoteAddon.File file = new RemoteAddon.File(hashes, asset.browserDownloadUrl(), asset.name());
                String tag = release.tagName() != null ? release.tagName() : "";
                String versionName = StringUtils.isNotBlank(release.name()) ? release.name() : tag;
                Instant published = release.publishedAt() != null ? release.publishedAt() : release.createdAt();
                RemoteAddon.VersionType versionType = release.prerelease()
                        ? RemoteAddon.VersionType.Beta : RemoteAddon.VersionType.Release;
                versions.add(new RemoteAddon.Version(
                        RemoteAddon.Source.GITHUB,
                        String.valueOf(release.id()),
                        projectId,
                        versionName,
                        tag,
                        published,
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
        // GitHub releases do not declare supported game versions, so every release is kept.
        return getRemoteVersionsById(downloadProvider, id);
    }

    @Override
    public @Nullable String getAddonChangelog(DownloadProvider downloadProvider, String addonId, String versionId) throws IOException {
        String url = PREFIX + "/repos/" + normalizeId(addonId) + "/releases/" + versionId;
        Release release = get(downloadProvider, url, Release.class);
        return release != null ? release.body() : null;
    }

    @Override
    public @NotNull String getVersionPageUrl(RemoteAddon.Version version) {
        if (GradleSourceBuilder.SOURCE_VERSION_ID.equals(version.versionId())) {
            return BASE + "/" + version.projectId() + "/tree/" + version.version();
        }
        return BASE + "/" + version.projectId() + "/releases/tag/" + version.version();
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

    /// Strips a leading slash or URL prefix from a repository identifier.
    private static String normalizeId(String id) {
        String normalized = id.trim();
        if (normalized.startsWith(BASE + "/")) {
            normalized = normalized.substring((BASE + "/").length());
        }
        return StringUtils.removePrefix(normalized, "/");
    }

    /// GitHub search response.
    public record SearchResponse(@SerializedName("total_count") int totalCount, List<Repo> items) {
    }

    /// GitHub repository record.
    public record Repo(long id, String name, @SerializedName("full_name") String fullName,
                       @Nullable String description, @SerializedName("html_url") String htmlUrl,
                       @Nullable Owner owner, @Nullable List<String> topics,
                       @SerializedName("stargazers_count") int stargazersCount,
                       @SerializedName("forks_count") int forksCount,
                       @SerializedName("default_branch") @Nullable String defaultBranch,
                       @SerializedName("created_at") @Nullable Instant createdAt,
                       @SerializedName("updated_at") @Nullable Instant updatedAt) implements RemoteAddon.IAddon {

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
                    topics != null ? topics : Collections.emptyList(),
                    htmlUrl != null ? htmlUrl : BASE + "/" + fullName,
                    icon,
                    this,
                    RemoteAddon.Type.MOD
            );
        }
    }

    /// GitHub owner record.
    public record Owner(String login, @SerializedName("avatar_url") String avatarUrl) {
    }

    /// GitHub release record.
    public record Release(long id, @SerializedName("tag_name") String tagName, @Nullable String name,
                          @Nullable String body, boolean draft, boolean prerelease,
                          @SerializedName("created_at") @Nullable Instant createdAt,
                          @SerializedName("published_at") @Nullable Instant publishedAt,
                          @Nullable List<Asset> assets) {
    }

    /// GitHub release asset record.
    public record Asset(long id, String name, @SerializedName("browser_download_url") String browserDownloadUrl,
                        long size, @Nullable String digest) {
    }
}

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
    private static final String SEARCH_ENDPOINT = "https://so.gitee.com/v1/search/widget/wong1slagnlmzwvsu5ya";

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
        // Gitee's OpenAPI repository search rejects anonymous requests with 403, so use the public
        // search widget API that powers so.gitee.com instead.
        int size = Math.max(1, Math.min(pageSize, 50));
        Map<String, String> query = new LinkedHashMap<>();
        String keyword = StringUtils.isNotBlank(searchFilter) ? searchFilter.trim() : "minecraft";
        if (StringUtils.isNotBlank(gameVersion)) {
            keyword += " " + gameVersion;
        }
        query.put("q", keyword);
        query.put("from", Integer.toString(Math.max(0, pageOffset) * size));
        query.put("size", Integer.toString(size));

        String url = NetworkUtils.withQuery(SEARCH_ENDPOINT, query);
        WidgetResponse response = get(downloadProvider, url, WidgetResponse.class);
        if (response == null || response.hits() == null || response.hits().hits() == null) {
            return SearchResult.empty();
        }
        List<Hit> hits = response.hits().hits();
        List<RemoteAddon> addons = new ArrayList<>();
        for (Hit hit : hits) {
            RemoteAddon addon = toAddon(hit);
            if (addon != null) {
                addons.add(addon);
            }
        }
        long total = response.hits().total() != null && response.hits().total().value() != null
                ? response.hits().total().value() : -1;
        int totalPages;
        if (total >= 0) {
            totalPages = (int) Math.ceil((double) total / size);
        } else {
            totalPages = hits.size() < size ? pageOffset + 1 : pageOffset + 2;
        }
        return new SearchResult(addons.stream(), totalPages);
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
                try {
                    return java.time.LocalDateTime.parse(value,
                                    java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"))
                            .atZone(java.time.ZoneId.of("Asia/Shanghai")).toInstant();
                } catch (RuntimeException ignoredAgain) {
                    return Instant.EPOCH;
                }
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

    /// Converts a Gitee search widget hit into an addon entry, or `null` when required fields are missing.
    private static @Nullable RemoteAddon toAddon(Hit hit) {
        if (hit == null || hit.fields() == null) {
            return null;
        }
        Fields fields = hit.fields();
        String url = first(fields.url());
        String fullName = null;
        if (url != null) {
            String prefix = BASE + "/";
            if (url.startsWith(prefix)) {
                fullName = url.substring(prefix.length());
            }
        }
        if (fullName == null || fullName.isBlank()) {
            fullName = first(fields.title());
        }
        if (fullName == null || fullName.isBlank()) {
            return null;
        }
        fullName = fullName.replaceAll("^/+", "").replaceAll("/+$", "");
        int slash = fullName.indexOf('/');
        String ownerName = slash > 0 ? fullName.substring(0, slash) : first(fields.ownerPathKeyword());
        if (ownerName == null || ownerName.isBlank()) {
            ownerName = "";
        }
        String name = slash > 0 && slash + 1 < fullName.length() ? fullName.substring(slash + 1) : first(fields.path());
        if (name == null || name.isBlank()) {
            name = fullName;
        }
        String description = first(fields.description());
        String updatedAt = first(fields.lastPushAt());
        long id = parseLong(hit._id(), firstLong(fields.id()));
        Repo repo = new Repo(
                id,
                name,
                fullName,
                description != null ? description : "",
                url != null ? url : BASE + "/" + fullName,
                new Owner(ownerName, null),
                (int) firstLong(fields.countStar()),
                (int) firstLong(fields.countFork()),
                null,
                null,
                updatedAt
        );
        return repo.toAddon();
    }

    private static <T> @Nullable T first(List<T> list) {
        return list == null || list.isEmpty() ? null : list.get(0);
    }

    private static long firstLong(List<Long> list) {
        Long value = first(list);
        return value != null ? value : 0L;
    }

    private static long parseLong(@Nullable String value, long fallback) {
        if (value == null || value.isBlank()) {
            return fallback;
        }
        try {
            return Long.parseLong(value.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    /// Gitee search widget API response.
    public record WidgetResponse(@Nullable Hits hits) {
    }

    /// Search result container.
    public record Hits(@Nullable Total total, @Nullable List<Hit> hits) {
    }

    /// Total hit count.
    public record Total(@Nullable Long value, @Nullable String relation) {
    }

    /// Single search hit.
    public record Hit(@Nullable String _id, @Nullable Fields fields) {
    }

    /// Search hit fields returned by the Gitee search widget API.
    public record Fields(@Nullable List<String> title, @Nullable List<String> url,
                         @Nullable List<String> description,
                         @SerializedName("last_push_at") @Nullable List<String> lastPushAt,
                         @SerializedName("count.star") @Nullable List<Long> countStar,
                         @SerializedName("count.fork") @Nullable List<Long> countFork,
                         @SerializedName("owner.path.keyword") @Nullable List<String> ownerPathKeyword,
                         @Nullable List<Long> id, @Nullable List<String> path) {
    }
}

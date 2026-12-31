// SPDX-FileCopyrightText: Copyright (C) 2026 The HMCL Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.jackhuang.hmcl.plugin.api.download;

import org.jetbrains.annotations.NotNullByDefault;

/// Takes over the transfer of a single HTTP file download initiated by the launcher.
///
/// Register an implementation with
/// [org.jackhuang.hmcl.plugin.api.PluginContext#registerDownloadInterceptor(DownloadInterceptor)].
/// The launcher calls it for game files (the game itself, libraries, assets, Java runtimes),
/// mods, modpacks and any other file downloaded over HTTP(S).
///
/// The interceptor only performs the byte transfer; the launcher still validates checksums,
/// updates its cache and places the file at its destination after [#intercept] returns `true`.
@NotNullByDefault
@FunctionalInterface
public interface DownloadInterceptor {

    /// Transfers the resource described by `context` into the launcher-provided sink.
    ///
    /// Returning `false` declines the transfer (nothing may have been written yet) so the next
    /// interceptor, or the launcher's built-in downloader, handles the file. Returning `true`
    /// signals that every byte was written in order and the written size matches
    /// [DownloadContext#getContentLength()] whenever that value is non-negative.
    ///
    /// If the interceptor throws, or returns `false` after writing data, the launcher discards
    /// the partial output and falls back to its built-in downloader, so a faulty interceptor
    /// never breaks a download.
    ///
    /// @param context the transfer description and byte sink
    /// @return `true` if the resource was fully written, `false` to decline
    /// @throws Exception if the transfer failed or was cancelled
    boolean intercept(DownloadContext context) throws Exception;
}

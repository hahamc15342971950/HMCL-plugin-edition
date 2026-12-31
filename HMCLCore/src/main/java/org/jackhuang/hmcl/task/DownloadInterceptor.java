// SPDX-FileCopyrightText: Copyright (C) 2026 The HMCL Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.jackhuang.hmcl.task;

import org.jetbrains.annotations.NotNullByDefault;

/// Takes over the transfer of a single HTTP file download initiated by the launcher.
///
/// Interceptors are registered through [DownloadHooks#register(String, DownloadInterceptor)] and
/// are invoked by [FetchTask] for every fresh HTTP response with an identity content encoding.
/// Typical uses are multi-threaded range downloaders or mirror switchers.
///
/// The interceptor only performs the byte transfer: the launcher still validates checksums,
/// updates its caches and places the file at its destination after [#intercept] returns `true`.
@NotNullByDefault
@FunctionalInterface
public interface DownloadInterceptor {

    /// Transfers the resource described by `context` into the launcher-provided sink.
    ///
    /// Returning `false` declines the transfer so the next interceptor, or finally the built-in
    /// downloader, handles the file; in that case nothing may have been written yet. Returning
    /// `true` signals that the whole resource has been written in order and the byte count
    /// matches [#DownloadInterceptContext#getContentLength()] whenever that value is non-negative.
    ///
    /// Throwing an exception or returning `false` after writing data makes the launcher discard
    /// the partial output and fall back to its own downloader, so a faulty interceptor never
    /// breaks a download.
    ///
    /// @param context the transfer description and byte sink
    /// @return `true` if the resource was fully written to the sink, `false` to decline
    /// @throws Exception if the transfer failed or was cancelled
    boolean intercept(DownloadInterceptContext context) throws Exception;
}

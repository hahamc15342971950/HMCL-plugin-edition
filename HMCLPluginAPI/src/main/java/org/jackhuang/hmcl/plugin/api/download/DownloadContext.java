// SPDX-FileCopyrightText: Copyright (C) 2026 The HMCL Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.jackhuang.hmcl.plugin.api.download;

import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;

/// Describes one HTTP file download that a [DownloadInterceptor] may take over.
///
/// The launcher offers the context to every registered interceptor after it has resolved the
/// final response of a download (redirects included) and before it reads the response body.
/// A plugin that takes over the transfer writes the bytes sequentially through
/// [#write(byte[], int, int)]; the launcher still verifies checksums, updates its caches and
/// places the file at its destination.
@NotNullByDefault
public interface DownloadContext {

    /// Returns the final HTTP(S) URL of the response after redirects.
    ///
    /// @return the URL string
    String getUrl();

    /// Returns the suggested file name announced by the launcher, if any.
    ///
    /// @return the file name, or `null` when unknown
    @Nullable String getFileName();

    /// Returns the number of bytes the server announced, or `-1` when unknown.
    ///
    /// A value of `0` means the resource is empty. Interceptors that only want to handle files
    /// above some size should decline small resources by returning `false`.
    ///
    /// @return the content length, or `-1` when unknown
    long getContentLength();

    /// Consumes the next `length` bytes of the resource in sequential order.
    ///
    /// May only be called by the interceptor that took over the download, from a single thread.
    /// A failure marks the sink as broken and makes the launcher discard the partial output and
    /// fall back to its built-in downloader.
    ///
    /// @param buffer the source buffer
    /// @param offset the start offset inside `buffer`
    /// @param length the number of bytes to consume
    /// @throws IOException if the sink rejects the bytes
    void write(byte[] buffer, int offset, int length) throws IOException;

    /// Reports the transfer progress to the launcher so its progress bar and speed meter move.
    ///
    /// @param downloadedBytes the number of bytes transferred so far, never negative
    /// @param totalBytes      the total number of bytes, or `-1` when unknown
    void reportProgress(long downloadedBytes, long totalBytes);

    /// Returns whether the owning download task has been cancelled.
    ///
    /// Interceptors should poll this flag while waiting or transferring and stop promptly.
    ///
    /// @return whether the download was cancelled
    boolean isCancelled();
}

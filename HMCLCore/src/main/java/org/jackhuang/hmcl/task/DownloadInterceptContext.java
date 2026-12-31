// SPDX-FileCopyrightText: Copyright (C) 2026 The HMCL Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.jackhuang.hmcl.task;

import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.util.Objects;
import java.util.function.BooleanSupplier;

/// Describes one HTTP file transfer that a [DownloadInterceptor] may take over.
///
/// The launcher creates an instance after it has resolved the final response of a download
/// (redirects included) and before it starts reading the response body. An interceptor that
/// returns `true` from [DownloadInterceptor#intercept(DownloadInterceptContext)] must have
/// written every byte of the resource, in order, through [#write(byte[], int, int)].
///
/// The sink is owned by the launcher: integrity checks, caching and placing the file at its
/// final location are still performed by the launcher after the bytes have been written.
@NotNullByDefault
public final class DownloadInterceptContext {

    /// Receives the bytes of the resource in sequential order.
    @FunctionalInterface
    public interface ByteSink {
        /// Consumes `length` bytes starting at `offset`. The buffer may be reused afterwards.
        ///
        /// @param buffer the source buffer
        /// @param offset the start offset inside `buffer`
        /// @param length the number of bytes to consume
        /// @throws IOException if the bytes cannot be accepted
        void write(byte[] buffer, int offset, int length) throws IOException;
    }

    /// Receives progress updates while the resource is transferred.
    @FunctionalInterface
    public interface ProgressCallback {
        /// Reports how many bytes of the resource have been transferred so far.
        ///
        /// @param downloadedBytes the number of bytes transferred so far, never negative
        /// @param totalBytes      the total number of bytes, or `-1` when unknown
        void update(long downloadedBytes, long totalBytes);
    }

    /// The final HTTP(S) URL of the response after redirects.
    private final String url;

    /// The suggested file name, or `null` when the launcher has no destination name.
    private final @Nullable String fileName;

    /// The expected number of bytes, or `-1` when the server did not announce a length.
    private final long contentLength;

    /// The sequential sink owned by the launcher.
    private final ByteSink sink;

    /// The progress callback owned by the launcher.
    private final ProgressCallback progressCallback;

    /// Reports whether the owning download task has been cancelled.
    private final BooleanSupplier cancellation;

    /// The number of bytes accepted by [#write(byte[], int, int)] so far.
    private long written;

    /// Creates a context for a single response.
    ///
    /// @param url              the final HTTP(S) URL of the response
    /// @param fileName         the suggested file name, or `null`
    /// @param contentLength    the expected byte count, or `-1` when unknown
    /// @param sink             the sequential sink owned by the launcher
    /// @param progressCallback the progress callback owned by the launcher
    /// @param cancellation     reports whether the download task was cancelled
    public DownloadInterceptContext(String url, @Nullable String fileName, long contentLength,
                                    ByteSink sink, ProgressCallback progressCallback, BooleanSupplier cancellation) {
        this.url = Objects.requireNonNull(url, "url");
        this.fileName = fileName;
        this.contentLength = contentLength;
        this.sink = Objects.requireNonNull(sink, "sink");
        this.progressCallback = Objects.requireNonNull(progressCallback, "progressCallback");
        this.cancellation = Objects.requireNonNull(cancellation, "cancellation");
    }

    /// Returns the final HTTP(S) URL of the response.
    ///
    /// @return the URL string
    public String getUrl() {
        return url;
    }

    /// Returns the suggested file name announced by the launcher, if any.
    ///
    /// @return the file name, or `null`
    public @Nullable String getFileName() {
        return fileName;
    }

    /// Returns the number of bytes the server announced, or `-1` when unknown.
    ///
    /// @return the content length
    public long getContentLength() {
        return contentLength;
    }

    /// Consumes the next `length` bytes of the resource in order.
    ///
    /// Concurrent calls are not allowed. Once this method throws, the sink is broken and the
    /// launcher discards everything written so far.
    ///
    /// @param buffer the source buffer
    /// @param offset the start offset inside `buffer`
    /// @param length the number of bytes to consume
    /// @throws IOException            if the sink rejects the bytes
    /// @throws IllegalArgumentException if the range is outside the buffer
    public void write(byte[] buffer, int offset, int length) throws IOException {
        Objects.requireNonNull(buffer, "buffer");
        if (offset < 0 || length < 0 || offset + length > buffer.length) {
            throw new IllegalArgumentException("Invalid range: offset=" + offset + ", length=" + length + ", buffer=" + buffer.length);
        }
        sink.write(buffer, offset, length);
        written += length;
    }

    /// Reports the transfer progress to the launcher.
    ///
    /// @param downloadedBytes the number of bytes transferred so far, never negative
    /// @param totalBytes      the total number of bytes, or `-1` when unknown
    public void reportProgress(long downloadedBytes, long totalBytes) {
        if (downloadedBytes < 0) {
            throw new IllegalArgumentException("downloadedBytes must not be negative: " + downloadedBytes);
        }
        progressCallback.update(downloadedBytes, totalBytes);
    }

    /// Returns whether the owning download task has been cancelled.
    ///
    /// Interceptors should poll this flag and stop transferring promptly when it becomes `true`.
    ///
    /// @return whether the download was cancelled
    public boolean isCancelled() {
        return cancellation.getAsBoolean();
    }

    /// Returns the number of bytes accepted by [#write(byte[], int, int)] so far.
    ///
    /// @return the written byte count
    public long getWritten() {
        return written;
    }

    /// Returns whether any byte has been written into the sink, meaning the sink can no longer
    /// be handed to another interceptor or to the built-in downloader.
    ///
    /// @return whether data was written
    public boolean hasWrittenData() {
        return written > 0;
    }
}

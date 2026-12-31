// SPDX-FileCopyrightText: Copyright (C) 2026 The HMCL Authors
// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package org.jackhuang.hmcl.task;

import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.jackhuang.hmcl.util.logging.Logger.LOG;

/// Global registry of [DownloadInterceptor]s consulted by [FetchTask] for every HTTP download
/// performed by the launcher (game files, libraries, assets, mods, modpacks and manual downloads).
///
/// Plugin interceptors are tried in registration order; the launcher's built-in multi-threaded
/// downloader ([#getBuiltin()]) runs after them when no plugin took the transfer over.
/// Registration is identified by an owner id so the launcher can remove every hook of a plugin
/// when it is unloaded.
@NotNullByDefault
public final class DownloadHooks {

    /// A handle that removes one registration when closed.
    @FunctionalInterface
    public interface Handle extends AutoCloseable {
        /// Removes the registration.
        @Override
        void close();
    }

    /// One registered interceptor together with its owner.
    ///
    /// @param ownerId     the owner identifier, for example a plugin id
    /// @param interceptor the interceptor
    private record Entry(String ownerId, DownloadInterceptor interceptor) {
    }

    /// The registered interceptors in registration order.
    private static final CopyOnWriteArrayList<Entry> ENTRIES = new CopyOnWriteArrayList<>();

    /// The launcher's built-in interceptor (multi-threaded downloader), tried after [#ENTRIES].
    private static volatile @Nullable DownloadInterceptor builtin;

    /// Utility class.
    private DownloadHooks() {
    }

    /// Registers an interceptor.
    ///
    /// @param ownerId     the owner identifier used to remove the registration later
    /// @param interceptor the interceptor to invoke for each HTTP download
    /// @return a handle that removes the registration when closed
    public static Handle register(String ownerId, DownloadInterceptor interceptor) {
        Objects.requireNonNull(ownerId, "ownerId");
        Objects.requireNonNull(interceptor, "interceptor");
        Entry entry = new Entry(ownerId, interceptor);
        ENTRIES.add(entry);
        return () -> ENTRIES.remove(entry);
    }

    /// Removes every interceptor registered by `ownerId`.
    ///
    /// @param ownerId the owner identifier
    public static void removeAll(String ownerId) {
        Objects.requireNonNull(ownerId, "ownerId");
        ENTRIES.removeIf(entry -> entry.ownerId().equals(ownerId));
    }

    /// Removes all plugin-registered interceptors; the built-in interceptor is kept.
    public static void clear() {
        ENTRIES.clear();
    }

    /// Installs or removes the launcher's built-in interceptor.
    ///
    /// @param interceptor the built-in interceptor, or `null` to remove it
    public static void setBuiltin(@Nullable DownloadInterceptor interceptor) {
        builtin = interceptor;
    }

    /// Returns the launcher's built-in interceptor.
    ///
    /// @return the built-in interceptor, or `null` when none is installed
    public static @Nullable DownloadInterceptor getBuiltin() {
        return builtin;
    }

    /// Returns whether at least one interceptor (plugin or built-in) is registered.
    ///
    /// @return whether a download may be intercepted
    public static boolean hasInterceptors() {
        return !ENTRIES.isEmpty() || builtin != null;
    }

    /// Offers the transfer to the registered interceptors in registration order.
    ///
    /// An interceptor that throws is logged and skipped. If an interceptor wrote data into the
    /// sink and then failed, no further interceptor is tried and `false` is returned; the caller
    /// detects the partial output through [DownloadInterceptContext#hasWrittenData()] and falls
    /// back to its own downloader.
    ///
    /// @param context the transfer description and byte sink
    /// @return `true` if an interceptor completed the transfer, `false` otherwise
    public static boolean tryIntercept(DownloadInterceptContext context) {
        Objects.requireNonNull(context, "context");
        for (Entry entry : ENTRIES) {
            if (context.hasWrittenData()) {
                return false;
            }
            try {
                if (entry.interceptor().intercept(context)) {
                    return true;
                }
            } catch (Throwable e) {
                LOG.warning("Download interceptor '" + entry.ownerId() + "' failed for " + context.getUrl()
                        + ", falling back to the built-in downloader", e);
                if (context.hasWrittenData()) {
                    return false;
                }
            }
        }
        DownloadInterceptor builtinInterceptor = builtin;
        if (builtinInterceptor != null && !context.hasWrittenData()) {
            try {
                return builtinInterceptor.intercept(context);
            } catch (Throwable e) {
                LOG.warning("Built-in multi-threaded downloader failed for " + context.getUrl()
                        + ", falling back to the single-connection downloader", e);
            }
        }
        return false;
    }
}

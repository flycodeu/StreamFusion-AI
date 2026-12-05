package com.streamfusion.platform.media.preview;

import com.streamfusion.platform.common.exception.BusinessException;
import com.streamfusion.platform.common.exception.ErrorCode;
import com.streamfusion.platform.common.validation.DecimalInput;
import java.time.Clock;
import java.time.Instant;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * A viewer's idempotency key and its bounded result window. Access the index under the lease guard.
 */
final class PreviewCreateRequests {
    private static final int MAX_PENDING_REQUESTS = 4096;
    private final Map<Key, Entry> entries = new HashMap<>();

    static Key key(Long owner, PreviewModels.CreateLease input) {
        return new Key(owner, input.clientRequestId().toLowerCase(Locale.ROOT));
    }

    Entry find(Key key, PreviewModels.CreateLease input) {
        Entry entry = entries.get(key);
        if (entry != null && !samePayload(entry.input, input))
            throw BusinessException.error(ErrorCode.CONFLICT);
        return entry;
    }

    void requireCapacity() {
        if (entries.size() >= MAX_PENDING_REQUESTS)
            throw BusinessException.error(ErrorCode.RATE_LIMITED);
    }

    Entry add(Key key, PreviewModels.CreateLease input, PreviewLeaseService.Lease lease) {
        Entry entry = new Entry(input, lease.id, lease.expiresAt, lease.createDeadline);
        entries.put(key, entry);
        return entry;
    }

    void removeExpired(Clock clock, Set<String> retainedLeaseIds) {
        var now = clock.instant();
        entries.values()
                .removeIf(
                        entry ->
                                entry.result.isDone()
                                        && entry.expiresAt.isBefore(now)
                                        && !retainedLeaseIds.contains(entry.leaseId));
    }

    static long channelId(PreviewModels.CreateLease input) {
        if (input == null
                || input.clientRequestId() == null
                || !input.clientRequestId()
                        .matches(
                                "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")
                || input.videoCodecs() == null
                || input.videoCodecs().isEmpty()
                || input.videoCodecs().size() > 2
                || input.videoCodecs().stream()
                        .anyMatch(codec -> !"H264".equals(codec) && !"H265".equals(codec))
                || input.usage() != null && !Set.of("MAIN", "SUB").contains(input.usage()))
            throw BusinessException.error(ErrorCode.VALIDATION_ERROR);
        return DecimalInput.id(input.channelId(), "channelId");
    }

    private static boolean samePayload(
            PreviewModels.CreateLease first, PreviewModels.CreateLease second) {
        return first.channelId().equals(second.channelId())
                && java.util.Objects.equals(first.streamProfileId(), second.streamProfileId())
                && java.util.Objects.equals(first.usage(), second.usage())
                && first.videoCodecs().equals(second.videoCodecs());
    }

    record Key(Long owner, String requestId) {}

    static final class Entry {
        private final PreviewModels.CreateLease input;
        private final String leaseId;
        private final Instant expiresAt;
        private final PreviewDeadline deadline;
        private final CompletableFuture<PreviewModels.LeaseView> result = new CompletableFuture<>();

        private Entry(
                PreviewModels.CreateLease input,
                String leaseId,
                Instant expiresAt,
                PreviewDeadline deadline) {
            this.input = input;
            this.leaseId = leaseId;
            this.expiresAt = expiresAt;
            this.deadline = deadline;
        }

        PreviewModels.LeaseView await() {
            try {
                return result.isDone()
                        ? result.get()
                        : result.get(deadline.remaining().toNanos(), TimeUnit.NANOSECONDS);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new PreviewFailure("CANCELLED");
            } catch (ExecutionException ex) {
                if (ex.getCause() instanceof RuntimeException failure) throw failure;
                throw new PreviewFailure("PREVIEW_UNAVAILABLE");
            } catch (TimeoutException ex) {
                throw new PreviewFailure("PREVIEW_PENDING");
            }
        }

        void complete(PreviewModels.LeaseView view) {
            result.complete(view);
        }

        void fail(BusinessException failure) {
            result.completeExceptionally(failure);
        }
    }
}

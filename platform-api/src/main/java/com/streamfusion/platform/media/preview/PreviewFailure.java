package com.streamfusion.platform.media.preview;

import com.streamfusion.platform.media.preview.media.PreviewMediaGateway.Transcode;

/** Safe machine-readable reasons. No upstream exception message is forwarded to a client. */
public final class PreviewFailure extends RuntimeException {
    private final String reason;
    private final Transcode pendingTranscode;
    private final boolean zlmRejection;

    public PreviewFailure(String reason) {
        this(reason, null);
    }

    public PreviewFailure(String reason, Transcode pendingTranscode) {
        this(
                reason,
                pendingTranscode,
                "ZLM_REQUEST_FAILED".equals(reason)
                        || "STREAM_URI_AUTH_REJECTED".equals(reason)
                        || "SOURCE_CONNECTION_REFUSED".equals(reason));
    }

    private PreviewFailure(String reason, Transcode pendingTranscode, boolean zlmRejection) {
        super(reason, null, false, false);
        this.reason = reason;
        this.pendingTranscode = pendingTranscode;
        this.zlmRejection = zlmRejection;
    }

    public String reason() {
        return reason;
    }

    /** A valid negative reply from ZLM rules out late creation by this request. */
    public boolean isZlmRejection() {
        return zlmRejection;
    }

    /** A relay may explain the upstream error more precisely without changing the ZLM outcome. */
    public PreviewFailure withReason(String reason) {
        return new PreviewFailure(reason, pendingTranscode, zlmRejection);
    }

    public Transcode pendingTranscode() {
        return pendingTranscode;
    }
}

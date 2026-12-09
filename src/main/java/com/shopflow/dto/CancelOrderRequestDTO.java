package com.shopflow.dto;

import com.shopflow.entity.CancellationReason;

/**
 * Optional body of POST /orders/{id}/cancel: {@code {"reason": "OUT_OF_STOCK"}}.
 * <p>
 * The body, and the reason in it, may be left out; either means
 * {@link CancellationReason#DEFAULT}. A value that is not one of the CancellationReason names
 * fails JSON binding, which GlobalExceptionHandler's base class answers with a 400.
 */
public class CancelOrderRequestDTO {

    private CancellationReason reason;

    /** The reason given, or the default when none was. Never null. */
    public CancellationReason reasonOrDefault() {
        return reason != null ? reason : CancellationReason.DEFAULT;
    }

    public CancellationReason getReason() {
        return reason;
    }

    public void setReason(CancellationReason reason) {
        this.reason = reason;
    }
}

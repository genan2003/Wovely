package com.wovely.wovely.payload.response;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Date;
import java.util.List;

import com.wovely.wovely.models.EDisputeReason;
import com.wovely.wovely.models.EDisputeState;

/**
 * What order lists need to know (PLAN.md 9.2). {@code canOpen}, {@code openableFrom} and {@code reasons} (what can be
 * reported right now) are only filled for the buyer;
 * without a dispute the other fields are null.
 */
public record DisputeSummary(EDisputeState state, EDisputeReason reason, Date respondBy, BigDecimal refundAmount,
        Boolean canOpen, Instant openableFrom, List<EDisputeReason> reasons) {
}

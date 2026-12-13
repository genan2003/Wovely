package com.wovely.wovely.models;

import java.util.Date;
import java.util.List;

/** One message of a dispute. Never changed or removed: it is evidence (PLAN.md 9.2). */
public record DisputeMessage(String authorId, String authorRole, Date at, String text, List<DisputePhoto> photos) {

    public DisputeMessage {
        photos = photos == null ? List.of() : List.copyOf(photos);
    }
}

package com.wovely.common.observability;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.TraceFlags;
import io.opentelemetry.api.trace.TraceState;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.Scope;

/** PLAN.md 10.1 — the W3C trace context of a change is stored with its outbox event and restored when it is sent. */
class TraceContextTest {

    static final String TRACE = "4bf92f3577b34da6a3ce929d0e0e4736";
    static final String SPAN = "00f067aa0ba902b7";

    @Test
    void formatsTheCurrentSpan() {
        Span span = Span.wrap(SpanContext.create(TRACE, SPAN, TraceFlags.getSampled(), TraceState.getDefault()));
        try (Scope ignored = Context.root().with(span).makeCurrent()) {
            assertThat(TraceContext.currentTraceparent()).isEqualTo("00-" + TRACE + "-" + SPAN + "-01");
        }
    }

    @Test
    void nullOutsideASpan() {
        assertThat(TraceContext.currentTraceparent()).isNull();
    }

    @Test
    void parseRestoresTheRemoteParent() {
        SpanContext parent = Span.fromContext(TraceContext.parse("00-" + TRACE + "-" + SPAN + "-01")).getSpanContext();
        assertThat(parent.isValid()).isTrue();
        assertThat(parent.isRemote()).isTrue();
        assertThat(parent.getTraceId()).isEqualTo(TRACE);
        assertThat(parent.getSpanId()).isEqualTo(SPAN);
    }

    @Test
    void parseOfGarbageIsRoot() {
        for (String bad : new String[] { "x", "", "   ", null, "00-zz-yy-01" }) {
            assertThat(Span.fromContext(TraceContext.parse(bad)).getSpanContext().isValid()).as(String.valueOf(bad))
                    .isFalse();
        }
    }
}

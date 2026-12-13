package com.wovely.wovely.services;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;

/** Passes disputes the seller didn't answer in time to an admin (PLAN.md 9.2). */
@Component
public class DisputeDeadlineJob {

    private static final Logger log = LoggerFactory.getLogger(DisputeDeadlineJob.class);

    private final DisputeService disputes;

    public DisputeDeadlineJob(DisputeService disputes) {
        this.disputes = disputes;
    }

    @Scheduled(fixedDelayString = "${orders.timers.interval:PT5M}", initialDelayString = "${orders.timers.interval:PT5M}")
    @SchedulerLock(name = "disputes.escalate")
    public void run() {
        int passed = disputes.escalateOverdue();
        if (passed > 0) {
            log.info("{} dispute(s) passed to an admin: the seller didn't answer", passed);
        }
    }
}

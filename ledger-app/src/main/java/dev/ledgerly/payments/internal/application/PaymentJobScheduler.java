package dev.ledgerly.payments.internal.application;

import dev.ledgerly.shared.runtime.AppRole;
import dev.ledgerly.shared.runtime.RunsIn;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Runs the payment jobs on a schedule. Switched on by default; the integration tests switch it off with
 * {@code ledgerly.payments.jobs.enabled=false} and run the jobs themselves, so that a payment stays pending for as
 * long as a test needs.
 */
@RunsIn(AppRole.WORKER)
@ConditionalOnProperty(name = "ledgerly.payments.jobs.enabled", havingValue = "true", matchIfMissing = true)
@Component
class PaymentJobScheduler {

    private static final Logger log = LoggerFactory.getLogger(PaymentJobScheduler.class);

    private final PaymentJobs jobs;

    PaymentJobScheduler(PaymentJobs jobs) {
        this.jobs = jobs;
    }

    @Scheduled(fixedDelayString = "${ledgerly.payments.screening.interval:500ms}")
    void screenPending() {
        jobs.screenPending();
    }

    @Scheduled(fixedDelayString = "${ledgerly.payments.sweep.interval:5s}")
    void declineOverdue() {
        int declined = jobs.declineOverdue();
        if (declined > 0) {
            log.warn("Declined {} payments that were not decided before their deadline", declined);
        }
    }
}

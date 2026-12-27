package com.tomato.live.support;

import com.tomato.live.common.config.TomatoProperties;
import com.tomato.live.order.Order;
import com.tomato.live.order.OrderStatus;
import com.tomato.live.order.PaymentStatus;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;

/**
 * Deterministic delay reason classifier for operations dashboards and support replies.
 * Uses only real timestamps, order status, payment status, and dispatch offer counts.
 */
@Component
public class DelayClassifier {

    private final TomatoProperties properties;

    public DelayClassifier(TomatoProperties properties) {
        this.properties = properties;
    }

    public DelayClassification classify(Order order, int expiredOffers, String lastPaymentFailureReason, Instant now) {
        OrderStatus status = order.getStatus();

        if (status == OrderStatus.CANCELLED) {
            String reason = order.getCancellationReason() != null && !order.getCancellationReason().isBlank()
                    ? "Order was cancelled: " + order.getCancellationReason()
                    : "Order was cancelled (no specific cancellation reason recorded).";
            return new DelayClassification(DelayCategory.CANCELLED, reason);
        }

        if (status == OrderStatus.DELIVERED) {
            return new DelayClassification(DelayCategory.NO_DELAY, "Order has already been delivered.");
        }

        if (order.getPaymentStatus() == PaymentStatus.FAILED) {
            String reason = lastPaymentFailureReason != null && !lastPaymentFailureReason.isBlank()
                    ? "Payment failed: " + lastPaymentFailureReason
                    : "Payment failed; the restaurant cannot accept the order until payment succeeds.";
            return new DelayClassification(DelayCategory.PAYMENT_FAILED, reason);
        }

        if (status == OrderStatus.PLACED && order.getPaymentStatus() == PaymentStatus.PENDING) {
            return new DelayClassification(
                    DelayCategory.PAYMENT_PENDING,
                    "Waiting for payment confirmation before the restaurant can accept the order."
            );
        }

        int prepLimitMin = properties.getSupport().getRestaurantPrepDelayMinutes();
        if (status == OrderStatus.ACCEPTED && order.getAcceptedAt() != null) {
            long mins = Duration.between(order.getAcceptedAt(), now).toMinutes();
            if (mins >= prepLimitMin) {
                return new DelayClassification(
                        DelayCategory.RESTAURANT_PREP_DELAY,
                        "Restaurant preparation has taken " + mins + " minutes (threshold: " + prepLimitMin + " minutes)."
                );
            }
        }

        int dispatchLimitMin = properties.getSupport().getDispatchDelayMinutes();
        if (status == OrderStatus.READY && order.getAssignedRider() == null) {
            long mins = order.getReadyAt() != null ? Duration.between(order.getReadyAt(), now).toMinutes() : 0;
            if (mins >= dispatchLimitMin || expiredOffers > 0) {
                return new DelayClassification(
                        DelayCategory.DISPATCH_SEARCH_DELAY,
                        "Order has been ready for " + mins + " minutes without an assigned rider ("
                                + expiredOffers + " expired dispatch offer(s))."
                );
            }
        }

        int transitLimitMin = properties.getSupport().getTransitDelayMinutes();
        if (status == OrderStatus.PICKED_UP && order.getPickedUpAt() != null) {
            long mins = Duration.between(order.getPickedUpAt(), now).toMinutes();
            if (mins >= transitLimitMin) {
                return new DelayClassification(
                        DelayCategory.TRANSIT_DELAY,
                        "Order has been in transit for " + mins + " minutes (threshold: " + transitLimitMin + " minutes)."
                );
            }
        }

        return new DelayClassification(DelayCategory.NO_DELAY, "No delivery delay detected based on current timestamps.");
    }

    public record DelayClassification(DelayCategory category, String explanation) {
    }
}

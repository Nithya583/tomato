package com.tomato.live.admin;

import com.tomato.live.order.OrderStatus;
import com.tomato.live.rider.RiderStatus;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

public final class AdminDtos {

    private AdminDtos() {
    }

    public record SystemSummaryResponse(
            long totalUsers,
            long totalRestaurants,
            long totalRiders,
            long totalOrders,
            Map<OrderStatus, Long> ordersByStatus,
            Map<RiderStatus, Long> ridersByStatus
    ) {
    }

    public record AdminOrderSummary(
            UUID id,
            UUID customerId,
            UUID restaurantId,
            UUID assignedRiderId,
            OrderStatus status,
            String paymentStatus,
            long totalAmountCents,
            String currency,
            Instant createdAt
    ) {
    }

    public record AdminRiderSummary(
            UUID id,
            UUID userId,
            String name,
            RiderStatus status,
            int activeOrderCount,
            int maxCapacity,
            Double currentLat,
            Double currentLng,
            Instant lastLocationAt
    ) {
    }
}

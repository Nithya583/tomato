package com.tomato.live.order;

import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class OrderDtos {

    private OrderDtos() {
    }

    public record OrderItemDto(
            @NotBlank @Size(max = 255) String name,
            @Min(1) int quantity,
            @Min(0) long unitPriceCents
    ) {
    }

    public record CreateOrderRequest(
            @NotNull UUID restaurantId,
            @DecimalMin("-90.0") @DecimalMax("90.0") double deliveryLat,
            @DecimalMin("-180.0") @DecimalMax("180.0") double deliveryLng,
            @Size(max = 500) String deliveryAddress,
            @Valid List<OrderItemDto> items,
            @Min(0) Long totalAmountCents,
            @Size(min = 3, max = 8) String currency
    ) {
    }

    public record UpdateOrderStatusRequest(
            @NotNull OrderStatus status,
            @Size(max = 500) String reason
    ) {
    }

    public record OrderStatusHistoryResponse(
            OrderStatus fromStatus,
            OrderStatus toStatus,
            UUID changedByUserId,
            String reason,
            Instant createdAt
    ) {
        public static OrderStatusHistoryResponse from(OrderStatusHistory h) {
            return new OrderStatusHistoryResponse(
                    h.getFromStatus(),
                    h.getToStatus(),
                    h.getChangedBy() != null ? h.getChangedBy().getId() : null,
                    h.getReason(),
                    h.getCreatedAt()
            );
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record OrderResponse(
            UUID id,
            UUID customerId,
            UUID restaurantId,
            String restaurantName,
            UUID assignedRiderId,
            String idempotencyKey,
            OrderStatus status,
            PaymentStatus paymentStatus,
            double deliveryLat,
            double deliveryLng,
            String deliveryAddress,
            long totalAmountCents,
            String currency,
            String itemsJson,
            Integer etaSeconds,
            Instant acceptedAt,
            Instant readyAt,
            Instant pickedUpAt,
            Instant deliveredAt,
            Instant cancelledAt,
            String cancellationReason,
            Instant createdAt,
            Instant updatedAt,
            List<OrderStatusHistoryResponse> history
    ) {
        /** Same value as totalAmountCents, under the name the test hook expects. */
        @com.fasterxml.jackson.annotation.JsonProperty("total")
        public long total() {
            return totalAmountCents;
        }

        public static OrderResponse from(Order order, List<OrderStatusHistoryResponse> history) {
            return new OrderResponse(
                    order.getId(),
                    order.getCustomer().getId(),
                    order.getRestaurant().getId(),
                    order.getRestaurant().getName(),
                    order.getAssignedRider() != null ? order.getAssignedRider().getId() : null,
                    order.getIdempotencyKey(),
                    order.getStatus(),
                    order.getPaymentStatus(),
                    order.getDeliveryLat(),
                    order.getDeliveryLng(),
                    order.getDeliveryAddress(),
                    order.getTotalAmountCents(),
                    order.getCurrency(),
                    order.getItemsJson(),
                    order.getEtaSeconds(),
                    order.getAcceptedAt(),
                    order.getReadyAt(),
                    order.getPickedUpAt(),
                    order.getDeliveredAt(),
                    order.getCancelledAt(),
                    order.getCancellationReason(),
                    order.getCreatedAt(),
                    order.getUpdatedAt(),
                    history
            );
        }
    }

    public record CreateOrderResult(OrderResponse order, boolean replayed) {
    }
}

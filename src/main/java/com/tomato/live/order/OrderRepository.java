package com.tomato.live.order;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface OrderRepository extends JpaRepository<Order, UUID> {

    Optional<Order> findByIdempotencyKey(String idempotencyKey);

    /**
     * Always acquire row locks in strict order (Order -> DispatchOffer -> Rider)
     * inside transactions to eliminate deadlocks and prevent double assignment.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT o FROM Order o WHERE o.id = :id")
    Optional<Order> findByIdForUpdate(@Param("id") UUID id);

    @Query("""
            SELECT o FROM Order o
             WHERE o.status = com.tomato.live.order.OrderStatus.READY
               AND o.assignedRider IS NULL
             ORDER BY o.readyAt ASC
            """)
    List<Order> findReadyUnassignedOrders();

    List<Order> findByCustomerIdOrderByCreatedAtDesc(UUID customerId);

    List<Order> findByAssignedRiderIdAndStatusIn(UUID riderId, List<OrderStatus> statuses);

    /** Saves the ETA without bumping the order version, so tracking never clashes with real updates. */
    @org.springframework.data.jpa.repository.Modifying
    @Query("UPDATE Order o SET o.etaSeconds = :etaSeconds WHERE o.id = :orderId")
    int updateEtaSeconds(@Param("orderId") UUID orderId, @Param("etaSeconds") Integer etaSeconds);

    long countByStatus(OrderStatus status);
}

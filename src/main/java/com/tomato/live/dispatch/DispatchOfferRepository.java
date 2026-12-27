package com.tomato.live.dispatch;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface DispatchOfferRepository extends JpaRepository<DispatchOffer, UUID> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT d FROM DispatchOffer d WHERE d.id = :id")
    Optional<DispatchOffer> findByIdForUpdate(@Param("id") UUID id);

    Optional<DispatchOffer> findFirstByOrderIdAndStatus(UUID orderId, OfferStatus status);

    List<DispatchOffer> findByRiderIdOrderByOfferedAtDesc(UUID riderId);

    List<DispatchOffer> findByRiderIdAndStatusOrderByExpiresAtAsc(UUID riderId, OfferStatus status);

    List<DispatchOffer> findByOrderIdOrderByOfferedAtDesc(UUID orderId);

    @Query("""
            SELECT d FROM DispatchOffer d
             WHERE d.status = com.tomato.live.dispatch.OfferStatus.PENDING
               AND d.expiresAt <= :now
             ORDER BY d.expiresAt ASC
            """)
    List<DispatchOffer> findExpiredPendingOffers(@Param("now") Instant now);

    @Query("""
            SELECT d.rider.id FROM DispatchOffer d
             WHERE d.order.id = :orderId
               AND d.attemptNumber = :attemptNumber
               AND d.status IN (com.tomato.live.dispatch.OfferStatus.EXPIRED, com.tomato.live.dispatch.OfferStatus.REJECTED, com.tomato.live.dispatch.OfferStatus.SUPERSEDED)
            """)
    List<UUID> findExcludedRiderIdsForOrderRound(@Param("orderId") UUID orderId, @Param("attemptNumber") int attemptNumber);

    @Query("SELECT COALESCE(MAX(d.attemptNumber), 0) FROM DispatchOffer d WHERE d.order.id = :orderId")
    int findMaxAttemptNumber(@Param("orderId") UUID orderId);

    long countByOrderIdAndStatus(UUID orderId, OfferStatus status);
}

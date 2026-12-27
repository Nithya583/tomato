package com.tomato.live.rider;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface RiderRepository extends JpaRepository<Rider, UUID> {

    Optional<Rider> findByUserId(UUID userId);

    /**
     * Pessimistic row lock (SELECT ... FOR UPDATE) used during offer acceptance
     * so two concurrent accept requests can never exceed max_capacity.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT r FROM Rider r WHERE r.id = :id")
    Optional<Rider> findByIdForUpdate(@Param("id") UUID id);

    /**
     * Conditional atomic increment as an additional safety net for capacity enforcement.
     * Returns 1 if capacity was reserved, 0 if the rider was already at max_capacity.
     */
    @Modifying
    @Query("""
            UPDATE Rider r
               SET r.activeOrderCount = r.activeOrderCount + 1,
                   r.status = CASE WHEN r.activeOrderCount + 1 >= r.maxCapacity THEN com.tomato.live.rider.RiderStatus.BUSY ELSE r.status END,
                   r.updatedAt = :now
             WHERE r.id = :riderId
               AND r.activeOrderCount < r.maxCapacity
            """)
    int incrementActiveOrderCountIfAvailable(@Param("riderId") UUID riderId, @Param("now") Instant now);

    /**
     * Atomically releases one capacity slot when an order is delivered or cancelled.
     */
    @Modifying
    @Query("""
            UPDATE Rider r
               SET r.activeOrderCount = CASE WHEN r.activeOrderCount > 0 THEN r.activeOrderCount - 1 ELSE 0 END,
                   r.status = CASE WHEN r.status = com.tomato.live.rider.RiderStatus.BUSY AND r.activeOrderCount - 1 < r.maxCapacity THEN com.tomato.live.rider.RiderStatus.ONLINE ELSE r.status END,
                   r.updatedAt = :now
             WHERE r.id = :riderId
            """)
    int decrementActiveOrderCount(@Param("riderId") UUID riderId, @Param("now") Instant now);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
            UPDATE Rider r
               SET r.currentLat = :lat,
                   r.currentLng = :lng,
                   r.lastLocationAt = :now,
                   r.updatedAt = :now,
                   r.status = CASE WHEN r.activeOrderCount >= r.maxCapacity THEN com.tomato.live.rider.RiderStatus.BUSY ELSE com.tomato.live.rider.RiderStatus.ONLINE END
             WHERE r.id = :riderId
            """)
    int updateLocationOnly(@Param("riderId") UUID riderId, @Param("lat") Double lat,
                           @Param("lng") Double lng, @Param("now") Instant now);

    @Query("""
            SELECT r FROM Rider r
             WHERE r.status IN (com.tomato.live.rider.RiderStatus.ONLINE, com.tomato.live.rider.RiderStatus.BUSY)
               AND r.lastLocationAt < :cutoff
            """)
    List<Rider> findStaleRiders(@Param("cutoff") Instant cutoff);

    long countByStatus(RiderStatus status);
}

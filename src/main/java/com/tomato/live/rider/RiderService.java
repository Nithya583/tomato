package com.tomato.live.rider;

import com.tomato.live.auth.AuthenticatedUser;
import com.tomato.live.common.config.TomatoProperties;
import com.tomato.live.common.exception.ForbiddenException;
import com.tomato.live.common.exception.ResourceNotFoundException;
import com.tomato.live.dispatch.DispatchOffer;
import com.tomato.live.dispatch.DispatchOfferRepository;
import com.tomato.live.dispatch.OfferStatus;
import com.tomato.live.rider.RiderDtos.LocationUpdateResponse;
import com.tomato.live.rider.RiderDtos.RiderOfferResponse;
import com.tomato.live.rider.RiderDtos.RiderProfileResponse;
import com.tomato.live.rider.RiderDtos.UpdateLocationRequest;
import com.tomato.live.user.Role;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

@Service
public class RiderService {

    private static final Logger log = LoggerFactory.getLogger(RiderService.class);

    private final RiderRepository riderRepository;
    private final DispatchOfferRepository dispatchOfferRepository;
    private final Optional<RiderGeoStore> riderGeoStore;
    private final TomatoProperties properties;
    private final ApplicationEventPublisher eventPublisher;

    public RiderService(
            RiderRepository riderRepository,
            DispatchOfferRepository dispatchOfferRepository,
            Optional<RiderGeoStore> riderGeoStore,
            TomatoProperties properties,
            ApplicationEventPublisher eventPublisher
    ) {
        this.riderRepository = riderRepository;
        this.dispatchOfferRepository = dispatchOfferRepository;
        this.riderGeoStore = riderGeoStore;
        this.properties = properties;
        this.eventPublisher = eventPublisher;
        if (riderGeoStore.isEmpty()) {
            log.warn("RiderGeoStore bean is disabled (test mode). Redis GEO indexing is inactive.");
        }
    }

    @Transactional
    public LocationUpdateResponse updateLocation(UUID riderId, UpdateLocationRequest request, AuthenticatedUser actor) {
        Rider rider = riderRepository.findById(riderId)
                .orElseThrow(() -> new ResourceNotFoundException("RIDER_NOT_FOUND", "Rider not found: " + riderId));

        ensureRiderAccess(rider, actor);

        Instant now = Instant.now();
        // Update only the location columns, so a ping never overwrites the order count
        // or collides with an offer being accepted at the same moment.
        riderRepository.updateLocationOnly(riderId, request.lat(), request.lng(), now);
        rider = riderRepository.findById(riderId)
                .orElseThrow(() -> new ResourceNotFoundException("RIDER_NOT_FOUND", "Rider not found: " + riderId));

        boolean indexedInGeo = false;
        if (riderGeoStore.isPresent()) {
            riderGeoStore.get().recordLocation(riderId, request.lat(), request.lng(), now);
            indexedInGeo = true;
        }

        // Notify live tracking listeners AFTER_COMMIT (Step 8).
        eventPublisher.publishEvent(new RiderLocationUpdatedEvent(riderId, request.lat(), request.lng(), now));

        return new LocationUpdateResponse(
                rider.getId(),
                rider.getStatus(),
                request.lat(),
                request.lng(),
                rider.getActiveOrderCount(),
                rider.getMaxCapacity(),
                now,
                indexedInGeo
        );
    }

    @Transactional(readOnly = true)
    public RiderProfileResponse getProfile(UUID riderId, AuthenticatedUser actor) {
        Rider rider = riderRepository.findById(riderId)
                .orElseThrow(() -> new ResourceNotFoundException("RIDER_NOT_FOUND", "Rider not found: " + riderId));
        ensureRiderAccess(rider, actor);
        return RiderProfileResponse.from(rider);
    }

    @Transactional(readOnly = true)
    public List<RiderOfferResponse> getOffers(UUID riderId, OfferStatus statusFilter, AuthenticatedUser actor) {
        Rider rider = riderRepository.findById(riderId)
                .orElseThrow(() -> new ResourceNotFoundException("RIDER_NOT_FOUND", "Rider not found: " + riderId));
        ensureRiderAccess(rider, actor);

        List<DispatchOffer> offers = (statusFilter != null)
                ? dispatchOfferRepository.findByRiderIdAndStatusOrderByExpiresAtAsc(riderId, statusFilter)
                : dispatchOfferRepository.findByRiderIdOrderByOfferedAtDesc(riderId);

        return offers.stream().map(RiderOfferResponse::from).toList();
    }

    /**
     * Queries Redis GEO for nearest candidates, then verifies eligibility
     * (ONLINE, fresh heartbeat <= 60s, activeOrderCount < maxCapacity, not excluded)
     * against PostgreSQL while preserving nearest-first distance order.
     */
    @Transactional(readOnly = true)
    public List<NearbyRider> findNearestEligibleRiders(
            double lat,
            double lng,
            double radiusKm,
            int maxResults,
            Set<UUID> excludedRiderIds
    ) {
        if (riderGeoStore.isEmpty()) {
            return List.of();
        }
        // Widen the search when the closest riders are all busy or already tried.
        for (int searchLimit = Math.max(maxResults * 3, 25); ; searchLimit *= 4) {
            List<NearbyRider> geoCandidates = riderGeoStore.get().findNearestRiders(lat, lng, radiusKm, searchLimit);
            List<NearbyRider> eligible = filterEligible(geoCandidates, maxResults, excludedRiderIds);
            if (!eligible.isEmpty() || geoCandidates.size() < searchLimit || searchLimit >= 1600) {
                return eligible;
            }
        }
    }

    private List<NearbyRider> filterEligible(
            List<NearbyRider> geoCandidates,
            int maxResults,
            Set<UUID> excludedRiderIds
    ) {
        if (geoCandidates.isEmpty()) {
            return List.of();
        }

        List<UUID> candidateIds = geoCandidates.stream()
                .map(NearbyRider::riderId)
                .filter(id -> excludedRiderIds == null || !excludedRiderIds.contains(id))
                .toList();
        if (candidateIds.isEmpty()) {
            return List.of();
        }

        Map<UUID, Rider> riderMap = new HashMap<>();
        for (Rider r : riderRepository.findAllById(candidateIds)) {
            riderMap.put(r.getId(), r);
        }

        Instant staleCutoff = Instant.now().minusSeconds(properties.getRider().getStaleAfterSeconds());
        List<NearbyRider> eligible = new ArrayList<>();
        for (NearbyRider candidate : geoCandidates) {
            if (excludedRiderIds != null && excludedRiderIds.contains(candidate.riderId())) {
                continue;
            }
            Rider r = riderMap.get(candidate.riderId());
            if (r == null) {
                continue;
            }
            boolean isFresh = r.getLastLocationAt() != null && !r.getLastLocationAt().isBefore(staleCutoff);
            boolean hasCapacity = r.hasAvailableCapacity();
            boolean isOnline = r.getStatus() == RiderStatus.ONLINE;
            if (isOnline && isFresh && hasCapacity) {
                eligible.add(candidate);
                if (eligible.size() >= maxResults) {
                    break;
                }
            }
        }
        return eligible;
    }

    /**
     * Automatically marks riders OFFLINE when they have not sent a location update
     * within {@code tomato.rider.stale-after-seconds} (default 60s), and removes
     * them from Redis GEO so they cannot receive new dispatch offers.
     */
    @Scheduled(fixedDelayString = "${tomato.rider.offline-sweep-ms:5000}")
    @Transactional
    public int markStaleRidersOffline() {
        Instant cutoff = Instant.now().minusSeconds(properties.getRider().getStaleAfterSeconds());
        Set<UUID> staleIds = new HashSet<>();

        // Check Redis last_seen ZSET (fast O(log N + K))
        riderGeoStore.ifPresent(store -> staleIds.addAll(store.findStaleRiderIds(cutoff)));

        // Safety net: also check DB for any riders marked ONLINE/BUSY whose heartbeat expired
        List<Rider> staleDbRiders = riderRepository.findStaleRiders(cutoff);
        for (Rider rider : staleDbRiders) {
            staleIds.add(rider.getId());
        }

        if (staleIds.isEmpty()) {
            return 0;
        }

        int transitioned = 0;
        for (Rider rider : riderRepository.findAllById(staleIds)) {
            if (rider.getStatus() != RiderStatus.OFFLINE
                    && (rider.getLastLocationAt() == null || rider.getLastLocationAt().isBefore(cutoff))) {
                rider.setStatus(RiderStatus.OFFLINE);
                riderRepository.save(rider);
                transitioned++;
            }
        }

        riderGeoStore.ifPresent(store -> {
            for (UUID staleId : staleIds) {
                store.removeRider(staleId);
            }
        });

        if (transitioned > 0) {
            log.info("Marked {} stale rider(s) OFFLINE (no location update for >{}s)",
                    transitioned, properties.getRider().getStaleAfterSeconds());
        }
        return transitioned;
    }

    private void ensureRiderAccess(Rider rider, AuthenticatedUser actor) {
        if (actor.role() == Role.ADMIN) {
            return;
        }
        if (!rider.getUser().getId().equals(actor.userId())) {
            throw new ForbiddenException("FORBIDDEN", "You can only access or update your own rider profile");
        }
    }
}

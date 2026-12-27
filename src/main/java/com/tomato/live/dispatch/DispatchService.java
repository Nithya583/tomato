package com.tomato.live.dispatch;

import com.tomato.live.auth.AuthenticatedUser;
import com.tomato.live.common.config.TomatoProperties;
import com.tomato.live.common.exception.ConflictException;
import com.tomato.live.common.exception.ForbiddenException;
import com.tomato.live.common.exception.GoneException;
import com.tomato.live.common.exception.ResourceNotFoundException;
import com.tomato.live.dispatch.DispatchDtos.AcceptOfferResponse;
import com.tomato.live.dispatch.DispatchDtos.DispatchOutcome;
import com.tomato.live.dispatch.DispatchDtos.DispatchResult;
import com.tomato.live.order.Order;
import com.tomato.live.order.OrderRepository;
import com.tomato.live.order.OrderStatus;
import com.tomato.live.rider.NearbyRider;
import com.tomato.live.rider.Rider;
import com.tomato.live.rider.RiderRepository;
import com.tomato.live.rider.RiderService;
import com.tomato.live.user.Role;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Concurrency-safe order dispatch and offer acceptance engine.
 *
 * CRITICAL LOCK ORDERING (always acquired in this exact sequence to prevent deadlocks):
 *   1. Order (SELECT ... FOR UPDATE)
 *   2. DispatchOffer (SELECT ... FOR UPDATE)
 *   3. Rider (SELECT ... FOR UPDATE)
 */
@Service
public class DispatchService {

    private static final Logger log = LoggerFactory.getLogger(DispatchService.class);

    private final OrderRepository orderRepository;
    private final DispatchOfferRepository offerRepository;
    private final RiderRepository riderRepository;
    private final RiderService riderService;
    private final Optional<DispatchQueueStore> queueStore;
    private final TomatoProperties properties;
    private final ApplicationEventPublisher eventPublisher;
    private final TransactionTemplate transactionTemplate;
    private final EntityManager entityManager;

    public DispatchService(
            OrderRepository orderRepository,
            DispatchOfferRepository offerRepository,
            RiderRepository riderRepository,
            RiderService riderService,
            Optional<DispatchQueueStore> queueStore,
            TomatoProperties properties,
            ApplicationEventPublisher eventPublisher,
            TransactionTemplate transactionTemplate,
            EntityManager entityManager
    ) {
        this.orderRepository = orderRepository;
        this.offerRepository = offerRepository;
        this.riderRepository = riderRepository;
        this.riderService = riderService;
        this.queueStore = queueStore;
        this.properties = properties;
        this.eventPublisher = eventPublisher;
        this.transactionTemplate = transactionTemplate;
        this.entityManager = entityManager;
    }

    /**
     * Attempts to create one 30-second offer for the nearest available rider.
     * Safe for multiple concurrent workers to call for the same order simultaneously.
     */
    public DispatchResult dispatchOrder(UUID orderId, int requestedAttempt) {
        try {
            return transactionTemplate.execute(status -> dispatchOrderTx(orderId, requestedAttempt));
        } catch (DataIntegrityViolationException ex) {
            // Backstop: partial unique index uq_dispatch_offers_one_pending_per_order blocked a race.
            log.info("Prevented duplicate concurrent offer creation for order {}", orderId);
            return new DispatchResult(DispatchOutcome.OFFER_ALREADY_PENDING, null, null);
        }
    }

    private DispatchResult dispatchOrderTx(UUID orderId, int requestedAttempt) {
        // 1. Lock Order row FIRST
        Order order = orderRepository.findByIdForUpdate(orderId).orElse(null);
        if (order == null || order.getStatus() != OrderStatus.READY || order.getAssignedRider() != null) {
            return new DispatchResult(DispatchOutcome.ALREADY_ASSIGNED_OR_INACTIVE, null, null);
        }

        Instant now = Instant.now();

        // 2. Check for an existing PENDING offer on this order
        Optional<DispatchOffer> pendingOpt = offerRepository.findFirstByOrderIdAndStatus(orderId, OfferStatus.PENDING);
        if (pendingOpt.isPresent()) {
            DispatchOffer existing = pendingOpt.get();
            if (!existing.isExpiredAt(now)) {
                return new DispatchResult(DispatchOutcome.OFFER_ALREADY_PENDING, existing.getId(), existing.getRider().getId());
            }
            // Expired — transition before selecting next rider
            existing.setStatus(OfferStatus.EXPIRED);
            existing.setRespondedAt(now);
            offerRepository.saveAndFlush(existing);
            queueStore.ifPresent(store -> store.removeOfferExpiry(existing.getId()));
        }

        int attemptNumber = Math.max(requestedAttempt, Math.max(1, offerRepository.findMaxAttemptNumber(orderId)));
        if (attemptNumber > properties.getDispatch().getMaxOfferRounds()) {
            log.warn("Order {} reached max dispatch rounds ({})", orderId, properties.getDispatch().getMaxOfferRounds());
            return new DispatchResult(DispatchOutcome.MAX_ROUNDS_REACHED, null, null);
        }

        // A pending offer holds one slot, so one rider is not offered more orders than they can take.
        Set<UUID> fullyBooked = new HashSet<>(offerRepository.findFullyBookedRiderIds());
        Set<UUID> excluded = new HashSet<>(offerRepository.findExcludedRiderIdsForOrderRound(orderId, attemptNumber));
        boolean someAlreadyTried = !excluded.isEmpty();
        excluded.addAll(fullyBooked);
        double restLat = order.getRestaurant().getLat();
        double restLng = order.getRestaurant().getLng();
        double radiusKm = properties.getDispatch().getSearchRadiusKm();

        List<NearbyRider> candidates = riderService.findNearestEligibleRiders(restLat, restLng, radiusKm, 1, excluded);
        // Everyone nearby was already tried in this round: start the next round.
        if (candidates.isEmpty() && someAlreadyTried && attemptNumber < properties.getDispatch().getMaxOfferRounds()) {
            attemptNumber++;
            candidates = riderService.findNearestEligibleRiders(restLat, restLng, radiusKm, 1, fullyBooked);
        }
        if (candidates.isEmpty()) {
            // If riders in this round were exhausted and we have rounds left, leave ready for next round.
            log.info("No eligible rider currently found for order {} (attempt={}, excluded={})",
                    orderId, attemptNumber, excluded.size());
            return new DispatchResult(DispatchOutcome.NO_ELIGIBLE_RIDER, null, null);
        }

        NearbyRider chosen = candidates.get(0);
        Rider rider = riderRepository.findById(chosen.riderId()).orElse(null);
        if (rider == null || !rider.hasAvailableCapacity()) {
            return new DispatchResult(DispatchOutcome.NO_ELIGIBLE_RIDER, null, null);
        }

        Instant expiresAt = now.plusSeconds(properties.getDispatch().getOfferTtlSeconds());
        DispatchOffer offer = offerRepository.saveAndFlush(new DispatchOffer(
                order,
                rider,
                chosen.distanceMeters(),
                attemptNumber,
                now,
                expiresAt
        ));

        queueStore.ifPresent(store -> store.scheduleOfferExpiry(offer.getId(), expiresAt));
        log.info("Created dispatch offer {} for order {} -> rider {} (dist={}m, attempt={}, expiresAt={})",
                offer.getId(), orderId, rider.getId(), chosen.distanceMeters(), attemptNumber, expiresAt);

        return new DispatchResult(DispatchOutcome.OFFER_CREATED, offer.getId(), rider.getId());
    }

    /**
     * Atomically accepts a dispatch offer with strict locking (Order -> Offer -> Rider).
     *
     * Handles late acceptance cleanly: if the server clock has passed expiresAt,
     * the EXPIRED transition and re-enqueue COMMIT before returning 410 Gone.
     */
    public AcceptOfferResponse acceptOffer(UUID riderId, UUID offerId, AuthenticatedUser actor) {
        // Peek orderId outside lock so we can always acquire Order lock FIRST (prevents deadlocks).
        UUID orderId = offerRepository.findById(offerId)
                .map(o -> o.getOrder().getId())
                .orElseThrow(() -> new ResourceNotFoundException("OFFER_NOT_FOUND", "Dispatch offer not found: " + offerId));

        Instant now = Instant.now();
        AcceptOutcome outcome;
        try {
            outcome = transactionTemplate.execute(status -> acceptOfferTx(orderId, riderId, offerId, actor, now));
        } catch (DataIntegrityViolationException ex) {
            // Backstop: partial unique index uq_dispatch_offers_one_accepted_per_order blocked double accept.
            throw new ConflictException("ORDER_ALREADY_ASSIGNED", "Order has already been assigned to another rider");
        }

        if (outcome.expiredNow()) {
            // Committed EXPIRED state; enqueue next dispatch attempt asynchronously.
            queueStore.ifPresent(store -> store.removeOfferExpiry(offerId));
            queueStore.ifPresent(store -> store.enqueue(new DispatchJob(orderId, outcome.attemptNumber(), now)));
            throw new GoneException("OFFER_EXPIRED", "Dispatch offer has expired and is being reassigned");
        }

        queueStore.ifPresent(store -> store.removeOfferExpiry(offerId));
        return outcome.response();
    }

    private AcceptOutcome acceptOfferTx(UUID orderId, UUID riderId, UUID offerId, AuthenticatedUser actor, Instant now) {
        // 1. Lock Order FIRST
        Order order = orderRepository.findByIdForUpdate(orderId)
                .orElseThrow(() -> new ResourceNotFoundException("ORDER_NOT_FOUND", "Order not found: " + orderId));

        // 2. Lock Offer SECOND
        DispatchOffer offer = offerRepository.findByIdForUpdate(offerId)
                .orElseThrow(() -> new ResourceNotFoundException("OFFER_NOT_FOUND", "Dispatch offer not found: " + offerId));

        if (!offer.getRider().getId().equals(riderId)) {
            throw new ForbiddenException("FORBIDDEN", "Offer does not belong to rider " + riderId);
        }

        // Verify caller is this rider (or ADMIN)
        Rider ownerRider = offer.getRider();
        if (actor.role() != Role.ADMIN && !ownerRider.getUser().getId().equals(actor.userId())) {
            throw new ForbiddenException("FORBIDDEN", "You can only accept your own dispatch offers");
        }

        // Reject non-PENDING offers immediately
        if (offer.getStatus() == OfferStatus.EXPIRED) {
            throw new GoneException("OFFER_EXPIRED", "Dispatch offer has already expired");
        }
        if (offer.getStatus() == OfferStatus.ACCEPTED) {
            throw new ConflictException("OFFER_ALREADY_ACCEPTED", "Dispatch offer has already been accepted");
        }
        if (offer.getStatus() != OfferStatus.PENDING) {
            throw new ConflictException("OFFER_NOT_ACTIVE", "Dispatch offer is no longer active: " + offer.getStatus());
        }

        // Server-clock late-acceptance guard: commit EXPIRED transition instead of rolling it back!
        if (offer.isExpiredAt(now)) {
            offer.setStatus(OfferStatus.EXPIRED);
            offer.setRespondedAt(now);
            offerRepository.saveAndFlush(offer);
            log.info("Late accept rejected for expired offer {} on order {} by rider {}", offerId, orderId, riderId);
            return new AcceptOutcome(null, true, offer.getAttemptNumber());
        }

        // Guard against already-assigned or non-READY order
        if (order.getAssignedRider() != null) {
            throw new ConflictException("ORDER_ALREADY_ASSIGNED", "Order has already been assigned to another rider");
        }
        if (order.getStatus() != OrderStatus.READY) {
            throw new ConflictException("ORDER_NOT_READY", "Order is no longer READY for dispatch (status: " + order.getStatus() + ")");
        }

        // 3. Lock Rider THIRD and refresh from DB so Hibernate L1 cache never returns a stale version
        //    if offer.getRider() was already accessed earlier in this transaction.
        Rider rider = riderRepository.findByIdForUpdate(riderId)
                .orElseThrow(() -> new ResourceNotFoundException("RIDER_NOT_FOUND", "Rider not found: " + riderId));
        entityManager.refresh(rider, LockModeType.PESSIMISTIC_WRITE);

        if (!rider.hasAvailableCapacity()) {
            throw new ConflictException(
                    "RIDER_CAPACITY_EXCEEDED",
                    "Rider is already at maximum capacity (" + rider.getMaxCapacity() + ")"
            );
        }

        rider.incrementActiveOrders();
        riderRepository.saveAndFlush(rider);

        offer.setStatus(OfferStatus.ACCEPTED);
        offer.setRespondedAt(now);
        offerRepository.saveAndFlush(offer);

        order.setAssignedRider(rider);
        orderRepository.saveAndFlush(order);

        eventPublisher.publishEvent(new OrderAssignedEvent(orderId, riderId, now));
        log.info("Rider {} accepted offer {} for order {} (load={}/{})",
                riderId, offerId, orderId, rider.getActiveOrderCount(), rider.getMaxCapacity());

        return new AcceptOutcome(new AcceptOfferResponse(
                offer.getId(),
                order.getId(),
                rider.getId(),
                offer.getStatus(),
                order.getStatus(),
                rider.getActiveOrderCount(),
                rider.getMaxCapacity(),
                now
        ), false, offer.getAttemptNumber());
    }

    /**
     * Marks all overdue PENDING offers as EXPIRED and re-enqueues their orders
     * for the next nearest eligible rider.
     */
    public int expireDueOffers() {
        Instant now = Instant.now();
        Set<UUID> dueOfferIds = new HashSet<>();
        queueStore.ifPresent(store -> dueOfferIds.addAll(store.findDueOfferExpirations(now)));

        // DB safety net in case Redis restarted or missed an expiry entry
        for (DispatchOffer expired : offerRepository.findExpiredPendingOffers(now)) {
            dueOfferIds.add(expired.getId());
        }

        int expiredCount = 0;
        for (UUID offerId : dueOfferIds) {
            DispatchJob nextJob = expireSingleOffer(offerId, now);
            queueStore.ifPresent(store -> store.removeOfferExpiry(offerId));
            if (nextJob != null) {
                expiredCount++;
                queueStore.ifPresent(store -> store.enqueue(nextJob));
            }
        }
        return expiredCount;
    }

    private DispatchJob expireSingleOffer(UUID offerId, Instant now) {
        UUID orderId = offerRepository.findById(offerId)
                .map(o -> o.getOrder().getId())
                .orElse(null);
        if (orderId == null) {
            return null;
        }
        return transactionTemplate.execute(status -> {
            Order order = orderRepository.findByIdForUpdate(orderId).orElse(null);
            DispatchOffer offer = offerRepository.findByIdForUpdate(offerId).orElse(null);
            if (offer == null || offer.getStatus() != OfferStatus.PENDING || !offer.isExpiredAt(now)) {
                return null;
            }
            offer.setStatus(OfferStatus.EXPIRED);
            offer.setRespondedAt(now);
            offerRepository.saveAndFlush(offer);

            log.info("Expired dispatch offer {} on order {} (rider={}); scheduling reassignment",
                    offerId, orderId, offer.getRider().getId());

            if (order != null && order.getStatus() == OrderStatus.READY && order.getAssignedRider() == null) {
                return new DispatchJob(orderId, offer.getAttemptNumber(), now);
            }
            return null;
        });
    }

    /**
     * Safety net ensuring READY unassigned orders without an active pending offer
     * are re-enqueued (e.g. if all riders were busy earlier or Redis restarted).
     */
    public int reconcileUnassignedReadyOrders() {
        if (queueStore.isEmpty()) {
            return 0;
        }
        Instant now = Instant.now();
        int enqueued = 0;
        for (Order order : orderRepository.findReadyUnassignedOrders()) {
            Optional<DispatchOffer> pending = offerRepository.findFirstByOrderIdAndStatus(order.getId(), OfferStatus.PENDING);
            if (pending.isPresent() && !pending.get().isExpiredAt(now)) {
                continue;
            }
            int currentMax = offerRepository.findMaxAttemptNumber(order.getId());
            int nextAttempt = currentMax == 0 ? 1 : currentMax;
            if (nextAttempt <= properties.getDispatch().getMaxOfferRounds()) {
                queueStore.get().enqueue(new DispatchJob(order.getId(), nextAttempt, now));
                enqueued++;
            }
        }
        return enqueued;
    }

    private record AcceptOutcome(AcceptOfferResponse response, boolean expiredNow, int attemptNumber) {
    }
}

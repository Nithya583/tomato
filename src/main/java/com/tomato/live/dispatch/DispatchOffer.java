package com.tomato.live.dispatch;

import com.tomato.live.order.Order;
import com.tomato.live.rider.Rider;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import jakarta.persistence.Version;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(
        name = "dispatch_offers",
        uniqueConstraints = @UniqueConstraint(
                name = "uq_dispatch_offer_order_rider_attempt",
                columnNames = {"order_id", "rider_id", "attempt_number"}
        )
)
public class DispatchOffer {

    @Id
    @Column(nullable = false, updatable = false)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "order_id", nullable = false)
    private Order order;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "rider_id", nullable = false)
    private Rider rider;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private OfferStatus status = OfferStatus.PENDING;

    @Column(name = "distance_meters", nullable = false)
    private double distanceMeters;

    @Column(name = "attempt_number", nullable = false)
    private int attemptNumber = 1;

    @Column(name = "offered_at", nullable = false, updatable = false)
    private Instant offeredAt;

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    @Column(name = "responded_at")
    private Instant respondedAt;

    @Version
    @Column(nullable = false)
    private long version;

    protected DispatchOffer() {
    }

    public DispatchOffer(Order order, Rider rider, double distanceMeters, int attemptNumber, Instant offeredAt, Instant expiresAt) {
        this.id = UUID.randomUUID();
        this.order = order;
        this.rider = rider;
        this.status = OfferStatus.PENDING;
        this.distanceMeters = distanceMeters;
        this.attemptNumber = attemptNumber;
        this.offeredAt = offeredAt;
        this.expiresAt = expiresAt;
    }

    @PrePersist
    void onCreate() {
        if (this.id == null) {
            this.id = UUID.randomUUID();
        }
        if (this.offeredAt == null) {
            this.offeredAt = Instant.now();
        }
    }

    public boolean isExpiredAt(Instant now) {
        return !now.isBefore(this.expiresAt);
    }

    public UUID getId() { return id; }
    public Order getOrder() { return order; }
    public Rider getRider() { return rider; }
    public OfferStatus getStatus() { return status; }
    public void setStatus(OfferStatus status) { this.status = status; }
    public double getDistanceMeters() { return distanceMeters; }
    public int getAttemptNumber() { return attemptNumber; }
    public Instant getOfferedAt() { return offeredAt; }
    public Instant getExpiresAt() { return expiresAt; }
    public Instant getRespondedAt() { return respondedAt; }
    public void setRespondedAt(Instant respondedAt) { this.respondedAt = respondedAt; }
    public long getVersion() { return version; }
}

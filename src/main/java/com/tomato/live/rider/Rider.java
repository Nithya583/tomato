package com.tomato.live.rider;

import com.tomato.live.user.User;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.OneToOne;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import java.time.Instant;
import java.util.UUID;

@Entity
@org.hibernate.annotations.DynamicUpdate
@Table(name = "riders")
public class Rider {

    @Id
    @Column(nullable = false, updatable = false)
    private UUID id;

    @OneToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", nullable = false, unique = true)
    private User user;

    @Column(nullable = false)
    private String name;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private RiderStatus status = RiderStatus.OFFLINE;

    @Column(name = "max_capacity", nullable = false)
    private int maxCapacity = 2;

    @Column(name = "active_order_count", nullable = false)
    private int activeOrderCount = 0;

    @Column(name = "current_lat")
    private Double currentLat;

    @Column(name = "current_lng")
    private Double currentLng;

    @Column(name = "last_location_at")
    private Instant lastLocationAt;

    @Version
    @Column(nullable = false)
    private long version;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected Rider() {
    }

    public Rider(UUID id, User user, String name, int maxCapacity) {
        this.id = id != null ? id : UUID.randomUUID();
        this.user = user;
        this.name = name;
        this.maxCapacity = maxCapacity;
        this.activeOrderCount = 0;
        this.status = RiderStatus.OFFLINE;
    }

    @PrePersist
    void onCreate() {
        if (this.id == null) {
            this.id = UUID.randomUUID();
        }
        Instant now = Instant.now();
        this.createdAt = now;
        this.updatedAt = now;
    }

    @PreUpdate
    void onUpdate() {
        this.updatedAt = Instant.now();
    }

    public boolean hasAvailableCapacity() {
        return this.activeOrderCount < this.maxCapacity;
    }

    public void updateLocation(double lat, double lng, Instant timestamp) {
        this.currentLat = lat;
        this.currentLng = lng;
        this.lastLocationAt = timestamp;
        this.status = (this.activeOrderCount >= this.maxCapacity) ? RiderStatus.BUSY : RiderStatus.ONLINE;
    }

    public void incrementActiveOrders() {
        if (this.activeOrderCount >= this.maxCapacity) {
            throw new IllegalStateException("Rider capacity exceeded for rider " + this.id);
        }
        this.activeOrderCount += 1;
        if (this.status != RiderStatus.OFFLINE && this.activeOrderCount >= this.maxCapacity) {
            this.status = RiderStatus.BUSY;
        }
    }

    public void decrementActiveOrders() {
        if (this.activeOrderCount > 0) {
            this.activeOrderCount -= 1;
        }
        if (this.status == RiderStatus.BUSY && this.activeOrderCount < this.maxCapacity) {
            this.status = RiderStatus.ONLINE;
        }
    }

    public UUID getId() { return id; }
    public User getUser() { return user; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public RiderStatus getStatus() { return status; }
    public void setStatus(RiderStatus status) { this.status = status; }
    public int getMaxCapacity() { return maxCapacity; }
    public void setMaxCapacity(int maxCapacity) { this.maxCapacity = maxCapacity; }
    public int getActiveOrderCount() { return activeOrderCount; }
    public Double getCurrentLat() { return currentLat; }
    public Double getCurrentLng() { return currentLng; }
    public Instant getLastLocationAt() { return lastLocationAt; }
    public long getVersion() { return version; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
}

package com.tomato.live.support;

import com.tomato.live.order.Order;
import com.tomato.live.user.User;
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

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "support_interactions")
public class SupportInteraction {

    @Id
    @Column(nullable = false, updatable = false)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "order_id")
    private Order order;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", nullable = false)
    private User user;

    @Column(nullable = false, columnDefinition = "TEXT")
    private String question;

    @Column(nullable = false, columnDefinition = "TEXT")
    private String answer;

    @Enumerated(EnumType.STRING)
    @Column(name = "delay_category", nullable = false, length = 64)
    private DelayCategory delayCategory;

    @Column(name = "ground_truth_snapshot", nullable = false, columnDefinition = "TEXT")
    private String groundTruthSnapshot;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected SupportInteraction() {
    }

    public SupportInteraction(
            Order order,
            User user,
            String question,
            String answer,
            DelayCategory delayCategory,
            String groundTruthSnapshot
    ) {
        this.id = UUID.randomUUID();
        this.order = order;
        this.user = user;
        this.question = question;
        this.answer = answer;
        this.delayCategory = delayCategory;
        this.groundTruthSnapshot = groundTruthSnapshot;
    }

    @PrePersist
    void onCreate() {
        if (this.id == null) {
            this.id = UUID.randomUUID();
        }
        this.createdAt = Instant.now();
    }

    public UUID getId() { return id; }
    public Order getOrder() { return order; }
    public User getUser() { return user; }
    public String getQuestion() { return question; }
    public String getAnswer() { return answer; }
    public DelayCategory getDelayCategory() { return delayCategory; }
    public String getGroundTruthSnapshot() { return groundTruthSnapshot; }
    public Instant getCreatedAt() { return createdAt; }
}

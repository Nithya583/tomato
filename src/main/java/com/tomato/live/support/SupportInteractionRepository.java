package com.tomato.live.support;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface SupportInteractionRepository extends JpaRepository<SupportInteraction, UUID> {
    List<SupportInteraction> findByOrderIdOrderByCreatedAtDesc(UUID orderId);
}

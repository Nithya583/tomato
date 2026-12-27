package com.tomato.live.payment;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface PaymentRepository extends JpaRepository<Payment, UUID> {
    List<Payment> findByOrderIdOrderByCreatedAtDesc(UUID orderId);
    Optional<Payment> findTopByOrderIdOrderByCreatedAtDesc(UUID orderId);
    Optional<Payment> findByProviderPaymentId(String providerPaymentId);
}

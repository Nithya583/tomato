package com.tomato.live.admin;

import com.tomato.live.admin.AdminDtos.AdminOrderSummary;
import com.tomato.live.admin.AdminDtos.AdminRiderSummary;
import com.tomato.live.admin.AdminDtos.SystemSummaryResponse;
import com.tomato.live.order.OrderRepository;
import com.tomato.live.order.OrderStatus;
import com.tomato.live.restaurant.RestaurantRepository;
import com.tomato.live.rider.RiderRepository;
import com.tomato.live.rider.RiderStatus;
import com.tomato.live.user.UserDtos.UserResponse;
import com.tomato.live.user.UserRepository;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/admin")
@PreAuthorize("hasRole('ADMIN')")
@Tag(name = "Admin", description = "Operations dashboard and diagnostics (ADMIN only)")
public class AdminController {

    private final UserRepository userRepository;
    private final RestaurantRepository restaurantRepository;
    private final RiderRepository riderRepository;
    private final OrderRepository orderRepository;

    public AdminController(
            UserRepository userRepository,
            RestaurantRepository restaurantRepository,
            RiderRepository riderRepository,
            OrderRepository orderRepository
    ) {
        this.userRepository = userRepository;
        this.restaurantRepository = restaurantRepository;
        this.riderRepository = riderRepository;
        this.orderRepository = orderRepository;
    }

    @GetMapping("/summary")
    @Transactional(readOnly = true)
    @Operation(summary = "High-level operational counts by order and rider status")
    public ResponseEntity<SystemSummaryResponse> summary() {
        Map<OrderStatus, Long> ordersByStatus = new EnumMap<>(OrderStatus.class);
        for (OrderStatus status : OrderStatus.values()) {
            ordersByStatus.put(status, orderRepository.countByStatus(status));
        }

        Map<RiderStatus, Long> ridersByStatus = new EnumMap<>(RiderStatus.class);
        for (RiderStatus status : RiderStatus.values()) {
            ridersByStatus.put(status, riderRepository.countByStatus(status));
        }

        return ResponseEntity.ok(new SystemSummaryResponse(
                userRepository.count(),
                restaurantRepository.count(),
                riderRepository.count(),
                orderRepository.count(),
                ordersByStatus,
                ridersByStatus
        ));
    }

    @GetMapping("/orders")
    @Transactional(readOnly = true)
    @Operation(summary = "List all orders for operational monitoring")
    public ResponseEntity<List<AdminOrderSummary>> listOrders() {
        List<AdminOrderSummary> orders = orderRepository.findAll().stream()
                .map(o -> new AdminOrderSummary(
                        o.getId(),
                        o.getCustomer().getId(),
                        o.getRestaurant().getId(),
                        o.getAssignedRider() != null ? o.getAssignedRider().getId() : null,
                        o.getStatus(),
                        o.getPaymentStatus().name(),
                        o.getTotalAmountCents(),
                        o.getCurrency(),
                        o.getCreatedAt()
                ))
                .toList();
        return ResponseEntity.ok(orders);
    }

    @GetMapping("/riders")
    @Transactional(readOnly = true)
    @Operation(summary = "List all riders and their current capacity usage")
    public ResponseEntity<List<AdminRiderSummary>> listRiders() {
        List<AdminRiderSummary> riders = riderRepository.findAll().stream()
                .map(r -> new AdminRiderSummary(
                        r.getId(),
                        r.getUser().getId(),
                        r.getName(),
                        r.getStatus(),
                        r.getActiveOrderCount(),
                        r.getMaxCapacity(),
                        r.getCurrentLat(),
                        r.getCurrentLng(),
                        r.getLastLocationAt()
                ))
                .toList();
        return ResponseEntity.ok(riders);
    }

    @GetMapping("/users")
    @Transactional(readOnly = true)
    @Operation(summary = "List all users")
    public ResponseEntity<List<UserResponse>> listUsers() {
        return ResponseEntity.ok(userRepository.findAll().stream().map(UserResponse::from).toList());
    }
}

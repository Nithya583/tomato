package com.tomato.live.restaurant;

import com.tomato.live.auth.SecurityUtils;
import com.tomato.live.restaurant.RestaurantDtos.CreateRestaurantRequest;
import com.tomato.live.restaurant.RestaurantDtos.RestaurantResponse;
import com.tomato.live.restaurant.RestaurantDtos.UpdateRestaurantRequest;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/restaurants")
@Tag(name = "Restaurants", description = "Restaurant onboarding and management")
public class RestaurantController {

    private final RestaurantService restaurantService;

    public RestaurantController(RestaurantService restaurantService) {
        this.restaurantService = restaurantService;
    }

    @PostMapping
    @Operation(summary = "Create a restaurant (RESTAURANT or ADMIN)")
    public ResponseEntity<RestaurantResponse> create(@Valid @RequestBody CreateRestaurantRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(restaurantService.create(request, SecurityUtils.currentUser()));
    }

    @GetMapping
    @Operation(summary = "List all restaurants")
    public ResponseEntity<List<RestaurantResponse>> list() {
        return ResponseEntity.ok(restaurantService.listAll());
    }

    @GetMapping("/{id}")
    @Operation(summary = "Get a restaurant by ID")
    public ResponseEntity<RestaurantResponse> getById(@PathVariable UUID id) {
        return ResponseEntity.ok(restaurantService.getById(id));
    }

    @PatchMapping("/{id}")
    @Operation(summary = "Update restaurant details or open/closed status (owner or ADMIN)")
    public ResponseEntity<RestaurantResponse> update(
            @PathVariable UUID id,
            @Valid @RequestBody UpdateRestaurantRequest request
    ) {
        return ResponseEntity.ok(restaurantService.update(id, request, SecurityUtils.currentUser()));
    }
}

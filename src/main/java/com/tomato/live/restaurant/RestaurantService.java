package com.tomato.live.restaurant;

import com.tomato.live.auth.AuthenticatedUser;
import com.tomato.live.common.exception.ForbiddenException;
import com.tomato.live.common.exception.ResourceNotFoundException;
import com.tomato.live.restaurant.RestaurantDtos.CreateRestaurantRequest;
import com.tomato.live.restaurant.RestaurantDtos.RestaurantResponse;
import com.tomato.live.restaurant.RestaurantDtos.UpdateRestaurantRequest;
import com.tomato.live.user.Role;
import com.tomato.live.user.User;
import com.tomato.live.user.UserRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

@Service
public class RestaurantService {

    private final RestaurantRepository restaurantRepository;
    private final UserRepository userRepository;

    public RestaurantService(RestaurantRepository restaurantRepository, UserRepository userRepository) {
        this.restaurantRepository = restaurantRepository;
        this.userRepository = userRepository;
    }

    @Transactional
    public RestaurantResponse create(CreateRestaurantRequest request, AuthenticatedUser actor) {
        if (actor.role() != Role.RESTAURANT && actor.role() != Role.ADMIN) {
            throw new ForbiddenException("FORBIDDEN", "Only RESTAURANT or ADMIN users can create restaurants");
        }
        User owner = userRepository.findById(actor.userId())
                .orElseThrow(() -> new ResourceNotFoundException("USER_NOT_FOUND", "Owner user not found"));
        Restaurant restaurant = restaurantRepository.save(new Restaurant(
                null,
                owner,
                request.name().trim(),
                request.address(),
                request.lat(),
                request.lng()
        ));
        return RestaurantResponse.from(restaurant);
    }

    @Transactional(readOnly = true)
    public List<RestaurantResponse> listAll() {
        return restaurantRepository.findAll().stream()
                .map(RestaurantResponse::from)
                .toList();
    }

    @Transactional(readOnly = true)
    public RestaurantResponse getById(UUID id) {
        Restaurant restaurant = restaurantRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("RESTAURANT_NOT_FOUND", "Restaurant not found: " + id));
        return RestaurantResponse.from(restaurant);
    }

    @Transactional
    public RestaurantResponse update(UUID id, UpdateRestaurantRequest request, AuthenticatedUser actor) {
        Restaurant restaurant = restaurantRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("RESTAURANT_NOT_FOUND", "Restaurant not found: " + id));

        boolean isOwner = restaurant.getOwner().getId().equals(actor.userId());
        if (actor.role() != Role.ADMIN && !isOwner) {
            throw new ForbiddenException("FORBIDDEN", "Only the restaurant owner or ADMIN can update this restaurant");
        }

        if (request.name() != null && !request.name().isBlank()) {
            restaurant.setName(request.name().trim());
        }
        if (request.address() != null) {
            restaurant.setAddress(request.address());
        }
        if (request.lat() != null) {
            restaurant.setLat(request.lat());
        }
        if (request.lng() != null) {
            restaurant.setLng(request.lng());
        }
        if (request.open() != null) {
            restaurant.setOpen(request.open());
        }
        return RestaurantResponse.from(restaurant);
    }
}

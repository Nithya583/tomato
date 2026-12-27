package com.tomato.live.eval;

import com.tomato.live.auth.JwtService;
import com.tomato.live.eval.EvalDtos.CustomerActor;
import com.tomato.live.eval.EvalDtos.EvalActorsRequest;
import com.tomato.live.eval.EvalDtos.EvalActorsResponse;
import com.tomato.live.eval.EvalDtos.RestaurantActor;
import com.tomato.live.eval.EvalDtos.RiderActor;
import com.tomato.live.restaurant.Restaurant;
import com.tomato.live.restaurant.RestaurantRepository;
import com.tomato.live.rider.Rider;
import com.tomato.live.rider.RiderGeoSync;
import com.tomato.live.rider.RiderRepository;
import com.tomato.live.user.Role;
import com.tomato.live.user.User;
import com.tomato.live.user.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Dynamically creates real database actors and signed JWTs for evaluation runs.
 * No IDs or tokens are hardcoded; every call persists fresh actors clustered
 * around the requested {@code near} coordinates.
 */
@Service
@ConditionalOnProperty(name = "tomato.eval.enabled", havingValue = "true")
public class EvalActorsService {

    private static final Logger log = LoggerFactory.getLogger(EvalActorsService.class);

    private final UserRepository userRepository;
    private final RestaurantRepository restaurantRepository;
    private final RiderRepository riderRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    private final Optional<RiderGeoSync> riderGeoSync;

    public EvalActorsService(
            UserRepository userRepository,
            RestaurantRepository restaurantRepository,
            RiderRepository riderRepository,
            PasswordEncoder passwordEncoder,
            JwtService jwtService,
            Optional<RiderGeoSync> riderGeoSync
    ) {
        this.userRepository = userRepository;
        this.restaurantRepository = restaurantRepository;
        this.riderRepository = riderRepository;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
        this.riderGeoSync = riderGeoSync;
    }

    @Transactional
    public EvalActorsResponse createActors(EvalActorsRequest request) {
        String batchId = UUID.randomUUID().toString().substring(0, 8);
        String encodedRandomPassword = passwordEncoder.encode(UUID.randomUUID().toString());
        Instant now = Instant.now();

        double baseLat = request.near().lat();
        double baseLng = request.near().lng();

        List<RiderActor> riders = new ArrayList<>(request.riders());
        for (int i = 0; i < request.riders(); i++) {
            double lat = offsetCoord(baseLat, i, 0.0012);
            double lng = offsetCoord(baseLng, i + 3, 0.0012);

            User user = userRepository.save(new User(
                    null,
                    "eval-rider-" + batchId + "-" + i + "@tomato.local",
                    encodedRandomPassword,
                    "Eval Rider " + i,
                    Role.RIDER
            ));
            Rider rider = new Rider(null, user, user.getFullName(), request.riderCapacity());
            rider.updateLocation(lat, lng, now);
            rider = riderRepository.save(rider);

            final UUID riderId = rider.getId();
            riderGeoSync.ifPresent(sync -> sync.recordLocation(riderId, lat, lng, now));

            String token = jwtService.generateToken(user);
            riders.add(new RiderActor(rider.getId(), user.getId(), token, lat, lng, rider.getMaxCapacity()));
        }

        List<RestaurantActor> restaurants = new ArrayList<>(request.restaurants());
        for (int i = 0; i < request.restaurants(); i++) {
            double lat = offsetCoord(baseLat, i + 1, 0.0015);
            double lng = offsetCoord(baseLng, i + 5, 0.0015);

            User owner = userRepository.save(new User(
                    null,
                    "eval-restaurant-" + batchId + "-" + i + "@tomato.local",
                    encodedRandomPassword,
                    "Eval Restaurant Owner " + i,
                    Role.RESTAURANT
            ));
            Restaurant restaurant = restaurantRepository.save(new Restaurant(
                    null,
                    owner,
                    "Eval Kitchen " + i,
                    "Near " + baseLat + ", " + baseLng,
                    lat,
                    lng
            ));
            String token = jwtService.generateToken(owner);
            restaurants.add(new RestaurantActor(restaurant.getId(), owner.getId(), token, lat, lng));
        }

        List<CustomerActor> customers = new ArrayList<>(request.customers());
        for (int i = 0; i < request.customers(); i++) {
            User customer = userRepository.save(new User(
                    null,
                    "eval-customer-" + batchId + "-" + i + "@tomato.local",
                    encodedRandomPassword,
                    "Eval Customer " + i,
                    Role.CUSTOMER
            ));
            String token = jwtService.generateToken(customer);
            customers.add(new CustomerActor(customer.getId(), token));
        }

        log.info("Provisioned eval batch {}: {} riders (cap={}), {} restaurants, {} customers",
                batchId, riders.size(), request.riderCapacity(), restaurants.size(), customers.size());

        return new EvalActorsResponse(riders, restaurants, customers);
    }

    /**
     * Deterministic small ring offset around {@code base} so actors are close
     * enough for dispatch testing without stacking on identical coordinates.
     */
    private double offsetCoord(double base, int index, double step) {
        double angle = index * 1.1;
        double ring = 1 + (index % 5);
        double offset = Math.sin(angle) * step * ring;
        return Math.round((base + offset) * 1_000_000.0) / 1_000_000.0;
    }
}

package com.tomato.live.evaluation;

import com.tomato.live.auth.TokenService;
import com.tomato.live.evaluation.EvaluationActorsResponse.Actor;
import com.tomato.live.evaluation.EvaluationActorsResponse.RiderActor;
import com.tomato.live.location.RiderLocationService;
import com.tomato.live.restaurant.Restaurant;
import com.tomato.live.rider.Rider;
import com.tomato.live.user.Role;
import com.tomato.live.user.User;
import jakarta.persistence.EntityManager;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataAccessException;
import org.springframework.data.geo.Point;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.*;
import java.util.concurrent.ThreadLocalRandom;

@Slf4j
@Service
@ConditionalOnProperty(name = "tomato.evaluation.enabled", havingValue = "true")
public class EvaluationService {
    private final EntityManager db;
    private final TokenService tokens;
    private final RiderLocationService locations;
    private final String inaccessibleHash;
    private final int maxRiders;
    private final int maxRestaurants;
    private final int maxCustomers;

    public EvaluationService(EntityManager db, TokenService tokens, RiderLocationService locations,
                             PasswordEncoder passwords,
                             @Value("${tomato.evaluation.max-riders}") int maxRiders,
                             @Value("${tomato.evaluation.max-restaurants}") int maxRestaurants,
                             @Value("${tomato.evaluation.max-customers}") int maxCustomers) {
        this.db = db;
        this.tokens = tokens;
        this.locations = locations;
        this.maxRiders = maxRiders;
        this.maxRestaurants = maxRestaurants;
        this.maxCustomers = maxCustomers;
        // Discard the random credential immediately. Synthetic actors receive only JWTs.
        this.inaccessibleHash = passwords.encode(UUID.randomUUID().toString());
    }

    @Transactional
    public EvaluationActorsResponse create(EvaluationActorsRequest request) {
        if (request.riders() > maxRiders || request.restaurants() > maxRestaurants
                || request.customers() > maxCustomers || (request.riders() > 0
                && request.near().lat().abs().compareTo(BigDecimal.valueOf(RiderLocationService.MAX_LATITUDE)) > 0)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }

        var riders = new ArrayList<RiderActor>();
        var restaurants = new ArrayList<Actor>();
        var customers = new ArrayList<Actor>();
        Map<UUID, Point> positions = new HashMap<>();

        for (int i = 1; i <= request.riders(); i++) {
            User user = createUser(Role.RIDER, "Rider " + i);
            db.persist(new Rider(user, request.riderCapacity()));
            // Stay inside the outermost GEO cell even at the exact latitude limit.
            positions.put(user.getId(), nearby(request.near(), RiderLocationService.MAX_LATITUDE - 0.000002));
            riders.add(new RiderActor(user.getId(), tokens.issue(user), request.riderCapacity()));
        }
        for (int i = 1; i <= request.restaurants(); i++) {
            User user = createUser(Role.RESTAURANT, "Restaurant " + i);
            Point point = nearby(request.near(), 90);
            db.persist(new Restaurant(user, user.getName(), coordinate(point.getY()), coordinate(point.getX())));
            restaurants.add(new Actor(user.getId(), tokens.issue(user)));
        }
        for (int i = 1; i <= request.customers(); i++) {
            User user = createUser(Role.CUSTOMER, "Customer " + i);
            customers.add(new Actor(user.getId(), tokens.issue(user)));
        }
        db.flush();
        if (!positions.isEmpty()) initializeLocations(positions);
        return new EvaluationActorsResponse(riders, restaurants, customers);
    }

    private User createUser(Role role, String name) {
        User user = new User(name, UUID.randomUUID() + "@eval.invalid", inaccessibleHash, role);
        db.persist(user);
        return user;
    }

    private void initializeLocations(Map<UUID, Point> positions) {
        // Register before pipelining because a failed pipeline may have executed some commands.
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if (status != STATUS_ROLLED_BACK) return;
                try {
                    locations.remove(positions.keySet());
                } catch (DataAccessException ex) {
                    log.warn("Redis cleanup failed for {} rolled-back riders. Heartbeats expire in 60 seconds.",
                            positions.size());
                }
            }
        });
        try {
            locations.update(positions);
        } catch (DataAccessException ex) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Location store unavailable", ex);
        }
    }

    private static BigDecimal coordinate(double degrees) {
        return BigDecimal.valueOf(degrees).setScale(6, RoundingMode.HALF_UP);
    }

    // Sample a disk on the local tangent plane. Leave room for GEO and SQL rounding.
    private static Point nearby(EvaluationActorsRequest.Near center, double latitudeLimit) {
        var random = ThreadLocalRandom.current();
        double radius = 498 * Math.sqrt(random.nextDouble());
        double angle = random.nextDouble(2 * Math.PI);
        double degrees = Math.toDegrees(radius / 6_371_000);
        double latitude = center.lat().doubleValue();
        double lat = Math.clamp(latitude + degrees * Math.cos(angle), -latitudeLimit, latitudeLimit);
        // Limit east/west displacement near the poles, where longitude lines converge.
        double scale = Math.max(0.01, Math.cos(Math.toRadians(latitude)));
        double lng = center.lng().doubleValue() + degrees * Math.sin(angle) / scale;
        return new Point((lng + 540) % 360 - 180, lat);
    }
}

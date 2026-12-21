package com.tomato.live;

import com.tomato.live.restaurant.Restaurant;
import com.tomato.live.restaurant.RestaurantRepository;
import com.tomato.live.rider.Rider;
import com.tomato.live.rider.RiderRepository;
import com.tomato.live.user.Role;
import com.tomato.live.user.User;
import com.tomato.live.user.UserRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@Import(TestcontainersConfiguration.class)
@Transactional
class ProfileRepositoryTests {
    @Autowired UserRepository users;
    @Autowired RiderRepository riders;
    @Autowired RestaurantRepository restaurants;
    @Autowired EntityManager entityManager;
    @Autowired ObjectMapper mapper;

    @Test
    void emailLookupAndJsonExcludeSensitiveData() {
        User user = users.saveAndFlush(new User("Sam", "sam@example.test", "hash-marker", Role.CUSTOMER));
        assertTrue(users.existsByEmail(user.getEmail()));
        assertFalse(users.existsByEmail("missing@example.test"));
        String json = mapper.writeValueAsString(user);
        assertTrue(json.contains(user.getEmail()));
        assertFalse(json.contains("passwordHash"));
        assertFalse(json.contains("hash-marker"));
    }

    @Test
    void locksRiderAndEnforcesCapacityBounds() {
        User user = users.save(new User("Lee", "lee@example.test", "unused", Role.RIDER));
        riders.saveAndFlush(new Rider(user, 1));
        entityManager.clear();

        Rider rider = riders.findForUpdateById(user.getId()).orElseThrow();
        assertEquals(LockModeType.PESSIMISTIC_WRITE, entityManager.getLockMode(rider));
        rider.assignOrder();
        assertFalse(rider.hasCapacity());
        assertThrows(IllegalStateException.class, rider::assignOrder);
        entityManager.flush();
        entityManager.clear();

        Rider reloaded = riders.findById(user.getId()).orElseThrow();
        assertEquals(1, reloaded.getActiveOrders());
        reloaded.releaseOrder();
        assertTrue(reloaded.hasCapacity());
        assertThrows(IllegalStateException.class, reloaded::releaseOrder);
    }

    @Test
    void riderSharesUserIdAndStartsWithNoOrders() {
        User user = users.save(new User("Ria", "ria@example.test", "unused", Role.RIDER));
        riders.saveAndFlush(new Rider(user, 2));
        entityManager.clear();

        Rider rider = riders.findById(user.getId()).orElseThrow();
        User account = users.findByEmail(user.getEmail()).orElseThrow();
        assertEquals(account.getId(), rider.getUser().getId());
        assertEquals(Role.RIDER, account.getRole());
        assertTrue(account.isActive());
        assertEquals(2, rider.getCapacity());
        assertEquals(0, rider.getActiveOrders());
    }

    @Test
    void restaurantSharesUserIdAndPreservesCoordinates() {
        User user = users.save(new User("Owner", "owner@example.test", "unused", Role.RESTAURANT));
        BigDecimal latitude = new BigDecimal("12.971600");
        BigDecimal longitude = new BigDecimal("77.594600");
        restaurants.saveAndFlush(new Restaurant(user, "Cafe", latitude, longitude));
        entityManager.clear();

        Restaurant restaurant = restaurants.findById(user.getId()).orElseThrow();
        assertEquals(user.getId(), restaurant.getUser().getId());
        assertEquals("Cafe", restaurant.getName());
        assertEquals(latitude, restaurant.getLatitude());
        assertEquals(longitude, restaurant.getLongitude());
    }

    @Test
    void rejectsInvalidRiderProfiles() {
        User customer = new User("Customer", "customer@example.test", "unused", Role.CUSTOMER);
        User rider = new User("Rider", "rider@example.test", "unused", Role.RIDER);
        assertThrows(IllegalArgumentException.class, () -> new Rider(customer, 2));
        assertThrows(IllegalArgumentException.class, () -> new Rider(rider, 0));
    }
}

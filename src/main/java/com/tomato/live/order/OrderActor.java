package com.tomato.live.order;

import com.tomato.live.user.Role;
import org.springframework.security.oauth2.jwt.Jwt;

import java.util.UUID;

public record OrderActor(UUID id, Role role) {
    public static OrderActor from(Jwt jwt) {
        return new OrderActor(UUID.fromString(jwt.getSubject()), Role.valueOf(jwt.getClaimAsString("role")));
    }

    boolean canRead(Order order) {
        return switch (role) {
            case CUSTOMER -> id.equals(order.getCustomerId());
            case RESTAURANT -> id.equals(order.getRestaurantId());
            case RIDER -> id.equals(order.getRiderId());
            case ADMIN -> true;
        };
    }
}

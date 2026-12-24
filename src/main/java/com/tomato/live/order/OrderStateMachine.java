package com.tomato.live.order;

import com.tomato.live.user.Role;
import org.springframework.web.server.ResponseStatusException;

import static com.tomato.live.order.OrderStatus.*;
import static org.springframework.http.HttpStatus.FORBIDDEN;
import static org.springframework.http.HttpStatus.CONFLICT;

final class OrderStateMachine {
    private OrderStateMachine() {}

    static void check(Order order, OrderActor actor, OrderStatus target) {
        if (!actor.canRead(order)) throw new ResponseStatusException(FORBIDDEN);
        var current = order.getStatus();
        boolean legal = switch (current) {
            case PLACED -> target == ACCEPTED || target == CANCELLED;
            case ACCEPTED -> target == READY || target == CANCELLED;
            case READY -> target == PICKED_UP;
            case PICKED_UP -> target == DELIVERED;
            case DELIVERED, CANCELLED -> false;
        };
        if (!legal) throw new ResponseStatusException(CONFLICT, "Illegal order transition");

        boolean allowed = switch (target) {
            case ACCEPTED, READY -> actor.role() == Role.RESTAURANT;
            case PICKED_UP, DELIVERED -> actor.role() == Role.RIDER;
            case CANCELLED -> actor.role() == Role.RESTAURANT
                    || (current == PLACED && actor.role() == Role.CUSTOMER)
                    || (current == ACCEPTED && actor.role() == Role.ADMIN);
            default -> false;
        };
        if (!allowed) throw new ResponseStatusException(FORBIDDEN);
        if (target == ACCEPTED && order.getPaymentStatus() != PaymentStatus.PAID) {
            throw new ResponseStatusException(CONFLICT, "Payment must succeed before order acceptance");
        }
    }
}

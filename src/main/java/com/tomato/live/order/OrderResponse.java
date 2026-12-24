package com.tomato.live.order;

import java.math.BigDecimal;
import java.util.UUID;

public record OrderResponse(UUID id, OrderStatus status, BigDecimal total) {
    public static OrderResponse of(Order order) {
        return new OrderResponse(order.getId(), order.getStatus(), order.getTotal());
    }
}

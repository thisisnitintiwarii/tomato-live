package com.tomato.live.order;

import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.UpdateTimestamp;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

@Entity(name = "DeliveryOrder")
@Table(name = "orders")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Order {
    @Id private UUID id;
    private UUID customerId;
    private UUID restaurantId;
    private UUID riderId;
    @Enumerated(EnumType.STRING) private OrderStatus status;
    @Enumerated(EnumType.STRING) private PaymentStatus paymentStatus;
    @Column(precision = 12, scale = 2) private BigDecimal total;
    @Column(precision = 9, scale = 6) private BigDecimal deliveryLatitude;
    @Column(precision = 9, scale = 6) private BigDecimal deliveryLongitude;
    private String idempotencyKey;
    private String requestHash;
    private Instant createdAt;
    @UpdateTimestamp private Instant updatedAt;
    private Instant nextDispatchAt;

    void transition(OrderStatus target) {
        status = target;
        if (target == OrderStatus.READY) nextDispatchAt = Instant.EPOCH;
    }

    public void confirmPayment() {
        if (status != OrderStatus.PLACED || paymentStatus != PaymentStatus.PENDING) {
            throw new IllegalStateException("Order cannot receive payment");
        }
        paymentStatus = PaymentStatus.PAID;
    }

    public boolean awaitsRider() {
        return status == OrderStatus.READY && riderId == null;
    }

    public void assign(UUID rider) {
        if (!awaitsRider()) throw new IllegalStateException("Order unavailable");
        riderId = rider;
        nextDispatchAt = null;
    }

    public void retryAt(Instant time) {
        nextDispatchAt = time;
    }
}

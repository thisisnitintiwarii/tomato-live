package com.tomato.live.rider;

import com.tomato.live.user.Role;
import com.tomato.live.user.User;
import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.CreationTimestamp;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "riders")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Rider {
    @Id
    private UUID id;

    @MapsId
    @OneToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "id")
    private User user;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(nullable = false)
    private int capacity;

    @Column(name = "active_orders", nullable = false)
    private int activeOrders;

    public Rider(User user, int capacity) {
        if (user.getRole() != Role.RIDER || capacity <= 0) {
            throw new IllegalArgumentException("A rider requires the RIDER role and positive capacity");
        }
        this.user = user;
        this.capacity = capacity;
    }

    public boolean hasCapacity() {
        return activeOrders < capacity;
    }

    public void assignOrder() {
        if (!hasCapacity()) {
            throw new IllegalStateException("Rider is at capacity");
        }
        activeOrders++;
    }

    public void releaseOrder() {
        if (activeOrders == 0) {
            throw new IllegalStateException("Rider has no active orders");
        }
        activeOrders--;
    }
}

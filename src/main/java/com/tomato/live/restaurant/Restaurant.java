package com.tomato.live.restaurant;

import com.tomato.live.user.Role;
import com.tomato.live.user.User;
import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.CreationTimestamp;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "restaurants")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Restaurant {
    @Id
    private UUID id;

    @MapsId
    @OneToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "id")
    private User user;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(nullable = false, length = 150)
    private String name;

    @Column(nullable = false, precision = 9, scale = 6)
    private BigDecimal latitude;

    @Column(nullable = false, precision = 9, scale = 6)
    private BigDecimal longitude;

    public Restaurant(User user, String name, BigDecimal latitude, BigDecimal longitude) {
        if (user.getRole() != Role.RESTAURANT) {
            throw new IllegalArgumentException("A restaurant requires the RESTAURANT role");
        }
        this.user = user;
        this.name = name;
        this.latitude = latitude;
        this.longitude = longitude;
    }
}

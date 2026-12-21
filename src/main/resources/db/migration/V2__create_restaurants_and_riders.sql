CREATE TABLE restaurants (
                             id UUID PRIMARY KEY,

                             name VARCHAR(150) NOT NULL,

                             latitude NUMERIC(9, 6) NOT NULL,

                             longitude NUMERIC(9, 6) NOT NULL,

                             created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,

                             CONSTRAINT fk_restaurant_user
                                 FOREIGN KEY (id)
                                     REFERENCES users(id),

                             CONSTRAINT chk_restaurant_latitude
                                 CHECK (latitude BETWEEN -90 AND 90),

                             CONSTRAINT chk_restaurant_longitude
                                 CHECK (longitude BETWEEN -180 AND 180)
);


CREATE TABLE riders (
                        id UUID PRIMARY KEY,

                        capacity INTEGER NOT NULL DEFAULT 2,

                        active_orders INTEGER NOT NULL DEFAULT 0,

                        created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,

                        CONSTRAINT fk_rider_user
                            FOREIGN KEY (id)
                                REFERENCES users(id),

                        CONSTRAINT chk_rider_capacity
                            CHECK (capacity > 0),

                        CONSTRAINT chk_rider_active_orders
                            CHECK (
                                active_orders >= 0
                                    AND active_orders <= capacity
                                )
);
ALTER TABLE orders ADD COLUMN next_dispatch_at TIMESTAMPTZ;
CREATE INDEX dispatch_due ON orders(next_dispatch_at) WHERE status = 'READY' AND rider_id IS NULL;

CREATE TABLE rider_offers (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    order_id UUID NOT NULL REFERENCES orders(id),
    rider_id UUID NOT NULL REFERENCES riders(id),
    status VARCHAR(12) NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING','EXPIRED','ACCEPTED')),
    created_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    expires_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp() + INTERVAL '30 seconds'
);
CREATE UNIQUE INDEX one_live_offer ON rider_offers(order_id) WHERE status IN ('PENDING','ACCEPTED');
CREATE INDEX rider_pending ON rider_offers(rider_id, expires_at) WHERE status = 'PENDING';
CREATE INDEX previous_offers ON rider_offers(order_id, rider_id, created_at);

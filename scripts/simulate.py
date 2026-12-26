#!/usr/bin/env python3
"""Drive Tomato Live through its public API on an isolated evaluation instance."""
import argparse
import hmac
import http.client
import json
import math
import os
import sys
import threading
import time
import uuid
from concurrent.futures import ThreadPoolExecutor
from urllib.parse import urlsplit


class Api:
    def __init__(self, base, secret):
        self.connection = http.client.HTTPSConnection if base.scheme == "https" else http.client.HTTPConnection
        self.host = base.netloc
        self.secret = secret.encode()
        self.local = threading.local()

    def request(self, path, actor=None, data=None, headers=None, expected=200):
        # One keep-alive connection per worker. Never print credentials or response bodies.
        if not hasattr(self.local, "http"):
            self.local.http = self.connection(self.host, timeout=15)
        http = self.local.http
        headers = dict(headers or {})
        if actor:
            headers["Authorization"] = "Bearer " + actor["token"]
        if data is not None:
            headers["Content-Type"] = "application/json"
            if not isinstance(data, bytes):
                data = json.dumps(data).encode()
        method = "GET" if data is None else "POST"
        http.request(method, path, data, headers)
        response = http.getresponse()
        raw = response.read()
        if response.status != expected:
            raise RuntimeError(f"{method} {path} returned {response.status}, expected {expected}")
        return json.loads(raw) if raw else None

    def change(self, order, actor, status):
        result = self.request(f"/api/orders/{order}/status", actor, {"status": status})
        if result["id"] != order or result["status"] != status:
            raise RuntimeError(f"Unexpected transition for {order} to {status}")

    def prepare(self, customer, restaurant):
        body = {"restaurant_id": restaurant["id"],
                "items": [{"name": "Meal", "quantity": 2, "unit_price": 225}],
                "delivery_location": {"lat": 12.975, "lng": 77.599}}
        placed = self.request("/api/orders", customer, body, {"Idempotency-Key": str(uuid.uuid4())}, 201)
        order = placed["id"]
        if placed["status"] != "PLACED" or placed["total"] != 450:
            raise RuntimeError(f"Incorrect checkout for {order}")
        # Sign and send the same bytes, including whitespace.
        event = json.dumps({"id": str(uuid.uuid4()), "type": "payment.succeeded",
                            "data": {"order_id": order, "amount": 450}}).encode()
        ts = str(int(time.time()))
        signature = hmac.digest(self.secret, ts.encode() + b"." + event, "sha256").hex()
        self.request("/api/payments/webhook", data=event,
                     headers={"X-Signature": f"t={ts},v1={signature}"})
        self.change(order, restaurant, "ACCEPTED")
        self.change(order, restaurant, "READY")
        return order

    def deliver(self, rider, orders):
        path = "/api/riders/" + rider["id"] + "/offers"
        offers = self.request(path, rider)["offers"]
        completed = []
        for offer in offers:
            order = offer["order_id"]
            if order not in orders:
                continue
            result = self.request(path + "/" + offer["offer_id"] + "/accept", rider, b"")
            if result["id"] != order:
                raise RuntimeError("Accepted an unexpected order")
            self.change(order, rider, "PICKED_UP")
            self.change(order, rider, "DELIVERED")
            completed.append(order)
        return completed


def move(api, riders, stop, moved):
    # Stagger positions around a small circle near the restaurants.
    def ping(index):
        angle = 2 * math.pi * index / len(riders) + step * 0.1
        location = {"lat": round(12.9716 + 0.002 * math.sin(angle), 6),
                    "lng": round(77.5946 + 0.002 * math.cos(angle), 6)}
        rider = riders[index]
        api.request("/api/riders/" + rider["id"] + "/location", rider, location, expected=204)

    step = 0
    with ThreadPoolExecutor(max_workers=4) as pool:
        while not stop.is_set():
            start = time.monotonic()
            list(pool.map(ping, range(len(riders))))
            step += 1
            if step >= 2:
                moved.set()
            stop.wait(max(0, 5 - (time.monotonic() - start)))
    return step


def simulate(api, count, timeout):
    actors = api.request("/api/eval/actors", data={
        "riders": 100, "restaurants": 10, "customers": count,
        "near": {"lat": 12.9716, "lng": 77.5946}, "rider_capacity": 2})
    riders, shops, customers = (actors[k] for k in ("riders", "restaurants", "customers"))
    if [len(riders), len(shops), len(customers)] != [100, 10, count] or len({r["id"] for r in riders}) != 100:
        raise RuntimeError("Unexpected evaluation actor counts")
    print(f"Created 100 riders, 10 restaurants and {count} customers", flush=True)
    start = time.monotonic()
    stop, moved = threading.Event(), threading.Event()
    delivered = set()
    with ThreadPoolExecutor(max_workers=1) as movement, ThreadPoolExecutor(max_workers=8) as pool:
        updates = movement.submit(move, api, riders, stop, moved)
        try:
            jobs = [pool.submit(api.prepare, c, shops[i % len(shops)]) for i, c in enumerate(customers)]
            orders = {job.result() for job in jobs}
            if len(orders) != count:
                raise RuntimeError("Duplicate order IDs")
            while delivered != orders or not moved.is_set():
                if updates.done():
                    updates.result()
                if time.monotonic() - start >= timeout:
                    raise RuntimeError(f"Timeout with {len(delivered)}/{count} delivered")
                if delivered != orders:
                    for batch in pool.map(lambda rider: api.deliver(rider, orders), riders):
                        for order in batch:
                            if order in delivered:
                                raise RuntimeError("Duplicate delivery")
                            delivered.add(order)
                    print(f"Delivered {len(delivered)}/{count}", flush=True)
                if delivered != orders or not moved.is_set():
                    time.sleep(0.5)
        finally:
            stop.set()
        rounds = updates.result()
    elapsed = time.monotonic() - start
    print(f"{len(delivered)} unique deliveries, {rounds} location rounds, {elapsed:.2f}s after actor creation")
    if elapsed > timeout:
        raise RuntimeError("Exceeded time budget")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--base-url", default="http://127.0.0.1:8080")
    parser.add_argument("--orders", type=int, default=200, choices=range(1, 1001), metavar="N")
    parser.add_argument("--timeout", type=int, default=120, help="seconds after actor creation")
    args = parser.parse_args()
    base = urlsplit(args.base_url)
    if (base.scheme not in ("http", "https") or not base.hostname or base.username is not None
            or base.path not in ("", "/") or base.query or base.fragment or args.timeout < 1):
        parser.error("Use an HTTP(S) origin without credentials and a positive timeout")
    secret = os.environ.get("PAYMENT_WEBHOOK_SECRET")
    if not secret:
        parser.error("Set PAYMENT_WEBHOOK_SECRET to match the isolated backend")
    try:
        simulate(Api(base, secret), args.orders, args.timeout)
    except (RuntimeError, OSError, http.client.HTTPException, ValueError, KeyError) as error:
        sys.exit(f"Simulation failed: {error}")

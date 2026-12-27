# Fixes (load simulator passed locally; unit tests not yet confirmed)

1. Dispatch: a pending offer now holds one rider slot, so one rider no longer gets more offers than they can accept.
2. Dispatch: when all nearby riders have let an offer expire, the next round starts (before, the order stayed READY).
3. Rider search: widens when the 25 closest riders are busy.
4. Location update: writes only location columns, so it cannot overwrite the rider's order count.
5. ETA: saved without changing the order version, so tracking does not clash with status updates.
6. Redis stream: finished jobs are deleted.
7. Order JSON: added "total" (same value as totalAmountCents, in paise).
8. Eval actors: rider_capacity is optional (default 2).
9. Tracking listeners run on a background thread, so requests no longer hang waiting for database connections.

## Known, not changed
- After 5 rounds with no accept, an order stays READY.
- Idempotency-Key is unique across all customers; reusing a key with a different body returns the old order.
- No batching, surge pricing or rate limiting found in the code read.

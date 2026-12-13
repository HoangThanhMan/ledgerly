-- A merchant lists its payments newest first, a page at a time, by id: ids are UUIDv7, so they grow with time and
-- give every payment a place in the order. This index serves that list, with or without a status filter.
CREATE INDEX payments_merchant_id_id ON payments (merchant_id, id);
-- Nothing reads payments by merchant and creation time.
DROP INDEX payments_merchant_id;

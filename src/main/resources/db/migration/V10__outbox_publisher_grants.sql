-- What the outbox publisher needs, on top of V9's INSERT: read the unpublished rows and mark them
-- published. UPDATE is granted on published_at only, and the outbox_events_guard trigger (V9) still
-- allows nothing but setting it once, from null. No DELETE or TRUNCATE: rows are kept for good.
GRANT SELECT ON outbox_events TO "${app_db_user}";
GRANT UPDATE (published_at) ON outbox_events TO "${app_db_user}";

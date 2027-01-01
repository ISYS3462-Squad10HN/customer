-- Synthetic Testing fixture. Run only as the event role on roomscanner-testing.
DO $$
BEGIN
  IF current_database() <> 'event' OR current_user <> 'event' THEN
    RAISE EXCEPTION 'Unexpected Event database or role';
  END IF;
  IF EXISTS (
    SELECT 1 FROM regional_event
    WHERE event_id = '50800000-0000-4000-8000-000000000001'
      AND (name <> 'RoomScanner Testing Seoul Suggestion' OR city_code <> 'KR-SEL'
           OR country <> 'KR' OR city <> 'Seoul' OR deleted_at IS NOT NULL)
  ) THEN
    RAISE EXCEPTION 'Synthetic event identifier is already in use';
  END IF;
END $$;

INSERT INTO regional_event
  (event_id, name, description, city, country, city_code, time_zone,
   start_date, end_date, revision, schedule_version)
VALUES
  ('50800000-0000-4000-8000-000000000001', 'RoomScanner Testing Seoul Suggestion',
   'Synthetic Event suggestion verification', 'Seoul', 'KR', 'KR-SEL', 'Asia/Seoul',
   (now() AT TIME ZONE 'Asia/Seoul')::date + 30,
   (now() AT TIME ZONE 'Asia/Seoul')::date + 31, 1, 1)
ON CONFLICT (event_id) DO NOTHING;

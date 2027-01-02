-- Optional synthetic catalogue for the signed Testing rehearsal only.
-- Run in a transaction after engagement-seoul-fixture.sql. See private-engagement.md.
DO $$
DECLARE
  item record;
  local_day date;
BEGIN
  IF current_database() <> 'event' OR current_user <> 'event'
     OR current_setting('roomscanner.testing_event_catalogue', true) IS DISTINCT FROM 'roomscanner-testing'
  THEN
    RAISE EXCEPTION 'Expected an explicit Testing catalogue transaction as event';
  END IF;
  IF NOT EXISTS (
    SELECT 1 FROM regional_event
    WHERE event_id = '50800000-0000-4000-8000-000000000001'
      AND name = 'RoomScanner Testing Seoul Suggestion' AND city_code = 'KR-SEL'
      AND city = 'Seoul' AND country = 'KR' AND time_zone = 'Asia/Seoul' AND deleted_at IS NULL
  ) THEN
    RAISE EXCEPTION 'Expected the original Testing Seoul control';
  END IF;

  FOR item IN
    SELECT * FROM (VALUES
      ('50800000-0000-4000-8000-000000000002'::uuid, 'Tokyo Riverside Lantern Walk',
       'Follow the evening lantern trail beside the Sumida River.', 'Tokyo', 'JP', 'JP-TYO', 'Asia/Tokyo', -1, 2),
      ('50800000-0000-4000-8000-000000000003'::uuid, 'Seoul Street Food Market',
       'Explore the food stalls and cooking demonstrations near Cheonggyecheon.', 'Seoul', 'KR', 'KR-SEL', 'Asia/Seoul', 7, 7),
      ('50800000-0000-4000-8000-000000000004'::uuid, 'Tokyo Printmaking Weekend',
       'Visit studio exhibitions and try woodblock printing in Asakusa.', 'Tokyo', 'JP', 'JP-TYO', 'Asia/Tokyo', 21, 23),
      ('50800000-0000-4000-8000-000000000005'::uuid, 'Seoul Han River Jazz Festival',
       'Hear open-air performances on the banks of the Han River.', 'Seoul', 'KR', 'KR-SEL', 'Asia/Seoul', 80, 82),
      ('50800000-0000-4000-8000-000000000006'::uuid, 'Tokyo Garden Art Exhibition',
       'Walk through sculpture installations and outdoor galleries in Ueno.', 'Tokyo', 'JP', 'JP-TYO', 'Asia/Tokyo', 90, 92)
    ) AS catalogue(id, title, details, city, country, code, zone, first_day, last_day)
  LOOP
    local_day := (now() AT TIME ZONE item.zone)::date;
    INSERT INTO regional_event
      (event_id, name, description, city, country, city_code, time_zone,
       start_date, end_date, revision, schedule_version)
    VALUES (item.id, item.title, 'Testing example. ' || item.details, item.city, item.country,
            item.code, item.zone, local_day + item.first_day, local_day + item.last_day, 1, 1)
    ON CONFLICT (event_id) DO NOTHING;
    IF NOT EXISTS (
      SELECT 1 FROM regional_event
      WHERE event_id = item.id AND name = item.title AND city_code = item.code
        AND country = item.country AND city = item.city AND time_zone = item.zone
        AND description = 'Testing example. ' || item.details AND deleted_at IS NULL
        AND revision = 1 AND schedule_version = 1
    ) THEN
      RAISE EXCEPTION 'Testing catalogue identifier conflict for %', item.id;
    END IF;
  END LOOP;
END $$;

\set ON_ERROR_STOP on
\getenv identity_password IDENTITY_PASSWORD
\getenv discovery_password DISCOVERY_PASSWORD
\getenv commerce_password COMMERCE_PASSWORD
\getenv event_password EVENT_PASSWORD
\getenv notification_password NOTIFICATION_PASSWORD
\getenv review_password REVIEW_PASSWORD

SELECT format('CREATE ROLE %I LOGIN PASSWORD %L', service, password)
FROM (VALUES ('identity', :'identity_password'), ('discovery', :'discovery_password'), ('commerce', :'commerce_password'), ('event', :'event_password'), ('notification', :'notification_password'), ('review', :'review_password')) AS owners(service, password)
\gexec

SELECT format('CREATE DATABASE %I OWNER %I', service, service)
FROM (VALUES ('identity'), ('discovery'), ('commerce'), ('event'), ('notification'), ('review')) AS owners(service)
\gexec

SELECT format('REVOKE CONNECT ON DATABASE %I FROM PUBLIC', service)
FROM (VALUES ('identity'), ('discovery'), ('commerce'), ('event'), ('notification'), ('review')) AS owners(service)
\gexec

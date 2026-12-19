-- 5,000 finished outages, so "usually fixed within" has a past to look at during load tests.
INSERT INTO outage (id, node_id, substation_id, level, status, homes_affected, opened_at, confirmed_at, restored_at, closed_at, version)
SELECT 1000000 + i, n.id, split_part(n.id, '-', 1), n.kind, 'CLOSED', n.home_count, t, t, t + d, t + d, 0
FROM generate_series(1, 5000) i
CROSS JOIN LATERAL (SELECT id, kind, home_count FROM grid_node ORDER BY md5(i || id) LIMIT 1) n
CROSS JOIN LATERAL (SELECT now() - interval '1 day' - i * interval '90 minutes' AS t, (10 + (i * 37) % 170) * interval '1 minute' AS d) x;

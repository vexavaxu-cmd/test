-- Sample GNS3 lab seed data for subnet 192.168.50.0/24
-- Server IP: 192.168.50.10 | Router/Gateway: 192.168.50.1 | Pool: .100 - .150
-- Run after schema.sql: mysql -u root -p < sql/seed.sql

USE dhcp_lab;

INSERT INTO subnets (
    name,
    network_address,
    subnet_mask,
    prefix_length,
    router_ip,
    dns_servers,
    domain_name,
    broadcast_address,
    lease_duration_sec,
    offer_timeout_sec,
    is_active
) VALUES (
    'lab-subnet-50',
    '192.168.50.0',
    '255.255.255.0',
    24,
    '192.168.50.1',
    '8.8.8.8,1.1.1.1',
    'gns3.local',
    '192.168.50.255',
    3600,
    60,
    TRUE
) ON DUPLICATE KEY UPDATE
    router_ip = VALUES(router_ip),
    dns_servers = VALUES(dns_servers),
    lease_duration_sec = VALUES(lease_duration_sec),
    is_active = TRUE;

SET @subnet_id = (SELECT id FROM subnets WHERE name = 'lab-subnet-50');

-- Populate dynamic pool 192.168.50.100 through 192.168.50.150 (51 addresses)
INSERT IGNORE INTO ip_leases (subnet_id, ip_address, ip_int, state, is_static_reservation)
WITH RECURSIVE seq(n) AS (
    SELECT 100
    UNION ALL
    SELECT n + 1 FROM seq WHERE n < 150
)
SELECT
    @subnet_id,
    CONCAT('192.168.50.', n),
    INET_ATON(CONCAT('192.168.50.', n)),
    'AVAILABLE',
    FALSE
FROM seq;

-- Example static MAC-to-IP reservation (replace MAC with your GNS3 test host MAC if desired)
INSERT INTO mac_reservations (subnet_id, mac_address, reserved_ip, hostname, description, is_active)
VALUES (
    @subnet_id,
    '52:54:00:12:34:56',
    '192.168.50.120',
    'lab-static-host',
    'Example static reservation for GNS3 test client',
    TRUE
) ON DUPLICATE KEY UPDATE
    hostname = VALUES(hostname),
    is_active = TRUE;

UPDATE ip_leases
SET is_static_reservation = TRUE
WHERE subnet_id = @subnet_id
  AND ip_address = '192.168.50.120';

-- Optional dedicated lab DB user (change password before using in shared environments!)
-- CREATE USER IF NOT EXISTS 'dhcp_user'@'localhost' IDENTIFIED BY 'dhcp_pass_change_me';
-- GRANT SELECT, INSERT, UPDATE, DELETE ON dhcp_lab.* TO 'dhcp_user'@'localhost';
-- FLUSH PRIVILEGES;

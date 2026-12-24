-- Pure Java DHCP Server Schema (MySQL 8.0+ / MariaDB 10.6+)
-- Run: mysql -u root -p < sql/schema.sql

CREATE DATABASE IF NOT EXISTS dhcp_lab
    CHARACTER SET utf8mb4
    COLLATE utf8mb4_unicode_ci;

USE dhcp_lab;

-- 1. Subnets and DHCP options (mask, router, DNS, domain, lease timers)
CREATE TABLE IF NOT EXISTS subnets (
    id                  BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY,
    name                VARCHAR(64)     NOT NULL UNIQUE,
    network_address     VARCHAR(15)     NOT NULL,
    subnet_mask         VARCHAR(15)     NOT NULL,
    prefix_length       TINYINT UNSIGNED NOT NULL,
    router_ip           VARCHAR(15)     NOT NULL,
    dns_servers         VARCHAR(128)    NOT NULL COMMENT 'Comma-separated IPv4 list',
    domain_name         VARCHAR(128)    DEFAULT NULL,
    broadcast_address   VARCHAR(15)     NOT NULL,
    lease_duration_sec  INT UNSIGNED    NOT NULL DEFAULT 3600,
    offer_timeout_sec   INT UNSIGNED    NOT NULL DEFAULT 60,
    is_active           BOOLEAN         NOT NULL DEFAULT TRUE,
    created_at          TIMESTAMP       NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at          TIMESTAMP       NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    INDEX idx_subnets_network (network_address, is_active)
) ENGINE=InnoDB;

-- 2. IP address pool and live lease states
CREATE TABLE IF NOT EXISTS ip_leases (
    id                      BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY,
    subnet_id               BIGINT UNSIGNED NOT NULL,
    ip_address              VARCHAR(15)     NOT NULL,
    ip_int                  INT UNSIGNED    NOT NULL,
    state                   ENUM('AVAILABLE', 'OFFERED', 'LEASED', 'EXPIRED', 'DECLINED')
                                            NOT NULL DEFAULT 'AVAILABLE',
    mac_address             VARCHAR(17)     DEFAULT NULL COMMENT 'Uppercase XX:XX:XX:XX:XX:XX',
    hostname                VARCHAR(128)    DEFAULT NULL,
    client_id               VARCHAR(128)    DEFAULT NULL,
    xid                     VARCHAR(10)     DEFAULT NULL COMMENT 'Hex transaction ID e.g. 0x1A2B3C4D',
    offered_at              DATETIME        DEFAULT NULL COMMENT 'UTC timestamp',
    lease_start             DATETIME        DEFAULT NULL COMMENT 'UTC timestamp',
    lease_end               DATETIME        DEFAULT NULL COMMENT 'UTC timestamp',
    is_static_reservation   BOOLEAN         NOT NULL DEFAULT FALSE,
    updated_at              TIMESTAMP       NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    UNIQUE KEY uk_ip_leases_ip (ip_address),
    UNIQUE KEY uk_ip_leases_subnet_ipint (subnet_id, ip_int),
    INDEX idx_ip_leases_alloc (subnet_id, state, ip_int),
    INDEX idx_ip_leases_mac (subnet_id, mac_address),
    INDEX idx_ip_leases_expiry (state, lease_end),
    CONSTRAINT fk_ip_leases_subnet
        FOREIGN KEY (subnet_id) REFERENCES subnets(id)
        ON DELETE CASCADE
) ENGINE=InnoDB;

-- 3. Static MAC-to-IP reservations (bindings)
CREATE TABLE IF NOT EXISTS mac_reservations (
    id              BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY,
    subnet_id       BIGINT UNSIGNED NOT NULL,
    mac_address     VARCHAR(17)     NOT NULL COMMENT 'Uppercase XX:XX:XX:XX:XX:XX',
    reserved_ip     VARCHAR(15)     NOT NULL,
    hostname        VARCHAR(128)    DEFAULT NULL,
    description     VARCHAR(255)    DEFAULT NULL,
    is_active       BOOLEAN         NOT NULL DEFAULT TRUE,
    created_at      TIMESTAMP       NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_res_subnet_mac (subnet_id, mac_address),
    UNIQUE KEY uk_res_ip (reserved_ip),
    CONSTRAINT fk_res_subnet
        FOREIGN KEY (subnet_id) REFERENCES subnets(id)
        ON DELETE CASCADE
) ENGINE=InnoDB;

-- 4. DHCP audit and event log
CREATE TABLE IF NOT EXISTS audit_logs (
    id              BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY,
    event_time      DATETIME(3)     NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    subnet_id       BIGINT UNSIGNED DEFAULT NULL,
    event_type      VARCHAR(24)     NOT NULL COMMENT 'DISCOVER, OFFER, REQUEST, ACK, NAK, RELEASE, DECLINE, EXPIRE, ERROR, SERVER_START, SERVER_STOP',
    xid             VARCHAR(10)     DEFAULT NULL,
    mac_address     VARCHAR(17)     DEFAULT NULL,
    ip_address      VARCHAR(15)     DEFAULT NULL,
    giaddr          VARCHAR(15)     DEFAULT NULL,
    client_hostname VARCHAR(128)    DEFAULT NULL,
    message         VARCHAR(512)    NOT NULL,
    INDEX idx_audit_time (event_time),
    INDEX idx_audit_mac (mac_address),
    INDEX idx_audit_ip (ip_address),
    INDEX idx_audit_type (event_type),
    CONSTRAINT fk_audit_subnet
        FOREIGN KEY (subnet_id) REFERENCES subnets(id)
        ON DELETE SET NULL
) ENGINE=InnoDB;

# Pure Java DHCP Server (RFC 2131 + MySQL JDBC) for GNS3 Direct Type 2 Labs

A modular, pure Java DHCPv4 server built directly on `java.net.DatagramSocket` and `java.net.DatagramPacket` (UDP ports 67/68) with MySQL persistence via standard `java.sql` JDBC. Designed to run cleanly inside an **Ubuntu Server** VM hosted on a **direct Type 2 hypervisor** (VirtualBox or VMware Workstation Player) wired into **GNS3**—no nested virtualization (KVM/VT-x inside guest) and no external DHCP libraries required.

## Features

- **Pure Java Byte-Level Codec (`com.dhcp.codec`)**: Full RFC 2131/2132 parsing and encoding for `DISCOVER`, `OFFER`, `REQUEST`, `ACK`, `NAK`, `RELEASE`, and `DECLINE`, including options 1, 3, 6, 12, 15, 28, 50, 51, 53, 54, 56, 58 (T1), 59 (T2), and 61.
- **MySQL Persistence (`com.dhcp.db`, `sql/schema.sql`)**:
  - `subnets`: network, mask, router, DNS list, domain, broadcast, lease & offer durations
  - `ip_leases`: pool slots with states `AVAILABLE`, `OFFERED`, `LEASED`, `EXPIRED`, `DECLINED`
  - `mac_reservations`: static MAC-to-IP bindings
  - `audit_logs`: event-level audit trail (`DISCOVER`, `OFFER`, `REQUEST`, `ACK`, `NAK`, `RELEASE`, `DECLINE`, `EXPIRE`, `ERROR`, `SERVER_START`, `SERVER_STOP`)
- **Concurrency Safety**: Worker thread pool paired with MySQL InnoDB transactions and `SELECT ... FOR UPDATE` row locking so concurrent `DHCPDISCOVER` requests never offer duplicate IPs.
- **Relay & Broadcast Support**: Handles `giaddr` relayed requests (replies to relay UDP/67) as well as direct LAN broadcasts (`0.0.0.0:67` bind, `SO_REUSEADDR`, `SO_BROADCAST`).
- **Background Lease Reaper**: Periodically returns expired `OFFERED` slots to `AVAILABLE` and transitions past-due `LEASED` rows to `EXPIRED`.

## Project Structure

```text
DHCP/
├── config/
│   └── dhcp.properties                 # Bind address, server ID, MySQL JDBC settings
├── sql/
│   ├── schema.sql                      # MySQL tables (subnets, ip_leases, mac_reservations, audit_logs)
│   └── seed.sql                        # Lab subnet 192.168.50.0/24 + pool (.100-.150) + sample reservation
├── scripts/
│   ├── build.sh                        # Compile main + test classes on Linux (OpenJDK 17+)
│   ├── run.sh                          # Auto-detect MySQL Connector/J JAR and run CLI
│   └── build.ps1                       # Compile and run unit tests on Windows PowerShell
├── docs/
│   ├── GNS3_SETUP.md                   # Direct Type 2 hypervisor + GNS3 wiring + firewall/static IP guide
│   └── TESTING_AND_TCPDUMP.md          # Unit tests, integration checks, tcpdump verification
└── src/
    ├── main/java/com/dhcp/
    │   ├── DhcpServerApp.java          # CLI entrypoint (start, status, pool-init)
    │   ├── config/ServerConfig.java    # Properties & env override loader
    │   ├── model/                      # DhcpPacket, DhcpMessageType, LeaseState, LeaseRecord, SubnetConfig
    │   ├── codec/                      # DhcpOptionCode, DhcpCodecException, DhcpPacketCodec
    │   ├── db/                         # DatabaseManager, DhcpRepository, MySqlDhcpRepository
    │   ├── lease/                      # LeaseDecision, LeaseManager (RFC 2131 state machine)
    │   ├── server/DhcpUdpServer.java   # DatagramSocket listener, SO_REUSEADDR, broadcast, reaper
    │   └── util/NetworkUtils.java      # IPv4/MAC/CIDR conversion helpers
    └── test/java/com/dhcp/
        └── SelfTestRunner.java         # Zero-dependency unit tests
```

## Quick Start (Ubuntu Server VM)

```bash
# 1. Install Java, MySQL Server, and MySQL JDBC driver (no external DHCP packages)
sudo apt update
sudo apt install -y openjdk-17-jdk-headless mysql-server libmysql-java tcpdump

# 2. Initialize schema and sample lab subnet (192.168.50.0/24)
sudo mysql < sql/schema.sql
sudo mysql < sql/seed.sql
sudo mysql -e "CREATE USER IF NOT EXISTS 'dhcp_user'@'localhost' IDENTIFIED BY 'dhcp_pass_change_me'; GRANT SELECT, INSERT, UPDATE, DELETE ON dhcp_lab.* TO 'dhcp_user'@'localhost'; FLUSH PRIVILEGES;"

# 3. Compile
chmod +x scripts/build.sh scripts/run.sh
./scripts/build.sh

# 4. Verify MySQL connectivity & lease pool
./scripts/run.sh status

# 5. Start DHCP server (UDP/67 requires sudo or CAP_NET_BIND_SERVICE)
sudo ./scripts/run.sh start
```

### CLI Commands

| Command | Description |
| :--- | :--- |
| `./scripts/run.sh start` | Starts the UDP/67 DHCP server using `config/dhcp.properties` |
| `./scripts/run.sh status` | Verifies MySQL connectivity and prints lease counts per state |
| `./scripts/run.sh pool-init <subnet> <startIp> <endIp>` | Seeds additional `AVAILABLE` IP rows into `ip_leases` |

Override credentials without editing `config/dhcp.properties` using environment variables:

```bash
export DHCP_DB_URL="jdbc:mysql://127.0.0.1:3306/dhcp_lab?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC"
export DHCP_DB_USER="dhcp_user"
export DHCP_DB_PASSWORD="your_secure_password"
```

## Documentation

- [GNS3 Direct Type 2 Setup Guide](docs/GNS3_SETUP.md) — VirtualBox / VMware Player wiring, avoiding nested virtualization, static Ubuntu interface, UFW rules, socket binding notes, and client testing (VPCS, Linux, VyOS, Cisco IOS).
- [Testing & tcpdump Verification Guide](docs/TESTING_AND_TCPDUMP.md) — Unit tests, MySQL inspection queries, concurrency checks, `tcpdump` packet capture filters, and troubleshooting.

## Notes on JDBC Driver & Pure Java

No external DHCP library is used. The server uses only the JDK standard library (`java.net`, `java.sql`, `java.util.concurrent`). Only the standard MySQL JDBC driver (`mysql-connector-java.jar` / `mysql-connector-j-*.jar`) is placed on the runtime classpath so `java.sql.DriverManager` can talk to MySQL.

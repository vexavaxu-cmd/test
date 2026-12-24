# Testing, Database Inspection & `tcpdump` Verification

## 1. Unit Tests (Zero Dependencies)

No MySQL instance or external JUnit JAR is required to run the pure Java unit test suite (`SelfTestRunner`). It tests:
- `NetworkUtils` IPv4/MAC/CIDR conversions
- `DhcpPacketCodec` encode/decode round-trip and malformed packet rejection
- Full `DISCOVER → OFFER → REQUEST → ACK` state transitions
- Multi-server `Option 54` filtering (RFC 2131 §4.3.2) and `DHCPNAK` generation
- `DHCPRELEASE` ownership check and `DHCPDECLINE` marking
- Static MAC-to-IP reservations and conflict rejection
- Concurrent `DISCOVER` allocation across 5 threads (no duplicate IP offers)

Run on **Linux**:

```bash
./scripts/build.sh
java -cp out/main:out/test com.dhcp.SelfTestRunner
```

Run on **Windows PowerShell**:

```powershell
.\scripts\build.ps1
```

## 2. MySQL Integration Verification

Verify connectivity and pool state counts:

```bash
./scripts/run.sh status
```

Expected output after seeding `sql/seed.sql`:

```text
MySQL connection OK: jdbc:mysql://127.0.0.1:3306/dhcp_lab?...
Subnet: lab-subnet-50
  AVAILABLE  : 51
  OFFERED    : 0
  LEASED     : 0
  EXPIRED    : 0
  DECLINED   : 0
  TOTAL      : 51
```

Inspect live leases and audit logs directly in MySQL:

```sql
USE dhcp_lab;

-- Current active or pending leases
SELECT ip_address, state, mac_address, hostname, xid, offered_at, lease_start, lease_end, is_static_reservation
FROM ip_leases
WHERE state <> 'AVAILABLE'
ORDER BY ip_int;

-- Latest 25 DHCP audit events
SELECT event_time, event_type, xid, mac_address, ip_address, client_hostname, message
FROM audit_logs
ORDER BY id DESC
LIMIT 25;

-- Reset a DECLINED address back to AVAILABLE after resolving the IP conflict
UPDATE ip_leases
SET state = 'AVAILABLE', mac_address = NULL, xid = NULL
WHERE ip_address = '192.168.50.105' AND state = 'DECLINED';
```

### Testing Lease Expiration Reaper

To verify `LEASED → EXPIRED` and `OFFERED → AVAILABLE` transitions without waiting an hour:

```sql
UPDATE ip_leases
SET lease_end = DATE_SUB(UTC_TIMESTAMP(), INTERVAL 5 SECOND)
WHERE state = 'LEASED'
LIMIT 1;
```

Wait up to `server.reaper.interval.seconds` (default 30s) and confirm:
1. Server logs print `Lease reaper updated 1 expired offer/lease record(s)`.
2. `ip_leases.state` transitions to `EXPIRED`.
3. `audit_logs` records an `EXPIRE` entry.

## 3. `tcpdump` Packet Verification

Run `tcpdump` on the Ubuntu Server VM's GNS3-facing interface (replace `enp0s8` as needed):

```bash
# Detailed decoded view of DHCP DORA + options
sudo tcpdump -i enp0s8 -n -e -vvv 'udp port 67 or udp port 68'
```

Save a `.pcap` file to inspect in **Wireshark** (useful for inspecting Options 1, 3, 6, 51, 53, 54, 58, 59):

```bash
sudo tcpdump -i enp0s8 -n -s 0 -w /tmp/dhcp_lab.pcap 'udp port 67 or udp port 68'
```

### Expected DORA Exchange Output

1. **Client → Server (`DHCPDISCOVER`)**: `0.0.0.0.68 > 255.255.255.255.67`, Option 53 = `Discover`, Client-Ethernet-Address = client MAC.
2. **Server → Client (`DHCPOFFER`)**: `192.168.50.10.67 > 255.255.255.255.68`, Your-IP = `192.168.50.100`, Server-ID = `192.168.50.10`, Subnet-Mask = `255.255.255.0`, Default-Gateway = `192.168.50.1`, Domain-Name-Server = `8.8.8.8,1.1.1.1`, Lease-Time = `3600`.
3. **Client → Server (`DHCPREQUEST`)**: `0.0.0.0.68 > 255.255.255.255.67`, Requested-IP = `192.168.50.100`, Server-ID = `192.168.50.10`.
4. **Server → Client (`DHCPACK`)**: `192.168.50.10.67 > 255.255.255.255.68`, Your-IP = `192.168.50.100`, Lease-Time = `3600`, RN (T1) = `1800`, RB (T2) = `3150`.
5. **Client → Server (`DHCPRELEASE`)**: `192.168.50.100.68 > 192.168.50.10.67`, Client-IP = `192.168.50.100`, no reply expected.

### Also Capture on GNS3 Link

Right-click the link between the **Cloud** node and the **Ethernet Switch** in GNS3 and click **Start capture** to verify broadcast frames are crossing the Type 2 Host-Only/VMnet adapter properly.

## 4. Troubleshooting Checklist

| Symptom | Likely Cause & Fix |
| :--- | :--- |
| `BindException: Permission denied` | Port 67 is privileged. Run with `sudo ./scripts/run.sh start` or set `CAP_NET_BIND_SERVICE` on `java`. |
| `BindException: Address already in use` | Another DHCP daemon (`dnsmasq`, `isc-dhcp-server`) holds `:67`. Check `sudo ss -ulnp \| grep ':67 '` and stop it. |
| `tcpdump` sees `DISCOVER` on host, not on Ubuntu VM | VirtualBox/VMware Promiscuous Mode not set to *Allow All*, or wrong Host-Only/VMnet adapter wired in GNS3 Cloud node. |
| Server never receives `255.255.255.255` broadcasts | Verify `server.bind.address=0.0.0.0` (not `192.168.50.10`) in `config/dhcp.properties`, and check `ufw` allows inbound UDP/67 on `enp0s8`. |
| Client gets wrong IP (e.g., `192.168.56.x`) | Hypervisor's built-in DHCP server is still enabled on the Host-Only/VMnet network. Disable it. |
| `ERROR: MySQL Connector/J JAR not found` | Install `sudo apt install -y libmysql-java` or place `mysql-connector-j-*.jar` in `lib/`. |
| `Public Key Retrieval is not allowed` | Ensure `allowPublicKeyRetrieval=true` is kept in `db.url` (already set in `config/dhcp.properties`) for MySQL 8 `caching_sha2_password`. |
| Concurrent clients receive `No available IP` | Pool exhausted or slots stuck in `OFFERED`/`DECLINED`. Run `./scripts/run.sh status` or expand with `pool-init`. |

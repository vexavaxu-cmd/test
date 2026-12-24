# GNS3 Direct Type 2 Lab Setup Guide

This guide configures the pure Java DHCP server on an **Ubuntu Server** VM running **directly on a Type 2 hypervisor** (VirtualBox or VMware Workstation Player) alongside GNS3—completely avoiding nested virtualization (no GNS3 VM running KVM inside VirtualBox/VMware).

## 1. Topology Overview

```text
+-------------------------------------------------------------------+
| Host OS (Windows / Linux / macOS)                                 |
|                                                                   |
|  +---------------------------+      Host-Only / VMnet Segment     |
|  | Ubuntu Server VM (Type 2) |      (192.168.50.0/24, NO host     |
|  |  - eth0 / enp0s3: NAT     |       DHCP enabled on this net!)   |
|  |    (apt / SSH management) |                                    |
|  |  - eth1 / enp0s8:         |------+                             |
|  |    192.168.50.10/24       |      |                             |
|  |  - Java DHCP Server :67   |      |                             |
|  |  - MySQL Server :3306     |      v                             |
|  +---------------------------+   +-----------------------------+  |
|                                  | GNS3 Local Server           |  |
|                                  |  [Cloud / VM Node]          |  |
|                                  |         |                   |  |
|                                  |  [Ethernet Switch]          |  |
|                                  |    |          |             |  |
|                                  | [VPCS]  [VyOS / Cisco /     |  |
|                                  |          Linux Client]      |  |
|                                  +-----------------------------+  |
+-------------------------------------------------------------------+
```

> **Why no nested virtualization?** Running the Ubuntu Server VM directly under VirtualBox/VMware Player and connecting it to GNS3 via a **Cloud** node (bound to a dedicated Host-Only/VMnet adapter) or GNS3's native VirtualBox/VMware VM node avoids nested VT-x/AMD-V issues and works smoothly with VPCS, Dynamips (Cisco IOS), or a second direct Type 2 client VM.

## 2. Hypervisor Network Setup

### Option A: VirtualBox (Recommended with GNS3 Cloud Node)

1. Open **VirtualBox → Tools → Network Manager → Host-only Networks**.
2. Create a new adapter (e.g., `VirtualBox Host-Only Ethernet Adapter #2`).
3. **Disable the built-in VirtualBox DHCP Server** on that adapter! (Critical—otherwise it races with your Java DHCP server.)
4. Set the host adapter IPv4 to `192.168.50.1/24` (or leave unconfigured on host if only using it as a GNS3 L2 segment).
5. On the **Ubuntu Server VM** settings:
   - **Adapter 1**: NAT (for internet/`apt` and SSH port forwarding if desired)
   - **Adapter 2**: Host-only Adapter → select the adapter created above; set **Promiscuous Mode: Allow All** (important for broadcast traffic)
6. In **GNS3**:
   - Drag a **Cloud** node onto the canvas → Configure → **Ethernet interfaces** → add `VirtualBox Host-Only Ethernet Adapter #2`.
   - Drag an **Ethernet Switch** and connect it to that Cloud interface.
   - Connect your DHCP test client(s) (VPCS, Linux host, Cisco router, or VyOS) to the Ethernet Switch.

### Option B: VirtualBox VM Node Directly in GNS3

1. In GNS3: **Edit → Preferences → VirtualBox VMs → New** and select the Ubuntu Server VM.
2. Under **Network**, set **Adapters: 2** and check **Allow GNS3 to override non-custom VirtualBox adapters**.
3. Wire Adapter 2 (`enp0s8` / `eth1`) directly to the GNS3 Ethernet Switch. Keep Adapter 1 on NAT for package installation.

### Option C: VMware Workstation Player (with `VMnet2` Host-Only)

1. Assign **VMnet2** (Host-only, **DHCP disabled**) to Network Adapter 2 of the Ubuntu Server VM.
2. On Windows/Linux, verify `VMnet2` appears in the GNS3 **Cloud** node's interface list and wire it to the GNS3 Ethernet Switch.
3. On Ubuntu Server, configure Adapter 2 (`ens37` / `enp0s8`) statically as `192.168.50.10/24`.

## 3. Ubuntu Server Static Interface Configuration

Identify the GNS3-facing interface name:

```bash
ip -br link show
```

Assume it is `enp0s8` (adjust if yours is `eth1`, `ens37`, etc.). Edit `/etc/netplan/01-dhcp-lab.yaml`:

```yaml
network:
  version: 2
  renderer: networkd
  ethernets:
    enp0s8:
      dhcp4: no
      dhcp6: no
      addresses:
        - 192.168.50.10/24
      # Do NOT add a default gateway here; Adapter 1 (NAT) provides internet access.
```

Apply and verify:

```bash
sudo netplan apply
ip -4 addr show enp0s8
```

Ensure no competing DHCP server (`isc-dhcp-server`, `kea-dhcp4-server`, `dnsmasq`) is bound to UDP/67:

```bash
sudo ss -ulnp | grep ':67 '
```

If anything appears on `:67`, stop and disable it before starting the Java server.

## 4. Firewall & Socket Binding Requirements

### UFW Firewall

Allow inbound UDP port 67 (and outbound responses to UDP/68) on the lab interface:

```bash
sudo ufw allow in on enp0s8 proto udp from any to any port 67
sudo ufw allow out on enp0s8 proto udp from any to any port 68
sudo ufw status verbose
```

If testing with a relay router (`giaddr`), also allow UDP/67 replies outbound on `enp0s8`:

```bash
sudo ufw allow out on enp0s8 proto udp to any port 67
```

### Why `0.0.0.0:67`, `SO_REUSEADDR`, and `SO_BROADCAST`?

- **Bind address `0.0.0.0:67`**: On Linux, a UDP socket bound solely to `192.168.50.10:67` will **drop** incoming `255.255.255.255:67` broadcast `DHCPDISCOVER` packets. Binding to `0.0.0.0:67` allows the kernel to deliver both limited broadcasts and relayed unicasts to `DhcpUdpServer`.
- **`SO_REUSEADDR`**: Set before `socket.bind(...)` so quick server restarts do not fail with `BindException: Address already in use`.
- **`SO_BROADCAST`**: Enabled on `DatagramSocket` so the JVM is permitted to send `DHCPOFFER`, `DHCPACK`, and `DHCPNAK` datagrams to `255.255.255.255:68`.
- **Why `server.force.broadcast=true`?**: Standard Java `DatagramSocket` has no raw L2 packet API (unlike `libpcap`/AF_PACKET) to transmit a unicast IP packet to an unconfigured client IP before ARP exists. Broadcasting replies to `255.255.255.255:68` works reliably across VPCS, Linux `dhclient`, VyOS, and Cisco IOS clients without manual static ARP entries.

### Running Without `sudo` (Optional `CAP_NET_BIND_SERVICE`)

UDP port 67 is a privileged port (< 1024). Either run with `sudo ./scripts/run.sh start`, or grant `CAP_NET_BIND_SERVICE` to your resolved `java` binary:

```bash
JAVA_BIN="$(readlink -f "$(which java)")"
sudo setcap 'cap_net_bind_service=+ep' "$JAVA_BIN"
./scripts/run.sh start
```

> Note: Granting `setcap` to the system `java` binary allows any Java program on that VM to bind privileged ports—acceptable in an isolated lab VM, but prefer `sudo` or a dedicated service user on shared machines.

## 5. Testing Against GNS3 Clients

### A. GNS3 VPCS (Fastest Smoke Test)

Inside the VPCS console:

```text
PC1> ip dhcp
DORA IP 192.168.50.100/24 GW 192.168.50.1
PC1> show ip
PC1> ping 192.168.50.10
PC1> ip dhcp -r   # Sends DHCPRELEASE back to the server
```

### B. Linux Host Client (`dhclient` / `systemd-networkd`)

```bash
# Request lease verbosely
sudo dhclient -v -d -1 enp0s8

# Verify assigned IP, route, and DNS
ip addr show enp0s8
ip route show
cat /etc/resolv.conf

# Release lease cleanly (triggers DHCPRELEASE -> AVAILABLE in MySQL)
sudo dhclient -v -r enp0s8
```

### C. Cisco IOS Router (Dynamips in GNS3)

```text
Router> enable
Router# configure terminal
Router(config)# interface FastEthernet0/0
Router(config-if)# ip address dhcp
Router(config-if)# no shutdown
Router(config-if)# end
Router# show ip interface brief
Router# show dhcp lease
Router# release dhcp FastEthernet0/0
```

### D. VyOS Router / Host

```text
configure
set interfaces ethernet eth0 address dhcp
commit
save
exit
show dhcp client leases
release dhcp interface eth0
```

### E. Relayed Subnet Test (Optional `giaddr`)

If a router sits between the client VLAN (e.g., `192.168.60.0/24`) and the DHCP server subnet (`192.168.50.0/24`):

1. Insert a `subnets` row in MySQL for `192.168.60.0/24` and run `./scripts/run.sh pool-init lab-subnet-60 192.168.60.100 192.168.60.150`.
2. On Cisco IOS client-facing interface: `ip helper-address 192.168.50.10`.
3. `MySqlDhcpRepository.findSubnetForRequest()` matches `giaddr` automatically and `DhcpUdpServer` sends the reply back to `giaddr:67`.

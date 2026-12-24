package com.dhcp.server;

import com.dhcp.codec.DhcpCodecException;
import com.dhcp.codec.DhcpPacketCodec;
import com.dhcp.config.ServerConfig;
import com.dhcp.db.DhcpRepository;
import com.dhcp.lease.LeaseDecision;
import com.dhcp.lease.LeaseManager;
import com.dhcp.model.DhcpPacket;
import com.dhcp.util.NetworkUtils;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketException;
import java.util.Arrays;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Pure Java UDP server listening on port 67 (configurable) using {@link DatagramSocket}.
 * Enables SO_REUSEADDR and SO_BROADCAST, processes inbound packets on a worker pool,
 * and runs a scheduled lease expiration reaper.
 */
public final class DhcpUdpServer implements AutoCloseable {

    private static final Logger LOG = Logger.getLogger(DhcpUdpServer.class.getName());

    private final ServerConfig config;
    private final DhcpRepository repository;
    private final LeaseManager leaseManager;
    private final AtomicBoolean running = new AtomicBoolean(false);

    private DatagramSocket socket;
    private ExecutorService workerPool;
    private ScheduledExecutorService reaperScheduler;

    public DhcpUdpServer(ServerConfig config, DhcpRepository repository, LeaseManager leaseManager) {
        this.config = config;
        this.repository = repository;
        this.leaseManager = leaseManager;
    }

    public void start() throws IOException {
        if (!running.compareAndSet(false, true)) {
            return;
        }

        // Bind with SO_REUSEADDR + SO_BROADCAST before binding the port
        socket = new DatagramSocket(null);
        socket.setReuseAddress(true);
        socket.setBroadcast(true);
        InetSocketAddress bindAddr = new InetSocketAddress(config.getBindAddress(), config.getServerPort());
        socket.bind(bindAddr);

        workerPool = Executors.newFixedThreadPool(config.getWorkerThreads());
        reaperScheduler = Executors.newSingleThreadScheduledExecutor();
        reaperScheduler.scheduleAtFixedRate(
                this::runReaper,
                config.getReaperIntervalSeconds(),
                config.getReaperIntervalSeconds(),
                TimeUnit.SECONDS
        );

        String startMsg = "DHCP server listening on " + config.getBindAddress() + ":" + config.getServerPort()
                + " (serverId=" + config.getServerIdentifier()
                + ", clientPort=" + config.getClientPort()
                + ", broadcast=" + config.getBroadcastAddress() + ")";
        LOG.info(startMsg);
        repository.logEvent(null, "SERVER_START", null, null, config.getServerIdentifier(), null, null, startMsg);

        byte[] buffer = new byte[DhcpPacketCodec.MAX_UDP_PACKET_SIZE];
        while (running.get()) {
            DatagramPacket datagram = new DatagramPacket(buffer, buffer.length);
            try {
                socket.receive(datagram);
                byte[] payload = Arrays.copyOfRange(datagram.getData(), datagram.getOffset(),
                        datagram.getOffset() + datagram.getLength());
                InetAddress srcAddress = datagram.getAddress();
                int srcPort = datagram.getPort();
                workerPool.submit(() -> processDatagram(payload, srcAddress, srcPort));
            } catch (SocketException e) {
                if (running.get()) {
                    LOG.log(Level.SEVERE, "Socket error in DHCP receive loop", e);
                }
            }
        }
    }

    private void processDatagram(byte[] payload, InetAddress srcAddress, int srcPort) {
        try {
            DhcpPacket request = DhcpPacketCodec.decode(payload, payload.length);
            LOG.fine(() -> "RX " + request.getMessageType() + " from " + request.getClientMac()
                    + " (" + srcAddress.getHostAddress() + ":" + srcPort
                    + ", xid=" + NetworkUtils.toHexXid(request.getXid()) + ")");

            LeaseDecision decision = leaseManager.handlePacket(request);
            LOG.info(decision.getSummary());

            if (decision.hasResponse()) {
                sendReply(request, decision.getResponsePacket(), srcAddress, decision.isForceBroadcast());
            }
        } catch (DhcpCodecException e) {
            LOG.warning("Dropped malformed packet from " + srcAddress.getHostAddress()
                    + ":" + srcPort + " - " + e.getMessage());
        } catch (Exception e) {
            LOG.log(Level.SEVERE, "Unexpected error processing packet from " + srcAddress.getHostAddress(), e);
        }
    }

    private void sendReply(DhcpPacket request,
                           DhcpPacket response,
                           InetAddress srcAddress,
                           boolean forceBroadcast) throws DhcpCodecException, IOException {
        byte[] raw = DhcpPacketCodec.encode(response);
        InetAddress destination;
        int destPort;

        if (!NetworkUtils.isZeroIp(request.getGiaddr())) {
            // Relayed DHCP packet: reply back to relay agent on server port (67)
            destination = NetworkUtils.toInet4Address(request.getGiaddr());
            destPort = config.getServerPort();
        } else if (forceBroadcast || config.isForceBroadcastResponse() || request.isBroadcastFlagSet()) {
            // Standard Java DatagramSocket cannot emit raw L2 unicast frames to an unconfigured IP,
            // so broadcasting on UDP/68 ensures GNS3/Linux/VyOS/Cisco clients reliably receive replies.
            destination = NetworkUtils.toInet4Address(config.getBroadcastAddress());
            destPort = config.getClientPort();
        } else if (!NetworkUtils.isZeroIp(request.getCiaddr())
                && !NetworkUtils.isZeroIp(srcAddress.getHostAddress())) {
            // Client already owns an IP (RENEWING / REBINDING): unicast directly to ciaddr:68
            destination = NetworkUtils.toInet4Address(request.getCiaddr());
            destPort = config.getClientPort();
        } else {
            destination = NetworkUtils.toInet4Address(config.getBroadcastAddress());
            destPort = config.getClientPort();
        }

        DatagramPacket outPacket = new DatagramPacket(raw, raw.length, destination, destPort);
        // DatagramSocket.send() is thread-safe, but synchronizing makes logging/ordering deterministic
        synchronized (this) {
            if (socket != null && !socket.isClosed()) {
                socket.send(outPacket);
            }
        }
        LOG.fine(() -> "TX " + response.getMessageType() + " -> "
                + destination.getHostAddress() + ":" + destPort
                + " (yiaddr=" + response.getYiaddr() + ")");
    }

    private void runReaper() {
        try {
            int reaped = repository.reapExpiredLeases();
            if (reaped > 0) {
                LOG.info("Lease reaper updated " + reaped + " expired offer/lease record(s)");
            }
        } catch (Exception e) {
            LOG.log(Level.WARNING, "Lease reaper cycle failed: " + e.getMessage());
        }
    }

    @Override
    public void close() {
        if (!running.compareAndSet(true, false)) {
            return;
        }
        LOG.info("Shutting down DHCP server...");
        if (socket != null && !socket.isClosed()) {
            socket.close();
        }
        if (reaperScheduler != null) {
            reaperScheduler.shutdownNow();
        }
        if (workerPool != null) {
            workerPool.shutdown();
            try {
                if (!workerPool.awaitTermination(5, TimeUnit.SECONDS)) {
                    workerPool.shutdownNow();
                }
            } catch (InterruptedException e) {
                workerPool.shutdownNow();
                Thread.currentThread().interrupt();
            }
        }
        repository.logEvent(null, "SERVER_STOP", null, null, config.getServerIdentifier(), null, null,
                "DHCP server stopped cleanly");
    }
}

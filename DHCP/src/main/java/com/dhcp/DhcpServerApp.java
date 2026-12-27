package com.dhcp;

import com.dhcp.config.ServerConfig;
import com.dhcp.db.DatabaseManager;
import com.dhcp.db.DhcpRepository;
import com.dhcp.db.MySqlDhcpRepository;
import com.dhcp.lease.LeaseManager;
import com.dhcp.model.LeaseState;
import com.dhcp.server.DhcpUdpServer;

import java.nio.file.Path;
import java.util.Map;
import java.util.logging.ConsoleHandler;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.logging.SimpleFormatter;

/**
 * CLI entrypoint for the pure Java DHCP Server.
 *
 * Commands:
 *   start [configPath]                             Start the DHCP UDP server
 *   status [configPath] [subnetName]               Test DB and print lease state counts
 *   pool-init <configPath> <subnet> <start> <end>  Seed AVAILABLE IP range into MySQL
 */
public final class DhcpServerApp {

    private static final String DEFAULT_CONFIG = "config/dhcp.properties";

    private DhcpServerApp() {
    }

    public static void main(String[] args) {
        configureLogging();

        String command = args.length == 0 ? "start" : args[0].toLowerCase();
        try {
            switch (command) {
                case "start" -> runStart(args.length >= 2 ? args[1] : DEFAULT_CONFIG);
                case "status" -> runStatus(
                        args.length >= 2 ? args[1] : DEFAULT_CONFIG,
                        args.length >= 3 ? args[2] : null
                );
                case "pool-init" -> {
                    if (args.length < 5) {
                        System.err.println("Usage: pool-init <configPath> <subnetName> <startIp> <endIp>");
                        System.exit(1);
                    }
                    runPoolInit(args[1], args[2], args[3], args[4]);
                }
                case "help", "-h", "--help" -> printUsage();
                default -> {
                    System.err.println("Unknown command: " + command);
                    printUsage();
                    System.exit(1);
                }
            }
        } catch (Exception e) {
            System.err.println("Fatal error: " + e.getMessage());
            e.printStackTrace(System.err);
            System.exit(2);
        }
    }

    private static void runStart(String configPath) throws Exception {
        ServerConfig config = ServerConfig.load(Path.of(configPath));
        DatabaseManager db = new DatabaseManager(config);
        db.verifyConnectivity();

        DhcpRepository repository = new MySqlDhcpRepository(db);
        LeaseManager leaseManager = new LeaseManager(config, repository);
        DhcpUdpServer server = new DhcpUdpServer(config, repository, leaseManager);

        Runtime.getRuntime().addShutdownHook(new Thread(server::close, "dhcp-shutdown"));
        server.start();
    }

    private static void runStatus(String configPath, String subnetOverride) throws Exception {
        ServerConfig config = ServerConfig.load(Path.of(configPath));
        DatabaseManager db = new DatabaseManager(config);
        db.verifyConnectivity();

        String subnetName = subnetOverride != null ? subnetOverride : config.getDefaultSubnetName();
        DhcpRepository repository = new MySqlDhcpRepository(db);
        Map<LeaseState, Integer> counts = repository.getLeaseStateCounts(subnetName);

        System.out.println("MySQL connection OK: " + config.getDbUrl());
        System.out.println("Subnet: " + subnetName);
        int total = 0;
        for (Map.Entry<LeaseState, Integer> entry : counts.entrySet()) {
            System.out.printf("  %-10s : %d%n", entry.getKey(), entry.getValue());
            total += entry.getValue();
        }
        System.out.printf("  %-10s : %d%n", "TOTAL", total);
    }

    private static void runPoolInit(String configPath, String subnetName, String startIp, String endIp)
            throws Exception {
        ServerConfig config = ServerConfig.load(Path.of(configPath));
        DatabaseManager db = new DatabaseManager(config);
        db.verifyConnectivity();

        DhcpRepository repository = new MySqlDhcpRepository(db);
        int inserted = repository.initializePoolRange(subnetName, startIp, endIp);
        System.out.println("Initialized " + inserted + " new IP slot(s) in subnet '" + subnetName
                + "' (" + startIp + " - " + endIp + ")");
    }

    private static void configureLogging() {
        System.setProperty("java.util.logging.SimpleFormatter.format",
                "%1$tF %1$tT.%1$tL [%4$s] %3$s - %5$s%6$s%n");
        Logger root = Logger.getLogger("com.dhcp");
        root.setUseParentHandlers(false);
        root.setLevel(Level.INFO);
        ConsoleHandler handler = new ConsoleHandler();
        handler.setLevel(Level.INFO);
        handler.setFormatter(new SimpleFormatter());
        root.addHandler(handler);
    }

    private static void printUsage() {
        System.out.println("""
                Pure Java DHCP Server (RFC 2131 + MySQL JDBC)

                Usage:
                  java -cp "out:<mysql-connector-j.jar>" com.dhcp.DhcpServerApp <command> [args]

                Commands:
                  start [configPath]                             Start UDP/67 server (default: config/dhcp.properties)
                  status [configPath] [subnetName]               Verify MySQL connection and print lease state summary
                  pool-init <configPath> <subnet> <start> <end>  Insert AVAILABLE IPv4 addresses into ip_leases
                  help                                           Show this help text
                """);
    }
}

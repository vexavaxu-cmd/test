package com.dhcp.config;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/**
 * Loads and validates DHCP server configuration from a properties file
 * with optional environment variable overrides for database credentials.
 */
public final class ServerConfig {

    private final String bindAddress;
    private final int serverPort;
    private final int clientPort;
    private final String serverIdentifier;
    private final String broadcastAddress;
    private final String defaultSubnetName;
    private final int workerThreads;
    private final int reaperIntervalSeconds;
    private final boolean forceBroadcastResponse;
    private final boolean unicastArpEnabled;
    private final String networkInterface;

    private final String dbUrl;
    private final String dbUsername;
    private final String dbPassword;

    private ServerConfig(Properties props) {
        this.bindAddress = get(props, "server.bind.address", "0.0.0.0");
        this.serverPort = getInt(props, "server.port", 67);
        this.clientPort = getInt(props, "client.port", 68);
        this.serverIdentifier = getRequired(props, "server.identifier");
        this.broadcastAddress = get(props, "server.broadcast.address", "255.255.255.255");
        this.defaultSubnetName = get(props, "server.default.subnet", "lab-subnet-50");
        this.workerThreads = Math.max(2, getInt(props, "server.worker.threads", 8));
        this.reaperIntervalSeconds = Math.max(5, getInt(props, "server.reaper.interval.seconds", 30));
        this.forceBroadcastResponse = Boolean.parseBoolean(
                get(props, "server.force.broadcast", "false"));
        this.unicastArpEnabled = Boolean.parseBoolean(
                get(props, "server.unicast.arp", "true"));
        this.networkInterface = get(props, "server.interface", "");

        this.dbUrl = envOrProp(props, "DHCP_DB_URL", "db.url");
        this.dbUsername = envOrProp(props, "DHCP_DB_USER", "db.username");
        this.dbPassword = envOrPropAllowEmpty(props, "DHCP_DB_PASSWORD", "db.password");
    }

    public static ServerConfig load(Path configPath) throws IOException {
        Properties props = new Properties();
        try (InputStream in = Files.newInputStream(configPath)) {
            props.load(in);
        }
        return new ServerConfig(props);
    }

    public static ServerConfig fromProperties(Properties props) {
        return new ServerConfig(props);
    }

    private static String get(Properties props, String key, String defaultValue) {
        String value = props.getProperty(key);
        if (value == null || value.isBlank()) {
            return defaultValue;
        }
        return value.trim();
    }

    private static String getRequired(Properties props, String key) {
        String value = props.getProperty(key);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("Missing required configuration key: " + key);
        }
        return value.trim();
    }

    private static int getInt(Properties props, String key, int defaultValue) {
        String value = props.getProperty(key);
        if (value == null || value.isBlank()) {
            return defaultValue;
        }
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Invalid integer for key " + key + ": " + value, e);
        }
    }

    private static String envOrProp(Properties props, String envKey, String propKey) {
        String envVal = System.getenv(envKey);
        if (envVal != null && !envVal.isBlank()) {
            return envVal.trim();
        }
        return getRequired(props, propKey);
    }

    private static String envOrPropAllowEmpty(Properties props, String envKey, String propKey) {
        String envVal = System.getenv(envKey);
        if (envVal != null) {
            return envVal;
        }
        String propVal = props.getProperty(propKey);
        return propVal == null ? "" : propVal;
    }

    public String getBindAddress() {
        return bindAddress;
    }

    public int getServerPort() {
        return serverPort;
    }

    public int getClientPort() {
        return clientPort;
    }

    public String getServerIdentifier() {
        return serverIdentifier;
    }

    public String getBroadcastAddress() {
        return broadcastAddress;
    }

    public String getDefaultSubnetName() {
        return defaultSubnetName;
    }

    public int getWorkerThreads() {
        return workerThreads;
    }

    public int getReaperIntervalSeconds() {
        return reaperIntervalSeconds;
    }

    public boolean isForceBroadcastResponse() {
        return forceBroadcastResponse;
    }

    public boolean isUnicastArpEnabled() {
        return unicastArpEnabled;
    }

    public String getNetworkInterface() {
        return networkInterface;
    }

    public String getDbUrl() {
        return dbUrl;
    }

    public String getDbUsername() {
        return dbUsername;
    }

    public String getDbPassword() {
        return dbPassword;
    }
}

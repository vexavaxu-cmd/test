#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
OUT_DIR="${ROOT_DIR}/out/main"

if [[ ! -d "${OUT_DIR}" ]]; then
    echo "Build output not found; running scripts/build.sh first..."
    "${ROOT_DIR}/scripts/build.sh"
fi

# Locate MySQL Connector/J JAR
MYSQL_JAR="${MYSQL_CONNECTOR_JAR:-}"
if [[ -z "${MYSQL_JAR}" ]]; then
    if [[ -d "${ROOT_DIR}/lib" ]]; then
        MYSQL_JAR="$(find "${ROOT_DIR}/lib" -maxdepth 1 -name "mysql-connector-*.jar" | head -n 1 || true)"
    fi
fi
if [[ -z "${MYSQL_JAR}" && -f "/usr/share/java/mysql-connector-java.jar" ]]; then
    MYSQL_JAR="/usr/share/java/mysql-connector-java.jar"
fi
if [[ -z "${MYSQL_JAR}" && -f "/usr/share/java/mysql-connector-j.jar" ]]; then
    MYSQL_JAR="/usr/share/java/mysql-connector-j.jar"
fi

if [[ -z "${MYSQL_JAR}" ]]; then
    echo "ERROR: MySQL Connector/J JAR not found."
    echo "Install it via: sudo apt update && sudo apt install -y libmysql-java"
    echo "Or copy mysql-connector-j-*.jar into ${ROOT_DIR}/lib/ or export MYSQL_CONNECTOR_JAR=/path/to.jar"
    exit 1
fi

COMMAND="${1:-start}"
if [[ $# -gt 0 ]]; then
    shift
fi

CONFIG_FILE="${CONFIG_FILE:-${ROOT_DIR}/config/dhcp.properties}"

echo "Using MySQL driver: ${MYSQL_JAR}"
echo "Using config file : ${CONFIG_FILE}"

# UDP port 67 requires root privileges or CAP_NET_BIND_SERVICE on Java binary
exec java -cp "${OUT_DIR}:${MYSQL_JAR}" com.dhcp.DhcpServerApp "${COMMAND}" "${CONFIG_FILE}" "$@"

#!/bin/bash
set -e
SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
cd "$SCRIPT_DIR"

JAVA_CMD="${JAVA_HOME:+$JAVA_HOME/bin/}java"
if ! command -v "$JAVA_CMD" >/dev/null 2>&1; then
    echo "ERROR: java command not found. Configure JAVA_HOME or PATH with JDK 17+."
    exit 1
fi

JAVA_MAJOR=$("$JAVA_CMD" -version 2>&1 | awk -F '[\".]' '/version/ {print ($2 == 1 ? $3 : $2)}')
if [ -z "$JAVA_MAJOR" ] || [ "$JAVA_MAJOR" -lt 17 ]; then
    echo "ERROR: JDK 17+ is required, current version: $("$JAVA_CMD" -version 2>&1 | head -n 1)"
    exit 1
fi

JAR="$SCRIPT_DIR/resource-loader.jar"
if [ ! -f "$JAR" ]; then
    echo "ERROR: resource-loader.jar not found"
    echo "Build: mvn clean package -DskipTests && cp target/resource-loader.jar ."
    exit 1
fi

PID_FILE="$SCRIPT_DIR/resource-loader.pid"
is_loader_process() {
    local pid="$1"
    [ -r "/proc/$pid/cmdline" ] && tr '\0' ' ' < "/proc/$pid/cmdline" | grep -F -- "$JAR" >/dev/null
}

if [ -f "$PID_FILE" ]; then
    PID="$(cat "$PID_FILE")"
    if kill -0 "$PID" 2>/dev/null; then
        if is_loader_process "$PID"; then
            echo "Already running (PID=$PID). Stop first: ./stop.sh"
            exit 1
        fi
        echo "ERROR: PID file points to another process (PID=$PID). Inspect and remove $PID_FILE manually."
        exit 1
    fi
    rm -f "$PID_FILE"
fi

# Heap = 30% (small heap, memory loading uses Direct Memory off-heap)
detect_total_kb() {
    local total_kb limit_bytes limit_kb
    total_kb=$(grep MemTotal /proc/meminfo | awk '{print $2}')

    if [ -r /sys/fs/cgroup/memory.max ]; then
        limit_bytes=$(cat /sys/fs/cgroup/memory.max)
    elif [ -r /sys/fs/cgroup/memory/memory.limit_in_bytes ]; then
        limit_bytes=$(cat /sys/fs/cgroup/memory/memory.limit_in_bytes)
    else
        limit_bytes=""
    fi

    if [ -n "$limit_bytes" ] && [ "$limit_bytes" != "max" ]; then
        case "$limit_bytes" in
            ''|*[!0-9]*)
                limit_bytes=""
                ;;
        esac
    fi

    if [ -n "$limit_bytes" ] && [ "$limit_bytes" -gt 0 ] 2>/dev/null; then
        limit_kb=$((limit_bytes / 1024))
        if [ "$limit_kb" -gt 0 ] && [ "$limit_kb" -lt "$total_kb" ]; then
            total_kb="$limit_kb"
        fi
    fi

    echo "$total_kb"
}

TOTAL_KB=$(detect_total_kb)
HEAP_MB=$((TOTAL_KB * 30 / 100 / 1024))
# Direct memory = 60% of total for off-heap allocation
DIRECT_MB=$((TOTAL_KB * 60 / 100 / 1024))

# Store fill files under the project directory for predictable behavior
FILL_DIR="$SCRIPT_DIR/resource-loader-fill"

echo "=== ResourceLoader ==="
echo "Heap: ${HEAP_MB}MB | Fill: $FILL_DIR"
echo "Extra args: $@"

nohup "$JAVA_CMD" -Xms256m -Xmx${HEAP_MB}m -XX:MaxDirectMemorySize=${DIRECT_MB}m -XX:+UseG1GC \
    -jar "$JAR" \
    --loader.fill-dir="$FILL_DIR" \
    "$@" >> "$SCRIPT_DIR/resource-loader.log" 2>&1 &

echo $! > "$PID_FILE"
sleep 2

if kill -0 "$(cat "$PID_FILE")" 2>/dev/null; then
    echo "Started PID=$(cat "$PID_FILE")"
    echo "API:  curl http://localhost:9090/api/status"
    echo "Log:  tail -f $SCRIPT_DIR/resource-loader.log"
    echo "Stop: ./stop.sh"
else
    echo "ERROR: Failed to start. Check resource-loader.log"
    rm -f "$PID_FILE"
    exit 1
fi

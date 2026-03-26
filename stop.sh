#!/bin/bash
SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
PID_FILE="$SCRIPT_DIR/resource-loader.pid"
JAR="$SCRIPT_DIR/resource-loader.jar"

is_loader_process() {
    local pid="$1"
    [ -r "/proc/$pid/cmdline" ] && tr '\0' ' ' < "/proc/$pid/cmdline" | grep -F -- "$JAR" >/dev/null
}

if [ ! -f "$PID_FILE" ]; then
    echo "PID file not found."
    exit 1
fi

PID=$(cat "$PID_FILE")
if ! kill -0 "$PID" 2>/dev/null; then
    echo "Process $PID not running."
    rm -f "$PID_FILE"
    exit 0
fi

if ! is_loader_process "$PID"; then
    echo "PID $PID is not resource-loader.jar. Refusing to stop an unrelated process."
    exit 1
fi

echo "Stopping ResourceLoader (PID=$PID)..."
kill "$PID"

for i in $(seq 1 30); do
    if ! kill -0 "$PID" 2>/dev/null; then
        echo "Stopped."
        rm -f "$PID_FILE"
        exit 0
    fi
    sleep 1
done

echo "Force killing..."
kill -9 "$PID" 2>/dev/null
rm -f "$PID_FILE"
echo "Killed. Check fill-dir for residual files."

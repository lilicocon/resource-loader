#!/bin/bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
DISK_PATH="${1:-$SCRIPT_DIR/resource-loader-fill}"

if [ ! -e "$DISK_PATH" ]; then
    DISK_PATH="$(dirname "$DISK_PATH")"
fi

if [ ! -e "$DISK_PATH" ]; then
    echo "ERROR: disk path does not exist: $DISK_PATH"
    exit 1
fi

read_cpu_sample() {
    awk '/^cpu / {
        idle = $5 + $6;
        total = 0;
        for (i = 2; i <= NF; i++) {
            total += $i;
        }
        print total, idle;
        exit;
    }' /proc/stat
}

read_positive_number() {
    local path="$1"
    if [ ! -r "$path" ]; then
        return 1
    fi

    local value
    value="$(tr -d '[:space:]' < "$path")"
    if [ -z "$value" ] || [ "$value" = "max" ]; then
        return 1
    fi

    case "$value" in
        ''|*[!0-9]*)
            return 1
            ;;
    esac

    if [ "$value" -le 0 ]; then
        return 1
    fi

    echo "$value"
}

read_mem_total_kb() {
    grep MemTotal /proc/meminfo | awk '{print $2}'
}

read_mem_available_kb() {
    grep MemAvailable /proc/meminfo | awk '{print $2}'
}

read_effective_mem_kb() {
    local host_total_kb limit_bytes limit_kb
    host_total_kb="$(read_mem_total_kb)"
    limit_bytes="$(read_positive_number /sys/fs/cgroup/memory.max || true)"
    if [ -z "$limit_bytes" ]; then
        limit_bytes="$(read_positive_number /sys/fs/cgroup/memory/memory.limit_in_bytes || true)"
    fi

    if [ -n "$limit_bytes" ]; then
        limit_kb=$((limit_bytes / 1024))
        if [ "$limit_kb" -gt 0 ] && [ "$limit_kb" -lt "$host_total_kb" ]; then
            echo "$limit_kb"
            return
        fi
    fi

    echo "$host_total_kb"
}

read_effective_mem_used_kb() {
    local host_total_kb host_available_kb host_used_kb usage_bytes usage_kb
    host_total_kb="$(read_mem_total_kb)"
    host_available_kb="$(read_mem_available_kb)"
    host_used_kb=$((host_total_kb - host_available_kb))

    usage_bytes="$(read_positive_number /sys/fs/cgroup/memory.current || true)"
    if [ -z "$usage_bytes" ]; then
        usage_bytes="$(read_positive_number /sys/fs/cgroup/memory/memory.usage_in_bytes || true)"
    fi

    if [ -n "$usage_bytes" ]; then
        usage_kb=$((usage_bytes / 1024))
        echo "$usage_kb"
        return
    fi

    echo "$host_used_kb"
}

format_percent() {
    awk -v value="$1" 'BEGIN { printf "%.2f", value }'
}

read total1 idle1 < <(read_cpu_sample)
sleep 1
read total2 idle2 < <(read_cpu_sample)

cpu_usage="$(awk -v total1="$total1" -v idle1="$idle1" -v total2="$total2" -v idle2="$idle2" '
BEGIN {
    total_delta = total2 - total1;
    idle_delta = idle2 - idle1;
    if (total_delta <= 0) {
        print 0;
        exit;
    }
    usage = (1 - idle_delta / total_delta) * 100;
    if (usage < 0) usage = 0;
    if (usage > 100) usage = 100;
    print usage;
}')"

mem_total_kb="$(read_effective_mem_kb)"
mem_used_kb="$(read_effective_mem_used_kb)"
mem_usage="$(awk -v used="$mem_used_kb" -v total="$mem_total_kb" '
BEGIN {
    if (total <= 0) {
        print 0;
        exit;
    }
    usage = used / total * 100;
    if (usage < 0) usage = 0;
    if (usage > 100) usage = 100;
    print usage;
}')"

disk_usage="$(df -P "$DISK_PATH" | awk 'NR==2 { gsub("%", "", $5); print $5 + 0 }')"
disk_mount="$(df -P "$DISK_PATH" | awk 'NR==2 { print $6 }')"

echo "时间: $(date '+%F %T')"
echo "CPU 使用率: $(format_percent "$cpu_usage")%"
echo "内存使用率: $(format_percent "$mem_usage")% (total=${mem_total_kb}KB used=${mem_used_kb}KB)"
echo "磁盘使用率: $(format_percent "$disk_usage")% (path=$DISK_PATH mount=$disk_mount)"

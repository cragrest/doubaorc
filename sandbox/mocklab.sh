#!/usr/bin/env bash
# 隔离实验台：本机起一个 ntfy 兼容服务端 + 一台假手机，两端都不出网。
#
#   bash sandbox/mocklab.sh up            # 后台拉起，通道固定为 rcLAB01
#   bash sandbox/mocklab.sh doctor        # 体检：能不能发、假手机在不在
#   bash sandbox/mocklab.sh dump          # 跑一次 ui_dump，看回传的控件树
#   bash sandbox/mocklab.sh down
#
# 只要能这里跑通、真机跑不通，问题就在手机那一侧（通道填错、服务没开、无障碍没开、
# 厂商杀后台），而不在协议或命令行。
set -u
cd "$(dirname "$0")" || exit 1

PORT="${PORT:-8765}"
TOPIC="${TOPIC:-rcLAB01}"
KEY="${KEY:-labkey0}"
CHANNEL="127.0.0.1:${PORT}/${TOPIC}#${KEY}"
LOG="${LOG:-/tmp/mocklab}"

up() {
    down
    mkdir -p "$LOG"
    setsid nohup python3 mock_ntfy.py --port "$PORT" > "$LOG/ntfy.log" 2>&1 < /dev/null &
    disown
    sleep 1
    setsid nohup python3 mock_device.py "http://127.0.0.1:${PORT}/${TOPIC}#${KEY}" \
        > "$LOG/device.log" 2>&1 < /dev/null &
    disown
    sleep 1
    echo "通道：$CHANNEL"
    echo "日志：$LOG/ntfy.log  $LOG/device.log"
}

down() {
    pkill -f "mock_device.py.*${PORT}" >/dev/null 2>&1
    pkill -f "mock_ntfy.py.*${PORT}" >/dev/null 2>&1
    sleep 0.3
}

case "${1:-up}" in
    up) up ;;
    down) down ;;
    doctor) python3 ntfy_client.py "$CHANNEL" doctor ;;
    dump) python3 ntfy_client.py "$CHANNEL" run "读界面元素" \
            '[{"action":"ui_dump","args":{"filter":"clickable","limit":30}}]' \
            --no-route --ack-timeout 20 --timeout 40 ;;
    *) echo "用法：$0 {up|down|doctor|dump}" ;;
esac

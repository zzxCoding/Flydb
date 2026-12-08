#!/bin/sh
# 将本脚本放在 Linux 上 Flydb 发行包的 bin/ 目录下。

set +x
set -eu
umask 077

fail() {
    printf '%s\n' "$*" >&2
    exit 1
}

action=${1:-help}
case "$action" in
    start) [ "$#" -le 2 ] || fail "用法：sh bin/flydb-service.sh start [清单路径]" ;;
    stop|status|logs) [ "$#" -eq 1 ] || fail "用法：sh bin/flydb-service.sh $action" ;;
    -h|--help|help)
        printf '%s\n' "用法：sh bin/flydb-service.sh start [清单路径] | stop | status | logs"
        exit 0
        ;;
    *) fail "未知操作：$action，支持 start、stop、status、logs" ;;
esac

bin_dir=$(CDPATH='' cd -- "$(dirname -- "$0")" && pwd)
cd "$bin_dir/.."
state_dir=${FLYDB_SERVICE_STATE_DIR:-"$PWD/team-state"}
catalog=${2:-"$PWD/conf/team.json"}
port=${FLYDB_SERVICE_PORT:-8822}
pid_file="$state_dir/flydb-service.pid"
log_file="$state_dir/flydb-service.log"

if [ "$action" = logs ]; then
    [ -f "$log_file" ] || fail "日志尚未生成：$log_file"
    exec tail -n 60 "$log_file"
fi

[ -r /proc/sys/kernel/random/boot_id ] || fail "此脚本需要 Linux 的 /proc"
command -v flock >/dev/null 2>&1 || fail "缺少 flock，请安装 util-linux"
boot_id=$(cat /proc/sys/kernel/random/boot_id)
mkdir -p "$state_dir"
exec 9>"$state_dir/flydb-service.lock"
flock -n 9 || fail "另一个 Flydb 启停操作正在进行"

process_start() {
    # 去掉进程名后，第 20 列是 Linux 记录的进程启动时间。退出后的僵尸进程视为已停止。
    awk '{ sub(/^.*\) /, ""); if ($1 != "Z") print $20 }' "/proc/$1/stat" 2>/dev/null
}

running() {
    [ -r "$pid_file" ] || return 1
    read -r pid recorded_boot recorded_start < "$pid_file" || return 1
    case "$pid" in ''|0|1|*[!0-9]*) return 1 ;; esac
    [ "$recorded_boot" = "$boot_id" ] && [ -n "$recorded_start" ] &&
        [ "$(process_start "$pid")" = "$recorded_start" ]
}

load_admin_key() {
    # 已注入的密钥优先，否则依次读取原文件和首次部署时生成的文件。
    [ -z "${TEAM_ADMIN_KEY:-}" ] || return 0
    key_dir="$HOME/.flydb-secrets"
    for key_file in "$key_dir/team-admin.key" "$key_dir/team-admin-bootstrap.key"; do
        [ -f "$key_file" ] && [ -r "$key_file" ] || continue
        admin_key=$(cat "$key_file")
        if [ "${#admin_key}" -ge 32 ]; then
            TEAM_ADMIN_KEY=$admin_key
            export TEAM_ADMIN_KEY
            return 0
        fi
    done
    # 自定义身份清单也由 Flydb 自身校验。
    return 0
}

case "$action" in
    start)
        if running; then
            printf 'Flydb 进程已运行（PID %s）\n' "$pid"
            exit 0
        fi
        [ -f "$catalog" ] && [ -r "$catalog" ] || fail "无法读取清单：$catalog"
        load_admin_key
        touch "$log_file"
        log_offset=$(wc -c < "$log_file")
        set -- serve --catalog "$catalog" --state-dir "$state_dir" --port "$port"
        if [ -n "${FLYDB_SERVICE_BIND:-}" ]; then
            set -- "$@" --bind "$FLYDB_SERVICE_BIND"
        fi
        # 子进程关闭启停锁，并在 SSH 退出后继续运行。
        nohup sh "$bin_dir/flydb" "$@" \
            >> "$log_file" 2>&1 < /dev/null 9>&- &
        pid=$!
        started=$(process_start "$pid") || started=
        [ -n "$started" ] || fail "Flydb 进程已退出，请运行 logs 查看日志"
        printf '%s %s %s\n' "$pid" "$boot_id" "$started" > "$pid_file"
        elapsed=0
        while [ "$elapsed" -lt 15 ]; do
            if ! running; then
                rm -f -- "$pid_file"
                fail "Flydb 启动失败，请运行 logs 查看日志：$log_file"
            fi
            listener=$(tail -c "+$((log_offset + 1))" "$log_file" |
                awk '/^Flydb / && $NF ~ /^http:\/\/[0-9.]+:[0-9]+$/ { print $NF; exit }')
            if [ -n "$listener" ]; then
                printf 'Flydb 已启动（PID %s）%s/\n' "$pid" "$listener"
                printf '日志 %s\n' "$log_file"
                exit 0
            fi
            sleep 1
            elapsed=$((elapsed + 1))
        done
        fail "Flydb 进程仍在运行，尚未确认服务监听，请运行 logs 查看进度"
        ;;
    status)
        if running; then
            printf 'Flydb 进程运行中（PID %s）\n' "$pid"
        else
            printf '%s\n' "脚本启动的 Flydb 未运行"
            exit 1
        fi
        ;;
    stop)
        if running; then
            kill -TERM "$pid"
            # 等待服务完成关闭，超时后保留进程记录供再次检查。
            elapsed=0
            while running; do
                [ "$elapsed" -lt 30 ] || fail "Flydb 仍在关闭，请稍后运行 status 检查"
                sleep 1
                elapsed=$((elapsed + 1))
            done
        fi
        rm -f -- "$pid_file"
        printf '%s\n' "Flydb 已停止"
        ;;
esac

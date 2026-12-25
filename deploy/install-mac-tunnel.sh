#!/usr/bin/env bash
# Mac → EC2 SSH 역방향 터널을 로그인할 때마다 자동으로 켜지는 서비스(launchd)로 설치한다.
# Colab 이 꺼져 있을 때 EC2 가 Mac 의 Ollama(bge-m3)로 질문을 임베딩해서 벡터 검색을 하도록 (MacVectorSearch).
#
#   EC2 의 127.0.0.1:11435  ──(SSH 터널)──▶  Mac 의 127.0.0.1:11434 (Ollama)
#
#   deploy/install-mac-tunnel.sh              서비스 설치 → (다시) 시작, EC2 sshd 에 끊긴 연결 정리 설정
#   deploy/install-mac-tunnel.sh --uninstall  서비스 끄고 등록 해제
#
# 필요: ~/.ssh/config 의 Host ragtest (키 파일, 암호 없이 접속), Mac 의 Ollama 서비스(ragbatch 의 install-mac.sh 가 설치)
# 터널은 EC2 안(127.0.0.1)에서만 열린다. 인터넷에는 아무 포트도 새로 열리지 않는다.
set -euo pipefail

NAME=com.ragtest.mac-tunnel
HOST="${TUNNEL_HOST:-ragtest}"
REMOTE_PORT="${TUNNEL_REMOTE_PORT:-11435}"
LOCAL_PORT="${TUNNEL_LOCAL_PORT:-11434}"
AGENTS="$HOME/Library/LaunchAgents"
LOGS="$HOME/Library/Logs"
UID_NUM="$(id -u)"

unload() {
  launchctl bootout "gui/$UID_NUM/$NAME" 2>/dev/null || true
  # bootout 은 바로 돌아오지만 서비스가 내려가는 데 시간이 걸린다. 다 내려가기 전에 bootstrap 하면 "5: Input/output error"
  for _ in $(seq 1 30); do
    launchctl print "gui/$UID_NUM/$NAME" >/dev/null 2>&1 || break
    sleep 1
  done
}

if [ "${1:-}" = "--uninstall" ]; then
  unload
  rm -f "$AGENTS/$NAME.plist"
  echo "==> 터널 서비스 해제 완료"
  exit 0
fi

echo "==> EC2($HOST) 접속 확인"
ssh -o BatchMode=yes -o ConnectTimeout=10 "$HOST" true

echo "==> EC2 sshd: 응답 없는 연결을 90초 안에 끊도록 설정 (Mac 이 잠자기로 끊긴 뒤 포트가 묶여 있지 않게)"
ssh -o BatchMode=yes "$HOST" 'sudo tee /etc/ssh/sshd_config.d/60-ragtest-tunnel.conf >/dev/null <<CONF
# Mac → EC2 역방향 터널(com.ragtest.mac-tunnel)이 끊기면 남은 세션을 빨리 정리한다
ClientAliveInterval 30
ClientAliveCountMax 3
CONF
sudo sshd -t && sudo systemctl reload ssh'

echo "==> launchd 서비스 등록"
mkdir -p "$AGENTS" "$LOGS"
cat > "$AGENTS/$NAME.plist" <<PLIST
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0"><dict>
  <key>Label</key><string>$NAME</string>
  <key>ProgramArguments</key><array>
    <string>/usr/bin/ssh</string><string>-N</string>
    <string>-o</string><string>BatchMode=yes</string>
    <string>-o</string><string>ExitOnForwardFailure=yes</string>
    <string>-o</string><string>ServerAliveInterval=30</string>
    <string>-o</string><string>ServerAliveCountMax=3</string>
    <string>-o</string><string>ConnectTimeout=10</string>
    <string>-R</string><string>127.0.0.1:$REMOTE_PORT:127.0.0.1:$LOCAL_PORT</string>
    <string>$HOST</string>
  </array>
  <key>RunAtLoad</key><true/>
  <!-- 끊기면(잠자기, 네트워크 변경) 30초 뒤 다시 연결 -->
  <key>KeepAlive</key><true/>
  <key>ThrottleInterval</key><integer>30</integer>
  <key>StandardOutPath</key><string>$LOGS/mac-tunnel.log</string>
  <key>StandardErrorPath</key><string>$LOGS/mac-tunnel.log</string>
</dict></plist>
PLIST

unload
launchctl bootstrap "gui/$UID_NUM" "$AGENTS/$NAME.plist"

echo "==> 터널 확인 (EC2 에서 Mac 의 Ollama 호출)"
for _ in $(seq 1 15); do
  if ssh -o BatchMode=yes "$HOST" "curl -s -m 3 -o /dev/null -w '%{http_code}' http://127.0.0.1:$REMOTE_PORT/api/tags" 2>/dev/null | grep -q 200; then
    echo "==> 완료: EC2 127.0.0.1:$REMOTE_PORT → Mac 127.0.0.1:$LOCAL_PORT. 로그: $LOGS/mac-tunnel.log"
    exit 0
  fi
  sleep 2
done
echo "터널이 아직 응답하지 않습니다. 로그를 확인하세요: $LOGS/mac-tunnel.log"
exit 1

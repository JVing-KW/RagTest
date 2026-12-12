#!/usr/bin/env bash
# EC2 최초 1회 설정. Ubuntu 와 Amazon Linux 2023 을 지원한다.
# 직접 실행하지 않고, 로컬에서 `deploy/deploy.sh --setup` 으로 실행하면 이 파일과 설정 파일을 올린 뒤 EC2에서 실행한다.
# 여러 번 실행해도 안전하다.
set -euo pipefail

SRC_DIR="$(cd "$(dirname "$0")" && pwd)"   # ragtest.service, nginx-ragtest.conf 가 있는 폴더
APP_DIR=/opt/ragtest                        # jar, .env
WEB_DIR=/usr/share/nginx/ragtest            # Vue 빌드 결과
APP_USER="$(id -un)"                        # 접속한 사용자 (ubuntu / ec2-user)로 백엔드를 실행한다

# shellcheck disable=SC1091
. /etc/os-release
echo "==> OS: ${PRETTY_NAME}, 사용자: ${APP_USER}"

echo "==> 패키지 설치: Java 21, nginx, rsync"
case "$ID" in
  ubuntu|debian)
    sudo apt-get update -qq
    sudo DEBIAN_FRONTEND=noninteractive apt-get install -y -qq openjdk-21-jre-headless nginx rsync curl
    ;;
  amzn|rhel|fedora|centos|rocky|almalinux)
    sudo dnf install -y -q java-21-amazon-corretto-headless nginx rsync
    ;;
  *)
    echo "!! 지원하지 않는 OS 입니다: $ID (Ubuntu 또는 Amazon Linux 2023 을 쓰세요)"; exit 1 ;;
esac

echo "==> 폴더 준비"
sudo mkdir -p "$APP_DIR" "$WEB_DIR"
sudo chown "$APP_USER:$APP_USER" "$APP_DIR" "$WEB_DIR"

# 메모리가 2GB 미만(t2/t3.micro 등)이면 Spring Boot 가 메모리 부족으로 죽을 수 있어 swap 2GB 를 만든다.
MEM_MB=$(awk '/MemTotal/ {print int($2/1024)}' /proc/meminfo)
if [ "$MEM_MB" -lt 1800 ] && ! swapon --show | grep -q /swapfile; then
  echo "==> 메모리 ${MEM_MB}MB: swap 2GB 생성"
  sudo dd if=/dev/zero of=/swapfile bs=1M count=2048 status=none
  sudo chmod 600 /swapfile
  sudo mkswap /swapfile >/dev/null
  sudo swapon /swapfile
  grep -q '^/swapfile' /etc/fstab || echo '/swapfile none swap sw 0 0' | sudo tee -a /etc/fstab >/dev/null
fi

echo "==> systemd 서비스 등록"
sed "s/__APP_USER__/$APP_USER/" "$SRC_DIR/ragtest.service" | sudo tee /etc/systemd/system/ragtest.service >/dev/null
sudo systemctl daemon-reload
sudo systemctl enable ragtest >/dev/null

echo "==> nginx 설정"
sudo cp "$SRC_DIR/nginx-ragtest.conf" /etc/nginx/conf.d/ragtest.conf
# 기본 사이트가 80 포트의 default_server 를 차지하면 우리 설정과 겹치므로 끈다.
if [ -e /etc/nginx/sites-enabled/default ]; then
  # Ubuntu: 기본 사이트 링크만 지운다 (원본은 sites-available/default 에 남아 있음)
  sudo rm -f /etc/nginx/sites-enabled/default
fi
if grep -q 'default_server' /etc/nginx/nginx.conf; then
  # Amazon Linux: nginx.conf 안의 기본 server 블록에서 default_server 를 뗀다 (원본은 nginx.conf.bak)
  sudo sed -i.bak 's/ default_server//g' /etc/nginx/nginx.conf
fi
sudo nginx -t
sudo systemctl enable nginx >/dev/null
sudo systemctl restart nginx

echo "==> 완료"
java -version 2>&1 | head -1
[ -f "$APP_DIR/.env" ] || echo "!! $APP_DIR/.env 가 아직 없습니다. 'deploy/deploy.sh --env' 로 올리세요."

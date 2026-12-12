#!/usr/bin/env bash
# EC2 최초 1회 설정 (Amazon Linux 2023).
# 직접 실행하지 않고, 로컬에서 `deploy/deploy.sh --setup` 으로 실행하면 이 파일과 설정 파일을 올린 뒤 EC2에서 실행한다.
# 여러 번 실행해도 안전하다.
set -euo pipefail

SRC_DIR="$(cd "$(dirname "$0")" && pwd)"   # ragtest.service, nginx-ragtest.conf 가 있는 폴더
APP_DIR=/opt/ragtest                        # jar, .env
WEB_DIR=/usr/share/nginx/ragtest            # Vue 빌드 결과

echo "==> 패키지 설치: Java 21(Corretto), nginx, rsync"
sudo dnf install -y -q java-21-amazon-corretto-headless nginx rsync

echo "==> 폴더 준비"
sudo mkdir -p "$APP_DIR" "$WEB_DIR"
sudo chown ec2-user:ec2-user "$APP_DIR" "$WEB_DIR"

# 메모리가 2GB 미만(t3.micro 등)이면 Spring Boot 가 메모리 부족으로 죽을 수 있어 swap 2GB 를 만든다.
MEM_MB=$(awk '/MemTotal/ {print int($2/1024)}' /proc/meminfo)
if [ "$MEM_MB" -lt 1800 ] && ! swapon --show | grep -q /swapfile; then
  echo "==> 메모리 ${MEM_MB}MB: swap 2GB 생성"
  sudo dd if=/dev/zero of=/swapfile bs=1M count=2048 status=none
  sudo chmod 600 /swapfile
  sudo mkswap /swapfile >/dev/null
  sudo swapon /swapfile
  grep -q '^/swapfile' /etc/fstab || echo '/swapfile swap swap defaults 0 0' | sudo tee -a /etc/fstab >/dev/null
fi

echo "==> systemd 서비스 등록"
sudo cp "$SRC_DIR/ragtest.service" /etc/systemd/system/ragtest.service
sudo systemctl daemon-reload
sudo systemctl enable ragtest >/dev/null

echo "==> nginx 설정"
sudo cp "$SRC_DIR/nginx-ragtest.conf" /etc/nginx/conf.d/ragtest.conf
# 기본 nginx.conf 에 default_server 가 있으면 우리 설정과 겹치므로 뗀다 (원본은 nginx.conf.bak 으로 보관)
if grep -q 'default_server' /etc/nginx/nginx.conf; then
  sudo sed -i.bak 's/ default_server//g' /etc/nginx/nginx.conf
fi
sudo nginx -t
sudo systemctl enable nginx >/dev/null
sudo systemctl restart nginx

echo "==> 완료"
java -version 2>&1 | head -1
[ -f "$APP_DIR/.env" ] || echo "!! $APP_DIR/.env 가 아직 없습니다. 'deploy/deploy.sh --env' 로 올리세요."

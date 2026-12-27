#!/usr/bin/env bash
# 로컬(Mac)에서 실행하는 EC2 배포 스크립트.
#
#   deploy/deploy.sh --setup     최초 1회: EC2에 Java/nginx 설치, 서비스·nginx 설정 등록
#   deploy/deploy.sh --env       로컬 .env 를 서버로 올림 (서버 .env 를 덮어씀)
#   deploy/deploy.sh             백엔드 + 프론트 빌드 후 배포
#   deploy/deploy.sh --backend   백엔드만 배포 (이전 jar 를 백업하고 최근 2개만 남김)
#   deploy/deploy.sh --frontend  프론트만 배포
#   deploy/deploy.sh --nginx     nginx 설정(nginx-ragtest.conf)만 반영 (문법 오류면 이전 설정으로 되돌림)
#
# 접속 정보는 deploy/deploy.env 에 둔다 (deploy.env.example 참고).
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT"

[ -f deploy/deploy.env ] || { echo "deploy/deploy.env 가 없습니다. deploy/deploy.env.example 을 복사해서 만드세요."; exit 1; }
# shellcheck disable=SC1091
source deploy/deploy.env
: "${EC2_HOST:?deploy.env 에 EC2_HOST 를 넣으세요}"
EC2_USER="${EC2_USER:-ubuntu}"
: "${SSH_KEY:?deploy.env 에 SSH_KEY 를 넣으세요}"

REMOTE="$EC2_USER@$EC2_HOST"
SSH_OPTS=(-i "$SSH_KEY" -o StrictHostKeyChecking=accept-new)
APP_DIR=/opt/ragtest
WEB_DIR=/usr/share/nginx/ragtest
KEEP_BACKUPS=2

ssh_run() { ssh "${SSH_OPTS[@]}" "$REMOTE" "$@"; }
scp_to()  { scp "${SSH_OPTS[@]}" "$@"; }

setup() {
  echo "==> EC2 초기 설정"
  ssh_run "mkdir -p ~/ragtest-setup"
  scp_to deploy/setup-ec2.sh deploy/ragtest.service deploy/nginx-ragtest.conf "$REMOTE:~/ragtest-setup/"
  ssh_run "bash ~/ragtest-setup/setup-ec2.sh"
}

deploy_nginx() {
  echo "==> nginx 설정 반영"
  scp_to deploy/nginx-ragtest.conf "$REMOTE:/tmp/ragtest-nginx.conf"
  ssh_run 'set -e
    sudo cp -p /etc/nginx/conf.d/ragtest.conf /tmp/ragtest-nginx.conf.prev
    sudo cp /tmp/ragtest-nginx.conf /etc/nginx/conf.d/ragtest.conf
    if sudo nginx -t 2>/tmp/ragtest-nginx-test.log; then
      sudo systemctl reload nginx && echo "    nginx 다시 읽음"
    else
      cat /tmp/ragtest-nginx-test.log
      sudo cp -p /tmp/ragtest-nginx.conf.prev /etc/nginx/conf.d/ragtest.conf
      echo "!! nginx 설정 오류: 이전 설정으로 되돌렸습니다"; exit 1
    fi'
}

upload_env() {
  [ -f .env ] || { echo ".env 가 없습니다."; exit 1; }
  echo "==> .env 업로드 (CORS_ALLOWED_ORIGINS 등 서버용 값인지 확인하세요)"
  scp_to .env "$REMOTE:$APP_DIR/.env"
  ssh_run "chmod 600 $APP_DIR/.env"
}

# 지금 jar 를 app.jar.bak-날짜-시각 으로 남기고 새 jar 로 바꾼다. 하드 링크라서 복사할 용량이 필요 없다
swap_jar() {
  ssh_run "set -e
    cd $APP_DIR
    if [ -f app.jar ]; then
      backup=app.jar.bak-\$(date +%Y%m%d-%H%M%S)
      ln app.jar \$backup
      echo \"    백업: \$backup\"
    fi
    mv -f app.jar.new app.jar"
}

# 날짜가 붙은 백업만 최근 KEEP_BACKUPS 개 남기고 지운다 (app.jar.bak-nomic 같은 이름은 건드리지 않음)
prune_backups() {
  ssh_run "cd $APP_DIR && ls -1 | grep -E '^app\.jar\.bak-[0-9]{8}' | sort | head -n -$KEEP_BACKUPS | while read -r old; do
             rm -f -- \"\$old\" && echo \"    오래된 백업 삭제: \$old\"
           done"
}

deploy_backend() {
  echo "==> 백엔드 빌드"
  ./gradlew -q clean bootJar
  JAR=$(ls build/libs/*.jar | grep -v -- '-plain.jar' | head -1)
  echo "    $JAR"

  echo "==> jar 업로드 후 재시작"
  scp_to "$JAR" "$REMOTE:$APP_DIR/app.jar.new"
  ssh_run "test -f $APP_DIR/.env || { echo '!! 서버에 .env 가 없습니다. --env 로 먼저 올리세요.'; exit 1; }"
  swap_jar
  ssh_run "sudo systemctl restart ragtest"

  echo "==> 기동 대기 (최대 90초)"
  # 아무 HTTP 응답(404 포함)이라도 오면 톰캣이 떠 있는 것
  if ssh_run 'for i in $(seq 1 45); do
                code=$(curl -s -o /dev/null -w "%{http_code}" http://127.0.0.1:8080/ || true)
                [ "$code" != "000" ] && exit 0
                systemctl is-active --quiet ragtest || exit 2
                sleep 2
              done; exit 1'; then
    echo "    백엔드 실행 중"
    # 새 버전이 뜬 것을 확인한 뒤에만 지운다. 실패하면 백업을 모두 남겨 둔다
    prune_backups
  else
    echo "!! 백엔드가 뜨지 않았습니다. 최근 로그:"
    ssh_run "sudo journalctl -u ragtest -n 40 --no-pager"
    echo "!! 되돌리려면 서버에서: cd $APP_DIR && ls app.jar.bak-* 로 백업을 고른 뒤"
    echo "   cp app.jar.bak-<날짜-시각> app.jar.new && mv -f app.jar.new app.jar && sudo systemctl restart ragtest"
    exit 1
  fi
}

deploy_frontend() {
  if [ -f frontend/.env.production ]; then
    echo "!! frontend/.env.production 이 있습니다. nginx 로 /api 를 넘기는 구성에서는 VITE_API_BASE_URL 이 비어 있어야 합니다."
  fi
  echo "==> 프론트 빌드"
  (cd frontend && { [ -d node_modules ] || npm ci; } && npm run build --silent)

  echo "==> dist 업로드"
  # --delete: 이전 빌드의 해시 파일 정리
  rsync -az --delete -e "ssh ${SSH_OPTS[*]}" frontend/dist/ "$REMOTE:$WEB_DIR/"
}

case "${1:-all}" in
  --setup)    setup ;;
  --env)      upload_env ;;
  --backend)  deploy_backend ;;
  --frontend) deploy_frontend ;;
  --nginx)    deploy_nginx ;;
  all)        deploy_backend; deploy_frontend ;;
  *) sed -n '2,10p' "$0"; exit 1 ;;
esac

echo "==> 완료: http://$EC2_HOST"

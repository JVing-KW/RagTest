# 도메인 연결과 HTTPS 설정

작성 2026-12-22 · 상태: **계획 (아직 적용 전)**

지금 사이트는 `http://52.62.163.34` (탄력적 IP, 80 포트만)로 열려 있다.
12/15 에 IP 가 `3.104.47.231` 에서 바뀌면서 그 전에 보낸 이력서 링크가 열리지 않게 됐다. 도메인을 연결하면 IP 가 또 바뀌어도 주소는 그대로 둘 수 있고, HTTPS 로 브라우저의 "주의 요함" 표시도 없앨 수 있다.

현재 서버: Ubuntu 26.04, nginx 1.28, certbot 없음, 보안 그룹 `launch-wizard-1` (22, 80).

## 전체 흐름

```mermaid
flowchart LR
  A["1. 도메인 구입"] --> B["2. DNS A 레코드<br/>→ 52.62.163.34"]
  B --> C["3. 보안 그룹<br/>443 열기"]
  C --> D["4. 인증서 발급<br/>(certbot)"]
  D --> E["5. nginx 설정에 HTTPS<br/>+ HTTP→HTTPS 이동"]
  E --> F["6. 확인과<br/>링크 바꾸기"]
```

## 1. 도메인 구입

| 방법 | 대략 비용 | 비고 |
|---|---|---|
| 국내 업체 (가비아, 후이즈 등) | `.com` 1년 1.5~2만 원 | 한국어 관리 화면 |
| Cloudflare Registrar | `.com` 1년 10달러 안팎 (원가) | Cloudflare 계정 필요, DNS 도 거기서 관리 |
| AWS Route 53 | `.com` 1년 15달러 + DNS 월 0.5달러 | 지금 쓰는 AWS 콘솔에서 같이 관리 |
| 무료 하위 도메인 (DuckDNS 등) | 무료 | `xxx.duckdns.org` 형태라 이력서용으로는 덜 깔끔함 |

- 가격은 업체·할인에 따라 다르므로 구입 화면에서 확인한다.
- 포트폴리오용이면 이름이 들어간 짧은 `.com` 이나 `.dev` 가 흔하다. `.dev` 는 HTTPS 로만 열리는데, 어차피 HTTPS 를 붙이므로 문제없다.

## 2. DNS 를 서버로 연결

도메인 업체의 DNS 설정에 두 개를 넣는다.

| 종류 | 이름(호스트) | 값 | TTL |
|---|---|---|---|
| A | `@` (도메인 그 자체) | `52.62.163.34` | 300 |
| A | `www` | `52.62.163.34` | 300 |

반영까지 몇 분에서 몇 시간 걸린다. Mac 에서 확인:

```bash
dig +short 내도메인.com      # 52.62.163.34 가 나오면 됨
```

Cloudflare 를 쓰면 처음에는 프록시(주황 구름)를 **DNS only(회색)** 로 둔다. 인증서를 받기 전에 프록시를 켜면 발급 확인이 꼬인다.

## 3. 보안 그룹에 443 열기

AWS 콘솔 → EC2 → 보안 그룹 `launch-wizard-1` → 인바운드 규칙 추가. (`docs/deploy-ec2.md` 에 "443 (나중에)" 로 적어 둔 것)

| 유형 | 포트 | 소스 |
|---|---|---|
| HTTPS | 443 | 0.0.0.0/0 |

## 4. 인증서 발급 (certbot)

**주의:** `certbot --nginx` 는 서버의 nginx 설정을 직접 고친다. 그런데 `deploy/deploy.sh --nginx` 는 저장소의 `deploy/nginx-ragtest.conf` 로 서버 설정을 덮어쓴다. certbot 이 서버에서 고친 내용은 **다음 배포 때 사라진다.**

그래서 certbot 은 **인증서만 발급**(`certonly --webroot`)하고, HTTPS 설정은 **저장소의 nginx 설정**에 직접 넣는다.

```bash
# EC2 에서
sudo apt install -y certbot
sudo mkdir -p /var/www/certbot
```

저장소 설정의 80 포트 server 블록에 발급 확인용 location 을 하나 추가한다. 지금의 스캐너 차단 규칙은 `.well-known` 을 남겨 두었으므로 막히지 않는다.

```nginx
location /.well-known/acme-challenge/ { root /var/www/certbot; }
```

배포(`deploy/deploy.sh --nginx`) 뒤에 발급:

```bash
sudo certbot certonly --webroot -w /var/www/certbot -d 내도메인.com -d www.내도메인.com
```

- 인증서 위치: `/etc/letsencrypt/live/내도메인.com/`
- 유효기간 90일. certbot 이 자동 갱신 타이머를 설치한다 (`systemctl list-timers | grep certbot` 으로 확인).
- 갱신된 인증서를 nginx 가 다시 읽도록 `/etc/letsencrypt/renewal-hooks/deploy/reload-nginx.sh` 를 만든다 (실행 권한 `chmod +x`).

  ```bash
  #!/bin/sh
  systemctl reload nginx
  ```

## 5. nginx 설정 바꾸기 (`deploy/nginx-ragtest.conf`)

```mermaid
flowchart LR
  U1["http://내도메인.com"] -- 301 --> H["https://내도메인.com"]
  U2["http://52.62.163.34<br/>(이력서에 적힌 IP 링크)"] -- 301 --> H
  U3["https://www.내도메인.com"] -- 301 --> H
  H --> N["nginx 443<br/>스캐너 차단 · 요청 제한 · SSE"]
  N --> S["Spring 127.0.0.1:8080"]
```

```nginx
# HTTP: 인증서 확인만 받고 나머지는 HTTPS 로
server {
    listen 80;
    listen [::]:80;
    server_name 내도메인.com www.내도메인.com;
    location /.well-known/acme-challenge/ { root /var/www/certbot; }
    location / { return 301 https://내도메인.com$request_uri; }
}

# IP 로 들어온 경우 (http://52.62.163.34): 이력서의 IP 링크도 도메인으로 보낸다
server {
    listen 80 default_server;
    listen [::]:80 default_server;
    server_name _;
    location /.well-known/acme-challenge/ { root /var/www/certbot; }
    location / { return 301 https://내도메인.com$request_uri; }
}

# HTTPS: 지금 80 포트 server 블록의 설정(스캐너 차단, 요청 제한, /api 프록시, SSE)이 여기로 옮겨 온다
server {
    listen 443 ssl;
    listen [::]:443 ssl;
    http2 on;
    server_name 내도메인.com www.내도메인.com;

    ssl_certificate     /etc/letsencrypt/live/내도메인.com/fullchain.pem;
    ssl_certificate_key /etc/letsencrypt/live/내도메인.com/privkey.pem;

    if ($host = www.내도메인.com) { return 301 https://내도메인.com$request_uri; }

    # add_header Strict-Transport-Security "max-age=31536000" always;   # HTTPS 가 안정된 뒤에 켠다

    # ↓ 지금 80 포트 server 블록의 내용(차단 규칙, 요청 제한, location 들)을 그대로 옮긴다
}
```

- **IP 접속 유지:** `http://52.62.163.34` 는 도메인으로 이동하므로, 이력서에 적은 IP 링크도 계속 열린다.
- `proxy_buffering off`(SSE 스트리밍)와 요청 제한(`limit_req`)은 그대로 옮긴다.
- **HSTS(`Strict-Transport-Security`)는 HTTPS 가 문제없이 돌아간 뒤에 켠다.** 켜고 나면 브라우저가 한동안 HTTPS 만 쓰도록 강제해서 되돌리기 어렵다.
- `deploy.sh --nginx` 는 문법 오류가 있으면 이전 설정으로 되돌리므로, 인증서가 없는 상태에서 443 블록을 먼저 배포하면 실패한다. **순서: 4번(80 블록에 acme location 추가 → 배포 → 발급) → 5번(443 블록 추가 → 배포).**

## 6. 확인과 정리

```bash
curl -I http://52.62.163.34          # 301 → https://내도메인.com
curl -I http://내도메인.com            # 301 → https://내도메인.com
curl -I https://내도메인.com           # 200
curl -N -X POST https://내도메인.com/api/chat/stream \
  -H 'Content-Type: application/json' -d '{"question":"안녕"}'   # 글자가 나눠서 흘러나오면 SSE 정상
sudo certbot renew --dry-run           # 자동 갱신 시험
```

- **코드 변경:** 없음. 화면은 같은 주소의 `/api` 를 부르므로 CORS 도 그대로이고, `VITE_API_BASE_URL` 도 비워 둔다.
- **링크 바꾸기:** 이력서, GitHub README, `docs/deploy-ec2.md`, 작업일지의 사이트 주소.
- **비용:** 도메인 값만 든다. Let's Encrypt 인증서는 무료.
- **Cloudflare 참고:** 인증서가 동작한 뒤 프록시(주황 구름)를 켜면 서버 IP 를 숨기고 일부 공격을 막아 준다. SSL 모드는 "Full (strict)". SSE 가 Cloudflare 버퍼링 영향을 받을 수 있으니 스트리밍을 꼭 확인한다. 프록시를 켜면 nginx 에 찍히는 IP 가 Cloudflare 주소가 되므로, 요청 제한과 `chat_log` 의 IP 가 맞도록 `real_ip_header CF-Connecting-IP` 설정이 필요하다.

## 할 일 나누기

| 단계 | 누가 |
|---|---|
| 1. 도메인 구입, 2. DNS A 레코드 | 직접 (업체 화면) |
| 3. 보안 그룹 443 | 직접 (AWS 콘솔) |
| 4. certbot 설치·발급, 5. nginx 설정 변경·배포, 6. 확인 | Claude 가 진행 가능 (DNS 가 `52.62.163.34` 로 잡힌 뒤) |

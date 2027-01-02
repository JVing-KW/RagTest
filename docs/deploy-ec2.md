# AWS EC2 배포

Spring Boot 백엔드와 Vue 프론트엔드를 EC2 한 대에 올리는 방법입니다. LLM(Ollama)은 계속 Colab에서 돌리고, DB는 기존 RDS를 그대로 씁니다.

### 현재 서버 (2026-12-15 확인)
| 항목 | 값 |
|---|---|
| 퍼블릭 IP | `52.62.163.34` (탄력적 IP, 중지 후 시작해도 유지). 2026-12-15 전에는 `3.104.47.231` |
| OS | Ubuntu 26.04.1 LTS (x86_64) |
| 접속 사용자 | `ubuntu` |
| 키 페어 | 로컬 `~/.ssh/ec2-ragtest.pem` (원래 `~/Downloads/20261208KEY.pem`, 권한 400) |
| 메모리 / 디스크 | 908MB (t2/t3.micro급) / 6.7GB 중 4.4GB 남음 |
| 설치 상태 | `--setup` 완료 (OpenJDK 21.0.13, nginx 1.28, swap 2GB). 2026-12-12 첫 배포 완료 |
| 보안 그룹 | `launch-wizard-1`(22, 80), `ec2-rds-1`(RDS 연결용). EC2와 RDS가 같은 VPC라 내부 IP로 연결됨 |
| 접속 주소 | http://52.62.163.34 |
| SSH | `ssh ragtest` (`~/.ssh/config`에 등록) |

스크립트는 **Ubuntu와 Amazon Linux 2023**을 둘 다 지원합니다. OS를 알아서 감지하고, 접속 사용자(`deploy.env`의 `EC2_USER`)로 백엔드를 실행합니다.

## 구성

```
브라우저 ──80──▶ [EC2: nginx] ─┬─ /        → /usr/share/nginx/ragtest (Vue 빌드 결과)
                               └─ /api/... → 127.0.0.1:8080 (Spring Boot, 내장 Tomcat 11)
                                                 │                  │
                                                 ▼                  ▼
                                          [RDS PostgreSQL]   [Colab Ollama (ngrok)]
```

- **백엔드**: `java -jar`로 실행하면 앱 안에 들어 있는 Tomcat이 함께 뜹니다. Tomcat을 따로 설치할 필요가 없습니다. systemd가 이 명령을 대신 실행하고, 앱이 죽으면 다시 띄우고, 서버가 재부팅되면 자동으로 시작합니다.
- **프론트**: `npm run build`로 만든 정적 파일을 nginx가 그대로 내려줍니다. EC2에 Node를 설치할 필요가 없습니다.
- 화면과 API가 같은 주소라서 **CORS 설정이 필요 없고**, 8080 포트는 외부에 열지 않아도 됩니다.

## 파일

| 파일 | 위치 | 역할 |
|---|---|---|
| `deploy/deploy.sh` | 로컬에서 실행 | 빌드 → 업로드 → 재시작 |
| `deploy/setup-ec2.sh` | EC2에서 실행 (`--setup`이 대신 실행) | OS 감지(Ubuntu는 `apt`, Amazon Linux는 `dnf`) 후 Java 21·nginx 설치, 서비스 등록, 메모리 2GB 미만이면 swap 2GB 생성 |
| `deploy/ragtest.service` | → `/etc/systemd/system/` | 백엔드 systemd 서비스. `__APP_USER__`는 설치할 때 접속 사용자로 바뀜 |
| `deploy/nginx-ragtest.conf` | → `/etc/nginx/conf.d/ragtest.conf` | 정적 파일 서빙과 `/api` 프록시 |
| `deploy/deploy.env.example` | 복사해서 `deploy/deploy.env`로 사용 (git 제외) | EC2 주소, SSH 키 경로 |

---

## 배포 파일 (빌드 결과물)

### 빌드 명령
| 구분 | 명령 (프로젝트 루트에서) | 결과물 |
|---|---|---|
| 백엔드 | `./gradlew bootJar` | `build/libs/RagTest-0.0.1-SNAPSHOT.jar` 파일 하나 |
| 프론트 | `cd frontend && npm run build` | `frontend/dist/` 폴더 |

### 올릴 파일과 EC2 경로
2026-12-12 빌드 기준입니다. 프론트 파일 이름의 해시(`JrUp9zg0` 등)는 빌드할 때마다 바뀝니다.

| 구분 | 로컬 경로 | EC2 경로 | 크기 |
|---|---|---|---|
| 백엔드 | `build/libs/RagTest-0.0.1-SNAPSHOT.jar` | `/opt/ragtest/app.jar` | 약 82MB |
| 백엔드 설정 | `.env` | `/opt/ragtest/.env` (권한 600) | - |
| 프론트 | `frontend/dist/index.html` | `/usr/share/nginx/ragtest/index.html` | 0.4KB |
| 프론트 | `frontend/dist/assets/index-<해시>.css` | `/usr/share/nginx/ragtest/assets/` | 3.4KB |
| 프론트 | `frontend/dist/assets/index-<해시>.js` | `/usr/share/nginx/ragtest/assets/` | 74KB |

### 올리지 않는 것
| 파일 / 폴더 | 이유 |
|---|---|
| `build/libs/RagTest-0.0.1-SNAPSHOT-plain.jar` | 라이브러리가 빠진 jar라서 `java -jar`로 실행할 수 없음 (`./gradlew build`를 하면 같이 생김) |
| 백엔드 `src/` | jar 안에 컴파일되어 들어감 |
| `frontend/src/`, `node_modules/`, `package.json`, `vite.config.js`, 루트 `index.html` | 빌드할 때 Vue 코드와 라이브러리까지 전부 `dist`의 JS 파일 하나로 합쳐짐. 빌드할 때만 필요 |

**프론트는 `dist`만 있으면 되는 이유**
- `dist`는 브라우저가 바로 실행하는 정적 파일입니다. 백엔드의 jar에 해당합니다.
- 서버에는 Node가 필요 없고, nginx가 파일을 그대로 내려주기만 합니다.
- 파일을 교체한 뒤 nginx를 재시작할 필요도 없습니다.

**백엔드 주소는 빌드할 때 코드에 들어갑니다.** 이 구성에서는 `frontend/.env.production`을 만들지 않아야 합니다. 그래야 `VITE_API_BASE_URL`이 비어서 같은 도메인의 `/api`를 호출하고, nginx가 이 요청을 8080으로 넘깁니다.

### 직접 올리는 방법 (스크립트 없이)
```bash
# EC2: 폴더 준비 (--setup 을 실행했다면 생략)
sudo mkdir -p /opt/ragtest /usr/share/nginx/ragtest
sudo chown ubuntu:ubuntu /opt/ragtest /usr/share/nginx/ragtest

# 로컬: 백엔드
scp -i ~/.ssh/ec2-ragtest.pem build/libs/RagTest-0.0.1-SNAPSHOT.jar ubuntu@52.62.163.34:/opt/ragtest/app.jar
scp -i ~/.ssh/ec2-ragtest.pem .env ubuntu@52.62.163.34:/opt/ragtest/.env

# 로컬: 프론트 (dist 안의 내용 전체)
scp -i ~/.ssh/ec2-ragtest.pem -r frontend/dist/* ubuntu@52.62.163.34:/usr/share/nginx/ragtest/

# EC2: 백엔드 재시작
chmod 600 /opt/ragtest/.env
sudo systemctl restart ragtest
```
`scp`로 올리면 서버에 이전 빌드의 `assets/index-<예전 해시>.js`가 남습니다. 동작에는 문제가 없지만 쌓이므로 가끔 지워 주세요. 배포 스크립트는 `rsync --delete`로 자동 정리합니다.

---

## 1. AWS 준비 (콘솔에서 한 번)

### EC2 인스턴스
| 항목 | 권장 값 | 이유 |
|---|---|---|
| 리전 | **ap-southeast-2 (시드니)** | RDS와 같은 리전·VPC여야 내부 통신이 되고, RDS 퍼블릭 액세스를 끌 수 있음 |
| AMI | Ubuntu (현재 26.04) 또는 Amazon Linux 2023 | 스크립트가 둘 다 지원. 기본 사용자는 Ubuntu `ubuntu`, Amazon Linux `ec2-user` |
| 유형 | `t3.small`(2GB) 권장 | 현재는 1GB급. setup 스크립트가 swap 2GB를 만들고 힙을 `-Xmx512m`으로 잡아서 돌아가긴 하지만 시작이 느릴 수 있음 |
| 스토리지 | 기본 8GB면 충분 | 모델은 Colab에 있음 |
| 키 페어 | 인스턴스를 만들 때 정함 (나중에 못 바꿈) | `.pem`은 `~/.ssh/`에 두고 `chmod 400`. 권한이 열려 있으면 SSH가 거부함 |

### 보안 그룹
**EC2 보안 그룹 (인바운드)**
| 포트 | 소스 | 용도 |
|---|---|---|
| 22 | 내 IP | SSH |
| 80 | 0.0.0.0/0 | 웹 |
| 443 | 0.0.0.0/0 | HTTPS (나중에, `docs/domain-https.md`) |

8080은 열지 않습니다. nginx가 서버 안에서 넘겨주기 때문입니다.

**RDS 보안 그룹 (인바운드)**: 5432 포트의 소스로 **EC2 보안 그룹 ID**를 추가합니다. 빠뜨리면 백엔드가 시작할 때 DB 연결 타임아웃으로 죽습니다.

### 퍼블릭 IP 고정 (선택)
EC2를 중지했다가 시작하면 퍼블릭 IP가 바뀝니다. 바뀌지 않게 하려면 **탄력적 IP**를 할당해서 연결하세요.

---

## 2. 로컬 준비

```bash
cp deploy/deploy.env.example deploy/deploy.env
# EC2_HOST, EC2_USER(ubuntu / ec2-user), SSH_KEY 값 채우기
```

서버에 올릴 `.env`도 확인합니다. 지금 로컬 `.env`를 그대로 올리는 방식입니다.
- `CORS_ALLOWED_ORIGINS`: nginx 구성에서는 쓰이지 않으므로 그대로 둬도 됩니다.
- `ADMIN_TOKEN`: 질문 기록 조회와 문서 삭제·교체, 큰 문서 등록용 토큰. 비어 있으면 모두 꺼집니다. 서버가 공개돼 있으므로 길고 무작위인 값을 쓰세요. 바꾸면 `--env` 후 `--backend`가 필요합니다.
- `OLLAMA_BASE_URL`: ngrok 고정 주소 그대로
- `DB_*`: 그대로. EC2와 RDS가 같은 VPC면 같은 엔드포인트가 내부 IP로 연결됩니다.

프론트는 `VITE_API_BASE_URL`이 **비어 있어야** 합니다. `frontend/.env.production`을 만들지 마세요. 파일이 있으면 배포 스크립트가 경고를 띄웁니다.

---

## 3. 최초 배포

```bash
deploy/deploy.sh --setup   # Java 21, nginx 설치, 서비스·nginx 설정 등록 (한 번만)
deploy/deploy.sh --env     # .env 업로드
deploy/deploy.sh           # 백엔드 + 프론트 빌드·배포
```

끝나면 `http://<EC2_HOST>`로 접속합니다. 질문하기 전에 Colab에서 Ollama가 켜져 있는지 확인하세요.

## 4. 이후 배포

| 바뀐 것 | 명령 |
|---|---|
| 둘 다 | `deploy/deploy.sh` |
| Java 코드·설정만 | `deploy/deploy.sh --backend` |
| Vue만 | `deploy/deploy.sh --frontend` (nginx 재시작 필요 없음) |
| `.env` | `deploy/deploy.sh --env` 후 `deploy/deploy.sh --backend` (`.env`는 시작할 때만 읽힘) |
| `ragtest.service` 또는 nginx 설정 | `deploy/deploy.sh --setup` 다시 실행 |

### 스크립트가 하는 일
**`--backend`**
1. `./gradlew clean bootJar`로 jar 빌드
2. 서버에 `app.jar.new`로 올린 뒤 `app.jar`로 교체
3. `systemctl restart ragtest`로 재시작
4. 최대 90초 동안 8080 응답을 기다림. 실패하면 최근 로그 40줄 출력

**`--frontend`**
1. `npm run build`로 프론트 빌드
2. `rsync --delete`로 `dist/`를 서버와 똑같이 맞춤 (이전 빌드 파일은 삭제)

---

## 5. 서버에서 자주 쓰는 명령

```bash
ssh -i ~/.ssh/ec2-ragtest.pem ubuntu@52.62.163.34

sudo systemctl status ragtest          # 백엔드 상태
sudo journalctl -u ragtest -f          # 백엔드 로그 (실시간)
sudo systemctl restart ragtest         # 백엔드 재시작
sudo tail -f /var/log/nginx/error.log  # nginx 에러 로그
sudo nginx -t && sudo systemctl reload nginx   # nginx 설정 다시 읽기
```

---

## 6. 문제 해결

| 증상 | 원인 / 확인 |
|---|---|
| 백엔드가 뜨다가 죽음, 로그에 DB 연결 타임아웃 | RDS 보안 그룹에 EC2 보안 그룹이 추가됐는지 확인 |
| `.env` 관련 값이 기본값(localhost)으로 잡힘 | `/opt/ragtest/.env`가 있는지 확인. 서비스의 `WorkingDirectory`가 `/opt/ragtest`여야 함 |
| 화면에서 `502 Bad Gateway` | 백엔드가 꺼져 있음 → `systemctl status ragtest` |
| 질문하면 `504 Gateway Time-out` | LLM 답변이 300초를 넘음 → nginx `proxy_read_timeout` 조정 |
| 질문하면 500, 로그에 Ollama 연결 오류 | Colab 세션 종료 또는 `ollama serve` 중단 → Colab 셀 다시 실행 (ngrok 주소는 그대로라 서버는 재시작할 필요 없음) |
| 문서 업로드 시 `413` | 파일이 10MB 초과 → nginx `client_max_body_size` 조정 |
| 새로고침하면 404 | nginx 설정의 `try_files ... /index.html` 확인 |
| 백엔드가 자주 죽음 (OOM) | 인스턴스 메모리 부족 → `free -m`으로 swap 확인, `t3.small` 이상으로 변경, 또는 `ragtest.service`의 `-Xmx` 조정 후 `--setup` 다시 실행 |
| SSH `Permission denied (publickey)` | 키 페어 또는 사용자 이름이 틀림. Ubuntu는 `ubuntu`, Amazon Linux는 `ec2-user`. 콘솔의 인스턴스 세부 정보에서 키 페어 이름 확인 |
| SSH `UNPROTECTED PRIVATE KEY FILE` | `chmod 400 ~/.ssh/ec2-ragtest.pem` |

---

## 7. 나중에 할 일

- **HTTPS**: 도메인을 연결한 뒤 `certbot`(Let's Encrypt)으로 nginx에 인증서를 붙입니다.
- **RDS 퍼블릭 액세스 끄기**: EC2에서 접속되는 걸 확인한 뒤 끄면 DB가 외부에 노출되지 않습니다. 다만 로컬 IntelliJ에서는 더 이상 DB에 직접 접속할 수 없습니다.
- **Ollama 의존성**: Colab 세션이 끊기면 서버의 채팅도 멈춥니다. 계속 운영하려면 GPU가 있는 EC2에 Ollama를 올리거나, 외부 LLM API로 바꾸는 방법을 검토합니다.
- **헬스 체크**: `spring-boot-starter-actuator`를 추가하면 `/actuator/health`로 상태를 확인할 수 있어서, 배포 스크립트의 기동 확인을 더 정확하게 할 수 있습니다.

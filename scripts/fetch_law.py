#!/usr/bin/env python3
"""
국가법령정보 공동활용 Open API(법제처)로 현행 법령 본문을 받아, RagTest 가 법령(type=law)으로 자를 수 있는
텍스트로 저장한다. 필요하면 바로 RagTest 에 올린다.

    python3 scripts/fetch_law.py 형법                       # law/형법.txt 로 저장
    python3 scripts/fetch_law.py 형법 --upload http://52.62.163.34
    python3 scripts/fetch_law.py --id 001692 --out law/형법.txt
    python3 scripts/fetch_law.py 형법 --dump law/형법.json   # API 원본 응답도 저장 (구조 확인용)
    python3 scripts/fetch_law.py --from-json law/형법.json   # 저장한 응답으로 다시 변환 (API 호출 없음)

준비
  1. https://open.law.go.kr 에서 OPEN API 를 신청해 인증값(OC)을 받는다.
  2. 이 스크립트를 실행할 컴퓨터의 공인 IP(또는 도메인)를 신청 화면에 등록한다.
     등록하지 않은 IP 에서 부르면 "사용자 정보 검증에 실패하였습니다" 로 거절된다.
  3. 인증값은 .env 의 LAW_OC 에 넣는다 (또는 --oc, 환경 변수 LAW_OC). 저장소에 올리지 않는다.
  4. --upload 를 쓰려면 RagTest 의 관리자 토큰이 필요하다. .env 나 환경 변수의 ADMIN_TOKEN 을 쓴다.

만드는 텍스트 (law.go.kr 본문과 같은 모양, RagTest LawChunker 가 읽는 형식)
    형법
    [시행 2024. 2. 9.] [법률 제19582호, 2023. 8. 8., 일부개정]
    제1편 총칙
    제1조(범죄의 성립과 처벌) ① ...
    ② ...
    1. ...
부칙은 넣지 않는다 (LawChunker 도 부칙은 자르지 않는다).

API 응답의 정확한 중첩 구조는 가이드에 나와 있지 않아서, 키 이름(조문단위, 조문내용, 항, 항내용, 호, 호내용,
목, 목내용, 기본정보 …)으로 찾고 하나짜리는 객체, 여러 개는 배열로 오는 경우를 모두 받는다.
처음 받을 때는 --dump 로 원본을 남겨 두고 결과 텍스트를 한 번 눈으로 확인한다.
"""
import argparse
import json
import os
import re
import sys
import unicodedata
import urllib.parse
import urllib.request
import uuid
from pathlib import Path

API = "http://www.law.go.kr/DRF"
ROOT = Path(__file__).resolve().parent.parent
STRUCTURE = re.compile(r"^제\d+(?:편|장|절|관)(?:의\d+)?(?:\s+.*)?$")
ARTICLE_START = re.compile(r"^제\d+조(?:의\d+)?")


# ---------------------------------------------------------------- API

def call(path, params):
    url = f"{API}/{path}?{urllib.parse.urlencode(params)}"
    req = urllib.request.Request(url, headers={"User-Agent": "ragtest-law-fetch"})
    with urllib.request.urlopen(req, timeout=60) as res:
        body = res.read().decode("utf-8")
    try:
        data = json.loads(body)
    except json.JSONDecodeError:
        sys.exit(f"JSON 이 아닌 응답입니다 (앞부분): {body[:300]}")
    if isinstance(data, dict) and "result" in data and "msg" in data and len(data) <= 3:
        # 예: {"result": "사용자 정보 검증에 실패하였습니다.", "msg": "... IP주소 및 도메인주소를 등록해 주세요."}
        sys.exit(f"API 거절: {data['result']} {data['msg']}")
    return data


def search(oc, name):
    """법령 이름으로 현행 법령을 찾아 (법령ID, 법령명, 시행일자) 를 돌려준다. 이름이 정확히 같은 것을 고른다"""
    data = call("lawSearch.do", {"OC": oc, "target": "law", "type": "JSON", "query": name, "display": 100})
    laws = [d for d in find_dicts(data) if "법령명한글" in d]
    if not laws:
        sys.exit(f"'{name}' 검색 결과가 없습니다")
    exact = [d for d in laws if text(d.get("법령명한글")) == name]
    current = [d for d in exact if text(d.get("현행연혁코드")) in ("", "현행")]
    picked = (current or exact)
    if not picked:
        names = ", ".join(sorted({text(d.get("법령명한글")) for d in laws})[:15])
        sys.exit(f"이름이 정확히 '{name}' 인 법령이 없습니다. 검색된 이름: {names}")
    law = picked[0]
    return text(law.get("법령ID")), text(law.get("법령명한글")), text(law.get("시행일자"))


def fetch_body(oc, law_id):
    return call("lawService.do", {"OC": oc, "target": "law", "type": "JSON", "ID": law_id})


# ---------------------------------------------------------------- JSON → 텍스트

def as_list(x):
    if x is None:
        return []
    return x if isinstance(x, list) else [x]


def text(x):
    """문자열, 문자열 배열(여러 줄), 숫자를 한 문자열로. 줄마다 앞뒤 공백을 없앤다"""
    if x is None:
        return ""
    if isinstance(x, list):
        return "\n".join(t for t in (text(i) for i in x) if t)
    if isinstance(x, dict):
        return ""
    lines = [line.strip() for line in str(x).replace("\r\n", "\n").replace("\r", "\n").split("\n")]
    return "\n".join(line for line in lines if line)


def find_dicts(obj):
    """중첩된 응답 안의 모든 dict (깊이 우선, 순서 유지)"""
    if isinstance(obj, dict):
        yield obj
        for v in obj.values():
            yield from find_dicts(v)
    elif isinstance(obj, list):
        for v in obj:
            yield from find_dicts(v)


def find_key(obj, key):
    for d in find_dicts(obj):
        if key in d:
            return d[key]
    return None


def ymd(s):
    """20240209 → 2024. 2. 9."""
    s = text(s)
    if re.fullmatch(r"\d{8}", s):
        return f"{int(s[:4])}. {int(s[4:6])}. {int(s[6:])}."
    return s


def header(info):
    name = text(info.get("법령명_한글") or info.get("법령명한글"))
    parts = []
    if info.get("시행일자"):
        parts.append(f"[시행 {ymd(info.get('시행일자'))}]")
    kind = info.get("법종구분")
    if isinstance(kind, dict):   # {"content": "법률", "법종구분코드": …} 처럼 올 수 있다
        kind = next((v for v in kind.values() if isinstance(v, str) and not v.isdigit()), "")
    kind = text(kind)
    no = text(info.get("공포번호"))
    promulgated = ymd(info.get("공포일자"))
    revision = text(info.get("제개정구분"))
    if no:
        detail = ", ".join(p for p in (promulgated, revision) if p)
        parts.append(f"[{kind or '법률'} 제{no}호" + (f", {detail}" if detail else "") + "]")
    return name, " ".join(parts)


def lines_of_article(unit):
    """조문단위 하나 → 텍스트 줄들. 첫 줄은 '제1조(제목) …'"""
    head = text(unit.get("조문내용"))
    out = [head] if head else []
    for para in as_list(unit.get("항")):
        if not isinstance(para, dict):
            t = text(para)
            if t and t not in head:
                out.append(t)
            continue
        p = text(para.get("항내용"))
        if p and p not in head:   # 항이 하나뿐인 조문은 조문내용에 이미 들어 있는 경우가 있다
            out.append(p)
        for item in as_list(para.get("호")):
            out.extend(lines_of_item(item, head))
    # 항 없이 바로 호가 붙은 조문
    for item in as_list(unit.get("호")):
        out.extend(lines_of_item(item, head))
    # "제2조(정의)" 만 있는 첫 줄은 law.go.kr 처럼 첫 항과 한 줄로
    if len(out) > 1 and re.fullmatch(r"제\d+조(?:의\d+)?\s*\(.*\)", out[0]):
        out[0:2] = [out[0] + " " + out[1]]
    return out


def lines_of_item(item, head):
    if not isinstance(item, dict):
        t = text(item)
        return [t] if t and t not in head else []
    out = []
    t = text(item.get("호내용"))
    if t and t not in head:
        out.append(t)
    for sub in as_list(item.get("목")):
        s = text(sub.get("목내용")) if isinstance(sub, dict) else text(sub)
        if s and s not in head:
            out.append(s)
    return out


def to_text(data):
    info = find_key(data, "기본정보") or {}
    name, meta = header(info if isinstance(info, dict) else {})
    units = as_list(find_key(data, "조문단위"))
    if not units:
        sys.exit("응답에서 조문(조문단위)을 찾지 못했습니다. --dump 로 원본을 저장해 구조를 확인하세요")
    out = [name] if name else []
    if meta:
        out.append(meta)
    articles = 0
    for unit in units:
        if not isinstance(unit, dict):
            continue
        kind = text(unit.get("조문여부"))
        if kind == "전문":
            # 편·장·절·관 제목. LawChunker 가 알아보는 모양만 넣는다 (아니면 앞 조문 본문에 붙어 버림)
            title = text(unit.get("조문내용")).split("\n")[0]
            title = re.sub(r"\s*<[^>]*>\s*$", "", title)   # 끝의 <개정 …> 표시
            if STRUCTURE.match(title):
                out.append(title)
            continue
        lines = lines_of_article(unit)
        if lines and ARTICLE_START.match(lines[0]):
            out.extend(lines)
            if not re.match(r"^제\d+조(?:의\d+)?\s*삭제", lines[0]):
                articles += 1
        elif lines:
            print(f"경고: 조문 번호로 시작하지 않아 건너뜀: {lines[0][:60]}", file=sys.stderr)
    text_out = unicodedata.normalize("NFC", "\n".join(out)) + "\n"
    return name, text_out, articles


# ---------------------------------------------------------------- 올리기

def upload(base, path, name, token):
    boundary = uuid.uuid4().hex
    body = (
        f"--{boundary}\r\nContent-Disposition: form-data; name=\"type\"\r\n\r\nlaw\r\n"
        f"--{boundary}\r\nContent-Disposition: form-data; name=\"file\"; filename=\"{name}\"\r\n"
        f"Content-Type: text/plain; charset=utf-8\r\n\r\n"
    ).encode() + path.read_bytes() + f"\r\n--{boundary}--\r\n".encode()
    req = urllib.request.Request(base.rstrip("/") + "/api/documents/upload", data=body, method="POST",
                                 headers={"Content-Type": f"multipart/form-data; boundary={boundary}",
                                          "X-Admin-Token": token})
    try:
        with urllib.request.urlopen(req, timeout=120) as res:
            return json.loads(res.read().decode())
    except urllib.error.HTTPError as e:
        sys.exit(f"업로드 실패 {e.code}: {e.read().decode()[:300]}")


def load_env(key):
    """환경 변수, 없으면 .env 에서 읽는다"""
    if os.environ.get(key):
        return os.environ[key]
    env = ROOT / ".env"
    if env.exists():
        for line in env.read_text(encoding="utf-8").splitlines():
            if line.startswith(f"{key}="):
                return line.split("=", 1)[1].strip()
    return ""


def load_oc(arg):
    oc = arg or load_env("LAW_OC")
    if not oc:
        sys.exit("인증값(OC)이 없습니다. .env 에 LAW_OC=… 를 넣거나 --oc 로 주세요")
    return oc


def main():
    ap = argparse.ArgumentParser(description="법제처 Open API 로 현행 법령을 받아 RagTest 법령 텍스트로 저장")
    ap.add_argument("name", nargs="?", help="법령 이름 (정확히 같은 이름, 예: 형법)")
    ap.add_argument("--id", help="법령ID (이름 검색 대신, 예: 형법 001692)")
    ap.add_argument("--oc", help="API 인증값 (기본: .env 의 LAW_OC)")
    ap.add_argument("--out", help="저장할 텍스트 파일 (기본: law/<법령명>.txt)")
    ap.add_argument("--dump", help="API 원본 응답(JSON)을 저장할 파일")
    ap.add_argument("--from-json", help="API 를 부르지 않고 저장해 둔 응답으로 변환")
    ap.add_argument("--upload", metavar="URL", help="변환한 뒤 RagTest 에 법령으로 올림 (예: http://52.62.163.34)")
    args = ap.parse_args()
    token = load_env("ADMIN_TOKEN") if args.upload else ""
    if args.upload and not token:
        sys.exit("관리자 토큰이 없습니다. .env 나 환경 변수에 ADMIN_TOKEN=… 을 넣으세요 (서버의 값과 같아야 합니다)")

    if args.from_json:
        data = json.loads(Path(args.from_json).read_text(encoding="utf-8"))
    else:
        if not args.name and not args.id:
            ap.error("법령 이름이나 --id 를 주세요")
        oc = load_oc(args.oc)
        law_id = args.id
        if not law_id:
            law_id, found, effective = search(oc, args.name)
            print(f"찾음: {found} (법령ID {law_id}, 시행 {ymd(effective)})")
        data = fetch_body(oc, law_id)
        if args.dump:
            Path(args.dump).parent.mkdir(parents=True, exist_ok=True)
            Path(args.dump).write_text(json.dumps(data, ensure_ascii=False, indent=1), encoding="utf-8")

    name, body, articles = to_text(data)
    name = name or args.name or "법령"
    out = Path(args.out) if args.out else ROOT / "law" / f"{name}.txt"
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_text(body, encoding="utf-8")
    print(f"저장: {out} (조문 {articles}개, {len(body):,}자)")

    if args.upload:
        res = upload(args.upload, out, f"{name}.txt", token)
        law = res.get("law") or {}
        print(f"올림: {res.get('source')} v{res.get('version')} {res.get('status')}"
              f" - 조문·항 {res.get('chunks')}개 (추가 {law.get('added')} · 수정 {law.get('updated')}"
              f" · 삭제 {law.get('removed')} · 그대로 {law.get('unchanged')})"
              + (f", 배치 대기열 #{res['jobId']}" if res.get("jobId") else ""))


if __name__ == "__main__":
    main()

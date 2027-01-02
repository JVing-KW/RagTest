#!/usr/bin/env python3
"""국가법령정보 Open API 에서 형법을 참조한 대법원 판례를 받아 law/prec/ 에 저장한다. DB 에는 쓰지 않는다.

    python3 scripts/fetch_prec.py --articles 제10조,제16조 --per-article 4 --total 100
    python3 scripts/fetch_prec.py --all      # 형법을 참조한 판례 전부. 받은 파일은 건너뛰므로 끊기면 다시 실행

--articles 의 조문을 참조한 최근 판례를 조문마다 --per-article 건, 나머지는 전체에서 무작위(--seed)로 골라 --total 건을 채운다.
인증값(LAW_OC)은 fetch_law.py 와 같다. 결과: law/prec/<일련번호>.json 과 청크 목록 law/prec-chunks.json
"""
import argparse
import html
import json
import random
import re
import sys
import time
from pathlib import Path

from fetch_law import as_list, call, load_oc

ROOT = Path(__file__).resolve().parent.parent
MAX_CHARS = 900


def search(oc, page=1, display=100, **query):
    """판례 목록. 이 API 는 결과가 있는데도 가끔 0건을 돌려주므로 0건이면 몇 번 다시 묻는다"""
    for wait in (0.5, 2, 0):
        data = call("lawSearch.do", {"OC": oc, "target": "prec", "type": "JSON", "org": "400201",
                                     "prncYd": "20000101~20991231", "display": display, "page": page, **query})["PrecSearch"]
        if int(data["totalCnt"]):
            break
        time.sleep(wait)
    return int(data["totalCnt"]), as_list(data.get("prec"))


def list_all(oc, rounds=4):
    """형법을 참조한 판례 목록 전체. 빠진 쪽이 있을 수 있어 전체 건수만큼 모일 때까지 몇 번 다시 훑는다"""
    rows, total = {}, 0
    for _ in range(rounds):
        page, last = 1, 1
        while page <= last:
            found, part = retry(lambda: search(oc, page=page, JO="형법"))
            total = max(total, found)
            last = -(-total // 100)
            if not part:  # 어떤 쪽은 늘 0건으로 온다. 10건씩, 그래도 안 되면 1건씩 나눠 받는다
                for small in range((page - 1) * 10 + 1, page * 10 + 1):
                    ten = retry(lambda: search(oc, page=small, display=10, JO="형법"))[1]
                    for one in range((small - 1) * 10 + 1, small * 10 + 1) if not ten else ():
                        ten += retry(lambda: search(oc, page=one, display=1, JO="형법"))[1]
                    part += ten
            rows.update((r["판례일련번호"], r) for r in part)
            page += 1
            time.sleep(0.15)
        if len(rows) >= total:
            break
    print(f"목록: {total}건 중 {len(rows)}건", flush=True)
    return list(rows.values())


def retry(f, waits=(2, 10, 30, 60)):
    for wait in (*waits, None):
        try:
            return f()
        except (OSError, ValueError, KeyError, SystemExit) as e:
            if wait is None:
                raise
            print(f"다시 시도 ({wait}초 뒤): {type(e).__name__}", flush=True)
            time.sleep(wait)


def criminal_articles(refs):
    """참조조문에서 형법 조문만. 법 이름은 앞에 한 번만 나오므로 이어서 읽는다: "헌법 제10조, 형법 제27조, 제30조" → {제27조, 제30조}"""
    found, law = set(), ""
    refs = re.sub(r"\([^()]*\)", " ", refs)  # (현행 … 참조), (법률 제…호로 개정되기 전의 것)
    for name, art in re.findall(r"([가-힣ㆍ·]+(?=\s*제\d+조))|(제\d+조(?:의\d+)?)", refs):
        if name:
            law = name
        elif law == "형법":
            found.add(art)
    return found


def clean(s):
    s = html.unescape(re.sub(r"<br\s*/?>", "\n", s or ""))
    s = re.sub(r"<[^>]+>", "", s)
    return re.sub(r"\n\s*\n+", "\n", re.sub(r"[ \t ]+", " ", s)).strip()


def numbered(s):
    """"[1] … [2][3] …" → {1: …, 2: …, 3: …}. 번호가 없으면 {0: 전체}. 줄이나 " / " 뒤의 번호만 나눈다"""
    parts = re.split(r"(?:^|(?<=\n)|(?<=/ ))\s*((?:\[\d+\]\s*)+)", s)
    if len(parts) < 3:
        return {0: s} if s else {}
    out = {}
    for marks, body in zip(parts[1::2], parts[2::2]):
        for n in re.findall(r"\d+", marks):
            out[int(n)] = body.strip().rstrip("/").strip()
    return out


def split_long(s, size=MAX_CHARS):
    """긴 요지는 문장 끝에서 나눈다"""
    out, cur = [], ""
    for sentence in re.split(r"(?<=[.다]\.)\s+|(?<=\.)\s*\n|\n", s):
        if cur and len(cur) + len(sentence) > size:
            out.append(cur)
            cur = ""
        cur = (cur + " " + sentence).strip()
    return out + [cur] if cur else out


def chunks(p):
    """판시사항 번호마다 청크 하나: 머리줄(법원·선고일·사건번호·사건명) + 참조조문 + 판시사항 + 판결요지"""
    d = clean(p["선고일자"])
    cite = f"대법원 {int(d[:4])}. {int(d[4:6])}. {int(d[6:8])}. {'자' if p.get('선고') == '자' else '선고'} {clean(p['사건번호'])} {clean(p.get('판결유형')) or '판결'}"
    issues, points, refs = (numbered(clean(p.get(k))) for k in ("판시사항", "판결요지", "참조조문"))
    out = []
    for n in sorted(set(issues) | set(points)):
        issue, point, ref = issues.get(n, ""), points.get(n, ""), refs.get(n, refs.get(0, ""))
        for piece in split_long(point) or [""]:
            text = "\n".join(x for x in (f"{cite} [{clean(p.get('사건명'))}]", ref and f"참조조문: {ref}",
                                         issue and f"판시사항: {issue}", piece and f"판결요지: {piece}") if x)
            out.append({"case": clean(p["사건번호"]), "cite": cite, "date": d, "point": n, "refs": ref, "articles": sorted(criminal_articles(ref)), "text": text})
    return out


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--articles", default="")
    ap.add_argument("--per-article", type=int, default=4)
    ap.add_argument("--total", type=int, default=100)
    ap.add_argument("--seed", type=int, default=1)
    ap.add_argument("--all", action="store_true", help="형법을 참조한 판례 전부")
    ap.add_argument("--oc")
    a = ap.parse_args()
    oc = load_oc(a.oc)
    out = ROOT / "law" / "prec"
    out.mkdir(parents=True, exist_ok=True)
    picked, tried = {}, set()

    def take(row, why):
        pid = row["판례일련번호"]
        if pid in tried:
            return False
        tried.add(pid)
        f = out / f"{pid}.json"
        if not f.exists():
            body = retry(lambda: call("lawService.do", {"OC": oc, "target": "prec", "type": "JSON", "ID": pid}))
            tmp = f.with_suffix(".tmp")  # 받다가 끊겨도 반쪽 파일이 남지 않게
            tmp.write_text(json.dumps(body.get("PrecService", body), ensure_ascii=False), encoding="utf-8")
            tmp.replace(f)
            time.sleep(0.15)
        p = json.loads(f.read_text(encoding="utf-8"))
        arts = criminal_articles(clean(p.get("참조조문")))
        if not p.get("판시사항") or not arts or (why.startswith("제") and why not in arts):
            return False
        picked[pid] = {"why": why, **p}
        return True

    for art in filter(None, a.articles.split(",")):
        total, rows = search(oc, search=2, query=f'"형법 {art}"')
        n = 0
        for r in rows:
            if n == a.per_article:
                break
            n += take(r, art)
        print(f"{art}: 검색 {total}건, 고름 {n}건")
    if a.all:
        rows = list_all(oc)
        for i, row in enumerate(rows, 1):
            take(row, "전체")
            if i % 200 == 0:
                print(f"{i}/{len(rows)} 확인, 고름 {len(picked)}건", flush=True)
    total, _ = search(oc, display=1, JO="형법")
    rng = random.Random(a.seed)
    while not a.all and len(picked) < a.total:
        rows = search(oc, page=rng.randint(1, total), display=1, JO="형법")[1]
        if rows:
            take(rows[0], "무작위")
    result = [{"id": pid, "why": p["why"], **c} for pid, p in picked.items() for c in chunks(p)]
    (ROOT / "law" / "prec-chunks.json").write_text(json.dumps(result, ensure_ascii=False, indent=1), encoding="utf-8")
    size = [len(c["text"]) for c in result]
    print(f"판례 {len(picked)}건 (버린 것 {len(tried) - len(picked)}건), 청크 {len(result)}개, 평균 {sum(size) // len(size)}자, 최대 {max(size)}자")


if __name__ == "__main__":
    sys.exit(main())

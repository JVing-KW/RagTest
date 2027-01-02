#!/usr/bin/env python3
"""law/prec-chunks.json(fetch_prec.py 결과)을 bge-m3 로 임베딩해 RDS 의 판례 테이블에 넣는다.

    pip install 'psycopg[binary]'
    python3 scripts/load_prec.py            # 넣을 내용만 확인
    python3 scripts/load_prec.py --write    # 실제로 넣기

로컬과 서버가 같은 RDS 를 쓴다. 이 스크립트는 판례 테이블(RAG_PRECEDENT_TABLE, 기본 vector_store_prec)만 만들고 고친다.
같은 판례·순번은 같은 id 라 다시 실행해도 중복되지 않는다. 내용이 그대로인 청크는 건너뛴다.
"""
import argparse
import json
import re
import urllib.request
import uuid
from pathlib import Path

import psycopg

ROOT = Path(__file__).resolve().parent.parent


def load_env():
    lines = (ROOT / ".env").read_text(encoding="utf-8").splitlines()
    pairs = (x.split("=", 1) for x in lines if "=" in x and not x.startswith("#"))
    return {k.strip(): v.strip().strip("\"'") for k, v in pairs}


def embed(url, texts):
    req = urllib.request.Request(url + "/api/embed", json.dumps({"model": "bge-m3", "input": texts}).encode(),
                                 {"Content-Type": "application/json"})
    with urllib.request.urlopen(req, timeout=300) as res:
        return json.loads(res.read())["embeddings"]


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--write", action="store_true")
    ap.add_argument("--ollama", default="http://127.0.0.1:11434")
    a = ap.parse_args()
    env = load_env()
    table = env.get("RAG_PRECEDENT_TABLE", "vector_store_prec")
    if not re.fullmatch(r"vector_store_prec\w*", table):
        raise SystemExit(f"판례 테이블 이름이 아닙니다: {table}")
    seen, rows = {}, []
    for c in json.loads((ROOT / "law" / "prec-chunks.json").read_text(encoding="utf-8")):
        i = seen[c["id"]] = seen.get(c["id"], -1) + 1
        meta = {"source": c["cite"], "doc_type": "prec", "prec_id": c["id"], "case_no": c["case"], "decided_on": c["date"],
                "articles": c["articles"], "chunk_index": i}
        rows.append((str(uuid.uuid5(uuid.NAMESPACE_URL, f"law.go.kr/prec/{c['id']}/{i}")), c["text"],
                     json.dumps(meta, ensure_ascii=False)))
    print(f"판례 {len(seen)}건, 청크 {len(rows)}개 → {table}")
    if not a.write:
        return print("확인만 했습니다. 넣으려면 --write")
    with psycopg.connect(host=env["DB_HOST"], port=env.get("DB_PORT", "5432"), dbname=env.get("DB_NAME", "postgres"),
                         user=env["DB_USERNAME"], password=env["DB_PASSWORD"], sslmode=env.get("DB_SSLMODE", "require"),
                         connect_timeout=15) as db:
        db.execute(f"create table if not exists {table} (id uuid primary key, content text not null, "
                   "metadata json not null, embedding vector(1024) not null)")
        db.execute(f"create index if not exists {table}_embedding_idx on {table} using hnsw (embedding vector_cosine_ops)")
        db.commit()
        same = dict(db.execute(f"select id::text, content from {table}").fetchall())
        todo = [r for r in rows if same.get(r[0]) != r[1]]
        for n in range(0, len(todo), 10):
            part = todo[n:n + 10]
            vectors = embed(a.ollama, [r[1] for r in part])
            with db.cursor() as cur:  # executemany 는 한 번에 묶어 보낸다 (RDS 가 멀어 한 줄씩 보내면 느림)
                cur.executemany(f"insert into {table} values (%s, %s, %s, %s::vector) on conflict (id) do update set "
                                "content = excluded.content, metadata = excluded.metadata, embedding = excluded.embedding",
                                [(*r, str(e)) for r, e in zip(part, vectors)])
            db.commit()
            if n % 500 == 0:
                print(f"{n + len(part)}/{len(todo)}", flush=True)
        total, = db.execute(f"select count(*) from {table}").fetchone()
        print(f"넣거나 고친 청크 {len(todo)}개, 테이블 전체 {total}개")


if __name__ == "__main__":
    main()

"""fetch_law.py 변환 확인: API 모양의 가상 응답(testdata) → law.go.kr 모양 텍스트가 LawChunker 예제와 같은지.

    python3 scripts/test_fetch_law.py
"""
import sys
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
import fetch_law  # noqa: E402


class ConvertTest(unittest.TestCase):

    def test_가상_응답을_예제와_같은_텍스트로(self):
        import json
        data = json.loads((HERE / "testdata" / "sample-law-api.json").read_text(encoding="utf-8"))
        name, body, articles = fetch_law.to_text(data)

        sample = (HERE.parent / "src/test/resources/law/sample-law.txt").read_text(encoding="utf-8")
        expected = []
        for line in sample.splitlines():
            if line.startswith("부칙"):
                break
            if line.strip():
                expected.append(line)
        self.assertEqual(name, "은하수정거장 관리법")
        self.assertEqual(body.splitlines(), expected)
        self.assertEqual(articles, 5)   # 삭제된 제3조는 세지 않음

    def test_하나짜리는_객체_여러_줄은_배열(self):
        unit = {"조문여부": "조문", "조문내용": "제9조(예)", "항": {"항번호": "①", "항내용": ["① 첫 줄", "  둘째 줄 "]}}
        self.assertEqual(fetch_law.lines_of_article(unit), ["제9조(예) ① 첫 줄\n둘째 줄"])

    def test_날짜(self):
        self.assertEqual(fetch_law.ymd("20240209"), "2024. 2. 9.")


if __name__ == "__main__":
    unittest.main()

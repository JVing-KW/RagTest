package com.example.ragtest.law;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;
import org.springframework.ai.document.Document;

/** 실제 법령이 아닌, 법령과 같은 형식의 가상 문서(src/test/resources/law/sample-law.txt)로 확인한다. */
public class LawChunkerTest {

    static final Instant AT = Instant.parse("2026-12-21T00:00:00Z");

    public static String sample() throws IOException {
        try (InputStream in = LawChunkerTest.class.getResourceAsStream("/law/sample-law.txt")) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).strip();
        }
    }

    @Test
    void 조문과_항_단위로_자르고_삭제된_조문과_부칙은_뺀다() throws IOException {
        LawChunker.Parsed parsed = LawChunker.parse(sample(), "은하수.txt");

        assertThat(parsed.lawTitle()).isEqualTo("은하수정거장 관리법");
        assertThat(parsed.effectiveDate()).isEqualTo("2026. 1. 1.");
        assertThat(parsed.units()).extracting(LawChunker.Unit::key).containsExactly(
                "제1조", "제2조 제1항", "제2조 제2항",
                "제4조 제1항", "제4조 제2항", "제4조 제3항",
                "제4조의2 제1항", "제4조의2 제2항", "제5조");

        LawChunker.Unit p1 = parsed.units().get(1);
        assertThat(p1.text()).startsWith("① 이 법에서").contains("1. \"정거장\"", "2. \"구역\"").doesNotContain("②");
        assertThat(p1.heading()).isEqualTo("제1편 총칙 > 제1장 목적과 정의");
        assertThat(parsed.units().get(3).heading()).isEqualTo("제1편 총칙 > 제2장 관리 > 제1절 구역 관리");
        // 새 편이 시작되면 아래 장·절은 비운다
        assertThat(parsed.units().get(8).heading()).isEqualTo("제2편 벌칙");
        // 본문 속 "제4조제2항" 같은 참조는 조문 시작으로 보지 않는다
        assertThat(parsed.units().get(8).text()).isEqualTo("제4조제2항을 위반한 자는 100만원 이하의 과태료에 처한다.");
    }

    @Test
    void 청크_텍스트와_메타데이터() throws IOException {
        List<Document> chunks = LawChunker.chunksOf("은하수.txt", 3, sample(), "rawhash", AT);
        Document d = chunks.get(6);

        assertThat(d.getText()).isEqualTo("""
                은하수정거장 관리법 제1편 총칙 > 제2장 관리 > 제1절 구역 관리
                제4조의2(고양이 관리) ① 구역에서 기르는 고양이는 등록하여야 한다.""");
        assertThat(d.getMetadata())
                .containsEntry("source", "은하수.txt")
                .containsEntry("doc_type", "law")
                .containsEntry("version", 3)
                .containsEntry("chunk_key", "제4조의2 제1항")
                .containsEntry("article", "제4조의2")
                .containsEntry("article_title", "고양이 관리")
                .containsEntry("paragraph", 1)
                .containsEntry("chunk_index", 6)
                .containsEntry("effective_date", "2026. 1. 1.");
        // 같은 문서의 청크는 한 문서로 묶인다 (목록 화면)
        assertThat(chunks).extracting(c -> c.getMetadata().get("parent_document_id")).containsOnly(
                chunks.getFirst().getMetadata().get("parent_document_id"));
    }

    @Test
    void id에는_버전이_들어가지_않아서_개정돼도_같은_조항은_같은_id() throws IOException {
        List<Document> v1 = LawChunker.chunksOf("은하수.txt", 1, sample(), "a", AT);
        List<Document> v2 = LawChunker.chunksOf("은하수.txt", 2, sample().replace("3년간", "5년간"), "b", AT);

        assertThat(v2).extracting(Document::getId).containsExactlyElementsOf(v1.stream().map(Document::getId).toList());
        assertThat(v1.get(5).getId()).isEqualTo(LawChunker.chunkId("은하수.txt", "제4조 제3항"));
        assertThat(LawChunker.chunkId("다른법.txt", "제4조 제3항")).isNotEqualTo(v1.get(5).getId());
    }

    @Test
    void 개정본과_비교하면_바뀐_항만_임베딩_대상이고_없어진_조문은_삭제_대상() throws IOException {
        List<Document> v1 = LawChunker.chunksOf("은하수.txt", 1, sample(), "a", AT);
        Map<String, String> existing = hashes(v1);
        existing.put("00000000-0000-0000-0000-000000000000", null);   // 예전 방식(500토큰)으로 자른 청크

        String amended = sample()
                .replace("3년간", "5년간")                                                     // 제4조 제3항 수정
                .replace("제5조(벌칙) 제4조제2항을 위반한 자는 100만원 이하의 과태료에 처한다.\n", "")   // 제5조 삭제
                .replace("[본조신설 2025. 7. 1.]", "[본조신설 2025. 7. 1.]\n③ 검진 기록은 1년간 보관한다.");   // 제4조의2 제3항 신설
        List<Document> v2 = LawChunker.chunksOf("은하수.txt", 2, amended, "b", AT);
        LawChunker.Diff diff = LawChunker.diff(v2, existing);

        assertThat(diff.toEmbed()).extracting(d -> d.getMetadata().get("chunk_key"))
                .containsExactlyInAnyOrder("제4조 제3항", "제4조의2 제3항");
        assertThat(diff.added()).isEqualTo(1);
        assertThat(diff.updated()).isEqualTo(1);
        assertThat(diff.removed()).containsExactlyInAnyOrder(
                LawChunker.chunkId("은하수.txt", "제5조"), "00000000-0000-0000-0000-000000000000");
        assertThat(diff.unchanged()).hasSize(7);
        // 그대로인 조항도 메타데이터는 새 버전으로 고친다
        assertThat(diff.unchanged()).allSatisfy(d -> assertThat(d.getMetadata()).containsEntry("version", 2));
    }

    @Test
    void 같은_원본이면_바뀐_것이_없다() throws IOException {
        List<Document> v1 = LawChunker.chunksOf("은하수.txt", 1, sample(), "a", AT);
        assertThat(LawChunker.diff(v1, hashes(v1)).isEmpty()).isTrue();
    }

    @Test
    void 조문이_없거나_같은_조문이_두_번이면_거절() {
        assertThatThrownBy(() -> LawChunker.parse("그냥 메모입니다.", "메모.txt"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> LawChunker.parse("제1조(목적) 하나\n제1조(목적) 둘", "법.txt"))
                .hasMessageContaining("제1조");
    }

    @Test
    void 항_기호는_차례대로_나올_때만_항으로_본다() {
        LawChunker.Parsed p = LawChunker.parse("제1조(예) ① 첫째 항이다. ③ 은 기호일 뿐이다.\n② 둘째 항이다.", "법.txt");
        assertThat(p.units()).extracting(LawChunker.Unit::text)
                .containsExactly("① 첫째 항이다. ③ 은 기호일 뿐이다.", "② 둘째 항이다.");
        assertThat(p.lawTitle()).isEqualTo("법");
    }

    @Test
    void 메타데이터_JSON() {
        assertThat(LawChunker.metadataJson(Map.of("b", 2, "a", "따옴표\"와\n줄")))
                .isEqualTo("{\"a\":\"따옴표\\\"와\\n줄\",\"b\":2}");
    }

    /**
     * ragbatch 의 LawChunkerTest 에도 같은 값이 있다. 이 값이 바뀌면 청크 규칙이 바뀐 것이므로
     * ragbatch 의 LawChunker 도 똑같이 고치고 두 테스트의 값을 함께 바꾼다.
     */
    public static final String FINGERPRINT = "9d2634d7b09a30299662c9337995b7bda62b5f31480728a978b7e88957bfb2e5";

    @Test
    void ragbatch와_같은_결과() throws IOException {
        assertThat(fingerprint(LawChunker.chunksOf("은하수.txt", 1, sample(), "rawhash", AT))).isEqualTo(FINGERPRINT);
    }

    static String fingerprint(List<Document> chunks) {
        StringBuilder sb = new StringBuilder();
        for (Document d : chunks) {
            sb.append(d.getId()).append('\n').append(d.getText()).append('\n')
                    .append(LawChunker.metadataJson(d.getMetadata())).append('\n');
        }
        return LawChunker.sha256(sb.toString());
    }

    public static Map<String, String> hashes(List<Document> chunks) {
        return chunks.stream().collect(Collectors.toMap(Document::getId, d -> (String) d.getMetadata().get("chunk_hash"),
                (a, b) -> a, HashMap::new));
    }
}

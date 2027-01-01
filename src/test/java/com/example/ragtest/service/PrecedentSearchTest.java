package com.example.ragtest.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.springframework.ai.document.Document;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import com.example.ragtest.config.RagProperties;

class PrecedentSearchTest {

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final List<Document> found = List.of(new Document("제27조(불능범)"));

    private PrecedentSearch search(boolean enabled) {
        return new PrecedentSearch(jdbc, new RagProperties(4, 0.5, 0.34, null,
                new RagProperties.Precedent(enabled, "vector_store_prec", 0.6, 2, 4)));
    }

    @Test
    void 보기가_없으면_질문_전체로_찾는다() {
        assertThat(PrecedentSearch.queries("불능미수가 뭐야?")).containsExactly("불능미수가 뭐야?");
    }

    @Test
    void ㄱㄴ_보기는_나누고_답_조합과_직전_질문은_뺀다() {
        String q = """
                옳은 것을 모두 고른 것은?
                ㄱ. 책임론에 관한 첫 번째 설명이다.

                ㄴ. 심신장애에 관한 두 번째 설명이다.

                ① ㄱ ② ㄴ
                ③ ㄱ, ㄴ

                (직전 질문: 형법이 뭐야?)""";
        assertThat(PrecedentSearch.queries(q))
                .containsExactly("책임론에 관한 첫 번째 설명이다.", "심신장애에 관한 두 번째 설명이다.");
    }

    @Test
    void 번호_보기도_나눈다() {
        assertThat(PrecedentSearch.queries("옳은 것은?\n① 중상해에 관한 설명이다.\n② 특수폭행에 관한 설명이다."))
                .containsExactly("중상해에 관한 설명이다.", "특수폭행에 관한 설명이다.");
    }

    @Test
    void 나눌_수_없는_긴_질문은_찾지_않는다() {
        assertThat(PrecedentSearch.queries("가".repeat(601))).isEmpty();
    }

    @Test
    void 꺼져_있거나_임베딩할_수_없으면_원래_결과_그대로() {
        assertThat(search(false).append("불능미수", found, t -> Optional.of(List.of(new float[]{1})))).isSameAs(found);
        assertThat(search(true).append("불능미수", found, t -> Optional.empty())).isSameAs(found);
        verifyNoInteractions(jdbc);
    }

    @Test
    void 기준을_넘는_판례만_뒤에_붙인다() {
        whenQuery().thenReturn(List.of(precedent("a", 0.7), precedent("b", 0.59)));

        assertThat(search(true).append("불능미수", found, t -> Optional.of(List.of(new float[]{1}))))
                .extracting(Document::getText).containsExactly("제27조(불능범)", "판례 a");
    }

    @Test
    void 테이블이_없는_등_실패하면_원래_결과_그대로() {
        whenQuery().thenThrow(new IllegalStateException("relation does not exist"));

        assertThat(search(true).append("불능미수", found, t -> Optional.of(List.of(new float[]{1})))).isSameAs(found);
    }

    private org.mockito.stubbing.OngoingStubbing<List<Document>> whenQuery() {
        return when(jdbc.query(anyString(), org.mockito.ArgumentMatchers.<RowMapper<Document>>any(), any(Object[].class)));
    }

    private static Document precedent(String id, double score) {
        return Document.builder().id(id).text("판례 " + id).score(score).build();
    }
}

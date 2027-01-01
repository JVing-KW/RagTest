package com.example.ragtest.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.ai.document.Document;

import com.example.ragtest.config.RagProperties;
import com.example.ragtest.service.LawReferenceExpander.LawChunk;

class LawReferenceExpanderTest {

    private static final String MURDER = "제2편 각칙 > 제24장 살인의 죄";
    private static final String COMPLICITY = "제1편 총칙 > 제2장 죄 > 제3절 공범";

    private static LawChunk chunk(int index, String article, String title, int paragraph, String heading, String body) {
        return new LawChunk("id" + index, "형법.txt", "parent", index, article, title, paragraph, heading,
                "형법 " + heading + "\n" + article + "(" + title + ") " + body);
    }

    private static final List<LawChunk> LAW = List.of(
            chunk(0, "제30조", "공동정범", 0, COMPLICITY, "2인 이상이 공동하여 죄를 범한 때에는"),
            chunk(1, "제31조", "교사범", 1, COMPLICITY, "①타인을 교사하여"),
            chunk(2, "제31조", "교사범", 2, COMPLICITY, "②교사를 받은 자가"),
            chunk(3, "제32조", "종범", 0, COMPLICITY, "타인의 범죄를 방조한 자는"),
            chunk(4, "제33조", "공범과 신분", 0, COMPLICITY, "제30조부터 제32조까지의 규정을 적용한다."),
            chunk(5, "제250조", "살인, 존속살해", 1, MURDER, "①사람을 살해한 자는"),
            chunk(6, "제250조", "살인, 존속살해", 2, MURDER, "②자기 또는 배우자의 직계존속을 살해한 자는"),
            chunk(7, "제254조", "미수범", 0, MURDER, "제250조의 미수범은 처벌한다."),
            chunk(8, "제255조", "예비, 음모", 0, MURDER, "제250조의 죄를 범할 목적으로 예비 또는 음모한 자는"),
            chunk(9, "제256조", "자격정지의 병과", 0, MURDER, "제250조의 경우에"));

    private final DocumentQueryService documents = mock(DocumentQueryService.class);

    private LawReferenceExpander expander(boolean enabled, int max) {
        when(documents.lawSignature()).thenReturn("형법.txt:10:1:1");
        when(documents.lawChunks()).thenReturn(LAW);
        return new LawReferenceExpander(documents, new RagProperties(4, 0.5, 0.35, new RagProperties.LawReference(enabled, max), null));
    }

    private static Document hit(int index) {
        return Document.builder().id("id" + index).text(LAW.get(index).content()).score(0.6).build();
    }

    private static List<String> articles(List<Document> docs) {
        return docs.stream().map(d -> String.valueOf(d.getMetadata().get("article"))).toList();
    }

    @Test
    void 질문에_나온_미수범을_먼저_붙이고_원래_결과는_그대로_둔다() {
        Document murder = hit(6);
        List<Document> result = expander(true, 1).expand("존속살해 미수도 처벌돼?", List.of(murder));

        assertThat(result).hasSize(2);
        assertThat(result.getFirst()).isSameAs(murder);
        Document related = result.get(1);
        assertThat(related.getMetadata()).containsEntry("article", "제254조").containsEntry("related_to", "제250조");
        assertThat(related.getText()).startsWith("[관련 조문: 제250조를 가리키는 조문]").contains("미수범은 처벌한다");

        assertThat(articles(expander(true, 1).expand("살인을 준비, 예비만 해도 처벌돼?", List.of(hit(5)))).getLast())
                .isEqualTo("제255조");
    }

    @Test
    void 가리켜지는_조문은_항을_합쳐_하나로_붙인다() {
        List<Document> result = expander(true, 3).expand("신분이 없는 사람이 가담하면?", List.of(hit(4)));

        assertThat(articles(result.subList(1, 4))).containsExactly("제30조", "제31조", "제32조");
        assertThat(result.get(2).getText()).contains("①타인을 교사하여", "②교사를 받은 자가");
    }

    @Test
    void 이미_찾은_조문은_다시_넣지_않는다() {
        assertThat(expander(true, 3).expand("살인 미수", List.of(hit(5), hit(7)))).extracting(Document::getId)
                .containsExactly("id5", "id7", "id8", "id9");
    }

    @Test
    void 검색된_조문_여러_개와_연결된_조문을_먼저_붙인다() {
        String theft = "제2편 각칙 > 제38장 절도와 강도의 죄";
        String fraud = "제2편 각칙 > 제39장 사기와 공갈의 죄";
        when(documents.lawSignature()).thenReturn("v");
        when(documents.lawChunks()).thenReturn(List.of(
                chunk(0, "제333조", "강도", 0, theft, "폭행 또는 협박으로"),
                chunk(1, "제341조", "상습범", 0, theft, "상습으로 제333조의 죄를 범한 자는"),
                chunk(2, "제347조", "사기", 0, fraud, "사람을 기망하여"),
                chunk(3, "제351조", "상습범", 0, fraud, "상습으로 제347조의 죄를 범한 자는"),
                chunk(4, "제352조", "미수범", 0, fraud, "제347조와 제351조의 미수범은 처벌한다.")));
        LawReferenceExpander expander = new LawReferenceExpander(documents,
                new RagProperties(4, 0.5, 0.35, new RagProperties.LawReference(true, 1), null));

        // 1위는 절도·강도의 상습범이지만, 사기(제347조)와 상습범(제351조) 둘 다와 이어진 제352조가 먼저
        List<Document> found = List.of(new Document("id1", "", java.util.Map.of()),
                new Document("id2", "", java.util.Map.of()), new Document("id3", "", java.util.Map.of()));
        assertThat(articles(expander.expand("사기를 상습으로 하면?", found)).getLast()).isEqualTo("제352조");
    }

    @Test
    void 법령이_아니거나_꺼져_있거나_실패하면_검색_결과_그대로() {
        List<Document> other = List.of(new Document("회사 소개"));
        assertThat(expander(true, 3).expand("질문", other)).isSameAs(other);

        List<Document> found = List.of(hit(5));
        assertThat(expander(false, 3).expand("살인 미수", found)).isSameAs(found);

        LawReferenceExpander broken = expander(true, 3);
        when(documents.lawSignature()).thenThrow(new IllegalStateException("DB"));
        assertThat(broken.expand("살인 미수", found)).isSameAs(found);
    }

    @Test
    void 색인은_법령이_바뀔_때만_다시_만든다() {
        LawReferenceExpander expander = expander(true, 3);
        expander.expand("살인", List.of(hit(5)));
        expander.expand("살인", List.of(hit(5)));
        verify(documents, times(1)).lawChunks();

        when(documents.lawSignature()).thenReturn("형법.txt:10:2:2");
        expander.expand("살인", List.of(hit(5)));
        verify(documents, times(2)).lawChunks();
    }
}

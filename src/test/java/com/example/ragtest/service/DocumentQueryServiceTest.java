package com.example.ragtest.service;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class DocumentQueryServiceTest {

    @Test
    void 질문에서_조사와_흔한_말을_빼고_낱말을_뽑는다() {
        assertThat(DocumentQueryService.keywords("이기우의 경력과 담당 업무를 알려줘"))
                .containsExactly("이기우", "경력", "담당", "업무");
        assertThat(DocumentQueryService.keywords("위브솔루션즈가 받은 인증이나 특허는 뭐야?"))
                .contains("위브솔루션즈", "인증이나", "특허");
    }

    @Test
    void 한_글자와_빈_질문은_무시한다() {
        assertThat(DocumentQueryService.keywords("a 나 ?")).isEmpty();
        assertThat(DocumentQueryService.keywords(null)).isEmpty();
    }
}

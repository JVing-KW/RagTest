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
    void 죄_범_어미를_떼서_조문_표현과_맞춘다() {
        assertThat(DocumentQueryService.keywords("사기죄는 어떻게 처벌돼?")).containsExactly("사기", "처벌");
        assertThat(DocumentQueryService.keywords("외환죄는 예비범 처벌을 해")).containsExactly("외환", "예비", "처벌");
        assertThat(DocumentQueryService.keywords("존속살해는 어떤 처벌을 받아?")).containsExactly("존속살해", "처벌");
        // 두 글자 낱말은 그대로 (누범, 살해)
        assertThat(DocumentQueryService.keywords("누범 살해")).containsExactly("누범", "살해");
    }

    @Test
    void 한_글자와_빈_질문은_무시한다() {
        assertThat(DocumentQueryService.keywords("a 나 ?")).isEmpty();
        assertThat(DocumentQueryService.keywords(null)).isEmpty();
    }
}

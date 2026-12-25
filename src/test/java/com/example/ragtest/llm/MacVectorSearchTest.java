package com.example.ragtest.llm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

class MacVectorSearchTest {

    @Test
    void 주소가_없으면_꺼져_있고_빈_값() {
        MacVectorSearch search = new MacVectorSearch("", "1h", "bge-m3", "vector_store_bge_m3", 1024, mock(JdbcTemplate.class));

        assertThat(search.isConfigured()).isFalse();
        assertThat(search.search("존속살해", 4, 0.5)).isEmpty();
    }

    @Test
    void Mac_이_응답하지_않으면_DB_를_건드리지_않고_빈_값() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        // 아무것도 듣고 있지 않은 포트 → 상태 확인에서 바로 실패
        MacVectorSearch search = new MacVectorSearch("http://127.0.0.1:1", "1h", "bge-m3", "vector_store_bge_m3", 1024, jdbc);

        assertThat(search.isConfigured()).isTrue();
        assertThat(search.search("존속살해", 4, 0.5)).isEmpty();
        verifyNoInteractions(jdbc);
    }
}

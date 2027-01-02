package com.example.ragtest.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Optional;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.AbstractMockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import com.example.ragtest.config.AdminAuth;
import com.example.ragtest.document.DocumentRaw;
import com.example.ragtest.document.DocumentRawRepository;
import com.example.ragtest.llm.OllamaHealth;
import com.example.ragtest.service.DocumentIngestionService;
import com.example.ragtest.service.DocumentQueryService;
import com.example.ragtest.service.IngestQueueService;

/** 작은 새 문서는 누구나, 큰 문서(청크 기준)와 이미 있는 문서의 교체는 관리자 토큰이 있어야 등록된다. */
class DocumentControllerAuthTest {

    private static final String SMALL = "누구나 올릴 수 있는 짧은 메모입니다.";
    private static final String LARGE = IntStream.range(0, 800).mapToObj(i -> i + "번째 문장입니다. 긴 문서를 만듭니다.")
            .collect(Collectors.joining(" "));
    /** 조문마다 청크 하나. 글자 수는 적어도 9개 조문이면 큰 문서다 */
    private static final String LAW = "시험법\n" + IntStream.rangeClosed(1, 9)
            .mapToObj(i -> "제" + i + "조(제목" + i + ") 내용 " + i + "입니다.").collect(Collectors.joining("\n"));

    private final VectorStore vectorStore = mock(VectorStore.class);
    private final DocumentRawRepository rawRepository = mock(DocumentRawRepository.class);
    private final DocumentQueryService queryService = mock(DocumentQueryService.class);
    private final IngestQueueService queue = mock(IngestQueueService.class);
    private final OllamaHealth ollamaHealth = mock(OllamaHealth.class);

    DocumentControllerAuthTest() {
        when(ollamaHealth.isUp()).thenReturn(true);
        when(rawRepository.findFirstByDocKeyOrderByVersionDesc(anyString())).thenReturn(Optional.empty());
    }

    private MockMvc mvc(String adminToken) {
        // 배치 기준(1000)을 크게 잡아, 관리자 기준(9)이 배치 기준과 따로 동작하는지도 본다
        var ingestion = new DocumentIngestionService(vectorStore, rawRepository, queryService, queue, ollamaHealth, 1000, 9);
        return MockMvcBuilders.standaloneSetup(new DocumentController(
                ingestion, queryService, new AdminAuth(adminToken), queue)).build();
    }

    private static AbstractMockHttpServletRequestBuilder<?> text(String content) {
        return post("/api/documents").contentType(MediaType.APPLICATION_JSON)
                .content("{\"source\":\"a.txt\",\"content\":\"" + content + "\"}");
    }

    private static AbstractMockHttpServletRequestBuilder<?> file(String content) {
        return multipart("/api/documents/upload").file(new MockMultipartFile("file", "a.txt", "text/plain", content.getBytes()));
    }

    private static AbstractMockHttpServletRequestBuilder<?> law() {
        return multipart("/api/documents/upload").file(new MockMultipartFile("file", "law.txt", "text/plain", LAW.getBytes()))
                .param("type", "law");
    }

    @Test
    void 작은_문서는_토큰_없이_등록된다() throws Exception {
        mvc("secret").perform(text(SMALL)).andExpect(status().isOk());
        mvc("").perform(file(SMALL)).andExpect(status().isOk());
        verify(vectorStore, org.mockito.Mockito.times(2)).add(any());
    }

    @Test
    void 큰_문서는_토큰이_없거나_틀리면_거절하고_아무것도_바꾸지_않는다() throws Exception {
        mvc("secret").perform(text(LARGE)).andExpect(status().isUnauthorized());
        mvc("secret").perform(file(LARGE).header(AdminAuth.HEADER, "wrong")).andExpect(status().isUnauthorized());
        mvc("secret").perform(law()).andExpect(status().isUnauthorized());
        mvc("").perform(file(LARGE)).andExpect(status().isNotFound());

        verifyNoInteractions(vectorStore);
        verify(rawRepository, never()).save(any(DocumentRaw.class));
        verify(queue, never()).enqueue(anyString(), anyInt(), anyInt());
    }

    @Test
    void 큰_문서는_관리자_토큰이_맞으면_등록된다() throws Exception {
        mvc("secret").perform(text(LARGE).header(AdminAuth.HEADER, "secret")).andExpect(status().isOk());
        mvc("secret").perform(law().header(AdminAuth.HEADER, "secret")).andExpect(status().isOk());
        verify(vectorStore, org.mockito.Mockito.times(2)).add(any());
    }

    @Test
    void 이미_있는_문서는_작아도_관리자만_바꾼다() throws Exception {
        when(rawRepository.findFirstByDocKeyOrderByVersionDesc("a.txt"))
                .thenReturn(Optional.of(DocumentRaw.of("a.txt", 1, "예전 내용", "예전해시")));
        // 검색되는 문서
        when(queryService.countBySource("a.txt")).thenReturn(23);
        mvc("secret").perform(file(SMALL)).andExpect(status().isUnauthorized());
        // 아직 배치를 기다려 청크가 없는 문서
        when(queryService.countBySource("a.txt")).thenReturn(0);
        when(queue.hasOpen("a.txt")).thenReturn(true);
        mvc("secret").perform(text(SMALL)).andExpect(status().isUnauthorized());
        verifyNoInteractions(vectorStore);
        verify(rawRepository, never()).save(any(DocumentRaw.class));

        mvc("secret").perform(text(SMALL).header(AdminAuth.HEADER, "secret")).andExpect(status().isOk());
        verify(vectorStore).add(any());
    }

    @Test
    void 삭제된_문서의_이름은_누구나_다시_쓸_수_있다() throws Exception {
        when(rawRepository.findFirstByDocKeyOrderByVersionDesc("a.txt"))
                .thenReturn(Optional.of(DocumentRaw.of("a.txt", 1, "예전 내용", "예전해시")));
        mvc("secret").perform(text(SMALL)).andExpect(status().isOk());
    }

    @Test
    void 기준은_청크_9개부터다() {
        var ingestion = new DocumentIngestionService(vectorStore, rawRepository, queryService, queue, ollamaHealth, 1000, 9);
        int[] checks = {0};
        ingestion.ingest(LAW.substring(0, LAW.lastIndexOf('\n')), "8.txt", "law", () -> checks[0]++);
        assertThat(checks[0]).isZero();
        ingestion.ingest(LAW, "9.txt", "law", () -> checks[0]++);
        assertThat(checks[0]).isEqualTo(1);
    }
}

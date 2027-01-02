package com.example.ragtest.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.function.Supplier;

import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.AbstractMockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import com.example.ragtest.config.AdminAuth;
import com.example.ragtest.service.DocumentIngestionService;
import com.example.ragtest.service.DocumentQueryService;
import com.example.ragtest.service.IngestQueueService;

/** 문서를 바꾸는 API 는 관리자 토큰이 있어야만 동작한다. */
class DocumentControllerAuthTest {

    private final DocumentIngestionService ingestion = mock(DocumentIngestionService.class);
    private final IngestQueueService queue = mock(IngestQueueService.class);

    private final List<Supplier<AbstractMockHttpServletRequestBuilder<?>>> writes = List.of(
            () -> post("/api/documents").contentType(MediaType.APPLICATION_JSON)
                    .content("{\"source\":\"a.txt\",\"content\":\"내용\"}"),
            () -> multipart("/api/documents/upload").file(new MockMultipartFile("file", "a.txt", "text/plain", "내용".getBytes())),
            () -> post("/api/documents/jobs/7/restart"));

    private MockMvc mvc(String adminToken) {
        return MockMvcBuilders.standaloneSetup(new DocumentController(
                ingestion, mock(DocumentQueryService.class), new AdminAuth(adminToken), queue)).build();
    }

    @Test
    void 토큰이_없거나_틀리면_401이고_아무것도_바꾸지_않는다() throws Exception {
        for (var write : writes) {
            mvc("secret").perform(write.get()).andExpect(status().isUnauthorized());
            mvc("secret").perform(write.get().header(AdminAuth.HEADER, "wrong")).andExpect(status().isUnauthorized());
        }
        verifyNoInteractions(ingestion, queue);
    }

    @Test
    void 서버에_토큰이_설정되지_않았으면_404() throws Exception {
        for (var write : writes) {
            mvc("").perform(write.get().header(AdminAuth.HEADER, "")).andExpect(status().isNotFound());
        }
        verifyNoInteractions(ingestion, queue);
    }

    @Test
    void 토큰이_맞으면_처리한다() throws Exception {
        for (var write : writes) {
            mvc("secret").perform(write.get().header(AdminAuth.HEADER, "secret")).andExpect(status().isOk());
        }
        verify(ingestion, org.mockito.Mockito.times(2)).ingest(any(), any(), any());
        verify(queue).retry(7L);
    }
}

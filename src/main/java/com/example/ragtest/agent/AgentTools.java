package com.example.ragtest.agent;

import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.TextStyle;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.document.Document;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.stereotype.Component;

import com.example.ragtest.config.RagProperties;
import com.example.ragtest.service.DocumentQueryService;

/**
 * 에이전트가 쓸 수 있는 도구. 메서드 하나가 도구 하나다.
 * <p>
 * {@code @Tool} 의 description 과 {@code @ToolParam} 의 설명은 모델에게 그대로 전달되므로,
 * 모델이 "언제 이 도구를 써야 하는지" 알 수 있게 짧고 분명하게 쓴다.
 * 돌려주는 문자열도 모델이 읽는 글이다.
 */
@Component
public class AgentTools {

    /** 검색된 문서를 모으는 목록을 ToolContext 에 넣을 때 쓰는 키 (출처 표시용) */
    public static final String FOUND_DOCUMENTS = "foundDocuments";

    /** Colab T4 의 기본 컨텍스트(4096 토큰)를 넘지 않도록 검색 결과를 줄여서 돌려준다 */
    static final int SEARCH_TOP_K = 3;
    static final int MAX_CHUNK_CHARS = 600;

    private static final ZoneId KST = ZoneId.of("Asia/Seoul");

    private final VectorStore vectorStore;
    private final DocumentQueryService documentQueryService;
    private final RagProperties ragProperties;

    public AgentTools(VectorStore vectorStore, DocumentQueryService documentQueryService, RagProperties ragProperties) {
        this.vectorStore = vectorStore;
        this.documentQueryService = documentQueryService;
        this.ragProperties = ragProperties;
    }

    @Tool(description = "등록된 문서에서 질문과 관련된 내용을 의미 검색한다. "
            + "사람, 회사, 프로젝트, 제품, 문서 내용에 관한 질문이면 답하기 전에 먼저 이 도구를 쓴다.")
    public String searchDocuments(
            @ToolParam(description = "검색할 내용. 질문의 핵심 단어를 담은 짧은 한국어 문장") String query,
            ToolContext toolContext) {
        if (query == null || query.isBlank()) {
            return "검색어가 비어 있습니다. 검색할 내용을 넣어 다시 호출하세요.";
        }
        List<Document> docs = vectorStore.similaritySearch(SearchRequest.builder()
                .query(query.strip())
                .topK(SEARCH_TOP_K)
                .similarityThreshold(ragProperties.similarityThreshold())
                .build());
        if (docs == null || docs.isEmpty()) {
            return "관련 문서를 찾지 못했습니다. 다른 검색어로 다시 검색하거나, 문서에 없다고 답하세요.";
        }
        collect(toolContext, docs);

        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < docs.size(); i++) {
            Document d = docs.get(i);
            String text = d.getText() == null ? "" : d.getText().replaceAll("\\s+", " ").strip();
            if (text.length() > MAX_CHUNK_CHARS) {
                text = text.substring(0, MAX_CHUNK_CHARS) + "…";
            }
            sb.append("[").append(i + 1).append("] 문서: ").append(d.getMetadata().getOrDefault("source", "unknown"));
            if (d.getScore() != null) {
                sb.append(String.format(" (관련도 %.2f)", d.getScore()));
            }
            sb.append("\n").append(text).append("\n\n");
        }
        return sb.toString().strip();
    }

    @Tool(description = "등록된 문서 목록(문서 이름과 청크 수)을 조회한다. 어떤 문서가 있는지 물을 때 쓴다.")
    public String listDocuments() {
        List<DocumentQueryService.DocumentSummary> docs = documentQueryService.list();
        if (docs.isEmpty()) {
            return "등록된 문서가 없습니다.";
        }
        StringBuilder sb = new StringBuilder("등록된 문서 ").append(docs.size()).append("개:\n");
        for (DocumentQueryService.DocumentSummary d : docs) {
            sb.append("- ").append(d.source()).append(" (청크 ").append(d.chunks()).append("개)\n");
        }
        return sb.toString().strip();
    }

    @Tool(description = "현재 한국 시간(날짜, 요일, 시각)을 알려 준다. 오늘 날짜나 기간 계산이 필요할 때 쓴다.")
    public String currentDateTime() {
        ZonedDateTime now = ZonedDateTime.now(KST);
        return now.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))
                + " (" + now.getDayOfWeek().getDisplayName(TextStyle.FULL, Locale.KOREAN) + ", 한국 시간)";
    }

    @SuppressWarnings("unchecked")
    private static void collect(ToolContext toolContext, List<Document> docs) {
        if (toolContext == null) {
            return;
        }
        Map<String, Object> context = toolContext.getContext();
        if (context.get(FOUND_DOCUMENTS) instanceof List<?> found) {
            ((List<Document>) found).addAll(docs);
        }
    }
}

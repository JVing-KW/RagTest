package com.example.ragtest.service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.document.Document;
import org.springframework.stereotype.Service;

import com.example.ragtest.config.RagProperties;
import com.example.ragtest.law.LawReferences;
import com.example.ragtest.law.LawReferences.Kind;
import com.example.ragtest.law.LawReferences.Reference;

/**
 * 검색으로 찾은 법령 조문에, 번호로 연결된 조문을 덧붙인다 (양방향, 한 걸음).
 * 예: 제250조(살인)를 찾으면 그것을 가리키는 제254조(미수범)도 근거에 넣는다.
 * <p>
 * 참조는 벡터 테이블에 있는 법령 청크에서 규칙으로 뽑아 메모리에 둔다. 문서 버전이 바뀌면 다시 만든다.
 * 법령이 아닌 문서는 그대로 두고, 덧붙이다 실패해도 원래 검색 결과를 돌려준다.
 */
@Service
public class LawReferenceExpander {

    /** 덧붙인 조문에만 있는 메타데이터. 값은 연결된 조문 (예: 제250조) */
    public static final String RELATED_TO = "related_to";

    private static final Logger log = LoggerFactory.getLogger(LawReferenceExpander.class);

    private final DocumentQueryService documents;
    private final RagProperties.LawReference settings;
    private volatile Index index = new Index("", List.of());

    public LawReferenceExpander(DocumentQueryService documents, RagProperties properties) {
        this.documents = documents;
        this.settings = properties.lawReference();
    }

    /** 검색 결과(관련도 순) 뒤에 관련 조문을 최대 max-extra 개 붙인다. 원래 결과는 줄이거나 바꾸지 않는다 */
    public List<Document> expand(String question, List<Document> found) {
        if (!settings.enabled() || settings.maxExtra() < 1 || found == null || found.isEmpty()) {
            return found;
        }
        try {
            List<Document> related = related(question, found, currentIndex(), settings.maxExtra());
            if (related.isEmpty()) {
                return found;
            }
            log.info("관련 조문 {}건 추가: {}", related.size(),
                    related.stream().map(d -> d.getMetadata().get("article")).toList());
            List<Document> all = new ArrayList<>(found);
            all.addAll(related);
            return List.copyOf(all);
        } catch (RuntimeException e) {
            log.warn("관련 조문 추가 실패 (검색 결과만 사용): {}", e.getMessage());
            return found;
        }
    }

    private Index currentIndex() {
        String signature = documents.lawSignature();
        Index current = index;
        if (!current.signature.equals(signature)) {
            current = new Index(signature, documents.lawChunks());
            index = current;
            log.info("법령 참조 색인 생성: 조문·항 {}개, 참조 {}개", current.byId.size(), current.referenceCount);
        }
        return current;
    }

    /**
     * 우선순위: ① 질문에 제목이나 번호가 나온 조문 ② 장 전체를 가리키는 참조("본장의 죄")는 뒤로
     * ③ 검색된 조문 여러 개와 연결된 것 ④ 검색 순위가 높은 조문에 연결된 것 ⑤ 같은 장에서 가리키는 조문(미수범·상습범 등) → 가리켜지는 조문 → 다른 장에서 가리키는 조문
     */
    static List<Document> related(String question, List<Document> found, Index index, int max) {
        Set<String> present = new HashSet<>();
        found.forEach(d -> present.add(d.getId()));
        Map<String, Candidate> candidates = new LinkedHashMap<>();
        for (int rank = 0; rank < found.size(); rank++) {
            LawChunk hit = index.byId.get(found.get(rank).getId());
            if (hit == null) {
                continue;
            }
            // 이 조문을 가리키는 조문: 가리키는 문장이 있는 항만 넣는다
            for (Reference r : index.incoming.getOrDefault(hit.articleKey(), List.of())) {
                if (r.toParagraph() != 0 && hit.paragraph() != 0 && r.toParagraph() != hit.paragraph()) {
                    continue;
                }
                List<LawChunk> chunks = index.chunks(hit.source(), r.fromArticle(), r.fromParagraph());
                boolean sameChapter = !chunks.isEmpty()
                        && java.util.Objects.equals(LawReferences.chapterOf(hit.heading()),
                                LawReferences.chapterOf(chunks.getFirst().heading()));
                offer(candidates, chunks, present, question, hit, rank, sameChapter ? 0 : 2, r.kind(), true);
            }
            // 이 조문이 가리키는 조문. "본장의 죄"가 가리키는 장 전체는 넣지 않는다
            for (Reference r : index.outgoing.getOrDefault(hit.articleKey(), List.of())) {
                if (r.fromParagraph() == hit.paragraph() && r.kind() != Kind.CHAPTER) {
                    offer(candidates, index.chunks(hit.source(), r.toArticle(), r.toParagraph()), present, question,
                            hit, rank, 1, r.kind(), false);
                }
            }
        }
        // 같은 조문의 항이 따로 후보가 될 수 있으므로 조문 수가 아니라 덧붙인 문서 수로 센다
        List<Document> related = new ArrayList<>();
        Set<String> used = new HashSet<>();
        for (Candidate c : candidates.values().stream().sorted(Candidate.ORDER).toList()) {
            List<LawChunk> fresh = c.chunks.stream().filter(k -> !used.contains(k.id())).toList();
            if (fresh.isEmpty()) {
                continue;
            }
            fresh.forEach(k -> used.add(k.id()));
            related.add(toDocument(c, fresh));
            if (related.size() == max) {
                break;
            }
        }
        return related;
    }

    private static void offer(Map<String, Candidate> candidates, List<LawChunk> chunks, Set<String> present,
                              String question, LawChunk hit, int rank, int tier, Kind kind, boolean incoming) {
        // 조문 전체를 가리키는데 그 조문의 한 항이라도 이미 검색됐으면 나머지 항을 끌어오지 않는다
        if (chunks.isEmpty() || chunks.stream().anyMatch(c -> present.contains(c.id()))) {
            return;
        }
        Candidate c = new Candidate(chunks, hit, mentioned(question, chunks.getFirst()), kind == Kind.CHAPTER,
                Set.of(hit.article()), rank, tier, incoming);
        String key = String.join(",", chunks.stream().map(LawChunk::id).toList());
        candidates.merge(key, c, Candidate::merge);
    }

    /** 질문에 조문 번호("제254조")나 제목의 낱말("미수", "상습")이 있는가. 제목의 "미수범" 은 "미수" 로 본다 */
    static boolean mentioned(String question, LawChunk chunk) {
        if (question == null) {
            return false;
        }
        if (java.util.regex.Pattern.compile(java.util.regex.Pattern.quote(chunk.article()) + "(?!의\\d)").matcher(question).find()) {
            return true;
        }
        for (String word : chunk.title().split("[^\\p{L}\\p{N}]+")) {
            String stem = word.length() >= 3 ? word.replaceFirst("(죄|범)$", "") : word;
            if (stem.length() >= 2 && question.contains(stem)) {
                return true;
            }
        }
        return false;
    }

    private static Document toDocument(Candidate c, List<LawChunk> chunks) {
        LawChunk first = chunks.getFirst();
        StringBuilder text = new StringBuilder("[관련 조문: ").append(c.hit.article())
                .append(c.incoming ? "를 가리키는 조문]\n" : "가 가리키는 조문]\n")
                .append(first.content());
        chunks.stream().skip(1).forEach(k -> text.append('\n').append(k.body()));
        Map<String, Object> metadata = new HashMap<>();
        metadata.put("source", first.source());
        metadata.put("doc_type", "law");
        metadata.put("article", first.article());
        metadata.put("chunk_index", first.index());
        metadata.put(RELATED_TO, c.hit.article());
        if (first.parentId() != null) {
            metadata.put("parent_document_id", first.parentId());
        }
        return Document.builder().id(first.id()).text(text.toString()).metadata(metadata).build();
    }

    private record Candidate(List<LawChunk> chunks, LawChunk hit, boolean mentioned, boolean chapter,
                             Set<String> linkedHits, int rank, int tier, boolean incoming) {
        static final Comparator<Candidate> ORDER = Comparator
                .comparing((Candidate c) -> !c.mentioned)
                .thenComparing(Candidate::chapter)
                .thenComparing(c -> -c.linkedHits.size())
                .thenComparingInt(Candidate::rank)
                .thenComparingInt(Candidate::tier)
                .thenComparingInt(c -> c.chunks.getFirst().index());

        /** 같은 조문이 여러 검색 결과와 연결되면 더 앞선 관계를 남기고, 연결된 조문을 합친다 ("본장의 죄"는 세지 않는다) */
        static Candidate merge(Candidate a, Candidate b) {
            if (a.chapter != b.chapter) {
                return a.chapter ? b : a;
            }
            Candidate best = a.rank < b.rank || (a.rank == b.rank && a.tier <= b.tier) ? a : b;
            Set<String> hits = new HashSet<>(a.linkedHits);
            hits.addAll(b.linkedHits);
            return new Candidate(best.chunks, best.hit, best.mentioned, best.chapter, hits, best.rank, best.tier, best.incoming);
        }
    }

    /** 벡터 테이블의 법령 청크 하나 (조문·항) */
    public record LawChunk(String id, String source, String parentId, int index, String article, String title, int paragraph,
                           String heading, String content) {

        /** 법령 이름·편장절 줄과 "제250조(살인, 존속살해) " 를 뺀 본문 */
        String body() {
            String line = content.substring(content.indexOf('\n') + 1);
            String prefix = article + "(" + title + ")";
            return line.startsWith(prefix) ? line.substring(prefix.length()).strip() : line;
        }

        String articleKey() {
            return source + "\u0000" + article;
        }
    }

    /** 법령마다 뽑은 참조를 양방향으로 찾을 수 있게 정리한 것 */
    static final class Index {
        final String signature;
        final Map<String, LawChunk> byId = new HashMap<>();
        final Map<String, List<LawChunk>> byArticle = new HashMap<>();
        final Map<String, List<Reference>> incoming = new HashMap<>();
        final Map<String, List<Reference>> outgoing = new HashMap<>();
        final int referenceCount;

        Index(String signature, List<LawChunk> chunks) {
            this.signature = signature;
            Map<String, List<LawChunk>> bySource = new LinkedHashMap<>();
            for (LawChunk c : chunks) {
                byId.put(c.id(), c);
                byArticle.computeIfAbsent(c.articleKey(), k -> new ArrayList<>()).add(c);
                bySource.computeIfAbsent(c.source(), k -> new ArrayList<>()).add(c);
            }
            int count = 0;
            for (Map.Entry<String, List<LawChunk>> law : bySource.entrySet()) {
                List<Reference> references = LawReferences.extract(law.getValue().stream()
                        .map(c -> new LawReferences.Source(c.article(), c.paragraph(), c.heading(), c.body())).toList());
                for (Reference r : references) {
                    incoming.computeIfAbsent(law.getKey() + "\u0000" + r.toArticle(), k -> new ArrayList<>()).add(r);
                    outgoing.computeIfAbsent(law.getKey() + "\u0000" + r.fromArticle(), k -> new ArrayList<>()).add(r);
                }
                count += references.size();
            }
            this.referenceCount = count;
        }

        /** 그 조문의 항. paragraph 0 이면 조문 전체 */
        List<LawChunk> chunks(String source, String article, int paragraph) {
            return byArticle.getOrDefault(source + "\u0000" + article, List.of()).stream()
                    .filter(c -> paragraph == 0 || c.paragraph() == paragraph).toList();
        }
    }
}

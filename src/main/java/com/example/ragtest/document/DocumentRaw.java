package com.example.ragtest.document;

import java.time.Instant;

import org.hibernate.annotations.CreationTimestamp;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * 업로드한 문서의 원본. 버전마다 한 행씩 쌓인다. 테이블(document_raw)은 ddl-auto=update 로 자동 생성된다.
 * <p>
 * 벡터 테이블의 청크는 이 원본의 최신 버전에서 만들어진 결과물이다.
 * 원본이 남아 있으므로 바뀌었는지(해시 비교), 무엇이 바뀌었는지(버전끼리 비교)를 알 수 있고,
 * 청크 규칙이 바뀌어도 원본으로 다시 만들 수 있다.
 */
@Entity
@Table(name = "document_raw",
        uniqueConstraints = @UniqueConstraint(name = "uk_document_raw_key_version", columnNames = {"doc_key", "version"}),
        indexes = @Index(name = "idx_document_raw_key_latest", columnList = "doc_key, is_latest"))
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class DocumentRaw {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** 문서 고유 이름. 지금은 NFC 로 정규화한 파일 이름(source) */
    @Column(name = "doc_key", nullable = false, length = 300)
    private String docKey;

    /** 1부터 시작해서 내용이 바뀔 때마다 1씩 늘어난다 */
    @Column(nullable = false)
    private int version;

    /** 정규화한 원본 내용 */
    @Column(nullable = false, columnDefinition = "text")
    private String content;

    /** 정규화한 내용의 SHA-256 (16진수 64자) */
    @Column(name = "content_hash", nullable = false, length = 64)
    private String contentHash;

    /** 자르는 방식. null = 일반 문서(500토큰 단위), "law" = 법령(조문·항 단위, LawChunker) */
    @Column(name = "doc_type", length = 20)
    private String docType;

    @Column(name = "is_latest", nullable = false)
    private boolean latest;

    @CreationTimestamp
    @Column(name = "loaded_at", nullable = false, updatable = false)
    private Instant loadedAt;

    public static DocumentRaw of(String docKey, int version, String content, String contentHash) {
        return of(docKey, version, content, contentHash, null);
    }

    public static DocumentRaw of(String docKey, int version, String content, String contentHash, String docType) {
        DocumentRaw raw = new DocumentRaw();
        raw.docType = docType;
        raw.docKey = docKey;
        raw.version = version;
        raw.content = content;
        raw.contentHash = contentHash;
        raw.latest = true;
        return raw;
    }

    /** 새 버전이 들어와서 더 이상 최신이 아님 */
    public void markOutdated() {
        this.latest = false;
    }
}

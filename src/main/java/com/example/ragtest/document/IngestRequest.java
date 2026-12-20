package com.example.ragtest.document;

import java.time.Instant;

import org.hibernate.annotations.CreationTimestamp;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * 큰 문서의 임베딩·저장 대기열 (ingest_request). RagTest 가 원본을 저장하면서 PENDING 으로 넣고,
 * 별도 배치 서버(ragbatch)가 정해진 시간에 PENDING 을 가져가 처리한 뒤 상태를 바꾼다.
 * 두 서버는 이 테이블과 document_raw, 벡터 테이블만 함께 쓰고 서로 직접 호출하지 않는다.
 * <p>
 * 테이블은 RagTest 의 ddl-auto=update 로 만들어진다. 컬럼을 바꾸면 ragbatch 쪽 SQL 도 같이 바꿔야 한다.
 */
@Entity
@Table(name = "ingest_request", indexes = {
        @Index(name = "idx_ingest_request_status", columnList = "status, id"),
        @Index(name = "idx_ingest_request_doc", columnList = "doc_key, id")})
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class IngestRequest {

    public enum Status {
        /** 배치 서버가 가져가기를 기다림 */
        PENDING,
        /** 배치 서버가 처리 중 */
        RUNNING,
        /** 새 버전 청크를 모두 넣고 이전 버전 청크를 지움 */
        COMPLETED,
        /** 처리 중 실패. 다시 대기열에 넣으면 커밋한 청크 다음부터 이어서 한다 */
        FAILED,
        /** 처리 전에 같은 문서의 새 버전이 들어와 취소됨 */
        CANCELED
    }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "doc_key", nullable = false, length = 300)
    private String docKey;

    /** 처리할 document_raw 버전 */
    @Column(nullable = false)
    private int version;

    @Column(name = "total_chunks", nullable = false)
    private int totalChunks;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private Status status;

    /** 배치 서버가 처리를 시작한 횟수 (재시도 포함) */
    @Column(nullable = false)
    private int attempts;

    @Column(columnDefinition = "text")
    private String error;

    @CreationTimestamp
    @Column(name = "requested_at", nullable = false, updatable = false)
    private Instant requestedAt;

    @Column(name = "started_at")
    private Instant startedAt;

    @Column(name = "finished_at")
    private Instant finishedAt;

    public static IngestRequest pending(String docKey, int version, int totalChunks) {
        IngestRequest r = new IngestRequest();
        r.docKey = docKey;
        r.version = version;
        r.totalChunks = totalChunks;
        r.status = Status.PENDING;
        return r;
    }

    public void cancel() {
        this.status = Status.CANCELED;
        this.finishedAt = Instant.now();
    }

    /** 실패한 요청을 다시 대기열에 넣는다 (오류는 남겨 둔다) */
    public void retry() {
        this.status = Status.PENDING;
        this.finishedAt = null;
    }
}

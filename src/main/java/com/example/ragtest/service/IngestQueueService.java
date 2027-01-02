package com.example.ragtest.service;

import java.time.Instant;
import java.util.EnumSet;
import java.util.List;

import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.example.ragtest.document.IngestRequest;
import com.example.ragtest.document.IngestRequest.Status;
import com.example.ragtest.document.IngestRequestRepository;

/**
 * 큰 문서 대기열(ingest_request) 넣기·조회·재시도. 실제 임베딩·저장은 배치 서버(ragbatch)가 한다.
 */
@Service
public class IngestQueueService {

    private final IngestRequestRepository repository;
    private final DocumentQueryService queryService;

    public IngestQueueService(IngestRequestRepository repository, DocumentQueryService queryService) {
        this.repository = repository;
        this.queryService = queryService;
    }

    /** 배치 서버가 같은 문서를 처리하고 있으면 409 (처리 중에 원본·청크가 바뀌지 않도록) */
    @Transactional(readOnly = true)
    public void ensureNotRunning(String docKey) {
        if (repository.existsByDocKeyAndStatus(docKey, Status.RUNNING)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "같은 문서를 배치 서버가 처리하고 있습니다. 끝난 뒤 다시 올려 주세요");
        }
    }

    /** 이 문서의 아직 끝나지 않은 요청(대기·처리 중·실패)이 있는가 */
    @Transactional(readOnly = true)
    public boolean hasOpen(String docKey) {
        return !repository.findByDocKeyAndStatusIn(docKey, EnumSet.of(Status.PENDING, Status.RUNNING, Status.FAILED)).isEmpty();
    }

    /**
     * 대기열에 넣는다. 같은 문서의 아직 처리하지 않은(대기·실패) 요청은 새 버전으로 대체되므로 취소한다.
     * 원본 저장과 같은 트랜잭션에서 호출된다.
     */
    @Transactional
    public long enqueue(String docKey, int version, int totalChunks) {
        repository.findByDocKeyAndStatusIn(docKey, EnumSet.of(Status.PENDING, Status.FAILED))
                .forEach(IngestRequest::cancel);
        return repository.save(IngestRequest.pending(docKey, version, totalChunks)).getId();
    }

    /** 작은 새 버전을 바로 저장할 때: 같은 문서의 대기·실패 요청은 더 이상 최신이 아니므로 취소한다 */
    @Transactional
    public void cancelOpen(String docKey) {
        repository.findByDocKeyAndStatusIn(docKey, EnumSet.of(Status.PENDING, Status.FAILED))
                .forEach(IngestRequest::cancel);
    }

    @Transactional(readOnly = true)
    public List<JobView> recent(int limit) {
        return repository.findAllByOrderByIdDesc(PageRequest.of(0, limit)).stream().map(this::view).toList();
    }

    @Transactional(readOnly = true)
    public JobView get(long id) {
        return view(find(id));
    }

    /** 실패한 요청을 다시 대기열에 넣는다. 다음 배치 때 커밋한 청크 다음부터 이어서 처리된다 */
    @Transactional
    public JobView retry(long id) {
        IngestRequest request = find(id);
        if (request.getStatus() != Status.FAILED) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "실패한 작업만 다시 넣을 수 있습니다 (지금: " + request.getStatus() + ")");
        }
        IngestRequest latest = repository.findFirstByDocKeyOrderByIdDesc(request.getDocKey());
        if (latest != null && !latest.getId().equals(request.getId())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "같은 문서의 더 새 요청(#" + latest.getId() + ")이 있습니다");
        }
        request.retry();
        return view(request);
    }

    private IngestRequest find(long id) {
        return repository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "작업이 없습니다"));
    }

    /** 진행률은 벡터 테이블에 실제로 들어간 이 버전 청크 수로 센다. 끝난 작업은 전체 수로 보여 준다 */
    private JobView view(IngestRequest r) {
        long written = switch (r.getStatus()) {
            case COMPLETED -> r.getTotalChunks();
            case CANCELED -> 0;
            default -> Math.min(r.getTotalChunks(), queryService.countBySourceAndVersion(r.getDocKey(), r.getVersion()));
        };
        return new JobView(r.getId(), r.getDocKey(), r.getVersion(), r.getStatus().name(), written, r.getTotalChunks(),
                r.getAttempts(), r.getRequestedAt(), r.getStartedAt(), r.getFinishedAt(), r.getError());
    }

    public record JobView(long id, String source, int version, String status, long written, long total, int attempts,
                          Instant createdAt, Instant startedAt, Instant endedAt, String error) {
    }
}

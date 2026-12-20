package com.example.ragtest.document;

import java.util.Collection;
import java.util.List;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

public interface IngestRequestRepository extends JpaRepository<IngestRequest, Long> {

    boolean existsByDocKeyAndStatus(String docKey, IngestRequest.Status status);

    List<IngestRequest> findByDocKeyAndStatusIn(String docKey, Collection<IngestRequest.Status> statuses);

    /** 같은 문서의 가장 최근 요청 */
    IngestRequest findFirstByDocKeyOrderByIdDesc(String docKey);

    List<IngestRequest> findAllByOrderByIdDesc(Pageable pageable);
}

package com.example.ragtest.document;

import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;

public interface DocumentRawRepository extends JpaRepository<DocumentRaw, Long> {

    /** 가장 최근 버전 */
    Optional<DocumentRaw> findFirstByDocKeyOrderByVersionDesc(String docKey);

    /** 버전 이력 (최신부터) */
    List<DocumentRaw> findByDocKeyOrderByVersionDesc(String docKey);
}

package com.example.ragtest.chat;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ChatLogRepository extends JpaRepository<ChatLog, Long> {

    /** 최신 질문부터 */
    Page<ChatLog> findAllByOrderByCreatedAtDesc(Pageable pageable);
}

package com.example.ragtest;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * 앱 전체를 띄우는 통합 테스트. 실제 RDS(.env)에 접속하므로 기본 빌드에서는 제외된다.
 * 실행: ./gradlew test -Pintegration
 */
@Tag("integration")
@SpringBootTest
class RagTestApplicationTests {

	@Test
	void contextLoads() {
	}

}

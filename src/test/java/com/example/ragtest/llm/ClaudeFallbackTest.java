package com.example.ragtest.llm;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.example.ragtest.llm.ClaudeFallback.Turn;

/** API 를 부르지 않고 사용 한도와 대화 정리만 확인한다. */
class ClaudeFallbackTest {

    private static ClaudeFallback fallback(int perIp, int total) {
        return new ClaudeFallback("", "claude-opus-5-5", 4096, "medium", perIp, total);
    }

    @Test
    void 키가_없으면_꺼져_있다() {
        assertThat(fallback(20, 200).isEnabled()).isFalse();
    }

    @Test
    void IP_당_하루_한도를_넘으면_거절한다() {
        ClaudeFallback f = fallback(2, 100);

        assertThat(f.tryAcquire("1.1.1.1")).isTrue();
        assertThat(f.tryAcquire("1.1.1.1")).isTrue();
        assertThat(f.tryAcquire("1.1.1.1")).isFalse();
        assertThat(f.tryAcquire("2.2.2.2")).isTrue();
    }

    @Test
    void 전체_하루_한도를_넘으면_누구든_거절한다() {
        ClaudeFallback f = fallback(10, 3);

        assertThat(f.tryAcquire("1.1.1.1")).isTrue();
        assertThat(f.tryAcquire("2.2.2.2")).isTrue();
        assertThat(f.tryAcquire("3.3.3.3")).isTrue();
        assertThat(f.tryAcquire("4.4.4.4")).isFalse();
    }

    @Test
    void 대화는_user로_시작해서_번갈아_오고_이번_질문이_마지막이다() {
        List<Turn> history = List.of(
                new Turn("assistant", "먼저 온 인사"),
                new Turn("user", "첫 질문"),
                new Turn("user", "덧붙인 말"),
                new Turn("assistant", " "),
                new Turn("assistant", "첫 답변"));

        List<Turn> turns = ClaudeFallback.alternate(history, "이번 질문");

        assertThat(turns).extracting(Turn::role).containsExactly("user", "assistant", "user");
        assertThat(turns.get(0).content()).isEqualTo("첫 질문\n\n덧붙인 말");
        assertThat(turns.getLast().content()).isEqualTo("이번 질문");
    }
}

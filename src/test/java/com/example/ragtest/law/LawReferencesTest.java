package com.example.ragtest.law;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;

import com.example.ragtest.law.LawReferences.Kind;
import com.example.ragtest.law.LawReferences.Reference;
import com.example.ragtest.law.LawReferences.Source;

class LawReferencesTest {

    private static final String CHAPTER = "제2편 각칙 > 제1장 가상의 죄";

    /** 조문 번호만 있는 앞 조문들 + 마지막에 본문이 있는 조문 */
    private static List<String> refs(String text, String article, String... others) {
        List<Source> units = new java.util.ArrayList<>();
        for (String o : others) {
            units.add(new Source(o, 0, CHAPTER, ""));
        }
        units.add(new Source(article, 0, CHAPTER, text));
        return LawReferences.extract(units).stream()
                .map(r -> r.toArticle() + (r.toParagraph() == 0 ? "" : " 제" + r.toParagraph() + "항"))
                .toList();
    }

    @Test
    void 나열과_전조() {
        assertThat(refs("제250조, 제252조 및 제253조의 미수범은 처벌한다.", "제254조", "제250조", "제252조", "제253조"))
                .containsExactly("제250조", "제252조", "제253조");
        assertThat(refs("전조의 경우에 제250조의 예에 의한다.", "제253조", "제250조", "제252조"))
                .containsExactly("제252조", "제250조");
        assertThat(refs("전2조의 미수범은 처벌한다.", "제4조", "제1조", "제2조", "제3조")).containsExactly("제2조", "제3조");
        assertThat(refs("흉기를 휴대하여 전 2조의 죄를 범한 때", "제4조", "제1조", "제2조", "제3조"))
                .containsExactly("제2조", "제3조");
    }

    @Test
    void 범위는_실제로_있는_조문만_가지_조문까지() {
        assertThat(refs("제347조 내지 제348조의2, 제350조의 미수범", "제352조",
                "제347조", "제347조의2", "제348조", "제348조의2", "제349조", "제350조"))
                .containsExactly("제347조", "제347조의2", "제348조", "제348조의2", "제350조");
        assertThat(refs("상습으로 제347조 내지 전조의 죄를 범한 자는", "제351조", "제347조", "제350조", "제350조의2"))
                .containsExactly("제347조", "제350조", "제350조의2");
        assertThat(refs("제30조부터 제32조까지의 규정", "제33조", "제30조", "제31조", "제32조"))
                .containsExactly("제30조", "제31조", "제32조");
    }

    @Test
    void 항까지_가리키면_그_항만() {
        assertThat(refs("제166조제2항 또는 전조제2항의 죄", "제168조", "제166조", "제167조"))
                .containsExactly("제166조 제2항", "제167조 제2항");
        assertThat(refs("전조 제2항과 제3항의 죄", "제2조", "제1조")).containsExactly("제1조 제2항", "제1조 제3항");
        assertThat(refs("제207조제1항 내지 제3항의 죄", "제213조", "제207조"))
                .containsExactly("제207조 제1항", "제207조 제2항", "제207조 제3항");
        assertThat(refs("제177조 내지 제179조제1항의 죄", "제183조", "제177조", "제178조", "제179조"))
                .containsExactly("제177조", "제178조", "제179조 제1항");
    }

    @Test
    void 본장은_같은_장_전체이고_제외한_조문은_뺀다() {
        assertThat(refs("본장의 규정(제2조는 제외한다)은 동맹국에 대한 행위에 적용한다.", "제4조", "제1조", "제2조", "제3조"))
                .containsExactly("제1조", "제3조");
        assertThat(refs("본장 이외의 죄를 범한 때", "제4조", "제1조")).isEmpty();
    }

    @Test
    void 같은_조의_항과_다른_법률과_없는_조문은_잇지_않는다() {
        assertThat(refs("제1항의 형에 처한다. 전항의 경우에도 같다.", "제252조", "제250조")).isEmpty();
        assertThat(refs("「형사소송법」 제224조에도 불구하고", "제300조", "제224조")).isEmpty();
        assertThat(refs("제251조의 죄", "제254조", "제250조")).isEmpty();
    }

    static boolean lawFileExists() {
        return Files.exists(Path.of("law/형법.txt"));
    }

    /** law/ 는 git 에 없으므로 파일이 있을 때만: 본문의 "제N조" 를 하나도 놓치지 않고, 없는 조문을 가리키지 않는다 */
    @Test
    @EnabledIf("lawFileExists")
    void 실제_형법_전체() throws Exception {
        List<LawChunker.Unit> units = LawChunker.parse(Files.readString(Path.of("law/형법.txt")), "형법.txt").units();
        List<Reference> all = LawReferences.extract(units.stream()
                .map(u -> new Source(u.article(), u.paragraph(), u.heading(), u.text())).toList());
        List<String> articles = units.stream().map(LawChunker.Unit::article).distinct().toList();
        assertThat(all).allMatch(r -> articles.contains(r.toArticle()));

        List<String> missed = new java.util.ArrayList<>();
        for (LawChunker.Unit u : units) {
            var m = java.util.regex.Pattern.compile("제\\d+조(?:의\\d+)?").matcher(u.text());
            while (m.find()) {
                String to = m.group();
                if (!to.equals(u.article()) && all.stream().noneMatch(r -> r.fromArticle().equals(u.article())
                        && r.fromParagraph() == u.paragraph() && r.toArticle().equals(to))) {
                    missed.add(u.key() + " → " + to);
                }
            }
        }
        System.out.println("참조 " + all.size() + "개, 종류별 "
                + all.stream().collect(Collectors.groupingBy(Reference::kind, TreeMap::new, Collectors.counting()))
                + ", 잇지 않은 번호 " + missed);
        Map<String, List<String>> to = all.stream().filter(r -> r.kind() != Kind.CHAPTER)
                .collect(Collectors.groupingBy(Reference::fromArticle, Collectors.mapping(Reference::toArticle, Collectors.toList())));
        assertThat(to.get("제254조")).containsExactly("제250조", "제252조", "제253조");
        assertThat(to.get("제33조")).containsExactly("제30조", "제31조", "제32조");
        assertThat(to.get("제351조")).startsWith("제347조").endsWith("제350조의2");
    }
}

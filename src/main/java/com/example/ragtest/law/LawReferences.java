package com.example.ragtest.law;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 법령 조문 본문에서 다른 조문을 가리키는 표현을 규칙으로 뽑는다 (LLM 을 쓰지 않는다).
 *
 * <pre>
 * 제250조, 제252조 및 제253조의 미수범   → 제250조, 제252조, 제253조
 * 제347조 내지 전조의 죄                 → 제347조 … 바로 앞 조문 (실제로 있는 조문만, 가지 조문 포함)
 * 전3조의 미수범                         → 앞의 세 조문
 * 제166조제2항 또는 전조제2항의 죄       → 제166조 제2항, 앞 조문 제2항
 * 본장의 규정(제98조의2는 제외한다)      → 같은 장의 조문 전체 − 제98조의2
 * </pre>
 *
 * 같은 조문 안의 "제1항", "전항"은 잇지 않는다. 「형사소송법」 제224조 같은 다른 법률의 조문과,
 * 이 법에 없는 조문(삭제된 조문)도 잇지 않는다.
 */
public final class LawReferences {

    public enum Kind { ARTICLE, RANGE, PREVIOUS, CHAPTER }

    /** 조문·항 하나의 본문. paragraph 0 = 항이 없는 조문 */
    public record Source(String article, int paragraph, String heading, String text) {
    }

    /** toParagraph 0 = 조문 전체를 가리킴 */
    public record Reference(String fromArticle, int fromParagraph, String toArticle, int toParagraph, Kind kind) {
    }

    private static final String ARTICLE = "제\\d+조(?:의\\d+)?";
    private static final String TARGET = "(?:" + ARTICLE + "|(?<![가-힣])전\\s?\\d*조)";
    private static final Pattern TARGET_AT = Pattern.compile(TARGET);
    /** 제N조 바로 뒤의 항. "제1조 제2항", "제1조제2항" */
    private static final Pattern PARAGRAPH = Pattern.compile("\\G\\s?제(\\d+)항");
    /** 항 뒤에 이어지는 항: ", 제2항", " 또는 제2항", " 내지 제3항" */
    private static final Pattern MORE_PARAGRAPH = Pattern.compile(
            "\\G\\s*(,|와|과|및|또는|내지|부터)\\s*제(\\d+)항");
    private static final Pattern RANGE_TO = Pattern.compile("\\G\\s*(?:부터|내지)\\s*(" + TARGET + ")");
    private static final Pattern CHAPTER = Pattern.compile("(?:본장|이 장)(?!\\s*이외)[^(]{0,6}(\\([^)]*제외[^)]*\\))?");
    /** 「형사소송법」 제224조 */
    private static final Pattern OTHER_LAW = Pattern.compile("[「｢][^」｣]*[」｣]\\s*" + ARTICLE + "(?:\\s?제\\d+항)?");

    private LawReferences() {
    }

    /** @param units 한 법령의 조문·항 전체 (조문 순서대로) */
    public static List<Reference> extract(List<Source> units) {
        List<String> articles = units.stream().map(Source::article).distinct().toList();
        Set<Reference> found = new LinkedHashSet<>();
        for (Source unit : units) {
            extract(unit, articles, units, found);
        }
        return List.copyOf(found);
    }

    private static void extract(Source from, List<String> articles, List<Source> units, Set<Reference> found) {
        String text = OTHER_LAW.matcher(from.text()).replaceAll(" ");
        int self = articles.indexOf(from.article());

        // 본장 (제외하는 조문은 가리키는 것이 아니므로 글자에서 지운다)
        Matcher chapter = CHAPTER.matcher(text);
        StringBuilder rest = new StringBuilder();
        while (chapter.find()) {
            Set<String> excluded = new LinkedHashSet<>();
            if (chapter.group(1) != null) {
                Matcher e = TARGET_AT.matcher(chapter.group(1));
                while (e.find()) {
                    excluded.addAll(resolve(e.group(), self, articles));
                }
            }
            String here = chapterOf(from.heading());
            if (here != null) {
                units.stream()
                        .filter(u -> here.equals(chapterOf(u.heading())))
                        .map(Source::article).distinct()
                        .filter(a -> !excluded.contains(a))
                        .forEach(a -> add(found, from, a, 0, Kind.CHAPTER));
            }
            chapter.appendReplacement(rest, chapter.group(1) == null ? Matcher.quoteReplacement(chapter.group()) : " ");
        }
        chapter.appendTail(rest);
        text = rest.toString();

        Matcher target = TARGET_AT.matcher(text);
        int position = 0;
        while (target.find(position)) {
            List<String> to = resolve(target.group(), self, articles);
            Kind kind = target.group().startsWith("전") ? Kind.PREVIOUS : Kind.ARTICLE;
            List<Integer> paragraphs = new ArrayList<>();
            position = paragraphs(text, target.end(), paragraphs);

            Matcher range = RANGE_TO.matcher(text);
            if (range.find(position)) {
                List<String> end = resolve(range.group(1), self, articles);
                List<Integer> endParagraphs = new ArrayList<>();
                position = paragraphs(text, range.end(), endParagraphs);
                int first = to.isEmpty() ? -1 : articles.indexOf(to.getFirst());
                int last = end.isEmpty() ? -1 : articles.indexOf(end.getLast());
                if (first >= 0 && last >= first) {
                    for (int i = first; i <= last; i++) {
                        List<Integer> only = i == first ? paragraphs : i == last ? endParagraphs : List.<Integer>of();
                        addAll(found, from, articles.get(i), only, Kind.RANGE);
                    }
                    continue;
                }
                // 범위의 한쪽이 삭제된 조문이면 남아 있는 쪽만 잇는다
                end.forEach(a -> addAll(found, from, a, endParagraphs, Kind.ARTICLE));
            }
            to.forEach(a -> addAll(found, from, a, paragraphs, kind));
        }
    }

    /** position 부터 이어지는 항 번호를 모으고, 읽은 곳의 끝을 돌려준다 */
    private static int paragraphs(String text, int position, List<Integer> into) {
        Matcher first = PARAGRAPH.matcher(text);
        if (!first.find(position)) {
            return position;
        }
        into.add(Integer.parseInt(first.group(1)));
        int end = first.end();
        Matcher more = MORE_PARAGRAPH.matcher(text);
        while (more.find(end)) {
            int n = Integer.parseInt(more.group(2));
            if (more.group(1).equals("내지") || more.group(1).equals("부터")) {
                for (int i = into.getLast() + 1; i < n; i++) {
                    into.add(i);
                }
            }
            into.add(n);
            end = more.end();
        }
        return end;
    }

    /** 제N조 → 그 조문, 전조 → 바로 앞 조문, 전3조 → 앞의 세 조문. 없는 조문이면 빈 목록 */
    private static List<String> resolve(String target, int self, List<String> articles) {
        if (target.startsWith("제")) {
            return articles.contains(target) ? List.of(target) : List.of();
        }
        String digits = target.replaceAll("\\D", "");
        int n = digits.isEmpty() ? 1 : Integer.parseInt(digits);
        return articles.subList(Math.max(0, self - n), Math.max(0, self));
    }

    private static void addAll(Set<Reference> found, Source from, String to, List<Integer> paragraphs, Kind kind) {
        if (paragraphs.isEmpty()) {
            add(found, from, to, 0, kind);
        } else {
            paragraphs.forEach(p -> add(found, from, to, p, kind));
        }
    }

    private static void add(Set<Reference> found, Source from, String to, int paragraph, Kind kind) {
        if (!to.equals(from.article())) {
            found.add(new Reference(from.article(), from.paragraph(), to, paragraph, kind));
        }
    }

    /** "제2편 각칙 > 제24장 살인의 죄 > 제1절 …" → "제2편 각칙 > 제24장 살인의 죄". 장이 없으면 null */
    public static String chapterOf(String heading) {
        if (heading == null) {
            return null;
        }
        Matcher m = Pattern.compile("^(?:.* > )?제\\d+장[^>]*").matcher(heading);
        return m.find() ? m.group().strip() : null;
    }
}

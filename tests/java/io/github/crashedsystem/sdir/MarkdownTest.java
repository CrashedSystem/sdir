package io.github.crashedsystem.sdir;

import java.util.List;

/**
 * The Markdown parser, on a plain JVM.
 *
 * <p>This is the half of the renderer that decides what a document says, and it has no Android
 * types precisely so it can be tested without a device. The span building is checked on the
 * phone; the parsing - headings, lists, fences, links, and the cases that must *not* be parsed
 * - is checked here, on every commit.
 */
public final class MarkdownTest {

    private static int failures = 0;

    public static void main(String[] args) {
        headings();
        bullets();
        orderedLists();
        codeFences();
        inlineCode();
        emphasis();
        links();
        softWraps();
        unknownConstructsSurvive();
        arithmeticIsNotEmphasis();
        headingNeedsASpace();
        rules();
        tables();

        if (failures > 0) {
            System.out.println("FAIL " + failures);
            System.exit(1);
        }
        System.out.println("PASS");
    }

    private static void check(String name, boolean condition, String detail) {
        if (condition) {
            System.out.println("  PASS  " + name);
        } else {
            failures++;
            System.out.println("  FAIL  " + name + "  (" + detail + ")");
        }
    }

    private static List<MarkdownParser.Block> parse(String src) {
        return MarkdownParser.parse(src);
    }

    private static void headings() {
        List<MarkdownParser.Block> b = parse("# 제목\n\n본문");
        check("h1 과 문단 두 블록", b.size() == 2, "blocks=" + b.size());
        check("첫 블록은 HEADING1", b.get(0).kind == MarkdownParser.Kind.HEADING
                && b.get(0).level == 1, String.valueOf(b.get(0)));
        check("제목 텍스트에서 # 이 빠진다", "제목".equals(b.get(0).text), b.get(0).text);
        check("두 번째는 문단", b.get(1).kind == MarkdownParser.Kind.PARAGRAPH,
                String.valueOf(b.get(1)));
    }

    private static void headingNeedsASpace() {
        check("#해시태그 는 제목이 아니다", MarkdownParser.headingLevel("#해시태그") == 0,
                "treated as a heading");
        check("# 제목 은 제목", MarkdownParser.headingLevel("# 제목") == 1, "missed a heading");
        check("####### 일곱 개는 제목이 아니다", MarkdownParser.headingLevel("####### x") == 0,
                "too deep still parsed");
    }

    private static void bullets() {
        List<MarkdownParser.Block> b = parse("- 하나\n- 둘\n* 셋\n+ 넷");
        check("불릿 네 개", b.size() == 4, "blocks=" + b.size());
        boolean allBullets = b.stream().allMatch(x -> x.kind == MarkdownParser.Kind.BULLET);
        check("전부 BULLET", allBullets, b.toString());
        check("기호가 빠진다", "하나".equals(b.get(0).text), b.get(0).text);
    }

    private static void orderedLists() {
        List<MarkdownParser.Block> b = parse("1. 하나\n2. 둘\n10) 열");
        check("번호 목록 세 개", b.size() == 3, "blocks=" + b.size());
        check("마커가 보존된다", "1.".equals(b.get(0).marker), String.valueOf(b.get(0).marker));
        check("괄호 마커도 된다", "10)".equals(b.get(2).marker), String.valueOf(b.get(2).marker));
        check("본문에서 마커가 빠진다", "하나".equals(b.get(0).text), b.get(0).text);
    }

    private static void codeFences() {
        List<MarkdownParser.Block> b = parse("```\ncode **here**\n```");
        check("코드 블록 하나", b.size() == 1 && b.get(0).kind == MarkdownParser.Kind.CODE,
                b.toString());
        check("코드 안의 ** 는 보존된다", b.get(0).lines.get(0).contains("**here**"),
                String.valueOf(b.get(0).lines));
        // The block keeps its raw text; Markdown.java appends CODE lines verbatim without
        // calling inline() on them, which is what keeps `**` literal. The parser's job is only
        // to hand the lines over untouched.
        check("코드 줄이 가공되지 않고 넘어간다", "code **here**".equals(b.get(0).lines.get(0)),
                String.valueOf(b.get(0).lines));
    }

    private static void inlineCode() {
        List<MarkdownParser.Inline> in = MarkdownParser.inline("쓰는 법: `sdir --status`");
        boolean hasCode = in.stream().anyMatch(
                x -> x.kind == MarkdownParser.InlineKind.CODE && "sdir --status".equals(x.text));
        check("인라인 코드가 CODE 조각이 된다", hasCode, in.toString());
        StringBuilder plain = new StringBuilder();
        for (MarkdownParser.Inline x : in) {
            plain.append(x.text);
        }
        check("백틱이 결과에 없다", plain.indexOf("`") < 0, plain.toString());
    }

    private static void emphasis() {
        List<MarkdownParser.Inline> strong = MarkdownParser.inline("**굵게**");
        check("** 는 BOLD", strong.size() == 1
                && strong.get(0).kind == MarkdownParser.InlineKind.BOLD, strong.toString());

        List<MarkdownParser.Inline> em = MarkdownParser.inline("*기울임*");
        check("* 는 ITALIC", em.size() == 1
                && em.get(0).kind == MarkdownParser.InlineKind.ITALIC, em.toString());

        List<MarkdownParser.Inline> under = MarkdownParser.inline("_기울임_");
        check("_ 도 ITALIC", under.size() == 1
                && under.get(0).kind == MarkdownParser.InlineKind.ITALIC, under.toString());
    }

    private static void arithmeticIsNotEmphasis() {
        List<MarkdownParser.Inline> in = MarkdownParser.inline("2 * 3 * 4");
        check("곱셈의 * 는 강조가 아니다",
                in.stream().noneMatch(x -> x.kind == MarkdownParser.InlineKind.ITALIC),
                in.toString());
        StringBuilder plain = new StringBuilder();
        for (MarkdownParser.Inline x : in) {
            plain.append(x.text);
        }
        check("곱셈 텍스트가 그대로 남는다", plain.toString().contains("2 * 3 * 4"), plain.toString());
    }

    private static void links() {
        List<MarkdownParser.Inline> in = MarkdownParser.inline("[문서](https://example.com/x)");
        check("링크 하나", in.size() == 1 && in.get(0).kind == MarkdownParser.InlineKind.LINK,
                in.toString());
        check("URL 이 보존된다", "https://example.com/x".equals(in.get(0).url),
                String.valueOf(in.get(0).url));
        check("라벨만 남는다", "문서".equals(in.get(0).text), in.get(0).text);

        List<MarkdownParser.Inline> bare = MarkdownParser.inline("참고 https://example.com/y 끝");
        check("맨 URL 도 링크가 된다",
                bare.stream().anyMatch(x -> x.kind == MarkdownParser.InlineKind.LINK
                        && "https://example.com/y".equals(x.url)), bare.toString());
    }

    private static void softWraps() {
        List<MarkdownParser.Block> b = parse("첫 줄\n이어지는 줄");
        check("한 문단으로 합쳐진다", b.size() == 1, "blocks=" + b.size());
        check("줄바꿈이 공백이 된다", "첫 줄 이어지는 줄".equals(b.get(0).text), b.get(0).text);
    }

    private static void unknownConstructsSurvive() {
        // HTML blocks and reference definitions are not supported; they must show as text
        // rather than vanish, which is the failure mode that makes a README look truncated.
        List<MarkdownParser.Block> b = parse("<div class=\"x\">\n안쪽</div>\n[ref]: https://a.b");
        StringBuilder all = new StringBuilder();
        for (MarkdownParser.Block block : b) {
            all.append(block.text).append(' ');
        }
        check("모르는 구문은 텍스트로 남는다",
                all.toString().contains("<div") && all.toString().contains("[ref]:"),
                all.toString());
    }

    private static void tables() {
        List<MarkdownParser.Block> b = parse("| a | b |\n|---|---|\n| 1 | 2 |");
        check("표는 TABLE 블록 하나", b.size() == 1
                && b.get(0).kind == MarkdownParser.Kind.TABLE, b.toString());
        check("구분선은 행에서 빠진다", b.get(0).lines.size() == 2,
                String.valueOf(b.get(0).lines));
        check("헤더 행이 첫 줄", "| a | b |".equals(b.get(0).lines.get(0)),
                String.valueOf(b.get(0).lines));
        List<String> cells = MarkdownParser.cells("| a | b |");
        check("셀 두 개", cells.size() == 2, cells.toString());
        check("셀 내용이 다듬어진다", "a".equals(cells.get(0)) && "b".equals(cells.get(1)),
                cells.toString());
        check("파이프만 있는 문단은 표가 아니다",
                !MarkdownParser.isTableStart("| 그냥 문장", new String[]{"| 그냥 문장", "다음"}, 0),
                "false positive");
    }

    private static void rules() {
        check("--- 는 구분선", MarkdownParser.isRule("---"), "missed a rule");
        check("*** 도 구분선", MarkdownParser.isRule("***"), "missed a rule");
        check("-- 는 구분선이 아니다", !MarkdownParser.isRule("--"), "too short");
    }
}

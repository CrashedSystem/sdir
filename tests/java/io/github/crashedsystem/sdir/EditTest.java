package io.github.crashedsystem.sdir;

import java.util.List;

/**
 * Editing rules: indentation, tab stops, find, undo coalescing, and the position label.
 *
 * <p>These are the rules that make an editor trustworthy, and each of them is wrong in a way
 * that only shows up in use: a tab that lands on the wrong column, auto-indent that indents
 * when it should not, a find counter that lies about "aa" in "aaa", an undo that treats one
 * word as twelve steps.
 */
public final class EditTest {

    private static int failures = 0;

    public static void main(String[] args) {
        tabStopsAlign();
        indentNamesRoundTrip();
        reindentUsesTheUnit();
        indentFollowsTheLine();
        blankLinesKeepTheIndent();
        columnsCountFromTheNewline();
        findIsCaseInsensitive();
        findDoesNotDoubleCount();
        nextWrapsToTheTop();
        positionLabelCounts();
        undoCoalescesTyping();
        undoAndRedoAreSymmetric();
        undoClearsRedoOnNewEdit();
        undoIsBounded();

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

    private static void tabStopsAlign() {
        // The default must be a tab character: Makefile, Go and git config require one, and no
        // editor setting can repair a file that was already converted to spaces.
        check("기본은 탭 문자", "\t".equals(Edit.tabInsertion(Edit.Indent.TAB, 0)),
                Edit.tabInsertion(Edit.Indent.TAB, 0));
        check("탭은 칸과 무관하게 탭", "\t".equals(Edit.tabInsertion(Edit.Indent.TAB, 5)),
                Edit.tabInsertion(Edit.Indent.TAB, 5));

        check("2칸: 칸 0 에서 두 칸", "  ".equals(Edit.tabInsertion(Edit.Indent.TWO, 0)),
                Edit.tabInsertion(Edit.Indent.TWO, 0));
        check("2칸: 칸 1 에서 한 칸", " ".equals(Edit.tabInsertion(Edit.Indent.TWO, 1)),
                Edit.tabInsertion(Edit.Indent.TWO, 1));
        check("4칸: 칸 0 에서 네 칸", "    ".equals(Edit.tabInsertion(Edit.Indent.FOUR, 0)),
                Edit.tabInsertion(Edit.Indent.FOUR, 0));
        check("4칸: 칸 3 에서 한 칸", " ".equals(Edit.tabInsertion(Edit.Indent.FOUR, 3)),
                Edit.tabInsertion(Edit.Indent.FOUR, 3));
    }

    private static void indentNamesRoundTrip() {
        for (Edit.Indent value : Edit.Indent.values()) {
            check("들여쓰기 이름이 되돌아온다: " + value.label,
                    Edit.Indent.fromName(value.name()) == value, value.name());
        }
        check("모르는 이름은 기본값", Edit.Indent.fromName("nonsense") == Edit.Indent.TAB,
                "did not fall back to TAB");
        check("null 도 기본값", Edit.Indent.fromName(null) == Edit.Indent.TAB, "null case");
    }

    private static void reindentUsesTheUnit() {
        check("탭으로 한 단계", "\ta\n\tb".equals(
                Edit.reindent("a\nb", Edit.Indent.TAB, false)),
                Edit.reindent("a\nb", Edit.Indent.TAB, false));
        check("공백 4칸으로 한 단계", "    a".equals(
                Edit.reindent("a", Edit.Indent.FOUR, false)),
                Edit.reindent("a", Edit.Indent.FOUR, false));
        check("내어쓰기는 한 단계만", "a".equals(
                Edit.reindent("    a", Edit.Indent.FOUR, true)),
                Edit.reindent("    a", Edit.Indent.FOUR, true));
    }

    private static void indentFollowsTheLine() {
        check("들여쓰기를 물려받는다",
                "    ".equals(Edit.indentForNewLine("    x", 5, Edit.Indent.TWO)),
                Edit.indentForNewLine("    x", 5, Edit.Indent.TWO));
        check("중괄호 뒤는 한 단계 더 (탭)",
                "  \t".equals(Edit.indentForNewLine("  if (a) {", 10, Edit.Indent.TAB)),
                Edit.indentForNewLine("  if (a) {", 10, Edit.Indent.TAB));
        check("중괄호 뒤는 한 단계 더 (4칸)",
                "    ".equals(Edit.indentForNewLine("if (a) {", 8, Edit.Indent.FOUR)),
                Edit.indentForNewLine("if (a) {", 8, Edit.Indent.FOUR));
        check("콜론 뒤도 한 단계 더",
                "\t".equals(Edit.indentForNewLine("if a:", 5, Edit.Indent.TAB)),
                Edit.indentForNewLine("if a:", 5, Edit.Indent.TAB));
        check("보통 문장은 그대로",
                "".equals(Edit.indentForNewLine("hello", 5, Edit.Indent.TAB)),
                Edit.indentForNewLine("hello", 5, Edit.Indent.TAB));
    }

    private static void blankLinesKeepTheIndent() {
        check("빈 줄에서도 들여쓰기를 지킨다",
                "    ".equals(Edit.indentForNewLine("    ", 4, Edit.Indent.TWO)),
                Edit.indentForNewLine("    ", 4, Edit.Indent.TWO));
    }

    private static void columnsCountFromTheNewline() {
        String text = "abc\ndef";
        check("첫 줄 칸 2", Edit.columnAt(text, 2) == 2, String.valueOf(Edit.columnAt(text, 2)));
        check("둘째 줄 칸 0", Edit.columnAt(text, 4) == 0, String.valueOf(Edit.columnAt(text, 4)));
        check("둘째 줄 칸 2", Edit.columnAt(text, 6) == 2, String.valueOf(Edit.columnAt(text, 6)));
    }

    private static void findIsCaseInsensitive() {
        List<Edit.Match> m = Edit.findAll("README and readme", "readme", false);
        check("대소문자 무시하고 둘 다 찾는다", m.size() == 2, "size=" + m.size());
        check("위치가 맞다", m.get(0).start == 0 && m.get(1).start == 11,
                m.isEmpty() ? "none" : m.get(0).start + "," + m.get(1).start);
    }

    private static void findDoesNotDoubleCount() {
        List<Edit.Match> m = Edit.findAll("aaa", "aa", false);
        check("겹치는 일치를 두 번 세지 않는다", m.size() == 1, "size=" + m.size());

        check("빈 문자열은 일치가 없다", Edit.findAll("abc", "", false).isEmpty(), "found something");
        check("없으면 빈 목록", Edit.findAll("abc", "zz", false).isEmpty(), "found something");
    }

    private static void nextWrapsToTheTop() {
        List<Edit.Match> m = Edit.findAll("a b a b a", "a", false);
        Edit.Match next = Edit.next(m, 4);
        check("다음 일치로 간다", next != null && next.start == 8,
                next == null ? "null" : String.valueOf(next.start));
        Edit.Match wrapped = Edit.next(m, 9);
        check("끝에서는 처음으로 돌아간다", wrapped != null && wrapped.start == 0,
                wrapped == null ? "null" : String.valueOf(wrapped.start));
    }

    private static void positionLabelCounts() {
        check("첫 줄은 1", "1 / 3".equals(Edit.positionLabel("a\nb\nc", 0)),
                Edit.positionLabel("a\nb\nc", 0));
        check("둘째 줄은 2", "2 / 3".equals(Edit.positionLabel("a\nb\nc", 2)),
                Edit.positionLabel("a\nb\nc", 2));
        check("빈 파일도 1줄", "1 / 1".equals(Edit.positionLabel("", 0)),
                Edit.positionLabel("", 0));
    }

    private static void undoCoalescesTyping() {
        Undo undo = new Undo();
        long t = 1000;
        undo.record("", 0, t, "type");
        undo.record("p", 1, t + 100, "type");
        undo.record("ph", 2, t + 200, "type");
        check("한 단어는 한 단계로 묶인다", undo.size() == 1, "steps=" + undo.size());

        undo.record("pho", 3, t + 5000, "type");
        check("쉬면 다음 단계가 된다", undo.size() == 2, "steps=" + undo.size());

        undo.record("pho\n", 4, t + 5100, "newline");
        check("줄바꿈은 따로 센다", undo.size() == 3, "steps=" + undo.size());
    }

    private static void undoAndRedoAreSymmetric() {
        Undo undo = new Undo();
        undo.record("one", 3, 1000, "type");
        Undo.Result back = undo.undoResult("two", 3);
        check("되돌리면 이전 텍스트", back != null && "one".equals(back.text),
                back == null ? "null" : back.text);
        check("되돌린 뒤 다시 실행할 수 있다", undo.canRedo(), "no redo");
        Undo.Result forward = undo.redoResult("one", 3);
        check("다시 실행하면 되돌리기 전 텍스트", forward != null && "two".equals(forward.text),
                forward == null ? "null" : forward.text);
    }

    private static void undoClearsRedoOnNewEdit() {
        Undo undo = new Undo();
        undo.record("one", 3, 1000, "type");
        undo.undoResult("two", 3);
        check("되돌린 직후 redo 가 있다", undo.canRedo(), "no redo");
        undo.record("one", 3, 90000, "type");
        check("새 편집은 redo 를 버린다", !undo.canRedo(), "redo survived a new edit");
    }

    private static void undoIsBounded() {
        Undo undo = new Undo();
        for (int i = 0; i < Undo.LIMIT + 30; i++) {
            undo.record("x" + i, 0, 1000L * (i + 1) * 10, "type");
        }
        check("되돌리기 기록은 상한을 넘지 않는다", undo.size() <= Undo.LIMIT,
                "steps=" + undo.size());
    }
}

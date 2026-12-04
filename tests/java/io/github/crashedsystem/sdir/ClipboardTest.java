package io.github.crashedsystem.sdir;

import java.util.Arrays;
import java.util.List;

/**
 * The clipboard: cut, copy, paste, cancel.
 *
 * <p>This is the model the user asked for - pick up files, go somewhere, paste - and the part
 * worth testing is not the file move (the daemon does that, and api.sh covers it) but the
 * bookkeeping: what the bar says, when it disappears, and that cancelling really leaves every
 * file where it was.
 */
public final class ClipboardTest {

    private static int failures = 0;

    public static void main(String[] args) {
        emptyByDefault();
        copyKeepsTheSource();
        cutIsMarkedForRemoval();
        cancelDiscardsEverything();
        pruneDropsMissingFiles();
        pasteLabelCounts();
        replacingReplacesRatherThanAppends();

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

    private static List<String> paths(String... p) {
        return Arrays.asList(p);
    }

    private static void emptyByDefault() {
        Clipboard c = new Clipboard();
        check("처음에는 비어 있다", !c.has(), "has() was true");
        check("처음 모드는 NONE", c.mode() == Clipboard.Mode.NONE, "mode=" + c.mode());
    }

    private static void copyKeepsTheSource() {
        Clipboard c = new Clipboard();
        c.set(Clipboard.Mode.COPY, paths("/a", "/b"));
        check("복사는 항목을 담는다", c.has() && c.count() == 2, "count=" + c.count());
        check("복사는 원본을 지우지 않는다", !c.isCut(), "isCut() was true");
    }

    private static void cutIsMarkedForRemoval() {
        Clipboard c = new Clipboard();
        c.set(Clipboard.Mode.CUT, paths("/a"));
        check("잘라내기는 표시된다", c.isCut(), "isCut() was false");
    }

    private static void cancelDiscardsEverything() {
        Clipboard c = new Clipboard();
        c.set(Clipboard.Mode.CUT, paths("/a", "/b"));
        c.clear();
        check("취소하면 비어 있다", !c.has(), "still has items");
        check("취소하면 모드도 NONE", c.mode() == Clipboard.Mode.NONE, "mode=" + c.mode());
        check("취소해도 경로 목록이 남지 않는다", c.paths().isEmpty(), "paths left behind");
    }

    private static void pruneDropsMissingFiles() {
        Clipboard c = new Clipboard();
        c.set(Clipboard.Mode.CUT, paths("/a", "/b", "/c"));
        c.prune(path -> !path.equals("/b"));
        check("없어진 항목만 빠진다", c.count() == 2, "count=" + c.count());
        check("남은 항목이 맞다", c.paths().equals(paths("/a", "/c")), c.paths().toString());

        c.prune(path -> false);
        check("전부 사라지면 클립보드도 빈다", !c.has(), "still has items");
        check("그때 모드도 NONE", c.mode() == Clipboard.Mode.NONE, "mode=" + c.mode());
    }

    private static void pasteLabelCounts() {
        Clipboard c = new Clipboard();
        check("빈 클립보드의 라벨", "붙여넣기".equals(c.pasteLabel()), c.pasteLabel());
        c.set(Clipboard.Mode.COPY, paths("/a", "/b", "/c"));
        check("3개면 라벨이 3개", "3개 붙여넣기".equals(c.pasteLabel()), c.pasteLabel());
    }

    private static void replacingReplacesRatherThanAppends() {
        // A second cut must replace the first, not stack: a clipboard that accumulates is a
        // clipboard whose paste does twice what the user asked.
        Clipboard c = new Clipboard();
        c.set(Clipboard.Mode.CUT, paths("/a", "/b"));
        c.set(Clipboard.Mode.COPY, paths("/z"));
        check("두 번째 선택이 첫 번째를 대체한다", c.count() == 1, "count=" + c.count());
        check("모드도 바뀐다", !c.isCut(), "still marked as cut");
    }
}

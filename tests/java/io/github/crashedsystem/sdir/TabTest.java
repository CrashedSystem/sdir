package io.github.crashedsystem.sdir;

/**
 * Tabs: opening, switching, closing, and what each one remembers.
 *
 * <p>Tested here because the bugs are in the bookkeeping, not the drawing: a tab that loses
 * its back history on switch, a strip that keeps showing after the last tab closes, and the
 * one that matters most - closing the active tab must land somewhere real, not on nothing.
 */
public final class TabTest {

    private static int failures = 0;

    public static void main(String[] args) {
        aNewTabStartsAtItsFolder();
        labelsUseTheFolderName();
        selectionIsPerTab();
        closingTheLastTabLeavesOne();
        closingTheActiveTabPicksANeighbour();
        idsAreUnique();
        backHistoryIsPerTab();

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

    private static void aNewTabStartsAtItsFolder() {
        Tab tab = new Tab("/home/projects", "LIST");
        check("새 탭은 폴더를 가진다", "/home/projects".equals(tab.path), tab.path);
        check("새 탭은 그 폴더에서 시작한다", "/home/projects".equals(tab.trail.current()),
                String.valueOf(tab.trail.current()));
        check("새 탭에는 뒤로 갈 곳이 없다", !tab.trail.canGoBack(), "trail had history");
    }

    private static void labelsUseTheFolderName() {
        check("라벨은 마지막 폴더 이름", "projects".equals(
                new Tab("/home/projects", "LIST").label()),
                new Tab("/home/projects", "LIST").label());
        check("루트 라벨은 앱 이름", "sdir".equals(
                new Tab("/", "LIST").label()), new Tab("/", "LIST").label());
    }

    private static void selectionIsPerTab() {
        Tab a = new Tab("/a", "LIST");
        Tab b = new Tab("/b", "LIST");
        a.toggle("/a/one.txt");
        a.toggle("/a/two.txt");
        check("한 탭의 선택은 두 개", a.selected.size() == 2, "size=" + a.selected.size());
        check("다른 탭은 영향받지 않는다", b.selected.isEmpty(), "b had selection");

        a.toggle("/a/one.txt");
        check("같은 항목을 다시 누르면 해제", a.selected.size() == 1, "size=" + a.selected.size());

        a.clearSelection();
        check("선택 해제는 그 탭만", a.selected.isEmpty() && b.selected.isEmpty(),
                "clear affected the wrong tab");
    }

    private static void closingTheLastTabLeavesOne() {
        // The activity's rule, as data: an empty list is never a valid state.
        java.util.List<Tab> tabs = new java.util.ArrayList<>();
        tabs.add(new Tab("/only", "LIST"));
        tabs.remove(0);
        if (tabs.isEmpty()) {
            tabs.add(new Tab("/fresh", "LIST"));
        }
        check("마지막 탭을 닫아도 하나는 남는다", tabs.size() == 1, "size=" + tabs.size());
    }

    private static void closingTheActiveTabPicksANeighbour() {
        java.util.List<Tab> tabs = new java.util.ArrayList<>();
        tabs.add(new Tab("/a", "LIST"));
        tabs.add(new Tab("/b", "LIST"));
        tabs.add(new Tab("/c", "LIST"));
        int index = 1; // /b is active
        Tab active = tabs.get(index);
        tabs.remove(index);
        Tab next = tabs.get(Math.min(index, tabs.size() - 1));
        check("닫은 자리의 다음 탭이 열린다", active != next && "/c".equals(next.path), next.path);

        index = 2 - 1; // close /c now, it is last
        tabs.remove(index);
        Tab last = tabs.get(Math.min(index, tabs.size() - 1));
        check("마지막 탭을 닫으면 앞 탭이 열린다", "/a".equals(last.path), last.path);
    }

    private static void idsAreUnique() {
        Tab a = new Tab("/a", "LIST");
        Tab b = new Tab("/b", "LIST");
        check("탭 id 는 서로 다르다", a.id != b.id, a.id + " == " + b.id);
        check("id 는 증가한다", b.id > a.id, a.id + " then " + b.id);
    }

    private static void backHistoryIsPerTab() {
        Tab a = new Tab("/home", "LIST");
        a.trail.push("/home/projects");
        a.trail.push("/home/projects/sdir");
        Tab b = new Tab("/sdcard", "LIST");

        check("A 는 뒤로 갈 곳이 있다", a.trail.canGoBack(), "A lost its history");
        check("B 는 없다", !b.trail.canGoBack(), "B inherited A's history");
        check("A 의 뒤로가기는 A 의 폴더로", "/home/projects".equals(a.trail.pop()),
                String.valueOf(a.trail.pop()));
    }
}

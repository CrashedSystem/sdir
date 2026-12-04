package io.github.crashedsystem.sickdir;

import java.util.List;

/**
 * Back-navigation decisions, which is where the app was wrong twice: once by not receiving the
 * gesture at all (targetSdk 33+ never calls onBackPressed) and once by guessing a parent instead
 * of remembering the visit.
 */
public final class BackStepsTest {

    private static int failures = 0;

    public static void main(String[] args) {
        selectionIsUndoneFirst();
        searchIsLeftBeforeTheFolder();
        folderIsLeftBeforeTheApp();
        theFirstFolderExitsTheApp();
        sevenFoldersWalkAllTheWayBack();
        aRootJumpLeavesNothingBehind();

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

    private static Trail trailOf(String... paths) {
        Trail trail = new Trail();
        for (String p : paths) {
            trail.push(p);
        }
        return trail;
    }

    private static void selectionIsUndoneFirst() {
        Trail trail = trailOf("/home", "/home/projects");
        BackSteps.Step step = BackSteps.decide(true, false, trail);
        check("선택 중이면 선택을 해제한다", step.action == BackSteps.Action.CLEAR_SELECTION,
                "got " + step.action);
        check("선택 해제는 폴더를 바꾸지 않는다", step.path == null, "path=" + step.path);
    }

    private static void searchIsLeftBeforeTheFolder() {
        Trail trail = trailOf("/home", "/home/projects");
        BackSteps.Step step = BackSteps.decide(false, true, trail);
        check("검색 중이면 검색을 닫는다", step.action == BackSteps.Action.LEAVE_SEARCH,
                "got " + step.action);
    }

    private static void folderIsLeftBeforeTheApp() {
        Trail trail = trailOf("/home", "/home/projects");
        BackSteps.Step step = BackSteps.decide(false, false, trail);
        check("폴더에 있으면 상위 폴더로 간다", step.action == BackSteps.Action.LOAD,
                "got " + step.action);
        check("상위 폴더가 맞다", "/home".equals(step.path), "path=" + step.path);
    }

    private static void theFirstFolderExitsTheApp() {
        Trail trail = trailOf("/home");
        BackSteps.Step step = BackSteps.decide(false, false, trail);
        check("처음 폴더에서 뒤로는 앱 종료", step.action == BackSteps.Action.EXIT,
                "got " + step.action);
    }

    private static void sevenFoldersWalkAllTheWayBack() {
        Trail trail = trailOf("/a", "/b", "/c", "/d", "/e", "/f", "/g");
        List<String> back = BackSteps.backPath(trail);
        check("뒤로가기 경로가 6단계", back.size() == 6, "size=" + back.size());
        check("가장 먼저 /f", "/f".equals(back.get(0)), "first=" + back.get(0));
        check("가장 나중에 /a", "/a".equals(back.get(back.size() - 1)),
                "last=" + back.get(back.size() - 1));
    }

    private static void aRootJumpLeavesNothingBehind() {
        Trail trail = trailOf("/home", "/home/projects");
        trail.clear();
        trail.push("/storage/emulated/0");
        BackSteps.Step step = BackSteps.decide(false, false, trail);
        check("루트 점프 뒤 뒤로는 앱 종료", step.action == BackSteps.Action.EXIT,
                "got " + step.action);
    }
}

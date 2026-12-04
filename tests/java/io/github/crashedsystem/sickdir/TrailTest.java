package io.github.crashedsystem.sickdir;


/**
 * The back-navigation rules, as a plain JVM test.
 *
 * <p>No JUnit: the build has no dependency resolution, and a test runner would be another thing
 * to install. main() returning 0 is the contract, and the shell script checks the output.
 */
public final class TrailTest {

    private static int failures = 0;

    public static void main(String[] args) {
        emptyTrailCannotGoBack();
        enteringFoldersBuildsAPath();
        backPopsOneFolder();
        backAtTheRootOfTheTrailReturnsNull();
        duplicatePushesAreIgnored();
        canonicalPathReplacesTheRequestedOne();
        rootJumpStartsANewTrail();
        theLimitIsEnforced();
        truncateDropsTheBranchLeftBehind();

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

    private static void emptyTrailCannotGoBack() {
        Trail trail = new Trail();
        check("빈 트레일은 뒤로 갈 곳이 없다", !trail.canGoBack(), "canGoBack was true");
        check("빈 트레일의 pop 은 null", trail.pop() == null, "pop was not null");
    }

    private static void enteringFoldersBuildsAPath() {
        Trail trail = new Trail();
        trail.push("/home");
        trail.push("/home/projects");
        trail.push("/home/projects/sickdir");
        check("폴더 3개를 들어가면 3단계", trail.size() == 3, "size=" + trail.size());
        check("현재는 마지막 폴더", "/home/projects/sickdir".equals(trail.current()),
                "current=" + trail.current());
        check("뒤로 갈 곳이 있다", trail.canGoBack(), "canGoBack was false");
    }

    private static void backPopsOneFolder() {
        Trail trail = new Trail();
        trail.push("/home");
        trail.push("/home/projects");
        trail.push("/home/projects/sickdir");
        String previous = trail.pop();
        check("뒤로가기는 부모로 간다", "/home/projects".equals(previous), "got " + previous);
        check("뒤로 간 뒤 현재가 바뀐다", "/home/projects".equals(trail.current()),
                "current=" + trail.current());
    }

    private static void backAtTheRootOfTheTrailReturnsNull() {
        Trail trail = new Trail();
        trail.push("/home");
        check("트레일의 처음에서는 null", trail.pop() == null, "pop was not null");
        check("그래도 현재 폴더는 남는다", "/home".equals(trail.current()), "current lost");
    }

    private static void duplicatePushesAreIgnored() {
        Trail trail = new Trail();
        trail.push("/home");
        trail.push("/home");
        check("같은 폴더를 두 번 넣지 않는다", trail.size() == 1, "size=" + trail.size());
    }

    private static void canonicalPathReplacesTheRequestedOne() {
        // The daemon answers `~` with the absolute home, so the entry the user pushed is a
        // different string from the one the listing carries.
        Trail trail = new Trail();
        trail.push("/data/data/com.termux/files/home");
        trail.push("~");
        trail.replaceTop("/data/data/com.termux/files/home/projects");
        check("정규화된 경로가 요청한 경로를 대체한다",
                "/data/data/com.termux/files/home/projects".equals(trail.current()),
                "current=" + trail.current());
        check("스택 크기는 그대로", trail.size() == 2, "size=" + trail.size());
    }

    private static void rootJumpStartsANewTrail() {
        Trail trail = new Trail();
        trail.push("/home");
        trail.push("/home/projects");
        trail.clear();
        trail.push("/storage/emulated/0");
        check("루트 점프 뒤에는 뒤로 갈 곳이 없다", !trail.canGoBack(), "canGoBack was true");
        check("루트가 현재 폴더", "/storage/emulated/0".equals(trail.current()),
                "current=" + trail.current());
    }

    private static void theLimitIsEnforced() {
        Trail trail = new Trail();
        for (int i = 0; i < Trail.LIMIT + 20; i++) {
            trail.push("/f" + i);
        }
        check("트레일 길이는 상한을 넘지 않는다", trail.size() <= Trail.LIMIT, "size=" + trail.size());
        check("가장 최근 폴더는 남는다",
                ("/f" + (Trail.LIMIT + 19)).equals(trail.current()), "current=" + trail.current());
    }

    private static void truncateDropsTheBranchLeftBehind() {
        Trail trail = new Trail();
        trail.push("/a");
        trail.push("/b");
        trail.push("/c");
        trail.truncateTo("/a");
        check("truncate 뒤 크기", trail.size() == 1, "size=" + trail.size());
        check("truncate 뒤 현재", "/a".equals(trail.current()), "current=" + trail.current());
    }
}

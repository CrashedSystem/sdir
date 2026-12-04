package io.github.crashedsystem.sdir;

/**
 * Search: what to query, when to query it, and what an empty box means.
 *
 * <p>The debounce and the scope are the two decisions that can be wrong without looking wrong,
 * and both are pure functions of the text box and the current folder. The daemon's walk is
 * covered by api.sh; this covers the app's half.
 */
public final class SearchTest {

    private static int failures = 0;

    public static void main(String[] args) {
        theQueryIsTrimmed();
        anEmptyBoxMeansNoSearch();
        scopeFollowsTheFolder();
        aTypedWordIsOneSearch();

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

    private static void theQueryIsTrimmed() {
        check("앞뒤 공백은 잘린다", "photo".equals(Search.query("  photo ")),
                Search.query("  photo "));
        check("가운데 공백은 남는다", "my photo".equals(Search.query(" my photo ")),
                Search.query(" my photo "));
        check("탭도 잘린다", "a".equals(Search.query("\ta\t")), Search.query("\ta\t"));
    }

    private static void anEmptyBoxMeansNoSearch() {
        // An empty box must go back to showing the folder, not search for "" and show nothing.
        check("빈 문자열은 검색하지 않는다", !Search.shouldQuery(""), "would have queried");
        check("공백만 있어도 검색하지 않는다", !Search.shouldQuery("   "), "would have queried");
        check("한 글자는 검색한다", Search.shouldQuery("a"), "refused a one-letter query");
    }

    private static void scopeFollowsTheFolder() {
        check("홈 안에서는 홈 전체", "~".equals(Search.scopeFor("/data/data/com.termux/files/home")),
                Search.scopeFor("/data/data/com.termux/files/home"));
        check("홈 하위 폴더도 홈 전체",
                "~".equals(Search.scopeFor("/data/data/com.termux/files/home/projects/sdir")),
                Search.scopeFor("/data/data/com.termux/files/home/projects/sdir"));
        check("저장소 안에서는 저장소 전체",
                "/storage/emulated/0".equals(Search.scopeFor("/storage/emulated/0/Download")),
                Search.scopeFor("/storage/emulated/0/Download"));
        check("com.termux 안에서는 홈 전체",
                "~".equals(Search.scopeFor("/data/data/com.termux")),
                Search.scopeFor("/data/data/com.termux"));
    }

    private static void aTypedWordIsOneSearch() {
        // The debounce rule, as data: five keystrokes inside the window collapse into one.
        Search.Debouncer debouncer = new Search.Debouncer(250);
        long t = 1000;
        debouncer.type("p", t);
        debouncer.type("ph", t + 40);
        debouncer.type("pho", t + 90);
        debouncer.type("phot", t + 150);
        String fired = debouncer.type("photo", t + 200);
        check("타이핑 중에는 아직 안 쏜다", fired == null, "fired " + fired);
        check("마지막 글자 뒤 250ms 에 한 번", "photo".equals(debouncer.dueAt(t + 450)),
                String.valueOf(debouncer.dueAt(t + 450)));
        check("이미 쐈으면 다시 안 쏜다", debouncer.dueAt(t + 500) == null,
                String.valueOf(debouncer.dueAt(t + 500)));
    }
}

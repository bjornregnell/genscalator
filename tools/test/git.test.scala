//> using file ../project.scala
//> using jvm 21
//> using dep org.scalameta::munit::1.3.4

// Tests for tt git's push paths (SM232), fetch reporting (issue 026) and log path-filtering (issue 038).
// The mirror-set push is the risky one: a dropped or reordered remote means work the caller believes is
// pushed is not, and nothing downstream notices. So the argv parsing is tested purely, and the
// multi-remote push is tested END-TO-END against real bare repos in a temp dir — no network, no shell,
// and nothing outside the temp dir is touched. fetch and log print their findings, so those suites
// capture stdout (println goes through Console.out, which Console.withOut rebinds) and assert on the
// REPORT — for fetch the report's honesty IS the defect under test.
class GitPushSuite extends munit.FunSuite:

  test("parsePushArgs reads --repo and keeps every --remote in order") {
    val p = Git.parsePushArgs(List("--repo", "/r", "--remote", "origin", "--remote", "gitlab"))
    assertEquals(p.repo, Some("/r"))
    assertEquals(p.remotes, Vector("origin", "gitlab"))
  }

  test("parsePushArgs with no --remote yields an empty set (push to upstream)") {
    val p = Git.parsePushArgs(List("--repo", "/r"))
    assertEquals(p.repo, Some("/r"))
    assertEquals(p.remotes, Vector.empty)
  }

  test("parsePushArgs keeps a repeated remote (a typo must not be silently de-duplicated)") {
    val p = Git.parsePushArgs(List("--repo", "/r", "--remote", "gitlab", "--remote", "gitlab"))
    assertEquals(p.remotes, Vector("gitlab", "gitlab"))
  }

  test("parsePushArgs reports a missing --repo as absent rather than defaulting") {
    val p = Git.parsePushArgs(List("--remote", "origin"))
    assertEquals(p.repo, None)
  }

  // --tags. OFF unless asked: a tag is a near-permanent published ref, so pushing one must be a
  // decision the caller typed, never a side effect of an ordinary push.
  test("parsePushArgs leaves tags OFF by default") {
    assertEquals(Git.parsePushArgs(List("--repo", "/r", "--remote", "origin")).tags, false)
  }

  test("parsePushArgs reads --tags, in any position among the remotes") {
    assertEquals(Git.parsePushArgs(List("--repo", "/r", "--tags")).tags, true)
    val p = Git.parsePushArgs(List("--repo", "/r", "--remote", "origin", "--tags", "--remote", "codeberg"))
    assertEquals(p.tags, true)
    assertEquals(p.remotes, Vector("origin", "codeberg"))  // --tags must not swallow a following remote
  }

  // End-to-end: one work repo, two bare remotes, one commit pushed to BOTH by a single call.
  test("commit --push --remote x --remote y lands the commit in both remotes") {
    val work = os.temp.dir(prefix = "ttgit-")
    try
      val alpha = work / "alpha.git"
      val beta  = work / "beta.git"
      val repo  = work / "repo"
      for bare <- Seq(alpha, beta) do
        os.makeDir.all(bare)
        os.proc("git", "init", "--bare", "--initial-branch=main", bare.toString).call(cwd = work)
      os.makeDir.all(repo)
      os.proc("git", "init", "--initial-branch=main").call(cwd = repo)
      os.proc("git", "config", "user.email", "test@example.com").call(cwd = repo)
      os.proc("git", "config", "user.name", "Test").call(cwd = repo)
      os.proc("git", "remote", "add", "alpha", alpha.toString).call(cwd = repo)
      os.proc("git", "remote", "add", "beta", beta.toString).call(cwd = repo)

      os.write(repo / "a.txt", "hello\n")
      val msg = work / "msg.txt"
      os.write(msg, "add a.txt\n")
      Git.dispatch("commit", "--repo", repo.toString, "--message-file", msg.toString,
                   "--add", "a.txt", "--push", "--remote", "alpha", "--remote", "beta")

      val local = os.proc("git", "rev-parse", "HEAD").call(cwd = repo).out.trim()
      for bare <- Seq(alpha, beta) do
        val remoteHead = os.proc("git", "rev-parse", "main").call(cwd = bare).out.trim()
        assertEquals(remoteHead, local, s"$bare did not receive the commit")
    finally TestFs.removeAllForce(work)
  }

  // The standalone verb exists so syncing a remote needs no new commit — the real shape it serves is an
  // established repo (upstream set) whose extra mirrors need catching up. NB a branch with NO upstream and
  // exactly ONE remote is refused by git itself: that remote becomes the default push remote, and push.default
  // simple then requires an upstream. The tool surfaces that error rather than quietly setting one, so the
  // seed push below sets the upstream the way a human would.
  test("push --remote sends already-committed work without making a commit") {
    val work = os.temp.dir(prefix = "ttgit-")
    try
      val alpha = work / "alpha.git"
      val repo  = work / "repo"
      os.makeDir.all(alpha)
      os.proc("git", "init", "--bare", "--initial-branch=main", alpha.toString).call(cwd = work)
      os.makeDir.all(repo)
      os.proc("git", "init", "--initial-branch=main").call(cwd = repo)
      os.proc("git", "config", "user.email", "test@example.com").call(cwd = repo)
      os.proc("git", "config", "user.name", "Test").call(cwd = repo)
      os.proc("git", "remote", "add", "alpha", alpha.toString).call(cwd = repo)
      os.write(repo / "a.txt", "hello\n")
      os.proc("git", "add", "a.txt").call(cwd = repo)
      os.proc("git", "commit", "-m", "seed").call(cwd = repo)
      os.proc("git", "push", "-u", "alpha", "main").call(cwd = repo)

      // a second commit the remote has NOT seen, then sync it with the tool alone
      os.write(repo / "b.txt", "second\n")
      os.proc("git", "add", "b.txt").call(cwd = repo)
      os.proc("git", "commit", "-m", "second").call(cwd = repo)
      val before = os.proc("git", "rev-list", "--count", "HEAD").call(cwd = repo).out.trim()

      Git.dispatch("push", "--repo", repo.toString, "--remote", "alpha")

      val after = os.proc("git", "rev-list", "--count", "HEAD").call(cwd = repo).out.trim()
      assertEquals(after, before, "push must not create a commit")
      assertEquals(os.proc("git", "rev-parse", "main").call(cwd = alpha).out.trim(),
                   os.proc("git", "rev-parse", "HEAD").call(cwd = repo).out.trim())
    finally TestFs.removeAllForce(work)
  }

  // END-TO-END tag push against real bare remotes. The parse tests above prove a flag is READ; only
  // this proves a tag ARRIVES. Both tag kinds are exercised on purpose: --follow-tags (the tempting
  // choice) would push the annotated one and silently skip the lightweight one, and a test that used
  // only annotated tags would have called that a pass.
  test("push --tags lands BOTH lightweight and annotated tags, on every remote") {
    val work = os.temp.dir(prefix = "ttgit-")
    try
      val alpha = work / "alpha.git"
      val beta  = work / "beta.git"
      val repo  = work / "repo"
      for bare <- List(alpha, beta) do
        os.makeDir.all(bare)
        os.proc("git", "init", "--bare", "--initial-branch=main", bare.toString).call(cwd = work)
      os.makeDir.all(repo)
      os.proc("git", "init", "--initial-branch=main").call(cwd = repo)
      os.proc("git", "config", "user.email", "test@example.com").call(cwd = repo)
      os.proc("git", "config", "user.name", "Test").call(cwd = repo)
      os.proc("git", "remote", "add", "alpha", alpha.toString).call(cwd = repo)
      os.proc("git", "remote", "add", "beta", beta.toString).call(cwd = repo)
      os.write(repo / "a.txt", "hello\n")
      os.proc("git", "add", "a.txt").call(cwd = repo)
      os.proc("git", "commit", "-m", "seed").call(cwd = repo)
      os.proc("git", "tag", "v0.1.0").call(cwd = repo)                            // LIGHTWEIGHT
      os.proc("git", "tag", "-a", "v0.2.0", "-m", "annotated").call(cwd = repo)   // ANNOTATED

      Git.dispatch("push", "--repo", repo.toString, "--remote", "alpha", "--remote", "beta", "--tags")

      for bare <- List(alpha, beta) do
        val tags = os.proc("git", "tag", "-l").call(cwd = bare).out.trim().linesIterator.toSet
        assert(tags.contains("v0.1.0"), s"lightweight tag missing from $bare: $tags")
        assert(tags.contains("v0.2.0"), s"annotated tag missing from $bare: $tags")
    finally TestFs.removeAllForce(work)
  }

  test("push without --tags leaves tags at home") {
    val work = os.temp.dir(prefix = "ttgit-")
    try
      val alpha = work / "alpha.git"
      val repo  = work / "repo"
      os.makeDir.all(alpha)
      os.proc("git", "init", "--bare", "--initial-branch=main", alpha.toString).call(cwd = work)
      os.makeDir.all(repo)
      os.proc("git", "init", "--initial-branch=main").call(cwd = repo)
      os.proc("git", "config", "user.email", "test@example.com").call(cwd = repo)
      os.proc("git", "config", "user.name", "Test").call(cwd = repo)
      os.proc("git", "remote", "add", "alpha", alpha.toString).call(cwd = repo)
      os.write(repo / "a.txt", "hello\n")
      os.proc("git", "add", "a.txt").call(cwd = repo)
      os.proc("git", "commit", "-m", "seed").call(cwd = repo)
      // Set the upstream first, as the standalone-push test above does: with a single remote and no
      // upstream git refuses the push outright, which would fail this test BEFORE it ever reached the
      // tag question it exists to ask.
      os.proc("git", "push", "-u", "alpha", "main").call(cwd = repo)
      os.proc("git", "tag", "v9.9.9").call(cwd = repo)

      Git.dispatch("push", "--repo", repo.toString, "--remote", "alpha")

      assertEquals(os.proc("git", "tag", "-l").call(cwd = alpha).out.trim(), "",
        "an ordinary push must not publish tags as a side effect")
    finally TestFs.removeAllForce(work)
  }

// Shared by the fetch/log suites below: capture what a dispatch PRINTS. Predef.println goes through
// Console.out, so Console.withOut sees every report line. Only success paths may be exercised this
// way — fail() calls sys.exit, which would take the test JVM with it.
private object GitTestIo:
  def captureOut(body: => Unit): String =
    val bos = java.io.ByteArrayOutputStream()
    Console.withOut(java.io.PrintStream(bos, true, "UTF-8"))(body)
    bos.toString("UTF-8")

  def initRepo(dir: os.Path): Unit =
    os.makeDir.all(dir)
    os.proc("git", "init", "--initial-branch=main").call(cwd = dir)
    os.proc("git", "config", "user.email", "test@example.com").call(cwd = dir)
    os.proc("git", "config", "user.name", "Test").call(cwd = dir)

  def commitFile(repo: os.Path, name: String, content: String, msg: String): Unit =
    os.write.over(repo / os.RelPath(name), content, createFolders = true)
    os.proc("git", "add", name).call(cwd = repo)
    os.proc("git", "commit", "-m", msg).call(cwd = repo)

// fetch (issue 026): the old implementation printed the constant `fetch: up to date` whenever git's
// output was empty — but empty output means "no refs updated", not "you are current", so the message
// asserted a proposition the command never evaluated, and could contradict `tt gitinfo` about the same
// repo seconds apart. These tests pin the honest report: it names the remote actually contacted, states
// the local branch's MEASURED standing when it can, and lists the remotes it did not touch.
class GitFetchSuite extends munit.FunSuite:
  import GitTestIo.*

  test("parseFetchArgs reads --repo and keeps every --remote in order") {
    val p = Git.parseFetchArgs(List("--repo", "/r", "--remote", "origin", "--remote", "upstream"))
    assertEquals(p.repo, Some("/r"))
    assertEquals(p.remotes, Vector("origin", "upstream"))
  }

  test("parseFetchArgs with no --remote yields an empty set (default remote resolved against the repo)") {
    val p = Git.parseFetchArgs(List("--repo", "/r"))
    assertEquals(p.repo, Some("/r"))
    assertEquals(p.remotes, Vector.empty)
  }

  // The issue-026 specimen, end-to-end: remote-tracking refs current, local branch genuinely behind.
  test("fetch names its remote, measures the local branch's standing, and lists unfetched remotes") {
    val work = os.temp.dir(prefix = "ttgit-")
    try
      val alpha = work / "alpha.git"
      val beta  = work / "beta.git"
      val repo  = work / "repo"
      for bare <- List(alpha, beta) do
        os.makeDir.all(bare)
        os.proc("git", "init", "--bare", "--initial-branch=main", bare.toString).call(cwd = work)
      initRepo(repo)
      os.proc("git", "remote", "add", "alpha", alpha.toString).call(cwd = repo)
      os.proc("git", "remote", "add", "beta", beta.toString).call(cwd = repo)
      commitFile(repo, "a.txt", "hello\n", "seed")
      os.proc("git", "push", "-u", "alpha", "main").call(cwd = repo)

      // a second writer advances alpha, so repo's checkout is genuinely 1 behind
      val other = work / "other"
      os.proc("git", "clone", alpha.toString, other.toString).call(cwd = work)
      os.proc("git", "config", "user.email", "test@example.com").call(cwd = other)
      os.proc("git", "config", "user.name", "Test").call(cwd = other)
      commitFile(other, "b.txt", "second\n", "advance")
      os.proc("git", "push").call(cwd = other)

      val headBefore = os.proc("git", "rev-parse", "HEAD").call(cwd = repo).out.trim()

      // first fetch transfers the new commit: the report must NAME alpha and list beta as untouched
      val out1 = captureOut(Git.dispatch("fetch", "--repo", repo.toString, "--remote", "alpha"))
      assert(clue(out1).contains("fetch alpha"))
      assert(clue(out1).contains("(not fetched: beta)"))

      // second fetch: git prints NOTHING (refs already current) while the local branch is still 1
      // behind — the exact case the old constant message called "fetch: up to date"
      val out2 = captureOut(Git.dispatch("fetch", "--repo", repo.toString, "--remote", "alpha"))
      assert(clue(out2).contains("fetch alpha: no new refs"))
      assert(clue(out2).contains("0 ahead, 1 behind alpha/main"))
      assert(!clue(out2).contains("fetch: up to date"))

      // read-only: two fetches moved neither HEAD nor the working tree
      assertEquals(os.proc("git", "rev-parse", "HEAD").call(cwd = repo).out.trim(), headBefore)
      assert(!os.exists(repo / "b.txt"), "fetch must never touch the working tree")
    finally TestFs.removeAllForce(work)
  }

  test("fetch with no --remote resolves the branch's remote and STILL names it in the report") {
    val work = os.temp.dir(prefix = "ttgit-")
    try
      val alpha = work / "alpha.git"
      val repo  = work / "repo"
      os.makeDir.all(alpha)
      os.proc("git", "init", "--bare", "--initial-branch=main", alpha.toString).call(cwd = work)
      initRepo(repo)
      os.proc("git", "remote", "add", "alpha", alpha.toString).call(cwd = repo)
      commitFile(repo, "a.txt", "hello\n", "seed")
      os.proc("git", "push", "-u", "alpha", "main").call(cwd = repo)

      val out = captureOut(Git.dispatch("fetch", "--repo", repo.toString))
      // "up to date" is allowed HERE because it is measured (rev-list against alpha/main), and scoped
      // to the named remote — never the old unqualified constant.
      assert(clue(out).contains("fetch alpha: no new refs"))
      assert(clue(out).contains("up to date with alpha/main"))
      assert(!clue(out).contains("not fetched"), "the only remote was fetched; nothing to list")
    finally TestFs.removeAllForce(work)
  }

// log --path (issue 038): the acceptance sketch from the issue, end-to-end in a scratch repo, plus the
// `--` separator's reason for existing (a path that names a ref must stay a path).
class GitLogSuite extends munit.FunSuite:
  import GitTestIo.*

  test("log --path filters by touched path, repeats as OR, and intersects with --grep") {
    val work = os.temp.dir(prefix = "ttgit-")
    try
      val repo = work / "repo"
      initRepo(repo)
      commitFile(repo, "A.txt", "1\n", "alpha one")
      commitFile(repo, "A.txt", "2\n", "alpha two")
      commitFile(repo, "B.txt", "b\n", "beta one")
      def logOut(extra: String*): String =
        captureOut(Git.dispatch(("log" :: "--repo" :: repo.toString :: extra.toList)*))

      val a = logOut("--path", "A.txt")
      assert(clue(a).contains("alpha one"))
      assert(clue(a).contains("alpha two"))
      assert(!clue(a).contains("beta one"))
      assert(clue(a).contains("=== 2 commit(s)"))

      val b = logOut("--path", "B.txt")
      assert(clue(b).contains("beta one"))
      assert(clue(b).contains("=== 1 commit(s)"))

      assert(clue(logOut("--path", "A.txt", "--path", "B.txt")).contains("=== 3 commit(s)"))

      val ag = logOut("--path", "A.txt", "--grep", "two")
      assert(clue(ag).contains("alpha two"))
      assert(!clue(ag).contains("alpha one"))
      assert(clue(ag).contains("=== 1 commit(s)"))

      // --path composes with the cap contract: the count line still flags a hit --limit
      assert(clue(logOut("--path", "A.txt", "--limit", "1")).contains("hit --limit 1"))
    finally TestFs.removeAllForce(work)
  }

  test("log --path matching nothing yields (no matching commits), not an error") {
    val work = os.temp.dir(prefix = "ttgit-")
    try
      val repo = work / "repo"
      initRepo(repo)
      commitFile(repo, "A.txt", "1\n", "seed")
      val out = captureOut(Git.dispatch("log", "--repo", repo.toString, "--path", "never-existed.txt"))
      assert(clue(out).contains("(no matching commits)"))
    finally TestFs.removeAllForce(work)
  }

  // The separator's whole point: a FILE named like a REF must be read as a path. Without the `--`,
  // git would either error on the ambiguity or read `main` as the branch and return every commit;
  // with it, exactly the one commit that touched the file comes back.
  test("log --path treats a path that names a ref as a PATH (the -- separator at work)") {
    val work = os.temp.dir(prefix = "ttgit-")
    try
      val repo = work / "repo"
      initRepo(repo)                                  // branch is named main
      commitFile(repo, "A.txt", "1\n", "unrelated")
      commitFile(repo, "main", "ref-lookalike\n", "add file named main")
      val out = captureOut(Git.dispatch("log", "--repo", repo.toString, "--path", "main"))
      assert(clue(out).contains("add file named main"))
      assert(!clue(out).contains("unrelated"))
      assert(clue(out).contains("=== 1 commit(s)"))
    finally TestFs.removeAllForce(work)
  }

  // Issue 261101: the window must EXCLUDE, not only parse, and a bare date must mean midnight. The
  // "day ten early" commit is at 00:30, so an unpinned --since 2026-09-10 (git: that date at the
  // CURRENT time of day) would drop it whenever the suite runs after 00:30.
  test("log --since/--until is a window, bare dates mean 00:00, and each row carries its date") {
    val work = os.temp.dir(prefix = "ttgit-")
    try
      val repo = work / "repo"
      initRepo(repo)
      def dated(name: String, when: String, msg: String): Unit =
        os.write.over(repo / name, msg)
        os.proc("git", "add", name).call(cwd = repo)
        os.proc("git", "commit", "-m", msg).call(cwd = repo,
          env = Map("GIT_AUTHOR_DATE" -> when, "GIT_COMMITTER_DATE" -> when))
      dated("a.txt", "2026-09-09T12:00:00", "day nine")
      dated("b.txt", "2026-09-10T00:30:00", "day ten early")
      dated("c.txt", "2026-09-11T12:00:00", "day eleven")
      val out = captureOut(Git.dispatch("log", "--repo", repo.toString, "--since", "2026-09-10", "--until", "2026-09-11"))
      assert(clue(out).contains("day ten early"))
      assert(!clue(out).contains("day nine"))
      assert(!clue(out).contains("day eleven"))
      assert(clue(out).contains("\t2026-09-10\t"))
      assert(clue(out).contains("=== 1 commit(s)"))
    finally TestFs.removeAllForce(work)
  }

  test("pinBareDate pins only a bare YYYY-MM-DD") {
    assertEquals(Git.pinBareDate("2026-09-10"), "2026-09-10 00:00:00")
    assertEquals(Git.pinBareDate("2 weeks ago"), "2 weeks ago")
    assertEquals(Git.pinBareDate("2026-09-10 18:00"), "2026-09-10 18:00")
    assertEquals(Git.parseLogArgs(List("--repo", "r", "--until", "2026-01-02")).until, Some("2026-01-02"))
  }

// Issue 261113: relative paths resolve against --repo, not the cwd. The suite's cwd is never the temp
// repo, so a relative --message-file that works here can only have been read from under --repo.
class GitRepoRelativePathSuite extends munit.FunSuite:
  import GitTestIo.*

  test("commit reads a relative --message-file from under --repo, and show --out writes there") {
    val work = os.temp.dir(prefix = "ttgit-")
    try
      val repo = work / "repo"
      initRepo(repo)
      assertNotEquals(os.pwd, repo)
      os.write(repo / "tmp" / "msg.txt", "repo-relative message\n", createFolders = true)
      os.write(repo / "a.txt", "a\n")
      captureOut(Git.dispatch("commit", "--repo", repo.toString, "--message-file", "tmp/msg.txt", "--add", "a.txt"))
      assertEquals(os.proc("git", "log", "-1", "--format=%s").call(cwd = repo).out.trim(), "repo-relative message")

      val rep = captureOut(Git.dispatch("show", "--repo", repo.toString, "--ref", "HEAD", "--path", "a.txt", "--out", "tmp/a-at-head.txt"))
      assertEquals(os.read(repo / "tmp" / "a-at-head.txt"), "a\n")
      assert(clue(rep).contains((repo / "tmp" / "a-at-head.txt").toString))
    finally TestFs.removeAllForce(work)
  }

  test("inputPath keeps absolute paths and prefers the repo-relative reading") {
    val work = os.temp.dir(prefix = "ttgit-")
    try
      val repo = work / "repo"
      os.makeDir.all(repo)
      assertEquals(Git.inputPath(repo, (work / "x.txt").toString, "f"), work / "x.txt")
      assertEquals(Git.inputPath(repo, "tmp/never.txt", "f"), repo / "tmp" / "never.txt")
    finally TestFs.removeAllForce(work)
  }

// PR batch-merging (issue 261129-git-merge-pr-verbs): replay the sandbox flow end-to-end against a bare
// "forge" whose PR heads live under refs/pull/N/head, exactly where GitHub serves them. Only success paths
// go through dispatch (a refusal calls sys.exit); the refusal RULES that are pure are tested directly.
class GitPrBatchSuite extends munit.FunSuite:
  import GitTestIo.*

  test("checkRefspec accepts one src:dst pair and refuses force, wildcards and deletions") {
    assertEquals(Git.checkRefspec("easy-batch:master"), Right(("easy-batch", "master")))
    assert(Git.checkRefspec("+easy-batch:master").isLeft, "a leading + is a per-ref force")
    assert(Git.checkRefspec("refs/heads/*:refs/heads/*").isLeft)
    assert(Git.checkRefspec(":master").isLeft, "an empty src deletes the remote branch")
    assert(Git.checkRefspec("easy-batch:").isLeft)
    assert(Git.checkRefspec("easy-batch").isLeft)
    assert(Git.checkRefspec("a:b:c").isLeft)
  }

  test("prRefspec has no leading + (an existing prN is fast-forwarded, never replaced)") {
    assertEquals(Git.prRefspec(1069), "pull/1069/head:pr1069")
  }

  test("parse: fetch --pr, merge --abort, branch --new/--from, push --refspec") {
    assertEquals(Git.parseFetchArgs(List("--repo", "/r", "--pr", "7", "--pr", "9")).prs, Vector(7, 9))
    val m = Git.parseMergeArgs(List("--repo", "/r", "--abort"))
    assert(m.abort && m.ref.isEmpty)
    val b = Git.parseBranchArgs(List("--repo", "/r", "--new", "batch", "--from", "origin/main"))
    assertEquals((b.name, b.from), (Some("batch"), Some("origin/main")))
    assertEquals(Git.parsePushArgs(List("--repo", "/r", "--refspec", "batch:main")).refspec, Some("batch:main"))
  }

  // forge = a bare repo with main plus two PR heads under refs/pull/N/head; returns (forge, clone)
  private def setupForge(work: os.Path, pr2File: String, pr2Content: String): (os.Path, os.Path) =
    val forge = work / "forge.git"
    os.makeDir.all(forge)
    os.proc("git", "init", "--bare", "--initial-branch=main", forge.toString).call(cwd = work)
    val author = work / "author"
    os.proc("git", "clone", forge.toString, author.toString).call(cwd = work)
    os.proc("git", "config", "user.email", "test@example.com").call(cwd = author)
    os.proc("git", "config", "user.name", "Test").call(cwd = author)
    os.proc("git", "switch", "-c", "main").call(cwd = author)
    commitFile(author, "base.txt", "base\n", "seed")
    os.proc("git", "push", "origin", "main").call(cwd = author)
    os.proc("git", "switch", "-c", "one").call(cwd = author)
    commitFile(author, "one.txt", "one\n", "pr one")
    os.proc("git", "push", "origin", "one:refs/pull/1/head").call(cwd = author)
    os.proc("git", "switch", "main").call(cwd = author)
    os.proc("git", "switch", "-c", "two").call(cwd = author)
    commitFile(author, pr2File, pr2Content, "pr two")
    os.proc("git", "push", "origin", "two:refs/pull/2/head").call(cwd = author)
    val sandbox = work / "sandbox"
    os.proc("git", "clone", forge.toString, sandbox.toString).call(cwd = work)
    os.proc("git", "config", "user.email", "test@example.com").call(cwd = sandbox)
    os.proc("git", "config", "user.name", "Test").call(cwd = sandbox)
    (forge, sandbox)

  test("fetch --pr, branch, merge twice, push --refspec: the whole batch with zero raw git") {
    val work = os.temp.dir(prefix = "ttgit-")
    try
      val (forge, sandbox) = setupForge(work, "two.txt", "two\n")
      val f = captureOut(Git.dispatch("fetch", "--repo", sandbox.toString, "--remote", "origin", "--pr", "1", "--pr", "2"))
      assert(clue(f).contains("pr1 <- origin pull/1/head"))
      assert(clue(f).contains("pr2 <- origin pull/2/head"))

      val b = captureOut(Git.dispatch("branch", "--repo", sandbox.toString, "--new", "batch", "--from", "origin/main"))
      assert(clue(b).contains("on new branch batch"))

      os.write(sandbox / "untracked-msg.txt", "scratch\n")   // untracked files must not block a merge
      Git.dispatch("merge", "--repo", sandbox.toString, "--ref", "pr1")
      val msg = work / "msg.txt"
      os.write(msg, "Merge PR 2 with a message from a file\n")
      Git.dispatch("merge", "--repo", sandbox.toString, "--ref", "pr2", "--message-file", msg.toString)

      // two --no-ff merge commits: each has two parents, and the second carries the file's message
      val parents = os.proc("git", "rev-list", "--parents", "-n", "1", "HEAD").call(cwd = sandbox).out.trim().split(" ")
      assertEquals(parents.length, 3, "HEAD must be a merge commit (sha + two parents)")
      assertEquals(os.proc("git", "log", "-1", "--format=%s").call(cwd = sandbox).out.trim(),
        "Merge PR 2 with a message from a file")
      assert(os.exists(sandbox / "one.txt") && os.exists(sandbox / "two.txt"))

      // merging pr1 again changes nothing, and the report must not claim a merge
      val again = captureOut(Git.dispatch("merge", "--repo", sandbox.toString, "--ref", "pr1"))
      assert(clue(again).contains("nothing to merge"))
      assert(!clue(again).contains("merged pr1"))

      Git.dispatch("push", "--repo", sandbox.toString, "--remote", "origin", "--refspec", "batch:main")
      assertEquals(os.proc("git", "rev-parse", "main").call(cwd = forge).out.trim(),
                   os.proc("git", "rev-parse", "HEAD").call(cwd = sandbox).out.trim())
    finally TestFs.removeAllForce(work)
  }

  test("merge --abort restores the pre-merge state after a conflict") {
    val work = os.temp.dir(prefix = "ttgit-")
    try
      // PR 2 rewrites base.txt, and so does a local commit: merging pr2 must conflict
      val (_, sandbox) = setupForge(work, "base.txt", "pr two's base\n")
      Git.dispatch("fetch", "--repo", sandbox.toString, "--pr", "2")
      commitFile(sandbox, "base.txt", "local base\n", "local change")
      val before = os.proc("git", "rev-parse", "HEAD").call(cwd = sandbox).out.trim()
      // the conflicting merge itself exits via sys.exit, so start it raw here and test the abort path
      os.proc("git", "merge", "--no-ff", "--no-edit", "pr2").call(cwd = sandbox, check = false)
      assert(os.exists(sandbox / ".git" / "MERGE_HEAD"), "setup: the merge should have stopped on a conflict")

      val out = captureOut(Git.dispatch("merge", "--repo", sandbox.toString, "--abort"))
      assert(clue(out).contains("merge aborted"))
      assert(!os.exists(sandbox / ".git" / "MERGE_HEAD"))
      assertEquals(os.proc("git", "rev-parse", "HEAD").call(cwd = sandbox).out.trim(), before)
      // CRLF-normalised: on Windows git's autocrlf rewrites the restored file's line ending
      assertEquals(os.read(sandbox / "base.txt").replace("\r\n", "\n"), "local base\n")
    finally TestFs.removeAllForce(work)
  }

// The help string is a CARRIER of the verb set, and it had drifted from the dispatch table it describes:
// `diff` and `rm` both shipped without ever being listed, and the safety paragraph went further and named
// `rm` among the verbs "not on the tool, by design" — the very sentence used to argue that allowlisting
// `tt git` is safe. Nothing related the two, so nothing noticed (issue 041's class, in the tool whose
// grants that argument gates). This test DERIVES the expected set from the dispatch table rather than
// restating it, so a new verb cannot be added without its usage line.
class GitHelpCoverageSuite extends munit.FunSuite:

  private lazy val src: String =
    val d = sys.props.get("tt.tools").map(os.Path(_))
      .getOrElse(throw IllegalStateException("cannot locate tools/ (pass -Dtt.tools=<dir>)"))
    os.read(d / "git.scala")

  test("every verb tt git dispatches has a usage line in its own --help") {
    val verbs = """case "([a-z]+)"\s*::\s*rest""".r.findAllMatchIn(src).map(_.group(1)).toVector.distinct
    assert(clue(verbs).sizeIs >= 6, "no dispatch verbs found — has the dispatch shape changed?")
    val undocumented = verbs.filterNot(v => src.contains(s"|  git $v"))
    assertEquals(clue(undocumented), Vector.empty[String],
      s"dispatched but absent from the Usage block: ${undocumented.mkString(", ")}")
  }

  test("the safety paragraph does not deny a verb the tool actually dispatches") {
    val verbs = """case "([a-z]+)"\s*::\s*rest""".r.findAllMatchIn(src).map(_.group(1)).toVector.distinct
    val denied = """(?s)\|Not on the tool, by design: ([^\n]*)""".r.findFirstMatchIn(src)
      .map(_.group(1)).getOrElse(fail("the 'Not on the tool' paragraph is gone — was it renamed?"))
    val contradicted = verbs.filter(v => denied.split("[ ,]+").contains(v))
    assertEquals(clue(contradicted), Vector.empty[String],
      s"--help denies verbs that are dispatched: ${contradicted.mkString(", ")}")
  }

# Git-based Markdown Notes App — Roadmap (native Java)

A minimal Android note-taking app inspired by GitJournal: plain text files stored in a git repo, synced with a remote host.

This branch (`java-only`) replaces the Capacitor + WebView version with a native Android app written entirely in Java.

## Stack

- **Language:** Java only, no Kotlin. Gradle build scripts in Groovy (`build.gradle`), not the Kotlin DSL (`.kts`).
- **UI:** Android Views with Material Components: `RecyclerView` for the list, `EditText` for the editor, `Toolbar` and menus. No Jetpack Compose (it requires Kotlin).
- **Markdown preview:** Markwon (renders Markdown into a `TextView`, no WebView). Fallback if it no longer fits current Android versions: commonmark-java, with the HTML shown in a WebView that has JavaScript disabled.
- **Notes:** plain files, no format: the name is the file name, the tag is the folder, as described in `README.md`.
- **Git:** JGit. JSch (the maintained `com.github.mwiede:jsch` fork) for SSH, optional.
- **Background sync:** WorkManager.
- **Tests:** JUnit, run on the JVM (`./gradlew test`), no device needed.
- **Tooling:** neovim + jdtls, `./gradlew` and `adb`, wrapped in a Makefile. No Android Studio required.

## Architecture

- **No server anywhere in the app.** The only remote server is the git host.
- **Logic in plain Java classes,** with no `android.*` imports, so they can be unit-tested on the JVM:
  - `NoteStore`: lists, reads, writes, moves and deletes the note files of a folder.
  - `GitRepo`: wraps JGit (init, commit, clone, pull, push, conflicts).
  - `SyncManager`: commit → pull → push, with a lock so that two syncs never run at once.
- **Android classes stay thin:** Activities, adapters and the WorkManager worker only call the classes above.

Every phase ends with something that runs on the phone. Git is introduced gradually, so the UI and JGit are never debugged at the same time.

---

## Phase 0 — Setup

- [x] Install the Android SDK command-line tools and a JDK supported by the Android build tools (JDK 21)
- [x] Enable Developer options and USB debugging on the phone
- [x] Remove the Capacitor project: `android/`, `www/`, `package.json`, `bun.lock`, `capacitor.config.json`, `node_modules/`
- [x] Write a minimal Gradle project by hand: `settings.gradle`, root and app `build.gradle`, `gradle.properties`, Gradle wrapper, `AndroidManifest.xml`, one `MainActivity` with one layout saying "Hello"
- [x] Keep the app ID: `com.sully_vian.gitkeep`
- [x] Add one JUnit test that passes
- [x] Rewrite the Makefile: `build`, `install`, `run` (install + launch), `test`, `logs`, `clean`
- [x] Set up jdtls in neovim for the project

**Done when:** "Hello" opens as a native app on the phone, and `make test` runs the JUnit test.

## Phase 1 — Note format (pure Java, no UI)

- [x] Copy `fixtures/` into `app/src/test/resources/fixtures/` (or point the tests at the top-level folder)
- [x] `Note` class: `path`, `title`, `tags`, `createdAt`, `extra` (unknown header keys), `content` (body)
- [x] `NoteFormat.parse(path, text)`: header delimited by `---` on the first line, body without the blank line after it, a file without a header is valid
- [x] `NoteFormat.serialize(note)`: fixed key order, strings double-quoted, unknown keys kept, LF line endings, final newline
- [x] Tests over every fixture:
  - parsing gives the expected title, tags and date
  - unquoted values (`title: no`, `tags: [yes, 2026]`, `created: 2026-11-16`) are read as strings
  - `---` lines in the body are not taken for the end of the header
  - parse → serialize gives back an identical file for files that already follow the writing rules
- [x] Decide what happens to comments in the header (SnakeYAML drops them when writing): accept the loss, or rewrite only the known keys in the original header text

**Done when:** `make test` passes for all fixtures, including the edge cases.

## Phase 2 — Local notes and UI (no git yet)

Notes live in `getFilesDir()/notes`, a flat folder of `.md` files. One step per commit; steps 1 to 3 are pure Java in `core`, with JVM tests against a temporary folder.

1. [x] `NoteStore` reading: constructor takes the folder; `list()` parses every `.md` file (other files and subfolders ignored), `read(path)` parses one. A file that can't be read is skipped by `list()`, never fatal.
2. [x] `NoteStore` writing: `write(note)` serializes to a temp file in the same folder, then renames it over the note (atomic: a crash never leaves half a note). `delete(path)`.
3. [x] New note names: `newPath(createdAt)` gives `YYYYMMDD-HHMMSS.md` in local time, with `-2`, `-3`… when the name is taken. Tests with a fixed time and existing files.
4. [x] Debug fixtures: the top-level `fixtures/` folder packaged as assets of debug builds only (Gradle, no copy committed). On launch, if the notes folder is empty, copy them in. Release builds have no such assets, so the copy does nothing. Check with `adb shell run-as com.sully_vian.gitkeep ls files/notes`.
5. [x] Note list: `MainActivity` shows a `RecyclerView` of titles (file name when the title is empty), newest first by file name (names made by the app are creation times), other names after. Files read on a background thread, the list updated on the main thread.
6. [x] Open a note: tapping a row opens `NoteActivity` with the note's path (replaces `EXTRA_TITLE`). Title field + monospace body field, filled from the file. No saving yet.
7. [x] Save: a few seconds after the last keystroke, and always in `onPause`, only when the title or body changed. Written off the main thread. The list reloads when it comes back to the foreground.
8. [x] Logs: `java.util.logging` in `core` and `app` (still shown in logcat), plus a log file in `files/logs/`, size-capped with rotation, with crashes included. One line per event: notes listed, saved, deleted, errors with their stack trace. File names only, never note content, titles or credentials. `make logfile` prints it from a debug build.
9. [x] Create a note: a "New" button opens an empty editor, with the file name chosen at that moment (its creation time); the file is created on the first save. A new note left empty is never written.
10. [x] Delete: swipe a note in the list (`ItemTouchHelper`), with "Undo" instead of a confirmation. The file is deleted when the message goes away or the list leaves the screen. A "Delete" action on each row for screen readers.

**Done when:** notes can be created, edited and deleted on the phone, and are still there after force-closing the app.

## Phase 3 — Markdown preview (after the alpha)

Postponed: not needed for a first usable version. Phases 4 to 7 come first. Only for notes whose name ends with `.md`.

- [ ] Add Markwon; check that it builds and runs with the current SDK, otherwise switch to the commonmark-java fallback
- [ ] Edit / Preview toggle in the editor
- [ ] Raw HTML in notes is never rendered or executed (check with the XSS fixture, title included)
- [ ] Code blocks highlighted, unknown languages shown as plain text
- [ ] Links open in the external browser
- [ ] Optional: Markdown highlighting inside the `EditText` while typing (Markwon's editor module)

**Done when:** every fixture previews correctly, and the XSS fixture shows only plain text.

## Phase 4 — Local git

The notes folder becomes a git repository. One step per commit; steps 2 and 3 are pure Java in `core`, with JVM tests against a temporary folder.

1. [x] Choose the JGit version (spike): add JGit 7.x to `core`, then check the code that ends up in the APK against Android's API levels (`minSdk` 26): Java methods that the build tools don't rewrite would crash on older phones. Fix what's needed (`coreLibraryDesugaring`, `gc.auto = 0`), and run a real init and commit on the phone. Fall back to JGit 5.13.x (Java 8) if 7.x can't be made safe. Write the decision in the README.
2. [x] `GitRepo`: opens the repository of the notes folder, or creates it, with a `.gitattributes` forcing LF line endings.
3. [x] Commit: `GitRepo.commit(…)` stages the notes that changed or were deleted, and does nothing when nothing changed. Messages name the files (`Edit 20261124-015725.md`), not the titles.
4. [x] The app commits: repository set up at launch; a commit when leaving the editor, after a delete (once "Undo" is gone), and after the fixtures are copied. Not after each autosave. Author: a default (`gitkeep`) until the settings of Phase 5.
5. [x] Dates from git, never stored in the file: last edit of each note, and first appearance for notes whose name isn't a creation time. One walk over the history, cached and updated after each commit.
6. [x] `make notes`: pulls the repository off the phone and runs `git log` and `git fsck` on it.
7. [ ] Optional: hidden "history" screen showing the log of a note.

**Done when:** pulling the notes folder off the device (`make notes`) gives a valid git history.

## Phase 5 — Remote sync (HTTPS + token, manual)

The repository is synced with a remote host over HTTPS, with a personal access token, when the Sync button is pressed. One step per commit; steps 1 to 3 are pure Java in `core`, with JVM tests against local bare repositories (`file://` URLs).

1. [x] `SyncManager.sync()` for a connected repository: commit → fetch → merge (fast-forward when possible) → push when ahead. Fetch and push run on a network thread, commit and merge on the I/O thread, so that saving a note never waits for the network. A lock: a sync asked while one runs gets the running one's result. A push rejected because the remote moved is retried once. Errors sorted into offline, wrong credentials, conflict, other. Logs name the host only, never the token.
2. [x] First connect, to a remote never synced (or after the URL changed): the local branch follows the remote's default branch. Remote empty: push. Nothing in the local repository yet but the setup files: take the remote as it is. Notes on both sides: merge the two histories, then push.
3. [x] Conflicts, until Phase 6: a merge with conflicts is undone (the repository goes back to its last commit, local notes untouched), nothing is pushed, and the status names the files. A repository left in the middle of a merge (app killed) is reset when opened.
4. [x] Settings screen (`androidx.preference`), from the list's menu: repository URL, username, token, author name and email. The author applies to the next commit; empty fields fall back to `gitkeep <gitkeep@localhost>`.
5. [x] The token encrypted with an Android Keystore key, never in plain `SharedPreferences`. A token that can't be decrypted (e.g. after a restore on another phone) counts as not set.
6. [x] Sync button in the list's app bar, status as its subtitle ("Synced 2 minutes ago", "Syncing…", "Offline", "Error: …"). Sync only starts from the list, so only the list reloads after a pull changed notes.
7. [x] Check against a real remote (a throwaway GitHub repository).

**Done when:** an edit on the phone shows up on GitHub/Gitea, and an edit made on the computer shows up on the phone after tapping Sync.

## Phase 6 — Conflicts: union merge

A conflict never stops a sync: when both sides changed the same lines of a note, the merged note keeps the lines of both, and the merge commit says so. Git on a computer does the same, through `.gitattributes`. One step per commit, with JVM tests against local bare repositories.

1. [x] `.gitattributes` gains `*.md merge=union`: written by the setup commit, and added to a repository whose `.gitattributes` lacks it (one cloned, or made before this step), committed with the next commit.
2. [x] A merge with conflicts is finished by the app instead of undone: a note changed on both sides gets the lines of both (this side's first); a file edited on one side and deleted on the other is kept, edited; any other file changed on both sides keeps this side's version. The merge commit lists them (`Join …`, `Keep …`). A sync no longer ends with "conflict".
3. [x] A header key found twice (what a union of two edited `title:` or `tags:` lines gives) loses nothing: two lists are joined without repeats, two strings are joined with " / ", anything else becomes a list of both values.
4. [x] The status line tells how many commits the sync pulled and pushed.
5. [x] Check on the phone against a real remote, with git on a computer: the same lines edited on both sides, an edit against a delete, the same title changed on both sides.

**Done when:** no combination of edits on both sides stops a sync or loses text.

## Phase 7 — Plain notes: the name is the file name, the tag is the folder

Notes lose their YAML header: a note is a file, its name is the file name (extension included, none added), its tag is its folder path, and the app never reads its content. Replaces three earlier decisions: creation time as the file name, a flat notes folder, file names that never change. One step per commit; steps 1 to 4 are pure Java in `core`, with JVM tests.

1. [x] `Note(path, content)` with `name()` and `tag()`. `NoteStore` lists every file that isn't hidden (name starting with `.`, or inside a hidden folder), at any depth, and reads and writes them as they are, UTF-8, nothing added. A file that isn't valid UTF-8 is marked read-only. `NoteFormat` and SnakeYAML removed.
2. [x] Names: refused when empty, containing `/`, starting with `.`, longer than 255 bytes, or taken in the folder (case-sensitive); a refused name is never used nor changed. A new note's first name: its creation time, `YYYYMMDD-HHMMSS`, refused when taken. `NoteStore.move(from, to)`, creating the folders it needs and removing those left empty.
3. [ ] Commits and dates in every folder: every change of the work tree is staged; a delete and an add with similar content are a rename (`Rename a.md to work/a.md`); dates walk every folder and follow renames. `.gitignore` becomes `.*.tmp`, for temp files in any folder. Logs write a short hash instead of a note's path.
4. [ ] Merges join every text file changed on both sides, whatever its extension; a binary file keeps this side's version.
5. [ ] List: name, tag and last edit of each note, newest edit first, notes never committed on top. Editor: a name field instead of the title, saying when the name is refused (forbidden character, taken); the whole file in the content field, read-only for files that aren't UTF-8. The note is moved when the editor is left, unless its new name is refused: it then keeps its name, and a message says so.
6. [ ] Fixtures: renamed after their titles, some in folders (nested too), plus a binary file and a file in another encoding. Their YAML headers stay, as text.
7. [ ] Check on the phone with git on a computer: folders made on the computer show as tags, a note renamed on the phone, the same note renamed on one side and edited on the other (kept under both names), a binary file left alone.

**Done when:** notes made on a computer with any editor, in any folders, show up on the phone as they are, and the phone's renames reach the computer.

## Phase 8 — Tags, search and sorting

- [ ] Filter by tag (folder), a tag including its subfolders, combined with search
- [ ] Move a note to another tag from the editor (an existing folder, or a new one)
- [ ] Search in names and contents (`SearchView`), case-insensitive, with a snippet around the match
- [ ] Sort by last edit, creation date or name
- [ ] Optional: inline `#tags` in the content, as extra tags (careful with `C#`, `#42`, URL anchors and code, see the fixtures)
- [x] Folders, or keep a flat structure: folders, as tags (Phase 7)

**Done when:** the app is used for real notes for a week without missing anything important.

## Phase 9 — Automatic sync

- [ ] Sync when the app comes to the foreground and when it goes to the background
- [ ] WorkManager periodic job (minimum interval: 15 minutes), only with network
- [ ] The same lock in `SyncManager` for the worker, the UI and the commits
- [ ] Reload the open note when a sync changed it (unsaved typing kept)

**Done when:** the Sync button is never pressed manually anymore.

## Phase 10 — SSH (optional)

- [ ] Generate an SSH key in the app, private key stored with the Keystore
- [ ] Show the public key with a copy button, to add as a deploy key on the git host
- [ ] Configure JGit's SSH transport with that key

**Done when:** cloning and syncing work over `git@…` URLs.

## Phase 11 — Polish and release

- [ ] Dark mode (`DayNight` theme)
- [ ] Empty states
- [ ] App icon and splash screen
- [ ] Export or open the notes folder, as a way out when sync is broken
- [ ] "Share logs" button: sends the log file through the Android share menu, for troubleshooting
- [ ] Release signing key (keep a backup!) and release APK, without the debug fixtures
- [ ] Choose distribution: direct APK, F-Droid, or Play Store

---

## Habits to keep throughout

- Keep logic out of Activities: anything that can be a plain Java class is one, with JVM tests. The UI loop on the phone is slow; the test loop on the JVM is fast.
- Use the fixtures as test data, and add a fixture for every bug found with a kind of file.
- Use a throwaway test repo until Phases 6 and 7 are solid, not real notes.
- Phases 5 and 6 are the hardest. Give conflicts time.

## Security reminders

- Never render raw HTML from notes. If a WebView is ever used for the preview, keep JavaScript disabled and never load remote pages.
- Keep credentials (token, SSH private key) encrypted with the Android Keystore.
- Links in notes open in the external browser, never inside the app.

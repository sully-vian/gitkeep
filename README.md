# gitkeep

[![CI](https://github.com/sully-vian/gitkeep/actions/workflows/ci.yml/badge.svg)](https://github.com/sully-vian/gitkeep/actions/workflows/ci.yml)

A simple git-based note-taking app for Android, written in Java

## Philosophy

gitkeep follows the [suckless philosophy](https://suckless.org/philosophy/) and the [Unix philosophy](https://en.wikipedia.org/wiki/Unix_philosophy): do one thing, keep it simple, and measure progress in code removed as much as in code added. Android and Java make this harder, which is a reason to be strict, not lenient.

- **Plain data.** A note is a file, its history is git. No database, no format, no metadata: any editor and any git client work on the same notes.
- **The main thread, plus one for the network.** Files and git run where the UI runs; the user waits for them, which with this app's work is never long (on the phone: opening the repository 50–65 ms, a commit 60–105 ms). The other thread runs the two long tasks while the screen waits for them: a sync (Android forbids the network on the main thread), and reading a long history for the dates, the one other task that grows with use. So the two threads never use the repository at the same time. A new thread needs a reason as strong as these. Fewer threads means no races to guard against.
- **One way to do each thing.** No setting for what the app can decide. Every option is code, tests and states that few people use.
- **No dependency without a written reason,** like the one for JGit 5.13 below.
- **Fail visibly, don't guard the improbable.** A clear error beats code that handles a case that almost never happens.
- **Android as it is.** Platform widgets and lifecycle, no architecture frameworks (ViewModel, dependency injection, reactive streams) on top.
- **Less code is better code.** A change that does the same with fewer lines is an improvement. A feature that doesn't fit these rules isn't added.

## Notes

A note is a file, and the app works like a file system: nothing is taken from a note's content (no title, header or tags), and nothing is added to it. The content is only shown, edited and searched.

- **Name:** the file name, extension included (`Groceries.md`, `todo.txt`, `Ideas`). The app adds no extension.
- **Tag:** the folder path (`work/meetings/Standup.md` is tagged `work/meetings`); none at the root. Folders nest, and a tag includes its subfolders when filtering.
- **Identity:** the path. Two notes can share a name in different folders, never in the same one. Renaming a note or changing its tag moves the file.
- **Hidden files aren't notes:** a name starting with `.`, or anything inside a folder whose name does (`.git`, `.gitattributes`, temp files).
- **Content:** the whole file, as UTF-8, written exactly as typed. A YAML header or `#tags` are just text. A file that isn't text doesn't open, and a message says so: one binary as git sees it (a NUL byte in its first 8000 bytes: an image, a PDF), told from those bytes alone, or one that isn't valid UTF-8 (text in another encoding). It stays in the list, and since it's never opened, it's never written.
- **Dates** come from git: the last edit is the time of the last commit changing the file, the creation the time of the commit that added it, following renames. A note never committed has no date. Reading them walks the history, which grows with use (about 800 ms for 350 commits on the phone), so they're saved in `.git/gitkeep-dates` with the commit they're up to: a start reads that file, and only the commits since are walked. A sync reads the dates of the commits it brings. Otherwise up to 20 new commits (the app's own) are read at once; more (no saved dates) are read on the network thread, while the list waits behind a message that can't be closed, "Reading the history…".

A name is refused when it is empty, contains `/` or a null character, starts with `.`, is longer than 255 bytes (the file system's limit), or is taken in its folder by a note or a folder (case-sensitive, as on Linux: the repository is meant for Linux, Android and WSL). A refused name is never used, nor changed into another: the note keeps its name. A new note is first named after its creation time, `YYYYMMDD-HHMMSS`, and is refused if that name is taken.

Two devices can still create the same path before they sync; their merge joins the two files (see "Conflicts").

The list shows each note's name, tag and last edit, last edited first, with notes never committed on top. The editor shows the name, checked while typed, and the whole file; the note is renamed when the editor is left (closed, home, another app, but not when Android rebuilds the screen, e.g. for a switch to dark mode), unless the name is refused: it then keeps its name, a message says so, and the field shows the name again. A new note left empty isn't created, even with a name typed; a message says so too. The app is portrait only.

Search is a screen of its own, opened from the list's app bar: it only finds and opens notes, so it has no "New", sync or delete to turn off. Each word typed must match the start of a word in a note's name or content (`gro` finds "groceries", `ceries` doesn't), every word is required, case-insensitive and accent-sensitive (`cafe` doesn't find "café"); the tag isn't searched. Results update at each keystroke, sorted by path and without dates (reading them from git isn't worth it to find a note), each with the line around its first match in the content, the match in bold. An empty search shows no note. The notes' contents are read each time the search screen comes in front (a file that isn't text is searched by name only): a note opened from the results may have been edited, renamed or deleted. A result opens scrolled to the match shown in its line; coming back shows the results, with the same words.

In the app, a note is a `Note(path, content)`, with `name()` and `tag()` taken from the path. `NoteStore` lists, reads, writes, moves and deletes notes. Listing reads no file, since a repository may hold large photos or PDFs: a note's content is read when it's opened, or by the search screen. A write goes through a temp file renamed over the note, so a crash never leaves half a note.

## Git library

The app uses [JGit](https://www.eclipse.org/jgit/) **5.13.x**, the last version built for Java 8, not the current 7.x.

- **Why not 7.x:** it calls Java methods that Android only has from API 33 (`InputStream.readAllBytes`, `readNBytes`…), and neither Android's build tools nor its desugaring library provide them. One of them is on the path of `git add` whenever a file's line endings are converted (`.gitattributes` with `eol=lf`), so it would crash on phones older than Android 13, while `minSdk` is 26 (Android 8).
- **How this was checked:** every Java method that JGit's code in the APK calls was looked up in Android's own API table (`platforms/android-*/data/api-versions.xml`). With 5.13.5, nothing needs more than API 26. Then a real init, add, commit, status and log ran on an Android 12 phone, and the resulting repository passed `git fsck`.
- **What 5.13.x still lacks on Android:** Java's monitoring classes and process handles, used only by JGit's garbage collector and statistics. The app turns automatic garbage collection off (`gc.auto = 0`).
- **Moving to a newer JGit** means running the same check again, or raising `minSdk` to 33.

## Git repository

The notes folder is the work tree of a git repository, with `.git` inside it. The app creates it on branch `main`, with a first commit, "Set up the repository", holding two files:

- `.gitattributes`, two lines:
  - `* text=auto eol=lf`: text files are stored with LF line endings, even when a note was edited with CRLF on another computer; binary files are left alone.
  - `* merge=union`: when both sides changed the same lines of a text file, git keeps the lines of both instead of stopping on a conflict (see "Conflicts"). Git doesn't join binary files: it reports a conflict and leaves them as they are.
- `.gitignore`: `.*.tmp`, the temp files of a note being saved, in any folder, which only a crash leaves behind.

Each time the repository is opened, also one cloned or made by hand:

- automatic garbage collection is turned off (`gc.auto = 0`), see above;
- a missing `.gitattributes` or `.gitignore` is written back, and one without a line above gets it added, after the user's own lines; this is committed with the next commit;
- a `.git/index.lock` is deleted. The app is the only program writing to the repository, from a single thread, so a lock found then was left by a commit killed halfway, and would make every later commit fail;
- the app's author, `gitkeep <gitkeep@localhost>`, is written to the repository's config (`user.name`, `user.email`). JGit looks there for the name it writes in the branch's log; without it, it makes one up from the phone's host name, a network lookup that Android refuses on the main thread, and the commit fails.

### Commits

A commit takes every change of the work tree since the last one. The app commits when the editor is left (not on each autosave, nor when Android rebuilds the screen), once the "Undo" of a delete is gone, and at launch for anything left uncommitted. A note renamed in the editor is moved when the editor is left, then committed.

The author is always `gitkeep <gitkeep@localhost>`, on any phone: no setting. Commits made on a computer keep their own author, so `git log` tells which came from the app.

Messages name the files by their path, never their content: `Edit Groceries.md` for one file, else a summary and one line per file. A delete and an add with similar content are a rename (git's rename detection):

```
Edit 2 notes, rename 1

Edit Groceries.md
Edit work/meetings/Standup.md
Rename todo.txt to work/todo.txt
```

## Sync

`SyncManager` syncs with a remote over HTTPS, with a username and a personal access token:

1. commit what's pending;
2. fetch `origin`;
3. merge its branch: a fast-forward when the phone has nothing new, else a merge commit (see "Conflicts");
4. push when ahead. If another device pushed meanwhile, fetch, merge and push once more.

The whole sync runs on the network thread, then reads the dates of the commits it brought. Meanwhile the list waits behind a message that can't be closed, "Syncing…", shown again if the screen is rebuilt or the app left and reopened: nothing else uses the repository during a sync, and one sync runs at a time.

A sync ends as done, offline, credentials refused, or an error with a short reason. Credentials in the URL (`https://user:token@…`) are refused, since they'd be stored in clear in the repository's config. Logs name the host, never the token.

### In the app

The Sync button is in the list's app bar; until a remote is set, it opens the settings. The subtitle shows the last result: "Synced 2 minutes ago, 3 pulled, 1 pushed" (commits; zero counts hidden), "Offline" (checked before trying), "Error: wrong username or token", "Error: …". The list reloads after each sync. Syncs start only from the list, so no note is open while one changes the files.

### Settings and the token

Settings (list menu) hold the HTTPS URL, the username and the token. The URL and username are plain preferences. The token is encrypted (AES-256-GCM) with an Android Keystore key that only this app can use; a token that can't be decrypted (e.g. app data restored on another phone) counts as not set. The screen only shows whether a token is set.

### Conflicts

A conflict never stops a sync and never loses text:

- **A text file changed on both sides in the same lines:** both versions' lines are kept, this side's first, without markers.
- **A file edited on one side, deleted on the other:** kept, with the edit. A note renamed on one side and edited on the other thus exists under both names: the phone's merge doesn't detect renames (git on a computer does).
- **A binary file changed on both sides:** this side's version is kept.

A file is binary as git sees it: a NUL byte in its first 8000 bytes. JGit 5.13 ignores `merge=union`, so the phone does this itself. Git on a computer joins text files the same way, from `.gitattributes`; there, a binary file changed on both sides, or an edit against a delete, still needs settling by hand.

The merge commit's subject is always `Merge remote changes`, followed by its decisions, if any, so a joined note can be found and tidied later:

```
Merge remote changes

Join Groceries.md
Keep work/todo.txt, deleted on one side
Keep photo.jpg, this side's version
```

Pending changes are committed right before the merge. A merge left unfinished by a killed sync is undone when the repository opens; the next sync merges again.

### First sync with a remote

On the first sync with a remote (or a new URL, which forgets the old one):

- The local branch takes the remote's default branch name, and upstream settings are written, so git on a computer knows what to pull from a copy of the repository.
- Remote empty: the phone's history is pushed.
- Phone with only its setup commit: it takes the remote as it is, adds the setup files if missing, and pushes.
- Files on both sides: the histories are merged (same paths joined), then pushed.

## Code

- **Java only,** no Kotlin; Gradle scripts in Groovy. Android Views with Material Components, no Jetpack Compose (it requires Kotlin). JGit for git, JUnit for tests. No Android Studio needed: `./gradlew` and `adb`, wrapped in the Makefile.
- **No server anywhere in the app.** The only remote server is the git host.
- **Logic in `core`,** plain Java with no `android.*` imports, tested on the JVM (`make test`): `NoteStore` (the notes folder), `GitRepo` and `GitDates` (JGit), `SyncManager` (commit, fetch, merge, push), `UnionMerge` (conflicts), `Search` (matching words in a note). The phone is slow to test on; the JVM is fast.
- **`app` stays thin:** activities and adapters only call `core`.
- **Fixtures** (`fixtures/`) are test notes of every kind, used by the JVM tests and copied into an empty notes folder by debug builds. A bug found with a kind of file gets a fixture.

## Releases

- **APKs on [GitHub Releases](https://github.com/sully-vian/gitkeep/releases),** no store. Pushing a tag `vX.Y.Z` publishes one; the tag is the version.
- **One signing key, forever:** Android only updates an app with an APK signed by the same key. It's never in the repository, and secrets can't be read back: keep a backup.
- **Debug builds are a separate app,** "gitkeep debug", so they install next to the release app.

## Security

- **Credentials** (the token, and an SSH key if ever added) are encrypted with the Android Keystore, never stored in plain preferences.
- **Raw HTML in notes is never rendered.** If a preview ever uses a WebView, JavaScript stays disabled and no remote page is loaded.
- **Links in notes** open in the external browser, never inside the app.

## Planned work

In the [GitHub issues](https://github.com/sully-vian/gitkeep/issues), grouped by [milestone](https://github.com/sully-vian/gitkeep/milestones).

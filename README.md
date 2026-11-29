# gitkeep

[![CI](https://github.com/sully-vian/gitkeep/actions/workflows/ci.yml/badge.svg)](https://github.com/sully-vian/gitkeep/actions/workflows/ci.yml)

A simple git-based note-taking app for Android, written in Java

## Notes

A note is a file, and the app works like a file system: nothing is read from a note's content, and nothing is added to it.

- **Name:** the file name, extension included (`Groceries.md`, `todo.txt`, `Ideas`). The app adds no extension.
- **Tag:** the folder path (`work/meetings/Standup.md` is tagged `work/meetings`); none at the root. Folders nest, and a tag includes its subfolders when filtering.
- **Identity:** the path. Two notes can share a name in different folders, never in the same one. Renaming a note or changing its tag moves the file.
- **Hidden files aren't notes:** a name starting with `.`, or anything inside a folder whose name does (`.git`, `.gitattributes`, temp files).
- **Content:** the whole file, as UTF-8, written exactly as typed. A YAML header or `#tags` are just text. A file that isn't valid UTF-8 (an image…) opens read-only, so that saving can't lose what a text field can't hold.
- **Dates** come from git: the last edit is the time of the last commit changing the file, the creation the time of the commit that added it, following renames. A note never committed has no date.

A name is refused when it is empty, contains `/`, starts with `.`, or is taken in its folder (case-sensitive, as on Linux: the repository is meant for Linux, Android and WSL). A refused name is never used, nor changed into another: the note keeps its name. A new note is first named after its creation time, `YYYYMMDD-HHMMSS`, and is refused if that name is taken.

Two devices can still create the same path before they sync; their merge joins the two files (see "Conflicts").

In the app, a note is a `Note(path, content)`, with `name()` and `tag()` taken from the path. `NoteStore` lists, reads, writes, moves and deletes notes; a write goes through a temp file renamed over the note, so a crash never leaves half a note.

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
  - `*.md merge=union`: when both sides changed the same lines of a `.md` note, git keeps the lines of both instead of stopping on a conflict (see "Conflicts"). Notes with other extensions can get the same line, by hand.
- `.gitignore`: `.*.tmp`, the temp files of a note being saved, in any folder, which only a crash leaves behind.

Each time the repository is opened, also one cloned or made by hand:

- automatic garbage collection is turned off (`gc.auto = 0`), see above;
- a missing `.gitattributes` or `.gitignore` is written back, and a `.gitattributes` without one of the lines above gets it added; this is committed with the next commit;
- a `.git/index.lock` is deleted. The app is the only program writing to the repository, from a single thread, so a lock found then was left by a commit killed halfway, and would make every later commit fail.

### Commits

A commit takes every change of the work tree since the last one. The app commits when the editor is left (not on each autosave, nor on a rotation), once the "Undo" of a delete is gone, and at launch for anything left uncommitted. A note renamed in the editor is moved then, in that commit.

Messages name the files by their path, never their content: `Edit Groceries.md` for one file, else a summary and one line per file. A delete and an add with similar content are a rename (git's rename detection):

```
Edit 2 notes, rename 1

Edit Groceries.md
Edit work/meetings/Standup.md
Rename todo.txt to work/todo.txt
```

Names are titles, so the app's log file, meant to be shared for troubleshooting, writes a short hash of a note's path instead (`note 3f2a9c01`).

## Sync

The repository is synced with a remote host over HTTPS, with a username and a personal access token, by `SyncManager`. A sync:

1. commits whatever is pending;
2. fetches the remote (`origin`);
3. merges its branch into the local one: a fast-forward when the phone has nothing new, else a merge commit by the app's author (see "Conflicts" for its message);
4. pushes when the phone has commits the remote doesn't, and when the remote moved in the meantime (another device pushed), fetches, merges and pushes once more.

Fetching and pushing run on a thread of their own, committing and merging on the thread that saves the notes: saving a note never waits for the network, and a merge never runs while a note is being written. Only one sync runs at a time.

A sync ends with one of: done, offline (the host can't be reached), credentials refused, or another error with a short explanation. Credentials written in the URL (`https://user:token@…`) are refused: they would be saved in the repository's config in clear. The token is never logged; the sync's own log lines name the host only.

### In the app

The Sync button is in the list's app bar; while the remote isn't set up, it opens the settings. The app bar's subtitle tells how the last sync ended: "Synced 2 minutes ago, 3 pulled, 1 pushed" (counts of commits: pulled, the remote's commits the phone didn't have; pushed, the phone's commits the remote didn't have, a merge commit included; a count of zero isn't shown), "Syncing…", "Offline" (checked before trying, so no time is lost waiting for the network), "Error: wrong username or token", or "Error: …". The list reloads after every sync. Sync only starts from the list, so no note is open while a sync changes the notes.

### Settings and the token

The settings screen (list menu → Settings) holds the repository's HTTPS URL, the username, the personal access token, and the author of the commits. The author applies to the next commit; left empty, it is `gitkeep <gitkeep@localhost>`.

Everything but the token is saved in clear in the app's preferences: none of it is secret. The token is encrypted (AES-256-GCM) with a key of the Android Keystore, which never leaves it and only this app can use, and only the encrypted token and its IV are saved, in a separate file. A token that can't be decrypted, e.g. after the app's files were restored on another phone without the key, counts as not set and has to be typed again. The settings screen only says whether a token is set.

### Conflicts

A conflict never stops a sync and never loses text. When both sides changed the same file, the merge decides on its own:

- **A text file changed on both sides, in the same lines:** the merged file has the lines of both, this side's first, without conflict markers. It may need tidying, but nothing is lost. Changes in different lines merge without anything special, as with any git merge.
- **A file edited on one side and deleted on the other:** the file is kept, with the edit. This is also what a note renamed on one side and edited on the other gives: the phone's merge doesn't detect renames, so the note is there twice, under both names, and nothing is lost. Git on a computer detects renames, and puts the edit in the renamed file.
- **A binary file changed on both sides (rare: the app only makes text):** this side's version is kept; the other one stays in the history.

The phone does this itself, for every text file whatever its extension: JGit 5.13 doesn't apply `merge=union`, so the app joins the lines of each conflicted file from the three versions (the common one, the phone's and the remote's). Git on a computer does the same for the files `.gitattributes` gives `merge=union` (`.md` by default), with its own merge message; an edit against a delete still stops it there, and is settled by hand.

The merge commit says what was decided, one line per file, so a joined note can be found and tidied later. Its subject always starts with "Merge":

```
Merge remote changes

Join Groceries.md
Keep work/todo.txt, deleted on one side
Keep photo.jpg, this side's version
```

A merge with nothing to decide is just `Merge remote changes`.

Everything pending is committed right before the merge, in the same task. A merge left unfinished by a sync killed halfway is undone when the repository is opened; the next sync merges again.

### First sync with a remote

The first sync with a remote (or with a new URL: what was known of the old remote is forgotten) connects the two sides:

- The local branch takes the name of the remote's default branch (`main`, `master`…), so that both sides talk about the same branch. Upstream settings are written, so that git on a computer, given a copy of the repository, knows what to pull.
- The remote is empty: the phone's history is pushed.
- The phone has nothing of its own yet, only the setup commit's files: it takes the remote's files as they are, with its history, then adds the setup files if the remote lacks them, and pushes that commit.
- Both sides have files: the two histories are merged (two notes with the same path on both sides are joined like any conflict), then pushed.

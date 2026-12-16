# CLAUDE.md — PhotoSlim

All project guidance lives in AGENTS.md (shared with other coding agents) and is imported here:

@AGENTS.md

## Claude Code specifics

- **Shells:** use Bash (Git Bash) for adb, with `export MSYS_NO_PATHCONV=1`. Use PowerShell for `gradlew.bat`, after setting `JAVA_HOME` to the Android Studio JBR.
- **Before you finish:** run `:app:testDebugUnitTest` before claiming a change works, and `:app:installDebug` before asking the user to test on the phone.
- **Long jobs:** run long on-phone monitors in the background, and stop only the processes you started.
- **Git:** never run destructive git operations on `.git`. Commit messages end with the Co-Authored-By line the session provides.

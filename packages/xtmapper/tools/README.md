# XtMapper profile importer

The embedded emulator edits a physical Wayland profile in memory. The extension
provides a one-request Android service for reading and committing that profile.
The upstream APK owns input capture and touch injection.

## Request lifecycle

1. Helper starts `wdh_xtprofiles` through Android init and sends one
   newline-terminated JSON object over the shell-only local socket. The payload
   must fit in 1 MiB. `AppIdentity` resolves the active Android user and the UID
   of the preinstalled APK before the service accepts the request.
2. A `get` request names the foreground package. Protocol 2 returns the Android
   user, current binding, source and destination names, layout, referenced macros,
   global settings, key labels and a revision. Reading leaves app storage untouched.
3. For a `put`, Helper stops the Android app to release its preferences cache.
   The request carries the same package, user and revision, plus the edited lines,
   macros and options. The importer recomputes the selection and rejects stale
   writes with `changed`. It owns the application and enabled markers.
4. `ProfileStore` writes a Helper-managed copy when editing a native profile.
   `AndroidPreferences` stages each affected XML file before publishing any of
   them. A failed publication restores the backups in reverse order. This handles
   write errors within a running process. Each file has its own recovery boundary
   if Android kills the process mid-commit.
5. Helper restarts XtMapper even after a rejected write, unless the emulator is
   shutting down. A successful write and a failed restart are reported separately.

## Updating the extension

The upstream nightly URL can move. Keep the reviewed APK digest in `EXTENSION`.
For an APK update, verify the Kotlin parser, physical key table and macro
constructor used by `XtMapperApi`. Check preference names, defaults and ranges
in `ProfileOptions`. The importer uses Android's internal XML codec and needs
device testing on the Android versions you support.

Create a new release directory and update the destination in `build.sh` before
changing an already published importer. From the catalog root, run
`bash packages/xtmapper/tools/build.sh` with a JDK, Android SDK Platform 36 and
Build Tools 36.0.0. Set `ANDROID_HOME` to the SDK directory. The script also
accepts `ANDROID_JAR` and `D8` overrides.

Validate the catalog and exercise a fresh profile, an existing binding, a copy
with an occupied name, a stale revision, and a failed write in a disposable
Android profile. Check the original layout and unrelated macros after reloading.

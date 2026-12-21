# Contributing to OpenSAB

Want to use another navigation app or music player? [Open an app support request](../../issues/new?template=app_support_request.yml).
If you already have a small change, open a pull request and tell us how you tested it.
For a larger feature, open an issue first so we can talk through it before you spend time writing code.

Write a failing test first, then make it pass. Navigation readers live in
[`NavigationReaders.kt`](domain/src/main/kotlin/com/opensab/domain/nav/NavigationReaders.kt),
and [their tests](domain/src/test/kotlin/com/opensab/domain/nav/NavigationReadersTest.kt)
show how to add a notification example.

Run `./gradlew unitTests` and make sure it passes before opening your pull request.
Leave `.github/workflows` alone in your PR.

Before posting notifications or traces, remove addresses, names and phone numbers.
Keep the notification layout so we can see what the reader needs to handle.
The Contributing Traces page in the wiki explains how to check a log before sharing it.

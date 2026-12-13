# Public export policy

This repository starts from a clean export of the captured WinDeck 1.7.3 engineering snapshot. The initial public export started with a fresh Git history; subsequent commits contain sanitized updates only. Development chat history is excluded.

Excluded: device verification captures, recordings, test suites, test harnesses, build outputs, Gradle/IDE caches, logs, local SDK configuration, signing keys and passwords. Built-in product diagnostics and their source code remain so the shipped application can be rebuilt. Guest sample sources and license notices remain because the application uses them.

Device serial examples use DEVICE_ID. Build helpers use environment variables and project-relative paths instead of a developer workstation layout. Standard guest paths such as `C:\Windows` and Wine drive mappings are runtime interfaces. Upstream author names and copyright notices are retained.

The public APK retains the generic public signing identity introduced in 1.7.1-public.1. Its private key is excluded. It cannot update an installation signed with a different key; export your application data before changing installations.

The original private-evaluation desktop artwork and uncertain audio were replaced with original assets. This update also replaces every new theme sound and Windows 11-style image or vector asset. The optional Linux game archives are excluded from the public build. The public runtime uses open fonts in place of identifiable Microsoft font files. See ARTWORK.md, ARTWORK-173.md, ARTWORK-174.md and RUNTIME.md.

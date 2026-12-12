# Public export policy

This repository starts from a clean export of the completed WinDeck 1.7.1 release. It has no development chat history or previous Git history.

Excluded: device verification captures, recordings, test suites, test harnesses, build outputs, Gradle/IDE caches, logs, local SDK configuration, signing keys and passwords. Built-in product diagnostics and their source code remain so the shipped application can be rebuilt. Guest sample sources and license notices remain because the application uses them.

Device serial examples use DEVICE_ID. Build helpers use environment variables and project-relative paths instead of a developer workstation layout. Standard guest paths such as `C:\Windows` and Wine drive mappings are runtime interfaces. Upstream author names and copyright notices are retained.

The public APK uses a fresh generic signing identity. Its private key is excluded. It cannot update an installation signed with a different key; export your application data before changing installations.

The original private-evaluation desktop artwork and uncertain audio were replaced with original assets. The public runtime uses open fonts in place of identifiable Microsoft font files. See ARTWORK.md and RUNTIME.md.

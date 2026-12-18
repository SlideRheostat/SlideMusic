# SlideMusic 项目约定

- 每次功能更新或问题修复默认将 `app/build.gradle.kts` 中的 `versionName` 增加一个补丁版本（+0.01，例如 3.9.1 → 3.9.2），同时将 `versionCode` 加 1。用户明确指定版本时采用指定版本。
- 同一个改动同步更新 `README.md` 的版本与相关说明、`ARCHITECTURE.md` 的版本基线与实现说明，以及 `CHANGELOG.md` 的版本条目。

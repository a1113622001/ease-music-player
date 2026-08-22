<div align="center">

# 🎵 Ease Music Player (Embedded Lyric Edition)
### 🎧 基于 Jetpack Compose + Rust 核心的轻量级无损音乐播放器 (内嵌歌词增强版)

[![Platform](https://img.shields.io/badge/Platform-Android-3DDC84.svg?style=flat-square&logo=android)](https://github.com/a1113622001/ease-music-player)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.0%2B-7F52FF.svg?style=flat-square&logo=kotlin)](https://kotlinlang.org/)
[![Rust](https://img.shields.io/badge/Rust-1.80%2B-000000.svg?style=flat-square&logo=rust)](https://www.rust-lang.org/)
[![License](https://img.shields.io/badge/License-GPL--3.0-blue.svg?style=flat-square)](LICENSE)

</div>

---

## 📖 分支特性说明 (Fork Highlights)

本仓库是 [Ease Music Player](https://github.com/ease-music/ease-music-player) 的深度增强分支，核心新增了**音频内嵌歌词（Embedded Lyrics）全格式自动提取与回退解析引擎**，并针对国内网络优化了构建管线。

---

## ✨ 核心增强功能

- 🎤 **全格式内嵌歌词提取**：基于 Android Media3 底层元数据管道，自动解析：
  - MP3 ID3v2 `USLT` 非同步歌词二进制帧；
  - FLAC / OGG Vorbis Comment 中的 `LYRICS` 标签；
- 🔄 **智能歌词回退机制**：按照 `外部 .lrc 歌词 > 音乐文件内嵌歌词 > 纯音乐模式` 自动优雅降级，解决本地大曲库歌词缺失痛点。
- ⚡ **国内镜像构建优化**：在 `settings.gradle.kts` 中内置阿里云 Maven 镜像，并在 `.npmrc` 中配置 hoisted 模式，保障跨平台编译 100% 顺畅。

---

## 🏗️ 技术架构

- **UI 呈现层**：现代声明式 Android Jetpack Compose + Material 3 Design
- **音频核心引擎**：Rust 跨平台底层库 (JNI) + AndroidX Media3
- **云端存储支持**：WebDAV、OneDrive 协议支持

---

## 📄 许可证

- 主项目采用 [GPL-3.0 License](LICENSE) 开源；
- 子模块 `ease-order-key` 采用 Apache-2.0 / MIT 双重许可。

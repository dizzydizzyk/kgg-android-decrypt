# KGG 解密 (KggDecrypt)

基于 Jetpack Compose + Kotlin 实现的 Android KGG 音频解密工具。

## 功能特性

- **KGG (V5) 完整解密流程**：容器头解析（音频偏移 / 音频哈希 / `album_audio_id` / 音质标识）、Tencent TEA 密钥解包（V1 / V2）、分段 RC4 / 周期掩码流解密与解密后音频格式自动识别（FLAC / MP3 / OGG）。
- **OGG 自动转码（可选）**：当解密结果识别为 OGG 时，可在「设置」中选择自动转为 **MP3（192 / 320 kbps）** 或 **FLAC**，同时保留原 OGG 的 Vorbis Comment 元数据与内嵌专辑封面。
- **多种密钥来源**：
  - 本地 SQLite ekey 数据库（获取 ekey 或解密成功时自动按 hash 去重入库，后续解密与扫描优先从本地库命中；支持在「密钥库」页搜索、查看、复制、导出 JSON / `.db` 及删除清空）。
  - Root 自动读取 Android 酷狗 MMKV 密钥库（`/data/data/com.kugou.android/files/mmkv/mggkey_multi_process`）。
  - 手动选择导出的 MMKV 密钥库文件（`mggkey_multi_process`）。
  - 无 Root 状态下可选在线 ekey 获取（支持通过 JSON 一键导入或手动填写账号与设备参数，在本地数据库与 MMKV 缺少密钥时自动兜底请求并 AES-256-CBC 解封装）。
- **批量解密**：支持多选文件与系统分享导入，解密结果输出至 `Music/KggDecrypt/`。

## 构建与测试

```bash
./gradlew testDebugUnitTest assembleRelease
```

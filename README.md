# PitchCoach（声境）

<p align="center">
  <img src="docs/assets/app-icon.png" alt="PitchCoach app icon" width="112" height="112">
</p>

<p align="center">
  <strong>一款完全离线、隐私优先的 Android 声乐练习与 AI 人声/伴奏分离工具。</strong><br>
  <em>A 100% offline, privacy-first Android vocal studio for AI stem separation, real-time pitch coaching, follow-along practice, and guitar tuning.</em>
</p>

<p align="center">
  <img src="docs/assets/ui-showcase.svg" alt="PitchCoach UI showcase">
</p>

---

## 核心特性 / Highlights

### 1. 离线双模型 AI 人声与伴奏分离（AI Vocal Studio）
- **完全本地运行**：基于 ONNX Runtime Mobile（`arm64-v8a`），**无网络权限、不上传任何音频、无账号与订阅依赖**。
- **双模式自由切换**：
  - **纯净双轨（推荐）**：串行运行两个专用主轨模型——`UVR_MDXNET_1_9703` 直出纯人声、`UVR-MDX-NET-Inst_HQ_4` 直出无毛躁纯伴奏，自动释放模型内存且不保留多余副轨，彻底避免传统相减法带来的伴奏人声毛刺。
  - **极速练唱**：单模型快速出轨，配合振幅补偿（`compensate`）与余弦重叠融合（Overlap-Add），满足快速扒音高与日常练唱需求。
- **后台熄屏保活 & 存储管理**：支持 Android 前台服务熄屏后台分离与通知栏进度显示；分离完成后支持一键**清理原曲缓存**释放空间，并支持将纯人声、纯伴奏或自定义混音直接导出至 `Music/PitchCoach/`。

### 2. 双轨混音台 & 跟唱音准评分
- **独立音量与预设**：原曲 / 弱原唱 / 纯伴奏 / 纯人声一键切换，支持 `0% ~ 150%` 实时无爆音混音调节（内置 `tanh` 软限幅）。
- **升降调 / 变速 / AB 循环**：支持 `-6 ~ +6` 半音实时升降调、`0.70x ~ 1.20x` 变速不变调、个人音域自动推荐调性，以及 AB 循环反复攻克难点乐句。
- **同步歌词 & 跑调复盘**：支持导入标准 `.lrc` 歌词；跟唱结束自动生成音准评分报告，并定位 Top 3 跑调片段一键跳转 AB 循环重练。

### 3. 清唱音准仪 & 自适应麦克风校准
- **高精度混合基频引擎**：采用滚动分析窗 + YIN / MPM 混合检测 + 八度纠错 + 平滑防抖，提供实时音名、音分偏差（`±10 cents` 合格区间）、频率、稳定度与音高/音量双维时间轴曲线。
- **便捷录制控制**：支持开始、暂停/继续、保存、一键**重录**与**取消保存**（自动清理未保存临时录音）。
- **弱音识别优化 & 1.5 秒环境校准**：
  - 优先采用低延迟人声音源（`VOICE_PERFORMANCE` / `MIC`），前端内置去直流 + 65 Hz 高通滤波与双通道增益归一化；
  - 支持 **高灵敏 / 标准 / 抗噪** 三档切换、**1.5 秒环境底噪校准**、自动底噪追踪及双门限迟滞（保住轻声起音与渐弱尾音），清唱与跟唱实时同步生效。
- **声乐热身 & 节拍器**：内置多套钢琴音阶带练与可调 BPM / 拍号节拍器。

### 4. 固定弦吉他调音器
- 锁定单根目标弦调音，自动折叠泛音至目标八度，内置真实木吉他采样标准参考音。
- 支持常用调弦：Standard、Half Step Down、Drop D、D Standard、DADGAD、Open G、Open D。

---

## 下载与安装 / Download

前往本仓库的 **[Releases](../../releases)** 页面下载最新 `PitchCoach-arm64-v8a.apk`（仅支持 64 位 `arm64-v8a` Android 8.0+ 设备）。

> **隐私说明**：应用在 `AndroidManifest.xml` 中未申请任何网络权限（无 `INTERNET` 权限），所有 AI 推理、音高分析与录音文件均完全保存在本地设备。

---

## 本地构建与测试 / Build & Test

环境要求：JDK 17+（推荐 JDK 17 或 Android Studio 内置 JBR）、Android SDK Platform 36、Build-Tools 36.0.0。

详细环境配置请参考 [docs/TESTING_ENVIRONMENT.md](docs/TESTING_ENVIRONMENT.md)。

```bash
# 运行全部 JVM 单元测试
./gradlew :app:testDebugUnitTest --no-daemon

# 构建 arm64-v8a Debug APK
./gradlew :app:assembleDebug --no-daemon
```

产物输出路径：`app/build/outputs/apk/debug/app-debug.apk`。

---

## 技术架构 / Architecture

- **UI 与架构**：Kotlin + Jetpack Compose + Material 3 + Coroutines / StateFlow
- **离线 AI 分离**：ONNX Runtime Android (`1.20.0`) + 纯 Kotlin Stockham 混合基 STFT/iSTFT（支持 `4096 / 5120 / 6144 / 7680`）+ Overlap-Add 无缝拼接
- **音频引擎**：`AudioRecord` + `AudioTrack` 双轨实时混音 + 65 Hz 高通滤波 + 自适应双门限噪声门 + Hybrid YIN/MPM 音高引擎
- **本地存储**：文件系统曲库/录音管理（WAV + CSV）+ Room 持久化层

```text
com.pitchcoach
├── core
│   ├── audio       # 录音采集、信号调理、自适应噪声门、双轨混音、WAV I/O、导出
│   ├── lyrics      # LRC 时间轴歌词解析
│   ├── music       # 十二平均律映射、音分计算、吉他调弦、声乐带练
│   ├── pitch       # YIN / MPM 混合基频检测、离线音轨提取、跟唱评分与跑调定位
│   ├── separation  # 混合基 STFT、UVR MDX-Net 双模型串行分离、前台服务
│   └── session     # 练习帧汇总与音符事件构建
├── data            # 曲库、录音记录、个人音域、麦克风校准配置持久化
├── design          # Compose 主题与音高仪/双维曲线自定义组件
└── features        # Song Studio（歌曲分离与跟唱）、Pitch Meter（清唱与吉他调音）
```

---

## 开源许可与致谢 / License & Notices

本项目代码基于 **MIT License** 开源，详见 [LICENSE](LICENSE)。  
第三方音频采样、推理引擎与开源模型致谢请见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)。

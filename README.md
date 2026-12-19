<p align="center">
  <img src="docs/logo.svg" width="104" alt="Material Long 的笑脸卷纸图标">
</p>

<h1 align="center">Material Long</h1>
<p align="center">把滚动列表接成一张 PNG，固定页头和底栏各留一次。</p>
<p align="center">Android 10+　·　Material Design 3　·　中英文界面　·　离线处理</p>

| 中文 · 浅色 | English · Light | English · Dark |
|:---:|:---:|:---:|
| ![中文自动长截图首页](docs/api35-zh.png) | ![英文截图范围设置](docs/api35-light.png) | ![英文深色模式首页](docs/api35-dark.png) |

上图由 Robolectric 在 Android 15 环境中渲染，使用应用的实际首页。Android 12 及以上跟随系统动态配色，颜色会随壁纸变化。

## 第一次截图

1. 打开 Material Long，选 **自动滚动**，点 **开始长截图**。按系统提示开启 Material Long 无障碍服务。
2. 打开要截取的页面，停在希望保留的第一行。点悬浮球开始，或用下文的快捷设置磁贴。
3. 应用逐段滚动。到达底部后自动结束，也可以随时点 **结束**。
4. 在预览中双指缩放，拖动查看接缝。需要裁剪时拖动四角，点 **应用**。点 **保存** 将 PNG 写入 `Pictures/MaterialLong/`，或点 **分享**。

**自己滑动** 模式适合需要控制节奏的页面。按提示允许悬浮球和系统屏幕捕获，打开目标页面后开始。每次上滑一小段，保留一部分上一屏的内容，松手稍停。出现「未接上」时向下滑回一点再停住。手动滚动无需开启无障碍服务。

## 设定截图范围

- 首页四个输入框使用屏幕像素坐标。下方示意图按实际屏幕等比缩放，例如 1080 × 2424。默认范围排除底部导航栏。
- 实心点表示当前角点，默认选中右下角。点左上角可切换。直接拖动角点可快速框选，四个输入框同步更新。
- 在预览空白处拖动可微调选中点。滑条从 5× 到 50×，默认 10×。手指沿一个方向累计移动 10 个屏幕像素，坐标就改变 1 个像素。宽和高至少各保留 48 像素。
- 点 **框选截图范围** 打开悬浮面板。在面板和四个边缘手柄之外可正常切换应用、点击或滚动。拖动标题可移动面板，点箭头可收起面板并隐藏手柄。点 **完成** 保存，或点 **取消** 退出。

## 自动滚动中断排查

自动滚动期间，应用通过悬浮控件保持亮屏。系统取图超时、限频或像素读取失败时，会停在当前位置，最多再试 3 次。手势被取消后先检查实际位移，页面已经移动时直接拼接。系统明确拒绝授权或页面禁止截图时会停止并保留已有内容。

若仍提前结束，请打开帮助页的 **诊断日志**，查看最后一次 `Completion` 前的 `screenshot failed`、`screenshot recovered` 或 `scroll unconfirmed`。其中 `androidCode` 是系统返回的截图错误码。旧版的“截图权限失效”也可能指暂时取不到画面。

## 长图、草稿和存储

- 预览顶部显示实际像素尺寸，点 **查看 → 底部** 检查末行。裁剪和分享位于顶栏，底部 **保存** 导出一张 PNG。点 **放弃** 并确认会删除本机草稿，已保存的图片不受影响。返回键保留草稿。
- 自动滚动遇到静止画面时会等待并复核，减少加载中的列表提前结束。持续变化、长时间加载或无法匹配的页面仍可能中断。
- 新草稿按 1,024 行分片，每 64 行独立无损压缩。完成的分片原子提交，重启后可恢复同一会话的连续分片。兼容 1.0.0 的原始像素草稿。预览按可见范围采样，保存按行编码，无需把整张图展开到内存。
- 截图时会估算导出所需空间并留出缓冲。空间不足时停止并尽量保留已完成的部分，可腾出空间后重试保存。实际长度还取决于设备、可用空间和页面内容。相册或聊天应用可能无法完整显示超长 PNG，建议先在应用内预览检查。

## 从快捷设置启动

在 Android 13 及以上，选 **自动滚动**，点右上角帮助按钮旁的 **添加快捷设置磁贴** 图标，在系统提示中确认。也可以下拉快捷设置，打开编辑界面，拖入 **Material Long**。

- 在目标页面点磁贴，系统收起面板后开始截图。磁贴和悬浮球都不会模拟上划来关面板。
- 磁贴灰显时，检查是否处于自动模式、无障碍服务是否已连接，以及是否正在截图或编辑区域。Android 10 还需要屏幕捕获授权。
- 退出预览会保留未保存的草稿。再次启动时会先打开这张草稿。要替换它，请在首页点 **新建截图 → 放弃并新建**，或先保存。
- 不需要 Shizuku 或 Root。磁贴使用 Android 的 [TileService](https://developer.android.com/reference/android/service/quicksettings/TileService#startActivityAndCollapse(android.app.PendingIntent))，Android 14 起通过不可变 PendingIntent 打开无界面入口。入口立即结束，独立于预览任务。

## 固定页头和滚动时消失的底栏

有些页面首屏的底栏会在第一次上滑后收起。自动和手动模式会从两帧共同可见的正文中选择接缝，跳过首屏浮在正文上的底栏。后续画面确认下方出现更多正文时，应用会先写入这段内容，再接上新的行。一直固定的底栏只在长图末尾保留一次。

## 上半屏固定，只有下方能滚动

![两次滚动截图中的固定页头、共同条目 C、新条目 D 和 E，以及去重后的结果](docs/stitch.svg)

先用默认范围试截。第一划从选区高度约 79% 处开始，距离约为选区高度的 18%。识别出列表后，再按实际活动范围调整后续滑动距离。

[拼接算法](app/src/main/java/com/enoogo/materiallong/engine/MovingBandMatcher.kt) 在每行取 32 个横向采样点，寻找连续变化的行。对每个候选位移，比较移动前后的 RGB 差异，要求多个位置同时吻合。固定区域和纯色留白不会单独给位移投票。分散的小动画和顶部的变化区域可以被排除。证据不足时还会尝试原有的亮度模板匹配。遇到明显变形的画面，先停下来重新取图一次。

| 遇到的情况 | 建议操作 |
|---|---|
| 首次上划落在固定区域，列表没有动 | 点 **框选截图范围**，将上下边界缩到可滚动区域。也可以在首页直接输入像素坐标。 |
| 只想滚动中间的列表，还想保留上下内容 | 框选列表，打开调节图标，启用 **保留完整页首页尾**，点 **完成**。 |
| 自动滚动经过视频、广告或连续重复的条目时错位 | 暂停动画，缩小范围或改为自己滑动。完全相同的重复画面、没有重叠的两帧以及多个独立滚动区都可能造成歧义。 |
| 页面禁止截图，或存储空间不足 | 应用会停止并尽量保留已接好的部分。返回预览检查后再保存。 |

## 权限与数据

- 自动模式用无障碍服务获取画面并执行滚动。服务配置没有请求读取窗口控件树。手动模式使用系统屏幕捕获和悬浮控件。
- 截图可能包含通知和个人信息。启动前请检查屏幕内容，分享前请检查整张长图。
- 清单没有申请网络权限。草稿和诊断日志保存在本机。帮助页的 **诊断日志** 可查看位移、手势结果和停止原因。复制日志前请先检查内容。

## 构建与验证

版本 `1.2.0`，版本号 `29`，发布包名 `com.enoogo.materiallong`。项目基于 Lianye NavFix 0.1.24，可与原包并存。需要 JDK 17、Android SDK Platform 35 和 Build Tools 35.0.0。设置 `ANDROID_HOME` 或在根目录的 `local.properties` 配置 `sdk.dir`。

在 Windows PowerShell 运行以下命令。

```powershell
.\gradlew.bat testDebugUnitTest
.\gradlew.bat assembleRelease -PlocalTestSigning=true
```

本地测试包输出到 `app/build/outputs/apk/release/app-release.apk`。以上参数使用 Android 调试证书签署经过 R8 优化的 Release 构建。1.2.0 的 GitHub 安装包沿用 1.1.1 的调试签名以便覆盖安装。独立发布建议使用自己保管的正式证书。正式发布时去掉该参数，通过环境变量或本机的 `local.properties` 提供 `storeFile`、`storePassword`、`keyAlias` 和 `keyPassword`。未配置签名时生成未签名的 Release 包。不同签名通常无法覆盖安装，切换前请先导出需要保留的草稿。

可选的界面渲染测试单独运行，输出目录为 `app/build/screenshots/`。

```powershell
.\gradlew.bat -I tools/render.gradle testDebugUnitTest --tests "*RenderTest"
```

### 测试范围

- [超长图测试](app/src/test/java/com/enoogo/materiallong/engine/LongCaptureTest.kt) 模拟 1080 × 2365 视口，重放 44 次滑动，在 31,571 像素处连续模拟三次取图失败，再模拟页面暂停和手势取消，恢复后拼接到 120,123 像素。重新读取草稿并导出一张 PNG，逐行核对左、中、右三个像素。另测随机像素跨块裁剪和分片截断。

- [逐行拼接测试](app/src/test/java/com/enoogo/materiallong/engine/FullHeightStitchTest.kt) 覆盖 1080 × 2400 画面、固定页头与底栏、首屏底栏消失和末段短距离滚动。
- [局部滚动测试](app/src/test/java/com/enoogo/materiallong/engine/MovingBandMatcherTest.kt) 覆盖顶部动画、稀疏文字、重复分隔线、带行填充的像素缓冲和小位移。另有[离线设备样本](app/src/test/resources/README.md)用于验证重复段落和跳页。
- [示意图坐标测试](app/src/test/java/com/enoogo/materiallong/ui/main/AreaTransformTest.kt) 检查 1080 × 2424 的缩放、两角约束及 5× 到 50× 每档正反向的像素位移。
- [界面测试](tools/render/HomeRenderTest.java) 渲染首页并检查无界面入口连续启动两次均会结束。[预览测试](tools/render/PreviewRenderTest.kt) 检查压缩草稿的加载、保存与放弃按钮的尺寸、取消和确认放弃。界面测试无法验证 SystemUI 的实际动画或目标应用如何响应手势。

### Pixel 9a 真机验收清单

以下项目需要连接真机验证，目前尚未完成。

- [ ] 在长列表超过 18,000 像素后继续滚动，核对预览与导出的 PNG 尺寸，检查末行和接缝。
- [ ] 检查结束按钮圆角、关于页仓库链接、放弃与取消操作。

- [ ] 在带编号的长列表上点磁贴，确认面板退出，首行未被提前滚走，长图不含面板和悬浮球。
- [ ] 截到一半点结束，返回首页选择放弃并新建。重新定位到指定首行，再点磁贴，连续三轮确认首行一致。
- [ ] 测试上半屏固定的列表，检查页头和底栏各出现一次，逐条确认接缝没有重复或跳号。
- [ ] 验证手动模式、浅色与深色、末页短距离滚动、裁剪和保存。检查相册中 PNG 的首尾内容。

## 开源许可

保留原项目的 [MIT 许可与版权声明](LICENSE)。应用图标为原创卷纸形象。界面操作和磁贴使用 Google [Material Symbols Rounded](https://developers.google.com/fonts/docs/material_symbols)，转为本地 VectorDrawable，遵循 [Apache License 2.0](app/src/main/assets/Material-Symbols-LICENSE.txt)。

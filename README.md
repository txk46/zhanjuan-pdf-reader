# 展卷

<img src="app/src/main/res/drawable-xxxhdpi/banner.png" width="420" alt="展卷">

给当贝 D5X Pro 投影仪（安卓 9）写的 PDF 阅读器，适合看资料、报告、学习手册和扫描书，装好以后只用遥控器就能操作。

当前版本 **1.0.2**：[下载安装包](https://github.com/txk46/zhanjuan-pdf-reader/releases/latest)。怎么安装、按哪个键，见 [使用说明.pdf](使用说明.pdf)。

个人作品，和当贝公司无关。只在这款投影仪和两台安卓模拟器（安卓 9、Android TV 14）上测过，别的设备不保证能用。

## 能做什么

- **放文件**：手机扫码传文件，在电脑浏览器里拖进去，从 U 盘导入，或者在投影仪的文件管理里直接点开
- **四种显示方式**：放大分屏（去掉白边后放大，只在行与行之间分开）、半页并排、整页、双页
- **扫描书**：自动裁边、去灰底、扶正歪页，一张图里扫了两页的会拆开
- **找地方**：目录、总览、跳页、搜索、书签，跳走以后可以回到原处
- **其他**：六套配色、自动翻页、定时休息、阅读统计、备份和恢复

## 不支持的

只看 PDF。没有大字重排、划线批注、扫描书文字识别，也不能编辑和填表。个别页面图片太大或花纹太密，会写明原因并跳过这一页。

## 测试情况

- pdf.js 的 1132 份公开测试文件全部跑过，没有崩溃和卡死，详见 [兼容测试结果.txt](兼容测试结果.txt)。
- 投影仪实测（2026-12-21）：翻页从按键到出画面，中位 11 到 20 毫秒。
- 1.0.2 改了两处，在安卓 9 模拟器上测过：从 U 盘导入时，不再在盘上留下空文件夹；快按确定键打开输入框，不会再卡住，连开 100 次都正常。2026-12-24 装到投影仪，输入框连开 20 次也正常。

## 隐私

不访问外网，没有广告和统计上报。传文件服务只在「传文件」页打开时运行，只接受局域网里的连接。

## 编译

需要 JDK 17 以上和 Android SDK 36。

```bash
echo "sdk.dir=$HOME/Library/Android/sdk" > local.properties
./gradlew :core:test :app:assembleDebug
```

- 编译结果：macOS 在 `~/Library/Caches/zhanjuan-build/app/outputs/apk/`，其他系统在 `app/build/outputs/apk/`。
- 正式包用 `./gradlew :app:assembleRelease`。签名密钥不在仓库里，缺了它，编出来的正式包没有签名，装不上。
- 调试包和正式版签名不同，不能互相覆盖。别为了装调试包去卸载正式版，文件和进度会一起删掉。

| 目录 | 内容 |
| --- | --- |
| `core/` | 页面分析：裁边、找行、歪斜、分栏、去灰底，纯 Kotlin，可以在电脑上测试 |
| `app/` | 安卓部分：书架、阅读界面、传文件 |
| `tools/` | 图标、横幅、内置指南和说明书的源文件 |

## 许可

展卷用 MuPDF 打开 PDF，所以整个项目按 [AGPL-3.0](LICENSE) 开源：可以自由使用、修改和分发；把安装包或改过的版本给别人时，要按同一许可提供源码。用到的组件：

| 组件 | 许可 |
| --- | --- |
| MuPDF 1.28.5（打开和绘制 PDF，源码：[引擎](https://mupdf.com/downloads/archive/mupdf-1.28.5-source.tar.gz)、[安卓封装](https://github.com/ArtifexSoftware/mupdf-android-fitz)） | AGPL-3.0 |
| 思源黑体 | SIL OFL 1.1 |
| ZXing 3.5.4（二维码） | Apache-2.0 |

组件的许可说明在 `app/src/main/assets/licenses/`。

同一台投影仪上的另外四个应用：[灯下](https://github.com/txk46/dengxia-epub-reader)（EPUB）、[对白](https://github.com/txk46/duibai-video-player)（视频）、[余音](https://github.com/txk46/yuyin-music-player)（音乐）、[抽屉](https://github.com/txk46/chouti-file-manager)（文件管理）。

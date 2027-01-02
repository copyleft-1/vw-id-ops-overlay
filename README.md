# VW ID OPS Overlay

![OPS Overlay 预览](docs/preview.jpg)

在车机 HMI 上叠加显示倒车 OPS 雷达数据，并在倒车时于左侧 195px 常驻区显示北京时间，解决了系统进入 OPS 界面时全车无时间显示的问题。

## 当前版本

- 源码：`agent/src/opsdist52/OpsOverlayAgent52.java`
- 构建产物：`build/ops-overlay-agent-v52.jar`
- 车机部署路径：`/data/ops-overlay/ops-overlay-agent.jar`
- 热加载包装器：`/data/ops-overlay/ops-loader.jar`

## 功能

- 在倒车 OPS 界面上叠加前后 8 颗雷达的厘米距离数字。
- 左侧常驻区显示北京时间（东八区，`HH:mm`），位于 PA 按钮下方。
- 时间由车机统一泊车状态 `IsParkingActivated` 控制：进入泊车即显示，点叉号、按实体 Parking 键或车速超过 15 自动退出泊车时立即隐藏。
- 时间使用车机自带字体 `VWTextCarUI-Bold.ttf`（36 号、透明背景），不额外打包字体文件；日间深灰 `#222222`，夜间柔灰 `#D4D4D4`，自动跟随车机日夜模式。
- 事件驱动刷新；OPS 界面未就绪时短暂重试，不做全量轮询。

## 目录结构

- `agent/src/opsdist*/`：各版本源码，当前主线为 `opsdist52`。
- `build/`：编译输出与各版本 jar。
- `deploy/`：车机安装脚本、启动脚本与部署说明。

## 安装

把 `deploy/` 下的文件传到车机 `/data/ops-overlay/`，root 执行：

```sh
sh install.sh --start
```

安装后注册的 VW Hub 插件 `/data/vwhub/plugins/85-ops-overlay/` 仅用于展示（`ENABLED=0`），不由 VW Hub bootstrap 拉起；启动由 `/vw/hmiroot.sh` 直接后台调用 `/data/ops-overlay/boot.sh`，每次 HMI 启动尽早注入。

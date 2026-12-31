# VW ID OPS Overlay

![OPS Overlay 预览](docs/preview.jpg)

在车机 HMI 上叠加显示倒车 OPS 雷达数据，并在倒车时于左侧 195px 常驻区显示北京时间，解决了系统进入 OPS 倒车界面时全车无时间显示的问题。

## 当前版本

- 源码：`agent/src/opsdist52/OpsOverlayAgent52.java`
- 构建产物：`build/ops-overlay-agent-v52.jar`
- 车机部署路径：`/data/ops-overlay/ops-overlay-agent.jar`
- 热加载包装器：`/data/ops-overlay/ops-loader.jar`

## 功能

- 在倒车 OPS 界面上叠加前后 8 颗雷达的厘米距离数字。
- 左侧常驻区显示北京时间（东八区，`HH:mm`），位于叉号按钮下方、底部按键上方。
- 时间随倒车状态显示，倒车退出或 OPS 数据消失后立即隐藏。
- 事件驱动刷新，无 1 秒轮询。

## 目录结构

- `agent/src/opsdist*/`：各版本源码，当前主线为 `opsdist52`。
- `build/`：编译输出与各版本 jar。
- `deploy/`：车机安装脚本、启动脚本与部署说明。

## 安装

把 `deploy/` 下的文件传到车机 `/data/ops-overlay/`，root 执行：

```sh
sh install.sh --start
```

安装后注册为 vwhub 插件 `/data/vwhub/plugins/85-ops-overlay/`，车机重启会自动加载。

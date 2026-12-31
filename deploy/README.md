# OPS 雷达距离叠加

在 CarLife 全屏 OPS 车模卡片上叠加显示前后 8 颗雷达的厘米距离。

## 当前版本

- 源码：`agent/src/opsdist22/OpsOverlayAgent22.java`
- 产物：`build/ops-overlay-agent-v22.jar`（部署包内为 `deploy/ops-overlay-agent.jar`）
- 仅显示加粗彩色数字，无底色遮罩；中间 4 颗靠外、四角 4 颗纵向靠车并横向内收半个身位
- 颜色：无数据 `--` 亮蓝，≤30 红，31～60 橙，>60 绿

## 安装到车机

把 `deploy/` 下文件（`install.sh`、`boot.sh`、`run.sh`、`manifest`、`attach-loader.jar`、`ops-overlay-agent.jar`）传到车机同一目录，root 执行：

```sh
sh install.sh --start
```

安装到 `/data/ops-overlay/` 并注册 vwhub 一次性插件 `/data/vwhub/plugins/85-ops-overlay/`，车机重启后自动注入 HMI。
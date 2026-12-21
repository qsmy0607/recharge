# 网关管理第一版

适用于 release-202611211228。包内 kami-proxy.jar 包含后台页面和 API。source 目录是相对于项目根目录的变更源码。请先备份原应用和数据库，在一台测试机验证后再批量使用。

## 管理端

1. 在现有 MySQL 库执行一次 migrations/029-gateway.sql（UTF-8），预置 3 台服务器和 3 个共享网关。
2. 在 Java 应用进程环境中设置 GATEWAY_AGENT_1、GATEWAY_AGENT_2、GATEWAY_AGENT_3。每个值独立生成，可分别使用 openssl rand -hex 32。使用 Docker 时需将变量传入应用容器。不要将密钥放在网页或源码中。
3. 用包内 JAR 更新原应用并按现有方式重启，或合并源码重新构建镜像。若静态页面在 Nginx 单独托管，同步 source/src/main/resources/static/manage 下的四个文件。确认 HTTPS 和反向代理允许三台服务器 POST /api/console/gateway/agent 并透传 X-Agent-Key。其他管理接口保持原访问限制。已有控制台管理员均可操作。
4. 打开网关管理，按编号修改服务器名字及参数名，填写三个共享网关。编辑只写数据库。参数值是非敏感地址或简单字符串，以明文存储，请勿填写凭据。

## 每台 Linux 业务服务器

已按 /home/chatgpt-share-server-full/docker-compose.yml 和 bash deploy.sh 配置。脚本无须执行位。它会拉取镜像并清理孤立容器。其余两台请核对目录及 docker compose config --services 显示的服务名。

注意：已提供的目录为 root:root 0755，文件为 root:root 0644。模板 User=gateway 不能直接写入此目录，也不能保留 root 文件属主。安装前须按实际授权配置部署账号，确保目录可写、文件属主与组可保留且可使用 Docker。不要开放全局写权限。

需要 systemd、Python 3.9+、Docker Compose v2 和 Bash。将 agent.py 放在 /opt/gateway/agent.py，gateway-agent.service 放在 /etc/systemd/system/。修改服务文件中的 User 和 WorkingDirectory，使用已有的可部署项目账号和真实项目目录。账号需能执行 docker compose、bash deploy.sh 及在项目目录原子替换配置文件，注意 Docker 权限可等同于主机管理员权限。

创建仅 root 可读的 /etc/gateway-agent.env，示例中路径相对 WorkingDirectory。三台分别使用编号 1、2、3 和对应独立密钥。

```ini
CONTROL_URL=https://管理后台域名
NODE_ID=1
AGENT_KEY=替换为管理端对应的密钥
COMPOSE_PATH=docker-compose.yml
CONFIG_PATH=docker-compose.yml
SERVICE_NAME=chatgpt-share-server
ALLOWED_PARAM=CHATPROXY
```

SERVICE_NAME 是 Compose 服务名。ALLOWED_PARAM 必须与后台参数名一致，修改授权需同步本地配置并重启 Agent。若参数在 .env，改 CONFIG_PATH=.env，确保 Compose 渲染到对应服务同名环境变量。支持唯一单行字面量 KEY: value、- KEY=value 或 KEY=value，复杂引号、重复参数、变量引用等可能被拒绝。部署脚本必须使用同一配置，失败时返回非零状态，且无需交互。请先确认脚本用途、镜像更新及数据迁移行为。

```sh
chmod 600 /etc/gateway-agent.env
systemctl daemon-reload
systemctl enable --now gateway-agent
systemctl status gateway-agent
```

## 验收与恢复

约每 5 秒轮询。先单台切换，核对 Docker 配置、容器和实际业务，再勾选多台批量切换。勾选的服务器须全部在线且空闲才能提交。提交后逐台执行，手机可断网。执行期间可能因超过 30 秒未轮询暂显未连接，任务不会因此取消。未领取任务超过 60 秒、执行中任务超过 360 秒，在下次轮询时判超时。超时先检查实际状态再重试。

网关按钮的勾表示上次成功应用且与已保存值相符。未自动读取初始值或人工修改。成功只代表脚本退出码为 0，需另行确认业务。Agent 比较修改前后 docker compose config --format json，只有目标环境变量可变。脚本限时 180 秒。校验或部署失败会尝试恢复未被其他人改动的配置文件，不自动重跑脚本或回滚容器、镜像、数据库。备份位于 /var/lib/gateway-agent/backups，保留最近 20 份。如状态不确定，检查容器和文件，必要时恢复备份后手动部署。

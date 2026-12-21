# Kami Gateway V2 部署说明

仅更新 Kami。六个接口使用 HTTPS POST，服务端通过 X-Buyer-Secret 发送买家密钥。每个应用实例当前仅支持一个买家的 Kami 库存，部署前请确认存量卡和在途订单均属于该买家。请勿将密钥写进源码、前端或日志。

1. 请上游将实际服务器公网出口 IP 加入白名单。
2. 在服务器的私有环境配置中设置 KAMI_BUYER_SECRET，值为上游发放的 16 位大写字母和数字。KAMI_BASE_URL 可省略，默认 https://kami.l-kx.cn，也接受 https://kami.l-kx.cn/gateway/v2 。去掉旧版 PHP 路径。
3. 如果 Compose 的 app 服务已通过 env_file 读取该文件，无需重复添加。否则在 app.environment 中加入下列映射，单独修改 .env 不会自动将新变量传入容器。

```yaml
KAMI_BUYER_SECRET: ${KAMI_BUYER_SECRET}
KAMI_BASE_URL: ${KAMI_BASE_URL:-https://kami.l-kx.cn}
```

4. 将源码更新包覆盖到 V32 项目根目录，重新构建镜像并重新创建 app 容器。无需迁移数据库。可用以下命令检查变量是否传入，不显示值。

```sh
docker compose exec -T app sh -c 'test "${#KAMI_BUYER_SECRET}" -eq 16 && echo configured || echo missing-or-invalid'
```

5. 先使用同买家未使用的 Kami 卡做只读状态查询。403 核查出口 IP 或订单归属，422 核对买家密钥、卡密归属和欠费信息，429 降低频率。未配置有效密钥时 Kami 请求在本地拒绝，其他渠道仍可运行。

排队中订单按上游 queue.enabled 判断，从提交开始保留最长 120 分钟排队加 5 分钟核验。普通未确认订单仍按原 5 分钟规则处理。提交超时先回查原卡，不要换卡重复提交。

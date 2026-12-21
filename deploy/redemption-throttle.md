# 平台卡防试错部署

1. 在现有 MySQL 数据库执行 `migrations/019-redemption-attempts.sql`，再构建并部署应用。滚动发布期间，先确保旧实例退出流量，随后验证新的页面和 API 一起生效。外部 API 客户端需先 POST `/api/redemption/visitor`，并在后续验卡请求中按正常 Cookie 规则带上返回的 Cookie。
2. 将 `nginx/redemption-limits.conf` 安装到 Nginx 的 `http` 配置作用域，例如 `/etc/nginx/conf.d/redemption-limits.conf`。在 `recharge.gptxr.net` 的 HTTPS 反代 `location /` 放入 `nginx/redemption-location.conf` 的指令。若将文件单独保存供 `include`，应放在 `conf.d/*.conf` 自动加载范围之外。
3. 用 `sudo nginx -t && sudo systemctl reload nginx` 检查并加载。默认 `limit_req_dry_run on`，检查正常兑换流程和高峰期的 Nginx 超限日志后，将其改为 `off`，再检查并重载。验证应用端的公开端口只允许受控访问，用户的 HTTPS 请求经由配置了限流的 Nginx。Cloudflare DNS only 时使用连接的源 IP。
4. 用测试访客验证前四次无效卡密返回 `422`，第五次跨入口累计返回 `429` 和 `Retry-After: 900`。检查同一个 Cookie 在页面刷新后仍有效。分别验证正常兑换、订单进度查询和支付回调。

应用阈值在 `src/main/resources/application.yml` 的 `redemption.throttle` 下声明。部署时可用同一文件列出的 `REDEMPTION_*` 环境变量覆盖。Cookie 默认仅通过 HTTPS 发送。Nginx 的 `rate`、`burst` 和 `dry_run` 在两个片段中配置。应用自动清理过期访客及其失败记录。

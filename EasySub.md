# EasySub 订阅卡渠道

适用于 ChatGPT 订阅卡。单卡验卡使用 verifyCdk，发卡前通过 queryOrder 排除已有订单。按实际商品选择面额，系统按渠道和面额分配库存，未识别的商品名以导入面额为准。不要混入 Credits、其他服务商或不同周期的卡。

- CHANNELS_EASYSUB_ENABLED 默认 false。设为 true 并重启应用后启用。
- CHANNELS_EASYSUB_BATCH_KEY 可留空。批量巡检和注销核验使用 queryCdks，需供应商分配的批次查询密钥。留空时跳过批量巡检，无法核验注销。
- CHANNELS_EASYSUB_SITE_KEY 仅专属兑换站填写，默认站留空。

使用 https://api.easysub.site/api/v1/sub ，无需数据库变更。重新构建时需包含 pom.xml 中的 zstd-jni 依赖。

后台添加上游卡时选择 EasySub，核对平台卡生成数量。验卡失败、卡密已锁定或已有订单时不自动发卡。库存巡检每批最多 100 张，只读查询。

完整 ChatGPT Session 会发送至 EasySub 预检，请确保用户知情并同意。预检后的提交内容加密存入待提交订单，受理后由加密查询凭证替换。提交结果不确定时只按卡密查询。失败、账号或订单号不一致、超过 300 秒无法确认时转人工核验。核验前勿重发或换卡。切换查询密钥或关闭渠道前先完成在途订单和锁定流程。

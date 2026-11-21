package cn.lkx.kami.shop;
import cn.lkx.kami.support.CryptoService;
import org.springframework.stereotype.Component;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
@Component
public class ShopReceiptMailer {
 private final JdbcTemplate db;private final CryptoService crypto;private final JavaMailSender sender;private final String from;
 @Value("${kami.payment-public-base:https://recharge.gptxr.net}") private String publicBase;
 public ShopReceiptMailer(JdbcTemplate db,CryptoService crypto,JavaMailSender sender,@Value("${spring.mail.username:}")String from){this.db=db;this.crypto=crypto;this.sender=sender;this.from=from;}
 @Scheduled(fixedDelay=30000) public void tick(){
  if(from.isBlank())return;
  var rows=db.queryForList("SELECT m.order_no,m.email_enc,m.attempts,o.price_cents,p.name,c.card_enc FROM shop_receipt_mail m JOIN shop_orders o ON o.order_no=m.order_no JOIN shop_products p ON p.id=o.product_id JOIN platform_cards c ON c.id=o.platform_card_id WHERE o.state='READY' AND m.state IN ('WAITING','RETRY','SENDING') AND m.next_attempt<=CURRENT_TIMESTAMP AND m.attempts<5 LIMIT 10");
  for(var row:rows){String no=(String)row.get("order_no");
   int claimed=db.update("UPDATE shop_receipt_mail SET state='SENDING',attempts=attempts+1,next_attempt=DATE_ADD(CURRENT_TIMESTAMP,INTERVAL 10 MINUTE) WHERE order_no=? AND next_attempt<=CURRENT_TIMESTAMP AND attempts<5 AND state IN ('WAITING','RETRY','SENDING')",no);
   if(claimed!=1)continue;
   try{
    String product=String.valueOf(row.get("name"));
    String amount=java.math.BigDecimal.valueOf(((Number)row.get("price_cents")).longValue(),2).toPlainString();
    String code=crypto.decrypt((byte[])row.get("card_enc"));
    String base=publicBase;
    try{var uri=java.net.URI.create(base);if(!"https".equals(uri.getScheme())||uri.getHost()==null||uri.getUserInfo()!=null)throw new IllegalArgumentException();}catch(Exception invalid){base="https://recharge.gptxr.net";}
    var message=sender.createMimeMessage();
    var helper=new MimeMessageHelper(message,true,"UTF-8");
    helper.setFrom(from,"自助充值");helper.setTo(crypto.decrypt((byte[])row.get("email_enc")));
    helper.setSubject("购买成功｜您的平台卡密已送达 · "+product.replaceAll("[\\r\\n]"," "));
    helper.setText("购买成功，您的平台卡密已准备好。\n订单号："+no+"\n套餐："+product+"\n实付金额：¥"+amount+"\n平台卡密："+code+"\n\n请前往 "+base+" 验证卡密、填写 Session 并核对账号，确认后完成充值。\n本邮件仅确认购买与发卡成功，不代表账号充值已完成。请勿将卡密分享给他人。",receiptHtml(no,product,amount,code,base));
    sender.send(message);db.update("UPDATE shop_receipt_mail SET state='SENT',sent_at=CURRENT_TIMESTAMP WHERE order_no=?",no);}
   catch(Exception failure){db.update("UPDATE shop_receipt_mail SET state='RETRY' WHERE order_no=?",no);}
  }
 }
 private static String escape(String value){return value==null?"":value.replace("&","&amp;").replace("<","&lt;").replace(">","&gt;").replace("\"","&quot;").replace("'","&#39;");}
 static String receiptHtml(String no,String product,String amount,String code,String url){
  return """
<!doctype html><html lang="zh-CN"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"></head>
<body style="margin:0;padding:32px 12px;background:#f2f4fb;font-family:Arial,'Microsoft YaHei',sans-serif;color:#22304a">
<table role="presentation" width="100%%" cellspacing="0" cellpadding="0"><tr><td align="center">
<table role="presentation" width="600" cellspacing="0" cellpadding="0" style="width:100%%;max-width:600px;background:white;border:1px solid #e3e7f2;border-radius:20px;overflow:hidden">
<tr><td style="padding:28px 32px;border-bottom:1px solid #eef0f7"><span style="background:#6659ed;color:white;padding:8px 12px;border-radius:9px;font-size:20px;font-weight:bold">AI</span><span style="margin-left:12px;font-size:16px;font-weight:bold">自助充值</span></td></tr>
<tr><td style="padding:32px"><span style="font-size:12px;color:#118768;background:#e9f8f1;padding:6px 10px;border-radius:6px">付款已确认 · 卡密已发放</span>
<h1 style="font-size:26px;margin:22px 0 10px">您的平台卡密已送达</h1><p style="font-size:14px;color:#63718b;line-height:1.8;margin:0 0 24px">感谢您的购买。请保存以下卡密，并前往充值页完成兑换。</p>
<table role="presentation" width="100%%" style="font-size:14px;border-collapse:collapse"><tr><td style="padding:12px 0;color:#71809a">购买套餐</td><td align="right" style="padding:12px 0;font-weight:bold">%s</td></tr><tr><td style="padding:12px 0;color:#71809a;border-top:1px solid #edf0f7">实付金额</td><td align="right" style="padding:12px 0;border-top:1px solid #edf0f7;font-size:21px;font-weight:bold;color:#6556dd">¥%s</td></tr></table>
<div style="background:#f4f3ff;border:1px solid #dfdcfb;border-radius:12px;padding:20px;margin:22px 0"><p style="margin:0 0 10px;font-size:12px;color:#6a608f">您的平台卡密</p><div style="font-family:monospace;font-size:19px;letter-spacing:1px;color:#4031a0;word-break:break-all;font-weight:bold">%s</div><p style="margin:12px 0 0;font-size:12px;color:#7b7395">长按或选中卡密即可复制，请勿分享给他人。</p></div>
<p style="font-size:13px;line-height:1.9;color:#5a6983">1. 打开充值页，输入平台卡密并验证。<br>2. 填写完整 Session，核对充值账号。<br>3. 确认兑换，等待页面显示充值结果。</p>
<p style="margin:26px 0"><a href="%s" style="display:inline-block;background:#6558ed;padding:14px 25px;border-radius:10px;color:white;text-decoration:none;font-size:14px;font-weight:bold">前往充值 →</a></p>
<p style="font-size:11px;color:#8290a5;line-height:1.8;word-break:break-all;margin-bottom:0">订单号：%s<br>本邮件确认购买与发卡成功，账号充值状态请以充值页面为准。<br>如按钮无法打开，请访问：%s</p></td></tr>
<tr><td style="padding:18px 32px;background:#fafbfe;font-size:11px;color:#929db0;text-align:center">系统自动发送，请妥善保管订单信息与卡密。</td></tr></table></td></tr></table></body></html>
""".formatted(escape(product),escape(amount),escape(code),escape(url),escape(no),escape(url));
 }
}

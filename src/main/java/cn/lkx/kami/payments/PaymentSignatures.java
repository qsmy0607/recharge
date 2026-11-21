package cn.lkx.kami.payments;

import cn.lkx.kami.support.BizException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Map;
import java.util.StringJoiner;
import java.util.TreeMap;

public final class PaymentSignatures {
    private PaymentSignatures() {}

    public static String sign(Map<String, String> input, String key) {
        try {
            TreeMap<String, String> sorted = new TreeMap<>(input);
            StringJoiner text = new StringJoiner("&");
            sorted.forEach((k, v) -> {
                if (!k.equals("sign") && !k.equals("sign_type") && v != null && !v.isEmpty()) {
                    text.add(k + "=" + v);
                }
            });
            byte[] raw = (text.toString() + key).getBytes(StandardCharsets.UTF_8);
            byte[] hash = MessageDigest.getInstance("MD5").digest(raw);
            StringBuilder sb = new StringBuilder(32);
            for (byte b : hash) {
                sb.append(String.format("%02x", b & 0xff));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException("支付签名计算失败");
        }
    }

    public static boolean verify(Map<String, String> input, String key) {
        String type = input.get("sign_type");
        String signature = input.get("sign");
        if (type != null && !type.isBlank() && !type.equals("MD5")) return false;
        if (signature == null || !signature.matches("[0-9a-f]{32}")) return false;
        String expected = sign(input, key);
        return MessageDigest.isEqual(
                signature.getBytes(StandardCharsets.US_ASCII),
                expected.getBytes(StandardCharsets.US_ASCII));
    }

    public static int cents(String amount) {
        if (amount == null || !amount.matches("[0-9]{1,6}(\\.[0-9]{1,2})?")) {
            throw new BizException(422, "金额格式不正确，最多两位小数");
        }
        try {
            int value = new BigDecimal(amount).movePointRight(2).intValueExact();
            if (value < 1 || value > 10_000_000) throw new ArithmeticException();
            return value;
        } catch (Exception e) {
            throw new BizException(422, "金额必须在0.01至100000元之间");
        }
    }

    public static String money(int cents) {
        return BigDecimal.valueOf(cents, 2).toPlainString();
    }
}

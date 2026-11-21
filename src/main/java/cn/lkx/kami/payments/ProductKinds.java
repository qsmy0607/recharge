package cn.lkx.kami.payments;

import cn.lkx.kami.support.BizException;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class ProductKinds {
    // 价格由环境变量提供，启动时读取；缺失则价格为0表示未配置
    public static final List<Kind> ALL = List.of(
        new Kind("plus20",  "20美金 Plus",  envCents("PRICE_PLUS20_CENTS"),  "plus"),
        new Kind("pro100",  "100美金 Pro",  envCents("PRICE_PRO100_CENTS"),  "pro"),
        new Kind("pro200",  "200美金 Pro",  envCents("PRICE_PRO200_CENTS"),  "pro"),
        new Kind("pro500",  "500美金 Pro",  envCents("PRICE_PRO500_CENTS"),  "pro")
    );

    private static int envCents(String name) {
        String v = System.getenv(name);
        if (v == null || v.isBlank()) return 0;
        try { return Integer.parseInt(v.trim()); } catch (Exception e) { return 0; }
    }

    public static boolean known(String id) {
        return ALL.stream().anyMatch(k -> k.id().equals(id));
    }

    public static Kind require(String id) {
        return ALL.stream().filter(k -> k.id().equals(id)).findFirst()
                .orElseThrow(() -> new BizException(422, "请选择正确的充值套餐"));
    }

    public static boolean matchesPlan(String sku, String product) {
        String expected = known(sku) ? require(sku).plan() : sku;
        String normalized = Objects.toString(product, "").toLowerCase(Locale.ROOT);
        if (!normalized.matches(".*(?<![a-z])" + Pattern.quote(expected.toLowerCase(Locale.ROOT)) + "(?![a-z]).*")) return false;
        if ("plus".equals(expected) && normalized.matches(".*(?<![a-z])pro(?![a-z]).*")) return false;
        if (!known(sku) || !sku.startsWith("pro")) return true;
        Matcher amount = Pattern.compile("(?<![0-9])(100|200|500)(?![0-9])").matcher(normalized);
        return !amount.find() || sku.substring(3).equals(amount.group(1));
    }

    private ProductKinds() {}

    public record Kind(String id, String name, int cents, String plan) {}
}

package cn.lkx.kami.support;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 商品名标准化显示。把上游返回的原始套餐名映射为面向用户的统一名称。
 */
public final class ProductNames {
    private ProductNames() {}

    private static boolean isCharlesPro100(String provider,String plan) {
        return "charles".equalsIgnoreCase(provider) && plan!=null && "pro5".equalsIgnoreCase(plan.strip());
    }

    public static void checkDenomination(String provider,String plan,Integer usd) {
        if (isCharlesPro100(provider,plan) && !Integer.valueOf(100).equals(usd))
            throw new BizException(409,"上游套餐对应 100 美元，请核对库存面额");
    }

    public static String display(String provider, String value) {
        if (value == null) return null;
        if (isCharlesPro100(provider,value)) return "GPT Pro100美元(10X)";
        String alias = value.replaceAll("[\\s\\p{Z}]+", "").toUpperCase(Locale.ROOT);
        if ("kami".equals(provider)) {
            if (alias.equals("非区20X") || alias.equals("20X")) return "GPT Pro200美元(20X)";
            if (alias.equals("非区5X") || alias.equals("5X")) return "GPT Pro100美元(10X)";
        }
        String lower = value.toLowerCase(Locale.ROOT);
        boolean plus = lower.matches(".*(?<![a-z])plus(?![a-z]).*");
        boolean pro = lower.matches(".*(?<![a-z])pro(?![a-z]).*");
        if (plus && !pro) return "GPT Plus";
        if (pro && !plus) {
            Matcher amount = Pattern.compile("(?<![0-9])(100|200|500)(?![0-9])").matcher(lower);
            if (amount.find()) {
                String dollars = amount.group(1);
                if (amount.find() && !dollars.equals(amount.group(1))) return value;
                return "GPT Pro" + dollars + "美元" + ("500".equals(dollars) ? "" : "(" + Integer.parseInt(dollars) / 10 + "X)");
            }
        }
        return value;
    }
}

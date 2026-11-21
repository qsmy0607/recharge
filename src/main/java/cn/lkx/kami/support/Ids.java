package cn.lkx.kami.support;

import java.security.SecureRandom;
import java.util.HexFormat;

public final class Ids {
    private static final SecureRandom RANDOM = new SecureRandom();

    private Ids() {
    }

    /** 128位安全随机能力凭据，32个十六进制字符适配现有数据库字段。 */
    public static String newOrderNo() {
        byte[] bytes = new byte[16];
        RANDOM.nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }
}

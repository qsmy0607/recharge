package cn.lkx.kami.provider;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ChannelOrderStatusTest {
    @Test void kamiUnknownNeverBecomesSuccess() {
        assertEquals(ChannelOrderStatus.SUBMIT_UNKNOWN, ChannelOrderStatus.fromKami("unexpected"));
    }
    @Test void xiaoxinMapsTerminalStates() {
        assertEquals(ChannelOrderStatus.SUCCESS, ChannelOrderStatus.fromXiaoxin("COMPLETED"));
        assertEquals(ChannelOrderStatus.FAILED, ChannelOrderStatus.fromXiaoxin("CARD_RETURNED"));
    }
    @Test void charlesMapsPaying() {
        assertEquals(ChannelOrderStatus.PROCESSING, ChannelOrderStatus.fromCharles("paying"));
    }
}

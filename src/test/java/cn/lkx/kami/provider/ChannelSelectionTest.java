package cn.lkx.kami.provider;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ChannelSelectionTest {
    @Test void blankDefaultsToKami() {
        assertEquals(Channel.KAMI, ChannelSelection.parse(null));
        assertEquals(Channel.KAMI, ChannelSelection.parse(" "));
    }

    @Test void namesAreCaseInsensitive() {
        assertEquals(Channel.XIAOXIN, ChannelSelection.parse("xiaoxin"));
        assertEquals(Channel.CHARLES, ChannelSelection.parse(" CHARLES "));
        assertEquals(Channel.LIULI, ChannelSelection.parse("liuli"));
    }

    @Test void unknownChannelIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> ChannelSelection.parse("other"));
    }
}

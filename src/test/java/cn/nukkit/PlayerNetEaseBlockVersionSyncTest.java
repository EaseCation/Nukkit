package cn.nukkit;

import cn.nukkit.level.GlobalBlockPaletteInterface.StaticVersion;
import cn.nukkit.level.Level;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

class PlayerNetEaseBlockVersionSyncTest {

    @Test
    void setIsNetEaseClientRecomputesBlockVersionAndRefreshesLevelRegistration() {
        Level level = mock(Level.class);
        List<String> events = new ArrayList<>();
        ProbePlayer player = mock(ProbePlayer.class, CALLS_REAL_METHODS);
        player.configure(level, 860, false, StaticVersion.fromProtocol(860, false));
        assertEquals(StaticVersion.V1_21_111, player.getBlockVersion());

        doAnswer(inv -> {
            events.add("remove:" + player.getBlockVersion());
            return null;
        }).when(level).onPlayerRemove(player);
        doAnswer(inv -> {
            events.add("add:" + player.getBlockVersion());
            return null;
        }).when(level).onPlayerAdd(player);

        // 模拟登录后期账号信息回填将玩家标记为中国版客户端。
        player.setIsNetEaseClient(true);

        assertTrue(player.isNetEaseClient());
        assertEquals(StaticVersion.V1_21_111_NETEASE, player.getBlockVersion());
        InOrder order = inOrder(level);
        order.verify(level).onPlayerRemove(player);
        order.verify(level).onPlayerAdd(player);
        assertEquals(List.of("remove:V1_21_111", "add:V1_21_111_NETEASE"), events);
    }

    @Test
    void setIsNetEaseClientNoOpWhenFlagUnchanged() {
        Level level = mock(Level.class);
        ProbePlayer player = mock(ProbePlayer.class, CALLS_REAL_METHODS);
        player.configure(level, 860, true, StaticVersion.V1_21_111_NETEASE);

        player.setIsNetEaseClient(true);

        assertEquals(StaticVersion.V1_21_111_NETEASE, player.getBlockVersion());
        verify(level, never()).onPlayerRemove(player);
        verify(level, never()).onPlayerAdd(player);
    }

    private static class ProbePlayer extends Player {
        private ProbePlayer() {
            super(null, 0L, InetSocketAddress.createUnresolved("localhost", 0));
        }

        private void configure(Level level, int protocol, boolean netEase, StaticVersion initialVersion) {
            this.level = level;
            this.protocol = protocol;
            this.isNetEaseClient = netEase;
            this.blockVersion = initialVersion;
            this.closed = false;
        }
    }
}

package cn.nukkit;

import cn.nukkit.entity.data.EntityData;
import cn.nukkit.entity.data.EntityMetadata;
import cn.nukkit.event.player.PlayerItemHeldEvent;
import cn.nukkit.inventory.ItemUseHand;
import cn.nukkit.inventory.PlayerInventory;
import cn.nukkit.item.Item;
import cn.nukkit.item.ItemAppleGold;
import cn.nukkit.network.protocol.MobEquipmentPacket;
import cn.nukkit.network.protocol.types.ContainerIds;
import cn.nukkit.plugin.PluginManager;
import cn.nukkit.level.Level;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class MainHandEquipmentEchoTest {
    private static final int SELECTED_SLOT = 7;
    private static final int OTHER_SLOT = 6;
    private static final int USE_START_TICK = 100;

    @Test
    void legacySameSlotEchoKeepsEatingAndDispatchesHeldEvent() {
        Fixture fixture = new Fixture(false);
        fixture.receive(SELECTED_SLOT, new ItemAppleGold(0, 2));

        assertTrue(fixture.player.isUsingItem());
        assertEquals(USE_START_TICK, fixture.player.startAction);
        verify(fixture.plugins).callEvent(isA(PlayerItemHeldEvent.class));
    }

    @Test
    void legacyChangingSlotInterruptsEating() {
        Fixture fixture = new Fixture(false);
        fixture.receive(OTHER_SLOT, new ItemAppleGold(0, 2));

        assertFalse(fixture.player.isUsingItem());
        assertEquals(OTHER_SLOT, fixture.inventory.getHeldItemIndex());
    }

    @Test
    void legacyMismatchedItemIsRejectedBeforeTheHeldEvent() {
        Fixture fixture = new Fixture(false);
        fixture.receive(SELECTED_SLOT, new Item(Item.STICK));

        assertTrue(fixture.player.isUsingItem());
        assertEquals(SELECTED_SLOT, fixture.inventory.getHeldItemIndex());
        verify(fixture.plugins, never()).callEvent(isA(PlayerItemHeldEvent.class));
    }

    @Test
    void legacyHeldEventReplacingTheStackInterruptsEating() {
        Fixture fixture = new Fixture(false);
        doAnswer(call -> {
            if (call.getArgument(0) instanceof PlayerItemHeldEvent) {
                fixture.inventory.slots.put(SELECTED_SLOT, new ItemAppleGold(0, 1));
            }
            return null;
        }).when(fixture.plugins).callEvent(any());
        fixture.receive(SELECTED_SLOT, new ItemAppleGold(0, 2));

        assertFalse(fixture.player.isUsingItem());
        assertEquals(1, fixture.inventory.getItem(SELECTED_SLOT).getCount());
    }

    @Test
    void legacyCancelledEquipmentDoesNotPreserveEating() {
        Fixture fixture = new Fixture(false);
        doAnswer(call -> {
            if (call.getArgument(0) instanceof PlayerItemHeldEvent event) {
                event.setCancelled();
            }
            return null;
        }).when(fixture.plugins).callEvent(any());
        fixture.receive(SELECTED_SLOT, new ItemAppleGold(0, 2));

        assertFalse(fixture.player.isUsingItem());
    }

    @Test
    void mainThreadInputKeepsItsExistingSameSlotFastPath() {
        Fixture fixture = new Fixture(true);
        fixture.receive(SELECTED_SLOT, new ItemAppleGold(0, 2));

        assertTrue(fixture.player.isUsingItem());
        assertEquals(USE_START_TICK, fixture.player.startAction);
        verify(fixture.plugins, never()).callEvent(isA(PlayerItemHeldEvent.class));
    }

    private static final class Fixture {
        private final PluginManager plugins = mock(PluginManager.class);
        private final PlayerProbe player = mock(PlayerProbe.class, CALLS_REAL_METHODS);
        private final PlayerInventory inventory = spy(new PlayerInventory(player));

        private Fixture(boolean mainThreadInput) {
            Server server = mock(Server.class);
            Level level = mock(Level.class);
            when(server.getPluginManager()).thenReturn(plugins);
            when(level.getServer()).thenReturn(server);
            player.configure(server, level, inventory);
            doReturn(mainThreadInput).when(player).isMainThreadInputEnabled();
            doReturn(false).when(player).isServerAuthoritativeInventoryEnabled();
            doReturn(false).when(player).isOffhandItemInteraction();
            doReturn(ItemUseHand.MAIN_HAND).when(player).getUsingItemHand();
            doReturn(true).when(player).isAlive();
            doReturn(Map.of()).when(player).getViewers();
            doReturn(inventory).when(player).getWindowById(ContainerIds.INVENTORY);
            doReturn(ContainerIds.INVENTORY).when(player).getWindowId(inventory);
            doReturn(true).when(player).dataPacket(any());
            doNothing().when(inventory).sendContents(any(Player[].class));
            inventory.slots.put(SELECTED_SLOT, new ItemAppleGold(0, 2));
            inventory.slots.put(OTHER_SLOT, new ItemAppleGold(0, 2));
            inventory.setHeldItemIndex(SELECTED_SLOT, false);
            player.setDataFlag(Player.DATA_FLAG_ACTION, true, false);
        }

        private void receive(int slot, Item item) {
            MobEquipmentPacket packet = new MobEquipmentPacket();
            packet.windowId = ContainerIds.INVENTORY;
            packet.hotbarSlot = slot;
            packet.item = item;
            player.handleDataPacket(packet);
        }
    }

    private static class PlayerProbe extends Player {
        private EntityMetadata metadata;

        private PlayerProbe() {
            super(null, 0L, new InetSocketAddress("127.0.0.1", 0));
        }

        void configure(Server server, Level level, PlayerInventory inventory) {
            this.server = server;
            this.level = level;
            this.inventory = inventory;
            this.metadata = new EntityMetadata().putLong(DATA_FLAGS, 0);
            this.connected = true;
            this.spawned = true;
            this.startAction = USE_START_TICK;
        }

        @Override
        public EntityMetadata getDataProperties() {
            return this.metadata;
        }

        @Override
        public boolean setDataProperty(EntityData data, boolean send) {
            this.metadata.put(data);
            return true;
        }
    }
}

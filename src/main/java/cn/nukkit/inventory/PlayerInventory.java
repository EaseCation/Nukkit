package cn.nukkit.inventory;

import cn.nukkit.Player;
import cn.nukkit.entity.EntityHuman;
import cn.nukkit.entity.EntityHumanType;
import cn.nukkit.event.player.PlayerItemHeldEvent;
import cn.nukkit.item.Item;
import cn.nukkit.item.Items;
import cn.nukkit.network.protocol.*;
import cn.nukkit.network.protocol.types.ContainerIds;

import javax.annotation.Nullable;
import java.util.Collection;

/**
 * author: MagicDroidX
 * Nukkit Project
 */
public class PlayerInventory extends BaseInventory {

    protected int itemInHandIndex = 0;

    public PlayerInventory(EntityHumanType player) {
        super(player, InventoryType.PLAYER);
    }

    /**
     * Called when a client equips a hotbar inventorySlot. This method should not be used by plugins.
     * This method will call PlayerItemHeldEvent.
     *
     * @param slot hotbar slot Number of the hotbar slot to equip.
     * @return boolean if the equipment change was successful, false if not.
     */
    public boolean equipItem(int slot) {
        if (!isHotbarSlot(slot)) {
            this.sendContents((Player) this.getHolder());
            return false;
        }

        if (this.getHolder() instanceof Player) {
            Player player = (Player) this.getHolder();
            boolean inputMode = player.isMainThreadInputEnabled();
            int previousSlot = this.getHeldItemIndex();
            long movementEpoch = inputMode ? player.getMovementEpoch() : 0;
            if (inputMode && previousSlot == slot) {
                return true;
            }
            PlayerItemHeldEvent ev = new PlayerItemHeldEvent(player, this.getItem(slot), slot);
            this.getHolder().getLevel().getServer().getPluginManager().callEvent(ev);

            if (ev.isCancelled()) {
                this.sendContents(this.getViewers());
                return false;
            }
            // 事件可以关闭、传送或再次选槽，不能在返回后覆盖新的玩家状态。
            if (inputMode && (!player.isOnline() || !player.isAlive()
                    || player.getMovementEpoch() != movementEpoch || this.getHeldItemIndex() != previousSlot)) {
                return false;
            }

            if (player.fishing != null) {
                if (!(this.getItem(slot).equals(player.fishing.rod))) {
                    player.stopFishing(false);
                }
            }
            // 对齐 JE：只有实际换槽才结束主手使用，同槽装备回声不重置蓄力。
            if (inputMode && player.getUsingItemHand() == ItemUseHand.MAIN_HAND) {
                player.setUsingItem(false);
            }
        }

        this.setHeldItemIndex(slot, false);
        return true;
    }

    public boolean isHotbarSlot(int slot) {
        return slot >= 0 && slot < this.getHotbarSize();
    }

    public int getHeldItemIndex() {
        return this.itemInHandIndex;
    }

    public void setHeldItemIndex(int index) {
        setHeldItemIndex(index, true);
    }

    public void setHeldItemIndex(int index, boolean send) {
        if (isHotbarSlot(index) && index != this.itemInHandIndex && getHolder() instanceof Player player) {
            player.cancelConsumption();
        }
        if (getHolder() instanceof Player player && player.isServerAuthoritativeInventoryEnabled()) {
            setHeldItemIndexAuthoritative(index, send);
            return;
        }
        if (isHotbarSlot(index)) {
            this.itemInHandIndex = index;

            if (this.getHolder() instanceof Player player && send) {
//                this.sendHeldItem(player);
                PlayerHotbarPacket packet = new PlayerHotbarPacket();
                packet.selectedHotbarSlot = index;
                packet.windowId = ContainerIds.INVENTORY;
                packet.selectHotbarSlot = true;
                player.dataPacket(packet);
            }

            this.sendHeldItem(this.getHolder().getViewers().values());
        }
    }

    private void setHeldItemIndexAuthoritative(int index, boolean send) {
        if (isHotbarSlot(index)) {
            this.itemInHandIndex = index;

            if (send && this.getHolder() instanceof Player player) {
                InventoryListener listener = player.getInventoryListener();
                if (listener != null) {
                    listener.syncSelectedHotbarSlot();
                }
            }

            this.sendHeldItem(this.getHolder().getViewers().values());
        }
    }

    public Item getItemInHand() {
        Player offhandPlayer = this.getOffhandInteractionPlayer();
        if (offhandPlayer != null) {
            return offhandPlayer.getOffhandInventory().getItem();
        }
        Item item = this.getItem(this.getHeldItemIndex());
        if (item != null) {
            return item;
        }
        return Items.air();
    }

    public boolean setItemInHand(Item item) {
        Player offhandPlayer = this.getOffhandInteractionPlayer();
        if (offhandPlayer != null) {
            return offhandPlayer.getOffhandInventory().setItem(0, item);
        }
        return this.setItem(this.getHeldItemIndex(), item);
    }

    /**
     * 仅供已确认预测快照一致的方块消耗使用，默认写回和其他库存操作不受影响。
     */
    public boolean setItemInHand(Item item, @Nullable Player predictedConsumer) {
        if (predictedConsumer == null) return this.setItemInHand(item);
        Player offhandPlayer = this.getOffhandInteractionPlayer();
        if (offhandPlayer != null) {
            return offhandPlayer.getOffhandInventory().setItem(0, item, true, null, predictedConsumer);
        }
        return this.setItem(this.getHeldItemIndex(), item, true, null, predictedConsumer);
    }

    /** 在协议动作取得服务端物品时捕获，不能在网络解码时提前冻结库存。 */
    public InventorySlotReference captureHeldItem() {
        Player offhandPlayer = this.getOffhandInteractionPlayer();
        return offhandPlayer == null
                ? new InventorySlotReference(this, this.getHeldItemIndex())
                : new InventorySlotReference(offhandPlayer.getOffhandInventory(), 0);
    }

    boolean isHeldItemSource(BaseInventory inventory, int slot) {
        Player offhandPlayer = this.getOffhandInteractionPlayer();
        return offhandPlayer == null
                ? inventory == this && slot == this.getHeldItemIndex()
                : inventory == offhandPlayer.getOffhandInventory() && slot == 0;
    }

    public void sendHeldItem(Player... players) {
        sendHeldItem(false, players);
    }

    public void sendHeldItem(boolean forceEquip, Player... players) {
        Player offhandPlayer = this.getOffhandInteractionPlayer();
        if (offhandPlayer != null) {
            offhandPlayer.getOffhandInventory().sendContents(players);
            return;
        }
        Item item = this.getItemInHand();
        long entityId = this.getHolder().getId();

        for (Player player : players) {
            if (player == this.getHolder()) {
                if (player.isServerAuthoritativeInventoryEnabled()) {
                    continue;
                }

                this.sendSlot(this.getHeldItemIndex(), player);

                if (forceEquip) {
                    MobEquipmentPacket pk0 = new MobEquipmentPacket();
                    pk0.item = item;
                    pk0.inventorySlot = pk0.hotbarSlot = this.getHeldItemIndex();
                    pk0.eid = entityId;
                    player.dataPacket(pk0);
                }

                continue;
            }

            MobEquipmentPacket pk = new MobEquipmentPacket();
            pk.item = item;
            pk.inventorySlot = pk.hotbarSlot = this.getHeldItemIndex();
            pk.eid = entityId;
            player.dataPacket(pk);
        }
    }

    public void sendHeldItem(Collection<Player> players) {
        this.sendHeldItem(players.toArray(new Player[0]));
    }

    @Override
    public void onSlotChange(int index, Item before, Item after, boolean send) {
        if (index == getHeldItemIndex() && getHolder() instanceof Player player) {
            player.cancelConsumption();
        }
        if (getHolder() instanceof Player player && player.isServerAuthoritativeInventoryEnabled()) {
            onAuthoritativeSlotChange(index, before, after, send);
            return;
        }
        EntityHuman holder = this.getHolder();
        if (holder instanceof Player player) {
            if (after != null && index == getHeldItemIndex()) {
                player.setButtonText(after.getInteractText(player));
            }

            if (!player.spawned) {
                return;
            }
        }

        super.onSlotChange(index, before, after, send);
    }

    private void onAuthoritativeSlotChange(int index, Item before, Item after, boolean send) {
        notifyAuthoritativeSlotChange(index);

        EntityHuman holder = this.getHolder();
        if (holder instanceof Player player) {
            if (after != null && index == getHeldItemIndex()) {
                player.setButtonText(after.getInteractText(player));
            }

            if (!player.spawned) {
                return;
            }
        }

        broadcastAuthoritativeHeldItemChange(index, before);

        if (send) {
            sendSlotToLegacyViewers(index);
        }
    }

    private void broadcastAuthoritativeHeldItemChange(int index, Item before) {
        if (index != getHeldItemIndex()) {
            return;
        }
        Item item = getItem(index);
        if (item.equalsExact(before)) {
            return;
        }
        EntityHuman holder = getHolder();
        for (Player viewer : holder.getViewers().values()) {
            if (viewer == holder) {
                continue;
            }
            MobEquipmentPacket packet = new MobEquipmentPacket();
            packet.eid = holder.getId();
            packet.item = item;
            packet.inventorySlot = packet.hotbarSlot = index;
            packet.windowId = ContainerIds.INVENTORY;
            viewer.dataPacket(packet);
        }
    }

    public int getHotbarSize() {
        return 9;
    }

    @Override
    public void clearAll() {
        int limit = this.getSize();
        for (int index = 0; index < limit; ++index) {
            this.clear(index);
        }

        getHolder().getArmorInventory().clearAll();
        getHolder().getOffhandInventory().clearAll();
    }

    @Override
    public void sendContents(Player[] players) {
        Player offhandPlayer = this.getOffhandInteractionPlayer();
        if (offhandPlayer != null) {
            offhandPlayer.getOffhandInventory().sendContents(players);
            return;
        }
        Item[] slots = new Item[this.getSize()];
        for (int i = 0; i < this.getSize(); ++i) {
            slots[i] = this.getItem(i);
        }

        for (Player player : players) {
            if (sendAuthoritativeContents(player)) {
                continue;
            }
            int id = player.getWindowId(this);
            if (id == ContainerIds.NONE || !player.spawned) {
                if (this.getHolder() != player) this.close(player);
                continue;
            }
            InventoryContentPacket pk = new InventoryContentPacket();
            pk.slots = slots;
            pk.inventoryId = id;
            player.dataPacket(pk);
        }
    }

    @Override
    public void sendSlot(int index, Player... players) {
        Item item = this.getItem(index);

        for (Player player : players) {
            if (sendAuthoritativeSlot(index, player)) {
                continue;
            }
            if (player == this.getHolder()) {
                InventorySlotPacket pk = new InventorySlotPacket();
                pk.slot = index;
                pk.item = item;
                pk.inventoryId = ContainerIds.INVENTORY;
                player.dataPacket(pk);
            } else {
                int id = player.getWindowId(this);
                if (id == ContainerIds.NONE) {
                    this.close(player);
                    continue;
                }
                InventorySlotPacket pk = new InventorySlotPacket();
                pk.slot = index;
                pk.item = item;
                pk.inventoryId = id;
                player.dataPacket(pk);
            }
        }
    }

    public void sendCreativeContents() {
        if (!(this.getHolder() instanceof Player)) {
            return;
        }
        Player p = (Player) this.getHolder();

        InventoryContentPacket pk = new InventoryContentPacket();
        pk.inventoryId = ContainerIds.CREATIVE;
        pk.slots = p.getCreativeItems().toArray(new Item[0]);
        p.dataPacket(pk);
    }

    @Override
    public EntityHuman getHolder() {
        return (EntityHuman) super.getHolder();
    }

    @Override
    public DataPacket createContainerOpenPacket(Player player, int windowId) {
        ContainerOpenPacket pk = new ContainerOpenPacket();
        pk.windowId = windowId;
        pk.type = this.getType().getNetworkType();
        pk.x = player.getFloorX();
        pk.y = player.getFloorY();
        pk.z = player.getFloorZ();
        return pk;
    }

    @Override
    public void onOpen(Player who) {
        super.onOpen(who);
        if (who.isServerAuthoritativeInventoryEnabled()) {
            return;
        }
        int windowId = who.getWindowId(this);
        who.setLastOpenedWindowId(windowId);
        who.dataPacket(createContainerOpenPacket(who, windowId));
    }

    @Override
    public void onClose(Player who) {
        if (!who.isServerAuthoritativeInventoryEnabled() && who.getClosingWindowId() != Integer.MAX_VALUE) {
            int windowId = who.getWindowId(this);
            if (windowId != ContainerIds.NONE) {
                ContainerClosePacket pk = new ContainerClosePacket();
                pk.windowId = windowId;
                pk.wasServerInitiated = who.getClosingWindowId() != pk.windowId;
                who.resetClosingWindowId(windowId);
                who.dataPacket(pk);
            }
        }

        // player can never stop viewing their own inventory
        if (who != holder) {
            super.onClose(who);
        }
    }

    public void addItemOrDrop(Item... slots) {
        for (Item drop : addItem(slots)) {
            EntityHuman holder = getHolder();
            holder.level.dropItem(holder, drop);
        }
    }

    private Player getOffhandInteractionPlayer() {
        if (this.getHolder() instanceof Player player && player.isOffhandItemInteraction()) {
            return player;
        }
        return null;
    }
}

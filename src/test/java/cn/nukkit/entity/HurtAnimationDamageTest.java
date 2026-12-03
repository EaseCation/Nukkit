package cn.nukkit.entity;

import cn.nukkit.Player;
import cn.nukkit.Server;
import cn.nukkit.event.entity.EntityDamageEvent;
import cn.nukkit.event.entity.EntityDamageEvent.DamageCause;
import cn.nukkit.level.GameRules;
import cn.nukkit.level.Level;
import cn.nukkit.network.protocol.EntityEventPacket;
import cn.nukkit.plugin.PluginManager;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

class HurtAnimationDamageTest {
    @Test
    void followupsApplyDamageWithoutRepeatingHurtAndStillShowDeath() throws ReflectiveOperationException {
        var packets = new ArrayList<Integer>();
        try (MockedStatic<Server> servers = mockStatic(Server.class, CALLS_REAL_METHODS)) {
            EntityLiving target = target(servers, packets);

            assertTrue(target.attack(new EntityDamageEvent(target, DamageCause.ENTITY_ATTACK, 4)));
            assertEquals(16, target.getHealth());
            assertEquals(List.of(EntityEventPacket.HURT_ANIMATION), packets);

            assertTrue(target.attack(extraHit(target, 3)));
            assertEquals(13, target.getHealth());
            assertTrue(target.attack(extraHit(target, 2)));
            assertEquals(11, target.getHealth());
            assertEquals(List.of(EntityEventPacket.HURT_ANIMATION), packets);

            assertTrue(target.attack(extraHit(target, 11)));
            assertEquals(0, target.getHealth());
            assertEquals(List.of(EntityEventPacket.HURT_ANIMATION, EntityEventPacket.DEATH_ANIMATION), packets);
        }
    }

    @Test
    void independentHitThatBypassesCooldownStillShowsHurtByDefault() throws ReflectiveOperationException {
        var packets = new ArrayList<Integer>();
        try (MockedStatic<Server> servers = mockStatic(Server.class, CALLS_REAL_METHODS)) {
            EntityLiving target = target(servers, packets);
            EntityDamageEvent damage = new EntityDamageEvent(target, DamageCause.CUSTOM, 3);
            damage.setBypassAttackCooldown(true);

            assertTrue(target.attack(damage));

            assertEquals(17, target.getHealth());
            assertEquals(List.of(EntityEventPacket.HURT_ANIMATION), packets);
        }
    }

    private static EntityDamageEvent extraHit(EntityLiving target, float amount) {
        EntityDamageEvent event = new EntityDamageEvent(target, DamageCause.CUSTOM, amount);
        event.setBypassAttackCooldown(true);
        event.setSuppressHurtAnimation(true);
        return event;
    }

    private static EntityLiving target(MockedStatic<Server> servers, List<Integer> packets) throws ReflectiveOperationException {
        Server server = mock(Server.class);
        servers.when(Server::getInstance).thenReturn(server);
        when(server.getPluginManager()).thenReturn(mock(PluginManager.class));
        EntityLiving target = mock(EntityLiving.class, CALLS_REAL_METHODS);
        target.server = server;
        target.level = mock(Level.class);
        when(target.level.getGameRules()).thenReturn(mock(GameRules.class));
        var updates = Level.class.getField("updateEntities");
        updates.setAccessible(true);
        updates.set(target.level, new Long2ObjectOpenHashMap<>());
        doReturn(null).when(target).getEffect(anyInt());
        target.health = 20;
        target.setMaxHealth(20);
        Player viewer = mock(Player.class);
        target.hasSpawned = Map.of(1, viewer);
        doAnswer(call -> {
            if (call.getArgument(0) instanceof EntityEventPacket event && event.eid == target.getId()) {
                packets.add(event.event);
            }
            return true;
        }).when(viewer).dataPacket(any());
        return target;
    }
}

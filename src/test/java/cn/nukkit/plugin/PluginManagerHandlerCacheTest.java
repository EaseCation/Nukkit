package cn.nukkit.plugin;

import cn.nukkit.event.Event;
import cn.nukkit.event.EventPriority;
import cn.nukkit.event.HandlerList;
import cn.nukkit.event.Listener;
import org.junit.jupiter.api.Test;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * 验证 PluginManager 基于 ClassValue 的 HandlerList 缓存语义。
 */
public class PluginManagerHandlerCacheTest {

    public static class BaseTestEvent extends Event {
        private static final HandlerList HANDLERS = new HandlerList();

        public static HandlerList getHandlers() {
            return HANDLERS;
        }
    }

    public static class InheritedChildEvent extends BaseTestEvent {
    }

    public static class OverridingChildEvent extends BaseTestEvent {
        private static final HandlerList HANDLERS = new HandlerList();

        public static HandlerList getHandlers() {
            return HANDLERS;
        }
    }

    public static class NonStaticHandlerEvent extends Event {
        public HandlerList getHandlers() {
            return new HandlerList();
        }
    }

    public static class MissingHandlerEvent extends Event {
    }

    @Test
    void cachesOwnInheritedAndOverriddenHandlersSeparately() throws Exception {
        PluginManager manager = new PluginManager(null, null);
        Method lookup = PluginManager.class.getDeclaredMethod("getEventListeners", Class.class);
        lookup.setAccessible(true);

        HandlerList baseHandlers = (HandlerList) lookup.invoke(manager, BaseTestEvent.class);
        HandlerList inheritedHandlers = (HandlerList) lookup.invoke(manager, InheritedChildEvent.class);
        HandlerList overriddenHandlers = (HandlerList) lookup.invoke(manager, OverridingChildEvent.class);

        assertSame(BaseTestEvent.getHandlers(), baseHandlers);
        assertSame(BaseTestEvent.getHandlers(), inheritedHandlers);
        assertSame(OverridingChildEvent.getHandlers(), overriddenHandlers);
        assertSame(baseHandlers, lookup.invoke(manager, BaseTestEvent.class));
        assertSame(overriddenHandlers, lookup.invoke(manager, OverridingChildEvent.class));
    }

    @Test
    void preservesFailureSemanticsWithoutCachingBrokenEvents() throws Exception {
        PluginManager manager = new PluginManager(null, null);
        Method lookup = PluginManager.class.getDeclaredMethod("getEventListeners", Class.class);
        lookup.setAccessible(true);

        InvocationTargetException nonStaticFirst = assertThrows(InvocationTargetException.class,
                () -> lookup.invoke(manager, NonStaticHandlerEvent.class));
        assertInstanceOf(IllegalArgumentException.class, nonStaticFirst.getCause());
        InvocationTargetException nonStaticSecond = assertThrows(InvocationTargetException.class,
                () -> lookup.invoke(manager, NonStaticHandlerEvent.class));
        assertInstanceOf(IllegalArgumentException.class, nonStaticSecond.getCause());

        InvocationTargetException missingFirst = assertThrows(InvocationTargetException.class,
                () -> lookup.invoke(manager, MissingHandlerEvent.class));
        assertInstanceOf(IllegalAccessException.class, missingFirst.getCause());
        InvocationTargetException missingSecond = assertThrows(InvocationTargetException.class,
                () -> lookup.invoke(manager, MissingHandlerEvent.class));
        assertInstanceOf(IllegalAccessException.class, missingSecond.getCause());
    }

    @Test
    void handlerListUnregisterReflectsImmediatelyThroughCache() throws Exception {
        PluginManager manager = new PluginManager(null, null);
        Method lookup = PluginManager.class.getDeclaredMethod("getEventListeners", Class.class);
        lookup.setAccessible(true);

        HandlerList handlers = (HandlerList) lookup.invoke(manager, BaseTestEvent.class);
        Listener listener = new Listener() {
        };
        RegisteredListener registered = new RegisteredListener(
                listener, (l, e) -> {
        }, EventPriority.NORMAL, null, false);
        handlers.register(registered);
        assertEquals(1, ((HandlerList) lookup.invoke(manager, BaseTestEvent.class)).getRegisteredListeners().length);
        handlers.unregister(registered);
        assertEquals(0, ((HandlerList) lookup.invoke(manager, BaseTestEvent.class)).getRegisteredListeners().length);
    }
}

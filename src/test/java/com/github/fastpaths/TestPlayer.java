package com.github.fastpaths;

import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.event.entity.EntityPotionEffectEvent;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.attribute.AttributeInstanceMock;
import org.mockbukkit.mockbukkit.entity.PlayerMock;

/**
 * Fills in what MockBukkit lacks: the step height attribute, isConnected, and hidden potion effects.
 * Only the speed effect is supported. Stacking follows vanilla's MobEffectInstance#update: a weaker but longer
 * effect is kept hidden beneath a stronger one, resurfaces when that expires, and is lost when it is removed.
 */
class TestPlayer extends PlayerMock {

    private final ServerMock server;
    private final AttributeInstance stepHeight = new AttributeInstanceMock(Attribute.STEP_HEIGHT, 0.6);
    private Layer speed;

    TestPlayer(ServerMock server) {
        super(server, "Walker");
        this.server = server;
    }

    @Override
    public AttributeInstance getAttribute(Attribute attribute) {
        return attribute == Attribute.STEP_HEIGHT ? stepHeight : super.getAttribute(attribute);
    }

    @Override
    public boolean isConnected() {
        return isOnline();
    }

    @Override
    public boolean addPotionEffect(PotionEffect effect) {
        PotionEffect old = getPotionEffect(effect.getType());
        new EntityPotionEffectEvent(this, old, effect, null, EntityPotionEffectEvent.Cause.PLUGIN,
                old == null ? EntityPotionEffectEvent.Action.ADDED : EntityPotionEffectEvent.Action.CHANGED,
                old != null).callEvent();
        Layer added = new Layer(effect, server.getCurrentTick());
        if (speed == null) {
            speed = added;
        } else {
            speed.update(added);
        }
        return true;
    }

    @Override
    public PotionEffect getPotionEffect(PotionEffectType type) {
        while (speed != null && speed.end <= server.getCurrentTick()) {
            speed = speed.hidden;
        }
        return speed == null ? null : speed.toBukkit(server.getCurrentTick());
    }

    @Override
    public boolean hasPotionEffect(PotionEffectType type) {
        return getPotionEffect(type) != null;
    }

    @Override
    public void removePotionEffect(PotionEffectType type) {
        speed = null;
    }

    private static final class Layer {
        private static final int NEVER = Integer.MAX_VALUE;

        private int amplifier;
        private int end;
        private boolean ambient;
        private boolean particles;
        private boolean icon;
        private Layer hidden;

        Layer(PotionEffect effect, int now) {
            amplifier = effect.getAmplifier();
            end = effect.isInfinite() ? NEVER : now + effect.getDuration();
            ambient = effect.isAmbient();
            particles = effect.hasParticles();
            icon = effect.hasIcon();
        }

        private Layer(Layer other) {
            amplifier = other.amplifier;
            end = other.end;
            ambient = other.ambient;
            particles = other.particles;
            icon = other.icon;
            hidden = other.hidden;
        }

        void update(Layer other) {
            boolean changed = false;
            if (other.amplifier > amplifier) {
                if (other.end < end) hidden = new Layer(this);
                amplifier = other.amplifier;
                end = other.end;
                changed = true;
            } else if (end < other.end) {
                if (other.amplifier == amplifier) {
                    end = other.end;
                    changed = true;
                } else if (hidden == null) {
                    hidden = new Layer(other);
                } else {
                    hidden.update(other);
                }
            }
            if (!other.ambient && ambient || changed) ambient = other.ambient;
            particles = other.particles;
            icon = other.icon;
        }

        PotionEffect toBukkit(int now) {
            return new PotionEffect(PotionEffectType.SPEED, end == NEVER ? PotionEffect.INFINITE_DURATION : end - now,
                    amplifier, ambient, particles, icon, hidden == null ? null : hidden.toBukkit(now));
        }
    }
}

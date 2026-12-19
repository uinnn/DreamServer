package com.dreamserver.storage;

import java.util.Optional;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NumericTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attribute;
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
import net.minecraft.world.entity.ai.attributes.DefaultAttributes;

/**
 * storage.save.lean-entities: drops entity fields whose saved value is exactly what loading uses when the field is
 * absent (checked against the load code of this version), and attribute entries equal to the entity type's default
 * base value with no modifiers. Loading the lean data restores the same entity state.
 */
public final class EntitySaveFilter {

    // field -> value the loader uses when the field is missing
    private static final String[] ZERO_NUMBERS = {
        "fall_distance", "Fire", "PortalCooldown", "TicksFrozen", "HurtTime", "DeathTime", "AbsorptionAmount",
        "current_impulse_context_reset_grace_time"
    };
    private static final String[] FALSE_FLAGS = {
        "OnGround", "Invulnerable", "Silent", "NoGravity", "Glowing", "FallFlying", "CanPickUpLoot",
        "PersistenceRequired", "LeftHanded", "NoAI"
    };

    private EntitySaveFilter() {
    }

    /** Filters the entity list of an entity-storage chunk (a copy is returned; the input is not changed). */
    public static CompoundTag filterChunk(final CompoundTag chunk) {
        final ListTag entities = chunk.getListOrEmpty("Entities");
        if (entities.isEmpty()) return chunk;
        final CompoundTag copy = shallow(chunk);
        final ListTag lean = new ListTag();
        for (int i = 0; i < entities.size(); i++) {
            final Tag tag = entities.get(i);
            lean.add(tag instanceof CompoundTag entity ? filterEntity(entity) : tag);
        }
        copy.put("Entities", lean);
        return copy;
    }

    public static CompoundTag filterEntity(final CompoundTag entity) {
        final CompoundTag lean = shallow(entity);
        for (final String key : ZERO_NUMBERS) {
            if (lean.get(key) instanceof NumericTag n && n.doubleValue() == 0.0) lean.remove(key);
        }
        for (final String key : FALSE_FLAGS) {
            if (lean.get(key) instanceof NumericTag n && n.intValue() == 0) lean.remove(key);
        }
        if (lean.get("Motion") instanceof ListTag motion && motion.size() == 3
            && motion.getDoubleOr(0, 1) == 0.0 && motion.getDoubleOr(1, 1) == 0.0 && motion.getDoubleOr(2, 1) == 0.0) {
            lean.remove("Motion");
        }
        final ListTag attributes = lean.getListOrEmpty("attributes");
        if (lean.contains("attributes") && attributes.isEmpty()) {
            lean.remove("attributes"); // an empty list loads exactly like a missing one
        } else if (!attributes.isEmpty()) {
            final AttributeSupplier defaults = defaultsFor(lean.getStringOr("id", ""));
            if (defaults != null) {
                final ListTag kept = new ListTag();
                for (int i = 0; i < attributes.size(); i++) {
                    final CompoundTag attribute = attributes.getCompoundOrEmpty(i);
                    if (!isDefault(attribute, defaults)) kept.add(attribute);
                }
                if (kept.isEmpty()) lean.remove("attributes");
                else lean.put("attributes", kept);
            }
        }
        // passengers are saved inside their vehicle
        final ListTag passengers = lean.getListOrEmpty("Passengers");
        if (!passengers.isEmpty()) {
            final ListTag leanPassengers = new ListTag();
            for (int i = 0; i < passengers.size(); i++) {
                final Tag tag = passengers.get(i);
                leanPassengers.add(tag instanceof CompoundTag p ? filterEntity(p) : tag);
            }
            lean.put("Passengers", leanPassengers);
        }
        return lean;
    }

    private static boolean isDefault(final CompoundTag attribute, final AttributeSupplier defaults) {
        if (!attribute.getListOrEmpty("modifiers").isEmpty()) return false;
        final Identifier id = Identifier.tryParse(attribute.getStringOr("id", ""));
        if (id == null) return false;
        final Optional<Holder.Reference<Attribute>> holder = BuiltInRegistries.ATTRIBUTE.get(id);
        if (holder.isEmpty() || !defaults.hasAttribute(holder.get())) return false;
        return attribute.getDoubleOr("base", Double.NaN) == defaults.getBaseValue(holder.get());
    }

    @SuppressWarnings("unchecked")
    private static AttributeSupplier defaultsFor(final String id) {
        final Identifier key = Identifier.tryParse(id);
        final Optional<EntityType<?>> type = key == null ? Optional.empty() : BuiltInRegistries.ENTITY_TYPE.get(key).map(Holder::value);
        if (type.isEmpty() || !DefaultAttributes.hasSupplier(type.get())) return null;
        return DefaultAttributes.getSupplier((EntityType<? extends LivingEntity>) type.get());
    }

    private static CompoundTag shallow(final CompoundTag tag) {
        final CompoundTag copy = new CompoundTag();
        for (final String key : tag.keySet()) copy.put(key, tag.get(key));
        return copy;
    }
}

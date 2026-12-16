package winter.anyenchant;

import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.Consumable;
import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.*;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.player.*;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.util.Vector;

import java.util.*;
import java.util.concurrent.ThreadLocalRandom;

import static winter.anyenchant.AnyEnchant.lvl;
import static winter.anyenchant.AnyEnchant.special;

/** Magic effects for every other enchant, when it sits on an item that normally can't have it. */
final class MoreMagic implements Listener {

    private final AnyEnchant plugin;
    private final Enchantment lunge;
    private final Map<UUID, Map<Enchantment, Integer>> worn = new HashMap<>();   // held/worn magic levels, refreshed every 10 ticks
    private final Map<UUID, Long> cooldown = new HashMap<>();
    private final Map<UUID, Integer> slamLevel = new HashMap<>();
    private final Map<UUID, Long> slamStart = new HashMap<>();
    private final Map<UUID, Long> safeFall = new HashMap<>();
    private boolean busy = false; // stops thorns / sweeping from looping

    MoreMagic(AnyEnchant plugin) {
        this.plugin = plugin;
        this.lunge = RegistryAccess.registryAccess().getRegistry(RegistryKey.ENCHANTMENT).get(NamespacedKey.minecraft("lunge"));
        Bukkit.getScheduler().runTaskTimer(plugin, () -> { for (Player p : Bukkit.getOnlinePlayers()) tick(p); }, 20L, 10L);
    }

    private long now() { return System.currentTimeMillis(); }
    private boolean ready(Player p, String what, double seconds) {
        String k = p.getUniqueId() + what;
        UUID key = UUID.nameUUIDFromBytes(k.getBytes());
        long t = cooldown.getOrDefault(key, 0L);
        if (t > now()) return false;
        cooldown.put(key, now() + (long) (seconds * 1000));
        return true;
    }
    /** highest magic level of this enchant on anything the player holds or wears */
    private int has(Player p, Enchantment e) {
        if (e == null) return 0;
        Map<Enchantment, Integer> m = worn.get(p.getUniqueId());
        return m == null ? 0 : m.getOrDefault(e, 0);
    }
    private int main(Player p, Enchantment e) {
        if (e == null) return 0;
        ItemStack it = p.getInventory().getItemInMainHand();
        return special(it, e) ? lvl(it, e) : 0;
    }
    private static void effect(Player p, PotionEffectType t, int level, int ticks) {
        p.addPotionEffect(new PotionEffect(t, ticks, Math.max(0, level - 1), true, false, true));
    }

    // ------------------------------------------------------------ held / worn effects

    private void tick(Player p) {
        PlayerInventory inv = p.getInventory();
        List<ItemStack> items = new ArrayList<>();
        items.add(inv.getItemInMainHand());
        items.add(inv.getItemInOffHand());
        items.addAll(Arrays.asList(inv.getArmorContents()));
        Map<Enchantment, Integer> m = new HashMap<>();
        for (ItemStack it : items) {
            if (it == null || it.isEmpty() || !it.hasItemMeta()) continue;
            for (Map.Entry<Enchantment, Integer> en : it.getEnchantments().entrySet())
                if (special(it, en.getKey())) m.merge(en.getKey(), en.getValue(), Math::max);
        }
        worn.put(p.getUniqueId(), m);
        if (m.isEmpty()) return;

        int v;
        if ((v = m.getOrDefault(Enchantment.FIRE_PROTECTION, 0)) > 0) effect(p, PotionEffectType.FIRE_RESISTANCE, 1, 40);
        if ((v = m.getOrDefault(Enchantment.RESPIRATION, 0)) > 0) effect(p, PotionEffectType.WATER_BREATHING, 1, 40);
        if ((v = m.getOrDefault(Enchantment.AQUA_AFFINITY, 0)) > 0) effect(p, PotionEffectType.NIGHT_VISION, 1, 320);
        if ((v = m.getOrDefault(Enchantment.DEPTH_STRIDER, 0)) > 0) effect(p, PotionEffectType.DOLPHINS_GRACE, 1, 40);
        if ((v = m.getOrDefault(Enchantment.SOUL_SPEED, 0)) > 0) effect(p, PotionEffectType.SPEED, Math.min(v, 5), 40);
        if ((v = m.getOrDefault(Enchantment.SWIFT_SNEAK, 0)) > 0 && p.isSneaking()) effect(p, PotionEffectType.INVISIBILITY, 1, 20);
        if ((v = m.getOrDefault(Enchantment.UNBREAKING, 0)) > 0) effect(p, PotionEffectType.RESISTANCE, Math.min(v, 3), 40);
        if ((v = m.getOrDefault(Enchantment.MENDING, 0)) > 0) effect(p, PotionEffectType.REGENERATION, Math.min(v, 3), 60);
        if ((v = m.getOrDefault(Enchantment.EFFICIENCY, 0)) > 0) effect(p, PotionEffectType.HASTE, Math.min(v, 5), 40);
        if ((v = m.getOrDefault(Enchantment.POWER, 0)) > 0) effect(p, PotionEffectType.STRENGTH, Math.min(v, 5), 40);

        // Quick Charge: food in hand is eaten instantly
        for (boolean mainHand : new boolean[]{true, false}) {
            ItemStack it = mainHand ? inv.getItemInMainHand() : inv.getItemInOffHand();
            if (!special(it, Enchantment.QUICK_CHARGE)) continue;
            Consumable c = it.getData(DataComponentTypes.CONSUMABLE);
            if (c == null || c.consumeSeconds() <= 0.1f) continue;
            Consumable fast = Consumable.consumable().consumeSeconds(0.05f).animation(c.animation()).sound(c.sound())
                    .hasConsumeParticles(c.hasConsumeParticles()).effects(c.consumeEffects()).build();
            it.setData(DataComponentTypes.CONSUMABLE, fast);
            if (mainHand) inv.setItemInMainHand(it); else inv.setItemInOffHand(it);
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) { worn.remove(e.getPlayer().getUniqueId()); }

    // Feather Falling (held/worn), Wind Burst / Density landings
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onFall(EntityDamageEvent e) {
        if (!(e.getEntity() instanceof Player p) || e.getCause() != EntityDamageEvent.DamageCause.FALL) return;
        if (has(p, Enchantment.FEATHER_FALLING) > 0 || safeFall.getOrDefault(p.getUniqueId(), 0L) > now() || slamLevel.containsKey(p.getUniqueId()))
            e.setCancelled(true);
    }

    // Frost Walker (held) + Density slam landing
    @EventHandler(ignoreCancelled = true)
    public void onMove(PlayerMoveEvent e) {
        Player p = e.getPlayer();
        if (e.getFrom().getBlockX() == e.getTo().getBlockX() && e.getFrom().getBlockZ() == e.getTo().getBlockZ()
                && e.getFrom().getBlockY() == e.getTo().getBlockY() && !slamLevel.containsKey(p.getUniqueId())) return;
        int fw = has(p, Enchantment.FROST_WALKER);
        if (fw > 0 && !p.isInWater()) {
            Block under = p.getLocation().getBlock().getRelative(BlockFace.DOWN);
            int r = Math.min(2 + fw, 8);
            for (int dx = -r; dx <= r; dx++) for (int dz = -r; dz <= r; dz++) {
                if (dx * dx + dz * dz > r * r) continue;
                Block b = under.getRelative(dx, 0, dz);
                if (b.getType() == Material.WATER && b.getBlockData() instanceof org.bukkit.block.data.Levelled l && l.getLevel() == 0
                        && b.getRelative(BlockFace.UP).getType().isAir())
                    b.setType(Material.FROSTED_ICE);
            }
        }
        Integer slam = slamLevel.get(p.getUniqueId());
        if (slam != null && p.isOnGround() && now() - slamStart.getOrDefault(p.getUniqueId(), 0L) > 300) {
            slamLevel.remove(p.getUniqueId());
            safeFall.put(p.getUniqueId(), now() + 1000);
            Location at = p.getLocation();
            at.getWorld().spawnParticle(Particle.EXPLOSION, at, 3, 1, 0.2, 1, 0);
            at.getWorld().playSound(at, Sound.ITEM_MACE_SMASH_GROUND_HEAVY, 1f, 1f);
            double dmg = 4 + 2.0 * slam;
            for (Entity n : p.getNearbyEntities(4, 2, 4)) {
                if (n instanceof LivingEntity le && n != p) {
                    le.damage(dmg, p);
                    le.setVelocity(le.getLocation().toVector().subtract(at.toVector()).normalize().multiply(0.8).setY(0.5));
                }
            }
        }
    }

    // Curse of Binding: can't drop it
    @EventHandler(ignoreCancelled = true)
    public void onDrop(PlayerDropItemEvent e) {
        if (special(e.getItemDrop().getItemStack(), Enchantment.BINDING_CURSE)) {
            e.setCancelled(true);
            e.getPlayer().sendActionBar(AnyEnchant.text("&cThis item is cursed. You can't drop it!"));
        }
    }

    // ------------------------------------------------------------ getting hit

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onHurt(EntityDamageByEntityEvent e) {
        if (busy || !(e.getEntity() instanceof Player victim)) return;
        // Projectile Protection: arrows bounce off
        int pp = has(victim, Enchantment.PROJECTILE_PROTECTION);
        if (pp > 0 && e.getDamager() instanceof Projectile pr && ThreadLocalRandom.current().nextInt(100) < Math.min(100, 20 * pp)) {
            e.setCancelled(true);
            pr.setVelocity(pr.getVelocity().multiply(-0.6));
            victim.playSound(victim.getLocation(), Sound.ITEM_SHIELD_BLOCK, 1f, 1.3f);
            return;
        }
        // Thorns: attacker gets hurt back
        int th = has(victim, Enchantment.THORNS);
        if (th > 0) {
            Entity a = e.getDamager();
            if (a instanceof Projectile pr && pr.getShooter() instanceof Entity sh) a = sh;
            if (a instanceof LivingEntity la && a != victim) {
                busy = true;
                try { la.damage(2.0 * th); } finally { busy = false; }
            }
        }
    }

    // ------------------------------------------------------------ hitting with it

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onAttackModify(EntityDamageByEntityEvent e) {
        if (busy || !(e.getDamager() instanceof Player p) || !(e.getEntity() instanceof LivingEntity t)) return;
        // Density / Wind Burst: hit while falling = mace smash attack
        int den = main(p, Enchantment.DENSITY), wb = main(p, Enchantment.WIND_BURST);
        float fd = p.getFallDistance();
        if ((den > 0 || wb > 0) && fd > 1.5f && !p.isGliding()) {
            double smash = Math.min(fd, 3) * 4 + Math.max(0, Math.min(fd, 8) - 3) * 2 + Math.max(0, fd - 8); // mace base smash
            smash += fd * 0.5 * den;                                                                          // Density bonus
            e.setDamage(e.getDamage() + smash);
            p.setFallDistance(0);
            safeFall.put(p.getUniqueId(), now() + 1500);
            Location at = t.getLocation();
            at.getWorld().spawnParticle(Particle.BLOCK, at, 40, 0.8, 0.1, 0.8, at.clone().subtract(0, 1, 0).getBlock().getBlockData());
            at.getWorld().playSound(at, fd > 5 ? Sound.ITEM_MACE_SMASH_GROUND_HEAVY : Sound.ITEM_MACE_SMASH_GROUND, 1f, 1f);
            for (Entity n : t.getNearbyEntities(3.5, 2, 3.5)) // knock nearby back like a mace
                if (n instanceof LivingEntity && n != p && n != t)
                    n.setVelocity(n.getLocation().toVector().subtract(at.toVector()).setY(0).normalize().multiply(0.7).setY(0.4));
            if (wb > 0) { // Wind Burst: bounce back up
                final double up = 1.0 + 0.45 * (wb - 1);
                Bukkit.getScheduler().runTask(plugin, () -> {
                    if (!p.isOnline()) return;
                    p.setVelocity(p.getVelocity().setY(up));
                    safeFall.put(p.getUniqueId(), now() + 8000);
                    p.getWorld().spawnParticle(Particle.GUST_EMITTER_SMALL, p.getLocation(), 1);
                    p.getWorld().playSound(p.getLocation(), Sound.ENTITY_WIND_CHARGE_WIND_BURST, 1f, 1f);
                });
            }
        }
        int imp = main(p, Enchantment.IMPALING);
        if (imp > 0 && (t.isInWaterOrRain())) e.setDamage(e.getDamage() + 2.5 * imp);
        if (main(p, Enchantment.BREACH) > 0 && e.isApplicable(EntityDamageEvent.DamageModifier.ARMOR))
            e.setDamage(EntityDamageEvent.DamageModifier.ARMOR, 0);
        if (main(p, Enchantment.PIERCING) > 0) {
            if (e.isApplicable(EntityDamageEvent.DamageModifier.BLOCKING)) e.setDamage(EntityDamageEvent.DamageModifier.BLOCKING, 0);
            if (t instanceof Player tp && tp.isBlocking()) tp.setCooldown(Material.SHIELD, 60);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onAttack(EntityDamageByEntityEvent e) {
        if (busy || !(e.getDamager() instanceof Player p) || !(e.getEntity() instanceof LivingEntity t)) return;
        int v;
        if ((v = main(p, Enchantment.SHARPNESS)) > 0) bleed(t, v);
        if ((v = main(p, Enchantment.SMITE)) > 0) t.setFireTicks(Math.max(t.getFireTicks(), 60 * v));
        if ((v = main(p, Enchantment.BANE_OF_ARTHROPODS)) > 0) t.addPotionEffect(new PotionEffect(PotionEffectType.POISON, 60 + 20 * v, Math.min(v, 3) - 1));
        final int kb = main(p, Enchantment.KNOCKBACK), punch = main(p, Enchantment.PUNCH);
        if (kb > 0 || punch > 0) {
            Bukkit.getScheduler().runTask(plugin, () -> {
                if (!t.isValid()) return;
                Vector vel = t.getVelocity();
                if (kb > 0) {
                    Vector dir = t.getLocation().toVector().subtract(p.getLocation().toVector()).setY(0);
                    if (dir.lengthSquared() > 0) vel = dir.normalize().multiply(1.0 + 0.8 * kb).setY(0.45);
                }
                if (punch > 0) vel.setY(0.8 + 0.4 * punch);
                t.setVelocity(vel);
            });
        }
        if ((v = main(p, Enchantment.FIRE_ASPECT)) > 0 && ready(p, "fireaspect", 2)) {
            Location c = t.getLocation();
            int r = 1 + v;
            for (int i = 0; i < 12; i++) {
                double a = i * Math.PI / 6;
                Block b = c.clone().add(Math.cos(a) * r, 0, Math.sin(a) * r).getBlock();
                if (b.getType().isAir() && b.getRelative(BlockFace.DOWN).getType().isSolid()) b.setType(Material.FIRE);
            }
        }
        if ((v = main(p, Enchantment.SWEEPING_EDGE)) > 0) {
            double dmg = e.getFinalDamage() * (0.3 + 0.2 * v);
            busy = true;
            try {
                for (Entity n : t.getNearbyEntities(2.5 + v * 0.5, 1.5, 2.5 + v * 0.5))
                    if (n instanceof LivingEntity le && n != p && n != t && !(n instanceof ArmorStand)) le.damage(dmg, p);
            } finally { busy = false; }
            p.getWorld().spawnParticle(Particle.SWEEP_ATTACK, t.getLocation().add(0, 1, 0), 3, 1, 0.2, 1, 0);
        }
    }

    private void bleed(LivingEntity t, int level) {
        final int[] left = {level * 2};
        Bukkit.getScheduler().runTaskTimer(plugin, task -> {
            if (!t.isValid() || t.isDead() || left[0]-- <= 0) { task.cancel(); return; }
            busy = true;
            try { t.damage(1.0); } finally { busy = false; }
            t.getWorld().spawnParticle(Particle.BLOCK, t.getLocation().add(0, 1, 0), 10, 0.2, 0.3, 0.2, Material.REDSTONE_BLOCK.createBlockData());
        }, 20L, 20L);
    }

    // Looting + Luck of the Sea on kills (mobs only, never player inventories)
    @EventHandler(priority = EventPriority.HIGH)
    public void onKill(EntityDeathEvent e) {
        if (e.getEntity() instanceof Player) return;
        Player k = e.getEntity().getKiller();
        if (k == null) return;
        int loot = main(k, Enchantment.LOOTING);
        if (loot > 0) {
            List<ItemStack> extra = new ArrayList<>();
            for (ItemStack d : e.getDrops()) extra.add(d.clone());
            e.getDrops().addAll(extra);
            e.setDroppedExp(e.getDroppedExp() * (1 + loot));
        }
        int luck = has(k, Enchantment.LUCK_OF_THE_SEA);
        if (luck > 0 && ThreadLocalRandom.current().nextInt(100) < Math.min(60, 5 * luck))
            e.getDrops().add(new ItemStack(ThreadLocalRandom.current().nextBoolean() ? Material.DIAMOND : Material.EMERALD));
    }

    // Fortune on a non-tool: blocks sometimes drop double
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent e) {
        int f = main(e.getPlayer(), Enchantment.FORTUNE);
        if (f <= 0 || ThreadLocalRandom.current().nextInt(100) >= Math.min(100, 25 * f)) return;
        Block b = e.getBlock();
        Collection<ItemStack> drops = b.getDrops(e.getPlayer().getInventory().getItemInMainHand(), e.getPlayer());
        Location at = b.getLocation().add(0.5, 0.5, 0.5);
        Bukkit.getScheduler().runTask(plugin, () -> { for (ItemStack d : drops) at.getWorld().dropItemNaturally(at, d); });
    }

    // ------------------------------------------------------------ right-click powers

    @EventHandler(priority = EventPriority.HIGH)
    public void onUse(PlayerInteractEvent e) {
        if (e.getAction() != Action.RIGHT_CLICK_AIR && e.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        if (e.getHand() != org.bukkit.inventory.EquipmentSlot.HAND || e.getItem() == null) return;
        Player p = e.getPlayer();
        int v;
        // Lure: pull the closest player or mob
        if ((v = main(p, Enchantment.LURE)) > 0 && ready(p, "lure", 3)) {
            LivingEntity best = null; double bd = Double.MAX_VALUE; double range = 12 + 4 * v;
            for (Entity n : p.getNearbyEntities(range, range, range)) {
                if (!(n instanceof LivingEntity le) || n instanceof ArmorStand) continue;
                double d = n.getLocation().distanceSquared(p.getLocation());
                if (d < bd) { bd = d; best = le; }
            }
            if (best != null) {
                Vector pull = p.getLocation().toVector().subtract(best.getLocation().toVector());
                best.setVelocity(pull.multiply(0.18).setY(0.45));
                p.getWorld().playSound(p.getLocation(), Sound.ENTITY_FISHING_BOBBER_RETRIEVE, 1f, 0.8f);
            }
        }
        // Wind Burst: super jump
        if ((v = main(p, Enchantment.WIND_BURST)) > 0 && ready(p, "wind", 2)) {
            p.setVelocity(p.getVelocity().setY(Math.min(1.0 + 0.5 * v, 4.0)));
            safeFall.put(p.getUniqueId(), now() + 8000);
            p.getWorld().spawnParticle(Particle.GUST, p.getLocation(), 3, 0.3, 0.1, 0.3, 0);
            p.getWorld().playSound(p.getLocation(), Sound.ENTITY_WIND_CHARGE_WIND_BURST, 1f, 1f);
        }
        // Lunge: dash forward along the ground
        if ((v = main(p, lunge)) > 0 && ready(p, "lunge", 1.5)) {
            Vector dir = p.getLocation().getDirection().setY(0);
            if (dir.lengthSquared() > 0) {
                p.setVelocity(dir.normalize().multiply(Math.min(1.2 + 0.5 * v, 4.0)).setY(0.2));
                p.getWorld().playSound(p.getLocation(), Sound.ENTITY_BREEZE_JUMP, 1f, 1.2f);
            }
        }
        // Density: slam
        if ((v = main(p, Enchantment.DENSITY)) > 0 && ready(p, "density", 3)) {
            slamLevel.put(p.getUniqueId(), v);
            slamStart.put(p.getUniqueId(), now());
            if (p.isOnGround()) {
                p.setVelocity(new Vector(0, 1.1, 0));
                Bukkit.getScheduler().runTaskLater(plugin, () -> { if (p.isOnline()) p.setVelocity(new Vector(0, -2.5, 0)); }, 10L);
            } else p.setVelocity(new Vector(0, -2.5, 0));
        }
    }

    // Silk Touch: catch a mob as a spawn egg
    @EventHandler(ignoreCancelled = true)
    public void onCatch(PlayerInteractEntityEvent e) {
        if (e.getHand() != org.bukkit.inventory.EquipmentSlot.HAND) return;
        Player p = e.getPlayer();
        if (main(p, Enchantment.SILK_TOUCH) <= 0) return;
        Entity t = e.getRightClicked();
        if (!(t instanceof LivingEntity) || t instanceof Player || t instanceof Wither || t instanceof EnderDragon || t instanceof ArmorStand) return;
        Material egg = Material.matchMaterial(t.getType().name() + "_SPAWN_EGG");
        if (egg == null || !ready(p, "silk", 2)) return;
        e.setCancelled(true);
        t.getWorld().spawnParticle(Particle.CLOUD, t.getLocation().add(0, 0.5, 0), 20, 0.3, 0.3, 0.3, 0.02);
        t.remove();
        for (ItemStack left : p.getInventory().addItem(new ItemStack(egg)).values()) p.getWorld().dropItemNaturally(p.getLocation(), left);
        p.playSound(p.getLocation(), Sound.ENTITY_ITEM_PICKUP, 1f, 0.8f);
    }
}

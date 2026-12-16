package winter.anyenchant;

import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.*;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.*;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.*;
import org.bukkit.event.player.*;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.EquipmentSlotGroup;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;
import org.bukkit.inventory.AnvilInventory;
import org.bukkit.event.inventory.PrepareAnvilEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.Vector;

import java.util.*;
import java.util.concurrent.ThreadLocalRandom;

public final class AnyEnchant extends JavaPlugin implements Listener {

    private static final LegacyComponentSerializer AMP = LegacyComponentSerializer.legacyAmpersand();
    private static final int OFFHAND_SLOT = 40;
    private NamespacedKey heartsKey;
    /** The magic enchants that are allowed on items that don't normally take them (now: every enchant in the game). */
    static final Set<Enchantment> SPECIAL = new HashSet<>();

    private final Map<UUID, Long> noFallUntil = new HashMap<>();
    private final Map<UUID, Long> blastSafeUntil = new HashMap<>();
    private final Map<UUID, Long> channelCooldown = new HashMap<>();
    private final Map<UUID, ItemStack> loyalReturns = new HashMap<>();   // projectile -> item to give back
    private final Map<UUID, UUID> loyalOwner = new HashMap<>();          // projectile -> player
    private boolean spawningExtras = false;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        heartsKey = new NamespacedKey(this, "protection_hearts");
        for (Enchantment en : RegistryAccess.registryAccess().getRegistry(RegistryKey.ENCHANTMENT)) SPECIAL.add(en);
        getServer().getPluginManager().registerEvents(this, this);
        getServer().getPluginManager().registerEvents(new MoreMagic(this), this);
        Bukkit.getScheduler().runTaskTimer(this, () -> { for (Player p : Bukkit.getOnlinePlayers()) updateHearts(p); }, 20L, 10L);
    }

    @Override
    public void onDisable() {
        for (Player p : Bukkit.getOnlinePlayers()) setHearts(p, 0);
    }

    // ------------------------------------------------------------ helpers

    static Component text(String s) { return AMP.deserialize(s); }
    private long now() { return System.currentTimeMillis(); }

    static int lvl(ItemStack it, Enchantment e) {
        if (it == null || it.isEmpty() || !it.hasItemMeta()) return 0;
        return it.getEnchantmentLevel(e);
    }
    /** true if the enchant is on an item that normally can't have it (so we add the special effect). */
    static boolean special(ItemStack it, Enchantment e) {
        return lvl(it, e) > 0 && !e.canEnchantItem(new ItemStack(it.getType()));
    }
    private Enchantment find(String name) {
        String n = name.toLowerCase(Locale.ROOT).replace(' ', '_');
        NamespacedKey key = n.contains(":") ? NamespacedKey.fromString(n) : NamespacedKey.minecraft(n);
        if (key == null) return null;
        return RegistryAccess.registryAccess().getRegistry(RegistryKey.ENCHANTMENT).get(key);
    }
    private List<String> enchantNames() {
        List<String> out = new ArrayList<>();
        for (Enchantment e : RegistryAccess.registryAccess().getRegistry(RegistryKey.ENCHANTMENT)) out.add(e.getKey().getKey());
        Collections.sort(out);
        return out;
    }
    private int slotOf(Player p, EquipmentSlot hand) {
        return hand == EquipmentSlot.OFF_HAND ? OFFHAND_SLOT : p.getInventory().getHeldItemSlot();
    }
    private ItemStack inHand(Player p, EquipmentSlot hand) {
        return hand == EquipmentSlot.OFF_HAND ? p.getInventory().getItemInOffHand() : p.getInventory().getItemInMainHand();
    }

    /** Put the item back next tick if it got used up (Infinity). */
    private void restoreLater(Player p, int slot, ItemStack snap) {
        Bukkit.getScheduler().runTask(this, () -> {
            if (!p.isOnline()) return;
            PlayerInventory inv = p.getInventory();
            ItemStack cur = inv.getItem(slot);
            boolean empty = cur == null || cur.isEmpty();
            boolean leftover = !empty && (cur.getType() == Material.BUCKET || cur.getType() == Material.BOWL || cur.getType() == Material.GLASS_BOTTLE);
            boolean shrunk = !empty && cur.isSimilar(snap) && cur.getAmount() < snap.getAmount();
            if (empty || leftover || shrunk) inv.setItem(slot, snap.clone());
        });
    }

    private boolean cooling(Player p, Material m) { return p.hasCooldown(m); }
    private void cool(Player p, Material m, String key, double defSeconds) {
        p.setCooldown(m, (int) Math.round(getConfig().getDouble("cooldowns." + key, defSeconds) * 20));
    }

    // ------------------------------------------------------------ Infinity

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onConsume(PlayerItemConsumeEvent e) {
        ItemStack it = e.getItem();
        if (!special(it, Enchantment.INFINITY)) return;
        Player p = e.getPlayer();
        EquipmentSlot hand = e.getHand();
        ItemStack snap = inHand(p, hand).clone();
        if (!snap.isSimilar(it)) snap = it.clone();
        restoreLater(p, slotOf(p, hand), snap);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent e) {
        ItemStack it = e.getItemInHand();
        if (!special(it, Enchantment.INFINITY)) return;
        restoreLater(e.getPlayer(), slotOf(e.getPlayer(), e.getHand()), it.clone());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onResurrect(EntityResurrectEvent e) {
        if (!(e.getEntity() instanceof Player p) || e.getHand() == null) return;
        ItemStack it = inHand(p, e.getHand());
        if (!special(it, Enchantment.INFINITY)) return;
        restoreLater(p, slotOf(p, e.getHand()), it.clone());
    }

    // ------------------------------------------------------------ right-click effects

    @EventHandler(priority = EventPriority.HIGH)
    public void onUse(PlayerInteractEvent e) {
        if (e.getAction() != Action.RIGHT_CLICK_AIR && e.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        if (e.getHand() == null || e.getItem() == null) return;
        Player p = e.getPlayer();
        ItemStack it = e.getItem();
        Material m = it.getType();

        // Infinity on throwables / buckets / rockets / eggs: give it back after use
        if (special(it, Enchantment.INFINITY) && m != Material.BOW && m != Material.CROSSBOW)
            restoreLater(p, slotOf(p, e.getHand()), it.clone());

        // Riptide: launch
        int rip = special(it, Enchantment.RIPTIDE) ? lvl(it, Enchantment.RIPTIDE) : 0;
        if (rip > 0 && !cooling(p, m)) {
            double power = Math.min(1.0 + 0.7 * rip, 6.0);
            Vector dir = p.getLocation().getDirection().normalize().multiply(power);
            p.setVelocity(dir);
            noFallUntil.put(p.getUniqueId(), now() + 4000);
            Sound s = rip >= 3 ? Sound.ITEM_TRIDENT_RIPTIDE_3 : rip == 2 ? Sound.ITEM_TRIDENT_RIPTIDE_2 : Sound.ITEM_TRIDENT_RIPTIDE_1;
            p.getWorld().playSound(p.getLocation(), s, 1f, 1f);
            p.getWorld().spawnParticle(Particle.SPLASH, p.getLocation().add(0, 1, 0), 40, 0.4, 0.6, 0.4, 0.2);
            cool(p, m, "riptide", 1.5);
        }

        // Blast Protection: explosion around you
        int blast = special(it, Enchantment.BLAST_PROTECTION) ? lvl(it, Enchantment.BLAST_PROTECTION) : 0;
        if (blast > 0 && !cooling(p, m)) {
            double power = Math.min(getConfig().getDouble("blast.base", 2.0) + getConfig().getDouble("blast.per-level", 1.5) * blast,
                    getConfig().getDouble("blast.max", 12.0));
            blastSafeUntil.put(p.getUniqueId(), now() + 500);
            p.getWorld().createExplosion(p.getLocation(), (float) power, false, getConfig().getBoolean("blast.break-blocks", true), p);
            cool(p, m, "blast_protection", 5);
            e.setCancelled(true);
        }
    }

    // ------------------------------------------------------------ damage stuff

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDamage(EntityDamageEvent e) {
        if (!(e.getEntity() instanceof Player p)) return;
        EntityDamageEvent.DamageCause c = e.getCause();
        if (c == EntityDamageEvent.DamageCause.FALL && noFallUntil.getOrDefault(p.getUniqueId(), 0L) > now()) {
            e.setCancelled(true);
            noFallUntil.remove(p.getUniqueId());
        }
        if ((c == EntityDamageEvent.DamageCause.BLOCK_EXPLOSION || c == EntityDamageEvent.DamageCause.ENTITY_EXPLOSION)
                && blastSafeUntil.getOrDefault(p.getUniqueId(), 0L) > now()) {
            e.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onHit(EntityDamageByEntityEvent e) {
        // Channeling: lightning on whoever you hit
        if (e.getDamager() instanceof Player p && e.getEntity() instanceof LivingEntity target) {
            ItemStack it = p.getInventory().getItemInMainHand();
            if (special(it, Enchantment.CHANNELING) && channelCooldown.getOrDefault(p.getUniqueId(), 0L) <= now()) {
                channelCooldown.put(p.getUniqueId(), now() + (long) (getConfig().getDouble("cooldowns.channeling", 3) * 1000));
                target.getWorld().strikeLightning(target.getLocation());
            }
        }
        // Flame: whoever hits you catches fire
        if (e.getEntity() instanceof Player victim) {
            int flame = Math.max(special(victim.getInventory().getItemInMainHand(), Enchantment.FLAME) ? lvl(victim.getInventory().getItemInMainHand(), Enchantment.FLAME) : 0,
                    special(victim.getInventory().getItemInOffHand(), Enchantment.FLAME) ? lvl(victim.getInventory().getItemInOffHand(), Enchantment.FLAME) : 0);
            if (flame > 0) {
                Entity attacker = e.getDamager();
                if (attacker instanceof Projectile pr && pr.getShooter() instanceof Entity shooter) attacker = shooter;
                if (attacker != victim) attacker.setFireTicks(Math.max(attacker.getFireTicks(), 80 * flame));
            }
        }
    }

    // ------------------------------------------------------------ Protection = hearts

    private void updateHearts(Player p) {
        int total = 0;
        PlayerInventory inv = p.getInventory();
        List<ItemStack> items = new ArrayList<>();
        items.add(inv.getItemInMainHand());
        items.add(inv.getItemInOffHand());
        items.addAll(Arrays.asList(inv.getArmorContents()));
        for (ItemStack it : items) if (special(it, Enchantment.PROTECTION)) total += lvl(it, Enchantment.PROTECTION);
        setHearts(p, total);
    }

    private void setHearts(Player p, int hearts) {
        AttributeInstance a = p.getAttribute(Attribute.MAX_HEALTH);
        if (a == null) return;
        AttributeModifier old = a.getModifier(heartsKey);
        double want = hearts * 2.0;
        if (old != null && old.getAmount() == want) return;
        if (old != null) a.removeModifier(heartsKey);
        if (want > 0) a.addModifier(new AttributeModifier(heartsKey, want, AttributeModifier.Operation.ADD_NUMBER, EquipmentSlotGroup.ANY));
        if (p.getHealth() > a.getValue()) p.setHealth(a.getValue());
    }

    @EventHandler
    public void onHeld(PlayerItemHeldEvent e) { Bukkit.getScheduler().runTask(this, () -> updateHearts(e.getPlayer())); }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) { setHearts(e.getPlayer(), 0); }

    // ------------------------------------------------------------ Multishot + Loyalty on throwables

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onLaunch(ProjectileLaunchEvent e) {
        if (spawningExtras) return;
        Projectile pr = e.getEntity();
        if (!(pr.getShooter() instanceof Player p)) return;
        Material thrown;
        if (pr instanceof ThrowableProjectile tp) thrown = tp.getItem().getType();
        else if (pr instanceof Trident t) thrown = t.getItemStack().getType();
        else return;
        ItemStack main = p.getInventory().getItemInMainHand(), off = p.getInventory().getItemInOffHand();
        ItemStack src = main.getType() == thrown ? main : off.getType() == thrown ? off : null;
        if (src == null) return;

        if (special(src, Enchantment.LOYALTY) && lvl(src, Enchantment.INFINITY) == 0) {
            ItemStack back = src.clone();
            back.setAmount(1);
            loyalReturns.put(pr.getUniqueId(), back);
            loyalOwner.put(pr.getUniqueId(), p.getUniqueId());
        }

        if (special(src, Enchantment.MULTISHOT)) {
            Vector v = pr.getVelocity();
            spawningExtras = true;
            try {
                for (int sign : new int[]{-1, 1}) {
                    @SuppressWarnings("unchecked")
                    Class<? extends Projectile> cls = (Class<? extends Projectile>) pr.getType().getEntityClass();
                    if (cls == null) continue;
                    Projectile extra = p.launchProjectile(cls, v.clone().rotateAroundY(Math.toRadians(10 * sign)));
                    if (extra instanceof ThrowableProjectile et && pr instanceof ThrowableProjectile tp) et.setItem(tp.getItem());
                    if (extra instanceof AbstractArrow aa) aa.setPickupStatus(AbstractArrow.PickupStatus.CREATIVE_ONLY);
                }
            } finally { spawningExtras = false; }
        }
    }

    @EventHandler
    public void onProjectileHit(ProjectileHitEvent e) {
        UUID id = e.getEntity().getUniqueId();
        ItemStack back = loyalReturns.remove(id);
        UUID owner = loyalOwner.remove(id);
        if (back == null || owner == null) return;
        Bukkit.getScheduler().runTaskLater(this, () -> {
            Player p = Bukkit.getPlayer(owner);
            if (p == null) return;
            for (ItemStack left : p.getInventory().addItem(back).values()) p.getWorld().dropItemNaturally(p.getLocation(), left);
            p.playSound(p.getLocation(), Sound.ITEM_TRIDENT_RETURN, 0.8f, 1.2f);
        }, 10L);
    }

    // ------------------------------------------------------------ death: special enchants drop as books

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDeath(PlayerDeathEvent e) {
        List<ItemStack> books = new ArrayList<>();
        for (ItemStack it : e.getDrops()) {
            if (it == null || it.isEmpty() || !it.hasItemMeta() || it.getType() == Material.ENCHANTED_BOOK) continue;
            ItemMeta meta = it.getItemMeta();
            boolean changed = false;
            for (Map.Entry<Enchantment, Integer> en : new HashMap<>(meta.getEnchants()).entrySet()) {
                if (en.getKey().canEnchantItem(new ItemStack(it.getType()))) continue; // normal enchant, stays
                if (!SPECIAL.contains(en.getKey())) continue; // only the 8 magic enchants drop as books
                meta.removeEnchant(en.getKey());
                changed = true;
                ItemStack book = new ItemStack(Material.ENCHANTED_BOOK);
                EnchantmentStorageMeta bm = (EnchantmentStorageMeta) book.getItemMeta();
                bm.addStoredEnchant(en.getKey(), en.getValue(), true);
                book.setItemMeta(bm);
                books.add(book);
            }
            if (changed) it.setItemMeta(meta);
        }
        e.getDrops().addAll(books);
    }

    // ------------------------------------------------------------ anvil: any book on any item

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onAnvil(PrepareAnvilEvent e) {
        AnvilInventory inv = e.getInventory();
        ItemStack left = inv.getFirstItem(), right = inv.getSecondItem();
        if (left == null || left.isEmpty() || right == null || right.getType() != Material.ENCHANTED_BOOK) return;
        if (left.getType() == Material.ENCHANTED_BOOK) return;
        if (!(right.getItemMeta() instanceof EnchantmentStorageMeta bm) || bm.getStoredEnchants().isEmpty()) return;
        boolean anySpecial = false;
        for (Enchantment en : bm.getStoredEnchants().keySet()) {
            if (en.canEnchantItem(new ItemStack(left.getType()))) continue;
            if (!SPECIAL.contains(en)) { e.setResult(null); return; } // only the 8 magic enchants may go on wrong items
            anySpecial = true;
        }
        if (!anySpecial) return; // normal combo: let Minecraft handle it
        ItemStack result = left.clone();
        ItemMeta meta = result.getItemMeta();
        int cost = 0;
        for (Map.Entry<Enchantment, Integer> en : bm.getStoredEnchants().entrySet()) {
            int have = meta.getEnchantLevel(en.getKey());
            int lv = have == en.getValue() ? Math.min(have + 1, Math.max(en.getKey().getMaxLevel(), have)) : Math.max(have, en.getValue());
            meta.addEnchant(en.getKey(), lv, true);
            cost += 4 + 2 * lv;
        }
        String rename = e.getView().getRenameText();
        if (rename != null && !rename.isBlank()) meta.displayName(Component.text(rename));
        result.setItemMeta(meta);
        e.setResult(result);
        int finalCost = Math.min(cost, 30);
        e.getView().setMaximumRepairCost(40);
        e.getView().setRepairCost(finalCost);
    }

    // ------------------------------------------------------------ gifts

    private ItemStack parseGift(String line) {
        String[] parts = line.trim().split("\\s+");
        String[] head = parts[0].split("x");
        Material m = Material.matchMaterial(head[0]);
        if (m == null) return null;
        int amount = 1;
        if (head.length > 1) try { amount = Integer.parseInt(head[1]); } catch (NumberFormatException ignored) {}
        ItemStack it = new ItemStack(m, Math.max(1, Math.min(64, amount)));
        ItemMeta meta = it.getItemMeta();
        for (int i = 1; i < parts.length; i++) {
            String[] kv = parts[i].split(":");
            Enchantment ench = find(kv[0]);
            if (ench == null) { getLogger().warning("Unknown enchant in gift-items: " + parts[i]); continue; }
            int level = 1;
            if (kv.length > 1) try { level = Integer.parseInt(kv[1]); } catch (NumberFormatException ignored) {}
            meta.addEnchant(ench, Math.min(level, ench.getMaxLevel()), true);
        }
        it.setItemMeta(meta);
        return it;
    }

    /** A random magic enchant (normal max level, no curses) on a random item that normally can't have it. */
    private ItemStack randomMagic() {
        List<String> bases = getConfig().getStringList("random-gift-bases");
        if (bases.isEmpty()) bases = List.of("STICK", "BONE", "BLAZE_ROD", "APPLE", "COOKIE", "FEATHER", "CARROT", "BREAD", "GOLDEN_APPLE", "NETHER_STAR", "AMETHYST_SHARD", "SNOWBALL");
        List<Enchantment> pool = new ArrayList<>();
        for (Enchantment en : SPECIAL) if (!en.isCursed()) pool.add(en);
        if (pool.isEmpty()) return null;
        ThreadLocalRandom r = ThreadLocalRandom.current();
        for (int tries = 0; tries < 20; tries++) {
            Material m = Material.matchMaterial(bases.get(r.nextInt(bases.size())));
            Enchantment en = pool.get(r.nextInt(pool.size()));
            if (m == null || en.canEnchantItem(new ItemStack(m))) continue;
            ItemStack it = new ItemStack(m);
            ItemMeta meta = it.getItemMeta();
            meta.addEnchant(en, 1 + r.nextInt(Math.max(1, en.getMaxLevel())), true);
            it.setItemMeta(meta);
            return it;
        }
        return null;
    }

    private boolean gift(Player p, boolean force) {
        double chance = getConfig().getDouble("gift-chance", 2.0);
        if (!force && ThreadLocalRandom.current().nextDouble(100.0) >= chance) return false;
        List<String> pool = getConfig().getStringList("gift-items");
        ItemStack it = null;
        if (!pool.isEmpty() && ThreadLocalRandom.current().nextBoolean())
            it = parseGift(pool.get(ThreadLocalRandom.current().nextInt(pool.size())));
        if (it == null) it = randomMagic();
        if (it == null) return false;
        for (ItemStack left : p.getInventory().addItem(it).values()) p.getWorld().dropItemNaturally(p.getLocation(), left);
        p.sendMessage(text("&d&l✨ RARE! &fSanta hid a &dmagic item &fin your gift: &e" + it.getType().name().toLowerCase(Locale.ROOT).replace('_', ' ')));
        p.playSound(p.getLocation(), Sound.UI_TOAST_CHALLENGE_COMPLETE, 0.8f, 1.2f);
        Bukkit.broadcast(text("&d✨ &f" + p.getName() + " &7found a &dmagic item &7in a gift!"));
        return true;
    }

    // ------------------------------------------------------------ command

    @Override
    public boolean onCommand(CommandSender s, Command cmd, String label, String[] a) {
        if (!s.hasPermission("anyenchant.admin")) { s.sendMessage(text("&cOnly the owner can do that.")); return true; }
        if (a.length == 0) {
            s.sendMessage(text("&e/cench <enchant> [level] &7- on the item in your hand"));
            s.sendMessage(text("&e/cench remove <enchant>"));
            s.sendMessage(text("&e/cench gift <player> [force] &7- " + getConfig().getDouble("gift-chance") + "% chance of a magic item"));
            s.sendMessage(text("&e/cench reload"));
            return true;
        }
        switch (a[0].toLowerCase(Locale.ROOT)) {
            case "reload" -> { reloadConfig(); s.sendMessage(text("&aAnyEnchant reloaded.")); return true; }
            case "gift" -> {
                if (a.length < 2) { s.sendMessage(text("&cUse /cench gift <player> [force]")); return true; }
                Player t = Bukkit.getPlayerExact(a[1]);
                if (t == null) { s.sendMessage(text("&cPlayer not online.")); return true; }
                boolean force = a.length > 2 && a[2].equalsIgnoreCase("force");
                boolean got = gift(t, force);
                if (!(s instanceof org.bukkit.command.ConsoleCommandSender) || force) s.sendMessage(text(got ? "&aGave a magic item to " + t.getName() : "&7No luck this time."));
                return true;
            }
            case "remove" -> {
                if (!(s instanceof Player p)) { s.sendMessage("Players only."); return true; }
                if (a.length < 2) { s.sendMessage(text("&cUse /cench remove <enchant>")); return true; }
                Enchantment ench = find(a[1]);
                ItemStack it = p.getInventory().getItemInMainHand();
                if (ench == null || it.isEmpty()) { s.sendMessage(text("&cHold an item and use a real enchant name.")); return true; }
                ItemMeta meta = it.getItemMeta();
                meta.removeEnchant(ench);
                it.setItemMeta(meta);
                s.sendMessage(text("&aRemoved " + ench.getKey().getKey() + "."));
                return true;
            }
            default -> {
                if (!(s instanceof Player p)) { s.sendMessage("Players only."); return true; }
                Enchantment ench = find(a[0]);
                if (ench == null) { s.sendMessage(text("&cNo enchant called '" + a[0] + "'. Press TAB to see them.")); return true; }
                int level = 1;
                if (a.length > 1) try { level = Integer.parseInt(a[1]); } catch (NumberFormatException ex) { s.sendMessage(text("&cLevel must be a number.")); return true; }
                level = Math.max(1, Math.min(255, level));
                ItemStack it = p.getInventory().getItemInMainHand();
                if (it.isEmpty()) { s.sendMessage(text("&cHold the item in your hand.")); return true; }
                if (!ench.canEnchantItem(new ItemStack(it.getType())) && !SPECIAL.contains(ench)) {
                    s.sendMessage(text("&c" + ench.getKey().getKey() + " can't go on that item. Only magic enchants go on any item: infinity, riptide, protection, blast_protection, channeling, multishot, loyalty, flame."));
                    return true;
                }
                ItemMeta meta = it.getItemMeta();
                meta.addEnchant(ench, level, true);
                it.setItemMeta(meta);
                s.sendMessage(text("&aAdded &f" + ench.getKey().getKey() + " " + level + " &ato your " + it.getType().name().toLowerCase(Locale.ROOT).replace('_', ' ') + "."));
                updateHearts(p);
                return true;
            }
        }
    }

    @Override
    public List<String> onTabComplete(CommandSender s, Command cmd, String label, String[] a) {
        if (!s.hasPermission("anyenchant.admin")) return List.of();
        List<String> opts = new ArrayList<>();
        if (a.length == 1) { opts.addAll(List.of("remove", "gift", "reload")); opts.addAll(enchantNames()); }
        else if (a.length == 2 && a[0].equalsIgnoreCase("remove")) opts.addAll(enchantNames());
        else if (a.length == 2 && a[0].equalsIgnoreCase("gift")) for (Player p : Bukkit.getOnlinePlayers()) opts.add(p.getName());
        else if (a.length == 3 && a[0].equalsIgnoreCase("gift")) opts.add("force");
        else if (a.length == 2) opts.addAll(List.of("1", "2", "3", "4", "5", "10"));
        String last = a[a.length - 1].toLowerCase(Locale.ROOT);
        opts.removeIf(o -> !o.toLowerCase(Locale.ROOT).startsWith(last));
        return opts;
    }
}

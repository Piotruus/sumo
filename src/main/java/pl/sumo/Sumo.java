package pl.sumo;

import org.bukkit.*;
import org.bukkit.command.*;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.block.*;
import org.bukkit.event.entity.*;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.player.*;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;

import java.io.File;
import java.io.IOException;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;

public class Sumo extends JavaPlugin implements Listener, TabExecutor {
    enum Stan { BRAK, ZAPISY, ODLICZANIE, WALKA, PRZERWA }

    private Stan stan = Stan.BRAK;
    private final Set<UUID> gracze = new LinkedHashSet<>();     // wciaz w turnieju
    private final Set<UUID> widzowie = new LinkedHashSet<>();   // wszyscy na evencie
    private final Set<UUID> uczestnicy = new LinkedHashSet<>(); // do nagrody za udzial
    private final Deque<UUID> kolejka = new ArrayDeque<>();
    private UUID a, b, drugi;
    private int czas;
    private boolean teleportuje;
    private String ostatniStart = "";
    private YamlConfiguration dane;
    private File plik;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        plik = new File(getDataFolder(), "dane.yml");
        dane = YamlConfiguration.loadConfiguration(plik);
        getServer().getPluginManager().registerEvents(this, this);
        getCommand("sumo").setExecutor(this);
        getCommand("sumo").setTabCompleter(this);
        Bukkit.getScheduler().runTaskTimer(this, this::tik, 20L, 20L);
    }

    @Override
    public void onDisable() {
        for (UUID id : new ArrayList<>(widzowie)) {
            Player p = Bukkit.getPlayer(id);
            if (p != null) przywroc(p);
        }
    }

    // ---------- czas ----------
    private void tik() {
        harmonogram();
        if (stan == Stan.ZAPISY) {
            czas--;
            if (getConfig().getIntegerList("zapisy.przypomnienia").contains(czas))
                ogloszenie("&eZapisy na sumo koncza sie za " + czas + " s. &a/sumo dolacz");
            if (czas <= 0) rozpocznij();
        } else if (stan == Stan.ODLICZANIE) {
            if (czas > 0) {
                tytul("&e" + czas--);
            } else {
                stan = Stan.WALKA;
                czas = getConfig().getInt("walka.limit-czasu");
                tytul("&aWALKA!");
            }
        } else if (stan == Stan.WALKA && --czas <= 0) {
            naWidownie("&eCzas minal, powtorka walki!");
            ustawWalke();
        }
    }

    private void harmonogram() {
        if (!getConfig().getBoolean("harmonogram.wlaczony")) return;
        ZonedDateTime teraz = ZonedDateTime.now(ZoneId.of(getConfig().getString("harmonogram.strefa", "Europe/Warsaw")));
        String godzina = teraz.format(DateTimeFormatter.ofPattern("HH:mm"));
        String klucz = teraz.toLocalDate() + " " + godzina;
        if (klucz.equals(ostatniStart) || !getConfig().getStringList("harmonogram.godziny").contains(godzina)) return;
        ostatniStart = klucz;
        Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "sumo start");
    }

    // ---------- przebieg ----------
    private void start(CommandSender s, int sekundy) {
        if (stan != Stan.BRAK) { msg(s, "&cEvent juz trwa."); return; }
        for (String punkt : List.of("spawn1", "spawn2", "trybuny", "wyjscie")) {
            if (lokacja(punkt) == null) { msg(s, "&cBrak punktu: /sumo ustaw " + punkt); return; }
        }
        stan = Stan.ZAPISY;
        czas = sekundy;
        ogloszenie("&6&lSUMO! &eZapisy trwaja " + sekundy + " s. Wpisz &a/sumo dolacz");
    }

    private void rozpocznij() {
        if (gracze.size() < Math.max(2, getConfig().getInt("zapisy.min-graczy"))) {
            ogloszenie("&cZa malo graczy, sumo odwolane.");
            koniec();
            return;
        }
        uczestnicy.addAll(gracze);
        ogloszenie("&eZapisy zamkniete. Graczy: " + gracze.size());
        nastepna();
    }

    private void nastepna() {
        if (stan == Stan.BRAK) return;
        kolejka.removeIf(id -> !gracze.contains(id));
        if (gracze.size() < 2) { wygrana(); return; }
        if (kolejka.size() < 2) {
            UUID wolny = kolejka.peek(); // nieparzysty walczy pierwszy w nowej rundzie
            List<UUID> lista = new ArrayList<>(gracze);
            Collections.shuffle(lista);
            if (wolny != null) { lista.remove(wolny); lista.add(0, wolny); }
            kolejka.clear();
            kolejka.addAll(lista);
        }
        a = kolejka.poll();
        b = kolejka.poll();
        naWidownie("&6Walka: &f" + nick(a) + " &7vs &f" + nick(b));
        ustawWalke();
    }

    private void ustawWalke() {
        stan = Stan.ODLICZANIE;
        czas = getConfig().getInt("walka.odliczanie");
        Player p1 = Bukkit.getPlayer(a), p2 = Bukkit.getPlayer(b);
        if (p1 == null || p2 == null) return;
        tp(p1, lokacja("spawn1"));
        tp(p2, lokacja("spawn2"));
        zestaw(p1, "walka");
        zestaw(p2, "walka");
    }

    private void przegrywa(UUID id) {
        if (!id.equals(a) && !id.equals(b)) return;
        UUID zwyciezca = id.equals(a) ? b : a;
        gracze.remove(id);
        a = b = null;
        stan = Stan.PRZERWA;
        naWidownie("&e" + nick(zwyciezca) + " &apokonuje &e" + nick(id));
        for (UUID u : List.of(id, zwyciezca)) {
            Player p = Bukkit.getPlayer(u);
            if (p != null && widzowie.contains(u)) { tp(p, lokacja("trybuny")); zestaw(p, "trybuny"); }
        }
        if (gracze.size() == 1) {
            if (widzowie.contains(id)) drugi = id; // kto wyszedl, nie dostaje nagrody
            wygrana();
        } else {
            Bukkit.getScheduler().runTaskLater(this, () -> { if (stan == Stan.PRZERWA) nastepna(); }, 60L);
        }
    }

    private void wygrana() {
        List<UUID> zwyciezcy = new ArrayList<>(gracze);
        List<UUID> udzial = new ArrayList<>(uczestnicy);
        UUID srebro = drugi;
        koniec(); // najpierw oddaj ekwipunki, potem nagrody
        for (UUID id : zwyciezcy) {
            ogloszenie("&6&l" + nick(id) + " &ewygrywa sumo!");
            nagroda("zwyciezca", id);
        }
        if (srebro != null) nagroda("drugie-miejsce", srebro);
        udzial.stream().filter(id -> Bukkit.getPlayer(id) != null).forEach(id -> nagroda("za-udzial", id));
    }

    private void koniec() {
        stan = Stan.BRAK;
        for (UUID id : new ArrayList<>(widzowie)) {
            Player p = Bukkit.getPlayer(id);
            if (p != null) przywroc(p);
        }
        gracze.clear(); widzowie.clear(); uczestnicy.clear(); kolejka.clear();
        a = b = drugi = null;
    }

    private void nagroda(String typ, UUID id) {
        for (String k : getConfig().getStringList("nagrody." + typ))
            Bukkit.dispatchCommand(Bukkit.getConsoleSender(), k.replace("%player%", nick(id)));
    }

    // ---------- gracze ----------
    private void dolacz(Player p) {
        if (stan != Stan.ZAPISY) { msg(p, "&cZapisy sa zamkniete."); return; }
        if (widzowie.contains(p.getUniqueId())) { msg(p, "&cJuz jestes zapisany."); return; }
        if (dane.getBoolean("bany." + p.getUniqueId())) { msg(p, "&cMasz blokade na sumo."); return; }
        if (gracze.size() >= getConfig().getInt("zapisy.max-graczy")) { msg(p, "&cBrak miejsc."); return; }
        p.closeInventory();
        p.leaveVehicle();
        zapisz(p);
        widzowie.add(p.getUniqueId());
        gracze.add(p.getUniqueId());
        tp(p, lokacja("trybuny"));
        p.setGameMode(GameMode.ADVENTURE);
        p.setAllowFlight(false);
        p.getActivePotionEffects().forEach(e -> p.removePotionEffect(e.getType()));
        p.setHealth(20);
        p.setFoodLevel(20);
        zestaw(p, "trybuny");
        naWidownie("&a" + p.getName() + " dolacza (" + gracze.size() + ")");
    }

    private void opusc(Player p) {
        UUID id = p.getUniqueId();
        if (!widzowie.contains(id)) { msg(p, "&cNie jestes na sumo."); return; }
        boolean walczy = id.equals(a) || id.equals(b);
        widzowie.remove(id);
        if (walczy) przegrywa(id);
        boolean gral = gracze.remove(id);
        przywroc(p);
        msg(p, "&eOpuszczono sumo.");
        if (gral && stan != Stan.ZAPISY && stan != Stan.BRAK && gracze.size() < 2) wygrana();
    }

    // zapis na dysk, zeby ekwipunek przetrwal crash serwera
    private void zapisz(Player p) {
        String s = "zapis." + p.getUniqueId() + ".";
        dane.set(s + "eq", Arrays.asList(p.getInventory().getContents()));
        dane.set(s + "tryb", p.getGameMode().name());
        dane.set(s + "zycie", p.getHealth());
        dane.set(s + "glod", p.getFoodLevel());
        dane.set(s + "efekty", new ArrayList<>(p.getActivePotionEffects()));
        dane.set(s + "lot", p.getAllowFlight());
        zapiszPlik();
    }

    @SuppressWarnings("unchecked")
    private void przywroc(Player p) {
        String s = "zapis." + p.getUniqueId();
        if (!dane.contains(s)) return;
        p.closeInventory();
        p.setItemOnCursor(null);
        Location wyjscie = lokacja("wyjscie");
        tp(p, wyjscie != null ? wyjscie : Bukkit.getWorlds().get(0).getSpawnLocation());
        List<ItemStack> eq = (List<ItemStack>) dane.getList(s + ".eq");
        p.getInventory().setContents(eq.toArray(new ItemStack[0]));
        p.setGameMode(GameMode.valueOf(dane.getString(s + ".tryb")));
        p.setAllowFlight(dane.getBoolean(s + ".lot"));
        p.getActivePotionEffects().forEach(e -> p.removePotionEffect(e.getType()));
        p.addPotionEffects((List<PotionEffect>) dane.getList(s + ".efekty"));
        p.setHealth(Math.max(1, Math.min(20, dane.getDouble(s + ".zycie"))));
        p.setFoodLevel(dane.getInt(s + ".glod"));
        p.setFallDistance(0);
        dane.set(s, null);
        zapiszPlik();
    }

    private void zestaw(Player p, String nazwa) {
        p.getInventory().clear();
        for (String wpis : getConfig().getStringList("ekwipunek." + nazwa)) {
            String[] x = wpis.split(" ");
            Material m = Material.matchMaterial(x[0]);
            if (m != null) p.getInventory().setItem(Integer.parseInt(x[2]), new ItemStack(m, Integer.parseInt(x[1])));
        }
    }

    // ---------- komendy ----------
    @Override
    public boolean onCommand(CommandSender s, Command c, String label, String[] x) {
        String co = x.length > 0 ? x[0].toLowerCase() : "";
        if (co.equals("dolacz") && s instanceof Player p) { dolacz(p); return true; }
        if (co.equals("opusc") && s instanceof Player p) { opusc(p); return true; }
        if (!s.hasPermission("sumo.admin")) { msg(s, "&e/sumo dolacz, /sumo opusc"); return true; }
        switch (co) {
            case "start" -> {
                int sek = getConfig().getInt("zapisy.czas");
                if (x.length > 1 && x[1].matches("\\d{1,4}")) sek = Integer.parseInt(x[1]);
                start(s, sek);
            }
            case "stop" -> { if (stan != Stan.BRAK) { ogloszenie("&cSumo przerwane."); koniec(); } }
            case "pomin" -> { if (stan == Stan.ZAPISY) rozpocznij(); else msg(s, "&cNie ma zapisow."); }
            case "powtorz" -> { if (stan == Stan.WALKA || stan == Stan.ODLICZANIE) ustawWalke(); }
            case "ustaw" -> {
                if (!(s instanceof Player p) || x.length < 2
                        || !List.of("spawn1", "spawn2", "trybuny", "wyjscie").contains(x[1])) {
                    msg(s, "&cW grze: /sumo ustaw spawn1|spawn2|trybuny|wyjscie");
                } else {
                    dane.set("punkty." + x[1], p.getLocation());
                    zapiszPlik();
                    msg(s, "&aUstawiono " + x[1]);
                }
            }
            case "wyrzuc", "ban", "unban" -> {
                Player p = x.length > 1 ? Bukkit.getPlayerExact(x[1]) : null;
                if (p == null) { msg(s, "&cGracz musi byc online."); return true; }
                if (!co.equals("wyrzuc")) { dane.set("bany." + p.getUniqueId(), co.equals("ban") ? true : null); zapiszPlik(); }
                if (!co.equals("unban") && widzowie.contains(p.getUniqueId())) opusc(p);
                msg(s, "&aGotowe.");
            }
            case "lista" -> msg(s, "&eW grze: " + String.join(", ", gracze.stream().map(this::nick).toList()));
            case "info" -> msg(s, "&eStan: " + stan + ", graczy: " + gracze.size()
                    + ", godziny: " + getConfig().getStringList("harmonogram.godziny"));
            case "harmonogram" -> {
                boolean wl = x.length > 1 && x[1].equals("on");
                getConfig().set("harmonogram.wlaczony", wl);
                saveConfig();
                msg(s, "&aHarmonogram: " + (wl ? "wlaczony" : "wylaczony"));
            }
            case "reload" -> { reloadConfig(); msg(s, "&aPrzeladowano config."); }
            default -> msg(s, "&e/sumo start [s] | stop | pomin | powtorz | ustaw | wyrzuc | ban | unban | lista | info | harmonogram on/off | reload");
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender s, Command c, String label, String[] x) {
        List<String> l = new ArrayList<>();
        if (x.length == 1) {
            l.addAll(List.of("dolacz", "opusc"));
            if (s.hasPermission("sumo.admin"))
                l.addAll(List.of("start", "stop", "pomin", "powtorz", "ustaw", "wyrzuc", "ban", "unban", "lista", "info", "harmonogram", "reload"));
        } else if (x.length == 2 && x[0].equals("ustaw")) l.addAll(List.of("spawn1", "spawn2", "trybuny", "wyjscie"));
        else if (x.length == 2 && x[0].equals("harmonogram")) l.addAll(List.of("on", "off"));
        else return null;
        l.removeIf(v -> !v.startsWith(x[x.length - 1].toLowerCase()));
        return l;
    }

    // ---------- ochrona ----------
    private boolean gra(org.bukkit.entity.Entity e) { return widzowie.contains(e.getUniqueId()); }

    @EventHandler(ignoreCancelled = true)
    public void komenda(PlayerCommandPreprocessEvent e) {
        Player p = e.getPlayer();
        if (p.hasPermission("sumo.admin")) return;
        if (!gra(p) && !p.getWorld().getName().equalsIgnoreCase(getConfig().getString("swiat"))) return;
        String k = e.getMessage().toLowerCase().trim();
        if (!getConfig().getStringList("dozwolone-komendy").contains(k)) {
            e.setCancelled(true);
            msg(p, "&cTu dziala tylko /sumo opusc");
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void obrazenia(EntityDamageEvent e) {
        if (!(e.getEntity() instanceof Player p) || !gra(p)) return;
        if (stan == Stan.WALKA && e instanceof EntityDamageByEntityEvent ev && ev.getDamager() instanceof Player d) {
            Set<UUID> para = Set.of(a, b);
            if (para.contains(p.getUniqueId()) && para.contains(d.getUniqueId())) {
                e.setCancelled(false);
                e.setDamage(0); // sam odrzut
                return;
            }
        }
        e.setCancelled(true);
    }

    @EventHandler
    public void ruch(PlayerMoveEvent e) {
        Player p = e.getPlayer();
        UUID id = p.getUniqueId();
        if (!gra(p) || teleportuje) return;
        boolean walczy = id.equals(a) || id.equals(b);
        boolean nisko = e.getTo().getY() < getConfig().getDouble("walka.wysokosc-odpadniecia");
        if (walczy && stan == Stan.WALKA && (nisko || p.isInWater())) przegrywa(id);
        else if (walczy && stan == Stan.ODLICZANIE && (e.getFrom().getX() != e.getTo().getX() || e.getFrom().getZ() != e.getTo().getZ()))
            e.setCancelled(true);
        else if (nisko) tp(p, lokacja("trybuny"));
    }

    @EventHandler(ignoreCancelled = true)
    public void teleport(PlayerTeleportEvent e) { if (gra(e.getPlayer()) && !teleportuje) e.setCancelled(true); }

    @EventHandler
    public void klik(PlayerInteractEvent e) {
        if (!gra(e.getPlayer())) return;
        e.setCancelled(true);
        if (e.getItem() != null && e.getItem().getType() == Material.BARRIER
                && (e.getAction() == Action.RIGHT_CLICK_AIR || e.getAction() == Action.RIGHT_CLICK_BLOCK))
            opusc(e.getPlayer());
    }

    @EventHandler public void wyrzut(PlayerDropItemEvent e) { if (gra(e.getPlayer())) e.setCancelled(true); }
    @EventHandler public void podniesienie(EntityPickupItemEvent e) { if (gra(e.getEntity())) e.setCancelled(true); }
    @EventHandler public void eq(InventoryClickEvent e) { if (gra(e.getWhoClicked())) e.setCancelled(true); }
    @EventHandler public void reka(PlayerSwapHandItemsEvent e) { if (gra(e.getPlayer())) e.setCancelled(true); }
    @EventHandler public void niszczenie(BlockBreakEvent e) { if (gra(e.getPlayer())) e.setCancelled(true); }
    @EventHandler public void stawianie(BlockPlaceEvent e) { if (gra(e.getPlayer())) e.setCancelled(true); }
    @EventHandler public void glod(FoodLevelChangeEvent e) { if (gra(e.getEntity())) e.setCancelled(true); }
    @EventHandler public void wyjscieZGry(PlayerQuitEvent e) { if (gra(e.getPlayer())) opusc(e.getPlayer()); }

    @EventHandler
    public void wejscie(PlayerJoinEvent e) {
        Bukkit.getScheduler().runTaskLater(this, () -> {
            if (e.getPlayer().isOnline() && !gra(e.getPlayer())) przywroc(e.getPlayer());
        }, 20L);
    }

    // ---------- pomocnicze ----------
    private void tp(Player p, Location l) {
        teleportuje = true;
        try { p.setFallDistance(0); p.teleport(l); } finally { teleportuje = false; }
    }
    private Location lokacja(String n) { return dane.getLocation("punkty." + n); }
    private String nick(UUID id) { return String.valueOf(Bukkit.getOfflinePlayer(id).getName()); }
    private String kolor(String t) { return ChatColor.translateAlternateColorCodes('&', t); }
    private void msg(CommandSender s, String t) { s.sendMessage(kolor(t)); }
    private void ogloszenie(String t) { Bukkit.broadcastMessage(kolor(t)); }
    private void naWidownie(String t) {
        for (UUID id : widzowie) { Player p = Bukkit.getPlayer(id); if (p != null) msg(p, t); }
    }
    private void tytul(String t) {
        for (UUID id : widzowie) { Player p = Bukkit.getPlayer(id); if (p != null) p.sendTitle(kolor(t), "", 0, 20, 5); }
    }
    private void zapiszPlik() {
        try { dane.save(plik); } catch (IOException ex) { getLogger().severe("Blad zapisu: " + ex.getMessage()); }
    }
}

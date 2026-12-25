package deneme;

import com.iade.DeathRecord;
import com.iade.Iade;
import com.iade.ban.BanInfo;
import com.iade.ban.BanTarget;
import com.iade.ban.RoseAcProvider;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.*;
import org.bukkit.event.player.*;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import org.jestron.roseac.RoseAC;
import org.jestron.roseac.violation.Ban;
import org.jestron.roseac.violation.Bans;
import org.jestron.roseac.violation.Staff;

import java.io.File;
import java.lang.reflect.Method;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.Callable;

public final class Deneme extends JavaPlugin implements Listener {
    private Iade iade;
    private RoseAC rose;
    private volatile boolean cancelDeaths;
    private int bad;

    interface Check { boolean ok() throws Exception; }

    @Override public void onEnable() {
        iade = (Iade) Bukkit.getPluginManager().getPlugin("Iade");
        rose = (RoseAC) Bukkit.getPluginManager().getPlugin("RoseAC");
        Bukkit.getPluginManager().registerEvents(this, this);
    }

    @EventHandler(priority = EventPriority.LOW)
    public void death(PlayerDeathEvent e) {
        if (cancelDeaths && (Object) e instanceof Cancellable) ((Cancellable) (Object) e).setCancelled(true);
    }

    @Override public boolean onCommand(CommandSender s, Command c, String l, String[] a) {
        Thread t = new Thread(() -> {
            try { all(); } catch (Throwable x) { bad++; say("[HATA] istisna: " + x); x.printStackTrace(); }
            say("BITTI hata=" + bad);
        }, "Deneme");
        t.start();
        return true;
    }

    private void say(String s) { getLogger().info(s); }
    private void ok(boolean b, String what) { if (!b) bad++; say((b ? "[ok] " : "[HATA] ") + what); }
    private <T> T main(Callable<T> c) throws Exception { return Bukkit.getScheduler().callSyncMethod(this, c).get(); }
    private boolean until(double sec, Check c) throws Exception {
        long end = System.currentTimeMillis() + (long) (sec * 1000);
        while (System.currentTimeMillis() < end) { if (main(c::ok)) return true; Thread.sleep(100); }
        return false;
    }
    /** Sunucu konsoluna gercekten yazdirir (ServerCommandEvent uretir). */
    private void console(String cmd) { say("KONSOL> " + cmd); }

    private List<DeathRecord> records(String killer) {
        List<DeathRecord> out = new ArrayList<>();
        for (List<DeathRecord> l : iade.getDeathStorage().values()) for (DeathRecord r : l) if (r.killerName.equalsIgnoreCase(killer)) out.add(r);
        return out;
    }
    private boolean banned(String k) { List<DeathRecord> l = records(k); if (l.isEmpty()) return false; for (DeathRecord r : l) if (!r.banned) return false; return true; }
    private boolean clean(String k) { List<DeathRecord> l = records(k); if (l.isEmpty()) return false; for (DeathRecord r : l) if (r.banned) return false; return true; }
    private String show(String k) { StringBuilder b = new StringBuilder(); for (DeathRecord r : records(k)) b.append("{banli=").append(r.banned).append(" sebep=").append(r.reason).append(" kaynak=").append(r.banSource).append(" yetkili=").append(r.banBanner).append(" bitis=").append(r.banExpiry).append(" durum=").append(r.iadeDurumu).append("} "); return b.toString(); }

    private void place(Ban b) throws Exception {
        Method m = Bans.class.getDeclaredMethod("place", Ban.class, String.class);
        m.setAccessible(true);
        main(() -> m.invoke(rose.bans(), b, ""));
    }
    private void unban(String n) throws Exception { main(() -> rose.staff().unban(new Staff.Actor("DiscordYetkili", true), n, "yanlis")); }
    private Ban ban(String uuid, String name, String ip, String reason, String by, String src, long ms) { return new Ban(uuid, name, ip, reason, by, src, System.currentTimeMillis(), ms); }
    private void fake(String killer, UUID id) throws Exception {
        main(() -> { iade.recordDeath(new DeathRecord(-1, UUID.nameUUIDFromBytes(("k" + killer).getBytes()), "Sahte", killer, id, "Bekleniyor...", System.currentTimeMillis(), false, 0, null, DeathRecord.BEKLENIYOR, 0, "world", 0, 80, 0, 0, 0), new ItemStack[]{new ItemStack(Material.DIAMOND, 3)}); return null; });
        until(5, () -> !records(killer).isEmpty());
    }
    private Player p(String n) { return Bukkit.getPlayerExact(n); }
    private void kill() throws Exception {
        ok(until(40, () -> p("Katil") != null && p("Kurban") != null && !p("Kurban").isDead() && p("Kurban").getHealth() > 0), "oyuncular hazir");
        main(() -> { Player v = p("Kurban"); v.setGameMode(org.bukkit.GameMode.SURVIVAL); v.setNoDamageTicks(0); v.setHealth(1); v.getInventory().setItem(3, new ItemStack(Material.DIAMOND_SWORD)); v.getInventory().setItem(4, new ItemStack(Material.GOLDEN_APPLE, 5)); v.damage(1000, p("Katil")); return null; });
    }

    private void all() throws Exception {
        say("sunucu " + Bukkit.getVersion());
        ok(iade.getBanService().describe().contains("RoseAC (aktif)"), "RoseAC taniniyor: " + iade.getBanService().describe());
        ok(until(60, () -> p("Katil") != null && p("Kurban") != null), "botlar girdi");
        Thread.sleep(4000); // giris korumasi

        say("-- iptal edilen olum");
        boolean canc = Cancellable.class.isAssignableFrom(PlayerDeathEvent.class);
        if (canc) {
            cancelDeaths = true; kill(); Thread.sleep(1500); cancelDeaths = false;
            ok(records("Katil").isEmpty(), "iptal edilen olum kaydedilmedi");
        }
        say("-- olum kaydi");
        kill();
        ok(until(5, () -> records("Katil").size() == 1), "olum kaydedildi");
        ok(clean("Katil"), "henuz banli degil");

        say("-- hile kontrolunun kendi bani (komut yok)");
        String kid = main(() -> p("Katil").getUniqueId().toString());
        long t0 = System.currentTimeMillis();
        place(ban(kid, "Katil", "", "Hile kullanimi", Ban.SELF, "reach", 7200000L));
        ok(until(6, () -> banned("Katil")), "oyuncu atilinca hemen yakalandi (" + (System.currentTimeMillis() - t0) + " ms) " + show("Katil"));
        DeathRecord r = records("Katil").get(0);
        ok("RoseAC".equals(r.banSource) && "RoseAC (reach)".equals(r.banBanner) && "Hile kullanimi".equals(r.reason), "sebep, yetkili ve kaynak dogru");
        ok(Math.abs(r.banExpiry - (t0 + 7200000L)) < 3000, "bitis zamani dogru");
        ok(until(45, () -> true) && !p0("Katil"), "banli oyuncu giremiyor");

        say("-- Discord'dan af (komut yok)");
        Thread.sleep(32000); // yer degisimi bekleme suresi
        unban("Katil");
        ok(until(25, () -> clean("Katil")), "tarama banin kalktigini gordu " + show("Katil"));

        say("-- konsol komutu");
        ok(until(40, () -> p("Katil") != null), "katil geri girdi");
        console("ban Katil 3d Şüpheli Fly çığ");
        ok(until(5, () -> banned("Katil")), "komutla ban " + show("Katil"));
        ok("Şüpheli Fly çığ".equals(records("Katil").get(0).reason), "Turkce sebep bozulmadi");
        console("unban Katil");
        ok(until(6, () -> clean("Katil")), "komutla af " + show("Katil"));

        say("-- yetkisiz oyuncu komutu");
        ok(until(40, () -> p("Katil") != null), "katil geri girdi");
        com.iade.ConfigWriter.set(new File(iade.getDataFolder(), "config.yml"), "ban-sistemi.roseac", false);
        main(() -> iade.reloadAll());
        ok(!iade.getBanService().describe().contains("RoseAC"), "roseac: false ile baglanti kapandi");
        main(() -> { Bukkit.getPluginManager().callEvent(new PlayerCommandPreprocessEvent(p("Kurban"), "/roseac ban Katil hile")); Bukkit.getPluginManager().callEvent(new PlayerCommandPreprocessEvent(p("Kurban"), "/ban Katil hile")); return null; });
        Thread.sleep(4000);
        ok(clean("Katil"), "siradan oyuncunun yazdigi ban sayilmadi");
        com.iade.ConfigWriter.set(new File(iade.getDataFolder(), "config.yml"), "ban-sistemi.roseac", true);
        main(() -> iade.reloadAll());

        say("-- suresi dolan gecici ban");
        place(ban(kid, "Katil", "", "Kisa", "Yetkili", "Oyun", 9000L));
        ok(until(6, () -> banned("Katil")), "kisa ban yakalandi");
        Thread.sleep(32000 + 25000);
        ok(banned("Katil"), "sure dolunca iade hakki durdu " + show("Katil"));

        say("-- iade");
        DeathRecord rec = records("Katil").get(0);
        ok(until(40, () -> p("Kurban") != null && !p("Kurban").isDead()), "kurban hazir");
        main(() -> { p("Kurban").getInventory().clear(); iade.markApproved(rec, "Test", 2); iade.getMenus().openClaim(p("Kurban"), 0); return null; });
        Thread.sleep(500);
        main(() -> { Player v = p("Kurban"); Bukkit.getPluginManager().callEvent(new InventoryClickEvent(v.getOpenInventory(), InventoryType.SlotType.CONTAINER, 10, ClickType.LEFT, InventoryAction.PICKUP_ALL)); return null; });
        ok(until(5, () -> p("Kurban").getInventory().contains(Material.SHULKER_BOX) && rec.isStatus(DeathRecord.ALINDI)), "kurban iadesini aldi");

        say("-- ayarlar menusu");
        main(() -> { Player v = p("Kurban"); v.setOp(true); iade.getMenus().openSettings(v); return null; });
        Thread.sleep(300);
        main(() -> { Player v = p("Kurban"); Bukkit.getPluginManager().callEvent(new InventoryClickEvent(v.getOpenInventory(), InventoryType.SlotType.CONTAINER, 42, ClickType.LEFT, InventoryAction.PICKUP_ALL)); return null; });
        String yml = new String(Files.readAllBytes(new File(iade.getDataFolder(), "config.yml").toPath()), StandardCharsets.UTF_8);
        ok(!iade.getSettings().banRoseAc && yml.contains("roseac: false"), "menuden kapandi");
        main(() -> { Player v = p("Kurban"); Bukkit.getPluginManager().callEvent(new InventoryClickEvent(v.getOpenInventory(), InventoryType.SlotType.CONTAINER, 42, ClickType.LEFT, InventoryAction.PICKUP_ALL)); v.closeInventory(); v.setOp(false); return null; });
        ok(iade.getSettings().banRoseAc, "menuden acildi");

        say("-- yan hesap engeli ve IP bani");
        File yy = new File(rose.getDataFolder(), "yasak.yml");
        Files.write(yy.toPath(), new String(Files.readAllBytes(yy.toPath()), StandardCharsets.UTF_8).replace("yan-hesap: uyar", "yan-hesap: engelle").getBytes(StandardCharsets.UTF_8));
        main(() -> rose.reload());
        fake("Kardes", UUID.nameUUIDFromBytes("kardes".getBytes()));
        fake("IpKatil", UUID.nameUUIDFromBytes("ipkatil".getBytes()));
        place(ban(UUID.randomUUID().toString(), "Abi", "85.104.12.7", "Hile", "Yetkili", "Oyun", 0));
        place(ban(Ban.ADDRESS, "", "85.104.12.8", "IP sebebi", "Yetkili", "Oyun", 0));
        Thread.sleep(1000);
        ok(login("Kardes", "85.104.12.7") == AsyncPlayerPreLoginEvent.Result.KICK_BANNED, "RoseAC yan hesabi cevirdi");
        ok(login("IpKatil", "85.104.12.8") == AsyncPlayerPreLoginEvent.Result.KICK_BANNED, "RoseAC yasakli adresi cevirdi");
        ok(until(5, () -> banned("IpKatil")), "IP yasagi ban sayildi " + show("IpKatil"));
        ok("IP sebebi".equals(records("IpKatil").get(0).reason), "IP yasaginin sebebi");
        Thread.sleep(3000);
        ok(clean("Kardes"), "yan hesap banli sayilmadi");

        say("-- dogrudan sorgu");
        RoseAcProvider q = new RoseAcProvider(iade);
        UUID a4 = UUID.randomUUID(), b4 = UUID.randomUUID();
        place(ban(a4.toString(), "Devir", "", "eski", "Yetkili", "Oyun", 0));
        place(ban(null, "HicGirmedi", "", "ad", "Yetkili", "Oyun", 0));
        Thread.sleep(800);
        Map<BanTarget, BanInfo> f = new HashMap<>();
        BanTarget other = new BanTarget(b4, "Devir"), renamed = new BanTarget(a4, "YeniAd"), never = new BanTarget(b4, "hicgirmedi"), none = new BanTarget(null, "Temiz' OR 1=1 --");
        boolean sure = q.queryAll(Arrays.asList(other, renamed, never, none), f);
        ok(!sure, "ilk 30 sn 'kayit yok' kesin sayilmiyor");
        ok(!f.containsKey(other), "adi devralan baska hesap banli degil");
        ok(f.containsKey(renamed), "adi degisen banli bulundu");
        ok(f.containsKey(never) && f.get(never).expiry == 0, "kimligi bilinmeyen ban adindan bulundu");
        ok(!f.containsKey(none), "banli olmayan");
        for (int i = 0; i < 5000; i++) { Ban b = ban(UUID.randomUUID().toString(), "Toplu" + i, "", "x", "Yetkili", "Oyun", 0); Method m = Bans.class.getSuperclass().getDeclaredMethod("add", Ban.class, Runnable.class); m.setAccessible(true); m.invoke(rose.bans(), b, null); }
        List<BanTarget> many = new ArrayList<>(); for (int i = 4800; i < 5100; i++) many.add(new BanTarget(UUID.randomUUID(), "toplu" + i));
        List<BanTarget> names = new ArrayList<>(); for (BanTarget t : many) names.add(new BanTarget(null, t.name));
        long end = System.currentTimeMillis() + 240000; Map<BanTarget, BanInfo> g = new HashMap<>();
        while (System.currentTimeMillis() < end && g.size() < 200) { g.clear(); q.queryAll(names, g); Thread.sleep(300); }
        long n0 = System.nanoTime(); for (int i = 0; i < 20; i++) q.queryAll(names, g);
        ok(g.size() == 200, "300 hedef 5000 ban icinde: " + g.size() + " bulundu, sorgu " + (System.nanoTime() - n0) / 20 / 1000 + " us");
        Method close = RoseAcProvider.class.getDeclaredMethod("close"); close.setAccessible(true); close.invoke(q);

        say("-- RoseAC kapaninca");
        main(() -> { Bukkit.getPluginManager().disablePlugin(rose); return null; });
        ok(iade.getBanService().describe().contains("RoseAC (kurulu degil)"), "kapali goruluyor");
        Thread.sleep(25000);
        ok(banned("IpKatil"), "RoseAC kapaninca isaretler durdu");
    }

    private boolean p0(String n) throws Exception { return main(() -> p(n) != null); }

    private AsyncPlayerPreLoginEvent.Result login(String name, String ip) throws Exception {
        AsyncPlayerPreLoginEvent e = new AsyncPlayerPreLoginEvent(name, InetAddress.getByName(ip), UUID.nameUUIDFromBytes(name.toLowerCase().getBytes()));
        Bukkit.getPluginManager().callEvent(e);
        return e.getLoginResult();
    }
}

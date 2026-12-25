package com.iade;

import com.iade.ban.BanTarget;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.BlockState;
import org.bukkit.block.ShulkerBox;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BlockStateMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.SkullMeta;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.logging.Level;

/**
 * Butun menuler. Menuler baslik yerine InventoryHolder sinifiyla taninir; tiklama ve surukleme
 * her zaman iptal edilir (menuden esya cikarilamaz / menuye esya konamaz).
 * Tiklama islemleri ana thread'de, veritabani okumalari arka planda yapilir.
 */
public final class Menus implements Listener {

    enum Type {
        DEATH_LIST, CLAIM, ADMIN_LIST, ADMIN_DETAIL, STAFF_LIST, HISTORY, STATS, SETTINGS
    }

    static final class MenuHolder implements InventoryHolder {
        final Type type;
        final UUID owner;
        final UUID victim;
        final List<DeathRecord> records;
        final DeathRecord record;
        final int page;
        final List<KillerEntry> entries;
        final ListFilter filter;
        Inventory inventory;
        /** HISTORY menusu: gosterilen sayfa ve toplam sayfa sayisi. */
        int historyPages = 1;

        MenuHolder(Type type, UUID owner, UUID victim, List<DeathRecord> records, DeathRecord record, int page,
                   List<KillerEntry> entries, ListFilter filter) {
            this.type = type;
            this.owner = owner;
            this.victim = victim;
            this.records = records;
            this.record = record;
            this.page = page;
            this.entries = entries;
            this.filter = filter;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    // --- Oyuncu / iade menuleri (kenarlikli, 28 kayit) ---
    private static final int PAGE_SIZE = 28;
    private static final int[] CONTENT_SLOTS = {
            10, 11, 12, 13, 14, 15, 16,
            19, 20, 21, 22, 23, 24, 25,
            28, 29, 30, 31, 32, 33, 34,
            37, 38, 39, 40, 41, 42, 43
    };
    private static final int[] SLOT_INDEX = new int[54];

    static {
        Arrays.fill(SLOT_INDEX, -1);
        for (int i = 0; i < CONTENT_SLOTS.length; i++) {
            SLOT_INDEX[CONTENT_SLOTS[i]] = i;
        }
    }

    private static final int SLOT_PREV = 45;
    private static final int SLOT_CLOSE = 49;
    private static final int SLOT_NEXT = 53;
    private static final int SLOT_APPROVE = 45;
    private static final int SLOT_TELEPORT = 49;
    private static final int SLOT_DETAIL_CLOSE = 53;

    // --- Yetkili menusu: ust 5 satir (45 slot) kafa, alt satir dugmeler ---
    private static final int STAFF_PAGE_SIZE = 45;
    private static final int STAFF_PREV = 45;
    private static final int STAFF_FILTER = 48;
    private static final int STAFF_CLOSE = 49;
    private static final int STAFF_REFRESH = 50;
    private static final int STAFF_NEXT = 53;
    private static final int STAFF_STATS = 46;
    private static final int STAFF_HISTORY = 47;
    private static final int STAFF_SETTINGS = 51;

    // --- Detay menusu: olum bilgisi dugmesi ---
    private static final int SLOT_DETAIL_INFO = 47;

    // --- Iade gecmisi menusu: ust 5 satir kayit, alt satir dugmeler ---
    private static final int HISTORY_PAGE_SIZE = 45;
    private static final int HISTORY_PREV = 45;
    private static final int HISTORY_BACK = 48;
    private static final int HISTORY_CLOSE = 49;
    private static final int HISTORY_STATS = 50;
    private static final int HISTORY_NEXT = 53;

    // --- Istatistik menusu (27 slot) ---
    private static final int STATS_RECORDS = 10;
    private static final int STATS_KILLERS = 12;
    private static final int STATS_TOP = 14;
    private static final int STATS_HISTORY = 16;
    private static final int STATS_BACK = 22;
    private static final int STATS_CLOSE = 26;

    // --- Ayarlar menusu (54 slot) ---
    private static final int SET_INFO = 4;
    private static final int SET_HEADER_PROTECT = 9;
    private static final int SET_HEADER_FEATURES = 36;
    private static final int SET_BACK = 45;
    private static final int SET_CLOSE = 49;

    /** Kilitli kayitta onayin ikinci kez dogrulanmasi icin taninan sure. */
    private static final int CONFIRM_SECONDS = 15;

    private enum Kind { BOOL, MODE, SCOPE, INT }

    /** Ayarlar menusundeki bir dugme: hangi slot, hangi config yolu, ne tur deger. */
    private static final class SettingDef {
        final int slot;
        final String id;
        final String path;
        final Kind kind;
        final Material icon;
        final int min;
        final int max;
        final int step;

        SettingDef(int slot, String id, String path, Kind kind, Material icon, int min, int max, int step) {
            this.slot = slot;
            this.id = id;
            this.path = path;
            this.kind = kind;
            this.icon = icon;
            this.min = min;
            this.max = max;
            this.step = step;
        }
    }

    private static final SettingDef[] SETTING_DEFS = {
            new SettingDef(10, "ip-aktif", "ip-korumasi.aktif", Kind.BOOL, Material.ENDER_EYE, 0, 0, 0),
            new SettingDef(11, "ip-mod", "ip-korumasi.mod", Kind.MODE, Material.LEVER, 0, 0, 0),
            new SettingDef(19, "ardarda-aktif", "ardarda-koruma.aktif", Kind.BOOL, Material.SKELETON_SKULL, 0, 0, 0),
            new SettingDef(20, "ardarda-mod", "ardarda-koruma.mod", Kind.MODE, Material.LEVER, 0, 0, 0),
            new SettingDef(21, "ardarda-esik", "ardarda-koruma.esik", Kind.INT, Material.REPEATER, 2, 50, 1),
            new SettingDef(22, "ardarda-pencere", "ardarda-koruma.pencere-dakika", Kind.INT, Material.CLOCK, 1, 1440, 5),
            new SettingDef(23, "ardarda-kapsam", "ardarda-koruma.kapsam", Kind.SCOPE, Material.PLAYER_HEAD, 0, 0, 0),
            new SettingDef(37, "olum-bilgisi", "olum-bilgisi.aktif", Kind.BOOL, Material.BOOK, 0, 0, 0),
            new SettingDef(38, "giris-hatirlatma", "giris-hatirlatma.aktif", Kind.BOOL, Material.BELL, 0, 0, 0),
            new SettingDef(39, "yetkili-bildirimi", "yetkili-bildirimi.aktif", Kind.BOOL, Material.NOTE_BLOCK, 0, 0, 0),
            new SettingDef(40, "gecmis", "gecmis.aktif", Kind.BOOL, Material.WRITABLE_BOOK, 0, 0, 0),
            new SettingDef(41, "sesler", "sesler.aktif", Kind.BOOL, Material.JUKEBOX, 0, 0, 0),
            new SettingDef(42, "roseac", "ban-sistemi.roseac", Kind.BOOL, Material.IRON_SWORD, 0, 0, 0)
    };

    /** Kilitli bir kaydi onaylamak isteyen yetkilinin bekleyen dogrulamasi. */
    private static final class Confirm {
        final DeathRecord record;
        final long expires;

        Confirm(DeathRecord record, long expires) {
            this.record = record;
            this.expires = expires;
        }
    }

    private final Iade plugin;
    /** Yetkili -> kilitli kayit icin bekleyen ikinci tiklama dogrulamasi. */
    private final Map<UUID, Confirm> confirms = new ConcurrentHashMap<UUID, Confirm>();
    /** Oyuncunun su an acik olan yetkili menusu (arka plan kontrolu bitince yeniden acilsin mi diye). */
    private final Map<UUID, MenuHolder> staffOpen = new ConcurrentHashMap<UUID, MenuHolder>();
    /** Ban kontrolu suren yetkililer (cift tiklamayi engeller). */
    private final Set<UUID> checking = ConcurrentHashMap.newKeySet();

    public Menus(Iade plugin) {
        this.plugin = plugin;
    }

    // ------------------------------------------------------------------------------------
    // Acma: oyuncu / iade menuleri
    // ------------------------------------------------------------------------------------

    public void openDeathList(Player player, int page) {
        openList(player, Type.DEATH_LIST, player.getUniqueId(), page);
    }

    public void openClaim(Player player, int page) {
        openList(player, Type.CLAIM, player.getUniqueId(), page);
    }

    public void openAdminList(Player admin, UUID victim, int page) {
        openList(admin, Type.ADMIN_LIST, victim, page);
    }

    private void openList(Player viewer, Type type, UUID victim, int requestedPage) {
        openList(viewer, type, victim, requestedPage, Sounds.MENU_AC);
    }

    private void openList(Player viewer, Type type, UUID victim, int requestedPage, String sound) {
        Settings s = plugin.getSettings();
        Messages m = plugin.getMessages();

        List<DeathRecord> list = collect(type, victim);
        int total = totalPages(list.size(), PAGE_SIZE);
        int page = Math.max(0, Math.min(requestedPage, total - 1));

        String title;
        if (type == Type.CLAIM) {
            title = m.get("iade-al-gui-baslik");
        } else if (type == Type.ADMIN_LIST) {
            title = m.get("iadever-list-gui-baslik", "%oyuncu%",
                    victimName(victim, list.isEmpty() ? null : list.get(0)));
        } else {
            title = Text.color(s.guiBaslik);
        }

        MenuHolder holder = new MenuHolder(type, viewer.getUniqueId(), victim, list, null, page, null, null);
        Inventory inv = Bukkit.createInventory(holder, 54, Text.title(title));
        holder.inventory = inv;

        ItemStack glass = glass();
        for (int i = 0; i < 54; i++) {
            if (SLOT_INDEX[i] < 0) {
                inv.setItem(i, glass);
            }
        }

        if (list.isEmpty()) {
            inv.setItem(31, simple(Material.BARRIER, m.get("kayit-yok-baslik"), m.list("kayit-yok-lore")));
        } else {
            int from = page * PAGE_SIZE;
            int to = Math.min(list.size(), from + PAGE_SIZE);
            for (int i = from; i < to; i++) {
                inv.setItem(CONTENT_SLOTS[i - from], buildEntry(type, list.get(i), victim));
            }
        }

        inv.setItem(SLOT_CLOSE, simple(Material.BARRIER, m.get("kapat-buton"), m.list("kapat-lore")));
        String pageStr = String.valueOf(page + 1);
        String totalStr = String.valueOf(total);
        if (page > 0) {
            inv.setItem(SLOT_PREV, simple(Material.ARROW, m.get("onceki-sayfa"),
                    m.list("sayfa-lore", "%sayfa%", pageStr, "%toplam%", totalStr)));
        }
        if (page < total - 1) {
            inv.setItem(SLOT_NEXT, simple(Material.ARROW, m.get("sonraki-sayfa"),
                    m.list("sayfa-lore", "%sayfa%", pageStr, "%toplam%", totalStr)));
        }

        viewer.openInventory(inv);
        Sounds.play(plugin, viewer, sound);
    }

    private void openDetail(final Player admin, final UUID victim, final DeathRecord rec) {
        plugin.loadInventoryAsync(rec, new Consumer<Iade.InventoryData>() {
            @Override
            public void accept(Iade.InventoryData read) {
                if (!admin.isOnline()) {
                    return;
                }
                if (read.failed) {
                    admin.sendMessage(plugin.getMessages().get("envanter-okunamadi"));
                    Sounds.play(plugin, admin, Sounds.HATA);
                    return;
                }
                openDetailMenu(admin, victim, rec, read.data);
            }
        });
    }

    private void openDetailMenu(Player admin, UUID victim, DeathRecord rec, String data) {
        Messages m = plugin.getMessages();
        MenuHolder holder = new MenuHolder(Type.ADMIN_DETAIL, admin.getUniqueId(), victim, null, rec, 0, null, null);
        String title = m.get("iade-detay-gui-baslik", "%oyuncu%", victimName(victim, rec));
        Inventory inv = Bukkit.createInventory(holder, 54, Text.title(title));
        holder.inventory = inv;

        // Kayitli envanter: 0-35 canta, 36-39 zirh, 40 sol el
        try {
            ItemStack[] items = ItemSerializer.fromBase64(data);
            for (int i = 0; i < items.length && i <= 40; i++) {
                if (items[i] != null) {
                    inv.setItem(i, items[i]);
                }
            }
        } catch (Throwable t) {
            plugin.getLogger().log(Level.WARNING, "Kayitli envanter okunamadi (id=" + rec.id + ")", t);
        }

        ItemStack glass = glass();
        for (int i = 41; i < 54; i++) {
            inv.setItem(i, glass);
        }
        Settings st = plugin.getSettings();
        if (rec.isLocked(st) && rec.isStatus(DeathRecord.BEKLENIYOR)) {
            List<String> lockLore = expandReasons(m.list("shulker-kilitli-lore", "%sure%", String.valueOf(CONFIRM_SECONDS)),
                    lockReasons(rec, st));
            inv.setItem(SLOT_APPROVE, simple(Material.ORANGE_SHULKER_BOX, m.get("shulker-kilitli-buton"), lockLore));
        } else {
            inv.setItem(SLOT_APPROVE, simple(Material.SHULKER_BOX, m.get("shulker-ver-buton"), m.list("shulker-ver-lore")));
        }
        if (rec.dunya != null) {
            inv.setItem(SLOT_TELEPORT, simple(Material.COMPASS, m.get("isinlan-buton"),
                    m.list("isinlan-lore", "%dunya%", rec.dunya,
                            "%x%", String.valueOf((int) rec.x),
                            "%y%", String.valueOf((int) rec.y),
                            "%z%", String.valueOf((int) rec.z))));
        } else {
            inv.setItem(SLOT_TELEPORT, simple(Material.BARRIER, m.get("konum-kaydi-yok"), new ArrayList<String>()));
        }
        inv.setItem(SLOT_DETAIL_CLOSE, simple(Material.BARRIER, m.get("kapat-buton"), m.list("kapat-lore")));

        List<String> info = new ArrayList<String>();
        info.add(m.get("olum-katil", "%katil%", rec.killerName));
        if (!Text.isBlank(rec.reason)) {
            info.add(m.get("olum-sebep", "%sebep%", Text.truncate(rec.reason, 90)));
        }
        info.addAll(infoLines(rec, true));
        inv.setItem(SLOT_DETAIL_INFO, simple(Material.PAPER, m.get("detay-bilgi-buton"), info));

        admin.openInventory(inv);
        Sounds.play(plugin, admin, Sounds.MENU_AC);
    }

    // ------------------------------------------------------------------------------------
    // Acma: yetkili menusu (/olumliste liste)
    // ------------------------------------------------------------------------------------

    /**
     * Listedeki tum katilleri oyuncu kafasiyla gosterir. Ilk slotlar en yakin ban yiyen oyunculardir;
     * sonra henuz banli isaretlenmemis takip edilen katiller gelir. Kafanin uzerine gelince ban sebebi,
     * banlayan, sure ve silinme zamani gorulur.
     */
    public void openStaffList(Player viewer, ListFilter filter, int requestedPage) {
        openStaffList(viewer, filter, requestedPage, Sounds.MENU_AC);
    }

    private void openStaffList(Player viewer, ListFilter filter, int requestedPage, String sound) {
        Settings s = plugin.getSettings();
        Messages m = plugin.getMessages();

        List<KillerEntry> entries = KillerEntry.build(plugin, filter, s.listeYenidenEskiye);
        int total = totalPages(entries.size(), STAFF_PAGE_SIZE);
        int page = Math.max(0, Math.min(requestedPage, total - 1));
        String pageStr = String.valueOf(page + 1);
        String totalStr = String.valueOf(total);

        String title = Text.title(Text.replace(Text.color(s.listeBaslik),
                "%sayfa%", pageStr, "%toplam%", totalStr,
                "%filtre%", filterName(filter), "%adet%", String.valueOf(entries.size())));

        MenuHolder holder = new MenuHolder(Type.STAFF_LIST, viewer.getUniqueId(), null, null, null, page, entries, filter);
        Inventory inv = Bukkit.createInventory(holder, 54, title);
        holder.inventory = inv;

        // Slot 0'dan baslayarak: en yakin ban en solda / en ustte
        int from = page * STAFF_PAGE_SIZE;
        int to = Math.min(entries.size(), from + STAFF_PAGE_SIZE);
        for (int i = from; i < to; i++) {
            inv.setItem(i - from, buildStaffHead(entries.get(i)));
        }
        if (entries.isEmpty()) {
            inv.setItem(22, simple(Material.BARRIER, m.get("liste-bos-baslik"), m.list("liste-bos-lore")));
        }

        ItemStack glass = glass();
        for (int i = STAFF_PAGE_SIZE; i < 54; i++) {
            inv.setItem(i, glass);
        }
        if (page > 0) {
            inv.setItem(STAFF_PREV, simple(Material.ARROW, m.get("onceki-sayfa"),
                    m.list("sayfa-lore", "%sayfa%", pageStr, "%toplam%", totalStr)));
        }
        if (page < total - 1) {
            inv.setItem(STAFF_NEXT, simple(Material.ARROW, m.get("sonraki-sayfa"),
                    m.list("sayfa-lore", "%sayfa%", pageStr, "%toplam%", totalStr)));
        }
        inv.setItem(STAFF_FILTER, simple(Material.HOPPER, m.get("filtre-buton", "%filtre%", filterName(filter)),
                m.list("filtre-lore", "%adet%", String.valueOf(entries.size()),
                        "%sonraki%", filterName(filter.next()))));
        inv.setItem(STAFF_CLOSE, simple(Material.BARRIER, m.get("kapat-buton"), m.list("kapat-lore")));
        inv.setItem(STAFF_REFRESH, simple(Material.CLOCK, m.get("yenile-buton"), m.list("yenile-lore")));
        inv.setItem(STAFF_STATS, simple(Material.NETHER_STAR, m.get("istatistik-buton"), m.list("istatistik-buton-lore")));
        if (s.gecmisAktif) {
            inv.setItem(STAFF_HISTORY, simple(Material.BOOK, m.get("gecmis-buton"),
                    m.list("gecmis-buton-lore", "%gun%", String.valueOf(s.gecmisSaklamaGun))));
        }
        if (viewer.hasPermission(CommandManager.PERM_AYARLAR)) {
            inv.setItem(STAFF_SETTINGS, simple(Material.COMPASS, m.get("ayarlar-buton"), m.list("ayarlar-buton-lore")));
        }

        viewer.openInventory(inv);
        staffOpen.put(viewer.getUniqueId(), holder);
        Sounds.play(plugin, viewer, sound);
    }

    private ItemStack buildStaffHead(KillerEntry e) {
        Settings s = plugin.getSettings();
        Messages m = plugin.getMessages();
        long now = System.currentTimeMillis();

        ItemStack head = new ItemStack(Material.PLAYER_HEAD);
        ItemMeta im = head.getItemMeta();
        if (!(im instanceof SkullMeta)) {
            return head;
        }
        SkullMeta sm = (SkullMeta) im;
        if (e.uuid != null) {
            try {
                sm.setOwningPlayer(Bukkit.getOfflinePlayer(e.uuid));
            } catch (Throwable ignored) {
                // kafa dokusu ayarlanamazsa duz kafa gosterilir
            }
        }

        String unknown = m.get("bilinmiyor");
        sm.setDisplayName(m.get(e.banned ? "liste-kafa-baslik-banli" : "liste-kafa-baslik-banlisiz",
                "%oyuncu%", e.name));
        String[] values = {
                "%oyuncu%", e.name,
                "%sebep%", orElse(Text.truncate(e.reason, 90), unknown),
                "%banlayan%", orElse(e.banner, unknown),
                "%sure%", durationText(e, now),
                "%ban_tarihi%", e.banned ? s.formatShort(e.banTime) : unknown,
                "%kaynak%", sourceName(e.source),
                "%olum_sayisi%", String.valueOf(e.kills),
                "%kurbanlar%", victimsText(e),
                "%son_olum%", s.formatShort(e.lastDeath),
                "%bekleyen%", String.valueOf(e.pending),
                "%onayli%", String.valueOf(e.approved),
                "%alinan%", String.valueOf(e.taken),
                "%silinme%", s.formatShort(e.removeAt),
                "%silinme_kalan%", remaining(e.removeAt - now)
        };
        String loreKey = e.banned ? "liste-kafa-lore-banli" : "liste-kafa-lore-banlisiz";
        List<String> lore = m.list(loreKey, values);
        List<String> extra = new ArrayList<String>();
        if (e.latest != null) {
            List<String> details = infoLines(e.latest, false);
            if (!details.isEmpty()) {
                extra.add(m.get("liste-kafa-olum-baslik"));
                extra.addAll(details);
            }
        }
        if (e.sameIp > 0) {
            extra.add(m.get("liste-kafa-ip-uyari", "%adet%", String.valueOf(e.sameIp)));
        }
        if (e.ardarda > 0) {
            extra.add(m.get("liste-kafa-ardarda-uyari", "%adet%", String.valueOf(e.ardarda)));
        }
        insertAfter(lore, m.list(loreKey), "%son_olum%", extra);
        sm.setLore(lore);
        head.setItemMeta(sm);
        return head;
    }

    /**
     * Olum bilgisi satirlari (silah, olum turu, mesafe, istege bagli ayni IP uyarisi). Bilinmeyen bilgi satiri
     * yazilmaz; eski kayitlarda hicbiri olmayabilir.
     */
    private List<String> infoLines(DeathRecord r, boolean withIpWarning) {
        Messages m = plugin.getMessages();
        List<String> out = new ArrayList<String>();
        String weapon = DeathInfo.weaponText(m, r.weapon);
        if (weapon != null) {
            out.add(m.get("olum-silah", "%silah%", weapon));
        }
        String cause = DeathInfo.causeText(m, r.damageCause);
        if (cause != null) {
            out.add(m.get("olum-tur", "%tur%", cause));
        }
        String dist = DeathInfo.distanceText(r.distance);
        if (dist != null) {
            out.add(m.get("olum-mesafe", "%mesafe%", dist));
        }
        if (withIpWarning && r.sameIp) {
            out.add(m.get("olum-ip-uyari"));
        }
        if (withIpWarning && r.ardarda > 0) {
            out.add(m.get("olum-ardarda-uyari", "%adet%", String.valueOf(r.ardarda)));
        }
        if (withIpWarning && r.isStatus(DeathRecord.BEKLENIYOR) && r.isLocked(plugin.getSettings())) {
            out.add(m.get("olum-kilit-uyari"));
        }
        return out;
    }

    /** Kaydin neden kilitli oldugunu anlatan renkli satirlar. */
    private List<String> lockReasons(DeathRecord r, Settings s) {
        Messages m = plugin.getMessages();
        List<String> out = new ArrayList<String>();
        if (s.ipKorumasiAktif && s.ipKilitle && r.sameIp) {
            out.add(m.get("kilit-neden-ip"));
        }
        if (s.ardardaAktif && s.ardardaKilitle && r.ardarda > 0) {
            out.add(m.get("kilit-neden-ardarda", "%adet%", String.valueOf(r.ardarda),
                    "%dakika%", String.valueOf(s.ardardaPencereDakika)));
        }
        return out;
    }

    /** Kisa, tek satirlik neden ozeti ("ard arda oldurme, ayni IP"). */
    private String lockSummary(DeathRecord r, Settings s) {
        Messages m = plugin.getMessages();
        List<String> parts = new ArrayList<String>();
        if (s.ipKorumasiAktif && s.ipKilitle && r.sameIp) {
            parts.add(m.get("kilit-neden-ip-ozet"));
        }
        if (s.ardardaAktif && s.ardardaKilitle && r.ardarda > 0) {
            parts.add(m.get("kilit-neden-ardarda-ozet"));
        }
        return String.join(", ", parts);
    }

    /** Lore'daki %nedenler% satirini neden satirlariyla degistirir (neden yoksa satir kaldirilir). */
    private static List<String> expandReasons(List<String> lore, List<String> reasons) {
        List<String> out = new ArrayList<String>();
        for (String line : lore) {
            if (line.contains("%nedenler%")) {
                out.addAll(reasons);
            } else {
                out.add(line);
            }
        }
        return out;
    }

    /**
     * extra satirlarini, sablonda "marker" iceren satirin hemen altina ekler (sablon bulunamazsa sona).
     * lore ve template ayni sirada/uzunlukta olmalidir (ikisi de ayni listeden uretilir).
     */
    private static void insertAfter(List<String> lore, List<String> template, String marker, List<String> extra) {
        if (extra.isEmpty()) {
            return;
        }
        int at = -1;
        for (int i = 0; i < template.size() && i < lore.size(); i++) {
            if (template.get(i).contains(marker)) {
                at = i;
                break;
            }
        }
        if (at < 0) {
            lore.addAll(extra);
        } else {
            lore.addAll(at + 1, extra);
        }
    }

    private String filterName(ListFilter filter) {
        Messages m = plugin.getMessages();
        switch (filter) {
            case BANLI:
                return m.get("filtre-banli");
            case BANLISIZ:
                return m.get("filtre-banlisiz");
            default:
                return m.get("filtre-tumu");
        }
    }

    private String durationText(KillerEntry e, long now) {
        Messages m = plugin.getMessages();
        Settings s = plugin.getSettings();
        if (!e.banned) {
            return m.get("bilinmiyor");
        }
        if (e.banExpiry == 0L) {
            return m.get("ban-sure-kalici");
        }
        if (e.banExpiry > 0L) {
            String until = s.formatShort(e.banExpiry);
            if (e.banExpiry > now) {
                return m.get("ban-sure-gecici", "%bitis%", until, "%kalan%", remaining(e.banExpiry - now));
            }
            return m.get("ban-sure-doldu", "%bitis%", until);
        }
        if (!Text.isBlank(e.durationText)) {
            return m.get("ban-sure-metin", "%sure%", e.durationText);
        }
        return m.get("ban-sure-bilinmiyor");
    }

    /** "2g 5s", "3s 20dk", "12dk" bicimi; birimler messages.yml'den gelir. */
    String remaining(long millis) {
        Messages m = plugin.getMessages();
        return Text.duration(millis, m.get("birim-gun"), m.get("birim-saat"), m.get("birim-dakika"),
                m.get("kalan-az"));
    }

    private String sourceName(String source) {
        Messages m = plugin.getMessages();
        if (Text.isBlank(source)) {
            return m.get("bilinmiyor");
        }
        if (DeathRecord.KAYNAK_KOMUT.equals(source)) {
            return m.get("kaynak-komut");
        }
        if (DeathRecord.KAYNAK_GIRIS.equals(source)) {
            return m.get("kaynak-giris");
        }
        if (DeathRecord.KAYNAK_MANUEL.equals(source)) {
            return m.get("kaynak-manuel");
        }
        return source;
    }

    private String victimsText(KillerEntry e) {
        int limit = plugin.getSettings().listeKurbanSiniri;
        if (limit <= 0 || e.victims.isEmpty()) {
            return "-";
        }
        StringBuilder sb = new StringBuilder();
        int shown = Math.min(limit, e.victims.size());
        for (int i = 0; i < shown; i++) {
            if (i > 0) {
                sb.append(", ");
            }
            sb.append(e.victims.get(i));
        }
        int rest = e.victims.size() - shown;
        if (rest > 0) {
            sb.append(' ').append(plugin.getMessages().get("kurban-fazla", "%adet%", String.valueOf(rest)));
        }
        return sb.toString();
    }

    private static String orElse(String value, String fallback) {
        return Text.isBlank(value) ? fallback : value;
    }

    // ------------------------------------------------------------------------------------
    // Liste hazirlama
    // ------------------------------------------------------------------------------------

    private List<DeathRecord> collect(Type type, UUID victim) {
        List<DeathRecord> out = new ArrayList<DeathRecord>();
        List<DeathRecord> src = plugin.getDeathStorage().get(victim);
        if (src != null) {
            for (DeathRecord r : src) {
                if (!r.banned || plugin.isExpired(r)) {
                    continue;
                }
                if (type == Type.CLAIM && !r.isStatus(DeathRecord.VERILDI)) {
                    continue;
                }
                out.add(r);
            }
        }
        Collections.sort(out, new Comparator<DeathRecord>() {
            @Override
            public int compare(DeathRecord a, DeathRecord b) {
                return Long.compare(b.timestamp, a.timestamp);
            }
        });
        return out;
    }

    private static int totalPages(int size, int perPage) {
        return Math.max(1, (size + perPage - 1) / perPage);
    }

    private ItemStack buildEntry(Type type, DeathRecord r, UUID victim) {
        Settings s = plugin.getSettings();
        Messages m = plugin.getMessages();
        String date = s.formatShort(r.timestamp);

        if (type == Type.CLAIM) {
            return simple(Material.PURPLE_SHULKER_BOX, m.get("iade-shulker-adi", "%tarih%", date),
                    m.list("claim-item-lore", "%katil%", r.killerName, "%sebep%", r.reason));
        }

        if (type == Type.ADMIN_LIST) {
            ItemStack head = new ItemStack(Material.PLAYER_HEAD);
            ItemMeta im = head.getItemMeta();
            if (im instanceof SkullMeta) {
                SkullMeta sm = (SkullMeta) im;
                try {
                    sm.setOwningPlayer(Bukkit.getOfflinePlayer(victim));
                } catch (Throwable ignored) {
                    // kafa dokusu ayarlanamazsa duz kafa gosterilir
                }
                sm.setDisplayName(m.get("admin-kafa-baslik", "%tarih%", date));
                List<String> lore = m.list("admin-kafa-lore", "%katil%", r.killerName, "%sebep%", r.reason,
                        "%iade%", statusText(r));
                insertAfter(lore, m.list("admin-kafa-lore"), "%iade%", infoLines(r, true));
                sm.setLore(lore);
                head.setItemMeta(sm);
            }
            return head;
        }

        // DEATH_LIST: kagit
        ItemStack paper = new ItemStack(Material.PAPER);
        ItemMeta meta = paper.getItemMeta();
        if (meta != null) {
            meta.setDisplayName(Text.replace(Text.color(s.kagitAdi), "%katil%", r.killerName));
            List<String> lore = new ArrayList<String>();
            for (String line : s.loreMesajlari) {
                lore.add(Text.replace(Text.color(line), "%sebep%", r.reason, "%tarih%", date,
                        "%iade%", statusText(r), "%katil%", r.killerName));
            }
            meta.setLore(lore);
            paper.setItemMeta(meta);
        }
        return paper;
    }

    private String statusText(DeathRecord r) {
        Messages m = plugin.getMessages();
        if (r.isStatus(DeathRecord.BEKLENIYOR) && r.isLocked(plugin.getSettings())) {
            return m.get("iade-inceleme-text");
        }
        if (r.isStatus(DeathRecord.VERILDI)) {
            return m.get("iade-verildi-text");
        }
        if (r.isStatus(DeathRecord.ALINDI)) {
            return m.get("iade-alindi-text");
        }
        return m.get("iade-bekleniyor-text");
    }

    private String victimName(UUID victim, DeathRecord rec) {
        if (rec != null && rec.victimName != null) {
            return rec.victimName;
        }
        Player online = Bukkit.getPlayer(victim);
        if (online != null) {
            return online.getName();
        }
        try {
            String n = Bukkit.getOfflinePlayer(victim).getName();
            if (n != null) {
                return n;
            }
        } catch (Throwable ignored) {
            // yok say
        }
        return "?";
    }

    private static ItemStack glass() {
        return simple(Material.BLACK_STAINED_GLASS_PANE, " ", null);
    }

    private static ItemStack simple(Material material, String name, List<String> lore) {
        ItemStack item = new ItemStack(material);
        ItemMeta meta = item.getItemMeta();
        if (meta != null) {
            meta.setDisplayName(name);
            if (lore != null && !lore.isEmpty()) {
                meta.setLore(lore);
            }
            item.setItemMeta(meta);
        }
        return item;
    }

    // ------------------------------------------------------------------------------------
    // Tiklama / surukleme / kapatma
    // ------------------------------------------------------------------------------------

    @EventHandler(priority = EventPriority.HIGH)
    public void onClick(InventoryClickEvent event) {
        Inventory top = event.getInventory();
        MenuHolder holder = menuOf(top);
        if (holder == null) {
            return;
        }
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player)) {
            return;
        }
        Player player = (Player) event.getWhoClicked();
        if (!player.getUniqueId().equals(holder.owner)) {
            return;
        }
        int raw = event.getRawSlot();
        if (raw < 0 || raw >= top.getSize()) {
            return;
        }
        try {
            if (holder.type == Type.ADMIN_DETAIL) {
                handleDetailClick(player, holder, raw);
            } else if (holder.type == Type.STAFF_LIST) {
                handleStaffClick(player, holder, raw);
            } else if (holder.type == Type.HISTORY) {
                handleHistoryClick(player, holder, raw);
            } else if (holder.type == Type.STATS) {
                handleStatsClick(player, holder, raw);
            } else if (holder.type == Type.SETTINGS) {
                handleSettingsClick(player, holder, raw, event.isRightClick());
            } else {
                handleListClick(player, holder, raw);
            }
        } catch (Throwable t) {
            plugin.getLogger().log(Level.WARNING, "Menu tiklamasi islenirken hata", t);
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onDrag(InventoryDragEvent event) {
        if (menuOf(event.getInventory()) != null) {
            event.setCancelled(true);
        }
    }

    /**
     * Bizim menumuzse sahibi, degilse null. Sandik gibi blok envanterlerinde getHolder() blogun butun icerigini
     * kopyalar; her tiklamada bunu yapmamak icin once konuma bakilir (menulerin konumu yoktur).
     */
    private static MenuHolder menuOf(Inventory inv) {
        if (inv == null || inv.getLocation() != null) {
            return null;
        }
        InventoryHolder h = inv.getHolder();
        return h instanceof MenuHolder ? (MenuHolder) h : null;
    }

    @EventHandler
    public void onClose(InventoryCloseEvent event) {
        MenuHolder holder = menuOf(event.getInventory());
        if (holder != null) {
            staffOpen.remove(event.getPlayer().getUniqueId(), holder);
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        staffOpen.remove(id);
        checking.remove(id);
        confirms.remove(id);
    }

    private void handleListClick(Player player, MenuHolder holder, int raw) {
        if (holder.type == Type.ADMIN_LIST && !mayRefund(player)) {
            return;
        }
        if (raw == SLOT_CLOSE) {
            closeLater(player);
            return;
        }
        int total = totalPages(holder.records.size(), PAGE_SIZE);
        if (raw == SLOT_PREV && holder.page > 0) {
            reopenLater(player, holder, holder.page - 1);
            return;
        }
        if (raw == SLOT_NEXT && holder.page < total - 1) {
            reopenLater(player, holder, holder.page + 1);
            return;
        }
        int idx = SLOT_INDEX[raw];
        if (idx < 0) {
            return;
        }
        int recordIndex = holder.page * PAGE_SIZE + idx;
        if (recordIndex >= holder.records.size()) {
            return;
        }
        DeathRecord rec = holder.records.get(recordIndex);
        if (holder.type == Type.CLAIM) {
            claim(player, rec);
        } else if (holder.type == Type.ADMIN_LIST) {
            openDetail(player, holder.victim, rec);
        }
    }

    /** Menu acikken yetkisi alinan kisi iade onaylayamaz. */
    private boolean mayRefund(Player player) {
        if (player.hasPermission(CommandManager.PERM_IADEVER)) {
            return true;
        }
        player.sendMessage(plugin.getMessages().get("no-permission"));
        Sounds.play(plugin, player, Sounds.HATA);
        closeLater(player);
        return false;
    }

    private void handleDetailClick(Player player, MenuHolder holder, int raw) {
        if (!mayRefund(player)) {
            return;
        }
        if (raw == SLOT_APPROVE) {
            approve(player, holder);
        } else if (raw == SLOT_TELEPORT) {
            teleport(player, holder.record);
        } else if (raw == SLOT_DETAIL_CLOSE) {
            closeLater(player);
        }
    }

    private void handleStaffClick(final Player player, final MenuHolder holder, int raw) {
        if (!player.hasPermission(CommandManager.PERM_LISTE)) {
            player.sendMessage(plugin.getMessages().get("no-permission"));
            Sounds.play(plugin, player, Sounds.HATA);
            closeLater(player);
            return;
        }
        int total = totalPages(holder.entries.size(), STAFF_PAGE_SIZE);
        if (raw == STAFF_CLOSE) {
            closeLater(player);
        } else if (raw == STAFF_STATS) {
            later(new Runnable() {
                @Override
                public void run() {
                    if (player.isOnline()) {
                        openStats(player);
                    }
                }
            });
        } else if (raw == STAFF_SETTINGS && player.hasPermission(CommandManager.PERM_AYARLAR)) {
            later(new Runnable() {
                @Override
                public void run() {
                    if (player.isOnline()) {
                        openSettings(player);
                    }
                }
            });
        } else if (raw == STAFF_HISTORY && plugin.getSettings().gecmisAktif) {
            later(new Runnable() {
                @Override
                public void run() {
                    if (player.isOnline()) {
                        openHistory(player, 0);
                    }
                }
            });
        } else if (raw == STAFF_PREV && holder.page > 0) {
            reopenStaffLater(player, holder.filter, holder.page - 1);
        } else if (raw == STAFF_NEXT && holder.page < total - 1) {
            reopenStaffLater(player, holder.filter, holder.page + 1);
        } else if (raw == STAFF_FILTER) {
            reopenStaffLater(player, holder.filter.next(), 0);
        } else if (raw == STAFF_REFRESH) {
            if (checking.add(player.getUniqueId())) {
                player.sendMessage(plugin.getMessages().get("liste-yenileniyor"));
                runCheck(player, holder, new CheckStarter() {
                    @Override
                    public void start(Runnable after) {
                        plugin.getBanService().refreshAll(after);
                    }
                });
            }
        } else if (raw >= 0 && raw < STAFF_PAGE_SIZE) {
            int index = holder.page * STAFF_PAGE_SIZE + raw;
            if (index < holder.entries.size() && checking.add(player.getUniqueId())) {
                KillerEntry entry = holder.entries.get(index);
                final BanTarget target = new BanTarget(entry.uuid, entry.name);
                runCheck(player, holder, new CheckStarter() {
                    @Override
                    public void start(Runnable after) {
                        plugin.getBanService().recheck(target, after);
                    }
                });
            }
        }
    }

    private interface CheckStarter {
        void start(Runnable after);
    }

    /** Ban kontrolunu baslatir; bitince (menu hala aciksa) ayni sayfayi guncel verilerle yeniden acar. */
    private void runCheck(final Player player, final MenuHolder holder, CheckStarter starter) {
        final UUID id = player.getUniqueId();
        Runnable after = new Runnable() {
            @Override
            public void run() {
                checking.remove(id);
                if (player.isOnline() && staffOpen.get(id) == holder) {
                    openStaffList(player, holder.filter, holder.page, Sounds.SAYFA);
                }
            }
        };
        try {
            starter.start(after);
        } catch (Throwable t) {
            checking.remove(id);
            plugin.getLogger().log(Level.WARNING, "Ban kontrolu baslatilamadi", t);
        }
    }

    // ------------------------------------------------------------------------------------
    // Iade gecmisi menusu
    // ------------------------------------------------------------------------------------

    /** Gecmisin bir sayfasini (en yeni once) veritabanindan okuyup acar. Okuma arka planda yapilir. */
    public void openHistory(Player viewer, int page) {
        openHistory(viewer, page, Sounds.MENU_AC);
    }

    private void openHistory(final Player viewer, int page, final String sound) {
        plugin.loadHistoryPage(page, HISTORY_PAGE_SIZE, new Consumer<Iade.HistoryPage>() {
            @Override
            public void accept(Iade.HistoryPage hp) {
                if (viewer.isOnline()) {
                    showHistory(viewer, hp, sound);
                }
            }
        });
    }

    private void showHistory(Player viewer, Iade.HistoryPage hp, String sound) {
        Settings s = plugin.getSettings();
        Messages m = plugin.getMessages();
        String pageStr = String.valueOf(hp.page + 1);
        String totalStr = String.valueOf(hp.pages);

        MenuHolder holder = new MenuHolder(Type.HISTORY, viewer.getUniqueId(), null, null, null, hp.page, null, null);
        holder.historyPages = hp.pages;
        Inventory inv = Bukkit.createInventory(holder, 54,
                Text.title(m.get("gecmis-baslik", "%sayfa%", pageStr, "%toplam%", totalStr)));
        holder.inventory = inv;

        for (int i = 0; i < hp.entries.size() && i < HISTORY_PAGE_SIZE; i++) {
            inv.setItem(i, buildHistoryItem(hp.entries.get(i)));
        }
        if (hp.entries.isEmpty()) {
            inv.setItem(22, simple(Material.BARRIER, m.get("gecmis-bos-baslik"), m.list("gecmis-bos-lore")));
        }

        ItemStack glass = glass();
        for (int i = HISTORY_PAGE_SIZE; i < 54; i++) {
            inv.setItem(i, glass);
        }
        if (hp.page > 0) {
            inv.setItem(HISTORY_PREV, simple(Material.ARROW, m.get("onceki-sayfa"),
                    m.list("sayfa-lore", "%sayfa%", pageStr, "%toplam%", totalStr)));
        }
        if (hp.page < hp.pages - 1) {
            inv.setItem(HISTORY_NEXT, simple(Material.ARROW, m.get("sonraki-sayfa"),
                    m.list("sayfa-lore", "%sayfa%", pageStr, "%toplam%", totalStr)));
        }
        inv.setItem(HISTORY_BACK, simple(Material.ARROW, m.get("gecmis-geri-buton"), m.list("gecmis-geri-lore")));
        inv.setItem(HISTORY_CLOSE, simple(Material.BARRIER, m.get("kapat-buton"), m.list("kapat-lore")));
        inv.setItem(HISTORY_STATS, simple(Material.NETHER_STAR, m.get("istatistik-buton"), m.list("istatistik-buton-lore")));

        viewer.openInventory(inv);
        Sounds.play(plugin, viewer, sound);
    }

    private ItemStack buildHistoryItem(HistoryEntry e) {
        Settings s = plugin.getSettings();
        Messages m = plugin.getMessages();
        String time = s.formatShort(e.time);
        Material material;
        String title;
        if (HistoryEntry.ONAY.equals(e.action)) {
            material = Material.EMERALD;
            title = m.get("gecmis-onay-baslik", "%zaman%", time);
        } else if (HistoryEntry.ALINDI.equals(e.action)) {
            material = Material.CHEST;
            title = m.get("gecmis-alindi-baslik", "%zaman%", time);
        } else {
            material = Material.BARRIER;
            title = m.get("gecmis-sil-baslik", "%zaman%", time);
        }
        String unknown = m.get("bilinmiyor");
        String actor;
        if (HistoryEntry.ALINDI.equals(e.action)) {
            actor = m.get("gecmis-yetkili-oyuncu");
        } else {
            actor = Text.isBlank(e.actor) ? m.get("gecmis-yetkili-yok") : e.actor;
        }
        boolean deletion = HistoryEntry.SIL.equals(e.action);
        List<String> lore = new ArrayList<String>();
        for (String line : m.list("gecmis-lore")) {
            if (deletion && line.contains("%esya%")) {
                continue; // silinen kayitta esya sayisi tutulmaz
            }
            lore.add(Text.replace(line,
                    "%kurban%", orElse(e.victimName, unknown),
                    "%katil%", orElse(e.killerName, unknown),
                    "%yetkili%", actor,
                    "%esya%", String.valueOf(e.itemCount),
                    "%olum_zamani%", e.deathTime > 0 ? s.formatShort(e.deathTime) : unknown));
        }
        if (e.sameIp) {
            lore.add(m.get("gecmis-ip-satir"));
        }
        if (e.ardarda > 0) {
            lore.add(m.get("gecmis-ardarda-satir"));
        }
        return simple(material, title, lore);
    }

    private void handleHistoryClick(final Player player, final MenuHolder holder, int raw) {
        if (!player.hasPermission(CommandManager.PERM_LISTE)) {
            player.sendMessage(plugin.getMessages().get("no-permission"));
            Sounds.play(plugin, player, Sounds.HATA);
            closeLater(player);
            return;
        }
        if (raw == HISTORY_CLOSE) {
            closeLater(player);
        } else if (raw == HISTORY_PREV && holder.page > 0) {
            historyLater(player, holder.page - 1);
        } else if (raw == HISTORY_NEXT && holder.page < holder.historyPages - 1) {
            historyLater(player, holder.page + 1);
        } else if (raw == HISTORY_BACK) {
            later(new Runnable() {
                @Override
                public void run() {
                    if (player.isOnline()) {
                        openStaffList(player, plugin.getSettings().listeFiltre, 0);
                    }
                }
            });
        } else if (raw == HISTORY_STATS) {
            later(new Runnable() {
                @Override
                public void run() {
                    if (player.isOnline()) {
                        openStats(player);
                    }
                }
            });
        }
    }

    private void historyLater(final Player player, final int page) {
        later(new Runnable() {
            @Override
            public void run() {
                if (player.isOnline()) {
                    openHistory(player, page, Sounds.SAYFA);
                }
            }
        });
    }

    // ------------------------------------------------------------------------------------
    // Istatistik menusu
    // ------------------------------------------------------------------------------------

    /**
     * Istatistik ekrani. Kayit/katil sayilari bellekteki canli kayitlardan (anlik), gecmis toplamlari ve
     * ortalama onay suresi veritabanindan (arka planda) hesaplanir.
     */
    public void openStats(final Player viewer) {
        final List<KillerEntry> entries = KillerEntry.build(plugin, ListFilter.TUMU, true);
        if (!plugin.getSettings().gecmisAktif) {
            showStats(viewer, entries, null);
            return;
        }
        plugin.loadHistoryStats(new Consumer<HistoryStats>() {
            @Override
            public void accept(HistoryStats hs) {
                if (viewer.isOnline()) {
                    showStats(viewer, entries, hs);
                }
            }
        });
    }

    private void showStats(Player viewer, List<KillerEntry> entries, HistoryStats hs) {
        Settings s = plugin.getSettings();
        Messages m = plugin.getMessages();

        int records = 0;
        int pending = 0;
        int approved = 0;
        int taken = 0;
        int sameIp = 0;
        int chain = 0;
        int bannedKillers = 0;
        Set<String> victims = new java.util.HashSet<String>();
        for (KillerEntry e : entries) {
            records += e.kills;
            pending += e.pending;
            approved += e.approved;
            taken += e.taken;
            sameIp += e.sameIp;
            chain += e.ardarda;
            if (e.banned) {
                bannedKillers++;
            }
            for (String v : e.victims) {
                victims.add(v.toLowerCase(java.util.Locale.ROOT));
            }
        }

        List<KillerEntry> top = new ArrayList<KillerEntry>(entries);
        Collections.sort(top, new Comparator<KillerEntry>() {
            @Override
            public int compare(KillerEntry a, KillerEntry b) {
                int c = Integer.compare(b.victims.size(), a.victims.size());
                if (c == 0) {
                    c = Integer.compare(b.kills, a.kills);
                }
                if (c == 0) {
                    c = a.name.compareToIgnoreCase(b.name);
                }
                return c;
            }
        });

        MenuHolder holder = new MenuHolder(Type.STATS, viewer.getUniqueId(), null, null, null, 0, null, null);
        Inventory inv = Bukkit.createInventory(holder, 27, Text.title(m.get("istatistik-baslik")));
        holder.inventory = inv;
        ItemStack glass = glass();
        for (int i = 0; i < 27; i++) {
            inv.setItem(i, glass);
        }

        inv.setItem(STATS_RECORDS, simple(Material.BOOK, m.get("istatistik-kayitlar-baslik"),
                m.list("istatistik-kayitlar-lore", "%toplam%", String.valueOf(records),
                        "%bekleyen%", String.valueOf(pending), "%onayli%", String.valueOf(approved),
                        "%alinan%", String.valueOf(taken), "%ardarda%", String.valueOf(chain))));
        inv.setItem(STATS_KILLERS, simple(Material.PLAYER_HEAD, m.get("istatistik-katiller-baslik"),
                m.list("istatistik-katiller-lore", "%katil%", String.valueOf(entries.size()),
                        "%banli%", String.valueOf(bannedKillers), "%kurban%", String.valueOf(victims.size()),
                        "%ip%", String.valueOf(sameIp))));

        List<String> topLore = new ArrayList<String>();
        for (int i = 0; i < 3 && i < top.size(); i++) {
            KillerEntry e = top.get(i);
            topLore.add(m.get("istatistik-top-satir", "%sira%", String.valueOf(i + 1), "%oyuncu%", e.name,
                    "%kurban%", String.valueOf(e.victims.size()), "%adet%", String.valueOf(e.kills)));
        }
        if (topLore.isEmpty()) {
            topLore.addAll(m.list("istatistik-top-yok"));
        }
        inv.setItem(STATS_TOP, simple(Material.NETHER_STAR, m.get("istatistik-top-baslik"), topLore));

        List<String> historyLore;
        if (hs == null) {
            historyLore = m.list("istatistik-gecmis-kapali");
        } else {
            String avg = hs.averageApprovalMillis >= 0 ? remaining(hs.averageApprovalMillis)
                    : m.get("istatistik-ortalama-yok");
            historyLore = m.list("istatistik-gecmis-lore", "%onay%", String.valueOf(hs.approved),
                    "%alinan%", String.valueOf(hs.claimed), "%silinen%", String.valueOf(hs.deleted),
                    "%ortalama%", avg);
        }
        inv.setItem(STATS_HISTORY, simple(Material.CLOCK,
                m.get("istatistik-gecmis-baslik", "%gun%", String.valueOf(s.gecmisSaklamaGun)), historyLore));

        inv.setItem(STATS_BACK, simple(Material.ARROW, m.get("istatistik-geri-buton"), m.list("istatistik-geri-lore")));
        inv.setItem(STATS_CLOSE, simple(Material.BARRIER, m.get("kapat-buton"), m.list("kapat-lore")));

        viewer.openInventory(inv);
        Sounds.play(plugin, viewer, Sounds.MENU_AC);
    }

    private void handleStatsClick(final Player player, MenuHolder holder, int raw) {
        if (!player.hasPermission(CommandManager.PERM_LISTE)) {
            player.sendMessage(plugin.getMessages().get("no-permission"));
            Sounds.play(plugin, player, Sounds.HATA);
            closeLater(player);
            return;
        }
        if (raw == STATS_CLOSE) {
            closeLater(player);
        } else if (raw == STATS_BACK) {
            later(new Runnable() {
                @Override
                public void run() {
                    if (player.isOnline()) {
                        openStaffList(player, plugin.getSettings().listeFiltre, 0);
                    }
                }
            });
        }
    }

    // ------------------------------------------------------------------------------------
    // Ayarlar menusu (/olumliste ayarlar)
    // ------------------------------------------------------------------------------------

    /** Korumalari ve ozellikleri acip kapatan menu. Degisiklikler config.yml'e yazilir ve hemen uygulanir. */
    public void openSettings(Player viewer) {
        Messages m = plugin.getMessages();
        MenuHolder holder = new MenuHolder(Type.SETTINGS, viewer.getUniqueId(), null, null, null, 0, null, null);
        Inventory inv = Bukkit.createInventory(holder, 54, Text.title(m.get("ayarlar-baslik")));
        holder.inventory = inv;
        fillSettings(inv);
        viewer.openInventory(inv);
        Sounds.play(plugin, viewer, Sounds.MENU_AC);
    }

    /** Menunun butun ogelerini guncel ayarlara gore (yeniden) yerlestirir; acik menude yerinde guncelleme icin de kullanilir. */
    private void fillSettings(Inventory inv) {
        Messages m = plugin.getMessages();
        Settings s = plugin.getSettings();
        ItemStack glass = glass();
        for (int i = 0; i < 54; i++) {
            inv.setItem(i, glass);
        }
        inv.setItem(SET_INFO, simple(Material.PAPER, m.get("ayarlar-bilgi-baslik"), m.list("ayarlar-bilgi-lore")));
        inv.setItem(SET_HEADER_PROTECT, simple(Material.ORANGE_STAINED_GLASS_PANE, m.get("ayar-baslik-korumalar"), null));
        inv.setItem(SET_HEADER_FEATURES, simple(Material.CYAN_STAINED_GLASS_PANE, m.get("ayar-baslik-ozellikler"), null));
        for (SettingDef d : SETTING_DEFS) {
            inv.setItem(d.slot, buildSetting(d, s, m));
        }
        inv.setItem(SET_BACK, simple(Material.ARROW, m.get("ayarlar-geri-buton"), m.list("ayarlar-geri-lore")));
        inv.setItem(SET_CLOSE, simple(Material.BARRIER, m.get("kapat-buton"), m.list("kapat-lore")));
    }

    private ItemStack buildSetting(SettingDef d, Settings s, Messages m) {
        String value = valueText(d, s, m);
        List<String> lore = new ArrayList<String>(m.list("ayar-" + d.id + "-lore"));
        lore.add("");
        switch (d.kind) {
            case BOOL:
                lore.add(m.get("ayar-ipucu-ac"));
                break;
            case INT:
                lore.add(m.get("ayar-ipucu-sayi", "%adim%", String.valueOf(d.step)));
                break;
            default:
                lore.add(m.get("ayar-ipucu-dongu"));
                break;
        }
        return simple(d.icon, m.get("ayar-" + d.id, "%deger%", value), lore);
    }

    private String valueText(SettingDef d, Settings s, Messages m) {
        Object v = currentValue(d, s);
        switch (d.kind) {
            case BOOL:
                return m.get(((Boolean) v) ? "ayar-durum-acik" : "ayar-durum-kapali");
            case MODE:
                return m.get("ayar-mod-" + v);
            case SCOPE:
                return m.get("ayar-kapsam-" + v);
            default:
                return d.id.equals("ardarda-pencere") ? m.get("ayar-dakika", "%sayi%", String.valueOf(v)) : String.valueOf(v);
        }
    }

    /** Ayarin canli degeri (Settings'ten). */
    private static Object currentValue(SettingDef d, Settings s) {
        switch (d.id) {
            case "ip-aktif":
                return s.ipKorumasiAktif;
            case "ip-mod":
                return s.ipMod;
            case "ardarda-aktif":
                return s.ardardaAktif;
            case "ardarda-mod":
                return s.ardardaMod;
            case "ardarda-esik":
                return s.ardardaEsik;
            case "ardarda-pencere":
                return s.ardardaPencereDakika;
            case "ardarda-kapsam":
                return s.ardardaTumKurbanlar ? "herkes" : "ayni-kurban";
            case "olum-bilgisi":
                return s.olumBilgisiAktif;
            case "giris-hatirlatma":
                return s.girisHatirlatmaAktif;
            case "yetkili-bildirimi":
                return s.bildirimAktif;
            case "gecmis":
                return s.gecmisAktif;
            case "roseac":
                return s.banRoseAc;
            default:
                return s.seslerAktif;
        }
    }

    private static SettingDef settingAt(int slot) {
        for (SettingDef d : SETTING_DEFS) {
            if (d.slot == slot) {
                return d;
            }
        }
        return null;
    }

    private void handleSettingsClick(final Player player, MenuHolder holder, int raw, boolean right) {
        if (!player.hasPermission(CommandManager.PERM_AYARLAR)) {
            player.sendMessage(plugin.getMessages().get("no-permission"));
            Sounds.play(plugin, player, Sounds.HATA);
            closeLater(player);
            return;
        }
        if (raw == SET_CLOSE) {
            closeLater(player);
        } else if (raw == SET_BACK) {
            if (player.hasPermission(CommandManager.PERM_LISTE)) {
                later(new Runnable() {
                    @Override
                    public void run() {
                        if (player.isOnline()) {
                            openStaffList(player, plugin.getSettings().listeFiltre, 0);
                        }
                    }
                });
            } else {
                closeLater(player);
            }
        } else {
            SettingDef d = settingAt(raw);
            if (d != null) {
                changeSetting(player, holder, d, right);
            }
        }
    }

    /** Ayari bir adim degistirir: config.yml'e yazar, yeniden yukler, menuyu yerinde gunceller. */
    private void changeSetting(Player player, MenuHolder holder, SettingDef d, boolean right) {
        Messages m = plugin.getMessages();
        Settings s = plugin.getSettings();
        Object current = currentValue(d, s);
        Object next;
        switch (d.kind) {
            case BOOL:
                next = !((Boolean) current);
                break;
            case MODE:
                next = cycle(Settings.MODLAR, (String) current, right);
                break;
            case SCOPE:
                next = cycle(Settings.KAPSAMLAR, (String) current, right);
                break;
            default:
                int cur = (Integer) current;
                int target = Math.max(d.min, Math.min(d.max, cur + (right ? -d.step : d.step)));
                if (target == cur) {
                    Sounds.play(plugin, player, Sounds.HATA);
                    return;
                }
                next = target;
                break;
        }
        String error = ConfigWriter.set(new File(plugin.getDataFolder(), "config.yml"), d.path, next);
        if (error == null) {
            Iade.ReloadResult result = plugin.reloadAll();
            if (!result.ok) {
                error = result.file + ": " + result.error;
            }
        }
        if (error != null) {
            player.sendMessage(m.get("ayarlar-yazilamadi", "%hata%", error));
            plugin.getLogger().warning("Ayar yazilamadi (" + d.path + "): " + error);
            Sounds.play(plugin, player, Sounds.HATA);
            return;
        }
        plugin.getLogger().info(m.get("ayarlar-log", "%yol%", d.path, "%deger%", String.valueOf(next),
                "%yetkili%", player.getName()));
        if (holder.inventory != null) {
            fillSettings(holder.inventory);
        }
        Sounds.play(plugin, player, Sounds.SAYFA);
    }

    private static String cycle(List<String> options, String current, boolean backwards) {
        int i = options.indexOf(current);
        if (i < 0) {
            return options.get(0);
        }
        int n = options.size();
        return options.get(((i + (backwards ? -1 : 1)) % n + n) % n);
    }

    // ------------------------------------------------------------------------------------
    // Yetkili islemleri
    // ------------------------------------------------------------------------------------

    private void approve(Player admin, MenuHolder holder) {
        Messages m = plugin.getMessages();
        DeathRecord rec = holder.record;
        if (!plugin.isLive(rec) || !rec.banned) {
            admin.sendMessage(m.get("refund-not-found"));
            Sounds.play(plugin, admin, Sounds.HATA);
            closeLater(admin);
            return;
        }
        if (!rec.isStatus(DeathRecord.BEKLENIYOR)) {
            admin.sendMessage(m.get("refund-already-given"));
            Sounds.play(plugin, admin, Sounds.HATA);
            return;
        }
        Settings st = plugin.getSettings();
        if (rec.isLocked(st)) {
            // Supheli kayit: tek tikla onaylanmaz. Ilk tik uyarir, sure icindeki ikinci tik onaylar.
            long nowMs = System.currentTimeMillis();
            Confirm pending = confirms.get(admin.getUniqueId());
            if (pending == null || pending.record != rec || pending.expires < nowMs) {
                confirms.put(admin.getUniqueId(), new Confirm(rec, nowMs + CONFIRM_SECONDS * 1000L));
                admin.sendMessage(m.get("kilitli-uyari", "%nedenler%", lockSummary(rec, st),
                        "%sure%", String.valueOf(CONFIRM_SECONDS)));
                Sounds.play(plugin, admin, Sounds.BILDIRIM);
                return;
            }
            confirms.remove(admin.getUniqueId());
            plugin.getLogger().info(m.get("kilitli-onaylandi-log", "%kurban%", victimName(holder.victim, rec),
                    "%katil%", rec.killerName, "%yetkili%", admin.getName(), "%nedenler%", lockSummary(rec, st)));
        }
        plugin.markApproved(rec, admin.getName(), countItems(holder.inventory));
        admin.sendMessage(m.get("refund-approved"));
        Sounds.play(plugin, admin, Sounds.IADE_ONAY);

        String victimName = victimName(holder.victim, rec);
        DiscordWebhook.sendRefundLog(plugin, plugin.getSettings().webhookUrl, victimName, admin.getName(),
                rec.killerName, rec.reason, rec.timestamp);

        Player target = Bukkit.getPlayer(holder.victim);
        if (target != null && target.isOnline()) {
            Chat.send(target, m.get("victim-notified"), m.get("tiklayin-ipucu"), "/iadelerim", true, plugin.getSettings().girisHatirlatmaTiklanabilir);
            Sounds.play(plugin, target, Sounds.BILDIRIM);
        }
        closeLater(admin);
    }

    /** Detay menusundeki kayitli envanterin (slot 0-40) dolu slot sayisi. */
    private static int countItems(Inventory inv) {
        if (inv == null) {
            return 0;
        }
        int n = 0;
        for (int i = 0; i <= 40 && i < inv.getSize(); i++) {
            ItemStack it = inv.getItem(i);
            if (it != null && it.getType() != Material.AIR) {
                n++;
            }
        }
        return n;
    }

    private void teleport(Player admin, DeathRecord rec) {
        Messages m = plugin.getMessages();
        World world = rec.dunya == null ? null : Bukkit.getWorld(rec.dunya);
        if (world == null) {
            admin.sendMessage(m.get("teleport-fail"));
            Sounds.play(plugin, admin, Sounds.HATA);
            return;
        }
        admin.teleport(new Location(world, rec.x, rec.y, rec.z, rec.yaw, rec.pitch));
        admin.sendMessage(m.get("teleport-success"));
        closeLater(admin);
    }

    // ------------------------------------------------------------------------------------
    // Oyuncu: iadeyi alma
    // ------------------------------------------------------------------------------------

    private void claim(final Player player, final DeathRecord rec) {
        if (!rec.banned || !rec.isStatus(DeathRecord.VERILDI)) {
            return;
        }
        if (!rec.busy.compareAndSet(false, true)) {
            return; // cift tiklama
        }
        plugin.loadInventoryAsync(rec, new Consumer<Iade.InventoryData>() {
            @Override
            public void accept(Iade.InventoryData read) {
                try {
                    if (read.failed) {
                        // Okunamayan kayit "alindi" sayilmaz: iade durur, sonra yeniden denenebilir
                        if (player.isOnline()) {
                            player.sendMessage(plugin.getMessages().get("iade-hata"));
                            Sounds.play(plugin, player, Sounds.HATA);
                        }
                        return;
                    }
                    finishClaim(player, rec, read.data);
                } catch (Throwable t) {
                    plugin.getLogger().log(Level.WARNING, "Iade verilirken hata", t);
                } finally {
                    rec.busy.set(false);
                }
            }
        });
    }

    private void finishClaim(Player player, DeathRecord rec, String data) {
        Messages m = plugin.getMessages();
        if (!player.isOnline() || !rec.isStatus(DeathRecord.VERILDI) || !plugin.isLive(rec)) {
            return;
        }

        List<ItemStack> give;
        int[] itemCount = new int[1];
        try {
            give = buildRefundItems(rec, data, itemCount);
        } catch (Throwable t) {
            plugin.getLogger().log(Level.WARNING, "Iade esyalari okunamadi (id=" + rec.id + ")", t);
            player.sendMessage(m.get("iade-hata"));
            Sounds.play(plugin, player, Sounds.HATA);
            return;
        }

        if (give.isEmpty()) {
            player.sendMessage(m.get("iade-esya-yok"));
            plugin.markTaken(rec, 0);
            closeLater(player);
            return;
        }

        if (freeSlots(player) < give.size()) {
            player.sendMessage(m.get("iade-envanter-dolu", "%adet%", String.valueOf(give.size())));
            Sounds.play(plugin, player, Sounds.HATA);
            return;
        }

        // Once durumu kaydet: ortada bir hata olsa bile iade iki kez verilmez.
        plugin.markTaken(rec, itemCount[0]);
        for (ItemStack stack : give) {
            Map<Integer, ItemStack> left = player.getInventory().addItem(stack);
            for (ItemStack rest : left.values()) {
                player.getWorld().dropItemNaturally(player.getLocation(), rest);
            }
        }
        player.sendMessage(m.get("refund-success"));
        Sounds.play(plugin, player, Sounds.IADE_AL);
        closeLater(player);
    }

    /**
     * Kayitli esyalari 27'ser slotluk shulker kutularina koyar. Zaten shulker kutusu olan esyalar
     * (ic ice shulker olmaz) oldugu gibi ayrica verilir. Dondurulen her oge envanterde bir slot tutar.
     */
    private List<ItemStack> buildRefundItems(DeathRecord rec, String data, int[] itemCountOut) throws Exception {
        List<ItemStack> loose = new ArrayList<ItemStack>();
        List<ItemStack> shulkers = new ArrayList<ItemStack>();
        for (ItemStack it : ItemSerializer.fromBase64(data)) {
            if (it == null || it.getType() == Material.AIR) {
                continue;
            }
            if (it.getType().name().endsWith("SHULKER_BOX")) {
                shulkers.add(it);
            } else {
                loose.add(it);
            }
        }

        itemCountOut[0] = loose.size() + shulkers.size();
        String boxName = plugin.getMessages().get("iade-shulker-adi", "%tarih%",
                plugin.getSettings().formatShort(rec.timestamp));
        List<ItemStack> out = new ArrayList<ItemStack>();
        for (int i = 0; i < loose.size(); i += 27) {
            ItemStack box = new ItemStack(Material.SHULKER_BOX);
            ItemMeta meta = box.getItemMeta();
            if (meta instanceof BlockStateMeta) {
                BlockStateMeta bsm = (BlockStateMeta) meta;
                BlockState state = bsm.getBlockState();
                if (state instanceof ShulkerBox) {
                    ShulkerBox shulker = (ShulkerBox) state;
                    Inventory inv = shulker.getInventory();
                    int end = Math.min(loose.size(), i + 27);
                    for (int j = i; j < end; j++) {
                        inv.setItem(j - i, loose.get(j));
                    }
                    bsm.setBlockState(shulker);
                }
                bsm.setDisplayName(boxName);
                box.setItemMeta(bsm);
            }
            out.add(box);
        }
        out.addAll(shulkers);
        return out;
    }

    private static int freeSlots(Player player) {
        int free = 0;
        for (ItemStack it : player.getInventory().getStorageContents()) {
            if (it == null || it.getType() == Material.AIR) {
                free++;
            }
        }
        return free;
    }

    // ------------------------------------------------------------------------------------
    // Yardimcilar: envanter islemlerini bir sonraki tike erteler
    // ------------------------------------------------------------------------------------

    private void closeLater(final Player player) {
        later(new Runnable() {
            @Override
            public void run() {
                player.closeInventory();
            }
        });
    }

    private void reopenLater(final Player player, final MenuHolder holder, final int page) {
        later(new Runnable() {
            @Override
            public void run() {
                if (player.isOnline()) {
                    openList(player, holder.type, holder.victim, page, Sounds.SAYFA);
                }
            }
        });
    }

    private void reopenStaffLater(final Player player, final ListFilter filter, final int page) {
        later(new Runnable() {
            @Override
            public void run() {
                if (player.isOnline()) {
                    openStaffList(player, filter, page, Sounds.SAYFA);
                }
            }
        });
    }

    private void later(Runnable task) {
        try {
            Bukkit.getScheduler().runTask(plugin, task);
        } catch (Throwable t) {
            plugin.getLogger().log(Level.FINE, "Gorev zamanlanamadi", t);
        }
    }
}

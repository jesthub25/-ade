package com.iade.ban;

import com.iade.Iade;
import org.bukkit.Bukkit;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.Plugin;

import java.io.File;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

/**
 * RoseAC'nin kendi ban veritabani: plugins/RoseAC/yasaklar.db ya da RoseAC'nin MySQL'i (tablo: roseac_yasak).
 * Yalnizca okunur; SQLite salt okunur acilir, RoseAC'nin yazmasini bekletmez. Hile kontrolunun kendi banlari,
 * /ban, ceza menusu ve Discord botundan verilen banlar ayni tabloda oldugu icin hepsi gorulur.
 * Sorgular arka plan thread'inde yapilir; bir taramadaki butun katiller tek sorguda bakilir.
 */
public final class RoseAcProvider implements BatchBanProvider {

    public static final String NAME = "RoseAC";
    private static final String TABLE = "roseac_yasak";
    /** RoseAC bu iki degeri uuid sutununa yazar: kimligi bilinmeyen oyuncu ve IP yasagi. */
    private static final String UNKNOWN = "-";
    private static final String ADDRESS = "ip";
    private static final String ACTIVE = "kaldiran IS NULL AND (bitis = 0 OR bitis > ?)";
    /** Eski SQLite surumlerinde bir sorguda en fazla 999 parametre olabilir. */
    private static final int CHUNK = 200;
    /**
     * RoseAC acilirken ya da SQLite'tan MySQL'e gecerken eski banlari yeni yere tasir. Bu sure dolmadan
     * "kayit yok" sonucu kesin sayilmaz; yoksa gecis sirasinda butun banlar kalkmis sanilirdi.
     */
    private static final long SETTLE_MS = 30000L;

    /** Giris engeli sorgusunun sonucu. */
    static final class Door {
        /** Adresin kendisi yasakliysa bilgisi, degilse null. */
        final BanInfo address;
        /** Ayni adresten yasaklanmis baska bir oyuncu var (RoseAC "yan-hesap: engelle"). */
        final boolean neighbour;

        Door(BanInfo address, boolean neighbour) {
            this.address = address;
            this.neighbour = neighbour;
        }
    }

    /** RoseAC'nin su an kullandigi veritabani. */
    private static final class Place {
        final boolean mysql;
        final File file;
        final String url;
        final Properties login = new Properties();
        /** Yer degisti mi diye karsilastirilir; parola icerir, asla loglanmaz. */
        final String key;

        Place(File file) {
            this.mysql = false;
            this.file = file;
            this.url = "jdbc:sqlite:" + file.getAbsolutePath();
            this.login.setProperty("open_mode", "1"); // SQLITE_OPEN_READONLY
            this.login.setProperty("busy_timeout", "3000");
            this.key = url;
        }

        Place(String host, int port, String database, String user, String password) {
            this.mysql = true;
            this.file = null;
            this.url = "jdbc:mysql://" + host + ":" + port + "/" + database;
            this.login.setProperty("user", user);
            this.login.setProperty("password", password);
            this.login.setProperty("useSSL", "false");
            this.login.setProperty("allowPublicKeyRetrieval", "true");
            this.login.setProperty("useUnicode", "true");
            this.login.setProperty("characterEncoding", "utf8");
            this.login.setProperty("connectTimeout", "5000");
            this.login.setProperty("socketTimeout", "10000");
            this.key = url + "|" + user + "|" + password;
        }

        String shown() {
            return mysql ? "MySQL" : file.getName();
        }
    }

    private final Iade plugin;
    private final ReentrantLock lock = new ReentrantLock();
    private Connection connection;
    private String placeKey;
    private long settledAt;
    /** Son sorgu basarisizdi: ayni hata her taramada yeniden yazilmasin. */
    private boolean failing;

    public RoseAcProvider(Iade plugin) {
        this.plugin = plugin;
    }

    @Override
    public String getName() {
        return NAME;
    }

    @Override
    public String getPluginName() {
        return NAME;
    }

    @Override
    public boolean requiresMainThread() {
        return false;
    }

    @Override
    public boolean isActive() {
        return find() != null;
    }

    private static Plugin find() {
        Plugin p = Bukkit.getPluginManager().getPlugin(NAME);
        return p != null && p.isEnabled() ? p : null;
    }

    // ------------------------------------------------------------------------------------
    // Sorgular
    // ------------------------------------------------------------------------------------

    @Override
    public BanInfo query(BanTarget target) throws Exception {
        Map<BanTarget, BanInfo> found = new HashMap<BanTarget, BanInfo>();
        if (!queryAll(Collections.singletonList(target), found) && found.isEmpty()) {
            throw new IllegalStateException("RoseAC ban kayitlari henuz hazir degil");
        }
        return found.get(target);
    }

    @Override
    public boolean queryAll(final Collection<BanTarget> targets, final Map<BanTarget, BanInfo> found) throws Exception {
        if (targets.isEmpty()) {
            return true;
        }
        final List<BanTarget> list = new ArrayList<BanTarget>(targets);
        return run(true, new Work<Boolean>() {
            @Override
            public Boolean on(Connection c) throws SQLException {
                Map<BanTarget, BanInfo> out = new HashMap<BanTarget, BanInfo>();
                for (int i = 0; i < list.size(); i += CHUNK) {
                    lookup(c, list.subList(i, Math.min(list.size(), i + CHUNK)), out);
                }
                found.putAll(out);
                return System.currentTimeMillis() >= settledAt;
            }
        });
    }

    private static void lookup(Connection c, List<BanTarget> targets, Map<BanTarget, BanInfo> out) throws SQLException {
        Map<String, BanTarget> byUuid = new HashMap<String, BanTarget>();
        Map<String, BanTarget> byName = new HashMap<String, BanTarget>();
        for (BanTarget t : targets) {
            if (t.uuid != null) {
                byUuid.put(t.uuid.toString(), t);
            }
            if (!t.key().isEmpty()) {
                byName.put(cut(t.key()), t);
            }
        }
        if (byUuid.isEmpty() && byName.isEmpty()) {
            return;
        }
        StringBuilder sql = new StringBuilder("SELECT uuid, ad, sebep, yetkili, kaynak, bitis FROM ").append(TABLE)
                .append(" WHERE ").append(ACTIVE).append(" AND (");
        if (!byUuid.isEmpty()) {
            sql.append("uuid IN (").append(marks(byUuid.size())).append(')');
        }
        if (!byName.isEmpty()) {
            sql.append(byUuid.isEmpty() ? "" : " OR ").append("ad IN (").append(marks(byName.size())).append(')');
        }
        sql.append(") ORDER BY zaman DESC, id DESC");

        // Kimligi tutan yasak, yalnizca adi tutana tercih edilir
        Set<BanTarget> certain = new HashSet<BanTarget>();
        PreparedStatement ps = c.prepareStatement(sql.toString());
        try {
            int i = 1;
            ps.setLong(i++, System.currentTimeMillis());
            for (String s : byUuid.keySet()) {
                ps.setString(i++, s);
            }
            for (String s : byName.keySet()) {
                ps.setString(i++, s);
            }
            ResultSet rs = ps.executeQuery();
            try {
                while (rs.next()) {
                    String uuid = rs.getString(1);
                    BanTarget same = uuid == null ? null : byUuid.get(uuid.toLowerCase(Locale.ROOT));
                    if (same != null) {
                        if (certain.add(same)) {
                            out.put(same, info(rs));
                        }
                        continue;
                    }
                    String ad = rs.getString(2);
                    BanTarget named = ad == null ? null : byName.get(ad.toLowerCase(Locale.ROOT));
                    if (named != null && !out.containsKey(named) && !someoneElse(uuid, named.uuid)) {
                        out.put(named, info(rs));
                    }
                }
            } finally {
                rs.close();
            }
        } finally {
            ps.close();
        }
    }

    /** Girisi engellenen bir oyuncunun adresi icin RoseAC'de ne yaziyor? RoseAC kapaliysa null. */
    Door door(final String ip) throws Exception {
        if (ip == null || ip.isEmpty() || !isActive()) {
            return null;
        }
        return run(null, new Work<Door>() {
            @Override
            public Door on(Connection c) throws SQLException {
                BanInfo address = null;
                boolean neighbour = false;
                PreparedStatement ps = c.prepareStatement("SELECT uuid, ad, sebep, yetkili, kaynak, bitis FROM " + TABLE
                        + " WHERE " + ACTIVE + " AND ip = ? ORDER BY zaman DESC, id DESC");
                try {
                    ps.setLong(1, System.currentTimeMillis());
                    ps.setString(2, ip);
                    ResultSet rs = ps.executeQuery();
                    try {
                        while (rs.next()) {
                            if (!ADDRESS.equals(rs.getString(1))) {
                                neighbour = true;
                            } else if (address == null) {
                                address = info(rs);
                            }
                        }
                    } finally {
                        rs.close();
                    }
                } finally {
                    ps.close();
                }
                return new Door(address, neighbour);
            }
        });
    }

    /** Hile kontrolunun kendi baninda yetkili "RoseAC"dir; yakalayan kontrolun adi da yazilir. */
    private static BanInfo info(ResultSet rs) throws SQLException {
        String by = rs.getString(4);
        String source = rs.getString(5);
        if (NAME.equals(by) && source != null && !source.trim().isEmpty()) {
            by = NAME + " (" + source.trim() + ")";
        }
        return new BanInfo(rs.getString(3), NAME, by, Math.max(0L, rs.getLong(6)));
    }

    /** Iki farkli Mojang hesabi: yasaklinin biraktigi adi sonradan baskasi almis. RoseAC de boyle ayirir. */
    private static boolean someoneElse(String banned, UUID target) {
        if (banned == null || target == null || UNKNOWN.equals(banned) || ADDRESS.equals(banned) || target.version() != 4) {
            return false;
        }
        try {
            return UUID.fromString(banned).version() == 4;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private static String cut(String s) {
        return s.length() > 32 ? s.substring(0, 32) : s;
    }

    private static String marks(int n) {
        StringBuilder sb = new StringBuilder(n * 2);
        for (int i = 0; i < n; i++) {
            sb.append(i == 0 ? "?" : ",?");
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------------------------
    // Baglanti
    // ------------------------------------------------------------------------------------

    private interface Work<T> {
        T on(Connection c) throws SQLException;
    }

    /** @param absent RoseAC kurulu/acik degilse dondurulecek deger */
    private <T> T run(T absent, Work<T> work) throws Exception {
        lock.lock();
        try {
            Plugin rose = find();
            if (rose == null) {
                drop();
                placeKey = null;
                return absent;
            }
            try {
                Place place = place(rose);
                if (!place.key.equals(placeKey)) {
                    drop();
                    placeKey = place.key;
                    settledAt = System.currentTimeMillis() + SETTLE_MS;
                }
                boolean fresh = connection == null;
                T out;
                try {
                    out = work.on(connect(place));
                } catch (SQLException e) {
                    drop();
                    if (fresh) {
                        throw e;
                    }
                    // Uzun suredir acik baglanti dusmus olabilir: yenisiyle bir kez daha
                    out = work.on(connect(place));
                }
                if (failing) {
                    failing = false;
                    plugin.getLogger().info("[RoseAC] Ban veritabanina yeniden ulasildi.");
                }
                return out;
            } catch (Exception e) {
                drop();
                if (!failing) {
                    failing = true;
                    plugin.getLogger().warning("[RoseAC] Ban veritabani okunamadi, yeniden denenecek: " + e.getMessage());
                }
                throw e;
            }
        } finally {
            lock.unlock();
        }
    }

    private Connection connect(Place place) throws Exception {
        if (connection != null) {
            return connection;
        }
        if (place.mysql) {
            try {
                Class.forName("com.mysql.cj.jdbc.Driver");
            } catch (ClassNotFoundException e) {
                Class.forName("com.mysql.jdbc.Driver");
            }
        } else {
            Class.forName("org.sqlite.JDBC");
            if (!place.file.isFile()) {
                throw new IllegalStateException(place.file.getName() + " henuz olusmadi");
            }
        }
        connection = DriverManager.getConnection(place.url, place.login);
        if (!failing) {
            plugin.getLogger().info("[RoseAC] Ban veritabanina baglanildi (" + place.shown() + ").");
        }
        return connection;
    }

    private void drop() {
        if (connection != null) {
            try {
                connection.close();
            } catch (SQLException ignored) {
                // zaten kopmus
            }
            connection = null;
        }
    }

    /** Baglantiyi kapatir. Suren bir sorgu varsa sunucuyu bekletmemek icin en cok 2 saniye beklenir. */
    void close() {
        boolean locked = false;
        try {
            locked = lock.tryLock(2, TimeUnit.SECONDS);
            if (locked) {
                drop();
                placeKey = null;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            if (locked) {
                lock.unlock();
            }
        }
    }

    /**
     * RoseAC'nin o an gecerli ayari kendisinden sorulur: config.yml degistirilip "/roseac yenile" yazilmadiysa
     * RoseAC hala eski veritabanindadir. Sorulamazsa (farkli surum) config.yml okunur.
     */
    private static Place place(Plugin rose) {
        File file = new File(rose.getDataFolder(), "yasaklar.db");
        try {
            Object s = rose.getClass().getMethod("settings").invoke(rose);
            if (!"mysql".equals(field(s, "database"))) {
                return new Place(file);
            }
            return new Place((String) field(s, "mysqlHost"), (Integer) field(s, "mysqlPort"), (String) field(s, "mysqlDatabase"),
                    (String) field(s, "mysqlUser"), (String) field(s, "mysqlPassword"));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            YamlConfiguration y = YamlConfiguration.loadConfiguration(new File(rose.getDataFolder(), "config.yml"));
            if (!"mysql".equalsIgnoreCase(y.getString("kayit.veritabani", "sqlite"))) {
                return new Place(file);
            }
            return new Place(y.getString("kayit.mysql.adres", "localhost"), y.getInt("kayit.mysql.port", 3306),
                    y.getString("kayit.mysql.veritabani", "roseac"), y.getString("kayit.mysql.kullanici", "root"),
                    y.getString("kayit.mysql.sifre", ""));
        }
    }

    private static Object field(Object s, String name) throws ReflectiveOperationException {
        return s.getClass().getField(name).get(s);
    }
}

package com.asthen.lobbyguard;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.scheduler.BukkitTask;

/**
 * Ranking dos jogadores com mais kills (padrão: top 3), mostrado como holograma no lobby.
 *
 * <p>Conta uma kill quando um jogador mata outro jogador (por padrão, só no mundo de sobrevivência).
 * A contagem começa quando o plugin é instalado e fica em {@code plugins/LobbyGuard/ranking.yml}.
 */
final class KillRanking implements Listener {

    private static final LegacyComponentSerializer LEGACY = LegacyComponentSerializer.legacyAmpersand();

    private final LobbyGuard plugin;
    private final NamespacedKey tagKey;
    private final Hologram hologram;
    private final File file;
    private final KillTable table = new KillTable();

    private YamlConfiguration yml;
    private BukkitTask task;
    private BukkitTask saveTask;
    private List<KillTable.Row> top = new ArrayList<>();
    private boolean rankDirty = true;

    // Configuração (config.yml > killranking)
    private boolean enabled;
    private boolean onlySurvival;
    private int topSize;
    private String title;
    private String lineFormat;
    private String emptyFormat;
    private double lineSpacing;
    private double titleGap;
    private double height;

    KillRanking(LobbyGuard plugin) {
        this.plugin = plugin;
        this.tagKey = new NamespacedKey(plugin, "holo_killranking");
        this.hologram = new Hologram(tagKey);
        this.file = new File(plugin.getDataFolder(), "ranking.yml");
    }

    // ------------------------------------------------------------------
    // Ciclo de vida
    // ------------------------------------------------------------------

    void start() {
        loadConfig();
        loadData();
        Bukkit.getPluginManager().registerEvents(this, plugin);
        Hologram.sweep(tagKey);
        task = Bukkit.getScheduler().runTaskTimer(plugin, this::refresh, 20L, 20L);
    }

    void stop() {
        if (task != null) {
            task.cancel();
            task = null;
        }
        if (saveTask != null) {
            saveTask.cancel();
            saveTask = null;
        }
        saveNow();
        hologram.clear();
    }

    /** Chamado pelo /lobbyguard reload: relê a configuração (as kills já estão em memória). */
    void reload() {
        hologram.clear();
        Hologram.sweep(tagKey);
        loadConfig();
        rankDirty = true;
        refresh();
    }

    private void loadConfig() {
        FileConfiguration c = plugin.getConfig();
        enabled = c.getBoolean("killranking.enabled", true);
        onlySurvival = c.getBoolean("killranking.only-survival", true);
        topSize = Math.max(1, Math.min(10, c.getInt("killranking.top", 3)));
        title = c.getString("killranking.title", "&c&lTOP KILLS");
        lineFormat = c.getString("killranking.line-format", "&e{pos}º &f{player} &7- &c{kills}");
        emptyFormat = c.getString("killranking.empty-format", "&7{pos}º &8---");
        lineSpacing = Math.max(0.1, c.getDouble("killranking.line-spacing", 0.27));
        titleGap = c.getDouble("killranking.title-gap", 0.5);
        height = c.getDouble("killranking.height", 2.2);
    }

    // ------------------------------------------------------------------
    // Dados (ranking.yml): posição do holograma e kills de cada jogador
    // ------------------------------------------------------------------

    private void loadData() {
        yml = YamlConfiguration.loadConfiguration(file);
        table.clear();
        ConfigurationSection players = yml.getConfigurationSection("players");
        if (players != null) {
            for (String key : players.getKeys(false)) {
                try {
                    UUID id = UUID.fromString(key);
                    table.put(id, players.getString(key + ".name", "?"), players.getInt(key + ".kills", 0));
                } catch (IllegalArgumentException ignored) {
                    // chave que não é UUID: ignora
                }
            }
        }
        rankDirty = true;
    }

    private void saveNow() {
        yml.set("players", null);
        for (KillTable.Row r : table.all()) {
            String key = "players." + r.id();
            yml.set(key + ".name", r.name());
            yml.set(key + ".kills", r.kills());
        }
        try {
            yml.save(file);
        } catch (IOException ex) {
            plugin.getLogger().severe("Falha ao salvar ranking.yml: " + ex.getMessage());
        }
    }

    /** Agrupa várias kills seguidas em uma única gravação. */
    private void saveSoon() {
        if (saveTask != null) {
            return;
        }
        saveTask = Bukkit.getScheduler().runTaskLater(plugin, () -> {
            saveTask = null;
            saveNow();
        }, 100L);
    }

    private Location base() {
        if (!yml.contains("pos.world")) {
            return null;
        }
        World w = Bukkit.getWorld(yml.getString("pos.world", ""));
        if (w == null) {
            return null;
        }
        return new Location(w, yml.getDouble("pos.x"), yml.getDouble("pos.y") + height, yml.getDouble("pos.z"));
    }

    // ------------------------------------------------------------------
    // Kills
    // ------------------------------------------------------------------

    @EventHandler(priority = EventPriority.MONITOR)
    public void onDeath(PlayerDeathEvent e) {
        Player victim = e.getEntity();
        Player killer = victim.getKiller();
        if (killer == null || killer.getUniqueId().equals(victim.getUniqueId())) {
            return;
        }
        if (onlySurvival) {
            String survival = plugin.getConfig().getString("worlds.survival", "survival");
            if (!victim.getWorld().getName().equalsIgnoreCase(survival)) {
                return;
            }
        }
        table.add(killer.getUniqueId(), killer.getName().replace("&", "").replace("§", ""));
        rankDirty = true;
        saveSoon();
        Bukkit.getScheduler().runTask(plugin, this::refresh);
    }

    // ------------------------------------------------------------------
    // Comandos: /lobbyguard setkills | removekills | resetkills confirm
    // ------------------------------------------------------------------

    boolean handleCommand(CommandSender sender, String sub, String[] args) {
        if (sub.equals("removekills")) {
            yml.set("pos", null);
            saveNow();
            hologram.clear();
            sender.sendMessage(c("&aRanking de kills removido do lobby (as kills continuam guardadas)."));
            return true;
        }

        if (sub.equals("resetkills")) {
            if (args.length < 2 || !args[1].equalsIgnoreCase("confirm")) {
                sender.sendMessage(c("&eIsso apaga as kills de &ctodos&e os jogadores e não dá para desfazer."));
                sender.sendMessage(c("&eSe tiver certeza, rode: &f/lobbyguard resetkills confirm"));
                return true;
            }
            table.clear();
            rankDirty = true;
            saveNow();
            refresh();
            sender.sendMessage(c("&aKills zeradas."));
            return true;
        }

        // setkills
        if (!(sender instanceof Player p)) {
            sender.sendMessage(c("&cUse este comando dentro do jogo."));
            return true;
        }
        String lobby = plugin.getConfig().getString("worlds.lobby", "lobby");
        if (!p.getWorld().getName().equalsIgnoreCase(lobby)) {
            p.sendMessage(c("&cEntre no mundo do lobby (&e" + lobby + "&c) para usar este comando."));
            return true;
        }
        Location l = p.getLocation();
        yml.set("pos.world", l.getWorld().getName());
        yml.set("pos.x", l.getX());
        yml.set("pos.y", l.getY());
        yml.set("pos.z", l.getZ());
        saveNow();
        hologram.clear();
        refresh();
        p.sendMessage(c("&aRanking de kills posicionado aqui."));
        return true;
    }

    // ------------------------------------------------------------------
    // Atualização
    // ------------------------------------------------------------------

    private void refresh() {
        if (!enabled) {
            hologram.clear();
            return;
        }
        Location base = base();
        if (base == null) {
            hologram.clear();
            return;
        }
        if (rankDirty) {
            top = table.top(topSize);
            rankDirty = false;
        }

        List<Hologram.Line> lines = new ArrayList<>();
        lines.add(new Hologram.Line(base.clone().add(0, titleGap, 0), title));
        for (int i = 0; i < topSize; i++) {
            String pos = String.valueOf(i + 1);
            String text;
            if (i < top.size()) {
                KillTable.Row r = top.get(i);
                text = lineFormat.replace("{pos}", pos)
                        .replace("{player}", r.name())
                        .replace("{kills}", String.valueOf(r.kills()));
            } else {
                text = emptyFormat.replace("{pos}", pos);
            }
            lines.add(new Hologram.Line(base.clone().add(0, -i * lineSpacing, 0), text));
        }
        hologram.render(lines);
    }

    private static Component c(String text) {
        return LEGACY.deserialize(text);
    }
}

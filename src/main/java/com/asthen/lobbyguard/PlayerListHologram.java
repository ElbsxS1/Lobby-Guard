package com.asthen.lobbyguard;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.scheduler.BukkitTask;

/**
 * Lista de jogadores online no lobby, em colunas lado a lado (padrão: 4 colunas x 5 linhas = 20 nomes).
 *
 * <p>Cada nome é um armor stand invisível com o nome visível (ver {@link Hologram}), o que aparece tanto
 * para Java quanto para Bedrock (Geyser).
 */
final class PlayerListHologram implements Listener {

    private static final int MAX_COLUMNS = 8;
    private static final int MAX_ROWS = 20;
    private static final LegacyComponentSerializer LEGACY = LegacyComponentSerializer.legacyAmpersand();

    private final LobbyGuard plugin;
    private final NamespacedKey tagKey;
    private final NamespacedKey legacyTextDisplayKey;
    private final Hologram hologram;
    private final File file;
    private YamlConfiguration saved;
    private BukkitTask task;

    // Configuração (config.yml > playerlist)
    private boolean enabled;
    private boolean onlyLobby;
    private int columns;
    private int rows;
    private String title;
    private String nameFormat;
    private String overflowFormat;
    private double columnSpacing;
    private double lineSpacing;
    private double titleGap;
    private double height;

    PlayerListHologram(LobbyGuard plugin) {
        this.plugin = plugin;
        this.tagKey = new NamespacedKey(plugin, "holo_playerlist");
        this.legacyTextDisplayKey = new NamespacedKey(plugin, "playerlist_display");
        this.hologram = new Hologram(tagKey);
        this.file = new File(plugin.getDataFolder(), "lista.yml");
    }

    // ------------------------------------------------------------------
    // Ciclo de vida
    // ------------------------------------------------------------------

    void start() {
        loadConfig();
        Bukkit.getPluginManager().registerEvents(this, plugin);
        sweepAll();
        task = Bukkit.getScheduler().runTaskTimer(plugin, this::refresh, 20L, 20L);
    }

    void stop() {
        if (task != null) {
            task.cancel();
            task = null;
        }
        hologram.clear();
    }

    /** Chamado pelo /lobbyguard reload: relê a configuração e recria as linhas. */
    void reload() {
        hologram.clear();
        sweepAll();
        loadConfig();
        refresh();
    }

    private void loadConfig() {
        FileConfiguration c = plugin.getConfig();
        enabled = c.getBoolean("playerlist.enabled", true);
        onlyLobby = c.getBoolean("playerlist.only-lobby", false);
        columns = Math.max(1, Math.min(MAX_COLUMNS, c.getInt("playerlist.columns", 4)));
        rows = Math.max(1, Math.min(MAX_ROWS, c.getInt("playerlist.rows", 5)));
        title = c.getString("playerlist.title", "&6&lJogadores Online &7({count})");
        nameFormat = c.getString("playerlist.name-format", "&f{player}");
        overflowFormat = c.getString("playerlist.overflow-format", "&7e mais {count}...");
        columnSpacing = Math.max(0.5, c.getDouble("playerlist.column-spacing", 3.0));
        lineSpacing = Math.max(0.1, c.getDouble("playerlist.line-spacing", 0.27));
        titleGap = c.getDouble("playerlist.title-gap", 0.5);
        height = c.getDouble("playerlist.height", 2.2);
        saved = YamlConfiguration.loadConfiguration(file);
    }

    /** Apaga o que sobrou: armor stands desta lista e os Text Displays da versão anterior. */
    private void sweepAll() {
        Hologram.sweep(tagKey);
        for (World w : Bukkit.getWorlds()) {
            for (TextDisplay td : w.getEntitiesByClass(TextDisplay.class)) {
                if (td.getPersistentDataContainer().has(legacyTextDisplayKey, PersistentDataType.BYTE)) {
                    td.remove();
                }
            }
        }
    }

    // ------------------------------------------------------------------
    // Posição (lista.yml)
    // ------------------------------------------------------------------

    /** Ponto de referência: o centro da lista, na altura da primeira linha. */
    private Location base() {
        if (!saved.contains("world")) {
            return null;
        }
        World w = Bukkit.getWorld(saved.getString("world", ""));
        if (w == null) {
            return null;
        }
        return new Location(w, saved.getDouble("x"), saved.getDouble("y") + height,
                saved.getDouble("z"), (float) saved.getDouble("yaw"), 0f);
    }

    private void savePosition(Location l) {
        saved.set("world", l.getWorld().getName());
        saved.set("x", l.getX());
        saved.set("y", l.getY());
        saved.set("z", l.getZ());
        saved.set("yaw", (double) l.getYaw());
        writeFile();
    }

    private void clearPosition() {
        saved = new YamlConfiguration();
        writeFile();
    }

    private void writeFile() {
        try {
            saved.save(file);
        } catch (IOException ex) {
            plugin.getLogger().severe("Falha ao salvar lista.yml: " + ex.getMessage());
        }
    }

    /** /lobbyguard setlista | removelista (a permissão lobbyguard.admin já é checada pelo plugin.yml). */
    boolean handleCommand(CommandSender sender, String sub) {
        if (sub.equals("removelista")) {
            clearPosition();
            hologram.clear();
            sender.sendMessage(c("&aLista de jogadores removida."));
            return true;
        }
        if (!(sender instanceof Player p)) {
            sender.sendMessage(c("&cUse este comando dentro do jogo."));
            return true;
        }
        String lobby = plugin.getConfig().getString("worlds.lobby", "lobby");
        if (!p.getWorld().getName().equalsIgnoreCase(lobby)) {
            p.sendMessage(c("&cEntre no mundo do lobby (&e" + lobby + "&c) para usar este comando."));
            return true;
        }
        savePosition(p.getLocation());
        hologram.clear();
        refresh();
        p.sendMessage(c("&aLista de jogadores posicionada aqui. As colunas se abrem para os lados, "
                + "lidas por quem está na frente de você (onde você está olhando)."));
        return true;
    }

    // ------------------------------------------------------------------
    // Eventos: atualiza logo que alguém entra ou sai
    // ------------------------------------------------------------------

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        Bukkit.getScheduler().runTask(plugin, this::refresh);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        // Durante o evento o jogador ainda está na lista; espera 1 tick.
        Bukkit.getScheduler().runTask(plugin, this::refresh);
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

        List<String> names = onlineNames();
        int total = names.size();
        int max = columns * rows;

        List<String> shown = new ArrayList<>();
        if (total <= max) {
            for (String n : names) {
                shown.add(nameFormat.replace("{player}", n));
            }
        } else {
            for (int i = 0; i < max - 1; i++) {
                shown.add(nameFormat.replace("{player}", names.get(i)));
            }
            shown.add(overflowFormat.replace("{count}", String.valueOf(total - (max - 1))));
        }
        int used = (shown.size() + rows - 1) / rows;

        List<Hologram.Line> lines = new ArrayList<>();
        lines.add(new Hologram.Line(base.clone().add(0, titleGap, 0),
                title.replace("{count}", String.valueOf(total))));
        // Preenche coluna por coluna, de cima para baixo.
        for (int k = 0; k < shown.size(); k++) {
            int col = k / rows;
            int row = k % rows;
            lines.add(new Hologram.Line(columnLocation(base, col, used).add(0, -row * lineSpacing, 0), shown.get(k)));
        }
        hologram.render(lines);
    }

    /** Nomes online em ordem alfabética (sem & e § para ninguém conseguir injetar cor). */
    private List<String> onlineNames() {
        String lobby = plugin.getConfig().getString("worlds.lobby", "lobby");
        List<String> out = new ArrayList<>();
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (onlyLobby && !p.getWorld().getName().equalsIgnoreCase(lobby)) {
                continue;
            }
            out.add(p.getName().replace("&", "").replace("§", ""));
        }
        out.sort(Comparator.comparing(s -> s.toLowerCase(Locale.ROOT)));
        return out;
    }

    /**
     * Posição da coluna i entre {@code used} colunas, centradas. Quem salvou a posição ficou de frente para onde
     * os jogadores vão ficar; esses jogadores olham no sentido contrário, então o "direita" deles é (cos, sin) do
     * yaw salvo. A coluna 0 fica à esquerda de quem lê.
     */
    private Location columnLocation(Location base, int i, int used) {
        double rad = Math.toRadians(base.getYaw());
        double rightX = Math.cos(rad);
        double rightZ = Math.sin(rad);
        double offset = (i - (used - 1) / 2.0) * columnSpacing;
        return base.clone().add(rightX * offset, 0, rightZ * offset);
    }

    private static Component c(String text) {
        return LEGACY.deserialize(text);
    }
}
